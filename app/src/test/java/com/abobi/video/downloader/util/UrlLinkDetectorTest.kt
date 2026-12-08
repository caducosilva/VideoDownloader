package com.abobi.video.downloader.util

import com.abobi.video.downloader.util.UrlLinkDetector.LinkKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * URL routing tests: a pasted link must land on the right screen (single video vs
 * playlist vs profile) before any network call happens.
 */
class UrlLinkDetectorTest {

    private fun kindOf(url: String): LinkKind = UrlLinkDetector.classify(url).kind

    private fun platformOf(url: String): DownloadFallback.Platform =
        UrlLinkDetector.classify(url).platform

    // ---------- YouTube / YouTube Music playlists ----------

    @Test
    fun `youtube playlist page is a playlist`() {
        assertEquals(
            LinkKind.PLAYLIST,
            kindOf("https://www.youtube.com/playlist?list=PLBCF2DAC6FFB574DE"),
        )
    }

    @Test
    fun `youtube watch url carrying a list is a playlist`() {
        assertEquals(
            LinkKind.PLAYLIST,
            kindOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLBCF2DAC6FFB574DE&index=1"),
        )
    }

    @Test
    fun `youtube music playlist is a playlist`() {
        assertEquals(
            LinkKind.PLAYLIST,
            kindOf("https://music.youtube.com/playlist?list=PLBCF2DAC6FFB574DE"),
        )
    }

    @Test
    fun `youtube music album playlist is a playlist`() {
        assertEquals(
            LinkKind.PLAYLIST,
            kindOf("https://music.youtube.com/playlist?list=OLAK5uy_kx0N4bDCLQPCLFCLTBhLLDvbdMzHqLGWs"),
        )
    }

    @Test
    fun `plain youtube video is a single video`() {
        assertEquals(LinkKind.SINGLE_VIDEO, kindOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    }

    @Test
    fun `youtu dot be short link is a single video`() {
        assertEquals(LinkKind.SINGLE_VIDEO, kindOf("https://youtu.be/dQw4w9WgXcQ"))
    }

    @Test
    fun `youtube music track without list is a single video`() {
        assertEquals(
            LinkKind.SINGLE_VIDEO,
            kindOf("https://music.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
    }

    // ---------- Instagram ----------

    @Test
    fun `instagram profile is a profile`() {
        assertEquals(LinkKind.PROFILE, kindOf("https://www.instagram.com/caducosilva/"))
        assertEquals(DownloadFallback.Platform.INSTAGRAM, platformOf("https://www.instagram.com/caducosilva/"))
    }

    @Test
    fun `instagram profile without trailing slash is a profile`() {
        assertEquals(LinkKind.PROFILE, kindOf("https://instagram.com/caducosilva"))
    }

    @Test
    fun `instagram profile with query string is a profile`() {
        assertEquals(LinkKind.PROFILE, kindOf("https://www.instagram.com/caducosilva/?hl=pt-br"))
    }

    @Test
    fun `instagram single post is not a profile`() {
        assertEquals(LinkKind.SINGLE_VIDEO, kindOf("https://www.instagram.com/p/Cx1y2z3AbCd/"))
    }

    @Test
    fun `instagram reel is not a profile`() {
        assertEquals(LinkKind.SINGLE_VIDEO, kindOf("https://www.instagram.com/reel/Cx1y2z3AbCd/"))
    }

    @Test
    fun `instagram reserved paths are not profiles`() {
        assertEquals(LinkKind.SINGLE_VIDEO, kindOf("https://www.instagram.com/explore/"))
        assertEquals(LinkKind.SINGLE_VIDEO, kindOf("https://www.instagram.com/accounts/"))
    }

    @Test
    fun `instagram username is extracted from a profile url`() {
        assertEquals("caducosilva", UrlLinkDetector.instagramUsername("https://www.instagram.com/caducosilva/"))
        assertEquals("caducosilva", UrlLinkDetector.instagramUsername("https://instagram.com/caducosilva"))
    }

    @Test
    fun `instagram username is null for a post url`() {
        assertNull(UrlLinkDetector.instagramUsername("https://www.instagram.com/p/Cx1y2z3AbCd/"))
    }

    @Test
    fun `instagram stories url is derived from the profile`() {
        assertEquals(
            "https://www.instagram.com/stories/caducosilva/",
            UrlLinkDetector.instagramStoriesUrl("https://www.instagram.com/caducosilva/"),
        )
    }

    // ---------- TikTok ----------

    @Test
    fun `tiktok profile is a profile`() {
        assertEquals(LinkKind.PROFILE, kindOf("https://www.tiktok.com/@caducosilva"))
        assertEquals(DownloadFallback.Platform.TIKTOK, platformOf("https://www.tiktok.com/@caducosilva"))
    }

    @Test
    fun `tiktok profile with trailing slash is a profile`() {
        assertEquals(LinkKind.PROFILE, kindOf("https://www.tiktok.com/@caducosilva/"))
    }

    @Test
    fun `tiktok profile with query string is a profile`() {
        assertEquals(LinkKind.PROFILE, kindOf("https://www.tiktok.com/@caducosilva?lang=pt-BR"))
    }

    @Test
    fun `tiktok single video is not a profile`() {
        assertEquals(
            LinkKind.SINGLE_VIDEO,
            kindOf("https://www.tiktok.com/@caducosilva/video/7300000000000000000"),
        )
    }

    @Test
    fun `tiktok short link is not a profile`() {
        assertEquals(LinkKind.SINGLE_VIDEO, kindOf("https://www.tiktok.com/t/ZTdabcdef/"))
    }

    // ---------- collection helper ----------

    @Test
    fun `collection urls are the ones that open the selection screen`() {
        assertTrue(UrlLinkDetector.isCollectionUrl("https://www.instagram.com/caducosilva/"))
        assertTrue(UrlLinkDetector.isCollectionUrl("https://www.tiktok.com/@caducosilva"))
        assertTrue(UrlLinkDetector.isCollectionUrl("https://music.youtube.com/playlist?list=PLBCF2DAC6FFB574DE"))
        assertTrue(!UrlLinkDetector.isCollectionUrl("https://youtu.be/dQw4w9WgXcQ"))
    }
}
