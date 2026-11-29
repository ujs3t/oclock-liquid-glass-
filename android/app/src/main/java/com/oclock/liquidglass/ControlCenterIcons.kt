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
 * Reusable zero-allocation vector glyph drawer for all iOS-style Control Center icons.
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
        strokePaint.strokeWidth = (sizePx * 0.088f).coerceAtLeast(1.4f * dens)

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
        val s = r * 0.85f
        path.moveTo(cx - s * 0.12f, cy + s * 0.42f)
        path.lineTo(cx - s * 0.12f, cy - s * 0.48f)
        path.lineTo(cx + s * 0.56f, cy - s * 0.64f)
        path.lineTo(cx + s * 0.56f, cy + s * 0.24f)
        strokePaint.strokeWidth = s * 0.16f
        canvas.drawPath(path, strokePaint)
        canvas.drawCircle(cx - s * 0.30f, cy + s * 0.44f, s * 0.23f, fillPaint)
        canvas.drawCircle(cx + s * 0.38f, cy + s * 0.26f, s * 0.23f, fillPaint)
    }

    fun drawHeart(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int = fillPaint.color) {
        fillPaint.color = color
        path.reset()
        val s = r * 0.92f
        path.moveTo(cx, cy + s * 0.72f)
        path.cubicTo(cx - s * 1.05f, cy + s * 0.10f, cx - s * 0.92f, cy - s * 0.72f, cx, cy - s * 0.28f)
        path.cubicTo(cx + s * 0.92f, cy - s * 0.72f, cx + s * 1.05f, cy + s * 0.10f, cx, cy + s * 0.72f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    fun drawAntenna(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int = strokePaint.color) {
        val s = r * 0.9f
        fillPaint.color = color
        strokePaint.color = color
        canvas.drawCircle(cx, cy - s * 0.18f, s * 0.17f, fillPaint)
        strokePaint.strokeWidth = s * 0.15f
        canvas.drawLine(cx, cy - s * 0.05f, cx, cy + s * 0.78f, strokePaint)
        for (rad in floatArrayOf(s * 0.46f, s * 0.80f)) {
            rect.set(cx - rad, cy - s * 0.18f - rad, cx + rad, cy - s * 0.18f + rad)
            canvas.drawArc(rect, -42f, 84f, false, strokePaint)
            canvas.drawArc(rect, 138f, 84f, false, strokePaint)
        }
    }

    fun drawPower(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        strokePaint.color = color
        strokePaint.strokeWidth = (r * 0.21f).coerceAtLeast(1.6f * dens)
        val ar = r * 0.74f
        rect.set(cx - ar, cy - ar, cx + ar, cy + ar)
        canvas.drawArc(rect, -55f, 290f, false, strokePaint)
        canvas.drawLine(cx, cy - r * 0.92f, cx, cy - r * 0.12f, strokePaint)
    }

    fun drawPlus(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        strokePaint.color = color
        strokePaint.strokeWidth = (r * 0.22f).coerceAtLeast(1.8f * dens)
        val l = r * 0.78f
        canvas.drawLine(cx - l, cy, cx + l, cy, strokePaint)
        canvas.drawLine(cx, cy - l, cx, cy + l, strokePaint)
    }

    fun drawAirplane(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        path.reset()
        val s = r * 0.94f
        // Crisp iOS angled airplane silhouette pointing up-right / top
        path.moveTo(cx, cy - s * 0.88f)
        path.lineTo(cx + s * 0.15f, cy - s * 0.30f)
        path.lineTo(cx + s * 0.88f, cy + s * 0.10f)
        path.lineTo(cx + s * 0.88f, cy + s * 0.28f)
        path.lineTo(cx + s * 0.15f, cy + s * 0.12f)
        path.lineTo(cx + s * 0.12f, cy + s * 0.56f)
        path.lineTo(cx + s * 0.36f, cy + s * 0.76f)
        path.lineTo(cx + s * 0.36f, cy + s * 0.90f)
        path.lineTo(cx, cy + s * 0.80f)
        path.lineTo(cx - s * 0.36f, cy + s * 0.90f)
        path.lineTo(cx - s * 0.36f, cy + s * 0.76f)
        path.lineTo(cx - s * 0.12f, cy + s * 0.56f)
        path.lineTo(cx - s * 0.15f, cy + s * 0.12f)
        path.lineTo(cx - s * 0.88f, cy + s * 0.28f)
        path.lineTo(cx - s * 0.88f, cy + s * 0.10f)
        path.lineTo(cx - s * 0.15f, cy - s * 0.30f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    fun drawWifi(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean) {
        val baseY = cy + r * 0.44f
        strokePaint.strokeWidth = (r * 0.20f).coerceAtLeast(1.5f * dens)
        val oldA = strokePaint.alpha
        for ((idx, rad) in floatArrayOf(r * 0.42f, r * 0.74f, r * 1.06f).withIndex()) {
            strokePaint.alpha = if (active) 255 else (165 + idx * 10)
            rect.set(cx - rad, baseY - rad, cx + rad, baseY + rad)
            canvas.drawArc(rect, -135f, 90f, false, strokePaint)
        }
        strokePaint.alpha = oldA
        canvas.drawCircle(cx, baseY + r * 0.03f, r * 0.14f, fillPaint)
    }

    fun drawBluetooth(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val s = r * 0.86f
        path.reset()
        path.moveTo(cx - s * 0.38f, cy - s * 0.36f)
        path.lineTo(cx + s * 0.40f, cy + s * 0.36f)
        path.lineTo(cx, cy + s * 0.80f)
        path.lineTo(cx, cy - s * 0.80f)
        path.lineTo(cx + s * 0.40f, cy - s * 0.36f)
        path.lineTo(cx - s * 0.38f, cy + s * 0.36f)
        strokePaint.strokeWidth = (r * 0.18f).coerceAtLeast(1.4f * dens)
        canvas.drawPath(path, strokePaint)
    }

    fun drawCellular(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean) {
        val bw = r * 0.24f
        val gap = r * 0.14f
        val totalW = bw * 4f + gap * 3f
        val startX = cx - totalW * 0.5f
        val bot = cy + r * 0.68f
        val heights = floatArrayOf(0.36f, 0.58f, 0.80f, 1.0f)
        val oldAlpha = fillPaint.alpha
        for (i in 0 until 4) {
            val h = r * 1.36f * heights[i]
            val x = startX + i * (bw + gap)
            fillPaint.alpha = if (!active && i >= 2) (oldAlpha * 0.42f).roundToInt() else oldAlpha
            rect.set(x, bot - h, x + bw, bot)
            canvas.drawRoundRect(rect, bw * 0.5f, bw * 0.5f, fillPaint)
        }
        fillPaint.alpha = oldAlpha
    }

    fun drawHotspot(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        strokePaint.strokeWidth = (r * 0.18f).coerceAtLeast(1.4f * dens)
        val loopR = r * 0.34f
        val offset = r * 0.25f
        rect.set(cx - offset - loopR, cy - loopR, cx - offset + loopR, cy + loopR)
        canvas.drawArc(rect, 32f, 296f, false, strokePaint)
        rect.set(cx + offset - loopR, cy - loopR, cx + offset + loopR, cy + loopR)
        canvas.drawArc(rect, 212f, 296f, false, strokePaint)
    }

    fun drawLocation(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        path.reset()
        val s = r * 0.85f
        path.moveTo(cx + s * 0.72f, cy - s * 0.72f)
        path.lineTo(cx - s * 0.78f, cy - s * 0.10f)
        path.lineTo(cx - s * 0.08f, cy + s * 0.08f)
        path.lineTo(cx + s * 0.10f, cy + s * 0.78f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    fun drawSun(canvas: Canvas, cx: Float, cy: Float, r: Float, level01: Float) {
        val coreR = r * (0.34f + 0.06f * level01)
        canvas.drawCircle(cx, cy, coreR, fillPaint)
        val rayR = r * (0.64f + 0.12f * level01)
        val dotR = r * 0.085f
        for (i in 0 until 8) {
            val ang = (i * 45f + level01 * 22f) * (PI / 180.0)
            val dx = (cx + cos(ang) * rayR).toFloat()
            val dy = (cy + sin(ang) * rayR).toFloat()
            canvas.drawCircle(dx, dy, dotR, fillPaint)
        }
    }

    fun drawSpeaker(canvas: Canvas, cx: Float, cy: Float, r: Float, level01: Float, waveTint: Int) {
        val lvl = level01.coerceIn(0f, 1f)
        val hasW1 = lvl > 0.03f
        val hasW2 = lvl > 0.56f
        val shiftX = if (lvl <= 0.02f) r * 0.08f else -r * 0.12f
        val spX = cx + shiftX

        path.reset()
        path.moveTo(spX - r * 0.46f, cy - r * 0.22f)
        path.lineTo(spX - r * 0.22f, cy - r * 0.22f)
        path.lineTo(spX + r * 0.18f, cy - r * 0.56f)
        path.lineTo(spX + r * 0.18f, cy + r * 0.56f)
        path.lineTo(spX - r * 0.22f, cy + r * 0.22f)
        path.lineTo(spX - r * 0.46f, cy + r * 0.22f)
        path.close()
        canvas.drawPath(path, fillPaint)

        strokePaint.color = waveTint
        strokePaint.strokeWidth = (r * 0.16f).coerceAtLeast(1.4f * dens)
        if (lvl <= 0.02f) {
            val sx = spX + r * 0.40f
            canvas.drawLine(sx - r * 0.18f, cy - r * 0.20f, sx + r * 0.18f, cy + r * 0.20f, strokePaint)
            canvas.drawLine(sx + r * 0.18f, cy - r * 0.20f, sx - r * 0.18f, cy + r * 0.20f, strokePaint)
        } else {
            val oldA = strokePaint.alpha
            if (hasW1) {
                val r1 = r * 0.42f
                rect.set(spX + r * 0.06f - r1, cy - r1, spX + r * 0.06f + r1, cy + r1)
                canvas.drawArc(rect, -46f, 92f, false, strokePaint)
            }
            if (hasW2) {
                val r2 = r * 0.72f
                strokePaint.alpha = (oldA * 0.72f).roundToInt()
                rect.set(spX + r * 0.06f - r2, cy - r2, spX + r * 0.06f + r2, cy + r2)
                canvas.drawArc(rect, -46f, 92f, false, strokePaint)
                strokePaint.alpha = oldA
            }
        }
    }

    fun drawRotationLock(canvas: Canvas, cx: Float, cy: Float, r: Float, locked: Boolean) {
        strokePaint.strokeWidth = (r * 0.16f).coerceAtLeast(1.4f * dens)
        val ar = r * 0.76f
        rect.set(cx - ar, cy - ar, cx + ar, cy + ar)
        canvas.drawArc(rect, -36f, 272f, false, strokePaint)
        // Arrowhead
        val ax = cx + ar * cos(-36f * PI / 180.0).toFloat()
        val ay = cy + ar * sin(-36f * PI / 180.0).toFloat()
        path.reset()
        path.moveTo(ax, ay + r * 0.16f)
        path.lineTo(ax - r * 0.22f, ay - r * 0.12f)
        path.lineTo(ax + r * 0.16f, ay - r * 0.14f)
        path.close()
        canvas.drawPath(path, fillPaint)

        // Padlock in center
        rect.set(cx - r * 0.26f, cy - r * 0.02f, cx + r * 0.26f, cy + r * 0.36f)
        canvas.drawRoundRect(rect, r * 0.08f, r * 0.08f, fillPaint)
        rect.set(cx - r * 0.16f, cy - r * 0.30f, cx + r * 0.16f, cy + r * 0.04f)
        if (locked) {
            canvas.drawArc(rect, 180f, 180f, false, strokePaint)
        } else {
            canvas.drawArc(rect, 180f, 130f, false, strokePaint)
        }
    }

    fun drawBell(canvas: Canvas, cx: Float, cy: Float, r: Float, muted: Boolean) {
        path.reset()
        val s = r * 0.88f
        path.moveTo(cx - s * 0.56f, cy + s * 0.34f)
        path.lineTo(cx - s * 0.42f, cy + s * 0.12f)
        path.cubicTo(cx - s * 0.42f, cy - s * 0.45f, cx + s * 0.42f, cy - s * 0.45f, cx + s * 0.42f, cy + s * 0.12f)
        path.lineTo(cx + s * 0.56f, cy + s * 0.34f)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.drawCircle(cx, cy - s * 0.56f, s * 0.11f, fillPaint)
        canvas.drawCircle(cx, cy + s * 0.52f, s * 0.16f, fillPaint)
        if (muted) {
            strokePaint.strokeWidth = (r * 0.18f).coerceAtLeast(1.5f * dens)
            canvas.drawLine(cx - s * 0.62f, cy - s * 0.62f, cx + s * 0.62f, cy + s * 0.62f, strokePaint)
        }
    }

    fun drawFlashlight(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean) {
        val s = r * 0.92f
        path.reset()
        path.moveTo(cx - s * 0.38f, cy - s * 0.72f)
        path.lineTo(cx + s * 0.38f, cy - s * 0.72f)
        path.lineTo(cx + s * 0.38f, cy - s * 0.36f)
        path.lineTo(cx + s * 0.20f, cy - s * 0.14f)
        path.lineTo(cx + s * 0.20f, cy + s * 0.70f)
        path.lineTo(cx - s * 0.20f, cy + s * 0.70f)
        path.lineTo(cx - s * 0.20f, cy - s * 0.14f)
        path.lineTo(cx - s * 0.38f, cy - s * 0.36f)
        path.close()
        if (active) {
            canvas.drawPath(path, fillPaint)
            if (fillPaint.color == Color.WHITE) {
                fillPaint.color = Color.argb(180, 20, 24, 32)
                canvas.drawCircle(cx, cy + s * 0.18f, s * 0.10f, fillPaint)
            }
        } else {
            strokePaint.strokeWidth = (r * 0.16f).coerceAtLeast(1.3f * dens)
            canvas.drawPath(path, strokePaint)
            canvas.drawLine(cx - s * 0.38f, cy - s * 0.40f, cx + s * 0.38f, cy - s * 0.40f, strokePaint)
            canvas.drawCircle(cx, cy + s * 0.18f, s * 0.09f, fillPaint)
        }
    }

    fun drawMoon(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        path.reset()
        val mr = r * 0.76f
        path.addCircle(cx, cy, mr, Path.Direction.CW)
        auxPath.reset()
        auxPath.addCircle(cx + mr * 0.46f, cy - mr * 0.34f, mr * 0.78f, Path.Direction.CW)
        path.op(auxPath, Path.Op.DIFFERENCE)
        canvas.drawPath(path, fillPaint)
    }

    fun drawBattery(canvas: Canvas, cx: Float, cy: Float, r: Float, level01: Float, charging: Boolean) {
        strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.3f * dens)
        val bw = r * 1.46f
        val bh = r * 0.84f
        rect.set(cx - bw * 0.5f - r * 0.06f, cy - bh * 0.5f, cx + bw * 0.5f - r * 0.06f, cy + bh * 0.5f)
        canvas.drawRoundRect(rect, r * 0.22f, r * 0.22f, strokePaint)
        // Tip
        rect.set(cx + bw * 0.5f + r * 0.02f, cy - bh * 0.22f, cx + bw * 0.5f + r * 0.15f, cy + bh * 0.22f)
        canvas.drawRoundRect(rect, r * 0.06f, r * 0.06f, fillPaint)
        // Inner charge level
        val pad = r * 0.16f
        val innerMaxW = bw - pad * 2f
        val fillW = max(r * 0.16f, innerMaxW * level01.coerceIn(0.05f, 1f))
        rect.set(cx - bw * 0.5f - r * 0.06f + pad, cy - bh * 0.5f + pad, cx - bw * 0.5f - r * 0.06f + pad + fillW, cy + bh * 0.5f - pad)
        if (charging) fillPaint.color = 0xFF30D158.toInt()
        canvas.drawRoundRect(rect, r * 0.10f, r * 0.10f, fillPaint)
    }

    fun drawTimer(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        strokePaint.strokeWidth = (r * 0.16f).coerceAtLeast(1.3f * dens)
        val tr = r * 0.68f
        canvas.drawCircle(cx, cy + r * 0.08f, tr, strokePaint)
        canvas.drawLine(cx - r * 0.22f, cy - r * 0.78f, cx + r * 0.22f, cy - r * 0.78f, strokePaint)
        canvas.drawLine(cx, cy + r * 0.08f, cx + r * 0.34f, cy - r * 0.22f, strokePaint)
        canvas.drawCircle(cx, cy + r * 0.08f, r * 0.11f, fillPaint)
    }

    fun drawCamera(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        strokePaint.strokeWidth = (r * 0.16f).coerceAtLeast(1.3f * dens)
        val s = r * 0.86f
        rect.set(cx - s * 0.85f, cy - s * 0.45f, cx + s * 0.85f, cy + s * 0.65f)
        canvas.drawRoundRect(rect, s * 0.24f, s * 0.24f, strokePaint)
        path.reset()
        path.moveTo(cx - s * 0.42f, cy - s * 0.45f)
        path.lineTo(cx - s * 0.24f, cy - s * 0.72f)
        path.lineTo(cx + s * 0.24f, cy - s * 0.72f)
        path.lineTo(cx + s * 0.42f, cy - s * 0.45f)
        canvas.drawPath(path, strokePaint)
        canvas.drawCircle(cx, cy + s * 0.10f, s * 0.31f, strokePaint)
    }

    fun drawCalculator(canvas: Canvas, cx: Float, cy: Float, r: Float, accentColor: Int) {
        val bw = r * 1.18f
        val bh = r * 1.54f
        rect.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f)
        strokePaint.strokeWidth = (r * 0.14f).coerceAtLeast(1.3f * dens)
        canvas.drawRoundRect(rect, r * 0.26f, r * 0.26f, strokePaint)
        // Display bar
        rect.set(cx - bw * 0.34f, cy - bh * 0.34f, cx + bw * 0.34f, cy - bh * 0.14f)
        canvas.drawRoundRect(rect, r * 0.06f, r * 0.06f, fillPaint)
        // 3x2 keypad dots
        val dotR = r * 0.10f
        for (row in 0..1) {
            for (col in 0..2) {
                val dx = cx + (col - 1) * bw * 0.24f
                val dy = cy + bh * (0.06f + row * 0.22f)
                fillPaint.color = if (col == 2) accentColor else strokePaint.color
                canvas.drawCircle(dx, dy, dotR, fillPaint)
            }
        }
    }

    fun drawContrastCircle(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val cr = r * 0.72f
        strokePaint.strokeWidth = (r * 0.16f).coerceAtLeast(1.4f * dens)
        canvas.drawCircle(cx, cy, cr, strokePaint)
        rect.set(cx - cr, cy - cr, cx + cr, cy + cr)
        canvas.drawArc(rect, -90f, 180f, true, fillPaint)
    }

    fun drawAlarm(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.3f * dens)
        val ar = r * 0.62f
        canvas.drawCircle(cx, cy + r * 0.08f, ar, strokePaint)
        canvas.drawLine(cx - r * 0.65f, cy - r * 0.45f, cx - r * 0.34f, cy - r * 0.72f, strokePaint)
        canvas.drawLine(cx + r * 0.34f, cy - r * 0.72f, cx + r * 0.65f, cy - r * 0.45f, strokePaint)
        canvas.drawLine(cx, cy + r * 0.08f, cx, cy - r * 0.24f, strokePaint)
        canvas.drawLine(cx, cy + r * 0.08f, cx + r * 0.28f, cy + r * 0.22f, strokePaint)
    }

    fun drawKeepAwake(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean) {
        strokePaint.strokeWidth = (r * 0.15f).coerceAtLeast(1.3f * dens)
        path.reset()
        path.moveTo(cx - r * 0.80f, cy)
        path.quadTo(cx, cy - r * 0.68f, cx + r * 0.80f, cy)
        path.quadTo(cx, cy + r * 0.68f, cx - r * 0.80f, cy)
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
        star4(cx - r * 0.14f, cy + r * 0.08f, r * 0.66f)
        star4(cx + r * 0.46f, cy - r * 0.48f, r * 0.30f)
    }

    fun drawAirPlay(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        strokePaint.color = color
        fillPaint.color = color
        strokePaint.strokeWidth = (r * 0.17f).coerceAtLeast(1.3f * dens)
        val by = cy + r * 0.22f
        for (rad in floatArrayOf(r * 0.30f, r * 0.56f, r * 0.84f)) {
            rect.set(cx - rad, by - rad, cx + rad, by + rad)
            canvas.drawArc(rect, -135f, 90f, false, strokePaint)
        }
        path.reset()
        path.moveTo(cx - r * 0.30f, cy + r * 0.70f)
        path.lineTo(cx, cy + r * 0.32f)
        path.lineTo(cx + r * 0.30f, cy + r * 0.70f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    fun drawTransport(canvas: Canvas, cx: Float, cy: Float, r: Float, kind: Int, color: Int) {
        fillPaint.color = color
        when (kind) {
            0 -> { // Play
                path.reset()
                path.moveTo(cx - r * 0.42f, cy - r * 0.56f)
                path.lineTo(cx + r * 0.56f, cy)
                path.lineTo(cx - r * 0.42f, cy + r * 0.56f)
                path.close()
                canvas.drawPath(path, fillPaint)
            }
            1 -> { // Pause
                val bw = r * 0.26f
                rect.set(cx - r * 0.42f, cy - r * 0.52f, cx - r * 0.42f + bw, cy + r * 0.52f)
                canvas.drawRoundRect(rect, bw * 0.3f, bw * 0.3f, fillPaint)
                rect.set(cx + r * 0.42f - bw, cy - r * 0.52f, cx + r * 0.42f, cy + r * 0.52f)
                canvas.drawRoundRect(rect, bw * 0.3f, bw * 0.3f, fillPaint)
            }
            -1, 2 -> { // Prev (-1) / Next (2)
                val dir = if (kind == -1) -1f else 1f
                for (off in floatArrayOf(-r * 0.38f, r * 0.04f)) {
                    val x0 = cx + off * dir
                    val x1 = x0 + r * 0.44f * dir
                    path.reset()
                    path.moveTo(x0, cy - r * 0.40f)
                    path.lineTo(x1, cy)
                    path.lineTo(x0, cy + r * 0.40f)
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
            }
        }
    }
}
