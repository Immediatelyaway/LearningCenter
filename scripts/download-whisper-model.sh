#!/bin/sh
set -eu

root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
destination=${1:-"$root/models"}
model_name=ggml-base-q5_1.bin
checksum=422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898
official=https://huggingface.co/ggerganov/whisper.cpp/resolve/main
mirror=https://hf-mirror.com/ggerganov/whisper.cpp/resolve/main

verify() {
  if command -v sha256sum >/dev/null 2>&1; then
    printf '%s  %s\n' "$checksum" "$1" | sha256sum -c - >/dev/null
  else
    printf '%s  %s\n' "$checksum" "$1" | shasum -a 256 -c >/dev/null
  fi
}

download() {
  curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
    --connect-timeout 12 --max-time 240 --retry 1 --output "$temporary" "$1"
}

mkdir -p -- "$destination"
destination=$(CDPATH='' cd -- "$destination" && pwd)
model="$destination/$model_name"

if [ -f "$model" ]; then
  verify "$model" || {
    printf 'The existing model has an unexpected checksum: %s\n' "$model" >&2
    exit 1
  }
  printf '%s\n' "$model"
  exit
fi

temporary=$(mktemp "$destination/.$model_name.XXXXXXXX")
trap 'rm -f -- "$temporary"' EXIT
trap 'exit 1' HUP INT TERM

if ! download "${WHISPER_MODEL_SOURCE:-"$official/$model_name"}"; then
  printf 'First source unavailable. Trying the checksum-verified mirror.\n' >&2
  download "$mirror/$model_name"
fi
verify "$temporary"
chmod 0644 "$temporary"
mv -n -- "$temporary" "$model"
verify "$model"
printf '%s\n' "$model"
