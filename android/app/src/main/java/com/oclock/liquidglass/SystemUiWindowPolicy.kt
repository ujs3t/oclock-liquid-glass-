package com.oclock.liquidglass

import java.util.Locale

internal enum class OverlayPanelKind { CONTROL_CENTER, NOTIFICATIONS }

/** Classifies only accessibility window metadata; it never reads another app's view hierarchy. */
internal object SystemUiWindowPolicy {
    private val systemUiPackages = setOf("com.android.systemui", "com.transsion.systemui")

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

    fun isSystemUiPackage(packageName: String): Boolean = packageName in systemUiPackages

    fun shouldSuppressOverlay(packageName: String, className: String, ownPackageName: String): Boolean {
        if (packageName == ownPackageName) return false
        if (packageName in settingsPackages) return true
        val classLower = className.lowercase(Locale.ROOT)
        if (packageName in systemUiPackages &&
            (classLower.contains("keyguard") || classLower.contains("lockscreen"))
        ) return true
        return packageName in overviewPackages &&
            (classLower.contains("recents") || classLower.contains("overview") || classLower.contains("quickstep"))
    }

    fun panelForSystemUiWindow(packageName: String, className: String): OverlayPanelKind? {
        if (packageName !in systemUiPackages) return null
        val cls = className.lowercase(Locale.ROOT)
        // XOS/Transsion and OEM SystemUI builds do not always expose AOSP class names.
        // Prefer semantic tokens, including their compact/underscored variants.
        return when {
            cls.contains("notification") || cls.contains("notifshade") || cls.contains("shadewindow") ||
                cls.contains("shade_window") || cls.contains("panelview") -> OverlayPanelKind.NOTIFICATIONS
            cls.contains("quicksetting") || cls.contains("quick_settings") ||
                cls.contains("controlcenter") || cls.contains("control_center") ||
                cls.contains("qsfragment") || cls.contains("qscontainer") || cls.contains("qs_panel") ||
                cls.contains("quickpanel") || cls.contains("quick_panel") -> OverlayPanelKind.CONTROL_CENTER
            else -> null
        }
    }

    /**
     * v1.9.91: some OEM SystemUI builds report a panel whose class name matches nothing above,
     * so the native shade kept winning the pull. A SystemUI window that covers most of the
     * display proves it is a panel (heads-up notices and volume dialogs are small), so it is
     * mapped to OClock's Control Center instead of being ignored.
     */
    fun panelForCoveringSystemWindow(
        packageName: String,
        className: String,
        coversScreen: Boolean
    ): OverlayPanelKind? {
        if (!coversScreen || packageName !in systemUiPackages) return null
        val cls = className.lowercase(Locale.ROOT)
        // Full-screen SystemUI windows that are *not* a panel must keep their own behaviour.
        if (cls.contains("recents") || cls.contains("overview") || cls.contains("quickstep") ||
            cls.contains("keyguard") || cls.contains("lockscreen") || cls.contains("volume") ||
            cls.contains("statusbar") || cls.contains("dialog")
        ) return null
        return OverlayPanelKind.CONTROL_CENTER
    }

    fun isRecognizedSystemPanel(packageName: String, className: String): Boolean =
        packageName in systemUiPackages && panelForSystemUiWindow(packageName, className) != null
}
