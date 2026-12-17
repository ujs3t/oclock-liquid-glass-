package com.oclock.liquidglass

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRecentsGestureTest {
    private fun gesture() = HomeRecentsGesture(slopPx = 8f, minimumTravelPx = 72f)

    @Test
    fun onlyEnabledBottomEdgeGesturesCanStart() {
        assertFalse(gesture().down(180f, 760f, 360, 800, 64f, enabled = false))
        assertFalse(gesture().down(180f, 700f, 360, 800, 64f, enabled = true))
        assertFalse(gesture().down(180f, 736f, 360, 800, 64f, enabled = true))
        assertTrue(gesture().down(180f, 780f, 360, 800, 64f, enabled = true))
    }

    @Test
    fun upwardSwipeOpensNativeRecentsButShortOrSidewaysMovesDoNot() {
        val swipe = gesture()
        swipe.down(180f, 780f, 360, 800, 64f, enabled = true)
        assertTrue(swipe.move(180f, 760f))
        assertTrue(swipe.release(180f, 700f))

        val short = gesture()
        short.down(180f, 780f, 360, 800, 64f, enabled = true)
        assertTrue(short.move(180f, 760f))
        assertFalse(short.release(180f, 730f))

        val sideways = gesture()
        sideways.down(180f, 780f, 360, 800, 64f, enabled = true)
        assertFalse(sideways.move(205f, 779f))
        assertFalse(sideways.release(205f, 779f))
    }
}
