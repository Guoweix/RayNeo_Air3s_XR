# Sourced by emulator.sh only on the dedicated AVD.
compile "$OUT/ime" "$JAR" "$PROJECT/tests/ime/CandidateIme.java"
"$BT/aapt2" compile --dir "$PROJECT/tests/ime/res" -o "$OUT/ime/res.zip"
"$BT/aapt2" link --manifest "$PROJECT/tests/ime/AndroidManifest.xml" -I "$JAR" \
    -o "$OUT/ime/test.apk" "$OUT/ime/res.zip"
(cd "$OUT/ime/dex" && zip -q ../test.apk classes.dex)
sign "$OUT/ime/test.apk" "$OUT/ime/signed.apk"
device install -r "$OUT/ime/signed.apk"
original_ime="$(device shell settings get secure default_input_method | tr -d '\r')"
original_show="$(device shell settings get secure show_ime_with_hard_keyboard | tr -d '\r')"
restore_keyboard() {
    exec 9>&-
    device shell ime set "$original_ime"
    device shell settings put secure show_ime_with_hard_keyboard "$original_show"
    device uninstall com.xrdesk.test.ime
    cleanup_emulator_tests
}
trap restore_keyboard EXIT
device shell settings put secure show_ime_with_hard_keyboard 0
device shell ime enable com.xrdesk.test.ime/.CandidateIme
device shell ime set com.xrdesk.test.ime/.CandidateIme
exec 9> >(device shell -T uinput -)
printf '{"id":1,"command":"register","name":"XR USB Keyboard","vid":1234,"pid":2345,"bus":"usb","configuration":[{"type":100,"data":[1]},{"type":101,"data":[%s]}]}\n' "$(seq -s, 2 58)" >&9
keyboard_key() {
    printf '{"id":1,"command":"inject","events":[1,%s,1,0,0,0,1,%s,0,0,0,0]}\n' "$1" "$1" >&9
}

capture_candidates() {
    local shot_dir
    mkdir -p "$OUT/candidates"
    shot_dir="$(mktemp -d "$OUT/candidates/shot.XXXXXX")"
    device emu screenrecord screenshot --display 1 "$shot_dir"
    mv "$shot_dir"/*.png "$OUT/candidates/$1.png"
    rmdir "$shot_dir"
}
