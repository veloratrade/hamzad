#!/usr/bin/env bash
# Emulator smoke test (x86_64 debug builds, see .github/workflows/build.yml).
#   old      : v0.1.1 host + the probe app, clone the probe, launch the copy            (info)
#   v020     : v0.2.0 host over it, started once (the broken release)                    (info)
#   v021     : v0.2.1 host over it, launch the copy; then leave the app in the background,
#              wait, and list again: 0.2.1 lost the list on a real phone this way        (info)
#   upgrade  : current host over 0.2.1 (adb install -r); the old copy must be listed, launch,
#              and its private data must have survived                                   (gate)
#   bgwait   : app in the background long enough for Android to cache/freeze the engine
#              server, then reopen: copies listed on screen + via the engine             (gate)
#   killbg   : app in the background, the engine server process (":black") is killed, app is
#              reopened: copy listed on screen, launches, data intact                    (gate)
#   enginerestore: (0.2.15) a copy runs, ":black" is killed: the new ":black" restores the copy
#              headless, exactly one copy process, keep-alive foreground service on, report
#              names the stop                                                          (gate)
#   screentoggle: (0.2.17) a copy with a slow SCREEN_ON/OFF receiver + its Google Play services
#              in the background, screen off/on 3x: no ANR, broadcasts answered early, copy alive
#              and not ranked cached (oom_score_adj < 900)                                (gate)
#   killfg   : main screen in front, ":black" killed, list asked right away              (gate)
#   freeze   : ":black" frozen with `am freeze --sticky <pid>` (where the platform has it), list
#              asked while frozen: must still list (recovery restarts :black)          (gate*)
#              (*SKIP where am freeze is missing). Same test on 0.2.1 as v021freeze (info).
#   fresh    : on the upgraded host, add a new copy and launch it (own empty data)      (gate)
#   provider : (0.2.18) inside that fresh copy, provider lookups for authorities the copy does not
#              have answer without recursion (Xiaomi StackOverflowError); unknown -> null   (gate)
#   rename   : rename the old copy, shortcut relabelled, name kept over a host restart and
#              reinstall and shown on the main screen, empty name restores the default    (gate)
#   fullrestore: «بازگردانی کامل حساب» on a new copy, keys made in software, backup -> restore as
#              another new copy -> the value encrypted before still decrypts           (info)
#   accountrestore: in that copy the probe adds its own AccountManager account (password +
#              user data); after backup -> restore to a fresh copy the account is there   (gate)
#   undorestore: a new copy with marker data, backup, ORIGINAL written, restore REPLACE, the
#              restore-safety entry put back («برگرداندن») -> ORIGINAL in data/de/ext/keys,
#              the backup's data moved aside (not lost)                                (info)
#   io       : (0.2.10) inside the old copy, one file saved to Download by each of 5 methods:
#              DownloadManager, HttpURLConnection to the public Download folder, MediaStore.Downloads
#              insert of a .txt, a .pdf (IS_PENDING) and an .apk. The download source is a file
#              served from the CI host (python http.server) through `adb reverse` (no internet).
#              Each file must be in the phone's REAL /sdcard/Download with the expected size;
#              one line per method: "io <method> PASS|FAIL path=..."                     (gate)
#   copiesgrid: (0.2.16) 14 copies of the probe, «کلون‌های من»: every card laid out and reached by
#              swiping to the end of the screen                                         (gate)
#   organize : (0.2.23 «مدیریت کلون‌ها») on the main screen with the copies above: a finger drags
#              card 0 to card 2's place, drags card 3 onto card 5 (a folder), a copy goes into the
#              folder from its sheet («انتقال به پوشه»); the order and folder are the same after
#              `am force-stop` + relaunch; «حذف پوشه» puts its copies back and loses none.  (gate)
#   clean    : uninstall, install the current host fresh, clone + launch                (gate)
# 0.2.19 (legacy API 30-32 job only; the API 33-37 gate job sets none of these and runs as before):
#   - no baseline: when no older host (0.1.1/0.2.0/0.2.1) could create a copy on API <= 32 (they
#     crash there with the old provider StackOverflowError), upgrade and killbg have no old copy to
#     keep and are reported SKIP with a log line, not FAIL. On API 33+ this stays a FAIL.
#   - SMOKE_PHASE_TIMEOUT_S: once a phase has run this long, its remaining waits are skipped
#     (sleep returns at once) so it ends with its normal verdict; logged as "<phase> TIMEOUT".
#   - SMOKE_LOOP_GUARD=1: a launch that loops (hundreds of ProxyActivity starts, "Too many Binders
#     sent to SYSTEM") ends its wait early; when the CURRENT host loops, the remaining phases are
#     not run and the smoke ends FAIL with a per-phase summary of the loop (loop-summary.txt).
#   upgrade/fresh/clean also gate that the copy sees the image's Google Play services
#   (com.google.android.gms, same signing certificate as for the probe run as a normal app).
#   GoogleApiAvailability == SUCCESS is proven on Google Play images by .github/gms-smoke.sh.
# A launch passes when the probe logs TARGET_STARTED and the pid it logs is a live process of
# the host's Linux user (the copy runs inside MultiClone, not as the separately installed
# probe). Data check: the probe keeps a run counter in its own files dir (runs=N); every launch
# of the old copy must show a higher count than the one before (its data survived), a new copy
# must start at runs=1. Every host install must print Success and the expected versionName.
set -u
OUT=smoke-out; mkdir -p $OUT
# 0.2.13: an adb command that never reached the emulator ("device offline" and the like) is run
# again after adb reconnects (.github/adb-retry.sh); every other failure is unchanged.
. "$(dirname "$0")/adb-retry.sh"
export ADB_RETRY_LOG=$OUT/adb-retries.txt; : > $ADB_RETRY_LOG
adb_retry_install "${RUNNER_TEMP:-/tmp}/adb-retry-bin"
PKG=com.velora.mcsmoke
HOST=com.velora.multiclone
RESULT=0
adb wait-for-device
adb shell getprop ro.build.version.sdk | tee $OUT/sdk.txt
SDK=$(tr -d '\r' < $OUT/sdk.txt)
adb shell getprop ro.build.version.release | tee $OUT/release.txt
# Bigger log buffer: a crash-looping copy can otherwise push the MCSMOKE lines out of a phase's log.
adb logcat -G 16M || true
adb install -r apks/probe.apk 2>&1 | tee $OUT/install.txt
# The probe as a normal app: the phone's own Google Play services signature (gms gate below).
adb logcat -c
timeout 30 adb shell am start -n $PKG/.ProbeActivity >/dev/null 2>&1
for i in $(seq 1 12); do sleep 5; timeout 30 adb logcat -d -s MCSMOKE:I | grep -q TARGET_STARTED && break; done
timeout 90 adb logcat -d -v threadtime > $OUT/native-logcat.txt
N_GSIG=$(grep "MCSMOKE.*TARGET_STARTED" $OUT/native-logcat.txt | tail -1 | grep -oE " gmsSig=[^ ]*" | cut -d= -f2)
N_AVAIL=$(grep "MCSMOKE.*TARGET_STARTED" $OUT/native-logcat.txt | tail -1 | grep -oE " gmsAvail=[^ ]*" | cut -d= -f2)
echo "native probe: $(grep -oE 'gms=[^ ]* .*' $OUT/native-logcat.txt | grep -oE '(gms|gmsAvail|gmsSig|vendingSig)=[^ ]*' | tr '\n' ' ')" | tee -a $OUT/result.txt
timeout 30 adb shell am force-stop $PKG

host_info() { timeout 60 adb shell dumpsys package $HOST | grep -E "targetSdk|versionName|versionCode" | head -3 | tr -s ' ' | tee -a $OUT/host.txt; }
CUR_VER=$(sed -n 's/.*versionName "\(.*\)".*/\1/p' app/build.gradle | head -1)

res() { echo "$*" | tee -a $OUT/result.txt; }

# ---- 0.2.19: phase timer, per-phase timeout and launch-loop guard (see the header)
PHASE_TIMEOUT=${SMOKE_PHASE_TIMEOUT_S:-0}
LOOP_GUARD=${SMOKE_LOOP_GUARD:-0}
LOOP_STARTS=${SMOKE_LOOP_STARTS:-200}
SMOKE_T0=$(date +%s); PHASE_T0=$SMOKE_T0; PHASE_NAME=start; PHASE_TIMED_OUT=0
CUR_HOST=0; CUR_HOST_LOOP=""
phase_expired() {
  [ "$PHASE_TIMEOUT" -gt 0 ] 2>/dev/null || return 1
  [ $(( $(date +%s) - PHASE_T0 )) -ge "$PHASE_TIMEOUT" ] || return 1
  if [ $PHASE_TIMED_OUT = 0 ]; then
    PHASE_TIMED_OUT=1
    # to stderr + result.txt (a sleep inside $(...) must not add this line to what it captures)
    echo "$PHASE_NAME TIMEOUT: per-phase limit ${PHASE_TIMEOUT}s reached, its remaining waits are skipped" | tee -a $OUT/result.txt >&2
  fi
  return 0
}
if [ "$PHASE_TIMEOUT" -gt 0 ] 2>/dev/null; then
  # every wait in this script is a sleep: after the phase's limit they return at once, so the phase
  # finishes quickly with its normal checks (adb calls stay bounded by their own `timeout`)
  sleep() { phase_expired && return 0; command sleep "$@"; }
