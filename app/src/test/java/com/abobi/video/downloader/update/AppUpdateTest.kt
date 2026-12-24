package com.abobi.video.downloader.update

import com.abobi.video.downloader.util.UpdateUtil
import org.junit.Assert.*
import org.junit.Test

class AppUpdateTest {
    @Test fun soBloqueiaComVersaoMaior() {
        assertTrue(AppUpdate.isNewer("1.20.1", "1.20.0"))
        assertTrue(AppUpdate.isNewer("2.0.0", "1.99.99"))
        assertFalse(AppUpdate.isNewer("1.20.1", "1.20.1"))
        assertFalse(AppUpdate.isNewer("1.20.0", "1.20.1"))
        assertFalse(AppUpdate.isNewer(null, "1.20.1"))
        assertFalse(AppUpdate.isNewer("sem número", "1.20.1"))
    }

    @Test fun intervaloEntreBuscas() {
        assertTrue(AppUpdate.due(0, 1_000, 500))
        assertFalse(AppUpdate.due(1_000, 1_499, 500))
        assertTrue(AppUpdate.due(1_000, 1_500, 500))
        assertTrue(AppUpdate.due(9_000, 1_000, 500))
    }

    @Test fun montaVersaoPelaPagina() {
        val r = UpdateUtil.releaseFromTag("v1.20.1")
        assertEquals("VideoDownloader 1.20.1", r.name)
        assertTrue(r.assets!!.any {
            it.browserDownloadUrl == "https://github.com/caducosilva/VideoDownloader/releases/download/v1.20.1/VideoDownloader-1.20.1-arm64-v8a-release.apk"
        })
        assertThrows(IllegalArgumentException::class.java) { UpdateUtil.releaseFromTag("releases") }
    }
}
