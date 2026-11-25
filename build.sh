#!/usr/bin/env bash
# Builds build/present.apk without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Needs the Android command-line tools from Homebrew (build-tools 35, platform 34) and JDK 17.
set -euo pipefail
cd "$(dirname "$0")"

SDK=${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}
BT=$SDK/build-tools/35.0.0
JAR=$SDK/platforms/android-34/android.jar
export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}
export PATH="$JAVA_HOME/bin:$PATH"

for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$JAR" "$JAVA_HOME/bin/javac"; do
  [ -e "$f" ] || { echo "missing: $f" >&2; exit 1; }
done

rm -rf build
mkdir -p build/classes build/dex

"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -A assets -o build/unsigned.apk build/res.zip

# Java 8 source against android.jar; d8 desugars the lambdas for API 26. android.jar has no
# LambdaMetafactory, so javac also gets build-tools' core-lambda-stubs.jar.
javac -source 8 -target 8 -bootclasspath "$JAR:$BT/core-lambda-stubs.jar" -Xlint:-options -Xlint:deprecation \
  -encoding UTF-8 -d build/classes $(find src -name '*.java')
"$BT/d8" --release --min-api 26 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q -j ../unsigned.apk classes.dex)

"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

# A local, debug-grade signing key for sideloading. Keep it: an update must be signed with
# the same key, or Android refuses it and the app has to be uninstalled first (losing its decks).
KS=signing/present.keystore
if [ ! -f "$KS" ]; then
  mkdir -p signing
  keytool -genkeypair -keystore "$KS" -storepass present -keypass present -alias present \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Present" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:present --key-pass pass:present \
  --out build/present.apk build/aligned.apk
"$BT/apksigner" verify build/present.apk

rm -f build/unsigned.apk build/aligned.apk build/present.apk.idsig
ls -l build/present.apk
shasum -a 256 build/present.apk
