#!/bin/bash
# Builds "build/Tether Sync.app". With --install, also copies it to Applications and opens it.
set -euo pipefail
cd "$(dirname "$0")"

app="build/Tether Sync.app"
installed="/Applications/Tether Sync.app"

swift build -c release --product TetherSync

rm -rf build
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" build/AppIcon.iconset
cp "$(swift build -c release --show-bin-path)/TetherSync" "$app/Contents/MacOS/"
cp Support/Info.plist "$app/Contents/"
for size in 16 32 128 256 512; do
  sips -z $size $size Support/icon.png --out "build/AppIcon.iconset/icon_${size}x${size}.png" >/dev/null
  sips -z $((size * 2)) $((size * 2)) Support/icon.png --out "build/AppIcon.iconset/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil --convert icns --output "$app/Contents/Resources/AppIcon.icns" build/AppIcon.iconset

# With a certificate from Apple, macOS recognizes a new build as the same app, so that it keeps
# the permission to use the local network
identity=$(security find-identity -v -p codesigning | awk '/"(Apple Development|Developer ID Application):/ { print $2; exit }')
if [ -z "$identity" ]; then
  identity=-
  echo "No Apple certificate found, so macOS may ask for local network access again after each build."
  echo "To create one for free, open Xcode > Settings > Accounts, add your Apple ID, then choose"
  echo "Manage Certificates > + > Apple Development."
fi
codesign --force --sign "$identity" "$app"
echo "Built $app"

if [ "${1:-}" = "--install" ]; then
  osascript -e 'quit app id "com.minislop.tethersync.mac"' >/dev/null 2>&1 || true
  while pgrep -xq TetherSync; do sleep 0.2; done
  rm -rf "$installed"
  ditto "$app" "$installed"
  open "$installed"
  echo "Installed $installed"
fi
