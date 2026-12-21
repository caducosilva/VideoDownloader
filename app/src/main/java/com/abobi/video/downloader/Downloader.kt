package com.abobi.video.downloader

import android.app.PendingIntent
import android.util.Log
import androidx.annotation.CheckResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import com.abobi.video.downloader.App.Companion.applicationScope
import com.abobi.video.downloader.App.Companion.context
import com.abobi.video.downloader.App.Companion.startService
import com.abobi.video.downloader.App.Companion.stopService
import com.abobi.video.downloader.database.objects.CommandTemplate
import com.abobi.video.downloader.util.COMMAND_DIRECTORY
import com.abobi.video.downloader.util.CollectionInvestigationResult
import com.abobi.video.downloader.util.DownloadUtil
import com.abobi.video.downloader.util.Entries
import com.abobi.video.downloader.util.ErrorReportUtil
import com.abobi.video.downloader.util.FileUtil
import com.abobi.video.downloader.util.Format
import com.abobi.video.downloader.util.NotificationUtil
import com.abobi.video.downloader.util.PlaylistResult
import com.abobi.video.downloader.util.PreferenceUtil.getString
import com.abobi.video.downloader.util.StoragePermissionHelper
import com.abobi.video.downloader.util.ToastUtil
import com.abobi.video.downloader.util.VideoClip
import com.abobi.video.downloader.util.VideoInfo
import com.abobi.video.downloader.util.YoutubeUrlHelper
import com.abobi.video.downloader.util.toHttpsUrl
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt


/**
 * Singleton Downloader for state holder & perform downloads, used by `Activity` & `Service`
 */
object Downloader {

    private const val TAG = "Downloader"

    data class QueuedDownload(
        val id: String = UUID.randomUUID().toString(),
        val url: String,
        val preferences: DownloadUtil.DownloadPreferences = DownloadUtil.DownloadPreferences(),
        val label: String = url,
    )

    sealed class State {
        data class DownloadingPlaylist(
            val currentItem: Int = 0,
            val itemCount: Int = 0,
        ) : State()

        data object DownloadingVideo : State()
        data object FetchingInfo : State()
        data object Idle : State()
        data object Updating : State()
    }

    sealed class ErrorState(
        open val url: String = "",
        open val report: String = "",
        open val fullReport: String = "",
    ) {
        data class DownloadError(
            override val url: String,
            override val report: String,
            override val fullReport: String = "",
        ) : ErrorState(url = url, report = report, fullReport = fullReport)

        data class FetchInfoError(
            override val url: String,
            override val report: String,
            override val fullReport: String = "",
        ) : ErrorState(url = url, report = report, fullReport = fullReport)

        data object None : ErrorState()

        val title: String
            @Composable get() = when (this) {
                is DownloadError -> stringResource(id = R.string.download_error_msg)
                is FetchInfoError -> stringResource(id = R.string.fetch_info_error_msg)
                None -> ""
            }
    }


    data class CustomCommandTask(
        val template: CommandTemplate,
        val url: String,
        val output: String,
        val state: State,
        val currentLine: String
    ) {
        fun toKey() = makeKey(url, template.name)
        sealed class State {
            data class Error(val errorReport: String) : State()
            object Completed : State()
            object Canceled : State()
            data class Running(val progress: Float) : State()
        }

        override fun hashCode(): Int {
            return (this.url + this.template.name + this.template.template).hashCode()
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as CustomCommandTask

            if (template != other.template) return false
            if (url != other.url) return false
            if (output != other.output) return false
            if (state != other.state) return false
            if (currentLine != other.currentLine) return false

            return true
        }


        fun onCopyLog(clipboardManager: ClipboardManager) {
            clipboardManager.setText(AnnotatedString(output))
        }


        fun onRestart() {
            applicationScope.launch(Dispatchers.IO) {
                DownloadUtil.executeCommandInBackground(url, template)
            }
        }


        fun onCopyError(clipboardManager: ClipboardManager) {
            clipboardManager.setText(AnnotatedString(currentLine))
            ToastUtil.makeToast(R.string.error_copied)
        }

        fun onCancel() {
            toKey().run {
                YoutubeDL.destroyProcessById(this)
                onProcessCanceled(this)
            }
        }
    }


