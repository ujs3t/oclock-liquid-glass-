package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class LiquidGlassCardHelper(
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor,
    private val radiusDp: Float,
    private val bezelDp: Float,
    private val thickDp: Float,
    private val ior: Float,
    private val shadowInt: Float,
    private val innerShadow: Float = 0f,
    private val useBlurredBackdrop: Boolean = false,
    private val crystalGlassMode: Boolean = false,
    private val clockInnerOp: Float = 0f,
    private val clockInnerThick: Float = 0.3f,
    private val clockInnerAngleDeg: Float = 76f,
    private val clockInnerFade: Float = 1f,
    private val clockInnerColor: Int = Color.WHITE,
    private val crystalBlur: Float = 0.22f
) {
    // Share the compiled CARD_AGSL program on the UI thread to avoid per-card SkSL compile hitches.
    private fun activeShader(): RuntimeShader? =
        if (Build.VERSION.SDK_INT >= 33) LiquidGlassShaders.acquireCardShader() else null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dstRect = RectF()
    private var cpuBmp: Bitmap? = null
    private var cpuKey = ""

    fun draw(
        view: View,
        canvas: Canvas,
        glassBgColor: Int,
        originX: Float,
        originY: Float,
        shadowOverride: Float = shadowInt,
        innerOverride: Float = innerShadow,
        thickOverride: Float = thickDp,
        drawTopOffsetPx: Float = 0f
    ) {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 1f || h <= 1f) return
        val topOff = drawTopOffsetPx.coerceIn(0f, max(0f, h - 4f))
        val effH = (h - topOff).coerceAtLeast(2f)
        val dens = view.resources.displayMetrics.density
        drawRect(
            view = view,
            canvas = canvas,
            glassBgColor = glassBgColor,
            localLeft = 0f,
            localTop = topOff,
            localW = w,
            localH = effH,
            radiusPx = radiusDp * dens,
            originX = originX,
            originY = originY + topOff,
            shadowOverride = shadowOverride,
            innerOverride = innerOverride,
            bezelPxOverride = bezelDp * dens,
            thickPxOverride = thickOverride * dens,
            crystalBlurOverride = crystalBlur
        )
    }

    fun drawRect(
        view: View,
        canvas: Canvas,
        glassBgColor: Int,
        localLeft: Float,
        localTop: Float,
        localW: Float,
        localH: Float,
        radiusPx: Float,
        originX: Float,
        originY: Float,
        shadowOverride: Float = shadowInt,
        innerOverride: Float = innerShadow,
        bezelPxOverride: Float = bezelDp * view.resources.displayMetrics.density,
        thickPxOverride: Float = thickDp * view.resources.displayMetrics.density,
        crystalBlurOverride: Float = crystalBlur
    ) {
        if (localW <= 1f || localH <= 1f) return
        val dens = view.resources.displayMetrics.density
        val isPreBlurred = useBlurredBackdrop && backdrop.blurredShader != null
        val shaderSrc = if (useBlurredBackdrop) {
            backdrop.blurredShader ?: backdrop.compositedShader ?: backdrop.wallShader
        } else {
            backdrop.compositedShader ?: backdrop.wallShader
        }
        val sh = activeShader()
        if (Build.VERSION.SDK_INT >= 33 && sh != null && shaderSrc != null) {
            val trackPerf = perf.isSamplingActive
            val t0 = if (trackPerf) SystemClock.elapsedRealtimeNanos() else 0L
            val blurSrc = backdrop.blurredShader ?: shaderSrc
            LiquidGlassShaders.configureCardShader(
                sh, shaderSrc, originX, originY, localW, localH, radiusPx, bezelPxOverride, thickPxOverride, ior,
                glassBgColor, shadowOverride, innerOverride,
                preBlurred = isPreBlurred,
                blurBackdrop = blurSrc,
                crystalMode = crystalGlassMode,
                density = dens,
                clockInnerOp = clockInnerOp,
                clockInnerThick = clockInnerThick,
                clockInnerAngleDeg = clockInnerAngleDeg,
                clockInnerFade = clockInnerFade,
                clockInnerColor = clockInnerColor,
                crystalBlur = crystalBlurOverride
            )
            paint.shader = sh
            if (localLeft != 0f || localTop != 0f) {
                canvas.save()
                canvas.translate(localLeft, localTop)
                canvas.drawRect(0f, 0f, localW, localH, paint)
                canvas.restore()
            } else {
                canvas.drawRect(0f, 0f, localW, localH, paint)
            }
            paint.shader = null
            if (trackPerf) perf.recordWork("cardsDraw", (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
        } else {
            val blurBmp = if (useBlurredBackdrop) backdrop.blurredBitmap else null
            val wall = blurBmp ?: backdrop.compositedBitmap ?: backdrop.wallBitmap ?: return
            val fullRes = localW <= 120f * dens && localH <= 120f * dens
            val bw = max(16, if (fullRes) localW.roundToInt() else (localW / 2f).roundToInt())
            val bh = max(16, if (fullRes) localH.roundToInt() else (localH / 2f).roundToInt())
            val cpuShadow = max(max(shadowOverride, innerOverride * 0.85f), clockInnerOp * 0.65f)
            val srcId = if (blurBmp != null) 2 else if (backdrop.compositedBitmap != null) 1 else 0
            val key = "${wall.generationId}|$srcId|${originX.roundToInt()}|${originY.roundToInt()}|$bw|$bh|${radiusPx.roundToInt()}|$glassBgColor|${(cpuShadow * 100).roundToInt()}|${thickPxOverride.roundToInt()}|${(backdrop.wallScaleX * 100).roundToInt()}"
            var out = cpuBmp?.takeIf { it.width == bw && it.height == bh }
            if (out == null || cpuKey != key) {
                if (out == null) {
                    out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    cpuBmp = out
                }
                val isBlur = blurBmp != null
                val isComp = !isBlur && backdrop.compositedBitmap != null
                val wLeft = if (isBlur) backdrop.blurredLeft else backdrop.wallLeft
                val wTop = if (isBlur) backdrop.blurredTop else backdrop.wallTop
                val scX = when {
                    isBlur -> backdrop.blurredScaleX
                    isComp -> backdrop.wallScaleX * (backdrop.wallBitmap!!.width.toFloat() / wall.width)
                    else -> backdrop.wallScaleX
                }
                val scY = when {
                    isBlur -> backdrop.blurredScaleY
                    isComp -> backdrop.wallScaleY * (backdrop.wallBitmap!!.height.toFloat() / wall.height)
                    else -> backdrop.wallScaleY
                }
                NativeGlass.renderCardCpuFallback(
                    wall, out, originX, originY, localW, localH, radiusPx,
                    wLeft, wTop, scX, scY,
                    bezelPxOverride, thickPxOverride, ior, glassBgColor, cpuShadow
                )
                cpuKey = key
            }
            dstRect.set(localLeft, localTop, localLeft + localW, localTop + localH)
            canvas.drawBitmap(out, null, dstRect, paint)
        }
    }
}

class DynamicIslandView(context: Context) : FrameLayout(context) {
    private enum class Mode {
        IDLE,
        PULSE,
        COMPACT_MUSIC,
        COMPACT_FLASH,
        COMPACT_DND,
        COMPACT_CHARGING,
        EXPANDED_MUSIC,
        EXPANDED_INFO
    }

    private val dens = resources.displayMetrics.density
    private val uiHandler = Handler(Looper.getMainLooper())
    private var mode = Mode.IDLE

    // ── Shape / chrome ──────────────────────────────────────────────────────
    private val pillBg = GradientDrawable().apply {
        setColor(Color.BLACK)
        cornerRadius = 18f * dens
        setStroke((1f * dens).roundToInt().coerceAtLeast(1), Color.argb(38, 255, 255, 255))
    }
    private val innerHighlight = object : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        override fun onDraw(canvas: Canvas) {
            if (width <= 2 || height <= 2) return
            val inset = dens * 0.9f
            val r = (curCornerPx - inset).coerceAtLeast(8f * dens)
            p.strokeWidth = dens * 0.9f
            p.color = Color.argb(26, 255, 255, 255)
            val rect = RectF(inset, inset, width - inset, height - inset)
            // top arc highlight only
            canvas.drawArc(rect, 200f, 140f, false, p)
        }
    }.apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private var curCornerPx = 18f * dens
    private var morphWAnim: ValueAnimator? = null
    private var morphHAnim: ValueAnimator? = null
    private var morphRAnim: ValueAnimator? = null
    private var jellyAnim: ValueAnimator? = null

    // ── Public callbacks / API surface (kept compatible) ────────────────────
    var onPrev: (() -> Unit)? = null
    var onPlayToggle: (() -> Unit)? = null
    var onNext: (() -> Unit)? = null
    var onToggleFlash: (() -> Unit)? = null
    var onOpenLibrary: (() -> Unit)? = null
    var onHaptic: ((String) -> Unit)? = null

    private var currentTrack: TrackInfo = AppConstants.QUEUE[0]
    private var currentArt: Bitmap? = null
    private var lastSongId = ""
    private var playingState = false
    private var flashOn = false
    private var dndOn = false
    private var batPct = 92
    private var batCharging = false
    private var accentColor = 0xFF30D158.toInt()

    // Dismissed-by-swipe state (keeps the black capsule until next meaningful event)
    private var musicDismissed = false
    private var flashDismissed = false
    private var dndDismissed = false
    private var chargingDismissed = false
    private var pulseDismissed = false
    private var dismissToken = 0

    // ── Pulse / generic compact row ─────────────────────────────────────────
    private val pulseRow: LinearLayout
    private val pulseDot: View
    private val pulseIcon: ImageView
    private val pulseLabel: TextView
    private val pulseTrailing: TextView

    // ── Compact music row (iPhone: art left, waveform right) ────────────────
    private val compactRow: LinearLayout
    private val compactArt: ImageView
    private val compactArtWrap: FrameLayout
    private val compactTitle: TextView
    private val compactWave: MiniEqView

    // ── Compact charging row ─────────────────────────────────────────────────
    private val chargingCompactRow: LinearLayout
    private val chargingCompactIcon: ImageView
    private val chargingCompactLabel: TextView
    private val chargingCompactPct: TextView

    // ── Expanded music card ──────────────────────────────────────────────────
    private val expandedBox: LinearLayout
    private val expArt: ImageView
    private val expTitle: TextView
    private val expSub: TextView
    private val expWave: MiniEqView
    private val expProgressTrack: FrameLayout
    private val expProgressFill: View
    private val expTimeStart: TextView
    private val expTimeEnd: TextView
    private val expPrevBtn: ImageView
    private val expPlayBtn: ImageView
    private val expNextBtn: ImageView
    private val expAirplayBtn: ImageView

    // ── Expanded info card (charging / generic rich) ─────────────────────────
    private val expandedInfoBox: LinearLayout
    private val infoIcon: ImageView
    private val infoTitle: TextView
    private val infoSub: TextView
    private val infoAction: TextView

    private val settleRunnable = Runnable { settleToRestingMode(animated = true) }
    private var progressAnim: ValueAnimator? = null
    private var progressFrac = 0.08f

    // ── Gesture state ───────────────────────────────────────────────────────
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownRawX = 0f
    private var touchDownRawY = 0f
    private var dragging = false
    private var draggingAxis = 0 // 0=none, 1=vertical, 2=horizontal
    private var dragStartH = 0
    private var dragStartW = 0
    private var longPressFired = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressRunnable = Runnable {
        if (!dragging && draggingAxis == 0) {
            longPressFired = true
            onHaptic?.invoke("heavy")
            if (mode != Mode.EXPANDED_MUSIC && mode != Mode.EXPANDED_INFO) {
                expandInteractive()
            } else {
                collapseWithSpring()
            }
        }
    }

    private class MiniEqView(context: Context) : View(context) {
        private val dens = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var barColor = 0xFF34C759.toInt()
        private var phase = 0f
        private val levels = floatArrayOf(0.32f, 0.52f, 0.28f, 0.44f, 0.36f)
        private val targets = floatArrayOf(0.32f, 0.52f, 0.28f, 0.44f, 0.36f)
        var active = false
            set(value) {
                if (field == value) return
                field = value
                if (value && isAttachedToWindow && visibility == VISIBLE) startAnim() else stopAnim()
                invalidate()
            }
        private val anim = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { a ->
                phase = a.animatedValue as Float
                // ease levels toward targets
                for (i in levels.indices) {
                    val t = if (active) (0.20f + 0.80f * abs(sin(phase + i * 0.85f))) else 0.16f
                    targets[i] = t
                    levels[i] += (targets[i] - levels[i]) * 0.28f
                }
                invalidate()
            }
        }
        private fun startAnim() { if (!anim.isStarted) anim.start() else if (anim.isPaused) anim.resume() }
        private fun stopAnim() {
            if (anim.isStarted) anim.pause()
            for (i in levels.indices) { levels[i] = 0.16f; targets[i] = 0.16f }
            invalidate()
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); if (active && visibility == VISIBLE) startAnim() }
        override fun onDetachedFromWindow() { if (anim.isStarted) anim.cancel(); super.onDetachedFromWindow() }
        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (active && visibility == VISIBLE && isAttachedToWindow) startAnim() else stopAnim()
        }
        override fun onDraw(canvas: Canvas) {
            val count = 5
            val bw = 2.6f * dens
            val gap = 1.8f * dens
            val totalW = bw * count + gap * (count - 1)
            val sx = (width - totalW) * 0.5f
            val h = height.toFloat()
            p.color = barColor
            for (i in 0 until count) {
                val frac = levels[i]
                val bh = max(bw, h * frac)
                val x = sx + i * (bw + gap)
                val y = (h - bh) * 0.5f
                canvas.drawRoundRect(x, y, x + bw, y + bh, bw * 0.5f, bw * 0.5f, p)
            }
        }
    }

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
        val wCollapsed = (126f * dens).roundToInt()
        val hCollapsed = (36f * dens).roundToInt()
        layoutParams = LayoutParams(wCollapsed, hCollapsed, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        background = pillBg
        elevation = 14f * dens
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, curCornerPx)
            }
        }
        isClickable = true
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO

        // ── Pulse row ────────────────────────────────────────────────────
        pulseRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_RTL
            alpha = 0f
            visibility = GONE
            setPadding((14f * dens).roundToInt(), 0, (14f * dens).roundToInt(), 0)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        pulseDot = View(context).apply {
            val ds = (8f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(ds, ds).apply { marginEnd = (8f * dens).roundToInt() }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF30D158.toInt())
            }
        }
        pulseIcon = ImageView(context).apply {
            val s = (18f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (8f * dens).roundToInt() }
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = GONE
        }
        pulseLabel = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        pulseTrailing = TextView(context).apply {
            setTextColor(Color.argb(210, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = (8f * dens).roundToInt()
            }
        }
        pulseRow.addView(pulseDot)
        pulseRow.addView(pulseIcon)
        pulseRow.addView(pulseLabel)
        pulseRow.addView(pulseTrailing)
        addView(pulseRow)

        // ── Compact music row ────────────────────────────────────────────
        compactRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            alpha = 0f
            visibility = GONE
            setPadding((10f * dens).roundToInt(), 0, (12f * dens).roundToInt(), 0)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        compactArt = ImageView(context).apply {
            val s = (24f * dens).roundToInt()
            layoutParams = FrameLayout.LayoutParams(s, s)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        compactArtWrap = FrameLayout(context).apply {
            val s = (24f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (10f * dens).roundToInt() }
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, 7f * dens)
                }
            }
            addView(compactArt)
        }
        compactTitle = TextView(context).apply {
            setTextColor(Color.argb(220, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = INVISIBLE // keeps spacing: art left, waveform right (iPhone style)
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        compactWave = MiniEqView(context).apply {
            layoutParams = LinearLayout.LayoutParams((22f * dens).roundToInt(), (16f * dens).roundToInt()).apply {
                marginStart = (8f * dens).roundToInt()
            }
        }
        compactRow.addView(compactArtWrap)
        compactRow.addView(compactTitle)
        compactRow.addView(compactWave)
        addView(compactRow)

        // ── Compact charging row ─────────────────────────────────────────
        chargingCompactRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            alpha = 0f
            visibility = GONE
            setPadding((14f * dens).roundToInt(), 0, (14f * dens).roundToInt(), 0)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        chargingCompactIcon = ImageView(context).apply {
            val s = (18f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s)
        }
        chargingCompactLabel = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            text = "Charging"
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8f * dens).roundToInt()
            }
        }
        chargingCompactPct = TextView(context).apply {
            setTextColor(0xFF34C759.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        chargingCompactRow.addView(chargingCompactIcon)
        chargingCompactRow.addView(chargingCompactLabel)
        chargingCompactRow.addView(chargingCompactPct)
        addView(chargingCompactRow)

        // ── Expanded music card ──────────────────────────────────────────
        expandedBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            alpha = 0f
            visibility = GONE
            setPadding((18f * dens).roundToInt(), (16f * dens).roundToInt(), (18f * dens).roundToInt(), (14f * dens).roundToInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        val expTop = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        expArt = ImageView(context).apply {
            val s = (56f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (14f * dens).roundToInt() }
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, 14f * dens)
                }
            }
            setOnClickListener {
                onHaptic?.invoke("pop")
                collapseWithSpring()
                onOpenLibrary?.invoke()
            }
        }
        val expMeta = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                onHaptic?.invoke("pop")
                collapseWithSpring()
                onOpenLibrary?.invoke()
            }
        }
        expTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
        }
        expSub = TextView(context).apply {
            setTextColor(Color.argb(170, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (2f * dens).roundToInt(), 0, 0)
        }
        expMeta.addView(expTitle)
        expMeta.addView(expSub)

        expWave = MiniEqView(context).apply {
            layoutParams = LinearLayout.LayoutParams((28f * dens).roundToInt(), (22f * dens).roundToInt()).apply {
                marginStart = (8f * dens).roundToInt()
                gravity = Gravity.TOP
            }
        }
        expTop.addView(expArt)
        expTop.addView(expMeta)
        expTop.addView(expWave)

        // Progress
        val progressWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (14f * dens).roundToInt()
            }
        }
        expProgressTrack = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (5f * dens).roundToInt().coerceAtLeast(4))
            background = GradientDrawable().apply {
                setColor(Color.argb(55, 255, 255, 255))
                cornerRadius = 99f
            }
        }
        expProgressFill = View(context).apply {
            layoutParams = FrameLayout.LayoutParams((0f * dens).roundToInt(), FrameLayout.LayoutParams.MATCH_PARENT)
            background = GradientDrawable().apply {
                setColor(Color.argb(235, 255, 255, 255))
                cornerRadius = 99f
            }
        }
        expProgressTrack.addView(expProgressFill)
        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (6f * dens).roundToInt()
            }
        }
        expTimeStart = TextView(context).apply {
            setTextColor(Color.argb(150, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            text = "0:00"
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        expTimeEnd = TextView(context).apply {
            setTextColor(Color.argb(150, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.END
            text = "-0:00"
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        timeRow.addView(expTimeStart)
        timeRow.addView(expTimeEnd)
        progressWrap.addView(expProgressTrack)
        progressWrap.addView(timeRow)

        // Controls
        val expCtrlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (10f * dens).roundToInt()
            }
        }
        fun makeIslandBtn(sizeDp: Float, bgAlpha: Int = 0, onTap: (View) -> Unit): ImageView {
            return ImageView(context).apply {
                val s = (sizeDp * dens).roundToInt()
                layoutParams = LinearLayout.LayoutParams(s, s).apply {
                    marginStart = (8f * dens).roundToInt()
                    marginEnd = (8f * dens).roundToInt()
                }
                scaleType = ImageView.ScaleType.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(bgAlpha, 255, 255, 255))
                }
                isClickable = true
                isFocusable = false
                setOnClickListener { v ->
                    onHaptic?.invoke("pop")
                    v.animate().cancel()
                    v.scaleX = 0.82f; v.scaleY = 0.82f
                    v.animate().scaleX(1f).scaleY(1f).setDuration(420L).setInterpolator(OvershootInterpolator(2.2f)).start()
                    resetExpandTimer()
                    onTap(v)
                }
            }
        }

        expPrevBtn = makeIslandBtn(44f) { onPrev?.invoke() }
        expPlayBtn = makeIslandBtn(54f) { onPlayToggle?.invoke() }
        expNextBtn = makeIslandBtn(44f) { onNext?.invoke() }
        expAirplayBtn = makeIslandBtn(38f) {
            collapseWithSpring()
            onOpenLibrary?.invoke()
        }

        val ic = (22f * dens).roundToInt()
        expPrevBtn.setImageBitmap(drawMiniSkipBitmap(ic, Color.WHITE, false))
        expNextBtn.setImageBitmap(drawMiniSkipBitmap(ic, Color.WHITE, true))
        expAirplayBtn.setImageBitmap(drawAirPlayBitmap((18f * dens).roundToInt(), Color.argb(210, 255, 255, 255)))
        refreshExpandedControls()

        expCtrlRow.addView(expAirplayBtn)
        expCtrlRow.addView(expPrevBtn)
        expCtrlRow.addView(expPlayBtn)
        expCtrlRow.addView(expNextBtn)
        // spacer for symmetry
        val rightSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((38f * dens).roundToInt(), (38f * dens).roundToInt()).apply {
                marginStart = (8f * dens).roundToInt(); marginEnd = (8f * dens).roundToInt()
            }
        }
        expCtrlRow.addView(rightSpacer)

        expandedBox.addView(expTop)
        expandedBox.addView(progressWrap)
        expandedBox.addView(expCtrlRow)
        addView(expandedBox)

        // ── Expanded info card ───────────────────────────────────────────
        expandedInfoBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            alpha = 0f
            visibility = GONE
            setPadding((20f * dens).roundToInt(), (16f * dens).roundToInt(), (20f * dens).roundToInt(), (16f * dens).roundToInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        infoIcon = ImageView(context).apply {
            val s = (44f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (14f * dens).roundToInt() }
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val infoMeta = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        infoTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        infoSub = TextView(context).apply {
            setTextColor(Color.argb(175, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        infoMeta.addView(infoTitle)
        infoMeta.addView(infoSub)
        infoAction = TextView(context).apply {
            setTextColor(0xFF34C759.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = (10f * dens).roundToInt()
            }
        }
        expandedInfoBox.addView(infoIcon)
        expandedInfoBox.addView(infoMeta)
        expandedInfoBox.addView(infoAction)
        addView(expandedInfoBox)

        addView(innerHighlight)

        // Touch/click/long-press handled in onTouchEvent for drag support.
        setOnLongClickListener { true } // consume; we do our own long-press timing
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Public API (compatible with MainActivity)
    // ─────────────────────────────────────────────────────────────────────────

    fun syncMedia(track: TrackInfo, art: Bitmap?, playing: Boolean) {
        val songId = "${track.contentUri}|${track.title}|${track.artist}"
        val changed = songId != lastSongId || art !== currentArt || playing != playingState
        if (!changed) return
        val songChanged = lastSongId.isNotEmpty() && songId != lastSongId
        val playStarted = !playingState && playing
        val playStopped = playingState && !playing

        lastSongId = songId
        currentTrack = track
        currentArt = art
        playingState = playing

        // A meaningful new media event brings the island back after a swipe-dismiss.
        if (songChanged || playStarted) musicDismissed = false
        if (!playing) {
            // when paused/stopped, keep dismissed state but also don't force-show
        }

        val r = min(255, (Color.red(track.c2) * 1.20f + 60f).roundToInt())
        val g = min(255, (Color.green(track.c2) * 1.20f + 60f).roundToInt())
        val b = min(255, (Color.blue(track.c2) * 1.20f + 60f).roundToInt())
        accentColor = Color.rgb(r, g, b)
        compactWave.barColor = accentColor
        expWave.barColor = accentColor
        compactWave.active = playing
        expWave.active = playing

        val artBmp = art ?: makeTrackSwatch(track, (56f * dens).roundToInt())
        compactArt.setImageBitmap(artBmp)
        expArt.setImageBitmap(artBmp)
        compactTitle.text = track.title
        expTitle.text = track.title
        updateExpandedSubtitle()
        refreshExpandedControls()

        if (songChanged) {
            progressFrac = 0.04f
            updateProgressUi()
        }

        when {
            mode == Mode.EXPANDED_MUSIC -> {
                if (songChanged) {
                    animateTrackSwap()
                    jellyBounce(1.03f, 0.975f)
                } else {
                    jellyBounce(1.015f, 0.992f)
                }
                resetExpandTimer()
            }
            songChanged -> {
                pulse("♪  ${track.title}", accentColor, 1700L, artBmp = artBmp)
            }
            playStarted || playStopped -> {
                settleToRestingMode(animated = true)
                jellyBounce(1.05f, 0.97f)
            }
            else -> settleToRestingMode(animated = true)
        }
        syncProgressAnim()
    }

    fun syncFlashlight(on: Boolean) {
        if (flashOn == on) return
        val wasOn = flashOn
        flashOn = on
        if (on && !wasOn) flashDismissed = false
        if (!on) flashDismissed = false
        updateExpandedSubtitle()
        if (mode == Mode.EXPANDED_MUSIC) {
            jellyBounce(1.02f, 0.985f)
            resetExpandTimer()
        } else if (on) {
            val icon = drawFlashGlyph((20f * dens).roundToInt(), Color.WHITE)
            pulse("المصباح قيد التشغيل", Color.WHITE, 1500L, iconBmp = icon)
        } else {
            val icon = drawFlashGlyph((20f * dens).roundToInt(), Color.argb(165, 255, 255, 255))
            pulse("تم إطفاء المصباح", Color.argb(165, 255, 255, 255), 1200L, iconBmp = icon)
        }
    }

    fun syncDnd(on: Boolean, silent: Boolean = false) {
        if (dndOn == on) return
        val wasOn = dndOn
        dndOn = on
        if (on && !wasOn) dndDismissed = false
        if (!on) dndDismissed = false
        updateExpandedSubtitle()
        if (!silent) {
            if (mode == Mode.EXPANDED_MUSIC || mode == Mode.EXPANDED_INFO) {
                resetExpandTimer()
            } else {
                val icon = StatusBarView.renderMoonBitmap(0xFFA78BFA.toInt(), (16f * dens).roundToInt())
                pulse(if (on) "عدم الإزعاج مفعّل" else "تم إيقاف عدم الإزعاج", 0xFFA78BFA.toInt(), 1600L, iconBmp = icon)
            }
        } else if (mode != Mode.EXPANDED_MUSIC && mode != Mode.EXPANDED_INFO && mode != Mode.PULSE) {
            settleToRestingMode(animated = true)
        }
    }

    fun updateBattery(pct: Int, charging: Boolean) {
        val pluggedIn = !batCharging && charging
        val unplugged = batCharging && !charging
        batPct = pct
        batCharging = charging
        updateExpandedSubtitle()
        if (pluggedIn) {
            chargingDismissed = false
            showChargingPulse(pct)
        } else if (unplugged) {
            chargingDismissed = false
            if (mode == Mode.COMPACT_CHARGING) settleToRestingMode(animated = true)
        } else if (!charging && mode == Mode.COMPACT_CHARGING) {
            settleToRestingMode(animated = true)
        }
    }

    fun pulse(
        text: String,
        dotColor: Int = 0xFF30D158.toInt(),
        ms: Long = 1700L,
        iconBmp: Bitmap? = null,
        artBmp: Bitmap? = null
    ) {
        if (mode == Mode.EXPANDED_MUSIC || mode == Mode.EXPANDED_INFO) {
            resetExpandTimer()
            return
        }
        uiHandler.removeCallbacks(settleRunnable)
        mode = Mode.PULSE
        pulseLabel.text = text
        pulseTrailing.visibility = GONE
        when {
            artBmp != null -> {
                pulseDot.visibility = GONE
                pulseIcon.visibility = VISIBLE
                pulseIcon.setImageBitmap(artBmp)
                pulseIcon.clipToOutline = true
                pulseIcon.outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: android.graphics.Outline) {
                        outline.setOval(0, 0, v.width, v.height)
                    }
                }
            }
            iconBmp != null -> {
                pulseDot.visibility = GONE
                pulseIcon.visibility = VISIBLE
                pulseIcon.setImageBitmap(iconBmp)
                pulseIcon.clipToOutline = false
                pulseIcon.outlineProvider = null
            }
            else -> {
                pulseIcon.visibility = GONE
                pulseDot.visibility = VISIBLE
                (pulseDot.background as? GradientDrawable)?.setColor(dotColor)
            }
        }
        showOnly(pulseRow)
        val targetW = (min(340f, max(190f, 78f + text.length * 6.8f)) * dens).roundToInt()
        val targetH = (40f * dens).roundToInt()
        morphTo(targetW, targetH, 20f * dens, overshoot = 1.28f, duration = 460L)
        jellyBounce(1.07f, 0.94f)
        animateContentIn(pulseRow)
        uiHandler.postDelayed(settleRunnable, ms)
    }

    fun expandInteractive() {
        if (mode == Mode.EXPANDED_MUSIC || mode == Mode.EXPANDED_INFO) {
            resetExpandTimer()
            return
        }
        when {
            playingState || mode == Mode.COMPACT_MUSIC -> {
                musicDismissed = false
                showMusicExpanded()
            }
            flashOn || mode == Mode.COMPACT_FLASH -> {
                flashDismissed = false
                showFlashExpanded()
            }
            dndOn || mode == Mode.COMPACT_DND -> {
                dndDismissed = false
                showDndExpanded()
            }
            batCharging || mode == Mode.COMPACT_CHARGING -> {
                chargingDismissed = false
                showChargingExpanded()
            }
            else -> showMusicExpanded()
        }
    }

    private fun showMusicExpanded() {
        uiHandler.removeCallbacks(settleRunnable)
        mode = Mode.EXPANDED_MUSIC
        updateExpandedSubtitle()
        refreshExpandedControls()
        updateProgressUi()
        showOnly(expandedBox)
        val avail = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val targetW = min((360f * dens).roundToInt(), avail - (20f * dens).roundToInt())
        val targetH = (176f * dens).roundToInt()
        morphTo(targetW, targetH, 42f * dens, overshoot = 1.14f, duration = 520L)
        jellyBounce(1.04f, 0.96f)
        staggerExpandedIn()
        resetExpandTimer()
        post { updateProgressUi() }
        syncProgressAnim()
    }

    private fun showFlashExpanded() {
        uiHandler.removeCallbacks(settleRunnable)
        mode = Mode.EXPANDED_INFO
        infoIcon.setImageBitmap(drawFlashGlyph((42f * dens).roundToInt(), 0xFFFFD60A.toInt()))
        infoTitle.text = "المصباح"
        infoSub.text = if (flashOn) "قيد التشغيل • اضغط الزر للإطفاء" else "مطفأ"
        infoAction.visibility = VISIBLE
        infoAction.text = if (flashOn) "إطفاء" else "تشغيل"
        infoAction.setTextColor(if (flashOn) 0xFFFFD60A.toInt() else Color.WHITE)
        infoAction.setOnClickListener {
            onHaptic?.invoke("pop")
            resetExpandTimer()
            onToggleFlash?.invoke()
        }
        showOnly(expandedInfoBox)
        val avail = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val targetW = min((320f * dens).roundToInt(), avail - (24f * dens).roundToInt())
        morphTo(targetW, (84f * dens).roundToInt(), 36f * dens, overshoot = 1.16f, duration = 480L)
        jellyBounce(1.05f, 0.96f)
        animateContentIn(expandedInfoBox)
        resetExpandTimer()
    }

    private fun showDndExpanded() {
        uiHandler.removeCallbacks(settleRunnable)
        mode = Mode.EXPANDED_INFO
        infoIcon.setImageBitmap(StatusBarView.renderMoonBitmap(0xFFA78BFA.toInt(), (42f * dens).roundToInt()))
        infoTitle.text = "عدم الإزعاج"
        infoSub.text = if (dndOn) "مفعّل • لن تصلك الإشعارات" else "غير مفعّل"
        infoAction.visibility = VISIBLE
        infoAction.text = if (dndOn) "On" else "Off"
        infoAction.setTextColor(0xFFA78BFA.toInt())
        infoAction.setOnClickListener { onHaptic?.invoke("pop"); resetExpandTimer() }
        showOnly(expandedInfoBox)
        val avail = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val targetW = min((320f * dens).roundToInt(), avail - (24f * dens).roundToInt())
        morphTo(targetW, (84f * dens).roundToInt(), 36f * dens, overshoot = 1.16f, duration = 480L)
        jellyBounce(1.05f, 0.96f)
        animateContentIn(expandedInfoBox)
        resetExpandTimer()
    }

    private fun showChargingExpanded() {
        uiHandler.removeCallbacks(settleRunnable)
        mode = Mode.EXPANDED_INFO
        infoIcon.setImageBitmap(drawChargingBoltBitmap((44f * dens).roundToInt(), 0xFF34C759.toInt()))
        infoTitle.text = "الشحن"
        infoSub.text = if (batCharging) "يتم الشحن الآن" else "البطارية"
        infoAction.visibility = VISIBLE
        infoAction.text = "$batPct%"
        infoAction.setTextColor(0xFF34C759.toInt())
        infoAction.setOnClickListener { onHaptic?.invoke("pop"); resetExpandTimer() }
        showOnly(expandedInfoBox)
        val avail = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val targetW = min((300f * dens).roundToInt(), avail - (24f * dens).roundToInt())
        morphTo(targetW, (84f * dens).roundToInt(), 36f * dens, overshoot = 1.16f, duration = 480L)
        jellyBounce(1.05f, 0.96f)
        animateContentIn(expandedInfoBox)
        resetExpandTimer()
    }

    val isExpanded: Boolean
        get() = mode == Mode.EXPANDED_MUSIC || mode == Mode.EXPANDED_INFO

    fun collapseIfExpanded() {
        if (isExpanded) collapseWithSpring()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Extra interactions
    // ─────────────────────────────────────────────────────────────────────────

    fun showCall(name: String, subtitle: String = "iPhone", active: Boolean = false) {
        uiHandler.removeCallbacks(settleRunnable)
        mode = Mode.EXPANDED_INFO
        infoIcon.setImageBitmap(drawCallGlyph((44f * dens).roundToInt(), if (active) 0xFF34C759.toInt() else 0xFF34C759.toInt()))
        infoTitle.text = name
        infoSub.text = subtitle
        infoAction.visibility = VISIBLE
        infoAction.text = if (active) "End" else "Answer"
        infoAction.setTextColor(if (active) 0xFFFF453A.toInt() else 0xFF34C759.toInt())
        showOnly(expandedInfoBox)
        val avail = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val targetW = min((340f * dens).roundToInt(), avail - (24f * dens).roundToInt())
        morphTo(targetW, (84f * dens).roundToInt(), 36f * dens, overshoot = 1.18f, duration = 500L)
        jellyBounce(1.06f, 0.95f)
        animateContentIn(expandedInfoBox)
        resetExpandTimer()
    }

    fun showCharging(pct: Int) {
        showChargingPulse(pct)
    }

    fun showTimer(label: String = "Timer", timeText: String = "0:00") {
        uiHandler.removeCallbacks(settleRunnable)
        mode = Mode.EXPANDED_INFO
        infoIcon.setImageBitmap(drawTimerGlyph((44f * dens).roundToInt(), 0xFFFF9F0A.toInt()))
        infoTitle.text = label
        infoSub.text = "مؤقت"
        infoAction.visibility = VISIBLE
        infoAction.text = timeText
        infoAction.setTextColor(0xFFFF9F0A.toInt())
        infoAction.setOnClickListener { onHaptic?.invoke("pop"); resetExpandTimer() }
        showOnly(expandedInfoBox)
        val avail = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val targetW = min((320f * dens).roundToInt(), avail - (24f * dens).roundToInt())
        morphTo(targetW, (84f * dens).roundToInt(), 36f * dens, overshoot = 1.16f, duration = 480L)
        jellyBounce(1.05f, 0.96f)
        animateContentIn(expandedInfoBox)
        resetExpandTimer()
    }

    fun showRecording(label: String = "Recording", timeText: String = "0:00") {
        uiHandler.removeCallbacks(settleRunnable)
        pulseDismissed = false
        mode = Mode.PULSE
        pulseDot.visibility = VISIBLE
        pulseIcon.visibility = GONE
        pulseTrailing.visibility = VISIBLE
        pulseTrailing.text = timeText
        pulseTrailing.setTextColor(0xFFFF453A.toInt())
        (pulseDot.background as? GradientDrawable)?.setColor(0xFFFF453A.toInt())
        pulseLabel.text = label
        showOnly(pulseRow)
        morphTo((200f * dens).roundToInt(), (38f * dens).roundToInt(), 19f * dens, overshoot = 1.18f, duration = 440L)
        jellyBounce(1.06f, 0.95f)
        animateContentIn(pulseRow)
        uiHandler.postDelayed(settleRunnable, 2600L)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Touch / gesture (bouncy drag)
    // ─────────────────────────────────────────────────────────────────────────

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = ev.rawX
                touchDownY = ev.rawY
                touchDownRawX = ev.rawX
                touchDownRawY = ev.rawY
                dragging = false
                draggingAxis = 0
                longPressFired = false
                dragStartH = layoutParams.height
                dragStartW = layoutParams.width
                uiHandler.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - touchDownRawX
                val dy = ev.rawY - touchDownRawY
                if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    dragging = true
                    uiHandler.removeCallbacks(longPressRunnable)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    draggingAxis = if (abs(dx) > abs(dy) * 1.1f) 2 else 1
                }
                if (dragging) return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                uiHandler.removeCallbacks(longPressRunnable)
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.rawX
                touchDownY = event.rawY
                touchDownRawX = event.rawX
                touchDownRawY = event.rawY
                dragging = false
                draggingAxis = 0
                longPressFired = false
                dragStartH = layoutParams.height
                dragStartW = layoutParams.width
                uiHandler.removeCallbacks(longPressRunnable)
                uiHandler.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - touchDownRawX
                val dy = event.rawY - touchDownRawY
                if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    dragging = true
                    uiHandler.removeCallbacks(longPressRunnable)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    draggingAxis = if (abs(dx) > abs(dy) * 1.1f) 2 else 1
                }
                if (dragging) {
                    if (draggingAxis == 2) applyHorizontalDrag(dx) else applyDragStretch(dy)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                uiHandler.removeCallbacks(longPressRunnable)
                if (longPressFired) {
                    dragging = false
                    draggingAxis = 0
                    return true
                }
                if (dragging) {
                    val dx = event.rawX - touchDownRawX
                    val dy = event.rawY - touchDownRawY
                    if (draggingAxis == 2) finishHorizontalDrag(dx) else finishDrag(dy)
                    dragging = false
                    draggingAxis = 0
                    return true
                }
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                uiHandler.removeCallbacks(longPressRunnable)
                if (dragging) {
                    if (draggingAxis == 2) snapBackHorizontal() else snapBackFromDrag()
                    dragging = false
                    draggingAxis = 0
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        onHaptic?.invoke("pop")
        if (isExpanded) {
            collapseWithSpring()
        } else {
            // Explicit user intent to open the island brings back dismissed live activities.
            if (playingState) musicDismissed = false
            expandInteractive()
        }
        return true
    }

    private fun applyDragStretch(dy: Float) {
        val baseH = dragStartH.toFloat()
        val baseW = dragStartW.toFloat()
        if (isExpanded) {
            val clamped = dy.coerceIn(-220f * dens, 90f * dens)
            val resisted = if (clamped < 0f) {
                -rubberBand(-clamped, 140f * dens)
            } else {
                rubberBand(clamped, 120f * dens) * 0.45f
            }
            val newH = (baseH + resisted).coerceIn((54f * dens), (220f * dens))
            val shrink = (1f - (-resisted / (420f * dens)).coerceIn(-0.08f, 0.18f))
            val newW = (baseW * shrink).coerceIn((140f * dens), ((parent as? View)?.width?.toFloat() ?: (360f * dens)))
            applySizeImmediate(newW.roundToInt(), newH.roundToInt(), lerp(curCornerPx, 28f * dens, 0.08f))
        } else {
            val clamped = dy.coerceIn(-40f * dens, 180f * dens)
            val resisted = if (clamped > 0f) rubberBand(clamped, 160f * dens) else -rubberBand(-clamped, 60f * dens) * 0.3f
            val newH = (baseH + resisted * 0.55f).coerceIn((30f * dens), (120f * dens))
            val widen = (1f + (resisted / (520f * dens)).coerceIn(-0.04f, 0.22f))
            val maxW = ((parent as? View)?.width?.toFloat() ?: (360f * dens)) - 20f * dens
            val newW = (baseW * widen).coerceIn((110f * dens), maxW)
            val newR = lerp(18f * dens, 30f * dens, ((newH - baseH) / (80f * dens)).coerceIn(0f, 1f))
            applySizeImmediate(newW.roundToInt(), newH.roundToInt(), newR)
        }
    }

    private fun applyHorizontalDrag(dx: Float) {
        if (mode == Mode.IDLE) {
            // Small rubber-band nudge on idle (no dismiss target)
            translationX = rubberBand(dx, 42f * dens) * 0.35f
            val s = 1f - (abs(translationX) / (420f * dens)).coerceIn(0f, 0.06f)
            scaleX = s; scaleY = s
            return
        }
        val limit = 120f * dens
        translationX = rubberBand(dx, limit)
        val t = (abs(translationX) / (180f * dens)).coerceIn(0f, 1f)
        val s = 1f - t * 0.10f
        scaleX = s
        scaleY = s
        alpha = 1f - t * 0.35f
    }

    private fun finishDrag(dy: Float) {
        if (isExpanded) {
            if (dy < -(52f * dens)) {
                onHaptic?.invoke("pop")
                collapseWithSpring()
            } else {
                snapBackExpanded()
            }
        } else {
            if (dy > 46f * dens) {
                onHaptic?.invoke("pop")
                expandInteractive()
            } else {
                settleToRestingMode(animated = true)
            }
        }
    }

    private fun finishHorizontalDrag(dx: Float) {
        val threshold = 72f * dens
        if (mode != Mode.IDLE && abs(dx) > threshold) {
            val dir = if (dx < 0f) -1f else 1f
            dismissCurrentActivity(dir)
        } else {
            snapBackHorizontal()
        }
    }

    private fun dismissCurrentActivity(direction: Float) {
        onHaptic?.invoke("pop")
        uiHandler.removeCallbacks(settleRunnable)
        when (mode) {
            Mode.COMPACT_MUSIC, Mode.EXPANDED_MUSIC -> musicDismissed = true
            Mode.COMPACT_FLASH -> flashDismissed = true
            Mode.COMPACT_DND -> dndDismissed = true
            Mode.COMPACT_CHARGING -> chargingDismissed = true
            Mode.PULSE -> pulseDismissed = true
            Mode.EXPANDED_INFO -> { /* generic expanded info */ }
            Mode.IDLE -> {}
        }
        val token = ++dismissToken
        val targetX = direction * (resources.displayMetrics.widthPixels * 0.65f)
        animate().cancel()
        animate()
            .translationX(targetX)
            .alpha(0f)
            .scaleX(0.72f)
            .scaleY(0.72f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction {
                if (token != dismissToken) return@withEndAction
                translationX = 0f
                alpha = 1f
                scaleX = 1f
                scaleY = 1f
                showIdleAfterDismiss()
            }
            .start()
    }

    private fun showIdleAfterDismiss() {
        mode = Mode.IDLE
        showOnly(null)
        val w = (126f * dens).roundToInt()
        val h = (36f * dens).roundToInt()
        layoutParams.width = (96f * dens).roundToInt()
        layoutParams.height = (30f * dens).roundToInt()
        curCornerPx = 15f * dens
        pillBg.cornerRadius = curCornerPx
        requestLayout()
        morphTo(w, h, 18f * dens, overshoot = 1.12f, duration = 420L)
        jellyBounce(0.96f, 1.05f)
    }

    private fun snapBackHorizontal() {
        dismissToken++
        animate().cancel()
        animate()
            .translationX(0f)
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(380L)
            .setInterpolator(OvershootInterpolator(1.6f))
            .start()
    }

    private fun snapBackExpanded() {
        val avail = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        if (mode == Mode.EXPANDED_INFO) {
            val targetW = min((340f * dens).roundToInt(), avail - (24f * dens).roundToInt())
            morphTo(targetW, (84f * dens).roundToInt(), 36f * dens, overshoot = 1.10f, duration = 420L)
        } else {
            val targetW = min((360f * dens).roundToInt(), avail - (20f * dens).roundToInt())
            morphTo(targetW, (176f * dens).roundToInt(), 42f * dens, overshoot = 1.10f, duration = 420L)
        }
        jellyBounce(1.02f, 0.985f)
        resetExpandTimer()
    }

    private fun snapBackFromDrag() {
        if (draggingAxis == 2) { snapBackHorizontal(); return }
        if (isExpanded) snapBackExpanded() else settleToRestingMode(animated = true)
    }

    private fun rubberBand(offset: Float, limit: Float): Float {
        val absOffset = abs(offset)
        val result = limit * absOffset / (limit + absOffset)
        return if (offset < 0f) -result else result
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    // ─────────────────────────────────────────────────────────────────────────
    // Morph / animation engine
    // ─────────────────────────────────────────────────────────────────────────

    private fun applySizeImmediate(w: Int, h: Int, radius: Float) {
        val lp = layoutParams ?: return
        lp.width = max((96f * dens).roundToInt(), w)
        lp.height = max((30f * dens).roundToInt(), h)
        curCornerPx = max(12f * dens, radius)
        pillBg.cornerRadius = curCornerPx
        invalidateOutline()
        requestLayout()
    }

    private fun morphTo(
        wTarget: Int,
        hTarget: Int,
        rTarget: Float,
        overshoot: Float = 1.16f,
        duration: Long = 460L
    ) {
        morphWAnim?.cancel(); morphHAnim?.cancel(); morphRAnim?.cancel()
        val wStart = layoutParams.width
        val hStart = layoutParams.height
        val rStart = curCornerPx
        if (wStart == wTarget && hStart == hTarget && abs(rStart - rTarget) < 0.5f) {
            curCornerPx = rTarget
            pillBg.cornerRadius = curCornerPx
            invalidateOutline()
            return
        }

        fun animateInt(from: Int, to: Int, dur: Long, overs: Float, onVal: (Int) -> Unit): ValueAnimator {
            return ValueAnimator.ofFloat(0f, 1f).apply {
                this.duration = dur
                interpolator = OvershootInterpolator(overs)
                addUpdateListener { a ->
                    val f = a.animatedValue as Float
                    onVal((from + (to - from) * f).roundToInt())
                }
                start()
            }
        }

        morphWAnim = animateInt(wStart, wTarget, duration, overshoot) { v ->
            layoutParams.width = max((96f * dens).roundToInt(), v)
            requestLayout()
        }
        morphHAnim = animateInt(hStart, hTarget, (duration * 1.05f).toLong(), overshoot + 0.06f) { v ->
            layoutParams.height = max((30f * dens).roundToInt(), v)
            requestLayout()
        }
        morphRAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = (duration * 0.92f).toLong()
            interpolator = OvershootInterpolator(0.9f)
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                curCornerPx = max(12f * dens, rStart + (rTarget - rStart) * f)
                pillBg.cornerRadius = curCornerPx
                invalidateOutline()
            }
            start()
        }
    }

    private fun jellyBounce(scaleXPeak: Float, scaleYPeak: Float) {
        jellyAnim?.cancel()
        dismissToken++ // invalidate any pending dismiss end-action
        animate().cancel()
        translationX = 0f
        alpha = 1f
        // quick squash/stretch then spring back
        scaleX = scaleXPeak
        scaleY = scaleYPeak
        animate()
            .translationX(0f)
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(520L)
            .setInterpolator(OvershootInterpolator(2.0f))
            .start()
    }

    private fun animateContentIn(v: View) {
        v.animate().cancel()
        v.alpha = 0f
        v.translationY = 8f * dens
        v.scaleX = 0.96f
        v.scaleY = 0.96f
        v.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(340L)
            .setStartDelay(60L)
            .setInterpolator(DecelerateInterpolator(1.4f))
            .start()
    }

    private fun staggerExpandedIn() {
        // Art
        expArt.animate().cancel()
        expArt.alpha = 0f
        expArt.scaleX = 0.72f
        expArt.scaleY = 0.72f
        expArt.translationX = -6f * dens
        expArt.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f)
            .setDuration(460L).setStartDelay(40L)
            .setInterpolator(OvershootInterpolator(1.7f)).start()

        // Title/sub
        expTitle.animate().cancel()
        expTitle.alpha = 0f; expTitle.translationY = 10f * dens
        expTitle.animate().alpha(1f).translationY(0f)
            .setDuration(340L).setStartDelay(90L)
            .setInterpolator(DecelerateInterpolator(1.5f)).start()
        expSub.animate().cancel()
        expSub.alpha = 0f; expSub.translationY = 10f * dens
        expSub.animate().alpha(1f).translationY(0f)
            .setDuration(340L).setStartDelay(130L)
            .setInterpolator(DecelerateInterpolator(1.5f)).start()

        // Wave
        expWave.animate().cancel()
        expWave.alpha = 0f; expWave.scaleX = 0.7f; expWave.scaleY = 0.7f
        expWave.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(360L).setStartDelay(120L)
            .setInterpolator(OvershootInterpolator(1.8f)).start()

        // Progress
        expProgressTrack.animate().cancel()
        expProgressTrack.alpha = 0f; expProgressTrack.translationY = 8f * dens
        expProgressTrack.animate().alpha(1f).translationY(0f)
            .setDuration(320L).setStartDelay(150L)
            .setInterpolator(DecelerateInterpolator(1.4f)).start()
        expTimeStart.animate().cancel(); expTimeEnd.animate().cancel()
        expTimeStart.alpha = 0f; expTimeEnd.alpha = 0f
        expTimeStart.animate().alpha(1f).setDuration(260L).setStartDelay(180L).start()
        expTimeEnd.animate().alpha(1f).setDuration(260L).setStartDelay(180L).start()

        // Controls
        val ctrls = listOf(expAirplayBtn, expPrevBtn, expPlayBtn, expNextBtn)
        ctrls.forEachIndexed { i, v ->
            v.animate().cancel()
            v.alpha = 0f
            v.translationY = 16f * dens
            v.scaleX = 0.85f; v.scaleY = 0.85f
            v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(420L)
                .setStartDelay(170L + i * 35L)
                .setInterpolator(OvershootInterpolator(1.8f))
                .start()
        }
    }

    private fun animateTrackSwap() {
        expArt.animate().cancel()
        expArt.scaleX = 0.82f; expArt.scaleY = 0.82f; expArt.alpha = 0.65f
        expArt.animate().scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(520L).setInterpolator(OvershootInterpolator(1.9f)).start()
        expTitle.animate().cancel()
        expTitle.alpha = 0f; expTitle.translationX = 10f * dens
        expTitle.animate().alpha(1f).translationX(0f)
            .setDuration(320L).setInterpolator(DecelerateInterpolator(1.4f)).start()
        expSub.animate().cancel()
        expSub.alpha = 0f; expSub.translationX = 10f * dens
        expSub.animate().alpha(1f).translationX(0f)
            .setDuration(320L).setStartDelay(40L).setInterpolator(DecelerateInterpolator(1.4f)).start()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // State settling / content switching
    // ─────────────────────────────────────────────────────────────────────────

    private fun collapseWithSpring() {
        uiHandler.removeCallbacks(settleRunnable)
        settleToRestingMode(animated = true)
        jellyBounce(0.96f, 1.04f)
    }

    private fun resetExpandTimer() {
        uiHandler.removeCallbacks(settleRunnable)
        uiHandler.postDelayed(settleRunnable, 5200L)
    }

    private fun settleToRestingMode(animated: Boolean = true) {
        uiHandler.removeCallbacks(settleRunnable)
        when {
            playingState && !musicDismissed -> showCompactMusic(animated)
            flashOn && !flashDismissed -> showCompactFlash(animated)
            dndOn && !dndDismissed -> showCompactDnd(animated)
            batCharging && !chargingDismissed -> showCompactCharging(animated)
            else -> showIdle(animated)
        }
        syncProgressAnim()
    }

    private fun showIdle(animated: Boolean) {
        mode = Mode.IDLE
        showOnly(null)
        val w = (126f * dens).roundToInt()
        val h = (36f * dens).roundToInt()
        morphTo(w, h, 18f * dens, overshoot = 0.85f, duration = 420L)
        if (animated) jellyBounce(0.985f, 1.015f) else {
            dismissToken++
            animate().cancel()
            translationX = 0f; alpha = 1f; scaleX = 1f; scaleY = 1f
        }
    }

    private fun showCompactMusic(animated: Boolean) {
        mode = Mode.COMPACT_MUSIC
        compactTitle.text = currentTrack.title
        compactWave.active = playingState
        showOnly(compactRow)
        val avail = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val w = min((248f * dens).roundToInt(), avail - (64f * dens).roundToInt())
        morphTo(w, (38f * dens).roundToInt(), 19f * dens, overshoot = 1.10f, duration = 440L)
        if (animated) {
            jellyBounce(1.04f, 0.97f)
            animateContentIn(compactRow)
        }
    }

    private fun showCompactFlash(animated: Boolean) {
        mode = Mode.COMPACT_FLASH
        pulseIcon.visibility = VISIBLE
        pulseDot.visibility = GONE
        pulseTrailing.visibility = GONE
        pulseIcon.clipToOutline = false
        pulseIcon.outlineProvider = null
        pulseIcon.setImageBitmap(drawFlashGlyph((18f * dens).roundToInt(), Color.WHITE))
        pulseLabel.text = "المصباح"
        showOnly(pulseRow)
        morphTo((160f * dens).roundToInt(), (38f * dens).roundToInt(), 19f * dens, overshoot = 1.10f, duration = 420L)
        if (animated) { jellyBounce(1.04f, 0.97f); animateContentIn(pulseRow) }
    }

    private fun showCompactDnd(animated: Boolean) {
        mode = Mode.COMPACT_DND
        pulseIcon.visibility = VISIBLE
        pulseDot.visibility = GONE
        pulseTrailing.visibility = GONE
        pulseIcon.clipToOutline = false
        pulseIcon.outlineProvider = null
        pulseIcon.setImageBitmap(StatusBarView.renderMoonBitmap(0xFFA78BFA.toInt(), (16f * dens).roundToInt()))
        pulseLabel.text = "عدم الإزعاج"
        showOnly(pulseRow)
        morphTo((172f * dens).roundToInt(), (38f * dens).roundToInt(), 19f * dens, overshoot = 1.10f, duration = 420L)
        if (animated) { jellyBounce(1.04f, 0.97f); animateContentIn(pulseRow) }
    }

    private fun showCompactCharging(animated: Boolean) {
        mode = Mode.COMPACT_CHARGING
        chargingCompactIcon.setImageBitmap(drawChargingBoltBitmap((18f * dens).roundToInt(), 0xFF34C759.toInt()))
        chargingCompactPct.text = "$batPct%"
        showOnly(chargingCompactRow)
        morphTo((168f * dens).roundToInt(), (38f * dens).roundToInt(), 19f * dens, overshoot = 1.10f, duration = 420L)
        if (animated) { jellyBounce(1.05f, 0.96f); animateContentIn(chargingCompactRow) }
    }

    private fun showChargingPulse(pct: Int) {
        uiHandler.removeCallbacks(settleRunnable)
        mode = Mode.COMPACT_CHARGING
        chargingCompactIcon.setImageBitmap(drawChargingBoltBitmap((18f * dens).roundToInt(), 0xFF34C759.toInt()))
        chargingCompactPct.text = "$pct%"
        showOnly(chargingCompactRow)
        morphTo((176f * dens).roundToInt(), (40f * dens).roundToInt(), 20f * dens, overshoot = 1.24f, duration = 480L)
        jellyBounce(1.08f, 0.93f)
        animateContentIn(chargingCompactRow)
        uiHandler.postDelayed(settleRunnable, 2200L)
    }

    private fun showOnly(target: View?) {
        val all = arrayOf(pulseRow, compactRow, chargingCompactRow, expandedBox, expandedInfoBox)
        for (v in all) {
            if (v === target) {
                if (v.visibility != VISIBLE) {
                    v.alpha = 0f
                    v.visibility = VISIBLE
                }
                v.animate().cancel()
                v.translationY = 0f
                v.scaleX = 1f
                v.scaleY = 1f
                v.animate().alpha(1f).setDuration(260L).setStartDelay(40L).setInterpolator(DecelerateInterpolator(1.2f)).start()
            } else if (v.visibility == VISIBLE) {
                v.animate().cancel()
                v.animate().alpha(0f).setDuration(160L).withEndAction {
                    if (v !== currentVisibleTarget()) {
                        v.visibility = GONE
                        v.translationY = 0f
                        v.scaleX = 1f
                        v.scaleY = 1f
                    }
                }.start()
            } else {
                v.alpha = 0f
                v.translationY = 0f
                v.scaleX = 1f
                v.scaleY = 1f
            }
        }
    }

    private fun currentVisibleTarget(): View? = when (mode) {
        Mode.PULSE, Mode.COMPACT_FLASH, Mode.COMPACT_DND -> pulseRow
        Mode.COMPACT_MUSIC -> compactRow
        Mode.COMPACT_CHARGING -> chargingCompactRow
        Mode.EXPANDED_MUSIC -> expandedBox
        Mode.EXPANDED_INFO -> expandedInfoBox
        Mode.IDLE -> null
    }

    private fun updateExpandedSubtitle() {
        val parts = ArrayList<String>(4)
        parts.add(currentTrack.artist)
        if (flashOn) parts.add("المصباح")
        if (dndOn) parts.add("عدم الإزعاج")
        if (batCharging) parts.add("شحن $batPct%")
        expSub.text = parts.joinToString(" • ")
    }

    private fun refreshExpandedControls() {
        val playSz = (26f * dens).roundToInt()
        expPlayBtn.setImageBitmap(drawMiniPlayPauseBitmap(playSz, Color.WHITE, playingState))
        expPrevBtn.setImageBitmap(drawMiniSkipBitmap((22f * dens).roundToInt(), Color.WHITE, false))
        expNextBtn.setImageBitmap(drawMiniSkipBitmap((22f * dens).roundToInt(), Color.WHITE, true))
    }

    private fun updateProgressUi() {
        val track = expProgressTrack
        val w = (track.width.takeIf { it > 0 } ?: ((layoutParams.width.takeIf { it > 0 } ?: (340f * dens).roundToInt()) - (36f * dens).roundToInt()))
        val fillW = (w * progressFrac.coerceIn(0f, 1f)).roundToInt().coerceAtLeast((6f * dens).roundToInt())
        val lp = expProgressFill.layoutParams
        if (lp.width != fillW) {
            lp.width = fillW
            expProgressFill.layoutParams = lp
        }
        val totalSec = 210
        val elapsed = (totalSec * progressFrac).roundToInt().coerceIn(0, totalSec)
        val remain = (totalSec - elapsed).coerceAtLeast(0)
        expTimeStart.text = formatTime(elapsed)
        expTimeEnd.text = "-${formatTime(remain)}"
    }

    private fun formatTime(sec: Int): String {
        val m = sec / 60
        val s = sec % 60
        return "%d:%02d".format(m, s)
    }

    private fun syncProgressAnim() {
        progressAnim?.cancel()
        progressAnim = null
        if (playingState && mode == Mode.EXPANDED_MUSIC) {
            progressAnim = ValueAnimator.ofFloat(progressFrac, 1f).apply {
                duration = ((1f - progressFrac.coerceIn(0f, 0.99f)) * 180000L).toLong().coerceAtLeast(4000L)
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { a ->
                    progressFrac = a.animatedValue as Float
                    updateProgressUi()
                }
                start()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (mode == Mode.EXPANDED_MUSIC) updateProgressUi()
    }

    override fun onDetachedFromWindow() {
        uiHandler.removeCallbacks(settleRunnable)
        uiHandler.removeCallbacks(longPressRunnable)
        morphWAnim?.cancel(); morphHAnim?.cancel(); morphRAnim?.cancel(); jellyAnim?.cancel()
        progressAnim?.cancel()
        super.onDetachedFromWindow()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Drawing helpers
    // ─────────────────────────────────────────────────────────────────────────

    private fun makeTrackSwatch(track: TrackInfo, sz: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, sz.toFloat(), sz.toFloat(),
                intArrayOf(track.c1, track.c2, track.c3),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRoundRect(0f, 0f, sz.toFloat(), sz.toFloat(), sz * 0.18f, sz * 0.18f, p)
        val note = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 255, 255, 255) }
        c.drawCircle(sz * 0.38f, sz * 0.66f, sz * 0.12f, note)
        c.drawCircle(sz * 0.68f, sz * 0.60f, sz * 0.12f, note)
        note.strokeWidth = sz * 0.07f; note.style = Paint.Style.STROKE; note.strokeCap = Paint.Cap.ROUND
        c.drawLine(sz * 0.50f, sz * 0.66f, sz * 0.50f, sz * 0.28f, note)
        c.drawLine(sz * 0.80f, sz * 0.60f, sz * 0.80f, sz * 0.22f, note)
        c.drawLine(sz * 0.50f, sz * 0.28f, sz * 0.80f, sz * 0.22f, note)
        return bmp
    }

    private fun drawFlashGlyph(sz: Int, col: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = sz * 0.5f
        val cy = sz * 0.5f
        val s = sz / 22f
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = col
            style = Paint.Style.FILL
        }
        val path = Path().apply {
            moveTo(cx + 1.2f * s, cy - 8.5f * s)
            lineTo(cx - 4.8f * s, cy + 0.8f * s)
            lineTo(cx - 0.6f * s, cy + 0.8f * s)
            lineTo(cx - 2.2f * s, cy + 8.5f * s)
            lineTo(cx + 4.8f * s, cy - 1.8f * s)
            lineTo(cx + 0.4f * s, cy - 1.8f * s)
            close()
        }
        c.drawPath(path, p)
        return bmp
    }

    private fun drawChargingBoltBitmap(sz: Int, col: Int): Bitmap = drawFlashGlyph(sz, col)

    private fun drawAirPlayBitmap(sz: Int, col: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = col
            style = Paint.Style.STROKE
            strokeWidth = sz * 0.09f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val rect = RectF(sz * 0.14f, sz * 0.18f, sz * 0.86f, sz * 0.68f)
        c.drawRoundRect(rect, sz * 0.12f, sz * 0.12f, p)
        p.style = Paint.Style.FILL
        val tri = Path().apply {
            moveTo(sz * 0.50f, sz * 0.54f)
            lineTo(sz * 0.78f, sz * 0.88f)
            lineTo(sz * 0.22f, sz * 0.88f)
            close()
        }
        c.drawPath(tri, p)
        return bmp
    }

    private fun drawTimerGlyph(sz: Int, col: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; style = Paint.Style.STROKE; strokeWidth = sz * 0.09f; strokeCap = Paint.Cap.ROUND }
        val cx = sz * 0.5f; val cy = sz * 0.54f; val r = sz * 0.34f
        c.drawCircle(cx, cy, r, p)
        c.drawLine(cx, cy, cx, cy - r * 0.55f, p)
        c.drawLine(cx, cy, cx + r * 0.42f, cy, p)
        p.style = Paint.Style.FILL
        c.drawCircle(cx, cy, sz * 0.045f, p)
        p.style = Paint.Style.STROKE
        c.drawLine(cx - sz * 0.12f, sz * 0.10f, cx + sz * 0.12f, sz * 0.10f, p)
        c.drawLine(cx, sz * 0.10f, cx, sz * 0.18f, p)
        return bmp
    }

    private fun drawCallGlyph(sz: Int, col: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; style = Paint.Style.FILL }
        val cx = sz * 0.5f; val cy = sz * 0.5f; val r = sz * 0.48f
        c.drawCircle(cx, cy, r, p)
        p.color = Color.WHITE
        // simple phone handset
        val path = Path().apply {
            moveTo(cx - r * 0.42f, cy - r * 0.18f)
            cubicTo(cx - r * 0.55f, cy - r * 0.05f, cx - r * 0.55f, cy + r * 0.20f, cx - r * 0.32f, cy + r * 0.34f)
            lineTo(cx - r * 0.18f, cy + r * 0.22f)
            cubicTo(cx - r * 0.05f, cy + r * 0.34f, cx + r * 0.10f, cy + r * 0.42f, cx + r * 0.24f, cy + r * 0.30f)
            lineTo(cx + r * 0.36f, cy + r * 0.40f)
            cubicTo(cx + r * 0.52f, cy + r * 0.30f, cx + r * 0.58f, cy + r * 0.10f, cx + r * 0.46f, cy - r * 0.08f)
            lineTo(cx + r * 0.30f, cy + r * 0.02f)
            cubicTo(cx + r * 0.20f, cy - r * 0.10f, cx + r * 0.10f, cy - r * 0.22f, cx + r * 0.16f, cy - r * 0.34f)
            lineTo(cx + r * 0.02f, cy - r * 0.44f)
            cubicTo(cx - r * 0.10f, cy - r * 0.56f, cx - r * 0.30f, cy - r * 0.42f, cx - r * 0.42f, cy - r * 0.18f)
            close()
        }
        c.drawPath(path, p)
        return bmp
    }

    private fun drawMiniPlayPauseBitmap(sz: Int, col: Int, playing: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }
        if (playing) {
            val barW = sz * 0.16f
            val gap = sz * 0.14f
            val left = sz * 0.5f - gap * 0.5f - barW
            val top = sz * 0.16f
            val bot = sz * 0.84f
            val r = sz * 0.05f
            c.drawRoundRect(left, top, left + barW, bot, r, r, p)
            c.drawRoundRect(left + barW + gap, top, left + barW + gap + barW, bot, r, r, p)
        } else {
            val path = Path().apply {
                moveTo(sz * 0.30f, sz * 0.18f)
                lineTo(sz * 0.80f, sz * 0.50f)
                lineTo(sz * 0.30f, sz * 0.82f)
                close()
            }
            c.drawPath(path, p)
        }
        return bmp
    }

    private fun drawMiniSkipBitmap(sz: Int, col: Int, forward: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (!forward) c.scale(-1f, 1f, sz * 0.5f, sz * 0.5f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }
        fun tri(x0: Float, x1: Float) {
            val path = Path().apply {
                moveTo(sz * x0, sz * 0.22f)
                lineTo(sz * x1, sz * 0.50f)
                lineTo(sz * x0, sz * 0.78f)
                close()
            }
            c.drawPath(path, p)
        }
        tri(0.12f, 0.46f)
        tri(0.44f, 0.78f)
        val barW = sz * 0.10f
        c.drawRoundRect(sz * 0.80f, sz * 0.22f, sz * 0.80f + barW, sz * 0.78f, sz * 0.03f, sz * 0.03f, p)
        return bmp
    }
}

class StatusBarView(context: Context) : FrameLayout(context) {
    private val dens = resources.displayMetrics.density
    private val netText: TextView
    private val dndIcon: ImageView
    private val sigBars: View
    private val wifiIcon: View
    private val batPct: TextView
    private val batFill: View
    private val batShell: FrameLayout
    private val batTip: View
    private val leftCluster: LinearLayout
    private val rightCluster: LinearLayout
    private val ccGrabberPill: View
    private val notifGrabberPill: View

    private var uiInk = Color.WHITE
    private var batteryLevel = 92
    private var isCharging = false
    private var netLabel = "5G"
    private var isWifi = true
    private var isOffline = false

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
        setPadding((22f * dens).roundToInt(), 0, (22f * dens).roundToInt(), 0)

        val left = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        netText = TextView(context).apply {
            text = "5G"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(uiInk)
        }
        dndIcon = ImageView(context).apply {
            visibility = GONE
            val s = (13f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginStart = (6f * dens).roundToInt() }
            setImageBitmap(renderMoonBitmap(Color.WHITE, (13f * dens).roundToInt()))
        }
        left.addView(netText)
        left.addView(dndIcon)
        leftCluster = left

        ccGrabberPill = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((28f * dens).roundToInt(), (2.8f * dens).roundToInt()).apply {
                topMargin = (3.5f * dens).roundToInt()
                gravity = Gravity.CENTER_HORIZONTAL
            }
            background = GradientDrawable().apply {
                setColor(Color.argb(122, 255, 255, 255))
                cornerRadius = 999f
            }
        }
        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL)
            addView(left)
            addView(ccGrabberPill)
        }
        addView(leftCol)

        val right = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }

        sigBars = object : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                val bw = 2.6f * dens
                val gap = 1.8f * dens
                val heights = floatArrayOf(0.38f, 0.56f, 0.78f, 1.0f)
                for (i in 0 until 4) {
                    val x = i * (bw + gap)
                    val bh = height * heights[i]
                    p.color = uiInk
                    p.alpha = if (isOffline || i == 3) 96 else 255
                    canvas.drawRoundRect(x, height - bh, x + bw, height.toFloat(), 1.3f * dens, 1.3f * dens, p)
                }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams((16f * dens).roundToInt(), (11f * dens).roundToInt()).apply {
                marginEnd = (5f * dens).roundToInt()
            }
        }

        wifiIcon = object : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
            }
            override fun onDraw(canvas: Canvas) {
                if (!isWifi || isOffline) return
                p.color = uiInk
                p.strokeWidth = 1.6f * dens
                val cx = width * 0.5f
                val cy = height * 0.85f
                for (r in floatArrayOf(3.5f * dens, 6.2f * dens, 8.8f * dens)) {
                    canvas.drawArc(cx - r, cy - r, cx + r, cy + r, -135f, 90f, false, p)
                }
                p.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy, 1.3f * dens, p)
                p.style = Paint.Style.STROKE
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams((16f * dens).roundToInt(), (12f * dens).roundToInt()).apply {
                marginEnd = (5f * dens).roundToInt()
            }
        }

        batPct = TextView(context).apply {
            text = "92%"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(uiInk)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (4f * dens).roundToInt()
            }
        }

        batShell = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams((22f * dens).roundToInt(), (11.5f * dens).roundToInt())
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = 3.5f * dens
                setStroke((1.3f * dens).roundToInt(), Color.argb(140, 255, 255, 255))
            }
            val pad = (2f * dens).roundToInt()
            setPadding(pad, pad, pad, pad)
        }
        batFill = View(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 1.6f * dens
            }
            pivotX = 0f
        }
        batShell.addView(batFill)

        batTip = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((2f * dens).roundToInt(), (4.5f * dens).roundToInt()).apply {
                marginStart = (1.5f * dens).roundToInt()
            }
            background = GradientDrawable().apply {
                setColor(Color.argb(140, 255, 255, 255))
                cornerRadius = 1f * dens
            }
        }

        right.addView(sigBars)
        right.addView(wifiIcon)
        right.addView(batPct)
        right.addView(batShell)
        right.addView(batTip)
        rightCluster = right

        notifGrabberPill = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((32f * dens).roundToInt(), (2.8f * dens).roundToInt()).apply {
                topMargin = (3.5f * dens).roundToInt()
                gravity = Gravity.CENTER_HORIZONTAL
            }
            background = GradientDrawable().apply {
                setColor(Color.argb(122, 255, 255, 255))
                cornerRadius = 999f
            }
        }
        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL)
            addView(right)
            addView(notifGrabberPill)
        }
        addView(rightCol)
    }

    fun setOnControlCenterTrigger(onTrigger: () -> Unit) {
        (leftCluster.parent as? View)?.setOnClickListener { onTrigger() }
    }

    fun setOnNotificationShadeTrigger(onTrigger: () -> Unit) {
        (rightCluster.parent as? View)?.setOnClickListener { onTrigger() }
    }

    fun applyTheme(ink: Int, dndOn: Boolean) {
        uiInk = ink
        netText.setTextColor(ink)
        batPct.setTextColor(ink)
        dndIcon.visibility = if (dndOn) VISIBLE else GONE
        dndIcon.setColorFilter(ink)
        val pillColor = Color.argb(122, Color.red(ink), Color.green(ink), Color.blue(ink))
        (ccGrabberPill.background as? GradientDrawable)?.setColor(pillColor)
        (notifGrabberPill.background as? GradientDrawable)?.setColor(pillColor)
        (batShell.background as? GradientDrawable)?.setStroke(
            (1.3f * dens).roundToInt(),
            Color.argb(140, Color.red(ink), Color.green(ink), Color.blue(ink))
        )
        (batTip.background as? GradientDrawable)?.setColor(Color.argb(140, Color.red(ink), Color.green(ink), Color.blue(ink)))
        updateBattery(batteryLevel, isCharging)
        sigBars.invalidate()
        wifiIcon.invalidate()
        WallpaperInk.applyTextTree(this)
    }

    fun updateNetwork(label: String, wifi: Boolean, offline: Boolean) {
        netLabel = label
        isWifi = wifi
        isOffline = offline
        netText.text = label
        wifiIcon.visibility = if (wifi && !offline) VISIBLE else GONE
        sigBars.invalidate()
        wifiIcon.invalidate()
    }

    fun updateBattery(levelPct: Int, charging: Boolean) {
        batteryLevel = levelPct.coerceIn(1, 100)
        isCharging = charging
        batPct.text = "$batteryLevel%"
        batFill.scaleX = batteryLevel / 100f
        val fillCol = when {
            charging -> 0xFF30D158.toInt()
            batteryLevel <= 20 -> 0xFFFF453A.toInt()
            else -> uiInk
        }
        (batFill.background as? GradientDrawable)?.setColor(fillCol)
    }

    companion object {
        fun renderMoonBitmap(color: Int, sizePx: Int): Bitmap {
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            val path = Path().apply {
                val r = sizePx * 0.42f
                val cx = sizePx * 0.5f
                val cy = sizePx * 0.5f
                addCircle(cx, cy, r, Path.Direction.CW)
                val cut = Path().apply { addCircle(cx + r * 0.45f, cy - r * 0.35f, r * 0.78f, Path.Direction.CW) }
                op(cut, Path.Op.DIFFERENCE)
            }
            c.drawPath(path, p)
            return bmp
        }
    }
}

