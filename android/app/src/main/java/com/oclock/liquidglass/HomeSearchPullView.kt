package com.oclock.liquidglass

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Elastic Liquid Glass capsule emerging from the top-center while pulling down
 * to open Spotlight search. Shares the dark #1D1E20 / lock-screen optical identity,
 * crisp SF-Symbol-style magnifying-glass glyph, threshold haptic pop, and smooth
 * handoff directly into the expanding search sheet.
 */
internal class HomeSearchPullView(
    context: Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    shell: View
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()

    private val glass = HomeGlassFrame(context, backdrop, perf, shell, 29f, 1.24f)
    private val tintBg = GradientDrawable().apply {
        cornerRadius = 29f * density
        // Light airy iOS 26 crystal smoked glass coat (replaces heavy opaque dark slab).
        setColor(Color.argb(122, 18, 20, 28))
        setStroke(maxOf(1, (0.9f * density).roundToInt()), Color.argb(92, 255, 255, 255))
    }
    private val glyph = MenuIconTile(context, MenuGlyph.SEARCH).apply {
        setGlyphTint(0xFFF5F6FA.toInt())
    }
    private val label = TextView(context).apply {
        text = "اسحب للبحث"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        gravity = Gravity.CENTER
        setTextColor(0xFFF5F6FA.toInt())
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        maxLines = 1
        isSingleLine = true
    }

    var progress: Float = 0f
        private set
    var ready: Boolean = false
        private set
    private var lastReady: Boolean? = null

    init {
        visibility = GONE
        alpha = 0f
        isClickable = false
        elevation = 14f * density
        addView(glass, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_RTL
            background = tintBg
            setPadding(dp(16), 0, dp(16), 0)
        }
        content.addView(glyph, LinearLayout.LayoutParams(dp(17), dp(17)).apply { marginEnd = dp(8) })
        content.addView(label, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        glass.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun show() {
        animate().cancel()
        visibility = VISIBLE
    }

    /**
     * Elastic follow: widens softly as the pull approaches the release threshold
     * so releasing flows right into the full-width top search capsule.
     */
    fun setPull(value: Float, openReady: Boolean) {
        val p = value.coerceIn(0f, 1.35f)
        progress = p
        ready = openReady
        val visual = min(p, 1f)
        val overshoot = (p - 1f).coerceAtLeast(0f)
        val eased = 1f - (1f - visual) * (1f - visual)
        translationY = (eased * dp(86) + overshoot * dp(22)).toFloat()
        val sx = 0.72f + 0.34f * eased + 0.05f * overshoot
        val sy = 0.72f + 0.28f * eased + 0.018f * overshoot
        scaleX = sx
        scaleY = sy
        alpha = (p * 2.6f).coerceIn(0f, 1f)
        glyph.rotation = (1f - eased) * -18f + if (openReady) 6f else 0f
        if (lastReady != openReady) {
            val crossed = lastReady != null
            lastReady = openReady
            label.text = if (openReady) "اترك للبحث" else "اسحب للبحث"
            tintBg.setColor(if (openReady) Color.argb(148, 24, 66, 108) else Color.argb(122, 18, 20, 28))
            tintBg.setStroke(
                maxOf(1, ((if (openReady) 1.25f else 0.9f) * density).roundToInt()),
                if (openReady) Color.argb(195, 125, 211, 252) else Color.argb(92, 255, 255, 255)
            )
            glyph.setGlyphTint(if (openReady) 0xFFE0F2FE.toInt() else 0xFFF5F6FA.toInt())
            label.setTextColor(if (openReady) 0xFFE0F2FE.toInt() else 0xFFF5F6FA.toInt())
            if (crossed) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                label.animate().cancel()
                label.scaleX = 0.90f; label.scaleY = 0.90f
                label.animate().scaleX(1f).scaleY(1f).setDuration(220L)
                    .setInterpolator(OvershootInterpolator(2.0f)).start()
                glyph.animate().cancel()
                glyph.scaleX = 1.22f; glyph.scaleY = 1.22f
                glyph.animate().scaleX(1f).scaleY(1f).setDuration(240L)
                    .setInterpolator(OvershootInterpolator(1.9f)).start()
            }
        }
        glass.invalidate()
    }

    /** Handoff fade when releasing into the expanding Spotlight search sheet. */
    fun handoffIntoSheet() {
        animate().cancel()
        if (visibility == VISIBLE) {
            animate().alpha(0f).scaleX(1.38f).scaleY(1.06f)
                .setDuration(140L)
                .setInterpolator(DecelerateInterpolator(1.5f))
                .withEndAction { resetHidden() }
                .start()
        } else resetHidden()
    }

    fun hide(animated: Boolean = true) {
        animate().cancel()
        if (animated && visibility == VISIBLE && alpha > 0f) {
            animate().alpha(0f).scaleX(0.76f).scaleY(0.76f)
                .translationY(translationY - dp(18))
                .setDuration(190L)
                .setInterpolator(DecelerateInterpolator(1.6f))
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
        glyph.rotation = 0f
        glyph.scaleX = 1f; glyph.scaleY = 1f
        label.scaleX = 1f; label.scaleY = 1f
        label.text = "اسحب للبحث"
        tintBg.setColor(Color.argb(122, 18, 20, 28))
        tintBg.setStroke(maxOf(1, (0.9f * density).roundToInt()), Color.argb(92, 255, 255, 255))
        glyph.setGlyphTint(0xFFF5F6FA.toInt())
        label.setTextColor(0xFFF5F6FA.toInt())
        animate().setStartDelay(0L).setUpdateListener(null)
    }
}
