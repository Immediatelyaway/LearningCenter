#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
origin=${LINGUA_ORIGIN:-http://127.0.0.1:8088}
[[ "$origin" =~ ^https://[a-zA-Z0-9.-]+(:[1-9][0-9]{0,4})?$ || "$origin" == http://127.0.0.1:8088 ]] || exit 2
output_dir=${1:-../dist}
mkdir -p "$output_dir" ../dist
version="$(cat ../version.txt)"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
package=${WEBVIEW_PACKAGE:-../dist/webview.zip}
if [ ! -f "$package" ]; then
  curl -fsSL --retry 2 https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/1.0.2903.40/microsoft.web.webview2.1.0.2903.40.nupkg -o "$package"
fi
echo "ef128016dd1e51c59178c827ed5b8aa3322c57afa8675d930f8109505542ad74  $package" | shasum -a 256 -c -
unzip -jq "$package" 'lib/net462/Microsoft.Web.WebView2.Core.dll' 'lib/net462/Microsoft.Web.WebView2.WinForms.dll' 'runtimes/win-x64/native/WebView2Loader.dll' LICENSE.txt -d "$stage"
echo "class Release { public const string Origin=\"$origin\", Version=\"$version\"; }" > "$stage/Release.cs"
mcs -sdk:4.8 -target:winexe -platform:x64 -out:"$stage/Lingua.exe" -r:System.Windows.Forms -r:System.Drawing -r:System.Net.Http -r:"$stage/Microsoft.Web.WebView2.Core.dll" -r:"$stage/Microsoft.Web.WebView2.WinForms.dll" Lingua.cs "$stage/Release.cs"
zip -jq "$stage/Windows.zip" "$stage"/*.dll "$stage/Lingua.exe" "$stage/LICENSE.txt"
mv "$stage/Windows.zip" "$output_dir/映语-Windows-x64.zip"
