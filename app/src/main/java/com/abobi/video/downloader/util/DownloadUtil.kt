package com.abobi.video.downloader.util

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabase.OPEN_READONLY
import android.media.MediaScannerConnection
import android.media.MediaCodecList
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import androidx.annotation.CheckResult
import com.abobi.video.downloader.App
import com.abobi.video.downloader.App.Companion.audioDownloadDir
import com.abobi.video.downloader.App.Companion.context
import com.abobi.video.downloader.App.Companion.videoDownloadDir
import com.abobi.video.downloader.Downloader
import com.abobi.video.downloader.Downloader.onProcessEnded
import com.abobi.video.downloader.Downloader.onProcessStarted
import com.abobi.video.downloader.Downloader.onTaskEnded
import com.abobi.video.downloader.Downloader.onTaskError
import com.abobi.video.downloader.Downloader.onTaskStarted
import com.abobi.video.downloader.Downloader.toNotificationId
import com.abobi.video.downloader.R
import com.abobi.video.downloader.database.objects.CommandTemplate
import com.abobi.video.downloader.database.objects.DownloadedVideoInfo
import com.abobi.video.downloader.ui.page.settings.network.Cookie
import com.abobi.video.downloader.util.FileUtil.getArchiveFile
import com.abobi.video.downloader.util.FileUtil.getConfigFile
import com.abobi.video.downloader.util.FileUtil.getCookiesFile
import com.abobi.video.downloader.util.FileUtil.getExternalTempDir
import com.abobi.video.downloader.util.FileUtil.getFileName
import com.abobi.video.downloader.util.FileUtil.getSdcardTempDir
import com.abobi.video.downloader.sync.SyncEngine
import com.abobi.video.downloader.util.FileUtil.moveFilesToSdcard
import com.abobi.video.downloader.util.PreferenceUtil.COOKIE_HEADER
import com.abobi.video.downloader.util.PreferenceUtil.getBoolean
import com.abobi.video.downloader.util.PreferenceUtil.getInt
import com.abobi.video.downloader.util.PreferenceUtil.getString
import com.abobi.video.downloader.util.PreferenceUtil.updateBoolean
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale


object DownloadUtil {

    object CookieScheme {
        const val NAME = "name"
        const val VALUE = "value"
        const val SECURE = "is_secure"
        const val EXPIRY = "expires_utc"
        const val HOST = "host_key"
        const val PATH = "path"
    }

    private val jsonFormat = Json {
        ignoreUnknownKeys = true
    }

    private const val TAG = "DownloadUtil"

  /** Best available quality without resolution cap (8K/4K/1440p/1080p), highest FPS and bitrate. */
    const val MAX_VIDEO_QUALITY_SORTER = "res,fps,vbr,abr,quality"

    /**
     * Mid-download name only. Every finished file is renamed to
     * `<uuid>_<yyyyMMddHHmmss>` by [FileUtil.buildUniqueDownloadBaseName].
     */
    const val BASENAME =
        "%(uploader,channel,uploader_id,creator,artist)s_%(title).120B_%(id)s"

    const val EXTENSION = ".%(ext)s"

    private const val ID = "[%(id)s]"

    private const val CLIP_TIMESTAMP = "%(section_start)d-%(section_end)d"

    const val OUTPUT_TEMPLATE_DEFAULT = BASENAME + EXTENSION

    /** Max parallel fragments when aria2c is off — no user-facing cap. */
    private const val MAX_CONCURRENT_FRAGMENTS = 24

    const val OUTPUT_TEMPLATE_ID = "$BASENAME $ID$EXTENSION"

    private const val OUTPUT_TEMPLATE_CLIPS = "$BASENAME [$CLIP_TIMESTAMP]$EXTENSION"

    private const val OUTPUT_TEMPLATE_CHAPTERS =
        "chapter:$BASENAME/%(section_number)d - %(section_title).200B$EXTENSION"

    private const val OUTPUT_TEMPLATE_SPLIT = "$BASENAME/$OUTPUT_TEMPLATE_DEFAULT"

    private const val PLAYLIST_TITLE_SUBDIRECTORY_PREFIX = "%(playlist)s/"

    private const val CROP_ARTWORK_COMMAND =
        """--ppa "ffmpeg: -c:v mjpeg -vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\"""""


    @CheckResult
    fun getPlaylistOrVideoInfo(
        playlistURL: String, downloadPreferences: DownloadPreferences = DownloadPreferences()
    ): Result<YoutubeDLInfo> = YoutubeDL.runCatching {
        ToastUtil.makeToastSuspend(context.getString(R.string.fetching_playlist_info))
        // watch?v=ID&list=PL… must become playlist?list=PL… or yt-dlp may return a single video
        val resolvedUrl = when (DownloadFallback.detectPlatform(playlistURL)) {
            DownloadFallback.Platform.YOUTUBE -> YoutubeUrlHelper.toPlaylistFetchUrl(playlistURL)
            else -> playlistURL
        }
        // Dedicated flat-playlist request. Do NOT reuse youtubeStrategies (android/web
        // player_client + format sorter often collapse a playlist URL into one video).
        val request = buildPlaylistFetchRequest(url = resolvedUrl, preferences = downloadPreferences)
        val raw = YoutubeDL.getInstance().execute(request).out
        val playlistInfo = jsonFormat.decodeFromString<PlaylistResult>(raw)
        val hasEntries = !playlistInfo.entries.isNullOrEmpty()
        val isPlaylist = playlistInfo.type == "playlist" ||
            playlistInfo.type == "multi_video" ||
            hasEntries
        if (!isPlaylist) {
            jsonFormat.decodeFromString<VideoInfo>(raw)
        } else {
            if (playlistInfo.originalUrl.isNullOrBlank() ||
                playlistInfo.originalUrl != playlistURL
            ) {
                playlistInfo.copy(originalUrl = playlistURL)
            } else {
                playlistInfo
            }
        }
    }


