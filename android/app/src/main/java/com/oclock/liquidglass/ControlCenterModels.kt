package com.oclock.liquidglass

import android.graphics.Bitmap
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class ControlCategory(val titleAr: String) {
    CONNECTIVITY("الشبكة والاتصال"),
    MEDIA_DISPLAY("الشاشة والصوت"),
    UTILITIES("الأدوات السريعة")
}

enum class ControlType(
    val id: String,
    val titleAr: String,
    val shortTitleAr: String,
    val category: ControlCategory,
    val defaultColSpan: Int,
    val defaultRowSpan: Int
) {
    CONNECTIVITY("connectivity", "الاتصال والشبكات", "الاتصال", ControlCategory.CONNECTIVITY, 2, 2),
    MEDIA("media", "الموسيقى والوسائط", "الموسيقى", ControlCategory.MEDIA_DISPLAY, 2, 2),
    BRIGHTNESS("brightness", "سطوع الشاشة", "السطوع", ControlCategory.MEDIA_DISPLAY, 1, 2),
    VOLUME("volume", "مستوى الصوت", "الصوت", ControlCategory.MEDIA_DISPLAY, 1, 2),
    ROTATION("rotation", "قفل التدوير", "التدوير", ControlCategory.UTILITIES, 1, 1),
    MUTE("mute", "وضع الصامت والاهتزاز", "الصوت/صامت", ControlCategory.MEDIA_DISPLAY, 1, 1),
    FLASHLIGHT("flashlight", "المصباح اليدوي", "المصباح", ControlCategory.UTILITIES, 1, 1),
    FOCUS("focus", "التركيز وعدم الإزعاج", "التركيز", ControlCategory.UTILITIES, 2, 1),
    WIFI("wifi", "شبكة Wi-Fi", "Wi-Fi", ControlCategory.CONNECTIVITY, 2, 1),
    BLUETOOTH("bluetooth", "البلوتوث", "Bluetooth", ControlCategory.CONNECTIVITY, 2, 1),
    CELLULAR("cellular", "البيانات الخلوية", "البيانات", ControlCategory.CONNECTIVITY, 1, 1),
    AIRPLANE("airplane", "وضع الطيران", "الطيران", ControlCategory.CONNECTIVITY, 1, 1),
    HOTSPOT("hotspot", "نقطة الاتصال", "نقطة الاتصال", ControlCategory.CONNECTIVITY, 1, 1),
    LOCATION("location", "خدمات الموقع GPS", "الموقع", ControlCategory.CONNECTIVITY, 1, 1),
    BATTERY("battery", "البطارية وتوفير الطاقة", "البطارية", ControlCategory.UTILITIES, 1, 1),
    TIMER("timer", "المؤقت السريع", "المؤقت", ControlCategory.UTILITIES, 1, 1),
    CAMERA("camera", "الكاميرا", "الكاميرا", ControlCategory.UTILITIES, 1, 1),
    CALCULATOR("calculator", "الآلة الحاسبة", "الحاسبة", ControlCategory.UTILITIES, 1, 1),
    DARK_MODE("dark_mode", "الوضع الداكن وراحة العين", "راحة العين", ControlCategory.MEDIA_DISPLAY, 1, 1),
    ALARM("alarm", "المنبه والساعة", "المنبه", ControlCategory.UTILITIES, 1, 1),
    KEEP_AWAKE("keep_awake", "إبقاء الشاشة مضاءة", "عدم الإطفاء", ControlCategory.MEDIA_DISPLAY, 1, 1),
    LOCK_CUSTOMIZE("lock_customize", "تخصيص شاشة القفل", "تخصيص", ControlCategory.UTILITIES, 1, 1);

    fun nextSize(curW: Int, curH: Int): Pair<Int, Int> {
        val options = allowedSizes()
        val idx = options.indexOfFirst { it.first == curW && it.second == curH }
        return if (idx >= 0) options[(idx + 1) % options.size] else options.first()
    }

    fun allowedSizes(): List<Pair<Int, Int>> = when (this) {
        CONNECTIVITY -> listOf(2 to 2, 4 to 1, 4 to 2, 2 to 1)
        MEDIA -> listOf(2 to 2, 4 to 1, 4 to 2, 2 to 1)
        BRIGHTNESS, VOLUME -> listOf(1 to 2, 2 to 2, 2 to 1, 1 to 1, 4 to 1)
        FOCUS, WIFI, BLUETOOTH -> listOf(2 to 1, 1 to 1, 2 to 2, 4 to 1)
        else -> listOf(1 to 1, 2 to 1, 1 to 2, 2 to 2)
    }

    companion object {
        fun fromId(id: String?): ControlType? = entries.firstOrNull { it.id == id }
    }
}

