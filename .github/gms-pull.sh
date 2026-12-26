#!/usr/bin/env bash
set -u
mkdir -p gms-apk gms-out
adb shell dumpsys package com.google.android.gms | grep -E "versionName|codePath" | head -5 > gms-out/version.txt
for p in $(adb shell pm path com.google.android.gms | tr -d '\r' | sed 's/^package://'); do
  adb pull "$p" gms-apk/ || true
done
ls -la gms-apk | tee gms-out/apks.txt
