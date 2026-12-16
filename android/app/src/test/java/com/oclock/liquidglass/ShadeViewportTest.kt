package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class ShadeViewportTest {
    @Test fun emptyListAndViewportOutsideList() {
        assertTrue(ShadeViewport.range(0, 0f, 900f, { error("empty") }, { error("empty") }).isEmpty())
        assertTrue(ShadeViewport.range(10, 2000f, 3000f, { it * 100 }, { it * 100 + 90 }).isEmpty())
        assertTrue(ShadeViewport.range(10, -900f, -1f, { it * 100 }, { it * 100 + 90 }).isEmpty())
    }

    @Test fun includesPartialRowsAtBothEdges() {
        assertEquals(2..5, ShadeViewport.range(20, 250f, 530f, { it * 100 }, { it * 100 + 90 }))
        assertEquals(0..0, ShadeViewport.range(1, 0f, 300f, { 0 }, { 90 }))
    }

    @Test fun variableHeightRowsMatchExhaustiveVisibility() {
        val random = Random(42)
        val top = IntArray(2000)
        val bottom = IntArray(2000)
        var y = 0
        for (i in top.indices) {
            top[i] = y
            bottom[i] = y + random.nextInt(50, 220)
            y = bottom[i] + 10
        }
        repeat(300) {
            val scroll = random.nextInt(-500, y + 500).toFloat()
            val last = scroll + 900f
            val expected = top.indices.filter { bottom[it] >= scroll && top[it] <= last }
            val actual = ShadeViewport.range(top.size, scroll, last, { top[it] }, { bottom[it] }).toList()
            assertEquals(expected, actual)
        }
    }

    @Test fun twentyThousandNotificationsDoNotBecomeTwentyThousandPerFrameUpdates() {
        var probes = 0
        val range = ShadeViewport.range(20_000, 1_000_000f, 1_001_000f,
            { probes++; it * 100 }, { probes++; it * 100 + 90 })
        assertEquals(10_000..10_010, range)
        assertTrue("lookup probes=$probes", probes <= 32)
        assertEquals(11, range.count())
    }
}
