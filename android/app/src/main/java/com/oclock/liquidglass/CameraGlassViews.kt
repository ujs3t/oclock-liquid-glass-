package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ─────────────── Top-Left Format Pill (JPEG 24 / AI+ HDR / RAW+AI) ───────────────
class CameraFormatPillView(
    context: android.content.Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val onTap: () -> Unit
) : View(context) {
    private val dens = resources.displayMetrics.density
    private val glass = LiquidGlassCardHelper(
        backdrop = backdrop, perf = perf,
        radiusDp = 18f, bezelDp = 11f, thickDp = 13f, ior = 1.48f,
        shadowInt = 0f, innerShadow = 0f,
        useBlurredBackdrop = true, crystalGlassMode = false,
        clockInnerOp = 0.92f, clockInnerThick = 0.25f, clockInnerAngleDeg = 42f, clockInnerFade = 0.85f, clockInnerColor = Color.WHITE
    )
    private val mainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12.5f * dens
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 255, 255, 255)
        textSize = 9.5f * dens
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private var format = CameraFormat.JPEG_24
    private var aiActive = true
    private val loc = IntArray(2)
    private val hostLoc = IntArray(2)
    var hostViewProvider: (() -> View?)? = null

    init {
        isClickable = true
        setOnClickListener {
            animate().scaleX(0.92f).scaleY(0.92f).setDuration(90L).withEndAction {
                animate().scaleX(1f).scaleY(1f).setDuration(240L).setInterpolator(OvershootInterpolator(1.7f)).start()
            }.start()
            onTap()
        }
    }

    fun updateState(fmt: CameraFormat, aiOn: Boolean) {
        format = fmt
        aiActive = aiOn
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return
        val host = hostViewProvider?.invoke()
        getLocationInWindow(loc)
        host?.getLocationInWindow(hostLoc)
        val ox = (loc[0] - hostLoc[0]).toFloat()
        val oy = (loc[1] - hostLoc[1]).toFloat()
        glass.drawRect(this, canvas, Color.argb(48, 16, 18, 24), 0f, 0f, w, h, h * 0.5f, ox, oy)

        mainPaint.color = if (format == CameraFormat.RAW_PLUS) 0xFFFFD60A.toInt() else Color.WHITE
        subPaint.color = if (aiActive) 0xFF34D399.toInt() else Color.argb(190, 255, 255, 255)
        val mainStr = format.badge
        val subStr = if (aiActive && format == CameraFormat.JPEG_24) "AI" else format.sub
        val mw = mainPaint.measureText(mainStr)
        val sw = subPaint.measureText(subStr)
        val total = mw + 3f * dens + sw
        val sx = (w - total) * 0.5f
        val cy = h * 0.5f + mainPaint.textSize * 0.34f
        canvas.drawText(mainStr, sx, cy, mainPaint)
        canvas.drawText(subStr, sx + mw + 3f * dens, cy, subPaint)
    }
}

// ─────────────── Top-Right 3-Action Liquid Glass Capsule (AI/Night, Flash, Controls Grid) ───────────────
class CameraTopActionCluster(
    context: android.content.Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val onToggleAi: () -> Unit,
    private val onToggleFlash: () -> Unit,
    private val onToggleDrawer: () -> Unit
) : View(context) {
    private val dens = resources.displayMetrics.density
    private val glass = LiquidGlassCardHelper(
        backdrop = backdrop, perf = perf,
        radiusDp = 18f, bezelDp = 11f, thickDp = 13f, ior = 1.48f,
        shadowInt = 0f, innerShadow = 0f,
        useBlurredBackdrop = true, crystalGlassMode = false,
        clockInnerOp = 0.92f, clockInnerThick = 0.25f, clockInnerAngleDeg = 42f, clockInnerFade = 0.85f, clockInnerColor = Color.WHITE
    )
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.7f * dens
    }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val miniTextP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 7.5f * dens
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val loc = IntArray(2)
    private val hostLoc = IntArray(2)
    var hostViewProvider: (() -> View?)? = null

    var aiEnabled = true
        set(value) { field = value; invalidate() }
    var flashMode = CameraFlashMode.AUTO
        set(value) { field = value; invalidate() }
    var drawerOpen = false
        set(value) { field = value; invalidate() }

    init {
        isClickable = true
        setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_UP) {
                val seg = (ev.x / max(1f, width / 3f)).toInt().coerceIn(0, 2)
                animate().scaleX(0.94f).scaleY(0.94f).setDuration(85L).withEndAction {
                    animate().scaleX(1f).scaleY(1f).setDuration(220L).setInterpolator(OvershootInterpolator(1.6f)).start()
                }.start()
                when (seg) {
                    0 -> onToggleAi()
                    1 -> onToggleFlash()
                    else -> onToggleDrawer()
                }
            }
            true
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return
        val host = hostViewProvider?.invoke()
        getLocationInWindow(loc)
        host?.getLocationInWindow(hostLoc)
        val ox = (loc[0] - hostLoc[0]).toFloat()
        val oy = (loc[1] - hostLoc[1]).toFloat()
        glass.drawRect(this, canvas, Color.argb(52, 16, 18, 24), 0f, 0f, w, h, h * 0.5f, ox, oy)

        val segW = w / 3f
        val cy = h * 0.5f

        // Slot 0: AI Photonic / Low-light Sparkle-Crescent
        val c0 = segW * 0.5f
        val aiCol = if (aiEnabled) 0xFFFFD60A.toInt() else Color.argb(180, 255, 255, 255)
        fillP.color = aiCol
        val sp = 6.2f * dens
        val star = Path().apply {
            moveTo(c0, cy - sp)
            quadTo(c0, cy, c0 + sp, cy)
            quadTo(c0, cy, c0, cy + sp)
            quadTo(c0, cy, c0 - sp, cy)
            quadTo(c0, cy, c0, cy - sp)
            close()
        }
        canvas.drawPath(star, fillP)
        canvas.drawCircle(c0 + 5.6f * dens, cy - 5.0f * dens, 1.4f * dens, fillP)

        // Slot 1: Flash (Auto / On / Off)
        val c1 = segW * 1.5f
        val flCol = when (flashMode) {
            CameraFlashMode.ON -> 0xFFFFD60A.toInt()
            CameraFlashMode.AUTO -> Color.WHITE
            CameraFlashMode.OFF -> Color.argb(135, 255, 255, 255)
        }
        fillP.color = flCol
        strokeP.color = flCol
        val bolt = Path().apply {
            moveTo(c1 + 1.4f * dens, cy - 7.2f * dens)
            lineTo(c1 - 4.4f * dens, cy + 0.6f * dens)
            lineTo(c1 - 0.3f * dens, cy + 0.6f * dens)
            lineTo(c1 - 1.8f * dens, cy + 7.2f * dens)
            lineTo(c1 + 4.4f * dens, cy - 0.8f * dens)
            lineTo(c1 + 0.2f * dens, cy - 0.8f * dens)
            close()
        }
        canvas.drawPath(bolt, fillP)
        if (flashMode == CameraFlashMode.AUTO) {
            fillP.color = Color.WHITE
            canvas.drawCircle(c1 + 5.2f * dens, cy + 4.2f * dens, 4.3f * dens, fillP)
            miniTextP.color = Color.BLACK
            canvas.drawText("A", c1 + 5.2f * dens, cy + 6.7f * dens, miniTextP)
        } else if (flashMode == CameraFlashMode.OFF) {
            canvas.drawLine(c1 - 6.5f * dens, cy - 6.5f * dens, c1 + 6.5f * dens, cy + 6.5f * dens, strokeP)
        }

        // Slot 2: 3x2 / 3x3 Liquid Glass Controls Drawer Dots
        val c2 = segW * 2.5f
        fillP.color = if (drawerOpen) 0xFFFFD60A.toInt() else Color.WHITE
        val gap = 4.2f * dens
        for (ry in -1..1) {
            for (rx in -1..1) {
                canvas.drawCircle(c2 + rx * gap, cy + ry * gap, 1.45f * dens, fillP)
            }
        }
    }
}

