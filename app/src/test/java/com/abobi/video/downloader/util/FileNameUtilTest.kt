package com.abobi.video.downloader.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNameUtilTest {
    @Test
    fun sanitizeKeepsOnlySafeChars() {
        val result = FileUtil.sanitizeFilenamePart("Video by @user! 😀 /path")
        assertTrue(result.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertFalse(result.contains(" "))
        assertFalse(result.contains("@"))
        assertFalse(result.contains("/"))
    }

    @Test
    fun uniqueNamesDifferForSameCreator() {
        val a = FileUtil.buildUniqueDownloadBaseName(uuid = "11111111")
        val b = FileUtil.buildUniqueDownloadBaseName(uuid = "22222222")
        assertTrue(a != b)
        assertTrue(a.startsWith("11111111_"))
        assertTrue(b.startsWith("22222222_"))
    }

    @Test
    fun uniqueNamesLeakNoCreatorOrTitle() {
        // Non-YouTube downloads must not carry the profile handle or the caption.
        val name = FileUtil.buildUniqueDownloadBaseName()
        assertFalse(name.contains("ryan_samuel8"))
        assertFalse(name.contains("Video", ignoreCase = true))
    }
}
