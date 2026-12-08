package com.abobi.video.downloader.util

/**
 * Normalizes YouTube watch / share / playlist URLs.
 *
 * Same video, different contexts:
 * - Alone: `https://www.youtube.com/watch?v=VIDEO_ID`
 * - In a playlist: `https://www.youtube.com/watch?v=VIDEO_ID&list=PLAYLIST_ID&index=N`
 * - Playlist page: `https://www.youtube.com/playlist?list=PLAYLIST_ID`
 * - Short: `https://youtu.be/VIDEO_ID?list=PLAYLIST_ID`
 * - Mix / radio: `list=RD` + seed video. Must be fetched as
 *   `watch?v=SEED&list=RDSEED` (playlist?list=RD… is unviewable on YouTube).
 */
object YoutubeUrlHelper {

    private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
    private val PLAYLIST_ID_REGEX = Regex("""^[A-Za-z0-9_-]+$""")
    private val HOST_REGEX = Regex("""(?i)^(?:https?://)?([^/?#]+)""")
    private val QUERY_PARAM_REGEX = Regex("""[?&]([^=&#]+)=([^&#]*)""")

    /** Auth / private lists that cannot be scraped as public playlists. */
    private val PRIVATE_LIST_IDS = setOf(
        "WL", // Watch later
        "LL", // Liked videos
    )

    /** Auto-mix prefixes that are not normal playlists (except RD+video seed). */
    private val AUTO_MIX_PREFIXES = listOf(
        "RDMM", // My Mix
        "RDAMVM",
        "RDEM",
        "UL",
        "PU",
    )

    /** Cap Mix expansion so the selection UI stays usable on mobile. */
    const val MIX_PLAYLIST_END = 100

    fun isYoutubeHost(host: String?): Boolean {
        val h = host?.lowercase()?.removePrefix("www.") ?: return false
        return h == "youtube.com" ||
            h == "m.youtube.com" ||
            h == "music.youtube.com" ||
            h == "youtu.be" ||
            h.endsWith(".youtube.com")
    }

    private fun hostOf(url: String): String? =
        HOST_REGEX.find(url.trim())?.groupValues?.getOrNull(1)

    private fun queryParam(url: String, name: String): String? {
        val queryStart = url.indexOf('?')
        if (queryStart < 0) return null
        val query = url.substring(queryStart).substringBefore('#')
        return QUERY_PARAM_REGEX.findAll(query)
            .firstOrNull { it.groupValues[1].equals(name, ignoreCase = true) }
            ?.groupValues
            ?.getOrNull(2)
            ?.let { java.net.URLDecoder.decode(it, Charsets.UTF_8.name()) }
    }

    private fun pathOf(url: String): String {
        val withoutScheme = url.trim().substringAfter("://", missingDelimiterValue = url.trim())
        val pathAndRest = withoutScheme.substringAfter('/', missingDelimiterValue = "")
        return "/" + pathAndRest.substringBefore('?').substringBefore('#')
    }

    fun extractVideoId(url: String): String? {
        val trimmed = url.trim()
        val host = hostOf(trimmed) ?: return null
        if (!isYoutubeHost(host)) return null
        val hostLower = host.lowercase()
        if (hostLower.contains("youtu.be")) {
            val id = pathOf(trimmed).trim('/').substringBefore('/')
            return id.takeIf { VIDEO_ID_REGEX.matches(it) }
        }
        queryParam(trimmed, "v")?.takeIf { VIDEO_ID_REGEX.matches(it) }?.let { return it }
        val path = pathOf(trimmed)
        Regex("""(?i)/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})""")
            .find(path)
            ?.groupValues
            ?.getOrNull(1)
            ?.let { return it }
        return null
    }

    fun extractPlaylistId(url: String): String? {
        val trimmed = url.trim()
        val host = hostOf(trimmed)
        val hasList = "list=" in trimmed.lowercase()
        if (!hasList) return null
        if (host != null && !isYoutubeHost(host) && "youtube" !in trimmed.lowercase()) {
            return null
        }
        val list = queryParam(trimmed, "list") ?: return null
        return list.takeIf { PLAYLIST_ID_REGEX.matches(it) }
    }

