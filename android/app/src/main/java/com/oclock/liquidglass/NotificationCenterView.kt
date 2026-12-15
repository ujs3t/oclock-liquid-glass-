package com.oclock.liquidglass

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class NotificationCenterView(
    context: Context,
    private val hub: NotificationHub,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor,
    private val getRootShell: () -> View?,
    private val onDismissNotification: (LockNotification) -> Unit,
    private val onClearAll: () -> Unit,
    private val onCardTapped: (LockNotification) -> Unit,
    private val onRequestAccess: () -> Unit,
    private val onScrollExpandChanged: (Float) -> Unit,
    private val onDragMusicCoupling: (Float) -> Unit,
    private val onHaptic: (String) -> Unit
) : FrameLayout(context) {

    private val dens = resources.displayMetrics.density
    private val containerCol: LinearLayout
    private val headerRow: LinearLayout
    private val headerSpacer: View
    private val accessPill: TextView
    private val clearBtn: GlassClearCircleButton
    private val scrollView: RubberScrollView
    private val listCol: LinearLayout
    private val dismissLayer: FrameLayout

    private val cardViews = HashMap<String, NotificationCardRow>()
    private var currentItems: List<LockNotification> = emptyList()
    private val targetItems = ArrayList<LockNotification>()
    private var lastBurstRevealMs = 0L
    private val burstDelayMs = 185L
    private var burstPending = false
    private val burstRunnable = Runnable { processNextBurstReveal() }
    var onDisplayedCountChanged: (() -> Unit)? = null
    var onLongPressCard: ((LockNotification, RectF) -> Unit)? = null

    var expandFrac = 0f
        private set
    var restingOffsetPx = 0f
        private set
    private var restingVisibleListH = (118f * dens).roundToInt()
    private var isLandscapeCompact = false
    private var expandAnim: ValueAnimator? = null
    private val iosEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    // Smooth stacked promotion & swipe-react state
    private var activeSwipeIndex = -1
    private var swipePeekAdvance = 0f
    private var swipePeekAnim: ValueAnimator? = null
    private var deckShift = 0f
    private var heightCompOffset = 0f
    private var deckPromoteAnim: ValueAnimator? = null
    private var deckCycleProg = 0f
    private var deckCycleCommitting = false
    private var deckCycleAnim: ValueAnimator? = null
    private var deckSettleBounce = 0f
    private var deckSettleAnim: ValueAnimator? = null
    private var expandGapShift = 0f
    private var expandGapStartIdx = Int.MAX_VALUE
    private var expandGapAnim: ValueAnimator? = null
    private var gapSpringRunning = false
    private var gapSpringLastNs = 0L
    private var hidingOnEmpty = false
    private var clearCascadeActive = false
    private var clearCascadeGen = 0
    private var rejectDownGesture = false

    private val gapSpringFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!gapSpringRunning) return
            val dt = if (gapSpringLastNs == 0L) 0.016f
            else ((frameTimeNanos - gapSpringLastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            gapSpringLastNs = frameTimeNanos
            val dtMs = (dt * 1000f).roundToInt().toLong().coerceAtLeast(1L)

            var anyActive = false
            for (i in 0 until listCol.childCount) {
                val row = listCol.getChildAt(i) as? NotificationCardRow ?: continue
                if (row.isDismissing) continue
                if (abs(row.gapSpringY) < 0.25f && abs(row.gapSpringVel) < 4f && row.gapSpringDelayMs <= 0L) {
                    row.gapSpringY = 0f
                    row.gapSpringVel = 0f
                    continue
                }
                anyActive = true
                if (row.gapSpringDelayMs > 0L) {
                    row.gapSpringDelayMs = (row.gapSpringDelayMs - dtMs).coerceAtLeast(0L)
                    continue
                }
                val omega = row.gapSpringOmega
                val zeta = row.gapSpringZeta
                val acc = -(omega * omega) * row.gapSpringY - (2f * zeta * omega) * row.gapSpringVel
                row.gapSpringVel += acc * dt
                row.gapSpringY += row.gapSpringVel * dt
                if (abs(row.gapSpringY) < 0.25f && abs(row.gapSpringVel) < 4f) {
                    row.gapSpringY = 0f
                    row.gapSpringVel = 0f
                }
            }

            updateCard3DAndPeek()
            if (anyActive) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                gapSpringRunning = false
                gapSpringLastNs = 0L
            }
        }
    }

    private fun ensureGapSpringRunning() {
        if (!gapSpringRunning) {
            gapSpringRunning = true
            gapSpringLastNs = 0L
            Choreographer.getInstance().postFrameCallback(gapSpringFrame)
        }
    }

    private fun stopGapSpring() {
        gapSpringRunning = false
        gapSpringLastNs = 0L
        Choreographer.getInstance().removeFrameCallback(gapSpringFrame)
    }

    override fun onDetachedFromWindow() {
        stopGapSpring()
        super.onDetachedFromWindow()
    }

    val isAwaitingEmptyExit: Boolean
        get() = currentItems.isEmpty() && (hidingOnEmpty || dismissLayer.childCount > 0)

    fun isActivelyInteracting(): Boolean =
        visibility == VISIBLE && currentItems.isNotEmpty() && (
            clearCascadeActive || deckCycleProg > 0.005f || deckCycleCommitting || expandAnim?.isRunning == true || scrollView.isActivelyDragging()
        )

    var uiInk = Color.WHITE
    var uiDim = Color.argb(205, 255, 255, 255)
    var glassBg = Color.argb(26, 18, 22, 30)

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
        clipChildren = false
        clipToPadding = false
        isMotionEventSplittingEnabled = false
        visibility = GONE
        alpha = 0f

        containerCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            isMotionEventSplittingEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        // Compact Header Row: Optional Permission Pill + Flexible Swipe Spacer + Circular "X" clear button
        headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding((2f * dens).roundToInt(), 0, (2f * dens).roundToInt(), (5f * dens).roundToInt())
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        accessPill = TextView(context).apply {
            text = "تفعيل إشعارات الهاتف الحقيقية"
            setTextColor(Color.argb(236, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((11f * dens).roundToInt(), (4f * dens).roundToInt(), (11f * dens).roundToInt(), (4f * dens).roundToInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(56, 18, 22, 32))
                cornerRadius = 999f
                setStroke((0.85f * dens).roundToInt(), Color.argb(85, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (8f * dens).roundToInt()
            }
            setOnClickListener { v ->
                onHaptic("pop")
                v.animate().cancel()
                v.scaleX = 0.90f; v.scaleY = 0.90f
                v.animate().scaleX(1f).scaleY(1f).setDuration(320L).setInterpolator(OvershootInterpolator(1.8f)).start()
                onRequestAccess()
            }
        }

        headerSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, (34f * dens).roundToInt(), 1f)
            var hPtrId = MotionEvent.INVALID_POINTER_ID
            var hDownX = 0f
            var hDownY = 0f
            var hLastY = 0f
            var hDragging = false
            var hStartExp = 0f
            var hVt: VelocityTracker? = null
            val hSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
            fun hRawX(ev: MotionEvent, idx: Int): Float = ev.getX(idx) + (ev.rawX - ev.x)
            fun hRawY(ev: MotionEvent, idx: Int): Float = ev.getY(idx) + (ev.rawY - ev.y)
            @SuppressLint("ClickableViewAccessibility")
            setOnTouchListener { _, ev ->
                val canExp = !isLandscapeCompact && currentItems.isNotEmpty() && restingOffsetPx > 14f * dens
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        expandAnim?.cancel()
                        hPtrId = ev.getPointerId(0)
                        hDownX = ev.rawX
                        hDownY = ev.rawY
                        hLastY = ev.rawY
                        hDragging = false
                        hStartExp = expandFrac
                        hVt?.recycle()
                        hVt = VelocityTracker.obtain().also { tracker ->
                            val c = MotionEvent.obtain(ev)
                            c.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                            tracker.addMovement(c)
                            c.recycle()
                        }
                        true
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> true
                    MotionEvent.ACTION_MOVE -> {
                        val idx = ev.findPointerIndex(hPtrId)
                        if (idx < 0) return@setOnTouchListener false
                        hVt?.let { tracker ->
                            val c = MotionEvent.obtain(ev)
                            c.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                            tracker.addMovement(c)
                            c.recycle()
                        }
                        val curRawX = hRawX(ev, idx)
                        val curRawY = hRawY(ev, idx)
                        val dx = curRawX - hDownX
                        val dy = curRawY - hDownY
                        if (!hDragging && abs(dy) > hSlop && abs(dy) > abs(dx) * 1.05f) {
                            if (expandFrac <= 0.001f && dy > 0f && canCycleDeck()) {
                                hDragging = true
                                prepareDeckCycleForTouch()
                                applyDeckCycleDelta(curRawY - hLastY)
                                hLastY = curRawY
                            } else if (canExp && ((dy < 0f && expandFrac < 0.999f) || (dy > 0f && expandFrac > 0.001f))) {
                                hDragging = true
                                val travel = max(220f * dens, restingOffsetPx)
                                applyExpandProgress((expandFrac + (-dy) / travel).coerceIn(0f, 1f))
                                hLastY = curRawY
                            }
                        } else if (hDragging) {
                            val stepDy = curRawY - hLastY
                            hLastY = curRawY
                            if (deckCycleProg > 0.001f || (expandFrac <= 0.001f && stepDy > 0f && canCycleDeck())) {
                                applyDeckCycleDelta(stepDy)
                            } else if (canExp) {
                                val travel = max(220f * dens, restingOffsetPx)
                                applyExpandProgress((expandFrac + (-stepDy) / travel).coerceIn(0f, 1f))
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_POINTER_UP -> {
                        val upIdx = ev.actionIndex
                        if (ev.getPointerId(upIdx) == hPtrId) {
                            val curRawY = hRawY(ev, upIdx)
                            hPtrId = MotionEvent.INVALID_POINTER_ID
                            hVt?.computeCurrentVelocity(1000)
                            val vy = hVt?.yVelocity ?: 0f
                            hVt?.recycle()
                            hVt = null
                            val netDy = curRawY - hDownY
                            if (deckCycleProg > 0.001f) {
                                settleDeckCycle(netDy, vy, false)
                            } else if (canExp && expandFrac > 0.002f && expandFrac < 0.995f) {
                                settleExpandProgress(hStartExp, expandFrac, netDy, vy)
                            }
                            hDragging = false
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val idx = ev.findPointerIndex(hPtrId).let { if (it >= 0) it else 0 }
                        val curRawY = hRawY(ev, idx)
                        hPtrId = MotionEvent.INVALID_POINTER_ID
                        hVt?.let { tracker ->
                            val c = MotionEvent.obtain(ev)
                            c.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                            tracker.addMovement(c)
                            c.recycle()
                        }
                        hVt?.computeCurrentVelocity(1000)
                        val vy = hVt?.yVelocity ?: 0f
                        hVt?.recycle()
                        hVt = null
                        val netDy = curRawY - hDownY
                        if (deckCycleProg > 0.001f || (canCycleDeck() && expandFrac <= 0.001f && vy > 110f * dens && netDy > 6f * dens)) {
                            settleDeckCycle(netDy, vy, ev.actionMasked == MotionEvent.ACTION_CANCEL)
                        } else if (canExp && (hDragging || (-vy > 110f * dens && -netDy > 6f * dens) || (vy > 110f * dens && netDy > 6f * dens))) {
                            settleExpandProgress(hStartExp, expandFrac, netDy, vy)
                        } else if (canExp && expandFrac > 0.002f && expandFrac < 0.995f) {
                            settleExpandProgress(hStartExp, expandFrac, netDy, vy)
                        }
                        hDragging = false
                        true
                    }
                    else -> false
                }
            }
        }

        val btnSz = (34f * dens).roundToInt()
        clearBtn = GlassClearCircleButton(context, backdrop, perf, getRootShell) {
            onHaptic("pop")
            animateClearCascade()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(btnSz, btnSz)
            visibility = GONE
        }

        headerRow.addView(accessPill)
        headerRow.addView(headerSpacer)
        headerRow.addView(clearBtn)

        scrollView = RubberScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
            isMotionEventSplittingEnabled = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            onPullOverscroll = { pullDy -> onDragMusicCoupling(pullDy) }
            onRubberChanged = { updateCard3DAndPeek() }
            onInteractionStart = {
                expandAnim?.cancel()
                prepareDeckCycleForTouch()
            }
            getExpandTravelPx = { max(220f * dens, restingOffsetPx) }
            canCycleDeckFn = { canCycleDeck() }
            isCyclingFn = { deckCycleProg > 0.001f }
            onDeckCycleDeltaFn = { dyPx -> applyDeckCycleDelta(dyPx) }
            onDeckCycleReleaseFn = { netDy, vy, cancelled -> settleDeckCycle(netDy, vy, cancelled) }
        }
        scrollView.setOnScrollChangeListener { _, _, _, _, _ ->
            updateCard3DAndPeek()
        }
        scrollView.addOnLayoutChangeListener { _, _, top, _, bot, _, oTop, _, oBot ->
            if ((bot - top) != (oBot - oTop)) {
                scrollView.post {
                    updateCard3DAndPeek()
                }
            }
        }

        listCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            isMotionEventSplittingEnabled = false
            setPadding(0, (6f * dens).roundToInt(), 0, (44f * dens).roundToInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        listCol.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateCard3DAndPeek()
        }
        scrollView.addView(listCol)

        dismissLayer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        containerCol.addView(headerRow)
        containerCol.addView(scrollView)
        addView(containerCol)
        addView(dismissLayer)
        refreshPermissionBadge()
    }

    fun displayedCount(): Int = currentItems.size

    private fun isInsideViewOnScreen(v: View, rawX: Float, rawY: Float, padPx: Float = 0f): Boolean {
        if (v.visibility != VISIBLE || v.width <= 0 || v.height <= 0) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return rawX >= loc[0] - padPx && rawX <= loc[0] + v.width + padPx &&
            rawY >= loc[1] - padPx && rawY <= loc[1] + v.height + padPx
    }

    fun isPointInsideInteractiveDeck(rawX: Float, rawY: Float): Boolean {
        if (visibility != VISIBLE || alpha <= 0.05f || currentItems.isEmpty()) return false
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val lx = rawX - loc[0]
        val ly = rawY - loc[1]

        if (isLandscapeCompact || expandFrac > 0.05f) {
            val topY = containerCol.translationY
            val botY = height.toFloat()
            return lx in 0f..width.toFloat() && ly in topY..botY
        }

        if (isInsideViewOnScreen(accessPill, rawX, rawY, padPx = 4f * dens)) return true
        if (isInsideViewOnScreen(clearBtn, rawX, rawY, padPx = 4f * dens)) return true

        val firstRow = listCol.getChildAt(0) as? NotificationCardRow
        if (firstRow != null && firstRow.width > 0 && firstRow.height > 0) {
            val rLoc = IntArray(2)
            firstRow.getLocationOnScreen(rLoc)
            val peekExtra = when {
                currentItems.size >= 3 -> 20f * dens
                currentItems.size == 2 -> 11f * dens
                else -> 0f
            }
            val cardTop = rLoc[1].toFloat() - 2f * dens
            val cardBot = rLoc[1].toFloat() + firstRow.height + peekExtra
            if (rawX >= rLoc[0].toFloat() && rawX <= rLoc[0].toFloat() + firstRow.width &&
                rawY >= cardTop && rawY <= cardBot
            ) {
                return true
            }
        }

        return false
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                rejectDownGesture = !isLandscapeCompact && expandFrac <= 0.05f && !isPointInsideInteractiveDeck(ev.rawX, ev.rawY)
                if (rejectDownGesture) return false
            }
            else -> {
                if (rejectDownGesture) {
                    if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                        rejectDownGesture = false
                    }
                    return false
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    fun configureLayoutBounds(
        expandedTopPx: Int,
        restingTopPx: Int,
        fullHeightPx: Int,
        landscapeCompact: Boolean,
        preserveCurrentOffset: Boolean = false
    ) {
        isLandscapeCompact = landscapeCompact
        val targetResting = if (landscapeCompact) 0f else max(0f, (restingTopPx - expandedTopPx).toFloat())
        if (!preserveCurrentOffset || landscapeCompact) {
            restingOffsetPx = targetResting
        }
        val headerEst = headerHeightEstimatePx()
        restingVisibleListH = max((90f * dens).roundToInt(), fullHeightPx - targetResting.roundToInt() - headerEst)
        if (landscapeCompact) {
            expandFrac = 0f
            containerCol.translationY = 0f
        } else {
            containerCol.translationY = restingOffsetPx * (1f - expandFrac)
        }
        scrollView.setExpandCallbacks(
            canExpand = { !landscapeCompact && currentItems.isNotEmpty() && restingOffsetPx > 14f * dens },
            getExpand = { expandFrac },
            setExpand = { f -> applyExpandProgress(f) },
            onRelease = { startF, curF, netDy, vy -> settleExpandProgress(startF, curF, netDy, vy) }
        )
        post {
            updateCard3DAndPeek()
        }
    }

    fun setAnimatedRestingOffset(offsetPx: Float) {
        if (isLandscapeCompact) return
        restingOffsetPx = max(0f, offsetPx)
        containerCol.translationY = restingOffsetPx * (1f - expandFrac)
        updateCard3DAndPeek()
    }

    fun collapseScrollIfExpanded() {
        if (expandFrac > 0.02f) {
            scrollView.smoothScrollToTop()
            animateExpandTo(0f)
        }
    }

    private fun headerHeightEstimatePx(): Int {
        return headerRow.height.takeIf { it > 0 } ?: (40f * dens).roundToInt()
    }

    private fun applyExpandProgress(frac: Float) {
        val clamped = frac.coerceIn(0f, 1f)
        if (abs(clamped - expandFrac) < 0.0004f) return
        expandFrac = clamped
        // Strict 1:1 linear mapping with expandFrac so slow finger drags never jump ahead!
        containerCol.translationY = restingOffsetPx * (1f - expandFrac)
        onScrollExpandChanged(expandFrac)
        updateCard3DAndPeek()
        scrollView.invalidate()
    }

    private fun settleExpandProgress(startFrac: Float, curFrac: Float, netTotalDyPx: Float, vyPxPerSec: Float) {
        val travel = max(220f * dens, restingOffsetPx)
        val lightSwipePx = 18f * dens
        val target = if (startFrac < 0.50f) {
            // Opening from stacked rest: support fast vertical flick, light short swipe (>= 18dp up), or long drag
            when {
                vyPxPerSec < -105f * dens -> 1f
                vyPxPerSec > 210f * dens -> 0f
                -netTotalDyPx >= lightSwipePx || curFrac >= 0.22f -> 1f
                else -> 0f
            }
        } else {
            // Collapsing from expanded list: support fast vertical flick down, light short swipe (>= 18dp down at top), or long drag
            val collapsedPx = (startFrac - curFrac) * travel
            when {
                vyPxPerSec > 105f * dens -> 0f
                vyPxPerSec < -210f * dens -> 1f
                collapsedPx >= lightSwipePx || netTotalDyPx >= lightSwipePx || curFrac <= 0.65f -> 0f
                else -> 1f
            }
        }
        animateExpandTo(target, vyPxPerSec)
    }

    fun animateExpandTo(target: Float, vyPxPerSec: Float = 0f) {
        expandAnim?.cancel()
        val start = expandFrac
        val dist = abs(target - start)
        if (dist < 0.006f) {
            applyExpandProgress(target)
            return
        }
        val speedBoost = (abs(vyPxPerSec) / (2800f * dens)).coerceIn(0f, 0.38f)
        val dur = ((260f + 260f * dist) * (1f - speedBoost)).roundToInt().toLong().coerceIn(220L, 500L)
        expandAnim = ValueAnimator.ofFloat(start, target).apply {
            duration = dur
            interpolator = iosEase
            addUpdateListener { a ->
                applyExpandProgress((a.animatedValue as Float).coerceIn(0f, 1f))
            }
            start()
        }
    }

    fun refreshPermissionBadge() {
        accessPill.visibility = if (hub.hasNotificationAccess()) GONE else VISIBLE
    }

    private fun refreshClearVisibility() {
        val show = targetItems.any { it.isDismissible } || currentItems.any { it.isDismissible }
        clearBtn.visibility = if (show) VISIBLE else GONE
    }

    fun applyTheme(ink: Int, dim: Int, gBg: Int) {
        uiInk = ink
        uiDim = dim
        glassBg = gBg
        clearBtn.uiInk = ink
        clearBtn.glassBg = gBg
        clearBtn.invalidate()
        WallpaperInk.applyTextTree(accessPill)
        for (i in 0 until listCol.childCount) {
            (listCol.getChildAt(i) as? NotificationCardRow)?.applyTheme(ink, dim, gBg)
        }
        invalidate()
    }

    fun nudgeFromMusic() {
        if (visibility != VISIBLE || currentItems.isEmpty() || hidingOnEmpty || clearCascadeActive || expandFrac > 0.35f) return
        containerCol.animate().cancel()
        val baseTy = restingOffsetPx * (1f - expandFrac)
        containerCol.translationY = baseTy + 4.5f * dens
        containerCol.animate()
            .translationY(baseTy)
            .setDuration(420L)
            .setInterpolator(OvershootInterpolator(1.75f))
            .start()
    }

    fun invalidateCards() {
        clearBtn.invalidate()
        for (i in 0 until listCol.childCount) {
            listCol.getChildAt(i)?.invalidate()
        }
        for (i in 0 until dismissLayer.childCount) {
            dismissLayer.getChildAt(i)?.invalidate()
        }
    }

    private fun checkHideWhenEmpty() {
        if (currentItems.isEmpty() && !hidingOnEmpty && dismissLayer.childCount == 0) {
            val wasVisible = visibility != GONE
            visibility = GONE
            // Release the music layout only after both the header and last floating row are gone.
            if (wasVisible) onDisplayedCountChanged?.invoke()
        }
    }

    private fun finishEmptyExit() {
        if (currentItems.isNotEmpty()) return
        hidingOnEmpty = false
        // Hide before resetting alpha/scale; otherwise the X flashes back for one frame.
        containerCol.visibility = INVISIBLE
        containerCol.animate().setUpdateListener(null)
        headerRow.animate().cancel()
        headerRow.animate().setUpdateListener(null)
        headerRow.alpha = 1f
        headerRow.translationY = 0f
        headerRow.scaleX = 1f
        headerRow.scaleY = 1f
        clearBtn.animate().cancel()
        clearBtn.rotation = 0f
        clearBtn.scaleX = 1f
        clearBtn.scaleY = 1f
        expandFrac = 0f
        containerCol.translationY = restingOffsetPx
        containerCol.scaleX = 1f
        containerCol.scaleY = 1f
        containerCol.alpha = 1f
        // If a dismissed row is still stuck in dismissLayer (cancelled animation / missed endAction),
        // clear it so layout is not held forever.
        if (dismissLayer.childCount > 0) {
            for (i in 0 until dismissLayer.childCount) {
                (dismissLayer.getChildAt(i) as? NotificationCardRow)?.let { row ->
                    row.animate().cancel()
                    row.resetForReuse()
                }
            }
            dismissLayer.removeAllViews()
        }
        onScrollExpandChanged(0f)
        checkHideWhenEmpty()
    }

    private fun handleRowSwipeProgress(row: NotificationCardRow, dragFrac: Float) {
        onDragMusicCoupling(-abs(dragFrac) * 3.5f * dens)
        if (!isLandscapeCompact && expandFrac < 0.35f) {
            val idx = listCol.indexOfChild(row)
            if (idx >= 0) {
                swipePeekAnim?.cancel()
                activeSwipeIndex = idx
                swipePeekAdvance = (dragFrac * 0.56f).coerceIn(0f, 0.56f)
                updateCard3DAndPeek()
            }
        }
    }

    private fun handleRowSwipeCancel(row: NotificationCardRow) {
        onDragMusicCoupling(0f)
        val idx = listCol.indexOfChild(row)
        if (activeSwipeIndex == idx && swipePeekAdvance > 0.005f) {
            swipePeekAnim?.cancel()
            val startAdv = swipePeekAdvance
            swipePeekAnim = ValueAnimator.ofFloat(startAdv, 0f).apply {
                duration = 380L
                interpolator = OvershootInterpolator(1.25f)
                addUpdateListener { a ->
                    swipePeekAdvance = a.animatedValue as Float
                    updateCard3DAndPeek()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        swipePeekAdvance = 0f
                        activeSwipeIndex = -1
                        updateCard3DAndPeek()
                    }
                })
                start()
            }
        } else {
            activeSwipeIndex = -1
            swipePeekAdvance = 0f
        }
    }

    private fun detachAndDismissRow(row: NotificationCardRow, cur: LockNotification, dir: Float, vx: Float) {
        val idx = listCol.indexOfChild(row)
        val stackedMode = !isLandscapeCompact && expandFrac < 0.35f
        val curLeft = row.left
        val curTop = (containerCol.translationY + scrollView.top + row.top - scrollView.scrollY + scrollView.rubberBotY + row.translationY).roundToInt()
        val curW = max(1, row.width)
        val curH = max(1, row.height)

        if (idx >= 0) {
            val nextRow = listCol.getChildAt(idx + 1) as? NotificationCardRow
            if (stackedMode) {
                val advanceUsed = if (activeSwipeIndex == idx) swipePeekAdvance else 0f
                swipePeekAnim?.cancel()
                swipePeekAdvance = 0f
                activeSwipeIndex = -1

                val heightDiff = if (idx == 0 && nextRow != null && nextRow.height > 0) {
                    (curH - nextRow.height).toFloat()
                } else 0f

                if (nextRow != null || currentItems.size > 1) {
                    deckPromoteAnim?.cancel()
                    val startShift = (deckShift + (1f - advanceUsed)).coerceIn(0f, 3.0f)
                    val startComp = heightCompOffset + heightDiff
                    deckShift = startShift
                    heightCompOffset = startComp
                    deckPromoteAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 480L
                        interpolator = OvershootInterpolator(1.72f)
                        addUpdateListener { a ->
                            val t = a.animatedValue as Float
                            deckShift = startShift * (1f - t)
                            heightCompOffset = startComp * (1f - t)
                            updateCard3DAndPeek()
                        }
                        addListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                deckShift = 0f
                                heightCompOffset = 0f
                                updateCard3DAndPeek()
                            }
                        })
                        start()
                    }
                }
            } else {
                swipePeekAnim?.cancel()
                swipePeekAdvance = 0f
                activeSwipeIndex = -1
                if (nextRow != null) {
                    val gapStep = curH.toFloat() + 8f * dens
                    for (k in (idx + 1) until listCol.childCount) {
                        val below = listCol.getChildAt(k) as? NotificationCardRow ?: continue
                        if (below.isDismissing) continue
                        val relIdx = k - (idx + 1)
                        below.gapSpringY += gapStep
                        below.gapSpringDelayMs = (relIdx * 20L).coerceAtMost(95L)
                        below.gapSpringOmega = (16.4f - relIdx * 0.7f).coerceAtLeast(11.6f)
                        below.gapSpringZeta = (0.44f - relIdx * 0.015f).coerceAtLeast(0.36f)
                    }
                    ensureGapSpringRunning()
                }
            }
        }

        // Move dismissing card into unclipped dismissLayer at exact visual coordinates so cards behind never shift via lp.height!
        row.clearGapSpring()
        cardViews.remove(cur.id)
        listCol.removeView(row)
        row.isDismissing = true
        row.isClickable = false
        row.isFocusable = false
        row.translationY = 0f
        row.translationZ = 40f * dens
        dismissLayer.addView(
            row,
            LayoutParams(curW, curH).apply {
                leftMargin = curLeft
                topMargin = curTop
            }
        )

        val speedBoost = (abs(vx) / (3200f * dens)).coerceIn(0f, 0.35f)
        val dur = (265f * (1f - speedBoost * 0.42f)).roundToInt().toLong().coerceIn(185L, 280L)
        val targetTx = dir * max(320f, curW.toFloat()) * (0.76f + speedBoost * 0.16f)
        val targetTy = if (stackedMode) -10f * dens else -8f * dens

        row.animate().cancel()
        row.pivotX = curW * 0.5f
        row.pivotY = curH * 0.5f
        row.animate()
            .translationX(targetTx)
            .translationY(targetTy)
            .rotationY(dir * 20f)
            .rotation(dir * 4.5f)
            .scaleX(0.76f)
            .scaleY(0.76f)
            .alpha(0f)
            .setDuration(dur)
            .setInterpolator(iosEase)
            .setUpdateListener { row.invalidate() }
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    row.animate().setListener(null)
                    if (row.parent === dismissLayer) {
                        dismissLayer.removeView(row)
                    }
                    checkHideWhenEmpty()
                }
            })
            .start()

        onDismissNotification(cur)
    }

    fun setNotifications(items: List<LockNotification>, added: LockNotification?, removedId: String?) {
        refreshPermissionBadge()
        targetItems.clear()
        targetItems.addAll(items)
        refreshClearVisibility()

        if (items.isEmpty()) {
            if (currentItems.isEmpty() && hidingOnEmpty) return
            stopGapSpring()
            removeCallbacks(burstRunnable)
            burstPending = false
            expandAnim?.cancel()
            expandAnim = null
            scrollView.resetAllTouchAndScroll()
            swipePeekAnim?.cancel()
            deckPromoteAnim?.cancel()
            deckCycleAnim?.cancel()
            deckCycleProg = 0f
            deckCycleCommitting = false
            expandGapAnim?.cancel()
            swipePeekAdvance = 0f
            activeSwipeIndex = -1
            deckShift = 0f
            heightCompOffset = 0f
            expandGapShift = 0f
            expandGapStartIdx = Int.MAX_VALUE
            currentItems = emptyList()
            cardViews.clear()
            listCol.removeAllViews()
            for (i in 0 until dismissLayer.childCount) {
                (dismissLayer.getChildAt(i) as? NotificationCardRow)?.let { row ->
                    row.animate().cancel()
                    row.resetForReuse()
                }
            }
            dismissLayer.removeAllViews()
            val wasClearCascade = clearCascadeActive
            clearCascadeActive = false
            if (visibility == VISIBLE) {
                hidingOnEmpty = true
                // Keep the existing expanded/resting position until its header has faded out.
                val baseTy = containerCol.translationY
                containerCol.animate().cancel()
                containerCol.animate()
                    .alpha(0f)
                    .translationY(baseTy + (if (wasClearCascade) -8f else 18f) * dens)
                    .scaleX(if (wasClearCascade) 0.97f else 0.95f)
                    .scaleY(if (wasClearCascade) 0.97f else 0.95f)
                    .setDuration(if (wasClearCascade) 150L else 240L)
                    .setInterpolator(iosEase)
                    .setUpdateListener { invalidateCards() }
                    .withEndAction { finishEmptyExit() }
                    .start()
            } else {
                finishEmptyExit()
            }
            return
        }

        clearCascadeActive = false

        // Remove dismissed/missing rows immediately from displayed set
        val nextIdSet = items.mapTo(HashSet()) { it.id }
        val filteredDisplayed = ArrayList<LockNotification>(items.size)
        for (item in items) {
            if (currentItems.any { it.id == item.id } && item.id != removedId) {
                filteredDisplayed.add(item)
            }
        }
        if (removedId != null) {
            cardViews.remove(removedId)?.let { row ->
                if (!row.isDismissing) listCol.removeView(row)
            }
        }
        for (id in cardViews.keys.toList()) {
            if (id !in nextIdSet) {
                cardViews.remove(id)?.let { row ->
                    if (!row.isDismissing) listCol.removeView(row)
                }
            }
        }

        val pendingNew = items.filter { item -> filteredDisplayed.none { it.id == item.id } }

        if (pendingNew.isEmpty() && removedId == null && currentItems.size == items.size &&
            currentItems.mapTo(HashSet()) { it.id } == nextIdSet
        ) {
            // Preserve the user's rotated 3D deck order while updating notification counts/text in place
            val byId = items.associateBy { it.id }
            val ordered = currentItems.mapNotNull { byId[it.id] }
            commitDisplayedList(ordered, animateAddedId = null, seedEntrance = false)
            return
        }

        // Initial seed / unhidden restore with multiple existing cards -> show together with gentle slot-staggered reveal
        if (added == null && filteredDisplayed.isEmpty() && pendingNew.size > 1) {
            removeCallbacks(burstRunnable)
            burstPending = false
            lastBurstRevealMs = SystemClock.uptimeMillis()
            commitDisplayedList(items, animateAddedId = null, seedEntrance = true)
            return
        }

        if (pendingNew.isNotEmpty()) {
            deckCycleAnim?.cancel()
            deckCycleProg = 0f
            deckCycleCommitting = false
            val now = SystemClock.uptimeMillis()
            val elapsed = now - lastBurstRevealMs
            if (filteredDisplayed.isEmpty() || elapsed >= burstDelayMs) {
                removeCallbacks(burstRunnable)
                burstPending = false
                val nextReveal = if (pendingNew.size > 1) pendingNew.last() else pendingNew.first()
                val revealIds = filteredDisplayed.mapTo(HashSet()) { it.id }.apply { add(nextReveal.id) }
                val nextDisplay = items.filter { it.id in revealIds }
                lastBurstRevealMs = now
                commitDisplayedList(nextDisplay, animateAddedId = nextReveal.id, seedEntrance = false)
                if (pendingNew.size > 1) {
                    burstPending = true
                    postDelayed(burstRunnable, burstDelayMs)
                }
            } else {
                // Rebind already-visible rows while waiting cleanly for the next one-after-another entrance slot
                commitDisplayedList(filteredDisplayed, animateAddedId = null, seedEntrance = false)
                if (!burstPending) {
                    burstPending = true
                    val waitMs = (burstDelayMs - elapsed).coerceIn(45L, burstDelayMs)
                    postDelayed(burstRunnable, waitMs)
                }
            }
            return
        }

        commitDisplayedList(items, animateAddedId = null, seedEntrance = false)
    }

    private fun processNextBurstReveal() {
        burstPending = false
        if (targetItems.isEmpty()) return
        val existingIds = currentItems.mapTo(HashSet()) { it.id }
        val pendingNew = targetItems.filter { it.id !in existingIds }
        if (pendingNew.isEmpty()) return

        val nextReveal = if (pendingNew.size > 1) pendingNew.last() else pendingNew.first()
        val revealIds = HashSet(existingIds).apply { add(nextReveal.id) }
        val nextDisplay = targetItems.filter { it.id in revealIds }
        lastBurstRevealMs = SystemClock.uptimeMillis()
        commitDisplayedList(nextDisplay, animateAddedId = nextReveal.id, seedEntrance = false)
        onDisplayedCountChanged?.invoke()
        if (pendingNew.size > 1) {
            burstPending = true
            postDelayed(burstRunnable, burstDelayMs)
        }
    }

    private fun commitDisplayedList(
        displayItems: List<LockNotification>,
        animateAddedId: String?,
        seedEntrance: Boolean
    ) {
        refreshClearVisibility()
        if (animateAddedId == null && !seedEntrance && visibility == VISIBLE && !hidingOnEmpty &&
            displayItems.size == currentItems.size && displayItems.isNotEmpty() &&
            displayItems.indices.all { displayItems[it].id == currentItems[it].id && displayItems[it].count == currentItems[it].count }
        ) {
            currentItems = displayItems
            for (item in displayItems) {
                cardViews[item.id]?.bind(item, hub)
            }
            return
        }

        val prevCount = currentItems.size
        currentItems = displayItems

        if (visibility != VISIBLE || prevCount == 0 || hidingOnEmpty) {
            hidingOnEmpty = false
            clearCascadeActive = false
            clearCascadeGen++
            headerRow.animate().cancel()
            headerRow.alpha = 1f
            headerRow.translationY = 0f
            headerRow.scaleX = 1f
            headerRow.scaleY = 1f
            clearBtn.animate().cancel()
            clearBtn.rotation = 0f
            clearBtn.scaleX = 1f
            clearBtn.scaleY = 1f
            visibility = VISIBLE
            containerCol.animate().cancel()
            containerCol.animate().setUpdateListener(null)
            containerCol.visibility = VISIBLE
            containerCol.alpha = 1f
            containerCol.scaleX = 1f
            containerCol.scaleY = 1f
            containerCol.translationY = restingOffsetPx * (1f - expandFrac)
            animate().cancel()
            alpha = 0f
            translationY = 26f * dens
            scaleX = 0.94f
            scaleY = 0.94f
            animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(420L)
                .setInterpolator(OvershootInterpolator(1.22f))
                .withEndAction(null)
                .start()
        }

        val addedIndex = if (animateAddedId != null) displayItems.indexOfFirst { it.id == animateAddedId } else -1
        if (animateAddedId != null && prevCount > 0 && addedIndex == 0 && !isLandscapeCompact) {
            if (expandFrac < 0.35f) {
                deckPromoteAnim?.cancel()
                val startShift = (-1f + min(0f, deckShift)).coerceAtLeast(-2.0f)
                deckShift = startShift
                deckPromoteAnim = ValueAnimator.ofFloat(startShift, 0f).apply {
                    duration = 380L
                    interpolator = iosEase
                    addUpdateListener { a ->
                        deckShift = a.animatedValue as Float
                        updateCard3DAndPeek()
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            deckShift = 0f
                            updateCard3DAndPeek()
                        }
                    })
                    start()
                }
            } else {
                expandGapAnim?.cancel()
                val firstExistingH = ((listCol.getChildAt(0) as? NotificationCardRow)?.cardHeightEstimate() ?: (104f * dens)) + 8f * dens
                expandGapStartIdx = 1
                expandGapShift = -firstExistingH
                expandGapAnim = ValueAnimator.ofFloat(-firstExistingH, 0f).apply {
                    duration = 360L
                    interpolator = iosEase
                    addUpdateListener { a ->
                        expandGapShift = a.animatedValue as Float
                        updateCard3DAndPeek()
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            expandGapShift = 0f
                            expandGapStartIdx = Int.MAX_VALUE
                            updateCard3DAndPeek()
                        }
                    })
                    start()
                }
            }
        }

        val nextIds = displayItems.mapTo(HashSet()) { it.id }
        for (id in cardViews.keys.toList()) {
            if (id !in nextIds) {
                cardViews.remove(id)?.let { row ->
                    if (!row.isDismissing) listCol.removeView(row)
                }
            }
        }

        val existingById = HashMap<String, NotificationCardRow>(cardViews)
        listCol.removeAllViews()
        cardViews.clear()

        for ((index, item) in displayItems.withIndex()) {
            val row = existingById[item.id]?.also {
                // Keep existing transforms/animation state to avoid a visible jump on list rebuild.
                it.bind(item, hub)
                it.applyTheme(uiInk, uiDim, glassBg)
            }
                ?: NotificationCardRow(
                    context = context,
                    hub = hub,
                    backdrop = backdrop,
                    perf = perf,
                    getRootShell = getRootShell,
                    onSwipeProgress = { r, frac ->
                        handleRowSwipeProgress(r, frac)
                    },
                    onSwipeCancel = { r ->
                        handleRowSwipeCancel(r)
                    },
                    onDismiss = { r, dismissed, dir, vx ->
                        detachAndDismissRow(r, dismissed, dir, vx)
                    },
                    onTap = { tapped ->
                        onCardTapped(tapped)
                    },
                    onLongPress = { pressed, originRect ->
                        onLongPressCard?.invoke(pressed, originRect)
                    },
                    onPressCancelled = {
                        updateCard3DAndPeek()
                    },
                    onEntranceFrame = {
                        updateCard3DAndPeek()
                    },
                    onHaptic = onHaptic
                ).apply {
                    bind(item, hub)
                    applyTheme(uiInk, uiDim, glassBg)
                }

            row.visibility = VISIBLE
            cardViews[item.id] = row
            listCol.addView(row)

            if (animateAddedId != null && item.id == animateAddedId) {
                row.playEntrance3D(delayMs = 0L)
            } else if ((seedEntrance || prevCount == 0) && index < 3) {
                row.playEntrance3D(delayMs = (index * 85L).coerceAtMost(170L))
            }
        }

        updateCard3DAndPeek()
        post {
            updateCard3DAndPeek()
        }
    }

    private fun canCycleDeck(): Boolean =
        !isLandscapeCompact && expandFrac < 0.02f && currentItems.size > 1 && scrollView.scrollY <= 0

    private fun prepareDeckCycleForTouch() {
        deckSettleAnim?.cancel()
        deckSettleBounce = 0f
        if (deckCycleCommitting) {
            deckCycleAnim?.cancel()
            rotateFrontCardToBack()
            deckCycleProg = 0f
            deckCycleCommitting = false
            updateCard3DAndPeek()
        } else if (deckCycleAnim?.isRunning == true) {
            deckCycleAnim?.cancel()
        }
    }

    private fun applyDeckCycleDelta(dyPx: Float) {
        if (!canCycleDeck()) return
        val stride = 96f * dens
        val damp = if (deckCycleProg >= 0.96f && dyPx > 0f) 0.42f else 1f
        deckCycleProg = (deckCycleProg + (dyPx * damp) / stride).coerceIn(0f, 1.12f)
        if (deckCycleProg > 0.001f) {
            onDragMusicCoupling(sin(deckCycleProg.coerceIn(0f, 1f) * PI).toFloat() * 9f * dens)
        } else {
            onDragMusicCoupling(0f)
        }
        updateCard3DAndPeek()
    }

    private fun rotateFrontCardToBack() {
        if (currentItems.size <= 1 || listCol.childCount <= 1) return
        val rotated = ArrayList<LockNotification>(currentItems.size)
        for (i in 1 until currentItems.size) rotated.add(currentItems[i])
        rotated.add(currentItems[0])
        currentItems = rotated

        val frontRow = listCol.getChildAt(0)
        if (frontRow != null) {
            listCol.removeViewAt(0)
            listCol.addView(frontRow)
        }
    }

    private fun playFrontSettleBounce() {
        deckSettleAnim?.cancel()
        deckSettleBounce = 1f
        deckSettleAnim = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 280L
            interpolator = OvershootInterpolator(1.35f)
            addUpdateListener { a ->
                deckSettleBounce = a.animatedValue as Float
                updateCard3DAndPeek()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    deckSettleBounce = 0f
                    updateCard3DAndPeek()
                }
            })
            start()
        }
    }

    private fun settleDeckCycle(netTotalDyPx: Float, vyPxPerSec: Float, cancelled: Boolean = false) {
        onDragMusicCoupling(0f)
        if (!canCycleDeck()) {
            deckCycleProg = 0f
            deckCycleCommitting = false
            updateCard3DAndPeek()
            return
        }
        val shouldCommit = !cancelled && (
            (vyPxPerSec > 105f * dens && netTotalDyPx > 6f * dens) ||
                deckCycleProg >= 0.22f ||
                netTotalDyPx >= 20f * dens
            )
        deckCycleAnim?.cancel()
        val startP = deckCycleProg.coerceIn(0f, 1.12f)
        if (shouldCommit) {
            onHaptic("tick")
            deckCycleCommitting = true
            val speedBoost = (abs(vyPxPerSec) / (2600f * dens)).coerceIn(0f, 0.35f)
            val dist = abs(1f - startP.coerceAtMost(0.95f))
            val dur = ((190f + 220f * dist) * (1f - speedBoost)).roundToInt().toLong().coerceIn(200L, 420L)
            deckCycleAnim = ValueAnimator.ofFloat(startP, 1f).apply {
                duration = dur
                interpolator = PathInterpolator(0.18f, 1f, 0.28f, 1f)
                addUpdateListener { a ->
                    deckCycleProg = a.animatedValue as Float
                    updateCard3DAndPeek()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (deckCycleCommitting) {
                            rotateFrontCardToBack()
                            deckCycleProg = 0f
                            deckCycleCommitting = false
                            updateCard3DAndPeek()
                            playFrontSettleBounce()
                        }
                    }
                })
                start()
            }
        } else {
            deckCycleCommitting = false
            deckCycleAnim = ValueAnimator.ofFloat(startP, 0f).apply {
                duration = 320L
                interpolator = OvershootInterpolator(1.35f)
                addUpdateListener { a ->
                    deckCycleProg = a.animatedValue as Float
                    updateCard3DAndPeek()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        deckCycleProg = 0f
                        updateCard3DAndPeek()
                    }
                })
                start()
            }
        }
    }

    private fun sampleDeckSlot(slot: Float): FloatArray {
        // Returns [peekPx, scale, rotX, alpha, transZ] with C1 smoothstep transitions across all slots
        return when {
            slot <= 0f -> {
                val s = slot.coerceAtLeast(-0.08f)
                floatArrayOf(s * 14f * dens, 1f - s * 0.08f, 0f, 1f, 32f * dens)
            }
            slot <= 1f -> {
                val t = slot
                val st = t * t * (3f - 2f * t)
                floatArrayOf(
                    11f * dens * st,
                    1f + (0.945f - 1f) * st,
                    -4f * st,
                    1f + (0.88f - 1f) * st,
                    (32f + (20f - 32f) * st) * dens
                )
            }
            slot <= 2f -> {
                val t = slot - 1f
                val st = t * t * (3f - 2f * t)
                floatArrayOf(
                    (11f + (20f - 11f) * st) * dens,
                    0.945f + (0.89f - 0.945f) * st,
                    -4f + (-7f - (-4f)) * st,
                    0.88f + (0.60f - 0.88f) * st,
                    (20f + (11f - 20f) * st) * dens
                )
            }
            slot <= 3f -> {
                val t = slot - 2f
                val st = t * t * (3f - 2f * t)
                floatArrayOf(
                    (20f + (22f - 20f) * st) * dens,
                    0.89f + (0.85f - 0.89f) * st,
                    -7f + (-9f - (-7f)) * st,
                    0.60f * (1f - st),
                    (11f + (4f - 11f) * st) * dens
                )
            }
            else -> floatArrayOf(22f * dens, 0.85f, -9f, 0f, 2f * dens)
        }
    }

    private fun updateCard3DAndPeek() {
        val count = listCol.childCount
        if (count == 0) return
        // Nothing can be measured before the first layout pass. Transforming unmeasured rows
        // collapsed the whole deck onto one point (a frame of blank cards) whenever a list was
        // rebuilt, so wait for real geometry instead of guessing.
        if (listCol.height <= 0) return

        val svW = scrollView.width
        val svH = scrollView.height
        if (svW <= 0 || svH <= 0) return

        val visH = max(1f, svH.toFloat())
        val scrollY = scrollView.scrollY.toFloat()
        val maxScroll = max(0f, listCol.height.toFloat() - visH)
        val rubberY = scrollView.rubberBotY
        // Followers peek a constant strip below the front card: their TOP edge is anchored to
        // the front card's top. Anchoring to the front card's BOTTOM (the old behaviour) moved
        // every follower by the full height delta whenever the front card's body grew or shrank,
        // which is what left blank gaps while swiping between notifications of different lengths.
        val firstRow = listCol.getChildAt(0) ?: return
        if (firstRow.height <= 0) return
        val stackTop = firstRow.top.toFloat() + heightCompOffset
        val effTopBand = 6f * dens + min(54f * dens, max(0f, scrollY - rubberY) * 0.65f)
        val effBotBand = 16f * dens + min(54f * dens, max(0f, (maxScroll - scrollY) + rubberY) * 0.72f)

        for (i in 0 until count) {
            val row = listCol.getChildAt(i) as? NotificationCardRow ?: continue
            if (row.isDismissing || row.isDragging) continue
            // A row that has not been measured yet has no trustworthy slot; leave its transform
            // alone until the layout pass that assigns it a height.
            if (row.height <= 0) continue

            // Continuous C1 slot evaluation: handles rest stacking, live swipe-peek advance, smooth promotion/demotion, and unfolding!
            var restSc = 1f
            var restTy = 0f
            var restRx = 0f
            var restAlpha = 1f
            var restZ = 22f * dens
            var pivotRatioY = 0.5f

            if (!isLandscapeCompact) {
                val cycling = count > 1 && expandFrac < 0.05f && deckCycleProg > 0.001f
                if (cycling && i == 0) {
                    // Front card peels smoothly down-and-forward in 3D space, pivots out, and tucks gracefully behind the advancing card!
                    val p = deckCycleProg.coerceIn(0f, 1.12f)
                    val pUnit = p.coerceIn(0f, 1f)
                    val easeP = pUnit * pUnit * (3f - 2f * pUnit)
                    val swing = sin(pUnit * PI).toFloat()
                    val flipPeak = sin((pUnit * 1.08f).coerceAtMost(1f) * PI).toFloat()
                    val overPull = (p - 1f).coerceAtLeast(0f) * 28f * dens
                    val destSlot = min(count - 1, 3).toFloat()
                    val destVal = sampleDeckSlot(destSlot)
                    val destPeek = destVal[0]
                    val destScale = destVal[1]
                    val destRx = destVal[2]
                    val destAlpha = destVal[3]
                    val destZ = destVal[4]

                    val destCollapsedTy = if (row.top > 0 || i == 0) {
                        (stackTop + destPeek) - row.top.toFloat()
                    } else {
                        -row.cardHeightEstimate() * min(count - 1, 3) * 0.85f
                    }
                    restSc = (1f + (destScale - 1f) * easeP) + 0.048f * flipPeak * (1f - easeP * 0.65f)
                    restTy = destCollapsedTy * easeP + (52f * dens) * flipPeak + overPull
                    restRx = destRx * easeP - 30f * flipPeak
                    restAlpha = (1f + (destAlpha - 1f) * easeP) * (1f - 0.12f * swing)
                    restZ = when {
                        pUnit < 0.42f -> (38f + 8f * flipPeak) * dens
                        pUnit < 0.72f -> {
                            val zt = ((pUnit - 0.42f) / 0.30f).let { it * it * (3f - 2f * it) }
                            val startZ = 38f + 8f * sin(0.42f * 1.08f * PI).toFloat()
                            (startZ * (1f - zt) + (destZ / dens) * zt) * dens
                        }
                        else -> destZ
                    }
                    pivotRatioY = 0.72f
                } else {
                    val swipeBoost = if (activeSwipeIndex in 0 until i && expandFrac < 0.35f) swipePeekAdvance else 0f
                    val cycleAdvance = if (cycling && i >= 1) deckCycleProg.coerceIn(0f, 1.0f).let { it * it * (3f - 2f * it) } else 0f
                    val effSlot = if (expandFrac < 0.35f) {
                        val shifted = when {
                            deckShift < -0.001f -> if (i == 0) 0f else max(0f, i.toFloat() + deckShift)
                            else -> i.toFloat() + deckShift
                        }
                        val base = max(0f, shifted - swipeBoost - cycleAdvance)
                        if (activeSwipeIndex >= 0 && i > activeSwipeIndex) max(activeSwipeIndex.toFloat(), base) else base
                    } else {
                        i.toFloat()
                    }

                    if (effSlot > 0.001f || effSlot < -0.001f || expandFrac < 0.999f) {
                        val slotVal = sampleDeckSlot(effSlot)
                        val dPeek = slotVal[0]
                        val dScale = slotVal[1]
                        val dRx = slotVal[2]
                        val dAlpha = slotVal[3]
                        val dZ = slotVal[4]

                        val staggerIdx = max(0, effSlot.roundToInt() - 1).coerceAtMost(4)
                        val staggerStart = staggerIdx * 0.045f
                        val staggerSpan = max(0.35f, 1f - staggerStart * 0.72f)
                        val cardP = if (effSlot <= 0.001f) {
                            expandFrac.coerceIn(0f, 1f)
                        } else {
                            ((expandFrac - staggerStart) / staggerSpan).coerceIn(0f, 1f)
                        }
                        val unfold = cardP * cardP * (3f - 2f * cardP)
                        val closed = 1f - unfold

                        val collapsedTy = if (row.top > 0 || i == 0) {
                            (stackTop + dPeek) - row.top.toFloat()
                        } else {
                            -row.cardHeightEstimate() * min(i, 4) * 0.85f
                        }

                        restSc = dScale + (1f - dScale) * unfold
                        restTy = collapsedTy * closed
                        restRx = dRx * closed
                        restAlpha = if (effSlot >= 2.2f) {
                            val revealP = ((cardP - 0.10f) / 0.52f).coerceIn(0f, 1f)
                            val openAlpha = revealP * revealP * (3f - 2f * revealP)
                            dAlpha + (openAlpha - dAlpha) * unfold
                        } else {
                            dAlpha + (1f - dAlpha) * unfold
                        }
                        restZ = dZ * closed + (18f * dens) * unfold
                        if (closed > 0.08f && effSlot > 0.1f) pivotRatioY = 0.35f
                    } else {
                        restZ = 18f * dens
                    }

                    // 3D rise-forward arc on advancing card (i == 1) + silky landing cushion on new front card (i == 0)
                    if (cycling && i == 1) {
                        val riseArc = sin(deckCycleProg.coerceIn(0f, 1f) * PI).toFloat()
                        restSc += 0.024f * riseArc
                        restRx += 10.5f * riseArc
                        restTy -= 6f * dens * riseArc
                        restZ += 16f * dens * riseArc
                        pivotRatioY = 0.35f
                    } else if (!cycling && i == 0 && deckSettleBounce > 0.001f && expandFrac < 0.05f) {
                        restSc += 0.016f * deckSettleBounce
                        restRx += 2.2f * deckSettleBounce
                    }

                    if (expandFrac >= 0.35f && abs(expandGapShift) > 0.5f && i >= expandGapStartIdx) {
                        restTy += expandGapShift
                    }
                    if (expandFrac >= 0.35f && (abs(row.gapSpringY) > 0.25f || abs(row.gapSpringVel) > 4f)) {
                        restTy += row.gapSpringY
                        val velUp = (-row.gapSpringVel / (860f * dens)).coerceIn(-0.6f, 1.15f)
                        val stretchFrac = (row.gapSpringY / (72f * dens)).coerceIn(-0.4f, 1.2f)
                        restRx += (velUp * -7.5f).coerceIn(-8.5f, 5.0f)
                        restSc += (velUp * 0.022f - abs(stretchFrac) * 0.006f).coerceIn(-0.016f, 0.028f)
                        pivotRatioY = 0.30f
                    }
                }
            }

            // Gentle 3D depth barrel carousel while scrolling expanded viewport
            val cardTop = row.top - scrollY + rubberY
            val cardBot = row.bottom - scrollY + rubberY
            var scrSc = 1f
            var scrTy = 0f
            var scrRx = 0f
            var scrAlpha = 1f

            if (expandFrac > 0.82f) {
                val active3D = ((expandFrac - 0.82f) / 0.18f).coerceIn(0f, 1f)
                if (cardTop < effTopBand) {
                    val tf = ((effTopBand - cardTop) / max(1f, row.height + effTopBand)).coerceIn(0f, 1f)
                    val easeT = tf * tf * (3f - 2f * tf)
                    scrSc = 1f - 0.11f * easeT * active3D
                    scrRx = 16f * easeT * active3D
                    scrTy = 6f * dens * easeT * active3D
                    scrAlpha = 1f - 0.84f * easeT * active3D
                    pivotRatioY = 0.80f
                    restZ *= (1f - 0.45f * easeT * active3D)
                } else if (cardBot > visH - effBotBand && cardTop < visH) {
                    val bf = ((cardBot - (visH - effBotBand)) / max(1f, row.height + effBotBand)).coerceIn(0f, 1f)
                    val easeB = bf * bf * (3f - 2f * bf)
                    scrSc = 1f - 0.10f * easeB * active3D
                    scrRx = -14f * easeB * active3D
                    scrTy = -6f * dens * easeB * active3D
                    scrAlpha = 1f - 0.75f * easeB * active3D
                    pivotRatioY = 0.20f
                    restZ *= (1f - 0.45f * easeB * active3D)
                }
            }

            // Composite sequential entrance fraction directly inside slot transform so arriving cards never fight deck slots!
            val ef = row.enterFrac
            val efClamped = ef.coerceIn(0f, 1f)
            val enterSc = 0.88f + 0.12f * ef
            val enterTy = -(14f * dens) * (1f - ef)
            val enterRx = -10f * (1f - ef)
            val enterFadeT = (efClamped / 0.52f).coerceIn(0f, 1f)
            val enterAlpha = enterFadeT * enterFadeT * (3f - 2f * enterFadeT)

            val rubFrac = (rubberY / (46f * dens)).coerceIn(-1f, 1f)
            val rubStretch = abs(rubFrac) * 0.032f
            val rubRx = if (expandFrac < 0.05f && abs(rubberY) > 0.2f) rubFrac * -4.8f else 0f
            if (expandFrac < 0.05f && abs(rubberY) > 0.2f) {
                pivotRatioY = if (rubberY < 0f) 0.18f else 0.82f
            }

            val finalSc = min(restSc, scrSc) * enterSc
            val finalRx = restRx + scrRx + enterRx + rubRx
            val finalTy = restTy + scrTy + enterTy
            val finalAlpha = (min(restAlpha, scrAlpha) * enterAlpha).coerceIn(0f, 1f)
            val finalZ = if (ef < 0.995f && i == 0) 36f * dens else restZ

            row.cameraDistance = (when {
                deckCycleProg > 0.001f -> 4800f
                gapSpringRunning -> 5400f
                else -> 12500f
            }) * dens
            row.pivotX = row.width * 0.5f
            row.pivotY = row.height * pivotRatioY
            val gapStretch = if (gapSpringRunning) (abs(row.gapSpringVel) / (1550f * dens)).coerceIn(0f, 0.052f) else 0f
            val totalStretch = gapStretch + rubStretch
            row.scaleX = finalSc * (1f - totalStretch * 0.42f)
            row.scaleY = finalSc * (1f + totalStretch)
            row.translationY = finalTy
            row.translationZ = finalZ
            row.rotationX = finalRx
            row.alpha = finalAlpha
            if (finalAlpha > 0.02f && cardBot >= -120f * dens && cardTop <= visH + 120f * dens) {
                row.invalidate()
            }
        }
    }

    private fun animateClearCascade() {
        if (hidingOnEmpty || clearCascadeActive) return
        val count = listCol.childCount
        if (count == 0) {
            onClearAll()
            return
        }
        val dismissibleRows = ArrayList<NotificationCardRow>(count)
        for (i in 0 until count) {
            val row = listCol.getChildAt(i) as? NotificationCardRow ?: continue
            if (row.item?.isDismissible != false) dismissibleRows.add(row)
        }
        if (dismissibleRows.isEmpty()) {
            onClearAll()
            return
        }
        clearCascadeActive = true
        val myGen = ++clearCascadeGen
        deckPromoteAnim?.cancel()
        deckCycleAnim?.cancel()
        deckSettleAnim?.cancel()
        swipePeekAnim?.cancel()
        deckCycleProg = 0f
        deckCycleCommitting = false
        deckSettleBounce = 0f

        clearBtn.animate().cancel()
        clearBtn.animate()
            .rotation(90f)
            .scaleX(0.86f)
            .scaleY(0.86f)
            .setDuration(240L)
            .setInterpolator(iosEase)
            .setUpdateListener { clearBtn.invalidate() }
            .start()

        val rows = dismissibleRows

        val visH = max(1f, scrollView.height.toFloat())
        val scrollY = scrollView.scrollY.toFloat()
        var animIdx = 0
        var maxDelayMs = 0L

        rows.forEach { row ->
            row.isDismissing = true
            row.animate().cancel()
            val cardTop = row.top - scrollY
            val cardBot = row.bottom - scrollY
            val onScreen = cardBot >= -40f * dens && cardTop <= visH + 60f * dens
            if (!onScreen && animIdx >= 4) {
                row.alpha = 0f
                return@forEach
            }

            val delayMs = (animIdx * 42L).coerceAtMost(168L)
            if (delayMs > maxDelayMs) maxDelayMs = delayMs

            val startTy = row.translationY
            val startTx = row.translationX
            val startSc = row.scaleX
            val startRx = row.rotationX
            val startAlpha = row.alpha
            val startZ = row.translationZ
            val liftDp = (26f + animIdx * 5f).coerceAtMost(50f) * dens
            val pullX = 14f * dens
            val targetTiltRx = 26f
            val targetTurnRy = 6.5f

            ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = delayMs
                duration = 285L
                interpolator = iosEase
                addUpdateListener { a ->
                    if (myGen != clearCascadeGen) return@addUpdateListener
                    val t = (a.animatedValue as Float).coerceIn(0f, 1f)
                    val ease = t * t * (3f - 2f * t)
                    val fadeT = (t / 0.88f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

                    row.cameraDistance = 5200f * dens
                    row.pivotX = row.width * 0.68f
                    row.pivotY = row.height * 0.20f
                    row.translationY = startTy - liftDp * ease
                    row.translationX = startTx + pullX * ease
                    val sc = startSc * (1f - 0.34f * ease)
                    row.scaleX = sc
                    row.scaleY = sc
                    row.rotationX = startRx + targetTiltRx * ease
                    row.rotationY = targetTurnRy * ease
                    row.translationZ = startZ * (1f - 0.85f * ease)
                    row.alpha = (startAlpha * (1f - fadeT)).coerceIn(0f, 1f)
                    row.invalidate()
                }
                start()
            }
            animIdx++
        }

        headerRow.animate().cancel()
        headerRow.animate()
            .alpha(0f)
            .translationY(-10f * dens)
            .scaleX(0.95f)
            .scaleY(0.95f)
            .setStartDelay((maxDelayMs + 70L).coerceAtMost(210L))
            .setDuration(190L)
            .setInterpolator(iosEase)
            .setUpdateListener { clearBtn.invalidate() }
            .start()

        postDelayed({
            if (myGen == clearCascadeGen) {
                onClearAll()
                if (clearCascadeActive && currentItems.isNotEmpty()) {
                    clearCascadeActive = false
                    headerRow.animate().cancel()
                    headerRow.alpha = 1f
                    headerRow.translationY = 0f
                    headerRow.scaleX = 1f
                    headerRow.scaleY = 1f
                    clearBtn.animate().cancel()
                    clearBtn.rotation = 0f
                    clearBtn.scaleX = 1f
                    clearBtn.scaleY = 1f
                    updateCard3DAndPeek()
                }
            }
        }, maxDelayMs + 285L)
    }

    private class RubberScrollView(context: Context) : ScrollView(context) {
        private val dens = resources.displayMetrics.density
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val vertSlop = min(touchSlop, 8f * dens)
        private val scroller = OverScroller(context)
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var startRawX = 0f
        private var startRawY = 0f
        private var lastRawY = 0f
        private var dragActive = false
        private var startedExpanded = false
        private var startExpandFrac = 0f
        private var startedAtTop = true
        private var vt: VelocityTracker? = null
        private var rubberAnim: ValueAnimator? = null
        var rubberBotY = 0f
            private set
        var onPullOverscroll: ((Float) -> Unit)? = null
        var onRubberChanged: (() -> Unit)? = null
        var onInteractionStart: (() -> Unit)? = null
        fun isActivelyDragging(): Boolean = dragActive || activePointerId != MotionEvent.INVALID_POINTER_ID
        private fun ptrRawX(ev: MotionEvent, idx: Int): Float = ev.getX(idx) + (ev.rawX - ev.x)
        private fun ptrRawY(ev: MotionEvent, idx: Int): Float = ev.getY(idx) + (ev.rawY - ev.y)
        var getExpandTravelPx: () -> Float = { 300f * dens }
        var canCycleDeckFn: () -> Boolean = { false }
        var isCyclingFn: () -> Boolean = { false }
        var onDeckCycleDeltaFn: (Float) -> Unit = {}
        var onDeckCycleReleaseFn: (Float, Float, Boolean) -> Unit = { _, _, _ -> }

        private var canExpandFn: () -> Boolean = { false }
        private var getExpandFn: () -> Float = { 0f }
        private var setExpandFn: (Float) -> Unit = {}
        private var onReleaseFn: (Float, Float, Float, Float) -> Unit = { _, _, _, _ -> }

        fun setExpandCallbacks(
            canExpand: () -> Boolean,
            getExpand: () -> Float,
            setExpand: (Float) -> Unit,
            onRelease: (Float, Float, Float, Float) -> Unit
        ) {
            canExpandFn = canExpand
            getExpandFn = getExpand
            setExpandFn = setExpand
            onReleaseFn = onRelease
        }

        fun abortScrolling() {
            if (!scroller.isFinished) scroller.abortAnimation()
            rubberAnim?.cancel()
            rubberAnim = null
            if (rubberBotY != 0f) setRubber(0f)
        }

        fun resetAllTouchAndScroll() {
            abortScrolling()
            activePointerId = MotionEvent.INVALID_POINTER_ID
            dragActive = false
            vt?.recycle()
            vt = null
            if (scrollY != 0) scrollTo(0, 0)
        }

        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            if (disallowIntercept) {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                dragActive = false
                vt?.recycle()
                vt = null
            }
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }

        fun smoothScrollToTop() {
            abortScrolling()
            if (scrollY > 0) {
                scroller.startScroll(0, scrollY, 0, -scrollY, 360)
                postInvalidateOnAnimation()
            }
        }

        private fun setRubber(y: Float) {
            rubberBotY = y
            getChildAt(0)?.translationY = y
            if (!canExpandFn()) {
                onPullOverscroll?.invoke((y * 0.24f).coerceIn(-12f * dens, 14f * dens))
            }
            onRubberChanged?.invoke()
            invalidate()
        }

        private val rubberEase = OvershootInterpolator(1.65f)

        private fun springBackRubber() {
            if (!scroller.isFinished) scroller.abortAnimation()
            if (abs(rubberBotY) < 0.5f) {
                setRubber(0f)
                return
            }
            rubberAnim?.cancel()
            val start = rubberBotY
            rubberAnim = ValueAnimator.ofFloat(start, 0f).apply {
                duration = 360L
                interpolator = rubberEase
                addUpdateListener { a -> setRubber(a.animatedValue as Float) }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        rubberAnim = null
                    }
                })
                start()
            }
        }

        override fun computeScroll() {
            if (scroller.computeScrollOffset()) {
                val maxScroll = max(0, (getChildAt(0)?.height ?: 0) - height)
                val cy = scroller.currY
                when {
                    cy < 0 -> {
                        rubberAnim?.cancel()
                        if (scrollY != 0) scrollTo(0, 0)
                        setRubber(min(44f * dens, -cy.toFloat()))
                    }
                    cy > maxScroll -> {
                        rubberAnim?.cancel()
                        if (scrollY != maxScroll) scrollTo(0, maxScroll)
                        setRubber(-min(44f * dens, (cy - maxScroll).toFloat()))
                    }
                    else -> {
                        if (rubberBotY != 0f) setRubber(0f)
                        if (scrollY != cy) scrollTo(0, cy)
                    }
                }
                onRubberChanged?.invoke()
                postInvalidateOnAnimation()
            } else if (!dragActive && abs(rubberBotY) > 0.5f && rubberAnim?.isRunning != true) {
                springBackRubber()
            }
        }

        // Clip ONLY vertically to ScrollView bounds, leaving left & right completely unclipped so swipes fade smoothly!
        override fun dispatchDraw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.clipRect(-width * 2, scrollY, width * 3, scrollY + height)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(saved)
        }

        private fun trackRawMovement(ev: MotionEvent) {
            val copy = MotionEvent.obtain(ev)
            copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
            vt?.addMovement(copy)
            copy.recycle()
        }

        private fun processVerticalDelta(dy: Float, rawY: Float) {
            val curExp = getExpandFn()
            val canExp = canExpandFn()
            val travel = max(220f * dens, getExpandTravelPx())

            if (!startedExpanded && curExp <= 0.001f && canCycleDeckFn() && (isCyclingFn() || dy > 0f)) {
                onDeckCycleDeltaFn(dy)
                return
            }

            if (canExp && dy < 0f && curExp < 0.999f) {
                val next = (curExp + (-dy) / travel).coerceIn(0f, 1f)
                setExpandFn(next)
                val usedPx = (next - curExp) * travel
                val leftover = (-dy) - usedPx
                if (next >= 0.999f && leftover > 0.5f) {
                    val maxScroll = max(0, (getChildAt(0)?.height ?: 0) - height)
                    val avail = max(0, maxScroll - scrollY)
                    if (avail > 0) scrollBy(0, min(avail, leftover.roundToInt()))
                }
                return
            }
            if (canExp && dy > 0f && scrollY <= 0 && rubberBotY >= -0.5f && curExp > 0.001f) {
                val next = (curExp - dy / travel).coerceIn(0f, 1f)
                setExpandFn(next)
                return
            }
            if (curExp >= 0.999f || !canExp) {
                val maxScroll = max(0, (getChildAt(0)?.height ?: 0) - height)
                var remDy = dy
                if (rubberBotY < -0.5f && remDy > 0f) {
                    val absorb = min(-rubberBotY, remDy)
                    setRubber(rubberBotY + absorb)
                    remDy -= absorb
                    if (remDy <= 0.01f) return
                } else if (rubberBotY > 0.5f && remDy < 0f) {
                    val absorb = min(rubberBotY, -remDy)
                    setRubber(rubberBotY - absorb)
                    remDy += absorb
                    if (remDy >= -0.01f) return
                }
                if (remDy < 0f) {
                    val avail = max(0, maxScroll - scrollY)
                    if (avail > 0) {
                        val used = min(avail.toFloat(), -remDy)
                        scrollBy(0, used.roundToInt())
                        val left = (-remDy) - used
                        if (left > 0.5f) {
                            val resist = exp(-abs(rubberBotY) / (30f * dens)).coerceIn(0.10f, 1f)
                            setRubber(max(-46f * dens, rubberBotY - left * 0.44f * resist))
                        }
                    } else {
                        val resist = exp(-abs(rubberBotY) / (30f * dens)).coerceIn(0.10f, 1f)
                        setRubber(max(-46f * dens, rubberBotY + remDy * 0.44f * resist))
                    }
                } else if (remDy > 0f) {
                    if (scrollY > 0) {
                        val used = min(scrollY.toFloat(), remDy)
                        scrollBy(0, -used.roundToInt())
                        val left = remDy - used
                        if (left > 0.5f && canExp) {
                            setExpandFn((curExp - left / travel).coerceIn(0f, 1f))
                        }
                    } else if (!canExp && !canCycleDeckFn()) {
                        val resist = exp(-abs(rubberBotY) / (28f * dens)).coerceIn(0.10f, 1f)
                        setRubber(min(38f * dens, rubberBotY + remDy * 0.42f * resist))
                    }
                }
                return
            }
            if (scrollY <= 0 && curExp <= 0.001f && rawY > startRawY) {
                onPullOverscroll?.invoke(min(18f * dens, (rawY - startRawY) * 0.14f))
            }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    abortScrolling()
                    onInteractionStart?.invoke()
                    activePointerId = ev.getPointerId(0)
                    startExpandFrac = getExpandFn()
                    startedExpanded = startExpandFrac >= 0.99f
                    startedAtTop = scrollY <= (4f * dens).roundToInt()
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    lastRawY = ev.rawY
                    dragActive = false
                    vt?.recycle()
                    vt = VelocityTracker.obtain()
                    trackRawMovement(ev)
                }
                MotionEvent.ACTION_POINTER_DOWN -> return false
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(activePointerId)
                    if (idx < 0) return false
                    trackRawMovement(ev)
                    val curRawX = ptrRawX(ev, idx)
                    val curRawY = ptrRawY(ev, idx)
                    val dx = curRawX - startRawX
                    val dy = curRawY - startRawY
                    val curExp = getExpandFn()
                    val canExp = canExpandFn()
                    val hasCards = ((getChildAt(0) as? ViewGroup)?.childCount ?: 0) > 0
                    val cyclePossible = !startedExpanded && curExp <= 0.001f && dy > 0f && canCycleDeckFn()
                    val unexpandableRubber = !canExp && hasCards && curExp <= 0.001f && (dy < 0f || !canCycleDeckFn())
                    val slopReq = if (cyclePossible || unexpandableRubber || (canExp && curExp < 0.999f)) vertSlop else touchSlop
                    if (abs(dy) > slopReq && abs(dy) > abs(dx) * 1.05f) {
                        if (cyclePossible ||
                            unexpandableRubber ||
                            (canExp && ((dy < 0f && curExp < 0.999f) || (dy > 0f && scrollY <= 0 && curExp > 0.001f))) ||
                            curExp >= 0.999f ||
                            canScrollVertically(1) ||
                            canScrollVertically(-1)
                        ) {
                            dragActive = true
                            val initialDy = curRawY - lastRawY
                            lastRawY = curRawY
                            processVerticalDelta(initialDy, curRawY)
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val upIdx = ev.actionIndex
                    if (ev.getPointerId(upIdx) == activePointerId) {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                    }
                    return false
                }
                MotionEvent.ACTION_UP -> {
                    val idx = ev.findPointerIndex(activePointerId).let { if (it >= 0) it else 0 }
                    val curRawX = ptrRawX(ev, idx)
                    val curRawY = ptrRawY(ev, idx)
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    trackRawMovement(ev)
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    val netDy = curRawY - startRawY
                    val netDx = curRawX - startRawX
                    val curExp = getExpandFn()
                    val canExp = canExpandFn()
                    val downCycleFlick = !startedExpanded && curExp <= 0.001f && canCycleDeckFn() &&
                        abs(netDy) >= abs(netDx) && ((vy > 110f * dens && netDy > 6f * dens) || netDy >= max(vertSlop, 14f * dens))
                    if (downCycleFlick) {
                        dragActive = false
                        onDeckCycleReleaseFn(netDy, vy, false)
                        return true
                    }
                    val upFlick = canExp && curExp < 0.995f && abs(netDy) >= abs(netDx) &&
                        ((-vy > 105f * dens && -netDy > 6f * dens) || -netDy >= max(vertSlop, 12f * dens))
                    val downFlick = canExp && curExp >= 0.995f && startedAtTop && scrollY <= 0 &&
                        abs(netDy) >= abs(netDx) && ((vy > 105f * dens && netDy > 6f * dens) || netDy >= max(vertSlop, 12f * dens))
                    if (upFlick || downFlick) {
                        dragActive = false
                        onReleaseFn(startExpandFrac, if (downFlick) 0.88f else curExp, netDy, vy)
                        return true
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    vt?.recycle()
                    vt = null
                    dragActive = false
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    abortScrolling()
                    onInteractionStart?.invoke()
                    activePointerId = ev.getPointerId(0)
                    startExpandFrac = getExpandFn()
                    startedExpanded = startExpandFrac >= 0.99f
                    startedAtTop = scrollY <= (4f * dens).roundToInt()
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    lastRawY = ev.rawY
                    dragActive = false
                    vt?.recycle()
                    vt = VelocityTracker.obtain()
                    trackRawMovement(ev)
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> return true
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(activePointerId)
                    if (idx < 0) return true
                    trackRawMovement(ev)
                    val curRawX = ptrRawX(ev, idx)
                    val curRawY = ptrRawY(ev, idx)
                    if (!dragActive) {
                        val totalDy = curRawY - startRawY
                        val totalDx = curRawX - startRawX
                        val curExp = getExpandFn()
                        val canExp = canExpandFn()
                        val hasCards = ((getChildAt(0) as? ViewGroup)?.childCount ?: 0) > 0
                        val cyclePossible = !startedExpanded && curExp <= 0.001f && totalDy > 0f && canCycleDeckFn()
                        val unexpandableRubber = !canExp && hasCards && curExp <= 0.001f && (totalDy < 0f || !canCycleDeckFn())
                        val slopReq = if (cyclePossible || unexpandableRubber || (canExp && curExp < 0.999f)) vertSlop else touchSlop
                        if (abs(totalDy) > slopReq && abs(totalDy) > abs(totalDx) * 1.05f) {
                            dragActive = true
                            val initialDy = curRawY - lastRawY
                            lastRawY = curRawY
                            processVerticalDelta(initialDy, curRawY)
                        }
                        return true
                    }

                    val dy = curRawY - lastRawY
                    lastRawY = curRawY
                    processVerticalDelta(dy, curRawY)
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val upIdx = ev.actionIndex
                    if (ev.getPointerId(upIdx) == activePointerId) {
                        val curRawX = ptrRawX(ev, upIdx)
                        val curRawY = ptrRawY(ev, upIdx)
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        vt?.computeCurrentVelocity(1000)
                        val vy = vt?.yVelocity ?: 0f
                        vt?.recycle()
                        vt = null
                        if (canExpandFn() || abs(rubberBotY) <= 0.5f) {
                            onPullOverscroll?.invoke(0f)
                        }
                        val curExp = getExpandFn()
                        val netTotalDy = curRawY - startRawY
                        dragActive = false
                        springBackRubber()
                        if (!startedExpanded && curExp <= 0.001f && isCyclingFn()) {
                            onDeckCycleReleaseFn(netTotalDy, vy, false)
                        } else if (canExpandFn() && curExp > 0.002f && curExp < 0.995f) {
                            onReleaseFn(startExpandFrac, curExp, netTotalDy, vy)
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val idx = ev.findPointerIndex(activePointerId).let { if (it >= 0) it else 0 }
                    val curRawX = ptrRawX(ev, idx)
                    val curRawY = ptrRawY(ev, idx)
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    trackRawMovement(ev)
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    if (canExpandFn() || abs(rubberBotY) <= 0.5f) {
                        onPullOverscroll?.invoke(0f)
                    }
                    val curExp = getExpandFn()
                    val canExp = canExpandFn()
                    val wasDrag = dragActive
                    val netTotalDy = curRawY - startRawY
                    val netTotalDx = curRawX - startRawX
                    val wasBottomOverscroll = rubberBotY < -0.5f
                    val wasTopOverscroll = rubberBotY > 0.5f
                    dragActive = false
                    springBackRubber()

                    val isFastUpFlick = ev.actionMasked == MotionEvent.ACTION_UP &&
                        -vy > 110f * dens && -netTotalDy > 6f * dens && abs(netTotalDy) >= abs(netTotalDx)
                    val isFastDownFlick = ev.actionMasked == MotionEvent.ACTION_UP &&
                        vy > 110f * dens && netTotalDy > 6f * dens && abs(netTotalDy) >= abs(netTotalDx)

                    if (!startedExpanded && curExp <= 0.001f && (isCyclingFn() || (canCycleDeckFn() && isFastDownFlick))) {
                        onDeckCycleReleaseFn(netTotalDy, vy, ev.actionMasked == MotionEvent.ACTION_CANCEL)
                        return true
                    }
                    if (canExp && curExp < 0.995f && (wasDrag || isFastUpFlick || (curExp > 0.002f))) {
                        onReleaseFn(startExpandFrac, curExp, netTotalDy, vy)
                        return true
                    }
                    if (curExp >= 0.995f && (wasDrag || isFastDownFlick)) {
                        val maxScroll = max(0, (getChildAt(0)?.height ?: 0) - height)
                        val hittingBottomBound = wasBottomOverscroll || (scrollY >= maxScroll && vy <= 0f)
                        val hittingTopBound = wasTopOverscroll || (scrollY <= 0 && vy >= 0f)
                        if (canExp && startedAtTop && scrollY <= 0 && (vy > 105f * dens || netTotalDy > 18f * dens)) {
                            onReleaseFn(startExpandFrac, 0.88f, netTotalDy, vy)
                        } else if (!hittingBottomBound && !hittingTopBound &&
                            (startedExpanded || scrollY > (12f * dens).roundToInt()) && abs(vy) > 150f * dens
                        ) {
                            scroller.fling(0, scrollY, 0, (-vy).roundToInt(), 0, 0, 0, maxScroll, 0, (42f * dens).roundToInt())
                            postInvalidateOnAnimation()
                        }
                    }
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private class GlassClearCircleButton(
        context: Context,
        backdrop: LiquidGlassShaders.BackdropState,
        perf: PerfMonitor,
        private val getRootShell: () -> View?,
        private val onClick: () -> Unit
    ) : View(context) {
        private val dens = resources.displayMetrics.density
        private val glassHelper = LiquidGlassCardHelper(backdrop, perf, 17f, 14f, 10f, 1.44f, 0.24f)
        private val xPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.9f * dens
            strokeCap = Paint.Cap.ROUND
        }
        var uiInk = Color.WHITE
        var glassBg = Color.argb(20, 255, 255, 255)
        private val locBuf = IntArray(2)
        private val rootLocBuf = IntArray(2)

        init {
            setWillNotDraw(false)
            val cSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
            var cPtrId = MotionEvent.INVALID_POINTER_ID
            var cDownX = 0f
            var cDownY = 0f
            fun cRawX(ev: MotionEvent, idx: Int): Float = ev.getX(idx) + (ev.rawX - ev.x)
            fun cRawY(ev: MotionEvent, idx: Int): Float = ev.getY(idx) + (ev.rawY - ev.y)
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        cPtrId = ev.getPointerId(0)
                        cDownX = ev.rawX
                        cDownY = ev.rawY
                        animate().cancel()
                        animate().scaleX(0.84f).scaleY(0.84f).setDuration(90L).start()
                        true
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> true
                    MotionEvent.ACTION_POINTER_UP -> {
                        if (ev.getPointerId(ev.actionIndex) == cPtrId) {
                            cPtrId = MotionEvent.INVALID_POINTER_ID
                            animate().cancel()
                            animate().scaleX(1f).scaleY(1f).setDuration(240L).start()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val idx = ev.findPointerIndex(cPtrId)
                        val isTap = idx >= 0 && abs(cRawX(ev, idx) - cDownX) <= cSlop && abs(cRawY(ev, idx) - cDownY) <= cSlop
                        cPtrId = MotionEvent.INVALID_POINTER_ID
                        animate().cancel()
                        if (isTap) {
                            animate().scaleX(1f).scaleY(1f).setDuration(320L).setInterpolator(OvershootInterpolator(2.0f)).start()
                            onClick()
                        } else {
                            animate().scaleX(1f).scaleY(1f).setDuration(240L).start()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        cPtrId = MotionEvent.INVALID_POINTER_ID
                        animate().cancel()
                        animate().scaleX(1f).scaleY(1f).setDuration(240L).start()
                        true
                    }
                    else -> false
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            val rootShell = getRootShell()
            getLocationInWindow(locBuf)
            val ox: Float
            val oy: Float
            if (rootShell != null) {
                rootShell.getLocationInWindow(rootLocBuf)
                ox = (locBuf[0] - rootLocBuf[0]).toFloat()
                oy = (locBuf[1] - rootLocBuf[1]).toFloat()
            } else {
                ox = locBuf[0].toFloat()
                oy = locBuf[1].toFloat()
            }
            glassHelper.draw(this, canvas, glassBg, ox, oy)
            xPaint.color = uiInk
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = 5.2f * dens
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, xPaint)
            canvas.drawLine(cx + r, cy - r, cx - r, cy + r, xPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private class NotificationCardRow(
        context: Context,
        private var hub: NotificationHub,
        backdrop: LiquidGlassShaders.BackdropState,
        perf: PerfMonitor,
        private val getRootShell: () -> View?,
        private val onSwipeProgress: (NotificationCardRow, Float) -> Unit,
        private val onSwipeCancel: (NotificationCardRow) -> Unit,
        private val onDismiss: (NotificationCardRow, LockNotification, Float, Float) -> Unit,
        private val onTap: (LockNotification) -> Unit,
        private val onLongPress: (LockNotification, RectF) -> Unit,
        private val onPressCancelled: () -> Unit,
        private val onEntranceFrame: () -> Unit,
        private val onHaptic: (String) -> Unit
    ) : FrameLayout(context) {

        private val dens = resources.displayMetrics.density
        // Standard frosted card glass (non-crystal) + fixed clock-quality white inner shadow (100% · 0.3 · 76° · 100% · #FFFFFF)
        private val glassHelper = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 24f,
            bezelDp = 20f,
            thickDp = 16f,
            ior = 1.48f,
            shadowInt = 0f,
            innerShadow = 0f,
            useBlurredBackdrop = false,
            crystalGlassMode = false,
            clockInnerOp = 1f,
            clockInnerThick = 0.3f,
            clockInnerAngleDeg = 76f,
            clockInnerFade = 1f,
            clockInnerColor = Color.WHITE
        )
        private val dismissEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

        private val iconView: ImageView
        private val countBadge: TextView
        private val titleText: TextView
        private val bodyText: TextView
        private val timeText: TextView

        internal var item: LockNotification? = null
        private var fixedCardHeight = 0
        private var uiInk = Color.WHITE
        private var uiDim = Color.argb(212, 255, 255, 255)
        private var glassBg = Color.argb(26, 18, 22, 30)

        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var cardPtrId = MotionEvent.INVALID_POINTER_ID
        private var downRawX = 0f
        private var downRawY = 0f
        private var basePressSc = 1f
        private var basePressAlpha = 1f
        private var vt: VelocityTracker? = null
        private var enterAnim: ValueAnimator? = null
        var isDragging = false
            private set
        var isDismissing = false
        private fun cRawX(ev: MotionEvent, idx: Int): Float = ev.getX(idx) + (ev.rawX - ev.x)
        private fun cRawY(ev: MotionEvent, idx: Int): Float = ev.getY(idx) + (ev.rawY - ev.y)
        var enterFrac = 1f
            private set
        private var lpFired = false
        private val lpRunnable = Runnable {
            val cur = item ?: return@Runnable
            if (!isDragging && !isDismissing && cardPtrId != MotionEvent.INVALID_POINTER_ID) {
                lpFired = true
                onHaptic("heavy")
                parent?.requestDisallowInterceptTouchEvent(true)
                val loc = IntArray(2)
                getLocationInWindow(loc)
                val rootLoc = IntArray(2)
                getRootShell()?.getLocationInWindow(rootLoc)
                val origin = RectF(
                    (loc[0] - rootLoc[0]).toFloat(),
                    (loc[1] - rootLoc[1]).toFloat(),
                    (loc[0] - rootLoc[0] + width).toFloat(),
                    (loc[1] - rootLoc[1] + height).toFloat()
                )
                animate().cancel()
                onPressCancelled()
                onLongPress(cur, origin)
            }
        }
        var gapSpringY = 0f
        var gapSpringVel = 0f
        var gapSpringDelayMs = 0L
        var gapSpringOmega = 16.5f
        var gapSpringZeta = 0.62f

        fun clearGapSpring() {
            gapSpringY = 0f
            gapSpringVel = 0f
            gapSpringDelayMs = 0L
        }

        init {
            setWillNotDraw(false)
            layoutDirection = LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            cameraDistance = 11500f * dens
            // Every lock-screen card is the same compact fixed box (title + LOCK_SCREEN_LINES
            // body lines), so the stack stays small and uniform whatever arrives and never grows
            // past the space reserved above the flashlight/camera shortcuts.
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, fixedCardHeightPx()).apply {
                bottomMargin = (8f * dens).roundToInt()
            }
            setPadding((13f * dens).roundToInt(), (11f * dens).roundToInt(), (14f * dens).roundToInt(), (11f * dens).roundToInt())

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }

            val iconBox = FrameLayout(context).apply {
                val boxSz = (44f * dens).roundToInt()
                layoutParams = LinearLayout.LayoutParams(boxSz, boxSz).apply { marginEnd = (11f * dens).roundToInt() }
                clipChildren = false
                clipToPadding = false
            }
            iconView = ImageView(context).apply {
                val sz = (39f * dens).roundToInt()
                layoutParams = LayoutParams(sz, sz, Gravity.START or Gravity.CENTER_VERTICAL)
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, v.width, v.height, 10.5f * dens)
                    }
                }
            }
            countBadge = TextView(context).apply {
                setTextColor(Color.argb(235, 16, 20, 28))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                minWidth = (17f * dens).roundToInt()
                setPadding((4f * dens).roundToInt(), 0, (4f * dens).roundToInt(), 0)
                background = GradientDrawable().apply {
                    setColor(Color.argb(242, 244, 246, 250))
                    cornerRadius = 999f
                }
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, (17f * dens).roundToInt(), Gravity.TOP or Gravity.END)
                visibility = GONE
            }
            iconBox.addView(iconView)
            iconBox.addView(countBadge)

            val meta = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (8f * dens).roundToInt()
                }
            }
            titleText = TextView(context).apply {
                setTextColor(uiInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, NotificationBodyText.LOCK_SCREEN_TITLE_SP)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(4.5f * dens, 0f, 1.0f * dens, Color.argb(128, 0, 0, 0))
                // One fixed title line box: identical for every notification.
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    NotificationBodyText.lockScreenLineBox(
                        this, NotificationBodyText.LOCK_SCREEN_TITLE_LINE_SP, 1
                    )
                )
            }
            bodyText = TextView(context).apply {
                setTextColor(uiDim)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, NotificationBodyText.LOCK_SCREEN_BODY_SP)
                maxLines = NotificationBodyText.LOCK_SCREEN_LINES
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(4.0f * dens, 0f, 0.9f * dens, Color.argb(118, 0, 0, 0))
                // Fixed compact LOCK_SCREEN_LINES body box: short and long notifications are the
                // same small card, and anything longer stops at the last line with an ellipsis.
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    NotificationBodyText.lockScreenLineBox(
                        this, NotificationBodyText.LOCK_SCREEN_BODY_LINE_SP, NotificationBodyText.LOCK_SCREEN_LINES
                    )
                )
            }
            meta.addView(titleText)
            meta.addView(bodyText)

            // Lock the card to the exact box sum of the views it actually holds (never less than
            // the shared reserved height), so the uniform size never depends on the text, script
            // or emoji of a single notification.
            val fixedBoxH = paddingTop + paddingBottom +
                (titleText.layoutParams as LinearLayout.LayoutParams).height +
                (bodyText.layoutParams as LinearLayout.LayoutParams).height
            val uniformH = max(fixedBoxH, fixedCardHeightPx())
            (layoutParams as LinearLayout.LayoutParams).height = uniformH
            fixedCardHeight = uniformH

            timeText = TextView(context).apply {
                setTextColor(Color.argb(185, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                setShadowLayer(3.5f * dens, 0f, 0.8f * dens, Color.argb(110, 0, 0, 0))
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.TOP
                    topMargin = (2f * dens).roundToInt()
                }
            }

            row.addView(iconBox)
            row.addView(meta)
            row.addView(timeText)
            addView(row)
        }

        fun bind(data: LockNotification, hubRef: NotificationHub) {
            hub = hubRef
            item = data
            titleText.text = data.title
            bodyText.text = data.text
            timeText.text = NotificationHub.formatRelativeTime(data.timestampMs)
            iconView.setImageBitmap(hubRef.getAppIcon(data.packageName, (39f * dens).roundToInt()))
            if (data.count > 1) {
                countBadge.text = data.count.toString()
                countBadge.visibility = VISIBLE
            } else {
                countBadge.visibility = GONE
            }
        }

        fun applyTheme(ink: Int, dim: Int, gBg: Int) {
            uiInk = ink
            uiDim = dim
            glassBg = gBg
            titleText.setTextColor(ink)
            bodyText.setTextColor(dim)
            timeText.setTextColor(Color.argb(190, Color.red(ink), Color.green(ink), Color.blue(ink)))
            val titleShadow = if (ink == Color.WHITE) Color.argb(128, 0, 0, 0) else Color.TRANSPARENT
            val bodyShadow = if (ink == Color.WHITE) Color.argb(118, 0, 0, 0) else Color.TRANSPARENT
            val timeShadow = if (ink == Color.WHITE) Color.argb(110, 0, 0, 0) else Color.TRANSPARENT
            titleText.setShadowLayer(4.5f * dens, 0f, 1.0f * dens, titleShadow)
            bodyText.setShadowLayer(4.0f * dens, 0f, 0.9f * dens, bodyShadow)
            timeText.setShadowLayer(3.5f * dens, 0f, 0.8f * dens, timeShadow)
            WallpaperInk.applyTextTree(this)
            invalidate()
        }

        fun fixedCardHeightPx(): Int = NotificationBodyText.lockScreenCardHeightPx(resources)

        fun cardHeightEstimate(): Float {
            if (height > 0) return height.toFloat()
            // Every card is the same fixed height, so the estimate is exact before first layout too.
            return fixedCardHeight.toFloat()
        }

        fun resetForReuse() {
            animate().cancel()
            enterAnim?.cancel()
            enterAnim = null
            enterFrac = 1f
            isDismissing = false
            isDragging = false
            lpFired = false
            cardPtrId = MotionEvent.INVALID_POINTER_ID
            removeCallbacks(lpRunnable)
            vt?.recycle(); vt = null
            clearGapSpring()
            translationX = 0f
            translationY = 0f
            translationZ = 0f
            rotation = 0f
            rotationX = 0f
            rotationY = 0f
            scaleX = 1f
            scaleY = 1f
            alpha = 1f
            pivotX = width * 0.5f
            pivotY = height * 0.5f
        }

        fun playEntrance3D(delayMs: Long) {
            enterAnim?.cancel()
            enterFrac = 0f
            onEntranceFrame()
            enterAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = delayMs
                duration = 420L
                interpolator = OvershootInterpolator(1.22f)
                addUpdateListener { a ->
                    enterFrac = a.animatedValue as Float
                    onEntranceFrame()
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        enterFrac = 1f
                        onEntranceFrame()
                        invalidate()
                    }
                })
                start()
            }
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(lpRunnable)
            super.onDetachedFromWindow()
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (isDismissing) return false
            val cur = item ?: return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    enterAnim?.cancel()
                    enterFrac = 1f
                    cardPtrId = ev.getPointerId(0)
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    isDragging = false
                    lpFired = false
                    removeCallbacks(lpRunnable)
                    postDelayed(lpRunnable, 410L)
                    basePressSc = scaleX.coerceIn(0.80f, 1.05f)
                    basePressAlpha = alpha.coerceIn(0.05f, 1f)
                    vt?.recycle()
                    vt = VelocityTracker.obtain().apply { addMovement(ev) }
                    animate().cancel()
                    pivotX = width * 0.5f
                    pivotY = height * 0.5f
                    animate().scaleX(basePressSc * 0.968f).scaleY(basePressSc * 0.964f).setDuration(110L).start()
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    removeCallbacks(lpRunnable)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (lpFired) return true
                    val idx = ev.findPointerIndex(cardPtrId)
                    if (idx < 0) return true
                    vt?.addMovement(ev)
                    val curRawX = cRawX(ev, idx)
                    val curRawY = cRawY(ev, idx)
                    val dx = curRawX - downRawX
                    val dy = curRawY - downRawY
                    if (hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        removeCallbacks(lpRunnable)
                    }
                    if (!isDragging && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.1f) {
                        isDragging = true
                        removeCallbacks(lpRunnable)
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (isDragging) {
                        val w = max(1f, width.toFloat())
                        val clampedDx = if (cur.isDismissible) dx else (dx * 0.20f)
                        val dragFrac = (abs(clampedDx) / (w * 0.65f)).coerceIn(0f, 1.3f)
                        // Dissolve softly & tilt in 3D with zero edge scissor clipping
                        pivotX = width * 0.5f
                        pivotY = height * 0.5f
                        translationX = clampedDx
                        rotationY = (clampedDx / w * 11f).coerceIn(-12f, 12f)
                        rotation = (clampedDx / w * 2.4f).coerceIn(-3f, 3f)
                        val sc = basePressSc * (1f - min(0.10f, dragFrac * 0.08f))
                        scaleX = sc
                        scaleY = sc
                        val fade = (1f - dragFrac * 0.90f).coerceIn(0.02f, 1f)
                        alpha = basePressAlpha * fade * sqrt(fade)
                        onSwipeProgress(this, if (cur.isDismissible) dragFrac.coerceIn(0f, 1f) else 0f)
                        invalidate()
                    } else if (abs(dy) > touchSlop) {
                        removeCallbacks(lpRunnable)
                        animate().cancel()
                        onPressCancelled()
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    removeCallbacks(lpRunnable)
                    if (ev.getPointerId(ev.actionIndex) == cardPtrId) {
                        cardPtrId = MotionEvent.INVALID_POINTER_ID
                        vt?.computeCurrentVelocity(1000)
                        val vx = vt?.xVelocity ?: 0f
                        vt?.recycle()
                        vt = null
                        if (lpFired) {
                            lpFired = false
                            return true
                        }
                        if (isDragging) {
                            isDragging = false
                            val w = max(1f, width.toFloat())
                            val shouldDismiss = cur.isDismissible && (abs(translationX) >= w * 0.28f || abs(vx) >= 800f * dens)
                            if (shouldDismiss) {
                                dismissWithSpring3D(cur, dir = if (translationX >= 0f || vx > 0f) 1f else -1f, vx = vx)
                            } else {
                                onSwipeCancel(this)
                                snapBackRubbery()
                            }
                        } else {
                            animate().cancel()
                            onSwipeCancel(this)
                            onPressCancelled()
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(lpRunnable)
                    val idx = ev.findPointerIndex(cardPtrId).let { if (it >= 0) it else 0 }
                    val curRawX = cRawX(ev, idx)
                    val curRawY = cRawY(ev, idx)
                    cardPtrId = MotionEvent.INVALID_POINTER_ID
                    vt?.addMovement(ev)
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    vt?.recycle()
                    vt = null

                    if (lpFired) {
                        lpFired = false
                        return true
                    }

                    if (isDragging) {
                        isDragging = false
                        val w = max(1f, width.toFloat())
                        val shouldDismiss = cur.isDismissible &&
                            (abs(translationX) >= w * 0.28f || abs(vx) >= 800f * dens) &&
                            ev.actionMasked == MotionEvent.ACTION_UP
                        if (shouldDismiss) {
                            dismissWithSpring3D(cur, dir = if (translationX >= 0f || vx > 0f) 1f else -1f, vx = vx)
                        } else {
                            onSwipeCancel(this)
                            snapBackRubbery()
                        }
                    } else {
                        animate().cancel()
                        onSwipeCancel(this)
                        if (ev.actionMasked == MotionEvent.ACTION_UP &&
                            abs(curRawX - downRawX) < touchSlop &&
                            abs(curRawY - downRawY) < touchSlop
                        ) {
                            onHaptic("pop")
                            pivotX = width * 0.5f
                            pivotY = height * 0.5f
                            scaleX = basePressSc * 0.94f; scaleY = basePressSc * 0.94f
                            animate().scaleX(basePressSc).scaleY(basePressSc).setDuration(360L).setInterpolator(OvershootInterpolator(1.9f)).start()
                            onTap(cur)
                        } else {
                            // Vertical scroll intercepted this card — restore stack/3D transforms directly without running a conflicting 440ms animator!
                            onPressCancelled()
                        }
                    }
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        private fun snapBackRubbery() {
            animate().cancel()
            animate()
                .translationX(0f)
                .rotationY(0f)
                .rotation(0f)
                .scaleX(basePressSc)
                .scaleY(basePressSc)
                .alpha(basePressAlpha)
                .setDuration(420L)
                .setInterpolator(OvershootInterpolator(1.65f))
                .setUpdateListener { invalidate() }
                .withEndAction { onPressCancelled() }
                .start()
        }

        private fun dismissWithSpring3D(cur: LockNotification, dir: Float, vx: Float) {
            isDismissing = true
            onHaptic("pop")
            onDismiss(this, cur, dir, vx)
        }

        private val locBuf = IntArray(2)
        private val rootLocBuf = IntArray(2)

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return

            // Exact same crisp Liquid Glass refraction + sharp directional white Fresnel inner highlight as Flashlight/Camera buttons
            val rootShell = getRootShell()
            getLocationInWindow(locBuf)
            val ox: Float
            val oy: Float
            if (rootShell != null) {
                rootShell.getLocationInWindow(rootLocBuf)
                ox = (locBuf[0] - rootLocBuf[0]).toFloat()
                oy = (locBuf[1] - rootLocBuf[1]).toFloat()
            } else {
                ox = locBuf[0].toFloat()
                oy = locBuf[1].toFloat()
            }

            glassHelper.draw(this, canvas, glassBg, ox, oy)
        }
    }
}
