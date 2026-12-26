# Automatic problem reports (crashes 0.2.18+, every problem 0.2.20)

0.2.22 owner decision — two builds, one codebase:
- **Owner private-test build** (`-private-test` version suffix, CI artifact
  `MultiClone-PRIVATE-TEST-do-not-share`, 7-day retention): the reports token is injected from
  the CI secret so automatic/manual reports reach GitHub, as before. This file must never be
  shared or published: anyone with it can extract the token and access the private reports repo.
  The token itself is not deleted by this change; it lives in GitHub secrets/settings.
- **Public release build**: no GitHub credential in the APK (CI scans and fails on a token
  pattern). Reporting goes through the server-side relay below when `HAMZAD_REPORTS_RELAY_URL`
  (https) is configured at build time; otherwise reporting is safely off and reports stay
  queued locally on the phone (same caps/hourly rule, WorkManager retry).

## Relay contract (public build)
`POST <relay>` JSON per report: `{manual, kind, sig, title, body, labels, versionName,
versionCode}` with header `X-Hamzad-Install: <random per-install UUID>` (rate-limit key only,
no account/device identity) and `User-Agent: Hamzad/<version>`. The relay holds the GitHub
token server-side and must: validate shape/size, rate-limit per install id + IP, spam-filter,
dedupe by `sig` label/title mark (create or comment, hourly rule), and return 2xx only when
accepted (429/5xx = phone retries later; other 4xx = phone drops the report). To activate,
the owner provides an https endpoint implementing this (any small serverless function) and sets
`HAMZAD_REPORTS_RELAY_URL` for the public build; no app change is then needed.

## What a report holds
Device manufacturer and model, Android version and API level, OS skin and version (HyperOS/MIUI,
One UI, ColorOS, HiOS/XOS, ...), Hamzad's version, process and thread name, the stack trace and
the end of Hamzad's local crash log. Everything passes through `CrashReports.redact` **before it is
written on the phone** (e-mail addresses, account names, key=value secrets, URL paths, IPs, long
numbers, long hex ids, shared-storage file names). Nothing from inside a copy's data.

## On the phone (`CrashReporter`, `CrashLog`)
- Any process's uncaught crash is saved as one file per signature in Hamzad's private
  `files/crash-reports/` (at most 10 files, stack 16 000 chars, log 8 000 chars; a file over 64 KB
  is deleted unread; reports older than 30 days are dropped).
- The crash handler reads only the last 24 KB of the local log, writes through a per-process temp
  file, never throws, and a crash inside it cannot re-enter it (ThreadLocal guard).
- Hamzad's main process schedules a WorkManager job at start, with a "network connected"
  constraint and exponential backoff. No battery exemption is needed (works on «بهینه»). API 26+.
  A crash in a copy's process is sent at the next start of Hamzad's main process.
- 0.2.20: see "Limits" below (the old 5-a-day limit is gone).

## Deduplication
1. By label `sig-<12 hex>` (labels sent on create: `crash`, `sig-<sig>`).
2. **Fallback when the token cannot set labels** (GitHub silently drops labels for a token without
   push rights, or answers 422; a 422 create is retried without labels): by the mark
   `(sig <sig>)` that every report title ends with, first among the 100 most recently updated open
   issues, then by GitHub issue search. Closed issues are never commented on; a new crash with a
   closed signature opens a new issue.

## CI self-test
Removed in 0.2.22 with the in-APK token. CI instead scans the signed APK and fails if a GitHub
token pattern is present.

