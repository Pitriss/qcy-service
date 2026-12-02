#!/bin/sh
set -eu
PACKAGE=cz.pitriss.qcysrv
RECEIVER="$PACKAGE/.CommandReceiver"
TUNE_RECEIVER="$PACKAGE/.EqTuneReceiver"
# adb joins remote shell arguments. Quote each user-supplied catalog value.
catalog_arg() {
  printf "'"
  printf '%s' "$1" | sed "s/'/'\\\\''/g"
  printf "'"
}
guarded_eq_request() {
  action=$1
  shift
  answer=$(adb shell am broadcast -n "$TUNE_RECEIVER" -a "$PACKAGE.$action" "$@")
  printf '%s\n' "$answer" | python3 -B "$(dirname "$0")/tools/qcy-status.py" json
}
eq_edit_request() {
  action=$1
  shift
  result=$(guarded_eq_request "EQ_EDIT_$action" "$@")
  printf '%s\n' "$result" | python3 -c '
import json, sys
text = sys.stdin.read()
result = json.loads(text)
if result.get("request_error"):
    print(result["request_error"], file=sys.stderr)
    sys.exit(1)
print(text, end="")
'
}
case "${1:-help}" in
  install)
    apk="${2:-./qcy-srv-debug.apk}"
    adb install -r "$apk"
    adb shell pm grant "$PACKAGE" android.permission.BLUETOOTH_CONNECT
    adb shell pm grant "$PACKAGE" android.permission.BLUETOOTH_SCAN
    adb shell pm grant "$PACKAGE" android.permission.POST_NOTIFICATIONS
    ;;
  start) adb shell am start-foreground-service -n "$PACKAGE/.QcyService" ;;
  stop) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.STOP" ;;
  status|status-json|status-compact|status-raw)
    answer=$(adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_STATUS")
    if [ "$1" = status-raw ]; then
      printf '%s\n' "$answer"
    else
      case "$1" in
        status) mode=pretty ;;
        status-json) mode=json ;;
        *) mode=compact ;;
      esac
      printf '%s\n' "$answer" | python3 "$(dirname "$0")/tools/qcy-status.py" "$mode"
    fi
    ;;
  anc-text)
    answer=$(adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_ANC_TEXT")
    case "$answer" in
      *'data="'*'"'*) printf '%s\n' "$answer" | sed -n 's/^Broadcast completed:.*data="\([^"]*\)".*$/\1/p' ;;
      *) printf '%s\n' "$answer" >&2; exit 1 ;;
    esac
    ;;
  eq-text|battery-text)
    answer=$(adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_STATUS")
    printf '%s\n' "$answer" | python3 "$(dirname "$0")/tools/qcy-status.py" "$1"
    ;;
  eq-presets)
    shift
    [ "$#" -ge 1 ] || { echo 'Use: bash ./adb-test.sh eq-presets <MAC> [--catalog FILE] [--target-master CENTI_DB] [--reserve CENTI_DB]' >&2; exit 2; }
    answer=$(adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_STATUS")
    printf '%s\n' "$answer" | python3 -B "$(dirname "$0")/tools/qcy-eq-presets.py" --adb-status "$@"
    ;;
  eq-catalog)
    operation=${2:-}
    address=${3:-}
    case "$operation:$#" in
      activate:7)
        [ "$7" = APPLY_CATALOG_EQ ] || { echo 'Použití: bash ./adb-test.sh eq-catalog activate <MAC> <ID> <REVISION> <PROFILE_SHA256> APPLY_CATALOG_EQ' >&2; exit 2; }
        guarded_eq_request EQ_CATALOG_ACTIVATE --es target_mac "$(catalog_arg "$address")" \
          --es profile_id "$(catalog_arg "$4")" --es profile_revision "$(catalog_arg "$5")" \
          --es profile_sha256 "$(catalog_arg "$6")" --es confirmation "$7"
        exit ;;
      activation-status:2)
        guarded_eq_request EQ_CATALOG_ACTIVATION_STATUS
        exit ;;
      status:3)
        answer=$(adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_STATUS" --es catalog_mac "$(catalog_arg "$address")")
        printf '%s\n' "$answer" | python3 -B "$(dirname "$0")/tools/qcy-status.py" json
        exit ;;
      list:3|export:4|preview:4|apply:4) set -- "${4:-}" ;;
      list:4) set -- '' --es target_master_centi_db "$(catalog_arg "$4")" ;;
      preview:5) set -- "$4" --es target_master_centi_db "$(catalog_arg "$5")" ;;
      save-as:5) set -- '' --es name "$(catalog_arg "$4")" --es sha256 "$(catalog_arg "$5")" ;;
      rename:6) set -- "$4" --es revision "$(catalog_arg "$5")" --es name "$(catalog_arg "$6")" ;;
      delete:7) set -- "$4" --es revision "$(catalog_arg "$5")" --es sha256 "$(catalog_arg "$6")" --es origin "$(catalog_arg "$7")" ;;
      import:4) set -- '' --es archive "$(catalog_arg "$4")" ;;
      *)
        echo 'Použití: bash ./adb-test.sh eq-catalog status|list|save-as|rename|delete|export|import|preview|apply <MAC> [args] nebo activate <MAC> <ID> <REVISION> <PROFILE_SHA256> APPLY_CATALOG_EQ nebo activation-status' >&2
        exit 2 ;;
    esac
    id=$1
    shift
    if [ -n "$id" ]; then set -- --es id "$(catalog_arg "$id")" "$@"; fi
    answer=$(adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.EQ_CATALOG" --es operation "$operation" --es device_mac "$(catalog_arg "$address")" "$@")
    printf '%s\n' "$answer" | python3 -B "$(dirname "$0")/tools/qcy-status.py" json
    ;;
  refresh) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.REFRESH" ;;
  eq) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_EQ" ;;
  eq-capacity) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_EQ_CAPACITY" ;;
  eq-left) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_EQ_LEFT" ;;
  eq-right) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_EQ_RIGHT" ;;
  eq-edit-plan)
    [ "$#" -ge 4 ] || { echo 'Použití: bash ./adb-test.sh eq-edit-plan <MAC> <aktuální SHA256> <band:pole:hodnota> [další editace...]' >&2; exit 2; }
    target=$2
    current=$3
    shift 3
    eq_edit_request PLAN --es target_mac "$(catalog_arg "$target")" \
      --es current_sha256 "$(catalog_arg "$current")" --es edits "$(catalog_arg "$*")"
    ;;
  eq-edit-apply)
    [ "$#" -eq 5 ] && [ "$5" = APPLY_CUSTOM_EQ ] || { echo 'Použití: bash ./adb-test.sh eq-edit-apply <MAC> <baseline SHA256> <candidate SHA256> APPLY_CUSTOM_EQ' >&2; exit 2; }
    eq_edit_request APPLY --es target_mac "$(catalog_arg "$2")" \
      --es baseline_sha256 "$(catalog_arg "$3")" --es candidate_sha256 "$(catalog_arg "$4")" --es confirmation "$5"
    ;;
  eq-edit-status)
    [ "$#" -eq 1 ] || { echo 'Použití: bash ./adb-test.sh eq-edit-status' >&2; exit 2; }
    eq_edit_request STATUS
    ;;
  eq-edit-history)
    [ "$#" -eq 2 ] || { echo 'Použití: bash ./adb-test.sh eq-edit-history <MAC>' >&2; exit 2; }
    eq_edit_request HISTORY --es target_mac "$(catalog_arg "$2")"
    ;;
  eq-edit-restore)
    [ "$#" -eq 5 ] && [ "$5" = RESTORE_CUSTOM_EQ ] || { echo 'Použití: bash ./adb-test.sh eq-edit-restore <MAC> <aktuální SHA256> <backup SHA256> RESTORE_CUSTOM_EQ' >&2; exit 2; }
    eq_edit_request RESTORE --es target_mac "$(catalog_arg "$2")" \
      --es current_sha256 "$(catalog_arg "$3")" --es backup_sha256 "$(catalog_arg "$4")" --es confirmation "$5"
    ;;
  eq-tune-status)
    answer=$(bash "$0" status-json)
    printf '%s\n' "$answer" | python3 -c '
