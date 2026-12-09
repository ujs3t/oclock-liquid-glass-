package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * iOS 27 style liquid-glass switch.
 *
 * **At rest it is a white disc that travels left/right.** The disc stays pure white and opaque —
 * it never takes the track colour, never turns green, and is never cut by anything.
 *
 * **While it is held / dragged it becomes a liquid-glass capsule:**
 *  • the shape morphs from the disc into the wide reference capsule (146×92 in reference units),
 *  • the white fill drains to clear glass (alpha 1.0 → 0.1 of the reference springs),
 *  • the **end of the track inside the capsule is visibly refracted** by the app's glass engine
 *    ([glassPainter]) — that is the magnified, bent green/grey edge you see inside the capsule,
 *  • it gets a thin, sharp **inner white shadow** and one continuous hairline stroke,
 *  • it grows past the track on every side.
 *
 * Geometry and physics are the kube.io reference the user supplied, scaled by 54/160 dp:
 * track 54×22.6125, thumb 49.275×31.05, travel 19.54125, rubber band ÷22, spring stiffnesses
 * 1000/2000/2000/100/1000 with damping 80/80/80/10/80.
 *
 * Every pixel is drawn **inside** the view bounds — nothing is painted past the edge, which is what
 * produced the hard vertical cut when the capsule was dragged to the end of the track.
 */
