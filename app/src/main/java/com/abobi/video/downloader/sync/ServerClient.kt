package com.abobi.video.downloader.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Cliente HTTP do familia_server.py. Não conhece Android: roda igual na JVM, o que permite
 * testar contra um servidor falso e contra o código real do servidor.
 *
 * O acesso deste aparelho só pede download e envia mídia; vai no cabeçalho `X-KA-Media-Token`, nunca em URL ou log.
 */
class ServerClient(
    private val http: OkHttpClient = defaultClient(),
) : ServerApi {

    companion object {
        const val HEADER_MEDIA = "X-KA-Media-Token"
        const val HEADER_FAMILY = "X-KA-Family-Token"
        private const val BUFFER = 256 * 1024
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val BINARY = "application/octet-stream".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            // O servidor confere o SHA-256 de um arquivo existente antes de responder: pode demorar.
            .readTimeout(10, TimeUnit.MINUTES)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    // ------------------------------------------------------------------ saúde e pareamento
    override suspend fun health(endpoint: Endpoint): HealthInfo? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("${endpoint.baseUrl}/api/family/health").get().build()
        runCatching {
            http.newBuilder().callTimeout(3, TimeUnit.SECONDS).build().newCall(request).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val obj = parseObject(r.body.string())
                HealthInfo(obj.bool("ok"), obj.str("app"))
            }
        }.getOrNull()
    }

    override suspend fun autoPair(endpoint: Endpoint, deviceId: String, deviceName: String): PairResult =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("device_id", deviceId)
                put("device_name", deviceName)
            }.toString().toRequestBody(JSON)
            val request = Request.Builder().url("${endpoint.baseUrl}/api/family/media/auto_pair").post(body).build()
            quick(request) { code, obj ->
                val token = obj.str("media_token")
                if (code == 200 && !token.isNullOrEmpty()) PairResult.Paired(token)
                else PairResult.Failed(code, obj.str("erro") ?: "Servidor respondeu $code.", false)
            } ?: PairResult.Unreachable("sem resposta")
        }

    override suspend fun pair(
        endpoint: Endpoint,
        familyToken: String,
        profileId: String,
        pin: String,
        deviceId: String,
        deviceName: String,
    ): PairResult = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("profile_id", profileId)
            put("pin", pin)
            put("device_id", deviceId)
            put("device_name", deviceName)
        }.toString().toRequestBody(JSON)
        val request = Request.Builder()
            .url("${endpoint.baseUrl}/api/family/media/pair")
            .header(HEADER_FAMILY, familyToken)
            .post(body)
            .build()
        try {
            http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build().newCall(request).execute().use { r ->
                val obj = parseObject(r.body.string())
                val token = obj.str("media_token")
                when {
                    r.isSuccessful && obj.bool("ok") && !token.isNullOrEmpty() ->
                        PairResult.Paired(token)
                    r.code == 401 -> PairResult.Failed(401, "Token de acesso do servidor recusado.", true)
                    r.code == 403 -> PairResult.Failed(403, obj.str("erro") ?: "Senha recusada.", true)
                    else -> PairResult.Failed(r.code, obj.str("erro") ?: "Servidor respondeu ${r.code}.", false)
                }
            }
        } catch (e: IOException) {
            PairResult.Unreachable(e.message ?: e.javaClass.simpleName)
        }
    }

    override suspend fun profiles(endpoint: Endpoint, familyToken: String): List<FamilyProfile>? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("${endpoint.baseUrl}/api/family/profiles").header(HEADER_FAMILY, familyToken).get().build()
        quick(request) { code, obj ->
            if (code != 200) null
            else (obj["profiles"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.mapNotNull { p ->
                FamilyProfile(p.str("id") ?: return@mapNotNull null, p.str("name") ?: return@mapNotNull null, p.bool("has_pin"))
            }
        }
    }

    // ------------------------------------------------------------------ download feito pelo servidor
    override suspend fun requestDownload(endpoint: Endpoint, token: String, url: String, audio: Boolean): RemoteSubmit =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("url", url)
                put("formato", if (audio) "mp3" else "mp4")
            }.toString().toRequestBody(JSON)
            val request = Request.Builder().url("${endpoint.baseUrl}/api/family/media/download").header(HEADER_MEDIA, token).post(body).build()
            quick(request) { code, obj ->
                val id = obj.str("id")
                when {
                    code == 202 && !id.isNullOrEmpty() -> RemoteSubmit.Accepted(id)
                    code == 400 -> RemoteSubmit.Refused(obj.str("erro") ?: "link não aceito pelo servidor")
                    else -> RemoteSubmit.Unavailable
                }
            } ?: RemoteSubmit.Unavailable
        }

    override suspend fun downloadStatus(endpoint: Endpoint, token: String, jobId: String): RemoteStatus =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url("${endpoint.baseUrl}/api/family/media/jobs/$jobId").header(HEADER_MEDIA, token).get().build()
            quick(request) { code, obj ->
                when {
                    code == 404 -> RemoteStatus.Missing
                    code != 200 -> RemoteStatus.Unavailable
                    else -> when (obj.str("status")) {
                        "na_fila" -> RemoteStatus.Running(true)
                        "rodando" -> RemoteStatus.Running(false)
                        "concluido" -> RemoteStatus.Done(obj.str("titulo").orEmpty())
                        else -> RemoteStatus.Failed(obj.str("erro") ?: "falhou no servidor")
                    }
                }
            } ?: RemoteStatus.Unavailable
        }

    /** Chamada curta; `null` se a rede falhou. */
    private fun <T> quick(request: Request, read: (Int, JsonObject) -> T): T? = runCatching {
        http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build().newCall(request).execute().use { r ->
            read(r.code, parseObject(r.body.string()))
        }
    }.getOrNull()

    // ------------------------------------------------------------------ upload
    override suspend fun upload(
        request: UploadRequest,
        file: LocalFile,
        onProgress: (sent: Long, total: Long) -> Unit,
    ): UploadOutcome = withContext(Dispatchers.IO) {
        val body = FileBody(file, request.size, onProgress)
        val url = "${request.endpoint.baseUrl}/api/family/admin/upload".toHttpUrl().newBuilder()
            .addQueryParameter("cat", request.category.serverName)
            // O servidor decodifica o nome duas vezes; o OkHttp codifica a segunda.
            .addQueryParameter("name", RemoteNames.percentEncode(request.remoteName))
            .build()
        val httpRequest = Request.Builder()
            .url(url)
            .header(HEADER_MEDIA, request.token)
            .post(body)
            .build()
        try {
            http.newCall(httpRequest).execute().use { r ->
                UploadOutcome(interpretUpload(r), body.sha256, body.sent)
            }
        } catch (e: IOException) {
            val msg = e.message ?: e.javaClass.simpleName
            val result = if (!body.started) UploadResult.Unreachable(msg) else UploadResult.Interrupted(msg)
            UploadOutcome(result, null, body.sent)
        }
    }

    private fun interpretUpload(r: Response): UploadResult {
        val obj = parseObject(r.body.string())
        val erro = obj.str("erro") ?: ""
        return when (r.code) {
            200 -> {
                if (!obj.bool("ok")) {
                    UploadResult.Transient(200, erro.ifEmpty { "resposta sem ok" })
                } else {
                    UploadResult.Accepted(
                        status = obj.str("status") ?: "",
                        serverSize = obj.long("size") ?: -1L,
                        sha256 = obj.str("sha256")?.lowercase(),
                        remoteFile = obj.str("file"),
                        rel = obj.str("rel"),
                    )
                }
            }
            401, 403 -> UploadResult.AuthFailed(r.code, erro.ifEmpty { "sem permissão" })
            409 -> UploadResult.NameConflict
            400 -> when {
                erro.contains("incompleto", ignoreCase = true) -> UploadResult.Transient(400, erro)
                else -> UploadResult.Rejected(400, erro.ifEmpty { "requisição recusada" })
            }
            404 -> UploadResult.Rejected(404, erro.ifEmpty { "o servidor não oferece upload" })
            507 -> UploadResult.Transient(507, erro.ifEmpty { "sem espaço no servidor" }, longWait = true)
            else -> UploadResult.Transient(r.code, erro.ifEmpty { "HTTP ${r.code}" })
        }
    }

    override suspend fun checkAuth(endpoint: Endpoint, token: String): AuthCheck = withContext(Dispatchers.IO) {
        val url = "${endpoint.baseUrl}/api/family/media/check"
        val request = Request.Builder().url(url).header(HEADER_MEDIA, token).get().build()
        try {
            http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build().newCall(request).execute().use { r ->
                when {
                    r.isSuccessful -> AuthCheck.OK
                    r.code == 401 || r.code == 403 -> AuthCheck.DENIED
                    else -> AuthCheck.UNREACHABLE
                }
            }
        } catch (e: IOException) {
            AuthCheck.UNREACHABLE
        }
    }

    // ------------------------------------------------------------------ listagem e quarentena
    override suspend fun listNames(endpoint: Endpoint, token: String, category: SyncCategory): List<String>? =
        withContext(Dispatchers.IO) {
            val url = "${endpoint.baseUrl}/api/family/admin/files".toHttpUrl().newBuilder()
                .addQueryParameter("cat", category.serverName).build()
            val request = Request.Builder().url(url).header(HEADER_MEDIA, token).get().build()
            runCatching {
                http.newBuilder().callTimeout(60, TimeUnit.SECONDS).build().newCall(request).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    val obj = parseObject(r.body.string())
                    if (!obj.bool("ok")) return@use null
                    (obj["items"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("name") }
                }
            }.getOrNull()
        }

    override suspend fun quarantine(
        endpoint: Endpoint,
        token: String,
        category: SyncCategory,
        rel: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("cat", category.serverName)
            put("rel", rel)
            put("root", "D")
        }.toString().toRequestBody(JSON)
        val request = Request.Builder()
            .url("${endpoint.baseUrl}/api/family/admin/delete")
            .header(HEADER_MEDIA, token)
            .post(body).build()
        runCatching {
            http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build().newCall(request).execute().use { r ->
                r.isSuccessful && parseObject(r.body.string()).bool("ok")
            }
        }.getOrDefault(false)
    }

    // ------------------------------------------------------------------ util
    private fun parseObject(text: String): JsonObject =
        runCatching { json.parseToJsonElement(text).jsonObject }.getOrDefault(JsonObject(emptyMap()))

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

    /** Corpo da requisição lido do arquivo em fluxo, calculando o SHA-256 do que sai. */
    private class FileBody(
        private val file: LocalFile,
        private val size: Long,
        private val onProgress: (Long, Long) -> Unit,
    ) : RequestBody() {
        @Volatile var started = false
        @Volatile var sent = 0L
        @Volatile var sha256: String? = null

        override fun contentType() = BINARY
        override fun contentLength() = size

        // Não reenviar sozinho: a política de nova tentativa é nossa, com estado gravado.
        override fun isOneShot() = true

        override fun writeTo(sink: BufferedSink) {
            started = true
            sha256 = null
            sent = 0L
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER)
            var total = 0L
            var lastReport = 0L
            file.open().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    sink.write(buffer, 0, n)
                    total += n
                    sent = total
                    if (total - lastReport >= 1_048_576L || total == size) {
                        lastReport = total
                        onProgress(total, size)
                    }
                }
            }
            if (total != size) throw IOException("o arquivo mudou durante o envio ($total de $size bytes)")
            sha256 = hex(digest.digest())
        }
    }
}
