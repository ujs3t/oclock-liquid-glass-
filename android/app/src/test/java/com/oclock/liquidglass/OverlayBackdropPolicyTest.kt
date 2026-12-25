package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.9.91 — over-app layers and landscape proportions.
 *
 * The report had two visual halves: the notification sheet showed the raw app/video straight
 * through it, and the landscape layout kept portrait metrics on a ~360 dp tall screen.
 */
class OverlayBackdropPolicyTest {

    // ── backdrop layer ──────────────────────────────────────────────────────────

    @Test fun wallpaperModeKeepsItsTunedAlpha() {
        assertEquals(118, OverlayBackdropPolicy.scrimAlpha(liveAppBackdrop = false, wallpaperAlpha = 118))
        assertEquals(104, OverlayBackdropPolicy.scrimAlpha(liveAppBackdrop = false, wallpaperAlpha = 104))
    }

    @Test fun liveAppWithoutPlatformBlurPaintsARealLayer() {
        // The reported failure was a 32/34 alpha tint over a video surface, i.e. no layer at all.
        val alpha = OverlayBackdropPolicy.scrimAlpha(liveAppBackdrop = true, wallpaperAlpha = 104)
        assertTrue("live-app layer must be a material, not a veil: $alpha", alpha >= 140)
    }

    @Test fun liveAppWithPlatformBlurKeepsAVeil() {
        val blurred = OverlayBackdropPolicy.scrimAlpha(
            liveAppBackdrop = true,
            wallpaperAlpha = 104,
            platformBlurAvailable = true
        )
        val unblurred = OverlayBackdropPolicy.scrimAlpha(liveAppBackdrop = true, wallpaperAlpha = 104)
        assertTrue(blurred < unblurred)
        assertTrue("even a blurred backdrop needs a readable veil", blurred >= 40)
    }

    // ── landscape proportions ───────────────────────────────────────────────────

    @Test fun portraitNeverScales() {
        assertEquals(1f, OverlayBackdropPolicy.densityScale(1080, 2400, 3f, false), 0.0001f)
        // A square-ish window is not landscape either.
        assertEquals(1f, OverlayBackdropPolicy.densityScale(1000, 1000, 3f, false), 0.0001f)
    }

    @Test fun landscapePhoneShrinksTowardTheFloor() {
        // 2400x1080 at 3x = 360 dp tall: the portrait metrics used to overflow this.
        val scale = OverlayBackdropPolicy.densityScale(2400, 1080, 3f, true)
        assertEquals(OverlayBackdropPolicy.LANDSCAPE_MIN_SCALE, scale, 0.0001f)
    }

    @Test fun landscapeTabletScalesLess() {
        // 1600 dp tall landscape still fits most of the portrait metrics.
        val tall = OverlayBackdropPolicy.densityScale(2560, 1600, 2f, true)
        val short = OverlayBackdropPolicy.densityScale(2400, 1080, 3f, true)
        assertTrue(tall > short)
        assertEquals(1f, OverlayBackdropPolicy.densityScale(2560, 1800, 2f, true), 0.0001f)
    }

    @Test fun landscapeScaleStaysWithinLegibleBounds() {
        for (density in listOf(1.5f, 2f, 2.625f, 3f, 3.5f)) {
            for (heightPx in listOf(600, 720, 900, 1080, 1440)) {
                val scale = OverlayBackdropPolicy.densityScale(heightPx * 2, heightPx, density, true)
                assertTrue("scale $scale out of range", scale >= OverlayBackdropPolicy.LANDSCAPE_MIN_SCALE)
                assertTrue("scale $scale out of range", scale <= 1f)
            }
        }
    }

    @Test fun orientationHintIsUsedBeforeLayout() {
        // Views are measured after construction; a 0x0 window must still know it is landscape.
        assertEquals(
            OverlayBackdropPolicy.LANDSCAPE_MIN_SCALE,
            OverlayBackdropPolicy.densityScale(0, 0, 3f, true),
            0.0001f
        )
        assertEquals(1f, OverlayBackdropPolicy.densityScale(0, 0, 3f, false), 0.0001f)
        // Degenerate density never divides by zero.
        assertEquals(1f, OverlayBackdropPolicy.densityScale(2400, 1080, 0f, true), 0.0001f)
    }
}
