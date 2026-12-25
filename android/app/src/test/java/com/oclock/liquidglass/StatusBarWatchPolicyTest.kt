package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contracts for the over-app status band in video "watch" mode (v1.9.87).
 *
 * The user's report was "the status bar stays visible while watching a video — remove it,
 * animate it back in smoothly when leaving, and if I swipe down from the top show it for a
 * few seconds then hide it again if I'm still watching". These tests pin every rule so a
 * later animation tweak cannot silently bring the band back over a fullscreen video.
 */
class StatusBarWatchPolicyTest {
    @Test
    fun bothSystemBarsHiddenIsWatchMode() {
        assertTrue(StatusBarWatchPolicy.isWatchMode(statusBarsVisible = false, navigationBarsVisible = false))
    }

    @Test
    fun oneVisibleBarMeansTheAppIsNotImmersive() {
        // Sticky-immersive transient bars, three-button nav, gesture pill: any visible bar
        // keeps the band available, which is what makes the top-swipe reveal work.
        assertFalse(StatusBarWatchPolicy.isWatchMode(statusBarsVisible = true, navigationBarsVisible = false))
        assertFalse(StatusBarWatchPolicy.isWatchMode(statusBarsVisible = false, navigationBarsVisible = true))
        assertFalse(StatusBarWatchPolicy.isWatchMode(statusBarsVisible = true, navigationBarsVisible = true))
    }

    @Test
    fun concealsOnlyOverAnotherApp() {
        assertTrue(conceal(immersive = true, appForeground = false))
        // OClock's own launcher draws this band on purpose.
        assertFalse(conceal(immersive = true, appForeground = true))
        // Never animate it on a locked or switched-off screen.
        assertFalse(conceal(immersive = true, locked = true))
        assertFalse(conceal(immersive = true, interactive = false))
        // A system-owned foreign window already removed every OClock window.
        assertFalse(conceal(immersive = true, suppressed = true))
        // Ordinary app, nothing to do.
        assertFalse(conceal(immersive = false))
    }

    @Test
    fun concealIsAFullUpwardGlideWithAnIosDuration() {
        val lift = StatusBarWatchPolicy.concealLiftPx(126)
        assertEquals(-126f, lift, 0f)
        // A degenerate band height can never produce a zero lift (the band must leave).
        assertTrue(StatusBarWatchPolicy.concealLiftPx(0) < 0f)
        assertEquals(0f, StatusBarWatchPolicy.revealLiftPx(), 0f)
        assertEquals(0f, StatusBarWatchPolicy.alpha(conceal = true), 0f)
        assertEquals(1f, StatusBarWatchPolicy.alpha(conceal = false), 0f)
    }

    @Test
    fun hideAndRevealStayInsideTheProjectMotionFamilies() {
        // Close family 170–250 ms, open family 240–300 ms (see docs/MOTION_AND_STYLE_MAP_AR.md).
        assertTrue(StatusBarWatchPolicy.HIDE_MS in 170L..250L)
        assertTrue(StatusBarWatchPolicy.SHOW_MS in 240L..300L)
        assertEquals(StatusBarWatchPolicy.HIDE_MS, StatusBarWatchPolicy.durationMs(conceal = true))
        assertEquals(StatusBarWatchPolicy.SHOW_MS, StatusBarWatchPolicy.durationMs(conceal = false))
        // Revealing is never faster than hiding: the band must feel like it floats back in.
        assertTrue(StatusBarWatchPolicy.SHOW_MS > StatusBarWatchPolicy.HIDE_MS)
    }

    @Test
    fun oneSwipeRevealsForAFewSecondsThenExpires() {
        val now = 1_000_000L
        val until = StatusBarWatchPolicy.holdUntil(now)
        assertTrue(StatusBarWatchPolicy.holdActive(until, now))
        assertTrue(StatusBarWatchPolicy.holdActive(until, until - 1))
        assertFalse(StatusBarWatchPolicy.holdActive(until, until))
        assertFalse(StatusBarWatchPolicy.holdActive(until, until + 1))
        // A few seconds, not a flicker and not a permanent reveal.
        assertTrue(StatusBarWatchPolicy.TRANSIENT_HOLD_MS in 1_500L..5_000L)
        // Nothing is held before the first swipe.
        assertFalse(StatusBarWatchPolicy.holdActive(0L, 5L))
    }

    @Test
    fun touchStripIsThinEnoughToNeverStealAVideoTap() {
        val hdpi = StatusBarWatchPolicy.touchStripHeightPx(3f)
        assertEquals(42, hdpi) // 14 dp at xxhdpi
        assertTrue(StatusBarWatchPolicy.TOUCH_STRIP_DP <= 16f)
        // Even a broken density can never produce a zero-height (untouchable) window.
        assertEquals(1, StatusBarWatchPolicy.touchStripHeightPx(0f))
    }

    @Test
    fun samplingIsSlowBecauseInsetsAreTheFastPath() {
        assertTrue(StatusBarWatchPolicy.SAMPLE_MS >= 250L)
        assertTrue(StatusBarWatchPolicy.DEBOUNCE_MS in 40L..200L)
        assertTrue(StatusBarWatchPolicy.DEBOUNCE_MS < StatusBarWatchPolicy.SAMPLE_MS)
    }

    private fun conceal(
        immersive: Boolean = true,
        appForeground: Boolean = false,
        locked: Boolean = false,
        interactive: Boolean = true,
        suppressed: Boolean = false
    ) = StatusBarWatchPolicy.shouldConceal(
        immersive = immersive,
        appForeground = appForeground,
        locked = locked,
        interactive = interactive,
        suppressed = suppressed
    )
}
