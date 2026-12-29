#!/bin/bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
BUILD_DIR="$SCRIPT_DIR/build"
DIST_DIR="$ROOT_DIR/dist"
APP_NAME="PocketPad.app"
APP_DIR="$BUILD_DIR/$APP_NAME"
DMG_PATH="$DIST_DIR/PocketPad-macOS-arm64.dmg"
ICNS_PATH="$ROOT_DIR/assets/PocketPad.icns"

rm -rf "$BUILD_DIR"
mkdir -p "$APP_DIR/Contents/MacOS" "$APP_DIR/Contents/Resources" "$DIST_DIR"

cp "$SCRIPT_DIR/Info.plist" "$APP_DIR/Contents/Info.plist"
if [ -f "$ICNS_PATH" ]; then
  cp "$ICNS_PATH" "$APP_DIR/Contents/Resources/PocketPad.icns"
fi

echo "Compiling PocketPad for arm64..."
swiftc -O -target arm64-apple-macosx12.0 \
  -framework Cocoa -framework SwiftUI -framework Network -framework ApplicationServices \
  "$SCRIPT_DIR/main.swift" \
  -o "$APP_DIR/Contents/MacOS/PocketPad"

codesign --force --deep --sign - "$APP_DIR"

echo "Creating DMG at $DMG_PATH..."
rm -f "$DMG_PATH"
ln -s /Applications "$BUILD_DIR/Applications"
hdiutil create -volname "PocketPad" -srcfolder "$BUILD_DIR" -ov -format UDZO "$DMG_PATH"

if [ -z "${CI:-}" ] && command -v tccutil >/dev/null 2>&1; then
  echo "Resetting local Accessibility entry for com.pocketpad.app..."
  tccutil reset Accessibility com.pocketpad.app >/dev/null 2>&1 || true
fi

echo "Done: $DMG_PATH"