fi
# loop_summary : per phase, how often the engine's stub activity was started and how many of
# Hamzad's processes Android killed for "Too many Binders sent to SYSTEM"
loop_summary() {
  {
    echo "== launch-loop summary (API $SDK): phase, ProxyActivity starts, 'Too many Binders' kills"
    for f in $OUT/*-logcat.txt; do
      [ -f "$f" ] || continue
      local n k; n=$(grep -cE "START u0 .*ProxyActivity" "$f"); k=$(grep -c "Too many Binders sent to SYSTEM" "$f")
      [ "$n" -gt 5 ] || [ "$k" -gt 0 ] || continue
      echo "  $(basename "$f" -logcat.txt): starts=$n binder-kills=$k"
    done
  } > $OUT/loop-summary.txt
  cat $OUT/loop-summary.txt
}
# launch_loop : the copy's launch is looping right now (only with SMOKE_LOOP_GUARD=1)
launch_loop() {
  [ "$LOOP_GUARD" = 1 ] || return 1
  local n; n=$(timeout 60 adb logcat -d -s ActivityTaskManager:I ActivityManager:I 2>/dev/null | grep -cE "START u0 .*ProxyActivity|Too many Binders sent to SYSTEM")
  [ "${n:-0}" -ge "$LOOP_STARTS" ]
}
# phase <name> : starts a phase (header, timer); with the loop guard, after the current host's
# copies were seen looping, the rest of the smoke is not run
phase() {
  echo "======== phase $*"
  if [ -n "$CUR_HOST_LOOP" ]; then
    res "LOOP: the current host's copy launch loops (first in phase $CUR_HOST_LOOP); phase '$*' and the rest not run"
    loop_summary | tee -a $OUT/result.txt
    res "(info) smoke ended early after $(( ($(date +%s) - SMOKE_T0) / 60 )) min"
    echo "======== results (API $SDK)"; cat $OUT/result.txt
grep -E " FAIL( |$)" $OUT/result.txt | while IFS= read -r line; do echo "::error title=Smoke API $SDK::$line"; done || true
    echo "SMOKE FAIL"
    exit 1
  fi
  PHASE_NAME="$*"; PHASE_T0=$(date +%s); PHASE_TIMED_OUT=0
}

# install_host <apk> <expected versionName> : adb install -r (over the previous host), must succeed
install_host() {
  local log; log=$(timeout 240 adb install -r -g "$1" 2>&1); echo "$log" | tee -a $OUT/install.txt
  local ver; ver=$(timeout 60 adb shell dumpsys package $HOST | grep -m1 -oE "versionName=[^ ]+" | cut -d= -f2 | tr -d '\r')
  host_info
  if echo "$log" | grep -q "^Success" && [ "$ver" = "$2" ]; then
    res "install $1 -> $ver OK"
  else
    res "install $1 FAIL (expected $2, installed ${ver:-none})"; RESULT=1
  fi
}

# probe_field <phase> <field> : value of field=... in the phase's (last) TARGET_STARTED line
probe_field() { grep "MCSMOKE.*TARGET_STARTED" $OUT/$1-logcat.txt | tail -1 | grep -oE " $2=[^ ]*" | cut -d= -f2; }

black_pid() { timeout 20 adb shell pidof $HOST:black 2>/dev/null | tr -d '\r' | awk '{print $1}'; }
alive() { [ -n "$1" ] && [ "$(timeout 20 adb shell "[ -d /proc/$1 ] && echo y || echo n" | tr -d '\r')" = y ]; }
go_home() { timeout 20 adb shell input keyevent KEYCODE_HOME; }

# ui_dump <file> : the screen's view tree (main screen checks)
ui_dump() {
  timeout 40 adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  timeout 30 adb pull /sdcard/ui.xml "$1" >/dev/null 2>&1 || echo "" > "$1"
}

# ui_lists_copy <file> : main screen shows the probe copy and no list error. 0.2.4's card no
# longer prints the package as text; its app icon carries it as content-desc.
ui_lists_copy() { grep -qE "text=\"$PKG\"|content-desc=\"$PKG\"" "$1" && ! grep -q "id/list_error_text" "$1"; }

# shot <file> : screenshot of what is on screen now (adb exec-out screencap)
shot() { timeout 30 adb exec-out screencap -p > "$1" 2>/dev/null; [ -s "$1" ] || rm -f "$1"; }

# Screenshots for the 0.2.4 UI comparison (info only, never a gate). The emulator is 320x640 at
# 160 dpi (320 dp wide); the mockups are drawn for a ~392 dp wide phone, so the screenshots are
# taken at density 130 (≈394 dp wide) and the density is reset afterwards.
SHOTS=$OUT/screens; mkdir -p $SHOTS
density_mockup() { timeout 20 adb shell wm density 130 >/dev/null 2>&1; sleep 3; }
density_reset() { timeout 20 adb shell wm density reset >/dev/null 2>&1; sleep 3; }
# capture_main <tag> : main screen (list loaded) as <tag>-main.png + its view tree
# (from the home screen, like bgwait; if a copy's screen is still on top of the main screen in
# its task, --activity-clear-top brings the main screen back)
capture_main() {
  go_home; sleep 3
  density_mockup
  timeout 60 adb shell am start -W -n $HOST/.MainActivity >/dev/null 2>&1; sleep 10
  ui_dump $SHOTS/$1-main-ui.xml
  if ! grep -q "id/main_root\|id/list\"" $SHOTS/$1-main-ui.xml; then
    timeout 60 adb shell am start -W --activity-clear-top -n $HOST/.MainActivity >/dev/null 2>&1; sleep 10
    ui_dump $SHOTS/$1-main-ui.xml
  fi
  shot $SHOTS/$1-main.png
}

# freeze_info <tag> : how Android ranks/freezes ":black" right now (informational)
freeze_info() {
  local p; p=$(black_pid)
  {
    echo "== $1 black pid=${p:-none}"
    if [ -n "$p" ]; then
      local uid; uid=$(timeout 20 adb shell stat -c %u /proc/$p 2>/dev/null | tr -d '\r')
      echo "cgroup.freeze: $(timeout 20 adb shell su 0 cat /sys/fs/cgroup/uid_$uid/pid_$p/cgroup.freeze 2>&1 | tr -d '\r')"
      timeout 20 adb shell cat /proc/$p/status 2>/dev/null | grep -E "^State" | tr -d '\r'
      timeout 20 adb shell cat /proc/$p/oom_score_adj 2>/dev/null | sed 's/^/oom_score_adj: /' | tr -d '\r'
    fi
    timeout 60 adb shell dumpsys activity processes 2>/dev/null | tr -d '\r' > $OUT/$1-procs.txt
    grep -n -A12 "$HOST:black" $OUT/$1-procs.txt | grep -iE "black|frozen|freez|oom|adj|procState" | head -20
  } | tee -a $OUT/freeze.txt
}

# kill_black <tag> : SIGKILL the engine server process; prints how
kill_black() {
  local p; p=$(black_pid)
  if [ -z "$p" ]; then echo "$1: no :black process to kill"; return 1; fi
  timeout 20 adb shell su 0 kill -9 $p >/dev/null 2>&1
  sleep 1
  if alive $p; then timeout 20 adb shell run-as $HOST kill -9 $p >/dev/null 2>&1; sleep 1; fi
  if alive $p; then echo "$1: could not kill :black pid $p"; return 1; fi
  echo "$1: killed :black pid $p"
  return 0
}

# freeze_test <tag> : freezes ":black" (am freeze --sticky <pid>, Android's own process freezer),
# asks for the list while it is frozen, unfreezes. Sets FREEZE=done|skip. On unfreeze Android
# kills a process that got synchronous binder calls while frozen ("Sync transaction while in
# frozen state"); the log after the unfreeze is appended to $tag-logcat.txt.
freeze_test() {
  local tag=$1; FREEZE=skip
  phase $tag
  go_home; sleep 3
  adb logcat -c
  local p; p=$(black_pid)
  [ -z "$p" ] && { echo "$tag: no :black process"; return; }
  local fz; fz=$(timeout 30 adb shell am freeze --sticky $p 2>&1 | tr -d '\r')
  echo "am freeze --sticky $p: $fz"
  echo "$fz" | grep -q "^Freezing" || return
  FREEZE=done
  sleep 2
  freeze_info $tag
  list_only $tag
  timeout 30 adb shell am unfreeze --sticky $p >/dev/null 2>&1 || true
  sleep 4
  timeout 90 adb logcat -d -v threadtime > $OUT/$tag-after-logcat.txt
  echo "after unfreeze: old :black pid $p $(alive $p && echo alive || echo gone), now $(black_pid)"
  grep -hE "Sync transaction while|sync transactions while frozen|Transaction failed because process frozen|MultiCloneLink|engine server" \
    $OUT/$tag-logcat.txt $OUT/$tag-after-logcat.txt | head -20 || true
}

# list_only <name> : asks the engine for the list (SmokeActivity listonly); writes $name-logcat.txt
list_only() {
  local name=$1
  timeout 30 adb shell am start -n $HOST/.SmokeActivity --ez listonly true >/dev/null 2>&1
  for i in $(seq 1 30); do
    sleep 2
    if timeout 30 adb logcat -d -s MCSMOKE:I | grep -qE "LIST n=|LIST_ERROR"; then break; fi
  done
  timeout 90 adb logcat -d -v threadtime > $OUT/$name-logcat.txt
  echo "---- MCSMOKE ($name)"; grep MCSMOKE $OUT/$name-logcat.txt | sed 's/^.*MCSMOKE *: //' || true
  grep -E "MultiCloneLink|MultiCloneCrash|Transaction failed because process frozen|FAILED BINDER" $OUT/$name-logcat.txt | head -20 || true
}
listed_old() { grep -qE "MCSMOKE.*LIST n=[0-9]+ .*$PKG@$OLD_SLOT" $OUT/$1-logcat.txt; }

# run_phase <name> [extra am args...] : main screen, then SmokeActivity (list, add if none, launch)
run_phase() {
  local name=$1; shift
  phase $name
  adb logcat -c
  # Bound every adb call so a hang fails the phase instead of the whole job.
  timeout 60 adb shell am start -W -n $HOST/.MainActivity > $OUT/$name-main.txt 2>&1 || echo "(am start -W timed out or failed)" >> $OUT/$name-main.txt
  sleep 12
  ui_dump $OUT/$name-ui.xml
  timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG "$@"
  local looped=0
  for i in $(seq 1 36); do
    sleep 5
    if timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "TARGET_STARTED"; then break; fi
    if [ $((i % 3)) = 0 ] && launch_loop; then looped=1; break; fi
    phase_expired && break
  done
  if [ $looped = 1 ]; then
    res "$name LOOP: the copy's launch loops (>= $LOOP_STARTS ProxyActivity starts / 'Too many Binders' kills), wait ended early"
    [ $CUR_HOST = 1 ] && [ -z "$CUR_HOST_LOOP" ] && CUR_HOST_LOOP=$name
  fi
  sleep 3
  timeout 30 adb shell screencap -p /sdcard/s.png && timeout 30 adb pull /sdcard/s.png $OUT/$name-screen.png >/dev/null
  # 0.2.10: the emulator's adb transport can drop for a moment (run 51012101812, API 35 killbg and
  # clean: `adb logcat -d` rc=255 cut at a 4 KiB boundary, `adb shell ps` rc=1 "adb: device
  # offline", while the copy had logged its pid; runs 51003465992 killbg/fresh the same). Then the
  # phase judged an empty process list. On an adb failure: wait for the device and take both again
  # (once). The verdict is unchanged: the copy's pid must still be a live host-user process.
  local lcrc psrc try
  for try in 1 2; do
    timeout 90 adb logcat -d -v threadtime > $OUT/$name-logcat.txt 2> $OUT/$name-logcat-err.txt
    lcrc=$?
    timeout 30 adb shell ps -A -o USER,PID,NAME > $OUT/$name-ps-all.txt 2> $OUT/$name-ps-err.txt
    psrc=$?
    [ $lcrc = 0 ] && [ $psrc = 0 ] && break
    [ $try = 1 ] && { echo "(diag: adb failed: logcat rc=$lcrc ps rc=$psrc [$(tr -d '\r' < $OUT/$name-ps-err.txt | tr '\n' ' ' | cut -c1-120)]; waiting for the device, dumping again)"; timeout 120 adb wait-for-device; sleep 3; }
  done
  grep -i velora $OUT/$name-ps-all.txt > $OUT/$name-ps.txt || true
  echo "---- MCSMOKE"; grep MCSMOKE $OUT/$name-logcat.txt | sed 's/^.*MCSMOKE *: //' || true
  echo "---- FATAL / engine errors"
  grep -A25 "FATAL EXCEPTION" $OUT/$name-logcat.txt | head -80 || true
  grep -E "MultiCloneCrash|MultiCloneApp|MultiCloneEngine|MultiCloneLink" $OUT/$name-logcat.txt | head -40 || true
  echo "---- processes"; cat $OUT/$name-ps.txt
  echo "(diag: ps rc=$psrc lines=$(wc -l < $OUT/$name-ps-all.txt) bytes=$(wc -c < $OUT/$name-ps-all.txt) stderr=[$(tr -d '\r' < $OUT/$name-ps-err.txt | tr '\n' ' ' | cut -c1-200)]; logcat rc=$lcrc bytes=$(wc -c < $OUT/$name-logcat.txt) stderr=[$(tr '\n' ' ' < $OUT/$name-logcat-err.txt | cut -c1-200)])"
  # The engine renames a copy's process to the app's own package name, so a copy shows up as a
  # process named $PKG owned by the host's Linux user (the real probe app has its own user).
  local host_user; host_user=$(awk -v h=$HOST '$3==h {print $1; exit}' $OUT/$name-ps.txt)
  local pid; pid=$(probe_field $name pid)
  PHASE_OK=0
  if [ -n "$pid" ] && [ -n "$host_user" ] \
     && awk -v u="$host_user" -v id="$pid" '$1==u && $2==id {f=1} END {exit !f}' $OUT/$name-ps.txt; then
    PHASE_OK=1
    echo "copy process: $(awk -v id="$pid" '$2==id' $OUT/$name-ps.txt) runs=$(probe_field $name runs) filesDir=$(probe_field $name filesDir)"
    # 0.2.9 (info): per-copy keystore (a new copy must say ks=new) and clipboard from a copy.
    echo "$name (info) keystore ks=$(probe_field $name ks) ksDec=$(probe_field $name ksDec) ksList=$(probe_field $name ksList) clip=$(probe_field $name clip)" | tee -a $OUT/result.txt
  else
    echo "no launched copy process (probe pid=${pid:-none}, host user=${host_user:-none})"
  fi
}

# gms_seen <phase> : the copy sees the phone's Google Play services (same signature); 0.2.2 and
# older never installed it into a copy's slot (gms=missing). Sets GMS_OK.
gms_seen() {
  local g s; g=$(probe_field $1 gms); s=$(probe_field $1 gmsSig)
  echo "$1 (gms) copy gms=${g:-none} gmsSig=${s:-none} gmsAvail=$(probe_field $1 gmsAvail) phone gmsSig=${N_GSIG:-none} $(grep -oE 'GMSAFTER.*' $OUT/$1-logcat.txt | tail -1)" | tee -a $OUT/result.txt
  GMS_OK=1
  if [ -n "${N_GSIG:-}" ] && [ "$N_GSIG" != missing ]; then
    [ -n "$g" ] && [ "$g" != missing ] && [ "$s" = "$N_GSIG" ] || GMS_OK=0
  fi
  # google_apis images also have Play Store: a normal app gets SUCCESS (0), so must the copy
  if [ "${N_AVAIL:-}" = 0 ] && [ "$(probe_field $1 gmsAvail)" != 0 ]; then GMS_OK=0; fi
}

verdict() { # verdict <name> <ok>
  if [ "$2" = 1 ]; then res "$1 PASS"; else res "$1 FAIL"; RESULT=1; fi
}

# check_old_copy <phase> : old copy listed, not re-added, launched, data counter went up
check_old_copy() {
  local name=$1; local ok=$PHASE_OK
  if listed_old $name; then echo "old copy $PKG@$OLD_SLOT listed"; else echo "old copy NOT listed"; ok=0; fi
  grep -q "MCSMOKE.*ADD created" $OUT/$name-logcat.txt && { echo "$name had to re-add the copy"; ok=0; }
  grep -q "MCSMOKE.*SLOT $OLD_SLOT " $OUT/$name-logcat.txt || { echo "$name did not launch the old copy (slot $OLD_SLOT)"; ok=0; }
  local runs; runs=$(probe_field $name runs)
  if [ -n "$runs" ] && [ "${PREV_RUNS:-0}" -ge 1 ] 2>/dev/null && [ "$runs" -gt "$PREV_RUNS" ] 2>/dev/null; then
    echo "old copy's private data intact (runs $PREV_RUNS -> $runs)"; PREV_RUNS=$runs
  else
    echo "old copy's private data NOT kept (runs=${runs:-none}, before ${PREV_RUNS:-none})"; ok=0
  fi
  CHECK_OK=$ok
}

# ---- old (0.1.1)
install_host apks/host-v0.1.1.apk 0.1.1
run_phase old
OLD_OK=$PHASE_OK
res "old (info, v0.1.1) $([ $OLD_OK = 1 ] && echo PASS || echo FAIL)"
OLD_SLOT=$(grep -oE "MCSMOKE.*SLOT [0-9]+" $OUT/old-logcat.txt | grep -oE "[0-9]+$" | head -1)
PREV_RUNS=$(probe_field old runs)
echo "old copy slot: ${OLD_SLOT:-none} runs=${PREV_RUNS:-none}"
[ "$OLD_OK" = 1 ] && [ -n "${OLD_SLOT:-}" ] || { OLD_SLOT=""; res "old (info) 0.1.1 made no copy on API $SDK; the 0.2.1 copy is the upgrade baseline"; }

# ---- v0.2.0 over it (what users did); informational only
install_host apks/host-v0.2.0.apk 0.2.0
run_phase v020
res "v020 (info) $([ $PHASE_OK = 1 ] && echo PASS || echo FAIL)"
grep -q "Unsafe uninstall journal directory" $OUT/v020-logcat.txt \
  && res "v020 (info) reproduced the 0.2.0 engine start failure (Unsafe uninstall journal directory)"

# ---- v0.2.1 over it (the release on the owner's phone); informational only
install_host apks/host-v0.2.1.apk 0.2.1
run_phase v021
if [ $PHASE_OK = 1 ]; then
  if [ -z "${OLD_SLOT:-}" ]; then
    OLD_SLOT=$(grep -oE "MCSMOKE.*SLOT [0-9]+" $OUT/v021-logcat.txt | grep -oE "[0-9]+$" | head -1)
  fi
  if grep -qE "MCSMOKE.*SLOT ${OLD_SLOT:-x} " $OUT/v021-logcat.txt; then
    r=$(probe_field v021 runs); [ -n "$r" ] && PREV_RUNS=$r
  fi
fi
NO_BASELINE=0
if [ -z "${OLD_SLOT:-}" ]; then
  if [ "$SDK" -le 32 ] 2>/dev/null; then
    # 0.2.19: on Android 11-12L (legacy job, reported only) the older hosts themselves crash (the
    # provider StackOverflowError fixed in 0.2.18), so there is no old copy to carry over: upgrade
    # and killbg are SKIP for this reason only. On API 33+ (the gate) this stays a failure.
    NO_BASELINE=1
    res "no older host (0.1.1/0.2.0/0.2.1) could create a copy on API $SDK (StackOverflowError in their logs: $(cat $OUT/old-logcat.txt $OUT/v020-logcat.txt $OUT/v021-logcat.txt 2>/dev/null | grep -c 'StackOverflowError')): upgrade and killbg will be SKIP, not FAIL"
  else
    res "no older host made a copy on API $SDK: upgrade/kill tests have nothing to keep"; RESULT=1
  fi
fi
echo "upgrade baseline copy: slot=${OLD_SLOT:-none} runs=${PREV_RUNS:-none}"
res "v021 (info) launch $([ $PHASE_OK = 1 ] && echo PASS || echo FAIL) runs=$(probe_field v021 runs)"
# before (0.2.1, the previous host): main screen with the copy listed; 0.2.1 has no detail screen
capture_main before
density_reset
res "screens (info) before: main $( [ -s $SHOTS/before-main.png ] && echo captured || echo MISSING ), copy listed: $(ui_lists_copy $SHOTS/before-main-ui.xml && echo yes || echo no)"
go_home; sleep 45
adb logcat -c
freeze_info v021bg
list_only v021bg
if listed_old v021bg; then res "v021bg (info) 0.2.1 still listed the copy after 45 s in background"
elif grep -qE "MCSMOKE.*LIST n=0" $OUT/v021bg-logcat.txt; then res "v021bg (info) 0.2.1 listed NO copies after background (owner's bug reproduced)"
else res "v021bg (info) 0.2.1 list: $(grep -oE 'LIST.*' $OUT/v021bg-logcat.txt | tail -1)"; fi
freeze_test v021freeze
if [ $FREEZE = done ]; then
  res "v021freeze (info) 0.2.1 while :black frozen: $(grep -oE 'LIST.*' $OUT/v021freeze-logcat.txt | tail -1)"
  grep -qhE "Sync transaction while|sync transactions while frozen" $OUT/v021freeze-logcat.txt $OUT/v021freeze-after-logcat.txt \
    && res "v021freeze (info) Android killed :black on unfreeze (Sync transaction while in frozen state)"
else res "v021freeze (info) SKIP: am freeze not available on API $SDK"; fi

# ---- upgrade (current over 0.1.1 -> 0.2.0 -> 0.2.1)
install_host apks/host.apk "$CUR_VER"
CUR_HOST=1
run_phase upgrade
if [ $NO_BASELINE = 1 ]; then
  gms_seen upgrade
  res "upgrade SKIP: no older host could create a copy on API $SDK (nothing to upgrade); the current host launched a new copy: $([ $PHASE_OK = 1 ] && echo yes || echo no), sees Google Play services: $([ $GMS_OK = 1 ] && echo yes || echo no) (info)"
else
  check_old_copy upgrade
  gms_seen upgrade; [ $GMS_OK = 1 ] || { echo "upgraded copy does not see Google Play services"; CHECK_OK=0; }
  verdict upgrade $CHECK_OK
fi

# ---- screens (info): the current host's main screen with the copy, then its detail screen
phase screens
capture_main after
adb logcat -c
timeout 30 adb shell am start -n $HOST/.ScreenSmokeActivity --es pkg $PKG --ei slot "${OLD_SLOT:-0}" >/dev/null 2>&1
sleep 8
shot $SHOTS/after-detail.png
ui_dump $SHOTS/after-detail-ui.xml
# back to the list (the detail screen must not stay on top for the next phases)
timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 3
ui_dump $SHOTS/after-back-ui.xml
grep -q "id/detail_run" $SHOTS/after-back-ui.xml && { timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2; }
# 0.2.8: every screen reachable from the new home (debug hook opens the non-exported ones)
NSHOT=0
for S in drawer copies stats cleanup settings security notifications about pick; do
  timeout 30 adb shell am start -n $HOST/.ScreenSmokeActivity --es screen $S >/dev/null 2>&1; sleep 7
  shot $SHOTS/after-$S.png; ui_dump $SHOTS/after-$S-ui.xml
  [ -s $SHOTS/after-$S.png ] && NSHOT=$((NSHOT+1))
  timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2
done
# 0.2.17 (info): dialogs, the settings menu and «پشتیبان‌گیری» (owner: restyle of the old look)
# as ui-<name>.png; nothing in them is confirmed (BACK closes each)
tap_id() {  # tap_id <ui.xml> <view id> : taps the centre of the first view with that id
  local b; b=$(grep -oE "resource-id=\"[^\"]*:id/$2\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]\"" "$1" | head -1 | grep -oE '[0-9]+' | tail -4 | tr '\n' ' ')
  [ -n "$b" ] || return 1
  set -- $b
  timeout 20 adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
for G in error report report_send report_sending report_queued report_sent report_failed report_off stability delete rename color missing popup backup signin_out signin_in signin_guest signin_restoring signin_restored settings_guest settings_in; do
  timeout 30 adb shell am start -n $HOST/.UiGallerySmokeActivity --es show $G >/dev/null 2>&1; sleep 7
  case $G in report*) ui_dump $SHOTS/ui-$G-ui.xml
    # 0.2.21: one button only (report_send), no dialog buttons
    res "$G (info) send-button=$(grep -q 'id/report_send"' $SHOTS/ui-$G-ui.xml && echo yes || echo no) enabled=$(grep -oE 'resource-id="[^"]*:id/report_send"[^>]*enabled="(true|false)"' $SHOTS/ui-$G-ui.xml | grep -oE 'enabled="[a-z]+"' | head -1) other-buttons=$(grep -cE 'android:id/button[123]' $SHOTS/ui-$G-ui.xml) label=[$(grep -oE 'text="[^"]*"[^>]*resource-id="[^"]*:id/report_send_label"' $SHOTS/ui-$G-ui.xml | sed -E 's/^text="([^"]*)".*/\1/')]" ;;
  signin_*|settings_*) ui_dump $SHOTS/ui-$G-ui.xml
    res "$G (info) backup-text=$(grep -c 'پشتیبان‌گیری کامل\|بازگردانی کامل\|الان پشتیبان بگیر\|ذخیره در فایل' $SHOTS/ui-$G-ui.xml) status=[$(grep -oE 'text="[^"]*"[^>]*resource-id="[^"]*:id/b_status_text"' $SHOTS/ui-$G-ui.xml | sed -E 's/^text="([^"]*)".*/\1/')] signin-row=$(grep -c 'ورود با حساب گوگل' $SHOTS/ui-$G-ui.xml) account-row=$(grep -c 'حساب گوگل' $SHOTS/ui-$G-ui.xml)" ;;
  esac
  shot $SHOTS/ui-$G.png
  [ -s $SHOTS/ui-$G.png ] && NSHOT=$((NSHOT+1))
  # 0.2.21: «ادامه به‌عنوان مهمان» goes straight to the main screen (preview: nothing is saved)
  if [ $G = signin_out ] && tap_id $SHOTS/ui-$G-ui.xml b_guest; then
    sleep 6; ui_dump $SHOTS/guest-home-ui.xml; shot $SHOTS/guest-home.png
    res "guest-home (info) main=$(grep -q 'id/main_root\|id/list"' $SHOTS/guest-home-ui.xml && echo yes || echo no) backup-text=$(grep -c 'پشتیبان' $SHOTS/guest-home-ui.xml)"
    timeout 20 adb shell am start -n $HOST/.MainActivity --ez hz_open_drawer true >/dev/null 2>&1; sleep 5
    ui_dump $SHOTS/guest-drawer-ui.xml; shot $SHOTS/guest-drawer.png
    res "guest-drawer (info) backup-text=$(grep -c 'پشتیبان' $SHOTS/guest-drawer-ui.xml)"
    go_home; sleep 2
    continue
  fi
  timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2
  timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2
done
# 0.2.20 (info): the picker's loading state, held by the debug extra (what shows while the engine restarts)
timeout 30 adb shell am start -n $HOST/.ScreenSmokeActivity --es screen pickloading >/dev/null 2>&1; sleep 7
ui_dump $SHOTS/pick-loading-ui.xml; shot $SHOTS/pick-loading.png
res "pick-loading (info) text=$(grep -q 'در حال بارگذاری برنامه‌ها' $SHOTS/pick-loading-ui.xml && echo yes || echo no) empty-state=$(grep -q 'id/empty_title' $SHOTS/pick-loading-ui.xml && grep -q 'برنامه‌ای پیدا نشد' $SHOTS/pick-loading-ui.xml && echo yes || echo no)"
timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2
# 0.2.13 (info): the app picker scrolls — first visible app labels before / after a swipe
timeout 30 adb shell am start -n $HOST/.ScreenSmokeActivity --es screen pick >/dev/null 2>&1; sleep 9
ui_dump $SHOTS/pick-top-ui.xml; shot $SHOTS/pick-top.png
timeout 20 adb shell input swipe 160 560 160 120 600; sleep 3
ui_dump $SHOTS/pick-scrolled-ui.xml; shot $SHOTS/pick-scrolled.png
PK_A=$(grep -oE 'text="[^"]*"[^>]*resource-id="[^"]*:id/title"' $SHOTS/pick-top-ui.xml | head -3 | tr '\n' ' ')
PK_B=$(grep -oE 'text="[^"]*"[^>]*resource-id="[^"]*:id/title"' $SHOTS/pick-scrolled-ui.xml | head -3 | tr '\n' ' ')
res "pick-scroll (info) rows=$(grep -oE 'resource-id="[^"]*:id/title"' $SHOTS/pick-top-ui.xml | wc -l) moved=$( [ -n "$PK_A" ] && [ "$PK_A" != "$PK_B" ] && echo yes || echo no)"
timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2
# 0.2.14 (info): picker in list and grid mode, and the home card's ⋮ bottom sheet (normal and
# large text). Taps go through the view tree (tap_id), like a finger.
timeout 30 adb shell am start -n $HOST/.ScreenSmokeActivity --es screen pick >/dev/null 2>&1; sleep 9
ui_dump $SHOTS/pick-list-ui.xml; shot $SHOTS/pick-list.png
tap_id $SHOTS/pick-list-ui.xml layout_toggle; sleep 4
ui_dump $SHOTS/pick-grid-ui.xml; shot $SHOTS/pick-grid.png
L_ROWS=$(grep -oE 'resource-id="[^"]*:id/row"' $SHOTS/pick-list-ui.xml | wc -l)
G_TILES=$(grep -oE 'resource-id="[^"]*:id/tile"' $SHOTS/pick-grid-ui.xml | wc -l)
PKG_TXT=$(grep -oE 'text="[a-z][a-z0-9_]*(\.[A-Za-z0-9_]+)+"' $SHOTS/pick-list-ui.xml $SHOTS/pick-grid-ui.xml | wc -l)
# back to the list (the choice is saved)
tap_id $SHOTS/pick-grid-ui.xml layout_toggle; sleep 3
res "pick-layout (info) list rows=$L_ROWS grid tiles=$G_TILES package-name texts=$PKG_TXT"
timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2
sheet_shot() {  # sheet_shot <tag> : home screen, ⋮ of the first card, screenshot, scroll, screenshot
  timeout 60 adb shell am start -W -n $HOST/.MainActivity >/dev/null 2>&1; sleep 5
  ui_dump $SHOTS/$1-main-ui.xml
  if tap_id $SHOTS/$1-main-ui.xml more; then
    sleep 3; ui_dump $SHOTS/$1-ui.xml; shot $SHOTS/$1.png
    timeout 20 adb shell input swipe 160 560 160 200 600; sleep 2; shot $SHOTS/$1-scrolled.png
    ui_dump $SHOTS/$1-scrolled-ui.xml
    res "$1 (info) opened=$(grep -q 'id/sheet_run' $SHOTS/$1-ui.xml && echo yes || echo no) delete-reachable=$(grep -q 'id/sheet_delete' $SHOTS/$1-scrolled-ui.xml && echo yes || echo no)"
    timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2
  else
    res "$1 (info) no ⋮ on the home screen"
  fi
}
sheet_shot sheet
timeout 20 adb shell settings put system font_scale 1.3 >/dev/null 2>&1; sleep 2
sheet_shot sheet-largefont
timeout 30 adb shell am start -n $HOST/.ScreenSmokeActivity --es screen pick >/dev/null 2>&1; sleep 8
shot $SHOTS/pick-largefont.png
timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2
timeout 20 adb shell settings put system font_scale 1.0 >/dev/null 2>&1; sleep 2
# the home screen scrolled to the bottom (tools row + bottom bar under the grid)
timeout 60 adb shell am start -W -n $HOST/.MainActivity >/dev/null 2>&1; sleep 4
timeout 20 adb shell input swipe 160 560 160 80 700; sleep 3
shot $SHOTS/after-main-bottom.png
go_home; sleep 2
res "screens (info) 0.2.8 screens captured: $NSHOT/9"
density_reset
res "screens (info) after: main $( [ -s $SHOTS/after-main.png ] && echo captured || echo MISSING ), copy listed: $(ui_lists_copy $SHOTS/after-main-ui.xml && echo yes || echo no); detail $( [ -s $SHOTS/after-detail.png ] && echo captured || echo MISSING ), opened: $(grep -q 'id/detail_run' $SHOTS/after-detail-ui.xml && echo yes || echo no)"

# ---- bgwait: background long enough to be cached/frozen, then reopen
phase bgwait
go_home; sleep 45
adb logcat -c
freeze_info bgwait
timeout 60 adb shell am start -W -n $HOST/.MainActivity >/dev/null 2>&1; sleep 10
ui_dump $OUT/bgwait-ui.xml
list_only bgwait
OK=1
ui_lists_copy $OUT/bgwait-ui.xml && echo "main screen lists the copy" || { echo "main screen does not list the copy"; OK=0; }
listed_old bgwait || { echo "engine list misses the old copy"; OK=0; }
verdict bgwait $OK

# ---- killbg: kill the engine server while the app is in the background, then reopen
phase "killbg (prepare)"
go_home; sleep 15
KB=$(kill_black killbg); echo "$KB" | tee -a $OUT/result.txt
KILLED=0; echo "$KB" | grep -q "killed :black" && KILLED=1
sleep 5
echo "black after kill (auto-restart by binding): $(black_pid)" | tee -a $OUT/result.txt
run_phase killbg
if [ $NO_BASELINE = 1 ]; then
  res "killbg SKIP: no older host could create a copy on API $SDK (no old copy to keep); after the kill: :black killed=$KILLED, a copy launched=$([ $PHASE_OK = 1 ] && echo yes || echo no), main screen lists a copy=$(ui_lists_copy $OUT/killbg-ui.xml && echo yes || echo no) (info)"
else
  check_old_copy killbg
  OK=$CHECK_OK
  [ $KILLED = 1 ] || OK=0
  ui_lists_copy $OUT/killbg-ui.xml && echo "main screen lists the copy after the kill" || { echo "main screen does not list the copy after the kill"; OK=0; }
  verdict killbg $OK
fi

# ---- enginerestore (0.2.15, gate): a copy is running, ":black" is killed. The copy process ends
# itself (it never runs against a server that does not know it); the new ":black" must start it
# again without a screen ("MultiCloneRestore RESTORED"), and exactly one process of the copy may
# exist afterwards (also 15 s later). «اجرای نسخه‌ها» (EngineKeepService) must be a foreground
# service while the copy runs, and «گزارش خطا» must name the engine's stop (علت‌های توقف, the
# killed :black, reason 2 = signal) and carry the log of that moment. Screenshots (info):
# 0215-notification.png (notification shade), 0215-report.png (report sections).
phase enginerestore
timeout 20 adb shell pm grant $HOST android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
ER_USER=$(timeout 30 adb shell ps -A -o USER,NAME 2>/dev/null | tr -d '\r' | awk -v h=$HOST '$2==h {print $1; exit}')
copy_pids() { timeout 30 adb shell ps -A -o USER,PID,NAME 2>/dev/null | tr -d '\r' | awk -v u="$ER_USER" -v p=$PKG '$1==u && $3==p {print $2}' | sort -n | tr '\n' ' ' | sed 's/ $//'; }
adb logcat -c
timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG >/dev/null 2>&1
for i in $(seq 1 36); do sleep 5; timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "TARGET_STARTED" && break; done
sleep 4; go_home; sleep 6
ER_BEFORE=$(copy_pids)
timeout 60 adb shell dumpsys activity services $HOST/.EngineKeepService 2>/dev/null | tr -d '\r' > $OUT/enginerestore-fgs.txt
ER_FGS=0; grep -q "isForeground=true" $OUT/enginerestore-fgs.txt && ER_FGS=1
grep -E "ServiceRecord|isForeground|foregroundId|types=" $OUT/enginerestore-fgs.txt | head -6
timeout 20 adb shell cmd statusbar expand-notifications >/dev/null 2>&1; sleep 3
shot $OUT/0215-notification.png
timeout 20 adb shell cmd statusbar collapse >/dev/null 2>&1; sleep 2
echo "enginerestore: user=${ER_USER:-?} copy pids before=[${ER_BEFORE}] keep-alive foreground=$ER_FGS" | tee -a $OUT/result.txt
adb logcat -c
ERK=$(kill_black enginerestore); echo "$ERK" | tee -a $OUT/result.txt
OK=1; echo "$ERK" | grep -q "killed :black" || OK=0
for i in $(seq 1 30); do
  sleep 3
  timeout 30 adb logcat -d -s MultiCloneRestore:I | grep -qE "MultiCloneRestore (RESTORED|ALREADY|FAILED) pkg=$PKG|MultiCloneRestore (SKIP|GIVEUP)" && break
done
sleep 5
ER_AFTER=$(copy_pids)
sleep 15
ER_LATER=$(copy_pids)
timeout 90 adb logcat -d -v threadtime > $OUT/enginerestore-logcat.txt
grep -hE "MultiCloneRestore|MultiCloneLink|MultiCloneProc (DUPLICATE|SLOT_ADOPT|BIND pkg=$PKG)|copy process .* ended" $OUT/enginerestore-logcat.txt | sed 's/^.*\(MultiClone[A-Za-z]*\)/\1/' | head -20
echo "enginerestore: :black now $(black_pid); copy pids after=[${ER_AFTER}] 15s later=[${ER_LATER}]" | tee -a $OUT/result.txt
grep -qE "MultiCloneRestore RESTORED pkg=$PKG" $OUT/enginerestore-logcat.txt || { echo "the copy was not restored"; OK=0; }
[ -n "$ER_BEFORE" ] || { echo "no copy process before the kill"; OK=0; }
[ "$(echo $ER_AFTER | wc -w)" = 1 ] || { echo "expected exactly one copy process after the restore, got [${ER_AFTER}]"; OK=0; }
[ "$(echo $ER_LATER | wc -w)" = 1 ] || { echo "expected exactly one copy process 15 s later, got [${ER_LATER}]"; OK=0; }
for p in $ER_BEFORE; do echo " $ER_AFTER " | grep -q " $p " && { echo "old copy pid $p still alive (did not end with its server)"; OK=0; }; done
[ $ER_FGS = 1 ] || { echo "«اجرای نسخه‌ها» was not a foreground service while the copy ran"; OK=0; }
adb logcat -c
timeout 30 adb shell am start -n $HOST/.ReportSmokeActivity >/dev/null 2>&1
for i in $(seq 1 20); do sleep 2; timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "REPORT chars=" && break; done
sleep 3
shot $OUT/0215-report.png
timeout 60 adb logcat -d -s MCSMOKE:I | tr -d '\r' > $OUT/enginerestore-report.txt
grep -oE "REPORT.*" $OUT/enginerestore-report.txt | cut -c1-400 | head -10 | tee -a $OUT/result.txt
grep -qE "REPORT chars=.* blackSignaled=[1-9]" $OUT/enginerestore-report.txt || { echo "report: no «علت‌های توقف» line for the killed :black (reason 2)"; OK=0; }
grep -qE "REPORT chars=.* deathLog=[1-9]" $OUT/enginerestore-report.txt || { echo "report: no «لاگ لحظه‌ی توقف موتور»"; OK=0; }
# the report screen must not stay on top of Hamzad's task (killfg reads the main screen next)
timeout 20 adb shell input keyevent KEYCODE_BACK >/dev/null 2>&1; sleep 2
go_home; sleep 3
verdict enginerestore $OK

# ---- screentoggle (0.2.17, gate): the 0.2.15 phone lost four copies at once to background ANRs
# on SCREEN_OFF (Android sends SCREEN_ON/OFF ordered and waits for every receiver; a busy copy did
# not answer in time; on Android 14+ Android sends them unordered with a result receiver and the
# copy never reported them finished at all). The probe copy registers a SCREEN_ON/OFF receiver at run time (like Google
# Play services' DeviceStateReceiver) and, for this phase only, blocks its main thread 12 s in it
# (debug.mcsmoke.slowrcv). The screen is turned off and on 3 times with the copy (and its Google
# Play services) running in the background. Gate: no ANR of any Hamzad process, the copy got the
# broadcasts (as unordered: the copy answered Android first, "MultiCloneRcv ACK_EARLY"), the same
# copy process is alive after, and Android does not rank it as cached (oom_score_adj < 900; the
# engine holds a connection on it while «اجرای نسخه‌ها» runs).
phase screentoggle
adb logcat -c; timeout 20 adb logcat -b events -c >/dev/null 2>&1 || true
timeout 20 adb shell setprop debug.mcsmoke.slowrcv 12000
timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG >/dev/null 2>&1
for i in $(seq 1 36); do sleep 5; timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "TARGET_STARTED" && break; done
ST_PID=$(timeout 30 adb logcat -d -s MCSMOKE:I | grep "TARGET_STARTED" | tail -1 | grep -oE " pid=[0-9]+" | cut -d= -f2)
sleep 20; go_home; sleep 10
ST_USER=$(timeout 30 adb shell ps -A -o USER,NAME 2>/dev/null | tr -d '\r' | awk -v h=$HOST '$2==h {print $1; exit}')
st_procs() { # st_procs <file> : every process of the host's Linux user with its oom_score_adj
  timeout 30 adb shell ps -A -o USER,PID,NAME 2>/dev/null | tr -d '\r' | awk -v u="$ST_USER" '$1==u {print $2, $3}' | while read p n; do
    echo "$n pid=$p adj=$(timeout 10 adb shell cat /proc/$p/oom_score_adj < /dev/null 2>/dev/null | tr -d '\r')"; done > "$1"
}
st_procs $OUT/screentoggle-procs-before.txt
ST_ADJ=$(timeout 10 adb shell cat /proc/$ST_PID/oom_score_adj 2>/dev/null | tr -d '\r')
for r in 1 2 3; do
  timeout 20 adb shell input keyevent KEYCODE_SLEEP; sleep 25
  timeout 20 adb shell input keyevent KEYCODE_WAKEUP; sleep 3
  timeout 20 adb shell wm dismiss-keyguard >/dev/null 2>&1 || timeout 20 adb shell input keyevent 82 >/dev/null 2>&1; sleep 15
done
timeout 20 adb shell setprop debug.mcsmoke.slowrcv 0
st_procs $OUT/screentoggle-procs-after.txt
ST_ADJ2=$(timeout 10 adb shell cat /proc/$ST_PID/oom_score_adj 2>/dev/null | tr -d '\r')
timeout 90 adb logcat -d -b main,system,crash -v threadtime > $OUT/screentoggle-logcat.txt
timeout 60 adb logcat -d -b events -v threadtime > $OUT/screentoggle-events.txt 2>/dev/null || true
timeout 60 adb shell dumpsys activity exit-info $HOST 2>/dev/null | tr -d '\r' > $OUT/screentoggle-exitinfo.txt || true
echo "---- copy processes (process pid adj) before / after"; cat $OUT/screentoggle-procs-before.txt; echo "--"; cat $OUT/screentoggle-procs-after.txt
grep -hE "MCSMOKE.*SCREEN_RCV|MultiCloneRcv" $OUT/screentoggle-logcat.txt | sed 's/^.*\(MCSMOKE\|InnerReceiverDelegate\)/\1/' | head -20
ST_ANR=$(grep -hE "ANR in $HOST|am_anr.*$HOST" $OUT/screentoggle-logcat.txt $OUT/screentoggle-events.txt | grep -c . )
ST_OFF=$(grep -c "SCREEN_RCV act=android.intent.action.SCREEN_OFF" $OUT/screentoggle-logcat.txt)
ST_ACK=$(grep -c "MultiCloneRcv ACK_EARLY android.intent.action.SCREEN_OFF" $OUT/screentoggle-logcat.txt)
ST_ORD=$(grep -c "SCREEN_RCV act=android.intent.action.SCREEN_OFF ordered=true" $OUT/screentoggle-logcat.txt)
# copy processes carry the app's own process name; the host's own are $HOST and $HOST:black
ST_N=$(awk -v h=$HOST '$1!=h && $1!=h":black"' $OUT/screentoggle-procs-after.txt | grep -c .)
ST_C=$(awk -v h=$HOST '$1!=h && $1!=h":black" {split($3,a,"="); if (a[2]+0>=900) print}' $OUT/screentoggle-procs-after.txt | grep -c .)
res "screentoggle (info) copy processes after=$ST_N cached(adj>=900)=$ST_C; probe copy pid=${ST_PID:-?} adj before=${ST_ADJ:-?} after=${ST_ADJ2:-?}; SCREEN_OFF received=$ST_OFF (ordered=$ST_ORD) acked early=$ST_ACK; ANR lines=$ST_ANR"
OK=1
[ "$ST_ANR" = 0 ] || { echo "screentoggle: ANR of a Hamzad process:"; grep -hE "ANR in $HOST|am_anr.*$HOST" $OUT/screentoggle-logcat.txt $OUT/screentoggle-events.txt | head -8; OK=0; }
[ "$ST_OFF" -ge 2 ] || { echo "screentoggle: the copy got SCREEN_OFF $ST_OFF times (expected >= 2)"; OK=0; }
[ "$ST_ACK" -ge 2 ] || { echo "screentoggle: SCREEN_OFF was not answered early ($ST_ACK)"; OK=0; }
[ -n "$ST_PID" ] && alive "$ST_PID" || { echo "screentoggle: probe copy process ${ST_PID:-?} is gone"; OK=0; }
[ -n "$ST_ADJ2" ] && [ "$ST_ADJ2" -lt 900 ] || { echo "screentoggle: probe copy is ranked cached (oom_score_adj=${ST_ADJ2:-?})"; OK=0; }
go_home; sleep 3
verdict screentoggle $OK

# ---- killfg: kill the engine server while the main screen is in front, list right away
phase killfg
timeout 60 adb shell am start -W -n $HOST/.MainActivity >/dev/null 2>&1; sleep 8
adb logcat -c
KF=$(kill_black killfg); echo "$KF" | tee -a $OUT/result.txt
OK=1; echo "$KF" | grep -q "killed :black" || OK=0
list_only killfg
listed_old killfg || { echo "list after the kill misses the old copy"; OK=0; }
sleep 3; timeout 60 adb shell am start -W -n $HOST/.MainActivity >/dev/null 2>&1; sleep 6
ui_dump $OUT/killfg-ui.xml
ui_lists_copy $OUT/killfg-ui.xml && echo "main screen lists the copy" || { echo "main screen does not list the copy"; OK=0; }
verdict killfg $OK

# ---- freeze: a server that is alive but does not answer (the 0.2.1 failure); gate where
# the platform has `am freeze`
freeze_test freeze
if [ $FREEZE = done ]; then
  OK=1
  listed_old freeze || { echo "list while :black frozen misses the old copy: $(grep -oE 'LIST.*' $OUT/freeze-logcat.txt | tail -1)"; OK=0; }
  grep -oE "engine server recovered.*" $OUT/freeze-logcat.txt | head -1 | sed 's/^/freeze: /' | tee -a $OUT/result.txt
  verdict freeze $OK
else res "freeze SKIP: am freeze not available on API $SDK"; fi

# ---- fresh copy on the upgraded host
run_phase fresh --ez add true
OK=$PHASE_OK
grep -qE "MCSMOKE.*ADD created=\[[0-9]" $OUT/fresh-logcat.txt || { echo "no copy created"; OK=0; }
[ "$(probe_field fresh runs)" = 1 ] || { echo "new copy does not have its own data (runs=$(probe_field fresh runs), expected 1)"; OK=0; }
gms_seen fresh; [ $GMS_OK = 1 ] || { echo "fresh copy does not see Google Play services"; OK=0; }
verdict fresh $OK

# ---- provider (0.2.18, gate): on a Xiaomi phone a copy did not open: 0.2.17's
# resolveContentProvider hook, for an authority the copy does not have, asked Hamzad's own
# PackageManager, which inside a copy came back into the same hook (StackOverflowError). The
# probe (ProviderProbe) looks up, from inside the fresh copy, an authority nobody has, "settings",
# "media" (Hamzad's media provider) and the Google Services Framework provider, and logs PROVRES
# before TARGET_STARTED. Gate: the fresh copy launched (phase fresh), the PROVRES line is there,
# the unknown authority answers null (no exception) and no StackOverflowError anywhere in the
# phase's log. The other lookups and the guard's "re-entered" lines are reported (info): the
# emulator does not take the Xiaomi detour by itself, so this proves the hook's answers and
# that nothing recurses here, not the Xiaomi path itself.
phase provider
PV=$(grep -oE "MCSMOKE.*PROVRES .*" $OUT/fresh-logcat.txt | tail -1 | sed 's/^.*PROVRES/PROVRES/')
PV_NONE=$(echo "$PV" | grep -oE " none=[^ ]*" | cut -d= -f2)
PV_SOE=$(grep -c "StackOverflowError" $OUT/fresh-logcat.txt)
PV_RE=$(grep -c "MultiClonePm.*resolveContentProvider re-entered" $OUT/fresh-logcat.txt)
res "provider (info) ${PV:-no PROVRES line}; guard re-entries=$PV_RE; StackOverflowError lines=$PV_SOE"
OK=$PHASE_OK
[ -n "$PV" ] || { echo "provider: the fresh copy logged no PROVRES line"; OK=0; }
[ "$PV_NONE" = null ] || { echo "provider: unknown authority answered ${PV_NONE:-nothing} (expected null)"; OK=0; }
[ "$PV_SOE" = 0 ] || { echo "provider: StackOverflowError in the log:"; grep -B2 -A12 "StackOverflowError" $OUT/fresh-logcat.txt | head -30; OK=0; }
verdict provider $OK

# ---- fullrestore (info, 0.2.9): «بازگردانی کامل حساب». A new copy with the option on makes its
# keys (AES-GCM session key like Hark's, HMAC, EC, RSA) in Hamzad's software keystore and stores
# a value encrypted with them; it is backed up (encrypted, passphrase) and restored as ANOTHER
# new copy: empty data and an empty real-keystore namespace, like a reinstalled phone. The
# restored copy must decrypt the value (ksDec=ok) and find every key again (reuse:ok).
fr_step() { # fr_step <tag> <am args...> : FullRestoreSmokeActivity, waits for the probe or an error
  local tag=$1; shift
  adb logcat -c
  timeout 30 adb shell am start -n $HOST/.FullRestoreSmokeActivity --es pkg $PKG "$@" >/dev/null 2>&1
  for i in $(seq 1 48); do
    sleep 5
    timeout 30 adb logcat -d -s MCSMOKE:I | grep -qE "TARGET_STARTED|FRSMOKE DONE|FRSMOKE LAUNCH .*ok=(false|null)" && break
  done
  sleep 3
  timeout 90 adb logcat -d -v threadtime > $OUT/$tag-logcat.txt
  echo "---- MCSMOKE / KeystoreNs ($tag)"
  grep -E "MCSMOKE|KeystoreNs" $OUT/$tag-logcat.txt | sed 's/^.*\(MCSMOKE\|KeystoreNs\) *: //' | cut -c1-600 | head -60 || true
  grep -A25 "FATAL EXCEPTION" $OUT/$tag-logcat.txt | head -60 || true
}
phase "fullrestore (info)"
fr_step frprep --es step prepare
FR_SLOT=$(grep -oE "FRSMOKE PREPARED slot=[0-9]+" $OUT/frprep-logcat.txt | grep -oE "[0-9]+$" | head -1)
res "fullrestore (info) prepared slot=${FR_SLOT:-none} runs=$(probe_field frprep runs) ks=$(probe_field frprep ks) ksDec=$(probe_field frprep ksDec) ksx=$(probe_field frprep ksx) software-keys=$(grep -c 'in software' $OUT/frprep-logcat.txt)"
if [ -n "${FR_SLOT:-}" ]; then
  fr_step frrestore --es step restore --ei slot $FR_SLOT
  FR_TO=$(grep -oE "FRSMOKE RESTORED from=[0-9]+ to=[0-9]+" $OUT/frrestore-logcat.txt | grep -oE "[0-9]+$" | head -1)
  res "fullrestore (info) $(grep -oE 'FRSMOKE BACKUP.*' $OUT/frrestore-logcat.txt | head -1)"
  res "fullrestore (info) $(grep -oE 'FRSMOKE RESTORED.*' $OUT/frrestore-logcat.txt | head -1)"
  FR_KSX=$(probe_field frrestore ksx)
  res "fullrestore (info) restored copy slot=${FR_TO:-none} runs=$(probe_field frrestore runs) ks=$(probe_field frrestore ks) ksDec=$(probe_field frrestore ksDec) ksx=${FR_KSX:-none}"
  FR_OK=1
  [ -n "${FR_TO:-}" ] && [ "$FR_TO" != "$FR_SLOT" ] || FR_OK=0
  # (ks/ksDec of the main check are info here: its alias can be a legacy key shared since 0.2.x)
  [ "$(probe_field frrestore runs)" = 2 ] || FR_OK=0
  echo "$FR_KSX" | grep -q "aes:reuse:ok,hmac:reuse:ok,ec:reuse:ok,rsa:reuse:ok" || FR_OK=0
  res "fullrestore (info) backup -> restore as a new copy -> decrypt: $([ $FR_OK = 1 ] && echo PASS || echo FAIL)"
  # 0.2.10 (gate): the copy's own AccountManager account (added inside the copy by the probe)
  # is in the backup and comes back in the fresh copy the backup is restored to.
  AC_OK=1
  res "accountrestore before: acct=$(probe_field frprep acct) acctAdded=$(probe_field frprep acctAdded) acctPw=$(probe_field frprep acctPw) acctTok=$(probe_field frprep acctTok)"
  res "accountrestore after:  slot=${FR_TO:-none} acct=$(probe_field frrestore acct) acctPw=$(probe_field frrestore acctPw) acctTok=$(probe_field frrestore acctTok) $(grep -oE 'FRSMOKE BACKUP.*accounts=[a-z]+' $OUT/frrestore-logcat.txt | grep -oE 'accounts=[a-z]+' | head -1)"
  grep -oE "restore accounts .*" $OUT/frrestore-logcat.txt | head -3 | sed 's/^/accountrestore: /' | tee -a $OUT/result.txt
  # The prepare run's probe line can be lost when adb drops during that phase (API 35 CI runs on
  # cbf9a9e: "device offline" right after prepare, frprep probe fields empty although the restored
  # copy had the account). An EMPTY before-report is then accepted only because the checks below
  # still prove the add: the restored fresh copy must hold the account with its password and the
  # random token the prepare run wrote (acctTok=ok). A before-report with any other value fails.
  AC_BEFORE="$(probe_field frprep acct)"
  if [ -z "$AC_BEFORE" ]; then
    echo "accountrestore: prepare probe line not captured (adb drop); relying on the restored copy's token"
  elif [ "$AC_BEFORE" != "1:smoke@hamzad" ]; then
    echo "accountrestore: the probe could not add its account in the copy"; AC_OK=0
  fi
  [ -n "${FR_TO:-}" ] && [ "$FR_TO" != "$FR_SLOT" ] || { echo "accountrestore: not restored to a fresh copy"; AC_OK=0; }
  [ "$(probe_field frrestore acct)" = "1:smoke@hamzad" ] || { echo "accountrestore: account missing in the restored copy"; AC_OK=0; }
  [ "$(probe_field frrestore acctPw)" = ok ] || { echo "accountrestore: password not restored"; AC_OK=0; }
  [ "$(probe_field frrestore acctTok)" = ok ] || { echo "accountrestore: user data not restored"; AC_OK=0; }
  verdict accountrestore $AC_OK
else
  res "fullrestore (info) FAIL: no copy prepared"
  verdict accountrestore 0
fi
go_home; sleep 2

# ---- undorestore (info): «برگرداندن» of the data a REPLACE restore moved to restore-safety.
phase "undorestore (info)"
adb logcat -c
timeout 30 adb shell am start -n $HOST/.UndoRestoreSmokeActivity --es pkg $PKG >/dev/null 2>&1
for i in $(seq 1 48); do sleep 5; timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "URSMOKE DONE" && break; done
timeout 90 adb logcat -d -v threadtime > $OUT/undorestore-logcat.txt
grep -E "MCSMOKE|MultiCloneBackup" $OUT/undorestore-logcat.txt | sed 's/^.*\(MCSMOKE\|MultiCloneBackup\) *: //' | cut -c1-600 | head -40 || true
res "undorestore (info) $(grep -oE 'URSMOKE PREPARED.*' $OUT/undorestore-logcat.txt | head -1)"
res "undorestore (info) $(grep -oE 'URSMOKE ARGON2.*' $OUT/undorestore-logcat.txt | head -1)"
res "undorestore (info) $(grep -oE 'URSMOKE LISTED.*' $OUT/undorestore-logcat.txt | head -1)"
res "undorestore (info) $(grep -oE 'URSMOKE RESULT.*' $OUT/undorestore-logcat.txt | head -1)"
UR_V=$(grep -oE 'URSMOKE RESULT.* verdict=[A-Z]+' $OUT/undorestore-logcat.txt | grep -oE '[A-Z]+$' | head -1)
grep -q "URSMOKE DONE ok=false" $OUT/undorestore-logcat.txt && res "undorestore (info) error: $(grep -oE 'URSMOKE DONE.*' $OUT/undorestore-logcat.txt | head -1 | cut -c1-400)"
res "undorestore (info) create -> backup -> restore REPLACE -> undo -> original data back: ${UR_V:-FAIL}"
go_home; sleep 2

# ---- rename: «تغییر نام» on the old copy, its shortcut relabelled, the name survives a host
# restart and reinstall (upgrade), shows on the main screen; empty name = default again
names() { # names <tag> [am args...] : RenameSmokeActivity, waits for its NAMES line
  local tag=$1; shift
  adb logcat -c
  timeout 30 adb shell am start -n $HOST/.RenameSmokeActivity --es pkg $PKG "$@" >/dev/null 2>&1
  for i in $(seq 1 30); do sleep 2; timeout 30 adb logcat -d -s MCSMOKE:I | grep -qE "NAMES" && break; done
  timeout 90 adb logcat -d -v threadtime > $OUT/$tag-logcat.txt
  grep MCSMOKE $OUT/$tag-logcat.txt | sed 's/^.*MCSMOKE *: //'
}
# the ShortcutInfo block of our copy (its labels are printed on the lines after the id)
shortcut_dump() { timeout 60 adb shell dumpsys shortcut 2>/dev/null | tr -d '\r' | grep -A14 "ShortcutInfo {id=clone:$PKG" > $OUT/$1-shortcut.txt; grep -iE "id=|label" $OUT/$1-shortcut.txt | cut -c1-300; }
phase rename
RN=MCWork
OK=1
names rename --ez shortcut true --es name $RN
grep -qE "MCSMOKE.*NAMES .*$PKG@[0-9]+=\[$RN\]" $OUT/rename-logcat.txt || { echo "rename: list does not show $RN"; OK=0; }
shortcut_dump rename
grep -q "$RN" $OUT/rename-shortcut.txt || { echo "rename: shortcut label not updated"; OK=0; }
timeout 30 adb shell am force-stop $HOST
install_host apks/host.apk "$CUR_VER"
names renamekept
grep -qE "MCSMOKE.*NAMES .*$PKG@[0-9]+=\[$RN\]" $OUT/renamekept-logcat.txt || { echo "rename: name lost after restart/reinstall"; OK=0; }
timeout 60 adb shell am start -W -n $HOST/.MainActivity >/dev/null 2>&1; sleep 8
ui_dump $OUT/renamekept-ui.xml
grep -q "text=\"$RN\"" $OUT/renamekept-ui.xml || { echo "rename: main screen does not show $RN"; OK=0; }
# recents label of the renamed copy (info)
adb logcat -c
timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG >/dev/null 2>&1
for i in $(seq 1 24); do sleep 5; timeout 30 adb logcat -d -s MCSMOKE:I | grep -q TARGET_STARTED && break; done
sleep 2
timeout 60 adb shell dumpsys activity recents 2>/dev/null | tr -d '\r' > $OUT/rename-recents.txt
res "rename (info) recents label: $(grep -c "$RN" $OUT/rename-recents.txt) line(s) with $RN"
names renamereset --es name "''"
grep -qE "MCSMOKE.*NAMES .*$PKG@[0-9]+=\[$RN\]" $OUT/renamereset-logcat.txt && { echo "rename: empty name did not restore the default"; OK=0; }
grep -qE "MCSMOKE.*RENAMED .*to=\[MC Smoke " $OUT/renamereset-logcat.txt || { echo "rename: default name not back"; OK=0; }
shortcut_dump renamereset
grep -q "$RN" $OUT/renamereset-shortcut.txt && { echo "rename: shortcut still shows $RN"; OK=0; }
verdict rename $OK

# ---- io (0.2.10): what a copy saves to Download lands in the phone's real /sdcard/Download
# (0.2.5/0.2.6: Hamzad's private folder; 0.2.8: EISDIR). Local download source: a file served by
# python's http.server on the CI host, reached from the device at 127.0.0.1 via `adb reverse`.
phase io
IO_PORT=18765
IO_DIR=$OUT/io-src; mkdir -p $IO_DIR
python3 -c "import sys; open(sys.argv[1],'w').write(''.join('hamzad io smoke line %05d\n' % i for i in range(800)))" $IO_DIR/mcsmoke-src.txt
IO_BYTES=$(stat -c %s $IO_DIR/mcsmoke-src.txt)
python3 -m http.server $IO_PORT --bind 127.0.0.1 --directory $IO_DIR > $OUT/io-server.txt 2>&1 &
IO_SRV=$!
sleep 2
IO_REV=$(timeout 30 adb reverse tcp:$IO_PORT tcp:$IO_PORT 2>&1 | tr -d '\r')
IO_URL=http://127.0.0.1:$IO_PORT/mcsmoke-src.txt
echo "io source: $IO_URL ($IO_BYTES bytes) host check: $(curl -s -o /dev/null -w '%{http_code}' $IO_URL) adb reverse: ${IO_REV:-ok} [$(timeout 20 adb reverse --list 2>&1 | tr -d '\r' | tr '\n' ' ')]"
# a fresh copy process, so the probe starts IoProbe from onCreate (as in gms-smoke io_check)
timeout 30 adb shell am force-stop $HOST
adb logcat -c
timeout 30 adb shell am start -n $HOST/.SmokeActivity --es pkg $PKG --ez io true --es iourl "$IO_URL" >/dev/null 2>&1
for i in $(seq 1 40); do
  sleep 5
  timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "IO dm=" && break
done
sleep 2
timeout 90 adb logcat -d -v threadtime > $OUT/io-logcat.txt
timeout 30 adb shell ls -l /sdcard/Download/ 2>&1 | tr -d '\r' > $OUT/io-download-dir.txt || true
# Hamzad's private stand-in folder (where 0.2.5/0.2.6 put them; info only)
timeout 30 adb shell ls -l /sdcard/Android/data/$HOST/files/blackbox/storage/emulated/0/Download/ 2>&1 | tr -d '\r' > $OUT/io-private-dir.txt || true
kill $IO_SRV 2>/dev/null || true
timeout 20 adb reverse --remove tcp:$IO_PORT >/dev/null 2>&1 || true
echo "---- MCSMOKE (io)"; grep MCSMOKE $OUT/io-logcat.txt | grep -E "IO_MARK|SLOT|LAUNCH|TARGET_STARTED|IOFILE|IO dm=" | sed 's/^.*MCSMOKE *: //' | cut -c1-600 || true
grep -E "DownloadManager|DownloadProvider|Cleartext|MultiCloneShare|SecurityException|EISDIR" $OUT/io-logcat.txt | head -20 || true
echo "---- http server log"; cat $OUT/io-server.txt
echo "---- /sdcard/Download"; grep mcsmoke $OUT/io-download-dir.txt || echo "(no mcsmoke files)"
IO_OK=1
grep -q "MCSMOKE.*TARGET_STARTED" $OUT/io-logcat.txt || { echo "io: the copy did not start"; IO_OK=0; }
grep -q "MCSMOKE.*IO dm=" $OUT/io-logcat.txt || { echo "io: no IO line from the copy"; IO_OK=0; }
for M in DownloadManager HttpURLConnection MediaStore.txt MediaStore.pdf MediaStore.apk; do
  L=$(grep -oE "MCSMOKE.*IOFILE m=$M .*" $OUT/io-logcat.txt | tail -1 | sed 's/^.*IOFILE //')
  FN=$(echo "$L" | grep -oE " name=[^ ]+" | cut -d= -f2)
  CR=$(echo "$L" | grep -oE " res=[^ ]+" | cut -d= -f2-)
  SEEN=$(echo "$L" | grep -oE " seen=[^ ]+" | cut -d= -f2-)
  case $M in
    DownloadManager|HttpURLConnection) WANT=$IO_BYTES ;;
    *) WANT=$(printf 'hamzad %s' "$FN" | wc -c) ;;
  esac
  GOT=""; [ -n "$FN" ] && GOT=$(awk -v n="$FN" '$NF==n {print $5; exit}' $OUT/io-download-dir.txt)
  PRIV=no; [ -n "$FN" ] && grep -q "$FN" $OUT/io-private-dir.txt && PRIV=yes
  if [ -n "$FN" ] && [ -n "$GOT" ] && [ "$GOT" = "$WANT" ]; then
    res "io $M PASS path=/sdcard/Download/$FN bytes=$GOT (copy: res=$CR seen=$SEEN; in Hamzad's private folder: $PRIV)"
  else
    res "io $M FAIL path=/sdcard/Download/${FN:-?} bytes=${GOT:-missing} want=$WANT (copy: res=${CR:-none} seen=${SEEN:-none}; in Hamzad's private folder: $PRIV)"
    IO_OK=0
  fi
done
verdict io $IO_OK

# ---- copiesgrid (0.2.16, gate): «کلون‌های من» with more than 10 copies. 0.2.15 showed the right
# count in its header but laid out only one screen of cards (~10 on the owner's phone): its grid,
# a wrap_content RecyclerView, sat under a framework ScrollView. CopiesSmokeActivity adds copies of
# the probe until there are 14, opens the screen and logs how many card views exist and are laid
# out against the number of copies listed. Then the screen is swiped to its end through adb (like
# a finger), collecting the card titles seen on screen: every copy must be reachable. Screenshots
# (info): copies-many-top.png, copies-many-end.png (scrolled to the end).
phase copiesgrid
go_home; sleep 2
adb logcat -c
timeout 30 adb shell am start -n $HOST/.CopiesSmokeActivity --es pkg $PKG --ei ensure 14 >/dev/null 2>&1
for i in $(seq 1 72); do sleep 5; timeout 30 adb logcat -d -s MCSMOKE:I | grep -q "COPIES_GRID" && break; done
sleep 2
timeout 90 adb logcat -d -v threadtime > $OUT/copiesgrid-logcat.txt
echo "---- MCSMOKE (copiesgrid)"; grep MCSMOKE $OUT/copiesgrid-logcat.txt | grep -E "COPIES_" | sed 's/^.*MCSMOKE *: //' | cut -c1-400 || true
grep -A25 "FATAL EXCEPTION" $OUT/copiesgrid-logcat.txt | head -40 || true
CG=$(grep -oE "COPIES_GRID .*" $OUT/copiesgrid-logcat.txt | tail -1)
CG_CARDS=$(echo "$CG" | grep -oE "cards=[0-9-]+" | cut -d= -f2)
CG_LAID=$(echo "$CG" | grep -oE "laidOut=[0-9-]+" | cut -d= -f2)
CG_EXP=$(echo "$CG" | grep -oE "expected=[0-9-]+" | cut -d= -f2)
CG_DIR=$OUT/copiesgrid; mkdir -p $CG_DIR
cg_titles() { grep -oE 'text="[^"]*"[^>]*resource-id="[^"]*:id/title"' "$1" | sed -E 's/^text="([^"]*)".*/\1/'; }
ui_dump $CG_DIR/ui-0.xml; shot $SHOTS/copies-many-top.png
cg_titles $CG_DIR/ui-0.xml > $CG_DIR/seen.txt
CG_SWIPES=0
for k in $(seq 1 15); do
  timeout 20 adb shell input swipe 160 560 160 160 500; sleep 2
  ui_dump $CG_DIR/ui-$k.xml
  cg_titles $CG_DIR/ui-$k.xml >> $CG_DIR/seen.txt
  CG_SWIPES=$k
  # the end: the same cards on screen as before the swipe
  [ -n "$(cg_titles $CG_DIR/ui-$k.xml)" ] && [ "$(cg_titles $CG_DIR/ui-$k.xml)" = "$(cg_titles $CG_DIR/ui-$((k-1)).xml)" ] && break
done
shot $SHOTS/copies-many-end.png
CG_SEEN=$(sort -u $CG_DIR/seen.txt | grep -c .)
CG_LAST=$(cg_titles $CG_DIR/ui-$CG_SWIPES.xml | tail -2 | tr '\n' '|')
res "copiesgrid (info) cards=${CG_CARDS:-none} laidOut=${CG_LAID:-none} expected=${CG_EXP:-none} titles reached by swiping=$CG_SEEN swipes=$CG_SWIPES last on screen=[$CG_LAST]"
OK=1
[ -n "$CG_EXP" ] && [ "$CG_EXP" -gt 10 ] || { echo "copiesgrid: fewer than 11 copies listed (${CG_EXP:-none})"; OK=0; }
[ -n "$CG_CARDS" ] && [ "$CG_CARDS" = "$CG_EXP" ] || { echo "copiesgrid: ${CG_CARDS:-no} card views for ${CG_EXP:-?} copies"; OK=0; }
[ -n "$CG_LAID" ] && [ "$CG_LAID" = "$CG_EXP" ] || { echo "copiesgrid: ${CG_LAID:-no} cards laid out for ${CG_EXP:-?} copies"; OK=0; }
[ -n "$CG_EXP" ] && [ "$CG_SEEN" = "$CG_EXP" ] || { echo "copiesgrid: $CG_SEEN distinct cards reached by swiping, ${CG_EXP:-?} copies"; OK=0; }
timeout 20 adb shell input keyevent KEYCODE_BACK; sleep 2
go_home; sleep 2
verdict copiesgrid $OK

# 0.2.21 launchfg (owner, Samsung A26 / Android 17: "tapping a copy opens Hamzad itself"): the
# real user path. Main screen, tap the first card's «اجرا» (the one-time stability question is
# answered «بعداً», which launches), then the activity in front must be the copy's (the engine's
# proxy stub in a ":pN" process), not Hamzad's MainActivity. Twice: a cold start of the copy, then
# again while it runs (the second tap goes through the engine's "task to front" path).
# Loop 2 (74d2912, API 34 lost the emulator 3 of 3 right after an adb swipe on the freshly
# started main screen): no swipe gesture. On the 320x640 screen the first row of cards sits under
# the bottom navigation, so the debug build opens the main screen already scrolled to «کلون‌های من»
# (extra hz_scroll_copies, MainActivity, debug builds only); the tap itself is still a real
# `input tap` on an «اجرا» found by uiautomator above the navigation. Before the phase the emulator
# must be up and idle (adb, sys.boot_completed); if adb loses it, what the runner saw is saved
# (emulator-lost.txt) so an infrastructure loss can be told from a test failure.
phase launchfg
emu_lost_info() {  # emu_lost_info <where> : runner-side facts when adb cannot see the emulator
  {
    echo "---- $1 $(date -u +%FT%TZ)"
    adb devices 2>&1 | sed 's/^/adb: /'
    pgrep -fa "qemu-system|emulator" 2>/dev/null | cut -c1-200 | sed 's/^/proc: /' || echo "proc: no emulator process"
    free -m 2>/dev/null | sed 's/^/mem: /'
    sudo -n dmesg 2>/dev/null | grep -iE "oom|killed process|qemu|kvm" | tail -15 | sed 's/^/dmesg: /'
  } >> $OUT/emulator-lost.txt 2>&1
  tail -25 $OUT/emulator-lost.txt
}
emu_settle() {  # emu_settle <where> : 0 when the emulator answers adb and has booted
  local i b
  timeout 150 adb wait-for-device >/dev/null 2>&1
  for i in $(seq 1 30); do
    b=$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
    [ "$b" = 1 ] && break
    sleep 2
  done
  if [ "$b" != 1 ]; then echo "launchfg: emulator not reachable before $1"; emu_lost_info "$1"; return 1; fi
  timeout 20 adb shell "cat /proc/meminfo | head -3; cat /proc/loadavg" 2>/dev/null | tr -d '\r' | tr '\n' ' ' | sed "s/^/launchfg health ($1): /"; echo
  return 0
}
tap_run_visible() {  # tap_run_visible <ui.xml> : taps the first «اجرا» (id/run) that ends above id/bottom_nav
  local navtop b
  navtop=$(grep -oE 'resource-id="[^"]*:id/bottom_nav"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' "$1" | head -1 | grep -oE '[0-9]+' | tail -3 | head -1)
  [ -n "$navtop" ] || navtop=99999
  b=$(grep -oE 'resource-id="[^"]*:id/run"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' "$1" | grep -oE 'bounds=.*' | grep -oE '[0-9]+' | paste - - - - | awk -v t=$navtop '$4 <= t {print; exit}')
  [ -n "$b" ] || return 1
  set -- $b
  echo "launchfg: tap «اجرا» at $(( ($1 + $3) / 2 )),$(( ($2 + $4) / 2 )) (nav top $navtop)"
  timeout 20 adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
OK=1
sleep 5
for LF in 1 2; do
  emu_settle "launchfg $LF" || { OK=0; continue; }
  go_home; sleep 3
  [ $LF = 1 ] && { timeout 20 adb shell am force-stop $HOST >/dev/null 2>&1; sleep 3; }
  timeout 60 adb shell am start -W -n $HOST/.MainActivity --ez hz_scroll_copies true >/dev/null 2>&1; sleep 12
  ui_dump $SHOTS/launchfg-$LF-main-ui.xml
  # the screen may still be settling after a cold start: look once more before giving up
  if ! grep -q 'id/run"' $SHOTS/launchfg-$LF-main-ui.xml; then sleep 8; ui_dump $SHOTS/launchfg-$LF-main-ui.xml; fi
  shot $SHOTS/launchfg-$LF-main.png
  if ! tap_run_visible $SHOTS/launchfg-$LF-main-ui.xml; then
    echo "launchfg $LF: no «اجرا» above the bottom navigation on the main screen"; OK=0
    timeout 10 adb get-state >/dev/null 2>&1 || emu_lost_info "launchfg $LF main screen"
    continue
  fi
  sleep 4
  ui_dump $SHOTS/launchfg-$LF-after-tap-ui.xml
  # the stability question (first «اجرا» only): «بعداً» launches the copy
  if grep -q 'resource-id="android:id/button2"' $SHOTS/launchfg-$LF-after-tap-ui.xml && grep -q "$HOST" $SHOTS/launchfg-$LF-after-tap-ui.xml; then
    tap_id $SHOTS/launchfg-$LF-after-tap-ui.xml button2; sleep 4
  fi
  # up to ~60 s for a cold engine + copy start; stops as soon as the copy is in front
  FG=
  for W in $(seq 1 15); do
    sleep 4
    timeout 60 adb shell dumpsys activity activities 2>/dev/null | tr -d '\r' > $OUT/launchfg-$LF-activities.txt
    FG=$(grep -E "topResumedActivity|mResumedActivity|ResumedActivity:" $OUT/launchfg-$LF-activities.txt | head -1 | grep -oE "[a-zA-Z0-9_.]+/[a-zA-Z0-9_.$]+" | head -1)
    case "$FG" in *proxy.*) break ;; esac
  done
  sleep 3
  shot $SHOTS/launchfg-$LF.png
  timeout 90 adb logcat -d -v threadtime > $OUT/launchfg-$LF-logcat.txt
  WATCH=$(grep -oE "launch watch [^ ]+: verdict=[A-Z_]+" $OUT/launchfg-$LF-logcat.txt | tail -1)
  FALLBACK=$(grep -c "proxy fallback:" $OUT/launchfg-$LF-logcat.txt)
  res "launchfg $LF foreground=${FG:-none} watch=[${WATCH:-none}] proxyFallbacks=$FALLBACK"
  case "$FG" in
    *proxy.ProxyActivity*|*proxy.TransparentProxyActivity*) ;;
    *) echo "launchfg $LF: the activity in front is not the copy's (${FG:-none})"; OK=0 ;;
  esac
  echo "$FG" | grep -q "MainActivity" && { echo "launchfg $LF: Hamzad's main screen is in front after «اجرا»"; OK=0; }
