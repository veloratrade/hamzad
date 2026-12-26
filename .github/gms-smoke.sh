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
#   upgrade : current host over 0.2.5i: the 0.2.2 copy is listed (engine list, no re-add),
#             launches, GMS available, and for 30 s: GMS runs in the copy, no copy-process
#             crash, no "does not belong to <uid>"                                      (gate)
#   v024i   : the interim 0.2.4 (3f36732) over 0.2.3                                     (info)
#   v025i   : the interim 0.2.5 (0b35649, vc8, now on the owner's phone) over 0.2.4i     (info)
#   io      : inside the upgraded copy: DownloadManager + HttpURLConnection download to the
#             public Download folder, MediaStore insert, ACTION_SEND of a FileProvider file to
#             a real (host-side) activity that reads it                                 (gate)
#   soak    : GMS + Play Store run in the copy for SOAK_SECS (default 360 s); every 60 s the
#             copies list must still be read and the host + engine processes alive; then the
#             copy launches again. Fails on any FATAL / ANR / "does not belong" /
#             DeadObjectException / engine timeout / host or engine process death      (gate)
#             0.2.6 round 2: the copy also CALLS GMS APIs every 30 s (GmsApiProbe: AppSet,
#             fused location, checkApiAvailability through GoogleApiManager): >= 3 rounds,
#             each API that succeeds natively must succeed in the copy, none may time out;
#             and zero "Unknown calling package", "doesn't match source uid", "Unable to
#             create service", getUidProcessState/getCurrentUserId SecurityException   (gate)
#   relaunch: launch the same copy again                                                 (gate)
#   fresh   : add a new copy on the upgraded host and launch it                          (gate)
#   clean   : uninstall, fresh install of the current host, clone + launch + 30 s GMS    (gate)
# The probe binds GMS (measurement) and Play Store (licensing) and reads the Gservices
# provider at every start (ProbeActivity.wakeGoogle), so GMS processes start in the copy.
set -u
OUT=smoke-out; mkdir -p $OUT
# adb-offline retry, same rule as smoke.sh (PR #21): a command that never reached the
# emulator is run again after reconnect; every real failure is unchanged.
. "$(dirname "$0")/adb-retry.sh"
export ADB_RETRY_LOG=$OUT/adb-retries.txt; : > $ADB_RETRY_LOG
adb_retry_install "${RUNNER_TEMP:-/tmp}/adb-retry-bin"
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

