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
#                phone app back -> copy loads, same login token, account still there (gate)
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
verdict B-restart-stays-deleted $OK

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
dw launch --ei slot 1; probe_wait
T2=$(kv "$PROBE" login | sed -n 's/^prefs:\([0-9a-f]*\),.*/\1/p')
[ -n "$T2" ] && [ "$T2" = "$TOK1" ] || { res "  D: login token changed/lost ($TOK1 -> $T2)"; OK=0; }
DA=$(kv "$PROBE" acct); [ "${DA%%:*}" = 1 ] || { res "  D: account lost (acct=$DA)"; OK=0; }
verdict D-unloaded-keeps-data $OK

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
