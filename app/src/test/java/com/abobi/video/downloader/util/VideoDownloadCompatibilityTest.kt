package com.abobi.video.downloader.util

import com.abobi.video.downloader.util.DownloadUtil.DownloadPreferences
import com.abobi.video.downloader.util.DownloadUtil.addOptionsForVideoDownloads
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoDownloadCompatibilityTest {

    private fun createTestPreferences(
        mergeToMkv: Boolean = false,
        videoFormat: Int = FORMAT_COMPATIBILITY,
        extractAudio: Boolean = false,
    ) = DownloadPreferences(
        extractAudio = extractAudio,
        createThumbnail = false,
        downloadPlaylist = false,
        subdirectoryExtractor = false,
        subdirectoryPlaylistTitle = false,
        commandDirectory = "",
        downloadSubtitle = false,
        embedSubtitle = false,
        keepSubtitle = false,
        subtitleLanguage = "",
        autoSubtitle = false,
        autoTranslatedSubtitles = false,
        convertSubtitle = 0,
        concurrentFragments = 1,
        sponsorBlock = false,
        sponsorBlockCategory = "",
        cookies = false,
        aria2c = false,
        audioFormat = M4A,
        audioQuality = NOT_SPECIFIED,
        convertAudio = false,
        formatSorting = false,
        sortingFields = "",
        audioConvertFormat = CONVERT_MP3,
        videoFormat = videoFormat,
        formatIdString = "",
        videoResolution = NOT_SPECIFIED,
        privateMode = false,
        rateLimit = false,
        maxDownloadRate = "",
        privateDirectory = false,
        cropArtwork = false,
        sdcard = false,
        sdcardUri = "",
        embedThumbnail = false,
        videoClips = emptyList(),
        splitByChapter = false,
        debug = false,
        proxy = false,
        proxyUrl = "",
        newTitle = "",
        userAgentString = "",
        outputTemplate = DownloadUtil.OUTPUT_TEMPLATE_DEFAULT,
        useDownloadArchive = false,
        embedMetadata = false,
        supportAv1HardwareDecoding = false,
        mergeAudioStream = false,
        mergeToMkv = mergeToMkv,
    )

    @Test
    fun withAbobiFixedFormats_enforces_quality_and_disables_MKV_merge() {
        val prefs = createTestPreferences(
            mergeToMkv = true,
            videoFormat = 999,
        ).withAbobiFixedFormats()

        assertEquals("Prefer the highest quality", FORMAT_QUALITY, prefs.videoFormat)
        assertFalse("mergeToMkv must be false to output .mp4", prefs.mergeToMkv)
        assertEquals(M4A, prefs.audioFormat)
        assertEquals(CONVERT_MP3, prefs.audioConvertFormat)
        assertEquals(DownloadUtil.OUTPUT_TEMPLATE_DEFAULT, prefs.outputTemplate)
    }

    @Test
    fun toFormatSorter_prioritizes_resolution_and_fps_before_codec() {
        val prefs = createTestPreferences().withAbobiFixedFormats()
        val sorter = with(DownloadUtil) { prefs.toFormatSorter() }
        assertTrue(sorter, sorter.startsWith("res,fps,"))
    }

    @Test
    fun video_merges_original_audio_without_reencoding() {
        val prefs = createTestPreferences().withAbobiFixedFormats()
        val request = YoutubeDLRequest("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        with(DownloadUtil) { request.addOptionsForVideoDownloads(prefs) }
        val args = extractAllRequestOptions(request)
        assertTrue(args.contains("--merge-output-format"))
        assertTrue(args.contains("mp4"))
        assertFalse(args.contains("--recode-video"))
        assertTrue(args.contains(PreferredAudioFormat.video))
        assertTrue(PreferredAudioFormat.video.startsWith("bv+ba[language_preference=10]"))
    }

    @Test
    fun mergeToMkv_true_only_used_when_explicitly_requested() {
        val prefs = createTestPreferences(mergeToMkv = true)
        val request = YoutubeDLRequest("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        with(DownloadUtil) {
            request.addOptionsForVideoDownloads(prefs)
        }

        val allArgs = extractAllRequestOptions(request)
        assertTrue(
            "When mergeToMkv is true, should remux to mkv: $allArgs",
            allArgs.contains("mkv")
        )
    }

    private fun extractAllRequestOptions(request: YoutubeDLRequest): List<String> {
        val result = mutableListOf<String>()
        val optionsField = YoutubeDLRequest::class.java.getDeclaredField("options").apply { isAccessible = true }
        val optionsObj = optionsField.get(request)
        val mapField = optionsObj.javaClass.getDeclaredField("options").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val map = mapField.get(optionsObj) as Map<String, List<String>>
        for ((k, vList) in map) {
            result.add(k)
            result.addAll(vList)
        }
        return result
    }
}
