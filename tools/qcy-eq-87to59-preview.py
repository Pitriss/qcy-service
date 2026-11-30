#!/usr/bin/env python3
"""Offline, model-limited preview for A30 EQ 87 -> 59 bytes. NO Bluetooth or writes to A30.

This deliberately does not pretend that 12 filters can be turned into 8
identical filters. Only six exact peaking/type-2 mappings are transferred.
Unknown (0xFF) and type-5 shelf target records remain byte-for-byte intact.
"""

import argparse
import hashlib
import json
import math
from pathlib import Path
import struct
import sys

SOURCE_TYPE2_MAP = (0, 1, 3, 2, 4, 5)       # 20, 160, 400, 750, 2900, 8000 Hz
TARGET_TYPE2_MAP = (0, 2, 3, 4, 5, 6)       # 20, 160, 350, 750, 2900, 8000 Hz
SOURCE_ANCHORS = (20, 160, 400, 750, 2900, 8000)
TARGET_ANCHORS = (20, 160, 350, 750, 2900, 8000)
SOURCE_TYPES = (2, 2, 2, 2, 2, 2, 3, 2, 2, 2, 7, 8)
SOURCE_FREQS = (20, 160, 750, 400, 2900, 8000, 10000, 12275, 6000, 21600, 40, 18000)
TARGET_TYPES = (2, 255, 2, 2, 2, 2, 2, 5)
FREQUENCIES = (20, 31, 40, 60, 100, 160, 350, 400, 750,
               2900, 6000, 8000, 10000, 12275, 16000, 18000)
SAMPLE_RATE = 48000  # Illustrative DSP assumption only. NOT measured in A30.


class PreviewError(ValueError):
    pass


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def parsed(raw):
    if len(raw) < 10 or (len(raw) - 3) % 7:
        raise PreviewError('Expected EQ item 0x22 with 3 + N * 7 bytes')
    preset, master = struct.unpack_from('<Bh', raw)
    bands = []
    for pos in range(3, len(raw), 7):
        bands.append(struct.unpack_from('<HhHB', raw, pos))
    return preset, master, bands


def validate_hash(raw, expected, label):
    if len(expected) != 64 or any(c not in '0123456789abcdefABCDEF' for c in expected):
        raise PreviewError(f'{label} SHA-256 must be exactly 64 hex digits')
    if digest(raw) != expected.lower():
        raise PreviewError(f'{label} SHA-256 mismatch (refusing to build preview)')


def check_candidate_bounds(raw):
    preset, master, bands = parsed(raw)
    if len(raw) != 59 or not (0x81 <= preset <= 0xFE) or len(bands) != 8:
        raise PreviewError('Candidate must be 59-byte custom EQ with 8 bands')
    if not -3000 <= master <= 0:
        raise PreviewError('Candidate master gain out of guarded range')
    for i, (freq, gain, q, typ) in enumerate(bands, 1):
        if not (20 <= freq <= 22000 and -2500 <= gain <= 2500 and 10 <= q <= 1200):
            raise PreviewError(f'Candidate band {i} out of guarded bounds')
        if typ != TARGET_TYPES[i-1]:
            raise PreviewError(f'Candidate band {i} filter type changed')