# 0.2.13: Play Store updates itself and Google Play services in the middle of the smoke (run
# 51142601359: API 34/36 GMS 25.08 -> 26.49 and Play Store 45.3 -> 55.1 mid-run; the package being
# replaced kills and freezes GMS, API 35 then lost adb and every later phase). Switching Wi-Fi off
# was not enough (Play Store still updated over mobile data, PR #16 first run). So the real Play
# Store app gets no network for the run: Android 13+ firewall chain 3 (`cmd connectivity
# set-package-networking-enabled false com.android.vending`, per-uid, no root). Copies are not
# affected (a copy's Play Store runs in the host app's process and uid), Google Play services keep
# their network. Never a gate; the release job does not depend on this job. The versions before
# and after the run are reported so an update that still happens is visible.
gver() { timeout 60 adb shell dumpsys package "$1" 2>/dev/null | grep -m1 -oE "versionName=[^ ]+" | cut -d= -f2 | tr -d '\r'; }
G0=$(gver com.google.android.gms); V0=$(gver com.android.vending)
timeout 30 adb shell cmd connectivity set-chain3-enabled true > $OUT/playstore-netblock.txt 2>&1
timeout 30 adb shell cmd connectivity set-package-networking-enabled false com.android.vending >> $OUT/playstore-netblock.txt 2>&1
PS_NET=$(timeout 30 adb shell cmd connectivity get-package-networking-enabled com.android.vending 2>&1 | tr -d '\r' | tail -1)
echo "get-package-networking-enabled: $PS_NET" >> $OUT/playstore-netblock.txt
# a download that was already running stops with the process
timeout 30 adb shell am force-stop com.android.vending >/dev/null 2>&1 || true
case "$PS_NET" in *deny*|*false*) PS_BLOCK=on ;; *) PS_BLOCK="off ($PS_NET)" ;; esac
res "(info) Play Store network blocked for the run: $PS_BLOCK; gms=$G0 vending=$V0"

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
adb install -r -g apks/probe.apk 2>&1 | tee $OUT/install.txt
adb logcat -c
timeout 30 adb shell am start -n $PKG/.ProbeActivity
wait_started 60
# 0.2.6 round 2: the first round of GMS API calls (GmsApiProbe), as a normal app gets it
for i in $(seq 1 12); do timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "GMSAPI round=" && break; sleep 5; done
sleep 2
timeout 90 adb logcat -d -v threadtime > $OUT/native-logcat.txt
grep "MCSMOKE" $OUT/native-logcat.txt | sed 's/^.*MCSMOKE *: //'
N_AVAIL=$(field $OUT/native-logcat.txt gmsAvail)
N_GMS=$(field $OUT/native-logcat.txt gms)
N_GSIG=$(field $OUT/native-logcat.txt gmsSig)
N_VSIG=$(field $OUT/native-logcat.txt vendingSig)
res "native gms=${N_GMS:-?} gmsAvail=${N_AVAIL:-?} gmsSig=${N_GSIG:-?} vendingSig=${N_VSIG:-?}"
N_GMSAPI=$(grep -oE "MCSMOKE.*GMSAPI round=.*" $OUT/native-logcat.txt | head -1 | sed 's/^.*GMSAPI //')
res "native (info) GMS API calls: ${N_GMSAPI:-none}"
napi() { echo "$N_GMSAPI" | grep -oE " $1=[^ ]*" | cut -d= -f2; }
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
  # Google Play images sometimes drop adb for a moment while Play Store updates Google Play
  # services in the background (run 50906854321, API 35: "adb: device offline", the launch
  # command never reached the device). Only an am start that did not reach the device is sent
  # again; a launch that ran is never retried.
  local st
  adb wait-for-device
  if ! st=$(timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG "$@" 2>&1) || echo "$st" | grep -qiE "device offline|no devices|error: closed"; then
    echo "$name: am start did not reach the device ($st), once more"
    sleep 10; adb wait-for-device
    timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG "$@"
  else
    echo "$st"
  fi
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

# host_uid : the host's Linux uid (dumpsys says userId= up to API 33, appId= from API 34)
host_uid() { timeout 30 adb shell dumpsys package $HOST | grep -m1 -oE "(userId|appId)=[0-9]+" | cut -d= -f2 | tr -d '\r'; }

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
  # only refusals about the host uid (the copies); other apps' system noise is not ours
  local huid; huid=$(host_uid)
  if [ -n "$huid" ]; then dnb=$(grep "does not belong to" $f | grep -c "$huid"); else dnb=$(grep -c "does not belong to" $f); fi
  fatal=$(grep -A3 "FATAL EXCEPTION" $f | grep -c "Process: $HOST")
  gpids=$(grep -oE "MultiCloneProc.*BIND pkg=com.google.android.gms .* pid=[0-9]+" $f | grep -oE "pid=[0-9]+" | cut -d= -f2 | sort -u | tr '\n' ' ')
  for p in $gpids; do awk -v id="$p" '$2==id {f=1} END {exit !f}' $OUT/$name-gms-ps.txt && alive=$((alive+1)); done
  # "missing/out of date" counts only from the host's processes (the copies). The phone's own
  # Play Store logs the same line when it self-updated past the image's Play services (run
  # 50921586829: API 33/35/36 pids of com.android.vending/u0a1xx, not the host). A copy line
  # "out of date ... found N" where N is a versionCode of the Play services installed on the
  # device means the copy saw the real installed Play services and only the (self-updated)
  # Play Store wants a newer one: environment, reported as info. Anything else fails.
  local huser hpids gvers missing envOld=0 nativeOld
  huser=$(awk -v h="$HOST" '$3==h {print $1; exit}' $OUT/$name-gms-ps.txt)
  hpids=$( { grep -oE "Start proc [0-9]+:$HOST[:/]" $f | grep -oE "[0-9]+"; [ -n "$huser" ] && awk -v u="$huser" '$1==u {print $2}' $OUT/$name-gms-ps.txt; } | sort -u | tr '\n' ' ')
  gvers=$(timeout 30 adb shell dumpsys package com.google.android.gms | grep -oE "versionCode=[0-9]+" | cut -d= -f2 | sort -u | tr -d '\r' | tr '\n' ' ')
  grep -E "GooglePlayServicesUtil.*(missing|out of date|is invalid|disabled)" $f > $OUT/$name-gms-missing.txt || true
  awk -v P=" $hpids" '{ if (index(P, " " $3 " ") || index(P, " " $4 " ")) print }' $OUT/$name-gms-missing.txt > $OUT/$name-gms-missing-copy.txt
  nativeOld=$(( $(wc -l < $OUT/$name-gms-missing.txt) - $(wc -l < $OUT/$name-gms-missing-copy.txt) ))
  missing=0
  while IFS= read -r l; do
    local found; found=$(echo "$l" | grep -oE "out of date .* found [0-9]+" | grep -oE "[0-9]+$")
    if [ -n "$found" ] && echo " $gvers " | grep -q " $found "; then envOld=$((envOld+1)); else missing=$((missing+1)); fi
  done < $OUT/$name-gms-missing-copy.txt
  echo "---- $name: Play services missing/out-of-date lines: copy=$missing copy-env(found=installed ${gvers% })=$envOld phone's own apps=$nativeOld"
  head -5 $OUT/$name-gms-missing.txt || true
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
  res "$name gms30s doesNotBelong=$dnb hostCrashes=$fatal gmsPids=[${gpids% }] gmsAlive=$alive gmsMissingLog=$missing gmsOutdatedEnv=$envOld nativeOutdated=$nativeOld ${wake:-WAKE?}"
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

