package com.oclock.liquidglass

/**
 * iOS-style landscape metrics for the launcher home screen (v1.9.96, first step).
 *
 * The user's decision: **every widget has the same size**, and the size is chosen by the user in
 * edit mode (the resize system already exists) — the layout must never enlarge one widget just
 * because the screen got wider. Landscape also needs its own icon grid and dock inset, because a
 * landscape phone is only ~360 dp tall while the portrait layout is tuned for ~800 dp.
 *
 * Pure arithmetic so it is unit-tested on the JVM (`HomeLandscapePolicyTest`); the home page
 * builder consumes it to place the uniform widget cells, the icon grid and the dock.
 */
internal object HomeLandscapePolicy {
    /** Portrait keeps today's look exactly. */
    const val PORTRAIT_COLUMNS = 4
    const val PORTRAIT_ICON_DP = 62f

    /** Landscape: one extra column, smaller icons, fewer rows (iOS does the same). */
    const val LANDSCAPE_COLUMNS = 6
    const val LANDSCAPE_ICON_DP = 54f
    const val LANDSCAPE_MAX_ROWS = 3

    /** The uniform widget cell: square, derived from the short side, clamped. */
    const val WIDGET_CELL_MIN_DP = 132f
    const val WIDGET_CELL_MAX_DP = 168f

    /** Gap between cells and the dock's clearance above the gesture bar. */
    const val CELL_GAP_DP = 12f
    const val DOCK_CLEARANCE_DP = 10f

    fun isLandscape(widthPx: Int, heightPx: Int): Boolean =
        widthPx > 0 && heightPx > 0 && widthPx > heightPx

    /** Columns per page: portrait 4, landscape 6. */
    fun columns(widthPx: Int, heightPx: Int): Int =
        if (isLandscape(widthPx, heightPx)) LANDSCAPE_COLUMNS else PORTRAIT_COLUMNS

    /**
     * Rows that fit: in landscape the height is the constraint, so the row count follows the
     * available height instead of the portrait constant.
     */
    fun rows(widthPx: Int, heightPx: Int, density: Float, reservedTopDp: Float, reservedBottomDp: Float): Int {
        if (density <= 0f) return LANDSCAPE_MAX_ROWS
        if (!isLandscape(widthPx, heightPx)) return Int.MAX_VALUE // portrait pages keep their count
        val rowStepDp = iconSizeDp(widthPx, heightPx) + 34f
        val availableDp = (heightPx / density) - reservedTopDp - reservedBottomDp
        return (availableDp / rowStepDp).toInt().coerceIn(2, LANDSCAPE_MAX_ROWS)
    }

    /** Icon size in dp: portrait 62, landscape 54, never larger than the cell allows. */
    fun iconSizeDp(widthPx: Int, heightPx: Int): Float =
        if (isLandscape(widthPx, heightPx)) LANDSCAPE_ICON_DP else PORTRAIT_ICON_DP

    /**
     * The one size every widget shares. It follows the short side so a landscape screen does not
     * inflate widgets, and it is clamped to the iOS-like band above.
     */
    fun widgetCellPx(widthPx: Int, heightPx: Int, density: Float, userScale: Float = 1f): Int {
        if (density <= 0f) return (WIDGET_CELL_MIN_DP).toInt()
        val shortSideDp = minOf(widthPx, heightPx) / density
        // Four cells across the short side with gaps, so a widget never spans more than a quarter.
        val byShortSide = (shortSideDp - 5 * CELL_GAP_DP) / 4f
        val cellDp = byShortSide.coerceIn(WIDGET_CELL_MIN_DP, WIDGET_CELL_MAX_DP) * userScale.coerceIn(0.6f, 1.8f)
        return (cellDp * density).toInt().coerceAtLeast(1)
    }

    /** Dock clearance above the gesture bar, so the dock never sits on top of the home line. */
    fun dockBottomInsetPx(density: Float, systemInsetPx: Int): Int {
        if (density <= 0f) return systemInsetPx
        return systemInsetPx + (DOCK_CLEARANCE_DP * density).toInt()
    }

    /**
     * Uniform cell for every widget on the page: the same pixel size for all of them, which is
     * the contract the launcher's resize UI then scales as a whole (or per widget, by the user).
     */
    fun uniformCells(widthPx: Int, heightPx: Int, density: Float, count: Int, userScale: Float = 1f): IntArray =
        IntArray(count.coerceAtLeast(0)) { widgetCellPx(widthPx, heightPx, density, userScale) }
}
