package com.oclock.liquidglass

import android.animation.ValueAnimator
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
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * iPhone-style switch, i.e. the switch in the screenshots the user sent.
 *
 * At rest it is exactly Apple's control: a 31dp capsule that is light grey when off and solid
 * green when on, with a small **circular** white knob that carries a soft drop shadow and a light
 * top gloss. There is no green "fill wipe" — the whole track changes colour.
 *
 * While the state changes, the knob behaves like the reference video: it inflates to 1.45× (so it
 * visibly spills over the top and bottom of the capsule), becomes slightly translucent "glass"
 * with a bright rim, travels with the reference easing, and only shrinks back at the far end.
 * A long press holds it at 1.55× and lets it be dragged; a plain horizontal drag tracks the finger.
 *
 * The track is the only part that may use the app's real refraction renderer ([glassPainter]);
 * the knob is drawn by this view so it always stays a bright whiteApple knob and never samples the
 * dark customizer sheet behind it (that is what made the previous build look brown/squarish).
 */
@SuppressLint("ClickableViewAccessibility")
class LiquidGlassSwitchView(
    context: Context,
    private val onColor: Int = 0xFF34C759.toInt()
) : View(context) {

    /** Draws the refractive glass capsule for the track, in this view's local coordinates. */
    fun interface GlassCapsulePainter {
        fun draw(view: View, canvas: Canvas, left: Float, top: Float, w: Float, h: Float, radius: Float, tint: Int)
    }

    companion object {
        const val VIEW_W_DP = 54f
        const val VIEW_H_DP = 44f
        const val TRACK_W_DP = 51f
        const val TRACK_H_DP = 31f
        /** Apple's knob is a circle of track height minus 6dp. */
        const val KNOB_DP = 25f
        private const val KNOB_INSET_DP = 3f
        const val TAP_SCALE = 1.45f
        const val HOLD_SCALE = 1.55f
        const val TRAVEL_MS = 340L
        private const val GREEN_ON = 0xFF34C759.toInt()
        private const val LONG_PRESS_MS = 200L

        /** Knob scale across a 0..1 tap timeline: grow fast, hold, shrink at the far end. */
        fun scaleAt(timeline: Float): Float {
            val t = timeline.coerceIn(0f, 1f)
            val hold = minOf(smootherstep(t / 0.15f), smootherstep((1f - t) / 0.15f))
            return 1f + (TAP_SCALE - 1f) * hold
        }

        /** Bubble scale for a free drag position. */
        fun scaleFromEdge(position: Float): Float {
            val edge = 1f - abs(2f * position.coerceIn(0f, 1f) - 1f)
            return 1f + (TAP_SCALE - 1f) * smootherstep(edge / 0.3f)
        }

        /** Glass amount: on immediately, off during the last settle. */
        fun glassAt(timeline: Float): Float = smootherstep(timeline.coerceIn(0f, 1f) / 0.08f)

        fun knobDiameterDp(scale: Float): Float = KNOB_DP * scale

        private fun smootherstep(x: Float): Float {
            val c = x.coerceIn(0f, 1f)
            return c * c * c * (c * (c * 6f - 15f) + 10f)
        }
    }

    var isChecked: Boolean = false
        private set

    var onToggleRequest: (() -> Unit)? = null
    var onGrabHaptic: (() -> Unit)? = null
    var glassPainter: GlassCapsulePainter? = null

    private val dens = resources.displayMetrics.density
    private val slop = 5f * dens
    private val ui = Handler(Looper.getMainLooper())
    private val travelEase = PathInterpolator(0.32f, 0.72f, 0f, 1f)

    private var frac = 0f
    private var scale = 1f
    private var glass = 0f
    private var trackOn = 0f

    private var travelAnim: ValueAnimator? = null
    private var scaleAnim: ValueAnimator? = null
    private var glassAnim: ValueAnimator? = null
    private var trackAnim: ValueAnimator? = null

    private var downX = 0f
    private var downY = 0f
    private var startFrac = 0f
    private var tracking = false
    private var dragging = false
    private var held = false
    private var longPress: Runnable? = null

    private val track = RectF()
    private val knobRect = RectF()
    private val glossRect = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val knobShadow = RadialGradient(
        0f, 0.22f, 1f,
        intArrayOf(Color.argb(66, 8, 14, 22), Color.argb(20, 8, 14, 22), Color.TRANSPARENT),
        floatArrayOf(0.55f, 0.84f, 1f), Shader.TileMode.CLAMP
    )
    private val trackOffGradient: LinearGradient

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "تبديل"
        layoutParams = ViewGroup.LayoutParams(
            (VIEW_W_DP * dens).roundToInt(), (VIEW_H_DP * dens).roundToInt()
        )
        val h = TRACK_H_DP * dens
        trackOffGradient = LinearGradient(
            0f, 0f, 0f, h,
            Color.rgb(238, 240, 244), Color.rgb(219, 222, 229), Shader.TileMode.CLAMP
        )
    }

    // ── model sync ──────────────────────────────────────────────────────────────

    fun setChecked(on: Boolean, animated: Boolean) {
        val changed = isChecked != on
        isChecked = on
        animateTrack(if (on) 1f else 0f, animated)
        if (!animated) {
            travelAnim?.cancel(); travelAnim = null
            scaleAnim?.cancel(); glassAnim?.cancel()
            cancelGesture()
            frac = if (on) 1f else 0f
            scale = 1f
            glass = 0f
            invalidate()
            return
        }
        // Only play the bubble when the value really changed; a config re-sync must not replay it.
        if (!changed && abs(frac - (if (on) 1f else 0f)) < 0.001f) return
        playTravel(if (on) 1f else 0f)
    }

    private fun animateTrack(target: Float, animated: Boolean) {
        trackAnim?.cancel()
        if (!animated) {
            trackOn = target
            invalidate()
            return
        }
        trackAnim = ValueAnimator.ofFloat(trackOn, target).apply {
            duration = 300L
            interpolator = PathInterpolator(0.32f, 0.72f, 0f, 1f)
            addUpdateListener { a ->
                trackOn = a.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun playTravel(target: Float) {
        travelAnim?.cancel()
        scaleAnim?.cancel()
        glassAnim?.cancel()
        cancelGesture()
        val start = frac
        val delta = target - start
        if (abs(delta) < 0.001f) {
            scale = 1f
            animateGlass(0f, 180L)
            invalidate()
            return
        }
        travelAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TRAVEL_MS
            addUpdateListener { v ->
                val t = v.animatedValue as Float
                frac = (start + delta * travelEase.getInterpolation(t)).coerceIn(0f, 1f)
                scale = scaleAt(t)
                glass = maxOf(glass, glassAt(t))
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (travelAnim !== animation) return
                    travelAnim = null
                    frac = target
                    scale = 1f
                    invalidate()
                    animateGlass(0f, 220L)
                }
            })
            start()
        }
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
            addUpdateListener { a ->
                glass = a.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    // ── gestures ────────────────────────────────────────────────────────────────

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
                        held = true
                        animateScale(HOLD_SCALE, 200L)
                        animateGlass(1f, 110L)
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
                    animateScale(1f, 150L)
                    animateGlass(0f, 150L)
                    return false
                }
                if (!dragging && abs(dx) > slop && abs(dx) > abs(dy)) {
                    dragging = true
                    longPress?.let { ui.removeCallbacks(it) }
                    longPress = null
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (!held) animateGlass(1f, 120L)
                }
                if (held || dragging) {
                    val travel = travelPx().coerceAtLeast(1f)
                    frac = (startFrac + dx / travel).coerceIn(0f, 1f)
                    if (!held) scale = scaleFromEdge(frac)
                    invalidate()
                    if (held) {
                        val target = frac >= 0.5f
                        if (target != isChecked) {
                            isChecked = target
                            animateTrack(if (target) 1f else 0f, true)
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
                    animateScale(1f, 220L)
                    animateGlass(0f, 180L)
                    frac = if (isChecked) 1f else 0f
                    invalidate()
                    return true
                }
                if (wasHeld || wasDrag) {
                    val target = frac >= 0.5f
                    animateScale(1f, 280L)
                    animateGlass(0f, 220L)
                    if (target != isChecked) {
                        isChecked = target
                        animateTrack(if (target) 1f else 0f, true)
                    }
                    frac = if (target) 1f else 0f
                    performClick()
                    onToggleRequest?.invoke()
                    return true
                }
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
        (TRACK_W_DP * dens - KNOB_DP * dens - 2f * KNOB_INSET_DP * dens).coerceAtLeast(1f)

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
        val rad = trackH * 0.5f

        // 1. Track: light grey glass that becomes solid green (no partial fill, like the iPhone).
        val tint = blend(
            Color.argb(214, 236, 238, 243),   // milky off
            Color.argb(238, 52, 199, 89),     // Apple green on
            trackOn
        )
        var painted = false
        val painter = glassPainter
        if (painter != null) {
            try {
                painter.draw(this, canvas, track.left, track.top, trackW, trackH, rad, tint)
                painted = true
            } catch (_: Throwable) {
                painted = false
            }
        }
        if (!painted) {
            trackPaint.shader = trackOffGradient
            canvas.drawRoundRect(track, rad, rad, trackPaint)
            trackPaint.shader = null
            if (trackOn > 0.001f) {
                trackPaint.color = Color.argb(
                    (255 * trackOn).roundToInt().coerceIn(0, 255),
                    Color.red(GREEN_ON), Color.green(GREEN_ON), Color.blue(GREEN_ON)
                )
                canvas.drawRoundRect(track, rad, rad, trackPaint)
            }
        }
        // Inner rim keeps the capsule defined on both light and dark sheets.
        rimPaint.strokeWidth = 0.8f * dens
        rimPaint.color = Color.argb(44, 8, 14, 22)
        canvas.drawRoundRect(track, rad, rad, rimPaint)

        // 2. Knob: small white circle, inflating while it moves.
        val knobD = KNOB_DP * dens
        val travel = (trackW - knobD - 2f * KNOB_INSET_DP * dens).coerceAtLeast(1f)
        val cx = track.left + KNOB_INSET_DP * dens + knobD * 0.5f + travel * frac.coerceIn(0f, 1f)
        val cy = track.centerY()
        val d = (knobD * scale).coerceAtMost(h - 1f)
        val r = d * 0.5f
        knobRect.set(cx - r, cy - r, cx + r, cy + r)
        val g = glass.coerceIn(0f, 1f)

        // Soft drop shadow under the knob, like Apple's.
        canvas.save()
        canvas.translate(cx, cy + r * 0.22f)
        canvas.scale(r * 1.12f, r * 0.96f)
        shadowPaint.shader = knobShadow
        canvas.drawCircle(0f, 0f, 1f, shadowPaint)
        shadowPaint.shader = null
        canvas.restore()

        // Body: opaque white at rest, milky glass while travelling — never see-through dark.
        val bodyAlpha = (255 - 70 * g).roundToInt().coerceIn(0, 255)
        val wash = (0.06f + 0.10f * g) * trackOn
        knobPaint.color = blend(Color.argb(bodyAlpha, 255, 255, 255),
            Color.argb(bodyAlpha, 214, 250, 224), wash.coerceIn(0f, 1f))
        canvas.drawCircle(cx, cy, r, knobPaint)

        // Top gloss: a soft white sheen across the upper half.
        glossRect.set(cx - r * 0.86f, cy - r * 0.92f, cx + r * 0.86f, cy + r * 0.10f)
        glossPaint.shader = LinearGradient(
            0f, glossRect.top, 0f, glossRect.bottom,
            Color.argb((150 - 40 * g).roundToInt().coerceIn(0, 255), 255, 255, 255),
            Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 0.98f, glossPaint)
        glossPaint.shader = null

        // Bright rim that grows with the glass so the bubble reads as glass.
        rimPaint.strokeWidth = (0.9f + 0.7f * g) * dens
        rimPaint.color = Color.argb((70 + 130 * g).roundToInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawCircle(cx, cy, r - rimPaint.strokeWidth * 0.5f, rimPaint)

        // A thin cool hairline on the outside sells the bubble edge over the green track.
        if (g > 0.05f) {
            rimPaint.strokeWidth = 0.7f * dens
            rimPaint.color = Color.argb((70 * g).roundToInt().coerceIn(0, 255), 30, 52, 40)
            canvas.drawCircle(cx, cy, r + rimPaint.strokeWidth * 0.5f, rimPaint)
        }
    }

    @Suppress("unused")
    private fun unusedOnColor() = onColor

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
