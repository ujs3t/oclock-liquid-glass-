package com.oclock.liquidglass

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure vector Apple SF-Symbol-faithful glyph renderer for Control Center.
 * Every control icon supports smooth per-icon `animPhase` (0f -> 1f) state transitions
 * with staggered arc waves, spring kinematics, and clean path cutouts.
 */
class ControlIconDrawer(private val dens: Float) {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sfCornerEffect = CornerPathEffect(2.4f * dens)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val path2 = Path()
    private val cutPath = Path()
    private val rect = RectF()
    private val mat = Matrix()

    private fun easeOutCubic(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        val inv = 1f - t
        return 1f - inv * inv * inv
    }

    private fun easeOutBack(x: Float, overshoot: Float = 1.65f): Float {
        val t = x.coerceIn(0f, 1f) - 1f
        return 1f + t * t * ((overshoot + 1f) * t + overshoot)
    }

    private fun seg(t: Float, start: Float, end: Float): Float {
        return ((t - start) / max(0.0001f, end - start)).coerceIn(0f, 1f)
    }

    fun drawIcon(
        canvas: Canvas,
        type: ControlType,
        cx: Float,
        cy: Float,
        size: Float,
        tint: Int,
        active: Boolean,
        level01: Float = 0.6f,
        secondaryTint: Int = tint,
        animPhase: Float = 1f
    ) {
        val r = size * 0.5f
        val p = animPhase.coerceIn(0f, 1f)
        when (type) {
            ControlType.AIRPLANE -> drawAirplane(canvas, cx, cy, r, tint, active, p)
            ControlType.WIFI -> drawWifi(canvas, cx, cy, r, tint, active, p)
            ControlType.BLUETOOTH -> drawBluetooth(canvas, cx, cy, r, tint, p, active)
            ControlType.CELLULAR -> drawCellular(canvas, cx, cy, r, tint, active, p)
            ControlType.HOTSPOT -> drawHotspot(canvas, cx, cy, r, tint, active, p)
            ControlType.LOCATION -> drawLocation(canvas, cx, cy, r, tint, active, p)
            ControlType.BRIGHTNESS -> drawSun(canvas, cx, cy, r, tint, level01, p)
            ControlType.VOLUME -> drawSpeaker(canvas, cx, cy, r, tint, level01, secondaryTint, p)
            ControlType.ROTATION -> drawRotationLock(canvas, cx, cy, r, tint, active, p)
            ControlType.MUTE -> drawBell(canvas, cx, cy, r, tint, active, p)
            ControlType.FLASHLIGHT -> drawFlashlight(canvas, cx, cy, r, tint, active, p)
            ControlType.FOCUS -> drawMoon(canvas, cx, cy, r, tint, active, p)
            ControlType.BATTERY -> drawBattery(canvas, cx, cy, r, tint, level01, active, p)
            ControlType.TIMER -> drawTimer(canvas, cx, cy, r, tint, level01, active, p)
            ControlType.CAMERA -> drawCamera(canvas, cx, cy, r, tint, p)
            ControlType.CALCULATOR -> drawCalculator(canvas, cx, cy, r, tint, secondaryTint, p)
            ControlType.DARK_MODE -> drawContrastCircle(canvas, cx, cy, r, tint, active, p)
            ControlType.ALARM -> drawAlarm(canvas, cx, cy, r, tint, p)
            ControlType.KEEP_AWAKE -> drawKeepAwake(canvas, cx, cy, r, tint, active, p)
            ControlType.LOCK_CUSTOMIZE -> drawSparkles(canvas, cx, cy, r, tint, p)
            ControlType.MEDIA -> drawMusicNote(canvas, cx, cy, r, tint, active, p)
            ControlType.CONNECTIVITY -> drawGridGlyph(canvas, cx, cy, r, tint, p)
        }
    }

    fun drawHeart(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        fill.color = color
        path.reset()
        val s = r * 0.90f
        path.moveTo(cx, cy + s * 0.72f)
        path.cubicTo(cx - s * 1.05f, cy + s * 0.10f, cx - s * 0.92f, cy - s * 0.72f, cx, cy - s * 0.28f)
        path.cubicTo(cx + s * 0.92f, cy - s * 0.72f, cx + s * 1.05f, cy + s * 0.10f, cx, cy + s * 0.72f)
        path.close()
        canvas.drawPath(path, fill)
    }

    fun drawAntenna(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int, animPhase: Float = 1f) {
        val animating = animPhase < 0.999f
        val s = r * 0.88f
        fill.color = color
        stroke.color = color
        canvas.drawCircle(cx, cy - s * 0.18f, s * 0.16f, fill)
        stroke.strokeWidth = (s * 0.15f).coerceAtLeast(1.3f * dens)
        canvas.drawLine(cx, cy - s * 0.04f, cx, cy + s * 0.78f, stroke)
        val baseA = Color.alpha(color)
        val radii = floatArrayOf(s * 0.46f, s * 0.80f)
        for ((idx, rad) in radii.withIndex()) {
            val waveP = if (!animating) 1f else seg(animPhase, idx * 0.20f, 0.58f + idx * 0.24f)
            val wr = rad * (0.82f + 0.18f * easeOutBack(waveP, 1.4f))
            val wa = if (!animating) baseA else (baseA * easeOutCubic(waveP)).roundToInt().coerceIn(0, 255)
            stroke.color = Color.argb(wa, Color.red(color), Color.green(color), Color.blue(color))
            rect.set(cx - wr, cy - s * 0.18f - wr, cx + wr, cy - s * 0.18f + wr)
            canvas.drawArc(rect, -42f, 84f, false, stroke)
            canvas.drawArc(rect, 138f, 84f, false, stroke)
        }
    }

    fun drawPower(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        stroke.color = color
        stroke.strokeWidth = (r * 0.21f).coerceAtLeast(1.6f * dens)
        val ar = r * 0.72f
        rect.set(cx - ar, cy - ar, cx + ar, cy + ar)
        canvas.drawArc(rect, -55f, 290f, false, stroke)
        canvas.drawLine(cx, cy - r * 0.92f, cx, cy - r * 0.12f, stroke)
    }

    fun drawPlus(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        stroke.color = color
        stroke.strokeWidth = (r * 0.22f).coerceAtLeast(1.8f * dens)
        val l = r * 0.76f
        canvas.drawLine(cx - l, cy, cx + l, cy, stroke)
        canvas.drawLine(cx, cy - l, cx, cy + l, stroke)
    }

    fun drawMusicNote(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        drawMusicNote(canvas, cx, cy, r, color, true, 1f)
    }

    fun drawCellular(canvas: Canvas, cx: Float, cy: Float, r: Float, active: Boolean) {
        drawCellular(canvas, cx, cy, r, Color.WHITE, active, 1f)
    }

    fun drawBluetooth(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        drawBluetooth(canvas, cx, cy, r, Color.WHITE, 1f, true)
    }

