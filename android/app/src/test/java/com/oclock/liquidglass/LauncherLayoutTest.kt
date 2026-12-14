package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class LauncherLayoutTest {
    private fun app(id: String, page: Int = 0, cell: Int = 0) = HomeItem(id, "app", id, page, cell)
    @Test fun multiAppFoldersAreAtomicEditableAndPreserveOtherItems() {
        val layout=LauncherLayout(mutableListOf(app("a",0,0),app("b",1,2),HomeItem("w","clock",cell=8,spanX=2,spanY=2)))
        assertFalse(layout.folder(listOf("a","a"),"f",0)); assertEquals(3,layout.items.size)
        assertTrue(layout.folder(listOf("a","b","c"),"f",0))
        val folder=layout.items.first { it.id=="f" }; assertEquals("a\nb\nc",folder.target)
        assertEquals(2,layout.items.size); assertNotNull(layout.items.firstOrNull { it.id=="w" })
        assertTrue(layout.folder(listOf("a","c","d","e"),"f",0))
        assertEquals(4,layout.items.first { it.id=="f" }.target.split('\n').size)
        val check=layout.items.map { it.copy() }; assertFalse(layout.folder(listOf("a","b"),"w",0)); assertEquals(check,layout.items)
        val pages=LauncherLayout(mutableListOf(app("a",0,0),app("b",2,4),app("other",0,1)))
        assertTrue(pages.folder(listOf("a","b"),"f2",0))
        val f2=pages.items.first { it.id=="f2" }
        assertEquals(0,f2.page); assertEquals(setOf("a","b"),f2.target.split('\n').toSet())
        assertTrue(pages.items.none { it.kind=="app" && it.target in setOf("a","b") })
        assertEquals(0,f2.cell)
        assertEquals(1,pages.items.first { it.id=="other" }.cell)
    }
    @Test fun swapsDockAndWorkspaceWithoutLosingEitherIcon() {
        val a = app("a", -1, 2); val b = app("b", 3, 7)
        val layout = LauncherLayout(mutableListOf(a,b))
        assertTrue(layout.move("a", 3, 7)); assertEquals(3, a.page); assertEquals(7, a.cell)
        assertEquals(-1, b.page); assertEquals(2, b.cell); assertEquals(2,layout.items.size)
    }
    @Test fun widgetsCannotOverwriteOrEnterDockAndRejectedResizeIsAtomic() {
        val widget = HomeItem("w", "calendar", spanX=2, spanY=2)
        val icon = app("a",0,2); val layout=LauncherLayout(mutableListOf(widget,icon))
        assertFalse(layout.move("a",0,0)); assertFalse(layout.move("w",-1,0))
        assertFalse(layout.resize("w",4,2)); assertEquals(2,widget.spanX)
        assertFalse(layout.resize("w",0,2)); assertFalse(layout.move("a",32,0))
        assertFalse(layout.move("a",0,24)); assertEquals(2,icon.cell)
    }
    @Test fun normalizingDamagedStorageBoundsSpansDeduplicatesAndPreservesItems() {
        val layout=LauncherLayout(mutableListOf(app("a",-80,999), app("a"),
            HomeItem("w","clock",page=99,cell=999,spanX=100,spanY=-5), app("b",-1,3)))
        layout.normalize()
        assertEquals(3, layout.items.size)
        layout.items.forEach { assertTrue(layout.fits(it,it.page,it.cell)) }
        assertEquals(-1,layout.items.find { it.id=="b" }!!.page)
    }
    @Test fun insertionCreatesPagesAndNeverSpillsPastTheCapacity() {
        val layout=LauncherLayout()
        repeat(LauncherLayout.MAX_PAGES * 24) { assertTrue(layout.add(app("$it"))) }
        assertEquals(32,layout.pageCount); assertFalse(layout.add(app("overflow")))
        assertFalse(layout.add(app("0")))
    }
    @Test fun groupingIsAtomicAndFolderCanMoveToDock() {
        val layout=LauncherLayout(mutableListOf(app("a",0,0),app("b",1,4)))
        assertFalse(layout.group("a","missing","folder")); assertEquals(2,layout.items.size)
        assertTrue(layout.group("a","b","folder")); assertEquals(1,layout.items.size)
        val folder=layout.items.single(); assertEquals("a\nb",folder.target)
        assertTrue(layout.move("folder",-1,2)); assertFalse(layout.resize("folder",2,2))
    }
    @Test fun randomizedMovesAndResizesNeverOverlap() {
        val layout=LauncherLayout(); val random=Random(349)
        repeat(70) { layout.add(app("app:$it")) }
        repeat(10) { layout.add(HomeItem("widget:$it","clock",spanX=2,spanY=2)) }
        repeat(1000) {
            val item=layout.items[random.nextInt(layout.items.size)]
            if (random.nextBoolean()) layout.move(item.id,random.nextInt(8)-1,random.nextInt(24))
            else layout.resize(item.id,random.nextInt(4)+1,random.nextInt(3)+1)
            layout.items.forEach { entry -> assertTrue("Overlap: $entry",layout.fits(entry,entry.page,entry.cell)) }
        }
    }
}
