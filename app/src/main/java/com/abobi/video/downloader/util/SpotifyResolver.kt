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
    fun findOnYouTube(track: Track): String? = candidates(track).firstOrNull()

    fun findCandidates(track: Track): List<String> = candidates(track)

    internal fun candidates(track: Track, search: (String) -> List<Candidate> = ::searchYouTube): List<String> {
        val artist = track.artist.substringBefore(",").trim()
        val query = "$artist ${track.name}".trim()
        val musicQuery = java.net.URLEncoder.encode(query, "UTF-8")
        val requests = listOf(
            "ytsearch8:$query official audio",
            "https://music.youtube.com/search?q=$musicQuery#songs",
            "ytsearch8:$query",
            "ytsearch8:${track.name} $artist ${track.album.takeUnless { it == track.name }.orEmpty()}".trimEnd(),
        ).distinct()
        val ranked = mutableMapOf<String, Int>()
        for (request in requests) {
            for (candidate in runCatching { search(request) }.getOrDefault(emptyList())) {
                val score = score(candidate, track) ?: continue
                ranked.merge(candidate.url, score, ::maxOf)
            }
            if (ranked.size >= 3 && (ranked.values.maxOrNull() ?: 0) >= 110) break
        }
        return ranked.entries.sortedByDescending { it.value }.take(4).map { it.key }
    }

    internal data class Candidate(val url: String, val title: String, val channel: String, val duration: Int)

    private fun searchYouTube(query: String): List<Candidate> {
        val request = YoutubeDLRequest(query).apply {
            addOption("--flat-playlist")
            addOption("--dump-single-json")
            addOption("--playlist-end", "8")
            addOption("--socket-timeout", "10")
            addOption("--retries", "1")
            addOption("--no-warnings")
            addOption("--ignore-config")
            if (CookieHelper.cookiesFileAvailable()) {
                addOption("--cookies", context.getCookiesFile().absolutePath)
            }
        }
        val entries = JSONObject(YoutubeDL.getInstance().execute(request).out)
            .optJSONArray("entries") ?: return emptyList()
        return (0 until entries.length()).mapNotNull { i ->
            val entry = entries.optJSONObject(i) ?: return@mapNotNull null
            val id = entry.optString("id")
            if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) return@mapNotNull null
            Candidate(
                YoutubeUrlHelper.toWatchUrl(id), entry.optString("title"),
                entry.optString("uploader").ifBlank { entry.optString("channel") },
                entry.optDouble("duration", 0.0).toInt(),
            )
        }
    }

    private fun normalized(text: String) =
        java.text.Normalizer.normalize(text.lowercase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    internal fun score(candidate: Candidate, track: Track): Int? {
        val rawName = normalized(track.name)
        val name = normalized(track.name.replace(Regex("""\s*\((?:feat\.?|ft\.?).*?\)""", RegexOption.IGNORE_CASE), ""))
        val artist = normalized(track.artist.substringBefore(","))
        val title = normalized(candidate.title)
        val channel = normalized(candidate.channel)
        fun contains(text: String, value: String) = value.isNotBlank() && " $value " in " $text "
        if (!contains(title, name)) return null
        val artistMatch = contains(title, artist) || contains(channel, artist)
        val delta = if (track.durationSeconds > 0 && candidate.duration > 0)
            kotlin.math.abs(track.durationSeconds - candidate.duration) else null
        if (delta != null && delta > 25) return null
        if (!artistMatch && (delta == null || delta > 5)) return null
        val variants = listOf("cover", "karaoke", "reaction", "instrumental", "slowed", "sped up",
            "remix", "ao vivo", "live", "acoustic", "acustico")
        if (variants.any { contains(title, it) && !contains(rawName, it) }) return null
        return 55 + (if (artistMatch) 30 else 0) +
            (if (contains(channel, artist) && channel.endsWith(" topic")) 24 else 0) +
            (if (contains(title, "official audio")) 12 else 0) +
            (delta?.let { 30 - it } ?: 0)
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
