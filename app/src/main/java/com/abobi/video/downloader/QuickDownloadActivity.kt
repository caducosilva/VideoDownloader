package com.abobi.video.downloader

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import com.abobi.video.downloader.ui.common.LocalDarkTheme
import com.abobi.video.downloader.ui.common.LocalDynamicColorSwitch
import com.abobi.video.downloader.ui.common.SettingsProvider
import com.abobi.video.downloader.ui.page.download.CollectionSelectionContent
import com.abobi.video.downloader.ui.page.download.PlaylistOrVideoChoiceDialog
import com.abobi.video.downloader.ui.page.download.QuickDownloadTypeDialog
import com.abobi.video.downloader.ui.page.download.startCollectionDownload
import com.abobi.video.downloader.ui.theme.SealTheme
import com.abobi.video.downloader.util.CollectionInvestigationResult
import com.abobi.video.downloader.util.DownloadUtil
import com.abobi.video.downloader.util.EXTRACT_AUDIO
import com.abobi.video.downloader.util.PreferenceUtil
import com.abobi.video.downloader.util.PreferenceUtil.getInt
import com.abobi.video.downloader.util.QUICK_DOWNLOAD_BACKGROUND
import com.abobi.video.downloader.util.QUICK_DOWNLOAD_FORMAT_MODE
import com.abobi.video.downloader.util.QUICK_DOWNLOAD_MODE_ASK
import com.abobi.video.downloader.util.QUICK_DOWNLOAD_MODE_AUDIO
import com.abobi.video.downloader.util.QUICK_DOWNLOAD_MODE_VIDEO
import com.abobi.video.downloader.util.StoragePermissionHelper
import com.abobi.video.downloader.util.ToastUtil
import com.abobi.video.downloader.util.UrlLinkDetector
import com.abobi.video.downloader.util.YoutubeUrlHelper
import com.abobi.video.downloader.util.matchUrlFromString
import com.abobi.video.downloader.util.setLanguage
import kotlinx.coroutines.runBlocking

private const val TAG = "QuickDownloadActivity"

class QuickDownloadActivity : ComponentActivity() {
    private val sharedUrl = mutableStateOf("")

    private fun extractUrl(intent: Intent?): String {
        if (intent == null) return ""
        Log.d(TAG, "extractUrl action=${intent.action}")
        val candidates = mutableListOf<String>()

        intent.getStringExtra(Intent.EXTRA_TEXT)?.let { candidates.add(it) }
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let { candidates.add(it) }
        intent.dataString?.let { candidates.add(it) }
        intent.clipData?.let { clipData ->
            for (i in 0 until clipData.itemCount) {
                clipData.getItemAt(i)?.text?.toString()?.let { candidates.add(it) }
                clipData.getItemAt(i)?.uri?.toString()?.let { candidates.add(it) }
            }
        }

        for (text in candidates) {
            val matched = matchUrlFromString(text)
            if (matched.isNotBlank()) {
                return matched.lines().firstOrNull { it.isNotBlank() } ?: matched
            }
        }
        return ""
    }

    private fun onSingleVideoDownload(url: String, extractAudio: Boolean) {
        Downloader.quickDownload(
            url = url,
            downloadPreferences = DownloadUtil.DownloadPreferences.forQuickDownload(extractAudio),
        )
    }