// ─────────────── Generic Circular Liquid Glass Action Button ───────────────
class CameraGlassCircleBtn(
    context: android.content.Context,
    private val kind: String,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val onTap: () -> Unit
) : View(context) {
    private val dens = resources.displayMetrics.density
    private val glass = LiquidGlassCardHelper(
        backdrop = backdrop, perf = perf,
        radiusDp = 22f, bezelDp = 12f, thickDp = 14f, ior = 1.50f,
        shadowInt = 0f, innerShadow = 0f,
        useBlurredBackdrop = true, crystalGlassMode = false,
        clockInnerOp = 0.92f, clockInnerThick = 0.25f, clockInnerAngleDeg = 42f, clockInnerFade = 0.85f, clockInnerColor = Color.WHITE
    )
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.75f * dens
    }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val loc = IntArray(2)
    private val hostLoc = IntArray(2)
    var hostViewProvider: (() -> View?)? = null
    var isActive = false
        set(value) { field = value; invalidate() }

    init {
        isClickable = true
        setOnClickListener {
            animate().cancel()
            animate().scaleX(0.88f).scaleY(0.88f).setDuration(90L).withEndAction {
                animate().scaleX(1f).scaleY(1f).setDuration(260L).setInterpolator(OvershootInterpolator(1.8f)).start()
            }.start()
            onTap()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return
        val host = hostViewProvider?.invoke()
        getLocationInWindow(loc)
        host?.getLocationInWindow(hostLoc)
        val ox = (loc[0] - hostLoc[0]).toFloat()
        val oy = (loc[1] - hostLoc[1]).toFloat()
        val tint = if (isActive) Color.argb(72, 255, 214, 10) else Color.argb(50, 16, 18, 24)
        glass.drawRect(this, canvas, tint, 0f, 0f, w, h, min(w, h) * 0.5f, ox, oy)

        val cx = w * 0.5f
        val cy = h * 0.5f
        val col = when {
            isActive && kind == "macro" -> 0xFFFFD60A.toInt()
            isActive && kind == "pro" -> 0xFF34D399.toInt()
            else -> Color.WHITE
        }
        strokeP.color = col
        fillP.color = col

        when (kind) {
            "close" -> {
                val r = 5.5f * dens
                canvas.drawLine(cx - r, cy - r, cx + r, cy + r, strokeP)
                canvas.drawLine(cx + r, cy - r, cx - r, cy + r, strokeP)
            }
            "macro" -> {
                // Tulip / Macro flower glyph
                canvas.drawLine(cx, cy + 1f * dens, cx, cy + 7.5f * dens, strokeP)
                val cup = Path().apply {
                    moveTo(cx - 5.2f * dens, cy - 4.5f * dens)
                    lineTo(cx - 5.2f * dens, cy - 0.5f * dens)
                    quadTo(cx - 5.2f * dens, cy + 3.2f * dens, cx, cy + 3.2f * dens)
                    quadTo(cx + 5.2f * dens, cy + 3.2f * dens, cx + 5.2f * dens, cy - 0.5f * dens)
                    lineTo(cx + 5.2f * dens, cy - 4.5f * dens)
                    lineTo(cx + 2.4f * dens, cy - 2.2f * dens)
                    lineTo(cx, cy - 5.2f * dens)
                    lineTo(cx - 2.4f * dens, cy - 2.2f * dens)
                    close()
                }
                canvas.drawPath(cup, strokeP)
            }
            "pro" -> {
                // Live Histogram / Pro telemetry bars glyph (matches Image 1 right pill)
                val bw = 2.6f * dens
                val heights = floatArrayOf(6f, 11.5f, 8.5f, 13f)
                val startX = cx - 6.8f * dens
                for (i in heights.indices) {
                    val x0 = startX + i * 3.8f * dens
                    val topY = cy + 6.5f * dens - heights[i] * dens
                    canvas.drawRoundRect(x0, topY, x0 + bw, cy + 6.5f * dens, 1.3f * dens, 1.3f * dens, fillP)
                }
            }
            "flip" -> {
                // Flip dual-arrow camera refresh glyph
                val r = 7.2f * dens
                canvas.drawArc(cx - r, cy - r, cx + r, cy + r, -25f, 135f, false, strokeP)
                canvas.drawArc(cx - r, cy - r, cx + r, cy + r, 155f, 135f, false, strokeP)
                canvas.drawCircle(cx, cy, 2.2f * dens, strokeP)
            }
        }
    }
}

