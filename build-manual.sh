#!/usr/bin/env bash
# Lichte handmatige build (aapt2 + javac + d8 + zipalign + apksigner),
# voor omgevingen met weinig RAM waar Gradle/AGP niet past.
# Normaal: ./gradlew :app:assembleDebug (zie README).
set -euo pipefail
cd "$(dirname "$0")"
TC="$PWD/toolchain"
export JAVA_HOME="$TC/jdk"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$TC/android-sdk/build-tools/34.0.0"
ANDROID_JAR="$TC/android-sdk/platforms/android-34/android.jar"
OUT="app/build/manual"
mkdir -p "$OUT/classes" "$OUT/dex" app/build/outputs/apk/debug

# Resources + manifest -> APK-skelet + R.java
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip" 2>/dev/null || true
if [ -f "$OUT/res.zip" ]; then RES="$OUT/res.zip"; else RES=""; fi
"$BT/aapt2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --java "$OUT" $RES \
  --min-sdk-version 23 --target-sdk-version 34 --version-code 7 --version-name 0.7-solar-calibrated

# Java compileren (tegen android.jar; org.json zit daarin)
find app/src/main/java "$OUT" -name '*.java' > "$OUT/sources.txt"
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

# Dexen
"$BT/d8" --lib "$ANDROID_JAR" --min-api 23 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

# classes.dex in APK, alignen, debug-signen
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
if [ ! -f "$OUT/debug.keystore" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$OUT/debug.keystore" \
    -storepass android -keypass android -alias androiddebugkey \
    -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000
fi
"$BT/apksigner" sign --ks "$OUT/debug.keystore" --ks-pass pass:android \
  --key-pass pass:android --out app/build/outputs/apk/debug/app-debug.apk "$OUT/aligned.apk"
echo "APK: app/build/outputs/apk/debug/app-debug.apk"
ls -lh app/build/outputs/apk/debug/app-debug.apk
