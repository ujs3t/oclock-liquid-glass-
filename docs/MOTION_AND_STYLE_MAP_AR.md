# OClock — خريطة الحركة والأسلوب · Motion & Style Map (iOS 26/27 Liquid Glass)

> **ملف مرجعي دائم (اقرأه قبل أي تعديل بصري أو حركي).**
> كل رقم مكتوب هنا مأخوذ **حرفيًا** من الكود وتم التحقق منه على الشيفرة الحالية (إصدار `versionName '1.9.92'`، تاريخ التحقق 2026-12-25).
> المسار الأساسي لكل ملفات الكوتلن: `android/app/src/main/java/com/oclock/liquidglass/` — لذلك تُكتب الأسماء هنا بلا مسار.
>
> الغرض منه ثلاثة أشياء فقط:
> 1. **تثبيت أسلوب الأنميشن** الذي بنيناه (نفس النابض، نفس الأرقام، نفس الشخصية) فلا يتغير بالصدفة.
> 2. أن تعرف — وأن أعرف — **مكان أي تعديل** بدقة `ملف:سطر` بمجرد أن تطلب بالعربية.
> 3. حماية الأشياء التي تحبها في اللانشر (الفتح المرن، الـBloom، مطاطية الصفحات) من الكسر أثناء التعديلات.

---

## ٠) كيف تستخدم هذا الملف (الطريقة العملية)

- إذا قلت: **«ثقل/بطّئ فتح مركز التحكم»** → أعدّل `ControlCenterOverlayView.kt:185` (`omega = 15.2f` فتحًا) وأتحقق أن `ControlCenterExpandedModal.kt:120` بقي متناغمًا.
- إذا قلت: **«البانر يطلع من مكان الساعة، بدّل مكانه»** → `IosNotificationBannerPolicy.CLOCK_PIVOT_LTR/RTL` في `IosNotificationBanner.kt:80-81` + `computeClockPivotX` في `:1606`.
- إذا قلت: **«المجلد يفتح بسرعة/بدون ارتداد»** → `LauncherHomeView.kt:6389` (`omega/zeta` للفتح) — الإغلاق في السطر التالي.
- الجداول الكاملة في **§٦ (جدول «أريد أعدّل → المكان»)**: ابحث فيه عن الكلمة المفتاحية.
- أي تعديل على أرقام مذكورة في §٧ **سيكسر اختبارات** إن لم تُحدَّث معه — لهذا §٧ موجود.

---

## ١) عقد الأسلوب — ستة قوانين لا تُخترق

هذه هي «شخصية» الحركة في المشروع، وهي متّسقة في كل الشاشات عن قصد:

1. **الحركة الأساسية نابض (spring)، لا مدة ثابتة.**
   الصيغة المتكررة في كل ملف تقريبًا:
   `a = (target − value)·ω² − velocity·2ζω`
   (ω = سرعة/صلابة، ζ = التخميد). المدة الثابتة تُستخدم فقط للميكرو-فيدباك (٨٠–٤٠٠ms) أو للتلاشي (alpha).
2. **لا إعادة تشغيل من الصفر (retarget + velocity handoff).**
   كل نابض يتبنّى القيمة الحالية وسرعة الإصبع عند الإفلات (`UnlockSpring.adopt/kick` في `UnlockPhysics.kt:35-46`) — لهذا يمكن «التقاط» الحركة في منتصفها وعكسها.
3. **استقلال عن معدل الإطارات.**
   `dt` يُقصّ دائمًا: `.coerceIn(0.004f, 0.032f)` (وبعض الملفات `1/240 … 1/30`)، مع 2–4 خطوات فرعية (`substeps`) في النوابض اليدوية. لا تستخدم `dt` خامًا أبدًا.
4. **ω تحدد «الوزن»، ζ تحدد «الشخصية».**
   - ω ‎9.8–15‎ = سائل/مطاطي ثقيل (المجلد، مركز التحكم، FLIP).
   - ω ‎19–26‎ = خفيف سريع (اللوحات، الإغلاق).
   - ω ‎30–47‎ = استجابة تحت الإصبع (الأزرار، السحب، الصوت).
   - ζ ‎0.42–0.62‎ = ارتداد واضح (bloom/pop) · ‎0.78–0.88‎ = هبوط حريري (settle) · ‎0.90–0.96‎ = بلا ارتداد (خروج/إغلاق).
5. **ثلاث عائلات زمنية فقط لما ليس نابضًا:**
   - منحنى iOS الرسمي: `PathInterpolator(0.22f, 1f, 0.36f, 1f)` (يُسمّى `iosEase` / `fontEase` / `ease`).
   - ضغط الإصبع: **80–90ms** إلى `scale ≈ 0.92–0.97`.
   - الإفلات: **180–260ms** مع `OvershootInterpolator(1.5–1.8)`؛ الإغلاق: **170–250ms** مع `DecelerateInterpolator(1.4–2.1)`.
6. **الظل والحواف والضباب لا «تتحرك» أثناء الحركة.**
   الارتفاع (`elevation`) وradius وحدود الـoutline ثابتة خلال الـbloom/الإغلاق (هذا هو إصلاح 1.9.78). الحركة تكون في transform/alpha فقط، لا في مادة السطح.

---

## ٢) نواة الحركة (Spring kernel)

### ٢٫١ المحرك الموحّد
| العنصر | المكان | التفاصيل |
|---|---|---|
| `UnlockSpring` | `UnlockPhysics.kt:18` | ترتيب semi-implicit، **خطوتان فرعيتان**، `dt` مقصوص `0.001..0.040` (`:49-60`)، `atRest()` عند `0.0006` / `0.02` |
| `UnlockTransitionDriver` | `UnlockTransitionDriver.kt:16` | نابض الانتقال قفل→رئيسية: `stiffness = 210f, damping = 29f` (`:18`) |
| `UnlockMotion.sample` | `UnlockPhysics.kt:117` | كل خرائط الـprogress→visual (بدون تكرار شروط) |
| `HomeEntrance` | `UnlockPhysics.kt:174` | كاسكيد دخول الرئيسية: `DURATION_MS 520`، `BASE_DELAY 24`، `STAGGER 190`، `ζ 0.78 / ω 11.5` (`:181-182`) → overshoot ≈2% فقط |
| `HomeReflowMotion` | `HomeReflowMotion.kt:25` | FLIP لنقل الأيقونات: `ω 15.2 / ζ 0.78`، `maxOvershoot 1.09`، و`jellyStretch` اختياري |
| `HomeResizeSpring` | `HomeResizeSpring.kt:16` | تحجيم الويدجت: سحب `k=400, c=35` (ω20/ζ0.88) · إفلات `k=231, c=24` (ω15.2/ζ0.78) — `:109-113` |