# ---- v024i: the interim 0.2.4 the owner installed (3f36732) over 0.2.3
install_host apks/host-v0.2.4i.apk 0.2.4
list_check v024i-list
res "v024i (info) list after upgrade 0.2.3->0.2.4i: ${LIST_LINE:-none}"

# ---- io: downloads, MediaStore and share inside the upgraded copy
io_check() {
  local name=$1 mode=${2:-gate} f=$OUT/$1-logcat.txt ok=1
  # a fresh copy process: the probe starts IoProbe from onCreate (with the copy's activity
  # still on top from the previous phase, the launch only brought it to front, run 50904969398)
  timeout 30 adb shell am force-stop $HOST
  launch_copy $name --ez io true
  for i in $(seq 1 30); do
    sleep 5
    timeout 30 adb logcat -d -s MCSMOKE:I > $OUT/$name-io.txt
    grep -q "MCSMOKE.*IO dm=" $OUT/$name-io.txt && grep -q "SHARE_READ" $OUT/$name-io.txt && break
  done
  sleep 3
  timeout 90 adb logcat -d -v threadtime > $f
  local io; io=$(grep -oE "MCSMOKE.*IO dm=.*" $f | tail -1 | sed 's/^.*MCSMOKE *: //')
  local sr; sr=$(grep -oE "MCSMOKE.*SHARE_READ.*" $f | tail -1 | sed 's/^.*MCSMOKE *: //')
  echo "---- $name: $io / $sr"; grep -E "MultiCloneShare|DownloadManager|DownloadProvider|FileProvider|SecurityException" $f | head -20 || true
  echo "$io" | grep -q "dm=OK:" || { echo "$name: DownloadManager download failed"; ok=0; }
  echo "$io" | grep -q "http=OK:" || { echo "$name: HttpURLConnection download to Download failed"; ok=0; }
  echo "$io" | grep -q "media=OK:" || { echo "$name: MediaStore insert/read failed"; ok=0; }
  echo "$io" | grep -q "pdf=OK:" || { echo "$name: MediaStore.Downloads insert of a .pdf (IS_PENDING) failed"; ok=0; }
  echo "$io" | grep -q "apk=OK:" || { echo "$name: MediaStore.Downloads insert of an .apk failed"; ok=0; }
  # every file must be in the phone's real public Download folder (what the user's Files app shows)
  timeout 30 adb shell ls -l /sdcard/Download/ 2>/dev/null | tr -d '\r' > $OUT/$name-download-dir.txt || true
  local files fn vis=0 nf=0; files=$(echo "$io" | grep -oE "files=[^ ]+" | cut -d= -f2 | tr ',' ' ')
  for fn in $files; do
    nf=$((nf+1))
    if awk -v n="$fn" '$NF==n && $5>0 {f=1} END {exit !f}' $OUT/$name-download-dir.txt; then vis=$((vis+1)); else echo "$name: $fn not in the phone's /sdcard/Download (or empty)"; ok=0; fi
  done
  [ $nf -gt 0 ] || { echo "$name: no file list from the probe"; ok=0; }
  res "$name phone /sdcard/Download has $vis/$nf of the copy's files"
  echo "$io" | grep -q "share=SENT" && echo "$sr" | grep -q "SHARE_READ ok" || { echo "$name: shared file not readable by the real app"; ok=0; }
  [ $COPY_OK = 1 ] || { echo "$name: the copy did not start"; ok=0; }
  res "$name ${io:-IO?} | ${sr:-SHARE_READ?}"
  if [ "$mode" = info ]; then res "$name (info) $([ $ok = 1 ] && echo clean || echo problems)"; return 0; fi
  if [ $ok = 1 ]; then res "$name PASS"; else res "$name FAIL"; RESULT=1; fi
}