import json, sys
status = json.load(sys.stdin)
fields = ("connected", "connection_phase", "device_mac", "firmware_version",
          "firmware_vid", "firmware_pid", "ble_mtu", "eq_preset_index",
          "eq_payload_bytes", "eq_snapshot_sha256", "eq_read_ms", "eq_read_state")
result = {key: status.get(key) for key in fields}
result.update({key: value for key, value in status.items() if key.startswith("eq_tune_")})
if not status.get("connected"):
    result["eq_tune_apply_enabled"] = False
result["tune_transaction"] = (
    {key[11:]: value for key, value in status.items() if key.startswith("eq_copy_tx_")}
    if status.get("eq_copy_tx_mode") == "mm_v2_tune" else None
)
print(json.dumps(result, indent=2))
'
    ;;
  eq-tune-plan)
    [ "$#" -eq 2 ] || { echo 'Použití: bash ./adb-test.sh eq-tune-plan <spárovaná cílová MAC>' >&2; exit 2; }
    adb shell am broadcast -n "$TUNE_RECEIVER" -a "$PACKAGE.EQ_TUNE_PREPARE" --es target_mac "$(catalog_arg "$2")"
    ;;
  eq-tune-apply)
    [ "$#" -eq 5 ] && [ "$5" = APPLY_MM_V2_TO_MY_A30 ] || { echo 'Použití: bash ./adb-test.sh eq-tune-apply <cílová MAC> <SHA256 v1> <SHA256 v2> APPLY_MM_V2_TO_MY_A30' >&2; exit 2; }
    adb shell am broadcast -n "$TUNE_RECEIVER" -a "$PACKAGE.EQ_TUNE_APPLY" --es target_mac "$(catalog_arg "$2")" --es baseline_sha256 "$(catalog_arg "$3")" --es candidate_sha256 "$(catalog_arg "$4")" --es confirmation "$5"
    ;;
  eq-tune-restore)
    [ "$#" -eq 4 ] && [ "$4" = RESTORE_MM_V1_TO_MY_A30 ] || { echo 'Použití: bash ./adb-test.sh eq-tune-restore <cílová MAC> <SHA256 z čerstvého čtení> RESTORE_MM_V1_TO_MY_A30' >&2; exit 2; }
    adb shell am broadcast -n "$TUNE_RECEIVER" -a "$PACKAGE.EQ_TUNE_RESTORE" --es target_mac "$(catalog_arg "$2")" --es current_sha256 "$(catalog_arg "$3")" --es confirmation "$4"
    ;;
  eq-copy-plan)
    [ "$#" -eq 6 ] || { echo 'Use: bash ./adb-test.sh eq-copy-plan <source_MAC> <target_MAC> <source_59b.bin> <source_sha256> <target_sha256>' >&2; exit 2; }
    [ -f "$4" ] && [ "$(wc -c < "$4")" -eq 59 ] || { echo 'Source snapshot must be an existing 59-byte file' >&2; exit 2; }
    [ "$(sha256sum "$4" | cut -d ' ' -f 1)" = "$(printf '%s' "$5" | tr '[:upper:]' '[:lower:]')" ] || { echo 'Source file SHA-256 does not match argument' >&2; exit 2; }
    eq_copy_hex=$(od -An -v -tx1 "$4" | tr -d '[:space:]')
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.EQ_COPY_PREPARE" --es source_mac "$2" --es target_mac "$3" --es source_hex "$eq_copy_hex" --es source_sha256 "$5" --es target_sha256 "$6"
    ;;
  eq-copy-apply)
    [ "$#" -eq 4 ] || { echo 'Use: bash ./adb-test.sh eq-copy-apply <target_MAC> <target_sha256> <candidate_sha256>' >&2; exit 2; }
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.EQ_COPY_APPLY" --es target_mac "$2" --es target_sha256 "$3" --es candidate_sha256 "$4"
    ;;
  eq-copy-restore)
    [ "$#" -eq 5 ] || { echo 'Use: bash ./adb-test.sh eq-copy-restore <target_MAC> <preset_integer> <current_sha256> <backup_sha256>' >&2; exit 2; }
    case "$3" in ''|*[!0-9]*) echo 'Preset must be a decimal integer (129..254)' >&2; exit 2;; esac
    [ "$3" -ge 129 ] && [ "$3" -le 254 ] || { echo 'Preset must be 129..254' >&2; exit 2; }
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.EQ_COPY_RESTORE" --es target_mac "$2" --ei preset "$3" --es current_sha256 "$4" --es backup_sha256 "$5"
    ;;
  eq-87to59-plan)
    [ "$#" -eq 6 ] || { echo 'Use: bash ./adb-test.sh eq-87to59-plan <source_MAC> <target_MAC> <source_87b.bin> <source_sha256> <target_sha256>' >&2; exit 2; }
    [ -f "$4" ] && [ "$(wc -c < "$4")" -eq 87 ] || { echo 'Source must be exactly 87 bytes' >&2; exit 2; }
    [ "$(sha256sum "$4" | cut -d ' ' -f 1)" = "$(printf '%s' "$5" | tr '[:upper:]' '[:lower:]')" ] || { echo '87-byte source SHA-256 mismatch' >&2; exit 2; }
    eq_source_hex=$(od -An -v -tx1 "$4" | tr -d '[:space:]')
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.EQ_87TO59_PREPARE" --es source_mac "$2" --es target_mac "$3" --es source_hex "$eq_source_hex" --es source_sha256 "$5" --es target_sha256 "$6"
    ;;
  eq-87to59-apply)
    [ "$#" -eq 5 ] && [ "$5" = ACK_GAIN_INCREASE ] || { echo 'Use: bash ./adb-test.sh eq-87to59-apply <target_MAC> <target_sha256> <candidate_sha256> ACK_GAIN_INCREASE' >&2; exit 2; }
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.EQ_87TO59_APPLY" --es target_mac "$2" --es target_sha256 "$3" --es candidate_sha256 "$4" --ez acknowledge_gain_risk true
    ;;
  device-info) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.GET_DEVICE_INFO" ;;
  eq-set)
    [ "$#" -eq 5 ] || { echo 'Use: bash ./adb-test.sh eq-set <band 1..12|0> <freq|gain|q|master> <integer centi-units> <expected_sha256> (master: band 0, -1500..-1200)' >&2; exit 2; }
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.SET_EQ" --ei band "$2" --es field "$3" --ei value "$4" --es expected_sha256 "$5"
    ;;
  eq-match-first)
    [ "$#" -eq 1 ] || { echo 'Use: bash ./adb-test.sh eq-match-first' >&2; exit 2; }
    source_file=.tmp/qcy-eq-first-C4339617CFB5.bin
    source_hash=b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1
    target_hash=f83f3d501491a0f79843abd1703a0d803aa75b3152f510b8bd5f4f9d92bedaf7
    target_mac=C4:33:96:15:0C:E3
    [ -f "$source_file" ] || { echo 'Source EQ snapshot missing from .tmp/' >&2; exit 1; }
    [ "$(sha256sum "$source_file" | cut -d ' ' -f 1)" = "$source_hash" ] || { echo 'Source EQ hash differs' >&2; exit 1; }
    source_hex=$(od -An -v -tx1 "$source_file" | tr -d '[:space:]')
    [ "${#source_hex}" -eq 174 ] || { echo 'Source EQ must be 87 bytes' >&2; exit 1; }
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.MATCH_EQ_FIRST" --es target_mac "$target_mac" --es expected_sha256 "$target_hash" --es source_sha256 "$source_hash" --es source_hex "$source_hex"
    ;;
  eq-probe)
    [ "$#" -eq 2 ] || { echo 'Use: bash ./adb-test.sh eq-probe <sha256 of saved 87-byte EQ>' >&2; exit 2; }
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.PROBE_EQ" --es expected_sha256 "$2"
    ;;
  eq-restore) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.RESTORE_EQ_BACKUP" ;;
  anc) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.SET_ANC" --es mode anc --es scene "${2:-noisy}" --ei strength "${3:-2}" ;;
  transparency) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.SET_ANC" --es mode transparency --ei strength "${2:-4}" ;;
  off) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.SET_ANC" --es mode off ;;
  anc-target)
    [ "$#" -ge 4 ] && [ "$#" -le 5 ] || { echo 'Use: bash ./adb-test.sh anc-target <MAC> anc|transparency|off <strength> [scene]' >&2; exit 2; }
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.SET_ANC_FOR_DEVICE" --es target_mac "$2" --es mode "$3" --es scene "${5:-noisy}" --ei strength "$4"
    ;;
  ai-off) adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.AI_OFF" ;;
  switch)
    [ "$#" -eq 3 ] || { echo 'Use: bash ./adb-test.sh switch ldac|multipoint|wind_detection|dynamic_eq|sleep_mode true|false' >&2; exit 2; }
    adb shell am broadcast -n "$RECEIVER" -a "$PACKAGE.SET_SWITCH" --es name "$2" --ez enabled "$3"
    ;;
  log) adb logcat -v time -s QcySrv ;;
  *)
    printf '%s\n' 'Editor custom EQ: eq-edit-plan <MAC> <aktuální SHA256> 8:gain:700 [další editace...] | eq-edit-apply <MAC> <baseline SHA256> <candidate SHA256> APPLY_CUSTOM_EQ | eq-edit-status | eq-edit-history <MAC> | eq-edit-restore <MAC> <aktuální SHA256> <backup SHA256> RESTORE_CUSTOM_EQ'
    printf '%s\n' 'Ladění mm: eq-tune-status | eq-tune-plan <cílová MAC> | eq-tune-apply <cílová MAC> <SHA256 v1> <SHA256 v2> APPLY_MM_V2_TO_MY_A30 | eq-tune-restore <cílová MAC> <čerstvý SHA256> RESTORE_MM_V1_TO_MY_A30'
    printf '%s\n' 'EQ katalog Android: bash ./adb-test.sh eq-catalog status|list|save-as|rename|delete|export|import|preview|apply <MAC> [args]'
    printf '%s\n' 'Aktivace EQ: eq-catalog activate <MAC> <ID> <REVISION> <PROFILE_SHA256> APPLY_CATALOG_EQ | eq-catalog activation-status'
    printf '%s\n' 'EQ inventura: bash ./adb-test.sh eq-presets <MAC> [--catalog FILE] [--target-master CENTI_DB] [--reserve CENTI_DB]'
    printf '%s\n' 'Pouziti: bash ./adb-test.sh install [APK] | start | status | status-json | status-compact | status-raw | anc-text | eq-text | battery-text | refresh | eq | eq-capacity | eq-left | eq-right | eq-87to59-plan <source_MAC> <target_MAC> <source_87b.bin> <source_sha256> <target_sha256> | eq-87to59-apply <target_MAC> <target_sha256> <candidate_sha256> ACK_GAIN_INCREASE | eq-copy-apply <target_MAC> <target_sha256> <candidate_sha256> | eq-copy-restore <target_MAC> <preset> <current_sha256> <backup_sha256> | eq-copy-plan <source_MAC> <target_MAC> <source_59b.bin> <source_sha256> <target_sha256> | device-info | eq-set <band|0> <freq|gain|q|master> <value> <sha256> | eq-match-first | eq-probe <sha256> | eq-restore | anc [scene [0..2]] | transparency [0..6] | off | anc-target <MAC> <mode> <strength> [scene] | switch <name> <true|false> | ai-off | log | stop'
    ;;
esac
