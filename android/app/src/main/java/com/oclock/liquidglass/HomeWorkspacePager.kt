package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

internal class HomeWorkspacePager(context: Context, private val changed: (Int) -> Unit) : FrameLayout(context) {
    var currentPage = 0; private set
    private var downX = 0f; private var downY = 0f; private var startScroll = 0
    private var swiping = false
    private var velocity: VelocityTracker? = null
    private var animation: ValueAnimator? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    init { clipChildren = true; layoutDirection = View.LAYOUT_DIRECTION_LTR }
    fun showPage(page: Int, animated: Boolean = true) {
        currentPage = page.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        animation?.cancel()
        val target = currentPage * width
        if (animated && width > 0) {
            animation = ValueAnimator.ofInt(scrollX, target).apply {
                duration = 340L; interpolator = OvershootInterpolator(0.32f)
                addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
            }; animation?.start()
        } else scrollTo(target, 0)
        changed(currentPage)
    }
    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) getChildAt(i).layout(i * width, 0, (i + 1) * width, height)
        if (changed && !swiping) scrollTo(currentPage * width, 0)
    }
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; startScroll = scrollX; swiping = false
                velocity?.recycle(); velocity = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - downX) > slop && abs(ev.x - downX) > abs(ev.y - downY) * 1.2f) {
                swiping = true; animation?.cancel(); parent?.requestDisallowInterceptTouchEvent(true); return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { velocity?.recycle(); velocity = null }
        }
        return false
    }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        velocity?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> scrollTo((startScroll + downX - ev.x).roundToInt().coerceIn(-width / 10, ((childCount - 1).coerceAtLeast(0) * width) + width / 10), 0)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity?.computeCurrentVelocity(1000)
                val speed = velocity?.xVelocity ?: 0f
                val page = if (ev.actionMasked == MotionEvent.ACTION_CANCEL) currentPage else if (abs(speed) > 550f) currentPage + if (speed < 0) 1 else -1 else (scrollX.toFloat() / width.coerceAtLeast(1)).roundToInt()
                swiping = false; velocity?.recycle(); velocity = null; showPage(page)
            }
        }
        return true
    }
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        // Shader origins are in wallpaper coordinates, not cached page coordinates.
        fun refresh(view: View) {
            if (view is HomeGlassFrame) view.invalidate()
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) refresh(view.getChildAt(i))
        }
        for (i in 0 until childCount) if (kotlin.math.abs(i * width - l) <= width) refresh(getChildAt(i))
    }
    fun stop() { animation?.cancel(); velocity?.recycle(); velocity = null; swiping = false }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
}