def build_preview(source, target):
    src_preset, src_master, src_bands = parsed(source)
    dst_preset, dst_master, dst_bands = parsed(target)
    if len(source) != 87 or len(src_bands) != 12 or src_preset != 1:
        raise PreviewError('Source must be measured 87-byte 12-band Default preset 0x01')
    if len(target) != 59 or len(dst_bands) != 8 or not (0x81 <= dst_preset <= 0xFE):
        raise PreviewError('Target must be 59-byte 8-band custom preset 0x81..0xFE')
    if tuple(x[3] for x in src_bands) != SOURCE_TYPES:
        raise PreviewError('Source filter types differ from verified 87-byte Default capture')
    if tuple(x[0] for x in src_bands) != SOURCE_FREQS:
        raise PreviewError('Source frequency anchors differ from verified 87-byte Default capture')
    if dst_bands[1][0] != 31 or dst_bands[7][0] != 10000:
        raise PreviewError('Unknown-type or shelf target anchor changed; no guessing')
    if tuple(x[3] for x in dst_bands) != TARGET_TYPES:
        raise PreviewError('Target filter type pattern differs from verified A30 capture')
    for i, (si, ti) in enumerate(zip(SOURCE_TYPE2_MAP, TARGET_TYPE2_MAP)):
        if src_bands[si][3] != 2 or dst_bands[ti][3] != 2:
            raise PreviewError(f'Only matching type-2 (peaking) filters are transferable ({i+1})')
        if src_bands[si][0] != SOURCE_ANCHORS[i] or dst_bands[ti][0] != TARGET_ANCHORS[i]:
            raise PreviewError(f'Unexpected frequency anchor for mapping {i+1}; no guessing')
    candidate = bytearray(target)
    struct.pack_into('<h', candidate, 1, src_master)
    for src_idx, dst_idx in zip(SOURCE_TYPE2_MAP, TARGET_TYPE2_MAP):
        start_src = 3 + src_idx * 7
        start_dst = 3 + dst_idx * 7
        candidate[start_dst:start_dst+6] = source[start_src:start_src+6]
        # 7th byte (type 2) is always preserved from TARGET.
    candidate = bytes(candidate)
    check_candidate_bounds(candidate)
    for i in (1, 7):
        pos = 3 + i * 7
        if candidate[pos:pos+7] != target[pos:pos+7]:
            raise PreviewError(f'Target opaque/shelf band {i+1} must be byte-identical')
    if candidate[0] != target[0]:
        raise PreviewError('Target preset index must remain unchanged')
    return candidate


def peaking_db(band, freq, fs=SAMPLE_RATE):
    """RBJ peaking biquad, NOT a measurement of QCY's actual DSP engine."""
    center, gain_cdb, q_x100, typ = band
    if typ != 2 or gain_cdb == 0:
        return 0.0
    if not (0 < center < fs/2 and q_x100 > 0 and 0 < freq < fs/2):
        raise PreviewError('RBJ model frequency/Q is outside supported range')
    g = gain_cdb / 100.0
    Q = q_x100 / 100.0
    A = 10.0 ** (g / 40.0)
    w = 2.0 * math.pi * center / fs
    alpha = math.sin(w) / (2 * Q)
    cosw = math.cos(w)
    b = (1 + alpha*A, -2*cosw, 1-alpha*A)
    a = (1 + alpha/A, -2*cosw, 1-alpha/A)
    phase = 2.0 * math.pi * freq / fs
    z1 = complex(math.cos(phase), -math.sin(phase))
    z2 = z1*z1
    num = b[0] + b[1]*z1 + b[2]*z2
    den = a[0] + a[1]*z1 + a[2]*z2
    return 20.0 * math.log10(abs(num / den))


def partial_response(raw, freq):
    _, master, bands = parsed(raw)
    return master / 100.0 + sum(peaking_db(band, freq) for band in bands if band[3] == 2)


def metrics(source, target, candidate):
    # Logarithmic 20..20000 Hz; excludes type 0xFF, 3, 5, 7, 8 throughout.
    curve = []
    for i in range(241):
        f = 20 * (1000 ** (i / 240))
        curve.append((f, partial_response(source, f), partial_response(target, f),
                      partial_response(candidate, f)))
    def loss(column):
        return (sum((r[1]-r[column])**2 for r in curve) / len(curve)) ** .5
    before, after = loss(2), loss(3)
    peaks = {str(f): {
        'source_known_peaks_db': round(partial_response(source, f), 2),
        'target_known_peaks_db': round(partial_response(target, f), 2),
        'preview_known_peaks_db': round(partial_response(candidate, f), 2)
    } for f in FREQUENCIES}
    return before, after, peaks, curve


