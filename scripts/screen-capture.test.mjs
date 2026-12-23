import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const root = 'android/app/src/main/java/com/oclock/liquidglass/';

test('v1.9.68 gates live app-pixel refraction behind explicit MediaProjection consent', () => {
  const manifest = readFileSync('android/app/src/main/AndroidManifest.xml', 'utf8');
  const main = readFileSync(root + 'MainActivity.kt', 'utf8');
  const setup = readFileSync(root + 'OverlayPermissionSetupView.kt', 'utf8');
  const capture = readFileSync(root + 'ScreenCaptureService.kt', 'utf8');
  const state = readFileSync(root + 'ScreenCaptureBackdrop.kt', 'utf8');
  const backdrop = readFileSync(root + 'LiquidGlassShaders.kt', 'utf8');
  const controller = readFileSync(root + 'OverlayController.kt', 'utf8');
  const capsule = readFileSync(root + 'VolumeCapsuleView.kt', 'utf8');
  const banner = readFileSync(root + 'IosNotificationBanner.kt', 'utf8');
  const guard = readFileSync(root + 'SystemUiGuardService.kt', 'utf8');
  const config = readFileSync('android/app/src/main/res/xml/system_ui_guard_config.xml', 'utf8');
  const notes = readFileSync('docs/ANDROID_UPDATES.md', 'utf8');

  assert.ok(manifest.includes('android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION'));
  assert.ok(manifest.includes('android:name=".ScreenCaptureService"'));
  assert.ok(manifest.includes('android:foregroundServiceType="mediaProjection"'));
  assert.ok(main.includes('createScreenCaptureIntent()'));
  assert.ok(main.includes('ScreenCaptureService.start(this, result.resultCode, data)'));
  assert.ok(setup.includes('onRequestScreenCapture'));
  assert.ok(setup.includes('إطارات تبقى في الذاكرة فقط'));
  assert.ok(capture.includes('getMediaProjection(resultCode, resultData)'));
  assert.ok(capture.includes('FRAME_INTERVAL_MS = 110L'));
  assert.ok(capture.includes('ScreenCaptureBackdrop.isFrozen'));
  assert.ok(!capture.includes('FileOutputStream'));
  assert.ok(!capture.includes('openFileOutput'));
  assert.ok(state.includes('fun freeze()'));
  assert.ok(state.includes('fun unfreeze()'));
  assert.ok(backdrop.includes('fun updateScreenCapture('));
  assert.ok(controller.includes('ScreenCaptureBackdrop.unfreeze()'));
  assert.ok(!controller.includes('ScreenCaptureBackdrop.backdrop'));
  assert.ok(capsule.includes('drawFlatMaterial(canvas, pillLeft, pillTop, pillRight, pillBot, curR)'));
  assert.ok(!capsule.includes('getLocationOnScreen(screenLocation)'));
  assert.ok(banner.includes('liveSnapshotProvider = { ScreenCaptureBackdrop.snapshot()?.bitmap }'));
  assert.ok(banner.includes('FLAG_LAYOUT_NO_LIMITS') === false);
  assert.ok(config.includes('flagRequestFilterKeyEvents'));
  assert.ok(guard.includes('override fun onKeyEvent(event: KeyEvent)'));
  assert.ok(notes.includes('\n### 1.9.68'));
});
