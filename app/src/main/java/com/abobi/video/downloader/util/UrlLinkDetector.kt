package com.abobi.video.downloader.util

/**
 * Classifies pasted/shared URLs so the app can route single videos vs playlists/profiles.
 */
object UrlLinkDetector {

    enum class LinkKind {
        SINGLE_VIDEO,
        PLAYLIST,
        PROFILE,
    }

    data class LinkClassification(
        val kind: LinkKind,
        val platform: DownloadFallback.Platform,
    )

    private val INSTAGRAM_RESERVED = setOf(
        "p", "reel", "reels", "tv", "stories", "explore", "accounts", "direct",
        "about", "legal", "privacy", "terms", "developer", "nametag",
    )

    fun classify(url: String): LinkClassification {
        val trimmed = url.trim()
        val lower = trimmed.lowercase()
        val platform = DownloadFallback.detectPlatform(trimmed)
        return when (platform) {
            DownloadFallback.Platform.YOUTUBE ->
                if (isYoutubePlaylist(trimmed, lower)) {
                    LinkClassification(LinkKind.PLAYLIST, platform)
                } else {
                    LinkClassification(LinkKind.SINGLE_VIDEO, platform)
                }

            DownloadFallback.Platform.TIKTOK ->
                if (isTiktokProfile(lower)) {
                    LinkClassification(LinkKind.PROFILE, platform)
                } else {
                    LinkClassification(LinkKind.SINGLE_VIDEO, platform)
                }

            DownloadFallback.Platform.INSTAGRAM ->
                if (isInstagramProfile(trimmed, lower)) {
                    LinkClassification(LinkKind.PROFILE, platform)
                } else {
                    LinkClassification(LinkKind.SINGLE_VIDEO, platform)
                }

            DownloadFallback.Platform.FACEBOOK ->
                if (isFacebookProfile(lower)) {
                    LinkClassification(LinkKind.PROFILE, platform)
                } else {
                    LinkClassification(LinkKind.SINGLE_VIDEO, platform)
                }

            DownloadFallback.Platform.TWITTER ->
                if (isTwitterProfile(lower)) {
                    LinkClassification(LinkKind.PROFILE, platform)
                } else {
                    LinkClassification(LinkKind.SINGLE_VIDEO, platform)
                }

            DownloadFallback.Platform.OTHER ->
                if (isYoutubePlaylist(trimmed, lower)) {
                    LinkClassification(LinkKind.PLAYLIST, DownloadFallback.Platform.YOUTUBE)
                } else {
                    LinkClassification(LinkKind.SINGLE_VIDEO, platform)
                }

            else -> LinkClassification(LinkKind.SINGLE_VIDEO, platform)
        }
    }

    fun isCollectionUrl(url: String): Boolean =
        classify(url).kind != LinkKind.SINGLE_VIDEO

    /**
     * Detects YouTube playlists the app can expand, including watch URLs with `list=`
     * and Mix links (`RD` + seed video). Watch Later / Liked / unviewable auto-lists
     * are treated as single video.
     */
    private fun isYoutubePlaylist(original: String, lower: String): Boolean {
        if (YoutubeUrlHelper.canFetchAsPlaylist(original)) return true
        // playlist page without a known list id: only if there is no private/auto list
        if (lower.contains("music.youtube.com/playlist") || lower.contains("youtube.com/playlist")) {
            val listId = YoutubeUrlHelper.extractPlaylistId(original)
            if (listId == null) return true
            // playlist?list=RD… without convertible seed must not go through collection fetch
            return YoutubeUrlHelper.canFetchAsPlaylist(original)
        }
        return false
    }

    private fun isTiktokProfile(lower: String): Boolean {
        if ("/video/" in lower || "/photo/" in lower) return false
        if (Regex("tiktok\\.com/t/").containsMatchIn(lower)) return false
        if (Regex("tiktok\\.com/@[\\w.]+/?$").containsMatchIn(lower)) return true
        if (Regex("tiktok\\.com/@[\\w.]+/?\\?").containsMatchIn(lower)) return true
        if ("/user/" in lower && "/video/" !in lower) return true
        return false
    }

    private fun isFacebookProfile(lower: String): Boolean {
        if ("/videos/" in lower || "/watch" in lower || "/reel/" in lower || "/reels/" in lower) return false
        if ("/posts/" in lower || "/photo/" in lower || "/photos/" in lower) return false
        val profile = Regex("facebook\\.com/([A-Za-z0-9._]+)/?(?:\\?.*)?$").find(lower) ?: return false
        val segment = profile.groupValues[1]
        return segment !in setOf("watch", "video", "reel", "reels", "share", "groups", "pages", "events", "gaming")
    }

    private fun isTwitterProfile(lower: String): Boolean {
        if ("/status/" in lower) return false
        if (Regex("(?:twitter|x)\\.com/([A-Za-z0-9_]+)/?(?:\\?.*)?$").containsMatchIn(lower)) {
            val segment = Regex("(?:twitter|x)\\.com/([A-Za-z0-9_]+)").find(lower)?.groupValues?.get(1) ?: return false
            return segment !in setOf("home", "explore", "notifications", "messages", "search", "i", "intent")
        }
        return false
    }

    /**
     * Extracts the handle from an Instagram profile URL, or null when the URL is not a profile.
     * `https://www.instagram.com/caducosilva/` -> `caducosilva`
     */
    fun instagramUsername(url: String): String? {
        val trimmed = url.trim()
        if (!isInstagramProfile(trimmed, trimmed.lowercase())) return null
        return Regex("(?i)instagram\\.com/([A-Za-z0-9._]+)/?(?:\\?.*)?$")
            .find(trimmed.trimEnd('/'))
            ?.groupValues
            ?.get(1)
    }

    /** Story feed URL for an Instagram profile, used to widen a profile investigation. */
    fun instagramStoriesUrl(url: String): String? =
        instagramUsername(url)?.let { "https://www.instagram.com/stories/$it/" }

    private fun isInstagramProfile(original: String, lower: String): Boolean {
        if ("/p/" in lower || "/reel/" in lower || "/reels/" in lower || "/tv/" in lower) return false
        if ("/stories/" in lower || "/explore/" in lower || "/direct/" in lower) return false
        val pathMatch = Regex(
            pattern = "(?i)instagram\\.com/([A-Za-z0-9._]+)/?(?:\\?.*)?$",
        ).find(original.trimEnd('/')) ?: return false
        val segment = pathMatch.groupValues[1].lowercase()
        return segment !in INSTAGRAM_RESERVED
    }
}
