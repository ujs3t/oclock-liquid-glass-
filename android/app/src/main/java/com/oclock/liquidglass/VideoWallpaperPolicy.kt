package com.oclock.liquidglass

object VideoWallpaperPolicy {
    const val MAX_CLIP_MS = 5000L
    const val PLAY_WINDOW_MS = 10000L
    const val MAX_BYTES = 40L * 1024 * 1024
    const val SAMPLE_INTERVAL_MS = 250L
    fun accepts(durationMs: Long, width: Int, height: Int, bytes: Long): Boolean =
        durationMs in 1..MAX_CLIP_MS && bytes in 1..MAX_BYTES && width > 0 && height > 0 &&
            maxOf(width, height) <= 1920 && minOf(width, height) <= 1080
    fun shouldPlay(resumed: Boolean, interactive: Boolean, saver: Boolean, available: Boolean): Boolean =
        resumed && interactive && !saver && available
}
