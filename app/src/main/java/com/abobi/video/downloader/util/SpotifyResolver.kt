package com.abobi.video.downloader.util

import android.util.Log
import com.abobi.video.downloader.App.Companion.context
import com.abobi.video.downloader.util.FileUtil.getCookiesFile
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Suporte a links do Spotify.
 *
 * O audio do Spotify e protegido por DRM e nao pode ser baixado de la. O caminho usado aqui
 * e o mesmo do spotDL: ler os metadados oficiais da pagina publica de embed (nome, artistas,
 * album, ano e capa), achar no YouTube a faixa equivalente comparando duracao e titulo, e
 * baixar esse audio gravando as tags do Spotify.
 */
object SpotifyResolver {

    private const val TAG = "SpotifyResolver"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36"
    private val LINK = Regex("""open\.spotify\.com/(?:intl-[a-z-]+/)?(track|album|playlist|collection)/([A-Za-z0-9]+)""")
    private val SHORT_LINK = Regex("""(?:spotify\.link|spoti\.fi)/([A-Za-z0-9]+)""")
    private val NEXT_DATA =
        Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

    /** Faixas ja resolvidas, indexadas pela URL do YouTube escolhida. */
    private val resolvedTracks = ConcurrentHashMap<String, Track>()

    data class Track(
        val spotifyId: String,
        val name: String,
        val artist: String,
        val album: String,
        val year: String,
        val durationSeconds: Int,
    ) {
        val displayName: String get() = if (artist.isNotBlank()) "$artist - $name" else name
    }

    fun isSpotifyUrl(url: String): Boolean = LINK.containsMatchIn(url) || SHORT_LINK.containsMatchIn(url)

