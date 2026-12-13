# دليل نشر تحديث التطبيق (للوكيل / AI Agent)

هذا الملف يشرح **كيف ينشر وكيل برمجي تحديثًا رسميًا** لتطبيق OClock Liquid Glass على قناة التحديث داخل التطبيق.

> القاعدة الذهبية: لا تنشر يدويًا ملفات عشوائية فوق الريليز. قناة التحديث الرسمية تُنشر عبر GitHub Actions فقط، وبنفس مفتاح التوقيع الأصلي.

## 1) قناة التحديث الرسمية (المصدر الوحيد)

- GitHub Release tag: `v1.4.0-debug`
- APK asset: `OClock-Liquid-Glass-v1.4.0.apk`
- Manifest asset: `update.json`
- رابط APK الثابت:
  `https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk`

التطبيق يقرأ `update.json` من نفس الريليز. الـ workflow يرفع APK أولًا ثم يرفع `update.json` أخيرًا حتى لا يرى العميل manifest قبل APK.

## 2) الملفات التي يجب تحديثها قبل النشر

عند إصدار نسخة جديدة:

1. `android/app/build.gradle`
   - ارفع `versionName` (مثال: `1.9.50` -> `1.9.51`).
   - لا تغيّر صيغة `versionCode` اليدوية؛ هو يُحسب تلقائيًا في CI:
     `1000 + GITHUB_RUN_NUMBER` (وأثناء البناء المحلي بدون `GITHUB_RUN_NUMBER` يكون 1000).

2. `docs/ANDROID_UPDATES.md`
   - أضف قسمًا جديدًا في الأعلى:
     `### X.Y.Z — عنوان قصير`
   - اكتب نقاطًا واضحة لما تغيّر فعليًا.

3. `scripts/app.test.mjs`
   - حدّث كل assertions الخاصة بـ versionName إلى النسخة الجديدة.
   - يوجد نوعان من الصيغ غالبًا:
     - `versionName '1.9.xx'`
     - `versionName '1\.9\.xx'` (داخل regex)
   - إذا أضفت اختبار عقد (contract test) لميزة جديدة، اجعله يتحقق من السلوك الحقيقي لا مجرد وجود نص.

## 3) التحقق المحلي (قبل commit)

شغّل:

```bash
npm test
```

يجب أن ينجح بدون فشل. هذا يختبر عقود JS/Node في هذا المستودع.

ملاحظة: بيئة الوكيل غالبًا لا تحتوي Android SDK/Gradle محليًا؛ بناء Kotlin/Android الفعلي يتم في CI.

## 4) قواعد Git/PR (مهمة جدًا)

- اعمل فقط على الفرع الحالي للجلسة (لا تنشئ/تدفع فرعًا آخر).
- لا تحذف `.git` أو جذر المستودع.
- لا ترفع ملفات غير مرتبطة (خصوصًا إذا ظهرت حالة dirty غير مقصودة).
- Commit message واضح. يفضّل تضمين نسخة الإصدار.

مثال:

```bash
git add <files...>
git commit -m "fix: <summary> (vX.Y.Z)"
git push origin <current-branch>
```

## 5) كيف يحدث النشر فعليًا

الملف المسؤول: `.github/workflows/android.yml` (workflow: **Build Android APK**)

### متى ينشر workflow التحديث؟
خطوة النشر تعمل عندما:
- الحدث `push` أو `workflow_dispatch`، أو
- PR من نفس المستودع يطابق شرط `OCLOCK_LEGACY_SIGNER_PR=true`.

`OCLOCK_LEGACY_SIGNER_PR` يكون true فقط عندما:
- الحدث `pull_request`
- PR من نفس repo
- `head_ref` أحد الفروع المسموح بها (يشمل فرع الجلسة الحالي `arena/d9045192-oclock-liquid-glass`)
- `base_ref` هو `arena/82e52d0e-oclock-liquid-glass`

### ماذا يفعل CI قبل النشر؟
1. `npm ci && npm test`
2. smoke test للواجهة
3. إعداد Java/Gradle
4. استعادة/تجهيز مفتاح توقيع التحديث المستقر (`.signing/debug.keystore`)
5. بناء واختبار Android:
   - `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`
