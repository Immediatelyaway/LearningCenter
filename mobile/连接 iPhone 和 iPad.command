#!/bin/bash
set -eu
cd "$(dirname "$0")"
export PATH="/usr/local/bin:/opt/homebrew/bin:/Applications/Docker.app/Contents/Resources/bin:$PATH"
project=lingua-mvp-package
port=8089
if ! image=$(docker inspect -f '{{.Config.Image}}' "${project}-web-1" 2>/dev/null); then
  echo '请先启动 Docker Desktop 和本机映语服务。'; exit 1
fi
ip=''
for dev in en0 en1 en2; do
  candidate=$(ipconfig getifaddr "$dev" 2>/dev/null || true)
  case "$candidate" in
    10.*|192.168.*|172.1[6-9].*|172.2[0-9].*|172.3[01].*) ip="$candidate"; break ;;
  esac
done
if [ -z "$ip" ]; then echo '未找到本地网络，请检查 Wi-Fi 或网线。'; exit 1; fi
echo '此窗口开启期间，同一局域网内的手机和平板可通过临时连接码访问映语。'
echo '仅在可信的私人网络中使用，局域网 HTTP 连接不加密。'
read -r -p '按回车开启，按 Control-C 退出。' _
umask 077
folder=$(mktemp -d)
name=lingua-mobile-$(openssl rand -hex 5)
finish() {
  docker stop -t 1 "$name" >/dev/null 2>&1 || true
  rm -f "$folder/default.conf" "$folder/pair.html"
  rmdir "$folder"
}
trap finish EXIT
trap 'exit 0' INT TERM HUP
code=$(openssl rand -hex 32 | tr -cd 0-9 | cut -c1-10)
[ "${#code}" -eq 10 ] || exit 1
token=$(openssl rand -hex 32)
sed -e "s/__HOST__/$ip/g" -e "s/__CODE__/$code/g" -e "s/__TOKEN__/$token/g" gateway.conf > "$folder/default.conf"
cp pair.html "$folder"
chmod 644 "$folder/pair.html"
docker run --detach --rm --name "$name" --network "${project}_default" \
  --publish "$ip:$port:80" --volume "$folder:/etc/nginx/conf.d:ro" \
  --entrypoint nginx "$image" -g 'daemon off;' >/dev/null
url="http://$ip:$port"
echo "用 iPhone 或 iPad 相机扫码，或在 Safari 打开 $url"
echo "临时连接码  $code"
echo "$url/#$code" | swift qr.swift 2>/dev/null || echo '请使用上方地址和连接码。'
echo '用常用账号登录。在 Safari 点「分享」→「添加到主屏幕」。'
echo '请保持 Mac 唤醒和此窗口打开。按回车或 Control-C 停止共享。'
read -r _