    data class DownloadTaskItem(
        val webpageUrl: String = "",
        val title: String = "",
        val uploader: String = "",
        val duration: Int = 0,
        val fileSizeApprox: Double = .0,
        val progress: Float = 0f,
        val progressText: String = "",
        val thumbnailUrl: String = "",
        val taskId: String = "",
        val playlistIndex: Int = 0,
    )

    private var currentJob: Job? = null
    private var downloadResultTemp: Result<List<String>> = Result.failure(Exception())

    private val mutableDownloaderState: MutableStateFlow<State> = MutableStateFlow(State.Idle)
    private val mutableTaskState = MutableStateFlow(DownloadTaskItem())
    private val mutablePlaylistResult = MutableStateFlow(PlaylistResult())
    private val mutableCollectionInvestigation =
        MutableStateFlow<CollectionInvestigationResult?>(null)
    private val mutableErrorState: MutableStateFlow<ErrorState> = MutableStateFlow(ErrorState.None)
    private val mutableProcessCount = MutableStateFlow(0)
    private val mutableQuickDownloadCount = MutableStateFlow(0)
    private val mutableDownloadQueue = MutableStateFlow<List<QueuedDownload>>(emptyList())

    val mutableTaskList = mutableStateMapOf<String, CustomCommandTask>()

    val taskState = mutableTaskState.asStateFlow()
    val downloaderState = mutableDownloaderState.asStateFlow()
    val playlistResult = mutablePlaylistResult.asStateFlow()
    val collectionInvestigation = mutableCollectionInvestigation.asStateFlow()
    val errorState = mutableErrorState.asStateFlow()
    val processCount = mutableProcessCount.asStateFlow()
    val downloadQueue = mutableDownloadQueue.asStateFlow()

    /** Waiting queue + active download (if any). */
    fun remainingDownloadCount(): Int {
        val active = when (downloaderState.value) {
            is State.Idle, is State.Updating -> 0
            else -> 1
        }
        return mutableDownloadQueue.value.size + active + mutableQuickDownloadCount.value
    }

    private fun refreshQueueNotification(currentTitle: String? = null) {
        val remaining = remainingDownloadCount()
        if (remaining <= 0) return
        NotificationUtil.updateServiceNotificationQueue(
            remaining = remaining,
            currentTitle = currentTitle ?: taskState.value.title.takeIf { it.isNotBlank() },
        )
    }

    private var serviceStopJob: Job? = null

    init {
        applicationScope.launch {
            downloaderState.combine(processCount) { state, cnt ->
                if (cnt > 0) true
                else when (state) {
                    is State.Idle -> false
                    else -> true
                }
            }.combine(mutableQuickDownloadCount) { isRunning, cnt ->
                if (!isRunning) cnt > 0 else true
            }.combine(mutableDownloadQueue) { isRunning, queue ->
                isRunning || queue.isNotEmpty()
            }.collect { keepAlive ->
                if (keepAlive) {
                    serviceStopJob?.cancel()
                    serviceStopJob = null
                    startService()
                } else {
                    // Debounce stop so brief Idle flickers do not kill the FGS mid-start.
                    serviceStopJob?.cancel()
                    serviceStopJob = applicationScope.launch {
                        delay(2_000)
                        stopService()
                    }
                }
            }
        }
    }

    fun isDownloaderAvailable(): Boolean {
        if (downloaderState.value !is State.Idle) {
            ToastUtil.makeToastSuspend(context.getString(R.string.task_running))
            return false
        }
        return true
    }

    /** True when a new single-URL download can be claimed by the queue worker. */
    private fun isDownloaderIdle(): Boolean = downloaderState.value is State.Idle

    /**
     * Appends the URL to the download queue and starts the next item when idle.
     */
    fun enqueueOrDownload(
        url: String,
        downloadPreferences: DownloadUtil.DownloadPreferences = DownloadUtil.DownloadPreferences(),
    ) {
        if (url.isBlank()) {
            ToastUtil.makeToast(context.getString(R.string.url_empty))
            return
        }
        // Promote to FGS before queue/state mutations to avoid a stop/start race.
        startService()
        val wasIdle = downloaderState.value is State.Idle
        val item = QueuedDownload(
            url = url,
            preferences = downloadPreferences,
            label = url,
        )
        mutableDownloadQueue.update { it + item }
        val waiting = mutableDownloadQueue.value.size
        if (!wasIdle || waiting > 1) {
            ToastUtil.makeToast(
                context.getString(R.string.added_to_download_queue, waiting)
            )
        }
        refreshQueueNotification()
        processNextQueuedDownload()
    }

