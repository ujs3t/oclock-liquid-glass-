package com.oclock.liquidglass

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent

/**
 * Best-effort guard: when OClock is the foreground launcher, collapse the system
 * notification shade / quick settings so the app's own overlays remain the only panels.
 *
 * The user must enable this service manually in Android Accessibility settings.
 * It only acts while [OClockNotificationListenerService.isAppForeground] is true.
 */
class SystemUiGuardService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.notificationTimeout = 100L
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (!OClockNotificationListenerService.isAppForeground) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != "com.android.systemui") return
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
        if (isShadePanel) {
            try {
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            } catch (_: Throwable) {}
        }
    }

    override fun onInterrupt() {}
}
