package com.abobi.video.downloader.webui

import android.content.Context
import com.abobi.video.downloader.util.UrlLinkDetector
import com.abobi.video.downloader.util.YoutubeUrlHelper
import android.webkit.CookieManager
import android.util.Log
import com.abobi.video.downloader.App
import com.abobi.video.downloader.util.CookieHelper
import com.abobi.video.downloader.util.DownloadUtil
import com.abobi.video.downloader.util.FileUtil.getCookiesFile
import com.abobi.video.downloader.util.PlaylistResult
import com.abobi.video.downloader.util.SpotifyResolver
import com.abobi.video.downloader.util.VideoInfo
import com.yausername.youtubedl_android.YoutubeDL
import android.net.ConnectivityManager
import com.abobi.video.downloader.sync.DownloadRequest
import com.abobi.video.downloader.sync.Endpoint
import com.abobi.video.downloader.sync.RemoteStatus
import com.abobi.video.downloader.sync.SyncDatabase
import com.abobi.video.downloader.sync.SyncEngine
import com.abobi.video.downloader.sync.SyncNotifications
import com.abobi.video.downloader.sync.SyncScheduler
import com.abobi.video.downloader.sync.SyncService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mesma logica do server.py do prototipo, agora em Kotlin e usando o yt-dlp embarcado.
 * A fila fica gravada no banco. O servidor baixa; o celular só assume quando ele está fora do ar,
 * recusa o link ou falha (ex.: conteúdo que exige as contas deste aparelho).
 */
class DownloadEngine private constructor(private val context: Context) {