## Every problem, automatically (0.2.20, owner decision)
Besides uncaught Java crashes, with no user action:
- **Android's exit history** (`ActivityManager.getHistoricalProcessExitReasons`, Android 11+; on
  8-10 nothing is read). Read at each start of Hamzad's main process (background thread) and by the
  hourly report job. Only exits newer than the newest one already handled (saved time; first run:
  the last 24 h). Reported (`ProblemReports.classify`):
  | exit reason | reported as (label) |
  |---|---|
  | ANR | `anr`, with the ANR trace (head + "main" thread, ≤ 12 000 chars) |
  | CRASH_NATIVE | `native`, with the tombstone digest (signal, abort message, library frames) |
  | CRASH, INITIALIZATION_FAILURE | `crash` (a CRASH whose Java stack the crash handler already saved, same pid, is skipped) |
  | EXCESSIVE_RESOURCE_USAGE | `killed` |
  | LOW_MEMORY, OTHER | `killed`, only for the engine `:black` or a copy process with importance ≤ 200 (foreground / visible) |
  Never reported: user stops (USER_REQUESTED/USER_STOPPED), package updates (`killDueToPackageUpdate`),
  empty / cached-process kills ("empty #", "too many empty/cached"), SIGNALED, EXIT_SELF, the rest.
  Each report has the exit description, process (role main/engine/copy, the copy's app package),
  importance, exit time. Signatures: ANR = role + top 5 frames of "main"; native = top 5
  library!function frames; others = role + app + reason + description without numbers.
- **Non-fatal problems** (label `nonfatal`, `NonFatal.report`): engine restore failed for a copy,
  engine restore gave up (back-off exhausted), a copy that does not launch, the app picker empty
  after the engine answered. Signature = event + first line without numbers.

## Dedupe
1. 0.2.20 **local map signature → issue number**: after the phone creates or comments on an issue
   it remembers its number (30 days, 200 entries). A repeat goes straight to that issue (one GET of
   the issue itself, which does not lag; if it is closed or gone, the entry is dropped). This
   avoids GitHub's list/search lag right after a create (0.2.19 release self-test).
2. Otherwise by label `sig-<12 hex>` (label-filtered list endpoint), then the title mark
   `(sig <sig>)` among the 100 most recently updated open issues, then issue search.
3. Same signature, open issue → a comment, **at most one per signature per hour** (any phone).
   Meanwhile the report stays on the phone and only its count grows ("Occurrences on this phone
   since the last report: N"), so the next comment summarizes the hour.

## Limits (abuse protection only)
Per phone, rolling 24 h: at most **30 new issues** (automatic + «ارسال گزارش») and **60 comments**.
Nothing is dropped when the cap is reached: reports wait on the phone (at most 40 signatures,
30 days), repeats are counted, and the hourly job posts them later — one comment per signature
carrying the count, i.e. a daily summary when a crash loop hits the cap. This keeps a crash loop
from getting the shared token rate-limited by GitHub (5 000 requests/h per token).

## Manual reports «ارسال گزارش» (0.2.20)
Owner approved: a gold «ارسال گزارش» button on the «گزارش خطا» screen (under its message; copy /
share unchanged). It files the current diagnostic report as one issue in the same repository with
label `manual` (title `[manual] Hamzad <version> – <maker> <model>, Android <n> (<time> UTC)`).
- Body (`ManualReports.body`, clonecore, table tests in `ManualReportsTest`): device, Android/API,
  OS skin, Hamzad version, then the report. Logcat is limited to Hamzad's own tags and the system's
  process/package lines (`ManualReports.KEEP_TAGS`; a copy's own log lines are dropped and counted),
  then the whole text goes through `CrashReports.redact`. Package names stay.
- Size: report part at most 56 000 chars, body 60 000 (GitHub's limit is 65 536). The head
  sections (device, «علت‌های توقف», «پردازش‌های نسخه‌ها», «آخرین کرش بومی», engine death log) are
  kept; the log part is trimmed from its oldest lines, so the lines nearest the tap stay.
- Made and redacted at the tap, kept in Hamzad's private files, sent by WorkManager (network
  constraint, exponential backoff). The button is disabled while one is queued («در صف ارسال»);
  a toast says «گزارش در صف ارسال است», then «گزارش ارسال شد» if the screen is still open.
- No daily limit of its own; it counts toward the 30 new issues a day (over it, it waits).
- Builds without a relay (0.2.22+) show the button disabled with «ارسال گزارش در این نسخه فعال نیست».

## Before public release
Privacy policy and the in-app «حریم خصوصی» say (0.2.20) that technical diagnostic reports
(crashes, freezes, unexpected stops) are sent automatically without personal data. Revoke the old reports token; do not ship a replacement inside the APK.

## Coverage audit (0.2.21, owner: "every problem in the whole app")
What is reported with no user action, and how. `nonfatal` events go through `NonFatal.report`
(any process; redacted; first line = signature).

| problem | where it is caught | label / event |
|---|---|---|
| uncaught Java crash, any process (Hamzad, `:black`, copies) | `CrashLog` handler → `CrashReporter` | `crash` |
| ANR, any process | exit history | `anr` |
| native crash, any process (e.g. ART abort in a copy) | exit history + tombstone digest | `native` |
| crash at process start (INITIALIZATION_FAILURE) | exit history | `crash` |
| excessive resource use kill | exit history | `killed` |
| `:black` killed (low memory, other, 0.2.21: signal / OEM killer while in use) | exit history | `killed` |
| Hamzad's main process killed while in use (0.2.21: low memory, other, signal; importance ≤ 300) | exit history | `killed` |
| a copy process killed while in use (0.2.21: importance ≤ 300, was ≤ 200) | exit history | `killed` |
| engine restore failed for a copy / gave up | `EngineRestore` | `engine-restore-failed`, `engine-restore-gave-up` |
| copy launch threw / returned false («اجرا», 0.2.21: also home-screen shortcut) | `CloneActions`, `LaunchCloneActivity` | `copy-launch-failed` |
| 0.2.21 copy launch that ends on Hamzad's own screen (copy never in front within 8 s) | `LaunchWatch` (+ the copy's ProxyActivity fallback lines) | `copy-launch-showed-host` |
| app picker empty after the engine answered | `PickAppActivity` | `picker-empty` |
| 0.2.21 automatic backup failed (Drive refused, key/space problem, crash in the job) | `BackupWorker` | `auto-backup-failed` |
| 0.2.21 automatic restore after sign-in failed (3 tries) | `AutoRestore` | `auto-restore-failed` |
| 0.2.21 Google sign-in / Drive permission failed (not cancelled) | `BackupActivity` | `sign-in-failed` |
| 0.2.21 a background job threw (crash-report job, manual-report job) | the workers | `worker-failed` |
| 0.2.21 deleting a copy failed in the engine | `CloneActions` | `copy-delete-failed` |
| the user's «ارسال گزارش» (one tap, no confirm) | `ReportActivity` → `ManualReporter` | `manual` |

Deliberately not reported: the user's own stops (force stop, swipe away, «توقف»), package updates,
Android trimming cached / empty processes, a copy process ended by the engine itself (signal),
no network (the jobs wait and retry), the user cancelling sign-in, the restore waiting for the
recovery code. Android 8–10 have no exit history: there only Java crashes and the non-fatal
events are reported. Still not covered (known gaps): a copy's own app showing an error dialog
without crashing; a rename that fails (shown to the user, not reported).