> **تحويل سريع:** `ω = √stiffness` ، `ζ = damping / (2·√stiffness)`.
> مثال: `231/24` ⇒ ω≈15.2 و ζ≈0.79 — ولهذا يوصف في الكود بأنه «نابض فتح مركز التحكم».

### ٢٫٢ جدول كل النوابض (المصدر الوحيد للحقيقة)

| السطح | فتح (ω / ζ) | إغلاق (ω / ζ) | المكان |
|---|---|---|---|
| قفل → رئيسية | k210 / c29 | — | `UnlockTransitionDriver.kt:18` |
| تخطيط شاشة القفل (ساعة/إشعارات) | 13.5 / 0.86 | نفسها | `MainActivity.kt:241` |
| «مرحلة» لوحة التخصيص | 21.5 / 0.88 | نفسها | `MainActivity.kt:1860` |
| مركز التحكم | 15.2 / 0.78 | 19.2 / 0.96 | `ControlCenterOverlayView.kt:185` |
| مركز التحكم — تقليب الصفحات | 12.6 / 0.62 | — | `ControlCenterOverlayView.kt:219` |
| مركز التحكم — مطاط عمودي | 13.5 / 0.62 · 13.6 / 0.62 | — | `:1191` · `:1411` |
| البطاقة الموسّعة (CC) | 15.0 / 0.78 | 19.0 / 0.94 | `ControlCenterExpandedModal.kt:120` |
| ستارة الإشعارات | 12.2 / 0.50 | 17.6 / 0.90 | `NotificationShadeOverlayView.kt:177` |
| الستارة — فتح فراغ الصفوف | 15.8→11.4 / 0.42→0.35 | — | `NotificationShadeOverlayView.kt:819` |
| مركز إشعارات القفل — فراغ | 16.5 / 0.62 · 16.4→11.6 / 0.44→0.36 | — | `NotificationCenterView.kt:2335` · `:779` |
| لوحة التخصيص — انزلاق | 23.5 / 0.86 | 26.0 / 0.94 | `EditorSheetView.kt:229` |
| لوحة التخصيص — morph | 22.0 / 0.87 | نفسها | `EditorSheetView.kt:238` |
| لوحة التخصيص — مطاط | 21.5 / 0.78 (عمودي) · 22.5 / 0.80 (أفقي) | — | `:591` · `:903` |
| لوحة إعدادات الرئيسية (نفس اللوحة) | 23.5/0.86 · 26.0/0.94 · 22.0/0.87 | — | `LauncherHomeView.kt:172-186` |
| مكتبة الموسيقى — انزلاق | 23.5 / 0.86 | 26.0 / 0.94 | `MusicLibraryOverlayView.kt:129` |
| الموسيقى — موضع/مقياس الغلاف | مضغوط 34/0.88 · 32/0.86 · سكون 23.5/0.56 · 24.5/0.54 | — | `:991` · `:1001` |
| الموسيقى — مطاط | 22.0 / 0.78 | — | `:1848` |
| مجلد الرئيسية | **9.8 / 0.58** | **11.8 / 0.82** | `LauncherHomeView.kt:6389` |
| شبح السحب (jelly) | 12.6 / 0.60 · jelly 0.14 · overshoot 1.14 | — | `LauncherHomeView.kt:41` |
| صفحات الرئيسية — snap / edge | k330/c36 · k210/c24 | — | `HomeWorkspacePager.kt:73-81` |
| نقاط الصفحات | k280 / ζ0.66 | — | `HomePageDotsView.kt:21` |
| مكتبة التطبيقات (drawer) | k320 / ζ0.84 | — | `HomeAppDrawerView.kt:300` |
| القائمة المنسدلة (`menuSpring`) | k198 / c20 | k305 / c26 | `HomeMenuViews.kt:951-952` |
| PIN — ضغط/إفلات | 30 / 0.68 | 19.5 / 0.42 | `PasscodeOverlayView.kt:1112-1113` |
| PIN — توهّج | 32 / 0.82 | 13.5 / 0.66 | `PasscodeOverlayView.kt:1118-1119` |
| كبسولة الصوت — ظهور | 21.5 / 0.72 | 14.2 / 0.92 (سحب: 17.5/0.92) | `VolumeCapsuleView.kt:377` |
| كبسولة الصوت — توسّع | 20.0 / 0.65 | 16.5 / 0.86 | `:384` |
| كبسولة الصوت — تعبئة | 31.0 / 0.85 (سحب) | 21.0 / 0.78 | `:391` |
| كبسولة الصوت — مطاط | 36.0 / 0.86 | 22.0 / 0.55 | `:398` |
| كبسولة الصوت — سحب للإخفاء | 44.0 / 0.90 | 18.0/0.92 · 24.0/0.62 | `:405` |
| كبسولة الصوت — ضغط/نبض | 34.0 / 0.82 · نبض 24.0 / 0.58 | — | `:412-419` |
| بانر الإشعار — bloom (DynamicAnimation) | Y 430/0.68 · SY 470/0.72 · SX 225/0.70 مع سرعات ابتدائية | X 390/0.90 · Y 320/0.90 · TransY 350/0.90 | `IosNotificationBanner.kt:1751-1753` · `:1855-1857` |
| بانر — تنفّس إشعار متتابع | Y 390/0.68 · SX 270/0.64 · SY 410/0.68 | — | `IosNotificationBanner.kt:1722-1724` |
| Spotlight — اللوحة/الصفوف/الحبة | 150–160 / 0.84 (لوحة) · 135–165 / 0.82–0.85 (صفوف) · 155–175 / 0.72–0.80 (حبة) | — | `LauncherHomeView.kt:9603-9616` · `:9642-9673` |
| Spotlight من السحب | 185–195 / 0.80 | — | `LauncherHomeView.kt:8687-8689` |
| المفتاح الزجاجي | k: 1000/2000/2000/100/1000 · damping 80/80/80/10/80 | — | `LiquidGlassSwitchView.kt:103-108` |

> **ملاحظة مهمة:** الجدول يخلط وحدتين: `ω/ζ` (نوابضنا اليدوية) و`stiffness/dampingRatio` (نوابض `androidx.dynamicanimation` في البانر والصفحات والمكتبة). لا تخلط الرقمين في نفس المكان: البانر يستخدم `stiffness 135–470` وليس ω.

---

## ٣) الإيقاعات الثابتة (Durations & Easings) — القيم المتكررة ومعناها

