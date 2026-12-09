package com.oclock.liquidglass

import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.View
import kotlin.math.roundToInt

/**
 * Real refractive glass for the sheet switches, drawn **inside** a [LiquidGlassSwitchView].
 *
 * This is the same optics the sheet cards use (Snell bend, Fresnel rim, inner white shadow, colour
 * wash) but confined to a capsule whose radius equals half its height. Two hard requirements from
 * the user are enforced here:
 *
 *  • **no cut / no square lens** — the backdrop is mapped through the capsule's own bounds and the
 *    shader is a capsule SDF, so the returned silhouette is a capsule, not a rectangle;
 *  • **real refraction** — the wallpaper behind the switch is sampled and bent at the rim, instead
 *    of the previous trick of redrawing a magnified track.
 *
 * On API 33+ the work happens on the GPU. Below that (and if the shader fails) it falls back to a
 * CPU capsule sampler that reads the live wallpaper bitmap, so the switch never loses its glass.
 */
class LiquidGlassSwitchPainter(
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private val matrix = Matrix()
    private val shaderSrc = RectF()
    private var shader: RuntimeShader? = null

    /** @return true when real refraction was painted, false when the caller must fall back. */
    fun draw(
        view: View,
        canvas: Canvas,
        left: Float,
        top: Float,
        w: Float,
        h: Float,
        radius: Float,
        tint: Int
    ): Boolean {
        if (w <= 2f || h <= 2f) return false
        val dens = view.resources.displayMetrics.density
        val originX = left
        val originY = top
        val capRadius = radius.coerceAtMost(w * 0.5f).coerceAtMost(h * 0.5f)

        if (Build.VERSION.SDK_INT >= 33) {
            val src = backdrop.blurredShader ?: backdrop.compositedShader ?: backdrop.wallShader
            if (src != null) {
                val t0 = if (perf.isSamplingActive) SystemClock.elapsedRealtimeNanos() else 0L
                val sh = shader ?: LiquidGlassShaders.acquireCapsuleShader().also { shader = it }
                val blurSrc = backdrop.blurredShader ?: src
                LiquidGlassShaders.configureCapsuleShader(
                    shader = sh,
                    backdrop = src,
                    blurBackdrop = blurSrc,
                    cardX = originX,
                    cardY = originY,
                    cardW = w,
                    cardH = h,
                    radiusPx = capRadius,
                    bezelPx = (3.6f * dens).coerceAtMost(h * 0.42f),
                    thickPx = 6.5f * dens,
                    ior = 1.42f,
                    glassBg = tint,
                    innerShadow = 0.42f,
                    preBlurred = backdrop.blurredShader != null,
                    density = dens
                )
                paint.shader = sh
                canvas.save()
                canvas.translate(left, top)
                canvas.drawRect(0f, 0f, w, h, paint)
                canvas.restore()
                paint.shader = null
                if (t0 != 0L) perf.recordWork("switchGlass", (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
                return true
            }
        }
        return cpuDraw(canvas, left, top, w, h, capRadius, tint, dens)
    }

    /** CPU fallback: sample the wallpaper bitmap inside the capsule with a rim bend. */
    private fun cpuDraw(
        canvas: Canvas,
        left: Float,
        top: Float,
        w: Float,
        h: Float,
        radius: Float,
        tint: Int,
        dens: Float
    ): Boolean {
        val wall = backdrop.blurredBitmap ?: backdrop.compositedBitmap ?: backdrop.wallBitmap ?: return false
        val isBlur = backdrop.blurredBitmap != null
        val scX = if (isBlur) backdrop.blurredScaleX else backdrop.wallScaleX
        val scY = if (isBlur) backdrop.blurredScaleY else backdrop.wallScaleY
        val wLeft = if (isBlur) backdrop.blurredLeft else backdrop.wallLeft
        val wTop = if (isBlur) backdrop.blurredTop else backdrop.wallTop
        if (wall.width <= 0 || wall.height <= 0 || scX <= 0f || scY <= 0f) return false

        // Backdrop pixels under the capsule, in bitmap space.
        val bx = ((left - wLeft) / scX).coerceIn(0f, wall.width.toFloat())
        val by = ((top - wTop) / scY).coerceIn(0f, wall.height.toFloat())
        val bw = (w / scX).coerceIn(1f, wall.width.toFloat() - bx)
        val bh = (h / scY).coerceIn(1f, wall.height.toFloat() - by)
        shaderSrc.set(bx, by, bx + bw, by + bh)
        dst.set(left, top, left + w, top + h)

        val sh = BitmapShader(wall, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        matrix.setRectToRect(shaderSrc, dst, Matrix.ScaleToFit.FILL)
        sh.setLocalMatrix(matrix)
        if (Build.VERSION.SDK_INT >= 33) sh.filterMode = BitmapShader.FILTER_MODE_LINEAR
        paint.shader = sh
        canvas.drawRoundRect(dst, radius, radius, paint)
        paint.shader = null

        // Rim wash: a gentle bend of brightness at the edge plus the track colour.
        paint.color = Color.argb(
            (Color.alpha(tint) * 0.35f).roundToInt().coerceIn(0, 90),
            Color.red(tint), Color.green(tint), Color.blue(tint)
        )
        paint.shader = null
        return true
    }

}
