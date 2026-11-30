#!/usr/bin/env python3
"""Read-only QCY item 0x22 EQ snapshot inspector. Never sends commands to a device."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import sys

LOG_RX = re.compile(r"EQ_READ\s+item=0x22\s+bytes=(\d+)\s+hex=([0-9A-Fa-f]+)")
HEX = re.compile(r"(?:hex:)?[0-9a-fA-F]+\Z")
FIELDS = ("frequency_hz", "gain_centi_db", "q_hundredths", "type")


class SnapshotError(ValueError):
    pass


def parse_hex(value):
    value = value.strip()
    if value.startswith("hex:"):
        value = value[4:]
    if not value or len(value) % 2 or not re.fullmatch(r"[0-9a-fA-F]+", value):
        raise SnapshotError("neplatny hex zaznam (ocekavany sudy pocet hexadecimalnich cislic)")
    return bytes.fromhex(value)


def decode(raw):
    if len(raw) < 10 or (len(raw) - 3) % 7 or (len(raw) - 3) // 7 > 20:
        raise SnapshotError("nepodporovana struktura 0x22: ocekavano 3 + 7*N, 1 <= N <= 20")
    idx, master = struct.unpack_from("<Bh", raw)
    filters = []
    for i, offset in enumerate(range(3, len(raw), 7), 1):
        freq, gain, q, typ = struct.unpack_from("<HhHB", raw, offset)
        filters.append({"index": i, "offset": offset, "frequency_hz": freq,
                        "gain_centi_db": gain, "q_hundredths": q, "type": typ})
    return {"preset_index": idx, "preset_hex": f"0x{idx:02X}",
            "master_gain_centi_db": master, "filter_count": len(filters),
            "payload_bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest(),
            "filters": filters}


def source_data(name):
    """Returns wire bytes and provenance; JSON SHA is treated as an integrity check."""
    if name == "-":
        content = sys.stdin.buffer.read()
        origin = "stdin"
    elif HEX.fullmatch(name) and (name.startswith("hex:") or len(name) > 240 or not Path(name).exists()):
        return parse_hex(name), {"source": "inline hex"}
    else:
        path = Path(name)
        if not path.is_file():
            raise SnapshotError(f"soubor neexistuje: {name}")
        content = path.read_bytes()
        origin = str(path)

    if not content:
        raise SnapshotError(f"prazdny vstup: {origin}")
    if name != "-" and Path(name).suffix.lower() == ".bin":
        return content, {"source": origin, "format": "binary"}
    if content[:1] not in (b"{", b"[") and any(byte < 9 or byte > 126 for byte in content):
        return content, {"source": origin, "format": "binary"}

    try:
        text = content.decode("utf-8-sig").strip()
    except UnicodeDecodeError:
        return content, {"source": origin, "format": "binary"}

    if text.startswith("{"):
        try:
            info = json.loads(text)
        except json.JSONDecodeError as ex:
            raise SnapshotError(f"neplatny JSON: {ex}") from ex
        if not isinstance(info, dict) or not isinstance(info.get("eq_raw_hex"), str):
            raise SnapshotError("stavovy JSON neobsahuje eq_raw_hex (vyzaduje aktualizovanou sluzbu)")
        raw = parse_hex(info["eq_raw_hex"])
        checksum = info.get("eq_snapshot_sha256")
        if checksum is not None and checksum.lower() != hashlib.sha256(raw).hexdigest():
            raise SnapshotError("SHA-256 v JSON nesouhlasi se syrovym EQ")
        count = info.get("eq_filter_count")
        if count is not None and count != (len(raw) - 3) // 7:
            raise SnapshotError("pocet filtru v JSON nesouhlasi s EQ payloadem")
        if info.get("eq_read_state") != "ready" or info.get("connected") is not True \
                or info.get("connection_phase") != "ready" or not info.get("eq_read_ms"):
            raise SnapshotError("EQ JSON musi byt cerstve nacteny z pripojeneho zarizeni (ready, eq_read_ms)")
        if info.get("eq_payload_bytes") not in (None, len(raw)):
            raise SnapshotError("eq_payload_bytes nesouhlasi se syrovym EQ")
        return raw, {"source": origin, "format": "status JSON",
                     "device_mac": info.get("device_mac"), "read_ms": info.get("eq_read_ms")}

    captures = LOG_RX.findall(text)
    if len(captures) > 1:
        raise SnapshotError("vice EQ_READ zaznamu; predej samostatny log radek pro kazdy snapshot")
    if captures:
        size, hex_value = captures[0]
        raw = parse_hex(hex_value)
        if len(raw) != int(size):
            raise SnapshotError("EQ_READ bytes a delka hex zaznamu nesouhlasi")
        return raw, {"source": origin, "format": "logcat"}
    if HEX.fullmatch(text):
        return parse_hex(text), {"source": origin, "format": "text hex"}
    # Genuine binary files can contain only ASCII-range bytes; allow recognized layouts.
    if len(content) >= 10 and (len(content)-3) % 7 == 0 and len(content) <= 143:
        return content, {"source": origin, "format": "binary"}
    raise SnapshotError("vstup neobsahuje rozpoznatelny EQ payload")


def diff(before, after):
    a, b = decode(before), decode(after)
    changes = []
    for field in ("preset_index", "master_gain_centi_db", "filter_count"):
        if a[field] != b[field]:
            changes.append({"field": field, "before": a[field], "after": b[field]})
    for i in range(min(a["filter_count"], b["filter_count"])):
        x, y = a["filters"][i], b["filters"][i]
        for field in FIELDS:
            if x[field] != y[field]:
                changes.append({"field": f"filter[{i+1}].{field}",
                                "before": x[field], "after": y[field]})
    return {"before": a, "after": b, "byte_changes": [
        {"offset": i, "before": f"{before[i]:02X}", "after": f"{after[i]:02X}"}
        for i in range(min(len(before), len(after))) if before[i] != after[i]],
        "changes": changes, "identical": before == after}


def text_show(snapshot, provenance):
    print(f"Zdroj: {provenance['source']}")
    print(f"EQ index: {snapshot['preset_hex']} ({snapshot['preset_index']})")
    print(f"Master gain: {snapshot['master_gain_centi_db'] / 100:+.2f} dB")
    print(f"Filtru: {snapshot['filter_count']}; payload: {snapshot['payload_bytes']} B")
    print(f"SHA-256: {snapshot['sha256']}")
    print("#  Offset  Hz      Gain dB       Q  Typ (syrovy)")
    for f in snapshot["filters"]:
        print(f"{f['index']:2d} {f['offset']:6d} {f['frequency_hz']:7d} "
              f"{f['gain_centi_db']/100:+9.2f} {f['q_hundredths']/100:7.2f} "
              f"0x{f['type']:02X} ({f['type']})")


def main(argv=None):
    p = argparse.ArgumentParser(description="Pouze cteni QCY 0x22 EQ; vstup BIN, hex, logcat nebo status JSON")
    p.add_argument("command", choices=("show", "diff"))
    p.add_argument("first", help="soubor, hex zaznam nebo '-' pro stdin")
    p.add_argument("second", nargs="?", help="druhy snapshot pro diff")
    p.add_argument("--json", action="store_true", help="strojove citelny vystup")
    args = p.parse_args(argv)
    if (args.command == "diff") != (args.second is not None):
        p.error("diff vyzaduje prave dva snapshoty; show prave jeden")
    try:
        before, provenance1 = source_data(args.first)
        if args.command == "show":
            result = decode(before)
            if args.json:
                print(json.dumps({"capture": provenance1, "eq": result}, indent=2, ensure_ascii=False))
            else:
                text_show(result, provenance1)
        else:
            after, provenance2 = source_data(args.second)
            result = diff(before, after)
            if args.json:
                print(json.dumps({"source_before": provenance1, "source_after": provenance2,
                                  **result}, indent=2, ensure_ascii=False))
            else:
                print(f"Pred: {provenance1['source']} ({result['before']['sha256']})")
                print(f"Po:   {provenance2['source']} ({result['after']['sha256']})")
                print(f"Zmenene bajty: {len(result['byte_changes'])}")
                for c in result["byte_changes"]:
                    print(f"  offset {c['offset']:3d}: {c['before']} -> {c['after']}")
                print(f"Zmenene hodnoty: {len(result['changes'])}")
                for c in result["changes"]:
                    print(f"  {c['field']}: {c['before']} -> {c['after']}")
                if len(before) != len(after):
                    print(f"Zmena delky: {len(before)} -> {len(after)}; za koncem kratsiho payloadu nejsou offsety rozepsany")
        return 0
    except (OSError, SnapshotError) as ex:
        print(f"EQ audit: {ex}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
