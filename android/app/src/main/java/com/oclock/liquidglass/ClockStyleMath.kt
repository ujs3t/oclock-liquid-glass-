package com.oclock.liquidglass

import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** Platform-independent style helpers shared by the live clock and tests. */
object ClockStyleMath {
    fun timeLines(hourOfDay: Int, minute: Int, hour24: Boolean, leadingZero: Boolean, stacked: Boolean): List<String> {
        val h = if (hour24) hourOfDay else ((hourOfDay + 11) % 12) + 1
        val hs = if (leadingZero || stacked) h.toString().padStart(2, '0') else h.toString()
        val ms = minute.toString().padStart(2, '0')
        return if (stacked) listOf(hs, ms) else listOf("$hs:$ms")
    }

    fun gradientTint(rgb: Int, opacity: Int): Int {
        val alpha = (opacity.coerceIn(0, 100) * 255f / 100f).let { it.roundToInt() }
        return (alpha shl 24) or (rgb and 0x00ffffff)
    }

    // Extra height is concentrated in the middle; caps and terminals stay intact.
    fun middleStretch(rowFraction: Float, stretch: Float): Float {
        val bell = max(0f, 1f - kotlin.math.abs(rowFraction * 2f - 1f)).pow(2f)
        return 1f + (stretch - 1f) * 3f * bell
    }

    fun lineStart(lineWidth: Float, maxWidth: Float, alignment: String): Float = when (alignment) {
        "left" -> -maxWidth * 0.5f
        "right" -> maxWidth * 0.5f - lineWidth
        else -> -lineWidth * 0.5f
    }
}
