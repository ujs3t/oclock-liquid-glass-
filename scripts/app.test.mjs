import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync, existsSync} from 'node:fs';
import vm from 'node:vm';

const html = readFileSync('web/index.html','utf8');

test('all inline JavaScript parses', () => {
  for (const match of html.matchAll(/<script(?:\s[^>]*)?>([\s\S]*?)<\/script>/g)) new vm.Script(match[1]);
  for (const name of ['mobile.js','mobile-init.js','native-glass.js']) new vm.Script(readFileSync('web/'+name,'utf8'));
});

test('local fonts and pure native Kotlin assets are packaged', () => {
  assert.ok(!html.includes('fonts.googleapis.com'));
  for (const name of ['mobile.js','mobile-init.js','mobile.css','fonts/inter-latin-400-normal.woff2','fonts/oswald-latin-400-normal.woff2','fonts/bebas-neue-latin-400-normal.woff2']) assert.ok(existsSync('web/'+name));

  // Android app is pure native Kotlin + AGSL + C++ (zero WebView, bundled TTF fonts)
  const gradle = readFileSync('android/app/build.gradle','utf8');
  assert.ok(gradle.includes("id 'org.jetbrains.kotlin.android'"));
  assert.ok(!gradle.includes('androidx.webkit'));
  for (const ttf of [
    'bebas_neue.ttf','oswald.ttf','inter.ttf','sf_rounded.ttf',
    'ios_classic.ttf','ios_slab.ttf','ios_stencil.ttf','ios_rails.ttf','ios_heavy.ttf',
    'thin.ttf','light.ttf','cyber.ttf','mono.ttf','retro.ttf',
    'editorial.ttf','tech.ttf','black.ttf','poster.ttf','bubble.ttf'
  ]) {
    assert.ok(existsSync('android/app/src/main/assets/fonts/'+ttf), 'missing bundled font '+ttf);
  }
});

test('hardware and reduced motion never downgrade glass quality', () => {
  const code=readFileSync('web/mobile-init.js','utf8');
  for (const [memory,cores,reduced] of [[2,2,false],[2,2,true],[8,8,false]]) {
    const context={window:{}, navigator:{deviceMemory:memory,hardwareConcurrency:cores},matchMedia:()=>({matches:reduced})};
    vm.runInNewContext(code,context); assert.equal(context.window.mobileLite,false);
  }
  assert.ok(!html.includes('window.mobileLite ? 1'));
  assert.ok(!html.includes('!window.mobileLite &&'));
  assert.ok(!readFileSync('web/mobile.css','utf8').includes('.lite '));
});

test('pure native Kotlin Liquid Glass engine and UI parity stay intact', () => {
  const manifest = readFileSync('android/app/src/main/AndroidManifest.xml','utf8');
  assert.ok(manifest.includes('configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|uiMode"'));
  assert.ok(manifest.includes('@mipmap/ic_launcher'));
  assert.ok(manifest.includes('subject_segment'));
  assert.ok(manifest.includes('FileProvider'));
  assert.ok(manifest.includes('READ_MEDIA_AUDIO'));
  assert.ok(manifest.includes('READ_MEDIA_IMAGES'));
  assert.ok(existsSync('android/app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml'));
  assert.ok(readFileSync('android/app/src/main/res/values-v28/styles.xml','utf8').includes('shortEdges'));
  assert.ok(readFileSync('android/app/build.gradle','utf8').includes('play-services-mlkit-subject-segmentation'));

  const ktDir = 'android/app/src/main/java/com/oclock/liquidglass/';
  assert.ok(!existsSync(ktDir + 'MainActivity.java'));
  assert.ok(!existsSync(ktDir + 'NativeGlass.java'));

  const mainKt = readFileSync(ktDir + 'MainActivity.kt','utf8');
  assert.ok(!mainKt.includes('WebView'));
  assert.ok(mainKt.includes('setTorchMode'));
  assert.ok(mainKt.includes('OnBackPressedCallback'));
  assert.ok(mainKt.includes('ACTION_PICK_IMAGES'));
  assert.ok(mainKt.includes('ClockGlassView'));
  assert.ok(mainKt.includes('EditorSheetView'));
  assert.ok(mainKt.includes('Gravity.TOP or Gravity.LEFT'));

  const layerKt = readFileSync(ktDir + 'ClockLayerView.kt','utf8');
  assert.ok(layerKt.includes('inkLeftDp'));
  assert.ok(layerKt.includes('Gravity.TOP or Gravity.LEFT'));

  const shadersKt = readFileSync(ktDir + 'LiquidGlassShaders.kt','utf8');
  assert.ok(shadersKt.includes('RuntimeShader'));
  assert.ok(shadersKt.includes('CARD_AGSL'));
  assert.ok(shadersKt.includes('CLOCK_AGSL'));
  assert.ok(shadersKt.includes('m0.gb'));
  assert.ok(shadersKt.includes('uInnerFade'));

  const stateKt = readFileSync(ktDir + 'AppState.kt','utf8');
  assert.ok(stateKt.includes('innerFade'));
  assert.ok(stateKt.includes('innerOpacity: Int = 100'));
  assert.ok(stateKt.includes('innerThickness: Float = 0.3f'));
  assert.ok(stateKt.includes('innerAngle: Float = 76f'));
  assert.ok(stateKt.includes('innerFade: Int = 100'));

  const sheetKt = readFileSync(ktDir + 'EditorSheetView.kt','utf8');
  assert.ok(sheetKt.includes('نسبة التلاشي'));
  assert.ok(sheetKt.includes('inFadeSeek'));

  const glyphKt = readFileSync(ktDir + 'ClockGlyphRenderer.kt','utf8');
  assert.ok(glyphKt.includes('measureNumeralMetrics'));
  assert.ok(glyphKt.includes('stretchDigitBitmap'));
  assert.ok(glyphKt.includes('getColonDots'));
  assert.ok(glyphKt.includes('computeClockField'));
  assert.ok(glyphKt.includes('inkLeftDp'));

  const nativeKt = readFileSync(ktDir + 'NativeGlass.kt','utf8');
  assert.ok(nativeKt.includes('computeClockField'));
  assert.ok(nativeKt.includes('renderClockCpuFallback'));
  assert.ok(nativeKt.includes('renderCardCpuFallback'));

  const jniCpp = readFileSync('android/app/src/main/cpp/glass_jni.cpp','utf8');
  assert.ok(jniCpp.includes('AndroidBitmap_lockPixels'));
  assert.ok(jniCpp.includes('computeClockField'));
  assert.ok(jniCpp.includes('depthSdf'));
  assert.ok(jniCpp.includes('smoothSdf'));

  const viewsKt = readFileSync(ktDir + 'LiquidGlassViews.kt','utf8');
  assert.ok(viewsKt.includes('trackInitialized'));
  assert.ok(viewsKt.includes('playingInitialized'));
  assert.ok(!viewsKt.includes('artView.scaleX = 0.84f'));
  assert.ok(viewsKt.includes('onLongPress'));
  assert.ok(viewsKt.includes('longPressTimeoutMs'));
  assert.ok(viewsKt.includes('springCapsule'));
  assert.ok(!viewsKt.includes('class DynamicIslandView'));
  assert.ok(!mainKt.includes('DynamicIslandView'));
  assert.ok(viewsKt.includes('activeFrac'));

  const mediaKt = readFileSync(ktDir + 'MediaController.kt','utf8');
  assert.ok(mediaKt.includes('MediaStore.Audio.Media.EXTERNAL_CONTENT_URI'));
  assert.ok(mediaKt.includes('startShuffled'));
  assert.ok(mediaKt.includes('loadTrackPoster'));
  assert.ok(mediaKt.includes('pendingArtWaiters'));
  assert.ok(mediaKt.includes('shouldDecode'));

  const libKt = readFileSync(ktDir + 'MusicLibraryOverlayView.kt','utf8');
  assert.ok(libKt.includes('مكتبة موسيقى الجهاز'));
  assert.ok(libKt.includes('OvershootInterpolator'));
  assert.ok(libKt.includes('GlassSheetCard'));
  assert.ok(libKt.includes('GlassPillButton'));
  assert.ok(libKt.includes('GlassActionButton'));
  assert.ok(libKt.includes('GlassSearchBar'));
  assert.ok(libKt.includes('GlassTrackRowCard'));
  assert.ok(libKt.includes('RubberMusicListView'));
  assert.ok(libKt.includes('useBlurredBackdrop = true'));
  assert.ok(libKt.includes('sheetSpringCallback'));
  assert.ok(libKt.includes('gelSpringCallback'));
  assert.ok(libKt.includes('boxBlurPass'));
  assert.ok(libKt.includes('ensureCaptureAndBlur'));
  assert.ok(libKt.includes('setImeBottomPx'));
  assert.ok(libKt.includes('ensureSnapshot'));
  assert.ok(libKt.includes('LAYER_TYPE_HARDWARE'));
  assert.ok(libKt.includes('ArtThumbView'));
  assert.ok(libKt.includes('isFlinging'));
  const rowCardSlice = libKt.slice(libKt.indexOf('class GlassTrackRowCard'), libKt.indexOf('fun drawLibraryGlyph'));
  assert.ok(!rowCardSlice.includes('LiquidGlassCardHelper'));

  const manifestXml = readFileSync('android/app/src/main/AndroidManifest.xml','utf8');
  assert.ok(manifestXml.includes('BIND_NOTIFICATION_LISTENER_SERVICE'));
  assert.ok(manifestXml.includes('OClockNotificationListenerService'));
  const hubKt = readFileSync(ktDir + 'NotificationHub.kt','utf8');
  assert.ok(hubKt.includes('NotificationListenerService'));
  assert.ok(hubKt.includes('cancelById'));
  const mainCheck = readFileSync(ktDir + 'MainActivity.kt','utf8');
  assert.ok(mainCheck.includes('applyDepthAndLayerTransforms'));
  assert.ok(mainCheck.includes('clockRestOffset'));
  assert.ok(mainCheck.includes('clockFitScale'));
  assert.ok(mainCheck.includes('springTargetClockFit'));
  assert.ok(mainCheck.includes('minClockInkTop'));
  assert.ok(mainCheck.includes('416f * dens'));
  assert.ok(!mainCheck.includes('max(hostH * 0.56f'));
  assert.ok(mainCheck.includes('onScrollExpandChanged'));
  assert.ok(mainCheck.includes('layoutSpringCallback'));
  assert.ok(mainCheck.includes('springTargetNc'));
  assert.ok(mainCheck.includes('setAnimatedRestingOffset'));
  assert.ok(mainCheck.includes('WindowInsetsAnimationCompat'));
  assert.ok(mainCheck.includes('setImeBottomPx'));

  const notifKt = readFileSync(ktDir + 'NotificationCenterView.kt','utf8');
  assert.ok(notifKt.includes('dismissWithSpring'));
  assert.ok(notifKt.includes('snapBackRubbery'));
  assert.ok(notifKt.includes('nudgeFromMusic'));
  assert.ok(notifKt.includes('LiquidGlassCardHelper'));
  assert.ok(!notifKt.includes('GlassMoreHintPill'));
  assert.ok(!notifKt.includes('اسحب للأعلى أو للأسفل'));
  assert.ok(!notifKt.includes('GlassShowLessPill'));
  assert.ok(notifKt.includes('configureLayoutBounds'));
  assert.ok(notifKt.includes('setAnimatedRestingOffset'));
  assert.ok(notifKt.includes('preserveCurrentOffset'));
  assert.ok(notifKt.includes('trackRawMovement'));
  assert.ok(notifKt.includes('processVerticalDelta'));
  assert.ok(notifKt.includes('vertSlop'));
  assert.ok(notifKt.includes('isFastUpFlick'));
  assert.ok(notifKt.includes('playEntrance3D'));
  assert.ok(notifKt.includes('updateCard3DAndPeek'));
  assert.ok(notifKt.includes('clipRect(-width * 2'));
  assert.ok(!notifKt.includes('"Notification Center"'));
  assert.ok(notifKt.includes('processNextBurstReveal'));
  assert.ok(notifKt.includes('burstDelayMs'));
  assert.ok(notifKt.includes('enterFrac'));
  assert.ok(notifKt.includes('onDisplayedCountChanged'));
  assert.ok(notifKt.includes('deckCycleProg'));
  assert.ok(notifKt.includes('rotateFrontCardToBack'));
  assert.ok(notifKt.includes('settleDeckCycle'));
  assert.ok(glyphKt.includes('paint.getTextPath(ch.toString()'));
  assert.ok(!glyphKt.includes('inValidBand')); // No font-specific row stretching heuristics.
  assert.ok(shadersKt.includes('0.75 * rg.x'));
  assert.ok(shadersKt.includes('255.0 / 1.5 - 1.0'));
  assert.ok(shadersKt.includes('mix(1.0, lit, fadeAmt)'));
  assert.ok(!shadersKt.includes('tLip'));
  assert.ok(jniCpp.includes('blurR'));
  assert.ok(!viewsKt.includes('165, 174, 190'));
  assert.ok(mainKt.includes('hadNotifsInLayout'));
  assert.ok(mainKt.includes('appearingFromEmpty'));
  assert.ok(mainKt.includes('94f * dens'));
  assert.ok(mainKt.includes('UnlockSwipeShell'));
  assert.ok(mainKt.includes('isEligibleForUnlockSwipe'));
  assert.ok(mainKt.includes('passcodeOverlay'));
  assert.ok(mainKt.includes('onTogglePasscode'));
  assert.ok(mainKt.includes('onChangePasscodePin'));
  assert.ok(notifKt.includes('isPointInsideInteractiveDeck'));
  assert.ok(notifKt.includes('rejectDownGesture'));
  assert.ok(stateKt.includes('passcodeEnabled'));
  assert.ok(stateKt.includes('passcodePin'));
  assert.ok(shadersKt.includes('createSoftBlurredBackdrop'));
  assert.ok(shadersKt.includes('blurredShader'));
  assert.ok(viewsKt.includes('useBlurredBackdrop'));
  assert.ok(sheetKt.includes('onTogglePasscode'));
  assert.ok(sheetKt.includes('onChangePasscodePin'));
  const passcodeKt = readFileSync(ktDir + 'PasscodeOverlayView.kt','utf8');
  assert.ok(passcodeKt.includes('GlassKeypadButton'));
  assert.ok(passcodeKt.includes('PasscodeDotsView'));
  assert.ok(passcodeKt.includes('useBlurredBackdrop = false'));
  assert.ok(passcodeKt.includes('shadowInt = 0.0f'));
  assert.ok(passcodeKt.includes('innerShadow = 0.46f'));
  assert.ok(shadersKt.includes('clamp(uBezel * 0.095, 4.2, 9.5)'));
  assert.ok(shadersKt.includes('smoothstep(0.65, -0.65, d0)'));
  assert.ok(mainKt.includes('shellH * 0.35f'));
  assert.ok(passcodeKt.includes('Choreographer.FrameCallback'));
  assert.ok(passcodeKt.includes('applyCascadeTransforms'));
  assert.ok(passcodeKt.includes('setInteractiveProgress'));
  assert.ok(passcodeKt.includes('resetToClosedState'));
  assert.ok(passcodeKt.includes('cancelAnimations'));
  assert.ok(passcodeKt.includes('isClosing'));
  assert.ok(passcodeKt.includes('openForSetup'));
  assert.ok(passcodeKt.includes('activePointerId'));
  assert.ok(passcodeKt.includes('isMotionEventSplittingEnabled = false'));
  assert.ok(mainKt.includes('isWallOrClockPulling'));
  assert.ok(mainKt.includes('cancelActivePullForPasscode'));
  assert.ok(mainKt.includes('isMotionEventSplittingEnabled = false'));
  assert.ok(notifKt.includes('playFrontSettleBounce'));
  assert.ok(notifKt.includes('isActivelyInteracting'));
  assert.ok(passcodeKt.includes('applyProgressFrame'));
  assert.ok(passcodeKt.includes('openSilkEase'));
  assert.ok(passcodeKt.includes('closeSilkEase'));
  assert.ok(notifKt.includes('resetAllTouchAndScroll'));
  assert.ok(notifKt.includes('requestDisallowInterceptTouchEvent'));

  const appStateKt = readFileSync(ktDir + 'AppState.kt', 'utf8');
  assert.ok(appStateKt.includes('var depth: Boolean = false'));
  const depthKt = readFileSync(ktDir + 'DepthRevealOverlayView.kt', 'utf8');
  assert.ok(depthKt.includes('playSeparationReveal'));
  assert.ok(depthKt.includes('DepthLoadingPill'));
  assert.ok(mainKt.includes('runLockScreenDepthActivation'));
  assert.ok(mainKt.includes('playDepthSeparationReveal'));
  assert.ok(mainKt.includes('passcodeProgress / 0.30f'));
  assert.ok(notifKt.includes('clearCascadeActive'));
  assert.ok(notifKt.includes('cardPtrId'));
  assert.ok(notifKt.includes('4800f'));
  assert.ok(notifKt.includes('gapSpringRunning'));
  assert.ok(notifKt.includes('gapSpringDelayMs'));
  assert.ok(notifKt.includes('gapSpringOmega'));
  assert.ok(notifKt.includes('effTopBand'));
  assert.ok(notifKt.includes('effBotBand'));
  assert.ok(notifKt.includes('wasBottomOverscroll'));

  const aiKt = readFileSync(ktDir + 'AIDepthManager.kt','utf8');
  assert.ok(aiKt.includes('SubjectSegmentation'));
  assert.ok(!aiKt.includes('مجاني'));

  // Split dark Liquid Glass Clock vs Wallpaper customizers + iPhone fonts + live preview stage
  for (const fontId of [
    'ROUNDED','CLASSIC','SLAB','STENCIL','RAILS','HEAVY',
    'THIN','LIGHT','CYBER','MONO','RETRO','EDITORIAL','TECH','BLACK','POSTER','BUBBLE'
  ]) {
    assert.ok(appStateKt.includes(fontId));
  }
  assert.ok(sheetKt.includes('enum class Mode { CLOCK, WALLPAPER }'));
  assert.ok(sheetKt.includes('GlassSheetCard'));
  assert.ok(sheetKt.includes('GlassSectionCard'));
  assert.ok(sheetKt.includes('GlassPillButton'));
  assert.ok(sheetKt.includes('GlassFontChip'));
  assert.ok(sheetKt.includes('LiquidGlassSwitchView'));
  assert.ok(sheetKt.includes('switchView.onToggleRequest'));
  assert.ok(sheetKt.includes('IosToggleRow'));
  assert.ok(sheetKt.includes('IosSegmentedControl'));
  assert.ok(sheetKt.includes('IosWallActionTile'));
  assert.ok(sheetKt.includes('IosCapsuleButton'));
  assert.ok(sheetKt.includes('makeIosActionRow'));
  assert.ok(sheetKt.includes('EditorRubberScrollView'));
  assert.ok(sheetKt.includes('RubberHorizontalScrollView'));
  assert.ok(sheetKt.includes('sheetSpringCallback'));
  assert.ok(sheetKt.includes('morphTopPx'));
  assert.ok(sheetKt.includes('fun setLabel'));
  assert.ok(viewsKt.includes('drawTopOffsetPx'));
  assert.ok(mainKt.includes('editorStageSpringCallback'));
  const horizIdx = sheetKt.indexOf('private inner class RubberHorizontalScrollView');
  const horizEnd = sheetKt.indexOf('private inner class GlassPillButton', horizIdx);
  const horizSlice = sheetKt.slice(horizIdx, horizEnd);
  assert.ok(horizSlice.includes('scrollTo(maxScroll, 0)'));
  assert.ok(!horizSlice.includes('scrollTo(0, maxScroll)'));
  assert.ok(horizSlice.includes('computeScrollDeltaToGetChildRectOnScreen'));
  assert.ok(horizSlice.includes('userInteracted'));
  assert.ok(glyphKt.includes('bestGapStart'));
  assert.ok(glyphKt.includes('GlyphDrawOp'));
  assert.ok(glyphKt.includes("for (d in '0'..'9')"));
  assert.ok(glyphKt.includes('tryLoadBootArtifact'));
  assert.ok(glyphKt.includes('saveBootArtifact'));
  assert.ok(glyphKt.includes('peekFastMemoryArtifact'));
  assert.ok(glyphKt.includes('companion object'));
  assert.ok(layerKt.includes('ssOverride = 1.25f'));
  assert.ok(layerKt.includes('beginFontTransition'));
  assert.ok(layerKt.includes('fontCrossAnim'));
  assert.ok(layerKt.includes('ClockGhostView'));
  assert.ok(sheetKt.includes('ensureBodiesBuilt'));
  assert.ok(mainKt.includes('estimatedShellWidthDp'));
  assert.ok(mainKt.includes('clockView.beginFontTransition()'));
  assert.ok(mainKt.includes('glideEditorStageToLatest'));
  assert.ok(mainKt.includes('notifExpandFrac > 0.02f && ::resizeOverlay.isInitialized && resizeOverlay.isOpen'));
  assert.ok(sheetKt.includes('widthSeek'));
  assert.ok(sheetKt.includes('العرض'));
  assert.ok(!sheetKt.includes('مجاني'));
  assert.ok(layerKt.includes('committedSx'));
  assert.ok(layerKt.includes('onClockTap'));
  assert.ok(mainKt.includes('openClockCustomizerFromResize'));
  assert.ok(mainKt.includes('openWallpaperCustomizer'));
  assert.ok(mainKt.includes('wallHoldRunnable'));
  assert.ok(mainKt.includes('560L'));
  assert.ok(mainKt.includes('clockEditorStageFrac'));
  assert.ok(mainKt.includes('wallEditorStageFrac'));

  // Smart wallpaper-adaptive clock styling (color, opacity, inner shadow, Liquid Glass, refraction + visual aura/pill effect)
  const wallAiKt = readFileSync(ktDir + 'WallpaperThemeAI.kt', 'utf8');
  assert.ok(wallAiKt.includes('object WallpaperThemeAI'));
  assert.ok(wallAiKt.includes('data class SmartClockStyle'));
  assert.ok(wallAiKt.includes('class WallpaperHarmonyAuraView'));
  assert.ok(wallAiKt.includes('class WallpaperHarmonyPill'));
  assert.ok(wallAiKt.includes('paletteDots'));
  assert.ok(wallAiKt.includes('baseCfg.innerThickness'));
  assert.ok(wallAiKt.includes('clockLumP15'));
  assert.ok(!wallAiKt.includes('مجاني'));
  assert.ok(appStateKt.includes('smartWallTheme'));
  assert.ok(appStateKt.includes('clockGlass'));
  assert.ok(appStateKt.includes('clockRefraction'));
  assert.ok(shadersKt.includes('uGlassAmt'));
  assert.ok(shadersKt.includes('rimStrength'));
  assert.ok(jniCpp.includes('glassAmt'));
  assert.ok(jniCpp.includes('rimStrength'));
  assert.ok(layerKt.includes('effMaxAbsPx'));
  assert.ok(layerKt.includes('uGlassAmt'));
  assert.ok(sheetKt.includes('togSmartWallTheme'));
  assert.ok(sheetKt.includes('glassSeek'));
  assert.ok(sheetKt.includes('refractSeek'));
  assert.ok(sheetKt.includes('onToggleSmartWallTheme'));
  assert.ok(sheetKt.includes('onApplySmartWallThemeNow'));
  assert.ok(mainKt.includes('runSmartWallpaperHarmony'));
  assert.ok(mainKt.includes('harmonyAuraView'));
  assert.ok(mainKt.includes('harmonyPillView'));

  // Dedicated "Glass" 3D Crystal Clock Mode (high Snell refraction + chromatic dispersion + frosted interior blur + adaptive wallpaper harmony)
  assert.ok(appStateKt.includes('clockGlassPreset'));
  assert.ok(appStateKt.includes('clockBevel'));
  assert.ok(shadersKt.includes('uBlurBackdrop'));
  assert.ok(shadersKt.includes('uGlassMode'));
  assert.ok(shadersKt.includes('uBevelWidth'));
  assert.ok(shadersKt.includes('bevelSpan'));
  assert.ok(shadersKt.includes('wideBevelDisp'));
  assert.ok(shadersKt.includes('2.85'));
  assert.ok(shadersKt.includes('bodyShift'));
  assert.ok(shadersKt.includes('outerDarkLip'));
  assert.ok(shadersKt.includes('glassBevelMod'));
  assert.ok(shadersKt.includes('blurBlend'));
  assert.ok(!shadersKt.includes('wallGlint'));
  assert.ok(!shadersKt.includes('float fresnel'));
  assert.ok(shadersKt.includes('glassMode * fadeAmt'));
  assert.ok(jniCpp.includes('glassMode'));
  assert.ok(jniCpp.includes('bevelWidth'));
  assert.ok(jniCpp.includes('bevelSpan'));
  assert.ok(jniCpp.includes('outerDarkLip'));
  assert.ok(jniCpp.includes('glassBevelMod'));
  assert.ok(!jniCpp.includes('wallGlint'));
  assert.ok(!jniCpp.includes('float fresnel'));
  assert.ok(jniCpp.includes('gMode * fadeAmt'));
  assert.ok(layerKt.includes('uBlurBackdrop'));
  assert.ok(layerKt.includes('uGlassMode'));
  assert.ok(layerKt.includes('uBevelWidth'));
  assert.ok(layerKt.includes('liveGlassModeOverride'));
  assert.ok(wallAiKt.includes('glassPreset'));
  assert.ok(wallAiKt.includes('clockBevel'));
  assert.ok(wallAiKt.includes('clockOpacity = 8'));
  assert.ok(wallAiKt.includes('clockGlass = 45'));
  assert.ok(wallAiKt.includes('clockRefraction = 150'));
  assert.ok(wallAiKt.includes('clockBevel = 0'));
  assert.ok(wallAiKt.includes('var clockGlass = baseCfg.clockGlass'));
  assert.ok(wallAiKt.includes('var clockRefraction = baseCfg.clockRefraction'));
  assert.ok(wallAiKt.includes('var clockBevel = baseCfg.clockBevel'));
  assert.ok(appStateKt.includes('var clockOpacity: Int = 14'));
  assert.ok(appStateKt.includes('var innerOpacity: Int = 100'));
  assert.ok(appStateKt.includes('var innerThickness: Float = 0.3f'));
  assert.ok(appStateKt.includes('var innerAngle: Float = 76f'));
  assert.ok(appStateKt.includes('var innerFade: Int = 100'));
  assert.ok(appStateKt.includes('var innerColor: String = "#e2e8f0"'));
  assert.ok(appStateKt.includes('var smartWallTheme: Boolean = false'));
  assert.ok(appStateKt.includes('var clockGlassPreset: Boolean = false'));
  assert.ok(appStateKt.includes('var clockGlass: Int = 0'));
  assert.ok(appStateKt.includes('var clockRefraction: Int = 127'));
  assert.ok(appStateKt.includes('var clockBevel: Int = 124'));
  assert.ok(sheetKt.includes('togClockGlass'));
  assert.ok(sheetKt.includes('bevelSeek'));
  assert.ok(sheetKt.includes('7f * dens'));
  assert.ok(sheetKt.includes('"Glass"'));
  assert.ok(sheetKt.includes('onToggleClockGlassPreset'));
  assert.ok(mainKt.includes('onToggleClockGlassPreset'));
  assert.ok(mainKt.includes('liveGlassModeOverride'));
  assert.ok(mainKt.includes('cfg.clockGlass = 0'));
  assert.ok(mainKt.includes('cfg.clockRefraction = 127'));
  assert.ok(mainKt.includes('cfg.clockBevel = 124'));
  assert.ok(mainKt.includes('cfg.innerAngle = 76f'));
  assert.ok(mainKt.includes('cfg.innerColor = "#e2e8f0"'));
  assert.ok(mainKt.includes('cfg.innerThickness = style.innerThickness'));
  assert.ok(mainKt.includes('cfg.innerFade = style.innerFade'));

  const perfKt = readFileSync(ktDir + 'PerfMonitor.kt','utf8');
  assert.ok(perfKt.includes('Choreographer'));
  assert.ok(perfKt.includes('oclock.liquidglass.perf.v1'));
  assert.ok(perfKt.includes('MediaStore.Downloads'));

  // Editor glass remains live while preserving full-quality optics and cached gradients.
  assert.ok(shadersKt.includes('uPreBlurred'));
  assert.ok(shadersKt.includes('bool nearEdge = dd > -2.5'));
  assert.ok(shadersKt.includes('lastZoomWall'));
  assert.ok(!sheetKt.includes('setLayerType(View.LAYER_TYPE_HARDWARE'));
  assert.ok(sheetKt.includes('wallScrollView.visibility = INVISIBLE'));
  assert.ok(sheetKt.includes('clockScrollView.visibility = INVISIBLE'));
  assert.ok(sheetKt.includes('hueTrackGrad'));
  assert.ok(sheetKt.includes('toneTrackGrad'));
  assert.ok(sheetKt.includes('opacityTrackGrad'));
  assert.ok(sheetKt.includes('onScrollOrRubber = { invalidateVisibleGlass(clockBody) }'));
  assert.ok(sheetKt.includes('setUpdateListener { invalidateVisibleGlass(inScroll) }'));
  assert.ok(mainKt.includes('lastClockShaderLift'));
  assert.ok(mainKt.includes('needChromeShaderRefresh'));

  // Fixed non-editable crystal refraction on Flashlight & Camera buttons; volume capsule glass is intentionally softened
  assert.ok(shadersKt.includes('uCrystalMode'));
  assert.ok(shadersKt.includes('uCrystalBlur'));
  const cardAgslPart = shadersKt.split('CLOCK_AGSL')[0];
  assert.ok(!cardAgslPart.includes('shadowUndercut'));
  assert.ok(shadersKt.includes('uClockInnerOp'));
  assert.ok(shadersKt.includes('uClockInnerThick'));
  assert.ok(viewsKt.includes('crystalGlassTintDark'));
  assert.ok(viewsKt.includes('crystalBlur = 0.22f'));
  assert.ok(viewsKt.includes('crystalGlassMode = true'));
  assert.ok(viewsKt.includes('clockInnerAngleDeg = ShortcutInnerLight.ANGLE'));
  assert.ok(viewsKt.includes('fun drawRect('));
  assert.ok(notifKt.includes('crystalGlassMode = false'));
  assert.ok(notifKt.includes('clockInnerOp = 1f'));
  assert.ok(notifKt.includes('clockInnerThick = 0.3f'));
  assert.ok(notifKt.includes('clockInnerAngleDeg = 76f'));
  assert.ok(viewsKt.includes('titleView.setShadowLayer'));
  assert.ok(viewsKt.includes('artistView.setShadowLayer'));
  assert.ok(notifKt.includes('titleText.setShadowLayer'));
  assert.ok(notifKt.includes('timeText.setShadowLayer'));

  const volKt = readFileSync(ktDir + 'VolumeCapsuleView.kt', 'utf8');
  assert.ok(volKt.includes('AudioManager.STREAM_MUSIC'));
  assert.ok(volKt.includes('audioExecutor'));
  assert.ok(volKt.includes('Choreographer'));
  assert.ok(volKt.includes('rubberFrac'));
  assert.ok(volKt.includes('drawFlatMaterial'));
  assert.ok(volKt.includes('FrostedGlassFallback.FLAT_SURFACE_COLOR'));
  assert.ok(!volKt.includes('glassHelper'));
  assert.ok(!volKt.includes('SystemBlurBackdrop'));
  assert.ok(volKt.includes('private fun drawFlatMaterial('));
  assert.ok(volKt.includes('DragAxis.HORIZONTAL_DISMISS'));
  assert.ok(volKt.includes('32f + 36f * e'));
  assert.ok(volKt.includes('150f + 70f * e'));
  assert.ok(volKt.includes('212f * dens'));
  assert.ok(mainKt.includes('volumeCapsule = VolumeCapsuleView'));
  assert.ok(mainKt.includes('KeyEvent.KEYCODE_VOLUME_UP'));
  assert.ok(mainKt.includes('KeyEvent.KEYCODE_VOLUME_DOWN'));

  // iOS Liquid Glass Control Center (rubbery springs, wallpaper-adaptive glass, Haptic-Touch expansion, live resize/edit customization, real Android device controls)
  const ccModelsKt = readFileSync(ktDir + 'ControlCenterModels.kt', 'utf8');
  assert.ok(ccModelsKt.includes('enum class ControlType'));
  assert.ok(ccModelsKt.includes('object ControlGridSolver'));
  assert.ok(ccModelsKt.includes('object ControlCenterTheme'));
  assert.ok(ccModelsKt.includes('fun fromBitmap('));
  assert.ok(ccModelsKt.includes('fun packGrid('));
  assert.ok(ccModelsKt.includes('fun moveTileAndReflow('));
  assert.ok(ccModelsKt.includes('fun removeEmptyRows('));
  assert.ok(ccModelsKt.includes('fun compactGrid('));
  assert.ok(ccModelsKt.includes('panelWidthPct: Int = 85'));
  assert.ok(ccModelsKt.includes('tileGapDp: Float = 14.5f'));
  assert.ok(ccModelsKt.includes('layoutVer: Int = 2'));
  assert.ok(ccModelsKt.includes('tileHeightScalePct'));

  const ccBridgeKt = readFileSync(ktDir + 'ControlDeviceBridge.kt', 'utf8');
  assert.ok(ccBridgeKt.includes('class ControlDeviceBridge'));
  assert.ok(ccBridgeKt.includes('turnOnTorchWithStrengthLevel'));
  assert.ok(ccBridgeKt.includes('Settings.Panel.ACTION_WIFI'));
  assert.ok(ccBridgeKt.includes('fun openWifiPanel'));
  assert.ok(ccBridgeKt.includes('wifiOverride'));
  assert.ok(ccBridgeKt.includes('clearNetworkOverridesOnExternalChange'));
  assert.ok(ccBridgeKt.includes('Settings.System.SCREEN_BRIGHTNESS'));
  assert.ok(ccBridgeKt.includes('NotificationManager.INTERRUPTION_FILTER_PRIORITY'));
  assert.ok(ccBridgeKt.includes('AudioManager.STREAM_MUSIC'));
  assert.ok(ccBridgeKt.includes('BatteryManager'));
  assert.ok(ccBridgeKt.includes('formatTimerMmSs'));
  assert.ok(ccBridgeKt.includes('fun toggleAirplane'));
  assert.ok(ccBridgeKt.includes('fun toggleCellular'));
  assert.ok(ccBridgeKt.includes('fun toggleHotspot'));
  assert.ok(ccBridgeKt.includes('fun toggleLocation'));
  assert.ok(ccBridgeKt.includes('fun toggleDarkMode'));
  assert.ok(ccBridgeKt.includes('0.985f'));

  const ccIconsKt = readFileSync(ktDir + 'ControlCenterIcons.kt', 'utf8');
  assert.ok(ccIconsKt.includes('class ControlIconDrawer'));
  assert.ok(ccIconsKt.includes('drawIcon('));
  assert.ok(ccIconsKt.includes('animPhase: Float = 1f'));
  assert.ok(ccIconsKt.includes('drawAirPlay('));
  assert.ok(ccIconsKt.includes('drawTransport('));
  assert.ok(ccIconsKt.includes('drawHeart('));
  assert.ok(ccIconsKt.includes('drawAntenna('));
  assert.ok(ccIconsKt.includes('drawPower('));
  assert.ok(ccIconsKt.includes('drawPlus('));
  assert.ok(ccIconsKt.includes('drawSpeakerSymbol('));
  assert.ok(ccIconsKt.includes('CornerPathEffect'));
  assert.ok(ccIconsKt.includes('Path.Op.UNION'));
  assert.ok(ccIconsKt.includes('Path.Op.DIFFERENCE'));
  assert.ok(ccIconsKt.includes('Path.FillType.EVEN_ODD'));

  const ccModalKt = readFileSync(ktDir + 'ControlCenterExpandedModal.kt', 'utf8');
  assert.ok(ccModalKt.includes('class ControlCenterExpandedModal'));
  assert.ok(ccModalKt.includes('TorchBeamSelectorView'));
  assert.ok(ccModalKt.includes('ModalVerticalCapsule'));
  assert.ok(ccModalKt.includes('TransportGlyphButton'));
  assert.ok(!ccModalKt.includes('"⏮"'));
  assert.ok(!ccModalKt.includes('"⏭"'));
  assert.ok(ccModalKt.includes('onModalProgressChanged'));
  assert.ok(ccModalKt.includes('framelessHost'));
  assert.ok(ccModalKt.includes('radiusDp = 38f'));
  assert.ok(ccModalKt.includes('clockInnerOp = 1f'));
  assert.ok(ccModalKt.includes('clockInnerThick = 0.3f'));
  assert.ok(ccModalKt.includes('clockInnerAngleDeg = 76f'));
  assert.ok(ccModalKt.includes('crystalGlassMode = false'));
  assert.ok(ccModalKt.includes('makeConnectivityRow'));
  assert.ok(ccModalKt.includes('makeFloatingCircleButton'));
  assert.ok(ccModalKt.includes('buildCalculatorDetail'));
  assert.ok(ccModalKt.includes('buildConnectivityDetail'));
  assert.ok(ccModalKt.includes('buildMediaDetail'));
  assert.ok(ccModalKt.includes('buildTimerDetail'));
  assert.ok(ccModalKt.includes('0.965f'));

  const ccOverlayKt = readFileSync(ktDir + 'ControlCenterOverlayView.kt', 'utf8');
  assert.ok(ccOverlayKt.includes('class ControlCenterOverlayView'));
  assert.ok(ccOverlayKt.includes('ControlGridContainer'));
  assert.ok(ccOverlayKt.includes('ControlTileView'));
  assert.ok(ccOverlayKt.includes('RubberyGridScrollView'));
  assert.ok(ccOverlayKt.includes('EditCustomizeDock'));
  assert.ok(ccOverlayKt.includes('AddControlGalleryOverlay'));
  assert.ok(ccOverlayKt.includes('DedicatedMediaPageView'));
  assert.ok(ccOverlayKt.includes('DedicatedConnectivityPageView'));
  assert.ok(ccOverlayKt.includes('ConnectivityUnifiedGlassCard'));
  assert.ok(ccOverlayKt.includes('PageTransportBtn'));
  assert.ok(!ccOverlayKt.includes('"⏮"'));
  assert.ok(!ccOverlayKt.includes('"⏭"'));
  assert.ok(!ccOverlayKt.includes('previewStrokePaint'));
  assert.ok(ccOverlayKt.includes('modalRecedeFrac'));
  assert.ok(ccOverlayKt.includes('compactControls'));
  assert.ok(ccOverlayKt.includes('clockInnerOp = 1f'));
  assert.ok(ccOverlayKt.includes('clockInnerThick = 0.3f'));
  assert.ok(ccOverlayKt.includes('clockInnerAngleDeg = 76f'));
  assert.ok(ccOverlayKt.includes('clockInnerFade = 1f'));
  assert.ok(ccOverlayKt.includes('crystalGlassMode = false'));
  assert.ok(ccOverlayKt.includes('min(31f * dens, minDim * 0.23f)'));
  assert.ok(ccOverlayKt.includes('rightRailReserve = 42f * dens'));
  assert.ok(ccOverlayKt.includes('SectionPagerHost'));
  assert.ok(ccOverlayKt.includes('MediaEqualizerView'));
  assert.ok(ccOverlayKt.includes('setInteractivePageFrac'));
  assert.ok(ccOverlayKt.includes('omega = 12.6f'));
  assert.ok(ccOverlayKt.includes('zeta = 0.62f'));
  assert.ok(ccOverlayKt.includes('updateResizeFinger'));
  assert.ok(ccOverlayKt.includes('setLiveDragBounds'));
  assert.ok(ccOverlayKt.includes('restoreBaselinesExcept'));
  assert.ok(ccOverlayKt.includes('gridBoundsRight'));
  assert.ok(ccOverlayKt.includes('handleEdgeAutoScroll'));
  assert.ok(ccOverlayKt.includes('isClosingMotion'));
  assert.ok(ccOverlayKt.includes('omega = if (opening) 15.2f else 19.2f'));
  assert.ok(ccOverlayKt.includes('zeta = if (opening) 0.78f else 0.96f'));
  assert.ok(ccOverlayKt.includes('activeAnimFrac'));
  assert.ok(ccOverlayKt.includes('iconAnimFrac'));
  assert.ok(ccOverlayKt.includes('connIconAnims'));
  assert.ok(ccOverlayKt.includes('triggerIconPulse'));
  assert.ok(ccOverlayKt.includes('connAnims'));
  assert.ok(ccOverlayKt.includes('lastManualSlideAtMs'));
  assert.ok(ccOverlayKt.includes('LAYER_TYPE_HARDWARE'));
  assert.ok(ccOverlayKt.includes('applyWallpaperPalette'));

  assert.ok(manifest.includes('ACCESS_WIFI_STATE'));
  assert.ok(manifest.includes('CHANGE_WIFI_STATE'));
  assert.ok(manifest.includes('BLUETOOTH_CONNECT'));
  assert.ok(manifest.includes('ACCESS_NOTIFICATION_POLICY'));
  assert.ok(manifest.includes('WRITE_SETTINGS'));
  assert.ok(stateKt.includes('control_center_v1'));
  assert.ok(viewsKt.includes('setOnControlCenterTrigger'));
  assert.ok(viewsKt.includes('setOnNotificationShadeTrigger'));
  assert.ok(viewsKt.includes('notifGrabberPill'));
  assert.ok(viewsKt.includes('leftCluster'));
  assert.ok(mainKt.includes('controlCenterOverlay = ControlCenterOverlayView'));
  assert.ok(mainKt.includes('notifShadeOverlay = NotificationShadeOverlayView'));
  assert.ok(mainKt.includes('isEligibleForControlCenterPull'));
  assert.ok(mainKt.includes('isEligibleForNotifShadePull'));
  assert.ok(mainKt.includes('localX < shellW * 0.50f'));
  assert.ok(mainKt.includes('openNotificationShade'));
  assert.ok(mainKt.includes('eyeComfortOverlay'));
  assert.ok(mainKt.includes('if (ccOpen)'));
  assert.ok(mainKt.includes('volumeCapsule.hideSmooth()'));

  // Instant Control Center Liquid Glass refraction + rubbery track-change animations + right-side Liquid Glass Notifications Shade
  assert.ok(ccOverlayKt.includes('pendingSkipDir'));
  assert.ok(ccOverlayKt.includes('mediaChangeAnim'));
  assert.ok(ccOverlayKt.includes('prevMediaArtBmp'));
  assert.ok(ccOverlayKt.includes('lastCascadeRefreshProg'));
  assert.ok(ccOverlayKt.includes('openLayoutRefreshArmed'));
  assert.ok(!ccOverlayKt.includes('setInteractiveProgress(rawP: Float) {\n        val effP = if (rawP <= 1f) rawP.coerceIn(0f, 1f) else (1f + (rawP - 1f) * 0.20f).coerceIn(1f, 1.08f)\n        if (visibility != VISIBLE && effP > 0.001f) {\n            prepareOpenSession()\n        }\n        if (springRunning) {\n            springRunning = false\n            Choreographer.getInstance().removeFrameCallback(openSpringCallback)\n        }\n        isInteractiveDragging = true\n        isClosingMotion = false\n        setTileCascadeHardwareLayer(true)'));
  assert.ok(ccModalKt.includes('modalSkipDir'));
  assert.ok(ccModalKt.includes('songChanged: Boolean = false'));
  assert.ok(ccModalKt.includes('cardHost.invalidate()'));

  const shadeKt = readFileSync(ktDir + 'NotificationShadeOverlayView.kt', 'utf8');
  assert.ok(shadeKt.includes('class NotificationShadeOverlayView'));
  assert.ok(shadeKt.includes('ShadeNotificationCard'));
  assert.ok(shadeKt.includes('RubberyShadeScrollView'));
  assert.ok(shadeKt.includes('ShadeGlassClearButton'));
  assert.ok(shadeKt.includes('ShadeGlassPill'));
  assert.ok(shadeKt.includes('ShadeEmptyGlassCard'));
  assert.ok(shadeKt.includes('LiquidGlassCardHelper'));
  assert.ok(shadeKt.includes('useBlurredBackdrop = true'));
  assert.ok(shadeKt.includes('gapSpringCallback'));
  assert.ok(shadeKt.includes('openSpringCallback'));
  assert.ok(shadeKt.includes('runClearCascade'));
  assert.ok(shadeKt.includes('applyOpenCascade'));
  assert.ok(shadeKt.includes('playArrivePop'));

  // Zero-lag lightweight GPU opening/scrolling/clearing on Notification Shade
  assert.ok(shadeKt.includes('backdropScrimView'));
  assert.ok(shadeKt.includes('hasOverlappingRendering(): Boolean = false'));
  assert.ok(shadeKt.includes('setCardsHardwareLayer'));
  assert.ok(shadeKt.includes('refreshVisibleGlass'));
  assert.ok(shadeKt.includes('refreshAccessBadge(false)'));
  assert.ok(shadeKt.includes('.setUpdateListener { invalidate() }'));
  const compSlice = shadeKt.slice(shadeKt.indexOf('fun applyCompositeTransform('), shadeKt.indexOf('fun applyOpenCascade('));
  assert.ok(!compSlice.includes('invalidate()'));

  // 12-hour Notification Center clock, rubbery shade entrance, zero-delay bouncy dismiss & long-press mute popup
  assert.ok(shadeKt.includes('"h:mm"'));
  assert.ok(!shadeKt.includes('"HH:mm"'));
  assert.ok(shadeKt.includes('shadeAmPmTv'));
  assert.ok(mainKt.includes('SimpleDateFormat("h:mm", Locale.US)'));
  assert.ok(!mainKt.includes('SimpleDateFormat("HH:mm", Locale.US)'));
  assert.ok(shadeKt.includes('omega = if (opening) 12.2f else 17.6f'));
  assert.ok(shadeKt.includes('zeta = if (opening) 0.50f else 0.90f'));
  assert.ok(shadeKt.includes('onOverScrolled'));
  assert.ok(shadeKt.includes('applyCompositeTransform'));
  assert.ok(shadeKt.includes('playEmptyPopIn'));
  assert.ok(shadeKt.includes('iosClearEase'));
  assert.ok(!shadeKt.includes('startedAtBottom')); // Native scrolling owns the full gesture.
  assert.ok(shadeKt.includes('dismissGhostLayer'));
  assert.ok(shadeKt.includes('detachAndDismissCardImmediate'));
  assert.ok(shadeKt.includes('triggerFollowersGapWave'));
  assert.ok(shadeKt.includes('ShadeNotificationActionModal'));
  assert.ok(shadeKt.includes('openExpandedStandalone'));
  assert.ok(shadeKt.includes('كتم هذا التطبيق'));
  assert.ok(shadeKt.includes('إغلاق'));
  assert.ok(shadeKt.includes('onMuteApp'));
  assert.ok(shadeKt.includes('onUnmuteAllApps'));
  assert.ok(notifKt.includes('onLongPressCard'));
  assert.ok(notifKt.includes('OvershootInterpolator(1.72f)'));
  assert.ok(notifKt.includes('0.44f'));
  assert.ok(hubKt.includes('mutedPackages'));
  assert.ok(hubKt.includes('muteApp('));
  assert.ok(hubKt.includes('unmuteAllApps()'));
  assert.ok(mainKt.includes('openExpandedStandalone'));
  assert.ok(mainKt.includes('notifHub.muteApp'));

  // Control Center resize handle must never oscillate while holding finger stationary
  assert.ok(ccOverlayKt.includes('if (tv.isDraggingSelf) continue'));
  assert.ok(ccOverlayKt.includes('clearLayoutVelocities()'));
  assert.ok(ccOverlayKt.includes('0.58f'));
  assert.ok(ccOverlayKt.includes('gridCanvas.translationY - gridScroll.scrollY'));

  // Instant glass refraction (no post-settle snap) + smooth first-notification upward/top rubber resistance
  assert.ok(shadeKt.includes('useHardwareMotionCache'));
  assert.ok(shadeKt.includes('computeGlassOrigin'));
  assert.ok(shadeKt.includes('if (!useHardwareMotionCache && !isClosingMotion && clamped > 0.01f)'));
  assert.ok(shadeKt.includes('ShadeScrollPhysics.edgePull(scrollY, deltaY, scrollRangeY)'));
  assert.ok(shadeKt.includes('(index + 0.35f) * rubberY * 0.088f'));
  assert.ok(notifKt.includes('unexpandableRubber'));
  assert.ok(notifKt.includes('OvershootInterpolator(1.65f)'));
  assert.ok(notifKt.includes('rubStretch'));

  // Camera shortcut launches the phone's own Camera app directly (all in-app camera/AI code removed)
  const appGradle = readFileSync('android/app/build.gradle', 'utf8');
  assert.ok(!appGradle.includes('tensorflow-lite'));
  assert.ok(!existsSync('android/app/src/main/assets/models'));
  assert.ok(!existsSync('android/app/src/main/cpp/photonic_engine.cpp'));
  assert.ok(!existsSync(ktDir + 'CameraOverlayView.kt'));
  assert.ok(!existsSync(ktDir + 'PhotonicCameraEngine.kt'));
  assert.ok(!existsSync(ktDir + 'NeuralPhotonicProcessor.kt'));
  assert.ok(!existsSync(ktDir + 'CameraModels.kt'));
  assert.ok(!existsSync(ktDir + 'CameraGlassViews.kt'));

  const cmakeTxt = readFileSync('android/app/src/main/cpp/CMakeLists.txt', 'utf8');
  assert.ok(!cmakeTxt.includes('photonic_engine.cpp'));
  assert.ok(!nativeKt.includes('fuseBurst6Frames'));
  assert.ok(!nativeKt.includes('processPhotonicBurst'));
  assert.ok(!manifestXml.includes('android.permission.CAMERA'));
  assert.ok(manifestXml.includes('android.media.action.STILL_IMAGE_CAMERA'));
  assert.ok(mainKt.includes('openPhoneCameraApp'));
  assert.ok(mainKt.includes('INTENT_ACTION_STILL_IMAGE_CAMERA'));
  assert.ok(!mainKt.includes('cameraOverlay'));

  // Reference web checks still preserved
  assert.ok(html.includes('lg-glass-layer'));
  assert.ok(html.includes('fullWidthSize'));
  assert.ok(html.includes('maxSyAtSize'));
  assert.ok(html.includes('stretchDigitBitmap'));
});

