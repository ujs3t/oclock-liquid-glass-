package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Placement contract for the over-app volume capsule (v1.9.87).
 *
 * Reported bugs: in landscape while watching a video the capsule sat in the wrong place and
 * its bottom was cut off ("تنقص من الأسفل"). Root cause: the window Y was derived from
 * `resources.displayMetrics.heightPixels`, which a service context keeps in the natural
 * portrait orientation, so a 276 dp window landed below a 1080 px-tall landscape screen.
 *
 * These tests pin the replacement: live bounds, 45% anchor, and a hard guarantee that the
 * window never leaves the visible display in either orientation.
 */
class VolumeCapsulePlacementTest {
    private val capsuleHeight = 828 // 276 dp at xxhdpi
    private val statusBar = 90      // 30 dp band
    private val navBar = 132        // 44 dp gesture/nav inset

    @Test
    fun portraitKeepsTheOriginalFeelingOfSlightlyAboveCentre() {
        val y = VolumeCapsulePlacement.windowY(2400, capsuleHeight, statusBar, navBar)
        assertEquals(666, y) // 0.45 * 2400 - 414, exactly the old portrait offset
        // The window is fully on screen.
        assertTrue(y >= statusBar)
        assertTrue(y + capsuleHeight <= 2400 - navBar)
    }

    @Test
    fun landscapeNeverPushesTheWindowBelowTheScreen() {
        val y = VolumeCapsulePlacement.windowY(1080, capsuleHeight, statusBar, navBar)
        assertTrue("must stay inside the landscape screen: $y", y >= 0)
        assertTrue("bottom must stay visible: $y", y + capsuleHeight <= 1080)
        // The bottom inset wins over the 45% anchor when space is tight.
        assertTrue(y + capsuleHeight <= 1080 - navBar)
    }

    @Test
    fun theOldPortraitMathWouldHaveClippedExactlyAsReported() {
        // Reproduces the v1.9.86 bug in one assertion: portrait metrics inside a landscape
        // screen put the bottom 414 px past the edge — the visible "cut from the bottom".
        val oldY = (2400 * 0.45f - capsuleHeight * 0.5f).toInt()
        assertTrue(oldY + capsuleHeight > 1080)
        val fixedY = VolumeCapsulePlacement.windowY(1080, capsuleHeight, 0, 0)
        assertTrue(fixedY + capsuleHeight <= 1080)
    }

    @Test
    fun insetsAreRespectedButNeverInvertTheRange() {
        val y = VolumeCapsulePlacement.windowY(1000, 900, topInsetPx = 200, bottomInsetPx = 200)
        assertTrue(y >= 0)
        assertTrue(y + 900 <= 1000)
        // Impossible insets (both sides larger than the screen) collapse onto the last
        // on-screen slot instead of returning a negative or out-of-screen offset.
        val cramped = VolumeCapsulePlacement.windowY(600, 500, topInsetPx = 900, bottomInsetPx = 900)
        assertEquals(100, cramped)
        assertTrue(cramped + 500 <= 600)
    }

    @Test
    fun aScreenShorterThanTheCapsuleStartsAtTheTopAndStaysReachable() {
        val y = VolumeCapsulePlacement.windowY(400, capsuleHeight, statusBar, navBar)
        assertEquals(0, y)
        // …and the window height is clamped so the view can scale its pill down.
        assertEquals(400, VolumeCapsulePlacement.windowHeight(capsuleHeight, 400))
    }

    @Test
    fun degenerateInputsReturnSafeZeroes() {
        assertEquals(0, VolumeCapsulePlacement.windowY(0, capsuleHeight))
        assertEquals(0, VolumeCapsulePlacement.windowY(2400, 0))
        assertEquals(0, VolumeCapsulePlacement.windowHeight(0, 1200))
        assertEquals(1, VolumeCapsulePlacement.windowHeight(capsuleHeight, 0))
    }
}
