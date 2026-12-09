package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Liquid-glass switch, rebuilt from the supplied HTML reference.
 *
 * The reference behaviour is reproduced one-to-one:
 *  - the knob is a white pill, wider than it is tall (58% of the track width, like the mock);
 *  - on a tap the knob *inflates to 1.35×* almost immediately, holds that size from 15% to 85%
 *    of the travel, turns into clear liquid glass, and only shrinks back at the far end;
 *  - while it travels it spills over the top and bottom of the capsule, because the view is
 *    taller than the track;
 *  - the track itself is glass and fades from milky white to green (.6 alpha) as it turns on;
 *  - a long press (200 ms) inflates the knob to 1.42× and lets it be dragged; a plain horizontal
 *    drag moves it with the finger; a short tap plays the full bubble animation.
 *
 * Fidelity to real glass is delegated: when a [GlassCapsulePainter] is supplied (the editor passes
 * one backed by the app's Liquid Glass refraction), both the track and the knob are drawn as true
 * refractive glass of the wallpaper; otherwise a self-contained gradient fallback is used.
 */
@SuppressLint("ClickableViewAccessibility")
class LiquidGlassSwitchView(
    context: Context,
    private val onColor: Int = 0xFF30D158.toInt()
) : View(context) {

    /** Draws a refractive glass capsule in this view's local coordinates. */
    fun interface GlassCapsulePainter {
        fun draw(view: View, canvas: Canvas, left: Float, top: Float, w: Float, h: Float, radius: Float, tint: Int)
    }

    companion object {
        const val VIEW_W_DP = 56f
        const val VIEW_H_DP = 42f
        const val TRACK_W_DP = 52f
        const val TRACK_H_DP = 27f
        /** Knob is a pill: 58% of the track width and 90% of its height, as in the reference. */
        const val KNOB_W_DP = 30.3f
        const val KNOB_H_DP = 24.5f
        private const val KNOB_INSET_DP = 1.25f
        const val TAP_SCALE = 1.35f
        const val HOLD_SCALE = 1.42f
        const val TRAVEL_MS = 480L
        private const val LONG_PRESS_MS = 200L
        private const val HOLD_FRACTION = 0.15f

        /** Knob scale for a 0..1 position along the tap timeline (reference: 15% → 85% hold). */
        fun scaleAt(timeline: Float): Float {
            val t = timeline.coerceIn(0f, 1f)
            val hold = min(smootherstep(t / HOLD_FRACTION), smootherstep((1f - t) / HOLD_FRACTION))
            return 1f + (TAP_SCALE - 1f) * hold
        }

        /** Glass amount for a 0..1 tap timeline: glass arrives fast and stays until the end. */
        fun glassAt(timeline: Float): Float = smootherstep(timeline.coerceIn(0f, 1f) / 0.06f)

        /** Bubble scale for a free drag position: full size in the middle, 1 at either end. */
        fun scaleFromEdge(position: Float): Float {
            val edge = 1f - abs(2f * position.coerceIn(0f, 1f) - 1f)
            return 1f + (TAP_SCALE - 1f) * smootherstep(edge / (HOLD_FRACTION * 2f))
        }

        /** Scaled knob height in dp; above [TRACK_H_DP] the knob overflows the capsule. */
        fun knobHeightDp(scale: Float): Float = KNOB_H_DP * scale

        private fun smootherstep(x: Float): Float {
            val c = x.coerceIn(0f, 1f)
            return c * c * c * (c * (c * 6f - 15f) + 10f)
        }
    }

    var isChecked: Boolean = false
        private set

    /** Asked when a gesture ends on the opposite side; the owner flips its model. */
    var onToggleRequest: (() -> Unit)? = null
    var onGrabHaptic: (() -> Unit)? = null

    /** Optional true-glass renderer supplied by the editor. */
    var glassPainter: GlassCapsulePainter? = null

    private val dens = resources.displayMetrics.density
    private val slop = 5f * dens
    private val ui = Handler(Looper.getMainLooper())
    private val travelEase: Interpolator = PathInterpolator(0.32f, 0.72f, 0f, 1f)

    private var frac = 0f
    private var scale = 1f
    private var glass = 0f
    private var stateFrac = 0f

    private var travelAnim: ValueAnimator? = null
    private var scaleAnim: ValueAnimator? = null
    private var glassAnim: ValueAnimator? = null
    private var stateAnim: ValueAnimator? = null

    private var downX = 0f
    private var downY = 0f
    private var startFrac = 0f
    private var tracking = false
    private var dragging = false
    private var held = false
    private var longPress: Runnable? = null

    private val track = RectF()
    private val knob = RectF()
    private val shadowRect = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * dens
    }
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val unitShadow = RadialGradient(
        0f, 0.16f, 1.02f,
        intArrayOf(Color.argb(52, 10, 16, 24), Color.argb(14, 10, 16, 24), Color.TRANSPARENT),
        floatArrayOf(0.45f, 0.78f, 1f), Shader.TileMode.CLAMP
    )
    private val unitBody = RadialGradient(
        0f, 0f, 1f,
        intArrayOf(
            Color.argb(70, 255, 255, 255),
            Color.argb(22, 244, 248, 253),
            Color.argb(58, 234, 240, 248),
            Color.argb(150, 255, 255, 255)
        ),
        floatArrayOf(0f, 0.55f, 0.84f, 1f), Shader.TileMode.CLAMP
    )
    private val unitGloss = RadialGradient(
        -0.18f, -0.42f, 0.9f,
        intArrayOf(Color.argb(132, 255, 255, 255), Color.argb(30, 255, 255, 255), Color.TRANSPARENT),
        floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
    )

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "تبديل"
        layoutParams = ViewGroup.LayoutParams(
            (VIEW_W_DP * dens).roundToInt(), (VIEW_H_DP * dens).roundToInt()
        )
    }

    // ─────────────────────────── model sync ───────────────────────────

    fun setChecked(on: Boolean, animated: Boolean) {
        val changed = isChecked != on
        isChecked = on
        val targetFrac = if (on) 1f else 0f
        animateTrackState(targetFrac, animated)
        travelAnim?.cancel()
        travelAnim = null
        if (!animated) {
            scaleAnim?.cancel()
            glassAnim?.cancel()
            cancelGesture()
            frac = targetFrac
            scale = 1f
            glass = 0f
            invalidate()
            return
        }
        if (!changed && abs(frac - targetFrac) < 0.001f) return
        playTravel(targetFrac)
    }

    private fun animateTrackState(target: Float, animated: Boolean) {
        stateAnim?.cancel()
        if (!animated) {
            stateFrac = target
            invalidate()
            return
        }
        stateAnim = ValueAnimator.ofFloat(stateFrac, target).apply {
            duration = 350L
            interpolator = PathInterpolator(0.32f, 0.72f, 0f, 1f)
            addUpdateListener { a ->
                stateFrac = a.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    // ─────────────────────────── animations ───────────────────────────

    /** The reference tap/jump choreography: inflate early, hold 15–85%, shrink at the far end. */
    private fun playTravel(targetFrac: Float) {
        travelAnim?.cancel()
        scaleAnim?.cancel()
        glassAnim?.cancel()
        cancelGesture()
        val start = frac
        val delta = targetFrac - start
        if (abs(delta) < 0.001f) {
            scale = 1f
            animateGlass(0f, 200L)
            invalidate()
            return
        }
        val a = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TRAVEL_MS
            interpolator = LinearInterpolator()
            addUpdateListener { v ->
                val t = v.animatedValue as Float
                frac = (start + delta * travelEase.getInterpolation(t)).coerceIn(0f, 1f)
                scale = scaleAt(t)
                val g = glassAt(t)
                if (g > glass) glass = g
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (travelAnim !== animation) return
                    travelAnim = null
                    frac = targetFrac
                    scale = 1f
                    invalidate()
                    animateGlass(0f, 250L)
                }
            })
            start()
        }
        travelAnim = a
    }

    private fun animateScale(target: Float, duration: Long) {
        scaleAnim?.cancel()
        scaleAnim = ValueAnimator.ofFloat(scale, target).apply {
            this.duration = duration
            interpolator = PathInterpolator(0.32f, 0.72f, 0f, 1f)
            addUpdateListener { a ->
                scale = a.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun animateGlass(target: Float, duration: Long) {
        glassAnim?.cancel()
        if (duration <= 0L) {
            glass = target
            invalidate()
            return
        }
        glassAnim = ValueAnimator.ofFloat(glass, target).apply {
            this.duration = duration
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                glass = a.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    // ─────────────────────────── gestures ───────────────────────────

    private fun cancelGesture() {
        longPress?.let { ui.removeCallbacks(it) }
        longPress = null
        tracking = false
        dragging = false
        held = false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                travelAnim?.cancel()
                travelAnim = null
                tracking = true
                dragging = false
                held = false
                downX = ev.x
                downY = ev.y
                startFrac = frac
                val r = Runnable {
                    if (tracking && isEnabled) {
                        // Grabbed: the knob inflates to 1.42 and becomes glass, ready to drag.
                        held = true
                        // Keep the current pump value: 1.42 is a multiple of the bubble, so the
                        // visual scale and the draw size stay in sync through the hold.
                        animateScale(HOLD_SCALE, 240L)
                        animateGlass(1f, 120L)
                        val haptic = onGrabHaptic
                        if (haptic != null) haptic()
                        else performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }
                }
                longPress = r
                ui.postDelayed(r, LONG_PRESS_MS)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (!held && !dragging && abs(dy) > slop && abs(dy) > abs(dx)) {
                    // Vertical intent wins: hand the gesture back so the sheet can scroll.
                    cancelGesture()
                    animateScale(1f, 160L)
                    animateGlass(0f, 160L)
                    return false
                }
                if (!dragging && abs(dx) > slop && abs(dx) > abs(dy)) {
                    dragging = true
                    longPress?.let { ui.removeCallbacks(it) }
                    longPress = null
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (!held) animateGlass(1f, 140L)
                }
                if (held || dragging) {
                    val travel = travelPx().coerceAtLeast(1f)
                    frac = (startFrac + dx / travel).coerceIn(0f, 1f)
                    if (!held) {
                        // Free drag: the same 15→85% bubble rule, keyed off the position so the
                        // knob inflates as soon as it leaves one side.
                        scale = scaleFromEdge(frac)
                    }
                    invalidate()
                    if (held) {
                        val target = frac >= 0.5f
                        if (target != isChecked) {
                            isChecked = target
                            animateTrackState(if (target) 1f else 0f, true)
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!tracking) return false
                val wasHeld = held
                val wasDrag = dragging
                longPress?.let { ui.removeCallbacks(it) }
                longPress = null
                tracking = false
                dragging = false
                held = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    animateScale(1f, 240L)
                    animateGlass(0f, 200L)
                    frac = if (isChecked) 1f else 0f
                    invalidate()
                    return true
                }
                if (wasHeld || wasDrag) {
                    val target = frac >= 0.5f
                    animateScale(1f, 300L)
                    animateGlass(0f, 240L)
                    if (target != isChecked) {
                        isChecked = target
                        animateTrackState(if (target) 1f else 0f, true)
                    }
                    frac = if (target) 1f else 0f
                    performClick()
                    onToggleRequest?.invoke()
                    return true
                }
                // Plain tap: the reference bubble animation, played by the owner's setChecked.
                performClick()
                onToggleRequest?.invoke()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun travelPx(): Float =
        (TRACK_W_DP * dens - KNOB_W_DP * dens - 2f * KNOB_INSET_DP * dens).coerceAtLeast(1f)

    // ─────────────────────────── drawing ───────────────────────────

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w < 10f || h < 10f) return

        val trackW = (TRACK_W_DP * dens).coerceAtMost(w - 2f * dens)
        val trackH = (TRACK_H_DP * dens).coerceAtMost(h - 2f * dens)
        val tl = (w - trackW) * 0.5f
        val tt = (h - trackH) * 0.5f
        track.set(tl, tt, tl + trackW, tt + trackH)
        val trackRad = trackH * 0.5f

        // 1. Track: milky glass that fades to green as the switch turns on.
        val trackTint = blend(
            Color.argb(28, 255, 255, 255),
            Color.argb(166, Color.red(onColor), Color.green(onColor), Color.blue(onColor)),
            stateFrac
        )
        val painter = glassPainter
        if (painter != null) {
            try {
                painter.draw(this, canvas, track.left, track.top, track.width(), track.height(), trackRad, trackTint)
            } catch (_: Throwable) {
                drawTrackFallback(canvas, trackRad, trackTint)
            }
        } else {
            drawTrackFallback(canvas, trackRad, trackTint)
        }
        rimPaint.color = Color.argb((44 + 66 * stateFrac).roundToInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawRoundRect(track, trackRad, trackRad, rimPaint)

        // 2. Knob: white pill at rest, inflating glass bubble while it travels.
        val knobW = (KNOB_W_DP * dens)
        val knobH = (KNOB_H_DP * dens)
        val travel = (track.width() - knobW - 2f * KNOB_INSET_DP * dens).coerceAtLeast(1f)
        val cx = track.left + KNOB_INSET_DP * dens + knobW * 0.5f + travel * frac.coerceIn(0f, 1f)
        val cy = track.centerY()
        val kw = knobW * scale
        val kh = knobH * scale
        knob.set(cx - kw * 0.5f, cy - kh * 0.5f, cx + kw * 0.5f, cy + kh * 0.5f)
        val kr = kh * 0.5f
        val glassAmt = glass.coerceIn(0f, 1f)

        // Soft floating shadow, stronger as the bubble grows.
        canvas.save()
        canvas.translate(cx, cy + kh * 0.10f)
        canvas.scale(kw * 0.52f, kh * 0.62f)
        shadowPaint.shader = unitShadow
        shadowPaint.alpha = (150 + 105 * glassAmt).roundToInt().coerceIn(0, 255)
        canvas.drawCircle(0f, 0f, 1f, shadowPaint)
        shadowPaint.shader = null
        shadowPaint.alpha = 255
        canvas.restore()

        // The knob is glass while it moves; the tint picks up the green it sits on.
        if (glassAmt > 0.02f) {
            val overGreen = ((cx - track.left) / track.width().coerceAtLeast(1f)).coerceIn(0f, 1f) * stateFrac
            val knobTint = blend(Color.argb(20, 255, 255, 255), Color.argb(58, 190, 255, 214), overGreen)
            if (painter != null) {
                try {
                    painter.draw(this, canvas, knob.left, knob.top, kw, kh, kr, knobTint)
                } catch (_: Throwable) {
                    drawBubbleFallback(canvas, cx, cy, kw, kh, kr)
                }
            } else {
                drawBubbleFallback(canvas, cx, cy, kw, kh, kr)
            }
        }
        // Opaque white body, cross-fading with the glass so the resting knob is solid white.
        if (glassAmt < 0.98f) {
            knobPaint.color = Color.argb(((1f - glassAmt) * 255f).roundToInt().coerceIn(0, 255), 255, 255, 255)
            canvas.drawRoundRect(knob, kr, kr, knobPaint)
        }
        rimPaint.color = Color.argb((150 + 70 * glassAmt).roundToInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawRoundRect(knob, kr, kr, rimPaint)

        // Top gloss streak.
        drawGloss(canvas, knob, kr)
    }

    private fun drawTrackFallback(canvas: Canvas, rad: Float, tint: Int) {
        trackPaint.color = tint
        canvas.drawRoundRect(track, rad, rad, trackPaint)
        fillPaint.color = Color.argb(26, 255, 255, 255)
        canvas.drawRoundRect(track, rad, rad, fillPaint)
    }

    private fun drawBubbleFallback(canvas: Canvas, cx: Float, cy: Float, w: Float, h: Float, rad: Float) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(w * 0.5f, h * 0.5f)
        fillPaint.shader = unitBody
        canvas.drawCircle(0f, 0f, 1f, fillPaint)
        fillPaint.shader = null
        glossPaint.shader = unitGloss
        canvas.drawCircle(0f, 0f, 1f, glossPaint)
        glossPaint.shader = null
        canvas.restore()
        rimPaint.color = Color.argb(120, 255, 255, 255)
        canvas.drawRoundRect(knob, rad, rad, rimPaint)
    }

    private fun drawGloss(canvas: Canvas, r: RectF, rad: Float) {
        val inset = r.width() * 0.12f
        shadowRect.set(r.left + inset, r.top + r.height() * 0.10f, r.right - inset, r.top + r.height() * 0.36f)
        glossPaint.shader = LinearGradient(
            0f, shadowRect.top, 0f, shadowRect.bottom,
            Color.argb(120, 255, 255, 255), Color.argb(0, 255, 255, 255),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(shadowRect, rad * 0.5f, rad * 0.5f, glossPaint)
        glossPaint.shader = null
    }

    private fun blend(c0: Int, c1: Int, t: Float): Int {
        val c = t.coerceIn(0f, 1f)
        fun mix(a: Int, b: Int) = (a + (b - a) * c).roundToInt().coerceIn(0, 255)
        return Color.argb(
            mix(Color.alpha(c0), Color.alpha(c1)),
            mix(Color.red(c0), Color.red(c1)),
            mix(Color.green(c0), Color.green(c1)),
            mix(Color.blue(c0), Color.blue(c1))
        )
    }

}
