#!/usr/bin/env bash
# Build the XR Ctrl APK without Gradle, using Android SDK command-line tools.
set -euo pipefail

SDK="${ANDROID_HOME:-$HOME/Android/sdk}"
BT="$SDK/build-tools/35.0.0"
AJAR="$SDK/platforms/android-35/android.jar"
if [[ -n "${JAVA_HOME:-}" ]]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi
PROJ="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$PROJ/../.." && pwd)"
OUT="$PROJ/build"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"

echo "[1/6] aapt2 link (manifest -> binary + R.java)"
"$BT/aapt2" link \
    -o "$OUT/base.apk" \
    -I "$AJAR" \
    --manifest "$PROJ/AndroidManifest.xml" \
    --java "$OUT/gen"

echo "[2/6] javac (Java 8 target, against android.jar)"
find "$PROJ/src" "$ROOT/drivers/rayneo/src/com/rayneo" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac \
    -source 1.8 -target 1.8 \
    -bootclasspath "$BT/core-lambda-stubs.jar:$AJAR" \
    -classpath "$AJAR" \
    -d "$OUT/classes" \
    @"$OUT/sources.txt"

echo "[3/6] d8 (classes -> classes.dex)"
CLASSES=$(find "$OUT/classes" -name '*.class')
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
    --lib "$AJAR" --min-api 24 --output "$OUT/dex" $CLASSES

echo "[4/6] package classes.dex into APK"
cp "$OUT/base.apk" "$OUT/app.apk"
( cd "$OUT/dex" && zip -q "$OUT/app.apk" classes.dex )

echo "[5/6] zipalign"
"$BT/zipalign" -f 4 "$OUT/app.apk" "$OUT/app-aligned.apk"

echo "[6/6] sign (debug keystore)"
KS="$PROJ/debug.keystore"
if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -alias androiddebugkey \
        -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US"
fi
"$BT/apksigner" sign \
    --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/app-signed.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" verify --print-certs "$OUT/app-signed.apk" | head -3

echo
echo "APK: $OUT/app-signed.apk"
