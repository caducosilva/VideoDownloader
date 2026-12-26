package com.abobi.video.downloader.webui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import com.abobi.video.downloader.App
import com.abobi.video.downloader.util.ClipboardUtil
import com.abobi.video.downloader.util.SpotifyResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * Servidor HTTP local que serve a interface do app (a mesma que rodava no PC) e responde
 * a mesma API do prototipo. O motor de download e o yt-dlp embarcado no proprio APK.
 *
 * A interface em assets/webui/index.html nao sabe que mudou de plataforma: ela continua
 * falando com /api/state, /api/info, /api/queue/add e companhia.
 */
class LocalApiServer(private val context: Context) {

    companion object {
        private const val TAG = "LocalApiServer"
        /** O segundo só é usado onde o primeiro é desviado para fora do Android (caso do WSA). */
        private val HOSTS = listOf("127.0.0.1", "127.0.0.2")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val session = java.util.UUID.randomUUID().toString()
    private val engine = DownloadEngine.get(context)
    private var server: ServerSocket? = null

    var port: Int = 0
        private set

    var host: String = HOSTS.first()
        private set

    fun start(): Int {
        if (server != null) return port
        var socket = open(HOSTS.first())
        if (!reachable(socket)) {
            runCatching { open(HOSTS.last()) }.getOrNull()?.let {
                runCatching { socket.close() }
                socket = it
                host = HOSTS.last()
            }
        }
        server = socket
        port = socket.localPort
        scope.launch {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                scope.launch { runCatching { handle(client) }.onFailure { Log.w(TAG, "erro: ${it.message}") } }
            }
        }
        Log.d(TAG, "servindo em http://$host:$port")
        return port
    }

    private fun open(address: String) = ServerSocket(0, 8, InetAddress.getByName(address))

    /** Conecta em si mesmo, fora da linha principal, para saber se o endereço chega aqui. */
    private fun reachable(socket: ServerSocket): Boolean {
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val check = Thread {
            runCatching { Socket().use { it.connect(socket.localSocketAddress, 400) } }.onSuccess { ok.set(true) }
        }
        check.start()
        check.join(600)
        return ok.get()
    }

    fun stop() {
        runCatching { server?.close() }
        engine.spotify.logout()
        server = null
    }

    // ------------------------------------------------------------------ HTTP cru
    private fun handle(client: Socket): Unit = client.use { socket ->
        val input = BufferedInputStream(socket.getInputStream())
        val linhaPedido = readLine(input) ?: return
        val partes = linhaPedido.split(" ")
        if (partes.size < 2) return
        val metodo = partes[0]
        val alvo = partes[1]

        var authorized = false
        var tamanho = 0
        while (true) {
            val cabecalho = readLine(input) ?: break
            if (cabecalho.isEmpty()) break
            if (cabecalho.startsWith("X-App-Session:", true)) {
                authorized = cabecalho.substringAfter(':').trim() == session
            }
            if (cabecalho.startsWith("Content-Length:", ignoreCase = true)) {
                tamanho = cabecalho.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        }
        if (alvo.startsWith("/api/") && !authorized) {
            responder(socket.getOutputStream(), 403, "{}", "application/json")
            return@use
        }
        val corpo = if (tamanho > 0) {
            val buffer = ByteArray(tamanho)
            var lido = 0
            while (lido < tamanho) {
                val n = input.read(buffer, lido, tamanho - lido)
                if (n <= 0) break
                lido += n
            }
            String(buffer, 0, lido, Charsets.UTF_8)
        } else ""

        val caminho = alvo.substringBefore('?')
        val query = alvo.substringAfter('?', "")
        val saida = socket.getOutputStream()

        when {
            caminho == "/" || caminho == "/index.html" -> serveAsset(saida, "webui/index.html", "text/html")
            caminho == "/favicon.ico" -> responder(saida, 204, "", "text/plain")
            caminho.startsWith("/api/") -> {
                val json = runCatching { rotear(metodo, caminho, query, corpo) }
                    .getOrElse { JSONObject().put("error", it.message ?: "erro interno") }
                responder(saida, 200, json.toString(), "application/json; charset=utf-8")
            }
            else -> responder(saida, 404, "{}", "application/json")
        }
        saida.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (bytes.size() == 0) null else bytes.toString("UTF-8")
            if (b == '\n'.code) return bytes.toString("UTF-8").trimEnd('\r')
            bytes.write(b)
        }
    }

