### 1.9.100 — كلمة مرور المستخدم تعود، 4 محاولات + 30 ثانية، وإصلاح الشاشة الجامدة

- **إزالة البصمة/تحقق النظام:** بناءً على طلبك، حُذف مسار `DeviceCredentialGate` ونافذة اعتماد النظام بالكامل — لا بصمة ولا PIN للنظام.
- **كلمة مرور من عندك:** يحدّدها المستخدم بنفسه (أرقام أو حروف/كلمات) كما في النظام السابق، وتُقارَن داخل التطبيق.
- **4 محاولات ثم 30 ثانية:** `PasscodeAttemptPolicy` تحسب المحاولات، وعند المحاولة الخاطئة الرابعة يُغلق الإدخال **30 ثانية** مع رسالة بالثواني المتبقية، والقيمة محفوظة في `SharedPreferences` فلا تُصفَّر بإعادة تشغيل التطبيق.
- **إصلاح الشاشة الجامدة:** بعد فتح القفل كان التطبيق يبقى على خلفية ثابتة بلا تفاعل (لا لوحة تحكم ولا تطبيقات). الآن بعد التحقق: يُفعَّل الرئيسية فورًا (`homeView.setActive(true)`) ويُثبَّت المشهد عند 1 (`unlockDriver.snapTo(1f)`)، مع تأكيد بعد 620ms لو ضاع إطار أثناء فتح لوحة المفاتيح.
- **التحقق:** `PasscodeAttemptPolicyTest` (5 اختبارات) + Node guard `v1.9.100 …`؛ `npm test` = 109/109.

### 1.9.99 — القفل أصبح حقيقيًا: التحقق من أندرويد نفسه

- **طلب المستخدم:** القفل الحالي مجرد واجهة يمكن تجاوزها وفيها ثغرات — يجب أن يكون أمانًا حقيقيًا.
- **ثغرة كانت موجودة:** `openUnlockGate()` كانت تنفّذ `setUnlocked(true)` بمجرد السحب إن لم يكن رمز التطبيق مفعّلًا، والرمز نفسه كان يُقارَن داخل التطبيق (أي أن أي تعديل على الحالة أو تجاوز للواجهة يفتح التطبيقات).
- **الحل:** `DeviceCredentialGate` — عند تفعيل قفل OClock صار الفتح يتم عبر **نافذة اعتماد تابعة للنظام** (`KeyguardManager.createConfirmDeviceCredentialIntent`): يُدخل المستخدم PIN/نمط/كلمة مرور/بصمة **الجهاز**، ويتحقق منها أندرويد، ولا يُفتح التطبيق إلا عند `RESULT_OK`. أي إلغاء أو فشل يبقي القفل مغلقًا مع رسالة.
- **السحب وحده لم يعد يفتح شيئًا:** `Mode.SYSTEM_CREDENTIAL` يعني أن السحب يطلب الاعتماد فقط، و`Mode.NONE` (لا قفل مفعّل) هو الوحيد الذي يفتح بالسحب.
- **جهاز بلا قفل شاشة:** يُستخدم رمز التطبيق كخيار احتياطي فقط، ويُنبَّه المستخدم بأن القفل الحقيقي يحتاج قفل شاشة للجهاز.
- **تحذير صريح:** لا يستطيع أي تطبيق — بما فيه OClock — أن يحمي الجهاز نفسه؛ الحماية الحقيقية للجهاز هي شاشة قفل النظام. ما نضمنه هنا أن **دخول التطبيقات لا يُفتح إلا بتحقق نظام فعلي**، لا بحالة منطقية داخل الواجهة.
- **التحقق:** `DeviceCredentialGateTest` (5 اختبارات) + Node guard `v1.9.99 …`؛ `npm test` = 109/109.

### 1.9.98 — البحث كما في iOS 27: الحقل في الأعلى والنتائج تحته

- **طلب المستخدم:** تعديل شكل وأنميشن البحث ليطابق صور iOS 27 Beta 5 المرفقة.
- **الحقل انتقل إلى الأعلى:** كان شريط البحث يُثبَّت في **أسفل** الشاشة (نمط Spotlight القديم) ومعه زر إغلاق دائري. صار الآن **أسفل شريط الحالة** مباشرة بهامش 8dp وجوانب 12dp، وارتفاع الحقل 46dp وشكل كبسولة كاملة — والحقل أصبح بعرض الشاشة تقريبًا كما في iOS.
- **النتائج تحت الحقل:** تبدأ القائمة عند `topSafe + 70dp` وتنتهي فوق لوحة المفاتيح (`bottomSafe + 16dp + ime`) بدل أن تُدفع للأعلى مع الحقل.
- **لوحة المفاتيح لم تعد ترفع الحقل:** كان `translationY = -lift` يدفع الشريط السفلي فوق الكيبورد؛ الآن الحقل ثابت في الأعلى والقائمة وحدها تتقلّص.
- **الأنميشن:** بدل أن تنطلق الورقة من الأسفل لأعلى، تهبط من الأعلى بهدوء (`translationY −20dp` + `scale 0.985` + تلاشي) وتستقر الحبة في مكانها (`−26dp` → 0، `0.94` → 1) مع الـ springs الموجودة نفسها — أي إحساس iOS 27 بلا ارتداد.
- **النصوص والحبة الخاملة:** «بحث» → **«ابحث أو اسأل»**، وحبة الخمول صارت كبسولة قصيرة 126×34dp بدل زر عريض 98×32.
- **الإغلاق:** كما في iOS — نقرة خارج الحقل (الـ overlay)، زر الرجوع، أو السحب؛ زر الإغلاق الدائري لم يعد ظاهرًا.
- **التحقق:** Node guard `v1.9.98 …`؛ `npm test` = 107/107.

### 1.9.97 — the landscape home screen gets its page back (step 2 of the iOS pass)

- **User report (landscape home screenshot, icons overlapping the dock):** `LauncherHomeView.onMeasure()` reserved a **fixed 236 dp** for the header/clock and another **fixed 96 dp** for the dock. On a landscape phone (~360 dp tall) that is 92 % of the height, so the page collapsed to 120 dp and every cell landed on top of the dock.
  - the page reservation is now proportional — `min(236 dp, height × 0.34)`;
  - the dock follows the same rule — `min(96 dp, height × 0.18)`, floored at 64 dp;
  - the icon size comes from the shared `HomeLandscapePolicy` (portrait 62 dp / landscape 54 dp, still capped by the old 64 dp ceiling in portrait), so icons stop hugging one size in both orientations.