// ─────────────── Floating Live RGB + Luminance Histogram Capsule (Image 1) ───────────────
class CameraHistogramView(
    context: android.content.Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor
) : View(context) {
    private val dens = resources.displayMetrics.density
    private val glass = LiquidGlassCardHelper(
        backdrop = backdrop, perf = perf,
        radiusDp = 16f, bezelDp = 10f, thickDp = 12f, ior = 1.46f,
        shadowInt = 0f, innerShadow = 0f,
        useBlurredBackdrop = true, crystalGlassMode = false,
        clockInnerOp = 0.85f, clockInnerThick = 0.2f, clockInnerAngleDeg = 45f, clockInnerFade = 0.8f, clockInnerColor = Color.WHITE
    )
    private val bins = IntArray(256)
    private val path = Path()
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.35f * dens
    }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val loc = IntArray(2)
    private val hostLoc = IntArray(2)
    var hostViewProvider: (() -> View?)? = null

    fun updateBins(newBins: IntArray) {
        System.arraycopy(newBins, 0, bins, 0, min(256, newBins.size))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 2f || h <= 2f) return
        val host = hostViewProvider?.invoke()
        getLocationInWindow(loc)
        host?.getLocationInWindow(hostLoc)
        val ox = (loc[0] - hostLoc[0]).toFloat()
        val oy = (loc[1] - hostLoc[1]).toFloat()
        glass.drawRect(this, canvas, Color.argb(95, 10, 12, 18), 0f, 0f, w, h, 14f * dens, ox, oy)

        var maxVal = 1
        for (i in 1 until 63) {
            maxVal = max(maxVal, bins[i])
            maxVal = max(maxVal, bins[64 + i])
            maxVal = max(maxVal, bins[128 + i])
            maxVal = max(maxVal, bins[192 + i])
        }
        val padX = 7f * dens
        val padTop = 6f * dens
        val padBot = 5f * dens
        val plotW = max(1f, w - padX * 2f)
        val plotH = max(1f, h - padTop - padBot)

        fun drawChannel(offset: Int, strokeCol: Int, fillCol: Int) {
            path.reset()
            path.moveTo(padX, padTop + plotH)
            for (i in 0 until 64) {
                val frac = (bins[offset + i].toFloat() / maxVal).coerceIn(0f, 1f)
                val x = padX + (i / 63f) * plotW
                val y = padTop + plotH * (1f - frac)
                path.lineTo(x, y)
            }
            path.lineTo(padX + plotW, padTop + plotH)
            path.close()
            fillP.color = fillCol
            canvas.drawPath(path, fillP)
            strokeP.color = strokeCol
            canvas.drawPath(path, strokeP)
        }

        drawChannel(0, Color.argb(185, 255, 92, 92), Color.argb(38, 255, 92, 92))
        drawChannel(64, Color.argb(185, 74, 222, 128), Color.argb(38, 74, 222, 128))
        drawChannel(128, Color.argb(185, 96, 165, 250), Color.argb(38, 96, 165, 250))
        drawChannel(192, Color.argb(145, 255, 255, 255), Color.argb(42, 255, 255, 255))
    }
}

// ─────────────── Liquid Glass Zoom Pill (.5 • 1x • 2 • 4 • 8) with Sliding Bubble ───────────────
class CameraZoomPillView(
    context: android.content.Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val onSelectLens: (CameraLensOption) -> Unit
) : View(context) {
    private val dens = resources.displayMetrics.density
    private val glass = LiquidGlassCardHelper(
        backdrop = backdrop, perf = perf,
        radiusDp = 20f, bezelDp = 11f, thickDp = 13f, ior = 1.48f,
        shadowInt = 0f, innerShadow = 0f,
        useBlurredBackdrop = true, crystalGlassMode = false,
        clockInnerOp = 0.90f, clockInnerThick = 0.24f, clockInnerAngleDeg = 42f, clockInnerFade = 0.85f, clockInnerColor = Color.WHITE
    )
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(66, 255, 255, 255)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 12f * dens
    }
    private var options: List<CameraLensOption> = listOf(CameraLensOption(1f, "1x", "0", 1f))
    private var activeIdx = 0
    private var animIdx = 0f
    private var liveZoomDisplay: Float? = null
    private var anim: ValueAnimator? = null
    private val loc = IntArray(2)
    private val hostLoc = IntArray(2)
    var hostViewProvider: (() -> View?)? = null

    init {
        isClickable = true
        setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_UP && options.isNotEmpty()) {
                val seg = (ev.x / max(1f, width.toFloat() / options.size)).toInt().coerceIn(0, options.lastIndex)
                selectIndex(seg)
                onSelectLens(options[seg])
            }
            true
        }
    }

    fun setOptions(list: List<CameraLensOption>, currentZoom: Float) {
        if (list.isEmpty()) return
        options = list
        val best = list.indices.minByOrNull { abs(list[it].zoomFactor - currentZoom) } ?: 0
        activeIdx = best
        animIdx = best.toFloat()
        requestLayout()
        invalidate()
    }

    fun updateZoom(zoom: Float) {
        val best = options.indices.minByOrNull { abs(options[it].zoomFactor - zoom) } ?: 0
        liveZoomDisplay = zoom
        if (best != activeIdx) selectIndex(best) else invalidate()
    }

    private fun selectIndex(idx: Int) {
        activeIdx = idx
        anim?.cancel()
        anim = ValueAnimator.ofFloat(animIdx, idx.toFloat()).apply {
            duration = 280L
            interpolator = OvershootInterpolator(1.4f)
            addUpdateListener { a ->
                animIdx = a.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (38f * dens).roundToInt()
        val w = (max(1, options.size) * 40f * dens + 12f * dens).roundToInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f || options.isEmpty()) return
        val host = hostViewProvider?.invoke()
        getLocationInWindow(loc)
        host?.getLocationInWindow(hostLoc)
        val ox = (loc[0] - hostLoc[0]).toFloat()
        val oy = (loc[1] - hostLoc[1]).toFloat()
        glass.drawRect(this, canvas, Color.argb(56, 16, 18, 24), 0f, 0f, w, h, h * 0.5f, ox, oy)

        val pad = 6f * dens
        val cellW = (w - pad * 2f) / options.size
        val bubbleR = min(h * 0.42f, cellW * 0.44f)
        val bx = pad + (animIdx + 0.5f) * cellW
        canvas.drawCircle(bx, h * 0.5f, bubbleR, bubblePaint)

        for (i in options.indices) {
            val cx = pad + (i + 0.5f) * cellW
            val active = (i == activeIdx)
            val txt = if (active && liveZoomDisplay != null && abs(liveZoomDisplay!! - options[i].zoomFactor) > 0.14f) {
                String.format(java.util.Locale.US, "%.1fx", liveZoomDisplay!!)
            } else if (active && !options[i].label.endsWith("x")) {
                "${options[i].label}x"
            } else {
                options[i].label
            }
            textPaint.color = if (active) 0xFFFFD60A.toInt() else Color.argb(225, 255, 255, 255)
            textPaint.textSize = if (active) 12.2f * dens else 11.5f * dens
            canvas.drawText(txt, cx, h * 0.5f + textPaint.textSize * 0.35f, textPaint)
        }
    }
}

