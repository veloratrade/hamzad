# همزاد 0.2.4 (versionCode 7) — UI redesign

Branch `ui/hamzad-redesign`, on top of 0.2.3 (`fix/gms`, PR #2). **Depends on PR #2.**
Not merged, not tagged, no GitHub release: publishing is the owner's decision. A signed APK only
comes from CI's `release` job after the emulator smoke passed on API 33–37 on the same commit.

## What changed
- **Name:** «همزاد» / "Velora Hamzad" (launcher label, strings, About, error report). Unchanged:
  applicationId `com.velora.multiclone`, signing config / keystore, data paths, namespace, APK
  file name `MultiClone-<version>.apk`.
- **Launcher icon** (from `branding/android/res`): adaptive icon on a black background with no
  frame (`ic_launcher_background_goldframe` is not used), themed (monochrome) icon for Android 13+,
  legacy square and round mipmaps for mdpi–xxxhdpi (the square legacy icon regenerated on black
  without the gold frame of the kit's `ic_launcher.png`).
- **In-app logo:** the transparent gold Hamzad symbol (`res/drawable-nodpi/hz_symbol.png`, cut
  from `branding/hamzad-symbol-gold-transparent-1024.png`, no tile or frame; edges checked on black
  at 4× brightness). PNG rather than the SVG line version, because the mockup's logo is the glossy
  rendered symbol.
- **Main screen** per `design/mockups/hamzad-ui.png`: navy backdrop with gold/violet glows, header
  «همزاد» + logo + "Velora" (right) and ⚙ (left), glass cards (icon with blue number badge, status
  «در حال اجرا» / «متوقف», ⋮ menu «تغییر نام» / «میانبر» / «حذف», name, Google Play chip), gold
  «+ افزودن نسخه». List error keeps «تلاش دوباره» + «گزارش خطا» (never "no copies").
- **Copy detail** («جزئیات همزاد», new, per `design/mockups/ui-detail-dark.png`): icon with
  violet glow and gold number badge, name field (tap = «تغییر نام»), «اجرا», «تنظیمات نسخه»:
  - «سرویس‌های گوگل» = the existing app-wide setting «سرویس‌های گوگل در نسخه‌ها» (applies to every
    copy from its next start, same as the ⚙ menu); there is no per-copy Google setting.
  - «اعلان‌ها» = Hamzad's own Android notification permission (every copy posts as Hamzad); the
    switch shows it and opens Android's notification page for Hamzad.
  - «میانبر روی صفحهٔ اصلی», «فضای مصرفی» (size of the copy's data folders inside the engine),
    «حذف نسخه».
  - bottom bar: همزاد (back to the list), تنظیمات (⚙ menu), راهنما (About).
- **Font:** Vazirmatn 33.003 (Regular/Medium/Bold, SIL OFL 1.1) in `res/font`, licence in
  `assets/licenses/vazirmatn-ofl.txt`, About → «قلم وزیرمتن», NOTICE. Persian digits for numbers.
- Unchanged: pick app + search, count dialog, adding, launching, shortcuts, rename, delete,
  report dialog, About content, KeepAlive / EngineLink, Google services logic, engine modules.

## CI / smoke
- smoke.sh: new info-only screenshots (`smoke-out/screens/`): before = 0.2.1 host main screen with
  the copy; after = this build's main screen and copy detail (density 130 ≈ 394 dp).
  `.github/screens.sh` makes side-by-side composites with the mockups → artifact `screens-api<N>`.
- `ui_lists_copy` also accepts the copy's package as the icon's content-desc (0.2.4 cards do not
  print the package); every phase and the `release` job's `needs: [test, smoke, gms-smoke]` are
  unchanged.

## Not tested on a real phone
Everything visual on real hardware (glass/blur look, glows, font rendering on Samsung/Xiaomi
skins, themed icon on each launcher), the notification switch on OEM settings pages, storage size
on large copies, ⋮ popup placement on small screens.
