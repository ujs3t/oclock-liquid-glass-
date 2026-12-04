package com.oclock.liquidglass

import android.app.Activity
import android.content.ComponentName
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Contract tests for the unlock reveal polish, live swipe glass opt-out,
 * prewarm sequencing, the compact anchored item menu, the reference-style
 * folder grid and the shared inner-light constants.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], manifest=Config.NONE, qualifiers="w400dp-h860dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class HomePolishContractTest {
    @Test fun pagerReportsRealScrollDeltasAndLivePagesSkipHardwareFreeze() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        try {
            val pager=HomeWorkspacePager(activity) { _ -> }
            val pageA=FrameLayout(activity).apply { setLayerType(View.LAYER_TYPE_HARDWARE,null) }
            val pageB=FrameLayout(activity).apply { setLayerType(View.LAYER_TYPE_HARDWARE,null) }
            pager.addView(pageA,FrameLayout.LayoutParams(400,300))
            pager.addView(pageB,FrameLayout.LayoutParams(400,300))
            pager.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(300,View.MeasureSpec.EXACTLY))
            pager.layout(0,0,400,300)
            pager.shouldCachePage={ false }
            var deltas=0
            pager.onScrolled={ deltas++ }
            pager.showPage(1,true)
            assertTrue(pager.isMoving)
            (0 until pager.childCount).forEach { assertEquals("live page $it must stay unfrozen",View.LAYER_TYPE_NONE,pager.getChildAt(it).layerType) }
            pager.showPage(0,false)
            assertFalse(pager.isMoving)
            (0 until pager.childCount).forEach { assertEquals(View.LAYER_TYPE_NONE,pager.getChildAt(it).layerType) }
            val onScrollChanged=HomeWorkspacePager::class.java.getDeclaredMethod("onScrollChanged",Int::class.javaPrimitiveType,Int::class.javaPrimitiveType,Int::class.javaPrimitiveType,Int::class.javaPrimitiveType).apply { isAccessible=true }
            onScrollChanged.invoke(pager,12,0,0,0)
            assertEquals(1,deltas)
            onScrollChanged.invoke(pager,12,0,12,0)
            assertEquals("same offset must not report",1,deltas)
            onScrollChanged.invoke(pager,20,0,12,0)
            assertEquals(2,deltas)
        } finally { ac.pause().stop().destroy() }
    }
    @Test fun prepareUnlockRevealPrewarmsWithLayoutAndRetriesOnlyOnceWithoutIt() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        activity.getSharedPreferences("glass_home_v1",0).edit().clear().commit()
        val controller=LauncherController(activity) {}; val perf=PerfMonitor(activity)
        val shell=FrameLayout(activity)
        val view=LauncherHomeView(activity,controller,LiquidGlassShaders.BackdropState(),perf,shell,{},{},{ "" to false },{},{})
        // Not attached yet: nothing to warm, so a single pending retry is posted instead of crashing.
        assertEquals(0,view.width)
        view.prepareUnlockReveal()
        assertFalse(field("prewarmed").getBoolean(view))
        assertTrue(field("prewarmPending").getBoolean(view))
        view.prepareUnlockReveal()
        assertTrue(field("prewarmPending").getBoolean(view))
        try {
            activity.setContentView(shell); shell.addView(view,FrameLayout.LayoutParams(-1,-1)); view.visibility=View.VISIBLE
            shell.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY))
            shell.layout(0,0,400,860)
            view.prepareUnlockReveal()
            assertTrue(field("prewarmed").getBoolean(view))
            view.prepareUnlockReveal()
            assertTrue(field("prewarmed").getBoolean(view))
        } finally { view.close(); controller.close(); perf.shutdown(); ac.pause().stop().destroy() }
    }
    @Test fun itemMenuIsAnchoredCompactGlassAndKeepsEveryCommand() {
        fixture { home,controller,apps,traverse ->
            val item=controller.layout.items.first { it.id=="a" }
            method("showItemMenu",HomeItem::class.java).invoke(home,item)
            traverse()
            val overlay=field("glassOverlay").get(home) as FrameLayout
            val panel=overlay.getChildAt(0)
            val anchor=descendants(home).first { it.tag=="a" }
            method("positionMenu",View::class.java,View::class.java).invoke(home,panel,anchor)
            val margin=10f
            assertTrue("panel must stay on screen horizontally",panel.translationX in margin..(400f-252f-margin))
            assertTrue("panel must stay on screen vertically",panel.translationY in 0f..860f)
            assertEquals(252f/2f,panel.pivotX,0.01f)
            val labels=descendants(overlay).filterIsInstance<TextView>().map { it.text.toString() }
            listOf("إزالة الاختصار من الرئيسية","معلومات التطبيق","إنشاء مجلد زجاجي مع عدة تطبيقات","إلغاء تثبيت التطبيق","إغلاق").forEach { expected ->
                assertTrue("menu lost its '$expected' command",labels.contains(expected))
            }
            val remove=descendants(overlay).filterIsInstance<TextView>().first { it.text=="إزالة الاختصار من الرئيسية" }
            remove.performClick()
            assertTrue(controller.layout.items.none { it.id=="a" })
        }
    }
    @Test fun folderContentsRenderFourColumnGridWithDerivedTitleAndCount() {
        fixture { home,controller,apps,traverse ->
            val keys=listOf(apps[0].key,apps[1].key)
            val folder=HomeItem("f","folder",keys.joinToString("\n"))
            method("showFolderContents",HomeItem::class.java).invoke(home,folder)
            traverse()
            val overlay=field("glassOverlay").get(home) as FrameLayout
            val grid=descendants(overlay).filterIsInstance<GridLayout>().single()
            assertEquals(4,grid.columnCount)
            assertEquals(2,grid.childCount)
            val texts=descendants(overlay).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("derived folder title missing from $texts",texts.any { it=="A وB" })
            assertTrue("folder count missing from $texts",texts.contains("2 تطبيقات"))
            val addRemove=descendants(overlay).filterIsInstance<TextView>().first { it.text=="إضافة / إزالة تطبيقات" }
            assertNotNull(addRemove)
            val title=method("folderTitle",HomeItem::class.java,List::class.java).invoke(home,folder,keys) as String
            assertEquals("A وB",title)
        }
    }
    @Test fun shortcutInnerLightMatchesLockScreenRecipeAndSpritesAreCached() {
        assertEquals(1f,ShortcutInnerLight.OPACITY,0f)
        assertEquals(.3f,ShortcutInnerLight.THICKNESS,1e-7f)
        assertEquals(76f,ShortcutInnerLight.ANGLE,1e-7f)
        assertEquals(1f,ShortcutInnerLight.FADE,0f)
        assertEquals(18f/255f,ShortcutInnerLight.CRYSTAL_FILL,1e-7f)
        assertNull(HomeInnerLight.bitmap(0,0,8f,1f))
        val first=HomeInnerLight.bitmap(24,24,8f,1f)
        val second=HomeInnerLight.bitmap(24,24,8f,1f)
        assertSame("identical geometry must hit the shared sprite cache",first,second)
    }
    private fun descendants(v:View):List<View> = listOf(v)+(if(v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList())
    private fun field(name:String)=LauncherHomeView::class.java.getDeclaredField(name).apply { isAccessible=true }
    private fun method(name:String,vararg args:Class<*>)=LauncherHomeView::class.java.getDeclaredMethod(name,*args).apply { isAccessible=true }
    private fun fixture(test:(LauncherHomeView,LauncherController,List<LaunchableApp>,()->Unit)->Unit) {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        val prefs=activity.getSharedPreferences("glass_home_v1",0)
        prefs.edit().clear().putBoolean("seeded",true).putBoolean("apps_seeded",true).commit()
        val controller=LauncherController(activity) {}; val perf=PerfMonitor(activity)
        val apps=listOf(LaunchableApp(ComponentName("pkg","A"),"A",ColorDrawable(Color.WHITE)),LaunchableApp(ComponentName("pkg","B"),"B",ColorDrawable(Color.BLUE)))
        LauncherController::class.java.getDeclaredField("apps").apply { isAccessible=true }.set(controller,apps)
        controller.layout.items.clear(); controller.layout.items.addAll(listOf(HomeItem("a","app",apps[0].key),HomeItem("b","app",apps[1].key,cell=1)))
        val root=FrameLayout(activity); activity.setContentView(root)
        val home=LauncherHomeView(activity,controller,LiquidGlassShaders.BackdropState(),perf,root,{},{},{ "" to false },{},{})
        root.addView(home,FrameLayout.LayoutParams(-1,-1)); home.visibility=View.VISIBLE
        fun traverse() {
            root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY))
            root.layout(0,0,400,860)
        }
        try { traverse(); traverse(); test(home,controller,apps,::traverse) }
        finally { home.close(); controller.close(); perf.shutdown(); prefs.edit().clear().commit(); ac.pause().stop().destroy() }
    }
}
