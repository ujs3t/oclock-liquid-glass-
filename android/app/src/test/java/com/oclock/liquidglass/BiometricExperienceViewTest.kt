package com.oclock.liquidglass

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.biometric.BiometricManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class BiometricExperienceViewTest {
    @Test fun hardwareInventoryDoesNotPretendToKnowCoordinatesOrFingerprintEnrollment() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_FINGERPRINT, true)
        assertTrue(BiometricDeviceProfile.inspect(app).fingerprintHardware)
        val faceOnly = BiometricDeviceProfile("Any vendor", "Any model", false,
            BiometricManager.BIOMETRIC_SUCCESS, BiometricManager.BIOMETRIC_SUCCESS)
        assertTrue(faceOnly.ready)
        assertFalse(faceOnly.fingerprintHardware)
        assertTrue(faceOnly.description().contains("لا يكشف التطبيق إحداثياته"))
        val notEnrolled = faceOnly.copy(strongStatus = BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED)
        assertFalse(notEnrolled.ready)
        assertTrue(notEnrolled.description().contains("سجّل"))
    }
    @Test fun calibrationIsCosmeticAndSavedInTheCurrentDeviceOnly() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("biometric_feedback", Context.MODE_PRIVATE).edit().clear().commit()
        assertEquals(BiometricExperiencePolicy.Anchor(0.5f, 0.16f, false), BiometricFeedbackSettings.anchor(app, 0))
        app.getSharedPreferences("biometric_feedback", Context.MODE_PRIVATE).edit()
            .putString("placement", "RIGHT_EDGE").putFloat("x", 0.4f).putFloat("y", 0.35f).putInt("rotation", 0).commit()
        assertEquals(BiometricExperiencePolicy.Anchor(1f, 0.35f, true), BiometricFeedbackSettings.anchor(app, 0))
        assertEquals(BiometricExperiencePolicy.Anchor(0.5f, 0.16f, false), BiometricFeedbackSettings.anchor(app, 1))
    }
    @Test fun decorativeOverlayNeverInterceptsTouchAndCanStopAMidFlightEffect() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val effect = BiometricUnlockEffectView(activity)
        activity.setContentView(effect)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 100f, 200f, 0)
        assertFalse(effect.isClickable)
        assertFalse(effect.dispatchTouchEvent(down))
        down.recycle()
        effect.playVerified(BiometricExperiencePolicy.Anchor(0f, 0.4f, true))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        effect.stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        controller.pause().stop().destroy()
    }
    @Test fun aVerifiedPinUnlocksExactlyOnceAndDoesNotWaitForTheExitAnimation() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val shell = FrameLayout(activity)
        activity.setContentView(shell)
        var unlocked = 0
        val view = PasscodeOverlayView(activity, LiquidGlassShaders.BackdropState(), PerfMonitor(activity),
            getRootShell = { shell }, getExpectedPin = { "1234" }, onUnlocked = { unlocked++ },
            canUseBiometric = { false }, onBiometricRequest = {}, onNewPinSaved = { fail("Unlock must not save a PIN") },
            onProgressChanged = {}, onClosed = {}, onHaptic = {})
        shell.addView(view, FrameLayout.LayoutParams(-1, -1))
        view.openAnimated()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        val tap = PasscodeOverlayView::class.java.getDeclaredMethod("onDigitTapped", String::class.java).apply { isAccessible = true }
        "9876".forEach { tap.invoke(view, it.toString()) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(0, unlocked)
        "1234".forEach { tap.invoke(view, it.toString()) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
        assertEquals(1, unlocked)
        view.resetToClosedState()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(1, unlocked)
        controller.pause().stop().destroy()
    }
}
