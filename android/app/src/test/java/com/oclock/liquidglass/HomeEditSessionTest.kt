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
    @Test fun liveGrowthReservesCellsEarlyAndReleaseSnapsWithoutChangingAnchor() {
        val layout=LauncherLayout(mutableListOf(HomeItem("w","clock",spanX=2,spanY=2)))
        val edit=HomeEditSession(layout,"w")
        assertEquals(3,edit.preview(10f,0f,100f,100f)!!.first().spanX)
        assertNull(edit.preview(60f,0f,100f,100f))
        assertNull(edit.preview(-1f,0f,100f,100f)) // Boundary jitter must not repeatedly reflow neighbors.
        assertEquals(2,edit.settled(30f,0f,100f,100f)!!.first().spanX)
        assertEquals(3,edit.settled(60f,0f,100f,100f)!!.first().spanX)
        assertEquals(4,edit.preview(9999f,9999f,100f,100f)!!.first().spanX)
        assertEquals(2,edit.anchor.spanX)
    }
    @Test fun fullPageGrowthIsRejectedAtomicallyInsteadOfSpillingToAnotherPage() {
        val items=mutableListOf(HomeItem("w","year",spanX=4,spanY=1))
        for(cell in 4..23) items.add(HomeItem("a$cell","app","a$cell",cell=cell))
        assertNull(HomeEditSession.reflow(items,"w",0,0,4,2))
        assertNull(HomeEditSession.reflow(items,"w",-1,0,2,2))
        assertNull(HomeEditSession.reflow(items,"w",0,3,4,2))
        assertEquals(1,items.first().spanY)
        assertTrue(items.all { it.page==0 })
    }
    @Test fun blockedGrowthTakesTheLargestStepThatFitsBeforeFlaggingRefusal() {
        // Only a single 4x2 band is free, so the exact 4x5 request cannot fit but
        // the largest step that does (4x4) is taken instead of freezing the frame.
        val items=mutableListOf(HomeItem("w","clock",spanX=2,spanY=2))
        for(cell in 2..9) items.add(HomeItem("a$cell","app","a$cell",cell=cell))
        val edit=HomeEditSession(LauncherLayout(items),"w")
        val grown=edit.preview(200f,300f,100f,100f)!!
        val w=grown.first { it.id=="w" }
        assertEquals(4,w.spanX); assertEquals(4,w.spanY)
        assertFalse(edit.blocked)
        assertEquals(items.size,grown.size)
        val check=LauncherLayout(grown.toMutableList()); grown.forEach { assertTrue(check.fits(it,it.page,it.cell)) }
    }
    @Test fun packedPageFlagsBlockedSoTheCallerCanBounceTheFrame() {
        val items=mutableListOf(HomeItem("w","clock",spanX=2,spanY=2))
        for(cell in 4..23) items.add(HomeItem("a$cell","app","a$cell",cell=cell))
        val edit=HomeEditSession(LauncherLayout(items),"w")
        assertNull(edit.preview(200f,200f,100f,100f))
        assertTrue(edit.blocked)
        // A request that does fit clears the flag so the bounce is one-shot.
        edit.preview(0f,0f,100f,100f)
        assertFalse(edit.blocked)
        assertEquals(2,edit.anchor.spanX)
    }
    @Test fun mixedWidgetPackingNeverOverlapsOrTouchesOtherPages() {
        val baseline=listOf(HomeItem("w","clock",spanX=2,spanY=2),HomeItem("a","app",cell=2),HomeItem("x","clock",cell=8,spanX=2,spanY=2),HomeItem("elsewhere","clock",page=1,spanX=4,spanY=3))
        for(sx in 1..4) for(sy in 1..4) {
            val result=HomeEditSession.reflow(baseline,"w",0,0,sx,sy) ?: continue
            assertEquals(baseline.size,result.size)
            val check=LauncherLayout(result.toMutableList()); result.forEach { assertTrue(check.fits(it,it.page,it.cell)) }
            assertEquals(baseline.last(),result.first { it.id=="elsewhere" })
            assertEquals(0,result.first { it.id=="w" }.page)
        }
    }
}