enum class ControlLayoutPreset(val id: String, val labelAr: String) {
    CLASSIC("classic", "كلاسيكي"),
    IOS26_WIDE("ios26", "iOS 26 العريض"),
    COMPACT("compact", "مضغوط")
}

data class ControlTileItem(
    val id: String,
    val type: ControlType,
    var col: Int,
    var row: Int,
    var colSpan: Int,
    var rowSpan: Int
)

data class ControlCenterConfig(
    var panelWidthPct: Int = 85,
    var tileHeightScalePct: Int = 100,
    var tileGapDp: Float = 14.5f,
    var tiles: MutableList<ControlTileItem> = ControlGridSolver.defaultTiles(ControlLayoutPreset.CLASSIC),
    var layoutVer: Int = 2
) {
    fun clamp() {
        panelWidthPct = panelWidthPct.coerceIn(72, 100)
        tileHeightScalePct = tileHeightScalePct.coerceIn(76, 134)
        tileGapDp = tileGapDp.coerceIn(7f, 18f)
        for (t in tiles) {
            t.colSpan = t.colSpan.coerceIn(1, ControlGridSolver.COLS)
            t.rowSpan = t.rowSpan.coerceIn(1, 3)
            t.col = t.col.coerceIn(0, ControlGridSolver.COLS - t.colSpan)
            t.row = max(0, t.row)
        }
        ControlGridSolver.packGrid(tiles)
    }

    fun toJsonString(): String = toJson().toString()

    fun toJson(): JSONObject {
        clamp()
        val arr = JSONArray()
        for (t in tiles) {
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("type", t.type.id)
                    put("col", t.col)
                    put("row", t.row)
                    put("colSpan", t.colSpan)
                    put("rowSpan", t.rowSpan)
                }
            )
        }
        return JSONObject().apply {
            put("panelWidthPct", panelWidthPct)
            put("tileHeightScalePct", tileHeightScalePct)
            put("tileGapDp", tileGapDp.toDouble())
            put("layoutVer", layoutVer)
            put("tiles", arr)
        }
    }

    companion object {
        fun fromJsonString(raw: String?): ControlCenterConfig = fromJson(raw)

        fun fromJson(raw: String?): ControlCenterConfig {
            val out = ControlCenterConfig()
            if (raw.isNullOrBlank()) return out
            return try {
                val j = JSONObject(raw)
                val loadedVer = j.optInt("layoutVer", 1)
                out.panelWidthPct = j.optInt("panelWidthPct", out.panelWidthPct)
                out.tileHeightScalePct = j.optInt("tileHeightScalePct", out.tileHeightScalePct)
                out.tileGapDp = j.optDouble("tileGapDp", out.tileGapDp.toDouble()).toFloat()
                if (loadedVer < 2) {
                    if (out.panelWidthPct == 92) out.panelWidthPct = 85
                    if (abs(out.tileGapDp - 11.5f) < 0.25f) out.tileGapDp = 14.5f
                }
                out.layoutVer = 2
                val arr = j.optJSONArray("tiles")
                if (arr != null && arr.length() > 0) {
                    val loaded = ArrayList<ControlTileItem>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val type = ControlType.fromId(o.optString("type")) ?: continue
                        val id = o.optString("id").takeIf { it.isNotBlank() } ?: "${type.id}_$i"
                        loaded.add(
                            ControlTileItem(
                                id = id,
                                type = type,
                                col = o.optInt("col", 0),
                                row = o.optInt("row", 0),
                                colSpan = o.optInt("colSpan", type.defaultColSpan),
                                rowSpan = o.optInt("rowSpan", type.defaultRowSpan)
                            )
                        )
                    }
                    if (loaded.isNotEmpty()) out.tiles = loaded
                }
                out.clamp()
                out
            } catch (_: Throwable) {
                out.clamp()
                out
            }
        }
    }
}

