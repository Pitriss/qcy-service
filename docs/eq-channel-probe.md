# QCY MeloBuds A30: experimental per-channel EQ reads (0x46 / 0x47)

Status: NOT verified on MeloBuds A30 hardware. This is diagnostic only.
Target source: `Pitriss/qcy-service` tag `v0.1.3` plus this patch.

## Why

The normal parametric EQ read, `0xFE 0x22`, works on A30. A probe of
`0xFE 0x44` timed out on a live A30 despite a logged BLE API-accepted TX.
Third-party QCY implementations name `0x46` and `0x47` left/right channel EQ,
but their availability and value layout on A30 are not established.

## What the experiment does

- Exposes `GET_EQ_LEFT` and `GET_EQ_RIGHT` intent actions and `adb-test.sh`
  shortcuts `eq-left` and `eq-right`.
- Sends **only** `QcyProtocol.request(0x46/0x47, true, serial)` which carries
  `0xFE 0x01 0x46/0x47` (GET), with no EQ data and no SETTINGS writes.
- Accepts only an RCSP custom response with matching serial and matching
  item id. Errors, empty replies, and 6-second timeouts remain distinguishable.
- Retains raw bytes unmodified; no assumption of a 3+7*N EQ layout.
- Stores results in separate left/right JSON fields. Never overwrites the
  normal `0x22` EQ state, EQ backup, or active preset.
- One channel request at a time; blocked during active EQ edit/probe or
  targeted ANC transactions.
- Resets both probes on disconnection, stop, or switching the paired A30.

Status fields per side (`eq_left_probe_*`, `eq_right_probe_*`):
`state`, `raw_hex`, `bytes`, `sha256`, `read_ms`, `rcsp_status`.
`state` can be `idle`, `pending`, `ready`, `empty`, `timeout`, `rcsp_error`,
`not_ready`, `busy`, or `interrupted`. `ready` means a non-empty raw reply,
not that the bytes have already been decoded as a verified EQ curve.

## Physical test after signed release installation

Only test with BLE connected and `connection_phase=ready`. Test sequentially:

```sh
bash ./adb-test.sh eq
sleep 2
bash ./adb-test.sh eq-left
sleep 7
bash ./adb-test.sh status-json | grep -E '"(eq_left_probe_[^"]+|eq_snapshot_sha256|eq_preset_index|connection_phase)"'

bash ./adb-test.sh eq-right
sleep 7
bash ./adb-test.sh status-json | grep -E '"(eq_(left|right)_probe_[^"]+|eq_snapshot_sha256|eq_preset_index|connection_phase)"'
```

Compare any raw values with normal `eq_raw_hex` using the existing
`tools/qcy-eq-audit.py` only after confirming the raw layout is compatible.
A timeout is only 'no matching reply captured', not proof of unsupported firmware.

Never use `SET_EQ`, `PROBE_EQ`, or `RESTORE_EQ_BACKUP` to run this experiment.
No directories, symlinks, permissions, Git metadata, or backup files are changed.
