package com.oclock.liquidglass

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.biometric.BiometricManager

/** Public capability checks. Build identity stays local and is only displayed in settings. */
internal data class BiometricDeviceProfile(
    val manufacturer: String,
    val model: String,
    val fingerprintHardware: Boolean,
    val strongStatus: Int,
    val weakStatus: Int
) {
    val ready: Boolean get() = strongStatus == BiometricManager.BIOMETRIC_SUCCESS
    fun description(): String {
        val capability = when {
            ready -> "التحقّق الحيوي القوي جاهز"
            strongStatus == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "سجّل بصمة أو وسيلة حيوية قوية في إعدادات الهاتف"
            strongStatus == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "لا توجد وسيلة حيوية قوية مدعومة"
            weakStatus == BiometricManager.BIOMETRIC_SUCCESS -> "يتوفر تحقق حيوي، لكن جاهزية التحقّق القوي غير مؤكدة"
            else -> "التحقّق الحيوي غير جاهز حاليًا؛ استخدم رمز الدخول"
        }
        val hardware = if (fingerprintHardware) "الهاتف يعلن وجود حساس إصبع" else "الهاتف لا يعلن وجود حساس إصبع؛ قد يدعم وسيلة أخرى"
        return "$manufacturer $model · Android ${Build.VERSION.RELEASE}\n$hardware\n$capability\n\nمكان الحساس: يديره النظام، ولا يكشف التطبيق إحداثياته تلقائيًا."
    }
    companion object {
        fun inspect(context: Context): BiometricDeviceProfile {
            val manager = BiometricManager.from(context)
            return BiometricDeviceProfile(Build.MANUFACTURER, Build.MODEL,
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT),
                manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG),
                manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK))
        }
    }
}
