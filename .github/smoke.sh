#!/usr/bin/env bash
# Emulator smoke test: install MultiClone (debug) + the probe app, clone the probe, launch the copy,
# and check the copy really ran inside a MultiClone process.
set -u
OUT=smoke-out; mkdir -p $OUT
adb wait-for-device
adb shell getprop ro.build.version.sdk | tee $OUT/sdk.txt
adb install -r -g app/build/outputs/apk/debug/MultiClone-*-debug.apk 2>&1 | tee $OUT/install.txt
adb install -r smoketarget/build/outputs/apk/debug/smoketarget-debug.apk 2>&1 | tee -a $OUT/install.txt
adb shell dumpsys package com.velora.multiclone | grep -E "targetSdk|versionName" | tee $OUT/host.txt
adb logcat -c
adb shell am start -W -n com.velora.multiclone/.MainActivity | tee $OUT/main.txt
sleep 15
adb shell pidof com.velora.multiclone | tee $OUT/main_pid.txt
adb shell am start -n com.velora.multiclone/.SmokeActivity --es pkg com.velora.mcsmoke
for i in $(seq 1 30); do
  sleep 5
  if adb logcat -d -s MCSMOKE:I | grep -q "TARGET_STARTED"; then break; fi
done
sleep 5
adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png $OUT/screen.png >/dev/null
adb logcat -d -v threadtime > $OUT/logcat.txt
adb shell ps -A -o USER,PID,NAME | grep -i velora > $OUT/ps.txt || true
echo "==== MCSMOKE"; grep MCSMOKE $OUT/logcat.txt || true
echo "==== FATAL"; grep -A25 "FATAL EXCEPTION" $OUT/logcat.txt | head -120 || true
echo "==== processes"; cat $OUT/ps.txt
if grep -E "MCSMOKE.*TARGET_STARTED.*process=com\.velora\.multiclone:p[0-9]+" $OUT/logcat.txt; then
  echo "SMOKE PASS"; echo PASS > $OUT/result.txt; exit 0
fi
echo "SMOKE FAIL"; echo FAIL > $OUT/result.txt; exit 1
