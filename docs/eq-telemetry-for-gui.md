# Read-only EQ telemetry for a future Android GUI

This change extends the existing `GET_STATUS` JSON and `STATUS_CHANGED` extra
`json`. It adds no BLE write commands, does not alter the EQ wire protocol, and
keeps the existing Intent actions and fields compatible with MacroDroid.

## Reading EQ

Send `cz.pitriss.qcysrv.GET_EQ` as an explicit broadcast to
`cz.pitriss.qcysrv/.CommandReceiver`. The call is **asynchronous** and returns
only the Android broadcast delivery result. Read the updated JSON using
`GET_STATUS`, or listen for `STATUS_CHANGED`.

New fields:

| JSON field | Meaning |
| --- | --- |
| `eq_read_state` | `idle`, `pending`, `ready`, `timeout`, `rcsp_error`, `unsupported_layout`, `interrupted`, `not_ready` |
| `eq_read_ms` | Timestamp of the latest successfully decoded EQ payload in the current BLE session, or `null` |
| `eq_payload_bytes` | Raw payload length; observed `52`, `59` and `87`, or `null` |
| `eq_filters` | Array of decoded filter objects, or `null` until available |
| `eq_master_editable` | Whether the currently connected device meets the service's **existing** guarded master-edit rules |

The item `0x22` reader accepts a three-byte header (`preset`, signed
centi-dB master gain) followed by whole seven-byte filter records. It rejects
partial records, empty lists and more than 20 records. This is a **read-only**
expansion; an accepted structure does not prove that its filter types can be
safely written or interpreted acoustically.

Each `eq_filters` object contains:

```json
{
  "index": 1,
  "frequency_hz": 80,
  "gain_centi_db": -100,
  "gain_db": -1.0,
  "q_hundredths": 75,
  "q": 0.75,
  "type": 2,
  "editable": false
}
```

The numbers above are **illustrative**, not a factory preset. The `editable`
flag is calculated from the existing firmware/MTU safeguards, preset index,
filter count and verified filter type. It does not enable any new writes.

Measured read-only EQ layouts contain **7** (52 B), **8** (59 B) or **12**
(87 B) records. The eight-record variant was observed on A30 after QCY Audio
saved separate custom EQ profiles as slots `0x81` ("mmm") and `0x82` ("mm").
These slot-to-name associations are observations for this pair only. Their
names are **not in the 59-byte payload**. For unknown high-bit indexes the
human-readable label is e.g. `Custom EQ (0x81)`, not an invented profile name.
The raw `type` is preserved, including `0xFF` and `0x05` on the eight-record
captures. These types remain acoustically uninterpreted.

Do not infer the original QCY Audio GUI slider count from the number of wire
records. `eq_preset_index` and `eq_text` describe the selected slot; **they do
not enumerate stored profiles**. Existing EQ writes are unchanged: custom
presets are read-only; 12-filter Default edits remain limited to type 2;
7-filter Default permits only the guarded master gain operation. No new
restoration or preset switching has been added.

While `eq_read_state` is `pending`, previously cached EQ data is cleared so a
new GUI cannot mistake an old snapshot for the new request. An explicit read
has a 6-second timeout. Disconnecting invalidates EQ data. The GUI must also
check `connected=true` and `connection_phase=ready` before showing values as
live, especially for cached status when the service is not running.

## Switch commands versus observations

Keep these existing fields separate:

- `switch_set_state` / `switch_set_verified`: the last **command's** result;
  a `read_timeout` is not verified success.
- `ldac`, `multipoint`, other switch fields: last decoded **device state**.

Additional fields make this distinction explicit:

| JSON field | Meaning |
| --- | --- |
| `switch_set_device_mac` | Bonded MAC on which the switch command was issued |
| `switch_set_current_value` | A subsequently observed value for the same switch and bonded MAC, or `null` |
| `switch_set_current_matches_requested` | Whether that later value matches the requested value, or `null` |
| `switch_set_current_read_ms` | Timestamp of the subsequent observation, or `null` |

For example, `switch_set_state=read_timeout` and
`switch_set_current_matches_requested=true` means **the latest observed setting
matches the request**, not that the timed-out write has been causally verified.
Values from another paired set or from before the command are rejected.

## Planned GUI

The first screen can display the current preset label alongside ANC, battery,
LDAC and device selection. A second **Equalizer** tab can show one control per
returned filter and use saved phone-side profiles. Actual preset switching and
multi-filter writes require separate protocol verification and safety checks;
this telemetry-only patch deliberately does not implement them.
