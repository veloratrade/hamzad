#!/usr/bin/env bash
# Google Play services smoke (x86_64 Google Play emulator image, see .github/workflows/build.yml).
# Proves a copy sees Google Play services the way an app such as Hark checks it:
# GoogleApiAvailability.isGooglePlayServicesAvailable() == 0 (SUCCESS) inside the copy, and the
# copy's com.google.android.gms / com.android.vending carry the same signing certificate as the
# phone's real ones.
#   native  : the probe app itself (not a copy) on this image: must be SUCCESS, gives the real
#             GMS / Play Store signatures                                               (gate)
#   v021    : a copy made and launched by 0.2.1 (same engine as 0.2.2 on the owner's phone);
#             0.2.2 and older showed SERVICE_MISSING (1) here                          (info)
#   upgrade : current host over 0.2.1, launch that existing copy: GMS available         (gate)
#   relaunch: launch the same copy again                                                 (gate)
#   fresh   : add a new copy on the upgraded host and launch it                          (gate)
#   clean   : uninstall, fresh install of the current host, clone + launch               (gate)
set -u
OUT=smoke-out; mkdir -p $OUT
PKG=com.velora.mcsmoke
HOST=com.velora.multiclone
RESULT=0
adb wait-for-device
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); echo "$SDK" > $OUT/sdk.txt
adb shell getprop ro.build.version.release | tee $OUT/release.txt
adb logcat -G 16M || true
res() { echo "$*" | tee -a $OUT/result.txt; }
shot() { timeout 30 adb shell screencap -p /sdcard/shot.png >/dev/null 2>&1 && timeout 30 adb pull /sdcard/shot.png "$1" >/dev/null 2>&1 || true; }
mkdir -p $OUT/screens
field() { grep "MCSMOKE.*TARGET_STARTED" "$1" | tail -1 | grep -oE " $2=[^ ]*" | cut -d= -f2; }
CUR_VER=$(sed -n 's/.*versionName "\(.*\)".*/\1/p' app/build.gradle | head -1)

timeout 60 adb shell pm list packages | grep -E "com.google.android.gms$|com.android.vending$|com.google.android.gsf$" | tee $OUT/google-packages.txt
timeout 60 adb shell dumpsys package com.google.android.gms | grep -m2 -E "versionName|versionCode" | tee -a $OUT/google-packages.txt

install_host() {
  local log; log=$(timeout 240 adb install -r -g "$1" 2>&1); echo "$log" | tee -a $OUT/install.txt
  local ver; ver=$(timeout 60 adb shell dumpsys package $HOST | grep -m1 -oE "versionName=[^ ]+" | cut -d= -f2 | tr -d '\r')
  if echo "$log" | grep -q "^Success" && [ "$ver" = "$2" ]; then res "install $1 -> $ver OK"
  else res "install $1 FAIL (expected $2, installed ${ver:-none})"; RESULT=1; fi
}

wait_started() { # wait_started <seconds>
  for i in $(seq 1 $(( $1 / 5 ))); do
    sleep 5
    timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "TARGET_STARTED" && return 0
  done
  return 1
}

# ---- native: the probe as a normal app
adb install -r apks/probe.apk 2>&1 | tee $OUT/install.txt
adb logcat -c
timeout 30 adb shell am start -n $PKG/.ProbeActivity
wait_started 60
sleep 2
timeout 90 adb logcat -d -v threadtime > $OUT/native-logcat.txt
grep "MCSMOKE" $OUT/native-logcat.txt | sed 's/^.*MCSMOKE *: //'
N_AVAIL=$(field $OUT/native-logcat.txt gmsAvail)
N_GMS=$(field $OUT/native-logcat.txt gms)
N_GSIG=$(field $OUT/native-logcat.txt gmsSig)
N_VSIG=$(field $OUT/native-logcat.txt vendingSig)
res "native gms=${N_GMS:-?} gmsAvail=${N_AVAIL:-?} gmsSig=${N_GSIG:-?} vendingSig=${N_VSIG:-?}"
if [ "${N_AVAIL:-}" = 0 ] && [ -n "${N_GSIG:-}" ] && [ "${N_GSIG}" != missing ] && [ "${N_GSIG}" != none ]; then
  res "native PASS"
else
  res "native FAIL: this image's own Google Play services are not available to a normal app"; RESULT=1
fi
timeout 30 adb shell am force-stop $PKG

# launch_copy <phase> [extra am args...] : SmokeActivity lists, adds a copy if none (or --ez add
# true), launches it; sets COPY_OK=1 when the probe ran as a copy (a process of the host's user).
launch_copy() {
  local name=$1; shift
  echo "======== phase $name"
  adb logcat -c
  timeout 60 adb shell am start -W -n $HOST/.MainActivity > $OUT/$name-main.txt 2>&1 || true
  sleep 8
  shot $OUT/$name-main.png
  timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG "$@"
  wait_started 240 || echo "$name: no TARGET_STARTED"
  sleep 3
  timeout 30 adb shell screencap -p /sdcard/s.png && timeout 30 adb pull /sdcard/s.png $OUT/$name-screen.png >/dev/null
  timeout 90 adb logcat -d -v threadtime > $OUT/$name-logcat.txt
  timeout 30 adb shell ps -A -o USER,PID,NAME 2>/dev/null | grep -i velora > $OUT/$name-ps.txt || true
  echo "---- MCSMOKE"; grep MCSMOKE $OUT/$name-logcat.txt | sed 's/^.*MCSMOKE *: //' || true
  echo "---- engine GMS sync"; grep -E "MultiCloneEngine.*GMS slot|MultiCloneCrash.*Google" $OUT/$name-logcat.txt | sed 's/^.*: //' | head -20 || true
  echo "---- availability log"; grep -E "GooglePlayServicesUtil|GoogleApiAvailability" $OUT/$name-logcat.txt | head -10 || true
  echo "---- FATAL"; grep -A20 "FATAL EXCEPTION" $OUT/$name-logcat.txt | head -60 || true
  local host_user; host_user=$(awk -v h=$HOST '$3==h {print $1; exit}' $OUT/$name-ps.txt)
  local pid; pid=$(field $OUT/$name-logcat.txt pid)
  COPY_OK=0
  if [ -n "$pid" ] && [ -n "$host_user" ] \
     && awk -v u="$host_user" -v id="$pid" '$1==u && $2==id {f=1} END {exit !f}' $OUT/$name-ps.txt; then
    COPY_OK=1
  else
    echo "no launched copy process (probe pid=${pid:-none}, host user=${host_user:-none})"
  fi
}