test('wallpaper-wide ink is fixed until the wallpaper changes', () => {
  const dir = 'android/app/src/main/java/com/oclock/liquidglass/';
  assert.ok(!existsSync(dir + 'LocalAdaptiveInk.kt'), 'no position-dependent foreground observers');
  const theme = readFileSync(dir + 'AdaptiveTheme.kt', 'utf8');
  assert.ok(theme.includes('inkCache.forWallpaper(wallKey)'));
  assert.ok(theme.includes('val uiDim = uiInk'), 'secondary text stays fully readable');
  assert.ok(theme.includes('decision.needsShadow'));
  const policy = readFileSync(dir + 'InkContrast.kt', 'utf8');
  assert.ok(policy.includes('pow(2.4)'));
  assert.ok(!policy.includes('previous:'), 'a previous wallpaper must not bias the decision');
  const styling = readFileSync(dir + 'WallpaperInk.kt', 'utf8');
  assert.ok(styling.includes('solidBadge'), 'preserve solid app count badges');
  assert.ok(!styling.includes('ImageView'), 'keep app logos and selected icon accents intact');
  assert.ok(!styling.includes('OnPreDraw') && !styling.includes('postDelayed'));
  const lerp = readFileSync(dir + 'WallpaperThemeAI.kt', 'utf8');
  assert.ok(lerp.includes('uiInk = b.uiInk'), 'clock style animation cannot animate foreground polarity');
});

test('editor glass tracks live motion instead of refreshing only after animations', () => {
  const dir = 'android/app/src/main/java/com/oclock/liquidglass/';
  const editor = readFileSync(dir + 'EditorSheetView.kt', 'utf8');
  assert.ok(!editor.includes('bakeResting'));
  assert.ok(!editor.includes('.withLayer()'));
  assert.ok(!editor.includes('setLayerType(View.LAYER_TYPE_HARDWARE'));
  assert.ok(editor.includes('node.matrix.mapPoints(point)'));
  assert.ok(editor.includes('.setUpdateListener { invalidateVisibleGlass(inScroll) }'));
  assert.ok(editor.includes('.setUpdateListener { invalidateVisibleGlass(outScroll) }'));
  assert.ok(editor.includes('invalidateVisibleGlass(sheetCard)'));
  const shaders = readFileSync(dir + 'LiquidGlassShaders.kt', 'utf8');
  assert.ok(shaders.includes('lastSubjectGeneration != subjectGeneration'));
  assert.ok(shaders.includes('blurredBitmap = null'));
  const views = readFileSync(dir + 'LiquidGlassViews.kt', 'utf8');
  assert.ok(views.includes('val key = "${wall.generationId}|'), 'CPU glass cache includes source content identity');
  const main = readFileSync(dir + 'MainActivity.kt', 'utf8');
  const refresh = main.slice(main.indexOf('private fun refreshAllGlass()'), main.indexOf('private fun estimatedShellWidthDp()'));
  assert.ok(refresh.includes('editorSheet.refreshGlass()'));
});


test('notification shade keeps empty glass live and bounds scroll work to the viewport', () => {
  const dir = 'android/app/src/main/java/com/oclock/liquidglass/';
  const shade = readFileSync(dir + 'NotificationShadeOverlayView.kt', 'utf8');
  const empty = shade.slice(shade.indexOf('private inner class ShadeEmptyGlassCard'), shade.indexOf('private inner class ShadeNotificationCard'));
  assert.ok(empty.includes('doOnLayout'));
  assert.ok(empty.includes('.setUpdateListener { invalidate() }'));
  assert.ok(empty.includes('live = true'));
  assert.ok(!empty.includes('setLayerType(LAYER_TYPE_HARDWARE'));
  const cache = shade.slice(shade.indexOf('private fun setCardsHardwareLayer'), shade.indexOf('private fun computeGlassOrigin'));
  assert.ok(!cache.includes('applyLayer(emptyCard)'));
  assert.ok(cache.includes('visibleCardRange(160f * dens)'));
  const transforms = shade.slice(shade.indexOf('private fun updateCardTransforms'), shade.indexOf('private fun triggerFollowersGapWave'));
  assert.ok(transforms.includes('for (idx in visibleCardRange())'));
  assert.ok(!transforms.includes('cardViews.withIndex()'));
  const refresh = shade.slice(shade.indexOf('fun refreshVisibleGlass()'), shade.indexOf('fun refreshGlass()'));
  assert.ok(refresh.includes('for (i in visibleCardRange())'));
  const reconcile = shade.slice(shade.indexOf('fun setNotifications('), shade.indexOf('private fun updateCardTransforms'));
  assert.ok(reconcile.includes('existing[item.id]'));
  assert.ok(!reconcile.includes('cardList.removeAllViews()'));
  assert.ok(reconcile.includes('if (card.item != item) card.bind(item, hub)'));
  const clear = shade.slice(shade.indexOf('private fun runClearCascade'), shade.indexOf('override fun onInterceptTouchEvent'));
  assert.ok(clear.includes('visibleCardRange(0f)'));
  assert.ok(clear.includes('if (card.item?.isDismissible != true) continue'), 'ongoing notifications must not disappear during clear-all');
  assert.ok(!clear.includes('ArrayList(cardViews)'));
  const glass = readFileSync(dir + 'LiquidGlassViews.kt', 'utf8');
  assert.ok(glass.includes('by lazy(LazyThreadSafetyMode.NONE)') || glass.includes('LiquidGlassShaders.acquireCardShader()'));
});


test('shade native scrolling never swallows edge moves and cancelled swipes keep refraction live', () => {
  const dir = 'android/app/src/main/java/com/oclock/liquidglass/';
  const shade = readFileSync(dir + 'NotificationShadeOverlayView.kt', 'utf8');
  const scroll = shade.slice(shade.indexOf('private inner class RubberyShadeScrollView'), shade.indexOf('// ─────────────── Liquid Glass Clear All Circle Button'));
  assert.ok(scroll.includes('val handled = super.dispatchTouchEvent(ev)'));
  assert.ok(scroll.includes('return super.overScrollBy('));
  assert.ok(scroll.includes('ShadeScrollPhysics.edgePull(scrollY, deltaY, scrollRangeY)'));
  assert.ok(!scroll.includes('override fun onTouchEvent'));
  assert.ok(!scroll.includes('override fun onInterceptTouchEvent'));
  assert.ok(!scroll.includes('VelocityTracker'), 'native ScrollView owns drag and fling velocity');
  assert.ok(!scroll.includes('pullingDismiss'), 'ordinary list swipes never dismiss the panel');
  assert.ok(!scroll.includes('lastY = curY'), 'no duplicate motion baseline updates on interception');
  assert.ok(scroll.includes('scrollBody.pivotY = scrollY +'), 'rubber pivot is the viewport edge, not the end of a long list');
  const row = shade.slice(shade.indexOf('private inner class ShadeNotificationCard'), shade.indexOf('// ─────────────── Haptic-Touch Long-Press'));
  const returning = row.slice(row.indexOf('private fun animateGestureReturn()'), row.indexOf('override fun onTouchEvent'));
  assert.ok(returning.includes('setLayerType(LAYER_TYPE_NONE, null)'));
  assert.ok(returning.includes('.setUpdateListener { invalidate() }'));
  assert.ok(returning.includes('.alpha(restAlpha)') && returning.includes('.scaleX(restScaleX)'));
  assert.ok(row.includes('computeGlassOrigin(this, tmpLoc, hostLoc, originOut, live = true)'));
  assert.ok(row.includes('cardSwiping || returningFromSwipe'));
  assert.ok(row.includes('MotionEvent.ACTION_CANCEL && !cardSwiping'));
  assert.ok(row.includes('MotionEvent.ACTION_POINTER_UP'));
  assert.ok(shade.includes('!card.needsLiveGlass'), 'legacy motion caching must skip the active swipe');
});

test('closing notification long press keeps both popup and receding list glass live', () => {
  const dir = 'android/app/src/main/java/com/oclock/liquidglass/';
  const shade = readFileSync(dir + 'NotificationShadeOverlayView.kt', 'utf8');
  const modal = shade.slice(shade.indexOf('private inner class ShadeNotificationActionModal'));
  assert.ok(!modal.includes('morphStage.setLayerType(LAYER_TYPE_HARDWARE'));
  assert.ok(!modal.includes('forceRest = forceRest'));
  assert.ok(modal.includes('.setUpdateListener { actionMenu.invalidate() }'));
  const motion = modal.slice(modal.indexOf('private fun applyModalTransform()'), modal.indexOf('override fun onDraw'));
  assert.ok(motion.includes('refreshVisibleGlass()'));
  assert.ok(motion.includes('invalidateGlass()'));
  assert.ok(!motion.includes('mTarget > 0.5f'), 'closing must repaint just like opening');
  assert.ok(shade.includes('raw > 0.002f && !expandedModal.isOpen'));
});

test('lockscreen clear header finishes before music is released and never flashes back', () => {
  const dir = 'android/app/src/main/java/com/oclock/liquidglass/';
  const center = readFileSync(dir + 'NotificationCenterView.kt', 'utf8');
  assert.ok(center.includes('val isAwaitingEmptyExit: Boolean'));
  const done = center.slice(center.indexOf('private fun finishEmptyExit()'), center.indexOf('private fun handleRowSwipeProgress'));
  assert.ok(done.indexOf('containerCol.visibility = INVISIBLE') < done.indexOf('containerCol.alpha = 1f'));
  assert.ok(done.includes('checkHideWhenEmpty()'));
  const hide = center.slice(center.indexOf('private fun checkHideWhenEmpty()'), center.indexOf('private fun finishEmptyExit()'));
  assert.ok(hide.indexOf('visibility = GONE') < hide.indexOf('onDisplayedCountChanged?.invoke()'));
  assert.ok(center.includes('.setUpdateListener { invalidateCards() }'));
  assert.ok(center.includes('containerCol.visibility = VISIBLE'));
  const main = readFileSync(dir + 'MainActivity.kt', 'utf8');
  const layout = main.slice(main.indexOf('private fun updateMusicAndNotificationsLayout('), main.indexOf('private fun ptrRawX('));
  assert.ok(layout.includes('notificationCenter.isAwaitingEmptyExit'));
  assert.ok(layout.indexOf('notificationCenter.isAwaitingEmptyExit') < layout.indexOf('val showNotifs'));
  assert.ok(main.includes('npBaseTranslationY += previousMusicY - npCard.translationY'));
  assert.ok(main.includes('val needChromeShaderRefresh = springRunning || musicGeometryChanged'));
});

test('selected flashlight has a warm crystal disc and crisp contrasting torch details', () => {
  const views = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LiquidGlassViews.kt', 'utf8');
  const shortcut = views.slice(views.indexOf('class ShortcutCircleButton('), views.indexOf('class DndPillView('));
  assert.ok(shortcut.includes('activeDiscPaint.shader = RadialGradient('));
  assert.ok(shortcut.includes('canvas.drawCircle(cx, cy, discRadius, activeDiscPaint)'));
  assert.ok(shortcut.includes('lerpArgb(uiInk, 0xFF29251F.toInt(), t)'));
  assert.ok(shortcut.includes('val rayLift'));
  assert.ok(shortcut.includes('0xFFFFCB52.toInt()'));
  assert.ok(shortcut.includes('duration = 320L'));
});

test('stacked clock styles persist and invalidate every glyph and boot cache', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const state = readFileSync(root+'AppState.kt','utf8');
  for (const key of ['clockLayout','clockAlignment','clockStretch','clockGradient','clockGradientStart','clockGradientEnd']) {
    assert.ok(state.includes(`j.opt${key === 'clockGradient' ? 'Boolean' : 'String'}("${key}"`));
    assert.ok(state.includes(`put("${key}", cfg.${key})`));
  }
  const glyph = readFileSync(root+'ClockGlyphRenderer.kt','utf8');
  const layer = readFileSync(root+'ClockLayerView.kt','utf8');
  assert.ok(glyph.includes('val key = "outline4|$stretchStyle|$ch|'));
  assert.ok(glyph.includes('val fullKey = "outline4|${cfg.clockAlignment}|${cfg.clockStretch}|'));
  assert.ok(layer.includes('val bootKey = "outline4|${cfg.clockLayout}|${cfg.clockAlignment}|${cfg.clockStretch}|'));
  assert.ok(layer.includes('ClockStyleMath.timeLines('));
  assert.ok(glyph.includes('ClockStyleMath.lineStart('));
  const editor = readFileSync(root+'EditorSheetView.kt','utf8');
  assert.ok(editor.includes('vararg labelTexts: String'));
  assert.ok(editor.includes('cfg.clockGradientEnd = endpoint else cfg.clockGradientStart = endpoint'));
  assert.ok(editor.includes('makeSeekBar(100, 420)'));
  assert.ok(editor.includes('makeSeekBar(60, 200)'));
});

test('real bold fonts ship offline with their redistribution licenses', () => {
  const root = 'android/app/src/main/assets/fonts/';
  for (const font of ['anton','archivo_black','alfa_slab','bowlby','rubik_mono','russo']) {
    const ttf = readFileSync(root+font+'.ttf');
    assert.ok(ttf.length > 10000, `${font} is not a real bundled typeface`);
    assert.equal(ttf.readUInt32BE(0), 0x00010000);
    assert.ok(readFileSync(root+'licenses/'+font+'-OFL.txt','utf8').includes('SIL OPEN FONT LICENSE'));
  }
  const theme = readFileSync('android/app/src/main/java/com/oclock/liquidglass/AdaptiveTheme.kt','utf8');
  assert.ok(theme.includes('tintTop = endpoint(cfg.clockGradientStart)'));
  assert.ok(theme.includes('tintBot = endpoint(cfg.clockGradientEnd)'));
  assert.ok(theme.includes('ClockStyleMath.gradientTint(c, cfg.clockOpacity)'));
});

test('clock resize frame follows ink through the complete transform hierarchy', () => {
  const code = readFileSync('android/app/src/main/java/com/oclock/liquidglass/ClockLayerView.kt','utf8');
  const overlay = code.slice(code.indexOf('class ClockResizeOverlayView'));
  assert.ok(overlay.includes('while (descendant !== shell)'));
  assert.ok(overlay.includes('inkMatrix.postConcat(descendant.matrix)'));
  assert.ok(overlay.includes('descendant.left - ancestor.scrollX'));
  assert.ok(overlay.includes('inkMatrix.mapRect(mappedInk)'));
  assert.ok(overlay.includes('addOnPreDrawListener(followClock)'));
  assert.ok(overlay.includes('removeOnPreDrawListener(followClock)'));
  assert.ok(!overlay.includes('parentV.x + viewX'));
  assert.ok(!overlay.includes('val pivX = viewW * 0.5f'));
  assert.ok(!overlay.includes('.scaleX(0.98f)'));
  assert.ok(!overlay.includes('clockView.updatePreviewTransform(rawScaleX'));
});