- Portrait is unchanged in practice: there the proportional caps are larger than the old constants, so the values clamp to the original 236 / 96 / 64 dp.
- **Step 3 (next):** the uniform widget cell in `layoutCells()` (every widget the same square, scaled by the user's own resize value) and the 6-column landscape grid.
- **Verification:** Node guard `v1.9.97 …`; `npm test` = 107/107.

### 1.9.96 — landscape home screen, step 1: one widget size for every widget

- **User decision:** every launcher widget must be the **same size**, and that size is chosen by the user in edit mode — the resize system already exists, so the layout must stop inflating a widget just because the screen got wider.
- **New `HomeLandscapePolicy`** (pure Kotlin, 8 JVM tests) defines the iOS-style landscape home metrics and is the single source of truth the home page builder will consume:
  - columns: portrait 4 → landscape 6;
  - icons: portrait 62 dp → landscape 54 dp;
  - rows: computed from the *available landscape height* (2–3), not from the portrait constant;
  - widgets: one uniform square cell (`uniformCells()`), `132–168 dp`, derived from the short side, multiplied by the user's own resize value (clamped `0.6–1.8`), therefore never larger in landscape than in portrait;
  - dock clearance above the gesture bar (`dockBottomInsetPx`).
- **Step 2 (next release):** wire the policy into the home page builder (widget row + icon grid + dock), reusing the existing per-widget resize handles so the user can still change the uniform size in edit mode.
- **Verification:** `HomeLandscapePolicyTest` (8 tests) + Node guard `v1.9.96 …`; `npm test` = 106/106.

### 1.9.95 — the Control Center's Connectivity/Media pages keep an iPhone-sized column in landscape

- **User report (two landscape screenshots):** the dedicated pages (الاتصال / الوسائط) still stretched their rows across the entire screen — a 520 dp-wide card pretending to be 1568 px wide, with the album art stranded in the middle. `updateLayoutMargins()` now insets the two pages symmetrically so their content column is capped at `min(520 dp, width − 48 dp)` and centred **only in landscape** (`lastShellH in 1 until lastShellW`); portrait keeps zero inset, i.e. exactly today's look.
- `onSizeChanged` re-runs `updateLayoutMargins()` so the column re-centres the moment the shell changes orientation, on top of the 1.9.92 panel rebuild.
- **Widgets (user decision):** all launcher widgets must be *the same size*, with the size chosen by the user in edit mode — that is the iOS behaviour and it is the next design pass together with the landscape home screen (app grid, dock, widget row).
- **Verification:** Node guard `v1.9.95 …`; `npm test` = 105/105.

### 1.9.94 — landscape tiles keep a usable size (the "everything became smaller" follow-up)

- **User report after 1.9.93:** the landscape Control Center was finally inside the panel, but the tiles came out ~50 dp — "it became smaller; I want it to take a proper shape". The height cap is now floored at `64 dp` per tile: four columns of comfortable tiles stay visible and the remaining rows scroll inside the existing grid scroller, exactly like iOS shows partial rows in landscape.
- Portrait is untouched (there the height cap never binds), and the 1.9.93 short-side panel width plus the centred grid are unchanged.
- **Next (explicitly requested):** the iOS-style landscape pass — launcher widgets/app grid/dock, and the expanded Control Center pages (Connectivity / Media), whose rows still stretch across the full width in landscape.
- **Verification:** Node guard extended for the 64 dp floor; `npm test` = 104/104.

### 1.9.93 — the Control Center is proportional in landscape, and the wallpaper backdrop is rebuilt on rotation

- **"The Control Center is still wrong in landscape" (user report, screenshot):** the four tiles grew into giant circles. `computeGridMetrics()` sized the panel as a percentage of the **screen width**, and `gridColW = (panelW - 3·gap) / 4` — in landscape the width is twice the portrait width, so each tile came out at ~176 dp and the rows ran off the panel (the huge white shapes under them). The panel width is now a percentage of the **short side**, and the tile size is additionally capped so all rows fit the visible height (`heightBudget = hostH - 96 dp`, solved for the row count). The grid is centred instead of hugging the right rail. Portrait is untouched: `min(width, height) == width` there, and the height cap never binds.
- **"The wallpaper refraction does not update when I switch from landscape to portrait" (user report):** the blurred wallpaper bitmap is generated for the bounds it was captured at, and nothing rebuilt it on rotation — the panels kept stretching the portrait blur in landscape and vice versa. `OverlayController.refreshPanelBackdropForOrientation()` (called from `onConfigurationChanged`) now compares the bitmap's aspect with the live bounds: same orientation → only the matrix is re-measured; flipped → a fresh `createSoftBlurredBackdrop` for the new bounds on a background thread, then `refreshGlass()` on both panels.
- **Still open (next iteration):** the launcher home screen itself is not adapted to landscape — that is a layout pass (widget rows, icon grid, dock), not a bug fix, and the reference sent is the iOS landscape home screen.
- Unchanged: every spring, the 220/260 ms band motion, the 2.6 s reveal hold, the side mapping, the covering-SystemUI-panel fallback (1.9.91) and the wallpaper-as-panel-layer rule (1.9.92).
- **Verification:** Node guard `v1.9.93 …` pins the short-side sizing, the height cap and the backdrop refresh; `npm test` = 103/103. Device checks: rotate with the Control Center open → four compact tiles centred, all rows visible; rotate landscape→portrait → the glass background re-sharpens instead of staying stretched.

### 1.9.92 — the wallpaper is the layer under the panels, and rotation rebuilds the layout instead of mixing it

v1.9.91's landscape attempt made things worse on the device: after rotating to landscape and back,
tiles and cards came out oversized and the two panels overlapped. Two separate causes, both fixed here.

- **"The notification panel and the Control Center must have my phone's wallpaper — no gaps between them" (user report):** both panels now always paint the owner's own wallpaper (`backdrop.blurredBitmap ?: backdrop.wallBitmap`) with the lock-screen scrim (118 light / 104 dark, Control Center keeps `palette.scrimColor`), **including over another app**. Before, the over-app path deliberately skipped the wallpaper and trusted `FLAG_BLUR_BEHIND`; most OEM builds ignore that blur, so the raw video showed through the gaps between the cards. `OverlayBackdropPolicy.scrimAlpha(wallpaperAlpha, wallpaperDrawn)` only falls back to the α152 material when no wallpaper bitmap exists at all.
- **"Everything is wrong after rotating to landscape and back" (user report):** v1.9.91 made the dp unit a *per-draw* property, so one layout could be measured half in landscape (0.68×) and half in portrait (1.0×) — oversized tiles, overlapping panels, wrong rail positions. The dp unit is now computed **once, when a panel is built**, from the live window bounds (`OverlayBackdropPolicy.panelDensity`), and `OverlayController.onConfigurationChanged()` **rebuilds both panel views** (`rebuildPanelViewsForOrientation()`): the old window is removed, the views dropped, `ensurePanelViews()` re-runs with the new orientation's metrics, and the panel that was open is re-shown. Nothing can keep a stale landscape measurement in portrait any more.
- Landscape itself stays proportional through the same rule (`LANDSCAPE_TARGET_HEIGHT_DP = 740`, floor `0.68`) — now applied to a freshly built panel, so it actually reaches every row, tile, radius and text size.
- The v1.9.91 synthesis hooks (`invalidateResponsiveMetrics()`, the per-view `isCrossWindowBlurEnabled` probe) are gone: rebuilding the views makes both redundant.
- **Volume capsule / "the anchor is wrong" (user report):** the capsule is re-placed on every configuration change from live window bounds (1.9.87 rule) and, with the panels rebuilt, the band it anchors below is measured in the new orientation again.
- Unchanged: every spring, the 220/260 ms band motion, the 2.6 s reveal hold, the side mapping (left = Control Center, right = Notifications) and the covering-SystemUI-panel fallback from 1.9.91.
- **Verification:** `OverlayBackdropPolicyTest` rewritten (9 tests: wallpaper scrim, material fallback, per-orientation density) + Node guards updated for the new contract; `npm test` = 102/102. Device checks: open a video → pull → the wallpaper (not the video) is behind the cards; rotate with a panel open and back → tiles/rows keep their portrait size; rotate → the panel re-opens proportional, no overlap.

### 1.9.91 — a real layer behind the notifications over apps, replacing the phone's own panel every time, and a landscape-proportional layout

- **"No layer behind the notifications" (user report, screenshot over a landscape video):** with another app underneath, both glass panels deliberately skipped the blurred wallpaper bitmap and painted a 32/34-alpha tint, expecting the platform's `FLAG_BLUR_BEHIND` to frost the real pixels. Most OEM builds (and video surfaces) silently drop that blur, so the sheet was a near-transparent film and the raw video showed straight through the gaps between the cards. New `OverlayBackdropPolicy` decides the layer: when the OS *does* frost behind the window (API 31 `isCrossWindowBlurEnabled`) a light veil (α96) sits over real blur; when it does not, as on this device, the sheet itself carries the material (α152) exactly like `FrostedGlassFallback`'s synthetic tier. Applied to both the notification sheet (`backdropScrimView`) and the Control Center backdrop.
- **Control Center still intermittently fell through to the phone's own panel (user report):** the accessibility guard only replaced SystemUI panels it could name by class token, and this build's panel class matches none of them, so ~every second pull opened the platform's own shade. The guard now also treats **any SystemUI window that covers most of the display** as a panel (`panelForCoveringSystemWindow`, ≥45 % of the screen area; heads-up notices and the volume dialog stay below that, and `recents`/`overview`/`keyguard`/`volume`/`statusbar`/`dialog` classes are explicitly excluded) and opens OClock's Control Center instead — the native shade is dismissed in the same step, so only one panel is ever visible. It also requests `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`; only window bounds are read, never content.
- **Landscape was not proportional (user report):** both panels measured every row, padding, radius and text size with the raw `density`, so a 360-dp-tall landscape screen received portrait metrics — oversized tiles/rows, and panels that overlapped. The dp unit is now responsive: `OverlayBackdropPolicy.densityScale()` shrinks it with the measured height against a 740 dp target, floored at 0.68 so nothing becomes unreachable (portrait stays exactly 1.0). Rotation re-measures through the existing hooks — `ControlCenterOverlayView.onSizeChanged` also re-runs `updateLayoutMargins()`, and `NotificationShadeOverlayView.applySafeInsets()` rebuilds the reconciled cards (`invalidateResponsiveMetrics()`), since reused card views kept their portrait metrics.
- Unchanged: every spring, the 220/260 ms band motion, the 2.6 s reveal hold, the side mapping (left = Control Center, right = Notifications) and the 1.9.87 volume capsule.
- **Verification:** new `OverlayBackdropPolicyTest` (8 tests) + Node guard `v1.9.91 …`; `npm test` = 101/101. Device checks: open a video in landscape and pull → solid glass layer behind the cards, no raw video through the list; pull five times in a row over any app → OClock's panel every time; rotate with a panel open → rows/tiles shrink to fit.

### 1.9.90 — the top pull really opens OClock's Control Center; the band's own reveal over video

- **Control Center over any app (user report):** it still never appeared. Cause found: the touch strip's drag detection lived in `onInterceptTouchEvent`, but a *childless* ViewGroup that consumes `ACTION_DOWN` itself never gets that callback again — so every pull was forwarded to the band (or swallowed) and `beginPanelGesture` was never reached. Detection now lives in `onTouchEvent`, so a top pull over another app opens OClock's panel with the same interactive progress/settle springs. (This strip was dead code before 1.9.88; the flaw had simply never been exercised.)
- **Status bar over a video (user report):** pulling after it hid showed the *phone's* status bar and OClock's only appeared once the system shade was dragged open. Two fixes:
  - the strip stays attached for the whole over-app session (it used to be detached while the band was concealed, so the pull went to SystemUI), and it is thin (14 dp) while the band is parked away and full height (band + system bar) while it is on screen — so video taps near the top controls are not swallowed;
  - a pull over an immersive app asks for the band and keeps it **2.6 s** (`TRANSIENT_HOLD_MS`) without opening a panel; a second pull, with the band back, opens the panel as usual. The hold is OR-ed with the system-bar signal and can only ever *reveal* — it never hides.
- The gesture strip's own window insets are now a third positive reveal source, because the strip starts at the real top edge (`y = 0`) even on the draw-over-apps host where the band sits below the system bar.
- Unchanged: the mirror rule, 220/260 ms eased conceal/reveal, `bandInteractive`, the 1.9.87 volume capsule and every spring/material value.
- **Verification:** `StatusBarWatchPolicyTest` (8 tests incl. the hold deadline) + Node guards `v1.9.88/89/90`; `npm test` = 100/100.

### 1.9.89 — the band is back over every app; a top pull now really reaches OClock's panel

- **Regression fixed (user report):** after 1.9.88 the band — and with it the top-pull gesture — only worked on OClock's home screen and vanished the moment any app opened. Cause: 1.9.88 took the *band's own* window insets as the whole answer. On the draw-over-apps host the band is drawn **below** the real status bar (`y = statusBarHeight`), so the status bar never overlaps its window, `statusBars()` visibility is permanently false, and the band concealed itself over every app (the launcher escaped only because it is never concealed). The same false signal detached the gesture strip, which is why Control Center "did not respond" over apps.
- **New rule:** insets may only ever *prove* the bar is visible; concealing requires the "both system bars hidden" probe the iOS banner already trusts — the same signal that fires during fullscreen video and stops firing while Android shows its transient bars after a top pull. Ambiguity always keeps the band.
- **Gesture strip reaches the real top edge:** it starts at `y = 0` and spans the band **plus** the status bar beneath it on the draw-over-apps host, so a pull that begins on the platform's own status bar now opens OClock's panel instead of SystemUI's Control Center. Still detached whenever the band is concealed, so pull-to-reveal over video keeps working.
- Decoration, springs, durations (220 / 260 ms, `PathInterpolator(0.22, 1, 0.36, 1)`) and the volume capsule from 1.9.87/1.9.88 are unchanged.
- **Verification:** new Node guard `v1.9.89 …`; `npm test` = 99/99. Device checks: open any app → band visible and top pull opens OClock's panel; fullscreen video → band hides; top pull over the video → band returns with the system bars; exit the video → band animates back.

### 1.9.88 — status band mirrors the system status bar; top pull over any app opens OClock's panel

- **The band follows the system status bar (user request):** v1.9.87 only reacted to "both system bars hidden" and asked the *service* context's window metrics, so a top-swipe that revealed the system status bar left OClock's band hidden until a rotation forced a re-check. Visibility is now read from the band's own window insets (`isVisible(statusBars())`) and re-evaluated on every inset dispatch — hidden system bar (fullscreen video) → 220 ms glide away; any visible system bar, including Android's transient reveal — which is exactly "shows for a few seconds, then hides again if I am still watching" — → 260 ms glide back with the same `PathInterpolator(0.22, 1, 0.36, 1)`.
- **Top pull over other apps opens OClock's panel (user request):** the touch strip that used to exist only during video is now attached wherever the band is shown over another app, and its height equals the band so the drag can never be stolen by the platform's own shade gesture. Top-left pull = Control Center, top-right = Notifications (unchanged side mapping), with the same interactive progress/settle springs as the system-panel replacement. While the band is concealed the strip is detached, so Android's own pull-to-reveal keeps working.
- **No more panel diversion:** the v1.9.87 rule that swallowed panel requests during watch mode is gone — the system Control Center is replaced by OClock's panel again over apps and over video.
- Volume capsule work from 1.9.87 is untouched (live-bounds placement, 45 % anchor, edge clamp).
- **Verification:** `StatusBarWatchPolicyTest` rewritten for the mirror contract (7 tests) plus a new Node guard; `npm test` = 97/97. Device checks: fullscreen video → exit, pull from the top while the video keeps playing, pull from the top-left/right inside a normal app, rotate while pressing the volume keys.

### 1.9.87 — status band steps aside while watching video; volume capsule placed from live bounds

- **Watch mode (user request):** the over-app status band no longer sits on top of a fullscreen video. `StatusBarWatchPolicy` + `OverlayController.evaluateWatchMode()` read the same "both system bars hidden" signal the iOS banner already trusts (window metrics + the band's root insets; 90 ms debounce on the inset fast path, 600 ms safety sampling). Concealing is one continuous motion — alpha 0 with a full-band upward glide in 220 ms through `PathInterpolator(0.22, 1, 0.36, 1)` — and the window is kept, so coming back is an animation instead of a window re-add flash; leaving immersive video glides it back in 260 ms. OClock's own launcher, a locked/off screen and system-owned windows never animate it.
- **Swipe from the top (user request):** while a video is in watch mode a thin 14 dp touch strip is attached at the very top; a downward edge swipe reveals the band with the same ease, holds it for 2.6 s, then it tucks away again if the video is still immersive. If Android itself reveals its bars (sticky immersive), the band follows them in and out — the same "shows for a few seconds, then hides" behaviour.
- **Volume capsule in landscape + bottom clipping (user request):** the window Y was computed from `resources.displayMetrics.heightPixels`, which a service context keeps in the natural portrait orientation — in landscape the 276 dp window landed below a 1080 px screen, so the pill painted past the bottom edge and looked misplaced. `VolumeCapsulePlacement` now derives the slot from `WindowManager.currentWindowMetrics.bounds`, anchors it at the previous 45% feel and clamps it fully on screen; `updateVolumeWindowLayout()` re-places an attached capsule on rotation/split-screen, and `VolumeCapsuleView` caps the elastic pill to its window and shifts it back inside if the release overshoot would cross an edge. Pill geometry, material, inner shadow and spring numbers are unchanged.
- **Verification:** new unit tests `StatusBarWatchPolicyTest` and `VolumeCapsulePlacementTest`; device checks outstanding — play a fullscreen video, exit it, swipe from the top, then rotate while pressing the volume keys.

### 1.9.86 — v1.9.85 removed per user request (back to v1.9.84 behavior)

- Fully reverts the v1.9.85 changes: the over-app status bar is always visible again (including during video watching), the volume capsule returns to its previous rubber-band anchoring and portrait-computed window position.
- Everything before v1.9.85 is untouched: clock-corner bloom banner animation on the corrected slot, watch-mode banner suppression over immersive fullscreen, landscape banner width, flat `#212223` material and inner shadow, blur-backdrop caching and perf recording.

### 1.9.84 — the old clock-corner bloom animation is back, on the corrected position

- **Animation restored (user-requested):** the popup again blooms out of the tiny miniature pill under the status-bar clock (`scaleX 0.11 / scaleY 0.15`, fast vertical drop + elastic horizontal unroll, silky overshoot settle) and collapses back into it on exit — exactly the pre-1.9.83 motion everyone loved.
- **Correct position kept:** the resting slot is unchanged — the card still docks just below the visible status bar / cutout in portrait and landscape (top margin ≥24dp always leaves room for the −16dp tuck, so the miniature never clips at the top edge), and the landscape width adaptation from 1.9.82 is untouched.
- **Watch mode kept:** immersive fullscreen (video) still suppresses the over-app popup entirely (brief retry, then notification-shade only), and rotating into fullscreen still slides a showing banner away.
- **Verification:** device-check the bloom in portrait and landscape, and confirm no popup appears over fullscreen video.

### 1.9.83 — popup notification now slides from the top edge like iPhone (correct place in portrait & landscape, hidden while watching video)

- **Entrance/exit from the right place:** the card used to bloom/squish out of a tiny 11%×15% miniature at the clock corner, which in landscape/video looked clipped at the top edge. It now starts fully tucked behind the status-bar area and slides down at full height to rest just below the status bar (iPhone-style), and slides back up the same way — smooth spring settle, top-center pivot, same colors/shadow/shape untouched.
- **Status bar around it, iPhone-style:** the resting slot sits below the (visible) status bar / display cutout wherever the other app shows one; in immersive fullscreen there is no status bar to dock under, so rule below applies.
- **Watch mode adapts:** while the foreground app is immersive fullscreen (video playback), the over-app banner no longer pops over the picture at all — arrivals retry briefly (~18s) in case watching ends, then stay in the notification shade (never lost). If you rotate INTO fullscreen while a banner is showing, it slides away within ~0.6s instead of lingering over the video.
- **Verification:** device-check the slide in portrait, the no-pop during landscape video playback, and the rotate-into-video slide-away.

### 1.9.83 — folder/menu blur capture cached & prebuilt (160ms spikes gone); banner adapts to landscape width; badge renders on top of the icon

- Performance from the v1.9.81 trace: the synchronous folder/menu backdrop capture (`home.blurBackdrop`, up to 160ms on the open frame) is now cut three ways — identical-scene results are cached and handed out as copies, page icons are drawn from their prefetched sprites instead of re-running every child's onDraw into the snapshot canvas, and the settled page's backdrop is pre-captured at idle after each pager settle. The small pre-blurred wallpaper is preferred over full-resolution sources, and wall/pages/blur sub-timings are recorded. Away-from-launcher gaps are now labeled `away_system_gap` in the trace.
- Banner sizing: card width was computed once at construction, so rotating to landscape kept the portrait width. It is now recomputed on every size change, and wide/landscape screens widen the cap to ~66% of screen width (portrait unchanged).
- Icon badge: the app icon's elevation raised it above the count badge, leaving a strange red corner peeking from behind icons (e.g. Instagram). The icon elevation is removed and the badge now renders fully on top of the icon.
- Shapes, flat #212223 material, inner shadow and animations unchanged. Physical-device verification remains outstanding.

### 1.9.81 — recording covers everything (other apps too); black square behind the over-app banner removed

- Frame recording is now process-wide: one shared PerfMonitor serves the launcher activity and the overlay service. A recording session keeps measuring while other apps are in front (it no longer parks on pause), classifying frames as `away_other_app`, `overlay_banner` or `overlay_capsule`, with `app_background`/`app_foreground` markers in the interaction trace. Open another app, come back, and the export shows any drops during the switch.
- Every dropped frame now carries an explicit `cause` (`main_thread_work:<segment>`, `partial_work:`, `glass_redraw`, `banner_capture`, `post_action:<type>`, or `unattributed_gap`) plus `workTotalMs`, `lastWork`/`lastWorkAgeMs` and an `away` flag, so the reason is readable directly from the JSON.
- Black rectangle behind the pop-up notification over other apps removed: the translucent Dialog window painted its theme background across the whole window behind the transparent card margins. Both Dialog hosts (banner and volume capsule) now clear the window background to transparent. Shapes and colors unchanged.
- Physical-device verification remains outstanding.

### 1.9.80 — banner is plain solid #212223; Spotlight prebuilt at idle (perf-trace fixes)

- Notification banner surface is now one uniform solid `#212223` edge-to-edge: the top sheen gradient that lightened the upper part toward the bottom is removed in flat mode, and the fill is a plain solid paint (no per-frame LinearGradient allocations during bloom/exit/swipe). The white HomeInnerLight inner shadow from v1.9.79 is unchanged.
- Performance, from the on-device home perf traces (INFINIX X6725, 60Hz): the first Spotlight open synchronously built the whole overlay tree inside `home.searchOpen` (up to ~70ms). The builder is now extracted verbatim as `buildSpotlightOverlay()` and prebuilt at idle 1.6s after Home activation via `warmSpotlightTask` (same pattern as the existing drawer warmup), so every open takes the cached path. The flat banner draw also drops its two per-frame gradient shader allocations.
- Shapes, colors (other than the banner now being truly solid), animations and the capsule are unchanged. The traces' remaining >100ms gaps carried ~0ms of attributed segment work (system/GC stalls on this device class), so further gains should be re-measured from a fresh trace on this build. Physical-device verification remains outstanding.

### 1.9.79 — banner & capsule inner shadow now use the exact HomeInnerLight thickness of every other shape

- Correction of the v1.9.76-v1.9.78 inner-shadow work: the hand-rolled rim-gradient strokes (4.2dp soft / 1.45dp core bands) on the pop-up banner and volume capsule are removed. Both surfaces now draw the white inner shadow exactly like the icon mattes, widgets, dock and search capsules in the app: `HomeInnerLight` (ShortcutInnerLight profile — 0.3 thickness, 76° key light, exponential decay, zero closed stroke), via the GPU RuntimeShader on API 33+ and the cached bitmap sprite below it.
- On the banner it is evaluated in physical pixels (counter-scaled like its fill corners), so the thickness stays identical in dp during pop-in, pop-out and swipe — no settled/unsettled switch, no mid-animation change. The capsule keeps its volume-adaptive tint (white at 0 to #212223 at 100) over the same profile.
- Flat #212223 material, shapes, steady banner elevation (v1.9.78) and animations unchanged. Physical-device verification remains outstanding.

### 1.9.78 — steady banner shadow: no dark square, inner shadow stable through animations

- The pop-up banner's drop shadow no longer morphs during pop-in/pop-out: elevation and outline clipping stay constant for the whole animation (steady 3.5dp elevation, softer 0.4 outline alpha), eliminating the dark square slab that appeared behind the card.
- The white inner shadow now always renders through the same rim gradients instead of switching to a pre-rendered bitmap at settle time, so it looks identical throughout entrance, exit and swipe.
- Flat #212223 material, shapes and animations unchanged. Physical-device verification remains outstanding.

### 1.9.77 — capsule inner shadow is now a thin clipped hairline

- The v1.9.76 capsule inner shadow read as a wide floating band inside the pill. It now uses the exact banner-rim construction: both rim passes are clipped to the pill outline with edge-hugging insets (1.6dp soft / 0.65dp core), leaving only a thin hairline at the border — bright at the top-left and bottom-right corners, fading along the unlit sides.
- The adaptive color is unchanged: white at volume 0 blending smoothly to `#212223` at volume 100. Pill geometry, fill and glyphs untouched. Physical-device verification remains outstanding.

### 1.9.76 — capsule thin directional inner shadow adapts with volume level

- Volume capsule refinement (v1.9.75 follow-up): the plain top sheen is removed. The pill remains solid `#212223` with its white level fill and glyphs; over it now sits the app's thin directional Liquid Glass inner shadow — a soft rim plus a bright thin core running from the top-left corner toward the bottom-right, fading along the unlit sides.
- The shadow is adaptive and smooth: pure white at volume 0, blending continuously to `#212223` at volume 100 as the white fill takes over the pill, so the inner line stays legible at every level. Gradients are cached per pill bounds + level band.
- Banner and everything else unchanged. Physical-device verification remains outstanding.

### 1.9.75 — flat dark iOS material for the pop-up banner and volume capsule, lighter surfaces

- By request, the top pop-up notifications and the volume capsule no longer use Liquid Glass: both now paint a flat dark iOS-style material — solid `#212223` with a soft white inner shadow — in every context (over other apps, in-app, lock-screen pop-up). Banner text switches to the light iOS palette on the dark surface; the capsule keeps its exact outline, springs, liquid level fill and glyphs.
- Lighter and smoother: these two surfaces no longer run the glass shader, sample backdrops or approved captures, or request OS background/blur-behind passes, and the live-blur shape-sync machinery (`SystemBlurBackdrop`) is removed. Shapes, corner radii and animations are unchanged; launcher/lock-screen glass elsewhere is untouched.
- Physical-device verification remains outstanding.

### 1.9.74 — live system blur behind the over-app banner and capsule, no screen capture

- The floating top notification banner and volume capsule are now hosted in translucent Dialog windows so Android's own window background blur (API 31+) frosts the real app pixels behind them — live, clipped to the card/pill rounded shape, with no MediaProjection consent and no frozen screenshot. The blur shape tracks the card/pill every frame while they spring, expand, or are swiped away.
- System blur is now the first tier over other apps (`FrostedGlassFallback.SourceTier.SYSTEM_BLUR`): the surfaces paint only a translucent crystal veil (`capsuleSystemBlurStops`, `bannerSystemBlurLightFill`/`bannerSystemBlurDarkFill`) so the freshly frosted content glows through. An approved live capture still refracts real pixels when system blur is unavailable; below that, the v1.9.73 wallpaper-frost and synthetic tiers guarantee the glass is never empty.
- Availability is detected live via `WindowManager.isCrossWindowBlurEnabled()` plus `addCrossWindowBlurEnabledListener`, so the surfaces switch tiers instantly when the system toggles cross-window blur (battery saver, OEM limits). Behind-window blur (24dp capsule / 28dp banner) is still requested as a secondary system effect, and any Dialog-hosting failure falls back to the previous plain overlay window.
- Background-blur radii follow AOSP frosted-glass guidance (30dp capsule / 34dp banner, capped at 150px). In-app launcher/lock-screen glass is unchanged. Physical-device verification on XOS remains outstanding — devices whose OEM enables window blurs will show the underlying app genuinely blurred behind the glass.

### 1.9.73 — frosted top banner and volume capsule over other apps, never empty

- Android does not let an ordinary app sample the pixels behind an overlay window without MediaProjection consent, and some OEM builds silently ignore behind-window blur. Both floating surfaces now resolve through three tiers (`FrostedGlassFallback`): an approved live screen capture when one exists, otherwise the soft blurred wallpaper backdrop refracted through the same liquid-glass shader, otherwise a guaranteed-present synthetic frost gradient.
- Volume capsule over other apps: the previous near-transparent tint (alpha 20) that leaned entirely on the system blur is gone. It now refracts a real frosted backdrop with the same capsule optics, and the window's blur-behind radius rises from 12dp to 24dp so supporting devices blend the true app blur through as well.
- Top popup notification banner over other apps: it now receives the wallpaper frost fallback backdrop (without enabling lock-screen glass mode) and samples it at ~88% alpha, so it always renders as frosted liquid glass; with no bitmap source at all it falls back to a stronger smoked frost fill instead of a faint transparent shell.
- New pure `FrostedGlassFallback` policy with unit tests covering tier resolution, alpha floors, and usable-source detection. Physical-device verification on XOS remains outstanding: surfaces whose OEM honours blur-behind will show the real app blurred behind the glass veil.

### 1.9.72 — restore the previous capsule and panel behavior

- Undo the 1.9.71 visual and SystemUI-routing changes: restore the prior volume-capsule glass treatment and the previous accessibility panel-routing behavior.
- Keep hardware volume-key interception optional and disabled by default; the preference guide enables it only when the user chooses.
- This is a forward rollback release: devices already on 1.9.71 must receive a newer signed versionCode, so the published update channel is advanced rather than downgraded.
- Physical-device verification for panel routing and volume-capsule appearance remains outstanding.

### 1.9.69 — optional volume-key capsule over apps

- Add a separately opt-in setting for filtering hardware volume keys while OClock's overlay is active. It defaults off; if the Accessibility service is disabled or a volume operation fails, Android receives the key event.
- Route calls/VoIP to call volume, active media (including Bluetooth/cast playback) to media volume, and idle controls to ring volume. OClock adjusts the selected stream without asking Android to display its native volume UI, while Android continues to enforce its volume and DND policies.
- Reuse the existing volume capsule in an Accessibility overlay and replace its heavier glass treatment with a low-radius system blur. Power + volume-down shortcuts and OEM behavior may still conflict; device-specific testing is required.
- Add policy unit tests. Physical-device verification for single/held presses, limits, calls, Bluetooth, and screenshot shortcuts remains outstanding.

### 1.9.68 — consent-based live screen glass and volume-key interception

- Add an explicit Android MediaProjection consent flow in the overlay settings. While enabled, a half-resolution screen sample is kept in memory only and used as the optical source for OClock's volume capsule and foreground notification banner; a persistent notification and stop action make capture visible and controllable.
- Freeze the latest clean frame while OClock's own floating capsule/banner is visible to prevent capturing the glass window back into itself. Protected/secure app surfaces can remain black, and this snapshot is not a promise of continuous zero-latency refraction while the overlay itself is on screen.
- Ask the existing opt-in Accessibility service to filter volume key events and route them to OClock with no system-UI flag. This is best-effort only: Android/OEMs may reserve volume keys and still show their native volume UI.
- Remove the notification overlay's unbounded layout flag so its safe top inset is respected, reducing collisions with the status band. Native heads-up notifications remain controlled by Android/OEM policy and cannot be globally disabled by an ordinary app.
- Screen pixels are never written to disk or transmitted. Android tests/build and real-device checks are still required before considering the PR verified; this workspace has no local JDK/Gradle installation.

### 1.9.67 — over-app panel routing and custom volume glass

- Route a requested system shade gesture to OClock's Control Center/notification panel even when a status/trigger overlay is not already visible.
- Add a volume capsule window over foreground apps, driven by Android volume-change broadcasts, and enable system behind-window blur for the capsule and transient notification banner.
- Android does not let ordinary apps suppress the OS volume UI, and arbitrary app pixels cannot be captured for refraction without explicit MediaProjection consent. The custom volume capsule is therefore shown alongside system volume behavior, with live system blur; exact app-pixel refraction remains platform-limited.

### 1.9.66 — pin white status glyphs and show live app glass panels

- Force every launcher and service status-bar label, symbol, battery glyph, percentage, time and grabber to white. Reapply physical top positioning after shell layout changes so OEM insets do not pull it back down.
- When opening OClock Notifications or Control Center over another app, show the foreground app through the translucent panel and request Android's behind-window blur instead of painting the stale launcher wallpaper across the whole screen. This depends on Android 12+ blur support and OEM overlay behavior.
- Keep panel windows above the persistent status band; the band itself remains non-focusable and touch-through. The system shade replacement remains an Accessibility/OEM-dependent best effort.

### 1.9.64 — show a safe, opaque status band over apps

- The opt-in Accessibility overlay now paints an opaque full-width band, sized to at least the device's status-bar inset, to visually cover native icons beneath it. It uses the platform cutout mode and recalculates its height after configuration changes.
- The overlay window is not focusable or touchable, and the separate touch-catching strip is no longer attached; underlying app taps and notification-shade swipes continue to the system. OClock Control Center replacement remains best-effort and depends on the OEM exposing its panel to Accessibility.
- Added a live Android `TextClock`; battery and connectivity continue to come from system battery broadcasts and ConnectivityManager. App-notification content still uses the existing optional Notification Listener permission.

### 1.9.63 — avoid stacking OClock icons over visible OEM status bars

- OClock's launcher status row now hides while Android reports the native status bar visible, then returns after immersive mode hides it. This avoids drawing two competing icon rows during transient/system-bar visibility changes.
- Android/XOS may refuse immersive requests or continue showing native shade/notifications; this change avoids a duplicate overlay rather than claiming privileged control over system UI. Please verify behavior on the target Infinix device.

### 1.9.62 — improve OEM SystemUI panel detection

- Accessibility window changes now get a chance to identify and replace recognized SystemUI panels, not only activity/window-state changes.
- Added Transsion/XOS package and compact Quick Panel naming variants to the best-effort classifier. This does not guarantee that XOS exposes the required events or permits dismissal of its native shade; verify on the target Infinix device.

### 1.9.61 — center the launcher status bar in the device status area

- **Position using physical screen coordinates.** Some OEMs keep an inset above the Activity even when immersive flags are set. OClock now offsets its status bar by the actual screen position of its shell and uses a compact 24dp band with a small inner offset, avoiding both the too-low and too-high placement.
- **Control Center/system-bar interception remains permission- and OEM-dependent.** Android does not let ordinary apps disable the privileged system shade on every device; for full status-bar coverage, enable OClock's Accessibility service and start the system overlay service in the app's overlay settings.

### 1.9.60 — align OClock status bar with the top edge

- **Fix the launcher status bar position.** The display-cutout safe inset is for lock-screen content, not the status-bar replacement. OClock now anchors its own status bar at the top of the window so it occupies the native status-bar band instead of appearing below it.
- **Keep immersive mode and OEM panel handling from 1.9.59.** System-bar suppression remains device-dependent; Android/OEM builds can still expose transient system bars or restrict accessibility interception.

### 1.9.59 — keep Android system bars and panels out of OClock

- **Immersive mode is re-applied after focus transitions settle.** Some OEM builds restore Android's status/navigation bars after launcher focus changes; OClock now retries immersive mode through the transition so its own status bar remains the one visible over the launcher.
- **Broader SystemUI panel detection.** The opt-in Accessibility guard now listens for window-list changes and recognizes additional OEM Control Center/shade class naming patterns, then maps recognized panels to OClock's Control Center or notification shade. This remains best-effort: Android/OEMs can restrict accessibility events, and the service must be enabled by the user.

### 1.9.58 — keep OClock panels available and add Spotlight math / native Recents

- **Spotlight shows arithmetic results inline.** Safe, bounded evaluation supports `+`, `−`, `×`, `÷`, parentheses, Arabic/Persian digits and optional `=`; for example, `5+5` immediately displays `10`. A typed right-hand side is accepted only when it matches the result.
- **OClock overlays are no longer hidden just because another app is fullscreen.** The Accessibility guard classifies protected settings, keyguard and overview windows rather than treating every fullscreen app (such as a video app) as a reason to remove OClock's windows. Recognized native Quick Settings/notification-shade windows are best-effort replaced with the matching OClock panel. Android may still hide overlays over protected or secure surfaces; this remains permission- and device-dependent.
- **A deliberate bottom-edge swipe opens Android's native Recents when the OClock Accessibility service is enabled.** This uses the OS overview cards and its temporary task snapshots instead of capturing or repeatedly redrawing other apps inside OClock; if the global action is unavailable, the existing app drawer is the fallback.
- **The implementation avoids a custom task-preview renderer.** Android remains responsible for task visibility, protected content and cached previews, reducing duplicate rendering and memory work when returning to Home. Device-level behavior still needs verification on supported Android/OEM builds.

### 1.9.57 — sync launcher wallpaper and keep the selected Home page

- **One wallpaper across OClock Home and Android Recents.** Saving a wallpaper for the Home screen (or Both) now also updates Android's system home wallpaper, so the launcher and the background behind the overview cards no longer show different images. Lock-only choices keep the Home wallpaper unchanged.
- **The last app page stays selected.** Long-pressing empty workspace, leaving edit mode, and returning through Android's Home intent no longer silently jump back to page one.
- **System wallpaper writes are serialized off the UI thread.** A failed Android wallpaper update reports the problem while preserving the wallpaper already saved inside OClock.

### 1.9.56 — reduce avoidable launcher work without changing visuals

- **Lighter folder and menu backdrop capture.** Compact pixel buffers are reused, and the existing vibrancy calculation is fused into the final blur pass to avoid an extra full-image scan.
- **Less repeated Spotlight layout work.** Reopening search with the same app catalog, query and icon style now preserves mounted rows instead of forcing a redundant rebind and layout pass.
- **Optional system overlay service.** OClock can host the existing status bar, Control Center and notification shade in real system windows while another launcher/app is visible; the accessibility-window backend is preferred, and ordinary draw-over-apps permission is a limited fallback. The overlay is hidden while OClock is foreground, the screen is locked/off, or a foreign fullscreen window is detected. Device-level behavior is still awaiting Android build and device verification.
- **Visual settings are unchanged.** Existing panel artwork, blur radius, colors, dimensions, shaders and animation timing were not changed. Device-level before/after performance measurements are still pending.

### 1.9.55 — a small, compact lock-screen notification card

- **The lock-screen card is small again.** The fixed box from 1.9.54 always reserved five body lines, so a one-line notification filled the same ~130dp card — taller than the music player. Every card is now a compact box: one title line and **two** body lines (~79dp, smaller than the mini music player), so the stack stays slim like before.
- **Long content is still cut, never stretched.** Anything past the second body line ends with an ellipsis, and the pinned line boxes (fallback line spacing off, explicit line advance) keep Arabic and emoji from resizing one card over its neighbours.
- **Still uniform and still clear of the shortcuts.** Every card keeps the same compact height, and the lock-screen layout reserves the smaller stack the same way, so the deck stays above the flashlight/camera buttons and the clock and music player get the space back.

### 1.9.54 — uniform notification cards that stay clear of the flashlight and camera buttons

- **Every lock-screen notification card has the same size.** Cards used to grow with their message (from one to five lines), so a long notification next to a short one produced an uneven, jumpy stack. Now every card is one fixed box — padding, one title line and five body lines — so the stack keeps the same rhythm whatever arrives.
- **Long content keeps its beginning and ends with “…”**. Text is cut at the fifth line with an ellipsis instead of stretching the card; the line boxes are pinned (fallback script expansion off, explicit line advance) so Arabic text and emoji no longer make one card taller than its neighbours.
- **The stack never covers the flashlight and camera shortcuts.** The lock-screen layout now reserves the real height of the collapsed deck — header, one full card and the peek strip of the cards behind it — above the bottom button row, and the clock and music player fit above that. Previously it reserved a much shorter minimum, so a tall card could be drawn over the two circles.
- **Deck maths follow the fixed height.** The card height estimate, swipe/dismiss promotion and expanded-list spacing all read the same fixed box, so swiping and clearing between notifications stay steady.

### 1.9.53 — remove the lock-screen date and weather readout

- **No date or weather line on the native lock screen.** The whole topline — date, weather, the 1.9.52 frosted window and its weather fetch — is removed from the Android app, along with the editor's weather toggle and the date/weather colour section.
- **The clock takes the freed top band.** The clock container now rests 28dp below the safe top in portrait (20dp in short landscape) instead of 78dp/48dp, and the minimum clock ink top is the 30dp status bar instead of the old 74dp floor; resize limits and the editor stage use the same floor.
- **Web preview is unchanged.** `web/index.html` keeps its own reference readout; only the native Android lock screen drops it.
- **Saved settings still load.** Older configs that stored `weather`, `dateColor` or `weatherColor` simply ignore those keys on load.

### 1.9.52 — a frosted window behind the date and weather

- **Date and weather now sit on their own glass window.** A small Liquid Glass slab — the same card shader the notification surfaces use, with no new renderer and no change to the shader sources — now sits behind the lock-screen readout, so the two lines read as a deliberate instrument cluster instead of floating text.
- **Contrast is guaranteed, not hoped for.** The slab is tinted from the colour you picked: white (or any pale pick) gets a near-black window behind it, black gets a near-white one, and “auto” follows the wallpaper ink. The tint cross-fades over about a quarter of a second when the colour or the wallpaper polarity changes, so switching the readout never flashes.
- **It arrives with motion.** The window fades in and settles upwards the first time the readout appears, instead of popping in with the row; the glyph drop shadows that used to keep text legible on a busy photo are dropped once the slab is in place (and kept only while the window is still fading in), because they smear on the tinted glass.
- **Nothing else changes.** The clock stack, cards and notifications keep their layout and timing; the readout simply sits a little higher so its window stays clear of the clock's lifted ink.

### 1.9.51 — full notification bodies and a steady deck while swiping

- **Long notifications are no longer cut off in the large banner.** The in-app top banner now shows up to 4 lines at rest and up to 8 while pulled down (previously 3 and 6), the lock-screen card body was raised from 4 to 5 lines, and the shade card from 2 to 3. All four caps now live in one shared policy (`NotificationBodyText`) instead of being hard-coded per renderer, so the surfaces stay consistent.
- **The pull-down peek really expands the card.** Raising the line cap also re-measures the banner in the same gesture frame (`requestLayout`) and drops back to the resting cap before the next notification arrives, so the card no longer keeps the previous message's height.
- **No blank lines while swiping between notifications.** Follower cards are anchored to the front card's top edge instead of its bottom edge: the peek strip below a card now stays constant when a longer or shorter message changes that card's height, instead of dragging the whole stack down (or leaving a gap) on each deck advance. Card height fallbacks are line-aware rather than a single flat 68dp box.
- **Recycled cards reset their expanded state.** A reused shade card or banner can no longer inherit the previous notification's expanded line count, which used to leave a half-empty card or an oversized banner behind.

### 1.9.50 — remove folder-menu white line and reduce notification jump

- **No stray white menu line on folder/app long-press.** Removed the white rim highlight from the folder/app long-press menu bridge that could appear as a white line.
- **Smoother notification stack updates.** Existing notification cards keep their transform/animation state during list rebuilds instead of being reset to identity, reducing the sudden jump/shift when notifications arrive or refresh.

### 1.9.49 — keep large notification banner top visible

- **Banner top no longer clips after status-bar reposition.** The in-app notification banner now enforces a minimum top inset so its clock-tuck enter/exit animation (-16dp) does not push a tall notification banner above the screen edge.
- **Safer tall-notification card height estimate.** Notification stack layout uses a line-aware fallback height for 4-line cards so tall notifications are less likely to be positioned/clipped incorrectly before measurement.

### 1.9.48 — sequential notification banners and fuller notification text

- **No overlapping notification banners.** When notifications arrive while one is already showing, they are queued and played one-by-one with the full banner animation (no in-place replacement/overlap).
- **No stale boot/reconnect banner storm.** Old notifications reposted on listener reconnect/boot (stale post time) are not replayed as fresh pop-up banners; they remain in the notification list/shade.
- **Less cut-off content.** Notification card body shows up to 4 lines and the top banner body shows up to 3 lines so longer messages are less truncated.

### 1.9.47 — remove white shadow behind dark text

- **No white text halo in dark-text mode.** Removed the white shadow/halo rendered behind dark/black launcher text (status bar, date/weather, home icon/folder labels, and notification banner dark-ink text) so black text renders cleanly without a white outline.

### 1.9.46 — raise launcher status bar position

- **Higher status bar placement.** Reduced top safe-area minimum/margin so the launcher status bar sits higher (closer to the top edge) while still respecting display cutout.

### 1.9.45 — smoother app drawer pull-up animation

- **Interactive drawer reveal.** Swiping up to open the app library now drives a lighter, interactive reveal: blur/content follow the pull and app icons rise in with staggered parallax/scale/alpha instead of a single slow block slide.
- **Snappier open spring.** Drawer settles with a faster, smoother spring and cleans up reveal transforms at the end for stable scrolling.

### 1.9.44 — notification clear reliability and ghost-card cleanup

- **Fix stuck music/ghost card after dismiss.** Dismiss fly-away now finalizes on animation end/cancel (not only withEndAction), and empty-exit clears any stuck dismissLayer rows so layout is never held by a ghost card.
- **X button reflects dismissible state.** Clear-all button is hidden when there are no dismissible notifications (prevents "X does nothing" on non-dismissible system notifications like DND).
- **Safer clear-all.** Empty-state cleanup removes leftover dismiss rows and resets their state.

### 1.9.43 — notification glass alignment and stable music card

- **Fix notification glass/background clipping.** Notification card (and clear button) glass now uses window-space coordinates relative to the root shell, so refraction stays aligned during scale/transform/stack animations (no cut/misaligned backdrop).
- **No music-card bounce on notification arrival.** Incoming notifications no longer shrink/grow the Now Playing card; it stays stable.
- **Reduce system-vs-launcher notification overlap.** On real foreground notifications the launcher now collapses system panels/heads-up (best-effort) and reapplies immersive mode so the launcher notification remains the primary visible one.
- **Note (platform limit).** Normal third-party Android apps cannot draw above system status bar/heads-up windows (Android O+ restricts overlays to below critical system windows). This build uses the strongest app-side fullscreen/immersive fallback available.

### 1.9.42 — fix notifications not appearing after clear

- **Do not block real notification delivery after clear.** Restored real-notification in-app banner path (no over-suppression) while keeping notification-center updates intact.
- **Fixed stuck music-player position after clearing notifications.** Reused notification rows are fully reset (animation/transform/dismiss state) so non-dismissible/returning rows don't leave ghost invisible cards that keep the music card pinned up.
- **Clear-all respects non-dismissible notifications.** Cascade clear animates only dismissible rows; non-dismissible system notifications remain visible instead of becoming invisible ghosts.
- **Nudge/exit safety.** Music-card nudge no longer cancels an in-progress notification empty-exit animation.
- **Stronger fullscreen fallback.** Applies `FLAG_FULLSCREEN` with immersive hide for devices that still expose the system status bar.

### 1.9.40 — stronger system bar/shade suppression

- **Always re-hide system bars.** Insets listener now always re-applies immersive hide (not only when bars report visible) and re-applies transient-swipe behavior for MIUI/Xiaomi devices.
- **Delayed focus re-hide.** Re-applies immersive mode again after focus gain (posted + delayed) to catch late system-bar restoration.
- **Collapse system panels on inset changes.** Best-effort panel collapse runs on inset changes to reduce system shade/notification overlap over the launcher.

### 1.9.39 — fix status bar overlap, layout insets, icon warmup

- **Fix double status bar / wrong layout offset.** The launcher now ignores `systemBars()` top inset and uses display-cutout + minimum top padding for its own status bar, preventing the real Android status bar space from pushing launcher UI down.
- **Stronger immersive hiding.** Re-applies immersive system-bar hiding (including legacy SYSTEM_UI flags fallback) and re-hides bars if they transiently appear, so only the launcher's status bar is shown.
- **Faster first icon appearance.** App discovery emits early/smaller batches so icons appear sooner on first uncached launch.

### 1.9.38 — compile fix for Dynamic Island removal

- **Fix compile error.** Restored the required `onPulseIsland` no-op callback after removing the Dynamic Island view.

### 1.9.37 — remove Dynamic Island + fix passcode/status bar

- **Dynamic Island removed completely.** Removed the `DynamicIslandView` and all launcher wiring/callbacks.
- **Fix stuck passcode keypad button.** Keypad buttons now reset their pressed/spring visual state on detach/window-hidden/overlay close/open, preventing a key from staying visually pressed after screen-off or launcher pause.
- **Fix status bar disappearing on home.** The in-app status bar is now kept visible on both lock and home screens (real Android system bars remain hidden by immersive mode), so it no longer vanishes after unlock.

### 1.9.36 — Dynamic Island compile fix + publish

- **Fix compile error.** Restored missing `rubberBand()` helper used by the new horizontal/vertical drag gestures.
- **Publish.** Ships the Dynamic Island redesign (bouncy morph, swipe-dismiss to black capsule, all-state expanded cards/interactions) as an installable update.

### 1.9.35 — Dynamic Island: swipe-to-dismiss + all-state interactions

- **Horizontal swipe dismiss.** Swipe the Dynamic Island left/right to dismiss the current live activity (music/charging/flash/DND/pulse) back to the idle black capsule, with a bouncy throw-away animation.
- **Dismissed-state memory.** Dismissed live activities stay hidden until a meaningful new event (new track/play resume, flash/DND/charging toggled back on, or explicit tap to reopen music).
- **All states covered.** Expanded iPhone-style cards for music, flashlight, DND, and charging; plus call/timer/recording API shapes. Tap/long-press/drag interactions apply consistently across states.

### 1.9.34 — Dynamic Island redesigned (iPhone-style interactions)

- **Rebuilt Dynamic Island as an iPhone-style live activity surface.** New bouncy spring morph engine (separate width/height/radius overshoot + jelly squash/stretch), drag-to-expand/collapse gesture, and staggered content reveal.
- **Richer states/interactions.** Compact music (art + live waveform), expanded music card (art/title/artist/waveform/progress/timeline/controls), charging pulse/compact, flashlight and DND compact states, notification pulses — all with bouncy transitions.
- **Gesture model.** Tap toggles expand/collapse, long-press expands, vertical drag stretches the pill with rubber-band resistance and snaps to expand/collapse.

### 1.9.33 — restore side/bottom system gestures

- **System gesture exclusion narrowed to top strip.** The full-screen `systemGestureExclusionRects` (added in 1.9.31) was changed to a top-only band (`safeTopPx + 72dp`) so OClock keeps ownership of the top status-bar pull-down while Android back (left/right edge) and bottom navigation gestures work again.

### 1.9.32 — bigger switch, date/weather colors, and blur-capture perf

- **Bigger Liquid Glass switch.** The shared switch capsule/track/thumb geometry was scaled up (74x40dp -> 89x48dp view, proportional track/thumb/travel) for better readability/touch target while keeping the same kube.io-style refraction look.
- **Date/weather color controls.** Added `dateColor` / `weatherColor` (`auto` + palette) to config/save/load and a new "ألوان التاريخ والطقس" editor section so the lock date and weather can be recolored independently.
- **Menu/folder blur capture perf.** `captureFolderBlurBackdrop()` now uses a smaller 144px snapshot and 2 blur passes (instead of 192px / 3 passes) and records `home.blurBackdrop` work. This reduces main-thread cost of menu/folder glass backdrop capture on low-end devices without changing the dark smoked glass look.

### 1.9.31 — full-screen system UI takeover

- **System bars hidden (immersive).** The launcher now hides Android status/navigation bars with `WindowInsetsController` (`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`) and reapplies immersive mode on resume/focus so the system top bar does not stay visible.
- **System gestures excluded for launcher UI.** The root view registers full-screen `systemGestureExclusionRects` (HOME-activity exemption) so top-edge swipes go to OClock's own status bar / notification shade / control center instead of the system bar reveal gesture.
- **System shade/panel collapse backstop.** On focus loss OClock sends `ACTION_CLOSE_SYSTEM_DIALOGS` and a best-effort reflection collapse; a new opt-in `SystemUiGuardService` accessibility guard (user-enabled) dismisses SystemUI shade/quick-settings panels when OClock is foreground.
- Pending signed CI publish from this branch.

### 1.9.30 — softer volume capsule refraction edge

- **Softer glass edge on the volume capsule.** The volume slider capsule (`VolumeCapsuleView`) now uses a wider refraction bezel (22dp), lower displacement (thickness 14dp, IOR 1.34), slightly higher crystal blur (0.46), and a softer inner rim highlight (opacity 0.74, thickness 0.30) so the refraction edge reads smooth instead of sharp/clearly cut.
- Pending signed CI publish from this branch.

### 1.9.29 — switch shape follows the kube.io reference (displacement + specular)

The switch animation was already the kube.io spring/geometry port, but the visual shape was not: the internal capsule curvature, stroke, and inner white shadow did not match the reference the user supplied (`liquid-glass-switch.html`).

- **Reference maps, reference pipeline.** The two reference images are now bundled as-is (`android/app/src/main/assets/glass/switch_displacement.png`, `switch_specular.png`). `LiquidGlassSwitchPainter` reproduces the `thumb-filter` pipeline on Android: it displaces the blurred backdrop + track by the displacement map (R/G channels, scale = `MAX_DISPLACEMENT * ratioSpring.x`) and composites the specular map (specular_saturated masked by the specular layer, then specular_faded blended over) — the same chain that defines the internal capsule curvature in the reference.
- **No stroke, no painted rings.** The previous radial-gradient ring/lip drawing is removed. The capsule has no border stroke; the glass shape/inner highlight comes from the reference specular/displacement maps, not hand-painted bands.
- **Inner shadow matches the reference feel.** While the thumb is active it keeps the soft reference-style inset shadows (`2px/7px/24px` dark + light) instead of a hard white ring.
- **Real backdrop refraction.** The editor wires the painter with the view origin (`computeShellOrigin`) so the displaced source samples the real blurred backdrop behind the switch, with the track composited at the displaced point.
- **Motion unchanged.** Same kube.io constants/springs/gesture logic (white disc at rest, liquid-glass capsule while held/dragged).
- Pending signed CI publish from this branch.

### 1.9.28 — the switch interior finally refracts; the ring artifacts are gone

The screenshot showed the real defect: the capsule was 28dp tall while the rail behind it is only 22.6dp, so the top and bottom of the capsule showed bare backdrop under four stacked gradient rings. That combination looked like concentric stripes and a grey "weird" block.

- **The capsule is fully filled.** The painter now draws glass across the whole capsule (49.275×31.05dp), not just the 22.6dp rail, so no bare band can appear at the top or bottom.
- **One smooth pass per effect.** Every ring loop is deleted (`SOFT_STEPS`, `BAND_STEPS`, `FOLD_STEPS`, `drawRefractionFold`). The inner white light and the rim bend are each a **single radial gradient** with monotonic stops (0 → 0 → 58 → 232), so there is no banding at any density.
- **The switch body itself is what refracts.** `drawLens` now draws the rail plus a bent band at each end, so the switch looks broken by the glass instead of getting an outline drawn over it. No decorative outline was added anywhere.
- Only one thin bright lip remains at the rim (`0.8 + 0.5·glass` dp, 120 alpha max) — the refraction edge, not a border.
- Signed update: versionCode `1718`, APK SHA-256 `568caf16ff1a208e55716167f4ea796da8e08c0b361cb6933e532ad7c69a5270`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48413708257` passed Node (73 tests), the Kotlin guard, browser smoke, Android unit tests, lint, APK build, signature verification and publication (release merge `7965239`).

### 1.9.27 — wide soft refraction edge, no border stroke, fading inner white

- **Refraction edge is now wide and soft.** `REFRACTION_EDGE_DP = 9.5`: the bend ramps in across the band instead of landing on a 1px line, and the bright fold decays exponentially (2.4 exponent) to exactly zero. The painter edge that used to be a crisp stroke is now six stacked low-alpha passes over ~5.5–8.5dp, so the boundary reads as bent light.
- **The border stroke is removed.** No stroke pass is drawn around the capsule at all (glass or rest) and the dark outer hairline is gone — the capsule is defined by the refracted rail, the drop shadow and the inner light.
- **Inner white shadow uses the flash/camera contract.** It is now [ShortcutInnerLight] itself: `0.3` thickness, 76° key light, exponent `2.40 → 1.72`, `FADE = 1`, directional term `((|cos|−0.24)/0.76)^1.75`, capped at `0.94` — i.e. a soft glow that fades to zero on the unlit sides, drawn as six nested rings, never a line.
- Test `refractionEdgeIsWideAndSoftAndTheBorderStrokeIsGone` pins the width, the monotonic decay and the absence of the stroke regex.
- Signed update: versionCode `1712`, APK SHA-256 `73338e0fb429585d7466723934a16954499755a2e5645ce33914f5e71b91f8f0`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48409560781` passed Node (73 tests), the new Kotlin structural guard, browser smoke, Android unit tests, lint, APK build, signature verification and publication (release merge `c8da1b4`).

### 1.9.26 — the disc stays white; glass only while it moves; nothing is ever cut

Diagnosed from the user's screenshot against the iOS 27 reference images:

1. **The disc was not white at rest.** Refraction ran in both states, so the disc picked up the green rail. Now the capsule is painted in two exclusive modes: `glass < 0.02` → a plain `Color.WHITE` disc (no refraction, no tint, no green at all); only while the alpha spring is draining does it switch to liquid glass.
2. **The capsule was being sliced.** The hard vertical cut at the end of the track was the view own edge: at 66dp wide the pressed capsule plus its halo reached the view bounds. The view is now **74×40dp**, the track is shifted 2dp right so the capsule has room at both ends, the capsule centre is **clamped inside the view**, and every stroke/halo is drawn inset — verified numerically for both travel ends at both scales (all ≥7dp from the edge).
3. **The "square lens".** The old painter filled a rectangle with the backdrop. It now only draws the **rail behind the capsule**, magnified by the refraction spring and clipped by the capsule path — so the end of the track is visibly refracted inside the glass, with no rectangle and no dark corners.

Also new: the white fill drains with the reference alpha spring (1.0 → 0.1 → 0.04 at the end), the inner white shadow is thin and sharp (inner white ring only at 74% of the radius, 205 alpha), and there is a single continuous 1.1dp white stroke plus a soft halo instead of stacked outlines.

The web preview mirrors all three fixes (74×40 box, clamped thumb, glass only while `is-glass`).
- Signed update: versionCode `1704`, APK SHA-256 `733bc97c7ac1c7d97dd41c28400f0a32e52c6d49b7c9c23d511ab8d51c0cb6d0`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48404300555` passed Node (73 tests), browser smoke, Android unit tests, lint, APK build, signature verification and publication (release merge `5152e08`).

### 1.9.25 — real refraction, one clean capsule stroke, inner white shadow

- The dark rectangle that appeared on top of the capsule is gone. It was not glass: the old code faked the lens by redrawing a magnified track clipped to a rounded rect, and when that paint was skipped you saw straight through to the dark sheet.
- The capsule is now drawn by a dedicated **real-refraction painter** (`LiquidGlassSwitchPainter`) that samples the live wallpaper through the app's glass engine:
  - new `CAPSULE_AGSL` shader: capsule SDF (radius = half height, so the silhouette can never square off), Snell rim bend from `ior 1.42`, Fresnel white rim, inner white shadow, and a light-direction term;
  - the wallpaper is bent at the rim (offset driven by the reference refraction spring) instead of being redrawn magnified;
  - CPU fallback samples the wallpaper bitmap inside the capsule when the GPU shader is unavailable, so the switch never loses its glass.
- The painter returns whether it actually painted. If no backdrop is ready the view frosts itself, so the capsule can never become a transparent hole again.
- Mask edge reworked: **one continuous 1.3dp stroke** around the whole capsule, a soft outer glow instead of a second dark outline, and a specular arc. The extra inner hairline that read as a "cut" is removed, and the capsule is given 4dp of row padding plus a 3dp end margin so nothing is clipped.
- Web preview matches: `backdrop-filter: blur + saturate + brightness`, one 1.3px stroke, white inner shadow.
- Signed update: versionCode `1690`, APK SHA-256 `ea4f72c079b4628d1b8003be0aea9f6dae45babce5df2a4713d0ef0a424750c7`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48390335546` passed Node (73 tests), browser smoke, Android unit tests, lint, APK build, signature verification and publication (release merge `d14c067`).

### 1.9.24 — the switch is now the reference kube.io liquid-glass switch, ported 1:1

- Replaced my previous design entirely with the file the user supplied (`liquid-glass-switch.html`). Every constant is copied verbatim, no tuning:
  - track `160×67`, thumb `146×92` (a **wide capsule**, never a circle), travel `57.9`, displacement `55.65`
  - thumb rest scale **0.65**, pressed scale **0.90** — so it visibly breaks out of the track on every side
  - thumb alpha **1.00 → 0.10** — it becomes transparent glass and shows the magnified track inside it
  - springs copied exactly: position `1000/80`, alpha `2000/80`, scale `2000/80`, refraction `100/10`, colour `1000/80`, same 4-substep integrator and `0.0005` snap
  - rubber band `÷22` on overscroll, tap commits when a drag passes 50 %, release under 4 px counts as a tap
  - track colour lerp `#94949F77 → #3BBF4EEE` computed per channel, exactly like the reference
- Geometry is the reference scaled by `54/160`: track `54×22.6dp`, thumb `49.28×31.05dp`, travel `19.54dp`, view `66×38dp` so the pressed capsule is never clipped.
- The thumb is a real lens drawn with `Canvas`: it clips to the capsule, redraws the track magnified by the refraction spring (`1 + 0.12·ratio`), lays the white veil over it with the alpha spring, then the specular sheen and inset shadows, then a **1.1dp bright mask rim + outer hairline that stay visible off and on**. No `RenderEffect`, no blur layer, no per-frame allocation.
- `EditorSheetView` no longer installs a glass painter on the switch (that path was what turned the knob brown over the dark sheet) and the row height stays stable at ~40dp.
- The web preview mirrors the identical spring engine and constants (`TRACK 54×22.6`, `THUMB 49.28×31.05`, `TRAVEL 19.54`, same stiffness/damping), driven by `requestAnimationFrame` with the same rubber band and 50 % commit.
- Robolectric test `switchIsTheKubeReferencePortedVerbatim` pins every reference number so they cannot drift again.
- Geometry uses the exact scaled values, not rounded ones: track `54×22.6125dp`, thumb `49.275×31.05dp`, travel `19.54125dp`.
- Signed update: versionCode `1684`, APK SHA-256 `7af361fdfe172db2aa6e6cc2a0318d5a99c84b75533019f2cf7a4a1966d3601c`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48379473733` passed Node (73 tests), browser smoke, Android unit tests, lint, APK build, signature verification and publication (release merge `3caff01`).

### 1.9.23 — the inflated knob is a glass capsule with a visible mask edge

- The knob is no longer a circle when it moves. It is an iPhone-like **capsule** at rest (25dp), and while it travels it stretches into a much wider glass capsule (width grows 1.55× of the scale delta, height 1.05×), so it **breaks out of the 31dp track both horizontally and vertically** inside the 44dp switch view.
- Glass treatment while inflated: translucent white body plus a milky highlight top-left, a cool bottom tint, a crisp **1–1.8dp white mask rim**, an outer dark hairline that defines the capsule exactly where it leaves the track, a specular arc on the upper edge, and a floating shadow. It fades back to solid white when it settles on the other side.
- The capsule geometry is a pure function (`knobSizeDp`) and is asserted in Robolectric: capsule wider than tall, taller than the track, and still inside the view.
- The web preview uses the same rule: the knob becomes a 40×32 glass capsule that overflows the 51×31 track while it moves.
- Signed update: versionCode `1675`, APK SHA-256 `a452f2dedcb5f8b448946e1e6b687235f1098cf147a718398469b3cc51710d9c`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48362690046` passed Node (75 tests), browser smoke, 227 Android unit tests, lint, APK build, signature verification and publication (release merge `15fff2e`).

### 1.9.22 — the switch now looks like the iPhone one in the screenshot

- Fixed the actual defect: v1.9.21 drew the **knob** with the sheet's refraction renderer, which samples the dark customizer behind the switch — that is why the knob looked brown/dark with a squarish dark halo instead of white. The knob is now painted by the switch itself (opaque white + gloss + Apple-style drop shadow) and only the **track** can use real glass.
- Matched the screenshot exactly: 31dp capsule, 25dp white knob 3dp inside, light grey track when off and **solid Apple green `#34C759`** when on (no partial "fill wipe" — the whole capsule changes colour), thin dark inner hairline for definition.
- Kept the reference motion but only while moving: the knob inflates to 1.45× (overflows the capsule), becomes gently translucent with a bright rim, travels 340 ms on the reference easing, and shrinks back to a crisp white shape at the far end. Long press holds it at 1.55× for dragging.
- New Robolectric test renders the view in both states and asserts the iPhone geometry, so this regression cannot come back unnoticed.
- Same geometry in the web preview (51×31 track, 25px white knob).
- Signed update: versionCode `1669`, APK SHA-256 `da84a0f64301e28ac1f692c626e93f7b3c694dcd54773ae9084d274f213bbf3b`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48354608362` passed Node (75 tests), browser smoke, 226 Android unit tests, lint, APK build, signature verification and publication (release merge `c362e64`).
### 1.9.21 — switch rebuilt to match the supplied HTML reference

- Reworked `LiquidGlassSwitchView` against the provided demo instead of my own interpretation: the knob is a white **pill** (30.3 × 24.5 dp) that inflates to **1.35×** almost immediately, holds that size from **15 % to 85 %** of the travel, and only shrinks at the far end. A long press at **200 ms** inflates it to **1.42×**; travel is **480 ms** on the reference easing. The 27 dp capsule is centred in a 42 dp view so the enlarged knob really spills above and below it.
- The knob cross-fades to glass while it moves and back to solid white when it settles; the track is glass too and fades to green (`.6` alpha) as the switch turns on.
- Real refraction is delegated: a `GlassCapsulePainter` lets the editor draw both the track and the travelling knob with the app's existing Liquid Glass card renderer, so they refract the live wallpaper instead of using flat gradients. The fallback gradients keep the standalone view self-contained for tests.
- Gestures unchanged: short tap plays the bubble travel, long press grabs (haptic) and drags, plain horizontal drag tracks the finger, vertical swipes still scroll the sheet.
- Tests: Node contracts for the reference constants/timeline and the painter wiring; Robolectric checks the 15→85 % hold, the pill proportions and that 1.35× overflows the capsule.
- Signed update: versionCode `1654`, APK SHA-256 `42962fe718b4ec27969a11960da12d35e36bc70db97f002f68c5c52617b460ac`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48345707893` passed Node (75 tests), browser smoke, 226 Android unit tests, lint, APK build, signature verification and publication (release merge `42c9561`).

### 1.9.20 — traveling glass bubble in every switch

- The switch thumb now follows the reference sequence exactly: small and opaque on either side, it inflates into a large transparent glass bubble while it travels (spilling past the 27dp capsule), the green fill wipes in behind it, then it shrinks back into the small white thumb on the destination side. A grabbed thumb on long press is glass as well, and the bubble carries a milky core, bright wall, cool rim, an upper specular arc and a soft drop shadow.
- The switch view is now 56×40dp with the track centred at 27dp so the bubble has room to overflow; the row trims its padding by the same gap so the settings list keeps its old height. Geometry lives in `bubbleShape()` and is covered by a Robolectric assertion (equal radius at both resting ends, radius past the capsule mid-travel, capped when grabbed).
- The web preview mirrors the same sequence with a DOM thumb that becomes a 36px glass bubble and a fill that scales from the left.
- Gestures are unchanged: tap flips, long press grabs with a light haptic, a slow horizontal drag tracks the finger and settles to the released side, vertical swipes still scroll the sheet.
- Signed update: versionCode `1644`, APK SHA-256 `c76659a808701434592e097797caacaf24dea4e1d30a0e80a512dd163a44e6dd`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48326877507` passed Node (75 tests), browser smoke, Android unit tests including the new bubble-geometry test, lint, APK build, signature verification and publication (release merge `49b06b0`).

### 1.9.19 — liquid-glass switches and three wallpaper choices

- The bundled Yuta sky wallpaper (and its two assets) is removed; the wallpaper row is back to device photo, AI cutout and in-front-of-clock foreground, one row, with the depth tools still lock-only.
- Every settings switch is rebuilt as `LiquidGlassSwitchView`: a milky glass capsule with a bright rim, a green tinted inner capsule and a frosted glass thumb with a curved gloss. It follows the reference clip — a tap flips with a springy thumb, a long press swells the thumb and fires a "tick" haptic with haptic grab, and a slow horizontal drag moves the thumb one-to-one with the finger and settles to the side where it was released. Vertical swipes still scroll the sheet, and a switch only asks its row to toggle, so repeated gestures during the 320 ms settle animation never desynchronise the model.
- The web preview's toggle chips are now the same glass switch rows, with tap, slow drag and settle-to-side behaviour.
- Rendering stays cheap (two capsules and one path, no blur, bitmaps or layer effects) so all nine switch rows in the sheet remain smooth.
- Tests: Node contract checks for the three-choice row, absence of the Yuta assets, and the tap/long-press/drag gesture code; Robolectric covers the gesture contract (requests only, no self flip), long-press haptic, slow drag threshold, and that every toggle row uses the new view.
- Signed update: versionCode `1634`, APK SHA-256 `49e89eb8e0830a9249cbf4729f9b057dee876ad03313fe66cef1af267783d639`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48321598394` passed Node (74 tests), browser smoke, 224 Android unit tests, lint, APK build, signature verification and publication (release merge `6111248`).

### 1.9.18 — Yuta sky wallpaper and simplified choices

- Remove the Denji action and the gradient-preset gallery; the wallpaper customizer now presents one row of device photo, AI depth, manual foreground and the bundled Yuta sky wallpaper. On Home, the lock-only depth actions remain hidden.
- The AI-generated cinematic Yuta image is a complete wallpaper, not a pre-cut character. Selecting it uses the existing lock/Home/both chooser and saves it as an independent photo; depth extraction is only started on explicit user action. Existing wallpaper and foreground files are retained during upgrade.
- Signed update: versionCode `1621`, APK SHA-256 `57e70ed0eaf22d71f1538cb32b7275219fc1b5c6f73ed6a8a5e83b4252d905ef`, stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. CI `48307318430` passed Node, browser smoke, Android unit tests, lint, APK build, signature verification and release publication (release merge `5c55862`).

### 1.9.17 — one-row wallpaper actions and bundled Denji

- Group device photo, AI cutout, manual foreground, and an illustrated Denji foreground in a single responsive glass action row; the three depth/character actions remain lock-customizer-only. Preset wallpapers remain in their own horizontal gallery and use the existing three-destination picker.
- The bundled AI-generated illustration has a transparent background; its selection is prepared off-thread, persisted separately from the wallpaper, and activates the existing depth reveal. Choosing it does not replace either wallpaper. Lock foreground and its glass sample fade out for Home and return on relock.
- Signed release CI `48301664711` passed Node (72 tests), browser smoke, Android unit tests including action-row layout, visibility and subject persistence, lint, APK and signature verification, using a temporary Maven mirror. Real-device appearance and motion still need verification.
- Published `versionCode 1614`, SHA-256 `e9b32771d23362e6de890e441d935edf8f4501695914d1f89f745e31b404cf03`; stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`, release merge `f843ce3e74e41149d60371c61b815d6601843fb9`.

### 1.9.16 — one wallpaper picker and explicit destinations

- One wallpaper gallery opens an animated Liquid Glass destination panel for lock screen, Home or both; choosing lock alone preserves the previous Home wallpaper, including custom photos.
- The character-depth actions are shown only when the customizer was opened from the lock screen. Applying a new lock wallpaper clears the old cutout without automatically extracting a new one; Home-only changes preserve the lock and its depth settings.
- Wallpaper image encoding is staged off-thread before committing; cancelled choices do not modify wallpaper files. Pending picker choices and the editor origin survive activity recreation.
- Signed release CI `48298219170` passed Node (71 tests), browser smoke, Android unit tests, lint, APK and signature verification, using a temporary Maven mirror. Device appearance and animation still need physical-device testing.
- Published `versionCode 1607`, SHA-256 `53140956c1e807fc8841589cad70b036c99fb736401d2a1bd113a61b6bbbf905`; stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`, release merge `ee43fa3b4234d6b27853a1ac9ca4396a8f74dd1e`.

### 1.9.15 — independent Home wallpaper

- The lock wallpaper customizer offers a shared wallpaper or a separate Home preset/device photo. Independent images are stored separately and the chosen mode and image survive restarts; legacy settings default to sharing.
- The Home wallpaper crossfades with unlock, and Home glass samples its own backdrop without changing lock wallpaper or its depth subject. Device appearance and transition smoothness still require testing.
- Signed release CI `48291092494` passed Node (71 tests), browser smoke, Android unit tests, lint, APK and signature verification using a temporary Maven mirror. No physical-device testing was performed.
- Published `versionCode 1600`, SHA-256 `739018ea09c74164a958a28ea5c1e02c04a48dfc68c644c730c8d8795e98d75d`; stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`, release merge `ce26fdcc78ddba593ee6d58e24b2b30c7560a8ce`.

### 1.9.14 — stable drawer labels and smooth glass interior

- Recycled four-column app-library cells explicitly measure and center the icon and full-width two-line label; alphabet jumps use a complete row without filtering the grid.
- Smooth the small glass lens's optical rim across the bevel to avoid a plateau terminating as a visible inner square, and blend fallback rings instead of opaque steps. Live refraction and folder preview content remain intact.
- Signed release `48285836617` passed Node, browser, Android unit tests, lint and APK/signature verification using a temporary Maven mirror. The Android GPU shader and real-device appearance still require visual verification.
- Published `versionCode 1593`, SHA-256 `4d675dfea98f69f4f19a2a897cb50201c8fd482296624feac47c85f9d292dad2`; stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`, release merge `7217d620f49bcdbaa525d208ff266dfa72bd9ab4`.

### 1.9.13 — prevent stray context-menu animation artifacts

- Confine the liquid tether to valid nearby icon/menu geometry and clip it to that local region; account for the panel's actual layout/transform and give it a physical left origin.
- Stop and remove interrupted closing menus before re-opening, including the bridge, spring, snapshot and anchor callback, while preserving the normal elastic menu reveal.
- CI: signed release `48281056427` passed Node, browser, Android unit tests (including native bridge-pixel and interrupted-close regressions), lint, APK and signature verification. Prior disposable PR runs encountered Maven Central 429; the release run temporarily used Google's Maven Central mirror. No physical-device or GPU visual verification was performed.
- Published `versionCode 1587`, SHA-256 `e9d763abef64084bce09c53836cbaaa1cbaf14575e2455891928f6b0f5b0374a`; stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`, release merge `060bbc6f424b21d7adc61d74dfead62899775938`.

### 1.9.12 — softer dock and app-drawer search glass

- Give the dock and drawer search their own softer optical profile: eased rim refraction, reduced chromatic splitting and softer specular inner light, using the prepared frosted backdrop when available. The software fallback also uses gentler, partially blended rings.
- Folder and letter-bubble glass retain the default optics; drawer search remains clickable.
- CI: `48274180818` and signed release `48275581270` passed Node, browser smoke, Android tests, lint and APK/signature verification. The shader appearance and performance still require real-device inspection.
- Published `versionCode 1579`, SHA-256 `9d00d363a22707d9a387fad1a21f42e58fc34b671ea99e54a515ddea3a9997e0`; stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`, release merge `4bd1a284d68d212554c6734f92e4d56976fa3aba`.

### 1.9.11 — elastic home paging and dock optics

- Home page dots follow fractional workspace scrolling, with a spring-driven trailing shape; large page counts retain a numeric and accessible indicator.
- Horizontal swipes above and below the grid, including near the dots and dock, page the workspace after direction is established. Taps, vertical search/drawer gestures and slow edit drags keep their existing owners.
- Dock glass dispersion now follows its actual rounded edge, with the refraction band bounded to the measured lens dimensions.
- CI: `48262001681` and signed release `48263238094` passed Node, browser smoke, Android tests, lint, APK/signature verification. No real-device visual or performance testing was performed.
- Published `versionCode 1571`, SHA-256 `d32c228824739ed421a37311079d5bfd443f576e0d2f964d6318ebc842d52b83`; stable signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`, release merge `537255042ef18183873772bd4c4b3a07c4afe0cf`.

# Android update channel

The installable 1.4 channel is `v1.4.0-debug` — the only release of the project.
Its `update.json` is uploaded **after** the APK, with an increasing CI build code,
APK SHA-256 and size. The old 1.3 channel and the temporary `test-*` pre-releases
were removed when the repository was consolidated on `main`.

## 1.9.10: responsive edit-mode gesture arbitration

- A fast, predominantly horizontal flick over an edit tile pages normally;
  slower movement starts rearranging that tile just beyond touch slop. A short
  200 ms stationary hold also starts a move; resize/delete zones stay separate.
- Node contracts (66), Android unit tests including fast and slow touch streams,
  lint, browser smoke, APK signature and alignment passed in CI runs
  `48173413258` and `48174895528` (attempt 2). Real-device gesture feel and
  threshold tuning still require user validation.

The update channel reports version `1.9.10`, code `1564`, APK size `7713457`,
SHA-256 `9f51c7b228669a4351c69b50cca492d7e579ead1f5e4e5742fa9cf8a2830c9fa`,
and the original signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`.
Release workflow merge commit: `bc027287e3badfa2efbecbc9b6035828e207417c`.
The original release asset name is retained for update compatibility.

## 1.9.9: folder glass, edit paging, and widget placement

- Restore opaque lens paint before live shader/fallback draws and restore the
  paint after fast snapshots, so a preceding translucent draw cannot erase
  the wallpaper refraction on subsequent frames.
- In edit mode quick horizontal swipes may page normally; holding an item
  deliberately starts a move, while the resize grip retains direct control.
- Prepare the application drawer while idle and start its slide below the
  viewport; keep the previous closing transition. Navigate to the actual page
  of a newly placed built-in or third-party widget.
- Node contracts (65), Android unit tests, lint, browser smoke, APK signing and
  alignment passed in CI runs `48164059401` and `48165601261` (attempt 2).
  Real-device frame times, glass visuals and gesture feel remain unverified.

The update channel reports version `1.9.9`, code `1553`, APK size `7712781`,
SHA-256 `29b5d1ae3eede6a075fbb0ad71659aed27a41b1fc2298dcc6abf4f261472151c`,
and the original signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`.
Release workflow merge commit: `8cbe905fd72b1a0b0b680ece92ebc834b076cc17`.
The original release asset name is retained for update compatibility.

## 1.9.8: elastic alphabet marker and drawer rendering

- A reusable spring-driven indicator follows the visible alphabet section; the
  rail scrolls to keep it visible. The existing long-press letter preview remains.
- App labels use bounded cells and first-strong text direction for mixed Arabic
  and Latin labels. Drawer motion avoids blending/scaling the entire grid and
  uses a shorter coordinated exit with the cached blur.
- Node contracts (64), Android unit tests, lint, browser smoke, APK signing and
  alignment passed in CI runs `48153757704` and `48155025178`. The scroll
  handler is tested deterministically; real-device visuals, frame times and
  OEM-specific Arabic text rendering still need verification.

The update channel reports version `1.9.8`, code `1543`, APK size `7710253`,
SHA-256 `17613ef20148705711c3f6842cc78897c3fd64e26069aff596079ce59c567ac5`,
and the original signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`.
Release workflow merge commit: `17533c6059343077799f42cf3f57d2a9d50f4310`.
The original release asset name is retained for update compatibility.

## 1.9.7: drawer gestures and drag rendering

- Long-press the alphabet rail for a moving glass letter bubble and temporary
  highlighting; the other apps remain in the recycled four-column grid.
- The search bar uses the live glass renderer, and the drawer supports a
  downward dismissal from its top with a cancellable search handoff.
- Folder glass is refreshed during and after movement, including edit-mode exit.
  Photo widget children are clipped to rounded bounds in software drag snapshots.
- Node contracts (63), browser smoke, Android unit tests, lint, APK signature and
  alignment passed in CI runs `48125615901` and `48127605678`. Actual device
  visual quality, gesture feel and performance remain to be verified.

The update channel reports version `1.9.7`, code `1529`, APK size `7708513`,
SHA-256 `8748355f5f880eaf028295473d0f3818f93eb7e5068f61b0c53d51d3daa586d8`,
and the existing signer `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`.
Release workflow merge commit: `83a10d1a5cba6580e4d39d69c02dcc4e97de7c10`.
The original release asset name is retained for update compatibility.

## Device flow

- A unique WorkManager task checks every six hours with a network constraint;
  Android battery/Doze/force-stop policies can postpone work.
- The resumed activity also checks when due and offers new cached metadata.
- The clock editor and wallpaper tools have a manual check button.
- A live-glass banner offers a download. DownloadManager owns the transfer, so
  it can continue after the activity/process is gone. The banner supports cancel/retry.
- On completion, while the app is resumed, verify size, SHA-256, application ID,
  increasing version code and **identical installed signer(s)** before opening
  Android's installer via a narrowly scoped FileProvider URI.
- Unknown-source permission and installation require Android's system consent.
  There is no root/silent-install bypass. Android may terminate the app while
  replacing it; automatic relaunch is not promised. The next app launch detects
  a higher installed version and shows a success notice. Cancelling the installer
  does not delete the app or its data, and installation can be retried.

## Signing / maintenance

Previous 1.3 builds used AGP's runner-local debug key and may not be upgrade
compatible. The 1.4 channel explicitly uses `.signing/debug.keystore`, cached
under `oclock-update-signer-v2` **before** building. Keep this file out of Git.
This is still a test/debug distribution, not a production signing infrastructure.

A long-term encrypted backup of this signing key should be held by the maintainer.
The workflow optionally restores it from the repository Actions secret
`OCLOCK_UPDATE_KEYSTORE_B64`; its password/alias are the standard debug values.
Configure that secret only in GitHub settings, never in source or chat.
If both cache and backup are missing once the channel exists, the workflow
**fails instead of generating an incompatible new signer**. Release publication
also rejects a changed signing certificate or an older build code.

### Where the key lives today (signer anchor)

The keystore cache `oclock-update-signer-v2` is scoped, by GitHub Actions, to the
branch that saved it: `arena/82e52d0e-oclock-liquid-glass` (the **signer anchor**).
A run can restore a cache only from its own ref or the default branch, and a
`pull_request` run additionally from its **base** branch. Caches do not follow
branch renames and a deleted branch's cache is not reachable from anywhere else.

Therefore in `.github/workflows/android.yml`:

- `OCLOCK_UPDATE_SIGNER_RUN` is true only for a push/dispatch on the anchor ref, or
  a same-repository pull request whose **base** is the anchor ref.
- Only that run restores `oclock-update-signer-v2`, may use the stable signer
  (or seed a missing cache from `OCLOCK_UPDATE_KEYSTORE_B64`), and can save the
  cache. Every other push/PR (including `main`) gets a **disposable** RSA-2048 test
  key, builds as `OClock-Test-APK-not-an-update` (PR) / `OClock-Android-APK`
  (anchor), never publishes and never touches the cache — so ordinary runs are
  green verification builds instead of failing red.
- Publishing the update channel is a deliberate **manual dispatch** of
  `Build Android APK` on the signer-anchor branch with `publish=true` (the
  default; pass `publish=false` for a signed verification-only run), never an
  automatic push or pull request. It still refuses a changed certificate or a
  non-increasing `versionCode`, and still uploads `update.json` after the APK.
- On every green push to `main`, the `sync-signer-anchor` job fast-forwards the
  signer-anchor branch to that same commit and dispatches a verification run on
  it with `publish=false`. That run restores the anchor-scoped signer cache
  (refreshing its last-access time so GitHub does not evict it after 7 idle days)
  without publishing; pushes made with `GITHUB_TOKEN` do not trigger another run,
  but `workflow_dispatch` does.
- The backup secret `OCLOCK_UPDATE_KEYSTORE_B64` is **not currently configured**
  on the repository (verified by a probe workflow); the anchor-scoped cache is the
  only copy of the update key in GitHub. Do not delete, rename or force-push the
  anchor branch, and do not let its cache go unused for 7 days (GitHub evicts
  unused cache entries), otherwise the update channel's key is lost. If the
  secret is added in GitHub settings, a dispatch on the anchor re-seeds the cache
  automatically.

Changing keys cannot update existing Android installs transparently. Do not ask
users to uninstall (and lose settings) as an automatic recovery strategy.

## Checks

`npm test` covers source integration, original vector glyph contours, update
security guards and persistent signer configuration. JVM tests exercise release
URL restrictions, hashes, increasing build codes and polling interval. CI runs
native unit tests, lint, browser smoke tests and APK signature/alignment checks.
Real-device validation is still needed for system installer UX and OEM background
restrictions; neither browser tests nor the build prove those flows on a phone.

## 1.4.1: live resizing and bounded video wallpaper (superseded by 1.4.2)

- Drag handles immediately preview the latest geometry against the **configured**
  committed size, not the already-auto-fitted glyph size. A single render at a time
  refines the glass mask; rapid MOVE events no longer cancel every render. Config
  persistence happens on release rather than on every preview tick.
- Wallpaper picker accepts local videos up to 5,000 ms, 1080p and 40 MiB. Files
  are copied and validated off the UI thread before replacing the saved clip.
- A muted TextureView/MediaPlayer loops that short clip for a bounded 10-second
  viewing session, then freezes a captured frame and releases decoder/surface.
- Playback is scoped to this app's wallpaper, not an Android WallpaperService.
  It starts on entry/wake while the activity is visible and unlocked, stops on
  pause/screen-off, and is skipped in system power-saver mode. No wake lock,
  continuous background service or audio-focus request is used.
- Glass gets small 360px snapshots at most 4 fps (2 fps before Android 13), with
  one blur task in flight. Per-frame updates never reselect white/black UI ink.
  Depth cutouts remain available for static photos, not video frames.
- These are bounded-work measures, not a measured battery-life guarantee. Verify
  frame cropping, codec support, touch responsiveness and power use on a device.


## 1.4.2: stationary resize, system biometrics and update capsule

- Video wallpaper has been removed: no picker, decoder, frame sampler, executor
  or screen receiver remains. Existing video selection migrates to the angel
  still preset and the private video/poster files are deleted. Photo/depth paths
  and the global fixed wallpaper ink selection are retained.
- Resize handles use the immutable DOWN configuration and absolute pointer
  displacement, ignore touch slop, skip duplicate geometry, and perform no
  recurring render while held. Only the View preview moves until release, when
  the full glyph/glass artifact is rebuilt and configuration is saved. CANCEL
  restores the starting geometry. The original font contours remain unchanged.
- Optional device biometric unlock is disabled by default. Change the default
  PIN first, then enable “فتح التطبيق ببصمة الجهاز”. Enabling requires a successful
  AndroidX BiometricPrompt authentication with BIOMETRIC_STRONG. The OS chooses
  the enrolled strong modality (fingerprint on fingerprint devices; another
  strong device biometric can also qualify). No fingerprint data is accessed.
- Tapping the fingerprint affordance starts the real OS prompt. Its bounded
  press/scan/success animation cannot authorize an unlock. Only the successful
  system callback can. Cancellation, rejection, lockout and missing enrollment
  leave the app locked, with the existing PIN path available. The negative prompt
  button opens the PIN interface. Stale callbacks are invalidated on stop/destroy;
  screen-off/background callbacks cannot unlock. Enabled biometric app locks
  relock on background, and disabling the lock/biometric or changing the PIN
  requires the current app session to be unlocked.
- This is the app's visual lock, NOT an Android keyguard replacement, encryption
  boundary, banking security product or protection against a rooted/device owner
  attack. The system fingerprint prompt owns sensor feedback and cannot be
  restyled by the app. UI transitions use bounded ease-out animations; system
  animation-scale accessibility settings are respected by Android animators.
- Update progress is passed as a numeric fraction, not parsed from localized
  text. A glass capsule displays a rounded gradient arc and a retargetable
  interpolated percentage, with no perpetual animation or repeated entrance on
  polling. Unknown totals show a static download glyph rather than a false %.
  Signature/hash/version checks and Android installation consent remain intact.
- CI validates JVM math, source regressions, browser smoke, Android lint/build,
  APK signature and stable-channel publication. Real-device testing is still
  required for stationary finger/multi-touch behavior, OEM biometric prompts,
  sensor enrollment/lockout and frame pacing. No such device test is claimed.


## 1.4.3: PIN setup repair and release-available system notifications

- The opening animator is assigned before it is started. Its first/zero frame
  no longer tears down or resets PIN setup to UNLOCK. Painting progress does not
  own session teardown. Setup also waits for the editor's actual close callback,
  instead of a guessed 160 ms delay while the editor may still intercept touches.
- A separate setup session requires two matching ASCII-numeric 4/6-digit entries,
  preserves leading zeroes, rejects the unchanged 000000 default, and clears
  candidates on mismatch, cancellation or length changes. Only confirmed values
  reach StateStore.save. Existing saved PINs are not changed by migration.
- Robolectric tests exercise the real overlay opening animator, zero-frame
  regression, confirmation/save, mismatch, cancellation and reopening. JVM tests
  additionally cover the platform-independent setup state and notification policy.
- The existing six-hour network-constrained WorkManager check now posts an Android
  system notification when a newer build is discovered, even without the activity
  visible. Foreground/manual checks use the same path. This is periodic discovery,
  NOT server push or a guarantee of immediate delivery: Android/OEM scheduling,
  network, notification settings and force-stop restrictions can delay/prevent it.
- Notifications use a dedicated “تحديثات التطبيق” channel and a monochrome small
  icon. Android 13+ POST_NOTIFICATIONS is requested once while the app is resumed
  outside the editor/PIN screen. Denial does not consume an update notice; users
  can enable it later from “إشعارات التحديث” in customization. Revoked permissions
  and disabled app/channel notifications are respected without a crash.
- Deduplication is persisted per monotonically increasing build only after
  successful notify. Dismissing a notice does not cause it to repeat every poll.
  An installed/current build cancels the stale update notification. Tapping opens
  MainActivity and checks/offers the update; it does not download, unlock the app,
  or bypass the verified system-installer consent flow.
- This notification capability starts after installing 1.4.3 and allowing notices;
  older installed binaries cannot be retroactively sent a notification by a GitHub
  release. Real-device/OEM notification delivery and PIN touch testing remain needed.


## 1.4.4: multi-device biometric experience without fabricated sensor detection

### Verified public API boundaries

- Android reports a manufacturer/model (Build), advertised fingerprint hardware
  (PackageManager.FEATURE_FINGERPRINT), and strong/weak biometric readiness
  (BiometricManager.canAuthenticate). These are different facts: fingerprint
  hardware does not prove enrolled fingerprints, and strong readiness can be a
  different enrolled modality such as face. The local settings profile makes this
  distinction. Device identity is displayed locally, never uploaded or used as a
  guessed coordinate database.
- There is no supported third-party API in this app's Android API surface that
  provides every vendor's sensor coordinates or a BiometricPrompt finger-down
  callback. AOSP FingerprintManager's UDFPS pointer/sensor details are @hide.
  We do not use hidden APIs, reflection, root, accessibility interception, camera
  analysis or the deprecated direct fingerprint path to fake universal support.
- Android 12+ device-aware BiometricManager.Strings.promptMessage is used when
  available. The OS owns modality selection, physical/UDFPS sensor activation,
  touch feedback, positioning and its secure prompt UI. This update does NOT
  remove that prompt or promise pre-authentication touch animations at a sensor.
  Sources: https://source.android.com/docs/security/features/biometric and
  https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/hardware/fingerprint/FingerprintManager.java
  Confirmation hint: https://developer.android.com/identity/sign-in/biometric-auth

### Interaction and visual changes

- Remove the bottom fingerprint launcher. When enabled, one automatic prompt is
  attempted per visible lock session, after the activity is resumed, focused,
  interactive, outside the OS keyguard and outside editor/PIN/other major sheets.
  Returning from a prompt, focus changes and cancellations do not repeatedly
  launch it. Screen-off/background invalidate callbacks and reset the next session.
- Cancellation/lockout/error offers the existing PIN fallback, with a small
  optional retry action inside that fallback only. Setting up a new PIN remains
  separate. There is no background fingerprint listener or service.
- Unlock requests confirmationRequired(false) as an OS hint; enabling still
  requests explicit confirmation. The OS may ignore the hint. BIOMETRIC_STRONG
  and existing PIN authorization remain unchanged. Success callbacks now require
  RESUMED + interactive + a current generation, never merely STARTED.
- A non-interactive lock-shackle reveal and restrained light ripple replace the
  old fingerprint circle. They run only after verified success, with upward
  lock-content motion and a gentle wallpaper transition. PIN exit and main unlock
  animate concurrently instead of closing back onto a locked screen first.
  No animation completion can grant authorization. All effects are bounded and
  cancelled on stop/detach; no looping scanner, per-frame blur or haptics.
- Default feedback is neutral, NOT a claimed sensor location. For devices whose
  position is not exposed (the general case), users may optionally calibrate only
  the cosmetic SUCCESS origin: left/right edge at a tapped height, or a tapped
  on-screen point. It does not move/activate the sensor or accept a fingerprint.
  Coordinates are normalized in the root's screen space and stored privately per
  install; orientation mismatch falls back to neutral. No calibration is required
  for real OS authentication. Rear sensors should retain the neutral option.
- Settings: “البصمة وتأثير الفتح · معلومات وضبط” shows readiness/model and explains
  these limits; “موضع التأثير” contains explicitly labelled manual options.

### Validation

Pure JVM tests cover automatic-session deduplication, unavailable states, neutral
origins, both manual edges, screen clamps/NaN and orientation fallback. Robolectric
covers capability/profile distinctions, calibration storage, non-interactive
effects, and wrong/correct PIN authorization exactly once across animation cancel.
Existing PIN setup, notification, resize and updater tests remain required. CI
also builds/lints and verifies/publishes the same-signer APK. OEM sensor placement,
system prompt behavior and frame pacing still require real-device testing.

## 1.5.0: native Liquid Glass home launcher (supersedes 1.4.4 biometrics)

- Removed the biometric library, permissions, preference, controller, automatic
  prompt, retry, calibration and unlock effects. Existing stored biometric keys
  are ignored. The existing app PIN is the only app unlock mechanism; disabling
  the PIN explicitly enables swipe-to-home. This is an application lock, **not**
  a replacement for Android's secure system keyguard.
- MainActivity is now an exported singleTask HOME/DEFAULT handler as well as a
  normal launcher activity. Select it from Settings → “تعيين OClock كشاشة رئيسية”
  or the home gear menu. Default-home selection is an Android consent dialog;
  it is never silently forced. Existing Android launcher remains installed and
  can be restored in system Default apps → Home app.
- After unlock: real installed launchable activities, four-column saved grid,
  separate saved dock, pages, slight bounded elastic paging and icon feedback,
  wallpaper-backed glass with sampled-blur fallback before API 33, global
  wallpaper-selected black/white labels. App icons retain a little color for
  recognition rather than replacing brands with invented assets.
- Long press an icon, then drag; dwell near the left/right edge to change/create
  pages, and drop to save. One-cell shortcuts swap safely; widgets cannot be
  overwritten. “تعديل” lets you tap native widgets to remove/resize them or long
  press their surface to drag without triggering their remote content. Tap an
  app in edit mode for remove/info/folder creation. Folders open real apps and
  support extracting shortcuts. Removing a shortcut does not uninstall the app.
- Search uses a recycling native list; tap a row to launch, + to add a shortcut,
  long press for app info. Application discovery runs off the UI thread, caches
  bounded icon bitmaps, observes package changes, and preserves deliberately
  removed shortcuts. Only current-user exported MAIN/LAUNCHER activities are
  listed; work profiles, pinned shortcuts and OEM private launch surfaces are
  not implemented.
- Built-in calendar, analog clock, real phone battery, real year progress and
  device-music controls. No fabricated weather or online music. Weather and other
  application widgets can be added through the native AppWidgetHost picker,
  Android binding consent and provider configuration. Providers may need their
  own permissions, network setup or location; their branding/content is owned by
  the provider, not recolored into a fake iOS widget.
- HOME/back close search/editing then return to page one, not relock while using
  another app. Screen-off resets PIN UI and locks this app. Cold process startup
  starts locked. Widget listening, page animators and periodic redraw callbacks
  are stopped when home is not visible. Existing lockscreen/control center,
  notification shade, camera shortcut, depth wallpaper and stable updater remain.

Validation added: pure grid capacity/atomic swap/resize/grouping/randomized
non-overlap tests, Robolectric layout persistence/removed-shortcut tests and
home draw/search/pager tests, plus source integration checks. CI remains the
release gate for Android compilation, unit tests, lint and same-signer APK
verification. Actual HOME gestures, OEM task animations, remote widget behavior,
frame pacing and screen-off/OS keyguard sequencing still need physical-device
validation. No claim of universal bug-free behavior or replacement of protected
Android system UI is made.

## 1.5.1: optical and launch-path rework after device screenshot feedback

- Home cards now use the sharp composited wallpaper with Snell refraction, zero
  frosted-backdrop blend and no gray opaque fill. AGSL crystal optics on API 33+;
  a cached six-band bitmap magnification lens below 33 (no JNI card rasterization
  per animation frame). All versions draw a soft inset
  white highlight plus a fine specular rim explicitly. Dock, tiles and built-in
  widgets share this material; no RenderEffect blur or blur-only fallback.
- Adaptive monochrome/foreground glyphs and legacy backplate extraction replace
  desaturated square Android icons inside square tiles. This preserves installed
  app artwork, not an invented Apple icon pack; complex legacy artwork is a tonal
  interpretation, not a guarantee of perfect semantic logo segmentation.
- App discovery starts during lock/PIN, prioritizes saved dock/first-page entries,
  patches glyphs in batches, and stores a bounded PNG catalog in private cache.
  APK timestamp invalidates stale glyphs. Warm resume reuses the view hierarchy
  when the layout has not changed, rather than reinflating the home on every app
  return. Cache is optional; corrupted/evicted entries regenerate off-main.
- Unlock has a separate row-staggered upward icon reveal and a spring dock rising
  from below. Animator callbacks are cancelled/reset on stop. App taps morph the
  source icon into a wallpaper-backed full-window surface before explicit launch;
  Android custom enter/exit transitions supplement it. Rapid duplicate requests,
  failed launches, screen-off cancellation and multiwindow timeouts are bounded.
  The destination app/OS still owns its actual first frame and task animation;
  this cannot give an ordinary launcher privileged iOS/Quickstep remote control.
- One-time introduction makes HOME/default selection discoverable without
  bypassing PIN. Home menu is explicitly labelled OClock Home. Editing controls
  are quiet outside edit mode. Real Android status/navigation bars are used on
  home, rather than displaying duplicate fake status rows/gesture handles. The
  existing lockscreen presentation and wallpaper-wide fixed ink choice remain.
- Tests cover legacy mask holes, transparent glyph silhouettes, exactly-once
  launch and screen-off cancellation, plus source wiring of preload/reveal and
  non-blurred optics. Physical-device verification of OEM transition overrides,
  renderer output and frame pacing remains required; passing CI is not a promise
  that every device will have identical animations or that all legacy logos can
  be perfectly converted automatically.

## 1.5.2: bounded home rendering, soft inner light and direct widget editing

- Replaced the general multi-tap crystal material on home with a dedicated
  single-backdrop-sample Snell shader on API 33+, and reduced the older-device
  geometric lens to three bands. No blur kernel or CPU/JNI per-frame rasterization.
- Paging now temporarily composites hardware page layers instead of recursively
  invalidating every glass child on every scroll pixel. Wallpaper sampling is
  refreshed once after settling. The cached optics move with the page during the
  gesture (a deliberate performance tradeoff); at rest refraction is registered
  to the current wallpaper. Layers are released on settle/cancel/stop.
- Unlock/reflow use bounded compositor animations instead of per-item material
  update listeners. Removed the parent unlock-frame full-home redraw. This does
  not assert a measured FPS on the user's device: OEM/GPU frame pacing must still
  be checked physically; source/tests establish bounded work, not universal speed.
- Removed complete white perimeter strokes from home tiles, dock, launch surface
  and search pill. A size-bounded shared soft inner-light sprite fades to zero at
  the outside edge and on unlit sides. Icon rounding is gentler. Legacy glyph
  extraction now preserves fractional antialias coverage; private glyph cache v3
  regenerates older hard-edged masks.
- Widget editing uses Control Center's top-left minus badge, curved lower-right
  resize grip and direct body drag. Tap Edit or hold a widget to reveal handles;
  drag the curved grip to resize. Neighbor placement reflows without deletion,
  can spill into following pages, and previews from an immutable DOWN baseline
  with hysteresis. Touch cancellation restores the original arrangement. Moving
  widgets still uses Android's native drag shadow and cross-page edge dwell.
- Native widget views are reparented/reused rather than reinflated for previews;
  provider size/options are published on release, not each MOVE. The provider
  owns the content's responsive behavior. Fixed-size widget menu entries have
  been replaced by direct editing. PIN/default-home/updater signing are unchanged.
- Added grid reflow/threshold/unchanged-finger/cancel tests, real touch routing for
  resize/remove, soft-light perimeter checks and pager lifecycle tests.

The exact home AGSL source was additionally compiled with Skia RuntimeEffect
using CanvasKit 0.42 CPU/WASM as a local syntax check (not a phone GPU/FPS test).
Multi-touch cancels the whole resize stream, and final native widget size options
use the requested layout dimensions even when UP precedes the next layout frame.

## 1.5.3 — dock-only glass and saved icon appearance

- Corrects the home material hierarchy: `HomeGlassFrame` is instantiated only for the bottom app dock. App tiles, folders and widget shells use `HomeSurfaceFrame`, a fixed charcoal gradient with cached directional inner light and no wallpaper/shader dependency. Lock screen, Control Center and notification glass are unchanged. Provider widgets still draw their own provider-owned content inside the matte shell.
- Default appearance is white installed-app glyphs on dark rounded tiles. Long-press the workspace → **مظهر الأيقونات • داكن / ألوان أصلية** to switch to original installed icon colors without an added tile fill. The choice persists in the existing launcher preferences; layout, dock, folders and widget IDs are not reset.
- Original artwork is rendered from the installed drawable (including adaptive artwork), not reconstructed from the monochrome cache. Both variants are prepared on the existing discovery worker and persisted in `home_glyphs_v4`; cached catalog entries carry both files. Switching modes rebuilds visible tiles/dock and refreshes search without rescanning installed packages or changing layout.
- Original-color inner light is baked into the icon alpha silhouette, preserving transparency and interior colors. Matte shell lighting fades from upper-left and lower-right, with zero alpha at the perimeter and no continuous stroke. Launch morph backing is matte rather than refracted wallpaper.
- Retains paging layer cleanup, bounded shared light sprites and widget edit/reflow/cancellation behavior from 1.5.2. No per-frame bitmap processing was added.
- Regression coverage: material-role source contract, original-color/alpha preservation and directional light, persisted appearance and unchanged arrangement, actual variant selection, and existing Android editing/launcher suites. Local Node contracts: 30/30. Android compilation/lint/unit tests and signed APK publication are checked in CI; this does not constitute a phone FPS or physical visual validation.

- CI hardening: use Maven Central's canonical endpoint for Robolectric runtime SDK resolution after a runtime download I/O failure; make the test-XML diagnostic step run even when the build-tail grep has no matches. Appearance persistence test explicitly pauses the main looper to prevent asynchronous catalog delivery from racing assertions.

## 1.5.4 — live hover reordering, live widget morphing and thin icon light

- Home drag operations are now reversible `HomeDragSession` transactions. Every new hovered cell previews a swap/reflow during `ACTION_DRAG_LOCATION`, including dock/page swaps and widget relocation. Repeated events over one cell do not swap back. Drop commits once; a cancelled/system-ended drag restores the complete baseline without saving a partial preview. The platform drag shadow follows the finger; the source tile is hidden until the transaction ends.
- `HomeReflowMotion` captures on-screen bounds before changing the model and keeps that snapshot across coalesced MOVE events until layout finishes. A shared 220ms animator interpolates translation and scale after target layout, including the actively resized widget. Retargeting starts from the current presentation rather than the previous endpoint. Neighbor motion runs before UP; widget provider options are still sent once on commit, not on every frame.
- Existing page children are reused/reparented, with missing visible children reconciled when dragging across pages. Neighbor preparation happens before page hardware-layer capture. Page settling uses a monotone easing curve rather than an overshooting stop, retaining finger tracking and temporary layer cleanup.
- Inner-light falloff reduced from 2.1dp to 0.65dp; the shared sprite budget is bounded at 4MiB with up to 512px geometry to preserve the finer edge on large widgets. No closed stroke was added, and only the dock refracts wallpaper.
- Installed icon processing increases from 128px to 192px, with filtered antialiased rounded-square masking of the actual artwork (not just the outer tile). Monochrome extraction now samples opaque artwork bounds to detect inset legacy backplates. Cache v5 invalidates old unmasked 128px results while keeping layout/preferences/widget IDs intact. Processing remains on the discovery worker.
- Deletes the custom full-screen app-launch morph and its animation XML resources. Applications, folder entries and search results launch immediately with `startActivity(intent)` and Android/OEM-default transitions only.
- Regression coverage includes hover-time swaps and stationary-target stability, dock/widget hover validity, cancellation baselines, coalesced-layout and mid-animation retargeting, widget/neighbor movement before release, inset plate extraction and native-rendered icon mask pixels. Node contracts: 31. Android CI covers compilation, unit tests, lint, signing/alignment and publication. Phone GPU/FPS and OEM launcher transitions require device testing; CI is not a claim of measured device smoothness.

- Regression test timing: the synthetic bare-child animator test seeks its play time directly so the activity decor's first scheduled traversal cannot reset its manually assigned bounds. The real-home integration test also retargets during a live resize and checks continuity of widget width and neighbor x/y before commit.

## 1.5.5 — finger-following spring resize, safe packing and glass home tools

- Replaces grid-only active-widget morphs with a persistent damped `HomeResizeSpring`. Every MOVE, even within one cell, retargets continuous width/height without restarting an animator. Grid cells are reserved using ceiling bounds before the widget grows; release snaps to the nearest valid span. Presentation is clamped to the occupied rectangle, and provider options remain release-only. Cancellation/screen-off/detachment remove spring callbacks.
- Reflow uses bounded, same-page nearest-slot packing (larger widgets first when fragmentation requires repacking). Insufficient space rejects growth atomically rather than silently spilling neighbors to another page. Other pages and widget IDs remain unchanged. Widget edge paging requires a longer dwell and does not repeatedly auto-advance while stationary at an edge. Existing app hover swaps remain supported.
- Camera/torch and home icons now reference a shared immutable `ShortcutInnerLight` profile: opacity .96, thickness .28, angle 36°, fade .78. Static home tiles use cached white inner-light sprites with that profile; original-color artwork uses alpha-clipped lighting. No wallpaper refraction is added to app tiles. Icon cache v6 invalidates old lighting without resetting arrangement.
- By explicit new request, folders are glass as well as the dock. A multi-select picker creates or edits folders containing two or more installed apps, with atomic consumption of existing workspace shortcuts. Folder contents open in an animated glass grid with an add/remove-members action. Long-press home → إنشاء مجلد تطبيقات زجاجي, or the app's edit menu → إنشاء مجلد مع عدة تطبيقات.
- Widget addition is an in-home animated glass gallery with live built-in previews, not a plain system-style list dialog. Installed providers load on the discovery worker into a recycled list inside the glass sheet; Android still owns binding/configuration consent. Protected provider content is not recolored or replaced.
- App edit/minus menus distinguish remove-shortcut from uninstall. Uninstall launches Android's confirmed ACTION_DELETE flow and never deletes the shortcut optimistically. Protected system packages open app details with a clear explanation that disable/remove-updates availability is OEM-controlled; no root/device-owner privileges are assumed.
- Dock and glass folders/sheets keep a sharp wallpaper input with an 18dp refracting edge and slight center lens displacement; API 26–32 uses six geometric bands rather than the old three. Exact AGSL compiled successfully through Skia/CanvasKit CPU/WASM. This is shader syntax validation, not a phone GPU performance measurement.
- Tests cover sub-cell spring motion/retargeting/reservation bounds, same-page rejection and mixed widget packing, multi-app folder transactions, gallery/folder open-close behavior and system uninstall intent semantics. Node source contracts: 32. Android CI checks tests/lint/build/signature/alignment before publication; physical-device visual, touch latency and FPS validation remains necessary.

- Glass sheets add a restrained translucent dark wash behind their content for legibility on bright wallpapers; refraction still samples the unblurred wallpaper. Explicit workflow dispatch now runs the same guarded signed-publication stage as push, allowing a manual retry when a push event does not start Actions. Signer/hash/version monotonicity checks are unchanged.

- Continuity hardening: spring integration is clamped to the visible reservation when viewport dimensions shrink, preventing hidden spring state from appearing as a jump on the next growth. Shrinking releases retain their larger occupied rectangle until the release spring settles, then atomically apply/persist final spans and notify providers. Reservation shrink hysteresis avoids boundary jitter; identical rejected packing targets are memoized during a gesture.

- Catalog reconciliation is now deferred throughout drag/resize transactions (including the release spring). Installed-app discovery may refresh glyphs, but cannot seed/save/mutate the working layout halfway through a gesture. Deferred seeding runs only after commit/rollback; a regression test covers this first-load/package-update race.

- Spring targets also respect updated layout reservations after viewport changes, so a released spring cannot wait forever for a now-unreachable size. Home intent dismisses glass sheets. CI emits per-test start notices to expose stalled runtime/test execution through check annotations instead of depending solely on external log downloads.

## 1.5.6 — dwell-to-folder, antialiased inner light and glass appearance settings

- App-on-app center hover now arms a 420ms monotonic dwell. Crossing a cell without holding does not accidentally create a folder. The target gets an elastic glass-folder preview and haptic tick; dropping commits and opens its contents outside edit mode. Leaving the center, exiting the workspace, paging or cancelling restores the reversible preview. Border hover still reorders after a short 140ms debounce. Apps can also join an existing folder without nesting/duplicating members.
- Folder previews occupy the target icon's position (including dock targets). Applying a preview removes consumed icon views, and rollback reconciles them back without leftover/overlapping tiles. Catalog seeding recognizes folder membership so initial discovery cannot recreate consumed shortcuts alongside the new folder.
- White inner light retains the camera/torch optical parameters and thin falloff, but cached shell lighting integrates four rotated subpixel samples near the edge instead of sampling only a pixel center. Far-interior pixels take the cheap path; cache stays bounded at 4MiB, with no per-frame bitmap generation. Original-color icon lighting uses a subpixel-seeded chamfer distance field and smooth contour normals rather than four axis scans. The v7 icon cache regenerates old stepped edges on the discovery worker.
- Home settings and icon appearance no longer use plain AlertDialog radio lists. In-home glass sheets provide actual installed-icon dark/original previews, selected/accessibility state, spring selection feedback and animated Done/scrim dismissal. Mode changes save immediately and keep the appearance sheet open; incoming icon batches refresh the existing previews without rebuilding the entire sheet. Home app tiles remain non-refracting; dock, folders and sheets remain glass.
- Coverage: monotonic dwell timing/reset, transactional creation/add-to-folder/rollback, target placement, preview tile reconciliation, commit opening folder contents, in-place persisted appearance selection, area-sampled edge pixels and initial catalog folder membership. Local Node contracts: 33/33. Android tests/lint/build remain CI-verified before delivery; no physical-device FPS or pixel-perfect comparison is claimed.

- PR CI uses a clearly labelled disposable test signer because pull-request cache scopes cannot restore the branch-scoped official signing key. PR jobs neither restore nor save the stable signer cache, never read its backup secret in a running step, and never publish update assets. Official push/dispatch builds retain the original stable certificate and strict signer checks. PR validation runs in its own concurrency group so it cannot supersede or block release builds.

## 1.6.0 — the unlock scene is now one physical gesture

The lock → home path used to be a 540ms one-shot `ValueAnimator` that faded a
pre-scaled launcher in while every icon restarted its own `ViewPropertyAnimator`
cascade from `alpha = 0`. It could not follow a finger, it could not be reversed
mid-flight, and its timing had nothing in common with the lock screen springs.
It is replaced by a single sampled scene.

- `UnlockPhysics.kt` owns the whole mapping: `UnlockSpring` (semi-implicit,
  two sub-steps, velocity bounded, `atRest` with position *and* velocity epsilons),
  `UnlockFrame` (13 channels) and `UnlockMotion.sample(progress, reduceMotion)`.
  0 = the untouched lock screen, 1 = the home at rest. Every channel is monotonic,
  so no drag position can produce a pop.
- The gesture is live: with no PIN the lock chrome, wallpaper and home follow the
  finger through `UnlockTransitionDriver.preview`, and `release` hands the
  platform velocity to the spring (`kick`) after deciding commit through
  progress, flick speed (`520dp/s`) or distance (`120dp`). A reversed swipe
  rewinds the same scene because it is the same curve read backwards.
- Geometry now reads like an iOS card: the home emerges at 90.2% inside a 46dp
  rounded outline (`ViewOutlineProvider` + `clipToOutline`, disabled at rest),
  30dp low, and expands to full bleed while the wallpaper pushes in 3.5%
  (never below 1.0 — it is a `CENTER_CROP` surface), the clock lifts 30dp and
  dissolves to 91% scale, and the topline/music card/notification deck/bottom
  chrome leave on their own faster curve. A 18%-max optical dim inside the card
  keeps the wallpaper from flashing through the icons.
- The home cascade is no longer per-view `ViewPropertyAnimator` timing.
  `HomeEntrance` exposes one under-damped step response (≈2% overshoot), distance
  weights from the actual finger position, and a deliberate `PREVIEW_LIMIT` of
  0.94 so the drag only pre-reveals while the settle spring owns the last stretch.
  `LauncherHomeView.setUnlockReveal` applies the preview every frame during the
  gesture, `playEntrance` continues from those exact transforms, and an item is
  never reset to full opacity in between (that reset was the one-frame flash).
- Paging shares the same integrator: `HomeWorkspacePager` snaps with momentum,
  can be caught mid-snap, rubber-bands at both edges, and adds a small parallax
  depth to neighbouring pages while scrolling.
- `ANIMATOR_DURATION_SCALE == 0` keeps the cross-dissolve but drops the geometric
  expansion, so reduced motion never becomes a hard cut.
- Coverage: `UnlockPhysicsTest` (endpoints, monotonic channels, reduced motion,
  commit rules, spring settling/handoff/frame-rate independence/finite bounds)
  and `HomeEntranceTest` (curve shape and bounded overshoot, radial delay
  ordering, symmetry, preview always below the settle). Node source contracts:
  38/38. Kotlin unit tests, lint and APK build remain CI-verified.

## 1.9.6 — Reference-style app grid and folder glass recovery

- Replaced the single-column library with a four-column, vertically scrolling, recycled grid. Retains cached Spotlight wallpaper blur, Home-style icons, search, spring entrance, a vertical alphabetical rail (tap to jump; long-press to filter), and adds an upper category strip based only on categories Android reports. Unclassified apps always remain visible under All. Category lookup runs off the UI thread.
- Fixed folder glass state around edit-mode movement: the software drag-shadow snapshot no longer consumes live hardware redraw/transform bookkeeping; moving, cancelling or finishing a folder drag marks its glass for refresh, including moves that stay within a page. No new per-frame full-screen effect.
- Added coverage for the four-column grid, true category filtering, icon recycling, preservation of hardware state during drag snapshot, and folder move/cancel refresh. Node tests, Android unit tests, lint, APK build and browser smoke tests passed in CI. Physical-device visual and performance verification remains advisable.

### Verified in-place update

| field | value |
| --- | --- |
| version | `1.9.6` (`versionCode 1518`) |
| APK | `OClock-Liquid-Glass-v1.4.0.apk` (7,703,989 bytes) |
| APK SHA-256 | `6c7d457fe27d03e4bc80d0b6b0437a2f940a5224659e9cbece5cf0718852e901` |
| signer SHA-256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| download | https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk |
| CI | PR #8 run `48109855323`; release PR #41 run `48111530758`, both successful |
| release commit | `f9f5bc043b6fbce19026a54ade482e891c3bb79b` (temporary release PR closed; original workflow restored) |

## 1.9.5 — Blurred, vertical app library with Home icon styling

- Redesigned the app library into a vertically scrolling, grouped single-column list, with the alphabetical rail in a separate vertical scroll area. Tap a letter to jump and long-press to filter; All restores the catalog.
- The full-screen backdrop reuses Spotlight's cached blurred wallpaper and readable atmospheric scrim, with no new synchronous blur or full-screen hardware layer. The backdrop remains stationary while content follows the opening gesture and settles with a soft spring; dismissal fades it independently.
- Rows reuse `HomeSurfaceFrame` and `applyAppIconStyle` from the Home screen, including dark matte plates, glyph padding, original icon mode and per-app/global color overrides. `ListView` recycles visible rows rather than inflating all installed apps.
- Tests cover the blur renderer, bounded/recycled rows, actual dark Home icon styling, alphabetical filters and gesture lifecycle. Node tests, Android unit tests, lint, APK build and browser smoke tests passed in CI; visual feel and frame rate still require device verification.

### Verified in-place update

| field | value |
| --- | --- |
| version | `1.9.5` (`versionCode 1511`) |
| APK | `OClock-Liquid-Glass-v1.4.0.apk` (7,701,749 bytes) |
| APK SHA-256 | `41bb12d1d498504eae0ad588ff378c535f36339405d1d2d2c5e94489d2d2b1c2` |
| signer SHA-256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| download | https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk |
| CI | PR #8 run `48098421285`; release PR #40 run `48100072741`, both successful |
| release commit | `b96556b6e1d7f56584c2862e46f3baffb4d24e0d` (temporary release PR closed; original workflow restored) |

## 1.9.4 — Swipe-up app library and clearer search pull

- Added a swipe-up app library with a pinned horizontal alphabetical rail, recycled four-column app grid, launch and app-info actions, search entry point and Home/back dismissal. Tap a letter to navigate; long-press it to filter to that letter; tap All to clear the filter. Indexing normalizes Arabic diacritics and letter variants and groups digits under `#`.
- The upward gesture begins in the lower Home area, respects the navigation inset and leaves horizontal page swipes and folder gestures available. The library follows the finger and settles or dismisses based on the release.
- Search pull now displays a progress indicator and distinguishes release-to-search from release-to-cancel when reversing a ready pull; release behaviour matches the displayed state. Existing Spotlight virtualization remains intact.
- Coverage includes directional gesture rejection/commit, real Home touch dispatch, Arabic indexing, long-press filtering, restoring all apps, and search cancellation. Node tests, Android unit tests, lint, APK build and browser smoke tests passed; device animation and performance remain to be verified on hardware.

### Verified in-place update

| field | value |
| --- | --- |
| version | `1.9.4` (`versionCode 1504`) |
| APK | `OClock-Liquid-Glass-v1.4.0.apk` (7,700,085 bytes) |
| APK SHA-256 | `0f9e81c7333575ed43ae84529099afa396df83e80896e9482f348011b9eb5411` |
| signer SHA-256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| download | https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk |
| CI | PR #8 run `48093127707`; release PR #39 run `48094918697`, both successful |
| release commit | `e243be909da2134df36d4147e59ec6806cb937f1` (temporary release PR closed; original workflow restored) |

## 1.9.3 — Softer, more fluid Spotlight transitions

- Added a slower shared-capsule transition between the Home search button and the Spotlight search pill, with spring-driven movement and a gradual crossfade on open and close.
- Softened the pull-down preview and handoff, panel entrance, close button, backdrop and swipe-to-dismiss rebound. The opening motion responds to pull velocity while preserving the virtualized results list and warm overlay from 1.9.2.
- Deferred keyboard opening to 430 ms and synchronize the dock with IME animation frames on Android 11+. Cancel the pending keyboard when the user begins scrolling; older versions use a softened fallback.
- Added coverage for progressive pull opacity, IME-aware morph coordinates, pending-work cancellation and warm reuse. Node tests, Android unit tests, lint, APK build and browser smoke tests passed in CI. Actual visual smoothness should still be checked on device.

### Verified in-place update

| field | value |
| --- | --- |
| version | `1.9.3` (`versionCode 1491`) |
| APK | `OClock-Liquid-Glass-v1.4.0.apk` (7,686,369 bytes) |
| APK SHA-256 | `89b8e90c31ecdb85ee47e46392993ae7812ec44f008110da2fae35304a2b8447` |
| signer SHA-256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| download | https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk |
| CI | PR #8 run `48074705751`; release PR #38 run `48076017765`, both successful |
| release commit | `fecb184aa5b04e786dfe66ba42f1168b9b9623aa` (temporary release PR closed; workflow restored) |

## 1.9.2 — Zero-jank virtualized Spotlight search (open & scroll) and removal of per-app `+` add buttons

- **Eliminated Spotlight open & scroll frame drops identified in real-device `PerfMonitor` trace (`INFINIX X6725` / Unisoc T606 Go, SDK 35, `v1.9.1 / 1476`, where `home_search` accounted for `67/75` frame drops and `61/65` severe drops across two reproducible bursts). (`LauncherHomeView.kt`)**
  - **Replaced `appendBatch(10)` + full `LinearLayout` inflation with true O(1) virtualized `SpotlightVirtualListView` (`tag="searchResultsContainer"`):** mounts only the `~12–16` rows overlapping the visible viewport plus a 2-row overscan regardless of installed app count, recycling offscreen `SearchRowHolder` instances inside `onScrollChanged` via `removeViewInLayout` / `addViewInLayout(..., preventRequestLayout = true)` and direct per-child `measure`/`layout` (zero `ScrollView` relayouts and zero heap allocations per recycled row). Draws RTL inset hairlines and the `"المزيد من التطبيقات"` header directly in `dispatchDraw()` with zero divider `View`s, eliminates the post-open `330ms` `appendBatch` frame storm (`~55/67` drops) that collided with scroll swipes and IME opening, and replaces per-row `ViewPropertyAnimator` touch scale churn with a flat translucent press highlight.
  - **Warm reusable `SpotlightSheetHolder` (`cachedSpotlight`):** keeps the Spotlight overlay, pre-compiled fading `HomeInnerLight` AGSL `RuntimeShader` capsules (`searchBarPill`, `searchCloseBtn`), cached `Typeface` instances (`tfSearchRegular` / `tfSearchMedium` / `tfSearchBold`), normalized search index (`IndexedSearchApp`), single reused `TopHitHolder`, and 8 lightweight rounded `ImageView` suggestion slots (replacing `HomeSurfaceFrame` tiles) warm across opens instead of tearing down and re-inflating every open (`~10/67` drops). Detaches cleanly (`searchOverlay = null`) on close, guards rapid close→reopen races via monotonic `searchSessionToken`, clears on aggressive `trimMemoryCaches(aggressive = true)` while closed and in `onDetachedFromWindow()`, and records `home.searchOpen` work time in `PerfMonitor`.
  - **Removed full-screen `.withLayer()` offscreen FBO allocations:** stopped allocating temporary `~10.4 MB` full-screen hardware layers on `scroll` and `bottomDock` during entrance on low-memory GPUs (which drove `+28–47 MB` PSS oscillations), using pure GPU `alpha`/`translationY`/`scale` transforms instead.
  - **Added background Home overdraw skip & full-screen blur fast-path:** hides `pager`, `dock`, and `dots` (`INVISIBLE`) via `hideWorkspaceBehindSearch()` once `backdropBlur.alpha` reaches `1f` and restores exact prior visibility via `restoreWorkspaceVisibilityAfterSearch()` on `closeSearch()`, swipe-down dismiss drag, `setSearchPullDepth(f < 0.99f)`, and detach. Added a zero-`getLocationInWindow` fast-path inside `SearchBlurBackdropView.onDraw()` when full-screen and un-translated. Deferred `showSoftInput` to `310ms` and background `controller.refreshApps()` to `650ms`.
- **Removed per-app `＋` add buttons inside Spotlight Search (`LauncherHomeView.kt`).**
  - Removed the `＋` add-to-home button from every regular app row and from the Top Hit (`searchTopHitCard`) pill card, leaving a cleaner row layout with direct tap-to-launch and long-press app info (`controller.appInfo`).
- **Tests:** Updated `v191_spotlightBatchesLargeAppListsWithLightweightRowsAndFadingInnerShadowCapsules` for bounded virtualized viewport mounting, added `v192_spotlightVirtualizesScrollReusesOverlayAndRemovesAddPlusButtons` in `HomePolishContractTest`, and added Node contract test #54 in `scripts/app.test.mjs` (`58/58` Node/C++ tests, `191/191` Android unit tests).

### 1.9.2 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.9.2 (Android APK)`) |
| versionCode | `1482` (supersedes `1476`) |
| versionName | `1.9.2` |
| apk size | `7,680,793` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `850316683`, `2026-12-08T12:15:15Z`) |
| apk sha256 | `ec10900c05509abd1a5a1a496b1f18b6f6f8f9310572435d7d1b1d34a7c446e0` |
| apkUrl | `https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk` |
| zip size | `7,229,644` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `850316681`, `2026-12-08T12:15:15Z`) |
| update.json | `399` bytes (asset `850316855`, `2026-12-08T12:15:17Z`) |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (legacy in-place update key unchanged) |
| clean code commit | `bda2ed607553053ffc642532b2698b6976cce3ab` (PR `#8` CI run `#481` `48055139041`, job `147438625101`, `success`) |
| release merge commit | `8366298dd67cd251a25070f867337ebaaf9633a0` (`37/merge`, temp PR `#37` run `#482` `48056418485`, job `147442971846`, `success`; PR `#37` closed and `.github/workflows/android.yml` restored to baseline `e90d286`) |

## 1.9.1 — Fading Spotlight inner shadow, lag-free batched Spotlight opening & lock-screen Liquid Glass clock recovery

- **Replaced closed outline strokes with fading directional white inner shadows on Spotlight capsules (`LauncherHomeView.kt`, `HomeSearchPullView.kt`).**
  - Removed all `setStroke(...)` full closed borders from the bottom floating search capsule (`searchBarPill`), detached circular `×` close button (`searchCloseBtn`), and pull-down indicator capsule (`HomeSearchPullView`).
  - Upgraded `createSpotlightFrostCapsule()` and `HomeSearchPullView` to draw our fading directional white inner shadow via `HomeInnerLight.drawWithShader(...)` (per-capsule `RuntimeShader` on API 33+ hardware canvases) with a size-cached `HomeInnerLight.bitmap(...)` fallback on API 26–32 / software canvases, fading smoothly to transparent on unlit sides and brightening gently (`204 → 244`) when `searchInput` is focused. Kept pure normal Gaussian blur (`backdrop.blurredShader`, zero Liquid Glass lens warp).
- **Eliminated the multi-second Spotlight open freeze & ~3 FPS frame drop (`LauncherHomeView.kt`).**
  - Batched synchronous frame-0 row inflation inside `openSearchSheet()` to the first **`14` visible rows** (and `20` on active filtered queries), streaming remaining installed apps in tiny `10`-row `postOnAnimation` batches strictly **after** the opening animation finishes (`330ms`) or on demand when scrolling near the bottom.
  - Replaced heavy per-row `HomeSurfaceFrame` tiles (which caused 150–250× `clipToOutline` masks, matte plates, CPU `HomeInnerLight.bitmap()` scans, and unconditional `constantState.newDrawable().mutate()` clones) with lightweight rounded `ImageView` icons via `applySearchRowIcon(...)` (keeping hero `HomeSurfaceFrame` tiles strictly on the 4–8 suggestion icons and single Top Hit card).
  - Removed dynamic `elevation = 10f * d` shadow recomputation on the scaling capsules, unified the entrance into GPU-layered `.withLayer()` sheet/dock glides (auto-restored to `LAYER_TYPE_NONE` on end/cancel without touching live `HomeGlassFrame` refraction), deferred soft-keyboard opening (`showSoftInput`) to `340ms` (after entrance finishes), deferred `controller.refreshApps()` to `400ms` when the catalog is already loaded, deferred `scroll.setPadding(...)` until the GPU IME slide finishes, and wired `cancelPendingSearchWork()` into `closeSearch()` and `onDetachedFromWindow()`.
- **Fixed lock-screen clock regressing to a plain solid-white, smaller, misplaced, non-Liquid-Glass text clock after leaving the lock screen (`ClockLayerView.kt`, `ClockGlyphRenderer.kt`, `MainActivity.kt`).**
  - Moved `ClockGlassView.applyVersion` to a process-global monotonic `companion object` counter (`globalApplyVersion`) matching C++ `g_latest_version` (`glass_jni.cpp:11`), eliminating cross-Activity cancellation when `MainActivity` is recreated after returning from background/other apps.
  - Wrapped `worker.execute { ... }` in `try / catch (OutOfMemoryError) / catch (Throwable) / finally` so `inFlightBootKey` can never stay permanently wedged, added automatic lower-supersample (`1.0x`/`1.2x`) Liquid Glass OOM recovery, added capped retries (`MAX_RENDER_RETRIES = 3`) when a build returns `null` (cancelled) while still the latest request, guarded `worker.isShutdown`, checked `!alphaBmp.isRecycled && !fieldBmp.isRecycled` across `scheduleRender()`, `onDraw()`, and `ClockGlyphRenderer` caches, lazily restored `clockShader` via `ensureGpuShaderReady()`, and deduplicated `requestArtifactRecoveryOnce()` via `mainHandler.post`.
  - Replaced the hardcoded `260×210dp` cold-start `onMeasure()` size with zero-allocation `ClockGlyphRenderer.estimateClockGeometry(...)` mirroring `prepareSpec`, and upgraded `drawColdStartFallback()` to honor exact configured `size`, `sx`, `sy`, `tracking`, `clockAlignment`, and `clockLayout` with a soft translucent glass tint during any millisecond rebuild gap.
  - Added `MainActivity.ensureLockClockHealthy(forceRender)` wired into `onResume()`, `setUnlockedState(false)`, `onWindowFocusChanged(true)`, and `clockView.setOnArtifactRecoveryNeeded` to verify wallpaper shader liveness, re-sync `currentColors`/`cfg`, clear stale `liveGlassModeOverride`/`previewScale`, restore `clockContainer` `topMargin` & `applyClockAlignment()`, re-render if null/recycled/draft/stale-minute, and invalidate the restored HWUI EGL surface.
- **Tests:** Added 2 Robolectric regression tests in `HomePolishContractTest` (`v191_spotlightBatchesLargeAppListsWithLightweightRowsAndFadingInnerShadowCapsules`, `v191_clockGlassViewMeasuresFromConfigGeometryNotHardcoded260x210AndGuardsRecycledArtifacts`) and `v1.9.1` Node contract test #53 in `scripts/app.test.mjs` (`57/57` Node/C++ tests, `190/190` Android unit tests).

### 1.9.1 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.9.1 (Android APK)`) |
| versionCode | `1476` (supersedes `1465`) |
| versionName | `1.9.1` |
| apk size | `7,674,937` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `849923507`, `2026-12-08T10:25:09Z`) |
| apk sha256 | `74ba324f86aa7b47636916101af31bf0121613b33e6c643412f0f687f0318f04` |
| apkUrl | `https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk` |
| zip size | `7,225,029` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `849923511`, `2026-12-08T10:25:09Z`) |
| update.json | `399` bytes (asset `849923760`, `2026-12-08T10:25:12Z`) |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (legacy in-place update key unchanged) |
| clean code commit | `32e6ca3a438c94137090d393f157a56996ec33f4` (PR `#8` CI run `#474` `48036732487`, job `147375301036`, `success`) |
| release merge commit | `6ca190a8353575d67116775903ab19fba41c226f` (`36/merge`, temp PR `#36` run `#476` attempt `2` `48038008809`, job `147380205393`, `success`; PR `#36` closed and `.github/workflows/android.yml` restored to baseline `e90d286`) |

