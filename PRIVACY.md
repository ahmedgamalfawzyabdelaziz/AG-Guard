# الخصوصية — Privacy

## بالعربية

AG-Guard مصمم ليعمل كله على هاتفك:

- **لا حساب، لا تحليلات، لا تتبّع، لا إعلانات.** لا يُجمع ولا يُرسل أي
  سجل تصفح أو نطاقات زرته أو محتوى صفحات.
- الفلترة تتم محليًا عبر VPN على الجهاز نفسه؛ لا يوجد خادم وسيط تمر
  عبره حركة الشبكة، ولا يتغير عنوانك على الإنترنت.
- سجل النطاقات المحجوبة الأخير يُحفظ **في الذاكرة فقط** ويختفي
  بإيقاف الحجب أو إغلاق التطبيق. أما العدّادات الإجمالية التراكمية
  (محجوب/مسموح/توفير تقديري، من غير أي نطاقات) فتُحفظ محليًا على
  الجهاز وتفضل موجودة لحد ما تمسح بيانات التطبيق (وتقدير التوفير
  تقدر تصفّره من لوحة الأرقام). وبشكل منفصل، مجاميع كل يوم لوحدها
  تُحفظ محليًا حتى 14 يومًا بس عشان تقرير آخر 7 أيام ومقارنته
  بالأسبوع اللي قبله، وبعدها تُحذف الأيام الأقدم. لا تُكتب أي روابط أو سجل
  تصفح على القرص. وبصمات SHA-256 (بدون أسماء) لمضيفات رفضت شهادة
  الفحص تُحفظ محليًا حتى 7 أيام حتى لا يتكرر فشل المصافحة بعد كل
  إعادة تشغيل.
- استعلامات DNS المسموحة تذهب لمحلّل شبكتك أولًا؛ ولا تُرسل لمحلّلات
  عامة (1.1.1.1 / 8.8.8.8) إلا إذا لم توفّر الشبكة محلّلًا أو فشلت كلها.
  الأسماء المحلية/الخاصة (جهاز على شبكتك، ‎.local/.lan/.home.arpa‎
  وأمثالها، والبحث العكسي عن عنوان خاص) لا تُرسل لمحلّل عام أبدًا،
  حتى لو فشل محلّل الشبكة أو غاب.
  Private DNS (DoT) وSecure DNS داخل المتصفح (DoH) قد يتجاوزان حجب DNS.
  التطبيق IPv4-only: على شبكة IPv6 حقيقية قد تمر حركة IPv6 خارج الفلترة.
- الاتصالات الصادرة الوحيدة من التطبيق نفسه:
  1. تنزيل قوائم الفلترة من مصادرها الرسمية (وتحديثها كل 24 ساعة أو
     يدويًا) — طلب ملف عام، بلا أي معرّف للمستخدم.
  2. فحص/تنزيل تحديث التطبيق من صفحة إصدارات المشروع — بلا أي معرّف،
     وبدون أي توكن داخل التطبيق.
- شهادة فحص HTTPS تُولَّد على جهازك فقط؛ مفتاحها الخاص لا يغادر الجهاز
  ولا يُصدَّر أبدًا، ويُحفظ مشفّرًا بمفتاح Android Keystore. فك
  التشفير للفحص يتم محليًا ولا يُسجَّل أي URL أو محتوى.
- تقرير التشخيص القابل للمشاركة من شاشة السجل يحتوي إصدار التطبيق
  وأندرويد والعدّادات فقط — بدون طراز جهاز أو نطاقات أو روابط أو سجل تصفح —
  ولا يُرسل إلا إذا شاركته بنفسك. وتقرير آخر 7 أيام القابل للمشاركة
  من لوحة الأرقام يحتوي مجاميع وتواريخ ونطاق التوفير التقديري فقط،
  من غير نطاقات أو أسماء تطبيقات.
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
- The recent blocked-domain log lives **in memory only** and vanishes
  when blocking stops or the app closes. Cumulative counter totals
  (blocked/allowed/estimated saving, with no domains) are stored
  locally on the device and stay until you clear the app's data (the
  saving estimate can also be reset from the dashboard). Separately,
  per-day totals are stored locally for up to 14 days only, for the
  last-7-days report and its comparison with the previous week;
  older days are then deleted. No URLs or browsing history are ever
  written to disk. SHA-256 hashes (no names) of hosts that rejected
  the inspection certificate are kept locally up to 7 days so the
  handshake failure
  does not repeat after every restart.
- Allowed DNS queries go to your network's resolver first; public
  resolvers (1.1.1.1 / 8.8.8.8) are contacted only when the network
  provides none or all of them fail. Local/private names (a device
  on your network, .local/.lan/.home.arpa and the like, reverse
  lookups for private addresses) are never sent to a public
  resolver, even when the network resolver fails or is absent. Private DNS (DoT) and in-browser
  Secure DNS (DoH) can bypass DNS blocking. The app is IPv4-only: on a
  genuinely dual-stack network, IPv6 traffic may pass outside filtering.
- The app's only outgoing connections of its own:
  1. Downloading filter lists from their official sources (auto-update
     every 24 hours, or manually) — a public file request with no user
     identifier.
  2. Checking/downloading app updates from the project's Releases page —
     no identifier, and no token embedded in the app.
- HTTPS inspection is off by default: no certificate is generated
  before you read the scope explanation and explicitly agree, and it
  activates only after you install the certificate manually in
  Android settings. The certificate is generated on your device only
  (new certificates are valid up to two years); its private key never
  leaves the device, is never exported, and is stored encrypted with
  an Android Keystore key. Inspection decryption is local and no URL
  or content is logged. You can turn inspection off or delete the
  certificate at any time.
- The shareable diagnostics report from the Log screen contains only
  app/Android versions and counters — no device model, domains, URLs, or browsing
  history — and is sent only if you share it yourself. After an
  update failure the update page offers the same file through the
  Android share sheet with a short editable message naming the app
  version, device model, and failure stage; you choose the recipient
  and review it before sending, and nothing is uploaded
  automatically. The shareable
  last-7-days report on the dashboard contains only totals, dates, and
  the estimated saving range — no domains or app names.
- The internal SOCKS server binds to `127.0.0.1` only, with a random
  port and random per-session password, so other apps on the device
  cannot use it.
- `allowBackup=false`: app data is not backed up.
- The app list for the exclusion screen is read with a narrow
  MAIN/LAUNCHER query and stays on the device; it is sent nowhere.

The project is fully open source (Apache-2.0); anyone can audit the code
and verify all of the above.
