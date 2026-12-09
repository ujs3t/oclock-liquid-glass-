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
        val cx = view.width * 0.5f
        val cy = view.height * 0.5f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(lens, lens)
        canvas.translate(-cx, -cy)
        val rail = RectF(trackLeft, trackTop, trackLeft + trackW, trackTop + trackH)

        // 1. Glass body: the rail, slightly widened and softened so the capsule is fully filled.
        //    (The capsule is taller than the rail; leaving that band bare is what produced the
        //    striped, "weird" look.)
        paint.color = withAlpha(color, 0.92f)
        canvas.drawRoundRect(rail, r, r, paint)

        // 2. Refracted end: a bent band where the rail passes the capsule rim, so the switch's own
        //    body looks broken by the glass instead of getting a drawn outline.
        val endBand = (trackW * 0.34f).coerceAtMost(rail.width())
        paint.color = withAlpha(color, 0.55f)
        canvas.drawRoundRect(
            RectF(rail.right - endBand, rail.top, rail.right, rail.bottom), r, r, paint
        )
        paint.color = withAlpha(color, 0.30f)
        canvas.drawRoundRect(
            RectF(rail.left, rail.top, rail.left + endBand * 0.7f, rail.bottom), r, r, paint
        )
        canvas.restore()
    }

    private fun withAlpha(color: Int, f: Float): Int =
        Color.argb(
            (Color.alpha(color) * f).roundToInt().coerceIn(0, 255),
            Color.red(color), Color.green(color), Color.blue(color)
        )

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
