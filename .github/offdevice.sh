#!/usr/bin/env bash
# 0.2.22 «پشتیبان رمزدار» off-device smoke (.github/workflows/delete-wipe.yml, job offdevice).
# Question (owner): do the copies (data, logins, AccountManager accounts) survive uninstalling
# Hamzad? The backup is encrypted with the user's password (Argon2id) and kept outside the app.
# On the emulator the phone folder is a plain directory (/sdcard/Documents/HamzadSmoke) read with
# MANAGE_EXTERNAL_STORAGE (debug builds only, granted with appops), instead of the system folder
# picker; Google Drive is not tested here.
#   P  prepare  : copies in slots 0 and 1 of the probe, each with a login (prefs+DB+file token) and
#                 an AccountManager account with password                                 (setup)
#   S  backup   : password set, «پشتیبان‌گیری الان» -> one .hmzb file with 2 copies + accounts (gate)
#   X  secret   : the backup file does not contain the login tokens, the account name or the
#                 password in readable form, and is not a plain zip                        (gate)
#   U  uninstall: `adb uninstall com.velora.multiclone` -> the backup file is still there  (gate)
#   R  reinstall: Hamzad installed again: no copies, no password; the backup is found     (gate)
#   W  wrong pw : restore with a wrong password -> nothing restored, no password kept     (gate)
#   K  right pw : restore -> both copies back in slots 0/1 with login token, account and
#                 password; the password is remembered for the automatic backup          (gate)
#   F  again    : restoring slot 0 again lands in the free slot 2; slot 0 is untouched    (gate)
#   A  auto     : the automatic backup (SafeBackupWorker) writes a new file with 3 copies using
#                 the remembered key, without asking for the password                    (gate)
set -u
OUT=smoke-out; mkdir -p $OUT
. "$(dirname "$0")/adb-retry.sh"
export ADB_RETRY_LOG=$OUT/adb-retries.txt; : > $ADB_RETRY_LOG
adb_retry_install "${RUNNER_TEMP:-/tmp}/adb-retry-bin"
PKG=com.velora.mcsmoke
HOST=com.velora.multiclone
DIR=/sdcard/Documents/HamzadSmoke
PW='Gold-Hamzad-1405'
BAD='wrong-password-99'
RESULT=0
adb wait-for-device
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); echo "API $SDK" | tee $OUT/result.txt
adb logcat -G 16M || true
adb install -r apks/probe.apk 2>&1 | tail -1
adb install -r apks/host.apk 2>&1 | tail -1
adb shell "rm -rf $DIR; mkdir -p $DIR" || true

res() { echo "$*" | tee -a $OUT/result.txt; }
verdict() { if [ "$2" = 1 ]; then res "CASE $1 PASS"; else res "CASE $1 FAIL"; RESULT=1; fi; }
kv() { echo "$1" | grep -oE "(^| )$2=[^ ]*" | head -1 | sed "s/^ *$2=//"; }
stop_all() { timeout 30 adb shell am force-stop $HOST >/dev/null 2>&1; timeout 30 adb shell am force-stop $PKG >/dev/null 2>&1; sleep 3; }
grant() {
  timeout 30 adb shell appops set --uid $HOST MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 \
    || timeout 30 adb shell appops set $HOST MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1
  res "  appops: $(timeout 30 adb shell appops get $HOST MANAGE_EXTERNAL_STORAGE 2>/dev/null | tr -d '\r' | head -1)"
}
nfiles() { timeout 30 adb shell "ls $DIR 2>/dev/null" | tr -d '\r' | grep -c '^hamzad-safe-.*\.hmzb$'; }
LINE=""
# step <activity> <tag> <step> [extra am args...] : LINE = the activity's "<tag> step=<step>" line
step() {
  local act=$1 tag=$2 st=$3; shift 3
  adb logcat -c >/dev/null 2>&1 || true
  timeout 30 adb shell am start -f 0x18000000 -n $HOST/.$act --es pkg $PKG --es step $st "$@" >/dev/null 2>&1
  LINE=""
  for i in $(seq 1 60); do
    LINE=$(timeout 30 adb logcat -d -s MCSMOKE:I 2>/dev/null | grep "$tag step=$st" | tail -1 | sed "s/^.*$tag /$tag /")
    [ -n "$LINE" ] && break
    sleep 3
  done
  res "  $LINE"
}
dw() { step DeleteWipeSmokeActivity DWSMOKE "$@"; }
sb() { step SafeBackupSmokeActivity SAFESMOKE "$@" --es dir $DIR; }
PROBE=""
probe_wait() {
  PROBE=""
  for i in $(seq 1 30); do
    PROBE=$(timeout 30 adb logcat -d -s MCSMOKE:I 2>/dev/null | grep "TARGET_STARTED" | tail -1)
    [ -n "$PROBE" ] && break
    sleep 3
  done
  res "  probe: $(echo "$PROBE" | grep -oE '(runs|login|acct|acctPw|acctTok)=[^ ]*' | tr '\n' ' ')"
}
tok() { kv "$PROBE" login | sed -n 's/^prefs:\([0-9a-f]*\),.*/\1/p'; }
# launch_check <slot> <token> : the copy in <slot> starts with <token>, its account and password
launch_check() {
  stop_all
  dw launch --ei slot $1; probe_wait
  local t; t=$(tok); local a; a=$(kv "$PROBE" acct)
  CHK=1
  [ -n "$t" ] && [ "$t" = "$2" ] || { res "  slot $1: login token $2 -> '$t'"; CHK=0; }
  [ "${a%%:*}" = 1 ] || { res "  slot $1: account missing (acct=$a)"; CHK=0; }
  [ "$(kv "$PROBE" acctPw)" = ok ] || { res "  slot $1: account password acctPw=$(kv "$PROBE" acctPw)"; CHK=0; }
}
final() {
  timeout 90 adb logcat -d -v threadtime > $OUT/final-logcat.txt 2>/dev/null || true
  grep -E "HamzadSafeBackup|HamzadBackup|AndroidRuntime|FATAL" $OUT/final-logcat.txt | tail -30 > $OUT/backup-log.txt || true
  echo "======== result"; cat $OUT/result.txt
  exit $RESULT
}
( timeout 3000 adb logcat -v threadtime > $OUT/all-logcat.txt 2>/dev/null & )

