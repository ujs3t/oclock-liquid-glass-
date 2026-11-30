package com.oclock.liquidglass

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 100%-Free On-Device 4-Stage Neural Computational Photography Pipeline:
 * - Stage 0 (Native C++17 MT): 6-Frame Sub-Pixel Alignment & Burst Fusion
 * - Stage 1 AI: FSRCNN_x2 Neural Super-Resolution (GPU Delegate + XNNPACK fallback)
 * - Stage 2 AI: Zero-DCE++ Spatial Lighting Curves + Image-Adaptive-3DLUT Color AI
 * - Stage 3 AI: NIMA Technical Quality Critic & Closed-Loop Auto-Refiner
 */
class NeuralPhotonicProcessor(context: Context) {

    data class PipelineResult(
        val bitmap: Bitmap?,
        val srApplied: Boolean,
        val lightingColorApplied: Boolean,
        val criticScore: Float,
        val criticAdjusted: Boolean,
        val aiSummary: String,
        val elapsedMs: Long
    )

    private val appContext = context.applicationContext
    private val runLock = Any()

    private var initialized = false
    private var initFailed = false

    private var srGpuDelegate: GpuDelegate? = null
    private var srUsingGpu = false
    private var srInterpreter: Interpreter? = null
    private var dceInterpreter: Interpreter? = null
    private var lutClsInterpreter: Interpreter? = null
    private var criticInterpreter: Interpreter? = null
    private var lutBasis3: FloatArray? = null

    // Persistent direct buffers (zero per-capture GC allocation!)
    private var srInBuf: ByteBuffer? = null
    private var srOutBuf: ByteBuffer? = null
    private var rgb256InBuf: ByteBuffer? = null
    private var dce256OutBuf: ByteBuffer? = null
    private var critic224InBuf: ByteBuffer? = null
    private val lutWeightsOut = Array(1) { FloatArray(3) }
    private val criticScoresOut = Array(1) { FloatArray(10) }
    private val fusedLutBuf = FloatArray(LUT_SINGLE_FLOATS)
    private val stageStats4 = FloatArray(4)

    fun warmupOnCurrentThread() {
        synchronized(runLock) {
            ensureInitialized()
        }
    }

    private fun ensureInitialized() {
        if (initialized || initFailed) return
        try {
            srInBuf = ByteBuffer.allocateDirect(SR_IN_TILE * SR_IN_TILE * 4).order(ByteOrder.nativeOrder())
            srOutBuf = ByteBuffer.allocateDirect(SR_OUT_TILE * SR_OUT_TILE * 4).order(ByteOrder.nativeOrder())
            rgb256InBuf = ByteBuffer.allocateDirect(256 * 256 * 3 * 4).order(ByteOrder.nativeOrder())
            dce256OutBuf = ByteBuffer.allocateDirect(256 * 256 * 3 * 4).order(ByteOrder.nativeOrder())
            critic224InBuf = ByteBuffer.allocateDirect(224 * 224 * 3 * 4).order(ByteOrder.nativeOrder())

            lutBasis3 = loadLutBasisFp16("models/ai_color_3dlut_basis.bin")

            // Stage 1 SR: Prefer GPU Delegate on this thread with seamless XNNPACK 4-thread CPU fallback
            srInterpreter = createSrInterpreter()

            // Stage 2 & 3 lightweight 256x256 / 224x224 CNNs run blazing fast (<45ms) on XNNPACK CPU
            val cpuOpts = Interpreter.Options().setNumThreads(4).setUseXNNPACK(true)
            dceInterpreter = Interpreter(loadModelBuffer("models/ai_lighting_zerodce.tflite"), cpuOpts)
            lutClsInterpreter = Interpreter(loadModelBuffer("models/ai_color_3dlut_cls.tflite"), cpuOpts)
            criticInterpreter = Interpreter(loadModelBuffer("models/ai_critic_nima.tflite"), cpuOpts)

            initialized = true
        } catch (_: Throwable) {
            initFailed = true
        }
    }

    private fun createSrInterpreter(): Interpreter? {
        val modelBuf = loadModelBuffer("models/ai_sr_fsrcnn_x2.tflite")
        var gpu: GpuDelegate? = null
        try {
            val compat = CompatibilityList()
            if (compat.isDelegateSupportedOnThisDevice) {
                gpu = GpuDelegate(compat.bestOptionsForThisDevice)
                val opts = Interpreter.Options().addDelegate(gpu)
                val interp = Interpreter(modelBuf, opts)
                srGpuDelegate = gpu
                srUsingGpu = true
                return interp
            }
        } catch (_: Throwable) {
            try { gpu?.close() } catch (_: Throwable) {}
            srGpuDelegate = null
            srUsingGpu = false
        }
        return Interpreter(
            modelBuf,
            Interpreter.Options().setNumThreads(4).setUseXNNPACK(true)
        )
    }

