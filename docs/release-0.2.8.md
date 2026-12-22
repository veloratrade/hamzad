# همزاد 0.2.8 (versionCode 11) — صفحه‌ی اصلی جدید (طلایی) و لوگوی جدید

Branch `ui/hamzad-home-v2` (from main 8d5bbe0, 0.2.4). Draft PR to `main`; not merged, tagged or
released — that is the owner's call.

## Version number
0.2.5 (vc 8) is already the interim build on the owner's phone (see PR #4), PR #4 uses 0.2.6 (vc 9)
and draft PR #5 uses 0.2.7 (vc 10). This branch takes the next free pair: **0.2.8 / versionCode 11**,
so it installs over all of them. applicationId (`com.velora.multiclone`), signing key
(cert SHA-256 `89b0f117…0318fb`) and data paths are unchanged.

## What changed
- **Home screen** = `design/mockups/hamzad-home-v2.png`: black with gold flowing light; ☰ (left)
  and crown (right); hero with the new logo, gold «همزاد» and subtitle; gold-edged stats bar;
  gold pill «ساخت کلون جدید»; «کلون‌های من» + «مشاهده همه»; 2-column grid of glass cards (icon,
  name, green «فعال», ⋮, «اجرا», «مدیریت»); tools row; bottom bar with raised «خانه».
  Every element does something real:
  - stats: «برنامه نصب‌شده» = phone apps with a launcher icon that can be copied (same list as
    «انتخاب برنامه»); «کلون فعال» = number of copies; «فضای مصرفی» = bytes of all copies' private
    data (same measurement as the copy detail screen), Persian digits and units («۲٫۷ گیگابایت»);
  - grid shows up to 4 copies; «مشاهده همه» = «کلون‌های من» screen with every copy;
  - card: tap / «مدیریت» = copy detail («جزئیات همزاد»), «اجرا» = launch, ⋮ = تغییر نام / میانبر /
    حذف, long-press = تغییر نام; status «فعال» (copy installed) or «در حال اجرا» (running now);
  - tools: «تنظیمات پیشرفته» (Google services in copies, گزارش خطا, درباره), «آمار و گزارش‌ها»
    (copies, apps copied, storage total and per copy, last launch from Hamzad and launch count),
    «پاکسازی و مدیریت فضا» (storage + cache per copy, clear cache per copy or all, delete),
    «امنیت و حریم خصوصی» (optional «قفل همزاد» with the phone's own screen lock, privacy text);
  - bottom bar: «اعلان‌ها» = in-app list of events (copy created / deleted / renamed / cache
    cleaned, errors) with an unread badge; «خانه» = scroll to top; «پروفایل» = درباره (there is no
    account system); crown = درباره (there is no premium system);
  - ☰ = drawer with the same destinations (+ گزارش خطا, درباره).
- The list error state is kept: error text + «تلاش دوباره» + «گزارش خطا», never «نسخه‌ای نیست».
- **Logo v2** (owner, 2026-12-22: the framed gold tile, `branding/v2/`): in-app logo (home hero,
  drawer, About), launcher icon (adaptive: tile inside the 66 dp safe zone on black, so the gold
  frame stays whole under circle / squircle / rounded masks; legacy + round PNGs for all
  densities), themed monochrome icon = silhouette of the two squares + orbit, Play Store 512.
  Old branding files are kept.
- CI: logo preview sheet artifact; smoke screenshots of the new home and every new screen side by
  side with the mockup (information only); release job checks the signing certificate SHA-256.

## Not tested on a real phone
Everything above was only run on CI emulators (x86_64, API 33–37). See the PR description for the
manual test list.
