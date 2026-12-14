#!/bin/bash
set -euo pipefail
dest=$1
shift
base="$(cd "$(dirname "$0")" && pwd)"
edition=${LINGUA_EDITION:-full}
[[ "$edition" == full || "$edition" == lite ]] || exit 2
mkdir -p "$dest"
if [[ -n "${LINGUA_SERVICE_DIR:-}" ]]; then
  cp "$LINGUA_SERVICE_DIR"/{service.jar,seed.mv.db,ggml-base-q5_1.bin,*-license.txt,ECDICT-LICENSE.txt} "$dest/"
  for platform in "$@"; do cp -R "$LINGUA_SERVICE_DIR/$platform" "$dest/"; done
else
  bash "$base/build.sh" "$dest"
  python3 "$base/runtime.py" "$base/../dist/cache" "$dest" "$@"
fi
if [[ "$edition" == lite ]]; then touch "$dest/lite"; fi
if [[ -n "${LINGUA_DESKTOP_UI:-}" ]]; then
  cp -R "$LINGUA_DESKTOP_UI/$edition" "$dest/ui"
else
  VITE_DESKTOP_EDITION="$edition" npm --prefix "$base/../../frontend" run build -- --outDir "$dest/ui"
fi
test -f "$dest/ui/index.html"
