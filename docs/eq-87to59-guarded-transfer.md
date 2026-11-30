# A30 87-byte Default -> 59-byte Custom guarded transfer (separate action)

This path is **not** `EQ_COPY_APPLY` and MUST NOT label the original 87-byte data as a native 59-byte source. It uses `EQ_87TO59_PREPARE` and `EQ_87TO59_APPLY`; the existing 59->59 mode explicitly rejects the new action and vice versa. A new APK containing the patch is required; this is NOT supported by v0.1.6.

## Provenance and algorithm

- Source: `C4:33:96:17:CF:B5`, exact captured 87-byte preset `0x01`, SHA-256 `b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1`.
- Target: `C4:33:96:15:0C:E3`, exact captured 59-byte preset `0x82`, SHA-256 `662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a`.
- Expected candidate: SHA-256 `e73178ba3d1e782e11da5677640a6558aec038fef2eb53a6fc332eeb92050b34`.
- Original EQ bytes do not themselves contain the MAC. The captured source identity relies on operator-verified provenance; live target MAC is enforced by the service.
- Only six type-2 filter records (20, 160, 400, 750, 2900, 8000 Hz) are copied along with the master gain. Target preset ID and target type-`0xFF` and type-`0x05` bands are not changed. The 59-byte target's original filter-type layout is mandatory.
- This first experiment is also locked to **these exact two MACs and these exact two input SHA-256 values**, not merely compatible layouts; changing either snapshot requires another reviewed change.
- The source 87-byte layout and the target 59-byte layout must match the measured A30 shapes exactly. The Android service reconstructs the candidate **from the original 87-byte source and the fresh 59-byte target**, not from a detached synthetic 59-byte file. It validates both supplied hashes, target MAC and guarded firmware identity.
- The result is a conservative **approximation**, not an acoustic clone. Source filters 3/7/8 and several unmatched peaks are not mapped. The type `0xFF` behavior is unknown.

## Read-only prepare

Run in the project root after installing a **new release including this patch**, not v0.1.6:

```sh
bash ./adb-test.sh eq-87to59-plan C4:33:96:17:CF:B5 C4:33:96:15:0C:E3 .tmp/qcy-eq-first-C4339617CFB5.bin b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1 662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a
```

This broadcasts only a PREPARE intent. The service performs one fresh GET_EQ `0x22`, validates types, master gain limits, firmware `V_2.0.0.7`, VID `0x1C52`, PID `0x8076`, MTU >=101 and the bonded target MAC. If compatible, it saves the **exact original 59-byte target** in immutable app-private backup prefs keyed by device, firmware, preset. Conflicting saved backups reject the plan; this phase never writes EQ to the earbuds.

After the asynchronous read, inspect `bash ./adb-test.sh status-json` for:

- `eq_copy_mode=default87_to_custom59`
- `eq_copy_state=prepared`
- `eq_copy_target_preset=130`
- `eq_copy_candidate_sha256=e73178ba3d1e782e11da5677640a6558aec038fef2eb53a6fc332eeb92050b34`
- `eq_copy_backup_sha256=662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a`
- `eq_copy_write_enabled=false` (ordinary 59->59 cannot apply this plan)
- `eq_87to59_write_enabled=true` (new separate action is eligible, **not** executed)

`prepared` is compatibility/backup evidence only; it is not proof of DSP safety, acoustic equivalence, or that a user will like the result.

## Separate, manually authorized APPLY (device write)

**Do not run before a user explicitly authorizes a live test.** The source master gain is 8.8 dB higher than the target. Lower headphone / phone playback volume substantially, preferably mute playback before sending a write; a master gain change can cause unexpected loudness and clipping. The service cannot guarantee hardware output levels.

```sh
bash ./adb-test.sh eq-87to59-apply C4:33:96:15:0C:E3 662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a e73178ba3d1e782e11da5677640a6558aec038fef2eb53a6fc332eeb92050b34 ACK_GAIN_INCREASE
```

This independent intent requires an explicit gain-risk acknowledgment and only accepts a prepared `default87_to_custom59` plan. A normal `eq-copy-apply` cannot consume it. The shared write engine then consumes the plan once, performs a **fresh target 0x22 read** that must byte-match the original and immutable backup, queues **one** candidate write, waits for Android GATT acceptance, reads back every byte, and only declares success on exact match. If a valid but mismatching target is read back and still passes the guard, a single rollback is attempted and verified. On missing/ambiguous readback or disconnect, no blind rewrite/rollback is sent. Recovery requires manual inspection.

## Manual restore from immutable 59-byte target snapshot

When the connected target reports the *current* readback hash, a manual restore uses the existing per-target backup:

```sh
bash ./adb-test.sh eq-copy-restore C4:33:96:15:0C:E3 130 <current_live_sha256> 662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a
```

Never assume the current hash is the candidate hash if the write was interrupted. Read EQ first; the restore command verifies a fresh target before writing. Do not retry applies automatically after reconnect.

## Offline checks

```sh
bash ./test-protocol.sh
python3 ./tests/test-eq-87to59-preview.py
```

The Java self-test asserts the calculated preview digest, preserving opaque/shelf records, and failure for wrong MAC/hash/layout. The earlier preview/test remains offline only. A successful build and dry-run test are **not** physical validation on A30.