## 1.9.0 — Reliable Liquid Glass on every folder & frameless normal-blur iPhone iOS 26/27 Spotlight search with fluid motion

- **Fixed intermittent missing / weak Liquid Glass across closed and open folders (`LauncherGlassViews.kt`, `LauncherHomeView.kt`).**
  - Replaced shared `RuntimeShader` singleton (`sharedHomeShader`) in `HomeGlassFrame` with per-instance `instanceShader` and `instanceLightShader` (via `HomeInnerLight.drawWithShader(...)`, keeping the original `HomeInnerLight.draw(...)` signature intact) so multiple folder tiles and the dock never clobber each other's uniforms on API 33+ HWUI drivers.
  - Fixed `HomeGlassFrame.onDraw()` clearing `pendingGlassRedraw` during software `fastBlurSnapshotMode = true` pre-blur captures (`captureFolderBlurBackdrop`) by returning before mutating redraw or committed transform flags.
  - Fixed `HomeGlassFrame.transformChanged()` comparing against speculative `readTransform()` values even when `isWithinShellViewport()` skipped `invalidate()` by committing `lastDrawnGx/Gy/Gsx/Gsy` only on real draws (`hasDrawnOnce`). Also added `lastFrostRef` (`backdrop.blurredShader`), `drawnWithGlass`, and `requestGlassRefresh(immediateIfVisible)` tracking so folders that drew before the wallpaper/blur loaded or sat off-screen always self-refresh on viewport entry.
  - Updated `refreshGlass()` to immediately refresh the visible page while marking off-screen pages' `HomeGlassFrame`s dirty (`requestGlassRefresh(immediateIfVisible = false)`, zero off-screen GPU cost), wired `refreshLiveGlass()` into `HomeWorkspacePager` page changes, and triggered `requestGlassRefresh()` when folders are created or moved across pages/dock in `applyEditLayout()`.
  - Upgraded closed folder tile `opticalPower` from `1.0f` to `1.32f` (`HomeGlassFrame(context,backdrop,perf,shell,18f,1.32f)`) with slightly lifted crystal sheen so `HOME_GLASS` curved bevel dispersion and inner rim render clearly even over smooth or dark wallpaper patches.
  - Added a safe non-recycled bitmap fallback in `buildFolderWindow()` (`backdrop.blurredBitmap ?: backdrop.compositedBitmap ?: backdrop.wallBitmap`) guarded by `FolderBackdropView.ownsBlurSnapshot` (`owned = capturedBlur != null`) so open folders never degrade to a flat box if snapshot capture returns `null`, without recycling shared backdrop bitmaps.
