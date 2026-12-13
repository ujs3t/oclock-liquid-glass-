package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import kotlin.math.roundToInt

/**
 * Frosted "window" behind the lock-screen date + weather readout.
 *
 * The slab is drawn with the same Liquid Glass card shader the notification cards use, but it
 * carries an explicit tint so the readout always keeps a guaranteed contrast level: light text
 * (white, or a pale colour picked in the editor) gets a dark slab behind it, dark text gets a
 * light one. The tint cross-fades whenever the chosen colours or the wallpaper polarity change,
 * and the window fades/rises in when it is first revealed instead of popping in with the row.
 */
class ToplineGlassPanel(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor,
    private val getRootShell: () -> View?
) : LinearLayout(context) {

    private val dens = resources.displayMetrics.density

    // Same card language as the notification surfaces: soft squircle, thin bezel, no cast shadow.
    private val glassHelper = LiquidGlassCardHelper(
        backdrop = backdrop,
        perf = perf,
        radiusDp = 22f,
        bezelDp = 14f,
        thickDp = 11f,
        ior = 1.48f,
        shadowInt = 0f,
        innerShadow = 0.10f,
        useBlurredBackdrop = false,
        crystalGlassMode = false
    )

    /** Slabs tuned for contrast: near-black behind light glyphs, near-white behind dark ones. */
    private val darkTint = Color.argb(214, 14, 17, 25)
    private val lightTint = Color.argb(212, 255, 255, 255)

    private var tintColor = darkTint
    private var tintAnimator: ValueAnimator? = null
    private var reveal = 0f
    private var revealAnimator: ValueAnimator? = null
    private val locBuf = IntArray(2)
    private val rootLocBuf = IntArray(2)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        setWillNotDraw(false)
        // Tight vertical padding: the window has to stay inside the band above the clock's lifted ink.
        setPadding(
            (18f * dens).roundToInt(),
            (8f * dens).roundToInt(),
            (18f * dens).roundToInt(),
            (8f * dens).roundToInt()
        )
    }

    /**
     * Cross-fades the slab between the dark and light tints. `animate = false` snaps straight to
     * the target instead of morphing.
     */
    fun setDarkBackdrop(dark: Boolean, animate: Boolean) {
        val target = if (dark) darkTint else lightTint
        if (target == tintColor) return
        tintAnimator?.cancel()
        if (!animate) {
            tintColor = target
            invalidate()
            return
        }
        val from = tintColor
        tintAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                tintColor = blend(from, target, (anim.animatedValue as Float))
                invalidate()
            }
        }.also { it.start() }
    }

    /** True while the slab is still fading in (glyphs keep their soft shadow for that moment). */
    val isFadingIn: Boolean get() = reveal < 0.999f

    /** Fades the window in and lets it settle upwards the first time it becomes visible. */
    fun revealIn() {
        if (reveal >= 0.999f && revealAnimator == null) return
        revealAnimator?.cancel()
        val from = reveal
        revealAnimator = ValueAnimator.ofFloat(from, 1f).apply {
            duration = 460L
            interpolator = DecelerateInterpolator(1.35f)
            addUpdateListener { anim ->
                reveal = anim.animatedValue as Float
                translationY = (1f - reveal) * 10f * dens
                invalidate()
            }
            addListener(object : android.animation.Animator.AnimatorListener {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    reveal = 1f
                    translationY = 0f
                    revealAnimator = null
                    invalidate()
                }
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    revealAnimator = null
                }
                override fun onAnimationStart(animation: android.animation.Animator) = Unit
                override fun onAnimationRepeat(animation: android.animation.Animator) = Unit
            })
        }.also { it.start() }
    }

    /** Drops the reveal state while hidden so the next appearance animates again. */
    fun resetReveal() {
        if (reveal == 0f && revealAnimator == null) return
        revealAnimator?.cancel()
        revealAnimator = null
        reveal = 0f
        translationY = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 1 || height <= 1) return
        val rootShell = getRootShell()
        getLocationInWindow(locBuf)
        val ox: Float
        val oy: Float
        if (rootShell != null) {
            rootShell.getLocationInWindow(rootLocBuf)
            ox = (locBuf[0] - rootLocBuf[0]).toFloat()
            oy = (locBuf[1] - rootLocBuf[1]).toFloat()
        } else {
            ox = locBuf[0].toFloat()
            oy = locBuf[1].toFloat()
        }
        val tint = if (reveal >= 0.999f) {
            tintColor
        } else {
            Color.argb(
                (Color.alpha(tintColor) * reveal).roundToInt(),
                Color.red(tintColor),
                Color.green(tintColor),
                Color.blue(tintColor)
            )
        }
        glassHelper.draw(this, canvas, tint, ox, oy)
    }

    private fun blend(from: Int, to: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * f).roundToInt()
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * f).roundToInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * f).roundToInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f).roundToInt()
        return Color.argb(a, r, g, b)
    }
}
