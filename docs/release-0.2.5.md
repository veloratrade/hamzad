## همزاد ۰.۲.۵ (versionCode 8) — آزمایشی: پایداری نسخه‌ها با سرویس‌های گوگل، روی طراحی جدید ۰.۲.۴

ترکیب شاخهٔ `fix/gms-attribution` با main (8d5bbe0، طراحی جدید ۰.۲.۴). ظاهر، آیکون و متن‌ها همان main است.
versionCode 8 چون ۰.۲.۴ (vc7) روی گوشی مالک نصب است. منتشر/تگ نشده.

### از گزارش‌های خطای گوشی (Samsung SM-A266B، اندروید ۱۷، نسخهٔ ۰.۲.۴)
- **getUidProcessState → null:** در GMS داخل نسخه «Expected to unbox a 'int'» و کرش هر ~۶ ثانیه. حالا
  هر نتیجهٔ هوک با نوع برگشتی متد چک می‌شود (SafeReturn، یک جای مرکزی برای همهٔ پراکسی‌ها) و
  «پیش‌فرض امن» دیگر null برای int یا Boolean برای شیء نیست.
- **uid مجازی به سیستم واقعی:** Process.myUid() داخل نسخه uid مجازی است؛ getUidProcessState و
  getNetworkInfoForUid (Cronet در Play Store، دانلود) با uid دیگری صدا زده می‌شدند → SecurityException
  (PACKAGE_USAGE_STATS / NETWORK_STACK). حالا برای این متدها uid خود نسخه = uid همزاد (HostIdentity).
- **ProxyService با Intent خالی** (راه‌اندازی دوبارهٔ اندروید بعد از کرش) → NPE و کرش؛ حالا رد می‌شود.
- **createService قبل از bind یا برای بستهٔ دیگر** (سرویس Play Store در پروسهٔ GMS → ClassNotFound؛
  AppBindData null → «Unable to bind») → فقط همان سرویس رد می‌شود، پروسه زنده می‌ماند. سابقهٔ پروسهٔ
  مرده دیگر به‌کار نمی‌رود و یک اسلات p<N> فقط یک سابقه دارد.
- **provider خود GMS در نسخه** (AppDoctorProvider) به GMS واقعی گوشی می‌رفت → Permission Denial؛
  وقتی GMS/Play/GSF در اسلات نصب است، providerهایشان داخل موتور حل می‌شوند.
- **حلقهٔ کرش:** پروسه‌ای از نسخه که پشت سر هم زود می‌میرد، بعد از ۳ بار ۵، ۱۰، ۲۰ ... تا ۱۰ دقیقه صبر
  می‌کند (ProcessGuard)؛ باز کردن نسخه توسط کاربر این را برای همان برنامه برمی‌دارد.
- **خطای خود کد هوک** (NPE، cast، ...) دیگر پروسه را نمی‌کشد؛ همان فراخوانی اصلی انجام می‌شود.
- **فهرست نسخه‌ها از دیسک:** صفحهٔ اصلی فوراً نسخه‌های ذخیره‌شده روی دیسک را نشان می‌دهد (بدون
  موتور) و بعد فهرست زنده جایگزین می‌شود؛ اگر موتور جواب ندهد، نسخه‌ها روی صفحه می‌مانند.
- **اتصال به موتور:** بعد از onBindingDied دوباره bind می‌شود؛ اگر ‎:black‎ اصلاً نباشد، bind دوباره آن را
  راه می‌اندازد.

### هنوز باز (در CI و گزارش نهایی)
- دانلود/اشتراک‌گذاری داخل نسخه‌ها، AdServices، «Calling uid ... doesn't match source uid» بین دو
  پروسهٔ نسخه، تست ۵–۱۰ دقیقه‌ای.

### دانلود و اشتراک‌گذاری داخل نسخه‌ها (گزارش مالک)
- **DownloadManager و فایل‌های انتخاب‌شده:** providerهای سیستمی گوشی («downloads»، اسناد
  externalstorage/media/downloads، photo picker و هر provider برنامهٔ سیستمی که داخل موتور نصب نیست)
  داخل نسخه به هیچ چیز نمی‌رسیدند → enqueue و بازکردن فایل انتخاب‌شده شکست می‌خورد. حالا به provider
  واقعی گوشی می‌روند (با هویت همزاد). ستون notificationpackage / owner_package_name هم نام همزاد می‌گیرد.
- **پوشه‌های مشترک:** Download، Documents، DCIM، Movies، Music، Recordings، Ringtones (مثل Pictures)
  داخل نسخه همان پوشه‌های واقعی گوشی‌اند؛ قبلاً دانلودِ نوشته‌شده توسط سیستم در Download واقعی بود ولی
  نسخه آن را در sdcard خصوصی خودش می‌جست.
- **ارسال/اشتراک:** URIهای FileProvider خود برنامهٔ داخل نسخه، وقتی intent به برنامهٔ واقعی می‌رود
  (data، EXTRA_STREAM، ClipData، chooser)، به FileProvider همزاد برای همان فایل تبدیل و مجوز خواندن
  داده می‌شوند (OutgoingUris).
- CI: داخل نسخه دانلود با DownloadManager و HttpURLConnection به Download، درج MediaStore، و ACTION_SEND
  به یک Activity واقعی (ShareSinkActivity، فقط debug) که فایل را می‌خواند؛ و soak شش‌دقیقه‌ای GMS.
- ارتقا در CI: 0.2.2 → 0.2.3 → 0.2.4 موقت (3f36732) → 0.2.5.
