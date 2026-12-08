package com.abobi.video.downloader.util

import android.util.Log
import com.abobi.video.downloader.App.Companion.context
import com.abobi.video.downloader.R
import com.abobi.video.downloader.database.objects.DownloadedVideoInfo
import com.yausername.youtubedl_android.YoutubeDLException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * High-performance direct extractors + OkHttp download when yt-dlp fails
 * for Instagram and TikTok.
 */
object PlatformAlternativeDownloader {

    private const val TAG = "PlatformAltDownloader"

    const val ALT_EXTRACTOR_KEY = "AbobiMirror"

    // 64 KB buffer reduces syscalls and context switches.
    private const val DOWNLOAD_BUFFER_SIZE = 64 * 1024

    private val jsonFormat = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    data class MirrorPayload(
        val videoUrl: String,
        val audioUrl: String? = null,
        val title: String,
        val id: String,
        val thumbnail: String? = null,
        val duration: Double? = null,
        val uploader: String? = null,
        val webpageUrl: String,
        val extractor: String,
        val extractorKey: String = ALT_EXTRACTOR_KEY,
    )

    @Serializable
    private data class TikWmResponse(
        val code: Int = -1,
        val data: TikWmData? = null,
        val msg: String? = null,
    )

    @Serializable
    private data class TikWmData(
        val id: String = "",
        val title: String = "",
        val cover: String? = null,
        val duration: Double? = null,
        val play: String? = null,
        val hdplay: String? = null,
        val wmplay: String? = null,
        val music: String? = null,
        val author: TikWmAuthor? = null,
    )

    @Serializable
    private data class TikWmAuthor(
        val nickname: String? = null,
    )

    // ==========================================
    // TikTok Engine (TikWM Multi-Host Direct)
    // ==========================================

    fun fetchTikTok(url: String, extractAudio: Boolean): Result<MirrorPayload> {
        val hosts = listOf("https://www.tikwm.com", "https://tikwm.com")
        var lastError: Throwable? = null
        for (host in hosts) {
            val result = fetchTikTokFromTikWm(url, extractAudio, host)
            if (result.isSuccess) return result
            lastError = result.exceptionOrNull()
            Log.w(TAG, "TikTok mirror $host failed: ${lastError?.message}")
        }
        return Result.failure(lastError ?: IOException("All TikTok mirrors failed"))
    }

