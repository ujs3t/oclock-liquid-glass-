package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class HomePullSearchGestureTest {
    private fun gesture() = HomePullSearchGesture(8f,132f)

    @Test fun onlyTopCenterStartsTracking() {
        val g=gesture()
        g.down(30f,20f,400,120f,true)
        assertEquals(HomePullSearchGesture.State.IDLE,g.state)
        g.down(200f,140f,400,120f,true)
        assertEquals(HomePullSearchGesture.State.IDLE,g.state)
        g.down(200f,20f,400,120f,false)
        assertEquals(HomePullSearchGesture.State.IDLE,g.state)
        g.down(200f,20f,400,120f,true)
        assertEquals(HomePullSearchGesture.State.TRACKING,g.state)
    }

    @Test fun horizontalPagingAndUpwardMotionAreNeverStolen() {
        val horizontal=gesture()
        horizontal.down(200f,20f,400,120f,true)
        assertFalse(horizontal.move(280f,24f))
        assertEquals(HomePullSearchGesture.State.IDLE,horizontal.state)
        val upward=gesture()
        upward.down(200f,20f,400,120f,true)
        assertFalse(upward.move(200f,0f))
        assertEquals(HomePullSearchGesture.State.IDLE,upward.state)
    }

    @Test fun downwardPullIsElasticAndOpensPastForgivingThreshold() {
        val g=gesture()
        g.down(200f,20f,400,160f,true)
        assertTrue(g.move(200f,80f))
        assertEquals(HomePullSearchGesture.State.PULLING,g.state)
        assertTrue(g.progress>0f && g.progress<1f)
        assertTrue(g.move(200f,180f))
        assertEquals(1.1f,g.progress,.08f)
        assertTrue(g.move(200f,260f))
        assertTrue(g.progress>1.08f && g.progress<1.25f)
        assertTrue(g.release())
        assertEquals(HomePullSearchGesture.State.IDLE,g.state)
        assertEquals(0f,g.progress,0f)
    }

    @Test fun shortPullSpringsBackWithoutOpening() {
        val g=gesture()
        g.down(200f,20f,400,160f,true)
        assertTrue(g.move(200f,50f))
        assertFalse(g.release())
        assertEquals(HomePullSearchGesture.State.IDLE,g.state)
        assertEquals(0f,g.rawDistance,0f)
    }
}
