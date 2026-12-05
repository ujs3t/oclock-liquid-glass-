package com.oclock.liquidglass

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Immutable DOWN baseline; previews never integrate rounded geometry back into finger deltas. */
internal class HomeEditSession(layout: LauncherLayout, val id: String) {
    val baseline = layout.items.map { it.copy() }
    val anchor = baseline.first { it.id == id }
    private var lastCell = anchor.cell
    private var lastX = anchor.spanX
    private var lastY = anchor.spanY
    private var failed: Pair<Int, Int>? = null
    /** True when the last preview asked to grow where no valid fit exists. */
    var blocked = false
        private set
    /** Direction of the refused growth so the frame recoils along the user's pull. */
    var blockedDirX = 0
        private set
    var blockedDirY = 0
        private set
    /** Increments on each distinct refused grid step so holding at a wall does not buzz. */
    var blockedSeq = 0
        private set

    private data class Candidate(val cell: Int, val sx: Int, val sy: Int)

    private fun markBlocked(dirX: Int, dirY: Int, key: Pair<Int, Int>) {
        if (!blocked || failed != key) blockedSeq++
        blocked = true
        blockedDirX = dirX
        blockedDirY = dirY
        failed = key
    }

    private fun clearBlocked() {
        blocked = false
        blockedDirX = 0
        blockedDirY = 0
    }

    fun preview(dx: Float, dy: Float, cellWidth: Float, cellHeight: Float): List<HomeItem>? {
        val cw = cellWidth.coerceAtLeast(1f)
        val ch = cellHeight.coerceAtLeast(1f)
        val anchorCol = anchor.cell % 4
        val anchorRow = anchor.cell / 4
        val maxX = 4 - anchorCol
        val maxY = 6 - anchorRow
        val rawX = anchor.spanX + dx / cw
        val rawY = anchor.spanY + dy / ch
        // Reserve every touched grid cell BEFORE painting continuous growth into it.
        fun reserve(raw: Float, previous: Int, max: Int): Int {
            val next = ceil(raw - .015f).toInt().coerceIn(1, max)
            return if (next < previous && raw > previous - 1 - .10f) previous else next
        }
        val sx = reserve(anchor.spanX + dx / cw, lastX, maxX)
        val sy = reserve(anchor.spanY + dy / ch, lastY, maxY)

        // Pushing past the right/bottom grid border: try shifting left/up into free
        // cells first (e.g. a top-right widget expanding toward open space on the left),
        // and only flag a hard edge refusal when nothing larger fits anywhere.
        val wantBeyondX = rawX > maxX + 0.32f
        val wantBeyondY = rawY > maxY + 0.32f
        if (sx == lastX && sy == lastY && (wantBeyondX || wantBeyondY)) {
            val wantW = ceil(rawX - .015f).toInt().coerceIn(1, 4)
            val wantH = ceil(rawY - .015f).toInt().coerceIn(1, 6)
            val key = wantW to wantH
            if (failed == key) return null
            if (wantW > lastX || wantH > lastY) {
                findShiftedGrowth(anchorCol, anchorRow, wantW, wantH)?.let { (cand, layout) ->
                    failed = key
                    clearBlocked()
                    lastCell = cand.cell; lastX = cand.sx; lastY = cand.sy
                    return layout
                }
            }
            markBlocked(if (wantBeyondX) 1 else 0, if (wantBeyondY) 1 else 0, key)
            return null
        }

        if (sx == lastX && sy == lastY && lastCell == anchor.cell) {
            clearBlocked()
            failed = null
            return null
        }
        if (failed == (sx to sy)) return null

        reflow(baseline, id, anchor.page, anchor.cell, sx, sy)?.let {
            failed = null
            clearBlocked()
            lastCell = anchor.cell; lastX = sx; lastY = sy
            return it
        }

        // The exact rectangle did not fit. Search nearby valid rectangles so the
        // finger does not need pixel-exact placement over the empty lane:
        //  1) Non-shrinking growth steps (largest fitting area first).
        //  2) Shape pivots into an adjacent free lane (e.g. turning a wide 4x2 top
        //     widget into a tall 2x4 widget beside a column of apps on the right).
        //  3) Shifted-anchor growth when space sits immediately to the left or above.
        val wantsGrowth = sx > lastX || sy > lastY || wantBeyondX || wantBeyondY
        if (wantsGrowth) {
            findSmartFallback(anchorCol, anchorRow, maxX, maxY, sx, sy, rawX, rawY)?.let { (cand, layout) ->
                // Remember the rejected exact request so steady/1px finger jitter
                // does not oscillate between two fallbacks or falsely flag blocked.
                failed = sx to sy
                clearBlocked()
                lastCell = cand.cell; lastX = cand.sx; lastY = cand.sy
                return layout
            }
            markBlocked(
                if (sx > lastX || wantBeyondX) 1 else 0,
                if (sy > lastY || wantBeyondY) 1 else 0,
                sx to sy
            )
            return null
        }
        failed = sx to sy
        return null
    }

