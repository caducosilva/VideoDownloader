package com.abobi.video.downloader.sync

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Rotas da interface web para sincronização. Nunca devolve token, PIN nem token de acesso.
 */
object SyncApi {
    fun handles(path: String) = path.startsWith("/api/sync/")

    fun route(path: String, body: JSONObject): JSONObject {
        SyncEngine.settings // lança se o motor não foi iniciado
        return when (path) {
            "/api/sync/state" -> state()
            "/api/sync/unpair" -> unpair()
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
            .put("paired", s.paired)
            .put("profile", s.profileName)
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

    /** Pessoas da família, para escolher quem usa este celular. */
    fun profiles(urls: List<String>, familyToken: String): List<FamilyProfile>? = runBlocking {
        urls.mapNotNull(EndpointPolicy::normalize).firstNotNullOfOrNull { SyncEngine.api.profiles(it, familyToken) }
    }

    /** Conecta este celular em nome de uma pessoa. A senha é usada uma vez e não fica guardada. */
    fun pair(rawUrls: List<String>, family: String, profile: FamilyProfile, pin: String): JSONObject = runBlocking {
        val urls = rawUrls.mapNotNull(EndpointPolicy::normalize).distinct()
        if (urls.isEmpty()) return@runBlocking error("Endereço do servidor inválido.")
        val s = SyncEngine.settings
        var lastMessage = "O servidor não respondeu."
        for (endpoint in urls) {
            if (SyncEngine.api.health(endpoint)?.ok != true) continue
            when (val r = SyncEngine.api.pair(endpoint, family, profile.id, pin, s.deviceId, s.deviceName)) {
                is PairResult.Paired -> {
                    s.saveToken(r.token)
                    s.clearRenewal()
                    s.urls = urls.map { it.baseUrl }
                    s.pairedAt = System.currentTimeMillis()
                    s.autoPairOff = false
                    s.profileName = profile.name
                    s.lastLink = LinkState.ONLINE
                    SyncScheduler.ensurePeriodic(SyncEngine.appContext())
                    SyncNotifications.clearAlert(SyncEngine.appContext())
                    SyncEngine.reconcile(includeOld = false)
                    SyncEngine.kick("conexão")
                    return@runBlocking JSONObject().put("ok", true)
                }
                is PairResult.Failed -> return@runBlocking error(r.message)
                is PairResult.Unreachable -> lastMessage = "Falha de rede: ${r.message}"
            }
        }
        error(lastMessage)
    }

    private fun unpair(): JSONObject {
        val s = SyncEngine.settings
        s.unpair()
        s.autoPairOff = true // quem desconectou de propósito não é reconectado sozinho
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
