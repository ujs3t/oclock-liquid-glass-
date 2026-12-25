package com.oclock.liquidglass

import kotlin.math.roundToInt

/**
 * Behaviour contract for OClock's over-app status band while the foreground app plays
 * video in immersive "watch" mode (both system bars hidden).
 *
 * The band is the only opaque surface OClock keeps above other apps, so leaving it
 * visible during a fullscreen video paints a black bar over the picture (v1.9.86
 * behaviour, reported again by the user). Rules from v1.9.87:
 *
 *  - immersive foreground app → the band *leaves with an animation* ([HIDE_MS], alpha
 *    plus a short upward glide) instead of being removed, so coming back is one
 *    continuous motion rather than a window re-add flash;
 *  - leaving watch mode → the band glides back in ([SHOW_MS]) with the same
 *    `PathInterpolator(0.22, 1, 0.36, 1)` iOS ease the sheets use;
 *  - a top-edge swipe that makes Android reveal its own bars briefly (sticky
 *    immersive) → the band follows those bars in and out, which is exactly the
 *    "appears for a few seconds, then hides again if I'm still watching" behaviour.
 *
 * Pure Kotlin on purpose: every rule is unit-tested in `StatusBarWatchPolicyTest`.
 */
internal object StatusBarWatchPolicy {
    /** Slow safety-net sampling while the overlay service is running (ms). */
    const val SAMPLE_MS = 600L

    /** Coalescing window for inset callbacks, which can arrive in bursts (ms). */
    const val DEBOUNCE_MS = 90L

    /** Conceal animation — belongs to the close family (170–250 ms, decelerate). */
    const val HIDE_MS = 220L

    /** Reveal animation — belongs to the open family (240–300 ms). */
    const val SHOW_MS = 260L

    /** How long one top-edge swipe keeps the band visible while the video continues. */
    const val TRANSIENT_HOLD_MS = 2_600L

    /**
     * Touch strip height used only in watch mode: a thin edge target for
     * "swipe from the top", small enough that it never steals a normal video tap.
     */
    const val TOUCH_STRIP_DP = 14f

    /** Both system bars hidden = the app is in immersive sticky fullscreen (video). */
    fun isWatchMode(statusBarsVisible: Boolean, navigationBarsVisible: Boolean): Boolean =
        !statusBarsVisible && !navigationBarsVisible

    /**
     * Concealment only makes sense over another app: the launcher draws the band on
     * purpose, a locked/off screen must never animate it, and a suppressed foreign
     * window already has no OClock windows at all.
     */
    fun shouldConceal(
        immersive: Boolean,
        appForeground: Boolean,
        locked: Boolean,
        interactive: Boolean,
        suppressed: Boolean
    ): Boolean = immersive && !appForeground && !locked && interactive && !suppressed

    /** Upward glide that takes the band fully out of view while keeping its window. */
    fun concealLiftPx(bandHeightPx: Int): Float = -bandHeightPx.coerceAtLeast(1).toFloat()

    /** Resting offset: the band is back at its slot. */
    fun revealLiftPx(): Float = 0f

    fun alpha(conceal: Boolean): Float = if (conceal) 0f else 1f

    fun durationMs(conceal: Boolean): Long = if (conceal) HIDE_MS else SHOW_MS

    /** Deadline handed back to the controller so one swipe reveals for a few seconds. */
    fun holdUntil(nowMs: Long): Long = nowMs + TRANSIENT_HOLD_MS

    fun holdActive(revealUntilMs: Long, nowMs: Long): Boolean = nowMs < revealUntilMs

    fun touchStripHeightPx(density: Float): Int =
        (TOUCH_STRIP_DP * density).roundToInt().coerceAtLeast(1)
}
