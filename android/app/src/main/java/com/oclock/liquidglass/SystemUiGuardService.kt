package com.oclock.liquidglass

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/**
 * Best-effort bridge for OClock's opt-in system overlays and Android's native overview.
 * It keeps ordinary fullscreen apps from suppressing OClock windows and, when Android exposes
 * recognizable SystemUI window metadata, replaces the native shade with the matching OClock panel.
 *
 * The user must enable this service manually in Android Accessibility settings. It reads only
 * package/class metadata and SystemUI window bounds (v1.9.91), and never requests or retrieves
 * another app's window content.
 */
class SystemUiGuardService : AccessibilityService() {
    private val capturedVolumeKeys = HashSet<Int>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        info.notificationTimeout = 100L
        serviceInfo = info
        SystemOverlayService.onOverlayHostAvailabilityChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString().orEmpty()
        val overlayWasActive = SystemOverlayService.isOverlayActive
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            SystemOverlayService.onForeignWindowSuppressionChanged(
                SystemUiWindowPolicy.shouldSuppressOverlay(pkg, cls, packageName)
            )
        }
        if (!SystemUiWindowPolicy.isSystemUiPackage(pkg)) return
        if (!OClockNotificationListenerService.isAppForeground && !overlayWasActive) return

        // When another app is foreground, replace Android's shade / QS with OClock's existing panel.
        // v1.9.91: class-name matching alone is not deterministic across OEM SystemUI builds, so a
        // full-screen SystemUI window is also treated as a panel instead of falling through to the
        // phone's own Control Center.
        val panel = SystemUiWindowPolicy.panelForSystemUiWindow(pkg, cls)
            ?: SystemUiWindowPolicy.panelForCoveringSystemWindow(pkg, cls, coversMostOfScreen())
        if (panel != null && !OClockNotificationListenerService.isAppForeground && overlayWasActive) {
            SystemOverlayService.onSystemPanelRequested(panel)
        }
        dismissNotificationShade()
    }

    /** True when a SystemUI window covers most of the display (a shade / quick-settings panel). */
    private fun coversMostOfScreen(): Boolean {
        val metricsArea = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val bounds = wm?.currentWindowMetrics?.bounds
            if (bounds != null) bounds.width().toLong() * bounds.height().toLong() else 0L
        } else 0L
        val displayArea = resources.displayMetrics.run {
            widthPixels.toLong() * heightPixels.toLong()
        }
        val screenArea = if (metricsArea > 0L) metricsArea else displayArea
        if (screenArea <= 0L) return false
        val open = try { windows } catch (_: Throwable) { null } ?: return false
        // Only bounds are inspected (window metadata, never content): the event already told us
        // this package is SystemUI, so a full-screen window proves a shade/QS panel is showing.
        val rect = android.graphics.Rect()
        return open.any { window ->
            window.getBoundsInScreen(rect)
            rect.width().toLong() * rect.height().toLong() * 100L >= screenArea * 45L
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (event.action == KeyEvent.ACTION_UP) return capturedVolumeKeys.remove(keyCode)
        if (event.action != KeyEvent.ACTION_DOWN) return false

        // Keep consuming the matching physical press/repeats once its first step was handled.
        if (capturedVolumeKeys.contains(keyCode)) {
            val direction = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP)
                android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER
            return event.repeatCount == 0 || SystemOverlayService.onForeignVolumeKey(direction)
        }
        if (!VolumeKeyCapturePolicy.isEnabled(this) ||
            OClockNotificationListenerService.isAppForeground || !SystemOverlayService.isOverlayActive
        ) return false

        val direction = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER
        val handled = SystemOverlayService.onForeignVolumeKey(direction)
        if (handled) capturedVolumeKeys.add(keyCode)
        return handled
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        capturedVolumeKeys.clear()
        if (instanceRef?.get() === this) instanceRef = null
        SystemOverlayService.onOverlayHostAvailabilityChanged()
        super.onDestroy()
    }

    companion object {
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var instanceRef: WeakReference<SystemUiGuardService>? = null
        @Volatile private var lastShadeDismissAtMs = 0L

        val isConnected: Boolean get() = instanceRef?.get() != null

        fun overlayWindowManager(): WindowManager? =
            instanceRef?.get()?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

        fun showRecentApps(): Boolean {
            val service = instanceRef?.get() ?: return false
            val opened = try {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            } catch (_: Throwable) {
                false
            }
            if (opened && SystemOverlayService.isRunning) {
                SystemOverlayService.onForeignWindowSuppressionChanged(true)
            }
            return opened
        }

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
