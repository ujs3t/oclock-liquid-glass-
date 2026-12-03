package com.oclock.liquidglass

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class HomeReflowMotionTest {
    @Test fun coalescedMovesAndMidAnimationRetargetingPreservePresentationBounds() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        val root=FrameLayout(activity); activity.setContentView(root)
        val view=View(activity); root.addView(view,FrameLayout.LayoutParams(80,80))
        root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY)); root.layout(0,0,400,800)
        val motion=HomeReflowMotion()
        try {
            motion.capture(listOf(view)); (view.layoutParams as FrameLayout.LayoutParams).leftMargin=100; view.layout(100,0,180,80)
            motion.capture(listOf(view)); (view.layoutParams as FrameLayout.LayoutParams).leftMargin=200; view.layout(200,0,280,80); motion.afterLayout()
            assertTrue(motion.isRunning); assertEquals(-200f,view.translationX,.5f)
            // Seek this isolated animator deterministically: decor's unrelated first layout must
            // not overwrite manually positioned synthetic test children during an idle traversal.
            val animator=HomeReflowMotion::class.java.getDeclaredField("animation").apply { isAccessible=true }.get(motion) as android.animation.ValueAnimator
            animator.currentPlayTime=80L
            assertTrue("Presentation x=${view.x}",view.x>0f && view.x<200f)
            val presentation=view.x
            motion.capture(listOf(view)); (view.layoutParams as FrameLayout.LayoutParams).leftMargin=300; view.layout(300,0,380,80); motion.afterLayout()
            assertEquals(presentation,view.x,1.1f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            assertFalse(motion.isRunning); assertEquals(0f,view.translationX,.01f); assertEquals(1f,view.scaleX,.01f)
        } finally { motion.finish(); ac.pause().stop().destroy() }
    }
    @Test fun widgetAndNeighborAnimateTogetherBeforeResizeCommit() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        activity.getSharedPreferences("glass_home_v1",0).edit().clear().commit()
        val controller=LauncherController(activity) {}; val perf=PerfMonitor(activity)
        controller.layout.items.clear()
        controller.layout.items.addAll(listOf(HomeItem("w","clock",spanX=2,spanY=2),HomeItem("a","app",cell=2)))
        val root=FrameLayout(activity); activity.setContentView(root)
        val home=LauncherHomeView(activity,controller,LiquidGlassShaders.BackdropState(),perf,root,{},{},{ "" to false },{},{})
        root.addView(home,FrameLayout.LayoutParams(-1,-1)); home.visibility=View.VISIBLE
        fun traverse() {
            root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(860,View.MeasureSpec.EXACTLY)); root.layout(0,0,400,860)
        }
        fun method(name:String,vararg types:Class<*>)=LauncherHomeView::class.java.getDeclaredMethod(name,*types).apply { isAccessible=true }
        try {
            traverse(); traverse()
            method("beginWidgetResize",String::class.java).invoke(home,"w")
            val pager=home.getChildAt(0) as HomeWorkspacePager
            method("previewWidgetResize",Float::class.javaPrimitiveType!!,Float::class.javaPrimitiveType!!).invoke(home,pager.width/4f,0f)
            traverse()
            val page=pager.getChildAt(0) as FrameLayout
            val widget=(0 until page.childCount).map { page.getChildAt(it) }.first { it.tag=="w" }
            val neighbor=(0 until page.childCount).map { page.getChildAt(it) }.first { it.tag=="a" }
            assertEquals(3,controller.layout.items.first { it.id=="w" }.spanX)
            assertTrue("Widget must morph while finger is still down",widget.scaleX<1f)
            assertTrue("Neighbor must move before UP",kotlin.math.abs(neighbor.translationX)+kotlin.math.abs(neighbor.translationY)>0f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
            val presentedWidth=widget.width*widget.scaleX
            val presentedX=neighbor.x; val presentedY=neighbor.y
            val intendedWidth=pager.width-12*activity.resources.displayMetrics.density
            method("previewWidgetResize",Float::class.javaPrimitiveType!!,Float::class.javaPrimitiveType!!).invoke(home,pager.width/2f,0f)
            traverse()
            assertEquals(presentedWidth,widget.width*widget.scaleX,1.1f)
            assertEquals(presentedX,neighbor.x,1.1f); assertEquals(presentedY,neighbor.y,1.1f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            assertEquals(minOf(intendedWidth,widget.width.toFloat()),widget.width*widget.scaleX,2f)
            method("finishWidgetResize",Boolean::class.javaPrimitiveType!!).invoke(home,false)
            assertEquals(2,controller.layout.items.first { it.id=="w" }.spanX)
            assertEquals(2,controller.layout.items.first { it.id=="a" }.cell)
        } finally { home.close(); controller.close(); perf.shutdown(); ac.pause().stop().destroy() }
    }
}