    @CheckResult
    suspend fun investigateCollection(
        url: String,
        downloadPreferences: DownloadPreferences = DownloadPreferences(),
    ): Result<CollectionInvestigationResult> = withContext(Dispatchers.IO) {
        val classification = UrlLinkDetector.classify(url)
        val toastRes = when (classification.kind) {
            UrlLinkDetector.LinkKind.PROFILE -> R.string.fetching_profile_info
            UrlLinkDetector.LinkKind.PLAYLIST -> R.string.fetching_playlist_info
            UrlLinkDetector.LinkKind.SINGLE_VIDEO -> R.string.fetching_playlist_info
        }
        ToastUtil.makeToastSuspend(context.getString(toastRes))
        getPlaylistOrVideoInfo(url, downloadPreferences).mapCatching { info ->
            when (info) {
                is PlaylistResult -> {
                    val merged = info.withProfileExtras(url, classification, downloadPreferences)
                    val entries = merged.entries.orEmpty()
                    if (entries.isEmpty()) {
                        throw YoutubeDLException(
                            context.getString(R.string.collection_investigation_empty),
                        )
                    }
                    merged.toInvestigationResult(
                        sourceUrl = url,
                        kind = classification.kind,
                        platform = classification.platform,
                    )
                }

                is VideoInfo -> throw YoutubeDLException(
                    context.getString(R.string.collection_investigation_not_collection),
                )
            }
        }
    }


    /**
     * A bare Instagram profile URL only expands to posts and reels. Stories live behind a
     * separate extractor, so fetch them too and append whatever comes back. Requires the
     * session cookies saved in the app; without them the extra fetch simply yields nothing
     * and the profile result is returned unchanged.
     *
     * Highlights are not enumerable from a profile URL — paste a highlight link directly.
     */
    private fun PlaylistResult.withProfileExtras(
        sourceUrl: String,
        classification: UrlLinkDetector.LinkClassification,
        preferences: DownloadPreferences,
    ): PlaylistResult {
        if (classification.kind != UrlLinkDetector.LinkKind.PROFILE) return this
        if (classification.platform != DownloadFallback.Platform.INSTAGRAM) return this
        val storiesUrl = UrlLinkDetector.instagramStoriesUrl(sourceUrl) ?: return this

        val storyEntries = runCatching {
            val request = buildPlaylistFetchRequest(url = storiesUrl, preferences = preferences)
            val raw = YoutubeDL.getInstance().execute(request).out
            jsonFormat.decodeFromString<PlaylistResult>(raw).entries.orEmpty()
        }.onFailure {
            Log.d(TAG, "withProfileExtras: no stories for $storiesUrl (${it.message})")
        }.getOrDefault(emptyList())

        if (storyEntries.isEmpty()) return this

        val known = entries.orEmpty().mapNotNullTo(mutableSetOf()) { it.id ?: it.url }
        val fresh = storyEntries.filter { (it.id ?: it.url)?.let { key -> key !in known } ?: true }
        Log.d(TAG, "withProfileExtras: +${fresh.size} stories merged into profile listing")
        return copy(entries = entries.orEmpty() + fresh)
    }

    @CheckResult
    private fun buildPlaylistFetchRequest(
        url: String,
        preferences: DownloadPreferences,
    ): YoutubeDLRequest = YoutubeDLRequest(url).apply {
        // Required for watch?v=…&list=… so yt-dlp expands the playlist, not only the video
        addOption("--yes-playlist")
        addOption("--flat-playlist")
        addOption("--dump-single-json")
        addOption("--ignore-no-formats-error")
        addOption("-o", BASENAME)
        addOption("-R", "2")
        addOption("--socket-timeout", "15")
        // Mix lists can be hundreds of items; cap for mobile stability
        if (YoutubeUrlHelper.isMixUrl(url)) {
            addOption("--playlist-end", YoutubeUrlHelper.MIX_PLAYLIST_END)
        }
        if (preferences.proxy) {
            enableProxy(preferences.proxyUrl)
        }
        // Prefer cookies when present (private / members playlists)
        runCatching {
            val cookiesFile = CookieHelper.cookiesFileForUrl(url) ?: context.getCookiesFile()
            if (cookiesFile.exists() && cookiesFile.length() > 50) {
                addOption("--cookies", cookiesFile.absolutePath)
            }
        }
    }


    @CheckResult
    private fun buildFetchInfoRequest(
        url: String,
        preferences: DownloadPreferences,
        playlistItem: Int = 0,
        skipFormatSorter: Boolean = false,
    ): YoutubeDLRequest = YoutubeDLRequest(url).apply {
        addOption("-o", BASENAME)
        if (preferences.extractAudio) {
            addOption("-x")
        }
        if (!skipFormatSorter) {
            applyFormatSorter(preferences, preferences.toFormatSorter())
        }
        if (preferences.proxy) {
            enableProxy(preferences.proxyUrl)
        }
        if (preferences.autoSubtitle) {
            addOption("--write-auto-subs")
            if (!preferences.autoTranslatedSubtitles) {
                addOption("--extractor-args", "youtube:skip=translated_subs")
            }
        }
        if (playlistItem != 0) {
            // Never combine --playlist-items with --no-playlist: yt-dlp then returns
            // playlist JSON (not VideoInfo) and the app crashes / downloads nothing useful.
            addOption("--playlist-items", playlistItem)
            addOption("--yes-playlist")
            addOption("--dump-json")
        } else {
            addOption("--dump-single-json")
            addOption("--no-playlist")
        }
        addOption("-R", "1")
        addOption("--socket-timeout", "5")
    }


