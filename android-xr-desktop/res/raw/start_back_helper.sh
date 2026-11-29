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
started=
for attempt in 1 2 3 4 5 6; do
    if content call --uri content://com.xrdesk.back --method status 2>/dev/null | grep -q 'ready=true'; then
        echo 'XR_BACK_READY'
        exit 0
    fi
    if [ -z "$started" ] && ! pidof xrdesk-back >/dev/null; then
        CLASSPATH="$apk" nohup /system/bin/app_process /system/bin --nice-name=xrdesk-back \
            com.xrdesk.ShellBackServer </dev/null >/dev/null 2>&1 &
        started=yes
    fi
    sleep 1
done
echo 'XR_BACK_FAILED'
exit 1