@SuppressLint("ClickableViewAccessibility")
class ShortcutCircleButton(
    context: Context,
    private val kind: String,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val onTapAction: () -> Unit,
    private val onHoldAction: () -> Unit,
    private val onHaptic: (String) -> Unit
) : View(context) {
    private val dens = resources.displayMetrics.density
    // Fixed non-editable crystal refraction optics: high clarity + light frosted bokeh + crisp white inner rim (zero black undercut)
    private val crystalGlassTintDark = Color.argb(18, 255, 255, 255)
    private val crystalGlassTintLight = Color.argb(26, 228, 236, 248)
    private val glassHelper = LiquidGlassCardHelper(
        backdrop = backdrop,
        perf = perf,
        radiusDp = 26f,
        bezelDp = 11.5f,
        thickDp = 17.5f,
        ior = 1.52f,
        shadowInt = 0f,
        innerShadow = 0f,
        useBlurredBackdrop = false,
        crystalGlassMode = true,
        clockInnerOp = ShortcutInnerLight.OPACITY,
        clockInnerThick = ShortcutInnerLight.THICKNESS,
        clockInnerAngleDeg = ShortcutInnerLight.ANGLE,
        clockInnerFade = ShortcutInnerLight.FADE,
        clockInnerColor = Color.WHITE,
        crystalBlur = 0.22f
    )
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.85f * dens
    }

    private val activeDiscPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val activeRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * dens
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (kind == "flash" && w > 0 && h > 0) {
            activeDiscPaint.shader = RadialGradient(
                w * 0.36f, h * 0.28f, min(w, h) * 0.76f,
                intArrayOf(Color.WHITE, 0xFFFFF7E1.toInt(), 0xFFFFDE91.toInt()),
                floatArrayOf(0f, 0.68f, 1f), Shader.TileMode.CLAMP
            )
        }
    }

    var uiInk = Color.WHITE
    var glassBg = Color.argb(10, 255, 255, 255)
    private var activeFrac = 0f
    private var activeAnim: ValueAnimator? = null
    var isActive = false
        set(value) {
            if (field == value) return
            field = value
            activeAnim?.cancel()
            val target = if (value) 1f else 0f
            activeAnim = ValueAnimator.ofFloat(activeFrac, target).apply {
                duration = 320L
                interpolator = android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)
                addUpdateListener { a ->
                    activeFrac = a.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

    private val handler = Handler(Looper.getMainLooper())
    private var downTs = 0L
    private var holdFired = false
    private val holdRunnable = Runnable {
        if (!holdFired) {
            holdFired = true
            onHaptic("heavy")
            pop()
            onHoldAction()
        }
    }

    init {
        setWillNotDraw(false)
        setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downTs = SystemClock.uptimeMillis()
                    holdFired = false
                    animate().cancel()
                    animate().scaleX(0.90f).scaleY(0.90f).setDuration(110L).start()
                    handler.postDelayed(holdRunnable, 360L)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(holdRunnable)
                    val held = SystemClock.uptimeMillis() - downTs
                    if (!holdFired && held < 360L) {
                        onHaptic("pop")
                        pop()
                        onTapAction()
                    } else {
                        animate().scaleX(1f).scaleY(1f).setDuration(260L).setInterpolator(OvershootInterpolator(1.5f)).start()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(holdRunnable)
                    animate().scaleX(1f).scaleY(1f).setDuration(220L).start()
                    true
                }
                else -> false
            }
        }
    }

    private fun pop() {
        animate().cancel()
        scaleX = 0.88f
        scaleY = 0.88f
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(420L)
            .setInterpolator(OvershootInterpolator(1.85f))
            .start()
    }

    private fun lerpArgb(c0: Int, c1: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (Color.alpha(c0) + (Color.alpha(c1) - Color.alpha(c0)) * f).roundToInt().coerceIn(0, 255)
        val r = (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * f).roundToInt().coerceIn(0, 255)
        val g = (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * f).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * f).roundToInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    override fun onDraw(canvas: Canvas) {
        val parentV = parent as? View
        val ox = (parentV?.x ?: 0f) + x
        val oy = (parentV?.y ?: 0f) + y
        val halo = WallpaperInk.shadowColor
        val haloRadius = if (halo == Color.TRANSPARENT) 0f else 1.6f * dens
        strokePaint.setShadowLayer(haloRadius, 0f, 0f, halo)
        iconPaint.setShadowLayer(haloRadius, 0f, 0f, halo)
        val tint = if (uiInk == Color.WHITE) crystalGlassTintDark else crystalGlassTintLight
        glassHelper.draw(this, canvas, tint, ox, oy)

        val cx = width * 0.5f
        val cy = height * 0.5f

        if (kind == "flash") {
            val t = activeFrac.coerceIn(0f, 1f)
            val iconCol = lerpArgb(uiInk, 0xFF29251F.toInt(), t)
            val iconScale = 1f + 0.04f * t
            // Clear selected state: warm crystal disc, dark torch silhouette and three amber rays.
            val discRadius = min(width, height) * 0.44f
            activeDiscPaint.alpha = (242f * t).roundToInt()
            canvas.drawCircle(cx, cy, discRadius, activeDiscPaint)
            activeRimPaint.color = Color.argb((172f * t).roundToInt(), 255, 215, 121)
            canvas.drawCircle(cx, cy, discRadius, activeRimPaint)
            strokePaint.setShadowLayer(haloRadius * (1f - t), 0f, 0f, halo)
            iconPaint.setShadowLayer(haloRadius * (1f - t), 0f, 0f, halo)

            canvas.save()
            canvas.scale(iconScale, iconScale, cx, cy)
            val s = dens
            val path = Path().apply {
                moveTo(cx - 4.2f * s, cy - 8f * s)
                lineTo(cx + 4.2f * s, cy - 8f * s)
                lineTo(cx + 4.2f * s, cy - 4.8f * s)
                lineTo(cx + 2.2f * s, cy - 2.3f * s)
                lineTo(cx + 2.2f * s, cy + 7.2f * s)
                arcTo(cx - 2.2f * s, cy + 5.6f * s, cx + 2.2f * s, cy + 9f * s, 0f, 180f, false)
                lineTo(cx - 2.2f * s, cy - 2.3f * s)
                lineTo(cx - 4.2f * s, cy - 4.8f * s)
                close()
            }
            if (t > 0.001f) {
                iconPaint.color = Color.argb((255f * t).roundToInt(), 41, 37, 31)
                canvas.drawPath(path, iconPaint)
                glowPaint.color = Color.argb((255f * t).roundToInt(), 180, 112, 0)
                glowPaint.strokeWidth = 1.7f * s
                val rayLift = (1f - t) * 1.5f * s
                canvas.drawLine(cx, cy - 11.5f * s - rayLift, cx, cy - 15f * s - rayLift, glowPaint)
                canvas.drawLine(cx - 7f * s, cy - 10.4f * s, cx - 9.5f * s, cy - 12.8f * s, glowPaint)
                canvas.drawLine(cx + 7f * s, cy - 10.4f * s, cx + 9.5f * s, cy - 12.8f * s, glowPaint)
            }
            strokePaint.color = iconCol
            canvas.drawPath(path, strokePaint)
            canvas.drawLine(cx - 4.2f * s, cy - 4.8f * s, cx + 4.2f * s, cy - 4.8f * s, strokePaint)

            // Warm lens detail and a visible amber power switch in the selected dark body.
            if (t > 0.001f) {
                glowPaint.color = Color.argb((255f * t).roundToInt(), 255, 222, 143)
                glowPaint.strokeWidth = 1.35f * s
                canvas.drawLine(cx - 2.6f * s, cy - 6.7f * s, cx + 2.6f * s, cy - 6.7f * s, glowPaint)
            }
            iconPaint.color = lerpArgb(iconCol, 0xFFFFCB52.toInt(), t)
            canvas.drawCircle(cx, cy + 1.6f * s, 1.35f * s, iconPaint)
            canvas.restore()
        } else {
            strokePaint.color = uiInk
            iconPaint.color = uiInk
            // Exact iOS Camera body + lens circle + viewfinder bump
            val s = dens
            val body = RectF(cx - 8.5f * s, cy - 5.2f * s, cx + 8.5f * s, cy + 6.8f * s)
            canvas.drawRoundRect(body, 2.5f * s, 2.5f * s, strokePaint)
            val bump = Path().apply {
                moveTo(cx - 4.4f * s, cy - 5.2f * s)
                lineTo(cx - 2.6f * s, cy - 7.8f * s)
                lineTo(cx + 2.6f * s, cy - 7.8f * s)
                lineTo(cx + 4.4f * s, cy - 5.2f * s)
            }
            canvas.drawPath(bump, strokePaint)
            canvas.drawCircle(cx, cy + 0.8f * s, 3.3f * s, strokePaint)
        }
    }
}

