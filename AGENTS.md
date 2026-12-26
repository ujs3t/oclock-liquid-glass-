# AGENTS.md — OClock Liquid Glass (دليل الوكلاء والمطوّرين)

> اقرأ هذا الملف أولًا قبل أي تعديل. هو عقد العمل: **أين تروح، أين تعدّل، كيف تختبر، وكيف تُصدر تحديثًا**.
> (English quick facts at the end of each section.)

## 1) ما هو المشروع؟ (What is this?)

**تطبيق أندرويد أصلي (Kotlin + C++/NDK + AGSL) يحوّل شاشة القفل والـLauncher إلى واجهة «Liquid Glass»**: ساعة زجاجية بانكسار ضوئي محسوب، مركز تحكّم، مركز إشعارات، مشغّل موسيقى، خلفيات مولّدة برمجيًا، ولانشر كامل — **بلا WebView، بلا خادم، بلا حساب**. يعمل دون اتصال (عدا فحص التحديثات).

- الحزمة: `com.oclock.liquidglass` · إصدار الشيفرة الحالي: **1.9.100** (في `android/app/build.gradle`) · `minSdk 26` · `compileSdk/targetSdk 35`.
- **الفرع الرئيسي/الكَنَسي للمشروع هو `main`** — كل الملفات الحالية هنا. لا فروع تطوير دائمة أخرى.
- **مرساة التوقيع (Signer anchor):** الفرع `arena/82e52d0e-oclock-liquid-glass` **لا تحذفه ولا تُعِد تسميته ولا تعمل force-push عليه** — راجع §6 (مفتاح التحديث يعيش في ذاكرة GitHub Actions المرتبطة بهذا الاسم تحديدًا).

## 2) أين كل شيء؟ (Repository map)

