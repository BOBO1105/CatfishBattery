import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("audit_can_catalog", Path(__file__).with_name("audit-can-catalog.py"))
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)


class CatalogAuditTest(unittest.TestCase):
    def test_stable_identity_does_not_hide_layout_or_unit_changes(self):
        ref = audit.reference(1, 0x1c3, "ClimaPwrCns")
        self.assertEqual("can:bus1:0x73cc5799/0", ref)
        self.assertNotEqual(ref, audit.reference(2, 0x1c3, "ClimaPwrCns"))
        delta = audit.compare({ref: {"name": "ClimaPwrCns", "unit": "W", "scale": 1}},
                              {ref: {"name": "ClimaPwrCns", "unit": "kW", "scale": .001}})
        self.assertEqual(1, delta["common"])
        self.assertEqual({"unit", "scale"}, set(delta["changed"][0]["fields"]))

    def test_duplicate_conflict_is_reported_instead_of_silently_accepted(self):
        signal = {"name": "test", "start": 7, "length": 8, "isSigned": False, "isBigEndian": True, "scale": 1}
        data = {"buses": [{"id": 1, "messages": [{"id": 10, "signals": [signal, signal, dict(signal, start=15)]}]}]}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "gee.json"
            path.write_text(json.dumps(data))
            entries, meta = audit.load_dbc(path)
        self.assertEqual(1, len(entries))
        self.assertEqual(3, meta["definitions"])
        self.assertEqual(1, meta["identicalDuplicates"])
        self.assertEqual(1, len(meta["conflicts"]))

    def test_export_audit_never_emits_readings(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "properties.csv"
            path.write_text("ID,Name,Channel,AreaID,Source,Value\n1942771609,ClimaPwrCns,bus1,0,CAN,PRIVATE_READING\n")
            result = audit.check_export(path, {"can:bus1:0x73cc5799/0": {"name": "ClimaPwrCns"}})
        self.assertEqual(1, result["unique"])
        self.assertFalse(result["missingFromExport"])
        self.assertFalse(result["nameMismatches"])
        self.assertNotIn("PRIVATE_READING", json.dumps(result))

    def test_native_definitions_fail_on_byte_order_or_missing_signal(self):
        text = 'add(out, new Entry(KEY, 1, 0x1C3, "ClimaPwrCns", 10, 11, false, 1.0, 0.0, "W", 0, 2046));'
        entry = {"name": "ClimaPwrCns", "bus": 1, "frame": 451, "start": 10, "length": 11,
                 "isBigEndian": False, "isSigned": False, "scale": 1, "offset": 0, "unit": "W"}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "Native.java"
            path.write_text(text)
            result = audit.check_native(path, {"can:bus1:0x73cc5799/0": entry})
            missing = audit.check_native(path, {})
        self.assertEqual(["isBigEndian"], result["changed"][0]["fields"])
        self.assertEqual(["ClimaPwrCns"], missing["missing"])


if __name__ == "__main__":
    unittest.main()
