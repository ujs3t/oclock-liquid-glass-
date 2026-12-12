package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class HomeAppDrawerGestureTest {
    @Test fun deliberateUpwardSwipeOpensAndHorizontalOrSystemEdgeIsNotStolen() {
        val g = HomeAppDrawerGesture(8f, 220f)
        g.down(200f, 780f, 400, 860, 24, true)
        assertEquals(HomeAppDrawerGesture.State.TRACKING, g.state)
        assertFalse(g.move(250f, 774f))
        assertEquals(HomeAppDrawerGesture.State.IDLE, g.state)
        g.down(200f, 850f, 400, 860, 24, true)
        assertEquals(HomeAppDrawerGesture.State.IDLE, g.state)
        g.down(200f, 780f, 400, 860, 24, true)
        assertTrue(g.move(200f, 690f))
        assertTrue(g.release(0f))
        g.down(200f, 780f, 400, 860, 24, true)
        assertTrue(g.move(200f, 750f))
        assertFalse(g.release(0f))
        g.down(200f, 780f, 400, 860, 24, true)
        assertTrue(g.move(200f, 750f))
        assertTrue(g.release(-1000f))
    }
}
