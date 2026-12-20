#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac -d "$out" runtime/src/com/xrdesk/{HeadImuFusion,HeadPoseSource,ImuClock,MagneticHeading}.java tests/{HeadTrackingChecks,HeadPoseReplay}.java
java -cp "$out" com.xrdesk.HeadTrackingChecks
