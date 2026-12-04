#!/usr/bin/env bash
# Start or stop the XR Desk Back helper on an already authorized ADB device.
set -euo pipefail
adb="${ANDROID_HOME:-$HOME/Android/sdk}/platform-tools/adb"

if [[ "${1:-}" == --stop ]]; then
    shift
    "$adb" "$@" shell 'pids=$(pidof xrdesk-back); if [ -n "$pids" ]; then kill $pids; fi'
    exit
fi

project="$(cd "$(dirname "$0")" && pwd)"
"$adb" "$@" shell < "$project/res/raw/start_back_helper.sh"
