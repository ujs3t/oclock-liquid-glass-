package com.oclock.liquidglass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Refracted liquid-glass capsule for the switch thumb, faithful to the kube.io reference.
 *
 * The reference (liquid-glass-switch.html) uses an SVG filter as backdrop-filter:
 *  1. feDisplacementMap (displacement map PNG, R=X G=Y) bends the backdrop behind the thumb.
 *  2. feColorMatrix saturates the displaced backdrop.
 *  3. A specular map PNG is composited in (specular_saturated masked by specular layer,
 *     then specular_faded blended over) — this produces the curved internal capsule highlight.
 *
 * This painter reproduces that pipeline on Android: it samples the blurred wallpaper backdrop
 * (and the track) displaced by the same displacement map, then composites the same specular map.
 * The result is the real "liquid glass" refraction with the reference's internal capsule curvature.
 */
class LiquidGlassSwitchPainter(
    private val backdrop: LiquidGlassShaders.BackdropState,
    @Suppress("unused") private val perf: PerfMonitor
) {
    private data class Maps(
        val disp: Bitmap,
        val spec: Bitmap,
        val dispPixels: IntArray,
        val specPixels: IntArray,
        val w: Int,
        val h: Int
    )

    @Volatile private var maps: Maps? = null
    private var outBitmap: Bitmap? = null
    private var outPixels: IntArray? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private fun ensureMaps(context: Context): Maps? {
        maps?.let { return it }
        synchronized(this) {
            maps?.let { return it }
            try {
                val opts = BitmapFactory.Options().apply { inScaled = false; inPremultiplied = false }
                val disp = context.assets.open("glass/switch_displacement.png").use {
                    BitmapFactory.decodeStream(it, null, opts)
                } ?: return null
                val spec = context.assets.open("glass/switch_specular.png").use {
                    BitmapFactory.decodeStream(it, null, opts)
                } ?: return null
                val w = disp.width
                val h = disp.height
                val dispPixels = IntArray(w * h)
                val specPixels = IntArray(w * h)
                disp.getPixels(dispPixels, 0, w, 0, 0, w, h)
                spec.getPixels(specPixels, 0, w, 0, 0, w, h)
                val m = Maps(disp, spec, dispPixels, specPixels, w, h)
                maps = m
                return m
            } catch (_: Throwable) {
                return null
            }
        }
    }

    /**
     * Draw the displaced+specular capsule content.
     *
     * @param displacementScaleRefPx MAX_DISPLACEMENT * ratioSpring.x (in reference pixels, 0..55.65)
     * @param originX/originY screen-space origin of [view] relative to the backdrop root.
     */
    fun draw(
        view: View,
        canvas: Canvas,
        capsuleLeft: Float, capsuleTop: Float, capsuleW: Float, capsuleH: Float, capR: Float,
        trackLeft: Float, trackTop: Float, trackW: Float, trackH: Float, trackR: Float, trackColor: Int,
        thumbScale: Float,
        displacementScaleRefPx: Float,
        originX: Float, originY: Float
    ): Boolean {
        val m = ensureMaps(view.context) ?: return false
        val outW = capsuleW.roundToInt().coerceAtLeast(2)
        val outH = capsuleH.roundToInt().coerceAtLeast(2)

        // Reuse buffers.
        var out = outBitmap
        if (out == null || out.width != outW || out.height != outH) {
            out?.recycle()
            out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            outBitmap = out
            outPixels = IntArray(outW * outH)
        }
        val pixels = outPixels ?: return false

        val backBmp = backdrop.blurredBitmap ?: backdrop.wallBitmap
        val hasBackdrop = backBmp != null && !backBmp.isRecycled
        val bw = backBmp?.width ?: 1
        val bh = backBmp?.height ?: 1
        val backLeft: Float
        val backTop: Float
        val backScaleX: Float
        val backScaleY: Float
        if (backBmp === backdrop.blurredBitmap && backdrop.blurredBitmap != null) {
            backLeft = backdrop.blurredLeft
            backTop = backdrop.blurredTop
            backScaleX = backdrop.blurredScaleX
            backScaleY = backdrop.blurredScaleY
        } else {
            backLeft = backdrop.wallLeft
            backTop = backdrop.wallTop
            backScaleX = backdrop.wallScaleX
            backScaleY = backdrop.wallScaleY
        }
        // Read backdrop pixels once for the region we may sample (cheap for the small size).
        // We sample per-pixel with bounds checks instead of bulk-copying a big region.
        val backPixels: IntArray?
        val backPw: Int
        val backPh: Int
        if (hasBackdrop && backBmp != null) {
            backPw = bw
            backPh = bh
            // Cache a full read is too big; we'll sample via getPixels row-wise isn't either.
            // Instead, read the whole backdrop bitmap pixels (blurred bitmap is small, ~240x426).
            val cached = backdropPixelCache
            if (cached == null || cached.bitmap !== backBmp || cached.w != backPw || cached.h != backPh) {
                val arr = IntArray(backPw * backPh)
                backBmp.getPixels(arr, 0, backPw, 0, 0, backPw, backPh)
                backdropPixelCache = BackdropCache(backBmp, arr, backPw, backPh)
                backPixels = arr
            } else {
                backPixels = cached.pixels
            }
        } else {
            backPixels = null
            backPw = 0
            backPh = 0
        }

        // Reference geometry (kube.io): thumb is 146x92 ref px.
        val refW = 146f
        val refH = 92f
        val dispScaleX = displacementScaleRefPx * (capsuleW / refW)
        val dispScaleY = displacementScaleRefPx * (capsuleH / refH)

        val mapW = m.w
        val mapH = m.h
        val dispP = m.dispPixels
        val specP = m.specPixels

        // Per-pixel: displace -> saturate -> specular composite (kube.io filter pipeline).
        for (y in 0 until outH) {
            val v = (y + 0.5f) / outH
            val mapY = min(mapH - 1, max(0, (v * mapH).toInt()))
            val rowOff = y * outW
            val mapRowOff = mapY * mapW
            val localY = y + 0.5f
            val screenBaseY = originY + capsuleTop + localY

            for (x in 0 until outW) {
                val u = (x + 0.5f) / outW
                val mapX = min(mapW - 1, max(0, (u * mapW).toInt()))
                val mi = mapRowOff + mapX

                val dispC = dispP[mi]
                val rCh = ((dispC ushr 16) and 0xFF) / 255f
                val gCh = ((dispC ushr 8) and 0xFF) / 255f
                val dx = (rCh - 0.5f) * dispScaleX
                val dy = (gCh - 0.5f) * dispScaleY

                val screenX = originX + capsuleLeft + (x + 0.5f) + dx
                val screenY = screenBaseY + dy

                // Map screen -> local (for track hit test).
                val srcLocalX = screenX - originX
                val srcLocalY = screenY - originY

                // Sample blurred backdrop (the "SourceGraphic" behind the thumb).
                var sr = 18; var sg = 20; var sb = 28; var sa = 255
                if (backPixels != null && backScaleX != 0f && backScaleY != 0f) {
                    val bx = ((screenX - backLeft) / backScaleX).toInt()
                    val by = ((screenY - backTop) / backScaleY).toInt()
                    val sx = bx.coerceIn(0, backPw - 1)
                    val sy = by.coerceIn(0, backPh - 1)
                    val bp = backPixels[sy * backPw + sx]
                    sa = (bp ushr 24) and 0xFF
                    sr = (bp ushr 16) and 0xFF
                    sg = (bp ushr 8) and 0xFF
                    sb = bp and 0xFF
                }

                // Composite the track over the backdrop at the displaced point.
                if (pointInRoundRect(srcLocalX, srcLocalY, trackLeft, trackTop, trackW, trackH, trackR)) {
                    val ta = ((trackColor ushr 24) and 0xFF) / 255f
                    val tr = (trackColor ushr 16) and 0xFF
                    val tg = (trackColor ushr 8) and 0xFF
                    val tb = trackColor and 0xFF
                    val inv = 1f - ta
                    sr = (tr * ta + sr * inv).roundToInt().coerceIn(0, 255)
                    sg = (tg * ta + sg * inv).roundToInt().coerceIn(0, 255)
                    sb = (tb * ta + sb * inv).roundToInt().coerceIn(0, 255)
                    sa = 255
                }

                // displaced (unsaturated) = base
                val baseR = sr
                val baseG = sg
                val baseB = sb
                val baseA = sa / 255f

                // displaced_saturated (feColorMatrix saturate=6)
                val lum = 0.2126f * sr + 0.7152f * sg + 0.0722f * sb
                val satMul = 6f
                val satR = (lum + (sr - lum) * satMul).roundToInt().coerceIn(0, 255)
                val satG = (lum + (sg - lum) * satMul).roundToInt().coerceIn(0, 255)
                val satB = (lum + (sb - lum) * satMul).roundToInt().coerceIn(0, 255)

                // specular layer from the reference map (defines the internal capsule curvature).
                val spec = specP[mi]
                val specA = ((spec ushr 24) and 0xFF) / 255f
                val specR = (spec ushr 16) and 0xFF
                val specG = (spec ushr 8) and 0xFF
                val specB = spec and 0xFF

                // specular_saturated = displaced_saturated IN specular_layer
                val ssA = baseA * specA
                // blend(specular_saturated over displaced) -> withSaturation
                var r1 = satR * ssA + baseR * (1f - ssA)
                var g1 = satG * ssA + baseG * (1f - ssA)
                var b1 = satB * ssA + baseB * (1f - ssA)
                var a1 = ssA + baseA * (1f - ssA)

                // specular_faded = specular_layer with alpha slope 0.5, blended over withSaturation
                val sfA = specA * 0.5f
                val outA = sfA + a1 * (1f - sfA)
                val outR: Float
                val outG: Float
                val outB: Float
                if (outA > 0.0001f) {
                    outR = specR * sfA + r1 * (1f - sfA)
                    outG = specG * sfA + g1 * (1f - sfA)
                    outB = specB * sfA + b1 * (1f - sfA)
                } else {
                    outR = 0f; outG = 0f; outB = 0f
                }

                pixels[rowOff + x] = ((outA.coerceIn(0f, 1f) * 255f).roundToInt() shl 24) or
                    (outR.roundToInt().coerceIn(0, 255) shl 16) or
                    (outG.roundToInt().coerceIn(0, 255) shl 8) or
                    outB.roundToInt().coerceIn(0, 255)
            }
        }

        out.setPixels(pixels, 0, outW, 0, 0, outW, outH)
        canvas.drawBitmap(out, null, RectF(capsuleLeft, capsuleTop, capsuleLeft + capsuleW, capsuleTop + capsuleH), paint)
        return true
    }

    private data class BackdropCache(val bitmap: Bitmap, val pixels: IntArray, val w: Int, val h: Int)
    @Volatile private var backdropPixelCache: BackdropCache? = null

    private fun pointInRoundRect(px: Float, py: Float, left: Float, top: Float, w: Float, h: Float, r: Float): Boolean {
        if (px < left || px > left + w || py < top || py > top + h) return false
        val rr = r.coerceAtMost(min(w, h) / 2f)
        val innerLeft = left + rr
        val innerRight = left + w - rr
        val innerTop = top + rr
        val innerBottom = top + h - rr
        if (px >= innerLeft && px <= innerRight) return true
        if (py >= innerTop && py <= innerBottom) return true
        val cx = when {
            px < innerLeft -> innerLeft
            px > innerRight -> innerRight
            else -> px
        }
        val cy = when {
            py < innerTop -> innerTop
            py > innerBottom -> innerBottom
            else -> py
        }
        val dx = px - cx
        val dy = py - cy
        return dx * dx + dy * dy <= rr * rr
    }

    private fun withAlpha(color: Int, f: Float): Int =
        Color.argb(
            (Color.alpha(color) * f).roundToInt().coerceIn(0, 255),
            Color.red(color), Color.green(color), Color.blue(color)
        )
}