| الدور | القيمة | المكان (أمثلة) |
|---|---|---|
| منحنى iOS الرسمي | `PathInterpolator(0.22,1,0.36,1)` | `EditorSheetView.kt:207` · `ClockLayerView.kt:117` · `DepthRevealOverlayView.kt:353` · `PasscodeOverlayView.kt:49` · `NotificationShadeOverlayView.kt:158` · `MainActivity.kt:2594,2698` |
| Spotlight (دخول/خروج) | `0.20,0.72,0.24,1` / `0.34,0.06,0.22,1` | `LauncherHomeView.kt:7856,7858` |
| Spotlight (تلاشي) | `0.25,0.10,0.25,1` | `LauncherHomeView.kt:7860` |
| المكتبة (drawer) | `0.22,0.85,0.32,1` (فتح/إغلاق) | `HomeAppDrawerView.kt:50-51` |
| السحب للبحث | `0.18,0.78,0.28,1` دخول · `0.32,0.06,0.22,1` خروج | `HomeSearchPullView.kt:41-42` |
| ضغط الإصبع | 80/85/90ms → `scale 0.92–0.97` | `EditorSheetView.kt:1214,1471,1842,1923` · `MusicLibraryOverlayView.kt:1471,1553` · `HomeMenuViews.kt:797` |
| إفلات الزر | 180/200/260/280ms + `Overshoot 1.6–1.8` | `EditorSheetView.kt:1219-1220, 3174` · `MusicLibraryOverlayView.kt:576-577` |
| بطاقة/صفحة تظهر | 360–500ms + `Overshoot 1.25–2.3` | `ControlCenterOverlayView.kt:3268-3324` · `EditorSheetView.kt:3084` |
| إغلاق/تلاشي | 170–250ms + `Decelerate 1.4–2.1` | `ClockLayerView.kt:1297` · `EditorSheetView.kt:2954,3187` |
| بانر — ظهور المحتوى | `alpha` **68ms** فقط (الجسم يتحرك بالنابض) | `IosNotificationBanner.kt:1748` |
| مكتبة — فتح/إغلاق | 420ms محتوى · 260ms blur · 250ms إغلاق · 210ms blur | `HomeAppDrawerView.kt:210,317,342-343` |
| Spotlight — إغلاق | 340ms لوحة · 250ms زر · 390ms حبة البحث · 340ms زر الرئيسية | `LauncherHomeView.kt:9763-9800` |
| البحث المسحوب | 340ms دخول · 330ms خروج | `HomeSearchPullView.kt:214,226` |
| الساعة — كروم التخصيص | فتح 240ms `Overshoot 1.05` · إغلاق 170ms `Decelerate 1.6` | `ClockLayerView.kt:1265,1297` |
| الساعة — نقاط نابضة | 1600ms لا نهائي (1→1.16→1) | `ClockLayerView.kt:1270` |
| تغيير ألوان/زجاج الساعة | 440ms iosEase | `MainActivity.kt:2592-2594` |
| انزلاق «المرحلة» في التخصيص | 220ms iosEase | `MainActivity.kt:2696-2698` |
| بطاقة التحميل (Depth) | 260ms دخول · 210ms خروج | `DepthRevealOverlayView.kt:412,439` |
| شريط الحالة — يتبع شريط النظام: إخفاء | **220ms** + `PathInterpolator(0.22,1,0.36,1)` (alpha 1→0 و`translationY` 0→`−ارتفاع الشريط`) | `StatusBarWatchPolicy.kt:38` · `OverlayController.kt:699` |
| شريط الحالة — يتبع شريط النظام: إظهار | **260ms** بنفس المنحنى (يعود إلى مكانه) | `StatusBarWatchPolicy.kt:41` · `OverlayController.kt:699` |
| إظهار مؤقّت بسحبة من الأعلى فوق فيديو | يُحتجز **2600ms** (`TRANSIENT_HOLD_MS`) ثم يُخفى إن بقي التطبيق ملء الشاشة — السحب الأول يُظهر الشريط فقط، الثاني يفتح اللوحة | `StatusBarWatchPolicy.kt:49` · `OverlayController.kt:815` |
| زمن إظهار أشرطة النظام العابرة | يحدده النظام (~3s) — والشريط يظهر معها أيضًا عبر حواف شريط اللمس | `OverlayController.kt:706` |

---

## ٤) المادة والضوء (Material & Light) — لغة iOS 26/27

### ٤٫١ المواد (Materials)
| المادة | اللون/المعرّف | المكان |
|---|---|---|
| سطح مسطّح للبانر وكبسولة الصوت | `#212223` → `FrostedGlassFallback.FLAT_SURFACE_COLOR` | `FrostedGlassFallback.kt:52` |
| زجاج القائمة/قفل الشاشة | `#1D1E20` → `MenuDragPanel.MENU_SURFACE_COLOR` | `HomeMenuViews.kt:1473` |
| زجاج البانر الشفاف (وضع light) | `IOS27_LIGHT_SURFACE_COLOR` | `IosNotificationBanner.kt:478-495` |
| حبر البانر | يتبدّل عند luminance `0.54f` | `IosNotificationBanner.kt:84` |

> **قاعدة 1.9.80:** البانر والكبسولة **سطح صلب واحد** (بلا تدرّج sheen علوي). أي «تحسين» يعيد الـgradient = مخالفة للأسلوب الحالي.

### ٤٫٢ الضوء الداخلي الأبيض (Inner light) — بصمة المشروع البصرية
| العنصر | القيمة | المكان |
|---|---|---|
| `ShortcutInnerLight` | `THICKNESS 0.3` · `ANGLE 76°` · `FADE 1` · `OPACITY 1` · `CRYSTAL_FILL 18/255` | `LauncherGlassViews.kt:802-807` |
| `HomeInnerLight` | نفس الملف الشخصي: AGSL على API 33+، وإلا bitmap في `LruCache` | `LauncherGlassViews.kt:828-860` |
| استخدامه | أيقونات، ويدجت، dock، كبسولات بحث، بانر، كبسولة الصوت | `HomeAppearance.kt:157-264` · `IosNotificationBanner.kt:908-926` · `HomeSearchPullView.kt:93` |

**لا ترسم إطارًا مغلقًا (stroke) ولا «rim gradient» يدويًا** — البانر والكبسولة مرّا بهذه التجربة (1.9.76–1.9.79) وأُلغيت. دائما `HomeInnerLight`.

### ٤٫٣ سلّم الزوايا (Radii)
`18` (بلاطة CC صغيرة) · `21` (radius البانر) · `22` (شريط/ساعة) · `24` (زجاج قفل البانر) · `25` (بحث المكتبة) · `28` (قائمة) · `30` · `32` · `36` · `38` · `46` (بطاقة الرئيسية عند الفتح) · `999` (كبسولة).
الأماكن: `ControlCenterOverlayView.kt:1085,1846,3560,3748` · `ControlCenterExpandedModal.kt:1594,1722,1824,1934` · `IosNotificationBanner.kt:90,388,450` · `UnlockPhysics.kt:95`.

### ٤٫٤ الظل (Shadow)
- البانر المسطّح: `elevation = 3.5dp` **ثابت** لكل الحركة (`IosNotificationBanner.kt:96,505`) وoutline alpha 0.4 (`:511`).
- زجاج الشاشة/اللوحات: `12dp` (`:505`).
- ❌ ممنوع تحريك الظل أو تبديله بين «settled/unsettled» أثناء الأنميشن.