test('clock colour UI exposes two direct independent pickers and hides technical controls', () => {
  const code = readFileSync('android/app/src/main/java/com/oclock/liquidglass/EditorSheetView.kt','utf8');
  assert.ok(code.includes('"اللون الأول", radiusDp = 14f) { openClockColorPicker(false) }'));
  assert.ok(code.includes('"اللون الثاني", radiusDp = 14f) { openClockColorPicker(true) }'));
  assert.ok(code.includes('else if (second) cfg.clockGradientEnd = hex else cfg.clockGradientStart = hex'));
  assert.ok(code.includes('advancedBody.visibility = if (show) View.VISIBLE else View.GONE'));
  assert.ok(code.includes('colorCard.addView(opacitySeek)'));
  assert.ok(code.includes('segmentGlass.draw(this, canvas'));
  assert.ok(!code.includes('تطبيق تنسيق الصورة'));
  assert.ok(!code.includes('stretchStyleSegment'));
  assert.ok(!code.includes('gradientEndpointSegment'));
});

test('clock digits keep the font original closed outlines instead of reconstructing a skeleton', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const glyph = readFileSync(root+'ClockGlyphRenderer.kt','utf8');
  assert.ok(glyph.includes('paint.getTextPath(ch.toString()'));
  assert.ok(glyph.includes('outline.transform(matrix)'));
  assert.ok(glyph.includes('canvas.drawPath(outline, paint)'));
  assert.ok(!glyph.includes('ClockStrokeGeometry'));
  assert.ok(!glyph.includes('canvas.drawCircle(x, y, n.radius'));
  const main = readFileSync(root+'MainActivity.kt','utf8');
  const preview = main.slice(main.indexOf('override fun onGeometryPreview'), main.indexOf('private fun applyClockAlignment'));
  assert.ok(!preview.includes('updatePreviewTransform'));
});

test('in-app updates require size hash package version and identical signing certificates', () => {
  const code = readFileSync('android/app/src/main/java/com/oclock/liquidglass/AppUpdateManager.kt','utf8');
  for (const guard of ['file.length() == expected.bytes', 'equals(expected.sha256, true)',
    'archive.packageName == activity.packageName', 'code == expected.code',
    'oldSigners.toSet() == newSigners.toSet()', 'canRequestPackageInstalls()',
    'ExistingPeriodicWorkPolicy.KEEP', 'NetworkType.CONNECTED', 'DownloadManager.Request',
    'FLAG_GRANT_READ_URI_PERMISSION']) assert.ok(code.includes(guard), guard);
  assert.ok(!code.includes('Runtime.getRuntime().exec'));
  const workflow = readFileSync('.github/workflows/android.yml','utf8');
  assert.ok(workflow.includes('oclock-update-signer-v2'));
  assert.ok(workflow.includes('path: .signing/debug.keystore'));
  assert.ok(workflow.includes('OCLOCK_UPDATE_KEYSTORE_B64'));
  const gradle = readFileSync('android/app/build.gradle','utf8');
  assert.ok(gradle.includes("storeFile file(System.getenv('OCLOCK_DEBUG_KEYSTORE'))"));
  assert.ok(workflow.includes("old['signerSha256'] == signer"));
  assert.ok(workflow.includes('gh release upload v1.4.0-debug update.json --clobber'));
});

test('resize is motion-driven and uses an immutable DOWN snapshot without recurring render work', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const clock = readFileSync(root+'ClockLayerView.kt','utf8');
  const overlay = clock.slice(clock.indexOf('class ClockResizeOverlayView'));
  assert.ok(overlay.includes('hypot(dx, dy) <= dragSlop'));
  assert.ok(overlay.includes('ClockStyleMath.resizeFromDown(startSize, startSy, startW, startH'));
  assert.ok(overlay.includes('if (abs(cfg.size - next.first) < 0.001f'));
  assert.ok(overlay.includes('if (dragMoved)'));
  assert.ok(overlay.includes('if (dragDir == null || !dragMoved) return'));
  assert.ok(overlay.includes('clockView.previewGeometry(clockView.config, maxW, maxH)'));
  assert.ok(!overlay.includes('renderDrag'));
  assert.ok(!overlay.includes('onRenderPreview'));
  assert.ok(clock.includes('ClockStyleMath.previewScale(cfg.size, cfg.sx, cfg.sy, committedSize()'));
});

test('video picker decoder and sampling pipeline are removed and old state migrates', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const main = readFileSync(root+'MainActivity.kt','utf8');
  const editor = readFileSync(root+'EditorSheetView.kt','utf8');
  assert.ok(!main.includes('VideoWallpaper'));
  assert.ok(!main.includes('REQ_VIDEO'));
  assert.ok(!editor.includes('onPickVideoWall'));
  const state = readFileSync(root+'AppState.kt','utf8');
  assert.ok(state.includes('if (cfg.wall == "video")'));
  assert.ok(state.includes('"wallpaper_video.mp4").delete()'));
});

test('update download progress is structured and animates a single retargeted arc without looping', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const manager = readFileSync(root+'AppUpdateManager.kt','utf8');
  const banner = readFileSync(root+'UpdateGlassBanner.kt','utf8');
  assert.ok(manager.includes('onDownloadProgress(if (total > 0)'));
  assert.ok(banner.includes('fun setDownloadProgress(value: Float?)'));
  assert.ok(banner.includes('ValueAnimator.ofFloat(fraction, value.coerceIn(0f, 1f))'));
  assert.ok(banner.includes('animator?.cancel()'));
  assert.ok(banner.includes('canvas.drawArc(bounds'));
  assert.ok(!banner.includes('ValueAnimator.INFINITE'));
  assert.ok(banner.includes('if (!wasVisible)'));
});

test('AndroidX activity routes back via its lifecycle dispatcher and volume via public key hooks', () => {
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt','utf8');
  assert.ok(main.includes('onBackPressedDispatcher.addCallback(this'));
  assert.ok(main.includes('override fun onKeyDown(keyCode: Int, event: KeyEvent)'));
  assert.ok(main.includes('override fun onKeyUp(keyCode: Int, event: KeyEvent)'));
  assert.ok(!main.includes('super.dispatchKeyEvent'));
  assert.ok(!main.includes('override fun onBackPressed()'));
});


test('PIN setup is not reset by a zero animation frame and opens only after the editor closes', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const pin = readFileSync(root+'PasscodeOverlayView.kt','utf8');
  const frame = pin.slice(pin.indexOf('private fun applyProgressFrame'), pin.indexOf('fun setInteractiveProgress'));
  assert.ok(!frame.includes('resetToClosedState'));
  assert.ok(frame.includes('if (mode == Mode.UNLOCK) prepareUnlockSession()'));
  assert.ok(pin.includes('setupSession.submit(code) == PinSetupSession.Outcome.SAVED'));
  const open = pin.slice(pin.indexOf('fun openAnimated'), pin.indexOf('fun closeAnimated'));
  assert.ok(open.includes('anim?.start()'));
  const main = readFileSync(root+'MainActivity.kt','utf8');
  const change = main.slice(main.indexOf('override fun onChangePasscodePin'), main.indexOf('override fun onPickAudio'));
  assert.ok(change.includes('editorSheet.close(afterClose ='));
  assert.ok(!change.includes('160L'));
  const state = readFileSync(root+'AppState.kt','utf8');
  assert.ok(state.includes('put("passcodePin", cfg.passcodePin)'));
});

test('new releases produce permission-gated deduplicated OS notices and a safe app-only tap', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const notifications = readFileSync(root+'AppUpdateNotifications.kt','utf8');
  for (const guard of ['POST_NOTIFICATIONS', 'areNotificationsEnabled()', 'IMPORTANCE_NONE',
    'AppUpdatePolicy.shouldNotify', 'PendingIntent.FLAG_IMMUTABLE', 'MainActivity::class.java',
    'ACTION_SHOW_UPDATE', 'last_notified_code', 'manager.notify(NOTIFICATION_ID, notification)']) {
    assert.ok(notifications.includes(guard), guard);
  }
  assert.ok(notifications.indexOf('manager.notify(NOTIFICATION_ID, notification)') <
    notifications.indexOf('putLong("last_notified_code", update.code)'));
  assert.ok(!notifications.includes('ACTION_VIEW'));
  assert.ok(!notifications.includes('verifyAndInstall'));
  const manager = readFileSync(root+'AppUpdateManager.kt','utf8');
  assert.ok(manager.includes('AppUpdateNotifications.showAvailable(context, available)'));
  assert.ok(manager.includes('UpdateRepository.check(applicationContext)'));
  assert.ok(manager.includes('AppUpdateNotifications.clearIfInstalled(activity)'));
  const main = readFileSync(root+'MainActivity.kt','utf8');
  assert.ok(main.includes('override fun onNewIntent(intent: Intent)'));
  assert.ok(main.includes('consumeUpdateNotificationIntent()'));
  assert.ok(readFileSync('android/app/src/main/AndroidManifest.xml','utf8').includes('android.permission.POST_NOTIFICATIONS'));
});

test('native home is registered, lifecycle-bound and cannot bypass the PIN gate', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const manifest = readFileSync('android/app/src/main/AndroidManifest.xml','utf8');
  const main = readFileSync(root+'MainActivity.kt','utf8');
  const home = readFileSync(root+'LauncherHomeView.kt','utf8');
  const controller = readFileSync(root+'LauncherController.kt','utf8');
  assert.ok(manifest.includes('android.intent.category.HOME'));
  assert.ok(manifest.includes('android:launchMode="singleTask"'));
  assert.ok(!manifest.includes('USE_BIOMETRIC') && !manifest.includes('USE_FINGERPRINT'));
  assert.ok(!main.toLowerCase().includes('biometric'));
  // v1.9.100: the swipe-to-unlock shortcut is gone — a configured lock needs a real credential.
  assert.ok(!main.includes('if (cfg.passcodeEnabled) passcodeOverlay.openAnimated(velocity) else setUnlocked(true)'));
  assert.ok(main.includes('passcodeOverlay.openAnimated(velocity)'));
  assert.ok(main.includes('Intent.ACTION_SCREEN_OFF && ::cfg.isInitialized && isUnlocked'));
  assert.ok(main.includes('homeController.handleResult(requestCode, resultCode, data)'));
  assert.ok(home.includes('startDragAndDrop'));
  assert.ok(home.includes('session.preview(target.first,target.second)'));
  assert.ok(home.includes('500L else 1200L'));
  assert.ok(home.includes('ListView(context)'));
  assert.ok(controller.includes('host.startListening()') && controller.includes('host.stopListening()'));
  assert.ok(controller.includes('result != Activity.RESULT_OK || id < 0 || returned != id'));
  assert.ok(controller.includes('role.createRequestRoleIntent(RoleManager.ROLE_HOME)'));
});

test('home optics use a single sharp sample and soft directional inner light without a closed stroke', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const glass = readFileSync(root+'LauncherGlassViews.kt','utf8');
  const home = readFileSync(root+'LauncherHomeView.kt','utf8');
  const controller = readFileSync(root+'LauncherController.kt','utf8');
  const repository = readFileSync(root+'LauncherRepository.kt','utf8');
  const main = readFileSync(root+'MainActivity.kt','utf8');
  assert.ok(glass.includes('float2 basePos=origin+p*scl-n*disp*bendAmount+(p-h)*0.045*(1.0-edge)'));
  // The launcher lens stays a direct one-sample shader; only the crystal folder
  // surface (the lock-screen camera/torch recipe) goes through the card helper.
  assert.equal((glass.match(/LiquidGlassCardHelper\(/g) || []).length, 1);
  assert.ok(glass.includes('class HomeShortcutGlassFrame'));
  assert.ok(glass.includes('HomeInnerLight'));
  assert.ok(!glass.includes('Paint.Style.STROKE'));
  const pager=readFileSync(root+'HomeWorkspacePager.kt','utf8');
  // Live glass follows the wallpaper while swiping: the pager reports real scroll deltas and opts out of hardware freezing for live-content pages.
  assert.ok(pager.includes('override fun onScrollChanged'));
  assert.ok(pager.includes('onScrolled()'));
  assert.ok(pager.includes('shouldCachePage'));
  // Page transitions must not allocate/tear down full-screen hardware layers.
  assert.ok(!pager.includes('LAYER_TYPE_HARDWARE'));
  assert.ok(pager.includes('onSettled()'));
  assert.ok(home.includes('HomeEditSession') && home.includes('HomeEditItemView'));
  assert.ok(!home.includes('setUpdateListener { refreshMaterial'));
  assert.ok(!home.includes('حجم ٢ × ٢'));
  assert.ok(!glass.includes('blurredBitmap') && !glass.includes('BlurMaskFilter'));
  assert.ok(home.includes('fun revealFromUnlock()'));
  assert.ok(home.includes('fun playEntrance('));
  assert.ok(home.includes('fun setUnlockReveal('));
  assert.ok(home.includes('if (lastLayout==snapshot'));
  assert.ok(!home.includes('HomeAppLaunchView'));
  assert.ok(repository.includes('home_glyphs_v7') && repository.includes('cachedCatalog()'));
  assert.ok(repository.includes('LauncherIconStyler.create'));
  assert.ok(controller.includes('refreshApps()\n    }\n    private fun invalidateApps'));
  assert.ok(!controller.includes('makeCustomAnimation'));
  assert.ok(controller.includes('activity.startActivity(intent)'));
  assert.ok(main.includes('homeView.revealFromUnlock()'));
  assert.ok(main.includes('homeController.showIntroduction()'));
});

test('unlock to home is one interruptible spring shared by drag, release and settle', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const main = readFileSync(root+'MainActivity.kt','utf8');
  const home = readFileSync(root+'LauncherHomeView.kt','utf8');
  const pager = readFileSync(root+'HomeWorkspacePager.kt','utf8');
  const physics = readFileSync(root+'UnlockPhysics.kt','utf8');
  const driver = readFileSync(root+'UnlockTransitionDriver.kt','utf8');

  // The old one-shot ValueAnimator unlock is gone; one spring owns the whole scene.
  assert.ok(!main.includes('unlockAnim'));
  assert.ok(main.includes('private val unlockDriver = UnlockTransitionDriver('));
  assert.ok(main.includes('unlockDriver.preview(progress)'));
  assert.ok(main.includes('unlockDriver.release(velocity, distance, resources.displayMetrics.density)'));
  assert.ok(main.includes('unlockDriver.animateTo(if (unlocked) 1f else 0f)'));
  assert.ok(main.includes('homeView.playEntrance(unlockOriginX, unlockOriginY)'));
  assert.ok(main.includes('homeView.setRevealRadius(frame.homeRadiusDp * dens)'));
  assert.ok(main.includes('homeView.setSceneDim(frame.dim)'));
  assert.ok(main.includes('homeView.setUnlockReveal(frame.iconCascade, frame.dockCascade, unlockOriginX, unlockOriginY)'));

  // Physics is pure and unit-tested, not tuned on a device.
  assert.ok(physics.includes('internal class UnlockSpring'));
  assert.ok(physics.includes('internal object UnlockMotion'));
  assert.ok(physics.includes('internal object HomeEntrance'));
  assert.ok(physics.includes('COMMIT_PROGRESS'));
  assert.ok(driver.includes('Choreographer.FrameCallback'));
  assert.ok(driver.includes('spring.kick(') && driver.includes('spring.adopt('));
  assert.ok(!main.includes('PathInterpolator(0.18f, 0.92f, 0.26f, 1f)'));

  // The home settles from the drag, not from a fresh zero state.
  assert.ok(home.includes('HomeEntrance.previewLocal('));
  assert.ok(home.includes('HomeEntrance.progress(elapsedMs, item.weight)'));
  assert.ok(!home.includes('.withLayer().withEndAction { refreshMaterial(v) }'));
  assert.ok(home.includes('ViewOutlineProvider.BACKGROUND'));
  assert.ok(home.includes('override fun onDraw(canvas: Canvas)'));

  // Paging uses the same spring and gains iOS-style edge resistance + depth.
  assert.ok(pager.includes('UnlockSpring('));
  assert.ok(pager.includes('rubberBand('));
  assert.ok(pager.includes('applyParallax()'));
  assert.ok(pager.includes('override fun onScrollChanged'));
});

test('home materials keep app and widget tiles matte while dock, folders and sheets use glass', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const surface = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppearance.kt', 'utf8');
  const repo = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherRepository.kt', 'utf8');
  const controller = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherController.kt', 'utf8');
  assert.ok((home.match(/HomeGlassFrame\(context/g) || []).length >= 2);
  assert.match(home, /private val dock = HomeGlassFrame/);
  assert.match(home, /HomeSurfaceFrame\(context,18f,matte=controller.iconMode==HomeIconMode.DARK\)/);
  assert.doesNotMatch(surface, /BackdropState|RuntimeShader|wallShader|compositedShader/);
  assert.match(repo, /LauncherIconStyler.original\(context.resources,original!!\)/);
  assert.match(repo, /colorFile/);
  assert.match(controller, /putString\("home_icon_mode",mode.storage\)/);
  assert.match(home, /controller.onAppearanceChanged/);
  assert.match(home, /lastLayout=null; rebuild\(\)/);
});

