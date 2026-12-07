package com.oclock.liquidglass

import android.app.Activity
import android.content.ComponentName
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],manifest=Config.NONE,qualifiers="w400dp-h860dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class HomeFolderAppearanceViewTest {
    @Test fun dwellPreviewRemovesOldTilesCancelRestoresAndCommitOpensGlassFolder() {
        fixture { home,controller,traverse ->
            val original=controller.layout.items.map { it.copy() }
            val pager=home.getChildAt(0) as HomeWorkspacePager
            val x=pager.left+pager.width/4f*1.5f; val y=pager.top+pager.height/12f
            fun beginAndHover() {
                field("active").setBoolean(home,true); field("dragId").set(home,"a")
                field("dragSession").set(home,HomeDragSession(controller.layout,"a")); controller.beginWorkspaceEdit()
                field("lastDragPoint").set(home,x to y)
                method("previewDrag",Float::class.javaPrimitiveType!!,Float::class.javaPrimitiveType!!,Boolean::class.javaPrimitiveType!!).invoke(home,x,y,false)
                assertEquals(2,controller.layout.items.size)
                val gate=field("folderDwell").get(home) as HomeFolderDwell
                gate.clear(); gate.enter("b",SystemClock.uptimeMillis()-500L)
                (field("folderHover").get(home) as Runnable).run(); traverse()
                assertEquals(1,controller.layout.items.size)
                assertEquals("folder",controller.layout.items.single().kind)
                assertEquals(1,(pager.getChildAt(0) as ViewGroup).childCount)
            }
            beginAndHover()
            method("finishDrag",Boolean::class.javaPrimitiveType!!).invoke(home,false); traverse()
            assertEquals(original,controller.layout.items)
            assertEquals(2,(pager.getChildAt(0) as ViewGroup).childCount)
            beginAndHover()
            method("finishDrag",Boolean::class.javaPrimitiveType!!).invoke(home,true); traverse()
            assertNotNull(field("glassOverlay").get(home))
            val labels=descendants(field("glassOverlay").get(home) as View).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(labels.contains("A")); assertTrue(labels.contains("B"))
        }
    }
    @Test fun appearanceUsesGlassCardsAndModeChangesInPlaceWithSavedSelection() {
        fixture { home,controller,traverse ->
            method("showHomeMenu").invoke(home); traverse(); assertNotNull(field("glassOverlay").get(home))
            method("showAppearanceMenu").invoke(home); traverse()
            val overlay=field("glassOverlay").get(home) as View
            val label=descendants(overlay).filterIsInstance<TextView>().first { it.text.toString().contains("ألوان أصلية") }
            val card=label.parent.parent as FrameLayout
            assertFalse("appearance preview card must use lightweight frosted blur instead of nested HomeGlassFrame", card is HomeGlassFrame)
            card.performClick(); traverse()
            assertEquals(HomeIconMode.ORIGINAL,controller.iconMode)
            assertSame(overlay,field("glassOverlay").get(home)); assertTrue(card.isSelected)
            assertTrue(label.text.toString().startsWith("✓"))
        }
    }
    private fun descendants(v:View):List<View> = listOf(v)+(if(v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList())
    private fun field(name:String)=LauncherHomeView::class.java.getDeclaredField(name).apply { isAccessible=true }
    private fun method(name:String,vararg args:Class<*>)=LauncherHomeView::class.java.getDeclaredMethod(name,*args).apply { isAccessible=true }
    private fun fixture(test:(LauncherHomeView,LauncherController,()->Unit)->Unit) {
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
        val traverse={
            root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY)); root.layout(0,0,400,860)
        }
        try { traverse(); traverse(); test(home,controller,traverse) }
        finally { home.close(); controller.close(); perf.shutdown(); prefs.edit().clear().commit(); ac.pause().stop().destroy() }
    }
}