### ٤٫٥ الضباب والانكسار (Blur & Refraction)
| التقنية | المكان |
|---|---|
| محرك الزجاج AGSL (شاشة القفل/المركز) | `LiquidGlassShaders.kt` |
| نفس المحرك C++/JNI | `android/app/src/main/cpp/glass_core.h` · `glass_jni.cpp` · `NativeGlass.kt` |
| ضباب Spotlight الكامل (Gaussian) | `LauncherHomeView.kt:7778` وما بعدها |
| ضباب 3-pass box للمجلد/القائمة | `LauncherHomeView.kt:5082` |
| حبة السحب للبحث (blur فقط بلا انكسار) | `HomeSearchPullView.kt:27-36` |
| كبسولة المفتاح: انكسار حقيقي من خرائط PNG | `LiquidGlassSwitchPainter.kt` · `assets/glass/switch_displacement.png` · `switch_specular.png` · `REFRACTION_EDGE_DP 11.4` (`LiquidGlassSwitchView.kt:116`) |

---

## ٥) خريطة الشاشات — بالتفصيل

### ٥٫١ شاشة القفل → الرئيسية (Unlock)
- النابض: `UnlockTransitionDriver.kt:18` (`210/29`)، القيادة عبر `Choreographer`، مع `reduceMotion` (احترام إعدادات إمكانية الوصول).
- الخرائط (كله في `UnlockMotion.sample` — `UnlockPhysics.kt:117-162`):
  - `lockT = smoothstep(0, 0.70)`: الساعة/القفل ترفع ‎−30dp‎ وتصغر ‎→0.91‎ وتتلاشى `(1−t)^1.35`.
  - `chromeT = smoothstep(0, 0.46)`: شرائط النظام تتلاشى أسرع `(1−t)^1.5`.
  - `homeT = smoothstep(0.14, 1)`: الرئيسية `scale 0.902→1` و`lift 30dp→0`.
  - `radiusT = smoothstep(0.42, 1)`: radius البطاقة `46dp → 0`.
  - الخلفية تندفع للأمام `WALL_PUSH 0.035` (لا تصغر أبدًا — center-crop).
  - تعتيم `0.18` يزول بعد منتصف الحركة.
- شروط الالتزام (commit): `progress ≥ 0.36` أو سرعة ‎≤ −520dp/s‎ أو مسافة ‎≥120dp‎ (`UnlockPhysics.kt:103-105,164-167`).
- كاسكيد الدخول بعد الفتح: `HomeEntrance` (`UnlockPhysics.kt:174-230`) — 520ms، تأخير 24ms + 190ms × وزن المسافة، `alpha` ينتهي عند 0.52 من الزمن.

### ٥٫٢ الساعة (Clock)
- الرسم/الأرقام: `ClockGlyphRenderer.kt` (تدرّج الأرقام، stroke، تحويل المسار) + `ClockStyleMath.kt` (رياضيات التحجيم/الشفافية) + `ClockLayerView.kt` (الزجاج، الحجم، التتبّع أثناء السحب).
- كروم التخصيص (النقاط القابلة للسحب): فتح 240ms `Overshoot(1.05)`، نبض 1600ms، إغلاق 170ms `Decelerate(1.6)` — `ClockLayerView.kt:1252-1305`.
- تحجيم الساعة أثناء الفتح/الإشعارات يمر عبر نابض `MainActivity.kt:241` (ساعة + fit + إزاحة الإشعارات كلها بنفس ω/ζ).
- تغيير الخط/اللون/الزجاج: `smartMorphAnim` 440ms iosEase (`MainActivity.kt:2592`) + `ClockGlyphRenderer` للخطوط الـ28 المضمّنة.

### ٥٫٣ مركز التحكم (Control Center)
- فتح/إغلاق: `ControlCenterOverlayView.kt:185` — **هذا هو النابض المرجعي** الذي استُلهمت منه بقية الحركات (ω 15.2 / ζ 0.78).
- تقليب الصفحات داخل المركز: ω 12.6 / ζ 0.62 (`:198`).
- المطاط العمودي (overscroll): ω 13.5/0.62 (`:1191`) و 13.6/0.62 (`:1411`).
- ضغط البلاطات: `scale 1.035f/1.06f` بـ110–150ms مع `Overshoot 1.5–1.75`، والإفلات 300–420ms `Overshoot 1.6–2.3` (`:1608, 1746, 1927, 2090, 2108, 2418`).
- محتوى البطاقة الموسّعة: كاسكيد 380–480ms `Overshoot 1.55–2.0` (`ControlCenterExpandedModal.kt:316-368`) + نابض فتح/إغلاق `:120`؛ وكاسكيد المركز نفسه 380–500ms `Overshoot 1.55–2.1` (`ControlCenterOverlayView.kt:3268-3324`).
- الزوايا: 18/32/36/46dp — `ControlCenterOverlayView.kt:1085,1846,3560,3748`.

### ٥٫٤ الإشعارات (Banner / Shade / Lock stack)
- **البانر (البصمة الأيقونية):**
  - يولد من تحت ساعة شريط الحالة: pivot أفقي `0.13` LTR / `0.87` RTL (`IosNotificationBanner.kt:80-81`)، pivotY = 0.
  - الحجم الابتدائي: `ORIGIN_SCALE_X 0.11` و`ORIGIN_SCALE_Y 0.15` (`:2127-2128`)، ثم `translationY = −16dp` (tuck).
  - التسلسل: هبوط عمودي + استطالة رأسية أولًا (Y 430/0.68 بسرعة 290dp/s، SY 470/0.72 بسرعة 1.4)، ثم انفراج أفقي مرن (SX 225/0.70 بسرعة 0.45) — `:1751-1753`.
  - الظهور بـ`alpha` 68ms فقط؛ الإغلاق يطويه بنفس المسار: تلاشٍ 155ms بتأخير 55ms مع نوابض انطواء 390/320/350 وζ 0.90 (`:1850-1857`).
  - الشكل عند الراحة: ارتفاع 3.5dp، radius 21dp (مسطّح) / 24dp (زجاج قفل)، مادة `#212223`.
  - ساعة/حجم البانر الأفقي في الوضع الأفقي: العرض يُعاد حسابه عند كل تغيّر مقاس (1.9.83).