    fun removeQueuedDownload(id: String) {
        mutableDownloadQueue.update { list -> list.filterNot { it.id == id } }
        refreshQueueNotification()
    }

    fun clearDownloadQueue() {
        mutableDownloadQueue.update { emptyList() }
        refreshQueueNotification()
    }

    private fun processNextQueuedDownload() {
        if (!isDownloaderIdle()) return
        val next = mutableDownloadQueue.value.firstOrNull() ?: run {
            refreshQueueNotification()
            return
        }
        // Claim the downloader before launching so concurrent enqueues go to the queue.
        updateState(State.FetchingInfo)
        mutableDownloadQueue.update { it.drop(1) }
        refreshQueueNotification(next.label)
        getInfoAndDownload(next.url, next.preferences)
    }

    private fun areDownloadedFilesValid(paths: List<String>): Boolean =
        paths.any { path -> File(path).exists() && File(path).length() > 0L }


    fun makeKey(url: String, templateName: String): String = "${templateName}_$url"

    fun onTaskStarted(template: CommandTemplate, url: String) =
        CustomCommandTask(
            template = template,
            url = url,
            output = "",
            state = CustomCommandTask.State.Running(0f),
            currentLine = ""
        ).run {
            mutableTaskList.put(this.toKey(), this)
        }


    fun updateTaskOutput(template: CommandTemplate, url: String, line: String, progress: Float) {
        val key = makeKey(url, template.name)
        val oldValue = mutableTaskList[key] ?: return
        val newValue = oldValue.run {
            copy(
                output = output + line + "\n",
                currentLine = line,
                state = CustomCommandTask.State.Running(progress)
            )
        }
        mutableTaskList[key] = newValue
    }


    fun onTaskEnded(
        template: CommandTemplate,
        url: String,
        response: String? = null
    ) {
        val key = makeKey(url, template.name)
        NotificationUtil.finishNotification(
            notificationId = key.toNotificationId(),
            title = key,
            text = context.getString(R.string.status_completed),
        )
        mutableTaskList.run {
            val oldValue = get(key) ?: return
            val newValue = oldValue.copy(state = CustomCommandTask.State.Completed).run {
                response?.let { copy(output = response) } ?: this
            }
            this[key] = newValue
        }
        FileUtil.scanDownloadDirectoryToMediaLibrary(COMMAND_DIRECTORY.getString())
        com.abobi.video.downloader.sync.SyncEngine.onCommandFinished(COMMAND_DIRECTORY.getString())
    }


    fun onProcessEnded() =
        mutableProcessCount.update { it - 1 }


    fun onProcessCanceled(taskId: String) =
        mutableTaskList.run {
            get(taskId)?.let {
                this.put(
                    taskId,
                    it.copy(state = CustomCommandTask.State.Canceled)
                )
            }
        }

    fun onTaskError(errorReport: String, template: CommandTemplate, url: String) =
        mutableTaskList.run {
            val key = makeKey(url, template.name)
            NotificationUtil.makeErrorReportNotification(
                notificationId = key.toNotificationId(),
                error = errorReport
            )
            val oldValue = mutableTaskList[key] ?: return
            mutableTaskList[key] = oldValue.copy(
                state = CustomCommandTask.State.Error(
                    errorReport
                ), currentLine = errorReport, output = oldValue.output + "\n" + errorReport
            )
        }


    private fun VideoInfo.toTask(playlistIndex: Int = 0, preferencesHash: Int): DownloadTaskItem =
        DownloadTaskItem(
            webpageUrl = webpageUrl.toString(),
            title = title,
            uploader = uploader ?: channel ?: uploaderId.toString(),
            duration = duration?.roundToInt() ?: 0,
            taskId = id + preferencesHash,
            thumbnailUrl = thumbnail.toHttpsUrl(),
            fileSizeApprox = fileSize ?: fileSizeApprox ?: .0,
            playlistIndex = playlistIndex
        )

