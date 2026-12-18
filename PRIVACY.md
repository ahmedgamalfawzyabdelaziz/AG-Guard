# الخصوصية — Privacy

## بالعربية

AG-Guard مصمم ليعمل كله على هاتفك:

- **لا حساب، لا تحليلات، لا تتبّع، لا إعلانات.** لا يُجمع ولا يُرسل أي
  سجل تصفح أو نطاقات زرته أو محتوى صفحات.
- الفلترة تتم محليًا عبر VPN على الجهاز نفسه؛ لا يوجد خادم وسيط تمر
  عبره حركة الشبكة، ولا يتغير عنوانك على الإنترنت.
- العدّادات وسجل النطاقات المحجوبة تُحفظ **في الذاكرة فقط** وتختفي
  بإيقاف الحجب أو إغلاق التطبيق. لا تُكتب أي روابط أو سجل تصفح على القرص.
- الاتصالات الصادرة الوحيدة من التطبيق نفسه:
  1. تنزيل قوائم الفلترة من مصادرها الرسمية (وتحديثها كل 24 ساعة أو
     يدويًا) — طلب ملف عام، بلا أي معرّف للمستخدم.
  2. فحص/تنزيل تحديث التطبيق من صفحة إصدارات المشروع — بلا أي معرّف،
     وبدون أي توكن داخل التطبيق.
- شهادة فحص HTTPS تُولَّد على جهازك فقط؛ مفتاحها الخاص لا يغادر الجهاز
  ولا يُصدَّر أبدًا، ويُحفظ مشفّرًا بمفتاح Android Keystore. فك
  التشفير للفحص يتم محليًا ولا يُسجَّل أي URL أو محتوى.
- تقرير التشخيص القابل للمشاركة من شاشة السجل يحتوي معلومات
  التطبيق/الجهاز والعدّادات فقط — بدون نطاقات أو روابط أو سجل تصفح —
  ولا يُرسل إلا إذا شاركته بنفسك.
- خادم SOCKS الداخلي يرتبط بـ `127.0.0.1` فقط، بمنفذ عشوائي وكلمة سر
  عشوائية لكل جلسة، فلا تستطيع تطبيقات أخرى على الجهاز استخدامه.
- `allowBackup=false`: لا تُنسخ بيانات التطبيق احتياطيًا.
- قائمة التطبيقات لشاشة الاستثناء تُقرأ باستعلام ضيّق
  (MAIN/LAUNCHER) وتبقى على الجهاز؛ لا تُرسل لأي مكان.

المشروع مفتوح المصدر بالكامل (Apache-2.0)؛ يمكن لأي شخص مراجعة الكود
والتحقق من كل ما سبق.

## English

AG-Guard is designed to run entirely on your phone:

- **No account, no analytics, no tracking, no ads.** No browsing history,
  visited domains, or page content is collected or sent anywhere.
- Filtering happens locally through an on-device VPN; there is no relay
  server your traffic passes through, and your internet address does not change.
- Counters and the blocked-domain log live **in memory only** and vanish
  when blocking stops or the app closes. No URLs or browsing history are
  ever written to disk.
- The app's only outgoing connections of its own:
  1. Downloading filter lists from their official sources (auto-update
     every 24 hours, or manually) — a public file request with no user
     identifier.
  2. Checking/downloading app updates from the project's Releases page —
     no identifier, and no token embedded in the app.
- The HTTPS-inspection certificate is generated on your device only; its
  private key never leaves the device, is never exported, and is stored
  encrypted with an Android Keystore key. Inspection decryption is local
  and no URL or content is logged.
- The shareable diagnostics report from the Log screen contains only
  app/device information and counters — no domains, URLs, or browsing
  history — and is sent only if you share it yourself.
- The internal SOCKS server binds to `127.0.0.1` only, with a random
  port and random per-session password, so other apps on the device
  cannot use it.
- `allowBackup=false`: app data is not backed up.
- The app list for the exclusion screen is read with a narrow
  MAIN/LAUNCHER query and stays on the device; it is sent nowhere.

The project is fully open source (Apache-2.0); anyone can audit the code
and verify all of the above.
