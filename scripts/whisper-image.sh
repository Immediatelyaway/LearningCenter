#!/bin/sh
set -eu

architecture=${1:-$(docker info --format '{{.Architecture}}')}
case "$architecture" in
  aarch64|arm64)
    printf '%s\n' 'ghcr.io/ggml-org/whisper.cpp:main-arm64@sha256:979ca6a16618f02c9fb9bf38b6a97f00c6b6c115f31a380447d7ee3311329339'
    ;;
  amd64|x86_64)
    printf '%s\n' 'ghcr.io/ggml-org/whisper.cpp:main@sha256:3035ceb84e41a5b80466faeb92fc154d3ed2325ccb6b17d1369bf5afbbe68597'
    ;;
  *)
    printf 'Unsupported Docker architecture: %s\n' "$architecture" >&2
    exit 1
    ;;
esac
