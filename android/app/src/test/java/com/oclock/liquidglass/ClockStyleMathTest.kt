package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class ClockStyleMathTest {
    @Test fun existingSingleLineFormatIsUnchanged() {
        assertEquals(listOf("1:05"), ClockStyleMath.timeLines(13, 5, false, false, false))
        assertEquals(listOf("01:05"), ClockStyleMath.timeLines(1, 5, true, true, false))
        assertEquals(listOf("12:00"), ClockStyleMath.timeLines(0, 0, false, false, false))
    }

    @Test fun stackedHoursAndMinutesStayTwoDigitsAcrossDayBoundaries() {
        assertEquals(listOf("01", "05"), ClockStyleMath.timeLines(13, 5, false, false, true))
        assertEquals(listOf("12", "00"), ClockStyleMath.timeLines(0, 0, false, false, true))
        assertEquals(listOf("00", "00"), ClockStyleMath.timeLines(0, 0, true, false, true))
        assertEquals(listOf("23", "59"), ClockStyleMath.timeLines(23, 59, true, true, true))
    }

    @Test fun alignmentUsesTheSamePhysicalEdgeForBothLines() {
        assertEquals(-80f, ClockStyleMath.lineStart(100f, 160f, "left"), 0f)
        assertEquals(-80f, ClockStyleMath.lineStart(160f, 160f, "left"), 0f)
        assertEquals(80f, ClockStyleMath.lineStart(100f, 160f, "right") + 100f, 0f)
        assertEquals(80f, ClockStyleMath.lineStart(160f, 160f, "right") + 160f, 0f)
        assertEquals(-50f, ClockStyleMath.lineStart(100f, 160f, "center"), 0f)
    }

    @Test fun middleStretchIsSymmetricAndPreservesTerminals() {
        for (stretch in listOf(1f, 1.68f, 2.8f, 4.2f)) {
            assertEquals(1f, ClockStyleMath.middleStretch(0f, stretch), 0.0001f)
            assertEquals(1f, ClockStyleMath.middleStretch(1f, stretch), 0.0001f)
            for (i in 0..100) {
                val t = i / 100f
                val value = ClockStyleMath.middleStretch(t, stretch)
                assertTrue(value >= 1f)
                assertEquals(value, ClockStyleMath.middleStretch(1f - t, stretch), 0.0001f)
            }
        }
        assertTrue(ClockStyleMath.middleStretch(0.5f, 2.8f) > 2.8f)
    }

    @Test fun gradientRetainsBothChosenRgbEndpointsAtEveryOpacity() {
        for (p in 0..100) {
            val start = ClockStyleMath.gradientTint(0xffb3dfff.toInt(), p)
            val end = ClockStyleMath.gradientTint(0xffa78bfa.toInt(), p)
            assertEquals(0xb3dfff, start and 0xffffff)
            assertEquals(0xa78bfa, end and 0xffffff)
            assertEquals(start ushr 24, end ushr 24)
        }
        assertEquals(255, ClockStyleMath.gradientTint(0xff123456.toInt(), 100) ushr 24)
        assertEquals(0, ClockStyleMath.gradientTint(0xff123456.toInt(), 0) ushr 24)
    }

    @Test fun oldConfigDefaultsRemainInlineCenteredAndSolid() {
        val config = LockConfig()
        assertEquals("inline", config.clockLayout)
        assertEquals("center", config.clockAlignment)
        assertEquals("smart", config.clockStretch)
        assertFalse(config.clockGradient)
        config.clockLayout = "bad"
        config.clockAlignment = "bad"
        config.clockStretch = "bad"
        config.clockGradientStart = "invalid"
        config.clockGradientEnd = "#12345678"
        config.sy = 9f
        config.clamp()
        assertEquals("inline", config.clockLayout)
        assertEquals("center", config.clockAlignment)
        assertEquals("smart", config.clockStretch)
        assertEquals("#b3dfff", config.clockGradientStart)
        assertEquals("#a78bfa", config.clockGradientEnd)
        assertEquals(4.2f, config.sy, 0f)
    }
}
