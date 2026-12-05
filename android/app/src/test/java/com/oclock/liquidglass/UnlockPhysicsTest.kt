package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class UnlockPhysicsTest {

    private fun frame(p: Float) = UnlockMotion.sample(p)

    @Test
    fun lockedAndUnlockedEndpointsAreExact() {
        val locked = frame(0f)
        assertEquals(1f, locked.lockAlpha, 1e-4f)
        assertEquals(1f, locked.lockScale, 1e-4f)
        assertEquals(1f, locked.chromeAlpha, 1e-4f)
        assertEquals(0f, locked.homeAlpha, 1e-4f)
        assertEquals(UnlockMotion.HOME_RADIUS_DP, locked.homeRadiusDp, 1e-4f)
        assertEquals(0f, locked.iconCascade, 1e-4f)
        assertTrue("the home card starts slightly smaller", locked.homeScale < 0.95f)

        val unlocked = frame(1f)
        assertEquals(0f, unlocked.lockAlpha, 1e-4f)
        assertEquals(0f, unlocked.chromeAlpha, 1e-4f)
        assertEquals(1f, unlocked.homeAlpha, 1e-4f)
        assertEquals(1f, unlocked.homeScale, 1e-4f)
        assertEquals(0f, unlocked.homeRadiusDp, 1e-4f)
        assertEquals(1f, unlocked.iconCascade, 1e-4f)
        assertEquals(1f, unlocked.dockCascade, 1e-4f)
        assertEquals(0f, unlocked.dim, 1e-4f)
        assertEquals(0f, unlocked.homeLiftDp, 1e-4f)
    }

    @Test
    fun everyChannelIsMonotonicSoTheGestureHasNoPops() {
        var previous = frame(0f)
        var previousHome = previous.homeAlpha
        for (step in 1..200) {
            val current = frame(step / 200f)
            assertTrue("home must keep arriving", current.homeAlpha >= previousHome - 1e-5f)
            assertTrue("lock ink must only leave", current.lockAlpha <= previous.lockAlpha + 1e-5f)
            assertTrue("chrome only leaves", current.chromeAlpha <= previous.chromeAlpha + 1e-5f)
            assertTrue("radius only shrinks", current.homeRadiusDp <= previous.homeRadiusDp + 1e-4f)
            assertTrue("cascade only advances", current.iconCascade >= previous.iconCascade - 1e-5f)
            assertTrue("wallpaper only pushes in", current.wallZoomDelta >= previous.wallZoomDelta - 1e-5f)
            assertTrue("never below 1.0: a CENTER_CROP wallpaper must stay gap-free", current.wallZoomDelta >= 0f)
            // No single 0.5% step may move the scene by more than a few percent.
            assertTrue(abs(current.homeAlpha - previous.homeAlpha) < 0.05f)
            assertTrue(abs(current.homeScale - previous.homeScale) < 0.02f)
            previous = current
            previousHome = current.homeAlpha
        }
    }

    @Test
    fun reducedMotionKeepsACrossDissolveWithoutGeometry() {
        val start = UnlockMotion.sample(0f, reduceMotion = true)
        val end = UnlockMotion.sample(1f, reduceMotion = true)
        assertEquals(0f, start.homeAlpha, 1e-4f)
        assertEquals(1f, end.homeAlpha, 1e-4f)
        for (step in 0..20) {
            val f = UnlockMotion.sample(step / 20f, reduceMotion = true)
            assertEquals(1f, f.homeScale, 1e-4f)
            assertEquals(0f, f.homeRadiusDp, 1e-4f)
            assertEquals(0f, f.homeLiftDp, 1e-4f)
            assertEquals(0f, f.wallZoomDelta, 1e-4f)
            assertTrue(f.homeAlpha in 0f..1f && f.lockAlpha in 0f..1f)
        }
    }

    @Test
    fun commitUsesProgressVelocityOrDistance() {
        assertFalse(UnlockMotion.commits(0.10f, 0f, 10f))
        assertTrue(UnlockMotion.commits(UnlockMotion.COMMIT_PROGRESS, 0f, 10f))
        assertTrue("a fast flick commits from a short drag", UnlockMotion.commits(0.05f, -900f, 8f))
        assertTrue("a long deliberate drag commits", UnlockMotion.commits(0.05f, 0f, 200f))
        assertFalse("downward momentum never commits", UnlockMotion.commits(0.2f, 900f, 20f))
    }

    @Test
    fun springSettlesWithoutOvershootOrDrift() {
        val spring = UnlockSpring(stiffness = 210f, damping = 29f, initialValue = 0f)
        spring.retarget(1f)
        var previous = 0f
        var frames = 0
        while (!spring.atRest() && frames < 240) {
            val value = spring.step(1f / 60f)
            assertTrue("critically damped motion must not overshoot", value <= 1.0005f)
            assertTrue("motion must advance", value >= previous - 1e-5f)
            previous = value
            frames++
        }
        assertTrue("must settle inside one second", frames < 60)
        assertEquals(1f, spring.value, 0.001f)
    }

    @Test
    fun springKeepsReleaseMomentumInsteadOfRestarting() {
        val dragged = UnlockSpring(stiffness = 210f, damping = 29f, initialValue = 0.30f)
        dragged.retarget(1f)
        val withoutMomentum = dragged.step(1f / 60f)

        val flicked = UnlockSpring(stiffness = 210f, damping = 29f, initialValue = 0.30f)
        flicked.retarget(1f)
        flicked.kick(2.2f)
        val withMomentum = flicked.step(1f / 60f)

        assertTrue("velocity handoff must carry the finger's energy", withMomentum > withoutMomentum + 0.005f)
    }

    @Test
    fun frameRateChangesDoNotChangeTheDestination() {
        fun run(dt: Float): Float {
            val s = UnlockSpring(stiffness = 210f, damping = 29f, initialValue = 0f)
            s.retarget(1f)
            var elapsed = 0f
            while (elapsed < 1.2f) {
                s.step(dt)
                elapsed += dt
            }
            return s.value
        }
        val at60 = run(1f / 60f)
        val at30 = run(1f / 30f)
        assertEquals(at60, at30, 0.004f)
        assertEquals(1f, at60, 0.004f)
    }

    @Test
    fun springIsFiniteUnderExtremeInput() {
        val spring = UnlockSpring(stiffness = 210f, damping = 29f, initialValue = 0.5f)
        spring.retarget(1f)
        spring.kick(1e6f)
        repeat(120) {
            val v = spring.step(0.032f)
            assertFalse(v.isNaN())
            assertTrue(abs(v) < 100f)
        }
    }
}