    @CheckResult
    private fun executeFetchInfo(
        url: String,
        preferences: DownloadPreferences,
        playlistItem: Int = 0,
        processId: String? = null,
    ): Result<VideoInfo> {
        val normalizedUrl = CookieHelper.normalizeDownloadUrl(url)
        if (DownloadFallback.detectPlatform(normalizedUrl) == DownloadFallback.Platform.INSTAGRAM) {
            CookieHelper.refreshCookiesForSite(normalizedUrl)
                .onFailure { Log.w(TAG, "Instagram cookie refresh failed: ${it.message}") }
        }
        val platform = DownloadFallback.detectPlatform(normalizedUrl)
        val strategies = DownloadFallback.strategiesFor(
            platform, DownloadFallback.Phase.FETCH_INFO, preferences, normalizedUrl,
        )
        val ytdlpResult = DownloadFallback.executeWithFallbacks(
            url = normalizedUrl,
            platform = platform,
            phase = DownloadFallback.Phase.FETCH_INFO,
            preferences = preferences,
            strategies = strategies,
            buildRequest = { effectiveUrl, strategy ->
                buildFetchInfoRequest(
                    url = effectiveUrl,
                    preferences = preferences,
                    playlistItem = playlistItem,
                    skipFormatSorter = strategy.skipFormatSorter,
                )
            },
            processId = processId,
        ).mapCatching { response ->
            val info = jsonFormat.decodeFromString<VideoInfo>(response.out)
            if (info.type == "playlist") {
                throw YoutubeDLException(
                    context.getString(R.string.collection_investigation_not_collection),
                )
            }
            info
        }
        if (ytdlpResult.isSuccess || ytdlpResult.exceptionOrNull() is YoutubeDL.CanceledException) return ytdlpResult
        return when (platform) {
            DownloadFallback.Platform.TIKTOK ->
                PlatformAlternativeDownloader.fetchTikTok(url, preferences.extractAudio)
                    .map { PlatformAlternativeDownloader.toVideoInfo(it, preferences.extractAudio) }
                    .onFailure { Log.w(TAG, "TikTok mirror fallback failed: ${it.message}") }
                    .recoverCatching { ytdlpResult.getOrThrow() }
            DownloadFallback.Platform.INSTAGRAM ->
                PlatformAlternativeDownloader.fetchInstagram(normalizedUrl, preferences.extractAudio)
                    .map { PlatformAlternativeDownloader.toVideoInfo(it, preferences.extractAudio) }
                    .onFailure { Log.w(TAG, "Instagram mirror fallback failed: ${it.message}") }
                    .recoverCatching { ytdlpResult.getOrThrow() }
            else -> ytdlpResult
        }
    }


    @CheckResult
    fun fetchVideoInfoFromUrl(
        url: String, playlistItem: Int = 0,
        preferences: DownloadPreferences = DownloadPreferences(),
        processId: String? = null,
    ): Result<VideoInfo> = with(preferences.withAbobiFixedFormats()) {
        // Link do Spotify: o audio de la e protegido por DRM. Lemos os metadados oficiais
        // e baixamos a faixa equivalente do YouTube, com as tags do Spotify.
        val targetUrl = if (SpotifyResolver.isSpotifyUrl(url)) {
            runCatching { SpotifyResolver.resolveSingle(url) }.getOrNull()
                ?: return@with Result.failure<VideoInfo>(
                    Throwable(context.getString(R.string.download_error_spotify))
                )
        } else {
            url
        }
        executeFetchInfo(url = targetUrl, preferences = this, playlistItem = playlistItem, processId = processId)
    }

    data class DownloadPreferences(
        val extractAudio: Boolean = PreferenceUtil.getValue(EXTRACT_AUDIO),
        val createThumbnail: Boolean = PreferenceUtil.getValue(THUMBNAIL),
        val downloadPlaylist: Boolean = PreferenceUtil.getValue(PLAYLIST),
        val subdirectoryExtractor: Boolean = false,
        val subdirectoryPlaylistTitle: Boolean = false,
        val commandDirectory: String = COMMAND_DIRECTORY.getString(),
        val downloadSubtitle: Boolean = PreferenceUtil.getValue(SUBTITLE),
        val embedSubtitle: Boolean = EMBED_SUBTITLE.getBoolean(),
        val keepSubtitle: Boolean = KEEP_SUBTITLE_FILES.getBoolean(),
        val subtitleLanguage: String = SUBTITLE_LANGUAGE.getString(),
        val autoSubtitle: Boolean = PreferenceUtil.getValue(AUTO_SUBTITLE),
        val autoTranslatedSubtitles: Boolean = AUTO_TRANSLATED_SUBTITLES.getBoolean(),
        val convertSubtitle: Int = CONVERT_SUBTITLE.getInt(),
        val concurrentFragments: Int = MAX_CONCURRENT_FRAGMENTS,
        val sponsorBlock: Boolean = PreferenceUtil.getValue(SPONSORBLOCK),
        val sponsorBlockCategory: String = PreferenceUtil.getSponsorBlockCategories(),
        val cookies: Boolean = CookieHelper.cookiesFileAvailable(),
        val aria2c: Boolean = PreferenceUtil.getValue(ARIA2C),
        val audioFormat: Int = M4A,
        val audioQuality: Int = NOT_SPECIFIED,
        val convertAudio: Boolean = false,
        val formatSorting: Boolean = false,
        val sortingFields: String = "",
        val audioConvertFormat: Int = CONVERT_MP3,
        val videoFormat: Int = FORMAT_COMPATIBILITY,
        val formatIdString: String = "",
        val videoResolution: Int = NOT_SPECIFIED,
        val privateMode: Boolean = PreferenceUtil.getValue(PRIVATE_MODE),
        val rateLimit: Boolean = false,
        val maxDownloadRate: String = "",
        val privateDirectory: Boolean = false,
        val cropArtwork: Boolean = PreferenceUtil.getValue(CROP_ARTWORK),
        val sdcard: Boolean = false,
        val sdcardUri: String = SDCARD_URI.getString(),
        val embedThumbnail: Boolean = EMBED_THUMBNAIL.getBoolean(),
        val videoClips: List<VideoClip> = emptyList(),
        val splitByChapter: Boolean = false,
        val debug: Boolean = DEBUG.getBoolean(),
        val proxy: Boolean = false,
        val proxyUrl: String = "",
        val newTitle: String = "",
        val userAgentString: String = USER_AGENT_STRING.run {
            if (USER_AGENT.getBoolean()) getString() else ""
        },
        val outputTemplate: String = OUTPUT_TEMPLATE_DEFAULT,
        val useDownloadArchive: Boolean = false,
        val queueItem: Boolean = false,
        val singleItem: Boolean = false,
        val previousMp3: String? = null,
        val spotify: SpotifyResolver.Track? = null,
        val embedMetadata: Boolean = EMBED_METADATA.getBoolean(),
        val supportAv1HardwareDecoding: Boolean = checkIfAv1HardwareAccelerated(),
        val mergeAudioStream: Boolean = false,
        val mergeToMkv: Boolean = (downloadSubtitle && embedSubtitle) || MERGE_OUTPUT_MKV.getBoolean(),
    ) {
        fun withAbobiFixedFormats(): DownloadPreferences = copy(
            // Audio: always convert to MP3 at the best available quality (--audio-quality 0).
            audioFormat = M4A,
            audioConvertFormat = CONVERT_MP3,
            convertAudio = extractAudio,
            audioQuality = NOT_SPECIFIED,
            // Video: maximum available resolution (4K/1440p/1080p+), highest FPS and bitrate.
            videoFormat = FORMAT_QUALITY,
            formatSorting = false,
            sortingFields = "",
            videoResolution = NOT_SPECIFIED,
            rateLimit = false,
            maxDownloadRate = "",
            concurrentFragments = MAX_CONCURRENT_FRAGMENTS,
            proxy = false,
            proxyUrl = "",
            mergeToMkv = false,
            // Always flat: VideoDownloader/video or .../audio only (no channel/playlist folders)
            subdirectoryExtractor = false,
            subdirectoryPlaylistTitle = false,
            outputTemplate = OUTPUT_TEMPLATE_DEFAULT,
            // Nada disso é ajustável: ignora o que versões antigas deixaram salvo.
            sponsorBlock = true,
            sponsorBlockCategory = "sponsor,selfpromo,intro",
            createThumbnail = false,
            downloadSubtitle = false,
            embedSubtitle = false,
            autoSubtitle = false,
            embedThumbnail = true,
            embedMetadata = true,
            cropArtwork = false,
            privateMode = false,
            sdcard = false,
            splitByChapter = false,
            userAgentString = "",
        )

        companion object {
            fun forQuickDownload(extractAudio: Boolean): DownloadPreferences =
                DownloadPreferences(extractAudio = extractAudio).withAbobiFixedFormats().copy(
                    createThumbnail = false,
                    debug = false,
                    mergeToMkv = false,
                )
        }
    }

