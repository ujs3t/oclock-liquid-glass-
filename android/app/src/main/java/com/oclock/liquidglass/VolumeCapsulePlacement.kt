package com.oclock.liquidglass

import kotlin.math.roundToInt

/**
 * Places the over-app volume capsule window inside the *current* display bounds.
 *
 * v1.9.86 derived the window Y from `resources.displayMetrics.heightPixels`, which a
 * service context keeps in its natural (portrait) orientation. In landscape the
 * 276 dp window was therefore pushed below the visible screen: the pill was painted
 * past the bottom edge ("تنقص من الأسفل") and looked misplaced next to the video.
 *
 * The placement is now derived from the live window bounds, anchored at 45% of the
 * usable height (the old visual feel) and always clamped fully on screen — portrait,
 * landscape, split screen and short displays included.
 *
 * Pure Kotlin on purpose: the numbers are unit-tested in `VolumeCapsulePlacementTest`.
 */
internal object VolumeCapsulePlacement {
    /** Same 45% anchor the capsule used before; the pill sits slightly above centre. */
    const val ANCHOR_FRACTION = 0.45f

    /**
     * Y of the capsule window (gravity `TOP`) for the current display.
     *
     * @param visibleHeightPx height of the live display bounds (already oriented).
     * @param windowHeightPx height of the capsule window itself (276 dp normally).
     * @param topInsetPx status-bar band height kept clear at the top.
     * @param bottomInsetPx navigation-bar height kept clear at the bottom.
     * @return a Y that never lets any part of the window leave the screen.
     */
    fun windowY(
        visibleHeightPx: Int,
        windowHeightPx: Int,
        topInsetPx: Int = 0,
        bottomInsetPx: Int = 0,
        anchorFraction: Float = ANCHOR_FRACTION
    ): Int {
        if (visibleHeightPx <= 0 || windowHeightPx <= 0) return 0
        // A window taller than the screen can only start at 0; the view then scales its
        // own drawing down (VolumeCapsuleView keeps the pill inside its bounds).
        val height = windowHeightPx.coerceAtMost(visibleHeightPx)
        val maxTop = (visibleHeightPx - height).coerceAtLeast(0)
        val top = topInsetPx.coerceIn(0, maxTop)
        val bottomLimit = (visibleHeightPx - height - bottomInsetPx.coerceAtLeast(0)).coerceAtLeast(top)
        val anchored = (visibleHeightPx * anchorFraction - height * 0.5f).roundToInt()
        return anchored.coerceIn(top, bottomLimit)
    }

    /** Window height that actually fits the live display (never taller than the screen). */
    fun windowHeight(desiredHeightPx: Int, visibleHeightPx: Int): Int =
        if (desiredHeightPx <= 0) 0 else desiredHeightPx.coerceAtMost(visibleHeightPx.coerceAtLeast(1))
}
