package com.oclock.liquidglass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Floating iOS-style Liquid Glass Volume Capsule:
 * - Compact pill (32dp x 150dp) appears elastically on hardware Volume Up/Down.
 * - Tapping expands elastically to 68dp x 220dp via Choreographer springs (zero requestLayout).
 * - Dragging vertically scrubs 0%..100% 1:1 with rubber-band stretch at min/max.
 * - Swiping right dismisses interactively with elastic momentum & snap-back if released early.
 * - Uses soft refraction + light Liquid Glass blur + fading white inner highlight (zero stroke).
 */
@SuppressLint("ClickableViewAccessibility")
class VolumeCapsuleView(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor,
    private val onHaptic: (String) -> Unit,
    /**
     * Over other apps: true while the OS is actively frosting live pixels
     * behind this window (system background blur). Checked per frame so the
     * capsule switches tiers the moment the system toggles blur (battery
     * saver, OEM limits) instead of painting an empty tint. See
     * [SystemBlurBackdrop]. Always false in-app.
     */
    private val systemBlurOnly: () -> Boolean = { false },
    private val onHidden: () -> Unit = {},
    /**
     * Wallpaper backdrop sampled when no approved screen capture exists.
     * Android forbids sampling other apps' pixels without MediaProjection
     * consent and some OEMs ignore behind-window blur, so the over-app
     * capsule refracts this soft frosted backdrop instead of staying empty.
     * See [FrostedGlassFallback].
     */
    private val fallbackBackdrop: LiquidGlassShaders.BackdropState? = null,
    private val captureBackdropActive: () -> Boolean = { false },
    /**
     * Reports the pill rect (view coordinates, which equal window coordinates
     * for the over-app capsule) plus its corner radius each frame, so the
     * hosting window can keep its system-blur shape glued to the pill.
     */
    private val onGlassRectChanged: ((RectF, Float) -> Unit)? = null
) : View(context) {

    private enum class DragAxis { NONE, VERTICAL, HORIZONTAL_DISMISS }

    private val dens = resources.displayMetrics.density
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var activeStream = AudioManager.STREAM_MUSIC
    private data class AudioStep(val stream: Int, val level: Int)
    private val handler = Handler(Looper.getMainLooper())
    private val audioExecutor = Executors.newSingleThreadExecutor()
    private val pendingAudioStep = AtomicReference<AudioStep?>(null)
    private val audioFlushScheduled = AtomicBoolean(false)

    private val capsuleBasePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassHelper = LiquidGlassCardHelper(
        backdrop = backdrop,
        perf = perf,
        radiusDp = 34f,
        bezelDp = 7f,
        thickDp = 3f,
        ior = 1.08f,
        shadowInt = 0f,
        innerShadow = 0f,
        useBlurredBackdrop = false,
        crystalGlassMode = false,
        clockInnerOp = 0f,
        clockInnerThick = 0f,
        clockInnerAngleDeg = 62f,
        clockInnerFade = 0f,
        clockInnerColor = Color.WHITE,
        crystalBlur = 0f
    )

    // Same optics over the frost-fallback backdrop; created lazily so the
    // in-app capsule (which never uses it) pays nothing.
    private var fallbackGlassHelper: LiquidGlassCardHelper? = null
    private fun acquireFallbackGlassHelper(): LiquidGlassCardHelper? {
        fallbackBackdrop ?: return null
        fallbackGlassHelper?.let { return it }
        return LiquidGlassCardHelper(
            backdrop = fallbackBackdrop,
            perf = perf,
            radiusDp = 34f,
            bezelDp = 7f,
            thickDp = 3f,
            ior = 1.08f,
            shadowInt = 0f,
            innerShadow = 0f,
            useBlurredBackdrop = false,
            crystalGlassMode = false,
            clockInnerOp = 0f,
            clockInnerThick = 0f,
            clockInnerAngleDeg = 62f,
            clockInnerFade = 0f,
            clockInnerColor = Color.WHITE,
            crystalBlur = 0f
        ).also { fallbackGlassHelper = it }
    }

    // Cached synthetic-frost gradients (rebuilt only when pill bounds/theme change).
    private var frostGradient: android.graphics.LinearGradient? = null
    private var frostGradientTop = Float.NaN
    private var frostGradientBot = Float.NaN
    private var frostGradientLight = false
    private var systemBlurGradient: android.graphics.LinearGradient? = null
    private var systemBlurGradientTop = Float.NaN
    private var systemBlurGradientBot = Float.NaN
    private var systemBlurGradientLight = false
    private var systemBlurSheenGradient: android.graphics.LinearGradient? = null
    private var systemBlurSheenBot = Float.NaN
    private var frostSheenGradient: android.graphics.LinearGradient? = null
    private var frostSheenBot = Float.NaN

    private var isLightWall = false
    private var uiInk = Color.WHITE

    // Spring-driven visual state (zero requestLayout during animation)
    private var showFrac = 0f
    private var showVel = 0f
    private var targetShow = 0f

    private var expandFrac = 0f
    private var expandVel = 0f
    private var targetExpand = 0f

    private var fillFrac = 0.5f
    private var fillVel = 0f
    private var targetFill = 0.5f

    private var rubberFrac = 0f
    private var rubberVel = 0f
    private var targetRubber = 0f

    private var swipeX = 0f
    private var swipeVel = 0f
    private var targetSwipeX = 0f
    private var dismissedBySwipe = false

    private var pressFrac = 0f
    private var pressVel = 0f
    private var targetPress = 0f

    private var bumpScale = 0f
    private var bumpVel = 0f

    private var springRunning = false
    private var lastFrameNs = 0L

    // Audio sync state
    private var lastCommittedStep = -1
    @Volatile
    private var lastSelfAudioChangeMs = 0L

    // Touch tracking
    private val touchSlop = min(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), 5.5f * dens)
    private var activePtrId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var wasExpandedOnDown = false
    private var dragAxis = DragAxis.NONE
    private var dragAnchorY = 0f
    private var dragAnchorX = 0f
    private var dragBaseLevel = 0.5f
    private var swipeStartOffset = 0f
    private var edgeHapticFired = false
    private var velocityTracker: VelocityTracker? = null

    // Latest drawn pill bounds in local view coordinates
    private var curPillLeft = 0f
    private var curPillTop = 0f
    private var curPillRight = 0f
    private var curPillBot = 0f

    // Reusable Paints & Paths (zero per-frame allocations in onDraw)
    private val pillPath = Path()
    private val screenLocation = IntArray(2)
    private val pillRect = RectF()
    private val fillRect = RectF()
    private val speakerPath = Path()
    private val arcRect = RectF()

    private val channelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }

    private val autoHideRunnable = Runnable {
        if (dragAxis == DragAxis.NONE && activePtrId == MotionEvent.INVALID_POINTER_ID) {
            hideSmooth()
        }
    }

    val isShowing: Boolean
        get() = targetShow > 0.5f || showFrac > 0.02f

    val isExpanded: Boolean
        get() = targetExpand > 0.5f

    init {
        visibility = GONE
        alpha = 0f
        setWillNotDraw(false)
        syncLevelFromSystem(animate = false)
    }

    fun applyTheme(light: Boolean, ink: Int) {
        isLightWall = light
        uiInk = ink
        if (visibility == VISIBLE) invalidate()
    }

    fun desiredWidthPx(): Int = (104f * dens).roundToInt()
    fun desiredHeightPx(): Int = (276f * dens).roundToInt()

    private fun readMaxVolume(stream: Int = activeStream): Int =
        max(1, try { audioManager?.getStreamMaxVolume(stream) ?: 15 } catch (_: Throwable) { 15 })

    private fun readCurVolume(stream: Int = activeStream): Int =
        try { audioManager?.getStreamVolume(stream) ?: 8 } catch (_: Throwable) { 8 }

    fun useStream(stream: Int) {
        if (stream == activeStream) return
        activeStream = stream
        lastCommittedStep = -1
        val maxV = readMaxVolume(stream)
        val level = (readCurVolume(stream).toFloat() / maxV).coerceIn(0f, 1f)
        fillFrac = level
        targetFill = level
        fillVel = 0f
    }

    private fun syncLevelFromSystem(animate: Boolean) {
        val maxV = readMaxVolume()
        val curV = readCurVolume()
        lastCommittedStep = curV
        val frac = (curV.toFloat() / maxV).coerceIn(0f, 1f)
        targetFill = frac
        if (!animate) {
            fillFrac = frac
            fillVel = 0f
        }
    }

    private fun enqueueAsyncVolumeStep(step: Int) {
        pendingAudioStep.set(AudioStep(activeStream, step))
        lastSelfAudioChangeMs = SystemClock.uptimeMillis()
        if (audioFlushScheduled.compareAndSet(false, true)) {
            audioExecutor.execute {
                try {
                    while (true) {
                        val next = pendingAudioStep.getAndSet(null) ?: break
                        lastSelfAudioChangeMs = SystemClock.uptimeMillis()
                        try { audioManager?.setStreamVolume(next.stream, next.level, 0) } catch (_: Throwable) {}
                        lastSelfAudioChangeMs = SystemClock.uptimeMillis()
                    }
                } finally {
                    audioFlushScheduled.set(false)
                    if (pendingAudioStep.get() != null && audioFlushScheduled.compareAndSet(false, true)) {
                        audioExecutor.execute { flushPendingAudioSteps() }
                    }
                }
            }
        }
    }

    private fun flushPendingAudioSteps() {
        try {
            while (true) {
                val next = pendingAudioStep.getAndSet(null) ?: break
                lastSelfAudioChangeMs = SystemClock.uptimeMillis()
                try { audioManager?.setStreamVolume(next.stream, next.level, 0) } catch (_: Throwable) {}
                lastSelfAudioChangeMs = SystemClock.uptimeMillis()
            }
        } finally {
            audioFlushScheduled.set(false)
            if (pendingAudioStep.get() != null && audioFlushScheduled.compareAndSet(false, true)) {
                audioExecutor.execute { flushPendingAudioSteps() }
            }
        }
    }

    fun showFromHardwareKey(curVol: Int, maxVol: Int, direction: Int, hitEdge: Boolean) {
        val safeMax = max(1, maxVol)
        val newFrac = (curVol.toFloat() / safeMax).coerceIn(0f, 1f)
        lastSelfAudioChangeMs = SystemClock.uptimeMillis()
        lastCommittedStep = curVol

        val wasHidden = targetShow <= 0.01f && showFrac <= 0.05f
        if (wasHidden) {
            targetExpand = 0f
            expandFrac = 0f
            expandVel = 0f
            swipeX = 0f
            swipeVel = 0f
            targetSwipeX = 0f
            dismissedBySwipe = false
            fillFrac = newFrac
            fillVel = 0f
        } else if (dismissedBySwipe || targetSwipeX > 1f) {
            dismissedBySwipe = false
            targetSwipeX = 0f
        }
        targetFill = newFrac
        targetShow = 1f

        if (hitEdge) {
            if (direction == AudioManager.ADJUST_RAISE) {
                rubberVel = max(rubberVel, 5.4f)
                bumpVel = max(bumpVel, 0.55f)
            } else {
                rubberVel = min(rubberVel, -5.4f)
                bumpVel = min(bumpVel, -0.45f)
            }
            onHaptic("pop")
        } else {
            val dirSign = if (direction == AudioManager.ADJUST_RAISE) 1f else -1f
            bumpVel += dirSign * 0.42f
            onHaptic("tick")
        }

        if (visibility != VISIBLE) visibility = VISIBLE
        wakeSpring()
        scheduleAutoHide(if (targetExpand > 0.5f) 3200L else 2200L)
    }

    fun onExternalVolumeChanged(curVol: Int, maxVol: Int) {
        if (dragAxis != DragAxis.NONE || activePtrId != MotionEvent.INVALID_POINTER_ID) return
        if (SystemClock.uptimeMillis() - lastSelfAudioChangeMs < 720L) return
        val safeMax = max(1, maxVol)
        val newFrac = (curVol.toFloat() / safeMax).coerceIn(0f, 1f)
        lastCommittedStep = curVol
        if (targetShow <= 0.01f && showFrac <= 0.05f) {
            targetExpand = 0f
            expandFrac = 0f
            expandVel = 0f
            swipeX = 0f
            swipeVel = 0f
            targetSwipeX = 0f
            dismissedBySwipe = false
        }
        targetFill = newFrac
        targetShow = 1f
        if (visibility != VISIBLE) visibility = VISIBLE
        wakeSpring()
        scheduleAutoHide(if (targetExpand > 0.5f) 3200L else 2200L)
    }

    fun collapseToCompact() {
        if (!isShowing || targetExpand <= 0.01f) return
        targetExpand = 0f
        targetRubber = 0f
        wakeSpring()
        scheduleAutoHide(1900L)
    }

    fun hideSmooth() {
        handler.removeCallbacks(autoHideRunnable)
        dismissedBySwipe = false
        targetShow = 0f
        targetExpand = 0f
        targetRubber = 0f
        targetPress = 0f
        targetSwipeX = 0f
        wakeSpring()
    }

    fun containsScreenTouch(rawX: Float, rawY: Float): Boolean {
        if (visibility != VISIBLE || showFrac < 0.08f) return false
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val lx = rawX - loc[0]
        val ly = rawY - loc[1]
        val pad = if (targetExpand > 0.5f) 14f * dens else 18f * dens
        return lx >= curPillLeft - pad && lx <= curPillRight + pad &&
            ly >= curPillTop - pad && ly <= curPillBot + pad
    }

    private fun scheduleAutoHide(delayMs: Long) {
        handler.removeCallbacks(autoHideRunnable)
        handler.postDelayed(autoHideRunnable, delayMs)
    }

    private fun wakeSpring() {
        if (visibility != VISIBLE && targetShow > 0.01f) {
            visibility = VISIBLE
        }
        if (!springRunning) {
            springRunning = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(springCallback)
        }
    }

    private val springCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!springRunning) return
            val dt = if (lastFrameNs == 0L) 0.016f
            else ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.028f)
            lastFrameNs = frameTimeNanos

            // 1) Show/Hide spring (lively elastic pop on enter, silky graceful tuck into edge on exit)
            val sOmega = if (targetShow > 0.5f) 21.5f else if (dismissedBySwipe) 17.5f else 14.2f
            val sZeta = if (targetShow > 0.5f) 0.72f else 0.92f
            val sA = (targetShow - showFrac) * (sOmega * sOmega) - showVel * (2f * sZeta * sOmega)
            showVel += sA * dt
            showFrac = (showFrac + showVel * dt).coerceIn(0f, 1.08f)

            // 2) Compact <-> Expanded rubbery spring
            val eOmega = if (targetShow < 0.5f) 16.5f else 20.0f
            val eZeta = if (targetShow < 0.5f) 0.86f else 0.65f
            val eA = (targetExpand - expandFrac) * (eOmega * eOmega) - expandVel * (2f * eZeta * eOmega)
            expandVel += eA * dt
            expandFrac = (expandFrac + expandVel * dt).coerceIn(-0.04f, 1.09f)

            // 3) Liquid fill spring
            val fOmega = if (dragAxis == DragAxis.VERTICAL) 31.0f else 21.0f
            val fZeta = if (dragAxis == DragAxis.VERTICAL) 0.85f else 0.78f
            val fA = (targetFill - fillFrac) * (fOmega * fOmega) - fillVel * (2f * fZeta * fOmega)
            fillVel += fA * dt
            fillFrac = (fillFrac + fillVel * dt).coerceIn(0f, 1f)

            // 4) Vertical rubber-band overscroll spring
            val rOmega = if (dragAxis == DragAxis.VERTICAL) 36.0f else 22.0f
            val rZeta = if (dragAxis == DragAxis.VERTICAL) 0.86f else 0.55f
            val rA = (targetRubber - rubberFrac) * (rOmega * rOmega) - rubberVel * (2f * rZeta * rOmega)
            rubberVel += rA * dt
            rubberFrac = (rubberFrac + rubberVel * dt).coerceIn(-1.25f, 1.25f)

            // 5) Horizontal swipe-right dismiss / snap-back spring
            val xOmega = if (dragAxis == DragAxis.HORIZONTAL_DISMISS) 44.0f else if (dismissedBySwipe) 18.0f else 24.0f
            val xZeta = if (dragAxis == DragAxis.HORIZONTAL_DISMISS) 0.90f else if (dismissedBySwipe) 0.92f else 0.62f
            val xA = (targetSwipeX - swipeX) * (xOmega * xOmega) - swipeVel * (2f * xZeta * xOmega)
            swipeVel += xA * dt
            swipeX += swipeVel * dt

            // 6) Press squash spring
            val pOmega = 34.0f
            val pZeta = 0.82f
            val pA = (targetPress - pressFrac) * (pOmega * pOmega) - pressVel * (2f * pZeta * pOmega)
            pressVel += pA * dt
            pressFrac = (pressFrac + pressVel * dt).coerceIn(0f, 1.1f)

            // 7) Volume step bounce impulse
            val bOmega = 24.0f
            val bZeta = 0.58f
            val bA = -bumpScale * (bOmega * bOmega) - bumpVel * (2f * bZeta * bOmega)
            bumpVel += bA * dt
            bumpScale = (bumpScale + bumpVel * dt).coerceIn(-0.12f, 0.12f)

            val showAlpha = if (targetShow < 0.5f && !dismissedBySwipe) {
                showFrac.coerceIn(0f, 1f).pow(1.4f)
            } else {
                showFrac.coerceIn(0f, 1f)
            }
            val swipeAlpha = if (swipeX > 0f) {
                val swProg = (swipeX / (95f * dens)).coerceIn(0f, 1f)
                if (swProg < 0.35f) 1f else (1f - ((swProg - 0.35f) / 0.65f).pow(1.2f)).coerceIn(0f, 1f)
            } else 1f
            alpha = (showAlpha * swipeAlpha).coerceIn(0f, 1f)
            invalidate()

            val settled =
                abs(targetShow - showFrac) < 0.003f && abs(showVel) < 0.012f &&
                abs(targetExpand - expandFrac) < 0.003f && abs(expandVel) < 0.012f &&
                abs(targetFill - fillFrac) < 0.0015f && abs(fillVel) < 0.010f &&
                abs(targetRubber - rubberFrac) < 0.003f && abs(rubberVel) < 0.015f &&
                abs(targetSwipeX - swipeX) < 0.4f && abs(swipeVel) < 2.0f &&
                abs(targetPress - pressFrac) < 0.003f && abs(pressVel) < 0.015f &&
                abs(bumpScale) < 0.002f && abs(bumpVel) < 0.012f

            if (settled) {
                showFrac = targetShow
                expandFrac = targetExpand
                fillFrac = targetFill
                rubberFrac = targetRubber
                swipeX = targetSwipeX
                pressFrac = targetPress
                bumpScale = 0f
                showVel = 0f; expandVel = 0f; fillVel = 0f; rubberVel = 0f; swipeVel = 0f
                pressVel = 0f; bumpVel = 0f
                springRunning = false
                alpha = if (targetShow <= 0.001f) 0f else (showAlpha * swipeAlpha).coerceIn(0f, 1f)
                if (targetShow <= 0.001f) {
                    dragAxis = DragAxis.NONE
                    activePtrId = MotionEvent.INVALID_POINTER_ID
                    dismissedBySwipe = false
                    swipeX = 0f
                    targetSwipeX = 0f
                    visibility = GONE
                    onHidden()
                } else {
                    invalidate()
                }
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private fun applyNormalizedVolume(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        targetFill = clamped
        val maxV = readMaxVolume()
        val step = when {
            clamped <= 0.025f -> 0
            clamped >= 0.975f -> maxV
            else -> (clamped * maxV).roundToInt().coerceIn(0, maxV)
        }
        if (step != lastCommittedStep) {
            lastCommittedStep = step
            enqueueAsyncVolumeStep(step)
            onHaptic(if (step == 0 || step == maxV) "pop" else "tick")
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (visibility != VISIBLE || showFrac < 0.1f) return false

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pad = if (targetExpand > 0.5f) 14f * dens else 18f * dens
                val inside = ev.x >= curPillLeft - pad && ev.x <= curPillRight + pad &&
                    ev.y >= curPillTop - pad && ev.y <= curPillBot + pad
                if (!inside) return false

                handler.removeCallbacks(autoHideRunnable)
                dismissedBySwipe = false
                targetShow = 1f
                parent?.requestDisallowInterceptTouchEvent(true)
                activePtrId = ev.getPointerId(0)
                downX = ev.x
                downY = ev.y
                wasExpandedOnDown = targetExpand > 0.5f
                dragAxis = DragAxis.NONE
                swipeStartOffset = swipeX
                edgeHapticFired = false
                targetPress = 1f
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                wakeSpring()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(activePtrId)
                if (idx < 0) return true
                velocityTracker?.addMovement(ev)
                val cx = ev.getX(idx)
                val cy = ev.getY(idx)
                val dx = cx - downX
                val dy = cy - downY

                if (dragAxis == DragAxis.NONE && hypot(dx, dy) > touchSlop) {
                    if (dx > 0f && dx > abs(dy) * 1.12f) {
                        dragAxis = DragAxis.HORIZONTAL_DISMISS
                        dragAnchorX = cx
                    } else {
                        dragAxis = DragAxis.VERTICAL
                        dragBaseLevel = targetFill
                        dragAnchorY = cy
                        if (targetExpand < 0.5f) {
                            targetExpand = 1f
                            onHaptic("pop")
                        }
                    }
                }

                if (dragAxis == DragAxis.HORIZONTAL_DISMISS) {
                    val deltaX = swipeStartOffset + (cx - dragAnchorX)
                    targetSwipeX = if (deltaX >= 0f) {
                        deltaX
                    } else {
                        -12f * dens * (1f - exp(deltaX / (42f * dens)))
                    }
                    wakeSpring()
                } else if (dragAxis == DragAxis.VERTICAL) {
                    val trackTravel = 212f * dens
                    val rawLevel = dragBaseLevel - (cy - dragAnchorY) / trackTravel
                    if (rawLevel > 1f) {
                        if (rawLevel > 1.28f) {
                            dragAnchorY = cy + (1.28f - dragBaseLevel) * trackTravel
                        }
                        val excess = (rawLevel - 1f).coerceIn(0f, 0.28f)
                        targetRubber = (1f - exp(-excess * 5.2f)).coerceIn(0f, 1f)
                        applyNormalizedVolume(1f)
                        if (!edgeHapticFired) {
                            edgeHapticFired = true
                            onHaptic("pop")
                        }
                    } else if (rawLevel < 0f) {
                        if (rawLevel < -0.28f) {
                            dragAnchorY = cy + (-0.28f - dragBaseLevel) * trackTravel
                        }
                        val excess = (-rawLevel).coerceIn(0f, 0.28f)
                        targetRubber = -(1f - exp(-excess * 5.2f)).coerceIn(0f, 1f)
                        applyNormalizedVolume(0f)
                        if (!edgeHapticFired) {
                            edgeHapticFired = true
                            onHaptic("pop")
                        }
                    } else {
                        edgeHapticFired = false
                        targetRubber = 0f
                        applyNormalizedVolume(rawLevel)
                    }
                    wakeSpring()
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (ev.getPointerId(ev.actionIndex) == activePtrId) {
                    finishTouch(ev.getY(ev.actionIndex), cancelled = false)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val idx = ev.findPointerIndex(activePtrId).let { if (it >= 0) it else 0 }
                velocityTracker?.addMovement(ev)
                finishTouch(ev.getY(idx), cancelled = false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                finishTouch(downY, cancelled = true)
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun finishTouch(upY: Float, cancelled: Boolean) {
        parent?.requestDisallowInterceptTouchEvent(false)
        velocityTracker?.computeCurrentVelocity(1000)
        val vx = velocityTracker?.xVelocity ?: 0f
        velocityTracker?.recycle()
        velocityTracker = null

        val axis = dragAxis
        val wasTap = !cancelled && axis == DragAxis.NONE
        dragAxis = DragAxis.NONE
        activePtrId = MotionEvent.INVALID_POINTER_ID
        targetPress = 0f
        targetRubber = 0f

        if (axis == DragAxis.HORIZONTAL_DISMISS) {
            if (!cancelled && (targetSwipeX > 28f * dens || vx > 280f * dens)) {
                dismissedBySwipe = true
                swipeVel = max(vx, 520f * dens)
                targetSwipeX = (curPillRight - curPillLeft) + 48f * dens
                targetShow = 0f
                targetExpand = 0f
                onHaptic("tick")
                wakeSpring()
                return
            } else {
                dismissedBySwipe = false
                targetSwipeX = 0f
            }
        } else if (wasTap) {
            if (!wasExpandedOnDown) {
                targetExpand = 1f
                bumpVel += 0.35f
                onHaptic("pop")
            } else {
                val span = max(1f, curPillBot - curPillTop)
                val tappedLevel = ((curPillBot - upY) / span).coerceIn(0f, 1f)
                val snapped = when {
                    tappedLevel <= 0.04f -> 0f
                    tappedLevel >= 0.96f -> 1f
                    else -> tappedLevel
                }
                applyNormalizedVolume(snapped)
                if (snapped >= 0.99f) {
                    rubberVel = max(rubberVel, 3.6f)
                    onHaptic("pop")
                } else if (snapped <= 0.01f) {
                    rubberVel = min(rubberVel, -3.6f)
                    onHaptic("pop")
                } else {
                    bumpVel += 0.25f
                    onHaptic("tick")
                }
            }
        }

        wakeSpring()
        scheduleAutoHide(if (targetExpand > 0.5f) 3200L else 2200L)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0 || showFrac <= 0.002f) return
        val e = expandFrac
        val eClamped = e.coerceIn(0f, 1.06f)

        val baseW = (32f + 36f * e) * dens
        val baseH = (150f + 70f * e) * dens
        val rightInset = (10f + 4f * eClamped) * dens

        val sC = showFrac.coerceIn(0f, 1.06f)
        val slideRightPx = if (dismissedBySwipe) {
            swipeX
        } else if (targetShow < 0.5f) {
            val ease = sC * sC * (3f - 2f * sC)
            (1f - ease) * (baseW + 24f * dens) + swipeX
        } else {
            (1f - sC) * (baseW + 16f * dens) + swipeX
        }

        val exitScale = if (targetShow < 0.5f && !dismissedBySwipe) {
            val ease = sC * sC * (3f - 2f * sC)
            0.84f + 0.16f * ease
        } else {
            0.78f + 0.22f * sC
        }
        val stretchAmt = abs(rubberFrac)
        val swCompress = if (swipeX > 0f) (swipeX / (140f * dens)).coerceIn(0f, 0.08f) else 0f

        val scaleY = exitScale * (1f - 0.032f * pressFrac + bumpScale + stretchAmt * 0.085f - swCompress * 0.4f)
        val scaleX = exitScale * (1f - 0.025f * pressFrac - bumpScale * 0.45f - stretchAmt * 0.045f + swCompress * 0.35f)

        val curW = max(20f * dens, baseW * scaleX)
        val curH = max(72f * dens, baseH * scaleY)
        val curR = min(curW * 0.5f, ((16f + 18f * e).coerceAtLeast(10f)) * dens * scaleX)

        val pillCenterX = width - rightInset - baseW * 0.5f + slideRightPx
        val pillLeft = pillCenterX - curW * 0.5f
        val pillRight = pillCenterX + curW * 0.5f

        val naturalTop = height * 0.5f - baseH * 0.5f
        val naturalBot = height * 0.5f + baseH * 0.5f
        val pillTop: Float
        val pillBot: Float
        when {
            rubberFrac > 0.001f -> {
                pillBot = naturalBot - rubberFrac * (3.5f * dens)
                pillTop = pillBot - curH
            }
            rubberFrac < -0.001f -> {
                pillTop = naturalTop - rubberFrac * (3.5f * dens)
                pillBot = pillTop + curH
            }
            else -> {
                pillTop = height * 0.5f - curH * 0.5f
                pillBot = height * 0.5f + curH * 0.5f
            }
        }

        curPillLeft = pillLeft
        curPillTop = pillTop
        curPillRight = pillRight
        curPillBot = pillBot

        // Liquid Glass lens: soft wide refraction + frosted blur + fading white inner highlight (zero stroke).
        // Over other apps Android forbids sampling real pixels without MediaProjection consent and
        // some OEMs ignore FLAG_BLUR_BEHIND, so resolve through FrostedGlassFallback tiers instead
        // of painting a near-transparent tint that reads as an empty shell when the blur never comes.
        val bezelPx = min(22f * dens, curW * 0.48f)
        val thickPx = min(14f * dens, curW * 0.38f)
        getLocationOnScreen(screenLocation)
        val primaryUsable = backdrop.hasUsableGlassSource()
        val fallbackUsable = fallbackBackdrop?.hasUsableGlassSource() == true
        val systemBlurLive = systemBlurOnly()
        val captureLive = captureBackdropActive() && primaryUsable
        val tier = FrostedGlassFallback.resolveOverAppTier(
            systemBlurActive = systemBlurLive,
            hasLiveCapture = captureLive,
            hasSampledSource = if (fallbackBackdrop != null) fallbackUsable else primaryUsable
        )
        val sampledTint = FrostedGlassFallback.capsuleFrostTint(isLightWall, sampledGlass = true)
        when (tier) {
            FrostedGlassFallback.SourceTier.SYSTEM_BLUR -> {
                // Live OS background blur sits behind this window; paint only a
                // translucent crystal veil so the freshly frosted app pixels
                // glow through — no capture, no consent, always current.
                drawSystemBlurScrim(canvas, pillLeft, pillTop, pillRight, pillBot, curR)
            }
            FrostedGlassFallback.SourceTier.LIVE_CAPTURE -> {
                glassHelper.drawRect(
                    view = this,
                    canvas = canvas,
                    glassBgColor = sampledTint,
                    localLeft = pillLeft,
                    localTop = pillTop,
                    localW = curW,
                    localH = curH,
                    radiusPx = curR,
                    originX = screenLocation[0] + pillLeft,
                    originY = screenLocation[1] + pillTop,
                    bezelPxOverride = bezelPx,
                    thickPxOverride = thickPx,
                    crystalBlurOverride = 0f
                )
            }
            FrostedGlassFallback.SourceTier.WALLPAPER_FROST -> {
                val fbHelper = acquireFallbackGlassHelper()
                if (fbHelper != null) {
                    fallbackGlassHelper!!.drawRect(
                        view = this,
                        canvas = canvas,
                        glassBgColor = sampledTint,
                        localLeft = pillLeft,
                        localTop = pillTop,
                        localW = curW,
                        localH = curH,
                        radiusPx = curR,
                        originX = screenLocation[0] + pillLeft,
                        originY = screenLocation[1] + pillTop,
                        bezelPxOverride = bezelPx,
                        thickPxOverride = thickPx,
                        crystalBlurOverride = 0f
                    )
                } else {
                    glassHelper.drawRect(
                        view = this,
                        canvas = canvas,
                        glassBgColor = sampledTint,
                        localLeft = pillLeft,
                        localTop = pillTop,
                        localW = curW,
                        localH = curH,
                        radiusPx = curR,
                        originX = screenLocation[0] + pillLeft,
                        originY = screenLocation[1] + pillTop,
                        bezelPxOverride = bezelPx,
                        thickPxOverride = thickPx,
                        crystalBlurOverride = 0f
                    )
                }
            }
            FrostedGlassFallback.SourceTier.SYNTHETIC_FROST -> {
                drawSyntheticFrost(canvas, pillLeft, pillTop, pillRight, pillBot, curR)
            }
        }

        // Liquid fill clipped directly to capsule outline (zero inner border gap / zero stroke)
        val lvl = fillFrac.coerceIn(0f, 1f)
        val fillH = (pillBot - pillTop) * lvl
        val fillTop = pillBot - fillH

        pillRect.set(pillLeft, pillTop, pillRight, pillBot)
        // Keep the hosting window's system-blur shape glued to the pill.
        onGlassRectChanged?.invoke(pillRect, curR)
        pillPath.reset()
        pillPath.addRoundRect(pillRect, curR, curR, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(pillPath)

        channelPaint.color = if (isLightWall) Color.argb(24, 16, 22, 34) else Color.argb(14, 0, 0, 0)
        canvas.drawRect(pillRect, channelPaint)

        if (fillH > 0.4f) {
            fillRect.set(pillLeft, fillTop, pillRight, pillBot)
            fillPaint.color = Color.argb(214, 255, 255, 255)
            canvas.drawRect(fillRect, fillPaint)

            sheenPaint.color = Color.argb(86, 255, 255, 255)
            canvas.drawRect(pillLeft, fillTop, pillRight, min(pillBot, fillTop + 1.5f * dens), sheenPaint)
        }
        canvas.restore()

        // Dynamic adaptive speaker glyph near bottom of capsule
        val expNorm = e.coerceIn(0f, 1f)
        val iconCy = pillBot - (17f + 10f * expNorm) * dens
        val iconSz = (14f + 10f * expNorm) * dens
        val cov = ((iconCy + iconSz * 0.16f - fillTop) / max(1f, iconSz * 0.65f)).coerceIn(0f, 1f)
        val iconCol = lerpArgb(Color.WHITE, 0xFF141822.toInt(), cov)
        drawSpeakerGlyph(canvas, pillCenterX, iconCy, iconSz, lvl, iconCol)

        // Subtle crisp percentage badge at top of expanded capsule
        if (expNorm > 0.30f) {
            val lblAlpha = ((expNorm - 0.30f) / 0.70f).coerceIn(0f, 1f)
            val lblY = pillTop + 21f * dens
            val topCov = ((lblY + 3f * dens - fillTop) / max(1f, 9f * dens)).coerceIn(0f, 1f)
            val lblCol = lerpArgb(Color.WHITE, 0xFF141822.toInt(), topCov)
            pctPaint.textSize = (11f + 1.2f * expNorm) * dens
            pctPaint.color = Color.argb((220 * lblAlpha).roundToInt().coerceIn(0, 255), Color.red(lblCol), Color.green(lblCol), Color.blue(lblCol))
            canvas.drawText("${(lvl * 100f).roundToInt()}%", pillCenterX, lblY, pctPaint)
        }
    }

    /**
     * Guaranteed-present frosted material for the no-source tier: a vertical
     * frost gradient (alpha floor from [FrostedGlassFallback]) plus a fading
     * top sheen, clipped to the pill. This is what keeps the capsule visibly
     * frosted over any app when Android/OEM blur and capture are unavailable.
     */
    private fun drawSyntheticFrost(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bot: Float,
        radius: Float
    ) {
        if (frostGradient == null || frostGradientTop != top || frostGradientBot != bot ||
            frostGradientLight != isLightWall
        ) {
            frostGradient = android.graphics.LinearGradient(
                left, top, left, bot,
                FrostedGlassFallback.capsuleSyntheticStops(isLightWall),
                floatArrayOf(0f, 0.5f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            frostGradientTop = top
            frostGradientBot = bot
            frostGradientLight = isLightWall
        }
        capsuleBasePaint.shader = frostGradient
        canvas.drawRoundRect(left, top, right, bot, radius, radius, capsuleBasePaint)

        val sheenBot = top + (bot - top) * 0.45f
        if (frostSheenGradient == null || frostSheenBot != sheenBot) {
            frostSheenGradient = android.graphics.LinearGradient(
                left, top, left, sheenBot,
                intArrayOf(0x59ffffff, 0x00ffffff),
                null,
                android.graphics.Shader.TileMode.CLAMP
            )
            frostSheenBot = sheenBot
        }
        capsuleBasePaint.shader = frostSheenGradient
        canvas.drawRoundRect(left, top, right, sheenBot, radius, radius, capsuleBasePaint)
        capsuleBasePaint.shader = null
    }

    /**
     * Translucent crystal over live system background blur: the OS has already
     * frosted the app pixels behind the window, so this paints only a light
     * veil + sheen and lets the real blur glow through (never a frozen capture).
     */
    private fun drawSystemBlurScrim(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bot: Float,
        radius: Float
    ) {
        if (systemBlurGradient == null || systemBlurGradientTop != top || systemBlurGradientBot != bot ||
            systemBlurGradientLight != isLightWall
        ) {
            systemBlurGradient = android.graphics.LinearGradient(
                left, top, left, bot,
                FrostedGlassFallback.capsuleSystemBlurStops(isLightWall),
                floatArrayOf(0f, 0.5f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            systemBlurGradientTop = top
            systemBlurGradientBot = bot
            systemBlurGradientLight = isLightWall
        }
        capsuleBasePaint.shader = systemBlurGradient
        canvas.drawRoundRect(left, top, right, bot, radius, radius, capsuleBasePaint)

        val sheenBot = top + (bot - top) * 0.45f
        if (systemBlurSheenGradient == null || systemBlurSheenBot != sheenBot) {
            systemBlurSheenGradient = android.graphics.LinearGradient(
                left, top, left, sheenBot,
                intArrayOf(0x38ffffff, 0x00ffffff),
                null,
                android.graphics.Shader.TileMode.CLAMP
            )
            systemBlurSheenBot = sheenBot
        }
        capsuleBasePaint.shader = systemBlurSheenGradient
        canvas.drawRoundRect(left, top, right, sheenBot, radius, radius, capsuleBasePaint)
        capsuleBasePaint.shader = null
    }

    private fun drawSpeakerGlyph(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        sz: Float,
        level: Float,
        col: Int
    ) {
        val u = sz * 0.5f
        val xOff = if (level <= 0.015f) -u * 0.05f else -u * 0.14f
        val sx = cx + xOff

        speakerPath.reset()
        speakerPath.moveTo(sx - u * 0.56f, cy - u * 0.28f)
        speakerPath.lineTo(sx - u * 0.22f, cy - u * 0.28f)
        speakerPath.lineTo(sx + u * 0.18f, cy - u * 0.62f)
        speakerPath.lineTo(sx + u * 0.18f, cy + u * 0.62f)
        speakerPath.lineTo(sx - u * 0.22f, cy + u * 0.28f)
        speakerPath.lineTo(sx - u * 0.56f, cy + u * 0.28f)
        speakerPath.close()

        iconFillPaint.color = col
        canvas.drawPath(speakerPath, iconFillPaint)

        iconStrokePaint.strokeWidth = max(1.2f * dens, sz * 0.105f)
        if (level <= 0.015f) {
            iconStrokePaint.color = col
            canvas.drawLine(sx + u * 0.34f, cy - u * 0.34f, sx + u * 0.78f, cy + u * 0.34f, iconStrokePaint)
            canvas.drawLine(sx + u * 0.78f, cy - u * 0.34f, sx + u * 0.34f, cy + u * 0.34f, iconStrokePaint)
        } else {
            val w1 = ((level - 0.01f) / 0.14f).coerceIn(0.45f, 1f)
            val w2 = ((level - 0.30f) / 0.18f).coerceIn(0f, 1f)
            val w3 = ((level - 0.66f) / 0.18f).coerceIn(0f, 1f)

            val rBase = Color.red(col)
            val gBase = Color.green(col)
            val bBase = Color.blue(col)
            val aBase = Color.alpha(col)

            fun drawWave(rMul: Float, alphaFrac: Float) {
                if (alphaFrac <= 0.02f) return
                val r = u * rMul
                arcRect.set(sx + u * 0.14f - r, cy - r, sx + u * 0.14f + r, cy + r)
                iconStrokePaint.color = Color.argb((aBase * alphaFrac).roundToInt(), rBase, gBase, bBase)
                canvas.drawArc(arcRect, -42f, 84f, false, iconStrokePaint)
            }
            drawWave(0.42f, w1)
            drawWave(0.68f, w2)
            drawWave(0.94f, w3)
        }
    }

    private fun lerpArgb(c0: Int, c1: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (Color.alpha(c0) + (Color.alpha(c1) - Color.alpha(c0)) * f).roundToInt().coerceIn(0, 255)
        val r = (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * f).roundToInt().coerceIn(0, 255)
        val g = (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * f).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * f).roundToInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(autoHideRunnable)
        springRunning = false
        Choreographer.getInstance().removeFrameCallback(springCallback)
        velocityTracker?.recycle()
        velocityTracker = null
        audioExecutor.shutdownNow()
        super.onDetachedFromWindow()
    }
}
