package com.oclock.liquidglass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs

/** Small, finger-following page indicator with a springy liquid tail. */
internal class HomePageDotsView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val capsule = RectF()
    private val follower = FloatValueHolder(0f)
    private val spring = SpringAnimation(follower).apply {
        spring = SpringForce(0f).apply { stiffness = 280f; dampingRatio = .66f }
        addUpdateListener { _, _, _ -> invalidate() }
    }
    private var count = 1
    private var currentPage = 0
    private var position = 0f
    private var ink = Color.WHITE

    init { tag = "homePageDots"; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

    fun setInk(color: Int) { if (ink != color) { ink = color; invalidate() } }
    fun setPages(pageCount: Int, page: Int, scrollPosition: Float) {
        val newCount = pageCount.coerceAtLeast(1)
        val changed = count != newCount
        count = newCount
        currentPage = page.coerceIn(0, count - 1)
        contentDescription = "صفحة ${currentPage + 1} من $count"
        val next = scrollPosition.coerceIn(0f, (count - 1).toFloat())
        if (changed) {
            spring.cancel()
            position = next
            follower.value = next
        } else setScrollPosition(next)
        invalidate()
    }
    fun setScrollPosition(value: Float) {
        val next = value.coerceIn(0f, (count - 1).toFloat())
        if (abs(position - next) < .0001f) return
        position = next
        if (isAttachedToWindow) spring.animateToFinalPosition(next)
        else { spring.cancel(); follower.value = next }
        invalidate()
    }
    override fun onDetachedFromWindow() {
        spring.cancel(); follower.value = position
        super.onDetachedFromWindow()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cy = height * .5f
        paint.color = ink
        if (count > 9) {
            paint.textSize = 12f * resources.displayMetrics.scaledDensity
            paint.textAlign = Paint.Align.CENTER
            val text = "${currentPage + 1} / $count"
            canvas.drawText(text, width * .5f, cy - (paint.ascent() + paint.descent()) * .5f, paint)
            return
        }
        val gap = 10f * density
        val start = width * .5f - (count - 1) * gap * .5f
        val small = 1.5f * density
        paint.alpha = 150
        for (i in 0 until count) canvas.drawCircle(start + i * gap, cy, small, paint)
        val head = start + position * gap
        val tail = start + follower.value.coerceIn(-.35f, count - 1f + .35f) * gap
        // Bound the stretch so a multi-page jump never covers the entire row.
        val clampedTail = tail.coerceIn(head - 22f * density, head + 22f * density)
        val radius = 3.3f * density
        capsule.set(minOf(head, clampedTail) - radius, cy - radius,
            maxOf(head, clampedTail) + radius, cy + radius)
        paint.alpha = 255
        canvas.drawRoundRect(capsule, radius, radius, paint)
    }
}
