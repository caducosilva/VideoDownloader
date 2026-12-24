package com.abobi.video.downloader.sync

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Banco em memória com a mesma regra de seleção da consulta `nextReady` do DAO. */
class FakeStore : SyncStore {
    val items = LinkedHashMap<Long, SyncItem>()
    private var seq = 0L
    /** Estados gravados, na ordem, por item (para provar a ordem VERIFIED antes da exclusão). */
    val history = mutableListOf<Pair<Long, String>>()

    private fun put(i: SyncItem) { items[i.id] = i; history += i.id to i.state }

    override suspend fun get(id: Long) = items[id]
    override suspend fun getByPath(path: String) = items.values.firstOrNull { it.localPath == path }
    override suspend fun insertIgnore(item: SyncItem): Long {
        if (getByPath(item.localPath) != null) return -1
        val id = ++seq
        put(item.copy(id = id))
        return id
    }
    override suspend fun save(item: SyncItem) { put(item) }
    override suspend fun claimNext(now: Long, leaseMs: Long): SyncItem? {
        val next = items.values.filter {
            (it.state == SyncState.PENDING && it.nextAttemptAt <= now) ||
                (it.state == SyncState.UPLOADING && it.leaseUntil <= now) ||
                (it.state == SyncState.VERIFIED && it.nextAttemptAt <= now)
        }.sortedWith(compareBy({ if (it.state == SyncState.VERIFIED) 0 else 1 }, { it.createdAt })).firstOrNull()
            ?: return null
        if (next.state == SyncState.VERIFIED) return next
        val claimed = next.copy(state = SyncState.UPLOADING, leaseUntil = now + leaseMs, updatedAt = now)
        put(claimed)
        return claimed
    }
    override suspend fun earliestFutureAttempt(now: Long) =
        items.values.filter { it.state == SyncState.PENDING && it.nextAttemptAt > now }.minOfOrNull { it.nextAttemptAt }
    override suspend fun hasReady(now: Long) = items.values.any {
        (it.state == SyncState.PENDING && it.nextAttemptAt <= now) ||
            (it.state == SyncState.UPLOADING && it.leaseUntil <= now) ||
            (it.state == SyncState.VERIFIED && it.nextAttemptAt <= now)
    }
    override suspend fun activeCount() = items.values.count { it.state in SyncState.ACTIVE }
    override suspend fun recent(limit: Int) = items.values.sortedByDescending { it.updatedAt }.take(limit)
    override suspend fun countsByState() = items.values.groupingBy { it.state }.eachCount()
    override suspend fun requeue(states: List<String>, now: Long): Int {
        var n = 0
        items.values.filter { it.state in states }.forEach { put(it.copy(state = SyncState.PENDING, nextAttemptAt = 0, attempts = 0, lastError = null)); n++ }
        return n
    }
    override suspend fun recoverInterrupted(now: Long): Int {
        var n = 0
        items.values.filter { it.state == SyncState.UPLOADING }.forEach { put(it.copy(state = SyncState.PENDING, leaseUntil = 0, nextAttemptAt = 0)); n++ }
        return n
    }

    fun only(): SyncItem = items.values.single()
}

class FakeFile(
    override val path: String,
    var bytes: ByteArray?,
    var mtime: Long = 1_000L,
    var failDelete: Boolean = false,
    var onDelete: (() -> Unit)? = null,
) : LocalFile {
    override val displayName: String get() = path.substringAfterLast('/')
    override fun snapshot(): LocalSnapshot? = bytes?.let { LocalSnapshot(it.size.toLong(), mtime) }
    override fun open(): InputStream = ByteArrayInputStream(bytes ?: throw java.io.FileNotFoundException(path))
    override fun delete(): Boolean {
        onDelete?.invoke()
        if (failDelete) return false
        bytes = null
        return true
    }
}

class FakeFiles : LocalFiles {
    val files = HashMap<String, FakeFile>()
    fun add(path: String, content: ByteArray, mtime: Long = 1_000L) = FakeFile(path, content, mtime).also { files[path] = it }
    override fun resolve(path: String): LocalFile = files.getOrPut(path) { FakeFile(path, null) }
}

class FakeMediaIndex : MediaIndex {
    val forgotten = mutableListOf<String>()
    override fun forget(path: String) { forgotten += path }
}

/**
 * Servidor falso com a mesma semântica do familia_server.py: salva em nome livre, ignora
 * duplicado idêntico, devolve 409 para mesmo nome com conteúdo diferente, recusa formato.
 */
