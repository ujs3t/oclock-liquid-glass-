package com.oclock.liquidglass

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.view.View
import android.view.WindowManager

/** Resolves and encapsulates the platform window manager/type used by OClock's system overlays. */
internal class OverlayWindowHost private constructor(
    private val windowManager: WindowManager,
    private val windowType: Int,
    val isAccessibility: Boolean
) {
    fun matches(other: OverlayWindowHost?): Boolean =
        other != null && windowManager === other.windowManager && windowType == other.windowType

    fun layoutParams(width: Int, height: Int, flags: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(width, height, windowType, flags, PixelFormat.TRANSLUCENT).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    fun add(view: View, params: WindowManager.LayoutParams): Boolean = try {
        windowManager.addView(view, params)
        true
    } catch (_: Throwable) {
        false
    }

    fun update(view: View, params: WindowManager.LayoutParams) {
        windowManager.updateViewLayout(view, params)
    }

    fun remove(view: View) {
        try { windowManager.removeViewImmediate(view) } catch (_: Throwable) {}
    }

    companion object {
        fun resolve(context: Context): OverlayWindowHost? {
            val accessibilityManager = SystemUiGuardService.overlayWindowManager()
            if (accessibilityManager != null) {
                return OverlayWindowHost(
                    windowManager = accessibilityManager,
                    windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    isAccessibility = true
                )
            }

            val permissions = SystemOverlayPermissionPolicy.snapshot(context)
            if (!permissions.drawOverlays) return null
            val appManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
            return OverlayWindowHost(
                windowManager = appManager,
                windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                isAccessibility = false
            )
        }
    }
}
