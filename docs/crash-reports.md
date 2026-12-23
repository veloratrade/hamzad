# Automatic crash reports (0.2.18+, finalized in 0.2.19)

Owner decision: crashes are sent without asking each time. Only the signed release build from a
push to `main` carries the token (`HAMZAD_REPORTS_TOKEN`, a fine-grained token with Issues
read/write on `veloratrade/hamzad-reports` only); debug and PR builds send nothing.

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
- At most 5 issues/comments per day per phone; one comment per signature per day.

## Deduplication
1. By label `sig-<12 hex>` (labels sent on create: `crash`, `sig-<sig>`).
2. **Fallback when the token cannot set labels** (GitHub silently drops labels for a token without
   push rights, or answers 422; a 422 create is retried without labels): by the mark
   `(sig <sig>)` that every report title ends with, first among the 100 most recently updated open
   issues, then by GitHub issue search. Closed issues are never commented on; a new crash with a
   closed signature opens a new issue.

## CI self-test (release job, push to main only)
After the signed APK is built and uploaded, `.github/reports-selftest.sh` uses the same token to
create `[ci-selftest] <versionName> <sha> (sig 000000000000)` with the app's labels, checks the
labels were applied (warning if not: dedupe then runs on the title mark), finds the issue again,
comments, and closes it. Failure is an error annotation plus the job summary; the step is
`continue-on-error`, so it never holds back the APK. Signature `000000000000` is reserved for it.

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
- At most 3 a day per phone (rolling 24 h, counted when queued).
- Builds without the token (debug, PR) show the button disabled with «ارسال گزارش در این نسخه فعال نیست».

## Before public release
Add one line about automatic diagnostic reports to the privacy policy. Rotate the token each
release.
