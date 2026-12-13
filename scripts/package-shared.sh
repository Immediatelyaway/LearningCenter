#!/bin/bash
# Stage an isolated, prebuilt release for a small host with existing TLS.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${LINGUA_ORIGIN:?Set the external HTTPS origin with optional port}"
[[ "$LINGUA_ORIGIN" =~ ^https://[a-zA-Z0-9.-]+(:[1-9][0-9]{0,4})?$ ]] || exit 2
port=443
if [[ "${LINGUA_ORIGIN#https://}" == *:* ]]; then
  port=${LINGUA_ORIGIN##*:}
  ((port >= 1024 && port <= 65535)) || exit 2
fi
jar=${1:?provide the built Spring Boot jar}
out=${2:?provide a new staging directory}
unzip -tq "$jar" >/dev/null
unzip -p "$jar" META-INF/MANIFEST.MF | grep -q '^Start-Class: io.lingua.workspace'
mkdir "$out"
mkdir -p "$out/backend" "$out/frontend/dist" "$out/deploy"
cp "$jar" "$out/backend/workspace.jar"
cat > "$out/backend/Dockerfile" <<'IMAGE'
FROM nginx:1.28-alpine
RUN sed -i s/dl-cdn.alpinelinux.org/mirrors.aliyun.com/g /etc/apk/repositories && apk add --no-cache openjdk21-jre-headless
IMAGE
sed -n '/^FROM eclipse-temurin/,$p' backend/Dockerfile | sed '1d;s|COPY --from=build .* /app/workspace.jar|COPY workspace.jar /app/workspace.jar|' >> "$out/backend/Dockerfile"
cp deploy/{compose.yaml,shared-host.yaml} "$out/deploy/"
cp deploy/Dockerfile.release "$out/deploy/Dockerfile.web"
if [[ "$port" == 443 ]]; then
  cp deploy/nginx.conf "$out/deploy/"
  sed '/^  web:$/,$d' deploy/shared-host.yaml > "$out/deploy/shared-host.yaml"
  printf 'BIND_ADDRESS=127.0.0.1\nWEB_PORT=3000\n' > "$out/ports.env"
else
sed 's|listen 80;|listen 80 ssl;\
  ssl_certificate /etc/lingua-tls/fullchain.pem;\
  ssl_certificate_key /etc/lingua-tls/privkey.pem;\
  ssl_protocols TLSv1.2 TLSv1.3;\
  absolute_redirect off;|' deploy/nginx.conf > "$out/deploy/nginx.conf"
printf 'BIND_ADDRESS=0.0.0.0\nWEB_PORT=%s\n' "$port" > "$out/ports.env"
fi
tar -C frontend/dist --exclude=downloads -cf - . | tar -C "$out/frontend/dist" -xf -
python3 scripts/stage-downloads.py "$out/frontend/dist/downloads"
(cd "$out/frontend/dist/downloads" && shasum -a 256 -c SHA256SUMS)