    fun drawLocation(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        drawLocation(canvas, cx, cy, r, Color.WHITE, true, 1f)
    }

    /** SF `airplane`: upright swept jet silhouette with smooth takeoff surge animation */
    private fun drawAirplane(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, active: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val surge = if (animating) sin(animPhase * PI.toFloat()) else 0f
        val dy = if (active) -surge * r * 0.24f else (1f - easeOutCubic(animPhase)) * (-r * 0.14f)
        val sc = 1f + surge * 0.14f
        val tilt = if (active) -surge * 7f else surge * 7f

        canvas.save()
        canvas.translate(cx, cy + dy)
        canvas.rotate(tilt)
        canvas.scale(sc, sc)

        val s = r * 0.94f
        path.reset()
        // Sleek upright SF airplane profile (symmetric with curved nose & rounded wing tips)
        path.moveTo(0f, -s * 0.92f) // nose tip
        path.quadTo(s * 0.13f, -s * 0.88f, s * 0.13f, -s * 0.68f)
        path.lineTo(s * 0.13f, -s * 0.26f)
        // Right swept wing
        path.lineTo(s * 0.86f, s * 0.16f)
        path.quadTo(s * 0.93f, s * 0.21f, s * 0.90f, s * 0.29f)
        path.quadTo(s * 0.88f, s * 0.35f, s * 0.80f, s * 0.33f)
        path.lineTo(s * 0.13f, s * 0.12f)
        // Right fuselage toward tail
        path.lineTo(s * 0.11f, s * 0.54f)
        // Right horizontal stabilizer
        path.lineTo(s * 0.41f, s * 0.74f)
        path.quadTo(s * 0.45f, s * 0.78f, s * 0.42f, s * 0.84f)
        path.lineTo(s * 0.08f, s * 0.76f)
        path.quadTo(0f, s * 0.85f, -s * 0.08f, s * 0.76f)
        // Left horizontal stabilizer
        path.lineTo(-s * 0.42f, s * 0.84f)
        path.quadTo(-s * 0.45f, s * 0.78f, -s * 0.41f, s * 0.74f)
        path.lineTo(-s * 0.11f, s * 0.54f)
        // Left swept wing
        path.lineTo(-s * 0.13f, s * 0.12f)
        path.lineTo(-s * 0.80f, s * 0.33f)
        path.quadTo(-s * 0.88f, s * 0.35f, -s * 0.90f, s * 0.29f)
        path.quadTo(-s * 0.93f, s * 0.21f, -s * 0.86f, s * 0.16f)
        path.lineTo(-s * 0.13f, -s * 0.26f)
        path.lineTo(-s * 0.13f, -s * 0.68f)
        path.quadTo(-s * 0.13f, -s * 0.88f, 0f, -s * 0.92f)
        path.close()

        fill.color = tint
        canvas.drawPath(path, fill)
        canvas.restore()
    }

    /** SF `wifi` / `wifi.slash`: sequential wave radiation when turning ON, smooth dim + slash when OFF */
    private fun drawWifi(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, active: Boolean, animPhase: Float) {
        val baseY = cy + r * 0.46f
        val sw = max(1.6f * dens, r * 0.19f)
        stroke.strokeWidth = sw
        val baseA = Color.alpha(tint)
        val dotR = max(1.6f * dens, r * 0.15f)
        val radii = floatArrayOf(r * 0.38f, r * 0.74f, r * 1.10f)

        if (active) {
            val dotP = easeOutBack(seg(animPhase, 0.00f, 0.36f), 1.8f).coerceAtLeast(0f)
            fill.color = Color.argb((baseA * seg(animPhase, 0f, 0.22f).coerceAtLeast(if (animPhase >= 0.999f) 1f else 0.25f)).roundToInt(), Color.red(tint), Color.green(tint), Color.blue(tint))
            canvas.drawCircle(cx, baseY, dotR * (if (animPhase >= 0.999f) 1f else dotP), fill)

            val starts = floatArrayOf(0.10f, 0.26f, 0.42f)
            val ends = floatArrayOf(0.56f, 0.74f, 0.94f)
            for (i in 0..2) {
                val segP = if (animPhase >= 0.999f) 1f else seg(animPhase, starts[i], ends[i])
                val spring = if (animPhase >= 0.999f) 1f else easeOutBack(segP, 1.45f)
                val arcR = radii[i] * (0.76f + 0.24f * spring)
                val arcA = (baseA * (if (animPhase >= 0.999f) 1f else easeOutCubic(segP))).roundToInt().coerceIn(0, 255)
                if (arcA > 2) {
                    stroke.color = Color.argb(arcA, Color.red(tint), Color.green(tint), Color.blue(tint))
                    rect.set(cx - arcR, baseY - arcR, cx + arcR, baseY + arcR)
                    canvas.drawArc(rect, -135f, 90f, false, stroke)
                }
            }
        } else {
            val settle = if (animPhase >= 0.999f) 1f else easeOutCubic(animPhase)
            val dimArcA = (baseA * (0.58f - 0.18f * settle)).roundToInt().coerceIn(0, 255)
            val dimDotA = (baseA * (0.85f - 0.15f * settle)).roundToInt().coerceIn(0, 255)

            fill.color = Color.argb(dimDotA, Color.red(tint), Color.green(tint), Color.blue(tint))
            canvas.drawCircle(cx, baseY, dotR, fill)

            stroke.color = Color.argb(dimArcA, Color.red(tint), Color.green(tint), Color.blue(tint))
            for (i in 0..2) {
                val arcR = radii[i] * (1.06f - 0.06f * settle)
                rect.set(cx - arcR, baseY - arcR, cx + arcR, baseY + arcR)
                canvas.drawArc(rect, -135f, 90f, false, stroke)
            }

            // Crisp animated diagonal `wifi.slash`
            val slashP = if (animPhase >= 0.999f) 1f else easeOutCubic(seg(animPhase, 0.12f, 0.92f))
            if (slashP > 0.02f) {
                val sx = cx - r * 0.62f
                val sy = cy - r * 0.56f
                val ex = sx + (r * 1.24f) * slashP
                val ey = sy + (r * 1.18f) * slashP
                stroke.color = Color.argb((baseA * 0.92f).roundToInt(), Color.red(tint), Color.green(tint), Color.blue(tint))
                stroke.strokeWidth = max(1.6f * dens, sw * 0.88f)
                canvas.drawLine(sx, sy, ex, ey, stroke)
            }
        }
    }

