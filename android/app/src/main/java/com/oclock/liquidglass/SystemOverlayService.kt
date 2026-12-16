package com.oclock.liquidglass

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * User-visible lifetime host for OClock's optional system overlays.
 * The actual overlay windows are attached by OverlayController in the next implementation phase.
 */
class SystemOverlayService : Service() {
    private var foregroundReady = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        foregroundReady = promoteToForeground()
        if (!foregroundReady) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val permissions = SystemOverlayPermissionPolicy.snapshot(this)
        if (!foregroundReady || (!permissions.accessibilityOverlay && !permissions.drawOverlays)) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun promoteToForeground(): Boolean = try {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (_: RuntimeException) {
        false
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // OverlayController will release all WindowManager views here once attached.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        // OverlayController cleanup is added with the window host in the next phase.
        if (foregroundReady) stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.system_overlay_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.system_overlay_channel_description)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openApp = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_overlay_notification)
            .setContentTitle(getString(R.string.system_overlay_notification_title))
            .setContentText(getString(R.string.system_overlay_notification_text))
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "oclock_system_overlay"
        private const val NOTIFICATION_ID = 4702

        /** Call only from a visible, user-initiated Activity after the required permissions are granted. */
        fun start(context: android.content.Context) {
            val intent = Intent(context, SystemOverlayService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: android.content.Context) {
            context.stopService(Intent(context, SystemOverlayService::class.java))
        }
    }
}