test('live home editing previews on LOCATION/MOVE and leaves app launch transitions to Android', () => {
  const root='android/app/src/main/java/com/oclock/liquidglass/';
  const home=readFileSync(root+'LauncherHomeView.kt','utf8');
  const motion=readFileSync(root+'HomeReflowMotion.kt','utf8');
  const icon=readFileSync(root+'LauncherIconStyler.kt','utf8');
  const controller=readFileSync(root+'LauncherController.kt','utf8');
  const glass=readFileSync(root+'LauncherGlassViews.kt','utf8');
  const location=home.slice(home.indexOf('DragEvent.ACTION_DRAG_LOCATION'),home.indexOf('DragEvent.ACTION_DROP'));
  assert.match(location,/previewDrag\(event.x,event.y\)/);
  assert.match(home,/session.preview\(target.first,target.second\)\?\.let \{ applyEditLayout\(it\) \}/);
  assert.match(home,/reflowMotion.capture\(views.values.filter/);
  assert.match(home,/reflowMotion.afterLayout\(\)/);
  assert.match(motion,/view !in pending/);
  assert.match(motion,/view.scaleX=1f\+/);
  assert.ok(!existsSync(root+'HomeAppLaunchView.kt'));
  assert.doesNotMatch(controller,/makeCustomAnimation|ActivityOptions/);
  assert.match(controller,/activity.startActivity\(intent\)/);
  assert.match(icon,/const val SIZE = 192/);
  assert.match(icon,/roundedSquare\(bitmap\)/);
  assert.match(glass,/sampledAlpha\(px,py/);
});

test('spring resizing reserves space without page overflow and exposes glass folders, gallery and system uninstall', () => {
  const root='android/app/src/main/java/com/oclock/liquidglass/';
  const home=readFileSync(root+'LauncherHomeView.kt','utf8');
  const edit=readFileSync(root+'HomeEditSession.kt','utf8');
  const spring=readFileSync(root+'HomeResizeSpring.kt','utf8');
  const glass=readFileSync(root+'LauncherGlassViews.kt','utf8');
  const lock=readFileSync(root+'LiquidGlassViews.kt','utf8');
  const controller=readFileSync(root+'LauncherController.kt','utf8');
  assert.match(spring,/Choreographer.FrameCallback/);
  assert.match(spring,/vx\+=\(\(tw-w\)\*400f-vx\*35f\)/);
  assert.match(home,/resizeSpring\?\.target\(w,h\)/);
  assert.match(edit,/reserve\(anchor.spanX/);
  assert.doesNotMatch(edit,/out.add\(item/);
  assert.match(home,/showFolderPicker/); assert.match(home,/showFolderContents/);
  assert.match(home,/showWidgetGallery/); assert.match(home,/HomeBuiltinView\(context,kind,music\)/);
  assert.match(home,/showProviderGallery/);
  assert.match(controller,/Intent.ACTION_DELETE/); assert.match(controller,/ApplicationInfo.FLAG_SYSTEM/);
  assert.match(lock,/clockInnerThick = ShortcutInnerLight.THICKNESS/);
  assert.match(glass,/ShortcutInnerLight.alpha\(depth,nx,ny/);
  assert.match(glass,/18.0\*density/);
});


test('top-center pull opens an elastic liquid-glass search without stealing pager gestures', () => {
  const root='android/app/src/main/java/com/oclock/liquidglass/';
  const home=readFileSync(root+'LauncherHomeView.kt','utf8');
  const gesture=readFileSync(root+'HomePullSearchGesture.kt','utf8');
  const pull=readFileSync(root+'HomeSearchPullView.kt','utf8');
  assert.ok(home.includes('private val pullGesture = HomePullSearchGesture'));
  assert.ok(home.includes('private val pullSearch = HomeSearchPullView'));
  assert.ok(home.includes('handlePullSearch'));
  assert.ok(home.includes('onInterceptTouchEvent'));
  assert.ok(home.includes('pullSearchEligible'));
  assert.ok(home.includes('openSearchFromPull'));
  assert.ok(gesture.includes('State.PULLING'));
  assert.ok(gesture.includes('abs(dx) > abs(dy)'));
  assert.ok(gesture.includes('progress >= .72f'));
  assert.ok(pull.includes('backdrop.blurredShader') && !pull.includes('HomeGlassFrame'));
  assert.ok(pull.includes('اسحب للبحث') && pull.includes('اترك للبحث'));
  assert.ok(pull.includes('setPull'));
  // Search uses authentic frameless iOS 26/27 normal Gaussian blur (zero Liquid Glass / zero flat opaque slab).
  assert.ok(home.includes('private fun showSearch()'));
  assert.ok(home.includes('class SearchBlurBackdropView'));
  assert.ok(!home.includes('0xe6101520'));
});

test('elastic resize release preserves velocity and the curved grip has rich tactile feedback', () => {
  const root='android/app/src/main/java/com/oclock/liquidglass/';
  const spring=readFileSync(root+'HomeResizeSpring.kt','utf8');
  const edit=readFileSync(root+'HomeEditItemView.kt','utf8');
  const home=readFileSync(root+'LauncherHomeView.kt','utf8');
  assert.ok(spring.includes('fun releaseVelocity()'));
  assert.ok(spring.includes('releaseVelocityX'));
  assert.ok(spring.includes('releaseStarted'));
  assert.ok(home.includes('spring.releaseVelocity()'));
  assert.ok(edit.includes('CLOCK_TICK'));
  assert.ok(!edit.includes('RadialGradient'));
  assert.ok(!edit.includes('0x52ff7a70'));
  assert.ok(!edit.includes('0xf2ff9b93'));
  assert.ok(edit.includes('gripPulse'));
});

test('folder dwell preview is reversible and appearance settings stay in an animated glass sheet', () => {
  const root='android/app/src/main/java/com/oclock/liquidglass/';
  const home=readFileSync(root+'LauncherHomeView.kt','utf8');
  const session=readFileSync(root+'HomeDragSession.kt','utf8');
  const glass=readFileSync(root+'LauncherGlassViews.kt','utf8');
  const icon=readFileSync(root+'LauncherIconStyler.kt','utf8');
  const appearance=home.slice(home.indexOf('private fun showAppearanceMenu()'),home.indexOf('private fun showAddMenu()'));
  assert.match(appearance,/openGlassSheet/); assert.match(appearance,/HomeSurfaceFrame/);
  assert.match(appearance,/OvershootInterpolator/); assert.doesNotMatch(appearance,/AlertDialog/);
  assert.match(home,/HomeFolderDwell\(\)/); assert.match(home,/session.previewFolder/);
  assert.match(home,/DragEvent.ACTION_DRAG_EXITED/);
  assert.match(session,/beforeFolder/); assert.match(session,/fun clearFolderPreview/);
  assert.match(home,/views.filterKeys \{ it !in retained \}/);
  assert.match(glass,/sampledAlpha/); assert.match(glass,/Pixel-area integration/);
  assert.match(icon,/distance=FloatArray/);
});

test('Arabic launcher polish keeps shared optics, elastic resize and stable page transactions', () => {
  const root='android/app/src/main/java/com/oclock/liquidglass/';
  const home=readFileSync(root+'LauncherHomeView.kt','utf8');
  const glass=readFileSync(root+'LauncherGlassViews.kt','utf8');
  const spring=readFileSync(root+'HomeResizeSpring.kt','utf8');
  const motion=readFileSync(root+'HomeReflowMotion.kt','utf8');
  const controller=readFileSync(root+'LauncherController.kt','utf8');
  const layout=readFileSync(root+'LauncherLayout.kt','utf8');
  // Dock uses a stronger capsule lens while the lock-screen and launcher share one inner-light contract.
  assert.match(home,/private val dock = HomeGlassFrame\(context, backdrop, perf, shell, 34f, 1\.55f\)/);
  assert.ok(glass.includes('uniform float power'));
  assert.ok(glass.includes('chromatically') || glass.includes('split'));
  assert.ok(glass.includes('CRYSTAL_FILL'));
  assert.ok(glass.includes('cornerGain=.55f+.45f*corner'));
  assert.ok(glass.includes('exponential decay'));
  // Resize remains continuous: finger-following spring, elastic release, reserved grid cells.
  assert.ok(spring.includes('vx+=((tw-w)*400f-vx*35f)*step'));
  assert.ok(spring.includes('vx+=((tw-w)*231f-vx*24f)*step'));
  assert.ok(spring.includes('presentedW'));
  assert.ok(!spring.includes('coerceIn(.05f,1f)'));
  assert.ok(home.includes('fun rubber(raw:Float'));
  assert.ok(home.includes('applyEditLayout(result)'));
  // Page jumps/overlaps are guarded by stable page ownership and deferred drops.
  // Pages are never torn down on a page change: no blink, no hitch at the start of a swipe.
  assert.ok(!home.includes('page.removeAllViews()'));
  assert.ok(home.includes('schedulePrebuild'));
  assert.ok(home.includes('never delete its icon'));
  // Folder window: the lock screen's crystal recipe plus one Control Center progress spring.
  assert.ok(glass.includes('class HomeShortcutGlassFrame'));
  assert.ok(glass.includes('clockInnerOp = ShortcutInnerLight.OPACITY'));
  assert.ok(glass.includes('crystalGlassMode = true'));
  assert.ok(glass.includes('bezelDp = 11.5f'));
  assert.ok(glass.includes('thickDp = 17.5f'));
  assert.ok(glass.includes('ior = 1.52f'));
  assert.ok(home.includes('HomeShortcutGlassFrame(context,backdrop,perf,shell,40f,translucentOverlay=true)'));
  assert.ok(home.includes('class FolderProgressSpring'));
  // Fixed iOS 26 3x3 folder proportions regardless of app count, lightweight cached bokeh blur (no per-frame RenderEffect).
  assert.ok(home.includes('val pagerHeight=cellH*3'));
  assert.ok(home.includes('rowCount=3'));
  assert.ok(home.includes('fun captureFolderBlurBackdrop('));
  assert.ok(home.includes('fun boxBlurPass('));
  assert.ok(!home.includes('RenderEffect.createBlurEffect'));
  // Borderless drag and resize: no rectangular outline stroke around moved apps or resized widgets.
  assert.ok(!home.includes('private val highlight ='));
  assert.ok(!home.includes('resizeGhostPaint'));
  // Selection & drag stability: opaque pre-rasterized shadow, no lingering alpha(0f) fade, cancel animations on drop.
  assert.ok(home.includes('SafeDragShadowBuilder'));
  assert.ok(home.includes('View.DRAG_FLAG_OPAQUE'));
  assert.ok(home.includes('fun restoreItemVisibility('));
  assert.ok(!home.includes('wrapper.animate().alpha(0f)'));
  assert.ok(glass.includes('canvas.isHardwareAccelerated'));
  // Real iOS 26 creamy opaque bokeh blur (compact 2-pass box blur + vibrancy lift + safe HARDWARE copy)
  // and true Liquid Glass edge-refraction shader sharing the cached snapshot.
  assert.ok(glass.includes('FOLDER_GLASS_AGSL'));
  assert.ok(glass.includes('fun setBackdropSnapshot('));
  assert.ok(glass.includes('fun setBackdropBlend('));
  assert.ok(home.includes('fun boostSaturationInPlace('));
  assert.ok(home.includes('repeat(2) { boxBlurPass('));
  assert.ok(home.includes('Bitmap.Config.HARDWARE'));
  // Lock-screen rubbery folder spring (with anisotropic squash/stretch, row-staggered ripple,
  // horizontal finger micro-follow) and clean close with zero button-press replay.
  assert.ok(home.includes('omega=if(opening) 9.8f else 11.8f'));
  assert.ok(home.includes('zeta=if(opening) .58f else .82f'));
  assert.ok(home.includes('bounceAnchor=false'));
  assert.ok(home.includes('setWorkspaceBlurAmount'));
  assert.ok(home.includes('setWorkspaceBlurAmount(eased)'));
  assert.ok(!home.includes('setWorkspaceBlurred(true)'));
  assert.ok(home.includes('folderDrag=FolderDrag(window,height*.5f,sign)'));
  assert.ok(home.includes('class FolderBackdropView'));
  assert.ok(home.includes('closeGlassSheet(animated=isFolder)'));
  assert.ok(home.includes('playFolderLandBounce'));
  // Elastic drag-into-folder absorption, rubbery drag-slot ghost spring, unclipped folder tiles,
  // soft fading directional white inner shadow (no closed stroke), subtle folder icon shadows & widget grab fix.
  assert.ok(home.includes('fun playFolderAbsorbAnimation('));
  assert.ok(home.includes('fun setFolderDropTarget('));
  assert.ok(home.includes('fun updateFolderTileInPlace('));
  assert.ok(home.includes('private val dragGhostMotion=HomeReflowMotion('));
  assert.ok(home.includes('class FolderMiniIconView('));
  assert.ok(home.includes('fun alphaBlurPass('));
  assert.ok(!glass.includes('mix(0.24, 0.78, lit)'));
  assert.ok(glass.includes('float fillOp = 18.0 / 255.0;'));
  assert.ok(glass.includes('float clockInnerThick = 0.3;'));
  assert.ok(glass.includes('float expDec = mix(2.40, 1.72, fillOp);'));
  // Seamless folder refraction: no interior nearest-edge normal offset ("X" seam) and smooth C2 bezel taper.
  assert.ok(!glass.includes('2.6 * dens * smoothstep(0.0, 8.0 * dens, depthPx)'));
  assert.ok(glass.includes('float bezelTaper = 1.0 - smoothstep('));
  assert.ok(glass.includes('float2 lensSwell ='));
  assert.ok(home.includes('fun liveItem('));
  assert.ok(home.includes('fun animateDroppedItemLanding('));
  assert.ok(home.includes('fun openAnchoredItemMenu('));
  assert.ok(home.includes('fun buildInlineFolderEditorBody('));
  assert.ok(home.includes('fun animateFolderMiniSlotIn('));
  assert.ok(home.includes('pendingAbsorbSlot'));
  assert.ok(home.includes('fun showFolderNameEditor('));
  assert.ok(home.includes('wasJustDragged('));
  assert.ok(home.includes('"تعديل المجلد"'));
  assert.ok(!home.includes('"تعديل التطبيقات"'));
  assert.ok(home.includes('elasticFolderMode=true'));
  const editSrc=readFileSync(root+'HomeEditItemView.kt','utf8');
  assert.ok(editSrc.includes('fun cancelPullOpen()'));
  assert.ok(editSrc.includes('cancelLongPress()'));
  assert.ok(editSrc.includes('fun prepareDropSettleBody('));
  const layoutSrc=readFileSync(root+'LauncherLayout.kt','utf8');
  const repoSrc=readFileSync(root+'LauncherRepository.kt','utf8');
  assert.ok(layoutSrc.includes('val customTitle: String = ""'));
  assert.ok(layoutSrc.includes('val titleColor: Int = 0'));
  assert.ok(repoSrc.includes('"titleColor"'));
  assert.ok(home.includes('dragGrabOffset'));
  assert.ok(home.includes('resizeEngaged'));
  // Growth smart-pivots into adjacent open lanes without pixel-exact aim, and refused growth bounces.
  const session=readFileSync(root+'HomeEditSession.kt','utf8');
  const itemView=readFileSync(root+'HomeEditItemView.kt','utf8');
  const pagerFile=readFileSync(root+'HomeWorkspacePager.kt','utf8');
  assert.ok(itemView.includes('fun setDropTargetExpanded('));
  assert.ok(itemView.includes('fun playFolderAbsorbBounce('));
  assert.ok(itemView.includes('fun playGhostAppearBounce('));
  assert.ok(session.includes('blocked = true'));
  assert.ok(session.includes('fun findSmartFallback('));
  assert.ok(session.includes('fun findShiftedGrowth('));
  assert.ok(home.includes('bounceBlocked('));
  assert.ok(itemView.includes('fun bounceBlocked('));
  assert.ok(itemView.includes('fun setResizeBlocked('));
  assert.ok(!itemView.includes('drawRoundRect(rect,24*d,24*d,paint)'));
  assert.ok(!itemView.includes('paint.strokeWidth=d;'));
  // First/last page rubber-bands with anisotropic compression, 3D tilt, glass glow and real spring-back.
  assert.ok(pagerFile.includes('edgeSnap = UnlockSpring('));
  assert.ok(pagerFile.includes('1f - 0.09f * edge'));
  assert.ok(pagerFile.includes('width * 0.26f'));
  assert.ok(pagerFile.includes('overscrollFraction'));
  assert.ok(!pagerFile.includes('value >= maxScroll.toFloat() -> { snap.clampTo'));
  assert.ok(home.includes('updateDotsOverscroll'));
  assert.ok(!home.includes('springFolderTo'));
  // Neighbour icons settle on the Control Center spring, not a fixed-duration slide.
  const reflow=readFileSync(root+'HomeReflowMotion.kt','utf8');
  assert.ok(reflow.includes('private val omega: Float = 15.2f'));
  assert.ok(!reflow.includes('ValueAnimator'));
  // The lens re-records at the live screen rectangle instead of stretching a stale frame.
  assert.ok(glass.includes('uniform float2 scl'));
  assert.ok(glass.includes('float2 basePos=origin+p*scl'));
  assert.ok(glass.includes('OnPreDrawListener'));
  assert.ok(glass.includes('transformChanged()'));
  assert.ok(glass.includes('gm.preConcat') || (glass.includes('sx *= v.scaleX') && glass.includes('sy *= v.scaleY')));
  assert.ok(glass.includes('lens.draw(canvas,x,y,sx,sy,softRefraction)'));
  assert.ok(!home.includes('scaleX=1f/sx'));
  // Resizing presents the card itself, and the widget no longer hides behind a hardware layer.
  assert.ok(home.includes('resizeSpring=HomeResizeSpring(resizing)'));
  assert.ok(!home.includes('setLayerType(View.LAYER_TYPE_HARDWARE,null)'));
  // A folder can be pulled open by the finger, not only tapped.
  assert.ok(home.includes('dragOpen=folderDragCallbacks(item)'));
  assert.ok(home.includes('applyFolderProgress'));
  assert.ok(home.includes('settleFolderDrag'));
  const editView=readFileSync(root+'HomeEditItemView.kt','utf8');
  assert.ok(editView.includes('interface FolderDragCallbacks'));
  assert.ok(editView.includes('handlePullOpen'));
  // Context menu: one dark tile family with the shared inner light, dragged by the finger.
  const menu=readFileSync(root+'HomeMenuViews.kt','utf8');
  assert.ok(menu.includes('enum class MenuGlyph'));
  assert.ok(menu.includes('class MenuIconTile'));
  assert.ok(menu.includes('HomeInnerLight.bitmap'));
  assert.ok(menu.includes('class MenuDragPanel'));
  assert.ok(home.includes('MenuIconTile(context,menuGlyphKind(label))'));
  assert.ok(home.includes('val panel=MenuDragPanel(context)'));
  assert.ok(!home.includes('📂'));
  assert.ok(home.includes('queuedDrop'));
  assert.ok(home.includes('queuedDragEnd'));
  assert.ok(home.includes('interactiveFloor'));
  assert.ok(home.includes('it.page == pageIndex'));
  assert.ok(home.includes('child.tag !in expected'));
  // Folders and the widget gallery are Liquid Glass, and multi-app creation anchors to the visible page.
  assert.ok(home.includes('مجلد زجاجي'));
  assert.ok(home.includes('glassAppRow'));
  assert.ok(home.includes('ويدجت بسائل زجاجي'));
  assert.ok(layout.includes('anchor?.page ?: page.coerceIn(0,MAX_PAGES-1)'));
  // System apps get honest settings routes, never a false silent-delete promise.
  assert.ok(controller.includes('fun isSystemApp'));
  assert.ok(controller.includes('FLAG_SYSTEM'));
  assert.ok(controller.includes('تعطيل') || controller.includes('تعطيله') || controller.includes('عطّله'));
  assert.ok(!controller.includes('Runtime.getRuntime().exec("su'));
  assert.ok(home.includes('تطبيق نظام محمي'));
});

test('v1.7.4 compact transparent light-blur Liquid Glass notification banner & preserved iOS 27 clock-corner bloom', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const menu = readFileSync(root + 'HomeMenuViews.kt', 'utf8');
  const pull = readFileSync(root + 'HomeSearchPullView.kt', 'utf8');
  const home = readFileSync(root + 'LauncherHomeView.kt', 'utf8');
  const banner = readFileSync(root + 'IosNotificationBanner.kt', 'utf8');
  const hub = readFileSync(root + 'NotificationHub.kt', 'utf8');
  const main = readFileSync(root + 'MainActivity.kt', 'utf8');
  const manifest = readFileSync('android/app/src/main/AndroidManifest.xml', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  assert.ok(gradle.includes("versionName '1.9.100'"), 'versionName must track the shipped release');
  // Lock-screen EditorSheetView identity reused across Home settings sheets.
  assert.ok(menu.includes('class SettingsGlassSheetCard'));
  assert.ok(menu.includes('class SettingsGlassSectionCard'));
  assert.ok(menu.includes('class SettingsGlassPill'));
  assert.ok(menu.includes('class SettingsIconBadge'));
  assert.ok(menu.includes('Color.argb(198, 12, 14, 22)'));
  assert.ok(menu.includes('Color.argb(172, 17, 20, 31)'));
  assert.ok(menu.includes('Color.argb(166, 26, 86, 146)'));
  assert.ok(home.includes('tag="settingsSheet"'));
  assert.ok(home.includes('SettingsGlassSheetCard(context,backdrop,perf,shell)'));
  assert.ok(home.includes('settingsSectionHeader("الشاشة والمظهر")'));
  assert.ok(home.includes('settingsSectionHeader("إضافة وتنظيم")'));
  assert.ok(home.includes('settingsSectionHeader("النظام والأمان")'));
  assert.ok(!home.includes('"◐  مظهر الأيقونات"'), 'legacy unicode symbol menu rows must stay removed');
  // True neutral desaturated #1D1E20 Liquid Glass teardrop menu (zero orange cast on warm wallpapers).
  assert.ok(menu.includes('MENU_GLASS_AGSL'));
  assert.ok(menu.includes('MENU_CONTENT_AGSL'));
  assert.ok(menu.includes('sdTeardropMorph'));
  assert.ok(menu.includes('createRuntimeShaderEffect'));
  assert.ok(menu.includes('target.setRenderEffect(null)'), 'RenderEffect must clear at rest for sharp native text');
  assert.ok(menu.includes('MENU_SURFACE_COLOR: Int = 0xFF1D1E20.toInt()'));
  assert.ok(menu.includes('float3(29.0 / 255.0, 30.0 / 255.0, 32.0 / 255.0)'));
  assert.ok(menu.includes('neutralSat = mix(0.04, 0.10, edgeRefract)'), 'dark #1D1E20 AGSL must desaturate wallpaper');
  assert.ok(!menu.includes('mix(1.30, 1.24, uLightMode)'), 'old dark saturation boost must stay removed');
  assert.ok(menu.includes('DARK_DESAT_FILTER'), 'API 26-32 fallback must desaturate dark menu backdrop');
  assert.ok(menu.includes('fun setAnchorTravel('));
  assert.ok(menu.includes('fun animateLiquidOpen()'));
  assert.ok(menu.includes('fun animateLiquidClose('));
  assert.ok(menu.includes('fun pulseContentMorph()'));
  assert.ok(!menu.includes('pow(1.0 - p,'), 'AGSL must guard against pow(0.0, y) NaN when p == 1.0');
  assert.ok(home.includes('panel.setAnchorTravel('));
  assert.ok(home.includes('fun computeInPlacePos('), 'folder editor morph must lock anchored side and stay in place');
  assert.ok(home.includes('sampleMenuRegionLuminance'));
  assert.ok(home.includes('menuHairline('));
  assert.ok(home.includes('dragStartedOutsideEdit'));
  assert.ok(home.includes('panel.animateLiquidOpen()'));
  assert.ok(home.includes('dragPanel.animateLiquidClose'));
  // Inline folder editor: centered white dialog text + live preview & revert on actual folder tile.
  assert.ok(home.includes('fun applyLiveFolderPreview('));
  assert.ok(home.includes('menuDismissRevert'));
  // Animated top-center pull-down Spotlight search & FLIP live filtering.
  assert.ok(pull.includes('fun handoffIntoSheet()'));
  assert.ok(pull.includes('MenuGlyph.SEARCH'));
  assert.ok(home.includes('fun openSearchSheet(fromPull: Boolean)'));
  assert.ok(home.includes('setSearchPullDepth'));
  assert.ok(home.includes('highlightSearchMatch'));
  assert.ok(home.includes('addOnPreDrawListener'));
  assert.ok(home.includes('tag="searchResultsContainer"'));
  assert.ok(home.includes('tag="searchEmptyState"'));
  // iOS 27 beta clock-corner rubber bloom Liquid Glass notification banner (in-app + over opened apps).
  assert.ok(manifest.includes('android.permission.SYSTEM_ALERT_WINDOW'));
  assert.ok(banner.includes('object IosNotificationBannerPolicy'));
  assert.ok(banner.includes('class IosNotificationBannerView'));
  assert.ok(banner.includes('object IosNotificationBannerOverlay'));
  assert.ok(banner.includes('BANNER_GLASS_AGSL'));
  assert.ok(banner.includes('CLOCK_PIVOT_LTR') && banner.includes('CLOCK_PIVOT_RTL'));
  assert.ok(banner.includes('ORIGIN_SCALE_X = 0.11f'));
  assert.ok(banner.includes('createBlurEffect'));
  assert.ok(banner.includes('contentRow.setRenderEffect(null)'), 'banner motion blur must clear at rest');
  assert.ok(banner.includes('tag = "iosBannerSubtitle"'));
  assert.ok(banner.includes('MAX_WIDTH_DP = 364f') && banner.includes('ICON_SIZE_DP = 34f'), 'banner must stay compact and sleek');
  assert.ok(banner.includes('includeFontPadding = false'), 'Arabic banner text must drop extra vertical font padding');
  assert.ok(banner.includes('TEXT_ALIGNMENT_VIEW_START'), 'Arabic RTL banner text must align crisply to start');
  assert.ok(banner.includes('float bRad = 2.8 * dens;'), 'banner blur must stay light instead of muddy 9.5dp fog');
  assert.ok(!banner.includes('mix(0.66, 0.45'), 'opaque milky 66% white wash must stay removed');
  assert.ok(banner.includes('fun sampleBackdropLuminance(') && banner.includes('fun usesDarkInkForLuminance('));
  assert.ok(banner.includes('TYPE_APPLICATION_OVERLAY'));
  assert.ok(banner.includes('ShortcutInnerLight.ANGLE'));
  assert.ok(!banner.includes('pow(1.0 - p,'), 'banner AGSL must keep pow() safe');
  assert.ok(hub.includes('var isAppForeground: Boolean'));
  assert.ok(hub.includes('IosNotificationBannerOverlay.show('));
  assert.ok(hub.includes('fun sendContentIntent('));
  assert.ok(home.includes('internal fun captureBannerBlurBackdrop()') && home.includes('val maxDim = 540f'));
  assert.ok(home.includes('"نمط زجاج الإشعار"') && home.includes('"شفاف (Liquid Glass)"'));
  assert.ok(main.includes('iosNotifBanner = IosNotificationBannerView('));
  assert.ok(main.includes('homeView.captureBannerBlurBackdrop()'));
  assert.ok(main.includes('OClockNotificationListenerService.isAppForeground = true'));
  assert.ok(main.includes('OClockNotificationListenerService.isAppForeground = false'));
  assert.ok(home.includes('"إشعارات الآيفون العلوية"'));
  assert.ok(home.includes('fun showBannerSettingsMenu()'));
});

test('v1.7.5 removes idle top-right chips, adds 2-stage empty long-press + Liquid Glass done, fading banner inner glow, and free-form icon color studio', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const pager = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeWorkspacePager.kt', 'utf8');
  const appearance = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppearance.kt', 'utf8');
  const controller = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherController.kt', 'utf8');
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const updateBanner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/UpdateGlassBanner.kt', 'utf8');
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.match(gradle, /versionName '1\.9\.100'/);

  // 1) Idle top-right "تعديل" & "OClock Home  ⌄" removed; 2-stage empty long-press + Liquid Glass "تم".
  assert.ok(!home.includes('chip("OClock Home  ⌄")'), 'OClock Home chip must be removed');
  assert.ok(!home.includes('chip("تعديل")'), 'تعديل chip must be removed');
  assert.ok(home.includes('internal fun handleEmptySpaceLongPress()'));
  assert.ok(home.includes('pager.onEmptyLongPress = { handleEmptySpaceLongPress() }'));
  assert.ok(pager.includes('var onEmptyLongPress: (() -> Unit)? = null'));
  assert.ok(home.includes('tag = "homeEditDoneBtn"') && home.includes('isCrystal = true'));
  assert.ok(home.includes('tag="sheetDoneBtn"') && home.includes('if (editing) setEditing(false)'));

  // 2) Top notification / update / toast banners use soft fading white inner glow (no closed full stroke).
  assert.ok(!banner.includes('outerHairPaint'), 'closed outer hairline stroke removed from banner');
  assert.ok(banner.includes('HomeInnerLight.bitmap('));
  assert.ok(banner.includes('featherW = min(7.8 * dens, uBezel)'));
  assert.ok(banner.includes('0x00ffffff'));
  assert.ok(updateBanner.includes('ShortcutInnerLight.OPACITY') && updateBanner.includes('ShortcutInnerLight.FADE'));
  assert.ok(main.includes('HomeInnerLight.bitmap(width, height, height * 0.5f, dens)'));

  // 3) Free-form icon color studio (global + per-app) with lock-screen-clock fidelity.
  assert.ok(appearance.includes('internal object HomeIconTint'));
  assert.ok(appearance.includes('internal class FreeColorSvPadView'));
  assert.ok(appearance.includes('internal class FreeColorHueBarView'));
  assert.ok(controller.includes('home_icon_glyph_color') && controller.includes('home_icon_tile_color') && controller.includes('home_icon_overrides'));
  assert.ok(home.includes('private fun buildFreeIconColorStudio('));
  assert.ok(home.includes('private fun showSingleIconColorMenu('));
  assert.ok(home.includes('"لون الشعار"') && home.includes('"لون الخلفية"') && home.includes('"لون الأيقونة"'));
});

test('v1.7.6 adds iPhone folder drag-out/reorder, widget remove dissolve, visual app-widget previews, transparent direct inner-glow widgets, rich built-in widgets & OFL Arabic calligraphic fonts', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const home = readFileSync(root + 'LauncherHomeView.kt', 'utf8');
  const appearance = readFileSync(root + 'HomeAppearance.kt', 'utf8');
  const controller = readFileSync(root + 'LauncherController.kt', 'utf8');
  const builtin = readFileSync(root + 'HomeBuiltinView.kt', 'utf8');
  const content = readFileSync(root + 'HomeWidgetsContent.kt', 'utf8');

  // 1) Seamless iPhone drag inside & out of open folders + dissolve of 1-app leftover.
  assert.ok(home.includes('private class FolderItemDrag('));
  assert.ok(home.includes('private fun beginFolderItemDrag('));
  assert.ok(home.includes('private fun updateInFolderReorder('));
  assert.ok(home.includes('private fun transitionFolderDragToWorkspace('));
  assert.ok(home.includes('internal fun extractFolderAppToWorkspace('));
  assert.ok(controller.includes('fun reorderFolder(') && controller.includes('fun dissolveSmallFolderInList('));

  // 2) Smooth elastic pop/shrink/blur-dissolve ghost animation on widget/item removal.
  assert.ok(home.includes('internal fun animateRemoveItem('));
  assert.ok(home.includes('private fun playRemoveDissolveGhost('));
  assert.ok(home.includes('"إزالة الويدجت" -> animateRemoveItem(latest)'));

  // 3) Visual AppWidget gallery with live previews & NO rigid size numbers/presets.
  assert.ok(home.includes('tag="providerGallerySearch"') && home.includes('tag="providerPreviewCard"'));
  assert.ok(home.includes('controller.loadWidgetPreview(info)'));
  assert.ok(home.includes('info.previewLayout!=0'));
  assert.ok(!home.includes('text="${info.minWidth} × ${info.minHeight}"'));
  assert.ok(controller.includes('fun computeNaturalWidgetSpan('));

  // 4) Third-party AppWidgets have transparent host + fading white inner light directly on widget.
  assert.ok(appearance.includes('internal class ExternalWidgetGlassFrame('));
  assert.ok(home.includes('val hostFrame = ExternalWidgetGlassFrame(context)'));
  assert.ok(controller.includes('setPadding(0, 0, 0, 0)'));

  // 5) New adaptive built-in widgets + private photo store + bundled OFL calligraphic fonts.
  for (const kind of ['"photo"', '"weekday"', '"ayah"', '"hadith"', '"dhikr"', '"hijri"', '"quote"']) {
    assert.ok(builtin.includes(kind + ' ->'), `HomeBuiltinView missing ${kind}`);
  }
  assert.ok(content.includes('internal object WidgetPhotoStore'));
  assert.ok(content.includes('HijrahDate.from'));
  assert.ok(controller.includes('const val REQ_WIDGET_PHOTO = 1104'));
  for (const font of ['aref_ruqaa', 'amiri_bold', 'amiri_quran']) {
    const ttf = readFileSync(`android/app/src/main/assets/fonts/${font}.ttf`);
    assert.ok(ttf.length > 50000, `${font}.ttf must be a real bundled typeface`);
    assert.equal(ttf.readUInt32BE(0), 0x00010000);
    assert.ok(
      readFileSync(`android/app/src/main/assets/fonts/licenses/${font}-OFL.txt`, 'utf8').includes('SIL OPEN FONT LICENSE'),
      `missing OFL license for ${font}`
    );
  }
});

test('v1.7.7 fixes invisible floating folder/remove ghosts, speeds up cached lazy widget gallery without preview inner shadow, and opens Gallery directly for photo widget', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const home = readFileSync(root + 'LauncherHomeView.kt', 'utf8');
  const controller = readFileSync(root + 'LauncherController.kt', 'utf8');
  const content = readFileSync(root + 'HomeWidgetsContent.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) Floating overlay ghosts measured & laid out explicitly in onMeasure/onLayout + safe landing reveal.
  assert.ok(home.includes('private fun isFloatingOverlayChild('));
  assert.ok(home.includes('private fun layoutFloatingChild('));
  assert.ok(home.includes('setEditing(true, keepFolderWindow = true)'));
  assert.ok(home.includes('val revealLanded = {'));
  assert.ok(home.includes('pager.showPage(placedItem.page, true)'));

  // 2) Fast cached parallel provider & viewport-lazy preview gallery.
  assert.ok(controller.includes('private val providerExecutor = Executors.newSingleThreadExecutor()'));
  assert.ok(controller.includes('private val previewExecutor = Executors.newFixedThreadPool(3)'));
  assert.ok(controller.includes('fun prefetchWidgetProviders()'));
  assert.ok(controller.includes('fun loadWidgetProviderEntries('));
  assert.ok(controller.includes('fun cancelWidgetPreviewLoads()'));
  assert.ok(home.includes('controller.prefetchWidgetProviders()'));
  assert.ok(home.includes('fun bindVisiblePreviews('));

  // 3) No white inner shadow (ExternalWidgetGlassFrame) inside the provider preview gallery; kept only on Home.
  const galleryStart = home.indexOf('private fun showProviderGallery()');
  const galleryEnd = home.indexOf('private fun setSearchPullDepth(');
  assert.ok(galleryStart > 0 && galleryEnd > galleryStart);
  const gallerySlice = home.slice(galleryStart, galleryEnd);
  assert.ok(!gallerySlice.includes('ExternalWidgetGlassFrame'), 'provider preview gallery must NOT apply white inner shadow');
  assert.ok(!gallerySlice.includes('SettingsGlassSectionCard'), 'provider preview cards must stay lightweight without per-card glass shaders');
  assert.ok(home.includes('val hostFrame = ExternalWidgetGlassFrame(context)'), 'placed Home AppWidgets must keep direct white inner shadow');

  // 4) Direct Gallery picker (ACTION_PICK / ACTION_PICK_IMAGES) — never ACTION_OPEN_DOCUMENT file manager.
  assert.ok(controller.includes('internal fun buildGalleryPhotoIntent(): Intent'));
  assert.ok(controller.includes('MediaStore.Images.Media.EXTERNAL_CONTENT_URI'));
  assert.ok(controller.includes('MediaStore.ACTION_PICK_IMAGES'));
  assert.ok(!controller.includes('ACTION_OPEN_DOCUMENT'), 'photo widget picker must open Gallery, not DocumentsUI file manager');
  assert.ok(content.includes('private fun decodeUriWithFallback('));
});

test('v1.7.8 adds iPhone-style edit jiggle, fused anchor-to-menu expansion morph, and lag-free in-place Home settings sheet navigation', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const menu = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeMenuViews.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) Single Choreographer iPhone-style edit jiggle loop scoped to visible page + dock.
  assert.ok(home.includes('internal fun jiggleAngleFor(item: HomeItem, elapsedSec: Float): Float'));
  assert.ok(home.includes('internal fun applyJiggleFrame(elapsedSec: Float)'));
  assert.ok(home.includes('private fun syncJiggleState('));
  assert.ok(home.includes('private fun stopJiggleLoop('));

  // 2) Fused icon/folder expansion -> #1D1E20 menu emergence -> settle back to 1.0x (and close catch).
  assert.ok(menu.includes('fun computeAnchorScale(progress: Float, closing: Boolean, isWidget: Boolean): Float'));
  assert.ok(menu.includes('fun setAnchorTileSize(tileW: Float, tileH: Float)'));
  assert.ok(menu.includes('var onMorphProgress: ((progress: Float, closing: Boolean) -> Unit)? = null'));
  assert.ok(menu.includes('uniform float2 uAnchorSize;'));
  assert.ok(home.includes('panel.setAnchorTileSize(tileW,tileH)'));
  assert.ok(home.includes('panel.onMorphProgress = { progress, isClosing ->'));
  assert.ok(home.includes('private fun resetMenuAnchorTransform()'));
  assert.ok(!home.includes('scaleX(0.91f).scaleY(0.91f)'), 'old anchor shrink must be replaced by fused expansion morph');

  // 3) Lag-free in-place unlocked Home settings navigation with live unfrozen glass refraction & zero card stagger.
  assert.ok(home.includes('private class SettingsSheetHost('));
  assert.ok(home.includes('private var activeSettingsSheet: SettingsSheetHost?=null'));
  assert.ok(home.includes('isBack: Boolean = false'));
  assert.ok(home.includes('LAYER_TYPE_NONE'));
  assert.ok(home.includes('fun isGalleryActive(): Boolean'));
  assert.ok(!home.includes('setStartDelay(25L+idxNow*28L)'), 'slow widget gallery stagger delay must stay removed');
  assert.ok(!home.includes('RenderEffect.createBlurEffect'), 'RenderEffect.createBlurEffect must never be re-introduced');
});

test('v1.7.9 adds sticky circular goo icon distortion & rubber snap-back, live top banner refraction, and zero-visual-change performance optimizations', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const menu = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeMenuViews.kt', 'utf8');
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const perf = readFileSync('android/app/src/main/java/com/oclock/liquidglass/PerfMonitor.kt', 'utf8');
  const shaders = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LiquidGlassShaders.kt', 'utf8');
  const glass = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherGlassViews.kt', 'utf8');
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) Circular bottom icon droplet distortion + concave sticky metaball bridge + rubber snap-back.
  assert.ok(menu.includes('const val GOO_SNAP_PROGRESS: Float = 0.56f'));
  assert.ok(menu.includes('private const val ANCHOR_GOO_AGSL ='));
  assert.ok(menu.includes('fun computeGooState(progress: Float, closing: Boolean, isWidget: Boolean, out: FloatArray)'));
  assert.ok(menu.includes('fun applyAnchorGooRenderEffect('));
  assert.ok(menu.includes('internal class MenuGooBridgeView('));
  assert.ok(home.includes('MenuGooBridgeView(context)'));
  assert.ok(home.includes('MenuDragPanel.applyAnchorGooRenderEffect('));
  assert.ok(home.includes('MenuDragPanel.clearAnchorGooRenderEffect('));
  assert.ok(home.includes('private fun sampleAnchorEdgeColor('));

  // 2) Live top iOS notification banner refraction refresh on page flips & overlays with reused buffer.
  assert.ok(home.includes('internal fun captureBannerLiveBackdrop(): Bitmap?'));
  assert.ok(home.includes('internal fun releaseBannerBlurBuffers()'));
  assert.ok(home.includes('var onBannerBackdropDirty:'));
  assert.ok(banner.includes('fun notifyBackdropChanged(forceImmediate: Boolean = false)'));
  assert.ok(banner.includes('LIVE_REFRESH_MIN_INTERVAL_MS = 16L'));
  assert.ok(banner.includes('owned: Boolean = true'));
  assert.ok(main.includes('homeView.onBannerBackdropDirty ='));
  assert.ok(main.includes('homeView.captureBannerLiveBackdrop()'));
  assert.ok(main.includes('homeView.releaseBannerBlurBuffers()'));

  // 3) Heavy device load reduction without visual or animation changes.
  assert.ok(perf.includes('fun setSamplingActive(active: Boolean)'));
  assert.ok(perf.includes('DoubleArray(120)'));
  const onPauseSlice = main.slice(main.indexOf('override fun onPause()'), main.indexOf('override fun onStop()'));
  assert.ok(!onPauseSlice.includes('saveReportToDownloads'), 'onPause must not write perf JSON to Downloads on every app switch');
  assert.ok(shaders.includes('fun acquireCardShader(): RuntimeShader'));
  assert.ok(glass.includes('private var instanceShader: RuntimeShader? = null'));
  assert.ok(home.includes('private fun refreshGlassFramesOnly(v: View)'));
  assert.ok(home.includes('private val jiggleItemsById = HashMap<String, HomeItem>'));
  assert.ok(menu.includes('private var sharedGlassShader: RuntimeShader? = null'));
  assert.ok(banner.includes('private var sharedBannerShader: RuntimeShader? = null'));
});

test('v1.8.0 fixes edge-to-edge live banner refraction alignment & double-buffering, eliminates edit-jiggle glass redraw storms, and adds Home tap/frame-drop JSON analyzer', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const glass = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherGlassViews.kt', 'utf8');
  const pager = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeWorkspacePager.kt', 'utf8');
  const perf = readFileSync('android/app/src/main/java/com/oclock/liquidglass/PerfMonitor.kt', 'utf8');
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) Exact shell-space edge-to-edge banner refraction alignment + uSnapBounds clamp + double-buffered top strip.
  assert.ok(banner.includes('private fun computeOriginInShell('));
  assert.ok(banner.includes('private fun backdropWidthPx()'));
  assert.ok(banner.includes('private fun backdropHeightPx()'));
  assert.ok(banner.includes('uniform float2 uSnapBounds;'));
  assert.ok(banner.includes('const val BANNER_CAPTURE_BAND_FRACTION = 0.46f'));
  assert.ok(home.includes('private val bannerLiveBmps = arrayOfNulls<Bitmap>(2)'));

  // 2) Rotation-immune HomeGlassFrame transform walk + duplicate-invalidate guard + cached jiggle params.
  assert.ok(glass.includes('private var pendingGlassRedraw=false'));
  assert.ok(glass.includes('internal fun invalidateIfMoved()'));
  assert.ok(home.includes('private fun ensureJiggleParams()'));
  assert.ok(home.includes('private class JiggleEntry('));
  assert.ok(pager.includes('var onMotionStarted: () -> Unit = {}'));
  assert.ok(!home.includes('setLayerType(View.LAYER_TYPE_HARDWARE,null)'));

  // 3) Full Home tap/gesture/frame-drop diagnostics analyzer matching lock-screen editor & exportable to JSON.
  assert.ok(perf.includes('fun startRecordingSession('));
  assert.ok(perf.includes('fun stopRecordingSession()'));
  assert.ok(perf.includes('fun setEditorSampling('));
  assert.ok(perf.includes('fun recordInteraction('));
  assert.ok(perf.includes('fun setHomeContext('));
  assert.ok(perf.includes('fun updateRefreshRate('));
  assert.ok(perf.includes('"scenarioBreakdown"'));
  assert.ok(perf.includes('"frameDrops"'));
  assert.ok(perf.includes('"interactions"'));
  assert.ok(perf.includes('"frameHistogram"'));
  assert.ok(home.includes('internal fun showPerfAnalyzerMenu()'));
  assert.ok(home.includes('"محلل الأداء وهبوط الفريمات"'));
  assert.ok(home.includes('tag = "homePerfRecChip"'));
  assert.ok(home.includes('oclock-home-perf'));
  assert.ok(main.includes('perf.updateRefreshRate('));
  assert.ok(main.includes('homeView.updatePerfUi(snap)'));
});

test('v1.8.1 fixes live Home settings refraction lag and all v1.8.0 real-device perf bottlenecks', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const menu = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeMenuViews.kt', 'utf8');
  const editItem = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeEditItemView.kt', 'utf8');
  const pager = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeWorkspacePager.kt', 'utf8');
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');

  // 1) Live sub-pixel Home settings glass refraction (no frozen LAYER_TYPE_HARDWARE snapshots).
  assert.ok(menu.includes('internal fun computeRelativeOriginInto('));
  assert.ok(menu.includes('internal class SettingsGlassOriginTracker('));
  assert.ok(menu.includes('internal fun syncSettingsGlassTree('));
  assert.ok(home.includes('OnScrollChangedListener'));
  assert.ok(home.includes('syncSettingsGlassTree(panel)'));
  assert.ok(!home.includes('setLayerType(LAYER_TYPE_HARDWARE'), 'settings sheet must not freeze live refraction on a hardware layer');
  assert.ok(home.includes('var lastScenSig = ""'));

  // 2) Fast live banner capture (256px live band, zero CPU blur on API 33+, no 189ms overlay software draw).
  assert.ok(home.includes('val maxDim = 540f'));
  assert.ok(home.includes('val effectiveMaxDim = if (reuseSharedBuffer) 256f else maxDim'));
  assert.ok(home.includes('val skipCpuBlur = reuseSharedBuffer && android.os.Build.VERSION.SDK_INT >= 33'));
  assert.ok(banner.includes('const val LIVE_SWIPE_STEP_MS = 32L'));

  // 3) Zero offscreen saveLayerAlpha on workspace pages, shared delete badge sprite, dense-page jiggle alternation.
  assert.ok(home.includes('private class HomePageView(context: Context) : FrameLayout(context)'));
  assert.ok(home.includes('override fun hasOverlappingRendering(): Boolean = false'));
  assert.ok(home.includes('val alternateDensePages = visibleCount > 24'));
  assert.ok(editItem.includes('internal fun sharedDeleteBadge(density: Float)'));

  // 4) Single applyParallax per scroll step & no stranded pager.isMoving after snap interruption.
  assert.ok(pager.includes('if (nextScrollX == prevScrollX)'));
  assert.ok(pager.includes('if (isMoving && !swiping && !snapRunning)'));

  // 5) Defer hidden lock-screen C++ clock field renders while unlocked on Home.
  assert.ok(main.includes('private var clockRenderDeferredWhileUnlocked = false'));
});

test('v1.8.2 gives Home notification banner exact lock-screen Liquid Glass (zero pixelation / zero live capture) and further cuts GPU drops', () => {
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const glass = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherGlassViews.kt', 'utf8');
  const menu = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeMenuViews.kt', 'utf8');

  // 1) Home top notification banner reuses exact NotificationCardRow LiquidGlassCardHelper optics while keeping bloom animation.
  assert.ok(banner.includes('internal var useLockScreenGlass: Boolean = false'));
  assert.ok(banner.includes('private fun acquireLockGlassHelper(): LiquidGlassCardHelper?'));
  assert.ok(banner.includes('radiusDp = 24f') && banner.includes('bezelDp = 20f') && banner.includes('thickDp = 16f') && banner.includes('ior = 1.48f'));
  assert.ok(banner.includes('clockInnerOp = 1f') && banner.includes('clockInnerThick = 0.3f') && banner.includes('clockInnerAngleDeg = 76f'));
  assert.ok(banner.includes('fun applyLockScreenTheme(uiInk: Int, uiDim: Int, glassBg: Int)'));
  assert.ok(banner.includes('canvas.scale(1f / sx, 1f / sy)'));
  assert.ok(main.includes('iosNotifBanner.applyLockScreenTheme(cols.uiInk, cols.uiDim, cols.glassBg)'));

  // 2) Keep animation intact while bypassing software snapshots in lock-screen glass mode.
  assert.ok(banner.includes('if (useLockScreenGlass) {\n            if (forceImmediate) card.invalidate()\n            return\n        }'));

  // 3) Visible-page-only refreshGlass, off-screen HomeGlassFrame early exit + backdrop shader tracking,
  //    horizontal jiggle culling + stride staggering, single shared jiggleStopAnim, and settings card culling.
  assert.ok(glass.includes('private fun isOnOffscreenPagerPage(): Boolean'));
  assert.ok(glass.includes('curShader !== lastShaderRef'));
  assert.ok(home.includes('if (v is HomeSurfaceFrame) return'));
  assert.ok(home.includes('val jiggleStride = when'));
  assert.ok(home.includes('private var jiggleStopAnim: ValueAnimator? = null'));
  assert.ok(home.includes('HomeEditItemView.sharedDeleteBadge(d)'));
  assert.ok(menu.includes('private val moveThresholdPx: Float = 0.25f'));
});

