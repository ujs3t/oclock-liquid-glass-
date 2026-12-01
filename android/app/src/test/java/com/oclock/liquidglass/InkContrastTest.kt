package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class InkContrastTest {
    private fun solid(color: Int) = DoubleArray(21) { InkContrast.luminance(color) }

    @Test fun linearLightNotGammaEncodedBrightness() {
        assertEquals(0.0, InkContrast.luminance(0xFF000000.toInt()), 0.00001)
        assertEquals(1.0, InkContrast.luminance(0xFFFFFFFF.toInt()), 0.00001)
        assertEquals(0.21586, InkContrast.luminance(0xFF808080.toInt()), 0.0001)
    }

    @Test fun darkAndLightRegionsOfTheSamePhotoChooseOppositeInk() {
        // Regression: the cream ceiling must not force dark text over the black jacket.
        assertFalse(InkContrast.chooseWhite(solid(0xFFE8D9BC.toInt()), null))
        assertTrue(InkContrast.chooseWhite(solid(0xFF202129.toInt()), null))
        assertFalse(InkContrast.chooseWhite(solid(0xFFFFFFFF.toInt()), null))
        assertTrue(InkContrast.chooseWhite(solid(0xFF000000.toInt()), null))
    }

    @Test fun selectedForegroundHasReadableSolidBackgroundContrast() {
        for (channel in 0..255) {
            val samples = solid((0xFF shl 24) or (channel shl 16) or (channel shl 8) or channel)
            val white = InkContrast.chooseWhite(samples, null)
            assertTrue("gray=$channel", InkContrast.score(samples, white) >= 4.5)
        }
    }

    @Test fun smallFluctuationsNearBoundaryDoNotFlicker() {
        val darkLum = InkContrast.luminance(InkContrast.DARK)
        val boundary = kotlin.math.sqrt(1.05 * (darkLum + 0.05)) - 0.05
        for (offset in listOf(-0.005, 0.0, 0.005)) {
            val samples = DoubleArray(21) { boundary + offset }
            assertTrue(InkContrast.chooseWhite(samples, true))
            assertFalse(InkContrast.chooseWhite(samples, false))
        }
        assertFalse(InkContrast.chooseWhite(solid(0xFFFFFFFF.toInt()), true))
        assertTrue(InkContrast.chooseWhite(solid(0xFF000000.toInt()), false))
    }

    @Test fun isolatedHighlightsDoNotOutvoteTheTextRegion() {
        val samples = solid(0xFF202129.toInt())
        for (i in 0..3) samples[i] = 1.0
        assertTrue(InkContrast.chooseWhite(samples, null))
        val bright = solid(0xFFE8D9BC.toInt())
        for (i in 0..3) bright[i] = 0.0
        assertFalse(InkContrast.chooseWhite(bright, null))
    }
}
