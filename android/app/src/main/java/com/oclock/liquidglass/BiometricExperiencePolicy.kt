package com.oclock.liquidglass

/** An unknown sensor position is intentionally NOT inferred from a model/manufacturer string. */
internal object BiometricExperiencePolicy {
    enum class Placement { SYSTEM, LEFT_EDGE, RIGHT_EDGE, SCREEN }
    data class Anchor(val x: Float, val y: Float, val edge: Boolean)
    fun anchor(placement: Placement, x: Float, y: Float, calibrationRotation: Int, rotation: Int): Anchor {
        if (placement == Placement.SYSTEM || calibrationRotation != rotation) return Anchor(0.5f, 0.16f, false)
        val safeY = if (y.isFinite()) y.coerceIn(0.08f, 0.92f) else 0.5f
        return when (placement) {
            Placement.LEFT_EDGE -> Anchor(0f, safeY, true)
            Placement.RIGHT_EDGE -> Anchor(1f, safeY, true)
            Placement.SCREEN -> Anchor(if (x.isFinite()) x.coerceIn(0.08f, 0.92f) else 0.5f, safeY, false)
            Placement.SYSTEM -> Anchor(0.5f, 0.16f, false)
        }
    }
}

/** Once per visible lock session, not once per onResume/focus callback. */
internal class BiometricAutoUnlockGate {
    private var attempted = false
    fun claim(eligible: Boolean): Boolean {
        if (!eligible || attempted) return false
        attempted = true
        return true
    }
    fun suppress() { attempted = true }
    fun newSession() { attempted = false }
}
