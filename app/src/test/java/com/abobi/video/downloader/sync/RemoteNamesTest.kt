package com.abobi.video.downloader.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteNamesTest {
    @Test fun trocaCaracteresProibidosComoOServidor() {
        assertEquals("a_b_c_d_e_f_g_h_i.mp3", RemoteNames.sanitize("a<b>c:d\"e|f?g*h\u0001i.mp3"))
    }

    @Test fun mantemAcentosEspacosEColchetes() {
        assertEquals("Ação - Zé [id123].mp3", RemoteNames.sanitize("Ação - Zé [id123].mp3"))
    }

    @Test fun tiraDiretoriosDoNome() {
        assertEquals("x.mp3", RemoteNames.sanitize("/storage/emulated/0/Download/x.mp3"))
        assertEquals("y.mp3", RemoteNames.sanitize("C:\\musicas\\y.mp3"))
    }

    @Test fun windowsNaoAceitaPontoOuEspacoNoFimNemNomeReservado() {
        assertEquals("musica", RemoteNames.sanitize("musica. . "))
        assertEquals("_CON.mp3", RemoteNames.sanitize("CON.mp3"))
        assertEquals("_nul.mp4", RemoteNames.sanitize("nul.mp4"))
        assertEquals("COM10.mp3", RemoteNames.sanitize("COM10.mp3"))
    }

    @Test fun nomeVazioViraArquivoBin() {
        assertEquals("arquivo.bin", RemoteNames.sanitize("   "))
    }

    @Test fun nomeLongoPreservaExtensao() {
        val n = RemoteNames.sanitize("a".repeat(400) + ".mp3")
        assertEquals(200, n.length)
        assertTrue(n.endsWith(".mp3"))
    }

    @Test fun proximoNomeLivreIgnoraMaiusculas() {
        assertEquals("clip.mp4", RemoteNames.nextFreeName("clip.mp4", listOf("outro.mp4")))
        assertEquals("clip (2).mp4", RemoteNames.nextFreeName("clip.mp4", listOf("CLIP.MP4")))
        assertEquals("clip (3).mp4", RemoteNames.nextFreeName("clip.mp4", listOf("clip.mp4", "clip (2).mp4")))
    }

    /** O servidor faz parse_qs e depois unquote: reproduz as duas decodificações. */
    private fun serverDecode(rawQueryValue: String): String {
        val once = java.net.URLDecoder.decode(rawQueryValue, "UTF-8") // parse_qs (+ vira espaço)
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < once.length) {
            val c = once[i]
            if (c == '%' && i + 2 < once.length + 0 && once.substring(i + 1, i + 3).matches(Regex("[0-9A-Fa-f]{2}"))) {
                bytes.write(once.substring(i + 1, i + 3).toInt(16)); i += 3
            } else { bytes.write(c.toString().toByteArray(Charsets.UTF_8)); i++ }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    @Test fun nomeSobreviveAsDuasDecodificacoesDoServidor() {
        val nomes = listOf("simples.mp3", "Com espaço e acento ção.mp3", "100% Funk.mp3", "50%25 real.mp3",
            "mais+um & outro #1 = ok.mp3", "日本語の曲.mp3", "emoji-ok_[x].mp3")
        for (n in nomes) {
            val queryValue = java.net.URLEncoder.encode(RemoteNames.percentEncode(n), "UTF-8").replace("+", "%20")
            assertEquals(n, serverDecode(queryValue))
        }
    }

    @Test fun percentEncodeNaoUsaMais() {
        assertFalse(RemoteNames.percentEncode("a b").contains('+'))
        assertEquals("a%20b", RemoteNames.percentEncode("a b"))
    }
}
