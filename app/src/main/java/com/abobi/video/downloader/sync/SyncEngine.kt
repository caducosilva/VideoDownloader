package com.abobi.video.downloader.sync

import android.content.Context
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.delay
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Liga as peças ao Android: banco, configurações, serviço em primeiro plano, WorkManager,
 * rede e notificações. A lógica de decisão está em [SyncCore] e [SyncProcessor].
 */
object SyncEngine {
    private const val TAG = "SyncEngine"

    private val lock = Any()
    private val initialized = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var app: Context
    lateinit var settings: SyncSettings
        private set
    lateinit var store: SyncStore
        private set
    lateinit var queue: SyncQueue
        private set
    lateinit var api: ServerApi
        private set
    private lateinit var core: SyncCore

    @Volatile private var inflight: Deferred<DrainReport>? = null
    private var wantAnother = false

    @Volatile private var lastKickAt = 0L

    /** Há download em andamento: o serviço em primeiro plano continua no ar. */
    @Volatile var downloading = false

    suspend fun connect(): Pair<Endpoint, String>? = runCatching { core.connect() }.getOrNull()

    /** Progresso do arquivo em envio, para a tela. */
    data class Progress(val name: String, val sent: Long, val total: Long)
    @Volatile var progress: Progress? = null
        private set

