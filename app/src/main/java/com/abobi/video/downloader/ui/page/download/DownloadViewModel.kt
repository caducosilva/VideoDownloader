@file:OptIn(ExperimentalMaterial3Api::class)

package com.abobi.video.downloader.ui.page.download

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abobi.video.downloader.Downloader
import com.abobi.video.downloader.Downloader.State
import com.abobi.video.downloader.Downloader.manageDownloadError
import com.abobi.video.downloader.Downloader.updateCollectionInvestigation
import com.abobi.video.downloader.R
import com.abobi.video.downloader.App.Companion.context
import com.abobi.video.downloader.util.CollectionInvestigationResult
import com.abobi.video.downloader.util.DownloadUtil
import com.abobi.video.downloader.util.PLAYLIST
import com.abobi.video.downloader.util.PlaylistResult
import com.abobi.video.downloader.util.PreferenceUtil.getBoolean
import com.abobi.video.downloader.util.ToastUtil
import com.abobi.video.downloader.util.UrlLinkDetector
import com.abobi.video.downloader.util.VideoInfo
import android.util.Log
import com.abobi.video.downloader.util.ClipboardUtil
import com.abobi.video.downloader.util.YoutubeUrlHelper
import com.abobi.video.downloader.util.matchUrlFromClipboard
import com.abobi.video.downloader.util.matchUrlFromString
import com.abobi.video.downloader.util.toInvestigationResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
@OptIn(ExperimentalMaterial3Api::class)
class DownloadViewModel @Inject constructor() : ViewModel() {

    private val TAG = "DownloadViewModel"

    private val mutableViewStateFlow = MutableStateFlow(ViewState())
    val viewStateFlow = mutableViewStateFlow.asStateFlow()

    val videoInfoFlow = MutableStateFlow(VideoInfo())

    data class ViewState(
        val showPlaylistSelectionDialog: Boolean = false,
        /** Choice when URL is a video that also belongs to a playlist (`v=` + `list=`). */
        val showPlaylistOrVideoDialog: Boolean = false,
        val url: String = "",
        val isUrlSharingTriggered: Boolean = false,
        val isInvestigatingCollection: Boolean = false,
    )

    fun updateUrl(url: String, isUrlSharingTriggered: Boolean = false) =
        mutableViewStateFlow.update {
            it.copy(url = url, isUrlSharingTriggered = isUrlSharingTriggered)
        }

    /** Ultima URL que o app colou sozinho, para nao sobrescrever o que foi digitado. */
    private var lastPastedUrl = ""

    /**
     * Colagem automatica ao abrir o app ou ao voltar do app de origem.
     * So age com o campo vazio ou com o valor da colagem anterior ainda intacto,
     * e nao emite toast: seria disparado a cada retorno de foco.
     */
    fun autoPasteFromClipboard(clipboardText: String) {
        if (clipboardText.isBlank()) return
        val clipboardUrl = matchUrlFromString(clipboardText)
        val current = viewStateFlow.value.url
        val target = ClipboardUtil.resolveAutoPaste(clipboardUrl, current, lastPastedUrl)
        if (target == null) {
            if (clipboardUrl.isNotEmpty() && current == clipboardUrl) lastPastedUrl = clipboardUrl
            return
        }
        Log.d(TAG, "autoPaste: aplicando URL do clipboard")
        lastPastedUrl = target
        updateUrl(target)
    }

    /** Botao colar: limpa o campo e cola o que estiver no clipboard agora. */
    fun pasteFromClipboard(clipboardText: String) {
        updateUrl("")
        val url = matchUrlFromClipboard(clipboardText, false)
        lastPastedUrl = url
        updateUrl(url)
    }

