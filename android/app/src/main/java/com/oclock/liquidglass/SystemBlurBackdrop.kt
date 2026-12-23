package com.oclock.liquidglass

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Window
import android.view.WindowManager
import java.util.concurrent.Executor
import java.util.function.Consumer
import kotlin.math.roundToInt

/**
 * Live system window-blur strategy for the surfaces that float over other
 * apps (top notification banner, volume capsule) — v1.9.74.
 *
 * Instead of capturing the screen (MediaProjection consent + a frozen
 * snapshot), the hosting window asks SurfaceFlinger to frost whatever is
 * behind it directly: `Window.setBackgroundBlurRadius` confines the blur to
 * the window-background shape, so the real app pixels behind the banner/card
 * or capsule/pill arrive already blurred, current every frame, at zero
 * in-app rendering cost. The surfaces then paint only a translucent crystal
 * veil (see [FrostedGlassFallback]) over that live blur.
 *
 * Support is reported honestly by the platform (`isCrossWindowBlurEnabled`),
 * but it can flip at runtime (battery saver, video tunneling, developer
 * override), so listeners are notified on every change and the surfaces
 * re-resolve their frost tier immediately — falling back to capture /
 * wallpaper frost / synthetic frost (see [FrostedGlassFallback]) whenever
 * the system blur is off. The glass is therefore never empty.
 *
 * Only usable from real `Window`s (Dialogs): a bare `WindowManager.addView`
 * overlay has no `Window` object to carry the background-blur radius, and
 * `LayoutParams` exposes only whole-screen blur-behind. Both mechanisms are
 * requested anyway; background blur is the shape-clipped, live one.
 */
internal object SystemBlurBackdrop {
    @Volatile
    private var enabledCached: Boolean? = null

    @Volatile
    private var frameworkRegistered = false

    private val listeners = mutableListOf<(Boolean) -> Unit>()

    /**
     * True while the system is actively frosting live pixels behind windows
     * (API 31+ and the platform currently allows cross-window blur). Safe to
     * call every frame; the platform query is served from a cached flag that
     * the registered listener keeps current.
     */
    fun isEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        ensureRegistered(context)
        return enabledCached == true
    }

    /** Registers [listener] for live blur on/off changes (main thread). De-duplicated by instance. */
    fun addListener(context: Context, listener: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        ensureRegistered(context)
        synchronized(listeners) {
            if (listener !in listeners) listeners.add(listener)
        }
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    private fun ensureRegistered(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || frameworkRegistered) return
        frameworkRegistered = true
        try {
            val wm = context.applicationContext
                .getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            enabledCached = wm.isCrossWindowBlurEnabled()
            val executor = Executor { command ->
                Handler(Looper.getMainLooper()).post(command)
            }
            wm.addCrossWindowBlurEnabledListener(executor, Consumer { enabled ->
                enabledCached = enabled
                val snapshot = synchronized(listeners) { listeners.toList() }
                snapshot.forEach { it(enabled) }
            })
        } catch (_: Throwable) {
            // Registration failed: stay disabled; frost fallbacks cover the UI.
        }
    }

    /**
     * Turns a Dialog window into a shape-clipped frosted-glass surface:
     * [background] becomes the window background (its outline defines the
     * blur region and rounded corners) and the live background-blur radius is
     * applied. Call before `show()`.
     */
    fun applyToWindow(window: Window, radiusPx: Int, background: Drawable) {
        window.setBackgroundDrawable(background)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && radiusPx > 0) {
            try {
                window.setBackgroundBlurRadius(radiusPx)
            } catch (_: Throwable) {
                // OEM refused the radius; blur-behind/frost tiers still apply.
            }
        }
    }
}

/**
 * Transparent window-background drawable whose *outline* is a rounded rect
 * the host keeps glued to the floating card/pill ([updateRect] each frame).
 *
 * System background blur mimics the background drawable's bounds and rounded
 * corners, so this invisible shape — not the rectangular window — decides
 * where SurfaceFlinger frosts. The fill stays fully transparent: the blurred
 * app pixels themselves are the glass backdrop.
 */
internal class BlurWindowBackground(initialRadiusPx: Float) : Drawable() {
    private val target = RectF()
    private var radiusPx = initialRadiusPx.coerceAtLeast(0f)

    fun updateRect(rect: RectF, cornerRadiusPx: Float) {
        val r = cornerRadiusPx.coerceAtLeast(0f)
        if (rect.left == target.left && rect.top == target.top &&
            rect.right == target.right && rect.bottom == target.bottom && r == radiusPx
        ) {
            return
        }
        target.set(rect)
        radiusPx = r
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        // Intentionally transparent: the blur region comes from the outline.
    }

    override fun getOutline(outline: Outline) {
        if (target.width() > 1f && target.height() > 1f) {
            outline.setRoundRect(
                target.left.roundToInt(), target.top.roundToInt(),
                target.right.roundToInt(), target.bottom.roundToInt(),
                radiusPx
            )
            outline.alpha = 1f
        } else {
            super.getOutline(outline)
        }
    }

    override fun setAlpha(alpha: Int) {
        // Always fully transparent; alpha must never veil the live blur.
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        // No tint ever.
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
