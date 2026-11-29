package com.oclock.liquidglass

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Reusable zero-allocation vector glyph drawer sculpted to match Apple SF Symbols proportions
 * for every iOS 18 / 26 Control Center tile, media transport button, and expanded sheet.
 */
class ControlIconDrawer(private val dens: Float) {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val auxPath = Path()
    private val rect = RectF()

    fun drawIcon(
        canvas: Canvas,
        type: ControlType,
        cx: Float,
        cy: Float,
        sizePx: Float,
        tintColor: Int,
        active: Boolean = false,
        level01: Float = 0.5f,
        secondaryTint: Int = tintColor
    ) {
        val r = sizePx * 0.5f
        fillPaint.color = tintColor
        strokePaint.color = tintColor
        strokePaint.strokeWidth = (sizePx * 0.09f).coerceAtLeast(1.4f * dens)

        when (type) {
            ControlType.AIRPLANE -> drawAirplane(canvas, cx, cy, r)
            ControlType.WIFI -> drawWifi(canvas, cx, cy, r, active)
            ControlType.BLUETOOTH -> drawBluetooth(canvas, cx, cy, r)
            ControlType.CELLULAR -> drawCellular(canvas, cx, cy, r, active)
            ControlType.HOTSPOT -> drawHotspot(canvas, cx, cy, r)
            ControlType.LOCATION -> drawLocation(canvas, cx, cy, r)
            ControlType.BRIGHTNESS -> drawSun(canvas, cx, cy, r, level01)
            ControlType.VOLUME -> drawSpeaker(canvas, cx, cy, r, level01, secondaryTint)
            ControlType.ROTATION -> drawRotationLock(canvas, cx, cy, r, active)
            ControlType.MUTE -> drawBell(canvas, cx, cy, r, muted = active)
            ControlType.FLASHLIGHT -> drawFlashlight(canvas, cx, cy, r, active)
            ControlType.FOCUS -> drawMoon(canvas, cx, cy, r)
            ControlType.BATTERY -> drawBattery(canvas, cx, cy, r, level01, active)
            ControlType.TIMER -> drawTimer(canvas, cx, cy, r)
            ControlType.CAMERA -> drawCamera(canvas, cx, cy, r)
            ControlType.CALCULATOR -> drawCalculator(canvas, cx, cy, r, secondaryTint)
            ControlType.DARK_MODE -> drawContrastCircle(canvas, cx, cy, r)
            ControlType.ALARM -> drawAlarm(canvas, cx, cy, r)
            ControlType.KEEP_AWAKE -> drawKeepAwake(canvas, cx, cy, r, active)
            ControlType.LOCK_CUSTOMIZE -> drawSparkles(canvas, cx, cy, r)
            ControlType.MEDIA -> drawMusicNote(canvas, cx, cy, r)
            ControlType.CONNECTIVITY -> drawAntenna(canvas, cx, cy, r)
        }
    }

    fun drawMusicNote(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int = strokePaint.color) {
        fillPaint.color = color
        strokePaint.color = color
        path.reset()
        val s = r * 0.86f
        path.moveTo(cx - s * 0.14f, cy + s * 0.42f)
        path.lineTo(cx - s * 0.14f, cy - s * 0.48f)
        path.lineTo(cx + s * 0.56f, cy - s * 0.64f)
        path.lineTo(cx + s * 0.56f, cy + s * 0.24f)
        strokePaint.strokeWidth = (s * 0.16f).coerceAtLeast(1.4f * dens)
        canvas.drawPath(path, strokePaint)
        canvas.drawCircle(cx - s * 0.30f, cy + s * 0.44f, s * 0.23f, fillPaint)
        canvas.drawCircle(cx + s * 0.38f, cy + s * 0.26f, s * 0.23f, fillPaint)
    }