object ControlGridSolver {
    const val COLS = 4

    fun defaultTiles(preset: ControlLayoutPreset): MutableList<ControlTileItem> {
        var seq = 0
        fun item(type: ControlType, c: Int, r: Int, w: Int = type.defaultColSpan, h: Int = type.defaultRowSpan): ControlTileItem {
            seq++
            return ControlTileItem("cc_${type.id}_$seq", type, c, r, w, h)
        }
        return when (preset) {
            ControlLayoutPreset.CLASSIC -> mutableListOf(
                item(ControlType.CONNECTIVITY, 0, 0, 2, 2),
                item(ControlType.MEDIA, 2, 0, 2, 2),
                item(ControlType.ROTATION, 0, 2, 1, 1),
                item(ControlType.MUTE, 1, 2, 1, 1),
                item(ControlType.FOCUS, 0, 3, 2, 1),
                item(ControlType.BRIGHTNESS, 2, 2, 1, 2),
                item(ControlType.VOLUME, 3, 2, 1, 2),
                item(ControlType.FLASHLIGHT, 0, 4, 1, 1),
                item(ControlType.TIMER, 1, 4, 1, 1),
                item(ControlType.CALCULATOR, 2, 4, 1, 1),
                item(ControlType.CAMERA, 3, 4, 1, 1),
                item(ControlType.DARK_MODE, 0, 5, 1, 1),
                item(ControlType.BLUETOOTH, 1, 5, 1, 1),
                item(ControlType.CELLULAR, 2, 5, 1, 1),
                item(ControlType.BATTERY, 3, 5, 1, 1)
            )
            ControlLayoutPreset.IOS26_WIDE -> mutableListOf(
                item(ControlType.AIRPLANE, 0, 0, 1, 1),
                item(ControlType.CELLULAR, 1, 0, 1, 1),
                item(ControlType.HOTSPOT, 2, 0, 1, 1),
                item(ControlType.BATTERY, 3, 0, 1, 1),
                item(ControlType.WIFI, 0, 1, 2, 1),
                item(ControlType.BLUETOOTH, 0, 2, 2, 1),
                item(ControlType.VOLUME, 2, 1, 1, 2),
                item(ControlType.BRIGHTNESS, 3, 1, 1, 2),
                item(ControlType.MEDIA, 0, 3, 4, 1),
                item(ControlType.ROTATION, 0, 4, 2, 1),
                item(ControlType.FOCUS, 2, 4, 2, 1),
                item(ControlType.TIMER, 0, 5, 1, 1),
                item(ControlType.DARK_MODE, 1, 5, 1, 1),
                item(ControlType.ALARM, 2, 5, 1, 1),
                item(ControlType.CALCULATOR, 3, 5, 1, 1),
                item(ControlType.MUTE, 0, 6, 1, 1),
                item(ControlType.KEEP_AWAKE, 1, 6, 1, 1),
                item(ControlType.CAMERA, 2, 6, 1, 1),
                item(ControlType.FLASHLIGHT, 3, 6, 1, 1)
            )
            ControlLayoutPreset.COMPACT -> mutableListOf(
                item(ControlType.CONNECTIVITY, 0, 0, 2, 2),
                item(ControlType.BRIGHTNESS, 2, 0, 1, 2),
                item(ControlType.VOLUME, 3, 0, 1, 2),
                item(ControlType.MEDIA, 0, 2, 4, 1),
                item(ControlType.FOCUS, 0, 3, 2, 1),
                item(ControlType.FLASHLIGHT, 2, 3, 1, 1),
                item(ControlType.CAMERA, 3, 3, 1, 1)
            )
        }
    }

