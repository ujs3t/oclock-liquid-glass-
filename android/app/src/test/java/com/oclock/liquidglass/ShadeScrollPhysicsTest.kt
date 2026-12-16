package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ShadeScrollPhysicsTest {
    @Test fun noResistanceWhileContentCanScrollInTheRequestedDirection() {
        // At the first notification, swiping UP must scroll down, not pull the top edge.
        assertEquals(0f, ShadeScrollPhysics.edgePull(0, 60, 3000), 0f)
        // Every interior position and both directions are ordinary native scrolling.
        for (y in 100..2900 step 100) {
            assertEquals(0f, ShadeScrollPhysics.edgePull(y, 60, 3000), 0f)
            assertEquals(0f, ShadeScrollPhysics.edgePull(y, -60, 3000), 0f)
        }
        assertEquals(0f, ShadeScrollPhysics.edgePull(3000, -60, 3000), 0f)
    }

    @Test fun onlyUnconsumedDistanceAtARealEdgeBecomesRubber() {
        assertEquals(30f, ShadeScrollPhysics.edgePull(0, -30, 3000), 0f)
        assertEquals(-30f, ShadeScrollPhysics.edgePull(3000, 30, 3000), 0f)
        assertEquals(-20f, ShadeScrollPhysics.edgePull(2990, 30, 3000), 0f)
        assertEquals(20f, ShadeScrollPhysics.edgePull(10, -30, 3000), 0f)
        assertEquals(40f, ShadeScrollPhysics.edgePull(0, -40, 0), 0f)
    }

    @Test fun reversingDirectionImmediatelyLeavesTheEdge() {
        // Resistance never consumes a reversed drag just because an old spring is still visible.
        assertEquals(0f, ShadeScrollPhysics.edgePull(0, 50, 3000), 0f)
        assertEquals(0f, ShadeScrollPhysics.edgePull(3000, -50, 3000), 0f)
    }

    @Test fun resistanceIsSmoothBoundedAndIndependentOfMoveEventBatching() {
        var pull = 0f
        repeat(20) {
            val next = ShadeScrollPhysics.resist(pull, 5f, 118f)
            assertTrue(next > pull)
            assertTrue(next < 118f)
            pull = next
        }
        assertEquals(ShadeScrollPhysics.resist(0f, 100f, 118f), pull, 0.001f)
        assertEquals(-pull, ShadeScrollPhysics.resist(0f, -100f, 118f), 0.001f)
        assertTrue(abs(ShadeScrollPhysics.resist(0f, 100_000f, 118f)) < 118f)
    }

    @Test fun largeNativeDeltasDoNotOverflowTheEdgeCalculation() {
        assertTrue(ShadeScrollPhysics.edgePull(Int.MAX_VALUE - 5, 100, Int.MAX_VALUE) < 0f)
    }
}
