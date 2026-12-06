package com.oclock.liquidglass

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar
import kotlin.math.max
import kotlin.math.min

/** Entry describing one curated Quranic verse, Prophetic hadith, dhikr, or wisdom quote. */
internal data class AyahEntry(val text: String, val surah: String, val ayahNumber: String)
internal data class HadithEntry(val text: String, val source: String)
internal data class DhikrEntry(val text: String, val virtue: String, val target: Int = 33)
internal data class BuiltinWidgetMeta(
    val kind: String,
    val title: String,
    val subtitle: String,
    val category: String,
    val defaultSpanX: Int,
    val defaultSpanY: Int
)

/**
 * Offline curated content, bundled calligraphic fonts, Umm al-Qura Hijri formatting,
 * and per-widget interaction state for OClock's built-in Home widgets.
 */
internal object HomeWidgetsContent {
    private const val PREFS_NAME = "glass_home_widgets_v1"
    private const val ROTATION_WINDOW_MS = 4L * 60L * 60L * 1000L // rotate every 4 hours

    val CATALOG: List<BuiltinWidgetMeta> = listOf(
        // الصور والزخرفة
        BuiltinWidgetMeta("photo", "صورة من جهازك", "تتكيّف تلقائيًا مع أي مقاس", "featured", 2, 2),
        BuiltinWidgetMeta("weekday", "يوم الأسبوع المزخرف", "خط رقعة ونسخ عربي مزخرف", "featured", 2, 2),
        // القرآن والأذكار والهجري
        BuiltinWidgetMeta("ayah", "آيات قرآنية متغيّرة", "خط مصحفي أميري • اضغط للتالي", "islamic", 4, 2),
        BuiltinWidgetMeta("hadith", "أحاديث قصيرة متغيّرة", "صحيح البخاري ومسلم • اضغط للتالي", "islamic", 4, 2),
        BuiltinWidgetMeta("dhikr", "أذكار وتسبيح", "عدّاد تفاعلي مع حلقة تقدم", "islamic", 2, 2),
        BuiltinWidgetMeta("hijri", "التقويم الهجري", "تقويم أم القرى والميلادي", "islamic", 2, 2),
        BuiltinWidgetMeta("quote", "حكمة اليوم", "عبارات ملهمة متجددة", "islamic", 2, 2),
        // الأساسية
        BuiltinWidgetMeta("calendar", "التقويم", "اليوم والتاريخ الميلادي", "core", 2, 2),
        BuiltinWidgetMeta("clock", "الساعة", "ساعة عقارب أنيقة", "core", 2, 2),
        BuiltinWidgetMeta("battery", "بطارية الهاتف", "نسبة الشحن بحلقة دائرية", "core", 2, 2),
        BuiltinWidgetMeta("year", "تقدم السنة", "نقاط أيام السنة المنقضية", "core", 4, 1),
        BuiltinWidgetMeta("music", "الموسيقى", "المقطع المشغّل وتحكم سريع", "core", 4, 2)
    )

    val ALL_BUILTIN_KINDS: Set<String> = CATALOG.map { it.kind }.toSet()

    fun defaultSpanFor(kind: String): Pair<Int, Int> {
        val meta = CATALOG.firstOrNull { it.kind == kind }
        return if (meta != null) meta.defaultSpanX to meta.defaultSpanY else 2 to 2
    }

    fun titleFor(kind: String): String =
        CATALOG.firstOrNull { it.kind == kind }?.title ?: "الويدجت"

    /** Vocalized Arabic day names indexed by [Calendar.DAY_OF_WEEK] (1 = Sunday .. 7 = Saturday). */
    val WEEKDAYS_VOCALIZED: Map<Int, String> = mapOf(
        Calendar.SUNDAY to "الأَحَد",
        Calendar.MONDAY to "الإِثْنَيْن",
        Calendar.TUESDAY to "الثُّلَاثَاء",
        Calendar.WEDNESDAY to "الأَرْبِعَاء",
        Calendar.THURSDAY to "الخَمِيس",
        Calendar.FRIDAY to "الجُمُعَة",
        Calendar.SATURDAY to "السَّبْت"
    )

