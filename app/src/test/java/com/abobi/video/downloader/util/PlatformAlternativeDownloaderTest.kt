package com.abobi.video.downloader.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformAlternativeDownloaderTest {

    @Test
    fun `shortcode extraction works for all instagram url formats`() {
        assertEquals(
            "DcMXl1IPNtB",
            PlatformAlternativeDownloader.extractInstagramShortcode("https://www.instagram.com/reel/DcMXl1IPNtB/"),
        )
        assertEquals(
            "DcMXl1IPNtB",
            PlatformAlternativeDownloader.extractInstagramShortcode("https://www.instagram.com/nasa/reel/DcMXl1IPNtB/"),
        )
        assertEquals(
            "DcMXl1IPNtB",
            PlatformAlternativeDownloader.extractInstagramShortcode("https://www.instagram.com/p/DcMXl1IPNtB/?igsh=abc123"),
        )
        assertEquals(
            "DcMXl1IPNtB",
            PlatformAlternativeDownloader.extractInstagramShortcode("https://instagram.com/reels/DcMXl1IPNtB"),
        )
        assertEquals(
            "DcMXl1IPNtB",
            PlatformAlternativeDownloader.extractInstagramShortcode("https://www.instagram.com/tv/DcMXl1IPNtB/"),
        )
    }

    @Test
    fun `shortcode to media id conversion is mathematically exact`() {
        assertEquals("3403991024429580117", PlatformAlternativeDownloader.shortcodeToMediaId("C89Z801vj9V"))
    }

    @Test
    fun `fetch instagram real public reel succeeds via embed contextJSON`() {
        val result = PlatformAlternativeDownloader.fetchInstagram(
            "https://www.instagram.com/nasa/reel/DcMXl1IPNtB/",
            extractAudio = false,
        )
        assertTrue("Expected extraction to succeed: ${result.exceptionOrNull()?.message}", result.isSuccess)
        val payload = result.getOrThrow()
        assertEquals("DcMXl1IPNtB", payload.id)
        assertTrue(payload.videoUrl.isNotBlank())
        assertTrue(payload.videoUrl.contains(".mp4") || payload.videoUrl.contains("fbcdn.net"))
    }
}