    private fun findSmartFallback(
        anchorCol: Int, anchorRow: Int, maxX: Int, maxY: Int,
        sx: Int, sy: Int, rawX: Float, rawY: Float
    ): Pair<Candidate, List<HomeItem>>? {
        val currentArea = lastX * lastY
        // Tier 1: grow without shrinking either axis, largest fitting rectangle first.
        val tier1 = mutableListOf<Candidate>()
        for (cx in lastX..maxX) for (cy in lastY..maxY) {
            if (cx == lastX && cy == lastY) continue
            if (cx == sx && cy == sy) continue
            if (cx > sx && cy > sy) continue
            tier1.add(Candidate(anchor.cell, cx, cy))
        }
        tier1.sortWith(
            compareByDescending<Candidate> { it.sx * it.sy }
                .thenBy { abs(it.sx - rawX) + abs(it.sy - rawY) }
                .thenBy { abs(it.sx - sx) + abs(it.sy - sy) }
        )
        for (c in tier1) {
            reflow(baseline, id, anchor.page, c.cell, c.sx, c.sy)?.let { return c to it }
        }

        // Tier 2: pivot into an open lane beside apps (e.g. wide top 4x2 -> tall 2x4).
        // Area-increasing pivots always help; same/smaller-area pivots run only when
        // the drag expresses clear single-axis intent so a diagonal enlarge attempt on
        // a completely packed 2x2 page still refuses and bounces instead of turning skinny.
        val growY = sy > lastY
        val growX = sx > lastX
        val intentPivotY = growY && rawX <= lastX + 0.45f && rawY > lastY + 0.35f
        val intentPivotX = growX && rawY <= lastY + 0.45f && rawX > lastX + 0.35f
        val pullingLeft = rawX < lastX - 0.35f
        val pullingUp = rawY < lastY - 0.35f
        val minPivotW = if (lastX >= 2 && !pullingLeft) 2 else 1
        val minPivotH = if (lastY >= 2 && !pullingUp) 2 else 1

        val tier2 = mutableListOf<Candidate>()
        val seen = HashSet<Pair<Int, Int>>()
        if (growY) {
            for (cy in sy downTo (lastY + 1)) {
                for (cx in sx downTo 1) {
                    if (cx >= lastX) continue
                    val area = cx * cy
                    val allowed = area > currentArea || (intentPivotY && cx >= minPivotW)
                    if (allowed && seen.add(cx to cy)) tier2.add(Candidate(anchor.cell, cx, cy))
                }
            }
        }
        if (growX) {
            for (cx in sx downTo (lastX + 1)) {
                for (cy in sy downTo 1) {
                    if (cy >= lastY) continue
                    val area = cx * cy
                    val allowed = area > currentArea || (intentPivotX && cy >= minPivotH)
                    if (allowed && seen.add(cx to cy)) tier2.add(Candidate(anchor.cell, cx, cy))
                }
            }
        }
        tier2.sortWith(
            compareByDescending<Candidate> { it.sx * it.sy }
                .thenBy {
                    when {
                        growY && !growX -> abs(it.sy - sy) * 2 + abs(it.sx - sx)
                        growX && !growY -> abs(it.sx - sx) * 2 + abs(it.sy - sy)
                        else -> abs(it.sx - sx) + abs(it.sy - sy)
                    }
                }
                .thenBy { abs(it.sx - rawX) + abs(it.sy - rawY) }
        )
        for (c in tier2) {
            reflow(baseline, id, anchor.page, c.cell, c.sx, c.sy)?.let { return c to it }
        }

        // Tier 3: widget anchored away from (0,0) — shift into immediately adjacent free cells.
        return findShiftedGrowth(anchorCol, anchorRow, sx, sy)
    }

