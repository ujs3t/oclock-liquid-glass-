package com.oclock.liquidglass

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.roundToInt

/**
 * The refracted **track end** inside a glass switch capsule.
 *
 * The switch view has already clipped to the capsule, so this only has to paint what is seen
 * through the glass: the end of the track, magnified by [lens] around its own edge, exactly like
 * the kube.io reference where the capsule acts as a lens over the rail it sits on.
 *
 * It never paints a rectangle and never paints outside the capsule, which is what removes both the
 * "square lens" and the hard vertical cut seen in the previous builds.
 */
class LiquidGlassSwitchPainter(
    @Suppress("unused") private val backdrop: LiquidGlassShaders.BackdropState,
    @Suppress("unused") private val perf: PerfMonitor
) {
    private companion object {
        const val EDGE_STEPS = 6
    }

    /** The capsule lens: `originX/Y` is the track origin, `lens` the refraction magnification. */
    fun drawLens(
        view: View,
        canvas: Canvas,
        trackLeft: Float,
        trackTop: Float,
        trackW: Float,
        trackH: Float,
        lens: Float,
        color: Int,
        dens: Float
    ) {
        if (trackW <= 2f || trackH <= 2f) return
        val r = trackH * 0.5f
        // Magnify the rail around the centre of the view so its end is visibly bent near the rim.
        val cx = view.width * 0.5f
        val cy = view.height * 0.5f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = color
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(lens, lens)
        canvas.translate(-cx, -cy)
        val rail = RectF(trackLeft, trackTop, trackLeft + trackW, trackTop + trackH)
        canvas.drawRoundRect(rail, r, r, paint)
        // Refracted rail edge: a WIDE, soft gradient instead of a crisp line — the bend ramps in
        // over several dp and fades to zero, so the edge never looks sharp or drawn.
        paint.style = Paint.Style.STROKE
        val soft = (5.5f + 3.0f * (lens - 1f)) * dens
        var i = 0
        while (i < EDGE_STEPS) {
            val t = (i + 0.5f) / EDGE_STEPS
            val a = (96f * Math.pow((1f - t).toDouble(), 2.2).toFloat()).roundToInt().coerceIn(0, 140)
            if (a > 0) {
                paint.strokeWidth = (soft / EDGE_STEPS) * 1.8f
                paint.color = Color.argb(a, 255, 255, 255)
                canvas.drawRoundRect(rail, r, r, paint)
            }
            i++
        }
        canvas.restore()
    }

    /**
     * Compatibility shim used by older call sites: paints the refracted track inside a capsule as
     * a clip, never as a rectangle lens.
     */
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
        val trackW = (LiquidGlassSwitchView.TRACK_W_DP * dens).coerceAtMost(view.width.toFloat())
        val trackH = (LiquidGlassSwitchView.TRACK_H_DP * dens).coerceAtMost(view.height.toFloat())
        val tl = (view.width - trackW) * 0.5f + LiquidGlassSwitchView.TRACK_SHIFT_DP * dens
        val tt = (view.height - trackH) * 0.5f
        val color = Color.argb(
            (Color.alpha(tint) * 0.55f).roundToInt().coerceIn(40, 200),
            Color.red(tint), Color.green(tint), Color.blue(tint)
        )
        drawLens(view, canvas, tl, tt, trackW, trackH, 1.18f, color, dens)
        return true
    }

}
