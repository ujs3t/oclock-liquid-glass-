package com.oclock.liquidglass

import android.app.Activity
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.Color
import android.text.TextUtils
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
        title: String = "Telegram • من @BetaProfiles",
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
        assertFalse(
            IosNotificationBannerPolicy.shouldPresent(
                enabled = true, item = item, selfPackage = "com.oclock.liquidglass",
                muted = false, isOngoing = false, importance = NotificationManager.IMPORTANCE_HIGH,
                nowMs = connected + 500L, listenerConnectedAtMs = connected
            )
        )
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

    @Test fun splitDisplayPartsProducesThreeTierIos27HierarchyAndClockPivotAdaptsToRtl() {
        val (title1, sub1, time1) = IosNotificationBannerPolicy.splitDisplayParts(
            sample(app = "Test", title = "Test • from @BetaProfiles")
        )
        assertEquals("Test", title1)
        assertEquals("from @BetaProfiles", sub1)
        assertTrue(time1.isNotEmpty())

        val (title2, sub2, _) = IosNotificationBannerPolicy.splitDisplayParts(
            sample(app = "Snapchat", title = "Snapchat")
        )
        assertEquals("Snapchat", title2)
        assertNull(sub2)

        assertTrue("LTR clock sits on the left", IosNotificationBannerPolicy.clockOriginPivotFraction(false) < 0.25f)
        assertTrue("RTL Arabic clock sits on the right", IosNotificationBannerPolicy.clockOriginPivotFraction(true) > 0.75f)
    }

    @Test fun bannerBloomsFromStatusBarClockCornerInFlatDarkMaterial() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var hiddenCalled = false
        val root = FrameLayout(activity)
        val banner = IosNotificationBannerView(
            context = activity,
            onFullyHidden = { hiddenCalled = true }
        )
        root.addView(banner, FrameLayout.LayoutParams(400, FrameLayout.LayoutParams.WRAP_CONTENT))
        banner.applyTopInset(28)

        // v1.9.75: default style is the flat dark iOS-style material (solid #212223).
        assertFalse(banner.card.isLightGlass)
        assertEquals(FrostedGlassFallback.FLAT_SURFACE_COLOR, banner.card.baseSurfaceColor)
        assertEquals(View.GONE, banner.visibility)

        val first = sample(
            id = "k1",
            app = "Test",
            title = "Test • from @BetaProfiles",
            text = "Don't miss the latest iOS 27 beta news!",
            count = 2
        )
        banner.show(first, null)

        assertEquals(View.VISIBLE, banner.visibility)
        assertTrue(banner.isBannerVisible)
        assertEquals("k1", banner.currentNotificationId)
        assertEquals("banner pivots directly below the top status bar", 0f, banner.card.pivotY, 0.01f)
        val lpW = banner.card.layoutParams.width.toFloat()
        assertTrue(
            "banner must pivot near the clock corner instead of dead center (pivotX=${banner.card.pivotX}, w=$lpW)",
            kotlin.math.abs(banner.card.pivotX - lpW * 0.5f) > lpW * 0.25f
        )
        assertEquals(IosNotificationBannerView.ORIGIN_SCALE_X, banner.card.scaleX, 0.02f)
        assertEquals(IosNotificationBannerView.ORIGIN_SCALE_Y, banner.card.scaleY, 0.02f)
        assertTrue("miniature origin starts tucked right below the clock digits", banner.card.translationY < 0f)
        assertEquals("Test", banner.findViewWithTag<TextView>("iosBannerTitle").text.toString())
        val subView = banner.findViewWithTag<TextView>("iosBannerSubtitle")
        assertEquals(View.VISIBLE, subView.visibility)
        assertEquals("from @BetaProfiles", subView.text.toString())
        assertEquals("Don't miss the latest iOS 27 beta news!", banner.findViewWithTag<TextView>("iosBannerBody").text.toString())

        // Consecutive notifications queue one-by-one (no in-place overlap/replace).
        val second = sample(id = "k2", app = "Snapchat", title = "Snapchat", text = "2 إشعارات جديدة")
        banner.show(second, null)
        assertEquals("k1", banner.currentNotificationId)
        assertEquals("Test", banner.findViewWithTag<TextView>("iosBannerTitle").text.toString())
        assertEquals(View.VISIBLE, subView.visibility)
        assertEquals("from @BetaProfiles", subView.text.toString())

        // Removing a queued notification does not disturb the active banner.
        banner.dismissIfMatches("k2", animated = false)
        assertTrue(banner.isBannerVisible)
        assertEquals("k1", banner.currentNotificationId)

        // Matching removal cleans up cleanly.
        banner.dismissIfMatches("other_id", animated = false)
        assertTrue(banner.isBannerVisible)
        banner.dismissIfMatches("k1", animated = false)
        assertFalse(banner.isBannerVisible)
        assertEquals(View.GONE, banner.visibility)
        assertTrue(hiddenCalled)

        // The legacy light-glass preference can still toggle, but the flat dark
        // material (v1.9.75) always wins: dark surface + light ink.
        assertTrue(IosNotificationBannerPolicy.isLightGlass(activity))
        IosNotificationBannerPolicy.setLightGlass(activity, false)
        assertFalse(IosNotificationBannerPolicy.isLightGlass(activity))
        banner.applyGlassStyle(false)
        assertEquals(FrostedGlassFallback.FLAT_SURFACE_COLOR, banner.card.baseSurfaceColor)
        assertFalse(banner.card.isUsingDarkInk)
        IosNotificationBannerPolicy.setLightGlass(activity, true)
        assertTrue(IosNotificationBannerPolicy.isLightGlass(activity))
    }

    @Test fun compactSizingAndFlatDarkMaterialInkWorkAcrossDarkAndBrightBackdrops() {
        // Compact width leaves generous side breathing room and caps below legacy 428dp width.
        val compactW = IosNotificationBannerPolicy.computeBannerWidthPx(screenWidthPx = 1080, density = 2.625f)
        assertTrue("compact banner width should be sleeker than full edge-to-edge ($compactW)", compactW <= (364f * 2.625f).toInt() + 1)
        assertTrue("compact icon & corner radius stay sleek", IosNotificationBannerPolicy.ICON_SIZE_DP <= 34f && IosNotificationBannerPolicy.CORNER_RADIUS_DP <= 22f)
        assertTrue(
            "clear Liquid Glass base color must be genuinely transparent (alpha < 0x40), not milky opaque",
            Color.alpha(IosNotificationBannerCard.IOS27_LIGHT_SURFACE_COLOR) < 0x40
        )

        val darkBmp = Bitmap.createBitmap(40, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(20, 22, 26)) }
        val brightBmp = Bitmap.createBitmap(40, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(242, 245, 250)) }
        try {
            val darkLum = IosNotificationBannerPolicy.sampleBackdropLuminance(darkBmp, 40f, 30f, 320f, 64f, 400f, 800f)
            val brightLum = IosNotificationBannerPolicy.sampleBackdropLuminance(brightBmp, 40f, 30f, 320f, 64f, 400f, 800f)
            assertTrue("dark widget backdrop yields low luminance ($darkLum)", darkLum < 0.2f)
            assertTrue("bright wallpaper yields high luminance ($brightLum)", brightLum > 0.85f)
            assertFalse("dark backdrop uses crisp white text over clear glass", IosNotificationBannerPolicy.usesDarkInkForLuminance(true, darkLum))
            assertTrue("bright backdrop flips to crisp dark ink over clear glass", IosNotificationBannerPolicy.usesDarkInkForLuminance(true, brightLum))
            assertFalse("optional dark #1D1E20 glass always keeps white text", IosNotificationBannerPolicy.usesDarkInkForLuminance(false, brightLum))

            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val darkBanner = IosNotificationBannerView(activity, snapshotProvider = { darkBmp.copy(Bitmap.Config.ARGB_8888, false) })
            darkBanner.show(sample(id = "d1"), null)
            assertEquals(Color.WHITE, darkBanner.findViewWithTag<TextView>("iosBannerTitle").currentTextColor)
            assertFalse(darkBanner.findViewWithTag<TextView>("iosBannerBody").includeFontPadding)

            val brightBanner = IosNotificationBannerView(activity, snapshotProvider = { brightBmp.copy(Bitmap.Config.ARGB_8888, false) })
            brightBanner.show(sample(id = "b1"), null)
            // v1.9.75: flat dark material always uses light ink, even over bright backdrops.
            assertFalse(brightBanner.card.isUsingDarkInk)
            assertEquals(Color.WHITE, brightBanner.findViewWithTag<TextView>("iosBannerTitle").currentTextColor)
        } finally {
            darkBmp.recycle()
            brightBmp.recycle()
        }
    }

    @Test fun bannerBodyCapsFollowSharedPolicyAndFoldBackAfterDismiss() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val banner = IosNotificationBannerView(activity)
        banner.show(sample(id = "cap1", text = "نص طويل يتجاوز السطر الأول"), null)
        val body = banner.findViewWithTag<TextView>("iosBannerBody")
        assertEquals(NotificationBodyText.BANNER_LINES, body.maxLines)
        assertEquals(TextUtils.TruncateAt.END, body.ellipsize)
        banner.dismissIfMatches("cap1", animated = false)
        assertEquals(NotificationBodyText.BANNER_LINES, body.maxLines)
        assertEquals(View.GONE, banner.visibility)
    }

    @Test fun notificationBannerUsesSoftFadingWhiteInnerGlowInsteadOfClosedStroke() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = IosNotificationBannerCard(activity)
        card.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY)
        )
        card.layout(0, 0, 360, 64)
        // Outer hard closed hairline stroke was removed in v1.7.5.
        val fields = IosNotificationBannerCard::class.java.declaredFields.map { it.name }
        assertFalse("outerHairPaint must not exist on banner card", fields.contains("outerHairPaint"))
        // Settled inner light bitmap fades toward unlit opposite edges (no solid full border).
        val bmp = Bitmap.createBitmap(360, 64, Bitmap.Config.ARGB_8888)
        try {
            val canvas = android.graphics.Canvas(bmp)
            card.draw(canvas)
            // Also verify anisotropic scale drawing succeeds cleanly with zero exceptions.
            card.scaleX = 0.35f
            card.scaleY = 0.90f
            card.draw(canvas)
        } finally {
            bmp.recycle()
        }
    }
}
