# پشتیبان‌گیری و بازگردانی همزاد (Backup & restore)

## برای کاربر

- **پشتیبان‌گیری کامل**: همه‌ی نسخه‌ها، داده‌شان، کلیدهای ورود (بازگردانی کامل حساب)، نامشان، رنگشان و «سنجاق» (پین) در یک پشتیبان رمزدار.
  با حساب گوگل: در پوشه‌ی پنهان همزاد در گوگل درایو؛ بدون حساب گوگل: یک فایل رمزدار روی گوشی.
- **بازگردانی کامل**: همه را برمی‌گرداند (از 0.2.11 رنگ و سنجاق هم: نسخه‌های سنجاق‌شده‌ی پشتیبان بعد از سنجاق‌های فعلی گوشی، به همان ترتیب پشتیبان؛ manifest: `color`، `pin`؛ `LookRestore`). داده‌ی فعلی نسخه‌ها پاک نمی‌شود؛ کنار گذاشته می‌شود و از
  «بازگشت به قبل از بازیابی» با «برگرداندن» قابل برگشت است.
- پشتیبان خودکار هر ۱۲ ساعت و چند دقیقه پس از افزودن هر نسخه (با هر اینترنتی: وای‌فای یا داده‌ی همراه — تصمیم مالک ۲۰۲۶-۱۲-۲۲؛ قبلاً فقط وای‌فای) با همین محتوا، بعد از ورود با گوگل روشن است.
- بازیابی فقط با حساب گوگل: بعد از «پاک کردن داده»، نصب دوباره یا روی گوشی تازه (حتی با پشتیبان گوگلِ گوشی خاموش)، ورود با همان حساب گوگل برای باز کردن پشتیبان‌ها کافی است. «کد بازیابی» راه دوم و اختیاری است.
- نسخه‌ای که برنامه‌ی اصلی‌اش از گوشی حذف یا بایگانی شده، با «نیاز به برنامه» در فهرست می‌ماند و از آن‌جا به فروشگاه می‌رود.
- «پیشرفته»: انتخاب یک پشتیبان خاص (جدید/جایگزین/رد)، فایل روی گوشی، کد بازیابی تازه، خروج از حساب.

## مدل امنیتی (خلاصه)

هر کاربر کلید تصادفی ۲۵۶ بیتی خودش را دارد که روی گوشی ساخته می‌شود؛ هیچ کلید یا رمز ثابتی در برنامه نیست.
کلید در Google Block Store گوشی، و از 0.2.10 (تصمیم مالک، ۱۴۰۵/۱۰/۰۱ = 2026-12-22) در پوشه‌ی پنهان همزاد در
گوگل درایو همان حساب هم نگه داشته می‌شود، تا بازیابی با حساب گوگل به‌تنهایی کار کند. یعنی پشتیبان‌های درایو به اندازه‌ی
خود حساب گوگل امن‌اند: هر کس به حساب گوگل (و همزاد) دسترسی داشته باشد، آن‌ها را باز می‌کند. فایل پشتیبانی که از درایو
بیرون برده شود، بدون آن حساب باز نمی‌شود. «کد بازیابی» اختیاری راه دوم است.

## Details (for developers / reviewers)

### Keys

- `Keyring` (clonecore): the account's random 256-bit AES keys, `SecureRandom` on the phone. `current`
  encrypts new backups; older keys only open older backups (e.g. the key of the pre-0.2.9-final plain
  `hamzad-key.json`).
