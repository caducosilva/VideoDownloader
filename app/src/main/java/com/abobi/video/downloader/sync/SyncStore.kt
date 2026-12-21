package com.abobi.video.downloader.sync

/**
 * Operações de fila que o [SyncProcessor] e o [SyncQueue] precisam. A implementação real
 * ([RoomSyncStore]) grava em SQLite; os testes usam uma versão em memória.
 */
interface SyncStore {
    suspend fun get(id: Long): SyncItem?
    suspend fun getByPath(path: String): SyncItem?
    suspend fun insertIgnore(item: SyncItem): Long
    suspend fun save(item: SyncItem)
    suspend fun claimNext(now: Long, leaseMs: Long): SyncItem?
    suspend fun earliestFutureAttempt(now: Long): Long?
    suspend fun hasReady(now: Long): Boolean
    suspend fun activeCount(): Int
    suspend fun recent(limit: Int): List<SyncItem>
    suspend fun countsByState(): Map<String, Int>
    suspend fun requeue(states: List<String>, now: Long): Int
    suspend fun recoverInterrupted(now: Long): Int
}

class RoomSyncStore(private val dao: SyncDao) : SyncStore {
    override suspend fun get(id: Long) = dao.get(id)
    override suspend fun getByPath(path: String) = dao.getByPath(path)
    override suspend fun insertIgnore(item: SyncItem) = dao.insertIgnore(item)
    override suspend fun save(item: SyncItem) = dao.update(item)
    override suspend fun claimNext(now: Long, leaseMs: Long) = dao.claimNext(now, leaseMs)
    override suspend fun earliestFutureAttempt(now: Long) = dao.earliestFutureAttempt(now)
    override suspend fun hasReady(now: Long) = dao.nextReady(now) != null
    override suspend fun activeCount() = dao.activeCount()
    override suspend fun recent(limit: Int) = dao.recent(limit)
    override suspend fun countsByState(): Map<String, Int> = dao.countsByState().associate { it.state to it.n }
    override suspend fun requeue(states: List<String>, now: Long) = dao.requeueStates(states, now)
    override suspend fun recoverInterrupted(now: Long) = dao.recoverInterrupted(now)
}

/**
 * Entrada na fila. Idempotente por caminho: o mesmo arquivo não entra duas vezes, e um
 * arquivo novo que reaproveita um caminho já concluído (mesmo nome, outro conteúdo) volta
 * a ser enviado.
 */
class SyncQueue(private val store: SyncStore, private val files: LocalFiles, private val clock: () -> Long) {

    sealed class Enqueued {
        data class Added(val item: SyncItem) : Enqueued()
        data object AlreadyKnown : Enqueued()
        data class Skipped(val reason: String) : Enqueued()
    }

    /** [notBefore]: primeira tentativa permitida (a varredura espera o arquivo estabilizar). */
    suspend fun enqueue(path: String, category: SyncCategory, notBefore: Long = 0L): Enqueued {
        val file = files.resolve(path)
        val snap = file.snapshot() ?: return Enqueued.Skipped("arquivo inexistente")
        if (snap.size <= 0L) return Enqueued.Skipped("arquivo vazio")
        val fileName = file.displayName
        val ext = RemoteNames.extensionOf(fileName)
        val now = clock()
        val existing = store.getByPath(path)
        if (existing != null) {
            val sameFile = existing.sizeBytes == snap.size && existing.mtimeMs == snap.mtimeMs
            if (sameFile || existing.state in SyncState.ACTIVE) return Enqueued.AlreadyKnown
            // Mesmo caminho, conteúdo novo: reabre o item com o novo instantâneo.
            val reopened = existing.copy(
                category = category.serverName,
                remoteName = RemoteNames.sanitize(fileName),
                sizeBytes = snap.size,
                mtimeMs = snap.mtimeMs,
                state = SyncState.PENDING,
                attempts = 0,
                nextAttemptAt = notBefore,
                leaseUntil = 0,
                lastError = null,
                lastHttp = 0,
                localSha256 = null,
                serverSha256 = null,
                serverRel = null,
                verifiedAt = 0,
                localDeletedAt = 0,
                updatedAt = now,
            )
            store.save(reopened)
            return Enqueued.Added(reopened)
        }
        if (ext.isEmpty()) return Enqueued.Skipped("sem extensão")
        val item = SyncItem(
            localPath = path,
            fileName = fileName,
            remoteName = RemoteNames.sanitize(fileName),
            category = category.serverName,
            sizeBytes = snap.size,
            mtimeMs = snap.mtimeMs,
            nextAttemptAt = notBefore,
            createdAt = now,
            updatedAt = now,
        )
        val id = store.insertIgnore(item)
        return if (id > 0) Enqueued.Added(item.copy(id = id)) else Enqueued.AlreadyKnown
    }
}
