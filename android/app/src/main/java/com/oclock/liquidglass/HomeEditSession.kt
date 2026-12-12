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
        private val CELL_ORDER_BY_ORIGIN: Array<IntArray> = Array(24) { origin ->
            val oc = origin % 4
            val or = origin / 4
            (0 until 24).sortedBy { abs(it % 4 - oc) + abs(it / 4 - or) }.toIntArray()
        }

        private fun spanMask(cell: Int, sx: Int, sy: Int): Int {
            if (cell !in 0..23 || sx !in 1..4 || sy !in 1..6) return 0
            val col = cell % 4
            val row = cell / 4
            if (col + sx > 4 || row + sy > 6) return 0
            val rowBits = ((1 shl sx) - 1) shl col
            var mask = 0
            var shift = row * 4
            for (r in 0 until sy) {
                mask = mask or (rowBits shl shift)
                shift += 4
            }
            return mask
        }

        /** Keep unaffected neighbors in place first, rehome displaced items without deletion/overlap. */
        fun reflow(baseline: List<HomeItem>, id: String, page: Int, cell: Int, sx: Int, sy: Int): List<HomeItem>? {
            val activeSrc = baseline.firstOrNull { it.id == id } ?: return null
            if (page == -1) {
                if (activeSrc.kind !in listOf("app", "folder") || cell !in 0..3 || sx != 1 || sy != 1) return null
                val dockOcc = BooleanArray(4)
                dockOcc[cell] = true
                val out = ArrayList<HomeItem>(baseline.size)
                out.add(activeSrc.copy(page = -1, cell = cell, spanX = 1, spanY = 1))
                val displaced = ArrayList<HomeItem>(4)
                for (i in 0 until baseline.size) {
                    val it = baseline[i]
                    if (it.id == id) continue
                    if (it.page != -1) out.add(it.copy())
                    else if (it.cell in 0..3 && !dockOcc[it.cell]) { dockOcc[it.cell] = true; out.add(it.copy()) }
                    else displaced.add(it)
                }
                for (it in displaced) {
                    val free = (0..3).firstOrNull { !dockOcc[it] } ?: return null
                    dockOcc[free] = true
                    out.add(it.copy(page = -1, cell = free))
                }
                return out
            }
            if (page !in 0 until LauncherLayout.MAX_PAGES) return null
            val activeMask = spanMask(cell, sx, sy)
            if (activeMask == 0) return null

            // Single-page 24-bit occupancy bitmask solver: avoids copying off-page items or
            // allocating sorted cell lists during backtracking across smart-fallback candidates.
            val neighbors = ArrayList<HomeItem>(24)
            var totalArea = sx * sy
            for (i in 0 until baseline.size) {
                val it = baseline[i]
                if (it.id != id && it.page == page) {
                    neighbors.add(it)
                    totalArea += it.spanX * it.spanY
                    if (totalArea > 24) return null
                }
            }
            var occ = activeMask
            val fixed = ArrayList<HomeItem>(neighbors.size)
            val displaced = ArrayList<HomeItem>(neighbors.size)
            for (i in 0 until neighbors.size) {
                val it = neighbors[i]
                val m = spanMask(it.cell, it.spanX, it.spanY)
                if (m != 0 && (occ and m) == 0) {
                    occ = occ or m
                    fixed.add(it)
                } else {
                    displaced.add(it)
                }
            }

            fun solve(items: List<HomeItem>, startOcc: Int): IntArray? {
                val n = items.size
                if (n == 0) return IntArray(0)
                val placedCells = IntArray(n)
                val spansX = IntArray(n) { items[it].spanX }
                val spansY = IntArray(n) { items[it].spanY }
                val orders = Array(n) { idx ->
                    CELL_ORDER_BY_ORIGIN[items[idx].cell.coerceIn(0, 23)]
                }
                var budget = 1500
                fun place(index: Int, curOcc: Int): Boolean {
                    if (index == n) return true
                    if (--budget < 0) return false
                    val isx = spansX[index]
                    val isy = spansY[index]
                    val order = orders[index]
                    for (k in 0 until 24) {
                        val cand = order[k]
                        val m = spanMask(cand, isx, isy)
                        if (m != 0 && (curOcc and m) == 0) {
                            placedCells[index] = cand
                            if (place(index + 1, curOcc or m)) return true
                        }
                    }
                    return false
                }
                return if (place(0, startOcc)) placedCells else null
            }

            // Same-page placement only: resizing never silently spills widgets onto another page.
            val orderedDisplaced = if (displaced.size > 1) displaced.sortedByDescending { it.spanX * it.spanY } else displaced
            val displacedCells = solve(orderedDisplaced, occ)
            val resultFixed: List<HomeItem>
            val resultMoved: List<HomeItem>
            val resultMovedCells: IntArray
            if (displacedCells != null) {
                resultFixed = fixed
                resultMoved = orderedDisplaced
                resultMovedCells = displacedCells
            } else {
                // Fragmented pages may need to move a larger neighbor before smaller icons.
                val allOrdered = neighbors.sortedByDescending { it.spanX * it.spanY }
                val allCells = solve(allOrdered, activeMask) ?: return null
                resultFixed = emptyList()
                resultMoved = allOrdered
                resultMovedCells = allCells
            }

            val out = ArrayList<HomeItem>(baseline.size)
            out.add(activeSrc.copy(page = page, cell = cell, spanX = sx, spanY = sy))
            for (i in 0 until baseline.size) {
                val it = baseline[i]
                if (it.id != id && it.page != page) out.add(it.copy())
            }
            for (i in 0 until resultFixed.size) out.add(resultFixed[i].copy())
            for (i in 0 until resultMoved.size) {
                out.add(resultMoved[i].copy(page = page, cell = resultMovedCells[i]))
            }
            return out
        }
    }
}