def report(source, target, candidate):
    src_preset, src_master, src_bands = parsed(source)
    dst_preset, dst_master, dst_bands = parsed(target)
    _, cand_master, cand_bands = parsed(candidate)
    err_before, err_after, freq_samples, curve = metrics(source, target, candidate)
    return {
        'method': 'one-to-one 6 type-2 peaks; no optimization, no DSP write',
        'model': 'illustrative RBJ peaking, 48 kHz, unknown and non-peak filters excluded',
        'source_sha256': digest(source),
        'target_sha256': digest(target),
        'preview_sha256': digest(candidate),
        'source_preset': src_preset,
        'target_preset_preserved': dst_preset,
        'source_master_db': src_master / 100,
        'target_master_db': dst_master / 100,
        'preview_master_db': cand_master / 100,
        'mapped_peaks': [
            {
                'source_band': s + 1, 'target_band': t + 1,
                'source_freq_hz': src_bands[s][0], 'target_previous_freq_hz': dst_bands[t][0],
                'preview_freq_hz': cand_bands[t][0],
                'source_gain_db': src_bands[s][1] / 100,
                'preview_gain_db': cand_bands[t][1] / 100
            }
            for s, t in zip(SOURCE_TYPE2_MAP, TARGET_TYPE2_MAP)
        ],
        'bands_preserved_opaque_or_shelf': [2, 8],
        'rms_error_known_peak_model_before_db': round(err_before, 3),
        'rms_error_known_peak_model_preview_db': round(err_after, 3),
        'freq_sample_results': freq_samples,
        'excluded_source_types': sorted({x[3] for x in src_bands if x[3] != 2}),
        'excluded_target_types': sorted({x[3] for x in dst_bands if x[3] != 2}),
        'warnings': [
            'NOT a full frequency response: firmware type 0xFF is unknown',
            'Source filters type 3 (high shelf), 7/8 (advanced HP/LP) omitted',
            'Target type 5 (high-shelf Q) omitted and not modified',
            'RMS values are model-only, not an acoustic equivalence guarantee',
            'This preview copies source master (+8.8 dB versus the measured target)',
            'No use in the existing 59->59 apply API; explicit new approval and hardware test needed'
        ]
    }, curve


def exclusive_write(path, data):
    # Never overwrite the operator's previous snapshot or report.
    with open(path, 'xb') as f:
        f.write(data)


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('source', help='87-byte source Default EQ .bin')
    p.add_argument('target', help='59-byte target Custom EQ .bin')
    p.add_argument('--source-sha256', required=True, help='expected exact SHA-256 for source')
    p.add_argument('--target-sha256', required=True, help='expected exact SHA-256 for target')
    p.add_argument('--out', help='write PREVIEW .bin (never overwrites)')
    p.add_argument('--json', help='write detailed JSON report (never overwrites)')
    p.add_argument('--curve', help='write illustrative partial-response TSV (never overwrites)')
    args = p.parse_args(argv)
    try:
        source = Path(args.source).read_bytes()
        target = Path(args.target).read_bytes()
        validate_hash(source, args.source_sha256, 'source')
        validate_hash(target, args.target_sha256, 'target')
        candidate = build_preview(source, target)
        summary, curve = report(source, target, candidate)
        print(f'source.sha256={summary["source_sha256"]}')
        print(f'target.sha256={summary["target_sha256"]}')
        print(f'preview.sha256={summary["preview_sha256"]}')
        print(f'preview.preset=0x{summary["target_preset_preserved"]:02X}')
        print(f'preview.master_db={summary["preview_master_db"]:.2f}')
        print('preview.opaque_band2=unchanged')
        print('preview.high_shelf_q_band8=unchanged')
        print('preview.mapped_peaking_bands=6')
        print(f'model.rms_before_db={summary["rms_error_known_peak_model_before_db"]:.3f}')
        print(f'model.rms_preview_db={summary["rms_error_known_peak_model_preview_db"]:.3f}')
        print('warning=partial RBJ peaking model ONLY; never claim identical sound')
        print('warning=preview ONLY; NO Bluetooth or automatic writing')
        for path in (args.out, args.json, args.curve):
            if path is not None and Path(path).exists():
                raise PreviewError(f'Output already exists; refusing to overwrite: {path}')
        if len([v for v in (args.out, args.json, args.curve) if v is not None]) != len(set(v for v in (args.out, args.json, args.curve) if v is not None)):
            raise PreviewError('Output paths must be different')
        if args.out:
            exclusive_write(args.out, candidate)
            print(f'preview.file={args.out}')
        if args.json:
            exclusive_write(args.json, (json.dumps(summary, indent=2, ensure_ascii=True) + '\n').encode())
            print(f'report.file={args.json}')
        if args.curve:
            lines = ['freq_hz\tsource_known_peaks_db\ttarget_known_peaks_db\tpreview_known_peaks_db']
            lines.extend('\t'.join(f'{v:.6f}' for v in x) for x in curve)
            exclusive_write(args.curve, ('\n'.join(lines)+'\n').encode())
            print(f'curve.file={args.curve}')
        return 0
    except (PreviewError, OSError, OverflowError, ValueError, ZeroDivisionError) as e:
        print(f'EQ 87-to-59 preview: {e}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
