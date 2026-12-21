package com.abobi.video.downloader.sync

/** Constantes e regras de tempo da sincronização. Tudo puro, para teste na JVM. */
object SyncPolicy {
    /** Validade da reserva (lease) de um item em UPLOADING; vencida, outro ciclo reassume. */
    const val LEASE_MS = 15 * 60_000L

    /** Varredura: arquivo alterado há menos que isso ainda pode estar sendo gravado (merge do ffmpeg). */
    const val STABLE_AFTER_MS = 20_000L

    /** Limite de renomeações por conflito de nome antes de desistir do ciclo. */
    const val MAX_NAME_CONFLICTS = 5

    /** Espera após falha: 30 s, 2 min, 10 min, 30 min, depois 1 h. */
    private val BACKOFF_MS = longArrayOf(30_000L, 120_000L, 600_000L, 1_800_000L, 3_600_000L)

    /** Espera longa para falta de espaço no servidor. */
    const val LONG_WAIT_MS = 30 * 60_000L

    fun backoffMs(attempts: Int): Long =
        BACKOFF_MS[(attempts - 1).coerceIn(0, BACKOFF_MS.lastIndex)]

    /** Quantas tentativas com falha de transporte antes de avisar o usuário. */
    const val ALERT_AFTER_ATTEMPTS = 5
}

/** Decisão pura de verificação: o que a resposta do servidor prova sobre o arquivo local. */
object UploadVerifier {
    sealed class Verdict {
        /** Tamanho e SHA-256 conferem: pode apagar a cópia local. */
        data object Verified : Verdict()

        /** Mesmo nome e mesmo conteúdo já no servidor, mas sem SHA-256 do que foi enviado. */
        data object DuplicateUnproven : Verdict()

        /** O servidor devolveu algo que não bate com o arquivo local. */
        data class Mismatch(val reason: String) : Verdict()
    }

    /**
     * @param localSize tamanho em bytes lido do arquivo local
     * @param localSha256 SHA-256 calculado sobre os bytes efetivamente enviados
     * @param secureTransport true quando o envio foi por HTTPS (integridade garantida pelo TLS)
     */
    fun verify(
        accepted: UploadResult.Accepted,
        localSize: Long,
        localSha256: String,
        secureTransport: Boolean,
    ): Verdict {
        if (accepted.serverSize != localSize) {
            return Verdict.Mismatch("tamanho no servidor ${accepted.serverSize} difere do local $localSize")
        }
        val serverSha = accepted.sha256?.lowercase()
        if (serverSha != null) {
            return if (serverSha == localSha256.lowercase()) {
                Verdict.Verified
            } else {
                Verdict.Mismatch("SHA-256 do servidor difere do enviado")
            }
        }
        // Sem SHA-256 na resposta: só é prova quando o servidor já tinha um arquivo idêntico
        // ao recebido (status duplicado) e o transporte garante que recebido == enviado.
        return if (accepted.status == "duplicado_ignorado" && secureTransport) {
            Verdict.Verified
        } else if (accepted.status == "duplicado_ignorado") {
            Verdict.DuplicateUnproven
        } else {
            Verdict.Mismatch("resposta sem SHA-256")
        }
    }
}