class FakeApi : ServerApi {
    val serverFiles = LinkedHashMap<String, ByteArray>()
    val quarantined = mutableListOf<String>()
    var uploads = 0
    var healthy = true
    var authOk = true
    var dupReturnsSha = true
    /** Quando definido, o servidor grava estes bytes em vez dos recebidos (corrupção em trânsito). */
    var corruptWith: ByteArray? = null
    var lieAboutSize: Long? = null
    /** Respostas forçadas, consumidas uma por upload. */
    val forced = ArrayDeque<UploadOutcome>()
    var onUpload: ((UploadRequest, LocalFile) -> Unit)? = null
    var pairResult: PairResult = PairResult.Paired("novo-token")
    var pairCalls = 0
    var lastToken: String? = null
    val healthByUrl = HashMap<String, Boolean>()

    override suspend fun health(endpoint: Endpoint): HealthInfo? {
        val ok = healthByUrl[endpoint.baseUrl] ?: healthy
        return if (ok) HealthInfo(true, "KA Familia") else null
    }

    override suspend fun checkAuth(endpoint: Endpoint, token: String): AuthCheck =
        if (!healthy) AuthCheck.UNREACHABLE else if (authOk && token != "expirado") AuthCheck.OK else AuthCheck.DENIED

    override suspend fun pair(endpoint: Endpoint, familyToken: String, profileId: String, pin: String, deviceId: String, deviceName: String): PairResult {
        pairCalls++
        return pairResult
    }

    override suspend fun upload(request: UploadRequest, file: LocalFile, onProgress: (Long, Long) -> Unit): UploadOutcome {
        uploads++
        lastToken = request.token
        onUpload?.invoke(request, file)
        forced.removeFirstOrNull()?.let { return it }
        val bytes = file.open().use { it.readBytes() }
        val sentSha = sha256Hex(bytes)
        onProgress(bytes.size.toLong(), bytes.size.toLong())
        val stored = corruptWith ?: bytes
        val existing = serverFiles[request.remoteName]
        if (existing != null) {
            return if (existing.contentEquals(stored)) {
                UploadOutcome(
                    UploadResult.Accepted("duplicado_ignorado", stored.size.toLong(), if (dupReturnsSha) sha256Hex(stored) else null, request.remoteName, null),
                    sentSha, bytes.size.toLong(),
                )
            } else UploadOutcome(UploadResult.NameConflict, sentSha, bytes.size.toLong())
        }
        serverFiles[request.remoteName] = stored
        return UploadOutcome(
            UploadResult.Accepted("salvo", lieAboutSize ?: stored.size.toLong(), sha256Hex(stored), request.remoteName, request.remoteName),
            sentSha, bytes.size.toLong(),
        )
    }

    override suspend fun profiles(endpoint: Endpoint, familyToken: String) = listOf(FamilyProfile("laura", "Laura", false))
    override suspend fun requestDownload(endpoint: Endpoint, token: String, url: String, audio: Boolean): RemoteSubmit = RemoteSubmit.Accepted("job-1")
    override suspend fun downloadStatus(endpoint: Endpoint, token: String, jobId: String): RemoteStatus = RemoteStatus.Done("t")

    override suspend fun listNames(endpoint: Endpoint, token: String, category: SyncCategory): List<String>? = serverFiles.keys.toList()

    override suspend fun quarantine(endpoint: Endpoint, token: String, category: SyncCategory, rel: String): Boolean {
        quarantined += rel
        serverFiles.remove(rel)
        return true
    }
}

class FakeSecrets(var token: String? = "tok", var renewal: Renewal? = null) : SecretStore {
    var renewalCleared = false
    override fun token() = token
    override fun saveToken(token: String?) { this.token = token }
    override fun renewal() = renewal
    override fun clearRenewal() { renewal = null; renewalCleared = true }
}

fun pendingItem(path: String, name: String = path.substringAfterLast('/'), category: SyncCategory = SyncCategory.MUSIC, size: Long = 0, mtime: Long = 1_000L, id: Long = 0, state: String = SyncState.PENDING) =
    SyncItem(
        id = id, localPath = path, fileName = name, remoteName = RemoteNames.sanitize(name), category = category.serverName,
        sizeBytes = size, mtimeMs = mtime, state = state, createdAt = 1, updatedAt = 1,
    )
