package com.oclock.liquidglass

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.roundToInt

data class AdaptiveColors(
    val isLight: Boolean,
    val uiInk: Int,
    val uiDim: Int,
    val glassBg: Int,
    val uiShadowColor: Int,
    val clockTop: Int,
    val clockTintTop: Int,
    val clockTintBot: Int,
    val clockShadowOp: Float,
    val clockShadowTopColor: Int
)

class AdaptiveTheme {
    private val inkCache = WallpaperInkCache()

    fun samplePresetDefaults(cfg: LockConfig): AdaptiveColors {
        return buildColors(InkContrast.Decision(cfg.wall != "daylight", false), cfg)
    }

    fun sample(wallKey: String, bmp: Bitmap, cfg: LockConfig): AdaptiveColors {
        // This cache depends ONLY on wallpaper identity. Scrolling, zooming, clock edits,
        // notification arrival and opening panels must never change foreground polarity.
        val decision = inkCache.forWallpaper(wallKey) {
            val tiny = Bitmap.createScaledBitmap(bmp, 32, 32, true)
            val pixels = IntArray(32 * 32)
            tiny.getPixels(pixels, 0, 32, 0, 0, 32, 32)
            if (tiny !== bmp) tiny.recycle()
            pixels
        }
        return buildColors(decision, cfg)
    }

    private fun buildColors(decision: InkContrast.Decision, cfg: LockConfig): AdaptiveColors {
        val light = !decision.white
        val uiInk = if (light) Color.BLACK else Color.WHITE
        val uiDim = uiInk // Keep secondary text opaque instead of losing it on mixed photos.
        val uiShadow = if (!decision.needsShadow) Color.TRANSPARENT
            else if (decision.white) 0xD9000000.toInt() else 0xD9FFFFFF.toInt()
        val glassBg = if (light) Color.argb(20, 255, 255, 255) else Color.argb(10, 255, 255, 255)
        val clockTop = if (cfg.color == "auto") uiInk else AppConstants.parseHexColor(cfg.color, uiInk)

        val p = (cfg.clockOpacity / 100f).coerceIn(0f, 1f)
        val shadowOp = if (cfg.clockGradient || p <= 0f) 0f else p * 0.24f

        val base = if (cfg.color == "auto") {
            if (light) Color.rgb(18, 24, 34) else Color.WHITE
        } else {
            AppConstants.parseHexColor(cfg.color, Color.WHITE)
        }
        val br = Color.red(base)
        val bg = Color.green(base)
        val bb = Color.blue(base)

        var tintTop: Int
        var tintBot: Int
        when {
            p <= 0.001f -> {
                tintTop = Color.TRANSPARENT
                tintBot = Color.TRANSPARENT
            }
            p >= 0.995f -> {
                tintTop = Color.rgb(br, bg, bb)
                tintBot = tintTop
            }
            else -> {
                val a1 = p
                val a2 = if (p < 0.72f) p * 0.45f else p * (0.45f + 0.55f * ((p - 0.72f) / 0.28f))
                tintTop = Color.argb((a1 * 255f).roundToInt().coerceIn(0, 255), br, bg, bb)
                tintBot = Color.argb((a2 * 255f).roundToInt().coerceIn(0, 255), br, bg, bb)
            }
        }

        if (cfg.clockGradient) {
            // A real two-colour tint, shared by AGSL, CPU fallback and transition ghosts.
            // Keep the chosen opacity uniform so the second endpoint does not disappear.
            fun endpoint(hex: String): Int {
                val c = AppConstants.parseHexColor(hex, Color.WHITE)
                return ClockStyleMath.gradientTint(c, cfg.clockOpacity)
            }
            tintTop = endpoint(cfg.clockGradientStart)
            tintBot = endpoint(cfg.clockGradientEnd)
        }

        return AdaptiveColors(
            isLight = light,
            uiInk = uiInk,
            uiDim = uiDim,
            glassBg = glassBg,
            uiShadowColor = uiShadow,
            clockTop = clockTop,
            clockTintTop = tintTop,
            clockTintBot = tintBot,
            clockShadowOp = shadowOp,
            clockShadowTopColor = clockTop
        )
    }
}
