package com.oclock.liquidglass

import kotlin.math.pow

/** WCAG linear-light contrast, independent of Android so the policy can be unit tested. */
internal object InkContrast {
    val DARK = 0xFF050608.toInt() // Opaque near-black, not transparent gray
    private val linear = DoubleArray(256) {
        val s = it / 255.0
        if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(color: Int): Double =
        0.2126 * linear[(color ushr 16) and 255] +
            0.7152 * linear[(color ushr 8) and 255] + 0.0722 * linear[color and 255]

    /** Protect the less readable quarter of a mixed photograph, not its global average. */
    fun score(samples: DoubleArray, white: Boolean): Double {
        val ink = if (white) 1.0 else luminance(DARK)
        val ratios = DoubleArray(samples.size) {
            val bg = samples[it]
            (maxOf(ink, bg) + 0.05) / (minOf(ink, bg) + 0.05)
        }
        ratios.sort()
        return ratios[ratios.size / 4]
    }

    fun chooseWhite(samples: DoubleArray, previous: Boolean?): Boolean {
        val lightScore = score(samples, true)
        val darkScore = score(samples, false)
        if (previous == null) return lightScore >= darkScore
        // A safety band prevents tiny wallpaper/scroll movements from flipping the ink.
        return if (previous) !(darkScore > lightScore * 1.20)
        else lightScore > darkScore * 1.20
    }
}
