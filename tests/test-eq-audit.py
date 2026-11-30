#!/usr/bin/env python3
"""Offline regression tests based on measured QCY MeloBuds A30 bytes."""

import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True

TOOL = Path(__file__).resolve().parents[1] / "tools" / "qcy-eq-audit.py"
spec = importlib.util.spec_from_file_location("qcy_eq_audit", TOOL)
eq = importlib.util.module_from_spec(spec)
spec.loader.exec_module(eq)

DEFAULT7 = "0124FA1400B4FB500002A00024FA3C0002EE02D4FE6400025E0138FF640002540BE204500002401F2C012C010210275802960005"
MATCHED7 = "01ECFA1400B4FB410002A00088FA500002EE02D4FE64000290010CFE5A0002540BE204500002401FFA002C01021027C800960005"
DEFAULT12 = "0124FA1400B4FB410002A00088FA500002EE02D4FE64000290010CFE5A0002540BE204500002401FFA002C01021027C800960003F32F9001C800027017C800640002605400004600022800000046000750460000460008"
MMM = "81B4F61400B4FB5000021F00A8FD4600FFA00024FA3C00025E0138FF640002EE02D4FE640002540BE204500002401F2C012C010210275802960005"
MM = "82B4F61400B4FB5000021F000CFE4600FFA00024FA3C00025E0138FF640002EE02D4FE640002540BE204500002401F2C012C010210275802960005"


class EqAuditTests(unittest.TestCase):
    def test_measured_samples(self):
        samples = [
            (DEFAULT7, 52, 7, 1, "f83f3d501491a0f79843abd1703a0d803aa75b3152f510b8bd5f4f9d92bedaf7"),
            (MATCHED7, 52, 7, 1, "6618097ce9ec7c23173281c811d4a85990c4367960bdbde83492a02529c0f925"),
            (DEFAULT12, 87, 12, 1, "b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1"),
            (MMM, 59, 8, 129, "3cef4ae5325de0765c16669a4e3cf98699e6dcfa80012ee1ec4ed849b3d36881"),
            (MM, 59, 8, 130, "662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a"),
        ]
        for raw, size, bands, idx, checksum in samples:
            with self.subTest(preset=idx, size=size):
                decoded = eq.decode(bytes.fromhex(raw))
                self.assertEqual(decoded["payload_bytes"], size)
                self.assertEqual(decoded["filter_count"], bands)
                self.assertEqual(decoded["preset_index"], idx)
                self.assertEqual(decoded["sha256"], checksum)
        state = eq.decode(bytes.fromhex(MM))
        self.assertEqual(state["master_gain_centi_db"], -2380)
        self.assertEqual(state["filters"][1]["type"], 255)
        self.assertEqual(state["filters"][1]["gain_centi_db"], -500)
        self.assertEqual(state["filters"][7]["type"], 5)

    def test_byte_level_diff(self):
        result = eq.diff(bytes.fromhex(MMM), bytes.fromhex(MM))
        self.assertEqual([x["offset"] for x in result["byte_changes"]], [0, 12, 13])
        self.assertEqual([x["field"] for x in result["changes"]],
                         ["preset_index", "filter[2].gain_centi_db"])
        self.assertEqual(result["changes"][1]["before"], -600)
        self.assertEqual(result["changes"][1]["after"], -500)
        self.assertFalse(result["identical"])
        self.assertTrue(eq.diff(bytes.fromhex(MM), bytes.fromhex(MM))["identical"])

    def test_bad_lengths(self):
        for n in (0, 3, 9, 11, 86, 150):
            with self.subTest(n=n), self.assertRaises(eq.SnapshotError):
                eq.decode(bytes(n))
        self.assertEqual(eq.decode(bytes(143))["filter_count"], 20)
        with self.assertRaises(eq.SnapshotError):
            eq.parse_hex("AA0")
        with self.assertRaises(eq.SnapshotError):
            eq.parse_hex("AAGG")

    def test_binary_logcat_json(self):
        raw = bytes.fromhex(MM)
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            bin_path = folder / "custom.bin"
            bin_path.write_bytes(raw)
            self.assertEqual(eq.source_data(str(bin_path))[0], raw)
            log_path = folder / "rx.log"
            log_path.write_text("11-30 I/QcySrv: EQ_READ item=0x22 bytes=59 hex=" + MM + "\n")
            self.assertEqual(eq.source_data(str(log_path))[0], raw)
            log_path.write_text("EQ_READ item=0x22 bytes=58 hex=" + MM + "\n")
            with self.assertRaisesRegex(eq.SnapshotError, "nesouhlasi"):
                eq.source_data(str(log_path))
            status_path = folder / "status.json"
            status = {"eq_raw_hex": MM, "eq_read_state": "ready", "eq_read_ms": 123,
                      "connected": True, "connection_phase": "ready",
                      "eq_snapshot_sha256": eq.decode(raw)["sha256"],
                      "eq_payload_bytes": 59, "eq_filter_count": 8}
            status_path.write_text(json.dumps(status))
            self.assertEqual(eq.source_data(str(status_path))[0], raw)
            status["eq_snapshot_sha256"] = "0" * 64
            status_path.write_text(json.dumps(status))
            with self.assertRaisesRegex(eq.SnapshotError, "SHA-256"):
                eq.source_data(str(status_path))
            status["eq_snapshot_sha256"] = eq.decode(raw)["sha256"]
            status["connected"] = False
            status_path.write_text(json.dumps(status))
            with self.assertRaisesRegex(eq.SnapshotError, "ready"):
                eq.source_data(str(status_path))

    def test_cli_json(self):
        run = subprocess.run([sys.executable, str(TOOL), "diff", "hex:" + MMM, "hex:" + MM, "--json"],
                             capture_output=True, text=True, check=True)
        data = json.loads(run.stdout)
        self.assertEqual(len(data["byte_changes"]), 3)
        self.assertEqual(data["after"]["preset_index"], 130)


if __name__ == "__main__":
    unittest.main()
