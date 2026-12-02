package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class BiometricExperiencePolicyTest {
    @Test fun unavailableOrBusyContextsDoNotConsumeTheAutomaticAttempt() {
        val gate = BiometricAutoUnlockGate()
        repeat(20) { assertFalse(gate.claim(false)) }
        assertTrue(gate.claim(true))
        repeat(100) { assertFalse(gate.claim(true)) }
    }
    @Test fun cancellationFocusAndResumeCannotLoopUntilANewVisibleLockSession() {
        val gate = BiometricAutoUnlockGate()
        assertTrue(gate.claim(true))
        repeat(100) { assertFalse(gate.claim(true)) }
        gate.newSession()
        assertTrue(gate.claim(true))
        gate.newSession()
        gate.suppress()
        assertFalse(gate.claim(true))
    }
    @Test fun automaticModeHasANeutralOriginNotAFabricatedSensorCoordinate() {
        val origin = BiometricExperiencePolicy.anchor(BiometricExperiencePolicy.Placement.SYSTEM, 0.8f, 0.9f, 0, 0)
        assertEquals(0.5f, origin.x, 0f)
        assertEquals(0.16f, origin.y, 0f)
        assertFalse(origin.edge)
    }
    @Test fun userCalibratedEdgesFollowTheCorrectSideAndSavedHeight() {
        val left = BiometricExperiencePolicy.anchor(BiometricExperiencePolicy.Placement.LEFT_EDGE, 0.8f, 0.37f, 0, 0)
        val right = BiometricExperiencePolicy.anchor(BiometricExperiencePolicy.Placement.RIGHT_EDGE, 0.2f, 0.61f, 0, 0)
        assertEquals(0f, left.x, 0f)
        assertEquals(0.37f, left.y, 0f)
        assertEquals(1f, right.x, 0f)
        assertEquals(0.61f, right.y, 0f)
        assertTrue(left.edge && right.edge)
    }
    @Test fun screenCalibrationIsClampedAndRotationMismatchFallsBackToNeutral() {
        val screen = BiometricExperiencePolicy.anchor(BiometricExperiencePolicy.Placement.SCREEN, -1f, 9f, 0, 0)
        assertEquals(0.08f, screen.x, 0f)
        assertEquals(0.92f, screen.y, 0f)
        assertFalse(screen.edge)
        val rotated = BiometricExperiencePolicy.anchor(BiometricExperiencePolicy.Placement.RIGHT_EDGE, 1f, 0.6f, 0, 1)
        assertEquals(BiometricExperiencePolicy.Anchor(0.5f, 0.16f, false), rotated)
        val corrupt = BiometricExperiencePolicy.anchor(BiometricExperiencePolicy.Placement.SCREEN, Float.NaN, Float.POSITIVE_INFINITY, 0, 0)
        assertEquals(BiometricExperiencePolicy.Anchor(0.5f, 0.5f, false), corrupt)
    }
}
