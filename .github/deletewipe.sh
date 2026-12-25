#!/usr/bin/env bash
# 0.2.22 delete-data-wipe smoke (.github/workflows/delete-wipe.yml; not part of the release gate yet).
# Question (owner): after «حذف» of a copy, is the copy's login/private data really gone, and does
# the deleted copy stay gone (no comeback after restart, no «نیاز به بازیابی»)?
# The probe app inside a copy keeps a fake signed-in mail login (LoginProbe: prefs + SQLite + file)
# and its own AccountManager account (AccountProbe: smoke@hamzad + password).
#   P  prepare : copies in slots 0 and 1, login + account created in both          (setup)
#   A  delete  : delete slot 0 (another copy of the app remains): data dirs, login files,
#                quarantine and journals gone; slot 0 not listed live / on disk     (gate)
#   B  restart : force-stop Hamzad, start again: slot 0 still absent, not «نیاز به بازیابی» (gate)
#   C  reclone : clone the app again -> slot 0; the new copy starts empty: runs=1,
#                login none, NO AccountManager account                              (gate)
#   D  unloaded: phone app uninstalled (copy not loadable) -> copy in slot 1 kept with data;
#                phone app back -> copy loads on the FIRST launch, same login token, account (gate)
#   D2 upgrade : phone app updated to versionCode 2 while Hamzad runs -> first launch works     (gate)
#   D3 downgrade: back to versionCode 1 (install -r -d), cold engine -> first launch works       (gate)
#   D4 hot reinstall: uninstall + install while Hamzad runs -> first launch works               (gate)
#   «کلون‌های حذف‌شده» (fix/delete-restore): A/B also check the deleted copy is in the trash;
#   F  restore : the old slot-0 copy restored while slot 0 has the new clean copy -> lands in the
#                free slot 2 with its login token, account and password; slot 0 untouched   (gate)
#   G  killdel1: Hamzad killed right after the trash entry is written (BEFORE the account step)
#                while deleting slot 2: restart finishes it, account gone, re-clone clean   (gate)
#   H  killres : Hamzad killed mid-restore (after the data is moved back, before accounts):
#                restart finishes it into slot 3 with data + account + password             (gate)
#   I  purge   : «حذف دائمی» of every trash entry: trash folders gone, account only where a
#                live copy has one                                                          (gate)
#   E  killdel : slot 0 deleted again, then the LAST copy (slot 1, 20000 extra files so cleanup is
#                slow) is deleted and Hamzad is killed once the delete is committed and the
#                cleanup is running: after restart the copy must stay deleted, quarantine/journal
#                cleaned, data gone; a re-clone starts empty                              (gate)
set -u
OUT=smoke-out; mkdir -p $OUT
. "$(dirname "$0")/adb-retry.sh"
export ADB_RETRY_LOG=$OUT/adb-retries.txt; : > $ADB_RETRY_LOG
adb_retry_install "${RUNNER_TEMP:-/tmp}/adb-retry-bin"
PKG=com.velora.mcsmoke
HOST=com.velora.multiclone
RESULT=0
adb wait-for-device
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); echo "API $SDK" | tee $OUT/result.txt
adb logcat -G 16M || true
adb install -r apks/probe.apk 2>&1 | tail -1
adb install -r apks/host.apk 2>&1 | tail -1
# whole run's logcat (each step clears the buffer; this stream keeps everything for a failed case)
( timeout 3300 adb logcat -v threadtime > $OUT/all-logcat.txt 2>/dev/null & )