    private fun finishWithNoAnimation() {
        finish()
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun startBackgroundDownload(url: String, extractAudio: Boolean = PreferenceUtil.getValue(EXTRACT_AUDIO)) {
        val targetUrl = if (YoutubeUrlHelper.isVideoInsidePlaylist(url)) {
            YoutubeUrlHelper.toSingleVideoUrl(url)
        } else {
            url
        }

        if (!StoragePermissionHelper.hasStorageAccess(this)) {
            ToastUtil.makeToast(R.string.storage_permission_rationale)
        }

        ToastUtil.makeToast(getString(R.string.quick_download_started))
        onSingleVideoDownload(targetUrl, extractAudio)
        finishWithNoAnimation()
    }

    @OptIn(
        ExperimentalMaterial3WindowSizeClassApi::class,
        ExperimentalMaterial3Api::class,
    )
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runBlocking {
            if (Build.VERSION.SDK_INT < 33) {
                setLanguage(PreferenceUtil.getLocaleFromPreference())
            }
        }

        val url = extractUrl(intent)
        if (url.isEmpty()) {
            ToastUtil.makeToast(R.string.share_fail_msg)
            finishWithNoAnimation()
            return
        }

        val targetUrl = if (YoutubeUrlHelper.isVideoInsidePlaylist(url)) {
            YoutubeUrlHelper.toSingleVideoUrl(url)
        } else {
            url
        }

        val isPlaylistOrChoice = !YoutubeUrlHelper.isVideoInsidePlaylist(url) &&
            (UrlLinkDetector.isCollectionUrl(url) || YoutubeUrlHelper.canFetchAsPlaylist(url))

        val formatMode = QUICK_DOWNLOAD_FORMAT_MODE.getInt()

        // If user configured to always download video or audio without asking:
        if (!isPlaylistOrChoice) {
            if (formatMode == QUICK_DOWNLOAD_MODE_VIDEO) {
                startBackgroundDownload(targetUrl, extractAudio = false)
                return
            } else if (formatMode == QUICK_DOWNLOAD_MODE_AUDIO) {
                startBackgroundDownload(targetUrl, extractAudio = true)
                return
            }
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets ->
            v.setPadding(0, 0, 0, 0)
            insets
        }

        window.run {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }

        sharedUrl.value = url

        setContent {
            val currentUrl by sharedUrl
            SettingsProvider(
                windowWidthSizeClass = calculateWindowSizeClass(this).widthSizeClass,
            ) {
                SealTheme(
                    darkTheme = LocalDarkTheme.current.isDarkTheme(),
                    isHighContrastModeEnabled = LocalDarkTheme.current.isHighContrastModeEnabled,
                    isDynamicColorEnabled = LocalDynamicColorSwitch.current,
                ) {
                    if (currentUrl.isEmpty()) return@SealTheme

                    var mode by remember(currentUrl) {
                        mutableStateOf(
                            when {
                                YoutubeUrlHelper.isVideoInsidePlaylist(currentUrl) -> "choice"
                                UrlLinkDetector.isCollectionUrl(currentUrl) ||
                                    YoutubeUrlHelper.canFetchAsPlaylist(currentUrl) -> "playlist"
                                else -> "single"
                            },
                        )
                    }
                    when (mode) {
                        "choice" -> {
                            PlaylistOrVideoChoiceDialog(
                                onDownloadVideoOnly = {
                                    onSingleVideoDownload(
                                        YoutubeUrlHelper.toSingleVideoUrl(currentUrl),
                                        false,
                                    )
                                    finishWithNoAnimation()
                                },
                                onLoadPlaylist = { mode = "playlist" },
                                onDismiss = { finishWithNoAnimation() },
                            )
                        }
                        "playlist" -> {
                            QuickCollectionShareFlow(
                                url = currentUrl,
                                onDismiss = { finishWithNoAnimation() },
                                onDownloadStarted = { finishWithNoAnimation() },
                            )
                        }
                        else -> {
                            var showDialog by remember(currentUrl) { mutableStateOf(true) }
                            QuickDownloadTypeDialog(
                                showDialog = showDialog,
                                onDownloadConfirm = { extractAudio ->
                                    showDialog = false
                                    onSingleVideoDownload(currentUrl, extractAudio)
                                    finishWithNoAnimation()
                                },
                                onDismissRequest = {
                                    showDialog = false
                                    finishWithNoAnimation()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextUrl = extractUrl(intent)
        if (nextUrl.isNotEmpty()) {
            val targetUrl = if (YoutubeUrlHelper.isVideoInsidePlaylist(nextUrl)) {
                YoutubeUrlHelper.toSingleVideoUrl(nextUrl)
            } else {
                nextUrl
            }
            val isPlaylistOrChoice = !YoutubeUrlHelper.isVideoInsidePlaylist(nextUrl) &&
                (UrlLinkDetector.isCollectionUrl(nextUrl) || YoutubeUrlHelper.canFetchAsPlaylist(nextUrl))

            val formatMode = QUICK_DOWNLOAD_FORMAT_MODE.getInt()
            if (!isPlaylistOrChoice) {
                if (formatMode == QUICK_DOWNLOAD_MODE_VIDEO) {
                    startBackgroundDownload(targetUrl, extractAudio = false)
                    return
                } else if (formatMode == QUICK_DOWNLOAD_MODE_AUDIO) {
                    startBackgroundDownload(targetUrl, extractAudio = true)
                    return
                }
            }
            sharedUrl.value = targetUrl
        }
    }
}

@Composable
private fun QuickCollectionShareFlow(
    url: String,
    onDismiss: () -> Unit,
    onDownloadStarted: () -> Unit,
) {
    val context = LocalContext.current
    var investigation by remember(url) { mutableStateOf<CollectionInvestigationResult?>(null) }
    var isLoading by remember(url) { mutableStateOf(true) }

    LaunchedEffect(url) {
        if (!StoragePermissionHelper.hasStorageAccess(context)) {
            ToastUtil.makeToast(R.string.storage_permission_rationale)
            onDismiss()
            return@LaunchedEffect
        }
        isLoading = true
        DownloadUtil.investigateCollection(url)
            .onSuccess { result ->
                investigation = result
                Downloader.updateCollectionInvestigation(result)
            }
            .onFailure {
                ToastUtil.makeToast(
                    it.message ?: context.getString(R.string.collection_investigation_failed),
                )
                onDismiss()
            }
        isLoading = false
    }

    CollectionSelectionContent(
        modifier = Modifier.fillMaxSize(),
        investigation = investigation,
        isLoading = isLoading,
        onDismiss = onDismiss,
        onDownloadSelected = { extractAudio, indexList ->
            investigation?.let { result ->
                startCollectionDownload(result, extractAudio, indexList)
                onDownloadStarted()
            } ?: onDismiss()
        },
    )
}