test('v1.8.3 eliminates dense edit-mode entry & left/right scroll/drag lag without visual or animation changes', () => {
  const editItem = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeEditItemView.kt', 'utf8');
  const appearance = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppearance.kt', 'utf8');
  const pager = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeWorkspacePager.kt', 'utf8');
  const reflow = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeReflowMotion.kt', 'utf8');
  const glass = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherGlassViews.kt', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) 1:1 flattened app-tile sprite cache (with per-frame bake budget) + non-overlapping app tile rendering + shared matte plate.
  assert.ok(editItem.includes('private val isAppTile: Boolean = false'));
  assert.ok(editItem.includes('private fun drawCachedAppSprite(canvas: Canvas): Boolean'));
  assert.ok(editItem.includes('MAX_SPRITE_BAKES_PER_FRAME = 4'));
  assert.ok(editItem.includes('override fun hasOverlappingRendering(): Boolean = !isAppTile'));
  assert.ok(editItem.includes('internal var suppressAppSprite: Boolean = false'));
  assert.ok(editItem.includes('internal fun invalidateAppSprite()'));
  assert.ok(editItem.includes('private var bodyAnimActive=false'));
  assert.ok(appearance.includes('internal fun sharedMattePlate('));
  assert.ok(home.includes('isAppTile=(item.kind == "app")'));

  // 2) Off-screen pager pages culled to View.INVISIBLE with lazy edit-badge sync and flat glass-frame cache.
  assert.ok(pager.includes('var onPageBecameVisible: ((Int) -> Unit)? = null'));
  assert.ok(pager.includes('page.visibility = View.INVISIBLE'));
  assert.ok(home.includes('private fun syncPageEditingState(pageIndex: Int)'));
  assert.ok(home.includes('var renderedEditing: Boolean = false'));
  assert.ok(home.includes('val glassFrames = ArrayList<HomeGlassFrame>(4)'));

  // 3) O(1) layout/populate fast paths, incremental idle prebuild, direct cached jiggleEntryRef, and recovery-safe stride.
  assert.ok(home.includes('private val layoutItemsById = HashMap<String, HomeItem>'));
  assert.ok(home.includes('val continuousFrame = dt in 0.001f..0.060f'));
  assert.ok(home.includes('editView.jiggleEntryGen == gen'));
  assert.ok(home.includes('val maxPerSlice = 6'));

  // 4) Rotation-safe FLIP reflow bounds (zero jiggle pivot fighting) & eliminated duplicate wall.eval() in HOME_GLASS.
  assert.ok(reflow.includes('if (view.rotation != 0f)'));
  assert.ok(reflow.includes('val sameSize ='));
  assert.ok(glass.includes('half3 color=(ca>0.02)'));
});

test('v1.8.4 eliminates widget-resize frame drops and adds zero-copy GPU live-scene refraction to post-lockscreen notification banner', () => {
  const glass = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherGlassViews.kt', 'utf8');
  const appearance = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppearance.kt', 'utf8');
  const editSession = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeEditSession.kt', 'utf8');
  const builtin = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeBuiltinView.kt', 'utf8');
  const editItem = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeEditItemView.kt', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const shaders = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LiquidGlassShaders.kt', 'utf8');
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) Widget resize: GPU-direct HomeInnerLight.draw (zero multi-MB CPU spike) + border-only bitmap scan + static offsets.
  assert.ok(glass.includes('INNER_LIGHT_AGSL'));
  assert.ok(glass.includes('fun draw(canvas: Canvas, rect: RectF, radius: Float, density: Float, paint: Paint, alpha: Int = 255): Boolean'));
  assert.ok(glass.includes('private val SAMPLE_OFFSETS = floatArrayOf'));
  assert.ok(glass.includes('if (x >= skipMargin && x < w - skipMargin)'));
  // Material isolation preserved on HomeAppearance.kt (no RuntimeShader/BackdropState references) & cached external widget bounds.
  assert.doesNotMatch(appearance, /BackdropState|RuntimeShader|wallShader|compositedShader/);
  assert.ok(appearance.includes('HomeInnerLight.draw(canvas, contentRect, radius, d, glowPaint, alpha = 235)'));
  assert.ok(appearance.includes('private var boundsDirty = true'));

  // 2) Widget resize: 24-bit bitmask reflow, cached resize target view, no HomeBuiltinView invalidation during continuous scale,
  //    single-page layoutCells fast path, single-widget updateAppWidgetSize IPC, and cached Typeface / BatteryManager / StaticLayout.
  assert.ok(editSession.includes('CELL_ORDER_BY_ORIGIN'));
  assert.ok(editSession.includes('private fun spanMask(cell: Int, sx: Int, sy: Int): Int'));
  assert.ok(home.includes('private var resizeTargetView: HomeEditItemView?=null'));
  assert.ok(home.includes('if (needsGlassUpdate) refreshGlassFramesOnly(resizing)'));
  assert.ok(home.includes('onlyPageIndex: Int = -1'));
  assert.ok(home.includes('val layoutAlreadyApplied = controller.layout.items == result'));
  assert.ok(home.includes('isResizing && visibleCount > 10 -> 3'));
  assert.ok(editItem.includes('private val boldCaptionTypeface: Typeface by lazy'));
  assert.ok(builtin.includes('private var cachedBatteryPct = Int.MIN_VALUE'));
  assert.ok(builtin.includes('private var cachedArabicLayout: StaticLayout? = null'));

  // 3) Post-lockscreen notification banner: zero-copy API 33+ RenderNode + RenderEffect live full-scene refraction
  //    sharing exact lock-screen NotificationCardRow Snell optics + white 76° inner glow, with zero software capture.
  assert.ok(shaders.includes('private const val LIVE_CARD_AGSL ='));
  assert.ok(shaders.includes('fun acquireLiveCardShader(): RuntimeShader'));
  assert.ok(shaders.includes('fun configureLiveCardShader('));
  assert.ok(banner.includes('private class LiveSceneGlassRenderer'));
  assert.ok(banner.includes('RenderEffect.createRuntimeShaderEffect(sh, "uBackdrop")'));
  assert.ok(banner.includes('internal fun noteLiveSceneDirty()'));
  assert.ok(banner.includes('internal fun setLiveSceneNode(node: Any?, width: Int, height: Int)'));
  assert.ok(main.includes('private class ShellBannerSceneRecorder'));
  assert.ok(main.includes('override fun onDescendantInvalidated(child: View, target: View)'));
  assert.ok(main.includes('private fun targetOverlapsBannerBand(target: View): Boolean'));
  assert.ok(main.includes('iosNotifBanner.setLiveSceneNode(recorder.node, width, height)'));
});

test('v1.8.5 locks Home to lock-screen-smooth rendering with zero visual or animation changes', () => {
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const shaders = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LiquidGlassShaders.kt', 'utf8');
  const glass = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherGlassViews.kt', 'utf8');
  const appearance = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppearance.kt', 'utf8');
  const pager = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeWorkspacePager.kt', 'utf8');
  const editItem = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeEditItemView.kt', 'utf8');
  const menu = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeMenuViews.kt', 'utf8');
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) AGSL GPU flat-interior fast paths (bit-identical output, skips bezel Snell/pow/inversesqrt on ~70% of pixels).
  assert.ok(shaders.includes('depthPx >= max(2.5, max(uBezel, max(fallLimit, innerSpan) + 0.75))'));
  assert.ok(glass.includes('if(depth<band)'));
  assert.ok(glass.includes('if(depth<specBand)'));
  assert.ok(glass.includes('half3 color=(ca>0.02)'));

  // 2) Zero per-frame parent walks & duplicate same-frame OnPreDrawListener work.
  assert.ok(glass.includes('private var cachedPager: HomeWorkspacePager?=null'));
  assert.ok(glass.includes('private var lastTransformCheckMs=Long.MIN_VALUE'));
  assert.ok(glass.includes('if (vsx == 1f && vsy == 1f)'));
  assert.ok(glass.includes('internal var fastBlurSnapshotMode: Boolean = false'));
  assert.ok(glass.includes('internal fun clearCache()'));
  assert.ok(menu.includes('private var lastSyncFrameMs = Long.MIN_VALUE'));
  assert.ok(menu.includes('fun syncIfMoved(fromPreDraw: Boolean = false): Boolean'));

  // 3) No duplicate pager_settle parallax/scroll/glass invalidation.
  assert.ok(pager.includes('if (snapTargetPx == prevX)'));

  // 4) App sprite cache preserved across unchanged icon refreshes + cached ColorFilter + idle prewarm + drag shadow reuse.
  assert.ok(appearance.includes('private val filterCache = android.util.LruCache<Long, ColorFilter>(48)'));
  assert.ok(appearance.includes('internal fun clearMattePlateCache()'));
  assert.doesNotMatch(appearance, /BackdropState|RuntimeShader|wallShader|compositedShader/);
  assert.ok(editItem.includes('internal var interactiveBakeLimit: Int = MAX_SPRITE_BAKES_PER_FRAME'));
  assert.ok(editItem.includes('internal fun cachedAppSpriteIfReady(): Bitmap?'));
  assert.ok(editItem.includes('internal fun prebakeAppSpriteIfNeeded(): Boolean'));
  assert.ok(editItem.includes('internal var jigglePivotW = -1'));
  assert.ok(home.includes('if (changed) (tile?.parent as? HomeEditItemView)?.invalidateAppSprite()'));
  assert.ok(home.includes('private fun scheduleSpritePrewarm()'));
  assert.ok(home.includes('editTile.cachedAppSpriteIfReady()'));

  // 5) Zero-alloc jiggle loop, no-op finishDrag fast path, cached sheet glass list & Typeface, guarded layout passes.
  assert.ok(home.includes('private fun updateJiggleChild('));
  assert.ok(home.includes('private var suppressPersistRebuild = false'));
  assert.ok(home.includes('private fun findWorkspaceView(id: String?): View?'));
  assert.ok(home.includes('private fun layoutIfNeeded(v: View, l: Int, t: Int, r: Int, b: Int)'));
  assert.ok(home.includes('minWidth = dp(132)'));
  assert.ok(home.includes('val cachedGlass: ArrayList<View> = ArrayList(12)'));
  assert.ok(home.includes('private val sheetSansBold: Typeface by lazy'));
  assert.ok(home.includes('HomeGlassFrame.fastBlurSnapshotMode = true'));

  // 6) Dirty-tracked API 33+ live banner RenderNode + Skia clipRect quick-reject + cached lensNode display list.
  assert.ok(banner.includes('internal fun setLiveSceneGeneration(gen: Int)'));
  assert.ok(banner.includes('rec.clipRect(0f, 0f, bufW.toFloat(), bufH.toFloat())'));
  assert.ok(banner.includes('sceneGen != lastSceneGen'));
  assert.ok(main.includes('private var bannerSceneDirty = true'));
  assert.ok(main.includes('private var bannerBandGen = 1'));
  assert.ok(main.includes('iosNotifBanner.setLiveSceneGeneration(bannerBandGen)'));
  assert.ok(main.includes('fun hasDisplayList(): Boolean = node.hasDisplayList()'));

  // 7) Active memory lifecycle: recycle transient MenuDragPanel backdrop & handle onTrimMemory.
  assert.ok(menu.includes('fun releaseBackdrop()'));
  assert.ok(home.includes('dragPanel.releaseBackdrop()'));
  assert.ok(home.includes('fun trimMemoryCaches(aggressive: Boolean = false)'));
  assert.ok(main.includes('override fun onTrimMemory(level: Int)'));
});

test('v1.8.6 fixes unlock size jump & frame drops, preserves lock screen clock/chrome on wake & reopen, and matches lock-screen EditorSheetView spring for Home settings', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const menu = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeMenuViews.kt', 'utf8');
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const appState = readFileSync('android/app/src/main/java/com/oclock/liquidglass/AppState.kt', 'utf8');
  const wall = readFileSync('android/app/src/main/java/com/oclock/liquidglass/WallpaperEngine.kt', 'utf8');
  const shaders = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LiquidGlassShaders.kt', 'utf8');
  const clock = readFileSync('android/app/src/main/java/com/oclock/liquidglass/ClockLayerView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) Seamless unlock handoff (no 0.97->1.00 snap), active-page-only static reveal cache (no dock double-scale),
  //    skip full-screen saveLayer during unlock fade, deferred widget startListening, idle lock-screen sprite prewarm.
  assert.ok(home.includes('private var revealDeferRest = false'));
  assert.ok(home.includes('private fun syncRevealCache(originX: Float, originY: Float)'));
  assert.ok(home.includes('private fun ensureCenteredPivot(v: View)'));
  assert.ok(home.includes('override fun hasOverlappingRendering(): Boolean = alpha >= 0.995f'));
  assert.ok(home.includes('fun prewarmSpritesIdle()'));
  assert.ok(home.includes('private val deferredWidgetListen = Runnable'));

  // 2) Lock screen clock & chrome persistence (zero blank flash on screen wake or warm/cold recreate).
  assert.ok(main.includes('private fun snapUnlocked(unlocked: Boolean)'));
  assert.ok(main.includes('Intent.ACTION_SCREEN_OFF && ::cfg.isInitialized && isUnlocked) snapUnlocked(false)'));
  assert.ok(appState.includes('fun peekCachedCustomWall(): Bitmap?'));
  assert.ok(appState.includes('fun peekCachedCustomSubject(): Bitmap?'));
  assert.ok(wall.includes('fun makeInstantBackdropPlaceholder(name: String): Bitmap'));
  assert.ok(shaders.includes('fun peekSoftBlurredBackdrop('));
  assert.ok(clock.includes('private fun drawColdStartFallback(canvas: Canvas)'));
  assert.ok(clock.includes('fun peekLastArtifact(minuteKey: String, font: String, layout: String): ClockArtifact?'));

  // 3) Post-unlock Home settings sheet Choreographer spring parity with lock-screen EditorSheetView
  //    + zero-relayout topInsetPx height morph + VelocityTracker swipe-down dismiss + interruptible reopen.
  assert.ok(menu.includes('var topInsetPx: Float = 0f'));
  assert.ok(menu.includes('drawTopOffsetPx = topOff'));
  assert.ok(home.includes('val omegaSlide = if (isClosing) 26.0f else 23.5f'));
  assert.ok(home.includes('val zetaSlide = if (isClosing) 0.94f else 0.86f'));
  assert.ok(home.includes('val omegaMorph = 22.0f'));
  assert.ok(home.includes('fun startOpenSpring(startSlideY: Float, startScale: Float, initVelY: Float)'));
  assert.ok(home.includes('fun startCloseSpring(initialVelocityY: Float, onDone: () -> Unit)'));
  assert.ok(home.includes('android.view.VelocityTracker'));
  assert.ok(home.includes('private var closingSettingsSheet: SettingsSheetHost? = null'));
  assert.ok(!home.includes('ValueAnimator.ofInt(curH,targetH)'), 'per-frame lp.height relayout animator must stay removed');
});

test('v1.8.7 fixes dock icon top-left collapse on child requestLayout and adds safe Clear Cache + automatic version-upgrade cache purge', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const cache = readFileSync('android/app/src/main/java/com/oclock/liquidglass/AppCacheManager.kt', 'utf8');
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const editor = readFileSync('android/app/src/main/java/com/oclock/liquidglass/EditorSheetView.kt', 'utf8');
  const updater = readFileSync('android/app/src/main/java/com/oclock/liquidglass/AppUpdateManager.kt', 'utf8');
  const controller = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherController.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) Dock child slot persistence & pre-layout request flag fix (prevents collapse to (0,0,1,1)).
  assert.ok(home.includes('private fun syncDockChildLayoutParams(dockW: Int, dockH: Int)'));
  assert.ok(home.includes('private fun hasMisplacedDockChild(dockW: Int, dockH: Int): Boolean'));
  assert.ok(home.includes('val dockWasRequested = dock.isLayoutRequested'));
  assert.ok(home.includes('dock.layoutDirection = LAYOUT_DIRECTION_LTR'));

  // 2) Safe cache manager + automatic upgrade cleanup + Home & lock-screen Clear Cache action.
  assert.ok(cache.includes('fun purgeOnVersionUpgrade(context: Context): Boolean'));
  assert.ok(cache.includes('fun clearAll('));
  assert.ok(cache.includes('fun measureCacheBytes('));
  assert.ok(cache.includes('fun formatBytesArabic('));
  assert.ok(main.includes('AppCacheManager.purgeOnVersionUpgrade(this)'));
  assert.ok(main.includes('override fun onClearAppCache()'));
  assert.ok(updater.includes('fun clearCachedUpdate()'));
  assert.ok(controller.includes('fun forceClearCachesAndReload()'));
  assert.ok(home.includes('مسح الكاش وإعادة التحميل'));
  assert.ok(home.includes('fun clearHomeCachesAndRebuild()'));
  assert.ok(editor.includes('مسح الكاش وإعادة التحميل'));
  assert.ok(editor.includes('fun onClearAppCache() {}'));
});

test('v1.8.8 fixes stuck drag alpha, settings header pill desync, immediate original icon refresh, un-folder cancel animation, and lightweight normal blur in settings', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const home = readFileSync(root + 'LauncherHomeView.kt', 'utf8');
  const menu = readFileSync(root + 'HomeMenuViews.kt', 'utf8');
  const edit = readFileSync(root + 'HomeEditItemView.kt', 'utf8');
  const appearance = readFileSync(root + 'HomeAppearance.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  assert.ok(gradle.includes("versionName '1.9.100'"));

  // 1) Stuck low-alpha icon after drag -> edit mode -> settings sheet -> Done.
  assert.ok(home.includes('private fun restoreStaleWorkspaceVisibility(forceLastDragged: Boolean = false)'));
  assert.ok(home.includes('restoreStaleWorkspaceVisibility(forceLastDragged = true)'));
  assert.ok(edit.includes('fun needsBodyRestore(): Boolean'));
  const resetMenuSlice = home.slice(home.indexOf('private fun resetMenuAnchorTransform()'), home.indexOf('private fun sampleAnchorEdgeColor('));
  assert.ok(resetMenuSlice.includes('anchor.alpha = 1f'));

  // 2) Settings header Done/Back pills stay locked to glass sheet top during height morph & initial layout.
  assert.ok(menu.includes('private var lastDrawnTopInsetPx: Float = Float.NaN'));
  assert.ok(home.includes('panel.topInsetPx=initMorphTop.toFloat()'));
  assert.ok(home.includes('panel.invalidateOutline()\n                panel.invalidate()'));

  // 3) Switching icon mode to ORIGINAL immediately repaints all existing page & dock icons.
  const onAppSlice = home.slice(home.indexOf('controller.onAppearanceChanged = {'), home.indexOf('// Prepare persisted page views'));
  assert.ok(onAppSlice.includes('rebuild(); refreshAppIcons();'));
  assert.ok(onAppSlice.includes('HomeSurfaceFrame.clearMattePlateCache()'));
  assert.ok(appearance.includes('fun setMatteEnabled(enabled: Boolean): Boolean'));
  assert.ok(appearance.includes('fun setCustomFillColor(color: Int): Boolean'));

  // 4) Smooth un-folder / cancel animation when dragging off a preview folder mid-gesture.
  assert.ok(home.includes('private fun spawnFolderCancelDissolveGhost(folderView: View)'));
  assert.ok(home.includes('private fun clearFolderDissolveGhosts()'));
  assert.ok(edit.includes('fun playFolderCancelRestoreBounce(fromScale: Float = 0.62f)'));
  assert.ok(edit.includes('fun playFolderCancelReleaseBounce()'));

  // 5) Normal lightweight blur instead of nested Liquid Glass behind icons inside Home settings sheet.
  const appearanceMenu = home.slice(home.indexOf('private fun showAppearanceMenu()'), home.indexOf('private fun showAddMenu()'));
  assert.ok(!appearanceMenu.includes('HomeGlassFrame('), 'appearance mode cards must not nest heavy HomeGlassFrame refraction');
  const sectionCard = menu.slice(menu.indexOf('internal class SettingsGlassSectionCard('), menu.indexOf('internal class SettingsGlassPill('));
  assert.ok(!sectionCard.includes('LiquidGlassCardHelper('), 'SettingsGlassSectionCard must use lightweight normal blur instead of LiquidGlassCardHelper');
  assert.ok(sectionCard.includes('backdrop.blurredShader'), 'SettingsGlassSectionCard draws shared pre-blurred backdrop');
});

test('stable update signing is gated to approved refs; other runs use a disposable signer', () => {
  const workflow=readFileSync('.github/workflows/android.yml','utf8');
  const restore=workflow.slice(workflow.indexOf('id: update-signing'),workflow.indexOf('- name: Prepare disposable'));
  const disposable=workflow.slice(workflow.indexOf('- name: Prepare disposable'),workflow.indexOf('- name: Prepare stable'));
  const save=workflow.slice(workflow.indexOf('- uses: actions/cache/save'),workflow.indexOf('- name: Build installable'));
  assert.match(restore,/if: env\.OCLOCK_UPDATE_SIGNER_RUN == 'true'/);
  assert.match(disposable,/if: env\.OCLOCK_UPDATE_SIGNER_RUN != 'true'/);
  assert.doesNotMatch(disposable,/SIGNING_BACKUP|cache\/save/);
  assert.match(save,/if: env\.OCLOCK_UPDATE_SIGNER_RUN == 'true' && github\.event_name != 'pull_request' && steps\.update-signing\.outputs\.cache-hit != 'true'/);
  assert.match(workflow,/OClock-PR-Test-APK-not-an-update/);
  assert.match(workflow,/oclock-android-pr-\{0\}/);
  // Publishing is a deliberate manual dispatch on the signer-anchor branch, never an ordinary push or PR.
  assert.match(workflow,/if: env\.OCLOCK_UPDATE_SIGNER_RUN == 'true' && github\.event_name == 'workflow_dispatch'/);
  // Stable signing is limited to the anchor branch or explicit dispatch on the approved maintenance branch.
  assert.ok(workflow.includes("github.ref == 'refs/heads/arena/82e52d0e-oclock-liquid-glass'"));
  assert.ok(workflow.includes("github.ref == 'refs/heads/arena/a6b94c16-oclock-liquid-glass'"));
  assert.ok(workflow.includes("github.ref == 'refs/heads/arena/82e52d0e-oclock-liquid-glass'"));
  assert.ok(workflow.includes("github.event.pull_request.base.ref == 'arena/82e52d0e-oclock-liquid-glass'"));
});

test('published update manifest is read from the built APK instead of a typed version', () => {
  const workflow=readFileSync('.github/workflows/android.yml','utf8');
  const publish=workflow.slice(workflow.indexOf('- name: Publish direct APK release link'));
  assert.doesNotMatch(publish,/versionName='\d/);
  assert.doesNotMatch(publish,/versionName='1\.5\.6'/);
  assert.doesNotMatch(publish,/--title "OClock Liquid Glass v\d/);
  assert.match(publish,/aapt2/);
  assert.match(publish,/dump/);
  assert.match(publish,/badging/);
  assert.match(publish,/apk_code == code/);
  assert.match(publish,/versionName=version_name/);
  assert.match(publish,/release-title\.txt/);
  // The verified APK must be live before clients can read the new manifest.
  assert.ok(publish.indexOf('gh release upload v1.4.0-debug update.json')
    > publish.indexOf('gh release upload v1.4.0-debug OClock-Liquid-Glass-v1.4.0.apk'));
});

test('v1.8.9 Liquid Glass search pill, lighter iOS 26 Spotlight, fixed pull-down search, and widget teardrop color studio', () => {
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const pullGesture = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomePullSearchGesture.kt', 'utf8');
  const pullView = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeSearchPullView.kt', 'utf8');
  const appearance = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppearance.kt', 'utf8');
  const builtin = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeBuiltinView.kt', 'utf8');
  const controller = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherController.kt', 'utf8');
  const menuViews = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeMenuViews.kt', 'utf8');

  assert.match(gradle, /versionName '1\.9\.100'/);

  // 1) Home search button upgraded to crystal Liquid Glass SettingsGlassPill with MenuGlyph.SEARCH
  assert.ok(home.includes('private val searchButton: SettingsGlassPill'));
  assert.ok(home.includes('tag = "homeSearchPill"'));
  assert.ok(home.includes('searchButton.setLeadingGlyph(MenuGlyph.SEARCH'));
  assert.ok(home.includes('searchButton.syncLiveRefraction()'));
  assert.ok(!home.includes('chip("⌕  بحث")'));
  assert.ok(menuViews.includes('internal fun setLeadingGlyph('));

  // 2) Frameless iOS 26/27 Spotlight evolved to pure normal Gaussian blur (no opaque 234 dark slab, no Liquid Glass box)
  assert.ok(home.includes('class SearchBlurBackdropView'));
  assert.ok(!home.includes('Color.argb(234,29,30,32)'));
  assert.ok(home.includes('tag = "searchBarPill"'));
  assert.ok(pullView.includes('Color.argb(136, 28, 31, 40)'));

  // 3) Pull-down-to-search fixes: sub-slop tracking preserved, PULLING calls move(), velocity flick, folder-tile exclusion
  assert.ok(pullGesture.includes('edgeMarginFraction: Float = 0.20f'));
  assert.ok(home.includes('else if(pullGesture.state==HomePullSearchGesture.State.PULLING)'));
  assert.ok(home.includes('android.view.VelocityTracker'));
  assert.ok(home.includes('isPointOnFolderTile(event.x, event.y)'));

  // 4) Widget teardrop popup + inline free-form color editor (preserving external widget inner white shadow)
  assert.ok(!home.includes('if(!wasEditing && latest.kind !in listOf("app","folder")) return@setOnLongClickListener true'));
  assert.ok(home.includes('fun buildInlineWidgetColorEditorBody('));
  assert.ok(home.includes('tag = "widgetFreeColorStudio"'));
  assert.ok(home.includes('if(label=="لون الويدجت")'));
  assert.ok(home.includes('"لون الأيقونة", "لون الويدجت"'));
  assert.ok(controller.includes('"home_widget_overrides"'));
  assert.ok(controller.includes('fun setWidgetColors('));
  assert.ok(appearance.includes('internal data class HomeWidgetColorOverride('));
  assert.ok(appearance.includes('fun setCustomColors(contentColor: Int, backgroundColor: Int)'));
  assert.ok(appearance.includes('HomeInnerLight.draw(canvas, contentRect, radius, d, glowPaint, alpha = 235)'));
  assert.ok(builtin.includes('fun setCustomContentColor(color: Int)'));
});

test('v1.9.0 reliable folder Liquid Glass & frameless normal-blur iPhone iOS 26/27 Spotlight with fluid motion', () => {
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const glass = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherGlassViews.kt', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const pullView = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeSearchPullView.kt', 'utf8');
  const polish = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');

  assert.match(gradle, /versionName '1\.9\.100'/);

  // 1) Folder Liquid Glass reliability across all pages, snapshots, wallpapers, and open-folder fallback
  assert.ok(glass.includes('private var instanceShader: RuntimeShader? = null'));
  assert.ok(glass.includes('private var instanceLightShader: RuntimeShader? = null'));
  assert.ok(glass.includes('private var lastFrostRef: Any? = null'));
  assert.ok(glass.includes('private var drawnWithGlass = false'));
  assert.ok(glass.includes('private var lastDrawnGx = Float.NaN'));
  assert.ok(glass.includes('internal fun requestGlassRefresh(immediateIfVisible: Boolean = true)'));
  const onDrawStart = glass.indexOf('override fun onDraw(canvas: Canvas)');
  const snapCheckIdx = glass.indexOf('if(!canvas.isHardwareAccelerated && fastBlurSnapshotMode)', onDrawStart);
  const clearPendingIdx = glass.indexOf('pendingGlassRedraw=false', onDrawStart);
  assert.ok(snapCheckIdx > onDrawStart && snapCheckIdx < clearPendingIdx, 'fastBlurSnapshotMode must return before clearing pendingGlassRedraw');
  assert.ok(home.includes('HomeGlassFrame(context,backdrop,perf,shell,18f,1.32f)'), 'closed folder tiles must engage consistent opticalPower > 1.01');
  assert.ok(home.includes('g.requestGlassRefresh(immediateIfVisible = false)'), 'refreshGlass must mark off-screen page folders dirty');
  assert.ok(home.includes('private var ownsBlurSnapshot = true'), 'FolderBackdropView must guard shared fallback bitmaps from recycling');
  assert.ok(home.includes('setBlurSnapshot(blurBmp, owned = capturedBlur != null)'));

  // 2) Authentic frameless iPhone iOS 26/27 Spotlight with pure normal blur (zero Liquid Glass inside Search)
  assert.ok(!pullView.includes('HomeGlassFrame'), 'HomeSearchPullView must use normal blur without HomeGlassFrame');
  const openIdx = home.indexOf('private fun openSearchSheet(fromPull: Boolean)');
  const closeIdx = home.indexOf('private fun closeSearch(animated: Boolean = false)');
  const searchSlice = home.slice(openIdx, closeIdx);
  assert.ok(!searchSlice.includes('HomeGlassFrame'), 'openSearchSheet must not use Liquid Glass HomeGlassFrame');
  assert.ok(!searchSlice.includes('captureFolderBlurBackdrop'), 'openSearchSheet must avoid synchronous frame-0 snapshot stalls');
  assert.ok(home.includes('private inner class SearchBlurBackdropView'));
  assert.ok(home.includes('private val pullBlurScrim = SearchBlurBackdropView'));
  const builderSlice = home.slice(home.indexOf('private fun buildSpotlightOverlay()'), openIdx);
  assert.ok(builderSlice.includes('tag = "searchBlurBackdrop"'));
  assert.ok(builderSlice.includes('tag = "searchTopDock"'), "v1.9.100: the field row is top-anchored");
  assert.ok(builderSlice.includes('tag = "searchBarPill"'));
  assert.ok(builderSlice.includes('tag = "searchCloseBtn"'));
  assert.ok(builderSlice.includes('tag = "searchSuggestionsCard"'));
  assert.ok(builderSlice.includes('tag = "searchTopHitCard"'));
  assert.ok(builderSlice.includes('"اقتراحات التطبيقات"') && builderSlice.includes('"أفضل نتيجة"'));
  assert.ok(builderSlice.includes('spotlightEaseOut') && home.includes('PathInterpolator(0.22f, 1f, 0.36f, 1f)'));
  assert.ok(home.includes('updatePullVeil = true'));
  assert.ok(!home.includes('RenderEffect.createBlurEffect'));

  // 3) Dedicated Robolectric regression coverage
  assert.ok(polish.includes('fun v190_folderLiquidGlassStateTracksFastSnapshotOffscreenAndLateBackdrop()'));
  assert.ok(polish.includes('fun v190_spotlightUsesFramelessNormalBlurBottomPillTopHitAndLivePullVeil()'));
});

test('v1.9.1 fading Spotlight inner shadow, smooth zero-freeze batched Spotlight open & lock-screen Liquid Glass clock recovery', () => {
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const pullView = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeSearchPullView.kt', 'utf8');
  const clockView = readFileSync('android/app/src/main/java/com/oclock/liquidglass/ClockLayerView.kt', 'utf8');
  const clockGlyph = readFileSync('android/app/src/main/java/com/oclock/liquidglass/ClockGlyphRenderer.kt', 'utf8');
  const mainKt = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const polish = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');

  assert.match(gradle, /versionName '1\.9\.100'/);

  // 1) Fading directional inner shadow (no closed outline stroke) on search pill, close button, and pull capsule
  const capsuleStart = home.indexOf('private fun createSpotlightFrostCapsule(');
  const capsuleEnd = home.indexOf('private fun applySearchRowIcon(', capsuleStart);
  const capsuleSlice = home.slice(capsuleStart, capsuleEnd);
  assert.ok(capsuleSlice.includes('HomeInnerLight.drawWithShader('), 'createSpotlightFrostCapsule must render fading HomeInnerLight GPU inner shadow');
  assert.ok(capsuleSlice.includes('HomeInnerLight.bitmap('), 'createSpotlightFrostCapsule must provide fading bitmap fallback on API 26-32');
  const pillDefStart = home.indexOf('var barRimAlpha');
  const pillDefEnd = home.indexOf('val searchDock = LinearLayout', pillDefStart);
  const pillSlice = home.slice(pillDefStart, pillDefEnd);
  assert.ok(!pillSlice.includes('setStroke('), 'searchBarPill and searchCloseBtn must NOT use a closed outline setStroke()');
  assert.ok(!pullView.includes('setStroke('), 'HomeSearchPullView must NOT use a closed outline setStroke()');
  assert.ok(pullView.includes('HomeInnerLight.drawWithShader('), 'HomeSearchPullView must render fading HomeInnerLight inner shadow');

  // 2) Zero-freeze smooth Spotlight open (superseded in v1.9.2 by true O(1) SpotlightVirtualListView + lightweight icons + deferred IME)
  const openIdx = home.indexOf('private fun openSearchSheet(fromPull: Boolean)');
  const closeIdx = home.indexOf('private fun closeSearch(animated: Boolean = false)');
  const searchSlice = home.slice(openIdx, closeIdx);
  assert.ok(home.includes('private inner class SpotlightVirtualListView('), 'Spotlight must use O(1) virtualized row list');
  assert.ok(home.includes('applySearchRowIcon(app, holder.iconImg, holder.iconBg'), 'scrollable rows must use lightweight icon binder');
  assert.ok(searchSlice.includes('postDelayed(imeRunnable, 430L)'), 'soft keyboard must open after entrance finishes');
  assert.ok(home.includes('cancelPendingSearchWork()'), 'closeSearch/detach must cancel pending search runnables');

  // 3) Lock-screen clock reliability: process-global monotonic version, OOM/cancel retry, config-accurate cold geometry, resume health check
  assert.ok(clockView.includes('private val globalApplyVersion = AtomicLong(0L)'), 'ClockGlassView must use process-global version matching C++ g_latest_version');
  assert.ok(clockView.includes('private const val MAX_RENDER_RETRIES = 3'), 'ClockGlassView must retry cancelled/failed field builds');
  assert.ok(clockView.includes('catch (_: OutOfMemoryError)'), 'ClockGlassView must recover from low-memory OOM with lower-ss Liquid Glass');
  assert.ok(clockView.includes('fun isArtifactHealthy('), 'ClockGlassView must expose health check');
  assert.ok(clockView.includes('fun ensureGpuShaderReady()'), 'ClockGlassView must lazily restore AGSL shader');
  assert.ok(clockGlyph.includes('fun estimateClockGeometry('), 'ClockGlyphRenderer must estimate exact clock bounds without 260x210 fallback');
  assert.ok(!clockView.includes('art?.wDp ?: 260f'), 'onMeasure must not fall back to hardcoded 260x210dp');
  assert.ok(mainKt.includes('private fun ensureLockClockHealthy('), 'MainActivity must sync wallpaper shader, layout, and Liquid Glass artifact on return');
  assert.ok(mainKt.includes('override fun onWindowFocusChanged(hasFocus: Boolean)'), 'MainActivity must verify clock health on window focus restore');

  // 4) Dedicated Robolectric tests
  assert.ok(polish.includes('fun v191_spotlightBatchesLargeAppListsWithLightweightRowsAndFadingInnerShadowCapsules()'));
  assert.ok(polish.includes('fun v191_clockGlassViewMeasuresFromConfigGeometryNotHardcoded260x210AndGuardsRecycledArtifacts()'));
});

test('v1.9.2 zero-jank virtualized Spotlight search, warm overlay reuse, background overdraw skip & removal of + buttons', () => {
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const polish = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');

  assert.match(gradle, /versionName '1\.9\.100'/);

  const vlistStart = home.indexOf('private inner class SpotlightVirtualListView(');
  const closeEnd = home.indexOf('private fun recyclePullVelocity()', vlistStart);
  assert.ok(vlistStart > 0 && closeEnd > vlistStart, 'Spotlight virtual list & sheet block must exist');
  const spotlightBlock = home.slice(vlistStart, closeEnd);

  // 1) True O(1) virtualized recycling — zero appendBatch() frame storms & zero requestLayout during scroll
  assert.ok(!spotlightBlock.includes('appendBatch'), 'Spotlight must not run background appendBatch inflation loops');
  assert.ok(!spotlightBlock.includes('pendingSearchBatch'), 'pendingSearchBatch must be removed');
  assert.ok(spotlightBlock.includes('addViewInLayout('), 'SpotlightVirtualListView must attach recycled rows without triggering ScrollView requestLayout');
  assert.ok(spotlightBlock.includes('removeViewInLayout('), 'SpotlightVirtualListView must recycle offscreen rows in layout');
  assert.ok(spotlightBlock.includes('recycledPool'), 'SpotlightVirtualListView must pool SearchRowHolder instances');
  assert.ok(spotlightBlock.includes('override fun dispatchDraw(canvas: Canvas)'), 'SpotlightVirtualListView must paint dividers and header directly in dispatchDraw');

  // 2) Warm overlay & shader reuse guarded by monotonic session token, cleared on aggressive trim & detach
  assert.ok(home.includes('private var cachedSpotlight: SpotlightSheetHolder? = null'), 'Spotlight overlay must be warm-reused across opens');
  assert.ok(home.includes('private var searchSessionToken = 0'), 'Spotlight rapid close->reopen must be guarded by monotonic session token');
  assert.ok(home.includes('tfSearchRegular') && home.includes('tfSearchMedium') && home.includes('tfSearchBold'), 'Spotlight Typefaces must be cached once');
  assert.ok(spotlightBlock.includes('private class IndexedSearchApp(') || home.includes('private class IndexedSearchApp('), 'normalized search index must be cached');
  assert.ok(spotlightBlock.includes('perf.recordWork("home.searchOpen"'), 'Spotlight open time must be recorded in PerfMonitor');

  // 3) No per-app "+" add buttons anywhere inside Spotlight rows or Top Hit card
  assert.ok(!spotlightBlock.includes('＋'), 'Spotlight rows and Top Hit card must NOT contain per-app ＋ add buttons');
  assert.ok(!spotlightBlock.includes('إضافة للشاشة'), 'Spotlight must not include add-to-home button labels');

  // 4) Zero full-screen .withLayer() offscreen FBO allocation stalls & hidden background Home overdraw
  assert.ok(!spotlightBlock.includes('.withLayer()'), 'Spotlight must avoid full-screen .withLayer() offscreen GPU FBO allocations');
  assert.ok(home.includes('private fun hideWorkspaceBehindSearch()'), 'Home pager/dock/dots must hide once opaque blur covers screen');
  assert.ok(home.includes('private fun restoreWorkspaceVisibilityAfterSearch()'), 'Home pager/dock/dots must restore on dismiss/drag/detach');
  assert.ok(spotlightBlock.includes('!hasSurfaceFrame') || !spotlightBlock.includes('HomeSurfaceFrame'), 'Spotlight must not allocate HomeSurfaceFrame inside suggestions or rows');

  // 5) Dedicated Robolectric verification
  assert.ok(polish.includes('fun v192_spotlightVirtualizesScrollReusesOverlayAndRemovesAddPlusButtons()'));
});


test('v1.9.3 Spotlight has a softer shared-pill transition and coordinated keyboard', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const pull = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeSearchPullView.kt', 'utf8');
  const polish = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  const open = home.slice(home.indexOf('private fun openSearchSheet('), home.indexOf('private fun closeSearch('));
  const close = home.slice(home.indexOf('private fun closeSearch('), home.indexOf('private fun recyclePullVelocity('));
  assert.ok(open.includes('computeSearchPillMorphDelta(searchPill, searchDock'));
  assert.ok(close.includes('includeDockTranslation = true'));
  assert.ok(open.includes('startSearchSpring(searchPill, DynamicAnimation.SCALE_X'));
  assert.ok(open.includes('postDelayed(imeRunnable, 430L)'));
  const builder = home.slice(home.indexOf('private fun buildSpotlightOverlay()'), home.indexOf('private fun openSearchSheet('));
  assert.ok(builder.includes('setWindowInsetsAnimationCallback('));
  assert.ok(open.includes('searchOverlay === overlay'));
  assert.ok(home.includes('cancelSearchSpringsFor(this)'));
  assert.ok(pull.includes('aT * aT * (3f - 2f * aT)'));
  assert.ok(pull.includes('.setDuration(340L)'));
  assert.ok(polish.includes('fun v193_spotlightUsesSoftSpringsSharedPillMorphAndSmoothPullHandoff()'));
});


