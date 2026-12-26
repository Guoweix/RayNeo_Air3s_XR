#!/usr/bin/env bash
# End-to-end XR Desk checks on the named local AVD.
set -euo pipefail

PROJECT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-$HOME/Android/sdk}"
if [[ -n "${JAVA_HOME:-}" ]]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi
ADB="$SDK/platform-tools/adb"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
SERIAL="${XRDESK_EMULATOR_SERIAL:-emulator-5554}"
AVD="$("$ADB" -s "$SERIAL" emu avd name | tr -d '\r' | head -1)"
if [[ "$SERIAL" != emulator-* || "$AVD" != XRDesk_API34 ]]; then
    echo "Expected XRDesk_API34 on $SERIAL" >&2
    exit 1
fi

device() {
    "$ADB" -s "$SERIAL" "$@"
}

BROWSER_ONLY="${XRDESK_BROWSER_ONLY:-false}"
if [[ "${XRDESK_CANDIDATES_ONLY:-false}" == true ]]; then XRDESK_INPUT_ONLY=true; fi
FIXED_SBS_ONLY="${XRDESK_FIXED_SBS_ONLY:-false}"
if [[ "${XRDESK_IMU_CHECKS:-false}" == true || "${XRDESK_BROWSER_DEFAULTS:-false}" == true \
        || "${XRDESK_BOOKMARK_CHECKS:-false}" == true || -n "${XRDESK_BROWSER_FEATURE:-}" ]]; then
    BROWSER_ONLY=true
fi

if [[ "${XRDESK_SKIP_BUILD:-false}" != true ]]; then bash "$PROJECT/build.sh"; fi
OUT="$PROJECT/build/emulator-tests"
mkdir -p "$OUT"
sign() {
    "$BT/apksigner" sign --ks "$PROJECT/debug.keystore" --ks-pass pass:android \
        --key-pass pass:android --out "$2" "$1"
}

compile() {
    local dir="$1" classpath="$2" source="$3"
    mkdir -p "$dir/classes" "$dir/dex"
    javac -source 8 -target 8 -classpath "$classpath" \
        -d "$dir/classes" "$source"
    mapfile -t classes < <(find "$dir/classes" -name '*.class')
    "$BT/d8" --lib "$JAR" --min-api 30 --output "$dir/dex" "${classes[@]}"
}

package_test() {
    local manifest="$1" dex="$2" name="$3"
    local unsigned="$OUT/$name-unsigned.apk"
    "$BT/aapt2" link --manifest "$manifest" -I "$JAR" -o "$unsigned"
    (cd "$dex" && zip -q "$unsigned" classes.dex)
    sign "$unsigned" "$OUT/$name.apk"
    device install -r "$OUT/$name.apk"
}

if [[ "${XRDESK_BROWSER_FEATURE:-}" == app-catalog ]]; then
    compile "$OUT/fixture" "$JAR" "$PROJECT/tests/FixtureActivity.java"
    package_test "$PROJECT/tests/AppCatalogFixture.xml" "$OUT/fixture/dex" app-catalog
    device shell am force-stop com.xrdesk.test.catalog
fi

if [[ "$BROWSER_ONLY" != true || "${XRDESK_BROWSER_FEATURE:-}" == display-scale ]]; then
    compile "$OUT/fixture" "$JAR" "$PROJECT/tests/FixtureActivity.java"
    # Fill a 40-slot desktop page so the paging checks still exercise two pages.
    fixtures=(alpha bravo charlie escape)
    for i in {01..26}; do fixtures+=("overflow$i"); done
    if [[ "${XRDESK_INPUT_ONLY:-false}" == true || "$FIXED_SBS_ONLY" == true || "${XRDESK_GYRO_ONLY:-false}" == true ]]; then fixtures=(alpha); fi
    if [[ "${XRDESK_BACK_HELPER_ONLY:-false}" == true && "$FIXED_SBS_ONLY" == true ]]; then fixtures=(alpha escape); fi
    for fixture in "${fixtures[@]}"; do
        label="XR ${fixture^}"
        if [[ "$fixture" == overflow* ]]; then label="ZZ Test ${fixture#overflow}"; fi
        mode=standard
        if [[ "$fixture" == escape ]]; then mode=singleTask; fi
        cat > "$OUT/$fixture.xml" <<MANIFEST
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.xrdesk.test.$fixture">
    <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="34" />
    <application android:label="$label" android:icon="@android:drawable/ic_menu_view">
        <activity android:name="com.xrdesk.fixture.FixtureActivity"
            android:exported="true" android:launchMode="$mode" android:resizeableActivity="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
