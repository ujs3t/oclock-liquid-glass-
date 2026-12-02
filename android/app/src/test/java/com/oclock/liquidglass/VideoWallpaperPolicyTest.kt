package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class VideoWallpaperPolicyTest {
    @Test fun fiveSecondsIsTheMaximumClipLengthNotPlaybackWindow() {
        assertTrue(VideoWallpaperPolicy.accepts(5000, 1080, 1920, 1000000))
        assertTrue(VideoWallpaperPolicy.accepts(1000, 1920, 1080, 1000000))
        assertFalse(VideoWallpaperPolicy.accepts(5001, 1080, 1920, 1000000))
        assertFalse(VideoWallpaperPolicy.accepts(0, 1080, 1920, 1000000))
        assertEquals(10000L, VideoWallpaperPolicy.PLAY_WINDOW_MS)
    }
    @Test fun oversizeUnknownAnd4kSourcesAreRejectedBeforePlayback() {
        assertFalse(VideoWallpaperPolicy.accepts(4000, 3840, 2160, 1000000))
        assertFalse(VideoWallpaperPolicy.accepts(4000, 0, 1080, 1000000))
        assertFalse(VideoWallpaperPolicy.accepts(4000, 1080, 1920, 0))
        assertFalse(VideoWallpaperPolicy.accepts(4000, 1080, 1920, VideoWallpaperPolicy.MAX_BYTES + 1))
    }
    @Test fun noPlaybackWhenBackgroundScreenOffOrSavingPower() {
        for (resumed in listOf(false, true)) for (interactive in listOf(false, true))
            for (saver in listOf(false, true)) for (available in listOf(false, true)) {
                assertEquals(resumed && interactive && !saver && available,
                    VideoWallpaperPolicy.shouldPlay(resumed, interactive, saver, available))
            }
    }
    @Test fun glassSamplingIsBoundedRatherThanEveryDecodedFrame() {
        assertTrue(VideoWallpaperPolicy.SAMPLE_INTERVAL_MS >= 250L)
        assertTrue(VideoWallpaperPolicy.PLAY_WINDOW_MS / VideoWallpaperPolicy.SAMPLE_INTERVAL_MS <= 40)
    }
    @Test fun liveResizeUsesConfiguredBaselineAndNeverDoubleAppliesAutoFit() {
        val same = ClockStyleMath.previewScale(208f, 1f, 1.68f, 208f, 1f, 1.68f,
            230f, 200f, 350f, 500f)
        assertEquals(1f, same.first, 0.0001f)
        assertEquals(1f, same.second, 0.0001f)
        val taller = ClockStyleMath.previewScale(208f, 1f, 3.36f, 208f, 1f, 1.68f,
            230f, 200f, 350f, 500f)
        assertEquals(1f, taller.first, 0.0001f)
        assertEquals(2f, taller.second, 0.0001f)
        val limited = ClockStyleMath.previewScale(416f, 1f, 1.68f, 208f, 1f, 1.68f,
            230f, 200f, 230f, 500f)
        assertEquals(1f, limited.first, 0.0001f)
        assertEquals(1f, limited.second, 0.0001f)
    }
}
