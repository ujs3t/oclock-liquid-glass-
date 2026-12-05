package com.oclock.liquidglass

/** Stable logical grid; coordinates do not depend on physical screen pixels. */
internal data class HomeItem(
    val id: String,
    val kind: String,
    val target: String = "",
    var page: Int = 0,
    var cell: Int = 0,
    var spanX: Int = 1,
    var spanY: Int = 1,
    var widgetId: Int = -1,
    val customTitle: String = "",
    val titleColor: Int = 0
) {
    val inDock get() = page == -1
}

internal class LauncherLayout(val items: MutableList<HomeItem> = mutableListOf()) {
    companion object { const val COLUMNS = 4; const val ROWS = 6; const val MAX_PAGES = 32 }
    val pageCount get() = (items.filter { !it.inDock }.maxOfOrNull { it.page }?.plus(1) ?: 1).coerceIn(1, MAX_PAGES)
    fun fits(item: HomeItem, page: Int, cell: Int, ignoreId: String = item.id): Boolean {
        if (page == -1) return item.kind in listOf("app", "folder") && cell in 0..3 && items.none { it.id != ignoreId && it.page == -1 && it.cell == cell }
        if (page !in 0 until MAX_PAGES || cell !in 0 until COLUMNS * ROWS || item.spanX !in 1..4 || item.spanY !in 1..6) return false
        val x = cell % COLUMNS; val y = cell / COLUMNS
        if (x + item.spanX > COLUMNS || y + item.spanY > ROWS) return false
        return items.none { other ->
            other.id != ignoreId && other.page == page &&
                x < other.cell % COLUMNS + other.spanX && x + item.spanX > other.cell % COLUMNS &&
                y < other.cell / COLUMNS + other.spanY && y + item.spanY > other.cell / COLUMNS
        }
    }
    fun add(item: HomeItem, preferredPage: Int = 0): Boolean {
        if (items.any { it.id == item.id }) return false
        val pages = (preferredPage.coerceIn(0, MAX_PAGES - 1) until MAX_PAGES) + (0 until preferredPage.coerceIn(0, MAX_PAGES - 1))
        for (page in pages) for (cell in 0 until COLUMNS * ROWS) if (fits(item, page, cell)) {
            item.page = page; item.cell = cell; items.add(item); return true
        }
        return false
    }
    fun move(id: String, page: Int, cell: Int): Boolean {
        val item = items.find { it.id == id } ?: return false
        if (fits(item, page, cell)) { item.page = page; item.cell = cell; return true }
        // One-cell icons swap atomically, including dock <-> page. Widgets are never overwritten.
        val other = items.find { it.id != id && it.page == page && it.cell == cell } ?: return false
        if (item.kind !in listOf("app", "folder") || other.kind !in listOf("app", "folder")) return false
        val fromPage = item.page; val fromCell = item.cell
        items.remove(other)
        val valid = fits(item, page, cell) && fits(other, fromPage, fromCell, ignoreId = id)
        if (valid) { item.page = page; item.cell = cell; other.page = fromPage; other.cell = fromCell }
        items.add(other)
        return valid
    }
    fun resize(id: String, sx: Int, sy: Int): Boolean {
        val item = items.find { it.id == id && it.kind !in listOf("app", "folder") } ?: return false
        val candidate = item.copy(spanX = sx, spanY = sy)
        if (!fits(candidate, item.page, item.cell)) return false
        item.spanX = sx; item.spanY = sy; return true
    }
    fun group(firstId: String, secondId: String, folderId: String): Boolean {
        val first = items.find { it.id == firstId && it.kind == "app" } ?: return false
        val second = items.find { it.id == secondId && it.kind == "app" && it.id != firstId } ?: return false
        if (items.any { it.id == folderId }) return false
        val folder = HomeItem(folderId, "folder", first.target + "\n" + second.target, first.page, first.cell)
        items.remove(first); items.remove(second); items.add(folder)
        return true
    }
    /** Atomic multi-select folder creation/editing; existing shortcuts are consumed only on success. */
    fun folder(keys:List<String>,folderId:String,page:Int):Boolean {
        val members=keys.filter { it.isNotBlank() }.distinct()
        if(members.size<2) return false
        val existing=items.find { it.id==folderId }
        if(existing!=null && existing.kind!="folder") return false
        val selected=items.filter { it.kind=="app" && it.target in members }
        // Prefer the page the user is looking at. Existing shortcuts can be on any
        // page; anchoring a brand-new folder to an off-screen app made creation look
        // like it had failed.
        val anchor=selected.firstOrNull { it.page==page }
        val candidate=existing?.copy(target=members.joinToString("\n")) ?: HomeItem(
            folderId,"folder",members.joinToString("\n"),
            anchor?.page ?: page.coerceIn(0,MAX_PAGES-1),anchor?.cell ?: 0)
        val transaction=LauncherLayout(items.filter { it.id!=folderId && it !in selected }.map { it.copy() }.toMutableList())
        if(transaction.fits(candidate,candidate.page,candidate.cell)) transaction.items.add(candidate)
        else if(!transaction.add(candidate,page)) return false
        items.clear(); items.addAll(transaction.items); return true
    }
    fun normalize() {
        val original = items.map { it.copy() }; items.clear()
        for (item in original.distinctBy { it.id }) {
            item.spanX = if (item.kind in listOf("app", "folder")) 1 else item.spanX.coerceIn(1, 4)
            item.spanY = if (item.kind in listOf("app", "folder")) 1 else item.spanY.coerceIn(1, 6)
            if (fits(item, item.page, item.cell)) items.add(item) else add(item)
        }
    }
}
