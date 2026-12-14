package com.oclock.liquidglass

import android.app.Activity
import android.text.TextUtils
import android.util.TypedValue
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Locks the shared notification-body caps and the relayout contract they rely on. */
@RunWith(RobolectricTestRunner::class)
class NotificationBodyTextTest {

    private fun textView(): TextView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return TextView(activity)
    }

    @Test fun expandedCapsAlwaysExceedRestingCaps() {
        assertTrue("banner peek must reveal more than the resting banner", NotificationBodyText.BANNER_PEEK_LINES > NotificationBodyText.BANNER_LINES)
        assertTrue("shade tap-open must reveal more than the resting card", NotificationBodyText.SHADE_EXPANDED_LINES > NotificationBodyText.SHADE_LINES)
        assertTrue("lock-screen card keeps the fuller multi-line body", NotificationBodyText.LOCK_SCREEN_LINES >= 4)
        assertTrue("expanded glass modal is the roomiest surface", NotificationBodyText.EXPANDED_CARD_LINES >= NotificationBodyText.SHADE_EXPANDED_LINES)
    }

    @Test fun configureAppliesCapAndTruncation() {
        val view = textView()
        NotificationBodyText.configure(view, NotificationBodyText.BANNER_LINES)
        assertEquals(NotificationBodyText.BANNER_LINES, view.maxLines)
        assertSame(TextUtils.TruncateAt.END, view.ellipsize)
    }

    @Test fun setLinesChangesCapAndRequestsRelayout() {
        val view = textView()
        NotificationBodyText.configure(view, NotificationBodyText.BANNER_LINES)
        assertTrue(NotificationBodyText.setLines(view, NotificationBodyText.BANNER_PEEK_LINES))
        assertEquals(NotificationBodyText.BANNER_PEEK_LINES, view.maxLines)
        // No-op when already at that cap: callers rely on the Boolean to skip redundant work.
        assertFalse(NotificationBodyText.setLines(view, NotificationBodyText.BANNER_PEEK_LINES))
        assertTrue(NotificationBodyText.setLines(view, NotificationBodyText.BANNER_LINES))
        assertEquals(NotificationBodyText.BANNER_LINES, view.maxLines)
    }

    @Test fun bodyLineHeightFallsBackToTextSizeBeforeFirstMeasure() {
        val view = textView()
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        assertTrue("unmeasured body still needs a usable line height", NotificationBodyText.bodyLineHeightPx(view) > 0f)
    }
}
