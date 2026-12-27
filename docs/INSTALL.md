# دليل التثبيت — Install guide

دليل بسيط خطوة بخطوة، من غير أي خبرة تقنية. النسخة الإنجليزية أسفل.
A simple step-by-step guide, no technical experience needed. English below.

---

## بالعربية

### قبل ما تبدأ

- تحتاج هاتف أندرويد 8.0 أو أحدث.
- لا تحتاج Root ولا حسابًا ولا دفع أي شيء.
- AG-Guard يعمل كـ«VPN محلي» على هاتفك نفسه فقط: لا يرسل تصفحك لأي
  خادم، ولا يغيّر عنوانك على الإنترنت. أندرويد يسمّيه VPN لأنه الطريقة
  الرسمية الوحيدة لفلترة حركة الشبكة بدون Root.

### الخطوة 1: تنزيل التطبيق

1. افتح صفحة **Releases** في مستودع المشروع على GitHub.
2. نزّل أحدث ملف اسمه ينتهي بـ `arm64-v8a.apk` (يناسب معظم الهواتف
   الحديثة). لو لم يثبت أو ظهرت رسالة عن المعمارية، نزّل النسخة
   `universal` بدلًا منه (تدعم armeabi-v7a وx86_64؛ معمارية x86
   ‏32-bit غير مدعومة).

### الخطوة 2: التثبيت

1. افتح الملف المنزّل من إشعار التنزيل أو من تطبيق «الملفات/التنزيلات».
2. قد يسألك أندرويد: «السماح بالتثبيت من هذا المصدر؟» — فعّل السماح
   للمتصفح أو مدير الملفات الذي نزّلت منه، ثم ارجع واضغط «تثبيت».
   هذا إذن عادي لأي تطبيق من خارج متجر Play، ويمكن إلغاؤه بعدها من
   إعدادات أندرويد ← التطبيقات ← الوصول الخاص ← تثبيت تطبيقات غير معروفة.
3. قد يظهر تحذير «Play Protect» عند التثبيت من خارج متجر Play.
   قبل المتابعة تحقق أنك نزّلت الملف من صفحة Releases الرسمية
   للمشروع، وقارن SHA-256 المنشور بملف `.sha256` المرافق، وتأكد
   أن اسم الحزمة هو `io.github.ahmedgamalfawzyabdelaziz.agguard`،
   ثم أكمل من حوار أندرويد إن أتاح ذلك. لا توقف Play Protect.

### الخطوة 3: تشغيل الحجب

1. افتح AG-Guard واضغط الزر الكبير **«تشغيل الحجب»**.
2. سيظهر طلب إذن VPN رسمي من أندرويد — اضغط «موافق/OK». من غير هذا
   الإذن لا يستطيع التطبيق فلترة أي شيء.
3. ستظهر أيقونة مفتاح صغيرة في شريط الحالة، وإشعار دائم أثناء العمل.
   هذا طبيعي ومطلوب من أندرويد.
4. جرّب فتح موقع تعرف أنه مليء بالإعلانات، ثم ارجع للتطبيق: عدّاد
   «المحجوب» يجب أن يزيد.

بهذا الحجب الأساسي يعمل في كل التطبيقات والمتصفحات. الخطوة التالية
اختيارية لكنها موصى بها للمتصفحات.

### الخطوة 4 (اختيارية وموصى بها): فحص HTTPS

بدون هذه الخطوة تُحجب الإعلانات على مستوى النطاق فقط. بها تُحجب أيضًا
الإعلانات والنوافذ المنبثقة داخل الصفحات المشفرة.

1. في التطبيق: **الإعدادات ← فحص HTTPS والشهادة المحلية**. الفحص
   متوقف افتراضيًا ولا تُنشأ أي شهادة قبل موافقتك.
2. اقرأ شرح النطاق ووافق، ثم اضغط إنشاء الشهادة (تُولَّد على هاتفك
   فقط، صالحة حتى سنتين، ولا تغادره أبدًا).
3. اضغط «حفظ الشهادة وفتح إعدادات التثبيت».
4. في شاشة أندرويد اختر ملف `AG-Guard-CA.crt` من مجلد التنزيلات،
   وأعطه أي اسم، واختر «شهادة CA» إن سُئلت عن النوع، وأكّد برقم
   قفل الشاشة إن طُلب.
5. ارجع للتطبيق وتأكد أن الحالة أصبحت «الفحص مفعّل».
6. أعد تشغيل المتصفح (أغلقه تمامًا وافتحه) حتى يلتقط الشهادة.

