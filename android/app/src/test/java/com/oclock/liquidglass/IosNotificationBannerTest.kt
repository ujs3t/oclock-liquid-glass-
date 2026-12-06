package com.oclock.liquidglass

import android.app.Activity
import android.app.NotificationManager
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IosNotificationBannerTest {

    @Before fun setup() {
        IosNotificationBannerPolicy.resetForTest()
    }

    private fun sample(
        id: String = "n1",
        pkg: String = "org.telegram.messenger",
        app: String = "Telegram",
        title: String = "Telegram • عمر",
        text: String = "رسالة جديدة",
        count: Int = 1,
        ts: Long = System.currentTimeMillis()
    ) = LockNotification(
        id = id,
        packageName = pkg,
        appName = app,
        title = title,
        text = text,
        timestampMs = ts,
        count = count,
        accentColor = 0xFF38BDF8.toInt(),
        isSystem = true,
        isDismissible = true
    )

    @Test fun policyFiltersDisabledMutedOngoingSilentGraceAndRapidDuplicates() {
        val base = 10_000L
        val connected = 1_000L
        val item = sample()

        assertFalse(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = false, item = item, selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = false, importance = NotificationManager.IMPORTANCE_DEFAULT,
                nowMs = base, listenerConnectedAtMs = connected
            )
        )
        assertFalse(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = sample(pkg = "com.oclock.liquidglass"), selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = false, importance = NotificationManager.IMPORTANCE_DEFAULT,
                nowMs = base, listenerConnectedAtMs = connected
            )
        )
        assertFalse(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = item, selfPackage = "com.oclock.liquidglass",
                muted = true, isOngoing = false, importance = NotificationManager.IMPORTANCE_DEFAULT,
                nowMs = base, listenerConnectedAtMs = connected
            )
        )
        assertFalse(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = item, selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = true, importance = NotificationManager.IMPORTANCE_DEFAULT,
                nowMs = base, listenerConnectedAtMs = connected
            )
        )
        assertFalse(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = item, selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = false, importance = NotificationManager.IMPORTANCE_LOW,
                nowMs = base, listenerConnectedAtMs = connected
            )
        )
        // Inside listener-connect grace window -> suppressed.
        assertFalse(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = item, selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = false, importance = NotificationManager.IMPORTANCE_HIGH,
                nowMs = connected + 500L, listenerConnectedAtMs = connected
            )
        )
        // Valid notification presents once, identical repost inside dedupe window is skipped,
        // updated text or post-window repost presents again.
        assertTrue(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = item, selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = false, importance = NotificationManager.IMPORTANCE_HIGH,
                nowMs = base, listenerConnectedAtMs = connected
            )
        )
        assertFalse(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = item, selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = false, importance = NotificationManager.IMPORTANCE_HIGH,
                nowMs = base + 1_200L, listenerConnectedAtMs = connected
            )
        )
        assertTrue(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = item.copy(text = "رسالة ثانية"), selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = false, importance = NotificationManager.IMPORTANCE_HIGH,
                nowMs = base + 1_400L, listenerConnectedAtMs = connected
            )
        )
        assertTrue(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = item, selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = false, importance = NotificationManager.IMPORTANCE_HIGH,
                nowMs = base + IosNotificationBannerPolicy.DEDUPE_WINDOW_MS + 100L,
                listenerConnectedAtMs = connected
            )
        )
    }

    @Test fun splitDisplayTitleRemovesDuplicatedAppPrefix() {
        val (head1, meta1) = IosNotificationBannerPolicy.splitDisplayTitle(
            sample(app = "WhatsApp", title = "WhatsApp • علي")
        )
        assertEquals("علي", head1)
        assertTrue(meta1.contains("WhatsApp"))

        val (head2, meta2) = IosNotificationBannerPolicy.splitDisplayTitle(
            sample(app = "Snapchat", title = "Snapchat")
        )
        assertEquals("Snapchat", head2)
        assertFalse(meta2.contains("Snapchat"))
    }

    @Test fun bannerBloomsElasticallyFromTopInNeutral1D1E20GlassAndMorphsConsecutiveAlerts() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var hiddenCalled = false
        val root = FrameLayout(activity)
        val banner = IosNotificationBannerView(
            context = activity,
            onFullyHidden = { hiddenCalled = true }
        )
        root.addView(banner, FrameLayout.LayoutParams(400, FrameLayout.LayoutParams.WRAP_CONTENT))
        banner.applyTopInset(28)

        assertEquals(0xFF1D1E20.toInt(), banner.card.baseSurfaceColor)
        assertEquals(View.GONE, banner.visibility)

        val first = sample(id = "k1", app = "WhatsApp", title = "WhatsApp • سارة", text = "أهلاً!", count = 3)
        banner.show(first, null)

        assertEquals(View.VISIBLE, banner.visibility)
        assertTrue(banner.isBannerVisible)
        assertEquals("k1", banner.currentNotificationId)
        assertEquals("banner must pivot from the very top edge", 0f, banner.card.pivotY, 0.01f)
        assertTrue("entrance starts scaled down like Dynamic Island", banner.card.scaleX < 0.7f && banner.card.scaleY < 0.6f)
        assertTrue("entrance starts above resting y near top bar", banner.card.translationY < -20f)
        assertEquals("سارة", banner.findViewWithTag<TextView>("iosBannerTitle").text.toString())
        assertEquals("أهلاً!", banner.findViewWithTag<TextView>("iosBannerBody").text.toString())

        // Consecutive alert swaps in place with subtle morph-pulse instead of hiding first.
        val second = sample(id = "k2", app = "Telegram", title = "Telegram • نور", text = "تم الإرسال")
        banner.show(second, null)
        assertEquals("k2", banner.currentNotificationId)
        assertEquals("نور", banner.findViewWithTag<TextView>("iosBannerTitle").text.toString())
        assertTrue("in-place swap keeps card near top with morph scale", banner.card.scaleX > 0.8f)

        // Mismatched removal leaves banner showing; matching synchronous dismiss cleans up cleanly.
        banner.dismissIfMatches("other_id", animated = false)
        assertTrue(banner.isBannerVisible)
        banner.dismissIfMatches("k2", animated = false)
        assertFalse(banner.isBannerVisible)
        assertEquals(View.GONE, banner.visibility)
        assertTrue(hiddenCalled)

        // Preference toggle persists cleanly.
        assertTrue(IosNotificationBannerPolicy.isEnabled(activity))
        IosNotificationBannerPolicy.setEnabled(activity, false)
        assertFalse(IosNotificationBannerPolicy.isEnabled(activity))
        IosNotificationBannerPolicy.setEnabled(activity, true)
    }
}
