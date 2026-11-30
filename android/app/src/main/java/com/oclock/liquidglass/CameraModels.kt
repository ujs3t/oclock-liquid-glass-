package com.oclock.liquidglass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import java.util.Locale
import kotlin.math.roundToInt

enum class CameraMode(val engineId: Int, val label: String, val arLabel: String) {
    NIGHT(2, "NIGHT", "ليلي"),
    PORTRAIT(1, "PORTRAIT", "بورتريه"),
    PHOTO(0, "PHOTO", "صورة"),
    PRO(3, "PRO", "PRO")
}

enum class PhotographicStyle(val id: Int, val title: String, val arTitle: String, val swatchColor: Int) {
    STANDARD(0, "Standard", "قياسي", Color.WHITE),
    RICH_CONTRAST(1, "Rich", "غني", 0xFFE2E8F0.toInt()),
    VIBRANT(2, "Vibrant", "حيوي", 0xFF38BDF8.toInt()),
    WARM(3, "Warm", "دافئ", 0xFFFBBF24.toInt()),
    COOL(4, "Cool", "بارد", 0xFF60A5FA.toInt()),
    MONO(5, "Mono", "أحادي", 0xFF94A3B8.toInt())
}

enum class CameraAspect(val ratio: Float, val label: String) {
    RATIO_4_3(4f / 3f, "4:3"),
    RATIO_16_9(16f / 9f, "16:9"),
    RATIO_1_1(1f, "1:1")
}

enum class CameraFormat(val badge: String, val sub: String, val saveRaw: Boolean) {
    JPEG_24("JPEG", "24", false),
    AI_HDR("AI+", "HDR", false),
    RAW_PLUS("RAW", "+AI", true)
}

enum class CameraFlashMode(val label: String) {
    AUTO("تلقائي"),
    ON("تشغيل"),
    OFF("إيقاف")
}

data class CameraLensOption(
    val zoomFactor: Float,
    val label: String,
    val cameraId: String,
    val relativeZoomInCamera: Float
)

data class CameraTelemetry(
    val iso: Int = 100,
    val shutterNs: Long = 8_333_333L,
    val evDisplay: Float = 0f,
    val focusDist: Float = 0f,
    val wbKelvin: Int = 5200,
    val zoomFactor: Float = 1.0f,
    val manualIso: Int? = null,
    val manualShutterNs: Long? = null,
    val manualFocusDist: Float? = null,
    val manualWbKelvin: Int? = null,
    val minEv: Int = -12,
    val maxEv: Int = 12,
    val evStep: Float = 0.333f,
    val minIso: Int = 50,
    val maxIso: Int = 3200,
    val minShutterNs: Long = 125_000L,
    val maxShutterNs: Long = 500_000_000L,
    val minFocusDist: Float = 10f,
    val supportsManualSensor: Boolean = false,
    val supportsManualFocus: Boolean = false,
    val supportsRaw: Boolean = false
) {
    fun formattedShutter(): String {
        val ns = manualShutterNs ?: shutterNs
        if (ns <= 0L) return "1/120"
        val sec = ns / 1_000_000_000.0
        return if (sec >= 0.4) {
            String.format(Locale.US, "%.1fs", sec)
        } else {
            val denom = (1.0 / sec).roundToInt().coerceAtLeast(1)
            "1/$denom"
        }
    }

    fun formattedIso(): String = (manualIso ?: iso).toString()

    fun formattedEv(): String {
        val v = if (kotlin.math.abs(evDisplay) < 0.05f) 0f else evDisplay
        return if (v > 0.05f) String.format(Locale.US, "+%.1f", v)
        else String.format(Locale.US, "%.1f", v)
    }

    fun formattedFocus(): String {
        val f = manualFocusDist ?: focusDist
        return if (manualFocusDist == null && f < 0.05f) "AUTO"
        else String.format(Locale.US, "%.2f", (1f - (f / kotlin.math.max(0.5f, minFocusDist)).coerceIn(0f, 1f)))
    }
}

data class CapturedPhotoRecord(
    val uri: Uri?,
    val thumbBmp: Bitmap,
    val rawCompareBmp: Bitmap,
    val enhancedPreviewBmp: Bitmap,
    val width: Int,
    val height: Int,
    val modeLabel: String,
    val styleLabel: String,
    val iso: Int,
    val shutterText: String,
    val lensLabel: String,
    val framesFused: Int,
    val aiApplied: Boolean,
    val subjectUsed: Boolean,
    val rawSaved: Boolean,
    val criticScore: Float = 0f,
    val criticAdjusted: Boolean = false,
    val aiSummary: String = "",
    val processingMs: Long = 0L,
    val timestampMs: Long = System.currentTimeMillis()
)

class CameraSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("oclock_pro_cam_v1", Context.MODE_PRIVATE)

    var mode: CameraMode = CameraMode.entries.getOrElse(prefs.getInt("mode", CameraMode.PHOTO.ordinal)) { CameraMode.PHOTO }
    var style: PhotographicStyle = PhotographicStyle.entries.getOrElse(prefs.getInt("style", 0)) { PhotographicStyle.STANDARD }
    var aspect: CameraAspect = CameraAspect.entries.getOrElse(prefs.getInt("aspect", 0)) { CameraAspect.RATIO_4_3 }
    var format: CameraFormat = CameraFormat.entries.getOrElse(prefs.getInt("format", 0)) { CameraFormat.JPEG_24 }
    var flash: CameraFlashMode = CameraFlashMode.entries.getOrElse(prefs.getInt("flash", 0)) { CameraFlashMode.AUTO }
    var timerSec: Int = prefs.getInt("timerSec", 0)
    var aiEnabled: Boolean = prefs.getBoolean("aiEnabled", true)
    var aiStrength: Float = prefs.getFloat("aiStrength", 0.92f).coerceIn(0f, 1.25f)
    var bokehStrength: Float = prefs.getFloat("bokehStrength", 0.72f).coerceIn(0.15f, 1.0f)
    var gridEnabled: Boolean = prefs.getBoolean("gridEnabled", true)
    var histogramEnabled: Boolean = prefs.getBoolean("histogramEnabled", false)
    var proTelemetryOpen: Boolean = prefs.getBoolean("proTelemetryOpen", false)
    var macroEnabled: Boolean = prefs.getBoolean("macroEnabled", false)

    fun save() {
        prefs.edit()
            .putInt("mode", mode.ordinal)
            .putInt("style", style.ordinal)
            .putInt("aspect", aspect.ordinal)
            .putInt("format", format.ordinal)
            .putInt("flash", flash.ordinal)
            .putInt("timerSec", timerSec)
            .putBoolean("aiEnabled", aiEnabled)
            .putFloat("aiStrength", aiStrength)
            .putFloat("bokehStrength", bokehStrength)
            .putBoolean("gridEnabled", gridEnabled)
            .putBoolean("histogramEnabled", histogramEnabled)
            .putBoolean("proTelemetryOpen", proTelemetryOpen)
            .putBoolean("macroEnabled", macroEnabled)
            .apply()
    }
}