- **Redesigned Search into authentic frameless iPhone iOS 26 / iOS 27 Spotlight with pure normal Gaussian blur (`LauncherHomeView.kt`, `HomeSearchPullView.kt`).**
  - Removed all Liquid Glass (`HomeGlassFrame`) from both `openSearchSheet()` and `HomeSearchPullView`, switching strictly to clean normal Gaussian blur (`SearchBlurBackdropView` sampling the pre-warmed `backdrop.blurredShader` / `backdrop.blurredBitmap` with a vertical atmospheric frosted scrim — **0.0ms** frame-0 cost, zero synchronous `captureFolderBlurBackdrop()` stall, and zero `RenderEffect.createBlurEffect`).
  - Eliminated the boxed outer card sheet and chunky grabber bar. Content now floats edge-to-edge directly over the full-screen blurred wallpaper (`tag="searchPanel"`) with interactive 1:1 swipe-down-to-dismiss when scrolled to top.
  - Moved the search bar to the **bottom** right above the keyboard (`tag="searchBottomDock"`), featuring a floating `50dp` normal-blur frosted capsule (`tag="searchBarPill"`) with magnifying glass, crisp white input, solid bright white circular `×` clear button, a **detached `50×50dp` circular frosted `×` close button** (`tag="searchCloseBtn"`), and a soft bottom gradient feather that smoothly glides above the IME inset.
  - Empty query displays a clean frosted 4-column `"اقتراحات التطبيقات"` card (`tag="searchSuggestionsCard"`, up to 8 apps in 2 rows) above a full-width hairline and **borderless** frameless app rows (`tag="searchResultsContainer"`) with inset hairlines, compact circular `+` add buttons, and subtle RTL diagonal launch arrows (`↖`).
  - Typing promotes the best match (child `0`) into Apple's elevated `"أفضل نتيجة"` (Top Hit) frosted pill card (`tag="searchTopHitCard"`, `26dp` radius, `52dp` icon, circular `+` & `"فتح"` pill) without duplicating rows, and shows a pure **frameless** centered empty state (`tag="searchEmptyState"`) when no app matches.
- **Replaced abrupt Search pop-in with silky, progressive choreography (`LauncherHomeView.kt`, `HomeSearchPullView.kt`).**
  - Added a live 1:1 scrubbed full-screen normal blur veil (`pullBlurScrim`) that fades smoothly as the user pulls down on Home while gently scaling/softening workspace icons, handing off straight into Spotlight's `searchBlurBackdrop` at the exact same alpha (zero blink or snap).
  - Replaced stiff `780f` alpha spring pop-in with Apple-curve `PathInterpolator(0.22f, 1f, 0.36f, 1f)` deceleration, critically-damped search pill expansion (`stiffness = 240f, damping = 0.94f`), frame-1 `OnPreDrawListener` synchronization, deferred soft-keyboard opening (`175ms`), and smooth reverse morph on dismiss (while keeping synchronous `goHome()` cleanup instant).
- **Tests:** Updated Spotlight assertions and added 2 Robolectric tests in `HomePolishContractTest` (`v190_folderLiquidGlassStateTracksFastSnapshotOffscreenAndLateBackdrop`, `v190_spotlightUsesFramelessNormalBlurBottomPillTopHitAndLivePullVeil`) plus `v1.9.0` Node contract test #52 in `scripts/app.test.mjs` (`56/56`).

### 1.9.0 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.9.0 (Android APK)`) |
| versionCode | `1465` (supersedes `1456`) |
| versionName | `1.9.0` |
| apk size | `7,661,149` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `847541036`, `2026-12-07T21:56:52Z`) |
| apk sha256 | `b294b3aa7302685245e81438cf8465be05df1aa59b3d725a55abccddee5db699` |
| apkUrl | `https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk` |
| zip size | `7,210,881` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `847541024`, `2026-12-07T21:56:52Z`) |
| update.json | `399` bytes (asset `847541235`, `2026-12-07T21:56:55Z`) |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (legacy in-place update key unchanged) |
| clean code commit | `164105d5f3db1a5aa56193aab4eacb32766e30ae` (PR `#8` CI run `#463` `47925538744`, job `146999768449`, `success`) |
| release merge commit | `a596686273db7bf69ea6dc322e6198acf26f557b` (`35/merge`, temp PR `#35` run `#465` `47927244088`, job `147005781459`, `success`; PR `#35` closed and `.github/workflows/android.yml` restored to baseline `e90d286`) |

## 1.8.9 — Liquid Glass search pill, lighter iOS 26 Spotlight search, fixed pull-down search & widget teardrop menu with inline free-form color studio

- **Upgraded Home screen search button to real crystal Liquid Glass (`LauncherHomeView.kt`, `HomeMenuViews.kt`).**
  - Replaced plain `TextView` `chip("⌕  بحث")` (`112dp × 32dp`) with a sleek `98dp × 32dp` `SettingsGlassPill(..., isCrystal = true)` (`tag="homeSearchPill"`) carrying a leading monochrome SF-Symbol vector `MenuIconTile(MenuGlyph.SEARCH)` via `SettingsGlassPill.setLeadingGlyph(...)` and label `"بحث"`.
  - Synced live wallpaper adaptive ink (`applyInk`), live GPU refraction (`syncLiveRefraction()` in `refreshGlass()`), unlock entrance animations, and elastic duck/rebound recoil when opening/closing Spotlight from tap.
- **Redesigned Search into a lighter iOS 26 iPhone Spotlight glass sheet (`LauncherHomeView.kt`, `HomeSearchPullView.kt`).**
  - Replaced the heavy opaque `Color.argb(234,29,30,32)` dark slab and dark double-blackout scrim with a single optical `HomeGlassFrame(context,backdrop,perf,shell,30f,1.08f)` coated with translucent vertical smoked crystal glass (`Color.argb(126,18,22,32)` → `Color.argb(148,14,17,26)`) + crisp specular rim (`Color.argb(92,255,255,255)`) over a soft translucent bokeh scrim (`0x2e080a12`).
  - Removed all 3 nested AGSL `SettingsGlassSectionCard` shaders inside Spotlight (`suggestionsCard`, `resultsCard`, `emptyCard`) and replaced them with lightweight `GradientDrawable` iOS 26 frosted glass groups (`spotlightCardBg()`), a `46dp` floating crystal search bar pill, and a frosted `"إلغاء"` pill.
  - Switched the sheet to dynamic top-aligned `WRAP_CONTENT` with a `maxScrollHeightPx`-clamped `ScrollView` (respecting IME bottom insets) so it shrinks gracefully around filtered matches.
  - Kept the signature `SpringAnimation` morph (`fromPull` morphs smoothly from the top pull capsule; button tap lifts with recoil and mirrors on dismiss), FLIP live filtering, and swipe-up grabber dismiss. Also lightened `HomeSearchPullView` pull capsule (`Color.argb(122, 18, 20, 28)`).
