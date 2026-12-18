package com.abobi.video.downloader.util

import org.junit.Assert.*
import org.junit.Test

class SpotifyResolverTest {
    private val song = SpotifyResolver.Track("id", "Canção (feat. Ana)", "João, Ana", "Disco", "2023", 180)

    private fun candidate(id: String, title: String, channel: String = "João - Topic", duration: Int = 180) =
        SpotifyResolver.Candidate(id, title, channel, duration)

    @Test fun prefersOfficialAudioAndIgnoresAccents() {
        val official = candidate("audio", "Cancao (Official Audio)")
        val video = candidate("video", "João - Canção", "João", 196)
        assertTrue(SpotifyResolver.score(official, song)!! > SpotifyResolver.score(video, song)!!)
    }

    @Test fun rejectsOtherRecordingsAndUnrelatedResults() {
        val titles = listOf("Canção cover", "Canção remix", "Canção ao vivo", "Canção sped up", "Canção karaoke", "Outra")
        titles.forEach { assertNull(it, SpotifyResolver.score(candidate("wrong", it), song)) }
        assertNull(SpotifyResolver.score(candidate("long", "Canção", duration = 300), song))
        assertNull(SpotifyResolver.score(candidate("unknown", "Canção", "Outro artista", 0), song))
        assertNotNull(SpotifyResolver.score(candidate("remix", "Canção Remix"), song.copy(name = "Canção Remix")))
    }

    @Test fun continuesAfterSearchFailureAndKeepsRankedAlternatives() {
        val calls = mutableListOf<String>()
        val results = SpotifyResolver.candidates(song) { request ->
            calls += request
            when (calls.size) {
                1 -> error("temporary network error")
                2 -> listOf(candidate("music", "Canção (Official Audio)"))
                3 -> listOf(candidate("music", "Canção"), candidate("backup", "João - Canção", "João", 190))
                else -> emptyList()
            }
        }
        assertEquals(listOf("music", "backup"), results)
        assertTrue(calls[1].startsWith("https://music.youtube.com/search?"))
        assertTrue(calls.last().contains("Disco"))
    }
}