    fun packGrid(tiles: MutableList<ControlTileItem>, priorityId: String? = null) {
        if (tiles.isEmpty()) return
        val maxRows = 80
        val occ = Array(maxRows) { BooleanArray(COLS) }

        fun fits(c: Int, r: Int, w: Int, h: Int): Boolean {
            if (c < 0 || r < 0 || c + w > COLS || r + h > maxRows) return false
            for (rr in r until r + h) {
                for (cc in c until c + w) {
                    if (occ[rr][cc]) return false
                }
            }
            return true
        }

        fun mark(c: Int, r: Int, w: Int, h: Int) {
            for (rr in r until min(maxRows, r + h)) {
                for (cc in c until min(COLS, c + w)) {
                    occ[rr][cc] = true
                }
            }
        }

        // Clamp geometry first
        for (t in tiles) {
            t.colSpan = t.colSpan.coerceIn(1, COLS)
            t.rowSpan = t.rowSpan.coerceIn(1, 3)
            t.col = t.col.coerceIn(0, COLS - t.colSpan)
            t.row = max(0, t.row)
        }

        val ordered = ArrayList<ControlTileItem>(tiles.size)
        val priority = priorityId?.let { pid -> tiles.firstOrNull { it.id == pid } }
        if (priority != null) ordered.add(priority)
        tiles.filter { it !== priority }
            .sortedWith(compareBy<ControlTileItem>({ it.row }, { it.col }))
            .forEach { ordered.add(it) }

        for (t in ordered) {
            val w = t.colSpan
            val h = t.rowSpan
            var placed = false
            // Try desired cell first, or scan downward starting at desired row
            if (fits(t.col, t.row, w, h)) {
                mark(t.col, t.row, w, h)
                placed = true
            }
            if (!placed) {
                outer@ for (r in t.row until maxRows - h) {
                    // Prefer same col first on desired row, then left-to-right
                    val startCols = if (r == t.row) {
                        ((0..COLS - w).sortedBy { abs(it - t.col) })
                    } else (0..COLS - w).toList()
                    for (c in startCols) {
                        if (fits(c, r, w, h)) {
                            t.col = c
                            t.row = r
                            mark(c, r, w, h)
                            placed = true
                            break@outer
                        }
                    }
                }
            }
            if (!placed) {
                // Scan from row 0 fallback
                outer2@ for (r in 0 until maxRows - h) {
                    for (c in 0..COLS - w) {
                        if (fits(c, r, w, h)) {
                            t.col = c
                            t.row = r
                            mark(c, r, w, h)
                            break@outer2
                        }
                    }
                }
            }
        }

        tiles.sortWith(compareBy<ControlTileItem>({ it.row }, { it.col }))
        removeEmptyRows(tiles)
    }

