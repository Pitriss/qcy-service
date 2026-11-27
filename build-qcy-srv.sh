#!/bin/sh
set -eu
cd "$(dirname "$0")"
./test-protocol.sh

# Limit Gradle to half the logical CPUs available to this process (minimum 1).
cpus=$(nproc 2>/dev/null || getconf _NPROCESSORS_ONLN 2>/dev/null || printf '1\n')
case "$cpus" in
    ''|*[!0-9]*) cpus=1 ;;
esac
workers=$((cpus / 2))
[ "$workers" -ge 1 ] || workers=1
printf 'Gradle: %s dostupnych CPU, max. %s soubeznych workeru\n' "$cpus" "$workers"

if [ -x ./gradlew ]; then
    ./gradlew --no-daemon --max-workers="$workers" :app:assembleDebug
elif [ -n "${GRADLE_HOME:-}" ] && [ -x "$GRADLE_HOME/bin/gradle" ]; then
    "$GRADLE_HOME/bin/gradle" --no-daemon --max-workers="$workers" :app:assembleDebug
elif command -v gradle >/dev/null 2>&1; then
    gradle --no-daemon --max-workers="$workers" :app:assembleDebug
else
    echo 'ERROR: Gradle nenalezen (./gradlew, $GRADLE_HOME/bin/gradle ani gradle v PATH).' >&2
    exit 2
fi
out=app/build/outputs/apk/debug/app-debug.apk
[ -s "$out" ] || { echo "ERROR: chybi $out" >&2; exit 1; }
cp "$out" ./qcy-srv-debug.apk
printf 'Vysledne APK: %s\n' "$(pwd)/qcy-srv-debug.apk"
sha256sum ./qcy-srv-debug.apk
