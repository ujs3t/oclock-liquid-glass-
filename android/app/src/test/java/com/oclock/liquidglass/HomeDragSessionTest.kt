package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class HomeDragSessionTest {
    @Test fun hoverSwapsImmediatelyAndDoesNotToggleWhenFingerStaysInOneCell() {
        val layout=LauncherLayout(mutableListOf(HomeItem("a","app",cell=0),HomeItem("b","app",cell=1),HomeItem("c","app",cell=2)))
        val baseline=layout.items.map { it.copy() }; val session=HomeDragSession(layout,"a")
        val first=session.preview(0,1)!!
        assertEquals(1,first.first { it.id=="a" }.cell); assertEquals(0,first.first { it.id=="b" }.cell)
        repeat(100) { assertNull(session.preview(0,1)) }
        val second=session.preview(0,2)!!
        assertEquals(2,second.first { it.id=="a" }.cell); assertEquals(1,second.first { it.id=="c" }.cell)
        assertEquals(baseline,session.baseline); assertEquals(baseline,layout.items)
    }
    @Test fun hoverSupportsDockPageSwapsAndWidgetReflowWithoutOverwritingAnything() {
        val layout=LauncherLayout(mutableListOf(HomeItem("a","app",cell=0),HomeItem("b","app",page=-1,cell=1)))
        val result=HomeDragSession(layout,"a").preview(-1,1)!!
        assertEquals(-1,result.first { it.id=="a" }.page)
        assertEquals(0,result.first { it.id=="b" }.page)
        val widgets=LauncherLayout(mutableListOf(HomeItem("w","clock",spanX=2,spanY=2),HomeItem("a","app",cell=2)))
        val session=HomeDragSession(widgets,"w")
        val preview=session.preview(0,1)!!
        assertEquals(1,preview.first { it.id=="w" }.cell)
        val check=LauncherLayout(preview.toMutableList())
        preview.forEach { assertTrue(check.fits(it,it.page,it.cell)) }
        assertEquals(2,preview.size); assertNull(session.preview(-1,0)); assertNull(session.preview(32,0))
        assertEquals(0,session.baseline.first { it.id=="w" }.cell)
    }
}