    /**
     * Intelligent iOS 18 / 26 Edit-Mode drag solver:
     * 1) If dragging onto a tile that cleanly fits into the vacated anchor slot (e.g. same footprint),
     *    swaps them directly with zero disruption to surrounding tiles.
     * 2) Otherwise places `activeId` at (targetCol, targetRow), lets displaced tiles reclaim freed
     *    slots starting from `min(t.row, anchorRow)`, and compacts any completely empty rows.
     */
    fun moveTileAndReflow(
        tiles: MutableList<ControlTileItem>,
        activeId: String,
        targetCol: Int,
        targetRow: Int,
        anchorCol: Int,
        anchorRow: Int,
        anchorW: Int,
        anchorH: Int
    ) {
        val active = tiles.firstOrNull { it.id == activeId } ?: return
        active.colSpan = active.colSpan.coerceIn(1, COLS)
        active.rowSpan = active.rowSpan.coerceIn(1, 3)
        val aw = active.colSpan
        val ah = active.rowSpan
        val tCol = targetCol.coerceIn(0, COLS - aw)
        val tRow = max(0, targetRow)

        active.col = tCol
        active.row = tRow

        fun overlaps(aCol: Int, aRow: Int, aW: Int, aH: Int, b: ControlTileItem): Boolean {
            return aCol < b.col + b.colSpan &&
                aCol + aW > b.col &&
                aRow < b.row + b.rowSpan &&
                aRow + aH > b.row
        }

        val others = tiles.filter { it !== active }
        val colliding = others.filter { overlaps(tCol, tRow, aw, ah, it) }

        if (colliding.size == 1) {
            val other = colliding[0]
            val fitsInVacatedAnchor = other.colSpan <= anchorW &&
                other.rowSpan <= anchorH &&
                anchorCol + other.colSpan <= COLS &&
                others.none { it !== other && overlaps(anchorCol, anchorRow, other.colSpan, other.rowSpan, it) } &&
                !(tCol < anchorCol + other.colSpan && tCol + aw > anchorCol && tRow < anchorRow + other.rowSpan && tRow + ah > anchorRow)
            if (fitsInVacatedAnchor) {
                other.col = anchorCol.coerceIn(0, COLS - other.colSpan)
                other.row = max(0, anchorRow)
                tiles.sortWith(compareBy<ControlTileItem>({ it.row }, { it.col }))
                removeEmptyRows(tiles)
                return
            }
        }

        val maxRows = 80
        val occ = Array(maxRows) { BooleanArray(COLS) }

        fun fits(c: Int, r: Int, w: Int, h: Int): Boolean {
            if (c < 0 || r < 0 || c + w > COLS || r + h > maxRows) return false
            for (rr in r until r + h) {
                for (cc in c until c + w) {
                    if (occ[rr][cc]) return false
                }
            }
            return true
        }

        fun mark(c: Int, r: Int, w: Int, h: Int) {
            for (rr in r until min(maxRows, r + h)) {
                for (cc in c until min(COLS, c + w)) {
                    occ[rr][cc] = true
                }
            }
        }

        mark(active.col, active.row, aw, ah)

        // Keep non-colliding tiles anchored in place when possible
        val nonColliding = others.filter { it !in colliding }
            .sortedWith(compareBy<ControlTileItem>({ it.row }, { it.col }))
        val needPlace = ArrayList<ControlTileItem>()
        for (t in nonColliding) {
            t.colSpan = t.colSpan.coerceIn(1, COLS)
            t.rowSpan = t.rowSpan.coerceIn(1, 3)
            t.col = t.col.coerceIn(0, COLS - t.colSpan)
            t.row = max(0, t.row)
            if (fits(t.col, t.row, t.colSpan, t.rowSpan)) {
                mark(t.col, t.row, t.colSpan, t.rowSpan)
            } else {
                needPlace.add(t)
            }
        }
        needPlace.addAll(colliding.sortedWith(compareBy<ControlTileItem>({ it.row }, { it.col })))

        for (t in needPlace) {
            t.colSpan = t.colSpan.coerceIn(1, COLS)
            t.rowSpan = t.rowSpan.coerceIn(1, 3)
            val w = t.colSpan
            val h = t.rowSpan
            val minScanRow = max(0, min(t.row, anchorRow))
            var placed = false
            outer@ for (r in minScanRow until maxRows - h) {
                val cols = if (r == anchorRow) {
                    (0..COLS - w).sortedBy { abs(it - anchorCol) }
                } else if (r == t.row) {
                    (0..COLS - w).sortedBy { abs(it - t.col) }
                } else {
                    (0..COLS - w).toList()
                }
                for (c in cols) {
                    if (fits(c, r, w, h)) {
                        t.col = c
                        t.row = r
                        mark(c, r, w, h)
                        placed = true
                        break@outer
                    }
                }
            }
            if (!placed) {
                outer2@ for (r in 0 until maxRows - h) {
                    for (c in 0..COLS - w) {
                        if (fits(c, r, w, h)) {
                            t.col = c
                            t.row = r
                            mark(c, r, w, h)
                            break@outer2
                        }
                    }
                }
            }
        }

        tiles.sortWith(compareBy<ControlTileItem>({ it.row }, { it.col }))
        removeEmptyRows(tiles)
    }

