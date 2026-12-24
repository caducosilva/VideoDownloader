package com.abobi.video.downloader.sync

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** Descoberta do servidor na rede local (mesmo protocolo UDP do app de TV e do mobile_api). */
object ServerDiscovery {
    private const val PORT = 45330
    private const val PROBE = "PC_KA_DISCOVER"
    private const val FAMILIA_PORT = 8099

    /** Devolve endereços `http://ip:8099` de servidores que responderam ao broadcast. */
    fun find(timeoutMs: Int = 2_000): List<String> {
        val found = linkedSetOf<String>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 500
                val data = PROBE.toByteArray()
                socket.send(DatagramPacket(data, data.size, InetAddress.getByName("255.255.255.255"), PORT))
                val deadline = System.currentTimeMillis() + timeoutMs
                val buffer = ByteArray(256)
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val text = String(packet.data, 0, packet.length).trim()
                        // Resposta: PC_KA_HERE:<ip>:<porta da API móvel>
                        if (text.startsWith("PC_KA_HERE:")) {
                            val ip = text.removePrefix("PC_KA_HERE:").substringBefore(':')
                            if (EndpointPolicy.isLocalHost(ip)) found += "http://$ip:$FAMILIA_PORT"
                        }
                    } catch (_: SocketTimeoutException) {
                        // segue esperando até o prazo
                    }
                }
            }
        }
        return found.toList()
    }
}

/**
 * Rotas da interface web para sincronização. Nunca devolve token, PIN nem token de acesso.
 */
object SyncApi {
    fun handles(path: String) = path.startsWith("/api/sync/")

    fun route(path: String, body: JSONObject): JSONObject {
        SyncEngine.settings // lança se o motor não foi iniciado
        return when (path) {
            "/api/sync/state" -> state()
            "/api/sync/pair" -> pair(body)
            "/api/sync/unpair" -> unpair()
            "/api/sync/config" -> config(body)
            "/api/sync/discover" -> JSONObject().put("urls", JSONArray(ServerDiscovery.find()))
            "/api/sync/now" -> now()
            "/api/sync/retry" -> retry(body)
            "/api/sync/scanold" -> scanOld()
            else -> JSONObject().put("error", "rota desconhecida: $path")
        }
    }

    private fun state(): JSONObject = runBlocking {
        val s = SyncEngine.settings
        val counts = SyncEngine.store.countsByState()
        val items = SyncEngine.store.recent(60)
            .sortedWith(compareBy({ it.state == SyncState.DONE }, { -it.updatedAt }))
            .take(40)
        val progress = SyncEngine.progress
        JSONObject()
            .put("enabled", s.enabled)
            .put("paired", s.paired)
            .put("urls", JSONArray(s.urls))
            .put("deleteLocal", s.deleteLocal)
            .put("autoRenew", s.autoRenew)
            .put("hasRenewal", s.hasRenewal)
            .put("link", s.lastLink.name)
            .put("lastEndpoint", s.lastEndpoint)
            .put("lastLinkAt", s.lastLinkAt)
            .put("pairedAt", s.pairedAt)
            .put("counts", JSONObject(counts as Map<*, *>))
            .put("progress", progress?.let { JSONObject().put("name", it.name).put("sent", it.sent).put("total", it.total) } ?: JSONObject.NULL)
            .put("now", System.currentTimeMillis())
            .put(
                "items",
                JSONArray().also { arr ->
                    items.forEach {
                        arr.put(
                            JSONObject()
                                .put("id", it.id).put("name", it.fileName).put("remoteName", it.remoteName)
                                .put("category", it.category).put("state", it.state)
                                .put("error", it.lastError ?: JSONObject.NULL)
                                .put("attempts", it.attempts).put("size", it.sizeBytes)
                                .put("updatedAt", it.updatedAt).put("nextAttemptAt", it.nextAttemptAt)
                                .put("localDeleted", it.localDeletedAt > 0)
                        )
                    }
                },
            )
    }

    fun pairFromFamily(body: JSONObject): JSONObject {
        SyncEngine.settings
        return pair(body)
    }