done
go_home; sleep 2
verdict launchfg $OK

# 0.2.20 (info): automatic problem reports waiting on the phone (debug builds save them but never
# send: no token). The host was restarted many times above, so its exit history was read.
timeout 60 adb shell am start -W -n $HOST/.MainActivity >/dev/null 2>&1; sleep 8; go_home; sleep 2
: > $OUT/problem-reports.txt
for F in $(timeout 20 adb shell run-as $HOST ls files/crash-reports 2>/dev/null | tr -d '\r' | grep -E '^[0-9a-f]{12}[.]txt$'); do
  timeout 20 adb exec-out run-as $HOST cat files/crash-reports/$F 2>/dev/null | sed -n 's/^kind=//p;s/^subject=//p;s/^count=//p' | tr '\n' '|' >> $OUT/problem-reports.txt
  echo >> $OUT/problem-reports.txt
done
res "problem-reports (info) pending=$(grep -c . $OUT/problem-reports.txt) kinds=$(cut -d'|' -f2 $OUT/problem-reports.txt | sort | uniq -c | tr -s ' ' | tr '\n' ';')"
head -20 $OUT/problem-reports.txt | sed 's/^/  report: /'

# ---- deletereclone (0.2.22, gate): delete one copy -> others remain listed -> clone same app again
phase deletereclone
adb logcat -c >/dev/null 2>&1 || true
timeout 30 adb shell am start -n $HOST/.CopiesSmokeActivity --es pkg $PKG --ez deletereclone true >/dev/null 2>&1
for i in $(seq 1 36); do
  timeout 90 adb logcat -d -v threadtime > $OUT/deletereclone-logcat.txt 2>/dev/null || true
  grep -q "DELETE_RECLONE" $OUT/deletereclone-logcat.txt && break
  sleep 5
