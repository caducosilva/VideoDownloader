package com.abobi.video.downloader.sync

import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicBoolean

/** Configuração lida a cada ciclo (nunca em cache), para refletir mudanças feitas na tela. */
data class SyncConfig(
    val enabled: Boolean,
    val deleteLocalAfterVerified: Boolean,
    /** Endereços do servidor, na ordem de preferência. Vazio = não configurado. */
    val urls: List<String>,
    val autoRenew: Boolean,
)

/** Credenciais guardadas para renovar a sessão de administrador sem interação. */
data class Renewal(val familyToken: String, val profileId: String, val pin: String, val deviceId: String, val deviceName: String)

interface SecretStore {
    fun token(): String?
    fun saveToken(token: String?)
    fun renewal(): Renewal?
    fun clearRenewal()
}

/** Estado visível ao usuário (tela e notificação). */
enum class LinkState { DISABLED, NOT_PAIRED, IDLE, ONLINE, OFFLINE, AUTH_REQUIRED }

data class DrainReport(
    val link: LinkState,
    val processed: Int,
    /** Quando vale a pena tentar de novo (itens com espera, servidor offline). `null` = nada agendado. */
    val retryAt: Long?,
    val endpoint: String? = null,
    val detail: String? = null,
)

/**
 * Orquestra um ciclo de envio: escolhe o endereço do servidor que responde, confere o token,
 * renova a sessão quando permitido e processa a fila item a item.
 */
class SyncCore(
    private val store: SyncStore,
    private val api: ServerApi,
    private val processor: SyncProcessor,
    private val config: () -> SyncConfig,
    private val secrets: SecretStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onLink: (LinkState, String?) -> Unit = { _, _ -> },
) {
    private val mutex = Mutex()
    private val rerun = AtomicBoolean(false)

    /** Verdadeiro enquanto um ciclo está em andamento. */
    val busy: Boolean get() = mutex.isLocked

    /**
     * Executa um ciclo. Se outro já estiver rodando, apenas pede uma repetição ao final dele
     * (evita perder um item que chegou durante o ciclo).
     */
    suspend fun drain(): DrainReport {
        if (!mutex.tryLock()) {
            rerun.set(true)
            return DrainReport(LinkState.ONLINE, 0, null, detail = "ciclo em andamento")
        }
        try {
            var report: DrainReport
            var total = 0
            do {
                rerun.set(false)
                report = runOnce()
                total += report.processed
            } while (rerun.get() && report.link == LinkState.ONLINE)
            return report.copy(processed = total)
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun runOnce(): DrainReport {
        val cfg = config()
        if (!cfg.enabled) return report(LinkState.DISABLED, 0, null)
        val token0 = secrets.token()
        if (cfg.urls.isEmpty() || token0.isNullOrEmpty()) return report(LinkState.NOT_PAIRED, 0, null)

        val now = clock()
        if (store.activeCount() == 0) return report(LinkState.IDLE, 0, null)

        val future = store.earliestFutureAttempt(now)

        // Só procura o servidor se houver algo pronto para enviar agora.
        if (!store.hasReady(now)) return report(LinkState.IDLE, 0, future, detail = "aguardando nova tentativa")

        val endpoint = pickEndpoint(cfg.urls)
            ?: return report(LinkState.OFFLINE, 0, clock() + OFFLINE_RETRY_MS, detail = "servidor não respondeu")

        var token: String = token0
        when (api.checkAuth(endpoint, token)) {
            AuthCheck.OK -> Unit
            AuthCheck.UNREACHABLE -> return report(LinkState.OFFLINE, 0, clock() + OFFLINE_RETRY_MS, endpoint.baseUrl, "servidor não respondeu à conferência")
            AuthCheck.DENIED -> {
                token = renew(cfg, endpoint) ?: return report(LinkState.AUTH_REQUIRED, 0, null, endpoint.baseUrl, "sessão recusada; pareie de novo")
            }
        }
        onLink(LinkState.ONLINE, endpoint.baseUrl)

        var processed = 0
        var renewedThisCycle = false
        while (true) {
            val item = store.claimNext(clock(), SyncPolicy.LEASE_MS) ?: break
            when (processor.process(item, endpoint, token)) {
                SyncProcessor.Step.CONTINUE -> processed++
                SyncProcessor.Step.OFFLINE -> {
                    return report(LinkState.OFFLINE, processed, clock() + OFFLINE_RETRY_MS, endpoint.baseUrl, "conexão perdida")
                }
                SyncProcessor.Step.AUTH -> {
                    val renewed = if (renewedThisCycle) null else renew(cfg, endpoint)
                    renewedThisCycle = true
                    if (renewed == null) {
                        return report(LinkState.AUTH_REQUIRED, processed, null, endpoint.baseUrl, "sessão recusada; pareie de novo")
                    }
                    token = renewed
                }
            }
        }
        return report(LinkState.ONLINE, processed, store.earliestFutureAttempt(clock()), endpoint.baseUrl)
    }

    /** Endereço que responde e acesso válido, ou `null` se o servidor está fora ou recusou o aparelho. */
    suspend fun connect(): Pair<Endpoint, String>? {
        val cfg = config()
        val token = secrets.token()
        if (!cfg.enabled || token.isNullOrEmpty()) return null
        val endpoint = pickEndpoint(cfg.urls) ?: return null
        return when (api.checkAuth(endpoint, token)) {
            AuthCheck.OK -> endpoint to token
            AuthCheck.UNREACHABLE -> null
            AuthCheck.DENIED -> renew(cfg, endpoint)?.let { endpoint to it }
        }
    }

    private suspend fun pickEndpoint(urls: List<String>): Endpoint? {
        for (raw in urls) {
            val endpoint = EndpointPolicy.normalize(raw) ?: continue
            val health = api.health(endpoint)
            if (health != null && health.ok) return endpoint
        }
        return null
    }

    /** Renova a sessão com as credenciais guardadas. `null` se não houver ou se forem recusadas. */
    private suspend fun renew(cfg: SyncConfig, endpoint: Endpoint): String? {
        if (!cfg.autoRenew) return null
        val renewal = secrets.renewal() ?: return null
        return when (val r = api.pair(endpoint, renewal.familyToken, renewal.profileId, renewal.pin, renewal.deviceId, renewal.deviceName)) {
            is PairResult.Paired -> {
                secrets.saveToken(r.token)
                // O acesso novo se mantém pelo uso: a senha guardada por versões antigas não é mais necessária.
                secrets.clearRenewal()
                r.token
            }
            is PairResult.Failed -> {
                if (r.credentialsWrong) {
                    // PIN ou token mudaram no servidor: apaga o que está guardado para não insistir.
                    secrets.clearRenewal()
                    secrets.saveToken(null)
                }
                null
            }
            is PairResult.Unreachable -> null
        }
    }

    private fun report(link: LinkState, processed: Int, retryAt: Long?, endpoint: String? = null, detail: String? = null): DrainReport {
        onLink(link, endpoint)
        return DrainReport(link, processed, retryAt, endpoint, detail)
    }

    companion object {
        const val OFFLINE_RETRY_MS = 60_000L
    }
}
