package com.oclock.liquidglass

import java.util.Locale

internal enum class OverlayPanelKind { CONTROL_CENTER, NOTIFICATIONS }

/** Classifies only accessibility window metadata; it never reads another app's view hierarchy. */
internal object SystemUiWindowPolicy {
    private val settingsPackages = setOf(
        "com.android.settings",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller"
    )
    private val overviewPackages = setOf(
        "com.android.systemui",
        "com.android.launcher",
        "com.android.launcher2",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.miui.home",
        "com.mi.android.globallauncher",
        "com.sec.android.app.launcher",
        "net.oneplus.launcher",
        "com.oplus.launcher",
        "com.coloros.launcher",
        "com.realme.launcher",
        "com.motorola.launcher3",
        "com.sonymobile.home",
        "com.asus.launcher",
        "com.huawei.android.launcher",
        "com.oppo.launcher",
        "com.vivo.launcher",
        "com.transsion.hilauncher"
    )

    fun shouldSuppressOverlay(packageName: String, className: String, ownPackageName: String): Boolean {
        if (packageName == ownPackageName) return false
        if (packageName in settingsPackages) return true
        val classLower = className.lowercase(Locale.ROOT)
        if (packageName == "com.android.systemui" &&
            (classLower.contains("keyguard") || classLower.contains("lockscreen"))
        ) return true
        return packageName in overviewPackages &&
            (classLower.contains("recents") || classLower.contains("overview") || classLower.contains("quickstep"))
    }

    fun panelForSystemUiWindow(packageName: String, className: String): OverlayPanelKind? {
        if (packageName != "com.android.systemui") return null
        val cls = className.lowercase(Locale.ROOT)
        return when {
            cls.contains("quicksettings") || cls.contains("quick_settings") ||
                cls.contains("controlcenter") || cls.contains("control_center") ||
                cls.contains("qsfragment") || cls.contains("qscontainer") || cls.contains("qs_panel") ->
                OverlayPanelKind.CONTROL_CENTER
            cls.contains("notificationshade") || cls.contains("notification_shade") ||
                cls.contains("notificationpanel") || cls.contains("notification_panel") ||
                cls.contains("notificationstackscroll") || cls.contains("shadewindow") ||
                cls.contains("shade_window") || cls.contains("panelview") ->
                OverlayPanelKind.NOTIFICATIONS
            else -> null
        }
    }

    fun isRecognizedSystemPanel(packageName: String, className: String): Boolean {
        if (packageName != "com.android.systemui") return false
        val cls = className.lowercase(Locale.ROOT)
        return panelForSystemUiWindow(packageName, className) != null ||
            cls.contains("notification") || cls.contains("quicksettings") || cls.contains("qsfragment")
    }
}
