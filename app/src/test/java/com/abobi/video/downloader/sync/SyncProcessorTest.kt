package com.abobi.video.downloader.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncProcessorTest {
    private val http = Endpoint("http://192.168.15.22:8099")
    private val https = Endpoint("https://servidor.exemplo.ts.net")
    private val NOW = 10_000_000L
    private val content = ByteArray(5000) { (it % 251).toByte() }

    private lateinit var store: FakeStore
    private lateinit var files: FakeFiles
    private lateinit var api: FakeApi
    private lateinit var media: FakeMediaIndex
    private var deleteLocal = true

    private fun processor() = SyncProcessor(store, files, api, media, { deleteLocal }, { NOW })

    @Before fun setUp() {
        store = FakeStore(); files = FakeFiles(); api = FakeApi(); media = FakeMediaIndex(); deleteLocal = true
    }

    /** Enfileira como o app faz e devolve o item reservado, como o SyncCore faria. */
    private suspend fun queued(path: String, bytes: ByteArray = content, category: SyncCategory = SyncCategory.MUSIC): SyncItem {
        files.add(path, bytes)
        val queue = SyncQueue(store, files) { NOW }
        queue.enqueue(path, category)
        return store.claimNext(NOW, SyncPolicy.LEASE_MS)!!
    }

    @Test fun envioConferidoApagaCopiaLocalSoDepoisDeGravarVerified() = runBlocking {
        val item = queued("/dl/mp3/musica.mp3")
        val file = files.files.getValue("/dl/mp3/musica.mp3")
        var stateWhenDeleting: String? = null
        file.onDelete = { stateWhenDeleting = store.items.values.single().state }
        val step = processor().process(item, http, "tok")
        assertEquals(SyncProcessor.Step.CONTINUE, step)
        assertEquals("VERIFIED precisa estar gravado antes da exclusão", SyncState.VERIFIED, stateWhenDeleting)
        assertEquals(SyncState.DONE, store.only().state)
        assertNull("cópia local removida", file.bytes)
        assertTrue(api.serverFiles["musica.mp3"]!!.contentEquals(content))
        assertEquals(sha256Hex(content), store.only().serverSha256)
        assertEquals(listOf("/dl/mp3/musica.mp3"), media.forgotten)
        assertTrue(store.only().localDeletedAt > 0)
    }

    @Test fun shaDoServidorDiferenteMantemArquivoLocalEMandaQuarentena() = runBlocking {
        val item = queued("/dl/a.mp3")
        api.corruptWith = ByteArray(content.size) { 7 }
        processor().process(item, http, "tok")
        val saved = store.only()
        assertEquals(SyncState.PENDING, saved.state)
        assertEquals(1, saved.attempts)
        assertTrue(saved.lastError!!.contains("integridade"))
        assertNotNull("cópia local intacta", files.files.getValue("/dl/a.mp3").bytes)
        assertEquals(listOf("a.mp3"), api.quarantined)
        assertTrue(saved.nextAttemptAt > NOW)
    }

    @Test fun tamanhoDiferenteNoServidorNaoApaga() = runBlocking {
        val item = queued("/dl/b.mp3")
        api.lieAboutSize = content.size - 1L
        processor().process(item, http, "tok")
        assertNotNull(files.files.getValue("/dl/b.mp3").bytes)
        assertEquals(SyncState.PENDING, store.only().state)
        assertTrue(store.only().lastError!!.contains("tamanho"))
    }

    @Test fun servidorInacessivelNaoContaTentativaENaoApaga() = runBlocking {
        val item = queued("/dl/c.mp3")
        api.forced += UploadOutcome(UploadResult.Unreachable("timeout"), null, 0)
        val step = processor().process(item, http, "tok")
        assertEquals(SyncProcessor.Step.OFFLINE, step)
        assertEquals(0, store.only().attempts)
        assertEquals(SyncState.PENDING, store.only().state)
        assertEquals(0L, store.only().nextAttemptAt)
        assertNotNull(files.files.getValue("/dl/c.mp3").bytes)
    }

    @Test fun conexaoInterrompidaNoMeioContaTentativaComEsperaCrescente() = runBlocking {
        val item = queued("/dl/d.mp3")
        api.forced += UploadOutcome(UploadResult.Interrupted("Connection reset"), null, 1234)
        val step = processor().process(item, http, "tok")
        assertEquals(SyncProcessor.Step.OFFLINE, step)
        val saved = store.only()
        assertEquals(1, saved.attempts)
        assertEquals(NOW + SyncPolicy.backoffMs(1), saved.nextAttemptAt)
        assertNotNull(files.files.getValue("/dl/d.mp3").bytes)
        assertTrue("nada foi criado no servidor", api.serverFiles.isEmpty())
    }

    @Test fun erro5xxEFaltaDeEspacoUsamEsperasDiferentes() = runBlocking {
        val item = queued("/dl/e.mp3")
        api.forced += UploadOutcome(UploadResult.Transient(500, "boom"), null, 0)
        processor().process(item, http, "tok")
        assertEquals(NOW + SyncPolicy.backoffMs(1), store.only().nextAttemptAt)
        val again = store.get(store.only().id)!!.copy(nextAttemptAt = 0)
        store.save(again)
        val claimed = store.claimNext(NOW, SyncPolicy.LEASE_MS)!!
        api.forced += UploadOutcome(UploadResult.Transient(507, "sem espaço", longWait = true), null, 0)
        processor().process(claimed, http, "tok")
        assertEquals(NOW + SyncPolicy.LONG_WAIT_MS, store.only().nextAttemptAt)
        assertNotNull(files.files.getValue("/dl/e.mp3").bytes)
    }

    @Test fun nomeOcupadoPorArquivoDiferenteGanhaSufixoENaoSobrescreve() = runBlocking {
        api.serverFiles["clip.mp4"] = ByteArray(10) { 1 }
        val item = queued("/dl/mp4/clip.mp4", category = SyncCategory.VIDEO)
        processor().process(item, http, "tok")
        assertEquals(SyncState.DONE, store.only().state)
        assertEquals("clip (2).mp4", store.only().remoteName)
        assertTrue("o arquivo antigo do servidor ficou intacto", api.serverFiles["clip.mp4"]!!.contentEquals(ByteArray(10) { 1 }))
        assertTrue(api.serverFiles["clip (2).mp4"]!!.contentEquals(content))
        assertNull(files.files.getValue("/dl/mp4/clip.mp4").bytes)
    }

    @Test fun duplicadoIdenticoComShaEConferido() = runBlocking {
        api.serverFiles["dup.mp3"] = content.copyOf()
        val item = queued("/dl/dup.mp3")
        processor().process(item, http, "tok")
        assertEquals(SyncState.DONE, store.only().state)
        assertNull(files.files.getValue("/dl/dup.mp3").bytes)
        assertEquals(1, api.serverFiles.size)
    }

    @Test fun duplicadoSemShaEmHttpFicaAguardandoConfirmacaoENaoApaga() = runBlocking {
        api.dupReturnsSha = false
        api.serverFiles["dup2.mp3"] = content.copyOf()
        val item = queued("/dl/dup2.mp3")
        processor().process(item, http, "tok")
        assertEquals(SyncState.DUPLICATE_UNPROVEN, store.only().state)
        assertNotNull("sem prova, a cópia local fica", files.files.getValue("/dl/dup2.mp3").bytes)
    }

    @Test fun duplicadoSemShaEmHttpsEProvadoPeloTransporte() = runBlocking {
        api.dupReturnsSha = false
        api.serverFiles["dup3.mp3"] = content.copyOf()
        val item = queued("/dl/dup3.mp3")
        processor().process(item, https, "tok")
        assertEquals(SyncState.DONE, store.only().state)
        assertNull(files.files.getValue("/dl/dup3.mp3").bytes)
    }

    @Test fun recusaDefinitivaMantemArquivoEMarcaRejected() = runBlocking {
        val item = queued("/dl/f.mp3")
        api.forced += UploadOutcome(UploadResult.Rejected(400, "Formato não aceito nesta categoria."), null, 0)
        processor().process(item, http, "tok")
        assertEquals(SyncState.REJECTED, store.only().state)
        assertNotNull(files.files.getValue("/dl/f.mp3").bytes)
    }

    @Test fun formatoNaoSuportadoNemChegaAoServidor() = runBlocking {
        val item = queued("/dl/video.3gp", category = SyncCategory.VIDEO)
        processor().process(item, http, "tok")
        assertEquals(SyncState.REJECTED, store.only().state)
        assertEquals(0, api.uploads)
        assertTrue(store.only().lastError!!.contains("3gp"))
    }

    @Test fun musicaComExtensaoDeVideoNaoVaiParaMusicas() = runBlocking {
        val item = queued("/dl/x.mp4", category = SyncCategory.MUSIC)
        processor().process(item, http, "tok")
        assertEquals(SyncState.REJECTED, store.only().state)
        assertEquals(0, api.uploads)
    }

    @Test fun arquivoLocalSumidoViraMissing() = runBlocking {
        val item = queued("/dl/g.mp3")
        files.files.getValue("/dl/g.mp3").bytes = null
        processor().process(item, http, "tok")
        assertEquals(SyncState.MISSING, store.only().state)
        assertEquals(0, api.uploads)
    }

    @Test fun arquivoVazioERecusado() = runBlocking {
        files.add("/dl/vazio.mp3", ByteArray(0))
        store.insertIgnore(pendingItem("/dl/vazio.mp3"))
        val claimed = store.claimNext(NOW, SyncPolicy.LEASE_MS)!!
        processor().process(claimed, http, "tok")
        assertEquals(SyncState.REJECTED, store.only().state)
        assertEquals(0, api.uploads)
    }

    @Test fun arquivoAlteradoDuranteOEnvioNaoEApagadoEOCriadoVaiParaQuarentena() = runBlocking {
        val item = queued("/dl/h.mp3")
        val file = files.files.getValue("/dl/h.mp3")
        api.onUpload = { _, _ -> file.mtime += 5 }
        processor().process(item, http, "tok")
        assertNotNull(file.bytes)
        assertEquals(SyncState.PENDING, store.only().state)
        assertEquals(listOf("h.mp3"), api.quarantined)
    }

    @Test fun reinicioDepoisDeVerifiedApagaSemReenviar() = runBlocking {
        // Estado deixado por um processo que morreu entre gravar VERIFIED e apagar o arquivo.
        val file = files.add("/dl/i.mp3", content)
        val verified = pendingItem("/dl/i.mp3", size = content.size.toLong(), mtime = 1_000L, state = SyncState.VERIFIED)
        store.insertIgnore(verified)
        val claimed = store.claimNext(NOW, SyncPolicy.LEASE_MS)!!
        assertEquals(SyncState.VERIFIED, claimed.state)
        processor().process(claimed, http, "tok")
        assertEquals(0, api.uploads)
        assertEquals(SyncState.DONE, store.only().state)
        assertNull(file.bytes)
    }

    @Test fun verifiedComArquivoAlteradoDepoisNaoApagaEReenvia() = runBlocking {
        val file = files.add("/dl/j.mp3", content)
        store.insertIgnore(pendingItem("/dl/j.mp3", size = content.size.toLong() - 1, mtime = 1_000L, state = SyncState.VERIFIED))
        val claimed = store.claimNext(NOW, SyncPolicy.LEASE_MS)!!
        processor().process(claimed, http, "tok")
        assertNotNull(file.bytes)
        assertEquals(SyncState.PENDING, store.only().state)
    }

    @Test fun falhaAoApagarMantemVerifiedEApagaNaProximaPassada() = runBlocking {
        val item = queued("/dl/k.mp3")
        val file = files.files.getValue("/dl/k.mp3")
        file.failDelete = true
        processor().process(item, http, "tok")
        assertEquals(SyncState.VERIFIED, store.only().state)
        assertTrue(store.only().lastError!!.contains("apagar"))
        assertNotNull(file.bytes)
        // Próxima passada, quando a exclusão volta a funcionar: não reenvia, só apaga.
        file.failDelete = false
        val retry = store.get(store.only().id)!!.copy(nextAttemptAt = 0)
        store.save(retry)
        processor().process(store.claimNext(NOW, SyncPolicy.LEASE_MS)!!, http, "tok")
        assertEquals(1, api.uploads)
        assertEquals(SyncState.DONE, store.only().state)
        assertNull(file.bytes)
    }

    @Test fun politicaDeManterCopiaLocalNaoApagaMasConcluiNoServidor() = runBlocking {
        deleteLocal = false
        val item = queued("/dl/l.mp3")
        processor().process(item, http, "tok")
        assertEquals(SyncState.DONE, store.only().state)
        assertEquals(0L, store.only().localDeletedAt)
        assertNotNull(files.files.getValue("/dl/l.mp3").bytes)
        assertTrue(api.serverFiles.containsKey("l.mp3"))
    }

    @Test fun autenticacaoRecusadaPausaSemContarTentativaNemApagar() = runBlocking {
        val item = queued("/dl/m.mp3")
        api.forced += UploadOutcome(UploadResult.AuthFailed(403, "expirou"), null, 0)
        val step = processor().process(item, http, "tok")
        assertEquals(SyncProcessor.Step.AUTH, step)
        assertEquals(SyncState.PENDING, store.only().state)
        assertEquals(0, store.only().attempts)
        assertNotNull(files.files.getValue("/dl/m.mp3").bytes)
    }

    @Test fun nomeNoServidorIgualAoDoArquivoComAcentosEEspacos() = runBlocking {
        val item = queued("/dl/mp3/Música de Teste - Ação (ft. Zé) [abc123].mp3")
        processor().process(item, http, "tok")
        assertTrue(api.serverFiles.containsKey("Música de Teste - Ação (ft. Zé) [abc123].mp3"))
    }
}
