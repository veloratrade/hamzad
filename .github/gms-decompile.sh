#!/usr/bin/env bash
set -u
mkdir -p gms-out
curl -sSL -o jadx.zip https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip
mkdir -p jadx && (cd jadx && unzip -q ../jadx.zip)
APK=$(ls -S gms-apk/*.apk | head -1)
SDK=$(cat gms-out/version.txt | grep -o 'versionName=[0-9.]*' | head -1)
echo "$SDK" > gms-out/ver.txt
# GMS 26.11 (API 37): chimera module extraction / config write path
CLASSES="aarf aarn aarm aaqa aaqq abay abbd abav aare bcbh com.google.android.gms.common.app.GmsApplication"
for c in $CLASSES; do
  timeout 900 jadx/bin/jadx -q --no-res --show-bad-code --single-class "$c" -d "gms-out/src-$c" "$APK" -j 4 >/dev/null 2>&1 || echo "jadx $c failed" >> gms-out/errors.txt
done
find gms-out -name '*.java' > gms-out/files.txt