    companion object {
        private const val TAG = "DownloadEngine"
        private const val PREFS = "webui_settings"

        @Volatile private var instance: DownloadEngine? = null

        /** Uma só fila por processo: a tela e o trabalho em segundo plano usam a mesma. */
        fun get(context: Context): DownloadEngine = instance ?: synchronized(this) {
            instance ?: DownloadEngine(context.applicationContext).also { instance = it }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    internal val spotify = SpotifyAccount(context)
    private val tracks = ConcurrentHashMap<String, SpotifyResolver.Track>()
    private val library = Mp3Library(context)
    private val appVersion by lazy { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    private val instagram = ConcurrentHashMap<String, InstagramProfile.Media>()
    private val fila = mutableListOf<Item>()
    private val historico = mutableListOf<Item>()
    private val logs = ConcurrentHashMap<String, MutableList<String>>()
    private var atual: Item? = null
    private val cancelado = AtomicBoolean(false)
    private val dao by lazy { SyncDatabase.get(context).requests() }
    private val trava = Any()
    @Volatile private var trabalho: Job? = null
    @Volatile private var semServidorDesde = 0L

    init {
        runCatching {
            // O Room recusa leitura na linha principal, e a tela pode ser a primeira a criar o motor.
            runBlocking(Dispatchers.IO) { dao.all() }.forEach { row ->
                runCatching { Item.restore(JSONObject(row.payload)) }.onSuccess { fila.add(it) }.onFailure { Log.w(TAG, "pedido ilegível na fila: ${row.id}") }
            }
        }.onFailure { Log.w(TAG, "fila gravada indisponível: ${it.message}") }
    }

    data class Item(
        val id: String = UUID.randomUUID().toString().take(10),
        var url: String,
        var title: String = "",
        var uploader: String = "",
        var duration: String = "",
        var thumbnail: String? = null,
        var size: String = "",
        var mode: String = "video",
        var playlistTitle: String? = null,
        var album: String? = null,
        var status: String = "queued",
        var progress: Double = 0.0,
        var text: String = "",
        var file: String? = null,
        /** Pedido em andamento no servidor. */
        var jobId: String? = null,
        /** O servidor não conseguiu: este item é do celular. */
        var local: Boolean = false,
        var attempts: Int = 0,
        var lostJobs: Int = 0,
        var nextAt: Long = 0,
        var media: InstagramProfile.Media? = null,
    ) {
        fun save(): JSONObject = JSONObject()
            .put("id", id).put("url", url).put("title", title).put("uploader", uploader)
            .put("duration", duration).put("thumbnail", thumbnail).put("mode", mode)
            .put("playlistTitle", playlistTitle).put("album", album).put("jobId", jobId)
            .put("local", local).put("attempts", attempts).put("lostJobs", lostJobs).put("nextAt", nextAt).put("text", text)
            .apply { media?.let { put("media", JSONObject().put("name", it.name).put("url", it.url).put("ext", it.ext)) } }

        companion object {
            private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }

            fun restore(o: JSONObject) = Item(
                id = o.getString("id"), url = o.getString("url"), title = o.optString("title"),
                uploader = o.optString("uploader"), duration = o.optString("duration"), thumbnail = o.text("thumbnail"),
                mode = o.optString("mode", "video"), playlistTitle = o.text("playlistTitle"), album = o.text("album"),
                text = o.optString("text"), jobId = o.text("jobId"), local = o.optBoolean("local"),
                attempts = o.optInt("attempts"), lostJobs = o.optInt("lostJobs"), nextAt = o.optLong("nextAt"),
                media = o.optJSONObject("media")?.let { InstagramProfile.Media(it.getString("name"), it.getString("url"), it.getString("ext")) },
            )
        }

        fun json(): JSONObject = JSONObject()
            .put("id", id).put("url", url).put("title", title)
            .put("uploader", uploader).put("duration", duration)
            .put("thumbnail", thumbnail ?: JSONObject.NULL)
            .put("size", size).put("mode", mode).put("status", status)
            .put("progress", progress).put("text", text)
            .put("file", file ?: JSONObject.NULL)
            .put("server", jobId != null)
            .put("sync", com.abobi.video.downloader.sync.SyncEngine.syncStateOf(file) ?: JSONObject.NULL)
    }

    // ------------------------------------------------------------------ ajustes
    private fun mode() = if (prefs.getString("mode", "video") == "audio") "audio" else "video"

    private fun settingsJson() = JSONObject().put("mode", mode())

    fun updateMode(data: JSONObject): JSONObject {
        val value = data.getString("mode")
        require(value == "audio" || value == "video")
        prefs.edit().putString("mode", value).apply()
        return JSONObject().put("settings", settingsJson())
    }

    // ------------------------------------------------------------------ estado
    fun stateJson(): JSONObject {
        val filaArray = JSONArray()
        val agora = atual
        synchronized(fila) { fila.filter { it !== agora }.forEach { filaArray.put(it.json()) } }
        val histArray = JSONArray()
        synchronized(historico) { historico.forEach { histArray.put(it.json()) } }
        return JSONObject()
            .put("settings", settingsJson())
            .put("appVersion", appVersion)
            .put("queue", filaArray)
            .put("current", atual?.json() ?: JSONObject.NULL)
            .put("history", histArray)
            .put("running", trabalho?.isActive == true)
            .put("ytdlp", runCatching { YoutubeDL.getInstance().version(context) }.getOrNull() ?: "?")
    }

    fun logFor(id: String): JSONArray = JSONArray(logs[id] ?: emptyList<String>())

    private fun log(id: String, linha: String) {
        val lista = logs.getOrPut(id) { mutableListOf() }
        synchronized(lista) {
            lista.add(linha)
            if (lista.size > 300) lista.removeAt(0)
        }
        Log.d(TAG, linha)
    }

    // ------------------------------------------------------------------ informacoes do link
    private fun mp3Key(url: String) =
        YoutubeUrlHelper.extractVideoId(url)?.let { "youtube:$it" } ?: url

    fun info(url: String): JSONObject {
        val result = runCatching { resolveLink(url) }.getOrElse { return JSONObject().put("error", downloadError(it)) }
        val playlist = result.optJSONObject("playlist") ?: return result
        val source = result.optString("source")
        if (source == "instagram" || (source != "spotify" && mode() != "audio")) return result
        val entries = playlist.getJSONArray("entries")
        val seen = mutableSetOf<String>()
        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i)
            val link = entry.optString("url")
            val key = mp3Key(link)
            val status = when {
                link.isBlank() -> "unavailable"
                library.existing(key) != null -> "saved"
                !seen.add(key) -> "duplicate"
                else -> "missing"
            }
            entry.put("mp3Status", status)
        }
        playlist.put("audio", true)
        return result
    }