    fun drawHeart(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int = fillPaint.color) {
        fillPaint.color = color
        path.reset()
        val s = r * 0.90f
        path.moveTo(cx, cy + s * 0.72f)
        path.cubicTo(cx - s * 1.05f, cy + s * 0.10f, cx - s * 0.92f, cy - s * 0.72f, cx, cy - s * 0.28f)
        path.cubicTo(cx + s * 0.92f, cy - s * 0.72f, cx + s * 1.05f, cy + s * 0.10f, cx, cy + s * 0.72f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    fun drawAntenna(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int = strokePaint.color) {
        val s = r * 0.88f
        fillPaint.color = color
        strokePaint.color = color
        canvas.drawCircle(cx, cy - s * 0.18f, s * 0.16f, fillPaint)
        strokePaint.strokeWidth = (s * 0.15f).coerceAtLeast(1.3f * dens)
        canvas.drawLine(cx, cy - s * 0.04f, cx, cy + s * 0.78f, strokePaint)
        for (rad in floatArrayOf(s * 0.46f, s * 0.80f)) {
            rect.set(cx - rad, cy - s * 0.18f - rad, cx + rad, cy - s * 0.18f + rad)
            canvas.drawArc(rect, -42f, 84f, false, strokePaint)
            canvas.drawArc(rect, 138f, 84f, false, strokePaint)
        }
    }

    fun drawPower(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        strokePaint.color = color
        strokePaint.strokeWidth = (r * 0.21f).coerceAtLeast(1.6f * dens)
        val ar = r * 0.72f
        rect.set(cx - ar, cy - ar, cx + ar, cy + ar)
        canvas.drawArc(rect, -55f, 290f, false, strokePaint)
        canvas.drawLine(cx, cy - r * 0.92f, cx, cy - r * 0.12f, strokePaint)
    }

    fun drawPlus(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        strokePaint.color = color
        strokePaint.strokeWidth = (r * 0.22f).coerceAtLeast(1.8f * dens)
        val l = r * 0.76f
        canvas.drawLine(cx - l, cy, cx + l, cy, strokePaint)
        canvas.drawLine(cx, cy - l, cx, cy + l, strokePaint)
    }

    // Crisp Apple SF Symbol airplane (angled 45° or upright smooth swept silhouette)
    fun drawAirplane(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val s = r * 0.90f
        canvas.save()
        canvas.rotate(45f, cx, cy)
        path.reset()
        // Fuselage
        rect.set(cx - s * 0.11f, cy - s * 0.88f, cx + s * 0.11f, cy + s * 0.82f)
        path.addRoundRect(rect, s * 0.11f, s * 0.11f, Path.Direction.CW)
        // Main swept wings
        auxPath.reset()
        auxPath.moveTo(cx, cy - s * 0.34f)
        auxPath.lineTo(cx + s * 0.90f, cy + s * 0.16f)
        auxPath.lineTo(cx + s * 0.90f, cy + s * 0.32f)
        auxPath.lineTo(cx, cy + s * 0.04f)
        auxPath.lineTo(cx - s * 0.90f, cy + s * 0.32f)
        auxPath.lineTo(cx - s * 0.90f, cy + s * 0.16f)
        auxPath.close()
        path.op(auxPath, Path.Op.UNION)
        // Tail stabilizer
        auxPath.reset()
        auxPath.moveTo(cx, cy + s * 0.52f)
        auxPath.lineTo(cx + s * 0.36f, cy + s * 0.76f)
        auxPath.lineTo(cx + s * 0.36f, cy + s * 0.88f)
        auxPath.lineTo(cx, cy + s * 0.74f)
        auxPath.lineTo(cx - s * 0.36f, cy + s * 0.88f)
        auxPath.lineTo(cx - s * 0.36f, cy + s * 0.76f)
        auxPath.close()
        path.op(auxPath, Path.Op.UNION)
        canvas.drawPath(path, fillPaint)
        canvas.restore()
    }

    fun drawWifi(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean) {
        val baseY = cy + r * 0.44f
        strokePaint.strokeWidth = (r * 0.21f).coerceAtLeast(1.6f * dens)
        val oldA = strokePaint.alpha
        for ((idx, rad) in floatArrayOf(r * 0.42f, r * 0.74f, r * 1.06f).withIndex()) {
            strokePaint.alpha = if (active) 255 else (172 + idx * 8)
            rect.set(cx - rad, baseY - rad, cx + rad, baseY + rad)
            canvas.drawArc(rect, -134f, 88f, false, strokePaint)
        }
        strokePaint.alpha = oldA
        canvas.drawCircle(cx, baseY + r * 0.03f, r * 0.15f, fillPaint)
    }

    fun drawBluetooth(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val s = r * 0.86f
        path.reset()
        path.moveTo(cx - s * 0.34f, cy - s * 0.34f)
        path.lineTo(cx + s * 0.36f, cy + s * 0.34f)
        path.lineTo(cx, cy + s * 0.78f)
        path.lineTo(cx, cy - s * 0.78f)
        path.lineTo(cx + s * 0.36f, cy - s * 0.34f)
        path.lineTo(cx - s * 0.34f, cy + s * 0.34f)
        strokePaint.strokeWidth = (r * 0.17f).coerceAtLeast(1.4f * dens)
        canvas.drawPath(path, strokePaint)
    }

    fun drawCellular(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean) {
        val bw = r * 0.23f
        val gap = r * 0.14f
        val totalW = bw * 4f + gap * 3f
        val startX = cx - totalW * 0.5f
        val bot = cy + r * 0.64f
        val heights = floatArrayOf(0.34f, 0.56f, 0.78f, 1.0f)
        val oldAlpha = fillPaint.alpha
        for (i in 0 until 4) {
            val h = r * 1.28f * heights[i]
            val x = startX + i * (bw + gap)
            fillPaint.alpha = if (!active && i >= 2) (oldAlpha * 0.42f).roundToInt() else oldAlpha
            rect.set(x, bot - h, x + bw, bot)
            canvas.drawRoundRect(rect, bw * 0.5f, bw * 0.5f, fillPaint)
        }
        fillPaint.alpha = oldAlpha
    }

    // Authentic Apple Personal Hotspot interlocking 45° diagonal chain links (no infinity eyeglasses!)
    fun drawHotspot(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val s = r * 0.84f
        strokePaint.strokeWidth = (r * 0.19f).coerceAtLeast(1.5f * dens)
        canvas.save()
        canvas.rotate(-45f, cx, cy)
        val linkW = s * 0.72f
        val linkH = s * 0.42f
        val overlap = s * 0.22f
        // Left interlocking capsule arc
        rect.set(cx - linkW + overlap * 0.5f, cy - linkH * 0.5f, cx + overlap * 0.5f, cy + linkH * 0.5f)
        canvas.drawRoundRect(rect, linkH * 0.5f, linkH * 0.5f, strokePaint)
        // Right interlocking capsule arc
        rect.set(cx - overlap * 0.5f, cy - linkH * 0.5f, cx + linkW - overlap * 0.5f, cy + linkH * 0.5f)
        canvas.drawRoundRect(rect, linkH * 0.5f, linkH * 0.5f, strokePaint)
        canvas.restore()
    }

    fun drawLocation(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        path.reset()
        val s = r * 0.82f
        path.moveTo(cx + s * 0.72f, cy - s * 0.72f)
        path.lineTo(cx - s * 0.78f, cy - s * 0.08f)
        path.lineTo(cx - s * 0.08f, cy + s * 0.08f)
        path.lineTo(cx + s * 0.08f, cy + s * 0.78f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    // Authentic Apple SF Symbol sun.max.fill (crisp center + 8 short pill rays)
    fun drawSun(canvas: Canvas, cx: Float, cy: Float, r: Float, level01: Float) {
        val coreR = r * (0.33f + 0.06f * level01)
        canvas.drawCircle(cx, cy, coreR, fillPaint)
        val innerR = r * (0.52f + 0.06f * level01)
        val outerR = r * (0.76f + 0.12f * level01)
        strokePaint.strokeWidth = (r * 0.14f).coerceAtLeast(1.3f * dens)
        val oldCol = strokePaint.color
        strokePaint.color = fillPaint.color
        val rot = level01 * 20f
        for (i in 0 until 8) {
            val ang = (i * 45f + rot) * (PI / 180.0)
            val cosA = cos(ang).toFloat()
            val sinA = sin(ang).toFloat()
            canvas.drawLine(cx + cosA * innerR, cy + sinA * innerR, cx + cosA * outerR, cy + sinA * outerR, strokePaint)
        }
        strokePaint.color = oldCol
    }

    // Authentic Apple SF Symbol speaker.wave.3.fill
    fun drawSpeaker(canvas: Canvas, cx: Float, cy: Float, r: Float, level01: Float, waveTint: Int) {
        val lvl = level01.coerceIn(0f, 1f)
        val spX = cx - r * (if (lvl <= 0.02f) 0.02f else 0.14f)

        path.reset()
        path.moveTo(spX - r * 0.44f, cy - r * 0.20f)
        path.lineTo(spX - r * 0.20f, cy - r * 0.20f)
        path.lineTo(spX + r * 0.16f, cy - r * 0.54f)
        path.lineTo(spX + r * 0.16f, cy + r * 0.54f)
        path.lineTo(spX - r * 0.20f, cy + r * 0.20f)
        path.lineTo(spX - r * 0.44f, cy + r * 0.20f)
        path.close()
        canvas.drawPath(path, fillPaint)

        strokePaint.color = waveTint
        strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.4f * dens)
        if (lvl <= 0.02f) {
            val sx = spX + r * 0.42f
            canvas.drawLine(sx - r * 0.16f, cy - r * 0.16f, sx + r * 0.16f, cy + r * 0.16f, strokePaint)
            canvas.drawLine(sx + r * 0.16f, cy - r * 0.16f, sx - r * 0.16f, cy + r * 0.16f, strokePaint)
        } else {
            val oldA = strokePaint.alpha
            val wCount = when {
                lvl > 0.68f -> 3
                lvl > 0.30f -> 2
                else -> 1
            }
            val radii = floatArrayOf(r * 0.32f, r * 0.54f, r * 0.76f)
            for (i in 0 until wCount) {
                val rad = radii[i]
                strokePaint.alpha = (oldA * (1f - i * 0.14f)).roundToInt()
                rect.set(spX + r * 0.10f - rad, cy - rad, spX + r * 0.10f + rad, cy + rad)
                canvas.drawArc(rect, -44f, 88f, false, strokePaint)
            }
            strokePaint.alpha = oldA
        }
    }

    // Authentic Apple SF Symbol lock.rotation (sleek open circular arrow around crisp padlock)
    fun drawRotationLock(canvas: Canvas, cx: Float, cy: Float, r: Float, locked: Boolean) {
        strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.4f * dens)
        val ar = r * 0.74f
        rect.set(cx - ar, cy - ar, cx + ar, cy + ar)
        canvas.drawArc(rect, -32f, 266f, false, strokePaint)
        val rad = -32f * (PI / 180.0)
        val ax = cx + ar * cos(rad).toFloat()
        val ay = cy + ar * sin(rad).toFloat()
        path.reset()
        path.moveTo(ax + r * 0.02f, ay + r * 0.18f)
        path.lineTo(ax - r * 0.22f, ay - r * 0.10f)
        path.lineTo(ax + r * 0.16f, ay - r * 0.14f)
        path.close()
        canvas.drawPath(path, fillPaint)

        // Padlock body & shackle
        val pw = r * 0.46f
        val ph = r * 0.36f
        rect.set(cx - pw * 0.5f, cy - r * 0.02f, cx + pw * 0.5f, cy + ph)
        canvas.drawRoundRect(rect, r * 0.09f, r * 0.09f, fillPaint)
        rect.set(cx - r * 0.14f, cy - r * 0.28f, cx + r * 0.14f, cy + r * 0.02f)
        if (locked) {
            canvas.drawArc(rect, 180f, 180f, false, strokePaint)
        } else {
            canvas.drawArc(rect, 180f, 125f, false, strokePaint)
        }
    }

    // Authentic Apple SF Symbol bell.fill / bell.slash.fill
    fun drawBell(canvas: Canvas, cx: Float, cy: Float, r: Float, muted: Boolean) {
        path.reset()
        val s = r * 0.86f
        path.moveTo(cx - s * 0.56f, cy + s * 0.34f)
        path.lineTo(cx - s * 0.42f, cy + s * 0.14f)
        path.cubicTo(cx - s * 0.42f, cy - s * 0.48f, cx + s * 0.42f, cy - s * 0.48f, cx + s * 0.42f, cy + s * 0.14f)
        path.lineTo(cx + s * 0.56f, cy + s * 0.34f)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.drawCircle(cx, cy - s * 0.55f, s * 0.10f, fillPaint)
        canvas.drawCircle(cx, cy + s * 0.52f, s * 0.15f, fillPaint)
        if (muted) {
            strokePaint.strokeWidth = (r * 0.17f).coerceAtLeast(1.5f * dens)
            canvas.drawLine(cx - s * 0.60f, cy - s * 0.60f, cx + s * 0.60f, cy + s * 0.60f, strokePaint)
        }
    }

    // Authentic Apple SF Symbol flashlight.on/off.fill
    fun drawFlashlight(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean) {
        val s = r * 0.90f
        if (active) {
            // Subtle beam rays above flashlight head
            strokePaint.strokeWidth = (r * 0.13f).coerceAtLeast(1.2f * dens)
            canvas.drawLine(cx, cy - s * 0.86f, cx, cy - s * 0.66f, strokePaint)
            canvas.drawLine(cx - s * 0.38f, cy - s * 0.80f, cx - s * 0.24f, cy - s * 0.64f, strokePaint)
            canvas.drawLine(cx + s * 0.38f, cy - s * 0.80f, cx + s * 0.24f, cy - s * 0.64f, strokePaint)
        }
        path.reset()
        val offY = if (active) s * 0.12f else 0f
        path.moveTo(cx - s * 0.34f, cy - s * 0.56f + offY)
        path.lineTo(cx + s * 0.34f, cy - s * 0.56f + offY)
        path.lineTo(cx + s * 0.34f, cy - s * 0.28f + offY)
        path.lineTo(cx + s * 0.17f, cy - s * 0.08f + offY)
        path.lineTo(cx + s * 0.17f, cy + s * 0.66f + offY * 0.3f)
        path.lineTo(cx - s * 0.17f, cy + s * 0.66f + offY * 0.3f)
        path.lineTo(cx - s * 0.17f, cy - s * 0.08f + offY)
        path.lineTo(cx - s * 0.34f, cy - s * 0.28f + offY)
        path.close()
        if (active) {
            canvas.drawPath(path, fillPaint)
            val prevCol = fillPaint.color
            fillPaint.color = Color.argb(180, 24, 28, 36)
            canvas.drawCircle(cx, cy + s * 0.20f + offY, s * 0.08f, fillPaint)
            fillPaint.color = prevCol
        } else {
            strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.3f * dens)
            canvas.drawPath(path, strokePaint)
            canvas.drawLine(cx - s * 0.32f, cy - s * 0.32f, cx + s * 0.32f, cy - s * 0.32f, strokePaint)
            canvas.drawCircle(cx, cy + s * 0.18f, s * 0.08f, fillPaint)
        }
    }

    fun drawMoon(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        path.reset()
        val mr = r * 0.72f
        path.addCircle(cx, cy, mr, Path.Direction.CW)
        auxPath.reset()
        auxPath.addCircle(cx + mr * 0.45f, cy - mr * 0.32f, mr * 0.76f, Path.Direction.CW)
        path.op(auxPath, Path.Op.DIFFERENCE)
        canvas.drawPath(path, fillPaint)
    }

    fun drawBattery(canvas: Canvas, cx: Float, cy: Float, r: Float, level01: Float, charging: Boolean) {
        strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.3f * dens)
        val bw = r * 1.42f
        val bh = r * 0.80f
        rect.set(cx - bw * 0.5f - r * 0.05f, cy - bh * 0.5f, cx + bw * 0.5f - r * 0.05f, cy + bh * 0.5f)
        canvas.drawRoundRect(rect, r * 0.22f, r * 0.22f, strokePaint)
        // Right cap
        rect.set(cx + bw * 0.5f + r * 0.03f, cy - bh * 0.20f, cx + bw * 0.5f + r * 0.15f, cy + bh * 0.20f)
        canvas.drawRoundRect(rect, r * 0.06f, r * 0.06f, fillPaint)
        // Inner charge level
        val pad = r * 0.15f
        val innerMaxW = bw - pad * 2f
        val fillW = max(r * 0.16f, innerMaxW * level01.coerceIn(0.06f, 1f))
        rect.set(cx - bw * 0.5f - r * 0.05f + pad, cy - bh * 0.5f + pad, cx - bw * 0.5f - r * 0.05f + pad + fillW, cy + bh * 0.5f - pad)
        val oldCol = fillPaint.color
        if (charging) fillPaint.color = 0xFF30D158.toInt()
        canvas.drawRoundRect(rect, r * 0.10f, r * 0.10f, fillPaint)
        fillPaint.color = oldCol
    }

