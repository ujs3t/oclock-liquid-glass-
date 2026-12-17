package com.oclock.liquidglass

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/**
 * Best-effort guard: when OClock is the foreground launcher, collapse the system
 * notification shade / quick settings so the app's own overlays remain the only panels.
 *
 * The user must enable this service manually in Android Accessibility settings.
 * It never requests or retrieves window content.
 */
class SystemUiGuardService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.notificationTimeout = 100L
        serviceInfo = info
        SystemOverlayService.onOverlayHostAvailabilityChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val overlayWasActive = SystemOverlayService.isOverlayActive
        if (pkg == packageName) {
            SystemOverlayService.onForeignWindowSuppressionChanged(false)
        } else if (pkg != "com.android.systemui") {
            val settingsFlow = pkg == "com.android.settings" ||
                pkg == "com.android.permissioncontroller" ||
                pkg == "com.google.android.permissioncontroller"
            SystemOverlayService.onForeignWindowSuppressionChanged(settingsFlow || event.isFullScreen)
        }
        if (pkg != "com.android.systemui") return
        if (!OClockNotificationListenerService.isAppForeground && !overlayWasActive) return
        val cls = event.className?.toString().orEmpty().lowercase()
        if (cls.isBlank()) return
        // Only collapse clear shade / quick-settings panel surfaces.
        val isShadePanel = cls.contains("notificationshade") ||
            cls.contains("notificationpanel") ||
            cls.contains("notificationstackscroll") ||
            cls.contains("quicksettings") ||
            cls.contains("quicksettingspanel") ||
            cls.contains("qsfragment") ||
            cls.contains("shadewindow")
        if (isShadePanel) dismissNotificationShade()
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instanceRef?.get() === this) instanceRef = null
        SystemOverlayService.onOverlayHostAvailabilityChanged()
        super.onDestroy()
    }

    companion object {
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var instanceRef: WeakReference<SystemUiGuardService>? = null
        @Volatile private var lastShadeDismissAtMs = 0L

        fun overlayWindowManager(): WindowManager? =
            instanceRef?.get()?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

        fun dismissNotificationShade() {
            val service = instanceRef?.get() ?: return
            val now = SystemClock.uptimeMillis()
            val previous = lastShadeDismissAtMs
            if (previous != 0L && now - previous < 450L) return
            lastShadeDismissAtMs = now
            mainHandler.post {
                try { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) } catch (_: Throwable) {}
            }
        }
    }
}
