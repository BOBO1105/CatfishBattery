#!/usr/bin/env python3
"""Offline OEM gee.json / EVCC CAN catalog audit; never reads or emits CSV values.

Identity alone does not verify decoding: compare bit layout, units and numeric scaling too.
Reports contain definition metadata only. Private inputs/reports belong under ignored out/.
"""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import re


def stable_id(bus, frame, name):
    # EVCC CanDbc version 1 identity: compact UTF-8 JSON [bus, frame, exact name].
    raw = json.dumps([bus, frame, name], ensure_ascii=False, separators=(",", ":")).encode()
    return int.from_bytes(hashlib.sha256(raw).digest()[:4], "big") & 0x7fffffff


def reference(bus, frame, name):
    return f"can:bus{bus}:0x{stable_id(bus, frame, name):x}/0"


def load_dbc(path):
    raw = Path(path).read_bytes()
    data = json.loads(raw)
    entries, duplicates, conflicts = {}, 0, []
    count = 0
    for bus in data["buses"]:
        for message in bus["messages"]:
            for signal in message["signals"]:
                count += 1
                ref = reference(bus["id"], message["id"], signal["name"])
                entry = {"name": signal["name"], "bus": bus["id"], "frame": message["id"],
                         "start": signal["start"], "length": signal["length"],
                         "isBigEndian": signal["isBigEndian"], "isSigned": signal["isSigned"],
                         "scale": signal["scale"], "offset": signal.get("offset", 0), "unit": signal.get("unit", "")}
                if ref in entries:
                    if entries[ref] == entry:
                        duplicates += 1
                    else:
                        conflicts.append({"reference": ref, "first": entries[ref], "other": entry})
                else:
                    entries[ref] = entry
    metadata = {"sha256": hashlib.sha256(raw).hexdigest(), "sourceFile": data.get("sourceFile"),
                "version": data.get("version"), "definitions": count, "unique": len(entries),
                "identicalDuplicates": duplicates, "conflicts": conflicts}
    return entries, metadata


def compare(before, after):
    common = before.keys() & after.keys()
    return {"common": len(common),
            "removed": [{"reference": k, "name": before[k]["name"]} for k in sorted(before.keys() - after.keys())],
            "added": [{"reference": k, "name": after[k]["name"]} for k in sorted(after.keys() - before.keys())],
            "changed": [{"reference": k, "name": after[k]["name"],
                         "fields": {f: {"before": before[k][f], "after": after[k][f]}
                                    for f in after[k] if before[k][f] != after[k][f]}}
                        for k in sorted(common) if before[k] != after[k]]}


def check_export(path, entries):
    exported, duplicate_count = {}, 0
    with Path(path).open(encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        if not {"ID", "Name", "Channel", "AreaID", "Source"}.issubset(reader.fieldnames or []):
            raise ValueError("Expected an EVCC property export with CAN identity columns")
        for row in reader:
            if row["Source"] != "CAN":
                continue
            ref = f'can:{row["Channel"]}:0x{int(row["ID"]):x}/{int(row["AreaID"])}'
            if ref in exported:
                duplicate_count += 1
            exported[ref] = row["Name"]
    return {"unique": len(exported), "duplicates": duplicate_count,
            "missingFromExport": sorted(entries.keys() - exported.keys()),
            "absentFromDbc": sorted(exported.keys() - entries.keys()),
            "nameMismatches": [k for k in sorted(entries.keys() & exported.keys()) if entries[k]["name"] != exported[k]]}


def check_references(path, before, after):
    # Reads literal refs.put declarations; no Java evaluation or implicit model inference.
    pairs = re.findall(r'refs\.put\("([^"\n]+)",\s*"(can:bus[^"\n]+)"\)', Path(path).read_text())
    required = dict(pairs)
    def missing(catalog):
        return [{"name": name, "reference": ref} for name, ref in required.items()
                if ref not in catalog or catalog[ref]["name"] != name]
    return {"required": len(required), "missingBefore": missing(before), "missingAfter": missing(after),
            "changed": [name for name, ref in required.items() if ref in before and ref in after and before[ref] != after[ref]]}


def check_native(path, entries):
    # This is a consistency check of literal Entry declarations, not a replacement runtime decoder.
    pattern = (r'new Entry\([^,]+,\s*(\d+),\s*(0x[0-9A-Fa-f]+),\s*"([^"]+)",\s*(\d+),\s*(\d+),'
               r'\s*(true|false),\s*([\d.eE+-]+),\s*([\d.eE+-]+),\s*"([^"]*)"')
    rows = re.findall(pattern, Path(path).read_text())
    if not rows:
        raise ValueError("No supported native Entry declarations found")
    missing, changed = [], []
    for bus, frame, name, start, length, signed, scale, offset, unit in rows:
        expected = {"name": name, "bus": int(bus), "frame": int(frame, 16), "start": int(start),
                    "length": int(length), "isBigEndian": True, "isSigned": signed == "true",
                    "scale": float(scale), "offset": float(offset), "unit": unit}
        ref = reference(expected["bus"], expected["frame"], name)
        if ref not in entries:
            missing.append(name)
        elif entries[ref] != expected:
            changed.append({"name": name, "fields": [f for f in expected if expected[f] != entries[ref][f]]})
    return {"checked": len(rows), "missing": missing, "changed": changed}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path, help="OEM gee.json before / comparison catalog")
    parser.add_argument("after", type=Path, help="OEM gee.json actually selected on the target")
    parser.add_argument("--before-properties", type=Path)
    parser.add_argument("--after-properties", type=Path)
    parser.add_argument("--references-java", type=Path, help="Check all literal refs.put declarations in this file")
    parser.add_argument("--native-java", type=Path, help="Check isolated native Entry definitions against the target DBC")
    parser.add_argument("--output", type=Path, help="Save metadata-only JSON report")
    args = parser.parse_args()
    before, bm = load_dbc(args.before)
    after, am = load_dbc(args.after)
    delta = compare(before, after)
    report = {"before": bm, "after": am, "comparison": delta}
    for label, path, catalog in [("beforeExport", args.before_properties, before), ("afterExport", args.after_properties, after)]:
        if path:
            report[label] = check_export(path, catalog)
    if args.references_java:
        report["appReferences"] = check_references(args.references_java, before, after)
    if args.native_java:
        report["nativeDefinitions"] = check_native(args.native_java, after)
    encoded = json.dumps(report, ensure_ascii=False, indent=2) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(encoded)
        print(json.dumps({"before": bm["unique"], "after": am["unique"], "common": delta["common"],
                          "removed": len(delta["removed"]), "added": len(delta["added"]), "changed": len(delta["changed"]),
                          "nativeDefinitions": report.get("nativeDefinitions"), "report": str(args.output)}, ensure_ascii=False))
    else:
        print(encoded, end="")
    # Missing properties can be a valid variant. Conflicting definitions / mismatched supplied evidence cannot.
    invalid = bool(bm["conflicts"] or am["conflicts"])
    for label in ["beforeExport", "afterExport"]:
        if label in report:
            invalid |= any(report[label][key] for key in ["duplicates", "missingFromExport", "absentFromDbc", "nameMismatches"])
    if "nativeDefinitions" in report:
        invalid |= bool(report["nativeDefinitions"]["missing"] or report["nativeDefinitions"]["changed"])
    return 1 if invalid else 0


if __name__ == "__main__":
    raise SystemExit(main())
