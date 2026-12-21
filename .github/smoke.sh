#!/usr/bin/env bash
# Emulator smoke test (x86_64 debug builds, see .github/workflows/build.yml).
#   old      : install the v0.1.1 host (apks/host-v0.1.1.apk) + the probe app, clone the probe, launch the copy
#   v020     : install the v0.2.0 host over it and try once (informational: 0.2.0 is the broken release
#              users installed; its result does not count)
#   upgrade  : install the current host over that (adb install -r); the 0.1.1 copy must still be
#              listed and launch
#   fresh    : on the upgraded host, add a new copy and launch it
#   clean    : uninstall, install the current host fresh, clone + launch
# A phase passes when the probe logs TARGET_STARTED in that phase and the pid it logs is a live
# process owned by the host's Linux user (i.e. the copy runs inside MultiClone, not as the
# separately installed probe, which has its own user). The process name is only logged: the
# engine renames copies to the app's package, but Android 9's ps may still show "<host>:pN".
# Data check: the probe keeps a run counter in its own files dir (runs=N). After the upgrade the
# 0.1.1 copy must report runs>=2 (its private data survived 0.2.0 and the update); a new copy
# must report runs=1 (copies do not share data).
# Every host install must print Success and leave the expected versionName installed.
set -u
OUT=smoke-out; mkdir -p $OUT
PKG=com.velora.mcsmoke
HOST=com.velora.multiclone
RESULT=0
adb wait-for-device
adb shell getprop ro.build.version.sdk | tee $OUT/sdk.txt
# Bigger log buffer: a crash-looping copy can otherwise push the MCSMOKE lines out of a phase's log.
adb logcat -G 16M || true
adb install -r apks/probe.apk 2>&1 | tee $OUT/install.txt

host_info() { timeout 60 adb shell dumpsys package $HOST | grep -E "targetSdk|versionName|versionCode" | head -3 | tr -s ' ' | tee -a $OUT/host.txt; }
CUR_VER=$(sed -n 's/.*versionName "\(.*\)".*/\1/p' app/build.gradle | head -1)

# install_host <apk> <expected versionName> : adb install -r (over the previous host), must succeed
install_host() {
  local log; log=$(timeout 240 adb install -r -g "$1" 2>&1); echo "$log" | tee -a $OUT/install.txt
  local ver; ver=$(timeout 60 adb shell dumpsys package $HOST | grep -m1 -oE "versionName=[^ ]+" | cut -d= -f2 | tr -d '\r')
  host_info
  if echo "$log" | grep -q "^Success" && [ "$ver" = "$2" ]; then
    echo "install $1 -> $ver OK" | tee -a $OUT/result.txt
  else
    echo "install $1 FAIL (expected $2, installed ${ver:-none})" | tee -a $OUT/result.txt; RESULT=1
  fi
}

# probe_field <phase> <field> : value of field=... in the phase's (last) TARGET_STARTED line
probe_field() { grep "MCSMOKE.*TARGET_STARTED" $OUT/$1-logcat.txt | tail -1 | grep -oE " $2=[^ ]*" | cut -d= -f2; }

# run_phase <name> [extra am args...]
run_phase() {
  local name=$1; shift
  echo "======== phase $name"
  adb logcat -c
  # -W can wait forever on Android 9 once a copy's activity sits in the host's task (seen in CI):
  # bound every adb call so a hang fails the phase instead of the whole job.
  timeout 60 adb shell am start -W -n $HOST/.MainActivity > $OUT/$name-main.txt 2>&1 || echo "(am start -W timed out or failed)" >> $OUT/$name-main.txt
  sleep 12
  timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG "$@"
  for i in $(seq 1 36); do
    sleep 5
    if timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "TARGET_STARTED"; then break; fi
  done
  sleep 3
  timeout 30 adb shell screencap -p /sdcard/s.png && timeout 30 adb pull /sdcard/s.png $OUT/$name-screen.png >/dev/null
  timeout 90 adb logcat -d -v threadtime > $OUT/$name-logcat.txt
  timeout 30 adb shell ps -A -o USER,PID,NAME 2>/dev/null | grep -i velora > $OUT/$name-ps.txt || timeout 30 adb shell ps | grep -i velora > $OUT/$name-ps.txt || true
  echo "---- MCSMOKE"; grep MCSMOKE $OUT/$name-logcat.txt | sed 's/^.*MCSMOKE *: //' || true
  echo "---- FATAL / engine errors"
  grep -A25 "FATAL EXCEPTION" $OUT/$name-logcat.txt | head -80 || true
  grep -E "MultiCloneCrash|MultiCloneApp|MultiCloneEngine" $OUT/$name-logcat.txt | head -40 || true
  echo "---- processes"; cat $OUT/$name-ps.txt
  # The engine renames a copy's process to the app's own package name, so a copy shows up as a
  # process named $PKG owned by the host's Linux user (the real probe app has its own user).
  local host_user; host_user=$(awk -v h=$HOST '$3==h {print $1; exit}' $OUT/$name-ps.txt)
  local pid; pid=$(probe_field $name pid)
  PHASE_OK=0
  if [ -n "$pid" ] && [ -n "$host_user" ] \
     && awk -v u="$host_user" -v id="$pid" '$1==u && $2==id {f=1} END {exit !f}' $OUT/$name-ps.txt; then
    PHASE_OK=1
    echo "copy process: $(awk -v id="$pid" '$2==id' $OUT/$name-ps.txt) runs=$(probe_field $name runs) filesDir=$(probe_field $name filesDir)"
  else
    echo "no launched copy process (probe pid=${pid:-none}, host user=${host_user:-none})"
  fi
}

