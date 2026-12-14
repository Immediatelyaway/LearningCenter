#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
stage="$(mktemp -d)"
trap 'rm -f "$stage/storage"; rmdir "$stage"' EXIT
xcrun swiftc -parse-as-library -target "$(uname -m)-apple-macosx14.0" LibraryStorage.swift ReaderView.swift StudyPad.swift WorkspaceStyle.swift DeviceSpeech.swift MovieCache.swift tests/StorageTests.swift -o "$stage/storage"
"$stage/storage"
