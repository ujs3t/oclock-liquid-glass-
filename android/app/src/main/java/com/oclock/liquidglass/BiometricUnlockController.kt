package com.oclock.liquidglass

import android.content.Context
import android.os.PowerManager
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle

/** Only the OS authentication callback may authorize an unlock. No fingerprint data is read. */
class BiometricUnlockController(
    private val activity: FragmentActivity,
    private val onState: (String) -> Unit,
    private val onVerified: (enabling: Boolean) -> Unit,
    private val onFallback: () -> Unit,
    private val onMessage: (String) -> Unit
) {
    private var prompt: BiometricPrompt? = null
    private var generation = 0L
    private var busy = false
    val isAuthenticating: Boolean get() = busy
    private val strong = BiometricManager.Authenticators.BIOMETRIC_STRONG

    fun available(): Boolean = BiometricManager.from(activity).canAuthenticate(strong) == BiometricManager.BIOMETRIC_SUCCESS

    fun start(enabling: Boolean = false) {
        if (busy || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (!available()) {
            onMessage("البصمة غير جاهزة. سجّل بصمة في إعدادات الهاتف، أو استخدم رمز الدخول")
            return
        }
        busy = true
        val token = ++generation
        onState("scanning")
        val current = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val interactive = (activity.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
                    val keyguard = activity.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
                    if (token != generation || !busy || !interactive || keyguard.isKeyguardLocked ||
                        !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                    busy = false
                    prompt = null
                    onState("success")
                    onVerified(enabling)
                }
                override fun onAuthenticationFailed() {
                    if (token != generation || !busy) return
                    onState("retry")
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (token != generation) return
                    busy = false
                    prompt = null
                    onState("idle")
                    if (!enabling && errorCode != BiometricPrompt.ERROR_CANCELED) onFallback()
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON && errorCode != BiometricPrompt.ERROR_CANCELED) {
                        onMessage("$errString · يمكنك استخدام رمز الدخول")
                    }
                }
            })
        prompt = current
        try {
            current.authenticate(BiometricPrompt.PromptInfo.Builder()
                .setTitle(if (enabling) "تفعيل الفتح بالبصمة" else "فتح OClock بالبصمة")
                .setSubtitle(devicePromptMessage())
                .setAllowedAuthenticators(strong)
                .setNegativeButtonText("استخدام رمز الدخول")
                .setConfirmationRequired(enabling)
                .build())
        } catch (_: Exception) {
            cancel()
            onMessage("تعذّر فتح نافذة البصمة. استخدم رمز الدخول")
        }
    }

    private fun devicePromptMessage(): CharSequence {
        // API 31 strings are supplied by the device for its enrolled modalities.
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                val manager = activity.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
                manager?.getStrings(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    ?.promptMessage?.let { return it }
            } catch (_: Exception) { /* Retain a neutral, accurate fallback. */ }
        }
        return "استخدم وسيلة التحقّق الحيوي المسجّلة · قفل واجهة التطبيق فقط"
    }

    fun cancel() {
        ++generation
        busy = false
        prompt?.cancelAuthentication()
        prompt = null
        onState("idle")
    }
}
