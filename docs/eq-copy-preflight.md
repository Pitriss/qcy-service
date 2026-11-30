# QCY A30 custom EQ copy: fail-closed read-only preflight (phase 1)

Target code: qcy-service v0.1.4 plus this patch. This change **does not enable EQ copying or any DSP write**. The second, explicitly authorized write/verify/rollback phase must not be added until a real target device has passed preflight.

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

`eq-copy-plan` validates the source file with local `sha256sum` before broadcasting the 59-byte source hex. The service validates the MACs, SHA-256 values, source layout, fresh target reply, index, range and band type compatibility. On success it computes `eq_copy_candidate_sha256` and saves the **original target snapshot** to separate Android app-private `eq-copy-backups` preferences. The saved backup is immutable for that MAC/firmware/preset. If a different backup is already present, `backup_conflict` blocks preflight. There is no `SET_EQ`, no DSP write, and no rollback needed in this phase.

New status fields include `eq_copy_state`, `eq_copy_source_mac`, `eq_copy_target_mac`, `eq_copy_source_sha256`, `eq_copy_target_sha256`, `eq_copy_target_preset`, `eq_copy_candidate_sha256`, `eq_copy_backup_sha256`, `eq_copy_error`, `eq_copy_write_enabled` (always false).

Possible `eq_copy_state` values: `idle`, `reading_target`, `prepared`, `no_change`, `not_ready`, `busy`, `wrong_device`, `guard_rejected`, `invalid_source`, `timeout`, `rcsp_error`, `incompatible`, `backup_conflict`, `backup_failed`, `interrupted`.

## Safety considerations and next phase

A successful `prepared` result means only that the *current snapshots* are structurally compatible under these strict rules. It **does not** prove the target DSP can safely apply them, or that a custom slot exists in the companion app's local database on the other phone. Do not copy or apply data with a different filter type or count. The later write phase must require a **second explicit user command**, a fresh live target baseline equal to this preflight, immutable backup verification, exactly one command `0x22`, exact readback, and guarded rollback/manual restore. Do not automatically replay writes after reconnect.

This preflight does not create directories, change symlinks, edit OS configuration, stage Git files or modify any of the user's existing EQ snapshots.