    private fun fetchTikTokFromTikWm(
        url: String,
        extractAudio: Boolean,
        apiHost: String,
    ): Result<MirrorPayload> = runCatching {
        val apiUrl = "$apiHost/api/?url=${URLEncoder.encode(url, Charsets.UTF_8.name())}"
        Log.d(TAG, "fetchTikTok: $apiUrl")
        val request = Request.Builder()
            .url(apiUrl)
            .addHeader("User-Agent", DownloadFallback.MOBILE_UA)
            .addHeader("Referer", "$apiHost/")
            .get()
            .build()
        val body = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("tikwm HTTP ${response.code}")
            }
            response.body?.string() ?: throw IOException("tikwm empty body")
        }
        val parsed = jsonFormat.decodeFromString<TikWmResponse>(body)
        if (parsed.code != 0 || parsed.data == null) {
            throw IOException(parsed.msg ?: "tikwm API error (code=${parsed.code})")
        }
        val data = parsed.data
        val videoUrl = if (extractAudio) {
            data.music ?: throw IOException("No audio URL in tikwm response")
        } else {
            data.hdplay?.takeIf { it.isNotBlank() }
                ?: data.play?.takeIf { it.isNotBlank() }
                ?: data.wmplay?.takeIf { it.isNotBlank() }
                ?: throw IOException("No video URL in tikwm response")
        }
        MirrorPayload(
            videoUrl = videoUrl,
            audioUrl = data.music,
            title = data.title.ifBlank { "TikTok ${data.id}" },
            id = data.id,
            thumbnail = data.cover,
            duration = data.duration,
            uploader = data.author?.nickname,
            webpageUrl = url,
            extractor = "TikTok",
        )
    }.onFailure { Log.w(TAG, "fetchTikTok failed: ${it.message}") }

    // ==========================================
    // Instagram Engine (Multi-Tier Direct Native)
    // ==========================================

    private const val IG_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private const val IG_APP_ID = "936619743392459"
    private const val POLARIS_DOC_ID = "27130156389949648"

    fun extractInstagramShortcode(url: String): String? {
        val pattern = Regex("""instagram\.com/(?:[^/?#]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""")
        return pattern.find(url)?.groupValues?.get(1)
    }

    fun shortcodeToMediaId(shortcode: String): String {
        var mediaId = BigInteger.ZERO
        val sixtyFour = BigInteger.valueOf(64)
        for (c in shortcode) {
            val index = IG_ALPHABET.indexOf(c)
            if (index >= 0) {
                mediaId = mediaId.multiply(sixtyFour).add(BigInteger.valueOf(index.toLong()))
            }
        }
        return mediaId.toString()
    }

    fun fetchInstagram(url: String, extractAudio: Boolean): Result<MirrorPayload> {
        val normalizedUrl = CookieHelper.normalizeDownloadUrl(url)
        val shortcode = extractInstagramShortcode(normalizedUrl)
            ?: return Result.failure(IOException("Invalid Instagram post/reel URL: $url"))

        // Strategy 1: Native Embed contextJSON extraction (Fastest, anonymous, direct CDN)
        val embedResult = fetchInstagramFromEmbed(shortcode, normalizedUrl, extractAudio)
        if (embedResult.isSuccess) {
            Log.d(TAG, "Instagram embed contextJSON extraction succeeded for $shortcode")
            return embedResult
        }
        Log.w(TAG, "Instagram embed contextJSON failed: ${embedResult.exceptionOrNull()?.message}")

        // Strategy 2: Logged-out Polaris GraphQL
        val polarisResult = fetchInstagramFromPolaris(shortcode, normalizedUrl, extractAudio)
        if (polarisResult.isSuccess) {
            Log.d(TAG, "Instagram Polaris GraphQL extraction succeeded for $shortcode")
            return polarisResult
        }
        Log.w(TAG, "Instagram Polaris GraphQL failed: ${polarisResult.exceptionOrNull()?.message}")

        // Strategy 3: API v1 with Media ID (Uses stored cookies if available)
        val apiResult = fetchInstagramFromApiV1(shortcode, normalizedUrl, extractAudio)
        if (apiResult.isSuccess) {
            Log.d(TAG, "Instagram API v1 extraction succeeded for $shortcode")
            return apiResult
        }
        Log.w(TAG, "Instagram API v1 failed: ${apiResult.exceptionOrNull()?.message}")

        return Result.failure(
            IOException("All Instagram extraction methods failed for $shortcode: ${embedResult.exceptionOrNull()?.message}")
        )
    }

    /**
     * Extracts direct progressive MP4 / JPEG CDN URLs from the Instagram embed contextJSON payload.
     */
    private fun fetchInstagramFromEmbed(
        shortcode: String,
        webpageUrl: String,
        extractAudio: Boolean,
    ): Result<MirrorPayload> = runCatching {
        val embedUrl = "https://www.instagram.com/p/$shortcode/embed/"
        val request = Request.Builder()
            .url(embedUrl)
            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .addHeader("Accept", "*/*")
            .addHeader("Accept-Language", "en-US,en;q=0.9")
            .addHeader("Origin", "https://www.instagram.com")
            .addHeader("Referer", "https://www.instagram.com/")
            .addHeader("Sec-Fetch-Dest", "empty")
            .addHeader("Sec-Fetch-Mode", "cors")
            .addHeader("Sec-Fetch-Site", "same-site")
            .get()
            .build()

        val html = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Instagram embed HTTP ${response.code}")
            response.body?.string() ?: throw IOException("Empty embed response")
        }

        val key = "\"contextJSON\":"
        val idx = html.indexOf(key)
        if (idx == -1) {
            throw IOException("contextJSON not found in Instagram embed HTML")
        }

        val jsonStartIndex = idx + key.length
        val rawJsonString = extractQuotedJsonString(html, jsonStartIndex)
            ?: throw IOException("Could not parse contextJSON string literal")

        val root = jsonFormat.parseToJsonElement(rawJsonString).jsonObject
        val gqlData = root["gql_data"]?.jsonObject
            ?: throw IOException("gql_data not in contextJSON")
        val shortcodeMedia = gqlData["shortcode_media"]?.jsonObject
            ?: throw IOException("shortcode_media not in contextJSON")

        val videoUrl = shortcodeMedia["video_url"]?.jsonPrimitive?.contentOrNull
        val displayUrl = shortcodeMedia["display_url"]?.jsonPrimitive?.contentOrNull
        val mediaUrl = videoUrl ?: displayUrl
            ?: throw IOException("No media URL found in shortcode_media")

        val caption = shortcodeMedia["edge_media_to_caption"]?.jsonObject
            ?.get("edges")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("node")?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull

        val ownerName = shortcodeMedia["owner"]?.jsonObject?.get("username")?.jsonPrimitive?.contentOrNull
        val duration = shortcodeMedia["video_duration"]?.jsonPrimitive?.doubleOrNull

        val title = caption?.take(100)?.replace("\n", " ")?.trim()?.ifBlank { null }
            ?: "Instagram_$shortcode"

        MirrorPayload(
            videoUrl = mediaUrl,
            audioUrl = if (extractAudio) mediaUrl else null,
            title = title,
            id = shortcode,
            thumbnail = displayUrl,
            duration = duration,
            uploader = ownerName,
            webpageUrl = webpageUrl,
            extractor = "Instagram",
        )
    }

    /**
     * Decodes a JSON-escaped string literal starting at [startIndex].
     */
    private fun extractQuotedJsonString(source: String, startIndex: Int): String? {
        var start = startIndex
        while (start < source.length && source[start].isWhitespace()) {
            start++
        }
        if (start >= source.length || source[start] != '"') return null

        val sb = StringBuilder()
        var i = start + 1
        var escaped = false
        while (i < source.length) {
            val c = source[i]
            if (escaped) {
                when (c) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 < source.length) {
                            val hex = source.substring(i + 1, i + 5)
                            val code = hex.toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 4
                            } else {
                                sb.append("\\u")
                            }
                        } else {
                            sb.append("\\u")
                        }
                    }
                    else -> sb.append(c)
                }
                escaped = false
            } else if (c == '\\') {
                escaped = true
            } else if (c == '"') {
                return sb.toString()
            } else {
                sb.append(c)
            }
            i++
        }
        return null
    }

    /**
     * Extracts Instagram media via Logged-out Polaris GraphQL.
     */
    private fun fetchInstagramFromPolaris(
        shortcode: String,
        webpageUrl: String,
        extractAudio: Boolean,
    ): Result<MirrorPayload> = runCatching {
        val mediaId = shortcodeToMediaId(shortcode)
        val lsdToken = fetchInstagramLsdToken()

        val formBody = FormBody.Builder()
            .add("lsd", lsdToken)
            .add("fb_api_caller_class", "RelayModern")
            .add("fb_api_req_friendly_name", "PolarisLoggedOutDesktopWWWPostRootContentQuery")
            .add("server_timestamps", "true")
            .add("doc_id", POLARIS_DOC_ID)
            .add("variables", "{\"media_id\":\"$mediaId\"}")
            .build()

        val request = Request.Builder()
            .url("https://www.instagram.com/api/graphql")
            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .addHeader("X-IG-App-ID", IG_APP_ID)
            .addHeader("X-FB-LSD", lsdToken)
            .addHeader("X-Requested-With", "XMLHttpRequest")
            .addHeader("Referer", "https://www.instagram.com/reel/$shortcode/")
            .post(formBody)
            .build()

        val responseBody = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Polaris HTTP ${response.code}")
            response.body?.string() ?: throw IOException("Empty Polaris response")
        }

        val root = jsonFormat.parseToJsonElement(responseBody).jsonObject
        val data = root["data"]?.jsonObject ?: throw IOException("No data in Polaris response")
        val polarisMedia = data["xig_polaris_media"]?.jsonObject
        val product = polarisMedia?.get("if_not_gated_logged_out")?.jsonObject
            ?: throw IOException("No accessible media in Polaris response")

        val videoVersions = product["video_versions"]?.jsonArray
        val bestVideo = videoVersions?.maxByOrNull {
            val w = it.jsonObject["width"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            val h = it.jsonObject["height"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            w * h
        }?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull

        val imageVersions = product["image_versions2"]?.jsonObject?.get("candidates")?.jsonArray
        val bestImage = imageVersions?.firstOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull

        val mediaUrl = bestVideo ?: bestImage ?: throw IOException("No video or image URL in Polaris item")

        MirrorPayload(
            videoUrl = mediaUrl,
            audioUrl = if (extractAudio) mediaUrl else null,
            title = "Instagram_$shortcode",
            id = shortcode,
            thumbnail = bestImage,
            webpageUrl = webpageUrl,
            extractor = "Instagram",
        )
    }

    private fun fetchInstagramLsdToken(): String {
        return runCatching {
            val req = Request.Builder()
                .url("https://www.instagram.com/")
                .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .get()
                .build()
            val html = client.newCall(req).execute().use { it.body?.string().orEmpty() }
            val match = Regex("""\["LSD",\[\],\{"token":"([^"]+)"""").find(html)
                ?: Regex(""""token":"([^"]+)"""").find(html)
            match?.groupValues?.get(1) ?: "AVqb0S_BLwA"
        }.getOrDefault("AVqb0S_BLwA")
    }

    /**
     * Extracts Instagram media via API v1 with Media ID and Cookies.
     */
    private fun fetchInstagramFromApiV1(
        shortcode: String,
        webpageUrl: String,
        extractAudio: Boolean,
    ): Result<MirrorPayload> = runCatching {
        val mediaId = shortcodeToMediaId(shortcode)
        val apiUrl = "https://i.instagram.com/api/v1/media/$mediaId/info/"

        val reqBuilder = Request.Builder()
            .url(apiUrl)
            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .addHeader("X-IG-App-ID", IG_APP_ID)
            .addHeader("X-ASBD-ID", "198387")
            .addHeader("X-Requested-With", "XMLHttpRequest")
            .addHeader("Referer", "https://www.instagram.com/p/$shortcode/")

        CookieHelper.buildCookieHeaderForUrl(webpageUrl)?.let { cookies ->
            reqBuilder.addHeader("Cookie", cookies)
        }

        val jsonStr = client.newCall(reqBuilder.get().build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Instagram API v1 HTTP ${response.code}")
            response.body?.string() ?: throw IOException("Empty API v1 response")
        }

        val root = jsonFormat.parseToJsonElement(jsonStr).jsonObject
        val items = root["items"]?.jsonArray ?: throw IOException("No items in API v1 response")
        val item = items.firstOrNull()?.jsonObject ?: throw IOException("Empty items array in API v1")

        val videoVersions = item["video_versions"]?.jsonArray
        val bestVideo = videoVersions?.maxByOrNull {
            val w = it.jsonObject["width"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            val h = it.jsonObject["height"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            w * h
        }?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull

        val imageVersions = item["image_versions2"]?.jsonObject?.get("candidates")?.jsonArray
        val bestImage = imageVersions?.firstOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull

        val mediaUrl = bestVideo ?: bestImage ?: throw IOException("No media URL found in API v1 item")
        val owner = item["user"]?.jsonObject?.get("username")?.jsonPrimitive?.contentOrNull
        val caption = item["caption"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull

        MirrorPayload(
            videoUrl = mediaUrl,
            audioUrl = if (extractAudio) mediaUrl else null,
            title = caption?.take(100)?.replace("\n", " ")?.trim()?.ifBlank { null } ?: "Instagram_$shortcode",
            id = shortcode,
            thumbnail = bestImage,
            uploader = owner,
            webpageUrl = webpageUrl,
            extractor = "Instagram",
        )
    }

    // ==========================================
    // VideoInfo & Download Execution
    // ==========================================

    fun toVideoInfo(payload: MirrorPayload, extractAudio: Boolean): VideoInfo {
        val ext = if (extractAudio) "mp3" else "mp4"
        val downloadUrl = if (extractAudio) {
            payload.audioUrl ?: payload.videoUrl
        } else {
            payload.videoUrl
        }
        val safeTitle = FileUtil.buildUniqueDownloadBaseName()
        return VideoInfo(
            id = payload.id,
            title = payload.title,
            thumbnail = payload.thumbnail,
            duration = payload.duration,
            uploader = payload.uploader,
            webpageUrl = payload.webpageUrl,
            extractor = payload.extractor,
            extractorKey = ALT_EXTRACTOR_KEY,
            ext = ext,
            vcodec = if (extractAudio) "none" else "h264",
            acodec = if (extractAudio) "aac" else null,
            requestedDownloads = listOf(
                RequestedDownload(
                    url = downloadUrl,
                    ext = ext,
                    vcodec = if (extractAudio) "none" else "h264",
                    acodec = if (extractAudio) "aac" else null,
                    filename = "$safeTitle.$ext",
                ),
            ),
        )
    }

    fun isAlternativeVideoInfo(info: VideoInfo): Boolean =
        info.extractorKey == ALT_EXTRACTOR_KEY

    fun downloadFromVideoInfo(
        videoInfo: VideoInfo,
        downloadPath: String,
        preferences: DownloadUtil.DownloadPreferences,
        progressCallback: ((Float, Long, String) -> Unit)?,
    ): Result<List<String>> = runCatching {
        val download = videoInfo.requestedDownloads?.firstOrNull()
            ?: throw YoutubeDLException("No direct download URL in mirror VideoInfo")
        val directUrl = download.url?.takeIf { it.isNotBlank() }
            ?: throw YoutubeDLException("Empty mirror download URL")
        val isAudio = preferences.extractAudio || (videoInfo.vcodec == "none")
        val ext = if (isAudio) "mp3" else (download.ext ?: videoInfo.ext.ifBlank { "mp4" })
        val safeTitle = FileUtil.buildUniqueDownloadBaseName()
        val outputFile = File(downloadPath, "$safeTitle.$ext")
        outputFile.parentFile?.mkdirs()
        Log.d(TAG, "Direct download: $directUrl -> ${outputFile.absolutePath}")
        downloadFile(directUrl, outputFile, progressCallback)
        if (!outputFile.exists() || outputFile.length() <= 0L) {
            throw YoutubeDLException(context.getString(R.string.download_file_not_found))
        }
        if (preferences.privateMode) {
            return@runCatching emptyList<String>()
        }
        val paths = FileUtil.scanFileToMediaLibraryPostDownload(safeTitle, downloadPath)
        paths.ifEmpty { listOf(outputFile.absolutePath) }
    }.onFailure { Log.e(TAG, "downloadFromVideoInfo failed: ${it.message}") }

    private fun downloadFile(
        url: String,
        outputFile: File,
        progressCallback: ((Float, Long, String) -> Unit)?,
    ) {
        val requestBuilder = Request.Builder()
            .url(url)
            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
        val lowerUrl = url.lowercase()
        if ("tiktokcdn" in lowerUrl || "tiktok.com" in lowerUrl || "byteoversea" in lowerUrl || "ibytedtos" in lowerUrl) {
            requestBuilder.addHeader("Referer", "https://www.tiktok.com/")
            CookieHelper.buildCookieHeaderForUrl(url)?.let { cookieHeader ->
                requestBuilder.addHeader("Cookie", cookieHeader)
            }
        } else if ("instagram" in lowerUrl || "fbcdn.net" in lowerUrl || "cdninstagram.com" in lowerUrl) {
            requestBuilder.addHeader("Referer", "https://www.instagram.com/")
        }
        val request = requestBuilder.get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Download HTTP ${response.code}")
            }
            val body = response.body ?: throw IOException("Empty download body")
            val totalBytes = body.contentLength()
            try {
                body.byteStream().use { input ->
                    outputFile.outputStream().use { output ->
                        val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
                        var downloaded = 0L
                        var read: Int
                        var lastPercent = -1
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0 && progressCallback != null) {
                                val percent = (downloaded * 100 / totalBytes).toInt()
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    progressCallback.invoke(percent.toFloat(), 0L, outputFile.name)
                                }
                            }
                        }
                        output.flush()
                    }
                }
            } catch (e: Throwable) {
                runCatching { if (outputFile.exists()) outputFile.delete() }
                throw e
            }
            progressCallback?.invoke(100f, 0L, outputFile.name)
        }
    }
}