# gms_line <phase> : what the copy saw
gms_line() {
  local f=$OUT/$1-logcat.txt
  echo "gms=$(field $f gms) gmsAvail=$(field $f gmsAvail) gmsSig=$(field $f gmsSig) vendingSig=$(field $f vendingSig) vending=$(field $f vending) $(grep -oE 'GMSAFTER.*' $f | tail -1)"
}

# check_gms <phase> : gate, the copy sees Google Play services like a normal app on this phone
check_gms() {
  local name=$1 f=$OUT/$1-logcat.txt ok=$COPY_OK
  [ $COPY_OK = 1 ] || echo "$name: the copy did not start"
  local a; a=$(field $f gmsAvail)
  [ "$a" = 0 ] || { echo "$name: GoogleApiAvailability in the copy = ${a:-none} (want 0 SUCCESS)"; ok=0; }
  [ "$(field $f gmsSig)" = "$N_GSIG" ] || { echo "$name: copy's GMS signature $(field $f gmsSig) != phone's $N_GSIG"; ok=0; }
  [ "$(field $f vendingSig)" = "$N_VSIG" ] || { echo "$name: copy's Play Store signature $(field $f vendingSig) != phone's $N_VSIG"; ok=0; }
  res "$name $(gms_line $name)"
  if [ $ok = 1 ]; then res "$name PASS"; else res "$name FAIL"; RESULT=1; fi
}

# ---- v021: copy made + launched by 0.2.1 (info: shows the bug)
install_host apks/host-v0.2.1.apk 0.2.1
launch_copy v021
res "v021 (info) copy started=$COPY_OK $(gms_line v021)"
[ "$(field $OUT/v021-logcat.txt gmsAvail)" = 1 ] && res "v021 (info) reproduced: copy reports SERVICE_MISSING (1) under 0.2.1"
OLD_SLOT=$(grep -oE "GMSAFTER slot=[0-9]+" $OUT/v021-logcat.txt | grep -oE "[0-9]+$" | tail -1)

# ---- upgrade: the existing copy, after installing the current host over 0.2.1
install_host apks/host.apk "$CUR_VER"
launch_copy upgrade
grep -q "MCSMOKE.*ADD created" $OUT/upgrade-logcat.txt && { echo "upgrade had to re-add the copy"; COPY_OK=0; }
[ -n "${OLD_SLOT:-}" ] && ! grep -q "GMSAFTER slot=$OLD_SLOT " $OUT/upgrade-logcat.txt && { echo "upgrade did not launch the old copy (slot $OLD_SLOT)"; COPY_OK=0; }
check_gms upgrade

# ---- relaunch: same copy again (Google packages already in its slot)
timeout 30 adb shell am force-stop $HOST
launch_copy relaunch
check_gms relaunch

# ---- fresh copy on the upgraded host
launch_copy fresh --ez add true
grep -qE "MCSMOKE.*ADD created=\[[0-9]" $OUT/fresh-logcat.txt || { echo "no copy created"; COPY_OK=0; }
check_gms fresh

# ---- clean install of the current host
timeout 120 adb uninstall $HOST >/dev/null 2>&1 || true
install_host apks/host.apk "$CUR_VER"
launch_copy clean
grep -qE "MCSMOKE.*ADD created=\[[0-9]" $OUT/clean-logcat.txt || { echo "no copy created"; COPY_OK=0; }
check_gms clean

# ---- main screen after the copy got Google Play services: «Google Play» chip on its card (info)
timeout 30 adb shell am force-stop $HOST
timeout 60 adb shell am start -W -n $HOST/.MainActivity >/dev/null 2>&1; sleep 8
shot $OUT/screens/after-main-google-play.png
cp $OUT/v021-main.png $OUT/screens/before-main-0.2.1.png 2>/dev/null || true
timeout 40 adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; timeout 30 adb pull /sdcard/ui.xml $OUT/chip-ui.xml >/dev/null 2>&1 || true
grep -q 'text="Google Play"' $OUT/chip-ui.xml 2>/dev/null && res "chip (info) main screen shows the Google Play chip" || res "chip (info) no Google Play chip on the main screen"

echo "======== results (GMS, API $SDK)"; cat $OUT/result.txt
[ $RESULT = 0 ] && echo "GMS SMOKE PASS" || echo "GMS SMOKE FAIL"
[ $RESULT = 0 ] && echo PASS > $OUT/verdict.txt || echo FAIL > $OUT/verdict.txt
exit $RESULT