- **مركز الإشعارات (الشاشة المقفلة):** `NotificationCenterView.kt` — السحب يفتح/يغلق بـ`expandFrac` والأرضية `settleExpandProgress` (`:547-568`): شرائط ‎−105dp/s‎ للفتح، ‎+210dp/s‎ للإغلاق، 18dp سحبة خفيفة، أو عتبات 0.22/0.65. فراغ الصفوف بنابض 16.5/0.62 (`:2335`) يتدرّج لكل صف (`:779`).
- **الستارة (over other apps):** `NotificationShadeOverlayView.kt:177` (12.2/0.50 فتح — «تفتح كأنها تسقط»، 17.6/0.90 إغلاق)، فراغ الصفوف `:792`، منحنى المسح `:135`.
- **جسر النص/الارتفاع:** `NotificationBodyText.kt` (2 أسطر → 6 عند السحب). `ShadeScrollPhysics.kt` للمطاط عند الحدود، `ShadeViewport.kt` للنوافذ الافتراضية.

### ٥٫٥ اللانشر / الشاشة الرئيسية (Launcher) — «أسلوبي»
النموذج البصري: **iOS 26/27** — شبكة 4×6 (`LauncherLayout.kt:20`) + dock (page −1, 4 خانات) + نقاط صفحات + مجلد 3×3 ثابت + ويدجت 1..4×1..6.

| الحركة | الأرقام | المكان |
|---|---|---|
| سحب الصفحات | `pageSnap k330/c36`، حافة `k210/c24` + rubber anisotropic + ميل 3D + sheen + spring-back | `HomeWorkspacePager.kt:73-81` |
| نقاط الصفحات | ذيل سائل `k280/ζ0.66` | `HomePageDotsView.kt:20-22` |
| فتح المجلد | ω **9.8** / ζ **0.58** (bloom ~10% فوق 1.0) — العرض يُقصّ `−0.45..1.16` بـ3 خطوات | `LauncherHomeView.kt:6364` (الصنف) · `:6389-6390` (ω/ζ) · `applyFolderProgress` `:6429` |
| سحب المجلد بالإصبع | مقاومة مطاطية: نمو بعد 1.0 بـ`0.22`، وضغط تحت 0 بـ`0.45`، ثم قصّ `−0.45..1.12` | `LauncherHomeView.kt:6555-6572` |
| إغلاق المجلد | ω 11.8 / ζ 0.82 (بلا bounce بعد الإغلاق) | نفس الموضع · `closeFolderWindow` `:6528` |
| FLIP عند التحرير | ω15.2/ζ0.78 وmaxOvershoot 1.09 (كان 220ms خطي — لا تعده) | `HomeReflowMotion.kt:9-40` |
| شبح السحب | ω12.6/ζ0.60 + jelly 0.14 + overshoot 1.14 | `LauncherHomeView.kt:41` |
| اهتزاز وضع التحرير | ±2.25° على 3.55–4.15Hz، phase/dir مشتقّة من `id.hashCode()`، مغلّف 140ms، وويدجت أكبر = سعة أقل 0.5–1.05° | `LauncherHomeView.kt:1771-1791` · `ensureJiggleParams` `:1793` |
| dwell لإنشاء مجلد | 420ms ثابتة لكل هدف (`HomeFolderDwell.delayMs`) | `HomeFolderDwell.kt:4` |
| تحجيم الويدجت | سحب k400/c35 → إفلات k231/c24، مقياس 1.36 كحد للمطاط، سقف 1.6s | `HomeResizeSpring.kt:16,109-113` · `LauncherHomeView.kt:10700` |
| تحريك الويدجت داخل الشبكة | `HomeEditSession` (baseline ثابت + preview) — لا تُدخل تقريبًا عكسيًا | `HomeEditSession.kt:6` |
| مكتبة التطبيقات | `k320/ζ0.84` للانزلاق، محتوى 420ms، blur 260ms، إغلاق 250/210ms، شريط الأبجدية 200–360ms | `HomeAppDrawerView.kt:300,210,317,342-343,467-510` |
| سحب المكتبة من الأسفل | عتبة: `progress ≥ 0.32` أو (`≥0.12` وسرعة ‎<−850‎) | `HomeAppDrawerGesture.kt:31-35` |
| Spotlight (سحب للأسفل) | veil blur يُمسح بالإصبع، حبة البحث 340/330ms، تسليم بلا انقطاع | `HomeSearchPullView.kt` · `setSearchPullDepth` `LauncherHomeView.kt:7929` |
| Spotlight (دخول) | لوحة 150–160/0.84، صفوف 135–165/0.82–0.85، حبة morph 155–175/0.72–0.80 | `LauncherHomeView.kt:9603-9673` |
| Spotlight (خروج) | لوحة 340ms، زر 250ms، حبة 390ms، زر الرئيسية 340ms + تأخير 120ms | `LauncherHomeView.kt:9763-9800` |
| القائمة المنسدلة | `openSpring 198/20` · `closeSpring 305/26` (تتحوّل من metaball → teardrop → عدسة → بطاقة 28dp) | `HomeMenuViews.kt:951-952` · `:1984` · `LauncherHomeView.kt:2638-2710` |
| ضغط أي صف في القائمة | 80ms → 0.92 ثم 260ms `Overshoot 1.7` | `HomeMenuViews.kt:797-808` |
| أيقونات الرئيسية | `HomeEditItemView` (matte + glyph + innerLight + sprite baking) | `HomeEditItemView.kt` · `HomeAppearance.kt` |

> **الأشياء التي «تعجبك» ويجب عدم لمسها بلا سبب:** bloom المجلد (9.8/0.58) · هبوط FLIP (15.2/0.78) · مطاط الصفحات (330/210) · اهتزاز التحرير (±2.25°) · قائمة 198/305 · سرعة البانر (225–470).

### ٥٫٦ لوحة التخصيص (Editor Sheet)
- انزلاق 23.5/0.86 فتح · 26.0/0.94 إغلاق · morph 22.0/0.87 (`EditorSheetView.kt:229-241`).
- حدّ الإقفال: `sheetSlideY ≥ max(120dp, 0.72·الارتفاع)` أو `alpha ≤ 0.03` (`:253-254`).
- بطاقة مختارة داخل اللوحة: 360ms `Overshoot 1.25` + سكريم 180ms (`:3083-3085`).
- أزرار التبويب/التبديل: 240ms `Overshoot 1.6`، ومقابض التمرير 155ms `Decelerate 1.4` و235ms (`:3174-3203`).
- المطاط: 21.5/0.78 عمودي (`:591`) و22.5/0.80 أفقي (`:903`).

### ٥٫٧ الموسيقى (Music)
- اللوحة: نفس لغة لوحة التخصيص (23.5/26.0).
- الغلاف والموضع: مضغوط 34/0.88 و32/0.86، سكون 23.5/0.56 و24.5/0.54 (`MusicLibraryOverlayView.kt:991-1004`).
- أزرار النقل: 80/85ms ضغط → 260ms `Overshoot 1.7` (`:1471-1477, 1553-1559`).
- تشغيل/إيقاف في شاشة القفل: `MediaController.kt` (`setSheetOpen` يتفاعل مع `LauncherHomeView`).

