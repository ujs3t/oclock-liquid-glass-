package com.oclock.liquidglass

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class AppUpdateNotificationsTest {
    @Test fun deniedPermissionDoesNotConsumeNoticeAndGrantProducesASafeTapTarget() {
        val app = RuntimeEnvironment.getApplication<Application>()
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val prefs = UpdateRepository.prefs(app)
        prefs.edit().clear().commit()
        val code = UpdateRepository.installedCode(app) + 1
        val update = AppUpdate(code, "test", "https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk", "ab".repeat(32), 1234)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        AppUpdateNotifications.showAvailable(app, update)
        assertEquals(-1L, prefs.getLong("last_notified_code", -1L))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
        AppUpdateNotifications.showAvailable(app, update)
        assertEquals(code, prefs.getLong("last_notified_code", -1L))
        assertEquals(1, shadowOf(manager).allNotifications.size)
        val notification = shadowOf(manager).allNotifications.single()
        val tap = shadowOf(notification.contentIntent).savedIntent
        assertEquals(AppUpdateNotifications.ACTION_SHOW_UPDATE, tap.action)
        assertEquals(MainActivity::class.java.name, tap.component?.className)
        // Repeated foreground/worker discoveries do not consume more notification slots.
        AppUpdateNotifications.showAvailable(app, update)
        assertEquals(1, shadowOf(manager).allNotifications.size)
    }
}