    fun updateState(state: State) = mutableDownloaderState.update { state }

    fun clearErrorState() {
        mutableErrorState.update { ErrorState.None }
    }

    private fun fetchInfoError(url: String, errorReport: String, fullReport: String = "") {
        mutableErrorState.update { ErrorState.FetchInfoError(url, errorReport, fullReport) }
    }

    private fun downloadError(url: String, errorReport: String, fullReport: String = "") {
        mutableErrorState.update { ErrorState.DownloadError(url, errorReport, fullReport) }
    }


    private fun clearProgressState(isFinished: Boolean) {
        mutableTaskState.update {
            it.copy(
                progress = if (isFinished) 100f else 0f,
                progressText = "",
            )
        }
        if (!isFinished)
            downloadResultTemp = Result.failure(Exception())
    }

    fun updatePlaylistResult(playlistResult: PlaylistResult = PlaylistResult()) =
        mutablePlaylistResult.update { playlistResult }

    fun updateCollectionInvestigation(result: CollectionInvestigationResult?) {
        mutableCollectionInvestigation.update { result }
        result?.let { updatePlaylistResult(it.playlist) }
    }

    fun quickDownload(
        url: String,
        downloadPreferences: DownloadUtil.DownloadPreferences = DownloadUtil.DownloadPreferences()
    ) {
        enqueueOrDownload(url, downloadPreferences)
    }

    private suspend fun quickDownloadSingleVideo(
        url: String,
        videoInfo: VideoInfo,
        downloadPreferences: DownloadUtil.DownloadPreferences,
    ) {
        val taskId = videoInfo.id + downloadPreferences.hashCode()
        val notificationId = taskId.toNotificationId()
        ToastUtil.makeToastSuspend(
            context.getString(R.string.download_start_msg).format(videoInfo.title)
        )
        DownloadUtil.downloadVideo(
            videoInfo = videoInfo,
            downloadPreferences = downloadPreferences,
            taskId = taskId
        ) { progress, _, line ->
            NotificationUtil.notifyProgress(
                notificationId = notificationId,
                progress = progress.toInt(),
                text = line,
                title = videoInfo.title,
                taskId = taskId
            )
        }.onFailure {
            NotificationUtil.cancelNotification(notificationId)
            if (it is YoutubeDL.CanceledException) return@onFailure
            manageDownloadError(
                th = it,
                url = url,
                title = videoInfo.title,
                isFetchingInfo = false,
                notificationId = notificationId,
                isTaskAborted = true,
            )
        }.onSuccess { paths ->
            if (!downloadPreferences.privateMode &&
                (paths.isEmpty() || !areDownloadedFilesValid(paths))
            ) {
                manageDownloadError(
                    th = Exception(context.getString(R.string.download_file_not_found)),
                    url = url,
                    title = videoInfo.title,
                    isFetchingInfo = false,
                    notificationId = notificationId,
                    isTaskAborted = true,
                )
                return@onSuccess
            }
            ToastUtil.makeToastSuspend(
                context.getString(R.string.download_success_toast).format(videoInfo.title)
            )
            val text = context.getString(
                if (paths.isEmpty()) R.string.status_completed else R.string.download_finish_notification
            )
            FileUtil.createIntentForOpeningFile(paths.firstOrNull()).run {
                NotificationUtil.finishNotification(
                    notificationId,
                    title = videoInfo.title,
                    text = text,
                    intent = if (this != null) PendingIntent.getActivity(
                        context,
                        0,
                        this,
                        PendingIntent.FLAG_IMMUTABLE
                    ) else null
                )
            }
        }
    }

