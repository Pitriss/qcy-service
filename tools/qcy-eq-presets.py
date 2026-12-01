#!/usr/bin/env python3
"""Read active EQ telemetry and explicitly supplied local preset observations."""

import argparse
import importlib
import json
from pathlib import Path
import re
import sys
import unicodedata

audit = importlib.import_module("qcy-eq-audit")
status_format = importlib.import_module("qcy-status")
MAC = re.compile(r"(?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}")
SHA = re.compile(r"[0-9a-fA-F]{64}")
FILTER_LABELS = ("high-pass", "low-pass", "peaking", "high-shelf", "low-shelf",
                 "high-shelf Q", "low-shelf Q", "advanced high-pass", "advanced low-pass")


def mac(value):
    if not isinstance(value, str) or not MAC.fullmatch(value):
        raise ValueError("Očekávána úplná MAC adresa")
    return value.upper()


def checked_snapshot(raw_hex, digest, index):
    if not isinstance(raw_hex, str) or not isinstance(digest, str) or not SHA.fullmatch(digest):
        raise ValueError("Snapshot vyžaduje EQ hex a platný SHA-256")
    snapshot = audit.decode(audit.parse_hex(raw_hex))
    if digest.lower() != snapshot["sha256"]:
        raise ValueError("SHA-256 nesouhlasí s EQ payloadem")
    if type(index) is not int or index != snapshot["preset_index"]:
        raise ValueError("Index nesouhlasí s EQ payloadem")
    snapshot["layout"] = "3+7*N"
    for f in snapshot["filters"]:
        typ = f["type"]
        label = FILTER_LABELS[typ] if typ < len(FILTER_LABELS) else None
        f["qcy_audio_filter_label"] = label
    return snapshot


def local_catalog(document):
    """Observe imported snapshots. Names are host metadata scoped to MAC, slot and SHA."""
    if not isinstance(document, dict) or type(document.get("version")) is not int \
            or document["version"] != 1 or not isinstance(document.get("entries"), list):
        raise ValueError("Katalog vyžaduje verzi 1 a seznam entries")
    entries = {}
    for entry in document["entries"]:
        if not isinstance(entry, dict):
            raise ValueError("Neplatná položka katalogu")
        device = mac(entry.get("device_mac"))
        snapshot = checked_snapshot(entry.get("eq_raw_hex"), entry.get("sha256"),
                                    entry.get("preset_index"))
        name = entry.get("name")
        if name is not None and (not isinstance(name, str) or not name.strip()
                                 or name != name.strip()
                                 or any(unicodedata.category(c).startswith("C") for c in name)):
            raise ValueError("Neplatný lokální název presetu")
        key = (device, snapshot["preset_index"], snapshot["sha256"])
        if key in entries:
            raise ValueError("Duplicitní lokální pozorování stejné MAC, slotu a SHA-256")
        entries[key] = dict(snapshot, device_mac=device, name=name,
                            name_source="local_catalog" if name is not None else None,
                            source="local_snapshot")
    return entries


def preamp(snapshot, target, reserve):
    master = snapshot["master_gain_centi_db"]
    filters = snapshot["filters"]
    unknown = sorted({f["type"] for f in filters if f["qcy_audio_filter_label"] is None})
    # For standard peaking biquads, each stage is bounded by its positive gain
    # (or unity for cuts). The product bound is independent of peak overlap.
    peak_only = all(f["type"] == 2 and f["frequency_hz"] > 0 and f["q_hundredths"] > 0
                    for f in filters)
    boost_bound = sum(max(0, f["gain_centi_db"]) for f in filters) if peak_only else None
    ceiling = -reserve - boost_bound if boost_bound is not None else None
    bounded_target = min(target, ceiling) if ceiling is not None else None
    return {
        "master_match_centi_db": target,
        "master_match_delta_centi_db": target - master,
        "cut_only_master_centi_db": min(master, target),
        "cut_only_delta_centi_db": min(0, target - master),
        "unknown_qcy_audio_types": unknown,
        "requested_model_reserve_centi_db": reserve,
        "peaking_model_boost_upper_bound_centi_db": boost_bound,
        "peaking_model_ceiling_centi_db": ceiling,
        "peaking_model_target_centi_db": bounded_target if bounded_target is not None
        and bounded_target >= -32768 else None,
        "device_headroom": "unverified",
        "overall_loudness": "unmeasured",
    }


