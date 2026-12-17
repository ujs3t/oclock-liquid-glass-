package com.oclock.liquidglass

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Read-only permission snapshot for the optional system status-bar / Control Center overlay. */
internal data class SystemOverlayPermissionSnapshot(
    val drawOverlays: Boolean,
    val accessibilityOverlay: Boolean,
    val notificationAccess: Boolean,
    val writeSystemSettings: Boolean,
    val notificationPolicy: Boolean,
    val bluetoothConnect: Boolean,
    val postNotifications: Boolean,
    val batteryOptimizationIgnored: Boolean
) {
    /** Accessibility overlays are the only supported way for OClock to draw over Android's status bar. */
    val canCoverSystemStatusBar: Boolean
        get() = accessibilityOverlay

    /** The app overlay permission is a limited fallback and remains below critical system windows. */
    val canShowLimitedOverlay: Boolean
        get() = drawOverlays
}

internal object SystemOverlayPermissionPolicy {
    fun snapshot(context: Context): SystemOverlayPermissionSnapshot {
        val appContext = context.applicationContext
        val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return SystemOverlayPermissionSnapshot(
            drawOverlays = canDrawOverlays(appContext),
            accessibilityOverlay = isSystemUiAccessibilityEnabled(appContext),
            notificationAccess = OClockNotificationListenerService.hasAccess(appContext),
            writeSystemSettings = runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false),
            notificationPolicy = runCatching { notificationManager?.isNotificationPolicyAccessGranted == true }.getOrDefault(false),
            bluetoothConnect = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED,
            postNotifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            batteryOptimizationIgnored = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                runCatching { powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) == true }.getOrDefault(false)
        )
    }

    fun canDrawOverlays(context: Context): Boolean =
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    fun isSystemUiAccessibilityEnabled(context: Context): Boolean {
        val enabled = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull()
        if (!containsEnabledComponent(enabled, context.packageName, SystemUiGuardService::class.java.name)) return false
        return runCatching {
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
        }.getOrDefault(false)
    }

    /** Parses the flattened form used by ENABLED_ACCESSIBILITY_SERVICES without Android framework calls. */
    internal fun containsEnabledComponent(
        enabledServices: String?,
        expectedPackage: String,
        expectedClass: String
    ): Boolean {
        if (enabledServices.isNullOrBlank()) return false
        return enabledServices.split(':').any { entry ->
            val flattened = entry.trim()
            val separator = flattened.indexOf('/')
            if (separator <= 0 || separator == flattened.lastIndex) return@any false

            val packageName = flattened.substring(0, separator).trim()
            val rawClassName = flattened.substring(separator + 1).trim()
            val className = if (rawClassName.startsWith('.')) packageName + rawClassName else rawClassName
            packageName == expectedPackage && className == expectedClass
        }
    }

    fun summary(context: Context): String {
        val state = snapshot(context)
        return when {
            state.accessibilityOverlay -> "إمكانية الوصول مفعّلة"
            state.drawOverlays -> "تراكب محدود مفعّل"
            else -> "إعداد الصلاحيات"
        }
    }
}