test('v1.9.6 app library uses a recycled grid, alphabetical filtering and directional gestures', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const drawer = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppDrawerView.kt', 'utf8');
  const gesture = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppDrawerGesture.kt', 'utf8');
  const pull = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeSearchPullView.kt', 'utf8');
  assert.ok(drawer.includes('GridView(context)') && drawer.includes('convertView?.tag as? TileHolder'));
  assert.ok(drawer.includes('numColumns = 4'));
  assert.ok(drawer.includes('categoryExecutor.execute') && drawer.includes('categoryLabel(it.category)'));
  assert.ok(drawer.includes('grid.setSelection(index - index % 4)') && drawer.includes('setOnLongClickListener'));
  assert.ok(drawer.includes('orientation = LinearLayout.VERTICAL') && drawer.includes('ScrollView(context)'));
  assert.ok(home.includes('blurView = SearchBlurBackdropView(context)'));
  assert.ok(home.includes('applyAppIconStyle(app, app.key, image, tile)'));
  assert.ok(drawer.includes('HomeSurfaceFrame(context') && drawer.includes('SpringAnimation(content'));
  assert.ok(drawer.includes('blurView.alpha') && drawer.includes('setDragProgress'));
  assert.ok(!drawer.includes('ListView(context)'));

  assert.ok(drawer.includes('beginLetterPreview(key)') && drawer.includes('finishLetterPreview()'));
  assert.ok(gesture.includes('abs(dx) > abs(dy)') && gesture.includes('bottomInset'));
  assert.ok(home.includes('handleDrawerGesture(event)') && home.includes('closeAppDrawer(false)'));
  assert.ok(pull.includes('اترك للإلغاء') && pull.includes('progressTrack.scaleX'));
});


test('v1.9.5 drawer redesign preserves wallpaper blur and real Home icon styling', () => {
  const polish = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(polish.includes('fun v195_appDrawerUsesBlurVerticalRecyclingAndHomeIconStyling()'));
});


test('v1.9.6 folder glass survives drag shadow snapshots and layout moves', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const glass = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherGlassViews.kt', 'utf8');
  const polish = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(glass.includes('dragShadowSnapshotMode') && glass.includes('if (!shadowSnapshot)'));
  assert.ok(home.includes('finally { HomeGlassFrame.dragShadowSnapshotMode = previous }'));
  assert.ok(home.includes('item.kind == "folder" && item.id in movedIds'));
  assert.ok(polish.includes('fun v196_dragShadowAndFolderMovesPreserveLiveGlassState()'));
  assert.ok(polish.includes('fun v196_drawerShowsGridAndRealCategoryFilters()'));
});


test('v1.9.7 elastic drawer, glass search, letter peek and rounded photo drag snapshots', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const drawer = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppDrawerView.kt', 'utf8');
  const appearance = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppearance.kt', 'utf8');
  const polish = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(home.includes('createGlassSurface = { radius -> HomeGlassFrame('));
  assert.ok(drawer.includes('appDrawerLetterBubble') && drawer.includes('updatePreviewFromRawY'));
  assert.ok(drawer.includes('onInterceptTouchEvent(event: MotionEvent)') && drawer.includes('grid.canScrollVertically(-1)'));
  assert.ok(appearance.includes('canvas.clipPath(softwareClipPath)'));
  assert.ok(home.includes('pendingDrawerSearch') && home.includes('target.requestGlassRefresh()'));
  assert.ok(polish.includes('fun v197_letterPreviewDrawerSwipeAndSearchHandoff()'));
  assert.ok(polish.includes('fun v197_softwarePhotoWidgetSnapshotIsRoundedAtAllCorners()'));
});


test('v1.9.8 alphabet marker follows sections and mixed-direction labels stay bounded', () => {
  const drawer = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppDrawerView.kt', 'utf8');
  const polish = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(drawer.includes('appDrawerAlphabetMarker') && drawer.includes('setOnScrollListener'));
  assert.ok(drawer.includes('animateToFinalPosition(target)') && drawer.includes('railScroll.smoothScrollTo'));
  assert.ok(drawer.includes('TEXT_DIRECTION_FIRST_STRONG') && drawer.includes('BREAK_STRATEGY_SIMPLE'));
  assert.ok(drawer.includes('content.alpha = 1f') && drawer.includes('setDuration(250L)'));
  assert.ok(polish.includes('fun v198_railTracksGridAndLabelsStayBounded()'));
});


test('v1.9.9 keeps glass paint opaque, distinguishes edit paging, and focuses new widgets', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const edit = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeEditItemView.kt', 'utf8');
  const glass = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherGlassViews.kt', 'utf8');
  const controller = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherController.kt', 'utf8');
  const drawer = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeAppDrawerView.kt', 'utf8');
  const tests = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(glass.includes('paint.color = Color.WHITE') && glass.includes('paint.color = previousColor'));
  assert.ok(edit.includes('postDelayed(editDragHold, editHoldDelayMs)') && edit.includes('removeCallbacks(editDragHold)'));
  assert.ok(controller.includes('pending_widget_page') && controller.includes('onWidgetAdded(item)'));
  assert.ok(home.includes('pager.showPage(item.page, true)') && home.includes('warmDrawerTask'));
  assert.ok(drawer.includes('content.translationY = travel.coerceAtLeast(dp(180)) * (1f - p)'));
  assert.ok(tests.includes('fun v199_editSwipeDoesNotStartDragButHoldDoes()'));
  assert.ok(tests.includes('fun v199_folderLensPaintDoesNotLeakSnapshotAlpha()'));
  assert.ok(tests.includes('fun v199_newWidgetFocusesItsActualPageAndDrawerWarms()'));
});


test('v1.9.10 edit tile differentiates quick page swipes from slow moves', () => {
  const edit = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeEditItemView.kt', 'utf8');
  const pager = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeWorkspacePager.kt', 'utf8');
  const tests = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(edit.includes('editHoldDelayMs = 200L') && edit.includes('registerEditTouch()'));
  assert.ok(edit.includes('beginEditMove()') && edit.includes('if (resizing || deleting)'));
  assert.ok(pager.includes('isFastEditPageSwipe') && pager.includes('velocity?.computeCurrentVelocity(1000)'));
  assert.ok(tests.includes('fun v1910_fastFlickPagesAndSlowEditMovementDrags()'));
});


test('v1.9.11 elastic home dots and edge-area paging preserve size-aware dock glass', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const home = readFileSync(root + 'LauncherHomeView.kt', 'utf8');
  const dots = readFileSync(root + 'HomePageDotsView.kt', 'utf8');
  const glass = readFileSync(root + 'LauncherGlassViews.kt', 'utf8');
  const tests = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(dots.includes('SpringAnimation(follower)') && dots.includes('setScrollPosition'));
  assert.ok(home.includes('claimOutsidePagerSwipe(event)') && home.includes('forwardOutsidePagerEvent'));
  assert.ok(home.includes('cancelPullSearch()') && home.includes('outsidePagerEditTile'));
  assert.ok(glass.includes('float dockBand=edge') && glass.includes('min(h.x,h.y)*0.9'));
  assert.ok(tests.includes('fun v1911_pageOutsideGridAndLiquidDots()'));
});


test('v1.9.12 softens dock and drawer-search optics without changing folders', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const glass = readFileSync(root + 'LauncherGlassViews.kt', 'utf8');
  const home = readFileSync(root + 'LauncherHomeView.kt', 'utf8');
  const drawer = readFileSync(root + 'HomeAppDrawerView.kt', 'utf8');
  const tests = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(home.includes('1.55f).apply { softRefraction = true }'));
  assert.ok(drawer.includes('(this as? HomeGlassFrame)?.softRefraction = true'));
  assert.ok(glass.includes('internal var softRefraction = false'));
  assert.ok(glass.includes('smoothstep(0.0,band*0.38,depth)*edge'));
  assert.ok(glass.includes('mix(edge,rimBlend*0.48,softRim)'));
  assert.ok(glass.includes('mix(color,dispersed,mix(1.0,0.18,softRim))'));
  assert.ok(glass.includes('if (softRim) .3f else 1f') && glass.includes('if (softRefraction) 120 else 255'));
  assert.ok(tests.includes('fun v1912_softLensOnlyOnDockAndDrawerSearch()'));
  // The new rim envelope is zero at both edges and has continuous eased shoulders.
  const smooth = x => { const t = Math.max(0, Math.min(1, x)); return t*t*(3-2*t); };
  const envelope = x => smooth(x/.38) * (1-smooth((x-.78)/.22));
  assert.equal(envelope(0), 0); assert.equal(envelope(1), 0);
  assert.ok(envelope(.001) < .001 && envelope(.999) < .001);
  assert.ok(envelope(.5) > .99);
});


test('v1.9.13 confines menu goo to its local anchor and cleans interrupted menus', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const home = readFileSync(root + 'LauncherHomeView.kt', 'utf8');
  const menu = readFileSync(root + 'HomeMenuViews.kt', 'utf8');
  const tests = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(menu.includes('abs(mcx - icx) <= max(48f * d, iWidth * 1.25f)'));
  assert.ok(menu.includes('abs(mEdgeY - iEdgeY) <= max(80f * d, iWidth * 1.5f)'));
  assert.ok(menu.includes('canvas.clipRect(min(iconCx, menuCx) - pad'));
  assert.ok(menu.includes('left + translationX + pivotX + (localX - pivotX) * scaleX'));
  assert.ok(home.includes('disposeClosingMenuOverlay()') && home.includes('closingMenuOverlay !== overlay'));
  assert.ok(home.includes('Gravity.TOP or Gravity.LEFT'));
  assert.ok(tests.includes('fun v1913_menuBridgeNeverDrawsRemoteStreaks()'));
  assert.ok(tests.includes('fun v1913_reopeningMenuCleansInterruptedClose()'));
});


test('v1.9.14 keeps recycled drawer names aligned and softens the inner glass transition', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const drawer = readFileSync(root + 'HomeAppDrawerView.kt', 'utf8');
  const glass = readFileSync(root + 'LauncherGlassViews.kt', 'utf8');
  const tests = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.ok(drawer.includes('class DrawerAppCell(context: Context) : ViewGroup(context)'));
  assert.ok(drawer.includes('label.layout(0, dp(60), width, dp(60) + label.measuredHeight)'));
  assert.ok(drawer.includes('grid.setSelection(index - index % 4)'));
  assert.ok(glass.includes('edge=1.0-smoothstep(0.0,band,depth)'));
  assert.ok(!glass.includes('edge=1.0-smoothstep(band*0.78,band,depth)'));
  assert.ok(glass.includes('(100 - i * 12).coerceAtLeast(28)'));
  assert.ok(tests.includes('fun v1914_recycledDrawerLabelsKeepTheirColumnGeometry()'));
  assert.ok(tests.includes('fun v1914_softwareLensStaysRoundedAndSmooth()'));
  const smooth = x => { const t = Math.max(0, Math.min(1, x)); return t*t*(3-2*t); };
  assert.ok(1-smooth(.2) < 1 && 1-smooth(.2) > 1-smooth(.5));
  assert.ok(1-smooth(.8) < 1-smooth(.5));
});

