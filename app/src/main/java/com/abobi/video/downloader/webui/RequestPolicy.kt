package com.abobi.video.downloader.webui

import com.abobi.video.downloader.sync.RemoteStatus
import com.abobi.video.downloader.sync.RemoteSubmit

/** Quem cuida de um pedido da fila e o que fazer depois de cada resposta. Sem Android: testável na JVM. */
object RequestPolicy {
    /** Tempo sem resposta antes de o celular assumir um pedido que já estava no servidor. */
    const val SERVER_GRACE_MS = 120_000L
    /** Depois disso o pedido continua guardado, mas só tenta de novo de tempos em tempos. */
    const val MAX_LOCAL_ATTEMPTS = 5
    const val PARKED_RETRY_MS = 6 * 60 * 60_000L
    const val MAX_LOST_JOBS = 2

    sealed class Step {
        /** Continua com o servidor (com o número do pedido, se houver). */
        data class Server(val jobId: String?) : Step()
        data object Phone : Step()
        data class Finished(val title: String) : Step()
    }

    /** Perfil do Instagram e faixa do Spotify dependem do que só o celular tem (sessão e dados da faixa). */
    fun serverCan(url: String): Boolean =
        !url.startsWith("ig-media:") && !Regex("""(spotify\.com|spotify\.link|spoti\.fi)/""", RegexOption.IGNORE_CASE).containsMatchIn(url)

    fun afterSubmit(result: RemoteSubmit): Step = when (result) {
        is RemoteSubmit.Accepted -> Step.Server(result.jobId)
        is RemoteSubmit.Refused -> Step.Phone
        RemoteSubmit.Unavailable -> Step.Phone
    }

    fun afterStatus(jobId: String, status: RemoteStatus, lostJobs: Int): Step = when (status) {
        is RemoteStatus.Done -> Step.Finished(status.title)
        // Login, bloqueio ou erro no servidor: o celular tenta com as contas dele.
        is RemoteStatus.Failed -> Step.Phone
        RemoteStatus.Missing -> if (lostJobs >= MAX_LOST_JOBS) Step.Phone else Step.Server(null)
        is RemoteStatus.Running, RemoteStatus.Unavailable -> Step.Server(jobId)
    }

    /** Servidor fora do ar: pedido novo vai já para o celular; o que estava lá espera a carência. */
    fun phoneTakesOver(jobId: String?, offlineForMs: Long): Boolean = jobId == null || offlineForMs >= SERVER_GRACE_MS

    fun retryDelayMs(attempts: Int): Long = if (attempts >= MAX_LOCAL_ATTEMPTS) PARKED_RETRY_MS else (30_000L shl (attempts - 1).coerceIn(0, 6)).coerceAtMost(1_800_000L)
}
