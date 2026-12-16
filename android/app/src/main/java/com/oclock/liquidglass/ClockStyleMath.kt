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

    fun previewScale(size: Float, sx: Float, sy: Float, baseSize: Float, baseSx: Float, baseSy: Float,
        inkW: Float, inkH: Float, maxW: Float, maxH: Float): Pair<Float, Float> {
        val x = size / baseSize.coerceAtLeast(1f) * sx / baseSx.coerceAtLeast(0.1f)
        val y = size / baseSize.coerceAtLeast(1f) * sy / baseSy.coerceAtLeast(0.1f)
        val fit = minOf(1f, maxW / maxOf(1f, inkW * x), maxH / maxOf(1f, inkH * y))
        return x * fit to y * fit
    }

    fun resizeFromDown(size: Float, sy: Float, width: Float, height: Float,
        maxW: Float, maxH: Float, dx: Float, dy: Float, horizontal: Boolean, vertical: Boolean,
        west: Boolean, north: Boolean): Pair<Float, Float> {
        if (dx == 0f && dy == 0f) return size to sy
        val widthRatio = if (horizontal) (1f + dx * (if (west) -2f else 2f) / width.coerceAtLeast(1f))
            .coerceIn(minOf(1f, 56f / size), maxOf(1f, minOf(420f / size, maxW / width.coerceAtLeast(1f)))) else 1f
        val nextSize = size * widthRatio
        val heightRatio = if (vertical) (1f + dy * (if (north) -1f else 1f) / height.coerceAtLeast(1f)) else 1f
        val nextSy = (sy * heightRatio / (if (vertical) widthRatio else 1f))
            .coerceIn(minOf(1f, sy), maxOf(sy, minOf(4.2f, sy * maxH / (height * widthRatio).coerceAtLeast(1f))))
        return nextSize to nextSy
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