verdict() { # verdict <name> <ok>
  if [ "$2" = 1 ]; then echo "$1 PASS" | tee -a $OUT/result.txt; else echo "$1 FAIL" | tee -a $OUT/result.txt; RESULT=1; fi
}

# ---- old (0.1.1)
install_host apks/host-v0.1.1.apk 0.1.1
run_phase old
OLD_OK=$PHASE_OK
# The old release's own result is reported but does not decide this build.
echo "old (info, v0.1.1) $([ $OLD_OK = 1 ] && echo PASS || echo FAIL)" | tee -a $OUT/result.txt
OLD_SLOT=$(grep -oE "MCSMOKE.*SLOT [0-9]+" $OUT/old-logcat.txt | grep -oE "[0-9]+$" | head -1)
OLD_RUNS=$(probe_field old runs)
echo "old copy slot: ${OLD_SLOT:-none} runs=${OLD_RUNS:-none}"

# ---- v0.2.0 over it (what users did); informational only
install_host apks/host-v0.2.0.apk 0.2.0
run_phase v020
echo "v020 (info) $([ $PHASE_OK = 1 ] && echo PASS || echo FAIL)" | tee -a $OUT/result.txt
grep -q "Unsafe uninstall journal directory" $OUT/v020-logcat.txt \
  && echo "v020 (info) reproduced the 0.2.0 engine start failure (Unsafe uninstall journal directory)" | tee -a $OUT/result.txt

# ---- upgrade (current over 0.1.1 -> 0.2.0)
install_host apks/host.apk "$CUR_VER"
run_phase upgrade
OK=$PHASE_OK
SDK=$(tr -d '\r' < $OUT/sdk.txt)
if [ "$OLD_OK" != 1 ] && [ "$SDK" -lt 29 ] 2>/dev/null; then
  # 0.1.1 itself cannot clone on Android 9 (same data-dir alias bug), so there is no old copy to keep.
  echo "upgrade SKIP (0.1.1 could not make a copy on API $SDK)" | tee -a $OUT/result.txt
elif [ "$OLD_OK" != 1 ]; then
  # On API 29+ 0.1.1 has always made a copy; without one the upgrade path is not tested at all.
  echo "0.1.1 made no copy on API $SDK, upgrade path untested"; verdict upgrade 0
else
  if [ -n "${OLD_SLOT:-}" ] && grep -qE "MCSMOKE.*LIST n=[0-9]+ .*$PKG@$OLD_SLOT" $OUT/upgrade-logcat.txt; then
    echo "old copy $PKG@$OLD_SLOT still listed after upgrade"
  else
    echo "old copy NOT listed after upgrade"; OK=0
  fi
  grep -q "MCSMOKE.*ADD created" $OUT/upgrade-logcat.txt && { echo "upgrade phase had to re-add the copy"; OK=0; }
  grep -q "MCSMOKE.*SLOT $OLD_SLOT " $OUT/upgrade-logcat.txt || { echo "upgrade did not launch the old copy (slot $OLD_SLOT)"; OK=0; }
  RUNS=$(probe_field upgrade runs)
  if [ -n "$RUNS" ] && [ "${OLD_RUNS:-0}" -ge 1 ] 2>/dev/null && [ "$RUNS" -gt "$OLD_RUNS" ] 2>/dev/null; then
    echo "old copy's private data survived the upgrade (runs $OLD_RUNS under 0.1.1 -> $RUNS now)"
  else
    echo "old copy's private data NOT kept (runs=${RUNS:-none}, under 0.1.1 it was ${OLD_RUNS:-none})"; OK=0
  fi
  verdict upgrade $OK
fi

# ---- fresh copy on the upgraded host
run_phase fresh --ez add true
OK=$PHASE_OK
grep -qE "MCSMOKE.*ADD created=\[[0-9]" $OUT/fresh-logcat.txt || { echo "no copy created"; OK=0; }
[ "$(probe_field fresh runs)" = 1 ] || { echo "new copy does not have its own data (runs=$(probe_field fresh runs), expected 1)"; OK=0; }
verdict fresh $OK

# ---- clean install of the current host
timeout 120 adb uninstall $HOST >/dev/null 2>&1 || true
install_host apks/host.apk "$CUR_VER"
run_phase clean
OK=$PHASE_OK
grep -qE "MCSMOKE.*ADD created=\[[0-9]" $OUT/clean-logcat.txt || { echo "no copy created"; OK=0; }
[ "$(probe_field clean runs)" = 1 ] || { echo "clean install copy has stale data (runs=$(probe_field clean runs), expected 1)"; OK=0; }
verdict clean $OK

echo "======== results (API $(cat $OUT/sdk.txt | tr -d '\r'))"; cat $OUT/result.txt
[ $RESULT = 0 ] && echo "SMOKE PASS" || echo "SMOKE FAIL"
exit $RESULT
