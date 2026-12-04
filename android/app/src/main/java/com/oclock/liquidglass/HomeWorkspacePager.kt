package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

internal class HomeWorkspacePager(context: Context, private val changed: (Int) -> Unit) : FrameLayout(context) {
    var currentPage = 0; private set
    var isMoving = false; private set
    var onSettled: () -> Unit = {}
    /** Fired for every real scroll delta so live glass can follow the wallpaper. */
    var onScrolled: () -> Unit = {}
    /** Pages with live glass must not be frozen into a hardware texture while swiping. */
    var shouldCachePage: (Int) -> Boolean = { true }
    private fun beginMotion() {
        if(isMoving) return
        isMoving=true
        for(i in 0 until childCount) {
            val page=getChildAt(i)
            val cache=shouldCachePage(i)
            if(cache && isHardwareAccelerated && kotlin.math.abs(i*width-scrollX)<=width*2) page.setLayerType(View.LAYER_TYPE_HARDWARE,null)
            else page.setLayerType(View.LAYER_TYPE_NONE,null)
        }
    }
    private fun finishMotion() {
        val wasMoving=isMoving; isMoving=false
        for(i in 0 until childCount) getChildAt(i).setLayerType(View.LAYER_TYPE_NONE,null)
        if(wasMoving) onSettled()
    }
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
        changed(currentPage) // Prepare target + neighbors before capturing their hardware layers.
        if (animated && width > 0 && scrollX!=target) {
            beginMotion()
            animation = ValueAnimator.ofInt(scrollX, target).apply {
                duration = (180f+160f*(abs(target-scrollX).toFloat()/width).coerceAtMost(1f)).toLong()
                interpolator = PathInterpolator(.22f,.8f,.2f,1f)
                addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
                addListener(object: AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) { finishMotion() }
                })
            }; animation?.start()
        } else { scrollTo(target, 0); finishMotion() }
    }
    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) getChildAt(i).layout(i * width, 0, (i + 1) * width, height)
        if (changed && !swiping) scrollTo(currentPage * width, 0)
    }
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (l != oldl) onScrolled()
    }
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animation?.cancel()
                downX = ev.x; downY = ev.y; startScroll = scrollX; swiping = false
                velocity?.recycle(); velocity = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - downX) > slop && abs(ev.x - downX) > abs(ev.y - downY) * 1.2f) {
                swiping = true; animation?.cancel(); beginMotion(); parent?.requestDisallowInterceptTouchEvent(true); return true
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
    // No recursive child invalidation while scrolling: cached page display lists
    // are translated by RenderThread. Refresh wallpaper coordinates once settled.
    fun stop() { animation?.cancel(); animation=null; velocity?.recycle(); velocity=null; swiping=false; finishMotion() }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
}
