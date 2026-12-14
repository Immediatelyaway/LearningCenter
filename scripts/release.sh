#!/bin/bash
# Build on macOS. Only explicit --cloud publishes. Remote secrets never enter the release archive.
set -euo pipefail
cd "$(dirname "$0")/.."
mode=${1:---local}
case "$mode" in
  --cloud)
    : "${LINGUA_SSH:?Set the SSH alias for the Docker host}"
    : "${LINGUA_ORIGIN:?Set the HTTPS origin}"
    [[ "$LINGUA_SSH" =~ ^[a-zA-Z0-9][a-zA-Z0-9._@-]*$ && "$LINGUA_ORIGIN" =~ ^https://[a-zA-Z0-9.-]+$ ]] || exit 2
    export LINGUA_ORIGIN
    ssh -o BatchMode=yes "$LINGUA_SSH" 'test -s "$HOME/.lingua.env" && docker compose version'
    ;;
  --local) unset LINGUA_ORIGIN ;;
  *) echo "usage: bash scripts/release.sh [--local|--cloud]" >&2; exit 2 ;;
esac
(cd frontend && npm test && npm run build)
for edition in lite full; do
  LINGUA_EDITION="$edition" bash desktop/build.sh
  LINGUA_EDITION="$edition" bash desktop/windows/build.sh
done
python3 scripts/stage-downloads.py
if [[ "$mode" == --local ]]; then
  python3 scripts/stage-downloads.py deploy/downloads-built
  exit 0
fi
release=$(node -p "require('./frontend/dist/release.json').release")
export COPYFILE_DISABLE=1
tar -czf - backend/Dockerfile backend/pom.xml backend/src/main frontend/dist deploy/{Caddyfile,compose.yaml,cloud.yaml,Dockerfile.release,nginx.conf} |
  ssh -o BatchMode=yes "$LINGUA_SSH" "set -eu; umask 077; mkdir -p lingua/releases/$release; cd lingua/releases/$release; tar -xzf -; cp deploy/Dockerfile.release deploy/Dockerfile.web; SITE_HOST=${LINGUA_ORIGIN#https://} BIND_ADDRESS=127.0.0.1 docker compose --env-file \"\$HOME/.lingua.env\" -p lingua-cloud -f deploy/compose.yaml -f deploy/cloud.yaml up -d --build --wait"
curl -fsS --retry 8 --retry-all-errors "$LINGUA_ORIGIN/release.json" | grep -F "$release"
curl -fsS "$LINGUA_ORIGIN/api/v1/auth/csrf" >/dev/null
for file in version.txt SHA256SUMS Lingua-{,Lite-}{macOS,Windows-x64}.zip; do
  curl -fsS "$LINGUA_ORIGIN/downloads/$file" | cmp - "frontend/dist/downloads/$file"
done
