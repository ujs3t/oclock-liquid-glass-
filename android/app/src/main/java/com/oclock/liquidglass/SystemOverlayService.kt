package com.oclock.liquidglass

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference

/** User-visible lifetime host for the optional OClock status bar and panel overlays. */
class SystemOverlayService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var foregroundReady = false
    private var overlayController: OverlayController? = null

    override fun onCreate() {
        super.onCreate()
        instanceRef = WeakReference(this)
        createNotificationChannel()
        foregroundReady = promoteToForeground()
        running = foregroundReady
        if (!foregroundReady) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_OVERLAY) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val permissions = SystemOverlayPermissionPolicy.snapshot(this)
        if (!foregroundReady || (!permissions.accessibilityOverlay && !permissions.drawOverlays)) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val controller = overlayController ?: OverlayController(this).also {
            overlayController = it
            it.start()
        }
        controller.refreshWindowAvailability()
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
        overlayController?.shutdown()
        overlayController = null
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        overlayController?.shutdown()
        overlayController = null
        running = false
        if (instanceRef?.get() === this) instanceRef = null
        if (foregroundReady) stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    internal fun hasVisibleOverlayWindows(): Boolean =
        overlayController?.hasVisibleOverlayWindows == true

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
        val stopIntent = Intent(this, SystemOverlayService::class.java).apply {
            action = ACTION_STOP_OVERLAY
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_REQUEST_CODE,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_overlay_notification)
            .setContentTitle(getString(R.string.system_overlay_notification_title))
            .setContentText(getString(R.string.system_overlay_notification_text))
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.system_overlay_notification_stop), stopPendingIntent)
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
        private const val STOP_REQUEST_CODE = 4703
        private const val ACTION_STOP_OVERLAY = "com.oclock.liquidglass.action.STOP_SYSTEM_OVERLAY"

        @Volatile private var instanceRef: WeakReference<SystemOverlayService>? = null
        @Volatile private var running: Boolean = false
        @Volatile private var foreignWindowSuppressed: Boolean = false

        val isRunning: Boolean get() = running
        val isForeignWindowSuppressed: Boolean get() = foreignWindowSuppressed
        val isOverlayActive: Boolean get() = instanceRef?.get()?.hasVisibleOverlayWindows() == true

        /** Call only from a visible, user-initiated Activity after the required permissions are granted. */
        fun start(context: Context): Boolean {
            val permissions = SystemOverlayPermissionPolicy.snapshot(context)
            if (!permissions.accessibilityOverlay && !permissions.drawOverlays) return false
            return try {
                ContextCompat.startForegroundService(context, Intent(context, SystemOverlayService::class.java))
                true
            } catch (_: RuntimeException) {
                false
            }
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, SystemOverlayService::class.java)) } catch (_: Throwable) {}
        }

        fun onAppForegroundChanged(foreground: Boolean) {
            if (foreground) foreignWindowSuppressed = false
            val service = instanceRef?.get() ?: return
            val update = Runnable {
                if (foreground) service.overlayController?.setForeignWindowSuppressed(false)
                service.overlayController?.setAppForeground(foreground)
            }
            if (Looper.myLooper() == Looper.getMainLooper()) update.run() else service.mainHandler.post(update)
        }

        fun onOverlayHostAvailabilityChanged() {
            val service = instanceRef?.get() ?: return
            val update = Runnable { service.overlayController?.onOverlayHostAvailabilityChanged() }
            if (Looper.myLooper() == Looper.getMainLooper()) update.run() else service.mainHandler.post(update)
        }

        fun onForeignWindowSuppressionChanged(suppressed: Boolean) {
            foreignWindowSuppressed = suppressed
            val service = instanceRef?.get() ?: return
            val update = Runnable { service.overlayController?.setForeignWindowSuppressed(suppressed) }
            if (Looper.myLooper() == Looper.getMainLooper()) update.run() else service.mainHandler.post(update)
        }

        internal fun onForeignVolumeKey(direction: Int): Boolean {
            val service = instanceRef?.get() ?: return false
            return service.overlayController?.onForeignVolumeKey(direction) == true
        }

        internal fun onSystemPanelRequested(kind: OverlayPanelKind) {
            val service = instanceRef?.get() ?: return
            val update = Runnable {
                // A shade gesture is itself the user's request to open OClock's panel.
                // Do not require a status/trigger window to already be visible: the
                // controller can attach the panel window over the currently foreground app.
                service.overlayController?.showPanelFromSystemUi(kind)
            }
            if (Looper.myLooper() == Looper.getMainLooper()) update.run() else service.mainHandler.post(update)
        }

        fun refreshPermissionState(context: Context) {
            val service = instanceRef?.get() ?: return
            service.mainHandler.post {
                val permissions = SystemOverlayPermissionPolicy.snapshot(context)
                if (!permissions.accessibilityOverlay && !permissions.drawOverlays) {
                    service.overlayController?.onOverlayHostAvailabilityChanged()
                    service.stopSelf()
                } else {
                    service.overlayController?.refreshWindowAvailability()
                }
            }
        }
    }
}