    private fun YoutubeDLRequest.enableCookies(
        url: String,
        userAgentString: String,
    ): YoutubeDLRequest {
        val cookiesFile = CookieHelper.cookiesFileForUrl(url) ?: context.getCookiesFile()
        return this.addOption("--cookies", cookiesFile.absolutePath).apply {
            val ua = userAgentString.ifEmpty { DownloadFallback.MOBILE_UA }
            addOption("--add-header", "User-Agent:$ua")
        }
    }

    private fun YoutubeDLRequest.enableProxy(proxyUrl: String): YoutubeDLRequest =
        this.addOption("--proxy", proxyUrl)

    private fun YoutubeDLRequest.useDownloadArchive(): YoutubeDLRequest =
        this.addOption("--download-archive", context.getArchiveFile().absolutePath)


    @CheckResult
    fun getCookieListFromDatabase(): Result<List<Cookie>> = runCatching {
        CookieManager.getInstance().run {
            if (!hasCookies()) throw Exception("There is no cookies in the database!")
            flush()
        }
        SQLiteDatabase.openDatabase(
            "/data/data/${context.packageName}/app_webview/Default/Cookies", null, OPEN_READONLY
        ).run {
            val projection = arrayOf(
                CookieScheme.HOST,
                CookieScheme.EXPIRY,
                CookieScheme.PATH,
                CookieScheme.NAME,
                CookieScheme.VALUE,
                CookieScheme.SECURE
            )
            val cookieList = mutableListOf<Cookie>()
            query(
                "cookies", projection, null, null, null, null, null
            ).run {
                while (moveToNext()) {
                    val expiry = getLong(getColumnIndexOrThrow(CookieScheme.EXPIRY))
                    val name = getString(getColumnIndexOrThrow(CookieScheme.NAME))
                    val value = getString(getColumnIndexOrThrow(CookieScheme.VALUE))
                    val path = getString(getColumnIndexOrThrow(CookieScheme.PATH))
                    val secure = getLong(getColumnIndexOrThrow(CookieScheme.SECURE)) == 1L
                    val hostKey = getString(getColumnIndexOrThrow(CookieScheme.HOST))

                    val host = if (hostKey[0] != '.') ".$hostKey" else hostKey
                    cookieList.add(
                        Cookie(
                            domain = host,
                            name = name,
                            value = value,
                            path = path,
                            secure = secure,
                            expiry = expiry
                        )
                    )
                }
                close()
            }
            close()
            cookieList
        }
    }

    fun List<Cookie>.toCookiesFileContent(): String =
        this.fold(StringBuilder(COOKIE_HEADER)) { acc, cookie ->
            acc.append(cookie.toNetscapeCookieString()).append("\n")
        }.toString()

    fun getCookiesContentFromDatabase(): Result<String> = getCookieListFromDatabase().mapCatching {
        it.toCookiesFileContent()
    }

    private fun YoutubeDLRequest.enableAria2c(): YoutubeDLRequest =
        this.addOption("--downloader", "libaria2c.so")
            .addOption("--external-downloader-args", "aria2c:\"--summary-interval=1\"")

    private fun executeDownloadWithAria2cFallback(
        url: String,
        platform: DownloadFallback.Platform,
        downloadPreferences: DownloadPreferences,
        strategies: List<DownloadFallback.Strategy>,
        buildRequest: (effectiveUrl: String, strategy: DownloadFallback.Strategy) -> YoutubeDLRequest,
        processId: String,
        progressCallback: ((Float, Long, String) -> Unit)?,
    ): Result<YoutubeDLResponse> {
        val firstAttempt = DownloadFallback.executeWithFallbacks(
            url = url,
            platform = platform,
            phase = DownloadFallback.Phase.DOWNLOAD,
            preferences = downloadPreferences,
            strategies = strategies,
            buildRequest = buildRequest,
            processId = processId,
            progressCallback = progressCallback,
        )
        if (firstAttempt.isSuccess || !downloadPreferences.aria2c) {
            return firstAttempt
        }
        Log.w(
            TAG,
            "aria2c download failed, retrying with native yt-dlp downloader: ${firstAttempt.exceptionOrNull()?.message}",
        )
        return DownloadFallback.executeWithFallbacks(
            url = url,
            platform = platform,
            phase = DownloadFallback.Phase.DOWNLOAD,
            preferences = downloadPreferences.copy(aria2c = false),
            strategies = strategies,
            buildRequest = buildRequest,
            processId = processId,
            progressCallback = progressCallback,
        )
    }

