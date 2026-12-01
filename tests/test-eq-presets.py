#!/usr/bin/env python3
"""Offline inventory, transport and Room lifecycle fixtures."""

import importlib
import json
from pathlib import Path
import sqlite3
import struct
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
presets = importlib.import_module("qcy-eq-presets")
TARGET = "02:00:00:00:00:01"
OTHER = "02:00:00:00:00:02"


def observation(device=TARGET, index=130, master=-2380, name="Sdílený", types=(2, 255, 5)):
    raw = struct.pack("<Bh", index, master)
    for typ in types:
        raw += struct.pack("<HhHB", 100, 200, 125, typ)
    return dict(device_mac=device, name=name, preset_index=index, eq_raw_hex=raw.hex(),
                sha256=presets.audit.decode(raw)["sha256"])


def catalog(*entries):
    return presets.local_catalog({"version": 1, "entries": list(entries)})


def status(entry):
    size = len(entry["eq_raw_hex"]) // 2
    return dict(connected=True, connection_phase="ready", eq_read_state="ready", eq_read_ms=123,
                eq_raw_hex=entry["eq_raw_hex"], eq_snapshot_sha256=entry["sha256"],
                eq_preset_index=entry["preset_index"], device_mac=entry["device_mac"],
                eq_payload_bytes=size, eq_filter_count=(size - 3) // 7)


class PresetTests(unittest.TestCase):
    def inventory(self, state=None, entries=None):
        return presets.inventory(state, TARGET.lower(), entries, -1500, 300)

    def test_local_history_and_active_are_separate(self):
        original = observation()
        current = observation(master=-1500, name=None)
        other = observation(device=OTHER, name="Jen druhá sada")
        other_slot = observation(index=129)
        entries = catalog(original, current, other, other_slot)
        result = self.inventory(status(current), entries)
        self.assertIsNone(result["remote_catalog"])
        self.assertEqual(result["remote_catalog_state"], "unverified")
        self.assertEqual(len(result["local_observations"]), 3)
        self.assertTrue(all(item["device_mac"] == TARGET and item["source"] == "local_snapshot"
                            for item in result["local_observations"]))
        self.assertIsNone(result["active"]["name"])
        self.assertEqual(result["active"]["source"], "active_eq_status")
        matched = self.inventory(status(original), entries)["active"]
        self.assertEqual((matched["name"], matched["name_source"]), ("Sdílený", "local_catalog"))
        self.assertIsNone(self.inventory(status(original), catalog(other, other_slot))["active"]["name"])
        with self.assertRaisesRegex(ValueError, "MAC služby"):
            self.inventory(status(other), entries)

    def test_pending_timeout_and_disconnect_hide_stale_bytes(self):
        entry = observation()
        for read_state in ("pending", "timeout", "rcsp_error", "unsupported_layout", "interrupted"):
            with self.subTest(read_state=read_state):
                data = self.inventory(dict(status(entry), eq_read_state=read_state), catalog(entry))
                self.assertEqual(data["active_read_state"], read_state)
                self.assertIsNone(data["active"])
                self.assertEqual(len(data["local_observations"]), 1)
        for phase in ("disconnected", "service_not_running"):
            data = self.inventory(dict(status(entry), connected=False, connection_phase=phase))
            self.assertIsNone(data["active"])
        self.assertEqual(self.inventory()["active_read_state"], "offline")

    def test_invalid_catalog_and_telemetry(self):
        entry = observation()
        for overrides in ({"eq_raw_hex": "00"}, {"sha256": "0" * 64}, {"sha256": None},
                          {"preset_index": 129}, {"device_mac": "02:00"}, {"name": 3},
                          {"name": "  "}, {"name": " trailing "}, {"name": "a\x00b"},
                          {"name": "a\u202eb"}):
            with self.subTest(overrides=overrides), self.assertRaises(ValueError):
                catalog(dict(entry, **overrides))
        with self.assertRaisesRegex(ValueError, "Duplicitní"):
            catalog(entry, dict(entry, name="Jiné jméno"))
        for overrides in ({"eq_payload_bytes": 1}, {"eq_filter_count": 1}, {"eq_preset_index": 129},
                          {"eq_snapshot_sha256": "0" * 64}, {"eq_read_ms": True},
                          {"eq_snapshot_sha256": []}):
            with self.subTest(overrides=overrides), self.assertRaises(ValueError):
                self.inventory(dict(status(entry), **overrides))

    def test_preamp_and_unknown_types(self):
        custom = self.inventory(status(observation()))["active"]
        self.assertEqual(custom["layout"], "3+7*N")
        self.assertEqual(custom["preamp"]["master_match_delta_centi_db"], 880)
        self.assertEqual(custom["preamp"]["cut_only_delta_centi_db"], 0)
        self.assertEqual(custom["preamp"]["unknown_qcy_audio_types"], [255])
        self.assertEqual(custom["filters"][2]["qcy_audio_filter_label"], "high-shelf Q")
        self.assertIsNone(custom["preamp"]["peaking_model_ceiling_centi_db"])
        peak = self.inventory(status(observation(master=-200, types=(2, 2))))["active"]["preamp"]
        self.assertEqual(peak["peaking_model_boost_upper_bound_centi_db"], 400)
        self.assertEqual(peak["peaking_model_ceiling_centi_db"], -700)
        self.assertEqual(peak["cut_only_delta_centi_db"], -1300)
        self.assertEqual(peak["device_headroom"], "unverified")

    def test_adb_read_only_and_delete_rejected(self):
        # The shell function replaces adb and accepts exactly one command shape.
        script = """
        adb() {
            [ "$*" = 'shell am broadcast -n cz.pitriss.qcysrv/.CommandReceiver -a cz.pitriss.qcysrv.GET_STATUS' ] || return 90
            printf 'Broadcast completed: result=0, data="%s"\n' "$MOCK_STATUS"
        }
        export -f adb
        export MOCK_STATUS="$1"
        shift
        bash ./adb-test.sh "$@"
        """
        state = json.dumps(status(observation()))

        def run(*args):
            return subprocess.run(["bash", "-c", script, "mock-adb", state, *args],
                                  cwd=ROOT, capture_output=True, text=True)

        valid = run("eq-presets", TARGET)
        self.assertEqual(valid.returncode, 0, valid.stderr)
        result = json.loads(valid.stdout)
        self.assertEqual(result["status_source"], "adb_get_status")
        self.assertEqual(result["active"]["preset_index"], 130)
        self.assertEqual(run("eq-presets", OTHER).returncode, 2)
        self.assertEqual(run("eq-presets", TARGET, "--delete", "130").returncode, 2)
        # Protection at Android dispatch also covers direct broadcasts outside this CLI.
        receiver = (ROOT / "app/src/main/java/cz/pitriss/qcysrv/CommandReceiver.java").read_text()
        manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text()
        self.assertNotIn("DELETE", receiver)
        self.assertNotIn("DELETE", manifest)

    def test_room_lifecycle_fixture_and_backup_recovery(self):
        # Reduced Room schema from the APK. This models host rows only.
        statement = """CREATE TABLE CustomEQBean (
            eqIndex INTEGER NOT NULL, modelId INTEGER NOT NULL, name TEXT NOT NULL,
            raw TEXT NOT NULL, PRIMARY KEY (eqIndex, modelId))"""
        db = sqlite3.connect(":memory:")
        saved = sqlite3.connect(":memory:")
        try:
            db.execute(statement)
            entry = observation()
            db.execute("INSERT INTO CustomEQBean VALUES (?, ?, ?, ?)",
                       (130, 7, entry["name"], entry["eq_raw_hex"]))
            db.execute("INSERT INTO CustomEQBean VALUES (?, ?, ?, ?)",
                       (130, 8, entry["name"], entry["eq_raw_hex"]))
            db.commit()
            db.backup(saved)
            db.execute("UPDATE CustomEQBean SET name = ? WHERE eqIndex = ? AND modelId = ?",
                       ("Přejmenovaný", 130, 7))
            db.commit()

            def read(model):
                return db.execute("SELECT name, raw FROM CustomEQBean WHERE modelId = ?",
                                  (model,)).fetchone()

            self.assertEqual(read(7), ("Přejmenovaný", entry["eq_raw_hex"]))
            self.assertEqual(read(8), (entry["name"], entry["eq_raw_hex"]))
            db.execute("DELETE FROM CustomEQBean WHERE eqIndex = ? AND modelId = ?", (130, 7))
            db.commit()
            self.assertIsNone(read(7))
            self.assertIsNotNone(read(8))
            saved.backup(db)
            name, raw = read(7)
            restored = dict(entry, name=name, eq_raw_hex=raw)
            self.assertEqual(self.inventory(status(entry), catalog(restored))["active"]["name"],
                             entry["name"])
        finally:
            saved.close()
            db.close()


if __name__ == "__main__":
    unittest.main()
