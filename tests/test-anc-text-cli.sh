#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
temp_dir=$(mktemp -d)
trap 'rm -rf -- "$temp_dir"' EXIT
cat > "$temp_dir/adb" <<'MOCK'
#!/bin/sh
case "$*" in
  *cz.pitriss.qcysrv.GET_ANC_TEXT*)
    if [ "${TEST_ANC_INVALID:-0}" = 1 ]; then
      printf '%s\n' 'Broadcast completed: result=0'
    else
      printf 'Broadcasting: Intent { act=cz.pitriss.qcysrv.GET_ANC_TEXT }\nBroadcast completed: result=0, data="%s"\n' "${TEST_ANC_LABEL:-Noisy high}"
    fi
    ;;
  *) printf 'Unexpected fake ADB command: %s\n' "$*" >&2; exit 2 ;;
esac
MOCK
chmod 755 "$temp_dir/adb"
output=$(PATH="$temp_dir:$PATH" bash ./adb-test.sh anc-text)
[ "$output" = 'Noisy high' ] || { printf 'Unexpected ANC label: %s\n' "$output" >&2; exit 1; }
output=$(PATH="$temp_dir:$PATH" TEST_ANC_LABEL='Transp med (4/6)' bash ./adb-test.sh anc-text)
[ "$output" = 'Transp med (4/6)' ] || { printf 'Unexpected transparency label: %s\n' "$output" >&2; exit 1; }
output=$(PATH="$temp_dir:$PATH" TEST_ANC_LABEL='Unavailable' bash ./adb-test.sh anc-text)
[ "$output" = 'Unavailable' ] || { printf 'Unexpected disconnect label: %s\n' "$output" >&2; exit 1; }
if PATH="$temp_dir:$PATH" TEST_ANC_INVALID=1 bash ./adb-test.sh anc-text >"$temp_dir/out" 2>"$temp_dir/err"; then
  printf '%s\n' 'Malformed reply was accepted' >&2; exit 1
fi
printf '%s\n' 'ANC TEXT CLI PASS: 4 cases'
