package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contracts for the over-app status band (v1.9.88).
 *
 * The user's report was "when I pulled from the top the system status bar appeared but
 * OClock's did not, until I rotated to portrait", plus "over an app the system Control
 * Center opens and OClock's does not respond". So the band is now a mirror of the system
 * status bar (not of "both bars hidden"), and a gesture strip over the band turns a top
 * pull into OClock's own panel.
 */
class StatusBarWatchPolicyTest {
    @Test
    fun anyHardwareSourceHidingTheStatusBarConcealsTheBand() {
        // Fullscreen video → system status bar hidden → the band must leave the picture.
        assertTrue(conceal(statusBarVisible = false))
        // The system status bar is on screen (also while its transient top-swipe reveal is
        // showing) → the band must be back, whatever the navigation bar is doing.
        assertFalse(conceal(statusBarVisible = true))
    }

    @Test
    fun onlyTheSystemStatusBarDecidesVisibility() {
        // A dead navigation-bar check must not matter: gesture nav keeps its pill hidden
        // for minutes at a time in some players while the status bar is still there.
        val visible = StatusBarWatchPolicy.shouldConceal(
            statusBarVisible = true,
            appForeground = false,
            locked = false,
            interactive = true,
            suppressed = false
        )
        assertFalse(visible)
    }

    @Test
    fun concealsOnlyOverAnotherApp() {
        assertTrue(conceal(statusBarVisible = false))
        // OClock's own launcher draws this band on purpose.
        assertFalse(conceal(statusBarVisible = false, appForeground = true))
        // Never animate it on a locked or switched-off screen.
        assertFalse(conceal(statusBarVisible = false, locked = true))
        assertFalse(conceal(statusBarVisible = false, interactive = false))
        // A system-owned foreign window already removed every OClock window.
        assertFalse(conceal(statusBarVisible = false, suppressed = true))
    }

    @Test
    fun concealIsAFullUpwardGlideWithAnIosDuration() {
        assertEquals(-126f, StatusBarWatchPolicy.concealLiftPx(126), 0f)
        // A degenerate band height can never produce a zero lift (the band must leave).
        assertTrue(StatusBarWatchPolicy.concealLiftPx(0) < 0f)
        assertEquals(0f, StatusBarWatchPolicy.revealLiftPx(), 0f)
        assertEquals(0f, StatusBarWatchPolicy.alpha(conceal = true), 0f)
        assertEquals(1f, StatusBarWatchPolicy.alpha(conceal = false), 0f)
    }

    @Test
    fun hideAndRevealStayInsideTheProjectMotionFamilies() {
        // Close family 170–250 ms, open family 240–300 ms (docs/MOTION_AND_STYLE_MAP_AR.md).
        assertTrue(StatusBarWatchPolicy.HIDE_MS in 170L..250L)
        assertTrue(StatusBarWatchPolicy.SHOW_MS in 240L..300L)
        assertEquals(StatusBarWatchPolicy.HIDE_MS, StatusBarWatchPolicy.durationMs(conceal = true))
        assertEquals(StatusBarWatchPolicy.SHOW_MS, StatusBarWatchPolicy.durationMs(conceal = false))
        // Revealing is never faster than hiding: the band must feel like it floats back in.
        assertTrue(StatusBarWatchPolicy.SHOW_MS > StatusBarWatchPolicy.HIDE_MS)
    }

    @Test
    fun insetsLeadAndTheSamplerIsOnlyASafetyNet() {
        assertTrue(StatusBarWatchPolicy.SAMPLE_MS >= 250L)
        assertTrue(StatusBarWatchPolicy.DEBOUNCE_MS in 40L..200L)
        assertTrue(StatusBarWatchPolicy.DEBOUNCE_MS < StatusBarWatchPolicy.SAMPLE_MS)
    }

    @Test
    fun onePullRevealsForAFewSecondsThenExpires() {
        val now = 1_000_000L
        val until = StatusBarWatchPolicy.holdUntil(now)
        assertEquals(now + StatusBarWatchPolicy.TRANSIENT_HOLD_MS, until)
        assertTrue(StatusBarWatchPolicy.holdActive(until, now))
        assertTrue(StatusBarWatchPolicy.holdActive(until, until - 1))
        assertFalse(StatusBarWatchPolicy.holdActive(until, until))
        assertFalse(StatusBarWatchPolicy.holdActive(until, until + 1))
        // A few seconds, not a flicker and not a permanent reveal.
        assertTrue(StatusBarWatchPolicy.TRANSIENT_HOLD_MS in 1_500L..5_000L)
        // Nothing is held before the first pull.
        assertFalse(StatusBarWatchPolicy.holdActive(0L, 5L))
    }

    @Test
    fun gestureStripCoversTheWholeBandSoSystemUiNeverWinsTheDrag() {
        // The platform's shade gesture starts inside the status-bar area, so the strip is
        // the band height (30 dp at xxhdpi = 90 px), never thinner than 14 dp.
        assertEquals(150, StatusBarWatchPolicy.gestureStripHeightPx(150, 3f))
        assertEquals(42, StatusBarWatchPolicy.gestureStripHeightPx(0, 3f))
        assertEquals(42, StatusBarWatchPolicy.gestureStripHeightPx(20, 3f))
        assertEquals(1, StatusBarWatchPolicy.gestureStripHeightPx(0, 0f))
        assertTrue(StatusBarWatchPolicy.MIN_GESTURE_STRIP_DP <= 16f)
    }

    private fun conceal(
        statusBarVisible: Boolean = false,
        appForeground: Boolean = false,
        locked: Boolean = false,
        interactive: Boolean = true,
        suppressed: Boolean = false
    ) = StatusBarWatchPolicy.shouldConceal(
        statusBarVisible = statusBarVisible,
        appForeground = appForeground,
        locked = locked,
        interactive = interactive,
        suppressed = suppressed
    )
}
