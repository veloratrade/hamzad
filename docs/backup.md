# پشتیبان‌گیری و بازگردانی همزاد (Backup & restore)

## برای کاربر

- **پشتیبان‌گیری کامل**: همه‌ی نسخه‌ها، داده‌شان، کلیدهای ورود (بازگردانی کامل حساب) و نامشان در یک پشتیبان رمزدار.
  با حساب گوگل: در پوشه‌ی پنهان همزاد در گوگل درایو؛ بدون حساب گوگل: یک فایل رمزدار روی گوشی.
- **بازگردانی کامل**: همه را برمی‌گرداند. داده‌ی فعلی نسخه‌ها پاک نمی‌شود؛ کنار گذاشته می‌شود و از
  «بازگشت به قبل از بازیابی» با «برگرداندن» قابل برگشت است.
- پشتیبان خودکار روزانه (با وای‌فای، هنگام شارژ) با همین محتوا، بعد از ورود با گوگل روشن است.
- «پیشرفته»: انتخاب یک پشتیبان خاص (جدید/جایگزین/رد)، فایل روی گوشی، کد بازیابی تازه، خروج از حساب.

## مدل امنیتی (خلاصه)

هر کاربر کلید تصادفی ۲۵۶ بیتی خودش را دارد که روی گوشی ساخته می‌شود؛ هیچ کلید یا رمز ثابتی در برنامه نیست و
در درایو هیچ‌وقت کلید قابل‌استفاده‌ای نیست. کلید یا در Google Block Store (رمزنگاری سرتاسری با قفل صفحه‌ی گوشی)
نگه داشته می‌شود یا با «کد بازیابی» ۲۴ نویسه‌ای که فقط دست کاربر است (Argon2id + AES-256-GCM) قفل می‌شود؛
پس دسترسی به حساب گوگل به‌تنهایی برای باز کردن پشتیبان‌ها کافی نیست.

## Details (for developers / reviewers)

### Keys

- `Keyring` (clonecore): the account's random 256-bit AES keys, `SecureRandom` on the phone. `current`
  encrypts new backups; older keys only open older backups (e.g. the key of the pre-0.2.9-final plain
  `hamzad-key.json`).
- Drive appDataFolder holds `hz-k2.json` (`SecureEnvelope`): public key ids (8-byte truncated
  SHA-256 of a domain-separated key) and **either**
  - `blockStore: true` — the keyring is in Google Block Store, key `hamzad.backup.keyring.v2`,
    stored with `setShouldBackupToCloud(true)` **only when** `isEndToEndEncryptionAvailable()` is
    true (screen lock set, Android 9+). Readable only by this app (package + signing certificate);
    restored by Google's own phone restore (or reinstall with Google backup on); **or**
  - `recovery`: the keyring sealed with AES-256-GCM under `Argon2id(recovery code)`
    (m = 64 MiB, t = 3, p = 1, 16-byte salt, parameters stored), AAD = format, current id, ids.
  Both can be present («ساخت کد بازیابی تازه» adds/replaces the code wrap).
- Phones without E2EE (no screen lock, no Google Play services): a recovery code is generated
  automatically (24 Crockford-base32 characters = 120 bits), shown once with copy / share.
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

### Copies that vanish (0.2.10)

A copy runs from the phone's own app (`installBySystem`). When that app is uninstalled, archived
(Android 15+ / Play «auto-archive» of apps that are not opened — likely for an original that is
only used through its copy) or mid-update, the engine does not load the copy and the live list
drops it, although nothing of it is deleted (`Settings.updatePackageLP` keeps the files). Now:
- such a copy is reported once in the notifications with the reason (main screen);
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

- Someone with the Google account (or a copy of the Drive folder): cannot open new backups without
  the phone's Block Store (screen lock) or the recovery code.
- Lost phone + no Google restore + no recovery code: the backups cannot be opened by anyone,
  including Hamzad. Making a recovery code in «پیشرفته» is the safety net.
- A phone that is unlocked and in someone else's hands is out of scope (as for every app).
