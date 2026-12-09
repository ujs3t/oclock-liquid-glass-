package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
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
 * Liquid-glass switch in the style of the iOS 27 reference.
 *
 * The whole control is one refractive glass capsule: a milky shell with a bright rim, a tinted
 * inner capsule that grows with the state, and a frosted glass thumb with a curved top gloss.
 * It follows the reference footage:
 *  - a tap flips the state with a springy, slightly elastic thumb;
 *  - a long press swells the thumb ("grab") with a light haptic, and releasing toggles;
 *  - a slow horizontal drag moves the thumb one-to-one with the finger at any pace and settles
 *    to the side where it was released.
 *
 * It is deliberately cheap: two capsules and one gloss path, so a sheet full of these stays smooth.
 */
@SuppressLint("ClickableViewAccessibility")
class LiquidGlassSwitchView(
    context: Context,
    private val onColor: Int = 0xFF30D158.toInt()
) : View(context) {

    var isChecked: Boolean = false
        private set

    /** Asked when a gesture ends on the opposite side; the owner flips its model. */
    var onToggleRequest: (() -> Unit)? = null
    var onGrabHaptic: (() -> Unit)? = null

    private val dens = resources.displayMetrics.density
    private val slop = 6f * dens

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
    private val ui = Handler(Looper.getMainLooper())

    private val shell = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shellRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * dens
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * dens
    }
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = RectF()
    private val colored = RectF()
    private val thumb = RectF()
    private val gloss = Path()

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "تبديل"
        layoutParams = ViewGroup.LayoutParams((52f * dens).roundToInt(), (31f * dens).roundToInt())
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
                duration = 320L
                interpolator = OvershootInterpolator(1.1f)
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
                        // Grabbed: the thumb swells and stays under the finger until release.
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

    private fun padPx() = 3.2f * dens
    private fun baseSize() = height - padPx() * 2f
    private fun travelPx() = width - padPx() * 2f - baseSize()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 6f || h <= 6f) return
        val t = frac.coerceIn(0f, 1f)
        val rad = h * 0.5f
        track.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)

        // Milky glass shell: cool white when off, faintly green-tinted when on.
        shell.color = blend(Color.argb(176, 226, 229, 235), Color.argb(170, 230, 246, 236), t)
        canvas.drawRoundRect(track, rad, rad, shell)

        // Tinted inner capsule that grows with the thumb (the green "liquid").
        val pad = padPx()
        val base = (h - pad * 2f).coerceAtLeast(4f)
        val stretch = sin(t * PI).toFloat() * (5f * dens) * (1f + lift * 0.5f)
        val thumbW = (base + stretch).coerceAtMost(w - pad * 2f)
        val travel = (w - pad * 2f - thumbW).coerceAtLeast(1f)
        val left = pad + travel * frac.coerceIn(-0.05f, 1.05f)
        val fillAlpha = (200 * (0.25f + 0.75f * t)).roundToInt().coerceIn(0, 255)
        if (fillAlpha > 8) {
            fill.color = blend(
                Color.argb(0, Color.red(onColor), Color.green(onColor), Color.blue(onColor)),
                Color.argb(fillAlpha, Color.red(onColor), Color.green(onColor), Color.blue(onColor)), t
            )
            colored.set(pad, pad, (left + thumbW * 0.62f).coerceAtLeast(pad + base), h - pad)
            canvas.drawRoundRect(colored, base * 0.5f, base * 0.5f, fill)
        }

        // Outer rim: one thin bright hairline for the glass wall.
        shellRim.color = Color.argb((128 + 30 * t).roundToInt(), 255, 255, 255)
        canvas.drawRoundRect(track, rad, rad, shellRim)

        // Thumb: frosted lens that swells while grabbed, with a curved top gloss.
        val grow = lift * 1.7f * dens
        val th = base + grow * 0.7f
        val tw = (thumbW + grow * 0.35f).coerceAtMost(w - pad * 2f)
        val tl = (left + (thumbW - tw) * 0.5f).coerceIn(pad * 0.6f, (w - pad * 0.6f - tw).coerceAtLeast(pad * 0.6f))
        val tt = (h - th) * 0.5f
        thumb.set(tl, tt, tl + tw, tt + th)
        thumbPaint.color = Color.argb((206 + 22 * lift).roundToInt().coerceIn(0, 255), 250, 251, 253)
        canvas.drawRoundRect(thumb, th * 0.5f, th * 0.5f, thumbPaint)
        thumbRim.color = Color.argb((168 + 42 * lift).roundToInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawRoundRect(thumb, th * 0.5f, th * 0.5f, thumbRim)

        gloss.reset()
        gloss.addRoundRect(
            RectF(
                thumb.left + tw * 0.16f,
                thumb.top + th * 0.12f,
                thumb.right - tw * 0.16f,
                thumb.top + th * 0.44f
            ),
            th * 0.22f, th * 0.22f, Path.Direction.CW
        )
        glossPaint.color = Color.argb(126, 255, 255, 255)
        canvas.drawPath(gloss, glossPaint)
    }

    private fun blend(c0: Int, c1: Int, t: Float): Int {
        fun c(a: Int, b: Int) = (a + (b - a) * t).roundToInt().coerceIn(0, 255)
        return Color.argb(
            c(Color.alpha(c0), Color.alpha(c1)),
            c(Color.red(c0), Color.red(c1)),
            c(Color.green(c0), Color.green(c1)),
            c(Color.blue(c0), Color.blue(c1))
        )
    }
}
