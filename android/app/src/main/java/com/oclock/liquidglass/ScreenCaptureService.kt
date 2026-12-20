package com.oclock.liquidglass

import android.media.projection.MediaProjection
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat

/** Opt-in, session-only screen sampling. Android's projection consent dialog is always required. */
class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var outputBitmap: Bitmap? = null
    private var pixelBuffer: IntArray? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var lastFrameAtMs = 0L
    private var screenWidth = 0
    private var screenHeight = 0

    override fun onCreate() {
        super.onCreate()
        captureThread = HandlerThread("OClockScreenSample").also { it.start() }
        captureHandler = Handler(captureThread!!.looper)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection != null) return START_STICKY
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultData == null) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, buildNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData).also { p ->
                p.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        ScreenCaptureBackdrop.clear()
                        stopSelf()
                    }
                }, captureHandler)
            }
            startCapture()
            isRunning = true
            return START_STICKY
        } catch (_: Throwable) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
    }

    private fun startCapture() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels.coerceAtLeast(1)
        screenHeight = metrics.heightPixels.coerceAtLeast(1)
        // Half-resolution display sampling is enough for optical refraction and bounds RAM/CPU use.
        val sampleW = (screenWidth / 2).coerceAtLeast(1)
        val sampleH = (screenHeight / 2).coerceAtLeast(1)
        val density = metrics.densityDpi.coerceAtLeast(1)
        outputBitmap = Bitmap.createBitmap(sampleW, sampleH, Bitmap.Config.ARGB_8888)
        pixelBuffer = IntArray(sampleW * sampleH)
        reader = ImageReader.newInstance(sampleW, sampleH, PixelFormat.RGBA_8888, 2).also { imageReader ->
            imageReader.setOnImageAvailableListener(::onImageAvailable, captureHandler)
            virtualDisplay = projection?.createVirtualDisplay(
                "OClock approved live glass backdrop",
                sampleW,
                sampleH,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                captureHandler
            )
        }
        checkNotNull(virtualDisplay) { "Android did not create the approved display sample" }
    }

    private fun onImageAvailable(imageReader: ImageReader) {
        if (ScreenCaptureBackdrop.isFrozen) {
            imageReader.acquireLatestImage()?.close()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameAtMs < FRAME_INTERVAL_MS) {
            imageReader.acquireLatestImage()?.close()
            return
        }
        val image = try { imageReader.acquireLatestImage() } catch (_: Throwable) { null } ?: return
        try {
            val bitmap = outputBitmap?.takeUnless { it.isRecycled } ?: return
            val pixels = pixelBuffer ?: return
            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            if (pixelStride < 4 || rowStride < pixelStride * bitmap.width) return
            for (y in 0 until bitmap.height) {
                var offset = y * rowStride
                val rowEnd = y * bitmap.width
                for (x in 0 until bitmap.width) {
                    val r = buffer.get(offset).toInt() and 0xff
                    val g = buffer.get(offset + 1).toInt() and 0xff
                    val b = buffer.get(offset + 2).toInt() and 0xff
                    val a = buffer.get(offset + 3).toInt() and 0xff
                    pixels[rowEnd + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    offset += pixelStride
                }
            }
            bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            lastFrameAtMs = now
            ScreenCaptureBackdrop.publish(bitmap, screenWidth, screenHeight)
        } catch (_: Throwable) {
            // Device/OEM projection failures leave the existing glass fallback available.
        } finally {
            image.close()
        }
    }

    private fun buildNotification(): Notification {
        val stop = Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, REQUEST_STOP, stop, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_overlay_notification)
            .setContentTitle("خلفية Liquid Glass الحية")
            .setContentText("التقاط الشاشة مفعّل بإذنك؛ تُستخدم الإطارات في الذاكرة فقط")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "إيقاف الالتقاط", stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "خلفية Liquid Glass الحية", NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
    }

    override fun onDestroy() {
        isRunning = false
        ScreenCaptureBackdrop.clear()
        virtualDisplay?.release()
        virtualDisplay = null
        reader?.setOnImageAvailableListener(null, null)
        reader?.close()
        reader = null
        projection?.stop()
        projection = null
        outputBitmap?.recycle()
        outputBitmap = null
        pixelBuffer = null
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.oclock.liquidglass.action.START_SCREEN_SAMPLE"
        const val ACTION_STOP = "com.oclock.liquidglass.action.STOP_SCREEN_SAMPLE"
        private const val EXTRA_RESULT_CODE = "projection_result_code"
        private const val EXTRA_RESULT_DATA = "projection_result_data"
        private const val CHANNEL_ID = "oclock_live_glass_capture"
        private const val NOTIFICATION_ID = 4713
        private const val REQUEST_STOP = 4714
        private const val FRAME_INTERVAL_MS = 110L
        @Volatile var isRunning: Boolean = false
            private set

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ScreenCaptureService::class.java)) }
        }
    }
}
