package com.oclock.liquidglass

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
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Haptic-Touch Long-Press Expanded View (iPhone iOS 18 / 26 Liquid Glass Style):
 * - Background Control Center tiles smoothly recede (scale down & fade out) while deep blurred wallpaper remains.
 * - Frameless floating capsules for Brightness, Volume, and Torch — matching real iOS Control Center.
 * - Ultra-soft 38dp Liquid Glass Squircle with airy list rows (zero boxy nested cards) for Connectivity, Focus, Media, Timer, and Calculator.
 * - 1:1 interactive swipe-down/up dismissal and Choreographer spring morphing back into the exact source tile.
 */
@SuppressLint("ClickableViewAccessibility")
class ControlCenterExpandedModal(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor,
    private val bridge: ControlDeviceBridge,
    private val media: MediaController,
    private val iconDrawer: ControlIconDrawer,
    private val onModalProgressChanged: (Float) -> Unit,
    private val onRequestRefreshTiles: () -> Unit,
    private val onCloseHostControlCenter: () -> Unit,
    private val onHaptic: (String) -> Unit
) : FrameLayout(context) {

    private val dens = resources.displayMetrics.density
    private var palette = ControlCenterTheme.fromBitmap(null)

    private var activeType: ControlType? = null
    private val originRect = RectF()
    private var useCardShell = true

    // Spring open/close progress (0 = hidden/in tile, 1 = full centered expanded view)
    private var prog = 0f
    private var progVel = 0f
    private var targetProg = 0f
    private var springRunning = false
    private var lastFrameNs = 0L

    val isOpen: Boolean
        get() = visibility == VISIBLE && (targetProg > 0.5f || prog > 0.02f)

    // Visual hosts: centered morphing stage + frameless vs glass-squircle container
    private val morphStage: FrameLayout
    private val cardHost: GlassModalCard
    private val framelessHost: LinearLayout
    private val contentBox: LinearLayout
    private val wallMatrix = Matrix()
    private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Swipe-to-dismiss tracking
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var dragPtrId = MotionEvent.INVALID_POINTER_ID
    private var downRawX = 0f
    private var downRawY = 0f
    private var dragOffsetY = 0f
    private var swipingDismiss = false
    private var vt: VelocityTracker? = null

    // Dynamic state holders
    private var onTimerRefresh: (() -> Unit)? = null
    private var connectivityRowRefreshers = ArrayList<() -> Unit>()
    private var mediaTitleTv: TextView? = null
    private var mediaSubTv: TextView? = null
    private var mediaArtIv: ImageView? = null
    private var mediaPlayBtn: TransportGlyphButton? = null
    private var mediaSeekView: ModalSliderView? = null
    private var mediaTimeCurTv: TextView? = null
    private var mediaTimeRemTv: TextView? = null
    private var lastModalArtKey: String? = null
    private var lastModalArtBmp: Bitmap? = null
    private var modalSkipDir = 1
    private var activeTorchLevel = 3
    private var calcDisplayStr = "0"
    private var calcAccum = 0.0
    private var calcPendingOp = ""
    private var calcClearOnNext = true

    private val springCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!springRunning) return
            val dt = if (lastFrameNs == 0L) 0.016f
            else ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            lastFrameNs = frameTimeNanos

            val opening = targetProg > 0.5f
            val omega = if (opening) 15.0f else 19.0f
            val zeta = if (opening) 0.78f else 0.94f
            val f = (targetProg - prog) * (omega * omega) - progVel * (2f * zeta * omega)
            progVel += f * dt
            prog = (prog + progVel * dt).coerceIn(0f, 1.08f)

            applyMorphTransform()
            invalidate()

            val settled = abs(targetProg - prog) < 0.0025f && abs(progVel) < 0.018f
            if (settled) {
                prog = targetProg
                progVel = 0f
                springRunning = false
                lastFrameNs = 0L
                applyMorphTransform()
                if (targetProg <= 0.01f) {
                    finishCloseCleanup()
                }
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    init {
        setWillNotDraw(false)
        visibility = GONE
        isClickable = true
        isFocusable = true
        layoutDirection = LAYOUT_DIRECTION_LTR
        clipChildren = false
        clipToPadding = false

        morphStage = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }

        cardHost = GlassModalCard(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        framelessHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        contentBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        morphStage.addView(cardHost)
        morphStage.addView(framelessHost)
        addView(morphStage)

        setOnClickListener {
            onHaptic("tick")
            close()
        }
    }

    fun applyPalette(p: ControlCenterPalette) {
        palette = p
        cardHost.invalidate()
        invalidate()
    }

    fun open(type: ControlType, tileOriginInRoot: RectF) {
        activeType = type
        originRect.set(tileOriginInRoot)
        dragOffsetY = 0f
        swipingDismiss = false

        useCardShell = type !in setOf(ControlType.BRIGHTNESS, ControlType.VOLUME, ControlType.FLASHLIGHT)

        cardHost.removeAllViews()
        framelessHost.removeAllViews()
        contentBox.removeAllViews()
        connectivityRowRefreshers.clear()

        if (useCardShell) {
            cardHost.visibility = VISIBLE
            framelessHost.visibility = GONE
            contentBox.setPadding((18f * dens).roundToInt(), (18f * dens).roundToInt(), (18f * dens).roundToInt(), (18f * dens).roundToInt())
            cardHost.addView(contentBox)
        } else {
            cardHost.visibility = GONE
            framelessHost.visibility = VISIBLE
            contentBox.setPadding(0, 0, 0, 0)
            framelessHost.addView(contentBox)
        }

        buildContentFor(type)
        visibility = VISIBLE

        val screenW = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val targetW = if (useCardShell) {
            min((336f * dens).roundToInt(), max((250f * dens).roundToInt(), screenW - (40f * dens).roundToInt()))
        } else {
            min((348f * dens).roundToInt(), max((260f * dens).roundToInt(), screenW - (32f * dens).roundToInt()))
        }
        (morphStage.layoutParams as LayoutParams).width = targetW
        morphStage.requestLayout()

        targetProg = 1f
        if (prog < 0.02f) {
            prog = 0.05f
            progVel = 2.0f
        }
        applyMorphTransform()
        startSpring()
    }

    fun close(vyPxPerSec: Float = 0f) {
        if (visibility != VISIBLE) return
        targetProg = 0f
        if (abs(vyPxPerSec) > 160f * dens) {
            progVel = min(progVel, -abs(vyPxPerSec / (900f * dens)).coerceIn(0.4f, 3.2f))
        }
        startSpring()
    }

    private fun finishCloseCleanup() {
        visibility = GONE
        activeType = null
        dragOffsetY = 0f
        swipingDismiss = false
        onTimerRefresh = null
        connectivityRowRefreshers.clear()
        mediaTitleTv = null
        mediaSubTv = null
        mediaArtIv = null
        mediaPlayBtn = null
        mediaSeekView = null
        lastModalArtKey = null
        lastModalArtBmp = null
        cardHost.removeAllViews()
        framelessHost.removeAllViews()
        contentBox.removeAllViews()
        onModalProgressChanged(0f)
    }

    fun syncMediaState(
        track: TrackInfo,
        art: Bitmap?,
        playing: Boolean,
        posSec: Double,
        durSec: Double,
        songChanged: Boolean = false,
        skipDir: Int = 1
    ) {
        if (activeType != ControlType.MEDIA || visibility != VISIBLE) return
        val dir = (if (songChanged) skipDir else modalSkipDir).let { if (it < 0) -1f else 1f }
        mediaTitleTv?.text = track.title
        mediaSubTv?.text = track.artist
        mediaPlayBtn?.setTransportKind(if (playing) 1 else 0)
        mediaArtIv?.let { iv ->
            val key = "${track.title}|${track.c1}|${art != null}"
            if (art != null) {
                if (lastModalArtBmp !== art || lastModalArtKey != key) {
                    iv.setImageBitmap(art)
                    lastModalArtBmp = art
                    lastModalArtKey = key
                }
            } else if (lastModalArtKey != key) {
                val sz = (92f * dens).roundToInt()
                val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(0f, 0f, sz.toFloat(), sz.toFloat(), intArrayOf(track.c1, track.c2, track.c3), null, Shader.TileMode.CLAMP)
                }
                c.drawRect(0f, 0f, sz.toFloat(), sz.toFloat(), p)
                iv.setImageBitmap(bmp)
                lastModalArtBmp = bmp
                lastModalArtKey = key
            }
            if (songChanged && width > 0) {
                iv.animate().cancel()
                iv.translationX = dir * 24f * dens
                iv.scaleX = 0.78f
                iv.scaleY = 0.78f
                iv.alpha = 0.25f
                iv.animate()
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(480L)
                    .setInterpolator(OvershootInterpolator(1.85f))
                    .start()
            }
        }
        if (songChanged && width > 0) {
            mediaTitleTv?.let { tv ->
                tv.animate().cancel()
                tv.translationX = dir * 22f * dens
                tv.scaleX = 0.92f
                tv.scaleY = 0.92f
                tv.alpha = 0.12f
                tv.animate()
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(420L)
                    .setInterpolator(OvershootInterpolator(1.65f))
                    .start()
            }
            mediaSubTv?.let { st ->
                st.animate().cancel()
                st.translationX = dir * 16f * dens
                st.alpha = 0.12f
                st.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setStartDelay(38L)
                    .setDuration(420L)
                    .setInterpolator(OvershootInterpolator(1.55f))
                    .start()
            }
            mediaSeekView?.let { sk ->
                sk.animate().cancel()
                sk.scaleX = 0.95f
                sk.scaleY = 0.80f
                sk.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(380L)
                    .setInterpolator(OvershootInterpolator(1.85f))
                    .start()
            }
            if (useCardShell) {
                cardHost.animate().cancel()
                cardHost.scaleX = 0.97f
                cardHost.scaleY = 0.97f
                cardHost.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(420L)
                    .setInterpolator(OvershootInterpolator(2.0f))
                    .setUpdateListener { cardHost.invalidate() }
                    .start()
            }
            modalSkipDir = 1
        }
        val safeDur = max(1.0, durSec)
        val ratio = (posSec / safeDur).toFloat().coerceIn(0f, 1f)
        mediaSeekView?.let { sk ->
            if (!sk.isDragging) sk.setLevel(ratio)
        }
        mediaTimeCurTv?.text = fmtSec(posSec.roundToInt())
        mediaTimeRemTv?.text = "-" + fmtSec(max(0, (safeDur - posSec).roundToInt()))
    }

    fun notifyTimerTick() {
        onTimerRefresh?.invoke()
    }

    private fun startSpring() {
        if (!springRunning) {
            springRunning = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(springCallback)
        }
    }

    private fun applyMorphTransform() {
        val t = prog.coerceIn(0f, 1.11f)
        val clamped = t.coerceIn(0f, 1f)
        val w = max(1, width).toFloat()
        val h = max(1, height).toFloat()
        val originCx = if (originRect.width() > 4f) originRect.centerX() else w * 0.5f
        val originCy = if (originRect.height() > 4f) originRect.centerY() else h * 0.5f
        val stageW = max(1f, morphStage.width.toFloat().takeIf { it > 10f } ?: (328f * dens))
        val stageH = max(1f, morphStage.height.toFloat().takeIf { it > 10f } ?: (380f * dens))
        val targetCx = w * 0.5f
        val targetCy = h * 0.5f

        val startScaleX = if (originRect.width() > 8f) (originRect.width() / stageW).coerceIn(0.18f, 0.85f) else 0.36f
        val startScaleY = if (originRect.height() > 8f) (originRect.height() / stageH).coerceIn(0.18f, 0.85f) else 0.36f
        val scX = startScaleX + (1f - startScaleX) * t
        val scY = startScaleY + (1f - startScaleY) * t

        val dismissDragScale = (1f - (abs(dragOffsetY) / (820f * dens))).coerceIn(0.84f, 1f)
        morphStage.scaleX = (scX * dismissDragScale).coerceIn(0.16f, 1.10f)
        morphStage.scaleY = (scY * dismissDragScale).coerceIn(0.16f, 1.10f)
        morphStage.translationX = (originCx - targetCx) * (1f - t)
        morphStage.translationY = (originCy - targetCy) * (1f - t) + dragOffsetY
        morphStage.alpha = (clamped / 0.28f).coerceIn(0f, 1f)

        val backdropFrac = (clamped * (1f - (abs(dragOffsetY) / (440f * dens)).coerceIn(0f, 0.7f))).coerceIn(0f, 1f)
        onModalProgressChanged(backdropFrac)
        if (useCardShell) cardHost.invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (prog <= 0.004f || width <= 0 || height <= 0) return
        val clamped = prog.coerceIn(0f, 1f)
        val dragFade = (1f - (abs(dragOffsetY) / (460f * dens)).coerceIn(0f, 0.65f))
        val ease = (clamped * dragFade).let { it * it * (3f - 2f * it) }

        val blurBmp = backdrop.blurredBitmap
        if (blurBmp != null) {
            val bw = max(1f, blurBmp.width.toFloat())
            val bh = max(1f, blurBmp.height.toFloat())
            val sc = max(width / bw, height / bh)
            wallMatrix.reset()
            wallMatrix.setScale(sc, sc)
            wallMatrix.postTranslate((width - bw * sc) * 0.5f, (height - bh * sc) * 0.5f)
            blurPaint.alpha = (ease * 244f).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(blurBmp, wallMatrix, blurPaint)
            blurPaint.alpha = 255
        }

        val scrimA = (ease * (if (palette.isLightWall) 152f else 132f)).roundToInt().coerceIn(0, 190)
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
                dragPtrId = ev.getPointerId(0)
                downRawX = ev.rawX
                downRawY = ev.rawY
                swipingDismiss = false
                vt?.recycle()
                vt = VelocityTracker.obtain().also {
                    val c = MotionEvent.obtain(ev)
                    c.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                    it.addMovement(c)
                    c.recycle()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val c = MotionEvent.obtain(ev)
                c.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                vt?.addMovement(c)
                c.recycle()
                val dy = ev.rawY - downRawY
                val dx = ev.rawX - downRawX
                if (abs(dy) > touchSlop * 1.4f && abs(dy) > abs(dx) * 1.35f) {
                    swipingDismiss = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.recycle()
                vt = null
                dragPtrId = MotionEvent.INVALID_POINTER_ID
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (visibility != VISIBLE) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragPtrId = ev.getPointerId(0)
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragOffsetY = 0f
                swipingDismiss = false
                vt?.recycle()
                vt = VelocityTracker.obtain().also {
                    val c = MotionEvent.obtain(ev)
                    c.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                    it.addMovement(c)
                    c.recycle()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val c = MotionEvent.obtain(ev)
                c.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
                vt?.addMovement(c)
                c.recycle()
                val dy = ev.rawY - downRawY
                val dx = ev.rawX - downRawX
                if (!swipingDismiss && abs(dy) > touchSlop * 1.3f && abs(dy) > abs(dx) * 1.2f) {
                    swipingDismiss = true
                }
                if (swipingDismiss) {
                    dragOffsetY = dy * 0.78f
                    applyMorphTransform()
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                vt?.recycle()
                vt = null
                dragPtrId = MotionEvent.INVALID_POINTER_ID
                if (swipingDismiss) {
                    swipingDismiss = false
                    if (abs(dragOffsetY) > 74f * dens || abs(vy) > 480f * dens) {
                        onHaptic("tick")
                        close(vy)
                    } else {
                        dragOffsetY = 0f
                        applyMorphTransform()
                        invalidate()
                    }
                } else if (ev.actionMasked == MotionEvent.ACTION_UP &&
                    abs(ev.rawY - downRawY) < touchSlop && abs(ev.rawX - downRawX) < touchSlop
                ) {
                    onHaptic("tick")
                    close()
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun buildContentFor(type: ControlType) {
        onTimerRefresh = null
        mediaTitleTv = null
        mediaSubTv = null
        mediaArtIv = null
        mediaPlayBtn = null
        mediaSeekView = null

        when (type) {
            ControlType.CONNECTIVITY -> buildConnectivityDetail()
            ControlType.MEDIA -> buildMediaDetail()
            ControlType.BRIGHTNESS -> buildBrightnessDetail()
            ControlType.VOLUME -> buildVolumeDetail()
            ControlType.FLASHLIGHT -> buildFlashlightDetail()
            ControlType.FOCUS -> buildFocusDetail()
            ControlType.TIMER -> buildTimerDetail()
            ControlType.CALCULATOR -> buildCalculatorDetail()
            ControlType.MUTE -> buildMuteDetail()
            ControlType.DARK_MODE -> buildDarkModeDetail()
            else -> buildGenericDeviceDetail(type)
        }
    }

    private fun makeFloatingTitle(title: String, subtitle: String? = null, bottomGapDp: Float = 16f): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (bottomGapDp * dens).roundToInt()
            }
            addView(TextView(context).apply {
                text = title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setShadowLayer(4f * dens, 0f, 1f * dens, Color.argb(90, 0, 0, 0))
            })
            if (subtitle != null) {
                addView(TextView(context).apply {
                    text = subtitle
                    setTextColor(Color.argb(200, 255, 255, 255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                })
            }
        }
    }

    // ─────────────── iOS 18/26 Connectivity Glass List (NO boxy inner tiles!) ───────────────
    private fun buildConnectivityDetail() {
        val specs = listOf(
            ConnRowSpec(ControlType.AIRPLANE, "وضع الطيران", { if (bridge.isAirplaneModeOn()) "مفعّل" else "متوقف" }, { bridge.isAirplaneModeOn() }, palette.orangeAccent) {
                bridge.toggleAirplane()
            },
            ConnRowSpec(ControlType.WIFI, "Wi-Fi", { bridge.wifiStatusLabel() }, { bridge.isWifiEnabled() }, palette.blueAccent) {
                bridge.toggleWifiOrPanel()
            },
            ConnRowSpec(ControlType.CELLULAR, "البيانات الخلوية", { bridge.cellularStatusLabel() }, { bridge.isCellularConnected() }, palette.greenAccent) {
                bridge.toggleCellular()
            },
            ConnRowSpec(ControlType.BLUETOOTH, "البلوتوث", { bridge.bluetoothStatusLabel() }, { bridge.isBluetoothEnabled() }, palette.blueAccent) {
                bridge.toggleBluetoothOrSettings()
            },
            ConnRowSpec(ControlType.HOTSPOT, "نقطة الاتصال", { if (bridge.isHotspotEnabled()) "مفعّلة" else "مشاركة الشبكة لاسلكياً" }, { bridge.isHotspotEnabled() }, palette.greenAccent) {
                bridge.toggleHotspot()
            },
            ConnRowSpec(ControlType.LOCATION, "خدمات الموقع", { if (bridge.isLocationEnabled()) "مفعّل" else "متوقف" }, { bridge.isLocationEnabled() }, palette.cyanAccent) {
                bridge.toggleLocation()
            }
        )

        for ((idx, spec) in specs.withIndex()) {
            if (idx > 0) {
                val divider = View(context).apply {
                    setBackgroundColor(Color.argb(26, 255, 255, 255))
                    layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, max(1, (0.65f * dens).roundToInt())).apply {
                        marginStart = (56f * dens).roundToInt()
                    }
                }
                contentBox.addView(divider)
            }
            contentBox.addView(makeConnectivityRow(spec))
        }

        val sysSettingsPill = makeActionChip("إعدادات الشبكات والنظام ↗", false) {
            onHaptic("pop")
            bridge.openAirplaneSettings()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt()).apply {
                topMargin = (10f * dens).roundToInt()
            }
        }
        contentBox.addView(sysSettingsPill)
    }

    private data class ConnRowSpec(
        val type: ControlType,
        val title: String,
        val statusFn: () -> String,
        val activeFn: () -> Boolean,
        val accent: Int,
        val onTap: () -> Unit
    )

    private fun makeConnectivityRow(spec: ConnRowSpec): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            setPadding((6f * dens).roundToInt(), (10f * dens).roundToInt(), (6f * dens).roundToInt(), (10f * dens).roundToInt())
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (62f * dens).roundToInt())
        }

        var activeNow = spec.activeFn()
        var iconAnim = 1f
        var iconAnimObj: ValueAnimator? = null
        val badgeView = object : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                val cx = width * 0.5f
                val cy = height * 0.5f
                val rad = min(width, height) * 0.5f
                p.color = if (activeNow) spec.accent else Color.argb(44, 255, 255, 255)
                canvas.drawCircle(cx, cy, rad, p)
                iconDrawer.drawIcon(canvas, spec.type, cx, cy, rad * 1.12f, Color.WHITE, activeNow, 1f, Color.WHITE, iconAnim)
            }
        }.apply {
            val sz = (42f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (14f * dens).roundToInt() }
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(context).apply {
            text = spec.title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val subTv = TextView(context).apply {
            text = spec.statusFn()
            setTextColor(if (activeNow) Color.argb(230, 255, 255, 255) else Color.argb(165, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(titleTv)
        textCol.addView(subTv)

        val statusPill = TextView(context).apply {
            text = if (activeNow) "نشط" else "›"
            setTextColor(if (activeNow) Color.WHITE else Color.argb(150, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (activeNow) 11f else 18f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            if (activeNow) {
                setPadding((10f * dens).roundToInt(), (4f * dens).roundToInt(), (10f * dens).roundToInt(), (4f * dens).roundToInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(46, 255, 255, 255))
                    cornerRadius = 999f
                }
            }
        }

        val refreshRow = {
            activeNow = spec.activeFn()
            subTv.text = spec.statusFn()
            subTv.setTextColor(if (activeNow) Color.argb(230, 255, 255, 255) else Color.argb(165, 255, 255, 255))
            if (activeNow) {
                statusPill.text = "نشط"
                statusPill.setTextColor(Color.WHITE)
                statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                statusPill.setPadding((10f * dens).roundToInt(), (4f * dens).roundToInt(), (10f * dens).roundToInt(), (4f * dens).roundToInt())
                statusPill.background = GradientDrawable().apply {
                    setColor(Color.argb(46, 255, 255, 255))
                    cornerRadius = 999f
                }
            } else {
                statusPill.text = "›"
                statusPill.setTextColor(Color.argb(150, 255, 255, 255))
                statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                statusPill.background = null
                statusPill.setPadding(0, 0, 0, 0)
            }
            badgeView.invalidate()
        }
        connectivityRowRefreshers.add(refreshRow)

        row.addView(badgeView)
        row.addView(textCol)
        row.addView(statusPill)
        row.setOnClickListener {
            onHaptic("pop")
            springPop(row)
            spec.onTap()
            connectivityRowRefreshers.forEach { it() }
            iconAnimObj?.cancel()
            iconAnimObj = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 460L
                interpolator = LinearInterpolator()
                addUpdateListener { a ->
                    iconAnim = a.animatedValue as Float
                    badgeView.invalidate()
                }
                start()
            }
            onRequestRefreshTiles()
        }
        return row
    }

    // ─────────────── iOS Media Expanded Liquid Glass Card ───────────────
    private fun buildMediaDetail() {
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val artIv = ImageView(context).apply {
            val s = (86f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (14f * dens).roundToInt() }
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, 20f * dens)
                }
            }
        }
        mediaArtIv = artIv

        val meta = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val subTv = TextView(context).apply {
            setTextColor(Color.argb(195, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        mediaTitleTv = titleTv
        mediaSubTv = subTv
        meta.addView(titleTv)
        meta.addView(subTv)
        top.addView(artIv)
        top.addView(meta)
        contentBox.addView(top)

        val seek = ModalSliderView(
            context = context,
            horizontal = true,
            initial = 0.25f,
            fillColor = Color.argb(232, 248, 250, 255),
            trackColor = Color.argb(40, 255, 255, 255),
            onChange = { r -> media.seekRatio(r) }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (14f * dens).roundToInt()).apply {
                topMargin = (18f * dens).roundToInt()
                bottomMargin = (6f * dens).roundToInt()
            }
        }
        mediaSeekView = seek
        contentBox.addView(seek)

        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val tCur = TextView(context).apply {
            text = "0:00"
            setTextColor(Color.argb(175, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            fontFeatureSettings = "tnum"
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val tRem = TextView(context).apply {
            text = "-0:00"
            gravity = Gravity.END
            setTextColor(Color.argb(175, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            fontFeatureSettings = "tnum"
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        mediaTimeCurTv = tCur
        mediaTimeRemTv = tRem
        timeRow.addView(tCur)
        timeRow.addView(tRem)
        contentBox.addView(timeRow)

        val ctrlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (16f * dens).roundToInt()
            }
        }
        val prevBtn = TransportGlyphButton(-1, highlighted = false) {
            onHaptic("pop")
            modalSkipDir = -1
            media.prev()
        }
        val playBtn = TransportGlyphButton(if (media.isPlaying()) 1 else 0, highlighted = true) {
            onHaptic("pop")
            media.togglePlay()
        }
        mediaPlayBtn = playBtn
        val nextBtn = TransportGlyphButton(2, highlighted = false) {
            onHaptic("pop")
            modalSkipDir = 1
            media.next()
        }
        ctrlRow.addView(prevBtn, LinearLayout.LayoutParams(0, (48f * dens).roundToInt(), 1f).apply { marginEnd = (10f * dens).roundToInt() })
        ctrlRow.addView(playBtn, LinearLayout.LayoutParams(0, (52f * dens).roundToInt(), 1.35f).apply { marginEnd = (10f * dens).roundToInt() })
        ctrlRow.addView(nextBtn, LinearLayout.LayoutParams(0, (48f * dens).roundToInt(), 1f))
        contentBox.addView(ctrlRow)

        val volRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (16f * dens).roundToInt()
            }
        }
        val spkGlyph = makeSmallIconView(ControlType.VOLUME, Color.argb(215, 255, 255, 255), 0.7f)
        val volSlider = ModalSliderView(
            context = context,
            horizontal = true,
            initial = bridge.readStream01(AudioManager.STREAM_MUSIC),
            fillColor = Color.argb(230, 248, 250, 255),
            trackColor = Color.argb(38, 255, 255, 255),
            onChange = { r ->
                bridge.setStream01Async(AudioManager.STREAM_MUSIC, r)
                onRequestRefreshTiles()
            }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, (24f * dens).roundToInt(), 1f).apply {
                marginStart = (10f * dens).roundToInt()
            }
        }
        volRow.addView(spkGlyph, LinearLayout.LayoutParams((22f * dens).roundToInt(), (22f * dens).roundToInt()))
        volRow.addView(volSlider)
        contentBox.addView(volRow)

        val libBtn = makeActionChip("فتح مكتبة الموسيقى ↗", false) {
            onHaptic("pop")
            close()
            onCloseHostControlCenter()
            bridge.openMusicLibraryShortcut()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (44f * dens).roundToInt()).apply {
                topMargin = (14f * dens).roundToInt()
            }
        }
        contentBox.addView(libBtn)
        media.emit()
    }

    // ─────────────── FRAMELESS Floating iOS Brightness Capsule + Circle Pills ───────────────
    private fun buildBrightnessDetail() {
        val pctBadge = TextView(context).apply {
            text = "${(bridge.readBrightness01() * 100f).roundToInt()}%"
            setTextColor(Color.argb(225, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }
        val hdr = makeFloatingTitle("سطوع الشاشة", bottomGapDp = 6f)
        hdr.addView(pctBadge)
        contentBox.addView(hdr)

        val bigCapsule = ModalVerticalCapsule(
            context = context,
            type = ControlType.BRIGHTNESS,
            initial = bridge.readBrightness01(),
            accentOnFill = palette.orangeAccent
        ) { frac ->
            pctBadge.text = "${(frac * 100f).roundToInt()}%"
            bridge.setBrightness01(frac)
            onRequestRefreshTiles()
        }.apply {
            layoutParams = LinearLayout.LayoutParams((124f * dens).roundToInt(), (286f * dens).roundToInt()).apply {
                topMargin = (8f * dens).roundToInt()
                bottomMargin = (24f * dens).roundToInt()
            }
        }
        contentBox.addView(bigCapsule)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_RTL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        var eyeActive = bridge.eyeComfortOn
        val eyePill = makeFloatingCircleButton(ControlType.DARK_MODE, "راحة العين", palette.orangeAccent, { eyeActive }) {
            onHaptic("pop")
            eyeActive = bridge.toggleEyeComfort()
            onRequestRefreshTiles()
        }
        var autoActive = bridge.isAutoBrightness()
        val autoPill = makeFloatingCircleButton(ControlType.BRIGHTNESS, "تلقائي", palette.blueAccent, { autoActive }) {
            onHaptic("pop")
            autoActive = bridge.toggleAutoBrightness()
            bigCapsule.setLevel(bridge.readBrightness01())
            onRequestRefreshTiles()
        }
        val dispPill = makeFloatingCircleButton(ControlType.LOCK_CUSTOMIZE, "الشاشة", palette.purpleAccent, { false }) {
            onHaptic("tick")
            bridge.openDisplaySettings()
        }

        row.addView(eyePill, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(autoPill, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(dispPill, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        contentBox.addView(row)

        if (!bridge.canWriteSystemSettings()) {
            val permPill = makeActionChip("منح إذن سطوع النظام", false) {
                onHaptic("pop")
                bridge.openWriteSettingsPermission()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, (40f * dens).roundToInt()).apply {
                    topMargin = (18f * dens).roundToInt()
                }
            }
            contentBox.addView(permPill)
        }
    }

    // ─────────────── FRAMELESS Floating iOS Volume Capsules ───────────────
    private fun buildVolumeDetail() {
        contentBox.addView(makeFloatingTitle("مستوى الصوت", bottomGapDp = 18f))

        val streams = listOf(
            Triple("الوسائط", AudioManager.STREAM_MUSIC, palette.blueAccent),
            Triple("الرنين", AudioManager.STREAM_RING, palette.greenAccent),
            Triple("المنبّه", AudioManager.STREAM_ALARM, palette.orangeAccent)
        )
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_RTL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (20f * dens).roundToInt()
            }
        }
        for ((idx, spec) in streams.withIndex()) {
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < streams.lastIndex) marginEnd = (12f * dens).roundToInt()
                }
            }
            val pctTv = TextView(context).apply {
                text = "${(bridge.readStream01(spec.second) * 100f).roundToInt()}%"
                setTextColor(Color.argb(225, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                fontFeatureSettings = "tnum"
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (8f * dens).roundToInt()
                }
            }
            val cap = ModalVerticalCapsule(
                context = context,
                type = ControlType.VOLUME,
                initial = bridge.readStream01(spec.second),
                accentOnFill = spec.third
            ) { frac ->
                pctTv.text = "${(frac * 100f).roundToInt()}%"
                bridge.setStream01Async(spec.second, frac)
                onRequestRefreshTiles()
            }.apply {
                layoutParams = LinearLayout.LayoutParams((86f * dens).roundToInt(), (244f * dens).roundToInt())
            }
            val lbl = TextView(context).apply {
                text = spec.first
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (9f * dens).roundToInt()
                }
            }
            col.addView(pctTv)
            col.addView(cap)
            col.addView(lbl)
            row.addView(col)
        }
        contentBox.addView(row)

        val muteBtn = makeActionChip("وضع الرنين: ${bridge.ringerLabelAr()}", bridge.isMutedOrVibrate())
        muteBtn.setOnClickListener {
            onHaptic("pop")
            bridge.cycleRingerMode()
            val muted = bridge.isMutedOrVibrate()
            styleActionChip(muteBtn, muted)
            muteBtn.text = "وضع الرنين: ${bridge.ringerLabelAr()}"
            onRequestRefreshTiles()
        }
        contentBox.addView(muteBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, (44f * dens).roundToInt()))
    }

    // ─────────────── FRAMELESS Floating iOS Flashlight Beam ───────────────
    private fun buildFlashlightDetail() {
        activeTorchLevel = if (bridge.isTorchOn()) bridge.torchLevel else 0
        val statusTv = TextView(context).apply {
            text = if (activeTorchLevel == 0) "مطفأ" else "القوة $activeTorchLevel من 4"
            setTextColor(Color.argb(225, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val hdr = makeFloatingTitle("المصباح اليدوي", bottomGapDp = 12f)
        hdr.addView(statusTv)
        contentBox.addView(hdr)

        val torchBar = TorchBeamSelectorView(context, activeTorchLevel) { newLevel ->
            if (newLevel != activeTorchLevel) {
                onHaptic("pop")
                activeTorchLevel = newLevel
                bridge.setTorchState(newLevel > 0, max(1, newLevel))
                statusTv.text = if (newLevel == 0) "مطفأ" else "القوة $newLevel من 4"
                onRequestRefreshTiles()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams((124f * dens).roundToInt(), (286f * dens).roundToInt()).apply {
                bottomMargin = (20f * dens).roundToInt()
            }
        }
        contentBox.addView(torchBar)

        val toggleBtn = makeActionChip(if (activeTorchLevel > 0) "إطفاء المصباح" else "تشغيل المصباح", activeTorchLevel > 0)
        toggleBtn.setOnClickListener {
            onHaptic("pop")
            val nextOn = activeTorchLevel == 0
            activeTorchLevel = if (nextOn) max(1, bridge.torchLevel) else 0
            bridge.setTorchState(nextOn, max(1, activeTorchLevel))
            torchBar.setLevel(activeTorchLevel)
            statusTv.text = if (activeTorchLevel == 0) "مطفأ" else "القوة $activeTorchLevel من 4"
            styleActionChip(toggleBtn, nextOn)
            toggleBtn.text = if (nextOn) "إطفاء المصباح" else "تشغيل المصباح"
            onRequestRefreshTiles()
        }
        contentBox.addView(toggleBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, (44f * dens).roundToInt()))
    }

    // ─────────────── Focus / Timer / Calculator / Mute / Dark Mode ───────────────
    private fun buildFocusDetail() {
        val modes = listOf("عدم الإزعاج", "وضع النوم", "تركيز العمل", "القيادة")
        val isOn = bridge.isFocusOn()
        for ((idx, label) in modes.withIndex()) {
            if (idx > 0) {
                contentBox.addView(View(context).apply {
                    setBackgroundColor(Color.argb(26, 255, 255, 255))
                    layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, max(1, (0.65f * dens).roundToInt())).apply {
                        marginStart = (52f * dens).roundToInt()
                    }
                })
            }
            val active = isOn && idx == 0
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                setPadding((6f * dens).roundToInt(), (10f * dens).roundToInt(), (6f * dens).roundToInt(), (10f * dens).roundToInt())
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (60f * dens).roundToInt())
            }
            val badge = object : View(context) {
                private val p = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(canvas: Canvas) {
                    val r = min(width, height) * 0.5f
                    p.color = if (active) palette.purpleAccent else Color.argb(44, 255, 255, 255)
                    canvas.drawCircle(width * 0.5f, height * 0.5f, r, p)
                    iconDrawer.drawIcon(canvas, ControlType.FOCUS, width * 0.5f, height * 0.5f, r * 1.1f, Color.WHITE, active, 1f, Color.WHITE)
                }
            }.apply {
                val sz = (40f * dens).roundToInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (14f * dens).roundToInt() }
            }
            val lbl = TextView(context).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            val st = TextView(context).apply {
                text = if (active) "مفعّل" else "›"
                setTextColor(if (active) palette.purpleAccent else Color.argb(160, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (active) 13f else 18f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            row.addView(badge)
            row.addView(lbl)
            row.addView(st)
            row.setOnClickListener {
                onHaptic("pop")
                springPop(row)
                bridge.setFocusOn(!bridge.isFocusOn())
                onRequestRefreshTiles()
                close()
            }
            contentBox.addView(row)
        }
        if (!bridge.hasSystemDndPolicyAccess()) {
            val permBtn = makeActionChip("ربط مع عدم الإزعاج للنظام", false) {
                onHaptic("pop")
                bridge.openSystemDndPolicySettings()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt()).apply {
                    topMargin = (12f * dens).roundToInt()
                }
            }
            contentBox.addView(permBtn)
        }
    }

    private fun buildTimerDetail() {
        val bigTime = TextView(context).apply {
            text = bridge.formatTimerMmSs()
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 48f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (14f * dens).roundToInt()
            }
        }
        contentBox.addView(bigTime)

        val presets = listOf(60 to "1 د", 180 to "3 د", 300 to "5 د", 600 to "10 د", 900 to "15 د", 1800 to "30 د")
        for (r in 0..1) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (8f * dens).roundToInt()
                }
            }
            for (c in 0..2) {
                val (sec, lbl) = presets[r * 3 + c]
                val chip = makeActionChip(lbl, bridge.timerTotalSec == sec) {
                    onHaptic("tick")
                    bridge.setTimerPresetSeconds(sec, autoStart = false)
                    bigTime.text = bridge.formatTimerMmSs()
                    onRequestRefreshTiles()
                }
                row.addView(chip, LinearLayout.LayoutParams(0, (42f * dens).roundToInt(), 1f).apply {
                    if (c < 2) marginEnd = (8f * dens).roundToInt()
                })
            }
            contentBox.addView(row)
        }

        val ctrlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (10f * dens).roundToInt()
            }
        }
        lateinit var startBtn: TextView
        startBtn = makeActionChip(if (bridge.timerRunning) "⏸ إيقاف مؤقت" else "▶ بدء المؤقت", bridge.timerRunning) {
            onHaptic("pop")
            if (bridge.timerRunning) bridge.pauseTimer() else bridge.startOrResumeTimer()
            styleActionChip(startBtn, bridge.timerRunning)
            startBtn.text = if (bridge.timerRunning) "⏸ إيقاف مؤقت" else "▶ بدء المؤقت"
            bigTime.text = bridge.formatTimerMmSs()
            onRequestRefreshTiles()
        }
        val resetBtn = makeActionChip("إعادة ضبط", false) {
            onHaptic("tick")
            bridge.resetTimer()
            styleActionChip(startBtn, false)
            startBtn.text = "▶ بدء المؤقت"
            bigTime.text = bridge.formatTimerMmSs()
            onRequestRefreshTiles()
        }
        ctrlRow.addView(startBtn, LinearLayout.LayoutParams(0, (46f * dens).roundToInt(), 1.4f).apply { marginEnd = (8f * dens).roundToInt() })
        ctrlRow.addView(resetBtn, LinearLayout.LayoutParams(0, (46f * dens).roundToInt(), 1f))
        contentBox.addView(ctrlRow)

        onTimerRefresh = {
            bigTime.text = bridge.formatTimerMmSs()
            styleActionChip(startBtn, bridge.timerRunning)
            startBtn.text = if (bridge.timerRunning) "⏸ إيقاف مؤقت" else "▶ بدء المؤقت"
        }
    }

    private fun buildCalculatorDetail() {
        calcDisplayStr = "0"
        calcAccum = 0.0
        calcPendingOp = ""
        calcClearOnNext = true

        val display = TextView(context).apply {
            text = calcDisplayStr
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            setPadding((10f * dens).roundToInt(), (6f * dens).roundToInt(), (10f * dens).roundToInt(), (10f * dens).roundToInt())
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (8f * dens).roundToInt()
            }
        }
        contentBox.addView(display)

        fun fmtNum(v: Double): String {
            if (v.isNaN() || v.isInfinite()) return "خطأ"
            val r = v.roundToInt().toDouble()
            return if (abs(v - r) < 1e-9 && abs(v) < 1e12) r.toLong().toString()
            else String.format("%.6f", v).trimEnd('0').trimEnd('.')
        }

        fun applyOp(a: Double, b: Double, op: String): Double = when (op) {
            "+" -> a + b
            "−" -> a - b
            "×" -> a * b
            "÷" -> if (abs(b) < 1e-12) Double.NaN else a / b
            else -> b
        }

        fun onKey(k: String) {
            onHaptic("tick")
            when (k) {
                "C" -> {
                    calcDisplayStr = "0"
                    calcAccum = 0.0
                    calcPendingOp = ""
                    calcClearOnNext = true
                }
                "±" -> {
                    val v = calcDisplayStr.toDoubleOrNull() ?: 0.0
                    calcDisplayStr = fmtNum(-v)
                }
                "%" -> {
                    val v = calcDisplayStr.toDoubleOrNull() ?: 0.0
                    calcDisplayStr = fmtNum(v / 100.0)
                }
                "+", "−", "×", "÷" -> {
                    val cur = calcDisplayStr.toDoubleOrNull() ?: 0.0
                    if (calcPendingOp.isNotEmpty() && !calcClearOnNext) {
                        calcAccum = applyOp(calcAccum, cur, calcPendingOp)
                        calcDisplayStr = fmtNum(calcAccum)
                    } else {
                        calcAccum = cur
                    }
                    calcPendingOp = k
                    calcClearOnNext = true
                }
                "=" -> {
                    val cur = calcDisplayStr.toDoubleOrNull() ?: 0.0
                    if (calcPendingOp.isNotEmpty()) {
                        calcAccum = applyOp(calcAccum, cur, calcPendingOp)
                        calcDisplayStr = fmtNum(calcAccum)
                        calcPendingOp = ""
                    }
                    calcClearOnNext = true
                }
                "." -> {
                    if (calcClearOnNext) {
                        calcDisplayStr = "0."
                        calcClearOnNext = false
                    } else if (!calcDisplayStr.contains(".")) {
                        calcDisplayStr += "."
                    }
                }
                else -> {
                    if (calcClearOnNext || calcDisplayStr == "0") {
                        calcDisplayStr = k
                        calcClearOnNext = false
                    } else if (calcDisplayStr.length < 12) {
                        calcDisplayStr += k
                    }
                }
            }
            display.text = calcDisplayStr
        }

        val rows = listOf(
            listOf("C", "±", "%", "÷"),
            listOf("7", "8", "9", "×"),
            listOf("4", "5", "6", "−"),
            listOf("1", "2", "3", "+"),
            listOf("0", ".", "=")
        )
        for ((ri, r) in rows.withIndex()) {
            val rowView = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = LAYOUT_DIRECTION_LTR
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (ri > 0) topMargin = (8f * dens).roundToInt()
                }
            }
            for ((ci, key) in r.withIndex()) {
                val isOp = key in listOf("÷", "×", "−", "+", "=")
                val weight = if (ri == 4 && key == "0") 2f else 1f
                val btn = TextView(context).apply {
                    text = key
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(if (isOp) palette.orangeAccent else Color.argb(40, 255, 255, 255))
                        cornerRadius = 999f
                    }
                    setOnClickListener {
                        springPop(this)
                        onKey(key)
                    }
                }
                rowView.addView(btn, LinearLayout.LayoutParams(0, (48f * dens).roundToInt(), weight).apply {
                    if (ci < r.lastIndex) marginEnd = (8f * dens).roundToInt()
                })
            }
            contentBox.addView(rowView)
        }
        val sysBtn = makeActionChip("فتح حاسبة الجهاز ↗", false) {
            onHaptic("pop")
            if (!bridge.openSystemCalculator()) onHaptic("tick")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt()).apply {
                topMargin = (12f * dens).roundToInt()
            }
        }
        contentBox.addView(sysBtn)
    }

    private fun buildMuteDetail() {
        val cur = bridge.getRingerMode()
        val modes = listOf(
            Triple("رنين عادي", AudioManager.RINGER_MODE_NORMAL, cur == AudioManager.RINGER_MODE_NORMAL),
            Triple("وضع الاهتزاز", AudioManager.RINGER_MODE_VIBRATE, cur == AudioManager.RINGER_MODE_VIBRATE),
            Triple("صامت بالكامل", AudioManager.RINGER_MODE_SILENT, cur == AudioManager.RINGER_MODE_SILENT)
        )
        for ((idx, m) in modes.withIndex()) {
            val btn = makeActionChip(m.first, m.third).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (48f * dens).roundToInt()).apply {
                    if (idx > 0) topMargin = (9f * dens).roundToInt()
                }
            }
            btn.setOnClickListener {
                onHaptic("pop")
                bridge.setRingerMode(m.second)
                onRequestRefreshTiles()
                close()
            }
            contentBox.addView(btn)
        }
    }

    private fun buildDarkModeDetail() {
        lateinit var darkToggle: TextView
        darkToggle = makeActionChip(if (bridge.isDarkModeActive()) "الوضع الداكن — مفعّل" else "الوضع الداكن — متوقف", bridge.isDarkModeActive()) {
            onHaptic("pop")
            val on = bridge.toggleDarkMode()
            styleActionChip(darkToggle, on)
            darkToggle.text = if (on) "الوضع الداكن — مفعّل" else "الوضع الداكن — متوقف"
            onRequestRefreshTiles()
        }
        contentBox.addView(darkToggle, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (48f * dens).roundToInt()).apply {
            bottomMargin = (10f * dens).roundToInt()
        })

        lateinit var eyeToggle: TextView
        eyeToggle = makeActionChip(if (bridge.eyeComfortOn) "راحة العين (دافئ) — مفعّل" else "راحة العين (دافئ) — متوقف", bridge.eyeComfortOn) {
            onHaptic("pop")
            val on = bridge.toggleEyeComfort()
            styleActionChip(eyeToggle, on)
            eyeToggle.text = if (on) "راحة العين (دافئ) — مفعّل" else "راحة العين (دافئ) — متوقف"
            onRequestRefreshTiles()
        }
        contentBox.addView(eyeToggle, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (48f * dens).roundToInt()))

        val lbl = TextView(context).apply {
            text = "دفء الشاشة: ${(bridge.eyeComfortStrength * 100f).roundToInt()}%"
            setTextColor(Color.argb(210, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (14f * dens).roundToInt()
                bottomMargin = (8f * dens).roundToInt()
            }
        }
        contentBox.addView(lbl)

        val warmSlider = ModalSliderView(
            context = context,
            horizontal = true,
            initial = bridge.eyeComfortStrength,
            fillColor = palette.orangeAccent,
            trackColor = Color.argb(40, 255, 255, 255)
        ) { frac ->
            bridge.setEyeComfortStrength(frac)
            lbl.text = "دفء الشاشة: ${(bridge.eyeComfortStrength * 100f).roundToInt()}%"
            styleActionChip(eyeToggle, true)
            eyeToggle.text = "راحة العين (دافئ) — مفعّل"
            onRequestRefreshTiles()
        }
        contentBox.addView(warmSlider, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (30f * dens).roundToInt()))

        val sysBtn = makeActionChip("إعدادات الشاشة والوضع الداكن ↗", false) {
            onHaptic("pop")
            bridge.openDisplaySettings()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (44f * dens).roundToInt()).apply {
                topMargin = (14f * dens).roundToInt()
            }
        }
        contentBox.addView(sysBtn)
    }

    private fun buildGenericDeviceDetail(type: ControlType, animateIcon: Boolean = false) {
        val spec = when (type) {
            ControlType.WIFI -> QuadDetail(
                bridge.wifiStatusLabel(),
                bridge.isWifiEnabled(),
                if (bridge.canToggleWifiDirectly()) {
                    if (bridge.isWifiEnabled()) "إيقاف Wi-Fi" else "تشغيل Wi-Fi"
                } else "فتح لوحة Wi-Fi",
                { bridge.toggleWifiOrPanel() },
                if (bridge.canToggleWifiDirectly()) ({ bridge.openWifiPanel() }) else null
            )
            ControlType.BLUETOOTH -> QuadDetail(bridge.bluetoothStatusLabel(), bridge.isBluetoothEnabled(), if (bridge.isBluetoothEnabled()) "إيقاف البلوتوث" else "تشغيل البلوتوث", { bridge.toggleBluetoothOrSettings() }, { bridge.openBluetoothSettings() })
            ControlType.CELLULAR -> QuadDetail(bridge.cellularStatusLabel(), bridge.isCellularConnected(), if (bridge.isCellularConnected()) "إيقاف البيانات" else "تشغيل البيانات", { bridge.toggleCellular() }, { bridge.openCellularPanel() })
            ControlType.AIRPLANE -> QuadDetail(if (bridge.isAirplaneModeOn()) "وضع الطيران مفعّل" else "وضع الطيران متوقف", bridge.isAirplaneModeOn(), if (bridge.isAirplaneModeOn()) "إيقاف وضع الطيران" else "تشغيل وضع الطيران", { bridge.toggleAirplane() }, { bridge.openAirplaneSettings() })
            ControlType.HOTSPOT -> QuadDetail(if (bridge.isHotspotEnabled()) "نقطة الاتصال مفعّلة" else "مشاركة الإنترنت لاسلكياً", bridge.isHotspotEnabled(), if (bridge.isHotspotEnabled()) "إيقاف نقطة الاتصال" else "تشغيل نقطة الاتصال", { bridge.toggleHotspot() }, { bridge.openHotspotSettings() })
            ControlType.LOCATION -> QuadDetail(if (bridge.isLocationEnabled()) "خدمات الموقع مفعّلة" else "خدمات الموقع متوقفة", bridge.isLocationEnabled(), if (bridge.isLocationEnabled()) "إيقاف خدمات الموقع" else "تشغيل خدمات الموقع", { bridge.toggleLocation() }, { bridge.openLocationSettings() })
            ControlType.ROTATION -> QuadDetail(if (bridge.isRotationLocked()) "تدوير الشاشة مقفول" else "التدوير التلقائي مفعّل", bridge.isRotationLocked(), if (bridge.isRotationLocked()) "إلغاء قفل التدوير" else "قفل التدوير", { bridge.toggleRotationLock() }, null)
            ControlType.BATTERY -> {
                val b = bridge.readBatterySnapshot()
                val info = "${b.pct}% · ${if (b.charging) "قيد الشحن" else "غير موصل"}${if (b.powerSave) " · توفير الطاقة" else ""}"
                QuadDetail(info, b.charging || b.powerSave, "إعدادات البطارية", { bridge.openBatterySaverSettings() }, null)
            }
            ControlType.CAMERA -> QuadDetail("تشغيل الكاميرا الفورية", false, "فتح الكاميرا الآن", {
                close()
                onCloseHostControlCenter()
                bridge.openCameraShortcut()
            }, null)
            ControlType.ALARM -> QuadDetail("عرض وإدارة المنبّهات", false, "فتح المنبّه", { bridge.openSystemAlarms() }, null)
            ControlType.KEEP_AWAKE -> QuadDetail(if (bridge.keepScreenOn) "الشاشة تبقى مضاءة دائماً" else "انطفاء الشاشة تلقائياً", bridge.keepScreenOn, if (bridge.keepScreenOn) "السماح بالإطفاء التلقائي" else "إبقاء الشاشة مضاءة", { bridge.toggleKeepScreenOn() }, null)
            ControlType.LOCK_CUSTOMIZE -> QuadDetail("تخصيص الساعة والخلفيات", false, "فتح محرر شاشة القفل", {
                close()
                onCloseHostControlCenter()
                bridge.openLockCustomizerShortcut()
            }, null)
            else -> QuadDetail(type.titleAr, false, "تنفيذ", {}, null)
        }

        val glyphWrap = makeSmallIconView(type, Color.WHITE, if (spec.active) 1f else 0.5f, spec.active, animateIcon).apply {
            layoutParams = LinearLayout.LayoutParams((62f * dens).roundToInt(), (62f * dens).roundToInt()).apply {
                bottomMargin = (10f * dens).roundToInt()
            }
        }
        contentBox.addView(glyphWrap)

        val statusTv = TextView(context).apply {
            text = spec.status
            setTextColor(Color.argb(220, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (16f * dens).roundToInt()
            }
        }
        contentBox.addView(statusTv)

        val actionBtn = makeActionChip(spec.actionLabel, spec.active) {
            onHaptic("pop")
            spec.onAction()
            onRequestRefreshTiles()
            if (type == ControlType.ROTATION || type == ControlType.KEEP_AWAKE) close()
            else {
                // Rebuild generic view in place to immediately reflect updated toggle status!
                contentBox.removeAllViews()
                buildGenericDeviceDetail(type, animateIcon = true)
            }
        }
        contentBox.addView(actionBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (48f * dens).roundToInt()))

        if (spec.settingsFallback != null) {
            val sysPill = makeActionChip("فتح في إعدادات النظام ↗", false) {
                onHaptic("pop")
                spec.settingsFallback.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt()).apply {
                    topMargin = (10f * dens).roundToInt()
                }
            }
            contentBox.addView(sysPill)
        }
    }

    private data class QuadDetail(
        val status: String,
        val active: Boolean,
        val actionLabel: String,
        val onAction: () -> Unit,
        val settingsFallback: (() -> Unit)?
    )

    private fun makeFloatingCircleButton(
        type: ControlType,
        label: String,
        accent: Int,
        isActiveFn: () -> Boolean,
        onTap: () -> Unit
    ): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((4f * dens).roundToInt(), 0, (4f * dens).roundToInt(), 0)
        }
        var circleIconAnim = 1f
        var circleAnimObj: ValueAnimator? = null
        val circle = object : View(context) {
            private val glass = LiquidGlassCardHelper(
                backdrop = backdrop,
                perf = perf,
                radiusDp = 30f,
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
            private val loc = IntArray(2)
            private val rootLoc = IntArray(2)
            override fun onDraw(canvas: Canvas) {
                val active = isActiveFn()
                getLocationInWindow(loc)
                this@ControlCenterExpandedModal.getLocationInWindow(rootLoc)
                val bg = if (active) palette.activeGlassBg else palette.tileGlassBg
                glass.drawRect(
                    this, canvas, bg, 0f, 0f, width.toFloat(), height.toFloat(),
                    min(width, height) * 0.5f,
                    (loc[0] - rootLoc[0]).toFloat(),
                    (loc[1] - rootLoc[1]).toFloat()
                )
                val iconCol = if (active) accent else Color.WHITE
                iconDrawer.drawIcon(canvas, type, width * 0.5f, height * 0.5f, min(width, height) * 0.46f, iconCol, active, 0.85f, iconCol, circleIconAnim)
            }
        }.apply {
            val sz = (60f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
        }
        val lbl = TextView(context).apply {
            text = label
            setTextColor(Color.argb(230, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setShadowLayer(3f * dens, 0f, 1f * dens, Color.argb(90, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (7f * dens).roundToInt()
            }
        }
        col.addView(circle)
        col.addView(lbl)
        col.setOnClickListener {
            springPop(circle)
            onTap()
            circleAnimObj?.cancel()
            circleAnimObj = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 460L
                interpolator = LinearInterpolator()
                addUpdateListener { a ->
                    circleIconAnim = a.animatedValue as Float
                    circle.invalidate()
                }
                start()
            }
            circle.invalidate()
        }
        return col
    }

    private fun makeSmallIconView(type: ControlType, tint: Int, level01: Float, active: Boolean = false, animateNow: Boolean = false): View {
        var animP = if (animateNow) 0f else 1f
        return object : View(context) {
            init {
                if (animateNow) {
                    ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 460L
                        interpolator = LinearInterpolator()
                        addUpdateListener { a ->
                            animP = a.animatedValue as Float
                            invalidate()
                        }
                        start()
                    }
                }
            }
            override fun onDraw(canvas: Canvas) {
                iconDrawer.drawIcon(canvas, type, width * 0.5f, height * 0.5f, min(width, height) * 0.84f, tint, active, level01, tint, animP)
            }
        }
    }

    private fun makeActionChip(label: String, active: Boolean, onClick: (() -> Unit)? = null): TextView {
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding((18f * dens).roundToInt(), (7f * dens).roundToInt(), (18f * dens).roundToInt(), (7f * dens).roundToInt())
            styleActionChip(this, active)
            if (onClick != null) {
                setOnClickListener {
                    springPop(this)
                    onClick()
                }
            }
        }
    }

    private fun styleActionChip(tv: TextView, active: Boolean) {
        tv.setTextColor(if (active) Color.rgb(16, 20, 28) else Color.WHITE)
        tv.background = GradientDrawable().apply {
            setColor(if (active) palette.activeGlassBg else Color.argb(46, 255, 255, 255))
            cornerRadius = 999f
        }
    }

    private fun springPop(v: View) {
        v.animate().cancel()
        v.scaleX = 0.91f
        v.scaleY = 0.91f
        v.animate().scaleX(1f).scaleY(1f).setDuration(320L).setInterpolator(OvershootInterpolator(1.8f)).start()
    }

    private fun fmtSec(sec: Int): String = "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"

    // ─────────────── Soft iPhone 38dp Frosted Liquid Glass Card Shell ───────────────
    private inner class GlassModalCard(context: Context) : FrameLayout(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 38f,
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

        init {
            setWillNotDraw(false)
            clipChildren = true
            setOnClickListener { /* consume inside taps */ }
        }

        override fun onDraw(canvas: Canvas) {
            val ox = morphStage.x + morphStage.translationX + x
            val oy = morphStage.y + morphStage.translationY + y
            glass.draw(this, canvas, palette.modalGlassBg, ox, oy)
        }
    }

    // ─────────────── Smooth Pill Horizontal Slider ───────────────
    private class ModalSliderView(
        context: Context,
        private val horizontal: Boolean,
        initial: Float,
        private val fillColor: Int,
        private val trackColor: Int,
        private val onChange: (Float) -> Unit
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val clipPath = Path()
        private var level = initial.coerceIn(0f, 1f)
        var isDragging = false
            private set

        fun setLevel(v: Float) {
            level = v.coerceIn(0f, 1f)
            invalidate()
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val v = if (horizontal) {
                        (ev.x / max(1f, width.toFloat())).coerceIn(0f, 1f)
                    } else {
                        (1f - ev.y / max(1f, height.toFloat())).coerceIn(0f, 1f)
                    }
                    level = v
                    onChange(v)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        override fun onDraw(canvas: Canvas) {
            val r = min(width, height) * 0.5f
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            paint.color = trackColor
            canvas.drawRoundRect(rect, r, r, paint)
            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(rect, r, r, Path.Direction.CW)
            canvas.clipPath(clipPath)
            paint.color = fillColor
            if (horizontal) {
                canvas.drawRect(0f, 0f, width * level, height.toFloat(), paint)
            } else {
                canvas.drawRect(0f, height * (1f - level), width.toFloat(), height.toFloat(), paint)
            }
            canvas.restore()
        }
    }

    // ─────────────── Floating Frameless Liquid Glass Vertical Capsule ───────────────
    private inner class ModalVerticalCapsule(
        context: Context,
        private val type: ControlType,
        initial: Float,
        private val accentOnFill: Int,
        private val onChange: (Float) -> Unit
    ) : View(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 46f,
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
        private val loc = IntArray(2)
        private val rootLoc = IntArray(2)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val path = Path()
        private var level = initial.coerceIn(0f, 1f)
        private var startY = 0f
        private var startLevel = level
        private var overStretch = 0f

        fun setLevel(v: Float) {
            level = v.coerceIn(0f, 1f)
            invalidate()
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    startY = ev.y
                    startLevel = level
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = startY - ev.y
                    val raw = startLevel + dy / max(76f * dens, height * 0.72f)
                    level = when {
                        ev.y <= 14f * dens || raw >= 0.965f -> 1f
                        ev.y >= height - 14f * dens || raw <= 0.025f -> 0f
                        else -> raw.coerceIn(0f, 1f)
                    }
                    overStretch = when {
                        raw > 1f -> ((raw - 1f) * 0.25f).coerceIn(0f, 0.085f)
                        raw < 0f -> (raw * 0.25f).coerceIn(-0.085f, 0f)
                        else -> 0f
                    }
                    scaleY = 1f + abs(overStretch)
                    scaleX = 1f - abs(overStretch) * 0.42f
                    onChange(level)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    animate().cancel()
                    animate().scaleX(1f).scaleY(1f).setDuration(360L).setInterpolator(OvershootInterpolator(2.1f)).start()
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val r = min(w, h) * 0.44f
            getLocationInWindow(loc)
            this@ControlCenterExpandedModal.getLocationInWindow(rootLoc)
            glass.drawRect(
                this, canvas, palette.tileGlassBg, 0f, 0f, w, h, r,
                (loc[0] - rootLoc[0]).toFloat(),
                (loc[1] - rootLoc[1]).toFloat()
            )

            rect.set(0f, 0f, w, h)
            path.reset()
            path.addRoundRect(rect, r, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(path)
            val fillTop = h * (1f - level)
            if (level > 0.01f) {
                paint.shader = LinearGradient(
                    0f, fillTop, 0f, h,
                    intArrayOf(Color.argb(232, 250, 252, 255), Color.argb(218, 240, 244, 252)),
                    null, Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, fillTop, w, h, paint)
                paint.shader = null
            }
            canvas.restore()

            val iconY = h - w * 0.44f
            val covered = fillTop <= iconY
            val iconCol = if (covered) accentOnFill else Color.WHITE
            iconDrawer.drawIcon(canvas, type, w * 0.5f, iconY, w * 0.34f, iconCol, level > 0.02f, level, iconCol)
        }
    }

    // ─────────────── Floating Frameless Liquid Glass Flashlight Beam ───────────────
    private inner class TorchBeamSelectorView(
        context: Context,
        initialLevel: Int,
        private val onLevelChanged: (Int) -> Unit
    ) : View(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 46f,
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
        private val loc = IntArray(2)
        private val rootLoc = IntArray(2)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val path = Path()
        private var level = initialLevel.coerceIn(0, 4)

        fun setLevel(l: Int) {
            level = l.coerceIn(0, 4)
            invalidate()
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val frac = (1f - ev.y / max(1f, height.toFloat())).coerceIn(0f, 1f)
                    val next = when {
                        frac < 0.14f -> 0
                        frac < 0.36f -> 1
                        frac < 0.60f -> 2
                        frac < 0.82f -> 3
                        else -> 4
                    }
                    if (next != level) {
                        level = next
                        onLevelChanged(next)
                        animate().cancel()
                        scaleX = 1.04f
                        scaleY = 1.03f
                        animate().scaleX(1f).scaleY(1f).setDuration(240L).setInterpolator(OvershootInterpolator(1.8f)).start()
                        invalidate()
                    }
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val r = w * 0.44f
            getLocationInWindow(loc)
            this@ControlCenterExpandedModal.getLocationInWindow(rootLoc)
            glass.drawRect(
                this, canvas, palette.tileGlassBg, 0f, 0f, w, h, r,
                (loc[0] - rootLoc[0]).toFloat(),
                (loc[1] - rootLoc[1]).toFloat()
            )

            rect.set(0f, 0f, w, h)
            path.reset()
            path.addRoundRect(rect, r, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(path)
            if (level > 0) {
                val fillTop = h * (1f - level / 4f)
                paint.shader = LinearGradient(
                    0f, fillTop, 0f, h,
                    intArrayOf(Color.argb(236, 255, 250, 232), Color.argb(222, 246, 248, 255)),
                    null, Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, fillTop, w, h, paint)
                paint.shader = null
            }
            // Subtle iOS horizontal step ticks inside beam
            paint.color = Color.argb(38, 255, 255, 255)
            for (step in 1..3) {
                val y = h * (step / 4f)
                canvas.drawRect(w * 0.24f, y, w * 0.76f, y + 1f * dens, paint)
            }
            canvas.restore()

            val iconCol = if (level >= 1) palette.orangeAccent else Color.WHITE
            iconDrawer.drawIcon(canvas, ControlType.FLASHLIGHT, w * 0.5f, h - w * 0.44f, w * 0.34f, iconCol, level > 0, 1f, iconCol)
        }
    }

    private inner class TransportGlyphButton(
        private var kind: Int,
        private var highlighted: Boolean,
        private val onTap: () -> Unit
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        fun setTransportKind(newKind: Int) {
            if (kind != newKind) {
                kind = newKind
                invalidate()
            }
        }

        init {
            setOnClickListener {
                springPop(this)
                onTap()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            rect.set(0f, 0f, w, h)
            val rad = h * 0.5f
            bgPaint.style = Paint.Style.FILL
            bgPaint.color = if (highlighted) Color.argb(238, 250, 252, 255) else Color.argb(38, 255, 255, 255)
            canvas.drawRoundRect(rect, rad, rad, bgPaint)
            bgPaint.style = Paint.Style.STROKE
            bgPaint.strokeWidth = 1f * dens
            bgPaint.color = if (highlighted) Color.argb(120, 255, 255, 255) else Color.argb(56, 255, 255, 255)
            canvas.drawRoundRect(rect, rad, rad, bgPaint)
            bgPaint.style = Paint.Style.FILL
            val ink = if (highlighted) Color.argb(242, 16, 20, 30) else Color.WHITE
            iconDrawer.drawTransport(canvas, w * 0.5f, h * 0.5f, min(w, h) * 0.38f, kind, ink)
        }
    }
}
