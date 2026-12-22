# همزاد (Velora Hamzad)

Formerly «چندتایی» (MultiClone). Display name since 0.2.4: «همزاد» / "Velora Hamzad"; the
applicationId stays `com.velora.multiclone` (same signing key, same data), so it installs over
every earlier version.

Android app (Persian, RTL) that runs several independent copies of an installed app or game —
like Parallel Space / App Cloner — mainly to play one game with several accounts.

**How it works for the user:** «افزودن نسخه» → pick an installed app → type or step the number
(e.g. ۳) → «افزودن». Each copy lives in its own virtual user, so data, accounts and saves are
separate. The main screen (0.2.4: `design/mockups/hamzad-ui.png`) lists every copy as a glass card
(app icon + copy number, «در حال اجرا», Google Play chip when its slot has Google Play services);
tap a card = copy detail («جزئیات همزاد», `design/mockups/ui-detail-dark.png`: name/rename,
«اجرا», Google services, notifications, home-screen shortcut, storage used, «حذف نسخه»), tap the
icon = «اجرا», ⋮ = «تغییر نام» / «میانبر» / «حذف», ⚙ = settings (Google services in copies,
«گزارش خطا», «درباره»). Icon and branding: `branding/` (launcher icon = black background, no frame,
themed monochrome icon). Font: Vazirmatn (SIL OFL 1.1), Persian digits.

## 0.2.13 (versionCode 16)
0.2.12 plus: Bluetooth in copies, the rest of it. The copy's IBluetoothManagerCallback is
registered through a relay, so an IBluetooth delivered later by onBluetoothServiceUp (Bluetooth
switched on, or its process restarted, while the copy runs) is wrapped with the host identity like
the one from registerAdapter; IBluetoothGatt / IBluetoothScan (getBluetoothGatt / getBluetoothScan)
are wrapped too (API 33 smoke: "Calling uid: <host> doesn't match source uid" in IBluetoothGatt).
On API 33/34 a device-list call answers through a SynchronousResultReceiver: a refusal sent back
that way now also gives the copy an empty list (`BluetoothRefusal`, table-driven tests).
CI: the GMS smoke runs with Wi-Fi off (mobile data) so Play Store does not auto-update Google Play
services in the middle of the run; smoke.sh runs an adb command again only when adb never reached
the emulator ("device offline"), every other failure still fails (`.github/adb-retry.sh`, tested
by `.github/adb-retry-test.sh` in the Unit tests job). The release job still `needs:` the smoke.

«قابلیت اسکرول کردن برنامه‌ها»: the home grid shows every copy (was the first 4) and the home screen
scrolls through them. «انتخاب برنامه» redesigned: search box, sections «مورد علاقه» / «برنامه‌ها» /
«برنامه‌های سیستمی» in Persian alphabet order, real icons, «N نسخه» on apps that already have copies,
loading / no-apps / no-results states (`AppPicker`, table-driven tests). «مورد علاقه»: star an app
(☆ in the picker, long-press a picker row, or «مورد علاقه» in a copy's ⋮ menu); every copy of it
gets a ★ and is listed right after the pinned copies (pins keep their order; a pinned favorite
stays in its pin place); «کلون‌های من» has a «فقط مورد علاقه» filter (`Favorites`, tested).
Stored in the host's settings (kept across restarts/updates; not part of a copy backup).

## 0.2.12 (versionCode 15)
0.2.11 plus: Bluetooth in copies. Google Play services in a copy died on API 35/36 with
"Calling uid: <host> doesn't match source uid" from IBluetooth.getBondedDevices: the IBluetooth that
IBluetoothManager.registerAdapter hands out was not intercepted, so its AttributionSource left the
copy unchanged. `IBluetoothManagerProxy` replaces "bluetooth_manager" and wraps that IBluetooth, so
every call names the host package and uid like other services; a refused call that answers with a
device list gets an empty list (`BluetoothRefusal`, table-driven test). Not covered: an IBluetooth
delivered later by onBluetoothServiceUp (Bluetooth switched on while the copy runs).

## 0.2.11 (versionCode 14)
0.2.10 (PR #8) plus the copy-session, full-session-restore and undo-restore work (PRs #11, #12, #13:
per-copy keystore, account backup/restore, Drive key escrow, «نیاز به برنامه» copies, automatic
backup every 12 h on Wi-Fi or mobile data). Same signing key as 0.2.9/0.2.10, installs over them.

## 0.2.10
A copy's file writes into the phone's shared folders (Download, Pictures, ...) open the file, not
the folder (IOCore.redirectPath returned the black-list rule's folder -> EISDIR). Emulator smoke
`io` phase (API 33-37): inside a copy, DownloadManager, HttpURLConnection and MediaStore.Downloads
(.txt/.pdf/.apk) each save a file; adb must find it in the phone's real /sdcard/Download.

Also in 0.2.10 (engine): a phone provider whose process was not running yet (Android 12+ hands it
over later, `notifyContentProviderPublishStatus`) is now wrapped like every other provider
(`ProviderPublishWait`); before, a copy's first DownloadManager call reached a cold DownloadProvider
unwrapped and http downloads failed with error 1000 on API 33-35. Google Play services in a copy:
its own package in ISliceManager / INsdManager calls is reported as the host's (Nearby Sharing
"does not belong to"), and `statsmanager`, which the phone hides from ordinary apps, is a stand-in
that answers "unavailable" instead of a null (Play services crashed in StatsManager.removeConfig).

## 0.2.9
Bind guard for a copy's services/JobService (PR #10): a bind while the engine restarts is refused
and logged (`COMPONENT_REFUSED`) instead of crashing; no UI change. Details: `docs/release-0.2.9.md`.

## 0.2.8 home screen and logo v2
Home = `design/mockups/hamzad-home-v2.png` (black + gold): real stats (copyable apps, copies,
storage of all copies), «ساخت کلون جدید», up to 4 copy cards («اجرا», «مدیریت», ⋮) +
«مشاهده همه», tools (تنظیمات پیشرفته, آمار و گزارش‌ها, پاکسازی و مدیریت فضا, امنیت و حریم
خصوصی), bottom bar (اعلان‌ها = in-app events with unread badge, خانه, پروفایل = درباره), crown =
درباره, ☰ drawer. Logo v2 = the owner's framed gold tile (`branding/v2/README.md`). Details:
`docs/release-0.2.8.md`.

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

Screenshots (0.2.4, information only, never a gate): smoke.sh captures the main screen with the
copy listed for the previous host (0.2.1, right after phase `v021`) and for the current build
(after `upgrade`), plus the current build's copy detail screen (debug-only `ScreenSmokeActivity`),
at density 130 (≈394 dp, the mockups' width); `.github/screens.sh` puts them side by side with
`design/mockups` → artifact `screens-api<N>` (`compare-main-api<N>.png`, `compare-detail-api<N>.png`).

Google Play services in copies (0.2.3): `GmsPolicy.plan` (clonecore) is the only decision of
which Google packages a slot gets — GSF, GMS, Play Store, each installed on its own; only a missing
GMS counts as failure. 0.1.1–0.2.2 installed ~16 Google packages all-or-nothing and rolled GMS
back whenever any of them failed, so copies never had Google Play services.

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
