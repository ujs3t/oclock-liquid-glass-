package com.oclock.liquidglass

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Behaviour contract for OClock's over-app status band (v1.9.88).
 *
 * The band is now a **mirror of the system status bar**, not an independent watch-mode
 * detector:
 *
 *  - system status bar hidden (fullscreen / immersive video) → the band leaves with an
 *    animation ([HIDE_MS], alpha plus a short upward glide);
 *  - system status bar visible again — including Android's *transient* reveal when the
 *    user pulls from the top, which is what makes the "shows for a few seconds then
 *    hides again if I am still watching" behaviour — → the band glides back in
 *    ([SHOW_MS]) with the same `PathInterpolator(0.22, 1, 0.36, 1)` iOS ease;
 *  - the signal itself is read from the band's own window insets
 *    (`WindowInsetsCompat.isVisible(statusBars())`), which is authoritative, cheap and
 *    orientation-independent. v1.9.87 required *both* bars to be hidden and probed the
 *    service context's window metrics, so a transient system bar reveal (and some OEM
 *    hosts) never brought the band back.
 *
 * While the band is on screen over another app a thin gesture strip sits on the band and
 * turns a top pull into OClock's own panel instead of the system's Control Center; while
 * the band is concealed the strip is detached so the platform's pull-to-reveal works.
 *
 * Pure Kotlin on purpose: every rule is unit-tested in `StatusBarWatchPolicyTest`.
 */
internal object StatusBarWatchPolicy {
    /** Slow safety-net sampling; window insets are the real trigger (ms). */
    const val SAMPLE_MS = 600L

    /** Coalescing window for inset callbacks, which can arrive in bursts (ms). */
    const val DEBOUNCE_MS = 70L

    /** Conceal animation — belongs to the close family (170–250 ms, decelerate). */
    const val HIDE_MS = 220L

    /** Reveal animation — belongs to the open family (240–300 ms). */
    const val SHOW_MS = 260L

    /**
     * How long one top pull keeps the band on screen while the foreground app stays
     * immersive. v1.9.90: our own strip catches that pull (see [gestureStripHeightPx]),
     * so the band cannot wait for the platform's transient bars — and the two signals
     * are OR-ed, never mixed into a hide decision.
     */
    const val TRANSIENT_HOLD_MS = 2_600L

    /** Never attach a gesture target thinner than this, whatever the band height is. */
    const val MIN_GESTURE_STRIP_DP = 14f

    /**
     * Concealment only makes sense over another app: the launcher draws the band on
     * purpose, a locked/off screen must never animate it, and a suppressed foreign
     * window already has no OClock windows at all.
     */
    fun shouldConceal(
        statusBarVisible: Boolean,
        appForeground: Boolean,
        locked: Boolean,
        interactive: Boolean,
        suppressed: Boolean
    ): Boolean = !statusBarVisible && !appForeground && !locked && interactive && !suppressed

    /** Upward glide that takes the band fully out of view while keeping its window. */
    fun concealLiftPx(bandHeightPx: Int): Float = -bandHeightPx.coerceAtLeast(1).toFloat()

    /** Resting offset: the band is back at its slot. */
    fun revealLiftPx(): Float = 0f

    fun alpha(conceal: Boolean): Float = if (conceal) 0f else 1f

    fun durationMs(conceal: Boolean): Long = if (conceal) HIDE_MS else SHOW_MS

    /** Deadline handed back to the controller so one pull reveals for a few seconds. */
    fun holdUntil(nowMs: Long): Long = nowMs + TRANSIENT_HOLD_MS

    /** True while that deadline is still in the future. */
    fun holdActive(revealUntilMs: Long, nowMs: Long): Boolean = nowMs < revealUntilMs

    /**
     * Height of the touch strip that turns a top pull into OClock's panel: the whole
     * band, because the platform's own shade gesture starts inside the status-bar area
     * and a thinner target would lose those drags to SystemUI.
     */
    fun gestureStripHeightPx(bandHeightPx: Int, density: Float): Int {
        val minimum = (MIN_GESTURE_STRIP_DP * density).roundToInt()
        return max(bandHeightPx, minimum).coerceAtLeast(1)
    }
}