    internal fun YoutubeDLRequest.addOptionsForVideoDownloads(
        downloadPreferences: DownloadPreferences,
        skipFormatSorter: Boolean = false,
    ): YoutubeDLRequest = this.apply {
        downloadPreferences.run {
            addOption("--add-metadata")
            addOption("--no-embed-info-json")
            if (formatIdString.isNotEmpty()) {
                addOption("-f", formatIdString)
                if (mergeAudioStream) {
                    addOption("--audio-multistreams")
                }
            } else {
                addOption("-f", PreferredAudioFormat.video)
                if (!skipFormatSorter) {
                    applyFormatSorter(this, toFormatSorter())
                }
            }
            if (downloadSubtitle) {
                if (autoSubtitle) {
                    addOption("--write-auto-subs")
                    if (!autoTranslatedSubtitles) {
                        addOption("--extractor-args", "youtube:skip=translated_subs")
                    }
                }
                subtitleLanguage.takeIf { it.isNotEmpty() }?.let { addOption("--sub-langs", it) }
                if (embedSubtitle) {
                    addOption("--embed-subs")
                    if (keepSubtitle) {
                        addOption("--write-subs")
                    }
                } else {
                    addOption("--write-subs")
                }
                when (convertSubtitle) {
                    CONVERT_ASS -> addOption("--convert-subs", "ass")
                    CONVERT_SRT -> addOption("--convert-subs", "srt")
                    CONVERT_VTT -> addOption("--convert-subs", "vtt")
                    CONVERT_LRC -> addOption("--convert-subs", "lrc")
                    else -> {}
                }
            }
            if (mergeToMkv) {
                addOption("--remux-video", "mkv")
                addOption("--merge-output-format", "mkv")
            } else {
                // Remux lossless without re-encoding video so 4K/1440p/1080p60 keeps 100% original quality.
                addOption("--merge-output-format", "mp4")
            }
            if (embedThumbnail) {
                addOption("--embed-thumbnail")
            }
            if (videoClips.isEmpty()) addOption("--embed-chapters")
        }
    }


    @CheckResult
    private fun DownloadPreferences.toAudioFormatSorter(): String = this.run {
        val format = when (audioFormat) {
            M4A -> "acodec:aac"
            OPUS -> "acodec:opus"
            else -> ""
        }
        // Always pick the best available audio — no manual bitrate cap.
        return@run connectWithDelimiter(format, "", delimiter = ",")
    }

    @CheckResult
    private fun DownloadPreferences.toVideoFormatSorter(): String = this.run {
        val codecPreference = when (videoFormat) {
            FORMAT_COMPATIBILITY -> "vcodec:h264,ext"
            FORMAT_QUALITY -> if (supportAv1HardwareDecoding) {
                "vcodec:av01,vcodec:vp9.2"
            } else {
                "vcodec:vp9.2,vcodec:h264"
            }

            else -> ""
        }
        // Always prioritize highest resolution and FPS first (no 1080p cap), then codec preference.
        return@run connectWithDelimiter(MAX_VIDEO_QUALITY_SORTER, codecPreference, delimiter = ",")
    }

    private fun YoutubeDLRequest.applyFormatSorter(
        preferences: DownloadPreferences, sorter: String
    ) = preferences.run {
        if (formatSorting && sortingFields.isNotEmpty()) addOption("-S", sortingFields)
        else if (sorter.isNotEmpty()) addOption("-S", sorter) else {
        }
    }

    @CheckResult
    fun DownloadPreferences.toFormatSorter(): String = connectWithDelimiter(
        this.toVideoFormatSorter(), this.toAudioFormatSorter(), delimiter = ","
    )

    private fun YoutubeDLRequest.addOptionsForAudioDownloads(
        id: String, preferences: DownloadPreferences, playlistUrl: String
    ): YoutubeDLRequest = this.apply {
        with(preferences) {
            addOption("-x")
            if (downloadSubtitle) {
                addOption("--write-subs")

                if (autoSubtitle) {
                    addOption("--write-auto-subs")
                    if (!autoTranslatedSubtitles) {
                        addOption("--extractor-args", "youtube:skip=translated_subs")
                    }
                }
                subtitleLanguage.takeIf { it.isNotEmpty() }?.let { addOption("--sub-langs", it) }
                when (convertSubtitle) {
                    CONVERT_ASS -> addOption("--convert-subs", "ass")
                    CONVERT_SRT -> addOption("--convert-subs", "srt")
                    CONVERT_VTT -> addOption("--convert-subs", "vtt")
                    CONVERT_LRC -> addOption("--convert-subs", "lrc")
                    else -> {}
                }
            }
            if (formatIdString.isNotEmpty()) {
                addOption("-f", formatIdString)
                if (mergeAudioStream) {
                    addOption("--audio-multistreams")
                }
            } else {
                addOption("-f", PreferredAudioFormat.audio)
                if (convertAudio) {
                    when (audioConvertFormat) {
                        CONVERT_MP3 -> {
                            addOption("--audio-format", "mp3")
                            addOption("--audio-quality", "0")
                        }

                        CONVERT_M4A -> {
                            addOption("--audio-format", "m4a")
                            addOption("--audio-quality", "0")
                        }
                    }
                } else {
                    applyFormatSorter(preferences, toAudioFormatSorter())
                }
            }

            if (embedMetadata) {
                addOption("--embed-metadata")
                addOption("--embed-thumbnail")
                addOption("--convert-thumbnails", "jpg")

                if (cropArtwork) {
                    val configFile = context.getConfigFile(id)
                    FileUtil.writeContentToFile(CROP_ARTWORK_COMMAND, configFile)
                    addOption("--config", configFile.absolutePath)
                }
            }
            addOption("--parse-metadata", "%(release_year,upload_date)s:%(meta_date)s")

            if (playlistUrl.isNotEmpty()) {
                addOption("--parse-metadata", "%(album,playlist,title)s:%(meta_album)s")
                addOption(
                    "--parse-metadata", "%(track_number,playlist_index)d:%(meta_track)s"
                )
            } else {
                addOption("--parse-metadata", "%(album,title)s:%(meta_album)s")
            }
        }


    }

