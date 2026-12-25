package com.oclock.liquidglass

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full-featured, wallpaper-adaptive, rubbery iOS 18/26 Liquid Glass Control Center Overlay:
 * - Interactive 1:1 top-right pull-down appear & swipe-up/tap disappear via Choreographer springs.
 * - Wallpaper-adaptive tinted Liquid Glass refraction + fading white inner specular highlight.
 * - Real device controls (Brightness + Night Shift, Multi-stream Volume, Torch + 4-level strength,
 *   Wi-Fi, Bluetooth, Cellular, Airplane, Hotspot, Location, Rotation Lock, Mute/Ringer, Focus/DND,
 *   Battery, Live Timer, Camera, Calculator, Keep Awake, Media playback & seek).
 * - Long-press any tile to expand smoothly into full-screen interactive controls.
 * - Edit mode (+ button or long-press empty space): resize ANY tile's width & height via curved corner grip,
 *   drag-to-reorder, add/remove controls from gallery, and customize overall panel width & tile height.
 * - Right-edge page rail (Main Grid ♥, Media ♪, Connectivity 📡).
 */
@SuppressLint("ClickableViewAccessibility")
class ControlCenterOverlayView(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor,
    private val bridge: ControlDeviceBridge,
    private val media: MediaController,
    private val ccConfig: ControlCenterConfig,
    private val onSaveConfig: () -> Unit,
    private val onProgressChanged: (Float) -> Unit,
    private val onClosed: () -> Unit,
    private val onHaptic: (String) -> Unit
) : FrameLayout(context) {

    /**
     * v1.9.92: computed once, for the orientation this panel was built in — the controller
     * rebuilds the panel views on rotation. A per-draw dp unit mixed landscape and portrait
     * metrics inside one layout, which is what produced oversized, overlapping tiles.
     */
    private val dens: Float = OverlayBackdropPolicy.panelDensity(
        density = resources.displayMetrics.density,
        windowWidthPx = windowBoundsPx().width(),
        windowHeightPx = windowBoundsPx().height(),
        landscapeOrientation = resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
    )

    private fun windowBoundsPx(): android.graphics.Rect {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            val bounds = runCatching { wm?.currentWindowMetrics?.bounds }.getOrNull()
            if (bounds != null && !bounds.isEmpty) return android.graphics.Rect(bounds)
        }
        val metrics = resources.displayMetrics
        return android.graphics.Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }
    private val iconDrawer = ControlIconDrawer(dens)
    private var palette = ControlCenterTheme.fromBitmap(null)
    private val handler = Handler(Looper.getMainLooper())

    private var safeTopPx = 0
    private var safeBottomPx = 0
    private var lastShellW = 0
    private var lastShellH = 0

    // Open/close spring state (0 = hidden, 1 = fully open)
    var progress = 0f
        private set
    private var targetProg = 0f
    private var progVel = 0f
    private var springRunning = false
    private var lastFrameNs = 0L
    private var isInteractiveDragging = false
    private var isClosingMotion = false
    private var hardwareCascadeActive = false
    private var modalRecedeFrac = 0f

    val isOpen: Boolean
        get() = visibility == VISIBLE && (targetProg > 0.5f || progress > 0.02f)

    // Page navigation: 0 = Main Grid (♥), 1 = Media (♪), 2 = Connectivity (📡)
    private var currentPage = 0
    private var pageAnimFrac = 0f
    private var targetPageFrac = 0f
    private var pageVel = 0f
    private var pageSpringRunning = false
    private var lastPageNs = 0L
    private var isPageDragging = false

    // Edit Mode state
    var isEditMode = false
        private set
    private var jigglePhase = 0f
    private var jiggleRunning = false
    private var lastJiggleNs = 0L

    // Backdrop drawing
    private var liveAppBackdrop = false
    private val wallMatrix = Matrix()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // UI layers
    private val headerBar: FrameLayout
    private val addBtn: HeaderGlassCircleBtn
    private val headerHintPill: TextView
    private val powerBtn: HeaderGlassCircleBtn
    private val pageRail: VerticalPageRailView

    private val pageHost: FrameLayout
    private val gridScroll: RubberyGridScrollView
    private val gridCanvas: ControlGridContainer
    private val mediaPageView: DedicatedMediaPageView
    private val connectivityPageView: DedicatedConnectivityPageView

    // Edit bottom customization dock & Add Control sheet
    private val editDock: EditCustomizeDock
    private val addGalleryOverlay: AddControlGalleryOverlay
    private val expandedModal: ControlCenterExpandedModal

    // Cached media state
    private var curTrack: TrackInfo = AppConstants.QUEUE[0]
    private var curArt: Bitmap? = null
    private var curPlaying = false
    private var curPosSec = 0.0
    private var curDurSec = 1.0
    private var lastSyncedSongId = ""
    private var pendingSkipDir = 1
    private val tmpWinLoc = IntArray(2)
    private val tmpHostLoc = IntArray(2)

    // Dismiss swipe tracking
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
            val omega = if (opening) 15.2f else 19.2f
            val zeta = if (opening) 0.78f else 0.96f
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
                setTileCascadeHardwareLayer(false)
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

    private val pageSpringCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!pageSpringRunning) return
            val dt = if (lastPageNs == 0L) 0.016f
            else ((frameTimeNanos - lastPageNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            lastPageNs = frameTimeNanos

            val omega = 12.6f
            val zeta = 0.62f
            val f = (targetPageFrac - pageAnimFrac) * (omega * omega) - pageVel * (2f * zeta * omega)
            pageVel += f * dt
            pageAnimFrac = (pageAnimFrac + pageVel * dt).coerceIn(-0.24f, 2.24f)
            applyPageTransforms()

            if (abs(targetPageFrac - pageAnimFrac) < 0.002f && abs(pageVel) < 0.012f) {
                pageAnimFrac = targetPageFrac
                pageVel = 0f
                pageSpringRunning = false
                lastPageNs = 0L
                applyPageTransforms()
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private val jiggleCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!jiggleRunning || !isEditMode || visibility != VISIBLE) {
                jiggleRunning = false
                return
            }
            val dt = if (lastJiggleNs == 0L) 0.016f
            else ((frameTimeNanos - lastJiggleNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            lastJiggleNs = frameTimeNanos
            jigglePhase += dt * 11.5f
            gridCanvas.applyEditJiggle(jigglePhase)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val periodicRefresh = object : Runnable {
        override fun run() {
            if (visibility == VISIBLE && progress > 0.25f) {
                refreshTileStates()
                handler.postDelayed(this, 1100L)
            }
        }
    }

    init {
        setWillNotDraw(false)
        layoutDirection = LAYOUT_DIRECTION_LTR
        clipChildren = false
        clipToPadding = false
        visibility = GONE
        isClickable = true
        isFocusable = true

        pageHost = SectionPagerHost(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(pageHost)

        gridCanvas = ControlGridContainer(context)
        gridScroll = RubberyGridScrollView(context).apply {
            clipChildren = false
            clipToPadding = false
            addView(gridCanvas, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        pageHost.addView(gridScroll)

        mediaPageView = DedicatedMediaPageView(context).apply {
            visibility = GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        pageHost.addView(mediaPageView)

        connectivityPageView = DedicatedConnectivityPageView(context).apply {
            visibility = GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        pageHost.addView(connectivityPageView)

        // Header bar (+ Edit on top-left, Power/Lock on top-right)
        headerBar = FrameLayout(context).apply {
            layoutDirection = LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt(), Gravity.TOP)
        }
        addBtn = HeaderGlassCircleBtn(context, isPlus = true).apply {
            layoutParams = LayoutParams((36f * dens).roundToInt(), (36f * dens).roundToInt(), Gravity.START or Gravity.CENTER_VERTICAL)
            setOnClickListener {
                onHaptic("pop")
                toggleEditMode()
            }
        }
        headerHintPill = TextView(context).apply {
            text = "مركز التحكم"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding((14f * dens).roundToInt(), (6f * dens).roundToInt(), (14f * dens).roundToInt(), (6f * dens).roundToInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(44, 255, 255, 255))
                cornerRadius = 999f
                setStroke((0.8f * dens).roundToInt(), Color.argb(46, 255, 255, 255))
            }
            alpha = 0f
            visibility = GONE
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            setOnClickListener {
                if (isEditMode) {
                    onHaptic("pop")
                    setEditMode(false)
                }
            }
        }
        powerBtn = HeaderGlassCircleBtn(context, isPlus = false).apply {
            layoutParams = LayoutParams((36f * dens).roundToInt(), (36f * dens).roundToInt(), Gravity.END or Gravity.CENTER_VERTICAL)
            setOnClickListener {
                onHaptic("heavy")
                closeAnimated {
                    bridge.lockDeviceScreen()
                }
            }
        }
        headerBar.addView(addBtn)
        headerBar.addView(headerHintPill)
        headerBar.addView(powerBtn)
        addView(headerBar)

        // Right-edge vertical iOS page rail (♥ Main, ♪ Media, 📡 Connectivity)
        pageRail = VerticalPageRailView(context).apply {
            layoutParams = LayoutParams((34f * dens).roundToInt(), LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = (6f * dens).roundToInt()
            }
        }
        addView(pageRail)

        // Bottom Edit Mode customization dock
        editDock = EditCustomizeDock(context).apply {
            visibility = GONE
            alpha = 0f
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        }
        addView(editDock)

        // Add Control gallery sheet
        addGalleryOverlay = AddControlGalleryOverlay(context).apply {
            visibility = GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(addGalleryOverlay)

        // Long-Press Haptic Touch Expanded Detail Modal
        expandedModal = ControlCenterExpandedModal(
            context = context,
            backdrop = backdrop,
            perf = perf,
            bridge = bridge,
            media = media,
            iconDrawer = iconDrawer,
            onModalProgressChanged = { frac ->
                modalRecedeFrac = frac.coerceIn(0f, 1f)
                applyOpenProgressVisuals()
            },
            onRequestRefreshTiles = {
                refreshTileStates()
                connectivityPageView.refresh()
                mediaPageView.syncMedia(curTrack, curArt, curPlaying, curPosSec, curDurSec)
            },
            onCloseHostControlCenter = { closeImmediate() },
            onHaptic = onHaptic
        ).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(expandedModal)

        bridge.setTimerTickListener {
            refreshTimerTilesOnly()
            expandedModal.notifyTimerTick()
        }

        gridCanvas.rebuildTileViews()
    }

    fun applySafeInsets(topPx: Int, bottomPx: Int) {
        safeTopPx = topPx
        safeBottomPx = bottomPx
        updateLayoutMargins()
    }

    fun applyWallpaperPalette(bmp: Bitmap?) {
        palette = ControlCenterTheme.fromBitmap(bmp)
        addBtn.invalidate()
        powerBtn.invalidate()
        pageRail.invalidate()
        gridCanvas.refreshPalette()
        mediaPageView.refreshPalette()
        connectivityPageView.refreshPalette()
        editDock.refreshPalette()
        addGalleryOverlay.refreshPalette()
        expandedModal.applyPalette(palette)
        invalidate()
    }

    fun refreshGlass() {
        if (visibility != VISIBLE) return
        addBtn.invalidate()
        powerBtn.invalidate()
        gridCanvas.invalidateAllTiles()
        mediaPageView.invalidateGlass()
        connectivityPageView.invalidateGlass()
        if (editDock.visibility == VISIBLE) editDock.refreshPalette()
        if (addGalleryOverlay.isOpen) addGalleryOverlay.refreshPalette()
        if (expandedModal.isOpen) expandedModal.invalidate()
        invalidate()
    }

    fun syncMediaState(track: TrackInfo, art: Bitmap?, playing: Boolean, posSec: Double, durSec: Double) {
        val songId = "${track.contentUri}|${track.title}|${track.artist}"
        val songChanged = lastSyncedSongId.isNotEmpty() && songId != lastSyncedSongId
        lastSyncedSongId = songId
        val dir = pendingSkipDir
        curTrack = track
        curArt = art
        curPlaying = playing
        curPosSec = posSec
        curDurSec = durSec
        gridCanvas.syncMediaTiles(track, art, playing, songChanged, dir)
        mediaPageView.syncMedia(track, art, playing, posSec, durSec, songChanged, dir)
        expandedModal.syncMediaState(track, art, playing, posSec, durSec, songChanged, dir)
        if (songChanged) pendingSkipDir = 1
    }

    fun refreshTileStates(animate: Boolean = true) {
        gridCanvas.refreshAllTileStates(animate)
        connectivityPageView.refresh()
        mediaPageView.refreshVolumeSlider()
    }

    private fun refreshTimerTilesOnly() {
        gridCanvas.refreshType(ControlType.TIMER)
    }

    private fun updateLayoutMargins() {
        val barTop = safeTopPx + (32f * dens).roundToInt()
        (headerBar.layoutParams as LayoutParams).apply {
            topMargin = barTop
            leftMargin = (18f * dens).roundToInt()
            rightMargin = (18f * dens).roundToInt()
        }
        val gridTopPad = barTop + (50f * dens).roundToInt()
        val dockExtra = if (isEditMode) max((186f * dens).roundToInt(), editDock.height + (18f * dens).roundToInt()) else (34f * dens).roundToInt()
        val gridBotPad = safeBottomPx + dockExtra
        gridScroll.setPadding(0, gridTopPad, 0, gridBotPad)
        // v1.9.95: in landscape the dedicated pages stretched their rows across the whole screen
        // (reported with screenshots). They are now a centred, iPhone-sized column; portrait is
        // untouched because the inset is zero there.
        val landscape = lastShellH in 1 until lastShellW
        val hostW = (lastShellW.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
        val maxColumn = min(520f * dens, hostW - (48f * dens)).coerceAtLeast(240f * dens)
        val sidePad = if (landscape) ((hostW - maxColumn) / 2f).coerceAtLeast(0f).roundToInt() else 0
        mediaPageView.setPadding(sidePad, gridTopPad, sidePad, safeBottomPx + (28f * dens).roundToInt())
        connectivityPageView.setPadding(sidePad, gridTopPad, sidePad, safeBottomPx + (28f * dens).roundToInt())
        editDock.updateSafeBottom(safeBottomPx)
        headerBar.requestLayout()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && (w != oldw || h != oldh)) {
            lastShellW = w
            lastShellH = h
            // v1.9.95: the page column depends on the landscape/portrait split.
            updateLayoutMargins()
            gridCanvas.relayoutGrid(animated = false)
        }
    }

    // ──────────────── Open / Close / Interactive Pull ────────────────
    fun setInteractiveProgress(rawP: Float) {
        val effP = if (rawP <= 1f) rawP.coerceIn(0f, 1f) else (1f + (rawP - 1f) * 0.20f).coerceIn(1f, 1.08f)
        if (visibility != VISIBLE && effP > 0.001f) {
            prepareOpenSession()
        }
        if (springRunning) {
            springRunning = false
            Choreographer.getInstance().removeFrameCallback(openSpringCallback)
        }
        isInteractiveDragging = true
        isClosingMotion = false
        setTileCascadeHardwareLayer(false)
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
        progVel = max(progVel, (vyPxPerSec / (1050f * dens)).coerceIn(0f, 1.8f))
        setTileCascadeHardwareLayer(false)
        startOpenSpring()
    }

    fun closeAnimated(vyPxPerSec: Float = 0f, onDone: (() -> Unit)? = null) {
        if (visibility != VISIBLE) {
            onDone?.invoke()
            return
        }
        if (expandedModal.isOpen) expandedModal.close()
        if (addGalleryOverlay.isOpen) addGalleryOverlay.close()
        if (isEditMode) setEditMode(false)
        isClosingMotion = true
        targetProg = 0f
        if (vyPxPerSec < -100f * dens) {
            progVel = min(progVel, (vyPxPerSec / (880f * dens)).coerceIn(-2.8f, 0f))
        }
        pendingCloseAction = onDone
        setTileCascadeHardwareLayer(true)
        startOpenSpring()
    }

    fun closeImmediate() {
        springRunning = false
        Choreographer.getInstance().removeFrameCallback(openSpringCallback)
        progress = 0f
        targetProg = 0f
        progVel = 0f
        setTileCascadeHardwareLayer(false)
        finishCloseCleanup()
    }

    fun handleBackPressed(): Boolean {
        if (visibility != VISIBLE) return false
        return when {
            addGalleryOverlay.isOpen -> {
                addGalleryOverlay.close()
                true
            }
            expandedModal.isOpen -> {
                expandedModal.close()
                true
            }
            isEditMode -> {
                setEditMode(false)
                true
            }
            currentPage != 0 -> {
                switchToPage(0)
                true
            }
            else -> {
                closeAnimated()
                true
            }
        }
    }

    private var pendingCloseAction: (() -> Unit)? = null
    private var openLayoutRefreshArmed = false

    private fun prepareOpenSession() {
        visibility = VISIBLE
        modalRecedeFrac = 0f
        currentPage = 0
        pageAnimFrac = 0f
        targetPageFrac = 0f
        setTileCascadeHardwareLayer(false)
        applyPageTransforms()
        updateLayoutMargins()
        refreshTileStates(animate = false)
        gridCanvas.relayoutGrid(animated = false)
        refreshGlass()
        if (!openLayoutRefreshArmed) {
            openLayoutRefreshArmed = true
            gridScroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View, left: Int, top: Int, right: Int, bottom: Int,
                    oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
                ) {
                    gridScroll.removeOnLayoutChangeListener(this)
                    openLayoutRefreshArmed = false
                    if (visibility == VISIBLE) {
                        gridCanvas.relayoutGrid(animated = false)
                        refreshGlass()
                    }
                }
            })
        }
        post { if (visibility == VISIBLE) refreshGlass() }
        handler.removeCallbacks(periodicRefresh)
        handler.postDelayed(periodicRefresh, 1100L)
    }

    private fun finishCloseCleanup() {
        handler.removeCallbacks(periodicRefresh)
        isClosingMotion = false
        modalRecedeFrac = 0f
        gridScroll.scrollY = 0
        setEditMode(false)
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

    private fun setTileCascadeHardwareLayer(enable: Boolean) {
        if (hardwareCascadeActive == enable) return
        hardwareCascadeActive = enable
        gridCanvas.setTilesHardwareLayer(enable)
    }

    private fun applyOpenProgressVisuals() {
        val raw = progress
        val clamped = raw.coerceIn(0f, 1f)
        val overshoot = max(0f, raw - 1f)
        val recedeScale = 1f - 0.16f * modalRecedeFrac
        val recedeAlpha = (1f - modalRecedeFrac * 1.45f).coerceIn(0f, 1f)

        // Header glides down smoothly from top-right & recedes cleanly when modal expands
        val headT = if (isClosingMotion) clamped else (clamped / 0.72f).coerceIn(0f, 1f)
        val headEase = headT * headT * (3f - 2f * headT)
        headerBar.translationY = -(1f - headEase) * 28f * dens + overshoot * 10f * dens
        headerBar.scaleX = recedeScale * (0.94f + 0.06f * headEase)
        headerBar.scaleY = recedeScale * (0.94f + 0.06f * headEase + overshoot * 0.02f)
        headerBar.alpha = (headT / 0.45f).coerceIn(0f, 1f) * recedeAlpha
        addBtn.invalidate()
        powerBtn.invalidate()

        // Page rail enters smoothly from right & recedes when modal expands
        pageRail.translationX = (1f - headEase) * 20f * dens - overshoot * 4f * dens
        pageRail.scaleX = recedeScale
        pageRail.scaleY = recedeScale * (1f + overshoot * 0.02f)
        pageRail.alpha = if (isEditMode) 0f else ((clamped - 0.12f) / 0.88f).coerceIn(0f, 1f) * recedeAlpha
        if (pageRail.alpha > 0.01f) pageRail.invalidate()

        // Staggered diagonal top-right elastic wave on open, cohesive upward glide on close
        gridCanvas.applyOpenCascade(raw)

        // PageHost scales down cleanly when Haptic-Touch modal is open (true iOS recede!)
        val pageOpenScale = if (currentPage != 0) 0.90f + 0.10f * clamped else 1f
        val pageOpenAlpha = if (currentPage != 0) clamped else 1f
        pageHost.alpha = pageOpenAlpha * recedeAlpha
        pageHost.scaleX = pageOpenScale * recedeScale
        pageHost.scaleY = pageOpenScale * recedeScale
        if (currentPage == 1) mediaPageView.invalidateGlass()
        if (currentPage == 2) connectivityPageView.invalidateGlass()

        onProgressChanged(clamped)
        invalidate()
    }

    // ──────────────── Multi-Page Rail & Rubbery Section Switching ────────────────
    fun switchToPage(pageIdx: Int, initialVel: Float = 0f) {
        val next = pageIdx.coerceIn(0, 2)
        if (isEditMode && next != 0) setEditMode(false)
        isPageDragging = false
        val prev = currentPage
        currentPage = next
        targetPageFrac = next.toFloat()
        if (abs(initialVel) > 0.01f) {
            pageVel = initialVel
        } else if (next != prev) {
            pageVel = (next - prev).toFloat() * 1.85f
        }
        mediaPageView.visibility = VISIBLE
        connectivityPageView.visibility = VISIBLE
        gridScroll.visibility = VISIBLE
        pageRail.invalidate()
        if (!pageSpringRunning) {
            pageSpringRunning = true
            lastPageNs = 0L
            Choreographer.getInstance().postFrameCallback(pageSpringCallback)
        }
    }

    private fun setInteractivePageFrac(rawFrac: Float) {
        val eff = when {
            rawFrac < 0f -> rawFrac * 0.28f
            rawFrac > 2f -> 2f + (rawFrac - 2f) * 0.28f
            else -> rawFrac
        }.coerceIn(-0.22f, 2.22f)
        if (pageSpringRunning) {
            pageSpringRunning = false
            Choreographer.getInstance().removeFrameCallback(pageSpringCallback)
        }
        isPageDragging = true
        pageAnimFrac = eff
        pageVel = 0f
        applyPageTransforms()
    }

    private fun applyPageTransforms() {
        val h = max(400f, height.toFloat())
        val f = pageAnimFrac
        val velStretch = if (isPageDragging) 0f else (abs(pageVel) * 0.015f).coerceIn(0f, 0.045f)

        val p0Dist = f
        val p1Dist = f - 1f
        val p2Dist = f - 2f

        gridScroll.translationY = -p0Dist * h * 0.56f
        gridScroll.alpha = (1f - abs(p0Dist) * 1.24f).coerceIn(0f, 1f)
        val s0 = (1f - abs(p0Dist) * 0.10f).coerceIn(0.86f, 1f)
        gridScroll.scaleX = s0 * (1f - velStretch * 0.35f)
        gridScroll.scaleY = s0 * (1f + velStretch)
        gridScroll.visibility = if (gridScroll.alpha > 0.02f) VISIBLE else GONE

        mediaPageView.translationY = -p1Dist * h * 0.56f
        mediaPageView.alpha = (1f - abs(p1Dist) * 1.24f).coerceIn(0f, 1f)
        val s1 = (1f - abs(p1Dist) * 0.10f).coerceIn(0.86f, 1f)
        mediaPageView.scaleX = s1 * (1f - velStretch * 0.35f)
        mediaPageView.scaleY = s1 * (1f + velStretch)
        mediaPageView.visibility = if (mediaPageView.alpha > 0.02f) VISIBLE else GONE
        if (mediaPageView.visibility == VISIBLE) mediaPageView.invalidateGlass()

        connectivityPageView.translationY = -p2Dist * h * 0.56f
        connectivityPageView.alpha = (1f - abs(p2Dist) * 1.24f).coerceIn(0f, 1f)
        val s2 = (1f - abs(p2Dist) * 0.10f).coerceIn(0.86f, 1f)
        connectivityPageView.scaleX = s2 * (1f - velStretch * 0.35f)
        connectivityPageView.scaleY = s2 * (1f + velStretch)
        connectivityPageView.visibility = if (connectivityPageView.alpha > 0.02f) VISIBLE else GONE
        if (connectivityPageView.visibility == VISIBLE) connectivityPageView.invalidateGlass()

        pageRail.invalidate()
    }

    private inner class SectionPagerHost(context: Context) : FrameLayout(context) {
        private var ptrId = MotionEvent.INVALID_POINTER_ID
        private var downX = 0f
        private var downY = 0f
        private var startFrac = 0f
        private var paging = false
        private var vt: VelocityTracker? = null

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (expandedModal.isOpen || addGalleryOverlay.isOpen || isEditMode || currentPage == 0) {
                return false
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ptrId = ev.getPointerId(0)
                    downX = ev.rawX
                    downY = ev.rawY
                    startFrac = pageAnimFrac
                    paging = false
                    vt?.recycle()
                    vt = VelocityTracker.obtain().also {
                        val copy = MotionEvent.obtain(ev)
                        copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                        it.addMovement(copy)
                        copy.recycle()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (downY >= this@ControlCenterOverlayView.height - safeBottomPx - 56f * dens) return false
                    val idx = ev.findPointerIndex(ptrId)
                    if (idx < 0) return false
                    val rx = ptrRawX(ev, idx)
                    val ry = ptrRawY(ev, idx)
                    val dx = rx - downX
                    val dy = ry - downY
                    if (abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.15f) {
                        val canScrollPage2 = currentPage == 2 && connectivityPageView.canScrollVertically(if (dy < 0) 1 else -1)
                        if (!canScrollPage2) {
                            paging = true
                            startFrac = pageAnimFrac
                            downY = ry
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.recycle()
                    vt = null
                    paging = false
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (currentPage == 0 && !paging) return super.onTouchEvent(ev)
            vt?.let {
                val copy = MotionEvent.obtain(ev)
                copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                it.addMovement(copy)
                copy.recycle()
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ptrId = ev.getPointerId(0)
                    downX = ev.rawX
                    downY = ev.rawY
                    startFrac = pageAnimFrac
                    paging = false
                    vt?.recycle()
                    vt = VelocityTracker.obtain().also {
                        val copy = MotionEvent.obtain(ev)
                        copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                        it.addMovement(copy)
                        copy.recycle()
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(ptrId)
                    val ry = if (idx >= 0) ptrRawY(ev, idx) else ev.rawY
                    val rx = if (idx >= 0) ptrRawX(ev, idx) else ev.rawX
                    if (!paging) {
                        val dy = ry - downY
                        val dx = rx - downX
                        if (abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.15f) {
                            paging = true
                            startFrac = pageAnimFrac
                            downY = ry
                        } else {
                            return true
                        }
                    }
                    val travel = max(240f * dens, height * 0.44f)
                    val deltaFrac = (downY - ry) / travel
                    setInteractivePageFrac(startFrac + deltaFrac)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    val wasPaging = paging
                    paging = false
                    ptrId = MotionEvent.INVALID_POINTER_ID
                    if (wasPaging) {
                        val travel = max(240f * dens, height * 0.44f)
                        val fracVel = -vy / travel
                        val projected = (pageAnimFrac + fracVel * 0.14f).roundToInt().coerceIn(0, 2)
                        onHaptic("tick")
                        switchToPage(projected, initialVel = fracVel.coerceIn(-4f, 4f))
                        return true
                    } else if (!isEditMode && ev.actionMasked == MotionEvent.ACTION_UP &&
                        abs(ev.rawY - downY) < touchSlop && abs(ev.rawX - downX) < touchSlop
                    ) {
                        onHaptic("tick")
                        closeAnimated()
                        return true
                    }
                }
            }
            return super.onTouchEvent(ev)
        }
    }

    // ──────────────── Edit Mode (Width, Height, Content) ────────────────
    fun toggleEditMode() {
        setEditMode(!isEditMode)
    }

    fun setEditMode(enable: Boolean) {
        if (isEditMode == enable) return
        if (enable && currentPage != 0) switchToPage(0)
        isEditMode = enable
        addBtn.setEditActive(enable)
        pageRail.visibility = if (enable) GONE else VISIBLE

        headerHintPill.text = if (enable) "✓ تم — اسحب زاوية أي عنصر للتخصيص" else "مركز التحكم"
        headerHintPill.visibility = if (enable) VISIBLE else GONE
        headerHintPill.animate().cancel()
        headerHintPill.animate().alpha(if (enable) 1f else 0f).setDuration(220L).start()

        if (enable) {
            editDock.syncFromConfig()
            editDock.visibility = VISIBLE
            editDock.translationY = 120f * dens
            editDock.alpha = 0f
            editDock.animate().translationY(0f).alpha(1f).setDuration(300L).setInterpolator(OvershootInterpolator(1.1f)).start()
            editDock.post { if (isEditMode) updateLayoutMargins() }
            if (!jiggleRunning) {
                jiggleRunning = true
                lastJiggleNs = 0L
                Choreographer.getInstance().postFrameCallback(jiggleCallback)
            }
        } else {
            editDock.animate().translationY(120f * dens).alpha(0f).setDuration(220L).withEndAction {
                if (!isEditMode) editDock.visibility = GONE
            }.start()
            jiggleRunning = false
            gridCanvas.clearEditJiggle()
            onSaveConfig()
        }
        updateLayoutMargins()
        gridCanvas.setEditModeVisuals(enable)
    }

    fun setLiveAppBackdrop(enabled: Boolean) {
        if (liveAppBackdrop == enabled) return
        liveAppBackdrop = enabled
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (progress <= 0.002f || width <= 0 || height <= 0) return
        val ease = progress.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        // v1.9.92: the owner's wallpaper is the layer everywhere, over another app too.
        val blurBmp = backdrop.blurredBitmap ?: backdrop.wallBitmap
        if (blurBmp != null) {
            val bw = max(1f, blurBmp.width.toFloat())
            val bh = max(1f, blurBmp.height.toFloat())
            val sc = max(width / bw, height / bh)
            wallMatrix.reset()
            wallMatrix.setScale(sc, sc)
            wallMatrix.postTranslate((width - bw * sc) * 0.5f, (height - bh * sc) * 0.5f)
            bgPaint.alpha = (ease * 228f).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(blurBmp, wallMatrix, bgPaint)
            bgPaint.alpha = 255
        }
        // The scrim only carries the layer when no wallpaper bitmap exists at all.
        val baseScrimA = OverlayBackdropPolicy.scrimAlpha(
            Color.alpha(palette.scrimColor),
            blurBmp != null && !blurBmp.isRecycled
        )
        val effA = (baseScrimA * ease).roundToInt().coerceIn(0, 220)
        scrimPaint.color = Color.argb(
            effA,
            Color.red(palette.scrimColor),
            Color.green(palette.scrimColor),
            Color.blue(palette.scrimColor)
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
    }

    // Touch handling for swipe-up dismiss from bottom/empty areas
    private fun ptrRawY(ev: MotionEvent, idx: Int): Float = ev.getY(idx) + (ev.rawY - ev.y)
    private fun ptrRawX(ev: MotionEvent, idx: Int): Float = ev.getX(idx) + (ev.rawX - ev.x)

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (expandedModal.isOpen || addGalleryOverlay.isOpen || isEditMode) return false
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
                val dy = ptrRawY(ev, idx) - dismissDownY
                val dx = ptrRawX(ev, idx) - dismissDownX
                // Bottom home-bar area swipe-up always dismisses Control Center
                val inBottomDismissZone = dismissDownY >= height - safeBottomPx - 56f * dens
                if (inBottomDismissZone && -dy > touchSlop && -dy > abs(dx) * 1.1f) {
                    dismissingUp = true
                    dismissStartY = ptrRawY(ev, idx)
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
        if (expandedModal.isOpen || addGalleryOverlay.isOpen) return super.onTouchEvent(ev)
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
                if (!dismissingUp && -dy > touchSlop && -dy > abs(dx) * 1.1f) {
                    dismissingUp = true
                    dismissStartY = curY
                }
                if (dismissingUp) {
                    val travel = max(180f * dens, height * 0.36f)
                    val p = (1f - (dismissStartY - curY) / travel).coerceIn(0.05f, 1.05f)
                    setInteractiveProgress(p)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                dismissVt?.computeCurrentVelocity(1000)
                val vy = dismissVt?.yVelocity ?: 0f
                dismissVt?.recycle()
                dismissVt = null
                val wasDismiss = dismissingUp
                dismissingUp = false
                dismissPtrId = MotionEvent.INVALID_POINTER_ID
                if (wasDismiss) {
                    if (vy < -180f * dens || progress < 0.72f) closeAnimated(vy) else openAnimated()
                } else if (!isEditMode && abs(ev.rawY - dismissDownY) < touchSlop && abs(ev.rawX - dismissDownX) < touchSlop) {
                    onHaptic("tick")
                    closeAnimated()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dismissVt?.recycle()
                dismissVt = null
                dismissingUp = false
                dismissPtrId = MotionEvent.INVALID_POINTER_ID
                if (progress < 0.99f) openAnimated()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    // ─────────────── Header Circle Button (+ / ✓ and ⏻) ───────────────
    private inner class HeaderGlassCircleBtn(
        context: Context,
        private val isPlus: Boolean
    ) : View(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 18f,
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
        private var editActive = false
        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 2.2f * dens
        }

        fun setEditActive(active: Boolean) {
            editActive = active
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val p = parent as? View
            val ox = (p?.x ?: 0f) + x
            val oy = (p?.y ?: 0f) + y + (p?.translationY ?: 0f)
            val tint = if (isPlus && editActive) Color.argb(235, 255, 255, 255) else palette.tileGlassBg
            glass.draw(this, canvas, tint, ox, oy)
            val cx = width * 0.5f
            val cy = height * 0.5f
            if (isPlus) {
                if (editActive) {
                    checkPaint.color = palette.activeInk
                    canvas.drawLine(cx - 5f * dens, cy + 0.5f * dens, cx - 1.2f * dens, cy + 4.2f * dens, checkPaint)
                    canvas.drawLine(cx - 1.2f * dens, cy + 4.2f * dens, cx + 5.5f * dens, cy - 3.6f * dens, checkPaint)
                } else {
                    iconDrawer.drawPlus(canvas, cx, cy, 8.2f * dens, Color.WHITE)
                }
            } else {
                iconDrawer.drawPower(canvas, cx, cy, 8.4f * dens, Color.WHITE)
            }
        }
    }

    // ─────────────── Right Edge Vertical Page Rail (♥ / ♪ / 📡) ───────────────
    private inner class VerticalPageRailView(context: Context) : View(context) {
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var lastHoverSlot = -1

        init {
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        val slot = (ev.y / max(1f, height.toFloat()) * 3f).toInt().coerceIn(0, 2)
                        if (slot != lastHoverSlot) {
                            lastHoverSlot = slot
                            onHaptic("tick")
                            switchToPage(slot)
                        }
                        return@setOnTouchListener true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        lastHoverSlot = -1
                        return@setOnTouchListener true
                    }
                }
                true
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension((34f * dens).roundToInt(), (130f * dens).roundToInt())
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width * 0.5f
            val ys = floatArrayOf(height * 0.19f, height * 0.50f, height * 0.81f)
            val f = pageAnimFrac.coerceIn(0f, 2f)
            val indY = if (f <= 1f) ys[0] + (ys[1] - ys[0]) * f else ys[1] + (ys[2] - ys[1]) * (f - 1f)
            val stretch = (abs(pageVel) * 0.16f).coerceIn(0f, 0.35f)
            dotPaint.color = Color.argb(56, 255, 255, 255)
            val rx = 14.5f * dens * (1f - stretch * 0.25f)
            val ry = 14.5f * dens * (1f + stretch * 0.45f)
            canvas.drawRoundRect(cx - rx, indY - ry, cx + rx, indY + ry, rx, rx, dotPaint)

            for (i in 0..2) {
                val w = (1f - abs(f - i)).coerceIn(0f, 1f)
                val alpha = (118 + (137 * w).roundToInt()).coerceIn(0, 255)
                val col = Color.argb(alpha, 255, 255, 255)
                val r = (7.4f + 1.8f * w) * dens
                when (i) {
                    0 -> iconDrawer.drawHeart(canvas, cx, ys[i], r * 0.86f, col)
                    1 -> iconDrawer.drawMusicNote(canvas, cx, ys[i], r * 0.94f, col)
                    else -> iconDrawer.drawAntenna(canvas, cx, ys[i], r * 0.94f, col)
                }
            }
        }
    }

    // ─────────────── Rubbery Vertical ScrollView for Page 0 ───────────────
    private inner class RubberyGridScrollView(context: Context) : ScrollView(context) {
        private var activePtr = MotionEvent.INVALID_POINTER_ID
        private var lastY = 0f
        private var rubberY = 0f
        private var rubberVel = 0f
        private var rubberRunning = false
        private var lastNs = 0L
        private var downY = 0f
        private var downX = 0f
        private var pullingDismiss = false
        private var vt: VelocityTracker? = null
        private var emptyLpArmed = false
        private val emptyScrollLp = Runnable {
            if (emptyLpArmed && !isEditMode && progress > 0.9f && !expandedModal.isOpen && !pullingDismiss) {
                emptyLpArmed = false
                onHaptic("heavy")
                setEditMode(true)
            }
        }

        private val rubberSpring = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!rubberRunning) return
                val dt = if (lastNs == 0L) 0.016f
                else ((frameTimeNanos - lastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
                lastNs = frameTimeNanos
                val omega = 13.5f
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
            gridCanvas.translationY = rubberY
            val stretch = (abs(rubberY) / (620f * dens)).coerceIn(0f, 0.072f)
            gridCanvas.scaleY = 1f + stretch
            gridCanvas.scaleX = 1f - stretch * 0.25f
            gridCanvas.pivotY = if (rubberY >= 0f) 0f else gridCanvas.height.toFloat()
            gridCanvas.pivotX = gridCanvas.width * 0.5f
            gridCanvas.invalidateAllTiles()
        }

        init {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            isFillViewport = true
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            gridCanvas.invalidateAllTiles()
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (gridCanvas.isResizingOrReordering) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePtr = ev.getPointerId(0)
                    downX = ev.rawX
                    downY = ev.rawY
                    lastY = ev.rawY
                    pullingDismiss = false
                    if (rubberRunning) {
                        rubberRunning = false
                        Choreographer.getInstance().removeFrameCallback(rubberSpring)
                    }
                    vt?.recycle()
                    vt = VelocityTracker.obtain().also { it.addMovement(ev) }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isEditMode && abs(ev.rawY - downY) > touchSlop && abs(ev.rawY - downY) > abs(ev.rawX - downX) * 1.1f) {
                        val maxScroll = max(0, gridCanvas.height - (height - paddingTop - paddingBottom))
                        val draggingUp = (ev.rawY - downY) < 0f
                        // If grid already at bottom (or fits without scrolling) and swiping UP -> dismiss Control Center 1:1!
                        if (draggingUp && scrollY >= maxScroll - 2) {
                            pullingDismiss = true
                            dismissStartY = ev.rawY
                            return true
                        }
                    }
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (gridCanvas.isResizingOrReordering) return false
            vt?.addMovement(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePtr = ev.getPointerId(0)
                    downX = ev.rawX
                    downY = ev.rawY
                    lastY = ev.rawY
                    pullingDismiss = false
                    emptyLpArmed = !isEditMode
                    if (emptyLpArmed) {
                        handler.removeCallbacks(emptyScrollLp)
                        handler.postDelayed(emptyScrollLp, 420L)
                    }
                    super.onTouchEvent(ev)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(activePtr)
                    val ry = if (idx >= 0) ev.getY(idx) + (ev.rawY - ev.y) else ev.rawY
                    val rx = if (idx >= 0) ev.getX(idx) + (ev.rawX - ev.x) else ev.rawX
                    if (emptyLpArmed && hypot(rx - downX, ry - downY) > touchSlop) {
                        emptyLpArmed = false
                        handler.removeCallbacks(emptyScrollLp)
                    }
                    val dy = ry - lastY
                    lastY = ry

                    val maxScroll = max(0, gridCanvas.height - (height - paddingTop - paddingBottom))
                    if (pullingDismiss) {
                        val travel = max(180f * dens, height * 0.36f)
                        val p = (1f - (dismissStartY - ry) / travel).coerceIn(0.05f, 1.05f)
                        setInteractiveProgress(p)
                        return true
                    }
                    if (!isEditMode && dy < 0f && scrollY >= maxScroll - 2 && (downY - ry) > 22f * dens) {
                        pullingDismiss = true
                        dismissStartY = ry
                        return true
                    }
                    if (scrollY <= 0 && dy > 0f) {
                        rubberY = (rubberY + dy * 0.42f).coerceIn(0f, 90f * dens)
                        applyRubber()
                        return true
                    } else if (scrollY >= maxScroll && dy < 0f && isEditMode) {
                        rubberY = (rubberY + dy * 0.42f).coerceIn(-90f * dens, 0f)
                        applyRubber()
                        return true
                    } else if (abs(rubberY) > 0.5f) {
                        rubberY = 0f
                        applyRubber()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasEmptyLpArmed = emptyLpArmed
                    emptyLpArmed = false
                    handler.removeCallbacks(emptyScrollLp)
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    activePtr = MotionEvent.INVALID_POINTER_ID
                    if (pullingDismiss) {
                        pullingDismiss = false
                        if (vy < -180f * dens || progress < 0.72f) closeAnimated(vy) else openAnimated()
                        return true
                    }
                    if (abs(rubberY) > 0.5f) {
                        rubberVel = vy * 0.15f
                        if (!rubberRunning) {
                            rubberRunning = true
                            lastNs = 0L
                            Choreographer.getInstance().postFrameCallback(rubberSpring)
                        }
                    }
                    if (wasEmptyLpArmed && !isEditMode && abs(ryDiff(ev)) < touchSlop && abs(rxDiff(ev)) < touchSlop &&
                        ev.actionMasked == MotionEvent.ACTION_UP
                    ) {
                        onHaptic("tick")
                        closeAnimated()
                        return true
                    }
                }
            }
            return super.onTouchEvent(ev)
        }

        private fun ryDiff(ev: MotionEvent): Float = ev.rawY - downY
        private fun rxDiff(ev: MotionEvent): Float = ev.rawX - downX
    }

    private data class TileBaseline(val col: Int, val row: Int, val colSpan: Int, val rowSpan: Int)

    // ─────────────── 4-Column Spring Grid Container ───────────────
    private inner class ControlGridContainer(context: Context) : FrameLayout(context) {
        private val tileViews = LinkedHashMap<String, ControlTileView>()
        private var gridStartX = 0f
        private var gridRightEdge = 0f
        private var gridColW = 72f * dens
        private var gridRowH = 72f * dens
        private var gridGap = 11.5f * dens
        private val scrollWinLoc = IntArray(2)

        // Live resize / reorder state (real-time neighbor reflow, NO ghost box!)
        var isResizingOrReordering = false
            private set
        private var resizingActive = false
        private var previewItem: ControlTileItem? = null
        private var dragAnchorCol = 0
        private var dragAnchorRow = 0
        private var dragAnchorW = 1
        private var dragAnchorH = 1
        private var previewCol = 0
        private var previewRow = 0
        private var previewSpanW = 1
        private var previewSpanH = 1
        private val dragBaselines = HashMap<String, TileBaseline>()
        private val previewBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val previewTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = 12f * dens
            color = Color.WHITE
        }

        // Long-press empty space to enter Edit Mode
        private var emptyLpDownX = 0f
        private var emptyLpDownY = 0f
        private var emptyLpPending = false
        private val emptyLpRunnable = Runnable {
            if (emptyLpPending && !isEditMode && progress > 0.9f && !expandedModal.isOpen) {
                emptyLpPending = false
                onHaptic("heavy")
                setEditMode(true)
            }
        }

        // Tile spring morphing after resize/reorder (elastic rubbery reflow)
        private var tileSpringRunning = false
        private var tileSpringNs = 0L
        private val tileSpringCallback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!tileSpringRunning) return
                val dt = if (tileSpringNs == 0L) 0.016f
                else ((frameTimeNanos - tileSpringNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
                tileSpringNs = frameTimeNanos

                var anyMoving = false
                val omega = 13.6f
                val zeta = 0.62f
                val k = omega * omega
                val d = 2f * zeta * omega

                for (tv in tileViews.values) {
                    if (tv.isDraggingSelf) continue
                    if (tv.stepLayoutSpring(dt, k, d)) anyMoving = true
                }
                if (anyMoving) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    tileSpringRunning = false
                    tileSpringNs = 0L
                }
            }
        }

        init {
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    emptyLpDownX = ev.rawX
                    emptyLpDownY = ev.rawY
                    emptyLpPending = !isEditMode
                    if (emptyLpPending) {
                        handler.removeCallbacks(emptyLpRunnable)
                        handler.postDelayed(emptyLpRunnable, 420L)
                    }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (emptyLpPending && hypot(ev.rawX - emptyLpDownX, ev.rawY - emptyLpDownY) > touchSlop) {
                        emptyLpPending = false
                        handler.removeCallbacks(emptyLpRunnable)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    emptyLpPending = false
                    handler.removeCallbacks(emptyLpRunnable)
                }
            }
            return super.onTouchEvent(ev)
        }

        fun rebuildTileViews() {
            removeAllViews()
            tileViews.clear()
            for (item in ccConfig.tiles) {
                val tv = ControlTileView(context, item)
                tileViews[item.id] = tv
                addView(tv)
            }
            relayoutGrid(animated = false)
            syncMediaTiles(curTrack, curArt, curPlaying)
            refreshAllTileStates(animate = false)
        }

        fun addControlItem(type: ControlType) {
            val (c, r) = ControlGridSolver.nextFreePosition(ccConfig.tiles, type.defaultColSpan, type.defaultRowSpan)
            val newId = "cc_${type.id}_${SystemClock.uptimeMillis()}"
            val item = ControlTileItem(newId, type, c, r, type.defaultColSpan, type.defaultRowSpan)
            ccConfig.tiles.add(item)
            ControlGridSolver.packGrid(ccConfig.tiles, priorityId = newId)
            val tv = ControlTileView(context, item)
            tileViews[newId] = tv
            addView(tv)
            relayoutGrid(animated = true)
            tv.scaleX = 0.55f
            tv.scaleY = 0.55f
            tv.alpha = 0f
            tv.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(380L).setInterpolator(OvershootInterpolator(1.8f)).start()
            tv.refreshLiveState(animate = false)
            if (type == ControlType.MEDIA) tv.syncMedia(curTrack, curArt, curPlaying)
            onSaveConfig()
            // Scroll down gently if needed to reveal new item
            post {
                val targetY = max(0, (tv.targetTop - gridScroll.height * 0.45f).roundToInt())
                gridScroll.smoothScrollTo(0, targetY)
            }
        }

        fun removeControlItem(item: ControlTileItem) {
            onHaptic("pop")
            val tv = tileViews.remove(item.id)
            ccConfig.tiles.removeAll { it.id == item.id }
            ControlGridSolver.packGrid(ccConfig.tiles)
            if (tv != null) {
                tv.animate().scaleX(0.4f).scaleY(0.4f).alpha(0f).setDuration(200L).withEndAction {
                    removeView(tv)
                }.start()
            }
            relayoutGrid(animated = true)
            onSaveConfig()
        }

        fun applyPreset(preset: ControlLayoutPreset) {
            ccConfig.tiles = ControlGridSolver.defaultTiles(preset)
            ccConfig.clamp()
            rebuildTileViews()
            setEditModeVisuals(isEditMode)
            onSaveConfig()
        }

        fun compactControls() {
            ControlGridSolver.compactGrid(ccConfig.tiles)
            relayoutGrid(animated = true)
            onSaveConfig()
        }

        fun gridBoundsLeft(): Float = gridStartX
        fun gridBoundsRight(): Float = max(gridStartX + gridColW, gridRightEdge)
        fun gridRowStep(): Float = gridRowH + gridGap
        fun gridCanvasHeight(): Float = max(height.toFloat(), ControlGridSolver.totalRows(ccConfig.tiles) * (gridRowH + gridGap) + 18f * dens)

        fun handleEdgeAutoScroll(rawY: Float) {
            if (gridScroll.height <= 0) return
            gridScroll.getLocationInWindow(scrollWinLoc)
            val viewTop = scrollWinLoc[1] + gridScroll.paddingTop.toFloat()
            val viewBot = scrollWinLoc[1] + gridScroll.height - gridScroll.paddingBottom.toFloat()
            val zone = 34f * dens
            val step = (7f * dens).roundToInt().coerceAtLeast(4)
            if (rawY < viewTop + zone && gridScroll.scrollY > 0) {
                gridScroll.scrollBy(0, -step)
            } else if (rawY > viewBot - zone) {
                gridScroll.scrollBy(0, step)
            }
        }

        fun computeGridMetrics() {
            val hostW = (lastShellW.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
            val hostH = (lastShellH.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
            val rightRailReserve = 42f * dens
            val sideInset = 24f * dens
            val maxAvailW = max(210f * dens, hostW - sideInset - rightRailReserve)
            // v1.9.93: the panel is a percentage of the *short* side, not of the width. In
            // landscape the old rule made four tiles ~176 dp wide each (the reported giant
            // circles) because the width alone was twice the portrait width.
            val shortSide = min(hostW, hostH)
            val desiredW = (shortSide * (ccConfig.panelWidthPct / 100f)).coerceIn(210f * dens, maxAvailW)
            gridGap = ccConfig.tileGapDp * dens
            val heightScale = (ccConfig.tileHeightScalePct / 100f).coerceAtLeast(0.1f)
            var colW = ((desiredW - gridGap * 3f) / 4f).coerceAtLeast(46f * dens)
            // …and the whole grid has to fit the visible height: landscape is short, so shrink
            // the tiles instead of letting rows run off the panel.
            val rows = ControlGridSolver.totalRows(ccConfig.tiles).coerceAtLeast(1)
            val heightBudget = (hostH - 96f * dens).coerceAtLeast(240f * dens)
            // v1.9.94: never squeeze a tile below a comfortable size (the first landscape pass
            // landed on ~50 dp — the user's "it became smaller"). The grid scrolls instead.
            val minTile = 64f * dens
            val colWByHeight = ((heightBudget - (rows - 1) * gridGap) / (rows * heightScale))
                .coerceAtLeast(minTile)
            colW = min(colW, colWByHeight).coerceAtLeast(minTile)
            gridColW = colW
            gridRowH = colW * heightScale
            val gridW = 4f * colW + 3f * gridGap
            gridStartX = ((hostW - gridW) * 0.5f).coerceAtLeast(sideInset)
            gridRightEdge = min(hostW - rightRailReserve, gridStartX + gridW)
        }

        fun relayoutGrid(animated: Boolean, skipBoundsId: String? = null) {
            computeGridMetrics()
            val rows = ControlGridSolver.totalRows(ccConfig.tiles)
            val totalH = (rows * gridRowH + max(0, rows - 1) * gridGap + 24f * dens).roundToInt()
            val lp = layoutParams as? LayoutParams ?: LayoutParams(LayoutParams.MATCH_PARENT, totalH)
            if (lp.height != totalH) {
                lp.height = totalH
                layoutParams = lp
            }
            var needSpring = false
            for (item in ccConfig.tiles) {
                val tv = tileViews[item.id] ?: continue
                val tx = gridStartX + item.col * (gridColW + gridGap)
                val ty = item.row * (gridRowH + gridGap)
                val tw = item.colSpan * gridColW + (item.colSpan - 1) * gridGap
                val th = item.rowSpan * gridRowH + (item.rowSpan - 1) * gridGap
                if (item.id == skipBoundsId) {
                    tv.updateTargetOnly(tx, ty, tw, th)
                } else if (tv.setTargetBounds(tx, ty, tw, th, animated)) {
                    needSpring = true
                }
            }
            if (needSpring && animated && !tileSpringRunning) {
                tileSpringRunning = true
                tileSpringNs = 0L
                Choreographer.getInstance().postFrameCallback(tileSpringCallback)
            }
        }

        fun beginResizeOrDrag(item: ControlTileItem, isResize: Boolean) {
            isResizingOrReordering = true
            resizingActive = isResize
            previewItem = item
            dragAnchorCol = item.col
            dragAnchorRow = item.row
            dragAnchorW = item.colSpan
            dragAnchorH = item.rowSpan
            previewCol = item.col
            previewRow = item.row
            previewSpanW = item.colSpan
            previewSpanH = item.rowSpan
            dragBaselines.clear()
            for (t in ccConfig.tiles) {
                dragBaselines[t.id] = TileBaseline(t.col, t.row, t.colSpan, t.rowSpan)
            }
            tileViews[item.id]?.let { tv ->
                tv.clearLayoutVelocities()
                tv.elevation = 16f * dens
                tv.rotation = 0f
                tv.animate().cancel()
                tv.animate().scaleX(1.035f).scaleY(1.035f).setDuration(150L).setInterpolator(OvershootInterpolator(1.5f)).start()
            }
            invalidate()
        }

        private fun restoreBaselinesExcept(activeId: String) {
            for (t in ccConfig.tiles) {
                if (t.id == activeId) continue
                val b = dragBaselines[t.id] ?: continue
                t.col = b.col
                t.row = b.row
                t.colSpan = b.colSpan
                t.rowSpan = b.rowSpan
            }
        }

        fun updateResizeFinger(fingerGridX: Float, fingerGridY: Float) {
            val item = previewItem ?: return
            val tv = tileViews[item.id] ?: return

            val anchorLeft = gridStartX + dragAnchorCol * (gridColW + gridGap)
            val anchorTop = dragAnchorRow * (gridRowH + gridGap)
            val anchorRight = anchorLeft + dragAnchorW * gridColW + (dragAnchorW - 1) * gridGap
            val rightBound = gridBoundsRight()
            val leftExpandThresh = anchorLeft + gridColW * (if (previewCol < dragAnchorCol) 0.34f else 0.24f)

            val newCol: Int
            val newSpanW: Int
            val liveLeft: Float
            val liveWidth: Float
            if (dragAnchorCol > 0 && dragAnchorW == 1 && fingerGridX < leftExpandThresh) {
                val rawExtra = ((anchorLeft + gridColW * 0.55f) - fingerGridX) / (gridColW + gridGap)
                val curExtra = (dragAnchorCol - previewCol).coerceIn(0, dragAnchorCol)
                val extraLeft = if (previewCol < dragAnchorCol && abs(rawExtra - curExtra) < 0.58f) {
                    curExtra
                } else {
                    rawExtra.roundToInt().coerceIn(0, dragAnchorCol)
                }
                newCol = dragAnchorCol - extraLeft
                newSpanW = 1 + extraLeft
                liveLeft = fingerGridX.coerceIn(gridStartX, anchorLeft)
                liveWidth = (anchorRight - liveLeft).coerceIn(gridColW * 0.85f, rightBound - gridStartX)
            } else {
                newCol = dragAnchorCol
                val rawCols = (fingerGridX - anchorLeft + gridGap * 0.45f) / (gridColW + gridGap)
                newSpanW = if (previewCol == dragAnchorCol && abs(rawCols - previewSpanW) < 0.58f) {
                    previewSpanW.coerceIn(1, ControlGridSolver.COLS - dragAnchorCol)
                } else {
                    rawCols.roundToInt().coerceIn(1, ControlGridSolver.COLS - dragAnchorCol)
                }
                val maxRightW = max(gridColW, rightBound - anchorLeft)
                liveLeft = anchorLeft
                liveWidth = (fingerGridX - anchorLeft).coerceIn(gridColW * 0.85f, maxRightW)
            }

            val rawRows = (fingerGridY - anchorTop + gridGap * 0.45f) / (gridRowH + gridGap)
            val newSpanH = if (abs(rawRows - previewSpanH) < 0.58f) {
                previewSpanH.coerceIn(1, 3)
            } else {
                rawRows.roundToInt().coerceIn(1, 3)
            }
            val maxDownH = 3f * gridRowH + 2f * gridGap
            val liveHeight = (fingerGridY - anchorTop).coerceIn(gridRowH * 0.85f, maxDownH)

            tv.setLiveDragBounds(liveLeft, anchorTop, liveWidth, liveHeight)

            if (newCol != previewCol || newSpanW != previewSpanW || newSpanH != previewSpanH) {
                restoreBaselinesExcept(item.id)
                item.col = newCol
                item.row = dragAnchorRow
                item.colSpan = newSpanW
                item.rowSpan = newSpanH
                ControlGridSolver.packGrid(ccConfig.tiles, priorityId = item.id)
                previewCol = item.col
                previewRow = item.row
                previewSpanW = item.colSpan
                previewSpanH = item.rowSpan
                onHaptic("tick")
                relayoutGrid(animated = true, skipBoundsId = item.id)
            }
            invalidate()
        }

        fun updateMoveTarget(centerX: Float, centerY: Float, wSpan: Int, hSpan: Int) {
            val item = previewItem ?: return
            val c = (((centerX - gridStartX) / (gridColW + gridGap)) - wSpan * 0.5f + 0.5f).roundToInt()
                .coerceIn(0, ControlGridSolver.COLS - wSpan)
            val r = max(0, ((centerY / (gridRowH + gridGap)) - hSpan * 0.5f + 0.5f).roundToInt())
            if (c != previewCol || r != previewRow) {
                restoreBaselinesExcept(item.id)
                ControlGridSolver.moveTileAndReflow(
                    ccConfig.tiles,
                    item.id,
                    c,
                    r,
                    dragAnchorCol,
                    dragAnchorRow,
                    dragAnchorW,
                    dragAnchorH
                )
                previewCol = item.col
                previewRow = item.row
                onHaptic("tick")
                relayoutGrid(animated = true, skipBoundsId = item.id)
            }
        }

        fun commitResizeOrDrag(isResize: Boolean) {
            val item = previewItem
            isResizingOrReordering = false
            resizingActive = false
            previewItem = null
            if (item != null) {
                val tv = tileViews[item.id]
                restoreBaselinesExcept(item.id)
                if (isResize) {
                    item.col = previewCol
                    item.row = previewRow
                    item.colSpan = previewSpanW
                    item.rowSpan = previewSpanH
                    ControlGridSolver.packGrid(ccConfig.tiles, priorityId = item.id)
                } else {
                    ControlGridSolver.moveTileAndReflow(
                        ccConfig.tiles,
                        item.id,
                        previewCol,
                        previewRow,
                        dragAnchorCol,
                        dragAnchorRow,
                        dragAnchorW,
                        dragAnchorH
                    )
                }
                dragBaselines.clear()
                relayoutGrid(animated = true)
                tv?.let {
                    it.elevation = 0f
                    it.animate()?.cancel()
                    it.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(300L)?.setInterpolator(OvershootInterpolator(1.6f))?.start()
                }
                onSaveConfig()
            } else {
                dragBaselines.clear()
            }
            invalidate()
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (isResizingOrReordering && resizingActive && previewItem != null) {
                val tv = tileViews[previewItem!!.id] ?: return
                val label = "${previewSpanW}×${previewSpanH}"
                val bw = 46f * dens
                val bh = 22f * dens
                val cx = tv.x + tv.width * 0.5f
                val bx = (cx - bw * 0.5f).coerceIn(8f * dens, max(8f * dens, width - bw - 8f * dens))
                val by = max(4f * dens, tv.y - bh - 6f * dens)
                previewBadgePaint.color = Color.argb(215, 18, 22, 30)
                canvas.drawRoundRect(bx, by, bx + bw, by + bh, bh * 0.5f, bh * 0.5f, previewBadgePaint)
                canvas.drawText(label, bx + bw * 0.5f, by + bh * 0.68f, previewTextPaint)
            }
        }

        fun setTilesHardwareLayer(enable: Boolean) {
            val type = if (enable) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE
            for (tv in tileViews.values) {
                if (tv.layerType != type) tv.setLayerType(type, null)
            }
        }

        fun applyOpenCascade(rawProgress: Float) {
            for (tv in tileViews.values) {
                tv.applyCascade(rawProgress)
            }
        }

        fun setEditModeVisuals(editing: Boolean) {
            for (tv in tileViews.values) tv.invalidate()
        }

        fun applyEditJiggle(phase: Float) {
            var idx = 0
            for (tv in tileViews.values) {
                if (!tv.isDraggingSelf) {
                    tv.rotation = sin(phase + idx * 0.9f) * 0.85f
                } else {
                    tv.rotation = 0f
                }
                idx++
            }
        }

        fun clearEditJiggle() {
            for (tv in tileViews.values) {
                tv.rotation = 0f
            }
        }

        fun refreshPalette() {
            for (tv in tileViews.values) tv.invalidate()
        }

        fun invalidateAllTiles() {
            for (tv in tileViews.values) tv.invalidate()
        }

        fun syncMediaTiles(
            track: TrackInfo,
            art: Bitmap?,
            playing: Boolean,
            songChanged: Boolean = false,
            skipDir: Int = 1
        ) {
            for (tv in tileViews.values) {
                if (tv.item.type == ControlType.MEDIA) tv.syncMedia(track, art, playing, songChanged, skipDir)
            }
        }

        fun refreshAllTileStates(animate: Boolean = true) {
            for (tv in tileViews.values) tv.refreshLiveState(animate)
        }

        fun refreshType(type: ControlType) {
            for (tv in tileViews.values) {
                if (tv.item.type == type) tv.refreshLiveState(animate = true)
            }
        }
    }

    // ─────────────── Individual Liquid Glass Tile View ───────────────
    private inner class ControlTileView(
        context: Context,
        val item: ControlTileItem
    ) : View(context) {

        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 36f,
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

        // Layout spring bounds (positioned via View.x / View.y for zero-requestLayout drag & reflow)
        private var curLeft = 0f
        private var curTop = 0f
        private var cascadeOffsetX = 0f
        private var cascadeOffsetY = 0f
        var targetLeft = 0f
            private set
        var targetTop = 0f
            private set
        private var curW = 0f
        private var curH = 0f
        private var targetW = 0f
        private var targetH = 0f
        private var velL = 0f
        private var velT = 0f
        private var velW = 0f
        private var velH = 0f

        // Live control state + smooth rubbery transition & per-icon animations
        private var isActive = false
        private var activeAnimFrac = 0f
        private var activeAnimator: ValueAnimator? = null
        private var iconAnimFrac = 1f
        private var iconAnimator: ValueAnimator? = null
        private val connStates = BooleanArray(6) // 0=air, 1=hotspot, 2=wifi, 3=cell, 4=bt, 5=loc
        private val connAnims = FloatArray(6)
        private var connAnimator: ValueAnimator? = null
        private val connIconAnims = FloatArray(6) { 1f }
        private val connIconAnimators = arrayOfNulls<ValueAnimator>(6)
        private var sliderFrac = 0.5f
        private var lastManualSlideAtMs = 0L
        private var rubberStretch = 0f
        private var pressScale = 1f
        private var mediaArtBmp: Bitmap? = null
        private var mediaTrack: TrackInfo = curTrack
        private var mediaPlaying = curPlaying
        private var prevMediaArtBmp: Bitmap? = null
        private var prevMediaTrack: TrackInfo? = null
        private var mediaChangeFrac = 1f
        private var mediaChangeDir = 1
        private var mediaChangeAnim: ValueAnimator? = null
        private var lastCascadeRefreshProg = -1f

        // Touch tracking
        private var ptrId = MotionEvent.INVALID_POINTER_ID
        private var downX = 0f
        private var downY = 0f
        private var downRawX = 0f
        private var downRawY = 0f
        private var dragStartLeft = 0f
        private var dragStartTop = 0f
        private var dragStartW = 0f
        private var dragStartH = 0f
        private var dragScrollStartY = 0
        private var dragStartLevel = 0.5f
        private var sliding = false
        private var resizingCorner = false
        private var movingTile = false
        var isDraggingSelf = false
            private set
        private var lpFired = false
        private val lpRunnable = Runnable {
            if (!lpFired && !sliding && !isEditMode && !resizingCorner && !movingTile) {
                lpFired = true
                onHaptic("heavy")
                animate().cancel()
                animate().scaleX(1.06f).scaleY(1.06f).setDuration(110L).start()
                val loc = IntArray(2)
                getLocationInWindow(loc)
                val hostLoc = IntArray(2)
                this@ControlCenterOverlayView.getLocationInWindow(hostLoc)
                val rx = (loc[0] - hostLoc[0]).toFloat()
                val ry = (loc[1] - hostLoc[1]).toFloat()
                expandedModal.open(item.type, RectF(rx, ry, rx + width, ry + height))
            }
        }

        // Pre-allocated drawing objects
        private val rect = RectF()
        private val clipPath = Path()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 3.2f * dens
        }
        private val titlePaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(3f * dens, 0f, 0.8f * dens, Color.argb(90, 0, 0, 0))
        }
        private val subPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(195, 255, 255, 255)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            setShadowLayer(2.5f * dens, 0f, 0.6f * dens, Color.argb(80, 0, 0, 0))
        }
        private val artBmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val artSrcRect = android.graphics.Rect()

        init {
            setWillNotDraw(false)
            refreshLiveState(animate = false)
        }

        fun updateTargetOnly(l: Float, t: Float, w: Float, h: Float) {
            targetLeft = l
            targetTop = t
            targetW = w
            targetH = h
        }

        fun clearLayoutVelocities() {
            velL = 0f; velT = 0f; velW = 0f; velH = 0f
        }

        fun setLiveDragBounds(l: Float, t: Float, w: Float, h: Float) {
            if (abs(curLeft - l) < 0.25f && abs(curTop - t) < 0.25f &&
                abs(curW - w) < 0.25f && abs(curH - h) < 0.25f
            ) {
                velL = 0f; velT = 0f; velW = 0f; velH = 0f
                return
            }
            curLeft = l; curTop = t; curW = w; curH = h
            velL = 0f; velT = 0f; velW = 0f; velH = 0f
            applyBoundsToLayout()
        }

        fun setTargetBounds(l: Float, t: Float, w: Float, h: Float, animated: Boolean): Boolean {
            targetLeft = l
            targetTop = t
            targetW = w
            targetH = h
            if (!animated || curW <= 1f) {
                curLeft = l; curTop = t; curW = w; curH = h
                velL = 0f; velT = 0f; velW = 0f; velH = 0f
                applyBoundsToLayout()
                return false
            }
            return abs(targetLeft - curLeft) > 0.5f || abs(targetTop - curTop) > 0.5f ||
                abs(targetW - curW) > 0.5f || abs(targetH - curH) > 0.5f
        }

        fun stepLayoutSpring(dt: Float, k: Float, d: Float): Boolean {
            val aL = (targetLeft - curLeft) * k - velL * d
            val aT = (targetTop - curTop) * k - velT * d
            val aW = (targetW - curW) * k - velW * d
            val aH = (targetH - curH) * k - velH * d
            velL += aL * dt; curLeft += velL * dt
            velT += aT * dt; curTop += velT * dt
            velW += aW * dt; curW = max(32f * dens, curW + velW * dt)
            velH += aH * dt; curH = max(32f * dens, curH + velH * dt)
            applyBoundsToLayout()
            val moving = abs(targetLeft - curLeft) > 0.4f || abs(velL) > 2f ||
                abs(targetTop - curTop) > 0.4f || abs(velT) > 2f ||
                abs(targetW - curW) > 0.4f || abs(velW) > 2f ||
                abs(targetH - curH) > 0.4f || abs(velH) > 2f
            if (!moving) {
                curLeft = targetLeft; curTop = targetTop; curW = targetW; curH = targetH
                velL = 0f; velT = 0f; velW = 0f; velH = 0f
                applyBoundsToLayout()
            }
            return moving
        }

        private fun applyBoundsToLayout() {
            val tw = curW.roundToInt().coerceAtLeast(1)
            val th = curH.roundToInt().coerceAtLeast(1)
            val curLp = layoutParams as? FrameLayout.LayoutParams
            if (curLp == null || curLp.width != tw || curLp.height != th || curLp.leftMargin != 0 || curLp.topMargin != 0) {
                val lp = curLp ?: FrameLayout.LayoutParams(tw, th)
                lp.width = tw
                lp.height = th
                lp.leftMargin = 0
                lp.topMargin = 0
                layoutParams = lp
            }
            x = curLeft + cascadeOffsetX
            y = curTop + cascadeOffsetY
            invalidate()
        }

        fun applyCascade(rawProgress: Float) {
            if (isClosingMotion) {
                val clamped = rawProgress.coerceIn(0f, 1f)
                val ease = clamped * clamped * (3f - 2f * clamped)
                cascadeOffsetY = -(1f - ease) * (40f * dens + item.row * 4f * dens)
                cascadeOffsetX = (1f - ease) * 10f * dens
                val sc = (0.88f + 0.12f * ease) * pressScale
                scaleX = sc
                scaleY = sc
                alpha = (clamped / 0.55f).coerceIn(0f, 1f)
            } else {
                val delay = (item.row * 0.018f + (3 - item.col) * 0.008f).coerceIn(0f, 0.14f)
                val localT = ((rawProgress - delay) / (1f - delay * 0.55f)).coerceIn(0f, 1.08f)
                val clamped = localT.coerceIn(0f, 1f)
                val ease = clamped * clamped * (3f - 2f * clamped)
                val over = max(0f, localT - 1f)
                cascadeOffsetY = -(1f - ease) * 38f * dens + over * (8f + item.row * 3.5f) * dens
                cascadeOffsetX = (1f - ease) * 14f * dens
                val sc = (0.84f + 0.16f * ease + over * 0.03f) * pressScale
                scaleX = sc * (1f - over * 0.015f)
                scaleY = sc * (1f + over * 0.025f)
                alpha = (clamped / 0.36f).coerceIn(0f, 1f)
            }
            x = curLeft + cascadeOffsetX
            y = curTop + cascadeOffsetY
            if (!isClosingMotion && (abs(cascadeOffsetX) > 0.08f || abs(cascadeOffsetY) > 0.08f || abs(rawProgress - lastCascadeRefreshProg) > 0.002f)) {
                lastCascadeRefreshProg = rawProgress
                invalidate()
            }
        }

        fun syncMedia(
            track: TrackInfo,
            art: Bitmap?,
            playing: Boolean,
            songChanged: Boolean = false,
            skipDir: Int = 1
        ) {
            val toggled = mediaPlaying != playing && width > 0
            if (songChanged && width > 0) {
                prevMediaArtBmp = mediaArtBmp
                prevMediaTrack = mediaTrack
                mediaChangeDir = if (skipDir < 0) -1 else 1
                mediaChangeAnim?.cancel()
                mediaChangeFrac = 0f
                mediaChangeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 540L
                    interpolator = OvershootInterpolator(1.75f)
                    addUpdateListener { a ->
                        mediaChangeFrac = a.animatedValue as Float
                        invalidate()
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            mediaChangeFrac = 1f
                            prevMediaArtBmp = null
                            prevMediaTrack = null
                            invalidate()
                        }
                    })
                    start()
                }
                animate().cancel()
                scaleX = 0.945f
                scaleY = 1.035f
                animate().scaleX(1f).scaleY(1f).setDuration(420L).setInterpolator(OvershootInterpolator(2.15f)).start()
            } else if (songChanged) {
                mediaChangeFrac = 1f
                prevMediaArtBmp = null
                prevMediaTrack = null
            }
            mediaTrack = track
            mediaArtBmp = art
            mediaPlaying = playing
            if (toggled) triggerIconPulse()
            invalidate()
        }

        private fun triggerIconPulse(durationMs: Long = 460L) {
            if (width <= 0) {
                iconAnimFrac = 1f
                return
            }
            iconAnimator?.cancel()
            iconAnimFrac = 0f
            iconAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    iconAnimFrac = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        private fun triggerConnIconPulse(idx: Int, durationMs: Long = 480L) {
            if (idx !in 0..5) return
            if (width <= 0) {
                connIconAnims[idx] = 1f
                return
            }
            connIconAnimators[idx]?.cancel()
            connIconAnims[idx] = 0f
            connIconAnimators[idx] = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    connIconAnims[idx] = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        private fun triggerToggleBounce() {
            if (isDraggingSelf || sliding) return
            animate().cancel()
            scaleX = 0.90f
            scaleY = 0.90f
            animate().scaleX(1f).scaleY(1f).setDuration(360L).setInterpolator(OvershootInterpolator(2.1f)).start()
        }

        fun refreshLiveState(animate: Boolean = true) {
            val nowMs = SystemClock.uptimeMillis()
            val keepManualSlider = sliding || (nowMs - lastManualSlideAtMs) < 750L
            val prevActive = isActive
            when (item.type) {
                ControlType.BRIGHTNESS -> if (!keepManualSlider) sliderFrac = bridge.readBrightness01()
                ControlType.VOLUME -> if (!keepManualSlider) sliderFrac = bridge.readStream01(AudioManager.STREAM_MUSIC)
                ControlType.WIFI -> isActive = bridge.isWifiEnabled()
                ControlType.BLUETOOTH -> isActive = bridge.isBluetoothEnabled()
                ControlType.CELLULAR -> isActive = bridge.isCellularConnected()
                ControlType.AIRPLANE -> isActive = bridge.isAirplaneModeOn()
                ControlType.HOTSPOT -> isActive = bridge.isHotspotEnabled()
                ControlType.LOCATION -> isActive = bridge.isLocationEnabled()
                ControlType.ROTATION -> isActive = bridge.isRotationLocked()
                ControlType.MUTE -> isActive = bridge.isMutedOrVibrate()
                ControlType.FLASHLIGHT -> isActive = bridge.isTorchOn()
                ControlType.FOCUS -> isActive = bridge.isFocusOn()
                ControlType.BATTERY -> {
                    val b = bridge.readBatterySnapshot()
                    sliderFrac = b.pct / 100f
                    isActive = b.charging || b.powerSave
                }
                ControlType.TIMER -> isActive = bridge.timerRunning
                ControlType.DARK_MODE -> isActive = bridge.isDarkModeActive() || bridge.eyeComfortOn
                ControlType.KEEP_AWAKE -> isActive = bridge.keepScreenOn
                else -> isActive = false
            }

            if (item.type == ControlType.CONNECTIVITY) {
                val nextConn = booleanArrayOf(
                    bridge.isAirplaneModeOn(),
                    bridge.isHotspotEnabled(),
                    bridge.isWifiEnabled(),
                    bridge.isCellularConnected(),
                    bridge.isBluetoothEnabled(),
                    bridge.isLocationEnabled()
                )
                var changed = false
                for (i in 0..5) {
                    if (nextConn[i] != connStates[i]) {
                        connStates[i] = nextConn[i]
                        changed = true
                        if (animate && width > 0) triggerConnIconPulse(i)
                    }
                }
                if (changed) {
                    if (animate && width > 0) {
                        val startArr = connAnims.copyOf()
                        connAnimator?.cancel()
                        connAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                            duration = 280L
                            interpolator = OvershootInterpolator(1.35f)
                            addUpdateListener { anim ->
                                val f = anim.animatedValue as Float
                                for (i in 0..5) {
                                    val tgt = if (connStates[i]) 1f else 0f
                                    connAnims[i] = (startArr[i] + (tgt - startArr[i]) * f).coerceIn(0f, 1.08f)
                                }
                                invalidate()
                            }
                            start()
                        }
                    } else {
                        for (i in 0..5) {
                            connAnims[i] = if (connStates[i]) 1f else 0f
                            connIconAnims[i] = 1f
                        }
                    }
                }
            }

            if (isActive != prevActive) {
                val tgt = if (isActive) 1f else 0f
                if (animate && width > 0) {
                    val startVal = activeAnimFrac
                    activeAnimator?.cancel()
                    activeAnimator = ValueAnimator.ofFloat(startVal, tgt).apply {
                        duration = 300L
                        interpolator = OvershootInterpolator(1.3f)
                        addUpdateListener { anim ->
                            activeAnimFrac = anim.animatedValue as Float
                            invalidate()
                        }
                        start()
                    }
                    triggerIconPulse()
                    triggerToggleBounce()
                } else {
                    activeAnimator?.cancel()
                    activeAnimFrac = tgt
                }
            } else if (!animate) {
                activeAnimFrac = if (isActive) 1f else 0f
            }
            invalidate()
        }

        private fun isSliderTile(): Boolean =
            (item.type == ControlType.BRIGHTNESS || item.type == ControlType.VOLUME) &&
                (item.colSpan >= 2 || item.rowSpan >= 2)

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (progress < 0.7f || expandedModal.isOpen || addGalleryOverlay.isOpen) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ptrId = ev.getPointerId(0)
                    downX = ev.x
                    downY = ev.y
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    sliding = false
                    resizingCorner = false
                    movingTile = false
                    lpFired = false
                    if (isEditMode || isSliderTile()) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }

                    if (isEditMode) {
                        dragStartLeft = curLeft
                        dragStartTop = curTop
                        dragStartW = curW
                        dragStartH = curH
                        dragScrollStartY = gridScroll.scrollY
                        // Top-left (-) remove badge hit check
                        if (ev.x <= 34f * dens && ev.y <= 34f * dens) {
                            gridCanvas.removeControlItem(item)
                            return true
                        }
                        // Bottom-right curved resize handle hit check
                        if (ev.x >= width - 38f * dens && ev.y >= height - 38f * dens) {
                            resizingCorner = true
                            isDraggingSelf = true
                            gridCanvas.beginResizeOrDrag(item, isResize = true)
                            onHaptic("pop")
                            return true
                        }
                        // Drag to move tile
                        movingTile = true
                        isDraggingSelf = true
                        gridCanvas.beginResizeOrDrag(item, isResize = false)
                        onHaptic("tick")
                        return true
                    }

                    // Normal mode: start snappy iPhone Haptic Touch timer & soft press squish
                    dragStartLevel = sliderFrac
                    animate().cancel()
                    animate().scaleX(0.91f).scaleY(0.91f).setDuration(90L).start()
                    handler.removeCallbacks(lpRunnable)
                    handler.postDelayed(lpRunnable, 290L)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(ptrId)
                    if (idx < 0) return true
                    val dx = ev.getX(idx) - downX
                    val dy = ev.getY(idx) - downY

                    val curRawX = ev.getX(idx) + (ev.rawX - ev.x)
                    val curRawY = ev.getY(idx) + (ev.rawY - ev.y)

                    if (resizingCorner) {
                        val scrollDelta = (gridScroll.scrollY - dragScrollStartY).toFloat()
                        val fgx = dragStartLeft + dragStartW + (curRawX - downRawX)
                        val fgy = dragStartTop + dragStartH + (curRawY - downRawY) + scrollDelta
                        gridCanvas.updateResizeFinger(fgx, fgy)
                        return true
                    }
                    if (movingTile) {
                        gridCanvas.handleEdgeAutoScroll(curRawY)
                        val scrollDelta = (gridScroll.scrollY - dragScrollStartY).toFloat()
                        val rawX = dragStartLeft + (curRawX - downRawX)
                        val rawY = dragStartTop + (curRawY - downRawY) + scrollDelta
                        val minX = gridCanvas.gridBoundsLeft()
                        val maxX = max(minX, gridCanvas.gridBoundsRight() - curW)
                        val maxY = max(0f, gridCanvas.gridCanvasHeight() - curH + gridCanvas.gridRowStep() * 0.35f)
                        val liveX = rawX.coerceIn(minX, maxX)
                        val liveY = rawY.coerceIn(0f, maxY)
                        setLiveDragBounds(liveX, liveY, curW, curH)
                        gridCanvas.updateMoveTarget(
                            liveX + curW * 0.5f,
                            liveY + curH * 0.5f,
                            item.colSpan,
                            item.rowSpan
                        )
                        return true
                    }

                    if (hypot(dx, dy) > touchSlop) {
                        handler.removeCallbacks(lpRunnable)
                        if (isSliderTile()) {
                            sliding = true
                            lastManualSlideAtMs = SystemClock.uptimeMillis()
                            val isVert = item.rowSpan >= item.colSpan
                            val travel = max(68f * dens, if (isVert) height * 0.72f else width * 0.72f)
                            val delta = if (isVert) -dy else dx
                            val raw = dragStartLevel + delta / travel
                            val localX = ev.getX(idx)
                            val localY = ev.getY(idx)
                            sliderFrac = when {
                                isVert && (localY <= 12f * dens || raw >= 0.965f) -> 1f
                                isVert && (localY >= height - 12f * dens || raw <= 0.025f) -> 0f
                                !isVert && (localX >= width - 12f * dens || raw >= 0.965f) -> 1f
                                !isVert && (localX <= 12f * dens || raw <= 0.025f) -> 0f
                                else -> raw.coerceIn(0f, 1f)
                            }
                            rubberStretch = when {
                                raw > 1f -> ((raw - 1f) * 0.25f).coerceIn(0f, 0.085f)
                                raw < 0f -> (raw * 0.25f).coerceIn(-0.085f, 0f)
                                else -> 0f
                            }
                            if (isVert) {
                                scaleY = 1f + abs(rubberStretch)
                                scaleX = 1f - abs(rubberStretch) * 0.42f
                            } else {
                                scaleX = 1f + abs(rubberStretch)
                                scaleY = 1f - abs(rubberStretch) * 0.42f
                            }
                            if (item.type == ControlType.BRIGHTNESS) {
                                bridge.setBrightness01(sliderFrac)
                            } else {
                                bridge.setStream01Async(AudioManager.STREAM_MUSIC, sliderFrac)
                            }
                            invalidate()
                        } else if (!lpFired) {
                            parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(lpRunnable)
                    ptrId = MotionEvent.INVALID_POINTER_ID
                    if (resizingCorner) {
                        resizingCorner = false
                        isDraggingSelf = false
                        gridCanvas.commitResizeOrDrag(isResize = true)
                        return true
                    }
                    if (movingTile) {
                        movingTile = false
                        isDraggingSelf = false
                        gridCanvas.commitResizeOrDrag(isResize = false)
                        return true
                    }

                    if (sliding) {
                        lastManualSlideAtMs = SystemClock.uptimeMillis()
                    }
                    rubberStretch = 0f
                    animate().cancel()
                    animate().scaleX(1f).scaleY(1f).setDuration(380L).setInterpolator(OvershootInterpolator(2.3f)).start()

                    if (!lpFired && !sliding && ev.actionMasked == MotionEvent.ACTION_UP &&
                        hypot(ev.rawX - downRawX, ev.rawY - downRawY) < touchSlop * 1.4f
                    ) {
                        handleSingleTap(ev.x, ev.y)
                    }
                    sliding = false
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        private fun handleSingleTap(localX: Float, localY: Float) {
            onHaptic("pop")
            when (item.type) {
                ControlType.CONNECTIVITY -> {
                    val leftSide = localX < width * 0.5f
                    val topSide = localY < height * 0.5f
                    when {
                        item.rowSpan == 1 -> {
                            val q = (localX / max(1f, width.toFloat()) * 4f).toInt().coerceIn(0, 3)
                            when (q) {
                                0 -> bridge.toggleAirplane()
                                1 -> bridge.toggleHotspot()
                                2 -> bridge.toggleWifiOrPanel()
                                else -> bridge.toggleBluetoothOrSettings()
                            }
                        }
                        leftSide && topSide -> bridge.toggleAirplane()
                        !leftSide && topSide -> bridge.toggleHotspot()
                        leftSide && !topSide -> bridge.toggleWifiOrPanel()
                        else -> openExpandedFromThisTile()
                    }
                }
                ControlType.MEDIA -> {
                    val bottomArea = item.rowSpan >= 2 && localY > height * 0.62f
                    val rightArea = item.rowSpan == 1 && localX > width * 0.52f
                    if (bottomArea) {
                        val third = (localX / max(1f, width.toFloat()) * 3f).toInt().coerceIn(0, 2)
                        when (third) {
                            0 -> { pendingSkipDir = -1; media.prev() }
                            1 -> media.togglePlay()
                            else -> { pendingSkipDir = 1; media.next() }
                        }
                    } else if (rightArea) {
                        val half = localX < width * 0.76f
                        if (half) media.togglePlay() else { pendingSkipDir = 1; media.next() }
                    } else {
                        openExpandedFromThisTile()
                    }
                }
                ControlType.BRIGHTNESS, ControlType.VOLUME -> {
                    triggerIconPulse()
                    openExpandedFromThisTile()
                }
                ControlType.FLASHLIGHT -> bridge.setTorchState(!bridge.isTorchOn(), bridge.torchLevel)
                ControlType.FOCUS -> bridge.setFocusOn(!bridge.isFocusOn())
                ControlType.ROTATION -> bridge.toggleRotationLock()
                ControlType.MUTE -> { bridge.cycleRingerMode(); triggerIconPulse(); Unit }
                ControlType.WIFI -> bridge.toggleWifiOrPanel()
                ControlType.BLUETOOTH -> bridge.toggleBluetoothOrSettings()
                ControlType.CELLULAR -> { bridge.toggleCellular(); Unit }
                ControlType.AIRPLANE -> { bridge.toggleAirplane(); Unit }
                ControlType.HOTSPOT -> { bridge.toggleHotspot(); Unit }
                ControlType.LOCATION -> { bridge.toggleLocation(); Unit }
                ControlType.BATTERY -> {
                    triggerIconPulse()
                    bridge.openBatterySaverSettings()
                }
                ControlType.TIMER -> {
                    triggerIconPulse()
                    openExpandedFromThisTile()
                }
                ControlType.CAMERA -> {
                    triggerIconPulse(280L)
                    closeAnimated { bridge.openCameraShortcut() }
                }
                ControlType.CALCULATOR -> {
                    triggerIconPulse()
                    openExpandedFromThisTile()
                }
                ControlType.DARK_MODE -> { bridge.toggleDarkMode(); Unit }
                ControlType.ALARM -> {
                    triggerIconPulse()
                    bridge.openSystemAlarms()
                }
                ControlType.KEEP_AWAKE -> { bridge.toggleKeepScreenOn(); Unit }
                ControlType.LOCK_CUSTOMIZE -> {
                    triggerIconPulse(280L)
                    closeAnimated { bridge.openLockCustomizerShortcut() }
                }
            }
            refreshTileStates()
        }

        private fun openExpandedFromThisTile() {
            val loc = IntArray(2)
            getLocationInWindow(loc)
            val hostLoc = IntArray(2)
            this@ControlCenterOverlayView.getLocationInWindow(hostLoc)
            val rx = (loc[0] - hostLoc[0]).toFloat()
            val ry = (loc[1] - hostLoc[1]).toFloat()
            expandedModal.open(item.type, RectF(rx, ry, rx + width, ry + height))
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return

            // Exact screen-space origin using View.x / View.y so refraction stays pixel-locked during drag, resize, cascade & scroll
            val shaderOx = x - gridScroll.scrollX
            val shaderOy = y + gridScroll.paddingTop + gridCanvas.translationY - gridScroll.scrollY

            val minDim = min(w, h)
            val radiusPx = when {
                item.colSpan == 1 && item.rowSpan == 1 -> minDim * 0.5f
                item.rowSpan == 1 || item.colSpan == 1 -> minDim * 0.5f
                else -> min(31f * dens, minDim * 0.23f)
            }

            // Smooth animated glass body tint blending between translucent glass and glowing active state
            val actT = activeAnimFrac.coerceIn(0f, 1f)
            val usesWhiteActive = item.type in listOf(
                ControlType.WIFI, ControlType.BLUETOOTH, ControlType.ROTATION,
                ControlType.FLASHLIGHT, ControlType.MUTE, ControlType.DARK_MODE, ControlType.KEEP_AWAKE
            )
            val accentActiveTint = when (item.type) {
                ControlType.FOCUS -> Color.argb(198, 128, 64, 210)
                ControlType.AIRPLANE -> Color.argb(218, Color.red(palette.orangeAccent), Color.green(palette.orangeAccent), Color.blue(palette.orangeAccent))
                ControlType.CELLULAR, ControlType.HOTSPOT -> Color.argb(214, Color.red(palette.greenAccent), Color.green(palette.greenAccent), Color.blue(palette.greenAccent))
                ControlType.LOCATION -> Color.argb(214, Color.red(palette.cyanAccent), Color.green(palette.cyanAccent), Color.blue(palette.cyanAccent))
                else -> palette.activeGlassBg
            }
            val bgTint = when {
                item.type == ControlType.CONNECTIVITY || item.type == ControlType.MEDIA -> palette.groupGlassBg
                usesWhiteActive -> lerpArgb(palette.tileGlassBg, palette.activeGlassBg, actT)
                item.type == ControlType.FOCUS || item.type == ControlType.AIRPLANE ||
                    item.type == ControlType.CELLULAR || item.type == ControlType.HOTSPOT ||
                    item.type == ControlType.LOCATION -> lerpArgb(palette.tileGlassBg, accentActiveTint, actT)
                else -> palette.tileGlassBg
            }

            glass.drawRect(
                view = this,
                canvas = canvas,
                glassBgColor = bgTint,
                localLeft = 0f,
                localTop = 0f,
                localW = w,
                localH = h,
                radiusPx = radiusPx,
                originX = shaderOx,
                originY = shaderOy,
                bezelPxOverride = min(20f * dens, minDim * 0.44f),
                thickPxOverride = min(15.5f * dens, minDim * 0.34f)
            )

            // Draw control content inside tile
            when {
                isSliderTile() -> drawSliderContent(canvas, w, h, radiusPx)
                item.type == ControlType.CONNECTIVITY -> drawConnectivityContent(canvas, w, h)
                item.type == ControlType.MEDIA -> drawMediaContent(canvas, w, h)
                else -> drawToggleOrUtilityContent(canvas, w, h, if (usesWhiteActive) actT else 0f)
            }

            // Edit Mode badges (- remove at top-left, curved resize arc at bottom-right)
            if (isEditMode) {
                drawEditChrome(canvas, w, h, radiusPx)
            }
        }

        private fun drawSliderContent(canvas: Canvas, w: Float, h: Float, r: Float) {
            val isVert = item.rowSpan >= item.colSpan
            rect.set(0f, 0f, w, h)
            clipPath.reset()
            clipPath.addRoundRect(rect, r, r, Path.Direction.CW)

            canvas.save()
            canvas.clipPath(clipPath)
            if (isVert) {
                val fillTop = h * (1f - sliderFrac.coerceIn(0f, 1f))
                if (sliderFrac > 0.01f) {
                    fillPaint.shader = LinearGradient(
                        0f, fillTop, 0f, h,
                        intArrayOf(Color.argb(232, 250, 252, 255), Color.argb(214, 236, 240, 250)),
                        null, Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(0f, fillTop, w, h, fillPaint)
                    fillPaint.shader = null
                    if (sliderFrac < 0.99f) {
                        sheenPaint.color = Color.argb(72, 255, 255, 255)
                        canvas.drawRect(0f, fillTop, w, fillTop + 1.4f * dens, sheenPaint)
                    }
                }
                val iconY = h - min(w, h) * 0.44f
                val covered = fillTop <= iconY
                val glyphTint = if (covered) {
                    if (item.type == ControlType.BRIGHTNESS) palette.orangeAccent else palette.blueAccent
                } else Color.WHITE
                val waveTint = if (covered) Color.argb(180, Color.red(glyphTint), Color.green(glyphTint), Color.blue(glyphTint)) else Color.argb(190, 255, 255, 255)
                iconDrawer.drawIcon(canvas, item.type, w * 0.5f, iconY, min(w, h) * 0.34f, glyphTint, true, sliderFrac, waveTint, iconAnimFrac)
            } else {
                val fillRight = w * sliderFrac.coerceIn(0f, 1f)
                if (sliderFrac > 0.01f) {
                    fillPaint.shader = LinearGradient(
                        0f, 0f, fillRight, 0f,
                        intArrayOf(Color.argb(214, 236, 240, 250), Color.argb(232, 250, 252, 255)),
                        null, Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(0f, 0f, fillRight, h, fillPaint)
                    fillPaint.shader = null
                }
                val iconX = h * 0.52f
                val covered = fillRight >= iconX
                val glyphTint = if (covered) {
                    if (item.type == ControlType.BRIGHTNESS) palette.orangeAccent else palette.blueAccent
                } else Color.WHITE
                iconDrawer.drawIcon(canvas, item.type, iconX, h * 0.5f, h * 0.40f, glyphTint, true, sliderFrac, glyphTint, iconAnimFrac)
            }
            canvas.restore()
        }

        private fun drawConnectivityContent(canvas: Canvas, w: Float, h: Float) {
            val airT = connAnims[0].coerceIn(0f, 1f)
            val hotT = connAnims[1].coerceIn(0f, 1f)
            val wifiT = connAnims[2].coerceIn(0f, 1f)
            val cellT = connAnims[3].coerceIn(0f, 1f)
            val btT = connAnims[4].coerceIn(0f, 1f)
            val locT = connAnims[5].coerceIn(0f, 1f)
            val offMain = Color.argb(44, 255, 255, 255)
            val offMini = Color.argb(72, 255, 255, 255)

            if (item.rowSpan == 1) {
                // 4 horizontal circles (4x1 or 2x1)
                val step = w / 4f
                val cy = h * 0.5f
                val rad = min(step * 0.36f, h * 0.36f)
                val specs = listOf(
                    Triple(ControlType.AIRPLANE, 0, palette.orangeAccent),
                    Triple(ControlType.HOTSPOT, 1, palette.greenAccent),
                    Triple(ControlType.WIFI, 2, palette.blueAccent),
                    Triple(ControlType.BLUETOOTH, 4, palette.blueAccent)
                )
                for ((i, s) in specs.withIndex()) {
                    val cx = step * (i + 0.5f)
                    val idx = s.second
                    val animT = connAnims[idx].coerceIn(0f, 1f)
                    fillPaint.color = lerpArgb(Color.argb(46, 255, 255, 255), s.third, animT)
                    canvas.drawCircle(cx, cy, rad, fillPaint)
                    iconDrawer.drawIcon(canvas, s.first, cx, cy, rad * 1.05f, Color.WHITE, connStates[idx], 0.8f, Color.WHITE, connIconAnims[idx])
                }
                return
            }

            // Classic 2x2 Connectivity grid matching iOS 26
            val pad = min(w, h) * 0.085f
            val subRad = min((w - pad * 3f) * 0.25f, (h - pad * 3f) * 0.25f)
            val cxL = w * 0.285f
            val cxR = w * 0.715f
            val cyT = h * 0.285f
            val cyB = h * 0.715f

            // 1. Top-Left: Airplane
            fillPaint.color = lerpArgb(offMain, palette.orangeAccent, airT)
            canvas.drawCircle(cxL, cyT, subRad, fillPaint)
            iconDrawer.drawIcon(canvas, ControlType.AIRPLANE, cxL, cyT, subRad * 1.08f, Color.WHITE, connStates[0], 1f, Color.WHITE, connIconAnims[0])

            // 2. Top-Right: Hotspot / AirDrop
            fillPaint.color = lerpArgb(offMain, palette.greenAccent, hotT)
            canvas.drawCircle(cxR, cyT, subRad, fillPaint)
            iconDrawer.drawIcon(canvas, ControlType.HOTSPOT, cxR, cyT, subRad * 1.06f, Color.WHITE, connStates[1], 1f, Color.WHITE, connIconAnims[1])

            // 3. Bottom-Left: Wi-Fi
            fillPaint.color = lerpArgb(offMain, palette.blueAccent, wifiT)
            canvas.drawCircle(cxL, cyB, subRad, fillPaint)
            iconDrawer.drawIcon(canvas, ControlType.WIFI, cxL, cyB, subRad * 1.08f, Color.WHITE, connStates[2], 1f, Color.WHITE, connIconAnims[2])

            // 4. Bottom-Right: 2x2 Mini-Cluster (Cellular, Bluetooth, Location, Signal)
            fillPaint.color = Color.argb(38, 255, 255, 255)
            canvas.drawCircle(cxR, cyB, subRad, fillPaint)
            val mOff = subRad * 0.36f
            val mRad = subRad * 0.29f
            // Mini Cellular
            fillPaint.color = lerpArgb(offMini, palette.greenAccent, cellT)
            canvas.drawCircle(cxR - mOff, cyB - mOff, mRad, fillPaint)
            iconDrawer.drawCellular(canvas, cxR - mOff, cyB - mOff, mRad * 0.68f, Color.WHITE, connStates[3], connIconAnims[3])
            // Mini Bluetooth
            fillPaint.color = lerpArgb(offMini, palette.blueAccent, btT)
            canvas.drawCircle(cxR + mOff, cyB - mOff, mRad, fillPaint)
            iconDrawer.drawBluetooth(canvas, cxR + mOff, cyB - mOff, mRad * 0.66f, Color.WHITE, connIconAnims[4], connStates[4])
            // Mini Location
            fillPaint.color = lerpArgb(offMini, palette.cyanAccent, locT)
            canvas.drawCircle(cxR - mOff, cyB + mOff, mRad, fillPaint)
            iconDrawer.drawLocation(canvas, cxR - mOff, cyB + mOff, mRad * 0.66f, Color.WHITE, connStates[5], connIconAnims[5])
            // Mini Hotspot/Signal
            fillPaint.color = lerpArgb(offMini, palette.greenAccent, hotT)
            canvas.drawCircle(cxR + mOff, cyB + mOff, mRad, fillPaint)
            iconDrawer.drawAntenna(canvas, cxR + mOff, cyB + mOff, mRad * 0.62f, Color.WHITE, connIconAnims[1])
        }

        private fun drawMediaContent(canvas: Canvas, w: Float, h: Float) {
            val pad = 15f * dens
            val changeF = mediaChangeFrac
            val animatingChange = changeF < 0.999f || prevMediaTrack != null
            val txtDx = if (animatingChange) mediaChangeDir * (1f - changeF) * 16f * dens else 0f
            val txtAlpha = if (animatingChange) (changeF / 0.62f).coerceIn(0f, 1f) else 1f
            val titleA = (255f * txtAlpha).roundToInt().coerceIn(0, 255)
            val subA = (192f * txtAlpha).roundToInt().coerceIn(0, 255)

            if (item.rowSpan == 1) {
                // Horizontal iOS 26 style Now Playing pill
                val artSz = max(24f * dens, h - 16f * dens)
                val artLeft = (h - artSz) * 0.5f + 4f * dens
                val artTop = (h - artSz) * 0.5f
                drawTrackArtRounded(canvas, artLeft, artTop, artSz, min(18f * dens, artSz * 0.42f))

                val ctrlAreaW = if (item.colSpan >= 3) 96f * dens else 54f * dens
                val textLeft = artLeft + artSz + 10f * dens
                val textRight = w - ctrlAreaW - 8f * dens
                val availW = max(24f * dens, textRight - textLeft)

                canvas.save()
                canvas.clipRect(textLeft - 2f * dens, 0f, textRight + 2f * dens, h)
                titlePaint.color = Color.argb(titleA, 255, 255, 255)
                titlePaint.textAlign = Paint.Align.LEFT
                titlePaint.textSize = 13f * dens
                val tStr = TextUtils.ellipsize(mediaTrack.title, titlePaint, availW, TextUtils.TruncateAt.END).toString()
                canvas.drawText(tStr, textLeft + txtDx, h * 0.45f, titlePaint)

                subPaint.color = Color.argb(subA, 255, 255, 255)
                subPaint.textAlign = Paint.Align.LEFT
                subPaint.textSize = 11f * dens
                val aStr = TextUtils.ellipsize(mediaTrack.artist, subPaint, availW, TextUtils.TruncateAt.END).toString()
                canvas.drawText(aStr, textLeft + txtDx * 1.18f, h * 0.72f, subPaint)
                canvas.restore()

                // Play/Pause + Next (+ AirPlay on 4x1)
                val playX = w - (if (item.colSpan >= 3) 74f else 34f) * dens
                iconDrawer.drawTransport(canvas, playX, h * 0.5f, 12f * dens, if (mediaPlaying) 1 else 0, Color.WHITE, iconAnimFrac)
                if (item.colSpan >= 3) {
                    iconDrawer.drawTransport(canvas, w - 44f * dens, h * 0.5f, 11f * dens, 2, Color.WHITE)
                    iconDrawer.drawAirPlay(canvas, w - 18f * dens, h * 0.5f, 9f * dens, Color.argb(215, 255, 255, 255))
                }
                return
            }

            // 2x2 / 4x2 Square iOS Media Card
            val artSz = min(w * 0.36f, h * 0.36f)
            drawTrackArtRounded(canvas, pad, pad, artSz, 13f * dens)

            // AirPlay circular badge at top-right
            val apR = 14f * dens
            fillPaint.color = Color.argb(40, 255, 255, 255)
            canvas.drawCircle(w - pad - apR, pad + apR, apR, fillPaint)
            iconDrawer.drawAirPlay(canvas, w - pad - apR, pad + apR, apR * 0.62f, Color.WHITE)

            // Track Title & Artist with smooth directional rubber glide
            val availW = max(40f * dens, w - pad * 2f)
            canvas.save()
            canvas.clipRect(pad - 2f * dens, pad + artSz, w - pad + 2f * dens, h - pad - 24f * dens)
            titlePaint.color = Color.argb(titleA, 255, 255, 255)
            titlePaint.textAlign = Paint.Align.LEFT
            titlePaint.textSize = 13.5f * dens
            val tStr = TextUtils.ellipsize(mediaTrack.title, titlePaint, availW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(tStr, pad + txtDx, pad + artSz + 21f * dens, titlePaint)

            subPaint.color = Color.argb(subA, 255, 255, 255)
            subPaint.textAlign = Paint.Align.LEFT
            subPaint.textSize = 11.5f * dens
            val aStr = TextUtils.ellipsize(mediaTrack.artist, subPaint, availW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(aStr, pad + txtDx * 1.18f, pad + artSz + 37f * dens, subPaint)
            canvas.restore()

            // Prev / Play-Pause / Next row
            val btnY = h - pad - 12f * dens
            val prevSc = if (animatingChange && mediaChangeDir < 0) (0.78f + 0.22f * changeF).coerceIn(0.7f, 1.15f) else 1f
            val nextSc = if (animatingChange && mediaChangeDir > 0) (0.78f + 0.22f * changeF).coerceIn(0.7f, 1.15f) else 1f
            iconDrawer.drawTransport(canvas, w * 0.22f, btnY, 12.2f * dens * prevSc, -1, Color.argb(225, 255, 255, 255))
            iconDrawer.drawTransport(canvas, w * 0.50f, btnY, 15.2f * dens, if (mediaPlaying) 1 else 0, Color.WHITE, iconAnimFrac)
            iconDrawer.drawTransport(canvas, w * 0.78f, btnY, 12.2f * dens * nextSc, 2, Color.argb(225, 255, 255, 255))
        }

        private fun drawTrackArtRounded(canvas: Canvas, x: Float, y: Float, sz: Float, cr: Float) {
            rect.set(x, y, x + sz, y + sz)
            clipPath.reset()
            clipPath.addRoundRect(rect, cr, cr, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)

            val changeF = mediaChangeFrac
            val animatingChange = changeF < 0.999f || prevMediaTrack != null
            if (animatingChange) {
                val outAlpha = ((1f - changeF.coerceIn(0f, 1f)) * 210f).roundToInt().coerceIn(0, 255)
                if (outAlpha > 2) {
                    val pBmp = prevMediaArtBmp
                    if (pBmp != null && !pBmp.isRecycled) {
                        artBmpPaint.alpha = outAlpha
                        artSrcRect.set(0, 0, pBmp.width, pBmp.height)
                        canvas.drawBitmap(pBmp, artSrcRect, rect, artBmpPaint)
                        artBmpPaint.alpha = 255
                    } else if (prevMediaTrack != null) {
                        val pt = prevMediaTrack!!
                        fillPaint.alpha = outAlpha
                        fillPaint.shader = LinearGradient(
                            x, y, x + sz, y + sz,
                            intArrayOf(pt.c1, pt.c2, pt.c3),
                            null,
                            Shader.TileMode.CLAMP
                        )
                        canvas.drawRect(rect, fillPaint)
                        fillPaint.shader = null
                        fillPaint.alpha = 255
                    }
                }
                val cx = x + sz * 0.5f
                val cy = y + sz * 0.5f
                val sc = (0.74f + 0.26f * changeF).coerceIn(0.65f, 1.12f)
                val slideX = mediaChangeDir * (1f - changeF) * 14f * dens
                canvas.translate(slideX, 0f)
                canvas.scale(sc, sc, cx, cy)
            }

            val bmp = mediaArtBmp
            val inAlpha = if (animatingChange) (changeF / 0.52f).coerceIn(0f, 1f) else 1f
            if (bmp != null && !bmp.isRecycled) {
                artBmpPaint.alpha = (255f * inAlpha).roundToInt().coerceIn(0, 255)
                artSrcRect.set(0, 0, bmp.width, bmp.height)
                canvas.drawBitmap(bmp, artSrcRect, rect, artBmpPaint)
                artBmpPaint.alpha = 255
            } else {
                fillPaint.alpha = (255f * inAlpha).roundToInt().coerceIn(0, 255)
                fillPaint.shader = LinearGradient(
                    x, y, x + sz, y + sz,
                    intArrayOf(mediaTrack.c1, mediaTrack.c2, mediaTrack.c3),
                    null,
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(rect, fillPaint)
                fillPaint.shader = null
                fillPaint.alpha = 255
            }
            canvas.restore()
        }

        private fun drawToggleOrUtilityContent(canvas: Canvas, w: Float, h: Float, whiteActiveFrac: Float) {
            val activeAccent = when (item.type) {
                ControlType.WIFI, ControlType.BLUETOOTH, ControlType.LOCATION -> palette.blueAccent
                ControlType.ROTATION, ControlType.MUTE -> palette.redAccent
                ControlType.FLASHLIGHT -> palette.orangeAccent
                ControlType.DARK_MODE, ControlType.KEEP_AWAKE -> palette.activeInk
                ControlType.CELLULAR, ControlType.HOTSPOT, ControlType.BATTERY -> palette.greenAccent
                else -> Color.WHITE
            }
            val t = whiteActiveFrac.coerceIn(0f, 1f)
            val iconCol = lerpArgb(Color.WHITE, activeAccent, t)
            val textPrimary = lerpArgb(Color.WHITE, palette.activeInk, t)
            val textSub = lerpArgb(Color.argb(192, 255, 255, 255), Color.argb(175, 18, 22, 30), t)

            if (item.colSpan == 1 && item.rowSpan == 1) {
                val glyphSz = min(w, h) * 0.47f
                val secCol = if (item.type == ControlType.CALCULATOR && t < 0.5f) palette.orangeAccent else iconCol
                iconDrawer.drawIcon(canvas, item.type, w * 0.5f, h * 0.5f, glyphSz, iconCol, isActive, sliderFrac, secCol, iconAnimFrac)
                if (item.type == ControlType.TIMER && bridge.timerRunning) {
                    subPaint.color = palette.orangeAccent
                    subPaint.textAlign = Paint.Align.CENTER
                    subPaint.textSize = 9.5f * dens
                    canvas.drawText(bridge.formatTimerMmSs(), w * 0.5f, h - 7f * dens, subPaint)
                }
                return
            }

            if (item.colSpan >= 2 && item.rowSpan == 1) {
                // Wide pill capsule (2x1 / 4x1 matching Focus ⌄ & Wi-Fi/BT)
                val badgeR = min(h * 0.34f, 18f * dens)
                val badgeCx = badgeR + 12f * dens
                val badgeCy = h * 0.5f
                if (item.type == ControlType.FOCUS) {
                    val fA = (40 + (32 * activeAnimFrac).roundToInt()).coerceIn(32, 92)
                    fillPaint.color = Color.argb(fA, 255, 255, 255)
                    canvas.drawCircle(badgeCx, badgeCy, badgeR, fillPaint)
                } else if (t < 0.96f) {
                    val bA = ((1f - t) * 40f).roundToInt().coerceIn(0, 44)
                    fillPaint.color = Color.argb(bA, 255, 255, 255)
                    canvas.drawCircle(badgeCx, badgeCy, badgeR, fillPaint)
                }
                iconDrawer.drawIcon(canvas, item.type, badgeCx, badgeCy, badgeR * 1.18f, iconCol, isActive, sliderFrac, iconCol, iconAnimFrac)

                val tx = badgeCx + badgeR + 10f * dens
                val availW = max(30f * dens, w - tx - 14f * dens)
                titlePaint.color = textPrimary
                titlePaint.textAlign = Paint.Align.LEFT
                titlePaint.textSize = 13f * dens
                val titleStr = TextUtils.ellipsize(item.type.shortTitleAr, titlePaint, availW, TextUtils.TruncateAt.END).toString()
                if (item.type == ControlType.FOCUS && !isActive) {
                    canvas.drawText(titleStr, tx, h * 0.5f + 4.5f * dens, titlePaint)
                    val chevX = min(w - 14f * dens, tx + titlePaint.measureText(titleStr) + 7f * dens)
                    gripPaint.color = Color.argb(175, 255, 255, 255)
                    gripPaint.strokeWidth = 1.6f * dens
                    canvas.drawLine(chevX - 3f * dens, h * 0.5f - 0.5f * dens, chevX, h * 0.5f + 2.5f * dens, gripPaint)
                    canvas.drawLine(chevX, h * 0.5f + 2.5f * dens, chevX + 3f * dens, h * 0.5f - 0.5f * dens, gripPaint)
                    gripPaint.strokeWidth = 3.2f * dens
                } else {
                    canvas.drawText(titleStr, tx, h * 0.45f, titlePaint)
                    subPaint.color = textSub
                    subPaint.textAlign = Paint.Align.LEFT
                    subPaint.textSize = 11f * dens
                    val subStr = TextUtils.ellipsize(liveStatusText(), subPaint, availW, TextUtils.TruncateAt.END).toString()
                    canvas.drawText(subStr, tx, h * 0.72f, subPaint)
                }
                return
            }

            // Tall (1x2) or Large Square (2x2 / 4x2) card
            val glyphSz = min(w, h) * 0.32f
            iconDrawer.drawIcon(canvas, item.type, w * 0.5f, h * 0.38f, glyphSz, iconCol, isActive, sliderFrac, iconCol, iconAnimFrac)
            titlePaint.color = textPrimary
            titlePaint.textAlign = Paint.Align.CENTER
            titlePaint.textSize = 12.5f * dens
            canvas.drawText(item.type.shortTitleAr, w * 0.5f, h * 0.68f, titlePaint)
            subPaint.color = textSub
            subPaint.textAlign = Paint.Align.CENTER
            subPaint.textSize = 10.5f * dens
            canvas.drawText(liveStatusText(), w * 0.5f, h * 0.83f, subPaint)
        }

        private fun liveStatusText(): String = when (item.type) {
            ControlType.WIFI -> bridge.wifiStatusLabel()
            ControlType.BLUETOOTH -> bridge.bluetoothStatusLabel()
            ControlType.CELLULAR -> bridge.cellularStatusLabel()
            ControlType.AIRPLANE -> if (bridge.isAirplaneModeOn()) "مفعّل" else "متوقف"
            ControlType.HOTSPOT -> if (bridge.isHotspotEnabled()) "مفعّلة" else "متوقفة"
            ControlType.LOCATION -> if (bridge.isLocationEnabled()) "مفعّل" else "متوقف"
            ControlType.FOCUS -> if (bridge.isFocusOn()) "مفعّل" else "متوقف"
            ControlType.ROTATION -> if (bridge.isRotationLocked()) "مقفول" else "تلقائي"
            ControlType.MUTE -> bridge.ringerLabelAr()
            ControlType.FLASHLIGHT -> if (bridge.isTorchOn()) "مضاء (${bridge.torchLevel})" else "مطفأ"
            ControlType.BATTERY -> "${bridge.readBatterySnapshot().pct}%"
            ControlType.TIMER -> bridge.formatTimerMmSs()
            ControlType.DARK_MODE -> if (bridge.isDarkModeActive()) "داكن" else if (bridge.eyeComfortOn) "راحة العين" else "عادي"
            ControlType.KEEP_AWAKE -> if (bridge.keepScreenOn) "مضاء دائماً" else "تلقائي"
            else -> item.type.category.titleAr
        }

        private fun drawEditChrome(canvas: Canvas, w: Float, h: Float, r: Float) {
            // Top-left (-) remove badge
            val br = 11f * dens
            val bx = br + 4f * dens
            val by = br + 4f * dens
            fillPaint.color = Color.argb(230, 226, 232, 240)
            canvas.drawCircle(bx, by, br, fillPaint)
            fillPaint.color = Color.rgb(24, 28, 36)
            canvas.drawRoundRect(bx - 5f * dens, by - 1.3f * dens, bx + 5f * dens, by + 1.3f * dens, 2f, 2f, fillPaint)

            // Bottom-right curved iOS 18/26 Resize Handle matching tile corner curve
            gripPaint.color = Color.argb(235, 255, 255, 255)
            val arcR = max(12f * dens, min(r - 3f * dens, 24f * dens))
            val inset = 5f * dens
            rect.set(w - arcR * 2f - inset, h - arcR * 2f - inset, w - inset, h - inset)
            canvas.drawArc(rect, 10f, 70f, false, gripPaint)
        }
    }

    // ─────────────── Page 1: Full Media & Audio Page (♪) ───────────────
    private inner class DedicatedMediaPageView(context: Context) : FrameLayout(context) {
        private val card = MediaFullGlassCard(context)
        private val artWrap: FrameLayout
        private val artIv: ImageView
        private val titleTv: TextView
        private val artistTv: TextView
        private val eqView: MediaEqualizerView
        private val playBtn: PageTransportBtn
        private val curTv: TextView
        private val remTv: TextView
        private val seekBar: PageHorizontalSlider
        private val volBar: PageHorizontalSlider

        init {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((20f * dens).roundToInt(), (20f * dens).roundToInt(), (20f * dens).roundToInt(), (20f * dens).roundToInt())
            }
            artWrap = object : FrameLayout(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val availW = MeasureSpec.getSize(widthMeasureSpec)
                    val sz = min(availW, (256f * dens).roundToInt()).coerceAtLeast((140f * dens).roundToInt())
                    val exact = MeasureSpec.makeMeasureSpec(sz, MeasureSpec.EXACTLY)
                    super.onMeasure(exact, exact)
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (16f * dens).roundToInt()
                }
            }
            artIv = ImageView(context).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, v.width, v.height, 22f * dens)
                    }
                }
            }
            artWrap.addView(artIv)

            val metaRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = LAYOUT_DIRECTION_LTR
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (14f * dens).roundToInt()
                }
            }
            val metaTextCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (12f * dens).roundToInt()
                }
            }
            titleTv = TextView(context).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.START
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            artistTv = TextView(context).apply {
                setTextColor(Color.argb(188, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.START
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            metaTextCol.addView(titleTv)
            metaTextCol.addView(artistTv)
            eqView = MediaEqualizerView(context).apply {
                layoutParams = LinearLayout.LayoutParams((26f * dens).roundToInt(), (18f * dens).roundToInt())
            }
            metaRow.addView(metaTextCol)
            metaRow.addView(eqView)

            seekBar = PageHorizontalSlider(context) { r -> media.seekRatio(r) }.apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (22f * dens).roundToInt())
            }
            val tRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = LAYOUT_DIRECTION_LTR
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (14f * dens).roundToInt()
                }
            }
            curTv = TextView(context).apply {
                text = "0:00"
                setTextColor(Color.argb(172, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            remTv = TextView(context).apply {
                text = "-0:00"
                gravity = Gravity.END
                setTextColor(Color.argb(172, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            tRow.addView(curTv)
            tRow.addView(remTv)

            val ctrlRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutDirection = LAYOUT_DIRECTION_LTR
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (16f * dens).roundToInt()
                }
            }
            val prev = PageTransportBtn(-1, solid = false, frameless = true) {
                onHaptic("pop")
                pendingSkipDir = -1
                media.prev()
            }
            playBtn = PageTransportBtn(0, solid = false, frameless = true) { onHaptic("pop"); media.togglePlay() }
            val next = PageTransportBtn(2, solid = false, frameless = true) {
                onHaptic("pop")
                pendingSkipDir = 1
                media.next()
            }
            ctrlRow.addView(prev, LinearLayout.LayoutParams(0, (50f * dens).roundToInt(), 1f))
            ctrlRow.addView(playBtn, LinearLayout.LayoutParams(0, (54f * dens).roundToInt(), 1.15f))
            ctrlRow.addView(next, LinearLayout.LayoutParams(0, (50f * dens).roundToInt(), 1f))

            val volRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = LAYOUT_DIRECTION_LTR
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (16f * dens).roundToInt()
                }
            }
            val spLow = object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    iconDrawer.drawSpeakerSymbol(canvas, width * 0.5f, height * 0.5f, min(width, height) * 0.44f, Color.argb(180, 255, 255, 255), 0)
                }
            }.apply {
                val s = (20f * dens).roundToInt()
                layoutParams = LinearLayout.LayoutParams(s, s)
            }
            volBar = PageHorizontalSlider(context) { r ->
                bridge.setStream01Async(AudioManager.STREAM_MUSIC, r)
                gridCanvas.refreshType(ControlType.VOLUME)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, (24f * dens).roundToInt(), 1f).apply {
                    marginStart = (8f * dens).roundToInt()
                    marginEnd = (8f * dens).roundToInt()
                }
            }
            val spHigh = object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    iconDrawer.drawSpeakerSymbol(canvas, width * 0.5f, height * 0.5f, min(width, height) * 0.44f, Color.argb(180, 255, 255, 255), 3)
                }
            }.apply {
                val s = (22f * dens).roundToInt()
                layoutParams = LinearLayout.LayoutParams(s, s)
            }
            volRow.addView(spLow)
            volRow.addView(volBar)
            volRow.addView(spHigh)

            val libBtn = makePill("مكتبة الموسيقى ↗", false) {
                onHaptic("pop")
                closeAnimated { bridge.openMusicLibraryShortcut() }
            }.apply {
                setPadding((20f * dens).roundToInt(), 0, (20f * dens).roundToInt(), 0)
            }

            box.addView(artWrap)
            box.addView(metaRow)
            box.addView(seekBar)
            box.addView(tRow)
            box.addView(ctrlRow)
            box.addView(volRow)
            box.addView(libBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, (38f * dens).roundToInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            card.addView(box)

            addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                leftMargin = (26f * dens).roundToInt()
                rightMargin = (46f * dens).roundToInt()
            })
        }

        private fun makePill(label: String, solid: Boolean, onClick: () -> Unit): TextView = TextView(context).apply {
            text = label
            setTextColor(if (solid) palette.activeInk else Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(if (solid) Color.argb(240, 255, 255, 255) else Color.argb(42, 255, 255, 255))
                cornerRadius = 999f
            }
            setOnClickListener { onClick() }
        }

        private var lastMediaArtKey: String? = null
        private var lastAppliedArt: Bitmap? = null

        fun refreshPalette() = card.invalidate()
        fun invalidateGlass() = card.invalidate()

        fun refreshVolumeSlider() {
            if (!volBar.dragging) volBar.setRatio(bridge.readStream01(AudioManager.STREAM_MUSIC))
        }

        fun syncMedia(
            track: TrackInfo,
            art: Bitmap?,
            playing: Boolean,
            posSec: Double,
            durSec: Double,
            songChanged: Boolean = false,
            skipDir: Int = 1
        ) {
            val dir = if (skipDir < 0) -1f else 1f
            titleTv.text = track.title
            artistTv.text = track.artist
            playBtn.setKind(if (playing) 1 else 0)
            eqView.setPlaying(playing)
            val key = "${track.title}|${track.c1}|${art != null}"
            if (art != null) {
                if (lastAppliedArt !== art || lastMediaArtKey != key) {
                    artIv.setImageBitmap(art)
                    lastAppliedArt = art
                    lastMediaArtKey = key
                }
            } else if (lastMediaArtKey != key) {
                val sz = (120f * dens).roundToInt()
                val b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(0f, 0f, sz.toFloat(), sz.toFloat(), intArrayOf(track.c1, track.c2, track.c3), null, Shader.TileMode.CLAMP)
                }
                c.drawRect(0f, 0f, sz.toFloat(), sz.toFloat(), p)
                artIv.setImageBitmap(b)
                lastAppliedArt = b
                lastMediaArtKey = key
            }

            if (songChanged && width > 0) {
                artWrap.animate().cancel()
                artWrap.translationX = dir * 34f * dens
                artWrap.scaleX = 0.78f
                artWrap.scaleY = 0.78f
                artWrap.alpha = 0.25f
                artWrap.animate()
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(500L)
                    .setInterpolator(OvershootInterpolator(1.85f))
                    .start()

                titleTv.animate().cancel()
                titleTv.translationX = dir * 26f * dens
                titleTv.scaleX = 0.92f
                titleTv.scaleY = 0.92f
                titleTv.alpha = 0.1f
                titleTv.animate()
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(440L)
                    .setInterpolator(OvershootInterpolator(1.65f))
                    .start()

                artistTv.animate().cancel()
                artistTv.translationX = dir * 20f * dens
                artistTv.alpha = 0.1f
                artistTv.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setStartDelay(42L)
                    .setDuration(440L)
                    .setInterpolator(OvershootInterpolator(1.55f))
                    .start()

                eqView.animate().cancel()
                eqView.scaleX = 0.72f
                eqView.scaleY = 0.72f
                eqView.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(400L)
                    .setInterpolator(OvershootInterpolator(2.1f))
                    .start()

                seekBar.animate().cancel()
                seekBar.scaleX = 0.96f
                seekBar.scaleY = 0.80f
                seekBar.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(380L)
                    .setInterpolator(OvershootInterpolator(1.85f))
                    .start()

                card.animate().cancel()
                card.scaleX = 0.968f
                card.scaleY = 0.968f
                card.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(430L)
                    .setInterpolator(OvershootInterpolator(2.0f))
                    .setUpdateListener { card.invalidate() }
                    .start()
            }

            val dur = max(1.0, durSec)
            if (!seekBar.dragging) seekBar.setRatio((posSec / dur).toFloat())
            curTv.text = "${posSec.roundToInt() / 60}:${(posSec.roundToInt() % 60).toString().padStart(2, '0')}"
            val rem = max(0, (dur - posSec).roundToInt())
            remTv.text = "-${rem / 60}:${(rem % 60).toString().padStart(2, '0')}"
            refreshVolumeSlider()
        }

        private inner class MediaEqualizerView(context: Context) : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            private val r = RectF()
            private var active = false

            fun setPlaying(playing: Boolean) {
                if (active != playing) {
                    active = playing
                    invalidate()
                }
            }

            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                if (w <= 1f || h <= 1f) return
                val bars = 5
                val bw = w / (bars * 1.9f)
                val step = (w - bw) / (bars - 1)
                val t = if (active) (SystemClock.uptimeMillis() % 12000L) / 1000f else 0f
                val phases = floatArrayOf(0.2f, 1.3f, 2.5f, 0.9f, 3.1f)
                val baseH = floatArrayOf(0.42f, 0.72f, 0.56f, 0.88f, 0.48f)
                p.color = Color.argb(215, 255, 255, 255)
                for (i in 0 until bars) {
                    val frac = if (active) {
                        val wave = 0.5f + 0.5f * sin(t * 7.2f + phases[i])
                        (0.28f + wave * 0.68f * baseH[i]).coerceIn(0.22f, 1f)
                    } else {
                        0.26f + baseH[i] * 0.16f
                    }
                    val bh = h * frac
                    val bx = i * step
                    val top = (h - bh) * 0.5f
                    r.set(bx, top, bx + bw, top + bh)
                    canvas.drawRoundRect(r, bw * 0.5f, bw * 0.5f, p)
                }
                if (active && this@DedicatedMediaPageView.visibility == VISIBLE && this@ControlCenterOverlayView.visibility == VISIBLE) {
                    postInvalidateOnAnimation()
                }
            }
        }

        private inner class MediaFullGlassCard(context: Context) : FrameLayout(context) {
            private val glass = LiquidGlassCardHelper(
                backdrop, perf, 40f, 20f, 15.5f, 1.48f, 0f, 0f,
                useBlurredBackdrop = true, crystalGlassMode = false,
                clockInnerOp = 1f, clockInnerThick = 0.3f, clockInnerAngleDeg = 76f, clockInnerFade = 1f,
                clockInnerColor = Color.WHITE
            )
            init { setWillNotDraw(false) }
            override fun onDraw(canvas: Canvas) {
                getLocationInWindow(tmpWinLoc)
                this@ControlCenterOverlayView.getLocationInWindow(tmpHostLoc)
                glass.draw(this, canvas, palette.groupGlassBg, (tmpWinLoc[0] - tmpHostLoc[0]).toFloat(), (tmpWinLoc[1] - tmpHostLoc[1]).toFloat())
            }
        }
    }

    // ─────────────── Page 2: Full Connectivity Page (📡) ───────────────
    private inner class DedicatedConnectivityPageView(context: Context) : ScrollView(context) {
        private val unifiedCard = ConnectivityUnifiedGlassCard(context)
        private val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            setPadding((18f * dens).roundToInt(), (10f * dens).roundToInt(), (18f * dens).roundToInt(), (10f * dens).roundToInt())
        }
        private val rowRefreshers = ArrayList<() -> Unit>()

        init {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            unifiedCard.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            val outerWrap = FrameLayout(context).apply {
                setPadding((24f * dens).roundToInt(), (14f * dens).roundToInt(), (44f * dens).roundToInt(), (24f * dens).roundToInt())
                addView(unifiedCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            }
            addView(outerWrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            buildRows()
        }

        private fun buildRows() {
            col.removeAllViews()
            rowRefreshers.clear()
            val types = listOf(
                ControlType.AIRPLANE,
                ControlType.WIFI,
                ControlType.CELLULAR,
                ControlType.BLUETOOTH,
                ControlType.HOTSPOT,
                ControlType.LOCATION
            )
            for ((idx, t) in types.withIndex()) {
                if (idx > 0) {
                    col.addView(View(context).apply {
                        setBackgroundColor(Color.argb(26, 255, 255, 255))
                        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, max(1, (0.65f * dens).roundToInt())).apply {
                            marginStart = (56f * dens).roundToInt()
                        }
                    })
                }
                col.addView(makeUnifiedRow(t))
            }
        }

        private fun makeUnifiedRow(type: ControlType): View {
            var active = false
            var iconAnim = 1f
            var iconAnimObj: ValueAnimator? = null
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                setPadding((4f * dens).roundToInt(), (10f * dens).roundToInt(), (4f * dens).roundToInt(), (10f * dens).roundToInt())
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (62f * dens).roundToInt())
            }
            val iconV = object : View(context) {
                private val p = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(canvas: Canvas) {
                    val accent = when (type) {
                        ControlType.AIRPLANE -> palette.orangeAccent
                        ControlType.CELLULAR, ControlType.HOTSPOT -> palette.greenAccent
                        ControlType.LOCATION -> palette.cyanAccent
                        else -> palette.blueAccent
                    }
                    p.color = if (active) accent else Color.argb(44, 255, 255, 255)
                    canvas.drawCircle(width * 0.5f, height * 0.5f, min(width, height) * 0.5f, p)
                    iconDrawer.drawIcon(canvas, type, width * 0.5f, height * 0.5f, min(width, height) * 0.56f, Color.WHITE, active, 1f, Color.WHITE, iconAnim)
                }
            }.apply {
                val s = (42f * dens).roundToInt()
                layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (14f * dens).roundToInt() }
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleTv = TextView(context).apply {
                text = type.titleAr
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val statusTv = TextView(context).apply {
                setTextColor(Color.argb(185, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }
            textCol.addView(titleTv)
            textCol.addView(statusTv)

            val pillTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
            }

            val refresher = {
                val (a, sub) = when (type) {
                    ControlType.AIRPLANE -> bridge.isAirplaneModeOn() to if (bridge.isAirplaneModeOn()) "مفعّل" else "متوقف"
                    ControlType.WIFI -> bridge.isWifiEnabled() to bridge.wifiStatusLabel()
                    ControlType.CELLULAR -> bridge.isCellularConnected() to bridge.cellularStatusLabel()
                    ControlType.BLUETOOTH -> bridge.isBluetoothEnabled() to bridge.bluetoothStatusLabel()
                    ControlType.HOTSPOT -> bridge.isHotspotEnabled() to if (bridge.isHotspotEnabled()) "مفعّلة" else "مشاركة الشبكة لاسلكياً"
                    ControlType.LOCATION -> bridge.isLocationEnabled() to if (bridge.isLocationEnabled()) "مفعّل" else "متوقف"
                    else -> false to ""
                }
                active = a
                statusTv.text = sub
                if (active) {
                    pillTv.text = "نشط"
                    pillTv.setTextColor(Color.WHITE)
                    pillTv.setPadding((10f * dens).roundToInt(), (4f * dens).roundToInt(), (10f * dens).roundToInt(), (4f * dens).roundToInt())
                    pillTv.background = GradientDrawable().apply {
                        setColor(Color.argb(46, 255, 255, 255))
                        cornerRadius = 999f
                    }
                } else {
                    pillTv.text = "›"
                    pillTv.setTextColor(Color.argb(150, 255, 255, 255))
                    pillTv.setPadding(0, 0, 0, 0)
                    pillTv.background = null
                }
                iconV.invalidate()
            }
            rowRefreshers.add(refresher)
            refresher()

            row.addView(iconV)
            row.addView(textCol)
            row.addView(pillTv)
            row.setOnClickListener {
                onHaptic("pop")
                row.animate().cancel()
                row.scaleX = 0.94f
                row.scaleY = 0.94f
                row.animate().scaleX(1f).scaleY(1f).setDuration(280L).setInterpolator(OvershootInterpolator(1.8f)).start()
                when (type) {
                    ControlType.AIRPLANE -> bridge.toggleAirplane()
                    ControlType.WIFI -> bridge.toggleWifiOrPanel()
                    ControlType.CELLULAR -> bridge.toggleCellular()
                    ControlType.BLUETOOTH -> bridge.toggleBluetoothOrSettings()
                    ControlType.HOTSPOT -> bridge.toggleHotspot()
                    ControlType.LOCATION -> bridge.toggleLocation()
                    else -> {}
                }
                refresh()
                iconAnimObj?.cancel()
                iconAnimObj = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 460L
                    interpolator = LinearInterpolator()
                    addUpdateListener { a ->
                        iconAnim = a.animatedValue as Float
                        iconV.invalidate()
                    }
                    start()
                }
                gridCanvas.refreshAllTileStates(animate = true)
            }
            return row
        }

        fun refresh() = rowRefreshers.forEach { it() }
        fun refreshPalette() = unifiedCard.invalidate()
        fun invalidateGlass() = unifiedCard.invalidate()

        private inner class ConnectivityUnifiedGlassCard(context: Context) : FrameLayout(context) {
            private val glass = LiquidGlassCardHelper(
                backdrop, perf, 38f, 20f, 15.5f, 1.48f, 0f, 0f,
                useBlurredBackdrop = true, crystalGlassMode = false,
                clockInnerOp = 1f, clockInnerThick = 0.3f, clockInnerAngleDeg = 76f, clockInnerFade = 1f,
                clockInnerColor = Color.WHITE
            )
            init { setWillNotDraw(false) }
            override fun onDraw(canvas: Canvas) {
                getLocationInWindow(tmpWinLoc)
                this@ControlCenterOverlayView.getLocationInWindow(tmpHostLoc)
                glass.draw(this, canvas, palette.groupGlassBg, (tmpWinLoc[0] - tmpHostLoc[0]).toFloat(), (tmpWinLoc[1] - tmpHostLoc[1]).toFloat())
            }
        }
    }

    // ─────────────── Edit Customization Bottom Dock (Width, Height, Content) ───────────────
    private inner class EditCustomizeDock(context: Context) : FrameLayout(context) {
        private val widthSeek: PageHorizontalSlider
        private val heightSeek: PageHorizontalSlider
        private val widthLbl: TextView
        private val heightLbl: TextView
        private val dockGlass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 32f,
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
        private val box: LinearLayout

        init {
            setWillNotDraw(false)
            box = object : LinearLayout(context) {
                init { setWillNotDraw(false) }
                override fun onDraw(canvas: Canvas) {
                    getLocationInWindow(tmpWinLoc)
                    this@ControlCenterOverlayView.getLocationInWindow(tmpHostLoc)
                    val dockTint = Color.argb(120, Color.red(palette.modalGlassBg), Color.green(palette.modalGlassBg), Color.blue(palette.modalGlassBg))
                    dockGlass.draw(this, canvas, dockTint, (tmpWinLoc[0] - tmpHostLoc[0]).toFloat(), (tmpWinLoc[1] - tmpHostLoc[1]).toFloat())
                }
            }.apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                setPadding((14f * dens).roundToInt(), (12f * dens).roundToInt(), (14f * dens).roundToInt(), (12f * dens).roundToInt())
            }

            // Row 1: Add Control + Auto-Tidy + Layout Presets
            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (10f * dens).roundToInt()
                }
            }
            val addCtrlBtn = TextView(context).apply {
                text = "+ إضافة"
                setTextColor(Color.rgb(18, 22, 30))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((12f * dens).roundToInt(), (8f * dens).roundToInt(), (12f * dens).roundToInt(), (8f * dens).roundToInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(232, 248, 250, 255))
                    cornerRadius = 999f
                }
                setOnClickListener {
                    onHaptic("pop")
                    addGalleryOverlay.open()
                }
            }
            topRow.addView(addCtrlBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (6f * dens).roundToInt()
            })

            val tidyBtn = TextView(context).apply {
                text = "ترتيب"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((10f * dens).roundToInt(), (7f * dens).roundToInt(), (10f * dens).roundToInt(), (7f * dens).roundToInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(56, 255, 255, 255))
                    cornerRadius = 999f
                }
                setOnClickListener {
                    onHaptic("pop")
                    gridCanvas.compactControls()
                }
            }
            topRow.addView(tidyBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (6f * dens).roundToInt()
            })

            for (preset in ControlLayoutPreset.entries) {
                val chip = TextView(context).apply {
                    text = preset.labelAr
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding((6f * dens).roundToInt(), (7f * dens).roundToInt(), (6f * dens).roundToInt(), (7f * dens).roundToInt())
                    background = GradientDrawable().apply {
                        setColor(Color.argb(38, 255, 255, 255))
                        cornerRadius = 999f
                    }
                    setOnClickListener {
                        onHaptic("pop")
                        gridCanvas.applyPreset(preset)
                    }
                }
                val wWeight = if (preset == ControlLayoutPreset.IOS26_WIDE) 1.35f else 1f
                topRow.addView(chip, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, wWeight).apply {
                    marginEnd = (5f * dens).roundToInt()
                })
            }
            box.addView(topRow)

            // Row 2: Live Panel Width + Tile Height sliders
            val slidersRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
            val wCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (10f * dens).roundToInt()
                }
            }
            widthLbl = TextView(context).apply {
                setTextColor(Color.argb(220, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            widthSeek = PageHorizontalSlider(context) { r ->
                ccConfig.panelWidthPct = (72 + (r * 28f)).roundToInt().coerceIn(72, 100)
                widthLbl.text = "العرض: ${ccConfig.panelWidthPct}%"
                gridCanvas.relayoutGrid(animated = false)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (20f * dens).roundToInt()).apply {
                    topMargin = (4f * dens).roundToInt()
                }
            }
            wCol.addView(widthLbl)
            wCol.addView(widthSeek)

            val hCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            heightLbl = TextView(context).apply {
                setTextColor(Color.argb(220, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            heightSeek = PageHorizontalSlider(context) { r ->
                ccConfig.tileHeightScalePct = (76 + (r * 58f)).roundToInt().coerceIn(76, 134)
                heightLbl.text = "الطول: ${ccConfig.tileHeightScalePct}%"
                gridCanvas.relayoutGrid(animated = false)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (20f * dens).roundToInt()).apply {
                    topMargin = (4f * dens).roundToInt()
                }
            }
            hCol.addView(heightLbl)
            hCol.addView(heightSeek)

            slidersRow.addView(wCol)
            slidersRow.addView(hCol)
            box.addView(slidersRow)

            addView(box, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                leftMargin = (14f * dens).roundToInt()
                rightMargin = (14f * dens).roundToInt()
            })
            syncFromConfig()
        }

        fun updateSafeBottom(bottomPx: Int) {
            setPadding(0, 0, 0, bottomPx + (12f * dens).roundToInt())
        }

        fun syncFromConfig() {
            widthLbl.text = "العرض: ${ccConfig.panelWidthPct}%"
            heightLbl.text = "الطول: ${ccConfig.tileHeightScalePct}%"
            widthSeek.setRatio((ccConfig.panelWidthPct - 72) / 28f)
            heightSeek.setRatio((ccConfig.tileHeightScalePct - 76) / 58f)
        }

        fun refreshPalette() {
            box.invalidate()
            invalidate()
        }
    }

    // ─────────────── Add a Control Gallery Sheet ───────────────
    private inner class AddControlGalleryOverlay(context: Context) : FrameLayout(context) {
        private val sheetGlass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 36f,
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
        private val sheet = object : LinearLayout(context) {
            init { setWillNotDraw(false) }
            override fun onDraw(canvas: Canvas) {
                getLocationInWindow(tmpWinLoc)
                this@ControlCenterOverlayView.getLocationInWindow(tmpHostLoc)
                val sheetTint = Color.argb(132, Color.red(palette.modalGlassBg), Color.green(palette.modalGlassBg), Color.blue(palette.modalGlassBg))
                sheetGlass.draw(this, canvas, sheetTint, (tmpWinLoc[0] - tmpHostLoc[0]).toFloat(), (tmpWinLoc[1] - tmpHostLoc[1]).toFloat())
            }
        }
        val isOpen: Boolean get() = visibility == VISIBLE

        init {
            setBackgroundColor(Color.argb(145, 6, 8, 14))
            isClickable = true
            sheet.orientation = LinearLayout.VERTICAL
            sheet.layoutDirection = LAYOUT_DIRECTION_RTL
            sheet.setPadding((16f * dens).roundToInt(), (16f * dens).roundToInt(), (16f * dens).roundToInt(), (18f * dens).roundToInt())

            val topBar = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (12f * dens).roundToInt()
                }
                val title = TextView(context).apply {
                    text = "إضافة عنصر إلى مركز التحكم"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL)
                }
                val close = TextView(context).apply {
                    text = "إغلاق"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    setPadding((12f * dens).roundToInt(), (6f * dens).roundToInt(), (12f * dens).roundToInt(), (6f * dens).roundToInt())
                    background = GradientDrawable().apply {
                        setColor(Color.argb(42, 255, 255, 255))
                        cornerRadius = 999f
                    }
                    layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL)
                    setOnClickListener { close() }
                }
                addView(title)
                addView(close)
            }
            sheet.addView(topBar)

            val scroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (380f * dens).roundToInt())
            }
            val listCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            for (cat in ControlCategory.entries) {
                val catHdr = TextView(context).apply {
                    text = cat.titleAr
                    setTextColor(Color.argb(175, 255, 255, 255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = (10f * dens).roundToInt()
                        bottomMargin = (6f * dens).roundToInt()
                    }
                }
                listCol.addView(catHdr)

                val catItems = ControlType.entries.filter { it.category == cat }
                for (i in catItems.indices step 2) {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = (8f * dens).roundToInt()
                        }
                    }
                    for (j in 0..1) {
                        if (i + j < catItems.size) {
                            val type = catItems[i + j]
                            row.addView(makeGalleryItem(type), LinearLayout.LayoutParams(0, (56f * dens).roundToInt(), 1f).apply {
                                if (j == 0) marginEnd = (8f * dens).roundToInt()
                            })
                        } else {
                            row.addView(View(context), LinearLayout.LayoutParams(0, (56f * dens).roundToInt(), 1f))
                        }
                    }
                    listCol.addView(row)
                }
            }
            scroll.addView(listCol)
            sheet.addView(scroll)

            addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                val m = (10f * dens).roundToInt()
                setMargins(m, 0, m, (12f * dens).roundToInt())
            })
            setOnClickListener { close() }
            sheet.setOnClickListener { }
        }

        private fun makeGalleryItem(type: ControlType): View {
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((10f * dens).roundToInt(), 0, (10f * dens).roundToInt(), 0)
                background = GradientDrawable().apply {
                    setColor(Color.argb(32, 255, 255, 255))
                    cornerRadius = 22f * dens
                }
                val ico = object : View(context) {
                    override fun onDraw(canvas: Canvas) {
                        iconDrawer.drawIcon(canvas, type, width * 0.5f, height * 0.5f, min(width, height) * 0.72f, Color.WHITE, true, 0.7f, palette.orangeAccent)
                    }
                }.apply {
                    val s = (30f * dens).roundToInt()
                    layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (8f * dens).roundToInt() }
                }
                val lbl = TextView(context).apply {
                    text = type.shortTitleAr
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                addView(ico)
                addView(lbl)
                setOnClickListener {
                    onHaptic("pop")
                    gridCanvas.addControlItem(type)
                    close()
                }
            }
        }

        fun open() {
            visibility = VISIBLE
            sheet.translationY = 380f * dens
            alpha = 0f
            animate().alpha(1f).setDuration(200L).start()
            sheet.animate().translationY(0f).setDuration(300L).setInterpolator(OvershootInterpolator(1.05f)).start()
        }

        fun close() {
            if (visibility != VISIBLE) return
            animate().alpha(0f).setDuration(180L).start()
            sheet.animate().translationY(380f * dens).setDuration(190L).withEndAction {
                visibility = GONE
            }.start()
        }

        fun refreshPalette() {
            sheet.invalidate()
            invalidate()
        }
    }

    // ─────────────── Reusable Smooth Horizontal Slider ───────────────
    private inner class PageHorizontalSlider(
        context: Context,
        private val onChange: (Float) -> Unit
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val path = Path()
        private var ratio = 0.5f
        var dragging = false
            private set

        fun setRatio(r: Float) {
            ratio = r.coerceIn(0f, 1f)
            invalidate()
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    ratio = (ev.x / max(1f, width.toFloat())).coerceIn(0f, 1f)
                    onChange(ratio)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        override fun onDraw(canvas: Canvas) {
            val trackH = min(height.toFloat(), 6.5f * dens)
            val top = (height - trackH) * 0.5f
            val bot = top + trackH
            val r = trackH * 0.5f
            rect.set(0f, top, width.toFloat(), bot)
            paint.color = Color.argb(54, 255, 255, 255)
            canvas.drawRoundRect(rect, r, r, paint)
            path.reset()
            path.addRoundRect(rect, r, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(path)
            paint.color = Color.argb(242, 255, 255, 255)
            canvas.drawRect(0f, top, width * ratio, bot, paint)
            canvas.restore()
        }
    }

    private inner class PageTransportBtn(
        private var kind: Int,
        private val solid: Boolean,
        private val frameless: Boolean = false,
        private val onTap: () -> Unit
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        fun setKind(newKind: Int) {
            if (kind != newKind) {
                kind = newKind
                invalidate()
            }
        }

        init {
            setOnClickListener {
                animate().cancel()
                scaleX = 0.84f
                scaleY = 0.84f
                animate().scaleX(1f).scaleY(1f).setDuration(320L).setInterpolator(OvershootInterpolator(2.2f)).start()
                onTap()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (!frameless) {
                rect.set(0f, 0f, w, h)
                val rad = h * 0.5f
                bgPaint.color = if (solid) Color.argb(240, 255, 255, 255) else Color.argb(42, 255, 255, 255)
                canvas.drawRoundRect(rect, rad, rad, bgPaint)
            }
            val ink = if (!frameless && solid) palette.activeInk else Color.WHITE
            val iconScale = if (frameless) (if (kind == 0 || kind == 1) 0.52f else 0.44f) else 0.38f
            iconDrawer.drawTransport(canvas, w * 0.5f, h * 0.5f, min(w, h) * iconScale, kind, ink)
        }
    }

    private fun lerpArgb(c0: Int, c1: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (Color.alpha(c0) + (Color.alpha(c1) - Color.alpha(c0)) * f).roundToInt()
        val r = (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * f).roundToInt()
        val g = (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * f).roundToInt()
        val b = (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * f).roundToInt()
        return Color.argb(a, r, g, b)
    }
}
