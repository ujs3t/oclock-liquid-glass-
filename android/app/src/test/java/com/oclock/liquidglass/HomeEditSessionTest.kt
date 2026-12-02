package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class HomeEditSessionTest {
    @Test fun resizingReflowsNeighborsAndStationaryFingerDoesNotOscillate() {
        val layout=LauncherLayout(mutableListOf(HomeItem("w","clock",spanX=2,spanY=2),HomeItem("a","app","a",cell=2)))
        val original=layout.items.map { it.copy() }
        val session=HomeEditSession(layout,"w")
        val preview=session.preview(100f,0f,100f,100f)!!
        assertEquals(3,preview.find { it.id=="w" }!!.spanX)
        val checked=LauncherLayout(preview.toMutableList())
        preview.forEach { assertTrue(checked.fits(it,it.page,it.cell)) }
        assertEquals(2,preview.size); assertNotEquals(2,preview.find { it.id=="a" }!!.cell)
        repeat(100) { assertNull(session.preview(100f,0f,100f,100f)) }
        assertEquals(original,layout.items)
        assertEquals(original,session.baseline)
    }
    @Test fun hysteresisAndImmutableAnchorPreventThresholdJitter() {
        val layout=LauncherLayout(mutableListOf(HomeItem("w","clock",spanX=2,spanY=2)))
        val edit=HomeEditSession(layout,"w")
        assertNull(edit.preview(60f,0f,100f,100f))
        assertEquals(3,edit.preview(63f,0f,100f,100f)!!.first().spanX)
        assertNull(edit.preview(55f,0f,100f,100f))
        assertEquals(2,edit.preview(30f,0f,100f,100f)!!.first().spanX)
        assertEquals(4,edit.preview(9999f,9999f,100f,100f)!!.first().spanX)
    }
    @Test fun displacedItemsCanMoveToNextPageWithoutLossAndInvalidPlacementIsAtomic() {
        val items=mutableListOf(HomeItem("w","year",spanX=4,spanY=1))
        for(cell in 4..23) items.add(HomeItem("a$cell","app","a$cell",cell=cell))
        val preview=HomeEditSession.reflow(items,"w",0,0,4,2)!!
        assertEquals(items.size,preview.size)
        assertTrue(preview.any { it.page==1 })
        val layout=LauncherLayout(preview.toMutableList()); preview.forEach { assertTrue(layout.fits(it,it.page,it.cell)) }
        assertNull(HomeEditSession.reflow(items,"w",-1,0,2,2))
        assertNull(HomeEditSession.reflow(items,"w",0,3,4,2))
        assertEquals(1,items.first().spanY)
    }
}