# ---- P
echo "======== P prepare"
dw prepare; probe_wait
TOK0=$(tok); A0=$(kv "$PROBE" acct)
stop_all
dw launch --ei slot 1; probe_wait
TOK1=$(tok); A1=$(kv "$PROBE" acct)
OK=1
[ -n "$TOK0" ] && [ -n "$TOK1" ] && [ "$TOK0" != "$TOK1" ] || { res "  login tokens: '$TOK0' / '$TOK1'"; OK=0; }
[ "${A0%%:*}" = 1 ] && [ "${A1%%:*}" = 1 ] || { res "  account not created in both copies (acct=$A0 / $A1)"; OK=0; }
verdict P-prepare $OK
[ $OK = 1 ] || { res "setup failed, nothing else is meaningful"; RESULT=1; final; }

# ---- S
echo "======== S password + backup to $DIR"
stop_all
grant
sb setup --es password "$PW" --es hint 'tala'
OK=1
[ "$(kv "$LINE" hasPassword)" = true ] || OK=0
[ "$(kv "$LINE" ready)" = true ] || { res "  S: not ready after setup (dir not usable?)"; OK=0; }
sb backup
[ "$(kv "$LINE" copies)" = 2 ] || { res "  S: copies=$(kv "$LINE" copies) error=$(kv "$LINE" error)"; OK=0; }
[ "$(kv "$LINE" accounts)" = 2 ] || { res "  S: accounts in the backup: $(kv "$LINE" accounts)"; OK=0; }
N=$(nfiles); res "  S: files in $DIR: $N"
[ "$N" -ge 1 ] 2>/dev/null || OK=0
sb inspect --es password "$PW"
echo "$LINE" | grep -q "$PKG@0:acct=true" && echo "$LINE" | grep -q "$PKG@1:acct=true" || { res "  S: manifest does not list both copies with accounts"; OK=0; }
[ "$(kv "$LINE" hint)" = tala ] || { res "  S: hint=$(kv "$LINE" hint)"; OK=0; }
verdict S-backup-to-folder $OK

# ---- X
echo "======== X the backup file is not readable without the password"
F=$(timeout 30 adb shell "ls $DIR" | tr -d '\r' | grep '^hamzad-safe-.*\.hmzb$' | tail -1)
OK=1
timeout 120 adb pull "$DIR/$F" $OUT/backup.hmzb >/dev/null 2>&1 || { res "  X: pull failed ($F)"; OK=0; }
SZ=$(stat -c %s $OUT/backup.hmzb 2>/dev/null || echo 0); res "  X: $F size=$SZ head=$(head -c 8 $OUT/backup.hmzb | od -An -tx1 | tr -d ' \n')"
[ "$SZ" -gt 1000 ] 2>/dev/null || { res "  X: file too small"; OK=0; }
LEAK=$(python3 - "$OUT/backup.hmzb" "$TOK0" "$TOK1" "smoke@hamzad" "$PW" "mail_login" "session.txt" <<'PY'
import sys
data = open(sys.argv[1], "rb").read()
for s in sys.argv[2:]:
    if s and (s.encode() in data or s.encode("utf-16-le") in data):
        print(s)
PY
)
[ -z "$LEAK" ] || { res "  X: READABLE in the backup: $(echo $LEAK)"; OK=0; }
[ "$(head -c 2 $OUT/backup.hmzb)" = PK ] && { res "  X: backup is a plain zip"; OK=0; }
rm -f $OUT/backup.hmzb $OUT/needle.bin
verdict X-backup-encrypted $OK

