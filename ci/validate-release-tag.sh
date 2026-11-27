#!/usr/bin/env bash
set -euo pipefail

# Stable version tags only. Reserve three decimal digits for minor and patch.
tag="${1:?Usage: validate-release-tag.sh vMAJOR.MINOR.PATCH}"
if [[ ! "$tag" =~ ^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; then
  echo "Invalid release tag: $tag (expected vMAJOR.MINOR.PATCH)" >&2
  exit 2
fi

parts=("${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}" "${BASH_REMATCH[3]}")
for part in "${parts[@]}"; do
  if (( ${#part} > 4 )); then
    echo "Version component is too large: $part" >&2
    exit 2
  fi
done

major=$((10#${parts[0]}))
minor=$((10#${parts[1]}))
patch=$((10#${parts[2]}))
if (( minor > 999 || patch > 999 )); then
  echo 'Minor and patch must be <= 999 for monotonic Android versionCode.' >&2
  exit 2
fi

version_code=$((major * 1000000 + minor * 1000 + patch))
if (( version_code < 1 || version_code > 2099999999 )); then
  echo "Android versionCode outside supported range: $version_code" >&2
  exit 2
fi
version_name="${tag#v}"
printf 'Release: name=%s code=%s\n' "$version_name" "$version_code"
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
  printf 'name=%s\ncode=%s\n' "$version_name" "$version_code" >> "$GITHUB_OUTPUT"
fi
