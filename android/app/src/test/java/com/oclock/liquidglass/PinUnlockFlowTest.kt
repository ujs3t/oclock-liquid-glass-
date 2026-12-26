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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class PinUnlockFlowTest {
    @Test fun onlyACorrectPinUnlocksAndOnlyOnceEvenWhenExitAnimationIsCancelled() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get(); val shell = FrameLayout(activity); activity.setContentView(shell)
        val perf = PerfMonitor(activity)
        var unlocked = 0
        val view = PasscodeOverlayView(activity, LiquidGlassShaders.BackdropState(), perf,
            getRootShell = { shell }, verifyPin = { it == "1234" }, pinLength = { 4 }, hasPin = { true },
            onUnlocked = { unlocked++ },
            onNewPinSaved = { fail("Unlock must not save a PIN") }, onProgressChanged = {}, onClosed = {},
            onHaptic = {}, runVerification = { task -> task() })
        try {
            shell.addView(view, FrameLayout.LayoutParams(-1,-1)); view.openAnimated()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            val tap = PasscodeOverlayView::class.java.getDeclaredMethod("onDigitTapped", String::class.java).apply { isAccessible = true }
            "9876".forEach { tap.invoke(view, it.toString()) }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2)); assertEquals(0,unlocked)
            "1234".forEach { tap.invoke(view,it.toString()) }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160)); assertEquals(1,unlocked)
            view.resetToClosedState()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2)); assertEquals(1,unlocked)
        } finally { view.resetToClosedState(); perf.shutdown(); controller.pause().stop().destroy() }
    }
    @Test fun backgroundingAnUnverifiedEntryCannotUnlockLater() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get(); val shell = FrameLayout(activity); activity.setContentView(shell)
        val perf = PerfMonitor(activity)
        var unlocked = 0
        val view = PasscodeOverlayView(activity, LiquidGlassShaders.BackdropState(), perf,
            getRootShell = { shell }, verifyPin = { it == "1234" }, pinLength = { 4 }, hasPin = { true },
            onUnlocked = { unlocked++ },
            onNewPinSaved = {}, onProgressChanged = {}, onClosed = {}, onHaptic = {},
            runVerification = { task -> task() })
        try {
            shell.addView(view,FrameLayout.LayoutParams(-1,-1)); view.openAnimated()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            val tap = PasscodeOverlayView::class.java.getDeclaredMethod("onDigitTapped",String::class.java).apply { isAccessible=true }
            "1234".forEach { tap.invoke(view,it.toString()) }
            view.resetToClosedState()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2)); assertEquals(0,unlocked)
        } finally { view.resetToClosedState(); perf.shutdown(); controller.pause().stop().destroy() }
    }
}