    private fun resolveLink(url: String): JSONObject {
        if (url.isBlank()) return JSONObject().put("error", "link vazio")

        if (SpotifyResolver.isSpotifyUrl(url)) return infoSpotify(url)

        UrlLinkDetector.instagramUsername(url)?.let { user ->
            val profile = InstagramProfile.read(user)
            instagram.clear()
            val entries = JSONArray()
            profile.media.forEach { media ->
                val key = "ig-media:" + UUID.randomUUID()
                instagram[key] = media
                entries.put(JSONObject().put("url", key).put("title", media.name + "." + media.ext))
            }
            return collection("@$user", entries, "instagram")
                .put("warning", profile.warnings.joinToString())
        }
        val temLista = url.contains("list=")
        return runCatching {
            val pure = temLista && (url.contains("/playlist") || mode() == "audio")
            val out = JSONObject()
            if (temLista || url.contains("/playlist")) {
                runCatching {
                    val playlist = DownloadUtil.getPlaylistOrVideoInfo(url).getOrThrow()
                    if (playlist is PlaylistResult && !playlist.entries.isNullOrEmpty()) {
                        val entradas = JSONArray()
                        playlist.entries.filterNotNull().forEach { e ->
                            entradas.put(
                                JSONObject()
                                    .put("id", e.id ?: "")
                                    .put("url", YoutubeUrlHelper.resolveEntryDownloadUrl(e))
                                    .put("title", e.title ?: "(sem titulo)")
                                    .put("uploader", e.uploader ?: e.channel ?: "")
                                    .put("duration", tempo((e.duration ?: 0.0).toInt()))
                                    .put("thumbnail", e.thumbnails?.lastOrNull()?.url ?: JSONObject.NULL)
                                    .put("size", "")
                            )
                        }
                        if (pure) return collection(playlist.title ?: "Playlist", entradas, "youtube")
                        out.put("kind", "both").put(
                            "playlist",
                            JSONObject()
                                .put("title", playlist.title ?: "Playlist")
                                .put("count", entradas.length())
                                .put("entries", entradas)
                        )
                    }
                }.onFailure { out.put("playlistError", it.message ?: "playlist indisponível") }
            }
            if (pure) error(out.optString("playlistError", "Lista vazia ou privada. Confira o login do YouTube."))
            val video = DownloadUtil.fetchVideoInfoFromUrl(url = url)
            if (video.isFailure && out.has("playlist")) {
                return out.put("kind", "collection")
            }
            out.put("kind", if (out.has("playlist")) "both" else "video")
                .put("video", videoJson(video.getOrThrow()))
        }.getOrElse { JSONObject().put("error", downloadError(it)) }
    }

    private fun collection(title: String, entries: JSONArray, source: String): JSONObject =
        JSONObject().put("source", source).put("kind", "collection")
            .put("playlist", JSONObject().put("title", title).put("entries", entries).put("count", entries.length()))