MANIFEST
        package_test "$OUT/$fixture.xml" "$OUT/fixture/dex" "$fixture"
    done
fi

device install -r "$PROJECT/build/app-signed.apk"
device install -r "$PROJECT/build/browser-signed.apk"
# Each suite starts with an empty workspace on the dedicated AVD. Preserve other preferences.
device shell am force-stop com.xrdesk.browser
device shell am force-stop com.xrdesk
device shell run-as com.xrdesk.browser rm -f no_backup/browser-tabs.json
device shell run-as com.xrdesk rm -f shared_prefs/xrWorkspace.xml
compile "$OUT/runner" "$JAR:$PROJECT/build/classes" "$PROJECT/tests/WorkspaceChecks.java"
cat > "$OUT/runner.xml" <<'MANIFEST'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.xrdesk.checks">
    <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="34" />
    <application android:debuggable="true" />
    <instrumentation android:name="com.xrdesk.WorkspaceChecks" android:targetPackage="com.xrdesk" />
</manifest>
MANIFEST
package_test "$OUT/runner.xml" "$OUT/runner/dex" runner

device shell input keyevent 82
device shell settings delete global overlay_display_devices
browser_width="${XRDESK_BROWSER_WIDTH:-1920}"
if [[ "$BROWSER_ONLY" != true ]]; then browser_width=1920; fi
if [[ "$FIXED_SBS_ONLY" == true ]]; then browser_width=3840; fi
[[ "$browser_width" == 1920 || "$browser_width" == 3840 ]]
add_secondary() {
    device emu multidisplay add 1 "$browser_width" 1080 160 0 | tr -d '\r' | grep -qx OK
}
mode_reader=
mode_worker=
cleanup_emulator_tests() {
    if [[ "$FIXED_SBS_ONLY" == true ]]; then device emu screenrecord stop >/dev/null || true; fi
    if [[ -n "$mode_reader" ]]; then kill "$mode_reader" 2>/dev/null || true; fi
    if [[ -n "$mode_worker" ]]; then wait "$mode_worker" 2>/dev/null || true; fi
    if [[ "${XRDESK_INPUT_ONLY:-false}" == true ]]; then
        device logcat -d -s ImeTracker WindowManager XRDeskChecks XRDesk > "$OUT/input-logcat.txt" || true
    elif [[ "$BROWSER_ONLY" == true || "$FIXED_SBS_ONLY" == true ]]; then
        device logcat -d -s XRDeskWebXR:I > "$OUT/webxr-page.log" || true
    fi
}
trap cleanup_emulator_tests EXIT
if [[ "${XRDESK_CANDIDATES_ONLY:-false}" == true ]]; then source "$PROJECT/tests/ime/setup.sh"; fi
if [[ "${XRDESK_INPUT_ONLY:-false}" == true ]]; then
    device shell am force-stop com.xrdesk
    device logcat -c
elif [[ "$BROWSER_ONLY" == true || "$FIXED_SBS_ONLY" == true ]]; then
    device shell am force-stop com.xrdesk.browser
    device shell am force-stop com.xrdesk
    device emu multidisplay del 1
    device shell rm -f /data/local/tmp/xrdesk-browser-captured /data/local/tmp/xrdesk-browser-ui-captured
    device logcat -c
    mkdir -p "$OUT/sbs"
fi
add_secondary
# The AVD has no glasses USB controller. Resize its actual secondary display in
# response to browser requests so Runtime and WebView observe a real size change.
if [[ "$FIXED_SBS_ONLY" != true ]]; then
exec {mode_feed}< <("$ADB" -s "$SERIAL" logcat -T 1 -v raw -s XRDeskWebXR:I)
mode_reader=$!
while IFS= read -r record; do
    case "${record%$'\r'}" in
        "Browser display request stereo=false"|"Browser display inactive") width=1920 ;;
        "Browser display request stereo=true") width=3840 ;;
        *) continue ;;
    esac
    for attempt in 1 2 3; do
        if device emu multidisplay add 1 "$width" 1080 160 0 | tr -d '\r' | grep -qx OK; then break; fi
        sleep 0.2
    done
