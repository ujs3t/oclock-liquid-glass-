package com.oclock.liquidglass

/** Reversible hover transaction. Repeated LOCATION in one cell never swaps neighbors back. */
internal class HomeDragSession(layout: LauncherLayout, val id: String) {
    val baseline=layout.items.map { it.copy() }
    private var current=baseline
    private var lastTarget: Pair<Int,Int>?=null
    fun preview(page:Int,cell:Int): List<HomeItem>? {
        if(lastTarget==(page to cell)) return null
        val model=LauncherLayout(current.map { it.copy() }.toMutableList())
        val active=model.items.find { it.id==id } ?: return null
        val result=if(model.move(id,page,cell)) model.items.map { it.copy() }
            else HomeEditSession.reflow(current,id,page,cell,active.spanX,active.spanY) ?: return null
        lastTarget=page to cell
        if(result==current) return null
        current=result
        return result.map { it.copy() }
    }
}