    /** Estado por caminho local, para a tela de downloads mostrar "No servidor". */
    private val stateByPath = ConcurrentHashMap<String, String>()

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        app = context.applicationContext
        settings = SyncSettings(app)
        val db = SyncDatabase.get(app)
        store = RoomSyncStore(db.dao())
        api = ServerClient()
        val files = AndroidLocalFiles(app)
        queue = SyncQueue(store, files) { System.currentTimeMillis() }
        val processor = SyncProcessor(
            store = store,
            files = files,
            api = api,
            mediaIndex = AndroidMediaIndex(app),
            deleteLocalAfterVerified = { settings.deleteLocal },
            onProgress = { item, sent, total ->
                progress = Progress(item.fileName, sent, total)
                if (sent == total || sent % (8L * 1024 * 1024) < 1_048_576L) {
                    SyncNotifications.updateProgress(app, "${item.fileName}", sent, total)
                }
                stateByPath[item.localPath] = SyncState.UPLOADING
            },
            log = { Log.d(TAG, it) },
        )
        core = SyncCore(
            store = store,
            api = api,
            processor = processor,
            config = { settings.config() },
            secrets = settings,
            onLink = { link, endpoint ->
                settings.lastLink = link
                if (endpoint != null) settings.lastEndpoint = endpoint
            },
        )
        scope.launch {
            // Nenhum envio sobrevive à morte do processo: o que estava em UPLOADING volta para a fila.
            val recovered = store.recoverInterrupted(System.currentTimeMillis())
            if (recovered > 0) Log.i(TAG, "$recovered envio(s) interrompido(s) voltaram para a fila")
            refreshStateCache()
            // O que for baixado antes de conectar também segue para o servidor depois.
            if (settings.enabledSince == 0L) settings.enabledSince = System.currentTimeMillis()
            // Agendado mesmo sem conexão: é o que acha o servidor quando ele voltar.
            SyncScheduler.ensurePeriodic(app)
            if (!autoPair() && settings.enabled) {
                reconcile(includeOld = false)
                if (store.activeCount() > 0) kick("partida do app")
            }
        }
        registerNetworkCallback()
    }

    private fun registerNetworkCallback() {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (settings.enabled) kick("rede disponível", debounceMs = 3_000L)
                    else scope.launch { delay(3_000L); autoPair() }
                }
            })
        }.onFailure { Log.w(TAG, "callback de rede indisponível: ${it.message}") }
    }

    // ------------------------------------------------------------------ conexão automática
    private val autoPairLock = Mutex()

    /** Endereços do servidor de casa: rede local primeiro, Tailscale depois. */
    private val HOME_URLS = listOf(
        "http://192.168.15.20:8099", "http://192.168.15.22:8099",
        "http://192.168.15.2:8099", "http://100.110.64.36:8099",
    )

    /** Conecta sozinho quando o servidor de casa responde. Devolve true se conectou agora. */
    suspend fun autoPair(): Boolean = autoPairLock.withLock {
        if (!initialized.get() || settings.paired || settings.autoPairOff) return@withLock false
        runCatching {
            for (endpoint in HOME_URLS.mapNotNull(EndpointPolicy::normalize)) {
                if (api.health(endpoint)?.ok != true) continue
                val r = api.autoPair(endpoint, settings.deviceId, settings.deviceName)
                if (r !is PairResult.Paired) continue
                settings.saveToken(r.token)
                settings.clearRenewal()
                settings.urls = HOME_URLS
                settings.pairedAt = System.currentTimeMillis()
                settings.profileName = "Automático"
                settings.lastLink = LinkState.ONLINE
                reconcile(includeOld = false)
                refreshStateCache()
                kick("conexão automática")
                return@runCatching true
            }
            false
        }.onFailure { Log.w(TAG, "conexão automática falhou: ${it.message}") }.getOrDefault(false)
    }

    // ------------------------------------------------------------------ disparo
    /**
     * Pede um ciclo de envio agora, no próprio processo. Em paralelo garante a rede de
     * segurança do WorkManager, para o caso de o processo ser encerrado.
     */
    fun kick(reason: String, debounceMs: Long = 0L) {
        if (!initialized.get() || !settings.enabled) return
        val now = System.currentTimeMillis()
        if (debounceMs > 0 && now - lastKickAt < debounceMs) return
        lastKickAt = now
        scope.launch {
            if (!store.hasReady(System.currentTimeMillis())) return@launch
            Log.d(TAG, "kick: $reason")
            val foreground = SyncService.tryStart(app)
            if (foreground) SyncScheduler.enqueueInsurance(app) else SyncScheduler.enqueueExpedited(app)
            requestDrain()
        }
    }

    /**
     * Garante que haja um ciclo em andamento e que, se algo chegar durante ele, rode outra passada.
     * O mesmo ciclo é compartilhado entre o disparo no processo e o worker do WorkManager.
     */
    fun requestDrain(): Deferred<DrainReport> {
        synchronized(lock) {
            inflight?.let {
                wantAnother = true
                return it
            }
            wantAnother = false
            val run = scope.async {
                var last: DrainReport
                while (true) {
                    last = runCatching { core.drain() }.getOrElse {
                        Log.e(TAG, "falha no ciclo de envio", it)
                        DrainReport(LinkState.OFFLINE, 0, System.currentTimeMillis() + SyncCore.OFFLINE_RETRY_MS, detail = it.message)
                    }
                    val again = synchronized(lock) {
                        val more = wantAnother && last.link == LinkState.ONLINE
                        if (!more) inflight = null else wantAnother = false
                        more
                    }
                    if (!again) break
                }
                afterDrain(last)
                last
            }
            inflight = run
            return run
        }
    }

    private suspend fun afterDrain(report: DrainReport) {
        progress = null
        refreshStateCache()
        val counts = store.countsByState()
        when (report.link) {
            LinkState.AUTH_REQUIRED -> if (!reconnect()) SyncNotifications.alert(
                app, "Reconecte ao servidor",
                "O acesso deste celular ao servidor expirou. Conecte de novo pelo KA Família. Os arquivos continuam no celular.",
            )
            LinkState.ONLINE, LinkState.IDLE -> {
                val problems = (counts[SyncState.REJECTED] ?: 0) + (counts[SyncState.DUPLICATE_UNPROVEN] ?: 0) + (counts[SyncState.MISSING] ?: 0)
                if (problems == 0) SyncNotifications.clearAlert(app)
            }
            else -> Unit
        }
        report.retryAt?.let { SyncScheduler.scheduleRetry(app, it) }
        if (!store.hasReady(System.currentTimeMillis()) && !downloading) SyncService.requestStop()
    }

    /** Acesso vencido: descarta e tenta de novo sozinho, sem pedir nada. */
    private suspend fun reconnect(): Boolean {
        if (settings.autoPairOff) return false
        settings.saveToken(null)
        return autoPair()
    }

    // ------------------------------------------------------------------ entrada de arquivos
    /** Registra arquivos que acabaram de ser baixados. Nunca bloqueia nem lança. */
    fun onDownloadFinished(paths: List<String>, audio: Boolean?, privateMode: Boolean) {
        if (!initialized.get() || privateMode || paths.isEmpty()) return
        scope.launch {
            runCatching {
                var added = 0
                for (path in paths) {
                    val ext = RemoteNames.extensionOf(QueueNames.of(path))
                    if (ext !in SyncReconciler.MEDIA_EXTENSIONS) continue
                    val category = when (audio) {
                        true -> SyncCategory.MUSIC
                        false -> SyncCategory.VIDEO
                        null -> SyncCategory.guessByExtension(ext) ?: continue
                    }
                    if (queue.enqueue(path, category) is SyncQueue.Enqueued.Added) added++
                }
                if (added > 0) {
                    refreshStateCache()
                    if (!autoPair()) kick("download concluído")
                }
            }.onFailure { Log.w(TAG, "falha ao registrar download: ${it.message}") }
        }
    }

    /** Varre as pastas de download atrás de arquivos que ainda não estão na fila. */
    suspend fun reconcile(includeOld: Boolean): Int = runCatching {
        SyncReconciler.scan(
            queue = queue,
            audioDir = com.abobi.video.downloader.App.audioDownloadDir,
            videoDir = com.abobi.video.downloader.App.videoDownloadDir,
            since = if (includeOld) 0L else settings.enabledSince,
            now = System.currentTimeMillis(),
        )
    }.onFailure { Log.w(TAG, "varredura falhou: ${it.message}") }.getOrDefault(0)

    /** Download de comando personalizado: varre a pasta indicada. */
    fun onCommandFinished(directory: String) {
        if (!initialized.get() || !settings.enabled) return
        scope.launch {
            runCatching {
                val dir = File(directory)
                val added = SyncReconciler.scanDirectory(queue, dir, null, settings.enabledSince, System.currentTimeMillis())
                if (added > 0) kick("comando concluído")
            }
        }
    }

    // ------------------------------------------------------------------ consulta
    private suspend fun refreshStateCache() {
        runCatching {
            stateByPath.clear()
            store.recent(300).forEach { stateByPath[it.localPath] = it.state }
        }
    }

    fun syncStateOf(path: String?): String? = path?.let { stateByPath[it] }

    fun isBusy(): Boolean = inflight != null

    fun appContext(): Context = app
}

/** Nome de exibição a partir de um caminho ou URI, sem acessar o disco. */
internal object QueueNames {
    fun of(path: String): String {
        val tail = if (path.startsWith("content://")) {
            runCatching { java.net.URLDecoder.decode(path.substringAfterLast("%2F").substringAfterLast('/'), "UTF-8") }
                .getOrDefault(path)
        } else path
        return tail.substringAfterLast('/').substringAfterLast('\\')
    }
}
