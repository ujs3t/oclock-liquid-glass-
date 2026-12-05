package com.oclock.liquidglass

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

/**
 * Small liquid-glass lens that grows from the top-center while the user pulls
 * down to search. It is intentionally lightweight: one shared glass surface,
 * two text glyphs, and RenderThread transforms only.
 */
internal class HomeSearchPullView(
    context: Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    shell: View
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    private val glass = HomeGlassFrame(context, backdrop, perf, shell, 27f, 1.18f)
    private val arrow = TextView(context).apply {
        text = "⌄"
        textSize = 23f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        includeFontPadding = false
    }
    private val label = TextView(context).apply {
        text = "اسحب للبحث"
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD)
        setShadowLayer(3 * density, 0f, density, 0x99000000.toInt())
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
        addView(glass, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(16), 0)
        }
        content.addView(arrow, LinearLayout.LayoutParams(dp(26), dp(30)))
        content.addView(label, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        glass.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun show() {
        animate().cancel()
        visibility = VISIBLE
    }

    /**
     * Elastic follow: direct for the first part, softly resisted past the open
     * point. The lens starts above the top inset and emerges with the pull.
     */
    fun setPull(value: Float, openReady: Boolean) {
        val p = value.coerceIn(0f, 1.35f)
        progress = p
        ready = openReady
        val visual = min(p, 1f)
        val overshoot = (p - 1f).coerceAtLeast(0f)
        translationY = (visual * dp(82) + overshoot * dp(20)).toFloat()
        val scale = 0.82f + 0.18f * visual + 0.025f * overshoot
        scaleX = scale
        scaleY = scale
        alpha = (p * 2.4f).coerceIn(0f, 1f)
        arrow.rotation = if (openReady) 180f else (visual * 110f)
        if(lastReady!=openReady) {
            lastReady=openReady
            label.text = if (openReady) "اترك للبحث" else "اسحب للبحث"
        }
        glass.invalidate()
    }

    fun hide(animated: Boolean = true) {
        animate().cancel()
        if(animated && visibility==VISIBLE && alpha>0f) {
            animate().alpha(0f).scaleX(.84f).scaleY(.84f)
                .translationY(translationY-dp(10))
                .setDuration(170L)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction { resetHidden() }
                .start()
        } else resetHidden()
    }
    private fun resetHidden() {
        visibility=GONE
        alpha=0f
        translationY=0f
        scaleX=1f
        scaleY=1f
        progress=0f
        ready=false
        lastReady=null
        animate().setStartDelay(0L).setUpdateListener(null)
    }
}