# ---- U
echo "======== U uninstall Hamzad"
stop_all
res "  uninstall: $(timeout 120 adb uninstall $HOST 2>&1 | tr -d '\r' | tail -1)"
sleep 3
OK=1
[ -z "$(timeout 30 adb shell pm list packages $HOST | tr -d '\r' | grep -x "package:$HOST")" ] || { res "  U: Hamzad still installed"; OK=0; }
N2=$(nfiles); res "  U: files in $DIR after uninstall: $N2 (before: $N)"
[ "$N2" = "$N" ] || OK=0
timeout 30 adb shell "ls -l $DIR" | tr -d '\r' | sed 's/^/    /' | tee -a $OUT/result.txt
verdict U-backup-survives-uninstall $OK

# ---- R
echo "======== R reinstall Hamzad"
res "  install: $(timeout 180 adb install -r apks/host.apk 2>&1 | tr -d '\r' | tail -1)"
grant
sb state
OK=1
[ "$(kv "$LINE" hasPassword)" = false ] || { res "  R: password survived the uninstall?"; OK=0; }
[ "$(kv "$LINE" live)" = "[]" ] || { res "  R: copies listed right after reinstall: $(kv "$LINE" live)"; OK=0; }
sb list
[ "$(kv "$LINE" found)" -ge 1 ] 2>/dev/null || { res "  R: backup not found after reinstall"; OK=0; }
sb probe
[ "$(kv "$LINE" offer)" = true ] || { res "  R: first-run restore offer not shown (found=$(kv "$LINE" found))"; OK=0; }
verdict R-reinstall-finds-backup $OK

# ---- W
echo "======== W wrong password"
sb restore --es password "$BAD"
OK=1
[ "$(kv "$LINE" wrong)" = true ] || { res "  W: wrong password not detected"; OK=0; }
[ "$(kv "$LINE" restored)" = 0 ] || OK=0
[ "$(kv "$LINE" live)" = "[]" ] || { res "  W: copies appeared: $(kv "$LINE" live)"; OK=0; }
[ "$(kv "$LINE" hasPassword)" = false ] || { res "  W: wrong password was kept"; OK=0; }
verdict W-wrong-password-restores-nothing $OK

# ---- K
echo "======== K right password"
sb restore --es password "$PW"
OK=1
[ "$(kv "$LINE" restored)" = 2 ] || { res "  K: restored=$(kv "$LINE" restored) failed=$(kv "$LINE" failed) missing=$(kv "$LINE" missing) error=$(kv "$LINE" error)"; OK=0; }
[ "$(kv "$LINE" live)" = "[0,1]" ] || { res "  K: live=$(kv "$LINE" live)"; OK=0; }
[ "$(kv "$LINE" hasPassword)" = true ] || { res "  K: password not remembered for the automatic backup"; OK=0; }
launch_check 0 "$TOK0"; [ $CHK = 1 ] || OK=0
R0=$(kv "$PROBE" runs)
launch_check 1 "$TOK1"; [ $CHK = 1 ] || OK=0
verdict K-restore-both-copies $OK

# ---- F
echo "======== F restore slot 0 again (slot 0 is live) -> free slot"
stop_all
sb restore --es password "$PW" --es only "$PKG@0"
OK=1
[ "$(kv "$LINE" restored)" = 1 ] || { res "  F: restored=$(kv "$LINE" restored) noSlot=$(kv "$LINE" noSlot) error=$(kv "$LINE" error)"; OK=0; }
[ "$(kv "$LINE" slots)" = "$PKG@0>2" ] || { res "  F: target slots=$(kv "$LINE" slots), expected $PKG@0>2"; OK=0; }
[ "$(kv "$LINE" live)" = "[0,1,2]" ] || { res "  F: live=$(kv "$LINE" live)"; OK=0; }
launch_check 2 "$TOK0"; [ $CHK = 1 ] || OK=0
launch_check 0 "$TOK0"; [ $CHK = 1 ] || OK=0
# slot 0 kept its own data: its run counter went on (a restored copy would show the backup's count)
R0b=$(kv "$PROBE" runs)
[ -n "$R0" ] && [ -n "$R0b" ] && [ "$R0b" -gt "$R0" ] 2>/dev/null || { res "  F: slot 0 runs $R0 -> $R0b (overwritten?)"; OK=0; }
verdict F-restore-again-free-slot $OK

# ---- A
echo "======== A automatic backup with the remembered key"
stop_all
NB=$(nfiles)
sb auto
OK=1
[ "$(kv "$LINE" work)" = SUCCEEDED ] || { res "  A: worker state $(kv "$LINE" work)"; OK=0; }
[ "$(kv "$LINE" newBackup)" = true ] || { res "  A: no new backup (error=$(kv "$LINE" error))"; OK=0; }
NA=$(nfiles); res "  A: files $NB -> $NA"
sb inspect --es password "$PW"
for s in 0 1 2; do echo "$LINE" | grep -q "$PKG@$s:acct=true" || { res "  A: newest backup lacks $PKG@$s"; OK=0; }; done
verdict A-auto-backup-remembered-key $OK

final
