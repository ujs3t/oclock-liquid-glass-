package com.oclock.liquidglass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import java.io.File
import kotlin.math.max

/** Silent, bounded hardware playback, then a static frame with the decoder released.
 * No wake locks, services, audio focus or indefinite looping. */
class VideoWallpaperView(context: Context, private val onFrame: (Bitmap) -> Unit,
    private val onFailure: () -> Unit) : FrameLayout(context), TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private val texture = TextureView(context)
    private val frozen = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var source: File? = null
    private var requested = false
    private var deadline = 0L
    private var videoW = 1
    private var videoH = 1
    private var hasFrame = false
    private var generation = 0
    private var frozenBitmap: Bitmap? = null
    private val finish = Runnable { stop(freeze = true) }
    private val sample = object : Runnable {
        override fun run() {
            if (player == null || !requested) return
            capture()?.let { onFrame(it) }
            main.postDelayed(this, if (android.os.Build.VERSION.SDK_INT >= 33) VideoWallpaperPolicy.SAMPLE_INTERVAL_MS else 500L)
        }
    }
    init {
        isClickable = false
        isFocusable = false
        texture.surfaceTextureListener = this
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(frozen, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        visibility = GONE
    }
    fun setPoster(bitmap: Bitmap, force: Boolean = false) {
        if (force || frozenBitmap == null) {
            frozenBitmap = bitmap
            frozen.setImageBitmap(bitmap)
        }
    }
    fun play(file: File) {
        if (requested && source == file) return
        stop(freeze = false)
        source = file
        requested = true
        visibility = VISIBLE
        frozen.visibility = VISIBLE
        texture.visibility = VISIBLE
        if (texture.isAvailable) prepare(texture.surfaceTexture ?: return)
    }
    private fun prepare(surfaceTexture: SurfaceTexture) {
        if (!requested || player != null) return
        val file = source ?: return
        val token = ++generation
        try {
            val mp = MediaPlayer()
            player = mp
            surface = Surface(surfaceTexture)
            mp.setSurface(surface)
            mp.setScreenOnWhilePlaying(false)
            mp.setDataSource(file.path)
            mp.setOnVideoSizeChangedListener { _, w, h -> videoW = max(1, w); videoH = max(1, h); crop() }
            mp.setOnPreparedListener {
                if (!requested || token != generation || player !== mp) return@setOnPreparedListener
                // Includes two loops of a five-second clip, or more loops of a shorter clip.
                try {
                    mp.setVolume(0f, 0f)
                    mp.isLooping = true
                    deadline = SystemClock.elapsedRealtime() + VideoWallpaperPolicy.PLAY_WINDOW_MS
                    mp.start()
                    main.postDelayed(finish, VideoWallpaperPolicy.PLAY_WINDOW_MS)
                } catch (_: Exception) { stop(freeze = false); onFailure() }
            }
            mp.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && token == generation) {
                    hasFrame = true
                    frozen.visibility = GONE
                    main.removeCallbacks(sample)
                    main.post(sample)
                }
                false
            }
            mp.setOnErrorListener { _, _, _ ->
                if (token == generation) { stop(freeze = false); onFailure() }
                true
            }
            mp.prepareAsync()
        } catch (_: Exception) { stop(freeze = false); onFailure() }
    }
    private fun crop() {
        if (width <= 0 || height <= 0) return
        val scale = max(width.toFloat() / videoW, height.toFloat() / videoH)
        texture.setTransform(Matrix().apply {
            setScale(videoW * scale / width, videoH * scale / height, width * 0.5f, height * 0.5f)
        })
    }
    private fun capture(): Bitmap? {
        if (!hasFrame || !texture.isAvailable || width < 1 || height < 1) return null
        return try {
            val w = 360
            val h = (height.toFloat() * w / width).toInt().coerceIn(1, 800)
            texture.getBitmap(w, h)
        } catch (_: Exception) { null }
    }
    fun stop(freeze: Boolean = true) {
        val frame = if (freeze) capture() else null
        requested = false
        deadline = 0L
        generation++
        main.removeCallbacks(finish)
        main.removeCallbacks(sample)
        player?.let { try { it.setOnErrorListener(null); it.release() } catch (_: Exception) {} }
        player = null
        surface?.release()
        surface = null
        hasFrame = false
        if (frame != null) {
            frozenBitmap = frame
            frozen.setImageBitmap(frame)
            onFrame(frame)
        } else frozen.setImageBitmap(frozenBitmap)
        frozen.visibility = VISIBLE
    }
    override fun onSurfaceTextureAvailable(s: SurfaceTexture, width: Int, height: Int) { crop(); if (requested) prepare(s) }
    override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, width: Int, height: Int) { crop() }
    override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { stop(freeze = false); return true }
    override fun onSurfaceTextureUpdated(s: SurfaceTexture) {
        // Hard monotonic deadline, independent of media duration/loop boundaries.
        if (requested && deadline > 0 && SystemClock.elapsedRealtime() >= deadline) stop(freeze = true)
    }
    override fun onDetachedFromWindow() { stop(freeze = false); super.onDetachedFromWindow() }
}