- Drive appDataFolder holds `hz-k2.json` (`SecureEnvelope`): public key ids (8-byte truncated
  SHA-256 of a domain-separated key) and, since 0.2.10, **`escrow`** plus any of the older ones:
  - `escrow` (owner's decision 2026-12-22, "restore must work with the Google account alone"):
    the keyring sealed with AES-256-GCM under a random 256-bit key kept in the same file
    (AAD = format, current id, ids). It makes the Drive backups exactly as private as the Google
    account (the appDataFolder is private to Hamzad's OAuth client; the user's own Drive UI does
    not show it). It survives «Clear storage», uninstall/reinstall and a new phone with phone
    backup off, which Block Store alone does not. New key files always get it; a key file made
    before 0.2.10 gets it the first time a phone holds the keyring (Google sign-in
    `ensureEscrow`, any backup or restore). A key file that this phone cannot open (pre-0.2.10,
    Block Store gone, no escrow yet) still asks for its recovery code once, then gets the escrow.
  - older places:
  - `blockStore: true` — the keyring is in Google Block Store, key `hamzad.backup.keyring.v2`,
    stored with `setShouldBackupToCloud(true)` **only when** `isEndToEndEncryptionAvailable()` is
    true (screen lock set, Android 9+). Readable only by this app (package + signing certificate);
    restored by Google's own phone restore (or reinstall with Google backup on); **or**
  - `recovery`: the keyring sealed with AES-256-GCM under `Argon2id(recovery code)`
    (m = 64 MiB, t = 3, p = 1, 16-byte salt, parameters stored), AAD = format, current id, ids.
  Both can be present («ساخت کد بازیابی تازه» adds/replaces the code wrap).
- Where the keyring is looked for (`KeySources`, JVM-tested): this phone's cache → Block Store →
  Drive escrow → recovery code (asked only with a screen; the automatic backup never asks).
- Since 0.2.10 no recovery code is forced (before: on phones without E2EE one was generated and had
  to be saved). «ساخت کد بازیابی تازه» adds one (24 Crockford-base32 characters = 120 bits), and
  the escrow is kept when it does. The one-time "make a recovery code" prompt after a backup is
  skipped when the key file has the escrow (its reason, a key only in Block Store, is gone).
- On this phone the keyring is also cached in SharedPreferences, wrapped by a non-exportable
  AES-GCM key in this phone's Android Keystore (`BackupPrefs.cacheBlob`).

### Files

- `.hmzb` format v1 (BackupCrypto): header `HMZB | 1 | keyMode | key info | nonce prefix | chunk size`,
  then chunked AES-256-GCM ("STREAM"): nonce = prefix | index | last, AAD = the whole header;
  reordering, truncation or tampering fails.
  - keyMode 1: key id of a keyring key;
  - keyMode 3: Argon2id parameters + salt (local files made without a Google account; recovery code);
  - keyMode 2 (PBKDF2-HMAC-SHA256): read only, for files made before 0.2.9 final.
- The manifest (app names, copy names, sizes, phone model) is inside the encrypted stream.
- Drive names are random (`hz-b-<24 hex>.bin`); Drive appProperties carry only format, time,
  kind, this install's random id and the copy count (no model, no app version, no app names).

### What «بازیابی کامل» brings back (0.2.10)

Per copy, inside the encrypted archive: `data`, `de`, `ext` (minus cache, code_cache, no_backup,
lib, links), its name (label), its software keystore keys (`keys/softkeys.bin`, «بازگردانی کامل
حساب») and, new, its own AccountManager accounts (`keys/accounts.bin`, engine `AccountsCodec`:
name, type, password, user data, auth tokens, visibility; only the account types the copy's own
app authenticates; own versioned format, not an Android Parcel, so it opens on another Android
version). Old app versions ignore the accounts entry. Launcher shortcuts are not stored: they
point at pkg@slot and work again once the copy is back (or are re-added from the copy screen).

Honest limits: a key an app made in the phone's hardware keystore before full restore was on
(or one bound to the screen lock / fingerprint / attestation) cannot be exported, so that app
signs in once after a restore (listed on the backup screen). Apps whose server binds the session
to the device (some banking / Google sign-in) may ask again.

### What is not in a backup, and why: `no_backup`

Each copy's `no_backup` folder (and `cache`, `code_cache`) stays out of every backup on purpose
(owner-approved 2026-12-22). Apps keep their per-install identity there (Firebase installation
id / FCM registration, Google Play services' instance id, many SDKs' device ids) — Android's own
backup skips it for the same reason. Restoring it into a second copy (AS_NEW_COPY) or onto another
phone would give two copies the same device identity: push messages go to only one of them,
servers see one device flip between two, and some apps log both out. Without it, a restored copy
registers as a new install and keeps its account (data, keys, accounts are restored).

### Copy colors and pins (#9)

PR #9 (ui/hamzad-polish, «رنگ نسخه» / «سنجاق», `CloneLook`) is not in this branch. Once #9 is
merged after #13, a copy's color and pin should be stored per copy in the backup manifest next to
its `label` and put back on restore (same rule as the name). Not done here: #9's code is not on
this branch's base; to be added on whichever branch merges second.

### Copies that vanish (0.2.10)

A copy runs from the phone's own app (`installBySystem`). When that app is uninstalled, archived
(Android 15+ / Play «auto-archive» of apps that are not opened — likely for an original that is
only used through its copy) or mid-update, the engine does not load the copy and the live list
drops it, although nothing of it is deleted (`Settings.updatePackageLP` keeps the files). Now:
- such a copy stays in the list (home, «کلون‌های من», stats) as «نیاز به برنامه» when its phone
  app is uninstalled or archived (`CloneList.withMissingApps`); its card opens the store that
  installed the app (remembered while it was installed; Bazaar / Myket / Play / other, then any
  market:// handler, then Google Play on the web, `StoreLinks`) to reinstall / unarchive it. The
  card has no delete; nothing is ever removed from the saved list (the engine keeps package.conf);
- it is also reported once in the notifications with the reason (main screen);
- backups include every copy saved on disk, not only the loaded ones (before, a hidden copy was
  left out of automatic backups and pruning then removed the older backups that had it);
- reinstalling / un-archiving the phone's app brings the copy back with its data.
Uninstalling Hamzad itself or «Clear storage» in Android settings does delete every copy (Android
removes the app's private folder): only a backup brings them back.

### First launch

Once, on the first start of a build with the Google part configured and no account: an offer to
sign in with Google (turns on the automatic backup) with «فعلاً نه». Debug (smoke) builds skip it
unless started with `--ez first_run_offer true`.

### Migration (older installs)

- First backup after the update: the old key file is opened (plain, or with its passphrase), its key
  goes into the new keyring next to a **new** current key, and `hz-k2.json` is written. New backups
  use the new key only. The old `hamzad-key.json` is **not deleted** (owner rule); while it exists,
  backups made before the update are only as private as the Google account. Removing it is a
  separate, explicit decision (old backups stay readable through the keyring either way).
- Old backup files keep their old names until they are pruned or removed by the user.

### What it protects against / what it does not

- Someone with only a backup file (copied out of Drive, an exported file): cannot open it without
  the Google account (Drive escrow) or the recovery code / Block Store.
- Someone signed in to the Google account with Hamzad: CAN open the Drive backups (0.2.10, owner's
  decision: restore with the Google account alone). Protect the Google account (2-step
  verification).
- Lost phone + no Google restore + no recovery code: since 0.2.10 the Google account alone brings
  everything back. Local backup files (no Google) still need their recovery code.
- A phone that is unlocked and in someone else's hands is out of scope (as for every app).

## 0.2.21: no buttons (owner)
- Signing in with Google is the only step. Right after it, `AutoRestore` checks the account's Drive
  appDataFolder for an earlier Hamzad backup and restores it with no tap; the sign-in screen shows
  one status line («در حال بازیابی اطلاعات قبلی…» → «اطلاعات قبلی بازیابی شد»).
- Guard (`core/backup/AutoSync`, table tests): empty phone → every copy of the newest backup comes
  back; phone already has copies → **merge**: only the backup's copies whose app + slot are free here
  come back, nothing on the phone is replaced or moved aside; newest backup made by this same
  install → nothing; no backup → nothing (the first backup is queued when copies exist).
  Once per account per install; unfinished runs (no network, app closed, recovery code needed)
  resume at the next app start / sign-in screen; copies an interrupted run had made are restored
  again, not skipped; a run that keeps failing stops after 3 tries (reported as `auto-restore-failed`).
- Backups: always on while signed in (the switch, «پشتیبان‌گیری کامل», «بازگردانی کامل», the Drive
  list, file export/import are gone): every 12 h and a few minutes after copies are added, deleted
  or renamed; WorkManager, any network, no battery exemption (works with Samsung «بهینه»). Held
  while the sign-in restore is unfinished.
- Guest («ادامه به‌عنوان مهمان»): straight to the main screen; no backup / restore entry anywhere
  (settings show only «ورود با حساب گوگل»; the copy detail hides «بازگردانی کامل حساب»).

## 0.2.22: «پشتیبان رمزدار» (off-device, password) — branch fix/offdevice-backup

**برای کاربر.** ⚙ تنظیمات → «پشتیبان‌گیری و بازیابی» (برای همه، حتی مهمان). کاربر یک رمز انتخاب می‌کند
(اختیاری: یادآور رمز) و یک یا هر دو جا را روشن می‌کند: «پوشه‌ی گوشی» (انتخاب پوشه با انتخابگر سیستم، مثلاً
Documents) و «اتصال Google Drive» (پوشه‌ی پنهان همزاد در درایو خود کاربر). نسخه‌ها، داده‌شان، کلیدها و حساب‌های
داخلشان رمزدار ذخیره می‌شوند و بعد از حذف همزاد (پوشه‌ی گوشی) یا ریست کارخانه / گوشی تازه (درایو) با همان رمز
برمی‌گردند. رمز فراموش‌شده قابل بازیابی نیست؛ هیچ کس دیگر (حتی ما) نمی‌تواند پشتیبان را باز کند.

- Format: the existing backup archive, encrypted with header mode 4 = password: Argon2id
  (64 MiB, 3 passes, parallelism 1; params + 16-byte salt in the header, optional hint in clear),
  AES-256-GCM chunks as before (`BackupCrypto.KeySpec.Password` / `PasswordKey`). A wrong password
  fails the first chunk's tag → `WrongPassword`, nothing is read or changed.
- The phone keeps only the **derived key** (salt + params + key, app-private prefs), never the
  password, so the automatic backup runs without asking. Restoring on a phone with no password yet
  makes the restore password the backup password (backups continue after a reinstall).
- Places (`SafeSync`): phone folder via SAF (persisted tree permission; files `hamzad-safe-<utc>-<install>.hmzb`)
  and Drive appDataFolder (scope `drive.appdata` only; names random, appProperties `hmzPw=1`).
  The same file goes to every place set up; 5 newest per install are kept per place.
- Automatic: once a day while charging and 10 min after copies are added / deleted / renamed
  (`SafeBackupWorker`, WorkManager). Only when a password key and a place exist.
- Restore never replaces a live copy: each chosen copy goes to its own slot if free, otherwise to the
  lowest free slot (`SafeBackup.plan`); copies whose phone app is missing are listed, not restored.
- First run after (re)install with no copies: if a backup is found in the folder / Drive, one
  dialog offers «بازیابی» (`SafeRestoreOffer`). Debug builds show it only with the extra `safe_offer`.
- Trash retention (30 days) and the 0.2.21 Google-account backup are unchanged.

**Owner setup for Drive (Google Cloud project hamzad-518420):** enable *Google Drive API*;
OAuth consent screen → add scopes `.../auth/drive.appdata`, `email`, `openid`; add test users while
in Testing; Android OAuth client for `com.velora.multiclone` with the **release signer SHA-1**
(the debug SHA-1 too for debug builds). Without it «اتصال Google Drive» fails; the phone folder
works without any setup.

**Tests.** clonecore `SafeBackupTest`, `SafeSyncTest` (unit). Emulator: `.github/offdevice.sh`
(`delete-wipe.yml`, job `offdevice`, API 33/35/36/37): backup to `/sdcard/Documents/HamzadSmoke`
(debug-only MANAGE_EXTERNAL_STORAGE via appops) → tokens/account/password not readable in the file →
`adb uninstall` keeps the file → reinstall: wrong password restores nothing; right password restores
both copies with login + account + password; restoring again lands in a free slot; automatic backup
with the remembered key. Not covered: the SAF picker UI, real Google Drive, a real factory reset.
