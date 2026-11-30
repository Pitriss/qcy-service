# QCY MeloBuds A30: EQ wire-level research

Scope: observed QCY item `0x22` responses only. This document distinguishes
**captured A30 behavior** from reports about other QCY firmware. No protocol
write commands are added here.

## What the actual A30 measurements prove

`0x22` payload is exactly `[preset:u8][master:s16LE][filter...]`. Each filter
uses seven bytes `[frequency:u16LE][gain:s16LE][Q:u16LE][type:u8]`, where gain
and master are in **hundredths of a dB**, and Q in **hundredths**. All offsets
below are zero-based, relative to the item *value*, not the RCSP envelope.

| Observed state | Preset byte | Bytes | Records | Master | Note |
| --- | --- | ---: | ---: | ---: | --- |
| A30 default, 7-record variant | `01` | 52 | 7 | -13 dB | MAC ending `0C:E3` |
| A30 default, 12-record variant | `01` | 87 | 12 | -15 dB | MAC ending `CC:D6` |
| Custom slot named `mmm` in QCY Audio | `81` | 59 | 8 | -23.8 dB | saved in original app |
| Custom slot named `mm` in QCY Audio | `82` | 59 | 8 | -23.8 dB | saved in original app |

Re-selecting `mmm` and `mm` restored their **identical 59-byte payloads**.
The two custom captures differ at byte offsets `0`, `12`, `13`: the preset
identifier and the signed gain of 31 Hz filter #2 (-6.00 -> -5.00 dB). The
names `mmm`/`mm` are **not present** in these payloads. We have not proved
whether names live only in the phone app or in a separate firmware command.

Observed type bytes include `02`, `03`, `05`, `07`, `08`, `FF`. Type `02` is
reported as a *peaking* filter on **other QCY firmware** (QuickyAndroid and
qcy-eq N70). Do not assign meaning to other types on A30 without evidence;
even a seemingly matching type ID is not a substitute for an acoustic test.

The retail application's ten graphical sliders are **not evidence for ten
actual parametric records**. The first custom capture had eight. Values and
record layout can change when saving a new profile, so compare raw payloads
rather than assuming a slider-to-filter mapping.

## Additional candidate reads, NOT verified on A30

Quicky documents `0xFE 0x20` as six-byte-per-filter v1 EQ, `0xFE 0x44` as
maximum custom EQ count, and `0xFE 0x46`/`0xFE 0x47` as left/right-channel
EQ. These belong to the same *family* of QCY commands, but have **not** been
observed returning valid A30 responses. Don't infer A30 support from another
model's documentation, and don't send write commands merely to explore them.

Sources:

- https://github.com/hui1601/Quicky/blob/main/docs/protocol.md
- https://github.com/hui1601/QuickyAndroid
- https://github.com/brain1401/qcy-eq (N70, not A30)
- https://www.qcy.com.cn/lang-cn/newsview/2743.html (QCY Audio EQ overview)

## Lossless read-only captures, no logcat dependency

Once the patch is installed, `GET_STATUS` exposes `eq_raw_hex`. This is the
**exact** item-value bytes that produced `eq_snapshot_sha256` and
`eq_filters`, not a regenerated encoder output. It is `null` when the service
has no current EQ response. Obtain a fresh snapshot after BLE is `ready`:

```sh
bash ./adb-test.sh eq
sleep 3
bash ./adb-test.sh status-json > .tmp/qcy-eq-now.json
python3 tools/qcy-eq-audit.py show .tmp/qcy-eq-now.json
```

The audit program intentionally rejects cached status JSON unless
`connected=true`, `connection_phase=ready`, `eq_read_state=ready`, and a fresh
`eq_read_ms` is present. It verifies the device SHA-256 and length before
accepting the capture. `show`/`diff` also accept a binary `.bin`, a bare hex
string, or a file containing a **single** `EQ_READ item=0x22` log line:

```sh
python3 tools/qcy-eq-audit.py show .tmp/qcy-eq-now.json
python3 tools/qcy-eq-audit.py diff .tmp/qcy-eq-before.json .tmp/qcy-eq-after.json
python3 tools/qcy-eq-audit.py diff .tmp/qcy-eq-before.json .tmp/qcy-eq-after.json --json
```

The script performs no ADB, BLE, or filesystem writes. The service change
exposes only the last read payload; it does not permit any additional EQ write.
`eq_raw_hex` can be used as evidence in a later controlled restoration flow,
but raw bytes **must never** be written to a different device or firmware
without appropriate validation and an independently verified rollback path.

## Next validation gates

1. Collect fresh, device-ID and firmware-qualified 52/59/87-byte snapshots
   and verify exact round-trip byte identity and timing.
2. Test *read-only* queries for EQ slot capacity and L/R channels as separate
   transactions, with explicit timeout/error capture; don't conflate an ACK
   with a valid payload.
3. For each distinct A30 layout, verify any write on a disposable/custom
   preset first, using a fresh baseline, exact SHA, persistent per-device
   backup, one changed parameter, readback and rollback. Compare audio only
   after the transaction succeeds. Unknown filter types remain opaque.
