package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemUiWindowPolicyTest {
    @Test
    fun ordinaryFullscreenAppsDoNotHideOClockOverlays() {
        assertFalse(SystemUiWindowPolicy.shouldSuppressOverlay("com.zhiliaoapp.musically", "VideoActivity", "com.oclock.liquidglass"))
        assertFalse(SystemUiWindowPolicy.shouldSuppressOverlay("com.android.systemui", "VolumeDialogImpl", "com.oclock.liquidglass"))
        assertFalse(SystemUiWindowPolicy.shouldSuppressOverlay("com.oclock.liquidglass", "MainActivity", "com.oclock.liquidglass"))
    }

    @Test
    fun settingsKeyguardAndNativeOverviewRemainSystemOwned() {
        assertTrue(SystemUiWindowPolicy.shouldSuppressOverlay("com.android.settings", "Settings", "com.oclock.liquidglass"))
        assertTrue(SystemUiWindowPolicy.shouldSuppressOverlay("com.android.permissioncontroller", "GrantPermissionsActivity", "com.oclock.liquidglass"))
        assertTrue(SystemUiWindowPolicy.shouldSuppressOverlay("com.android.systemui", "KeyguardView", "com.oclock.liquidglass"))
        assertTrue(SystemUiWindowPolicy.shouldSuppressOverlay("com.android.systemui", "RecentsActivity", "com.oclock.liquidglass"))
        assertTrue(SystemUiWindowPolicy.shouldSuppressOverlay("com.google.android.apps.nexuslauncher", "QuickstepOverview", "com.oclock.liquidglass"))
    }

    @Test
    fun nativeQuickSettingsAndNotificationShadeMapToOClockPanels() {
        assertEquals(
            OverlayPanelKind.CONTROL_CENTER,
            SystemUiWindowPolicy.panelForSystemUiWindow("com.android.systemui", "QuickSettingsPanel")
        )
        assertEquals(
            OverlayPanelKind.NOTIFICATIONS,
            SystemUiWindowPolicy.panelForSystemUiWindow("com.android.systemui", "NotificationShadeWindowView")
        )
        assertEquals(
            OverlayPanelKind.CONTROL_CENTER,
            SystemUiWindowPolicy.panelForSystemUiWindow("com.android.systemui", "MiuiControlCenter")
        )
        assertEquals(
            OverlayPanelKind.NOTIFICATIONS,
            SystemUiWindowPolicy.panelForSystemUiWindow("com.android.systemui", "Notification_PanelView")
        )
        assertNull(SystemUiWindowPolicy.panelForSystemUiWindow("com.example.app", "QuickSettingsPanel"))
        assertTrue(SystemUiWindowPolicy.isRecognizedSystemPanel("com.android.systemui", "NotificationPanel"))
        assertEquals(
            OverlayPanelKind.CONTROL_CENTER,
            SystemUiWindowPolicy.panelForSystemUiWindow("com.android.systemui", "QSPanelController")
        )
        assertEquals(
            OverlayPanelKind.CONTROL_CENTER,
            SystemUiWindowPolicy.panelForSystemUiWindow("com.android.systemui", "TranssionQuickPanel")
        )
        assertEquals(
            OverlayPanelKind.NOTIFICATIONS,
            SystemUiWindowPolicy.panelForSystemUiWindow("com.transsion.systemui", "NotificationShade")
        )
        assertFalse(SystemUiWindowPolicy.isRecognizedSystemPanel("com.android.systemui", "StatusBarWindowView"))
    }
}
