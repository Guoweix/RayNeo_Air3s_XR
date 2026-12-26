#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
if [[ "${XRDESK_SKIP_BUILD:-false}" != true ]]; then bash build.sh; fi
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
classpath="build/classes:${ANDROID_HOME:-$HOME/Android/sdk}/platforms/android-35/android.jar"
javac -cp "$classpath" -d "$out" tests/DeviceDriverChecks.java
java -cp "$out:$classpath" com.xrdesk.DeviceDriverChecks

# Inspect the packaged dex files, including secondary dex files if present.
unzip -p build/app-signed.apk 'classes*.dex' > "$out/desk.dex"
unzip -p build/browser-signed.apk 'classes*.dex' > "$out/browser.dex"
for type in 'Lcom/xrdesk/RayNeoDeviceDriver;' 'Lcom/rayneo/imu/XrProtocol;'; do
    grep -aFq "$type" "$out/desk.dex"
    if grep -aFq "$type" "$out/browser.dex"; then
        echo "Unexpected driver in browser APK: $type" >&2
        exit 1
    fi
done
echo "Driver packaged only in Desk"
