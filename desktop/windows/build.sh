#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
origin=${LINGUA_ORIGIN:-}
[[ -z "$origin" || "$origin" =~ ^https://[a-zA-Z0-9.-]+(:[1-9][0-9]{0,4})?$ ]] || exit 2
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
lite=false
name=映语
if [[ "${LINGUA_EDITION:-full}" == lite ]]; then lite=true; name=映语精简版; fi
bash ../service/stage.sh "$stage/Service" windows-x64
mcs -sdk:4.8 -platform:x64 -optimize+ -out:"$stage/Service/windows-x64/caption-reader.exe" CaptionReader.cs
if [[ "$lite" == false ]]; then python3 ../../agent-service/package_windows.py "$stage/Service/agent"; fi
echo "class Release { public const bool Lite=$lite; public const string Origin=\"$origin\", Version=\"$version\"; }" > "$stage/Release.cs"
mcs -sdk:4.8 -target:winexe -resource:StudyPlayer.js,StudyPlayer.js -platform:x64 -out:"$stage/Lingua.exe" -r:System.Windows.Forms -r:System.Drawing -r:System.Net.Http -r:System.Web.Extensions LocalMedia.cs -r:"$stage/Microsoft.Web.WebView2.Core.dll" -r:"$stage/Microsoft.Web.WebView2.WinForms.dll" Lingua.cs "$stage/Release.cs"
(cd "$stage" && zip -qr Windows.zip ./*.dll Lingua.exe LICENSE.txt Service)
mv "$stage/Windows.zip" "$output_dir/$name-Windows-x64.zip"