def inventory(status, expected_mac, catalog, target, reserve, status_source=None):
    device = mac(expected_mac)
    entries = catalog if catalog is not None else {}
    active = None
    read_state = "offline"
    connection_phase = None
    if status is not None:
        connection_phase = status.get("connection_phase")
        read_state = status.get("eq_read_state") or "unavailable"
        if status.get("connected") is True and connection_phase == "ready":
            if mac(status.get("device_mac")) != device:
                raise ValueError("MAC služby neodpovídá požadované sadě")
            if read_state == "ready":
                read_ms = status.get("eq_read_ms")
                if type(read_ms) is not int or read_ms <= 0:
                    raise ValueError("Chybí čas čtení EQ")
                active = checked_snapshot(status.get("eq_raw_hex"), status.get("eq_snapshot_sha256"),
                                          status.get("eq_preset_index"))
                for field in ("payload_bytes", "filter_count"):
                    reported = status.get("eq_" + field)
                    if type(reported) is not int or reported != active[field]:
                        raise ValueError("Layout v telemetrii nesouhlasí s EQ payloadem")
                local = entries.get((device, active["preset_index"], active["sha256"]), {})
                active.update(source="active_eq_status", read_ms=read_ms,
                              name=local.get("name"), name_source=local.get("name_source"))
    observations = []
    for key, entry in sorted(entries.items()):
        if key[0] == device:
            observations.append(dict(entry, preamp=preamp(entry, target, reserve)))
    if active is not None:
        active["preamp"] = preamp(active, target, reserve)
    return {
        "device_mac": device,
        "status_source": status_source,
        "connection_phase": connection_phase,
        "active_read_state": read_state,
        "remote_catalog_state": "unverified",
        "remote_catalog": None,
        "local_catalog_state": "supplied" if catalog is not None else "not_supplied",
        "active": active,
        "local_observations": observations,
    }


def main():
    parser = argparse.ArgumentParser(description="Read-only inventura QCY EQ pro vybranou MAC")
    parser.add_argument("device_mac")
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--adb-status", action="store_true", help="odpověď GET_STATUS ze stdin")
    source.add_argument("--status", type=Path, help="uložený GET_STATUS JSON")
    parser.add_argument("--catalog", type=Path, help="lokální JSON s pozorovanými snapshoty")
    parser.add_argument("--target-master", type=int, default=-1500, help="cíl v setinách dB")
    parser.add_argument("--reserve", type=int, default=300, help="rezerva modelu v setinách dB")
    args = parser.parse_args()
    if not -32768 <= args.target_master <= 32767 or not 0 <= args.reserve <= 32768:
        parser.error("Cíl nebo rezerva je mimo rozsah")
    try:
        catalog = local_catalog(json.loads(args.catalog.read_text(encoding="utf-8"))) if args.catalog else None
        if args.adb_status:
            status = status_format.extract_status(sys.stdin.read())
            status_source = "adb_get_status"
        elif args.status:
            status = json.loads(args.status.read_text(encoding="utf-8"))
            status_source = "saved_status_json"
            if not isinstance(status, dict):
                raise ValueError("Stav musí být JSON objekt")
        else:
            status = None
            status_source = None
        result = inventory(status, args.device_mac, catalog, args.target_master, args.reserve, status_source)
        print(json.dumps(result, indent=2, ensure_ascii=False))
    except (OSError, ValueError) as exc:
        print(f"EQ inventura: {exc}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
