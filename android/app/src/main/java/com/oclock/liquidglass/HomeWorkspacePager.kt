package com.oclock.liquidglass

import android.content.Context
import android.view.Choreographer
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Horizontal workspace pager.
 *
 * Paging is spring-driven (the same integrator as the unlock transition), so a page
 * snap keeps the finger's momentum and can be caught mid-flight. Pages also gain a
 * restrained parallax + depth scale while moving, which is what makes the wallpaper
 * and the glass behind them read as one continuous surface.
 */
internal class HomeWorkspacePager(context: Context, private val changed: (Int) -> Unit) : FrameLayout(context) {
    var currentPage = 0; private set
    var isMoving = false; private set
    var onSettled: () -> Unit = {}
    /** Fired for every real scroll delta so live glass can follow the wallpaper. */
    var onScrolled: () -> Unit = {}
    /** Pages with live glass must not be frozen into a hardware texture while swiping. */
    var shouldCachePage: (Int) -> Boolean = { true }

    private val snap = UnlockSpring(stiffness = 330f, damping = 36f, initialValue = 0f)
    private var snapRunning = false
    private var snapLastNs = 0L
    private var snapTargetPx = 0
    private var releaseVelocity = 0f

    private val snapCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!snapRunning) return
            val dt = if (snapLastNs == 0L) 0.016f
            else ((frameTimeNanos - snapLastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            snapLastNs = frameTimeNanos
            val maxScroll = ((childCount - 1).coerceAtLeast(0)) * width
            val value = snap.step(dt)
            when {
                value <= 0f -> { snap.clampTo(0f); scrollTo(0, 0); land() }
                value >= maxScroll.toFloat() -> { snap.clampTo(maxScroll.toFloat()); scrollTo(maxScroll, 0); land() }
                snap.atRest(positionEpsilon = 0.7f, velocityEpsilon = 6f) -> { scrollTo(snapTargetPx, 0); land() }
                else -> {
                    scrollTo(value.roundToInt(), 0)
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }
    }

    private fun land() {
        snapRunning = false
        snapLastNs = 0L
        applyParallax()
        finishMotion()
    }

    private fun beginMotion() {
        if (isMoving) return
        isMoving = true
        // Live pages stay unfrozen: no full-screen hardware texture is allocated
        // at the first touch (that allocation was the hitch at the start of a
        // swipe) and any layer left over from elsewhere is released now.
        for (i in 0 until childCount) getChildAt(i).setLayerType(View.LAYER_TYPE_NONE, null)
    }

    private fun finishMotion() {
        val wasMoving = isMoving
        isMoving = false
        if (wasMoving) onSettled()
    }

    private var downX = 0f
    private var downY = 0f
    private var startScroll = 0
    private var swiping = false
    private var velocity: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init { clipChildren = true; layoutDirection = View.LAYOUT_DIRECTION_LTR }

    fun showPage(page: Int, animated: Boolean = true) {
        currentPage = page.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        snapRunning = false
        snapLastNs = 0L
        Choreographer.getInstance().removeFrameCallback(snapCallback)
        val target = currentPage * width
        changed(currentPage) // Prepare target + neighbors before capturing their hardware layers.
        if (animated && width > 0 && scrollX != target) {
            beginMotion()
            snapTargetPx = target
            // Momentum from the finger (or a previous snap) becomes the spring's start.
            snap.adopt(scrollX.toFloat(), releaseVelocity.coerceIn(-4200f, 4200f))
            releaseVelocity = 0f
            snap.retarget(target.toFloat())
            snapRunning = true
            snapLastNs = 0L
            Choreographer.getInstance().postFrameCallback(snapCallback)
        } else {
            releaseVelocity = 0f
            scrollTo(target, 0)
            applyParallax()
            finishMotion()
        }
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) getChildAt(i).layout(i * width, 0, (i + 1) * width, height)
        if (changed && !swiping) scrollTo(currentPage * width, 0)
        applyParallax()
    }

    /**
     * Depth while moving: the page under the finger stays flat, neighbours sit
     * back. Past the first/last page the page itself compresses and dims, so the
     * end of the workspace is felt instead of the row going rigid.
     */
    private fun applyParallax() {
        if (width <= 0) return
        val center = scrollX + width * 0.5f
        val maxScroll = ((childCount - 1).coerceAtLeast(0)) * width
        val over = when {
            scrollX < 0 -> -scrollX.toFloat()
            scrollX > maxScroll -> (scrollX - maxScroll).toFloat()
            else -> 0f
        }
        val edge = (over / (width * 0.34f)).coerceIn(0f, 1f)
        for (i in 0 until childCount) {
            val page = getChildAt(i)
            val pageCenter = i * width + width * 0.5f
            val u = ((pageCenter - center) / width).coerceIn(-1.2f, 1.2f)
            val depth = 1f - 0.045f * abs(u).coerceAtMost(1f)
            page.scaleX = depth * (1f - 0.07f * edge)
            page.scaleY = depth * (1f - 0.07f * edge)
            page.translationX = -u * width * 0.055f
            page.alpha = (1f - 0.16f * abs(u).coerceAtMost(1f)) * (1f - 0.22f * edge)
        }
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (l != oldl) {
            applyParallax()
            onScrolled()
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Catching a moving page: freeze it where it is and adopt its momentum.
                if (snapRunning) { snapRunning = false; Choreographer.getInstance().removeFrameCallback(snapCallback) }
                downX = ev.x; downY = ev.y; startScroll = scrollX; swiping = false
                velocity?.recycle(); velocity = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - downX) > slop && abs(ev.x - downX) > abs(ev.y - downY) * 1.2f) {
                swiping = true; beginMotion(); parent?.requestDisallowInterceptTouchEvent(true); return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { velocity?.recycle(); velocity = null }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        velocity?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val raw = startScroll + (downX - ev.x)
                scrollTo(rubberBand(raw), 0)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity?.computeCurrentVelocity(1000)
                val speed = velocity?.xVelocity ?: 0f
                val page = if (ev.actionMasked == MotionEvent.ACTION_CANCEL) currentPage
                else if (abs(speed) > 520f) currentPage + if (speed < 0) 1 else -1
                else (scrollX.toFloat() / width.coerceAtLeast(1)).roundToInt().coerceIn(0, (childCount - 1).coerceAtLeast(0))
                releaseVelocity = if (ev.actionMasked == MotionEvent.ACTION_CANCEL) 0f else -speed * 0.85f
                swiping = false
                velocity?.recycle(); velocity = null
                showPage(page)
            }
        }
        return true
    }

    /** iOS-style edge resistance: the page rubber-bands instead of hard-stopping. */
    private fun rubberBand(raw: Float): Int {
        val maxScroll = (((childCount - 1).coerceAtLeast(0)) * width).toFloat()
        val overscroll = (width * 0.22f).coerceAtLeast(56f)
        return when {
            raw < 0f -> (-(1f - 1f / (1f + (-raw) / overscroll)) * overscroll).roundToInt()
            raw > maxScroll -> (maxScroll + (1f - 1f / (1f + (raw - maxScroll) / overscroll)) * overscroll).roundToInt()
            else -> raw.roundToInt()
        }
    }

    // No recursive child invalidation while scrolling: cached page display lists
    // are translated by RenderThread. Refresh wallpaper coordinates once settled.
    fun stop() {
        snapRunning = false
        snapLastNs = 0L
        Choreographer.getInstance().removeFrameCallback(snapCallback)
        velocity?.recycle(); velocity = null
        swiping = false
        markRest()
        finishMotion()
    }

    private fun markRest() {
        for (i in 0 until childCount) {
            val page = getChildAt(i)
            page.scaleX = 1f; page.scaleY = 1f; page.translationX = 0f
            page.alpha = 1f
        }
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
}
