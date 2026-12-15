package com.oclock.liquidglass

import android.app.Activity
import android.os.Build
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
import kotlin.math.roundToInt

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
        assertTrue("lock-screen card stays a compact glance (title + one or two body lines)", NotificationBodyText.LOCK_SCREEN_LINES in 1..2)
        assertTrue("lock-screen card is smaller than the resting shade card", NotificationBodyText.LOCK_SCREEN_LINES < NotificationBodyText.SHADE_LINES)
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

    @Test fun lockScreenCardHeightIsOneFixedBoxForEveryNotification() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val metrics = activity.resources.displayMetrics
        val padding = (NotificationBodyText.LOCK_SCREEN_CARD_PADDING_V_DP * metrics.density).roundToInt()
        val titleBox = NotificationBodyText.lockScreenTitleBoxPx(activity.resources)
        val bodyBox = NotificationBodyText.lockScreenBodyBoxPx(activity.resources)
        val card = NotificationBodyText.lockScreenCardHeightPx(activity.resources)

        assertTrue("title box must be positive", titleBox > 0)
        assertTrue("body box must hold all lock-screen lines", bodyBox > titleBox)
        // The card height depends only on the policy — never on the notification's text.
        assertEquals(padding * 2 + titleBox + bodyBox, card)
    }

    @Test fun lockScreenLineBoxFixesLineAdvanceAndDropsFontPadding() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = TextView(activity)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, NotificationBodyText.LOCK_SCREEN_BODY_SP)
        NotificationBodyText.lockScreenLineBox(
            view, NotificationBodyText.LOCK_SCREEN_BODY_LINE_SP, NotificationBodyText.LOCK_SCREEN_LINES
        )

        assertTrue("first line keeps its top headroom for tall Arabic marks", view.includeFontPadding)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            assertFalse("fallback scripts must not stretch one line over the others", view.isFallbackLineSpacing)
        }
        assertEquals("line spacing multiplier stays 1 so lines stack exactly", 1f, view.lineSpacingMultiplier, 0.0001f)
        val expectedAdvance = NotificationBodyText.lockScreenLinePx(
            activity.resources, NotificationBodyText.LOCK_SCREEN_BODY_LINE_SP
        ).toFloat()
        val fm = view.paint.fontMetricsInt
        val natural = (fm.descent - fm.ascent).toFloat()
        assertEquals("explicit line spacing pins the line advance", expectedAdvance, natural + view.lineSpacingExtra, 0.01f)
        val body = TextView(activity)
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, NotificationBodyText.LOCK_SCREEN_BODY_SP)
        assertEquals(
            "the shared body box must equal the box a real card body reports",
            NotificationBodyText.lockScreenBodyBoxPx(activity.resources),
            NotificationBodyText.lockScreenLineBox(
                body, NotificationBodyText.LOCK_SCREEN_BODY_LINE_SP, NotificationBodyText.LOCK_SCREEN_LINES
            )
        )
    }

    @Test fun lockScreenStackReservesHeaderCardAndFollowerPeek() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val res = activity.resources
        val dens = res.displayMetrics.density
        val card = NotificationBodyText.lockScreenCardHeightPx(res)
        val header = (NotificationBodyText.LOCK_SCREEN_HEADER_HEIGHT_DP * dens).roundToInt()
        val listTop = (NotificationBodyText.LOCK_SCREEN_LIST_TOP_PAD_DP * dens).roundToInt()

        assertEquals("one card needs no peek reserve", 0, NotificationBodyText.lockScreenPeekReservePx(res, 1))
        assertTrue("two cards reserve the follower peek", NotificationBodyText.lockScreenPeekReservePx(res, 2) > 0)
        assertTrue(
            "more followers reserve at least as much",
            NotificationBodyText.lockScreenPeekReservePx(res, 3) >= NotificationBodyText.lockScreenPeekReservePx(res, 2)
        )
        assertTrue(
            "peek reserve is smaller than one card",
            NotificationBodyText.lockScreenPeekReservePx(res, 3) < card
        )
        assertEquals(
            "one notification: header + list padding + one fixed card",
            header + listTop + card,
            NotificationBodyText.lockScreenStackHeightPx(res, 1)
        )
        assertTrue(
            "a three-notification stack reserves the follower peek",
            NotificationBodyText.lockScreenStackHeightPx(res, 3) > header + listTop + card
        )
    }

    @Test fun lockScreenCardStaysCompactLikeTheMusicPlayer() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val res = activity.resources
        val dens = res.displayMetrics.density
        val titleBox = NotificationBodyText.lockScreenTitleBoxPx(res)
        val bodyBox = NotificationBodyText.lockScreenBodyBoxPx(res)
        val card = NotificationBodyText.lockScreenCardHeightPx(res)
        val padding = (NotificationBodyText.LOCK_SCREEN_CARD_PADDING_V_DP * dens).roundToInt()

        assertEquals("the lock-screen card holds exactly two body lines", 2, NotificationBodyText.LOCK_SCREEN_LINES)
        // Same view/metrics for both boxes, so the saving is exact regardless of font metrics:
        // the compact body is three line advances shorter than the old 1.9.54 five-line box.
        val view = TextView(activity)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, NotificationBodyText.LOCK_SCREEN_BODY_SP)
        val fiveLineBox = NotificationBodyText.lockScreenLineBox(
            view, NotificationBodyText.LOCK_SCREEN_BODY_LINE_SP, 5
        )
        val twoLineBox = NotificationBodyText.lockScreenLineBox(
            view, NotificationBodyText.LOCK_SCREEN_BODY_LINE_SP, NotificationBodyText.LOCK_SCREEN_LINES
        )
        val lineAdvance = NotificationBodyText.lockScreenLinePx(res, NotificationBodyText.LOCK_SCREEN_BODY_LINE_SP)
        assertEquals(
            "the compact box saves exactly the three dropped body lines",
            3 * lineAdvance,
            fiveLineBox - twoLineBox
        )
        assertEquals("the shared body box is the compact two-line box", bodyBox, twoLineBox)
        assertEquals(
            "card height is padding + title box + compact body box",
            padding * 2 + titleBox + bodyBox,
            card
        )
    }
}