res() { echo "$*" | tee -a $OUT/result.txt; }
verdict() { if [ "$2" = 1 ]; then res "CASE $1 PASS"; else res "CASE $1 FAIL"; RESULT=1; fi; }
LINE=""
# dw <step> [extra am args...] : runs one DeleteWipeSmokeActivity step, LINE = its DWSMOKE line
dw() {
  local step=$1; shift
  adb logcat -c >/dev/null 2>&1 || true
  timeout 30 adb shell am start -f 0x18000000 -n $HOST/.DeleteWipeSmokeActivity --es pkg $PKG --es step $step "$@" >/dev/null 2>&1
  LINE=""
  for i in $(seq 1 40); do
    LINE=$(timeout 30 adb logcat -d -s MCSMOKE:I 2>/dev/null | grep "DWSMOKE step=$step" | tail -1 | sed 's/^.*DWSMOKE /DWSMOKE /')
    [ -n "$LINE" ] && break
    sleep 3
  done
  res "  $LINE"
}
# dwkill <step> <killAt> [extra am args...]: runs a step that kills Hamzad at <killAt>; waits for the death
dwkill() {
  local step=$1 at=$2; shift 2
  adb logcat -c >/dev/null 2>&1 || true
  timeout 30 adb shell am start -f 0x18000000 -n $HOST/.DeleteWipeSmokeActivity --es pkg $PKG --es step $step --es killAt $at --es run "kill-$(date +%s%N)" "$@" >/dev/null 2>&1
  local dead=0
  for i in $(seq 1 40); do
    sleep 2
    if timeout 30 adb logcat -d -s HamzadTrash:W 2>/dev/null | grep -q "debug kill at $at"; then
      if [ -z "$(timeout 20 adb shell pidof $HOST | tr -d '\r')" ]; then dead=1; break; fi
      # Android may start Hamzad again at once for the activity on top (its relaunched intent is
      # ignored, see DeleteWipeSmokeActivity), so pidof is not empty: the system's death line counts
      if timeout 30 adb logcat -d 2>/dev/null | grep -qE "Process $HOST \(pid [0-9]+\) has died"; then dead=1; break; fi
    fi
  done
  res "  killed at $at: $dead ($(timeout 30 adb logcat -d -s HamzadTrash:I 2>/dev/null | grep -oE 'step [a-z:-]+' | tr '\n' ' '))"
  timeout 30 adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  KILLED=$dead
}
# caselog <case> : saves the logcat of a failed first launch
caselog() {
  timeout 90 adb logcat -d -v threadtime > $OUT/case$1-logcat.txt 2>/dev/null || true
  res "  $1: log of the failed first launch (case$1-logcat.txt):"
  grep -E "MultiCloneEngine|HamzadTrash|CrashLog|launchApk|launch returned|launch activity|refreshPackage|reloaded|BActivityManager|BPackageManager|PackageManagerService|mcsmoke|AndroidRuntime|FATAL|ActivityTaskManager: START|BlackBox" $OUT/case$1-logcat.txt | grep -v "MCSMOKE" | tail -40 | sed 's/^/    /' | tee -a $OUT/result.txt
}
PROBE=""
# probe_wait : waits for the copy's probe line (TARGET_STARTED ... login=... acct=...)
probe_wait() {
  PROBE=""
  for i in $(seq 1 30); do
    PROBE=$(timeout 30 adb logcat -d -s MCSMOKE:I 2>/dev/null | grep "TARGET_STARTED" | tail -1)
    [ -n "$PROBE" ] && break
    sleep 3
  done
  res "  probe: $(echo "$PROBE" | grep -oE '(runs|loginAdded|login|acctAdded|acct|acctPw|acctTok)=[^ ]*' | tr '\n' ' ')"
}
kv() { echo "$1" | grep -oE "(^| )$2=[^ ]*" | head -1 | sed "s/^ *$2=//"; }
stop_all() { timeout 30 adb shell am force-stop $HOST >/dev/null 2>&1; timeout 30 adb shell am force-stop $PKG >/dev/null 2>&1; sleep 3; }
ondisk() { timeout 60 adb shell "run-as $HOST sh -c 'find blackbox -name \".blackbox-uninstall-*\" -maxdepth 6 2>/dev/null; ls blackbox/system/uninstall-transactions 2>/dev/null'" | tr -d '\r' | sed 's/^/    disk: /' | tee -a $OUT/result.txt; }