    private fun infoSpotify(url: String): JSONObject {
        val (kind, id) = SpotifyResolver.parse(url) ?: error("Link do Spotify inválido")
        val list = when {
            kind == "track" -> SpotifyResolver.fetchTracks(url)
            spotify.connected -> spotify.tracks(kind, id)
            kind == "collection" -> error("Conecte sua conta Spotify em Contas para ler as curtidas.")
            else -> SpotifyResolver.fetchTracks(url)
        }
        check(list.isNotEmpty()) { "Nenhuma faixa disponível. Confira seu login no Spotify." }
        val entries = JSONArray()
        list.forEach { t ->
            if (t.spotifyId.isBlank()) return@forEach
            val link = "https://open.spotify.com/track/${t.spotifyId}"
            tracks[link] = t
            entries.put(JSONObject().put("url", link).put("title", t.displayName)
                .put("uploader", t.artist).put("duration", tempo(t.durationSeconds)))
        }
        check(entries.length() > 0) { "O Spotify não informou os IDs das faixas." }
        if (kind == "track") return JSONObject().put("source", "spotify").put("kind", "video")
            .put("video", entries.getJSONObject(0))
        val title = when (kind) {
            "collection" -> "Músicas curtidas"
            "album" -> list.first().album.ifBlank { "Álbum Spotify" }
            else -> "Playlist Spotify"
        }
        return collection(title, entries, "spotify").apply {
            if (!spotify.connected) put("warning", "Prévia pública. Conecte o Spotify em Contas para consultar a lista completa.")
        }
    }

    private fun videoJson(v: VideoInfo): JSONObject = JSONObject()
        .put("id", v.id).put("url", v.webpageUrl ?: v.originalUrl ?: "")
        .put("title", v.title).put("uploader", v.uploader ?: v.uploaderId ?: "")
        .put("duration", tempo((v.duration ?: 0.0).toInt()))
        .put("thumbnail", v.thumbnail ?: JSONObject.NULL)
        .put("size", "").put("views", JSONObject.NULL)

    // ------------------------------------------------------------------ fila
    fun enqueue(entradas: JSONArray, modo: String?, tituloPlaylist: String?): Int {
        val novos = mutableListOf<Item>()
        synchronized(fila) {
            for (i in 0 until entradas.length()) {
                val e = entradas.optJSONObject(i) ?: continue
                val url = e.optString("url")
                if (url.isBlank()) continue
                val media = instagram[url]
                if (url.startsWith("ig-media:") && media == null) error("Reabra o perfil")
                val item = Item(
                        url = url,
                        title = e.optString("title").ifBlank { url },
                        uploader = e.optString("uploader"),
                        duration = e.optString("duration"),
                        thumbnail = e.optString("thumbnail").ifBlank { null },
                        mode = when {
                            media != null -> "video"
                            SpotifyResolver.isSpotifyUrl(url) -> "audio"
                            else -> modo ?: mode()
                        },
                        playlistTitle = tituloPlaylist,
                        album = e.optString("album").ifBlank { null },
                        media = media,
                    )
                // Toque repetido no mesmo link não cria outro pedido.
                val mesma = mp3Key(item.url)
                if (fila.any { it.mode == item.mode && mp3Key(it.url) == mesma }) continue
                fila.add(item)
                novos += item
            }
            gravar(novos)
        }
        SyncScheduler.ensurePeriodic(context)
        SyncScheduler.enqueueInsurance(context)
        startQueue()
        return novos.size
    }

    private fun gravar(itens: Collection<Item>) {
        if (itens.isEmpty()) return
        synchronized(fila) {
            dao.save(itens.mapNotNull { item ->
                val i = fila.indexOf(item)
                if (i < 0) null else DownloadRequest(item.id, i.toLong(), item.save().toString())
            })
        }
    }

    private fun tirar(item: Item) = synchronized(fila) {
        fila.removeAll { it.id == item.id }
        dao.delete(item.id)
    }

    private fun naFila(item: Item) = synchronized(fila) { fila.any { it === item } }

    fun removeFromQueue(id: String) = synchronized(fila) {
        fila.firstOrNull { it.id == id && it !== atual }?.let(::tirar)
    }