# ---- v025i: the interim 0.2.5 now on the owner's phone (0b35649, vc8) over 0.2.4i
install_host apks/host-v0.2.5i.apk 0.2.5
list_check v025i-list
res "v025i (info) list after upgrade 0.2.4i->0.2.5i: ${LIST_LINE:-none}"
# the downloads of the 0.2.5 the owner runs (phone report: downloads do not work in a copy)
io_check v025io info

# ---- upgrade: current host over 0.2.5i (0.2.2 -> 0.2.3 -> 0.2.4i -> 0.2.5i -> current); the 0.2.2 copy must be listed and launch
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

# ---- io: downloads, MediaStore and share inside the upgraded copy
io_check io


# ---- soak: GMS keeps running in the copy for SOAK_SECS; list + launch keep working
soak() {
  local name=$1 secs=${SOAK_SECS:-360} ok=1 f=$OUT/$1-logcat.txt
  local huid; huid=$(host_uid)
  adb logcat -c
  timeout $((secs + 400)) adb logcat -v threadtime,uid > $f 2>/dev/null &
  local LC=$!
  local lists=0 listok=0 deaths=0 t=0 mainpid blackpid
  pidof_() { timeout 20 adb shell pidof "$1" 2>/dev/null | tr -d '\r' | awk '{print $1}'; }
  mainpid=$(pidof_ $HOST); blackpid=$(pidof_ $HOST:black)
  echo "$name: host uid=$huid main=$mainpid black=$blackpid for ${secs}s"
  while [ $t -lt $secs ]; do
    sleep 60; t=$((t + 60))
    local m b; m=$(pidof_ $HOST); b=$(pidof_ $HOST:black)
    [ -n "$b" ] && [ "$b" = "$blackpid" ] || { [ -n "$blackpid" ] && { echo "$name t=${t}s: engine :black pid $blackpid -> ${b:-none}"; deaths=$((deaths+1)); }; blackpid=$b; }
    [ -n "$m" ] && [ "$m" = "$mainpid" ] || { [ -n "$mainpid" ] && { echo "$name t=${t}s: host main pid $mainpid -> ${m:-none}"; deaths=$((deaths+1)); }; mainpid=$m; }
    local before; before=$(grep -c "MCSMOKE.*LIST n=" $f)
    timeout 30 adb shell am start -n $HOST/.SmokeActivity --ez listonly true >/dev/null 2>&1
    lists=$((lists+1))
    for i in $(seq 1 12); do sleep 5; [ "$(grep -c 'MCSMOKE.*LIST n=' $f)" -gt "$before" ] && break; done
    local line; line=$(grep -oE "MCSMOKE.*(LIST n=|LIST_ERROR).*" $f | tail -1 | sed 's/^.*MCSMOKE *: //')
    if [ "$(grep -c 'MCSMOKE.*LIST n=' $f)" -gt "$before" ] && echo "$line" | grep -q "$PKG@"; then listok=$((listok+1)); else echo "$name t=${t}s: list not read / copy missing: ${line:-none}"; fi
    timeout 30 adb shell ps -A -o USER,PID,NAME 2>/dev/null | grep -ciE "gms|vending" | sed "s/^/$name t=${t}s google procs: /"
  done
  # the copy still launches after the soak
  # (the probe activity may still be on top, then it gets no new onCreate: the engine's
  # LAUNCH result=true counts as well as a new TARGET_STARTED)
  local before; before=$(grep -cE "TARGET_STARTED|LAUNCH result=true" $f)
  timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG >/dev/null 2>&1
  local relaunched=0
  for i in $(seq 1 36); do sleep 5; [ "$(grep -cE 'TARGET_STARTED|LAUNCH result=true' $f)" -gt "$before" ] && { relaunched=1; break; }; done
  sleep 5
  kill $LC 2>/dev/null; wait $LC 2>/dev/null
  # counts over the whole soak (lines of the host's Linux uid, i.e. main, :black and every copy process)
  local own=$OUT/$name-own.txt
  if [ -n "$huid" ]; then awk -v u="$huid" '$3==u || $3=="u0_a"(u-10000) {print}' $f > $own; else cp $f $own; fi
  [ -s $own ] || cp $f $own
  local fatal anr dnb dead eng crashloop backoff uidmm
  fatal=$(grep -c "FATAL EXCEPTION" $own)
  anr=$(grep -cE "ANR in $HOST|Input dispatching timed out.*$HOST|ANR in com\.google|Application Not Responding: $HOST" $f)
  dnb=$(grep -c "does not belong to" $own)
  dead=$(grep -c "DeadObjectException" $own)
  eng=$(grep -cE "engine server not answering|EngineUnreachable|server check failed" $own)
  crashloop=$(grep -c "MultiCloneProc CRASHLOOP" $f)
  backoff=$(grep -c "MultiCloneProc BACKOFF" $f)
  uidmm=$(grep -c "doesn't match source uid" $own)
  local died; died=$(grep -cE "Process $HOST(:black)? \(pid [0-9]+\) has died|Killing [0-9]+:$HOST(:black)?/" $f)
  # 0.2.6 round 2 (phone log 0.2.5 items 1-5)
  local unk svcfail amsec rounds badr=0 l k cv nv
  unk=$(grep -c "Unknown calling package" $own)
  svcfail=$(grep -cE "Unable to (create|instantiate) service" $own)
  amsec=$(grep -E "SecurityException" $own | grep -cE "getUidProcessState|getCurrentUserId")
  rounds=$(grep -cE "MCSMOKE.*GMSAPI round=" $f)
  while read -r l; do
    for k in appset loc last modules; do
      cv=$(echo "$l" | grep -oE " $k=[^ ]*" | cut -d= -f2); nv=$(napi $k)
      if [ -z "$cv" ] || [ "$cv" = TIMEOUT ] || { [ "${nv#OK}" != "$nv" ] && [ "${cv#OK}" = "$cv" ]; }; then
        badr=$((badr+1)); echo "$name: GMS API $k in the copy: ${cv:-missing} (native: ${nv:-none}) in: $l"
        [ "$badr" = 1 ] && res "soak-detail first bad GMS API $k copy=${cv:-missing} native=${nv:-none} round: $l"
        break
      fi
    done
  done < <(grep -oE "MCSMOKE.*GMSAPI round=.*" $f | sed 's/^.*GMSAPI /GMSAPI /')
  echo "---- $name: GMS API rounds of the copy"; grep -oE "MCSMOKE.*GMSAPI round=.*" $f | sed 's/^.*MCSMOKE *: //' | head -20
  echo "---- $name: Unknown calling package / uid mismatch / service creation / AM SecurityException"
  grep -B2 -A10 -E "Unknown calling package|doesn't match source uid|Unable to (create|instantiate) service" $own | head -80 || true
  grep -E "SecurityException" $own | grep -E "getUidProcessState|getCurrentUserId" | head -5 || true
  echo "---- $name: FATAL / ANR / does-not-belong / DeadObject (first 120 lines)"
  grep -B2 -A14 -E "FATAL EXCEPTION|ANR in|does not belong to|DeadObjectException" $own | head -120 || true
  [ "$fatal" = 0 ] || { echo "$name: $fatal FATAL EXCEPTION"; ok=0; }
  [ "$anr" = 0 ] || { echo "$name: $anr ANR"; ok=0; }
  [ "$dnb" = 0 ] || { echo "$name: $dnb does-not-belong"; ok=0; }
  [ "$dead" = 0 ] || { echo "$name: $dead DeadObjectException"; ok=0; }
  [ "$eng" = 0 ] || { echo "$name: $eng engine timeouts"; ok=0; }
  [ "$deaths" = 0 ] && [ "$died" = 0 ] || { echo "$name: host/engine process died (pid changes=$deaths, logged=$died)"; ok=0; }
  [ "$listok" = "$lists" ] || { echo "$name: list read $listok/$lists"; ok=0; }
  [ "$relaunched" = 1 ] || { echo "$name: copy did not launch after the soak"; ok=0; }
  [ "$unk" = 0 ] || { echo "$name: $unk x Unknown calling package"; ok=0; }
  [ "$uidmm" = 0 ] || { echo "$name: $uidmm x calling uid does not match source uid"; ok=0; }
  [ "$svcfail" = 0 ] || { echo "$name: $svcfail x service creation failed"; ok=0; }
  [ "$amsec" = 0 ] || { echo "$name: $amsec x getUidProcessState/getCurrentUserId SecurityException"; ok=0; }
  [ "$rounds" -ge 3 ] || { echo "$name: only $rounds rounds of GMS API calls in the copy (want >= 3)"; ok=0; }
  [ "$badr" = 0 ] || { echo "$name: $badr bad GMS API rounds"; ok=0; }
  # Surface the first crash/dead-object context in result.txt so annotations show WHY
  # GMS died in the copy, not only counters (API 36: fatal=20 crashloop; API 37:
  # deadObject=378, location APIs TIMEOUT from round 1).
  if [ "$fatal" != 0 ] || [ "$dead" != 0 ]; then
    # Strip the threadtime prefix so the annotation budget carries stack frames, not
    # timestamps (API 36 first crash: IllegalStateException in gms.persistent highpool,
    # frames were cut off at 400 chars).
    res "soak-crash $(grep -A30 -m1 -E 'FATAL EXCEPTION' $own | sed -E 's/^[0-9-]+ [0-9:.]+ +[0-9]+ +[0-9]+ +[0-9]+ [A-Z] [^:]+: //' | tr '\n' '|' | cut -c1-1400)"
    res "soak-death $(grep -m1 -E 'Process com\.google\.android\.gms.*has died|Killing [0-9]+:com\.google\.android\.gms|lowmemorykiller.*gms|crashloop|CRASHLOOP' $f | cut -c1-300)"
  fi
  res "$name soak${secs}s fatal=$fatal anr=$anr doesNotBelong=$dnb deadObject=$dead engineTimeout=$eng hostDeaths=$((deaths+died)) list=$listok/$lists relaunch=$relaunched crashloopBackoffs=$crashloop backoffRefusals=$backoff uidMismatch=$uidmm unknownCallingPkg=$unk serviceCreateFail=$svcfail amSecurityEx=$amsec gmsApiRounds=$rounds gmsApiBad=$badr"
  if [ $ok = 1 ]; then res "$name PASS"; else res "$name FAIL"; RESULT=1; fi
}
soak soak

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