    fun getInfoAndDownload(
        url: String,
        downloadPreferences: DownloadUtil.DownloadPreferences = DownloadUtil.DownloadPreferences()
    ) {
        currentJob = applicationScope.launch(Dispatchers.IO) {
            App.awaitInitialization()
            if (!StoragePermissionHelper.hasStorageAccess(context)) {
                ToastUtil.makeToastSuspend(context.getString(R.string.storage_permission_rationale))
                updateState(State.Idle)
                processNextQueuedDownload()
                return@launch
            }
            if (downloaderState.value is State.Idle) {
                updateState(State.FetchingInfo)
            }
            mutableTaskState.update {
                DownloadTaskItem(
                    webpageUrl = url,
                    title = url,
                    progress = -1f,
                    progressText = context.getString(R.string.download_status_fetching),
                    taskId = "fetching-${url.hashCode()}",
                )
            }
            ToastUtil.makeToastSuspend(context.getString(R.string.download_fetch_started))
            NotificationUtil.notifyFetchingInfo(url = url)
            DownloadUtil.fetchVideoInfoFromUrl(
                url = url,
                preferences = downloadPreferences
            )
                .onFailure {
                    NotificationUtil.cancelNotification(NotificationUtil.DEFAULT_NOTIFICATION_ID)
                    manageDownloadError(
                        th = it,
                        url = url,
                        isFetchingInfo = true,
                        isTaskAborted = true
                    )
                }
                .onSuccess { info ->
                    NotificationUtil.cancelNotification(NotificationUtil.DEFAULT_NOTIFICATION_ID)
                    downloadResultTemp = downloadVideo(
                        videoInfo = info,
                        preferences = downloadPreferences
                    )
                }
        }
    }

    /**
     * Triggers a download with extra configurations made by user in the custom format selection page
     */
    fun downloadVideoWithConfigurations(
        videoInfo: VideoInfo,
        formatList: List<Format>,
        videoClips: List<VideoClip>,
        splitByChapter: Boolean,
        newTitle: String,
        selectedSubtitleCodes: List<String>,
    ) {
        currentJob = applicationScope.launch(Dispatchers.IO) {
            val fileSize = formatList.fold(.0) { acc, format ->
                acc + (format.fileSize ?: format.fileSizeApprox ?: .0)
            }

            val info = videoInfo
                .run { if (fileSize != .0) copy(fileSize = fileSize) else this }
                .run { if (newTitle.isNotEmpty()) copy(title = newTitle) else this }

            val audioOnly =
                formatList.isNotEmpty() && formatList.fold(true) { acc: Boolean, format: Format ->
                    acc && (format.vcodec == "none" && format.acodec != "none")
                }

            val mergeAudioStream = formatList.count { format ->
                format.vcodec == "none" && format.acodec != "none"
            } > 1

            val formatId = formatList.joinToString(separator = "+") { it.formatId.toString() }

            val downloadPreferences = DownloadUtil.DownloadPreferences(
                formatIdString = formatId,
                videoClips = videoClips,
                splitByChapter = splitByChapter,
                newTitle = newTitle,
                mergeAudioStream = mergeAudioStream
            ).run {
                copy(extractAudio = extractAudio || audioOnly)
            }.run {
                selectedSubtitleCodes.takeIf { it.isNotEmpty() }
                    ?.let {
                        val autoSubtitle = !info.subtitles.keys.containsAll(selectedSubtitleCodes)
                        copy(
                            downloadSubtitle = true,
                            autoSubtitle = autoSubtitle,
                            subtitleLanguage = selectedSubtitleCodes.joinToString(separator = ",") { it }
                        )
                    }
                    ?: this
            }
            downloadResultTemp = downloadVideo(
                videoInfo = info,
                preferences = downloadPreferences
            )
        }
    }

    fun downloadVideoWithInfo(info: VideoInfo) {
        currentJob = applicationScope.launch(Dispatchers.IO) {
            downloadResultTemp = downloadVideo(videoInfo = info)
        }
    }