    /**
     * Seed video of a Mix when list id is `RD` + 11-char video id
     * (e.g. `RDPJGpsL_XYQI` → `PJGpsL_XYQI`).
     */
    fun extractMixSeedVideoId(listId: String?): String? {
        if (listId.isNullOrBlank()) return null
        if (!listId.startsWith("RD")) return null
        if (AUTO_MIX_PREFIXES.any { listId.startsWith(it) }) return null
        val seed = listId.removePrefix("RD")
        return seed.takeIf { VIDEO_ID_REGEX.matches(it) }
    }

    fun isMixPlaylistId(listId: String?): Boolean =
        extractMixSeedVideoId(listId) != null

    /**
     * Stable user playlists (PL…, UU…, OLAK5uy…, etc.), not Mix / WL / LL.
     */
    fun isSelectablePlaylistId(listId: String?): Boolean {
        if (listId.isNullOrBlank()) return false
        if (listId in PRIVATE_LIST_IDS) return false
        if (listId.startsWith("RD")) return false
        if (AUTO_MIX_PREFIXES.any { listId.startsWith(it) }) return false
        return true
    }

    /** Playlist (or Mix) the app can expand into a selectable entry list. */
    fun canFetchAsPlaylist(url: String): Boolean {
        val listId = extractPlaylistId(url) ?: return false
        return isSelectablePlaylistId(listId) || isMixPlaylistId(listId)
    }

    fun hasSelectablePlaylist(url: String): Boolean =
        isSelectablePlaylistId(extractPlaylistId(url))

    fun isMixUrl(url: String): Boolean =
        isMixPlaylistId(extractPlaylistId(url))

    /**
     * URL to feed yt-dlp when resolving playlist / mix entries.
     * - Normal playlist → `playlist?list=ID`
     * - Mix RD+seed → `watch?v=SEED&list=RDSEED` (required; playlist?list=RD fails)
     */
    fun toPlaylistFetchUrl(url: String): String {
        val trimmed = url.trim()
        val listId = extractPlaylistId(trimmed) ?: return trimmed

        extractMixSeedVideoId(listId)?.let { seed ->
            val existing = extractVideoId(trimmed)
            val videoId = existing ?: seed
            return "https://www.youtube.com/watch?v=$videoId&list=RD$seed"
        }

        if (!isSelectablePlaylistId(listId)) return trimmed

        val lower = trimmed.lowercase()
        if ("music.youtube.com" in lower) {
            return "https://music.youtube.com/playlist?list=$listId"
        }
        return "https://www.youtube.com/playlist?list=$listId"
    }

    /** Canonical single-video watch URL (no playlist params). */
    fun toWatchUrl(videoId: String): String =
        "https://www.youtube.com/watch?v=$videoId"

    /**
     * Watch / share URL that also carries a real playlist id (`list=`).
     * Example: `watch?v=ID&list=PL…` vs the same video alone `watch?v=ID`.
     */
    fun isVideoInsidePlaylist(url: String): Boolean {
        val videoId = extractVideoId(url) ?: return false
        return canFetchAsPlaylist(url) && videoId.isNotBlank()
    }

    /** Drop playlist params so yt-dlp downloads only the video. */
    fun toSingleVideoUrl(url: String): String {
        extractVideoId(url)?.let { return toWatchUrl(it) }
        return url.trim()
    }

    /**
     * Best URL to download one playlist entry: direct watch URL when possible.
     */
    fun resolveEntryDownloadUrl(entry: Entries, fallbackPlaylistUrl: String = ""): String {
        val fromUrl = entry.url?.trim().orEmpty()
        if (fromUrl.startsWith("http", ignoreCase = true)) {
            extractVideoId(fromUrl)?.let { return toWatchUrl(it) }
            if ("youtube" !in fromUrl.lowercase() && "youtu.be" !in fromUrl.lowercase()) {
                return fromUrl
            }
        }
        entry.id?.takeIf { VIDEO_ID_REGEX.matches(it) }?.let { return toWatchUrl(it) }
        if (fromUrl.isNotBlank() && VIDEO_ID_REGEX.matches(fromUrl)) {
            return toWatchUrl(fromUrl)
        }
        return fallbackPlaylistUrl
    }
}
