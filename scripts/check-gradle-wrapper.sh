#!/usr/bin/env bash
# Checks that android/gradle/wrapper/gradle-wrapper.jar is Gradle's own for the version the wrapper downloads, and that
# the wrapper checks the distribution it downloads (distributionSha256Sum): a changed jar would run whatever it holds
# on every build. Compares with the checksums services.gradle.org publishes.
set -euo pipefail
cd "$(dirname "$0")/../android/gradle/wrapper"

url=$(sed -n 's/^distributionUrl=//p' gradle-wrapper.properties)
url=${url//\\/}
version=$(sed -E 's|.*/gradle-([0-9.]+)-bin\.zip$|\1|' <<<"${url}")
[[ ${version} =~ ^[0-9]+(\.[0-9]+)+$ ]] || { echo "can't read the Gradle version from ${url}" >&2; exit 1; }

expected=$(curl -fsSL "https://services.gradle.org/distributions/gradle-${version}-wrapper.jar.sha256")
actual=$(sha256sum gradle-wrapper.jar | cut -d' ' -f1)
[[ ${actual} == "${expected}" ]] || { echo "gradle-wrapper.jar is not Gradle ${version}'s" >&2; exit 1; }

expected=$(curl -fsSL "https://services.gradle.org/distributions/gradle-${version}-bin.zip.sha256")
grep -qxF "distributionSha256Sum=${expected}" gradle-wrapper.properties \
  || { echo "distributionSha256Sum is not Gradle ${version}'s" >&2; exit 1; }
echo "ok: Gradle ${version}'s wrapper"
