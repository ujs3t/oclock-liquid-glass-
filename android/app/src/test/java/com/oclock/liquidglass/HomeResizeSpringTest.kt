package com.oclock.liquidglass

import android.app.Activity
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class HomeResizeSpringTest {
    @Test fun followsSubCellTargetsContinuouslyAndNeverPaintsOutsideReservation() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup()
        val view=View(ac.get()); view.layout(0,0,200,200)
        val spring=HomeResizeSpring(view)
        try {
            view.layout(0,0,300,300) // Cell reservation grows before the rendered widget.
            spring.target(230f,217f)
            assertEquals(200f,view.width*view.scaleX,.01f)
            var time=1_000_000_000L
            repeat(4) { spring.doFrame(time); time+=16_666_667L }
            val width=view.width*view.scaleX
            // Reserve growth may already make the layout 300px while the
            // spring is still rubbering toward the finger target.
            assertTrue(width>200f && width<300f)
            val presented=view.width*view.scaleX
            spring.target(272f,250f)
            assertEquals(presented,view.width*view.scaleX,.01f)
            repeat(100) {
                spring.doFrame(time); time+=16_666_667L
                assertTrue(view.scaleX<=1.08f && view.scaleY<=1.08f)
            }
            assertEquals(272f,view.width*view.scaleX,1f)
            spring.cancel(); assertEquals(1f,view.scaleX,0f)
            spring.doFrame(time); assertEquals(1f,view.scaleX,0f)
        } finally { spring.cancel(); ac.pause().stop().destroy() }
    }
}
