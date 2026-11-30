#!/usr/bin/env python3
"""Offline regression tests for tools/qcy-eq-87to59-preview.py. No BLE access."""

import importlib.util
import pathlib
import struct
import sys
import unittest

TOOL = pathlib.Path(__file__).resolve().parents[1] / 'tools' / 'qcy-eq-87to59-preview.py'
spec = importlib.util.spec_from_file_location('qcy_eq_preview', TOOL)
app = importlib.util.module_from_spec(spec)
spec.loader.exec_module(app)

SOURCE87 = bytes.fromhex('0124FA1400B4FB410002A00088FA500002EE02D4FE64000290010CFE5A0002540BE204500002401FFA002C01021027C800960003F32F9001C800027017C800640002605400004600022800000046000750460000460008')
TARGET59 = bytes.fromhex('82B4F61400B4FB5000021F000CFE4600FFA00024FA3C00025E0138FF640002EE02D4FE640002540BE204500002401F2C012C010210275802960005')
EXPECTED_SOURCE_SHA = 'b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1'
EXPECTED_TARGET_SHA = '662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a'


class OfflinePreviewTest(unittest.TestCase):
    def test_reference_hashes_and_sizes(self):
        self.assertEqual(len(SOURCE87), 87)
        self.assertEqual(len(TARGET59), 59)
        self.assertEqual(app.digest(SOURCE87), EXPECTED_SOURCE_SHA)
        self.assertEqual(app.digest(TARGET59), EXPECTED_TARGET_SHA)

    def test_candidate_exact_only_mapped_fields(self):
        src = bytes(SOURCE87)
        dst = bytes(TARGET59)
        c = app.build_preview(src, dst)
        self.assertEqual(len(c), 59)
        self.assertEqual(app.digest(c), 'e73178ba3d1e782e11da5677640a6558aec038fef2eb53a6fc332eeb92050b34')
        self.assertEqual(c[0], dst[0])
        self.assertEqual(c[1:3], src[1:3])
        self.assertEqual(c[10:17], dst[10:17])  # opaque band 2
        self.assertEqual(c[52:59], dst[52:59])  # high shelf-Q band 8
        for si, ti in zip(app.SOURCE_TYPE2_MAP, app.TARGET_TYPE2_MAP):
            self.assertEqual(c[3+ti*7:3+ti*7+6], src[3+si*7:3+si*7+6])
            self.assertEqual(c[3+ti*7+6], dst[3+ti*7+6])
        self.assertEqual(src, SOURCE87)
        self.assertEqual(dst, TARGET59)

    def test_sha_mismatch_must_reject(self):
        with self.assertRaises(app.PreviewError):
            app.validate_hash(SOURCE87, EXPECTED_TARGET_SHA, 'source')

    def test_wrong_filter_types_rejected(self):
        target = bytearray(TARGET59)
        target[16] = 2
        with self.assertRaises(app.PreviewError):
            app.build_preview(SOURCE87, bytes(target))

    def test_wrong_input_length_rejected(self):
        with self.assertRaises(app.PreviewError):
            app.build_preview(SOURCE87[:52], TARGET59)
        with self.assertRaises(app.PreviewError):
            app.build_preview(SOURCE87, TARGET59[:52])

    def test_source_advanced_filter_mismatch_rejected(self):
        source = bytearray(SOURCE87)
        source[-1] = 2
        with self.assertRaises(app.PreviewError):
            app.build_preview(bytes(source), TARGET59)

    def test_wrong_source_preset_rejected(self):
        source = bytearray(SOURCE87)
        source[0] = 0x81
        with self.assertRaises(app.PreviewError):
            app.build_preview(bytes(source), TARGET59)

    def test_candidate_ranges(self):
        candidate = app.build_preview(SOURCE87, TARGET59)
        app.check_candidate_bounds(candidate)
        invalid = bytearray(candidate)
        struct.pack_into('<h', invalid, 1, -3200)
        with self.assertRaises(app.PreviewError):
            app.check_candidate_bounds(bytes(invalid))

    def test_partial_model_and_determinism(self):
        c1 = app.build_preview(SOURCE87, TARGET59)
        c2 = app.build_preview(SOURCE87, TARGET59)
        self.assertEqual(c1, c2)
        before, after, samples, curve = app.metrics(SOURCE87, TARGET59, c1)
        self.assertEqual(len(curve), 241)
        self.assertGreater(before, after)
        self.assertGreater(after, 0)
        self.assertTrue('2900' in samples)

    def test_exclusive_write_never_overwrites(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            out = pathlib.Path(d) / 'candidate.bin'
            c = app.build_preview(SOURCE87, TARGET59)
            app.exclusive_write(out, c)
            self.assertEqual(out.read_bytes(), c)
            with self.assertRaises(FileExistsError):
                app.exclusive_write(out, b'bogus')
            self.assertEqual(out.read_bytes(), c)


if __name__ == '__main__':
    unittest.main()
