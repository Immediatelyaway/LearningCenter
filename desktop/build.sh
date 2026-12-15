#!/bin/bash
set -euo pipefail

source_dir="$(cd "$(dirname "$0")" && pwd)"
output_dir="${1:-$source_dir/dist}"
mkdir -p "$output_dir"
output_dir="$(cd "$output_dir" && pwd)"
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT

name="映语"
if [[ "${LINGUA_EDITION:-full}" == lite ]]; then name="映语精简版"; fi
application="$stage/$name.app"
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
if [[ "$name" == 映语精简版 ]]; then
  /usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier io.lingua.desktop.lite" -c "Set :CFBundleName $name" -c "Set :CFBundleDisplayName $name" -c "Add :LinguaLite bool true" "$contents/Info.plist"
fi
bash "$source_dir/service/stage.sh" "$contents/Resources/Service" mac-aarch64 mac-x64
for architecture in arm64 x86_64; do
  binary="$stage/Lingua-$architecture"
  xcrun swiftc -O -D DESKTOP_SHELL -enable-bare-slash-regex -target "$architecture-apple-macosx14.0" -sdk "$sdk" \
    -module-cache-path "$stage/cache" "$source_dir/main.swift" "$source_dir/LocalMedia.swift" "$source_dir/LocalPlayback.swift" "$source_dir/MatroskaStream.swift" "$source_dir/LocalAudioExcerpt.swift" "$source_dir/LocalWaveform.swift" "$source_dir/EmbeddedService.swift" "$source_dir/../apple/MovieCache.swift" -o "$binary"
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
ditto -c -k --norsrc --noextattr --keepParent "$application" "$stage/$name-macOS.zip"
ditto -x -k "$stage/$name-macOS.zip" "$stage/verify"
codesign --verify --strict --deep "$stage/verify/$name.app"
ditto --norsrc --noextattr "$application" "$output_dir/$name.app"
mv -f "$stage/$name-macOS.zip" "$output_dir/$name-macOS.zip"
printf '%s\n' "$output_dir/$name.app" "$output_dir/$name-macOS.zip"