done <&"$mode_feed" &
mode_worker=$!
exec {mode_feed}<&-
fi

browser_feature_args=()
if [[ -n "${XRDESK_BROWSER_FEATURE:-}" ]]; then
    browser_feature_args=(-e browserFeature "$XRDESK_BROWSER_FEATURE")
fi
run_checks() {
    device shell am instrument -w --no-hidden-api-checks -e inputOnly "${XRDESK_INPUT_ONLY:-false}" \
        -e candidatesOnly "${XRDESK_CANDIDATES_ONLY:-false}" \
        -e browserDefaults "${XRDESK_BROWSER_DEFAULTS:-false}" \
        "${browser_feature_args[@]}" \
        -e workspaceGesturesOnly "${XRDESK_WORKSPACE_GESTURES_ONLY:-false}" \
        -e imuChecks "${XRDESK_IMU_CHECKS:-false}" \
        -e browserOnly "$BROWSER_ONLY" \
        -e fixedSbs "$FIXED_SBS_ONLY" \
        -e backHelperOnly "${XRDESK_BACK_HELPER_ONLY:-false}" \
        "$@" com.xrdesk.checks/com.xrdesk.WorkspaceChecks
}
{
    if [[ "${XRDESK_BOOKMARK_CHECKS:-false}" == true ]]; then
        run_checks -e bookmarkPhase save
        device shell am force-stop com.xrdesk.browser
        device shell am force-stop com.xrdesk
        run_checks -e bookmarkPhase restore
    elif [[ "${XRDESK_BROWSER_FEATURE:-}" =~ ^(history|workspace-recovery)$ ]]; then
        run_checks -e featurePhase save
        device shell am force-stop com.xrdesk.browser
        device shell am force-stop com.xrdesk
        if [[ "${XRDESK_BROWSER_FEATURE:-}" == workspace-recovery ]]; then
            device emu multidisplay del 1
            add_secondary
        fi
        run_checks -e featurePhase restore
        if [[ "${XRDESK_BROWSER_FEATURE:-}" == workspace-recovery ]]; then
            device shell am force-stop com.xrdesk.browser
            device shell am force-stop com.xrdesk
            run_checks -e featurePhase hidden
            device shell am force-stop com.xrdesk.browser
            device shell am force-stop com.xrdesk
            device shell "run-as com.xrdesk.browser sh -c 'echo invalid > no_backup/browser-tabs.json'"
            run_checks -e featurePhase corrupt
        fi
    elif [[ "${XRDESK_BINDINGS_ONLY:-false}" == true ]]; then
        run_checks -e bindingPhase save
        device shell am force-stop com.xrdesk
        run_checks -e bindingPhase restore
    elif [[ "${XRDESK_GYRO_ONLY:-false}" == true ]]; then
        run_checks -e gyroPhase save
        device shell am force-stop com.xrdesk
        run_checks -e gyroPhase restore
    else
        run_checks
    fi
} | tee "$OUT/results.txt" | while IFS= read -r line; do
        line="${line%$'\r'}"
        printf '%s\n' "$line"
        case "$line" in
            XRDESK_FIXED_SBS_RECORD)
                device emu screenrecord start --display 1 --size 960x270 --fps 60 --time-limit 90 \
                    "$OUT/fixed-sbs-switches.webm" | tr -d '\r' | grep -qx OK
                device shell 'echo ok > /data/local/tmp/xrdesk-fixed-sbs-recording'
                ;;
            XRDESK_FIXED_SBS_STOP_RECORD)
                device emu screenrecord stop | tr -d '\r' | grep -qx OK
                device shell 'echo stopped > /data/local/tmp/xrdesk-fixed-sbs-recording'
                ;;
            XRDESK_TYPE_NI)
                keyboard_key 49
                sleep 0.4
                keyboard_key 23
                ;;
            XRDESK_COMMITTED)
                capture_candidates committed
                ;;
            XRDESK_PICK_FIRST)
                capture_candidates glasses
                device exec-out screencap -p > "$OUT/candidates/phone.png"
                keyboard_key 2
                python3 "$PROJECT/tests/ime/compare.py" "$OUT/candidates"
                ;;
            XRDESK_BACK_HELPER_START)
                bash "$PROJECT/apps/xr-desk/back-helper.sh" -s "$SERIAL"
                ;;
            XRDESK_BACK_HELPER_STOP)
                bash "$PROJECT/apps/xr-desk/back-helper.sh" --stop -s "$SERIAL"
                ;;
            XRDESK_SETTINGS_CAPTURE|XRDESK_BINDINGS_CAPTURE|XRDESK_GYRO_CAPTURE)
                capture="$OUT/settings-screen.png"
                if [[ "$line" == XRDESK_BINDINGS_CAPTURE ]]; then capture="$OUT/gesture-bindings.png"; fi
                if [[ "$line" == XRDESK_GYRO_CAPTURE ]]; then capture="$OUT/phone-gyro-settings.png"; fi
                device exec-out screencap -p > "$capture"
                test -s "$capture"
                device shell 'echo ok > /data/local/tmp/xrdesk-settings-captured'
                ;;
            XRDESK_BROWSER_SCREENSHOT)
                device emu screenrecord screenshot --display 1 "$OUT/sbs"
                capture="$(find "$OUT/sbs" -maxdepth 1 -name '*.png' -print -quit)"
                test -s "$capture"
                mv "$capture" "$OUT/webxr-sbs.png"
                device shell 'echo ok > /data/local/tmp/xrdesk-browser-captured'
                ;;
            XRDESK_BROWSER_UI_SCREENSHOT)
                device emu screenrecord screenshot --display 1 "$OUT/sbs"
                capture="$(find "$OUT/sbs" -maxdepth 1 -name '*.png' -print -quit)"
                test -s "$capture"
                mv "$capture" "$OUT/webxr-browser-ui-$browser_width.png"
                device shell 'echo ok > /data/local/tmp/xrdesk-browser-ui-captured'
                ;;
            "XRDESK_IME_STATE "*)
                scenario="${line#XRDESK_IME_STATE }"
                device shell dumpsys input_method > "$OUT/input-$scenario-method.txt"
                device shell dumpsys window displays > "$OUT/input-$scenario-windows.txt"
                device exec-out screencap -p > "$OUT/input-$scenario-phone.png"
                ;;
            "XRDESK_FEATURE_SCREENSHOT "*)
                feature="${line#XRDESK_FEATURE_SCREENSHOT }"
                [[ "$feature" =~ ^[a-z-]+$ ]]
                device emu screenrecord screenshot --display 1 "$OUT/sbs"
                capture="$(find "$OUT/sbs" -maxdepth 1 -name '*.png' -print -quit)"
                test -s "$capture"
                mv "$capture" "$OUT/browser-$feature.png"
                device shell "echo $feature > /data/local/tmp/xrdesk-feature-captured"
                ;;
            XRDESK_REPLUG_REMOVE)
                device emu multidisplay del 1 | tr -d '\r' | grep -qx OK
                ;;
            XRDESK_REPLUG_ADD)
                add_secondary
                ;;
        esac
    done
