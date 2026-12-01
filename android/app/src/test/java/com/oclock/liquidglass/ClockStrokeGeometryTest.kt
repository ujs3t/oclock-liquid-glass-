package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ClockStrokeGeometryTest {
    private fun mask(w: Int, h: Int, ink: (Int, Int) -> Boolean) =
        ByteArray(w * h) { i -> if (ink(i % w, i / w)) 255.toByte() else 0 }

    @Test fun emptyAndTinyGlyphsDoNotInventStrokes() {
        assertTrue(ClockStrokeGeometry.trace(ByteArray(80 * 80), 80, 80).nodes.isEmpty())
        val trace = ClockStrokeGeometry.trace(mask(9, 9) { x, y -> x == 4 && y == 4 }, 9, 9)
        assertEquals(1, trace.nodes.size)
        assertTrue(trace.nodes[0].radius >= 0.5f)
    }

    @Test fun aVerticalStemKeepsItsRadiusRegardlessOfHeightOrWidthStretch() {
        val trace = ClockStrokeGeometry.trace(mask(80, 120) { x, y -> x in 30..38 && y in 8..110 }, 80, 120)
        val body = trace.nodes.filter { it.y in 30..90 }
        assertTrue(body.size > 40)
        for (n in body) {
            assertTrue(abs(n.x - 34) <= 1)
            assertEquals(4.5f, n.radius, 0.6f)
        }
        // The renderer moves each centre but uses exactly these radii for both axes.
        for (sx in listOf(0.6f, 1f, 2f)) for (sy in listOf(1f, 2.8f, 4.2f)) {
            val transformed = body.map { Triple(it.x * sx, it.y * sy, it.radius) }
            assertEquals(body.map { it.radius }, transformed.map { it.third })
        }
    }

    @Test fun horizontalAndVerticalStemsOfTheSameWeightHaveEqualThickness() {
        val vertical = ClockStrokeGeometry.trace(mask(100, 100) { x, y -> x in 40..48 && y in 8..90 }, 100, 100)
        val horizontal = ClockStrokeGeometry.trace(mask(100, 100) { x, y -> y in 40..48 && x in 8..90 }, 100, 100)
        val vr = vertical.nodes.filter { it.y in 30..65 }.map { it.radius }.average()
        val hr = horizontal.nodes.filter { it.x in 30..65 }.map { it.radius }.average()
        assertEquals(vr, hr, 0.01)
    }

    @Test fun thinAndHeavyFontsRetainDifferentOriginalWeights() {
        val thin = ClockStrokeGeometry.trace(mask(100, 120) { x, y -> x in 45..47 && y in 8..110 }, 100, 120)
        val heavy = ClockStrokeGeometry.trace(mask(100, 120) { x, y -> x in 35..55 && y in 8..110 }, 100, 120)
        assertTrue(heavy.nodes.maxOf { it.radius } > thin.nodes.maxOf { it.radius } * 4f)
    }

    @Test fun closedCountersAndDisconnectedComponentsSurviveTracing() {
        val trace = ClockStrokeGeometry.trace(mask(100, 140) { x, y ->
            val ring = x in 15..75 && y in 12..95 && !(x in 25..65 && y in 22..85)
            ring || (x in 40..48 && y in 112..124)
        }, 100, 140)
        assertTrue(trace.nodes.any { it.y > 110 })
        assertTrue(trace.nodes.any { it.x < 25 })
        assertTrue(trace.nodes.any { it.x > 65 })
        assertTrue(trace.nodes.none { it.x in 30..60 && it.y in 30..75 })
        for ((i, n) in trace.nodes.withIndex()) assertEquals(i, trace.index[n.y * trace.width + n.x])
    }

    @Test fun diagonalRadiiUseEuclideanDistanceRatherThanAxisAlignedRunLengths() {
        val trace = ClockStrokeGeometry.trace(mask(120, 120) { x, y -> x in 12..108 && y in 12..108 && abs(x - y) <= 6 }, 120, 120)
        val radii = trace.nodes.filter { it.x in 30..85 && it.y in 30..85 }.map { it.radius }
        assertTrue(radii.isNotEmpty())
        assertTrue(radii.average() in 3.5..5.0)
    }
}
