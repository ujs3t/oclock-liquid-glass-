package com.oclock.liquidglass

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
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
class HomeEditingTouchTest {
    @Test fun gripResizesAndCancelDoesNotCommitOrLaunch() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        var starts=0; var previews=0; val ends=mutableListOf<Boolean>(); var removals=0; var taps=0
        val item=HomeEditItemView(activity,{true},true,{starts++},{_,_->previews++},{ends.add(it)},{removals++})
        val root=FrameLayout(activity); activity.setContentView(root); root.addView(item,FrameLayout.LayoutParams(200,200))
        root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY)); root.layout(0,0,400,800)
        item.setOnClickListener { taps++ }
        fun event(action:Int,x:Float,y:Float) { val ev=MotionEvent.obtain(0,10,action,x,y,0); item.dispatchTouchEvent(ev); ev.recycle() }
        try {
            event(MotionEvent.ACTION_DOWN,195f,195f); event(MotionEvent.ACTION_MOVE,240f,240f); event(MotionEvent.ACTION_CANCEL,240f,240f)
            assertEquals(1,starts); assertEquals(1,previews); assertEquals(listOf(false),ends); assertEquals(0,taps)
            event(MotionEvent.ACTION_DOWN,195f,195f); event(MotionEvent.ACTION_UP,195f,195f)
            assertEquals(listOf(false,true),ends)
            event(MotionEvent.ACTION_DOWN,10f,10f); event(MotionEvent.ACTION_UP,10f,10f)
            assertEquals(1,removals)
        } finally { ac.pause().stop().destroy() }
    }
    @Test fun innerLightHasNoHardClosedPerimeterAndPagingStopsItsMotionState() {
        assertEquals(0,HomeInnerLight.alphaAt(50f,0f,100f,100f,22f,2f))
        assertEquals(0,HomeInnerLight.alphaAt(100f,50f,100f,100f,22f,2f))
        assertTrue(HomeInnerLight.alphaAt(50f,2f,100f,100f,22f,2f)>0)
        assertEquals(0,HomeInnerLight.alphaAt(50f,50f,100f,100f,22f,2f))
        assertTrue(HomeInnerLight.alphaAt(50f,2f,100f,100f,22f,2f)<=240)
        // Same lock-screen optics now drives launcher glass: edge light is
        // directional and bounded, never a hard perimeter.
        assertTrue(ShortcutInnerLight.CRYSTAL_FILL>0f && ShortcutInnerLight.CRYSTAL_FILL<.2f)
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        val pager=HomeWorkspacePager(activity) {}; activity.setContentView(pager)
        repeat(3) { pager.addView(FrameLayout(activity)) }
        pager.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(600,View.MeasureSpec.EXACTLY)); pager.layout(0,0,400,600)
        var settled=0; pager.onSettled={settled++}
        try {
            val child=pager.getChildAt(1)
            pager.showPage(1); assertTrue(pager.isMoving)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertFalse(pager.isMoving); assertEquals(1,settled); assertSame(child,pager.getChildAt(1))
            pager.showPage(2); pager.stop(); assertFalse(pager.isMoving)
        } finally { pager.stop(); ac.pause().stop().destroy() }
    }
    @Test fun pagerEdgeOverscrollCompressesAndSpringsBackInsteadOfSnapping() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        val pager=HomeWorkspacePager(activity) {}; activity.setContentView(pager)
        repeat(2) { pager.addView(FrameLayout(activity)) }
        pager.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(600,View.MeasureSpec.EXACTLY))
        pager.layout(0,0,400,600)
        try {
            // Jump to the last page (maxScroll = 400) and drag left past the end.
            pager.showPage(1,false)
            pager.scrollTo(490,0)
            val lastPage=pager.getChildAt(1)
            assertTrue("positive overscroll fraction past last page",pager.overscrollFraction>0.5f)
            assertTrue("anisotropic compression squeezes X more than Y",lastPage.scaleX<lastPage.scaleY)
            assertTrue("edge page tilts softly toward stopped edge",lastPage.rotationY<0f)

            // Draw with active overscroll glow to verify dispatchDraw never throws.
            val bmp=android.graphics.Bitmap.createBitmap(400,600,android.graphics.Bitmap.Config.ARGB_8888)
            pager.draw(android.graphics.Canvas(bmp)); bmp.recycle()

            // Release: frame 1 must NOT clamp immediately back to 400.
            pager.showPage(1,true)
            assertTrue(pager.isMoving)
            pager.advanceSnapForTest(1f/60f)
            assertTrue("frame 1 must stay in smooth rebound, got scrollX=${pager.scrollX}",pager.scrollX>420)
            assertTrue(pager.isMoving)

            // Settle cleanly back to the resting last page.
            pager.advanceSnapForTest(1.0f)
            assertFalse(pager.isMoving)
            assertEquals(400,pager.scrollX)
            assertEquals(0f,pager.overscrollFraction,1e-4f)
            assertEquals(1f,lastPage.scaleX,1e-4f)
            assertEquals(0f,lastPage.rotationY,1e-4f)
        } finally { pager.stop(); ac.pause().stop().destroy() }
    }
}
