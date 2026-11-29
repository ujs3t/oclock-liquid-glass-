package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

@SuppressLint("ClickableViewAccessibility")
class NotificationShadeOverlayView(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor,
    private val hub: NotificationHub
) : FrameLayout(context) {

    var onProgressChanged: (Float) -> Unit = {}
    var onClosed: () -> Unit = {}
    var onDismissNotification: (String) -> Unit = {}
    var onClearAll: () -> Unit = {}
    var onCardTapped: (LockNotification) -> Unit = {}
    var onRequestAccess: () -> Unit = {}
    var onHaptic: (String) -> Unit = {}

    private val dens = resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())
    private var safeTopPx = 0
    private var safeBottomPx = 0
    private var palette = ControlCenterTheme.fromBitmap(null)
    private var glassBgColor = Color.argb(46, 255, 255, 255)
    private var cardInkColor = Color.WHITE
    private var cardDimColor = Color.argb(206, 255, 255, 255)

    // Spring state (0 = closed, 1 = open, up to 1.08 rubber overshoot)
    var progress = 0f
        private set
    private var progVel = 0f
    private var targetProg = 0f
    private var springRunning = false
    private var lastFrameNs = 0L
    private var isInteractiveDragging = false
    private var isClosingMotion = false
    private var pendingCloseAction: (() -> Unit)? = null
    private var openLayoutRefreshArmed = false

    val isOpen: Boolean
        get() = visibility == VISIBLE && (targetProg > 0.5f || progress > 0.02f)

    // Backdrop paints
    private val wallMatrix = Matrix()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Shade UI hierarchy
    private val contentRoot: FrameLayout
    private val shadeScroll: RubberyShadeScrollView
    private val scrollBody: LinearLayout
    private val topHeaderCol: LinearLayout
    private val shadeTimeTv: TextView
    private val shadeDateTv: TextView
    private val titleBarRow: LinearLayout
    private val titleLabelTv: TextView
    private val clearAllBtn: ShadeGlassClearButton
    private val accessPill: ShadeGlassAccessPill
    private val cardList: LinearLayout
    private val emptyCard: ShadeEmptyGlassCard
    private val bottomHandleWrap: FrameLayout
    private val bottomHandlePill: View

    // Card tracking & staggered gap-collapse physics
    private val cardViews = ArrayList<ShadeNotificationCard>()
    private var currentItems: List<LockNotification> = emptyList()
    private var gapSpringRunning = false
    private var lastGapFrameNs = 0L
    private var clearingCascade = false

    // Dismiss touch tracking
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var dismissPtrId = MotionEvent.INVALID_POINTER_ID
    private var dismissDownX = 0f
    private var dismissDownY = 0f
    private var dismissStartY = 0f
    private var dismissingUp = false
    private var dismissVt: VelocityTracker? = null

    private val openSpringCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!springRunning) return
            val dt = if (lastFrameNs == 0L) 0.016f
            else ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            lastFrameNs = frameTimeNanos

            val opening = targetProg > 0.5f
            val omega = if (opening) 14.4f else 18.8f
            val zeta = if (opening) 0.68f else 0.94f
            val f = (targetProg - progress) * (omega * omega) - progVel * (2f * zeta * omega)
            progVel += f * dt
            progress = (progress + progVel * dt).coerceIn(0f, 1.08f)

            applyOpenProgressVisuals()

            val settled = abs(targetProg - progress) < 0.0025f && abs(progVel) < 0.015f
            if (settled) {
                progress = targetProg
                progVel = 0f
                springRunning = false
                lastFrameNs = 0L
                applyOpenProgressVisuals()
                if (targetProg <= 0.005f) {
                    finishCloseCleanup()
                } else {
                    refreshGlass()
                }
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private val gapSpringCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!gapSpringRunning) return
            val dt = if (lastGapFrameNs == 0L) 0.016f
            else ((frameTimeNanos - lastGapFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            lastGapFrameNs = frameTimeNanos

            val omega = 15.8f
            val zeta = 0.72f
            var anyMoving = false
            for (c in cardViews) {
                if (abs(c.gapSpringY) > 0.35f || abs(c.gapVelY) > 1.5f) {
                    val f = -c.gapSpringY * (omega * omega) - c.gapVelY * (2f * zeta * omega)
                    c.gapVelY += f * dt
                    c.gapSpringY += c.gapVelY * dt
                    if (abs(c.gapSpringY) <= 0.35f && abs(c.gapVelY) <= 1.5f) {
                        c.gapSpringY = 0f
                        c.gapVelY = 0f
                    } else {
                        anyMoving = true
                    }
                    c.applyGapTransform()
                }
            }
            if (anyMoving) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                gapSpringRunning = false
                lastGapFrameNs = 0L
            }
        }
    }

    init {
        visibility = GONE
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        isClickable = true
        isFocusable = true

        contentRoot = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        shadeScroll = RubberyShadeScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
            isFillViewport = true
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        scrollBody = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding((14f * dens).roundToInt(), 0, (14f * dens).roundToInt(), 0)
        }

        // iPhone Cover Sheet top time & date header
        topHeaderCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (18f * dens).roundToInt()
            }
        }
        shadeDateTv = TextView(context).apply {
            setTextColor(Color.argb(228, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setShadowLayer(4f * dens, 0f, 1f * dens, Color.argb(115, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (2f * dens).roundToInt()
            }
        }
        shadeTimeTv = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 58f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            gravity = Gravity.CENTER
            setShadowLayer(8f * dens, 0f, 2f * dens, Color.argb(110, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        topHeaderCol.addView(shadeDateTv)
        topHeaderCol.addView(shadeTimeTv)
        scrollBody.addView(topHeaderCol)

        // Notification Center title bar + Clear All Liquid Glass circle
        titleBarRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (12f * dens).roundToInt()
                leftMargin = (6f * dens).roundToInt()
                rightMargin = (6f * dens).roundToInt()
            }
        }
        titleLabelTv = TextView(context).apply {
            text = "مركز الإشعارات"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(5f * dens, 0f, 1f * dens, Color.argb(120, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        clearAllBtn = ShadeGlassClearButton(context).apply {
            val sz = (34f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            setOnClickListener {
                if (currentItems.isEmpty() || clearingCascade) return@setOnClickListener
                onHaptic("pop")
                runClearCascade()
            }
        }
        titleBarRow.addView(titleLabelTv)
        titleBarRow.addView(clearAllBtn)
        scrollBody.addView(titleBarRow)

        // Optional real-notification permission pill (only shown when listener permission is missing)
        accessPill = ShadeGlassAccessPill(context).apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, (38f * dens).roundToInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12f * dens).roundToInt()
            }
            setOnClickListener {
                onHaptic("pop")
                onRequestAccess()
            }
        }
        scrollBody.addView(accessPill)

        cardList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        scrollBody.addView(cardList)

        emptyCard = ShadeEmptyGlassCard(context).apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (20f * dens).roundToInt()
            }
            visibility = GONE
        }
        scrollBody.addView(emptyCard)

        // Tapping empty scroll space below notifications gently closes the shade like iOS
        scrollBody.setOnClickListener {
            if (!isInteractiveDragging) {
                onHaptic("tick")
                closeAnimated()
            }
        }

        shadeScroll.addView(scrollBody, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentRoot.addView(shadeScroll)

        // Bottom rubber handle cue for swipe-up dismiss
        bottomHandleWrap = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (34f * dens).roundToInt(), Gravity.BOTTOM)
        }
        bottomHandlePill = View(context).apply {
            layoutParams = LayoutParams((114f * dens).roundToInt(), (4.5f * dens).roundToInt(), Gravity.CENTER)
            background = GradientDrawable().apply {
                setColor(Color.argb(176, 255, 255, 255))
                cornerRadius = 999f
            }
        }
        bottomHandleWrap.addView(bottomHandlePill)
        bottomHandleWrap.setOnClickListener {
            onHaptic("tick")
            closeAnimated()
        }
        contentRoot.addView(bottomHandleWrap)
        addView(contentRoot)

        refreshClockNow()
        refreshAccessBadge()
    }

    fun applySafeInsets(topPx: Int, bottomPx: Int) {
        safeTopPx = topPx
        safeBottomPx = bottomPx
        updateLayoutMargins()
    }

    fun applyWallpaperPalette(bmp: Bitmap?) {
        palette = ControlCenterTheme.fromBitmap(bmp)
        refreshGlass()
    }

    fun applyTheme(ink: Int, dim: Int, gBg: Int) {
        cardInkColor = ink
        cardDimColor = dim
        glassBgColor = gBg
        val lightWall = ink != Color.WHITE
        val hdrShadow = if (lightWall) Color.TRANSPARENT else Color.argb(120, 0, 0, 0)
        shadeTimeTv.setTextColor(ink)
        shadeTimeTv.setShadowLayer(8f * dens, 0f, 2f * dens, hdrShadow)
        shadeDateTv.setTextColor(Color.argb(228, Color.red(ink), Color.green(ink), Color.blue(ink)))
        shadeDateTv.setShadowLayer(4f * dens, 0f, 1f * dens, hdrShadow)
        titleLabelTv.setTextColor(ink)
        titleLabelTv.setShadowLayer(5f * dens, 0f, 1f * dens, hdrShadow)
        (bottomHandlePill.background as? GradientDrawable)?.setColor(
            Color.argb(168, Color.red(ink), Color.green(ink), Color.blue(ink))
        )
        clearAllBtn.applyTheme(ink, gBg)
        accessPill.applyTheme(ink, gBg)
        emptyCard.applyTheme(ink, dim, gBg)
        for (c in cardViews) c.applyTheme(ink, dim, gBg)
        invalidate()
    }

    fun updateClockAndDate(timeStr: String, dateStr: String) {
        shadeTimeTv.text = timeStr
        shadeDateTv.text = dateStr
    }

    private fun refreshClockNow() {
        val now = Date()
        val timeFmt = SimpleDateFormat("HH:mm", Locale.US)
        val dateFmt = SimpleDateFormat("EEEE، d MMMM", Locale("ar"))
        shadeTimeTv.text = timeFmt.format(now)
        shadeDateTv.text = dateFmt.format(now)
    }

    fun refreshAccessBadge() {
        val hasAccess = hub.hasNotificationAccess()
        accessPill.visibility = if (hasAccess) GONE else VISIBLE
        accessPill.invalidate()
    }

    fun refreshGlass() {
        clearAllBtn.invalidate()
        if (accessPill.visibility == VISIBLE) accessPill.invalidate()
        if (emptyCard.visibility == VISIBLE) emptyCard.invalidate()
        for (c in cardViews) c.invalidate()
        invalidate()
    }

    fun setNotifications(items: List<LockNotification>, added: LockNotification? = null, removedId: String? = null) {
        currentItems = ArrayList(items)
        refreshAccessBadge()

        if (removedId != null && cardViews.any { it.item?.id == removedId }) {
            val targetIdx = cardViews.indexOfFirst { it.item?.id == removedId }
            if (targetIdx >= 0) {
                val targetCard = cardViews.removeAt(targetIdx)
                val collapsedGap = targetCard.cardHeightEstimate() + 10f * dens
                cardList.removeView(targetCard)
                for (i in targetIdx until cardViews.size) {
                    val follower = cardViews[i]
                    follower.gapSpringY += collapsedGap * (1f + (i - targetIdx) * 0.08f)
                    follower.applyGapTransform()
                }
                startGapSpring()
                updateEmptyAndClearVisibility()
                return
            }
        }

        cardList.removeAllViews()
        cardViews.clear()
        for ((idx, item) in items.withIndex()) {
            val card = ShadeNotificationCard(context).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (10f * dens).roundToInt()
                }
            }
            card.bind(item, hub)
            card.applyTheme(cardInkColor, cardDimColor, glassBgColor)
            cardList.addView(card)
            cardViews.add(card)
            if (added != null && idx == 0 && item.id == added.id && visibility == VISIBLE) {
                card.playArrivePop()
            }
        }
        updateEmptyAndClearVisibility()
        if (visibility == VISIBLE) {
            post { refreshGlass() }
        }
    }

    private fun updateEmptyAndClearVisibility() {
        val empty = currentItems.isEmpty()
        clearAllBtn.visibility = if (empty) GONE else VISIBLE
        emptyCard.visibility = if (empty) VISIBLE else GONE
    }

    private fun updateLayoutMargins() {
        val topPad = safeTopPx + (26f * dens).roundToInt()
        val botPad = safeBottomPx + (46f * dens).roundToInt()
        scrollBody.setPadding((14f * dens).roundToInt(), topPad, (14f * dens).roundToInt(), botPad)
        (bottomHandleWrap.layoutParams as LayoutParams).bottomMargin = safeBottomPx + (6f * dens).roundToInt()
        bottomHandleWrap.requestLayout()
    }

    // ──────────────── Open / Close / Interactive Pull ────────────────
    fun setInteractiveProgress(rawP: Float) {
        val effP = if (rawP <= 1f) rawP.coerceIn(0f, 1f) else (1f + (rawP - 1f) * 0.22f).coerceIn(1f, 1.08f)
        if (visibility != VISIBLE && effP > 0.001f) {
            prepareOpenSession()
        }
        if (springRunning) {
            springRunning = false
            Choreographer.getInstance().removeFrameCallback(openSpringCallback)
        }
        isInteractiveDragging = true
        isClosingMotion = false
        progress = effP
        targetProg = effP
        applyOpenProgressVisuals()
    }

    fun settleInteractive(vyPxPerSec: Float, draggedDownPx: Float = 0f) {
        isInteractiveDragging = false
        val shouldOpen = when {
            vyPxPerSec > 180f * dens -> true
            vyPxPerSec < -220f * dens -> false
            else -> progress >= 0.22f || draggedDownPx >= 46f * dens
        }
        if (shouldOpen) openAnimated(vyPxPerSec) else closeAnimated(vyPxPerSec)
    }

    fun openAnimated(vyPxPerSec: Float = 0f) {
        if (visibility != VISIBLE) prepareOpenSession()
        isClosingMotion = false
        targetProg = 1f
        progVel = max(progVel, (vyPxPerSec / (980f * dens)).coerceIn(0f, 2.0f))
        startOpenSpring()
    }

    fun closeAnimated(vyPxPerSec: Float = 0f, onDone: (() -> Unit)? = null) {
        if (visibility != VISIBLE) {
            onDone?.invoke()
            return
        }
        isClosingMotion = true
        targetProg = 0f
        if (vyPxPerSec < -100f * dens) {
            progVel = min(progVel, (vyPxPerSec / (860f * dens)).coerceIn(-2.8f, 0f))
        }
        pendingCloseAction = onDone
        startOpenSpring()
    }

    fun closeImmediate() {
        springRunning = false
        Choreographer.getInstance().removeFrameCallback(openSpringCallback)
        progress = 0f
        targetProg = 0f
        progVel = 0f
        finishCloseCleanup()
    }

    fun handleBackPressed(): Boolean {
        if (visibility != VISIBLE) return false
        closeAnimated()
        return true
    }

    private fun prepareOpenSession() {
        visibility = VISIBLE
        clearingCascade = false
        refreshClockNow()
        refreshAccessBadge()
        updateLayoutMargins()
        shadeScroll.scrollY = 0
        refreshGlass()
        if (!openLayoutRefreshArmed) {
            openLayoutRefreshArmed = true
            shadeScroll.addOnLayoutChangeListener(object : OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View, left: Int, top: Int, right: Int, bottom: Int,
                    oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
                ) {
                    shadeScroll.removeOnLayoutChangeListener(this)
                    openLayoutRefreshArmed = false
                    if (visibility == VISIBLE) refreshGlass()
                }
            })
        }
        post { if (visibility == VISIBLE) refreshGlass() }
    }

    private fun finishCloseCleanup() {
        isClosingMotion = false
        clearingCascade = false
        shadeScroll.scrollY = 0
        visibility = GONE
        onProgressChanged(0f)
        onClosed()
        val act = pendingCloseAction
        pendingCloseAction = null
        act?.invoke()
    }

    private fun startOpenSpring() {
        if (!springRunning) {
            springRunning = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(openSpringCallback)
        }
    }

    private fun startGapSpring() {
        if (!gapSpringRunning) {
            gapSpringRunning = true
            lastGapFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(gapSpringCallback)
        }
    }

    private fun applyOpenProgressVisuals() {
        val raw = progress
        val clamped = raw.coerceIn(0f, 1f)
        val overshoot = max(0f, raw - 1f)

        // Header glides down smoothly with breezy elastic overshoot
        val headT = if (isClosingMotion) clamped else (clamped / 0.72f).coerceIn(0f, 1f)
        val headEase = headT * headT * (3f - 2f * headT)
        topHeaderCol.translationY = -(1f - headEase) * 44f * dens + overshoot * 14f * dens
        topHeaderCol.scaleX = 0.92f + 0.08f * headEase - overshoot * 0.02f
        topHeaderCol.scaleY = 0.92f + 0.08f * headEase + overshoot * 0.03f
        topHeaderCol.alpha = (headT / 0.42f).coerceIn(0f, 1f)

        val rowT = if (isClosingMotion) clamped else ((raw - 0.04f) / 0.78f).coerceIn(0f, 1.08f)
        val rowClamped = rowT.coerceIn(0f, 1f)
        val rowEase = rowClamped * rowClamped * (3f - 2f * rowClamped)
        val rowOver = max(0f, rowT - 1f)
        titleBarRow.translationY = -(1f - rowEase) * 32f * dens + rowOver * 10f * dens
        titleBarRow.alpha = (rowClamped / 0.4f).coerceIn(0f, 1f)
        clearAllBtn.invalidate()

        if (accessPill.visibility == VISIBLE) {
            accessPill.translationY = -(1f - rowEase) * 28f * dens + rowOver * 11f * dens
            accessPill.scaleX = 0.92f + 0.08f * rowEase
            accessPill.scaleY = 0.92f + 0.08f * rowEase + rowOver * 0.03f
            accessPill.alpha = (rowClamped / 0.45f).coerceIn(0f, 1f)
            accessPill.invalidate()
        }

        if (emptyCard.visibility == VISIBLE) {
            emptyCard.translationY = -(1f - rowEase) * 34f * dens + rowOver * 14f * dens
            emptyCard.scaleX = 0.90f + 0.10f * rowEase - rowOver * 0.02f
            emptyCard.scaleY = 0.90f + 0.10f * rowEase + rowOver * 0.03f
            emptyCard.alpha = (rowClamped / 0.4f).coerceIn(0f, 1f)
            emptyCard.invalidate()
        }

        for ((idx, card) in cardViews.withIndex()) {
            card.applyOpenCascade(raw, idx, isClosingMotion)
        }

        bottomHandleWrap.alpha = ((clamped - 0.2f) / 0.8f).coerceIn(0f, 1f)
        bottomHandleWrap.translationY = (1f - clamped) * 18f * dens - overshoot * 5f * dens

        onProgressChanged(clamped)
        invalidate()
    }

    private fun runClearCascade() {
        if (clearingCascade || cardViews.isEmpty()) return
        clearingCascade = true
        clearAllBtn.animate().scaleX(0.84f).scaleY(0.84f).setDuration(90L).withEndAction {
            clearAllBtn.animate().scaleX(1f).scaleY(1f).setDuration(300L)
                .setInterpolator(OvershootInterpolator(2.0f)).start()
        }.start()

        val snapshot = ArrayList(cardViews)
        val total = snapshot.size
        for ((i, card) in snapshot.withIndex()) {
            val delay = (i * 42L).coerceAtMost(210L)
            card.animate().cancel()
            card.animate()
                .translationX(width.coerceAtLeast(360) * 0.72f)
                .alpha(0f)
                .scaleX(0.88f)
                .scaleY(0.88f)
                .setStartDelay(delay)
                .setDuration(240L)
                .setUpdateListener { card.invalidate() }
                .withEndAction {
                    if (i == total - 1) {
                        clearingCascade = false
                        onClearAll()
                    }
                }
                .start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (progress <= 0.004f || width <= 0 || height <= 0) return
        val clamped = progress.coerceIn(0f, 1f)
        val ease = clamped * clamped * (3f - 2f * clamped)

        val blurBmp = backdrop.blurredBitmap
        if (blurBmp != null && !blurBmp.isRecycled) {
            val bw = max(1f, blurBmp.width.toFloat())
            val bh = max(1f, blurBmp.height.toFloat())
            val sc = max(width / bw, height / bh)
            wallMatrix.reset()
            wallMatrix.setScale(sc, sc)
            wallMatrix.postTranslate((width - bw * sc) * 0.5f, (height - bh * sc) * 0.5f)
            bgPaint.alpha = (ease * 246f).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(blurBmp, wallMatrix, bgPaint)
            bgPaint.alpha = 255
        }

        val scrimA = (ease * (if (palette.isLightWall) 118f else 104f)).roundToInt().coerceIn(0, 175)
        scrimPaint.color = Color.argb(
            scrimA,
            Color.red(palette.scrimColor),
            Color.green(palette.scrimColor),
            Color.blue(palette.scrimColor)
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (visibility != VISIBLE) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dismissPtrId = ev.getPointerId(0)
                dismissDownX = ev.rawX
                dismissDownY = ev.rawY
                dismissStartY = ev.rawY
                dismissingUp = false
                dismissVt?.recycle()
                dismissVt = VelocityTracker.obtain().also {
                    val copy = MotionEvent.obtain(ev)
                    copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                    it.addMovement(copy)
                    copy.recycle()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(dismissPtrId)
                if (idx < 0) return false
                val copy = MotionEvent.obtain(ev)
                copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                dismissVt?.addMovement(copy)
                copy.recycle()
                val curY = ptrRawY(ev, idx)
                val curX = ptrRawX(ev, idx)
                val dy = curY - dismissDownY
                val dx = curX - dismissDownX
                val maxScroll = max(0, scrollBody.height - shadeScroll.height)
                val atBottom = maxScroll == 0 || shadeScroll.scrollY >= maxScroll - 2
                val nearBottomHandle = ev.y >= height - safeBottomPx - 86f * dens
                if ((atBottom || nearBottomHandle) && -dy > touchSlop * 1.4f && -dy > abs(dx) * 1.25f) {
                    dismissingUp = true
                    dismissStartY = curY
                    isInteractiveDragging = true
                    isClosingMotion = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dismissVt?.recycle()
                dismissVt = null
                dismissPtrId = MotionEvent.INVALID_POINTER_ID
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (visibility != VISIBLE) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dismissPtrId = ev.getPointerId(0)
                dismissDownX = ev.rawX
                dismissDownY = ev.rawY
                dismissStartY = ev.rawY
                dismissingUp = false
                dismissVt?.recycle()
                dismissVt = VelocityTracker.obtain().also {
                    val copy = MotionEvent.obtain(ev)
                    copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                    it.addMovement(copy)
                    copy.recycle()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(dismissPtrId)
                if (idx < 0) return true
                val copy = MotionEvent.obtain(ev)
                copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                dismissVt?.addMovement(copy)
                copy.recycle()
                val curY = ptrRawY(ev, idx)
                val curX = ptrRawX(ev, idx)
                val dy = curY - dismissDownY
                val dx = curX - dismissDownX
                if (!dismissingUp && -dy > touchSlop && -dy > abs(dx) * 1.15f) {
                    dismissingUp = true
                    dismissStartY = curY
                    isInteractiveDragging = true
                    isClosingMotion = true
                }
                if (dismissingUp) {
                    val upPx = max(0f, dismissStartY - curY)
                    val p = (1f - upPx / (320f * dens)).coerceIn(0f, 1f)
                    progress = p
                    targetProg = p
                    applyOpenProgressVisuals()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dismissVt?.computeCurrentVelocity(1000)
                val vy = dismissVt?.yVelocity ?: 0f
                dismissVt?.recycle()
                dismissVt = null
                dismissPtrId = MotionEvent.INVALID_POINTER_ID
                if (dismissingUp) {
                    dismissingUp = false
                    isInteractiveDragging = false
                    val shouldClose = vy < -220f * dens || progress < 0.72f
                    if (shouldClose) closeAnimated(vy) else openAnimated(vy)
                } else if (ev.actionMasked == MotionEvent.ACTION_UP &&
                    hypot(ev.rawX - dismissDownX, ev.rawY - dismissDownY) < touchSlop * 1.3f
                ) {
                    onHaptic("tick")
                    closeAnimated()
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun ptrRawX(ev: MotionEvent, index: Int): Float = ev.rawX + (ev.getX(index) - ev.x)
    private fun ptrRawY(ev: MotionEvent, index: Int): Float = ev.rawY + (ev.getY(index) - ev.y)

    // ─────────────── Rubbery Vertical ScrollView ───────────────
    private inner class RubberyShadeScrollView(context: Context) : ScrollView(context) {
        private var activePtr = MotionEvent.INVALID_POINTER_ID
        private var downX = 0f
        private var downY = 0f
        private var lastY = 0f
        private var rubberY = 0f
        private var rubberVel = 0f
        private var rubberRunning = false
        private var lastNs = 0L
        private var pullingDismiss = false
        private var vt: VelocityTracker? = null

        private val rubberSpring = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!rubberRunning) return
                val dt = if (lastNs == 0L) 0.016f
                else ((frameTimeNanos - lastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
                lastNs = frameTimeNanos
                val omega = 13.4f
                val zeta = 0.62f
                val f = -rubberY * (omega * omega) - rubberVel * (2f * zeta * omega)
                rubberVel += f * dt
                rubberY += rubberVel * dt
                applyRubber()
                if (abs(rubberY) < 0.4f && abs(rubberVel) < 2f) {
                    rubberY = 0f
                    rubberVel = 0f
                    rubberRunning = false
                    lastNs = 0L
                    applyRubber()
                } else {
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }

        private fun applyRubber() {
            scrollBody.translationY = rubberY
            scrollBody.scaleY = (1f + abs(rubberY) / (3000f * dens)).coerceIn(1f, 1.032f)
            scrollBody.scaleX = (1f - abs(rubberY) / (7600f * dens)).coerceIn(0.978f, 1f)
            refreshGlass()
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            refreshGlass()
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePtr = ev.getPointerId(0)
                    downX = ev.rawX
                    downY = ev.rawY
                    lastY = ev.rawY
                    pullingDismiss = false
                    rubberRunning = false
                    Choreographer.getInstance().removeFrameCallback(rubberSpring)
                    vt?.recycle()
                    vt = VelocityTracker.obtain().also {
                        val copy = MotionEvent.obtain(ev)
                        copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                        it.addMovement(copy)
                        copy.recycle()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(activePtr)
                    if (idx < 0) return super.onTouchEvent(ev)
                    val copy = MotionEvent.obtain(ev)
                    copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                    vt?.addMovement(copy)
                    copy.recycle()

                    val curY = ptrRawY(ev, idx)
                    val curX = ptrRawX(ev, idx)
                    val dyStep = curY - lastY
                    lastY = curY

                    val maxScroll = max(0, scrollBody.height - height)
                    val atTop = scrollY <= 0
                    val atBot = maxScroll == 0 || scrollY >= maxScroll - 2
                    val totalDy = curY - downY
                    val totalDx = curX - downX

                    if (!pullingDismiss && atBot && -totalDy > touchSlop * 1.4f && -totalDy > abs(totalDx) * 1.25f) {
                        pullingDismiss = true
                        isInteractiveDragging = true
                        isClosingMotion = true
                    }
                    if (pullingDismiss) {
                        val upPx = max(0f, downY - curY)
                        val p = (1f - upPx / (320f * dens)).coerceIn(0f, 1f)
                        progress = p
                        targetProg = p
                        applyOpenProgressVisuals()
                        return true
                    }
                    if ((atTop && dyStep > 0f && totalDy > 0f) || (atBot && dyStep < 0f && totalDy < 0f)) {
                        val rawPull = rubberY + dyStep * 0.48f
                        val cap = 72f * dens
                        rubberY = sign(rawPull) * cap * (1f - exp(-abs(rawPull) / cap))
                        applyRubber()
                        return true
                    } else if (abs(rubberY) > 0.5f) {
                        rubberY = (rubberY + dyStep * 0.65f).let { if (sign(it) != sign(rubberY)) 0f else it }
                        applyRubber()
                        if (abs(rubberY) > 0.5f) return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    activePtr = MotionEvent.INVALID_POINTER_ID

                    if (pullingDismiss) {
                        pullingDismiss = false
                        isInteractiveDragging = false
                        val shouldClose = vy < -220f * dens || progress < 0.72f
                        if (shouldClose) closeAnimated(vy) else openAnimated(vy)
                        return true
                    }
                    if (abs(rubberY) > 0.5f) {
                        rubberVel = vy * 0.25f
                        if (!rubberRunning) {
                            rubberRunning = true
                            lastNs = 0L
                            Choreographer.getInstance().postFrameCallback(rubberSpring)
                        }
                    }
                }
            }
            return super.onTouchEvent(ev)
        }
    }

    // ─────────────── Liquid Glass Clear All Circle Button ───────────────
    private inner class ShadeGlassClearButton(context: Context) : View(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 18f,
            bezelDp = 18f,
            thickDp = 14f,
            ior = 1.48f,
            shadowInt = 0f,
            innerShadow = 0f,
            useBlurredBackdrop = true,
            crystalGlassMode = false,
            clockInnerOp = 1f,
            clockInnerThick = 0.3f,
            clockInnerAngleDeg = 76f,
            clockInnerFade = 1f,
            clockInnerColor = Color.WHITE
        )
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 2.0f * dens
        }
        private var uiInk = Color.WHITE
        private var gBg = glassBgColor
        private val tmpLoc = IntArray(2)
        private val hostLoc = IntArray(2)

        fun applyTheme(ink: Int, glassBg: Int) {
            uiInk = ink
            gBg = glassBg
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            getLocationInWindow(tmpLoc)
            this@NotificationShadeOverlayView.getLocationInWindow(hostLoc)
            val ox = (tmpLoc[0] - hostLoc[0]).toFloat()
            val oy = (tmpLoc[1] - hostLoc[1]).toFloat()
            glass.drawRect(this, canvas, gBg, 0f, 0f, w, h, min(w, h) * 0.5f, ox, oy)
            p.color = uiInk
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = 4.6f * dens
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, p)
            canvas.drawLine(cx + r, cy - r, cx - r, cy + r, p)
        }
    }

    // ─────────────── Liquid Glass Notification Listener Permission Pill ───────────────
    private inner class ShadeGlassAccessPill(context: Context) : FrameLayout(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 20f,
            bezelDp = 16f,
            thickDp = 13f,
            ior = 1.48f,
            shadowInt = 0f,
            innerShadow = 0f,
            useBlurredBackdrop = true,
            crystalGlassMode = false,
            clockInnerOp = 1f,
            clockInnerThick = 0.3f,
            clockInnerAngleDeg = 76f,
            clockInnerFade = 1f,
            clockInnerColor = Color.WHITE
        )
        private val labelTv: TextView
        private var gBg = glassBgColor
        private val tmpLoc = IntArray(2)
        private val hostLoc = IntArray(2)

        init {
            setWillNotDraw(false)
            labelTv = TextView(context).apply {
                text = "تفعيل إشعارات الهاتف الحقيقية"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((16f * dens).roundToInt(), 0, (16f * dens).roundToInt(), 0)
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
            }
            addView(labelTv)
        }

        fun applyTheme(ink: Int, glassBg: Int) {
            gBg = glassBg
            labelTv.setTextColor(ink)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            getLocationInWindow(tmpLoc)
            this@NotificationShadeOverlayView.getLocationInWindow(hostLoc)
            val ox = (tmpLoc[0] - hostLoc[0]).toFloat()
            val oy = (tmpLoc[1] - hostLoc[1]).toFloat()
            glass.drawRect(this, canvas, gBg, 0f, 0f, w, h, h * 0.5f, ox, oy)
        }
    }

    // ─────────────── Liquid Glass Empty State Card ───────────────
    private inner class ShadeEmptyGlassCard(context: Context) : FrameLayout(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 24f,
            bezelDp = 20f,
            thickDp = 15.5f,
            ior = 1.48f,
            shadowInt = 0f,
            innerShadow = 0f,
            useBlurredBackdrop = true,
            crystalGlassMode = false,
            clockInnerOp = 1f,
            clockInnerThick = 0.3f,
            clockInnerAngleDeg = 76f,
            clockInnerFade = 1f,
            clockInnerColor = Color.WHITE
        )
        private val labelTv: TextView
        private var gBg = glassBgColor
        private val tmpLoc = IntArray(2)
        private val hostLoc = IntArray(2)

        init {
            setWillNotDraw(false)
            labelTv = TextView(context).apply {
                text = "لا توجد إشعارات حالياً"
                setTextColor(Color.argb(215, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((20f * dens).roundToInt(), (22f * dens).roundToInt(), (20f * dens).roundToInt(), (22f * dens).roundToInt())
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
            addView(labelTv)
        }

        fun applyTheme(ink: Int, dim: Int, glassBg: Int) {
            gBg = glassBg
            labelTv.setTextColor(dim)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            getLocationInWindow(tmpLoc)
            this@NotificationShadeOverlayView.getLocationInWindow(hostLoc)
            val ox = (tmpLoc[0] - hostLoc[0]).toFloat()
            val oy = (tmpLoc[1] - hostLoc[1]).toFloat()
            glass.drawRect(this, canvas, gBg, 0f, 0f, w, h, 24f * dens, ox, oy)
        }
    }

    // ─────────────── Liquid Glass Notification Card (Swipe + Rubbery Cascade) ───────────────
    private inner class ShadeNotificationCard(context: Context) : FrameLayout(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 24f,
            bezelDp = 20f,
            thickDp = 15.5f,
            ior = 1.48f,
            shadowInt = 0f,
            innerShadow = 0f,
            useBlurredBackdrop = true,
            crystalGlassMode = false,
            clockInnerOp = 1f,
            clockInnerThick = 0.3f,
            clockInnerAngleDeg = 76f,
            clockInnerFade = 1f,
            clockInnerColor = Color.WHITE
        )

        var item: LockNotification? = null
            private set
        private var uiInk = Color.WHITE
        private var uiDim = Color.argb(206, 255, 255, 255)
        private var glassBg = glassBgColor

        private val iconView: ImageView
        private val countBadge: TextView
        private val titleText: TextView
        private val bodyText: TextView
        private val timeText: TextView

        var gapSpringY = 0f
        var gapVelY = 0f
        private var cascadeTransY = 0f
        private var swipeOffsetX = 0f
        private var expanded = false

        private var cardPtrId = MotionEvent.INVALID_POINTER_ID
        private var cardDownX = 0f
        private var cardDownY = 0f
        private var cardSwiping = false
        private var isDismissing = false
        private var cardVt: VelocityTracker? = null
        private val tmpLoc = IntArray(2)
        private val hostLoc = IntArray(2)

        init {
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
            cameraDistance = 12000f * dens

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = LAYOUT_DIRECTION_LTR
                setPadding((14f * dens).roundToInt(), (12f * dens).roundToInt(), (14f * dens).roundToInt(), (12f * dens).roundToInt())
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }

            val iconBox = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams((44f * dens).roundToInt(), (44f * dens).roundToInt()).apply {
                    marginEnd = (12f * dens).roundToInt()
                }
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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(4.5f * dens, 0f, 1f * dens, Color.argb(122, 0, 0, 0))
            }
            bodyText = TextView(context).apply {
                setTextColor(uiDim)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(4f * dens, 0f, 0.9f * dens, Color.argb(114, 0, 0, 0))
            }
            meta.addView(titleText)
            meta.addView(bodyText)

            timeText = TextView(context).apply {
                setTextColor(Color.argb(190, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setShadowLayer(3.5f * dens, 0f, 0.8f * dens, Color.argb(108, 0, 0, 0))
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
            val tSh = if (ink == Color.WHITE) Color.argb(122, 0, 0, 0) else Color.TRANSPARENT
            val bSh = if (ink == Color.WHITE) Color.argb(114, 0, 0, 0) else Color.TRANSPARENT
            titleText.setShadowLayer(4.5f * dens, 0f, 1f * dens, tSh)
            bodyText.setShadowLayer(4f * dens, 0f, 0.9f * dens, bSh)
            timeText.setShadowLayer(3.5f * dens, 0f, 0.8f * dens, bSh)
            invalidate()
        }

        fun cardHeightEstimate(): Float = if (height > 0) height.toFloat() else (68f * dens)

        fun applyGapTransform() {
            translationY = cascadeTransY + gapSpringY
            invalidate()
        }

        fun applyOpenCascade(rawProgress: Float, index: Int, closing: Boolean) {
            if (isDismissing) return
            if (closing) {
                val clamped = rawProgress.coerceIn(0f, 1f)
                val ease = clamped * clamped * (3f - 2f * clamped)
                cascadeTransY = -(1f - ease) * (42f * dens + index * 5f * dens)
                translationY = cascadeTransY + gapSpringY
                val sc = 0.89f + 0.11f * ease
                scaleX = sc
                scaleY = sc
                alpha = (clamped / 0.50f).coerceIn(0f, 1f)
            } else {
                val delay = (index * 0.022f).coerceIn(0f, 0.18f)
                val localT = ((rawProgress - delay) / (1f - delay * 0.45f)).coerceIn(0f, 1.09f)
                val clamped = localT.coerceIn(0f, 1f)
                val ease = clamped * clamped * (3f - 2f * clamped)
                val over = max(0f, localT - 1f)
                cascadeTransY = -(1f - ease) * (44f * dens + index * 5f * dens) + over * (12f + index * 4f) * dens
                translationY = cascadeTransY + gapSpringY
                val baseSc = 0.87f + 0.13f * ease + over * 0.025f
                scaleX = baseSc * (1f - over * 0.015f)
                scaleY = baseSc * (1f + over * 0.025f)
                alpha = (clamped / 0.36f).coerceIn(0f, 1f)
            }
            invalidate()
        }

        fun playArrivePop() {
            animate().cancel()
            translationY = -26f * dens
            scaleX = 0.86f
            scaleY = 0.86f
            alpha = 0f
            animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(420L)
                .setInterpolator(OvershootInterpolator(1.65f))
                .setUpdateListener { invalidate() }
                .start()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            getLocationInWindow(tmpLoc)
            this@NotificationShadeOverlayView.getLocationInWindow(hostLoc)
            val ox = (tmpLoc[0] - hostLoc[0]).toFloat()
            val oy = (tmpLoc[1] - hostLoc[1]).toFloat()
            glass.drawRect(this, canvas, glassBg, 0f, 0f, w, h, 24f * dens, ox, oy)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (isDismissing) return false
            val cur = item ?: return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cardPtrId = ev.getPointerId(0)
                    cardDownX = ev.rawX
                    cardDownY = ev.rawY
                    swipeOffsetX = 0f
                    cardSwiping = false
                    cardVt?.recycle()
                    cardVt = VelocityTracker.obtain().also {
                        val copy = MotionEvent.obtain(ev)
                        copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                        it.addMovement(copy)
                        copy.recycle()
                    }
                    animate().cancel()
                    animate().scaleX(0.974f).scaleY(0.974f).setDuration(120L).start()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(cardPtrId)
                    if (idx < 0) return false
                    val copy = MotionEvent.obtain(ev)
                    copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                    cardVt?.addMovement(copy)
                    copy.recycle()

                    val dx = ptrRawX(ev, idx) - cardDownX
                    val dy = ptrRawY(ev, idx) - cardDownY
                    if (!cardSwiping && abs(dx) > touchSlop * 1.15f && abs(dx) > abs(dy) * 1.15f) {
                        cardSwiping = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (cardSwiping) {
                        swipeOffsetX = if (cur.isDismissible) dx else dx * 0.25f
                        translationX = swipeOffsetX
                        val norm = (abs(swipeOffsetX) / (width.coerceAtLeast(240) * 0.85f)).coerceIn(0f, 1f)
                        rotationY = (swipeOffsetX / (width.coerceAtLeast(240))) * 7f
                        alpha = 1f - norm * 0.65f
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    cardVt?.computeCurrentVelocity(1000)
                    val vx = cardVt?.xVelocity ?: 0f
                    cardVt?.recycle()
                    cardVt = null
                    cardPtrId = MotionEvent.INVALID_POINTER_ID

                    if (cardSwiping) {
                        cardSwiping = false
                        val thresh = max(92f * dens, width * 0.34f)
                        val shouldDismiss = cur.isDismissible && (abs(swipeOffsetX) > thresh || abs(vx) > 760f * dens)
                        if (shouldDismiss && ev.actionMasked == MotionEvent.ACTION_UP) {
                            isDismissing = true
                            onHaptic("pop")
                            val dir = if (abs(vx) > 200f) sign(vx) else sign(swipeOffsetX).let { if (it == 0f) 1f else it }
                            val targetX = dir * max(width.toFloat(), 400f * dens) * 1.15f
                            animate()
                                .translationX(targetX)
                                .rotationY(dir * 12f)
                                .alpha(0f)
                                .scaleX(0.92f)
                                .scaleY(0.92f)
                                .setDuration(210L)
                                .setUpdateListener { invalidate() }
                                .withEndAction { onDismissNotification(cur.id) }
                                .start()
                        } else {
                            animate()
                                .translationX(0f)
                                .rotationY(0f)
                                .alpha(1f)
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(380L)
                                .setInterpolator(OvershootInterpolator(1.65f))
                                .setUpdateListener { invalidate() }
                                .start()
                        }
                    } else {
                        animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(320L)
                            .setInterpolator(OvershootInterpolator(1.85f))
                            .start()
                        if (ev.actionMasked == MotionEvent.ACTION_UP &&
                            hypot(ev.rawX - cardDownX, ev.rawY - cardDownY) < touchSlop * 1.4f
                        ) {
                            onHaptic("tick")
                            if (cur.isSystem) {
                                onCardTapped(cur)
                            } else {
                                expanded = !expanded
                                bodyText.maxLines = if (expanded) 6 else 2
                                requestLayout()
                                post { refreshGlass() }
                            }
                        }
                    }
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }
    }
}