    val WEEKDAYS_SUBTITLE: Map<Int, String> = mapOf(
        Calendar.SUNDAY to "بداية أسبوع موفّقة",
        Calendar.MONDAY to "يوم العمل والعطاء",
        Calendar.TUESDAY to "خطوة أقرب لهدفك",
        Calendar.WEDNESDAY to "منتصف الأسبوع",
        Calendar.THURSDAY to "ختام أسبوع جميل",
        Calendar.FRIDAY to "جُمعة مُباركة طيّبة",
        Calendar.SATURDAY to "راحة وطمأنينة"
    )

    val HIJRI_MONTHS_AR: List<String> = listOf(
        "مُحَرَّم",
        "صَفَر",
        "رَبِيع الأَوَّل",
        "رَبِيع الآخِر",
        "جُمَادَى الأُولَى",
        "جُمَادَى الآخِرَة",
        "رَجَب",
        "شَعْبَان",
        "رَمَضَان",
        "شَوَّال",
        "ذُو القَعْدَة",
        "ذُو الحِجَّة"
    )

    val GREGORIAN_MONTHS_AR: List<String> = listOf(
        "يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو",
        "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"
    )

    /** 16 authentic, carefully verified Quranic verses with exact Surah & Ayah reference. */
    val AYAT: List<AyahEntry> = listOf(
        AyahEntry("فَإِنَّ مَعَ الْعُسْرِ يُسْرًا", "الشرح", "٥"),
        AyahEntry("وَمَن يَتَوَكَّلْ عَلَى اللَّهِ فَهُوَ حَسْبُهُ", "الطلاق", "٣"),
        AyahEntry("أَلَا بِذِكْرِ اللَّهِ تَطْمَئِنُّ الْقُلُوبُ", "الرعد", "٢٨"),
        AyahEntry("لَا يُكَلِّفُ اللَّهُ نَفْسًا إِلَّا وُسْعَهَا", "البقرة", "٢٨٦"),
        AyahEntry("وَقُل رَّبِّ زِدْنِي عِلْمًا", "طه", "١١٤"),
        AyahEntry("فَاذْكُرُونِي أَذْكُرْكُمْ وَاشْكُرُوا لِي وَلَا تَكْفُرُونِ", "البقرة", "١٥٢"),
        AyahEntry("وَلَسَوْفَ يُعْطِيكَ رَبُّكَ فَتَرْضَى", "الضحى", "٥"),
        AyahEntry("إِنَّ اللَّهَ مَعَ الصَّابِرِينَ", "البقرة", "١٥٣"),
        AyahEntry("وَرَحْمَتِي وَسِعَتْ كُلَّ شَيْءٍ", "الأعراف", "١٥٦"),
        AyahEntry("وَهُوَ مَعَكُمْ أَيْنَ مَا كُنتُمْ", "الحديد", "٤"),
        AyahEntry("وَإِذَا سَأَلَكَ عِبَادِي عَنِّي فَإِنِّي قَرِيبٌ", "البقرة", "١٨٦"),
        AyahEntry("لَئِن شَكَرْتُمْ لَأَزِيدَنَّكُمْ", "إبراهيم", "٧"),
        AyahEntry("وَمَا تَوْفِيقِي إِلَّا بِاللَّهِ", "هود", "٨٨"),
        AyahEntry("ادْعُونِي أَسْتَجِبْ لَكُمْ", "غافر", "٦٠"),
        AyahEntry("إِنَّ مَعِيَ رَبِّي سَيَهْدِينِ", "الشعراء", "٦٢"),
        AyahEntry("رَبَّنَا آتِنَا فِي الدُّنْيَا حَسَنَةً وَفِي الْآخِرَةِ حَسَنَةً وَقِنَا عَذَابَ النَّارِ", "البقرة", "٢٠١")
    )