// ─────────────── Floating iOS 26 Liquid Glass Mode Switcher (NIGHT • PORTRAIT • PHOTO • PRO) ───────────────
class CameraModeBarView(
    context: android.content.Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val onModeSelected: (CameraMode) -> Unit
) : View(context) {
    private val dens = resources.displayMetrics.density
    private val glass = LiquidGlassCardHelper(
        backdrop = backdrop, perf = perf,
        radiusDp = 22f, bezelDp = 12f, thickDp = 14f, ior = 1.48f,
        shadowInt = 0f, innerShadow = 0f,
        useBlurredBackdrop = true, crystalGlassMode = false,
        clockInnerOp = 0.92f, clockInnerThick = 0.25f, clockInnerAngleDeg = 42f, clockInnerFade = 0.85f, clockInnerColor = Color.WHITE
    )
    private val activePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(56, 255, 255, 255)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 11.8f * dens
    }
    private val modes = CameraMode.entries
    private var activeIdx = CameraMode.PHOTO.ordinal
    private var animIdx = activeIdx.toFloat()
    private var anim: ValueAnimator? = null
    private val loc = IntArray(2)
    private val hostLoc = IntArray(2)
    var hostViewProvider: (() -> View?)? = null

    private var downX = 0f

    init {
        isClickable = true
        setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.x; true }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.x - downX
                    if (abs(dx) > 26f * dens) {
                        val step = if (dx < 0) 1 else -1
                        val next = (activeIdx + step).coerceIn(0, modes.lastIndex)
                        setMode(modes[next], notify = true)
                    } else {
                        val cell = max(1f, width.toFloat() / modes.size)
                        val idx = (ev.x / cell).toInt().coerceIn(0, modes.lastIndex)
                        setMode(modes[idx], notify = true)
                    }
                    true
                }
                else -> false
            }
        }
    }

    fun setMode(mode: CameraMode, notify: Boolean = false) {
        val next = mode.ordinal
        activeIdx = next
        anim?.cancel()
        anim = ValueAnimator.ofFloat(animIdx, next.toFloat()).apply {
            duration = 320L
            interpolator = OvershootInterpolator(1.35f)
            addUpdateListener { a ->
                animIdx = a.animatedValue as Float
                invalidate()
            }
            start()
        }
        if (notify) onModeSelected(mode)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return
        val host = hostViewProvider?.invoke()
        getLocationInWindow(loc)
        host?.getLocationInWindow(hostLoc)
        val ox = (loc[0] - hostLoc[0]).toFloat()
        val oy = (loc[1] - hostLoc[1]).toFloat()
        glass.drawRect(this, canvas, Color.argb(66, 12, 14, 20), 0f, 0f, w, h, h * 0.5f, ox, oy)

        val pad = 4f * dens
        val cellW = (w - pad * 2f) / modes.size
        val pillLeft = pad + animIdx * cellW
        canvas.drawRoundRect(pillLeft, pad, pillLeft + cellW, h - pad, (h - pad * 2f) * 0.5f, (h - pad * 2f) * 0.5f, activePillPaint)

        for (i in modes.indices) {
            val cx = pad + (i + 0.5f) * cellW
            val active = (i == activeIdx)
            textPaint.color = if (active) 0xFFFFD60A.toInt() else Color.argb(215, 255, 255, 255)
            canvas.drawText(modes[i].label, cx, h * 0.5f + textPaint.textSize * 0.35f, textPaint)
        }
    }
}

// ─────────────── Halide-Style Precision Dial Ruler (Manual Focus / EV / ISO / SS / WB) ───────────────
class CameraDialRulerView(
    context: android.content.Context,
    private val onFractionChanged: (Float) -> Unit,
    private val onDoubleTapReset: () -> Unit,
    private val onHapticTick: () -> Unit
) : View(context) {
    private val dens = resources.displayMetrics.density
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.5f * dens
        color = Color.argb(215, 255, 255, 255)
    }
    private var frac = 0.5f
    private var lastTickIdx = 15
    private var downX = 0f
    private var startFrac = 0.5f
    private var lastTapTs = 0L
    var accentColor = 0xFF34D399.toInt()
        set(value) { field = value; invalidate() }

    init {
        isClickable = true
        setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastTapTs < 260L) {
                        onDoubleTapReset()
                        lastTapTs = 0L
                    } else {
                        lastTapTs = now
                    }
                    downX = ev.x
                    startFrac = frac
                    parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val span = max(140f * dens, width * 0.72f)
                    val next = (startFrac + (ev.x - downX) / span).coerceIn(0f, 1f)
                    if (abs(next - frac) > 0.002f) {
                        frac = next
                        val ti = (frac * 32f).roundToInt()
                        if (ti != lastTickIdx) {
                            lastTickIdx = ti
                            onHapticTick()
                        }
                        onFractionChanged(frac)
                        invalidate()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
    }

    fun setFraction(f: Float) {
        frac = f.coerceIn(0f, 1f)
        lastTickIdx = (frac * 32f).roundToInt()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return
        val sidePad = 38f * dens
        val trackW = max(10f, w - sidePad * 2f)
        val cy = h * 0.5f

        // Left flower (Macro) & Right mountain (Infinity)
        val lx = sidePad * 0.48f
        canvas.drawCircle(lx, cy, 11f * dens, tickPaint.apply { color = Color.argb(60, 255, 255, 255); style = Paint.Style.FILL })
        canvas.drawLine(lx, cy + 1f * dens, lx, cy + 5.5f * dens, iconPaint)
        canvas.drawArc(lx - 3.8f * dens, cy - 4.5f * dens, lx + 3.8f * dens, cy + 2f * dens, 0f, 180f, false, iconPaint)

        val rx = w - sidePad * 0.48f
        canvas.drawCircle(rx, cy, 11f * dens, tickPaint.apply { color = Color.argb(60, 255, 255, 255); style = Paint.Style.FILL })
        val mt = Path().apply {
            moveTo(rx - 6f * dens, cy + 4f * dens)
            lineTo(rx - 1.5f * dens, cy - 3.5f * dens)
            lineTo(rx + 1.5f * dens, cy + 1.2f * dens)
            lineTo(rx + 3.5f * dens, cy - 1.8f * dens)
            lineTo(rx + 6.5f * dens, cy + 4f * dens)
            close()
        }
        canvas.drawPath(mt, iconPaint)

        // Sliding ruler ticks
        val numTicks = 28
        val activeTick = (frac * numTicks).roundToInt()
        for (i in 0..numTicks) {
            val tx = sidePad + (i.toFloat() / numTicks) * trackW
            val major = (i % 4 == 0)
            val isThumb = (i == activeTick)
            val halfH = when {
                isThumb -> 11.5f * dens
                major -> 8.2f * dens
                else -> 4.6f * dens
            }
            tickPaint.style = Paint.Style.STROKE
            tickPaint.strokeWidth = if (isThumb) 2.3f * dens else 1.25f * dens
            tickPaint.color = if (isThumb) accentColor else Color.argb(if (major) 215 else 135, 255, 255, 255)
            canvas.drawLine(tx, cy - halfH, tx, cy + halfH, tickPaint)
        }
    }
}

