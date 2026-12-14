package com.oclock.liquidglass

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

class ClockGlassView(
    context: Context,
    private val renderer: ClockGlyphRenderer,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor
) : View(context) {

    companion object {
        /**
         * Process-global monotonic version shared with C++ `g_latest_version` so recreating
         * [MainActivity] after leaving the lock screen never resets version to 0 and cancels
         * its own Liquid Glass field build.
         */
        private val globalApplyVersion = AtomicLong(0L)
        private const val MAX_RENDER_RETRIES = 3

        @Volatile private var lastArtifact: ClockArtifact? = null
        @Volatile private var lastArtifactMinuteKey: String = ""
        @Volatile private var lastArtifactFont: String = ""
        @Volatile private var lastArtifactLayout: String = ""

        fun peekLastArtifact(minuteKey: String, font: String, layout: String): ClockArtifact? {
            val art = lastArtifact ?: return null
            if (art.alphaBmp.isRecycled || art.fieldBmp.isRecycled) return null
            if (lastArtifactMinuteKey != minuteKey || lastArtifactFont != font || lastArtifactLayout != layout) return null
            return art
        }

        fun clearCachedArtifact() {
            lastArtifact = null
            lastArtifactMinuteKey = ""
            lastArtifactFont = ""
            lastArtifactLayout = ""
        }
    }

    var activeArtifact: ClockArtifact? = null
        private set

    var colors: AdaptiveColors? = null
    var config: LockConfig = LockConfig()
    var liveGlassModeOverride: Float? = null
    var previewScaleX: Float = 1f
    var previewScaleY: Float = 1f
    var pullOffsetYPx: Float = 0f

    private var clockShader: RuntimeShader? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fallbackTextPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val fallbackMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var cachedFallbackTint: Int = Int.MIN_VALUE
    private val dstRect = RectF()
    private var cpuFallbackBmp: Bitmap? = null
    private var cpuFallbackKey: String = ""

    private var lastCommittedSize = 172f
    private var lastCommittedSx = 1.0f
    private var lastCommittedSy = 1.22f
    private var lastCommittedFont = ""
    private var lastMinuteKey = ""
    private var committedBootKey = ""
    private var committedAvailHDp = 0f
    private var inFlightBootKey = ""
    private var inFlightAvailHDp = 0f
    private var pendingRetryRunnable: Runnable? = null
    @Volatile
    private var latestScheduledSeq = 0L
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    // Silky, zero-jump iOS-style optical cross-dissolve when switching clock fonts
    private val fontEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private var fontChangeRequested = false
    private var fontCrossAnim: ValueAnimator? = null
    private var fontInAlpha = 1f
    private var ghostView: ClockGhostView? = null

    private var hostWDp = 390f
    private var availableHDp = 400f
    private var onArtifactCommitted: ((ClockArtifact, Boolean) -> Unit)? = null
    private var onArtifactRecoveryNeeded: (() -> Unit)? = null
    private var recoveryPosted = false

    private fun requestArtifactRecoveryOnce() {
        if (recoveryPosted || inFlightBootKey.isNotEmpty() || worker.isShutdown) return
        val cb = onArtifactRecoveryNeeded ?: return
        recoveryPosted = true
        mainHandler.post {
            recoveryPosted = false
            val cur = activeArtifact
            if (!worker.isShutdown && inFlightBootKey.isEmpty() &&
                (cur == null || cur.alphaBmp.isRecycled || cur.fieldBmp.isRecycled)
            ) {
                cb.invoke()
            }
        }
    }

    init {
        if (Build.VERSION.SDK_INT >= 33) {
            clockShader = runCatching { LiquidGlassShaders.createClockShader() }.getOrNull()
        }
    }

    fun attachGhostView(ghost: ClockGhostView) {
        ghostView = ghost
    }

    fun setOnArtifactCommitted(cb: ((ClockArtifact, Boolean) -> Unit)?) {
        onArtifactCommitted = cb
    }

    fun setOnArtifactRecoveryNeeded(cb: (() -> Unit)?) {
        onArtifactRecoveryNeeded = cb
    }

    fun isArtifactHealthy(cfg: LockConfig = config): Boolean {
        val art = activeArtifact ?: return false
        if (art.alphaBmp.isRecycled || art.fieldBmp.isRecycled) return false
        if (art.isDraft) return false
        val minuteKey = currentTimeLines(cfg).joinToString("|")
        return art.minuteKey == minuteKey && lastCommittedFont == cfg.font
    }

    /** Ensure GPU AGSL shader exists on API 33+ after returning from background / EGL restore. */
    fun ensureGpuShaderReady() {
        if (Build.VERSION.SDK_INT >= 33 && clockShader == null) {
            clockShader = runCatching { LiquidGlassShaders.createClockShader() }.getOrNull()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureGpuShaderReady()
        val art = activeArtifact
        if ((art == null || art.alphaBmp.isRecycled || art.fieldBmp.isRecycled) && inFlightBootKey.isEmpty()) {
            onArtifactRecoveryNeeded?.invoke()
        }
    }

    fun committedSize(): Float = lastCommittedSize
    fun committedSx(): Float = lastCommittedSx
    fun committedSy(): Float = lastCommittedSy

    fun beginFontTransition() {
        fontChangeRequested = true
    }

    /** Clears committed boot/in-flight keys so the next render rebuilds cleanly while keeping the current artifact visible. */
    fun resetCommittedBootKey() {
        committedBootKey = ""
        inFlightBootKey = ""
        cpuFallbackBmp = null
        cpuFallbackKey = ""
    }

    val isBuildingArtifact: Boolean get() = inFlightBootKey.isNotEmpty()

    fun previewGeometry(cfg: LockConfig, maxW: Float, maxH: Float) {
        val art = activeArtifact ?: return
        // Configured size is the baseline, NOT art.sizeDp (which already includes fit).
        val (x, y) = ClockStyleMath.previewScale(cfg.size, cfg.sx, cfg.sy, committedSize(), committedSx(),
            committedSy(), art.textWDp, art.textHDp, maxW, maxH)
        updatePreviewTransform(x, y)
    }

    fun updatePreviewTransform(sx: Float, sy: Float) {
        previewScaleX = sx
        previewScaleY = sy
        pivotX = when (config.clockAlignment) {
            "left" -> 0f
            "right" -> width.toFloat()
            else -> width * 0.5f
        }
        pivotY = 0f
        scaleX = sx
        scaleY = sy
        invalidate()
    }

    fun clearPreviewTransform() {
        previewScaleX = 1f
        previewScaleY = 1f
        scaleX = 1f
        scaleY = 1f
        invalidate()
    }

    private fun commitArtifactOnUi(art: ClockArtifact, snapCfg: LockConfig, bootKey: String, availH: Float) {
        val prevArt = activeArtifact
        val isFontSwitch = prevArt != null && prevArt !== art &&
            (fontChangeRequested || (lastCommittedFont.isNotEmpty() && lastCommittedFont != snapCfg.font))

        activeArtifact = art
        lastMinuteKey = art.minuteKey
        if (!art.alphaBmp.isRecycled && !art.fieldBmp.isRecycled) {
            lastArtifact = art
            lastArtifactMinuteKey = art.minuteKey
            lastArtifactFont = snapCfg.font
            lastArtifactLayout = snapCfg.clockLayout
        }
        lastCommittedSize = snapCfg.size
        lastCommittedSx = snapCfg.sx
        lastCommittedSy = snapCfg.sy
        lastCommittedFont = snapCfg.font
        fontChangeRequested = false
        committedBootKey = bootKey
        committedAvailHDp = availH
        if (!art.isDraft && inFlightBootKey == bootKey) {
            inFlightBootKey = ""
        }
        previewScaleX = 1f
        previewScaleY = 1f
        scaleX = 1f
        scaleY = 1f

        val prevCpu = cpuFallbackBmp?.takeIf { prevArt != null && !it.isRecycled && it.width == prevArt.wPx && it.height == prevArt.hPx }
        cpuFallbackBmp = null
        cpuFallbackKey = ""

        if (isFontSwitch && prevArt != null) {
            fontCrossAnim?.cancel()
            val ghost = ghostView
            val cols = colors
            val ghostStartAlpha = fontInAlpha.coerceIn(0.25f, 1f)
            ghost?.showArtifact(prevArt, prevCpu, cols, config, ghostStartAlpha)
            fontInAlpha = 0f

            fontCrossAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 220L
                interpolator = fontEase
                var cancelled = false
                addUpdateListener { anim ->
                    val t = (anim.animatedValue as Float).coerceIn(0f, 1f)
                    fontInAlpha = t.pow(0.85f)
                    val outAlpha = ghostStartAlpha * (1f - t).pow(1.45f)
                    ghost?.updateAlpha(outAlpha)
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        if (cancelled) return
                        fontInAlpha = 1f
                        ghost?.clear()
                        invalidate()
                    }
                })
                start()
            }
        } else {
            fontCrossAnim?.cancel()
            fontInAlpha = 1f
            ghostView?.clear()
        }

        val dens = resources.displayMetrics.density
        val newW = (art.wDp * dens).roundToInt().coerceAtLeast(8)
        val newH = (art.hDp * dens).roundToInt().coerceAtLeast(8)
        if (prevArt == null || newW != measuredWidth || newH != measuredHeight) {
            requestLayout()
        }
        invalidate()
        onArtifactCommitted?.invoke(art, isFontSwitch)
    }

    fun scheduleRender(
        cfg: LockConfig,
        hostW: Float,
        availH: Float,
        force: Boolean = false
    ) {
        scheduleRenderInternal(cfg, hostW, availH, force, retryAttempt = 0)
    }

    private fun scheduleRenderInternal(
        cfg: LockConfig,
        hostW: Float,
        availH: Float,
        force: Boolean,
        retryAttempt: Int
    ) {
        if (worker.isShutdown) return
        config = cfg
        hostWDp = hostW
        availableHDp = availH
        val lines = currentTimeLines(cfg)
        val minuteKey = lines.joinToString("|")
        val bootKey = "outline4|${cfg.clockLayout}|${cfg.clockAlignment}|${cfg.clockStretch}|${cfg.font}|${"%.2f".format(cfg.size)}|${"%.3f".format(cfg.sx)}|${"%.3f".format(cfg.sy)}|${"%.1f".format(cfg.tracking)}|${hostW.roundToInt()}|${cfg.music}|${cfg.notifications}|$minuteKey"

        val rawArt = activeArtifact
        val curArt = if (rawArt != null && (rawArt.alphaBmp.isRecycled || rawArt.fieldBmp.isRecycled)) {
            activeArtifact = null
            committedBootKey = ""
            null
        } else rawArt

        if (curArt != null && !curArt.isDraft && committedBootKey == bootKey &&
            (!force || abs(committedAvailHDp - availH) < 18f)
        ) {
            if (previewScaleX != 1f || previewScaleY != 1f) clearPreviewTransform()
            return
        }
        if (inFlightBootKey == bootKey && retryAttempt == 0 && (!force || abs(inFlightAvailHDp - availH) < 18f)) {
            return
        }

        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null

        val dens = resources.displayMetrics.density
        val snapCfg = cfg.copy()

        // Zero-latency synchronous RAM cache hit (e.g. reopening after Back/finish)
        val memHit = renderer.peekFastMemoryArtifact(lines, snapCfg, hostW, availH, dens)
        if (memHit != null && !memHit.alphaBmp.isRecycled && !memHit.fieldBmp.isRecycled) {
            inFlightBootKey = ""
            ++latestScheduledSeq
            commitArtifactOnUi(memHit, snapCfg, bootKey, availH)
            return
        }

        // Warm reopen safety net: keep the last committed full-quality artifact visible synchronously
        // while the exact match builds (matching minute/font/layout).
        if (curArt == null) {
            val warmArt = peekLastArtifact(minuteKey, snapCfg.font, snapCfg.clockLayout)
            if (warmArt != null) {
                activeArtifact = warmArt
                lastMinuteKey = warmArt.minuteKey
                lastCommittedFont = snapCfg.font
                requestLayout()
                invalidate()
            } else {
                // Re-measure immediately against exact estimated geometry so onMeasure never sits at 260×210dp.
                requestLayout()
            }
        }

        val needFastBootstrap = curArt == null || minuteKey != lastMinuteKey || committedBootKey != bootKey
        inFlightBootKey = bootKey
        inFlightAvailHDp = availH
        val seq = ++latestScheduledSeq
        val ver = globalApplyVersion.incrementAndGet()
        NativeGlass.setLatestVersion(ver)

        try {
            worker.execute {
                var finishedCleanly = false
                try {
                    if (seq != latestScheduledSeq) {
                        finishedCleanly = true
                        return@execute
                    }

                    val ramArt = renderer.peekCachedArtifact(lines, snapCfg, hostW, availH, dens)
                    if (ramArt != null && !ramArt.alphaBmp.isRecycled && !ramArt.fieldBmp.isRecycled) {
                        perf.setCacheBytes(renderer.getCacheBytes())
                        finishedCleanly = true
                        mainHandler.post {
                            if (seq != latestScheduledSeq) return@post
                            commitArtifactOnUi(ramArt, snapCfg, bootKey, availH)
                        }
                        return@execute
                    }

                    if (needFastBootstrap) {
                        val bootArt = renderer.tryLoadBootArtifact(bootKey)
                        if (bootArt != null && !bootArt.alphaBmp.isRecycled && !bootArt.fieldBmp.isRecycled) {
                            perf.setCacheBytes(renderer.getCacheBytes())
                            finishedCleanly = true
                            mainHandler.post {
                                if (seq != latestScheduledSeq) return@post
                                commitArtifactOnUi(bootArt, snapCfg, bootKey, availH)
                            }
                            return@execute
                        }

                        // Stage 1: ultra-fast (~15-25ms) Liquid Glass draft so clock appears immediately
                        val draftArt = try {
                            renderer.buildArtifact(lines, snapCfg, hostW, availH, dens, ver, ssOverride = 1.25f)
                        } catch (_: OutOfMemoryError) {
                            renderer.clearTransientGlyphs()
                            runCatching {
                                renderer.buildArtifact(lines, snapCfg, hostW, availH, dens, ver, ssOverride = 1.0f)
                            }.getOrNull()
                        }
                        if (draftArt != null && seq == latestScheduledSeq) {
                            mainHandler.post {
                                if (seq != latestScheduledSeq) return@post
                                commitArtifactOnUi(draftArt, snapCfg, bootKey, availH)
                            }
                        }
                        if (seq != latestScheduledSeq) {
                            finishedCleanly = true
                            return@execute
                        }
                    }

                    // Stage 2: full native-resolution Liquid Glass (with low-res Liquid Glass OOM recovery)
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    val art = try {
                        renderer.buildArtifact(lines, snapCfg, hostW, availH, dens, ver, ssOverride = null)
                    } catch (_: OutOfMemoryError) {
                        renderer.clearTransientGlyphs()
                        runCatching {
                            renderer.buildArtifact(lines, snapCfg, hostW, availH, dens, ver, ssOverride = 1.2f)
                        }.getOrNull()
                    }
                    if (art == null) {
                        // Never stay stuck on the cold-start plain-text fallback if cancelled by a concurrent
                        // global version write during Activity recreation — retry cleanly with a fresh version.
                        mainHandler.post {
                            if (seq != latestScheduledSeq) return@post
                            inFlightBootKey = ""
                            if (retryAttempt < MAX_RENDER_RETRIES && !worker.isShutdown) {
                                val r = Runnable {
                                    pendingRetryRunnable = null
                                    if (!worker.isShutdown && seq == latestScheduledSeq) {
                                        scheduleRenderInternal(snapCfg, hostW, availH, force = true, retryAttempt = retryAttempt + 1)
                                    }
                                }
                                pendingRetryRunnable = r
                                mainHandler.postDelayed(r, 90L * (retryAttempt + 1))
                            }
                        }
                        finishedCleanly = true
                        return@execute
                    }
                    val elapsedMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
                    perf.recordWork("clockFieldCpp", elapsedMs)
                    perf.setCacheBytes(renderer.getCacheBytes())
                    finishedCleanly = true

                    mainHandler.post {
                        if (seq != latestScheduledSeq) return@post
                        commitArtifactOnUi(art, snapCfg, bootKey, availH)
                    }
                    if (seq == latestScheduledSeq) {
                        renderer.saveBootArtifact(bootKey, art)
                    }
                } catch (_: Throwable) {
                    mainHandler.post {
                        if (seq != latestScheduledSeq) return@post
                        inFlightBootKey = ""
                        if (retryAttempt < MAX_RENDER_RETRIES && !worker.isShutdown) {
                            val r = Runnable {
                                pendingRetryRunnable = null
                                if (!worker.isShutdown && seq == latestScheduledSeq) {
                                    scheduleRenderInternal(snapCfg, hostW, availH, force = true, retryAttempt = retryAttempt + 1)
                                }
                            }
                            pendingRetryRunnable = r
                            mainHandler.postDelayed(r, 120L * (retryAttempt + 1))
                        }
                    }
                } finally {
                    if (!finishedCleanly) {
                        mainHandler.post {
                            if (seq == latestScheduledSeq) inFlightBootKey = ""
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            inFlightBootKey = ""
        }
    }

    fun currentTimeLines(cfg: LockConfig): List<String> {
        val cal = Calendar.getInstance()
        return ClockStyleMath.timeLines(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE),
            cfg.hour24, cfg.leadingZero, cfg.clockLayout == "stacked")
    }

    fun shutdown() {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
        fontCrossAnim?.cancel()
        ghostView?.clear()
        worker.shutdownNow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dens = resources.displayMetrics.density
        val art = activeArtifact?.takeIf { !it.alphaBmp.isRecycled && !it.fieldBmp.isRecycled }
        if (art != null) {
            val w = (art.wDp * dens).roundToInt().coerceAtLeast(8)
            val h = (art.hDp * dens).roundToInt().coerceAtLeast(8)
            setMeasuredDimension(w, h)
            return
        }
        val est = renderer.estimateClockGeometry(currentTimeLines(config), config, hostWDp, availableHDp)
        val w = (est.wDp * dens).roundToInt().coerceAtLeast(8)
        val h = (est.hDp * dens).roundToInt().coerceAtLeast(8)
        setMeasuredDimension(w, h)
    }

    private fun drawColdStartFallback(canvas: Canvas) {
        val dstW = width.toFloat().coerceAtLeast(1f)
        val dstH = height.toFloat().coerceAtLeast(1f)
        // Soft translucent placeholder matched to the exact configured size, stretch, alignment,
        // and tracking so the user never sees a smaller misplaced solid-white text clock.
        val glassAlpha = if (config.clockGlassPreset) 112f else 196f
        val alphaByte = (fontInAlpha.coerceIn(0f, 1f) * glassAlpha).roundToInt()
        if (alphaByte <= 1) return
        val lines = currentTimeLines(config)
        if (lines.isEmpty()) return
        val dens = resources.displayMetrics.density
        val est = renderer.estimateClockGeometry(lines, config, hostWDp, availableHDp)
        val baseTint = colors?.clockTintTop ?: Color.WHITE
        val tint = Color.argb(alphaByte, Color.red(baseTint), Color.green(baseTint), Color.blue(baseTint))
        fallbackTextPaint.typeface = renderer.getTypeface(config.font)
        fallbackTextPaint.color = tint
        fallbackTextPaint.textSize = est.fittedSizeDp
        val capH = est.fittedSizeDp * est.capRatio
        val lineStep = capH * config.sy * 1.06f * dens
        val centerX = dstW * 0.5f
        val centerY = dstH * 0.5f
        val baseOffset = -est.refMidRel * est.fittedSizeDp
        for ((li, ln) in lines.withIndex()) {
            val advs = FloatArray(ln.length) { i -> fallbackTextPaint.measureText(ln[i].toString()) }
            val totalW = advs.sum() + max(0, ln.length - 1) * config.tracking
            val lineCenterY = centerY + (li - (lines.size - 1) * 0.5f) * lineStep
            var curX = ClockStyleMath.lineStart(totalW, est.maxLineWDp, config.clockAlignment)
            for (i in ln.indices) {
                val adv = advs[i]
                val cx = centerX + (curX + adv * 0.5f) * config.sx * dens
                curX += adv + config.tracking
                canvas.save()
                canvas.translate(cx, lineCenterY)
                canvas.scale(dens * config.sx, dens * config.sy)
                canvas.drawText(ln[i].toString(), 0f, baseOffset, fallbackTextPaint)
                canvas.restore()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val rawArt = activeArtifact
        val art = if (rawArt != null && (rawArt.alphaBmp.isRecycled || rawArt.fieldBmp.isRecycled)) {
            activeArtifact = null
            committedBootKey = ""
            null
        } else rawArt
        if (art == null) {
            requestArtifactRecoveryOnce()
            drawColdStartFallback(canvas)
            return
        }
        ensureGpuShaderReady()
        val cols = colors
        val dstW = width.toFloat().coerceAtLeast(1f)
        val dstH = height.toFloat().coerceAtLeast(1f)
        val alphaByte = (fontInAlpha.coerceIn(0f, 1f) * 255f).roundToInt()
        if (alphaByte <= 1) return
        val wallShader = backdrop.wallShader
        if (cols == null || wallShader == null) {
            if (!art.alphaBmp.isRecycled) {
                val baseTint = cols?.clockTintTop ?: Color.WHITE
                val tint = Color.rgb(Color.red(baseTint), Color.green(baseTint), Color.blue(baseTint))
                if (cachedFallbackTint != tint) {
                    cachedFallbackTint = tint
                    fallbackMaskPaint.colorFilter = android.graphics.PorterDuffColorFilter(tint, android.graphics.PorterDuff.Mode.SRC_IN)
                }
                fallbackMaskPaint.alpha = (alphaByte * (if (config.clockGlassPreset) 0.45f else 0.85f)).roundToInt()
                dstRect.set(0f, 0f, dstW, dstH)
                canvas.drawBitmap(art.alphaBmp, null, dstRect, fallbackMaskPaint)
                fallbackMaskPaint.alpha = 255
            } else {
                drawColdStartFallback(canvas)
            }
            return
        }
        val dens = resources.displayMetrics.density

        // Compute top-left in parent lock-screen coordinates (clockContainer.y already includes pullOffset)
        val originX = (parent as? View)?.x?.plus(x) ?: x
        val originY = (parent as? View)?.y?.plus(y) ?: y

        if (Build.VERSION.SDK_INT >= 33 && clockShader != null && art.fieldShader != null && art.alphaShader != null) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val sh = clockShader!!
            sh.setInputShader("uBackdrop", wallShader)
            sh.setInputShader("uBlurBackdrop", backdrop.blurredShader ?: wallShader)
            sh.setInputShader("uField", art.fieldShader)
            sh.setInputShader("uMask", art.alphaShader)
            sh.setFloatUniform("uClockOrigin", originX, originY)
            sh.setFloatUniform("uDstSize", dstW, dstH)
            sh.setFloatUniform("uClockScale", previewScaleX, previewScaleY)
            sh.setFloatUniform("uFieldSize", art.wPx.toFloat(), art.hPx.toFloat())
            val effMaxAbsPx = art.maxAbsCss * dens * (config.clockRefraction / 100f).coerceIn(0f, 1.5f)
            val glassAmt = (config.clockGlass / 100f).coerceIn(0f, 1f)
            val glassMode = (liveGlassModeOverride ?: if (config.clockGlassPreset) 1f else 0f).coerceIn(0f, 1f)
            val bevelWidth = (config.clockBevel / 100f).coerceIn(0f, 2.2f)
            sh.setFloatUniform("uMaxAbsPx", effMaxAbsPx)
            sh.setFloatUniform("uSS", art.ss)
            sh.setFloatUniform("uGlassAmt", glassAmt)
            sh.setFloatUniform("uGlassMode", glassMode)
            sh.setFloatUniform("uBevelWidth", bevelWidth)
            setColorUniform(sh, "uTintTop", cols.clockTintTop)
            setColorUniform(sh, "uTintBot", cols.clockTintBot)
            val shTop = Color.argb(
                (cols.clockShadowOp * 255f).roundToInt().coerceIn(0, 255),
                Color.red(cols.clockShadowTopColor),
                Color.green(cols.clockShadowTopColor),
                Color.blue(cols.clockShadowTopColor)
            )
            setColorUniform(sh, "uShadowTop", shTop)
            val innerCol = AppConstants.parseHexColor(config.innerColor, Color.WHITE)
            setColorUniform(sh, "uInnerColor", innerCol)
            sh.setFloatUniform("uInnerThick", config.innerThickness)
            sh.setFloatUniform("uInnerOp", (config.innerOpacity / 100f).coerceIn(0f, 1f))
            sh.setFloatUniform("uInnerFade", (config.innerFade / 100f).coerceIn(0f, 1f))
            val rad = Math.toRadians(config.innerAngle.toDouble())
            sh.setFloatUniform("uInnerDir", cos(rad).toFloat(), sin(rad).toFloat())

            paint.shader = sh
            paint.alpha = alphaByte
            canvas.drawRect(0f, 0f, dstW, dstH, paint)
            paint.alpha = 255
            paint.shader = null
            perf.recordWork("clockShaderDraw", (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
        } else {
            val wallBmp = backdrop.wallBitmap ?: return
            val effMaxAbsPx = art.maxAbsCss * dens * (config.clockRefraction / 100f).coerceIn(0f, 1.5f)
            val glassAmt = (config.clockGlass / 100f).coerceIn(0f, 1f)
            val glassMode = (liveGlassModeOverride ?: if (config.clockGlassPreset) 1f else 0f).coerceIn(0f, 1f)
            val bevelWidth = (config.clockBevel / 100f).coerceIn(0f, 2.2f)
            val key = "${backdrop.wallBitmap?.generationId}|${art.maskKey}|${originX.roundToInt()}|${originY.roundToInt()}|${cols.clockTintTop}|${cols.clockTintBot}|${config.innerOpacity}|${config.innerThickness}|${config.innerAngle}|${config.innerFade}|${config.innerColor}|${config.clockGlass}|${config.clockRefraction}|$glassMode|${config.clockBevel}"
            var out = cpuFallbackBmp?.takeIf { !it.isRecycled && it.width == art.wPx && it.height == art.hPx }
            if (out == null || cpuFallbackKey != key) {
                if (out == null) {
                    out = Bitmap.createBitmap(art.wPx, art.hPx, Bitmap.Config.ARGB_8888)
                    cpuFallbackBmp = out
                }
                val innerCol = AppConstants.parseHexColor(config.innerColor, Color.WHITE)
                NativeGlass.renderClockCpuFallback(
                    art.alphaBmp, art.fieldBmp, wallBmp, out,
                    originX, originY, dstW, dstH,
                    backdrop.wallLeft, backdrop.wallTop, backdrop.wallScaleX, backdrop.wallScaleY,
                    effMaxAbsPx, art.ss,
                    cols.clockTintTop, cols.clockTintBot, cols.clockShadowOp, cols.clockShadowTopColor,
                    innerCol, config.innerThickness, (config.innerOpacity / 100f).coerceIn(0f, 1f), config.innerAngle, (config.innerFade / 100f).coerceIn(0f, 1f),
                    glassAmt, glassMode, bevelWidth
                )
                cpuFallbackKey = key
            }
            paint.alpha = alphaByte
            dstRect.set(0f, 0f, dstW, dstH)
            canvas.drawBitmap(out, null, dstRect, paint)
            paint.alpha = 255
        }
    }

    @androidx.annotation.RequiresApi(33)
    private fun setColorUniform(shader: RuntimeShader, name: String, color: Int) {
        shader.setFloatUniform(
            name,
            Color.red(color) / 255f,
            Color.green(color) / 255f,
            Color.blue(color) / 255f,
            Color.alpha(color) / 255f
        )
    }
}

class ClockGhostView(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState
) : View(context) {

    private var ghostArt: ClockArtifact? = null
    private var ghostCpuBmp: Bitmap? = null
    private var ghostColors: AdaptiveColors? = null
    private var ghostConfig: LockConfig = LockConfig()
    private var ghostAlpha: Float = 0f
    private var clockShader: RuntimeShader? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dstRect = RectF()

    init {
        isClickable = false
        isFocusable = false
        visibility = GONE
        if (Build.VERSION.SDK_INT >= 33) {
            clockShader = LiquidGlassShaders.createClockShader()
        }
    }

    fun showArtifact(
        art: ClockArtifact,
        cpuBmp: Bitmap?,
        cols: AdaptiveColors?,
        cfg: LockConfig,
        startAlpha: Float
    ) {
        ghostArt = art
        ghostCpuBmp = cpuBmp?.takeIf { !it.isRecycled }
        ghostColors = cols
        ghostConfig = cfg.copy()
        ghostAlpha = startAlpha.coerceIn(0f, 1f)
        visibility = VISIBLE
        requestLayout()
        invalidate()
    }

    fun updateAlpha(alpha01: Float) {
        ghostAlpha = alpha01.coerceIn(0f, 1f)
        invalidate()
    }

    fun clear() {
        ghostArt = null
        ghostCpuBmp = null
        ghostAlpha = 0f
        if (visibility != GONE) visibility = GONE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dens = resources.displayMetrics.density
        val art = ghostArt
        val w = ((art?.wDp ?: 8f) * dens).roundToInt().coerceAtLeast(8)
        val h = ((art?.hDp ?: 8f) * dens).roundToInt().coerceAtLeast(8)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val art = ghostArt ?: return
        val cols = ghostColors ?: return
        val wallShader = backdrop.wallShader ?: return
        val alphaByte = (ghostAlpha.coerceIn(0f, 1f) * 255f).roundToInt()
        if (alphaByte <= 1) return

        val dstW = width.toFloat().coerceAtLeast(1f)
        val dstH = height.toFloat().coerceAtLeast(1f)
        val dens = resources.displayMetrics.density
        val originX = (parent as? View)?.x?.plus(x) ?: x
        val originY = (parent as? View)?.y?.plus(y) ?: y

        val effMaxAbsPx = art.maxAbsCss * dens * (ghostConfig.clockRefraction / 100f).coerceIn(0f, 1.5f)
        val glassAmt = (ghostConfig.clockGlass / 100f).coerceIn(0f, 1f)
        val glassMode = if (ghostConfig.clockGlassPreset) 1f else 0f
        val bevelWidth = (ghostConfig.clockBevel / 100f).coerceIn(0f, 2.2f)
        if (Build.VERSION.SDK_INT >= 33 && clockShader != null && art.fieldShader != null && art.alphaShader != null) {
            val sh = clockShader!!
            sh.setInputShader("uBackdrop", wallShader)
            sh.setInputShader("uBlurBackdrop", backdrop.blurredShader ?: wallShader)
            sh.setInputShader("uField", art.fieldShader)
            sh.setInputShader("uMask", art.alphaShader)
            sh.setFloatUniform("uClockOrigin", originX, originY)
            sh.setFloatUniform("uDstSize", dstW, dstH)
            sh.setFloatUniform("uClockScale", 1f, 1f)
            sh.setFloatUniform("uFieldSize", art.wPx.toFloat(), art.hPx.toFloat())
            sh.setFloatUniform("uMaxAbsPx", effMaxAbsPx)
            sh.setFloatUniform("uSS", art.ss)
            sh.setFloatUniform("uGlassAmt", glassAmt)
            sh.setFloatUniform("uGlassMode", glassMode)
            sh.setFloatUniform("uBevelWidth", bevelWidth)
            setColorUniform(sh, "uTintTop", cols.clockTintTop)
            setColorUniform(sh, "uTintBot", cols.clockTintBot)
            val shTop = Color.argb(
                (cols.clockShadowOp * 255f).roundToInt().coerceIn(0, 255),
                Color.red(cols.clockShadowTopColor),
                Color.green(cols.clockShadowTopColor),
                Color.blue(cols.clockShadowTopColor)
            )
            setColorUniform(sh, "uShadowTop", shTop)
            val innerCol = AppConstants.parseHexColor(ghostConfig.innerColor, Color.WHITE)
            setColorUniform(sh, "uInnerColor", innerCol)
            sh.setFloatUniform("uInnerThick", ghostConfig.innerThickness)
            sh.setFloatUniform("uInnerOp", (ghostConfig.innerOpacity / 100f).coerceIn(0f, 1f))
            sh.setFloatUniform("uInnerFade", (ghostConfig.innerFade / 100f).coerceIn(0f, 1f))
            val rad = Math.toRadians(ghostConfig.innerAngle.toDouble())
            sh.setFloatUniform("uInnerDir", cos(rad).toFloat(), sin(rad).toFloat())

            paint.shader = sh
            paint.alpha = alphaByte
            canvas.drawRect(0f, 0f, dstW, dstH, paint)
            paint.alpha = 255
            paint.shader = null
        } else {
            val bmp = ghostCpuBmp ?: run {
                val wallBmp = backdrop.wallBitmap ?: return
                val created = Bitmap.createBitmap(art.wPx, art.hPx, Bitmap.Config.ARGB_8888)
                val innerCol = AppConstants.parseHexColor(ghostConfig.innerColor, Color.WHITE)
                NativeGlass.renderClockCpuFallback(
                    art.alphaBmp, art.fieldBmp, wallBmp, created,
                    originX, originY, dstW, dstH,
                    backdrop.wallLeft, backdrop.wallTop, backdrop.wallScaleX, backdrop.wallScaleY,
                    effMaxAbsPx, art.ss,
                    cols.clockTintTop, cols.clockTintBot, cols.clockShadowOp, cols.clockShadowTopColor,
                    innerCol, ghostConfig.innerThickness, (ghostConfig.innerOpacity / 100f).coerceIn(0f, 1f),
                    ghostConfig.innerAngle, (ghostConfig.innerFade / 100f).coerceIn(0f, 1f),
                    glassAmt, glassMode, bevelWidth
                )
                ghostCpuBmp = created
                created
            }
            if (!bmp.isRecycled) {
                paint.alpha = alphaByte
                dstRect.set(0f, 0f, dstW, dstH)
                canvas.drawBitmap(bmp, null, dstRect, paint)
                paint.alpha = 255
            }
        }
    }

    @androidx.annotation.RequiresApi(33)
    private fun setColorUniform(shader: RuntimeShader, name: String, color: Int) {
        shader.setFloatUniform(
            name,
            Color.red(color) / 255f,
            Color.green(color) / 255f,
            Color.blue(color) / 255f,
            Color.alpha(color) / 255f
        )
    }
}

class ClockResizeOverlayView(
    context: Context,
    private val clockView: ClockGlassView,
    private val getLimits: () -> Pair<Float, Float>,
    private val onConfigChanged: (syncUi: Boolean) -> Unit,
    private val onCommit: () -> Unit,
    private val onReset: () -> Unit,
    private val onUndo: () -> Unit,
    private val onClockTap: () -> Unit,
    private val onHaptic: (String) -> Unit
) : FrameLayout(context) {

    private val dens = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val hitPadX = (22f * dens).roundToInt()
    private val hitPadTop = (22f * dens).roundToInt()
    private val hitPadBot = (94f * dens).roundToInt()
    private val boxFrame: FrameLayout
    private val labelPill: TextView
    private val actionsRow: LinearLayout
    private val cornerDots = ArrayList<View>(4)
    private var pulseAnim: ValueAnimator? = null
    private var autoCloseRunnable = Runnable { close() }
    var isOpen = false
        private set

    private val mappedInk = RectF()
    private val inkMatrix = Matrix()
    private val followClock = android.view.ViewTreeObserver.OnPreDrawListener {
        if (isOpen) layoutAroundClock()
        true
    }

    private var dragDir: String? = null
    private var dragX0 = 0f
    private var dragY0 = 0f
    private var startSize = 172f
    private var dragMoved = false
    private var dragPointerId = MotionEvent.INVALID_POINTER_ID
    private val dragSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var startSy = 1.22f
    private var startW = 200f
    private var startH = 200f

    init {
        visibility = GONE
        layoutDirection = LAYOUT_DIRECTION_LTR
        clipChildren = false
        clipToPadding = false
        isClickable = false
        isFocusable = false

        boxFrame = FrameLayout(context).apply {
            layoutDirection = LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            isClickable = true
            isFocusable = false
            background = GradientDrawable().apply {
                setColor(Color.argb(14, 255, 255, 255))
                setStroke((1.2f * dens).roundToInt(), Color.argb(132, 255, 255, 255))
                cornerRadius = 22f * dens
            }
            layoutParams = LayoutParams((200f * dens).roundToInt(), (160f * dens).roundToInt(), Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = hitPadX
                topMargin = hitPadTop
            }
        }
        val boxSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        var boxTapDownX = 0f
        var boxTapDownY = 0f
        var boxTapPtr = MotionEvent.INVALID_POINTER_ID
        boxFrame.setOnTouchListener { _, ev ->
            if (!isOpen) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    handler.removeCallbacks(autoCloseRunnable)
                    boxTapPtr = ev.getPointerId(0)
                    boxTapDownX = ev.rawX
                    boxTapDownY = ev.rawY
                    boxFrame.animate().cancel()
                    boxFrame.animate().alpha(0.8f).setDuration(90L).start()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val idx = ev.findPointerIndex(boxTapPtr)
                    val isTap = idx >= 0 && hypot(ev.rawX - boxTapDownX, ev.rawY - boxTapDownY) < boxSlop * 1.4f
                    boxTapPtr = MotionEvent.INVALID_POINTER_ID
                    boxFrame.animate().cancel()
                    boxFrame.animate().alpha(1f).setDuration(180L).start()
                    if (isTap) {
                        onHaptic("pop")
                        onClockTap()
                    } else {
                        scheduleAutoClose()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    boxTapPtr = MotionEvent.INVALID_POINTER_ID
                    boxFrame.animate().cancel()
                    boxFrame.animate().alpha(1f).setDuration(160L).start()
                    scheduleAutoClose()
                    true
                }
                else -> true
            }
        }
        addView(boxFrame)

        // 4 visible corner handles + invisible generous touch targets (all inside overlay bounds)
        val corners = listOf(
            "nw" to (Gravity.TOP or Gravity.LEFT),
            "ne" to (Gravity.TOP or Gravity.RIGHT),
            "sw" to (Gravity.BOTTOM or Gravity.LEFT),
            "se" to (Gravity.BOTTOM or Gravity.RIGHT)
        )
        for ((dir, grav) in corners) {
            val hit = FrameLayout(context).apply {
                val sz = (38f * dens).roundToInt()
                layoutParams = LayoutParams(sz, sz, grav).apply {
                    val off = (-10f * dens).roundToInt()
                    when (dir) {
                        "nw" -> { leftMargin = off; topMargin = off }
                        "ne" -> { rightMargin = off; topMargin = off }
                        "sw" -> { leftMargin = off; bottomMargin = off }
                        "se" -> { rightMargin = off; bottomMargin = off }
                    }
                }
                isClickable = true
            }
            val dot = FrameLayout(context).apply {
                val ds = (20f * dens).roundToInt()
                layoutParams = LayoutParams(ds, ds, Gravity.CENTER)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                    setStroke((1f * dens).roundToInt(), Color.argb(30, 0, 0, 0))
                }
                elevation = 4f * dens
                val pupil = View(context).apply {
                    val ps = (8f * dens).roundToInt()
                    layoutParams = LayoutParams(ps, ps, Gravity.CENTER)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.argb(140, 20, 22, 28))
                    }
                }
                addView(pupil)
            }
            hit.addView(dot)
            cornerDots.add(dot)
            bindHandle(hit, dir)
            boxFrame.addView(hit)
        }

        // 4 wide invisible edge drag handles (n, s, w, e)
        val edges = listOf(
            Triple("n", LayoutParams(LayoutParams.MATCH_PARENT, (22f * dens).roundToInt(), Gravity.TOP), (24f * dens).roundToInt()),
            Triple("s", LayoutParams(LayoutParams.MATCH_PARENT, (22f * dens).roundToInt(), Gravity.BOTTOM), (24f * dens).roundToInt()),
            Triple("w", LayoutParams((22f * dens).roundToInt(), LayoutParams.MATCH_PARENT, Gravity.LEFT), (24f * dens).roundToInt()),
            Triple("e", LayoutParams((22f * dens).roundToInt(), LayoutParams.MATCH_PARENT, Gravity.RIGHT), (24f * dens).roundToInt())
        )
        for ((dir, lp, inset) in edges) {
            if (dir == "n" || dir == "s") {
                lp.leftMargin = inset; lp.rightMargin = inset
            } else {
                lp.topMargin = inset; lp.bottomMargin = inset
            }
            val edge = View(context).apply {
                layoutParams = lp
                isClickable = true
            }
            bindHandle(edge, dir)
            boxFrame.addView(edge)
        }

        labelPill = TextView(context).apply {
            text = "اضغط الساعة للتخصيص"
            setTextColor(Color.argb(235, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding((14f * dens).roundToInt(), (6f * dens).roundToInt(), (14f * dens).roundToInt(), (6f * dens).roundToInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(198, 14, 17, 26))
                cornerRadius = 999f
                setStroke((0.9f * dens).roundToInt(), Color.argb(56, 255, 255, 255))
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = hitPadTop + (172f * dens).roundToInt()
            }
            setOnClickListener {
                if (isOpen) {
                    onHaptic("pop")
                    onClockTap()
                }
            }
        }
        addView(labelPill)

        actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = hitPadTop + (206f * dens).roundToInt()
            }
        }
        val resetBtn = makeActionPill("تصغير") {
            onReset()
            scheduleAutoClose()
            onHaptic("tick")
        }
        val undoBtn = makeActionPill("↺") {
            onUndo()
            scheduleAutoClose()
            onHaptic("tick")
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = (8f * dens).roundToInt()
        }
        actionsRow.addView(resetBtn)
        actionsRow.addView(undoBtn)
        addView(actionsRow)
    }

    private fun makeActionPill(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((14f * dens).roundToInt(), (6f * dens).roundToInt(), (14f * dens).roundToInt(), (6f * dens).roundToInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(192, 14, 17, 26))
                cornerRadius = 999f
                setStroke((0.9f * dens).roundToInt(), Color.argb(66, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindHandle(view: View, dir: String) {
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    handler.removeCallbacks(autoCloseRunnable)
                    pulseAnim?.cancel()
                    cornerDots.forEach { it.scaleX = 1f; it.scaleY = 1f }
                    val art = clockView.activeArtifact
                    dragDir = dir
                    dragX0 = ev.rawX
                    dragY0 = ev.rawY
                    startSize = clockView.config.size
                    dragMoved = false
                    dragPointerId = ev.getPointerId(0)
                    startSy = clockView.config.sy
                    startW = art?.textWDp ?: (clockView.width / dens)
                    startH = art?.textHDp ?: (clockView.height / dens)
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val d = dragDir ?: return@setOnTouchListener false
                    val index = ev.findPointerIndex(dragPointerId)
                    if (index < 0) return@setOnTouchListener true
                    val dx = ev.getX(index) + (ev.rawX - ev.x) - dragX0
                    val dy = ev.getY(index) + (ev.rawY - ev.y) - dragY0
                    // Ignore sensor jitter and stationary presses. Never render on a timer.
                    if (!dragMoved && hypot(dx, dy) <= dragSlop) return@setOnTouchListener true
                    dragMoved = true
                    applyDelta(d, dx / dens, dy / dens)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragDir != null) {
                        dragDir = null
                        dragPointerId = MotionEvent.INVALID_POINTER_ID
                        labelPill.text = "اضغط الساعة للتخصيص"
                        if (dragMoved) {
                            if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                                clockView.config.size = startSize
                                clockView.config.sy = startSy
                            }
                            onCommit()
                        }
                        dragMoved = false
                        scheduleAutoClose()
                        onHaptic("tick")
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun applyDelta(dir: String, dx: Float, dy: Float) {
        val cfg = clockView.config
        val (maxW, maxH) = getLimits()
        val horiz = dir.contains('e') || dir.contains('w')
        val vert = dir.contains('n') || dir.contains('s')
        // Every MOVE is a pure function of the DOWN snapshot, never the last
        // fitted artifact or previous MOVE. This prevents resize feedback loops.
        val fullWidthSize = max(startSize, startSize * maxW / max(1f, startW))
        val next = ClockStyleMath.resizeFromDown(startSize, startSy, startW, startH,
            maxW, maxH, dx, dy, horiz, vert, dir.contains('w'), dir.contains('n'))
        if (abs(cfg.size - next.first) < 0.001f && abs(cfg.sy - next.second) < 0.001f) return
        cfg.size = next.first
        cfg.sy = next.second
        val maxSyAtSize = max(startSy, startSy * maxH / max(1f, startH))

        val wPct = ((cfg.size / max(56f, fullWidthSize)) * 100f).roundToInt().coerceIn(15, 100)
        val hPct = (((cfg.sy - 1f) / max(0.1f, maxSyAtSize - 1f)) * 100f).roundToInt().coerceIn(0, 100)
        labelPill.text = "الحجم $wPct% · الطول $hPct%"

        reapplyDragPreview()
        layoutAroundClock()
        onConfigChanged(true)
    }

    fun reapplyDragPreview() {
        if (dragDir == null || !dragMoved) return
        val (maxW, maxH) = getLimits()
        clockView.previewGeometry(clockView.config, maxW, maxH)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(followClock)
        handler.removeCallbacks(autoCloseRunnable)
        pulseAnim?.cancel()
        super.onDetachedFromWindow()
    }

    fun layoutAroundClock() {
        val shell = parent as? View ?: return
        val art = clockView.activeArtifact ?: return
        if (clockView.width <= 0 || clockView.height <= 0) return
        mappedInk.set(art.inkLeftDp * dens, art.inkTopDp * dens,
            art.inkRightDp * dens, art.inkBottomDp * dens)
        // Map the actual ink through EVERY ancestor matrix, including the clock's
        // preview pivot and the container's resting fit/lift/depth transforms.
        inkMatrix.reset()
        var descendant: View = clockView
        while (descendant !== shell) {
            val ancestor = descendant.parent as? View ?: return
            inkMatrix.postConcat(descendant.matrix)
            inkMatrix.postTranslate((descendant.left - ancestor.scrollX).toFloat(),
                (descendant.top - ancestor.scrollY).toFloat())
            descendant = ancestor
        }
        inkMatrix.mapRect(mappedInk)
        val boxW = (mappedInk.width() + 20f * dens).roundToInt().coerceAtLeast((60f * dens).roundToInt())
        val boxH = (mappedInk.height() + 20f * dens).roundToInt().coerceAtLeast((60f * dens).roundToInt())
        val boxLeft = mappedInk.centerX() - boxW * 0.5f
        val boxTop = mappedInk.centerY() - boxH * 0.5f

        val boxLp = boxFrame.layoutParams as LayoutParams
        boxLp.width = boxW
        boxLp.height = boxH
        boxLp.leftMargin = hitPadX
        boxLp.topMargin = hitPadTop
        if (boxFrame.width != boxW || boxFrame.height != boxH) boxFrame.layoutParams = boxLp

        val pillLp = labelPill.layoutParams as LayoutParams
        pillLp.topMargin = hitPadTop + boxH + (12f * dens).roundToInt()
        if (labelPill.top != pillLp.topMargin) labelPill.layoutParams = pillLp

        val actLp = actionsRow.layoutParams as LayoutParams
        actLp.topMargin = hitPadTop + boxH + (46f * dens).roundToInt()
        if (actionsRow.top != actLp.topMargin) actionsRow.layoutParams = actLp

        val lp = (layoutParams as? LayoutParams) ?: LayoutParams(
            boxW + hitPadX * 2,
            boxH + hitPadTop + hitPadBot,
            Gravity.TOP or Gravity.LEFT
        )
        lp.gravity = Gravity.TOP or Gravity.LEFT
        lp.width = boxW + hitPadX * 2
        lp.height = boxH + hitPadTop + hitPadBot
        lp.leftMargin = (boxLeft - hitPadX).roundToInt()
        lp.topMargin = (boxTop - hitPadTop).roundToInt()
        if (width != lp.width || height != lp.height || left != lp.leftMargin || top != lp.topMargin) layoutParams = lp
    }

    fun open() {
        isOpen = true
        viewTreeObserver.removeOnPreDrawListener(followClock)
        viewTreeObserver.addOnPreDrawListener(followClock)
        animate().cancel()
        layoutAroundClock()
        alpha = 0f
        scaleX = 1f
        scaleY = 1f
        visibility = VISIBLE
        labelPill.text = "اضغط الساعة للتخصيص"
        animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(240L)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.05f))
            .start()
        pulseAnim?.cancel()
        pulseAnim = ValueAnimator.ofFloat(1f, 1.16f, 1f).apply {
            duration = 1600L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim ->
                val s = anim.animatedValue as Float
                cornerDots.forEach { d -> d.scaleX = s; d.scaleY = s }
            }
            start()
        }
        onHaptic("heavy")
        scheduleAutoClose()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        viewTreeObserver.removeOnPreDrawListener(followClock)
        pulseAnim?.cancel()
        pulseAnim = null
        handler.removeCallbacks(autoCloseRunnable)
        if (dragDir != null) {
            dragDir = null
            if (dragMoved) onCommit()
            dragMoved = false
        }
        animate().cancel()
        animate()
            .alpha(0f)
            .setDuration(170L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
            .withEndAction {
                if (!isOpen) {
                    visibility = GONE
                    alpha = 1f
                    scaleX = 1f
                    scaleY = 1f
                }
            }
            .start()
    }

    fun scheduleAutoClose() {
        handler.removeCallbacks(autoCloseRunnable)
        handler.postDelayed(autoCloseRunnable, 9000L)
    }
}
