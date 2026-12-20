package com.oclock.liquidglass

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeKeyCapturePolicyTest {
    @Test fun callsAndVoipUseVoiceCallStream() {
        assertEquals(AudioManager.STREAM_VOICE_CALL, VolumeKeyCapturePolicy.streamFor(AudioManager.MODE_IN_CALL, true))
        assertEquals(AudioManager.STREAM_VOICE_CALL, VolumeKeyCapturePolicy.streamFor(AudioManager.MODE_IN_COMMUNICATION, false))
    }

    @Test fun activeMediaUsesMusicAndIdleDeviceUsesRing() {
        assertEquals(AudioManager.STREAM_MUSIC, VolumeKeyCapturePolicy.streamFor(AudioManager.MODE_NORMAL, true))
        assertEquals(AudioManager.STREAM_RING, VolumeKeyCapturePolicy.streamFor(AudioManager.MODE_NORMAL, false))
        assertEquals(AudioManager.STREAM_RING, VolumeKeyCapturePolicy.streamFor(AudioManager.MODE_RINGTONE, true))
    }
}