    // Authentic Apple SF Symbol timer (stopwatch with top & 45° side pushers)
    fun drawTimer(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        strokePaint.strokeWidth = (r * 0.16f).coerceAtLeast(1.3f * dens)
        val tr = r * 0.64f
        val ty = cy + r * 0.12f
        canvas.drawCircle(cx, ty, tr, strokePaint)
        // Top crown button
        canvas.drawLine(cx - r * 0.22f, ty - tr - r * 0.20f, cx + r * 0.22f, ty - tr - r * 0.20f, strokePaint)
        canvas.drawLine(cx, ty - tr - r * 0.20f, cx, ty - tr, strokePaint)
        // Side 45° pusher
        canvas.drawLine(cx + tr * 0.72f, ty - tr * 0.72f, cx + tr * 0.96f, ty - tr * 0.96f, strokePaint)
        // Hand & center hub
        canvas.drawLine(cx, ty, cx + r * 0.30f, ty - r * 0.26f, strokePaint)
        canvas.drawCircle(cx, ty, r * 0.10f, fillPaint)
    }

    fun drawCamera(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        strokePaint.strokeWidth = (r * 0.16f).coerceAtLeast(1.3f * dens)
        val s = r * 0.84f
        rect.set(cx - s * 0.84f, cy - s * 0.42f, cx + s * 0.84f, cy + s * 0.64f)
        canvas.drawRoundRect(rect, s * 0.24f, s * 0.24f, strokePaint)
        path.reset()
        path.moveTo(cx - s * 0.40f, cy - s * 0.42f)
        path.lineTo(cx - s * 0.22f, cy - s * 0.70f)
        path.lineTo(cx + s * 0.22f, cy - s * 0.70f)
        path.lineTo(cx + s * 0.40f, cy - s * 0.42f)
        canvas.drawPath(path, strokePaint)
        canvas.drawCircle(cx, cy + s * 0.11f, s * 0.29f, strokePaint)
    }