    private fun findShiftedGrowth(
        anchorCol: Int, anchorRow: Int, targetW: Int, targetH: Int
    ): Pair<Candidate, List<HomeItem>>? {
        if (anchorCol == 0 && anchorRow == 0) return null
        val currentArea = lastX * lastY
        val shifted = mutableListOf<Candidate>()
        for (col in anchorCol downTo 0) {
            for (row in anchorRow downTo 0) {
                if (col == anchorCol && row == anchorRow) continue
                val cx = targetW.coerceAtMost(4 - col)
                val cy = targetH.coerceAtMost(6 - row)
                if (cx * cy <= currentArea) continue
                shifted.add(Candidate(row * 4 + col, cx, cy))
            }
        }
        shifted.sortWith(
            compareByDescending<Candidate> { it.sx * it.sy }
                .thenBy { abs(it.cell % 4 - anchorCol) + abs(it.cell / 4 - anchorRow) }
        )
        for (c in shifted) {
            reflow(baseline, id, anchor.page, c.cell, c.sx, c.sy)?.let { return c to it }
        }
        return null
    }

    fun settled(dx: Float, dy: Float, cw: Float, ch: Float): List<HomeItem>? {
        val sx = (anchor.spanX + dx / cw.coerceAtLeast(1f)).roundToInt().coerceIn(1, 4 - anchor.cell % 4)
        val sy = (anchor.spanY + dy / ch.coerceAtLeast(1f)).roundToInt().coerceIn(1, 6 - anchor.cell / 4)
        if (lastCell == anchor.cell) {
            reflow(baseline, id, anchor.page, anchor.cell, sx, sy)?.let { return it }
        }
        // Preserve the valid smart-fit rectangle already shown under the finger when
        // the rounded raw rectangle does not fit.
        return reflow(baseline, id, anchor.page, lastCell, lastX, lastY)
            ?: reflow(baseline, id, anchor.page, anchor.cell, sx, sy)
    }

    companion object {
        /** Keep unaffected neighbors in place first, rehome displaced items without deletion/overlap. */
        fun reflow(baseline: List<HomeItem>, id: String, page: Int, cell: Int, sx: Int, sy: Int): List<HomeItem>? {
            val active = baseline.find { it.id == id }?.copy(page = page, cell = cell, spanX = sx, spanY = sy) ?: return null
            val out = LauncherLayout()
            if (!out.fits(active, page, cell)) return null
            out.items.add(active)
            val neighbors = baseline.filter { it.id != id && it.page == page }.map { it.copy() }
            if (page >= 0 && neighbors.sumOf { it.spanX * it.spanY } + sx * sy > 24) return null
            out.items.addAll(baseline.filter { it.id != id && it.page != page }.map { it.copy() })
            val displaced = mutableListOf<HomeItem>()
            for (item in neighbors) {
                if (out.fits(item, page, item.cell)) out.items.add(item) else displaced.add(item)
            }
            // Same-page placement only: resizing never silently spills widgets onto another page.
            var budget = 1500
            fun place(items: List<HomeItem>, index: Int): Boolean {
                if (index == items.size) return true
                if (--budget < 0) return false
                val item = items[index]
                val cells = (0 until 24).sortedBy { abs(it % 4 - item.cell % 4) + abs(it / 4 - item.cell / 4) }
                for (candidate in cells) if (out.fits(item, page, candidate)) {
                    val copy = item.copy(page = page, cell = candidate); out.items.add(copy)
                    if (place(items, index + 1)) return true
                    out.items.remove(copy)
                }
                return false
            }
            val ordered = displaced.sortedByDescending { it.spanX * it.spanY }
            if (!place(ordered, 0)) {
                // Fragmented pages may need to move a larger neighbor before smaller icons.
                out.items.removeAll { it.page == page && it.id != id }; budget = 1500
                if (!place(neighbors.sortedByDescending { it.spanX * it.spanY }, 0)) return null
            }
            return out.items.toList()
        }
    }
}