done
echo "---- MCSMOKE (deletereclone)"; grep MCSMOKE $OUT/deletereclone-logcat.txt | grep -E "DELETE_RECLONE" | sed 's/^.*MCSMOKE *: //' | cut -c1-400 || true
OK=1
grep -q "DELETE_RECLONE ok=true" $OUT/deletereclone-logcat.txt || { echo "deletereclone failed"; OK=0; }
verdict deletereclone $OK

# ---- organize (0.2.23, gate): «مدیریت کلون‌ها» on the real home grid. OrganizeSmokeActivity
# (debug only) opens the main screen and, once its grid is stable, runs one step there; the finger
# is MotionEvents dispatched to the grid inside the app (no adb gesture: API 34 emulators were lost
# at adb swipes in 0.2.21). Persistence: the grid (shown and stored) read before `am force-stop`
# must be the same after the app is started again.
phase organize
org_step() {  # org_step <step> <marker> : runs one step, waits for its MCSMOKE line
  adb logcat -c >/dev/null 2>&1 || true
  timeout 30 adb shell am start -n $HOST/.OrganizeSmokeActivity --es step $1 >/dev/null 2>&1
  for i in $(seq 1 40); do
    sleep 3
    timeout 60 adb logcat -d -v threadtime > $OUT/organize-$1-logcat.txt 2>/dev/null || true
    grep -q "MCSMOKE.*$2" $OUT/organize-$1-logcat.txt && break
  done
  grep -oE "$2 .*" $OUT/organize-$1-logcat.txt | tail -1 | cut -c1-1500 | tee $OUT/organize-$1.txt
  grep -A25 "FATAL EXCEPTION" $OUT/organize-$1-logcat.txt | head -40 || true
  grep -E "HamzadHome" $OUT/organize-$1-logcat.txt | sed 's/^.*HamzadHome *: //' | cut -c1-400 | tail -8 || true
}
org_ok() { grep -q "ok=true" $OUT/organize-$1.txt; }
org_grid() { grep -oE "cells=[0-9]+ ids=\[[^]]*\] stored=\[[^]]*\] folders=\[[^]]*\]" $OUT/organize-$1.txt; }
OK=1
go_home; sleep 2
org_step reset ORGANIZE_HOME
grep -qE "cells=([6-9]|[1-9][0-9])" $OUT/organize-reset.txt || { echo "organize: fewer than 6 cards on the main screen"; OK=0; }
org_step drag ORGANIZE_DRAG;       org_ok drag  || { echo "organize: drag reorder failed"; OK=0; }
shot $SHOTS/organize-after-drag.png
org_step merge ORGANIZE_MERGE;     org_ok merge || { echo "organize: dropping a copy on another did not make a folder"; OK=0; }
shot $SHOTS/organize-after-merge.png
org_step movefolder ORGANIZE_MOVE; org_ok movefolder || { echo "organize: «انتقال به پوشه» from the sheet failed"; OK=0; }
org_step dump ORGANIZE_HOME
BEFORE=$(org_grid dump)
timeout 30 adb shell am force-stop $HOST >/dev/null 2>&1; sleep 3
org_step dump ORGANIZE_HOME
AFTER=$(org_grid dump)
shot $SHOTS/organize-after-restart.png
res "organize (info) before restart: ${BEFORE:-none}"
res "organize (info) after restart:  ${AFTER:-none}"
{ [ -n "$BEFORE" ] && [ "$BEFORE" = "$AFTER" ]; } || { echo "organize: order/folders not the same after force-stop + relaunch"; OK=0; }
echo "$AFTER" | grep -q "folders=\[f" || { echo "organize: no folder after relaunch"; OK=0; }
timeout 20 adb exec-out run-as $HOST cat shared_prefs/hamzad_home_layout.xml 2>/dev/null | head -c 1500 > $OUT/organize-prefs.xml || true
org_step deletefolder ORGANIZE_DELFOLDER; org_ok deletefolder || { echo "organize: «حذف پوشه» lost or kept copies"; OK=0; }
res "organize (info) drag=[$(cut -c1-300 $OUT/organize-drag.txt)] merge=[$(cut -c1-300 $OUT/organize-merge.txt)] move=[$(cut -c1-300 $OUT/organize-movefolder.txt)] delfolder=[$(cut -c1-300 $OUT/organize-deletefolder.txt)]"
go_home; sleep 2
verdict organize $OK

# ---- clean install of the current host
timeout 120 adb uninstall $HOST >/dev/null 2>&1 || true
install_host apks/host.apk "$CUR_VER"
run_phase clean
OK=$PHASE_OK
grep -qE "MCSMOKE.*ADD created=\[[0-9]" $OUT/clean-logcat.txt || { echo "no copy created"; OK=0; }
[ "$(probe_field clean runs)" = 1 ] || { echo "clean install copy has stale data (runs=$(probe_field clean runs), expected 1)"; OK=0; }
gms_seen clean; [ $GMS_OK = 1 ] || { echo "clean copy does not see Google Play services"; OK=0; }
verdict clean $OK

res "(info) adb commands run again after the emulator was unreachable: $(grep -c . $ADB_RETRY_LOG)"
[ "$LOOP_GUARD" = 1 ] && loop_summary | tee -a $OUT/result.txt
echo "======== results (API $SDK)"; cat $OUT/result.txt
grep -E " FAIL( |$)" $OUT/result.txt | while IFS= read -r line; do echo "::error title=Smoke API $SDK::$line"; done || true
[ $RESULT = 0 ] && echo "SMOKE PASS" || echo "SMOKE FAIL"
exit $RESULT