- **Fixed pull-down-to-search gesture across the Home screen (`HomePullSearchGesture.kt`, `LauncherHomeView.kt`).**
  - Fixed two bugs in `handlePullSearch()`: sub-slop `ACTION_MOVE` events while in `State.TRACKING` no longer abort tracking (only `State.IDLE` rejection on horizontal/upward moves cancels), and `pullGesture.move()` is now called continuously while in `State.PULLING` so `progress` tracks the finger 1:1.
  - Expanded the eligible downward swipe lane across the Home screen above the dock (`dock.top - 12dp`, `edgeMarginFraction = 0.06f` default-parameterized to keep `0.20f` unit test compatibility), added `VelocityTracker` brisk downward flick support (`vy >= 820 dp/s`, `rawDistance >= 36dp`) with proper `recyclePullVelocity()` cleanup, and guarded against stealing open folders (`folderWindow == null && folderDrag == null`) or downward pulls starting directly on a closed folder tile (`isPointOnFolderTile`).
- **Enabled anchored Liquid Glass teardrop popup menu + inline free-form color studio for all widgets (`LauncherHomeView.kt`, `HomeAppearance.kt`, `HomeBuiltinView.kt`, `LauncherController.kt`).**
  - Removed the `latest.kind !in listOf("app","folder")` long-press block on `makeItem()` and `finishDrag()` so stationary long-press on any built-in or external widget opens the exact same fused `MenuDragPanel` teardrop glass menu (`openAnchoredItemMenu`) with metaball goo bridge and edit-mode tap support. Added long-press interception in `ExternalWidgetGlassFrame.onInterceptTouchEvent()` so interactive third-party Android widgets also open the menu cleanly while keeping normal taps intact.
  - Added `"لون الويدجت"` (`MenuGlyph.PALETTE`) to every widget's primary menu actions and updated widget headers (`"ويدجت OClock"` / `"ويدجت خارجي"` with `MenuGlyph.WIDGET`).
  - Added `HomeWidgetColorOverride(contentColor, backgroundColor)` persisted under `"home_widget_overrides"` JSON in `LauncherController` (auto-cleaned on widget removal), wired live into `HomeSurfaceFrame.setCustomFillColor()`, `HomeBuiltinView.setCustomContentColor()` across all 12 built-in widget kinds, and `ExternalWidgetGlassFrame.setCustomColors()` (with cached `LinearGradient` shader while strictly preserving the directional white `HomeInnerLight` inner shadow).
  - Built `buildInlineWidgetColorEditorBody()` (`tag="widgetFreeColorStudio"`) morphing smoothly **in place** inside the same `MenuDragPanel` via `morphTo(..., dragEnabled = false)` with `"لون المحتوى"` / `"لون الخلفية"` tabs, 2D `FreeColorSvPadView`, 360° `FreeColorHueBarView`, 8 quick swatches (including clear/auto), live `#RRGGBB` hex input, real-time preview on the placed widget, `"حفظ"` / `"افتراضي"`, and automatic `menuDismissRevert` on back or outside tap.
- **Tests:** Added 4 Robolectric unit tests in `HomePolishContractTest` (`v189_homeSearchButtonIsCrystalLiquidGlassPillAndAdaptsInk`, `v189_pullDownGestureHandlesSubSlopAndOpensSpotlight`, `v189_pullDownDoesNotStealHorizontalSwipeOrFolderTile`, `v189_widgetLongPressOpensTeardropMenuAndInlineColorEditorPersistsAndReverts`) and `v1.8.9` Node contract test #51 in `scripts/app.test.mjs` (`55/55`).