### ٥٫٨ قفل PIN
- لوحة الأرقام: `ω30/ζ0.68` ضغط، `19.5/0.42` إفلات (مرتد قليلًا)، توهّج 32/0.82 و13.5/0.66 (`PasscodeOverlayView.kt:1112-1119`).
- المنحنى العام: `iosEase` (`:49`)؛ السحب/الاهتزاز عند الخطأ: `PinSetupSession`, `UnlockPhysics`.

### ٥٫٩ كبسولة الصوت + المفتاح (Volume & Switch)
- الكبسولة: 7 نوابض مستقلة (ظهور/توسّع/تعبئة/مطاط/سحب/ضغط/نبض) — `VolumeCapsuleView.kt:377-422`. المادة `#212223` + inner light متكيّف مع المستوى (`:808`).
- **مكان النافذة (1.9.87):** العرض 104dp والارتفاع 276dp (`VolumeCapsuleView.kt:187-188`)، لكن المكان يُحسب من **حدود الشاشة الحقيقية** لا من `displayMetrics` العمودية: `y = clamp(0.45·H − h/2, bandTop, H − h − navBottom)` (`VolumeCapsulePlacement.kt:32`، يُستدعى من `OverlayController.kt:800` ويُعاد ترتيبه عند الدوران في `:246`). لا تُعِد أبدًا حساب المكان من `resources.displayMetrics.heightPixels`: في الوضع الأفقي تبقى عمودية فتُزيح النافذة خارج الشاشة (هذا سبب «تنقص من الأسفل»).
- **سقف ارتفاع الرسم:** إذا كانت النافذة أقصر من 276dp يُقصّ ارتفاع الحبة إلى `height − 4dp` (`VolumeCapsuleView.kt:698`)، وإن تجاوز نزيف المطاط/الإفلات الحدّ السفلي تُزح النقاط للداخل بدل القص (`:728`).
- المفتاح: مرجع kube.io حرفيًا (`LiquidGlassSwitchView.kt:30-45`): قرص أبيض صلب في السكون، ويتحوّل إلى كبسولة زجاجية أثناء السحب مع انكسار حقيقي. لا تغيّر نسب 54/22.6125/49.275/31.05/19.54125.

### ٥٫١٠ الخلفيات والعمق
- `WallpaperEngine.kt` (توليد)، `WallpaperInk.kt` (لون الحبر)، `WallpaperThemeAI.kt` (تحليل)، `AdaptiveTheme.kt`، `AIDepthManager.kt` (ML Kit عمق)، `DepthRevealOverlayView.kt` (كشف العمق: 260/210ms + iosEase).
- تغيير الخلفية/الزجاج يمرّ عبر `smartMorphAnim` 440ms iosEase (تلاشي مركّب لا قطع).

### ٥٫١١ القياس (Perf)
- `PerfMonitor.kt` يسجّل أسماء تفاعلات يمكن الاستناد إليها عند قياس أثر أي تعديل: `home.searchOpen`, `home.jiggleFrame`, `home.blurBackdrop`, `banner_hide`, `pager_swipe_start`, `away_system_gap`, `overlay_banner`…
- أي حركة جديدة يجب أن تُقاس عبره (خصوصًا إذا أضفت `invalidate()` داخل `onDraw`).

### ٥٫١٢ شريط الحالة فوق التطبيقات — مرآة شريط نظام (1.9.88)
- **القاعدة الوحيدة للإخفاء:** `StatusBarWatchPolicy.shouldConceal(statusBarVisible, appForeground, locked, interactive, suppressed)` — أي `!statusBarVisible ∧ !appForeground ∧ !locked ∧ interactive ∧ !suppressed` (`StatusBarWatchPolicy.kt:51`). لا يوجد مصدر حقيقة ثانٍ ولا «وضع مشاهدة» منفصل: **شريط النظام مرئي ⇒ شريطنا مرئي، مخفي ⇒ يختفي**.
- **قراءة الإشارة (1.9.89 — مهم):** `WindowInsetsCompat.isVisible(Type.statusBars())` على نافذة الشريط **يُستخدم كدليل إيجابي فقط**: إن قال «مرئي» ⇒ أظهر. أما الإخفاء فيتطلب أن يقول مسبار البانر `IosNotificationBannerOverlay.isForegroundImmersive` إن التطبيق ملء الشاشة فعلًا (`OverlayController.kt:674`). السبب: في مسار «الرسم فوق التطبيقات» يُرسم الشريط **أسفل** شريط النظام (`y = statusBarHeight`)، فلا تتقاطع النافذتان أبدًا وتبقى `isVisible(statusBars)` كاذبة دائمًا — وهذا ما جعل 1.9.88 يخفي الشريط فوق كل التطبيقات. أي غموض ⇒ **أظهر الشريط**. التقييم يُعاد عند كل دفعة insets (`:611`) + عيّنة أمان 600ms.
- **الحركة:** النافذة لا تُزال أبدًا: `alpha 1→0` + انزلاق كامل أعلى الشاشة بـ220ms، والعودة بـ260ms بنفس `PathInterpolator(0.22,1,0.36,1)`؛ وعند إعادة الإضافة (`animate = false`) تُتبنّى الحالة بلا وميض (`OverlayController.kt:699`).
- **السحبة من الأعلى فوق أي تطبيق = لوحة OClock** (`OverlayController.kt:754,745`): شريط لمس يبدأ من **الحافة العليا تمامًا** (`y = 0`). ارتفاعه يتغيّر مع الحالة: **الشريط مرئي** ⇒ الشريط + شريط النظام تحته (`statusBarBandHeightPx() + bandOffset`) حتى يكسب سحبنا لا SystemUI؛ **الشريط مخفي** (فيديو) ⇒ **14dp فقط** حتى لا تبتلع لمسةً على أدوات الفيديو العلوية. يُضاف طوال جلسة التطبيق الآخر ويُزال فقط في اللانشر/شاشة القفل. النصف الأيسر = مركز التحكم، الأيمن = الإشعارات (خرائط 1.9.56). `bandInteractive` يمنع تمرير اللمس إلى شريط مخفي.
- **درس مهم (1.9.90):** كشف السحب **يجب أن يكون في `onTouchEvent`** لأن `TriggerStrip` عنصر بلا أبناء: بعد أن يستهلك `ACTION_DOWN` بنفسه لا يعود الإطار يستدعي `onInterceptTouchEvent` أبدًا — ولهذا لم تُفتح أي لوحة فوق التطبيقات قبل 1.9.90.
- **لا تحويل للطلبات:** ما فعله 1.9.87 (تحويل طلب لوحة SystemUI إلى إظهار مؤقّت) أُلغي — طلب لوحة نظام فوق تطبيق يُستبدل بلوحة OClock مجددًا (`showPanelFromSystemUi`).

---

## ٦) جدول «أريد أعدّل → المكان» (ابحث عن الكلمة)

