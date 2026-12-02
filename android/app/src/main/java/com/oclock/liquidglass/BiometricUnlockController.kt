package com.oclock.liquidglass

import android.content.Context
import android.os.PowerManager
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
                    if (token != generation || !busy || !interactive ||
                        !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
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
                    if (errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON && !enabling) onFallback()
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
                .setSubtitle("استخدم بصمة الجهاز المسجّلة · قفل واجهة التطبيق فقط")
                .setAllowedAuthenticators(strong)
                .setNegativeButtonText("استخدام رمز الدخول")
                .setConfirmationRequired(true)
                .build())
        } catch (_: Exception) {
            cancel()
            onMessage("تعذّر فتح نافذة البصمة. استخدم رمز الدخول")
        }
    }

    fun cancel() {
        ++generation
        busy = false
        prompt?.cancelAuthentication()
        prompt = null
        onState("idle")
    }
}
