package com.oclock.liquidglass

import android.graphics.Bitmap
import java.nio.ByteBuffer

object NativeGlass {
    val available: Boolean

    init {
        available = try {
            System.loadLibrary("oclock_glass")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic
    external fun setLatestVersion(version: Long)

    @JvmStatic
    external fun compute(
        packet: ByteArray,
        offset: Int,
        w: Int,
        h: Int,
        values: DoubleArray,
        version: Long
    ): Array<ByteArray>?

    /**
     * Ultra-fast direct Bitmap lock C++ field compute:
     * Reads [alphaBmp] (ARGB_8888 opaque R-channel mask), stores smooth SDF normal (G, B), and writes
     * (R=dispX, G=dispY, B=(depth+4)*7, A=255) directly into [outFieldBmp] without PNG encode/decode.
     */
    @JvmStatic
    external fun computeClockField(
        alphaBmp: Bitmap,
        outFieldBmp: Bitmap,
        ss: Double,
        ior: Double,
        thickness: Double,
        bezel: Double,
        surfaceKind: Int,
        version: Long
    ): Double

    /**
     * API 26-32 fallback: direct native C++ refraction + gradient tint + inner rim into [outBmp].
     */
    @JvmStatic
    external fun renderClockCpuFallback(
        alphaBmp: Bitmap,
        fieldBmp: Bitmap,
        wallBmp: Bitmap,
        outBmp: Bitmap,
        dstX: Float,
        dstY: Float,
        dstW: Float,
        dstH: Float,
        wallLeft: Float,
        wallTop: Float,
        wallScaleX: Float,
        wallScaleY: Float,
        maxAbsPx: Float,
        ss: Float,
        topColor: Int,
        botColor: Int,
        shadowOp: Float,
        shadowTopColor: Int,
        innerColor: Int,
        innerThick: Float,
        innerOp: Float,
        innerAngleDeg: Float,
        innerFade: Float,
        glassAmt: Float,
        glassMode: Float,
        bevelWidth: Float
    ): Boolean

    /**
     * API 26-32 fallback: direct native C++ card Snell refraction + rim highlight into [outBmp].
     */
    @JvmStatic
    external fun renderCardCpuFallback(
        wallBmp: Bitmap,
        outBmp: Bitmap,
        cardX: Float,
        cardY: Float,
        cardW: Float,
        cardH: Float,
        radiusPx: Float,
        wallLeft: Float,
        wallTop: Float,
        wallScaleX: Float,
        wallScaleY: Float,
        bezelPx: Float,
        thickPx: Float,
        ior: Float,
        glassBgColor: Int,
        shadowInt: Float
    ): Boolean

    @JvmStatic
    external fun blurRgbaBitmap(
        srcBmp: Bitmap,
        dstBmp: Bitmap,
        radius: Int
    ): Boolean

    @JvmStatic
    external fun computeHistogram(
        sampleBmp: Bitmap,
        outBins256: IntArray
    )

    @JvmStatic
    external fun extractYuv420Tight(
        yBuf: ByteBuffer,
        yRowStride: Int,
        uBuf: ByteBuffer,
        vBuf: ByteBuffer,
        uvRowStride: Int,
        uvPixStride: Int,
        w: Int,
        h: Int,
        outPacked: ByteArray
    ): Boolean

    // Stage 0: Multi-threaded 6-frame sub-pixel alignment & exposure burst fusion
    @JvmStatic
    external fun fuseBurst6Frames(
        packedFrames: Array<ByteArray>,
        srcW: Int,
        srcH: Int,
        rotDeg: Int,
        mirrorX: Boolean,
        evOffsets: FloatArray,
        mode: Int,
        aiEnabled: Boolean,
        targetAspect: Float,
        maxOutDim: Int,
        outOriginalPreviewBmp: Bitmap?,
        outDims4: IntArray,
        outStats4: FloatArray
    ): Long

    // Stage 1 AI (FSRCNN_x2 Super-Resolution) native grid & zero-seam halo tiles
    @JvmStatic
    external fun prepareSrGrid(
        sessionPtr: Long,
        srInW: Int,
        srInH: Int
    ): Boolean

    @JvmStatic
    external fun copySrTileInput(
        sessionPtr: Long,
        tileX: Int,
        tileY: Int,
        outTile528FloatBuf: ByteBuffer
    ): Boolean

    @JvmStatic
    external fun commitSrTileOutput(
        sessionPtr: Long,
        tileX: Int,
        tileY: Int,
        inTile1056FloatBuf: ByteBuffer
    ): Boolean

    // Stage 2 AI (Zero-DCE++ lighting + Image-Adaptive-3DLUT realistic color)
    @JvmStatic
    external fun fillRgb256Sample(
        sessionPtr: Long,
        fromStage: Int,
        out256FloatBuf: ByteBuffer,
        outStats4: FloatArray
    ): Boolean

    @JvmStatic
    external fun applyStage2LightingAnd3dLut(
        sessionPtr: Long,
        dceCurves256FloatBuf: ByteBuffer?,
        dceAlpha: Float,
        fusedLut33Arr: FloatArray?,
        lutBlend: Float
    ): Boolean

    // Stage 3 AI (NIMA Quality Critic & Auto-Refiner) + final render
    @JvmStatic
    external fun prepareCriticSample224(
        sessionPtr: Long,
        applyRefinementCandidate: Boolean,
        out224FloatBuf: ByteBuffer
    ): Boolean

    @JvmStatic
    external fun finalizePhotonicOutput(
        sessionPtr: Long,
        applyCriticRefinement: Boolean,
        subjectMaskBmp: Bitmap?,
        mode: Int,
        style: Int,
        bokehStrength: Float
    ): Bitmap?

    @JvmStatic
    external fun releasePhotonicSession(sessionPtr: Long)
}