    fun moveUp(id: String) = synchronized(fila) {
        val i = fila.indexOfFirst { it.id == id }
        if (i > 0) {
            fila.add(i - 1, fila.removeAt(i))
            gravar(fila.toList())
        }
    }

    fun clearQueue() = synchronized(fila) { fila.filter { it !== atual }.forEach(::tirar) }

    fun clearHistory() = synchronized(historico) { historico.clear() }

    fun cancel() {
        cancelado.set(true)
        atual?.text = "Cancelando..."
        runCatching { YoutubeDL.getInstance().destroyProcessById(atual?.id ?: return) }
    }

    fun pending(): Int = synchronized(fila) { fila.size }

    /** App aberto pela pessoa: tudo o que estava esperando tenta de novo agora, a começar pelo servidor. */
    fun retryAll() {
        synchronized(fila) {
            val parados = fila.filter { it !== atual && it.nextAt > 0L }
            parados.forEach {
                it.nextAt = 0L
                if (it.attempts >= RequestPolicy.MAX_LOCAL_ATTEMPTS) it.local = false
            }
            gravar(parados)
        }
        startQueue()
    }

    @Volatile private var avisadoEm = 0L

    /** Mostra na notificação o que está baixando e quantos faltam. */
    private fun avisar(item: Item) {
        val agora = System.currentTimeMillis()
        if (!SyncService.running || agora - avisadoEm < 1_500L) return
        avisadoEm = agora
        val depois = pending() - 1
        val resto = if (depois > 0) " (mais $depois na fila)" else ""
        SyncNotifications.updateProgress(context, "Baixando$resto: ${item.title}", item.progress.toLong(), 100)
    }

    /** Garante a fila andando. Devolve o trabalho em curso, ou `null` se não há nada a fazer. */
    fun startQueue(): Job? = synchronized(trava) {
        trabalho?.takeIf { it.isActive }?.let { return it }
        if (synchronized(fila) { fila.isEmpty() }) return null
        SyncEngine.downloading = true
        SyncService.tryStart(context)
        scope.launch {
            var proxima: Long? = null
            try {
                proxima = andar()
            } catch (e: Exception) {
                Log.e(TAG, "falha na fila de downloads", e)
                proxima = System.currentTimeMillis() + 60_000L
            } finally {
                atual = null
                synchronized(trava) { trabalho = null }
                SyncEngine.downloading = false
                if (!SyncEngine.isBusy()) SyncService.requestStop()
                val quando = proxima
                if (quando != null) SyncScheduler.scheduleRetry(context, quando)
                else if (synchronized(fila) { fila.isNotEmpty() }) startQueue()
            }
        }.also { trabalho = it }
    }

    /** Anda a fila até esvaziar. Devolve quando tentar de novo, ou `null` se terminou. */
    private suspend fun andar(): Long? {
        val inicio = System.currentTimeMillis()
        while (true) {
            val itens = synchronized(fila) { fila.toList() }
            if (itens.isEmpty()) return null
            val doServidor = itens.filter { !it.local && RequestPolicy.serverCan(it.url) }
            val noCelular = itens.filterNot { it in doServidor }.toMutableList()
            if (doServidor.isNotEmpty()) {
                val conexao = SyncEngine.connect()
                if (conexao == null) {
                    val agora = System.currentTimeMillis()
                    if (semServidorDesde == 0L) semServidorDesde = agora
                    noCelular += doServidor.filter { RequestPolicy.phoneTakesOver(it.jobId, agora - semServidorDesde) }
                } else {
                    semServidorDesde = 0L
                    doServidor.forEach { noServidor(it, conexao.first, conexao.second) }
                    noCelular += doServidor.filter { it.local }
                }
            }
            val agora = System.currentTimeMillis()
            val proximo = noCelular.filter { naFila(it) && it.nextAt <= agora }.minByOrNull { itens.indexOf(it) }
            if (proximo != null) {
                atual = proximo
                baixar(proximo)
                atual = null
                continue
            }
            val restantes = synchronized(fila) { fila.toList() }
            if (restantes.isEmpty()) return null
            if (restantes.none { it.jobId != null && !it.local }) {
                // Só há itens em espera: libera o processo e volta na hora marcada.
                return restantes.minOf { it.nextAt }.coerceAtLeast(agora + 5_000L)
            }
            delay(if (agora - inicio < 120_000L) 3_000L else 10_000L)
        }
    }