    fun startDownloadVideo() {
        val url = viewStateFlow.value.url.trim()
        Downloader.clearErrorState()
        if (url.isBlank()) {
            ToastUtil.makeToast(context.getString(R.string.url_empty))
            return
        }

        when {
            // Video opened from inside a playlist: ask before downloading.
            YoutubeUrlHelper.isVideoInsidePlaylist(url) ->
                mutableViewStateFlow.update { it.copy(showPlaylistOrVideoDialog = true) }

            // Pure playlist / profile / mix page: load selection UI.
            UrlLinkDetector.isCollectionUrl(url) || YoutubeUrlHelper.canFetchAsPlaylist(url) ->
                viewModelScope.launch(Dispatchers.IO) { investigateCollection(url) }

            PLAYLIST.getBoolean() ->
                viewModelScope.launch(Dispatchers.IO) { parsePlaylistInfo(url) }

            else -> Downloader.enqueueOrDownload(url)
        }
    }

    fun dismissPlaylistOrVideoDialog() {
        mutableViewStateFlow.update { it.copy(showPlaylistOrVideoDialog = false) }
    }

    /** Download only the video, ignoring `list=`. */
    fun downloadSingleVideoFromPlaylistUrl() {
        val url = viewStateFlow.value.url.trim()
        dismissPlaylistOrVideoDialog()
        if (!Downloader.isDownloaderAvailable()) return
        val single = YoutubeUrlHelper.toSingleVideoUrl(url)
        Downloader.getInfoAndDownload(single)
    }

    /** Fetch the full playlist and open the selection screen. */
    fun loadPlaylistFromVideoUrl() {
        val url = viewStateFlow.value.url.trim()
        dismissPlaylistOrVideoDialog()
        if (!Downloader.isDownloaderAvailable()) return
        viewModelScope.launch(Dispatchers.IO) { investigateCollection(url) }
    }

    private suspend fun investigateCollection(url: String) {
        if (!Downloader.isDownloaderAvailable()) return
        Downloader.clearErrorState()
        mutableViewStateFlow.update { it.copy(isInvestigatingCollection = true) }
        Downloader.updateState(State.FetchingInfo)
        DownloadUtil.investigateCollection(url)
            .onSuccess { result -> showCollectionSelection(result) }
            .onFailure {
                manageDownloadError(
                    th = it,
                    url = url,
                    isFetchingInfo = true,
                    isTaskAborted = true,
                )
            }
        Downloader.updateState(State.Idle)
        mutableViewStateFlow.update { it.copy(isInvestigatingCollection = false) }
    }

    private fun parsePlaylistInfo(url: String): Unit =
        Downloader.run {
            if (!Downloader.isDownloaderAvailable()) return
            clearErrorState()
            updateState(State.FetchingInfo)
            DownloadUtil.getPlaylistOrVideoInfo(url).onSuccess { info ->
                updateState(State.Idle)
                when (info) {
                    is PlaylistResult -> {
                        val classification = UrlLinkDetector.classify(url)
                        showCollectionSelection(
                            info.toInvestigationResult(
                                sourceUrl = url,
                                kind = classification.kind,
                                platform = classification.platform,
                            )
                        )
                    }

                    is VideoInfo -> {
                        if (isDownloaderAvailable()) {
                            downloadVideoWithInfo(info = info)
                        }
                    }
                }
            }.onFailure {
                manageDownloadError(
                    th = it,
                    url = url,
                    isFetchingInfo = true,
                    isTaskAborted = true
                )
            }
        }

    private fun showCollectionSelection(result: CollectionInvestigationResult) {
        updateCollectionInvestigation(result)
        mutableViewStateFlow.update {
            it.copy(showPlaylistSelectionDialog = true)
        }
    }

    /** Clears only the navigation flag after opening the playlist screen. Keeps investigation. */
    fun consumePlaylistNavigation() {
        mutableViewStateFlow.update { it.copy(showPlaylistSelectionDialog = false) }
    }

    fun hidePlaylistDialog() {
        mutableViewStateFlow.update { it.copy(showPlaylistSelectionDialog = false) }
        updateCollectionInvestigation(null)
    }

    fun onShareIntentConsumed() {
        mutableViewStateFlow.update { it.copy(isUrlSharingTriggered = false) }
    }
}
