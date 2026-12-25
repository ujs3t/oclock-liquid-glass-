package com.oclock.liquidglass

/**
 * Shared backdrop + responsiveness rules for OClock's two over-app glass panels
 * (v1.9.91).
 *
 * Two reported problems are solved here, both only visible **over another app**:
 *
 *  - *"there is no layer behind the notifications"* — the live-app mode skipped the
 *    blurred wallpaper bitmap and drew a 32/34 alpha scrim, which on most devices (no
 *    platform window blur for a video surface) showed the raw video straight through the
 *    sheet. A real layer now always exists; when the platform *does* provide blur behind,
 *    the tint simply reads as the same glass, only deeper.
 *  - *"the size is not proportional in landscape"* — a landscape phone is ~360 dp tall, so
 *    the portrait metrics (row heights, paddings, text sizes) overflow it. The dp unit used
 *    by both panels is scaled down with the available height and never below
 *    [LANDSCAPE_MIN_SCALE] so nothing becomes untouchable.
 *
 * Pure Kotlin on purpose: both rules are unit-tested in `OverlayBackdropPolicyTest`.
 */
internal object OverlayBackdropPolicy {
    /**
     * Scrim alpha when the platform really frosts the pixels behind the panel
     * (`FLAG_BLUR_BEHIND` honoured): a light veil over real blur.
     */
    const val LIVE_APP_BLUR_VEIL_ALPHA = 96

    /**
     * Scrim alpha when the platform silently drops behind-window blur — the case the
     * screenshots showed. The sheet itself has to carry the material, exactly like
     * `FrostedGlassFallback`'s synthetic tier, or the raw app/video shows through.
     */
    const val LIVE_APP_SCRIM_ALPHA = 152


    /** Height a landscape layout is tuned against before it starts scaling down. */
    const val LANDSCAPE_TARGET_HEIGHT_DP = 740f

    /** Floor: text stays legible and touch targets stay reachable. */
    const val LANDSCAPE_MIN_SCALE = 0.68f

    /**
     * Wallpaper mode keeps its carefully tuned alpha; over another app the sheet needs a
     * real layer, because window blur is unavailable on most devices.
     */
    fun scrimAlpha(
        liveAppBackdrop: Boolean,
        wallpaperAlpha: Int,
        platformBlurAvailable: Boolean = false
    ): Int = when {
        !liveAppBackdrop -> wallpaperAlpha
        platformBlurAvailable -> LIVE_APP_BLUR_VEIL_ALPHA.coerceAtLeast(wallpaperAlpha / 2)
        else -> LIVE_APP_SCRIM_ALPHA.coerceAtLeast(wallpaperAlpha / 2)
    }

    /**
     * Multiplier applied to the panels' dp unit. Portrait → 1. Landscape → a value derived
     * from the real height in dp, clamped to [LANDSCAPE_MIN_SCALE]..1.
     *
     * Either dimension may be 0 (called before/without layout); in that case the caller's
     * orientation hint decides, and a landscape layout without a measured height assumes
     * the floor scale (a phone in landscape is far shorter than 740 dp).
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
}