    private suspend fun noServidor(item: Item, endpoint: Endpoint, token: String) {
        if (!naFila(item)) return
        val job = item.jobId
        val passo = if (job == null) {
            val r = SyncEngine.api.requestDownload(endpoint, token, item.url, item.mode == "audio")
            log(item.id, "[servidor] $r")
            RequestPolicy.afterSubmit(r)
        } else {
            val r = SyncEngine.api.downloadStatus(endpoint, token, job)
            if (r is RemoteStatus.Missing) item.lostJobs++
            if (r is RemoteStatus.Failed) log(item.id, "[servidor] ${r.message}")
            if (r is RemoteStatus.Running) item.text = if (r.waiting) "Na fila do servidor" else "Servidor baixando"
            RequestPolicy.afterStatus(job, r, item.lostJobs)
        }
        when (passo) {
            is RequestPolicy.Step.Server -> if (passo.jobId != job) {
                item.jobId = passo.jobId
                item.text = "Na fila do servidor"
                gravar(listOf(item))
            }
            RequestPolicy.Step.Phone -> {
                item.jobId = null
                item.local = true
                item.text = "O servidor não conseguiu; o celular vai baixar"
                gravar(listOf(item))
            }
            is RequestPolicy.Step.Finished -> {
                if (passo.title.isNotBlank()) item.title = passo.title
                item.status = "done"
                item.progress = 100.0
                item.text = "Salvo no servidor"
                log(item.id, "[ok] salvo no servidor")
                concluir(item)
            }
        }
    }

    private fun concluir(item: Item) {
        tirar(item)
        synchronized(historico) {
            historico.add(0, item)
            while (historico.size > 30) logs.remove(historico.removeAt(historico.size - 1).id)
        }
    }