    /**
     * This method is used for download a single video and multiple videos from playlist at the same time.
     * @see downloadVideoInPlaylistByIndexList
     * @see getInfoAndDownload
     * @see downloadVideoWithConfigurations
     */
    @CheckResult
    private suspend fun downloadVideo(
        playlistIndex: Int = 0,
        playlistUrl: String = "",
        videoInfo: VideoInfo,
        preferences: DownloadUtil.DownloadPreferences = DownloadUtil.DownloadPreferences()
    ): Result<List<String>> {

        Log.d(TAG, preferences.subtitleLanguage)
        mutableTaskState.update { videoInfo.toTask(preferencesHash = preferences.hashCode()) }

        val isDownloadingPlaylist = downloaderState.value is State.DownloadingPlaylist
        if (!isDownloadingPlaylist)
            updateState(State.DownloadingVideo)
        val taskId = videoInfo.id + preferences.hashCode()
        val notificationId = taskId.toNotificationId()
        Log.d(TAG, "downloadVideo: id=${videoInfo.id} " + videoInfo.title)
        Log.d(TAG, "notificationId: $notificationId")

        NotificationUtil.notifyProgress(
            notificationId = notificationId, title = videoInfo.title
        )
        refreshQueueNotification(videoInfo.title)
        ToastUtil.makeToastSuspend(
            context.getString(R.string.download_start_msg).format(videoInfo.title)
        )
        return DownloadUtil.downloadVideo(
            videoInfo = videoInfo,
            playlistUrl = playlistUrl,
            playlistItem = playlistIndex,
            downloadPreferences = preferences,
            taskId = videoInfo.id + preferences.hashCode()
        ) { progress, _, line ->
            Log.d(TAG, line)
            val phaseLine = when {
                line.contains("Merging", ignoreCase = true) ||
                    line.contains("Converting", ignoreCase = true) ||
                    line.contains("Destination", ignoreCase = true) && line.contains(".mp4") ->
                    context.getString(R.string.download_status_processing)
                progress <= 0f -> context.getString(R.string.download_status_fetching)
                else -> line
            }
            mutableTaskState.update {
                it.copy(progress = progress, progressText = phaseLine.ifBlank { line })
            }
            NotificationUtil.notifyProgress(
                notificationId = notificationId,
                progress = progress.toInt(),
                text = phaseLine.ifBlank { line },
                title = videoInfo.title,
                taskId = taskId,
            )
        }.onFailure {
            manageDownloadError(
                th = it,
                url = videoInfo.originalUrl,
                title = videoInfo.title,
                isFetchingInfo = false,
                notificationId = notificationId,
                isTaskAborted = !isDownloadingPlaylist
            )
        }.onSuccess { paths ->
            if (!preferences.privateMode &&
                (paths.isEmpty() || !areDownloadedFilesValid(paths))
            ) {
                manageDownloadError(
                    th = Exception(context.getString(R.string.download_file_not_found)),
                    url = videoInfo.originalUrl,
                    title = videoInfo.title,
                    isFetchingInfo = false,
                    notificationId = notificationId,
                    isTaskAborted = !isDownloadingPlaylist,
                )
                return@onSuccess
            }
            if (!isDownloadingPlaylist) finishProcessing()
            ToastUtil.makeToastSuspend(
                context.getString(R.string.download_success_toast).format(videoInfo.title)
            )
            val text =
                context.getString(if (paths.isEmpty()) R.string.status_completed else R.string.download_finish_notification)
            FileUtil.createIntentForOpeningFile(paths.firstOrNull()).run {
                NotificationUtil.finishNotification(
                    notificationId,
                    title = videoInfo.title,
                    text = text,
                    intent = if (this != null) PendingIntent.getActivity(
                        context,
                        0,
                        this,
                        PendingIntent.FLAG_IMMUTABLE
                    ) else null
                )
            }
        }
    }

