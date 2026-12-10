set -e
if [ "$(getprop ro.build.version.sdk)" -lt 31 ]; then
    echo 'XR_BACK_UNSUPPORTED'
    exit 1
fi
apk=$(pm path --user current com.xrdesk | sed -n 's/^package://p' | head -n 1)
if [ -z "$apk" ]; then
    echo 'XR_BACK_NOT_INSTALLED'
    exit 1
fi
status() {
    pidof com.xrdesk >/dev/null &&
        timeout 2 content call --uri content://com.xrdesk.back --method status 2>/dev/null
}

ready() {
    status | grep -q 'ready=true'
}

# The phone and a computer can both request startup. Only one may replace a stale helper.
umask 077
exec 9>/data/local/tmp/xrdesk-back.lock
if ! timeout 10 flock 9 9>&9; then
    echo 'XR_BACK_BUSY'
    exit 1
fi
if ! status | grep -q 'open=true'; then
    echo 'XR_BACK_CLOSED'
    exit 1
fi

existing=$(pidof xrdesk-back || true)
if [ -n "$existing" ]; then
    # Give an existing helper time to re-register with a newly opened XR Desk.
    for attempt in 1 2 3; do
        if ready; then
            echo 'XR_BACK_READY'
            exit 0
        fi
        sleep 1
    done
    # A running PID alone does not mean it can respond to the current app.
    remaining=$(pidof xrdesk-back || true)
    for pid in $remaining; do
        case " $existing " in
            *" $pid "*) kill "$pid" 2>/dev/null || true ;;
        esac
    done
fi

if ! status | grep -q 'open=true'; then
    echo 'XR_BACK_CLOSED'
    exit 1
fi
helper=
trap 'if [ -n "$helper" ]; then kill "$helper" 2>/dev/null || true; fi' EXIT
CLASSPATH="$apk" nohup /system/bin/app_process /system/bin --nice-name=xrdesk-back \
    com.xrdesk.ShellBackServer </dev/null >/dev/null 2>&1 9>&- &
helper=$!
for attempt in 1 2 3 4; do
    if ready; then
        helper=
        echo 'XR_BACK_READY'
        exit 0
    fi
    if ! kill -0 "$helper" 2>/dev/null; then break; fi
    sleep 1
done
echo 'XR_BACK_FAILED'
exit 1
