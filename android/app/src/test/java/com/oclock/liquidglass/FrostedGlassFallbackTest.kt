package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrostedGlassFallbackTest {
    private fun alpha(color: Int): Int = color ushr 24

    @Test fun liveCaptureAlwaysWinsOverFrostFallbacks() {
        assertEquals(
            FrostedGlassFallback.SourceTier.LIVE_CAPTURE,
            FrostedGlassFallback.resolveTier(hasLiveCapture = true, hasSampledSource = true)
        )
        assertEquals(
            FrostedGlassFallback.SourceTier.LIVE_CAPTURE,
            FrostedGlassFallback.resolveTier(hasLiveCapture = true, hasSampledSource = false)
        )
    }

    @Test fun wallpaperFrostBeatsSyntheticWhenASourceExists() {
        assertEquals(
            FrostedGlassFallback.SourceTier.WALLPAPER_FROST,
            FrostedGlassFallback.resolveTier(hasLiveCapture = false, hasSampledSource = true)
        )
        assertEquals(
            FrostedGlassFallback.SourceTier.SYNTHETIC_FROST,
            FrostedGlassFallback.resolveTier(hasLiveCapture = false, hasSampledSource = false)
        )
    }

    @Test fun syntheticCapsuleTintIsNeverNearTransparent() {
        // The empty-blur failure was an alpha-20 tint; the solid material floor stays well above it.
        assertTrue(alpha(FrostedGlassFallback.capsuleFrostTint(isLightWall = true, sampledGlass = false)) >= 140)
        assertTrue(alpha(FrostedGlassFallback.capsuleFrostTint(isLightWall = false, sampledGlass = false)) >= 140)
        for (stop in FrostedGlassFallback.capsuleSyntheticStops(isLightWall = true)) assertTrue(alpha(stop) >= 160)
        for (stop in FrostedGlassFallback.capsuleSyntheticStops(isLightWall = false)) assertTrue(alpha(stop) >= 140)
    }

    @Test fun sampledGlassTintStaysClear() {
        assertTrue(alpha(FrostedGlassFallback.capsuleFrostTint(isLightWall = true, sampledGlass = true)) < 60)
        assertTrue(alpha(FrostedGlassFallback.capsuleFrostTint(isLightWall = false, sampledGlass = true)) < 60)
    }

    @Test fun bannerSyntheticFillsKeepALegibleAlphaFloor() {
        for (stop in FrostedGlassFallback.bannerSyntheticLightFill()) assertTrue(alpha(stop) >= 140)
        for (stop in FrostedGlassFallback.bannerSyntheticDarkFill()) assertTrue(alpha(stop) >= 180)
    }

    @Test fun bannerFallbackAlphaBlendsButStillReadsFrosted() {
        assertTrue(FrostedGlassFallback.BANNER_FALLBACK_ALPHA in 200..240)
    }

    @Test fun blurBehindRadiiExceedTheInvisibleLegacyValues() {
        assertTrue(FrostedGlassFallback.CAPSULE_BLUR_BEHIND_RADIUS_DP > 12f)
        assertEquals(28f, FrostedGlassFallback.BANNER_BLUR_BEHIND_RADIUS_DP)
    }

    @Test fun usableSourceNeedsAtLeastOneShaderOrBitmap() {
        assertFalse(
            FrostedGlassFallback.hasUsableBackdropSource(
                wallShader = false, compositedShader = false, blurredShader = false,
                wallBitmap = false, compositedBitmap = false, blurredBitmap = false
            )
        )
        assertTrue(
            FrostedGlassFallback.hasUsableBackdropSource(
                wallShader = false, compositedShader = false, blurredShader = false,
                wallBitmap = true, compositedBitmap = false, blurredBitmap = false
            )
        )
        assertTrue(
            FrostedGlassFallback.hasUsableBackdropSource(
                wallShader = false, compositedShader = false, blurredShader = true,
                wallBitmap = false, compositedBitmap = false, blurredBitmap = false
            )
        )
    }

    @Test fun systemBlurWinsOverCaptureAndFrostTiers() {
        // Live system background blur outranks even an approved capture: no
        // consent, no frozen frame, always current (v1.9.74 strategy).
        assertEquals(
            FrostedGlassFallback.SourceTier.SYSTEM_BLUR,
            FrostedGlassFallback.resolveOverAppTier(
                systemBlurActive = true, hasLiveCapture = true, hasSampledSource = true
            )
        )
        assertEquals(
            FrostedGlassFallback.SourceTier.LIVE_CAPTURE,
            FrostedGlassFallback.resolveOverAppTier(
                systemBlurActive = false, hasLiveCapture = true, hasSampledSource = true
            )
        )
        assertEquals(
            FrostedGlassFallback.SourceTier.WALLPAPER_FROST,
            FrostedGlassFallback.resolveOverAppTier(
                systemBlurActive = false, hasLiveCapture = false, hasSampledSource = true
            )
        )
        assertEquals(
            FrostedGlassFallback.SourceTier.SYNTHETIC_FROST,
            FrostedGlassFallback.resolveOverAppTier(
                systemBlurActive = false, hasLiveCapture = false, hasSampledSource = false
            )
        )
    }

    @Test fun systemBlurVeilsStayTranslucentButNeverEmpty() {
        // Translucent enough for the live OS blur to glow through...
        for (stop in FrostedGlassFallback.capsuleSystemBlurStops(isLightWall = true)) assertTrue(alpha(stop) in 80..140)
        for (stop in FrostedGlassFallback.capsuleSystemBlurStops(isLightWall = false)) assertTrue(alpha(stop) in 80..140)
        for (stop in FrostedGlassFallback.bannerSystemBlurLightFill()) assertTrue(alpha(stop) in 100..160)
        for (stop in FrostedGlassFallback.bannerSystemBlurDarkFill()) assertTrue(alpha(stop) in 140..200)
        // ...yet never the near-transparent empty tint that failed before.
        for (stop in FrostedGlassFallback.capsuleSystemBlurStops(isLightWall = true)) assertTrue(alpha(stop) >= 80)
        for (stop in FrostedGlassFallback.capsuleSystemBlurStops(isLightWall = false)) assertTrue(alpha(stop) >= 80)
    }

    @Test fun backgroundBlurRadiiFollowAospFrostGuidance() {
        assertEquals(90, FrostedGlassFallback.capsuleBackgroundRadiusPx(3f))
        assertEquals(102, FrostedGlassFallback.bannerBackgroundRadiusPx(3f))
        // AOSP: avoid radii above 150px (performance cliff).
        assertEquals(150, FrostedGlassFallback.capsuleBackgroundRadiusPx(8f))
        assertEquals(150, FrostedGlassFallback.bannerBackgroundRadiusPx(8f))
        assertTrue(FrostedGlassFallback.capsuleBackgroundRadiusPx(1f) >= 1)
    }
}