ملاحظات مهمة بصراحة:

- بعض التطبيقات (خصوصًا البنوك) ترفض أي شهادة إضافية. التطبيق يتجاوزها
  تلقائيًا غالبًا، وإن تعطّل تطبيق ما: استثنِه من «استثناء التطبيقات»
  أو أوقف فحص HTTPS بضغطة واحدة من الإعدادات.
- لا تثبّت أبدًا شهادة CA من أي مصدر آخر يدّعي أنه AG-Guard. الشهادة
  الصحيحة الوحيدة هي التي يولّدها التطبيق على هاتفك.
- حذف الشهادة في أي وقت: من التطبيق، وأيضًا من إعدادات أندرويد ←
  الأمان ← بيانات الاعتماد الموثوقة/شهادات المستخدم.

### الخطوة 5: إعدادات مفيدة (اختيارية)

- **التشغيل عند بدء الجهاز:** مفعّل افتراضيًا؛ يبدأ الحجب مع كل إقلاع.
  لضمان أقوى: إعدادات أندرويد ← الشبكة ← VPN ← AG-Guard ← فعّل
  «VPN دائم التشغيل». لكن **لا تفعّل** «حظر الاتصالات بدون VPN» إن
  كنت تستثني تطبيقات، لأنه يقطع عنها الإنترنت (هي تتجاوز الـVPN قصدًا).
- **البطارية:** إن كان هاتفك يقتل التطبيقات في الخلفية بقوة، اسمح
  لـAG-Guard بالعمل دون قيود من إعدادات البطارية، وثبّته في قائمة
  التطبيقات الأخيرة إن توفر الخيار.
- **حماية الأسرة:** متوقفة افتراضيًا؛ فعّلها من الإعدادات ← الحماية
  إن أردت حجب المواقع الإباحية.
- **استثناء تطبيق:** الإعدادات ← استثناء التطبيقات، لتطبيق بنك أو
  لعبة بإعلانات مكافأة مثلًا. التطبيق المستثنى يخرج من الحجب تمامًا.
- **موقع انكسر أو زر لا يعمل؟** أضف نطاقه لقائمة السماح في الإعدادات؛
  قائمة السماح تتغلب دائمًا على كل قوائم الحجب.

### التحديث

من داخل التطبيق: الإعدادات ← تحديث التطبيق ← فحص الآن. التحديث يثبت
فوق النسخة الحالية ويحفظ إعداداتك وشهادتك واستثناءاتك. لا تحذف
التطبيق لتحديثه؛ وإن طلب المثبّت حذف النسخة القديمة فتوقّف ولا توافق،
فذلك يعني اختلاف التوقيع ويجب الإبلاغ عنه.

### إلغاء التثبيت

أوقف الحجب من التطبيق، احذف الشهادة المحلية إن ثبّتها (الخطوة 4)، ثم
احذف التطبيق كأي تطبيق عادي. لا تبقى أي بيانات أو إعدادات خلفه.

### حل المشاكل الشائعة

| المشكلة | الحل |
|---|---|
| زر التشغيل لا يفعل شيئًا | وافق على إذن الـVPN؛ إن رفضته سابقًا أعد المحاولة ووافق. وتأكد أنه لا يوجد VPN آخر يعمل (أندرويد يسمح بواحد فقط). |
| الإنترنت توقف كله | أوقف الحجب ثم شغّله. إن استمر: أوقف فحص HTTPS، وجرّب تحديث قوائم الفلترة من الإعدادات. |
| تطبيق بنك لا يعمل | استثنِه من «استثناء التطبيقات»، أو أوقف فحص HTTPS. |
| تطبيق مستثنى بلا إنترنت | أوقف «حظر الاتصالات بدون VPN» من إعدادات أندرويد ← VPN ← AG-Guard. |
| إعلانات ما زالت تظهر في تطبيق ما | إعلانات الطرف الأول من نفس نطاق المحتوى لا يمكن حجبها بقواعد النطاقات؛ وفعّل فحص HTTPS للمتصفحات. |
| الحجب يتوقف وحده | اسمح بالعمل دون قيود بطارية، وفعّل «VPN دائم التشغيل» (بدون «حظر الاتصالات بدون VPN» إن كنت تستثني تطبيقات). |

---

## English

### Before you start

- You need Android 8.0 or newer. No root, no account, nothing to pay.
- AG-Guard runs as a "local VPN" on your phone only: it does not send
  your browsing to any server and does not change your internet address.
  Android calls it a VPN because that is the only official way to filter
  network traffic without root.

