#!/bin/sh
# Builds build/karaoke.apk with Google's build tools alone, no Gradle.
# ADBLOCK=1 adds the experimental ad blocker. Never publish that build.
set -eu
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
TOOLS="$SDK/build-tools/36.0.0"
JAR="$SDK/platforms/android-36/android.jar"
# Standard Android debug key. Updates install over the old app only if it stays the same.
KEYS="$HOME/.android/debug.keystore"

rm -rf build
mkdir -p build/classes "$HOME/.android"
[ -f "$KEYS" ] || keytool -genkeypair -keystore "$KEYS" -storepass android -keypass android \
  -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"

"$TOOLS/aapt2" compile --dir res -o build/res.zip
"$TOOLS/aapt2" link -o build/unsigned.apk --manifest AndroidManifest.xml -I "$JAR" -A ../public ${ADBLOCK:+-A experimental} build/res.zip
javac -Xlint:-options --release 17 -cp "$JAR" -d build/classes $(find src -name '*.java')
"$TOOLS/d8" --release --min-api 26 --lib "$JAR" --output build $(find build/classes -name '*.class')
(cd build && zip -q unsigned.apk classes.dex)
"$TOOLS/zipalign" -f 4 build/unsigned.apk build/aligned.apk
"$TOOLS/apksigner" sign --ks "$KEYS" --ks-pass pass:android --out build/karaoke.apk build/aligned.apk
"$TOOLS/apksigner" verify build/karaoke.apk
ls -l build/karaoke.apk