@SuppressLint("ClickableViewAccessibility")
class LiquidGlassSwitchView(
    context: Context,
    @Suppress("UNUSED_PARAMETER") switchColor: Int = 0xFF3BBF4E.toInt()
) : View(context) {

    /**
     * Draws the refracted track **inside the glass capsule**, in this view's local coordinates.
     * The view has already clipped to the capsule, so the painter only has to draw the track shape
     * magnified by [lens]; anything it draws outside the capsule is discarded.
     */
    fun interface GlassPainter {
        fun draw(view: View, canvas: Canvas, left: Float, top: Float, w: Float, h: Float, radius: Float, tint: Int)
    }

    var glassPainter: GlassPainter? = null

    companion object {
        const val VIEW_W_DP = 74f
        const val VIEW_H_DP = 40f
        const val TRACK_W_DP = 54f
        const val TRACK_H_DP = 22.6125f
        const val THUMB_W_DP = 49.275f
        const val THUMB_H_DP = 31.05f
        const val TRAVEL_DP = 19.54125f
        /** The track sits a little right of centre: the capsule needs room on the left. */
        const val TRACK_SHIFT_DP = 2f

        /** Reference constants, untouched. */
        const val BASE_SCALE = 0.65f
        const val ACTIVE_SCALE = 0.90f
        const val ALPHA_REST = 1f
        const val ALPHA_ACTIVE = 0.1f
        const val RATIO_REST = 0.4f
        const val RATIO_ACTIVE = 0.9f
        const val MAX_DISPLACEMENT = 55.651619f
        const val TRAVEL_REF = 57.9f
        const val TRACK_REF_W = 160f
        const val TRACK_REF_H = 67f
        const val THUMB_REF_W = 146f
        const val THUMB_REF_H = 92f

        const val POS_STIFFNESS = 1000f
        const val ALPHA_STIFFNESS = 2000f
        const val SCALE_STIFFNESS = 2000f
        const val RATIO_STIFFNESS = 100f
        const val COLOR_STIFFNESS = 1000f
        const val SPRING_DAMPING = 80f
        const val RATIO_DAMPING = 10f

        /**
         * Refraction edge width in dp. The band is wide and soft: the bend ramps in over this
         * distance and the bright fold fades out exponentially (2.4 → 1.72 like the flash/camera
         * inner light), so there is never a hard line.
         */
        const val REFRACTION_EDGE_DP = 9.5f
        private const val THUMB_CENTER_RATIO = 51.05f / TRACK_REF_W
        private const val SOFT_STEPS = 6
        private const val BAND_STEPS = 5
        private const val FOLD_STEPS = 7
        private const val RUBBER_DIVISOR = 22f
        private const val OFF_R = 148
        private const val OFF_G = 148
        private const val OFF_B = 159
        private const val OFF_A = 119
        private const val ON_R = 59
        private const val ON_G = 191
        private const val ON_B = 78
        private const val ON_A = 238

        fun thumbWidthDp(scale: Float): Float = THUMB_W_DP * scale
        fun thumbHeightDp(scale: Float): Float = THUMB_H_DP * scale

        /** Reference rubber band: overscroll is damped to 1/22 of the excess. */
        fun rubberBand(n: Float): Float {
            val clamped = n.coerceIn(0f, 1f)
            val over = when {
                n < 0f -> -n
                n > 1f -> n - 1f
                else -> 0f
            }
            val sign = if (n < 0f) -1f else 1f
            return clamped + sign * (over / RUBBER_DIVISOR)
        }

        /** Track colour from the colour spring, exact kube.io endpoints. */
        fun trackColorAt(t: Float): Int {
            val c = t.coerceIn(0f, 1f)
            val r = (OFF_R + (ON_R - OFF_R) * c).roundToInt()
            val g = (OFF_G + (ON_G - OFF_G) * c).roundToInt()
            val b = (OFF_B + (ON_B - OFF_B) * c).roundToInt()
            val a = (OFF_A + (ON_A - OFF_A) * c).roundToInt()
            return Color.argb(a, r, g, b)
        }

        /** How much the track edge is magnified inside the glass capsule. */
        fun refractionStrength(ratio: Float): Float = 1f + 0.55f * ratio.coerceIn(0f, 1f)

        /** Brightness of the refraction fold at `t` (0 = edge, 1 = fully inside), scaled by glass. */
        fun refractionFoldAlpha(t: Float, glass: Float): Float {
            val x = t.coerceIn(0f, 1f)
            val decay = Math.pow((1f - x).toDouble(), 2.4).toFloat()
            return 196f * decay * glass.coerceIn(0f, 1f)
        }

        /** 0 = solid white disc, 1 = fully glass capsule. Driven by the alpha spring. */
        fun glassAmount(alpha: Float): Float =
            ((ALPHA_REST - alpha) / (ALPHA_REST - ALPHA_ACTIVE)).coerceIn(0f, 1f)
    }

    /** Framer-motion style spring, same integrator and snap threshold as the reference. */
    private class Spring(
        private val stiffness: Float,
        private val damping: Float,
        initial: Float
    ) {
        var x = initial
        var v = 0f
        var target = initial

        fun update(dt: Float) {
            val steps = 4
            val h = dt / steps
            for (i in 0 until steps) {
                val a = -stiffness * (x - target) - damping * v
                v += a * h
                x += v * h
            }
            if (abs(x - target) < 0.0005f && abs(v) < 0.0005f) {
                x = target
                v = 0f
            }
        }

        val settled: Boolean get() = x == target && v == 0f

        fun snap(value: Float) {
            x = value
            target = value
            v = 0f
        }
    }

    var isChecked: Boolean = false
        private set

    var onToggleRequest: (() -> Unit)? = null
    var onGrabHaptic: (() -> Unit)? = null

    private val dens = resources.displayMetrics.density
    private val slop = 5f * dens

    private val posSpring = Spring(POS_STIFFNESS, SPRING_DAMPING, 0f)
    private val alphaSpring = Spring(ALPHA_STIFFNESS, SPRING_DAMPING, ALPHA_REST)
    private val scaleSpring = Spring(SCALE_STIFFNESS, SPRING_DAMPING, BASE_SCALE)
    private val ratioSpring = Spring(RATIO_STIFFNESS, RATIO_DAMPING, RATIO_REST)
    private val colorSpring = Spring(COLOR_STIFFNESS, SPRING_DAMPING, 0f)

    private var animating = false
    private var lastFrameNanos = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!animating) return
            val dt = if (lastFrameNanos == 0L) 0.016f
            else min(0.05f, (frameTimeNanos - lastFrameNanos) / 1_000_000_000f)
            lastFrameNanos = frameTimeNanos
            updateTargets()
            posSpring.update(dt)
            alphaSpring.update(dt)
            scaleSpring.update(dt)
            ratioSpring.update(dt)
            colorSpring.update(dt)
            invalidate()
            if (posSpring.settled && alphaSpring.settled && scaleSpring.settled &&
                ratioSpring.settled && colorSpring.settled
            ) {
                animating = false
                lastFrameNanos = 0L
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private var pressing = false
    private var horizontal = false
    private var downX = 0f
    private var downY = 0f
    private var dragPos = 0f

    private val ui = Handler(Looper.getMainLooper())
    private var grabTick: Runnable? = null

    private val track = RectF()
    private val capsule = RectF()
    private val hair = RectF()
    private val clipPath = Path()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val knobShadow = RadialGradient(
        0f, 0.16f, 1f,
        intArrayOf(Color.argb(58, 6, 12, 20), Color.argb(16, 6, 12, 20), Color.TRANSPARENT),
        floatArrayOf(0.42f, 0.80f, 1f), Shader.TileMode.CLAMP
    )
    private val specularShader = LinearGradient(
        0f, 0f, 0f, 1f,
        intArrayOf(Color.argb(120, 255, 255, 255), Color.argb(24, 255, 255, 255), Color.TRANSPARENT),
        floatArrayOf(0f, 0.38f, 1f), Shader.TileMode.CLAMP
    )
    /** Thin, sharp white inner shadow hugging the capsule edge. */
    private val innerWhiteShader = RadialGradient(
        0.5f, 0.5f, 0.60f,
        intArrayOf(Color.argb(0, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(205, 255, 255, 255)),
        floatArrayOf(0.0f, 0.74f, 1f), Shader.TileMode.CLAMP
    )

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "تبديل"
        // Never draw outside our own bounds: the capsule is always fully contained, so it can
        // never be sliced by the row (that produced the hard vertical cut in the screenshot).
        layoutParams = ViewGroup.LayoutParams(
            (VIEW_W_DP * dens).roundToInt(), (VIEW_H_DP * dens).roundToInt()
        )
    }

    // ── model sync ───────────────────────────────────────────────────────────────

    fun setChecked(on: Boolean, animated: Boolean) {
        val changed = isChecked != on
        isChecked = on
        if (!animated) {
            snapToState()
            return
        }
        if (changed) {
            dragPos = if (on) 1f else 0f
            kick()
        }
    }

    private fun snapToState() {
        animating = false
        lastFrameNanos = 0L
        val pos = if (isChecked) 1f else 0f
        posSpring.snap(pos)
        dragPos = pos
        alphaSpring.snap(ALPHA_REST)
        scaleSpring.snap(BASE_SCALE)
        ratioSpring.snap(RATIO_REST)
        colorSpring.snap(pos)
        invalidate()
    }

    private fun updateTargets() {
        val expanded = if (pressing) 1f else 0f
        posSpring.target = if (pressing) dragPos else (if (isChecked) 1f else 0f)
        alphaSpring.target = ALPHA_REST + (ALPHA_ACTIVE - ALPHA_REST) * expanded
        scaleSpring.target = BASE_SCALE + (ACTIVE_SCALE - BASE_SCALE) * expanded
        ratioSpring.target = RATIO_REST + (RATIO_ACTIVE - RATIO_REST) * expanded
        colorSpring.target = if (pressing) {
            if (dragPos > 0.5f) 1f else 0f
        } else {
            if (isChecked) 1f else 0f
        }
    }

    private fun kick() {
        if (animating) return
        animating = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    // ── gestures ─────────────────────────────────────────────────────────────────

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                dragPos = if (isChecked) 1f else 0f
                pressing = true
                horizontal = false
                grabTick?.let { ui.removeCallbacks(it) }
                val tick = Runnable {
                    if (!pressing) return@Runnable
                    val haptic = onGrabHaptic
                    if (haptic != null) haptic()
                    else performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                grabTick = tick
                ui.postDelayed(tick, 200L)
                kick()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pressing) return false
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (!horizontal && abs(dy) > slop && abs(dy) > abs(dx)) {
                    pressing = false
                    grabTick?.let { ui.removeCallbacks(it) }
                    grabTick = null
                    dragPos = if (isChecked) 1f else 0f
                    kick()
                    return false
                }
                if (!horizontal && abs(dx) > slop && abs(dx) > abs(dy)) {
                    horizontal = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (horizontal) {
                    val base = if (isChecked) 1f else 0f
                    dragPos = rubberBand(base + dx / travelPx())
                    kick()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasPressing = pressing
                pressing = false
                grabTick?.let { ui.removeCallbacks(it) }
                grabTick = null
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!wasPressing) {
                    kick()
                    return false
                }
                if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    dragPos = if (isChecked) 1f else 0f
                    kick()
                    return true
                }
                // A drag commits by position, a tap (or a hold without movement) flips.
                val dragged = horizontal && abs(ev.x - downX) > 4f * dens
                if (dragged) {
                    val target = dragPos > 0.5f
                    dragPos = if (target) 1f else 0f
                    if (target != isChecked) onToggleRequest?.invoke()
                } else {
                    dragPos = if (!isChecked) 1f else 0f
                    onToggleRequest?.invoke()
                }
                performClick()
                kick()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        grabTick?.let { ui.removeCallbacks(it) }
        grabTick = null
        animating = false
        lastFrameNanos = 0L
        super.onDetachedFromWindow()
    }

    private fun travelPx(): Float = (TRAVEL_DP * dens).coerceAtLeast(1f)

    // ── drawing ─────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w < 10f || h < 10f) return

        val trackW = (TRACK_W_DP * dens).coerceAtMost(w - 2f * dens)
        val trackH = (TRACK_H_DP * dens).coerceAtMost(h)
        val tl = (w - trackW) * 0.5f + TRACK_SHIFT_DP * dens
        val tt = (h - trackH) * 0.5f
        track.set(tl, tt, tl + trackW, tt + trackH)
        val trackR = trackH * 0.5f
        val colorT = colorSpring.x.coerceIn(0f, 1f)
        val alpha = alphaSpring.x.coerceIn(0f, 1f)
        val glass = glassAmount(alpha)
        val scale = scaleSpring.x

        // 1. Track — the reference colour spring.
        trackPaint.color = trackColorAt(colorT)
        canvas.drawRoundRect(track, trackR, trackR, trackPaint)
        rimPaint.strokeWidth = 0.8f * dens
        rimPaint.color = Color.argb(40, 10, 18, 14)
        canvas.drawRoundRect(track, trackR, trackR, rimPaint)

        // 2. Disc / capsule. At rest it is the reference thumb (49.275×31.05 at 0.65 = the round
        //    white disc); the scale spring widens it into the capsule while it is held.
        val tw = (THUMB_W_DP * dens * scale).coerceAtLeast(2f)
        val th = (THUMB_H_DP * dens * scale).coerceAtLeast(2f)
        val centerX = (track.left + THUMB_CENTER_RATIO * trackW + posSpring.x * travelPx())
            .coerceIn(tw * 0.5f + 0.5f, w - tw * 0.5f - 0.5f)
        val cy = track.centerY()
        capsule.set(centerX - tw * 0.5f, cy - th * 0.5f, centerX + tw * 0.5f, cy + th * 0.5f)
        val capR = th * 0.5f

        // Soft shadow under the disc.
        canvas.save()
        canvas.translate(capsule.centerX(), capsule.centerY() + th * 0.10f)
        canvas.scale(tw * 0.56f, th * 0.72f)
        shadowPaint.shader = knobShadow
        canvas.drawCircle(0f, 0f, 1f, shadowPaint)
        shadowPaint.shader = null
        canvas.restore()

        clipPath.reset()
        clipPath.addRoundRect(capsule, capR, capR, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        if (glass < 0.02f) {
            // REST: a plain, pure white disc. No refraction, no tint, no green.
            veilPaint.color = Color.WHITE
            canvas.drawRect(capsule, veilPaint)
        } else {
            // LIQUID GLASS: the track end inside the capsule is refracted (magnified + bent),
            // which is the soft green/grey edge you see through the capsule.
            val lens = refractionStrength(ratioSpring.x)
            val tint = Color.argb(
                (26f + 44f * alpha).roundToInt().coerceIn(0, 255),
                250, 252, 255
            )
            val painter = glassPainter
            var painted = false
            if (painter != null) {
                try {
                    painter.draw(this, canvas, capsule.left, capsule.top, tw, th, capR, tint)
                    painted = true
                } catch (_: Throwable) {
                    painted = false
                }
            }
            if (!painted) {
                // Fallback: draw the track magnified inside the capsule.
                canvas.save()
                canvas.translate(capsule.centerX(), capsule.centerY())
                canvas.scale(lens, lens)
                canvas.translate(-capsule.centerX(), -capsule.centerY())
                trackPaint.color = trackColorAt(colorT)
                canvas.drawRoundRect(track, trackR, trackR, trackPaint)
                canvas.restore()
            }
            // The white fill drains with the reference alpha spring (1.0 → 0.1).
            veilPaint.color = Color.argb(
                (alpha * 235f).roundToInt().coerceIn(0, 255), 252, 253, 255
            )
            canvas.drawRect(capsule, veilPaint)
        }

        // Specular sheen across the top third (kept subtle so the disc stays white).
        canvas.save()
        canvas.translate(capsule.left, capsule.top)
        canvas.scale(tw, th)
        glossPaint.alpha = (70f + 110f * glass).roundToInt().coerceIn(0, 255)
        glossPaint.shader = specularShader
        canvas.drawRect(0f, 0f, 1f, 1f, glossPaint)
        glossPaint.shader = null
        glossPaint.alpha = 255
        canvas.restore()

        // 2e. White inner shadow with the exact flash/camera-contract: 0.3 thickness, 76° key
        //     light, exponential fade 2.4 → 1.72, strictly zero on the unlit sides — a soft
        //     directional glow, never a stroke.
        if (glass > 0.02f) {
            val edge = (REFRACTION_EDGE_DP * 0.5f + ShortcutInnerLight.THICKNESS * 4.8f + 0.45f) * dens
            var i = 0
            while (i < SOFT_STEPS) {
                val t = (i + 0.5f) / SOFT_STEPS
                // Nested insets: each ring sits one step further inside the capsule.
                val d = edge * (1f - t)
                hair.set(capsule)
                if (hair.width() > 2f * d && hair.height() > 2f * d) {
                    hair.inset(d, d)
                    val r = (capR - d).coerceAtLeast(0.5f)
                    // Normal of the ring at its top-left corner drives the 76° key light.
                    val nx = -0.7071f
                    val ny = -0.7071f
                    val a = ShortcutInnerLight.alpha(edge * t, nx, ny, dens)
                    if (a > 0.002f) {
                        rimPaint.strokeWidth = (edge / SOFT_STEPS) * 1.6f
                        rimPaint.color = Color.argb(
                            (a * 255f * glass).roundToInt().coerceIn(0, 255), 255, 255, 255
                        )
                        canvas.drawRoundRect(hair, r, r, rimPaint)
                    }
                }
                i++
            }
        }

        // 3. Refraction edge — wide and soft. Two parts:
        //    a) a broad translucent rim inside the capsule that bends the backdrop (no line),
        //    b) a bright fold that decays exponentially over REFRACTION_EDGE_DP, so the boundary
        //       reads as bent light rather than a drawn outline.
        if (glass > 0.02f) {
            // (a) soft breadth: several very low-alpha rings spread across the edge band.
            val bandW = (REFRACTION_EDGE_DP * dens).coerceAtMost(min(tw, th) * 0.42f)
            for (k in 0 until BAND_STEPS) {
                val f = (k + 0.5f) / BAND_STEPS
                val inset = bandW * f * 0.5f
                hair.set(capsule)
                if (hair.width() <= 2f * inset || hair.height() <= 2f * inset) continue
                hair.inset(inset, inset)
                val r = (capR - inset).coerceAtLeast(0.5f)
                val a = (26f * (1f - f) * glass).roundToInt().coerceIn(0, 255)
                if (a <= 0) continue
                rimPaint.strokeWidth = (bandW / BAND_STEPS) * 2.2f
                rimPaint.color = Color.argb(a, 236, 245, 255)
                canvas.drawRoundRect(hair, r, r, rimPaint)
            }
            // (b) the fold: exponential decay from the capsule edge inward, wide and soft.
            drawRefractionFold(canvas, capsule, capR, tw, th, glass)
        }
        // No stroke pass at rest either: the white disc is defined by its fill, its drop shadow
        // and the soft inner white light, exactly like the camera/flash buttons.
    }

    /**
     * The refracted fold: a thin bright band hugging the capsule edge whose intensity falls off
     * exponentially toward the centre (2.4 → 1.72 exponent, like [ShortcutInnerLight]). Drawn as a
     * few nested rings so it is smooth at any density, and it fades to exactly zero.
     */
    private fun drawRefractionFold(
        canvas: Canvas,
        capsule: RectF,
        capR: Float,
        tw: Float,
        th: Float,
        glass: Float
    ) {
        val limitPx = (REFRACTION_EDGE_DP * dens).coerceAtMost(min(tw, th) * 0.5f)
        var i = 0
        while (i < FOLD_STEPS) {
            val t = (i + 0.5f) / FOLD_STEPS
            val depth = limitPx * t
            val a = refractionFoldAlpha(t, glass).roundToInt().coerceIn(0, 255)
            hair.set(capsule)
            if (hair.width() <= 2f * depth || hair.height() <= 2f * depth) { i++; continue }
            hair.inset(depth, depth)
            val r = (capR - depth).coerceAtLeast(0.5f)
            rimPaint.strokeWidth = (limitPx / FOLD_STEPS) * 1.5f
            rimPaint.color = Color.argb(a, 255, 255, 255)
            canvas.drawRoundRect(hair, r, r, rimPaint)
            i++
        }
    }
}