    fun processSession(
        sessionPtr: Long,
        baseW: Int,
        baseH: Int,
        outW: Int,
        outH: Int,
        initialMeanY: Float,
        framesFused: Int,
        mode: CameraMode,
        style: PhotographicStyle,
        aiEnabled: Boolean,
        aiStrength: Float,
        bokehStrength: Float,
        subjectMask: Bitmap?
    ): PipelineResult {
        val tStart = SystemClock.uptimeMillis()
        var consumed = false
        synchronized(runLock) {
            try {
                if (!aiEnabled) {
                    val bmp = NativeGlass.finalizePhotonicOutput(
                        sessionPtr, false, subjectMask, mode.engineId, style.id, bokehStrength
                    )
                    consumed = true
                    val ms = SystemClock.uptimeMillis() - tStart
                    return PipelineResult(
                        bitmap = bmp,
                        srApplied = false,
                        lightingColorApplied = false,
                        criticScore = 0f,
                        criticAdjusted = false,
                        aiSummary = "${framesFused}x Fusion",
                        elapsedMs = ms
                    )
                }

                ensureInitialized()

                var srApplied = false
                var dceApplied = false
                var lutApplied = false
                var criticScore = 0f
                var criticAdjusted = false

                // ── AI Stage 1: Real FSRCNN_x2 Neural Super-Resolution ──
                val srInterp = srInterpreter
                val srIn = srInBuf
                val srOut = srOutBuf
                if (srInterp != null && srIn != null && srOut != null && aiStrength >= 0.45f) {
                    var srInW = max(32, (outW / 2) and -2)
                    var srInH = max(32, (outH / 2) and -2)
                    val maxSrEdge = if (srUsingGpu) 2048 else 1536
                    val curMax = max(srInW, srInH)
                    if (curMax > maxSrEdge) {
                        val sc = maxSrEdge.toFloat() / curMax.toFloat()
                        srInW = max(32, (srInW * sc).roundToInt() and -2)
                        srInH = max(32, (srInH * sc).roundToInt() and -2)
                    }
                    if (NativeGlass.prepareSrGrid(sessionPtr, srInW, srInH)) {
                        var tilesOk = 0
                        var ty = 0
                        while (ty < srInH) {
                            var tx = 0
                            while (tx < srInW) {
                                if (NativeGlass.copySrTileInput(sessionPtr, tx, ty, srIn)) {
                                    srIn.rewind()
                                    srOut.rewind()
                                    srInterp.run(srIn, srOut)
                                    srOut.rewind()
                                    if (NativeGlass.commitSrTileOutput(sessionPtr, tx, ty, srOut)) {
                                        tilesOk++
                                    }
                                }
                                tx += 512
                            }
                            ty += 512
                        }
                        srApplied = tilesOk > 0
                    }
                }

                // ── AI Stage 2: Zero-DCE++ Lighting + Image-Adaptive-3DLUT Color AI ──
                val rgbIn = rgb256InBuf
                val dceOut = dce256OutBuf
                var dceBufToPass: ByteBuffer? = null
                var dceAlpha = 0f
                var lutToPass: FloatArray? = null
                var lutBlend = 0f

                if (rgbIn != null && NativeGlass.fillRgb256Sample(sessionPtr, 0, rgbIn, stageStats4)) {
                    val meanY = stageStats4[0].coerceIn(0f, 1f)
                    val dceInterp = dceInterpreter
                    if (dceInterp != null && dceOut != null) {
                        rgbIn.rewind()
                        dceOut.rewind()
                        dceInterp.run(rgbIn, dceOut)
                        dceOut.rewind()
                        val modeBoost = if (mode == CameraMode.NIGHT) 0.14f else 0.0f
                        dceAlpha = (((0.48f - meanY) / 0.28f + modeBoost) * aiStrength).coerceIn(0.05f, 1.0f)
                        dceBufToPass = dceOut
                        dceApplied = true
                    }

                    val lutInterp = lutClsInterpreter
                    val basis = lutBasis3
                    if (lutInterp != null && basis != null) {
                        rgbIn.rewind()
                        lutWeightsOut[0].fill(0f)
                        lutInterp.run(rgbIn, lutWeightsOut)
                        val w0 = lutWeightsOut[0][0]
                        val w1 = lutWeightsOut[0][1]
                        val w2 = lutWeightsOut[0][2]
                        val off1 = LUT_SINGLE_FLOATS
                        val off2 = LUT_SINGLE_FLOATS * 2
                        for (i in 0 until LUT_SINGLE_FLOATS) {
                            fusedLutBuf[i] = w0 * basis[i] + w1 * basis[off1 + i] + w2 * basis[off2 + i]
                        }
                        val baseLutBlend = if (meanY < 0.22f) 0.54f else 0.74f
                        lutBlend = (baseLutBlend * aiStrength).coerceIn(0f, 0.85f)
                        lutToPass = fusedLutBuf
                        lutApplied = lutBlend > 0.01f
                    }
                }

                NativeGlass.applyStage2LightingAnd3dLut(
                    sessionPtr, dceBufToPass, dceAlpha, lutToPass, lutBlend
                )

                // ── AI Stage 3: NIMA Technical Critic Inspection & Closed-Loop Auto-Refiner ──
                val criticInterp = criticInterpreter
                val criticBuf = critic224InBuf
                if (criticInterp != null && criticBuf != null) {
                    if (NativeGlass.prepareCriticSample224(sessionPtr, false, criticBuf)) {
                        val scoreInit = scoreCriticSample(criticInterp, criticBuf)
                        criticScore = scoreInit
                        if (NativeGlass.prepareCriticSample224(sessionPtr, true, criticBuf)) {
                            val scoreRefined = scoreCriticSample(criticInterp, criticBuf)
                            if (scoreRefined >= scoreInit - 0.015f) {
                                criticAdjusted = true
                                criticScore = scoreRefined
                            }
                        }
                    }
                }

                val outBmp = NativeGlass.finalizePhotonicOutput(
                    sessionPtr, criticAdjusted, subjectMask, mode.engineId, style.id, bokehStrength
                )
                consumed = true
                val ms = SystemClock.uptimeMillis() - tStart
                val summary = buildSummary(framesFused, srApplied, dceApplied, lutApplied, criticScore, criticAdjusted)
                return PipelineResult(
                    bitmap = outBmp,
                    srApplied = srApplied,
                    lightingColorApplied = dceApplied || lutApplied,
                    criticScore = criticScore,
                    criticAdjusted = criticAdjusted,
                    aiSummary = summary,
                    elapsedMs = ms
                )
            } finally {
                if (!consumed) {
                    NativeGlass.releasePhotonicSession(sessionPtr)
                }
            }
        }
    }