### Step 1: Download

1. Open the project's **Releases** page on GitHub.
2. Download the newest file ending in `arm64-v8a.apk` (fits most modern
   phones). If it will not install or mentions architecture, use the
   `universal` build instead (armeabi-v7a and x86_64; 32-bit x86 is
   not supported).

### Step 2: Install

1. Open the downloaded file from the download notification or Files app.
2. Android may ask to "allow installs from this source" — allow it for
   the browser/file manager you downloaded with, then tap Install. This
   is normal for any app outside the Play Store and can be revoked later
   in Android Settings → Apps → Special access → Install unknown apps.
3. A Play Protect warning may appear when installing from outside
   the Play Store. Before continuing, make sure you downloaded
   from the project's official Releases page, compare the
   published SHA-256 in the matching `.sha256` file, and check the
   package name is `io.github.ahmedgamalfawzyabdelaziz.agguard`,
   then continue from Android's dialog if it offers that. Do not
   disable Play Protect.

### Step 3: Start blocking

1. Open AG-Guard and tap the big **Start blocking** button.
2. Approve Android's official VPN permission dialog. Without it the app
   cannot filter anything.
3. A small key icon appears in the status bar with a permanent
   notification while running. That is normal and required by Android.
4. Visit a site you know is full of ads, then check the app: the
   "Blocked" counter should go up.

Basic blocking now works in all apps and browsers. The next step is
optional but recommended for browsers.

### Step 4 (optional, recommended): HTTPS inspection

Without it, ads are blocked at domain level only. With it, ads and
popups inside encrypted pages are blocked too.

1. In the app: **Settings → HTTPS inspection & local certificate**.
   Inspection is off by default and no certificate is created before
   you agree.
2. Read the scope explanation and agree, then create the certificate
   (generated on your phone only, valid up to two years; it never
   leaves it).
3. Tap "Save certificate and open install settings".
4. In the Android screen pick `AG-Guard-CA.crt` from Downloads, give it
   any name, choose "CA certificate" if asked for the type, and confirm
   with your screen lock if prompted.
5. Return to the app and check the status says inspection is enabled.
6. Fully close and reopen your browser so it picks up the certificate.

Honest notes:

- Some apps (especially banking) reject any extra certificate. The app
  usually bypasses them automatically; if an app breaks, exclude it in
  "App exclusions" or turn HTTPS inspection off with one tap.
- Never install a CA certificate from any other source claiming to be
  AG-Guard. The only correct one is generated by the app on your phone.
- Remove the certificate anytime: in the app, and in Android Settings →
  Security → Trusted credentials / User certificates.

### Step 5: Useful settings (optional)

- **Start on boot:** on by default. For a stronger guarantee: Android
  Settings → Network → VPN → AG-Guard → enable "Always-on VPN". But do
  **not** enable "Block connections without VPN" if you exclude apps —
  it cuts their internet (they bypass the VPN on purpose).
- **Battery:** if your phone aggressively kills background apps, allow
  AG-Guard to run unrestricted and pin it in Recents if offered.
- **Family protection:** off by default; enable it in Settings →
  Protection to block adult sites.
- **Exclude an app:** Settings → App exclusions (a banking app or a
  rewarded-ads game, for example). Excluded apps leave blocking entirely.
- **A site broke or a button stopped working?** Add its domain to the
  allowlist in Settings; the allowlist always beats every block list.

### Updating

In the app: Settings → App update → Check now. Updates install over the
current version and keep your settings, certificate, and exclusions.
Never uninstall to update; if the installer asks to remove the old
version, stop and do not agree — that means the signature differs and
should be reported.

### Uninstalling

Stop blocking in the app, remove the local certificate if you installed
it (Step 4), then uninstall like any normal app. Nothing is left behind.

### Troubleshooting

| Problem | Fix |
|---|---|
| Start button does nothing | Approve the VPN permission; retry if you denied it before. Make sure no other VPN is running (Android allows only one). |
| All internet stopped | Stop blocking and start it again. If it persists, turn off HTTPS inspection and update the filter lists in Settings. |
| Banking app does not work | Exclude it in "App exclusions", or turn off HTTPS inspection. |
| Excluded app has no internet | Turn off "Block connections without VPN" in Android Settings → VPN → AG-Guard. |
| Ads still show in some app | First-party ads from the content's own domain cannot be blocked by domain rules; enable HTTPS inspection for browsers. |
| Blocking stops by itself | Allow unrestricted battery use and enable "Always-on VPN" (without "Block connections without VPN" if you exclude apps). |
