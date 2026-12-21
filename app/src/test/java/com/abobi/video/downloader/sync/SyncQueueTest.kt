package com.abobi.video.downloader.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncQueueTest {
    private val store = FakeStore()
    private val files = FakeFiles()
    private var now = 5_000_000L
    private val queue = SyncQueue(store, files) { now }

    @Test fun mesmoCaminhoNaoEntraDuasVezes() = runBlocking {
        files.add("/d/a.mp3", ByteArray(10) { 1 })
        assertTrue(queue.enqueue("/d/a.mp3", SyncCategory.MUSIC) is SyncQueue.Enqueued.Added)
        assertTrue(queue.enqueue("/d/a.mp3", SyncCategory.MUSIC) is SyncQueue.Enqueued.AlreadyKnown)
        assertEquals(1, store.items.size)
    }

    @Test fun arquivoInexistenteOuVazioNaoEntra() = runBlocking {
        assertTrue(queue.enqueue("/d/nao.mp3", SyncCategory.MUSIC) is SyncQueue.Enqueued.Skipped)
        files.add("/d/zero.mp3", ByteArray(0))
        assertTrue(queue.enqueue("/d/zero.mp3", SyncCategory.MUSIC) is SyncQueue.Enqueued.Skipped)
        assertEquals(0, store.items.size)
    }

    @Test fun caminhoJaConcluidoComConteudoNovoVoltaParaAFila() = runBlocking {
        val f = files.add("/d/b.mp3", ByteArray(10) { 1 }, mtime = 100)
        queue.enqueue("/d/b.mp3", SyncCategory.MUSIC)
        store.save(store.only().copy(state = SyncState.DONE, localDeletedAt = 1))
        // mesmo arquivo, mesmo instantâneo: continua concluído
        assertTrue(queue.enqueue("/d/b.mp3", SyncCategory.MUSIC) is SyncQueue.Enqueued.AlreadyKnown)
        assertEquals(SyncState.DONE, store.only().state)
        // novo download com o mesmo nome e outro conteúdo
        f.bytes = ByteArray(20) { 2 }; f.mtime = 200
        assertTrue(queue.enqueue("/d/b.mp3", SyncCategory.MUSIC) is SyncQueue.Enqueued.Added)
        assertEquals(SyncState.PENDING, store.only().state)
        assertEquals(20, store.only().sizeBytes)
    }

    @Test fun naoReabreItemEmAndamento() = runBlocking {
        val f = files.add("/d/c.mp3", ByteArray(10) { 1 }, mtime = 100)
        queue.enqueue("/d/c.mp3", SyncCategory.MUSIC)
        f.mtime = 300
        assertTrue(queue.enqueue("/d/c.mp3", SyncCategory.MUSIC) is SyncQueue.Enqueued.AlreadyKnown)
    }

    @Test fun notBeforeAdiaPrimeiraTentativa() = runBlocking {
        files.add("/d/e.mp3", ByteArray(10) { 1 })
        queue.enqueue("/d/e.mp3", SyncCategory.MUSIC, notBefore = now + 20_000)
        assertEquals(null, store.claimNext(now, SyncPolicy.LEASE_MS))
        assertTrue(store.claimNext(now + 20_001, SyncPolicy.LEASE_MS) != null)
    }

    @Test fun nomeRemotoESanitizadoComoOServidor() = runBlocking {
        files.add("/d/Rock: \"ao vivo\"?.mp3", ByteArray(10) { 1 })
        queue.enqueue("/d/Rock: \"ao vivo\"?.mp3", SyncCategory.MUSIC)
        assertEquals("Rock_ _ao vivo__.mp3", store.only().remoteName)
    }

    @Test fun processoMortoDuranteEnvioVoltaParaAFilaNaPartida() = runBlocking {
        files.add("/d/f.mp3", ByteArray(10) { 1 })
        queue.enqueue("/d/f.mp3", SyncCategory.MUSIC)
        val claimed = store.claimNext(now, SyncPolicy.LEASE_MS)!!
        assertEquals(SyncState.UPLOADING, claimed.state)
        // simula o reinício do processo
        assertEquals(1, store.recoverInterrupted(now))
        assertEquals(SyncState.PENDING, store.only().state)
        assertTrue(store.claimNext(now, SyncPolicy.LEASE_MS) != null)
    }
}