    /** 14 concise authentic Prophetic hadiths from Sahih al-Bukhari & Sahih Muslim. */
    val HADITHS: List<HadithEntry> = listOf(
        HadithEntry("إِنَّمَا الْأَعْمَالُ بِالنِّيَّاتِ، وَإِنَّمَا لِكُلِّ امْرِئٍ مَا نَوَى", "متفق عليه"),
        HadithEntry("خَيْرُكُمْ مَنْ تَعَلَّمَ الْقُرْآنَ وَعَلَّمَهُ", "رواه البخاري"),
        HadithEntry("الْكَلِمَةُ الطَّيِّبَةُ صَدَقَةٌ", "متفق عليه"),
        HadithEntry("لَا يُؤْمِنُ أَحَدُكُمْ حَتَّى يُحِبَّ لِأَخِيهِ مَا يُحِبُّ لِنَفْسِهِ", "متفق عليه"),
        HadithEntry("الدِّينُ النَّصِيحَةُ", "رواه مسلم"),
        HadithEntry("يَسِّرُوا وَلَا تُعَسِّرُوا، وَبَشِّرُوا وَلَا تُنَفِّرُوا", "متفق عليه"),
        HadithEntry("أَحَبُّ الْأَعْمَالِ إِلَى اللَّهِ أَدْوَمُهَا وَإِنْ قَلَّ", "متفق عليه"),
        HadithEntry("مَنْ سَلَكَ طَرِيقًا يَلْتَمِسُ فِيهِ عِلْمًا سَهَّلَ اللَّهُ لَهُ بِهِ طَرِيقًا إِلَى الْجَنَّةِ", "رواه مسلم"),
        HadithEntry("الطُّهُورُ شَطْرُ الْإِيمَانِ، وَالْحَمْدُ لِلَّهِ تَمْلَأُ الْمِيزَانَ", "رواه مسلم"),
        HadithEntry("مَنْ كَانَ يُؤْمِنُ بِاللَّهِ وَالْيَوْمِ الْآخِرِ فَلْيَقُلْ خَيْرًا أَوْ لِيَصْمُتْ", "متفق عليه"),
        HadithEntry("مَنْ لَا يَرْحَمُ لَا يُرْحَمُ", "متفق عليه"),
        HadithEntry("كَلِمَتَانِ خَفِيفَتَانِ عَلَى اللِّسَانِ، ثَقِيلَتَانِ فِي الْمِيزَانِ: سُبْحَانَ اللَّهِ وَبِحَمْدِهِ، سُبْحَانَ اللَّهِ الْعَظِيمِ", "متفق عليه"),
        HadithEntry("إِنَّ اللَّهَ رَفِيقٌ يُحِبُّ الرِّفْقَ فِي الْأَمْرِ كُلِّهِ", "متفق عليه"),
        HadithEntry("لَا تَحْقِرَنَّ مِنَ الْمَعْرُوفِ شَيْئًا، وَلَوْ أَنْ تَلْقَى أَخَاكَ بِوَجْهٍ طَلْقٍ", "رواه مسلم")
    )

    val AZKAR: List<DhikrEntry> = listOf(
        DhikrEntry("سُبْحَانَ اللَّهِ وَبِحَمْدِهِ", "غُفرت خطاياه وإن كانت مثل زبد البحر", 33),
        DhikrEntry("الْحَمْدُ لِلَّهِ", "تملأ الميزان", 33),
        DhikrEntry("اللَّهُ أَكْبَرُ", "أحبّ الكلام إلى الله", 33),
        DhikrEntry("لَا إِلَهَ إِلَّا اللَّهُ", "أفضل الذكر", 33),
        DhikrEntry("أَسْتَغْفِرُ اللَّهَ الْعَظِيمَ", "راحةٌ للقلب ومغفرة", 33),
        DhikrEntry("لَا حَوْلَ وَلَا قُوَّةَ إِلَّا بِاللَّهِ", "كنزٌ من كنوز الجنة", 33),
        DhikrEntry("اللَّهُمَّ صَلِّ وَسَلِّمْ عَلَى نَبِيِّنَا مُحَمَّدٍ", "صلّى الله عليه بها عشرًا", 10)
    )

