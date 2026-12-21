#!/usr/bin/env bash
# Emulator smoke test (x86_64 debug builds, see .github/workflows/smoke.yml).
#   old      : install the v0.1.1 host (apks/host-old.apk) + the probe app, clone the probe, launch the copy
#   upgrade  : install the current host over it (adb install -r); the old copy must still be listed and launch
#   fresh    : on the upgraded host, add a new copy and launch it
#   clean    : uninstall, install the current host fresh, clone + launch
# A phase passes when the probe logs TARGET_STARTED from a MultiClone copy process (:pN).
set -u
OUT=smoke-out; mkdir -p $OUT
PKG=com.velora.mcsmoke
HOST=com.velora.multiclone
RESULT=0
adb wait-for-device
adb shell getprop ro.build.version.sdk | tee $OUT/sdk.txt
adb install -r apks/probe.apk 2>&1 | tee $OUT/install.txt

host_info() { adb shell dumpsys package $HOST | grep -E "targetSdk|versionName|versionCode" | head -3 | tr -s ' ' | tee -a $OUT/host.txt; }

# run_phase <name> [extra am args...]
run_phase() {
  local name=$1; shift
  echo "======== phase $name"
  adb logcat -c
  adb shell am start -W -n $HOST/.MainActivity > $OUT/$name-main.txt 2>&1
  sleep 12
  adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG "$@"
  for i in $(seq 1 36); do
    sleep 5
    if adb logcat -d -s MCSMOKE:I | grep -q "TARGET_STARTED"; then break; fi
  done
  sleep 3
  adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png $OUT/$name-screen.png >/dev/null
  adb logcat -d -v threadtime > $OUT/$name-logcat.txt
  adb shell ps -A -o USER,PID,NAME 2>/dev/null | grep -i velora > $OUT/$name-ps.txt || adb shell ps | grep -i velora > $OUT/$name-ps.txt || true
  echo "---- MCSMOKE"; grep MCSMOKE $OUT/$name-logcat.txt | sed 's/^.*MCSMOKE *: //' || true
  echo "---- FATAL / engine errors"
  grep -A25 "FATAL EXCEPTION" $OUT/$name-logcat.txt | head -80 || true
  grep -E "MultiCloneCrash|MultiCloneApp|MultiCloneEngine" $OUT/$name-logcat.txt | head -40 || true
  echo "---- processes"; cat $OUT/$name-ps.txt
  if grep -qE "MCSMOKE.*TARGET_STARTED.*process=$HOST:p[0-9]+" $OUT/$name-logcat.txt; then
    PHASE_OK=1
  else
    PHASE_OK=0
  fi
}

verdict() { # verdict <name> <ok>
  if [ "$2" = 1 ]; then echo "$1 PASS" | tee -a $OUT/result.txt; else echo "$1 FAIL" | tee -a $OUT/result.txt; RESULT=1; fi
}

# ---- old (0.1.1)
adb install -r -g apks/host-old.apk 2>&1 | tee -a $OUT/install.txt
host_info
run_phase old
verdict old $PHASE_OK
OLD_SLOT=$(grep -oE "MCSMOKE.*SLOT [0-9]+" $OUT/old-logcat.txt | grep -oE "[0-9]+$" | head -1)
echo "old copy slot: ${OLD_SLOT:-none}"

# ---- upgrade (current over 0.1.1)
adb install -r -g apks/host.apk 2>&1 | tee -a $OUT/install.txt
host_info
run_phase upgrade
OK=$PHASE_OK
if [ -n "${OLD_SLOT:-}" ] && grep -qE "MCSMOKE.*LIST n=[0-9]+ .*$PKG@$OLD_SLOT" $OUT/upgrade-logcat.txt; then
  echo "old copy $PKG@$OLD_SLOT still listed after upgrade"
else
  echo "old copy NOT listed after upgrade"; OK=0
fi
grep -q "MCSMOKE.*ADD created" $OUT/upgrade-logcat.txt && { echo "upgrade phase had to re-add the copy"; OK=0; }
verdict upgrade $OK

# ---- fresh copy on the upgraded host
run_phase fresh --ez add true
OK=$PHASE_OK
grep -qE "MCSMOKE.*ADD created=\[[0-9]" $OUT/fresh-logcat.txt || { echo "no copy created"; OK=0; }
verdict fresh $OK

# ---- clean install of the current host
adb uninstall $HOST >/dev/null 2>&1 || true
adb install -r -g apks/host.apk 2>&1 | tee -a $OUT/install.txt
host_info
run_phase clean
OK=$PHASE_OK
grep -qE "MCSMOKE.*ADD created=\[[0-9]" $OUT/clean-logcat.txt || { echo "no copy created"; OK=0; }
verdict clean $OK

echo "======== results (API $(cat $OUT/sdk.txt | tr -d '\r'))"; cat $OUT/result.txt
[ $RESULT = 0 ] && echo "SMOKE PASS" || echo "SMOKE FAIL"
exit $RESULT
