package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** Live-refraction update capsule. Progress is structured data, not parsed from Arabic text. */
class UpdateGlassBanner(context: Context, backdrop: LiquidGlassShaders.BackdropState, perf: PerfMonitor,
    private val shell: View) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val ease = PathInterpolator(0.18f, 0.9f, 0.24f, 1f)
    private val glass = LiquidGlassCardHelper(
        backdrop, perf, 26f, 12f, 8f, 1.36f, 0.14f,
        innerShadow = 0.08f, useBlurredBackdrop = true,
        clockInnerOp = ShortcutInnerLight.OPACITY,
        clockInnerThick = ShortcutInnerLight.THICKNESS,
        clockInnerAngleDeg = ShortcutInnerLight.ANGLE,
        clockInnerFade = ShortcutInnerLight.FADE
    )
    private val location = IntArray(2)
    private val rootLocation = IntArray(2)
    private val meter = DownloadOrbit(context)
    private val label = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 13f
        maxLines = 2
        gravity = Gravity.END
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subtitle = TextView(context).apply {
        setTextColor(0xffc1cddc.toInt())
        textSize = 10.5f
        gravity = Gravity.END
        maxLines = 2
        text = "OClock · تحديث آمن"
    }
    private val action = TextView(context).apply {
        setTextColor(0xffc5ecff.toInt())
        textSize = 11.5f
        gravity = Gravity.CENTER
        minimumHeight = (44f * d).roundToInt()
        setPadding((12f * d).roundToInt(), 0, (12f * d).roundToInt(), 0)
        background = GradientDrawable().apply {
            cornerRadius = 18f * d
            setColor(0x2835bfff)
        }
    }
    private val dismiss = TextView(context).apply {
        text = "×"
        contentDescription = "إخفاء تنبيه التحديث دون إلغاء التنزيل"
        setTextColor(0xffc1cddc.toInt())
        textSize = 22f
        gravity = Gravity.CENTER
        minimumHeight = (48f * d).roundToInt()
        minimumWidth = (48f * d).roundToInt()
        setOnClickListener { hide() }
    }
    private var shownText = ""
    private var dismissedText = ""
    private val autoHide = Runnable { hide() }
    init {
        orientation = HORIZONTAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        gravity = Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
        setPadding((12f * d).roundToInt(), (12f * d).roundToInt(), (4f * d).roundToInt(), (12f * d).roundToInt())
        addView(meter, LayoutParams((54f * d).roundToInt(), (54f * d).roundToInt()))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding((10 * d).roundToInt(), 0, (12 * d).roundToInt(), 0)
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(subtitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (4 * d).roundToInt()
            })
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(action, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(dismiss, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        visibility = GONE
        isClickable = true
    }
    fun resetDismissal() { dismissedText = "" }
    fun setDownloadProgress(value: Float?) {
        meter.setProgress(value)
        subtitle.text = if (value != null) {
            if (value < 0) "بانتظار الشبكة · يمكنك متابعة الاستخدام" else "تنزيل آمن · يمكنك متابعة الاستخدام"
        } else "OClock · تحديث آمن"
    }
    fun show(message: String, actionLabel: String?, callback: (() -> Unit)?) {
        if (message == dismissedText ||
            (message.startsWith("جارٍ تنزيل") && dismissedText.startsWith("جارٍ تنزيل"))) return
        val wasVisible = visibility == VISIBLE
        shownText = message
        if (label.text != message) label.text = message
        action.text = actionLabel ?: ""
        action.visibility = if (actionLabel == null) GONE else VISIBLE
        action.setOnClickListener { callback?.invoke() }
        removeCallbacks(autoHide)
        if (!wasVisible) {
            animate().cancel()
            visibility = VISIBLE
            alpha = 0f
            translationY = -20f * d
            scaleX = 0.96f
            scaleY = 0.96f
            animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(440L)
                .setInterpolator(ease).setUpdateListener { invalidate() }.start()
        }
        invalidate()
        // Active downloads stay visible until dismissed; progress never replays entrance.
        if (!message.startsWith("جارٍ تنزيل") && (actionLabel == null || actionLabel == "تنزيل")) postDelayed(autoHide, 10000L)
    }
    private fun hide() {
        dismissedText = shownText
        removeCallbacks(autoHide)
        animate().cancel()
        animate().alpha(0f).translationY(-12f * d).scaleX(0.97f).scaleY(0.97f).setDuration(240L)
            .setInterpolator(ease).setUpdateListener { invalidate() }.withEndAction { visibility = GONE }.start()
    }
    override fun onDraw(canvas: Canvas) {
        getLocationInWindow(location)
        shell.getLocationInWindow(rootLocation)
        glass.draw(this, canvas, Color.argb(192, 16, 23, 34),
            (location[0] - rootLocation[0]).toFloat(), (location[1] - rootLocation[1]).toFloat())
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(autoHide)
        animate().cancel()
        super.onDetachedFromWindow()
    }
}

/** A retargetable, rounded gradient arc and interpolated percentage; no perpetual animation. */
private class DownloadOrbit(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private var fraction = 0f
    private var target: Float? = null
    private var animator: ValueAnimator? = null
    private val ease = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
    fun setProgress(value: Float?) {
        if (value == target) return
        target = value
        animator?.cancel()
        contentDescription = if (value == null) "تحديث التطبيق" else if (value < 0) "بانتظار بدء التنزيل"
            else "تم تنزيل ${(value * 100).roundToInt()} بالمئة"
        if (!isShown || value == null || value < 0) {
            fraction = (value ?: 0f).coerceIn(0f, 1f)
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(fraction, value.coerceIn(0f, 1f)).apply {
            duration = 650L
            interpolator = ease
            addUpdateListener { fraction = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bounds.set(4f * d, 4f * d, w - 4f * d, h - 4f * d)
    }
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 3f * d
        p.strokeCap = Paint.Cap.ROUND
        p.color = 0x22ffffff
        canvas.drawOval(bounds, p)
        p.shader = LinearGradient(0f, height.toFloat(), width.toFloat(), 0f,
            intArrayOf(0xff77aaff.toInt(), 0xff98f4dc.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawArc(bounds, -90f, if (target == null || target!! < 0) 52f else 360f * fraction, false, p)
        p.shader = null
        p.color = Color.WHITE
        if (target != null && target!! >= 0) {
            p.style = Paint.Style.FILL
            p.textSize = 13f * resources.displayMetrics.scaledDensity
            p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            p.textAlign = Paint.Align.CENTER
            canvas.drawText("${(fraction * 100).roundToInt()}%", cx, cy - (p.ascent() + p.descent()) / 2f, p)
        } else {
            p.strokeWidth = 1.8f * d
            canvas.drawLine(cx, cy - 8f * d, cx, cy + 6f * d, p)
            canvas.drawLine(cx - 5f * d, cy + d, cx, cy + 6f * d, p)
            canvas.drawLine(cx + 5f * d, cy + d, cx, cy + 6f * d, p)
        }
    }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) animator?.cancel()
    }
    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
