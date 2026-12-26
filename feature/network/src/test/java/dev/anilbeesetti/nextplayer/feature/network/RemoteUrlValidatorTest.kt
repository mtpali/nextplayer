package dev.anilbeesetti.nextplayer.feature.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteUrlValidatorTest {
    @Test
    fun `playback accepts supported remote schemes`() {
        assertTrue(isValidPlayableUrl("https://cdn.example.com/video.m3u8"))
        assertTrue(isValidPlayableUrl("http://example.com/video.mp4"))
        assertTrue(isValidPlayableUrl("rtsp://camera.example.com/live"))
    }

    @Test
    fun `playback rejects local files and malformed links`() {
        assertFalse(isValidPlayableUrl("file:///sdcard/video.mp4"))
        assertFalse(isValidPlayableUrl("https:///missing-host.mp4"))
        assertFalse(isValidPlayableUrl("not a url"))
    }
}
