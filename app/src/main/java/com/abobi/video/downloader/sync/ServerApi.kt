package com.abobi.video.downloader.sync

import java.io.InputStream

/** Arquivo local candidato ao envio (caminho comum ou URI de documento). */
interface LocalFile {
    val path: String

    /** Nome do arquivo como o app o gravou (sem diretório). */
    val displayName: String

    /** Tamanho e data de modificação atuais; `null` se o arquivo não existe mais. */
    fun snapshot(): LocalSnapshot?

    fun open(): InputStream

    /** Apaga a cópia local. Devolve true só se o arquivo deixou de existir. */
    fun delete(): Boolean
}

interface LocalFiles {
    fun resolve(path: String): LocalFile
}

/** Atualiza o índice de mídia do Android depois de apagar o arquivo. */
fun interface MediaIndex {
    fun forget(path: String)
}

/** Endereço base já validado, sem barra final. */
data class Endpoint(val baseUrl: String) {
    val secure: Boolean get() = baseUrl.startsWith("https://", ignoreCase = true)
}

data class UploadRequest(
    val endpoint: Endpoint,
    val token: String,
    val category: SyncCategory,
    val remoteName: String,
    val size: Long,
)

/** Resultado do upload, com o SHA-256 dos bytes que de fato saíram do aparelho. */
data class UploadOutcome(
    val result: UploadResult,
    val sentSha256: String?,
    val sentBytes: Long,
)

sealed class PairResult {
    data class Paired(val token: String) : PairResult()
    data class Failed(val http: Int, val message: String, val credentialsWrong: Boolean) : PairResult()
    data class Unreachable(val message: String) : PairResult()
}

data class HealthInfo(val ok: Boolean, val serverName: String?)

enum class AuthCheck { OK, DENIED, UNREACHABLE }

data class FamilyProfile(val id: String, val name: String, val hasPin: Boolean)

/** Resposta ao pedido "servidor, baixe este link". */
sealed class RemoteSubmit {
    data class Accepted(val jobId: String) : RemoteSubmit()
    /** O servidor não aceita este link: o celular baixa. */
    data class Refused(val message: String) : RemoteSubmit()
    data object Unavailable : RemoteSubmit()
}

/** Andamento de um pedido feito ao servidor. */
sealed class RemoteStatus {
    data class Running(val waiting: Boolean) : RemoteStatus()
    data class Done(val title: String) : RemoteStatus()
    data class Failed(val message: String) : RemoteStatus()
    /** O servidor reiniciou e esqueceu o pedido. */
    data object Missing : RemoteStatus()
    data object Unavailable : RemoteStatus()
}

/**
 * Contrato com o servidor doméstico (familia_server.py, porta 8099).
 * A implementação real é [ServerClient]; os testes usam um falso.
 */
interface ServerApi {
    suspend fun health(endpoint: Endpoint): HealthInfo?

    /** Pessoas da família cadastradas. `null` se o servidor não respondeu ou recusou o token. */
    suspend fun profiles(endpoint: Endpoint, familyToken: String): List<FamilyProfile>?

    suspend fun requestDownload(endpoint: Endpoint, token: String, url: String, audio: Boolean): RemoteSubmit

    suspend fun downloadStatus(endpoint: Endpoint, token: String, jobId: String): RemoteStatus

    suspend fun pair(
        endpoint: Endpoint,
        familyToken: String,
        profileId: String,
        pin: String,
        deviceId: String,
        deviceName: String,
    ): PairResult

    /** Conexão sem interação, aceita pelo servidor apenas dentro da rede de casa. */
    suspend fun autoPair(endpoint: Endpoint, deviceId: String, deviceName: String): PairResult =
        PairResult.Unreachable("sem suporte")

    suspend fun upload(
        request: UploadRequest,
        file: LocalFile,
        onProgress: (sent: Long, total: Long) -> Unit,
    ): UploadOutcome

    /** Confere o token com uma chamada barata antes de enviar bytes. */
    suspend fun checkAuth(endpoint: Endpoint, token: String): AuthCheck

    /** Nomes já existentes na categoria (para escolher um nome livre). `null` se falhar. */
    suspend fun listNames(endpoint: Endpoint, token: String, category: SyncCategory): List<String>?

    /** Move para a quarentena do servidor um arquivo que acabamos de gravar e que não passou na conferência. */
    suspend fun quarantine(endpoint: Endpoint, token: String, category: SyncCategory, rel: String): Boolean
}
