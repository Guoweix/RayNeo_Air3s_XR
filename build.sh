#!/usr/bin/env bash
# Build the XR Desk and VR Browser APKs with the Android SDK command-line tools.
set -euo pipefail

SDK="${ANDROID_HOME:-$HOME/Android/sdk}"
BT="$SDK/build-tools/35.0.0"
AJAR="$SDK/platforms/android-35/android.jar"
ROOT="$(cd "$(dirname "$0")" && pwd)"
DESK="$ROOT/apps/xr-desk"
BROWSER_APP="$ROOT/apps/vr-browser"
RUNTIME="$ROOT/runtime"
DRIVER="$ROOT/drivers/rayneo/src"
OUT="$ROOT/build"

if [[ -n "${JAVA_HOME:-}" ]]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi

rm -rf "$OUT/classes" "$OUT/dex" "$OUT/gen" "$OUT/deps" "$OUT/native" "$OUT/browser"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen" "$OUT/deps" "$OUT/native/lib"

fetch_dependency() {
    local name="$1" url="$2" hash="$3" file="$ROOT/.deps/$1"
    mkdir -p "$ROOT/.deps"
    if [[ ! -f "$file" ]] || ! printf '%s  %s\n' "$hash" "$file" | sha256sum -c --status; then
        curl --fail --silent --show-error --location --connect-timeout 10 --max-time 120 \
            "$url" --output "$file.tmp"
        printf '%s  %s\n' "$hash" "$file.tmp" | sha256sum -c --status
        mv "$file.tmp" "$file"
    fi
}

fetch_dependency libadb.aar \
    https://jitpack.io/com/github/MuntashirAkon/libadb-android/3.1.1/libadb-android-3.1.1.aar \
    e6fcb495a20a507ca4a125afc9c554e838a84b3a15fbcc29f7deafd0f88bbb58
fetch_dependency spake.aar \
    https://jitpack.io/com/github/MuntashirAkon/spake2-java/spake2-android/2.2.1/spake2-android-2.2.1.aar \
    8798fb6c04b5d53a6307ed9481e9afe563227abd4e8b9e917c8514fa850071bb
fetch_dependency conscrypt.aar \
    https://repo.maven.apache.org/maven2/org/conscrypt/conscrypt-android/2.5.3/conscrypt-android-2.5.3.aar \
    551ae4e301c571760d1791e647db6ed1dcb10d34dcae7aa12b67f220f2ce98d1
fetch_dependency bcprov.jar \
    https://repo.maven.apache.org/maven2/org/bouncycastle/bcprov-jdk15to18/1.81/bcprov-jdk15to18-1.81.jar \
    0ef9c4d9536719aaa1c92a7c694d87981fa9d4d64dd9479cc322a08aebbc651e
fetch_dependency webkit.aar \
    https://dl.google.com/dl/android/maven2/androidx/webkit/webkit/1.12.1/webkit-1.12.1.aar \
    18a0a51ad129e0c8563f031d46c8a7e61169f56ae84e562a0d75686941262111

for dependency in libadb spake conscrypt webkit; do
    unzip -p "$ROOT/.deps/$dependency.aar" classes.jar > "$OUT/deps/$dependency.jar"
done
for dependency in spake conscrypt; do
    unzip -oq "$ROOT/.deps/$dependency.aar" 'jni/*/*.so' -d "$OUT/native"
done
mv "$OUT/native/jni/"* "$OUT/native/lib/"
deps=("$OUT/deps/libadb.jar" "$OUT/deps/spake.jar" "$OUT/deps/conscrypt.jar" "$ROOT/.deps/bcprov.jar")
compile_classpath="$AJAR"
for dependency in "${deps[@]}"; do compile_classpath="$compile_classpath:$dependency"; done

echo "[1/7] aapt2 compile resources"
"$BT/aapt2" compile --dir "$DESK/res" -o "$OUT/res.zip"

echo "[2/7] aapt2 link (manifest + res -> base.apk, R.java)"
"$BT/aapt2" link \
    -o "$OUT/base.apk" \
    -I "$AJAR" \
    --manifest "$DESK/AndroidManifest.xml" \
    -A "$DESK/assets" \
    --java "$OUT/gen" \
    "$OUT/res.zip"

for interface in IXrRuntime IDisplayAssistant; do
    "$BT/aidl" -p"$SDK/platforms/android-35/framework.aidl" \
        -I"$RUNTIME/aidl" "$RUNTIME/aidl/com/xrdesk/$interface.aidl" \
        "$OUT/gen/com/xrdesk/$interface.java"
done

echo "[3/7] javac"
find "$DESK/src" "$DRIVER" "$RUNTIME/host" "$RUNTIME/src" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac \
    -source 1.8 -target 1.8 \
    -bootclasspath "$BT/core-lambda-stubs.jar:$AJAR" \
    -classpath "$compile_classpath" \
    -d "$OUT/classes" \
    @"$OUT/sources.txt"

echo "[4/7] d8"
mapfile -t classes < <(find "$OUT/classes" -name '*.class')
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
    --lib "$AJAR" --min-api 30 --output "$OUT/dex" "${classes[@]}" "${deps[@]}"

echo "[5/7] package classes.dex"
cp "$OUT/base.apk" "$OUT/app.apk"
( cd "$OUT/dex" && zip -q "$OUT/app.apk" classes*.dex )
( cd "$OUT/native" && zip -qr "$OUT/app.apk" lib )

echo "[6/7] zipalign"
"$BT/zipalign" -f 4 "$OUT/app.apk" "$OUT/app-aligned.apk"

echo "[7/7] sign"
KS="$ROOT/debug.keystore"
if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -alias androiddebugkey \
        -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US"
fi
"$BT/apksigner" sign \
    --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/app-signed.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" verify --print-certs "$OUT/app-signed.apk" | head -2

echo
echo "APK: $OUT/app-signed.apk"


BROWSER="$OUT/browser"
mkdir -p "$BROWSER/gen" "$BROWSER/classes" "$BROWSER/dex"
"$BT/aapt2" compile --dir "$BROWSER_APP/res" -o "$BROWSER/res.zip"
"$BT/aapt2" link -I "$AJAR" --manifest "$BROWSER_APP/AndroidManifest.xml" \
    -A "$BROWSER_APP/assets" -o "$BROWSER/base.apk" "$BROWSER/res.zip"
find "$BROWSER_APP/src" "$RUNTIME/src" -name '*.java' \
    > "$BROWSER/sources.txt"
find "$OUT/gen/com/xrdesk" -name 'I*.java' >> "$BROWSER/sources.txt"
javac -source 1.8 -target 1.8 -bootclasspath "$BT/core-lambda-stubs.jar:$AJAR" \
    -classpath "$OUT/deps/webkit.jar" -d "$BROWSER/classes" @"$BROWSER/sources.txt"
mapfile -t browser_classes < <(find "$BROWSER/classes" -name '*.class')
"$BT/d8" --lib "$AJAR" --min-api 30 --output "$BROWSER/dex" "${browser_classes[@]}" "$OUT/deps/webkit.jar"
(cd "$BROWSER/dex" && zip -q "$BROWSER/base.apk" classes*.dex)
"$BT/zipalign" -f 4 "$BROWSER/base.apk" "$BROWSER/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/browser-signed.apk" "$BROWSER/aligned.apk"
"$BT/apksigner" verify "$OUT/browser-signed.apk"
echo "Browser APK: $OUT/browser-signed.apk"
