#!/usr/bin/env bash
# Google Play services smoke (x86_64 Google Play emulator image, see .github/workflows/build.yml).
# Proves a copy sees Google Play services the way an app such as Hark checks it:
# GoogleApiAvailability.isGooglePlayServicesAvailable() == 0 (SUCCESS) inside the copy, and the
# copy's com.google.android.gms / com.android.vending carry the same signing certificate as the
# phone's real ones; and (0.2.4) that Google Play services / Play Store then RUN inside the copy.
#   native  : the probe app itself (not a copy) on this image: must be SUCCESS, gives the real
#             GMS / Play Store signatures                                               (gate)
#   v022    : a copy made and launched by 0.2.2 (no Google Play services in any slot)   (info)
#   v023    : 0.2.3 installed over it (the build on the owner's phone): is the copy still
#             listed, launch (puts GMS into its slot), GMS processes                   (info)
#   upgrade : current host over 0.2.3: the 0.2.2 copy is listed (engine list, no re-add),
#             launches, GMS available, and for 30 s: GMS runs in the copy, no copy-process
#             crash, no "does not belong to <uid>"                                      (gate)
#   relaunch: launch the same copy again                                                 (gate)
#   fresh   : add a new copy on the upgraded host and launch it                          (gate)
#   clean   : uninstall, fresh install of the current host, clone + launch + 30 s GMS    (gate)
# The probe binds GMS (measurement) and Play Store (licensing) and reads the Gservices
# provider at every start (ProbeActivity.wakeGoogle), so GMS processes start in the copy.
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

# list_check <phase> : the engine lists copies (SmokeActivity --ez listonly true) -> LIST line
list_check() {
  local name=$1
  adb logcat -c
  timeout 30 adb shell am start -n $HOST/.SmokeActivity --ez listonly true >/dev/null 2>&1
  for i in $(seq 1 24); do
    sleep 5
    timeout 30 adb logcat -d -s MCSMOKE:I | grep -qE "LIST n=|LIST_ERROR" && break
  done
  timeout 90 adb logcat -d -v threadtime > $OUT/$name-logcat.txt
  LIST_LINE=$(grep -oE "MCSMOKE.*(LIST n=|LIST_ERROR).*" $OUT/$name-logcat.txt | tail -1 | sed 's/^.*MCSMOKE *: //')
  echo "$name: ${LIST_LINE:-no LIST line}"
}

# gms_procs <phase> <gate|info> : 30 s after the copy started, GMS must run inside the copy and
# nothing may crash: no FATAL EXCEPTION in any process of the host (main, :black, :pN copies),
# no "does not belong to" (0.2.3: AttributionSource / callingPackage of the copy sent to the
# real system), no "Google Play services is missing/out of date" from the copy.
gms_procs() {
  local name=$1 mode=$2 f=$OUT/$1-gms-logcat.txt ok=1
  sleep 30
  timeout 90 adb logcat -d -v threadtime > $f
  timeout 30 adb shell ps -A -o USER,PID,NAME 2>/dev/null > $OUT/$name-gms-ps.txt || true
  local dnb fatal gpids alive=0 p
  dnb=$(grep -c "does not belong to" $f)
  fatal=$(grep -A3 "FATAL EXCEPTION" $f | grep -c "Process: $HOST")
  gpids=$(grep -oE "MultiCloneProc.*BIND pkg=com.google.android.gms .* pid=[0-9]+" $f | grep -oE "pid=[0-9]+" | cut -d= -f2 | sort -u | tr '\n' ' ')
  for p in $gpids; do awk -v id="$p" '$2==id {f=1} END {exit !f}' $OUT/$name-gms-ps.txt && alive=$((alive+1)); done
  local missing; missing=$(grep -cE "GooglePlayServicesUtil.*(missing|out of date|is invalid|disabled)" $f)
  local wake; wake=$(grep -oE "MCSMOKE.*WAKE .*" $f | tail -1 | sed 's/^.*MCSMOKE *: //')
  echo "---- $name: does-not-belong / FATAL lines"
  grep -B2 -A12 -E "does not belong to|FATAL EXCEPTION" $f | head -80 || true
  echo "---- $name: copy processes started"; grep -oE "MultiCloneProc.*BIND .*" $f | sed 's/^.*BIND/BIND/' | head -20 || true
  [ "$dnb" = 0 ] || { echo "$name: $dnb x 'does not belong to'"; ok=0; }
  [ "$fatal" = 0 ] || { echo "$name: $fatal crash(es) of host processes"; ok=0; }
  [ -n "$gpids" ] || { echo "$name: no Google Play services process started in the copy"; ok=0; }
  [ "$alive" -gt 0 ] || { echo "$name: no GMS process of the copy alive after 30 s (pids: ${gpids:-none})"; ok=0; }
  [ "$missing" = 0 ] || { echo "$name: copy logged Google Play services missing/out of date"; ok=0; }
  echo "$wake" | grep -q "gservices=ERR:SecurityException" && { echo "$name: Gservices read refused (SecurityException)"; ok=0; }
  res "$name gms30s doesNotBelong=$dnb hostCrashes=$fatal gmsPids=[${gpids% }] gmsAlive=$alive gmsMissingLog=$missing ${wake:-WAKE?}"
  if [ "$mode" = gate ]; then
    if [ $ok = 1 ]; then res "$name gms30s PASS"; else res "$name gms30s FAIL"; RESULT=1; fi
  else
    res "$name gms30s (info) $([ $ok = 1 ] && echo clean || echo problems)"
  fi
}

