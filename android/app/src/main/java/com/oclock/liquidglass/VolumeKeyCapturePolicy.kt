package com.oclock.liquidglass

import android.content.Context
import android.media.AudioManager

/** Explicit, reversible opt-in for replacing Android's hardware-volume UI while OClock is active. */
internal object VolumeKeyCapturePolicy {
    private const val PREFS = "oclock_volume_keys"
    private const val KEY_ENABLED = "capture_hardware_volume_keys"

    fun isEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    /**
     * Match Android's usual stream choice without forcing media volume in every context:
     * calls/VoIP use voice-call, active media (including Bluetooth/cast playback) uses music,
     * and an idle device uses ring volume. DND and ringer policies remain owned by Android.
     */
    internal fun streamFor(mode: Int, musicActive: Boolean): Int = when {
        mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ->
            AudioManager.STREAM_VOICE_CALL
        mode == AudioManager.MODE_RINGTONE -> AudioManager.STREAM_RING
        musicActive -> AudioManager.STREAM_MUSIC
        else -> AudioManager.STREAM_RING
    }

    fun resolveStream(audio: AudioManager): Int = streamFor(
        mode = runCatching { audio.mode }.getOrDefault(AudioManager.MODE_NORMAL),
        musicActive = runCatching { audio.isMusicActive }.getOrDefault(false)
    )
}
