package com.abobi.video.downloader.webui

import android.content.Context
import android.webkit.CookieManager
import android.util.Log
import com.abobi.video.downloader.App
import com.abobi.video.downloader.util.CookieHelper
import com.abobi.video.downloader.util.DownloadUtil
import com.abobi.video.downloader.util.FileUtil
import com.abobi.video.downloader.util.FileUtil.getCookiesFile
import com.abobi.video.downloader.util.PlaylistResult
import com.abobi.video.downloader.util.SpotifyResolver
import com.abobi.video.downloader.util.VideoInfo
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mesma logica do server.py do prototipo, agora em Kotlin e usando o yt-dlp embarcado.
 * Fila sequencial, duplicados por nome e tamanho exato, teto de 1080p 30fps e Spotify.
 */
class DownloadEngine(private val context: Context) {

    companion object {
        private const val TAG = "DownloadEngine"
        private const val PREFS = "webui_settings"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val fila = mutableListOf<Item>()
    private val historico = mutableListOf<Item>()
    private val logs = ConcurrentHashMap<String, MutableList<String>>()
    private var atual: Item? = null
    private val cancelado = AtomicBoolean(false)
    private val rodando = AtomicBoolean(false)

    data class Item(
        val id: String = UUID.randomUUID().toString().take(10),
        var url: String,
        var title: String = "",
        var uploader: String = "",
        var duration: String = "",
        var thumbnail: String? = null,
        var size: String = "",
        var mode: String = "video",
        var formatId: String? = null,
        var playlistTitle: String? = null,
        var album: String? = null,
        var status: String = "queued",
        var progress: Double = 0.0,
        var text: String = "",
        var file: String? = null,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("id", id).put("url", url).put("title", title)
            .put("uploader", uploader).put("duration", duration)
            .put("thumbnail", thumbnail ?: JSONObject.NULL)
            .put("size", size).put("mode", mode).put("status", status)
            .put("progress", progress).put("text", text)
            .put("file", file ?: JSONObject.NULL)
    }

    // ------------------------------------------------------------------ ajustes
    private val padroes = mapOf(
        "mode" to "video", "videoRes" to "1080", "videoFmt" to "mp4",
        "audioFmt" to "mp3", "audioBitrate" to "320",
        "embedThumb" to "true", "embedMetadata" to "true", "embedSubs" to "false",
        "sponsorblock" to "false", "preferCompat" to "true", "maxFps30" to "true",
        "skipDuplicates" to "true", "subfolderByPlaylist" to "false",
        "useCookies" to "true", "speedLimit" to "0", "cookiesFromBrowser" to "",
    )

    private fun get(chave: String): String = prefs.getString(chave, padroes[chave]) ?: ""
    private fun bool(chave: String): Boolean = get(chave) == "true"

    private fun settingsJson(): JSONObject {
        val o = JSONObject()
        padroes.keys.forEach { k ->
            val v = get(k)
            when {
                v == "true" || v == "false" -> o.put(k, v == "true")
                k == "speedLimit" -> o.put(k, v.toIntOrNull() ?: 0)
                else -> o.put(k, v)
            }
        }
        o.put("dirAudio", App.audioDownloadDir)
        o.put("dirVideo", App.videoDownloadDir)
        return o
    }

    fun updateSettings(dados: JSONObject): JSONObject {
        val editor = prefs.edit()
        dados.keys().forEach { k ->
            if (padroes.containsKey(k)) {
                var v = dados.get(k).toString()
                if (k == "videoRes") v = minOf(v.toIntOrNull() ?: 1080, 1080).toString()
                editor.putString(k, v)
            }
        }
        editor.apply()
        return JSONObject().put("settings", settingsJson())
    }

    // ------------------------------------------------------------------ estado
    fun stateJson(): JSONObject {
        val filaArray = JSONArray()
        synchronized(fila) { fila.forEach { filaArray.put(it.json()) } }
        val histArray = JSONArray()
        synchronized(historico) { historico.forEach { histArray.put(it.json()) } }
        return JSONObject()
            .put("settings", settingsJson())
            .put("queue", filaArray)
            .put("current", atual?.json() ?: JSONObject.NULL)
            .put("history", histArray)
            .put("running", rodando.get())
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
    fun info(url: String): JSONObject {
        if (url.isBlank()) return JSONObject().put("error", "link vazio")

        if (SpotifyResolver.isSpotifyUrl(url)) return infoSpotify(url)

        val temLista = url.contains("list=")
        return runCatching {
            val videoInfo = DownloadUtil.fetchVideoInfoFromUrl(url = url).getOrThrow()
            val out = JSONObject()
                .put("kind", "video")
                .put("video", videoJson(videoInfo))
                .put("formats", formatosJson(videoInfo))
            if (temLista || url.contains("/playlist")) {
                runCatching {
                    val playlist = DownloadUtil.getPlaylistOrVideoInfo(url).getOrThrow()
                    if (playlist is PlaylistResult && !playlist.entries.isNullOrEmpty()) {
                        val entradas = JSONArray()
                        playlist.entries!!.filterNotNull().forEach { e ->
                            entradas.put(
                                JSONObject()
                                    .put("id", e.id ?: "")
                                    .put("url", e.url ?: "https://www.youtube.com/watch?v=${e.id}")
                                    .put("title", e.title ?: "(sem titulo)")
                                    .put("uploader", e.uploader ?: e.channel ?: "")
                                    .put("duration", tempo((e.duration ?: 0.0).toInt()))
                                    .put("thumbnail", e.thumbnails?.lastOrNull()?.url ?: JSONObject.NULL)
                                    .put("size", "")
                            )
                        }
                        out.put("kind", "both").put(
                            "playlist",
                            JSONObject()
                                .put("title", playlist.title ?: "Playlist")
                                .put("count", entradas.length())
                                .put("entries", entradas)
                        )
                    }
                }.onFailure { out.put("playlistError", it.message ?: "playlist indisponivel") }
            }
            out
        }.getOrElse { JSONObject().put("error", it.message ?: "nao consegui ler o link") }
    }

    private fun infoSpotify(url: String): JSONObject = runCatching {
        val faixas = SpotifyResolver.fetchTracks(url)
        if (faixas.isEmpty()) return JSONObject().put("error", "esse link do Spotify nao trouxe faixas")
        if (faixas.size == 1) {
            val t = faixas.first()
            JSONObject()
                .put("kind", "video").put("source", "spotify")
                .put(
                    "video", JSONObject()
                        .put("id", t.spotifyId).put("url", url)
                        .put("title", t.displayName).put("uploader", t.artist)
                        .put("duration", tempo(t.durationSeconds))
                        .put("thumbnail", JSONObject.NULL).put("size", "")
                )
                .put("formats", JSONObject().put("video", JSONArray()).put("audio", JSONArray()))
        } else {
            val entradas = JSONArray()
            faixas.forEach { t ->
                entradas.put(
                    JSONObject()
                        .put("id", t.spotifyId)
                        .put("url", "https://open.spotify.com/track/${t.spotifyId}")
                        .put("title", t.displayName).put("uploader", t.artist)
                        .put("duration", tempo(t.durationSeconds))
                        .put("thumbnail", JSONObject.NULL).put("size", "")
                        .put("album", t.album)
                )
            }
            JSONObject()
                .put("kind", "both").put("source", "spotify")
                .put(
                    "video", JSONObject().put("title", faixas.first().album)
                        .put("uploader", "Spotify").put("duration", "")
                        .put("thumbnail", JSONObject.NULL).put("url", url).put("size", "")
                )
                .put("formats", JSONObject().put("video", JSONArray()).put("audio", JSONArray()))
                .put(
                    "playlist", JSONObject()
                        .put("title", faixas.first().album)
                        .put("count", entradas.length()).put("entries", entradas)
                )
        }
    }.getOrElse { JSONObject().put("error", "Spotify: ${it.message}") }

    private fun videoJson(v: VideoInfo): JSONObject = JSONObject()
        .put("id", v.id).put("url", v.webpageUrl ?: v.originalUrl ?: "")
        .put("title", v.title).put("uploader", v.uploader ?: v.uploaderId ?: "")
        .put("duration", tempo((v.duration ?: 0.0).toInt()))
        .put("thumbnail", v.thumbnail ?: JSONObject.NULL)
        .put("size", "").put("views", JSONObject.NULL)

    private fun formatosJson(v: VideoInfo): JSONObject {
        val video = JSONArray()
        val audio = JSONArray()
        v.formats?.forEach { f ->
            val linha = JSONObject()
                .put("id", f.formatId ?: "")
                .put("ext", f.ext ?: "")
                .put("size", "")
            if (f.vcodec != null && f.vcodec != "none") {
                val altura = (f.height ?: 0.0).toInt()
                if (altura in 1..1080) {
                    video.put(
                        linha.put("res", "${altura}p" + if ((f.fps ?: 0.0) > 31) "60" else "")
                            .put("codec", f.vcodec ?: "")
                    )
                }
            } else if (f.acodec != null && f.acodec != "none") {
                audio.put(linha.put("res", "${f.ext} ${f.formatNote ?: ""}").put("codec", f.acodec ?: ""))
            }
        }
        return JSONObject().put("video", video).put("audio", audio)
    }

    // ------------------------------------------------------------------ fila
    fun enqueue(entradas: JSONArray, modo: String?, tituloPlaylist: String?, formatId: String?): Int {
        var quantos = 0
        synchronized(fila) {
            for (i in 0 until entradas.length()) {
                val e = entradas.optJSONObject(i) ?: continue
                val url = e.optString("url")
                if (url.isBlank()) continue
                fila.add(
                    Item(
                        url = url,
                        title = e.optString("title").ifBlank { url },
                        uploader = e.optString("uploader"),
                        duration = e.optString("duration"),
                        thumbnail = e.optString("thumbnail").ifBlank { null },
                        mode = modo ?: get("mode"),
                        formatId = formatId,
                        playlistTitle = tituloPlaylist,
                        album = e.optString("album").ifBlank { null },
                    )
                )
                quantos++
            }
        }
        startQueue()
        return quantos
    }

    fun removeFromQueue(id: String) = synchronized(fila) { fila.removeAll { it.id == id } }

    fun moveUp(id: String) = synchronized(fila) {
        val i = fila.indexOfFirst { it.id == id }
        if (i > 0) {
            val item = fila.removeAt(i)
            fila.add(i - 1, item)
        }
    }

    fun clearQueue() = synchronized(fila) { fila.clear() }

    fun clearHistory() = synchronized(historico) { historico.clear() }

    fun cancel() {
        cancelado.set(true)
        runCatching { YoutubeDL.getInstance().destroyProcessById(atual?.id ?: return) }
    }

    fun startQueue() {
        if (rodando.getAndSet(true)) return
        scope.launch {
            try {
                while (true) {
                    val proximo = synchronized(fila) { fila.removeFirstOrNull() } ?: break
                    mutex.withLock { atual = proximo }
                    baixar(proximo)
                }
            } finally {
                atual = null
                rodando.set(false)
            }
        }
    }

    // ------------------------------------------------------------------ download
    private suspend fun baixar(item: Item) {
        cancelado.set(false)
        item.status = "starting"
        item.text = "Obtendo informacoes..."
        log(item.id, "[inicio] ${item.url}")

        runCatching {
            var trilhaSpotify: SpotifyResolver.Track? = null
            if (SpotifyResolver.isSpotifyUrl(item.url)) {
                item.text = "Procurando no YouTube..."
                val faixa = SpotifyResolver.fetchTracks(item.url).firstOrNull()
                    ?: throw IllegalStateException("link do Spotify sem faixa")
                val alvo = SpotifyResolver.findOnYouTube(faixa)
                    ?: throw IllegalStateException("nao achei essa faixa no YouTube")
                item.album?.let { trilhaSpotify = faixa.copy(album = it) }
                trilhaSpotify = trilhaSpotify ?: faixa
                SpotifyResolver.rememberTrack(alvo, trilhaSpotify!!)
                item.url = alvo
                item.mode = "audio"
                item.title = faixa.displayName
                log(item.id, "[spotify] ${faixa.displayName} -> $alvo")
            }

            val preferencias = preferencias(item)
            val info = DownloadUtil.fetchVideoInfoFromUrl(
                url = item.url, preferences = preferencias
            ).getOrThrow()
            item.title = if (trilhaSpotify != null) item.title else info.title
            item.uploader = info.uploader ?: ""
            item.thumbnail = info.thumbnail
            item.duration = tempo((info.duration ?: 0.0).toInt())
            item.status = "downloading"

            val paths = DownloadUtil.downloadVideo(
                videoInfo = info,
                taskId = item.id,
                downloadPreferences = preferencias,
            ) { progresso, _, linha ->
                item.progress = progresso.toDouble().coerceIn(0.0, 100.0)
                item.text = linha.take(120)
                if (linha.isNotBlank()) log(item.id, linha.take(200))
                if (progresso >= 100f) item.status = "processing"
            }.getOrThrow()

            item.file = paths.firstOrNull()
            item.status = "done"
            item.progress = 100.0
            item.text = "Concluido"
            log(item.id, "[ok] ${item.file}")
        }.onFailure { erro ->
            val foiCancelado = cancelado.get()
            item.status = if (foiCancelado) "cancelled" else "error"
            item.text = if (foiCancelado) "Cancelado" else (erro.message ?: "falhou").take(300)
            log(item.id, "[erro] ${item.text}")
        }

        synchronized(historico) {
            historico.add(0, item)
            while (historico.size > 30) historico.removeAt(historico.size - 1)
        }
        mutex.withLock { atual = null }
    }

    private fun preferencias(item: Item): DownloadUtil.DownloadPreferences =
        DownloadUtil.DownloadPreferences(
            extractAudio = item.mode == "audio",
            downloadPlaylist = false,
            sponsorBlock = bool("sponsorblock"),
            cookies = bool("useCookies") && CookieHelper.cookiesFileAvailable(),
            maxDownloadRate = get("speedLimit").takeIf { it != "0" } ?: "",
        )

    /** Baixa a versao mais nova do yt-dlp: o YouTube muda o player e a versao velha para de achar formato. */
    fun updateYtDlp(): JSONObject = runBlocking {
        runCatching {
            val status = com.abobi.video.downloader.util.UpdateUtil.updateYtDlp()
            JSONObject()
                .put("ok", true)
                .put("status", status?.name ?: "?")
                .put("version", YoutubeDL.getInstance().version(context) ?: "?")
        }.getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "falhou") }
    }

    // ------------------------------------------------------------------ conta
    fun loginStatus(): JSONObject {
        val sites = CookieHelper.sessionSites()
        return JSONObject()
            .put("logged", "Google/YouTube" in sites)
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

    /** cookies.txt (Netscape) colado pelo usuario. */
    fun importCookies(texto: String): JSONObject {
        if (!texto.contains("\t")) return loginStatus().put("error", "formato invalido (esperado Netscape cookies.txt)")
        FileUtil.writeContentToFile(texto, context.getCookiesFile())
        return loginStatus().put("logged", true).put("imported", true)
    }

    fun logout(): JSONObject {
        runCatching { context.getCookiesFile().delete() }
        runCatching { CookieHelper.getCookiesDirectory().deleteRecursively() }
        CookieManager.getInstance().run { removeAllCookies(null); flush() }
        return JSONObject().put("ok", true)
    }

    fun myPlaylists(): JSONObject = JSONObject()
        .put("error", "no Android use o link da playlist direto no campo de link")

    // ------------------------------------------------------------------ util
    private fun tempo(segundos: Int): String {
        if (segundos <= 0) return ""
        val h = segundos / 3600
        val m = (segundos % 3600) / 60
        val s = segundos % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }
}