```
android/                                   ← التطبيق الحقيقي (Kotlin)
  app/build.gradle                         versionCode/versionName + signingConfig + dependencies
  app/src/main/AndroidManifest.xml         الأذونات، Activity واحدة (LAUNCHER + HOME)، خدمة الإشعارات، FileProvider
  app/src/main/java/com/oclock/liquidglass/ 82 ملف Kotlin (~66,000 سطر)
  app/src/main/cpp/                        glass_core.h + glass_jni.cpp (محسّن الانكسار C++ عبر JNI) + CMakeLists.txt
  app/src/main/assets/fonts/               28 خط TTF مضمّن + تراخيصه (بلا إنترنت)
  app/src/test/java/com/oclock/liquidglass/ 37 ملف اختبار JUnit/Robolectric (264 @Test)
web/                                       ← النموذج المرجعي (HTML/JS) — مصدر الحقيقة للرياضيات والسلوك
  index.html (المحرّك الأصلي + العامل المرجعي) · native-glass.js · mobile.js · mobile-init.js · mobile.css · fonts/
scripts/
  app.test.mjs                             ~3,220 سطر: عقود معمارية + فحوص سير العمل + مطابقة نصوص لكل إصدار
  glass.test.mjs                           تطابق بايت-ببايت للانكسار المحسّن مع المرجع
  native.test.mjs                          تطابق C++ مع المرجع (≤1/255) + جسر ArrayBuffer
  kotlin-guard.mjs                         فحص بنيوي سريع (أقواس/معاملات البناء) لملفي الزجاج
  browser-check.mjs                        دخان Playwright (4 مقاسات) لمعاينة الويب
  fixtures/glass-reference.js              النسخة المرجعية البطيئة للحسابات
docs/ANDROID_UPDATES.md                    ← سجل الإصدارات الرسمي (أحدث `### X.Y.Z` = ملاحظات النشر)
docs/MOTION_AND_STYLE_MAP_AR.md            ← **خريطة الحركة والأسلوب** (iOS 26/27): كل نابض (ω/ζ) وكل مدة ومنحنى وكل مادة زجاجية مع `ملف:سطر` + جدول «أريد أعدّل → المكان» + الاختبارات التي تحرس الأرقام
docs/…                                     أي وثائق إضافية
.github/workflows/android.yml              ← سير العمل الوحيد: بناء/اختبار/توقيع/نشر APK
AGENTS.md (هذا الملف) · README.md · PROJECT_GUIDE_AR.md (شرح معماري مفصّل بالعربية)
package.json                               npm test = kotlin-guard + node --test scripts/*.test.mjs · npm run dev = معاينة الويب
```

## 3) أين تعدّل؟ (Where to edit — by task)

> **قاعدة ذهبية:** `android/` هو التطبيق. `web/` فقط مرجع/معاينة؛ اختبارات `app.test.mjs` تقارن نصوصًا كثيرة فيه وفي Kotlin، فأي تعديل سلوك يجب أن يمرّ عبر `npm test` وقد يتطلب تحديث اختبار.

| المهمة | الملفات الأساسية (تحت `android/app/src/main/java/com/oclock/liquidglass/`) |
|---|---|
| شاشة القفل، الإيماءات، دورة الحياة، الحركات | `MainActivity.kt` (4,702 سطر) |
| الساعة: رسم الأرقام، التحجيم، التدرّج، الزجاج | `ClockLayerView.kt` · `ClockGlyphRenderer.kt` · `ClockStyleMath.kt` |
| محرك الزجاج: محاكاة AGSL/GPU | `LiquidGlassShaders.kt` (1,131) |
| محرك الزجاج: C++/NDK/JNI | `../../../../cpp/glass_core.h` · `glass_jni.cpp` · `NativeGlass.kt` |
| عناصر زجاجية عامة (بطاقات/كبسولات) | `LiquidGlassViews.kt` · `LauncherGlassViews.kt` · `LiquidGlassSwitchView.kt` / `LiquidGlassSwitchPainter.kt` |
| مركز التحكّم (شبكة، بلاطات، تحكّم عتاد) | `ControlCenterOverlayView.kt` (4,013) · `ControlCenterExpandedModal.kt` · `ControlCenterModels.kt` · `ControlCenterIcons.kt` · `ControlDeviceBridge.kt` · `VolumeCapsuleView.kt` |
| لوحة التخصيص (خط/لون/زجاج/حجم) | `EditorSheetView.kt` (3,350) · `AppState.kt` (نموذج الإعدادات + الحفظ) |
| الإشعارات (قفل، ستارة، بانر iOS) | `NotificationHub.kt` (الخدمة `OClockNotificationListenerService`) · `NotificationCenterView.kt` · `IosNotificationBanner.kt` · `NotificationShadeOverlayView.kt` · `NotificationBodyText.kt` (سياسة النص/الارتفاع) · `ShadeScrollPhysics.kt` · `ShadeViewport.kt` |
| اللانشر والشاشة الرئيسية | `LauncherHomeView.kt` (11,268!) · `LauncherController.kt` · `LauncherLayout.kt` · `LauncherRepository.kt` · `LauncherIconStyler.kt` · `HomeMenuViews.kt` · `HomeEditItemView.kt` · `HomeEditSession.kt` · `HomeAppDrawer*.kt` · `HomeWidgetsContent.kt` · `HomePullSearchGesture.kt` · `HomeSearchPullView.kt` · `HomeWorkspacePager.kt` · `HomeReflowMotion.kt` · `HomeResizeSpring.kt` · `HomeFolderDwell.kt` · `HomeDragSession.kt` · `HomeAppearance.kt` · `HomePageDotsView.kt` · `HomeBuiltinView.kt` |
| الخلفيات وتحليل الألوان | `WallpaperEngine.kt` · `WallpaperThemeAI.kt` · `WallpaperInk.kt` · `WallpaperDestination.kt` · `AdaptiveTheme.kt` · `InkContrast.kt` · `AIDepthManager.kt` (ML Kit) · `DepthRevealOverlayView.kt` |
| الموسيقى | `MediaController.kt` · `MusicLibraryOverlayView.kt` |
| قفل PIN/الفتح | `PasscodeOverlayView.kt` · `PinSetupSession.kt` · `UnlockPhysics.kt` · `UnlockTransitionDriver.kt` |
| التحديث الذاتي | `AppUpdateManager.kt` · `AppUpdatePolicy.kt` (**MANIFEST_URL ممنوع تغييره**) · `AppUpdateNotifications.kt` · `UpdateGlassBanner.kt` |
| الأداء والذاكرة | `PerfMonitor.kt` · `AppCacheManager.kt` · `SystemUiGuardService.kt` · `LockDepthVisibility.kt` |
| **الحركة والأنميشن والأسلوب البصري** | ابدأ من `docs/MOTION_AND_STYLE_MAP_AR.md` — فيه جدول كامل (نوابض ω/ζ، مدد، منحنيات، مواد، زوايا) لكل سطح مع `ملف:سطر`. النواة: `UnlockPhysics.kt` · `HomeReflowMotion.kt` · `HomeResizeSpring.kt` · `UnlockTransitionDriver.kt` |

**الاختبارات المقابلة:** `android/app/src/test/java/com/oclock/liquidglass/*Test.kt` (JUnit 4.13.2 + Robolectric 4.14.1، jvmTarget 17). غالبًا يوجد اختبار بنفس اسم الميزة؛ حدّثه مع التغيير. **لا تؤكّد حدود dp مطلقة** (قياسات خط Robolectric تتغيّر) — استخدم ثوابت نسبية.

**اختبارات Node** (`scripts/app.test.mjs`) تعمل بمطابقة نصوص (`includes` / regex) على الملفات وسير العمل؛ أي إعادة تسمية رمز أو تغيير سلسلة ستكسرها — شغّل `npm test` بعد كل تعديل.

## 4) الاختبارات والبناء (Test & build commands)

```sh
npm ci                                         # Node 22 (بدون node_modules محليًا قد تحتاج تثبيتًا)
npm test                                       # kotlin-guard + 96 اختبار Node — يجب أن يبقى أخضر (≈2.5 ثانية)
node scripts/kotlin-guard.mjs                  # فحص بنيوي فقط لملفي الزجاج
npx playwright install --with-deps chromium && npm run dev & node scripts/browser-check.mjs   # دخان الويب
```

بناء أندرويد محليًا (JDK 17 · Android SDK 35 · NDK · CMake 3.22.1 · Gradle 8.9 — لا يوجد `gradlew` في المستودع):

```sh
cd android
gradle :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
# المخرج: android/app/build/outputs/apk/debug/app-debug.apk
```

- في هذه البيئة (بدون JDK/Gradle/Android SDK) لا يمكن التحقق من أخطاء Kotlin/Robolectric إلا عبر CI (GitHub Actions). اجعل تعديلات Kotlin صغيرة ومتّسقة مع الأنماط المجاورة، ثم شغّل الاختبارات في CI/PR.
- **سير عمل واحد فقط** `.github/workflows/android.yml`: checkout → npm ci && npm test → Playwright smoke → JDK 17/Gradle 8.9 → توقيع → `testDebugUnitTest assembleDebug lintDebug` → التحقق من التوقيع/المحاذاة/المانيفست → رفع artifacts → (نشر يدوي على مرساة التوقيع فقط).

## 5) إصدار نسخة جديدة (Version bump — الخطوات بالترتيب)

عند كل تغيير يظهر للمستخدم:

1. **`android/app/build.gradle`** → `versionName 'X.Y.Z'` (إصدار الشيفرة الحالي `1.9.100`؛ الترقية عادةً +0.0.1 مثل `1.9.100`).
2. **`docs/ANDROID_UPDATES.md`** → أضف في **أعلى الملف** قسمًا جديدًا `### X.Y.Z — عنوان قصير` بثلاث نقاط على الأقل. هذا القسم هو ما يُنشر تلقائيًا في ملاحظات الإصدار (سير العمل يقرأ أول `### `).
3. **`scripts/app.test.mjs`** → كل الاختبارات التي تتحقق من `versionName 'X.Y.Z'` (ابحث `grep -n "versionName\\\\? '1\\." scripts/app.test.mjs` — حاليًا ~25 موضعًا) واختبارات vX.Y.Z الجديدة إن أضفت.
4. شغّل `npm test` (96 اختبارًا يجب أن تبقى خضراء) ثم commit وادفع على فرعك وافتح PR إلى `main` (أو ادفع مباشرة إن كنت مسموحًا).
5. **نشر قناة التحديث (Release)** — من **مرساة التوقيع** فقط:
   - دمج التغيير في `main` أولًا. كل push أخضر على `main` يشغّل وظيفة `sync-signer-anchor` التي **تقدّم مرساة التوقيع تلقائيًا** (fast-forward) إلى نفس كوميت `main` — فلا حاجة لدمج يدوي في المرساة.
   - ثم تشغيل يدوي: Actions → **Build Android APK** → **Run workflow** على الفرع `arena/82e52d0e-oclock-liquid-glass` (بعد أن يصبح على كوميت `main` الأخضر). الخيار `publish` مفعّل افتراضيًا في التشغيل اليدوي؛ لإجراء تحقق موقّع فقط بدون نشر مرّر `publish=false` (أو افتح PR من نفس المستودع قاعدته المرساة).
   - يسجّل الدخول بمفتاح التحديث الثابت، يبني، ثم ينشر `OClock-Liquid-Glass-v1.4.0.apk` و`.zip` و`update.json` (أخيرًا) إلى `v1.4.0-debug` مع `--latest`. `versionCode = 1000 + GITHUB_RUN_NUMBER` (يزداد تلقائيًا).
   - للتحقق: `gh release view v1.4.0-debug --json name,assets` ثم `gh release download v1.4.0-debug -p update.json` (أو الـAPI asset).

**لا تفعل** في التحديث: تغيير `MANIFEST_URL` في `AppUpdatePolicy.kt` · تغيير اسم الوسم `v1.4.0-debug` أو أسماء الملفات `OClock-Liquid-Glass-v1.4.0.apk/.zip/update.json` · تغيير مفاتيح التوقيع أو `keyAlias AndroidDebugKey` / كلمتي المرور `android` · إضافة WebView أو `androidx.webkit` · كتابة `versionName` يدويًا داخل سير العمل (يُقرأ من الـAPK عبر aapt2) · رفع `update.json` قبل الـAPK.

## 6) قواعد التوقيع والنشر (Signing & release rules — اقرأ بحذر)

- مفتاح التحديث `.signing/debug.keystore` (alias `AndroidDebugKey`, storepass/keypass `android`) **مستبعد من Git** (`.gitignore` فيه `.signing/` و `*.keystore`). لا تضعه في المستودع أبدًا.
- يعيش الآن **فقط** في ذاكرة GitHub Actions (cache) باسم `oclock-update-signer-v2`، ونطاق الذاكرة مرتبط بالفرع الذي حفظها: **`arena/82e52d0e-oclock-liquid-glass`** (مرساة التوقيع). السر `OCLOCK_UPDATE_KEYSTORE_B64` **غير مُعرَّف حاليًا** (تحققنا من ذلك).
  - ذاكرة الفرع لا تنتقل عند إعادة التسمية، ولا تُقرأ من فرع شقيق/ابن، وتُحذف بعد 7 أيام من عدم الاستخدام؛ فرع محذوف = فقدان المفتاح نهائيًا.
  - لذلك: **لا تحذف/تعدّل اسم/تعمل reset للمرساة**، وشغّل بناءً عليها مرة كل بضعة أيام على الأقل لتبقى الذاكرة حيّة.
  - إن أضاف المالك السر `OCLOCK_UPDATE_KEYSTORE_B64` (base64 لمحتوى keystore) في Settings→Secrets، فأي تشغيل على المرساة يعيد زرع الذاكرة تلقائيًا.
- في `.github/workflows/android.yml` المتغيّر `OCLOCK_UPDATE_SIGNER_RUN` يكون true فقط لـ: push/workflow_dispatch على `refs/heads/arena/82e52d0e-oclock-liquid-glass`، أو pull_request من نفس المستودع **قاعدته** `arena/82e52d0e-oclock-liquid-glass`.
  - تلك فقط تستعيد المفتاح الثابت وتوقّع به (أو تزرع الذاكرة من السر) وقد تحفظ الذاكرة.
  - كل push/PR آخر (بما فيه `main` والفوركات) يستخدم **مفتاحًا اختباريًا مؤقتًا**، يُركَّب `OClock-Test-APK-not-an-update` (PR) أو `OClock-Android-APK` (المرساة)، ولا ينشر ولا يلمس الذاكرة ⇒ تشغيلات خضراء للتحقق فقط.
- **النشر** = `workflow_dispatch` يدوي على المرساة بخيار `publish=true` (الافتراضي) فقط؛ لا push ولا PR ينشر تلقائيًا. وظيفة `sync-signer-anchor` (بعد كل push أخضر على `main`) تقدّم المرساة تلقائيًا إلى نفس الكوميت ثم تُطلق تشغيل تحقق على المرساة بـ `publish=false` — يستعيد ذاكرة المفتاح ويجدّد تاريخ استخدامها (GitHub يحذف ذاكرة لم تُستخدم 7 أيام) دون نشر. خطوة النشر ترفض شهادة توقيع مختلفة أو versionCode غير متزايد، وترفع `update.json` **بعد** الـAPK.
- التطبيق على الهاتف يتحقق قبل التثبيت من: الحجم، SHA-256، اسم الحزمة، versionCode أعلى، **وتطابق شهادة التوقيع**؛ لا تثبيت صامت ولا التفاف على إذن المستخدم.

## 7) قائمة ممنوعات سريعة (Do NOT)

- ❌ حذف أو إعادة تسمية `arena/82e52d0e-oclock-liquid-glass` أو force-push/تعديل تاريخه (يُفقد مفتاح التحديث للأبد).
- ❌ تغيير `v1.4.0-debug` أو أسماء أصوله أو `MANIFEST_URL`/`allowedApk` في `AppUpdatePolicy.kt`.
- ❌ إدخال WebView/`androidx.webkit` (اختبار `app.test.mjs` يرفضه) أو تشغيل حسابات الزجاج في خيط الواجهة.
- ❌ كسر `npm test` أو تعديل اختبار ليصمت عن خطأ بدل إصلاح الكود.
- ❌ وضع أسرار/مفاتيح في المصدر أو السجلات أو الشات (فقط GitHub Secrets).
- ❌ الاعتماد على `gradlew` (غير موجود) أو على WebView لتحميل التطبيق.

## 8) حالة المستودع الحالية (Current state — updated when consolidated on `main`)

- **الفرع الافتراضي `main`** يحتوي المشروع كاملًا (هذا الملف + README + Android + web + scripts + docs + سير عمل واحد).
- حُذفت الملفات القديمة: `OClock_Liquid_Glass_Complete_Blueprint.md` (أرشيف 1.3.0)، `docs/NOTIFICATION_AUDIT_1.9.51.md`، وسير العمل القديم `emulator-ui-test.yml` / `publish-direct-test-apk.yml` / `publish-test-apk-link.yml`، وكل فروع `arena/*` القديمة، وإصدارات `test-*` و `v1.3.0-debug`. الفروع المتبقية: `main` + **مرساة التوقيع** `arena/82e52d0e-oclock-liquid-glass` (لا تُحذف أبدًا) + فرع العمل التاريخي `arena/e79f78e2-oclock-liquid-glass` (يمكن حذفه لاحقًا بأمان؛ ليس مرساة).
- الإصدار العام الوحيد: `v1.4.0-debug` (Latest) يحمل APK + zip + `update.json` لـ **1.9.57**؛ الإصدار `1.9.100` هو إصدار الشيفرة الجاري إعداده.
- عدد الاختبارات: Node 96 · Kotlin 264 `@Test` في 37 ملفًا · دخان Playwright 4 مقاسات.

---
*English TL;DR — Native Kotlin Android app (`android/`, 77 files, AGSL + C++/JNI glass engine, no WebView). `web/` is the reference model covered by `npm test` (96 Node tests). Bump `versionName` in `android/app/build.gradle` + add the newest `### X.Y.Z` section to `docs/ANDROID_UPDATES.md` + update version assertions in `scripts/app.test.mjs`. The stable update signing key lives ONLY in the Actions cache scoped to branch `arena/82e52d0e-oclock-liquid-glass` — never delete/rename/force-push it; ordinary pushes/PRs (incl. `main`) build with a disposable test key and never publish; releases are a manual `workflow_dispatch` of `Build Android APK` on that anchor branch, publishing `OClock-Liquid-Glass-v1.4.0.apk/.zip` + `update.json` to release `v1.4.0-debug`.*
