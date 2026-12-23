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
}
