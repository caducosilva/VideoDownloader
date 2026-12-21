package com.abobi.video.downloader.sync

/**
 * Categorias aceitas pelo endpoint de upload do servidor doméstico.
 * O valor de [serverName] é o parâmetro `cat` da API e coincide com as pastas
 * `D:\ServidorMedia\Musicas` e `D:\ServidorMedia\Videoclipes`.
 */
enum class SyncCategory(val serverName: String, val extensions: Set<String>) {
    MUSIC(
        "Musicas",
        setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "wma", "alac", "aiff", "ape"),
    ),
    VIDEO(
        "Videoclipes",
        setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "ts", "mpg", "mpeg", "wmv"),
    );

    fun accepts(extension: String): Boolean = extension.lowercase() in extensions

    companion object {
        fun fromServerName(name: String): SyncCategory? = entries.firstOrNull { it.serverName == name }

        /** Escolha pela extensão quando a origem não informa a intenção (ex.: varredura). */
        fun guessByExtension(extension: String): SyncCategory? =
            entries.firstOrNull { it.accepts(extension) }
    }
}

/**
 * Estados da fila. O estado fica gravado no SQLite antes de cada passo irreversível,
 * de modo que um reinício (app fechado, reboot, processo morto) retoma do ponto certo.
 */
object SyncState {
    /** Aguardando envio (inclui itens com retentativa agendada em `nextAttemptAt`). */
    const val PENDING = "PENDING"

    /** Envio em curso; `leaseUntil` expira sozinho se o processo morrer. */
    const val UPLOADING = "UPLOADING"

    /** Servidor confirmou tamanho e SHA-256; falta apagar a cópia local. */
    const val VERIFIED = "VERIFIED"

    /** Confirmado no servidor e cópia local removida (ou política de manter a cópia). */
    const val DONE = "DONE"

    /** Servidor recusou de forma definitiva (formato, tamanho zero). A cópia local fica. */
    const val REJECTED = "REJECTED"

    /** Arquivo local sumiu antes do envio. */
    const val MISSING = "MISSING"

    /** Existe arquivo igual no servidor, mas sem prova de SHA-256 do que foi enviado. */
    const val DUPLICATE_UNPROVEN = "DUPLICATE_UNPROVEN"

    val ACTIVE = setOf(PENDING, UPLOADING, VERIFIED)
}

/** Instantâneo do arquivo local usado para detectar alteração durante o envio. */
data class LocalSnapshot(val size: Long, val mtimeMs: Long)

/** Resposta do servidor ao upload, já interpretada. */
sealed class UploadResult {
    /** `salvo` ou `duplicado_ignorado`. [sha256] vem vazio quando o servidor não o informa. */
    data class Accepted(
        val status: String,
        val serverSize: Long,
        val sha256: String?,
        val remoteFile: String?,
        val rel: String?,
    ) : UploadResult()

    /** 409: já existe arquivo diferente com o mesmo nome. */
    data object NameConflict : UploadResult()

    /** Recusa definitiva: não adianta tentar de novo sem mudar o arquivo. */
    data class Rejected(val http: Int, val message: String) : UploadResult()

    /** 401/403: token ausente, expirado ou fora da rede permitida. */
    data class AuthFailed(val http: Int, val message: String) : UploadResult()

    /** Falha temporária (5xx, 400 de upload incompleto, 507): tentar de novo mais tarde. */
    data class Transient(val http: Int, val message: String, val longWait: Boolean = false) : UploadResult()

    /** Sem rota até o servidor (timeout de conexão, rede caiu). Não conta como tentativa. */
    data class Unreachable(val message: String) : UploadResult()

    /** A conexão caiu no meio do envio. Conta como tentativa, com espera crescente. */
    data class Interrupted(val message: String) : UploadResult()
}
