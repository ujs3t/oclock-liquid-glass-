package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.9.100 — 4 attempts, then a 30 second cooldown on the user's own password. */
class PasscodeAttemptPolicyTest {

    private val t0 = 1_000_000L

    @Test fun theFirstWrongEntryOnlyCostsAnAttempt() {
        val st = PasscodeAttemptPolicy.afterFailure(0, t0)
        assertEquals(1, st.failures)
        assertEquals(0L, st.lockedUntil)
        assertFalse(PasscodeAttemptPolicy.isLockedOut(t0, st.lockedUntil))
        assertEquals(3, PasscodeAttemptPolicy.attemptsLeft(st.failures))
    }

    @Test fun theFourthWrongEntryStartsTheThirtySecondCooldown() {
        var failures = 0
        var until = 0L
        repeat(3) {
            val st = PasscodeAttemptPolicy.afterFailure(failures, t0)
            failures = st.failures; until = st.lockedUntil
        }
        assertEquals(3, failures)
        val fourth = PasscodeAttemptPolicy.afterFailure(failures, t0)
        assertEquals(0, fourth.failures) // counter resets after the lockout
        assertEquals(t0 + PasscodeAttemptPolicy.COOLDOWN_MS, fourth.lockedUntil)
        assertTrue(PasscodeAttemptPolicy.isLockedOut(t0 + 1, fourth.lockedUntil))
        assertFalse(PasscodeAttemptPolicy.isLockedOut(fourth.lockedUntil, fourth.lockedUntil))
    }

    @Test fun theMessageCountsWholeSecondsRoundedUp() {
        val until = t0 + 30_000L
        assertEquals(30, PasscodeAttemptPolicy.remainingSeconds(t0, until))
        assertEquals(1, PasscodeAttemptPolicy.remainingSeconds(t0 + 29_400L, until))
        assertEquals(0, PasscodeAttemptPolicy.remainingSeconds(t0 + 30_000L, until))
        assertEquals(0, PasscodeAttemptPolicy.remainingSeconds(t0 + 60_000L, until))
    }

    @Test fun successClearsEverything() {
        val st = PasscodeAttemptPolicy.onSuccess()
        assertEquals(0, st.failures)
        assertEquals(0L, st.lockedUntil)
        assertEquals(PasscodeAttemptPolicy.MAX_ATTEMPTS, PasscodeAttemptPolicy.attemptsLeft(st.failures))
    }

    @Test fun attemptsNeverGoNegative() {
        assertEquals(0, PasscodeAttemptPolicy.attemptsLeft(99))
        assertEquals(PasscodeAttemptPolicy.MAX_ATTEMPTS, PasscodeAttemptPolicy.attemptsLeft(-3))
    }
}