    private fun removeEmptyRows(tiles: MutableList<ControlTileItem>) {
        if (tiles.isEmpty()) return
        var row = 0
        while (true) {
            val maxEnd = tiles.maxOfOrNull { it.row + it.rowSpan } ?: break
            if (row >= maxEnd) break
            val anyOccupies = tiles.any { it.row <= row && row < it.row + it.rowSpan }
            if (!anyOccupies) {
                for (t in tiles) {
                    if (t.row > row) t.row -= 1
                }
            } else {
                row += 1
            }
        }
    }

    fun compactGrid(tiles: MutableList<ControlTileItem>) {
        if (tiles.isEmpty()) return
        val maxRows = 80
        val occ = Array(maxRows) { BooleanArray(COLS) }

        fun fits(c: Int, r: Int, w: Int, h: Int): Boolean {
            if (c < 0 || r < 0 || c + w > COLS || r + h > maxRows) return false
            for (rr in r until r + h) {
                for (cc in c until c + w) {
                    if (occ[rr][cc]) return false
                }
            }
            return true
        }

        fun mark(c: Int, r: Int, w: Int, h: Int) {
            for (rr in r until min(maxRows, r + h)) {
                for (cc in c until min(COLS, c + w)) {
                    occ[rr][cc] = true
                }
            }
        }

        val sorted = tiles.sortedWith(compareBy<ControlTileItem>({ it.row }, { it.col }))
        for (t in sorted) {
            t.colSpan = t.colSpan.coerceIn(1, COLS)
            t.rowSpan = t.rowSpan.coerceIn(1, 3)
            val w = t.colSpan
            val h = t.rowSpan
            outer@ for (r in 0 until maxRows - h) {
                for (c in 0..COLS - w) {
                    if (fits(c, r, w, h)) {
                        t.col = c
                        t.row = r
                        mark(c, r, w, h)
                        break@outer
                    }
                }
            }
        }
        tiles.sortWith(compareBy<ControlTileItem>({ it.row }, { it.col }))
    }

    fun nextFreePosition(tiles: List<ControlTileItem>, colSpan: Int, rowSpan: Int): Pair<Int, Int> {
        val w = colSpan.coerceIn(1, COLS)
        val h = rowSpan.coerceIn(1, 3)
        val maxRows = 80
        val occ = Array(maxRows) { BooleanArray(COLS) }
        for (t in tiles) {
            for (rr in t.row until min(maxRows, t.row + t.rowSpan)) {
                for (cc in t.col until min(COLS, t.col + t.colSpan)) {
                    occ[rr][cc] = true
                }
            }
        }
        for (r in 0 until maxRows - h) {
            for (c in 0..COLS - w) {
                var free = true
                for (rr in r until r + h) {
                    for (cc in c until c + w) {
                        if (occ[rr][cc]) {
                            free = false
                            break
                        }
                    }
                    if (!free) break
                }
                if (free) return c to r
            }
        }
        return 0 to ((tiles.maxOfOrNull { it.row + it.rowSpan } ?: 0))
    }

    fun totalRows(tiles: List<ControlTileItem>): Int {
        return max(1, tiles.maxOfOrNull { it.row + it.rowSpan } ?: 1)
    }
}

data class ControlCenterPalette(
    val isLightWall: Boolean,
    val scrimColor: Int,
    val tileGlassBg: Int,
    val groupGlassBg: Int,
    val modalGlassBg: Int,
    val activeGlassBg: Int,
    val sliderTrackBg: Int,
    val sliderFillBg: Int,
    val heroAccent: Int,
    val secondaryAccent: Int,
    val inkPrimary: Int,
    val inkSecondary: Int,
    val activeInk: Int,
    val blueAccent: Int,
    val greenAccent: Int,
    val orangeAccent: Int,
    val redAccent: Int,
    val purpleAccent: Int,
    val cyanAccent: Int
)