    fun downloadVideoInPlaylistByIndexList(
        url: String,
        indexList: List<Int>,
        playlistItemList: List<Entries> = emptyList(),
        preferences: DownloadUtil.DownloadPreferences = DownloadUtil.DownloadPreferences()
    ) {
        val itemCount = indexList.size

        if (!isDownloaderAvailable()) return

        mutableDownloaderState.update { State.DownloadingPlaylist() }

        currentJob = applicationScope.launch(Dispatchers.IO) {
            for (i in indexList.indices) {
                mutableDownloaderState.update {
                    if (it is State.DownloadingPlaylist)
                        it.copy(currentItem = i + 1, itemCount = indexList.size)
                    else return@launch
                }

                NotificationUtil.updateServiceNotificationForPlaylist(
                    index = i + 1, itemCount = itemCount
                )

                val playlistIndex = indexList[i]
                val playlistEntry = playlistItemList.getOrNull(i)

                Log.d(TAG, playlistEntry?.title.toString())

                val title = playlistEntry?.title

                // Prefer the entry's own watch URL. Using playlist URL + --playlist-items
                // together with --no-playlist used to return playlist JSON and crash/skip.
                val entryUrl = playlistEntry?.let {
                    YoutubeUrlHelper.resolveEntryDownloadUrl(it, fallbackPlaylistUrl = url)
                }.orEmpty().ifBlank { url }
                val fetchPlaylistItem =
                    if (entryUrl == url || YoutubeUrlHelper.extractVideoId(entryUrl) == null) {
                        playlistIndex
                    } else {
                        0
                    }

                DownloadUtil.fetchVideoInfoFromUrl(
                    url = entryUrl,
                    playlistItem = fetchPlaylistItem,
                    preferences = preferences
                ).onSuccess {
                    if (downloaderState.value !is State.DownloadingPlaylist)
                        return@launch
                    downloadResultTemp =
                        downloadVideo(
                            videoInfo = it,
                            playlistIndex = playlistIndex,
                            playlistUrl = url,
                            preferences = preferences,
                        ).onFailure { th ->
                            manageDownloadError(
                                th = th,
                                url = it.originalUrl,
                                title = it.title,
                                isFetchingInfo = false,
                                isTaskAborted = false
                            )
                        }
                }.onFailure { th ->
                    manageDownloadError(
                        th = th,
                        url = entryUrl.ifBlank { playlistEntry?.url },
                        title = title,
                        isFetchingInfo = true,
                        isTaskAborted = false
                    )
                }
            }
            finishProcessing()
        }
    }

    private fun finishProcessing() {
        if (downloaderState.value is State.Idle) return
        mutableTaskState.update {
            it.copy(progress = 100f, progressText = "")
        }
        clearProgressState(isFinished = true)
        updateState(State.Idle)
        clearErrorState()
        processNextQueuedDownload()
    }

    /**
     * @param isTaskAborted Determines if the download task is aborted due to the given `Exception`
     */
    fun manageDownloadError(
        th: Throwable,
        url: String?,
        title: String? = null,
        isFetchingInfo: Boolean,
        isTaskAborted: Boolean = true,
        notificationId: Int? = null,
    ) {
        if (th is YoutubeDL.CanceledException) return
        th.printStackTrace()
        val resId =
            if (isFetchingInfo) R.string.fetch_info_error_msg else R.string.download_error_msg
        val errorMessage = th.message?.takeIf { it.isNotBlank() }
            ?: context.getString(resId)
        val fullReport = ErrorReportUtil.buildFullReport(
            url = url,
            th = th,
            title = title,
        )
        ErrorReportUtil.copyAndNotify(fullReport)
        ToastUtil.makeToastSuspend(errorMessage)

        val notificationTitle = title ?: url

        if (isFetchingInfo) {
            fetchInfoError(
                url = url.toString(),
                errorReport = errorMessage,
                fullReport = fullReport,
            )
        } else {
            downloadError(
                url = url.toString(),
                errorReport = errorMessage,
                fullReport = fullReport,
            )
        }

        notificationId?.let {
            NotificationUtil.finishNotification(
                notificationId = notificationId,
                title = notificationTitle,
                text = context.getString(R.string.download_error_msg),
            )
        }
        if (isTaskAborted) {
            updateState(State.Idle)
            clearProgressState(isFinished = false)
            processNextQueuedDownload()
        }

    }

    fun cancelDownload() {
        ToastUtil.makeToast(context.getString(R.string.task_canceled))
        currentJob?.cancel(CancellationException(context.getString(R.string.task_canceled)))
        updateState(State.Idle)
        clearProgressState(isFinished = false)
        taskState.value.taskId.run {
            YoutubeDL.destroyProcessById(this)
            NotificationUtil.cancelNotification(this.toNotificationId())
        }
        processNextQueuedDownload()
    }

    fun cancelDownloadAndClearQueue() {
        clearDownloadQueue()
        cancelDownload()
    }

    fun executeCommandWithUrl(url: String) =
        applicationScope.launch(Dispatchers.IO) {
            DownloadUtil.executeCommandInBackground(
                url
            )
        }

    fun openDownloadResult() {
        if (taskState.value.progress == 100f) FileUtil.openFileFromResult(downloadResultTemp)
    }

    fun onProcessStarted() = mutableProcessCount.update { it + 1 }
    fun String.toNotificationId(): Int = this.hashCode()
}


