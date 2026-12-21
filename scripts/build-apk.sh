#!/usr/bin/env bash
# Builds the release APK as Publish signs it: unsigned, aligned, with the build's version (linux/Cargo.toml's plus
# BT_HANDOFF_VERSION_SUFFIX, and BT_HANDOFF_VERSION_CODE), checked, and copied to <output>; R8's map of its class
# names next to it, as bt-handoff-mapping.txt.gz.
#
#   scripts/build-apk.sh <output.apk>
#
# Needs the SDK of `mise run android:sdk` (ANDROID_HOME, as mise.toml sets it).
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: $0 <output.apk>" >&2
  exit 2
fi
out=$(realpath -m "$1")
cd "$(dirname "$0")/.."
tools=$(find "${ANDROID_HOME:?}/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)

(cd android && ./gradlew --no-daemon -q :app:assembleRelease -Pbthandoff.unsigned)
apk=android/app/build/outputs/apk/release/app-release-unsigned.apk

# apksigner signs it as it is: its entries must be aligned already.
"${tools}/zipalign" -c -P 16 4 "${apk}"
version=$(sed -n '/^\[package\]/,/^\[/s/^version *= *"\(.*\)"/\1/p' linux/Cargo.toml)
badging=$("${tools}/aapt2" dump badging "${apk}")
grep -qF "versionName='${version}${BT_HANDOFF_VERSION_SUFFIX:-}'" <<<"${badging}" \
  || { echo "the APK's versionName is not ${version}${BT_HANDOFF_VERSION_SUFFIX:-}: $(head -1 <<<"${badging}")" >&2; exit 1; }
grep -qF "versionCode='${BT_HANDOFF_VERSION_CODE:-1}'" <<<"${badging}" \
  || { echo "the APK's versionCode is not ${BT_HANDOFF_VERSION_CODE:-1}: $(head -1 <<<"${badging}")" >&2; exit 1; }
if "${tools}/apksigner" verify "${apk}" > /dev/null 2>&1; then
  echo "${apk} is signed already" >&2
  exit 1
fi
install -D -m 0644 "${apk}" "${out}"
# R8 renames the app's classes: its map turns stack traces back into names (retrace). 46 MB of text, 3 MB gzipped.
gzip -9nc android/app/build/outputs/mapping/release/mapping.txt >"$(dirname "${out}")/bt-handoff-mapping.txt.gz"
head -1 <<<"${badging}"
echo "${out}"