    /**
     * Ponto único de saída de todos os downloads do app (WebUI, fila nativa, playlists, links
     * rápidos e espelhos de TikTok/Instagram). Ao terminar com sucesso, entrega os arquivos à
     * fila de envio ao servidor doméstico. A fila decide sozinha se está ativa; qualquer falha
     * dela fica isolada aqui e nunca afeta o resultado do download.
     */
    @CheckResult
    fun downloadVideo(
        videoInfo: VideoInfo? = null,
        playlistUrl: String = "",
        playlistItem: Int = 0,
        taskId: String,
        downloadPreferences: DownloadPreferences,
        progressCallback: ((Float, Long, String) -> Unit)?
    ): Result<List<String>> {
        val result = downloadVideoLocal(
            videoInfo, playlistUrl, playlistItem, taskId, downloadPreferences, progressCallback,
        )
        result.onSuccess { paths ->
            runCatching {
                val spotify = SpotifyResolver.trackFor(videoInfo?.originalUrl ?: videoInfo?.webpageUrl) != null
                val audio = downloadPreferences.extractAudio || spotify || videoInfo?.vcodec == "none"
                SyncEngine.onDownloadFinished(paths, audio = audio, privateMode = downloadPreferences.privateMode)
            }.onFailure { Log.w(TAG, "fila de envio ao servidor: ${it.message}") }
        }
        return result
    }