    private fun expandShortLink(url: String): String {
        if (!SHORT_LINK.containsMatchIn(url)) return url
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            location ?: url
        } catch (e: Exception) {
            url
        }
    }

    fun parse(url: String): Pair<String, String>? {
        val expanded = expandShortLink(url)
        return LINK.find(expanded)?.let { it.groupValues[1] to it.groupValues[2] }
    }

    /** Faixa ja resolvida para essa URL do YouTube, se houver. */
    fun trackFor(url: String?): Track? {
        if (url.isNullOrBlank()) return null
        return resolvedTracks[url] ?: resolvedTracks.entries.firstOrNull { url.contains(it.key) }?.value
    }

    fun rememberTrack(youtubeUrl: String, track: Track) {
        resolvedTracks[youtubeUrl] = track
    }

    /**
     * Le as faixas de um link do Spotify (faixa, album ou playlist publica).
     */
    fun fetchTracks(url: String): List<Track> {
        val (kind, id) = parse(url) ?: return emptyList()
        val html = httpGet("https://open.spotify.com/embed/$kind/$id")
        val raw = NEXT_DATA.find(html)?.groupValues?.get(1)
            ?: throw IllegalStateException("Spotify mudou a pagina de embed")
        val entity = JSONObject(raw)
            .getJSONObject("props").getJSONObject("pageProps")
            .getJSONObject("state").getJSONObject("data").getJSONObject("entity")

        val anoDoAlbum = entity.optJSONObject("releaseDate")?.optString("isoString").orEmpty().take(4)
        val nomeDoAlbum = if (kind == "album") entity.optString("name") else ""

        if (kind == "track") {
            return listOf(toTrack(entity, nomeDoAlbum, anoDoAlbum))
        }
        val lista = entity.optJSONArray("trackList") ?: return emptyList()
        return (0 until lista.length()).mapNotNull { i ->
            lista.optJSONObject(i)?.let { toTrack(it, nomeDoAlbum, anoDoAlbum) }
        }
    }

    private fun toTrack(obj: JSONObject, albumFallback: String, anoFallback: String): Track {
        val artistas = obj.optJSONArray("artists")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name") }
        }?.filter { it.isNotBlank() } ?: emptyList()
        // itens de album e playlist trazem o artista em "subtitle"
        val artista = if (artistas.isNotEmpty()) artistas.joinToString(", ")
        else obj.optString("subtitle").orEmpty()
        val ano = obj.optJSONObject("releaseDate")?.optString("isoString").orEmpty().take(4)
            .ifBlank { anoFallback }
        val nome = obj.optString("name").ifBlank { obj.optString("title") }
        return Track(
            spotifyId = obj.optString("id").ifBlank { obj.optString("uri").substringAfterLast(':') },
            name = nome,
            artist = artista,
            album = albumFallback.ifBlank { nome },
            year = ano,
            durationSeconds = (obj.optLong("duration") / 1000L).toInt(),
        )
    }

    /**
     * Procura no YouTube a faixa equivalente, comparando duracao e titulo.
     * Retorna a URL do video escolhido.
     */
    fun findOnYouTube(track: Track): String? {
        val consultas = listOfNotNull(
            "${track.artist} ${track.name}".trim().ifBlank { null },
            "${track.artist} ${track.name} audio".trim().ifBlank { null },
            track.name.ifBlank { null },
        )
        var melhor: Pair<String, Double>? = null
        for (consulta in consultas) {
            val candidatos = runCatching { buscar(consulta) }.getOrElse {
                Log.w(TAG, "busca falhou: ${it.message}")
                emptyList()
            }
            for (c in candidatos) {
                val nota = pontuar(c, track) ?: continue
                if (melhor == null || nota > melhor!!.second) melhor = c.url to nota
            }
            if ((melhor?.second ?: 0.0) >= 130.0) break
        }
        return melhor?.first
    }

    private data class Candidato(val url: String, val titulo: String, val canal: String, val duracao: Int)

    private fun buscar(consulta: String): List<Candidato> {
        val request = YoutubeDLRequest("ytsearch5:$consulta").apply {
            addOption("--flat-playlist")
            addOption("--dump-single-json")
            addOption("--no-warnings")
            addOption("--ignore-config")
            if (CookieHelper.cookiesFileAvailable()) {
                addOption("--cookies", context.getCookiesFile().absolutePath)
            }
        }
        val saida = YoutubeDL.getInstance().execute(request).out
        val entradas = JSONObject(saida).optJSONArray("entries") ?: return emptyList()
        return (0 until entradas.length()).mapNotNull { i ->
            val e = entradas.optJSONObject(i) ?: return@mapNotNull null
            val id = e.optString("id")
            if (id.isBlank()) return@mapNotNull null
            Candidato(
                url = e.optString("url").ifBlank { "https://www.youtube.com/watch?v=$id" },
                titulo = e.optString("title"),
                canal = e.optString("uploader").ifBlank { e.optString("channel") },
                duracao = e.optDouble("duration", 0.0).toInt(),
            )
        }
    }

    private fun pontuar(c: Candidato, track: Track): Double? {
        val alvo = track.durationSeconds
        if (alvo > 0 && c.duracao > 0 && kotlin.math.abs(c.duracao - alvo) > 25) return null
        var nota = 100.0
        if (alvo > 0 && c.duracao > 0) nota -= kotlin.math.abs(c.duracao - alvo) * 4.0
        val titulo = c.titulo.lowercase()
        if (c.canal.endsWith("- Topic")) nota += 30
        if (track.name.isNotBlank() && titulo.contains(track.name.lowercase().take(18))) nota += 20
        track.artist.split(",").forEach { a ->
            val nome = a.trim().lowercase()
            if (nome.length >= 3 && (titulo.contains(nome) || c.canal.lowercase().contains(nome))) nota += 10
        }
        listOf("cover", "reaction", "karaoke", "instrumental").forEach { ruim ->
            if (titulo.contains(ruim) && !track.name.lowercase().contains(ruim)) nota -= 25
        }
        return nota
    }

    /**
     * Resolve um link de faixa do Spotify para a URL do YouTube equivalente,
     * guardando os metadados para as tags do arquivo final.
     */
    fun resolveSingle(url: String): String? {
        val track = fetchTracks(url).firstOrNull() ?: return null
        val alvo = findOnYouTube(track) ?: return null
        rememberTrack(alvo, track)
        Log.d(TAG, "${track.displayName} -> $alvo")
        return alvo
    }

    /** Argumentos do ffmpeg para gravar as tags do Spotify no arquivo final. */
    fun metadataArgs(track: Track): String = buildString {
        append("Metadata:")
        append(" -metadata title=\"${sanitize(track.name)}\"")
        if (track.artist.isNotBlank()) append(" -metadata artist=\"${sanitize(track.artist)}\"")
        if (track.album.isNotBlank()) append(" -metadata album=\"${sanitize(track.album)}\"")
        if (track.year.isNotBlank()) append(" -metadata date=\"${track.year}\"")
    }

    private fun sanitize(value: String): String =
        value.replace("\"", "").replace("\n", " ").trim()

    private fun httpGet(endereco: String): String {
        val conn = (URL(endereco).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Spotify respondeu ${conn.responseCode}")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
