# Sourced by .github/smoke.sh (0.2.13). Retries an adb command ONLY when adb itself says the
# emulator was not reachable ("device offline", "no devices/emulators found", "device '...' not
# found", "device still connecting", "cannot connect to daemon") and the command printed nothing
# on stdout, i.e. it never reached the device. Then adb reconnects, waits for the device and runs
# the same command again (ADB_RETRIES times, default 2). Any other failure (a test that failed, a
# Failure [...] from install, a non-zero exit of a shell command, a transport that broke in the
# middle of a command) is returned unchanged, so a real smoke failure still fails the job.
# The release gate (release `needs: smoke`) is not touched by this.
#
# adb_retry_install puts an `adb` wrapper first in PATH, so `timeout N adb ...` uses it as well.
# Every retry is written to stderr and appended to $ADB_RETRY_LOG.

# adb_infra_failure <stderr-file> <stdout-bytes> : 0 = adb never reached the device (retry is safe)
adb_infra_failure() {
  [ "${2:-0}" = 0 ] || return 1
  grep -qiE "(error|adb): device offline|(error|adb): no devices/emulators found|(error|adb): device '[^']*' not found|(error|adb): device still connecting|cannot connect to daemon" "$1"
}

# adb_retry_install <dir> : write the wrapper into <dir> and put it first in PATH
adb_retry_install() {
  local dir="$1" real lib
  real=$(command -v adb) || return 0
  case "$real" in "$dir"/*) return 0 ;; esac
  lib=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/adb-retry.sh
  mkdir -p "$dir"
  cat > "$dir/adb" <<EOF
#!/usr/bin/env bash
ADB_REAL='$real' exec bash -c '. "\$0"; adb_retry_run "\$@"' '$lib' "\$@"
EOF
  chmod +x "$dir/adb"
  export PATH="$dir:$PATH"
}

# adb_retry_run <adb args...> : run $ADB_REAL with the retry rule above
adb_retry_run() {
  local real="${ADB_REAL:?}" max="${ADB_RETRIES:-2}" n=0 rc o e child
  # Streaming logcat (no -d dump) must pass through unbuffered: the retry rule below
  # captures stdout to a temp file and only prints it after the command ends, so a
  # long-running `adb logcat > file &` (the GMS soak capture) left the file empty for
  # the whole soak and every grep over it counted 0 (list=0/6, relaunch=0, rounds=0
  # on all GMS APIs, run 51794969432). A stream that dies mid-way is a real failure
  # the caller sees; it is never retried.
  if [ "${1:-}" = logcat ]; then
    case " $* " in *" -d "*) ;; *) exec "$real" "$@" ;; esac
  fi
  o=$(mktemp); e=$(mktemp)
  trap 'kill $child 2>/dev/null; rm -f "$o" "$e"; exit 143' TERM INT
  exec 3<&0   # an async command's stdin would be /dev/null; keep the caller's
  while :; do
    "$real" "$@" <&3 >"$o" 2>"$e" &
    child=$!; wait $child; rc=$?
    if [ $rc != 0 ] && [ $n -lt "$max" ] && adb_infra_failure "$e" "$(wc -c < "$o")"; then
      n=$((n + 1))
      echo "adb-retry $n/$max: adb $* -> $(tr -d '\r' < "$e" | tr '\n' ' ' | cut -c1-160)" | tee -a "${ADB_RETRY_LOG:-/dev/null}" >&2
      "$real" reconnect offline >/dev/null 2>&1 || true
      timeout "${ADB_RETRY_WAIT:-120}" "$real" wait-for-device >/dev/null 2>&1 || true
      sleep "${ADB_RETRY_SLEEP:-3}"
      continue
    fi
    cat "$o"; cat "$e" >&2
    rm -f "$o" "$e"
    return $rc
  done
}
