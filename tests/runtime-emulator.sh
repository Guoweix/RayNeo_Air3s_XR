#!/usr/bin/env bash
# Test single-host startup and recovery in normal, separate app processes.
set -euo pipefail

PROJECT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-$HOME/Android/sdk}"
SERIAL="${XRDESK_EMULATOR_SERIAL:-emulator-5554}"
DESK=com.xrdesk
BROWSER=com.xrdesk.browser

device() { "$SDK/platform-tools/adb" -s "$SERIAL" "$@"; }
[[ "$SERIAL" == emulator-* && "$(device emu avd name | tr -d '\r' | head -1)" == XRDesk_API34 ]]
if [[ "${XRDESK_SKIP_BUILD:-false}" != true ]]; then bash "$PROJECT/build.sh"; fi
device install -r "$PROJECT/build/app-signed.apk"
device install -r "$PROJECT/build/browser-signed.apk"
device shell input keyevent 82
device emu multidisplay add 1 1920 1080 160 0

runtime_log() { device logcat -d -s XrRuntime:I; }

wait_for() {
    local label="$1"
    shift
    for ((attempt = 0; attempt < 60; attempt++)); do
        if "$@"; then printf 'PASS %s\n' "$label"; return; fi
        sleep 1
    done
    printf 'FAIL %s\n' "$label" >&2
    runtime_log >&2
    return 1
}

start_browser() {
    device shell am start --display 0 -n "$BROWSER/com.xrdesk.BrowserControlsActivity" --es url https://xrdesk.local/
}

start_desk() {
    device shell am start -W --display 0 -n "$DESK/.MainActivity"
    device shell am broadcast -a com.xrdesk.CMD -p "$DESK" --es cmd start
}

browser_on_displays() {
    device shell dumpsys activity activities | awk '
        /^Display #/ {display = $2}
        /topResumedActivity.*com.xrdesk.browser\/com.xrdesk.BrowserActivity/ && display != "#0" {glasses = 1}
        /topResumedActivity.*com.xrdesk.browser\/com.xrdesk.BrowserControlsActivity/ && display == "#0" {phone = 1}
        END {exit !(glasses && phone)}'
}

desk_on_glasses() {
    device shell dumpsys activity activities | awk '
        /^Display #/ {display = $2}
        /topResumedActivity.*com.xrdesk\/\.DesktopActivity/ && display != "#0" {desk = 1}
        END {exit !desk}'
}

host_is() { runtime_log | rg -q "host=$1$"; }
host_count() { [[ "$(runtime_log | awk '/ host=com\.xrdesk/ { count++ } END { print count + 0 }')" == "$1" ]]; }

device shell am force-stop "$DESK"
device shell am force-stop "$BROWSER"
device logcat -c
start_browser
wait_for "browser panel on phone and browser window on secondary display" browser_on_displays
wait_for "direct browser bound Desk runtime" host_is "$DESK"
wait_for "one runtime owner" host_count 1

device shell am force-stop "$BROWSER"
device logcat -c
start_desk
wait_for "Desk window on secondary display" desk_on_glasses
wait_for "Desk started the runtime" host_is "$DESK"
start_browser
wait_for "browser connected while Desk is host" browser_on_displays
wait_for "browser reused the existing host" host_count 1
runtime_pid=$(device shell pidof com.xrdesk:runtime | tr -d '\r')
[[ "$runtime_pid" =~ ^[0-9]+$ ]]
device shell run-as com.xrdesk kill -9 "$runtime_pid"
wait_for "Desk runtime restarted" host_count 2
wait_for "browser restored both windows after host death" browser_on_displays
wait_for "one replacement host" host_count 2

device emu multidisplay del 1
no_glasses() {
    local activities
    activities=$(device shell dumpsys activity activities) || return 1
    [[ "$activities" == *"Display #0"* ]] || return 1
    ! rg -q 'topResumedActivity.*com.xrdesk.browser/com.xrdesk.BrowserActivity' <<<"$activities"
}
wait_for "unplug invalidated the browser window" no_glasses
device emu multidisplay add 1 1920 1080 160 0
wait_for "replug attached Browser to the new display" browser_on_displays

device shell am force-stop "$DESK"
device shell am force-stop "$BROWSER"
device logcat -c
start_desk &
desk_start=$!
start_browser
wait "$desk_start"
wait_for "simultaneous launch created only one host" host_count 1
# The launcher requests race for phone focus too. Bring Browser forward to exercise its lease.
start_browser
wait_for "browser obtained both windows after concurrent start" browser_on_displays
# Android can defer MainActivity.onCreate when Browser wins the launch race.
# Bring Desk forward once so its dynamic receiver exists before testing handoff.
start_desk
start_browser
wait_for "browser regained both displays before release" browser_on_displays
wait_for "bringing Browser forward still uses one host" host_count 1
device shell am broadcast -a com.xrdesk.CMD -p "$BROWSER" --es cmd desk
wait_for "browser release returned secondary display to Desk" desk_on_glasses
