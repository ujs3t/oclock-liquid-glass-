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
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Floating iOS-style Liquid Glass Volume Capsule:
 * - Appears smoothly in compact pill form when hardware Volume Up/Down is pressed.
 * - Tapping expands elastically into a wider touch-interactive Liquid Glass slider.
 * - Dragging (from either compact or expanded) scrubs smoothly 0%..100% with elastic rubber-band overscroll at min/max.
 * - All transitions run on zero-layout-thrash Choreographer spring physics + GPU CARD_AGSL Liquid Glass refraction & blur.
 */
@SuppressLint("ClickableViewAccessibility")
class VolumeCapsuleView(
    context: Context,
    private val backdrop: LiquidGlassShaders.BackdropState,
    private val perf: PerfMonitor,
    private val onHaptic: (String) -> Unit
) : View(context) {

    private val dens = resources.displayMetrics.density
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private val glassHelper = LiquidGlassCardHelper(
        backdrop = backdrop,
        perf = perf,
        radiusDp = 25f,
        bezelDp = 14f,
        thickDp = 18f,
        ior = 1.50f,
        shadowInt = 0f,
        innerShadow = 0f,
        useBlurredBackdrop = true,
        crystalGlassMode = true,
        clockInnerOp = 0.96f,
        clockInnerThick = 0.28f,
        clockInnerAngleDeg = 72f,
        clockInnerFade = 0.85f,
        clockInnerColor = Color.WHITE,
        crystalBlur = 0.56f
    )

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

    private var pressFrac = 0f
    private var pressVel = 0f
    private var targetPress = 0f

    private var bumpScale = 0f
    private var bumpVel = 0f

    private var springRunning = false
    private var lastFrameNs = 0L

    // Audio sync state
    private var lastCommittedStep = -1
    private var lastSelfAudioChangeMs = 0L

    // Touch tracking
    private val touchSlop = min(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), 5.5f * dens)
    private var activePtrId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var wasExpandedOnDown = false
    private var isDragging = false
    private var dragAnchorY = 0f
    private var dragBaseLevel = 0.5f
    private var edgeHapticFired = false

    // Latest drawn pill bounds in local view coordinates
    private var curPillLeft = 0f
    private var curPillTop = 0f
    private var curPillRight = 0f
    private var curPillBot = 0f
    private var curInTop = 0f
    private var curInBot = 0f

    // Reusable Paints & Paths (zero per-frame allocations in onDraw)
    private val trackPath = Path()
    private val trackRect = RectF()
    private val fillRect = RectF()
    private val speakerPath = Path()
    private val arcRect = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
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
        if (!isDragging && activePtrId == MotionEvent.INVALID_POINTER_ID) {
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

    fun desiredWidthPx(): Int = (82f * dens).roundToInt()
    fun desiredHeightPx(): Int = (248f * dens).roundToInt()

    private fun readMaxVolume(): Int =
        max(1, try { audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15 } catch (_: Throwable) { 15 })

    private fun readCurVolume(): Int =
        try { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8 } catch (_: Throwable) { 8 }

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
            fillFrac = newFrac
            fillVel = 0f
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
        scheduleAutoHide(if (targetExpand > 0.5f) 3000L else 2100L)
    }

    fun onExternalVolumeChanged(curVol: Int, maxVol: Int) {
        if (isDragging || SystemClock.uptimeMillis() - lastSelfAudioChangeMs < 240L) return
        val safeMax = max(1, maxVol)
        val newFrac = (curVol.toFloat() / safeMax).coerceIn(0f, 1f)
        lastCommittedStep = curVol
        if (targetShow <= 0.01f && showFrac <= 0.05f) {
            targetExpand = 0f
            expandFrac = 0f
            expandVel = 0f
        }
        targetFill = newFrac
        targetShow = 1f
        if (visibility != VISIBLE) visibility = VISIBLE
        wakeSpring()
        scheduleAutoHide(if (targetExpand > 0.5f) 3000L else 2100L)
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
        targetShow = 0f
        targetRubber = 0f
        targetPress = 0f
        wakeSpring()
    }

    fun containsScreenTouch(rawX: Float, rawY: Float): Boolean {
        if (visibility != VISIBLE || showFrac < 0.08f) return false
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val lx = rawX - loc[0]
        val ly = rawY - loc[1]
        val pad = if (targetExpand > 0.5f) 12f * dens else 18f * dens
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

            // 1) Show/Hide spring (light elastic pop on enter, soft silky fade on exit)
            val sOmega = if (targetShow > 0.5f) 23.0f else 19.0f
            val sZeta = if (targetShow > 0.5f) 0.74f else 0.90f
            val sA = (targetShow - showFrac) * (sOmega * sOmega) - showVel * (2f * sZeta * sOmega)
            showVel += sA * dt
            showFrac = (showFrac + showVel * dt).coerceIn(0f, 1.08f)

            // 2) Compact <-> Expanded rubbery spring
            val eOmega = 20.5f
            val eZeta = 0.66f
            val eA = (targetExpand - expandFrac) * (eOmega * eOmega) - expandVel * (2f * eZeta * eOmega)
            expandVel += eA * dt
            expandFrac = (expandFrac + expandVel * dt).coerceIn(-0.04f, 1.09f)

            // 3) Liquid fill spring
            val fOmega = if (isDragging) 42.0f else 26.0f
            val fZeta = if (isDragging) 0.90f else 0.78f
            val fA = (targetFill - fillFrac) * (fOmega * fOmega) - fillVel * (2f * fZeta * fOmega)
            fillVel += fA * dt
            fillFrac = (fillFrac + fillVel * dt).coerceIn(0f, 1f)

            // 4) Rubber-band overscroll spring (anchors opposite edge & stretches elastically)
            val rOmega = if (isDragging) 40.0f else 22.0f
            val rZeta = if (isDragging) 0.88f else 0.55f
            val rA = (targetRubber - rubberFrac) * (rOmega * rOmega) - rubberVel * (2f * rZeta * rOmega)
            rubberVel += rA * dt
            rubberFrac = (rubberFrac + rubberVel * dt).coerceIn(-1.25f, 1.25f)

            // 5) Press squash spring
            val pOmega = 34.0f
            val pZeta = 0.82f
            val pA = (targetPress - pressFrac) * (pOmega * pOmega) - pressVel * (2f * pZeta * pOmega)
            pressVel += pA * dt
            pressFrac = (pressFrac + pressVel * dt).coerceIn(0f, 1.1f)

            // 6) Volume step bounce impulse
            val bOmega = 24.0f
            val bZeta = 0.58f
            val bA = -bumpScale * (bOmega * bOmega) - bumpVel * (2f * bZeta * bOmega)
            bumpVel += bA * dt
            bumpScale = (bumpScale + bumpVel * dt).coerceIn(-0.12f, 0.12f)

            alpha = showFrac.coerceIn(0f, 1f)
            invalidate()

            val settled =
                abs(targetShow - showFrac) < 0.003f && abs(showVel) < 0.012f &&
                abs(targetExpand - expandFrac) < 0.003f && abs(expandVel) < 0.012f &&
                abs(targetFill - fillFrac) < 0.002f && abs(fillVel) < 0.012f &&
                abs(targetRubber - rubberFrac) < 0.003f && abs(rubberVel) < 0.015f &&
                abs(targetPress - pressFrac) < 0.003f && abs(pressVel) < 0.015f &&
                abs(bumpScale) < 0.002f && abs(bumpVel) < 0.012f

            if (settled) {
                showFrac = targetShow
                expandFrac = targetExpand
                fillFrac = targetFill
                rubberFrac = targetRubber
                pressFrac = targetPress
                bumpScale = 0f
                showVel = 0f; expandVel = 0f; fillVel = 0f; rubberVel = 0f; pressVel = 0f; bumpVel = 0f
                springRunning = false
                alpha = showFrac.coerceIn(0f, 1f)
                if (targetShow <= 0.001f) {
                    isDragging = false
                    activePtrId = MotionEvent.INVALID_POINTER_ID
                    visibility = GONE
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
            lastSelfAudioChangeMs = SystemClock.uptimeMillis()
            try {
                audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
            } catch (_: Throwable) {}
            onHaptic(if (step == 0 || step == maxV) "pop" else "tick")
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (visibility != VISIBLE || showFrac < 0.1f) return false

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pad = if (targetExpand > 0.5f) 12f * dens else 18f * dens
                val inside = ev.x >= curPillLeft - pad && ev.x <= curPillRight + pad &&
                    ev.y >= curPillTop - pad && ev.y <= curPillBot + pad
                if (!inside) return false

                handler.removeCallbacks(autoHideRunnable)
                targetShow = 1f
                parent?.requestDisallowInterceptTouchEvent(true)
                activePtrId = ev.getPointerId(0)
                downX = ev.x
                downY = ev.y
                wasExpandedOnDown = targetExpand > 0.5f
                isDragging = false
                edgeHapticFired = false
                targetPress = 1f
                wakeSpring()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(activePtrId)
                if (idx < 0) return true
                val cx = ev.getX(idx)
                val cy = ev.getY(idx)
                val dx = cx - downX
                val dy = cy - downY

                if (!isDragging && hypot(dx, dy) > touchSlop) {
                    isDragging = true
                    dragBaseLevel = targetFill
                    dragAnchorY = cy
                    if (targetExpand < 0.5f) {
                        targetExpand = 1f
                        onHaptic("pop")
                    }
                }

                if (isDragging) {
                    val trackTravel = 142f * dens
                    val rawLevel = dragBaseLevel - (cy - dragAnchorY) / trackTravel
                    if (rawLevel > 1f) {
                        // Clamp excess tracking past 1.28 so pulling back down responds right away with zero dead zone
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
        val wasTap = !cancelled && !isDragging
        isDragging = false
        activePtrId = MotionEvent.INVALID_POINTER_ID
        targetPress = 0f
        targetRubber = 0f

        if (wasTap) {
            if (!wasExpandedOnDown) {
                targetExpand = 1f
                bumpVel += 0.35f
                onHaptic("pop")
            } else {
                val span = max(1f, curInBot - curInTop)
                val tappedLevel = ((curInBot - upY) / span).coerceIn(0f, 1f)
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
        scheduleAutoHide(if (targetExpand > 0.5f) 3000L else 2100L)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0 || showFrac <= 0.002f) return
        val e = expandFrac
        val eClamped = e.coerceIn(0f, 1.06f)

        val baseW = (22f + 28f * e) * dens
        val baseH = (122f + 64f * e) * dens
        val rightInset = (10f + 3f * eClamped) * dens

        val sC = showFrac.coerceIn(0f, 1.06f)
        val slideRightPx = (1f - sC) * (34f * dens)
        val showScale = 0.78f + 0.22f * sC
        val stretchAmt = abs(rubberFrac)

        val scaleY = showScale * (1f - 0.032f * pressFrac + bumpScale + stretchAmt * 0.088f)
        val scaleX = showScale * (1f - 0.025f * pressFrac - bumpScale * 0.45f - stretchAmt * 0.045f)

        val curW = max(14f * dens, baseW * scaleX)
        val curH = max(56f * dens, baseH * scaleY)
        val curR = min(curW * 0.5f, ((11f + 14f * e).coerceAtLeast(8f)) * dens * scaleX)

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

        val glassTint = if (isLightWall) Color.argb(46, 232, 238, 248) else Color.argb(34, 255, 255, 255)
        val bezelPx = min(15f * dens, curW * 0.42f)
        val thickPx = min(18.5f * dens, curW * 0.48f)
        glassHelper.drawRect(
            view = this,
            canvas = canvas,
            glassBgColor = glassTint,
            localLeft = pillLeft,
            localTop = pillTop,
            localW = curW,
            localH = curH,
            radiusPx = curR,
            originX = x + pillLeft,
            originY = y + pillTop,
            bezelPxOverride = bezelPx,
            thickPxOverride = thickPx,
            crystalBlurOverride = 0.56f
        )

        // Inner recessed glass channel + liquid white volume bar
        val inInset = (2.2f + 0.7f * eClamped) * dens
        val inLeft = pillLeft + inInset
        val inTop = pillTop + inInset
        val inRight = pillRight - inInset
        val inBot = pillBot - inInset
        val inR = max(2f * dens, curR - inInset)
        curInTop = inTop
        curInBot = inBot

        val lvl = fillFrac.coerceIn(0f, 1f)
        val fillH = (inBot - inTop) * lvl
        val fillTop = inBot - fillH

        trackRect.set(inLeft, inTop, inRight, inBot)
        trackPath.reset()
        trackPath.addRoundRect(trackRect, inR, inR, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(trackPath)

        // Subtle recessed track contrast so remaining headroom reads cleanly over bright or dark walls
        trackPaint.color = if (isLightWall) Color.argb(44, 14, 18, 28) else Color.argb(48, 8, 10, 16)
        canvas.drawRect(trackRect, trackPaint)

        if (fillH > 0.4f) {
            fillRect.set(inLeft, fillTop, inRight, inBot)
            fillPaint.color = Color.argb(242, 255, 255, 255)
            canvas.drawRect(fillRect, fillPaint)

            // Crisp luminous top liquid meniscus highlight
            sheenPaint.color = Color.argb(95, 255, 255, 255)
            canvas.drawRect(inLeft, fillTop, inRight, min(inBot, fillTop + 1.4f * dens), sheenPaint)
        }
        canvas.restore()

        // Dynamic adaptive speaker glyph near bottom of capsule
        val expNorm = e.coerceIn(0f, 1f)
        val iconCy = inBot - (11.5f + 9.0f * expNorm) * dens
        val iconSz = (10.5f + 8.5f * expNorm) * dens
        val cov = ((iconCy + iconSz * 0.16f - fillTop) / max(1f, iconSz * 0.65f)).coerceIn(0f, 1f)
        val iconCol = lerpArgb(Color.WHITE, 0xFF141822.toInt(), cov)
        drawSpeakerGlyph(canvas, pillCenterX, iconCy, iconSz, lvl, iconCol)

        // Subtle crisp percentage badge at top of expanded capsule
        if (expNorm > 0.28f) {
            val lblAlpha = ((expNorm - 0.28f) / 0.72f).coerceIn(0f, 1f)
            val lblY = inTop + 15.5f * dens
            val topCov = ((lblY + 3f * dens - fillTop) / max(1f, 8f * dens)).coerceIn(0f, 1f)
            val lblCol = lerpArgb(Color.WHITE, 0xFF141822.toInt(), topCov)
            pctPaint.textSize = (9.5f + 0.8f * expNorm) * dens
            pctPaint.color = Color.argb((220 * lblAlpha).roundToInt().coerceIn(0, 255), Color.red(lblCol), Color.green(lblCol), Color.blue(lblCol))
            canvas.drawText("${(lvl * 100f).roundToInt()}%", pillCenterX, lblY, pctPaint)
        }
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

        iconStrokePaint.strokeWidth = max(1.1f * dens, sz * 0.105f)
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
        super.onDetachedFromWindow()
    }
}
