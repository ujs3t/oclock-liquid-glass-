package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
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
import android.view.View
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
 * Haptic-Touch Long-Press Full Control Modal:
 * Morphs out of the long-pressed tile's screen rectangle via Choreographer springs and provides
 * deep, real device controls (Brightness + Night Shift, Multi-stream Volume, 4-level Torch beam,
 * Full Connectivity grid, Full Media player + scrub, Live Timer, Working Glass Calculator, Focus).
 */
@SuppressLint("ClickableViewAccessibility")
class ControlCenterExpandedModal(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor,
    private val bridge: ControlDeviceBridge,
    private val media: MediaController,
    private val iconDrawer: ControlIconDrawer,
    private val onRequestRefreshTiles: () -> Unit,
    private val onCloseHostControlCenter: () -> Unit,
    private val onHaptic: (String) -> Unit
) : FrameLayout(context) {

    private val dens = resources.displayMetrics.density
    private var palette = ControlCenterTheme.fromBitmap(null)

    private var activeType: ControlType? = null
    private val originRect = RectF()
    private val cardRect = RectF()

    // Spring open/close progress (0 = hidden/in tile, 1 = full centered card)
    private var prog = 0f
    private var progVel = 0f
    private var targetProg = 0f
    private var springRunning = false
    private var lastFrameNs = 0L

    val isOpen: Boolean
        get() = visibility == VISIBLE && (targetProg > 0.5f || prog > 0.02f)

    private val cardHost: GlassModalCard
    private val contentBox: LinearLayout
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var onTimerRefresh: (() -> Unit)? = null
    private var mediaTitleTv: TextView? = null
    private var mediaSubTv: TextView? = null
    private var mediaArtIv: ImageView? = null
    private var mediaPlayBtn: TextView? = null
    private var mediaSeekView: ModalSliderView? = null
    private var mediaTimeCurTv: TextView? = null
    private var mediaTimeRemTv: TextView? = null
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
            val omega = if (opening) 17.5f else 20.5f
            val zeta = if (opening) 0.78f else 0.92f
            val f = (targetProg - prog) * (omega * omega) - progVel * (2f * zeta * omega)
            progVel += f * dt
            prog = (prog + progVel * dt).coerceIn(0f, 1.09f)

            applyMorphTransform()
            invalidate()

            val settled = abs(targetProg - prog) < 0.003f && abs(progVel) < 0.02f
            if (settled) {
                prog = targetProg
                progVel = 0f
                springRunning = false
                lastFrameNs = 0L
                applyMorphTransform()
                if (targetProg <= 0.01f) {
                    visibility = GONE
                    activeType = null
                    onTimerRefresh = null
                    contentBox.removeAllViews()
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

        cardHost = GlassModalCard(context).apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        contentBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            setPadding((18f * dens).roundToInt(), (18f * dens).roundToInt(), (18f * dens).roundToInt(), (18f * dens).roundToInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        cardHost.addView(contentBox)
        addView(cardHost)

        setOnClickListener {
            onHaptic("tick")
            close()
        }
        cardHost.setOnClickListener { /* consume inside taps */ }
    }

    fun applyPalette(p: ControlCenterPalette) {
        palette = p
        cardHost.invalidate()
        invalidate()
    }

    fun open(type: ControlType, tileOriginInRoot: RectF) {
        activeType = type
        originRect.set(tileOriginInRoot)
        buildContentFor(type)
        visibility = VISIBLE
        val maxW = min((362f * dens).roundToInt(), max((240f * dens).roundToInt(), (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - (36f * dens).roundToInt()))
        (cardHost.layoutParams as LayoutParams).width = maxW
        cardHost.requestLayout()

        targetProg = 1f
        if (prog < 0.02f) {
            prog = 0.04f
            progVel = 1.6f
        }
        applyMorphTransform()
        startSpring()
    }

    fun close() {
        if (visibility != VISIBLE) return
        targetProg = 0f
        onTimerRefresh = null
        mediaTitleTv = null
        mediaSubTv = null
        mediaArtIv = null
        mediaPlayBtn = null
        mediaSeekView = null
        lastModalArtKey = null
        lastModalArtBmp = null
        startSpring()
    }

    private var lastModalArtKey: String? = null
    private var lastModalArtBmp: Bitmap? = null

    fun syncMediaState(track: TrackInfo, art: Bitmap?, playing: Boolean, posSec: Double, durSec: Double) {
        if (activeType != ControlType.MEDIA || visibility != VISIBLE) return
        mediaTitleTv?.text = track.title
        mediaSubTv?.text = track.artist
        mediaPlayBtn?.text = if (playing) "⏸ إيقاف مؤقت" else "▶ تشغيل"
        mediaArtIv?.let { iv ->
            val key = "${track.title}|${track.c1}|${art != null}"
            if (art != null) {
                if (lastModalArtBmp !== art || lastModalArtKey != key) {
                    iv.setImageBitmap(art)
                    lastModalArtBmp = art
                    lastModalArtKey = key
                }
            } else if (lastModalArtKey != key) {
                val sz = (78f * dens).roundToInt()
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
        val t = prog.coerceIn(0f, 1.09f)
        val clamped = t.coerceIn(0f, 1f)
        val w = max(1, width).toFloat()
        val h = max(1, height).toFloat()
        val originCx = if (originRect.width() > 4f) originRect.centerX() else w * 0.5f
        val originCy = if (originRect.height() > 4f) originRect.centerY() else h * 0.5f
        val cardW = max(1f, cardHost.width.toFloat().takeIf { it > 10f } ?: (320f * dens))
        val cardH = max(1f, cardHost.height.toFloat().takeIf { it > 10f } ?: (340f * dens))
        val targetCx = w * 0.5f
        val targetCy = h * 0.5f

        val startScaleX = if (originRect.width() > 8f) (originRect.width() / cardW).coerceIn(0.20f, 0.85f) else 0.42f
        val startScaleY = if (originRect.height() > 8f) (originRect.height() / cardH).coerceIn(0.20f, 0.85f) else 0.42f
        val scX = startScaleX + (1f - startScaleX) * t
        val scY = startScaleY + (1f - startScaleY) * t

        cardHost.scaleX = scX.coerceIn(0.18f, 1.08f)
        cardHost.scaleY = scY.coerceIn(0.18f, 1.08f)
        cardHost.translationX = (originCx - targetCx) * (1f - t)
        cardHost.translationY = (originCy - targetCy) * (1f - t)
        cardHost.alpha = (clamped / 0.35f).coerceIn(0f, 1f)
        cardHost.invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (prog <= 0.004f) return
        val a = (prog.coerceIn(0f, 1f) * 142f).roundToInt().coerceIn(0, 180)
        scrimPaint.color = Color.argb(a, 6, 8, 14)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
    }

    private fun buildContentFor(type: ControlType) {
        contentBox.removeAllViews()
        onTimerRefresh = null
        mediaTitleTv = null
        mediaSubTv = null
        mediaArtIv = null
        mediaPlayBtn = null
        mediaSeekView = null

        val header = makeHeaderRow(type.titleAr)
        contentBox.addView(header)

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

    private fun makeHeaderRow(title: String, badgeText: String? = null): FrameLayout {
        return FrameLayout(context).apply {
            layoutDirection = LAYOUT_DIRECTION_RTL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (14f * dens).roundToInt()
            }
            val tv = TextView(context).apply {
                text = title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL)
            }
            val closeChip = TextView(context).apply {
                text = badgeText ?: "✕"
                setTextColor(Color.argb(225, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((11f * dens).roundToInt(), (5f * dens).roundToInt(), (11f * dens).roundToInt(), (5f * dens).roundToInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(38, 255, 255, 255))
                    cornerRadius = 999f
                }
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL)
                setOnClickListener {
                    onHaptic("tick")
                    close()
                }
            }
            addView(tv)
            addView(closeChip)
        }
    }

    private fun buildConnectivityDetail() {
        val items = listOf(
            QuadSpec(ControlType.AIRPLANE, "وضع الطيران", if (bridge.isAirplaneModeOn()) "مفعّل" else "متوقف", bridge.isAirplaneModeOn(), palette.orangeAccent) {
                bridge.openAirplaneSettings()
            },
            QuadSpec(ControlType.CELLULAR, "البيانات الخلوية", bridge.cellularStatusLabel(), bridge.isCellularConnected(), palette.greenAccent) {
                bridge.openCellularPanel()
            },
            QuadSpec(ControlType.WIFI, "Wi-Fi", bridge.wifiStatusLabel(), bridge.isWifiEnabled(), palette.blueAccent) {
                bridge.toggleWifiOrPanel()
            },
            QuadSpec(ControlType.BLUETOOTH, "البلوتوث", bridge.bluetoothStatusLabel(), bridge.isBluetoothEnabled(), palette.blueAccent) {
                bridge.toggleBluetoothOrSettings()
            },
            QuadSpec(ControlType.HOTSPOT, "نقطة الاتصال", "إدارة المشاركة", false, palette.greenAccent) {
                bridge.openHotspotSettings()
            },
            QuadSpec(ControlType.LOCATION, "الموقع GPS", if (bridge.isLocationEnabled()) "مفعّل" else "متوقف", bridge.isLocationEnabled(), palette.cyanAccent) {
                bridge.openLocationSettings()
            }
        )

        for (r in 0 until 3) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = LAYOUT_DIRECTION_RTL
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (r > 0) topMargin = (10f * dens).roundToInt()
                }
            }
            for (c in 0 until 2) {
                val spec = items[r * 2 + c]
                val card = makeConnectivityCard(spec).apply {
                    layoutParams = LinearLayout.LayoutParams(0, (92f * dens).roundToInt(), 1f).apply {
                        if (c == 0) marginEnd = (10f * dens).roundToInt()
                    }
                }
                row.addView(card)
            }
            contentBox.addView(row)
        }
    }

    private data class QuadSpec(
        val type: ControlType,
        val title: String,
        val sub: String,
        val active: Boolean,
        val accent: Int,
        val onTap: () -> Unit
    )

    private fun makeConnectivityCard(spec: QuadSpec): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            setPadding((10f * dens).roundToInt(), (10f * dens).roundToInt(), (10f * dens).roundToInt(), (10f * dens).roundToInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(34, 255, 255, 255))
                cornerRadius = 20f * dens
                setStroke((0.8f * dens).roundToInt(), Color.argb(38, 255, 255, 255))
            }
            val iconCircle = object : View(context) {
                private val bgP = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(canvas: Canvas) {
                    val cx = width * 0.5f
                    val cy = height * 0.5f
                    val rad = min(width, height) * 0.5f
                    bgP.color = if (spec.active) spec.accent else Color.argb(46, 255, 255, 255)
                    canvas.drawCircle(cx, cy, rad, bgP)
                    iconDrawer.drawIcon(canvas, spec.type, cx, cy, rad * 1.15f, Color.WHITE, spec.active, 0.7f, Color.WHITE)
                }
            }.apply {
                val sz = (40f * dens).roundToInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz)
            }
            val tTv = TextView(context).apply {
                text = spec.title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (5f * dens).roundToInt()
                }
            }
            val sTv = TextView(context).apply {
                text = spec.sub
                setTextColor(Color.argb(180, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(iconCircle)
            addView(tTv)
            addView(sTv)
            setOnClickListener {
                onHaptic("pop")
                springPop(this)
                spec.onTap()
                onRequestRefreshTiles()
            }
        }
    }

    private fun buildMediaDetail() {
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val artIv = ImageView(context).apply {
            val s = (76f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (14f * dens).roundToInt() }
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, 16f * dens)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val subTv = TextView(context).apply {
            setTextColor(Color.argb(190, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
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
            fillColor = Color.WHITE,
            trackColor = Color.argb(46, 255, 255, 255),
            onChange = { r -> media.seekRatio(r) }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (22f * dens).roundToInt()).apply {
                topMargin = (14f * dens).roundToInt()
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
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val tRem = TextView(context).apply {
            text = "-0:00"
            gravity = Gravity.END
            setTextColor(Color.argb(175, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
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
                topMargin = (14f * dens).roundToInt()
            }
        }
        val prevBtn = makeActionChip("⏮ السابق", false) {
            onHaptic("pop")
            media.prev()
        }
        val playBtn = makeActionChip(if (media.isPlaying()) "⏸ إيقاف" else "▶ تشغيل", true) {
            onHaptic("pop")
            media.togglePlay()
        }
        mediaPlayBtn = playBtn
        val nextBtn = makeActionChip("التالي ⏭", false) {
            onHaptic("pop")
            media.next()
        }
        ctrlRow.addView(prevBtn, LinearLayout.LayoutParams(0, (44f * dens).roundToInt(), 1f).apply { marginEnd = (8f * dens).roundToInt() })
        ctrlRow.addView(playBtn, LinearLayout.LayoutParams(0, (44f * dens).roundToInt(), 1.35f).apply { marginEnd = (8f * dens).roundToInt() })
        ctrlRow.addView(nextBtn, LinearLayout.LayoutParams(0, (44f * dens).roundToInt(), 1f))
        contentBox.addView(ctrlRow)

        val volRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (14f * dens).roundToInt()
            }
        }
        val spkGlyph = makeSmallIconView(ControlType.VOLUME, Color.argb(215, 255, 255, 255), 0.7f)
        val volSlider = ModalSliderView(
            context = context,
            horizontal = true,
            initial = bridge.readStream01(AudioManager.STREAM_MUSIC),
            fillColor = Color.WHITE,
            trackColor = Color.argb(42, 255, 255, 255),
            onChange = { r ->
                bridge.setStream01Async(AudioManager.STREAM_MUSIC, r)
                onRequestRefreshTiles()
            }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, (28f * dens).roundToInt(), 1f).apply {
                marginStart = (10f * dens).roundToInt()
            }
        }
        volRow.addView(spkGlyph, LinearLayout.LayoutParams((24f * dens).roundToInt(), (24f * dens).roundToInt()))
        volRow.addView(volSlider)
        contentBox.addView(volRow)

        val libBtn = makeActionChip("فتح مكتبة الموسيقى ↗", false) {
            onHaptic("pop")
            close()
            onCloseHostControlCenter()
            bridge.openMusicLibraryShortcut()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt()).apply {
                topMargin = (12f * dens).roundToInt()
            }
        }
        contentBox.addView(libBtn)
        media.emit()
    }

    private fun buildBrightnessDetail() {
        val pctBadge = TextView(context).apply {
            text = "${(bridge.readBrightness01() * 100f).roundToInt()}%"
            setTextColor(Color.argb(220, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (10f * dens).roundToInt()
            }
        }
        contentBox.addView(pctBadge)

        val bigCapsule = ModalVerticalCapsule(
            context = context,
            type = ControlType.BRIGHTNESS,
            initial = bridge.readBrightness01(),
            accentOnFill = palette.orangeAccent,
            iconDrawer = iconDrawer
        ) { frac ->
            pctBadge.text = "${(frac * 100f).roundToInt()}%"
            bridge.setBrightness01(frac)
            onRequestRefreshTiles()
        }.apply {
            layoutParams = LinearLayout.LayoutParams((114f * dens).roundToInt(), (246f * dens).roundToInt()).apply {
                bottomMargin = (16f * dens).roundToInt()
            }
        }
        contentBox.addView(bigCapsule)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_RTL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        lateinit var eyeBtn: TextView
        eyeBtn = makeActionChip(if (bridge.eyeComfortOn) "راحة العين ✓" else "راحة العين", bridge.eyeComfortOn) {
            onHaptic("pop")
            val on = bridge.toggleEyeComfort()
            styleActionChip(eyeBtn, on)
            eyeBtn.text = if (on) "راحة العين ✓" else "راحة العين"
            onRequestRefreshTiles()
        }
        lateinit var autoBtn: TextView
        autoBtn = makeActionChip(if (bridge.isAutoBrightness()) "سطوع تلقائي ✓" else "سطوع تلقائي", bridge.isAutoBrightness()) {
            onHaptic("pop")
            val on = bridge.toggleAutoBrightness()
            styleActionChip(autoBtn, on)
            autoBtn.text = if (on) "سطوع تلقائي ✓" else "سطوع تلقائي"
            bigCapsule.setLevel(bridge.readBrightness01())
            onRequestRefreshTiles()
        }
        val dispBtn = makeActionChip("الشاشة", false) {
            onHaptic("tick")
            bridge.openDisplaySettings()
        }
        row.addView(eyeBtn, LinearLayout.LayoutParams(0, (42f * dens).roundToInt(), 1f).apply { marginEnd = (6f * dens).roundToInt() })
        row.addView(autoBtn, LinearLayout.LayoutParams(0, (42f * dens).roundToInt(), 1f).apply { marginEnd = (6f * dens).roundToInt() })
        row.addView(dispBtn, LinearLayout.LayoutParams(0, (42f * dens).roundToInt(), 0.85f))
        contentBox.addView(row)

        if (!bridge.canWriteSystemSettings()) {
            val permPill = makeActionChip("منح إذن تعديل السطوع على كل النظام", false) {
                onHaptic("pop")
                bridge.openWriteSettingsPermission()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (40f * dens).roundToInt()).apply {
                    topMargin = (10f * dens).roundToInt()
                }
            }
            contentBox.addView(permPill)
        }
    }

    private fun buildVolumeDetail() {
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
                bottomMargin = (14f * dens).roundToInt()
            }
        }
        for ((idx, spec) in streams.withIndex()) {
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < streams.lastIndex) marginEnd = (10f * dens).roundToInt()
                }
            }
            val pctTv = TextView(context).apply {
                text = "${(bridge.readStream01(spec.second) * 100f).roundToInt()}%"
                setTextColor(Color.argb(215, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (6f * dens).roundToInt()
                }
            }
            val cap = ModalVerticalCapsule(
                context = context,
                type = ControlType.VOLUME,
                initial = bridge.readStream01(spec.second),
                accentOnFill = spec.third,
                iconDrawer = iconDrawer
            ) { frac ->
                pctTv.text = "${(frac * 100f).roundToInt()}%"
                bridge.setStream01Async(spec.second, frac)
                onRequestRefreshTiles()
            }.apply {
                layoutParams = LinearLayout.LayoutParams((78f * dens).roundToInt(), (216f * dens).roundToInt())
            }
            val lbl = TextView(context).apply {
                text = spec.first
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (7f * dens).roundToInt()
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
        contentBox.addView(muteBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt()))
    }

    private fun buildFlashlightDetail() {
        activeTorchLevel = if (bridge.isTorchOn()) bridge.torchLevel else 0
        val statusTv = TextView(context).apply {
            text = if (activeTorchLevel == 0) "المصباح مطفأ" else "مستوى الإضاءة: $activeTorchLevel / 4"
            setTextColor(Color.argb(225, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (12f * dens).roundToInt()
            }
        }
        contentBox.addView(statusTv)

        val torchBar = TorchBeamSelectorView(context, activeTorchLevel, iconDrawer) { newLevel ->
            if (newLevel != activeTorchLevel) {
                onHaptic("pop")
                activeTorchLevel = newLevel
                bridge.setTorchState(newLevel > 0, max(1, newLevel))
                statusTv.text = if (newLevel == 0) "المصباح مطفأ" else "مستوى الإضاءة: $newLevel / 4"
                onRequestRefreshTiles()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams((114f * dens).roundToInt(), (256f * dens).roundToInt()).apply {
                bottomMargin = (14f * dens).roundToInt()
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
            statusTv.text = if (activeTorchLevel == 0) "المصباح مطفأ" else "مستوى الإضاءة: $activeTorchLevel / 4"
            styleActionChip(toggleBtn, nextOn)
            toggleBtn.text = if (nextOn) "إطفاء المصباح" else "تشغيل المصباح"
            onRequestRefreshTiles()
        }
        contentBox.addView(toggleBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt()))
    }

    private fun buildFocusDetail() {
        val modes = listOf("عدم الإزعاج", "وضع النوم", "تركيز العمل", "القيادة")
        val isOn = bridge.isFocusOn()
        for ((idx, label) in modes.withIndex()) {
            val active = isOn && idx == 0
            val btn = makeActionChip(if (active) "🌙 $label — مفعّل" else "🌙 $label", active).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (46f * dens).roundToInt()).apply {
                    if (idx > 0) topMargin = (8f * dens).roundToInt()
                }
            }
            btn.setOnClickListener {
                onHaptic("pop")
                val next = !bridge.isFocusOn()
                bridge.setFocusOn(next)
                onRequestRefreshTiles()
                close()
            }
            contentBox.addView(btn)
        }
        if (!bridge.hasSystemDndPolicyAccess()) {
            val permBtn = makeActionChip("ربط مع عدم الإزعاج للنظام", false).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt()).apply {
                    topMargin = (12f * dens).roundToInt()
                }
            }
            permBtn.setOnClickListener {
                onHaptic("pop")
                bridge.openSystemDndPolicySettings()
            }
            contentBox.addView(permBtn)
        }
    }

    private fun buildTimerDetail() {
        val bigTime = TextView(context).apply {
            text = bridge.formatTimerMmSs()
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (12f * dens).roundToInt()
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
                row.addView(chip, LinearLayout.LayoutParams(0, (40f * dens).roundToInt(), 1f).apply {
                    if (c < 2) marginEnd = (8f * dens).roundToInt()
                })
            }
            contentBox.addView(row)
        }

        val ctrlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8f * dens).roundToInt()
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
        ctrlRow.addView(startBtn, LinearLayout.LayoutParams(0, (44f * dens).roundToInt(), 1.4f).apply { marginEnd = (8f * dens).roundToInt() })
        ctrlRow.addView(resetBtn, LinearLayout.LayoutParams(0, (44f * dens).roundToInt(), 1f))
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 36f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            setPadding((12f * dens).roundToInt(), (8f * dens).roundToInt(), (12f * dens).roundToInt(), (10f * dens).roundToInt())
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
                    if (ri > 0) topMargin = (7f * dens).roundToInt()
                }
            }
            for ((ci, key) in r.withIndex()) {
                val isOp = key in listOf("÷", "×", "−", "+", "=")
                val weight = if (ri == 4 && key == "0") 2f else 1f
                val btn = TextView(context).apply {
                    text = key
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(if (isOp) palette.orangeAccent else Color.argb(44, 255, 255, 255))
                        cornerRadius = 999f
                    }
                    setOnClickListener {
                        springPop(this)
                        onKey(key)
                    }
                }
                rowView.addView(btn, LinearLayout.LayoutParams(0, (46f * dens).roundToInt(), weight).apply {
                    if (ci < r.lastIndex) marginEnd = (7f * dens).roundToInt()
                })
            }
            contentBox.addView(rowView)
        }
        val sysBtn = makeActionChip("فتح حاسبة الجهاز ↗", false) {
            onHaptic("pop")
            if (!bridge.openSystemCalculator()) {
                onHaptic("tick")
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (40f * dens).roundToInt()).apply {
                topMargin = (10f * dens).roundToInt()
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
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (46f * dens).roundToInt()).apply {
                    if (idx > 0) topMargin = (8f * dens).roundToInt()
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
        lateinit var eyeToggle: TextView
        eyeToggle = makeActionChip(if (bridge.eyeComfortOn) "راحة العين (دافئ) — مفعّل" else "راحة العين (دافئ) — متوقف", bridge.eyeComfortOn) {
            onHaptic("pop")
            val on = bridge.toggleEyeComfort()
            styleActionChip(eyeToggle, on)
            eyeToggle.text = if (on) "راحة العين (دافئ) — مفعّل" else "راحة العين (دافئ) — متوقف"
            onRequestRefreshTiles()
        }
        contentBox.addView(eyeToggle, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (46f * dens).roundToInt()))

        val lbl = TextView(context).apply {
            text = "دفء الشاشة: ${(bridge.eyeComfortStrength * 100f).roundToInt()}%"
            setTextColor(Color.argb(200, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (14f * dens).roundToInt()
                bottomMargin = (6f * dens).roundToInt()
            }
        }
        contentBox.addView(lbl)

        val warmSlider = ModalSliderView(
            context = context,
            horizontal = true,
            initial = bridge.eyeComfortStrength,
            fillColor = palette.orangeAccent,
            trackColor = Color.argb(42, 255, 255, 255)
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
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (42f * dens).roundToInt()).apply {
                topMargin = (14f * dens).roundToInt()
            }
        }
        contentBox.addView(sysBtn)
    }

    private fun buildGenericDeviceDetail(type: ControlType) {
        val (statusText, active, actionLabel, onAction) = when (type) {
            ControlType.WIFI -> QuadDetail(bridge.wifiStatusLabel(), bridge.isWifiEnabled(), "فتح إعدادات Wi-Fi") {
                bridge.toggleWifiOrPanel()
            }
            ControlType.BLUETOOTH -> QuadDetail(bridge.bluetoothStatusLabel(), bridge.isBluetoothEnabled(), "تبديل / فتح البلوتوث") {
                bridge.toggleBluetoothOrSettings()
            }
            ControlType.CELLULAR -> QuadDetail(bridge.cellularStatusLabel(), bridge.isCellularConnected(), "إدارة البيانات والإنترنت") {
                bridge.openCellularPanel()
            }
            ControlType.AIRPLANE -> QuadDetail(if (bridge.isAirplaneModeOn()) "وضع الطيران مفعّل" else "وضع الطيران متوقف", bridge.isAirplaneModeOn(), "فتح إعدادات الطيران") {
                bridge.openAirplaneSettings()
            }
            ControlType.HOTSPOT -> QuadDetail("مشاركة الإنترنت لاسلكياً", false, "فتح إعدادات نقطة الاتصال") {
                bridge.openHotspotSettings()
            }
            ControlType.LOCATION -> QuadDetail(if (bridge.isLocationEnabled()) "خدمات الموقع مفعّلة" else "خدمات الموقع متوقفة", bridge.isLocationEnabled(), "فتح إعدادات الموقع") {
                bridge.openLocationSettings()
            }
            ControlType.ROTATION -> QuadDetail(if (bridge.isRotationLocked()) "تدوير الشاشة مقفول" else "التدوير التلقائي مفعّل", bridge.isRotationLocked(), if (bridge.isRotationLocked()) "إلغاء قفل التدوير" else "قفل التدوير") {
                bridge.toggleRotationLock()
            }
            ControlType.BATTERY -> {
                val b = bridge.readBatterySnapshot()
                val info = "${b.pct}% · ${if (b.charging) "قيد الشحن" else "غير موصل"}${if (b.powerSave) " · توفير الطاقة نشط" else ""}"
                QuadDetail(info, b.charging || b.powerSave, "إعدادات البطارية وتوفير الطاقة") {
                    bridge.openBatterySaverSettings()
                }
            }
            ControlType.CAMERA -> QuadDetail("تشغيل الكاميرا الفورية", false, "فتح الكاميرا الآن") {
                close()
                onCloseHostControlCenter()
                bridge.openCameraShortcut()
            }
            ControlType.ALARM -> QuadDetail("عرض وإدارة المنبّهات", false, "فتح المنبّه") {
                bridge.openSystemAlarms()
            }
            ControlType.KEEP_AWAKE -> QuadDetail(if (bridge.keepScreenOn) "الشاشة تبقى مضاءة دائماً" else "انطفاء الشاشة تلقائياً", bridge.keepScreenOn, if (bridge.keepScreenOn) "السماح بالإطفاء التلقائي" else "إبقاء الشاشة مضاءة") {
                bridge.toggleKeepScreenOn()
            }
            ControlType.LOCK_CUSTOMIZE -> QuadDetail("تخصيص الساعة والخلفيات", false, "فتح محرر شاشة القفل") {
                close()
                onCloseHostControlCenter()
                bridge.openLockCustomizerShortcut()
            }
            else -> QuadDetail(type.titleAr, false, "تنفيذ") {}
        }

        val glyphWrap = makeSmallIconView(type, Color.WHITE, if (active) 1f else 0.5f).apply {
            layoutParams = LinearLayout.LayoutParams((58f * dens).roundToInt(), (58f * dens).roundToInt()).apply {
                bottomMargin = (10f * dens).roundToInt()
            }
        }
        contentBox.addView(glyphWrap)

        val statusTv = TextView(context).apply {
            text = statusText
            setTextColor(Color.argb(215, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (14f * dens).roundToInt()
            }
        }
        contentBox.addView(statusTv)

        val actionBtn = makeActionChip(actionLabel, active) {
            onHaptic("pop")
            onAction()
            onRequestRefreshTiles()
            if (type == ControlType.ROTATION || type == ControlType.KEEP_AWAKE) close()
        }
        contentBox.addView(actionBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (46f * dens).roundToInt()))
    }

    private data class QuadDetail(
        val status: String,
        val active: Boolean,
        val actionLabel: String,
        val onAction: () -> Unit
    )

    private fun makeSmallIconView(type: ControlType, tint: Int, level01: Float): View {
        return object : View(context) {
            override fun onDraw(canvas: Canvas) {
                iconDrawer.drawIcon(canvas, type, width * 0.5f, height * 0.5f, min(width, height) * 0.84f, tint, false, level01, tint)
            }
        }
    }

    private fun makeActionChip(label: String, active: Boolean, onClick: (() -> Unit)? = null): TextView {
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding((12f * dens).roundToInt(), (6f * dens).roundToInt(), (12f * dens).roundToInt(), (6f * dens).roundToInt())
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
            setColor(if (active) Color.argb(242, 255, 255, 255) else Color.argb(44, 255, 255, 255))
            cornerRadius = 999f
            setStroke((0.8f * dens).roundToInt(), Color.argb(if (active) 0 else 44, 255, 255, 255))
        }
    }

    private fun springPop(v: View) {
        v.animate().cancel()
        v.scaleX = 0.92f
        v.scaleY = 0.92f
        v.animate().scaleX(1f).scaleY(1f).setDuration(300L).setInterpolator(OvershootInterpolator(1.7f)).start()
    }

    private fun fmtSec(sec: Int): String = "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"

    private inner class GlassModalCard(context: Context) : FrameLayout(context) {
        private val glass = LiquidGlassCardHelper(
            backdrop = backdrop,
            perf = perf,
            radiusDp = 30f,
            bezelDp = 18f,
            thickDp = 18f,
            ior = 1.50f,
            shadowInt = 0f,
            innerShadow = 0f,
            useBlurredBackdrop = true,
            crystalGlassMode = true,
            clockInnerOp = 0.92f,
            clockInnerThick = 0.28f,
            clockInnerAngleDeg = 58f,
            clockInnerFade = 0.95f,
            clockInnerColor = Color.WHITE,
            crystalBlur = 0.42f
        )

        init {
            setWillNotDraw(false)
            clipChildren = true
        }

        override fun onDraw(canvas: Canvas) {
            val ox = x + translationX
            val oy = y + translationY
            glass.draw(this, canvas, palette.modalGlassBg, ox, oy)
        }
    }

    private class ModalSliderView(
        context: Context,
        private val horizontal: Boolean,
        initial: Float,
        private val fillColor: Int,
        private val trackColor: Int,
        private val onChange: (Float) -> Unit
    ) : View(context) {
        private val dens = resources.displayMetrics.density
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

    private class ModalVerticalCapsule(
        context: Context,
        private val type: ControlType,
        initial: Float,
        private val accentOnFill: Int,
        private val iconDrawer: ControlIconDrawer,
        private val onChange: (Float) -> Unit
    ) : View(context) {
        private val dens = resources.displayMetrics.density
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
                    val raw = startLevel + dy / max(80f * dens, height * 0.85f)
                    level = raw.coerceIn(0f, 1f)
                    overStretch = when {
                        raw > 1f -> ((raw - 1f) * 0.25f).coerceIn(0f, 0.08f)
                        raw < 0f -> ((raw) * 0.25f).coerceIn(-0.08f, 0f)
                        else -> 0f
                    }
                    scaleY = 1f + abs(overStretch)
                    scaleX = 1f - abs(overStretch) * 0.45f
                    onChange(level)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    animate().cancel()
                    animate().scaleX(1f).scaleY(1f).setDuration(320L).setInterpolator(OvershootInterpolator(2f)).start()
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val r = min(w, h) * 0.34f
            rect.set(0f, 0f, w, h)
            paint.color = Color.argb(48, 255, 255, 255)
            canvas.drawRoundRect(rect, r, r, paint)

            path.reset()
            path.addRoundRect(rect, r, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(path)
            val fillTop = h * (1f - level)
            paint.color = Color.argb(240, 255, 255, 255)
            canvas.drawRect(0f, fillTop, w, h, paint)
            canvas.restore()

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.2f * dens
            paint.color = Color.argb(72, 255, 255, 255)
            canvas.drawRoundRect(rect, r, r, paint)
            paint.style = Paint.Style.FILL

            val iconY = h - w * 0.44f
            val covered = fillTop <= iconY
            val iconCol = if (covered) accentOnFill else Color.WHITE
            iconDrawer.drawIcon(canvas, type, w * 0.5f, iconY, w * 0.34f, iconCol, level > 0.02f, level, iconCol)
        }
    }

    private class TorchBeamSelectorView(
        context: Context,
        initialLevel: Int,
        private val iconDrawer: ControlIconDrawer,
        private val onLevelChanged: (Int) -> Unit
    ) : View(context) {
        private val dens = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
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
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val r = w * 0.36f
            rect.set(0f, 0f, w, h)
            paint.color = Color.argb(42, 255, 255, 255)
            canvas.drawRoundRect(rect, r, r, paint)

            val pad = 8f * dens
            val segGap = 6f * dens
            val segH = (h - pad * 2f - segGap * 3f) / 4f
            for (seg in 1..4) {
                val idxFromTop = 4 - seg
                val top = pad + idxFromTop * (segH + segGap)
                val lit = level >= seg
                paint.color = if (lit) Color.argb(242, 255, 255, 255) else Color.argb(36, 255, 255, 255)
                rect.set(pad, top, w - pad, top + segH)
                val cr = if (seg == 1 || seg == 4) r * 0.72f else 10f * dens
                canvas.drawRoundRect(rect, cr, cr, paint)
            }
            val iconCol = if (level >= 1) Color.rgb(18, 22, 30) else Color.WHITE
            iconDrawer.drawIcon(canvas, ControlType.FLASHLIGHT, w * 0.5f, h - pad - segH * 0.5f, w * 0.34f, iconCol, level > 0, 1f, iconCol)
        }
    }
}
