# Backup & restore to Google Drive (0.2.6)

## User flow (nothing to configure)
1. Menu → «پشتیبان‌گیری و بازیابی» → «ورود با گوگل» (Credential Manager / Sign in with Google: pick an account, no registration).
2. Approve Google's consent screen for **drive.appdata only** (the app's hidden folder in the user's own Drive; no access to their files).
3. Done: daily automatic backup is ON (Wi-Fi/unmetered + charging + idle). If this account already has a backup from another phone or an earlier install, it is offered right away («بازیابی», one tap). With no backup yet and copies on the phone, the first backup starts at once.

## Encryption (zero-config)
- First backup creates a random 256-bit key and stores it in appDataFolder as `hamzad-key.json`; it is cached on the phone wrapped by an Android Keystore key. Same account on another phone = same key, nothing to type.
- Backup files (`hamzad-backup-YYYYMMDD-HHMMSS.hmzb`): chunked AES-256-GCM (1 MiB chunks, STREAM nonces, header as AAD; tampering/truncation rejected). Format: `clonecore/.../backup/BackupCrypto.kt`.
- Honest limit: with the default, the key sits next to the backups, so the backups are as private as the Google account. Optional «رمز اضافه» (off by default) wraps the key with PBKDF2-HMAC-SHA256 (310 000 iterations) + AES-GCM; PBKDF2 instead of Argon2 because it is built into Android/JVM (no native lib).
- Local file export («ذخیره در فایل», SAF): signed in → same account key; not signed in → a passphrase for that file.

## What a backup contains
Zip (inside the encryption): `manifest.json` first (format version, app version, device, date, clone list), then per copy `clones/<pkg>@<slot>/{data,de,ext}/…` = `blackbox/data/user/<slot>/<pkg>`, `data/user_de/<slot>/<pkg>`, external `Android/data/<pkg>`. Left out: cache, code_cache, lib, no_backup, symlinks. Not included: the apps (APKs) themselves and accounts added inside copies via the engine's account manager.

## Restore rules
- The phone's own app must be installed (copies run from it); missing apps are listed.
- A copy already on the phone in the same slot is never overwritten silently: choose «نسخه‌ی جدید» (next free slot), «جایگزین کن» (current data moved to `restore-safety/<time>/` first, never deleted) or «رد شوند».
- Apps that bind sessions to the device/Keystore may need a new login after restore.

## Developer setup (owner, once)
Google Cloud project `hamzad-518420`: Drive API enabled; OAuth consent screen with scope `.../auth/drive.appdata` (Testing → only listed test users can sign in until published); Android OAuth client for `com.velora.multiclone` + release SHA-1 `40:8A:8F:4B:86:3A:C0:81:3A:A9:BC:63:33:35:36:18:35:DD:B6:2A`; Web OAuth client whose ID is `hamzadWebClientId` in `gradle.properties` (override: env / Actions secret `HAMZAD_WEB_CLIENT_ID`; empty = Google part hidden, file export still works). Debug builds are signed with another key: add an Android client with the debug SHA-1 to test them.
