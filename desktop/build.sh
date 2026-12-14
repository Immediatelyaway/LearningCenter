#!/bin/bash
set -euo pipefail

source_dir="$(cd "$(dirname "$0")" && pwd)"
output_dir="${1:-$source_dir/dist}"
mkdir -p "$output_dir"
output_dir="$(cd "$output_dir" && pwd)"
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT

application="$stage/映语.app"
contents="$application/Contents"
mkdir -p "$contents/MacOS" "$contents/Resources"
cp "$source_dir/Info.plist" "$contents/"
/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$contents/Info.plist" >/dev/null

version="$(cat "$source_dir/version.txt")"
/usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString $version" "$contents/Info.plist"
if [[ -n "${LINGUA_ORIGIN:-}" ]]; then
  [[ "$LINGUA_ORIGIN" =~ ^https://[a-zA-Z0-9.-]+(:[1-9][0-9]{0,4})?$ ]] || exit 2
  /usr/libexec/PlistBuddy -c "Add :LinguaOrigin string $LINGUA_ORIGIN" "$contents/Info.plist"
fi

sdk="$(xcrun --sdk macosx --show-sdk-path)"
binaries=()
npm --prefix "$source_dir/../frontend" run build:apple
cp -R "$source_dir/../frontend/dist-apple" "$contents/Resources/LocalUI"
swift_flags=(-D LOCAL_RELEASE)
if [[ -n "${LINGUA_SIGN_IDENTITY:-}" ]]; then
  : "${LINGUA_PROFILE:?Provide the Apple login provisioning profile}"
  cp "$LINGUA_PROFILE" "$contents/embedded.provisionprofile"
  swift_flags+=(-D LINGUA_APPLE_SIGN_IN)
fi
for architecture in arm64 x86_64; do
  binary="$stage/Lingua-$architecture"
  xcrun swiftc ${swift_flags[@]+"${swift_flags[@]}"} -O -enable-bare-slash-regex -target "$architecture-apple-macosx14.0" -sdk "$sdk" \
    -module-cache-path "$stage/cache" -parse-as-library "$source_dir"/../apple/{LinguaApp,LocalBridge,LocalCatalog,MovieCache,DeviceSpeech,ReaderView,LibraryStorage}.swift -o "$binary"
  binaries+=("$binary")
done
xcrun lipo -create "${binaries[@]}" -output "$contents/MacOS/Lingua"

swift -module-cache-path "$stage/cache" "$source_dir/make-icon.swift" "$source_dir/../frontend/public/mark.svg" "$stage/Lingua.iconset"
iconutil --convert icns "$stage/Lingua.iconset" --output "$contents/Resources/Lingua.icns"
if [[ -n "${LINGUA_SIGN_IDENTITY:-}" ]]; then
  : "${LINGUA_SIGN_ENTITLEMENTS:?Provide the profile-specific entitlements}"
  codesign --force --options runtime --sign "$LINGUA_SIGN_IDENTITY" --entitlements "$LINGUA_SIGN_ENTITLEMENTS" "$application"
else
  codesign --force --sign - "$application"
fi
codesign --verify --strict "$application"

# Verify the archive in a fresh directory before publishing to a synced folder.
ditto -c -k --norsrc --noextattr --keepParent "$application" "$stage/映语-macOS.zip"
ditto -x -k "$stage/映语-macOS.zip" "$stage/verify"
codesign --verify --strict --deep "$stage/verify/映语.app"
ditto --norsrc --noextattr "$application" "$output_dir/映语.app"
mv -f "$stage/映语-macOS.zip" "$output_dir/映语-macOS.zip"
printf '%s\n' "$output_dir/映语.app" "$output_dir/映语-macOS.zip"
