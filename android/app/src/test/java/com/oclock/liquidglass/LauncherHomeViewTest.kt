package com.oclock.liquidglass

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], manifest = Config.NONE)
class LauncherHomeViewTest {
    @Test fun glassWidgetGalleryAndMultiAppFolderCanOpenAndCloseAndUninstallDoesNotDeleteShortcuts() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        activity.getSharedPreferences("glass_home_v1",0).edit().clear().commit()
        val controller=LauncherController(activity) {}; val perf=PerfMonitor(activity)
        val shell=FrameLayout(activity); activity.setContentView(shell)
        val view=LauncherHomeView(activity,controller,LiquidGlassShaders.BackdropState(),perf,shell,{},{},{ "" to false },{},{})
        shell.addView(view,FrameLayout.LayoutParams(-1,-1)); view.visibility=View.VISIBLE
        val apps=listOf("a","b","c").map { name -> LaunchableApp(android.content.ComponentName("pkg.$name","Main"),name,android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE)) }
        LauncherController::class.java.getDeclaredField("apps").apply { isAccessible=true }.set(controller,apps)
        fun traverse() {
            shell.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY)); shell.layout(0,0,400,860)
        }
        fun method(name:String,vararg types:Class<*>)=LauncherHomeView::class.java.getDeclaredMethod(name,*types).apply { isAccessible=true }
        try {
            traverse(); traverse(); val count=view.childCount
            method("showAddMenu").invoke(view); traverse()
            assertEquals(count+1,view.childCount); assertTrue(view.goHome()); assertEquals(count,view.childCount)
            method("showFolderPicker",HomeItem::class.java,String::class.java).invoke(view,null,null); traverse()
            assertEquals(count+1,view.childCount); assertTrue(view.goHome())
            method("showFolderPicker",HomeItem::class.java,String::class.java).invoke(view,null,null); traverse()
            assertEquals(count+1,view.childCount); assertTrue(view.goHome())
            val folder=HomeItem("f","folder",apps.joinToString("\n") { it.key })
            method("showFolderContents",HomeItem::class.java).invoke(view,folder); traverse()
            assertEquals(count+1,view.childCount); assertTrue(view.goHome())
            controller.layout.items.add(HomeItem("a","app",apps.first().key))
            val before=controller.layout.items.map { it.copy() }
            controller.uninstall(apps.first().key)
            assertEquals(android.content.Intent.ACTION_DELETE,org.robolectric.Shadows.shadowOf(activity).nextStartedActivity.action)
            assertEquals(before,controller.layout.items)
            val packageManager=org.robolectric.Shadows.shadowOf(activity.packageManager)
            val systemInfo=android.content.pm.PackageInfo().apply {
                packageName="pkg.system"
                applicationInfo=android.content.pm.ApplicationInfo().apply {
                    packageName="pkg.system"
                    flags=android.content.pm.ApplicationInfo.FLAG_SYSTEM
                }
            }
            packageManager.installPackage(systemInfo)
            assertTrue(controller.isSystemApp("pkg.system/Settings"))
            assertFalse(controller.isSystemApp(apps.first().key))
        } finally { view.close(); controller.close(); perf.shutdown(); ac.pause().stop().destroy() }
    }
    @Test fun editingPageNeverDropsCurrentAndStaleChildrenAreRemoved() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        activity.getSharedPreferences("glass_home_v1",0).edit().clear().commit()
        val controller=LauncherController(activity) {}; val perf=PerfMonitor(activity)
        val shell=FrameLayout(activity); activity.setContentView(shell)
        val home=LauncherHomeView(activity,controller,LiquidGlassShaders.BackdropState(),perf,shell,{},{},{ "" to false },{},{})
        shell.addView(home,FrameLayout.LayoutParams(-1,-1)); home.visibility=View.VISIBLE
        fun traverse() {
            shell.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY))
            shell.layout(0,0,400,860)
        }
        fun field(name:String)=LauncherHomeView::class.java.getDeclaredField(name).apply { isAccessible=true }
        try {
            controller.layout.items.clear()
            controller.layout.items.addAll(listOf(HomeItem("a","app","pkg/A",1,0),HomeItem("b","app","pkg/B",1,1)))
            method("rebuild").invoke(home)
            traverse(); traverse()
            val pager=home.getChildAt(0) as HomeWorkspacePager
            pager.showPage(1,false); traverse()
            assertEquals(2,pager.childCount)
            field("dragId").set(home,"a")
            // Simulate a transaction which transiently leaves only page 1 in the model.
            controller.layout.items.removeAll { it.id=="b" }
            method("ensurePages",Int::class.javaPrimitiveType!!).invoke(home,1)
            assertEquals(2,pager.childCount)
            field("dragId").set(home,null)
            controller.layout.items.removeAll { it.id=="a" }
            val page=pager.getChildAt(1) as FrameLayout
            val stale=View(activity).apply { tag="deleted-item" }
            page.addView(stale,FrameLayout.LayoutParams(20,20))
            method("populateVisiblePages").invoke(home)
            assertTrue(page.children().none { it.tag=="deleted-item" })
            method("rebuild").invoke(home)
            assertEquals(1,pager.childCount)
        } finally { home.close(); controller.close(); perf.shutdown(); ac.pause().stop().destroy() }
    }
    @Test fun realHomeMeasuresDrawsOpensSearchAndReturnsHomeWithoutLocking() {
        val activityController=Robolectric.buildActivity(Activity::class.java).setup(); val activity=activityController.get()
        activity.getSharedPreferences("glass_home_v1",0).edit().clear().commit()
        val controller=LauncherController(activity) {}; val perf=PerfMonitor(activity)
        val shell=FrameLayout(activity); activity.setContentView(shell)
        var locks=0
        val view=LauncherHomeView(activity,controller,LiquidGlassShaders.BackdropState(),perf,shell,{}, { locks++ }, { "لا توجد موسيقى" to false }, {}, {})
        try {
            controller.layout.items.add(HomeItem("calendar","calendar",spanX=2,spanY=2))
            controller.layout.items.add(HomeItem("clock","clock",cell=2,spanX=2,spanY=2))
            controller.layout.items.add(HomeItem("year","year",cell=8,spanX=4,spanY=1))
            shell.addView(view,FrameLayout.LayoutParams(-1,-1)); view.visibility=View.VISIBLE
            view.applyInsets(28,24)
            val rebuild=LauncherHomeView::class.java.getDeclaredMethod("rebuild").apply { isAccessible=true }
            rebuild.invoke(view)
            shell.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY))
            shell.layout(0,0,400,860)
            shell.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY))
            shell.layout(0,0,400,860)
            val pager=view.getChildAt(0) as HomeWorkspacePager
            val page=pager.getChildAt(0) as ViewGroup
            assertEquals("Visible page must contain the saved items",3,page.childCount)
            assertTrue("First-frame widget width was ${page.getChildAt(0).width}",page.getChildAt(0).width>1)
            assertTrue("Grid must not overlap pagination",pager.bottom <= view.getChildAt(1).top)
            val retained=page.getChildAt(0)
            rebuild.invoke(view)
            assertSame("Warm home must reuse its views",retained,page.getChildAt(0))
            val image=Bitmap.createBitmap(400,860,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image)); image.recycle()
            assertFalse(view.goHome())
            val open=LauncherHomeView::class.java.getDeclaredMethod("showSearch").apply { isAccessible=true }
            val original=view.childCount; open.invoke(view); assertEquals(original+1,view.childCount)
            assertTrue(view.goHome()); assertEquals(original,view.childCount); assertEquals(0,locks)
        } finally { view.close(); controller.close(); perf.shutdown(); activityController.pause().stop().destroy() }
    }
    @Test fun pagerKeepsTheSelectedPageAcrossLayoutAndClampsInvalidRequests() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup(); val activity=controller.get()
        try {
            val pager=HomeWorkspacePager(activity) {}
            repeat(3) { pager.addView(FrameLayout(activity)) }
            pager.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(600,View.MeasureSpec.EXACTLY)); pager.layout(0,0,400,600)
            pager.showPage(99,false); assertEquals(2,pager.currentPage); assertEquals(800,pager.scrollX)
            pager.showPage(-1,false); assertEquals(0,pager.currentPage); assertEquals(0,pager.scrollX)
            pager.stop()
        } finally { controller.pause().stop().destroy() }
    }
    private fun ViewGroup.children():List<View> = (0 until childCount).map { getChildAt(it) }
    private fun method(name:String,vararg types:Class<*>):java.lang.reflect.Method =
        LauncherHomeView::class.java.getDeclaredMethod(name,*types).apply { isAccessible=true }
}
