#!/usr/bin/env bash
# Unprivileged setup for Android SDK + NDK + Gradle on Debian.
# Run in a terminal to review and accept Android SDK licences interactively.
set -euo pipefail
cd "$(dirname "$0")"
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/.local/share/android-sdk}}"
GRADLE_VERSION=8.9
mkdir -p .tmp .log "$SDK_ROOT/cmdline-tools"
if [ ! -x "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]; then
  printf 'Downloading official Android SDK command-line tools...\n'
  curl --fail --location --retry 2 --silent --show-error \
    'https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip' \
    --output .tmp/commandlinetools-linux.zip
  mkdir -p .tmp/sdk-commandline-tools
  unzip -q -o .tmp/commandlinetools-linux.zip -d .tmp/sdk-commandline-tools
  mv .tmp/sdk-commandline-tools/cmdline-tools "$SDK_ROOT/cmdline-tools/latest"
fi
SDKMANAGER="$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
printf '\nAndroid SDK licences require your approval.\n'
"$SDKMANAGER" --sdk_root="$SDK_ROOT" --licenses
"$SDKMANAGER" --sdk_root="$SDK_ROOT" \
  'platforms;android-35' 'build-tools;35.0.0' 'platform-tools' \
  'ndk;27.2.12479018' 'cmake;3.22.1'
if [ ! -x ".tmp/gradle/gradle-${GRADLE_VERSION}/bin/gradle" ]; then
  printf 'Downloading official Gradle %s...\n' "$GRADLE_VERSION"
  mkdir -p .tmp/gradle
  curl --fail --location --retry 2 --silent --show-error \
    "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" \
    --output ".tmp/gradle-${GRADLE_VERSION}-bin.zip"
  unzip -q -o ".tmp/gradle-${GRADLE_VERSION}-bin.zip" -d .tmp/gradle
fi
printf '\nReady: SDK=%s\nNext: bash ./build-local.sh\n' "$SDK_ROOT"