    private fun scoreCriticSample(interp: Interpreter, inputBuf: ByteBuffer): Float {
        inputBuf.rewind()
        criticScoresOut[0].fill(0f)
        interp.run(inputBuf, criticScoresOut)
        var score = 0f
        val probs = criticScoresOut[0]
        for (i in probs.indices) {
            score += (i + 1) * probs[i]
        }
        return score
    }

    private fun buildSummary(
        frames: Int,
        sr: Boolean,
        dce: Boolean,
        lut: Boolean,
        criticScore: Float,
        adjusted: Boolean
    ): String {
        val parts = mutableListOf<String>()
        parts.add("${frames}x Fusion")
        if (sr) parts.add("FSRCNN")
        if (dce || lut) parts.add(if (dce && lut) "DCE+3DLUT" else if (dce) "DCE" else "3DLUT")
        if (criticScore > 0.1f) {
            val adjTag = if (adjusted) " (مُعدّل)" else ""
            parts.add(String.format(Locale.US, "Critic %.1f/10%s", criticScore, adjTag))
        }
        return parts.joinToString(" • ")
    }

    private fun loadModelBuffer(assetPath: String): ByteBuffer {
        try {
            appContext.assets.openFd(assetPath).use { afd ->
                FileInputStream(afd.fileDescriptor).use { fis ->
                    return fis.channel.map(
                        java.nio.channels.FileChannel.MapMode.READ_ONLY,
                        afd.startOffset,
                        afd.declaredLength
                    )
                }
            }
        } catch (_: Throwable) {
            val bytes = appContext.assets.open(assetPath).use { it.readBytes() }
            return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
                put(bytes)
                rewind()
            }
        }
    }

    private fun loadLutBasisFp16(assetPath: String): FloatArray {
        val raw = appContext.assets.open(assetPath).use { it.readBytes() }
        val total = LUT_SINGLE_FLOATS * 3
        val out = FloatArray(total)
        val count = min(total, raw.size / 2)
        for (i in 0 until count) {
            val lo = raw[i * 2].toInt() and 0xFF
            val hi = raw[i * 2 + 1].toInt() and 0xFF
            out[i] = halfToFloat((hi shl 8) or lo)
        }
        return out
    }

    private fun halfToFloat(h: Int): Float {
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x03FF
        return when (exp) {
            0 -> {
                if (mant == 0) java.lang.Float.intBitsToFloat(sign)
                else {
                    var m = mant
                    var e = 127 - 15 + 1
                    while ((m and 0x0400) == 0) {
                        m = m shl 1
                        e--
                    }
                    m = m and 0x03FF
                    java.lang.Float.intBitsToFloat(sign or (e shl 23) or (m shl 13))
                }
            }
            31 -> java.lang.Float.intBitsToFloat(sign or 0x7F800000 or (mant shl 13))
            else -> java.lang.Float.intBitsToFloat(sign or ((exp + (127 - 15)) shl 23) or (mant shl 13))
        }
    }

    fun close() {
        synchronized(runLock) {
            try { srInterpreter?.close() } catch (_: Throwable) {}
            try { dceInterpreter?.close() } catch (_: Throwable) {}
            try { lutClsInterpreter?.close() } catch (_: Throwable) {}
            try { criticInterpreter?.close() } catch (_: Throwable) {}
            try { srGpuDelegate?.close() } catch (_: Throwable) {}
            srInterpreter = null
            dceInterpreter = null
            lutClsInterpreter = null
            criticInterpreter = null
            srGpuDelegate = null
            initialized = false
        }
    }

    companion object {
        private const val SR_IN_TILE = 528
        private const val SR_OUT_TILE = 1056
        private const val LUT_SINGLE_FLOATS = 3 * 33 * 33 * 33
    }
}
