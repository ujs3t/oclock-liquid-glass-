package com.oclock.liquidglass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Horizontal workspace pager.
 *
 * Paging is spring-driven (the same integrator as the unlock transition), so a page
 * snap keeps the finger's momentum and can be caught mid-flight. Past the first or
 * last page the active page rubber-bands with anisotropic elastic compression, a
 * gentle 3D tilt, a liquid-glass edge sheen, and a real spring-back release instead
 * of hard-clamping on the first frame.
 */
internal class HomeWorkspacePager(
    context: Context,
    private val elasticFolderMode: Boolean = false,
    private val changed: (Int) -> Unit
) : FrameLayout(context) {
    var currentPage = 0; private set
    var isMoving = false; private set
    /** Signed edge overscroll in [-1, 1]: negative before page 0, positive past the last page. */
    var overscrollFraction = 0f; private set
    var onSettled: () -> Unit = {}
    /** Fired when a swipe or spring snap starts moving pages. */
    var onMotionStarted: () -> Unit = {}
    /** Fired for every real scroll delta so live glass and page dots can follow the scroll. */
    var onScrolled: () -> Unit = {}
    /** Fired when a previously off-screen page switches back to VISIBLE so pending edit badges sync lazily. */
    var onPageBecameVisible: ((Int) -> Unit)? = null
    /** Optional PerfMonitor for zero-overhead gated parallax timing during active recording sessions. */
    var perf: PerfMonitor? = null
    /** Fired when the user long-presses an empty area of a page without swiping. */
    var onEmptyLongPress: (() -> Unit)? = null
    // A touched editing tile registers after DOWN. The pager can then give a
    // deliberate slow move back to the tile while still intercepting fast flicks.
    private var editTouchCandidate: HomeEditItemView? = null
    internal fun registerEditTouch(tile: HomeEditItemView) { editTouchCandidate = tile }
    internal fun clearEditTouch(tile: HomeEditItemView) {
        if (editTouchCandidate === tile) editTouchCandidate = null
    }
    internal fun isFastEditPageSwipe(dx: Float, dy: Float, velocityX: Float): Boolean =
        abs(dx) > slop && abs(dx) > abs(dy) * 1.2f && abs(velocityX) >= 650f * density

    /** Pages with live glass must not be frozen into a hardware texture while swiping. */
    var shouldCachePage: (Int) -> Boolean = { true }

    private var emptyLongPressFired = false
    private val emptyLongPressRunnable = Runnable {
        if (!swiping && !snapRunning && onEmptyLongPress != null) {
            emptyLongPressFired = true
            onEmptyLongPress?.invoke()
        }
    }
    private fun cancelEmptyLongPress() { removeCallbacks(emptyLongPressRunnable) }

    private val density = resources.displayMetrics.density
    private val pageSnap = UnlockSpring(
        stiffness = if (elasticFolderMode) 285f else 330f,
        damping = if (elasticFolderMode) 22.5f else 36f,
        initialValue = 0f
    )
    private val edgeSnap = UnlockSpring(
        stiffness = if (elasticFolderMode) 195f else 210f,
        damping = if (elasticFolderMode) 19.5f else 24f,
        initialValue = 0f
    )
    private var activeSpring = pageSnap
    private var snapRunning = false
    private var snapLastNs = 0L
    private var snapTargetPx = 0
    private var releaseVelocity = 0f
    private var edgeHapticFired = false
    private var lastEdgeMag = 0f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowRect = RectF()
    private var cachedGlowW = 0
    private var cachedGlowH = 0
    private var leftGlowShader: Shader? = null
    private var rightGlowShader: Shader? = null

    private fun integrateSnap(dt: Float): Boolean {
        val maxScroll = ((childCount - 1).coerceAtLeast(0)) * width
        val maxOver = (width * 0.36f).coerceAtLeast(80f)
        val raw = activeSpring.step(dt)
        // Only bound extreme flings; never clamp at 0 or maxScroll during edge rebound,
        // otherwise releasing past the first/last page snaps instantly on frame 1.
        val value = raw.coerceIn(-maxOver, maxScroll.toFloat() + maxOver)
        if (value != raw) activeSpring.adopt(value, activeSpring.velocity * 0.25f)
        if (activeSpring.atRest(positionEpsilon = 0.7f, velocityEpsilon = 6f)) {
            activeSpring.clampTo(snapTargetPx.toFloat())
            val prevX = scrollX
            val wasMoving = isMoving
            snapRunning = false
            snapLastNs = 0L
            overscrollFraction = 0f
            isMoving = false
            scrollTo(snapTargetPx, 0)
            if (snapTargetPx == prevX) {
                applyParallax()
                onScrolled()
            }
            if (wasMoving) onSettled()
            return true
        }
        val prevScrollX = scrollX
        val nextScrollX = value.roundToInt()
        scrollTo(nextScrollX, 0)
        // Avoid double applyParallax(): scrollTo() already calls onScrollChanged() -> applyParallax()
        // whenever nextScrollX != prevScrollX. Only re-apply when rounded pixel stayed identical.
        if (nextScrollX == prevScrollX) {
            applyParallax()
        }
        return false
    }

    /** Deterministic clock for JVM/Robolectric contract tests; production uses Choreographer. */
    internal fun advanceSnapForTest(seconds: Float) {
        if (!snapRunning) return
        var remaining = seconds.coerceAtLeast(0f)
        while (remaining > 0f && snapRunning) {
            val step = minOf(remaining, 1f / 60f)
            remaining -= step
            if (integrateSnap(step)) return
        }
    }

    private val snapCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!snapRunning) return
            val dt = if (snapLastNs == 0L) 0.016f
            else ((frameTimeNanos - snapLastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            snapLastNs = frameTimeNanos
            if (!integrateSnap(dt)) {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private fun beginMotion() {
        if (isMoving) return
        isMoving = true
        // Live pages stay unfrozen: no full-screen hardware texture is allocated
        // at the first touch (that allocation was the hitch at the start of a
        // swipe) and any layer left over from elsewhere is released now.
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.layerType != View.LAYER_TYPE_NONE) c.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        onMotionStarted()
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
        val lastIndex = (childCount - 1).coerceAtLeast(0)
        currentPage = page.coerceIn(0, lastIndex)
        snapRunning = false
        snapLastNs = 0L
        Choreographer.getInstance().removeFrameCallback(snapCallback)
        val maxScroll = lastIndex * width
        val target = currentPage * width
        val fromOverscroll = scrollX < 0 || scrollX > maxScroll
        val edgeKick = if ((page > lastIndex && releaseVelocity > 0f) || (page < 0 && releaseVelocity < 0f)) {
            (releaseVelocity * 0.34f).coerceIn(-1050f, 1050f)
        } else 0f
        val shouldEdgeRebound = fromOverscroll || abs(edgeKick) > 90f
        changed(currentPage) // Prepare target + neighbors before moving.
        if (animated && width > 0 && (scrollX != target || shouldEdgeRebound)) {
            beginMotion()
            snapTargetPx = target
            activeSpring = if (shouldEdgeRebound) edgeSnap else pageSnap
            val initialVelocity = when {
                fromOverscroll -> {
                    // Dampen outward release momentum so the page stretches slightly more
                    // on a hard flick and then glides elastically home without stalling.
                    val pushingOut = (scrollX > maxScroll && releaseVelocity > 0f) || (scrollX < 0 && releaseVelocity < 0f)
                    if (pushingOut) (releaseVelocity * 0.28f).coerceIn(-780f, 780f)
                    else releaseVelocity.coerceIn(-2800f, 2800f)
                }
                abs(edgeKick) > 90f -> edgeKick
                else -> releaseVelocity.coerceIn(-4200f, 4200f)
            }
            activeSpring.adopt(scrollX.toFloat(), initialVelocity)
            releaseVelocity = 0f
            activeSpring.retarget(target.toFloat())
            snapRunning = true
            snapLastNs = 0L
            Choreographer.getInstance().postFrameCallback(snapCallback)
        } else {
            val wasMoving = isMoving
            isMoving = false
            releaseVelocity = 0f
            scrollTo(target, 0)
            applyParallax()
            if (wasMoving) onSettled()
        }
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
        val cwSpec = MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY)
        val chSpec = MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            // Skip re-measuring already-sized off-screen pages when nothing inside them requested layout.
            if (child.visibility == View.INVISIBLE && !child.isLayoutRequested &&
                child.measuredWidth == measuredWidth && child.measuredHeight == measuredHeight) {
                continue
            }
            child.measure(cwSpec, chSpec)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) getChildAt(i).layout(i * width, 0, (i + 1) * width, height)
        if (changed && !swiping) scrollTo(currentPage * width, 0)
        applyParallax()
    }

    /**
     * Depth while moving: the page under the finger stays flat, neighbours sit
     * back. Past the first/last page the edge page anchors to its stopped side,
     * compresses anisotropically, tilts slightly in 3D and softens, so hitting
     * the last page reads immediately as an elastic liquid-glass boundary.
     */
    private fun applyParallax() {
        if (width <= 0) return
        val pMon = perf
        val timing = pMon != null && pMon.isSamplingActive
        val t0 = if (timing) android.os.SystemClock.elapsedRealtimeNanos() else 0L
        val center = scrollX + width * 0.5f
        val maxScroll = ((childCount - 1).coerceAtLeast(0)) * width
        val signedOver = when {
            scrollX < 0 -> scrollX.toFloat()
            scrollX > maxScroll -> (scrollX - maxScroll).toFloat()
            else -> 0f
        }
        val over = abs(signedOver)
        val overscrollSpan = (width * 0.26f).coerceAtLeast(68f)
        val edge = (over / overscrollSpan).coerceIn(0f, 1f)
        overscrollFraction = (signedOver / overscrollSpan).coerceIn(-1f, 1f)
        if (swiping) {
            if (edge >= 0.28f && !edgeHapticFired) {
                edgeHapticFired = true
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            } else if (edge < 0.10f) {
                edgeHapticFired = false
            }
        }
        val camDist = (width * 10f * density).coerceAtLeast(1280f * density)
        val halfW = width * 0.5f
        val halfH = height * 0.5f
        val paraGain = width * (if (elasticFolderMode) 0.055f else 0.045f)
        val minVis: Int
        val maxVis: Int
        if (childCount <= 0) {
            minVis = 0; maxVis = -1
        } else if (!isMoving && scrollX == currentPage * width) {
            val cur = currentPage.coerceIn(0, childCount - 1)
            minVis = cur; maxVis = cur
        } else {
            minVis = kotlin.math.floor(scrollX.toFloat() / width).toInt().coerceIn(0, childCount - 1)
            maxVis = kotlin.math.ceil(scrollX.toFloat() / width).toInt().coerceIn(0, childCount - 1)
        }
        for (i in 0 until childCount) {
            val page = getChildAt(i)
            if (i !in minVis..maxVis) {
                // Keep off-screen pages laid out (INVISIBLE, never GONE) so HWUI skips their
                // RenderNode draw/sync and OnPreDrawListener short-circuits on isShown == false.
                if (page.visibility != View.INVISIBLE) page.visibility = View.INVISIBLE
                continue
            }
            if (page.visibility != View.VISIBLE) {
                page.visibility = View.VISIBLE
                onPageBecameVisible?.invoke(i)
            }
            val pageCenter = i * width + halfW
            val u = ((pageCenter - center) / width).coerceIn(-1.2f, 1.2f)
            val absU = abs(u).coerceAtMost(1f)
            val depth = 1f - 0.045f * absU
            val isEdgePage = (signedOver < 0f && i == 0) || (signedOver > 0f && i == childCount - 1)
            val targetPx: Float
            val targetPy: Float
            val targetSx: Float
            val targetSy: Float
            val targetRy: Float
            val targetTx: Float
            val targetAlpha: Float
            if (isEdgePage && edge > 0.001f) {
                if (abs(page.cameraDistance - camDist) > 1f) page.cameraDistance = camDist
                targetPx = if (signedOver > 0f) 0f else width.toFloat()
                targetPy = halfH
                targetSx = depth * (1f - 0.09f * edge)
                targetSy = depth * (1f - 0.035f * edge)
                targetRy = (if (signedOver > 0f) -5.5f else 5.5f) * edge
                targetTx = -signedOver * 0.08f
                targetAlpha = (1f - 0.16f * absU) * (1f - 0.16f * edge)
            } else {
                targetPx = halfW
                targetPy = halfH
                targetSx = depth
                targetSy = depth
                targetRy = 0f
                val uClamped = u.coerceIn(-1f, 1f)
                targetTx = if (abs(uClamped) >= 0.9999f || abs(uClamped) <= 0.0001f) 0f
                else -sin(uClamped * PI).toFloat() * paraGain
                targetAlpha = 1f - 0.16f * absU
            }
            if (abs(page.pivotX - targetPx) > 0.25f) page.pivotX = targetPx
            if (abs(page.pivotY - targetPy) > 0.25f) page.pivotY = targetPy
            if (abs(page.scaleX - targetSx) > 0.0004f) page.scaleX = targetSx
            if (abs(page.scaleY - targetSy) > 0.0004f) page.scaleY = targetSy
            if (abs(page.rotationY - targetRy) > 0.01f) page.rotationY = targetRy
            if (abs(page.translationX - targetTx) > 0.15f) page.translationX = targetTx
            if (abs(page.alpha - targetAlpha) > 0.001f) page.alpha = targetAlpha
        }
        if (edge > 0.004f || lastEdgeMag > 0.004f) invalidate()
        lastEdgeMag = edge
        if (timing) {
            pMon?.recordWork("home.pagerParallax", (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
        }
    }

    private fun ensureGlowShaders() {
        if (width <= 0 || height <= 0) return
        if (cachedGlowW == width && cachedGlowH == height && leftGlowShader != null && rightGlowShader != null) return
        cachedGlowW = width
        cachedGlowH = height
        val r = (height * 0.44f).coerceAtLeast(120f * density)
        val colors = intArrayOf(0x66ffffff, 0x26dbeafe, 0x00ffffff)
        val stops = floatArrayOf(0f, 0.48f, 1f)
        leftGlowShader = RadialGradient(0f, height * 0.5f, r, colors, stops, Shader.TileMode.CLAMP)
        rightGlowShader = RadialGradient(0f, height * 0.5f, r, colors, stops, Shader.TileMode.CLAMP)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (elasticFolderMode) return
        val mag = abs(overscrollFraction)
        if (mag <= 0.008f || width <= 0 || height <= 0) return
        ensureGlowShaders()
        val swell = (42f * density * mag).coerceAtLeast(2f)
        val cy = height * 0.5f
        val halfArc = height * 0.40f
        val pastEnd = overscrollFraction > 0f
        val edgeX = if (pastEnd) (scrollX + width).toFloat() else scrollX.toFloat()

        canvas.save()
        canvas.translate(edgeX, 0f)
        canvas.scale((swell / (height * 0.24f)).coerceIn(0.06f, 0.34f), 1f, 0f, cy)
        glowPaint.shader = if (pastEnd) rightGlowShader else leftGlowShader
        glowPaint.alpha = (mag * 215f).roundToInt().coerceIn(0, 220)
        if (pastEnd) canvas.drawRect(-height * 0.45f, 0f, 0f, height.toFloat(), glowPaint)
        else canvas.drawRect(0f, 0f, height * 0.45f, height.toFloat(), glowPaint)
        glowPaint.shader = null
        canvas.restore()

        // Delicate liquid-glass specular crescent hugging the boundary edge.
        rimPaint.strokeWidth = (2.2f * density)
        rimPaint.color = ((mag * 138f).roundToInt().coerceIn(0, 150) shl 24) or 0x00ffffff
        val inset = 2.5f * density
        val halfW = maxOf(swell * 0.52f, inset + 2f)
        if (pastEnd) {
            glowRect.set(edgeX - halfW, cy - halfArc, edgeX + halfW - inset, cy + halfArc)
            canvas.drawArc(glowRect, 112f, 136f, false, rimPaint)
        } else {
            glowRect.set(edgeX - halfW + inset, cy - halfArc, edgeX + halfW, cy + halfArc)
            canvas.drawArc(glowRect, -68f, 136f, false, rimPaint)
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
                downX = ev.x; downY = ev.y; startScroll = scrollX; swiping = false; edgeHapticFired = false
                editTouchCandidate = null
                velocity?.recycle(); velocity = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX; val dy = ev.y - downY
                velocity?.addMovement(ev)
                velocity?.computeCurrentVelocity(1000)
                if (abs(dx) > slop && abs(dx) > abs(dy) * 1.2f &&
                    (editTouchCandidate == null || isFastEditPageSwipe(dx, dy, velocity?.xVelocity ?: 0f))) {
                    editTouchCandidate = null
                    swiping = true; beginMotion(); parent?.requestDisallowInterceptTouchEvent(true); return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                editTouchCandidate = null
                velocity?.recycle(); velocity = null; edgeHapticFired = false
                // If ACTION_DOWN caught a mid-flight snap and the finger lifted without crossing slop,
                // never leave isMoving stuck true or a page stranded between slots.
                if (isMoving && !swiping && !snapRunning) {
                    val targetX = currentPage * width
                    if (width > 0 && scrollX != targetX) {
                        val maxIndex = (childCount - 1).coerceAtLeast(0)
                        val nearest = (scrollX.toFloat() / width).roundToInt().coerceIn(0, maxIndex)
                        showPage(nearest)
                    } else {
                        finishMotion()
                    }
                }
            }
        }
        return false
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = ev.x; downY = ev.y; startScroll = scrollX; swiping = false; edgeHapticFired = false
            emptyLongPressFired = false
            if (velocity == null) velocity = VelocityTracker.obtain()
            cancelEmptyLongPress()
            if (onEmptyLongPress != null) {
                postDelayed(emptyLongPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
            }
        }
        velocity?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) {
                    cancelEmptyLongPress()
                }
                if (emptyLongPressFired) return true
                if (!swiping && abs(ev.x - downX) > slop && abs(ev.x - downX) > abs(ev.y - downY) * 1.15f) {
                    swiping = true; beginMotion(); parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (swiping) {
                    val raw = startScroll + (downX - ev.x)
                    scrollTo(rubberBand(raw), 0)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelEmptyLongPress()
                if (emptyLongPressFired) {
                    emptyLongPressFired = false
                    swiping = false
                    edgeHapticFired = false
                    velocity?.recycle(); velocity = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (isMoving && !snapRunning) {
                        val targetX = currentPage * width
                        if (width > 0 && scrollX != targetX) showPage(currentPage) else finishMotion()
                    }
                    return true
                }
                velocity?.computeCurrentVelocity(1000)
                val speed = velocity?.xVelocity ?: 0f
                val maxIndex = (childCount - 1).coerceAtLeast(0)
                val page = if (ev.actionMasked == MotionEvent.ACTION_CANCEL) currentPage
                else if (abs(speed) > 420f) currentPage + if (speed < 0) 1 else -1
                else (scrollX.toFloat() / width.coerceAtLeast(1)).roundToInt().coerceIn(0, maxIndex)
                releaseVelocity = if (ev.actionMasked == MotionEvent.ACTION_CANCEL) 0f else -speed * 0.85f
                swiping = false
                edgeHapticFired = false
                velocity?.recycle(); velocity = null
                parent?.requestDisallowInterceptTouchEvent(false)
                showPage(page)
            }
        }
        return true
    }

    /** iOS-style edge resistance: the page rubber-bands instead of hard-stopping. */
    private fun rubberBand(raw: Float): Int {
        val maxScroll = (((childCount - 1).coerceAtLeast(0)) * width).toFloat()
        val overscroll = (width * 0.26f).coerceAtLeast(68f)
        return when {
            raw < 0f -> (-(1f - 1f / (1f + (-raw) / overscroll)) * overscroll).roundToInt()
            raw > maxScroll -> (maxScroll + (1f - 1f / (1f + (raw - maxScroll) / overscroll)) * overscroll).roundToInt()
            else -> raw.roundToInt()
        }
    }

    // No recursive child invalidation while scrolling: cached page display lists
    // are translated by RenderThread. Refresh wallpaper coordinates once settled.
    fun stop() {
        cancelEmptyLongPress()
        editTouchCandidate = null
        emptyLongPressFired = false
        snapRunning = false
        snapLastNs = 0L
        Choreographer.getInstance().removeFrameCallback(snapCallback)
        velocity?.recycle(); velocity = null
        swiping = false
        edgeHapticFired = false
        overscrollFraction = 0f
        markRest()
        finishMotion()
    }

    private fun markRest() {
        lastEdgeMag = 0f
        val cur = currentPage.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        for (i in 0 until childCount) {
            val page = getChildAt(i)
            val vis = if (i == cur) View.VISIBLE else View.INVISIBLE
            if (page.visibility != vis) {
                page.visibility = vis
                if (vis == View.VISIBLE) onPageBecameVisible?.invoke(i)
            }
            if (vis == View.VISIBLE) {
                page.pivotX = width * 0.5f; page.pivotY = height * 0.5f
                page.scaleX = 1f; page.scaleY = 1f; page.rotationY = 0f
                page.translationX = 0f; page.alpha = 1f
            }
        }
        invalidate()
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
}
