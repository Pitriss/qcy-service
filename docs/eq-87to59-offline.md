# QCY A30 87-to-59 EQ: conservative offline preview

Scope: standalone offline tool only. No Android app changes, no ADB calls, no BLE, no firmware writes. It MUST NOT be wired into the existing 59-to-59 `EQ_COPY_APPLY` action.

## Inputs

- Source: verified 87-byte / 12-band / preset 0x01 Default from `C4:33:96:17:CF:B5`, SHA-256 `b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1`.
- Target: verified 59-byte / 8-band / preset 0x82 Custom from `C4:33:96:15:0C:E3`, SHA-256 `662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a`.
- These MAC labels describe known capture provenance, NOT MACs contained in the EQ bytes. The target SHA must be checked against a fresh device read before any future attempt to write EQ.
- Never use the earlier 59-byte preset-0x81 snapshot (`3cef4ae5...`) to stand in for currently measured preset 0x82.

## Mapping

The preview keeps the target preset ID. It copies source master gain and six exact `type=2` (peaking) records into the target's six `type=2` slots. The target 0xFF record and target high-shelf-Q (0x05) record remain **byte-for-byte identical** to the target snapshot.

| Source band | Source Hz | Target band | Previous target Hz |
|---|---:|---|---:|
| 1 | 20 | 1 | 20 |
| 2 | 160 | 3 | 160 |
| 4 | 400 | 4 | 350 |
| 3 | 750 | 5 | 750 |
| 5 | 2900 | 6 | 2900 |
| 6 | 8000 | 7 | 8000 |

**Not equivalent:** the source also has type-2 records at 12275 and 6000 Hz and a zero-gain record at 21600 Hz, plus type-3 high shelf and type-7/8 advanced HP/LP. The target has a type-0xFF at 31 Hz whose firmware interpretation is unknown and a type-5 high-shelf-Q at 10000 Hz. Those target records are preserved; none of the unmatched source records is silently copied into a different filter type.

## Curve assessment

The tool computes an **incomplete illustrative** 48kHz RBJ peaking-only transfer function (plus master gain) on a log-frequency grid. This is **not** the complete A30 acoustic response. It deliberately omits all filters other than type 2 on both devices, so it CANNOT prove tonal equivalence or absence of clipping, especially at bass and treble extremes. It reports RMS errors of those *modeled partial curves only*. Unknown type 0xFF remains unspecified.

## Usage

All commands from the repository root, no line continuations:

```sh
python3 ./tools/qcy-eq-87to59-preview.py .tmp/qcy-eq-first-C4339617CFB5.bin ./qcy-a30-15-0c-e3-eq-current-82-59b.bin --source-sha256 b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1 --target-sha256 662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a
```

Only upon explicit request can the tool export previews, and it refuses to overwrite an existing file:

```sh
python3 ./tools/qcy-eq-87to59-preview.py .tmp/qcy-eq-first-C4339617CFB5.bin ./qcy-a30-15-0c-e3-eq-current-82-59b.bin --source-sha256 b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1 --target-sha256 662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a --out ./qcy-eq-87to59-PREVIEW.bin --json ./qcy-eq-87to59-PREVIEW.json --curve ./qcy-eq-87to59-PREVIEW.tsv
```

Tests (Python stdlib only): `python3 ./tests/test-eq-87to59-preview.py`.

**Stop condition:** the offline preview does not authorize or implement any device write. Another explicit design/review phase is required before any firmware-bound command. If the target reports a changed preset, snapshot or MAC, the previous preview is stale and must be discarded. The source master gain is 8.8 dB higher than the measured target; do not casually apply it during listening at normal volume.
