package com.oclock.liquidglass

import android.content.Context
import android.graphics.*
import android.os.BatteryManager
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.animation.DecelerateInterpolator
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal class HomeBuiltinView(
    context: Context,
    private val kind: String,
    private val music: () -> Pair<String, Boolean>,
    private val itemId: String = ""
) : View(context) {
    companion object {
        private val photoLoader = Executors.newSingleThreadExecutor()
        private val sansBold: Typeface by lazy { Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
        private val sansNormal: Typeface by lazy { Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL) }
    }

    var ink = Color.WHITE
    private var customContentColor: Int = 0
    private val effectiveInk: Int get() = if (customContentColor != 0) customContentColor else ink
    private fun accentOf(defaultColor: Int): Int = if (customContentColor != 0) customContentColor else defaultColor
    private fun bodyOf(defaultColor: Int): Int = if (customContentColor != 0) customContentColor else defaultColor
    private fun subOf(defaultColor: Int, alpha: Int = 0xB8): Int =
        if (customContentColor != 0) ((customContentColor and 0x00FFFFFF) or (alpha shl 24)) else defaultColor
    private fun glowOf(defaultGlow: Int, alpha: Int): Int =
        if (customContentColor != 0) ((customContentColor and 0x00FFFFFF) or (alpha shl 24)) else defaultGlow

    /** Apply or clear a user-selected free-form widget content/text/accent color (`0` = default). */
    fun setCustomContentColor(color: Int) {
        val norm = if (color != 0) (color or 0xFF000000.toInt()) else 0
        if (customContentColor == norm) return
        customContentColor = norm
        cachedArabicLayoutKey = ""
        invalidate()
    }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val cropMatrix = Matrix()
    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val arcRect = RectF()
    private val tmpPath = Path()
    private val clearXfer = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    private var batteryMgr: BatteryManager? = null
    private var cachedBatteryPct = Int.MIN_VALUE
    private var cachedBatteryAtMs = 0L
    private var cachedArabicLayoutKey = ""
    private var cachedArabicLayout: StaticLayout? = null
    @Volatile private var photoLoading = false
    private var photoMissing = false

    fun refreshPhoto() {
        photoMissing = false
        photoLoading = false
        invalidate()
    }

    /** Soft cross-fade + gentle lift whenever the user taps to advance verse/hadith/style/dhikr. */
    fun pulseContentTransition() {
        animate().cancel()
        alpha = 0.62f
        scaleX = 0.975f
        scaleY = 0.975f
        invalidate()
        animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()
    }

    private fun text(c: Canvas, value: String, x: Float, y: Float, size: Float, bold: Boolean = false) {
        p.style = Paint.Style.FILL; p.color = effectiveInk; p.textSize = size * sp
        p.textAlign = Paint.Align.LEFT
        p.typeface = if (bold) sansBold else sansNormal
        c.drawText(value, x, y, p)
    }

    override fun onDraw(c: Canvas) {
        val now = Calendar.getInstance(); val pad = 16f * d; val w = width.toFloat(); val h = height.toFloat()
        if (w <= 2f || h <= 2f) return
        when (kind) {
            "calendar" -> {
                text(c, SimpleDateFormat("EEEE", Locale.getDefault()).format(now.time), pad, pad + 17 * d, 14f, true)
                text(c, now.get(Calendar.DAY_OF_MONTH).toString(), pad, h * 0.69f, minOf(68f, h / d * 0.42f))
                text(c, SimpleDateFormat("MMM yyyy", Locale.getDefault()).format(now.time), pad, h - pad, 13f)
            }
            "clock" -> {
                val cx = w / 2; val cy = h / 2; val r = minOf(w, h) * 0.39f
                p.style = Paint.Style.STROKE; p.color = effectiveInk; p.strokeWidth = d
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
                val nowMs = android.os.SystemClock.uptimeMillis()
                val capacity = if (cachedBatteryPct != Int.MIN_VALUE && nowMs - cachedBatteryAtMs < 15_000L) {
                    cachedBatteryPct
                } else {
                    val mgr = batteryMgr ?: (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).also { batteryMgr = it }
                    mgr.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).also {
                        cachedBatteryPct = it
                        cachedBatteryAtMs = nowMs
                    }
                }
                text(c, "البطارية", pad, pad + 15 * d, 14f, true)
                val cx = w / 2; val cy = h * 0.57f; val r = minOf(w, h) * 0.27f
                p.color = (effectiveInk and 0xffffff) or 0x30000000; p.style = Paint.Style.STROKE; p.strokeWidth = 7 * d
                c.drawCircle(cx, cy, r, p); p.color = effectiveInk
                c.drawArc(cx-r, cy-r, cx+r, cy+r, -90f, capacity.coerceIn(0,100) * 3.6f, false, p)
                text(c, if (capacity in 0..100) "$capacity%" else "—", cx - 22 * d, cy + 7 * d, 20f)
            }
            "year" -> {
                val year = now.get(Calendar.YEAR); val day = now.get(Calendar.DAY_OF_YEAR); val total = now.getActualMaximum(Calendar.DAY_OF_YEAR)
                text(c, "$year", pad, 25 * d, 13f, true)
                text(c, "${day * 100 / total}%", w - 58 * d, 25 * d, 13f)
                val cols = 53; val rows = 7; val step = (w - pad * 2) / cols
                for (n in 0 until minOf(total, cols * rows)) {
                    p.color = (effectiveInk and 0xffffff) or ((if (n < day) 235 else 65) shl 24)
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
            "photo" -> drawPhotoWidget(c, w, h)
            "weekday" -> drawWeekdayWidget(c, now, w, h)
            "ayah" -> drawAyahWidget(c, w, h)
            "hadith" -> drawHadithWidget(c, w, h)
            "dhikr" -> drawDhikrWidget(c, w, h)
            "hijri" -> drawHijriWidget(c, now, w, h)
            "quote" -> drawQuoteWidget(c, w, h)
        }
    }

    /** Full-bleed aspect-preserving CENTER_CROP photo widget adapting dynamically to any size. */
    private fun drawPhotoWidget(c: Canvas, w: Float, h: Float) {
        val cached = if (itemId.isNotEmpty()) WidgetPhotoStore.getCached(context, itemId) else null
        if (cached != null && !cached.isRecycled) {
            HomeWidgetsContent.computeCenterCropMatrix(cached.width, cached.height, w, h, cropMatrix)
            c.drawBitmap(cached, cropMatrix, bmpPaint)
            if (customContentColor != 0) {
                p.style = Paint.Style.FILL
                p.color = (customContentColor and 0x00FFFFFF) or 0x44000000
                c.drawRect(0f, 0f, w, h, p)
            }
            return
        }
        if (itemId.isNotEmpty() && !photoLoading && !photoMissing && WidgetPhotoStore.hasPhoto(context, itemId)) {
            photoLoading = true
            val appCtx = context.applicationContext
            val targetId = itemId
            photoLoader.execute {
                val loaded = WidgetPhotoStore.loadSync(appCtx, targetId)
                post {
                    photoLoading = false
                    photoMissing = loaded == null
                    invalidate()
                }
            }
        }
        // Scenic serene gradient placeholder (doubles as gallery preview!).
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(0xFF1F2B46.toInt(), 0xFF39486E.toInt(), 0xFF8C5B6E.toInt(), 0xFFD99573.toInt()),
            floatArrayOf(0f, 0.36f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null

        // Soft glowing sun disc
        val sunX = w * 0.72f; val sunY = h * 0.30f; val sunR = min(w, h) * 0.13f
        p.shader = RadialGradient(sunX, sunY, sunR * 2.4f, 0xCCFFE9C2.toInt(), 0x00FFE9C2, Shader.TileMode.CLAMP)
        c.drawCircle(sunX, sunY, sunR * 2.4f, p)
        p.shader = null
        p.color = 0xFFFFF3D6.toInt()
        c.drawCircle(sunX, sunY, sunR * 0.65f, p)

        // Layered minimalist mountain ridges
        tmpPath.reset()
        tmpPath.moveTo(0f, h)
        tmpPath.lineTo(0f, h * 0.72f)
        tmpPath.lineTo(w * 0.28f, h * 0.48f)
        tmpPath.lineTo(w * 0.56f, h * 0.68f)
        tmpPath.lineTo(w * 0.80f, h * 0.52f)
        tmpPath.lineTo(w, h * 0.66f)
        tmpPath.lineTo(w, h)
        tmpPath.close()
        p.color = 0x5A101420
        c.drawPath(tmpPath, p)

        tmpPath.reset()
        tmpPath.moveTo(0f, h)
        tmpPath.lineTo(0f, h * 0.80f)
        tmpPath.lineTo(w * 0.36f, h * 0.62f)
        tmpPath.lineTo(w * 0.68f, h * 0.77f)
        tmpPath.lineTo(w, h * 0.64f)
        tmpPath.lineTo(w, h)
        tmpPath.close()
        p.color = 0x9E0E121B.toInt()
        c.drawPath(tmpPath, p)

        // Subtle pill caption when placed on Home without a selected image yet
        val caption = if (itemId.isEmpty()) "صورة" else if (w < 110f * d) "＋ صورة" else "اضغط لاختيار صورة"
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = (if (h < 95f * d) 10.5f else 11.5f) * sp
        p.textAlign = Paint.Align.CENTER
        val tw = p.measureText(caption)
        val pillW = min(w - 16f * d, tw + 20f * d)
        val pillH = 24f * d
        val pillTop = h - pillH - min(12f * d, h * 0.10f)
        arcRect.set((w - pillW) * 0.5f, pillTop, (w + pillW) * 0.5f, pillTop + pillH)
        p.color = 0x7010141E
        c.drawRoundRect(arcRect, pillH * 0.5f, pillH * 0.5f, p)
        p.color = effectiveInk
        val fm = p.fontMetrics
        c.drawText(caption, w * 0.5f, arcRect.centerY() - (fm.ascent + fm.descent) * 0.5f, p)
        p.textAlign = Paint.Align.LEFT
    }

    /** Expressive ornate Arabic calligraphic day-of-week widget with bundled Aref Ruqaa & Amiri. */
    private fun drawWeekdayWidget(c: Canvas, now: Calendar, w: Float, h: Float) {
        val style = HomeWidgetsContent.weekdayStyle(context, itemId)
        val accent = accentOf(when (style) {
            0 -> 0xFFF3D08C.toInt() // Warm gilded gold
            1 -> 0xFFE6ECF5.toInt() // Crystal silver-white
            else -> 0xFF8CD6FF.toInt() // Soft sky pearl
        })
        val glowColor = glowOf(when (style) {
            0 -> 0x34D9A243
            1 -> 0x26BFD0E8
            else -> 0x2E38BDF8
        }, 0x2E)
        val typeface = if (style == 2) HomeWidgetsContent.amiriFont(context) else HomeWidgetsContent.ruqaaFont(context)

        // Subtle ambient corner luminescence inside the matte card
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(w * 0.5f, h * 0.42f, max(w, h) * 0.65f, glowColor, 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null

        val compact = h < 102f * d
        val wide = w > h * 1.45f
        val dayKey = now.get(Calendar.DAY_OF_WEEK)
        val dayName = HomeWidgetsContent.WEEKDAYS_VOCALIZED[dayKey] ?: "اليَوْم"
        val dateLine = HomeWidgetsContent.gregorianShortArabic(now)
        val hijri = HomeWidgetsContent.currentHijriDate(now.timeInMillis)

        // Top delicate ornamental flourish (── ❖ ──)
        if (!compact) {
            drawOrnamentDivider(c, w * 0.5f, h * 0.21f, min(w * 0.46f, 118f * d), accent, alpha = 155)
        }

        // Auto-fit calligraphic day name so long names (الثلاثاء / الأربعاء) never clip at any span.
        val maxTextW = (w - 24f * d).coerceAtLeast(32f * d)
        val startSp = min(if (wide) h / d * 0.44f else h / d * 0.30f, 52f).coerceAtLeast(18f)
        p.typeface = typeface
        p.textAlign = Paint.Align.CENTER
        var sizePx = startSp * sp
        p.textSize = sizePx
        val measured = p.measureText(dayName)
        if (measured > maxTextW && measured > 1f) {
            sizePx *= (maxTextW / measured)
            p.textSize = sizePx
        }
        val cy = if (compact) h * 0.47f else h * 0.51f
        val fm = p.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f

        // Warm metallic sheen gradient on the ornate glyphs
        val sheenEdge = if (customContentColor != 0) HomeIconTint.shiftLuminance(accent, +0.26f) else Color.WHITE
        p.shader = LinearGradient(
            w * 0.2f, baseline + fm.ascent, w * 0.8f, baseline + fm.descent,
            intArrayOf(sheenEdge, accent, sheenEdge),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawText(dayName, w * 0.5f, baseline, p)
        p.shader = null

        // Bottom ornamental flourish + date subtitle
        val subY = if (compact) h * 0.82f else h * 0.78f
        if (!compact) {
            drawOrnamentDivider(c, w * 0.5f, h * 0.67f, min(w * 0.32f, 82f * d), accent, alpha = 110)
        }
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.textSize = (if (compact) 10f else 11f) * sp
        p.color = subOf(0xCCFFFFFF.toInt(), 0xCC)
        val hijriShort = "${HomeWidgetsContent.toArabicDigits(hijri.day.toString())} ${hijri.monthName}"
        val footer = if (wide) "$hijriShort  •  $dateLine" else dateLine
        c.drawText(footer, w * 0.5f, subY + 4f * d, p)

        if (h >= 150f * d && !wide) {
            p.textSize = 9.8f * sp
            p.color = (accent and 0x00FFFFFF) or 0xB8000000.toInt()
            c.drawText(hijriShort, w * 0.5f, h - 14f * d, p)
        }
        p.textAlign = Paint.Align.LEFT
    }

    /** Rotating Quranic verses widget using bundled Amiri Quran Mushaf typeface. */
    private fun drawAyahWidget(c: Canvas, w: Float, h: Float) {
        val ayah = HomeWidgetsContent.currentAyah(context, itemId)
        val gold = accentOf(0xFFEED08B.toInt())
        val padH = (if (w < 175f * d) 12f else 18f) * d
        val compact = h < 102f * d

        // Serene emerald-gold atmospheric radial depth
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(w * 0.82f, h * 0.16f, max(w, h) * 0.78f, glowOf(0x2E1F6F5B, 0x26), 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = RadialGradient(w * 0.18f, h * 0.88f, max(w, h) * 0.60f, glowOf(0x24D8A94B, 0x20), 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null

        val headerBottom = if (compact) 8f * d else {
            val topY = 17f * d
            drawIslamicStar(c, w - padH - 6f * d, topY, 5.5f * d, gold)
            p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            p.textSize = 10.5f * sp
            p.color = (gold and 0x00FFFFFF) or 0xDC000000.toInt()
            p.textAlign = Paint.Align.RIGHT
            c.drawText("آية كريمة", w - padH - 16f * d, topY + 3.5f * d, p)
            p.textAlign = Paint.Align.LEFT
            p.color = 0x66FFFFFF
            p.textSize = 9.5f * sp
            if (w >= 170f * d) c.drawText("↻", padH, topY + 3.5f * d, p)
            28f * d
        }

        val footerTop = h - (if (compact) 18f else 28f) * d
        val bodyH = (footerTop - headerBottom - 4f * d).coerceAtLeast(22f * d)
        val bodyW = (w - padH * 2).toInt().coerceAtLeast((36f * d).toInt())

        val formatted = "﴿ ${ayah.text} ﴾"
        val layout = fitCenteredArabicLayout(
            text = formatted,
            typeface = HomeWidgetsContent.quranFont(context),
            color = bodyOf(0xFFFAF6EE.toInt()),
            maxWidthPx = bodyW,
            maxHeightPx = bodyH,
            minSp = if (compact) 10.5f else 12f,
            maxSp = if (compact) 15.5f else if (w >= 260f * d) 23f else 19f,
            maxLines = if (compact) 2 else if (h >= 190f * d) 5 else 3,
            lineMult = 1.28f
        )
        c.save()
        c.translate(padH, headerBottom + (bodyH - layout.height) * 0.5f)
        layout.draw(c)
        c.restore()

        // Surah & Ayah reference line
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.textSize = (if (compact) 9.2f else 10.5f) * sp
        p.color = (gold and 0x00FFFFFF) or 0xCC000000.toInt()
        p.textAlign = Paint.Align.CENTER
        c.drawText("سورة ${ayah.surah}  •  آية ${ayah.ayahNumber}", w * 0.5f, h - (if (compact) 7f else 12f) * d, p)
        p.textAlign = Paint.Align.LEFT
    }

    /** Rotating authentic short Prophetic hadith widget using bundled Amiri Bold. */
    private fun drawHadithWidget(c: Canvas, w: Float, h: Float) {
        val hadith = HomeWidgetsContent.currentHadith(context, itemId)
        val sky = accentOf(0xFF9CD8FF.toInt())
        val padH = (if (w < 175f * d) 12f else 18f) * d
        val compact = h < 102f * d

        p.style = Paint.Style.FILL
        p.shader = RadialGradient(w * 0.16f, h * 0.20f, max(w, h) * 0.72f, glowOf(0x2B2563EB, 0x26), 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null

        val headerBottom = if (compact) 8f * d else {
            val topY = 17f * d
            p.color = (sky and 0x00FFFFFF) or 0xCC000000.toInt()
            c.drawCircle(w - padH - 4f * d, topY, 3.2f * d, p)
            p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            p.textSize = 10.5f * sp
            p.textAlign = Paint.Align.RIGHT
            c.drawText("حديث شريف", w - padH - 12f * d, topY + 3.5f * d, p)
            p.textAlign = Paint.Align.LEFT
            p.color = 0x66FFFFFF
            p.textSize = 9.5f * sp
            if (w >= 170f * d) c.drawText("↻", padH, topY + 3.5f * d, p)
            28f * d
        }

        val footerTop = h - (if (compact) 18f else 28f) * d
        val bodyH = (footerTop - headerBottom - 4f * d).coerceAtLeast(22f * d)
        val bodyW = (w - padH * 2).toInt().coerceAtLeast((36f * d).toInt())

        val layout = fitCenteredArabicLayout(
            text = "«${hadith.text}»",
            typeface = HomeWidgetsContent.amiriFont(context),
            color = bodyOf(0xFFF4F8FF.toInt()),
            maxWidthPx = bodyW,
            maxHeightPx = bodyH,
            minSp = if (compact) 10f else 11.5f,
            maxSp = if (compact) 14.5f else if (w >= 260f * d) 20.5f else 17f,
            maxLines = if (compact) 2 else if (h >= 190f * d) 5 else 3,
            lineMult = 1.24f
        )
        c.save()
        c.translate(padH, headerBottom + (bodyH - layout.height) * 0.5f)
        layout.draw(c)
        c.restore()

        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.textSize = (if (compact) 9.2f else 10.3f) * sp
        p.color = (sky and 0x00FFFFFF) or 0xCC000000.toInt()
        p.textAlign = Paint.Align.CENTER
        c.drawText(hadith.source, w * 0.5f, h - (if (compact) 7f else 12f) * d, p)
        p.textAlign = Paint.Align.LEFT
    }

    /** Interactive Azkar / Tasbih widget with luminous circular progress ring. */
    private fun drawDhikrWidget(c: Canvas, w: Float, h: Float) {
        val (entry, count) = HomeWidgetsContent.currentDhikrState(context, itemId)
        val mint = accentOf(0xFF6EE7B7.toInt())
        val progress = (count.toFloat() / entry.target.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val wide = w > h * 1.45f

        p.style = Paint.Style.FILL
        p.shader = RadialGradient(w * 0.5f, h * 0.5f, max(w, h) * 0.65f, glowOf(0x2410B981, 0x24), 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null

        val ringR = if (wide) min(h * 0.31f, 36f * d) else min(w, h) * 0.20f
        val ringCx = if (wide) 18f * d + ringR else w * 0.5f
        val ringCy = if (wide) h * 0.5f else h * 0.66f

        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = max(3.5f * d, ringR * 0.16f)
        p.color = subOf(0x28FFFFFF, 0x32)
        c.drawCircle(ringCx, ringCy, ringR, p)
        p.color = mint
        arcRect.set(ringCx - ringR, ringCy - ringR, ringCx + ringR, ringCy + ringR)
        c.drawArc(arcRect, -90f, progress * 360f, false, p)

        p.style = Paint.Style.FILL
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = (ringR / d * 0.52f).coerceIn(10f, 18f) * sp
        p.color = bodyOf(Color.WHITE)
        val fm = p.fontMetrics
        c.drawText(
            HomeWidgetsContent.toArabicDigits(count.toString()),
            ringCx,
            ringCy - (fm.ascent + fm.descent) * 0.5f,
            p
        )

        val textPad = 12f * d
        val tx = if (wide) ringCx + ringR + 14f * d else textPad
        val tw = (if (wide) w - tx - textPad else w - textPad * 2).toInt().coerceAtLeast((36f * d).toInt())
        val th = if (wide) h - 22f * d else (ringCy - ringR - 14f * d).coerceAtLeast(24f * d)
        val layout = fitCenteredArabicLayout(
            text = entry.text,
            typeface = HomeWidgetsContent.amiriFont(context),
            color = bodyOf(0xFFECFDF5.toInt()),
            maxWidthPx = tw,
            maxHeightPx = th,
            minSp = 10.5f,
            maxSp = if (wide) 20f else 17f,
            maxLines = 2,
            lineMult = 1.15f
        )
        c.save()
        val ty = if (wide) (h - layout.height) * 0.5f else 10f * d + (th - layout.height) * 0.5f
        c.translate(tx, ty)
        layout.draw(c)
        c.restore()

        if (!wide && h >= 132f * d) {
            p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            p.textSize = 9.5f * sp
            p.color = 0xA8FFFFFF.toInt()
            c.drawText(
                "من ${HomeWidgetsContent.toArabicDigits(entry.target.toString())} • اضغط للتسبيح",
                w * 0.5f,
                h - 9f * d,
                p
            )
        }
        p.textAlign = Paint.Align.LEFT
    }

    /** Live offline Umm al-Qura Hijri & Gregorian paired calendar widget. */
    private fun drawHijriWidget(c: Canvas, now: Calendar, w: Float, h: Float) {
        val hijri = HomeWidgetsContent.currentHijriDate(now.timeInMillis)
        val amber = accentOf(0xFFF6C973.toInt())
        val pad = 14f * d
        val compact = h < 102f * d

        p.style = Paint.Style.FILL
        p.shader = RadialGradient(w * 0.82f, h * 0.18f, max(w, h) * 0.70f, glowOf(0x2CF59E0B, 0x26), 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null

        // Crescent icon in top-left corner
        val crR = (if (compact) 7f else 9f) * d
        val crX = pad + crR
        val crY = pad + crR * 0.9f
        p.color = amber
        val save = c.saveLayer(crX - crR * 1.5f, crY - crR * 1.5f, crX + crR * 1.5f, crY + crR * 1.5f, null)
        c.drawCircle(crX, crY, crR, p)
        p.xfermode = clearXfer
        c.drawCircle(crX + crR * 0.42f, crY - crR * 0.18f, crR * 0.82f, p)
        p.xfermode = null
        c.restoreToCount(save)

        // Top-right label: Hijri weekday
        val dayLabel = HomeWidgetsContent.WEEKDAYS_VOCALIZED[now.get(Calendar.DAY_OF_WEEK)] ?: ""
        p.textAlign = Paint.Align.RIGHT
        p.typeface = HomeWidgetsContent.ruqaaFont(context)
        p.textSize = (if (compact) 12f else 14f) * sp
        p.color = amber
        c.drawText(dayLabel, w - pad, pad + crR * 1.25f, p)

        // Large central Hijri day number
        p.textAlign = Paint.Align.CENTER
        p.typeface = HomeWidgetsContent.amiriFont(context)
        p.textSize = (h / d * if (compact) 0.34f else 0.36f).coerceIn(20f, 54f) * sp
        p.color = bodyOf(Color.WHITE)
        val dayNum = HomeWidgetsContent.toArabicDigits(hijri.day.toString())
        val fm = p.fontMetrics
        val numY = (if (compact) h * 0.56f else h * 0.50f) - (fm.ascent + fm.descent) * 0.5f
        c.drawText(dayNum, w * 0.5f, numY, p)

        // Hijri month + year
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = (if (compact) 10.5f else 12.5f) * sp
        p.color = subOf(0xF0FFF6E0.toInt(), 0xE8)
        val yearAr = HomeWidgetsContent.toArabicDigits(hijri.year.toString())
        c.drawText("${hijri.monthName} $yearAr هـ", w * 0.5f, if (compact) h - 9f * d else h - 25f * d, p)

        if (!compact) {
            p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            p.textSize = 9.8f * sp
            p.color = subOf(0x9EFFFFFF.toInt(), 0x9E)
            c.drawText(HomeWidgetsContent.gregorianArabic(now), w * 0.5f, h - 10f * d, p)
        }
        p.textAlign = Paint.Align.LEFT
    }

    /** Rotating timeless Arabic wisdom quote widget. */
    private fun drawQuoteWidget(c: Canvas, w: Float, h: Float) {
        val quote = HomeWidgetsContent.currentQuote(context, itemId)
        val rose = accentOf(0xFFFDA4AF.toInt())
        val padH = (if (w < 175f * d) 12f else 16f) * d
        val compact = h < 102f * d

        p.style = Paint.Style.FILL
        p.shader = RadialGradient(w * 0.5f, h * 0.15f, max(w, h) * 0.72f, glowOf(0x26FB7185, 0x24), 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null

        val headerBottom = if (compact) 8f * d else {
            p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            p.textSize = 10.2f * sp
            p.color = (rose and 0x00FFFFFF) or 0xD8000000.toInt()
            p.textAlign = Paint.Align.CENTER
            c.drawText("✦  حكمة اليوم  ✦", w * 0.5f, 20f * d, p)
            27f * d
        }
        val bodyH = (h - headerBottom - 12f * d).coerceAtLeast(22f * d)
        val bodyW = (w - padH * 2).toInt().coerceAtLeast((36f * d).toInt())
        val layout = fitCenteredArabicLayout(
            text = quote,
            typeface = HomeWidgetsContent.amiriFont(context),
            color = bodyOf(0xFFFFF1F2.toInt()),
            maxWidthPx = bodyW,
            maxHeightPx = bodyH,
            minSp = 10f,
            maxSp = if (compact) 14f else 18f,
            maxLines = if (compact) 2 else 4,
            lineMult = 1.24f
        )
        c.save()
        c.translate(padH, headerBottom + (bodyH - layout.height) * 0.5f)
        layout.draw(c)
        c.restore()
        p.textAlign = Paint.Align.LEFT
    }

    private fun drawOrnamentDivider(c: Canvas, cx: Float, cy: Float, totalW: Float, color: Int, alpha: Int) {
        val half = totalW * 0.5f
        val dSz = 3.6f * d
        p.style = Paint.Style.STROKE
        p.strokeWidth = 0.9f * d
        p.color = (color and 0x00FFFFFF) or ((alpha * 0.65f).toInt() shl 24)
        c.drawLine(cx - half, cy, cx - dSz * 2.1f, cy, p)
        c.drawLine(cx + dSz * 2.1f, cy, cx + half, cy, p)

        p.style = Paint.Style.FILL
        p.color = (color and 0x00FFFFFF) or (alpha shl 24)
        tmpPath.reset()
        tmpPath.moveTo(cx, cy - dSz)
        tmpPath.lineTo(cx + dSz * 1.25f, cy)
        tmpPath.lineTo(cx, cy + dSz)
        tmpPath.lineTo(cx - dSz * 1.25f, cy)
        tmpPath.close()
        c.drawPath(tmpPath, p)
    }

    private fun drawIslamicStar(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        p.style = Paint.Style.FILL
        p.color = color
        val inner = r * 0.45f
        tmpPath.reset()
        for (i in 0 until 16) {
            val a = i * Math.PI / 8.0
            val rad = if (i % 2 == 0) r else inner
            val x = cx + cos(a).toFloat() * rad
            val y = cy + sin(a).toFloat() * rad
            if (i == 0) tmpPath.moveTo(x, y) else tmpPath.lineTo(x, y)
        }
        tmpPath.close()
        c.drawPath(tmpPath, p)
    }

    private fun fitCenteredArabicLayout(
        text: String,
        typeface: Typeface,
        color: Int,
        maxWidthPx: Int,
        maxHeightPx: Float,
        minSp: Float,
        maxSp: Float,
        maxLines: Int,
        lineMult: Float
    ): StaticLayout {
        val key = "$maxWidthPx|${maxHeightPx.toInt()}|$color|${minSp.toInt()}|${maxSp.toInt()}|$maxLines|${(lineMult * 100).toInt()}|${System.identityHashCode(typeface)}|$text"
        cachedArabicLayout?.let { if (cachedArabicLayoutKey == key) return it }
        tp.typeface = typeface
        tp.color = color
        var best: StaticLayout? = null
        var cur = maxSp
        while (cur >= minSp) {
            tp.textSize = cur * sp
            val sl = StaticLayout.Builder.obtain(text, 0, text.length, tp, maxWidthPx)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setTextDirection(TextDirectionHeuristics.RTL)
                .setLineSpacing(0f, lineMult)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            best = sl
            val truncated = sl.lineCount > 0 && sl.getEllipsisCount(sl.lineCount - 1) > 0
            if (sl.height <= maxHeightPx && !truncated) {
                cachedArabicLayoutKey = key
                cachedArabicLayout = sl
                return sl
            }
            cur -= 1.0f
        }
        return (best ?: StaticLayout.Builder.obtain(text, 0, text.length, tp, maxWidthPx)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setIncludePad(false)
            .build()).also {
            cachedArabicLayoutKey = key
            cachedArabicLayout = it
        }
    }
}
