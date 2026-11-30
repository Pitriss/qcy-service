# QCY A30 custom EQ copy: guarded prepare, apply, verify and recovery (phase 2)

Version v0.1.5 implements the read-only preflight. This patch adds an **optional, explicit** phase-2 apply and manual restore. The app NEVER automatically copies on connection or after a restart. No live hardware behavior has yet been confirmed for this new write path.

## Compatibility

- Source and target must be two distinct, explicitly named bonded classic MACs. The source MAC is supplied by the operator and **cannot be proven from a detached source file**; verify its provenance separately.
- Both source snapshot and fresh target state must be **59-byte custom EQ with eight filters and preset index 0x81..0xFE**. Source/target SHA-256 must match exactly.
- Firmware guard: connected JieLi A30, firmware `V_2.0.0.7`, VID `0x1C52`, PID `0x8076`, MTU >=101.
- Filter **type bytes at every band must match**. Unknown `0xFF` is preserved, not reinterpreted. `0x05` is high-shelf Q in QCY Audio.
- Target's preset index remains unchanged. The candidate consists of the target preset ID plus **all 58 subsequent source bytes**. This is a parameter copy, not a byte-identical copy of the preset slot.
- Source and target must pass conservative limits on master, frequency, gain and Q.
- **No conversion** from 87-byte/12-band or 52-byte/7-band Default to 59-byte/8-band custom. The existing guarded `MATCH_EQ_FIRST` is separate and not equivalent to full transfer.

## Read-only command

Run in the existing project root. Connect the **target** pair and confirm a ready BLE connection. Get up-to-date firmware identity before preflight.

```sh
bash ./adb-test.sh device-info
bash ./adb-test.sh status-json
bash ./adb-test.sh eq-copy-plan <source_MAC> <target_MAC> <source_59b.bin> <source_sha256> <expected_target_sha256>
sleep 7
bash ./adb-test.sh status-json
```

`eq-copy-plan` validates the source file with local `sha256sum` before broadcasting the 59-byte source hex. The service validates the MACs, SHA-256 values, source layout, fresh target reply, index, range and band type compatibility. On success it computes `eq_copy_candidate_sha256` and saves the **original target snapshot** to separate Android app-private `eq-copy-backups` preferences. The saved backup is immutable for that MAC/firmware/preset. If a different backup is already present, `backup_conflict` blocks preflight. There is no DSP write in this prepare phase. The new apply and restore commands below are separate and have their own fresh-read guards.

New status fields include `eq_copy_state`, `eq_copy_source_mac`, `eq_copy_target_mac`, `eq_copy_source_sha256`, `eq_copy_target_sha256`, `eq_copy_target_preset`, `eq_copy_candidate_sha256`, `eq_copy_backup_sha256`, `eq_copy_error`, `eq_copy_write_enabled` (true only while a valid prepared plan remains on the current ready target).

Possible `eq_copy_state` values: `idle`, `reading_target`, `prepared`, `no_change`, `not_ready`, `busy`, `wrong_device`, `guard_rejected`, `invalid_source`, `timeout`, `rcsp_error`, `incompatible`, `backup_conflict`, `backup_failed`, `interrupted`, `consumed`.

## Phase 2: one-shot explicitly approved copy

Only after `eq_copy_state=prepared`, `eq_copy_backup_sha256` exists and the correct *target* MAC is connected. Copy the full SHA values from the actual status; never guess them.

```sh
bash ./adb-test.sh eq-copy-apply <target_MAC> <prepared_target_sha256> <prepared_candidate_sha256>
sleep 8
bash ./adb-test.sh status-json
```

`eq-copy-apply` is deliberately *not* callable without an in-memory prepared plan on the same BLE connection. It checks the hashes supplied by the user, checks the immutable saved backup against that plan, obtains a **fresh** current 0x22 EQ reading, and refuses to write unless the reading exactly matches the prepared target bytes. If it writes, it queues **one** 0x22 custom EQ packet, waits for Android GATT acceptance, then reads the EQ back and compares all 59 bytes. An RCSP ACK alone never counts as verification.

If readback equals the original, state is `not_applied`; if it equals the candidate, `applied`. For a mismatch, a single rollback is attempted **only** when the current 59-byte state still has the same target MAC, slot, and eight filter types; then a fresh read confirms whether it was restored. On timeout, disconnect or an unknown layout there is **no blind rollback or automatic retry**; inspect status and use the explicit restore command below.

### Manual recovery from a persisted target backup

Works even after service restart, without a prepared plan. Get fresh `eq` and record its current SHA. Confirm the exact original backup SHA from the previous prepare status, not from assumptions. Then:

```sh
bash ./adb-test.sh eq-copy-restore <target_MAC> <preset_decimal_129_to_254> <current_sha256> <backup_sha256>
sleep 8
bash ./adb-test.sh status-json
```

This obtains **another fresh target read**, checks the explicit hashes, target MAC and preset slot, verifies all eight filter types, and loads the previously saved immutable app-private backup for this exact MAC/firmware/preset. It sends at most one restore packet and verifies the 59-byte readback. A failed manual restore is reported as unverified, never automatically retried.

Use `eq_copy_tx_state`, `eq_copy_tx_error`, `eq_copy_tx_verified`, `eq_copy_tx_ble_accepted`, `eq_copy_tx_ack_status` and `eq_copy_tx_readback_sha256` for diagnostics. A BLE-accepted write is not proof the earbuds accepted or applied it. Android uninstall/clear-data may destroy the app-private backup; keep an independent target `.bin` outside the app too.

## Safety considerations and next phase

A successful `prepared` result means only that the *current snapshots* are structurally compatible under these strict rules. It **does not** prove the target DSP can safely apply them, or that a custom slot exists in the companion app's local database on the other phone. Do not copy or apply data with a different filter type or count. The implemented write phase requires a **second explicit user command**, a fresh live target baseline equal to the preflight, immutable backup verification, one command `0x22`, exact readback, and guarded rollback/manual restore. Never replay a copy write after reconnect.

This preflight does not create directories, change symlinks, edit OS configuration, stage Git files or modify any of the user's existing EQ snapshots.
