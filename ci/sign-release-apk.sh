#!/usr/bin/env bash
set -euo pipefail
umask 077

for required in QCY_CI_VERSION_NAME QCY_CI_VERSION_CODE QCY_RELEASE_KEYSTORE_BASE64 QCY_RELEASE_STORE_PASSWORD QCY_RELEASE_KEY_PASSWORD QCY_RELEASE_KEY_ALIAS; do
  if [[ -z "${!required:-}" ]]; then
    echo "Missing release variable / GitHub secret: $required" >&2
    exit 2
  fi
done

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" || ! -d "$sdk/build-tools" ]]; then
  echo 'Android SDK build-tools not found' >&2
  exit 2
fi
build_tools="$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
for tool in apksigner zipalign aapt; do
  [[ -x "$build_tools/$tool" ]] || { echo "Missing $tool in $build_tools" >&2; exit 2; }
done

mapfile -t apks < <(find app/build/outputs/apk/release -maxdepth 1 -type f -name '*.apk' -print)
if (( ${#apks[@]} != 1 )); then
  echo "Expected exactly one universal release APK, got ${#apks[@]}" >&2
  exit 2
fi

scratch="$(mktemp -d "${RUNNER_TEMP:-/tmp}/qcy-release.XXXXXXXX")"
trap 'rm -rf -- "$scratch"' EXIT
printf '%s' "$QCY_RELEASE_KEYSTORE_BASE64" | base64 --decode > "$scratch/release.jks"
[[ -s "$scratch/release.jks" ]] || { echo 'Decoded release keystore is empty' >&2; exit 2; }

mkdir -p dist
out="dist/qcy-srv-v${QCY_CI_VERSION_NAME}-universal.apk"
"$build_tools/zipalign" -f -p 4 "${apks[0]}" "$scratch/aligned.apk"
"$build_tools/apksigner" sign \
  --ks "$scratch/release.jks" \
  --ks-key-alias "$QCY_RELEASE_KEY_ALIAS" \
  --ks-pass env:QCY_RELEASE_STORE_PASSWORD \
  --key-pass env:QCY_RELEASE_KEY_PASSWORD \
  --out "$out" "$scratch/aligned.apk"
"$build_tools/apksigner" verify --verbose --print-certs "$out"
"$build_tools/zipalign" -c -p 4 "$out"

package_line="$("$build_tools/aapt" dump badging "$out" | grep -m1 '^package:')"
if [[ "$package_line" != *"name='cz.pitriss.qcysrv'"* \
   || "$package_line" != *"versionCode='${QCY_CI_VERSION_CODE}'"* \
   || "$package_line" != *"versionName='${QCY_CI_VERSION_NAME}'"* ]]; then
  echo "Unexpected package/version in signed release: $package_line" >&2
  exit 2
fi

(cd dist && sha256sum "$(basename "$out")" > SHA256SUMS && sha256sum -c SHA256SUMS)
printf 'Signed release ready: %s\n' "$out"
