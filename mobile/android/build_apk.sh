#!/bin/bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
DIST_DIR="$ROOT_DIR/dist"
BUILD_DIR="$SCRIPT_DIR/build"

ANDROID_SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BUILD_TOOLS="$ANDROID_SDK/build-tools/34.0.0"
PLATFORM_JAR="$ANDROID_SDK/platforms/android-34/android.jar"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$BUILD_DIR/compiled_res" "$DIST_DIR"

echo "1. Compiling resources with aapt2..."
"$BUILD_TOOLS/aapt2" compile --dir "$SCRIPT_DIR/res" -o "$BUILD_DIR/compiled_res/res.zip"
"$BUILD_TOOLS/aapt2" link \
  -I "$PLATFORM_JAR" \
  --manifest "$SCRIPT_DIR/AndroidManifest.xml" \
  -R "$BUILD_DIR/compiled_res/res.zip" \
  --java "$BUILD_DIR/gen" \
  -o "$BUILD_DIR/unaligned.apk"

echo "2. Compiling Java sources..."
javac -source 11 -target 11 -classpath "$PLATFORM_JAR" \
  -d "$BUILD_DIR/classes" \
  "$SCRIPT_DIR/src/com/pocketpad/app/"*.java

echo "3. Converting to DEX with d8..."
"$BUILD_TOOLS/d8" --lib "$PLATFORM_JAR" --output "$BUILD_DIR/dex" \
  $(find "$BUILD_DIR/classes" -name "*.class")

echo "4. Packaging DEX into APK..."
cp "$BUILD_DIR/unaligned.apk" "$BUILD_DIR/unsigned.apk"
(cd "$BUILD_DIR/dex" && zip -q "$BUILD_DIR/unsigned.apk" classes.dex)

echo "5. Zipaligning..."
"$BUILD_TOOLS/zipalign" -f 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

KEYSTORE="$SCRIPT_DIR/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  echo "Generating local debug keystore..."
  keytool -genkeypair -v -keystore "$KEYSTORE" \
    -storepass android -alias androiddebugkey -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=PocketPad,O=PocketPad,C=US"
fi

echo "6. Signing APK..."
APK_PATH="$DIST_DIR/PocketPad-Android.apk"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" --ks-pass pass:android \
  --key-pass pass:android --ks-key-alias androiddebugkey \
  --out "$APK_PATH" "$BUILD_DIR/aligned.apk"

rm -f "$APK_PATH.idsig"
echo "Done: $APK_PATH"