| تريد أن تعدّل | المكان الدقيق |
|---|---|
| سرعة/ثقل فتح مركز التحكم | `ControlCenterOverlayView.kt:185` (+ `ControlCenterExpandedModal.kt:120` للبطاقة) |
| ارتداد المجلد عند الفتح (bloom) | `LauncherHomeView.kt:6389` (`omega=if(opening) 9.8f else 11.8f`) |
| اهتزاز الأيقونات في وضع التحرير | `LauncherHomeView.kt:1771-1791` (`2.25f`, `3.55f`, `0.14f`) |
| سرعة تثبيت الأيقونات بعد سحب ويدجت | `HomeReflowMotion.kt:26-28` |
| مطاط الصفحات عند أول/آخر صفحة | `HomeWorkspacePager.kt:73-81` |
| شكل حركة نقاط الصفحات | `HomePageDotsView.kt:20-22` |
| فتح/إغلاق البانر ومكان مولده | `IosNotificationBanner.kt:1751-1753` · `:1855-1857` · pivot `:80-81` · الحجم `:2127-2128` |
| شكل/لون/زاوية البانر | `IosNotificationBanner.kt:90` (radius) · `:96` (ظل) · `:495` (مادة) · `:908-926` (inner light) |
| سرعة ستارة الإشعارات أو فراغ صفوفها | `NotificationShadeOverlayView.kt:177` · `:792` · `:1792-1793` |
| فتح/إغلاق مركز إشعارات القفل | `NotificationCenterView.kt:2335` · عتبات `:547-568` |
| ثقل لوحة التخصيص أو مطاطها | `EditorSheetView.kt:229-241` · `:591` · `:903` |
| حركة أزرار التخصيص (ضغط/إفلات) | `EditorSheetView.kt:1214-1220` · `:3174` |
| نابض فتح القفل (ثقل الفتح) | `UnlockTransitionDriver.kt:18` |
| شكل/مسافات حركة الفتح (radius, zoom, dim) | `UnlockPhysics.kt:117-162` |
| كاسكيد دخول الأيقونات | `UnlockPhysics.kt:174-230` |
| فتح/إغلاق مكتبة التطبيقات | `HomeAppDrawerView.kt:300` · `:210` · `:317` · `:342-343` |
| عتبة سحب مكتبة التطبيقات | `HomeAppDrawerGesture.kt:31-35` |
| Spotlight دخول/خروج | `LauncherHomeView.kt:9603-9673` · `9763-9800` · منحنيات `:7856-7860` |
| حبة السحب للبحث | `HomeSearchPullView.kt:41-42` · `:199-227` |
| القائمة المنسدلة (فتح/إغلاق/شكل) | `HomeMenuViews.kt:951-952` · `:1742` (AGSL) · `LauncherHomeView.kt:2638` |
| كبسولة الصوت (كل النوابض) | `VolumeCapsuleView.kt:377-422` |
| مكان كبسولة الصوت (عمودي/أفقي/دوران) | `VolumeCapsulePlacement.kt:32,51` · `OverlayController.kt:773` · `:242` |
| إخفاء/إظهار شريط الحالة (يتبع شريط النظام) | `StatusBarWatchPolicy.kt:38-56` · `OverlayController.kt:674,646,666` |
| سحبة من أعلى الشاشة فوق أي تطبيق تفتح لوحة OClock | `OverlayController.kt:754,745` · `StatusBarWatchPolicy.kt:88` (`gestureStripHeightPx`) · كشف السحب `:1474` (`maybeStartGesture`) |
| مفتاح التشغيل الزجاجي | `LiquidGlassSwitchView.kt:103-118` · `LiquidGlassSwitchPainter.kt` |
| لوحة PIN (ضغط/توهّج) | `PasscodeOverlayView.kt:1112-1120` |
| الضوء الداخلي الأبيض (كل السطوح) | `LauncherGlassViews.kt:802-807` |
| اللون المسطّح للبانر/الكبسولة | `FrostedGlassFallback.kt:52` |
| لون/شفافية قائمة الزجاج | `HomeMenuViews.kt:1473` |
| الضباب (بوكيه/سبوتلايت/بحث) | `LauncherHomeView.kt:5082` · `:7778` · `HomeSearchPullView.kt:47` |
| انكسار الزجاج AGSL/C++ | `LiquidGlassShaders.kt` · `cpp/glass_core.h` · `cpp/glass_jni.cpp` |
| تخطيط الشبكة (أعمدة/صفوف/صفحات) | `LauncherLayout.kt:20` (`COLUMNS 4, ROWS 6, MAX_PAGES 32`) |
| مؤقت dwell للمجلد | `HomeFolderDwell.kt:4` (`420L`) |

---

## ٧) الحراس — ما سيكسر إن عدّلت الأرقام

### ٧٫١ اختبارات Node (نصية صارمة) — `scripts/app.test.mjs`
تقارن **نصوصًا حرفية**، فتغيير `15.2f` إلى `15.4f` يفتح اختبارًا أحمر:

| السطر | ما يفحصه |
|---|---|
| `:579-580` | `omega = 12.6f` / `zeta = 0.62f` (صفحات CC) |
| `:587-588` | `omega = if (opening) 15.2f else 19.2f` / `zeta …0.78f/0.96f` |
| `:660-661` | ستارة: `12.2f/17.6f` و`0.50f/0.90f` |
| `:1331-1332` | مجلد الرئيسية: `omega=if(opening) 9.8f else 11.8f` / `zeta=… .58f/.82f` |
| `:1404` | `private val omega: Float = 15.2f` (HomeReflowMotion) |
| `:2062-2064` | لوحة الإعدادات: `23.5f/26.0f`، `0.86f/0.94f`، `22.0f` |
| `:2385` | `.setDuration(340L)` (Spotlight) |
| `:2452` | `setDuration(250L)` (إغلاق المكتبة) |

➡️ عند تعديل أي رقم منها: حدّث نفس السطر في `scripts/app.test.mjs` **في نفس التغيير** (لا تعطّل الاختبار).

### ٧٫٢ اختبارات Kotlin (منطق الفيزياء)
`UnlockPhysicsTest.kt` · `HomeEntranceTest.kt` · `HomeReflowMotionTest.kt` · `HomeResizeSpringTest.kt` · `HomePolishContractTest.kt` (فيه `HomeReflowMotion(omega=12.6f,zeta=.60f,jellyStretch=.14f,maxOvershoot=1.14f)` في `:462`) · `ShadeScrollPhysicsTest.kt` · `ShadeViewportTest.kt` · `StatusBarWatchPolicyTest.kt` · `VolumeCapsulePlacementTest.kt` · `HomeAppDrawerGestureTest.kt` · `ClockStyleMathTest.kt` · `LauncherVisualTest.kt`.

### ٣٫ب سياسة الطبقة والاتساع (1.9.92) — `OverlayBackdropPolicy.kt`