    /** SF `cellularbars` with sequential rising wave animation */
    fun drawCellular(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, active: Boolean, animPhase: Float) {
        val barW = r * 0.25f
        val gap = r * 0.14f
        val totalW = barW * 4f + gap * 3f
        val startX = cx - totalW * 0.5f
        val bottom = cy + r * 0.68f
        val fullH = r * 1.38f
        val heights = floatArrayOf(0.32f, 0.54f, 0.76f, 1.0f)
        val baseA = Color.alpha(tint)

        for (i in 0..3) {
            val x = startX + i * (barW + gap)
            val frac = if (active) {
                if (animPhase >= 0.999f) 1f
                else 0.24f + 0.76f * easeOutBack(seg(animPhase, i * 0.11f, 0.52f + i * 0.14f), 1.55f).coerceAtLeast(0f)
            } else {
                val drop = if (animPhase >= 0.999f) 1f else easeOutCubic(animPhase)
                if (i <= 1) 1f else 1f - 0.28f * drop
            }
            val barH = fullH * heights[i] * frac
            val barAlpha = if (active) baseA else if (i <= 1) (baseA * 0.82f).roundToInt() else (baseA * 0.34f).roundToInt()
            fill.color = Color.argb(barAlpha.coerceIn(0, 255), Color.red(tint), Color.green(tint), Color.blue(tint))
            rect.set(x, bottom - barH, x + barW, bottom)
            canvas.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, fill)
        }
    }

    /** Crisp narrow SF Bluetooth rune with outward signal ripple on toggle */
    fun drawBluetooth(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, animPhase: Float, active: Boolean) {
        val animating = animPhase < 0.999f
        val pulse = if (animating) sin(animPhase * PI.toFloat()) else 0f
        val sc = 1f + pulse * 0.16f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(sc, sc)

        val s = r * 0.84f
        val bw = s * 0.36f
        val sw = max(1.6f * dens, r * 0.18f)
        val baseA = Color.alpha(tint)
        stroke.color = if (active) tint else Color.argb((baseA * 0.52f).roundToInt(), Color.red(tint), Color.green(tint), Color.blue(tint))
        stroke.strokeWidth = sw
        path.reset()
        path.moveTo(-bw, -s * 0.38f)
        path.lineTo(bw, s * 0.36f)
        path.lineTo(0f, s * 0.78f)
        path.lineTo(0f, -s * 0.78f)
        path.lineTo(bw, -s * 0.36f)
        path.lineTo(-bw, s * 0.38f)
        canvas.drawPath(path, stroke)

        if (animating && pulse > 0.03f) {
            val waveA = (baseA * pulse * 0.72f).roundToInt().coerceIn(0, 255)
            stroke.color = Color.argb(waveA, Color.red(tint), Color.green(tint), Color.blue(tint))
            stroke.strokeWidth = max(1.2f * dens, sw * 0.65f)
            val wr = s * (0.58f + animPhase * 0.36f)
            rect.set(-wr, -wr, wr, wr)
            canvas.drawArc(rect, -34f, 68f, false, stroke)
            canvas.drawArc(rect, 146f, 68f, false, stroke)
        }
        canvas.restore()
    }

    /** Authentic SF `personalhotspot` / `link`: two interlocking stadium capsules with cutaway crossing */
    private fun drawHotspot(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, active: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val p = if (animating) easeOutBack(animPhase, 1.5f) else 1f
        val sep = if (animating) (1f - p) * r * 0.22f else 0f
        val twist = if (animating) sin(animPhase * PI.toFloat()) * 11f else 0f
        val baseA = Color.alpha(tint)
        val col = if (active) tint else Color.argb((baseA * 0.62f).roundToInt(), Color.red(tint), Color.green(tint), Color.blue(tint))

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(-44f + twist)

        val linkW = r * 0.88f
        val linkH = r * 0.56f
        val thick = max(1.4f * dens, r * 0.17f)
        val shift = r * 0.30f + sep

        // Link A (left/top): EVEN_ODD outer pill minus inner pill
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        rect.set(-shift - linkW * 0.5f, -linkH * 0.5f, -shift + linkW * 0.5f, linkH * 0.5f)
        path.addRoundRect(rect, linkH * 0.5f, linkH * 0.5f, Path.Direction.CW)
        rect.inset(thick, thick)
        path.addRoundRect(rect, (linkH * 0.5f - thick).coerceAtLeast(1f), (linkH * 0.5f - thick).coerceAtLeast(1f), Path.Direction.CW)

        // Link B (right/bottom): EVEN_ODD outer pill minus inner pill, with crossing gap cut around Link A
        path2.reset()
        path2.fillType = Path.FillType.EVEN_ODD
        rect.set(shift - linkW * 0.5f, -linkH * 0.5f, shift + linkW * 0.5f, linkH * 0.5f)
        path2.addRoundRect(rect, linkH * 0.5f, linkH * 0.5f, Path.Direction.CW)
        rect.inset(thick, thick)
        path2.addRoundRect(rect, (linkH * 0.5f - thick).coerceAtLeast(1f), (linkH * 0.5f - thick).coerceAtLeast(1f), Path.Direction.CW)

        // Cut a small clean interlocking mask around Link A's right side so it threads cleanly over Link B
        cutPath.reset()
        cutPath.fillType = Path.FillType.EVEN_ODD
        rect.set(-shift - linkW * 0.5f, -linkH * 0.5f, -shift + linkW * 0.5f, linkH * 0.5f)
        rect.inset(-thick * 0.45f, -thick * 0.45f)
        cutPath.addRoundRect(rect, (linkH * 0.5f + thick * 0.45f), (linkH * 0.5f + thick * 0.45f), Path.Direction.CW)
        rect.set(-shift - linkW * 0.5f, -linkH * 0.5f, -shift + linkW * 0.5f, linkH * 0.5f)
        rect.inset(thick * 1.45f, thick * 1.45f)
        if (rect.width() > 2f && rect.height() > 2f) {
            cutPath.addRoundRect(rect, (linkH * 0.5f - thick * 1.45f).coerceAtLeast(1f), (linkH * 0.5f - thick * 1.45f).coerceAtLeast(1f), Path.Direction.CW)
        }
        // Only cut the lower half of the crossing so Link A goes over on bottom & under on top
        path2.op(cutPath, Path.Op.DIFFERENCE)

        fill.color = col
        canvas.drawPath(path, fill)
        canvas.drawPath(path2, fill)
        canvas.restore()
    }

    /** SF `location.fill` with directional top-right spring leap */
    fun drawLocation(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, active: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val pulse = if (animating) sin(animPhase * PI.toFloat()) else 0f
        val dx = pulse * r * 0.16f
        val dy = -pulse * r * 0.16f
        val sc = 1f + pulse * 0.15f

        canvas.save()
        canvas.translate(cx + dx, cy + dy)
        canvas.scale(sc, sc)

        val s = r * 0.80f
        path.reset()
        path.moveTo(s * 0.82f, -s * 0.82f)
        path.lineTo(-s * 0.86f, -s * 0.08f)
        path.lineTo(-s * 0.06f, s * 0.06f)
        path.lineTo(s * 0.08f, s * 0.86f)
        path.close()
        if (active) {
            fill.color = tint
            canvas.drawPath(path, fill)
        } else {
            stroke.color = tint
            stroke.strokeWidth = max(1.5f * dens, r * 0.15f)
            canvas.drawPath(path, stroke)
        }
        canvas.restore()
    }

    /** SF `sun.max.fill`: compact crisp core + 8 detached short rays */
    private fun drawSun(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, level01: Float, animPhase: Float) {
        val lvl = level01.coerceIn(0f, 1f)
        val animating = animPhase < 0.999f
        val spinBounce = if (animating) sin(animPhase * PI.toFloat()) * 24f else 0f
        val coreR = r * (0.27f + 0.04f * lvl)
        val rayInner = r * 0.46f
        val rayOuter = r * (0.61f + 0.17f * lvl + (if (animating) sin(animPhase * PI.toFloat()) * 0.06f else 0f))

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(lvl * 28f + spinBounce)

        fill.color = tint
        canvas.drawCircle(0f, 0f, coreR, fill)

        stroke.color = tint
        stroke.strokeWidth = max(1.4f * dens, r * 0.145f)
        for (i in 0 until 8) {
            val a = i * (PI / 4.0)
            canvas.drawLine(
                (cos(a) * rayInner).toFloat(),
                (sin(a) * rayInner).toFloat(),
                (cos(a) * rayOuter).toFloat(),
                (sin(a) * rayOuter).toFloat(),
                stroke
            )
        }
        canvas.restore()
    }

    /** Public speaker icon without slash (waves = 0 for `speaker.fill`, 1..3 for `speaker.wave.N.fill`) */
    fun drawSpeakerSymbol(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, waves: Int) {
        val wCount = waves.coerceIn(0, 3)
        val xShift = if (wCount == 0) 0f else -r * 0.16f
        canvas.save()
        canvas.translate(cx, cy)
        path.reset()
        rect.set(xShift - r * 0.48f, -r * 0.25f, xShift - r * 0.12f, r * 0.25f)
        path.addRoundRect(rect, r * 0.10f, r * 0.10f, Path.Direction.CW)
        path2.reset()
        path2.moveTo(xShift - r * 0.22f, -r * 0.23f)
        path2.lineTo(xShift + r * 0.18f, -r * 0.52f)
        path2.quadTo(xShift + r * 0.26f, -r * 0.56f, xShift + r * 0.26f, -r * 0.44f)
        path2.lineTo(xShift + r * 0.26f, r * 0.44f)
        path2.quadTo(xShift + r * 0.26f, r * 0.56f, xShift + r * 0.18f, r * 0.52f)
        path2.lineTo(xShift - r * 0.22f, r * 0.23f)
        path2.close()
        path.op(path2, Path.Op.UNION)
        fill.color = tint
        canvas.drawPath(path, fill)
        if (wCount > 0) {
            stroke.color = tint
            stroke.strokeWidth = max(1.35f * dens, r * 0.145f)
            for (w in 1..wCount) {
                val wr = r * (0.26f + w * 0.20f)
                rect.set(xShift + r * 0.10f - wr, -wr, xShift + r * 0.10f + wr, wr)
                canvas.drawArc(rect, -42f, 84f, false, stroke)
            }
        }
        canvas.restore()
    }

    /** SF `speaker.wave.3.fill` / `speaker.slash.fill` with rounded body & wave ripple */
    private fun drawSpeaker(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, level01: Float, waveTint: Int, animPhase: Float) {
        val lvl = level01.coerceIn(0f, 1f)
        val animating = animPhase < 0.999f
        val pop = if (animating) sin(animPhase * PI.toFloat()) * 0.13f else 0f
        val xShift = if (lvl <= 0.02f) 0f else -r * 0.18f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(1f + pop, 1f + pop)

        // Rounded speaker box + smooth flared horn
        path.reset()
        rect.set(xShift - r * 0.52f, -r * 0.26f, xShift - r * 0.14f, r * 0.26f)
        path.addRoundRect(rect, r * 0.10f, r * 0.10f, Path.Direction.CW)

        path2.reset()
        path2.moveTo(xShift - r * 0.24f, -r * 0.24f)
        path2.lineTo(xShift + r * 0.18f, -r * 0.54f)
        path2.quadTo(xShift + r * 0.26f, -r * 0.58f, xShift + r * 0.26f, -r * 0.46f)
        path2.lineTo(xShift + r * 0.26f, r * 0.46f)
        path2.quadTo(xShift + r * 0.26f, r * 0.58f, xShift + r * 0.18f, r * 0.54f)
        path2.lineTo(xShift - r * 0.24f, r * 0.24f)
        path2.close()
        path.op(path2, Path.Op.UNION)

        if (lvl <= 0.02f) {
            val slashP = if (animating) easeOutCubic(seg(animPhase, 0.1f, 0.9f)) else 1f
            // Cut clean gap around slash
            cutPath.reset()
            rect.set(-r * 0.72f, -r * 0.11f, r * 0.72f, r * 0.11f)
            cutPath.addRect(rect, Path.Direction.CW)
            mat.reset()
            mat.setRotate(-44f, 0f, 0f)
            cutPath.transform(mat)
            path.op(cutPath, Path.Op.DIFFERENCE)

            fill.color = tint
            canvas.drawPath(path, fill)

            if (slashP > 0.02f) {
                stroke.color = tint
                stroke.strokeWidth = max(1.6f * dens, r * 0.15f)
                val sx = -r * 0.54f
                val sy = r * 0.54f
                canvas.drawLine(sx, sy, sx + r * 1.08f * slashP, sy - r * 1.08f * slashP, stroke)
            }
        } else {
            fill.color = tint
            canvas.drawPath(path, fill)

            val waves = when {
                lvl < 0.34f -> 1
                lvl < 0.68f -> 2
                else -> 3
            }
            stroke.color = waveTint
            stroke.strokeWidth = max(1.5f * dens, r * 0.145f)
            val baseA = Color.alpha(waveTint)
            for (w in 1..waves) {
                val segP = if (!animating) 1f else easeOutBack(seg(animPhase, (w - 1) * 0.14f, 0.55f + w * 0.14f), 1.4f)
                val wr = r * (0.28f + w * 0.21f) * (0.85f + 0.15f * segP)
                val wa = if (!animating) baseA else (baseA * seg(animPhase, (w - 1) * 0.12f, 0.45f + w * 0.14f)).roundToInt().coerceIn(0, 255)
                stroke.color = Color.argb(wa, Color.red(waveTint), Color.green(waveTint), Color.blue(waveTint))
                rect.set(xShift + r * 0.10f - wr, -wr, xShift + r * 0.10f + wr, wr)
                canvas.drawArc(rect, -42f, 84f, false, stroke)
            }
        }
        canvas.restore()
    }

    /** SF `lock.rotation`: sleek CCW outer ring arrow pointing down-right + centered padlock */
    private fun drawRotationLock(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, locked: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val ease = if (animating) easeOutBack(animPhase, 1.55f) else 1f
        val ringRot = if (animating) (if (locked) -55f else 55f) * (1f - ease) else 0f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(ringRot)

        val arcR = r * 0.80f
        val sw = max(1.45f * dens, r * 0.135f)
        stroke.color = tint
        stroke.strokeWidth = sw
        rect.set(-arcR, -arcR, arcR, arcR)
        val startDeg = 32f
        val sweepDeg = 282f
        canvas.drawArc(rect, startDeg, sweepDeg, false, stroke)

        val endDeg = startDeg + sweepDeg
        val rad = Math.toRadians(endDeg.toDouble())
        val tx = (cos(rad) * arcR).toFloat()
        val ty = (sin(rad) * arcR).toFloat()
        val tanX = (-sin(rad)).toFloat()
        val tanY = (cos(rad)).toFloat()
        val nx = (cos(rad)).toFloat()
        val ny = (sin(rad)).toFloat()
        val ah = r * 0.23f

        path.reset()
        path.moveTo(tx + tanX * ah * 0.92f, ty + tanY * ah * 0.92f)
        path.lineTo(tx - tanX * ah * 0.42f + nx * ah * 0.72f, ty - tanY * ah * 0.42f + ny * ah * 0.72f)
        path.lineTo(tx - tanX * ah * 0.42f - nx * ah * 0.72f, ty - tanY * ah * 0.42f - ny * ah * 0.72f)
        path.close()
        fill.color = tint
        canvas.drawPath(path, fill)
        canvas.restore()

        // Centered padlock with animated shackle
        val bw = r * 0.56f
        val bh = r * 0.40f
        val bodyTop = cy - r * 0.02f
        fill.color = tint
        rect.set(cx - bw * 0.5f, bodyTop, cx + bw * 0.5f, bodyTop + bh)
        canvas.drawRoundRect(rect, r * 0.10f, r * 0.10f, fill)

        val shR = bw * 0.29f
        val shLift = if (locked) (if (animating) (1f - ease) * r * 0.13f else 0f) else r * 0.12f * ease
        stroke.color = tint
        stroke.strokeWidth = max(1.35f * dens, r * 0.125f)
        rect.set(cx - shR, bodyTop - shR * 1.80f - shLift, cx + shR, bodyTop + shR * 0.15f - shLift)
        val shSweep = if (locked) 180f else 135f
        canvas.drawArc(rect, 180f, shSweep, false, stroke)
    }

    /** SF `bell.fill` / `bell.slash.fill` with clean circular clapper & cutout slash */
    private fun drawBell(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, muted: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val swing = if (animating) sin(animPhase * PI.toFloat() * 3f) * (1f - animPhase) * 19f else 0f

        canvas.save()
        canvas.translate(cx, cy - r * 0.58f)
        canvas.rotate(swing)
        canvas.translate(0f, r * 0.58f)

        path.reset()
        // Subtle top knob
        path.addCircle(0f, -r * 0.68f, r * 0.105f, Path.Direction.CW)
        // Graceful smooth SF bell dome & lip
        path2.reset()
        path2.moveTo(0f, -r * 0.60f)
        path2.cubicTo(r * 0.36f, -r * 0.60f, r * 0.44f, -r * 0.24f, r * 0.46f, r * 0.08f)
        path2.quadTo(r * 0.48f, r * 0.26f, r * 0.62f, r * 0.36f)
        path2.quadTo(r * 0.64f, r * 0.43f, r * 0.54f, r * 0.43f)
        path2.lineTo(-r * 0.54f, r * 0.43f)
        path2.quadTo(-r * 0.64f, r * 0.43f, -r * 0.62f, r * 0.36f)
        path2.quadTo(-r * 0.48f, r * 0.26f, -r * 0.46f, r * 0.08f)
        path2.cubicTo(-r * 0.44f, -r * 0.24f, -r * 0.36f, -r * 0.60f, 0f, -r * 0.60f)
        path2.close()
        path.op(path2, Path.Op.UNION)

        // Small crisp round clapper tucked cleanly below the lip
        path2.reset()
        path2.addCircle(0f, r * 0.56f, r * 0.145f, Path.Direction.CW)
        path.op(path2, Path.Op.UNION)

        if (muted) {
            val slashP = if (animating) easeOutCubic(seg(animPhase, 0.08f, 0.85f)) else 1f
            cutPath.reset()
            rect.set(-r * 0.84f, -r * 0.115f, r * 0.84f, r * 0.115f)
            cutPath.addRect(rect, Path.Direction.CW)
            mat.reset()
            mat.setRotate(-44f, 0f, 0f)
            cutPath.transform(mat)
            path.op(cutPath, Path.Op.DIFFERENCE)

            fill.color = tint
            canvas.drawPath(path, fill)

            if (slashP > 0.02f) {
                stroke.color = tint
                stroke.strokeWidth = max(1.5f * dens, r * 0.14f)
                val sx = -r * 0.56f
                val sy = r * 0.56f
                canvas.drawLine(sx, sy, sx + r * 1.12f * slashP, sy - r * 1.12f * slashP, stroke)
            }
        } else {
            fill.color = tint
            canvas.drawPath(path, fill)
        }
        canvas.restore()
    }

    /** SF `flashlight.on.fill` / `flashlight.off.fill`: authentic iOS silhouette with EVEN_ODD cutouts */
    private fun drawFlashlight(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, active: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val pop = if (animating) 1f + sin(animPhase * PI.toFloat()) * 0.12f else 1f
        val rayFrac = if (!active) 0f else if (animating) easeOutBack(animPhase, 1.7f).coerceAtLeast(0f) else 1f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(pop, pop)

        val headTop = if (active) -r * 0.44f else -r * 0.78f
        val headW = r * 0.36f
        val neckY = headTop + r * 0.30f
        val barrelW = r * 0.20f
        val barrelTop = neckY + r * 0.20f
        val barrelBot = headTop + r * 1.54f

        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        // Outer silhouette: wide head -> smooth tapered neck -> straight barrel with rounded bottom
        path.moveTo(-headW, headTop + r * 0.06f)
        path.quadTo(-headW, headTop, -headW + r * 0.08f, headTop)
        path.lineTo(headW - r * 0.08f, headTop)
        path.quadTo(headW, headTop, headW, headTop + r * 0.06f)
        path.lineTo(headW, neckY)
        path.quadTo(headW * 0.84f, neckY + r * 0.10f, barrelW, barrelTop)
        path.lineTo(barrelW, barrelBot - barrelW)
        path.quadTo(barrelW, barrelBot, 0f, barrelBot)
        path.quadTo(-barrelW, barrelBot, -barrelW, barrelBot - barrelW)
        path.lineTo(-barrelW, barrelTop)
        path.quadTo(-headW * 0.84f, neckY + r * 0.10f, -headW, neckY)
        path.close()

        // Horizontal seam ring cutout right below lamp head
        rect.set(-headW - 1f, headTop + r * 0.20f, headW + 1f, headTop + r * 0.255f)
        path.addRect(rect, Path.Direction.CW)

        // Circular power button cutout with small center dot
        val btnY = barrelTop + (barrelBot - barrelTop) * 0.36f
        path.addCircle(0f, btnY, r * 0.115f, Path.Direction.CW)

        fill.color = tint
        canvas.drawPath(path, fill)
        // Small center switch dot inside the circular ring
        canvas.drawCircle(0f, btnY, r * 0.052f, fill)

        if (rayFrac > 0.02f) {
            stroke.color = tint
            stroke.strokeWidth = max(1.45f * dens, r * 0.135f)
            val yStart = headTop - r * 0.16f
            val yEnd = yStart - r * 0.32f * rayFrac
            canvas.drawLine(0f, yStart, 0f, yEnd, stroke)
            canvas.drawLine(-r * 0.24f, yStart + r * 0.02f, -r * 0.24f - r * 0.18f * rayFrac, yStart - r * 0.26f * rayFrac, stroke)
            canvas.drawLine(r * 0.24f, yStart + r * 0.02f, r * 0.24f + r * 0.18f * rayFrac, yStart - r * 0.26f * rayFrac, stroke)
        }
        canvas.restore()
    }

    /** SF `moon.fill`: always solid bold crescent with subtle rock on toggle */
    private fun drawMoon(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, active: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val ease = if (animating) easeOutBack(animPhase, 1.5f) else 1f
        val rot = if (animating) -24f * (1f - ease) else 0f
        val sc = 1f + (if (animating) sin(animPhase * PI.toFloat()) * 0.14f else 0f)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rot)
        canvas.scale(sc, sc)

        val mr = r * 0.78f
        path.reset()
        path.addCircle(0f, 0f, mr, Path.Direction.CW)
        path2.reset()
        path2.addCircle(mr * 0.44f, -mr * 0.36f, mr * 0.78f, Path.Direction.CW)
        path.op(path2, Path.Op.DIFFERENCE)

        fill.color = tint
        canvas.drawPath(path, fill)
        canvas.restore()
    }

    /** SF `battery.100.bolt` with sleek rounded margins + proportional charge fill */
    private fun drawBattery(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, level01: Float, charging: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val sc = 1f + (if (animating) sin(animPhase * PI.toFloat()) * 0.13f else 0f)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(sc, sc)

        val bw = r * 1.54f
        val bh = r * 0.90f
        val left = -bw * 0.53f
        val top = -bh * 0.5f
        val cr = bh * 0.30f

        stroke.color = tint
        stroke.strokeWidth = max(1.4f * dens, r * 0.125f)
        rect.set(left, top, left + bw, top + bh)
        canvas.drawRoundRect(rect, cr, cr, stroke)

        fill.color = tint
        rect.set(left + bw + r * 0.08f, -bh * 0.19f, left + bw + r * 0.20f, bh * 0.19f)
        canvas.drawRoundRect(rect, r * 0.06f, r * 0.06f, fill)

        val pad = r * 0.17f
        val maxFillW = bw - pad * 2f
        val fillLvl = level01.coerceIn(0.10f, 1f) * (if (animating) (0.75f + 0.25f * easeOutBack(animPhase, 1.3f)) else 1f)
        val fillW = (maxFillW * fillLvl.coerceIn(0.10f, 1f))
        rect.set(left + pad, top + pad, left + pad + fillW, top + bh - pad)
        canvas.drawRoundRect(rect, cr * 0.55f, cr * 0.55f, fill)

        if (charging) {
            val bx = left + bw * 0.5f
            val bs = bh * 0.44f
            path.reset()
            path.moveTo(bx + bs * 0.18f, -bs * 1.05f)
            path.lineTo(bx - bs * 0.50f, bs * 0.08f)
            path.lineTo(bx - bs * 0.04f, bs * 0.08f)
            path.lineTo(bx - bs * 0.22f, bs * 1.05f)
            path.lineTo(bx + bs * 0.50f, -bs * 0.08f)
            path.lineTo(bx + bs * 0.04f, -bs * 0.08f)
            path.close()
            fill.color = Color.argb(245, 255, 214, 10)
            canvas.drawPath(path, fill)
        }
        canvas.restore()
    }

    /** SF `timer` stopwatch with animated crown click & sweeping hand */
    private fun drawTimer(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, level01: Float, running: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val crownClick = if (animating) sin(animPhase * PI.toFloat()) * r * 0.11f else 0f
        val dialR = r * 0.72f
        val dialCy = cy + r * 0.10f
        val sw = max(1.5f * dens, r * 0.145f)

        stroke.color = tint
        stroke.strokeWidth = sw
        canvas.drawCircle(cx, dialCy, dialR, stroke)

        // Top crown button (pushes down on tap)
        canvas.drawLine(cx - r * 0.20f, dialCy - dialR - r * 0.20f + crownClick, cx + r * 0.20f, dialCy - dialR - r * 0.20f + crownClick, stroke)
        canvas.drawLine(cx, dialCy - dialR, cx, dialCy - dialR - r * 0.20f + crownClick, stroke)

        // Angled side reset pusher at ~45 deg
        canvas.drawLine(cx + dialR * 0.66f, dialCy - dialR * 0.66f, cx + dialR * 0.90f, dialCy - dialR * 0.90f, stroke)

        // Sweeping timer hand
        val extraSpin = if (animating) (if (running) -40f * (1f - easeOutBack(animPhase, 1.5f)) else sin(animPhase * PI.toFloat()) * 16f) else 0f
        val handAngle = Math.toRadians((-90.0 + level01 * 360.0 + extraSpin))
        canvas.drawLine(
            cx, dialCy,
            cx + (cos(handAngle) * dialR * 0.60f).toFloat(),
            dialCy + (sin(handAngle) * dialR * 0.60f).toFloat(),
            stroke
        )
        fill.color = tint
        canvas.drawCircle(cx, dialCy, r * 0.11f, fill)
    }

    /** SF `camera.fill` (EVEN_ODD cutout circular lens + flash dot + shutter pulse) */
    private fun drawCamera(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, animPhase: Float) {
        val animating = animPhase < 0.999f
        val pulse = if (animating) sin(animPhase * PI.toFloat()) else 0f
        val sc = 1f + pulse * 0.14f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(sc, sc)

        val bw = r * 1.56f
        val bh = r * 1.08f
        val topY = -bh * 0.36f
        val botY = topY + bh

        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        // Outer rounded camera body
        rect.set(-bw * 0.5f, topY, bw * 0.5f, botY)
        path.addRoundRect(rect, r * 0.22f, r * 0.22f, Path.Direction.CW)

        // Top viewfinder prism
        path2.reset()
        path2.moveTo(-bw * 0.25f, topY + 2f)
        path2.lineTo(-bw * 0.14f, topY - r * 0.24f)
        path2.lineTo(bw * 0.14f, topY - r * 0.24f)
        path2.lineTo(bw * 0.25f, topY + 2f)
        path2.close()
        path.op(path2, Path.Op.UNION)

        // Cutout circular lens aperture (pulses closed briefly on shutter tap)
        val lensCy = (topY + botY) * 0.5f
        val shutterClose = if (animating) 1f - pulse * 0.52f else 1f
        cutPath.reset()
        cutPath.addCircle(0f, lensCy, r * 0.34f * shutterClose, Path.Direction.CW)
        cutPath.addCircle(bw * 0.32f, topY + bh * 0.22f, r * 0.085f, Path.Direction.CW)
        path.op(cutPath, Path.Op.DIFFERENCE)

        fill.color = tint
        canvas.drawPath(path, fill)

        // Inner lens ring highlight
        fill.color = Color.argb((Color.alpha(tint) * 0.90f).roundToInt(), Color.red(tint), Color.green(tint), Color.blue(tint))
        canvas.drawCircle(0f, lensCy, r * 0.14f * shutterClose, fill)

        canvas.restore()
    }

    /** SF `calculator.fill`: solid rounded calculator with EVEN_ODD screen & keypad cutouts */
    private fun drawCalculator(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, accentTint: Int, animPhase: Float) {
        val animating = animPhase < 0.999f
        val sc = 1f + (if (animating) sin(animPhase * PI.toFloat()) * 0.12f else 0f)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(sc, sc)

        val bw = r * 1.24f
        val bh = r * 1.54f
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        rect.set(-bw * 0.5f, -bh * 0.5f, bw * 0.5f, bh * 0.5f)
        path.addRoundRect(rect, r * 0.24f, r * 0.24f, Path.Direction.CW)

        // LCD Display slot cutout
        rect.set(-bw * 0.34f, -bh * 0.36f, bw * 0.34f, -bh * 0.14f)
        path.addRoundRect(rect, r * 0.08f, r * 0.08f, Path.Direction.CW)

        // 3x3 circular keypad cutouts matching iPhone Image 4
        val dotR = r * 0.095f
        for (rr in 0 until 3) {
            for (cc in 0 until 3) {
                val dx = (cc - 1) * bw * 0.25f
                val dy = bh * 0.04f + rr * bh * 0.165f
                path.addCircle(dx, dy, dotR, Path.Direction.CW)
            }
        }
        fill.color = tint
        canvas.drawPath(path, fill)
        canvas.restore()
    }

    /** SF Display/Contrast ring: outer circle ring + distinct inner half-filled contrast disc */
    private fun drawContrastCircle(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, active: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val flip = if (animating) 180f * (1f - easeOutCubic(animPhase)) else 0f
        val baseAngle = if (active) 180f else 0f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(baseAngle + flip)

        val outerR = r * 0.82f
        stroke.color = tint
        stroke.strokeWidth = max(1.45f * dens, r * 0.135f)
        canvas.drawCircle(0f, 0f, outerR, stroke)

        val innerR = r * 0.52f
        fill.color = tint
        rect.set(-innerR, -innerR, innerR, innerR)
        canvas.drawArc(rect, 90f, 180f, true, fill)
        stroke.strokeWidth = max(1.1f * dens, r * 0.09f)
        canvas.drawCircle(0f, 0f, innerR, stroke)
        canvas.restore()
    }

    /** SF `alarm.fill`: dial + curved twin bell caps + bottom feet + damped bell rattle */
    private fun drawAlarm(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, animPhase: Float) {
        val animating = animPhase < 0.999f
        val rattle = if (animating) sin(animPhase * PI.toFloat() * 4f) * (1f - animPhase) * 11f else 0f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rattle)

        val dialR = r * 0.66f
        val sw = max(1.5f * dens, r * 0.145f)
        stroke.color = tint
        stroke.strokeWidth = sw
        canvas.drawCircle(0f, r * 0.06f, dialR, stroke)

        // Curved twin bell caps (upper-left & upper-right)
        val earR = r * 0.26f
        rect.set(-r * 0.84f, -r * 0.78f, -r * 0.84f + earR * 2f, -r * 0.78f + earR * 2f)
        canvas.drawArc(rect, 195f, 95f, false, stroke)
        rect.set(r * 0.84f - earR * 2f, -r * 0.78f, r * 0.84f, -r * 0.78f + earR * 2f)
        canvas.drawArc(rect, 250f, 95f, false, stroke)

        // Twin clock feet at bottom
        canvas.drawLine(-dialR * 0.56f, r * 0.06f + dialR * 0.80f, -dialR * 0.78f, r * 0.06f + dialR * 1.04f, stroke)
        canvas.drawLine(dialR * 0.56f, r * 0.06f + dialR * 0.80f, dialR * 0.78f, r * 0.06f + dialR * 1.04f, stroke)

        // Clock hands
        canvas.drawLine(0f, r * 0.06f, 0f, r * 0.06f - dialR * 0.48f, stroke)
        canvas.drawLine(0f, r * 0.06f, dialR * 0.36f, r * 0.24f, stroke)

        canvas.restore()
    }

    /** SF `eye.fill` with animated blink-open iris effect */
    private fun drawKeepAwake(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, active: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val lidOpen = if (animating) 0.25f + 0.75f * easeOutBack(animPhase, 1.4f).coerceIn(0f, 1.15f) else 1f

        val ew = r * 0.88f
        val eh = r * 0.56f * lidOpen
        path.reset()
        path.moveTo(cx - ew, cy)
        path.quadTo(cx, cy - eh * 1.38f, cx + ew, cy)
        path.quadTo(cx, cy + eh * 1.38f, cx - ew, cy)
        path.close()
        stroke.color = tint
        stroke.strokeWidth = max(1.5f * dens, r * 0.145f)
        canvas.drawPath(path, stroke)

        val irisR = r * (if (active) 0.29f else 0.23f) * lidOpen.coerceAtLeast(0.55f)
        fill.color = tint
        canvas.drawCircle(cx, cy, irisR, fill)
    }

    /** SF `sparkles`: 3 four-point stars with staggered twinkle scale */
    private fun drawSparkles(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, animPhase: Float) {
        fill.color = tint
        val animating = animPhase < 0.999f
        val p1 = if (animating) 1f + sin(seg(animPhase, 0f, 0.7f) * PI.toFloat()) * 0.22f else 1f
        val p2 = if (animating) 1f + sin(seg(animPhase, 0.18f, 0.85f) * PI.toFloat()) * 0.28f else 1f
        val p3 = if (animating) 1f + sin(seg(animPhase, 0.30f, 1.0f) * PI.toFloat()) * 0.28f else 1f

        drawFourPointStar(canvas, cx - r * 0.14f, cy + r * 0.08f, r * 0.56f * p1)
        drawFourPointStar(canvas, cx + r * 0.52f, cy - r * 0.44f, r * 0.26f * p2)
        drawFourPointStar(canvas, cx + r * 0.46f, cy + r * 0.46f, r * 0.19f * p3)
    }

    private fun drawFourPointStar(canvas: Canvas, cx: Float, cy: Float, rad: Float) {
        path.reset()
        val k = rad * 0.26f
        path.moveTo(cx, cy - rad)
        path.quadTo(cx + k, cy - k, cx + rad, cy)
        path.quadTo(cx + k, cy + k, cx, cy + rad)
        path.quadTo(cx - k, cy + k, cx - rad, cy)
        path.quadTo(cx - k, cy - k, cx, cy - rad)
        path.close()
        canvas.drawPath(path, fill)
    }

    /** SF `music.note` with rhythmic bounce on play/pause */
    private fun drawMusicNote(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, playing: Boolean, animPhase: Float) {
        val animating = animPhase < 0.999f
        val beat = if (animating) sin(animPhase * PI.toFloat()) else 0f
        val sc = 1f + beat * 0.15f
        val tilt = if (animating) sin(animPhase * PI.toFloat() * 2f) * (1f - animPhase) * 9f else 0f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(tilt)
        canvas.scale(sc, sc)

        fill.color = tint
        stroke.color = tint
        stroke.strokeWidth = max(1.6f * dens, r * 0.155f)
        val x1 = -r * 0.28f
        val x2 = r * 0.38f
        val y1 = r * 0.48f
        val y2 = r * 0.32f
        canvas.drawOval(x1 - r * 0.23f, y1 - r * 0.17f, x1 + r * 0.11f, y1 + r * 0.17f, fill)
        canvas.drawOval(x2 - r * 0.23f, y2 - r * 0.17f, x2 + r * 0.11f, y2 + r * 0.17f, fill)
        canvas.drawLine(x1 + r * 0.08f, y1, x1 + r * 0.08f, -r * 0.42f, stroke)
        canvas.drawLine(x2 + r * 0.08f, y2, x2 + r * 0.08f, -r * 0.56f, stroke)
        path.reset()
        path.moveTo(x1 + r * 0.06f, -r * 0.42f)
        path.lineTo(x2 + r * 0.10f, -r * 0.56f)
        path.lineTo(x2 + r * 0.10f, -r * 0.36f)
        path.lineTo(x1 + r * 0.06f, -r * 0.22f)
        path.close()
        canvas.drawPath(path, fill)
        canvas.restore()
    }

    /** 2x2 rounded squares grid icon (connectivity / gallery rail) */
    fun drawGridGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int, animPhase: Float = 1f) {
        val animating = animPhase < 0.999f
        val sc = 1f + (if (animating) sin(animPhase * PI.toFloat()) * 0.12f else 0f)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(sc, sc)
        fill.color = tint
        val b = r * 0.40f
        val g = r * 0.18f
        val cr = b * 0.34f
        for (rr in 0..1) {
            for (cc in 0..1) {
                val x = (cc - 0.5f) * (b + g) - b * 0.5f
                val y = (rr - 0.5f) * (b + g) - b * 0.5f
                rect.set(x, y, x + b, y + b)
                canvas.drawRoundRect(rect, cr, cr, fill)
            }
        }
        canvas.restore()
    }

    /** Clean SF AirPlay glyph (triangle + radiating concentric waves) */
    fun drawAirPlay(canvas: Canvas, cx: Float, cy: Float, r: Float, tint: Int) {
        stroke.color = tint
        stroke.strokeWidth = max(1.3f * dens, r * 0.15f)
        for (i in 0..2) {
            val ar = r * (0.28f + i * 0.24f)
            rect.set(cx - ar, cy + r * 0.12f - ar, cx + ar, cy + r * 0.12f + ar)
            canvas.drawArc(rect, 210f, 120f, false, stroke)
        }
        fill.color = tint
        path.reset()
        path.moveTo(cx, cy + r * 0.18f)
        path.lineTo(cx - r * 0.34f, cy + r * 0.62f)
        path.lineTo(cx + r * 0.34f, cy + r * 0.62f)
        path.close()
        canvas.drawPath(path, fill)
    }

    /** SF Transport icons: -1 = prev, 0 = play, 1 = pause, 2 = next */
    fun drawTransport(canvas: Canvas, cx: Float, cy: Float, r: Float, kind: Int, tint: Int, animPhase: Float = 1f) {
        val animating = animPhase < 0.999f
        val sc = 1f + (if (animating) sin(animPhase * PI.toFloat()) * 0.14f else 0f)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(sc, sc)
        fill.color = tint
        when (kind) {
            0 -> {
                fill.pathEffect = sfCornerEffect
                path.reset()
                path.moveTo(-r * 0.38f, -r * 0.64f)
                path.lineTo(r * 0.58f, 0f)
                path.lineTo(-r * 0.38f, r * 0.64f)
                path.close()
                canvas.drawPath(path, fill)
                fill.pathEffect = null
            }
            1 -> {
                val bw = r * 0.25f
                val bh = r * 1.12f
                rect.set(-r * 0.38f, -bh * 0.5f, -r * 0.38f + bw, bh * 0.5f)
                canvas.drawRoundRect(rect, bw * 0.36f, bw * 0.36f, fill)
                rect.set(r * 0.38f - bw, -bh * 0.5f, r * 0.38f, bh * 0.5f)
                canvas.drawRoundRect(rect, bw * 0.36f, bw * 0.36f, fill)
            }
            2 -> {
                fill.pathEffect = sfCornerEffect
                path.reset()
                path.moveTo(-r * 0.64f, -r * 0.45f)
                path.lineTo(0f, 0f)
                path.lineTo(-r * 0.64f, r * 0.45f)
                path.close()
                canvas.drawPath(path, fill)
                path.reset()
                path.moveTo(0f, -r * 0.45f)
                path.lineTo(r * 0.64f, 0f)
                path.lineTo(0f, r * 0.45f)
                path.close()
                canvas.drawPath(path, fill)
                fill.pathEffect = null
            }
            -1 -> {
                fill.pathEffect = sfCornerEffect
                path.reset()
                path.moveTo(r * 0.64f, -r * 0.45f)
                path.lineTo(0f, 0f)
                path.lineTo(r * 0.64f, r * 0.45f)
                path.close()
                canvas.drawPath(path, fill)
                path.reset()
                path.moveTo(0f, -r * 0.45f)
                path.lineTo(-r * 0.64f, 0f)
                path.lineTo(0f, r * 0.45f)
                path.close()
                canvas.drawPath(path, fill)
                fill.pathEffect = null
            }
        }
        canvas.restore()
    }
}
