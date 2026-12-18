package com.abobi.video.downloader.webui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.abobi.video.downloader.util.SpotifyResolver.Track
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

/** Authorization Code + PKCE. Tokens live only for this app session. */
internal class SpotifyAccount(private val context: Context) {
    companion object {
        const val REDIRECT = "http://127.0.0.1:43821/callback"
        const val LIKED = "https://open.spotify.com/collection/tracks"
    }

    private val settings = context.getSharedPreferences("spotify", Context.MODE_PRIVATE)
    @Volatile private var token: String? = null
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var message = "Conecte sua conta para ler curtidas e playlists privadas."
    val connected get() = token != null
    fun status() = JSONObject().put("logged", connected).put("reason", message)
        .put("clientId", settings.getString("client", "")).put("redirect", REDIRECT)
        .put("waiting", listener != null)

    @Synchronized fun logout() {
        listener?.close()
        listener = null
        token = null
        message = "Sessão encerrada"
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(
        bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
    )
    private fun random() = encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
    private fun form(vararg values: Pair<String, String>) =
        values.joinToString("&") { (k,v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }

    @Synchronized fun login(client: String): JSONObject {
        require(client.matches(Regex("[a-fA-F0-9]{32}"))) { "Informe o Client ID do Spotify." }
        logout()
        val verifier = random()
        val state = random()
        val challenge = encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val query = form("client_id" to client, "response_type" to "code", "redirect_uri" to REDIRECT,
            "scope" to "user-library-read playlist-read-private playlist-read-collaborative",
            "code_challenge_method" to "S256", "code_challenge" to challenge, "state" to state)
        val server = ServerSocket(43821, 2, InetAddress.getByName("127.0.0.1"))
        listener = server
        settings.edit().putString("client", client).apply()
        message = "Conclua o login no navegador."
        thread(name = "spotify-oauth") {
            try {
                server.soTimeout = 180000
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = socket.getInputStream().bufferedReader()
                    val uri = Uri.parse(reader.readLine().substringAfter("GET ").substringBefore(" "))
                    while (!reader.readLine().isNullOrEmpty()) { // Consume request headers.
                    }
                    require(uri.path == "/callback" && uri.getQueryParameter("state") == state)
                    val code = uri.getQueryParameter("code") ?: error("Login cancelado")
                    val result = request("https://accounts.spotify.com/api/token", form(
                        "client_id" to client, "grant_type" to "authorization_code", "code" to code,
                        "redirect_uri" to REDIRECT, "code_verifier" to verifier
                    ))
                    synchronized(this) {
                        if (listener === server) token = result.getString("access_token")
                    }
                    socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                        "Cache-Control: no-store\r\nConnection: close\r\n\r\nSpotify conectado. Volte ao VideoDownloader.").toByteArray())
                }
            } catch (_: Exception) {
                if (listener === server) message = "Login não concluído. Confira o Client ID e a URI de retorno."
            } finally {
                server.close()
                synchronized(this) { if (listener === server) listener = null }
            }
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://accounts.spotify.com/authorize?$query"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { context.startActivity(intent) } catch (e: Exception) { logout(); throw e }
        return status()
    }

    private fun request(url: String, body: String? = null): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 12000
            c.readTimeout = 25000
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(body.toByteArray()) }
            } else {
                check(url.startsWith("https://api.spotify.com/v1/"))
                c.setRequestProperty("Authorization", "Bearer " + (token ?: error("Conecte o Spotify em Contas.")))
            }
            when (val code = c.responseCode) {
                200 -> return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                401 -> { logout(); error("Sessão expirada. Entre novamente no Spotify.") }
                403, 404 -> error("O Spotify não liberou esta lista para a conta ou o aplicativo.")
                429 -> error("Limite do Spotify atingido. Tente mais tarde.")
                else -> error("Spotify HTTP $code")
            }
        } finally { c.disconnect() }
    }

    fun tracks(kind: String, id: String): List<Track> {
        val path = when (kind) {
            "collection" -> "me/tracks"
            "album" -> "albums/$id/tracks"
            "playlist" -> "playlists/$id/items"
            else -> error("Lista inválida")
        }
        return SpotifyPages.read("https://api.spotify.com/v1/$path?limit=50") { request(it) }
    }
}

internal object SpotifyPages {
    fun read(first: String, get: (String) -> JSONObject): List<Track> {
        val tracks = mutableListOf<Track>()
        val seen = mutableSetOf<String>()
        var next = first
        while (next.isNotEmpty()) {
            check(seen.add(next)) { "Paginação repetida pelo Spotify" }
            val page = get(next)
            val items = page.getJSONArray("items")
            for (i in 0 until items.length()) {
                val entry = items.optJSONObject(i) ?: continue
                val t = entry.optJSONObject("item") ?: entry.optJSONObject("track") ?: entry
                if (t.optString("type","track") != "track" || t.isNull("id") || t.optBoolean("is_local")) continue
                val artists = t.optJSONArray("artists") ?: continue
                val artist = (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.optString("name") }.joinToString(", ")
                val album = t.optJSONObject("album")
                tracks += Track(t.getString("id"), t.getString("name"), artist,
                    album?.optString("name").orEmpty(), album?.optString("release_date").orEmpty().take(4),
                    t.optInt("duration_ms") / 1000)
            }
            next = if (page.isNull("next")) "" else page.getString("next")
        }
        return tracks
    }
}
