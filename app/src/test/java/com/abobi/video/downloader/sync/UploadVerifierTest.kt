package com.abobi.video.downloader.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadVerifierTest {
    private fun accepted(status: String = "salvo", size: Long = 100, sha: String? = "abc") =
        UploadResult.Accepted(status, size, sha, "x.mp3", "x.mp3")

    @Test fun tamanhoEShaIguaisConferem() {
        assertEquals(UploadVerifier.Verdict.Verified, UploadVerifier.verify(accepted(), 100, "ABC", false))
    }

    @Test fun shaDiferenteENaoConfere() {
        assertTrue(UploadVerifier.verify(accepted(sha = "zzz"), 100, "abc", true) is UploadVerifier.Verdict.Mismatch)
    }

    @Test fun tamanhoDiferenteENaoConfere() {
        assertTrue(UploadVerifier.verify(accepted(size = 99), 100, "abc", true) is UploadVerifier.Verdict.Mismatch)
    }

    @Test fun salvoSemShaNaoConfere() {
        assertTrue(UploadVerifier.verify(accepted(sha = null), 100, "abc", true) is UploadVerifier.Verdict.Mismatch)
    }

    @Test fun duplicadoSemShaDependeDoTransporte() {
        val dup = accepted(status = "duplicado_ignorado", sha = null)
        assertEquals(UploadVerifier.Verdict.DuplicateUnproven, UploadVerifier.verify(dup, 100, "abc", false))
        assertEquals(UploadVerifier.Verdict.Verified, UploadVerifier.verify(dup, 100, "abc", true))
    }

    @Test fun esperaCrescenteECheiaDeLimite() {
        assertEquals(30_000L, SyncPolicy.backoffMs(1))
        assertEquals(120_000L, SyncPolicy.backoffMs(2))
        assertEquals(3_600_000L, SyncPolicy.backoffMs(5))
        assertEquals(3_600_000L, SyncPolicy.backoffMs(50))
        assertEquals(30_000L, SyncPolicy.backoffMs(0))
    }
}
