package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator

/** Decorative affordance only: a touch requests system authentication, never unlocks. */
class FingerprintUnlockView(context: Context, onRequest: () -> Unit) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var reveal = 0f
    private var success = false
    private var ink = Color.WHITE
    fun setInk(value: Int) { ink = value; invalidate() }
    private var animator: ValueAnimator? = null
    init {
        contentDescription = "فتح قفل التطبيق ببصمة الجهاز"
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setOnClickListener { onRequest() }
    }
    fun state(value: String) {
        animator?.cancel()
        success = value == "success"
        val target = if (value == "scanning" || success) 1f else 0f
        animator = ValueAnimator.ofFloat(reveal, target).apply {
            duration = if (success) 420L else 260L
            interpolator = PathInterpolator(0.2f, 0.85f, 0.25f, 1f)
            addUpdateListener { reveal = it.animatedValue as Float; invalidate() }
            start()
        }
        if (value == "retry") announceForAccessibility("لم تُعرف البصمة، حاول مرة أخرى")
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.9f).scaleY(0.9f).setDuration(110L).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f)
                .setDuration(320L).setInterpolator(PathInterpolator(0.18f, 1.12f, 0.32f, 1f)).start()
        }
        return super.onTouchEvent(event)
    }
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) * 0.42f
        paint.style = Paint.Style.FILL
        paint.color = Color.argb((28 + 28 * reveal).toInt(), 180, 226, 255)
        canvas.drawCircle(cx, cy, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 1.6f * d
        paint.color = if (success) 0xff85efc0.toInt() else ink
        if (success) {
            path.reset()
            path.moveTo(cx - 9 * d, cy)
            path.lineTo(cx - 2 * d, cy + 7 * d)
            path.lineTo(cx + 11 * d, cy - 8 * d)
            canvas.drawPath(path, paint)
        } else {
            for (i in 0..3) {
                val r = (5f + i * 3.2f) * d
                canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), 195f, 225f, false, paint)
                canvas.drawLine(cx + r * 0.86f, cy + r * 0.5f, cx + r * 0.72f, cy + r * 0.86f, paint)
            }
            canvas.drawLine(cx, cy - 1 * d, cx - 3 * d, cy + 14 * d, paint)
        }
        paint.color = if (success) 0xff85efc0.toInt() else 0xffb3dfff.toInt()
        paint.strokeWidth = 2f * d
        canvas.drawArc(RectF(cx - radius, cy - radius, cx + radius, cy + radius), -90f, reveal * 360f, false, paint)
    }
    override fun onDetachedFromWindow() {
        animator?.cancel()
        animate().cancel()
        super.onDetachedFromWindow()
    }
}
