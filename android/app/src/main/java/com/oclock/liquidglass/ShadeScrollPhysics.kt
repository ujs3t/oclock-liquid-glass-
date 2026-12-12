package com.oclock.liquidglass

import kotlin.math.abs

/** Edge resistance consumes only movement left over AFTER native scrolling reaches a real edge. */
internal object ShadeScrollPhysics {
    fun edgePull(scrollY: Int, deltaY: Int, scrollRangeY: Int): Float {
        val proposed = scrollY.toLong() + deltaY
        val clamped = proposed.coerceIn(0L, scrollRangeY.coerceAtLeast(0).toLong())
        return (clamped - proposed).toFloat()
    }

    fun resist(current: Float, fingerDelta: Float, cap: Float): Float {
        require(cap > 0f)
        val value = current.coerceIn(-cap * 0.99f, cap * 0.99f)
        // Inverse the resistance before accumulating: don't re-compress the existing pull each move.
        val raw = cap * value / (cap - abs(value)) + fingerDelta * 0.54f
        return cap * raw / (cap + abs(raw))
    }
}
