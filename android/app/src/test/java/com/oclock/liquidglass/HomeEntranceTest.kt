package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HomeEntranceTest {

    @Test
    fun curveStartsAtZeroEndsExactlyAtRestAndOvershootsOnlySlightly() {
        assertEquals(0f, HomeEntrance.ease(0f), 1e-4f)
        assertEquals(1f, HomeEntrance.ease(1f), 0f)
        var peak = 0f
        var previous = 0f
        for (step in 0..100) {
            val value = HomeEntrance.ease(step / 100f)
            assertFalse(value.isNaN())
            assertTrue("never negative", value >= -1e-5f)
            assertTrue("never a wild overshoot", value <= 1.06f)
            peak = maxOf(peak, value)
            if (step < 40) assertTrue("the first 40% must climb, not stutter", value >= previous - 1e-4f)
            previous = value
        }
        assertTrue("a visible spring overshoot is what makes it feel alive", peak > 1.005f)
        assertTrue("but it stays subtle", peak < 1.04f)
    }

    @Test
    fun alphaScaleAndLiftReachTheirRestingValues() {
        assertEquals(0f, HomeEntrance.alpha(0f), 1e-4f)
        assertEquals(1f, HomeEntrance.alpha(1f), 1e-4f)
        assertEquals(0.88f, HomeEntrance.scale(0f), 1e-4f)
        assertEquals(1f, HomeEntrance.scale(1f), 1e-4f)
        assertEquals(24f, HomeEntrance.liftDp(0f), 1e-3f)
        assertEquals(0f, HomeEntrance.liftDp(1f), 1e-3f)
        assertEquals("nothing lifts the wrong way", 0f, HomeEntrance.liftDp(1.4f), 1e-3f)
        assertEquals("out of range is clamped", 1f, HomeEntrance.alpha(3f), 1e-4f)
    }

    @Test
    fun delayGrowsWithDistanceFromTheUnlockOrigin() {
        val near = HomeEntrance.delayMs(HomeEntrance.weight(20f, 20f, 20f, 20f, 400f, 700f))
        val mid = HomeEntrance.delayMs(HomeEntrance.weight(200f, 350f, 20f, 20f, 400f, 700f))
        val far = HomeEntrance.delayMs(HomeEntrance.weight(400f, 700f, 20f, 20f, 400f, 700f))
        assertTrue(near < mid)
        assertTrue(mid < far)
        assertTrue("cascade stays under a quarter second", far - near <= 200f)
        assertEquals(HomeEntrance.delayMs(0f), 24f, 1e-4f)
    }

    @Test
    fun weightsAreSymmetricAndBounded() {
        val a = HomeEntrance.weight(0f, 0f, 200f, 350f, 400f, 700f)
        val b = HomeEntrance.weight(400f, 700f, 200f, 350f, 400f, 700f)
        assertEquals(a, b, 1e-4f)
        for (x in 0..400 step 50) for (y in 0..700 step 100) {
            val w = HomeEntrance.weight(x.toFloat(), y.toFloat(), 200f, 350f, 400f, 700f)
            assertTrue(w in 0f..1f)
        }
        // A missing origin still yields an ordered, bounded sweep.
        val fallback = HomeEntrance.weight(300f, 600f, -1f, -1f, 400f, 700f)
        assertTrue(fallback in 0f..1f)
        assertTrue(fallback > HomeEntrance.weight(0f, 0f, -1f, -1f, 400f, 700f))
    }

    @Test
    fun progressReachesOneAndNeverRunsBackwards() {
        var previous = 0f
        for (ms in 0..900 step 10) {
            val p = HomeEntrance.progress(ms.toFloat(), 0.6f)
            assertTrue(p in 0f..1f)
            assertTrue(p >= previous - 1e-5f)
            previous = p
        }
        assertEquals(1f, HomeEntrance.progress(1200f, 1f), 0f)
        assertEquals("delay really delays", 0f, HomeEntrance.progress(10f, 1f), 0f)
    }

    @Test
    fun dragPreviewAlwaysStopsShortOfTheSettleAnimation() {
        for (w in listOf(0f, 0.25f, 0.5f, 1f)) {
            val local = HomeEntrance.previewLocal(1f, w)
            assertEquals(1f, local, 1e-4f)
            assertTrue(HomeEntrance.previewAlpha(local) <= HomeEntrance.PREVIEW_LIMIT + 1e-4f)
            assertTrue("settle must own the last stretch", HomeEntrance.previewAlpha(local) < 1f)
            assertTrue(HomeEntrance.previewScale(local) < 1f)
            assertTrue(HomeEntrance.previewLiftDp(local) >= 0f)
        }
        assertEquals(0f, HomeEntrance.previewAlpha(0f), 1e-4f)
        assertTrue(abs(HomeEntrance.previewLiftDp(0f) - 20f) < 1e-4f)
    }

    @Test
    fun staggeredItemsAllFinishWithinTheSameSettleWindow() {
        val lastFinish = HomeEntrance.delayMs(1f) + HomeEntrance.DURATION_MS
        assertTrue("the whole cascade must land under a second", lastFinish <= 1000f)
        assertTrue("and be long enough to read as a cascade", HomeEntrance.DURATION_MS >= 380f)
    }
}
