package com.oclock.liquidglass

/**
 * Frosted-glass fallback policy for surfaces that float over other apps (the top
 * notification banner and the volume capsule).
 *
 * Android only lets an ordinary app sample the pixels behind an overlay window
 * after the user approves the MediaProjection consent prompt, and system
 * behind-window blur (`FLAG_BLUR_BEHIND`) is silently ignored by some OEM
 * builds. Depending on either alone can leave these surfaces looking empty:
 * a near-transparent tint over app pixels that were never blurred.
 *
 * The surfaces therefore resolve through three tiers, in order:
 * 1. [SourceTier.LIVE_CAPTURE] — freeze the approved screen sample and refract
 *    the real pixels behind the surface (exact liquid glass).
 * 2. [SourceTier.WALLPAPER_FROST] — refract a soft blurred wallpaper backdrop
 *    through the same glass shader, so the surface always reads as frosted
 *    bokeh. The window still requests system blur-behind, which blends through
 *    the slightly translucent result wherever the OEM honours it.
 * 3. [SourceTier.SYNTHETIC_FROST] — no bitmap source exists at all (cold
 *    start), so paint a guaranteed-present frosted gradient. Its alpha floor
 *    keeps the surface legible over both dark and light apps instead of
 *    collapsing to an empty shell.
 *
 * Pure arithmetic only (no android.graphics.Color) so the policy is unit
 * testable without a device, matching ShadeScrollPhysics/InkContrast style.
 */
internal object FrostedGlassFallback {
    enum class SourceTier { LIVE_CAPTURE, WALLPAPER_FROST, SYNTHETIC_FROST }

    /** Stronger than the previous 12dp: a 12dp behind-window blur was invisible on OEMs that honour it at all. */
    const val CAPSULE_BLUR_BEHIND_RADIUS_DP = 24f
    const val BANNER_BLUR_BEHIND_RADIUS_DP = 28f

    /**
     * Paint alpha applied when the banner shader samples the wallpaper frost
     * fallback instead of a real snapshot, so live app pixels (and any system
     * blur) still blend through slightly instead of being covered opaquely.
     */
    const val BANNER_FALLBACK_ALPHA = 224

    fun resolveTier(hasLiveCapture: Boolean, hasSampledSource: Boolean): SourceTier = when {
        hasLiveCapture -> SourceTier.LIVE_CAPTURE
        hasSampledSource -> SourceTier.WALLPAPER_FROST
        else -> SourceTier.SYNTHETIC_FROST
    }

    /** Any shader or live bitmap the glass helpers can actually sample. */
    fun hasUsableBackdropSource(
        wallShader: Boolean,
        compositedShader: Boolean,
        blurredShader: Boolean,
        wallBitmap: Boolean,
        compositedBitmap: Boolean,
        blurredBitmap: Boolean
    ): Boolean = wallShader || compositedShader || blurredShader ||
        wallBitmap || compositedBitmap || blurredBitmap

    private fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or
            (red.coerceIn(0, 255) shl 16) or
            (green.coerceIn(0, 255) shl 8) or
            blue.coerceIn(0, 255)

    /**
     * Veil mixed over sampled glass. Sampled tiers stay clear (alpha < 50);
     * the synthetic tier is a solid material fill, never a near-transparent
     * tint — that transparency was the "empty blur" failure over other apps.
     */
    fun capsuleFrostTint(isLightWall: Boolean, sampledGlass: Boolean): Int = when {
        sampledGlass && isLightWall -> argb(46, 212, 224, 242)
        sampledGlass -> argb(40, 255, 255, 255)
        isLightWall -> argb(176, 228, 237, 250)
        else -> argb(158, 34, 40, 54)
    }

    /** Vertical frosted gradient stops for the capsule when nothing can be sampled. */
    fun capsuleSyntheticStops(isLightWall: Boolean): IntArray = if (isLightWall) {
        intArrayOf(
            argb(198, 240, 246, 255),
            argb(176, 214, 228, 246),
            argb(188, 196, 214, 236)
        )
    } else {
        intArrayOf(
            argb(172, 52, 60, 76),
            argb(158, 34, 40, 54),
            argb(166, 26, 32, 44)
        )
    }

    /**
     * Banner fill when no bitmap can be sampled at all. Light glass becomes a
     * smoked frost (legible white ink over any app); dark glass keeps the
     * neutral #1D1E20 material at a stronger alpha than before.
     */
    fun bannerSyntheticLightFill(): IntArray = intArrayOf(
        argb(158, 42, 48, 60),
        argb(143, 33, 38, 47),
        argb(150, 32, 36, 44)
    )

    fun bannerSyntheticDarkFill(): IntArray = intArrayOf(
        argb(194, 34, 35, 38),
        argb(186, 29, 30, 32),
        argb(192, 24, 24, 27)
    )
}

/** True when this backdrop holds any shader/bitmap the AGSL or CPU glass paths can sample. */
internal fun LiquidGlassShaders.BackdropState.hasUsableGlassSource(): Boolean =
    FrostedGlassFallback.hasUsableBackdropSource(
        wallShader != null,
        compositedShader != null,
        blurredShader != null,
        wallBitmap?.isRecycled == false,
        compositedBitmap?.isRecycled == false,
        blurredBitmap?.isRecycled == false
    )
