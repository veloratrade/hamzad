#!/usr/bin/env bash
# Table-driven test of .github/adb-retry.sh (0.2.13), run by the "Unit tests" job.
# A fake adb plays each case; the wrapper must retry only when adb never reached the device.
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
. "$HERE/adb-retry.sh"
T=$(mktemp -d); FAIL=0
export ADB_RETRY_SLEEP=0 ADB_RETRY_WAIT=5 ADB_RETRIES=2

# ---- adb_infra_failure <stderr text> <stdout bytes> -> expected (0 = retry, 1 = no retry)
while IFS='|' read -r text bytes want; do
  [ -z "$text" ] && continue
  printf '%b\n' "$text" > "$T/err"
  adb_infra_failure "$T/err" "$bytes"; got=$?
  [ "$got" = "$want" ] || { echo "FAIL classify [$text] bytes=$bytes: got $got want $want"; FAIL=1; }
done <<'TABLE'
adb: device offline|0|0
error: device offline|0|0
adb: no devices/emulators found|0|0
error: no devices/emulators found|0|0
error: device 'emulator-5554' not found|0|0
adb: device 'emulator-5554' not found|0|0
error: device still connecting|0|0
* cannot connect to daemon at tcp:5037|0|0
adb: device offline|12|1
Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]|0|1
adb: failed to install x.apk: Failure [INSTALL_FAILED_VERSION_DOWNGRADE]|0|1
error: closed|0|1
error: protocol fault (couldn't read status): Connection reset by peer|0|1
/system/bin/sh: pidof: not found|0|1
Exception occurred while executing 'start':|0|1
|0|1
TABLE

# ---- end to end: fake adb. FAKE_PLAN = what each call does, one per call, then "ok" forever:
#   off = rc 1 "adb: device offline" (no stdout); real = rc 1 "Failure [X]"; part = stdout "half" + offline
cat > "$T/fakeadb" <<'F'
#!/usr/bin/env bash
case "$1" in reconnect|wait-for-device) echo "$1" >> "$FAKE_DIR/meta"; exit 0;; esac
n=$(cat "$FAKE_DIR/n" 2>/dev/null || echo 0); echo $((n + 1)) > "$FAKE_DIR/n"
step=$(echo "$FAKE_PLAN" | cut -d, -f$((n + 1)))
case "$step" in
  off)  echo "adb: device offline" >&2; exit 1;;
  real) echo "Failure [X]"; exit 1;;
  part) echo "half"; echo "adb: device offline" >&2; exit 1;;
  rc7)  echo "err" >&2; exit 7;;
  *)    echo "out:$*"; exit 0;;
esac
F
chmod +x "$T/fakeadb"
# plan | expected rc | expected stdout | expected number of fake calls (without reconnect/wait)
while IFS='|' read -r plan wrc wout wcalls; do
  [ -z "$plan" ] && continue
  export FAKE_DIR="$T/c"; rm -rf "$FAKE_DIR"; mkdir -p "$FAKE_DIR"; export FAKE_PLAN="$plan"
  out=$(ADB_REAL="$T/fakeadb" adb_retry_run shell echo hi 2>/dev/null); rc=$?
  calls=$(cat "$FAKE_DIR/n")
  [ "$rc" = "$wrc" ] && [ "$out" = "$wout" ] && [ "$calls" = "$wcalls" ] \
    || { echo "FAIL run [$plan]: rc=$rc out=[$out] calls=$calls; want rc=$wrc out=[$wout] calls=$wcalls"; FAIL=1; }
done <<'TABLE'
ok|0|out:shell echo hi|1
off,ok|0|out:shell echo hi|2
off,off,ok|0|out:shell echo hi|3
off,off,off,ok|1||3
real,ok|1|Failure [X]|1
part,ok|1|half|1
rc7,ok|7||1
off,real,ok|1|Failure [X]|2
TABLE

# ---- the wrapper is found through PATH (as `timeout N adb ...` in smoke.sh uses it) and keeps stdin
mkdir -p "$T/realbin"; cp "$T/fakeadb" "$T/realbin/adb"
cat > "$T/realbin/adb" <<'F'
#!/usr/bin/env bash
case "$1" in reconnect|wait-for-device) exit 0;; esac
n=$(cat "$FAKE_DIR/n" 2>/dev/null || echo 0); echo $((n + 1)) > "$FAKE_DIR/n"
[ "$n" = 0 ] && { echo "error: device offline" >&2; exit 1; }
cat
F
chmod +x "$T/realbin/adb"
rm -rf "$FAKE_DIR"; mkdir -p "$FAKE_DIR"
got=$(PATH="$T/realbin:$PATH" bash -c ". '$HERE/adb-retry.sh'; adb_retry_install '$T/wrap'; echo piped | timeout 20 adb shell cat" 2>/dev/null)
[ "$got" = piped ] && [ "$(cat "$FAKE_DIR/n")" = 2 ] || { echo "FAIL PATH wrapper: got [$got] calls=$(cat "$FAKE_DIR/n")"; FAIL=1; }

rm -rf "$T"
[ $FAIL = 0 ] && echo "adb-retry tests PASS" || echo "adb-retry tests FAIL"
exit $FAIL