    val QUOTES: List<String> = listOf(
        "الهدوءُ نصفُ الحكمة، والصبرُ مفتاحُ الفرج.",
        "خطوةٌ صغيرةٌ كلَّ يوم تصنعُ فرقًا عظيمًا.",
        "ازرعْ جميلًا ولو في غيرِ موضعهِ، فلن يضيعَ جميلٌ أينما زُرعا.",
        "ما كانَ لكَ سيأتيكَ رغمَ ضعفك، وما ليسَ لكَ لن تنالهُ بقوّتك.",
        "كنْ لطيفًا؛ فكلُّ من تقابلهُ يخوضُ معركةً لا تعلمُ عنها شيئًا.",
        "البداياتُ الجميلةُ تبدأُ بقلبٍ مطمئنٍّ ونيّةٍ صادقة.",
        "الوقتُ أنفسُ ما عُنيتَ بحفظهِ، فأحسِن استثمارَ يومك.",
        "القناعةُ كنزٌ يغني الروحَ قبل اليد.",
        "الاستمرارُ الهادئُ يسبقُ الحماسَ العابر.",
        "أجملُ الأيامِ لم تأتِ بعد؛ أحسِن الظنَّ بالله."
    )

    @Volatile private var ruqaaCache: Typeface? = null
    @Volatile private var quranCache: Typeface? = null
    @Volatile private var amiriCache: Typeface? = null

    fun ruqaaFont(context: Context): Typeface {
        ruqaaCache?.let { return it }
        val loaded = runCatching { Typeface.createFromAsset(context.assets, "fonts/aref_ruqaa.ttf") }
            .getOrElse { Typeface.create(Typeface.SERIF, Typeface.BOLD) }
        ruqaaCache = loaded
        return loaded
    }

    fun quranFont(context: Context): Typeface {
        quranCache?.let { return it }
        val loaded = runCatching { Typeface.createFromAsset(context.assets, "fonts/amiri_quran.ttf") }
            .getOrElse { amiriFont(context) }
        quranCache = loaded
        return loaded
    }

    fun amiriFont(context: Context): Typeface {
        amiriCache?.let { return it }
        val loaded = runCatching { Typeface.createFromAsset(context.assets, "fonts/amiri_bold.ttf") }
            .getOrElse { Typeface.create(Typeface.SERIF, Typeface.BOLD) }
        amiriCache = loaded
        return loaded
    }

