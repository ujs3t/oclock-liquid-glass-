package com.oclock.liquidglass

/**
 * Shared backdrop + responsiveness rules for OClock's two over-app glass panels.
 *
 * v1.9.92 (user report, after v1.9.91): *"the notification panel and the Control Center must
 * have the same background as my phone — not gaps between them"*. The panels therefore always
 * paint the owner's own wallpaper (blurred, exactly like the lock screen does) — over another
 * app too, where 1.9.90/1.9.91 used to skip the wallpaper and leave a flat tint or the raw app
 * pixels between the cards. [scrimAlpha] only supplies a material when no wallpaper bitmap is
 * available at all.
 *
 * [densityScale] keeps the landscape layout proportional: it is applied **once**, when a panel
 * is built for the current orientation (the controller rebuilds the panels on rotation), never
 * per draw call — mixing two dp units inside one layout is what produced oversized tiles.
 *
 * Pure Kotlin on purpose: both rules are unit-tested in `OverlayBackdropPolicyTest`.
 */
internal object OverlayBackdropPolicy {
    /**
     * Alpha of the layer when *no* wallpaper bitmap can be sampled: the panel has to carry the
     * material itself (`FrostedGlassFallback`'s synthetic tier), or the raw app/video shows
     * through the sheet.
     */
    const val LIVE_APP_SCRIM_ALPHA = 152

    /** Height a landscape layout is tuned against before it starts scaling down. */
    const val LANDSCAPE_TARGET_HEIGHT_DP = 740f

    /** Floor: text stays legible and touch targets stay reachable. */
    const val LANDSCAPE_MIN_SCALE = 0.68f

    /**
     * The wallpaper is the layer everywhere (lock screen, launcher, over another app). When it
     * is missing, fall back to the opaque-enough material instead of a near-transparent film.
     */
    fun scrimAlpha(wallpaperAlpha: Int, wallpaperDrawn: Boolean): Int =
        if (wallpaperDrawn) wallpaperAlpha.coerceIn(0, 255) else LIVE_APP_SCRIM_ALPHA

    /**
     * Multiplier applied to a panel's dp unit **at construction**. Portrait → 1. Landscape → a
     * value derived from the real height in dp, clamped to [LANDSCAPE_MIN_SCALE]..1.
     *
     * Either dimension may be 0 (no window metrics); in that case the caller's orientation hint
     * decides, and a landscape layout without a measured height assumes the floor scale (a phone
     * in landscape is far shorter than 740 dp).
     */
    fun densityScale(
        widthPx: Int,
        heightPx: Int,
        density: Float,
        landscapeOrientation: Boolean = false
    ): Float {
        if (density <= 0f) return 1f
        val landscape = if (widthPx > 0 && heightPx > 0) widthPx > heightPx else landscapeOrientation
        if (!landscape) return 1f
        if (heightPx <= 0) return LANDSCAPE_MIN_SCALE
        val heightDp = heightPx / density
        return (heightDp / LANDSCAPE_TARGET_HEIGHT_DP).coerceIn(LANDSCAPE_MIN_SCALE, 1f)
    }

    /**
     * The dp unit a panel should be built with, read from the *live* window bounds (a service
     * context's `displayMetrics` stay in the natural portrait orientation).
     */
    fun panelDensity(
        density: Float,
        windowWidthPx: Int,
        windowHeightPx: Int,
        landscapeOrientation: Boolean
    ): Float = density * densityScale(windowWidthPx, windowHeightPx, density, landscapeOrientation)
}