    private fun pair(body: JSONObject): JSONObject = runBlocking {
        val urls = listOf(body.optString("url"), body.optString("url2"))
            .filter { it.isNotBlank() }
            .map { raw ->
                EndpointPolicy.normalize(raw)
                    ?: return@runBlocking error(
                        "Endereço inválido: $raw. Use https://... ou um endereço da rede local (http://192.168...)."
                    )
            }
            .distinct()
        if (urls.isEmpty()) return@runBlocking error("Informe o endereço do servidor.")
        val family = body.optString("familyToken").trim()
        val pin = body.optString("pin").trim()
        if (family.isEmpty() || pin.isEmpty()) return@runBlocking error("Informe o token de acesso e o PIN do perfil Carlos.")

        val s = SyncEngine.settings
        var lastMessage = "O servidor não respondeu."
        for (endpoint in urls) {
            val health = SyncEngine.api.health(endpoint)
            if (health == null || !health.ok) {
                lastMessage = "Sem resposta de ${endpoint.baseUrl}."
                continue
            }
            when (val r = SyncEngine.api.pair(endpoint, family, pin, s.deviceId, s.deviceName)) {
                is PairResult.Paired -> {
                    s.saveToken(r.token)
                    s.urls = urls.map { it.baseUrl }
                    s.pairedAt = System.currentTimeMillis()
                    val remember = body.optBoolean("remember", true)
                    s.autoRenew = remember
                    if (remember) s.saveRenewal(family, pin) else s.clearRenewal()
                    s.enabled = true
                    SyncScheduler.ensurePeriodic(SyncEngine.appContext())
                    SyncNotifications.clearAlert(SyncEngine.appContext())
                    SyncEngine.reconcile(includeOld = false)
                    SyncEngine.kick("pareamento")
                    return@runBlocking JSONObject().put("ok", true).put("endpoint", endpoint.baseUrl)
                }
                is PairResult.Failed -> return@runBlocking error(r.message)
                is PairResult.Unreachable -> lastMessage = "Falha de rede em ${endpoint.baseUrl}: ${r.message}"
            }
        }
        error(lastMessage)
    }

    private fun unpair(): JSONObject {
        val s = SyncEngine.settings
        s.unpair()
        s.enabled = false
        SyncScheduler.cancelAll(SyncEngine.appContext())
        return JSONObject().put("ok", true)
    }

    private fun config(body: JSONObject): JSONObject {
        val s = SyncEngine.settings
        if (body.has("enabled")) {
            val want = body.optBoolean("enabled")
            if (want && !s.paired) return error("Pareie com o servidor antes de ativar.")
            s.enabled = want
            if (want) {
                SyncScheduler.ensurePeriodic(SyncEngine.appContext())
                runBlocking { SyncEngine.reconcile(includeOld = false) }
                SyncEngine.kick("ativado")
            } else {
                SyncScheduler.cancelAll(SyncEngine.appContext())
            }
        }
        if (body.has("deleteLocal")) s.deleteLocal = body.optBoolean("deleteLocal")
        if (body.has("autoRenew")) {
            s.autoRenew = body.optBoolean("autoRenew")
            if (!s.autoRenew) s.clearRenewal()
        }
        return JSONObject().put("ok", true)
    }

    private fun now(): JSONObject = runBlocking {
        SyncEngine.reconcile(includeOld = false)
        // Libera itens em espera: o usuário pediu para tentar agora.
        SyncEngine.store.requeue(listOf(SyncState.PENDING), System.currentTimeMillis())
        SyncEngine.kick("pedido do usuário")
        JSONObject().put("ok", true)
    }

    private fun retry(body: JSONObject): JSONObject = runBlocking {
        val id = body.optLong("id", 0L)
        val store = SyncEngine.store
        if (id > 0) {
            val item = store.get(id) ?: return@runBlocking error("Item não encontrado.")
            store.save(
                item.copy(
                    state = SyncState.PENDING, attempts = 0, nextAttemptAt = 0, leaseUntil = 0,
                    lastError = null, updatedAt = System.currentTimeMillis(),
                )
            )
        } else {
            store.requeue(listOf(SyncState.REJECTED, SyncState.MISSING, SyncState.DUPLICATE_UNPROVEN), System.currentTimeMillis())
        }
        SyncEngine.kick("nova tentativa pelo usuário")
        JSONObject().put("ok", true)
    }

    private fun scanOld(): JSONObject = runBlocking {
        val added = SyncEngine.reconcile(includeOld = true)
        SyncEngine.kick("biblioteca existente")
        JSONObject().put("ok", true).put("added", added)
    }

    private fun error(message: String) = JSONObject().put("ok", false).put("error", message)
}