- **الخلفية هي خلفية الهاتف دائمًا:** اللوحتان ترسمان `backdrop.blurredBitmap ?: backdrop.wallBitmap` مع نفس scrim شاشة القفل (118 فاتح / 104 غامق؛ ومركز التحكم يبقي `palette.scrimColor`) — **حتى فوق تطبيق آخر**. قبل ذلك كانت اللوحة تتخطى الخلفية وتعتمد `FLAG_BLUR_BEHIND` الذي يتجاهله أغلب الأجهزة، فيظهر الفيديو بين البطاقات. `scrimAlpha(wallpaperAlpha, wallpaperDrawn)` لا يستخدم المادة 152 إلا عند غياب صورة الخلفية كليًا.
- **وحدة dp واحدة لكل لوحة مبنية:** `dens` في اللوحتين قيمة ثابتة تُحسب مرة واحدة عند البناء بـ`OverlayBackdropPolicy.panelDensity(...)` من `currentWindowMetrics` الحية، وليس من خاصية تُحسب في كل رسم (تلك الخاصية كانت تخلط مقاسين في تخطيط واحد → بلاطات ضخمة وتداخل اللوحات).
- **إعادة بناء عند الدوران:** `OverlayController.rebuildPanelViewsForOrientation()` يعمل من `onConfigurationChanged` (ويتجاهل تغيرات uiMode/اللغة): يُزال النافذة و`removeAllViews()` ثم `ensurePanelViews()` ليُبنى التخطيط من جديد، و`showPanelFromSystemUi(wasOpen)` يعيد فتح اللوحة التي كانت مفتوحة. مقاس الوضع العرضي: هدف `LANDSCAPE_TARGET_HEIGHT_DP = 740f` وأرضية `LANDSCAPE_MIN_SCALE = 0.68f`.
- **تبديل لوحة النظام (1.9.91):** `panelForCoveringSystemWindow(pkg, cls, coversScreen)` + `coversMostOfScreen()` (≥ 45% من الشاشة، مع استثناء recents/keyguard/volume/statusbar/dialog).

### ٧٫٣ الحالة الحالية (تم التحقق)
- `npm test` = **102 اختبارًا، كلها خضراء** (≈2.6s) على هذه الشيفرة.
- اختبارات Kotlin: 287 `@Test` في 40 ملفًا (تُشغَّل في CI فقط: لا JDK/Android SDK محليًا).

---

## ٨) وصفة تعديل حركة بأمان (5 خطوات)

1. **حدّد العائلة:** هل هذا نابض (ω/ζ) أم مدة ثابتة أم مادة/ضوء؟ (اذهب للجدول §٢ أو §٣ أو §٤).
2. **عدّل رقمًا واحدًا فقط** أولًا (ω للفتح مثلًا)، وأبقِ ζ كما هو إلا إذا كان المطلوب تغيير «الشخصية» لا «السرعة».
3. **طابق النظير:** إذا كان السطح يُفتح ويُغلق، عدّل الرقمين معًا (فتح 15.2/0.78 ↔ إغلاق 19.2/0.96) وإلا سيشعر المستخدم بأن الفتح والإغلاق من تطبيقين مختلفين.
4. **لا تلمس أثناء الحركة:** الظل، الـradius، نوع الـlayer، أو `setRenderEffect` — تُضبط قبل الحركة وبعدها فقط.
5. **شغّل `npm test`**؛ إن فشل نصيًا فحدّث `scripts/app.test.mjs` بنفس القيمة، ثم اطلب بناء CI للتأكد من Kotlin.

---

## ٩) «iOS 27» كما هي مطبقة هنا — قاموس المصطلحات

| المصطلح | معناه في هذا المشروع | المثال المرجعي |
|---|---|---|
| Bloom | تولد من نقطة صغيرة (miniature) وتتفتّح بتجاوز مرن | البانر `IosNotificationBanner.kt:1751` · المجلد `LauncherHomeView.kt:6389` |
| Settle | هبوط حريري ζ 0.78–0.88 بلا تذبذب مرئي | CC `:164` · FLIP `HomeReflowMotion.kt:26` |
| Rubber band | مقاومة غير خطية بعد الحد + spring-back | `ShadeScrollPhysics.kt:5` · `HomeWorkspacePager.kt:73` |
| Inner light | حدّ أبيض داخلي متدرّج باتجاه 76° بلا stroke | `LauncherGlassViews.kt:802` |
| Flat material | سطح صلب `#212223` بلا تدرّج (1.9.80+) | `FrostedGlassFallback.kt:52` |
| Motion blur | ضباب اتجاهي عابر أثناء الـbloom (API 31+) | `IosNotificationBanner.kt` (عبر `setRenderEffect`) |
| Shared-element morph | عنصر واحد يتحوّل من مكان لآخر بلا قطع | حبة Spotlight `LauncherHomeView.kt:8687-8691` · القائمة `HomeMenuViews.kt:1984` |
| Velocity handoff | تسليم سرعة الإصبع للنابض (لا تبدأ من صفر) | `UnlockSpring.kick` `UnlockPhysics.kt:44` |
| Reduce motion | نفس التلاشي بلا توسّع هندسي | `UnlockMotion.sample(progress, reduceMotion)` `UnlockPhysics.kt:117,119` |
| Liquid Glass (حقيقي) | انكسار SDF/bezel + IOR 1.48 على GPU | `LiquidGlassShaders.kt` · `glass_core.h` |

---

## ١٠) ملاحظات دقة (تحقّق، لا تعديل)

- `AGENTS.md` و`PROJECT_GUIDE_AR.md` كانا يذكران إصدارات قديمة (1.9.68 / 1.9.72) — الصحيح الآن **1.9.86**، وقد حُدِّثا مع هذا الملف.
- عدد ملفات الكوتلن الآن **85** (66,672 سطرًا) واختبارات Node **102** (`StatusBarWatchPolicy.kt` و`VolumeCapsulePlacement.kt` أُضيفا في 1.9.87، وقاعدة الشريط أُعيدت كتابتها في 1.9.88 ثم صُحّحت في 1.9.89: insets دليل إيجابي فقط).
- هذا الملف **وثائقي فقط**: لا يغيّر أي سلوك، ولا تفحصه الاختبارات.
- `web/` (index.html) هو **النموذج المرجعي للرياضيات والسلوك** لا واجهة التطبيق؛ حركات التطبيق الحقيقية هي الموصوفة هنا (Kotlin).
- أصول الأسلوب: 28 خط TTF في `android/app/src/main/assets/fonts/`، وخرائط زجاج المفتاح في `assets/glass/`.

---

*آخر تحديث: 2026-12-25 · الشيفرة المرجعية: `versionName '1.9.91'` · أُعدّ بعد مراجعة كاملة لـ84 ملف Kotlin + سكربتات الاختبار.*