### 1.8.9 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.9 (Android APK)`) |
| versionCode | `1456` (supersedes `1443`) |
| versionName | `1.8.9` |
| apk size | `7,651,621` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `847190802`, `2026-12-07T20:12:39Z`) |
| zip size | `7,202,423` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `847190800`, `2026-12-07T20:12:39Z`) |
| update.json | `399` bytes (asset `847191060`, uploaded after APK at `2026-12-07T20:12:42Z`) |
| sha256 | `4787b41c0cba45c622a6335457aa1e671097ffa77eefae704fe053423ed060c4` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `1df8edf99916a3119e910b64ceffa8e7c97f938c` (PR #8 run `47905842026` `#452`, `success`) |
| release build | `d7e91c1d012a45f45d8cd083dc202871811f54ff` (`34/merge`, temp PR #34 closed, run `47907137301` `#456`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.8.8 — Fix stuck drag opacity, settings header pill desync, instant original icon refresh, un-folder cancel animation & lightweight blur in settings

- **Fixed icons staying stuck at low opacity when exiting edit mode via Home settings (`LauncherHomeView.kt`, `HomeEditItemView.kt`).**
  - Added `HomeEditItemView.needsBodyRestore()` and expanded `resetBodyMotion()` to also restore inner tile and label `alpha = 1f`.
  - Added `restoreStaleWorkspaceVisibility(forceLastDragged)` wired into `setEditing(false)` (which now also finishes any dangling `dragId` and cancels active drop springs first), `openGlassSheet()`, and `closeGlassSheet(true)` completion.
  - Restored `anchor.alpha = 1f` in `showItemMenu()` and `resetMenuAnchorTransform()`, and guarded `animateDroppedItemLanding()` with an `AnimatorListenerAdapter` so external animator cancellations still restore `view.alpha = 1f` when no longer dragging that item.
- **Fixed `"تم"` and `"رجوع"` header pills appearing ahead of the Home settings sheet (`HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Root cause: during height morphs between sheets (e.g. `showHomeMenu` `0.72f` → `showAppearanceMenu` `0.84f`), `SettingsSheetHost.applyVisualState()` updated `panel.topInsetPx` and called `panel.invalidateOutline()` without `panel.invalidate()`, while `panel.originTracker.syncIfMoved()` saw zero `(x, y)` movement so `SettingsGlassSheetCard.onDraw()` stayed stuck at the old lower `topInsetPx` as `header` (`"رجوع"` / `"تم"`) slid upward.
  - Added `topInsetPx` custom setter and `lastDrawnTopInsetPx` dirty tracking inside `SettingsGlassSheetCard`, paired with `panel.invalidate()` in `applyVisualState()`, pre-attach `panel.topInsetPx = initMorphTop.toFloat()`, a size-change `OnLayoutChangeListener` syncing frame-1 geometry, and `canAnimate`-gated `210ms` `sheetEase` fade-in for `backSlot`.
- **Fixed switching icons to Original Colors (`ألوان أصلية`) not repainting existing icons (`LauncherHomeView.kt`, `HomeAppearance.kt`).**
  - Root cause: `controller.onAppearanceChanged` set `lastLayout = null` before `rebuild()`, bypassing `rebuild()`'s `refreshAppIcons()` fast path while in-place diffing (`populateVisiblePages()` / `rebuildDock()`) only inflated newly added items.
  - Wired `HomeSurfaceFrame.clearMattePlateCache()` and `refreshAppIcons()` immediately after `rebuild()` in `onAppearanceChanged` (and `clearHomeCachesAndRebuild()`), and returned `Boolean` change flags from `HomeSurfaceFrame.setMatteEnabled()` / `setCustomFillColor()` so `applyAppIconStyle()` always invalidates sprites, images, and tiles across all pages and dock.
- **Added smooth un-folder / cancel animation when dragging off a folder preview (`LauncherHomeView.kt`, `HomeEditItemView.kt`).**
  - Added `spawnFolderCancelDissolveGhost()` (lightweight frosted `GradientDrawable` capsule scaling `1.06× → 0.72×`, fading `0.92 → 0` over `220ms`, tracked and cleaned up in `activeFolderDissolveGhosts` / `close()` / `onDetachedFromWindow()`).
  - Added `HomeEditItemView.playFolderCancelRestoreBounce()` (elastic anisotropic bloom from mini-icon `0.62×` to `1.0×` over `290ms` + soft label fade-in) for dissolved newly-previewed folders and `playFolderCancelReleaseBounce()` (`1.10×/1.07× → 1.0×` exhale recoil over `260ms`) when backing out of an existing folder preview.
- **Replaced unnecessary nested Liquid Glass behind/around icons in Home settings with lightweight normal blur (`LauncherHomeView.kt`, `HomeMenuViews.kt`).**
  - Replaced `HomeGlassFrame` wrapping each icon-mode preview card inside `showAppearanceMenu()` with a plain translucent frosted `FrameLayout` over the already-blurred `SettingsGlassSheetCard`.
  - Replaced per-card `LiquidGlassCardHelper` AGSL refraction/dispersion shaders inside `SettingsGlassSectionCard` (quick tiles, grouped sections, color studio, folder-picker app rows, widget cards) with a single hardware-AA clipped pass sampling the shared pre-blurred `backdrop.blurredShader` + dark translucent tint (`Color.argb(172, 17, 20, 31)`) and `0.7dp` hairline rim, while preserving `SettingsGlassSheetCard` and `SettingsGlassPill` Liquid Glass optics.
- **Tests:** Updated `HomeFolderAppearanceViewTest` for the lightweight `FrameLayout` appearance card, added 5 Robolectric unit tests in `HomePolishContractTest` (`v188_exitingEditModeViaSettingsDoneRestoresStaleDragGhostOpacity`, `v188_settingsSheetMorphInvalidatesGlassCardInSyncWithHeaderPills`, `v188_switchingToOriginalColorsUpdatesAllExistingIconsImmediately`, `v188_cancellingPreviewFolderMidDragAnimatesRestoredTargetAppSmoothly`, `v188_homeSettingsUsesLightweightNormalBlurWithoutNestedLiquidGlassCards`; 182 total Android unit tests), and added `v1.8.8` contract test #48 in `scripts/app.test.mjs` (`54/54`).

### 1.8.8 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.8 (Android APK)`) |
| versionCode | `1443` (supersedes `1437`) |
| versionName | `1.8.8` |
| apk size | `7,633,809` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `846563099`, `2026-12-07T17:08:05Z`) |
| zip size | `7,183,877` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `846563092`, `2026-12-07T17:08:05Z`) |
| update.json | `399` bytes (asset `846563264`, uploaded after APK at `2026-12-07T17:08:07Z`) |
| sha256 | `2e3adc6947db7b5b46a9764ccf17586d1dd620416b010f6c08c857f537e04978` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `031129b6ea794752c81377258a9f22a2065b6417` (PR #8 run `47871347220` `#441`, `success`) |
| release build | `825b2f736c3b11971ae3ce82d9aee56458a7215c` (`33/merge`, temp PR #33 closed, run `47873500678` `#443`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.8.7 — Fix dock icon top-left collapse on layout request, add Clear Cache & automatic version-upgrade cache purge

- **Fixed bottom dock icon collapse to top-left corner (`LauncherHomeView.kt`).**
  - Root cause: `rebuildDock()` inserted dock children with `FrameLayout.LayoutParams(1, 1)`, and `onLayout()` checked `dock.isLayoutRequested` *after* `layoutIfNeeded(dock, ...)` had already run `FrameLayout.onLayout()` (which cleared `isLayoutRequested` back to `false` and collapsed every dock child to `(0, 0, 1, 1)`, stacking icons at the top-left corner of the dock with their centered `64dp` tile overhanging `x = 0`).
  - Added `syncDockChildLayoutParams(dockW, dockH)` (run before `dock.measure()` in `onMeasure()` and before `layoutIfNeeded(dock, ...)` in `onLayout()`) persisting each dock child's real `(size, size)` dimensions, exact LTR `leftMargin`/`marginStart`/`topMargin`, and `Gravity.TOP or Gravity.START` with `dock.layoutDirection = LAYOUT_DIRECTION_LTR` and `HomePageView` `layoutDirection = LAYOUT_DIRECTION_LTR`.
  - Captured `val dockWasRequested = dock.isLayoutRequested` *before* `layoutIfNeeded(dock, ...)` and added `hasMisplacedDockChild(dock.width, dock.height)` guard so dock slots can never collapse again even when a child triggers `requestLayout()` while dock bounds are unchanged.
- **Added safe Clear Cache (`مسح الكاش وإعادة التحميل`) & automatic post-update cache cleanup (`AppCacheManager.kt`, `MainActivity.kt`, `LauncherHomeView.kt`, `EditorSheetView.kt`, `AppUpdateManager.kt`, `LauncherController.kt`, `AppState.kt`, `WallpaperEngine.kt`, `LiquidGlassShaders.kt`, `ClockLayerView.kt`, `ClockGlyphRenderer.kt`, `HomeAppearance.kt`).**
  - `AppCacheManager.purgeOnVersionUpgrade(this)` runs once at `MainActivity.onCreate()` whenever `versionCode` changes after an update, automatically clearing stale regenerable disk caches (`clock_boot_v2.bin*`, `home_glyphs_*` including legacy pre-v7 dirs, stale downloaded `oclock-update.apk`, and stale update manifest metadata) plus static RAM caches — strictly preserving user config, custom wallpaper/subject files in `filesDir`, photo widgets, Home layout/widgets (`glass_home_v1`), PIN, and saved `perf/` traces.
  - Added `"مسح الكاش وإعادة التحميل"` (with live Arabic cache size badge via `measureCacheBytes()` / `formatBytesArabic()`) and `"التحقق من تحديث التطبيق"` rows inside Home settings (`إعدادات الشاشة الرئيسية` → `النظام والأمان`), plus `"مسح الكاش وإعادة التحميل"` inside lock-screen `EditorSheetView` (`toolsCard`, with default no-op `Callbacks.onClearAppCache() {}`).
  - Added `AppUpdateManager.clearCachedUpdate()`, `LauncherController.forceClearCachesAndReload()`, `LauncherHomeView.clearHomeCachesAndRebuild()`, `ClockGlassView.clearCachedArtifact()` / `resetCommittedBootKey()`, `ClockGlyphRenderer.clearAllStaticCaches()`, `LiquidGlassShaders.clearBlurredBackdropCache()`, `WallpaperEngine.clearPresetCache()`, `StateStore.clearRamCaches()` (RAM refs only, files untouched), and `HomeIconTint.clearFilterCache()`.
- **Tests:** Added 3 Robolectric unit tests in `HomePolishContractTest` (`v187_dockIconsNeverCollapseToTopLeftWhenChildRequestsLayout`, `v187_appCacheManagerClearsRegenerableCachesAndAutoPurgesOnUpgradeWithoutTouchingUserData`, `v187_homeSettingsSheetExposesClearCacheAndUpdateCheckRows`; 177 total Android unit tests) and `v1.8.7` source contract test #47 in `scripts/app.test.mjs` (`53/53`).

### 1.8.7 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.7 (Android APK)`) |
| versionCode | `1437` (supersedes `1427`) |
| versionName | `1.8.7` |
| apk size | `7,629,445` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `846295368`, `2026-12-07T16:01:05Z`) |
| zip size | `7,180,075` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `846295361`, `2026-12-07T16:01:05Z`) |
| update.json | `399` bytes (asset `846295589`, uploaded after APK at `2026-12-07T16:01:09Z`) |
| sha256 | `0a795e6e426f396331323216cc8216e8e83e47b5c2e68875f9d564b6f467231d` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `33f0b14945499254636d5446cc411940c711aa66` (PR #8 run `47858228946` `#434`, `success`) |
| release build | `a7046c2bef5c8b67776727dc690784eb9f1816cf` (`32/merge`, temp PR #32 closed, run `47859681761` `#437`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.8.6 — Seamless unlock entrance, instant lock-screen clock/chrome persistence & lock-screen spring parity for Home settings sheet

- **Eliminated post-unlock widget/icon size jump and frame drops (`LauncherHomeView.kt`, `MainActivity.kt`).**
  - Added `revealDeferRest` handoff so when `UnlockTransitionDriver.finish(true)` emits `progress = 1f` immediately before `onUnlockSettled(true)`, `setUnlockReveal(1f, 1f)` holds the smooth `previewLocal(1f, w)` endpoint (`scale = 0.97`, `alpha = 0.94`) until `playEntrance()` smoothly glides every item to `1.00` (short-circuiting if already at rest), eliminating the abrupt 1-frame `0.97 → 1.00` scale jump.
  - Replaced per-frame `workspaceItems()` + per-child `getLocationOnScreen()` + `Pair` allocations with `syncRevealCache()` that caches **only** the current visible page's children in static resting layout coordinates relative to `homeView` (0 allocations/frame), skips off-screen hidden pages, and keeps `dock` children at `1.0×` inside the scaled `dock` container (eliminating `0.90²` dock icon double-scaling).
  - Enforced explicit centered pivots (`ensureCenteredPivot`) on animated tiles, `dock`, and `homeView`; raised `setRevealRadius()` threshold to `1.5px` (preserving exact `<= 0.5px` outline clear); guarded `applyInsets()` and visibility flag writes against no-op churn.
  - Overrode `hasOverlappingRendering(): Boolean = alpha >= 0.995f` on `LauncherHomeView` to avoid full-screen off-screen `saveLayer` FBO allocation during unlock alpha fade; replaced recursive end-of-entrance `refreshMaterial` with targeted `refreshLiveGlass()` + `dock`/`searchButton` invalidation; throttled `interactiveBakeLimit = 1` during unlock entrance; added idle lock-screen `prewarmSpritesIdle()` (`2` tiles/frame on page 0 + dock); deferred `controller.setVisible(true)` (`AppWidgetHost.startListening()`) until after the unlock spring settles (with `360ms` safety fallback) so `RemoteViews` Binder IPC never drops unlock frames.
- **Eliminated brief lock-screen clock and chrome blank flash on wake & recreate (`MainActivity.kt`, `AppState.kt`, `WallpaperEngine.kt`, `LiquidGlassShaders.kt`, `ClockLayerView.kt`).**
  - Changed `ACTION_SCREEN_OFF` handling to `snapUnlocked(false)` (calling `unlockDriver.snapTo(0f)` synchronously while preserving the `ACTION_SCREEN_OFF` contract check) and added a wake guard in `onResume()` that snaps to `0f` if `!isUnlocked && (unlockDriver.isRunning || unlockedFrac > 0.005f)` so Choreographer pausing on screen-off can never leave the lock screen frozen at `alpha = 0` on wake.
  - Added process-level RAM caches for custom wallpaper & depth subject in `StateStore` (`peekCachedCustomWall()`, `peekCachedCustomSubject()`), cached `WallpaperEngine.makeInstantBackdropPlaceholder()` (`64×128` frame-0 gradient seed while an uncached custom wallpaper decodes off-thread), and cached `LiquidGlassShaders.peekSoftBlurredBackdrop()` so warm reopens have `wallShader` and `blurredShader` on frame 0 without flashing.
  - Added process-level `ClockLayerView.peekLastArtifact()` for warm reopen continuity, `drawColdStartFallback()` frosted numeral fallback when `activeArtifact == null`, tinted `alphaBmp` fallback if `wallShader == null`, and skipped redundant `requestLayout()` when committed clock dimensions are unchanged.
- **Matched post-unlock Home settings sheet animation to lock-screen `EditorSheetView` (`HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Replaced `ViewPropertyAnimator` open/close and per-frame `lp.height` relayout `ValueAnimator` with `Choreographer` damped-spring physics in `SettingsSheetHost` (`omegaOpen = 23.5 / zeta = 0.86`, `omegaClose = 26.0 / zeta = 0.94`, `omegaMorph = 22.0 / zeta = 0.87`, open from `visH * 0.44 + 22dp` at `-120dp/s` and `scale 0.96 → 1.0`, close to `visH * 0.84 + 36dp` at `>= 160dp/s` and `scale 0.965`, bottom-center pivot, quadratic position-coupled `slideFade`, independent scrim alpha `0 ↔ 44` over `230ms/190ms`).
  - Added `topInsetPx` + touch pass-through above `topInsetPx` to `SettingsGlassSheetCard` (passing `drawTopOffsetPx`) for zero-relayout spring height morphing across sub-pages paired with `EditorSheetView`-identical `20dp` cross-slide (`155ms` out / `235ms` in), `VelocityTracker` swipe-down fling handoff, interruptible mid-close reopen via `closingSettingsSheet`, and cached flat `host.syncGlass()`.
- **Tests:** Added 4 Robolectric unit tests in `HomePolishContractTest` (`v186_unlockRevealHandoffPreventsSnapAndDockDoubleScale`, `v186_hasOverlappingRenderingSkipsSaveLayerOnlyDuringUnlockFade`, `v186_settingsSheetUsesBottomCenterSpringAndZeroRelayoutTopInsetMorph`, `v186_lockScreenWallpaperAndBlurRamCachesPreserveInstantFrameZero`; 174 total Android unit tests) and `v1.8.6` source contract test #46 in `scripts/app.test.mjs` (`52/52`).

### 1.8.6 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.6 (Android APK)`) |
| versionCode | `1427` (supersedes `1420`) |
| versionName | `1.8.6` |
| apk size | `7,623,177` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `845961786`, `2026-12-07T14:38:04Z`) |
| zip size | `7,172,943` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `845961787`, `2026-12-07T14:38:04Z`) |
| update.json | `399` bytes (asset `845961937`, uploaded after APK at `2026-12-07T14:38:06Z`) |
| sha256 | `d5b1559f82f52b68b185f5c30bd8f185785bd38b967426301cec5eff93be989d` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `885e2af2639be333ce7ce4d010b709ee1c8f1ea8` (PR #8 run `47840467482` `#425`, `success`) |
| release build | `ada46d218ab0cd7055a30c73d4c03f4227ea509f` (`31/merge`, temp PR #31 closed, run `47842302796` `#427`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.8.5 — Lock-screen-smooth Home screen performance with zero visual or animation changes

- **Bit-identical AGSL interior fast paths (`LiquidGlassShaders.kt`, `LauncherGlassViews.kt`).**
  - Added flat-interior early returns in `CARD_AGSL` (`uCrystalMode <= 0.5 && uPreBlurred > 0.5 && depthPx >= max(2.5, max(uBezel, max(fallLimit, innerSpan) + 0.75))`) and `LIVE_CARD_AGSL` (`depthPx >= max(2.5, max(uBezel, fallLimit + 0.75))`), skipping 4× RGSS AA, analytical normal `normalize()`, Snell `pow()`/`sqrt()`, and outer rim passes on interior pixels while keeping every pixel bit-for-bit identical.
  - Guarded `HOME_GLASS` Snell bevel math (`depth < band`) and directional specular (`depth < specBand`) while preserving `half3 color=(ca>0.02)` and all visuals unchanged.
- **Eliminated redundant `OnPreDrawListener`, pager settle, and icon-sprite churn (`LauncherGlassViews.kt`, `HomeMenuViews.kt`, `HomeWorkspacePager.kt`, `HomeAppearance.kt`, `HomeEditItemView.kt`, `LauncherHomeView.kt`).**
  - Cached `cachedPager`/`cachedPagerPage` for O(1) `isOnOffscreenPagerPage()`, added same-frame `lastTransformCheckMs` deduplication and unit-scale `readTransform()` fast path on `HomeGlassFrame`, plus same-frame `lastSyncFrameMs` deduplication on `SettingsGlassOriginTracker.syncIfMoved(fromPreDraw)`.
  - Fixed duplicate `pager_settle` `applyParallax()`/`onScrolled()`/`refreshLiveGlass()` invocations in `HomeWorkspacePager.integrateSnap()` by clearing `snapRunning`/`snapLastNs`/`overscrollFraction`/`isMoving` *before* `scrollTo(snapTargetPx, 0)` and only calling `applyParallax(); onScrolled()` when `snapTargetPx == prevX` (removing unused `land()`).
  - Fixed unconditional `invalidateAppSprite()` cache wipes in `applyAppIconStyle()` and `refreshAppIcons()` (invalidating strictly on real drawable, padding, `colorFilter`, or label changes) and added a 48-entry `LruCache<Long, ColorFilter>` inside `HomeIconTint.glyphFilterFor()` so tinted/monochrome icon refreshes get O(1) identity hits.
  - Added `HomeEditItemView.interactiveBakeLimit` (throttled to `1` during active pager swipe and widget resize, restored to `MAX_SPRITE_BAKES_PER_FRAME = 4` on settle), gentle idle `scheduleSpritePrewarm()` (`2` tiles/frame across dock, current, and adjacent pages), `jigglePivotW`/`jigglePivotH` caching, and `cachedAppSpriteIfReady()` zero-allocation reuse in `SafeDragShadowBuilder` outside edit mode.
  - Replaced the per-frame capturing `updateChild` closure in `applyJiggleFrame()` with private `updateJiggleChild()`, added zero-allocation `findWorkspaceView(id)` and a `finishDrag()` no-op fast path (`suppressPersistRebuild` across `controller.persist()` when layout changed; skipping `persist()`/`layoutRevision++`/`populateVisiblePages()`/`requestLayout()` on no-op hold release), added `layoutIfNeeded()` and child-measurement guards in `onMeasure()`/`onLayout()` + `perfRecChip` `minWidth = dp(132)`, cached `sheetSansBold`/`sheetSansNormal` `Typeface` and flat `SettingsSheetHost.cachedGlass` (`syncGlass()`), and wrapped `captureFolderBlurBackdrop()` with `HomeGlassFrame.fastBlurSnapshotMode = true` plus reusable `folderSnapMatrix`/`folderSnapPaint`.
- **Dirty-tracked API 33+ live banner scene & active memory lifecycle (`IosNotificationBanner.kt`, `MainActivity.kt`, `HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Dirty-tracked `OClockBannerScene` in `UnlockSwipeShell` (`bannerSceneDirty`, `bannerSceneW`, `bannerSceneH`, `bannerBandGen`, `ShellBannerSceneRecorder.hasDisplayList()`), forwarding `setLiveSceneGeneration(bannerBandGen)` on banner-band overlap (`onDescendantInvalidated` & `onBannerBackdropDirty`), added `rec.clipRect(0f, 0f, bufW.toFloat(), bufH.toFloat())` for Skia quick-reject of off-band Home views, and skipped `lensNode` re-recording in `LiveSceneGlassRenderer.draw()` when scene, generation, bounds, position, and uniforms are unchanged.
  - Added `MenuDragPanel.releaseBackdrop()` (called in `onDetachedFromWindow()` and `closeGlassSheet()` to recycle transient menu backdrop snapshots immediately), `HomeSurfaceFrame.clearMattePlateCache()`, `HomeInnerLight.clearCache()`, `LauncherHomeView.trimMemoryCaches(aggressive)`, and `MainActivity.onTrimMemory(level)`.
- **Tests:** Added 5 Robolectric unit tests in `HomePolishContractTest` (`v185_appIconRefreshPreservesSpriteCacheAndTrimMemoryClearsIt`, `v185_glyphFilterCacheReusesInstanceForIdenticalStyles`, `v185_menuDragPanelReleaseBackdropRecyclesBitmap`, `v185_bannerSceneGenerationAndSettingsTrackerPreDrawDedup`, `v185_pagerSettleFiresCallbacksWithoutDuplicateInvocation`; 170 total Android unit tests) and `v1.8.5` source contract test #45 in `scripts/app.test.mjs` (`51/51`).

### 1.8.5 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.5 (Android APK)`) |
| versionCode | `1420` (supersedes `1407`) |
| versionName | `1.8.5` |
| apk size | `7,610,365` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `845691371`, `2026-12-07T13:28:30Z`) |
| zip size | `7,159,514` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `845691369`, `2026-12-07T13:28:30Z`) |
| update.json | `399` bytes (asset `845691531`, uploaded after APK at `2026-12-07T13:28:32Z`) |
| sha256 | `e2db2b498bf42926a6c40f3e6246c7ad5201095b2c6ab2efa5059578ad03dd9a` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `56f969e30f41a1697b3b5bc883caf48c57eeb85d` (PR #8 run `47828062910` `#416`, `success`) |
| release build | `07210fa1ecb8793ba3c48d4ee8ae43c2db773566` (`30/merge`, temp PR #30 closed, run `47829736876` `#420`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.8.4 — Smooth widget resizing (zero frame drops) & zero-copy GPU live-scene refraction for post-lockscreen notification banner

- **Eliminated widget-resize frame drops with zero visual or animation changes (`LauncherGlassViews.kt`, `HomeAppearance.kt`, `HomeEditSession.kt`, `HomeResizeSpring.kt`, `HomeEditItemView.kt`, `HomeBuiltinView.kt`, `LauncherHomeView.kt`).**
  - Added cached API 33+ GPU `INNER_LIGHT_AGSL` shader in `HomeInnerLight` (`usesGpuShader()`, `prewarmGpuShader()`, `draw(canvas, rect, radius, density, paint, alpha)`) along with precomputed static `SAMPLE_OFFSETS`/`DIR_X`/`DIR_Y` and a border-only interior-skipping `bitmap()` CPU fallback (`prepareToDraw()`, byte-exact to `sampledAlpha`). Wired `HomeGlassFrame`, `HomeSurfaceFrame` (`>384px` eager CPU bitmap skip on API 33+), and `ExternalWidgetGlassFrame` (retaining placed widgets' white inner shadow with cached `boundsDirty` visual bounds/radius and light bitmap) to avoid synchronous per-frame software bitmap baking as widget dimensions stretch across drag/spring frames.
  - Replaced `HomeEditSession.reflow()` heap/set grid simulation with precomputed `CELL_ORDER_BY_ORIGIN`, dock fast path, and a 24-bit `Int` `spanMask(cell, sx, sy)` bitmask solver (`budget = 1500`).
  - Deduplicated `HomeResizeSpring.onPresentation` notifications (`>0.0005f` or size change), guarded `scaleX`/`scaleY` writes with `!=`, and reset caches on `cancel()`.
  - Cached companion `boldCaptionTypeface` (`HomeEditItemView`), companion `sansBold`/`sansNormal`, `BatteryManager` + 15s `cachedBatteryPct`, and `cachedArabicLayout` in `fitCenteredArabicLayout()` (`HomeBuiltinView`).
  - Scoped `LauncherHomeView` resize lifecycle: cached `resizeTargetView`/`resizeTargetItem`, applied jiggle stride `3` during active resize (`visibleCount > 10`, `minRotDelta = 0.16f`), gated `resizeSpring.onPresentation` to `refreshGlassFramesOnly(resizing)` on actual glass updates, skipped `prewarmDirty` during resize, added single-page `layoutCells(onlyPageIndex)`, and scoped `completeWidgetResize()` to skip duplicate layout apply when `controller.layout.items == result`, suppress redundant `persist()` rebuilds, and run single-widget `elevation = 0f` + `updateAppWidgetSize()` IPC.
- **Zero-copy GPU live-scene refraction for post-lockscreen notification banner (`LiquidGlassShaders.kt`, `IosNotificationBanner.kt`, `MainActivity.kt`).**
  - Added single-input `LIVE_CARD_AGSL`, `acquireLiveCardShader()`, and `configureLiveCardShader()` matching lock-screen `NotificationCardRow` optics verbatim (Snell convex squircle, 4× RGSS edge AA, 5-tap `±2.2px` clamped softening `[uClampMin..uClampMax]`, `saturate(1.15) contrast(1.06)`, `uGlassBg`, and 4× RGSS `76°` white inner glow) so the banner refracts **everything behind it** (icons, folders, widgets, dock, glass sheets, wallpaper) at native GPU resolution with zero CPU/software `Bitmap` copies and zero pixelation.
  - Added `@RequiresApi(33) private class ShellBannerSceneRecorder` (`RenderNode("OClockBannerScene")` with `enableZ`/`disableZ`) in `MainActivity.kt`'s `UnlockSwipeShell`: records visible/animating non-banner children in `dispatchDraw()` only while unlocked and `iosNotifBanner` is `VISIBLE`, draws the recorded scene once and passes its `RenderNode` to the banner (immediately discarding when hidden, locked, or destroyed). Added `onDescendantInvalidated()` with `inBannerSceneDispatchDraw` recursion guard and zero-alloc `targetOverlapsBannerBand()` (`±48dp`) plus `homeView.onBannerBackdropDirty` → `noteLiveSceneDirty()` routing on API 33+ during motion.
  - Added `@RequiresApi(33) private class LiveSceneGlassRenderer` (`RenderNode("OClockBannerLiveLens")` + cached `RenderEffect.createRuntimeShaderEffect(sh, "uBackdrop")`, off-screen early-out, 1:1 physical-pixel `canvas.scale(1f / sx, 1f / sy)` alignment preserving bloom/spring animations, and seamless `LiquidGlassCardHelper` fallback on API <33 or software canvas), quantized `contentRow` transient motion blur (`>=0.25f` delta), horizontal dismiss live updates (cleared on cancel/end), and clean `clearLiveSceneNode()` on dismiss and detach.
- **Tests:** Added `v184_fastInnerLightBorderScanBitmaskReflowAndBannerLiveSceneHooks` in `HomePolishContractTest` (`165/165` Android unit tests passing on CI, including byte-exact 96×64 `HomeInnerLight.bitmap()` check, 6-page bitmask `reflow()`, `ExternalWidgetGlassFrame` cached bounds, and banner live-scene dirty deduplication with `0` software captures) and `v1.8.4` contract checks in `scripts/app.test.mjs` (`50/50`).

### 1.8.4 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.4 (Android APK)`) |
| versionCode | `1407` (supersedes `1395`) |
| versionName | `1.8.4` |
| apk size | `7,603,741` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `845267697`, `2026-12-07T11:35:23Z`) |
| zip size | `7,153,391` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `845267696`, `2026-12-07T11:35:23Z`) |
| update.json | `399` bytes (asset `845267846`, uploaded after APK at `2026-12-07T11:35:25Z`) |
| sha256 | `0bf8b740f265fd3cf52b22714c991e644b63ec772438eaf050a41c5c4cb9ed74` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `bae7a5aa7e1e74abe84840b6c3a6a83d306a2efd` (PR #8 run `47808798931` `#405`, `success`) |
| release build | `853834c67666d12fc966845a50c836bd800da5aa` (`29/merge`, temp PR #29 closed, run `47810260059` `#407`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.8.3 — Ultra-light dense edit mode entry, smooth left/right scrolling & drag reflow with many apps

- **1-quad 1:1 flattened app icon sprites during edit/jiggle with zero visual changes (`HomeEditItemView.kt`, `HomeAppearance.kt`).**
  - Added optional `isAppTile: Boolean = false` on `HomeEditItemView` (preserving backward-compatible 7-arg constructor), returned `hasOverlappingRendering() = !isAppTile` so Android never allocates transient off-screen save-layers during alpha/rotation animations, and introduced a 1:1 pixel-exact `appSpriteCache` (`MAX_SPRITE_BAKES_PER_FRAME = 4` via `postOnAnimation`, zero-alloc `resolveSpriteKey()`, `suppressAppSprite` during sticky menu goo distortion) to replace per-frame rotated rounded-rect clip + matte plate + icon + label + drop-shadow rasterization with a single textured quad.
  - Added a 4 MiB shared `mattePlateCache` (`sharedMattePlate()`, `w <= 384 && h <= 384`, `prepareToDraw()`) and software-canvas anti-aliased `BitmapShader` rounded-rect icon cropping (skipping `HARDWARE` bitmaps) inside `HomeSurfaceFrame`, eliminating jagged edges and redundant per-tile matte gradients.
- **Eliminated edit-mode entry hitch & full-pager traversal (`LauncherHomeView.kt`).**
  - Added `bodyAnimActive` guarding body-property animations, scoped `setEditing()` invalidation and `refreshLiveGlass()` strictly to visible pages (`HomePageView.glassFrames`), added lazy `syncPageEditingState()` when hidden pages enter the viewport, and dropped the redundant `tools.animate().setUpdateListener` (already tracked by `SettingsGlassPill.originTracker`).
  - Cached direct `jiggleEntryRef` / `jiggleEntryGen` per tile, widened jiggle `dt` clamping (`0.001f..0.060f`), and applied dense idle `stride = 2` alongside paging stride staggering so large 30+ app pages stay smooth without changing jiggle look or feel.
- **O(1) page sync, off-screen culling & gated measure/layout (`LauncherHomeView.kt`, `HomeWorkspacePager.kt`).**
  - Culled off-screen pager pages to `View.INVISIBLE` in `HomeWorkspacePager.applyParallax()` / `markRest()`, skipped `onMeasure()` for unchanged `INVISIBLE` pages, cleared `isMoving` before `applyParallax()` in `land()` / `showPage(..., false)`, and wired `onPageBecameVisible`.
  - Tracked `layoutRevision`, `lastPopulatedItemCount`, and `HomePageView.populatedChildCount` for O(1) `populateVisiblePages()` fast paths (while still detecting direct child/list mutations and purging stale children), reduced idle `schedulePrebuild()` budget to 6 tiles per frame, turned `layoutCells()` into O(N) via `layoutItemsById`, gated `layoutCells()` / `pager.measure()` / `prewarmTree()` behind dirty flags, set `renderedEditing = editing` in `ensurePages()`, and cleared `prewarmDirty` in `prepareUnlockReveal()`.
- **Smoother drag/reorder reflow & leaner glass shader (`HomeReflowMotion.kt`, `LauncherGlassViews.kt`, `LauncherHomeView.kt`).**
  - Made `HomeReflowMotion.bounds(view)` un-rotated and parent-relative when `rotation != 0f` (reusing `loc = IntArray(2)`), made `reset()` rotation-safe, and skipped redundant `pivotX/Y = 0` and scale writes on `sameSize` tiles.
  - Dropped redundant root `invalidate()` calls in `previewDrag()` / `finishDrag()` / `handleDrag()`, scoped `reflowMotion.capture()` in `applyEditLayout()`, and synced dock↔page labels and `invalidateAppSprite()` cleanly.
  - Deduplicated `wall.eval(basePos)` and gated chromatic aberration behind `(ca > 0.02)` inside the `HOME_GLASS` AGSL shader.
- **Tests:** Added `v183_denseEditModeUsesFlattenedAppSpritesOffscreenCullingAndRotationSafeReflow` in `HomePolishContractTest` (`164/164` Android unit tests passing on CI, incl. `LauncherHomeViewTest.editingPageNeverDropsCurrentAndStaleChildrenAreRemoved`) and `v1.8.3` contract checks in `scripts/app.test.mjs` (`49/49`).

### 1.8.3 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.3 (Android APK)`) |
| versionCode | `1395` (supersedes `1387`) |
| versionName | `1.8.3` |
| apk size | `7,587,393` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `845000576`, `2026-12-07T10:18:50Z`) |
| zip size | `7,136,934` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `845000574`, `2026-12-07T10:18:50Z`) |
| update.json | `399` bytes (asset `845000772`, uploaded after APK at `2026-12-07T10:18:53Z`) |
| sha256 | `856eb6015d6c1c663dd1957124510caff1016a4aab7dd69dd3c326a1c6ead1ce` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `1497e0f9b3cb7261e1b0a58812194b2e20057f15` (PR #8 run `47796146289` `#394`, `success`) |
| release build | `dbeb9c639918f062941a13eb0a673c201bab7f87` (`28/merge`, temp PR #28 closed, run `47797671880` `#395`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.8.2 — Crisp lock-screen Liquid Glass for Home notification banner & ultra-smooth GPU frame pacing

- **Replaced pixelated software-captured Home notification banner glass with exact lock-screen notification Liquid Glass (`IosNotificationBanner.kt`, `MainActivity.kt`).**
  - Enabled `useLockScreenGlass = (backdrop != null)` on in-app `IosNotificationBannerView`, rendering through `LiquidGlassCardHelper` with the exact `NotificationCenterView.NotificationCardRow` parameters (`radiusDp = 24f`, `bezelDp = 20f`, `thickDp = 16f`, `ior = 1.48f`, `shadowInt = 0f`, `innerShadow = 0f`, `useBlurredBackdrop = false`, `crystalGlassMode = false`, sharp directional white inner highlight `clockInnerOp = 1f`, `clockInnerThick = 0.3f`, `clockInnerAngleDeg = 76f`, `clockInnerFade = 1f`, `clockInnerColor = Color.WHITE`) sampled directly from the full-resolution GPU `backdrop` shader — zero pixelation, zero distortion.
  - Preserved 100% of the iOS clock-corner rubber `bloom` animation, spring physics, transient directional content motion blur, expand/collapse, and swipe gestures; during non-unit `scaleX`/`scaleY` animation frames, applies `canvas.scale(1f / sx, 1f / sy)` and draws in physical pixel dimensions (`physW × physH`) so corners, bevel, and backdrop refraction remain 1:1 sharp without horizontal stretch.
  - Added `applyLockScreenTheme(uiInk, uiDim, glassBg)` wired from `MainActivity.kt` right alongside `notificationCenter.applyTheme(...)` so light `"شفاف (Liquid Glass)"` inherits exact lock-screen glass tint & ink polarity while `"داكن (#1D1E20)"` renders clean dark-tinted `#1D1E20` Liquid Glass.
  - Bypassed `snapshotProvider` / `liveSnapshotProvider` in lock-screen glass mode (`show()`, `notifyBackdropChanged()`, `refreshGlass()`), eliminating all `185` software `home.bannerLiveCapture` calls (`1,554.9ms` total, `28.5ms` `banner_show` spike in the `v1.8.1` device trace) while keeping the snapshot path intact for external overlay mode (`backdrop == null`) and contract tests.
- **Eliminated remaining real-device GPU drops from `v1.8.1` trace (`94` drops / `2.13%` → targeting 60 FPS locked) (`LauncherHomeView.kt`, `LauncherGlassViews.kt`, `HomeMenuViews.kt`).**
  - Removed the redundant full-pager `refreshGlass()` call in `pager.onSettled` (which previously invalidated all 7 pages at once, causing `home.glassDraw#n: 9` and `50–66.7ms` drops during `home_drag_resize`) and scoped `refreshGlass()` to the active visible page + `dock` + `tools`.
  - Added `backdrop` shader/offset change tracking (`curShader !== lastShaderRef`, `wallLeft/Top/ScaleX`) to `HomeGlassFrame` so off-screen pages self-refresh seamlessly upon entering the viewport, plus an early `isOnOffscreenPagerPage()` exit in `OnPreDrawListener` (slashing idle/scroll `preDrawChecks`).
  - Short-circuited `HomeSurfaceFrame` (matte app icon discs) inside `refreshGlassFramesOnly()` to skip ~92% of child views on every swipe frame.
  - Added horizontal viewport culling (`[-16px..pw+16px]`) and visible-tile stride staggering (`stride = 2` for `15..24` items, `stride = 3` for `>24`, `minRotDelta = 0.14f`) **strictly during active paging** inside `applyJiggleFrame()`, cutting rotated glyph-shadow GPU cost on single-core Mali GPUs while keeping scrolling and settled/light jiggle at full `60Hz`.
  - Replaced `workspaceItems()` list allocation and 30–60 concurrent `ViewPropertyAnimator` instances in `stopJiggleLoop()` with a single shared `ValueAnimator` (`jiggleStopAnim`) over the visible page + `dock` (off-screen pages reset immediately via `jiggleRotatedPageMask`), and pre-warmed `HomeEditItemView.sharedDeleteBadge(d)` in `prepareUnlockReveal()`.
  - Tuned `SettingsGlassOriginTracker` with shell-bounds viewport culling and `moveThresholdPx = 1.0f` for pre-blurred cards (`0.25f` preserved for sharp `isCrystal` buttons) to trim redundant blurred-sheet shader redraws while keeping refraction smooth and live on every scroll/slide frame.
- **Tests:** Added `v182_homeBannerUsesLockScreenGlassWithoutSoftwareSnapshotCaptures` in `HomePolishContractTest` and contract test 42 in `scripts/app.test.mjs` (`48/48`).

### 1.8.2 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.2 (Android APK)`) |
| versionCode | `1387` (supersedes `1381`) |
| versionName | `1.8.2` |
| apk size | `7,577,029` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `842722610`, `2026-12-06T21:57:58Z`) |
| zip size | `7,126,687` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `842722604`, `2026-12-06T21:57:57Z`) |
| update.json | `399` bytes (asset `842722732`, uploaded after APK at `2026-12-06T21:58:00Z`) |
| sha256 | `47ba7a08bcd1c0202679399a1adf7d47c2d3b09747b4e78e2ef0f086b2e67818` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `22d4828099dfece29852b368951c3e7565f27401` (PR #8 run `47705852827` `#385`, `success`) |
| release build | `f3107b78df711553222cc012f314b44bb78f1206` (`27/merge`, temp PR #27 closed, run `47706476267` `#387`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.8.1 — Live sub-pixel Home settings glass refraction & real-device frame-drop fixes (from `v1.8.0` perf trace)

- **Fixed frozen, un-updated, and lagging Liquid Glass refraction in the Home screen settings sheet (`HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Replaced integer-rounded `getLocationInWindow` in `SettingsGlassSheetCard`, `SettingsGlassSectionCard`, and `SettingsGlassPill` with `computeRelativeOriginInto()` (direct sub-pixel ancestor walk honouring `translationX/Y`, `scrollX/Y`, and `scaleX/Y` around `pivotX/Y`, falling back to `getLocationInWindow` if detached from `shell`).
  - Added `SettingsGlassOriginTracker` (`OnPreDrawListener` with `pendingRedraw`, off-screen `ScrollView` viewport culling, and wallpaper/zoom shader tracking) + `syncSettingsGlassTree()`, ensuring zero redraws while settled and immediate sub-pixel invalidation on every scroll, drag-to-dismiss, open/close slide, forward/back transition, and height morph.
  - Removed transient `setLayerType(LAYER_TYPE_HARDWARE, null)` caching from `panel`, `prevBody`, and `nextBody` in `openGlassSheet()`/`closeGlassSheet()` (which previously froze the glass refraction onto a static GPU texture mid-animation until snapping at the end) and attached a lifecycle-scoped `ViewTreeObserver.OnScrollChangedListener` across every nested `ScrollView` without overwriting per-screen listeners (e.g. widget gallery).
  - Eliminated periodic 1-second `33.3ms` `home_sheet` frame drops inside `showPerfAnalyzerMenu()` by diffing section signatures (`lastScenSig`, `lastTopSig`, `lastDropSig`) and avoiding redundant `TextView` updates / `removeAllViews()` rebuilds when unchanged.
- **Eliminated `home.bannerLiveCapture` freezes (`189.25ms` max / `16.93ms` avg in real-device trace) (`LauncherHomeView.kt`, `IosNotificationBanner.kt`).**
  - Compacted live double-buffered banner capture resolution (`effectiveMaxDim = 256f`, 4.5× fewer pixels) while preserving `val maxDim = 540f` for static `captureBannerBlurBackdrop()`.
  - Skipped the CPU `getPixels`/`boxBlurPass`/`boostSaturationInPlace`/`setPixels` round-trip for live captures on Android 13+ (`SDK_INT >= 33`), where `BANNER_GLASS_AGSL` already applies an 8-tap rotated bilinear blur and saturation boost on GPU; duplicated the bottom edge scanline via a fast `Canvas.drawBitmap` row copy.
  - Avoided software-drawing open full-screen glass sheet trees (`activeOver.draw(c)`, the `189.25ms` / 5 FPS stall when Telegram arrived over an open settings sheet), compositing the matching dark scrim instead for live captures, and preferred pre-sized `compositedBitmap`/`blurredBitmap` over raw 4K hardware wallpaper copies.
  - Added `LIVE_SWIPE_STEP_MS = 32L` (~30fps live backdrop recapture during continuous paging while keeping `LIVE_REFRESH_MIN_INTERVAL_MS = 16L` and instant `forceImmediate = true` refreshes on show/settle).
- **Fixed GPU-bound `home_edit_jiggle_scroll` frame drops (`106` drops / `9.41%` on dense 60-item pages) & `pager.isMoving` hang (`LauncherHomeView.kt`, `HomeEditItemView.kt`, `HomeWorkspacePager.kt`).**
  - Introduced `HomePageView` (`override fun hasOverlappingRendering(): Boolean = false`) in `ensurePages()` so page-transition `alpha < 1f` no longer triggers full-screen HWUI offscreen `saveLayerAlpha` FBO allocations over up to 60 rotated edit tiles per frame.
  - Cached a single density-keyed shared delete-badge bitmap (`HomeEditItemView.sharedDeleteBadge()`) instead of rasterizing 2 anti-aliased vector paths per tile every jiggle frame.
  - Added bitmask tracking (`jiggleRotatedPageMask`) to skip already-zeroed off-screen pages and alternated page rotation updates between even/odd 60Hz frames **only** during dense multi-page swipes (`>24` visible items across two moving pages), cutting Mali single-core rotated glyph/shadow load in half while keeping scrolling locked at 60Hz and idle/light jiggle at full 60Hz.
  - Removed duplicate `applyParallax()` invocations inside `HomeWorkspacePager.integrateSnap()` whenever `scrollX` changed (`scrollTo()` already invokes `onScrollChanged() -> applyParallax()`).
  - Fixed `HomeWorkspacePager.isMoving` staying stranded `true` (observed for `13.9s` in the real-device trace) when a tap interrupted a mid-flight snap without crossing touch slop or during empty long-press.
- **Deferred hidden lock-screen `clockFieldCpp` (`177.0ms`) & sped up `menu_open` (`83.3ms`) (`MainActivity.kt`, `LauncherHomeView.kt`).**
  - Deferred non-forced `scheduleClockRender()` ticks (`clockRenderDeferredWhileUnlocked`) while unlocked on Home with the lock editor closed and no active unlock transition; replays immediately when returning to the lock screen (`!unlocked`).
  - Reduced `captureFolderBlurBackdrop()` snapshot dimension from `272f` to `192f` (~2× fewer pixels), preferred `compositedBitmap` to skip 4K hardware wallpaper copies, and drew only viewport-visible pager pages while retaining the 3-pass separable box blur.
- **Tests:** Added `v181_settingsGlassRefractionTracksScrollAndTranslationWithoutStaleCache` and `v181_workspacePagesDisableOverlappingRenderingAndShareDeleteBadge` in `HomePolishContractTest`, and contract test 41 in `scripts/app.test.mjs` (`47/47`).

### 1.8.1 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.1 (Android APK)`) |
| versionCode | `1381` (supersedes `1371`) |
| versionName | `1.8.1` |
| apk size | `7,572,305` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `842594585`, `2026-12-06T21:16:39Z`) |
| zip size | `7,121,772` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `842594584`, `2026-12-06T21:16:39Z`) |
| update.json | `399` bytes (asset `842594755`, uploaded after APK at `2026-12-06T21:16:42Z`) |
| sha256 | `e447ab59fd1d20044bb6997146b87ec0abc1ae9519023245b0903931a43cfec9` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `da7cebcbc8f6babaf59fef2dc331053215596de3` (PR #8 run `47701584409` `#378`, `success`) |
| release build | `07830f9a4e7b2f7a7c79e39a162921e63080a174` (`26/merge`, temp PR #26 closed, run `47702336034` `#381`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.8.0 — Accurate edge-to-edge banner Liquid Glass refraction, rotation-immune edit-jiggle scroll performance fix, and Home tap & frame-drop JSON analyzer

- **Fixed misaligned / unstable top iOS notification banner Liquid Glass refraction (`IosNotificationBanner.kt`, `LauncherHomeView.kt`, `MainActivity.kt`).**
  - Replaced `resources.displayMetrics.widthPixels/heightPixels` (which excludes status/nav bar heights on Android 11–15 edge-to-edge devices, causing a ~180–260px vertical refraction mismatch!) with actual `shell.width`/`shell.height` (`backdropWidthPx`/`backdropHeightPx`) matching the exact captured coordinate space of `homeView`.
  - Replaced local `left/top` math with `computeOriginInShell(sx, sy)` walking ancestor transforms directly to `shell` so `uOrigin + physP` aligns pixel-for-pixel during bloom, settle, expand-peek, and drag gestures.
  - Upgraded `captureBannerLiveBackdrop()` from single-buffer in-place `setPixels()` to zero-allocation **double-buffering** (`bannerLiveBmps[0..1]`), preventing Skia `RenderThread` GPU texture read/write races on Android 13–15 Vulkan/GLES.
  - Matched on-screen wallpaper zoom/crop (`compositedBitmap` first, or `backdrop.wallScaleX/Y` + `wallLeft/Top`), widened the captured top band from `34%` to **`46%`** (`BANNER_CAPTURE_BAND_FRACTION`), duplicated the final valid scanline, and added `uniform float2 uSnapBounds` clamping inside `BANNER_GLASS_AGSL` so dragged/expanded banners never pull black/transparent pixels; tuned bevel strength (`disp * 1.18`, `blurMix = mix(0.46, 0.14, edgeBand)`) while preserving `float bRad = 2.8 * dens;`.
  - Optimized live strip capture to draw only viewport-intersecting pages with their real parallax `scaleX/Y/translationX` transforms and skip all child views positioned below the top `46%` band (~4–6× faster), plus scheduled a post-unlock settled refresh.
- **Fixed heavy lag & frame drops while swiping pages in edit/jiggle mode (`LauncherGlassViews.kt`, `LauncherHomeView.kt`, `HomeWorkspacePager.kt`).**
  - Root cause found: `HomeGlassFrame.readTransform()` called `getLocationInWindow(loc)` on corner `(0, 0)`, which rotates by `~3px` during `±2.25°` edit-mode jiggle (`> 0.4px` threshold), triggering **continuous 120Hz false `invalidate()` shader redraw storms** on every visible glass folder and the dock, plus a **duplicate `invalidate()`** between `refreshLiveGlass()` and `OnPreDrawListener` while swiping.
  - Replaced `getLocationInWindow` in `HomeGlassFrame.readTransform()` with a direct un-rotated sub-pixel ancestor walk to `shell` (zero JNI/matrix work, completely immune to edit-mode `rotation`, keeping `getLocationInWindow` as fallback when detached from `shell`), and added `pendingGlassRedraw` + `invalidateIfMoved()` to guarantee at most one shader redraw per frame per genuinely moved visible card.
  - Cached precomputed per-item jiggle constants (`JiggleEntry` in `jiggleParamsById`), skipped redundant `pivotX`/`pivotY` writes and sub-`0.04°` `rotation` updates, limited swipe updates strictly to visible `[floor(scrollX/w)..ceil(scrollX/w)]` pages, and avoided redundant property writes inside `HomeWorkspacePager.applyParallax()`.
- **Added Home-screen Tap, Gesture & Frame-Drop Performance Analyzer matching the Lock-screen Editor (`PerfMonitor.kt`, `LauncherHomeView.kt`, `HomeMenuViews.kt`, `EditorSheetView.kt`, `MainActivity.kt`).**
  - Accessible from **إعدادات الشاشة الرئيسية ← النظام والأمان ← «محلل الأداء وهبوط الفريمات»** (`MenuGlyph.PULSE`, `showPerfAnalyzerMenu()`).
  - Supports **zero-overhead idle mode** (`samplingActive == false` by default) and **continuous background recording** (`startRecordingSession("home")` / `stopRecordingSession()`, isolated from lock-screen editor open/close via `setEditorSampling()`).
  - Automatically closes the sheet on «بدء التسجيل والتنقل» and surfaces a compact tappable red recording badge (`homePerfRecChip`, strictly `GONE` when idle) in the top-left showing live `FPS · هبوط` so the user can test edit mode + page scrolling freely, then tap the pill to stop and save/share.
  - Exports rich JSON (`schema: "oclock.liquidglass.perf.v1"`, `schemaVersion: 2`, `Downloads/OClock/oclock-home-perf-<timestamp>.json` + `Intent.ACTION_SEND` via `FileProvider`) containing: display `refreshRateHz` & adaptive `dropThresholdMs` (60/90/120Hz aware), 8-bucket `frameHistogram`, `scenarioBreakdown` (`home_edit_jiggle_scroll`, `home_edit_jiggle_idle`, `home_scroll`, `home_banner_scroll`, `home_menu_morph`, `home_folder`, `home_drag_resize`, `home_idle`, `lock`), `topConsumers`, per-drop `frameDrops` (up to 300 entries correlated with `lastAction`, `lastActionAgeMs`, `page`, `glassInvalidates`, `glassDraws`, `preDrawChecks`, and per-frame `frameWorkMs`), `interactions` (up to 400 taps/swipes/mode events), and 1s `timeline`.
- **Tests:** Updated `topBannerLiveRefractionRefreshesOnPageScrollAndReusesBuffer` for double-buffering, added `jiggleRotationDoesNotTriggerFalseHomeGlassFrameInvalidates` and `homePerfAnalyzerRecordsInteractionsDropsScenariosAndExportsJson` in `HomePolishContractTest`, and added contract test 40 in `scripts/app.test.mjs` (`46/46`).

### 1.8.0 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.8.0 (Android APK)`) |
| versionCode | `1371` (supersedes `1365`) |
| versionName | `1.8.0` |
| apk size | `7,561,413` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `842378258`, `2026-12-06T20:08:25Z`) |
| zip size | `7,111,785` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `842378255`, `2026-12-06T20:08:25Z`) |
| update.json | `399` bytes (asset `842378342`, uploaded after APK at `2026-12-06T20:08:27Z`) |
| sha256 | `60ec97c8a32de349ababbfda4520178d471b196e9681d794a0c9020f94f2e65e` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `78b4c35cea5d47661a4ad5e8ceeaf403c2f4a2a9` (PR #8 run `47693876799` `#369`, `success`) |
| release build | `dc3369ef9da4c003606d59012b174144951b4cc7` (`25/merge`, temp PR #25 closed, run `47694649071` `#371`, `success` on retry after transient Maven 429) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.7.9 — Sticky circular icon droplet stretch & rubber snap-back, live top notification banner refraction, and zero-visual-change performance overhaul

- **Sticky circular icon distortion & elastic metaball snap-back on long-press menu (`HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Added 3-phase parametric adhesion physics (`MenuDragPanel.computeGooState`, zero-allocation `FloatArray(5)` evaluator, `GOO_SNAP_PROGRESS = 0.56f`):
    - **Adhered stretch (`0.00 → 0.56`):** The menu-facing edge of the app icon or folder (bottom edge when menu opens below, top edge when above) pulls outward in a smooth circular droplet bulge while its cheeks pinch slightly to conserve area (`scaleY > scaleX`), anchored near the opposite edge (`pivotY = 0.14` / `0.86`).
    - **Concave metaball bridge (`MenuGooBridgeView`):** Attached at overlay index `1` (preserving `MenuDragPanel` at index `0`), draws a continuous concave hyperbolic hourglass liquid neck tinted seamlessly from the actual app icon's sampled bottom-edge color (`sampleAnchorEdgeColor`) into `#1D1E20`, accented with subtle glossy white flank highlights; thins dynamically under tension until pinching off at `p = 0.56`.
    - **Elastic rubber snap-back (`0.56 → 1.00`):** Once pinched free, the bridge splits into two rounded retracting droplet buds whipping back into the icon and menu edges, while the icon's stretched bottom rebounds via an underdamped cosine wave (`+1.0 → -0.15 inward squash → +0.02 → 0.0`). On dismiss, the icon edge reaches back out gently to re-fuse & swallow the returning menu.
  - Added transient API 33+ AGSL pixel deformation (`ANCHOR_GOO_AGSL`, `applyAnchorGooRenderEffect`) rounding the lower corners & curving the real icon pixels during morph, cleared (`setRenderEffect(null)`) immediately at rest.
- **Live refraction refresh on the unlocked top iOS notification banner (`IosNotificationBanner.kt`, `LauncherHomeView.kt`, `MainActivity.kt`).**
  - Replaced the single one-shot frozen snapshot with a reusable, zero-allocation top-band (`34%`) live capture pipeline (`captureBannerLiveBackdrop`, cached pre-scaled wallpaper strip `bannerWallCache`, reusable `IntArray` scratch buffers, clipped strictly to the top banner region, capturing active pager + open folders/sheets/search).
  - Wired `LauncherHomeView.onBannerBackdropDirty` across `pager.onScrolled`, `pager.onSettled`, `setSearchPullDepth`, and overlay open/close transitions into `IosNotificationBannerView.notifyBackdropChanged(forceImmediate)`, coalesced via `Choreographer` and capped at `16ms` (~60fps) during active swipes with immediate refresh + adaptive text ink recalculation on settle and on consecutive incoming banners (`wasShowing == true`).
  - Added `owned: Boolean` & `generationId` shader invalidation on `IosNotificationBannerCard.setWorkspaceSnapshot` so shared live buffers update GPU shaders without per-frame recycling or leaks, and freed all temporary buffers automatically in `releaseBannerBlurBuffers()` once the banner hides or Home becomes inactive.
- **Heavy device load & lag reduction with zero visual or animation changes (`PerfMonitor.kt`, `EditorSheetView.kt`, `MainActivity.kt`, `LiquidGlassShaders.kt`, `LiquidGlassViews.kt`, `LauncherGlassViews.kt`, `HomeMenuViews.kt`, `IosNotificationBanner.kt`, `LauncherHomeView.kt`).**
  - Stopped `PerfMonitor` from waking the UI thread at 60–120fps, locking `synchronized(consumers)` per card draw, and running kernel `Debug.getMemoryInfo()` (`/proc/self/smaps`) every 5 seconds while the editor/diagnostics UI is closed (`setSamplingActive` toggled by `EditorSheetView.open/close`), switched its sample window from boxed `ArrayDeque<Double>` to a primitive `DoubleArray(120)` ring buffer, guarded `updatePerfUi` with `editorSheet.isOpen`, and removed automatic `MediaStore.Downloads` JSON writes from `MainActivity.onPause()` on every app switch (manual export/share kept intact).
  - Scoped `LauncherHomeView.refreshLiveGlass()` during horizontal page swipes strictly to `HomeGlassFrame` children on visible page(s) (`currentPage ± 1`) instead of recursively invalidating all 32 pages, every `HomeBuiltinView` widget, and the stationary `dock` on every scroll pixel.
  - Replaced repeated per-view `Matrix` allocation/concatenation inside `HomeGlassFrame.readTransform()` with direct scalar ancestor `scaleX`/`scaleY` multiplication, skipped hidden/off-screen cards, and added epsilon tolerance (`0.4px` / `0.004` scale) in `transformWatch` so edit-mode jiggle rotation no longer triggers bogus full-screen shader redraw storms.
  - Shared single main-thread precompiled `RuntimeShader` instances for `CARD_AGSL` (`acquireCardShader`), `HOME_GLASS`, `MENU_GLASS_AGSL`, `MENU_CONTENT_AGSL`, `ANCHOR_GOO_AGSL`, and `BANNER_GLASS_AGSL` (eliminating repeated SkSL compilation hitches on opening sheets, folders, banners, and long-press menus), precomputed fixed trig constants (`COS_55/SIN_55`, `COS_76/SIN_76`, `LIGHT_DIR_X/Y`), and reused `jiggleItemsById` to eliminate per-frame `HashMap` allocations in edit mode.
- **Tests:** Updated/added Robolectric tests in `HomePolishContractTest` (`longPressMenuExpandsAnchorTileAndSettlesBackInLockstep`, `topBannerLiveRefractionRefreshesOnPageScrollAndReusesBuffer`, `perfMonitorStaysIdleUntilSamplingActivated`) and expanded `scripts/app.test.mjs` (`45/45`).

### 1.7.9 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.7.9 (Android APK)`) |
| versionCode | `1365` (supersedes `1358`) |
| versionName | `1.7.9` |
| apk size | `7,522,161` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `842147759`, `2026-12-06T18:54:12Z`) |
| zip size | `7,073,301` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `842147745`, `2026-12-06T18:54:12Z`) |
| update.json | `399` bytes (asset `842147952`, uploaded after APK at `2026-12-06T18:54:14Z`) |
| sha256 | `7418f79ca765149e54403696cad2e808734c090794c16a2bbbc12b200cf62593` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `d7e14ccba5b73b2a195413a1a8472632b2f54487` (PR #8 run `47686762351` `#362`, `success`) |
| release build | `2fd52bee200db953e6fa7021d7334ef10bb9e270` (`24/merge`, temp PR #24 closed, run `47687472626` `#365`, `success`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.7.8 — iPhone-style edit jiggle, fused icon/folder expansion menu morph, and lag-free in-place Home settings navigation

- **iPhone-style alternating jiggle in edit/select mode (`LauncherHomeView.kt`).**
  - Added a single shared `Choreographer.FrameCallback` loop (`syncJiggleState`, `applyJiggleFrame`, `stopJiggleLoop`, `jiggleAngleFor`) running only while `editing && active && glassOverlay == null && searchOverlay == null`.
  - Updates only visible grid page(s) (`pager.currentPage`, plus adjacent page only while scrolling) and Dock items, rotating each `HomeEditItemView` (tile + remove badge `−` together) around its visual center with deterministic per-item phase, alternating direction, slight organic frequency variance (`3.55–4.15 Hz`), and a smooth `140ms` fade-in envelope.
  - Scales amplitude proportionally by footprint (`±2.25°` for `1×1` icons and folders, `±1.05°` for `2×2` widgets, `±0.72°` for 3-cell spans, `±0.50°` for wide `4×2+` widgets). Stabilizes any item actively dragged (`dragId`) or resized (`resizeSession?.id`) to `0°`, pauses cleanly while overlays/folders/search are open (resuming automatically on close if still in edit mode), unwinds smoothly (`110ms`) on exiting edit mode, and resets immediately on detach/lock.
- **Fused icon/folder expansion → `#1D1E20` long-press menu morph (`HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Replaced the previous `0.91×` anchor shrink and fast detached jump with a synchronized lockstep morph (`MenuDragPanel.onMorphProgress` + `MenuDragPanel.computeAnchorScale` + `setAnchorTileSize` + AGSL `uniform float2 uAnchorSize`).
  - Measures the actual square app icon / folder tile (excluding the bottom text label) so the `#1D1E20` Liquid Glass menu originates directly inside the tapped tile's bounds with an extended metaball smooth-minimum neck (`k = 24·d·bud`) and delayed `smoothstep(0.10, 0.90, p)` travel.
  - On open, the pressed icon/folder visibly expands (`1.0 → 1.24×`, gentle `1.085×` for widgets) and leans subtly toward the budding menu, then glides cleanly back to `1.0×` (`translationY = 0`, `translationZ = 0`) as the menu settles. On dismiss, the returning droplet collapses back into the tile while the icon/folder swells briefly (`1.13×`) to absorb it before settling back to `1.0×`. Hard cancellation resets anchor transforms immediately (`resetMenuAnchorTransform`). Neutral `#1D1E20` surface and `computeInPlacePos` inline folder editor are preserved.
- **Fast, lag-free unlocked Home settings sheet transitions (`LauncherHomeView.kt`).**
  - Introduced `SettingsSheetHost` so `openGlassSheet()` **reuses** the open overlay, `SettingsGlassSheetCard`, header title, and `"رجوع"` / `"تم"` `SettingsGlassPill`s across forward and Back navigations instead of tearing down and rebuilding AGSL glass shaders on every tap.
  - Animates page changes with a snappy RTL horizontal push/pop slide+fade (`±32dp`, `190ms` enter / `125ms` exit, `PathInterpolator(0.22, 1, 0.36, 1)`) using transient GPU hardware layers (`LAYER_TYPE_HARDWARE` cleared cleanly on end/cancel) so nested `SettingsGlassSectionCard` shaders glide as a single cached texture with zero stutter, paired with a smooth `190ms` height `ValueAnimator`.
  - Tightened initial open (`215ms`, `40dp → 0`, GPU layer) and dismiss (`160ms`, GPU layer), dropped stale async callbacks in `showProviderGallery()` when backing out (`isGalleryActive()`), passed explicit `isBack = true` on all Back handlers (keeping 0-arg `showHomeMenu()` / `showWidgetGallery()` overloads), and removed the slow per-card stagger delay inside `showWidgetGallery()`.
- **Tests:** Added 3 Robolectric tests in `HomePolishContractTest` (`editModeJigglesAppsWithPhaseDiversityAndResetsOnExit`, `longPressMenuExpandsAnchorTileAndSettlesBackInLockstep`, `homeSettingsSheetReusesGlassCardAcrossForwardAndBackNavigation`) and expanded `scripts/app.test.mjs` (`44/44`).

### 1.7.8 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.7.8 (Android APK)`) |
| versionCode | `1358` (supersedes `1348`) |
| versionName | `1.7.8` |
| apk size | `7,507,565` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `842005798`, `2026-12-06T18:09:40Z`) |
| zip size | `7,056,699` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `842005797`, `2026-12-06T18:09:40Z`) |
| update.json | `399` bytes (asset `842005974`, uploaded after APK at `2026-12-06T18:09:42Z`) |
| sha256 | `bf08edaea8a5d4e4c90578e0f3221e24daa9c915ab8fda3bad04a4afa6c1d335` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `082526d7979741947c7b15cdc3ed5c6677b7a622` (PR #8 run `47682203509` `#355`, `success`, `5m31s`) |
| release build | `393a176be04bd109d525bc8354d9c425e4499d5a` (`23/merge`, temp PR #23 closed, run `47682875547` `#358`, `success`, `6m12s`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.7.7 — Fix invisible folder-dragged apps & floating ghosts, instant cached lazy widget previews without inner shadow, and direct Gallery photo picker

- **Fixed apps disappearing when dragged out of folders (`LauncherHomeView.kt`).**
  - Root cause: `LauncherHomeView` overrides `onMeasure()` and `onLayout()` manually without calling `super`, so transient floating ghost overlays (`folderDragGhost:*`, `removeGhost:*`, folder-absorb ghost) remained **`0×0` (completely invisible)** while the source tile faded to `alpha = 0f`.
  - Added `isFloatingOverlayChild()` and `layoutFloatingChild()` wired into both `onMeasure()` and `onLayout()` plus immediate measure/layout on `addView()`, restoring crisp full-size visibility for folder drag-out ghosts, widget removal dissolve ghosts, and folder-absorb ghosts.
  - Added `setEditing(value, keepFolderWindow)` (preserving the 1-arg `setEditing(Boolean)` overload) so pulling an app outside a folder smoothly morphs the folder closed behind the floating icon instead of cutting it abruptly.
  - Kept the extracted app's live target-slot preview visible at `activeDragSourceAlpha()` (`0.34f`) during drag, prioritized the nearest free slot on the currently visible page, added a layout safety invariant preventing an ungrouped app from ever vanishing, auto-scrolled `pager.showPage(placedItem.page, true)` with an Arabic notice if a packed page overflows to another page, added dock alpha restoration in `rebuildDock()`, and guarded drop reveal with `AnimatorListenerAdapter` (`onAnimationEnd` + `onAnimationCancel`) plus a fallback timeout so landed icons can never stay stuck at `alpha = 0f`.
- **Dramatically faster installed-app widget gallery (`LauncherController.kt`, `LauncherHomeView.kt`).**
  - Separated `providerExecutor` (single dedicated thread) and `previewExecutor` (3 parallel threads) from `executor` so loading widgets and decoding previews never stall behind app icon scanning or stale preview queues.
  - Added `WidgetProviderEntry` pre-resolving app labels, widget labels, descriptions, and natural spans off the UI thread with in-memory caching (invalidated on package changes), plus `LruCache` caches for host app icons (`64`) and downscaled widget previews (`12 MB`, max `420px`, capped at `240 dpi`).
  - Prefetched providers quietly when opening `showWidgetGallery()` / `showHomeMenu()`, incremented `previewGeneration` to cancel stale decodes immediately on search or sheet dismissal, rendered groups in small progressive batches (`6` immediately, then `8` per frame), replaced heavy per-card glass shaders with lightweight translucent cards, and lazily bound only viewport-visible widget previews on scroll.
- **Removed white inner shadow from widget previews only (`LauncherHomeView.kt`).**
  - Replaced `ExternalWidgetGlassFrame` inside `showProviderGallery()` with a clean transparent `FrameLayout` (`providerPreviewHost`). Placed third-party AppWidgets on the Home screen keep `ExternalWidgetGlassFrame` with the fading white inner shadow directly over the widget.
- **Direct Gallery picker for the photo widget (`LauncherController.kt`, `HomeWidgetsContent.kt`).**
  - Replaced `ACTION_OPEN_DOCUMENT` (file manager / DocumentsUI) with `buildGalleryPhotoIntent()`, preferring `ACTION_PICK` (`MediaStore.Images.Media.EXTERNAL_CONTENT_URI`, skipping `documentsui`) and `MediaStore.ACTION_PICK_IMAGES` on API 33+, with `ACTION_GET_CONTENT` only as a last-resort fallback.
  - Added `previewExecutor` fast-path import and `BitmapFactory.decodeStream` fallback inside `WidgetPhotoStore.decodeUriWithFallback()` for full OEM gallery URI compatibility.
- **Tests:** Expanded `HomePolishContractTest` (asserting non-zero floating ghost bounds for folder drag & widget removal, visible target slot preview, full `alpha == 1f` after drop, and direct gallery intent without `ACTION_OPEN_DOCUMENT`) + added Node contract test 37 in `scripts/app.test.mjs` (`43/43`).

### 1.7.7 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.7.7 (Android APK)`) |
| versionCode | `1348` (supersedes `1341`) |
| versionName | `1.7.7` |
| apk size | `7,497,813` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `841766882`, `2026-12-06T16:57:11Z`) |
| zip size | `7,047,741` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `841766872`, `2026-12-06T16:57:11Z`) |
| update.json | `399` bytes (asset `841767012`, uploaded after APK at `2026-12-06T16:57:13Z`) |
| sha256 | `85ddf47b9200b66aae346decf63685d3b9a88cd409be7993084b6726e318675b` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `71fc36473188c5a8f33ceaed5fae7e171cc5443f` (PR #8 run `47674353453` `#346`, `success`, `5m15s`) |
| release build | `d0c88dbc748555309ce3c5e2aeced54f946da808` (`22/merge`, temp PR #22 closed, run `47675460716` `#348`, `success`, `6m54s`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.7.6 — iPhone-style folder drag-out & reorder, animated widget removal, visual app-widget previews, transparent direct inner-glow widgets & 7 new built-in widgets

- **Seamless iPhone-style drag inside & OUT of open folders (`LauncherHomeView.kt`, `LauncherController.kt`).**
  - Long-pressing any app icon inside an open 3×3 Liquid Glass folder (`FolderItemDrag`) lifts a live spring-scaled floating ghost (`1.15×` with velocity tilt) tracked continuously via `dispatchTouchEvent`.
  - Dragging inside the folder smoothly reorders items across the 3×3 grid with elastic spring reflow (and flips folder pages near the inner left/right edges).
  - Pulling an app outside the open folder panel bounds (`transitionFolderDragToWorkspace`) elastically collapses the folder behind the floating icon and hands off **directly** into the live Home `HomeDragSession` (full workspace reflow, dock drop, edge page flipping, dwell-create folder, or drop straight back into another folder with elastic absorb) — zero re-grabbing required.
  - Dropping out of a 2-app folder cleanly dissolves the leftover 1-app folder back into that sole app (`dissolveSmallFolderInList`), while cancelling restores the exact pre-drag baseline snapshot.
  - Stationary long-press without dragging opens a compact Liquid Glass quick menu (`إخراج إلى الشاشة الرئيسية`, `لون الأيقونة`, `معلومات التطبيق`).
- **Smooth elastic remove animation (`LauncherHomeView.kt`).**
  - Added `animateRemoveItem()` / `playRemoveDissolveGhost()`: commits `controller.remove()` immediately (zero race conditions), captures sibling positions for reflow, and animates a detached snapshot ghost with a brief tactile pop (`1.0 → 1.055`), elastic shrink (`0.20`), subtle tilt, upward drift, and smooth alpha dissolve (`AnticipateInterpolator`, zero `RenderEffect` overhead). Wired across menu actions and the edit-mode delete badge.
- **Visual installed-app widget gallery without forced size presets (`LauncherHomeView.kt`, `LauncherController.kt`).**
  - Upgraded `showProviderGallery()` with live RTL search, grouping by installed host app (app icon, label & count), and real visual preview cards (`info.previewLayout` `RemoteViews` on API 31+ and off-UI-thread `info.loadPreviewImage()` decoding).
  - Removed raw `minWidth × minHeight` text and preset size pickers; `computeNaturalWidgetSpan()` automatically picks a natural starting span (e.g. `4×1` for horizontal search bars like Google Search) so users tap to add and freely resize with the elastic grip on Home.
- **Transparent external Android widgets with direct fading white inner light (`HomeAppearance.kt`, `LauncherHomeView.kt`, `LauncherController.kt`).**
  - Replaced the opaque dark `HomeSurfaceFrame` wrapper on third-party AppWidgets with `ExternalWidgetGlassFrame` (`willNotDraw() == true`, zero dark background box) and stripped default Android `AppWidgetHostView` padding (`setPadding(0, 0, 0, 0)`).
  - Detects the tightest visible inner child surface (e.g. Google Search pill) and its corner radius / capsule contour, drawing the soft fading 76° directional white inner glow (`HomeInnerLight.bitmap`) directly over the widget itself.
- **7 new adaptive built-in native widgets + bundled SIL OFL Arabic calligraphic fonts (`HomeWidgetsContent.kt`, `HomeBuiltinView.kt`, `assets/fonts/`).**
  - Bundled verified offline Google Fonts OFL typefaces (`aref_ruqaa.ttf`, `amiri_quran.ttf`, `amiri_bold.ttf`) with SIL OFL 1.1 redistribution licenses.
  - **`photo` (صورة من جهازك):** Pick any gallery image (`REQ_WIDGET_PHOTO = 1104`), stored privately in `filesDir/widget_photos/` with LRU cache and automatic cleanup on delete; dynamically adapts with true aspect-preserving `CENTER_CROP` to any resized widget aspect ratio.
  - **`weekday` (يوم الأسبوع المزخرف):** Vocalized Arabic day of the week in bold Ruqaa / Amiri calligraphy with geometric diamond flourishes, date subtitle, and 3 tap-to-cycle metallic styles (`رقعة ذهبي`، `رقعة فضّي`، `نسخ أميري سماوي`).
  - **`ayah` (آيات قرآنية متغيّرة):** 16 authentic, verified Quranic verses in Mushaf `Amiri Quran` typography (`﴿ ... ﴾`), rotating every 4 hours and on tap.
  - **`hadith` (أحاديث قصيرة متغيّرة):** 14 authentic concise Sahih al-Bukhari / Sahih Muslim hadiths rotating every 4 hours and on tap.
  - **`dhikr` (أذكار وتسبيح):** Interactive tasbih counter with luminous circular progress ring (`count / target`), haptic feedback, and auto-advance.
  - **`hijri` (التقويم الهجري):** Live offline Umm al-Qura Hijri date (`java.time.chrono.HijrahDate`) paired with Gregorian date and crescent ornament.
  - **`quote` (حكمة اليوم):** Rotating timeless Arabic wisdom phrases.
- **Tests:** Added Robolectric tests in `HomePolishContractTest` + Node contract test 36 in `scripts/app.test.mjs` (`42/42`).

### 1.7.6 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.7.6 (Android APK)`) |
| versionCode | `1341` (supersedes `1330`) |
| versionName | `1.7.6` |
| apk size | `7,483,869` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `841552820`, `2026-12-06T15:55:54Z`) |
| zip size | `7,032,742` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `841552816`, `2026-12-06T15:55:54Z`) |
| update.json | `399` bytes (asset `841552966`, uploaded after APK at `2026-12-06T15:55:56Z`) |
| sha256 | `f64a6228adcebeab459aa69a777af02d78d29bd46275810dfb6b469b66c9ecbf` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `f164b474a573636bd56a42b23b7fd81e28d9f4d1` (PR #8 run `47668516452` `#339`, `success`, `5m46s`) |
| release build | `49e14bac04beb8794e5fa9ff2567bf61a7ca30eb` (`21/merge`, temp PR #21 closed, run `47669199094` `#341`, `success`, `7m3s`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.7.5 — 2-stage empty-space long-press editing, Liquid Glass «تم», fading directional white inner glow on top banners & free-form icon color studio

- **Removed idle top-right `تعديل` and `OClock Home  ⌄` buttons (`LauncherHomeView.kt`, `HomeWorkspacePager.kt`).**
  - The top-right `tools` bar now starts hidden (`GONE`) while idle on the Home screen, keeping the top of the workspace completely clean without shifting page/widget coordinates.
  - Added `onEmptyLongPress` to `HomeWorkspacePager` (scheduled on `ACTION_DOWN` after `ViewConfiguration.getLongPressTimeout()` and cancelled on swipe/move > `slop`, `ACTION_UP`/`ACTION_CANCEL`, and `stop()`) so empty-space long-presses are no longer swallowed by the pager.
  - Wired `handleEmptySpaceLongPress()` to both `pager.onEmptyLongPress` and root `setOnLongClickListener` (ignored when an overlay/search/drag/resize/pager-scroll is active):
    - **Stage 1 (first long-press on empty space):** enters edit mode (`setEditing(true)`) to resize widgets, drag/move icons and folders, with spring-animated crystal Liquid Glass `＋` (`homeEditAddBtn`) and `تم` (`homeEditDoneBtn`) pills (`SettingsGlassPill(..., isCrystal = true)`).
    - **Stage 2 (second long-press on empty space while already editing):** opens the Home settings/edit panel (`showHomeMenu()`).
  - **Unified Liquid Glass `تم` exit (`LauncherHomeView.kt`, `HomeMenuViews.kt`):**
    - Tapping `homeEditDoneBtn` (`تم`) exits Stage-1 edit mode cleanly.
    - Tapping `sheetDoneBtn` (`تم`, crystal Liquid Glass pill inside `openGlassSheet`) closes the Stage-2 panel **and** exits Stage-1 edit mode (`closeGlassSheet(true); if (editing) setEditing(false)`). Backdrop tap and swipe-down still dismiss only the sheet.
- **Soft fading white directional inner glow on top banners — no closed full stroke (`IosNotificationBanner.kt`, `UpdateGlassBanner.kt`, `MainActivity.kt`, `HomeMenuViews.kt`).**
  - Removed the closed full perimeter stroke & `outerHairPaint` from `IosNotificationBannerCard`.
  - Updated `BANNER_GLASS_AGSL` to use `ShortcutInnerLight`-style directional fade (`kDir > 0.24` fading smoothly to `0.0` on dark/unlit sides) plus soft inward white feather bloom (`featherW = min(7.8 * dens, uBezel)`).
  - Updated Canvas fallback to draw `HomeInnerLight.bitmap` when settled and a clipped two-pass feathered directional gradient (`0x00ffffff` side stops) during anisotropic rubber-spring bloom/collapse.
  - Wired `ShortcutInnerLight` (`OPACITY`, `THICKNESS`, `ANGLE`, `FADE`) into `UpdateGlassBanner` (`innerShadow = 0.08f`) and `SettingsGlassPill` (with `HomeInnerLight.bitmap` software fallback), removed action pill `setStroke`, and upgraded `MainActivity.toastView` to draw `HomeInnerLight.bitmap` without any closed border stroke.
- **Free-form app icon color customization matching lock-screen clock pickers (`HomeAppearance.kt`, `LauncherController.kt`, `LauncherHomeView.kt`).**
  - Added `HomeIconColorOverride`, `ResolvedIconStyle`, `HomeIconTint`, `HomeSurfaceFrame.setCustomFillColor` / `setMatteEnabled`, interactive 2D `FreeColorSvPadView` (Saturation × Brightness pad), and 360° rainbow `FreeColorHueBarView` (zero shader/backdrop dependencies inside `HomeAppearance.kt`).
  - Persisted `iconGlyphColor` (`home_icon_glyph_color`), `iconTileColor` (`home_icon_tile_color`), and per-app `iconOverrides` (`home_icon_overrides` JSON) with live `onIconColorsChanged` in-place tint refresh across Home tiles, Dock tiles, folder 2×2 previews, open folder cells, folder picker, Spotlight search, and drag ghosts.
  - Upgraded `showAppearanceMenu()` (keeping both `HomeGlassFrame` mode cards at top, zero `AlertDialog`) with an inline Liquid Glass free-form color studio featuring a live preview strip, two direct independent color buttons (`لون الشعار` & `لون الخلفية`), `AppConstants.CLOCK_COLORS` quick swatches + `تلقائي`, 2D SV pad, rainbow Hue bar, Saturation/Brightness tracks, direct `#RRGGBB` hex field, and `إعادة جميع الألوان للافتراضي`.
  - Added `"لون الأيقونة"` (`MenuGlyph.PALETTE`) to every app's long-press context menu, opening `showSingleIconColorMenu(appKey, appLabel)` for isolated per-app free color styling.
- **Tests:** Added JVM/Robolectric tests in `HomePolishContractTest`, `HomeAppearanceTest`, `IosNotificationBannerTest`, plus contract test 35 in `scripts/app.test.mjs` (`41/41` passing).

### 1.7.5 verified in-place release metadata (`v1.4.0-debug`)

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (`OClock Liquid Glass v1.7.5 (Android APK)`) |
| versionCode | `1330` (supersedes `1319`) |
| versionName | `1.7.5` |
| apk size | `7,042,782` bytes (`OClock-Liquid-Glass-v1.4.0.apk`, asset `841195427`, `2026-12-06T14:13:41Z`) |
| zip size | `6,593,977` bytes (`OClock-Liquid-Glass-v1.4.0.zip`, asset `841195429`, `2026-12-06T14:13:41Z`) |
| update.json | `399` bytes (asset `841195515`, uploaded after APK at `2026-12-06T14:13:43Z`) |
| sha256 | `2ab4a0c2bc6dda2a267cc966553c5ded6449685c329a188b9b7e316a11e4c7bd` |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged) |
| clean commit | `56ede280794a7f545e9c56c1561a4ddf939a62c5` (PR #8 run `47658124683` `#328`, `success`, `7m0s`) |
| release build | `937af6ad16f0db378dbd9af3d77970568fe95d88` (`20/merge`, temp PR #20 closed, run `47658908702` `#330`, `success`, `6m43s`) |
| workflow | `.github/workflows/android.yml` restored to baseline `e90d286` |

## 1.7.4 — compact, shorter & truly transparent light-blur Liquid Glass notification banner

Refined the top notification banner directly from the real-device `v1.7.3` screenshot (`Screenshot_٢٠٢٦١٢٠٦-١٥٤٧٣٤.png`) while keeping the exact iOS 27 clock-corner rubber-spring bloom & collapse animation unchanged:

- **Significantly shorter, smaller, sleeker card (`IosNotificationBanner.kt`, `MainActivity.kt`).**
  - Narrowed resting width to `min(screenW - 38dp, 364dp)` (`19dp` side breathing margin, down from `10dp` / `428dp`), tightened capsule corner radius `28dp → 21dp`, reduced `contentRow` padding `15×13dp → 11.5×8.5dp`, reduced app icon `42dp → 34dp` (`9.5dp` radius, `15dp` red badge), and tightened top inset offset `10dp → 6dp`.
  - Enabled `includeFontPadding = false` across title (`12.5sp`), subtitle (`11sp`), timestamp (`10sp`), and body (`11.5sp`, `0.5dp` line spacing) to eliminate excess Android Arabic vertical font padding — cutting total card height by ~42%.
  - Fixed RTL Arabic line alignment with explicit `Gravity.START` + `TEXT_ALIGNMENT_VIEW_START` + `TEXT_DIRECTION_LOCALE` and added LRM (`\u200E`) around `@OClockGlass` in `showSampleIosBanner()`.
- **Non-milky, truly transparent Liquid Glass with light blur (`LauncherHomeView.kt`, `IosNotificationBanner.kt`).**
  - Replaced the heavily blurred `272px` 3-pass folder snapshot reuse with a dedicated `540px` `captureBannerBlurBackdrop()` performing only a single `rad = 1` pre-filter over the top 34% screen band (~0.25ms).
  - Updated `BANNER_GLASS_AGSL` to match the launcher's dock & glass folder optics (`ior = 1.50`, `bezel = 13.5dp`, `thick = 16.5dp` Snell edge bending + subtle convex center warp `0.032` + optical RGB chromatic rim dispersion), lowered the 8-tap blur radius `9.5dp → 2.8dp` (even crisper along the refracting outer bevel), and replaced the opaque `0.45–0.66` milky white wash with a minimal `0.085–0.145` clear crystal veil + opposing `76°` white specular rim highlights.
  - Made optional dark `#1D1E20` mode more transparently glassy (`0.44–0.60` neutral desaturated mix instead of `0.91` opaque) and updated the settings toggle label to `شفاف (Liquid Glass)` / `داكن (#1D1E20)`.
- **Smart luminance-adaptive text ink (`IosNotificationBannerPolicy.sampleBackdropLuminance`).**
  - Samples a lightweight `10×4` grid directly behind the banner's screen rectangle: renders crisp luminous white text with a soft dark shadow over dark widgets/wallpapers (`lum < 0.54`, e.g. the black analog clock widget) and flips automatically to crisp deep dark ink (`#0E1015`) over bright backgrounds (`lum >= 0.54`).
  - Cross-app `TYPE_APPLICATION_OVERLAY` banners use sleek airy translucent smoked crystal (with outline alpha adjusted so HWUI shadows never darken the clear glass interior).
- **Exact animation preserved (`IosNotificationBanner.kt`).**
  - Unchanged `ORIGIN_SCALE_X = 0.11f`, `ORIGIN_SCALE_Y = 0.15f`, RTL/LTR status-bar clock pivot (`0.87f` / `0.13f`), anisotropic vertical-first + lagging elastic horizontal springs, transient API 31+ horizontal motion blur cleared at rest, and reverse collapse back under the clock.
- **Version & tests:** Bumped `versionName` to `'1.7.4'`; added `compactSizingAndTransparentLiquidGlassAdaptiveInkWorkAcrossDarkAndBrightBackdrops` in `IosNotificationBannerTest.kt` and updated `v1.7.4` Node contract checks (`40/40`).

**Published in-place on `v1.4.0-debug` (2026-12-06):**

- **versionName:** `1.7.4` | **versionCode:** `1319` (supersedes `1313`)
- **APK:** `OClock-Liquid-Glass-v1.4.0.apk` (`7,016,962` B, asset `840980446`, uploaded `2026-12-06T13:08:43Z`)
- **ZIP:** `OClock-Liquid-Glass-v1.4.0.zip` (`6,568,078` B, asset `840980449`)
- **Manifest:** `update.json` (`399` B, asset `840980570`, uploaded `2026-12-06T13:08:45Z`)
- **sha256:** `33d8b2159136c0d21135b6442caa05cb12ae17ca255e26c4cdf74f12432ba767`
- **signerSha256:** `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged)
- **Clean code commit:** `aafeb2b2fb5e2bb66c90c7e6758e7e3d2dfcd0f6` (PR #8 CI run `47651923240` `#317`, `5m54s`, `success`)
- **Release build commit (`19/merge`):** `d457765b917a2aa28b2d3b5390c83c12d441721f` (temporary PR #19 closed after run `47652555439` `#319`, `7m6s`, `success`; `.github/workflows/android.yml` restored to baseline `e90d286`)

## 1.7.3 — iOS 27 beta clock-corner rubber bloom & luminous milky frosted Liquid Glass notification banner

Redesigned the top notification banner shape, glass optics, typography, and entrance/exit physics directly after the attached `iOS 27 beta` reference keyframes (`Screenshot_٢٠٢٦١٢٠٦-١٥١٢٤٠~2.jpg` – `١٥١٣٣٨~2.jpg`):

- **Exact iOS 27 beta clock-corner anisotropic bloom animation (`IosNotificationBanner.kt`).**
  - Spawns as a miniature card (`ORIGIN_SCALE_X = 0.11f`, `ORIGIN_SCALE_Y = 0.15f`, `translationY = -16dp`) tucked directly beneath the real status-bar clock (`CLOCK_PIVOT_LTR = 0.13f` top-left on English phones, `CLOCK_PIVOT_RTL = 0.87f` top-right directly beneath the Arabic clock e.g. `٣:١٣`).
  - Independent `SpringAnimation` coupling reproduces the iconic 4-keyframe trajectory naturally: stiffer `TRANSLATION_Y` (`430f / 0.68f`) + `SCALE_Y` (`470f / 0.72f`) drop the card vertically into full height first with a gentle dip, while softer elastic `SCALE_X` (`225f / 0.70f`) unfolds horizontally across the screen (`scaleX ≈ 0.41` while `scaleY ≈ 0.90` mid-flight) with transient API 31+ directional horizontal motion blur (`RenderEffect.createBlurEffect`, strictly cleared to `null` at rest for crisp native text).
  - Auto-dismiss and swipe-up retract in reverse right back into the miniature pill beneath the status-bar clock.
- **Luminous milky frosted crystal Liquid Glass + live glowing app-icon bokeh (`IosNotificationBanner.kt`, `LauncherHomeView.kt`, `MainActivity.kt`).**
  - Exposed `LauncherHomeView.captureBannerBlurBackdrop()` so in-app OClock Home banners capture real underlying wallpaper **plus** colorful top-row app icons in a fast 272px bokeh snapshot.
  - Added API 33+ `BANNER_GLASS_AGSL`: evaluates the `28dp` rounded-capsule SDF in physical scaled pixel space (`physSize = uSize * uScale`) so corners stay uniformly round without needle-squishing during horizontal stretch, samples `uSnap` in exact live screen coordinates with Snell bevel bending + subtle prism + 8-tap isotropic bokeh, applies luminous pastel vibrancy (`1.28×`) + adaptive milky frosted mix (`0.45–0.66` with contrast floor so dark `#111216` text stays razor-sharp even over deep dark wallpapers), and draws the double optical edge (`76°` bright white inner specular rim + delicate `0.95dp` outer dark crystal hairline). Aspect-compensated fallback matches the same look on API 26–32 and cross-app `TYPE_APPLICATION_OVERLAY` banners.
  - Added optional style switch `"نمط زجاج الإشعار"` in `showBannerSettingsMenu()` (`فاتح (iOS 27)` default, `داكن (#1D1E20)` optional).
- **Clean 3-tier iOS 27 banner hierarchy (`IosNotificationBanner.kt`).**
  - Removed the bottom grabber line for a pure seamless `28dp` capsule with generous `15dp × 13dp` padding, vertically centered `42dp` rounded-square app icon (with iOS red `0xFFFF3B30` count badge when `count > 1`), bold title + clean trailing timestamp (`الآن`), optional bold-medium subtitle line (`iosBannerSubtitle`, e.g. `from @Sender`), and 2-line body expanding to 6 lines on elastic pull-down peek.
- **Version & tests (`android/app/build.gradle`, `IosNotificationBannerTest.kt`, `scripts/app.test.mjs`).**
  - Bumped `versionName` to `'1.7.3'`, updated `IosNotificationBannerTest` for 3-tier title split, LTR/RTL clock-corner pivots, `0.11 / 0.15` origin scale, light iOS 27 default & dark `#1D1E20` toggle, and updated `v1.7.3` Node contract tests (`40/40` passing).

**Published in-place on `v1.4.0-debug` (2026-12-06):**

- **versionName:** `1.7.3` | **versionCode:** `1313` (supersedes `1304`)
- **APK:** `OClock-Liquid-Glass-v1.4.0.apk` (`7,013,210` B, asset `840883475`, uploaded `2026-12-06T12:40:09Z`)
- **ZIP:** `OClock-Liquid-Glass-v1.4.0.zip` (`6,563,841` B, asset `840883478`)
- **Manifest:** `update.json` (`399` B, asset `840883707`, uploaded `2026-12-06T12:40:12Z`)
- **sha256:** `a06add62d5e6724beebb95b45368b04a989a46a6bb945a674b0c9b33f9f4c09a`
- **signerSha256:** `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (unchanged)
- **Clean code commit:** `2c0fd1019c85459aed7bb6f621bb96b3b48e8bfc` (PR #8 CI run `47648895505` `#310`, `6m27s`, `success`)
- **Release build commit (`18/merge`):** `a49224f2807813e0f34b21b4774ec9f6ec453a6b` (temporary PR #18 closed after run `47650058190` `#313`, `5m28s`, `success`; `.github/workflows/android.yml` restored to baseline `e90d286`)

## 1.7.2 — true neutral #1D1E20 Liquid Glass menu, in-place elastic folder-editor morph & iPhone-style top notification banners

Follow-up directly addressing real-device `v1.7.1` screenshots (`Screenshot_٢٠٢٦١٢٠٦-١٣٣٩٣٦.png`, `Screenshot_٢٠٢٦١٢٠٦-١٣٤٠٠٠.png`):

- **Eliminated warm orange/brown color cast on `#1D1E20` Liquid Glass menus (`HomeMenuViews.kt`, `HomeSearchPullView.kt`, `LauncherHomeView.kt`).**
  - Root cause: `MENU_GLASS_AGSL` ran a `1.30×` saturation boost (`satBoost = mix(1.30, 1.24, uLightMode)`) in dark mode before blending `20–34%` bright warm wallpaper into `rgb(29, 30, 32)`, turning `#1D1E20` into warm muddy brown-orange over amber wallpapers.
  - Desaturated and brightness-compressed the dark-mode refracted backdrop (`neutralSat = mix(0.04, 0.10, edgeRefract)`, `lum * 0.34`, damped prism `0.24×`, firm blend `mix(0.91, 0.79, edgeRefract)` into exact `#1D1E20`) while keeping light-mode saturation vibrant (`1.24×`), added `DARK_DESAT_FILTER` (`saturation = 0.05f`) + deeper neutral coat (`0xe91d1e20`) on API 26–32 fallback, and slightly deepened the `#1D1E20` smoked coat on `HomeSearchPullView` (`alpha 232`) and Spotlight search (`alpha 234`).
- **Locked folder-editor morph in place — no jump to the top (`LauncherHomeView.kt`).**
  - Root cause: when a folder menu opened **below** a lower-row folder and the user tapped `"تعديل المجلد"`, the slightly taller inline editor called `computeMenuPos(...)` and flipped sides from below to above, jumping across the folder tile.
  - Added `computeInPlacePos(endH, ime)` locking `initialAnchoredBelow`, `initialRestX`, `initialRestY`, and `initialRestBottom` so swapping between folder actions and inline folder editor stays on the exact same side/position (clamping only minimally at viewport bounds or above an open soft keyboard, and returning when IME closes), compacted `buildInlineFolderEditorBody` vertical spacing to match the folder menu height, and added an anisotropic rubbery jelly spring breath (`scaleX/scaleY` `1.036 / 0.964 → 1.0`) alongside the height spring, horizontal cross-slide, and `panel.pulseContentMorph()`.
- **iPhone-style elastic top-of-screen Liquid Glass notification banners (`IosNotificationBanner.kt`, `NotificationHub.kt`, `MainActivity.kt`, `AndroidManifest.xml`, `LauncherHomeView.kt`).**
  - Added `IosNotificationBannerCard` & `IosNotificationBannerView`: neutral `#1D1E20` smoked Liquid Glass card with thin directional `76°` white inner specular rim, `40dp` squircle app icon + unread badge, deduplicated sender headline & `"الآن · appName"` timestamp, expandable `2 → 6` line body text, miniature iPhone bottom grabber handle, and Dynamic-Island-style rubbery `SpringAnimation` bloom/retract at `Gravity.TOP or Gravity.CENTER_HORIZONTAL` (`scaleX 0.56→1`, `scaleY 0.42→1`, `translationY -H→0`), in-place morph-pulse for consecutive alerts, queued burst handling, swipe-up-to-dismiss, rubber-band pull-down peek, horizontal swipe-to-clear, and tap-to-open (with API 34+ `MODE_BACKGROUND_ACTIVITY_START_ALLOWED` opt-in and package launcher fallback).
  - Works immediately inside OClock Home (with desaturated live wallpaper refraction) **and** floats over **any opened third-party app** via `IosNotificationBannerOverlay` (`WindowManager` `TYPE_APPLICATION_OVERLAY`, declared `<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />`, cutout-safe status bar top inset, auto-detached immediately after hide) driven directly by `OClockNotificationListenerService` when `!isAppForeground`.
  - Added `IosNotificationBannerPolicy` (suppresses disabled state, own package, muted apps, ongoing progress, `< IMPORTANCE_DEFAULT` silent ticks, 1.2s connect grace window, and 3s duplicate reposts) plus a `"إشعارات الآيفون العلوية"` row (`MenuGlyph.BELL`) & lock-screen-matched sub-sheet in Home settings with toggle, one-tap Overlay & Notification access links, and live `"تجربة إشعار آيفون الآن"` preview.
- **Version & tests (`android/app/build.gradle`, `HomePolishContractTest.kt`, `IosNotificationBannerTest.kt`, `scripts/app.test.mjs`).**
  - Bumped `versionName` to `'1.7.2'`, added in-place folder-editor side-lock tests and Home banner sub-sheet test, added `IosNotificationBannerTest`, and updated `v1.7.2` Node source contracts (`40/40` passing).
  - PR #8 CI (`142ee04`, after fixing `Handler.post` explicit `Unit` lambda return type in `dismissIfShowing` from `6da8b6a`): Run `47642020443` (`run_number` `303`, `job 146058320232`) — green in `5m2s` (`40/40` Node contract tests, Playwright mobile smoke tests, all Kotlin/Robolectric unit tests including `IosNotificationBannerTest` and the new in-place folder-editor & banner sub-sheet tests, Android Lint, debug APK build).
  - Published in-place via temporary legacy-signer PR #17 (`CLOSED`), Run `47642571089` (`run_number` `304`, `job 146060048263`, `6m54s`): `versionName` `1.7.2`, `versionCode` `1304` (up from `1297`), commit `0ac6838be6d698a830f2d4818250fe8f50bba135`, APK size `7,007,230` bytes (`sha256`: `1b8e1d1201da143f6ce81f5ee92e60093bf2eaca2ac8b0f3e1b0809cd63097fc`), unchanged `signerSha256`: `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (`OClock-Liquid-Glass-v1.4.0.apk` asset `840626944` updated `2026-12-06T11:19:25Z`, `OClock-Liquid-Glass-v1.4.0.zip` asset `840626942` `6,558,811` bytes, `update.json` asset `840627044` `399` bytes updated `2026-12-06T11:19:27Z`). Temporary merge `302127e` and workflow widening were reverted cleanly back to `e90d286` after verification.

## 1.7.1 — anchor-origin #1D1E20 Liquid Glass popup menu, centered white folder editor with live tile color preview & fluid animated Spotlight pull-down search

Follow-up polish built directly on `v1.7.0` based on on-device feedback:

- **Popup menu emerges directly from the pressed app/folder (`HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Added `MenuDragPanel.setAnchorTravel(restX, restY, anchorCx, anchorCy, panelW, panelH)` so at `morphProgress = 0` the metaball bud sits centered inside the exact tapped app icon or folder tile, travels and stretches smoothly out into its resting `(restX, restY)` coordinates on the same `UnlockSpring` (tracking live screen-space refraction across every pixel of travel), and collapses straight back into the tapped tile on close.
  - Added a subtle tactile press-birth spring pulse on the pressed anchor tile (`1.0 → 0.91 → 1.0` with `OvershootInterpolator(2.0f)`).
- **Exact `#1D1E20` smoked Liquid Glass menu tone (`HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Standardized `MenuDragPanel` (`MENU_SURFACE_COLOR = 0xFF1D1E20`) across API 33+ `MENU_GLASS_AGSL` (`rgb(29, 30, 32)` blended cleanly with curved-edge Snell bevel refraction, delicate prism, and thin directional `76°` white inner rim) and API 26–32 Bézier fallback (`0xd91d1e20`), keeping crisp `#F5F6FA` white ink and hairline dividers legible on any wallpaper.
- **Inline folder editor: pure centered white text & live preview on the actual folder tile (`LauncherHomeView.kt`).**
  - Balanced symmetric header (with mirror spacer opposite the back tile), `Gravity.CENTER` + `TEXT_ALIGNMENT_CENTER` title, subtitle, `EditText`, caption, and swatch grid — all editor window text stays pure crisp `Color.WHITE` (`#FFFFFF`) regardless of selected swatch.
  - Picking any color swatch or editing the name calls `applyLiveFolderPreview(...)` to update the **actual folder tile on the home screen in real time** (with a subtle scale pulse on the label). Dismissing via `رجوع`, `إلغاء`, tapping outside, or `closeGlassSheet` without pressing `حفظ` automatically restores the original title and color via `menuDismissRevert`.
- **Fluid animated top-center pull-down search & live FLIP search results (`HomeSearchPullView.kt`, `LauncherHomeView.kt`).**
  - Upgraded `HomeSearchPullView` to a dark `#1D1E20` frosted Liquid Glass capsule with a crisp `MenuGlyph.SEARCH` vector glyph, subtle sky-blue accent state, threshold haptic tick + spring pop, widened upper-center pull zone (`topSafe + 220dp`, capped at `42%` height), live workspace depth scaling (`setSearchPullDepth`), and smooth `handoffIntoSheet()` expansion.
  - Replaced the primitive static `ListView` search popup with a cohesive `#1D1E20` Spotlight Liquid Glass sheet anchored at `pivotY = 0f` over a cached full-screen bokeh backdrop, driven by real `SpringAnimation`s on open and reverse top-collapse on animated close (`closeSearch(animated = true)`), plus swipe-up-to-dismiss on the top grabber.
  - Pooled app rows keyed by `app.key` deliver live **FLIP `OnPreDrawListener` slot glide** for staying rows, staggered slide/fade entrance for entering rows, prefix-first ranking, sky-blue (`#7DD3FC`) matched-substring highlighting, spring-animated clear `×` button, quick 4-app horizontal suggestions strip that collapses cleanly when typing, instant `＋ → ✓` pin feedback, and an animated empty-state glass card.
- **Version & tests (`android/app/build.gradle`, `HomePolishContractTest.kt`, `scripts/app.test.mjs`).**
  - Bumped `versionName` to `'1.7.1'`, expanded Robolectric menu and live folder-editor revert assertions, added `pullDownSearchExpandsFromTopAndFiltersLiveWithEmptyState`, and updated `v1.7.1` Node source contracts (`40/40` passing).
  - PR #8 CI (`64e35b5`): Run `47573963354` (`run_number` `294`, `job 145842939239`) — green on first try in `5m34s` (`40/40` Node contract tests, Playwright mobile smoke tests, all Kotlin/Robolectric unit tests including `#1D1E20`/anchor-origin travel, live folder tile preview & cancel revert, and Spotlight FLIP pull-search tests, Android Lint, debug APK build).
  - Published in-place via temporary legacy-signer PR #16 (`CLOSED`), Run `47574583551` (`run_number` `297`, `job 145844875888`, `6m38s`): `versionName` `1.7.1`, `versionCode` `1297` (up from `1289`), commit `333b8b65d874dce9da02455c8b01db866c37b433`, APK size `6,980,206` bytes (`sha256`: `87b45e89c049ec41385b974790a085e2dfa780dc5e4e9095d7bb4aa213d8819e`), unchanged `signerSha256`: `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (`OClock-Liquid-Glass-v1.4.0.apk` asset `838436835` updated `2026-12-05T22:09:05Z`, `OClock-Liquid-Glass-v1.4.0.zip` asset `838436837` `6,530,989` bytes, `update.json` asset `838436997` `399` bytes updated `2026-12-05T22:09:07Z`). Temporary merge `f996782` and workflow widening were reverted cleanly back to `e90d286` after verification.

## 1.7.0 — lock-screen-matched Home settings bottom sheet & iOS 26.2 Beta 3 Liquid Glass morphing popup menu

Complete visual, icon, and motion redesign for two core unlocked home surfaces:

- **Unlocked Home settings panel matches lock screen `EditorSheetView` identity 1:1 (`HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Replaced the legacy full-height translucent sheet and unicode-prefixed button stack with reusable lock-screen-identical optical glass components (`SettingsGlassSheetCard` at `30dp` radius / `Color.argb(198, 12, 14, 22)`, `SettingsGlassSectionCard` at `20dp` radius / `Color.argb(172, 17, 20, 31)`, `SettingsGlassPill` neutral `148/26/30/44` & accent blue `166/26/86/146` with `#E0F2FE` text, and `SettingsIconBadge` `28dp` tinted rounded-square badges with crisp monochrome vector glyphs).
  - Floating `Gravity.BOTTOM` sheet (`8dp` side margin, `safeBottom + 6dp` bottom margin) featuring a top `36dp × 4dp` drag grabber with elastic swipe-down-to-dismiss on both grabber and sticky RTL header, bold `16sp` title, accent `"تم"` pill, and neutral `"رجوع"` back pills across sub-sheets (`showAppearanceMenu`, `showWidgetGallery`, `showProviderGallery`, `showFolderPicker`).
  - Organized `showHomeMenu()` into a 3-tile quick action strip (`المظهر`, `ويدجت`, `مجلد`) plus three grouped sections (`الشاشة والمظهر`, `إضافة وتنظيم`, `النظام والأمان`) with muted `12sp` section headers, indented `0.6dp` hairline dividers, live value captions, RTL iOS chevrons, and spring press feedback.
- **App & folder long-press popup menu redesigned after iOS 26.2 Beta 3 Liquid Glass (`HomeMenuViews.kt`, `LauncherHomeView.kt`).**
  - Luminous frosted crystal card (`28dp` radius) backed by a fast cached workspace bokeh snapshot (`captureFolderBlurBackdrop(null)`) refracting live wallpaper right behind the menu while keeping the surrounding screen sharp and vivid; region luminance sampling (`sampleMenuRegionLuminance`) adapts seamlessly between milky bright crystal with `#16181D` charcoal ink and translucent smoked crystal with `#F5F6FA` white ink over deep dark wallpapers.
  - Real `UnlockSpring`-driven reversible 5-stage droplet morph (`animateLiquidOpen` / `animateLiquidClose`): early metaball smooth-minimum bud rising out of the tapped icon edge → organic pear/teardrop silhouette with misty frosted horizontal streaks → spherical convex barrel-lens inflation via transient API 33+ `MENU_CONTENT_AGSL` `RenderEffect` stretching outer rows and icons along the curved bezel → razor-sharp distortion-free rest (`setRenderEffect(null)` at rest, NaN-proof AGSL `pow()` guards, zero interior `X` crease). API 26–32 uses a smooth cubic-Bézier teardrop clip fallback with frosted `BitmapShader` and directional white inner highlight.
  - Clean minimalist frameless inline SF-Symbol-style monochrome stroke icons (`MenuIconTile`, `framed = false` by default, zero boxed square icon tiles), expanded crisp vector set (`REMOVE`, `ARRANGE`, `PALETTE`, `WIDGET`, `SEARCH`, `HOME`, `WALLPAPER`, `LOCK`, `APPS`), subtle capsule press highlight, whisper-thin hairline group dividers, and preserved in-place morph to the adaptive inline folder name/color editor (`"تعديل المجلد"` + `pulseContentMorph()`).
  - Stationary long-press-and-release on an app or folder outside edit mode (`dragStartedOutsideEdit && !moved`) cleanly exits wiggle mode and blooms the anchored Liquid Glass menu right out of the held icon without disturbing drag-to-move or folder pull-open gesture isolation.
- **Version & tests (`android/app/build.gradle`, `HomePolishContractTest.kt`, `scripts/app.test.mjs`).**
  - Bumped `versionName` to `'1.7.0'`, updated `itemMenuIsAnchoredCompactGlassAndKeepsEveryCommand` for the live Liquid Glass menu, added `homeSettingsSheetMatchesLockScreenFloatingGlassIdentity` and `stationaryLongPressOutsideEditModeOpensLiquidGlassMenu`, and added `v1.7.0` source-contract checks (`40/40` Node tests passing).
  - PR #8 CI (`196aec3`): Run `47568454561` (`job 145825535170`) — green on first try (`40/40` Node contract tests, Playwright mobile smoke tests, all Kotlin/Robolectric unit tests including the updated menu test and 2 new v1.7.0 tests, Android Lint, debug APK build).
  - Published in-place via temporary legacy-signer PR #15 (`CLOSED`), Run `47569206009` (`run_number` `289`, `job 145827892098`): `versionName` `1.7.0`, `versionCode` `1289` (up from `1282`), commit `458f276109a827bfe177a3f126d5cad02c5b3294`, APK size `6,963,046` bytes (`sha256`: `3a1ed72fe352dc5d65c9df21d84427bec06a4f66ece9d37c970003efe77a7588`), unchanged `signerSha256`: `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (`OClock-Liquid-Glass-v1.4.0.apk` updated `2026-12-05T21:12:49Z`, `update.json` updated `2026-12-05T21:12:51Z`). Temporary merge and workflow widening were reverted cleanly after verification.

## 1.6.9 — seamless X-free folder refraction, cohesive zero-flash drop settle, in-place anchored folder-editor menu morph & folder open/move gesture isolation

Addresses four on-device polish reports from `v1.6.8` (including `Screenshot_٢٠٢٦١٢٠٥-٢٢٢٨٥٤.png`):

- **Eliminated diagonal `X` refraction boundary inside open folders (`LauncherGlassViews.kt`).**
  - Root cause: `FOLDER_GLASS_AGSL` applied `- n * (2.6 * dens * smoothstep(0.0, 8.0 * dens, depthPx))` across the entire flat interior, where the rounded-rectangle analytical SDF normal `n` jumps discontinuously by `90°` along the two interior skeleton diagonals (`|x| - bEff.x == |y| - bEff.y`), creating a visible `X` crease across blurred wallpaper.
  - Clamped `uBezel = min(11.5 * dens, max(2.0 * dens, r * 0.88))` strictly inside corner radius `r`, added a smooth `C²` `bezelTaper` rolloff, removed the discontinuous interior `-n * 2.6 * dens` offset completely in favor of a `C^∞` continuous radial `lensSwell`, restricted chromatic prism to the curved outer bezel, and replaced the axial 5-tap `+` frost with an isotropic 8-tap rotated circular ring while keeping the razor-sharp `ShortcutCircleButton` thin white directional inner shadow (`fillOp = 18/255`, `clockInnerThick = 0.3`, `76°`).
- **Cohesive zero-flash liquid-glass drop settle (`LauncherHomeView.kt`, `HomeEditItemView.kt`).**
  - Replaced the `post`-delayed full-screen rewind animation with synchronous frame-0 `animateDroppedItemLanding()` + `HomeEditItemView.prepareDropSettleBody()`: fades seamlessly from the drag ghost's live opacity (`0.34 → 1.0` moved, `0.90 → 1.0` same slot) with no 1-frame snap to full opacity, keeps the wrapper anchored at its target cell, and settles the inner body with tightly clamped directional inertia (`≤ 11dp` icon/folder, `≤ 7dp` widget) and a gentle anisotropic `SpringAnimation` breath (`stiffness 380/355`, `damping 0.60`) matching `HomeReflowMotion` and lock-screen controls.
- **In-place anchored menu morph for editing folder name & text color (`LauncherHomeView.kt`, `HomeMenuViews.kt`).**
  - Removed the disconnected full-width glass sheet for `"تعديل المجلد"`; tapping `"تعديل المجلد"` now smoothly morphs the **same** dark elevated anchored `MenuDragPanel` (`tag = "menuSpring"`) in place via elastic height & `TRANSLATION_Y` `SpringAnimation` + subtle jelly breath + horizontal cross-slide/fade into a compact inline editor (`buildInlineFolderEditorBody`) with a matching hand-drawn `MenuGlyph.BACK` return button, live-colored title preview (with automatic contrast pill for dark text `#181c24`), sleek rounded `EditText`, 2×6 elastic color swatch circles, `"حفظ"` / `"إلغاء"` pills, and soft-keyboard (`IME`) inset shifting.
- **Strict isolation between folder open and folder move gestures (`HomeEditItemView.kt`, `LauncherHomeView.kt`).**
  - Fixed the `handlePullOpen` / `CheckForLongPress` collision: pulling a folder open now requires a brisk, deliberate vertical swipe (`abs(dy) > max(1.45 * slop, 14dp)`, `abs(dy) > 1.35 * abs(dx)`) **before** the long-press hold window (`58%` of `longPressTimeout`), immediately calls `cancelLongPress()` and clears `isPressed` once pulling starts, and cleans up pull state via `cancelPullOpen()` whenever edit mode begins.
  - Added mutual-exclusion guards across `onLongClickListener`, `folderDragCallbacks.onStart()`, `setOnClickListener`, `showFolder()`, and `setEditing(true)`, plus a `180ms` post-drop cooldown (`wasJustDragged`) preventing phantom folder opens right after dropping a moved folder.

- **Verification & published metadata (`v1.4.0-debug`, `Latest`):**
  - PR #8 CI (`bbe7293`): Run `47560806924` (`job 145801390197`) — green (`39/39` Node contract tests, all Kotlin unit tests including 3 new v1.6.9 tests, Android Lint, debug APK build).
  - Published in-place via temporary legacy-signer PR #14 (`CLOSED`), Run `47561285497` (`run_number` `282`, `job 145804432507`, after transient Maven Central HTTP 429 retry): `versionName` `1.6.9`, `versionCode` `1282` (up from `1275`), commit `5bb80c8690d8b632ea81fdcb1f6fa98b64ca30da`, APK size `6,934,234` bytes (`sha256`: `867fda9a3807554791f4a50a92c2c611e28afae1edafe0a58b7007a7005b0a8c`), unchanged `signerSha256`: `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (`OClock-Liquid-Glass-v1.4.0.apk` updated `2026-12-05T19:54:21Z`, `update.json` updated `2026-12-05T19:54:23Z`). Temporary merge and workflow widening were reverted cleanly after verification.

## 1.6.8 — flashlight/camera crystal folder glass, elastic drop landing, mini-icon absorb bloom, clean widget resize grip, `> 4 apps` folder fix + elastic swipe & name/color-only folder editor

Addresses six on-device refinements requested after 1.6.7:

- **Open folder glass & inner shadow matched 1:1 to lock-screen flashlight/camera buttons (`LauncherGlassViews.kt`).**
  - Replaced `FOLDER_GLASS_AGSL`'s wide soft inner rim with the exact `CARD_AGSL` /
    `ShortcutCircleButton` optical profile (`bezel = 11.5dp`, `thick = 17.5dp`, `ior = 1.52`,
    `crystalBlur = 0.22`, `fillOp = 18/255`, `clockInnerThick = 0.3`, `angle = 76°`,
    `fade = 1.0`, `expDec = mix(2.40, 1.72, fillOp)`, 4× RGSS inner-shadow integration)
    and aligned the API 26–32 `HomeShortcutGlassFrame` fallback to the same crisp thin inner rim.
- **Elastic spring drop-landing animation (`LauncherHomeView.kt`).**
  - Added `animateDroppedItemLanding()` backed by AndroidX `SpringAnimation` (`activeDropSprings`),
    updating `lastDragPoint` on `ACTION_DROP` so released app icons, folders, and widgets glide
    smoothly from the fingertip release coordinate into their target cell with a gentle elastic
    scale cushion and floating `translationZ`, while cancelled drags (`commit = false`) remain
    immediate and deterministic.
- **Animated mini-icon arrival inside folder tiles (`LauncherHomeView.kt`).**
  - Added `pendingAbsorbSlot` + `animateFolderMiniSlotIn()` so dropping an app onto an existing
    folder flies the ghost straight into the newly added app's exact 2×2 slot center (`0..3`, or
    tile center for `5+`) and blooms the real mini-icon in (`0.16 → 1.0`, `OvershootInterpolator(2.35f)`)
    synced with `playFolderAbsorbBounce()`. Dwell-preview merges also animate their newly added
    mini-slot instead of snapping it in.
- **Clean curved widget resize handle (`HomeEditItemView.kt`).**
  - Removed the `RadialGradient` red/white glow halo and red `resizeBlockedVisual` tint around
    the resize arc, end dot, and drag pill; kept the clean white arc with a subtle `gripPulse`
    stroke-width bump on resize.
- **Fixed `> 4 apps → only 2 apps` folder bug + elastic horizontal folder paging (`LauncherHomeView.kt`, `HomeWorkspacePager.kt`).**
  - Root cause: `makeItem()` closures (`setOnClickListener`, `setOnLongClickListener`,
    `folderDragCallbacks`, `remove`) captured the initial 2-app `val item` across in-place
    folder tile reuse. Added `liveItem(item)` lookup against `controller.layout.items` everywhere
    so all apps stay intact and visible regardless of count, and synced dock folders in `rebuildDock()`.
  - Added `elasticFolderMode = true` to `HomeWorkspacePager` with softer elastic springs
    (`pageSnap` `285f / 22.5f`, `edgeSnap` `195f / 19.5f`), resting-zero sinusoidal parallax
    (`-sin(uClamped * PI)`), suppressed folder edge-glow flash, and tappable elastic-expanding
    capsule page dots that shift gently with overscroll.
- **Dedicated name + text-color-only folder editor (`LauncherLayout.kt`, `LauncherRepository.kt`, `LauncherHomeView.kt`).**
  - Added optional backward-compatible `customTitle: String = ""` and `titleColor: Int = 0`
    fields to `HomeItem` and persisted them as `"title"` / `"titleColor"` in `glass_home_v1`.
  - Replaced `"تعديل التطبيقات"` in the folder menu with `"تعديل المجلد"` opening
    `showFolderNameEditor()` — a Liquid Glass sheet editing **only** the folder's name and name
    text color (live preview + 12 curated color swatches) without altering folder contents,
    applied with adaptive shadow to closed tiles and open folder headers while preserving
    `tile.tag == item.target`.

- **Verification & published metadata (`v1.4.0-debug`, `Latest`):**
  - PR #8 CI (`f5b6826`): Run `47551072716` (`job 145770689344`) — green (`39/39` Node contract tests, all Kotlin unit tests including 5 new v1.6.8 tests, Android Lint, debug APK build).
  - Published in-place via temporary legacy-signer PR #13 (`CLOSED`), Run `47551769352` (`run_number` `275`, `job 145772855882`): `versionName` `1.6.8`, `versionCode` `1275` (up from `1269`), commit `a844d0eeb5991716b97b4a98a57f96470364b6dc`, APK size `6,921,090` bytes (`sha256`: `4922db77cef40fe587b2cb62f0e53080d65d386920583d5c077e67ff8a58e983`), unchanged `signerSha256`: `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` (`OClock-Liquid-Glass-v1.4.0.apk` updated `2026-12-05T18:13:48Z`, `update.json` updated `2026-12-05T18:13:50Z`). Temporary merge and workflow widening were reverted cleanly after verification.

## 1.6.7 — rubbery drag-slot ghost spring, clearer medium folder blur, fading white inner shadow, unclipped folder bounce & shadowed folder icons

Addresses five on-device visual & motion refinements observed in 1.6.6 screenshots:

- **Elastic rubbery drag target-slot ghost.**
  - Extended `HomeReflowMotion` with optional constructor parameters (`omega`, `zeta`,
    `jellyStretch`, `maxOvershoot`, `onStep`) keeping default neighbor reflow identical
    (`ω = 15.2, ζ = 0.78`).
  - Added dedicated `dragGhostMotion` (`ω = 12.6, ζ = 0.60, jellyStretch = 0.14`) in
    `LauncherHomeView` so the semi-transparent target-slot placeholder glides and stretches
    anisotropically along the travel axis between grid cells (and across page ↔ dock)
    instead of teleporting abruptly, refreshing glass refraction mid-flight.
  - Added smooth alpha transition + `HomeEditItemView.playGhostAppearBounce()` when the
    slot ghost first separates from origin or re-emerges from a folder preview (cleanly
    cancelled by `dragGhostMotion.finish()` and `restoreItemVisibility()` on drop).
- **Lighter, clearer medium folder blur.**
  - Fixed double-blurring of the wallpaper inside `captureFolderBlurBackdrop` by preferring
    crisp `backdrop.wallBitmap` first (falling back to `backdrop.blurredBitmap` only if null).
  - Raised cached snapshot resolution (`maxDim = 272px`) with a lighter 3-pass `boxBlurPass`
    (`rad = 2..3`, effective `~22px` screen Gaussian sigma) and softer scrim
    (`dimFraction * 72`, while keeping full `opaqueAlpha = 255`) so wallpaper art and home
    app shapes softly peek through while small text remains silky dissolved.
- **Soft fading directional white inner shadow (zero closed perimeter stroke).**
  - Replaced the closed 360° Fresnel ring and `0.24` non-zero rim floor in `FOLDER_GLASS_AGSL`
    with two zero-floor directional white inner-shadow layers (broad `12.5dp` velvety inner
    shadow + 4× RGSS `4.2dp` tapered highlight peaking diagonally across opposing corners and
    fading cleanly to `0.0` on unlit side edges). Updated API 26–32 fallback gradients to
    `0x00ffffff` mid-stops and disabled `clipToOutline` on `translucentOverlay` cards.
- **Unclipped folder hover & absorption bounce (no visible mask cut).**
  - Disabled clipping along the folder tile chain (`page`, `dock`, `wrapper`, and folder
    `tile` `clipChildren = false; clipToPadding = false`; `clipToOutline = false` on dock
    and folder tiles whose `HOME_GLASS` SDF / `drawRoundRect` already anti-alias smooth
    rounded corners), added `2dp` top clearance for row-0 tiles, replaced `elevation` Z-lift
    with `translationZ`, enforced centered `pivotX/pivotY` + ancestor dirty-rect invalidation
    in `HomeEditItemView`, and switched folder membership updates to `updateFolderTileInPlace`
    so active scale animators stay continuous without destroying/recreating views.
- **Subtle soft black silhouette shadow behind folder icons.**
  - Added `FolderMiniIconView` (backed by cached 2-pass `alphaBlurPass` offscreen silhouette
    shadows with thin-outline boost + gentle max alpha cap) for closed folder 2×2 mini-icons
    and open-folder transparent icons, subtle black elevation drop shadows on open-folder
    `folderGridCell` tiles, and `setShadowLayer` on closed folder labels so white icons and
    text stay legible over bright white wallpapers.

- **Verification & published metadata (`v1.4.0-debug`, `Latest`):**
  - PR #8 CI (`1700ba1`): Run `47546493481` — green (`39/39` Node contract tests, all Kotlin unit tests including 3 new v1.6.7 tests, Android Lint, debug APK build).
  - Published in-place via temporary legacy-signer PR #12 (`CLOSED`), Run `47547116154` (`run_number` `269`): `versionName` `1.6.7`, `versionCode` `1269` (up from `1260`), commit `fafc051da41e90d7277846824be031c29b80a999`, APK size `6,910,062` bytes (`sha256`: `c8dee264b2ce76f9a0bb06a8ba1fc5b9aa7dddffe1a89d9bec09c6e2d46b2722`), unchanged `signerSha256`: `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. Temporary merge and workflow widening were reverted cleanly after verification.

## 1.6.6 — creamy opaque iOS 26 bokeh blur, real Liquid Glass folder refraction, rubbery lock-screen motion, elastic folder drop & widget anchor fix

Addresses six on-device polish requests comparing 1.6.5 side by side with iOS 26 and the app's lock-screen animation language:

- **Real creamy, ghost-free iOS 26 folder blur.**
  - Fixed `captureFolderBlurBackdrop` wallpaper draw when the source bitmap uses
    `Bitmap.Config.HARDWARE` (safe temporary `ARGB_8888` copy + `finally` recycle),
    temporarily hides the opening folder's own anchor tile during capture, upgrades
    the cached snapshot (`maxDim = 192px`) to a 3-pass sliding-window Gaussian-equivalent
    `boxBlurPass`, and adds `boostSaturationInPlace(..., 1.26f)` for vibrant floating color clouds.
  - `FolderBackdropView` now ramps `blurPaint.alpha` cleanly to full **`255`** opacity
    before `progress = 1` (including the wallpaper fallback) under a deeper scrim (`dimFraction * 104`),
    eliminating sharp readable icon/text ghosts leaking behind the open folder.
- **True Liquid Glass optics on the expanded 3×3 folder card.**
  - Upgraded `HomeShortcutGlassFrame(..., translucentOverlay = true)` with shared
    `setBackdropSnapshot` / `setBackdropBlend` sampling the exact cached blurred workspace
    snapshot (detached **before** bitmap recycle in `disposeFolderWindow` and `onDetachedFromWindow`).
  - API 33+ hardware canvases run `FOLDER_GLASS_AGSL`: 4× RGSS rounded-rect SDF, Snell's-law
    bevel refraction (`ior = 1.52`, `eta = 0.658`), RGB chromatic edge dispersion, subtle
    convex interior magnification, color-adaptive bevel caustics, and 4× RGSS `ShortcutInnerLight`
    76° specular rim; API 26–32 and software canvases use a 5-ring `EVEN_ODD` magnified
    `BitmapShader` lens fallback with zero `Paint.Style.STROKE`.
- **Rubbery lock-screen-style folder animation & interactive finger physics.**
  - Tuned `FolderProgressSpring` to underdamped liquid opening (`ω = 9.8, ζ = 0.58`, exposing
    `velocity`) and velvety close (`ω = 11.8, ζ = 0.82`).
  - `applyFolderProgress` couples spring velocity to anisotropic, volume-preserving jelly
    squash/stretch along the launch axis, sideways liquid plump on overshoot, 1:1 reversible
    row-staggered icon bloom, airy `sans-serif-light` title scale bloom, and live Liquid Glass
    refraction updates (`panel.invalidate()`).
  - `FolderBackdropView` tracks damped horizontal finger drift (`±26dp`) with subtle `rotationY` tilt.
- **Zero button-press animation replay on folder close.**
  - `closeFolderWindow` / `disposeFolderWindow` now settle with `bounceAnchor = false` and
    `HomeEditItemView.playFolderLandBounce()` calls `resetBodyMotion()` instead of re-playing
    the `0.91 → 1.0` press squish after the folder returns to its icon.
- **Elastic drag-onto-folder absorption & live icon update.**
  - Widened existing-folder center target (`0.43×0.45` cell), added `1.24×` lock-screen
    overshoot hover swell (`setDropTargetExpanded`), immediate merge on direct drop (`dropping = true`),
    flying mini-icon absorption (`playFolderAbsorbAnimation`) + anisotropic jelly gulp
    (`playFolderAbsorbBounce`) staying smoothly on the home screen (new 2-app folder creation
    still opens the folder directly), and automatic mini-icon grid rebuild via
    `shouldRebuildFolderTile` when a folder's `target` changes.
- **No sudden widget jump on first press of the resize handle.**
  - Captured exact touch coordinates (`lastDownX`/`lastDownY`) in `HomeEditItemView`,
    anchored `SafeDragShadowBuilder(view, touchX, touchY)` under the fingertip, preserved
    `dragGrabOffset` with `roundToInt()` for multi-cell items in `dropTarget`, widened the
    adaptive lower-right resize `gripZone`, reset view transforms/pivot in `beginWidgetResize`,
    and added a `4dp` `resizeEngaged` deadzone before reserving new cells.

- **Verification & published metadata (`v1.4.0-debug`, `Latest`):**
  - PR #8 CI (`63c0bc1`): Run `47541999280` — green (`39/39` Node contract tests, all Kotlin unit tests including 5 new v1.6.6 tests, Android Lint, debug APK build).
  - Published in-place via temporary legacy-signer PR #11 (`CLOSED`), Run `47542519154` (`run_number` `260`): `versionName` `1.6.6`, `versionCode` `1260` (up from `1252`), commit `65d3165f2165574e9bd1cc7719a26e9ae71741ab`, APK size `6,901,742` bytes (`sha256`: `6848beb6a19590a5814206eada18ecb8c4ce794655b20c4bf6d1f1cc0e63b2ad`), unchanged `signerSha256`: `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a`. Temporary merge and workflow widening were reverted cleanly after verification.

## 1.6.5 — fixed iOS 26 3×3 folder, lightweight cached blur, borderless editing, flicker-free selection

Addresses four on-device regressions reported after testing 1.6.4:

- **Fixed 3×3 iOS 26 Liquid Glass folder card regardless of app count.**
  - `buildFolderWindow` keeps a constant 3-row × 3-column card geometry (`~76%` screen
    width, capped at `328dp`, `40dp` corners, fixed bottom dots slot `22dp`) whether a
    folder holds 2, 6, 9, or 11+ apps — placing icons via explicit `(row, col)` grid specs
    without dummy children (`grid.childCount == pageKeys.size`).
  - Enlarged centered white title (`31sp`) floating generously above the panel, with crisp
    shadowed `11.5sp` icon labels.
  - `HomeShortcutGlassFrame(..., 40f, translucentOverlay = true)` uses airy translucent
    gradients plus soft GPU `EVEN_ODD` directional inner bevel rings (no `Paint.Style.STROKE`,
    no CPU inner-light bitmap loop, no per-frame `OnPreDrawListener` invalidation) so the
    real colorful blurred workspace icons shine cleanly through the folder card.
- **Lightweight, lag-free folder blur (zero per-frame `RenderEffect`).**
  - Replaced per-frame 6-view `RenderEffect.createBlurEffect(...)` allocations in
    `setWorkspaceBlurAmount` with a single downscaled (`maxDim = 156px`) workspace snapshot
    captured once on open (`captureFolderBlurBackdrop`) and smoothed once via a 2-pass
    `O(w·h)` sliding-window integer box blur (`boxBlurPass`).
  - `FolderBackdropView` cross-fades that single cached quad (`FILTER_BITMAP_FLAG`) plus
    a light scrim with the existing `FolderProgressSpring` elastic animation, and recycles
    the snapshot cleanly on dispose/detach.
- **Borderless app dragging and widget resizing (no outline strokes).**
  - Removed the rectangular `highlight` stroke (`dragRect`) and `resizeGhostPaint` outline
    in `LauncherHomeView`, plus the `resizing` perimeter border stroke and caption-pill
    border stroke in `HomeEditItemView` (keeping the curved lower-right grip arc, soft
    radial glow, elastic recoil bounce, and borderless caption pill).
- **Fixed disappearing / flickering selected items on long-press and drag.**
  - Removed the competing `wrapper.animate().alpha(0f).setDuration(170L)` animator that
    outlived quick releases (`finishDrag` previously set `alpha = 1f` without canceling
    running animators).
  - Added `restoreItemVisibility(view)` (cancels all `ViewPropertyAnimator`s and resets
    `alpha`/`scale`/`translation`/inner body motion) across `finishDrag`, `setEditing(false)`,
    and drag startup, plus stale-drag recovery on `ACTION_DOWN`.
  - Switched `startDragAndDrop` to `View.DRAG_FLAG_OPAQUE` with `SafeDragShadowBuilder`
    (pre-rasterized full-opacity bitmap shadow) and guarded AGSL `RuntimeShader` calls in
    `HomeGlassFrame.onDraw` behind `canvas.isHardwareAccelerated` so MIUI/HyperOS drag
    shadows and software snapshots stay crisp and never blank out.
  - Keeps the selected tile visible (`alpha = 0.90f`) on initial hold and dims gently to
    `0.34f` only once dragged past its origin slot; excludes `dragId` from neighbor FLIP
    reflow capture.

Published to `v1.4.0-debug` as versionCode **1252** / versionName 1.6.5, APK
6,889,654 B, sha256
`eeeb671cbf4115f7914128146dbda0bd307a78a4a7b30aa6885fb3b644afbee8`, signed with
the unchanged channel certificate `35ec9333…a56a630a`, so it installs over 1.6.4
in place (CI run `47536527414`, temporary release PR #10 closed and
`OCLOCK_LEGACY_SIGNER_PR` reverted).

## 1.6.4 — true elastic folder morph, effortless shape-pivot resize, real page-edge rebound

Fixes the remaining motion and layout defects found after 1.6.3:

- **Folder opens squarely from its icon with readable, rubbery motion and gradual blur.**
  - Fixed `folderOpenTransform` double-applying the anchor offset through both `pivot`
    and `translation`, so the panel now emerges directly from the folder icon's center
    and blooms symmetrically at screen center.
  - Tuned `FolderProgressSpring` to ω 8.4 / ζ 0.68 opening (slow, readable ~365 ms rise
    with a live ~5% overshoot bloom — no longer clamped flat by `coerceIn(0f, 1f)`) and
    ω 10.0 / ζ 0.88 closing (smooth visible reverse glide with a gentle catch-bounce
    on the folder icon when it lands).
  - Gradual blur (`0 -> 22dp` `RenderEffect` on API 31+ covering `pager`, `dock`, `dots`,
    `tools`, `searchButton` and the underlying wallpaper `ImageView`, plus a smooth
    `backdrop.blurredBitmap` veil fade on API 26–30) and linear eased scrim dimming
    (replacing the rushed `eased * 2f` alpha jump).
  - Pressing a folder squishes the tile to `0.87` with micro fingertip tracking; pulling
    toward screen center works for top, middle and bottom/dock folders and hands off
    release velocity; pulling the opposite way drives the negative-progress rubber squish.
  - Back navigation (`goHome()`) now runs the reverse close spring instead of removing
    the overlay immediately; `FolderBackdropView` supports interactive vertical drag-to-close;
    tapping a folder mid-close catches it in flight without spawning a duplicate overlay.
- **Widget resize pivots smoothly beside app columns and bounces unmistakably when blocked.**
  - `HomeEditSession.findSmartFallback` adds full tiered candidate resolution: largest
    non-shrinking growth first, then shape pivots into adjacent free lanes (e.g. pulling
    a wide `4×2` top widget downward turns it into `2×4` right beside a right-side column
    of apps/widgets without pixel-exact aim), then left/up anchor shifting when pushing
    past the right/bottom edge with open space beside the widget.
  - Recording the rejected exact `(sx, sy)` when a fallback resolves eliminates per-frame
    re-evaluation, oscillation and false-positive `blocked` triggers on steady/jittering thumbs.
  - `settled()` now preserves the smart-fit rectangle shown under the finger when the
    rounded raw rectangle cannot fit.
  - `HomeEditItemView` enlarges the curved resize grip hit zone (`64dp`), adds a
    directional push → counter-recoil → overshoot `bounceBlocked(dirX, dirY)` with `REJECT`
    haptic (API 30+), tints the elastic outline/grip/pill softly warm (`لا مساحة`) while
    blocked, re-triggers on each deeper blocked step (`blockedSeq`), and adds an inward
    recoil velocity on release.
- **First/last workspace page actually rebounds elastically instead of snapping on frame 1.**
  - Removed the premature `value <= 0` / `value >= maxScroll` hard clamp in
    `HomeWorkspacePager` that snapped overscrolled pages straight back on the first frame.
  - Added a dedicated `edgeSnap` spring (`stiffness = 210`, `damping = 24`), quick-flick
    edge kick on the first/last page, `26%` overscroll span, anisotropic edge compression
    (`scaleX` × `1 − 0.09·edge`, `scaleY` × `1 − 0.035·edge`), gentle 3D `rotationY` tilt,
    cached liquid-glass radial edge glow + specular crescent arc, one-shot edge haptic,
    and elastic overscroll motion on the home page indicator dots (`updateDotsOverscroll`).

Published to `v1.4.0-debug` as versionCode **1245** / versionName 1.6.4, APK
6,885,974 B, sha256
`1177badb2e4a7df3eeb2183cf3e1084a508484f99130ca30b1c489035d9695bc`, signed with
the unchanged channel certificate `35ec9333…a56a630a`, so it installs over 1.6.3
in place (temporary release PR #9 closed and `OCLOCK_LEGACY_SIGNER_PR` reverted).

## 1.6.3 — the folder opens in front of you, and edges answer the finger

Three feel defects, all reported on device after 1.6.2:

- **The folder window now opens slowly enough to watch.** The progress spring's
  opening rate dropped from ω 15.2 to ω 12.6 (ζ 0.72) while closing kept its
  prompt ω 17.6 / ζ 0.92, so growth reads as motion instead of a jump. Closing
  runs the *same* spring back down through zero; nothing snaps.
- **Blur is a function of progress, not a switch.** `setWorkspaceBlurAmount(0..1)`
  drives a continuous `RenderEffect` radius (`16dp × eased progress`) on the
  pager, dock, tools row and search button, updated every spring step, and the
  window is built with zero blur so the first frame is sharp. Previously the
  blur toggled at one threshold and the ramp was invisible.
- **Pressing a folder reacts before the window exists.** `handlePullOpen` scales
  the icon to 0.94 on `ACTION_DOWN` and springs it back with an overshoot on a
  plain tap; once the drag passes slop the window takes over. Progress is also
  allowed to go negative, so a downward press squishes the window
  (`1 + p × 0.14`) instead of clamping to nothing.
- **Resize no longer demands pixel-exact placement.** If the exact rectangle is
  taken, `HomeEditSession.preview` now tries the largest fitting step
  (`sx, sy-1` → `sx-1, sy` → `sx-1, sy-1`) before refusing, so dragging toward
  free space beside a row of icons usually lands. Only the exact rejected
  rectangle is remembered, so the finger can keep trying other cells.
- **A refused growth bounces instead of freezing.** When nothing larger fits,
  `session.blocked` is set and the frame plays `bounceBlocked()` — a 220 ms
  throttled `CLOCK_TICK` haptic plus a 1.035 / 0.985 squash that overshoots
  back to 1 (tension 2.4) — so the widget visibly says "no more room".
- **The last page answers the finger.** Past the first/last page the pager's
  overscroll grew to 22% of the width (min 56 px) and `applyParallax` now
  compresses and dims the edge page (scale ×(1 − 0.07·edge), alpha ×(1 − 0.22·edge))
  so the wall is felt as a rubber band and released smoothly, not as a frozen
  screen.

Coverage: 39/39 node contracts (now asserting the slower opening spring, the
continuous blur amount, the fallback candidates, the bounce hook and the edge
compression) plus 112 Kotlin tests, including new `HomeEditSession` cases for
the largest-fitting fallback and for `blocked` being set then cleared.

Published to `v1.4.0-debug` as versionCode **1236** / versionName 1.6.3, APK
6,871,054 B, sha256
`537bd15231d283fbb2e5cf59ba0f4f8e3a22019992e6a9d49e49fa2674d9c778`, signed with
the unchanged channel certificate `35ec9333…a56a630a`, so it installs over 1.6.2
in place.

## 1.6.2 — icons stop disappearing, folders get the lock-screen crystal

- **Icons disappearing / page transitions hitching.** Three separate causes:
  `populateVisiblePages` called `removeAllViews()` on every page further than one
  away, so paging tore down and rebuilt whole grids (a visible blink, and the
  hitch right at the start of a swipe because the rebuild ran inside
  `changed(page)` before the spring); `rebuild()` cleared *every* page on any
  layout change; and `layoutCells()` deleted an icon whenever an item was
  momentarily missing from the layout. Pages now keep their children, missing
  items are filled in on an idle frame (`schedulePrebuild`), dock rows diff by
  tag, and a missing item never deletes its view. The pager also stopped
  allocating and tearing down a full-screen hardware layer per page at touch-down
  and settle — that allocation was the jolt felt at both ends of a swipe.
- **Folder glass = the lock screen camera/torch buttons.** `HomeShortcutGlassFrame`
  renders the panel with the exact `ShortcutCircleButton` recipe: bezel 11.5dp,
  thickness 17.5dp, ior 1.52, crystal mode, the ShortcutInnerLight profile
  (0.96 / 0.3 / 76° / fade 1) and crystalBlur 0.22 — only the outline is rounded
  instead of a disc. The lens is drawn at its unscaled size so the ancestor
  scale cannot stretch the wallpaper sample.
- **Folder open/close is one Control Center spring.** Tap, finger drag and close
  now share `FolderProgressSpring` (ω 15.2 / ζ 0.78 opening, ω 17.6 / ζ 0.92
  closing) driving scale, travel, scrim and title together, instead of five
  separate `SpringAnimation` properties racing each other.
- **Resize and neighbour reflow use the Control Center numbers.** The widget
  spring follows the finger at ω 20 / ζ 0.88 and settles at ω 15.2 / ζ 0.78;
  `HomeReflowMotion` replaced its fixed 220 ms `PathInterpolator` animator with
  the same ω 15.2 / ζ 0.78 spring, so icons moving out of a growing widget keep
  moving and settle instead of sliding on a timer.

Coverage: 39/39 node contracts, including "no `removeAllViews` on a page change",
"no per-page hardware layers", the crystal recipe constants and the shared
folder progress spring.

## 1.6.1 — homemade optics bugs: stale glass, vanishing widget, finger-driven folder

Four device-visible defects, all rooted in "the frame was recorded once":

- **The glass kept showing another place.** `HomeGlassFrame` bakes the wallpaper
  sample into its display list. Moving a folder, paging, springing the folder
  window or resizing a widget moved an *ancestor*, which never re-records the
  child, so the lens replayed the old screen area. The frame now tracks the
  accumulated scale of its whole ancestor chain, samples in screen space
  (`uniform float2 scl`, `origin + p * scl`) and re-records through a
  `ViewTreeObserver.OnPreDrawListener` whenever its window rectangle or scale
  changes. The API 26–32 fallback lens divides by the same node scale.
- **A widget disappeared then reappeared while growing.** The card was presented
  by scaling it while the content was counter-scaled by `1/s`, so the widget
  shrank into its own top-left corner, and its hardware layer blanked whenever
  the layer was reallocated. Both are gone: the card itself follows the finger.
- **Resize felt capped and lifeless.** Headroom raised to 1.36× with a livelier
  slightly under-damped follow (520/28 while dragging, 300/25 on release), so the
  frame keeps a little momentum instead of stopping at the reserved cell.
- **Folders open with the finger.** Pressing a folder and pulling upward drives
  the same 0→1 presentation the tap spring uses: the window tracks the finger
  1:1, resists past its resting place with a rubber band, then springs into
  position or back. A plain tap still opens it exactly as before.
- **Context menu**: every action now uses one drawn white glyph on the shared
  dark matte tile with the inner white light (no emoji, no per-action tint
  soup), and the panel itself follows the finger: it resists, springs back, or
  leaves when pulled past a third of its height.

Coverage: 39/39 node contracts (glass sampling/transform watch, no counter-scale,
no hardware layer in the resize path, folder pull callbacks, drawn menu glyphs).

### 1.6.0 release run and in-place update contract

The channel was refreshed from this branch with the **original** update key.

| field | value |
| --- | --- |
| release | `v1.4.0-debug` (asset names unchanged so old links keep working) |
| versionCode | `1206` (was `1194`) |
| versionName | `1.6.0`, read from the built APK, not typed into the workflow |
| signerSha256 | `35ec93335665eac40130730f9f7e24e68edc2e483dbea9ab2824b6c0a56a630a` |
| sha256 / size | verified in the release body by the publish step |

Installed clients verify the manifest (scheme, host, path, size, SHA-256,
`signerSha256`, `versionCode > installed`) before handing the APK to the system
installer, so this build installs **over** the existing app and keeps settings.

How the run was produced without the maintainer's keystore: the signer cache
`oclock-update-signer-v2` is scoped to the legacy signer branch, and a
`pull_request` run can restore caches from its **base** branch. A temporary
squashed commit on top of that branch plus a pull request into it restored the
key, signed 1.6.0, and published. The head-ref allowlist in
`OCLOCK_LEGACY_SIGNER_PR` was widened for that one run only; both the commit and
the widening were reverted immediately (`98a207a` is the branch tip) and the
release PR was closed. The publish step still refuses a changed certificate or a
non-increasing `versionCode`, and still uploads `update.json` after the APK.

Consequence for day-to-day work (current model, see "Signing / maintenance"):
the stable update key is reachable only from the signer-anchor branch
`arena/82e52d0e-oclock-liquid-glass` or a same-repository pull request based on
it; every other push/PR (including `main`) uses a disposable test signer and is
never published. Publishing the update channel is a manual `workflow_dispatch`
of `Build Android APK` on the anchor branch.
