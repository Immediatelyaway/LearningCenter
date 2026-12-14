#!/bin/bash
set -eu
cd "$(dirname "$0")"
out=${1:-"$PWD/dist"}
origin=${LINGUA_ORIGIN:-}
[[ -z "$origin" || "$origin" =~ ^https://[a-zA-Z0-9.-]+(:[1-9][0-9]{0,4})?$ ]] || exit 2
npm --prefix ../frontend run build:apple
for sdk in iphonesimulator iphoneos; do
  xcodebuild -project Lingua.xcodeproj -scheme Lingua -configuration Release -sdk "$sdk" -derivedDataPath "$out" CODE_SIGNING_ALLOWED=NO LINGUA_ACCOUNT_ORIGIN="$origin" build
done
