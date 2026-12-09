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
 * The kube.io liquid-glass switch, ported 1:1 to Android — with **real** refraction.
 *
 * Geometry and physics come from the reference file the user supplied
 * (`liquid-glass-switch.html`, reverse-engineered from kube.io):
 *
 *  • track 160×67, thumb 146×92 (a wide capsule, never a circle)
 *  • thumb rest scale 0.65, pressed scale 0.90 → it **overflows** the track on all sides
 *  • thumb alpha 1.0 at rest → 0.10 pressed
 *  • springs: position 1000/80, alpha 2000/80, scale 2000/80, refraction 100/10, colour 1000/80
 *  • travel 57.9, displacement 55.65, rubber band ÷22 on overscroll
 *  • track colour lerp #94949F77 → #3BBF4EEE
 *
 * The previous build faked the lens by redrawing a magnified track inside the capsule, which read
 * as a dark square on top of the capsule. Now the thumb is drawn by the app's real glass engine
 * ([glassPainter], the same AGSL/CPU card renderer the sheet uses): it refracts the wallpaper
 * behind it, carries a **full continuous stroke** around the capsule and an **inner white shadow**,
 * and is never clipped, so the capsule edge is one clean outline at rest and while pressed.
 *
 * The whole geometry is the reference scaled by 54/160 dp, so the track is 54×22.6dp, the thumb
 * 49.28×31.05dp and the view 66×38dp — tall and wide enough for the pressed capsule to break the
 * switch bounds without being clipped by the view or the row.
 */