    private fun temInternet(): Boolean = context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    // ------------------------------------------------------------------ download
    private suspend fun baixar(item: Item) {
        cancelado.set(false)
        val linkOriginal = item.url
        item.status = "starting"
        item.text = "Obtendo informações..."
        log(item.id, "[inicio] ${item.url}")

        runCatching {
            val media = item.media
            if (media != null) {
                item.status = "downloading"
                val dir = if (media.ext == "mp4") File(App.videoDownloadDir)
                    else File(File(App.videoDownloadDir).parentFile, "fotos")
                val saved = InstagramProfile.save(media, context.cacheDir, dir) { cancelado.get() }
                android.media.MediaScannerConnection.scanFile(context, arrayOf(saved.path), null, null)
                if (media.ext == "mp4") {
                    com.abobi.video.downloader.sync.SyncEngine.onDownloadFinished(
                        listOf(saved.path), audio = false, privateMode = false,
                    )
                }
                item.file = saved.path
                item.progress = 100.0
                item.status = "done"
                item.text = "Concluído"
                return@runCatching
            }
            if (YoutubeDL.getInstance().version(context).isNullOrBlank()) {
                item.text = "Atualizando yt-dlp..."
                log(item.id, "[yt-dlp] atualizando runtime antes do download")
                val update = updateYtDlp()
                if (!update.optBoolean("ok")) {
                    throw IllegalStateException(
                        update.optString("error", "não foi possível atualizar o yt-dlp")
                    )
                }
                log(item.id, "[yt-dlp] runtime atualizado: ${update.optString("version", "?")}")
            }

            var trilhaSpotify: SpotifyResolver.Track? = null
            if (SpotifyResolver.isSpotifyUrl(item.url)) {
                item.text = "Procurando no YouTube..."
                val faixa = SpotifyResolver.fetchTracks(item.url).firstOrNull()
                    ?: throw IllegalStateException("link do Spotify sem faixa")
                val alvo = SpotifyResolver.findOnYouTube(faixa)
                    ?: throw IllegalStateException("não achei essa faixa no YouTube")
                item.album?.let { trilhaSpotify = faixa.copy(album = it) }
                trilhaSpotify = trilhaSpotify ?: faixa
                SpotifyResolver.rememberTrack(alvo, trilhaSpotify!!)
                item.url = alvo
                item.mode = "audio"
                item.title = faixa.displayName
                log(item.id, "[spotify] ${faixa.displayName} -> $alvo")
            }
            val key = if (item.mode == "audio") {
                mp3Key(item.url)
            } else null
            val existing = key?.let(library::existing)
            if (item.playlistTitle != null && existing != null) {
                item.file = existing.path
                item.progress = 100.0
                item.status = "skipped"
                item.text = "Já baixada • pulada"
                log(item.id, item.text)
                return@runCatching
            }
            App.awaitInitialization()
            val spotifyTrack = if (SpotifyResolver.isSpotifyUrl(item.url)) {
                item.text = "Procurando no YouTube..."
                tracks[item.url] ?: SpotifyResolver.fetchTracks(item.url).singleOrNull()
                    ?: error("Link do Spotify sem faixa.")
            } else null
            val candidates = spotifyTrack?.let(SpotifyResolver::findCandidates) ?: listOf(item.url)
            check(candidates.isNotEmpty()) { "Não encontrei uma gravação correspondente no YouTube." }
            val preferences = preferencias(item).copy(
                queueItem = true,
                singleItem = item.playlistTitle == null,
                previousMp3 = existing?.path,
                spotify = spotifyTrack,
                embedMetadata = true,
            )

            item.text = "Obtendo informações..."
            var downloaded: List<String>? = null
            var failure: Exception? = null
            for (url in candidates) {
                if (cancelado.get()) break
                try {
                    if (spotifyTrack != null) log(item.id, "[Spotify] ${spotifyTrack.displayName} → $url")
                    val info = DownloadUtil.fetchVideoInfoFromUrl(url, preferences = preferences, processId = item.id).getOrThrow()
                    if (cancelado.get()) break
                    item.title = spotifyTrack?.displayName ?: info.title
                    item.uploader = info.uploader.orEmpty()
                    item.thumbnail = info.thumbnail
                    item.duration = tempo((info.duration ?: 0.0).toInt())
                    item.status = "downloading"
                    item.progress = 0.0
                    downloaded = DownloadUtil.downloadVideo(
                        videoInfo = info,
                        taskId = item.id,
                        downloadPreferences = preferences,
                    ) { progress, _, line ->
                        item.progress = progress.toDouble().coerceIn(0.0, 100.0)
                        item.text = line.take(120)
                        avisar(item)
                        if (line.isNotBlank()) log(item.id, line.take(200))
                        if (progress >= 100f) item.status = "processing"
                    }.getOrThrow()
                    break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e
                    log(item.id, downloadError(e))
                }
            }
            val paths = downloaded ?: throw (failure ?: IllegalStateException("Download cancelado"))

            item.file = paths.firstOrNull()
            if (key != null) paths.firstOrNull { it.endsWith(".mp3", true) }?.let {
                library.record(key, File(it))
            }
            item.status = "done"
            item.progress = 100.0
            item.text = "Concluido"
            log(item.id, "[ok] ${item.file}")
        }.onFailure { erro ->
            if (cancelado.get()) {
                item.status = "cancelled"
                item.text = "Cancelado"
            } else {
                val motivo = downloadError(erro)
                val semInternet = !temInternet()
                if (!semInternet) item.attempts++
                // Falha nunca tira o pedido da fila: só a pessoa remove.
                val guardado = !semInternet && item.attempts >= RequestPolicy.MAX_LOCAL_ATTEMPTS
                item.url = linkOriginal // Spotify: procura de novo, com as tags
                item.status = "queued"
                item.progress = 0.0
                item.nextAt = System.currentTimeMillis() + if (semInternet) 60_000L else RequestPolicy.retryDelayMs(item.attempts)
                item.text = when {
                    semInternet -> "Sem internet; volta sozinho"
                    guardado -> "Guardado para tentar mais tarde: $motivo"
                    else -> "Nova tentativa em instantes: $motivo"
                }
                log(item.id, "[erro] $motivo")
                gravar(listOf(item))
                if (guardado && item.attempts == RequestPolicy.MAX_LOCAL_ATTEMPTS) {
                    SyncNotifications.alert(context, "Ainda não consegui baixar", "${item.title}: $motivo. Ficou guardado na fila.")
                }
                return
            }
            log(item.id, "[erro] ${item.text}")
        }
        concluir(item)
    }

