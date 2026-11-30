# Experimental EQ slot-count read (candidate item 0x44)

Read-only experiment for A30 JieLi devices (vendor `0x8076` / `0x807D`).
A separate QCY implementation documents QCY item `0x44` as a query for
"maximum custom EQ count". **This meaning is not verified for MeloBuds A30.**

Do **not** confuse this with item `0x22`, which remains the current parametric
EQ snapshot. The normal EQ telemetry and all EQ write guards are unchanged.

## Procedure

Wait for `connection_phase=ready`. Then request the candidate value:

```sh
bash ./adb-test.sh eq-capacity
sleep 3
bash ./adb-test.sh status-json
```

The broadcast delivery result is **not** the hardware response. Inspect:

- `eq_capacity_probe_state`: `pending`, `ready`, `timeout`, `rcsp_error`,
  `unexpected_layout`, `not_ready`, `busy`, or `interrupted` (initially `idle`)
- `eq_capacity_probe_raw_hex`: exact item **value** bytes, not a presumed slot number
- `eq_capacity_probe_bytes`: value length in bytes
- `eq_capacity_probe_raw_u8`: value as unsigned byte **only if length is 1**
- `eq_capacity_probe_read_ms`: timestamp of a successfully received item
- `eq_capacity_probe_rcsp_status`: explicit error code if RCSP rejected the query

A one-byte `ready` reply only proves that this device answered item `0x44`.
Its meaning (maximum preset count, available slots, something else) still
requires independently matched observations. The probe does not select,
create, change or remove EQ presets, and never invokes an EQ settings write.

Unlike `GET_EQ`, this separate probe does not overwrite `eq_read_state`,
`eq_raw_hex`, `eq_filters` or the currently selected EQ preset. Probe data is
cleared on connection loss or when switching to another paired device.

Reference for the candidate opcode, **not an A30 verification**:
https://github.com/hui1601/Quicky/blob/main/docs/protocol.md