// ─────────────── Pro Telemetry Readout Bar (ISO • SS • EV • MF • WB) ───────────────
class CameraTelemetryBarView(
    context: android.content.Context,
    private val onParamSelected: (String) -> Unit
) : LinearLayout(context) {
    private val dens = resources.displayMetrics.density
    private val cells = linkedMapOf<String, Pair<TextView, TextView>>()
    private val containers = linkedMapOf<String, LinearLayout>()
    var selectedParam: String = "EV"
        private set

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        layoutDirection = LAYOUT_DIRECTION_LTR
        setBackgroundColor(Color.argb(196, 8, 10, 14))
        setPadding((10f * dens).roundToInt(), (5f * dens).roundToInt(), (10f * dens).roundToInt(), (5f * dens).roundToInt())

        val keys = listOf("ISO", "SS", "EV", "MF", "WB")
        for (k in keys) {
            val col = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                setPadding((8f * dens).roundToInt(), (3f * dens).roundToInt(), (8f * dens).roundToInt(), (3f * dens).roundToInt())
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleTv = TextView(context).apply {
                text = k
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((6f * dens).roundToInt(), (1f * dens).roundToInt(), (6f * dens).roundToInt(), (1f * dens).roundToInt())
            }
            val valTv = TextView(context).apply {
                text = "--"
                setTextColor(Color.argb(210, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                gravity = Gravity.CENTER
            }
            col.addView(titleTv)
            col.addView(valTv)
            col.setOnClickListener {
                selectedParam = k
                updateSelectionStyles()
                onParamSelected(k)
            }
            cells[k] = titleTv to valTv
            containers[k] = col
            addView(col)
        }
        updateSelectionStyles()
    }

    fun selectParam(k: String) {
        selectedParam = k
        updateSelectionStyles()
    }

    private fun updateSelectionStyles() {
        for ((k, pair) in cells) {
            val active = (k == selectedParam)
            if (active) {
                pair.first.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 5f * dens
                    setColor(Color.TRANSPARENT)
                    setStroke((1.3f * dens).roundToInt(), 0xFF34D399.toInt())
                }
                pair.first.setTextColor(0xFF34D399.toInt())
                pair.second.setTextColor(0xFF34D399.toInt())
            } else {
                pair.first.background = null
                pair.first.setTextColor(Color.WHITE)
                pair.second.setTextColor(Color.argb(215, 255, 255, 255))
            }
        }
    }

    fun updateTelemetry(t: CameraTelemetry) {
        cells["ISO"]?.second?.text = t.formattedIso()
        cells["SS"]?.second?.text = t.formattedShutter()
        cells["EV"]?.second?.text = t.formattedEv()
        cells["MF"]?.second?.text = t.formattedFocus()
        cells["WB"]?.second?.text = "${t.manualWbKelvin ?: t.wbKelvin}K"
    }
}