# ---- v022: copy made + launched by 0.2.2 (no Google Play services in a slot yet)
install_host apks/host-v0.2.2.apk 0.2.2
launch_copy v022
res "v022 (info) copy started=$COPY_OK $(gms_line v022)"
OLD_SLOT=$(grep -oE "GMSAFTER slot=[0-9]+" $OUT/v022-logcat.txt | grep -oE "[0-9]+$" | tail -1)
[ -n "${OLD_SLOT:-}" ] || OLD_SLOT=$(grep -oE "MCSMOKE.*SLOT [0-9]+" $OUT/v022-logcat.txt | grep -oE "[0-9]+$" | tail -1)
res "v022 (info) copy slot=${OLD_SLOT:-?}"

# ---- v023: 0.2.3 over it (the owner's phone): still listed? launch puts GMS into the slot
install_host apks/host-v0.2.3.apk 0.2.3
list_check v023-list
res "v023 (info) list after upgrade 0.2.2->0.2.3: ${LIST_LINE:-none}"
launch_copy v023
grep -q "MCSMOKE.*ADD created" $OUT/v023-logcat.txt && res "v023 (info) 0.2.3 had to re-add the copy"
res "v023 (info) copy started=$COPY_OK $(gms_line v023)"
gms_procs v023 info
list_check v023-list2
res "v023 (info) list after GMS ran under 0.2.3: ${LIST_LINE:-none}"

# ---- upgrade: current host over 0.2.3; the 0.2.2 copy must be listed and launch
install_host apks/host.apk "$CUR_VER"
list_check upgrade-list
if echo "$LIST_LINE" | grep -q "^LIST n=" && echo "$LIST_LINE" | grep -qE "$PKG@${OLD_SLOT:-x}([, ]|$)"; then
  res "upgrade-list PASS (old copy $PKG@$OLD_SLOT listed: $LIST_LINE)"
else
  res "upgrade-list FAIL (old copy $PKG@${OLD_SLOT:-?} not listed: ${LIST_LINE:-none})"; RESULT=1
fi
launch_copy upgrade
grep -q "MCSMOKE.*ADD created" $OUT/upgrade-logcat.txt && { echo "upgrade had to re-add the copy"; COPY_OK=0; }
[ -n "${OLD_SLOT:-}" ] && ! grep -q "GMSAFTER slot=$OLD_SLOT " $OUT/upgrade-logcat.txt && { echo "upgrade did not launch the old copy (slot $OLD_SLOT)"; COPY_OK=0; }
check_gms upgrade
gms_procs upgrade gate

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
gms_procs clean gate

echo "======== results (GMS, API $SDK)"; cat $OUT/result.txt
[ $RESULT = 0 ] && echo "GMS SMOKE PASS" || echo "GMS SMOKE FAIL"
[ $RESULT = 0 ] && echo PASS > $OUT/verdict.txt || echo FAIL > $OUT/verdict.txt
exit $RESULT
