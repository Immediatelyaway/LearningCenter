#!/bin/bash
set -eu
cd "$(dirname "$0")"
out=${1:-"$PWD/dist"}
for sdk in iphonesimulator iphoneos; do
  xcodebuild -project Lingua.xcodeproj -scheme Lingua -configuration Release -sdk "$sdk" -derivedDataPath "$out" CODE_SIGNING_ALLOWED=NO build
done