// ─────────────── iOS 26 Liquid Glass Controls Drawer (Image 2 Exact Sheet!) ───────────────
class CameraControlsDrawerView(
    context: android.content.Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val onStateChanged: () -> Unit,
    private val onFormatChanged: () -> Unit,
    private val onRequestClose: () -> Unit
) : FrameLayout(context) {
    private val dens = resources.displayMetrics.density
    private val glass = LiquidGlassCardHelper(
        backdrop = backdrop, perf = perf,
        radiusDp = 32f, bezelDp = 22f, thickDp = 17f, ior = 1.50f,
        shadowInt = 0f, innerShadow = 0f,
        useBlurredBackdrop = true, crystalGlassMode = false,
        clockInnerOp = 1.0f, clockInnerThick = 0.34f, clockInnerAngleDeg = 55f, clockInnerFade = 0.9f, clockInnerColor = Color.WHITE
    )
    private val loc = IntArray(2)
    private val hostLoc = IntArray(2)
    var hostViewProvider: (() -> View?)? = null

    private var settings: CameraSettingsStore? = null
    private var openFrac = 0f
    private var anim: ValueAnimator? = null
    var isDrawerOpen = false
        private set

    private val styleRow: HorizontalScrollView
    private val styleChipsWrap: LinearLayout
    private val gridTiles = mutableListOf<DrawerTile>()

    init {
        setWillNotDraw(false)
        visibility = GONE
        alpha = 0f
        isClickable = true
        clipChildren = false
        clipToPadding = false

        val rootCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((14f * dens).roundToInt(), (16f * dens).roundToInt(), (14f * dens).roundToInt(), (16f * dens).roundToInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        // Top grip pill
        rootCol.addView(View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.argb(120, 255, 255, 255))
                cornerRadius = 99f
            }
            layoutParams = LinearLayout.LayoutParams((40f * dens).roundToInt(), (4f * dens).roundToInt()).apply {
                bottomMargin = (14f * dens).roundToInt()
            }
        })

        // 3x3 Grid mirroring Image 2 (FLASH, AI FUSION, TIMER, EXPOSURE/EV, STYLES, ASPECT, GRID, HISTOGRAM, FORMAT)
        val keys = listOf(
            "flash" to "FLASH",
            "ai" to "AI PHOTONIC",
            "timer" to "TIMER",
            "aspect" to "ASPECT",
            "grid" to "GRID",
            "hist" to "HISTOGRAM",
            "pro" to "PRO DIALS",
            "format" to "FORMAT",
            "macro" to "MACRO"
        )
        for (rowIdx in 0 until 3) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutDirection = LAYOUT_DIRECTION_LTR
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (10f * dens).roundToInt()
                }
            }
            for (colIdx in 0 until 3) {
                val (key, label) = keys[rowIdx * 3 + colIdx]
                val tile = DrawerTile(context, key, label) { handleTileTap(key) }
                tile.layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                gridTiles.add(tile)
                row.addView(tile)
            }
            rootCol.addView(row)
        }

        // Photographic Styles strip inside Drawer
        val styleLbl = TextView(context).apply {
            text = "الألوان والأنماط (Apple Photographic Styles)"
            setTextColor(Color.argb(205, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (2f * dens).roundToInt()
                bottomMargin = (8f * dens).roundToInt()
            }
        }
        rootCol.addView(styleLbl)

        styleChipsWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
        }
        styleRow = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(styleChipsWrap)
        }
        rootCol.addView(styleRow)
        addView(rootCol)
    }

    fun bindSettings(s: CameraSettingsStore) {
        settings = s
        rebuildStyleChips()
        syncTiles()
    }

    fun open() {
        if (isDrawerOpen) return
        isDrawerOpen = true
        visibility = VISIBLE
        syncTiles()
        rebuildStyleChips()
        anim?.cancel()
        anim = ValueAnimator.ofFloat(openFrac, 1f).apply {
            duration = 360L
            interpolator = OvershootInterpolator(1.25f)
            addUpdateListener { a ->
                openFrac = a.animatedValue as Float
                alpha = openFrac.coerceIn(0f, 1f)
                translationY = (1f - openFrac) * 44f * dens
                scaleX = 0.94f + 0.06f * openFrac
                scaleY = 0.94f + 0.06f * openFrac
                invalidate()
            }
            start()
        }
    }

    fun close() {
        if (!isDrawerOpen) return
        isDrawerOpen = false
        anim?.cancel()
        anim = ValueAnimator.ofFloat(openFrac, 0f).apply {
            duration = 220L
            addUpdateListener { a ->
                openFrac = a.animatedValue as Float
                alpha = openFrac.coerceIn(0f, 1f)
                translationY = (1f - openFrac) * 32f * dens
                if (openFrac <= 0.01f) visibility = GONE
                invalidate()
            }
            start()
        }
    }

    private fun handleTileTap(key: String) {
        val s = settings ?: return
        when (key) {
            "flash" -> s.flash = CameraFlashMode.entries[(s.flash.ordinal + 1) % CameraFlashMode.entries.size]
            "ai" -> s.aiEnabled = !s.aiEnabled
            "timer" -> s.timerSec = when (s.timerSec) { 0 -> 3; 3 -> 10; else -> 0 }
            "aspect" -> s.aspect = CameraAspect.entries[(s.aspect.ordinal + 1) % CameraAspect.entries.size]
            "grid" -> s.gridEnabled = !s.gridEnabled
            "hist" -> s.histogramEnabled = !s.histogramEnabled
            "pro" -> s.proTelemetryOpen = !s.proTelemetryOpen
            "macro" -> s.macroEnabled = !s.macroEnabled
            "format" -> {
                s.format = CameraFormat.entries[(s.format.ordinal + 1) % CameraFormat.entries.size]
                s.save()
                syncTiles()
                onFormatChanged()
                onStateChanged()
                return
            }
        }
        s.save()
        syncTiles()
        onStateChanged()
    }

    fun syncTiles() {
        val s = settings ?: return
        for (t in gridTiles) {
            when (t.key) {
                "flash" -> t.setState(s.flash != CameraFlashMode.OFF, s.flash.label)
                "ai" -> t.setState(s.aiEnabled, if (s.aiEnabled) "مفعّل" else "إيقاف")
                "timer" -> t.setState(s.timerSec > 0, if (s.timerSec == 0) "إيقاف" else "${s.timerSec}s")
                "aspect" -> t.setState(true, s.aspect.label)
                "grid" -> t.setState(s.gridEnabled, if (s.gridEnabled) "تشغيل" else "إيقاف")
                "hist" -> t.setState(s.histogramEnabled, if (s.histogramEnabled) "تشغيل" else "إيقاف")
                "pro" -> t.setState(s.proTelemetryOpen, if (s.proTelemetryOpen) "مفتوح" else "مخفي")
                "format" -> t.setState(s.format != CameraFormat.JPEG_24, "${s.format.badge}${s.format.sub}")
                "macro" -> t.setState(s.macroEnabled, if (s.macroEnabled) "ماكرو" else "تلقائي")
            }
        }
    }

    private fun rebuildStyleChips() {
        val s = settings ?: return
        styleChipsWrap.removeAllViews()
        for (st in PhotographicStyle.entries) {
            val active = (s.style == st)
            val chip = TextView(context).apply {
                text = st.arTitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(if (active) Color.BLACK else Color.WHITE)
                setPadding((13f * dens).roundToInt(), (7f * dens).roundToInt(), (13f * dens).roundToInt(), (7f * dens).roundToInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 999f
                    setColor(if (active) 0xFFFFD60A.toInt() else Color.argb(56, 255, 255, 255))
                    if (!active) setStroke((0.8f * dens).roundToInt(), Color.argb(85, 255, 255, 255))
                }
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = (7f * dens).roundToInt()
                }
                setOnClickListener {
                    s.style = st
                    s.save()
                    rebuildStyleChips()
                    onStateChanged()
                }
            }
            styleChipsWrap.addView(chip)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return
        val host = hostViewProvider?.invoke()
        getLocationInWindow(loc)
        host?.getLocationInWindow(hostLoc)
        val ox = (loc[0] - hostLoc[0]).toFloat()
        val oy = (loc[1] - hostLoc[1]).toFloat()
        glass.drawRect(this, canvas, Color.argb(92, 18, 20, 26), 0f, 0f, w, h, 32f * dens, ox, oy)
    }

    private inner class DrawerTile(
        context: android.content.Context,
        val key: String,
        title: String,
        onTap: () -> Unit
    ) : LinearLayout(context) {
        private val badgeView: View
        private val subTv: TextView
        private var isOn = false
        private var valueStr = ""
        private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 1.7f * dens
        }
        private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glyphTextP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = 11.5f * dens
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding((4f * dens).roundToInt(), (4f * dens).roundToInt(), (4f * dens).roundToInt(), (4f * dens).roundToInt())

            val circleSz = (48f * dens).roundToInt()
            badgeView = object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    val cx = width * 0.5f
                    val cy = height * 0.5f
                    val r = min(cx, cy) - 1f * dens
                    fillP.color = if (isOn) Color.argb(128, 255, 255, 255) else Color.argb(42, 0, 0, 0)
                    canvas.drawCircle(cx, cy, r, fillP)
                    strokeP.color = Color.argb(if (isOn) 170 else 65, 255, 255, 255)
                    strokeP.strokeWidth = 0.9f * dens
                    canvas.drawCircle(cx, cy, r, strokeP)

                    val col = if (isOn && key in listOf("ai", "flash", "macro", "format")) 0xFFFFD60A.toInt() else if (isOn) Color.BLACK else Color.WHITE
                    strokeP.color = col
                    strokeP.strokeWidth = 1.75f * dens
                    fillP.color = col
                    glyphTextP.color = col

                    when (key) {
                        "flash" -> {
                            val b = Path().apply {
                                moveTo(cx + 1.5f * dens, cy - 7f * dens)
                                lineTo(cx - 4.5f * dens, cy + 0.5f * dens)
                                lineTo(cx, cy + 0.5f * dens)
                                lineTo(cx - 1.5f * dens, cy + 7f * dens)
                                lineTo(cx + 4.5f * dens, cy - 0.5f * dens)
                                lineTo(cx, cy - 0.5f * dens)
                                close()
                            }
                            canvas.drawPath(b, fillP)
                        }
                        "ai" -> canvas.drawText("AI", cx, cy + 4.2f * dens, glyphTextP)
                        "timer" -> {
                            canvas.drawCircle(cx, cy + 1f * dens, 6.5f * dens, strokeP)
                            canvas.drawLine(cx, cy + 1f * dens, cx + 3f * dens, cy - 2f * dens, strokeP)
                            canvas.drawLine(cx - 2.5f * dens, cy - 7.5f * dens, cx + 2.5f * dens, cy - 7.5f * dens, strokeP)
                        }
                        "aspect" -> {
                            canvas.drawRoundRect(cx - 8f * dens, cy - 6f * dens, cx + 8f * dens, cy + 6f * dens, 2f * dens, 2f * dens, strokeP)
                            glyphTextP.textSize = 8.5f * dens
                            canvas.drawText(valueStr, cx, cy + 3.2f * dens, glyphTextP)
                            glyphTextP.textSize = 11.5f * dens
                        }
                        "grid" -> {
                            val d = 3.2f * dens
                            val e = 7.5f * dens
                            canvas.drawLine(cx - d, cy - e, cx - d, cy + e, strokeP)
                            canvas.drawLine(cx + d, cy - e, cx + d, cy + e, strokeP)
                            canvas.drawLine(cx - e, cy - d, cx + e, cy - d, strokeP)
                            canvas.drawLine(cx - e, cy + d, cx + e, cy + d, strokeP)
                        }
                        "hist" -> {
                            val hs = floatArrayOf(5f, 10f, 7f, 11.5f)
                            for (i in hs.indices) {
                                val x0 = cx - 6.8f * dens + i * 3.8f * dens
                                canvas.drawRect(x0, cy + 5.5f * dens - hs[i] * dens, x0 + 2.4f * dens, cy + 5.5f * dens, fillP)
                            }
                        }
                        "pro" -> canvas.drawText("PRO", cx, cy + 4f * dens, glyphTextP)
                        "format" -> canvas.drawText("RAW", cx, cy + 4f * dens, glyphTextP)
                        "macro" -> {
                            canvas.drawLine(cx, cy + 1f * dens, cx, cy + 7f * dens, strokeP)
                            canvas.drawArc(cx - 4.2f * dens, cy - 5f * dens, cx + 4.2f * dens, cy + 2.5f * dens, 0f, 180f, false, strokeP)
                        }
                    }
                }
            }.apply {
                layoutParams = LayoutParams(circleSz, circleSz).apply { bottomMargin = (4f * dens).roundToInt() }
            }
            val titleTv = TextView(context).apply {
                text = title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            subTv = TextView(context).apply {
                text = ""
                setTextColor(Color.argb(190, 255, 255, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                gravity = Gravity.CENTER
            }
            addView(badgeView)
            addView(titleTv)
            addView(subTv)
            setOnClickListener {
                badgeView.animate().scaleX(0.86f).scaleY(0.86f).setDuration(80L).withEndAction {
                    badgeView.animate().scaleX(1f).scaleY(1f).setDuration(220L).setInterpolator(OvershootInterpolator(1.8f)).start()
                }.start()
                onTap()
            }
        }

        fun setState(active: Boolean, subText: String) {
            isOn = active
            valueStr = subText
            subTv.text = subText
            subTv.setTextColor(if (active) 0xFFFFD60A.toInt() else Color.argb(175, 255, 255, 255))
            badgeView.invalidate()
        }
    }
}

