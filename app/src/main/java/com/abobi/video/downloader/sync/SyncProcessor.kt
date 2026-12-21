package com.abobi.video.downloader.sync

/**
 * Processa um item da fila: envia, confere e só então apaga a cópia local.
 *
 * Regras de segurança, nesta ordem:
 *  1. A cópia local nunca é apagada antes de [UploadVerifier] devolver `Verified`
 *     (tamanho e SHA-256 do servidor iguais aos dos bytes enviados) e do estado `VERIFIED`
 *     estar gravado no banco.
 *  2. Antes de apagar, o arquivo é lido de novo (tamanho e data): se mudou desde o envio, não é apagado.
 *  3. Qualquer falha (rede, timeout, 5xx, falta de espaço, conflito, reinício) deixa o arquivo
 *     local intacto e o item em `PENDING` com espera crescente.
 *
 * Não depende de Android: roda na JVM com repositório e servidor falsos.
 */
class SyncProcessor(
    private val store: SyncStore,
    private val files: LocalFiles,
    private val api: ServerApi,
    private val mediaIndex: MediaIndex,
    private val deleteLocalAfterVerified: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onProgress: (item: SyncItem, sent: Long, total: Long) -> Unit = { _, _, _ -> },
    private val log: (String) -> Unit = {},
) {
    enum class Step { CONTINUE, OFFLINE, AUTH }

    suspend fun process(claimed: SyncItem, endpoint: Endpoint, token: String): Step {
        var item = claimed
        if (item.state == SyncState.VERIFIED) return finishLocal(item)

        var conflicts = 0
        while (true) {
            val now = clock()
            val file = files.resolve(item.localPath)
            val snap = file.snapshot()
                ?: return park(item, SyncState.MISSING, "arquivo local não encontrado")
            if (snap.size <= 0L) return park(item, SyncState.REJECTED, "arquivo vazio")
            val category = SyncCategory.fromServerName(item.category)
                ?: return park(item, SyncState.REJECTED, "categoria desconhecida: ${item.category}")
            val ext = RemoteNames.extensionOf(item.remoteName)
            if (!category.accepts(ext)) {
                return park(item, SyncState.REJECTED, "formato .$ext não aceito em ${category.serverName}")
            }

            // Grava o instantâneo que será enviado; a conferência final compara com ele.
            item = item.copy(sizeBytes = snap.size, mtimeMs = snap.mtimeMs, updatedAt = now)
            store.save(item)

            val request = UploadRequest(endpoint, token, category, item.remoteName, snap.size)
            val outcome = api.upload(request, file) { sent, total -> onProgress(item, sent, total) }

            when (val result = outcome.result) {
                is UploadResult.Accepted ->
                    return afterAccepted(item, snap, file, result, outcome, endpoint, token, category)

                UploadResult.NameConflict -> {
                    conflicts++
                    if (conflicts > SyncPolicy.MAX_NAME_CONFLICTS) {
                        return retryLater(item, "conflito de nome persistente no servidor", 409, longWait = false)
                    }
                    val names = api.listNames(endpoint, token, category)
                        ?: return retryLater(item, "não consegui listar os nomes do servidor", 0, longWait = false)
                    var free = RemoteNames.nextFreeName(item.remoteName, names)
                    if (free == item.remoteName) free = RemoteNames.nextFreeName(item.remoteName, names + item.remoteName)
                    log("nome ${item.remoteName} ocupado por arquivo diferente; usando $free")
                    item = item.copy(remoteName = free, updatedAt = clock())
                    store.save(item)
                }

                is UploadResult.Rejected -> return park(item, SyncState.REJECTED, result.message, result.http)

                is UploadResult.AuthFailed -> {
                    store.save(
                        item.copy(
                            state = SyncState.PENDING, leaseUntil = 0, nextAttemptAt = 0,
                            lastError = "autenticação recusada: ${result.message}", lastHttp = result.http,
                            updatedAt = clock(),
                        )
                    )
                    return Step.AUTH
                }

                is UploadResult.Transient ->
                    return retryLater(item, result.message, result.http, result.longWait)

                is UploadResult.Unreachable -> {
                    store.save(
                        item.copy(
                            state = SyncState.PENDING, leaseUntil = 0, nextAttemptAt = 0,
                            lastError = "servidor inacessível: ${result.message}", updatedAt = clock(),
                        )
                    )
                    return Step.OFFLINE
                }

                is UploadResult.Interrupted -> {
                    retryLater(item, "conexão interrompida durante o envio: ${result.message}", 0, false)
                    return Step.OFFLINE
                }
            }
        }
    }

    private suspend fun afterAccepted(
        item: SyncItem,
        snap: LocalSnapshot,
        file: LocalFile,
        accepted: UploadResult.Accepted,
        outcome: UploadOutcome,
        endpoint: Endpoint,
        token: String,
        category: SyncCategory,
    ): Step {
        val created = accepted.status == "salvo"
        val now = clock()

        val after = file.snapshot()
        if (after == null || after != snap) {
            if (created) accepted.rel?.let { api.quarantine(endpoint, token, category, it) }
            return retryLater(item, "o arquivo mudou durante o envio", 0, longWait = false)
        }
        val sentSha = outcome.sentSha256
            ?: return retryLater(item, "envio sem SHA-256 local", 0, longWait = false)

        return when (val verdict = UploadVerifier.verify(accepted, snap.size, sentSha, endpoint.secure)) {
            UploadVerifier.Verdict.Verified -> {
                val verified = item.copy(
                    state = SyncState.VERIFIED, attempts = 0, nextAttemptAt = 0, leaseUntil = 0,
                    lastError = null, lastHttp = 200, localSha256 = sentSha,
                    serverSha256 = accepted.sha256, serverRel = accepted.rel ?: accepted.remoteFile,
                    verifiedAt = now, updatedAt = now,
                )
                // O estado VERIFIED é gravado ANTES de qualquer exclusão.
                store.save(verified)
                finishLocal(verified)
            }

            UploadVerifier.Verdict.DuplicateUnproven -> {
                store.save(
                    item.copy(
                        state = SyncState.DUPLICATE_UNPROVEN, leaseUntil = 0, localSha256 = sentSha,
                        serverRel = accepted.rel ?: accepted.remoteFile, lastHttp = 200,
                        lastError = "já existe arquivo idêntico no servidor, mas ele não devolveu o SHA-256 para provar",
                        updatedAt = now,
                    )
                )
                Step.CONTINUE
            }

            is UploadVerifier.Verdict.Mismatch -> {
                if (created) accepted.rel?.let { api.quarantine(endpoint, token, category, it) }
                retryLater(item, "integridade: ${verdict.reason}", 200, longWait = false)
            }
        }
    }

    /** Apaga a cópia local de um item já verificado, com releitura de segurança. */
    suspend fun finishLocal(item: SyncItem): Step {
        val now = clock()
        val file = files.resolve(item.localPath)
        val snap = file.snapshot()
        if (snap == null) {
            store.save(item.copy(state = SyncState.DONE, leaseUntil = 0, localDeletedAt = now, updatedAt = now))
            return Step.CONTINUE
        }
        if (snap.size != item.sizeBytes || snap.mtimeMs != item.mtimeMs) {
            // O arquivo mudou depois da verificação: não é o que o servidor confirmou.
            store.save(
                item.copy(
                    state = SyncState.PENDING, leaseUntil = 0, nextAttemptAt = 0, verifiedAt = 0,
                    sizeBytes = snap.size, mtimeMs = snap.mtimeMs,
                    lastError = "o arquivo local mudou depois da conferência; será reenviado", updatedAt = now,
                )
            )
            return Step.CONTINUE
        }
        if (!deleteLocalAfterVerified()) {
            store.save(item.copy(state = SyncState.DONE, leaseUntil = 0, lastError = null, updatedAt = now))
            return Step.CONTINUE
        }
        if (file.delete()) {
            mediaIndex.forget(item.localPath)
            store.save(item.copy(state = SyncState.DONE, leaseUntil = 0, lastError = null, localDeletedAt = now, updatedAt = now))
        } else {
            val attempts = item.attempts + 1
            store.save(
                item.copy(
                    state = SyncState.VERIFIED, attempts = attempts, leaseUntil = 0,
                    nextAttemptAt = now + SyncPolicy.backoffMs(attempts),
                    lastError = "no servidor e conferido, mas não consegui apagar a cópia do celular",
                    updatedAt = now,
                )
            )
        }
        return Step.CONTINUE
    }

    private suspend fun park(item: SyncItem, state: String, message: String, http: Int = 0): Step {
        store.save(item.copy(state = state, leaseUntil = 0, lastError = message, lastHttp = http, updatedAt = clock()))
        return Step.CONTINUE
    }

    private suspend fun retryLater(item: SyncItem, message: String, http: Int, longWait: Boolean): Step {
        val attempts = item.attempts + 1
        val wait = if (longWait) SyncPolicy.LONG_WAIT_MS else SyncPolicy.backoffMs(attempts)
        store.save(
            item.copy(
                state = SyncState.PENDING, attempts = attempts, leaseUntil = 0,
                nextAttemptAt = clock() + wait, lastError = message, lastHttp = http, updatedAt = clock(),
            )
        )
        return Step.CONTINUE
    }
}
