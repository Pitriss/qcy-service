#!/usr/bin/env python3
"""Offline tests of human status / machine JSON, without adb or earbuds."""
import json
import os
import tempfile
from pathlib import Path
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[1]
FORMATTER = ROOT / 'tools' / 'qcy-status.py'


def run_formatter(data, mode='pretty'):
    return subprocess.run([sys.executable, str(FORMATTER), mode], input=data,
                          encoding='utf-8', capture_output=True)


class FormatterTests(unittest.TestCase):
    def setUp(self):
        self.status = {
            'connected': True, 'connection_phase': 'ready', 'vendor_id': '0x8076',
            'ble_mtu': 247, 'battery_left': 90, 'battery_right': 100, 'battery_case': 85,
            'battery_left_charging': False, 'battery_right_charging': False,
            'battery_case_charging': False,
            'anc_mode': 'anc', 'anc_scene': 'noisy', 'anc_strength': 2,
            'ldac': True, 'multipoint': False, 'dynamic_eq': False,
            'wind_detection': False, 'sleep_mode': False,
            'switch_raw': {'ldac': 1, 'multipoint': 0, 'dynamic_eq': 0,
                           'wind_detection': 0, 'sleep_mode': 2},
            'switch_read_ms': {'ldac': 1795677934549, 'multipoint': 1795677934641,
                               'dynamic_eq': 1795677934819, 'wind_detection': 1795677934864,
                               'sleep_mode': 1795677934999},
            'switch_set_name': 'ldac', 'switch_set_requested': True,
            'switch_set_state': 'verified_after_reconnect', 'switch_set_ble_accepted': True,
            'switch_set_ack_status': 0, 'switch_set_verified': True,
            'switch_set_readback_raw': 1, 'switch_set_reconnect_checks': 1,
            'ai_off_state': 'idle', 'eq_backup_available': False,
            'last_error': '',
        }
        # Android shell output observed on Moto G84 has a quoted but not escaped JSON body.
        self.unescaped = 'Broadcasting: Intent { act=GET_STATUS }\n' + \
            'Broadcast completed: result=0, data="' + json.dumps(self.status) + '"\n'

    def test_human_readable_status(self):
        result = run_formatter(self.unescaped)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('PŘIPOJENÍ', result.stdout)
        self.assertIn('BATERIE', result.stdout)
        self.assertIn('LDAC', result.stdout)
        self.assertIn('raw=1', result.stdout)
        self.assertIn('verified_after_reconnect', result.stdout)
        self.assertIn('Multipoint', result.stdout)
        self.assertIn('LDAC a multipoint nelze', result.stdout)

    def test_battery_difference_left_lower(self):
        self.status.update(battery_left=80, battery_right=100)
        result = run_formatter('Broadcast completed: result=0, data="' + json.dumps(self.status) + '"')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('Rozdíl L/P', result.stdout)
        self.assertIn('20 p. b. (levé má méně)', result.stdout)

    def test_battery_difference_right_lower(self):
        self.status.update(battery_left=100, battery_right=70)
        result = run_formatter('Broadcast completed: result=0, data="' + json.dumps(self.status) + '"')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('30 p. b. (pravé má méně)', result.stdout)

    def test_battery_difference_equal(self):
        self.status.update(battery_left=100, battery_right=100)
        result = run_formatter('Broadcast completed: result=0, data="' + json.dumps(self.status) + '"')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('0 p. b. (stejné nabití)', result.stdout)

    def test_battery_difference_unknown(self):
        for level in (-1, None, 101, True):
            with self.subTest(level=level):
                self.status.update(battery_left=level, battery_right=100)
                result = run_formatter('Broadcast completed: result=0, data="' + json.dumps(self.status) + '"')
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn('nelze určit (chybí platný údaj L/P)', result.stdout)

    def test_battery_difference_disconnected_marked_stale(self):
        self.status.update(connected=False, connection_phase='disconnected',
                           battery_left=80, battery_right=100)
        result = run_formatter('Broadcast completed: result=0, data="' + json.dumps(self.status) + '"')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('poslední známé údaje, mohou být neaktuální', result.stdout)
        self.assertIn('20 p. b. (levé má méně)', result.stdout)

    def test_escaped_android_shell_json(self):
        escaped = 'Broadcast completed: result=0, data=' + json.dumps(json.dumps(self.status))
        result = run_formatter(escaped, 'json')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout), self.status)

    def test_raw_json_for_automation(self):
        result = run_formatter(self.unescaped, 'compact')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout), self.status)
        self.assertEqual(result.stdout.count('\n'), 1)

    def test_disconnected_unknown_not_false(self):
        self.status.update(connected=False, connection_phase='scanning', ldac=None)
        self.status['switch_raw']['ldac'] = None
        output = run_formatter('Broadcast completed: result=0, data="' + json.dumps(self.status) + '"')
        self.assertEqual(output.returncode, 0, output.stderr)
        self.assertIn('NEZNÁMÉ (raw=-', output.stdout)
        self.assertIn('nepřipojeno', output.stdout)

    def test_v17_human_eq_and_battery(self):
        self.status.update(eq_preset_index=1, eq_text='Default',
                           battery_text='30% | 50%')
        raw = 'Broadcast completed: result=0, data="' + json.dumps(self.status) + '"'
        result = run_formatter(raw)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('Default (index 1)', result.stdout)
        self.assertIn('30% | 50%', result.stdout)
        self.assertEqual(run_formatter(raw, 'eq-text').stdout.strip(), 'Default')
        self.assertEqual(run_formatter(raw, 'battery-text').stdout.strip(), '30% | 50%')

    def test_v17_human_unknown(self):
        self.status.update(eq_preset_index=None, eq_text='Unknown',
                           battery_text='Unavailable')
        raw = 'Broadcast completed: result=0, data="' + json.dumps(self.status) + '"'
        self.assertEqual(run_formatter(raw, 'eq-text').stdout.strip(), 'Unknown')
        self.assertEqual(run_formatter(raw, 'battery-text').stdout.strip(), 'Unavailable')

    def test_v17_adb_text_commands(self):
        with tempfile.TemporaryDirectory(prefix='qcy-v17-adb-') as directory:
            fake_adb = Path(directory) / 'adb'
            self.status.update(eq_preset_index=1, eq_text='Default',
                               battery_text='30% | 50%')
            fixture = Path(directory) / 'status.txt'
            fixture.write_text('Broadcast completed: result=0, data="' +
                               json.dumps(self.status) + '"\n')
            fake_adb.write_text('#!/bin/sh\ncat "' + str(fixture) + '"\n')
            fake_adb.chmod(0o755)
            env = os.environ.copy()
            env['PATH'] = directory + os.pathsep + env.get('PATH', '')
            for mode, expected in [('eq-text', 'Default'),
                                   ('battery-text', '30% | 50%')]:
                with self.subTest(mode=mode):
                    result = subprocess.run(['bash', str(ROOT / 'adb-test.sh'), mode],
                                            cwd=ROOT, env=env, capture_output=True,
                                            encoding='utf-8')
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(result.stdout.strip(), expected)

    def test_corrupt_reply_is_error(self):
        output = run_formatter('Broadcast completed: result=0, data="INVALID"')
        self.assertNotEqual(output.returncode, 0)
        self.assertIn('ERROR:', output.stderr)

    def test_empty_response_is_error(self):
        output = run_formatter('')
        self.assertNotEqual(output.returncode, 0)

    def test_eq_edit_cli_intent_arguments_and_busy(self):
        mac = '02:00:00:00:00:01'
        baseline = 'a' * 64
        candidate = 'b' * 64
        with tempfile.TemporaryDirectory(prefix='qcy-adb-edit-') as directory:
            fake_adb = Path(directory) / 'adb'
            fake_adb.write_text("""#!/usr/bin/env python3
import json, os, shlex, sys
args = sys.argv[1:]
assert args[:5] == ['shell', 'am', 'broadcast', '-n', 'cz.pitriss.qcysrv/.EqTuneReceiver']
assert args[5] == '-a'
action = args[6].split('.')[-1]
extras = {}
for offset in range(7, len(args), 3):
    prefix, key, value = args[offset:offset+3]
    assert prefix == '--es'
    extras[key], = shlex.split(value)
result = {'action': action, 'extras': extras}
if os.environ.get('QCY_TEST_BUSY') == '1':
    result = {'request_error': 'another BLE operation is active'}
print('Broadcast completed: result=0, data="' + json.dumps(result) + '"')
""")
            fake_adb.chmod(0o755)
            env = dict(os.environ, PATH=directory + os.pathsep + os.environ.get('PATH', ''))

            def call(args):
                return subprocess.run(['bash', str(ROOT / 'adb-test.sh'), *args],
                                      cwd=ROOT, env=env, capture_output=True, encoding='utf-8')

            for command, args, suffix, extras in [
                ('plan', [mac, baseline, '8:gain:700', '0:master:-1400'], 'PLAN',
                 {'target_mac': mac, 'current_sha256': baseline, 'edits': '8:gain:700 0:master:-1400'}),
                ('apply', [mac, baseline, candidate, 'APPLY_CUSTOM_EQ'], 'APPLY',
                 {'target_mac': mac, 'baseline_sha256': baseline, 'candidate_sha256': candidate,
                  'confirmation': 'APPLY_CUSTOM_EQ'}),
                ('status', [], 'STATUS', {}),
                ('history', [mac], 'HISTORY', {'target_mac': mac}),
                ('restore', [mac, candidate, baseline, 'RESTORE_CUSTOM_EQ'], 'RESTORE',
                 {'target_mac': mac, 'current_sha256': candidate, 'backup_sha256': baseline,
                  'confirmation': 'RESTORE_CUSTOM_EQ'}),
            ]:
                with self.subTest(command=command):
                    result = call(['eq-edit-' + command, *args])
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(json.loads(result.stdout), {'action': 'EQ_EDIT_' + suffix, 'extras': extras})
            self.assertEqual(call(['eq-edit-apply', mac, baseline, candidate, 'yes']).returncode, 2)
            self.assertEqual(call(['eq-edit-restore', mac, candidate, baseline, 'yes']).returncode, 2)
            self.assertEqual(call(['eq-edit-plan', mac, baseline]).returncode, 2)
            env['QCY_TEST_BUSY'] = '1'
            busy = call(['eq-edit-apply', mac, baseline, candidate, 'APPLY_CUSTOM_EQ'])
            self.assertEqual(busy.returncode, 1)
            self.assertIn('active', busy.stderr)

    def test_adb_helper_status_and_status_raw(self):
        with tempfile.TemporaryDirectory(prefix='qcy-adb-test-') as directory:
            fake_adb = Path(directory) / 'adb'
            # Simpler fixture injection for an Android-like broadcast.
            fixture = Path(directory) / 'status.txt'
            fixture.write_text(self.unescaped)
            fake_adb.write_text('#!/bin/sh\ncat "' + str(fixture) + '"\n')
            fake_adb.chmod(0o755)
            env = os.environ.copy()
            env['PATH'] = directory + os.pathsep + env.get('PATH', '')
            pretty = subprocess.run(['bash', str(ROOT / 'adb-test.sh'), 'status'],
                                     cwd=ROOT, env=env, capture_output=True, encoding='utf-8')
            self.assertEqual(pretty.returncode, 0, pretty.stderr)
            self.assertIn('PŘEPÍNAČE', pretty.stdout)
            raw = subprocess.run(['bash', str(ROOT / 'adb-test.sh'), 'status-raw'],
                                 cwd=ROOT, env=env, capture_output=True, encoding='utf-8')
            self.assertEqual(raw.returncode, 0, raw.stderr)
            self.assertIn('Broadcast completed: result=0, data=', raw.stdout)


if __name__ == '__main__':
    unittest.main()