    @CheckResult
    private fun downloadVideoLocal(
        videoInfo: VideoInfo? = null,
        playlistUrl: String = "",
        playlistItem: Int = 0,
        taskId: String,
        downloadPreferences: DownloadPreferences,
        progressCallback: ((Float, Long, String) -> Unit)?
    ): Result<List<String>> {
        if (videoInfo == null) return Result.failure(Throwable(context.getString(R.string.fetch_info_error_msg)))

        val spotifyTrack = if (downloadPreferences.queueItem) downloadPreferences.spotify else SpotifyResolver.trackFor(videoInfo.originalUrl ?: videoInfo.webpageUrl)
        val effectivePreferences = downloadPreferences.withAbobiFixedFormats().let { prefs ->
            // Faixa vinda do Spotify sempre vira audio e usa o nome "Artista - Faixa".
            if (spotifyTrack != null) {
                prefs.copy(extractAudio = true, newTitle = spotifyTrack.displayName)
            } else {
                prefs
            }
        }
        with(effectivePreferences) {
            if (PlatformAlternativeDownloader.isAlternativeVideoInfo(videoInfo)) {
                val mirrorDownloadPath = buildString {
                    if (extractAudio || (videoInfo.vcodec == "none")) {
                        append(if (privateDirectory) App.privateDownloadDir else audioDownloadDir)
                    } else {
                        append(if (privateDirectory) App.privateDownloadDir else videoDownloadDir)
                    }
                }
                return PlatformAlternativeDownloader.downloadFromVideoInfo(
                    videoInfo = videoInfo,
                    downloadPath = mirrorDownloadPath,
                    preferences = downloadPreferences,
                    progressCallback = progressCallback,
                )
            }

            val url = CookieHelper.normalizeDownloadUrl(
                playlistUrl.ifEmpty {
                    videoInfo.originalUrl ?: videoInfo.webpageUrl ?: return Result.failure(
                        Throwable(
                            context.getString(R.string.fetch_info_error_msg)
                        )
                    )
                },
            )
            if (useDownloadArchive) {
                val archiveFile = context.getArchiveFile()
                val archiveFileContent = archiveFile.readText()
                if (archiveFileContent.contains("${videoInfo.extractor} ${videoInfo.id}")) {
                    return Result.failure(YoutubeDLException(context.getString(R.string.download_archive_error)))
                }
            }

            val downloadPath = buildString {
                if (extractAudio || (videoInfo.vcodec == "none")) {
                    append(if (privateDirectory) App.privateDownloadDir else audioDownloadDir)
                } else {
                    append(if (privateDirectory) App.privateDownloadDir else videoDownloadDir)
                }
            }

            // Android 16 (API 36)+: FUSE blocks rename() for FFmpeg merge output files in shared
            // storage. Route yt-dlp output to app-private cache where all file ops work freely,
            // then copy finished files to the public Downloads destination.
            val privateTmpDir: File? = if (queueItem) {
                File(context.externalCacheDir ?: context.cacheDir, "job-" + java.util.UUID.randomUUID()).apply {
                    check(mkdirs())
                }
            } else if (Build.VERSION.SDK_INT >= 36 && !sdcard && !privateDirectory) {
                (context.getExternalCacheDir() ?: context.cacheDir)
                    .resolve("ytdlp/${videoInfo.id}")
                    .apply { mkdirs() }
            } else null

            val outputTemplateResolved =
                if (splitByChapter) {
                    // Keep chapters as separate files, but never nest under title/playlist folders
                    OUTPUT_TEMPLATE_DEFAULT
                } else if (videoClips.isEmpty()) {
                    // Strip any accidental path separators from custom templates
                    outputTemplate.substringAfterLast('/').ifBlank { OUTPUT_TEMPLATE_DEFAULT }
                } else {
                    OUTPUT_TEMPLATE_CLIPS.substringAfterLast('/')
                }

            fun buildDownloadRequest(
                effectiveUrl: String,
                strategy: DownloadFallback.Strategy,
                useSponsorBlock: Boolean = sponsorBlock,
            ): YoutubeDLRequest = YoutubeDLRequest(effectiveUrl).apply {
                addOption("--no-mtime")
                if (proxy) {
                    enableProxy(proxyUrl)
                }
                if (debug) {
                    addOption("-v")
                }
                if (useDownloadArchive) {
                    useDownloadArchive()
                }
                if (rateLimit && maxDownloadRate.isNumberInRange(1, 1000000)) {
                    addOption("-r", "${maxDownloadRate}K")
                }
                if (playlistItem != 0 && downloadPlaylist) {
                    addOption("--playlist-items", playlistItem)
                    addOption("--yes-playlist")
                } else {
                    addOption("--no-playlist")
                }
                val isTikTok = DownloadFallback.detectPlatform(effectiveUrl) == DownloadFallback.Platform.TIKTOK
                if (aria2c && !isTikTok) {
                    enableAria2c()
                } else if (concurrentFragments > 1 && !isTikTok) {
                    addOption("--concurrent-fragments", concurrentFragments)
                }
                if (extractAudio || (videoInfo.vcodec == "none")) {
                    addOptionsForAudioDownloads(
                        id = videoInfo.id,
                        preferences = effectivePreferences.copy(convertAudio = true),
                        playlistUrl = playlistUrl,
                    )
                } else {
                    addOptionsForVideoDownloads(
                        downloadPreferences,
                        skipFormatSorter = strategy.skipFormatSorter && !queueItem,
                    )
                }
                if (useSponsorBlock && DownloadFallback.detectPlatform(effectiveUrl) == DownloadFallback.Platform.YOUTUBE) {
                    addOption("--sponsorblock-remove", sponsorBlockCategory)
                }
                if (createThumbnail) {
                    addOption("--write-thumbnail")
                    addOption("--convert-thumbnails", "png")
                }
                if (sdcard) {
                    addOption("-P", context.getSdcardTempDir(videoInfo.id).absolutePath)
                } else {
                    addOption("-P", privateTmpDir?.absolutePath ?: downloadPath)
                }
                videoClips.forEach {
                    addOption(
                        "--download-sections",
                        "*%d-%d".format(locale = Locale.US, it.start, it.end),
                    )
                }
                if (newTitle.isNotEmpty()) {
                    addCommands(listOf("--replace-in-metadata", "title", ".+", newTitle))
                }
                if (Build.VERSION.SDK_INT > 23 && !sdcard && privateTmpDir == null) {
                    addOption("-P", "temp:" + getExternalTempDir())
                }
                if (splitByChapter) {
                    addOption("-o", OUTPUT_TEMPLATE_DEFAULT)
                    addOption("--split-chapters")
                }
                addOption("-o", outputTemplateResolved)
                if (spotifyTrack != null) {
                    addOption("--postprocessor-args", SpotifyResolver.metadataArgs(spotifyTrack))
                }
            }

            val platform = DownloadFallback.detectPlatform(url)
            if (platform == DownloadFallback.Platform.INSTAGRAM) {
                CookieHelper.refreshCookiesForSite(url)
                    .onFailure { Log.w(TAG, "Instagram cookie refresh failed: ${it.message}") }
            }
            val strategies = DownloadFallback.strategiesFor(
                platform, DownloadFallback.Phase.DOWNLOAD, downloadPreferences, url,
            )

            var ytdlpResult = executeDownloadWithAria2cFallback(
                url = url,
                platform = platform,
                downloadPreferences = downloadPreferences,
                strategies = strategies,
                buildRequest = { target, strategy -> buildDownloadRequest(target, strategy) },
                processId = taskId,
                progressCallback = progressCallback,
            )
            if (sponsorBlock && ytdlpResult.exceptionOrNull()?.message?.contains("SponsorBlock API", true) == true) {
                ytdlpResult = executeDownloadWithAria2cFallback(
                    url = url,
                    platform = platform,
                    downloadPreferences = downloadPreferences,
                    strategies = strategies,
                    buildRequest = { target, strategy -> buildDownloadRequest(target, strategy, false) },
                    processId = taskId,
                    progressCallback = progressCallback,
                )
            }
            if (ytdlpResult.isFailure && ytdlpResult.exceptionOrNull() !is YoutubeDL.CanceledException && (platform == DownloadFallback.Platform.INSTAGRAM || platform == DownloadFallback.Platform.TIKTOK)) {
                Log.w(
                    TAG,
                    "$platform yt-dlp download failed, trying mirror: ${ytdlpResult.exceptionOrNull()?.message}",
                )
                val mirrorPath =
                    if (privateDirectory) App.privateDownloadDir
                    else if (extractAudio || (videoInfo.vcodec == "none")) audioDownloadDir
                    else videoDownloadDir

                val mirrorResult = when (platform) {
                    DownloadFallback.Platform.TIKTOK ->
                        PlatformAlternativeDownloader.fetchTikTok(url, extractAudio)
                            .map { PlatformAlternativeDownloader.toVideoInfo(it, extractAudio) }
                    DownloadFallback.Platform.INSTAGRAM ->
                        if (!extractAudio) {
                            PlatformAlternativeDownloader.fetchInstagram(url, extractAudio = false)
                                .map { PlatformAlternativeDownloader.toVideoInfo(it, extractAudio = false) }
                        } else {
                            Result.failure(java.io.IOException("Instagram audio-only not supported via mirror"))
                        }
                    else -> Result.failure(java.io.IOException("No mirror for $platform"))
                }

                mirrorResult.fold(
                    onSuccess = { mirrorVideoInfo ->
                        privateTmpDir?.deleteRecursively()
                        return PlatformAlternativeDownloader.downloadFromVideoInfo(
                            videoInfo = mirrorVideoInfo,
                            downloadPath = mirrorPath,
                            preferences = downloadPreferences,
                            progressCallback = progressCallback,
                        )
                    },
                    onFailure = {
                        Log.w(TAG, "$platform mirror download failed: ${it.message}")
                    },
                )
            }

            if (queueItem && privateTmpDir != null) {
                return runCatching {
                    try {
                        ytdlpResult.getOrThrow()
                        val media = privateTmpDir.walkTopDown().filter {
                            it.isFile && it.length() > 0 && if (extractAudio || videoInfo.vcodec == "none") it.extension == "mp3"
                            else it.extension.lowercase() in setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "flv", "avi", "ts")
                        }.maxByOrNull { it.length() } ?: error("Arquivo final não encontrado")
                        val saved = MediaOutput.publish(
                            media, File(downloadPath), FileUtil.sanitizeFilenamePart(outputName(this, videoInfo)),
                            previousMp3?.let { File(it) }, singleItem
                        )
                        MediaScannerConnection.scanFile(context, arrayOf(saved.path), null, null)
                        listOf(saved.absolutePath)
                    } finally {
                        privateTmpDir.deleteRecursively()
                    }
                }
            }

            // Android 16+: copy completed files from private cache to the public download dir,
            // then delete the cache regardless of outcome to avoid stale storage.
            // Always flatten into video/ or audio/ root (no nested channel/playlist folders).
            if (privateTmpDir != null) {
                if (ytdlpResult.isSuccess) {
                    val destDir = File(downloadPath).also { it.mkdirs() }
                    privateTmpDir.walkTopDown()
                        .filter { it.isFile && !it.name.startsWith(".") }
                        .forEach { f ->
                            val dest = File(destDir, f.name)
                            runCatching { f.copyTo(dest, overwrite = true) }
                                .onFailure { e ->
                                    Log.w(TAG, "Cache→Downloads copy failed ${f.name}: ${e.message}")
                                }
                        }
                }
                privateTmpDir.deleteRecursively()
            }

            ytdlpResult.onFailure { th ->
                return if (sponsorBlock && th.message?.contains("Unable to communicate with SponsorBlock API") == true) {
                    th.printStackTrace()
                    onFinishDownloading(
                        preferences = this,
                        videoInfo = videoInfo,
                        downloadPath = downloadPath,
                        sdcardUri = sdcardUri,
                    )
                } else Result.failure(th)
            }.getOrThrow()

            return onFinishDownloading(
                preferences = this,
                videoInfo = videoInfo,
                downloadPath = downloadPath,
                sdcardUri = sdcardUri,
            )
        }
    }

    private fun outputName(preferences: DownloadPreferences, videoInfo: VideoInfo): String {
        return FileUtil.buildDownloadBaseName(
            webpageUrl = videoInfo.webpageUrl,
            extractorKey = videoInfo.extractorKey.ifBlank { videoInfo.extractor },
            // titulo forcado (ex: faixa do Spotify) ja traz o artista: nao repete o canal
            uploader = if (preferences.newTitle.isNotEmpty()) null
            else videoInfo.uploader ?: videoInfo.channel ?: videoInfo.uploaderId,
            title = preferences.newTitle.ifEmpty {
                videoInfo.fulltitle?.takeIf { it.isNotBlank() } ?: videoInfo.title
            },
        )

    }

    private fun onFinishDownloading(
        preferences: DownloadPreferences,
        videoInfo: VideoInfo,
        downloadPath: String,
        sdcardUri: String
    ): Result<List<String>> = preferences.run {
        // YouTube / YouTube Music keep the real track name; everything else gets an opaque name.
        val uniqueBaseName = outputName(preferences, videoInfo)
        Log.d(TAG, "onFinishDownloading: $uniqueBaseName privateMode=$privateMode")

        fun finishWithPaths(paths: List<String>): Result<List<String>> {
            if (!paths.any { path -> File(path).exists() && File(path).length() > 0L }) {
                return Result.failure(
                    YoutubeDLException(context.getString(R.string.download_file_not_found))
                )
            }
            // Nada de historico: o app nao guarda registro do que foi baixado.
            // O arquivo em disco e o unico vestigio, e o nome dele e opaco.
            return Result.success(paths)
        }

        if (sdcard) {
            return moveFilesToSdcard(
                sdcardUri = sdcardUri, tempPath = context.getSdcardTempDir(videoInfo.id)
            ).fold(
                onSuccess = { finishWithPaths(it) },
                onFailure = { Result.failure(it) },
            )
        }

        val paths = FileUtil.finalizeDownloadFilenames(
            directory = downloadPath,
            baseName = uniqueBaseName,
        ).ifEmpty {
            FileUtil.scanFileToMediaLibraryPostDownload(
                title = uniqueBaseName,
                downloadDir = downloadPath,
            )
        }.also { scanned ->
            if (scanned.isNotEmpty()) {
                MediaScannerConnection.scanFile(
                    context,
                    scanned.toTypedArray(),
                    null,
                    null,
                )
            }
        }
        return finishWithPaths(paths)
    }

    suspend fun executeCommandInBackground(
        url: String,
        template: CommandTemplate = PreferenceUtil.getTemplate(),
        downloadPreferences: DownloadPreferences = DownloadPreferences(),
    ) {
        downloadPreferences.withAbobiFixedFormats().run {
            val taskId = Downloader.makeKey(url = url, templateName = template.name)
            val notificationId = taskId.toNotificationId()
            val urlList = url.split(Regex("[\n ]")).filter { it.isNotBlank() }

            ToastUtil.makeToastSuspend(context.getString(R.string.start_execute))
            onProcessStarted()
            withContext(Dispatchers.Main) {
                onTaskStarted(template, url)
            }

            fun buildRequest(useAria2c: Boolean): YoutubeDLRequest =
                YoutubeDLRequest(urlList).apply {
                    commandDirectory.takeIf { it.isNotEmpty() }?.let {
                        addOption("-P", it)
                    }
                    addOption("--newline")
                    if (useAria2c) {
                        enableAria2c()
                    }
                    if (useDownloadArchive) {
                        useDownloadArchive()
                    }
                    addOption(
                        "--config-locations", FileUtil.writeContentToFile(
                            template.template, context.getConfigFile()
                        ).absolutePath
                    )
                    if (CookieHelper.shouldUseCookies(url)) {
                        enableCookies(url, userAgentString)
                    }
                }

            fun executeRequest(request: YoutubeDLRequest): YoutubeDLResponse =
                YoutubeDL.getInstance().execute(
                    request = request, processId = taskId
                ) { progress, _, text ->
                    NotificationUtil.makeNotificationForCustomCommand(
                        notificationId = notificationId,
                        taskId = taskId,
                        progress = progress.toInt(),
                        templateName = template.name,
                        taskUrl = url,
                        text = text
                    )
                    Downloader.updateTaskOutput(
                        template = template, url = url, line = text, progress = progress
                    )
                }

            val aria2cEnabled = aria2c
            val commandResult = runCatching {
                executeRequest(buildRequest(aria2cEnabled))
            }
            val responseResult = if (commandResult.isFailure && aria2cEnabled) {
                Log.w(
                    TAG,
                    "aria2c command failed, retrying with native yt-dlp downloader: ${commandResult.exceptionOrNull()?.message}",
                )
                runCatching { executeRequest(buildRequest(useAria2c = false)) }
            } else {
                commandResult
            }

            responseResult.onSuccess { response ->
                onTaskEnded(template, url, response.out + "\n" + response.err)
            }.onFailure {
                it.printStackTrace()
                if (it is YoutubeDL.CanceledException) return@onFailure
                it.message.run {
                    if (isNullOrEmpty()) onTaskEnded(template, url)
                    else onTaskError(this, template, url)
                }
            }
            onProcessEnded()
        }
    }

    private fun checkIfAv1HardwareAccelerated(): Boolean {
        if (PreferenceUtil.containsKey(AV1_HARDWARE_ACCELERATED)) {
            return AV1_HARDWARE_ACCELERATED.getBoolean()
        } else {
            val res = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                false
            } else {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                    info.supportedTypes.any {
                        it.equals(
                            "video/av01",
                            ignoreCase = true
                        )
                    } && info.isHardwareAccelerated
                }
            }
            AV1_HARDWARE_ACCELERATED.updateBoolean(res)
            return res
        }
    }
}
