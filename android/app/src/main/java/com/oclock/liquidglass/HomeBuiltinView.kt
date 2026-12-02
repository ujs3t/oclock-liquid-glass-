package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.os.BatteryManager
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

internal class HomeBuiltinView(context: Context, private val kind: String, private val music: () -> Pair<String, Boolean>) : View(context) {
    var ink = Color.WHITE
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density
    private fun text(c: Canvas, value: String, x: Float, y: Float, size: Float, bold: Boolean = false) {
        p.style = Paint.Style.FILL; p.color = ink; p.textSize = size * resources.displayMetrics.scaledDensity
        p.typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        c.drawText(value, x, y, p)
    }
    override fun onDraw(c: Canvas) {
        val now = Calendar.getInstance(); val pad = 16f * d; val w = width.toFloat(); val h = height.toFloat()
        when (kind) {
            "calendar" -> {
                text(c, SimpleDateFormat("EEEE", Locale.getDefault()).format(now.time), pad, pad + 17 * d, 14f, true)
                text(c, now.get(Calendar.DAY_OF_MONTH).toString(), pad, h * 0.69f, minOf(68f, h / d * 0.42f))
                text(c, SimpleDateFormat("MMM yyyy", Locale.getDefault()).format(now.time), pad, h - pad, 13f)
            }
            "clock" -> {
                val cx = w / 2; val cy = h / 2; val r = minOf(w, h) * 0.39f
                p.style = Paint.Style.STROKE; p.color = ink; p.strokeWidth = d
                c.drawCircle(cx, cy, r, p)
                for (i in 0..11) {
                    val a = i * Math.PI / 6; c.drawLine(cx + sin(a).toFloat() * r * 0.88f, cy - cos(a).toFloat() * r * 0.88f,
                        cx + sin(a).toFloat() * r * 0.96f, cy - cos(a).toFloat() * r * 0.96f, p)
                }
                fun hand(a: Double, length: Float, stroke: Float) {
                    p.strokeWidth = stroke * d; p.strokeCap = Paint.Cap.ROUND
                    c.drawLine(cx, cy, cx + sin(a).toFloat() * r * length, cy - cos(a).toFloat() * r * length, p)
                }
                hand((now.get(Calendar.HOUR) + now.get(Calendar.MINUTE) / 60.0) * Math.PI / 6, 0.52f, 3f)
                hand(now.get(Calendar.MINUTE) * Math.PI / 30, 0.78f, 2f)
                p.style = Paint.Style.FILL; c.drawCircle(cx, cy, 3 * d, p)
            }
            "battery" -> {
                val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val capacity = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                text(c, "البطارية", pad, pad + 15 * d, 14f, true)
                val cx = w / 2; val cy = h * 0.57f; val r = minOf(w, h) * 0.27f
                p.color = (ink and 0xffffff) or 0x30000000; p.style = Paint.Style.STROKE; p.strokeWidth = 7 * d
                c.drawCircle(cx, cy, r, p); p.color = ink
                c.drawArc(cx-r, cy-r, cx+r, cy+r, -90f, capacity.coerceIn(0,100) * 3.6f, false, p)
                text(c, if (capacity in 0..100) "$capacity%" else "—", cx - 22 * d, cy + 7 * d, 20f)
            }
            "year" -> {
                val year = now.get(Calendar.YEAR); val day = now.get(Calendar.DAY_OF_YEAR); val total = now.getActualMaximum(Calendar.DAY_OF_YEAR)
                text(c, "$year", pad, 25 * d, 13f, true)
                text(c, "${day * 100 / total}%", w - 58 * d, 25 * d, 13f)
                val cols = 53; val rows = 7; val step = (w - pad * 2) / cols
                for (n in 0 until minOf(total, cols * rows)) {
                    p.color = (ink and 0xffffff) or ((if (n < day) 235 else 65) shl 24)
                    c.drawCircle(pad + (n % cols) * step, 37 * d + (n / cols) * (h - 44 * d).coerceAtLeast(7 * d) / 7, (step * 0.22f).coerceAtLeast(0.6f), p)
                }
            }
            "music" -> {
                val data = music()
                text(c, "NOW PLAYING", pad, pad + 16 * d, 11f, true)
                val title = data.first.take(25)
                text(c, title, pad, h * 0.53f, 21f, true)
                text(c, if (data.second) "Ⅱ  إيقاف مؤقت" else "▶  تشغيل", pad, h - pad - 3*d, 15f)
            }
        }
    }
}
