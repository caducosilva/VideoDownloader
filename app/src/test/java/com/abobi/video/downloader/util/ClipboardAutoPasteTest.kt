package com.abobi.video.downloader.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Regra da colagem automatica do campo de URL. */
class ClipboardAutoPasteTest {

    private val link = "https://youtu.be/dQw4w9WgXcQ"
    private val outro = "https://www.tiktok.com/@user/video/123"

    @Test
    fun `campo vazio recebe a url do clipboard`() {
        assertEquals(link, ClipboardUtil.resolveAutoPaste(link, currentUrl = "", lastPastedUrl = ""))
    }

    @Test
    fun `clipboard sem url nao mexe no campo`() {
        assertNull(ClipboardUtil.resolveAutoPaste("", currentUrl = "", lastPastedUrl = ""))
        assertNull(ClipboardUtil.resolveAutoPaste("", currentUrl = link, lastPastedUrl = link))
    }

    @Test
    fun `url digitada pelo usuario nao e sobrescrita`() {
        assertNull(
            ClipboardUtil.resolveAutoPaste(link, currentUrl = "digitado na mao", lastPastedUrl = "")
        )
    }

    @Test
    fun `url colada antes e trocada quando o clipboard muda`() {
        assertEquals(
            outro,
            ClipboardUtil.resolveAutoPaste(outro, currentUrl = link, lastPastedUrl = link),
        )
    }

    @Test
    fun `mesma url nao e reaplicada`() {
        assertNull(ClipboardUtil.resolveAutoPaste(link, currentUrl = link, lastPastedUrl = link))
        assertNull(ClipboardUtil.resolveAutoPaste(link, currentUrl = link, lastPastedUrl = ""))
    }

    @Test
    fun `url extraida de texto solto do clipboard`() {
        assertEquals(link, matchUrlFromString("olha isso $link agora"))
        assertEquals("https://youtu.be/abc", matchUrlFromString("youtu.be/abc"))
        assertEquals("", matchUrlFromString("sem link nenhum aqui"))
    }
}
