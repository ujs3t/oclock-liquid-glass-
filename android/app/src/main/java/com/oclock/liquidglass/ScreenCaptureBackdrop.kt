package com.oclock.liquidglass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Volatile in-memory display sample used only after the user approves Android's MediaProjection
 * prompt. Frames are never written to storage or sent over the network.
 */
internal object ScreenCaptureBackdrop {
    data class Snapshot(val bitmap: Bitmap, val screenWidth: Int, val screenHeight: Int)

    val backdrop = LiquidGlassShaders.BackdropState()
    @Volatile private var current: Snapshot? = null
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var freezeCount = 0

    val isFrozen: Boolean get() = freezeCount > 0

    @Synchronized fun freeze() { freezeCount++ }
    @Synchronized fun unfreeze() { freezeCount = (freezeCount - 1).coerceAtLeast(0) }

    fun snapshot(): Snapshot? = current?.takeUnless { it.bitmap.isRecycled }

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }

    fun publish(bitmap: Bitmap, screenWidth: Int, screenHeight: Int) {
        if (bitmap.isRecycled || screenWidth <= 0 || screenHeight <= 0) return
        current = Snapshot(bitmap, screenWidth, screenHeight)
        backdrop.updateScreenCapture(bitmap, screenWidth, screenHeight)
        mainHandler.post { listeners.forEach { listener -> runCatching(listener) } }
    }

    fun clear() {
        freezeCount = 0
        current = null
        backdrop.clearScreenCapture()
        mainHandler.post { listeners.forEach { listener -> runCatching(listener) } }
    }
}