object ControlCenterTheme {
    fun fromBitmap(bmp: Bitmap?): ControlCenterPalette {
        if (bmp == null) {
            return buildPalette(
                heroHue = 214f,
                heroSat = 0.25f,
                heroLit = 0.25f,
                secHue = 198f,
                meanLum = 0.25f,
                hasColor = true
            )
        }
        val w = 32
        val h = 56
        val safeBmp = if (bmp.config == Bitmap.Config.HARDWARE) {
            bmp.copy(Bitmap.Config.ARGB_8888, false) ?: bmp
        } else bmp
        val tiny = try {
            Bitmap.createScaledBitmap(safeBmp, w, h, true)
        } catch (_: Throwable) {
            safeBmp
        }
        val tw = max(1, tiny.width)
        val th = max(1, tiny.height)
        val px = IntArray(tw * th)
        tiny.getPixels(px, 0, tw, 0, 0, tw, th)
        if (tiny !== safeBmp) tiny.recycle()
        if (safeBmp !== bmp) safeBmp.recycle()

        val bins = 24
        val binW = FloatArray(bins)
        val binCos = FloatArray(bins)
        val binSin = FloatArray(bins)
        val binSat = FloatArray(bins)
        val binLit = FloatArray(bins)
        var lumSum = 0f
        var totalHueW = 0f

        for (c in px) {
            val r = Color.red(c) / 255f
            val g = Color.green(c) / 255f
            val b = Color.blue(c) / 255f
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            lumSum += lum
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val chroma = maxC - minC
            if (chroma > 0.045f) {
                val lit = (maxC + minC) * 0.5f
                val sat = chroma / max(0.001f, 1f - abs(2f * lit - 1f))
                var hue = when (maxC) {
                    r -> (g - b) / chroma + (if (g < b) 6f else 0f)
                    g -> (b - r) / chroma + 2f
                    else -> (r - g) / chroma + 4f
                } * 60f
                if (hue < 0f) hue += 360f
                if (hue >= 360f) hue -= 360f
                val hw = chroma * chroma * (0.4f + 0.6f * sat)
                val bin = (hue / 15f).toInt().coerceIn(0, bins - 1)
                val rad = hue * (PI.toFloat() / 180f)
                binW[bin] += hw
                binCos[bin] += cos(rad) * hw
                binSin[bin] += sin(rad) * hw
                binSat[bin] += sat * hw
                binLit[bin] += lit * hw
                totalHueW += hw
            }
        }

        val meanLum = lumSum / max(1, px.size)
        var bestBin = 0
        for (i in 1 until bins) {
            if (binW[i] > binW[bestBin]) bestBin = i
        }
        val hasColor = totalHueW > 0.16f && binW[bestBin] > 0.004f
        var heroHue = bestBin * 15f + 7.5f
        var heroSat = 0.15f
        var heroLit = meanLum
        if (hasColor && binW[bestBin] > 0.0001f) {
            var ang = atan2(binSin[bestBin], binCos[bestBin]) * (180f / PI.toFloat())
            if (ang < 0f) ang += 360f
            heroHue = ang
            heroSat = (binSat[bestBin] / binW[bestBin]).coerceIn(0f, 1f)
            heroLit = (binLit[bestBin] / binW[bestBin]).coerceIn(0f, 1f)
        }

        var secHue = (heroHue + 38f) % 360f
        var secW = 0f
        if (hasColor) {
            for (i in 0 until bins) {
                val cand = i * 15f + 7.5f
                var diff = abs(cand - heroHue)
                if (diff > 180f) diff = 360f - diff
                if (diff >= 42f && binW[i] > secW) {
                    secW = binW[i]
                    secHue = cand
                }
            }
        }
        return buildPalette(heroHue, heroSat, heroLit, secHue, meanLum, hasColor)
    }