# ---- P
echo "======== P prepare"
dw prepare; probe_wait
P0=$(kv "$PROBE" login); A0=$(kv "$PROBE" acct)
TOK0=$(echo "$P0" | sed -n 's/^prefs:\([0-9a-f]*\),.*/\1/p')
dw launch --ei slot 1; probe_wait
P1=$(kv "$PROBE" login); A1=$(kv "$PROBE" acct)
TOK1=$(echo "$P1" | sed -n 's/^prefs:\([0-9a-f]*\),.*/\1/p')
dw state --ei slot 0
OK=1
case "$P0" in prefs:none*|""|*ERR*) OK=0;; esac
case "$P1" in prefs:none*|""|*ERR*) OK=0;; esac
[ "${A0%%:*}" = 1 ] && [ "${A1%%:*}" = 1 ] || { res "  account not created in both copies (acct=$A0 / $A1)"; OK=0; }
[ "$(kv "$LINE" session)" = true ] || OK=0
verdict P-prepare $OK
[ $OK = 1 ] || { res "setup failed, nothing else is meaningful"; timeout 90 adb logcat -d -v threadtime > $OUT/final-logcat.txt 2>/dev/null; grep -E "MCSMOKE|DeleteWipe|AndroidRuntime|ActivityTaskManager: START" $OUT/final-logcat.txt | tail -40; exit 1; }
ACCT_BEFORE=$(kv "$LINE" acctNames)

# ---- A
echo "======== A delete slot 0 (slot 1 remains)"
stop_all
dw delete --ei slot 0
OK=1
for k in ce de ext session prefs db; do [ "$(kv "$LINE" $k)" = false ] || { res "  A: $k still there"; OK=0; }; done
[ "$(kv "$LINE" deleted)" = true ] || OK=0
[ "$(kv "$LINE" quarantine)" = 0 ] || { res "  A: quarantine left: $(kv "$LINE" quarantine)"; OK=0; }
[ "$(kv "$LINE" journals)" = 0 ] || { res "  A: journal left"; OK=0; }
[ "$(kv "$LINE" view)" = absent ] || { res "  A: deleted copy shown as $(kv "$LINE" view)"; OK=0; }
ACCT_AFTER=$(kv "$LINE" acctNames)
res "  A: account name in accounts.conf: before=$ACCT_BEFORE after delete=$ACCT_AFTER (2 copies had it)"
ondisk
verdict A-delete-wipes-files $OK

# ---- B
echo "======== B restart"
stop_all
dw state --ei slot 0
OK=1
[ "$(kv "$LINE" view)" = absent ] || { res "  B: deleted copy back as $(kv "$LINE" view)"; OK=0; }
echo "$(kv "$LINE" live) $(kv "$LINE" disk)" | grep -qE '\[0[],]' && { res "  B: slot 0 listed again"; OK=0; }
[ "$(kv "$LINE" ce)" = false ] || OK=0
[ "$(kv "$LINE" trash)" = "[0]" ] || { res "  B: deleted copy not in «کلون‌های حذف‌شده» (trash=$(kv "$LINE" trash))"; OK=0; }
verdict B-restart-stays-deleted-and-in-trash $OK

# ---- C
echo "======== C re-clone into slot 0"
dw reclone
OK=1
[ "$(kv "$LINE" created)" = "[0]" ] || { res "  C: re-clone did not reuse slot 0"; OK=0; }
dw launch --ei slot 0; probe_wait
[ "$(kv "$PROBE" runs)" = 1 ] || { res "  C: runs=$(kv "$PROBE" runs) (old data?)"; OK=0; }
[ "$(kv "$PROBE" login)" = "prefs:none,db:none,file:none" ] || { res "  C: OLD LOGIN visible in the new copy"; OK=0; }
CA=$(kv "$PROBE" acct)
if [ "${CA%%:*}" != 0 ]; then res "  C: OLD ACCOUNTMANAGER ACCOUNT visible in the new copy: acct=$CA acctPw=$(kv "$PROBE" acctPw)"; OK=0; fi
verdict C-reclone-starts-empty $OK


