# چندتایی (MultiClone)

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
`release` job (signed APK, artifact upload, pre-release) `needs:` the `smoke` job, so a red smoke
means no APK. Do not work around this (no local/side builds handed over, no removing the `needs:`).

Emulator smoke details: `.github/smoke.sh`, run on x86_64 emulators (API 28/34/35/36, KVM on
GitHub x64 runners) with an x86_64 debug build (`-PmcAbis=x86_64`, Dobby built from source).
Phases: `old` (v0.1.1 host, clone + launch) → `v020` (v0.2.0 host over it, started once,
informational) → `upgrade` (current over it with `adb install -r`, old copy still listed, launches,
and its private data — a run counter the probe keeps in its files dir — survived) → `fresh` (add +
launch a new copy, which must start with its own empty data) → `clean` (fresh install, clone +
launch). Every host install must report `Success` and the expected versionName.
Limit: the shipped release APK is arm-only and is not itself run on the emulator; the smoke runs
the same code built for x86_64. When the previous release changes, update the tags in the
`Build previous hosts` step.

## Build
CI (`.github/workflows/build.yml`) runs the JVM tests, builds a signed release APK
(`MultiClone-<version>.apk`, arm64-v8a + armeabi-v7a), verifies it with `apksigner`, and publishes
a GitHub pre-release `v<versionName>` once per version. Signing secrets: `MC_KEYSTORE_B64`,
`MC_STORE_PASSWORD`, `MC_KEY_ALIAS`, `MC_KEY_PASSWORD`.

Local: `./gradlew :clonecore:test :app:assembleRelease` (needs Android SDK + NDK 28.2.13676358, JDK 21).

## Known limits
- Apps with Play Integrity / strong anti-cheat / virtual-environment detection may refuse to run or flag the account.
- Google sign-in inside copies may fail (no GMS inside the engine by default). Banking apps: not supported.
- Copies run the code of the installed original, so the original must stay installed. When the original updates, the engine re-links its copies to the new version on its next start (keeps data; untested on device).
- Privacy: the upstream engine's remote crash-log upload is disabled in this repo.
