#!/usr/bin/env python3
"""Format the QCY A30 GET_STATUS adb broadcast without changing Android's JSON API."""

import argparse
import datetime as dt
import json
import sys


def extract_status(text):
    for line in reversed(text.splitlines()):
        marker = 'data='
        if 'Broadcast completed:' not in line or marker not in line:
            continue
        value = line.split(marker, 1)[1].strip()
        candidates = [value]
        if len(value) >= 2 and value[0] == '"' and value[-1] == '"':
            candidates.append(value[1:-1])
        for candidate in candidates:
            try:
                result = json.loads(candidate)
                if isinstance(result, str):
                    result = json.loads(result)
                if isinstance(result, dict):
                    return result
            except (ValueError, TypeError):
                pass
    raise ValueError('GET_STATUS nevrátil platný JSON v odpovědi adb')


def state(value):
    if value is True:
        return 'ZAPNUTO'
    if value is False:
        return 'VYPNUTO'
    return 'NEZNÁMÉ'


def value(value, fallback='neznámé'):
    if value is True:
        return 'ano'
    if value is False:
        return 'ne'
    return fallback if value is None else str(value)


def valid_battery(value):
    return type(value) is int and 0 <= value <= 100


def percent(value, charging):
    if not valid_battery(value):
        return 'neznámé'
    return f'{value} %' + (' (nabíjí se)' if charging else '')


def battery_difference(left, right):
    """Informational percentage-point difference; no diagnosis or alarm threshold."""
    if not valid_battery(left) or not valid_battery(right):
        return 'nelze určit (chybí platný údaj L/P)'
    difference = abs(left - right)
    if difference == 0:
        return '0 p. b. (stejné nabití)'
    lower = 'levé' if left < right else 'pravé'
    return f'{difference} p. b. ({lower} má méně)'


def time_string(timestamp):
    if not isinstance(timestamp, (int, float)) or timestamp <= 0:
        return '-'
    return dt.datetime.fromtimestamp(timestamp / 1000).strftime('%H:%M:%S')


def connection_state(phase):
    translated = {
        'ready': 'připraveno',
        'scanning': 'vyhledávání',
        'connecting': 'připojování',
        'discovering': 'zjišťování služeb',
        'disconnected': 'odpojeno',
        'not_found': 'nenalezeno',
        'stopped': 'zastaveno',
    }
    if phase is None:
        return 'neznámé'
    return f"{translated.get(phase, phase)} [{phase}]"


def write_result(state_name):
    translated = {
        'verified': 'OVĚŘENO',
        'verified_after_reconnect': 'OVĚŘENO PO OPĚTOVNÉM PŘIPOJENÍ',
        'interrupted': 'PŘERUŠENO (výsledek není ověřen)',
        'verifying_after_reconnect': 'OVĚŘOVÁNÍ PO OPĚTOVNÉM PŘIPOJENÍ',
        'mismatch': 'NESOUHLASÍ',
        'mismatch_after_reconnect': 'NESOUHLASÍ PO OPĚTOVNÉM PŘIPOJENÍ',
        'read_timeout_after_reconnect': 'ČTENÍ PO OPĚTOVNÉM PŘIPOJENÍ VYPRŠELO',
        'read_error_after_reconnect': 'CHYBA ČTENÍ PO OPĚTOVNÉM PŘIPOJENÍ',
        'reconnect_check_limit': 'VYČERPÁNY POKUSY O OVĚŘENÍ',
        'queued': 've frontě',
        'sent': 'odesláno',
        'read_pending': 'probíhá čtení',
        'read_error': 'chyba čtení',
        'read_timeout': 'čtení vypršelo',
    }
    if state_name is None:
        return 'neznámé'
    label = translated.get(state_name, state_name)
    return label + (f' [{state_name}]' if label != state_name else '')