G1=$(gver com.google.android.gms); V1=$(gver com.android.vending)
if [ "$G0" = "$G1" ] && [ "$V0" = "$V1" ]; then res "(info) no Google update during the run: gms=$G1 vending=$V1 (Play Store blocked: $PS_BLOCK)"
else res "(info) Google packages UPDATED during the run: gms $G0 -> $G1, vending $V0 -> $V1 (Play Store blocked: $PS_BLOCK)"; fi
echo "======== results (GMS, API $SDK)"; cat $OUT/result.txt
# Surface failing phases as annotations so the cause is visible without log access.
# GitHub keeps at most 10 annotations per step, so emit ONLY the gate-relevant lines,
# failures first: the earlier broad grep filled the cap with native/info lines and the
# actual FAIL/soak/io lines never became visible (run 51784894592, all GMS APIs).
{ grep -E " FAIL( |$)" $OUT/result.txt || true
  grep -E "^soak soak[0-9]+s |^soak-detail |^soak-crash |^soak-death |^native gms=|^io (IO|phone) |^upgrade gms30s |^clean gms30s " $OUT/result.txt || true
} | head -9 | while IFS= read -r line; do echo "::error title=GMS smoke API $SDK::$line"; done || true
[ $RESULT = 0 ] && echo "GMS SMOKE PASS" || echo "GMS SMOKE FAIL"
[ $RESULT = 0 ] && echo PASS > $OUT/verdict.txt || echo FAIL > $OUT/verdict.txt
exit $RESULT