class DndPillView(
    context: Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor
) : FrameLayout(context) {
    private val dens = resources.displayMetrics.density
    private val glassHelper = LiquidGlassCardHelper(backdrop, perf, 17f, 16f, 14f, 1.48f, 0.24f)
    private val moon: ImageView
    private val text: TextView
    var glassBg = Color.argb(10, 255, 255, 255)
    var uiInk = Color.WHITE

    init {
        setWillNotDraw(false)
        layoutDirection = LAYOUT_DIRECTION_LTR
        setPadding((14f * dens).roundToInt(), 0, (14f * dens).roundToInt(), 0)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
        }
        moon = ImageView(context).apply {
            val s = (13f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (7f * dens).roundToInt() }
            setImageBitmap(StatusBarView.renderMoonBitmap(Color.WHITE, s))
        }
        text = TextView(context).apply {
            text = "عدم الإزعاج"
            setTextColor(uiInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        row.addView(moon)
        row.addView(text)
        addView(row)
    }

    fun applyTheme(ink: Int, gBg: Int) {
        uiInk = ink
        glassBg = gBg
        text.setTextColor(ink)
        moon.setColorFilter(ink)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val parentV = parent as? View
        val ox = (parentV?.x ?: 0f) + x
        val oy = (parentV?.y ?: 0f) + y
        glassHelper.draw(this, canvas, glassBg, ox, oy)
    }
}

@SuppressLint("ClickableViewAccessibility")
class NowPlayingCardView(
    context: Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val onPrev: () -> Unit,
    private val onPlayToggle: () -> Unit,
    private val onNext: () -> Unit,
    private val onScrub: (Float) -> Unit,
    private val onFavorite: () -> Unit,
    private val onAirPlay: () -> Unit
) : FrameLayout(context) {
    private val dens = resources.displayMetrics.density
    // Standard frosted card glass (non-crystal) + fixed clock-quality white inner shadow (100% · 0.3 · 76° · 100% · #FFFFFF)
    private val glassHelper = LiquidGlassCardHelper(
        backdrop = backdrop,
        perf = perf,
        radiusDp = 26f,
        bezelDp = 20f,
        thickDp = 15f,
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

    private val artView: ImageView
    private val metaCol: LinearLayout
    private val titleView: TextView
    private val artistView: TextView
    private val eqBars = ArrayList<View>(4)
    private val eqAnimator: ValueAnimator

    private val scrubBar: View
    private var progressRatio = 0f
    private var scrubbing = false

    private val curTimeText: TextView
    private val remTimeText: TextView

    private val starBtn: ImageView
    private val prevBtn: ImageView
    private val playBtn: ImageView
    private val nextBtn: ImageView
    private val airBtn: ImageView

    private var customArtBmp: Bitmap? = null
    private var currentTrack: TrackInfo = AppConstants.QUEUE[0]
    private var lastSongIdentity: String = ""
    private var playingState = false
    private var trackInitialized = false
    private var playingInitialized = false
    private var starred = false
    var uiInk = Color.WHITE
    var uiDim = Color.argb(189, 255, 255, 255)
    var glassBg = Color.argb(10, 255, 255, 255)
    var onLongPress: (() -> Unit)? = null

    fun isTouchInScrubBar(rawX: Float, rawY: Float): Boolean {
        if (visibility != VISIBLE || alpha <= 0.05f) return false
        val loc = IntArray(2)
        scrubBar.getLocationOnScreen(loc)
        val pad = 8f * dens
        return rawX >= loc[0] - pad && rawX <= loc[0] + scrubBar.width + pad &&
            rawY >= loc[1] - pad && rawY <= loc[1] + scrubBar.height + pad
    }

    private val lpHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressTimeoutMs = max(480L, ViewConfiguration.getLongPressTimeout().toLong())
    private var lpDownX = 0f
    private var lpDownY = 0f
    private var lpDownTime = 0L
    private var isHolding = false
    private var lpFired = false
    private val lpRunnable = Runnable {
        if (isHolding && !scrubbing && onLongPress != null &&
            (SystemClock.uptimeMillis() - lpDownTime) >= (longPressTimeoutMs - 30L)
        ) {
            isHolding = false
            lpFired = true
            animate().cancel()
            scaleX = 0.945f
            scaleY = 0.945f
            animate().scaleX(1f).scaleY(1f).setDuration(400L).setInterpolator(OvershootInterpolator(1.9f)).start()
            onLongPress?.invoke()
        }
    }

    private fun springCapsule(squash: Float = 0.965f, durationMs: Long = 400L, tension: Float = 1.9f) {
        animate().cancel()
        scaleX = squash
        scaleY = squash
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(durationMs)
            .setInterpolator(OvershootInterpolator(tension))
            .start()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lpDownX = ev.x
                lpDownY = ev.y
                lpDownTime = SystemClock.uptimeMillis()
                lpFired = false
                lpHandler.removeCallbacks(lpRunnable)

                val scrubTop = scrubBar.top + (scrubBar.parent as? View)?.top.let { it ?: 0 }
                val scrubBot = scrubBar.bottom + (scrubBar.parent as? View)?.top.let { it ?: 0 }
                val inScrub = ev.y >= (scrubTop - 6f * dens) && ev.y <= (scrubBot + 6f * dens)
                isHolding = !inScrub
                if (isHolding) {
                    lpHandler.postDelayed(lpRunnable, longPressTimeoutMs)
                    animate().cancel()
                    animate().scaleX(0.982f).scaleY(0.982f).setDuration(140L).setInterpolator(DecelerateInterpolator()).start()
                }
                super.dispatchTouchEvent(ev)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrubbing || hypot(ev.x - lpDownX, ev.y - lpDownY) > touchSlop) {
                    isHolding = false
                    lpHandler.removeCallbacks(lpRunnable)
                    if (!lpFired && scaleX < 0.999f) {
                        springCapsule(squash = scaleX, durationMs = 260L, tension = 1.5f)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isHolding = false
                lpHandler.removeCallbacks(lpRunnable)
                if (lpFired) {
                    val cancelEv = MotionEvent.obtain(ev)
                    cancelEv.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancelEv)
                    cancelEv.recycle()
                    lpFired = false
                    return true
                }
                if (scaleX < 0.999f) {
                    springCapsule(squash = scaleX, durationMs = 340L, tension = 1.85f)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    init {
        setWillNotDraw(false)
        layoutDirection = LAYOUT_DIRECTION_LTR
        setPadding((14f * dens).roundToInt(), (8f * dens).roundToInt(), (14f * dens).roundToInt(), (7f * dens).roundToInt())

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        // Top row: Art + Title/Artist + 4 Eq Bars
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        artView = ImageView(context).apply {
            val s = (38f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (11f * dens).roundToInt() }
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, 10f * dens)
                }
            }
        }
        metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        titleView = TextView(context).apply {
            text = currentTrack.title
            setTextColor(uiInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            setShadowLayer(4.5f * dens, 0f, 1.0f * dens, Color.argb(128, 0, 0, 0))
        }
        artistView = TextView(context).apply {
            text = currentTrack.artist
            setTextColor(uiDim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(4.0f * dens, 0f, 0.9f * dens, Color.argb(118, 0, 0, 0))
        }
        metaCol.addView(titleView)
        metaCol.addView(artistView)

        val eqRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, (14f * dens).roundToInt()).apply {
                marginStart = (8f * dens).roundToInt()
            }
        }
        for (i in 0 until 4) {
            val bar = View(context).apply {
                layoutParams = LinearLayout.LayoutParams((2.6f * dens).roundToInt(), (13f * dens).roundToInt()).apply {
                    marginStart = if (i > 0) (2.2f * dens).roundToInt() else 0
                }
                background = GradientDrawable().apply {
                    setColor(uiInk)
                    cornerRadius = 99f
                }
                pivotY = 13f * dens
                scaleY = 0.22f
            }
            eqBars.add(bar)
            eqRow.addView(bar)
        }
        topRow.addView(artView)
        topRow.addView(metaCol)
        topRow.addView(eqRow)

        eqAnimator = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
            duration = 950L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { a ->
                val ph = a.animatedValue as Float
                val phases = floatArrayOf(0f, 1.6f, 3.1f, 4.4f)
                for (i in 0 until 4) {
                    val s = if (playingState) (0.28f + 0.72f * abs(sin(ph + phases[i]))) else 0.22f
                    eqBars[i].scaleY = s
                }
            }
        }

        // Scrubbing bar
        scrubBar = object : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            private val trackRect = RectF()
            private val fillRect = RectF()
            override fun onDraw(canvas: Canvas) {
                val trackH = 4.2f * dens
                val cy = height * 0.5f
                trackRect.set(0f, cy - trackH * 0.5f, width.toFloat(), cy + trackH * 0.5f)
                p.color = Color.argb(56, Color.red(uiInk), Color.green(uiInk), Color.blue(uiInk))
                canvas.drawRoundRect(trackRect, trackH * 0.5f, trackH * 0.5f, p)

                val fillW = width * progressRatio.coerceIn(0f, 1f)
                fillRect.set(0f, cy - trackH * 0.5f, max(trackH, fillW), cy + trackH * 0.5f)
                p.color = uiInk
                canvas.drawRoundRect(fillRect, trackH * 0.5f, trackH * 0.5f, p)

                val thumbR = (if (scrubbing) 7.2f else 4.2f) * dens
                p.color = Color.WHITE
                canvas.drawCircle(fillW.coerceIn(thumbR, width - thumbR), cy, thumbR, p)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (15f * dens).roundToInt()).apply {
                topMargin = (3f * dens).roundToInt()
            }
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        scrubbing = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        val r = (ev.x / max(1, v.width)).coerceIn(0f, 1f)
                        progressRatio = r
                        onScrub(r)
                        v.invalidate()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        scrubbing = false
                        v.invalidate()
                        true
                    }
                    else -> false
                }
            }
        }

        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (-3f * dens).roundToInt()
            }
        }
        curTimeText = TextView(context).apply {
            text = "0:00"
            setTextColor(uiDim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            setShadowLayer(3.5f * dens, 0f, 0.8f * dens, Color.argb(110, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        remTimeText = TextView(context).apply {
            text = "-4:23"
            setTextColor(uiDim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.END
            setShadowLayer(3.5f * dens, 0f, 0.8f * dens, Color.argb(110, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        timeRow.addView(curTimeText)
        timeRow.addView(remTimeText)

        // Controls row
        val ctrlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (2f * dens).roundToInt()
            }
        }

        fun makeCtrlIcon(wDp: Float, hDp: Float, alphaVal: Float = 1f, onClick: (View) -> Unit): ImageView {
            return ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, (hDp * dens).roundToInt(), 1f)
                scaleType = ImageView.ScaleType.CENTER
                alpha = alphaVal
                setOnClickListener { v ->
                    v.animate().cancel()
                    v.scaleX = 0.80f; v.scaleY = 0.80f
                    v.animate().scaleX(1f).scaleY(1f).setDuration(380L).setInterpolator(OvershootInterpolator(1.8f)).start()
                    onClick(v)
                }
            }
        }

        starBtn = makeCtrlIcon(34f, 30f, 0.65f) {
            starred = !starred
            updateControlIcons()
            springCapsule(0.975f, 360L, 1.8f)
            onFavorite()
        }
        prevBtn = makeCtrlIcon(40f, 32f, 1f) {
            springCapsule(0.968f, 380L, 1.9f)
            onPrev()
        }
        playBtn = makeCtrlIcon(46f, 34f, 1f) {
            springCapsule(0.968f, 380L, 1.9f)
            onPlayToggle()
        }
        nextBtn = makeCtrlIcon(40f, 32f, 1f) {
            springCapsule(0.968f, 380L, 1.9f)
            onNext()
        }
        airBtn = makeCtrlIcon(34f, 30f, 0.65f) {
            springCapsule(0.975f, 360L, 1.8f)
            onAirPlay()
        }

        ctrlRow.addView(starBtn)
        ctrlRow.addView(prevBtn)
        ctrlRow.addView(playBtn)
        ctrlRow.addView(nextBtn)
        ctrlRow.addView(airBtn)

        root.addView(topRow)
        root.addView(scrubBar)
        root.addView(timeRow)
        root.addView(ctrlRow)
        addView(root)

        setTrack(currentTrack, null)
        updateControlIcons()
    }

    fun setTrack(track: TrackInfo, customArt: Bitmap?) {
        if (trackInitialized && track == currentTrack && customArtBmp === customArt) return
        val songId = "${track.contentUri}|${track.title}|${track.artist}"
        val songChanged = trackInitialized && songId != lastSongIdentity
        val artArrived = trackInitialized && !songChanged && customArt != null && customArtBmp == null
        trackInitialized = true
        lastSongIdentity = songId
        currentTrack = track
        customArtBmp = customArt
        titleView.text = track.title
        artistView.text = track.artist
        if (customArt != null) {
            artView.setImageBitmap(customArt)
        } else {
            val s = (50f * dens).roundToInt()
            val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, s.toFloat(), s.toFloat(),
                    intArrayOf(track.c1, track.c2, track.c3),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            c.drawRect(0f, 0f, s.toFloat(), s.toFloat(), p)
            artView.setImageBitmap(bmp)
        }

        if (songChanged) {
            artView.animate().cancel()
            artView.scaleX = 0.72f
            artView.scaleY = 0.72f
            artView.alpha = 0.35f
            artView.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(460L)
                .setInterpolator(OvershootInterpolator(1.85f))
                .start()

            metaCol.animate().cancel()
            metaCol.translationY = 10f * dens
            metaCol.scaleX = 0.94f
            metaCol.scaleY = 0.94f
            metaCol.alpha = 0.15f
            metaCol.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(420L)
                .setInterpolator(OvershootInterpolator(1.55f))
                .start()

            springCapsule(0.962f, 420L, 2.0f)
        } else if (artArrived) {
            artView.animate().cancel()
            artView.scaleX = 1f
            artView.scaleY = 1f
            artView.alpha = 0.65f
            artView.animate().alpha(1f).setDuration(200L).start()
        } else {
            artView.animate().cancel()
            artView.scaleX = 1f
            artView.scaleY = 1f
            artView.alpha = 1f
        }
    }

    fun setPlaying(playing: Boolean) {
        if (playingInitialized && playing == playingState) return
        val toggledAfterInit = playingInitialized
        playingInitialized = true
        playingState = playing
        if (toggledAfterInit) {
            springCapsule(0.974f, 360L, 1.85f)
        }
        if (playing) {
            if (!eqAnimator.isStarted) eqAnimator.start()
        } else {
            eqAnimator.cancel()
            eqBars.forEach { it.scaleY = 0.22f }
        }
        updateControlIcons()
    }

    fun updateTime(posSec: Double, durSec: Double) {
        val dur = max(1.0, durSec)
        val pos = posSec.coerceIn(0.0, dur)
        if (!scrubbing) {
            progressRatio = (pos / dur).toFloat()
            scrubBar.invalidate()
        }
        curTimeText.text = fmtSec(pos.roundToInt())
        remTimeText.text = "-" + fmtSec(max(0, (dur - pos).roundToInt()))
    }

    fun applyTheme(ink: Int, dim: Int, gBg: Int) {
        uiInk = ink
        uiDim = dim
        glassBg = gBg
        titleView.setTextColor(ink)
        artistView.setTextColor(dim)
        curTimeText.setTextColor(dim)
        remTimeText.setTextColor(dim)
        val titleShadow = if (ink == Color.WHITE) Color.argb(128, 0, 0, 0) else Color.TRANSPARENT
        val subShadow = if (ink == Color.WHITE) Color.argb(118, 0, 0, 0) else Color.TRANSPARENT
        val timeShadow = if (ink == Color.WHITE) Color.argb(110, 0, 0, 0) else Color.TRANSPARENT
        titleView.setShadowLayer(4.5f * dens, 0f, 1.0f * dens, titleShadow)
        artistView.setShadowLayer(4.0f * dens, 0f, 0.9f * dens, subShadow)
        curTimeText.setShadowLayer(3.5f * dens, 0f, 0.8f * dens, timeShadow)
        remTimeText.setShadowLayer(3.5f * dens, 0f, 0.8f * dens, timeShadow)
        WallpaperInk.applyTextTree(this)
        eqBars.forEach { (it.background as? GradientDrawable)?.setColor(ink) }
        updateControlIcons()
        scrubBar.invalidate()
        invalidate()
    }

    private fun updateControlIcons() {
        val sz = (23f * dens).roundToInt()
        val sm = (17f * dens).roundToInt()
        starBtn.setImageBitmap(drawStarIcon(sm, if (starred) 0xFFFFD60A.toInt() else uiInk, starred))
        starBtn.alpha = if (starred) 1f else 0.65f
        prevBtn.setImageBitmap(drawSkipIcon(sz, uiInk, forward = false))
        playBtn.setImageBitmap(if (playingState) drawPauseIcon((26f * dens).roundToInt(), uiInk) else drawPlayIcon((26f * dens).roundToInt(), uiInk))
        nextBtn.setImageBitmap(drawSkipIcon(sz, uiInk, forward = true))
        airBtn.setImageBitmap(drawAirPlayIcon(sm, uiInk))
    }

    private fun fmtSec(sec: Int): String {
        val m = sec / 60
        val s = sec % 60
        return "$m:${s.toString().padStart(2, '0')}"
    }

    override fun onDraw(canvas: Canvas) {
        val ox = x
        val oy = y
        glassHelper.draw(this, canvas, glassBg, ox, oy)
    }

    private fun drawPlayIcon(sz: Int, col: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }
        val path = Path().apply {
            moveTo(sz * 0.28f, sz * 0.16f)
            lineTo(sz * 0.84f, sz * 0.50f)
            lineTo(sz * 0.28f, sz * 0.84f)
            close()
        }
        c.drawPath(path, p)
        return bmp
    }

    private fun drawPauseIcon(sz: Int, col: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }
        c.drawRoundRect(sz * 0.22f, sz * 0.18f, sz * 0.42f, sz * 0.82f, sz * 0.06f, sz * 0.06f, p)
        c.drawRoundRect(sz * 0.58f, sz * 0.18f, sz * 0.78f, sz * 0.82f, sz * 0.06f, sz * 0.06f, p)
        return bmp
    }

    private fun drawSkipIcon(sz: Int, col: Int, forward: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (!forward) {
            c.scale(-1f, 1f, sz * 0.5f, sz * 0.5f)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }
        fun tri(x0: Float, x1: Float) {
            val path = Path().apply {
                moveTo(sz * x0, sz * 0.24f)
                lineTo(sz * x1, sz * 0.50f)
                lineTo(sz * x0, sz * 0.76f)
                close()
            }
            c.drawPath(path, p)
        }
        tri(0.14f, 0.50f)
        tri(0.48f, 0.84f)
        return bmp
    }

    private fun drawStarIcon(sz: Int, col: Int, filled: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = col
            style = if (filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
            strokeWidth = sz * 0.09f
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path()
        val cx = sz * 0.5f
        val cy = sz * 0.52f
        val rOut = sz * 0.40f
        val rIn = sz * 0.17f
        for (i in 0 until 10) {
            val ang = -Math.PI / 2 + i * Math.PI / 5
            val r = if (i % 2 == 0) rOut else rIn
            val px = (cx + r * kotlin.math.cos(ang)).toFloat()
            val py = (cy + r * kotlin.math.sin(ang)).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        c.drawPath(path, p)
        return bmp
    }

    private fun drawAirPlayIcon(sz: Int, col: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = col
            style = Paint.Style.STROKE
            strokeWidth = sz * 0.1f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val cx = sz * 0.5f
        val cy = sz * 0.65f
        for (r in floatArrayOf(sz * 0.14f, sz * 0.28f, sz * 0.42f)) {
            c.drawArc(cx - r, cy - r, cx + r, cy + r, -135f, 90f, false, p)
        }
        val tri = Path().apply {
            moveTo(sz * 0.34f, sz * 0.86f)
            lineTo(sz * 0.50f, sz * 0.66f)
            lineTo(sz * 0.66f, sz * 0.86f)
            close()
        }
        p.style = Paint.Style.FILL
        c.drawPath(tri, p)
        return bmp
    }
}
