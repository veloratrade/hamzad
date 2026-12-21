# همزاد (Velora Hamzad)

Formerly «چندتایی» / MultiClone (renamed in 0.2.3; applicationId `com.velora.multiclone`, keystore and
data paths unchanged, so 0.2.3 installs over 0.2.2 and keeps every copy).

Android app (Persian, RTL) that runs several independent copies of an installed app or game —
like Parallel Space / App Cloner — mainly to play one game with several accounts.

**How it works for the user:** «افزودن نسخه» → pick an installed app → type or step the number
(e.g. ۳) → «افزودن». Each copy lives in its own virtual user, so data, accounts and saves are
separate. The main screen lists every copy with «اجرا», «میانبر» (pinned home-screen shortcut with
the copy number on the icon) and «حذف».

## Structure
| Module | What |
|---|---|
| `app/` | UI (`com.velora.multiclone`), Kotlin, Views + Material 3, forced RTL |
| `clonecore/` | Pure-Kotlin logic with JVM tests: count parsing (Persian/Arabic digits), slot planning, naming, shortcut ids, search |
| `Bcore/`, `black-reflection/`, `compiler/` | Virtualization engine from Blacks-BlackBox (Apache-2.0), see `NOTICE` |

Engine choice: Blacks-BlackBox (maintained Dec 2026, split-APK support, unit tests, validated on
Android 16) + the Android 17 `ParceledListSlice` fix from BlackBoxReborn. `targetSdk` is 28 on
purpose: the engine relies on the soft hidden-API policy Android applies to apps targeting 28.

## Release rule (owner, 2026-12-21) — read before handing anyone an APK
**Never hand an APK to the owner (or publish one) unless the emulator smoke passed on that exact
commit.** The smoke must: install a probe app, clone it, launch the clone (probe runs in a
`:pN` copy process), and upgrade over the previous released version keeping existing clones
(listed + launchable after upgrade). CI enforces it: in `.github/workflows/build.yml` the
`release` job (signed APK, artifact upload) `needs:` the `smoke` job, so a red smoke
means no APK. CI never creates a GitHub release or tag; publishing is the owner's call. Do not work around this (no local/side builds handed over, no removing the `needs:`).

Emulator smoke details: `.github/smoke.sh`, run on x86_64 google_apis emulators (API 33/34/35/36
and 37 = `android-37.0`; owner target is Android 13+; KVM on GitHub x64 runners) with an x86_64
debug build (`-PmcAbis=x86_64`, Dobby built from source).
Phases: `old` (v0.1.1 host, clone + launch, info) → `v020` (v0.2.0 over it, info) → `v021`
(v0.2.1 over it, launch, then background + list again, info) → `upgrade` (current over it with
`adb install -r`, old copy still listed, launches, and its private data — a run counter the probe
keeps in its files dir — survived) → `bgwait` (45 s in background, reopen: copy on screen and in
the engine list) → `killbg` (engine server `:black` SIGKILLed while backgrounded, reopen: copy
on screen, launches, data intact) → `killfg` (`:black` killed with the main screen in front, list
asked at once) → `freeze` (`am freeze --sticky` on `:black`, info) → `fresh` (add + launch a new
copy, own empty data) → `clean` (fresh install, clone + launch). Every host install must report
`Success` and the expected versionName.

Phase `rename` (0.2.3): rename the old copy, its shortcut is relabelled, the name survives a host
restart + reinstall and shows on the main screen, an empty name restores the default.
GMS smoke (0.2.3, `.github/gms-smoke.sh`, x86_64 **Google Play** images API 33–37): the probe run
as a normal app must get `GoogleApiAvailability` SUCCESS; a copy made by 0.2.1 (info: shows the
0.2.2 bug, SERVICE_MISSING), the same copy after upgrading to the current host, a relaunch, a new
copy and a clean install must all get SUCCESS with the same GMS / Play Store signing certificate
as the phone's.

Google Play services in copies (0.2.3): `GmsPolicy.plan` (clonecore) is the only decision of
which Google packages a slot gets — GSF, GMS, Play Store, each installed on its own; only a missing
GMS counts as failure. 0.1.1–0.2.2 installed ~16 Google packages all-or-nothing and rolled GMS
back whenever any of them failed, so copies never had Google Play services.

UI (0.2.3 redesign, owner-approved mockups; launcher icon unchanged): always-dark midnight
indigo theme with violet/gold glow (`bg_hamzad`), frosted-glass cards (icon + number badge, name,
running status, «Google Play» chip when the copy's slot has GMS, ⋮ = rename / shortcut / delete),
gold «افزودن نسخه» button, gear → `SettingsActivity` (global Google switch, error report, about).
Tapping a card opens `CloneActivity`: name field (pencil), «اجرا», per-copy Google services
(applies to the copy's slot = every copy with that number), notifications on/off (the engine
server drops a muted copy's notifications), home-screen shortcut, storage used, delete. System
font (no font is bundled). The smoke test saves before/after screenshots in `smoke-out/screens/`.

Engine ABI check (0.2.3): `AbiUtils` accepts the device's own ABIs for the engine's bitness
(`Build.SUPPORTED_64/32_BIT_ABIS`); on ARM phones that is unchanged, on x86_64 emulators it no
longer rejects x86_64 packages such as the image's Google Play services.

Copy names (0.2.3): long-press a copy → «تغییر نام». Stored by `CloneLabels` (Bcore) in
`blackbox/system/clone-names/<pkg>@<slot>`, removed with the copy; shown in the list, the
shortcut (`ShortcutManagerCompat.updateShortcuts`), recents (task description) and as the sub-text
of the copy's notifications.

Engine server lifetime (0.2.2): the main and copy processes bind `KeepAliveService` (runs in
`:black`) so Android ranks `:black` like its visible clients and restarts it if killed; the main
process checks the server with a real query before every engine task and recovers it (fresh
binders → provider poke → restart `:black`); a failed list shows an error + retry, never "no
copies"; a copy process whose server died ends itself (see `EngineLink.kt`).
Limit: the shipped release APK is arm-only and is not itself run on the emulator; the smoke runs
the same code built for x86_64. When the previous release changes, update the tags in the
`Build previous hosts` step (and the phases in smoke.sh).

## Build
CI (`.github/workflows/build.yml`) runs the JVM tests, builds a signed release APK
(`MultiClone-<version>.apk`, arm64-v8a + armeabi-v7a), verifies it with `apksigner`, and uploads it
as the `MultiClone-apk` workflow artifact (no GitHub release/tag). Signing secrets: `MC_KEYSTORE_B64`,
`MC_STORE_PASSWORD`, `MC_KEY_ALIAS`, `MC_KEY_PASSWORD`.

Local: `./gradlew :clonecore:test :app:assembleRelease` (needs Android SDK + NDK 28.2.13676358, JDK 21).

## Known limits
- Apps with Play Integrity / strong anti-cheat / virtual-environment detection may refuse to run or flag the account.
- Google sign-in inside copies may fail (no GMS inside the engine by default). Banking apps: not supported.
- Copies run the code of the installed original, so the original must stay installed. When the original updates, the engine re-links its copies to the new version on its next start (keeps data; untested on device).
- Privacy: the upstream engine's remote crash-log upload is disabled in this repo.
