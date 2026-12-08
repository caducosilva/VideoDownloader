package com.abobi.video.downloader.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Naming rules: YouTube and YouTube Music keep the real track name so a music library
 * stays readable; every other platform gets an opaque `<uuid>_<yyyyMMddHHmmss>` name.
 */
class DownloadFileNamingTest {

    private val opaqueName = Regex("^[0-9a-f]{32}_\\d{14}$")

    @Test
    fun `random basename is a uuid plus a timestamp`() {
        val name = FileUtil.buildUniqueDownloadBaseName()
        assertTrue("unexpected basename: $name", opaqueName.matches(name))
    }

    @Test
    fun `random basename encodes the given instant`() {
        // 2026-08-13 14:25:30 local time
        val calendar = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.AUGUST, 13, 14, 25, 30)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val name = FileUtil.buildUniqueDownloadBaseName(timestamp = calendar.timeInMillis)
        assertTrue("unexpected basename: $name", name.endsWith("_20260813142530"))
    }

    @Test
    fun `two random basenames never collide`() {
        val names = List(500) { FileUtil.buildUniqueDownloadBaseName() }
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun `random basename carries no metadata`() {
        val name = FileUtil.buildUniqueDownloadBaseName()
        assertFalse(name.contains("caducosilva"))
        assertFalse(name.contains("instagram", ignoreCase = true))
    }

    @Test
    fun `youtube basename keeps uploader and title`() {
        val name = FileUtil.buildTitleDownloadBaseName(
            uploader = "Some Artist",
            title = "Some Track",
        )
        assertEquals("Some_Artist_Some_Track", name)
    }

    @Test
    fun `youtube basename keeps accented letters`() {
        // Escaped rather than literal so the source encoding cannot skew the test:
        // U+00E7 = c-cedilla, U+00E3 = a-tilde.
        val cedilla = '\u00e7'
        val aTilde = '\u00e3'
        val name = FileUtil.buildTitleDownloadBaseName(
            uploader = null,
            title = "Cora${cedilla}${aTilde}o Selvagem",
        )
        assertEquals("Cora${cedilla}${aTilde}o_Selvagem", name)
    }

    @Test
    fun `youtube basename drops unsafe characters`() {
        val name = FileUtil.buildTitleDownloadBaseName(
            uploader = null,
            title = "AC/DC: Back in Black (Official)",
        )
        assertFalse(name.contains("/"))
        assertFalse(name.contains(":"))
        assertTrue(name.startsWith("AC_DC"))
    }

    @Test
    fun `youtube basename falls back to the opaque name without a title`() {
        val name = FileUtil.buildTitleDownloadBaseName(uploader = "Someone", title = "")
        assertTrue("unexpected fallback: $name", opaqueName.matches(name))
    }

    @Test
    fun `youtube extractor key is recognised without touching Uri`() {
        assertTrue(FileUtil.isYoutubeSource(webpageUrl = null, extractorKey = "Youtube"))
        assertTrue(FileUtil.isYoutubeSource(webpageUrl = null, extractorKey = "YoutubeTab"))
        assertTrue(FileUtil.isYoutubeSource(webpageUrl = null, extractorKey = "YoutubeMusicSearchURL"))
    }

    @Test
    fun `other extractors are not youtube`() {
        assertFalse(FileUtil.isYoutubeSource(webpageUrl = null, extractorKey = "Instagram"))
        assertFalse(FileUtil.isYoutubeSource(webpageUrl = null, extractorKey = "TikTok"))
        assertFalse(FileUtil.isYoutubeSource(webpageUrl = null, extractorKey = null))
    }

    @Test
    fun `sanitizer collapses runs of underscores but keeps hyphens`() {
        // Spaces become underscores and runs collapse; hyphens are legal filename
        // characters and survive untouched.
        assertEquals("a_b", FileUtil.sanitizeFilenamePart("a    b"))
        assertEquals("a_-_b", FileUtil.sanitizeFilenamePart("a _-_ b"))
        assertEquals("a-b", FileUtil.sanitizeFilenamePart("a-b"))
        assertNotEquals("", FileUtil.sanitizeFilenamePart("!!!"))
    }
}
