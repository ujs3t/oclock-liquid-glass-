package com.oclock.liquidglass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Minimalist normal-blur pull-down indicator capsule emerging smoothly from the
 * top-center while swiping down on Home to open iOS 26/27 Spotlight search.
 * Intentionally uses pure Gaussian frosted blur (zero Liquid Glass lens refraction)
 * with a soft fading directional white inner shadow (no closed outline stroke) and
 * pairs with LauncherHomeView's live scrubbed full-screen blur veil so the handoff
 * into Spotlight feels continuous, weightless, and completely seamless.
 */
internal class HomeSearchPullView(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState,
    @Suppress("UNUSED_PARAMETER") perf: PerfMonitor,
    private val shell: View
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private val smoothEase = PathInterpolator(0.18f, 0.78f, 0.28f, 1f)
    private val exitEase = PathInterpolator(0.32f, 0.06f, 0.22f, 1f)

    private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rimRect = RectF()
    private val rimShader: Any? = if (Build.VERSION.SDK_INT >= 33) HomeInnerLight.createGpuShader() else null
    private var rimFallbackBmp: Bitmap? = null
    private var rimAlpha: Int = 188
    private val loc = IntArray(2)
    private val shellLoc = IntArray(2)

    private val frostSurface = object : FrameLayout(context) {
        init {
            setWillNotDraw(false)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, v.height * 0.5f)
                }
            }
        }
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            rimRect.set(0f, 0f, w.toFloat(), h.toFloat())
            rimFallbackBmp = null
        }
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val blurred = backdrop.blurredShader
            if (blurred != null && canvas.isHardwareAccelerated) {
                getLocationInWindow(loc)
                shell.getLocationInWindow(shellLoc)
                val ox = (loc[0] - shellLoc[0]).toFloat()
                val oy = (loc[1] - shellLoc[1]).toFloat()
                blurPaint.shader = blurred
                canvas.save()
                canvas.translate(-ox, -oy)
                canvas.drawRect(ox, oy, ox + w, oy + h, blurPaint)
                canvas.restore()
                blurPaint.shader = null
            }
            super.onDraw(canvas)
        }
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val w = width; val h = height
            if (w <= 1 || h <= 1) return
            val r = min(w, h) * 0.5f
            rimRect.set(0f, 0f, w.toFloat(), h.toFloat())
            val drewGpu = if (Build.VERSION.SDK_INT >= 33) {
                HomeInnerLight.drawWithShader(
                    canvas, rimRect, r, density, rimPaint, rimAlpha,
                    rimShader as? android.graphics.RuntimeShader
                )
            } else false
            if (!drewGpu) {
                val bmp = rimFallbackBmp ?: HomeInnerLight.bitmap(w, h, r, density).also { rimFallbackBmp = it }
                if (bmp != null && !bmp.isRecycled) {
                    rimPaint.alpha = rimAlpha
                    canvas.drawBitmap(bmp, 0f, 0f, rimPaint)
                    rimPaint.alpha = 255
                }
            }
        }
    }

    private val tintBg = GradientDrawable().apply {
        cornerRadius = 29f * density
        // Pure clean frosted dark veil — normal blur, fading directional inner shadow, zero closed stroke.
        setColor(Color.argb(136, 28, 31, 40))
    }
    private val glyph = MenuIconTile(context, MenuGlyph.SEARCH).apply {
        setGlyphTint(0xF0FFFFFF.toInt())
    }
    private val label = TextView(context).apply {
        text = "اسحب للبحث"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        gravity = Gravity.CENTER
        setTextColor(0xF0FFFFFF.toInt())
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        maxLines = 1
        isSingleLine = true
    }

    var progress: Float = 0f
        private set
    var ready: Boolean = false
        private set
    private var lastReady: Boolean? = null
    private var hasReachedReady = false
    private val progressTrack = View(context).apply {
        background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(0x44FFFFFF) }
        pivotX = 0f
        scaleX = 0f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        visibility = GONE
        alpha = 0f
        isClickable = false
        elevation = 8f * density
        addView(frostSurface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_RTL
            background = tintBg
            setPadding(dp(16), 0, dp(16), 0)
        }
        content.addView(glyph, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(7) })
        content.addView(label, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        frostSurface.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        frostSurface.addView(progressTrack, LayoutParams(dp(104), dp(3), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(5)
        })
    }

    fun show() {
        animate().cancel()
        visibility = VISIBLE
    }

    /** Progressive soft follow coupled 1:1 with the full-screen pull blur veil. */
    fun setPull(value: Float, openReady: Boolean) {
        val p = value.coerceIn(0f, 1.35f)
        progress = p
        ready = openReady
        val visual = min(p, 1f)
        val overshoot = (p - 1f).coerceAtLeast(0f)
        // Soft rubbery ease so the pull capsule glides down weightlessly without popping.
        val eased = 1f - (1f - visual) * (1f - visual) * (1f - visual * 0.28f)
        translationY = (eased * dp(78) + overshoot * dp(24)).toFloat()
        val sx = 0.74f + 0.26f * eased + 0.045f * overshoot
        val sy = 0.74f + 0.26f * eased + 0.02f * overshoot
        scaleX = sx
        scaleY = sy
        // Smoothstep fade-in over a wider pull span so the capsule breathes in instead of snapping.
        val aT = ((p - 0.06f) / 0.72f).coerceIn(0f, 1f)
        alpha = aT * aT * (3f - 2f * aT)
        progressTrack.scaleX = (p / .72f).coerceIn(0f, 1f)
        progressTrack.alpha = (0.35f + visual * 0.65f).coerceIn(0f, 1f)
        if (openReady) hasReachedReady = true
        if (lastReady != openReady) {
            val crossed = lastReady != null
            lastReady = openReady
            label.text = if (openReady) "اترك للبحث" else if (hasReachedReady) "اترك للإلغاء" else "اسحب للبحث"
            contentDescription = label.text
            tintBg.setColor(if (openReady) Color.argb(162, 42, 46, 58) else Color.argb(136, 28, 31, 40))
            rimAlpha = if (openReady) 242 else 188
            glyph.setGlyphTint(0xFFFFFFFF.toInt())
            label.setTextColor(0xFFFFFFFF.toInt())
            if (crossed) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                label.animate().cancel()
                label.alpha = 0.58f
                label.animate().alpha(1f).setDuration(280L).setInterpolator(smoothEase).start()
                glyph.animate().cancel()
                glyph.scaleX = 1.16f; glyph.scaleY = 1.16f
                glyph.animate().scaleX(1f).scaleY(1f).setDuration(320L).setInterpolator(smoothEase).start()
            }
        }
        frostSurface.invalidate()
    }

    /** Weightless downward melt into the live full-screen normal-blur Spotlight overlay (no abrupt jerk back). */
    fun handoffIntoSheet() {
        animate().cancel()
        if (visibility == VISIBLE) {
            animate().alpha(0f).scaleX(1.14f).scaleY(0.88f)
                .translationY(translationY + dp(26))
                .setDuration(340L)
                .setInterpolator(smoothEase)
                .withEndAction { resetHidden() }
                .start()
        } else resetHidden()
    }

    fun hide(animated: Boolean = true) {
        animate().cancel()
        if (animated && visibility == VISIBLE && alpha > 0f) {
            animate().alpha(0f).scaleX(0.78f).scaleY(0.78f)
                .translationY(translationY - dp(24))
                .setDuration(330L)
                .setInterpolator(exitEase)
                .withEndAction { resetHidden() }
                .start()
        } else resetHidden()
    }

    private fun resetHidden() {
        visibility = GONE
        alpha = 0f
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
        progress = 0f
        ready = false
        lastReady = null
        hasReachedReady = false
        progressTrack.scaleX = 0f
        contentDescription = null
        glyph.scaleX = 1f; glyph.scaleY = 1f
        label.alpha = 1f
        label.text = "اسحب للبحث"
        tintBg.setColor(Color.argb(136, 28, 31, 40))
        rimAlpha = 188
        glyph.setGlyphTint(0xF0FFFFFF.toInt())
        label.setTextColor(0xF0FFFFFF.toInt())
        animate().setStartDelay(0L).setUpdateListener(null)
    }
}
