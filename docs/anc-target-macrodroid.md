# QCY A30: targeted ANC via MacroDroid and external UI

One `QcyService` handles both bonded QCY MeloBuds A30 sets. The explicit
intent below selects a physical device by its **bonded Classic Bluetooth MAC**.
It must not be confused with a random BLE advertisement address.

## Public intent

- **Action:** `cz.pitriss.qcysrv.SET_ANC_FOR_DEVICE`
- **Component:** `cz.pitriss.qcysrv/.CommandReceiver` (Broadcast Receiver)
- **Required String extra:** `target_mac`, e.g. `C4:33:96:15:0C:E3`
- **Required String extra:** `mode` = `anc`, `transparency`, or `off`
- **String extra:** `scene` = `noisy` for Noisy High (ignored for Transparency)
- **Integer extra:** `strength` = `2` for ANC Noisy High, `3` for Transparency 3

The service must **already be running**. A `Broadcast completed: result=0`
means Android delivered the intent, not that ANC changed.

Examples in the project root:

```bash
bash ./adb-test.sh anc-target C4:33:96:15:0C:E3 anc 2 noisy
bash ./adb-test.sh anc-target C4:33:96:15:0C:E3 transparency 3
bash ./adb-test.sh status-json
```

## MacroDroid

Create one macro with two Bluetooth-connected triggers (one per known MAC) and
one Quick Settings tile. Store the desired tile setting in a persistent
MacroDroid global variable. On either Bluetooth-connected trigger, send the
intent above with that trigger's MAC and the saved tile setting.

On tile toggles, update the saved setting and, if a matching set is connected,
send the same targeted intent. No fixed `sleep` is required: `qcy-srv` waits
for BLE readiness and targets the MAC passed with the intent. No automatic
ANC write occurs just because `qcy-srv` reconnects without receiving a new
command.

## Selection, completion and safety

- The request is accepted only if `target_mac` matches a **bonded MeloBuds A30**.
- While waiting for the target, adverts for other bonded A30s are ignored.
- If another A30 owns the service BLE connection, its BLE session is released
  and the service scans for the requested set. This does **not** unpair devices
  or disconnect their Android Classic audio profile.
- On BLE `ready`, the service reads the requested set's ANC state before writing.
  If already correct, no write is sent (`already_set`). Otherwise one write
  is sent and verified using a fresh read (`applied` or `mismatch`).
- Pending selection expires after 90 s. Disconnects **after** a write never
  cause that write to be replayed automatically. A later macro trigger may
  issue a new explicit command.
- Concurrent EQ, switch and AI_OFF transactions block new targeted commands.
- The existing `SET_ANC` intent remains unchanged for callers targeting the
  service's currently connected A30.

## Status for UI apps

`cz.pitriss.qcysrv.STATUS_CHANGED` continues to carry `json` plus the
existing human-readable battery/ANC/EQ extras. `GET_STATUS` returns the
same JSON with new fields:

- `anc_target_mac`, `anc_target_mode`, `anc_target_scene`, `anc_target_strength`
- `anc_target_state`: `idle`, `waiting`, `reading`, `writing`, `verifying`,
  `already_set`, `applied`, `mismatch`, `expired`, `read_timeout`,
  `verify_timeout`, `rcsp_error`, `invalid_read`, `unverified`,
  `interrupted`, `busy`
- `anc_target_verified`: `true`, `false`, or `null`

Only `already_set` and `applied` indicate verified success. A null result
is not success. For a disconnected device, `device_mac` in status may still
reflect the last bonded set; use `anc_target_mac` for the target of the last
request. `ERROR` broadcasts contain a text extra called `message`.

## First baseline commit

After verifying on the phone, audit staged files before the first Git commit.
Exclude `.tmp/`, `.log/`, generated APKs, local captures and credentials.
Keep `README`, build files, manifest, native Java sources, shell helpers,
protocol tests and API documentation in the repository.
