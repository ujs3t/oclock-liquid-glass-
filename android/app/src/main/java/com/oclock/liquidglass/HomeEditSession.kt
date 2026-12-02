package com.oclock.liquidglass

import kotlin.math.abs
import kotlin.math.roundToInt

/** Immutable DOWN baseline; previews never integrate rounded geometry back into finger deltas. */
internal class HomeEditSession(layout: LauncherLayout, val id: String) {
    val baseline = layout.items.map { it.copy() }
    val anchor = baseline.first { it.id == id }
    private var lastX = anchor.spanX
    private var lastY = anchor.spanY
    fun preview(dx: Float, dy: Float, cellWidth: Float, cellHeight: Float): List<HomeItem>? {
        fun snap(raw: Float, previous: Int, max: Int): Int =
            if (abs(raw-previous)<.62f) previous else raw.roundToInt().coerceIn(1,max)
        val sx = snap(anchor.spanX+dx/cellWidth.coerceAtLeast(1f), lastX, 4-anchor.cell%4)
        val sy = snap(anchor.spanY+dy/cellHeight.coerceAtLeast(1f), lastY, 6-anchor.cell/4)
        if (sx==lastX && sy==lastY) return null
        val result = reflow(baseline,id,anchor.page,anchor.cell,sx,sy) ?: return null
        lastX=sx; lastY=sy
        return result
    }
    companion object {
        /** Keep unaffected neighbors in place first, rehome displaced items without deletion/overlap. */
        fun reflow(baseline: List<HomeItem>, id: String, page: Int, cell: Int, sx: Int, sy: Int): List<HomeItem>? {
            val active=baseline.find { it.id==id }?.copy(page=page,cell=cell,spanX=sx,spanY=sy) ?: return null
            val out=LauncherLayout()
            if(!out.fits(active,page,cell)) return null
            out.items.add(active)
            val displaced=mutableListOf<HomeItem>()
            for(source in baseline) if(source.id!=id) {
                val item=source.copy()
                if(out.fits(item,item.page,item.cell)) out.items.add(item) else displaced.add(item)
            }
            for(item in displaced) if(!out.add(item,page.coerceAtLeast(0))) return null
            return out.items.toList()
        }
    }
}
