package com.oclock.liquidglass

import kotlin.math.ln
import kotlin.math.pow

/** One deterministic foreground decision for the entire wallpaper; no view coordinates or time. */
internal object InkContrast {
    val DARK = 0xFF000000.toInt()
    private val linear = DoubleArray(256) {
        val s = it / 255.0
        if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
    data class Decision(val white: Boolean, val needsShadow: Boolean)

    fun luminance(color: Int): Double =
        0.2126 * linear[(color ushr 16) and 255] +
            0.7152 * linear[(color ushr 8) and 255] + 0.0722 * linear[color and 255]

    fun contrast(luminance: Double, white: Boolean): Double =
        if (white) 1.05 / (luminance + 0.05) else (luminance + 0.05) / 0.05

    fun analyze(pixels: IntArray): Decision {
        require(pixels.isNotEmpty())
        val samples = DoubleArray(pixels.size) { luminance(pixels[it]) }
        // Geometric mean accounts for the whole photograph, not its brightest corner.
        val whiteScore = samples.sumOf { ln(contrast(it, true)) }
        val blackScore = samples.sumOf { ln(contrast(it, false)) }
        val white = whiteScore >= blackScore
        // A mixed image needs a contrasting halo even though the ink must stay fixed.
        val weakSamples = samples.count { contrast(it, white) < 4.5 }
        return Decision(white, weakSamples > samples.size * 0.05)
    }
}

/** Cache identity is the wallpaper, never view geometry, animation progress or UI configuration. */
internal class WallpaperInkCache {
    private var key: String? = null
    private var decision: InkContrast.Decision? = null

    fun forWallpaper(wallpaperKey: String, pixels: () -> IntArray): InkContrast.Decision {
        if (key != wallpaperKey || decision == null) {
            decision = InkContrast.analyze(pixels())
            key = wallpaperKey
        }
        return decision!!
    }
}
