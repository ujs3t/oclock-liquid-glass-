# OClock — Liquid Glass · تطبيق أندرويد أصلي (Kotlin)

تطبيق أندرويد محلي يحوّل شاشة القفل والـLauncher إلى واجهة **Liquid Glass** حقيقية: ساعة زجاجية بانكسار ضوئي محسوب (AGSL + C++/JNI)، مركز تحكّم، مركز إشعارات، مشغّل موسيقى، خلفيات مولّدة برمجيًا، و«لانشر» كامل للشاشة الرئيسية — **بدون WebView، بدون خادم، وبدون حساب مستخدم**.

| | |
|---|---|
| الحزمة | `com.oclock.liquidglass` |
| إصدار الشيفرة | **1.9.100** (`versionCode = 1000 + GITHUB_RUN_NUMBER`) |
| الأندرويد | `minSdk 26` (أندرويد 8) · `compileSdk / targetSdk 35` |
| الترخيص/النوع | توزيع تجريبي (قناة تحديث ذاتي موقّعة بمفتاح debug) |

## ⬇️ تنزيل التطبيق

آخر نسخة منشورة دائمًا في صفحة الإصدارات:

**[github.com/ujs3t/oclock-liquid-glass-/releases/latest](https://github.com/ujs3t/oclock-liquid-glass-/releases/latest)**

- الملف: `OClock-Liquid-Glass-v1.4.0.apk` (أو `.zip` يحتويه)
- التحديث داخل التطبيق يقرأ `update.json` من نفس الإصدار ويتحقق من الحجم وSHA-256 وتطابق شهادة التوقيع قبل التثبيت فوق النسخة القديمة دون فقدان الإعدادات.
- اسم الوسم `v1.4.0-debug` واسم الملف ثابتان عمدًا لتوافق التحديث — **لا تُعِد تسميتهما** (راجع `AGENTS.md`).

## 🗂️ بنية المستودع

```
android/                 تطبيق الأندرويد الحقيقي (Kotlin + C++/NDK + AGSL) — 77 ملف Kotlin
web/                     النموذج المرجعي (HTML/JS) — مصدر الحقيقة للسلوك والرياضيات، تختبره الاختبارات
scripts/                 اختبارات Node (88 اختبارًا) + فحص Kotlin البنيوي + اختبار Playwright + مرجع C++
docs/ANDROID_UPDATES.md  سجل التحديثات الرسمي (أحدث قسم ### = ملاحظات الإصدار الجاري إعدادها)
docs/MOTION_AND_STYLE_MAP_AR.md  خريطة الحركة والأسلوب (iOS 26/27): كل نابض/مدة/مادة مع ملف:سطر
AGENTS.md                دليل الوكلاء (AI) والمطوّرين: الخريطة، أين تعدّل، أوامر الاختبار، خطوات الإصدار
.github/workflows/       android.yml — بناء واختبار وتوقيع ونشر APK
```

- **للمطوّرين والوكلاء (AI agents):** اقرأ **[AGENTS.md](AGENTS.md)** — فيه خريطة الملفات، أين تعدّل لكل ميزة، أوامر البناء والاختبار، وخطوات إصدار تحديث جديد.
- **شرح مفصّل بالعربية للمعمارية:** [PROJECT_GUIDE_AR.md](PROJECT_GUIDE_AR.md).
- **تريد تعديل شكل أو أنميشن؟** [docs/MOTION_AND_STYLE_MAP_AR.md](docs/MOTION_AND_STYLE_MAP_AR.md) يحدّد بدقة `ملف:سطر` لكل حركة ومادة (نوابض ω/ζ، مدد، منحنيات، زوايا، ضوء داخلي) + جدول «أريد أعدّل → المكان».

## ⚡ أوامر سريعة

```sh
npm ci                 # تثبيت أدوات الاختبار (Node 22)
npm test               # kotlin-guard + 96 اختبار Node (≈2.5 ثانية)
npm run dev            # معاينة ويب مرجعية على http://localhost:5173 (ليست التطبيق)
```

بناء الأندرويد (يحتاج JDK 17 + Android SDK 35 + NDK + CMake 3.22.1 + Gradle 8.9):

```sh
cd android
gradle :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
# المخرج: android/app/build/outputs/apk/debug/app-debug.apk
```

## 🚀 كيف يُنشر تحديث؟

البناء على `main` أو أي فرع عادي = **تحقق فقط** بمفتاح اختباري مؤقت (لا يُنشر).
النشر الحقيقي يتم فقط من «مرساة التوقيع» `arena/82e52d0e-oclock-liquid-glass` (حيث يعيش مفتاح التحديث في ذاكرة GitHub Actions المؤقتة) عبر تشغيل يدوي لسير العمل `Build Android APK` على ذلك الفرع. التفاصيل الكاملة والخطوات في [AGENTS.md](AGENTS.md).

---
*This repository is consolidated on `main`: the project is the native Kotlin Android app in `android/`. See [AGENTS.md](AGENTS.md) for an English guide to layout, tests, versioning and the release flow.*