// ─────────────── Liquid Glass Shutter Button with Multi-Frame Fusion Ring ───────────────
class CameraShutterButtonView(
    context: android.content.Context,
    private val onShoot: () -> Unit
) : View(context) {
    private val dens = resources.displayMetrics.density
    private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * dens
        color = Color.WHITE
    }
    private val discP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val procP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.5f * dens
        color = 0xFFFFD60A.toInt()
    }
    private var pressScale = 1f
    private var processing = false
    private var sweepAngle = 0f
    private var procAnim: ValueAnimator? = null

    init {
        isClickable = true
        setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressScale = 0.88f
                    invalidate()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    pressScale = 1f
                    invalidate()
                    onShoot()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pressScale = 1f
                    invalidate()
                    true
                }
                else -> false
            }
        }
    }

    fun setProcessing(busy: Boolean) {
        if (processing == busy) return
        processing = busy
        procAnim?.cancel()
        if (busy) {
            procAnim = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 750L
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { a ->
                    sweepAngle = a.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val rOuter = min(cx, cy) - 3f * dens
        if (rOuter <= 4f) return
        canvas.drawCircle(cx, cy, rOuter, ringP)
        if (processing) {
            canvas.drawArc(cx - rOuter, cy - rOuter, cx + rOuter, cy + rOuter, sweepAngle - 90f, 110f, false, procP)
        }
        val rInner = (rOuter - 6.5f * dens) * pressScale
        canvas.drawCircle(cx, cy, rInner, discP)
    }
}

// ─────────────── Liquid Glass Photo Viewer + Press-and-Hold Before/After AI Compare ───────────────
class CameraPhotoViewerOverlay(
    context: android.content.Context,
    backdrop: LiquidGlassShaders.BackdropState,
    perf: PerfMonitor,
    private val onShare: (CapturedPhotoRecord) -> Unit,
    private val onSetWallpaper: (CapturedPhotoRecord) -> Unit,
    private val onDelete: (CapturedPhotoRecord) -> Unit,
    private val onClosed: () -> Unit
) : FrameLayout(context) {
    private val dens = resources.displayMetrics.density
    private var curRecord: CapturedPhotoRecord? = null
    private var showingBeforeRaw = false

    private val photoCanvas: PhotoZoomView
    private val compareBadge: TextView
    private val metaTv: TextView
    private val closeBtn: CameraGlassCircleBtn

    var isOpen = false
        private set

    init {
        visibility = GONE
        setBackgroundColor(Color.argb(248, 6, 8, 12))
        isClickable = true

        photoCanvas = PhotoZoomView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(photoCanvas)

        // Top Bar
        val topBar = FrameLayout(context).apply {
            setPadding((14f * dens).roundToInt(), (42f * dens).roundToInt(), (14f * dens).roundToInt(), (10f * dens).roundToInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP)
        }
        closeBtn = CameraGlassCircleBtn(context, "close", backdrop, perf) { close() }.apply {
            val sz = (40f * dens).roundToInt()
            layoutParams = LayoutParams(sz, sz, Gravity.START or Gravity.CENTER_VERTICAL)
            hostViewProvider = { this@CameraPhotoViewerOverlay }
        }
        compareBadge = TextView(context).apply {
            text = "AI PHOTONIC • اضغط مطولاً للمقارنة"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding((12f * dens).roundToInt(), (6f * dens).roundToInt(), (12f * dens).roundToInt(), (6f * dens).roundToInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 999f
                setColor(Color.argb(145, 22, 26, 36))
                setStroke((0.8f * dens).roundToInt(), Color.argb(105, 255, 255, 255))
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        topBar.addView(closeBtn)
        topBar.addView(compareBadge)
        addView(topBar)

        // Bottom Glass Action Deck
        val botDeck = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((16f * dens).roundToInt(), (12f * dens).roundToInt(), (16f * dens).roundToInt(), (28f * dens).roundToInt())
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(215, 0, 0, 0), Color.TRANSPARENT)
            )
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        }
        metaTv = TextView(context).apply {
            setTextColor(Color.argb(215, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (10f * dens).roundToInt()
            }
        }
        val actRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        fun makeActionBtn(label: String, tint: Int, onClick: () -> Unit): TextView {
            return TextView(context).apply {
                text = label
                setTextColor(tint)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((14f * dens).roundToInt(), (10f * dens).roundToInt(), (14f * dens).roundToInt(), (10f * dens).roundToInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 999f
                    setColor(Color.argb(115, 32, 36, 48))
                    setStroke((0.8f * dens).roundToInt(), Color.argb(95, 255, 255, 255))
                }
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = (5f * dens).roundToInt()
                    marginEnd = (5f * dens).roundToInt()
                }
                setOnClickListener { onClick() }
            }
        }
        actRow.addView(makeActionBtn("مشاركة", Color.WHITE) { curRecord?.let(onShare) })
        actRow.addView(makeActionBtn("تعيين كخلفية القفل", 0xFFFFD60A.toInt()) { curRecord?.let(onSetWallpaper) })
        actRow.addView(makeActionBtn("حذف", 0xFFFF6961.toInt()) {
            curRecord?.let { rec ->
                onDelete(rec)
                close()
            }
        })
        botDeck.addView(metaTv)
        botDeck.addView(actRow)
        addView(botDeck)
    }

    fun open(rec: CapturedPhotoRecord) {
        curRecord = rec
        showingBeforeRaw = false
        isOpen = true
        photoCanvas.setBitmap(rec.enhancedPreviewBmp)
        val mp = (rec.width * rec.height) / 1_000_000f
        val rawNote = if (rec.rawSaved) " • +DNG RAW" else ""
        val subjNote = if (rec.subjectUsed) " • عزل AI" else ""
        val aiNote = if (rec.aiSummary.isNotBlank()) "\n${rec.aiSummary}" else ""
        metaTv.text = String.format(
            java.util.Locale.US,
            "%.1fMP • %s • %s • ISO %d • %s%s%s%s",
            mp, rec.lensLabel, rec.shutterText, rec.iso, rec.styleLabel, subjNote, rawNote, aiNote
        )
        updateCompareBadge()
        visibility = VISIBLE
        alpha = 0f
        animate().alpha(1f).setDuration(220L).start()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        animate().alpha(0f).setDuration(180L).withEndAction {
            visibility = GONE
            onClosed()
        }.start()
    }

    private fun updateCompareBadge() {
        if (showingBeforeRaw) {
            compareBadge.text = "الصورة الأصلية (قبل المعالجة)"
            compareBadge.setTextColor(0xFFFFD60A.toInt())
        } else {
            val rec = curRecord
            compareBadge.text = if (rec?.aiApplied == true) "AI PHOTONIC • اضغط مطولاً للمقارنة" else "الصورة الملتقطة"
            compareBadge.setTextColor(Color.WHITE)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private inner class PhotoZoomView(context: android.content.Context) : View(context) {
        private var bmp: Bitmap? = null
        private val mat = Matrix()
        private var curScale = 1f
        private var panX = 0f
        private var panY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var downX = 0f
        private var downY = 0f
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var moved = false
        private val holdCompare = Runnable {
            val rec = curRecord ?: return@Runnable
            if (!moved) {
                showingBeforeRaw = true
                bmp = rec.rawCompareBmp
                updateCompareBadge()
                invalidate()
            }
        }
        private val scaleDet = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                curScale = (curScale * detector.scaleFactor).coerceIn(1f, 5f)
                if (curScale <= 1.02f) { panX = 0f; panY = 0f }
                invalidate()
                return true
            }
        })

        fun setBitmap(b: Bitmap) {
            bmp = b
            curScale = 1f
            panX = 0f
            panY = 0f
            invalidate()
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            scaleDet.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y
                    lastX = ev.x; lastY = ev.y
                    moved = false
                    postDelayed(holdCompare, 140L)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(ev.x - downX, ev.y - downY) > touchSlop) {
                        moved = true
                        removeCallbacks(holdCompare)
                    }
                    if (!scaleDet.isInProgress && curScale > 1.02f) {
                        panX += ev.x - lastX
                        panY += ev.y - lastY
                        invalidate()
                    }
                    lastX = ev.x; lastY = ev.y
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(holdCompare)
                    if (showingBeforeRaw) {
                        showingBeforeRaw = false
                        curRecord?.let { bmp = it.enhancedPreviewBmp }
                        updateCompareBadge()
                        invalidate()
                    }
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        private fun hypot(dx: Float, dy: Float): Float = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()

        override fun onDraw(canvas: Canvas) {
            val b = bmp ?: return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val fit = min(w / b.width, h / b.height) * curScale
            mat.reset()
            mat.setScale(fit, fit)
            mat.postTranslate((w - b.width * fit) * 0.5f + panX, (h - b.height * fit) * 0.5f + panY)
            canvas.drawBitmap(b, mat, null)
        }
    }
}
