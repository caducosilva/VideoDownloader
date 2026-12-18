package com.abobi.video.downloader.webui

import android.webkit.CookieManager
import com.abobi.video.downloader.util.MediaOutput
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal object InstagramProfile {
    private const val HOST = "https://www.instagram.com"
    data class Media(val name: String, val url: String, val ext: String)
    data class Profile(val media: List<Media>, val warnings: List<String>)

    fun read(user: String): Profile {
        require(user.matches(Regex("[A-Za-z0-9._]{1,30}")))
        val cookies = CookieManager.getInstance().getCookie("$HOST/").orEmpty()
        check(cookies.contains("sessionid=")) { "Entre no Instagram em Contas e toque em Concluir." }
        fun get(path: String, body: String? = null): JSONObject {
            val conn = URL("$HOST/api/v1/$path").openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("Cookie", cookies)
                conn.setRequestProperty("Referer", "$HOST/$user/")
                conn.setRequestProperty("X-IG-App-ID", "936619743392459")
                conn.setRequestProperty("X-Requested-With", "XMLHttpRequest")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("X-CSRFToken", cookies.substringAfter("csrftoken=", "").substringBefore(";"))
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    conn.outputStream.use { it.write(body.toByteArray()) }
                }
                check(conn.responseCode == 200) { "Instagram HTTP ${conn.responseCode}. Confira a sessão e o acesso ao perfil." }
                return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            } finally { conn.disconnect() }
        }
        val profile = get("users/web_profile_info/?username=$user").getJSONObject("data").getJSONObject("user")
        val id = profile.getString("id")
        require(id.all { it.isDigit() })
        val found = linkedMapOf<String, Media>()
        val warnings = mutableListOf<String>()
        for (section in listOf("Publicações", "Reels", "Stories")) {
            try {
                var cursor = ""
                val seen = mutableSetOf<String>()
                do {
                    check(seen.add(cursor)) { "página repetida" }
                    val more = if (cursor.isEmpty()) "" else "&max_id=" + URLEncoder.encode(cursor, "UTF-8")
                    val page = when (section) {
                        "Publicações" -> get("feed/user/$id/?count=30$more")
                        "Reels" -> get("clips/user/", "target_user_id=$id&page_size=12$more")
                        else -> get("feed/user/$id/story/").optJSONObject("reel") ?: break
                    }
                    collect(page.getJSONArray("items"), user, found)
                    val paging = page.optJSONObject("paging_info") ?: page
                    if (!paging.optBoolean("more_available")) break
                    cursor = paging.getString("next_max_id")
                } while (cursor.isNotEmpty())
            } catch (e: Exception) {
                warnings += "$section indisponíveis"
            }
        }
        check(found.isNotEmpty()) { "Nenhuma mídia acessível. Confira seu login e o acesso ao perfil. " + warnings.joinToString() }
        return Profile(found.values.toList(), warnings)
    }

    fun collect(items: JSONArray, user: String, found: MutableMap<String, Media>) {
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val media = item.optJSONObject("media") ?: item
            val slides = media.optJSONArray("carousel_media")
            if (slides != null) { collect(slides, user, found); continue }
            val key = media.optString("pk").ifBlank { media.optString("id") }
            if (!key.matches(Regex("[0-9_]+")) || key in found) continue
            val video = media.optInt("media_type") == 2 || media.has("video_versions") && !media.isNull("video_versions")
            val choices = if (video) media.optJSONArray("video_versions")
                else media.optJSONObject("image_versions2")?.optJSONArray("candidates")
            val best = choices?.let { list ->
                (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                    .maxByOrNull { it.optLong("width") * it.optLong("height") }
            } ?: continue
            found[key] = Media("${user}_$key", best.getString("url"), if (video) "mp4" else "jpg")
        }
    }

    fun save(media: Media, cache: File, dir: File, cancelled: () -> Boolean): File {
        val url = URL(media.url)
        require(url.protocol == "https" && (url.host.endsWith(".cdninstagram.com") || url.host.endsWith(".fbcdn.net")))
        val conn = url.openConnection() as HttpURLConnection
        val file = File.createTempFile("instagram", ".${media.ext}", cache)
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            check(conn.responseCode == 200) { "Mídia expirada. Abra o perfil novamente." }
            val mime = conn.contentType.orEmpty().substringBefore(';')
            val ext = when (mime) {
                "image/webp" -> "webp"
                "image/png" -> "png"
                "image/jpeg" -> "jpg"
                "video/mp4" -> "mp4"
                "application/octet-stream" -> media.ext
                else -> error("Tipo de mídia inesperado")
            }
            conn.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buf = ByteArray(65536)
                    while (true) {
                        check(!cancelled())
                        val n = input.read(buf)
                        if (n == -1) break
                        output.write(buf, 0, n)
                    }
                }
            }
            check(conn.contentLengthLong < 0 || conn.contentLengthLong == file.length())
            return MediaOutput.publish(file, dir, media.name, extension = ext)
        } finally { conn.disconnect(); file.delete() }
    }
}