def render(status):
    out = []

    def section(title):
        out.append('')
        out.append(title)

    def row(name, body):
        out.append(f'  {name:<23} {body}')

    connected = status.get('connected') is True
    out.append('QCY MeloBuds A30 | Stav sluchátek')
    section('PŘIPOJENÍ')
    row('BLE', f"{connection_state(status.get('connection_phase'))} ({'připojeno' if connected else 'nepřipojeno'})")
    mac = status.get('device_mac')
    row('Sada (MAC)', str(mac) if mac else 'zatím neidentifikována')
    if mac and not connected:
        row('Identita', 'poslední rozpoznaná sada (nyní nepřipojena)')
    row('Vendor', value(status.get('vendor_id'), '-'))
    row('MTU', value(status.get('ble_mtu'), '-'))

    section('BATERIE' + ('' if connected else ' (poslední známé údaje, mohou být neaktuální)'))
    for name, key in [('Levé sluchátko', 'left'), ('Pravé sluchátko', 'right'), ('Pouzdro', 'case')]:
        row(name, percent(status.get('battery_' + key), status.get('battery_' + key + '_charging')))
    row('Rozdíl L/P', battery_difference(status.get('battery_left'), status.get('battery_right')))
    if status.get('battery_text') is not None:
        row('Baterie L | P', str(status['battery_text']))

    section('POTLAČENÍ HLUKU (ANC)')
    row('Režim', value(status.get('anc_mode')))
    row('Scéna', value(status.get('anc_scene')))
    strength = status.get('anc_strength')
    row('Síla', str(strength) if isinstance(strength, int) and strength >= 0 else 'neznámá')
    if not connected:
        row('Poznámka', 'ANC může být poslední známý stav')

    section('PŘEPÍNAČE' + ('' if connected else ' (stav není aktuálně dostupný)'))
    raw_values = status.get('switch_raw') or {}
    read_times = status.get('switch_read_ms') or {}
    for key, name in [
        ('ldac', 'LDAC'),
        ('multipoint', 'Multipoint'),
        ('dynamic_eq', 'Dynamické EQ'),
        ('wind_detection', 'Detekce větru'),
        ('sleep_mode', 'Režim spánku'),
    ]:
        raw = raw_values.get(key)
        read_at = read_times.get(key)
        details = f" (raw={raw if raw is not None else '-'}; čteno {time_string(read_at)})"
        row(name, state(status.get(key)) + details)
    if status.get('ldac') is True and status.get('multipoint') is False:
        row('Kompatibilita', 'LDAC a multipoint nelze na A30 použít současně')

    section('POSLEDNÍ OVLÁDACÍ PŘÍKAZY')
    switch_name = status.get('switch_set_name')
    if switch_name:
        row('Přepínač', switch_name)
        if status.get('switch_set_device_mac'):
            row('Sada příkazu', status['switch_set_device_mac'])
        row('Požadovaná hodnota', state(status.get('switch_set_requested')))
        row('Výsledek', write_result(status.get('switch_set_state')))
        row('Zápis přijat Androidem', value(status.get('switch_set_ble_accepted'), '-'))
        row('RCSP ACK', value(status.get('switch_set_ack_status'), '-'))
        row('Ověření', value(status.get('switch_set_verified'), '-'))
        row('Přečtená hodnota', value(status.get('switch_set_readback_raw'), '-'))
        current = status.get('switch_set_current_value')
        if current is not None:
            row('Později zjištěno', state(current) +
                f" (čteno {time_string(status.get('switch_set_current_read_ms'))})")
            row('Shoda s požadavkem', value(status.get('switch_set_current_matches_requested'), '-'))
            if status.get('switch_set_state') in ('read_timeout', 'read_timeout_after_reconnect'):
                row('Poznámka', 'pozdější stav není důkaz úspěchu původního zápisu')
        if status.get('switch_set_reconnect_checks'):
            row('Čtení po reconnectu', str(status['switch_set_reconnect_checks']))
    else:
        row('Přepínač', 'žádný')

    row('AI_OFF', value(status.get('ai_off_state')))
    if status.get('ai_off_state') not in (None, 'idle'):
        row('ANC ověřeno / zapsáno', f"{value(status.get('ai_off_anc_verified'))} / {value(status.get('ai_off_anc_written'))}")
        row('EQ ověřeno / zapsáno', f"{value(status.get('ai_off_dynamic_eq_verified'))} / {value(status.get('ai_off_dynamic_eq_written'))}")

    section('EKVALIZÉR / FIRMWARE')
    eq_index = status.get('eq_preset_index')
    eq_name = status.get('eq_text')
    if eq_name and eq_name not in ('Unknown', 'Unavailable'):
        row('EQ preset', f'{eq_name} (index {eq_index})')
    else:
        row('EQ preset', value(eq_index, 'nenačten'))
    row('EQ filtry', value(status.get('eq_filter_count'), 'nenačteny'))
    if status.get('eq_read_state') is not None:
        row('Načtení EQ', value(status.get('eq_read_state'), '-'))
        row('EQ čteno', time_string(status.get('eq_read_ms')))
        row('Pásma v JSON', value(len(status['eq_filters'])
                                if isinstance(status.get('eq_filters'), list) else None, '-'))
        row('Master editovatelný', value(status.get('eq_master_editable'), '-'))
    row('Záloha EQ', value(status.get('eq_backup_available')))
    row('Úprava EQ', value(status.get('eq_set_state'), '-'))
    row('EQ probe', value(status.get('eq_probe_state'), '-'))
    row('Firmware', value(status.get('firmware_version'), 'nenačten'))
    row('Stav firmwaru', value(status.get('firmware_info_state'), '-'))

    error = status.get('last_error')
    if error:
        section('POSLEDNÍ CHYBA')
        row('Chyba', str(error))
    return '\n'.join(out)


def main():
    parser = argparse.ArgumentParser(description='Formátování qcy-srv GET_STATUS')
    parser.add_argument('mode', choices=['pretty', 'json', 'compact', 'eq-text', 'battery-text'])
    args = parser.parse_args()
    body = sys.stdin.read()
    try:
        status = extract_status(body)
    except ValueError as exc:
        print(f'ERROR: {exc}', file=sys.stderr)
        print(body, file=sys.stderr)
        return 1
    if args.mode in ('eq-text', 'battery-text'):
        print(status.get(args.mode.replace('-', '_'), 'Unknown'))
    elif args.mode == 'pretty':
        print(render(status))
    elif args.mode == 'json':
        print(json.dumps(status, ensure_ascii=False, indent=2))
    else:
        print(json.dumps(status, ensure_ascii=False, separators=(',', ':')))
    return 0


if __name__ == '__main__':
    sys.exit(main())
