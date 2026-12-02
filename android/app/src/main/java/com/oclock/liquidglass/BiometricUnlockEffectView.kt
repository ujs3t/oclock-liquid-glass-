package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.sin

/** Non-interactive decoration. No sensor-touch claims and no unlock callback in this View. */
internal class BiometricUnlockEffectView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private var ink = Color.WHITE
    private var progress = 0f
    private var waiting = 0f
    private var verified = false
    private var lockVisible = false
    private var origin = BiometricExperiencePolicy.Anchor(0.5f, 0.16f, false)
    private var animator: ValueAnimator? = null
    private var topInset = 0f
    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
    }
    fun setInk(value: Int) { ink = value; invalidate() }
    fun setSafeTop(value: Int) { topInset = value.toFloat(); invalidate() }
    fun setLockVisible(value: Boolean) { if (lockVisible != value) { lockVisible = value; invalidate() } }
    fun state(value: String) {
        if (value == "success") return // Only playVerified starts the authenticated success effect.
        animator?.cancel()
        verified = false
        waiting = if (value == "scanning") 1f else 0f
        progress = 0f
        invalidate()
    }
    fun playVerified(anchor: BiometricExperiencePolicy.Anchor) {
        animator?.cancel()
        origin = anchor
        verified = true
        waiting = 0f
        progress = 0f
        contentDescription = "تم التحقق وفتح قفل التطبيق"
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 760L
            interpolator = PathInterpolator(0.16f, 0.84f, 0.24f, 1f)
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
        }
        animator?.start()
    }
    fun stop() {
        animator?.cancel()
        animator = null
        verified = false
        waiting = 0f
        progress = 0f
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        val t = progress.coerceIn(0f, 1f)
        if (verified && t < 1f) {
            val cx = width * origin.x
            val cy = height * origin.y
            val radius = (32f + 150f * t) * d
            val envelope = sin(t * PI).toFloat().coerceAtLeast(0f)
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(cx, cy, radius, intArrayOf(
                Color.argb((36 * envelope).toInt(), 213, 239, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, radius, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = (1.2f - 0.6f * t) * d
            for (i in 0..1) {
                val r = radius * (1f - i * 0.23f)
                paint.color = Color.argb((85 * envelope * (1f - i * 0.3f)).toInt(), 231, 246, 255)
                if (origin.edge) {
                    rect.set(cx - 18 * d - r * 0.14f, cy - r, cx + 18 * d + r * 0.14f, cy + r)
                    canvas.drawRoundRect(rect, 42 * d, 42 * d, paint)
                } else canvas.drawCircle(cx, cy, r, paint)
            }
        }
        if (!lockVisible && !verified) return
        if (verified && t >= 1f) return
        val cx = width * 0.5f
        val cy = topInset + 50f * d - (if (verified) 18f * d * t else 0f)
        val fade = if (verified) 1f - t else 0.65f + 0.25f * waiting
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 1.7f * d
        paint.color = Color.argb((Color.alpha(ink) * fade).toInt().coerceIn(0, 255), Color.red(ink), Color.green(ink), Color.blue(ink))
        canvas.save()
        val scale = if (verified) 1f + 0.12f * sin(t * PI).toFloat() else 1f
        canvas.scale(scale, scale, cx, cy)
        rect.set(cx - 7f * d, cy, cx + 7f * d, cy + 11f * d)
        canvas.drawRoundRect(rect, 3f * d, 3f * d, paint)
        val open = if (verified) (t / 0.45f).coerceIn(0f, 1f) else 0f
        path.reset()
        path.moveTo(cx + 4.5f * d, cy)
        path.lineTo(cx + 4.5f * d, cy - 4f * d)
        path.cubicTo(cx + 4.5f * d, cy - 11f * d, cx - 4.5f * d - open * 4f * d, cy - 11f * d,
            cx - 4.5f * d - open * 4f * d, cy - 3f * d - open * 5f * d)
        if (open < 0.99f) path.lineTo(cx - 4.5f * d - open * 4f * d, cy - open * 8f * d)
        canvas.drawPath(path, paint)
        canvas.restore()
    }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
}
