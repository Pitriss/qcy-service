# v17: EQ preset label and battery text for MacroDroid

The QCY MeloBuds A30 / HT22 official Android APK supplies the preset
indices and Chinese names in `res/raw/function_ht22_32886.json`, under
`eqModel.sysEQ[].eqIndex` and `name`. Only the preset ID is read from the
headset, not a free-form preset name. `eq_text` is an English translation of
that vendor ID, not a comparison against the current EQ filter values. An
unknown index is never silently assigned a familiar preset name.

## STATUS_CHANGED broadcast

Action: `cz.pitriss.qcysrv.STATUS_CHANGED`

- String `anc_text`: `Noisy high`, `Transp 3/6`, etc.
- String `ldac_text`: `On`, `Off`, `Unknown`, `Unavailable`
- String `eq_text`: `Default`, `Rock`, `Unknown`, `Unknown (index 42)`, `Unavailable`
- Boolean `eq_available`: mapped preset index read during current connection
- String `battery_text`: `30% | 50%` (left | right), `Unknown`, `Unavailable`
- Boolean `battery_available`: both L/R levels were read on current BLE session

The *same* `eq_text`, `eq_available`, `battery_text`, and
`battery_available` extras are also included in the one-off
`cz.pitriss.qcysrv.ANC_TEXT_RESULT` broadcast. No new Android intent is
needed. Existing raw battery extras, LDAC and ANC fields remain unchanged.

`GET_STATUS` response JSON includes both human text fields and
`battery_read_ms`. The `GET_STATUS`-triggered `STATUS_CHANGED` snapshot
also includes the new extras.

## CLI

```bash
bash ./adb-test.sh eq
sleep 2
bash ./adb-test.sh eq-text
bash ./adb-test.sh battery-text
bash ./adb-test.sh status
```

Important: `GET_EQ` is still an explicit read-only command. After each BLE
reconnect the EQ label is `Unknown` until `GET_EQ` has been read again. We do
not automatically poll or write EQ, and we do not change the earbud settings.
The battery text requires a read during this BLE session; when unavailable
it returns `Unknown` rather than stale percentages.

## Factory EQ index map (translated from QCY HT22 data)

| Index | Human label |
|---|---|
| 1 | Default |
| 2 | Pop |
| 3 | Bass Boost |
| 4 | Rock |
| 5 | Soft |
| 6 | Classical |
| 10 | Spatial Audio |
| 13 | Gaming |
| 15 | Soft Immersion |
| 16 | Original Sound Enhancement |
| 17 | Clear Vocals |

These names are translations of the APK's Chinese preset labels, not an
assertion that all indexes are selectable on this firmware or that the
preset's current parameters equal factory defaults.