# ---- F
echo "======== F restore the old slot-0 copy (slot 0 now has the new clean copy)"
stop_all
dw trash
res "  trash before restore: $(kv "$LINE" entries)"
dw restore --ei slot 0
OK=1
[ "$(kv "$LINE" restored)" = 2 ] || { res "  F: restored into $(kv "$LINE" restored), expected free slot 2 (error=$(kv "$LINE" error))"; OK=0; }
[ "$(kv "$LINE" view)" = active ] || { res "  F: restored copy shown as $(kv "$LINE" view)"; OK=0; }
[ "$(kv "$LINE" trash)" = "[]" ] || { res "  F: trash still lists $(kv "$LINE" trash)"; OK=0; }
dw launch --ei slot 2; probe_wait
T=$(kv "$PROBE" login | sed -n 's/^prefs:\([0-9a-f]*\),.*/\1/p')
[ -n "$T" ] && [ "$T" = "$TOK0" ] || { res "  F: login token not back ($TOK0 -> $T)"; OK=0; }
FA=$(kv "$PROBE" acct); [ "${FA%%:*}" = 1 ] || { res "  F: account not back (acct=$FA)"; OK=0; }
[ "$(kv "$PROBE" acctPw)" = ok ] || { res "  F: password not back (acctPw=$(kv "$PROBE" acctPw))"; OK=0; }
stop_all
dw launch --ei slot 0; probe_wait
[ "$(kv "$PROBE" login)" = "prefs:none,db:none,file:none" ] || { res "  F: the new copy in slot 0 was overwritten"; OK=0; }
F0=$(kv "$PROBE" acct); [ "${F0%%:*}" = 0 ] || { res "  F: slot 0 got an account (acct=$F0)"; OK=0; }
verdict F-restore-into-free-slot $OK

# ---- G
echo "======== G kill Hamzad right after the trash entry (before the account step) while deleting slot 2"
stop_all
dw state --ei slot 2; NB=$(kv "$LINE" acctNames)
dwkill delete delete:entry --ei slot 2
OK=1
[ "$KILLED" = 1 ] || { res "  G: kill point not reached"; OK=0; }
dw state --ei slot 2
[ "$(kv "$LINE" view)" = absent ] || { res "  G: copy shown as $(kv "$LINE" view) after restart"; OK=0; }
echo "$(kv "$LINE" trash)" | grep -qE '(\[|,)2(\]|,)' || { res "  G: not in the trash: $(kv "$LINE" trash)"; OK=0; }
[ "$(kv "$LINE" hidden)" = 0 ] || { res "  G: delete still pending after restart"; OK=0; }
for k in ce session prefs db; do [ "$(kv "$LINE" $k)" = false ] || { res "  G: $k still there"; OK=0; }; done
NA=$(kv "$LINE" acctNames); res "  G: account names in accounts.conf before=$NB after=$NA"
[ "$NA" -lt "$NB" ] 2>/dev/null || { res "  G: account of slot 2 not removed"; OK=0; }
dw reclone
[ "$(kv "$LINE" created)" = "[2]" ] || { res "  G: re-clone did not reuse slot 2 ($(kv "$LINE" created))"; OK=0; }
dw launch --ei slot 2; probe_wait
[ "$(kv "$PROBE" login)" = "prefs:none,db:none,file:none" ] || { res "  G: old login in the re-cloned copy"; OK=0; }
GA=$(kv "$PROBE" acct); [ "${GA%%:*}" = 0 ] || { res "  G: OLD ACCOUNT in the re-cloned copy: acct=$GA"; OK=0; }
verdict G-kill-before-account-step $OK

# ---- H
echo "======== H kill Hamzad mid-restore (data moved back, accounts not yet)"
stop_all
dwkill restore restore:moved --ei slot 2
OK=1
[ "$KILLED" = 1 ] || { res "  H: kill point not reached"; OK=0; }
dw state --ei slot 3
[ "$(kv "$LINE" view)" = active ] || { res "  H: slot 3 shown as $(kv "$LINE" view) after restart"; OK=0; }
echo "$(kv "$LINE" trash)" | grep -qE '(\[|,)2(\]|,)' && { res "  H: entry still in the trash: $(kv "$LINE" trash)"; OK=0; }
dw launch --ei slot 3; probe_wait
T=$(kv "$PROBE" login | sed -n 's/^prefs:\([0-9a-f]*\),.*/\1/p')
[ -n "$T" ] && [ "$T" = "$TOK0" ] || { res "  H: login token not back ($TOK0 -> $T)"; OK=0; }
HA=$(kv "$PROBE" acct); [ "${HA%%:*}" = 1 ] || { res "  H: account not back (acct=$HA)"; OK=0; }
[ "$(kv "$PROBE" acctPw)" = ok ] || { res "  H: password not back (acctPw=$(kv "$PROBE" acctPw))"; OK=0; }
stop_all
dw launch --ei slot 2; probe_wait
[ "$(kv "$PROBE" login)" = "prefs:none,db:none,file:none" ] || { res "  H: the clean copy in slot 2 was overwritten"; OK=0; }
verdict H-kill-mid-restore $OK

