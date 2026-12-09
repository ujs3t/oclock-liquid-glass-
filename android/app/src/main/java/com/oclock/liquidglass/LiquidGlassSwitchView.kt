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
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Liquid-glass switch matching the iOS 27 reference clip.
 *
 * The visual states come straight from the reference frames:
 *  - off: a light milky track with a small white thumb resting on the left;
 *  - while it travels: the thumb inflates into a large transparent glass bubble that spills
 *    past the track, and the green fill wipes in from the left behind it;
 *  - on: the bubble shrinks back into the small white thumb on the right over a green track.
 *
 * Gestures: a tap flips with a springy bubble, a long press swells the glass thumb with a light
 * haptic, and a slow horizontal drag moves it one-to-one with the finger. Everything is drawn
 * with plain shapes and gradients — no blur, layers or allocations per frame — so a sheet full
 * of switches stays smooth.
 */
@SuppressLint("ClickableViewAccessibility")
class LiquidGlassSwitchView(
    context: Context,
    private val onColor: Int = 0xFF34C759.toInt()
) : View(context) {

    companion object {
        const val VIEW_W_DP = 56f
        const val VIEW_H_DP = 40f
        private const val TRACK_H_DP = 27f
        private const val TRACK_INSET_DP = 3f
        private const val THUMB_PAD_DP = 3f
        private const val BUBBLE_DP = 36f
    }

    var isChecked: Boolean = false
        private set

    /** Asked when a gesture ends on the opposite side; the owner flips its model. */
    var onToggleRequest: (() -> Unit)? = null
    var onGrabHaptic: (() -> Unit)? = null

    private val dens = resources.displayMetrics.density
    private val slop = 6f * dens
    private val ui = Handler(Looper.getMainLooper())

    private var frac = 0f
    private var lift = 0f
    private var anim: ValueAnimator? = null
    private var liftAnim: ValueAnimator? = null

    private var downX = 0f
    private var downY = 0f
    private var startFrac = 0f
    private var tracking = false
    private var dragging = false
    private var longPress: Runnable? = null

    private val track = RectF()
    private val thumb = RectF()
    private val innerShade = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * dens
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbBase = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * dens
    }
    private val thumbHairline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.7f * dens
    }

    // Unit-space gradients, reused every frame by translating/scaling the canvas.
    private val unitShadow = RadialGradient(
        0f, 0.16f, 1.02f,
        intArrayOf(Color.argb(58, 10, 16, 24), Color.argb(16, 10, 16, 24), Color.TRANSPARENT),
        floatArrayOf(0.45f, 0.78f, 1f), Shader.TileMode.CLAMP
    )
    private val unitBody = RadialGradient(
        0f, 0f, 1f,
        intArrayOf(
            Color.argb(96, 255, 255, 255),
            Color.argb(34, 244, 248, 253),
            Color.argb(86, 234, 240, 248),
            Color.argb(168, 255, 255, 255)
        ),
        floatArrayOf(0f, 0.55f, 0.84f, 1f), Shader.TileMode.CLAMP
    )
    private val unitGloss = RadialGradient(
        -0.16f, -0.36f, 0.86f,
        intArrayOf(Color.argb(140, 255, 255, 255), Color.argb(40, 255, 255, 255), Color.TRANSPARENT),
        floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
    )
    private val unitFringe = RadialGradient(
        0f, 0f, 1f,
        intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(90, 210, 235, 255)),
        floatArrayOf(0.72f, 0.88f, 1f), Shader.TileMode.CLAMP
    )
    private var offShader: LinearGradient? = null
    private var onShader: LinearGradient? = null
    private var lastShaderH = -1f

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "تبديل"
        layoutParams = ViewGroup.LayoutParams(
            (VIEW_W_DP * dens).roundToInt(), (VIEW_H_DP * dens).roundToInt()
        )
    }

    fun setChecked(on: Boolean, animated: Boolean) {
        val target = if (on) 1f else 0f
        if (isChecked == on && anim == null && abs(frac - target) < 0.001f) return
        isChecked = on
        anim?.cancel()
        if (!animated) {
            anim = null
            frac = target
            invalidate()
        } else {
            anim = ValueAnimator.ofFloat(frac, target).apply {
                duration = 360L
                interpolator = OvershootInterpolator(0.85f)
                addUpdateListener { a ->
                    frac = (a.animatedValue as Float).coerceIn(-0.05f, 1.05f)
                    invalidate()
                }
                start()
            }
        }
    }

    private fun animateLift(target: Float, duration: Long) {
        liftAnim?.cancel()
        liftAnim = ValueAnimator.ofFloat(lift, target).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator(1.9f)
            addUpdateListener { a ->
                lift = a.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                anim?.cancel()
                tracking = true
                dragging = false
                downX = ev.x
                downY = ev.y
                startFrac = frac
                animateLift(0.55f, 140L)
                val r = Runnable {
                    if (tracking && isEnabled) {
                        // Grabbed: the glass thumb swells and stays under the finger.
                        animateLift(1f, 170L)
                        val haptic = onGrabHaptic
                        if (haptic != null) haptic()
                        else performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        invalidate()
                    }
                }
                longPress = r
                ui.postDelayed(r, 340L)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (!dragging && abs(dy) > slop && abs(dy) > abs(dx)) {
                    // Vertical intent wins: hand the gesture back so the sheet can scroll.
                    tracking = false
                    longPress?.let { ui.removeCallbacks(it) }
                    longPress = null
                    animateLift(0f, 160L)
                    return false
                }
                if (!dragging && abs(dx) > slop && abs(dx) > abs(dy) * 1.1f) {
                    dragging = true
                    longPress?.let { ui.removeCallbacks(it) }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    animateLift(1f, 160L)
                }
                if (dragging) {
                    val travel = travelPx().coerceAtLeast(1f)
                    frac = (startFrac + dx / travel).coerceIn(-0.08f, 1.08f)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!tracking) return false
                tracking = false
                longPress?.let { ui.removeCallbacks(it) }
                longPress = null
                parent?.requestDisallowInterceptTouchEvent(false)
                animateLift(0f, 260L)
                if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    setChecked(isChecked, animated = true)
                    return true
                }
                val target = if (dragging) frac >= 0.5f else !isChecked
                dragging = false
                performClick()
                if (target != isChecked) {
                    // The owner updates the model and calls setChecked(); the thumb never flips
                    // itself, so gestures during a slow settle cannot desynchronise the state.
                    onToggleRequest?.invoke()
                } else {
                    setChecked(isChecked, animated = true)
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** Pure bubble geometry so the travel animation can be asserted without a device. */
    internal fun bubbleShape(t: Float, lift: Float): Pair<Float, Float> {
        val baseR = (TRACK_H_DP - THUMB_PAD_DP * 2f) * 0.5f
        val bump = sin(t.coerceIn(0f, 1f) * PI).toFloat()
        val glass = bump.coerceIn(0f, 1f)
        val swell = (lift * 0.16f + glass + lift * glass * 0.25f).coerceIn(0f, 1.25f)
        val maxR = BUBBLE_DP * 0.5f
        val r = baseR + (maxR - baseR) * swell.coerceIn(0f, 1f) + lift * 0.6f
        return r to glass
    }

    private fun trackPad() = TRACK_INSET_DP * dens
    private fun thumbPad() = THUMB_PAD_DP * dens
    private fun baseRadius() = (TRACK_H_DP * dens - thumbPad() * 2f) * 0.5f
    private fun travelPx() = track.width() - thumbPad() * 2f - baseRadius() * 2f

    /** Green fill progress; a settled switch is fully green or fully clear. */
    private fun fillProgress(t: Float) = t.coerceIn(0f, 1f)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 8f || h <= 8f) return

        val pad = trackPad()
        val trackH = (TRACK_H_DP * dens).coerceAtMost(h - 2f)
        track.set(pad, (h - trackH) * 0.5f, w - pad, (h + trackH) * 0.5f)
        val rad = track.height() * 0.5f
        val t = frac.coerceIn(0f, 1f)

        ensureTrackShaders()

        // 1. Soft drop shadow under the whole capsule.
        canvas.save()
        canvas.translate(track.centerX(), track.centerY() + 1.2f * dens)
        canvas.scale(track.width() * 0.56f, track.height() * 0.72f)
        shadowPaint.shader = unitShadow
        canvas.drawCircle(0f, 0f, 1f, shadowPaint)
        shadowPaint.shader = null
        canvas.restore()

        // 2. Milky off track, then the green fill wiping in from the left.
        trackPaint.shader = offShader
        canvas.drawRoundRect(track, rad, rad, trackPaint)
        val fillT = fillProgress(t)
        if (fillT > 0.001f) {
            fillPaint.shader = onShader
            canvas.save()
            canvas.clipRect(track.left, track.top, track.left + track.width() * fillT, track.bottom)
            canvas.drawRoundRect(track, rad, rad, fillPaint)
            canvas.restore()
            fillPaint.shader = null
        }
        trackPaint.shader = null

        // 3. Track rim: bright top hairline plus a quiet inner shade for thickness.
        rimPaint.color = Color.argb(150, 255, 255, 255)
        canvas.drawRoundRect(track, rad, rad, rimPaint)
        rimPaint.color = Color.argb(45, 12, 18, 28)
        innerShade.set(track.left, track.top + rad * 0.7f, track.right, track.bottom)
        canvas.drawRoundRect(innerShade, rad, rad, rimPaint)

        // 4. The thumb: opaque white when resting, an inflated glass bubble while it travels.
        val baseR = baseRadius()
        val (rDp, glass) = bubbleShape(frac, lift)
        val r = rDp * dens

        val travel = travelPx().coerceAtLeast(1f)
        var cx = track.left + thumbPad() + baseR + travel * frac.coerceIn(-0.05f, 1.05f)
        cx = cx.coerceIn(r + 1.2f * dens, (w - r - 1.2f * dens).coerceAtLeast(r + 1.2f * dens))
        val cy = h * 0.5f
        thumb.set(cx - r, cy - r, cx + r, cy + r)

        // Ambient shadow that grows with the bubble so it reads as floating glass.
        canvas.save()
        canvas.translate(cx, cy + r * 0.1f)
        canvas.scale(r * 1.06f, r * 1.02f)
        shadowPaint.shader = unitShadow
        canvas.drawCircle(0f, 0f, 1f, shadowPaint)
        shadowPaint.shader = null
        canvas.restore()

        // Opaque white core of the resting thumb, fading out as glass takes over.
        val coreAlpha = (250f * (1f - glass * 0.78f)).roundToInt().coerceIn(0, 255)
        thumbBase.color = Color.argb(coreAlpha, 252, 253, 255)
        canvas.drawCircle(cx, cy, r, thumbBase)

        // The glass body: milky centre, brighter wall, cool fringe at the rim.
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(r, r)
        bubblePaint.shader = unitBody
        canvas.drawCircle(0f, 0f, 1f, bubblePaint)
        bubblePaint.shader = unitFringe
        canvas.drawCircle(0f, 0f, 1f, bubblePaint)
        glossPaint.shader = unitGloss
        canvas.drawCircle(0f, 0f, 1f, glossPaint)
        glossPaint.shader = null
        bubblePaint.shader = null
        canvas.restore()

        // Rim and a faint outer hairline for definition over both track colours.
        thumbRim.color = Color.argb((150 + 80 * glass).roundToInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawCircle(cx, cy, r, thumbRim)
        thumbHairline.color = Color.argb((55 + 30 * glass).roundToInt().coerceIn(0, 255), 40, 52, 68)
        canvas.drawCircle(cx, cy, r + 0.35f * dens, thumbHairline)

        // Specular streak near the top edge, like the reference glass.
        rimPaint.strokeWidth = 1.4f * dens
        rimPaint.color = Color.argb(165, 255, 255, 255)
        canvas.drawArc(thumb, 200f, 62f, false, rimPaint)
        rimPaint.strokeWidth = 0.9f * dens
    }

    private fun ensureTrackShaders() {
        if (lastShaderH == track.height() && offShader != null) return
        lastShaderH = track.height()
        offShader = LinearGradient(
            0f, track.top, 0f, track.bottom,
            Color.argb(206, 232, 235, 241), Color.argb(214, 214, 218, 226),
            Shader.TileMode.CLAMP
        )
        onShader = LinearGradient(
            0f, track.top, 0f, track.bottom,
            Color.argb(255, Color.red(onColor), Color.green(onColor), Color.blue(onColor)),
            Color.argb(255, (Color.red(onColor) * 0.82f).roundToInt(), (Color.green(onColor) * 0.86f).roundToInt(), (Color.blue(onColor) * 0.84f).roundToInt()),
            Shader.TileMode.CLAMP
        )
    }
}
