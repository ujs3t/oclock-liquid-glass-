package com.oclock.liquidglass

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class CameraOverlayView(
    context: Context,
    private val perf: PerfMonitor = PerfMonitor(context),
    private val onRequestPermission: (() -> Unit)? = null,
    private val onShutterFired: (() -> Unit)? = null,
    private val onClosed: (() -> Unit)? = null
) : FrameLayout(context) {

    var onClose: (() -> Unit)? = null
    var onUsePhotoAsWallpaper: ((Bitmap) -> Unit)? = null
    var isOpen: Boolean = false
        private set
    private var waitingForPermission = false

    private val dens = resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val settings = CameraSettingsStore(context)
    private val cameraBackdrop = LiquidGlassShaders.BackdropState()
    private val engine: PhotonicCameraEngine

    // Ping-pong offscreen buffers for zero-GC live Liquid Glass backdrop sampling
    private val sampleW = 108
    private val sampleH = 192
    private val vfSampleW = 96
    private val vfSampleH = 128
    private var rawVfBmp: Bitmap = Bitmap.createBitmap(vfSampleW, vfSampleH, Bitmap.Config.ARGB_8888)
    private val blurFrames = arrayOf(
        Bitmap.createBitmap(sampleW, sampleH, Bitmap.Config.ARGB_8888),
        Bitmap.createBitmap(sampleW, sampleH, Bitmap.Config.ARGB_8888)
    )
    private var pingCanvas = arrayOf(Canvas(blurFrames[0]), Canvas(blurFrames[1]))
    private var frameParity = 0
    private val blurSrcFrame = Bitmap.createBitmap(sampleW, sampleH, Bitmap.Config.ARGB_8888)
    private val blurSrcCanvas = Canvas(blurSrcFrame)
    private val histBins = IntArray(256)

    // UI Views
    private val viewfinderStage: FrameLayout
    private val textureView: TextureView
    private val gridOverlay: RuleOfThirdsOverlay
    private val focusReticle: FocusReticleOverlay
    private val flashVeil: View
    private val timerText: TextView

    private val closeBtn: CameraGlassCircleBtn
    private val formatPill: CameraFormatPillView
    private val topCluster: CameraTopActionCluster
    private val statusBadge: TextView
    private val histogramView: CameraHistogramView

    private val macroBtn: CameraGlassCircleBtn
    private val zoomPill: CameraZoomPillView
    private val proBtn: CameraGlassCircleBtn

    private val proPanelWrap: LinearLayout
    private val dialRuler: CameraDialRulerView
    private val telemetryBar: CameraTelemetryBarView

    private val controlsDrawer: CameraControlsDrawerView

    private val thumbCard: FrameLayout
    private val thumbImage: ImageView
    private val shutterBtn: CameraShutterButtonView
    private val flipBtn: CameraGlassCircleBtn
    private val modeBar: CameraModeBarView

    private val photoViewer: CameraPhotoViewerOverlay

    private var activeSurfaceTexture: SurfaceTexture? = null
    private var isCameraRunning = false
    private var pendingAutoShoot = false
    private var isCapturing = false
    private var latestRecord: CapturedPhotoRecord? = null
    private var lastLoadedGalleryUri: Uri? = null
    private var latestPreviewSize: Size? = null
    private var latestFrontFacing = false
    private var latestZoom = 1.0f
    private var countdownRemaining = 0
    private var currentActiveParam = "EV"
    private var topSafePx = (40f * dens).roundToInt()

    private val backdropTicker = object : Runnable {
        override fun run() {
            if (!isCameraRunning || visibility != VISIBLE) return
            sampleLiveGlassBackdrop()
            val delayMs = if (controlsDrawer.isDrawerOpen || proPanelWrap.visibility == VISIBLE || histogramView.visibility == VISIBLE) 55L else 85L
            mainHandler.postDelayed(this, delayMs)
        }
    }

    init {
        visibility = GONE
        setBackgroundColor(0xFF040507.toInt())
        isClickable = true
        isFocusable = true
        clipChildren = false
        clipToPadding = false
        seedNeutralBackdrop(max(360, resources.displayMetrics.widthPixels), max(640, resources.displayMetrics.heightPixels))

        engine = PhotonicCameraEngine(
            context = context,
            onPreviewReady = { previewSz, isFront, lenses ->
                latestPreviewSize = previewSz
                latestFrontFacing = isFront
                latestZoom = engine.telemetry.zoomFactor
                zoomPill.setOptions(lenses, latestZoom)
                updateTextureTransform(previewSz.width, previewSz.height)
                applyLiveStyleFilter()
                if (pendingAutoShoot) {
                    pendingAutoShoot = false
                    mainHandler.postDelayed({ if (isCameraRunning && isOpen) triggerShutter() }, 260L)
                }
            },
            onTelemetryUpdate = { tele ->
                latestZoom = tele.zoomFactor
                zoomPill.updateZoom(tele.zoomFactor)
                telemetryBar.updateTelemetry(tele)
            },
            onCaptureStarted = {
                isCapturing = true
                shutterBtn.setProcessing(true)
            },
            onCaptureSaved = { rec ->
                isCapturing = false
                shutterBtn.setProcessing(false)
                latestRecord = rec
                thumbImage.setImageBitmap(rec.thumbBmp)
                thumbCard.animate().scaleX(1.12f).scaleY(1.12f).setDuration(140L).withEndAction {
                    thumbCard.animate().scaleX(1f).scaleY(1f).setDuration(260L).setInterpolator(OvershootInterpolator(1.6f)).start()
                }.start()
                val note = if (rec.aiApplied && rec.aiSummary.isNotBlank()) {
                    "تم الحفظ • ${rec.aiSummary}"
                } else if (rec.aiApplied) {
                    "تم الحفظ • Photonic ${rec.framesFused}x AI"
                } else {
                    "تم الحفظ"
                }
                showTransientStatus(note)
            },
            onError = { err ->
                isCapturing = false
                shutterBtn.setProcessing(false)
                showTransientStatus(err)
            }
        )
        engine.settings = settings

        // 1) Viewfinder Stage (clips neatly to 4:3 / 1:1 / 16:9 with iOS corner curvature)
        viewfinderStage = object : FrameLayout(context) {
            override fun dispatchDraw(canvas: Canvas) {
                super.dispatchDraw(canvas)
            }
        }.apply {
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    val r = if (settings.aspect == CameraAspect.RATIO_16_9) 0f else 22f * dens
                    o.setRoundRect(0, 0, v.width, v.height, r)
                }
            }
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        textureView = TextureView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    activeSurfaceTexture = st
                    if (isCameraRunning) {
                        engine.start(st)
                    }
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    val ps = latestPreviewSize
                    if (ps != null) updateTextureTransform(ps.width, ps.height)
                }
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    activeSurfaceTexture = null
                    return true
                }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        viewfinderStage.addView(textureView)

        gridOverlay = RuleOfThirdsOverlay(context).apply {
            visibility = if (settings.gridEnabled) View.VISIBLE else View.GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        viewfinderStage.addView(gridOverlay)

        focusReticle = FocusReticleOverlay(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        viewfinderStage.addView(focusReticle)

        flashVeil = View(context).apply {
            setBackgroundColor(Color.WHITE)
            alpha = 0f
            visibility = GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        viewfinderStage.addView(flashVeil)

        // Histogram floating at top-center of viewfinder (Image 1)
        histogramView = CameraHistogramView(context, cameraBackdrop, perf).apply {
            hostViewProvider = { this@CameraOverlayView }
            visibility = if (settings.histogramEnabled || settings.mode == CameraMode.PRO) VISIBLE else GONE
            layoutParams = LayoutParams((124f * dens).roundToInt(), (56f * dens).roundToInt(), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = (14f * dens).roundToInt()
            }
        }
        viewfinderStage.addView(histogramView)

        // Subtle status pill inside viewfinder top-center (hidden when histogram is visible)
        statusBadge = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding((11f * dens).roundToInt(), (4f * dens).roundToInt(), (11f * dens).roundToInt(), (4f * dens).roundToInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 999f
                setColor(Color.argb(120, 12, 14, 20))
                setStroke((0.6f * dens).roundToInt(), Color.argb(80, 255, 255, 255))
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = (14f * dens).roundToInt()
            }
        }
        viewfinderStage.addView(statusBadge)

        // Timer countdown centered text
        timerText = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 72f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(18f, 0f, 4f, Color.argb(180, 0, 0, 0))
            visibility = GONE
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        viewfinderStage.addView(timerText)

        // Viewfinder touch: tap-to-focus + vertical EV drag + pinch-to-zoom + swipe left/right mode switch
        attachViewfinderGestures()
        addView(viewfinderStage)

        // 2) Top Bar (Image 3 layout: Close + Format Pill on Left, 3-Icon Glass Capsule on Right)
        val topBar = FrameLayout(context).apply {
            layoutDirection = LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP)
        }
        val topLeftRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL)
        }
        closeBtn = CameraGlassCircleBtn(context, "close", cameraBackdrop, perf) {
            closeCamera()
        }.apply {
            hostViewProvider = { this@CameraOverlayView }
            val sz = (36f * dens).roundToInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (8f * dens).roundToInt() }
        }
        formatPill = CameraFormatPillView(context, cameraBackdrop, perf) {
            cycleFormatQuick()
        }.apply {
            hostViewProvider = { this@CameraOverlayView }
            layoutParams = LinearLayout.LayoutParams((92f * dens).roundToInt(), (36f * dens).roundToInt())
        }
        topLeftRow.addView(closeBtn)
        topLeftRow.addView(formatPill)

        topCluster = CameraTopActionCluster(
            context = context,
            backdrop = cameraBackdrop,
            perf = perf,
            onToggleAi = {
                settings.aiEnabled = !settings.aiEnabled
                settings.save()
                syncAllUiState()
                showTransientStatus(if (settings.aiEnabled) "Photonic AI HDR مفعّل" else "وضع حساس طبيعي")
            },
            onToggleFlash = {
                settings.flash = CameraFlashMode.entries[(settings.flash.ordinal + 1) % CameraFlashMode.entries.size]
                settings.save()
                engine.refreshPreviewSettings()
                syncAllUiState()
                showTransientStatus("الفلاش: ${settings.flash.label}")
            },
            onToggleDrawer = {
                if (controlsDrawer.isDrawerOpen) controlsDrawer.close() else controlsDrawer.open()
                topCluster.drawerOpen = controlsDrawer.isDrawerOpen
            }
        ).apply {
            hostViewProvider = { this@CameraOverlayView }
            layoutParams = LayoutParams((124f * dens).roundToInt(), (36f * dens).roundToInt(), Gravity.END or Gravity.CENTER_VERTICAL)
        }
        topBar.addView(topLeftRow)
        topBar.addView(topCluster)
        addView(topBar)

        // 3) Bottom Control Deck (Over-Viewfinder Zoom Row -> Pro Strip -> Shutter Row -> Mode Bar)
        val bottomDeck = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        }

        // Row A: Macro [🌷] --- Zoom Pill [.5 1x 2 4 8] --- Pro [📊]
        val zoomRow = FrameLayout(context).apply {
            layoutDirection = LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            setPadding((18f * dens).roundToInt(), 0, (18f * dens).roundToInt(), (10f * dens).roundToInt())
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        macroBtn = CameraGlassCircleBtn(context, "macro", cameraBackdrop, perf) {
            settings.macroEnabled = !settings.macroEnabled
            if (settings.macroEnabled) {
                engine.setManualFocus(max(0.5f, engine.telemetry.minFocusDist * 0.94f))
                showTransientStatus("وضع الماكرو القريب")
            } else {
                engine.setManualFocus(null)
                showTransientStatus("تركيز تلقائي")
            }
            settings.save()
            syncAllUiState()
        }.apply {
            hostViewProvider = { this@CameraOverlayView }
            val sz = (38f * dens).roundToInt()
            layoutParams = LayoutParams(sz, sz, Gravity.START or Gravity.CENTER_VERTICAL)
        }
        zoomPill = CameraZoomPillView(context, cameraBackdrop, perf) { opt ->
            hapticTick()
            engine.selectLens(opt)
        }.apply {
            hostViewProvider = { this@CameraOverlayView }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        proBtn = CameraGlassCircleBtn(context, "pro", cameraBackdrop, perf) {
            settings.proTelemetryOpen = !settings.proTelemetryOpen
            settings.save()
            syncAllUiState()
        }.apply {
            hostViewProvider = { this@CameraOverlayView }
            val sz = (38f * dens).roundToInt()
            layoutParams = LayoutParams(sz, sz, Gravity.END or Gravity.CENTER_VERTICAL)
        }
        zoomRow.addView(macroBtn)
        zoomRow.addView(zoomPill)
        zoomRow.addView(proBtn)
        bottomDeck.addView(zoomRow)

        // Row B: Pro Precision Strip (Halide Dial Ruler + Telemetry ISO/SS/EV/MF/WB)
        proPanelWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(180, 6, 8, 12))
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (8f * dens).roundToInt()
            }
        }
        dialRuler = CameraDialRulerView(
            context = context,
            onFractionChanged = { f -> applyRulerFraction(f) },
            onDoubleTapReset = { resetActiveParamToAuto() },
            onHapticTick = { hapticTick() }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (38f * dens).roundToInt())
        }
        telemetryBar = CameraTelemetryBarView(context) { param ->
            if (currentActiveParam == param) {
                resetActiveParamToAuto()
            } else {
                currentActiveParam = param
                syncDialFromTelemetry()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        proPanelWrap.addView(dialRuler)
        proPanelWrap.addView(telemetryBar)
        bottomDeck.addView(proPanelWrap)

        // Row C: Gallery Thumbnail --- Shutter --- Flip Camera
        val shutterRow = FrameLayout(context).apply {
            layoutDirection = LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            setPadding((28f * dens).roundToInt(), (4f * dens).roundToInt(), (28f * dens).roundToInt(), (12f * dens).roundToInt())
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        thumbCard = FrameLayout(context).apply {
            val sz = (50f * dens).roundToInt()
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, 14f * dens)
                }
            }
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 14f * dens
                setColor(Color.argb(95, 28, 32, 42))
                setStroke((1.3f * dens).roundToInt(), Color.argb(150, 255, 255, 255))
            }
            layoutParams = LayoutParams(sz, sz, Gravity.START or Gravity.CENTER_VERTICAL)
            setOnClickListener { openLatestInViewer() }
        }
        thumbImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        thumbCard.addView(thumbImage)

        shutterBtn = CameraShutterButtonView(context) {
            triggerShutter()
        }.apply {
            val sz = (76f * dens).roundToInt()
            layoutParams = LayoutParams(sz, sz, Gravity.CENTER)
        }

        flipBtn = CameraGlassCircleBtn(context, "flip", cameraBackdrop, perf) {
            hapticTick()
            engine.flipCamera()
            showTransientStatus(if (!latestFrontFacing) "الكاميرا الأمامية" else "الكاميرا الخلفية")
        }.apply {
            hostViewProvider = { this@CameraOverlayView }
            val sz = (48f * dens).roundToInt()
            layoutParams = LayoutParams(sz, sz, Gravity.END or Gravity.CENTER_VERTICAL)
        }
        shutterRow.addView(thumbCard)
        shutterRow.addView(shutterBtn)
        shutterRow.addView(flipBtn)
        bottomDeck.addView(shutterRow)

        // Row D: Floating Mode Bar (NIGHT • PORTRAIT • PHOTO • PRO)
        modeBar = CameraModeBarView(context, cameraBackdrop, perf) { mode ->
            hapticTick()
            settings.mode = mode
            if (mode == CameraMode.PRO) settings.proTelemetryOpen = true
            settings.save()
            engine.refreshPreviewSettings()
            syncAllUiState()
        }.apply {
            hostViewProvider = { this@CameraOverlayView }
            layoutParams = LinearLayout.LayoutParams((288f * dens).roundToInt(), (42f * dens).roundToInt()).apply {
                bottomMargin = (20f * dens).roundToInt()
            }
        }
        bottomDeck.addView(modeBar)
        addView(bottomDeck)

        // 4) Expandable Liquid Glass Controls Drawer (Image 2 floating sheet)
        controlsDrawer = CameraControlsDrawerView(
            context = context,
            backdrop = cameraBackdrop,
            perf = perf,
            onStateChanged = {
                engine.refreshPreviewSettings()
                syncAllUiState()
            },
            onFormatChanged = {
                if (isCameraRunning) {
                    engine.onFormatChanged()
                }
            },
            onRequestClose = {
                controlsDrawer.close()
                topCluster.drawerOpen = false
            }
        ).apply {
            hostViewProvider = { this@CameraOverlayView }
            bindSettings(settings)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                leftMargin = (14f * dens).roundToInt()
                rightMargin = (14f * dens).roundToInt()
                bottomMargin = (146f * dens).roundToInt()
            }
        }
        addView(controlsDrawer)

        // 5) Fullscreen Photo Viewer Overlay with Before/After Compare
        photoViewer = CameraPhotoViewerOverlay(
            context = context,
            backdrop = cameraBackdrop,
            perf = perf,
            onShare = { rec -> shareRecord(rec) },
            onSetWallpaper = { rec ->
                onUsePhotoAsWallpaper?.invoke(rec.enhancedPreviewBmp)
                closeCamera()
            },
            onDelete = { rec -> deleteRecord(rec) },
            onClosed = {}
        ).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(photoViewer)

        // WindowInsets listener to clear punch-hole & navigation bar cleanly
        setOnApplyWindowInsetsListener { _, insets ->
            val top = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()).top
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetTop
            }
            val bot = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            }
            topSafePx = max((36f * dens).roundToInt(), top + (8f * dens).roundToInt())
            topBar.setPadding((14f * dens).roundToInt(), topSafePx, (14f * dens).roundToInt(), (8f * dens).roundToInt())
            bottomDeck.setPadding(0, 0, 0, bot + (6f * dens).roundToInt())
            layoutViewfinderForAspect()
            insets
        }

        syncAllUiState()
    }

    fun open(autoShoot: Boolean = false) {
        if (isOpen && visibility == VISIBLE) return
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            pendingAutoShoot = autoShoot
            waitingForPermission = true
            onRequestPermission?.invoke()
            return
        }
        waitingForPermission = false
        isOpen = true
        visibility = VISIBLE
        alpha = 0f
        scaleX = 0.94f
        scaleY = 0.94f
        animate().cancel()
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240L).setInterpolator(DecelerateInterpolator()).start()
        startPreview(autoShoot)
    }

    fun onPermissionResult(granted: Boolean) {
        if (!waitingForPermission && !isOpen) return
        waitingForPermission = false
        if (granted) {
            open(pendingAutoShoot)
        } else {
            Toast.makeText(context, "يرجى السماح بصلاحية الكاميرا لتشغيل التصوير", Toast.LENGTH_SHORT).show()
            close()
        }
    }

    fun startPreview(autoShoot: Boolean = false) {
        pendingAutoShoot = autoShoot
        isCameraRunning = true
        layoutViewfinderForAspect()
        loadLatestGalleryThumbAsync()
        val st = textureView.surfaceTexture
        if (textureView.isAvailable && st != null) {
            activeSurfaceTexture = st
            engine.start(st)
        }
        mainHandler.removeCallbacks(backdropTicker)
        mainHandler.postDelayed(backdropTicker, 120L)
    }

    fun stopPreview() {
        isCameraRunning = false
        pendingAutoShoot = false
        countdownRemaining = 0
        timerText.visibility = GONE
        mainHandler.removeCallbacks(backdropTicker)
        engine.stop()
    }

    fun close() {
        stopPreview()
        if (photoViewer.isOpen) photoViewer.close()
        if (controlsDrawer.isDrawerOpen) {
            controlsDrawer.close()
            topCluster.drawerOpen = false
        }
        val wasOpen = isOpen || visibility == VISIBLE
        isOpen = false
        if (!wasOpen) return
        animate().cancel()
        animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(180L).withEndAction {
            visibility = GONE
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            onClosed?.invoke()
            onClose?.invoke()
        }.start()
    }

    fun handleBack(): Boolean {
        if (photoViewer.isOpen) {
            photoViewer.close()
            return true
        }
        if (controlsDrawer.isDrawerOpen) {
            controlsDrawer.close()
            topCluster.drawerOpen = false
            return true
        }
        if (isOpen || visibility == VISIBLE) {
            close()
            return true
        }
        return false
    }

    private fun closeCamera() {
        close()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutViewfinderForAspect()
        cameraBackdrop.updateBlurredBackdrop(blurFrames[frameParity], max(1, w), max(1, h), 1f)
    }

    private fun layoutViewfinderForAspect() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val lp = viewfinderStage.layoutParams as LayoutParams
        when (settings.aspect) {
            CameraAspect.RATIO_16_9 -> {
                lp.width = w
                lp.height = h
                lp.topMargin = 0
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
            CameraAspect.RATIO_4_3 -> {
                val targetH = min(h - topSafePx - (16f * dens).roundToInt(), ((w * 4f) / 3f).roundToInt())
                lp.width = w
                lp.height = max(200, targetH)
                lp.topMargin = topSafePx + (46f * dens).roundToInt()
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
            CameraAspect.RATIO_1_1 -> {
                lp.width = w
                lp.height = w
                lp.topMargin = topSafePx + (64f * dens).roundToInt()
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
        }
        viewfinderStage.layoutParams = lp
        viewfinderStage.invalidateOutline()
        if (textureView.isAvailable) {
            textureView.post {
                val ps = latestPreviewSize
                if (ps != null) updateTextureTransform(ps.width, ps.height)
            }
        }
    }

    private fun updateTextureTransform(previewW: Int, previewH: Int) {
        val vw = viewfinderStage.width.toFloat()
        val vh = viewfinderStage.height.toFloat()
        if (vw <= 1f || vh <= 1f || previewW <= 0 || previewH <= 0) return

        // Camera2 sensor outputs landscape buffer (previewW > previewH) while View is portrait
        val bufW = previewH.toFloat()
        val bufH = previewW.toFloat()
        val scale = max(vw / bufW, vh / bufH)
        val sx = (bufW * scale) / vw
        val sy = (bufH * scale) / vh

        val m = Matrix()
        m.setScale(sx, sy, vw * 0.5f, vh * 0.5f)
        textureView.setTransform(m)
    }

    private fun applyLiveStyleFilter() {
        if (Build.VERSION.SDK_INT < 31) return
        val cm = ColorMatrix()
        when (settings.style) {
            PhotographicStyle.STANDARD -> {}
            PhotographicStyle.RICH_CONTRAST -> {
                cm.setScale(1.06f, 1.05f, 1.04f, 1f)
            }
            PhotographicStyle.VIBRANT -> {
                cm.setSaturation(1.22f)
            }
            PhotographicStyle.WARM -> {
                cm.setScale(1.07f, 1.01f, 0.92f, 1f)
            }
            PhotographicStyle.COOL -> {
                cm.setScale(0.95f, 1.00f, 1.07f, 1f)
            }
            PhotographicStyle.MONO -> {
                cm.setSaturation(0f)
            }
        }
        if (settings.style == PhotographicStyle.STANDARD) {
            textureView.setRenderEffect(null)
        } else {
            textureView.setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm)))
        }
    }

    private fun syncAllUiState() {
        formatPill.updateState(settings.format, settings.aiEnabled)
        topCluster.aiEnabled = settings.aiEnabled
        topCluster.flashMode = settings.flash
        topCluster.drawerOpen = controlsDrawer.isDrawerOpen
        modeBar.setMode(settings.mode, notify = false)
        gridOverlay.visibility = if (settings.gridEnabled) VISIBLE else GONE
        macroBtn.isActive = settings.macroEnabled

        val showPro = settings.proTelemetryOpen || settings.mode == CameraMode.PRO
        proBtn.isActive = showPro
        proPanelWrap.visibility = if (showPro) VISIBLE else GONE
        val showHist = settings.histogramEnabled || settings.mode == CameraMode.PRO
        histogramView.visibility = if (showHist) VISIBLE else GONE
        statusBadge.visibility = if (showHist) GONE else VISIBLE
        if (!showHist) {
            statusBadge.text = when (settings.mode) {
                CameraMode.NIGHT -> "NIGHT SIGHT • AI"
                CameraMode.PORTRAIT -> "PORTRAIT • f/2.0"
                CameraMode.PHOTO -> if (settings.aiEnabled) "PHOTONIC AI • ${settings.style.arTitle}" else settings.style.arTitle
                CameraMode.PRO -> "PRO RAW"
            }
        }
        controlsDrawer.syncTiles()
        layoutViewfinderForAspect()
        applyLiveStyleFilter()
        syncDialFromTelemetry()
    }

    private fun cycleFormatQuick() {
        hapticTick()
        settings.format = CameraFormat.entries[(settings.format.ordinal + 1) % CameraFormat.entries.size]
        settings.save()
        syncAllUiState()
        if (isCameraRunning) {
            engine.onFormatChanged()
        }
        showTransientStatus("صيغة الالتقاط: ${settings.format.badge} ${settings.format.sub}")
    }

    private fun triggerShutter() {
        if (isCapturing) return
        if (controlsDrawer.isDrawerOpen) {
            controlsDrawer.close()
            topCluster.drawerOpen = false
        }
        hapticTick(strong = true)
        val delaySec = settings.timerSec
        if (delaySec > 0 && countdownRemaining == 0) {
            countdownRemaining = delaySec
            runCountdownStep()
            return
        }
        fireCaptureNow()
    }

    private fun runCountdownStep() {
        if (!isCameraRunning) {
            countdownRemaining = 0
            timerText.visibility = GONE
            return
        }
        if (countdownRemaining <= 0) {
            timerText.visibility = GONE
            fireCaptureNow()
            return
        }
        timerText.text = countdownRemaining.toString()
        timerText.visibility = VISIBLE
        timerText.scaleX = 1.3f
        timerText.scaleY = 1.3f
        timerText.animate().scaleX(1f).scaleY(1f).setDuration(320L).setInterpolator(DecelerateInterpolator()).start()
        hapticTick()
        countdownRemaining--
        mainHandler.postDelayed({ runCountdownStep() }, 1000L)
    }

    private fun fireCaptureNow() {
        // Quick shutter blink feedback
        onShutterFired?.invoke()
        flashVeil.visibility = VISIBLE
        flashVeil.alpha = 0.72f
        flashVeil.animate().alpha(0f).setDuration(150L).withEndAction { flashVeil.visibility = GONE }.start()
        engine.capturePhoto()
    }

    private fun applyRulerFraction(f: Float) {
        val t = engine.telemetry
        when (currentActiveParam) {
            "MF" -> {
                val dist = (1f - f.coerceIn(0f, 1f)) * max(1f, t.minFocusDist)
                engine.setManualFocus(dist)
            }
            "EV" -> {
                val steps = (t.minEv + f.coerceIn(0f, 1f) * (t.maxEv - t.minEv)).roundToInt()
                engine.setManualEvSteps(steps)
            }
            "ISO" -> {
                val lo = max(25, t.minIso).toDouble()
                val hi = max(lo * 1.1, t.maxIso.toDouble())
                val iso = (lo * (hi / lo).pow(f.coerceIn(0f, 1f).toDouble())).roundToInt()
                engine.setManualIso(iso)
                if (t.manualShutterNs == null) engine.setManualShutter(t.shutterNs)
            }
            "SS" -> {
                val lo = max(100_000L, t.minShutterNs).toDouble()
                val hi = min(500_000_000.0, max(lo * 2.0, t.maxShutterNs.toDouble()))
                val ns = (lo * (hi / lo).pow(f.coerceIn(0f, 1f).toDouble())).toLong()
                engine.setManualShutter(ns)
                if (t.manualIso == null) engine.setManualIso(t.iso)
            }
            "WB" -> {
                val k = (2600 + f.coerceIn(0f, 1f) * (8000 - 2600)).roundToInt()
                engine.setManualWb(k)
            }
        }
    }

    private fun resetActiveParamToAuto() {
        when (currentActiveParam) {
            "MF" -> engine.setManualFocus(null)
            "EV" -> engine.setManualEvSteps(0)
            "ISO", "SS" -> {
                engine.setManualIso(null)
                engine.setManualShutter(null)
            }
            "WB" -> engine.setManualWb(null)
        }
        dialRuler.setFraction(0.5f)
        showTransientStatus("$currentActiveParam: تلقائي (AUTO)")
    }

    private fun syncDialFromTelemetry() {
        val t = engine.telemetry
        dialRuler.accentColor = when (currentActiveParam) {
            "EV" -> 0xFFFFD60A.toInt()
            else -> 0xFF34D399.toInt()
        }
        val f = when (currentActiveParam) {
            "MF" -> {
                val dist = t.manualFocusDist ?: t.focusDist
                1f - (dist / max(1f, t.minFocusDist)).coerceIn(0f, 1f)
            }
            "EV" -> {
                val span = max(1f, (t.maxEv - t.minEv).toFloat())
                val curSteps = t.evDisplay / max(0.05f, t.evStep)
                ((curSteps - t.minEv) / span).coerceIn(0f, 1f)
            }
            "WB" -> {
                val k = (t.manualWbKelvin ?: t.wbKelvin).toFloat()
                ((k - 2600f) / (8000f - 2600f)).coerceIn(0f, 1f)
            }
            else -> 0.5f
        }
        dialRuler.setFraction(f)
    }

    private fun showTransientStatus(msg: String) {
        statusBadge.text = msg
        statusBadge.visibility = VISIBLE
        statusBadge.alpha = 1f
        statusBadge.removeCallbacks(hideStatusIfHist)
        if (histogramView.visibility == VISIBLE) {
            statusBadge.postDelayed(hideStatusIfHist, 1600L)
        }
    }

    private val hideStatusIfHist = Runnable {
        if (histogramView.visibility == VISIBLE) {
            statusBadge.animate().alpha(0f).setDuration(200L).withEndAction {
                if (histogramView.visibility == VISIBLE) statusBadge.visibility = GONE
            }.start()
        }
    }

    private fun sampleLiveGlassBackdrop() {
        val w = width
        val h = height
        if (w <= 4 || h <= 4 || !textureView.isAvailable) return
        val got = try { textureView.getBitmap(rawVfBmp) } catch (_: Throwable) { null } ?: return

        if (histogramView.visibility == VISIBLE) {
            NativeGlass.computeHistogram(got, histBins)
            histogramView.updateBins(histBins)
        }

        // Composite viewfinder sample at exact spatial location inside full-overlay 108x192 buffer
        blurSrcCanvas.drawColor(0xFF06070B.toInt())
        val sx = sampleW.toFloat() / w
        val sy = sampleH.toFloat() / h
        val l = viewfinderStage.left * sx
        val t = viewfinderStage.top * sy
        val r = viewfinderStage.right * sx
        val b = viewfinderStage.bottom * sy
        val dst = android.graphics.RectF(l, t, r, b)
        blurSrcCanvas.drawBitmap(got, null, dst, null)

        frameParity = frameParity xor 1
        val targetBlur = blurFrames[frameParity]
        NativeGlass.blurRgbaBitmap(blurSrcFrame, targetBlur, 7)
        cameraBackdrop.updateBlurredBackdrop(targetBlur, w, h, 1f)

        formatPill.invalidate()
        topCluster.invalidate()
        closeBtn.invalidate()
        zoomPill.invalidate()
        macroBtn.invalidate()
        proBtn.invalidate()
        flipBtn.invalidate()
        modeBar.invalidate()
        if (histogramView.visibility == VISIBLE) histogramView.invalidate()
        if (controlsDrawer.isDrawerOpen) controlsDrawer.invalidate()
    }

    private fun seedNeutralBackdrop(w: Int, h: Int) {
        val c = pingCanvas[0]
        c.drawColor(0xFF141822.toInt())
        cameraBackdrop.updateBlurredBackdrop(blurFrames[0], w, h, 1f)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachViewfinderGestures() {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var isEvDrag = false
        var startEvFrac = 0.5f
        var baseZoomOnPinch = 1f

        val scaleDet = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                baseZoomOnPinch = latestZoom
                return true
            }
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                engine.setPinchZoom(baseZoomOnPinch * detector.scaleFactor)
                return true
            }
        })

        viewfinderStage.setOnTouchListener { _, ev ->
            scaleDet.onTouchEvent(ev)
            if (scaleDet.isInProgress) return@setOnTouchListener true
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    isEvDrag = false
                    val t = engine.telemetry
                    val span = max(1f, (t.maxEv - t.minEv).toFloat())
                    val curSteps = t.evDisplay / max(0.05f, t.evStep)
                    startEvFrac = ((curSteps - t.minEv) / span).coerceIn(0f, 1f)
                    if (controlsDrawer.isDrawerOpen) {
                        controlsDrawer.close()
                        topCluster.drawerOpen = false
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.y - downY
                    val dx = ev.x - downX
                    if (!isEvDrag && abs(dy) > touchSlop * 1.5f && abs(dy) > abs(dx) * 1.3f) {
                        isEvDrag = true
                    }
                    if (isEvDrag) {
                        val nextEv = (startEvFrac - dy / (viewfinderStage.height * 0.45f)).coerceIn(0f, 1f)
                        val t = engine.telemetry
                        val steps = (t.minEv + nextEv * (t.maxEv - t.minEv)).roundToInt()
                        engine.setManualEvSteps(steps)
                        focusReticle.setEvFraction(nextEv)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (!isEvDrag && abs(dx) > 72f * dens && abs(dx) > abs(dy) * 1.6f) {
                        val modes = CameraMode.entries
                        val step = if (dx < 0) 1 else -1
                        val next = (settings.mode.ordinal + step).coerceIn(0, modes.lastIndex)
                        settings.mode = modes[next]
                        if (settings.mode == CameraMode.PRO) settings.proTelemetryOpen = true
                        settings.save()
                        engine.refreshPreviewSettings()
                        syncAllUiState()
                    } else if (!isEvDrag && abs(dx) < touchSlop && abs(dy) < touchSlop) {
                        val t = engine.telemetry
                        val span = max(1f, (t.maxEv - t.minEv).toFloat())
                        val curSteps = t.evDisplay / max(0.05f, t.evStep)
                        val curFrac = ((curSteps - t.minEv) / span).coerceIn(0f, 1f)
                        focusReticle.triggerAt(ev.x, ev.y, curFrac)
                        engine.triggerTapFocus(
                            ev.x / max(1f, viewfinderStage.width.toFloat()),
                            ev.y / max(1f, viewfinderStage.height.toFloat())
                        )
                        hapticTick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun loadLatestGalleryThumbAsync() {
        if (latestRecord != null) {
            thumbImage.setImageBitmap(latestRecord!!.thumbBmp)
            return
        }
        ioExecutor.execute {
            try {
                val proj = arrayOf(MediaStore.Images.Media._ID)
                val order = "${MediaStore.Images.Media.DATE_ADDED} DESC"
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    proj,
                    null,
                    null,
                    order
                )?.use { cur ->
                    if (cur.moveToFirst()) {
                        val id = cur.getLong(0)
                        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                        lastLoadedGalleryUri = uri
                        val bmp = if (Build.VERSION.SDK_INT >= 29) {
                            context.contentResolver.loadThumbnail(uri, android.util.Size(160, 160), null)
                        } else {
                            context.contentResolver.openInputStream(uri)?.use { ins ->
                                val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                                BitmapFactory.decodeStream(ins, null, opts)
                            }
                        }
                        if (bmp != null) {
                            mainHandler.post { if (latestRecord == null) thumbImage.setImageBitmap(bmp) }
                        }
                    }
                }
            } catch (_: Throwable) { }
        }
    }

    private fun openLatestInViewer() {
        val rec = latestRecord
        if (rec != null) {
            photoViewer.open(rec)
            return
        }
        val uri = lastLoadedGalleryUri
        if (uri != null) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Throwable) {
                Toast.makeText(context, "التقط صورة أولاً للمعاينة", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(context, "التقط صورة أولاً للمعاينة", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareRecord(rec: CapturedPhotoRecord) {
        val uri = rec.uri
        if (uri == null) {
            Toast.makeText(context, "الصورة غير متوفرة للمشاركة", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "مشاركة الصورة").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {
            Toast.makeText(context, "تعذر فتح قائمة المشاركة", Toast.LENGTH_SHORT).show()
        }
    }

    private fun deleteRecord(rec: CapturedPhotoRecord) {
        val uri = rec.uri
        if (uri != null) {
            ioExecutor.execute {
                try {
                    context.contentResolver.delete(uri, null, null)
                } catch (_: Throwable) { }
            }
        }
        if (latestRecord === rec) {
            latestRecord = null
            thumbImage.setImageBitmap(null)
            loadLatestGalleryThumbAsync()
        }
        showTransientStatus("تم حذف الصورة")
    }

    fun shutdown() {
        stopPreview()
        engine.shutdown()
        ioExecutor.shutdownNow()
    }

    private fun hapticTick(strong: Boolean = false) {
        val code = if (strong) {
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        performHapticFeedback(code)
    }

    private inner class RuleOfThirdsOverlay(context: Context) : View(context) {
        private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, 255, 255, 255)
            strokeWidth = 0.85f * dens
        }
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            canvas.drawLine(w / 3f, 0f, w / 3f, h, lineP)
            canvas.drawLine((w * 2f) / 3f, 0f, (w * 2f) / 3f, h, lineP)
            canvas.drawLine(0f, h / 3f, w, h / 3f, lineP)
            canvas.drawLine(0f, (h * 2f) / 3f, w, (h * 2f) / 3f, lineP)
        }
    }

    private inner class FocusReticleOverlay(context: Context) : View(context) {
        private val boxP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * dens
            color = 0xFFFFD60A.toInt()
        }
        private val sunP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFD60A.toInt()
        }
        private var fx = -1f
        private var fy = -1f
        private var evFrac = 0.5f
        private var scaleAnim = 1f
        private var visAlpha = 0f
        private var hideAnim: ValueAnimator? = null
        private val fadeRunnable = Runnable {
            hideAnim?.cancel()
            hideAnim = ValueAnimator.ofFloat(visAlpha, 0f).apply {
                duration = 380L
                addUpdateListener { a ->
                    visAlpha = a.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun triggerAt(x: Float, y: Float, currentEvFrac: Float) {
            fx = x
            fy = y
            evFrac = currentEvFrac
            visAlpha = 1f
            hideAnim?.cancel()
            ValueAnimator.ofFloat(1.38f, 1f).apply {
                duration = 260L
                interpolator = OvershootInterpolator(1.2f)
                addUpdateListener { a ->
                    scaleAnim = a.animatedValue as Float
                    invalidate()
                }
                start()
            }
            removeCallbacks(fadeRunnable)
            postDelayed(fadeRunnable, 2200L)
        }

        fun setEvFraction(frac: Float) {
            evFrac = frac
            visAlpha = 1f
            hideAnim?.cancel()
            removeCallbacks(fadeRunnable)
            postDelayed(fadeRunnable, 1800L)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (fx < 0f || visAlpha <= 0.01f) return
            val half = 34f * dens * scaleAnim
            val a = (visAlpha * 255).roundToInt().coerceIn(0, 255)
            boxP.alpha = a
            sunP.alpha = a
            canvas.drawRoundRect(fx - half, fy - half, fx + half, fy + half, 6f * dens, 6f * dens, boxP)
            val tick = 5f * dens
            canvas.drawLine(fx, fy - half, fx, fy - half + tick, boxP)
            canvas.drawLine(fx, fy + half - tick, fx, fy + half, boxP)
            canvas.drawLine(fx - half, fy, fx - half + tick, fy, boxP)
            canvas.drawLine(fx + half - tick, fy, fx + half, fy, boxP)

            // Sun EV slider next to reticle
            val sx = if (fx + half + 22f * dens < width - 16f * dens) fx + half + 16f * dens else fx - half - 16f * dens
            val sliderH = 56f * dens
            boxP.alpha = (visAlpha * 140).roundToInt()
            canvas.drawLine(sx, fy - sliderH * 0.5f, sx, fy + sliderH * 0.5f, boxP)
            val sunY = fy + (0.5f - evFrac) * sliderH
            canvas.drawCircle(sx, sunY, 4.5f * dens, sunP)
        }
    }
}