    private fun downloadError(error: Throwable): String {
        val lines = error.message.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        return (lines.lastOrNull { it.startsWith("ERROR:", true) }
            ?: lines.lastOrNull { !it.startsWith("WARNING:", true) }
            ?: lines.lastOrNull()
            ?: "Falha no download.").take(300)
    }

    private fun preferencias(item: Item): DownloadUtil.DownloadPreferences =
        DownloadUtil.DownloadPreferences(
            extractAudio = item.mode == "audio",
            downloadPlaylist = false,
            sponsorBlock = true,
            sponsorBlockCategory = "sponsor,selfpromo,intro",
            aria2c = false,
            cookies = CookieHelper.cookiesFileAvailable(),
            rateLimit = false, maxDownloadRate = "", formatSorting = false, formatIdString = "",
        )

    /** Baixa a versao mais nova do yt-dlp: o YouTube muda o player e a versao velha para de achar formato. */
    fun updateYtDlp(): JSONObject = runBlocking {
        runCatching {
            App.awaitInitialization()
            val status = com.abobi.video.downloader.util.UpdateUtil.updateYtDlp()
            val ok = status == YoutubeDL.UpdateStatus.DONE ||
                status == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE
            JSONObject()
                .put("ok", ok)
                .put("status", status?.name ?: "?")
                .put("version", YoutubeDL.getInstance().version(context) ?: "?")
                .apply {
                    if (!ok) put("error", "yt-dlp não foi atualizado (status=${status?.name ?: "?"})")
                }
        }.getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "falhou") }
    }

    // ------------------------------------------------------------------ conta
    fun loginStatus(): JSONObject {
        val sites = CookieHelper.sessionSites()
        return JSONObject()
            .put("logged", sites.isNotEmpty())
            .put("sites", JSONArray(sites))
            .put("hasFile", CookieHelper.cookiesFileAvailable())
            .put("reason", if (sites.isEmpty()) "nenhuma conta conectada" else "")
    }

    fun saveLoginFromWebView(): JSONObject {
        val salvo = CookieHelper.refreshAllCookiesFiles()
        return loginStatus()
            .put("saved", salvo.getOrNull()?.cookieCount ?: 0)
            .apply { salvo.exceptionOrNull()?.let { put("error", it.message) } }
    }

    fun logout(): JSONObject {
        runCatching { context.getCookiesFile().delete() }
        runCatching { CookieHelper.getCookiesDirectory().deleteRecursively() }
        CookieManager.getInstance().run { removeAllCookies(null); flush() }
        return JSONObject().put("ok", true)
    }

    // ------------------------------------------------------------------ util
    private fun tempo(segundos: Int): String {
        if (segundos <= 0) return ""
        val h = segundos / 3600
        val m = (segundos % 3600) / 60
        val s = segundos % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }
}
