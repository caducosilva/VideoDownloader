package com.abobi.video.downloader.webui

import com.abobi.video.downloader.util.MediaOutput
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun singleReplacesOnlyWithCompletedMp3() {
        val dir = temp.newFolder()
        val source = temp.newFile("new.mp3")
        val old = dir.resolve("old.mp3").apply { writeText("old") }
        assertTrue(runCatching { MediaOutput.publish(source, dir, "new", old, true) }.isFailure)
        assertEquals("old", old.readText())
        source.writeText("new")
        assertEquals(old, MediaOutput.publish(source, dir, "new", old, true))
        assertEquals("new", old.readText())
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test fun videosAndDifferentTracksWithSameTitleSurvive() {
        val dir = temp.newFolder()
        for (ext in listOf("mp3", "mp4")) {
            val src = temp.newFile("test.$ext").apply { writeText("original") }
            val first = MediaOutput.publish(src, dir, "test")
            src.writeText("updated")
            val second = MediaOutput.publish(src, dir, "test", first, single = ext == "mp4")
            assertEquals("original", first.readText())
            assertEquals("updated", second.readText())
        }
    }

    @Test fun likedAndPlaylistPages() {
        val t = """{"type":"track","name":"Song","artists":[{"name":"Band"}],"id":"1","duration_ms":3000}"""
        val pages = mapOf(
            "first" to """{"items":[{"track":$t},{"track":null}],"next":"last"}""",
            "last" to """{"items":[{"item":$t},{"item":{"type":"episode"}}],"next":null}"""
        )
        val tracks = SpotifyPages.read("first") { JSONObject(pages.getValue(it)) }
        assertEquals(listOf("Band - Song","Band - Song"), tracks.map { it.displayName })
        assertEquals(3, tracks.last().durationSeconds)
        assertTrue(runCatching { SpotifyPages.read("first") { JSONObject(pages.getValue("first")) } }.isFailure)
    }

    @Test fun carouselAndRepeatedReels() {
        val media = linkedMapOf<String, InstagramProfile.Media>()
        val reel = """{"pk":123,"media_type":2,"video_versions":[{"url":"low","width":10,"height":10},{"url":"best","width":20,"height":20}]}"""
        val photo = """{"pk":456,"image_versions2":{"candidates":[{"url":"photo"}]}}"""
        InstagramProfile.collect(JSONArray("""[{"carousel_media":[$photo,$reel]},{"media":$reel}]"""), "person", media)
        assertEquals(listOf("jpg","mp4"), media.values.map { it.ext })
        assertEquals("best", media["123"]?.url)
    }
}
