import unittest
from importlib.machinery import SourceFileLoader
from pathlib import Path


MOD_PATH = Path(__file__).with_name("store-upload.py")
store_upload = SourceFileLoader("store_upload_under_test", str(MOD_PATH)).load_module()


class FakeClient:
    def __init__(self, responses):
        self.responses = dict(responses)
        self.calls = []
        self.csrf = "csrf-initial"

    def api(self, path, payload=None, timeout=60):
        self.calls.append((path, payload))
        val = self.responses[path]
        return val(payload) if callable(val) else val


class StoreUploadHistoryPruneTest(unittest.TestCase):
    def _row(self, ver, code, uploaded_at, current=False, deletable=True):
        return {
            "version": ver,
            "version_code": code,
            "uploaded_at": uploaded_at,
            "current": current,
            "deletable": deletable,
            "version_id": f"vid-{ver}",
        }

    def test_no_prune_when_under_limit(self):
        state = {
            "csrf": "csrf-1",
            "versions": {
                "history_count": 9,
                "history_limit": 10,
                "has_more": False,
                "page": 0,
                "revision": "rev-1",
                "items": [
                    self._row("1.9.10", 37, 200, current=True, deletable=False),
                    self._row("1.9.9", 36, 190),
                ],
            },
        }
        client = FakeClient({})
        out = store_upload.prune_history_if_full(client, state)
        self.assertIs(out, state)
        self.assertEqual(client.calls, [])

    def test_no_prune_when_unlimited(self):
        state = {
            "versions": {
                "history_count": 25,
                "history_limit": None,
                "has_more": False,
                "page": 0,
                "items": [],
            }
        }
        client = FakeClient({})
        out = store_upload.prune_history_if_full(client, state)
        self.assertIs(out, state)
        self.assertEqual(client.calls, [])

    def test_prunes_single_oldest_when_at_limit(self):
        items = [
            self._row("1.9.10", 37, 2000, current=True, deletable=False),
            self._row("1.9.9", 36, 1900),
            self._row("1.9.0", 27, 1000),
            self._row("1.9.1", 28, 1100),
        ]
        state = {
            "csrf": "csrf-1",
            "versions": {
                "history_count": 10,
                "history_limit": 10,
                "has_more": False,
                "page": 0,
                "revision": "rev-abc",
                "items": items,
            },
        }
        refreshed = {"csrf": "csrf-2", "item": {"version": "1.9.10"}}
        client = FakeClient({"delete-versions": {"ok": True}, "state": refreshed})
        out = store_upload.prune_history_if_full(client, state)
        self.assertIs(out, refreshed)
        self.assertEqual(client.csrf, "csrf-2")
        self.assertEqual(
            client.calls,
            [
                ("delete-versions", {"version_ids": ["vid-1.9.0"], "revision": "rev-abc"}),
                ("state", None),
            ],
        )

    def test_prunes_across_pages_and_never_deletes_current_or_undeletable(self):
        page0 = {
            "history_count": 11,
            "history_limit": 10,
            "has_more": True,
            "page": 0,
            "revision": "rev-p0",
            "items": [
                self._row("1.9.10", 37, 2000, current=True, deletable=False),
                self._row("1.9.8", 35, 1800),
            ],
        }
        page1 = {
            "history_count": 11,
            "history_limit": 10,
            "has_more": False,
            "page": 1,
            "revision": "rev-p1",
            "items": [
                self._row("1.9.2", 29, 1200),
                self._row("1.9.1", 28, 1100, deletable=False),
                self._row("1.9.0", 27, 1000),
            ],
        }
        state = {"csrf": "csrf-1", "versions": page0}
        refreshed = {"csrf": "csrf-3"}
        client = FakeClient(
            {"versions?page=1": page1, "delete-versions": {"ok": True}, "state": refreshed}
        )
        out = store_upload.prune_history_if_full(client, state)
        self.assertIs(out, refreshed)
        self.assertEqual(
            client.calls,
            [
                ("versions?page=1", None),
                ("delete-versions", {"version_ids": ["vid-1.9.0", "vid-1.9.2"], "revision": "rev-p1"}),
                ("state", None),
            ],
        )


if __name__ == "__main__":
    unittest.main()