    private fun buildPalette(
        heroHue: Float,
        heroSat: Float,
        heroLit: Float,
        secHue: Float,
        meanLum: Float,
        hasColor: Boolean
    ): ControlCenterPalette {
        val isLight = meanLum > 0.58f
        val satPct = if (hasColor) (heroSat * 56f + 12f).coerceIn(14f, 68f) else 6f

        // Rich wallpaper-infused scrim & airy luminous Liquid Glass tints (matching Notifications & Music Player clarity)
        val scrimRgb = if (hasColor) {
            AppConstants.hslToRgbInt(heroHue, (satPct * 0.72f).coerceIn(8f, 52f), if (isLight) 16f else 11f)
        } else {
            Color.rgb(18, 20, 26)
        }
        val scrimA = if (isLight) 112 else 92
        val scrimColor = Color.argb(scrimA, Color.red(scrimRgb), Color.green(scrimRgb), Color.blue(scrimRgb))

        val tileRgb = if (isLight) {
            if (hasColor) AppConstants.hslToRgbInt(heroHue, (satPct * 0.42f).coerceIn(6f, 34f), 28f)
            else Color.rgb(52, 56, 66)
        } else {
            if (hasColor) AppConstants.hslToRgbInt(heroHue, (satPct * 0.36f).coerceIn(4f, 30f), 86f)
            else Color.rgb(245, 248, 255)
        }
        val tileGlassBg = Color.argb(if (isLight) 42 else 22, Color.red(tileRgb), Color.green(tileRgb), Color.blue(tileRgb))

        val grpRgb = if (isLight) {
            if (hasColor) AppConstants.hslToRgbInt(heroHue, (satPct * 0.46f).coerceIn(6f, 36f), 24f)
            else Color.rgb(46, 50, 60)
        } else {
            if (hasColor) AppConstants.hslToRgbInt(heroHue, (satPct * 0.38f).coerceIn(4f, 32f), 82f)
            else Color.rgb(240, 244, 252)
        }
        val groupGlassBg = Color.argb(if (isLight) 48 else 26, Color.red(grpRgb), Color.green(grpRgb), Color.blue(grpRgb))

        val modalRgb = if (isLight) {
            if (hasColor) AppConstants.hslToRgbInt(heroHue, (satPct * 0.50f).coerceIn(6f, 38f), 20f)
            else Color.rgb(34, 38, 48)
        } else {
            if (hasColor) AppConstants.hslToRgbInt(heroHue, (satPct * 0.44f).coerceIn(6f, 36f), 26f)
            else Color.rgb(44, 48, 58)
        }
        val modalGlassBg = Color.argb(if (isLight) 62 else 46, Color.red(modalRgb), Color.green(modalRgb), Color.blue(modalRgb))

        val heroAccent = if (hasColor) {
            AppConstants.hslToRgbInt(heroHue, (heroSat * 88f + 18f).coerceIn(48f, 94f), 60f)
        } else {
            0xFF38BDF8.toInt()
        }
        val secondaryAccent = if (hasColor) {
            AppConstants.hslToRgbInt(secHue, (heroSat * 80f + 18f).coerceIn(44f, 92f), 64f)
        } else {
            0xFFA78BFA.toInt()
        }

        return ControlCenterPalette(
            isLightWall = isLight,
            scrimColor = scrimColor,
            tileGlassBg = tileGlassBg,
            groupGlassBg = groupGlassBg,
            modalGlassBg = modalGlassBg,
            activeGlassBg = Color.argb(226, 246, 249, 255),
            sliderTrackBg = Color.argb(34, 255, 255, 255),
            sliderFillBg = Color.argb(224, 246, 249, 255),
            heroAccent = heroAccent,
            secondaryAccent = secondaryAccent,
            inkPrimary = Color.WHITE,
            inkSecondary = Color.argb(188, 255, 255, 255),
            activeInk = Color.rgb(18, 22, 30),
            blueAccent = 0xFF0A84FF.toInt(),
            greenAccent = 0xFF30D158.toInt(),
            orangeAccent = 0xFFFF9F0A.toInt(),
            redAccent = 0xFFFF453A.toInt(),
            purpleAccent = 0xFFBF5AF2.toInt(),
            cyanAccent = 0xFF38BDF8.toInt()
        )
    }
}
