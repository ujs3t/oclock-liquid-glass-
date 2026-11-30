package com.oclock.liquidglass

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.RggbChannelVector
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.core.content.ContextCompat
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PhotonicCameraEngine(
    private val context: Context,
    private val onPreviewReady: (previewSize: Size, isFront: Boolean, lenses: List<CameraLensOption>) -> Unit,
    private val onTelemetryUpdate: (CameraTelemetry) -> Unit,
    private val onCaptureStarted: () -> Unit,
    private val onCaptureSaved: (CapturedPhotoRecord) -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private val procExecutor = Executors.newSingleThreadExecutor()

    private val cameraMgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val sessionGen = AtomicInteger(0)
    private val isCapturing = AtomicBoolean(false)
    private val neuralAi = NeuralPhotonicProcessor(context)

    private var surfaceTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var yuvReader: ImageReader? = null
    private var rawReader: ImageReader? = null

    private var activeCamId: String? = null
    private var isFrontCamera = false
    private var backMainCamId: String? = null
    private var backWideCamId: String? = null
    private var frontCamId: String? = null
    private var lensOptions: List<CameraLensOption> = emptyList()

    private var previewSize = Size(1440, 1080)
    private var captureSize = Size(1920, 1440)
    private var rawSize: Size? = null
    private var sensorOrientation = 90
    private var hardwareLevel = CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED
    private var activeArraySize = Rect(0, 0, 4000, 3000)
    private var maxDigitalZoom = 4f
    private var zoomRatioRange: Range<Float>? = null
    private var hasFlash = false
    private var hasOis = false
    private var supportsMinimalNr = false
    private var supportsEdgeOff = false
    private var deviceOrientationDeg = 0

    @Volatile var settings: CameraSettingsStore = CameraSettingsStore(context)
    @Volatile var telemetry = CameraTelemetry()
        private set

    private var curZoomRatio = 1.0f
    private var curRelativeZoom = 1.0f
    private var manualEvSteps = 0
    private var manualIso: Int? = null
    private var manualShutterNs: Long? = null
    private var manualFocusDist: Float? = null
    private var manualWbKelvin: Int? = null
    private var lastAeResult: TotalCaptureResult? = null
    private var lastCharacteristics: CameraCharacteristics? = null
    private var lastTelemetryMs = 0L

    // Optional on-device ML Kit Subject Segmentation (free, cached via Google Play Services)
    @Volatile private var subjectModuleReady = false
    private val segmenter by lazy {
        SubjectSegmentation.getClient(
            SubjectSegmenterOptions.Builder()
                .enableForegroundConfidenceMask()
                .build()
        )
    }

    // Active burst collection state
    private data class PendingBurst(
        val gen: Int,
        val expectedCount: Int,
        val evOffsets: FloatArray,
        val frames: MutableList<ByteArray> = mutableListOf(),
        val srcW: Int,
        val srcH: Int,
        val rotDeg: Int,
        val mirrorX: Boolean,
        val mode: CameraMode,
        val style: PhotographicStyle,
        val aiStrength: Float,
        val bokehStrength: Float,
        val targetAspect: Float,
        val saveRaw: Boolean,
        val lensLabel: String,
        val isoSnapshot: Int,
        val shutterSnapshot: String,
        var rawImage: Image? = null,
        var rawResult: TotalCaptureResult? = null,
        var finalized: Boolean = false
    )

    @Volatile private var activeBurst: PendingBurst? = null
    private var burstTimeoutRunnable: Runnable? = null
    private val afResetRunnable = Runnable { resetAfToContinuous() }

    init {
        discoverCameras()
        probeSubjectModuleAsync()
    }

    private fun probeSubjectModuleAsync() {
        try {
            val client = ModuleInstall.getClient(context)
            client.areModulesAvailable(segmenter)
                .addOnSuccessListener { res ->
                    if (res.areModulesAvailable()) {
                        subjectModuleReady = true
                    } else {
                        val req = ModuleInstallRequest.newBuilder().addApi(segmenter).build()
                        client.installModules(req)
                            .addOnSuccessListener { subjectModuleReady = true }
                    }
                }
        } catch (_: Throwable) {}
    }

    private fun discoverCameras() {
        val mgr = cameraMgr ?: return
        try {
            var mainId: String? = null
            var mainFocal = 0f
            val backCandidates = mutableListOf<Pair<String, Float>>()
            for (id in mgr.cameraIdList) {
                val chars = mgr.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: continue
                val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val focal = focals?.firstOrNull() ?: 4.0f
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    if (mainId == null) {
                        mainId = id
                        mainFocal = focal
                    }
                    backCandidates.add(id to focal)
                } else if (facing == CameraCharacteristics.LENS_FACING_FRONT && frontCamId == null) {
                    frontCamId = id
                }
            }
            backMainCamId = mainId
            // Pick secondary ultra-wide if focal is significantly wider (< 72% of main focal)
            backWideCamId = backCandidates
                .filter { it.first != mainId && it.second > 0.5f && it.second < mainFocal * 0.74f }
                .minByOrNull { it.second }
                ?.first
        } catch (_: Throwable) {}
    }

    fun start(st: SurfaceTexture) {
        surfaceTexture = st
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onError("يلزم السماح بإذن الكاميرا")
            return
        }
        startThread()
        procExecutor.execute { neuralAi.warmupOnCurrentThread() }
        val targetId = if (isFrontCamera) (frontCamId ?: backMainCamId) else (activeCamId ?: backMainCamId)
        if (targetId != null) {
            openCamera(targetId)
        } else {
            onError("لم يتم العثور على كاميرا صالحة")
        }
    }

    fun stop() {
        sessionGen.incrementAndGet()
        isCapturing.set(false)
        mainHandler.removeCallbacks(afResetRunnable)
        burstTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        activeBurst?.rawImage?.close()
        activeBurst = null
        closeCameraSync()
        stopThread()
    }

    fun setDeviceOrientation(deg: Int) {
        deviceOrientationDeg = ((deg % 360) + 360) % 360
    }

    fun flipCamera() {
        if (frontCamId == null && backMainCamId == null) return
        isFrontCamera = !isFrontCamera
        curZoomRatio = 1.0f
        curRelativeZoom = 1.0f
        resetManualControls()
        val nextId = if (isFrontCamera) (frontCamId ?: backMainCamId) else (backMainCamId ?: frontCamId)
        if (nextId != null) openCamera(nextId)
    }

    fun selectLens(option: CameraLensOption) {
        if (isFrontCamera && option.cameraId != activeCamId) return
        curZoomRatio = option.zoomFactor
        curRelativeZoom = option.relativeZoomInCamera
        if (option.cameraId != activeCamId) {
            openCamera(option.cameraId)
        } else {
            applyRepeatingRequest()
        }
    }

    fun setPinchZoom(zoomFactor: Float) {
        val minZ = if (!isFrontCamera && zoomRatioRange != null) min(1f, zoomRatioRange!!.lower) else 1f
        val maxZ = min(8f, maxDigitalZoom)
        val clamped = zoomFactor.coerceIn(minZ, maxZ)
        // Auto switch to ultra-wide physical lens if crossing 0.80 threshold when available
        val wideId = backWideCamId
        if (!isFrontCamera && wideId != null && zoomRatioRange == null) {
            if (clamped < 0.85f && activeCamId != wideId) {
                curZoomRatio = clamped
                curRelativeZoom = (clamped / 0.5f).coerceAtLeast(1f)
                openCamera(wideId)
                return
            } else if (clamped >= 0.95f && activeCamId == wideId && backMainCamId != null) {
                curZoomRatio = clamped
                curRelativeZoom = clamped
                openCamera(backMainCamId!!)
                return
            }
        }
        curZoomRatio = clamped
        curRelativeZoom = if (activeCamId == backWideCamId && backWideCamId != null) {
            (clamped / 0.5f).coerceAtLeast(1f)
        } else {
            clamped
        }
        applyRepeatingRequest()
    }

    fun setManualEvSteps(steps: Int) {
        manualEvSteps = steps.coerceIn(telemetry.minEv, telemetry.maxEv)
        applyRepeatingRequest()
    }

    fun setManualIso(iso: Int?) {
        manualIso = iso?.coerceIn(telemetry.minIso, telemetry.maxIso)
        applyRepeatingRequest()
    }

    fun setManualShutter(ns: Long?) {
        manualShutterNs = ns?.coerceIn(telemetry.minShutterNs, telemetry.maxShutterNs)
        applyRepeatingRequest()
    }

    fun setManualFocus(dist: Float?) {
        manualFocusDist = dist?.coerceIn(0f, telemetry.minFocusDist)
        applyRepeatingRequest()
    }

    fun setManualWb(kelvin: Int?) {
        manualWbKelvin = kelvin?.coerceIn(2600, 8000)
        applyRepeatingRequest()
    }

    fun resetManualControls() {
        manualEvSteps = 0
        manualIso = null
        manualShutterNs = null
        manualFocusDist = null
        manualWbKelvin = null
        applyRepeatingRequest()
    }

    fun onFormatChanged() {
        val camId = activeCamId ?: return
        val needsRaw = settings.format.saveRaw && telemetry.supportsRaw
        if ((needsRaw && rawReader == null) || (!needsRaw && rawReader != null)) {
            openCamera(camId)
        } else {
            applyRepeatingRequest()
        }
    }

    fun refreshPreviewSettings() {
        applyRepeatingRequest()
    }

    fun triggerTapFocus(normX: Float, normY: Float) {
        val session = captureSession ?: return
        val cam = cameraDevice ?: return
        val chars = lastCharacteristics ?: return
        camHandler?.post {
            try {
                val arr = activeArraySize
                val cx = arr.left + (normX.coerceIn(0.05f, 0.95f) * arr.width()).roundToInt()
                val cy = arr.top + (normY.coerceIn(0.05f, 0.95f) * arr.height()).roundToInt()
                val half = max(80, min(arr.width(), arr.height()) / 10)
                val rect = Rect(
                    max(arr.left, cx - half),
                    max(arr.top, cy - half),
                    min(arr.right, cx + half),
                    min(arr.bottom, cy + half)
                )
                val maxAf = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                val maxAe = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
                val mr = arrayOf(MeteringRectangle(rect, 900))

                val req = createBasePreviewRequest(cam) ?: return@post
                if (maxAf > 0) req.set(CaptureRequest.CONTROL_AF_REGIONS, mr)
                if (maxAe > 0) req.set(CaptureRequest.CONTROL_AE_REGIONS, mr)
                if (manualFocusDist == null) {
                    req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                    req.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                }
                session.capture(req.build(), previewCallback, camHandler)

                req.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                session.setRepeatingRequest(req.build(), previewCallback, camHandler)

                mainHandler.removeCallbacks(afResetRunnable)
                mainHandler.postDelayed(afResetRunnable, 3800L)
            } catch (_: Throwable) {}
        }
    }

    private fun resetAfToContinuous() {
        if (manualFocusDist != null) return
        applyRepeatingRequest()
    }

    private fun startThread() {
        if (camThread == null) {
            camThread = HandlerThread("OClockProCam").apply { start() }
            camHandler = Handler(camThread!!.looper)
        }
    }

    private fun stopThread() {
        camThread?.quitSafely()
        camThread = null
        camHandler = null
    }

    private fun closeCameraSync() {
        try { captureSession?.close() } catch (_: Throwable) {}
        captureSession = null
        try { cameraDevice?.close() } catch (_: Throwable) {}
        cameraDevice = null
        try { yuvReader?.close() } catch (_: Throwable) {}
        yuvReader = null
        try { rawReader?.close() } catch (_: Throwable) {}
        rawReader = null
        try { previewSurface?.release() } catch (_: Throwable) {}
        previewSurface = null
    }

    @SuppressLint("MissingPermission")
    private fun openCamera(camId: String) {
        val mgr = cameraMgr ?: return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        val gen = sessionGen.incrementAndGet()

        camHandler?.post {
            if (sessionGen.get() != gen) return@post
            closeCameraSync()
            activeCamId = camId
            try {
                val chars = mgr.getCameraCharacteristics(camId)
                lastCharacteristics = chars
                isFrontCamera = (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT)
                sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                hardwareLevel = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                    ?: CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED
                activeArraySize = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 4000, 3000)
                maxDigitalZoom = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4f).coerceIn(1f, 10f)
                zoomRatioRange = if (Build.VERSION.SDK_INT >= 30) {
                    chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                } else null
                hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                hasOis = oisModes?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
                val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                supportsMinimalNr = nrModes?.contains(CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL) == true
                val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                supportsEdgeOff = edgeModes?.contains(CameraMetadata.EDGE_MODE_OFF) == true

                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                val supportsManualSensor = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
                val supportsRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
                val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(-12, 12)
                val evStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.333f
                val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(50, 3200)
                val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: Range(125_000L, 500_000_000L)
                val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f

                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
                // Cap YUV capture around ~12-13MP (max 4200px) so burst fusion stays blazing fast and memory-safe
                captureSize = yuvSizes
                    .filter { max(it.width, it.height) <= 4250 && min(it.width, it.height) >= 720 }
                    .maxByOrNull { it.width * it.height }
                    ?: yuvSizes.maxByOrNull { it.width * it.height }
                    ?: Size(1920, 1440)

                val previewChoices = map?.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
                val targetCapAspect = captureSize.width.toFloat() / max(1, captureSize.height)
                previewSize = previewChoices
                    .filter { max(it.width, it.height) <= 1920 && min(it.width, it.height) >= 480 }
                    .minByOrNull {
                        val a = it.width.toFloat() / max(1, it.height)
                        abs(a - targetCapAspect) * 2000f + abs(max(it.width, it.height) - 1440)
                    }
                    ?: previewChoices.firstOrNull()
                    ?: Size(1440, 1080)

                rawSize = if (supportsRaw) {
                    map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width * it.height }
                } else null

                lensOptions = buildLensOptions()
                telemetry = telemetry.copy(
                    minEv = evRange.lower,
                    maxEv = evRange.upper,
                    evStep = evStep,
                    minIso = isoRange.lower,
                    maxIso = isoRange.upper,
                    minShutterNs = expRange.lower,
                    maxShutterNs = expRange.upper,
                    minFocusDist = minFocus,
                    supportsManualSensor = supportsManualSensor,
                    supportsManualFocus = minFocus > 0.1f,
                    supportsRaw = supportsRaw && rawSize != null,
                    zoomFactor = curZoomRatio
                )

                mainHandler.post {
                    if (sessionGen.get() == gen) {
                        onPreviewReady(previewSize, isFrontCamera, lensOptions)
                        onTelemetryUpdate(telemetry)
                    }
                }

                mgr.openCamera(camId, object : CameraDevice.StateCallback() {
                    override fun onOpened(cam: CameraDevice) {
                        if (sessionGen.get() != gen) {
                            cam.close()
                            return
                        }
                        cameraDevice = cam
                        createSession(gen)
                    }

                    override fun onDisconnected(cam: CameraDevice) {
                        cam.close()
                        if (cameraDevice === cam) cameraDevice = null
                    }

                    override fun onError(cam: CameraDevice, error: Int) {
                        cam.close()
                        if (cameraDevice === cam) cameraDevice = null
                        mainHandler.post { onError("تعذر تشغيل مستشعر الكاميرا ($error)") }
                    }
                }, camHandler)
            } catch (_: Throwable) {
                mainHandler.post { onError("الكاميرا غير متاحة") }
            }
        }
    }

    private fun buildLensOptions(): List<CameraLensOption> {
        if (isFrontCamera) {
            return listOf(CameraLensOption(1.0f, "1x", frontCamId ?: (activeCamId ?: "1"), 1.0f))
        }
        val mainId = backMainCamId ?: activeCamId ?: "0"
        val wideId = backWideCamId
        val list = mutableListOf<CameraLensOption>()
        val zRange = zoomRatioRange
        if (zRange != null && zRange.lower <= 0.65f) {
            list.add(CameraLensOption(0.5f, ".5", mainId, 0.5f))
        } else if (wideId != null) {
            list.add(CameraLensOption(0.5f, ".5", wideId, 1.0f))
        }
        list.add(CameraLensOption(1.0f, "1x", mainId, 1.0f))
        val hwMax = if (zRange != null) zRange.upper else maxDigitalZoom
        if (hwMax >= 2.0f) list.add(CameraLensOption(2.0f, "2", mainId, 2.0f))
        if (hwMax >= 4.0f) list.add(CameraLensOption(4.0f, "4", mainId, 4.0f))
        if (hwMax >= 7.5f) list.add(CameraLensOption(8.0f, "8", mainId, min(8.0f, hwMax)))
        return list
    }

    private fun createSession(gen: Int) {
        val cam = cameraDevice ?: return
        val st = surfaceTexture ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        previewSurface?.release()
        val pSurf = Surface(st)
        previewSurface = pSurf

        yuvReader?.close()
        yuvReader = ImageReader.newInstance(captureSize.width, captureSize.height, ImageFormat.YUV_420_888, 10).apply {
            setOnImageAvailableListener({ reader ->
                val img = try { reader.acquireNextImage() } catch (_: Throwable) { null } ?: return@setOnImageAvailableListener
                handleYuvFrameArrived(img)
            }, camHandler)
        }

        val surfaces = mutableListOf(pSurf, yuvReader!!.surface)
        rawReader?.close()
        rawReader = null
        val useRaw = settings.format.saveRaw && telemetry.supportsRaw && rawSize != null
        if (useRaw) {
            rawReader = ImageReader.newInstance(rawSize!!.width, rawSize!!.height, ImageFormat.RAW_SENSOR, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val img = try { reader.acquireNextImage() } catch (_: Throwable) { null } ?: return@setOnImageAvailableListener
                    val burst = activeBurst
                    if (burst != null && burst.saveRaw && burst.rawImage == null && !burst.finalized) {
                        burst.rawImage = img
                        checkBurstReady(burst)
                    } else {
                        img.close()
                    }
                }, camHandler)
            }
            surfaces.add(rawReader!!.surface)
        }

        try {
            @Suppress("DEPRECATION")
            cam.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (sessionGen.get() != gen) {
                        session.close()
                        return
                    }
                    captureSession = session
                    applyRepeatingRequest()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    // Retry without RAW if hardware rejected 3-stream combination
                    if (useRaw) {
                        settings.format = CameraFormat.JPEG_24
                        openCamera(activeCamId ?: return)
                    } else {
                        mainHandler.post { onError("فشل تهيئة جلسة الكاميرا") }
                    }
                }
            }, camHandler)
        } catch (_: Throwable) {
            mainHandler.post { onError("تعذر إعداد بث الكاميرا") }
        }
    }

    private fun createBasePreviewRequest(cam: CameraDevice): CaptureRequest.Builder? {
        val pSurf = previewSurface ?: return null
        return cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(pSurf)
            applyCommonControls(this, isCapture = false)
        }
    }

    private fun applyCommonControls(b: CaptureRequest.Builder, isCapture: Boolean) {
        val isManualExposure = manualIso != null && manualShutterNs != null && telemetry.supportsManualSensor
        if (isManualExposure) {
            b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, manualIso!!)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, manualShutterNs!!)
        } else {
            val aeMode = when {
                !hasFlash -> CaptureRequest.CONTROL_AE_MODE_ON
                settings.flash == CameraFlashMode.ON && isCapture -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                settings.flash == CameraFlashMode.AUTO && isCapture -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                else -> CaptureRequest.CONTROL_AE_MODE_ON
            }
            b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            if (hasFlash && settings.flash == CameraFlashMode.ON && !isCapture && settings.mode == CameraMode.NIGHT) {
                b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
            } else {
                b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, manualEvSteps.coerceIn(telemetry.minEv, telemetry.maxEv))
        }

        // Focus
        val mf = manualFocusDist
        if (mf != null && telemetry.supportsManualFocus) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, mf)
        } else if (settings.macroEnabled && telemetry.supportsManualFocus) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        } else {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        // White Balance
        val kelvin = manualWbKelvin
        if (kelvin != null) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            val t = ((kelvin - 5200f) / 2600f).coerceIn(-1f, 1f)
            val rGain = (1.65f + t * 0.65f).coerceIn(1.0f, 2.8f)
            val bGain = (1.65f - t * 0.65f).coerceIn(1.0f, 2.8f)
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(rGain, 1.0f, 1.0f, bGain))
        } else {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        }

        // Zoom
        val zRange = zoomRatioRange
        if (Build.VERSION.SDK_INT >= 30 && zRange != null) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, curRelativeZoom.coerceIn(zRange.lower, zRange.upper))
        } else if (curRelativeZoom > 1.01f) {
            val z = curRelativeZoom.coerceIn(1.0f, maxDigitalZoom)
            val cw = (activeArraySize.width() / z).roundToInt()
            val ch = (activeArraySize.height() / z).roundToInt()
            val dx = (activeArraySize.width() - cw) / 2
            val dy = (activeArraySize.height() - ch) / 2
            b.set(
                CaptureRequest.SCALER_CROP_REGION,
                Rect(activeArraySize.left + dx, activeArraySize.top + dy, activeArraySize.left + dx + cw, activeArraySize.top + dy + ch)
            )
        }

        // Optical stabilization (OIS) preserves full sensor width without cropped EIS
        if (hasOis) {
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        }
        if (isCapture) {
            b.set(CaptureRequest.CONTROL_CAPTURE_INTENT, CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE)
            if (settings.aiEnabled) {
                // Keep raw micro-texture intact (zero ISP watercolor smearing) so C++ Deep Fusion + Deconvolution cleans noise!
                b.set(
                    CaptureRequest.EDGE_MODE,
                    if (supportsEdgeOff) CaptureRequest.EDGE_MODE_OFF else CaptureRequest.EDGE_MODE_FAST
                )
                b.set(
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    if (supportsMinimalNr) CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL else CaptureRequest.NOISE_REDUCTION_MODE_FAST
                )
            } else {
                b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
            }
        }
    }

    private fun applyRepeatingRequest() {
        val cam = cameraDevice ?: return
        val session = captureSession ?: return
        camHandler?.post {
            try {
                val req = createBasePreviewRequest(cam) ?: return@post
                session.setRepeatingRequest(req.build(), previewCallback, camHandler)
            } catch (_: Throwable) {}
        }
    }

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            lastAeResult = result
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastTelemetryMs < 130L) return
            lastTelemetryMs = now

            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: telemetry.iso
            val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: telemetry.shutterNs
            val fDist = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: telemetry.focusDist
            val gains = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
            val estKelvin = if (manualWbKelvin != null) manualWbKelvin!! else if (gains != null) {
                val rbRatio = (gains.red / max(0.2f, gains.blue)).coerceIn(0.45f, 2.4f)
                (5200f + (rbRatio - 1.0f) * 1850f).roundToInt().coerceIn(2800, 7600)
            } else 5200

            val next = telemetry.copy(
                iso = iso,
                shutterNs = expNs,
                evDisplay = manualEvSteps * telemetry.evStep,
                focusDist = fDist,
                wbKelvin = estKelvin,
                zoomFactor = curZoomRatio,
                manualIso = manualIso,
                manualShutterNs = manualShutterNs,
                manualFocusDist = manualFocusDist,
                manualWbKelvin = manualWbKelvin
            )
            telemetry = next
            mainHandler.post { onTelemetryUpdate(next) }
        }
    }

    fun capturePhoto() {
        val cam = cameraDevice ?: return
        val session = captureSession ?: return
        val reader = yuvReader ?: return
        if (!isCapturing.compareAndSet(false, true)) return

        onCaptureStarted()
        val gen = sessionGen.get()
        val curSettings = settings
        val mode = curSettings.mode
        val style = curSettings.style
        val aiOn = curSettings.aiEnabled
        val aiStrength = if (!aiOn) 0.12f else when (curSettings.format) {
            CameraFormat.AI_HDR -> (curSettings.aiStrength * 1.12f).coerceAtMost(1.25f)
            else -> curSettings.aiStrength
        }
        val useLegacySingle = hardwareLevel == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY
        val isManualExp = manualIso != null && manualShutterNs != null

        val evOffsets: FloatArray = when {
            !aiOn || useLegacySingle -> floatArrayOf(0f)
            mode == CameraMode.NIGHT -> if (isManualExp) floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f) else floatArrayOf(0f, 0f, -0.8f, 0f, +0.9f, +0.9f)
            mode == CameraMode.PORTRAIT -> floatArrayOf(0f, 0f, 0f, 0f, -0.7f, +0.4f)
            isManualExp -> floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f)
            else -> floatArrayOf(0f, 0f, 0f, 0f, -1.0f, +0.6f)
        }

        val rotDeg = computeOutputRotationDeg()
        val saveRaw = curSettings.format.saveRaw && telemetry.supportsRaw && rawReader != null
        val burst = PendingBurst(
            gen = gen,
            expectedCount = evOffsets.size,
            evOffsets = evOffsets,
            srcW = captureSize.width,
            srcH = captureSize.height,
            rotDeg = rotDeg,
            mirrorX = isFrontCamera,
            mode = mode,
            style = style,
            aiStrength = aiStrength,
            bokehStrength = curSettings.bokehStrength,
            targetAspect = curSettings.aspect.ratio,
            saveRaw = saveRaw,
            lensLabel = String.format(Locale.US, "%.1fx", curZoomRatio),
            isoSnapshot = telemetry.manualIso ?: telemetry.iso,
            shutterSnapshot = telemetry.formattedShutter()
        )
        activeBurst = burst

        camHandler?.post {
            if (sessionGen.get() != gen) {
                isCapturing.set(false)
                return@post
            }
            try {
                val requests = mutableListOf<CaptureRequest>()
                val stepUnit = max(0.15f, telemetry.evStep)
                for (i in evOffsets.indices) {
                    val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                    req.addTarget(reader.surface)
                    if (saveRaw && i == 0 && rawReader != null) {
                        req.addTarget(rawReader!!.surface)
                    }
                    applyCommonControls(req, isCapture = true)
                    if (!isManualExp) {
                        val offsetSteps = (evOffsets[i] / stepUnit).roundToInt()
                        val targetEv = (manualEvSteps + offsetSteps).coerceIn(telemetry.minEv, telemetry.maxEv)
                        req.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, targetEv)
                    }
                    requests.add(req.build())
                }

                burstTimeoutRunnable = Runnable {
                    if (activeBurst === burst && !burst.finalized) {
                        finalizeBurst(burst)
                    }
                }
                mainHandler.postDelayed(burstTimeoutRunnable!!, 3800L)

                session.captureBurst(requests, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        if (activeBurst === burst && burst.rawResult == null) {
                            burst.rawResult = result
                            checkBurstReady(burst)
                        }
                    }

                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: android.hardware.camera2.CaptureFailure
                    ) {
                        if (activeBurst === burst && !burst.finalized && burst.frames.isNotEmpty()) {
                            finalizeBurst(burst)
                        }
                    }
                }, camHandler)
            } catch (_: Throwable) {
                activeBurst = null
                isCapturing.set(false)
                mainHandler.post { onError("تعذر التقاط الصورة") }
            }
        }
    }

    private fun computeOutputRotationDeg(): Int {
        // Portrait screen orientation (0) maps sensorOrientation cleanly to upright pixels
        return if (isFrontCamera) {
            (sensorOrientation + deviceOrientationDeg + 360) % 360
        } else {
            (sensorOrientation - deviceOrientationDeg + 360) % 360
        }
    }

    private fun handleYuvFrameArrived(img: Image) {
        val burst = activeBurst
        if (burst == null || burst.finalized || burst.frames.size >= burst.expectedCount) {
            img.close()
            return
        }
        try {
            val w = img.width
            val h = img.height
            val yPlane = img.planes[0]
            val uPlane = img.planes[1]
            val vPlane = img.planes[2]
            val packed = ByteArray(w * h + (w / 2) * (h / 2) * 2)
            val ok = if (NativeGlass.available &&
                yPlane.buffer.isDirect && uPlane.buffer.isDirect && vPlane.buffer.isDirect
            ) {
                NativeGlass.extractYuv420Tight(
                    yPlane.buffer, yPlane.rowStride,
                    uPlane.buffer, vPlane.buffer, uPlane.rowStride, uPlane.pixelStride,
                    w, h, packed
                )
            } else {
                packYuvKotlinFallback(yPlane.buffer, yPlane.rowStride, uPlane.buffer, vPlane.buffer, uPlane.rowStride, uPlane.pixelStride, w, h, packed)
                true
            }
            if (ok) burst.frames.add(packed)
        } catch (_: Throwable) {
        } finally {
            img.close()
        }
        checkBurstReady(burst)
    }

    private fun packYuvKotlinFallback(
        yBuf: ByteBuffer, yStride: Int,
        uBuf: ByteBuffer, vBuf: ByteBuffer, uvStride: Int, uvPixStride: Int,
        w: Int, h: Int, out: ByteArray
    ) {
        yBuf.rewind(); uBuf.rewind(); vBuf.rewind()
        for (r in 0 until h) {
            yBuf.position(r * yStride)
            yBuf.get(out, r * w, w)
        }
        val cw = w / 2
        val ch = h / 2
        val uOff = w * h
        val vOff = uOff + cw * ch
        for (r in 0 until ch) {
            for (c in 0 until cw) {
                val pos = r * uvStride + c * uvPixStride
                out[uOff + r * cw + c] = uBuf.get(pos)
                out[vOff + r * cw + c] = vBuf.get(pos)
            }
        }
    }

    private fun checkBurstReady(burst: PendingBurst) {
        if (burst.finalized) return
        val yuvDone = burst.frames.size >= burst.expectedCount
        val rawDone = !burst.saveRaw || (burst.rawImage != null && burst.rawResult != null)
        if (yuvDone && rawDone) {
            finalizeBurst(burst)
        }
    }

    private fun finalizeBurst(burst: PendingBurst) {
        if (burst.finalized) return
        burst.finalized = true
        burstTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        val rawImg = burst.rawImage
        val rawRes = burst.rawResult
        val charsSnapshot = lastCharacteristics
        burst.rawImage = null
        activeBurst = null
        isCapturing.set(false)

        if (burst.frames.isEmpty()) {
            rawImg?.close()
            mainHandler.post { onError("لم تصل بيانات المستشعر") }
            return
        }

        procExecutor.execute {
            try {
                // Save optional DNG RAW first before closing rawImg
                var rawSaved = false
                if (rawImg != null && rawRes != null && charsSnapshot != null) {
                    rawSaved = saveDngRaw(rawImg, rawRes, charsSnapshot, burst.rotDeg)
                }
                rawImg?.close()

                val frameArr = burst.frames.toTypedArray()
                // Preview bitmap for Before/After comparison matching exact cropped aspect ratio
                val isPortraitOrient = (burst.rotDeg == 90 || burst.rotDeg == 270)
                val rotW = if (isPortraitOrient) burst.srcH else burst.srcW
                val rotH = if (isPortraitOrient) burst.srcW else burst.srcH
                var cropW = rotW
                var cropH = rotH
                if (burst.targetAspect > 0.1f) {
                    val desired = if (rotW < rotH) 1.0f / burst.targetAspect else burst.targetAspect
                    val cur = rotW.toFloat() / rotH.toFloat()
                    if (cur > desired * 1.01f) cropW = max(16, (rotH * desired).roundToInt())
                    else if (cur < desired * 0.99f) cropH = max(16, (rotW / desired).roundToInt())
                }
                val cmpScale = min(1f, 960f / max(cropW, cropH).toFloat())
                val cmpW = max(16, (cropW * cmpScale).roundToInt())
                val cmpH = max(16, (cropH * cmpScale).roundToInt())
                val rawCompareBmp = Bitmap.createBitmap(cmpW, cmpH, Bitmap.Config.ARGB_8888)

                // Step 0: Multi-threaded Native C++17 6-Frame Alignment & Burst Fusion
                val maxOut = 4032
                val dims4 = IntArray(4)
                val stats4 = FloatArray(4)
                val aiEnabled = burst.aiStrength > 0.2f
                val sessionPtr = if (NativeGlass.available) {
                    NativeGlass.fuseBurst6Frames(
                        frameArr, burst.srcW, burst.srcH,
                        burst.rotDeg, burst.mirrorX,
                        burst.evOffsets.copyOf(frameArr.size),
                        burst.mode.engineId,
                        aiEnabled,
                        burst.targetAspect,
                        maxOut,
                        rawCompareBmp,
                        dims4,
                        stats4
                    )
                } else 0L
                burst.frames.clear()

                if (sessionPtr == 0L) {
                    rawCompareBmp.recycle()
                    mainHandler.post { onError("تعذر دمج إطارات المستشعر") }
                    return@execute
                }

                // Step A: Optional on-device ML Kit Subject Segmentation from aligned comparison frame
                var subjectMask: Bitmap? = null
                if ((burst.mode == CameraMode.PORTRAIT || (aiEnabled && burst.mode != CameraMode.PRO)) &&
                    subjectModuleReady
                ) {
                    subjectMask = runSubjectMaskSync(rawCompareBmp)
                }

                // Step B: 3 Real On-Device AI Stages (FSRCNN_x2 SR -> Zero-DCE++ + 3D LUT Color -> NIMA Critic Auto-Refiner)
                val aiRes = neuralAi.processSession(
                    sessionPtr = sessionPtr,
                    baseW = dims4[0],
                    baseH = dims4[1],
                    outW = dims4[2],
                    outH = dims4[3],
                    initialMeanY = stats4[0],
                    framesFused = frameArr.size,
                    mode = burst.mode,
                    style = burst.style,
                    aiEnabled = aiEnabled,
                    aiStrength = burst.aiStrength,
                    bokehStrength = burst.bokehStrength,
                    subjectMask = subjectMask
                )
                val enhancedBmp = aiRes.bitmap
                subjectMask?.recycle()

                if (enhancedBmp == null) {
                    rawCompareBmp.recycle()
                    mainHandler.post { onError("تعذر معالجة الصورة بالذكاء الاصطناعي") }
                    return@execute
                }

                // Save full-resolution enhanced JPEG to Gallery (MediaStore) + EXIF metadata
                val savedUri = saveEnhancedJpeg(enhancedBmp, burst)

                // Build crisp viewer preview & square gallery thumbnail
                val enhPreview = scaleMaxEdge(enhancedBmp, 1440)
                val rawPreview = if (rawCompareBmp.width != enhPreview.width || rawCompareBmp.height != enhPreview.height) {
                    Bitmap.createScaledBitmap(rawCompareBmp, enhPreview.width, enhPreview.height, true).also {
                        rawCompareBmp.recycle()
                    }
                } else rawCompareBmp
                val thumb = createSquareThumb(enhPreview, 180)
                val outW = enhancedBmp.width
                val outH = enhancedBmp.height
                if (enhPreview !== enhancedBmp) enhancedBmp.recycle()

                val rec = CapturedPhotoRecord(
                    uri = savedUri,
                    thumbBmp = thumb,
                    rawCompareBmp = rawPreview,
                    enhancedPreviewBmp = enhPreview,
                    width = outW,
                    height = outH,
                    modeLabel = burst.mode.arLabel,
                    styleLabel = burst.style.arTitle,
                    iso = burst.isoSnapshot,
                    shutterText = burst.shutterSnapshot,
                    lensLabel = burst.lensLabel,
                    framesFused = frameArr.size,
                    aiApplied = aiEnabled,
                    subjectUsed = subjectMask != null,
                    rawSaved = rawSaved,
                    criticScore = aiRes.criticScore,
                    criticAdjusted = aiRes.criticAdjusted,
                    aiSummary = aiRes.aiSummary,
                    processingMs = aiRes.elapsedMs
                )
                mainHandler.post { onCaptureSaved(rec) }
            } catch (_: Throwable) {
                mainHandler.post { onError("حدث خطأ أثناء حفظ الصورة") }
            }
        }
    }

    private fun runSubjectMaskSync(bmp: Bitmap): Bitmap? {
        return try {
            val res = Tasks.await(segmenter.process(InputImage.fromBitmap(bmp, 0)), 650L, TimeUnit.MILLISECONDS)
            val mask = res.foregroundConfidenceMask ?: return null
            mask.rewind()
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            var fgCount = 0
            for (i in px.indices) {
                val c = if (mask.hasRemaining()) mask.get() else 0f
                val t = ((c - 0.25f) / 0.45f).coerceIn(0f, 1f)
                val a = ((t * t * (3f - 2f * t)) * 255f).roundToInt().coerceIn(0, 255)
                if (a > 30) fgCount++
                px[i] = (a shl 24) or 0x00FFFFFF
            }
            if (fgCount < px.size * 0.012f) return null
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(px, 0, w, 0, 0, w, h)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun saveEnhancedJpeg(bmp: Bitmap, burst: PendingBurst): Uri? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "OCLOCK_PRO_$stamp.jpg"
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/OClock Camera")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 96, out)
                }
                context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                    writeExif(ExifInterface(pfd.fileDescriptor), burst)
                }
                cv.clear()
                cv.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, cv, null, null)
                uri
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                    "OClock Camera"
                )
                if (!dir.exists()) dir.mkdirs()
                val file = if (dir.canWrite()) File(dir, name) else File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), name)
                FileOutputStream(file).use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 96, out)
                }
                writeExif(ExifInterface(file.absolutePath), burst)
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.TITLE, name)
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    @Suppress("DEPRECATION")
                    put(MediaStore.Images.Media.DATA, file.absolutePath)
                }
                context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                    ?: Uri.fromFile(file)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeExif(exif: ExifInterface, burst: PendingBurst) {
        try {
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
            exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "OClock Photonic AI ${burst.mode.label}")
            @Suppress("DEPRECATION")
            exif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, burst.isoSnapshot.toString())
            exif.saveAttributes()
        } catch (_: Throwable) {}
    }

    private fun saveDngRaw(rawImg: Image, res: TotalCaptureResult, chars: CameraCharacteristics, rotDeg: Int): Boolean {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "OCLOCK_RAW_$stamp.dng"
        return try {
            val dng = DngCreator(chars, res)
            val exifOrient = when (rotDeg) {
                90 -> ExifInterface.ORIENTATION_ROTATE_90
                180 -> ExifInterface.ORIENTATION_ROTATE_180
                270 -> ExifInterface.ORIENTATION_ROTATE_270
                else -> ExifInterface.ORIENTATION_NORMAL
            }
            dng.setOrientation(exifOrient)
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/OClock Camera")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out -> dng.writeImage(out, rawImg) }
                    cv.clear()
                    cv.put(MediaStore.Images.Media.IS_PENDING, 0)
                    context.contentResolver.update(uri, cv, null, null)
                    dng.close()
                    return true
                }
            }
            dng.close()
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun scaleMaxEdge(src: Bitmap, maxEdge: Int): Bitmap {
        val m = max(src.width, src.height)
        if (m <= maxEdge) return src
        val sc = maxEdge / m.toFloat()
        return Bitmap.createScaledBitmap(src, max(16, (src.width * sc).roundToInt()), max(16, (src.height * sc).roundToInt()), true)
    }

    private fun createSquareThumb(src: Bitmap, sz: Int): Bitmap {
        val side = min(src.width, src.height)
        val x0 = (src.width - side) / 2
        val y0 = (src.height - side) / 2
        val crop = Bitmap.createBitmap(src, x0, y0, side, side)
        val out = Bitmap.createScaledBitmap(crop, sz, sz, true)
        if (crop !== src && crop !== out) crop.recycle()
        return out
    }

    fun shutdown() {
        stop()
        try { segmenter.close() } catch (_: Throwable) {}
        procExecutor.execute { neuralAi.close() }
        procExecutor.shutdown()
    }
}
