# قالب ملاحظات الإصدار — Release notes template

انسخ هذا القالب إلى `docs/releases/v<versionName>.md` مع كل إصدار،
واكتب النسخة المختصرة نفسها في
`fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt`
(500 حرف كحد أقصى لكل لغة).

Copy this template to `docs/releases/v<versionName>.md` for every release,
and put the same short version in
`fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt`
(max 500 characters per language).

قواعد ثابتة / Standing rules:

- لا ذكر لأي مواقع أو تطبيقات أو ألعاب بعينها جُرّب عليها، ولا بيانات
  أو لقطات حقيقية لمستخدم. / Never mention specific sites, apps, or
  games used for testing, and no real user data or screenshots.
- اذكر الحدود بصراحة إن وجدت. / State limits honestly when they exist.
- العربية أولًا ثم الإنجليزية، بلغة بسيطة يفهمها غير التقني. / Arabic
  first, then English, in plain language.

---

```markdown
# AG-Guard v<X.Y.Z>

## ما الجديد

- <أهم تغيير بلغة بسيطة>
- <إصلاح أو تحسين>
- <أي تغيير يحتاج فعلًا من المستخدم، إن وجد>

## حدود بصراحة

- <ما لا يفعله هذا الإصدار أو ما لم يتغير، إن كان مهمًا>

## التثبيت والتحديث

- التحديث من داخل التطبيق: الإعدادات ← تحديث التطبيق، ويثبت فوق
  النسخة الحالية مع حفظ الإعدادات والشهادة والاستثناءات.
- تثبيت جديد: نزّل `AG-Guard-<X.Y.Z>-arm64-v8a.apk` من هذه الصفحة
  (أو `universal` لمعماريتي armeabi-v7a وx86_64؛ x86 ‏32-bit غير مدعوم)، واتبع دليل التثبيت في docs/INSTALL.md.

---

## What's new

- <headline change in plain language>
- <fix or improvement>
- <anything needing user action, if any>

## Honest limits

- <what this release does not do or did not change, if it matters>

## Install & update

- Update in-app: Settings → App update; installs over the current
  version, keeping settings, certificate, and exclusions.
- Fresh install: download `AG-Guard-<X.Y.Z>-arm64-v8a.apk` from this
  page (or `universal` for armeabi-v7a/x86_64; 32-bit x86 unsupported) and follow
  docs/INSTALL.md.
```

## قائمة تحقق قبل النشر / Pre-release checklist

- [ ] رفع `versionName` و`versionCode` في `app/build.gradle.kts`
      (مصدر الرقم الوحيد). / Bump both in `app/build.gradle.kts`.
- [ ] ملاحظات الإصدار في `docs/releases/v<versionName>.md` من هذا القالب.
- [ ] Changelog مختصر (≤500 حرف) في fastlane لكل لغة برقم `versionCode`.
- [ ] اختبارات وحدة + بوابة محاكي أندرويد 16 خضراء في CI قبل إعلان
      الإصدار. / Unit tests + Android 16 emulator gate green in CI.
- [ ] التوقيع بمفتاح الإصدار الخاص وبصمته مطابقة (CI يرفض غير ذلك).
- [ ] لا ذكر لمواقع/تطبيقات/ألعاب اختبار ولا بيانات مستخدم حقيقية في
      أي ملف أو ملاحظة. / No test sites/apps/games or real user data.
- [ ] تحديث README/الوصف إن تغيرت ميزة ظاهرة للمستخدم.