# ---- I
echo "======== I permanent delete"
stop_all
dw delete --ei slot 3
dw delete --ei slot 2
dw trash; res "  trash: $(kv "$LINE" entries)"
dw purgeall --ei slot 3
OK=1
[ "$(kv "$LINE" trash)" = "[]" ] || { res "  I: trash still lists $(kv "$LINE" trash)"; OK=0; }
[ "$(kv "$LINE" trashDirs)" = 0 ] || { res "  I: $(kv "$LINE" trashDirs) trash folders of the app left on disk"; OK=0; }
[ "$(kv "$LINE" acctNames)" = 1 ] || { res "  I: account names in accounts.conf: $(kv "$LINE" acctNames) (expected 1: slot 1 only)"; OK=0; }
echo "$(kv "$LINE" live)" | grep -qE '^\[0, ?1\]$|^\[0,1\]$' || res "  I: live slots now $(kv "$LINE" live)"
verdict I-permanent-delete $OK

# ---- D
echo "======== D unloaded copy keeps its data (phone app removed, then back)"
stop_all
adb uninstall $PKG 2>&1 | tail -1
sleep 3; stop_all
dw state --ei slot 1
OK=1
DV=$(kv "$LINE" view); res "  D: with the phone app gone slot 1 is shown as: $DV"
[ "$DV" = absent ] && { res "  D: copy vanished from the list"; OK=0; }
[ "$(kv "$LINE" session)" = true ] || { res "  D: copy data gone while unloaded"; OK=0; }
adb install -r apks/probe.apk 2>&1 | tail -1
sleep 3; stop_all
dw state --ei slot 1
[ "$(kv "$LINE" view)" = active ] || { res "  D: not active after the app is back: $(kv "$LINE" view)"; OK=0; }
dw launch --ei slot 1
D1=$(kv "$LINE" ok); res "  D: first launch after the phone app came back: ok=$D1"
probe_wait
# fix/reinstall-launch: the FIRST launch must work (it used to fail: "No launch activity found")
[ "$D1" = true ] && [ -n "$PROBE" ] || { res "  D: FIRST launch after reinstall failed"; OK=0; caselog D; }
T2=$(kv "$PROBE" login | sed -n 's/^prefs:\([0-9a-f]*\),.*/\1/p')
[ -n "$T2" ] && [ "$T2" = "$TOK1" ] || { res "  D: login token changed/lost ($TOK1 -> $T2)"; OK=0; }
DA=$(kv "$PROBE" acct); [ "${DA%%:*}" = 1 ] || { res "  D: account lost (acct=$DA)"; OK=0; }
verdict D-unloaded-keeps-data-first-launch $OK

# ---- D2 / D3 / D4: phone app upgraded / downgraded / reinstalled under its copy
# d_launch_first <case> : launches slot 1 once; the first launch must start the copy with its data
d_launch_first() {
  dw launch --ei slot 1
  local ok1=$(kv "$LINE" ok); res "  $1: first launch: ok=$ok1"
  probe_wait
  [ "$ok1" = true ] && [ -n "$PROBE" ] || { res "  $1: FIRST launch failed"; OK=0; caselog $1; }
  local t=$(kv "$PROBE" login | sed -n 's/^prefs:\([0-9a-f]*\),.*/\1/p')
  [ -n "$t" ] && [ "$t" = "$TOK1" ] || { res "  $1: login token changed/lost ($TOK1 -> $t)"; OK=0; }
  local a=$(kv "$PROBE" acct); [ "${a%%:*}" = 1 ] || { res "  $1: account lost (acct=$a)"; OK=0; }
}
echo "======== D2 phone app UPGRADED (versionCode 1 -> 2) while Hamzad runs; launch right away"
OK=1
if [ ! -f apks/probe-v2.apk ]; then res "  D2: apks/probe-v2.apk missing"; OK=0; else
  stop_all
  dw state --ei slot 1
  adb install -r apks/probe-v2.apk 2>&1 | tail -1
  res "  D2: phone app versionCode now $(timeout 30 adb shell dumpsys package $PKG | grep -m1 -oE 'versionCode=[0-9]+')"
  d_launch_first D2
