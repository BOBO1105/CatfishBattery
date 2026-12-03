#!/usr/bin/env python3
"""
Optional post-release APK uploader driven entirely by an environment secret.

Reads the target management URL (including its auth token) exclusively from
EVCC_STORE_MANAGE_URL. Never embeds or prints any host, app ID, or token.
Uses Python 3 standard library only so it runs in GitHub Actions with zero deps.
"""

import argparse
import http.cookiejar
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


CHUNK_DEFAULT = 2 * 1024 * 1024
CHUNK_MAX = 8 * 1024 * 1024


def parse_manage_url(raw_url):
    parsed = urllib.parse.urlsplit(raw_url.strip())
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        raise ValueError("Invalid management URL scheme or host")
    qs = urllib.parse.parse_qs(parsed.query)
    token = (qs.get("token") or [""])[0] or parsed.fragment
    if not token:
        raise ValueError("Management URL is missing its access token")
    path = parsed.path if parsed.path.endswith("/") else parsed.path + "/"
    segments = [s for s in path.split("/") if s]
    if not segments:
        raise ValueError("Management URL path has no app identifier")
    app_id = segments[-1]
    base = urllib.parse.urlunsplit((parsed.scheme, parsed.netloc, path, "", ""))
    return base, app_id, token


class StoreClient:
    def __init__(self, base, app_id, token):
        self.base = base
        self.app_id = app_id
        self.token = token
        self.csrf = ""
        self.cj = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.cj))

    def api(self, path, payload=None, timeout=60):
        headers = {"Cache-Control": "no-store"}
        data = None
        method = "GET"
        if payload is not None:
            method = "POST"
            headers["Content-Type"] = "application/json"
            if self.csrf:
                headers["X-CSRF-Token"] = self.csrf
            data = json.dumps(payload).encode("utf-8")
        req = urllib.request.Request(self.base + path, data=data, headers=headers, method=method)
        try:
            with self.opener.open(req, timeout=timeout) as resp:
                body = resp.read().decode("utf-8", errors="replace")
                return json.loads(body) if body.strip() else {}
        except urllib.error.HTTPError as e:
            body = e.read().decode("utf-8", errors="replace")
            msg = ""
            try:
                msg = json.loads(body).get("error", "")
            except Exception:
                msg = body[:200].strip()
            raise RuntimeError(f"Store API '{path}' failed (HTTP {e.code}): {msg}") from None

    def transfer(self, url, bearer, method="GET", body=None, extra_headers=None, timeout=90):
        headers = {"Authorization": f"Bearer {bearer}"}
        if extra_headers:
            headers.update(extra_headers)
        req = urllib.request.Request(url, data=body, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8", errors="replace")
                return resp.status, (json.loads(raw) if raw.strip() else {})
        except urllib.error.HTTPError as e:
            raw = e.read().decode("utf-8", errors="replace")
            try:
                val = json.loads(raw)
            except Exception:
                val = {"error": raw[:200].strip()}
            return e.code, val


def select_oldest_deletable(items, count):
    """Return up to `count` oldest deletable non-current history version records."""
    if count <= 0:
        return []
    candidates = [
        row
        for row in items
        if isinstance(row, dict)
        and row.get("deletable")
        and not row.get("current")
        and row.get("version_id")
    ]
    candidates.sort(
        key=lambda row: (
            int(row.get("uploaded_at") or row.get("updated_at") or 0),
            int(row.get("version_code") or 0),
            str(row.get("version") or ""),
        )
    )
    return candidates[:count]


def collect_versions(client, state):
    """Return `(versions_meta, all_items)` across all pages."""
    first = state.get("versions")
    if not isinstance(first, dict):
        first = client.api("versions?page=0")
    items = list(first.get("items") or [])
    meta = dict(first)
    page = int(first.get("page") or 0)
    has_more = bool(first.get("has_more"))
    while has_more:
        page += 1
        nxt = client.api(f"versions?page={page}")
        page_items = nxt.get("items") or []
        if not page_items:
            break
        items.extend(page_items)
        if nxt.get("revision"):
            meta["revision"] = nxt["revision"]
        has_more = bool(nxt.get("has_more"))
    return meta, items


def prune_history_if_full(client, state, max_prune=None):
    """When history reached `history_limit`, delete the oldest deletable version(s) to free 1 slot."""
    meta, items = collect_versions(client, state)
    limit = meta.get("history_limit")
    if not isinstance(limit, int) or limit <= 0:
        return state
    count = meta.get("history_count")
    if not isinstance(count, int):
        count = sum(1 for row in items if isinstance(row, dict) and not row.get("current"))
    needed = count - limit + 1
    if needed <= 0:
        return state
    if max_prune is not None:
        needed = min(needed, max_prune)
    to_delete = select_oldest_deletable(items, needed)
    if not to_delete:
        raise RuntimeError(
            f"Store history limit reached ({count}/{limit}), but no deletable old versions were found."
        )
    labels = ", ".join(
        f"{row.get('version') or '?'} (code {row.get('version_code') or '?'})" for row in to_delete
    )
    print(f"Store history limit reached ({count}/{limit}); pruning oldest version(s): {labels}")
    payload = {"version_ids": [row["version_id"] for row in to_delete]}
    revision = meta.get("revision") or state.get("revision")
    if revision:
        payload["revision"] = revision
    client.api("delete-versions", payload)
    refreshed = client.api("state")
    client.csrf = refreshed.get("csrf") or client.csrf
    return refreshed


def upload_apk(apk_path, allow_signer_change=False, timeout_s=300, auto_prune_history=True):
    raw_url = os.environ.get("EVCC_STORE_MANAGE_URL", "").strip()
    if not raw_url:
        print("EVCC_STORE_MANAGE_URL is not set; skipping store upload.")
        return 0
    if not os.path.isfile(apk_path):
        raise FileNotFoundError(f"APK file not found: {apk_path}")

    filename = os.path.basename(apk_path)
    file_size = os.path.getsize(apk_path)
    if file_size <= 0:
        raise ValueError("APK file is empty")

    base, app_id, token = parse_manage_url(raw_url)
    client = StoreClient(base, app_id, token)

    print("Authenticating with store workspace...")
    client.api("exchange", {"token": token})
    state = client.api("state")
    client.csrf = state.get("csrf") or ""
    item = state.get("item") or {}
    was_listed = bool(state.get("live")) or state.get("publication") in ("staged", "published", "changed")

    print(
        f"Current store item: version={item.get('version') or 'none'}, "
        f"listed={was_listed}, placeholder={bool(item.get('placeholder'))}"
    )

    if auto_prune_history:
        state = prune_history_if_full(client, state)
        item = state.get("item") or item

    request_id = uuid.uuid4().hex
    ticket = client.api(
        "upload-ticket",
        {
            "protocol": 2,
            "request_id": request_id,
            "filename": filename,
            "size": file_size,
            "parent": item.get("parent") or "",
            "site": item.get("site") or "cn",
            "update_item_id": app_id,
        },
    )
    job_id = ticket["id"]
    upload_url = ticket["url"]
    upload_token = ticket["token"]

    def renew_ticket():
        nonlocal ticket, upload_url, upload_token
        ticket = client.api("upload-ticket", {"upload_id": job_id})
        upload_url = ticket["url"]
        upload_token = ticket["token"]

    def read_offset():
        status, val = client.transfer(upload_url, upload_token, "GET")
        if status == 401:
            renew_ticket()
            status, val = client.transfer(upload_url, upload_token, "GET")
        if status != 200:
            raise RuntimeError(f"Failed to query upload offset (HTTP {status}): {val.get('error', '')}")
        return val

    server = read_offset()
    offset = int(server.get("offset", 0))
    max_chunk = min(CHUNK_MAX, int(server.get("max_chunk_size") or ticket.get("chunk_size") or CHUNK_DEFAULT))
    chunk_size = min(CHUNK_DEFAULT, max_chunk)

    print(f"Uploading {filename} ({file_size} bytes, chunk={chunk_size})...")
    if server.get("status") == "uploading":
        with open(apk_path, "rb") as fh:
            while offset < file_size:
                fh.seek(offset)
                buf = fh.read(chunk_size)
                end = offset + len(buf)
                ack = False
                for attempt in range(4):
                    status, val = client.transfer(
                        upload_url,
                        upload_token,
                        "PUT",
                        body=buf,
                        extra_headers={
                            "X-Upload-Offset": str(offset),
                            "Content-Type": "application/octet-stream",
                        },
                    )
                    if status == 401:
                        renew_ticket()
                        continue
                    if status == 409:
                        server = read_offset()
                        offset = int(server.get("offset", offset))
                        ack = True
                        break
                    if status == 200 and int(val.get("offset", -1)) == end:
                        offset = end
                        ack = True
                        break
                    if status in (408, 429) or status >= 500:
                        time.sleep(2 ** attempt)
                        server = read_offset()
                        offset = int(server.get("offset", offset))
                        if offset >= end or server.get("status") != "uploading":
                            ack = True
                            break
                        continue
                    raise RuntimeError(f"Chunk upload rejected (HTTP {status}): {val.get('error', '')}")
                if not ack:
                    raise RuntimeError("Chunk upload failed after retries")

        status, val = client.transfer(upload_url, upload_token, "POST")
        if status == 401:
            renew_ticket()
            status, val = client.transfer(upload_url, upload_token, "POST")
        if status != 200:
            raise RuntimeError(f"Upload commit failed (HTTP {status}): {val.get('error', '')}")

    client.api("upload-complete", {"id": job_id})
    print("Upload complete; waiting for server APK recognition...")

    deadline = time.monotonic() + timeout_s
    confirmed_replacement = False
    while time.monotonic() < deadline:
        prog = client.api("progress")
        jobs = prog.get("jobs") or []
        job = next((j for j in jobs if j.get("id") == job_id), None)
        if job is None:
            time.sleep(2)
            continue

        if job.get("replacement_required"):
            if not allow_signer_change:
                raise RuntimeError(
                    "Store requires replacement confirmation (signer or package changed). "
                    "Re-run manually with --allow-signer-change if intentional."
                )
            if not confirmed_replacement:
                print("Confirming intentional signer replacement...")
                client.api("action", {"action": "confirm_replacement", "ids": [job_id]})
                confirmed_replacement = True
                time.sleep(2)
                continue

        st = job.get("status")
        if st == "done":
            print("APK recognition succeeded.")
            break
        if st in ("failed", "cancelled"):
            raise RuntimeError(f"Upload processing {st}: {job.get('error', '')}")
        time.sleep(2)
    else:
        raise TimeoutError("Timed out waiting for store APK recognition")

    # Check post-upload publish/sync state
    state = client.api("state")
    client.csrf = state.get("csrf") or client.csrf
    item = state.get("item") or {}
    sync = state.get("sync") or {}

    # If the app was already listed and needs an explicit sync retry, trigger it
    if was_listed and sync.get("pending") and not sync.get("busy"):
        client.api("sync", {"revision": state.get("revision")})

    # Wait for any active publish job triggered by the developer update
    while time.monotonic() < deadline:
        prog = client.api("progress")
        jobs = prog.get("jobs") or []
        pub = next((j for j in jobs if j.get("kind") == "publish" and j.get("status") in ("queued", "working")), None)
        if pub is None:
            break
        time.sleep(2)

    final_state = client.api("state")
    final_item = final_state.get("item") or {}
    print(
        f"Done: name={final_item.get('name')}, package={final_item.get('package')}, "
        f"version={final_item.get('version')}, status={final_item.get('status')}, "
        f"live={bool(final_state.get('live'))}, publication={final_state.get('publication')}"
    )
    return 0


def main():
    parser = argparse.ArgumentParser(description="Upload release APK to configured app store workspace.")
    parser.add_argument("apk_path", help="Path to the signed release APK")
    parser.add_argument(
        "--allow-signer-change",
        action="store_true",
        help="Confirm APK replacement if signing certificate differs from the previous store version",
    )
    parser.add_argument(
        "--no-prune-history",
        action="store_true",
        help="Do not automatically delete the oldest historical version(s) when store history limit is reached",
    )
    parser.add_argument("--timeout", type=int, default=300, help="Max seconds to wait for server recognition")
    args = parser.parse_args()
    return upload_apk(
        args.apk_path,
        allow_signer_change=args.allow_signer_change,
        timeout_s=args.timeout,
        auto_prune_history=not args.no_prune_history,
    )


if __name__ == "__main__":
    sys.exit(main())