test('v1.9.15 keeps independent Home wallpapers and glass separate from lock depth', () => {
  const state = readFileSync('android/app/src/main/java/com/oclock/liquidglass/AppState.kt', 'utf8');
  const editor = readFileSync('android/app/src/main/java/com/oclock/liquidglass/EditorSheetView.kt', 'utf8');
  const activity = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  assert.match(state, /homeWallpaperShared = j\.optBoolean\("homeWallpaperShared", true\)/);
  assert.match(state, /custom_home_wall\.jpg/);
  assert.match(editor, /"صور جهازي"/);
  for (const label of ['شاشة القفل', 'الشاشة الرئيسية', 'كلاهما']) assert.ok(editor.includes(label));
  assert.doesNotMatch(editor, /homeWallMode|onPickCustomHomeWall/);
  assert.match(editor, /setLockDepthControlsVisible/);
  assert.match(activity, /LauncherHomeView\(this, homeController, homeBackdrop/);
  assert.match(activity, /token == homeWallRenderToken/);
  assert.match(activity, /WallpaperDestinationPlan\.forChoice/);
  const apply = activity.slice(activity.indexOf('private fun applyWallpaperChoice'), activity.indexOf('private fun cancelDepthActivationFlow'));
  assert.doesNotMatch(apply, /onExtractAiDepth|runLockScreenDepthActivation/);
  assert.match(apply, /stageWallpaperImage/);
  assert.match(activity, /pending_wallpaper_uri/);
});


test('Android Home wallpaper mirrors launcher choices and preserves the selected workspace page', () => {
  const manifest = readFileSync('android/app/src/main/AndroidManifest.xml', 'utf8');
  const activity = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const destination = readFileSync('android/app/src/main/java/com/oclock/liquidglass/WallpaperDestination.kt', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const androidTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomePolishContractTest.kt', 'utf8');
  assert.match(manifest, /android\.permission\.SET_WALLPAPER/);
  assert.match(activity, /WallpaperManager\.FLAG_SYSTEM/);
  assert.match(activity, /wallpaperSyncExecutor\.execute/);
  assert.match(destination, /mirrorToAndroidHome: Boolean get\(\) = changeHome/);
  assert.match(activity, /if \(plan\.mirrorToAndroidHome\)/);
  assert.match(home, /pager\.showPage\(pager\.currentPage, animated = false\)/);
  assert.doesNotMatch(home, /if \(pager\.currentPage != 0\) \{ pager\.showPage\(0\)/);
  assert.match(androidTest, /longPressAndReturnKeepSelectedLastWorkspacePage/);
});


test('v1.9.19 keeps three wallpaper choices and drops the bundled Yuta image', () => {
  const editor = readFileSync('android/app/src/main/java/com/oclock/liquidglass/EditorSheetView.kt', 'utf8');
  const activity = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const testFile = readFileSync('android/app/src/test/java/com/oclock/liquidglass/WallpaperDestinationTest.kt', 'utf8');
  const body = editor.slice(editor.indexOf('private fun buildWallpaperBody'), editor.indexOf('// 2. Grouped iOS Toggle Switch Rows'));
  for (const text of ['صور جهازي', 'عزل AI', 'أمام الساعة']) assert.ok(body.includes(text));
  assert.doesNotMatch(body, /يوتا|denji|دينجي/);
  assert.match(body, /wallpaperActionsRow\.addView\(tile/);
  assert.doesNotMatch(body, /PresetWall\.entries/);
  assert.doesNotMatch(activity, /onSelectYutaWallpaper|yuta_sky|BUNDLED_YUTA/);
  assert.doesNotMatch(editor, /onSelectYutaWallpaper|yuta_thumb/);
  assert.match(activity, /LockDepthVisibility\.alphaForHomeReveal\(unlockFrame\.homeAlpha\)/);
  assert.match(testFile, /wallpaperActionsStayOnOneRowAndOnlyLockActionsHideOnHome/);
  assert.ok(!existsSync('android/app/src/main/assets/wallpapers/yuta_sky.jpg'));
  assert.ok(!existsSync('android/app/src/main/assets/wallpapers/yuta_thumb.jpg'));
  assert.ok(!existsSync('android/app/src/main/assets/subjects/denji.png'));
});



test('v1.9.33 switch glass follows the kube.io reference: no rings, no stripes, no stroke', () => {
  const lg = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LiquidGlassSwitchView.kt', 'utf8');
  const painterFile = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LiquidGlassSwitchPainter.kt', 'utf8');
  const testFile = readFileSync('android/app/src/test/java/com/oclock/liquidglass/WallpaperDestinationTest.kt', 'utf8');
  // Still the kube.io geometry/physics (scaled up for readability).
  assert.match(lg, /const val TRACK_W_DP = 65f/);
  assert.match(lg, /const val THUMB_W_DP = 59\.3125f/);
  assert.match(lg, /const val BASE_SCALE = 0\.65f/);
  assert.match(lg, /const val ACTIVE_SCALE = 0\.90f/);
  // White disc at rest, glass only while moving.
  assert.match(lg, /if \(glass < 0\.02f\) \{[\s\S]{0,240}veilPaint\.color = Color\.WHITE/);
  // Reference-accurate refraction: the kube.io displacement + specular maps (thumb-filter),
  // which define the internal capsule curvature — not hand-painted radial rings.
  assert.match(painterFile, /switch_displacement\.png/);
  assert.match(painterFile, /switch_specular\.png/);
  assert.match(painterFile, /displacementScaleRefPx/);
  assert.match(painterFile, /specular/i);
  assert.doesNotMatch(lg, /while \(i < SOFT_STEPS\)/);
  assert.doesNotMatch(lg, /for \(k in 0 until BAND_STEPS\)/);
  assert.doesNotMatch(lg, /fun drawRefractionFold\(/);
  // No stroke pass around the capsule.
  assert.doesNotMatch(lg, /canvas\.drawRoundRect\(capsule, capR, capR, rimPaint\)/);
  // The capsule is fully filled by the painter and the wiring passes origin/refraction scale.
  const sheet = readFileSync('android/app/src/main/java/com/oclock/liquidglass/EditorSheetView.kt', 'utf8');
  assert.match(sheet, /LiquidGlassSwitchView\.THUMB_W_DP \* d/);
  assert.match(sheet, /LiquidGlassSwitchView\.THUMB_H_DP \* d/);
  assert.match(sheet, /computeShellOrigin\(view\)/);
  assert.match(painterFile, /private fun withAlpha\(color: Int, f: Float\): Int/);
  assert.match(testFile, /refractionEdgeIsWideAndSoftAndTheBorderStrokeIsGone/);
});



test('v1.9.47 removes the white shadow behind dark/black launcher text', () => {
  const ink = readFileSync('android/app/src/main/java/com/oclock/liquidglass/WallpaperInk.kt', 'utf8');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // Dark-text mode (black ink / white shadow) must not render a white text halo.
  assert.match(ink, /if \(shadowColor == Color\.TRANSPARENT \|\| ink == Color\.BLACK\) 0f else 2\.5f/);
  // Home labels/titles: dark text gets no white shadow.
  assert.match(home, /return if\(lum<72f\) Color\.TRANSPARENT else 0xb8000000\.toInt\(\)/);
  assert.match(home, /setShadowLayer\(2\.4f \* d, 0f, 0\.8f \* d, if \(color == Color\.BLACK\) Color\.TRANSPARENT else 0x80000000\.toInt\(\)\)/);
  assert.match(home, /if \(ink == Color\.BLACK\) Color\.TRANSPARENT else 0xaa000000\.toInt\(\)/);
  assert.match(home, /if \(ink == Color\.BLACK\) Color\.TRANSPARENT else 0xb3000000\.toInt\(\)/);
  // Notification banner dark-ink text must not use a white shadow.
  assert.match(banner, /if \(darkInk\) \{[\s\S]*?titleView\.setShadowLayer\(0f, 0f, 0f, Color\.TRANSPARENT\)[\s\S]*?metaView\.setShadowLayer\(0f, 0f, 0f, Color\.TRANSPARENT\)/);
});



test('v1.9.48 queues notification banners sequentially and shows fuller body text', () => {
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const center = readFileSync('android/app/src/main/java/com/oclock/liquidglass/NotificationCenterView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // Sequential queue: a busy banner queues new arrivals instead of replacing in place.
  assert.match(banner, /val isBusy = showing \|\| \(visibility == VISIBLE && activeItem != null\)/);
  assert.match(banner, /queue\.removeAll \{ it\.first\.id == item\.id \}/);
  assert.match(banner, /if \(queue\.size >= 8\) queue\.removeFirst\(\)/);
  assert.match(banner, /queue\.addLast\(item to iconBmp\)/);
  // Stale replay guard prevents boot/reconnect banner storms.
  assert.match(banner, /const val STALE_ARRIVAL_MS = 20_000L/);
  assert.match(banner, /if \(item\.timestampMs > 0L && \(nowMs - item\.timestampMs\) > STALE_ARRIVAL_MS\) return false/);
  // Fuller notification body text (the caps now live in one shared policy).
  assert.match(banner, /maxLines = NotificationBodyText\.BANNER_LINES/);
  assert.match(center, /maxLines = NotificationBodyText\.LOCK_SCREEN_LINES\n\s*ellipsize = TextUtils\.TruncateAt\.END/);
});



test('v1.9.49 keeps tall notification banner top visible and estimates tall card height', () => {
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const center = readFileSync('android/app/src/main/java/com/oclock/liquidglass/NotificationCenterView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // Banner resting top inset must leave room for the -16dp clock-tuck animation.
  assert.match(banner, /val desired = max\(topInsetPx \+ dp\(6f\), dp\(24f\)\)/);
  // Fixed-height lock-screen cards keep a reliable height for layout/stack math even before
  // the first measure, so the fallback no longer depends on a per-message line count.
  assert.match(center, /fun cardHeightEstimate\(\): Float \{/);
  assert.match(center, /return fixedCardHeight\.toFloat\(\)/);
});



test('v1.9.50 removes menu bridge white rim and preserves existing notification transforms', () => {
  const menu = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeMenuViews.kt', 'utf8');
  const center = readFileSync('android/app/src/main/java/com/oclock/liquidglass/NotificationCenterView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // The white rim highlight on the menu bridge caused a stray white line on long-press.
  assert.ok(!menu.includes('canvas.drawPath(leftEdgePath, rimPaint)'));
  assert.ok(!menu.includes('canvas.drawPath(rightEdgePath, rimPaint)'));
  assert.match(menu, /White flank highlight removed/);
  // Existing cards must not be reset to identity during rebuilds.
  assert.match(center, /val row = existingById\[item\.id\]\?\.also \{[\s\S]*?Keep existing transforms\/animation state to avoid a visible jump on list rebuild\.[\s\S]*?it\.bind\(item, hub\)/);
});


test('v1.9.52 shows full notification bodies and keeps the deck steady while swiping', () => {
  const policy = readFileSync('android/app/src/main/java/com/oclock/liquidglass/NotificationBodyText.kt', 'utf8');
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  const shade = readFileSync('android/app/src/main/java/com/oclock/liquidglass/NotificationShadeOverlayView.kt', 'utf8');
  const center = readFileSync('android/app/src/main/java/com/oclock/liquidglass/NotificationCenterView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // One shared cap policy instead of a magic number per renderer.
  assert.match(policy, /const val LOCK_SCREEN_LINES = 2/);
  assert.match(policy, /const val SHADE_LINES = 3/);
  assert.match(policy, /const val SHADE_EXPANDED_LINES = 6/);
  assert.match(policy, /const val BANNER_LINES = 4/);
  assert.match(policy, /const val BANNER_PEEK_LINES = 8/);
  // Every cap change invalidates the previous measurement instead of trusting a stale height.
  assert.match(policy, /fun setLines\(view: TextView, lines: Int\): Boolean \{/);
  assert.match(policy, /view\.requestLayout\(\)/);
  // Pull-down peek raises the cap and re-measures the card in the same gesture frame.
  assert.match(banner, /NotificationBodyText\.setLines\(bodyView, NotificationBodyText\.BANNER_PEEK_LINES\)/);
  assert.match(banner, /card\.requestLayout\(\)/);
  // Content bind resets the peek height so one banner can never inherit the previous one.
  assert.match(banner, /private fun bindContent\(item: LockNotification, iconBmp: Bitmap\?, animateSwap: Boolean\) \{[\s\S]*?expanded = false[\s\S]*?NotificationBodyText\.setLines\(bodyView, NotificationBodyText\.BANNER_LINES\)/);
  // The animated exit folds the peeked body back before the next arrival.
  assert.match(banner, /if \(!showing\) \{[\s\S]*?expanded = false[\s\S]*?NotificationBodyText\.setLines\(bodyView, NotificationBodyText\.BANNER_LINES\)/);
  // Shade: resting cap, expanded cap, and a line-aware fallback instead of a flat 68dp box.
  assert.match(shade, /NotificationBodyText\.configure\(this, NotificationBodyText\.SHADE_LINES\)/);
  assert.match(shade, /NotificationBodyText\.setLines\(bodyText, if \(expanded\) \{/);
  assert.match(shade, /NotificationBodyText\.bodyLineHeightPx\(bodyText\)/);
  assert.ok(!shade.includes('68f * dens'));
  // A rebuilt list must never be transformed while its rows are still unmeasured (that flashed
  // an empty deck for a frame).
  assert.match(center, /if \(listCol\.height <= 0\) return/);
  // Swiping the deck down must not drag followers by the front card's height delta.
  assert.match(center, /val firstRow = listCol\.getChildAt\(0\) \?: return/);
  assert.match(center, /val stackTop = firstRow\.top\.toFloat\(\) \+ heightCompOffset/);
  assert.ok(!center.includes('firstRow.bottom.toFloat()'));
  assert.match(center, /\(stackTop \+ dPeek\) - row\.top\.toFloat\(\)/);
  assert.match(center, /\(stackTop \+ destPeek\) - row\.top\.toFloat\(\)/);
});


test('v1.9.53 removes the lock-screen date and weather readout and lets the clock own the top band', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const main = readFileSync(root + 'MainActivity.kt', 'utf8');
  const sheet = readFileSync(root + 'EditorSheetView.kt', 'utf8');
  const state = readFileSync(root + 'AppState.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // The frosted window and the whole date/weather readout are gone from the native lock screen.
  assert.ok(!existsSync(root + 'ToplineGlassPanel.kt'));
  for (const symbol of ['toplineRow', 'toplinePanel', 'dateText', 'wxText', 'fetchWeatherAsync', 'open-meteo',
    'applyToplineColors', 'resolveToplineColor', 'toplineNeedsDarkBackdrop', 'TOPLINE_TINT_LUMINANCE',
    'onToggleWeather', 'weatherTempStr']) {
    assert.ok(!main.includes(symbol), `MainActivity must no longer reference ${symbol}`);
  }
  // The editor loses the weather toggle and the date/weather colour section with no dead leftovers.
  for (const symbol of ['togWeather', 'onToggleWeather', 'dateColorSwatches', 'weatherColorSwatches',
    'refreshToplineColorSwatches', 'buildToplineColorRow', 'ألوان التاريخ والطقس']) {
    assert.ok(!sheet.includes(symbol), `EditorSheetView must no longer reference ${symbol}`);
  }
  assert.ok(!state.includes('dateColor') && !state.includes('weatherColor') && !state.includes('"weather"'));
  // The clock rises into the freed top band while still clearing the 30dp status bar.
  assert.match(main, /val minClockInkTop = safeTopPx \+ \(30f \* dens\)/);
  assert.ok(!main.includes('toplineBand'));
  assert.match(main, /safeTopPx \+ \(\(if \(isShortLandscape\) 20f else 28f\) \+ cfg\.clockY\)/);
  assert.match(main, /val clockNaturalTop = safeTopPx \+ \(\(28f \+ cfg\.clockY\) \* dens\)/);
  assert.match(main, /val stageTop = safeTopPx \+ 30f \* dens/);
  assert.match(main, /val minInkTopPx = safeTopPx \+ 30f \* dens/);
  // The stable update signer lives only on the signer-anchor branch; every other ref uses a disposable key.
  const workflow = readFileSync('.github/workflows/android.yml', 'utf8');
  assert.ok(workflow.includes("github.ref == 'refs/heads/arena/82e52d0e-oclock-liquid-glass'"));
  assert.ok(workflow.includes("github.event.pull_request.base.ref == 'arena/82e52d0e-oclock-liquid-glass'"));
});


test('v1.9.54 gives every lock-screen notification one fixed size above the flashlight and camera shortcuts', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const policy = readFileSync(root + 'NotificationBodyText.kt', 'utf8');
  const center = readFileSync(root + 'NotificationCenterView.kt', 'utf8');
  const main = readFileSync(root + 'MainActivity.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // One deterministic card box shared by the card row and the lock-screen layout.
  assert.match(policy, /fun lockScreenCardHeightPx\(resources: Resources\): Int \{/);
  assert.match(policy, /fun lockScreenStackHeightPx\(resources: Resources, itemCount: Int\): Int \{/);
  assert.match(policy, /fun lockScreenPeekReservePx\(resources: Resources, itemCount: Int\): Int \{/);
  assert.match(policy, /const val LOCK_SCREEN_STACK_CLEARANCE_DP = 4f/);
  // Layout text boxes are pinned: fallback script expansion off, explicit line advance.
  assert.match(policy, /view\.setFallbackLineSpacing\(false\)/);
  assert.match(policy, /view\.setLineSpacing\(\(linePx - natural\)\.toFloat\(\), 1f\)/);
  // Every card is the same fixed height; long content keeps its beginning and ends with an ellipsis.
  assert.match(center, /layoutParams = LinearLayout\.LayoutParams\(LayoutParams\.MATCH_PARENT, fixedCardHeightPx\(\)\)/);
  assert.match(center, /NotificationBodyText\.lockScreenLineBox\(\s*this, NotificationBodyText\.LOCK_SCREEN_BODY_LINE_SP, NotificationBodyText\.LOCK_SCREEN_LINES\s*\)/);
  assert.match(center, /NotificationBodyText\.lockScreenLineBox\(\s*this, NotificationBodyText\.LOCK_SCREEN_TITLE_LINE_SP, 1\s*\)/);
  assert.match(center, /maxLines = NotificationBodyText\.LOCK_SCREEN_LINES\n\s*ellipsize = TextUtils\.TruncateAt\.END/);
  assert.match(center, /return fixedCardHeight\.toFloat\(\)/);
  // The lock-screen layout reserves the real collapsed deck height above the bottom row and can
  // no longer push the stack down over the flashlight/camera buttons.
  assert.match(main, /val stackHeight = NotificationBodyText\.lockScreenStackHeightPx\(resources, visibleNotifCount\)/);
  assert.match(main, /val idealRestingTop = max\(expandedTop, shortcutsTop - stackClearance - stackHeight\)/);
  assert.match(main, /val maxRestingTop = idealRestingTop/);
  assert.ok(!main.includes('desiredListH'));
  assert.ok(!main.includes('minTotalNotifH'));
  assert.ok(!center.includes('(46f + bodyH) * dens'));
  assert.ok(!center.includes('val lineCount = bodyText.layout?.lineCount'));
  assert.ok(!main.includes('74f * dens'));
  assert.match(main, /val notifNeedPx = if \(showNotifs\) NotificationBodyText\.lockScreenStackHeightPx\(resources, items\.size\)\.toFloat\(\) else 0f/);
  // Robolectric contract: fixed box height, pinned line advance, stack reserve.
  const androidTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/NotificationBodyTextTest.kt', 'utf8');
  assert.match(androidTest, /lockScreenCardHeightIsOneFixedBoxForEveryNotification/);
  assert.match(androidTest, /lockScreenLineBoxFixesLineAdvanceAndDropsFontPadding/);
  assert.match(androidTest, /lockScreenStackReservesHeaderCardAndFollowerPeek/);
});

test('v1.9.55 keeps the lock-screen notification card small and compact', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const policy = readFileSync(root + 'NotificationBodyText.kt', 'utf8');
  const center = readFileSync(root + 'NotificationCenterView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const androidTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/NotificationBodyTextTest.kt', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // Compact fixed box: title + 2 body lines, never the old five-line box.
  assert.match(policy, /const val LOCK_SCREEN_LINES = 2\n/);
  assert.ok(!policy.includes('const val LOCK_SCREEN_LINES = 5'));
  // The card row still uses the shared fixed box and the shared line-box lock.
  assert.match(center, /NotificationBodyText\.lockScreenLineBox\(\s*this, NotificationBodyText\.LOCK_SCREEN_BODY_LINE_SP, NotificationBodyText\.LOCK_SCREEN_LINES\s*\)/);
  assert.match(center, /layoutParams = LinearLayout\.LayoutParams\(LayoutParams\.MATCH_PARENT, fixedCardHeightPx\(\)\)/);
  assert.match(center, /maxLines = NotificationBodyText\.LOCK_SCREEN_LINES\n\s*ellipsize = TextUtils\.TruncateAt\.END/);
  // The compact card still drives the stack reservation above the shortcuts.
  assert.match(policy, /fun lockScreenCardHeightPx\(resources: Resources\): Int \{/);
  assert.match(policy, /fun lockScreenStackHeightPx\(resources: Resources, itemCount: Int\): Int \{/);
  // Robolectric contract: the compact card bound.
  assert.match(androidTest, /lockScreenCardStaysCompactLikeTheMusicPlayer/);
  assert.match(androidTest, /fiveLineBox - twoLineBox/);
  assert.match(androidTest, /3 \* lineAdvance/);
});

test('v1.9.56 wires the opt-in system overlay to shared state and gates its windows', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const controller = readFileSync(root + 'OverlayController.kt', 'utf8');
  const host = readFileSync(root + 'OverlayWindowHost.kt', 'utf8');
  const service = readFileSync(root + 'SystemOverlayService.kt', 'utf8');
  const guard = readFileSync(root + 'SystemUiGuardService.kt', 'utf8');
  const runtime = readFileSync(root + 'OverlayRuntimeState.kt', 'utf8');
  const main = readFileSync(root + 'MainActivity.kt', 'utf8');
  const manifest = readFileSync('android/app/src/main/AndroidManifest.xml', 'utf8');
  const accessibility = readFileSync('android/app/src/main/res/xml/system_ui_guard_config.xml', 'utf8');

  // Accessibility is preferred for status-bar coverage; draw-over-apps remains a limited fallback.
  assert.match(host, /TYPE_ACCESSIBILITY_OVERLAY/);
  assert.match(host, /TYPE_APPLICATION_OVERLAY/);
  assert.match(host, /LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES/);
  assert.match(host, /if \(!permissions\.drawOverlays\) return null/);
  assert.match(controller, /setBackgroundColor\(Color\.rgb\(18, 19, 22\)\)/);
  assert.match(controller, /statusBarBandHeightPx\(\)/);
  assert.match(controller, /makeWindowParams\([\s\S]*?touchable = false[\s\S]*?\)/);
  assert.doesNotMatch(controller, /ensureTriggerStripWindow\(\)/);
  assert.match(controller, /fun updateStatusBarWindowLayout\(\)/);
  const statusView = readFileSync(root + 'LiquidGlassViews.kt', 'utf8');
  assert.match(statusView, /TextClock\(context\)/);
  assert.match(statusView, /format24Hour = "HH:mm"/);
  assert.match(manifest, /android:name="\.SystemOverlayService"[\s\S]*?android:foregroundServiceType="specialUse"/);
  assert.match(manifest, /android:permission="android\.permission\.BIND_ACCESSIBILITY_SERVICE"/);
  assert.match(accessibility, /android:canRetrieveWindowContent="false"/);
  assert.ok(!guard.includes('getRootInActiveWindow'));

  // The FGS is permission-gated, owns the controller, and the Activity's lifecycle drives hiding.
  assert.match(service, /if \(!permissions\.accessibilityOverlay && !permissions\.drawOverlays\)/);
  assert.match(service, /overlayController \?: OverlayController\(this\)/);
  assert.match(service, /onAppForegroundChanged\(foreground: Boolean\)/);
  const foreground = controller.match(/fun setAppForeground\(foreground: Boolean\) \{[\s\S]*?\n    \}/)?.[0] ?? '';
  assert.match(foreground, /if \(foreground\)[\s\S]*?closeActivePanelImmediately\(\)/);
  assert.doesNotMatch(foreground, /removeAllWindows\(\)/);
  assert.match(controller, /get\(\) = !destroyed && !foreignWindowSuppressed/);
  assert.doesNotMatch(controller, /if \(appForeground \|\| foreignWindowSuppressed\) return false/);
  assert.match(controller, /interactive && !locked/);

  // Shared wallpaper/config/device state, plus the exact left-control-center/right-notifications gesture.
  assert.match(controller, /OverlayRuntimeState\.lockConfig\(store\)/);
  assert.match(controller, /OverlayRuntimeState\.controlCenterConfig\(store\)/);
  assert.match(controller, /runtimeState = OverlayRuntimeState\.controlBridgeState/);
  assert.match(main, /OverlayRuntimeState\.lockConfig\(store\)/);
  assert.match(runtime, /object MediaControllerPool/);
  assert.match(runtime, /object NotificationHubPool/);
  assert.match(controller, /val dx = event\.getX\(index\) - downLocalX/);
  assert.match(controller, /if \(downX < resources\.displayMetrics\.widthPixels \* 0\.5f\)[\s\S]*?OverlayPanelKind\.CONTROL_CENTER[\s\S]*?OverlayPanelKind\.NOTIFICATIONS/);
  assert.match(controller, /Intent\.ACTION_CONFIGURATION_CHANGED -> onConfigurationChanged\(\)/);
  assert.match(controller, /fun release\(\) \{[\s\S]*?velocityTracker\.recycle\(\)/);
});

test('v1.9.61 centers OClock status bar in the physical screen status band', () => {
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const guard = readFileSync('android/app/src/main/java/com/oclock/liquidglass/SystemUiGuardService.kt', 'utf8');
  const policy = readFileSync('android/app/src/main/java/com/oclock/liquidglass/SystemUiWindowPolicy.kt', 'utf8');
  const config = readFileSync('android/app/src/main/res/xml/system_ui_guard_config.xml', 'utf8');
  assert.ok(main.includes('hasWindowFocus()) applyImmersiveMode()'));
  assert.ok(main.includes('positionLauncherStatusBarAtScreenTop()'));
  assert.ok(main.includes('syncLauncherStatusBarVisibility(insets)'));
  assert.ok(main.includes('insets?.isVisible(WindowInsetsCompat.Type.statusBars()) == true'));
  assert.ok(main.includes('SystemOverlayService.isRunning || nativeBarVisible'));
  assert.ok(main.includes('SystemOverlayService.isRunning) View.GONE'));
  assert.ok(main.includes('val desiredTop = -parentLocation[1] + (2f * resources.displayMetrics.density).roundToInt()'));
  assert.ok(main.includes('(24f * dens).roundToInt(), Gravity.TOP'));
  assert.ok(main.includes('}, 1600L)'));
  assert.ok(guard.includes('AccessibilityEvent.TYPE_WINDOWS_CHANGED'));
  assert.ok(config.includes('typeWindowStateChanged|typeWindowsChanged'));
  assert.ok(policy.includes('cls.contains("controlcenter")'));
  assert.ok(policy.includes('cls.contains("panelview")'));
});

test('v1.9.61 integrates Spotlight arithmetic, system overlays and native Recents', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const home = readFileSync(root + 'LauncherHomeView.kt', 'utf8');
  const calculator = readFileSync(root + 'SearchCalculator.kt', 'utf8');
  const calculatorTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/SearchCalculatorTest.kt', 'utf8');
  const recents = readFileSync(root + 'HomeRecentsGesture.kt', 'utf8');
  const recentsTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomeRecentsGestureTest.kt', 'utf8');
  const policy = readFileSync(root + 'SystemUiWindowPolicy.kt', 'utf8');
  const policyTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/SystemUiWindowPolicyTest.kt', 'utf8');
  const guard = readFileSync(root + 'SystemUiGuardService.kt', 'utf8');
  const service = readFileSync(root + 'SystemOverlayService.kt', 'utf8');
  const overlay = readFileSync(root + 'OverlayController.kt', 'utf8');
  const updateNotes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  assert.ok(home.includes('SearchCalculator.evaluate(query)'));
  assert.ok(home.includes('tag = "searchCalculatorResult"'));
  assert.ok(home.includes('calculatorValue.text = calculation.result'));
  assert.ok(calculator.includes('MAX_EXPRESSION_LENGTH = 64'));
  assert.ok(calculator.includes("normalized.indexOf('=')"));
  assert.match(calculatorTest, /evaluatesArithmeticWithPrecedenceAndParentheses/);
  assert.match(calculatorTest, /acceptsArabicDigitsCommonOperatorsAndTypedEquation/);
  assert.match(calculatorTest, /ignoresPlainTextMalformedExpressionsAndDivisionByZero/);

  assert.ok(home.includes('private val recentsGesture = HomeRecentsGesture'));
  assert.ok(home.includes('SystemUiGuardService.isConnected'));
  assert.ok(home.includes('SystemUiGuardService.showRecentApps()'));
  assert.ok(recents.includes('minimumTravelPx'));
  assert.match(recentsTest, /upwardSwipeOpensNativeRecentsButShortOrSidewaysMovesDoNot/);
  assert.ok(guard.includes('AccessibilityService.GLOBAL_ACTION_RECENTS'));

  assert.ok(policy.includes('fun shouldSuppressOverlay('));
  assert.ok(policy.includes('fun panelForSystemUiWindow('));
  assert.ok(!guard.includes('event.isFullScreen'));
  assert.ok(guard.includes('SystemUiWindowPolicy.shouldSuppressOverlay'));
  assert.ok(guard.includes('SystemOverlayService.onSystemPanelRequested(panel)'));
  assert.ok(service.includes('fun onSystemPanelRequested(kind: OverlayPanelKind)'));
  assert.ok(overlay.includes('fun showPanelFromSystemUi(kind: OverlayPanelKind)'));
  assert.match(policyTest, /ordinaryFullscreenAppsDoNotHideOClockOverlays/);
  assert.match(policyTest, /settingsKeyguardAndNativeOverviewRemainSystemOwned/);
  assert.match(updateNotes, /^### 1\.9\.67/m);
  assert.ok(updateNotes.includes("`5+5` immediately displays `10`"));
  assert.ok(updateNotes.includes("Android's native Recents"));
});


test('foreign-app volume overlay and notification banner use flat dark material and panel requests are not visibility-gated', () => {
  const controller = readFileSync('android/app/src/main/java/com/oclock/liquidglass/OverlayController.kt', 'utf8');
  const service = readFileSync('android/app/src/main/java/com/oclock/liquidglass/SystemOverlayService.kt', 'utf8');
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  assert.ok(controller.includes('android.media.VOLUME_CHANGED_ACTION'));
  assert.ok(controller.includes('if (appForeground || destroyed'));
  assert.ok(controller.includes('ensureVolumeWindow()'));
  assert.ok(controller.includes('FLAG_BLUR_BEHIND'));
  assert.ok(service.includes('service.overlayController?.showPanelFromSystemUi(kind)'));
  assert.ok(!service.includes('if (service.hasVisibleOverlayWindows())'));
  assert.ok(!banner.includes('WindowManager.LayoutParams.FLAG_BLUR_BEHIND'));
  assert.ok(banner.includes('const val NOTIFICATION_FLAT_DARK_MATERIAL = true'));
});

test('v1.9.66 pins white status glyphs and exposes live app content through overlay panels', () => {
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const views = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LiquidGlassViews.kt', 'utf8');
  const controller = readFileSync('android/app/src/main/java/com/oclock/liquidglass/OverlayController.kt', 'utf8');
  const shade = readFileSync('android/app/src/main/java/com/oclock/liquidglass/NotificationShadeOverlayView.kt', 'utf8');
  const control = readFileSync('android/app/src/main/java/com/oclock/liquidglass/ControlCenterOverlayView.kt', 'utf8');
  assert.ok(views.includes('fun setForceWhiteInk(force: Boolean)'));
  assert.ok(views.includes('if (forceWhiteInk) Color.WHITE else ink'));
  assert.ok(main.includes('setForceWhiteInk(true)'));
  assert.ok(main.includes('phoneShell.addOnLayoutChangeListener'));
  assert.ok(main.includes('isAppearanceLightStatusBars=false'));
  assert.ok(controller.includes('status.applyTheme(Color.WHITE, lockConfig.dnd)'));
  assert.ok(controller.includes('blurBehindRadius = dp(36f)'));
  assert.ok(controller.includes('setLiveAppBackdrop(!appForeground)'));
  // v1.9.100: before that, the panels dropped the wallpaper over another app and relied on the
  // platform's blur, which most OEM builds ignore — the user then saw the raw app between cards.
  assert.ok(shade.includes('backdrop.blurredBitmap ?: backdrop.wallBitmap'));
  assert.ok(control.includes('backdrop.blurredBitmap ?: backdrop.wallBitmap'));
});

test('v1.9.83: flat dark iOS material for the over-app capsule and top banner, lighter surfaces', () => {
  const root = 'android/app/src/main/';
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const manifest = readFileSync(root + 'AndroidManifest.xml', 'utf8');
  const accessibility = readFileSync(root + 'res/xml/system_ui_guard_config.xml', 'utf8');
  const policy = readFileSync(root + 'java/com/oclock/liquidglass/VolumeKeyCapturePolicy.kt', 'utf8');
  const service = readFileSync(root + 'java/com/oclock/liquidglass/SystemUiGuardService.kt', 'utf8');
  const controller = readFileSync(root + 'java/com/oclock/liquidglass/OverlayController.kt', 'utf8');
  const capsule = readFileSync(root + 'java/com/oclock/liquidglass/VolumeCapsuleView.kt', 'utf8');
  const setup = readFileSync(root + 'java/com/oclock/liquidglass/OverlayPermissionSetupView.kt', 'utf8');
  const host = readFileSync(root + 'java/com/oclock/liquidglass/OverlayWindowHost.kt', 'utf8');
  const policyTests = readFileSync('android/app/src/test/java/com/oclock/liquidglass/VolumeKeyCapturePolicyTest.kt', 'utf8');
  const statusbar = readFileSync(root + 'java/com/oclock/liquidglass/LiquidGlassViews.kt', 'utf8');
  const networkPolicy = readFileSync(root + 'java/com/oclock/liquidglass/StatusBarNetworkPolicy.kt', 'utf8');
  const mainActivity = readFileSync(root + 'java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const overlay = readFileSync(root + 'java/com/oclock/liquidglass/OverlayController.kt', 'utf8');
  const networkTests = readFileSync('android/app/src/test/java/com/oclock/liquidglass/StatusBarNetworkPolicyTest.kt', 'utf8');
  const frostPolicy = readFileSync(root + 'java/com/oclock/liquidglass/FrostedGlassFallback.kt', 'utf8');
  const frostTests = readFileSync('android/app/src/test/java/com/oclock/liquidglass/FrostedGlassFallbackTest.kt', 'utf8');
  const banner = readFileSync(root + 'java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');

  assert.match(gradle, /versionName '1\.9\.100'/);
  assert.ok(manifest.includes('android.permission.BIND_ACCESSIBILITY_SERVICE'));
  assert.ok(manifest.includes('android.permission.MODIFY_AUDIO_SETTINGS'));
  assert.ok(accessibility.includes('android:canRequestFilterKeyEvents="true"'));
  assert.ok(accessibility.includes('flagRequestFilterKeyEvents'));
  assert.ok(policy.includes('.getBoolean(KEY_ENABLED, false)'));
  assert.ok(policy.includes('AudioManager.MODE_IN_COMMUNICATION'));
  assert.ok(policy.includes('AudioManager.STREAM_VOICE_CALL'));
  assert.ok(policy.includes('AudioManager.STREAM_MUSIC'));
  assert.ok(policy.includes('AudioManager.STREAM_RING'));
  assert.ok(service.includes('capturedVolumeKeys'));
  assert.ok(service.includes('VolumeKeyCapturePolicy.isEnabled(this)'));
  assert.ok(controller.includes('audio.adjustStreamVolume(stream, direction, 0)'));
  assert.ok(!controller.includes('FLAG_SHOW_UI'));
  assert.ok(!controller.includes('SystemBlurBackdrop'));
  assert.ok(!controller.includes('CAPSULE_BLUR_BEHIND_RADIUS_DP'));
  assert.ok(!controller.includes('fallbackBackdrop'));
  assert.ok(!controller.includes('captureBackdropActive'));
  assert.ok(!capsule.includes('resolveOverAppTier'));
  assert.ok(!capsule.includes('fallbackGlassHelper'));
  assert.ok(!capsule.includes('drawSyntheticFrost'));
  assert.ok(!capsule.includes('Color.argb(20, 255, 255, 255)'), 'over-app capsule must not fall back to the near-transparent empty tint');
  assert.ok(host.includes('WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY'));
  assert.ok(setup.includes('متوقف افتراضياً'));
  assert.ok(setup.includes('زر التشغيل + خفض الصوت'));
  assert.ok(policyTests.includes('callsAndVoipUseVoiceCallStream'));
  assert.ok(statusbar.includes('fun updatePowerSave(enabled: Boolean)'));
  assert.ok(statusbar.includes('fun setOnNetworkTrigger('));
  assert.ok(statusbar.includes('batFill.animate().scaleX(fillTarget)'));
  assert.ok(networkPolicy.includes('NET_CAPABILITY_VALIDATED'));
  assert.ok(networkPolicy.includes('cellularSignalLevel(caps)'));
  assert.ok(mainActivity.includes('PowerManager.ACTION_POWER_SAVE_MODE_CHANGED'));
  assert.ok(overlay.includes('StatusBarNetworkPolicy.read(context)'));
  assert.ok(overlay.includes('addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)'));
  assert.ok(networkTests.includes('wifiSignalLevelsAreBoundedAndMonotonic'));
  // v1.9.83: flat dark iOS material (#212223 + white inner shadow), no glass sampling or OS blur on banner/capsule.
  assert.ok(frostPolicy.includes('enum class SourceTier { SYSTEM_BLUR, LIVE_CAPTURE, WALLPAPER_FROST, SYNTHETIC_FROST }'));
  assert.ok(frostPolicy.includes('const val CAPSULE_BLUR_BEHIND_RADIUS_DP = 24f'));
  assert.ok(frostPolicy.includes('fun capsuleFrostTint(isLightWall: Boolean, sampledGlass: Boolean)'));
  assert.ok(frostPolicy.includes('fun bannerSyntheticLightFill()'));
  assert.ok(frostPolicy.includes('fun LiquidGlassShaders.BackdropState.hasUsableGlassSource()'));
  assert.ok(frostTests.includes('syntheticCapsuleTintIsNeverNearTransparent'));
  assert.ok(frostTests.includes('liveCaptureAlwaysWinsOverFrostFallbacks'));
  assert.ok(banner.includes('frostFallbackBackdrop = OverlayRuntimeState.backdrop'));
  assert.ok(banner.includes('private val frostFallbackBackdrop: LiquidGlassShaders.BackdropState? = null'));
  assert.ok(banner.includes('FrostedGlassFallback.BANNER_FALLBACK_ALPHA'));
  assert.ok(banner.includes('FrostedGlassFallback.bannerSyntheticLightFill()'));
  assert.ok(banner.includes('it.useLockScreenGlass = (backdrop != null)'), 'frost fallback must not enable lock-screen glass mode over other apps');
  // v1.9.83: flat dark iOS material on banner + capsule; no glass sampling, no OS blur passes.
  assert.ok(frostPolicy.includes('val FLAT_SURFACE_COLOR: Int = 0xFF212223.toInt()'));
  assert.ok(controller.includes('showVolumeWindow'));
  assert.ok(controller.includes('Theme_Translucent_NoTitleBar'));
  assert.ok(!controller.includes('BlurWindowBackground'));
  assert.ok(!controller.includes('onGlassRectChanged'));
  assert.ok(capsule.includes('private fun drawFlatMaterial('));
  assert.ok(capsule.includes('FrostedGlassFallback.FLAT_SURFACE_COLOR'));
  assert.ok(!capsule.includes('drawSystemBlurScrim'));
  assert.ok(!capsule.includes('SourceTier.SYSTEM_BLUR'));
  assert.ok(banner.includes('const val NOTIFICATION_FLAT_DARK_MATERIAL = true'));
  assert.ok(banner.includes('private val flatDarkMaterial = IosNotificationBannerPolicy.NOTIFICATION_FLAT_DARK_MATERIAL'));
  assert.ok(banner.includes('flatDarkStops'));
  assert.ok(banner.includes('val effLight = if (IosNotificationBannerPolicy.NOTIFICATION_FLAT_DARK_MATERIAL) false else light'));
  assert.ok(banner.includes('attachedDialog'));
  assert.ok(!banner.includes('bannerSystemBlurLightFill()'));
  assert.ok(!banner.includes('visualRectInParent'));
  assert.ok(!banner.includes('BANNER_BLUR_BEHIND_RADIUS_DP'));
  assert.ok(frostTests.includes('systemBlurWinsOverCaptureAndFrostTiers'));
  assert.ok(frostTests.includes('backgroundBlurRadiiFollowAospFrostGuidance'));
});

test('v1.9.83 capsule thin directional inner shadow adapts smoothly with volume level', () => {
  const capsule = readFileSync('android/app/src/main/java/com/oclock/liquidglass/VolumeCapsuleView.kt', 'utf8');
  assert.ok(capsule.includes('private fun drawInnerShadow('));
  assert.ok(capsule.includes('lerpArgb(Color.WHITE, FrostedGlassFallback.FLAT_SURFACE_COLOR, lvl)'));
  assert.ok(capsule.includes('drawInnerShadow(canvas, pillLeft, pillTop, pillRight, pillBot, curR)'));
  assert.ok(capsule.includes('HomeInnerLight.drawWithShader('));
  assert.ok(capsule.includes('HomeInnerLight.bitmap(w, h, radius, dens)'));
  assert.ok(capsule.includes('HomeInnerLight.createGpuShader()'));
  assert.ok(!capsule.includes('rimPaint.strokeWidth = 4.2f'), 'v1.9.83: hand-rolled rim bands are gone');
  assert.ok(!capsule.includes('flatSheenGradient'), 'v1.9.83: the v1.9.75 top sheen must be gone');
  assert.ok(capsule.includes('drawFlatMaterial(canvas, pillLeft, pillTop, pillRight, pillBot, curR)'));
});

test('v1.9.83 capsule inner shadow uses the exact HomeInnerLight thickness of the other shapes', () => {
  const capsule = readFileSync('android/app/src/main/java/com/oclock/liquidglass/VolumeCapsuleView.kt', 'utf8');
  assert.ok(capsule.includes('HomeInnerLight.drawWithShader('));
  assert.ok(capsule.includes('HomeInnerLight.bitmap(w, h, radius, dens)'));
  assert.ok(capsule.includes('innerLightShader as? android.graphics.RuntimeShader'));
  assert.ok(!capsule.includes('rimPaint.strokeWidth'), 'v1.9.83: no stroke bands — HomeInnerLight profile only');
  assert.ok(!capsule.includes('val softInset'), 'v1.9.83: hand-rolled rim insets are gone');
  assert.ok(!capsule.includes('canvas.clipPath(rimPath)'), 'v1.9.83: the pill-clipped rim construction is gone');
});

test('v1.9.83 banner shadow is steady through animations (no dark square, no inner-shadow switch)', () => {
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  assert.ok(banner.includes('const val FLAT_ELEVATION_DP = 3.5f'));
  assert.ok(banner.includes('if (elevation != flatElev) elevation = flatElev'));
  assert.ok(banner.includes('flatDarkMaterial -> 0.4f'));
  assert.ok(banner.includes('HomeInnerLight.drawWithShader('));
  assert.ok(banner.includes('HomeInnerLight.bitmap(innerW, innerH, rPhys, d)'));
  assert.ok(banner.includes('canvas.scale(1f / sx, 1f / sy)'));
  assert.ok(!banner.includes('rimPaint.strokeWidth = 4.2f'), 'v1.9.83: hand-rolled rim bands are gone');
  assert.ok(!banner.includes('val innerBmp = if (!flatDarkMaterial && settled)'), 'v1.9.83: no settled-only switch');
});

test('v1.9.83 banner is plain solid #212223 (no sheen, no per-frame gradients) and Spotlight is prebuilt at idle', () => {
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  assert.ok(banner.includes('fillPaint.color = FrostedGlassFallback.FLAT_SURFACE_COLOR'));
  assert.ok(banner.includes('} else if (isLightGlass) {'));
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  assert.ok(home.includes('private fun buildSpotlightOverlay(): SpotlightSheetHolder'));
  assert.ok(home.includes('val holder = cachedSpotlight ?: buildSpotlightOverlay()'));
  assert.ok(home.includes('private val warmSpotlightTask = Runnable {'));
  assert.ok(home.includes('scheduleSpotlightWarmup()'));
  assert.ok(home.includes('val holder = buildSpotlightOverlay()'));
  assert.ok(home.includes('ov.measure('));
});

test('v1.9.83 perf recording is process-wide and continues while away; dialog windows clear their background', () => {
  const perf = readFileSync('android/app/src/main/java/com/oclock/liquidglass/PerfMonitor.kt', 'utf8');
  assert.ok(perf.includes('fun shared(context: Context): PerfMonitor'));
  assert.ok(perf.includes('(visible || recordingSession)'));
  assert.ok(perf.includes('"overlay_banner"'));
  assert.ok(perf.includes('"overlay_capsule"'));
  assert.ok(perf.includes('"away_other_app"'));
  assert.ok(perf.includes('put("cause", cause)'));
  assert.ok(perf.includes('"unattributed_gap"'));
  assert.ok(perf.includes('put("away", !visible)'));
  assert.ok(perf.includes('"app_background"'));
  assert.ok(perf.includes('setOverlayCapsuleVisible(visible: Boolean)'));
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  assert.ok(main.includes('perf = PerfMonitor.shared(this)'));
  assert.ok(!main.includes('perf.shutdown()'));
  const overlay = readFileSync('android/app/src/main/java/com/oclock/liquidglass/OverlayController.kt', 'utf8');
  assert.ok(overlay.includes('PerfMonitor.shared(context)'));
  assert.ok(!overlay.includes('perf.shutdown()'));
  assert.ok(overlay.includes('win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))'));
  assert.ok(overlay.includes('perf.setOverlayCapsuleVisible(true)'));
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  assert.ok(banner.includes('win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))'));
  assert.ok(banner.includes('perf = PerfMonitor.shared(appCtx)'));
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  assert.ok(home.includes('startRecordingSession(source = "all"'));
});

test('v1.9.83 banner adapts width on resize/landscape and badge sits on top; folder blur capture is cached and prebuilt', () => {
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  assert.ok(banner.includes('screenWidthPx / density > 480f'));
  assert.ok(banner.includes('(screenWidthPx * 0.66f).roundToInt()'));
  assert.ok(banner.includes('override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int)'));
  assert.ok(banner.includes('elevation = 1f * d'), 'count badge must render on top of the app icon');
  assert.ok(!banner.includes('elevation = 1.5f * d'), 'icon elevation put the icon above the badge');
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  assert.ok(home.includes('folderBlurCacheKey'));
  assert.ok(home.includes('cachedAppSpriteIfReady()'));
  assert.ok(home.includes('private val warmBlurBackdropTask = Runnable {'));
  assert.ok(home.includes('captureFolderBlurBackdrop(null)?.recycle()'));
  assert.ok(home.includes('home.blurBackdropWall'));
  assert.ok(home.includes('home.blurBackdropPages'));
  const perf = readFileSync('android/app/src/main/java/com/oclock/liquidglass/PerfMonitor.kt', 'utf8');
  assert.ok(perf.includes('"away_system_gap"'));
});

test('v1.9.84 clock-corner bloom animation restored on the corrected slot; immersive watch mode retained', () => {
  const banner = readFileSync('android/app/src/main/java/com/oclock/liquidglass/IosNotificationBanner.kt', 'utf8');
  // Entrance/exit: the beloved iOS 27 clock-corner bloom is back (user-requested).
  assert.ok(banner.includes('const val ORIGIN_SCALE_X = 0.11f') && banner.includes('const val ORIGIN_SCALE_Y = 0.15f'), 'miniature origin scales restored');
  assert.ok(banner.includes('card.scaleX = ORIGIN_SCALE_X') && banner.includes('card.scaleY = ORIGIN_SCALE_Y'), 'entrance starts as the miniature pill');
  assert.ok(banner.includes('card.translationY = -dp(16f).toFloat()'), 'miniature tucks -16dp under the status bar');
  assert.ok(banner.includes('launchSpring(card, DynamicAnimation.TRANSLATION_Y, 0f, 430f, 0.68f'), 'entrance vertical drop spring restored');
  assert.ok(banner.includes('launchSpring(card, DynamicAnimation.SCALE_X, 1f, 225f, 0.70f'), 'entrance horizontal unroll spring restored');
  assert.ok(banner.includes('card.pivotX = computeClockPivotX(pivotW)'), 'pivot back at the status-bar clock corner');
  assert.ok(banner.includes('launchSpring(card, DynamicAnimation.SCALE_X, ORIGIN_SCALE_X, 390f, 0.90f)'), 'exit collapses back into the miniature pill');
  assert.ok(!banner.includes('ENTER_SCALE') && !banner.includes('tuckedTranslationY'), 'v1.9.83 slide remnants removed');
  // Corrected resting slot retained: >=24dp top margin leaves room for the -16dp tuck.
  assert.ok(banner.includes('val desired = max(topInsetPx + dp(6f), dp(24f))'), 'resting slot below the status bar unchanged');
  // Watch mode: no pop over immersive fullscreen; retry, then shade only.
  assert.ok(banner.includes('internal fun isForegroundImmersive(context: Context): Boolean'), 'immersive detector exists');
  assert.ok(banner.includes("ins.isVisible(WindowInsets.Type.statusBars())") && banner.includes("ins.isVisible(WindowInsets.Type.navigationBars())"), 'both bars hidden = watch mode');
  assert.ok(banner.includes('scheduleImmersiveRetry(appCtx, item, iconBmp)'), 'suppressed arrivals retry after watch mode');
  assert.ok(banner.includes('if (isForegroundImmersive(appCtx)) {'), 'show() suppressed while immersive');
  // Rotating into fullscreen dismisses a showing overlay banner.
  assert.ok(banner.includes('if (overlayHost && showing) {') && banner.includes('isForegroundImmersive(context)'), 'resize rechecks watch mode for the showing banner');
  assert.ok(banner.includes('view.overlayHost = true'), 'only the over-app host gets watch-mode handling');
  // Unchanged material contract.
  assert.ok(banner.includes('FLAT_SURFACE_COLOR'), 'flat solid material untouched');
});

test('v1.9.87 status band steps aside in immersive watch mode; volume capsule placed from live bounds', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const controller = readFileSync(root + 'OverlayController.kt', 'utf8');
  const policy = readFileSync(root + 'StatusBarWatchPolicy.kt', 'utf8');
  const policyTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/StatusBarWatchPolicyTest.kt', 'utf8');
  const placement = readFileSync(root + 'VolumeCapsulePlacement.kt', 'utf8');
  const placementTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/VolumeCapsulePlacementTest.kt', 'utf8');
  const capsule = readFileSync(root + 'VolumeCapsuleView.kt', 'utf8');
  const updateNotes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // --- status band leaves the picture, then animates back ---
  assert.ok(policy.includes('const val HIDE_MS = 220L'), 'conceal stays in the close family');
  assert.ok(policy.includes('const val SHOW_MS = 260L'), 'reveal stays in the open family');
  assert.ok(policy.includes('fun shouldConceal('), 'single concealment rule');
  assert.ok(controller.includes('private val watchEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)'), 'band uses the shared iOS ease');
  assert.ok(controller.includes('private fun evaluateWatchMode(force: Boolean = false)'), 'one evaluator for insets + sampler');
  assert.ok(controller.includes('StatusBarWatchPolicy.concealLiftPx(statusBarBandHeightPx())'), 'conceal is a full upward glide');
  assert.ok(controller.includes('ViewCompat.setOnApplyWindowInsetsListener(status)'), 'inset callbacks are the fast path');
  assert.ok(controller.includes('applyWatchStatusBar(watchConcealed, animate = false)'), 'no flash when the window is re-added');
  assert.match(policyTest, /concealsOnlyOverAnotherApp/);

  // --- volume capsule: live bounds instead of portrait metrics ---
  assert.ok(placement.includes('fun windowY('), 'placement is a pure, testable function');
  assert.ok(controller.includes('VolumeCapsulePlacement.windowY('), 'controller uses the live-bounds placement');
  assert.ok(!controller.includes('displayMetrics.heightPixels * 0.45f'), 'portrait-only capsule offset removed');
  assert.ok(controller.includes('currentWindowMetrics?.bounds'), 'live oriented display bounds');
  assert.ok(controller.includes('fun updateVolumeWindowLayout()'), 'rotation re-places an attached capsule');
  assert.ok(controller.includes('updateVolumeWindowLayout()'), 'configuration change calls the re-placement');
  assert.ok(capsule.includes('val fitH = (height - edgePad * 2f).coerceAtLeast(48f * dens)'), 'pill height capped to the window');
  assert.ok(capsule.includes('if (pillBot > bottomEdge)'), 'pill shifted back inside instead of being cut');
  assert.match(placementTest, /landscapeNeverPushesTheWindowBelowTheScreen/);
  assert.match(placementTest, /theOldPortraitMathWouldHaveClippedExactlyAsReported/);

  assert.match(updateNotes, /^### 1\.9\.87/m);
  assert.ok(updateNotes.includes('thin 14 dp touch strip'));
});

test('v1.9.88 status band mirrors the system status bar; top pull over any app opens OClock panels', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const controller = readFileSync(root + 'OverlayController.kt', 'utf8');
  const policy = readFileSync(root + 'StatusBarWatchPolicy.kt', 'utf8');
  const policyTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/StatusBarWatchPolicyTest.kt', 'utf8');
  const updateNotes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // --- one truth: the system status bar ---
  assert.ok(policy.includes('statusBarVisible: Boolean,'), 'concealment is driven by the system status bar');
  assert.ok(policy.includes('): Boolean = !statusBarVisible && !appForeground && !locked && interactive && !suppressed'), 'single concealment rule');
  assert.ok(policy.includes('const val HIDE_MS = 220L') && policy.includes('const val SHOW_MS = 260L'), 'same iOS durations');
  assert.ok(policy.includes('fun holdUntil('), 'the post-pull hold is a reveal deadline (v1.9.100)');
  assert.ok(!policy.includes('fun isWatchMode('), 'no "both bars hidden" gate any more');
  assert.ok(controller.includes('private fun systemStatusBarVisible(): Boolean'), 'dedicated system-status-bar probe');
  assert.ok(controller.includes('ViewCompat.getRootWindowInsets(view)'), 'probe reads the band\'s own insets');
  assert.ok(controller.includes('insets.isVisible(WindowInsetsCompat.Type.statusBars())'), 'status bar visibility, not both bars');
  assert.ok(controller.includes('evaluateWatchMode()\n        scheduleWatchSample(StatusBarWatchPolicy.DEBOUNCE_MS)'), 'every inset dispatch re-evaluates');
  assert.ok(!controller.includes('watchModeActive'), 'stale watch-mode flag removed');
  assert.ok(controller.includes('private fun revealStatusBarBriefly()'), 'a top pull can ask for the band (v1.9.100)');
  assert.ok(controller.includes('applyWatchStatusBar(watchConcealed, animate = false)'), 'no flash on window re-add');

  // --- top pull over any app opens OClock's panel ---
  assert.ok(policy.includes('const val MIN_GESTURE_STRIP_DP = 14f') && policy.includes('fun gestureStripHeightPx('), 'strip geometry is pure and tested');
  assert.ok(controller.includes('private fun updateGestureStrip()'), 'strip lifecycle follows band + foreground');
  assert.ok(controller.includes('val shouldAttach = !appForeground && !foreignWindowSuppressed'), 'strip attached for the whole over-app session (v1.9.100)');
  assert.ok(controller.includes('title = "OClockGestureStrip"'), 'named window for diagnostics');
  assert.ok(!controller.includes('OClockWatchStrip'), 'old video-only strip removed');
  assert.ok(controller.includes('StatusBarWatchPolicy.gestureStripHeightPx('), 'strip covers the whole band so SystemUI cannot win the drag');
  assert.ok(!controller.includes('if (watchModeActive) {\n            revealStatusBarBriefly()'), 'panel requests are no longer swallowed');
  assert.match(policyTest, /anyHardwareSourceHidingTheStatusBarConcealsTheBand/);
  assert.match(policyTest, /gestureStripCoversTheWholeBandSoSystemUiNeverWinsTheDrag/);

  assert.match(updateNotes, /^### 1\.9\.88/m);
  assert.ok(updateNotes.includes('the band’s own window insets') || updateNotes.includes("the band's own window insets"));
});

test('v1.9.89 the band stays over every app and a top pull reaches OClock\'s panel from the real top edge', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const controller = readFileSync(root + 'OverlayController.kt', 'utf8');
  const policy = readFileSync(root + 'StatusBarWatchPolicy.kt', 'utf8');
  const updateNotes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // Insets may only prove visibility: hiding needs the trusted immersive probe.
  assert.ok(controller.includes('if (insets != null && insets.isVisible(WindowInsetsCompat.Type.statusBars())) return true'), 'insets can only reveal the band');
  assert.ok(controller.includes('return !IosNotificationBannerOverlay.isForegroundImmersive(context)'), 'only a genuinely immersive app may conceal it');
  assert.ok(controller.includes('val legacy = runCatching { view?.rootWindowInsets }.getOrNull()\n            if (legacy != null && legacy.systemWindowInsetTop > 0) return true'), 'Android 8-10 can also only prove visibility');
  assert.ok(!controller.includes('if (insets != null) return insets.isVisible'), 'v1.9.88 blind hide removed');
  assert.ok(policy.includes('): Boolean = !statusBarVisible && !appForeground && !locked && interactive && !suppressed'), 'single concealment rule kept');

  // Gesture strip spans band + the real status bar so SystemUI never wins the drag.
  assert.ok(controller.includes('val bandOffset = if (backend?.isAccessibility != true) systemStatusBarHeightPx() else 0'), 'band offset measured');
  assert.ok(controller.includes('statusBarBandHeightPx() + bandOffset'), 'strip covers band + status bar');
  assert.ok(controller.includes('            y = 0\n            title = "OClockGestureStrip"'), 'strip starts at the very top edge');
  assert.ok(controller.includes('val shouldAttach = !appForeground && !foreignWindowSuppressed'), 'strip follows the over-app session');

  // Consequences of the fix, i.e. nothing may gate panels on the band state again.
  assert.ok(!controller.includes('watchModeActive'), 'no stale flag');
  assert.ok(controller.includes('if (watchConcealed) {\n            revealStatusBarBriefly()'), 'over a video the first pull asks for the band');

  assert.match(updateNotes, /^### 1\.9\.89/m);
  assert.ok(updateNotes.includes('drawn **below** the real status bar'));
});

test('v1.9.90 top pull opens OClock panels (drag detected in onTouchEvent) and reveals the band over video', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const controller = readFileSync(root + 'OverlayController.kt', 'utf8');
  const policy = readFileSync(root + 'StatusBarWatchPolicy.kt', 'utf8');
  const policyTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/StatusBarWatchPolicyTest.kt', 'utf8');
  const updateNotes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // The childless strip only ever receives onTouchEvent: detection must live there.
  assert.ok(!controller.includes('override fun onInterceptTouchEvent'), 'intercept-based detection removed');
  assert.ok(controller.includes('private fun maybeStartGesture(event: MotionEvent): Boolean'), 'drag detection in onTouchEvent');
  assert.ok(controller.includes('private fun progressFor(event: MotionEvent): Float'), 'drag progress helper');
  assert.ok(controller.includes('private fun finishGesture(event: MotionEvent, cancelled: Boolean)'), 'release/settle helper');
  assert.ok(controller.includes('if (onSwipeStart(panel, progressFor(event)))'), 'the pull actually starts an OClock panel');
  assert.ok(controller.includes('forwardingTouches = bandInteractive'), 'taps on a hidden band are still not forwarded');

  // The strip lives for the whole over-app session and resizes with the band.
  assert.ok(controller.includes('val shouldAttach = !appForeground && !foreignWindowSuppressed'), 'attached over every app');
  assert.ok(controller.includes('if (watchConcealed) return StatusBarWatchPolicy.gestureStripHeightPx(0, density)'), 'thin edge target while the band is hidden');
  assert.ok(controller.includes('statusBarBandHeightPx() + bandOffset'), 'full target while the band is shown');

  // Over a video the first pull asks for the band, then hides itself.
  assert.ok(controller.includes('private fun revealStatusBarBriefly()'), 'band can be revealed on demand');
  assert.ok(controller.includes('val statusBarVisible = systemStatusBarVisible() || holding'), 'reveal sources are OR-ed, never vetoed');
  assert.ok(controller.includes('mainHandler.postDelayed(watchHoldTask, StatusBarWatchPolicy.TRANSIENT_HOLD_MS)'), 'hold lasts a few seconds');
  assert.ok(controller.includes('val stripInsets = triggerStrip?.let'), 'strip insets are a third reveal source');
  assert.ok(policy.includes('const val TRANSIENT_HOLD_MS = 2_600L') && policy.includes('fun holdActive('), 'hold contract lives in the policy');
  assert.match(policyTest, /onePullRevealsForAFewSecondsThenExpires/);

  assert.match(updateNotes, /^### 1\.9\.100/m);
  assert.ok(updateNotes.includes('childless') || updateNotes.includes('onInterceptTouchEvent'));
});

test('v1.9.91 paints a real layer over apps, replaces unknown SystemUI panels and scales the layout in landscape', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const policy = readFileSync(root + 'OverlayBackdropPolicy.kt', 'utf8');
  const policyTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/OverlayBackdropPolicyTest.kt', 'utf8');
  const shade = readFileSync(root + 'NotificationShadeOverlayView.kt', 'utf8');
  const cc = readFileSync(root + 'ControlCenterOverlayView.kt', 'utf8');
  const windowPolicy = readFileSync(root + 'SystemUiWindowPolicy.kt', 'utf8');
  const guard = readFileSync(root + 'SystemUiGuardService.kt', 'utf8');
  const updateNotes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // ── the layer behind the notifications ────────────────────────────────────
  // The reported failure: a 32/34 alpha tint that let the raw app/video show through.
  assert.ok(!shade.includes('if (liveAppBackdrop) 32 else'), 'the alpha-32 over-app tint is gone');
  assert.ok(!cc.includes('if (liveAppBackdrop) 34 else'), 'the alpha-34 over-app tint is gone');
  assert.ok(shade.includes('OverlayBackdropPolicy.scrimAlpha('), 'the sheet asks the policy for its layer');
  assert.ok(cc.includes('OverlayBackdropPolicy.scrimAlpha('), 'Control Center asks the same policy');
  assert.ok(policy.includes('const val LIVE_APP_SCRIM_ALPHA = 152'), 'a missing wallpaper still gets a material, not a film');

  // ── the phone's own panel can no longer win ───────────────────────────────
  assert.ok(windowPolicy.includes('fun panelForCoveringSystemWindow('), 'unknown SystemUI panels are classified by size');
  assert.ok(windowPolicy.includes('if (!coversScreen || packageName !in systemUiPackages) return null'), 'only SystemUI windows are replaced');
  assert.ok(guard.includes('panelForCoveringSystemWindow(pkg, cls, coversMostOfScreen())'), 'the guard uses the fallback');
  assert.ok(windowPolicy.includes('cls.contains("recents")') && windowPolicy.includes('cls.contains("keyguard")'),
    'recents / keyguard / volume windows are never mistaken for a panel');
  assert.ok(guard.includes('FLAG_RETRIEVE_INTERACTIVE_WINDOWS'), 'window bounds are available to the guard');
  assert.ok(guard.includes('>= screenArea * 45L'), 'a full-screen panel is told apart from heads-up/volume windows');
  assert.ok(!guard.includes('window?.root?.packageName'), 'no window content or per-window package is read');

  // ── landscape proportions ─────────────────────────────────────────────────
  assert.ok(policy.includes('const val LANDSCAPE_TARGET_HEIGHT_DP = 740f'), 'landscape is tuned against a real height');
  assert.ok(policy.includes('const val LANDSCAPE_MIN_SCALE = 0.68f'), 'the shrink has a legibility floor');
  assert.ok(shade.includes('private val dens: Float = OverlayBackdropPolicy.panelDensity('), 'the sheet dp unit is set once, per orientation');
  assert.ok(cc.includes('private val dens: Float = OverlayBackdropPolicy.panelDensity('), 'the Control Center dp unit is set once, per orientation');
  assert.match(policyTest, /landscapePhoneShrinksTowardTheFloor/);

  assert.match(updateNotes, /^### 1\.9\.100/m);
  assert.ok(updateNotes.includes('no layer behind the notifications') || updateNotes.includes('"No layer behind the notifications"'));
});

test('v1.9.92 keeps the wallpaper as the panel layer over apps and rebuilds the panels on rotation', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const policy = readFileSync(root + 'OverlayBackdropPolicy.kt', 'utf8');
  const policyTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/OverlayBackdropPolicyTest.kt', 'utf8');
  const shade = readFileSync(root + 'NotificationShadeOverlayView.kt', 'utf8');
  const cc = readFileSync(root + 'ControlCenterOverlayView.kt', 'utf8');
  const controller = readFileSync(root + 'OverlayController.kt', 'utf8');
  const updateNotes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // ── the wallpaper is the layer, over another app too ──────────────────────
  assert.ok(shade.includes('val blurBmp = backdrop.blurredBitmap ?: backdrop.wallBitmap'), 'sheet draws the wallpaper');
  assert.ok(cc.includes('val blurBmp = backdrop.blurredBitmap ?: backdrop.wallBitmap'), 'Control Center draws it too');
  assert.ok(shade.includes('OverlayBackdropPolicy.scrimAlpha('), 'the sheet asks the policy for its layer');
  assert.ok(cc.includes('OverlayBackdropPolicy.scrimAlpha('), 'Control Center asks the same policy');
  assert.ok(policy.includes('fun scrimAlpha(wallpaperAlpha: Int, wallpaperDrawn: Boolean)'), 'one policy decides the layer');
  assert.ok(policy.includes('if (wallpaperDrawn) wallpaperAlpha.coerceIn(0, 255) else LIVE_APP_SCRIM_ALPHA'),
    'the material is the fallback, never the default');

  // ── one dp unit per built panel, and a rebuild on rotation ────────────────
  assert.ok(!shade.includes('private val dens: Float\n        get() ='), 'the sheet dp unit is no longer per draw');
  assert.ok(!cc.includes('private val dens: Float\n        get() ='), 'nor is the Control Center one');
  assert.ok(shade.includes('private val dens: Float = OverlayBackdropPolicy.panelDensity('), 'built once per orientation');
  assert.ok(cc.includes('private val dens: Float = OverlayBackdropPolicy.panelDensity('), 'built once per orientation');
  assert.ok(policy.includes('fun panelDensity('), 'the build-time dp unit is a policy rule');
  assert.ok(!shade.includes('invalidateResponsiveMetrics'), 'the 1.9.91 partial rebuild hook is gone');
  assert.ok(controller.includes('private fun rebuildPanelViewsForOrientation()'), 'rotation rebuilds the panels');
  assert.ok(controller.includes('if (wasOpen != null) showPanelFromSystemUi(wasOpen)'), 'the open panel comes back after rotation');
  assert.ok(controller.includes('host.removeAllViews()'), 'no stale measured views survive the rotation');

  assert.match(policyTest, /panelDensityAppliesTheScaleOnce/);
  assert.match(policyTest, /missingWallpaperStillPaintsARealLayer/);

  assert.match(updateNotes, /^### 1\.9\.100/m);
});

test('v1.9.93 sizes the Control Center from the short side and refreshes the wallpaper backdrop on rotation', () => {
  const root = 'android/app/src/main/java/com/oclock/liquidglass/';
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const cc = readFileSync(root + 'ControlCenterOverlayView.kt', 'utf8');
  const controller = readFileSync(root + 'OverlayController.kt', 'utf8');
  const updateNotes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));

  // ── landscape grid: short side + height cap, not screen width ─────────────
  assert.ok(cc.includes('val shortSide = min(hostW, hostH)'), 'the panel width follows the short side');
  assert.ok(cc.includes('(shortSide * (ccConfig.panelWidthPct / 100f))'), 'the width percentage applies to the short side');
  assert.ok(!cc.includes('(hostW * (ccConfig.panelWidthPct / 100f))'), 'the width-only rule is gone');
  assert.ok(cc.includes('val colWByHeight = ((heightBudget - (rows - 1) * gridGap) / (rows * heightScale))'),
    'tiles shrink so every row fits the visible height');
  assert.ok(cc.includes('colW = min(colW, colWByHeight)'), 'the smaller of the two wins');
  assert.ok(cc.includes('gridStartX = ((hostW - gridW) * 0.5f).coerceAtLeast(sideInset)'), 'the grid is centred');
  assert.ok(cc.includes('val hostH = (lastShellH.takeIf { it > 0 }'), 'the shell height is known');

  // ── the wallpaper backdrop is rebuilt when the orientation flips ──────────
  assert.ok(controller.includes('private fun refreshPanelBackdropForOrientation()'), 'rotation refreshes the backdrop');
  assert.ok(controller.includes('refreshPanelBackdropForOrientation()'), 'rotation refreshes the backdrop');
  assert.match(controller, /postApplyPanelInsets[\s\S]{0,48}refreshPanelBackdropForOrientation\(\)/,
    'the refresh runs on every configuration change');
  assert.ok(controller.includes('val landBlur = current.width > current.height'), 'the stale blur orientation is detected');
  assert.ok(controller.includes('backdrop.updateBlurredBackdrop(current, w, h, 1f)'), 'same orientation only re-measures the matrix');
  assert.ok(controller.includes('LiquidGlassShaders.createSoftBlurredBackdrop(wall, null, false, w, h)'),
    'a flipped orientation gets a fresh blur for the new bounds');
  assert.ok(controller.includes('backdropRefreshExecutor'), 'the blur is rendered off the main thread');
  assert.ok(controller.includes('controlCenterView?.refreshGlass()') && controller.includes('notificationShadeView?.refreshGlass()'),
    'both panels repaint with the new backdrop');

  assert.match(updateNotes, /^### 1\.9\.100/m);
});

test('v1.9.94 keeps landscape tiles at a usable size instead of squeezing them', () => {
  const cc = readFileSync('android/app/src/main/java/com/oclock/liquidglass/ControlCenterOverlayView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const notes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // The 1.9.93 rule could shrink a tile to ~50 dp; a floor keeps the grid readable.
  assert.ok(cc.includes('val minTile = 64f * dens'), 'a minimum tile size exists');
  assert.ok(cc.includes('colW = min(colW, colWByHeight).coerceAtLeast(minTile)'), 'the floor wins over the height cap');
  assert.ok(cc.includes('.coerceAtLeast(minTile)'), 'the height solution itself is floored');
  // Portrait must stay exactly as it was: the short side is the width there.
  assert.ok(cc.includes('val shortSide = min(hostW, hostH)'), 'short-side sizing kept');
  assert.match(notes, /^### 1\.9\.100/m);
});

test('v1.9.95 keeps the dedicated Control Center pages a readable column in landscape', () => {
  const cc = readFileSync('android/app/src/main/java/com/oclock/liquidglass/ControlCenterOverlayView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const notes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  assert.ok(cc.includes('val landscape = lastShellH in 1 until lastShellW'), 'landscape is detected from the shell');
  assert.ok(cc.includes('val maxColumn = min(520f * dens, hostW - (48f * dens)).coerceAtLeast(240f * dens)'),
    'the page column has an iPhone-sized cap');
  assert.ok(cc.includes('val sidePad = if (landscape)'), 'portrait keeps zero inset');
  assert.ok(cc.includes('mediaPageView.setPadding(sidePad, gridTopPad, sidePad,'), 'media page is centred');
  assert.ok(cc.includes('connectivityPageView.setPadding(sidePad, gridTopPad, sidePad,'), 'connectivity page is centred');
  assert.match(notes, /^### 1\.9\.100/m);
});

test('v1.9.96 lays the groundwork for the iOS-style landscape home screen', () => {
  const policy = readFileSync('android/app/src/main/java/com/oclock/liquidglass/HomeLandscapePolicy.kt', 'utf8');
  const test = readFileSync('android/app/src/test/java/com/oclock/liquidglass/HomeLandscapePolicyTest.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const notes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // User decision: one size for every widget, chosen by the user in edit mode.
  assert.ok(policy.includes('fun uniformCells('), 'every widget shares one cell size');
  assert.ok(policy.includes('const val WIDGET_CELL_MIN_DP'), 'the cell size has a legibility floor');
  assert.ok(policy.includes('const val WIDGET_CELL_MAX_DP'), 'and a ceiling, so landscape never inflates');
  assert.ok(policy.includes('userScale.coerceIn(0.6f, 1.8f)'), 'the existing resize system drives the size');
  // iOS landscape: more columns, smaller icons, rows from the available height, dock clearance.
  assert.ok(policy.includes('const val LANDSCAPE_COLUMNS = 6'));
  assert.ok(policy.includes('const val LANDSCAPE_ICON_DP = 54f'));
  assert.ok(policy.includes('fun rows('), 'rows follow the short height');
  assert.ok(policy.includes('fun dockBottomInsetPx('), 'the dock clears the gesture bar');
  assert.match(test, /landscapeNeverInflatesWidgets/);
  assert.match(test, /everyWidgetSharesOneCellSize/);
  assert.match(notes, /^### 1\.9\.100/m);
});

test('v1.9.97 gives the landscape home screen a proportional page, dock and icon size', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const notes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // The fixed reservation is what collapsed a landscape page and made icons overlap the dock.
  assert.ok(!home.includes('dp(236)).coerceAtLeast(dp(120))'), 'the fixed 236 dp reservation is gone');
  assert.ok(home.includes('val reserved = minOf(dp(236), (height * 0.34f).toInt())'), 'the page reservation is proportional');
  assert.ok(home.includes('val dockH = minOf(dp(96), (height * 0.18f).toInt())'), 'the dock follows the same rule');
  assert.ok(home.includes('HomeLandscapePolicy.iconSizeDp(pageWidth, pageHeight)'), 'the icon size comes from the shared policy');
  assert.ok(home.includes('.coerceAtMost(dp(64))'), 'portrait keeps its 64 dp ceiling');
  assert.match(notes, /^### 1\.9\.100/m);
});

test('v1.9.98 puts the search field on top like iOS 27, with the results beneath it', () => {
  const home = readFileSync('android/app/src/main/java/com/oclock/liquidglass/LauncherHomeView.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const notes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // The field row is anchored to the TOP now (iOS 27), not the bottom Spotlight bar.
  assert.ok(home.includes('overlay.addView(searchDock, LayoutParams(-1, LayoutParams.WRAP_CONTENT, Gravity.TOP)'), 'the search field row is top-anchored');
  assert.ok(home.includes('setMargins(dp(12), topSafe + dp(8), dp(12), 0)'), 'the field sits under the status bar with 12 dp gutters');
  assert.ok(!home.includes('overlay.addView(searchDock, LayoutParams(-1, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)'), 'the bottom anchor is gone');
  // The list starts under the field and ends above the keyboard.
  assert.ok(home.includes('val wantTop = topSafe + dp(70)'), 'the results start under the 46 dp field');
  assert.ok(home.includes('val wantPadBot = bottomSafe + dp(16) + lastImeInset'), 'the results end above the keyboard');
  // The keyboard must never drag the top field off screen.
  assert.ok(!home.includes('searchDock.translationY = -lift.toFloat()'), 'the keyboard no longer lifts the field');
  // iOS wording, idle pill geometry and the entrance direction.
  assert.ok(home.includes('hint = "ابحث أو اسأل"'), 'iOS 27 wording in the field');
  assert.ok(home.includes('val sbW = dp(126); val sbH = dp(34)'), 'short idle capsule');
  assert.ok(home.includes('scroll.translationY = -dp(20).toFloat()'), 'the sheet settles in from the top');
  assert.match(notes, /^### 1\.9\.100/m);
});

test('v1.9.100 restores the user password with 4 attempts and a 30 second cooldown', () => {
  const main = readFileSync('android/app/src/main/java/com/oclock/liquidglass/MainActivity.kt', 'utf8');
  const overlay = readFileSync('android/app/src/main/java/com/oclock/liquidglass/PasscodeOverlayView.kt', 'utf8');
  const policy = readFileSync('android/app/src/main/java/com/oclock/liquidglass/PasscodeAttemptPolicy.kt', 'utf8');
  const policyTest = readFileSync('android/app/src/test/java/com/oclock/liquidglass/PasscodeAttemptPolicyTest.kt', 'utf8');
  const gradle = readFileSync('android/app/build.gradle', 'utf8');
  const notes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(gradle.includes("versionName '1.9.100'"));
  // No fingerprint / system credential prompt anymore.
  assert.ok(!main.includes('createConfirmDeviceCredentialIntent'), 'no system credential prompt');
  assert.ok(!readFileSync('android/app/src/main/AndroidManifest.xml', 'utf8').includes('USE_BIOMETRIC'));
  // The user's own password, with a real budget.
  assert.ok(policy.includes('const val MAX_ATTEMPTS = 4'));
  assert.ok(policy.includes('const val COOLDOWN_MS = 30_000L'));
  assert.ok(main.includes('onWrongEntry = { onWrongPasscode() }'), 'wrong entries are counted');
  assert.ok(main.includes('if (announceCooldownIfNeeded()) {'), 'the cooldown blocks the entry');
  assert.ok(main.includes('lockPrefs'), 'the budget survives a restart');
  assert.ok(overlay.includes('onWrongEntry()'), 'the overlay reports a wrong password');
  // The frozen-wallpaper report: the home must be active after the unlock.
  assert.ok(main.includes('homeView.setActive(true)'), 'home becomes active after unlocking');
  assert.ok(main.includes('unlockDriver.snapTo(1f)'), 'the unlock state is forced to rest');
  assert.ok(policyTest.includes('theFourthWrongEntryStartsTheThirtySecondCooldown'));
  assert.match(notes, /^### 1\.9\.100/m);
});
