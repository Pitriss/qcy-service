#!/usr/bin/env python3
"""Source-contract checks for per-device routing + CLI presentation; no Android SDK."""
import importlib.util
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'app/src/main/java/cz/pitriss/qcysrv'


def read(name):
    return (JAVA / name).read_text(encoding='utf-8')


class RoutingTests(unittest.TestCase):
    def test_source_identity_is_bonded_not_ble_address(self):
        gatt = read('QcyGatt.java')
        self.assertIn('pairedAddress(QcyProtocol.advertisedAddresses(company))', gatt)
        self.assertIn('deviceIdentity.rememberBonded(stableMac)', gatt)
        self.assertIn('pairedClassicAddress = stableMac;', gatt)
        self.assertNotIn('deviceIdentity.rememberBonded(result.getDevice().getAddress())', gatt)

    def test_disconnect_retains_mac_but_clears_active_eq_identity(self):
        gatt = read('QcyGatt.java')
        start = gatt.index('private void disconnect(String message)')
        end = gatt.index('public void close()', start)
        disconnect = gatt[start:end]
        self.assertIn('pairedClassicAddress = null;', disconnect)
        self.assertNotIn('deviceIdentity =', disconnect)
        self.assertNotIn('rememberBonded(', disconnect)
        self.assertIn('o.put("device_mac", deviceIdentity.mac()', gatt)

    def test_new_pair_resets_readouts_and_pending_writes(self):
        gatt = read('QcyGatt.java')
        start = gatt.index('private void resetForDifferentPair()')
        end = gatt.index('private void stopScan()', start)
        reset = gatt[start:end]
        for token in ('switchWriteState = "idle"', 'switchReconnectChecks = 0',
                      '++switchWriteToken', 'ancReadMs = 0', 'batteryReadMs = 0',
                      'lastEqState = null', 'lastDeviceInfo = null', 'switches.clear()',
                      'lastUpdate = 0'):
            self.assertIn(token, reset)
        self.assertNotIn('queue(', reset)
        self.assertNotIn('writeCharacteristic(', reset)

    def test_stale_gatt_notifications_are_ignored(self):
        gatt = read('QcyGatt.java')
        self.assertGreaterEqual(gatt.count('if (source == gatt && ready && !stopped) receive(copy)'), 2)

    def test_both_broadcasts_and_status_response_have_mac(self):
        api = read('QcyApi.java')
        recv = read('CommandReceiver.java')
        self.assertIn('intent.putExtra("device_mac", deviceMac)', api)
        self.assertIn('snapshot.putExtra("device_mac", deviceMac)', recv)
        self.assertIn('answer.putExtra("device_mac", deviceMac)', recv)
        self.assertIn('QcyApi.deviceMac(state)', recv)

    def test_pretty_status_displays_identity(self):
        spec = importlib.util.spec_from_file_location('qcy_status', ROOT / 'tools/qcy-status.py')
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        for connected, phase in ((True, 'ready'), (False, 'disconnected')):
            output = mod.render({'device_mac': 'AA:BB:CC:DD:EE:FF',
                                 'connected': connected, 'connection_phase': phase})
            self.assertIn('Sada (MAC)', output)
            self.assertIn('AA:BB:CC:DD:EE:FF', output)
            self.assertEqual('poslední rozpoznaná sada' in output, not connected)
        self.assertIn('zatím neidentifikována', mod.render({'connected': False}))


if __name__ == '__main__':
    unittest.main()
