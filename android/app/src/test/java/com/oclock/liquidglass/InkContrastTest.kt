package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class InkContrastTest {
    private fun solid(color: Int) = IntArray(1024) { color }

    @Test fun linearLightNotGammaEncodedBrightness() {
        assertEquals(0.0, InkContrast.luminance(0xFF000000.toInt()), 0.00001)
        assertEquals(1.0, InkContrast.luminance(0xFFFFFFFF.toInt()), 0.00001)
        assertEquals(0.21586, InkContrast.luminance(0xFF808080.toInt()), 0.0001)
    }

    @Test fun oneGlobalInkForDarkOrBrightWallpaper() {
        assertFalse(InkContrast.analyze(solid(0xFFE8D9BC.toInt())).white)
        assertTrue(InkContrast.analyze(solid(0xFF202129.toInt())).white)
        assertFalse(InkContrast.analyze(solid(0xFFFFFFFF.toInt())).white)
        assertTrue(InkContrast.analyze(solid(0xFF000000.toInt())).white)
    }

    @Test fun selectedInkHasReadableSolidBackgroundContrast() {
        for (channel in 0..255) {
            val color = (0xFF shl 24) or (channel shl 16) or (channel shl 8) or channel
            val white = InkContrast.analyze(solid(color)).white
            assertTrue("gray=$channel", InkContrast.contrast(InkContrast.luminance(color), white) >= 4.5)
        }
    }

    @Test fun shadowOnlyWhenWallpaperNeedsIt() {
        assertFalse(InkContrast.analyze(solid(0xFF101010.toInt())).needsShadow)
        assertFalse(InkContrast.analyze(solid(0xFFF4F4F4.toInt())).needsShadow)
        // Cream ceiling + dark clothing in the user's example: keep ONE ink, add a halo.
        val mixed = IntArray(1024) { if (it < 512) 0xFFE8D9BC.toInt() else 0xFF202129.toInt() }
        assertTrue(InkContrast.analyze(mixed).needsShadow)
        assertEquals(InkContrast.analyze(mixed), InkContrast.analyze(mixed.reversedArray()))
    }

    @Test fun positionAndRepeatedUiUpdatesCannotResampleOrChangeInk() {
        val cache = WallpaperInkCache()
        var reads = 0
        val original = cache.forWallpaper("photo:1") { reads++; solid(0xFF202129.toInt()) }
        repeat(100) {
            val fixed = cache.forWallpaper("photo:1") { error("Same wallpaper must not be sampled again") }
            assertSame(original, fixed)
        }
        assertEquals(1, reads)
        val newWallpaper = cache.forWallpaper("photo:2") { reads++; solid(0xFFF4F4F4.toInt()) }
        assertEquals(2, reads)
        assertTrue(original.white)
        assertFalse(newWallpaper.white)
    }
}
