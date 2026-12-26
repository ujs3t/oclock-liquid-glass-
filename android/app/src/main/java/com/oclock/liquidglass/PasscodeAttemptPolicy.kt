package com.oclock.liquidglass

/**
 * v1.9.100 — the user's own password again (no fingerprint, no system prompt), but with a real
 * attempt budget: 4 wrong entries lock the entry for 30 seconds.
 *
 * Pure arithmetic so the rule is unit-tested on the JVM; the activity persists the two numbers
 * (`failures`, `lockedUntil`) in SharedPreferences so restarting the app does not reset them.
 */
internal object PasscodeAttemptPolicy {
    const val MAX_ATTEMPTS = 4
    const val COOLDOWN_MS = 30_000L

    data class State(val failures: Int, val lockedUntil: Long)

    fun isLockedOut(now: Long, lockedUntil: Long): Boolean = now < lockedUntil

    /** Whole seconds left, rounded up — what the message shows. */
    fun remainingSeconds(now: Long, lockedUntil: Long): Int {
        val left = lockedUntil - now
        if (left <= 0L) return 0
        return ((left + 999L) / 1000L).toInt()
    }

    /**
     * One wrong password: on the 4th failure the entry is closed for 30 s and the counter resets,
     * so the display never goes past "0 محاولات متبقية".
     */
    fun afterFailure(failures: Int, now: Long): State {
        val next = failures.coerceAtLeast(0) + 1
        return if (next >= MAX_ATTEMPTS) State(0, now + COOLDOWN_MS) else State(next, 0L)
    }

    /** Attempts still allowed before the cooldown starts. */
    fun attemptsLeft(failures: Int): Int = (MAX_ATTEMPTS - failures.coerceAtLeast(0)).coerceAtLeast(0)

    /** A correct password clears the budget and any cooldown. */
    fun onSuccess(): State = State(0, 0L)
}
