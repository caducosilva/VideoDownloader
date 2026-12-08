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
    fun withAbobiFixedFormats_enforces_MP4_compatibility_and_disables_MKV_merge() {
        val prefs = createTestPreferences(
            mergeToMkv = true,
            videoFormat = 999,
        ).withAbobiFixedFormats()

        assertEquals("Video format must be FORMAT_COMPATIBILITY for universal playback", FORMAT_COMPATIBILITY, prefs.videoFormat)
        assertFalse("mergeToMkv must be false to output .mp4", prefs.mergeToMkv)
        assertEquals(M4A, prefs.audioFormat)
        assertEquals(CONVERT_MP3, prefs.audioConvertFormat)
        assertEquals(DownloadUtil.OUTPUT_TEMPLATE_DEFAULT, prefs.outputTemplate)
    }

    @Test
    fun toFormatSorter_prioritizes_H264_video_codec_for_Samsung_S25_Ultra_hardware_decoding() {
        val prefs = createTestPreferences().withAbobiFixedFormats()
        val sorter = with(DownloadUtil) { prefs.toFormatSorter() }

        assertTrue(
            "Sorter should prioritize h264 for wide compatibility: $sorter",
            sorter.contains("vcodec:h264")
        )
    }

    @Test
    fun addOptionsForVideoDownloads_configures_recode_video_mp4_and_H264_AAC_postprocessor_args() {
        val prefs = createTestPreferences().withAbobiFixedFormats()
        val request = YoutubeDLRequest("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        with(DownloadUtil) {
            request.addOptionsForVideoDownloads(prefs)
        }

        val allArgs = extractAllRequestOptions(request)

        assertTrue(
            "Must contain --recode-video option: $allArgs",
            allArgs.any { it.contains("--recode-video") }
        )
        assertTrue(
            "Must recode to mp4: $allArgs",
            allArgs.contains("mp4")
        )
        assertTrue(
            "Must specify postprocessor-args for VideoConvertor: $allArgs",
            allArgs.any { it.contains("--postprocessor-args") }
        )
        assertTrue(
            "Must specify libx264 and aac in VideoConvertor: $allArgs",
            allArgs.any { it.contains("VideoConvertor:-c:v libx264 -c:a aac -pix_fmt yuv420p") }
        )
        assertFalse(
            "Must NOT contain --merge-output-format mp4 to allow VideoConvertor to recode streams: $allArgs",
            allArgs.any { it == "--merge-output-format" }
        )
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
