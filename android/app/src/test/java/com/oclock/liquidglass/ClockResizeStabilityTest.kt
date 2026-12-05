package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class ClockResizeStabilityTest {
    private fun resize(dx: Float, dy: Float, horizontal: Boolean = true, vertical: Boolean = true,
        west: Boolean = false, north: Boolean = false) = ClockStyleMath.resizeFromDown(
        208f, 1.68f, 230f, 200f, 350f, 500f, dx, dy, horizontal, vertical, west, north)

    @Test fun aStationaryFingerNeverChangesSizeOrStretchEvenWhenInitiallyOverLimits() {
        repeat(1000) {
            assertEquals(208f to 1.68f, resize(0f, 0f))
            assertEquals(420f to 4.2f, ClockStyleMath.resizeFromDown(420f, 4.2f,
                800f, 900f, 250f, 300f, 0f, 0f, true, true, false, false))
        }
    }
    @Test fun holdingTheSameDisplacementIsIdempotentWithoutFeedbackFromPreviousMoves() {
        val expected = resize(21f, 35f)
        repeat(1000) { assertEquals(expected, resize(21f, 35f)) }
        assertEquals(208f to 1.68f, resize(0f, 0f))
    }
    @Test fun opposingHandlesAreSymmetric() {
        assertEquals(resize(24f, 31f), resize(-24f, -31f, west = true, north = true))
    }
    @Test fun verticalOnlyKeepsConfiguredSizeAndHorizontalOnlyKeepsStretch() {
        assertEquals(208f, resize(0f, 30f, horizontal = false).first, 0.001f)
        assertEquals(1.68f, resize(30f, 0f, vertical = false).second, 0.001f)
    }
    @Test fun extremeMotionStaysFiniteAndWithinConfiguredLimits() {
        for (dx in listOf(-100000f, 100000f)) for (dy in listOf(-100000f, 100000f)) {
            val (size, sy) = resize(dx, dy)
            assertTrue(size.isFinite() && sy.isFinite())
            assertTrue(size in 56f..420f)
            assertTrue(sy in 1f..4.2f)
        }
    }
    @Test fun configuredPreviewDoesNotDoubleApplyTheRendererFit() {
        assertEquals(1f to 1f, ClockStyleMath.previewScale(208f, 1f, 1.68f,
            208f, 1f, 1.68f, 230f, 200f, 350f, 500f))
        val taller = ClockStyleMath.previewScale(208f, 1f, 3.36f,
            208f, 1f, 1.68f, 230f, 200f, 350f, 500f)
        assertEquals(1f, taller.first, 0.0001f)
        assertEquals(2f, taller.second, 0.0001f)
    }
}