    /** Convert Western ASCII digits to Arabic-Indic digits for cohesive calligraphic display. */
    fun toArabicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            sb.append(if (ch in '0'..'9') ('\u0660' + (ch - '0')) else ch)
        }
        return sb.toString()
    }

    data class HijriDate(val day: Int, val monthName: String, val year: Int)

    /** Live offline Umm al-Qura Hijri date (API 26+ java.time HijrahDate — Islamic-umalqura with safe fallback). */
    fun currentHijriDate(nowMs: Long = System.currentTimeMillis()): HijriDate {
        return runCatching {
            val localDate = java.time.Instant.ofEpochMilli(nowMs)
                .atZone(java.time.ZoneId.systemDefault())
                .toLocalDate()
            val h = java.time.chrono.HijrahDate.from(localDate)
            val day = h.get(java.time.temporal.ChronoField.DAY_OF_MONTH)
            val month = (h.get(java.time.temporal.ChronoField.MONTH_OF_YEAR) - 1).coerceIn(0, 11)
            val year = h.get(java.time.temporal.ChronoField.YEAR_OF_ERA)
            HijriDate(day, HIJRI_MONTHS_AR[month], year)
        }.getOrElse {
            // Simple Kuwaity algorithmic fallback for headless unit-test environments without ICU data
            val jd = (nowMs / 86_400_000L) + 2440588L
            val l = jd - 1948440L + 10632L
            val n = (l - 1L) / 10631L
            val l2 = l - 10631L * n + 354L
            val j = ((10985L - l2) / 5316L) * ((50L * l2) / 17719L) + (l2 / 5670L) * ((43L * l2) / 15238L)
            val l3 = l2 - ((30L - j) / 15L) * ((17719L * j) / 50L) - (j / 16L) * ((15238L * j) / 43L) + 29L
            val month = ((24L * l3) / 709L).toInt().coerceIn(1, 12)
            val day = (l3 - (709L * month) / 24L).toInt().coerceIn(1, 30)
            val year = (30L * n + j - 30L).toInt()
            HijriDate(day, HIJRI_MONTHS_AR[month - 1], year)
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun slotIndex(nowMs: Long, size: Int, offset: Int, seed: Int): Int {
        if (size <= 0) return 0
        val bucket = (nowMs / ROTATION_WINDOW_MS).toInt()
        val raw = (bucket + offset + (seed and 0x7fff)) % size
        return if (raw < 0) raw + size else raw
    }

    fun currentAyah(context: Context, itemId: String, nowMs: Long = System.currentTimeMillis()): AyahEntry {
        if (itemId.isEmpty()) return AYAT[0]
        val offset = prefs(context).getInt("ayah_off_$itemId", 0)
        return AYAT[slotIndex(nowMs, AYAT.size, offset, itemId.hashCode())]
    }

    fun advanceAyah(context: Context, itemId: String) {
        if (itemId.isEmpty()) return
        val p = prefs(context)
        p.edit().putInt("ayah_off_$itemId", (p.getInt("ayah_off_$itemId", 0) + 1) % AYAT.size).apply()
    }

    fun currentHadith(context: Context, itemId: String, nowMs: Long = System.currentTimeMillis()): HadithEntry {
        if (itemId.isEmpty()) return HADITHS[0]
        val offset = prefs(context).getInt("hadith_off_$itemId", 0)
        return HADITHS[slotIndex(nowMs, HADITHS.size, offset, itemId.hashCode())]
    }

    fun advanceHadith(context: Context, itemId: String) {
        if (itemId.isEmpty()) return
        val p = prefs(context)
        p.edit().putInt("hadith_off_$itemId", (p.getInt("hadith_off_$itemId", 0) + 1) % HADITHS.size).apply()
    }

    fun currentQuote(context: Context, itemId: String, nowMs: Long = System.currentTimeMillis()): String {
        if (itemId.isEmpty()) return QUOTES[0]
        val offset = prefs(context).getInt("quote_off_$itemId", 0)
        return QUOTES[slotIndex(nowMs, QUOTES.size, offset, itemId.hashCode())]
    }

    fun advanceQuote(context: Context, itemId: String) {
        if (itemId.isEmpty()) return
        val p = prefs(context)
        p.edit().putInt("quote_off_$itemId", (p.getInt("quote_off_$itemId", 0) + 1) % QUOTES.size).apply()
    }

    /** 0 = Ruqaa gold, 1 = Ruqaa crystal silver, 2 = Amiri classic sky-blue. */
    fun weekdayStyle(context: Context, itemId: String): Int =
        if (itemId.isEmpty()) 0 else prefs(context).getInt("wd_style_$itemId", 0).coerceIn(0, 2)

    fun cycleWeekdayStyle(context: Context, itemId: String): Int {
        if (itemId.isEmpty()) return 0
        val next = (weekdayStyle(context, itemId) + 1) % 3
        prefs(context).edit().putInt("wd_style_$itemId", next).apply()
        return next
    }

    fun currentDhikrState(context: Context, itemId: String): Pair<DhikrEntry, Int> {
        if (itemId.isEmpty()) return AZKAR[0] to 12
        val p = prefs(context)
        val idx = (p.getInt("dhikr_idx_$itemId", 0) % AZKAR.size + AZKAR.size) % AZKAR.size
        val entry = AZKAR[idx]
        val count = p.getInt("dhikr_cnt_$itemId", 0).coerceIn(0, entry.target)
        return entry to count
    }

    /** Returns `true` when completing a full dhikr round and auto-advancing to the next phrase. */
    fun tapDhikr(context: Context, itemId: String): Boolean {
        if (itemId.isEmpty()) return false
        val p = prefs(context)
        val idx = (p.getInt("dhikr_idx_$itemId", 0) % AZKAR.size + AZKAR.size) % AZKAR.size
        val entry = AZKAR[idx]
        val nextCount = p.getInt("dhikr_cnt_$itemId", 0) + 1
        return if (nextCount >= entry.target) {
            p.edit()
                .putInt("dhikr_idx_$itemId", (idx + 1) % AZKAR.size)
                .putInt("dhikr_cnt_$itemId", 0)
                .apply()
            true
        } else {
            p.edit().putInt("dhikr_cnt_$itemId", nextCount).apply()
            false
        }
    }

    fun nextDhikr(context: Context, itemId: String) {
        if (itemId.isEmpty()) return
        val p = prefs(context)
        val idx = (p.getInt("dhikr_idx_$itemId", 0) + 1) % AZKAR.size
        p.edit().putInt("dhikr_idx_$itemId", idx).putInt("dhikr_cnt_$itemId", 0).apply()
    }

    fun resetDhikr(context: Context, itemId: String) {
        if (itemId.isEmpty()) return
        prefs(context).edit().putInt("dhikr_cnt_$itemId", 0).apply()
    }

    fun clearWidgetState(context: Context, itemId: String) {
        if (itemId.isEmpty()) return
        prefs(context).edit()
            .remove("ayah_off_$itemId")
            .remove("hadith_off_$itemId")
            .remove("quote_off_$itemId")
            .remove("wd_style_$itemId")
            .remove("dhikr_idx_$itemId")
            .remove("dhikr_cnt_$itemId")
            .apply()
        WidgetPhotoStore.delete(context, itemId)
    }

    /** Format short Arabic Gregorian date like `٦ ديسمبر ٢٠٢٦`. */
    fun gregorianArabic(now: Calendar): String {
        val day = toArabicDigits(now.get(Calendar.DAY_OF_MONTH).toString())
        val month = GREGORIAN_MONTHS_AR[now.get(Calendar.MONTH).coerceIn(0, 11)]
        val year = toArabicDigits(now.get(Calendar.YEAR).toString())
        return "$day $month $year"
    }

    fun gregorianShortArabic(now: Calendar): String {
        val day = toArabicDigits(now.get(Calendar.DAY_OF_MONTH).toString())
        val month = GREGORIAN_MONTHS_AR[now.get(Calendar.MONTH).coerceIn(0, 11)]
        return "$day $month"
    }

    fun computeCenterCropMatrix(srcW: Int, srcH: Int, dstW: Float, dstH: Float, out: Matrix) {
        out.reset()
        if (srcW <= 0 || srcH <= 0 || dstW <= 0f || dstH <= 0f) return
        val scale = max(dstW / srcW.toFloat(), dstH / srcH.toFloat())
        val dx = (dstW - srcW * scale) * 0.5f
        val dy = (dstH - srcH * scale) * 0.5f
        out.setScale(scale, scale)
        out.postTranslate(dx, dy)
    }
}

/**
 * Per-widget private photo storage (`filesDir/widget_photos/<safeId>.jpg`) so picked images
 * survive reboots without lingering URI grants and stay memory-bounded via LRU cache.
 */
internal object WidgetPhotoStore {
    private const val DIR_NAME = "widget_photos"
    private const val MAX_SIDE_PX = 1024
    private val cache = object : LruCache<String, Bitmap>(10 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.allocationByteCount)
    }

    private fun safeName(itemId: String): String =
        itemId.replace(Regex("[^a-zA-Z0-9._-]"), "_") + ".jpg"

    fun fileFor(context: Context, itemId: String): File {
        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, safeName(itemId))
    }

    fun hasPhoto(context: Context, itemId: String): Boolean {
        if (itemId.isEmpty()) return false
        val f = File(File(context.filesDir, DIR_NAME), safeName(itemId))
        return f.isFile && f.length() > 0L
    }

    fun getCached(context: Context, itemId: String): Bitmap? {
        if (itemId.isEmpty()) return null
        val f = File(File(context.filesDir, DIR_NAME), safeName(itemId))
        if (!f.isFile || f.length() <= 0L) return null
        val key = "${itemId}_${f.lastModified()}"
        return cache.get(key)
    }

    fun loadSync(context: Context, itemId: String): Bitmap? {
        if (itemId.isEmpty()) return null
        val f = File(File(context.filesDir, DIR_NAME), safeName(itemId))
        if (!f.isFile || f.length() <= 0L) return null
        val key = "${itemId}_${f.lastModified()}"
        cache.get(key)?.let { if (!it.isRecycled) return it }
        val bmp = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, opts)
            var sample = 1
            val longest = max(opts.outWidth, opts.outHeight)
            while (longest / sample > MAX_SIDE_PX * 2) sample *= 2
            BitmapFactory.decodeFile(
                f.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            )
        }.getOrNull() ?: return null
        cache.put(key, bmp)
        return bmp
    }

    /** Save an already-decoded [Bitmap] into private app storage and warm the cache. */
    fun saveBitmap(context: Context, itemId: String, source: Bitmap): Boolean {
        if (itemId.isEmpty() || source.isRecycled) return false
        return runCatching {
            val scaled = scaleDown(source, MAX_SIDE_PX)
            val target = fileFor(context, itemId)
            FileOutputStream(target).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            evictForItem(itemId)
            cache.put("${itemId}_${target.lastModified()}", scaled)
            true
        }.getOrDefault(false)
    }

    /** Decode a picked gallery/photo [Uri] safely off the UI thread and save to private storage. */
    fun importFromUri(context: Context, itemId: String, uri: Uri): Boolean {
        if (itemId.isEmpty()) return false
        val bmp = decodeUriWithFallback(context, uri) ?: return false
        return saveBitmap(context, itemId, bmp)
    }

    private fun decodeUriWithFallback(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28) {
            val decoded = runCatching {
                val src = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
                android.graphics.ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width; val h = info.size.height
                    val longest = max(w, h)
                    if (longest > MAX_SIDE_PX) {
                        val s = MAX_SIDE_PX.toFloat() / longest.toFloat()
                        decoder.setTargetSize(max(1, (w * s).toInt()), max(1, (h * s).toInt()))
                    }
                }
            }.getOrNull()
            if (decoded != null) return decoded
        }
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest > 0) {
                while (longest / sample > MAX_SIDE_PX) sample *= 2
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            }
        }.getOrNull()
    }

    fun delete(context: Context, itemId: String) {
        if (itemId.isEmpty()) return
        evictForItem(itemId)
        runCatching { File(File(context.filesDir, DIR_NAME), safeName(itemId)).delete() }
    }

    private fun evictForItem(itemId: String) {
        val prefix = "${itemId}_"
        val snap = cache.snapshot().keys.filter { it.startsWith(prefix) }
        snap.forEach { cache.remove(it) }
    }

    private fun scaleDown(src: Bitmap, maxSide: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxSide) return src.copy(Bitmap.Config.ARGB_8888, false)
        val scale = maxSide.toFloat() / min(Int.MAX_VALUE, longest).toFloat()
        return Bitmap.createScaledBitmap(
            src,
            max(1, (src.width * scale).toInt()),
            max(1, (src.height * scale).toInt()),
            true
        )
    }
}
