package com.oclock.liquidglass

import android.app.Activity
import android.os.Looper
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

/** Runs the actual View/ValueAnimator/verification path, not just a source-string assertion. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class PasscodeOverlaySetupTest {
    private fun withOverlay(test: (PasscodeOverlayView, MutableList<String>) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val shell = FrameLayout(activity)
        activity.setContentView(shell)
        val saved = mutableListOf<String>()
        val view = PasscodeOverlayView(activity, LiquidGlassShaders.BackdropState(), PerfMonitor(activity),
            getRootShell = { shell }, getExpectedPin = { "000000" },
            onUnlocked = { fail("Setup must never unlock") }, canUseBiometric = { false },
            onBiometricRequest = { fail("Setup must not request biometrics") },
            onNewPinSaved = { saved.add(it) }, onProgressChanged = {}, onClosed = {}, onHaptic = {})
        shell.addView(view, FrameLayout.LayoutParams(-1, -1))
        try { test(view, saved) } finally { controller.pause().stop().destroy() }
    }
    private fun settle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2)) }
    private fun type(view: PasscodeOverlayView, pin: String) {
        val tap = PasscodeOverlayView::class.java.getDeclaredMethod("onDigitTapped", String::class.java)
        tap.isAccessible = true
        pin.forEach { tap.invoke(view, it.toString()) }
        settle()
    }
    @Test fun openingFromGoneSurvivesFirstAnimationFrameAndSavesAConfirmedSixDigitPin() = withOverlay { view, saved ->
        view.openForSetup(6)
        settle()
        assertEquals(1f, view.progress, 0.001f)
        type(view, "192837")
        assertTrue(saved.isEmpty())
        type(view, "192837")
        assertEquals(listOf("192837"), saved)
    }
    @Test fun zeroProgressFrameDoesNotTurnSetupIntoUnlockAndFourDigitPinWorks() = withOverlay { view, saved ->
        view.openForSetup(4)
        view.setInteractiveProgress(0f)
        view.setInteractiveProgress(1f)
        settle()
        type(view, "7392")
        type(view, "7392")
        assertEquals(listOf("7392"), saved)
    }
    @Test fun mismatchAndCancelNeverSaveAndAReopenedSessionWorks() = withOverlay { view, saved ->
        view.openForSetup(4)
        settle()
        type(view, "1234")
        type(view, "4321")
        assertTrue(saved.isEmpty())
        view.closeAnimated()
        settle()
        view.openForSetup(6)
        settle()
        type(view, "564738")
        type(view, "564738")
        assertEquals(listOf("564738"), saved)
    }
}