grep -Eq '^XR Desk emulator checks passed\.[[:space:]]*$' "$OUT/results.txt"
if [[ "${XRDESK_BOOKMARK_CHECKS:-false}" == true || "${XRDESK_BROWSER_FEATURE:-}" =~ ^(history|workspace-recovery)$ \
    || "${XRDESK_BINDINGS_ONLY:-false}" == true || "${XRDESK_GYRO_ONLY:-false}" == true ]]; then
    expected=2
    if [[ "${XRDESK_BROWSER_FEATURE:-}" == workspace-recovery ]]; then expected=4; fi
    [[ "$(grep -Ec '^XR Desk emulator checks passed\.[[:space:]]*$' "$OUT/results.txt")" == "$expected" ]]
fi


if [[ "${XRDESK_BACK_HELPER_ONLY:-false}" == true ]]; then
    device shell am start -W --display 0 -n com.xrdesk/.MainActivity
    bash "$PROJECT/apps/xr-desk/back-helper.sh" -s "$SERIAL"
    device shell am force-stop com.xrdesk
    if device shell pidof com.xrdesk >/dev/null; then
        echo "The Back helper restarted XR Desk while it was closed." >&2
        exit 1
    fi
    for attempt in {1..8}; do
        if ! device shell pidof xrdesk-back >/dev/null; then break; fi
        sleep 0.5
    done
    if device shell pidof xrdesk-back >/dev/null; then
        echo "The Back helper survived a force stop of XR Desk." >&2
        exit 1
    fi
    echo "PASS the Back helper exits when XR Desk is force-stopped"
fi
