package com.abobi.video.downloader.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeUrlHelperTest {

    private val videoId = "l5OZu-IrXpw"
    private val playlistId = "PL6B3937A5D230E335"

    @Test
    fun extractVideoId_fromWatchUrl() {
        assertEquals(
            videoId,
            YoutubeUrlHelper.extractVideoId("https://www.youtube.com/watch?v=$videoId"),
        )
    }

    @Test
    fun extractVideoId_fromWatchUrlWithPlaylist() {
        val url =
            "https://www.youtube.com/watch?v=$videoId&list=$playlistId&index=2&pp=ygUI"
        assertEquals(videoId, YoutubeUrlHelper.extractVideoId(url))
        assertEquals(playlistId, YoutubeUrlHelper.extractPlaylistId(url))
    }

    @Test
    fun extractVideoId_fromYoutuBeWithList() {
        val url = "https://youtu.be/$videoId?list=$playlistId"
        assertEquals(videoId, YoutubeUrlHelper.extractVideoId(url))
        assertEquals(playlistId, YoutubeUrlHelper.extractPlaylistId(url))
    }

    @Test
    fun extractPlaylistId_fromPlaylistPage() {
        assertEquals(
            playlistId,
            YoutubeUrlHelper.extractPlaylistId(
                "https://www.youtube.com/playlist?list=$playlistId",
            ),
        )
    }

    @Test
    fun toPlaylistFetchUrl_convertsWatchWithList() {
        val watchWithList =
            "https://www.youtube.com/watch?v=$videoId&list=$playlistId&index=1"
        assertEquals(
            "https://www.youtube.com/playlist?list=$playlistId",
            YoutubeUrlHelper.toPlaylistFetchUrl(watchWithList),
        )
    }

    @Test
    fun toPlaylistFetchUrl_keepsMusicHost() {
        val url = "https://music.youtube.com/watch?v=$videoId&list=$playlistId"
        assertEquals(
            "https://music.youtube.com/playlist?list=$playlistId",
            YoutubeUrlHelper.toPlaylistFetchUrl(url),
        )
    }

    @Test
    fun selectablePlaylist_rejectsMixAndWatchLater() {
        assertFalse(YoutubeUrlHelper.isSelectablePlaylistId("RDl5OZu-IrXpw"))
        assertFalse(YoutubeUrlHelper.isSelectablePlaylistId("RDMM"))
        assertFalse(YoutubeUrlHelper.isSelectablePlaylistId("WL"))
        assertFalse(YoutubeUrlHelper.isSelectablePlaylistId("LL"))
        assertTrue(YoutubeUrlHelper.isSelectablePlaylistId(playlistId))
        assertTrue(YoutubeUrlHelper.isSelectablePlaylistId("UUxxxxxxxx"))
        assertTrue(YoutubeUrlHelper.isSelectablePlaylistId("OLAK5uy_test"))
    }

    @Test
    fun mixPlaylist_isFetchableViaWatchUrl() {
        val seed = "PJGpsL_XYQI"
        val listId = "RD$seed"
        assertTrue(YoutubeUrlHelper.isMixPlaylistId(listId))
        assertEquals(seed, YoutubeUrlHelper.extractMixSeedVideoId(listId))
        assertEquals(
            "https://www.youtube.com/watch?v=$seed&list=$listId",
            YoutubeUrlHelper.toPlaylistFetchUrl(
                "https://www.youtube.com/playlist?list=$listId&playnext=1",
            ),
        )
        assertTrue(
            YoutubeUrlHelper.canFetchAsPlaylist(
                "https://youtube.com/playlist?list=$listId&playnext=1",
            ),
        )
    }

    @Test
    fun urlLinkDetector_mixPlaylistPageIsPlaylist() {
        val url = "https://www.youtube.com/playlist?list=RDPJGpsL_XYQI&playnext=1"
        assertEquals(
            UrlLinkDetector.LinkKind.PLAYLIST,
            UrlLinkDetector.classify(url).kind,
        )
    }

    @Test
    fun hasSelectablePlaylist_falseForMixWatchUrl() {
        val mix = "https://www.youtube.com/watch?v=$videoId&list=RD$videoId"
        assertFalse(YoutubeUrlHelper.hasSelectablePlaylist(mix))
        assertTrue(YoutubeUrlHelper.isMixUrl(mix))
        assertTrue(YoutubeUrlHelper.canFetchAsPlaylist(mix))
    }

    @Test
    fun urlLinkDetector_mixWatchIsPlaylist() {
        val url = "https://www.youtube.com/watch?v=$videoId&list=RD$videoId"
        assertEquals(
            UrlLinkDetector.LinkKind.PLAYLIST,
            UrlLinkDetector.classify(url).kind,
        )
    }

    @Test
    fun resolveEntryDownloadUrl_prefersWatchUrl() {
        val entry = Entries(
            id = videoId,
            url = "https://www.youtube.com/watch?v=$videoId&list=$playlistId",
            title = "Test",
        )
        assertEquals(
            "https://www.youtube.com/watch?v=$videoId",
            YoutubeUrlHelper.resolveEntryDownloadUrl(entry),
        )
    }

    @Test
    fun resolveEntryDownloadUrl_fromIdOnly() {
        val entry = Entries(id = videoId, url = videoId, title = "Test")
        assertEquals(
            "https://www.youtube.com/watch?v=$videoId",
            YoutubeUrlHelper.resolveEntryDownloadUrl(entry),
        )
    }

    @Test
    fun isVideoInsidePlaylist_trueForWatchWithList() {
        val inPlaylist =
            "https://www.youtube.com/watch?v=$videoId&list=$playlistId&index=2"
        val alone = "https://www.youtube.com/watch?v=$videoId"
        assertTrue(YoutubeUrlHelper.isVideoInsidePlaylist(inPlaylist))
        assertFalse(YoutubeUrlHelper.isVideoInsidePlaylist(alone))
        assertEquals(
            "https://www.youtube.com/watch?v=$videoId",
            YoutubeUrlHelper.toSingleVideoUrl(inPlaylist),
        )
    }

    @Test
    fun urlLinkDetector_watchWithListIsPlaylist() {
        val url = "https://www.youtube.com/watch?v=$videoId&list=$playlistId"
        assertEquals(
            UrlLinkDetector.LinkKind.PLAYLIST,
            UrlLinkDetector.classify(url).kind,
        )
    }

    @Test
    fun urlLinkDetector_watchAloneIsSingleVideo() {
        val url = "https://www.youtube.com/watch?v=$videoId"
        assertEquals(
            UrlLinkDetector.LinkKind.SINGLE_VIDEO,
            UrlLinkDetector.classify(url).kind,
        )
    }
}