6. تحقق APK (signing/alignment/manifest)
7. نشر الريليز + رفع `update.json` آخر خطوة

### ضوابط أمان/توافق مهمة في النشر
- إذا كان هناك ريليز سابق ولا يوجد مفتاح التوقيع: **يفشل** (لا يولّد مفتاح جديد).
- إذا تغيّر signer SHA256 عن `update.json` السابق: **يفشل** (يحمي قناة التحديث).
- إذا versionCode الجديد أقل من السابق: **يفشل**.
- يقرأ `versionName` و`versionCode` من APK نفسه (aapt2 badging) وليس من نص يدوي.

## 6) مراقبة CI والتحقق من النشر

بعد الدفع:

```bash
gh run list --branch <current-branch> --limit 5
gh run view <run-id> --json status,conclusion,url,workflowName,event
```

انتظر نجاح run الخاص بـ PR/الحدث الذي ينشر.

ثم تحقق من الريليز:

```bash
gh release view v1.4.0-debug --json name,body,assets
```

تأكد أن:
- `name` يعرض النسخة الجديدة (مثال: `OClock Liquid Glass vX.Y.Z (Android APK)`)
- `update.json` موجود
- `versionName` و`sha256` و`commit` في body/manifest منطقية

## 7) إذا فشل CI

1. اعرف الخطوة الفاشلة:

```bash
gh api repos/ujs3t/oclock-liquid-glass-/actions/jobs/<job-id> --jq '.steps[] | select(.conclusion=="failure") | {name,number,conclusion}'
```

2. إن كان الفشل عابرًا (شبكة/بيئة) أعد تشغيل الوظائف الفاشلة:

```bash
gh run rerun <run-id> --failed
```

3. لا تنشر يدويًا كحل بديل. أصلح السبب الجذري أو أعد التشغيل المبرر.
4. إذا لم تتوفر logs عبر `gh run view --log-failed` (EOF)، استخدم API لفحص الخطوات/الوظائف ثم أصلح محليًا بناءً على سبب الفشل.

## 8) أخطاء ممنوعة (لا تفعلها)

- لا تستبدل مفتاح التوقيع أبدًا لقناة تحديث قائمة.
- لا ترفع APK/manifest يدويًا إلى الريليز خارج CI.
- لا تغيّر اسم/تاج الريليز الرسمي.
- لا ترفع `update.json` قبل توفر APK الصحيح (CI يتولى الترتيب).
- لا تخفِ فشل CI بنشر يدوي.
- لا تدمج/تغلق PR بطريقة تخفي فشل العملية (اتبع تعليمات النظام الخاصة بـ merge/close).

## 9) قائمة تحقق سريعة (Checklist)

- [ ] تم تعديل الكود/الإصلاح المطلوب فقط
- [ ] تم رفع `versionName` في `android/app/build.gradle`
- [ ] تم تحديث `docs/ANDROID_UPDATES.md`
- [ ] تم تحديث version assertions في `scripts/app.test.mjs`
- [ ] `npm test` ناجح
- [ ] commit + push على الفرع الحالي فقط
- [ ] CI run نجح
- [ ] `v1.4.0-debug` يحتوي APK + update.json للنسخة الجديدة
- [ ] تم إبلاغ المستخدم برقم النسخة وsha256 (ورابط APK إن لزم)

## 10) ملاحظات خاصة بهذا المشروع

- `push` قد يفشل أحيانًا بينما ينجح `pull_request` لنفس الـ head (لوحظ سابقًا). ما يهم هو run الذي ينشر فعليًا ويحدّث `v1.4.0-debug`.
- بعض التغييرات UI تحتاج تحققًا فعليًا على جهاز (لا تعتبر نجاح CI = تأكيد بصري على الجهاز).
- إذا دخلت مساحة العمل في حالة dirty غير مفهومة، استعد الحالة النظيفة ثم أعد تطبيق تغييراتك المقصودة فقط.