@SuppressLint("ClickableViewAccessibility")
class LiquidGlassSwitchView(
    context: Context,
    @Suppress("UNUSED_PARAMETER") switchColor: Int = 0xFF3BBF4E.toInt()
) : View(context) {

    /**
     * Draws the real refractive glass for the thumb capsule, in this view's local coordinates.
     * [radius] is already the capsule radius, so the painter must not square it off.
     */
    fun interface GlassPainter {
        /** @return true when real refraction was painted; false makes the view draw its own glass. */
        fun draw(view: View, canvas: Canvas, left: Float, top: Float, w: Float, h: Float, radius: Float, tint: Int): Boolean
    }

    var glassPainter: GlassPainter? = null

    companion object {
        const val VIEW_W_DP = 66f
        const val VIEW_H_DP = 38f
        const val TRACK_W_DP = 54f
        const val TRACK_H_DP = 22.6125f
        const val THUMB_W_DP = 49.275f
        const val THUMB_H_DP = 31.05f
        const val TRAVEL_DP = 19.54125f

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

        private const val THUMB_CENTER_RATIO = 51.05f / TRACK_REF_W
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

        /** Refraction strength → how hard the glass bends the backdrop at the capsule rim. */
        fun refractionStrength(ratio: Float): Float = 1f + 0.12f * ratio.coerceIn(0f, 1f)
    }

    /** Framer-motion style spring, same integrator and snap threshold as the reference. */
    private class Spring(var stiffness: Float, var damping: Float, initial: Float) {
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
    private val ui = Handler(Looper.getMainLooper())
    private var grabTick: Runnable? = null
    private var downX = 0f
    private var downY = 0f
    private var dragPos = 0f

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
        0f, 0.18f, 1f,
        intArrayOf(Color.argb(52, 8, 14, 22), Color.argb(18, 8, 14, 22), Color.TRANSPARENT),
        floatArrayOf(0.5f, 0.82f, 1f), Shader.TileMode.CLAMP
    )
    private val specularShader = LinearGradient(
        0f, 0f, 0f, 1f,
        intArrayOf(Color.argb(215, 255, 255, 255), Color.argb(46, 255, 255, 255), Color.TRANSPARENT),
        floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP
    )
    private val innerWhiteShader = RadialGradient(
        0.5f, 0.5f, 0.62f,
        intArrayOf(Color.argb(0, 255, 255, 255), Color.argb(96, 255, 255, 255)),
        floatArrayOf(0.62f, 1f), Shader.TileMode.CLAMP
    )
    private val insetTopShader = LinearGradient(
        0f, 0f, 0f, 1f,
        intArrayOf(Color.argb(54, 6, 12, 20), Color.TRANSPARENT),
        floatArrayOf(0f, 0.55f), Shader.TileMode.CLAMP
    )
    private val insetBottomShader = LinearGradient(
        0f, 1f, 0f, 0.45f,
        intArrayOf(Color.argb(78, 255, 255, 255), Color.TRANSPARENT),
        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
    )

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "تبديل"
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

    // ── gestures (exact kube.io handlers) ────────────────────────────────────────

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
                // The reference expands the thumb the instant the finger lands.
                kick()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pressing) return false
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (!horizontal && abs(dy) > slop && abs(dy) > abs(dx)) {
                    // Vertical intent: drop the gesture so the sheet scrolls.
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
                // Reference release: a drag commits by position, a tap/long-press flips.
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

        val trackW = (TRACK_W_DP * dens).coerceAtMost(w)
        val trackH = (TRACK_H_DP * dens).coerceAtMost(h)
        val tl = (w - trackW) * 0.5f
        val tt = (h - trackH) * 0.5f
        track.set(tl, tt, tl + trackW, tt + trackH)
        val trackR = trackH * 0.5f
        val colorT = colorSpring.x.coerceIn(0f, 1f)

        // 1. Track — the reference colour spring, with a crisp inner rim.
        trackPaint.color = trackColorAt(colorT)
        canvas.drawRoundRect(track, trackR, trackR, trackPaint)
        rimPaint.strokeWidth = 0.8f * dens
        rimPaint.color = Color.argb(40, 10, 18, 14)
        canvas.drawRoundRect(track, trackR, trackR, rimPaint)

        // 2. Thumb — wide capsule, real refraction, one continuous outline.
        val scale = scaleSpring.x
        val tw = (THUMB_W_DP * dens * scale).coerceAtLeast(2f)
        val th = (THUMB_H_DP * dens * scale).coerceAtLeast(2f)
        val centerX = track.left + THUMB_CENTER_RATIO * trackW + posSpring.x * travelPx()
        val cy = track.centerY()
        capsule.set(centerX - tw * 0.5f, cy - th * 0.5f, centerX + tw * 0.5f, cy + th * 0.5f)
        val capR = th * 0.5f
        val alpha = alphaSpring.x.coerceIn(0f, 1f)
        val expanded = ((ALPHA_REST - alpha) / (ALPHA_REST - ALPHA_ACTIVE)).coerceIn(0f, 1f)

        // Soft floating shadow under the capsule (0 4px 22px rgba(0,0,0,.1)).
        canvas.save()
        canvas.translate(capsule.centerX(), capsule.centerY() + th * 0.13f)
        canvas.scale(tw * 0.6f, th * 0.82f)
        shadowPaint.shader = knobShadow
        canvas.drawCircle(0f, 0f, 1f, shadowPaint)
        shadowPaint.shader = null
        canvas.restore()

        clipPath.reset()
        clipPath.addRoundRect(capsule, capR, capR, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        // 2a. Real refraction: the wallpaper (or the track when there is no backdrop) seen
        //     through the app's glass engine, so nothing is fake-magnified any more.
        val tint = Color.argb(
            (44f + 150f * alpha).roundToInt().coerceIn(0, 255),
            250, 252, 255
        )
        val painter = glassPainter
        var painted = false
        if (painter != null) {
            try {
                painted = painter.draw(this, canvas, capsule.left, capsule.top, tw, th, capR, tint)
            } catch (_: Throwable) {
                painted = false
            }
        }
        if (!painted) {
            // Without a backdrop the capsule still reads as glass: frost over the track.
            veilPaint.color = Color.argb((198f * alpha).roundToInt().coerceIn(0, 255), 247, 250, 255)
            canvas.drawRect(capsule, veilPaint)
        }

        // 2b. Specular sheen + the inner white shadow the user asked for, plus inset shadows.
        canvas.save()
        canvas.translate(capsule.left, capsule.top)
        canvas.scale(tw, th)
        glossPaint.alpha = (60f + 180f * expanded).roundToInt().coerceIn(0, 255)
        glossPaint.shader = specularShader
        canvas.drawRect(0f, 0f, 1f, 1f, glossPaint)
        glossPaint.shader = null
        glossPaint.alpha = (120f + 110f * expanded).roundToInt().coerceIn(0, 255)
        glossPaint.shader = innerWhiteShader
        canvas.drawRect(0f, 0f, 1f, 1f, glossPaint)
        glossPaint.shader = null
        if (expanded > 0.01f) {
            glossPaint.alpha = (70f * expanded).roundToInt().coerceIn(0, 255)
            glossPaint.shader = insetTopShader
            canvas.drawRect(0f, 0f, 1f, 1f, glossPaint)
            glossPaint.shader = insetBottomShader
            canvas.drawRect(0f, 0f, 1f, 1f, glossPaint)
            glossPaint.shader = null
        }
        glossPaint.alpha = 255
        canvas.restore()
        canvas.restore()

        // 2c. Stroke: one continuous, unbroken outline around the whole capsule. It sits on the
        //     capsule bounds (not a second, smaller outline) so nothing looks cut or sliced.
        rimPaint.strokeWidth = (1.3f + 0.3f * expanded) * dens
        rimPaint.color = Color.argb((228f + 27f * expanded).roundToInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawRoundRect(capsule, capR, capR, rimPaint)
        // A faint outer glow separates the capsule from the track without drawing a second
        // outline: no hairline, no "cut" edges — one stroke, all the way around.
        rimPaint.strokeWidth = 2.6f * dens
        rimPaint.color = Color.argb((30f + 26f * expanded).roundToInt().coerceIn(0, 255), 255, 255, 255)
        hair.set(capsule)
        hair.inset(-rimPaint.strokeWidth * 0.5f, -rimPaint.strokeWidth * 0.5f)
        canvas.drawRoundRect(hair, capR + rimPaint.strokeWidth * 0.5f, capR + rimPaint.strokeWidth * 0.5f, rimPaint)

        // Specular arc hugging the top of the capsule.
        rimPaint.strokeWidth = 1.4f * dens
        rimPaint.color = Color.argb((80f + 120f * expanded).roundToInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawArc(capsule, 200f, 60f, false, rimPaint)
    }
}
