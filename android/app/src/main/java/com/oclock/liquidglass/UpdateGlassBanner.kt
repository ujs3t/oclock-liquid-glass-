package com.oclock.liquidglass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** Small live-refraction notice; no blur screenshots or looping/glowing animation. */
class UpdateGlassBanner(context: Context, backdrop: LiquidGlassShaders.BackdropState, perf: PerfMonitor,
    private val shell: View) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val glass = LiquidGlassCardHelper(backdrop, perf, 24f, 12f, 8f, 1.36f, 0.14f,
        innerShadow = 0.12f, useBlurredBackdrop = true)
    private val location = IntArray(2)
    private val rootLocation = IntArray(2)
    private val label = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 12.5f
        maxLines = 3
        gravity = Gravity.CENTER_VERTICAL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val action = TextView(context).apply {
        setTextColor(0xffb3dfff.toInt())
        textSize = 12f
        gravity = Gravity.CENTER
        minimumHeight = (44f * density).roundToInt()
        setPadding((10f * density).roundToInt(), 0, (10f * density).roundToInt(), 0)
    }
    private val dismiss = TextView(context).apply {
        text = "×"
        contentDescription = "إخفاء تنبيه التحديث"
        setTextColor(Color.WHITE)
        textSize = 24f
        gravity = Gravity.CENTER
        minimumHeight = (44f * density).roundToInt()
        minimumWidth = (36f * density).roundToInt()
        setOnClickListener { hide() }
    }
    private var shownText = ""
    private var dismissedText = ""
    private val autoHide = Runnable { hide() }
    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
        setPadding((14f * density).roundToInt(), (7f * density).roundToInt(), (7f * density).roundToInt(), (7f * density).roundToInt())
        addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(action, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(dismiss, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        visibility = GONE
        isClickable = true
    }
    fun resetDismissal() { dismissedText = "" }
    fun show(message: String, actionLabel: String?, callback: (() -> Unit)?) {
        // Download progress can refresh often; don't restart entrance animations.
        if (message == dismissedText ||
            (message.startsWith("جارٍ تنزيل") && dismissedText.startsWith("جارٍ تنزيل"))) return
        val wasVisible = visibility == VISIBLE
        shownText = message
        label.text = message
        action.text = actionLabel ?: ""
        action.visibility = if (actionLabel == null) GONE else VISIBLE
        action.setOnClickListener { callback?.invoke() }
        removeCallbacks(autoHide)
        if (!wasVisible) {
            animate().cancel()
            visibility = VISIBLE
            alpha = 0f
            translationY = -12f * density
            animate().alpha(1f).translationY(0f).setDuration(260L)
                .setInterpolator(DecelerateInterpolator(1.8f)).setUpdateListener { invalidate() }.start()
        }
        invalidate()
        if (actionLabel == null || actionLabel == "تنزيل") postDelayed(autoHide, 10000L)
    }
    private fun hide() {
        dismissedText = shownText
        removeCallbacks(autoHide)
        animate().cancel()
        animate().alpha(0f).translationY(-8f * density).setDuration(180L)
            .setUpdateListener { invalidate() }.withEndAction { visibility = GONE }.start()
    }
    override fun onDraw(canvas: Canvas) {
        getLocationInWindow(location)
        shell.getLocationInWindow(rootLocation)
        glass.draw(this, canvas, Color.argb(170, 20, 24, 33),
            (location[0] - rootLocation[0]).toFloat(), (location[1] - rootLocation[1]).toFloat())
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(autoHide)
        animate().cancel()
        super.onDetachedFromWindow()
    }
}