    // Crisp iOS Calculator glyph (rounded capsule bezel + screen strip + rounded button pads)
    fun drawCalculator(canvas: Canvas, cx: Float, cy: Float, r: Float, accentColor: Int) {
        val bw = r * 1.14f
        val bh = r * 1.50f
        rect.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f)
        strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.3f * dens)
        canvas.drawRoundRect(rect, r * 0.28f, r * 0.28f, strokePaint)
        // Screen bar
        rect.set(cx - bw * 0.32f, cy - bh * 0.33f, cx + bw * 0.32f, cy - bh * 0.15f)
        canvas.drawRoundRect(rect, r * 0.08f, r * 0.08f, fillPaint)
        // 3x2 rounded pads
        val dotR = r * 0.095f
        val oldCol = fillPaint.color
        for (row in 0..1) {
            for (col in 0..2) {
                val dx = cx + (col - 1) * bw * 0.24f
                val dy = cy + bh * (0.07f + row * 0.22f)
                fillPaint.color = if (col == 2) accentColor else oldCol
                canvas.drawCircle(dx, dy, dotR, fillPaint)
            }
        }
        fillPaint.color = oldCol
    }

    fun drawContrastCircle(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val cr = r * 0.70f
        strokePaint.strokeWidth = (r * 0.16f).coerceAtLeast(1.4f * dens)
        canvas.drawCircle(cx, cy, cr, strokePaint)
        rect.set(cx - cr, cy - cr, cx + cr, cy + cr)
        canvas.drawArc(rect, -90f, 180f, true, fillPaint)
    }

    fun drawAlarm(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.3f * dens)
        val ar = r * 0.60f
        val ay = cy + r * 0.08f
        canvas.drawCircle(cx, ay, ar, strokePaint)
        // Bell ears
        canvas.drawLine(cx - r * 0.66f, cy - r * 0.42f, cx - r * 0.36f, cy - r * 0.70f, strokePaint)
        canvas.drawLine(cx + r * 0.36f, cy - r * 0.70f, cx + r * 0.66f, cy - r * 0.42f, strokePaint)
        // Hands
        canvas.drawLine(cx, ay, cx, ay - r * 0.30f, strokePaint)
        canvas.drawLine(cx, ay, cx + r * 0.26f, ay + r * 0.16f, strokePaint)
    }

    fun drawKeepAwake(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean) {
        strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.3f * dens)
        path.reset()
        path.moveTo(cx - r * 0.78f, cy)
        path.quadTo(cx, cy - r * 0.62f, cx + r * 0.78f, cy)
        path.quadTo(cx, cy + r * 0.62f, cx - r * 0.78f, cy)
        path.close()
        canvas.drawPath(path, strokePaint)
        canvas.drawCircle(cx, cy, if (active) r * 0.28f else r * 0.20f, fillPaint)
    }

    fun drawSparkles(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        fun star4(sx: Float, sy: Float, sr: Float) {
            path.reset()
            path.moveTo(sx, sy - sr)
            path.quadTo(sx, sy, sx + sr, sy)
            path.quadTo(sx, sy, sx, sy + sr)
            path.quadTo(sx, sy, sx - sr, sy)
            path.quadTo(sx, sy, sx, sy - sr)
            path.close()
            canvas.drawPath(path, fillPaint)
        }
        star4(cx - r * 0.14f, cy + r * 0.08f, r * 0.64f)
        star4(cx + r * 0.46f, cy - r * 0.46f, r * 0.28f)
    }

    // Authentic Apple AirPlay Audio icon (3 concentric circles open at bottom + crisp triangle pointing in)
    fun drawAirPlay(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        strokePaint.color = color
        fillPaint.color = color
        strokePaint.strokeWidth = (r * 0.14f).coerceAtLeast(1.1f * dens)
        val ay = cy - r * 0.08f
        for (rad in floatArrayOf(r * 0.34f, r * 0.62f, r * 0.90f)) {
            rect.set(cx - rad, ay - rad, cx + rad, ay + rad)
            canvas.drawArc(rect, 132f, 276f, false, strokePaint)
        }
        path.reset()
        path.moveTo(cx - r * 0.34f, cy + r * 0.78f)
        path.lineTo(cx, cy + r * 0.24f)
        path.lineTo(cx + r * 0.34f, cy + r * 0.78f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    // Crisp Apple SF Symbol media transport glyphs (backward.fill, forward.fill, Play, Pause)
    fun drawTransport(canvas: Canvas, cx: Float, cy: Float, r: Float, kind: Int, color: Int) {
        fillPaint.color = color
        when (kind) {
            0 -> { // Play
                path.reset()
                path.moveTo(cx - r * 0.38f, cy - r * 0.56f)
                path.lineTo(cx + r * 0.56f, cy)
                path.lineTo(cx - r * 0.38f, cy + r * 0.56f)
                path.close()
                canvas.drawPath(path, fillPaint)
            }
            1 -> { // Pause
                val bw = r * 0.27f
                rect.set(cx - r * 0.41f, cy - r * 0.52f, cx - r * 0.41f + bw, cy + r * 0.52f)
                canvas.drawRoundRect(rect, bw * 0.35f, bw * 0.35f, fillPaint)
                rect.set(cx + r * 0.41f - bw, cy - r * 0.52f, cx + r * 0.41f, cy + r * 0.52f)
                canvas.drawRoundRect(rect, bw * 0.35f, bw * 0.35f, fillPaint)
            }
            -1 -> { // Prev (◀◀ backward.fill)
                for (off in floatArrayOf(-r * 0.56f, -r * 0.04f)) {
                    path.reset()
                    path.moveTo(cx + off, cy)
                    path.lineTo(cx + off + r * 0.54f, cy - r * 0.40f)
                    path.lineTo(cx + off + r * 0.54f, cy + r * 0.40f)
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
            }
            2 -> { // Next (▶▶ forward.fill)
                for (off in floatArrayOf(-r * 0.50f, r * 0.02f)) {
                    path.reset()
                    path.moveTo(cx + off, cy - r * 0.40f)
                    path.lineTo(cx + off + r * 0.54f, cy)
                    path.lineTo(cx + off, cy + r * 0.40f)
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
            }
        }
    }
}
