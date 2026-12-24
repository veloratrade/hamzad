#!/usr/bin/env bash
# 0.2.19: end-to-end check of the automatic crash-report path, run by the release job of a push to
# main AFTER the signed APK is built and uploaded (it never holds the APK back; the owner decides
# later whether to gate on it). With the same token the APK carries (HAMZAD_REPORTS_TOKEN, Issues
# read/write on veloratrade/hamzad-reports only) it does what the app does:
#   1. creates "[ci-selftest] <versionName> <sha> (sig 000000000000)" with the app's labels
#      (crash, sig-000000000000; a 422 is retried without labels, like the app),
#   2. checks the labels were applied (if not: the app's dedupe falls back to the "(sig …)" mark in
#      the title; reported as a warning),
#   3. finds the issue again the way the app does (by label, else by title among recent issues, else
#      by search), retried with backoff up to ~60 s (0.2.20: list/search lag after a create),
#   4. comments on it (the app's "again" path), 5. closes it.
# 000000000000 is a reserved signature no real crash uses in practice; the issue is closed, so the
# app (which only looks at open issues) never comments on it.
# Usage: reports-selftest.sh <versionName> <sha>   env: HAMZAD_REPORTS_TOKEN [REPORTS_API] [REPORTS_REPO]
set -u
VER=${1:?versionName}; SHA=${2:?sha}
API=${REPORTS_API:-https://api.github.com}
REPO=${REPORTS_REPO:-veloratrade/hamzad-reports}
SIG=000000000000
TITLE="[ci-selftest] $VER $SHA (sig $SIG)"
SUMMARY=${GITHUB_STEP_SUMMARY:-/dev/null}
T=$(mktemp -d)
FAILED=""

if [ -z "${HAMZAD_REPORTS_TOKEN:-}" ]; then
  echo "crash-report self-test: SKIP (no HAMZAD_REPORTS_TOKEN for this build; it runs only on a push to main)"
  echo "crash-report self-test: SKIP (no token for this build)" >> "$SUMMARY"
  exit 0
fi

# gh <method> <path> [json body] : HTTP code in $CODE, body in $T/out.json
gh() {
  local args=(-sS -o "$T/out.json" -w '%{http_code}' -X "$1"
    -H "Authorization: Bearer $HAMZAD_REPORTS_TOKEN" -H "Accept: application/vnd.github+json"
    -H "X-GitHub-Api-Version: 2022-11-28" -H "User-Agent: Hamzad-CI-selftest/$VER")
  if [ $# -ge 3 ]; then args+=(-H "Content-Type: application/json" --data-binary "$3"); fi
  CODE=$(curl "${args[@]}" "$API$2" 2>"$T/err.txt") || CODE=000
}
step() { echo "  $*"; echo "- $*" >> "$SUMMARY"; }
fail() { FAILED="$FAILED; $*"; echo "::error title=crash-report self-test::$*"; step "FAIL: $*"; }

echo "## Crash-report self-test ($REPO)" >> "$SUMMARY"
echo "crash-report self-test on $REPO: $TITLE"

BODY=$(jq -n --arg t "$TITLE" --arg v "$VER" --arg s "$SHA" --arg sig "$SIG" \
  '{title:$t, labels:["crash", ("sig-" + $sig)], body:("<!-- hamzad-crash sig=" + $sig + " -->\nCI self-test of the automatic crash-report path (release job, Hamzad " + $v + ", commit " + $s + "). Created and closed by CI; not a crash.")}')
gh POST "/repos/$REPO/issues" "$BODY"
NO_LABELS=0
if [ "$CODE" = 422 ]; then
  step "create with labels refused (422: $(jq -r '.message // empty' "$T/out.json" 2>/dev/null)); retrying without labels, like the app"
  NO_LABELS=1
  gh POST "/repos/$REPO/issues" "$(echo "$BODY" | jq 'del(.labels)')"
fi
NUM=""
if [ "$CODE" = 201 ]; then
  NUM=$(jq -r .number "$T/out.json"); URL=$(jq -r .html_url "$T/out.json")
  step "create: OK (#$NUM $URL)"
  GOT=$(jq -r '[.labels[].name] | sort | join(",")' "$T/out.json")
  if [ $NO_LABELS = 0 ] && echo ",$GOT," | grep -q ",crash," && echo ",$GOT," | grep -q ",sig-$SIG,"; then
    step "labels: applied ($GOT)"
  else
    LBL_WARN="labels NOT applied (got '${GOT}'): the app's dedupe falls back to the '(sig …)' title mark"
    echo "::warning title=crash-report self-test::$LBL_WARN"; step "WARNING: $LBL_WARN"
    NO_LABELS=1
  fi
else
  fail "create issue: HTTP $CODE $(jq -r '.message // empty' "$T/out.json" 2>/dev/null) $(head -c 200 "$T/err.txt")"
fi

if [ -n "$NUM" ]; then
  # find it again like the app. 0.2.20: GitHub's issue list/search can lag right after a create
  # (0.2.19 main run 51421558041: HTTP 200 with nothing found), so each round tries every path
  # (label list, title mark among recent issues, issue search) and the rounds back off
  # 2,4,8,16,30 s (~60 s in all); the summary says which path found it and after how long.
  # The app no longer depends on this right after creating: it remembers signature -> issue number.
  FOUND=""; HOW=""; WAITED=0
  for DELAY in 0 2 4 8 16 30; do
    [ "$DELAY" -gt 0 ] && { sleep "$DELAY"; WAITED=$((WAITED + DELAY)); }
    if [ $NO_LABELS = 0 ]; then
      gh GET "/repos/$REPO/issues?state=open&per_page=5&labels=sig-$SIG"
      [ "$CODE" = 200 ] && FOUND=$(jq -r --argjson n "$NUM" '.[] | select(.number == $n) | .number' "$T/out.json")
      [ -n "$FOUND" ] && { HOW="label list"; break; }
    fi
    gh GET "/repos/$REPO/issues?state=open&per_page=100&sort=updated"
    [ "$CODE" = 200 ] && FOUND=$(jq -r --argjson n "$NUM" --arg m "(sig $SIG)" '.[] | select(.number == $n and (.title | contains($m)) and (has("pull_request") | not)) | .number' "$T/out.json")
    [ -n "$FOUND" ] && { HOW="title mark in recent issues"; break; }
    Q=$(jq -rn --arg q "repo:$REPO is:issue is:open in:title \"(sig $SIG)\"" '$q|@uri')
    gh GET "/search/issues?per_page=5&q=$Q"
    [ "$CODE" = 200 ] && FOUND=$(jq -r --argjson n "$NUM" '.items[]? | select(.number == $n) | .number' "$T/out.json")
    [ -n "$FOUND" ] && { HOW="issue search"; break; }
  done
  if [ -n "$FOUND" ]; then step "find again: OK via $HOW after ${WAITED}s"
  else fail "find the new issue again (label list, title, search) within ${WAITED}s: last HTTP $CODE"; fi
  gh POST "/repos/$REPO/issues/$NUM/comments" "$(jq -n --arg v "$VER" '{body:("CI self-test comment (the app'"'"'s \"again\" path), Hamzad " + $v)}')"
  [ "$CODE" = 201 ] && step "comment: OK" || fail "comment: HTTP $CODE $(jq -r '.message // empty' "$T/out.json" 2>/dev/null)"
  gh PATCH "/repos/$REPO/issues/$NUM" '{"state":"closed","state_reason":"completed"}'
  if [ "$CODE" = 200 ] && [ "$(jq -r .state "$T/out.json")" = closed ]; then step "close: OK"
  else fail "close issue #$NUM: HTTP $CODE (close it by hand)"; fi
fi

rm -rf "$T"
if [ -n "$FAILED" ]; then
  echo "crash-report self-test: FAIL${FAILED}"
  echo "**Result: FAIL** (the APK artifact is not affected)" >> "$SUMMARY"
  exit 1
fi
echo "crash-report self-test: PASS$([ $NO_LABELS = 1 ] && echo ' (without labels: dedupe by title)')"
echo "**Result: PASS**$([ $NO_LABELS = 1 ] && echo ' (labels not applied: dedupe by title mark)')" >> "$SUMMARY"
exit 0
