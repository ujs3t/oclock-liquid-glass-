package com.oclock.liquidglass

import androidx.core.view.doOnLayout
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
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
    var onMuteApp: (LockNotification) -> Unit = {}
    var onUnmuteAllApps: () -> Unit = {}
    var onCardTapped: (LockNotification) -> Unit = {}
    var onRequestAccess: () -> Unit = {}
    var onHaptic: (String) -> Unit = {}

    private val baseDens = resources.displayMetrics.density
    /** v1.9.91: portrait base, shrunk in landscape so the sheet stays proportional. */
    private val dens: Float
        get() = baseDens * OverlayBackdropPolicy.densityScale(
            width,
            height,
            baseDens,
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        )
    private var safeTopPx = 0
    private var safeBottomPx = 0
    private var palette = ControlCenterTheme.fromBitmap(null)
    private var glassBgColor = Color.argb(46, 255, 255, 255)
    private var cardInkColor = Color.WHITE
    private var cardDimColor = Color.argb(206, 255, 255, 255)

    // Spring state (0 = closed, 1 = open, up to 1.11 rubber overshoot)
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
    private var modalRecedeFrac = 0f
    private var modalOnlyMode = false
    private var hardwareCardsActive = false
    private var cachedHasAccess = true
    private var liveAppBackdrop = false
    private var lastMutedCount = -1
    private var lastTimeStr = ""
    private var lastAmPmStr = ""
    private var lastDateStr = ""
    private var appliedPadTop = -1
    private var appliedPadBot = -1
    private var lastGlassScrollY = 0f
    private val useHardwareMotionCache: Boolean
        get() = Build.VERSION.SDK_INT < 33

    val isOpen: Boolean
        get() = visibility == VISIBLE && (modalOnlyMode || targetProg > 0.5f || progress > 0.02f)

    override fun hasOverlappingRendering(): Boolean = false

    // Backdrop paints (rendered once onto cached GPU layer view, faded via View.alpha)
    private val wallMatrix = Matrix()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backdropScrimView: View

    // Shade UI hierarchy
    private val contentRoot: FrameLayout
    private val shadeScroll: RubberyShadeScrollView
    private val scrollBody: LinearLayout
    private val dismissGhostLayer: FrameLayout
    private val topHeaderCol: LinearLayout
    private val timeRow: LinearLayout
    private val shadeTimeTv: TextView
    private val shadeAmPmTv: TextView
    private val shadeDateTv: TextView
    private val titleBarRow: LinearLayout
    private val titleLabelTv: TextView
    private val clearAllBtn: ShadeGlassClearButton
    private val accessPill: ShadeGlassPill
    private val mutedPill: ShadeGlassPill
    private val cardList: LinearLayout
    private val emptyCard: ShadeEmptyGlassCard
    private val bottomHandleWrap: FrameLayout
    private val bottomHandlePill: View
    private val expandedModal: ShadeNotificationActionModal

    // Card tracking & instant zero-delay rubbery gap-collapse physics
    private val cardViews = ArrayList<ShadeNotificationCard>()
    private var layeredCards = HashSet<ShadeNotificationCard>()
    private var nextLayeredCards = HashSet<ShadeNotificationCard>()
    private var currentItems: List<LockNotification> = emptyList()
    private val gapCards = LinkedHashSet<ShadeNotificationCard>()
    private var gapSpringRunning = false
    private var lastGapFrameNs = 0L
    private var clearingCascade = false
    private var pendingEmptyPop = false
    private val iosClearEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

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
            val omega = if (opening) 12.2f else 17.6f
            val zeta = if (opening) 0.50f else 0.90f
            val f = (targetProg - progress) * (omega * omega) - progVel * (2f * zeta * omega)
            progVel += f * dt
            progress = (progress + progVel * dt).coerceIn(0f, 1.15f)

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
                    setCardsHardwareLayer(false)
                    refreshVisibleGlass()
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
            val dtMs = (dt * 1000f).roundToInt().toLong().coerceAtLeast(1L)

            var anyMoving = false
            for (c in gapCards) {
                if (abs(c.gapSpringY) <= 0.25f && abs(c.gapVelY) <= 2f && c.gapDelayMs <= 0L) {
                    if (c.gapSpringY != 0f || c.gapVelY != 0f) {
                        c.gapSpringY = 0f
                        c.gapVelY = 0f
                    }
                    continue
                }
                anyMoving = true
                if (c.gapDelayMs > 0L) {
                    c.gapDelayMs = (c.gapDelayMs - dtMs).coerceAtLeast(0L)
                    continue
                }
                val omega = c.gapOmega
                val zeta = c.gapZeta
                val f = -c.gapSpringY * (omega * omega) - c.gapVelY * (2f * zeta * omega)
                c.gapVelY += f * dt
                c.gapSpringY += c.gapVelY * dt
                if (abs(c.gapSpringY) <= 0.25f && abs(c.gapVelY) <= 2f) {
                    c.gapSpringY = 0f
                    c.gapVelY = 0f
                }
            }
            gapCards.removeAll { abs(it.gapSpringY) <= 0.25f && abs(it.gapVelY) <= 2f && it.gapDelayMs <= 0L }
            updateCardTransforms()
            if (!useHardwareMotionCache) refreshVisibleGlass()
            if (anyMoving) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                gapSpringRunning = false
                lastGapFrameNs = 0L
                setCardsHardwareLayer(false)
                refreshVisibleGlass()
            }
        }
    }

    init {
        visibility = GONE
        setWillNotDraw(true)
        clipChildren = false
        clipToPadding = false
        isClickable = true
        isFocusable = true

        backdropScrimView = object : View(context) {
            override fun hasOverlappingRendering(): Boolean = false
            override fun onDraw(canvas: Canvas) {
                if (width <= 0 || height <= 0) return
                val blurBmp = if (liveAppBackdrop) null else backdrop.blurredBitmap
                if (blurBmp != null && !blurBmp.isRecycled) {
                    val bw = max(1f, blurBmp.width.toFloat())
                    val bh = max(1f, blurBmp.height.toFloat())
                    val sc = max(width / bw, height / bh)
                    wallMatrix.reset()
                    wallMatrix.setScale(sc, sc)
                    wallMatrix.postTranslate((width - bw * sc) * 0.5f, (height - bh * sc) * 0.5f)
                    bgPaint.alpha = 246
                    canvas.drawBitmap(blurBmp, wallMatrix, bgPaint)
                    bgPaint.alpha = 255
                }
                // v1.9.91: over another app the sheet keeps a real layer (window blur is
                // unavailable on most devices, so a 32-alpha tint left the raw app visible).
                val scrimA = OverlayBackdropPolicy.scrimAlpha(
                    liveAppBackdrop,
                    if (palette.isLightWall) 118 else 104,
                    liveAppBlurAvailable
                )
                scrimPaint.color = Color.argb(
                    scrimA,
                    Color.red(palette.scrimColor),
                    Color.green(palette.scrimColor),
                    Color.blue(palette.scrimColor)
                )
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
            }
        }.apply {
            alpha = 0f
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(backdropScrimView)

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

        // iPhone Cover Sheet top time (12-hour format) & date header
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
        timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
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
        shadeAmPmTv = TextView(context).apply {
            setTextColor(Color.argb(215, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(4f * dens, 0f, 1f * dens, Color.argb(105, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = (5f * dens).roundToInt()
                bottomMargin = (10f * dens).roundToInt()
            }
        }
        timeRow.addView(shadeTimeTv)
        timeRow.addView(shadeAmPmTv)
        topHeaderCol.addView(shadeDateTv)
        topHeaderCol.addView(timeRow)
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

        // Optional real-notification permission pill
        accessPill = ShadeGlassPill(context, "تفعيل إشعارات الهاتف الحقيقية").apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, (38f * dens).roundToInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (10f * dens).roundToInt()
            }
            setOnClickListener {
                onHaptic("pop")
                onRequestAccess()
            }
        }
        scrollBody.addView(accessPill)

        // Optional muted-apps restore pill (only visible when at least 1 app is muted)
        mutedPill = ShadeGlassPill(context, "").apply {
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, (36f * dens).roundToInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12f * dens).roundToInt()
            }
            setOnClickListener {
                onHaptic("pop")
                onUnmuteAllApps()
            }
        }
        scrollBody.addView(mutedPill)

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
            if (!isInteractiveDragging && !expandedModal.isOpen) {
                onHaptic("tick")
                closeAnimated()
            }
        }

        shadeScroll.addView(scrollBody, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentRoot.addView(shadeScroll)

        // Floating dismiss ghost layer so swiped cards fly out while cards below collapse immediately at t=0
        dismissGhostLayer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        contentRoot.addView(dismissGhostLayer)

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

        // Long-press Haptic-Touch Liquid Glass notification popup (Mute app / Close)
        expandedModal = ShadeNotificationActionModal(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(expandedModal)

        refreshClockNow()
        refreshAccessBadge()
    }

    fun applySafeInsets(topPx: Int, bottomPx: Int) {
        safeTopPx = topPx
        safeBottomPx = bottomPx
        updateLayoutMargins()
        expandedModal.applySafeInsets(topPx, bottomPx)
        // v1.9.91: rotation changes the responsive dp unit, so the already-built rows have
        // to be re-measured instead of keeping portrait metrics in landscape.
        invalidateResponsiveMetrics()
    }

    /**
     * v1.9.91: re-builds every dp-based child after an orientation change, because the
     * responsive dp unit changes and the reconciled card views keep their old metrics.
     */
    fun invalidateResponsiveMetrics() {
        val items = ArrayList(currentItems)
        for (card in ArrayList(cardViews)) {
            card.animate().cancel()
            card.animate().setUpdateListener(null)
            card.setLayerType(LAYER_TYPE_NONE, null)
            cardList.removeView(card)
        }
        cardViews.clear()
        gapCards.clear()
        layeredCards.clear()
        nextLayeredCards.clear()
        currentItems = emptyList()
        updateLayoutMargins()
        requestLayout()
        invalidate()
        if (items.isNotEmpty()) setNotifications(items)
    }

    fun applyWallpaperPalette(bmp: Bitmap?) {
        palette = ControlCenterTheme.fromBitmap(bmp)
        expandedModal.applyPalette(palette)
        backdropScrimView.invalidate()
        refreshGlass()
    }

    /** True only when the OS actually frosts the pixels behind this window. */
    private var liveAppBlurAvailable = false

    fun setLiveAppBackdrop(enabled: Boolean) {
        if (liveAppBackdrop == enabled) return
        liveAppBackdrop = enabled
        liveAppBlurAvailable = enabled && systemBlurBehindEnabled()
        backdropScrimView.invalidate()
    }

    /** `FLAG_BLUR_BEHIND` is silently ignored on most OEM builds — never trust it blindly. */
    private fun systemBlurBehindEnabled(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            wm?.isCrossWindowBlurEnabled == true
        } catch (_: Throwable) {
            false
        }
    }

    fun applyTheme(ink: Int, dim: Int, gBg: Int) {
        cardInkColor = ink
        cardDimColor = dim
        glassBgColor = gBg
        val lightWall = ink != Color.WHITE
        val hdrShadow = if (lightWall) Color.TRANSPARENT else Color.argb(120, 0, 0, 0)
        shadeTimeTv.setTextColor(ink)
        shadeTimeTv.setShadowLayer(8f * dens, 0f, 2f * dens, hdrShadow)
        shadeAmPmTv.setTextColor(Color.argb(215, Color.red(ink), Color.green(ink), Color.blue(ink)))
        shadeAmPmTv.setShadowLayer(4f * dens, 0f, 1f * dens, hdrShadow)
        shadeDateTv.setTextColor(Color.argb(228, Color.red(ink), Color.green(ink), Color.blue(ink)))
        shadeDateTv.setShadowLayer(4f * dens, 0f, 1f * dens, hdrShadow)
        titleLabelTv.setTextColor(ink)
        titleLabelTv.setShadowLayer(5f * dens, 0f, 1f * dens, hdrShadow)
        (bottomHandlePill.background as? GradientDrawable)?.setColor(
            Color.argb(168, Color.red(ink), Color.green(ink), Color.blue(ink))
        )
        clearAllBtn.applyTheme(ink, gBg)
        accessPill.applyTheme(ink, gBg)
        mutedPill.applyTheme(ink, gBg)
        emptyCard.applyTheme(ink, dim, gBg)
        for (c in cardViews) c.applyTheme(ink, dim, gBg)
        expandedModal.applyTheme(ink, dim, gBg)
        WallpaperInk.applyTextTree(this)
        backdropScrimView.invalidate()
        invalidate()
    }

    fun updateClockAndDate(timeStr: String, dateStr: String, amPmStr: String = "") {
        if (timeStr != lastTimeStr) {
            lastTimeStr = timeStr
            shadeTimeTv.text = timeStr
        }
        if (dateStr != lastDateStr) {
            lastDateStr = dateStr
            shadeDateTv.text = dateStr
        }
        if (amPmStr.isNotEmpty() && amPmStr != lastAmPmStr) {
            lastAmPmStr = amPmStr
            shadeAmPmTv.text = amPmStr
            shadeAmPmTv.visibility = VISIBLE
        }
    }

    private fun refreshClockNow() {
        val now = Date()
        val cal = java.util.Calendar.getInstance().apply { time = now }
        val timeFmt = SimpleDateFormat("h:mm", Locale.US)
        val dateFmt = SimpleDateFormat("EEEE، d MMMM", Locale("ar"))
        val isPm = cal.get(java.util.Calendar.AM_PM) == java.util.Calendar.PM
        val tStr = timeFmt.format(now)
        val amPmStr = if (isPm) "م" else "ص"
        val dStr = dateFmt.format(now)
        if (tStr != lastTimeStr) {
            lastTimeStr = tStr
            shadeTimeTv.text = tStr
        }
        if (amPmStr != lastAmPmStr) {
            lastAmPmStr = amPmStr
            shadeAmPmTv.text = amPmStr
            if (shadeAmPmTv.visibility != VISIBLE) shadeAmPmTv.visibility = VISIBLE
        }
        if (dStr != lastDateStr) {
            lastDateStr = dStr
            shadeDateTv.text = dStr
        }
    }

    fun refreshAccessBadge(forceCheck: Boolean = true) {
        if (forceCheck) {
            cachedHasAccess = hub.hasNotificationAccess()
        }
        val wantAccessVis = if (cachedHasAccess) GONE else VISIBLE
        if (accessPill.visibility != wantAccessVis) {
            accessPill.visibility = wantAccessVis
            if (wantAccessVis == VISIBLE) accessPill.invalidate()
        }

        val mutedCount = hub.getMutedCount()
        if (mutedCount > 0) {
            if (mutedCount != lastMutedCount) {
                lastMutedCount = mutedCount
                mutedPill.setLabel("إلغاء كتم التطبيقات ($mutedCount)")
            }
            if (mutedPill.visibility != VISIBLE) {
                mutedPill.visibility = VISIBLE
                mutedPill.invalidate()
            }
        } else {
            lastMutedCount = 0
            if (mutedPill.visibility != GONE) {
                mutedPill.visibility = GONE
            }
        }
    }

    private fun setCardsHardwareLayer(enable: Boolean) {
        val effEnable = enable && useHardwareMotionCache
        if (hardwareCardsActive == effEnable && !effEnable) return
        hardwareCardsActive = effEnable
        fun applyLayer(v: View) {
            if (effEnable) {
                if (v.visibility == VISIBLE && v.width > 0 && v.height > 0 && v.layerType != LAYER_TYPE_HARDWARE) {
                    v.setLayerType(LAYER_TYPE_HARDWARE, null)
                }
            } else if (v.layerType != LAYER_TYPE_NONE) {
                v.setLayerType(LAYER_TYPE_NONE, null)
            }
        }
        applyLayer(topHeaderCol)
        applyLayer(titleBarRow)
        applyLayer(clearAllBtn)
        applyLayer(accessPill)
        applyLayer(mutedPill)
        // The empty-state spring samples the backdrop live on every animation frame.
        if (emptyCard.layerType != LAYER_TYPE_NONE) emptyCard.setLayerType(LAYER_TYPE_NONE, null)
        nextLayeredCards.clear()
        if (effEnable) {
            for (index in visibleCardRange(160f * dens)) {
                val card = cardViews[index]
                if (!card.isDismissing && !card.needsLiveGlass && card.width > 0 && card.height > 0) {
                    applyLayer(card)
                    nextLayeredCards.add(card)
                }
            }
        }
        for (card in layeredCards) {
            if (card !in nextLayeredCards && !card.isDismissing && card.layerType != LAYER_TYPE_NONE) {
                card.setLayerType(LAYER_TYPE_NONE, null)
            }
        }
        val previous = layeredCards
        layeredCards = nextLayeredCards
        nextLayeredCards = previous
        nextLayeredCards.clear()
    }

    private fun computeGlassOrigin(
        v: View,
        winLoc: IntArray,
        hostLoc: IntArray,
        out: FloatArray,
        forceRest: Boolean = false,
        live: Boolean = false
    ) {
        if (!live && useHardwareMotionCache && (hardwareCardsActive || forceRest)) {
            var ox = 0f
            var oy = 0f
            var cur: View? = v
            while (cur != null && cur !== this@NotificationShadeOverlayView) {
                ox += cur.left - cur.scrollX
                oy += cur.top - cur.scrollY
                cur = cur.parent as? View
            }
            out[0] = ox
            out[1] = oy
            return
        }
        out[0] = 0f
        out[1] = 0f
        var node = v
        while (node !== this@NotificationShadeOverlayView) {
            node.matrix.mapPoints(out)
            val parent = node.parent as? View ?: break
            out[0] += node.left - parent.scrollX
            out[1] += node.top - parent.scrollY
            node = parent
        }
    }

    private fun visibleCardRange(extraMargin: Float = 240f * dens): IntRange {
        if (cardViews.isEmpty() || cardViews.last().bottom <= 0) return IntRange.EMPTY
        val top = shadeScroll.scrollY - cardList.top.toFloat()
        val margin = extraMargin + abs(shadeScroll.currentRubberY) * 2f
        return ShadeViewport.range(cardViews.size, top - margin,
            top + max(1, shadeScroll.height) + margin,
            { cardViews[it].top }, { cardViews[it].bottom })
    }

    fun refreshVisibleGlass() {
        if (clearAllBtn.visibility == VISIBLE && titleBarRow.alpha > 0.02f) clearAllBtn.invalidate()
        if (accessPill.visibility == VISIBLE && accessPill.alpha > 0.02f) accessPill.invalidate()
        if (mutedPill.visibility == VISIBLE && mutedPill.alpha > 0.02f) mutedPill.invalidate()
        if (emptyCard.visibility == VISIBLE && emptyCard.alpha > 0.02f) emptyCard.invalidate()
        for (i in visibleCardRange()) {
            val card = cardViews[i]
            if (card.alpha > 0.02f) card.invalidate()
        }
        if (expandedModal.isOpen) expandedModal.invalidateGlass()
    }

    fun refreshGlass() {
        if (visibility == VISIBLE) backdropScrimView.invalidate()
        refreshVisibleGlass()
    }

    fun setNotifications(items: List<LockNotification>, added: LockNotification? = null, removedId: String? = null) {
        refreshAccessBadge(true)
        if (items == currentItems && removedId == null && added == null) {
            updateEmptyAndClearVisibility()
            return
        }
        currentItems = ArrayList(items)

        if (removedId != null && cardViews.none { it.item?.id == removedId }) {
            // Already detached and animated immediately on swipe release
            updateEmptyAndClearVisibility()
            return
        }

        if (removedId != null) {
            val targetIdx = cardViews.indexOfFirst { it.item?.id == removedId }
            if (targetIdx >= 0) {
                val targetCard = cardViews.removeAt(targetIdx)
                val collapsedGap = targetCard.cardHeightEstimate() + 10f * dens
                gapCards.remove(targetCard)
                layeredCards.remove(targetCard)
                nextLayeredCards.remove(targetCard)
                targetCard.animate().cancel()
                targetCard.setLayerType(LAYER_TYPE_NONE, null)
                cardList.removeView(targetCard)
                triggerFollowersGapWave(targetIdx, collapsedGap)
                updateEmptyAndClearVisibility()
                return
            }
        }

        // Reconcile by notification ID. Posting/updating one item must not recreate
        // every TextView, icon, shader and touch handler while the user is scrolling.
        val existing = cardViews.associateBy { it.item?.id }
        val wanted = items.mapTo(HashSet()) { it.id }
        for (card in cardViews) {
            if (card.item?.id !in wanted) {
                card.animate().cancel()
                card.animate().setUpdateListener(null)
                card.setLayerType(LAYER_TYPE_NONE, null)
                gapCards.remove(card)
                layeredCards.remove(card)
                nextLayeredCards.remove(card)
                cardList.removeView(card)
            }
        }
        val ordered = ArrayList<ShadeNotificationCard>(items.size)
        for ((idx, item) in items.withIndex()) {
            val retained = existing[item.id]
            val card = retained ?: ShadeNotificationCard(context).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (10f * dens).roundToInt()
                }
                applyTheme(cardInkColor, cardDimColor, glassBgColor)
            }
            if (!clearingCascade && card.isDismissing) {
                // A system app may repost an item while clear-all is completing.
                card.animate().cancel()
                card.isDismissing = false
                card.setLayerType(LAYER_TYPE_NONE, null)
                card.translationX = 0f
                card.rotation = 0f
                card.rotationY = 0f
            }
            if (card.item != item) card.bind(item, hub)
            if (cardList.getChildAt(idx) !== card) {
                if (card.parent === cardList) cardList.removeView(card)
                cardList.addView(card, idx)
            }
            ordered.add(card)
            if (retained == null && added != null && idx == 0 && item.id == added.id && visibility == VISIBLE) {
                card.playArrivePop()
            }
        }
        cardViews.clear()
        cardViews.addAll(ordered)
        updateEmptyAndClearVisibility()
        if (visibility == VISIBLE) {
            post {
                updateCardTransforms()
                refreshVisibleGlass()
            }
        }
    }

    private fun updateCardTransforms() {
        val n = cardViews.size
        if (n == 0) return
        val ry = shadeScroll.currentRubberY
        val rv = shadeScroll.currentRubberVel
        val scrollTopPx = shadeScroll.scrollY.toFloat()
        val viewH = max(1f, shadeScroll.height.toFloat())
        val listTopPx = cardList.top.toFloat()
        for (idx in visibleCardRange()) {
            val card = cardViews[idx]
            card.applyOpenCascade(progress, idx, isClosingMotion)
            card.applyCompositeTransform(idx, n, ry, rv, scrollTopPx, listTopPx, viewH)
        }
    }

    private fun triggerFollowersGapWave(startIdx: Int, collapsedGap: Float) {
        var anyAssigned = false
        val visible = visibleCardRange()
        if (visible.isEmpty()) return
        for (i in max(startIdx, visible.first)..visible.last) {
            val follower = cardViews[i]
            gapCards.add(follower)
            val relIdx = i - startIdx
            follower.gapSpringY += collapsedGap
            follower.gapDelayMs = (relIdx * 18L).coerceAtMost(75L)
            follower.gapOmega = (15.8f - relIdx * 0.55f).coerceAtLeast(11.4f)
            follower.gapZeta = (0.42f - relIdx * 0.012f).coerceAtLeast(0.35f)
            anyAssigned = true
        }
        if (anyAssigned) {
            setCardsHardwareLayer(true)
            updateCardTransforms()
            startGapSpring()
        }
    }

    private fun detachAndDismissCardImmediate(card: ShadeNotificationCard, cur: LockNotification, dir: Float, vx: Float) {
        val idx = cardViews.indexOf(card)
        if (idx < 0) return

        val collapsedGap = card.cardHeightEstimate() + 10f * dens
        val cardLoc = IntArray(2)
        val rootLoc = IntArray(2)
        card.getLocationInWindow(cardLoc)
        contentRoot.getLocationInWindow(rootLoc)
        val curW = max(1, card.width)
        val curH = max(1, card.height)
        val ghostLeft = (cardLoc[0] - rootLoc[0] - card.translationX).roundToInt()
        val ghostTop = (cardLoc[1] - rootLoc[1] - card.translationY).roundToInt()

        cardViews.removeAt(idx)
        gapCards.remove(card)
        layeredCards.remove(card)
        nextLayeredCards.remove(card)
        cardList.removeView(card)

        // Immediately start rubbery gap-collapse bounce on remaining cards below with zero delay!
        triggerFollowersGapWave(idx, collapsedGap)
        updateEmptyAndClearVisibility()

        // Reparent dismissing card into floating ghost layer to finish its crisp 3D exit flight
        card.isDismissing = true
        card.isClickable = false
        card.isFocusable = false
        card.setLayerType(LAYER_TYPE_HARDWARE, null)
        dismissGhostLayer.addView(
            card,
            LayoutParams(curW, curH).apply {
                leftMargin = ghostLeft
                topMargin = ghostTop
            }
        )

        val speedBoost = (abs(vx) / (3000f * dens)).coerceIn(0f, 0.35f)
        val dur = (225f * (1f - speedBoost * 0.35f)).roundToInt().toLong().coerceIn(155L, 240L)
        val targetX = dir * max(width.toFloat(), 400f * dens) * 1.12f
        card.animate().cancel()
        card.pivotX = curW * 0.5f
        card.pivotY = curH * 0.5f
        card.animate()
            .translationX(targetX)
            .translationY(-10f * dens)
            .rotationY(dir * 18f)
            .rotation(dir * 4f)
            .alpha(0f)
            .scaleX(0.78f)
            .scaleY(0.78f)
            .setDuration(dur)
            .withEndAction {
                card.setLayerType(LAYER_TYPE_NONE, null)
                dismissGhostLayer.removeView(card)
            }
            .start()

        onDismissNotification(cur.id)
    }

    private fun updateEmptyAndClearVisibility() {
        val empty = currentItems.isEmpty()
        val wasClearVis = clearAllBtn.visibility == VISIBLE
        val wasEmptyVis = emptyCard.visibility == VISIBLE
        if (empty) {
            clearAllBtn.animate().cancel()
            clearAllBtn.rotation = 0f
            clearAllBtn.scaleX = 1f
            clearAllBtn.scaleY = 1f
            clearAllBtn.alpha = 1f
            clearAllBtn.visibility = GONE
            emptyCard.visibility = VISIBLE
            if (!wasEmptyVis) {
                shadeScroll.resetRubber()
                shadeScroll.scrollTo(0, 0)
            }
            if (!wasEmptyVis && visibility == VISIBLE && progress > 0.45f) {
                pendingEmptyPop = false
                emptyCard.playEmptyPopIn()
                if (wasClearVis || cardViews.isEmpty()) {
                    topHeaderCol.animate().cancel()
                    topHeaderCol.translationY = -10f * dens
                    topHeaderCol.animate().translationY(0f).setDuration(420L)
                        .setInterpolator(OvershootInterpolator(1.9f)).start()
                    titleBarRow.animate().cancel()
                    titleBarRow.translationY = -7f * dens
                    titleBarRow.animate().translationY(0f).setDuration(400L)
                        .setInterpolator(OvershootInterpolator(1.9f)).start()
                }
            }
        } else {
            pendingEmptyPop = false
            emptyCard.animate().cancel()
            emptyCard.visibility = GONE
            clearAllBtn.visibility = VISIBLE
            if (!wasClearVis && visibility == VISIBLE && progress > 0.45f) {
                clearAllBtn.animate().cancel()
                clearAllBtn.scaleX = 0.45f
                clearAllBtn.scaleY = 0.45f
                clearAllBtn.alpha = 0f
                clearAllBtn.rotation = -35f
                clearAllBtn.setLayerType(LAYER_TYPE_HARDWARE, null)
                clearAllBtn.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .rotation(0f)
                    .setDuration(380L)
                    .setInterpolator(OvershootInterpolator(2.0f))
                    .withEndAction {
                        if (!hardwareCardsActive) {
                            clearAllBtn.setLayerType(LAYER_TYPE_NONE, null)
                            clearAllBtn.invalidate()
                        }
                    }
                    .start()
            }
        }
    }

    private fun updateLayoutMargins() {
        val topPad = safeTopPx + (26f * dens).roundToInt()
        val botPad = safeBottomPx + (46f * dens).roundToInt()
        if (appliedPadTop != topPad || appliedPadBot != botPad) {
            appliedPadTop = topPad
            appliedPadBot = botPad
            scrollBody.setPadding((14f * dens).roundToInt(), topPad, (14f * dens).roundToInt(), botPad)
            (bottomHandleWrap.layoutParams as LayoutParams).bottomMargin = safeBottomPx + (6f * dens).roundToInt()
            bottomHandleWrap.requestLayout()
        }
    }

    // ──────────────── Long-Press Expanded Notification Popup ────────────────
    fun openExpandedFromOrigin(item: LockNotification, originRect: RectF) {
        if (expandedModal.isOpen) return
        expandedModal.open(item, originRect)
    }

    fun openExpandedStandalone(item: LockNotification, originRect: RectF) {
        if (expandedModal.isOpen) return
        if (visibility != VISIBLE) {
            modalOnlyMode = true
            backdropScrimView.alpha = 0f
            contentRoot.visibility = INVISIBLE
            visibility = VISIBLE
            progress = 0f
            targetProg = 0f
        }
        expandedModal.open(item, originRect)
    }

    // ──────────────── Open / Close / Interactive Pull ────────────────
    fun setInteractiveProgress(rawP: Float) {
        val effP = if (rawP <= 1f) rawP.coerceIn(0f, 1f) else (1f + (rawP - 1f) * 0.25f).coerceIn(1f, 1.10f)
        if ((visibility != VISIBLE || modalOnlyMode) && effP > 0.001f) {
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
            vyPxPerSec > 165f * dens -> true
            vyPxPerSec < -220f * dens -> false
            else -> progress >= 0.20f || draggedDownPx >= 42f * dens
        }
        if (shouldOpen) openAnimated(vyPxPerSec) else closeAnimated(vyPxPerSec)
    }

    fun openAnimated(vyPxPerSec: Float = 0f) {
        if (visibility != VISIBLE || modalOnlyMode) prepareOpenSession()
        isClosingMotion = false
        targetProg = 1f
        progVel = max(progVel, (vyPxPerSec / (880f * dens)).coerceIn(0.45f, 2.3f))
        startOpenSpring()
    }

    fun closeAnimated(vyPxPerSec: Float = 0f, onDone: (() -> Unit)? = null) {
        if (visibility != VISIBLE) {
            onDone?.invoke()
            return
        }
        if (expandedModal.isOpen) expandedModal.closeImmediate()
        isClosingMotion = true
        targetProg = 0f
        if (vyPxPerSec < -100f * dens) {
            progVel = min(progVel, (vyPxPerSec / (860f * dens)).coerceIn(-2.8f, 0f))
        }
        pendingCloseAction = onDone
        startOpenSpring()
    }

    fun closeImmediate() {
        if (expandedModal.isOpen) expandedModal.closeImmediate()
        modalOnlyMode = false
        contentRoot.visibility = VISIBLE
        springRunning = false
        Choreographer.getInstance().removeFrameCallback(openSpringCallback)
        progress = 0f
        targetProg = 0f
        progVel = 0f
        finishCloseCleanup()
    }

    fun handleBackPressed(): Boolean {
        if (visibility != VISIBLE) return false
        if (expandedModal.isOpen) {
            expandedModal.closeAnimated()
            return true
        }
        if (modalOnlyMode) return false
        closeAnimated()
        return true
    }

    private fun prepareOpenSession() {
        modalOnlyMode = false
        contentRoot.visibility = VISIBLE
        visibility = VISIBLE
        clearingCascade = false
        pendingEmptyPop = false
        modalRecedeFrac = 0f
        refreshClockNow()
        refreshAccessBadge(false)
        updateLayoutMargins()
        shadeScroll.scrollY = 0
        shadeScroll.resetRubber()
        lastGlassScrollY = 0f
        backdropScrimView.invalidate()
        setCardsHardwareLayer(true)
        if (!openLayoutRefreshArmed) {
            openLayoutRefreshArmed = true
            shadeScroll.addOnLayoutChangeListener(object : OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View, left: Int, top: Int, right: Int, bottom: Int,
                    oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
                ) {
                    shadeScroll.removeOnLayoutChangeListener(this)
                    openLayoutRefreshArmed = false
                    if (visibility == VISIBLE) {
                        if (springRunning || isInteractiveDragging) {
                            setCardsHardwareLayer(true)
                        }
                        updateCardTransforms()
                        if (!useHardwareMotionCache) refreshVisibleGlass()
                    }
                }
            })
        }
    }

    private fun finishCloseCleanup() {
        gapSpringRunning = false
        lastGapFrameNs = 0L
        Choreographer.getInstance().removeFrameCallback(gapSpringCallback)
        for (card in gapCards) {
            card.gapSpringY = 0f
            card.gapVelY = 0f
            card.gapDelayMs = 0L
        }
        gapCards.clear()
        emptyCard.animate().cancel()
        emptyCard.animate().setUpdateListener(null)
        modalOnlyMode = false
        contentRoot.visibility = VISIBLE
        isClosingMotion = false
        clearingCascade = false
        pendingEmptyPop = false
        modalRecedeFrac = 0f
        setCardsHardwareLayer(false)
        backdropScrimView.alpha = 0f
        contentRoot.scaleX = 1f
        contentRoot.scaleY = 1f
        contentRoot.alpha = 1f
        shadeScroll.scrollY = 0
        shadeScroll.resetRubber()
        visibility = GONE
        onProgressChanged(0f)
        onClosed()
        val act = pendingCloseAction
        pendingCloseAction = null
        act?.invoke()
    }

    private fun startOpenSpring() {
        setCardsHardwareLayer(true)
        if (!springRunning) {
            springRunning = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(openSpringCallback)
        }
    }

    private fun startGapSpring() {
        setCardsHardwareLayer(true)
        if (!gapSpringRunning) {
            gapSpringRunning = true
            lastGapFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(gapSpringCallback)
        }
    }

    private fun applyOpenProgressVisuals() {
        val raw = progress
        val clamped = raw.coerceIn(0f, 1f)
        val ease = clamped * clamped * (3f - 2f * clamped)
        val overshoot = max(0f, raw - 1f)

        if (!hardwareCardsActive && raw > 0.002f && !expandedModal.isOpen) {
            setCardsHardwareLayer(true)
        }
        backdropScrimView.alpha = if (modalOnlyMode) 0f else ease

        val recedeScale = 1f - 0.095f * modalRecedeFrac
        val recedeAlpha = (1f - 0.62f * modalRecedeFrac).coerceIn(0f, 1f)
        contentRoot.scaleX = recedeScale
        contentRoot.scaleY = recedeScale
        contentRoot.alpha = recedeAlpha

        // Silky GPU 2D waterfall entrance for top clock & date (zero 3D saveLayer overhead)
        val headT = if (isClosingMotion) clamped else (raw / 0.78f).coerceIn(0f, 1.15f)
        val headClamped = headT.coerceIn(0f, 1f)
        val headEase = headClamped * headClamped * (3f - 2f * headClamped)
        val headOver = max(0f, headT - 1f)
        topHeaderCol.pivotX = topHeaderCol.width * 0.5f
        topHeaderCol.pivotY = topHeaderCol.height * 0.5f
        topHeaderCol.translationY = if (isClosingMotion) {
            -(1f - headEase) * 78f * dens
        } else {
            -(1f - headEase) * 116f * dens + (overshoot + headOver * 0.45f) * 24f * dens
        }
        topHeaderCol.rotationX = 0f
        topHeaderCol.scaleX = (0.82f + 0.18f * headEase) * (1f - (overshoot + headOver * 0.35f) * 0.04f)
        topHeaderCol.scaleY = (0.82f + 0.18f * headEase) * (1f + (overshoot + headOver * 0.35f) * 0.068f)
        topHeaderCol.alpha = if (isClosingMotion) (headClamped / 0.48f).coerceIn(0f, 1f) else ((headClamped - 0.06f) / 0.44f).coerceIn(0f, 1f)

        val rowT = if (isClosingMotion) clamped else ((raw - 0.045f) / 0.80f).coerceIn(0f, 1.15f)
        val rowClamped = rowT.coerceIn(0f, 1f)
        val rowEase = rowClamped * rowClamped * (3f - 2f * rowClamped)
        val rowOver = max(0f, rowT - 1f)
        titleBarRow.pivotX = titleBarRow.width * 0.5f
        titleBarRow.pivotY = titleBarRow.height * 0.5f
        titleBarRow.translationY = if (isClosingMotion) {
            -(1f - rowEase) * 62f * dens
        } else {
            -(1f - rowEase) * 94f * dens + (overshoot + rowOver * 0.42f) * 20f * dens
        }
        titleBarRow.rotationX = 0f
        titleBarRow.scaleX = (0.84f + 0.16f * rowEase) * (1f - rowOver * 0.03f)
        titleBarRow.scaleY = (0.84f + 0.16f * rowEase) * (1f + rowOver * 0.05f)
        titleBarRow.alpha = if (isClosingMotion) (rowClamped / 0.48f).coerceIn(0f, 1f) else ((rowClamped - 0.06f) / 0.42f).coerceIn(0f, 1f)

        if (accessPill.visibility == VISIBLE) {
            accessPill.translationY = -(1f - rowEase) * 84f * dens + (overshoot + rowOver * 0.42f) * 20f * dens
            accessPill.scaleX = 0.82f + 0.18f * rowEase - rowOver * 0.03f
            accessPill.scaleY = 0.82f + 0.18f * rowEase + rowOver * 0.055f
            accessPill.alpha = ((rowClamped - 0.06f) / 0.44f).coerceIn(0f, 1f)
        }

        if (mutedPill.visibility == VISIBLE) {
            mutedPill.translationY = -(1f - rowEase) * 84f * dens + (overshoot + rowOver * 0.42f) * 20f * dens
            mutedPill.scaleX = 0.82f + 0.18f * rowEase - rowOver * 0.03f
            mutedPill.scaleY = 0.82f + 0.18f * rowEase + rowOver * 0.055f
            mutedPill.alpha = ((rowClamped - 0.06f) / 0.44f).coerceIn(0f, 1f)
        }

        if (emptyCard.visibility == VISIBLE) {
            emptyCard.pivotX = emptyCard.width * 0.5f
            emptyCard.pivotY = emptyCard.height * 0.5f
            emptyCard.translationY = if (isClosingMotion) {
                -(1f - rowEase) * 70f * dens
            } else {
                -(1f - rowEase) * 100f * dens + (overshoot + rowOver * 0.45f) * 22f * dens
            }
            emptyCard.rotationX = 0f
            emptyCard.scaleX = 0.82f + 0.18f * rowEase - rowOver * 0.035f
            emptyCard.scaleY = 0.82f + 0.18f * rowEase + rowOver * 0.06f
            emptyCard.alpha = if (isClosingMotion) (rowClamped / 0.48f).coerceIn(0f, 1f) else ((rowClamped - 0.08f) / 0.42f).coerceIn(0f, 1f)
        }

        updateCardTransforms()

        bottomHandleWrap.alpha = ((clamped - 0.18f) / 0.82f).coerceIn(0f, 1f)
        bottomHandleWrap.translationY = (1f - clamped) * 24f * dens - overshoot * 9f * dens

        if (!useHardwareMotionCache && !isClosingMotion && clamped > 0.01f) {
            refreshVisibleGlass()
        }
        onProgressChanged(clamped)
    }

    private fun runClearCascade() {
        if (clearingCascade || cardViews.none { it.item?.isDismissible == true }) return
        clearingCascade = true
        pendingEmptyPop = true

        clearAllBtn.animate().cancel()
        clearAllBtn.setLayerType(LAYER_TYPE_HARDWARE, null)
        clearAllBtn.animate()
            .rotation(115f)
            .scaleX(0.35f)
            .scaleY(0.35f)
            .alpha(0f)
            .setDuration(220L)
            .setInterpolator(iosClearEase)
            .withEndAction {
                if (!hardwareCardsActive) clearAllBtn.setLayerType(LAYER_TYPE_NONE, null)
            }
            .start()

        val visibleRange = visibleCardRange(0f)
        var maxDelay = 0L
        for ((i, index) in visibleRange.withIndex()) {
            val card = cardViews[index]
            if (card.item?.isDismissible != true) continue
            val delay = (i * 36L).coerceAtMost(180L)
            if (delay > maxDelay) maxDelay = delay
            card.isDismissing = true
            card.animate().cancel()
            card.setLayerType(LAYER_TYPE_HARDWARE, null)
            card.pivotX = card.width * 0.65f
            card.pivotY = card.height * 0.22f
            card.animate()
                .translationY(card.translationY - (36f + i * 7f).coerceAtMost(72f) * dens)
                .translationX(28f * dens)
                .scaleX(0.68f)
                .scaleY(0.68f)
                .alpha(0f)
                .setStartDelay(delay)
                .setDuration(280L)
                .setInterpolator(iosClearEase)
                .start()
        }

        postDelayed({
            if (clearingCascade) {
                clearingCascade = false
                clearAllBtn.animate().cancel()
                clearAllBtn.rotation = 0f
                clearAllBtn.scaleX = 1f
                clearAllBtn.scaleY = 1f
                clearAllBtn.alpha = 1f
                clearAllBtn.setLayerType(LAYER_TYPE_NONE, null)
                onClearAll()
            }
        }, maxDelay + 280L)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (visibility != VISIBLE || expandedModal.isOpen) return false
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
                val nearBottomHandle = ev.y >= height - safeBottomPx - 58f * dens
                if ((maxScroll == 0 || nearBottomHandle) && -dy > touchSlop * 1.4f && -dy > abs(dx) * 1.25f) {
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
        if (visibility != VISIBLE || expandedModal.isOpen) return super.onTouchEvent(ev)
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

    // ─────────────── Rubbery Vertical ScrollView (Fling-to-Bounce + Accordion Parallax) ───────────────
    private inner class RubberyShadeScrollView(context: Context) : ScrollView(context) {
        private var rubberY = 0f
        private var rubberVel = 0f
        private var rubberRunning = false
        private var lastNs = 0L
        private var isTouching = false
        private var lastFlingVy = 0f
        private var lastFlingMs = 0L
        private val scrollSettleRunnable = Runnable {
            if (!rubberRunning && !springRunning && !gapSpringRunning && !isInteractiveDragging) {
                setCardsHardwareLayer(false)
                if (visibility == VISIBLE) refreshVisibleGlass()
            }
        }

        val currentRubberY: Float get() = rubberY
        val currentRubberVel: Float get() = rubberVel

        private val rubberSpring = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!rubberRunning) return
                val dt = if (lastNs == 0L) 0.016f
                else ((frameTimeNanos - lastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
                lastNs = frameTimeNanos
                val omega = 12.8f
                val zeta = 0.50f
                val force = -rubberY * omega * omega - rubberVel * 2f * zeta * omega
                rubberVel += force * dt
                rubberY += rubberVel * dt
                applyRubber()
                if (abs(rubberY) < 0.35f && abs(rubberVel) < 1.8f) {
                    rubberY = 0f
                    rubberVel = 0f
                    rubberRunning = false
                    lastNs = 0L
                    applyRubber()
                    if (!springRunning && !gapSpringRunning && !isInteractiveDragging) {
                        setCardsHardwareLayer(false)
                        refreshVisibleGlass()
                    }
                } else Choreographer.getInstance().postFrameCallback(this)
            }
        }

        private fun stopRubberSpring() {
            rubberRunning = false
            Choreographer.getInstance().removeFrameCallback(rubberSpring)
            lastNs = 0L
            rubberVel = 0f
        }

        fun resetRubber() {
            removeCallbacks(scrollSettleRunnable)
            stopRubberSpring()
            rubberY = 0f
            lastFlingVy = 0f
            scrollBody.translationY = 0f
            scrollBody.scaleX = 1f
            scrollBody.scaleY = 1f
        }

        private fun startRubberSpring() {
            setCardsHardwareLayer(true)
            if (!rubberRunning) {
                rubberRunning = true
                lastNs = 0L
                Choreographer.getInstance().postFrameCallback(rubberSpring)
            }
        }

        private fun applyRubber() {
            if (abs(rubberY) > 0.35f && !hardwareCardsActive) setCardsHardwareLayer(true)
            scrollBody.translationY = rubberY * 0.56f
            // Scale around the actual visible edge, not the bottom of a very long list.
            val stretch = (abs(rubberY) / (720f * dens)).coerceIn(0f, 0.064f)
            scrollBody.pivotX = scrollBody.width * 0.5f
            scrollBody.pivotY = scrollY + if (rubberY >= 0f) 0f else height.toFloat()
            scrollBody.scaleY = 1f + stretch
            scrollBody.scaleX = 1f - stretch * 0.28f
            updateCardTransforms()
            if (!useHardwareMotionCache) refreshVisibleGlass()
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                removeCallbacks(scrollSettleRunnable)
                isTouching = true
                lastFlingVy = 0f
                stopRubberSpring()
                // The list owns a gesture that starts inside it. Only the separate bottom
                // handle dismisses the shade; a list swipe must not turn into panel dismissal.
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            // Always deliver the full stream to ScrollView, including edge MOVE, CANCEL,
            // and pointer handoffs. Swallowing edge moves desynchronizes its drag/velocity state.
            val handled = super.dispatchTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                isTouching = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (abs(rubberY) > 0.5f) {
                    lastFlingVy = 0f
                    rubberVel = 0f
                    startRubberSpring()
                }
            }
            return handled
        }

        override fun overScrollBy(
            deltaX: Int, deltaY: Int, scrollX: Int, scrollY: Int,
            scrollRangeX: Int, scrollRangeY: Int,
            maxOverScrollX: Int, maxOverScrollY: Int, isTouchEvent: Boolean
        ): Boolean {
            if (isTouchEvent) {
                val unusedFingerDelta = ShadeScrollPhysics.edgePull(scrollY, deltaY, scrollRangeY)
                if (unusedFingerDelta != 0f) {
                    stopRubberSpring()
                    rubberY = ShadeScrollPhysics.resist(rubberY, unusedFingerDelta, 118f * dens)
                    applyRubber()
                }
            }
            // Native code owns position clamping, touch slop, velocity, flings and multi-touch.
            return super.overScrollBy(deltaX, deltaY, scrollX, scrollY,
                scrollRangeX, scrollRangeY, 0, 0, isTouchEvent)
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            // Reversing away from an edge scrolls immediately while the small visual pull settles.
            if (t != oldt && isTouching && abs(rubberY) > 0.5f && !rubberRunning) startRubberSpring()
            updateCardTransforms()
            if (t != oldt && !springRunning && !isInteractiveDragging && !rubberRunning) {
                if (!useHardwareMotionCache) {
                    lastGlassScrollY = t.toFloat()
                    refreshVisibleGlass()
                } else {
                    setCardsHardwareLayer(true)
                    removeCallbacks(scrollSettleRunnable)
                    postDelayed(scrollSettleRunnable, 110L)
                }
            }
        }

        override fun fling(velocityY: Int) {
            super.fling(velocityY)
            lastFlingVy = -velocityY.toFloat()
            lastFlingMs = SystemClock.uptimeMillis()
        }

        override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
            super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
            if (clampedY && !isTouching && abs(lastFlingVy) > 180f * dens) {
                val elapsed = (SystemClock.uptimeMillis() - lastFlingMs).coerceIn(0L, 900L)
                val decay = (1f - elapsed / 900f).coerceIn(0.18f, 1f)
                rubberVel = (lastFlingVy * decay * 0.24f).coerceIn(-1650f * dens, 1650f * dens)
                lastFlingVy = 0f
                startRubberSpring()
            }
        }

        override fun onDetachedFromWindow() {
            resetRubber()
            super.onDetachedFromWindow()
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
        private val originOut = FloatArray(2)

        override fun hasOverlappingRendering(): Boolean = false

        fun applyTheme(ink: Int, glassBg: Int) {
            uiInk = ink
            gBg = glassBg
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            computeGlassOrigin(this, tmpLoc, hostLoc, originOut)
            glass.drawRect(this, canvas, gBg, 0f, 0f, w, h, min(w, h) * 0.5f, originOut[0], originOut[1])
            p.color = uiInk
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = 4.6f * dens
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, p)
            canvas.drawLine(cx + r, cy - r, cx - r, cy + r, p)
        }
    }

    // ─────────────── Liquid Glass Pill Button ───────────────
    private inner class ShadeGlassPill(context: Context, initialText: String) : FrameLayout(context) {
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
        private val originOut = FloatArray(2)

        init {
            setWillNotDraw(false)
            labelTv = TextView(context).apply {
                text = initialText
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((16f * dens).roundToInt(), 0, (16f * dens).roundToInt(), 0)
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
            }
            addView(labelTv)
        }

        override fun hasOverlappingRendering(): Boolean = false

        fun setLabel(text: String) {
            labelTv.text = text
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
            computeGlassOrigin(this, tmpLoc, hostLoc, originOut)
            glass.drawRect(this, canvas, gBg, 0f, 0f, w, h, h * 0.5f, originOut[0], originOut[1])
        }
    }

    // ─────────────── Liquid Glass Empty State Card ───────────────
    private inner class ShadeEmptyGlassCard(context: Context) : FrameLayout(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 28f,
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
        private val subTv: TextView
        private var gBg = glassBgColor
        private val tmpLoc = IntArray(2)
        private val hostLoc = IntArray(2)
        private val originOut = FloatArray(2)

        override fun hasOverlappingRendering(): Boolean = false

        init {
            setWillNotDraw(false)
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((20f * dens).roundToInt(), (24f * dens).roundToInt(), (20f * dens).roundToInt(), (24f * dens).roundToInt())
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
            labelTv = TextView(context).apply {
                text = "لا توجد إشعارات حالياً"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (4f * dens).roundToInt()
                }
            }
            subTv = TextView(context).apply {
                text = "كل شيء هادئ الآن • ستظهر الإشعارات الجديدة هنا"
                setTextColor(Color.argb(190, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
                gravity = Gravity.CENTER
            }
            col.addView(labelTv)
            col.addView(subTv)
            addView(col)
        }

        fun playEmptyPopIn() {
            animate().cancel()
            setLayerType(LAYER_TYPE_NONE, null)
            // Wait for the new empty layout/scroll clamp, not the removed list's old bounds.
            doOnLayout {
                if (visibility != VISIBLE || this@NotificationShadeOverlayView.visibility != VISIBLE) return@doOnLayout
                pivotX = width * 0.5f
                pivotY = height * 0.5f
                translationY = 42f * dens
                rotationX = 0f
                scaleX = 0.78f
                scaleY = 0.78f
                alpha = 0f
                animate()
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(480L)
                    .setInterpolator(OvershootInterpolator(1.85f))
                    .setUpdateListener { invalidate() }
                    .withEndAction { animate().setUpdateListener(null); invalidate() }
                    .start()
            }
        }

        fun applyTheme(ink: Int, dim: Int, glassBg: Int) {
            gBg = glassBg
            labelTv.setTextColor(ink)
            subTv.setTextColor(dim)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            computeGlassOrigin(this, tmpLoc, hostLoc, originOut, live = true)
            glass.drawRect(this, canvas, gBg, 0f, 0f, w, h, 28f * dens, originOut[0], originOut[1])
        }
    }

    // ─────────────── Liquid Glass Notification Card (Swipe + Long-Press + Rubbery Cascade) ───────────────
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
        var gapDelayMs = 0L
        var gapOmega = 15.8f
        var gapZeta = 0.42f
        private var cascadeTransY = 0f
        private var cascadeBaseSc = 1f
        private var cascadeStretchX = 1f
        private var cascadeStretchY = 1f
        private var cascadeRotX = 0f
        private var cascadeAlpha = 1f
        private var swipeOffsetX = 0f
        private var expanded = false

        private var cardPtrId = MotionEvent.INVALID_POINTER_ID
        private var cardDownX = 0f
        private var cardDownY = 0f
        private var cardSwiping = false
        private var returningFromSwipe = false
        var needsLiveGlass = false
            private set
        private var restScaleX = 1f
        private var restScaleY = 1f
        private var restAlpha = 1f
        private var lpFired = false
        var isDismissing = false
        private var cardVt: VelocityTracker? = null
        private val tmpLoc = IntArray(2)
        private val hostLoc = IntArray(2)
        private val originOut = FloatArray(2)

        override fun hasOverlappingRendering(): Boolean = false

        private val lpRunnable = Runnable {
            val cur = item ?: return@Runnable
            if (!cardSwiping && !isDismissing && !expandedModal.isOpen && cardPtrId != MotionEvent.INVALID_POINTER_ID) {
                lpFired = true
                onHaptic("heavy")
                parent?.requestDisallowInterceptTouchEvent(true)
                getLocationInWindow(tmpLoc)
                this@NotificationShadeOverlayView.getLocationInWindow(hostLoc)
                val origin = RectF(
                    (tmpLoc[0] - hostLoc[0]).toFloat(),
                    (tmpLoc[1] - hostLoc[1]).toFloat(),
                    (tmpLoc[0] - hostLoc[0] + width).toFloat(),
                    (tmpLoc[1] - hostLoc[1] + height).toFloat()
                )
                animate().cancel()
                animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                expandedModal.open(cur, origin)
            }
        }

        init {
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false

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
                setShadowLayer(1.5f * dens, 0f, 0.75f * dens, Color.argb(95, 0, 0, 0))
            }
            bodyText = TextView(context).apply {
                setTextColor(uiDim)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
                NotificationBodyText.configure(this, NotificationBodyText.SHADE_LINES)
                setShadowLayer(1.3f * dens, 0f, 0.65f * dens, Color.argb(88, 0, 0, 0))
            }
            meta.addView(titleText)
            meta.addView(bodyText)

            timeText = TextView(context).apply {
                setTextColor(Color.argb(190, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setShadowLayer(1.2f * dens, 0f, 0.6f * dens, Color.argb(84, 0, 0, 0))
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

        override fun onDetachedFromWindow() {
            removeCallbacks(lpRunnable)
            animate().cancel()
            animate().setUpdateListener(null)
            returningFromSwipe = false
            needsLiveGlass = false
            cardVt?.recycle()
            cardVt = null
            super.onDetachedFromWindow()
        }

        fun bind(data: LockNotification, hubRef: NotificationHub) {
            item = data
            // A recycled card must never keep the previous notification's expanded body.
            expanded = false
            NotificationBodyText.setLines(bodyText, NotificationBodyText.SHADE_LINES)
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
            val tSh = if (ink == Color.WHITE) Color.argb(95, 0, 0, 0) else Color.TRANSPARENT
            val bSh = if (ink == Color.WHITE) Color.argb(88, 0, 0, 0) else Color.TRANSPARENT
            titleText.setShadowLayer(1.5f * dens, 0f, 0.75f * dens, tSh)
            bodyText.setShadowLayer(1.3f * dens, 0f, 0.65f * dens, bSh)
            timeText.setShadowLayer(1.2f * dens, 0f, 0.6f * dens, bSh)
            WallpaperInk.applyTextTree(this)
            invalidate()
        }

        fun cardHeightEstimate(): Float {
            val measured = height
            if (measured > 0) {
                // The expanded body adds whole lines on top of the measured resting card; the
                // followers' gap wave must see the taller box before the relayout lands.
                if (!expanded) return measured.toFloat()
                val extra = NotificationBodyText.bodyLineHeightPx(bodyText) *
                    (NotificationBodyText.SHADE_EXPANDED_LINES - NotificationBodyText.SHADE_LINES)
                return measured.toFloat() + extra
            }
            // Never fall back to a flat 68dp box: a long body must reserve its real height
            // while it is still unmeasured (first layout / follower gap wave).
            val lineCount = bodyText.layout?.lineCount?.takeIf { it > 0 }
                ?: NotificationBodyText.SHADE_LINES
            return (46f + 16f * lineCount) * dens
        }

        fun applyCompositeTransform(
            index: Int,
            total: Int,
            rubberY: Float,
            rubberVel: Float,
            scrollTopPx: Float,
            listTopPx: Float,
            viewH: Float
        ) {
            if (isDismissing || cardSwiping || returningFromSwipe) return

            // Accordion separation when over-scrolling top/bottom (including subtle float on card 0)
            val rubberSep = when {
                rubberY > 0.2f -> (index + 0.35f) * rubberY * 0.088f
                rubberY < -0.2f -> (total - 1 - index) * rubberY * 0.082f
                else -> 0f
            }

            // Silky GPU 2D edge depth when scrolling tall lists (no saveLayer / rotationX overhead)
            val cardTop = listTopPx + top - scrollTopPx + rubberY * 0.52f + rubberSep
            val cardBot = cardTop + max(1f, height.toFloat())
            val topBand = safeTopPx + 72f * dens
            val botBand = viewH - safeBottomPx - 44f * dens
            var scrSc = 1f
            var scrTy = 0f
            var scrAlpha = 1f
            var pivotRatioY = 0.5f

            if (scrollTopPx > 2f && cardTop < topBand) {
                val tf = ((topBand - cardTop) / max(1f, height + 54f * dens)).coerceIn(0f, 1f)
                val e = tf * tf * (3f - 2f * tf)
                scrSc = 1f - 0.085f * e
                scrTy = 4f * dens * e
                scrAlpha = 1f - 0.70f * e
                pivotRatioY = 0.78f
            } else if (cardBot > botBand && cardTop < viewH && scrollTopPx > 0f) {
                val bf = ((cardBot - botBand) / max(1f, height + 54f * dens)).coerceIn(0f, 1f)
                val e = bf * bf * (3f - 2f * bf)
                scrSc = 1f - 0.075f * e
                scrTy = -4f * dens * e
                scrAlpha = 1f - 0.58f * e
                pivotRatioY = 0.22f
            }

            val gapStretch = (abs(gapVelY) / (1400f * dens)).coerceIn(0f, 0.056f)
            val rubStretch = (abs(rubberVel) / (4600f * dens)).coerceIn(0f, 0.025f)
            val totalStretch = (gapStretch + rubStretch).coerceIn(0f, 0.068f)

            pivotX = width * 0.5f
            pivotY = height * pivotRatioY
            translationY = cascadeTransY + gapSpringY + rubberSep + scrTy
            rotationX = 0f
            scaleX = cascadeBaseSc * cascadeStretchX * scrSc * (1f - totalStretch * 0.44f)
            scaleY = cascadeBaseSc * cascadeStretchY * scrSc * (1f + totalStretch)
            alpha = (cascadeAlpha * scrAlpha).coerceIn(0f, 1f)
            restScaleX = scaleX
            restScaleY = scaleY
            restAlpha = alpha
        }

        fun applyOpenCascade(rawProgress: Float, index: Int, closing: Boolean) {
            if (isDismissing) return
            val visualIndex = index.coerceAtMost(8)
            if (closing) {
                val clamped = rawProgress.coerceIn(0f, 1f)
                val ease = clamped * clamped * (3f - 2f * clamped)
                cascadeTransY = -(1f - ease) * (76f * dens + visualIndex * 9f * dens)
                cascadeRotX = 0f
                cascadeBaseSc = 0.86f + 0.14f * ease
                cascadeStretchX = 1f
                cascadeStretchY = 1f
                cascadeAlpha = (clamped / 0.50f).coerceIn(0f, 1f)
            } else {
                val delay = (index * 0.042f).coerceIn(0f, 0.28f)
                val localT = ((rawProgress - delay) / (1f - delay)).coerceIn(0f, 1.15f)
                val clamped = localT.coerceIn(0f, 1f)
                val ease = clamped * clamped * (3f - 2f * clamped)
                val over = max(0f, localT - 1f)
                cascadeTransY = -(1f - ease) * (108f * dens + visualIndex * 14f * dens) + over * (22f + visualIndex * 7.5f) * dens
                cascadeRotX = 0f
                cascadeBaseSc = 0.80f + 0.20f * ease + over * 0.046f
                cascadeStretchX = 1f - over * 0.032f
                cascadeStretchY = 1f + over * 0.055f
                cascadeAlpha = ((clamped - 0.06f) / 0.42f).coerceIn(0f, 1f)
            }
        }

        fun playArrivePop() {
            animate().cancel()
            translationY = -30f * dens
            scaleX = 0.84f
            scaleY = 0.84f
            alpha = 0f
            if (width > 0 && height > 0) setLayerType(LAYER_TYPE_HARDWARE, null)
            animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(440L)
                .setInterpolator(OvershootInterpolator(1.85f))
                .withEndAction {
                    if (!hardwareCardsActive) {
                        setLayerType(LAYER_TYPE_NONE, null)
                        invalidate()
                    }
                }
                .start()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            computeGlassOrigin(this, tmpLoc, hostLoc, originOut, live = true)
            glass.drawRect(this, canvas, glassBg, 0f, 0f, w, h, 24f * dens, originOut[0], originOut[1])
        }

        private fun animateGestureReturn() {
            returningFromSwipe = true
            needsLiveGlass = true
            setLayerType(LAYER_TYPE_NONE, null)
            animate().cancel()
            animate()
                .translationX(0f)
                .rotationY(0f)
                .rotation(0f)
                .alpha(restAlpha)
                .scaleX(restScaleX)
                .scaleY(restScaleY)
                .setDuration(400L)
                .setInterpolator(OvershootInterpolator(1.75f))
                .setUpdateListener { invalidate() }
                .withEndAction {
                    animate().setUpdateListener(null)
                    returningFromSwipe = false
                    needsLiveGlass = false
                    swipeOffsetX = 0f
                    updateCardTransforms()
                    invalidate()
                }
                .start()
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (isDismissing || expandedModal.isOpen) return false
            val cur = item ?: return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    animate().cancel()
                    animate().setUpdateListener(null)
                    returningFromSwipe = false
                    needsLiveGlass = true
                    setLayerType(LAYER_TYPE_NONE, null)
                    cardPtrId = ev.getPointerId(0)
                    cardDownX = ev.rawX - translationX
                    cardDownY = ev.rawY
                    swipeOffsetX = translationX
                    cardSwiping = false
                    lpFired = false
                    removeCallbacks(lpRunnable)
                    postDelayed(lpRunnable, 410L)
                    cardVt?.recycle()
                    cardVt = VelocityTracker.obtain().also {
                        val copy = MotionEvent.obtain(ev)
                        copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                        it.addMovement(copy)
                        copy.recycle()
                    }
                    animate().scaleX(restScaleX * 0.966f).scaleY(restScaleY * 0.964f)
                        .setDuration(115L).setUpdateListener { invalidate() }.start()
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    removeCallbacks(lpRunnable)
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    removeCallbacks(lpRunnable)
                    if (ev.getPointerId(ev.actionIndex) == cardPtrId) {
                        val next = if (ev.actionIndex == 0) 1 else 0
                        if (next < ev.pointerCount) {
                            cardDownX += ptrRawX(ev, next) - ptrRawX(ev, ev.actionIndex)
                            cardDownY += ptrRawY(ev, next) - ptrRawY(ev, ev.actionIndex)
                            cardPtrId = ev.getPointerId(next)
                            cardVt?.clear()
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (lpFired) return true
                    val idx = ev.findPointerIndex(cardPtrId)
                    if (idx < 0) return false
                    val copy = MotionEvent.obtain(ev)
                    copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                    cardVt?.addMovement(copy)
                    copy.recycle()

                    val dx = ptrRawX(ev, idx) - cardDownX
                    val dy = ptrRawY(ev, idx) - cardDownY
                    if (hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        removeCallbacks(lpRunnable)
                    }
                    if (!cardSwiping && abs(dx) > touchSlop * 1.1f && abs(dx) > abs(dy) * 1.1f) {
                        cardSwiping = true
                        setLayerType(LAYER_TYPE_NONE, null)
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (cardSwiping) {
                        swipeOffsetX = if (cur.isDismissible) dx else dx * 0.25f
                        translationX = swipeOffsetX
                        val norm = (abs(swipeOffsetX) / (width.coerceAtLeast(240) * 0.85f)).coerceIn(0f, 1f)
                        rotation = (swipeOffsetX / (width.coerceAtLeast(240))) * 2.5f
                        alpha = restAlpha * (1f - norm * 0.65f)
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(lpRunnable)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    cardVt?.computeCurrentVelocity(1000)
                    val vx = cardVt?.getXVelocity(cardPtrId) ?: 0f
                    cardVt?.recycle()
                    cardVt = null
                    cardPtrId = MotionEvent.INVALID_POINTER_ID

                    if (lpFired) {
                        lpFired = false
                        needsLiveGlass = false
                        return true
                    }
                    if (ev.actionMasked == MotionEvent.ACTION_CANCEL && !cardSwiping) {
                        animate().cancel()
                        animate().setUpdateListener(null)
                        needsLiveGlass = false
                        returningFromSwipe = false
                        scaleX = restScaleX
                        scaleY = restScaleY
                        alpha = restAlpha
                        updateCardTransforms()
                        invalidate()
                        return true
                    }

                    if (cardSwiping) {
                        cardSwiping = false
                        val thresh = max(86f * dens, width * 0.30f)
                        val shouldDismiss = cur.isDismissible && (abs(swipeOffsetX) > thresh || abs(vx) > 720f * dens)
                        if (shouldDismiss && ev.actionMasked == MotionEvent.ACTION_UP) {
                            onHaptic("pop")
                            val dir = if (abs(vx) > 200f) sign(vx) else sign(swipeOffsetX).let { if (it == 0f) 1f else it }
                            detachAndDismissCardImmediate(this, cur, dir, vx)
                        } else {
                            animateGestureReturn()
                        }
                    } else {
                        animateGestureReturn()
                        if (ev.actionMasked == MotionEvent.ACTION_UP &&
                            hypot(ev.rawX - cardDownX, ev.rawY - cardDownY) < touchSlop * 1.4f
                        ) {
                            onHaptic("tick")
                            if (cur.isSystem) {
                                onCardTapped(cur)
                            } else {
                                expanded = !expanded
                                NotificationBodyText.setLines(bodyText, if (expanded) {
                                    NotificationBodyText.SHADE_EXPANDED_LINES
                                } else {
                                    NotificationBodyText.SHADE_LINES
                                })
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

    // ─────────────── Haptic-Touch Long-Press Expanded Notification Popup ───────────────
    private inner class ShadeNotificationActionModal(context: Context) : FrameLayout(context) {
        private val morphStage: LinearLayout
        private val expandedCard: ExpandedGlassCard
        private val actionMenu: ActionMenuGlassCard
        private val backdropMatrix = Matrix()
        private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        private var activeItem: LockNotification? = null
        private val originRect = RectF()
        private var mProg = 0f
        private var mVel = 0f
        private var mTarget = 0f
        private var mRunning = false
        private var mLastNs = 0L
        private var mDragY = 0f
        private var mSwiping = false
        private var mPtrId = MotionEvent.INVALID_POINTER_ID
        private var mDownX = 0f
        private var mDownY = 0f
        private var mVt: VelocityTracker? = null
        private var mSafeTop = 0
        private var mSafeBot = 0

        val isOpen: Boolean
            get() = visibility == VISIBLE && (mTarget > 0.5f || mProg > 0.02f)

        private val modalSpring = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!mRunning) return
                val dt = if (mLastNs == 0L) 0.016f
                else ((frameTimeNanos - mLastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
                mLastNs = frameTimeNanos

                val opening = mTarget > 0.5f
                val omega = if (opening) 13.8f else 18.4f
                val zeta = if (opening) 0.56f else 0.88f
                val f = (mTarget - mProg) * (omega * omega) - mVel * (2f * zeta * omega)
                mVel += f * dt
                mProg = (mProg + mVel * dt).coerceIn(0f, 1.12f)

                applyModalTransform()
                invalidate()

                if (abs(mTarget - mProg) < 0.0025f && abs(mVel) < 0.018f) {
                    mProg = mTarget
                    mVel = 0f
                    mRunning = false
                    mLastNs = 0L
                    applyModalTransform()
                    morphStage.setLayerType(LAYER_TYPE_NONE, null)
                    if (!springRunning && !gapSpringRunning && !isInteractiveDragging) {
                        setCardsHardwareLayer(false)
                    }
                    invalidateGlass()
                    if (mTarget <= 0.005f) {
                        visibility = GONE
                        modalRecedeFrac = 0f
                        if (modalOnlyMode) {
                            modalOnlyMode = false
                            contentRoot.visibility = VISIBLE
                            this@NotificationShadeOverlayView.visibility = GONE
                        } else if (this@NotificationShadeOverlayView.visibility == VISIBLE) {
                            applyOpenProgressVisuals()
                        }
                    }
                } else {
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }

        override fun hasOverlappingRendering(): Boolean = false

        init {
            visibility = GONE
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
            isClickable = true
            isFocusable = true

            morphStage = object : LinearLayout(context) {
                override fun hasOverlappingRendering(): Boolean = false
            }.apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                clipToPadding = false
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                    leftMargin = (20f * dens).roundToInt()
                    rightMargin = (20f * dens).roundToInt()
                }
            }

            expandedCard = ExpandedGlassCard(context).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (14f * dens).roundToInt()
                }
            }
            actionMenu = ActionMenuGlassCard(context).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }

            morphStage.addView(expandedCard)
            morphStage.addView(actionMenu)
            addView(morphStage)

            setOnClickListener {
                onHaptic("tick")
                closeAnimated()
            }
        }

        fun applySafeInsets(top: Int, bot: Int) {
            mSafeTop = top
            mSafeBot = bot
            setPadding(0, mSafeTop + (18f * dens).roundToInt(), 0, mSafeBot + (18f * dens).roundToInt())
        }

        fun applyPalette(p: ControlCenterPalette) {
            invalidateGlass()
        }

        fun applyTheme(ink: Int, dim: Int, gBg: Int) {
            expandedCard.applyTheme(ink, dim, gBg)
            actionMenu.applyTheme(ink, dim, gBg)
        }

        fun invalidateGlass() {
            expandedCard.invalidate()
            actionMenu.invalidate()
            invalidate()
        }

        fun open(item: LockNotification, origin: RectF) {
            activeItem = item
            originRect.set(origin)
            mDragY = 0f
            mSwiping = false
            expandedCard.bind(item)
            actionMenu.bind(item)
            visibility = VISIBLE
            mTarget = 1f
            mVel = 1.6f
            actionMenu.alpha = 0f
            actionMenu.translationY = -14f * dens
            actionMenu.scaleX = 0.88f
            actionMenu.scaleY = 0.88f
            if (!modalOnlyMode) setCardsHardwareLayer(false)
            startModalSpring()
            post {
                if (visibility != VISIBLE || mTarget < 0.5f) return@post
                morphStage.setLayerType(LAYER_TYPE_NONE, null)
                invalidateGlass()
                actionMenu.animate().cancel()
                actionMenu.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(55L)
                    .setDuration(400L)
                    .setInterpolator(OvershootInterpolator(1.75f))
                    .setUpdateListener { actionMenu.invalidate() }
                    .start()
            }
        }

        fun closeAnimated(vy: Float = 0f) {
            if (visibility != VISIBLE) return
            mTarget = 0f
            actionMenu.animate().cancel()
            actionMenu.animate().setUpdateListener(null)
            if (abs(vy) > 100f * dens) {
                mVel = min(mVel, -(abs(vy) / (900f * dens)).coerceIn(0f, 2.5f))
            }
            if (!modalOnlyMode) setCardsHardwareLayer(false)
            morphStage.setLayerType(LAYER_TYPE_NONE, null)
            startModalSpring()
        }

        fun closeImmediate() {
            actionMenu.animate().cancel()
            actionMenu.animate().setUpdateListener(null)
            mRunning = false
            Choreographer.getInstance().removeFrameCallback(modalSpring)
            morphStage.setLayerType(LAYER_TYPE_NONE, null)
            mProg = 0f
            mVel = 0f
            mTarget = 0f
            modalRecedeFrac = 0f
            visibility = GONE
        }

        private fun startModalSpring() {
            morphStage.setLayerType(LAYER_TYPE_NONE, null)
            if (!mRunning) {
                mRunning = true
                mLastNs = 0L
                Choreographer.getInstance().postFrameCallback(modalSpring)
            }
        }

        private fun applyModalTransform() {
            val t = mProg.coerceIn(0f, 1.12f)
            val clamped = t.coerceIn(0f, 1f)
            val over = max(0f, t - 1f)
            val w = max(1, width).toFloat()
            val h = max(1, height).toFloat()
            val oCx = if (originRect.width() > 4f) originRect.centerX() else w * 0.5f
            val oCy = if (originRect.height() > 4f) originRect.centerY() else h * 0.5f
            val stageW = max(1f, morphStage.width.toFloat().takeIf { it > 10f } ?: (340f * dens))
            val stageH = max(1f, morphStage.height.toFloat().takeIf { it > 10f } ?: (260f * dens))
            val startScX = if (originRect.width() > 8f) (originRect.width() / stageW).coerceIn(0.45f, 0.96f) else 0.72f
            val startScY = if (originRect.height() > 8f) (originRect.height() / stageH).coerceIn(0.22f, 0.78f) else 0.42f
            val dragScale = (1f - abs(mDragY) / (780f * dens)).coerceIn(0.84f, 1f)

            morphStage.scaleX = ((startScX + (1f - startScX) * t) * dragScale * (1f - over * 0.025f)).coerceIn(0.25f, 1.10f)
            morphStage.scaleY = ((startScY + (1f - startScY) * t) * dragScale * (1f + over * 0.045f)).coerceIn(0.25f, 1.12f)
            morphStage.translationX = (oCx - w * 0.5f) * (1f - t)
            morphStage.translationY = (oCy - h * 0.5f) * (1f - t) + mDragY
            morphStage.alpha = (clamped / 0.25f).coerceIn(0f, 1f)

            val dragFade = (1f - (abs(mDragY) / (440f * dens)).coerceIn(0f, 0.7f))
            modalRecedeFrac = (clamped * dragFade).coerceIn(0f, 1f)
            if (!modalOnlyMode && this@NotificationShadeOverlayView.visibility == VISIBLE && this@NotificationShadeOverlayView.progress > 0.01f) {
                val recedeScale = 1f - 0.095f * modalRecedeFrac
                val recedeAlpha = (1f - 0.62f * modalRecedeFrac).coerceIn(0f, 1f)
                contentRoot.scaleX = recedeScale
                contentRoot.scaleY = recedeScale
                contentRoot.alpha = recedeAlpha
                // The list behind the popup is moving too; refresh its visible glass now,
                // not only when the close spring finally settles.
                refreshVisibleGlass()
            }
            invalidateGlass()
        }

        override fun onDraw(canvas: Canvas) {
            if (mProg <= 0.004f || width <= 0 || height <= 0) return
            val ease = (mProg.coerceIn(0f, 1f) * (1f - (abs(mDragY) / (460f * dens)).coerceIn(0f, 0.65f)))
                .let { it * it * (3f - 2f * it) }
            val blurBmp = backdrop.blurredBitmap
            if (blurBmp != null && !blurBmp.isRecycled) {
                val bw = max(1f, blurBmp.width.toFloat())
                val bh = max(1f, blurBmp.height.toFloat())
                val sc = max(width / bw, height / bh)
                backdropMatrix.reset()
                backdropMatrix.setScale(sc, sc)
                backdropMatrix.postTranslate((width - bw * sc) * 0.5f, (height - bh * sc) * 0.5f)
                blurPaint.alpha = (ease * 228f).roundToInt().coerceIn(0, 255)
                canvas.drawBitmap(blurBmp, backdropMatrix, blurPaint)
                blurPaint.alpha = 255
            }
            dimPaint.color = Color.argb((ease * 116f).roundToInt().coerceIn(0, 165), 0, 0, 0)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (visibility != VISIBLE) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mPtrId = ev.getPointerId(0)
                    mDownX = ev.rawX
                    mDownY = ev.rawY
                    mSwiping = false
                    mVt?.recycle()
                    mVt = VelocityTracker.obtain().also { it.addMovement(ev) }
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(mPtrId)
                    if (idx < 0) return false
                    mVt?.addMovement(ev)
                    val dy = ptrRawY(ev, idx) - mDownY
                    val dx = ptrRawX(ev, idx) - mDownX
                    if (abs(dy) > touchSlop * 1.4f && abs(dy) > abs(dx) * 1.25f) {
                        mSwiping = true
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mVt?.recycle()
                    mVt = null
                    mPtrId = MotionEvent.INVALID_POINTER_ID
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (visibility != VISIBLE) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mPtrId = ev.getPointerId(0)
                    mDownX = ev.rawX
                    mDownY = ev.rawY
                    mDragY = 0f
                    mSwiping = false
                    mVt?.recycle()
                    mVt = VelocityTracker.obtain().also { it.addMovement(ev) }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(mPtrId)
                    if (idx < 0) return true
                    mVt?.addMovement(ev)
                    val dy = ptrRawY(ev, idx) - mDownY
                    val dx = ptrRawX(ev, idx) - mDownX
                    if (!mSwiping && abs(dy) > touchSlop * 1.3f && abs(dy) > abs(dx) * 1.2f) {
                        mSwiping = true
                    }
                    if (mSwiping) {
                        mDragY = dy * 0.72f
                        applyModalTransform()
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mVt?.computeCurrentVelocity(1000)
                    val vy = mVt?.yVelocity ?: 0f
                    mVt?.recycle()
                    mVt = null
                    mPtrId = MotionEvent.INVALID_POINTER_ID
                    if (mSwiping) {
                        mSwiping = false
                        if (abs(mDragY) > 78f * dens || abs(vy) > 650f * dens) {
                            onHaptic("tick")
                            closeAnimated(vy)
                        } else {
                            ValueAnimator.ofFloat(mDragY, 0f).apply {
                                duration = 360L
                                interpolator = OvershootInterpolator(1.75f)
                                addUpdateListener { a ->
                                    mDragY = a.animatedValue as Float
                                    applyModalTransform()
                                }
                                start()
                            }
                        }
                    } else if (ev.actionMasked == MotionEvent.ACTION_UP &&
                        hypot((ev.rawX - mDownX).toDouble(), (ev.rawY - mDownY).toDouble()) < touchSlop * 1.4f
                    ) {
                        onHaptic("tick")
                        closeAnimated()
                    }
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        private inner class ExpandedGlassCard(context: Context) : FrameLayout(context) {
            private val glass = LiquidGlassCardHelper(
                backdrop = backdrop,
                perf = perf,
                radiusDp = 28f,
                bezelDp = 22f,
                thickDp = 16.5f,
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
            private val iconIv: ImageView
            private val appNameTv: TextView
            private val timeTv: TextView
            private val titleTv: TextView
            private val bodyTv: TextView
            private var gBg = Color.argb(66, 26, 30, 40)
            private val tmpLoc = IntArray(2)
            private val hostLoc = IntArray(2)
            private val originOut = FloatArray(2)

            override fun hasOverlappingRendering(): Boolean = false

            init {
                setWillNotDraw(false)
                isClickable = true
                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((18f * dens).roundToInt(), (16f * dens).roundToInt(), (18f * dens).roundToInt(), (18f * dens).roundToInt())
                }
                val topRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = LAYOUT_DIRECTION_LTR
                    layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = (12f * dens).roundToInt()
                    }
                }
                iconIv = ImageView(context).apply {
                    val sz = (44f * dens).roundToInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (12f * dens).roundToInt() }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: View, outline: android.graphics.Outline) {
                            outline.setRoundRect(0, 0, v.width, v.height, 12f * dens)
                        }
                    }
                }
                appNameTv = TextView(context).apply {
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                }
                timeTv = TextView(context).apply {
                    setTextColor(Color.argb(195, 255, 255, 255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                }
                topRow.addView(iconIv)
                topRow.addView(appNameTv)
                topRow.addView(timeTv)

                titleTv = TextView(context).apply {
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = (6f * dens).roundToInt()
                    }
                }
                bodyTv = TextView(context).apply {
                    setTextColor(Color.argb(226, 255, 255, 255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    maxLines = NotificationBodyText.EXPANDED_CARD_LINES
                    ellipsize = TextUtils.TruncateAt.END
                }
                col.addView(topRow)
                col.addView(titleTv)
                col.addView(bodyTv)
                addView(col)

                setOnClickListener {
                    val cur = activeItem ?: return@setOnClickListener
                    if (cur.isSystem) {
                        onHaptic("pop")
                        onCardTapped(cur)
                        closeAnimated()
                    }
                }
            }

            fun bind(n: LockNotification) {
                iconIv.setImageBitmap(hub.getAppIcon(n.packageName, (44f * dens).roundToInt()))
                appNameTv.text = n.appName
                timeTv.text = NotificationHub.formatRelativeTime(n.timestampMs)
                titleTv.text = n.title
                bodyTv.text = n.text
            }

            fun applyTheme(ink: Int, dim: Int, glassBg: Int) {
                gBg = glassBg
                appNameTv.setTextColor(ink)
                titleTv.setTextColor(ink)
                bodyTv.setTextColor(dim)
                timeTv.setTextColor(Color.argb(192, Color.red(ink), Color.green(ink), Color.blue(ink)))
                WallpaperInk.applyTextTree(this)
                invalidate()
            }

            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                if (w <= 1f || h <= 1f) return
                computeGlassOrigin(this, tmpLoc, hostLoc, originOut, live = true)
                glass.drawRect(this, canvas, gBg, 0f, 0f, w, h, 28f * dens, originOut[0], originOut[1])
            }
        }

        private inner class ActionMenuGlassCard(context: Context) : LinearLayout(context) {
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
            private val muteTitleTv: TextView
            private val muteSubTv: TextView
            private val closeTitleTv: TextView
            private val muteIcon: MenuGlyphView
            private val closeIcon: MenuGlyphView
            private var gBg = Color.argb(66, 26, 30, 40)
            private val tmpLoc = IntArray(2)
            private val hostLoc = IntArray(2)
            private val originOut = FloatArray(2)

            override fun hasOverlappingRendering(): Boolean = false

            init {
                orientation = VERTICAL
                setWillNotDraw(false)
                isClickable = true

                // Row 1: Mute this app ("كتم هذا التطبيق")
                val muteRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = LAYOUT_DIRECTION_RTL
                    setPadding((18f * dens).roundToInt(), (14f * dens).roundToInt(), (18f * dens).roundToInt(), (14f * dens).roundToInt())
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                }
                val muteTextCol = LinearLayout(context).apply {
                    orientation = VERTICAL
                    layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (12f * dens).roundToInt() }
                }
                muteTitleTv = TextView(context).apply {
                    text = "كتم هذا التطبيق"
                    setTextColor(0xFFFF6961.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }
                muteSubTv = TextView(context).apply {
                    setTextColor(Color.argb(188, 255, 255, 255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                }
                muteTextCol.addView(muteTitleTv)
                muteTextCol.addView(muteSubTv)
                muteIcon = MenuGlyphView(context, isMute = true).apply {
                    val sz = (24f * dens).roundToInt()
                    layoutParams = LayoutParams(sz, sz)
                }
                muteRow.addView(muteTextCol)
                muteRow.addView(muteIcon)
                muteRow.setOnClickListener {
                    val cur = activeItem ?: return@setOnClickListener
                    onHaptic("pop")
                    muteRow.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90L).withEndAction {
                        muteRow.animate().scaleX(1f).scaleY(1f).setDuration(240L).start()
                    }.start()
                    closeAnimated()
                    onMuteApp(cur)
                }

                val divider = View(context).apply {
                    setBackgroundColor(Color.argb(38, 255, 255, 255))
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, max(1, (0.7f * dens).roundToInt())).apply {
                        leftMargin = (16f * dens).roundToInt()
                        rightMargin = (16f * dens).roundToInt()
                    }
                }

                // Row 2: Close popup ("إغلاق")
                val closeRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = LAYOUT_DIRECTION_RTL
                    setPadding((18f * dens).roundToInt(), (15f * dens).roundToInt(), (18f * dens).roundToInt(), (15f * dens).roundToInt())
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                }
                closeTitleTv = TextView(context).apply {
                    text = "إغلاق"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (12f * dens).roundToInt() }
                }
                closeIcon = MenuGlyphView(context, isMute = false).apply {
                    val sz = (24f * dens).roundToInt()
                    layoutParams = LayoutParams(sz, sz)
                }
                closeRow.addView(closeTitleTv)
                closeRow.addView(closeIcon)
                closeRow.setOnClickListener {
                    onHaptic("tick")
                    closeAnimated()
                }

                addView(muteRow)
                addView(divider)
                addView(closeRow)
            }

            fun bind(n: LockNotification) {
                muteSubTv.text = "إيقاف إشعارات ${n.appName}"
            }

            fun applyTheme(ink: Int, dim: Int, glassBg: Int) {
                gBg = glassBg
                muteSubTv.setTextColor(dim)
                closeTitleTv.setTextColor(ink)
                closeIcon.setTintColor(ink)
                WallpaperInk.applyTextTree(this)
                invalidate()
            }

            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                if (w <= 1f || h <= 1f) return
                computeGlassOrigin(this, tmpLoc, hostLoc, originOut, live = true)
                glass.drawRect(this, canvas, gBg, 0f, 0f, w, h, 24f * dens, originOut[0], originOut[1])
            }
        }

        private inner class MenuGlyphView(context: Context, private val isMute: Boolean) : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                strokeWidth = 2.0f * dens
                color = if (isMute) 0xFFFF6961.toInt() else Color.WHITE
            }
            private val bellPath = Path()

            fun setTintColor(col: Int) {
                if (!isMute) {
                    p.color = col
                    invalidate()
                }
            }

            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                val cx = w * 0.5f
                val cy = h * 0.5f
                if (isMute) {
                    val r = min(w, h) * 0.34f
                    bellPath.reset()
                    bellPath.moveTo(cx - r * 0.85f, cy + r * 0.48f)
                    bellPath.lineTo(cx - r * 0.58f, cy + r * 0.16f)
                    bellPath.lineTo(cx - r * 0.58f, cy - r * 0.25f)
                    bellPath.quadTo(cx - r * 0.58f, cy - r * 0.88f, cx, cy - r * 0.88f)
                    bellPath.quadTo(cx + r * 0.58f, cy - r * 0.88f, cx + r * 0.58f, cy - r * 0.25f)
                    bellPath.lineTo(cx + r * 0.58f, cy + r * 0.16f)
                    bellPath.lineTo(cx + r * 0.85f, cy + r * 0.48f)
                    bellPath.close()
                    canvas.drawPath(bellPath, p)
                    canvas.drawArc(cx - r * 0.28f, cy + r * 0.48f, cx + r * 0.28f, cy + r * 0.88f, 0f, 180f, false, p)
                    canvas.drawLine(cx - r * 0.92f, cy - r * 0.82f, cx + r * 0.92f, cy + r * 0.82f, p)
                } else {
                    val r = min(w, h) * 0.26f
                    canvas.drawLine(cx - r, cy - r, cx + r, cy + r, p)
                    canvas.drawLine(cx + r, cy - r, cx - r, cy + r, p)
                }
            }
        }
    }
}
