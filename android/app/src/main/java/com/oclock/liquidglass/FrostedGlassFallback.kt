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
 * The surfaces therefore resolve through four tiers, in order:
 * 1. [SourceTier.SYSTEM_BLUR] — the OS frosts the live pixels behind the
 *    floating window itself (window background blur, API 31+). No capture,
 *    no consent prompt, always current. The surface paints only a
 *    translucent crystal veil so the freshly blurred app glows through.
 * 2. [SourceTier.LIVE_CAPTURE] — freeze the approved screen sample and refract
 *    the real pixels behind the surface (exact liquid glass).
 * 3. [SourceTier.WALLPAPER_FROST] — refract a soft blurred wallpaper backdrop
 *    through the same glass shader, so the surface always reads as frosted
 *    bokeh. The window still requests system blur-behind, which blends through
 *    the slightly translucent result wherever the OEM honours it.
 * 4. [SourceTier.SYNTHETIC_FROST] — no bitmap source exists at all (cold
 *    start), so paint a guaranteed-present frosted gradient. Its alpha floor
 *    keeps the surface legible over both dark and light apps instead of
 *    collapsing to an empty shell.
 *
 * Pure arithmetic only (no android.graphics.Color) so the policy is unit
 * testable without a device, matching ShadeScrollPhysics/InkContrast style.
 */
internal object FrostedGlassFallback {
    enum class SourceTier { SYSTEM_BLUR, LIVE_CAPTURE, WALLPAPER_FROST, SYNTHETIC_FROST }

    /** Stronger than the previous 12dp: a 12dp behind-window blur was invisible on OEMs that honour it at all. */
    const val CAPSULE_BLUR_BEHIND_RADIUS_DP = 24f
    const val BANNER_BLUR_BEHIND_RADIUS_DP = 28f

    /**
     * Paint alpha applied when the banner shader samples the wallpaper frost
     * fallback instead of a real snapshot, so live app pixels (and any system
     * blur) still blend through slightly instead of being covered opaquely.
     */
    const val BANNER_FALLBACK_ALPHA = 224

    /**
     * Flat dark iOS-style surface color (v1.9.75) for the pop-up banner and
     * the volume capsule: solid #212223 with a white inner shadow, replacing
     * sampled glass on those two surfaces (lighter every frame, always
     * legible, shape unchanged).
     */
    val FLAT_SURFACE_COLOR: Int = 0xFF212223.toInt()

    /**
     * System *background* blur radii (API 31+) requested on the floating
     * window itself: SurfaceFlinger frosts the live pixels behind the window
     * confined to the window-background shape — no capture, no consent
     * prompt. AOSP guidance is ~80px for frosted glass and avoiding >150px.
     */
    const val CAPSULE_BACKGROUND_RADIUS_DP = 30f
    const val BANNER_BACKGROUND_RADIUS_DP = 34f

    private const val MAX_BACKGROUND_RADIUS_PX = 150

    fun capsuleBackgroundRadiusPx(density: Float): Int =
        (CAPSULE_BACKGROUND_RADIUS_DP * density).toInt().coerceIn(1, MAX_BACKGROUND_RADIUS_PX)

    fun bannerBackgroundRadiusPx(density: Float): Int =
        (BANNER_BACKGROUND_RADIUS_DP * density).toInt().coerceIn(1, MAX_BACKGROUND_RADIUS_PX)

    fun resolveTier(hasLiveCapture: Boolean, hasSampledSource: Boolean): SourceTier = when {
        hasLiveCapture -> SourceTier.LIVE_CAPTURE
        hasSampledSource -> SourceTier.WALLPAPER_FROST
        else -> SourceTier.SYNTHETIC_FROST
    }

    /**
     * Over-app resolution (v1.9.74): live system background blur comes first —
     * it frosts the real app pixels behind the window with no capture consent.
     * An already-approved capture still refracts real pixels when the system
     * blur is unavailable; below that the wallpaper frost and the synthetic
     * gradient guarantee the surface is never empty.
     */
    fun resolveOverAppTier(
        systemBlurActive: Boolean,
        hasLiveCapture: Boolean,
        hasSampledSource: Boolean
    ): SourceTier = when {
        systemBlurActive -> SourceTier.SYSTEM_BLUR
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

    /**
     * Translucent crystal veil painted over live system background blur. Alpha
     * stays well below the synthetic tier so the freshly blurred app pixels
     * show through, yet high enough to read as frosted glass (and stay
     * legible) on the rare device that reports blur support but drops it.
     */
    fun capsuleSystemBlurStops(isLightWall: Boolean): IntArray = if (isLightWall) {
        intArrayOf(
            argb(122, 242, 247, 255),
            argb(100, 216, 230, 248),
            argb(108, 198, 216, 238)
        )
    } else {
        intArrayOf(
            argb(116, 56, 64, 80),
            argb(100, 38, 44, 58),
            argb(108, 30, 36, 48)
        )
    }

    /**
     * Banner fills over live system background blur: translucent enough for
     * the blurred app to glow through, opaque enough for text legibility and
     * for a graceful look if the OEM silently drops the blur.
     */
    fun bannerSystemBlurLightFill(): IntArray = intArrayOf(
        argb(142, 246, 249, 253),
        argb(124, 233, 239, 248),
        argb(132, 227, 234, 244)
    )

    fun bannerSystemBlurDarkFill(): IntArray = intArrayOf(
        argb(178, 31, 32, 35),
        argb(166, 25, 26, 29),
        argb(172, 21, 22, 25)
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