    private fun responder(saida: OutputStream, codigo: Int, corpo: String, tipo: String) {
        val bytes = corpo.toByteArray(Charsets.UTF_8)
        val cabecalho = buildString {
            append("HTTP/1.1 $codigo OK\r\n")
            append("Content-Type: $tipo\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        saida.write(cabecalho.toByteArray(Charsets.UTF_8))
        saida.write(bytes)
    }

    private fun serveAsset(saida: OutputStream, caminho: String, tipo: String) {
        val bytes = context.assets.open(caminho).use { it.readBytes() }
        val cabecalho = "HTTP/1.1 200 OK\r\nContent-Type: $tipo; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        saida.write(cabecalho.toByteArray(Charsets.UTF_8))
        saida.write(bytes)
    }

    // ------------------------------------------------------------------ rotas
    private fun rotear(metodo: String, caminho: String, query: String, corpo: String): JSONObject {
        val params = query.split('&').filter { it.contains('=') }.associate {
            val (k, v) = it.split('=', limit = 2)
            k to URLDecoder.decode(v, "UTF-8")
        }
        val dados = if (corpo.isNotBlank()) runCatching { JSONObject(corpo) }.getOrDefault(JSONObject())
        else JSONObject()

        return when {
            caminho == "/api/state" -> engine.stateJson()

            caminho == "/api/clipboard" -> {
                if (metodo.equals("POST", ignoreCase = true)) {
                    val text = dados.optString("text")
                    if (text.isNotEmpty()) {
                        runCatching {
                            val clip = ClipData.newPlainText("text", text)
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                                ?.setPrimaryClip(clip) ?: App.clipboard.setPrimaryClip(clip)
                        }
                    }
                    JSONObject().put("ok", true)
                } else {
                    val text = ClipboardUtil.readText(context)
                    JSONObject().put("text", text)
                }
            }

            caminho == "/api/info" -> engine.info(params["url"].orEmpty())

            caminho == "/api/log" -> JSONObject().put("log", engine.logFor(params["id"].orEmpty()))

            caminho == "/api/open" -> {
                MediaOpener.open(context, params["path"].orEmpty())
                JSONObject().put("ok", true)
            }

            caminho == "/api/queue/add" -> {
                val entradas = dados.optJSONArray("entries") ?: JSONArray().apply {
                    dados.optString("url").takeIf { it.isNotBlank() }
                        ?.let { put(JSONObject().put("url", it)) }
                }
                val quantos = engine.enqueue(
                    entradas = entradas,
                    modo = dados.optString("mode").ifBlank { null },
                    tituloPlaylist = if (dados.isNull("playlistTitle")) null else dados.optString("playlistTitle").ifBlank { null },
                )
                JSONObject().put("added", quantos)
            }

            caminho == "/api/queue/remove" -> {
                engine.removeFromQueue(dados.optString("id"))
                JSONObject().put("ok", true)
            }

            caminho == "/api/queue/move" -> {
                engine.moveUp(dados.optString("id"))
                JSONObject().put("ok", true)
            }

            caminho == "/api/queue/clear" -> {
                engine.clearQueue()
                JSONObject().put("ok", true)
            }

            caminho == "/api/queue/start" -> {
                engine.startQueue()
                JSONObject().put("ok", true)
            }

            caminho == "/api/cancel" -> {
                engine.cancel()
                JSONObject().put("ok", true)
            }

            caminho == "/api/mode" -> engine.updateMode(dados)

            caminho == "/api/ytdlp/update" -> engine.updateYtDlp()

            caminho == "/api/history/clear" -> {
                engine.clearHistory()
                JSONObject().put("ok", true)
            }

            caminho == "/api/login/status" -> engine.loginStatus()

            caminho == "/api/login/start" -> {
                val site = dados.optString("site").ifBlank { "google" }
                JSONObject().put("ok", LoginLauncher.abrir(context, site))
            }


            caminho == "/api/login/save" -> engine.saveLoginFromWebView()

            caminho == "/api/login/logout" -> engine.logout()


            caminho.startsWith("/api/spotify/") -> spotifyRota(caminho, dados)

            com.abobi.video.downloader.sync.SyncApi.handles(caminho) ->
                com.abobi.video.downloader.sync.SyncApi.route(caminho, dados)

            else -> JSONObject().put("error", "rota desconhecida: $caminho")
        }
    }

    private fun spotifyRota(caminho: String, dados: JSONObject): JSONObject = when (caminho) {
        "/api/spotify/status" -> engine.spotify.status()
        "/api/spotify/login/start" -> engine.spotify.login(dados.optString("clientId").trim())
        "/api/spotify/logout" -> {
            engine.spotify.logout()
            engine.spotify.status()
        }
        else -> JSONObject().put("error", "indisponível no Android")
    }

    /** Exposto para a interface saber que roda dentro do app. */
    fun isSpotifyLink(url: String) = SpotifyResolver.isSpotifyUrl(url)
}
