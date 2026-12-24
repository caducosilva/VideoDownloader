package com.abobi.video.downloader.webui

import org.junit.Assert.*
import org.junit.Test

class QuickLinksTest {
    @Test fun extraiVariosLinksSemRepetir() {
        val texto = "Veja: https://youtu.be/abc123DEF45?si=x, e\nhttps://www.instagram.com/reel/XYZ/ https://youtu.be/abc123DEF45?si=outro"
        assertEquals(listOf("https://youtu.be/abc123DEF45", "https://www.instagram.com/reel/XYZ/"), QuickLinks.extract(texto))
        assertTrue(QuickLinks.extract("sem link").isEmpty())
        assertTrue(QuickLinks.extract(null).isEmpty())
    }

    @Test fun videoDentroDeListaValeSoEle() {
        assertEquals("https://www.youtube.com/watch?v=abc", QuickLinks.single("https://www.youtube.com/watch?v=abc&list=PL1&index=2"))
        assertEquals("https://www.youtube.com/watch?v=abc", QuickLinks.single("https://www.youtube.com/watch?list=PL1&v=abc"))
        assertFalse(QuickLinks.needsApp("https://www.youtube.com/watch?v=abc"))
    }

    @Test fun listasPerfisECanaisVaoParaOApp() {
        listOf(
            "https://www.youtube.com/playlist?list=PL1234567890",
            "https://www.youtube.com/@canal",
            "https://open.spotify.com/playlist/37i9dQ",
            "https://www.instagram.com/alguem/",
        ).forEach { assertTrue(it, QuickLinks.needsApp(it)) }
        listOf(
            "https://youtube.com/shorts/abc",
            "https://open.spotify.com/intl-pt/track/123?si=1",
            "https://www.instagram.com/reel/XYZ/",
            "https://www.tiktok.com/@a/video/1",
        ).forEach { assertFalse(it, QuickLinks.needsApp(it)) }
        assertTrue(QuickLinks.onlyAudio("https://open.spotify.com/intl-pt/track/123"))
    }

    @Test fun tituloDoAssunto() {
        assertEquals("Minha música", QuickLinks.title("Assista a \"Minha música\" no YouTube"))
        assertEquals("Nome", QuickLinks.title("Nome"))
        assertEquals("", QuickLinks.title(null))
    }
}
