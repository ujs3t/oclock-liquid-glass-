package com.oclock.liquidglass

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.ceil

/** Immutable DOWN baseline; previews never integrate rounded geometry back into finger deltas. */
internal class HomeEditSession(layout: LauncherLayout, val id: String) {
    val baseline = layout.items.map { it.copy() }
    val anchor = baseline.first { it.id == id }
    private var lastX = anchor.spanX
    private var lastY = anchor.spanY
    private var failed: Pair<Int,Int>?=null
    fun preview(dx: Float, dy: Float, cellWidth: Float, cellHeight: Float): List<HomeItem>? {
        // Reserve every touched grid cell BEFORE painting continuous growth into it.
        fun reserve(raw:Float,previous:Int,max:Int):Int {
            val next=ceil(raw-.015f).toInt().coerceIn(1,max)
            return if(next<previous && raw>previous-1-.10f) previous else next
        }
        val sx=reserve(anchor.spanX+dx/cellWidth.coerceAtLeast(1f),lastX,4-anchor.cell%4)
        val sy=reserve(anchor.spanY+dy/cellHeight.coerceAtLeast(1f),lastY,6-anchor.cell/4)
        if (sx==lastX && sy==lastY) return null
        if(failed==(sx to sy)) return null
        val result = reflow(baseline,id,anchor.page,anchor.cell,sx,sy) ?: run { failed=sx to sy; return null }
        failed=null; lastX=sx; lastY=sy
        return result
    }
    fun settled(dx:Float,dy:Float,cw:Float,ch:Float): List<HomeItem>? {
        val sx=(anchor.spanX+dx/cw.coerceAtLeast(1f)).roundToInt().coerceIn(1,4-anchor.cell%4)
        val sy=(anchor.spanY+dy/ch.coerceAtLeast(1f)).roundToInt().coerceIn(1,6-anchor.cell/4)
        return reflow(baseline,id,anchor.page,anchor.cell,sx,sy)
    }
    companion object {
        /** Keep unaffected neighbors in place first, rehome displaced items without deletion/overlap. */
        fun reflow(baseline: List<HomeItem>, id: String, page: Int, cell: Int, sx: Int, sy: Int): List<HomeItem>? {
            val active=baseline.find { it.id==id }?.copy(page=page,cell=cell,spanX=sx,spanY=sy) ?: return null
            val out=LauncherLayout()
            if(!out.fits(active,page,cell)) return null
            out.items.add(active)
            val neighbors=baseline.filter { it.id!=id && it.page==page }.map { it.copy() }
            if(page>=0 && neighbors.sumOf { it.spanX*it.spanY }+sx*sy>24) return null
            out.items.addAll(baseline.filter { it.id!=id && it.page!=page }.map { it.copy() })
            val displaced=mutableListOf<HomeItem>()
            for(item in neighbors) {
                if(out.fits(item,page,item.cell)) out.items.add(item) else displaced.add(item)
            }
            // Same-page placement only: resizing never silently spills widgets onto another page.
            var budget=1500
            fun place(items:List<HomeItem>,index:Int):Boolean {
                if(index==items.size) return true
                if(--budget<0) return false
                val item=items[index]
                val cells=(0 until 24).sortedBy { kotlin.math.abs(it%4-item.cell%4)+kotlin.math.abs(it/4-item.cell/4) }
                for(candidate in cells) if(out.fits(item,page,candidate)) {
                    val copy=item.copy(page=page,cell=candidate); out.items.add(copy)
                    if(place(items,index+1)) return true
                    out.items.remove(copy)
                }
                return false
            }
            val ordered=displaced.sortedByDescending { it.spanX*it.spanY }
            if(!place(ordered,0)) {
                // Fragmented pages may need to move a larger neighbor before smaller icons.
                out.items.removeAll { it.page==page && it.id!=id }; budget=1500
                if(!place(neighbors.sortedByDescending { it.spanX*it.spanY },0)) return null
            }
            return out.items.toList()
        }
    }
}
