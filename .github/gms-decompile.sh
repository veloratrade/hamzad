#!/usr/bin/env bash
set -u
mkdir -p gms-out
curl -sSL -o jadx.zip https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip
mkdir -p jadx && (cd jadx && unzip -q ../jadx.zip)
APK=$(ls -S gms-apk/*.apk | head -1)
cp "$APK" gms-out/gms-base.apk
# classes from the API 36 soak crash stack (GMS 25.08.34) and the location service
for c in filb caws cawt caww cavq ezur cbvx; do
  timeout 900 jadx/bin/jadx -q --no-res --single-class "$c" -d "gms-out/src-$c" "$APK" -j 4 >/dev/null 2>&1 || echo "jadx $c failed" >> gms-out/errors.txt
done
find gms-out -name '*.java' | head -50 > gms-out/files.txt