fi
verdict D2-upgrade-first-launch $OK

echo "======== D3 phone app DOWNGRADED (2 -> 1), Hamzad restarted (cold engine); launch right away"
OK=1
stop_all
adb install -r -d apks/probe.apk 2>&1 | tail -1
res "  D3: phone app versionCode now $(timeout 30 adb shell dumpsys package $PKG | grep -m1 -oE 'versionCode=[0-9]+')"
sleep 2; stop_all
d_launch_first D3
verdict D3-downgrade-first-launch $OK

echo "======== D4 phone app uninstalled and installed again while Hamzad runs; launch right away"
OK=1
stop_all
dw state --ei slot 1
adb uninstall $PKG 2>&1 | tail -1
sleep 2
adb install -r apks/probe.apk 2>&1 | tail -1
d_launch_first D4
verdict D4-hot-reinstall-first-launch $OK

# ---- E
echo "======== E kill Hamzad after the delete commit, during cleanup (last copy)"
stop_all
dw delete --ei slot 0
dw bloat --ei slot 1 --ei files 20000
stop_all
adb logcat -c >/dev/null 2>&1 || true
# on the device: wait for the committed journal, then kill every Hamzad process at once
timeout 200 adb shell "run-as $HOST sh -c 'i=0; while [ \$i -lt 400000 ]; do if ls blackbox/system/uninstall-transactions/*.committed.journal >/dev/null 2>&1; then for p in \$(pidof $HOST:black) \$(pidof $HOST); do kill -9 \$p; done; echo SEEN_COMMIT; exit 0; fi; i=\$((i+1)); done; echo NO_COMMIT'; am force-stop $HOST" > $OUT/killdel-watch.txt 2>&1 &
WP=$!
sleep 1
timeout 30 adb shell am start -f 0x18000000 -n $HOST/.DeleteWipeSmokeActivity --es pkg $PKG --es step delete --ei slot 1 >/dev/null 2>&1
wait $WP
res "  watcher: $(tr -d '\r' < $OUT/killdel-watch.txt | tr '\n' ' ')"
timeout 60 adb logcat -d -s MCSMOKE:I | grep "DWSMOKE step=delete" | tail -1 | sed 's/^.*DWSMOKE/  delete finished before kill? DWSMOKE/' | tee -a $OUT/result.txt
res "  on disk right after the kill (before Hamzad starts again):"
ondisk
stop_all
dw state --ei slot 1
OK=1
grep -q SEEN_COMMIT $OUT/killdel-watch.txt || res "  E: commit not caught by the watcher (kill timing not reached)"
EV=$(kv "$LINE" view)
[ "$EV" = absent ] || { res "  E: deleted copy back after restart as $EV"; OK=0; }
for k in ce session prefs db; do [ "$(kv "$LINE" $k)" = false ] || { res "  E: $k still there after restart"; OK=0; }; done
[ "$(kv "$LINE" quarantine)" = 0 ] || res "  E: quarantine still on disk after restart: $(kv "$LINE" quarantine) dirs, $(kv "$LINE" qFiles) files, package.conf in $(kv "$LINE" qConf)"
[ "$(kv "$LINE" qConf)" = 0 ] || { res "  E: a quarantined package.conf is on disk (PersistedClones reads it)"; OK=0; }
ondisk
dw reclone
[ -n "$(kv "$LINE" created)" ] && [ "$(kv "$LINE" created)" != "[]" ] || { res "  E: re-clone failed after the killed delete"; OK=0; }
NS=$(kv "$LINE" created | tr -d '[]' | cut -d, -f1)
dw launch --ei slot ${NS:-0}; probe_wait
[ "$(kv "$PROBE" login)" = "prefs:none,db:none,file:none" ] || { res "  E: old login in the re-cloned copy"; OK=0; }
EA=$(kv "$PROBE" acct); [ "${EA%%:*}" = 0 ] || { res "  E: OLD ACCOUNTMANAGER ACCOUNT in the re-cloned copy: acct=$EA"; OK=0; }
verdict E-kill-mid-delete $OK

timeout 90 adb logcat -d -v threadtime > $OUT/final-logcat.txt 2>/dev/null || true
echo "======== result"; cat $OUT/result.txt
exit $RESULT
