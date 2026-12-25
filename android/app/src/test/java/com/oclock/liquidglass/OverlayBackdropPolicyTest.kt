package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.9.92 — the wallpaper is the layer under both panels (over another app too), and the dp
 * unit is decided once per orientation instead of per draw.
 */
class OverlayBackdropPolicyTest {

    // ── backdrop layer ──────────────────────────────────────────────────────────

    @Test fun wallpaperAlphaIsKeptWhenTheWallpaperIsDrawn() {
        // Portrait / launcher / over an app: the lock-screen look, by user request.
        assertEquals(118, OverlayBackdropPolicy.scrimAlpha(118, wallpaperDrawn = true))
        assertEquals(104, OverlayBackdropPolicy.scrimAlpha(104, wallpaperDrawn = true))
        assertEquals(30, OverlayBackdropPolicy.scrimAlpha(30, wallpaperDrawn = true))
    }

    @Test fun missingWallpaperStillPaintsARealLayer() {
        // The reported failure was a 32/34-alpha tint: the raw app/video showed between the cards.
        for (base in listOf(0, 30, 104, 118)) {
            val alpha = OverlayBackdropPolicy.scrimAlpha(base, wallpaperDrawn = false)
            assertTrue("fallback layer must stay a material: $alpha", alpha >= 140)
            assertEquals(OverlayBackdropPolicy.LIVE_APP_SCRIM_ALPHA, alpha)
        }
    }

    @Test fun scrimAlphaIsAlwaysAValidColorAlpha() {
        assertEquals(0, OverlayBackdropPolicy.scrimAlpha(-20, wallpaperDrawn = true))
        assertEquals(255, OverlayBackdropPolicy.scrimAlpha(999, wallpaperDrawn = true))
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
        // A panel built before the window is measured must still know it is landscape.
        assertEquals(
            OverlayBackdropPolicy.LANDSCAPE_MIN_SCALE,
            OverlayBackdropPolicy.densityScale(0, 0, 3f, true),
            0.0001f
        )
        assertEquals(1f, OverlayBackdropPolicy.densityScale(0, 0, 3f, false), 0.0001f)
        // Degenerate density never divides by zero.
        assertEquals(1f, OverlayBackdropPolicy.densityScale(2400, 1080, 0f, true), 0.0001f)
    }

    @Test fun panelDensityAppliesTheScaleOnce() {
        assertEquals(3f, OverlayBackdropPolicy.panelDensity(3f, 1080, 2400, false), 0.0001f)
        // 2400x1080 at 3x in landscape: 0.68 * 3.
        assertEquals(
            3f * OverlayBackdropPolicy.LANDSCAPE_MIN_SCALE,
            OverlayBackdropPolicy.panelDensity(3f, 2400, 1080, true),
            0.0001f
        )
        // Taller landscape fits the portrait metrics untouched.
        assertEquals(2f, OverlayBackdropPolicy.panelDensity(2f, 2560, 1800, true), 0.0001f)
    }
}
