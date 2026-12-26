package com.oclock.liquidglass

import android.app.KeyguardManager
import android.content.Intent

/**
 * v1.9.99 — the app lock stops being a UI-only facade.
 *
 * The user is right: an unlock that only flips a boolean inside our own view can be bypassed
 * (another app, a stray intent, a modified build) and a PIN we compare ourselves is only as
 * strong as the process that holds it. The only credential Android actually protects is the
 * device credential, so with the app lock on we delegate the unlock to the system keyguard via
 * [KeyguardManager.createConfirmDeviceCredentialIntent]: the PIN / pattern / password / biometric
 * is entered in a SYSTEM window, verified by the system, and only `RESULT_OK` unlocks our UI.
 *
 * The in-app PIN remains only as a fallback for devices that have no secure keyguard at all —
 * in that case the app says so instead of pretending to be a lock.
 */
internal object DeviceCredentialGate {
    /** Result code slot for the system credential prompt (below the 16-bit limit). */
    const val REQUEST_CODE = 49311

    enum class Mode {
        /** No app lock configured — the swipe is the only gate (nothing to protect). */
        NONE,

        /** The device has a secure keyguard: Android verifies the unlock (recommended). */
        SYSTEM_CREDENTIAL,

        /** Device has no secure keyguard: the internal PIN is the only available fallback. */
        APP_PIN
    }

    fun isDeviceSecure(km: KeyguardManager?): Boolean =
        try {
            km?.isDeviceSecure == true
        } catch (_: Throwable) {
            false
        }

    /**
     * Pure decision, unit-tested on the JVM: the app lock only claims to be a lock when it can
     * lean on a real device credential.
     */
    fun mode(passcodeEnabled: Boolean, deviceSecure: Boolean): Mode = when {
        !passcodeEnabled -> Mode.NONE
        deviceSecure -> Mode.SYSTEM_CREDENTIAL
        else -> Mode.APP_PIN
    }

    /** True when a plain swipe must NOT unlock (a real credential has to be presented). */
    fun requiresCredential(mode: Mode): Boolean = mode != Mode.NONE

    fun confirmIntent(km: KeyguardManager?, title: String, description: String): Intent? =
        try {
            km?.createConfirmDeviceCredentialIntent(title, description)
        } catch (_: Throwable) {
            null
        }
}
