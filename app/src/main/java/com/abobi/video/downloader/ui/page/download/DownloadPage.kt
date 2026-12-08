package com.abobi.video.downloader.ui.page.download

import android.Manifest
import android.os.Build
import android.view.ViewTreeObserver
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Error
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import com.google.accompanist.permissions.rememberPermissionState
import com.abobi.video.downloader.App
import com.abobi.video.downloader.App.Companion.context
import com.abobi.video.downloader.Downloader
import com.abobi.video.downloader.R
import com.abobi.video.downloader.ui.common.HapticFeedback.longPressHapticFeedback
import com.abobi.video.downloader.ui.common.HapticFeedback.slightHapticFeedback
import com.abobi.video.downloader.ui.common.booleanState
import com.abobi.video.downloader.ui.component.ClearButton
import com.abobi.video.downloader.ui.component.NavigationBarSpacer
import com.abobi.video.downloader.ui.component.SegmentedButtonValues
import com.abobi.video.downloader.ui.component.SingleChoiceSegmentedButton
import com.abobi.video.downloader.ui.component.OutlinedButtonWithIcon
import com.abobi.video.downloader.ui.component.VideoCard
import com.abobi.video.downloader.ui.theme.PreviewThemeLight
import com.abobi.video.downloader.ui.theme.SealTheme
import com.abobi.video.downloader.util.EXTRACT_AUDIO
import com.abobi.video.downloader.util.NOTIFICATION
import com.abobi.video.downloader.util.PreferenceUtil
import com.abobi.video.downloader.util.PreferenceUtil.getBoolean
import com.abobi.video.downloader.util.PreferenceUtil.updateBoolean
import com.abobi.video.downloader.util.StoragePermissionHelper
import com.abobi.video.downloader.util.ToastUtil
import com.abobi.video.downloader.util.ClipboardUtil
import com.abobi.video.downloader.util.matchUrlFromClipboard


@OptIn(
    ExperimentalPermissionsApi::class,
    ExperimentalMaterial3Api::class,
)
@Composable
fun DownloadPage(
    navigateToSettings: () -> Unit = {},
    navigateToPlaylistPage: () -> Unit = {},
    downloadViewModel: DownloadViewModel = hiltViewModel(),
) {

    val downloaderState by Downloader.downloaderState.collectAsStateWithLifecycle()
    val taskState by Downloader.taskState.collectAsStateWithLifecycle()
    val viewState by downloadViewModel.viewStateFlow.collectAsStateWithLifecycle()
    val collectionInvestigation by Downloader.collectionInvestigation.collectAsStateWithLifecycle()
    val errorState by Downloader.errorState.collectAsStateWithLifecycle()
    val downloadQueue by Downloader.downloadQueue.collectAsStateWithLifecycle()

    var showNotificationDialog by remember { mutableStateOf(false) }
    val notificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        rememberPermissionState(permission = Manifest.permission.POST_NOTIFICATIONS) { isGranted: Boolean ->
            showNotificationDialog = false
            if (!isGranted) {
                ToastUtil.makeToast(R.string.permission_denied)
            }
        }
    } else null

    val clipboardManager = LocalClipboardManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val view = LocalView.current

    // Cola sozinho ao abrir o app e ao voltar dele. O gatilho e o foco da janela
    // porque o Android 10+ recusa a leitura do clipboard sem foco: ler direto em
    // onCreate/LaunchedEffect(Unit) voltaria vazio.
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) downloadViewModel.autoPasteFromClipboard(ClipboardUtil.readText())
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        if (view.hasWindowFocus()) {
            downloadViewModel.autoPasteFromClipboard(ClipboardUtil.readText())
        }
        onDispose {
            view.viewTreeObserver.takeIf { it.isAlive }
                ?.removeOnWindowFocusChangeListener(listener)
        }
    }
    val checkNetworkOrDownload = {
        downloadViewModel.startDownloadVideo()
    }

    val storagePermissions = rememberMultiplePermissionsState(
        permissions = StoragePermissionHelper.requiredPermissions().toList(),
    ) { permissionsMap ->
        if (permissionsMap.values.all { it }) {
            checkNetworkOrDownload()
        } else {
            ToastUtil.makeToast(R.string.storage_permission_rationale)
        }
    }

    val checkPermissionOrDownload = {
        if (StoragePermissionHelper.hasStorageAccess(context)) {
            checkNetworkOrDownload()
        } else {
            val permissions = StoragePermissionHelper.requiredPermissions()
            if (permissions.isEmpty()) {
                checkNetworkOrDownload()
            } else {
                storagePermissions.launchMultiplePermissionRequest()
            }
        }
    }


    val downloadCallback: () -> Unit = {
        view.slightHapticFeedback()
        keyboardController?.hide()
        if (NOTIFICATION.getBoolean() && notificationPermission?.status?.isGranted == false) {
            showNotificationDialog = true
        }
        checkPermissionOrDownload()
    }

    if (showNotificationDialog) {
        NotificationPermissionDialog(onDismissRequest = {
            showNotificationDialog = false
            NOTIFICATION.updateBoolean(false)
        }, onPermissionGranted = {
            notificationPermission?.launchPermissionRequest()
        })
    }

    if (viewState.showPlaylistOrVideoDialog) {
        PlaylistOrVideoChoiceDialog(
            onDownloadVideoOnly = { downloadViewModel.downloadSingleVideoFromPlaylistUrl() },
            onLoadPlaylist = { downloadViewModel.loadPlaylistFromVideoUrl() },
            onDismiss = { downloadViewModel.dismissPlaylistOrVideoDialog() },
        )
    }

    // Navigate to playlist selection when investigation is ready.
    // Do NOT clear investigation in onDispose: that used to wipe the list
    // as soon as we left this screen, so the selection page opened empty
    // and the user only got a single-video download afterward.
    LaunchedEffect(viewState.showPlaylistSelectionDialog, collectionInvestigation) {
        if (viewState.showPlaylistSelectionDialog && collectionInvestigation != null) {
            navigateToPlaylistPage()
            downloadViewModel.consumePlaylistNavigation()
        }
    }

    if (viewState.isUrlSharingTriggered) {
        downloadViewModel.onShareIntentConsumed()
        downloadCallback()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        DownloadPageImpl(downloaderState = downloaderState,
            taskState = taskState,
            viewState = viewState,
            errorState = errorState,
            downloadQueue = downloadQueue,
            downloadCallback = downloadCallback,
            navigateToSettings = navigateToSettings,
            showVideoCard = true,
            showOutput = true,
            showDownloadProgress = downloaderState !is Downloader.State.Idle ||
                taskState.taskId.isNotEmpty(),
            pasteCallback = {
                downloadViewModel.pasteFromClipboard(ClipboardUtil.readText())
            },
            cancelCallback = {
                Downloader.cancelDownload()
            },
            onRemoveQueued = { id -> Downloader.removeQueuedDownload(id) },
            onClearQueue = { Downloader.clearDownloadQueue() },
            onAddUrlsFromClipboard = {
                val encontrados = matchUrlFromClipboard(
                    string = ClipboardUtil.readText(),
                    isMatchingMultiLink = true,
                ).split(Regex("""\s+""")).map { it.trim() }.filter { it.startsWith("http") }
                if (encontrados.isNotEmpty()) {
                    encontrados.forEach { link -> Downloader.enqueueOrDownload(link) }
                }
                encontrados.size
            },
            onVideoCardClicked = { Downloader.openDownloadResult() },
            onUrlChanged = { url -> downloadViewModel.updateUrl(url) }) {}
    }

}

@OptIn(
    ExperimentalMaterial3Api::class
)
@Composable
fun DownloadPageImpl(
    downloaderState: Downloader.State,
    taskState: Downloader.DownloadTaskItem,
    viewState: DownloadViewModel.ViewState,
    errorState: Downloader.ErrorState,
    downloadQueue: List<Downloader.QueuedDownload> = emptyList(),
    showVideoCard: Boolean = false,
    showOutput: Boolean = false,
    showDownloadProgress: Boolean = false,
    downloadCallback: () -> Unit = {},
    navigateToSettings: () -> Unit = {},
    pasteCallback: () -> Unit = {},
    cancelCallback: () -> Unit = {},
    onRemoveQueued: (String) -> Unit = {},
    onClearQueue: () -> Unit = {},
    onAddUrlsFromClipboard: () -> Int = { 0 },
    onVideoCardClicked: () -> Unit = {},
    onUrlChanged: (String) -> Unit = {},
    isPreview: Boolean = false,
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    val clipboardManager = LocalClipboardManager.current

    val showCancelButton =
        downloaderState is Downloader.State.DownloadingPlaylist ||
            downloaderState is Downloader.State.DownloadingVideo ||
            downloaderState is Downloader.State.FetchingInfo
    val isActiveDownload = downloaderState !is Downloader.State.Idle
    Scaffold(modifier = Modifier.fillMaxSize(), topBar = {
        TopAppBar(title = {}, modifier = Modifier.padding(horizontal = 8.dp), navigationIcon = {
            TooltipBox(
                state = rememberTooltipState(),
                positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                tooltip = {
                    PlainTooltip {
                        Text(text = stringResource(id = R.string.settings))
                    }
                }) {
                IconButton(
                    onClick = {
                        view.slightHapticFeedback()
                        navigateToSettings()
                    },
                    modifier = Modifier
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = stringResource(id = R.string.settings)
                    )
                }
            }

        }, actions = {
            var mostrarFila by remember { mutableStateOf(false) }
            BadgedBox(badge = {
                if (downloadQueue.isNotEmpty()) {
                    Badge { Text(downloadQueue.size.toString()) }
                }
            }) {
                IconButton(onClick = {
                    view.slightHapticFeedback()
                    mostrarFila = true
                }) {
                    Icon(
                        imageVector = Icons.Outlined.PlaylistAdd,
                        contentDescription = stringResource(id = R.string.download_queue),
                    )
                }
            }
            if (mostrarFila) {
                FilaDeEsperaDialog(
                    fila = downloadQueue,
                    onDismiss = { mostrarFila = false },
                    onRemove = onRemoveQueued,
                    onClear = onClearQueue,
                    onAddFromClipboard = onAddUrlsFromClipboard,
                )
            }
        })
    }, floatingActionButton = {
        FABs(
            modifier = with(receiver = Modifier) { if (showDownloadProgress) this else this.imePadding() },
            downloadCallback = downloadCallback,
            pasteCallback = pasteCallback
        )
    }) {
        Column(
            modifier = Modifier
                .padding(it)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            TitleWithProgressIndicator(
                showProgressIndicator = isActiveDownload,
                isDownloadingPlaylist = downloaderState is Downloader.State.DownloadingPlaylist,
                showDownloadText = showCancelButton || isActiveDownload,
                currentIndex = downloaderState.run { if (this is Downloader.State.DownloadingPlaylist) currentItem else 0 },
                downloadItemCount = downloaderState.run { if (this is Downloader.State.DownloadingPlaylist) itemCount else 0 },
                remainingInQueue = downloadQueue.size + if (showCancelButton) 1 else 0,
                downloaderState = downloaderState,
                progress = taskState.progress,
            )


            Column(
                Modifier
                    .padding(horizontal = 24.dp)
                    .padding(top = 24.dp)
            ) {
                DownloadStatusBanner(
                    visible = isActiveDownload,
                    downloaderState = downloaderState,
                    progress = taskState.progress,
                    progressText = taskState.progressText,
                    title = taskState.title,
                    showCancelButton = showCancelButton,
                    onCancel = cancelCallback,
                )
                with(taskState) {
                    AnimatedVisibility(
                        visible = showDownloadProgress && showVideoCard && title.isNotEmpty() &&
                            downloaderState !is Downloader.State.FetchingInfo
                    ) {
                        Box() {
                            VideoCard(
                                modifier = Modifier,
                                title = title,
                                author = uploader,
                                thumbnailUrl = thumbnailUrl,
                                progress = progress,
                                showCancelButton = downloaderState is Downloader.State.DownloadingPlaylist || downloaderState is Downloader.State.DownloadingVideo,
                                onCancel = cancelCallback,
                                fileSizeApprox = fileSizeApprox,
                                duration = duration,
                                onClick = onVideoCardClicked,
                                isPreview = isPreview
                            )

                        }
                    }
                    var extractAudio by EXTRACT_AUDIO.booleanState
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                    ) {
                        SingleChoiceSegmentedButton(
                            text = stringResource(id = R.string.video),
                            selected = !extractAudio,
                            position = SegmentedButtonValues.START,
                        ) {
                            extractAudio = false
                            EXTRACT_AUDIO.updateBoolean(false)
                        }
                        SingleChoiceSegmentedButton(
                            text = stringResource(id = R.string.audio),
                            selected = extractAudio,
                            position = SegmentedButtonValues.END,
                        ) {
                            extractAudio = true
                            EXTRACT_AUDIO.updateBoolean(true)
                        }
                    }
                    InputUrl(
                        url = viewState.url,
                        progress = progress,
                        showDownloadProgress = showDownloadProgress && !showVideoCard,
                        error = errorState != Downloader.ErrorState.None,
                        showCancelButton = showCancelButton && !showVideoCard,
                        onCancel = cancelCallback,
                        onDone = downloadCallback,
                    ) { url -> onUrlChanged(url) }
                    AnimatedVisibility(
                        modifier = Modifier.fillMaxWidth(),
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                        visible = progressText.isNotEmpty() && showOutput && isActiveDownload
                    ) {
                        Text(
                            modifier = Modifier.padding(bottom = 12.dp),
                            text = progressText,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                AnimatedVisibility(visible = errorState != Downloader.ErrorState.None) {
                    ErrorMessage(
                        title = errorState.title,
                        errorReport = errorState.report,
                        showAutoCopiedHint = true,
                    ) {
                        view.longPressHapticFeedback()
                        val report = errorState.fullReport.ifEmpty {
                            App.getVersionReport() + "\nURL: ${errorState.url}\n${errorState.report}"
                        }
                        clipboardManager.setText(AnnotatedString(report))
                        ToastUtil.makeToast(R.string.error_copied)
                    }
                }
                DownloadQueueSection(
                    queue = downloadQueue,
                    onRemove = onRemoveQueued,
                    onClear = onClearQueue,
                )
                content()
                NavigationBarSpacer()
                Spacer(modifier = Modifier.height(160.dp))
            }
        }
    }
}

@Composable
private fun FilaDeEsperaDialog(
    fila: List<Downloader.QueuedDownload>,
    onDismiss: () -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
    onAddFromClipboard: () -> Int,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.PlaylistAdd, null) },
        title = { Text(stringResource(R.string.download_queue)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (fila.isEmpty()) {
                    Text(
                        text = stringResource(R.string.queue_empty_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    fila.forEachIndexed { index, item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${index + 1}. ${item.label}",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { onRemove(item.id) }) {
                                Icon(Icons.Outlined.Cancel, stringResource(R.string.remove_from_queue))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val quantos = onAddFromClipboard()
                if (quantos > 0) onDismiss()
            }) {
                Icon(
                    imageVector = Icons.Outlined.ContentPaste,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.add_links_from_clipboard),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        },
        dismissButton = {
            if (fila.isNotEmpty()) {
                TextButton(onClick = { onClear(); onDismiss() }) {
                    Text(stringResource(R.string.clear_queue))
                }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
            }
        },
    )
}

@Composable
private fun DownloadQueueSection(
    queue: List<Downloader.QueuedDownload>,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    AnimatedVisibility(
        visible = queue.isNotEmpty(),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.queued_videos),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClear) {
                    Text(stringResource(R.string.clear_queue))
                }
            }
            Text(
                text = stringResource(R.string.download_queue) + " · ${queue.size}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            queue.forEach { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onRemove(item.id) }) {
                        Icon(
                            imageVector = Icons.Outlined.Cancel,
                            contentDescription = stringResource(R.string.remove_from_queue),
                        )
                    }
                }
            }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun InputUrl(
    url: String,
    error: Boolean,
    showDownloadProgress: Boolean = false,
    progress: Float,
    onDone: () -> Unit,
    showCancelButton: Boolean,
    onCancel: () -> Unit,
    onValueChange: (String) -> Unit
) {
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = url,
        isError = error,
        onValueChange = onValueChange,
        label = { Text(stringResource(R.string.video_url)) },
        modifier = Modifier
            .padding(0f.dp, 16f.dp)
            .fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyLarge,
        maxLines = 3,
        trailingIcon = {
            if (url.isNotEmpty()) ClearButton { onValueChange("") }
//            else PasteUrlButton { onPaste() }
        }, keyboardActions = KeyboardActions(onDone = { onDone() }),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
    )
    AnimatedVisibility(visible = showDownloadProgress) {
        Row(
            Modifier.padding(0.dp, 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val progressAnimationValue by animateFloatAsState(
                targetValue = progress / 100f,
                animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing)
            )
            if (progressAnimationValue < 0) LinearProgressIndicator(
                modifier = Modifier
                    .weight(0.75f)
                    .clip(MaterialTheme.shapes.large),
            )
            else LinearProgressIndicator(
                progress = { progressAnimationValue },
                modifier = Modifier
                    .weight(0.75f)
                    .clip(MaterialTheme.shapes.large),
            )
            Text(
                text = if (progress < 0) "0%" else "$progress%",
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(0.25f)
            )
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        AnimatedVisibility(visible = showCancelButton) {
            OutlinedButtonWithIcon(
                onClick = onCancel,
                icon = Icons.Outlined.Cancel,
                text = stringResource(id = R.string.cancel),
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TitleWithProgressIndicator(
    showProgressIndicator: Boolean = true,
    showDownloadText: Boolean = true,
    isDownloadingPlaylist: Boolean = true,
    currentIndex: Int = 1,
    downloadItemCount: Int = 4,
    remainingInQueue: Int = 0,
    downloaderState: Downloader.State = Downloader.State.Idle,
    progress: Float = -1f,
) {
    val statusText = when (downloaderState) {
        is Downloader.State.FetchingInfo -> stringResource(R.string.download_status_fetching)
        is Downloader.State.Updating -> stringResource(R.string.download_status_updating)
        is Downloader.State.DownloadingPlaylist -> stringResource(R.string.playlist_indicator_text).format(
            currentIndex,
            downloadItemCount,
        )
        is Downloader.State.DownloadingVideo -> {
            if (progress > 0f) {
                stringResource(R.string.download_status_downloading, progress.toInt().coerceIn(0, 100))
            } else {
                stringResource(R.string.downloading_indicator_text)
            }
        }
        else -> stringResource(R.string.downloading_indicator_text)
    }
    Column(modifier = Modifier.padding(start = 12.dp, top = 24.dp)) {
        Row(
            modifier = Modifier
                .clip(MaterialTheme.shapes.extraLarge)
                .padding(horizontal = 12.dp)
                .padding(top = 12.dp, bottom = 3.dp)
        ) {
            Text(
                modifier = Modifier,
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.displaySmall
            )
            AnimatedVisibility(visible = showProgressIndicator) {
                Column(
                    modifier = Modifier.padding(start = 12.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp), strokeWidth = 3.dp
                    )
                }
            }
        }
        AnimatedVisibility(visible = showDownloadText) {
            Text(
                statusText,
                modifier = Modifier.padding(start = 12.dp, top = 3.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        AnimatedVisibility(visible = remainingInQueue > 1) {
            Text(
                text = stringResource(R.string.service_queue_many, remainingInQueue),
                modifier = Modifier.padding(start = 12.dp, top = 3.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
fun DownloadStatusBanner(
    visible: Boolean,
    downloaderState: Downloader.State,
    progress: Float,
    progressText: String,
    title: String,
    showCancelButton: Boolean,
    onCancel: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        val statusLabel = when (downloaderState) {
            is Downloader.State.FetchingInfo -> stringResource(R.string.download_status_fetching)
            is Downloader.State.Updating -> stringResource(R.string.download_status_updating)
            is Downloader.State.DownloadingPlaylist,
            is Downloader.State.DownloadingVideo -> {
                if (progress > 0f) {
                    stringResource(R.string.download_status_downloading, progress.toInt().coerceIn(0, 100))
                } else {
                    stringResource(R.string.downloading_indicator_text)
                }
            }
            else -> stringResource(R.string.downloading_indicator_text)
        }
        val progressValue by animateFloatAsState(
            targetValue = if (progress <= 0f) 0f else (progress / 100f).coerceIn(0f, 1f),
            animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
            label = "downloadBannerProgress",
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                if (title.isNotBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Text(
                    text = stringResource(R.string.download_in_progress_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (progress <= 0f) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .weight(1f)
                                .clip(MaterialTheme.shapes.large),
                        )
                        Text(
                            text = "…",
                            modifier = Modifier
                                .padding(start = 12.dp)
                                .width(48.dp),
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { progressValue },
                            modifier = Modifier
                                .weight(1f)
                                .clip(MaterialTheme.shapes.large),
                        )
                        Text(
                            text = stringResource(
                                R.string.download_progress_percent,
                                progress.toInt().coerceIn(0, 100),
                            ),
                            modifier = Modifier
                                .padding(start = 12.dp)
                                .width(48.dp),
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                if (progressText.isNotBlank()) {
                    Text(
                        text = progressText,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
                AnimatedVisibility(visible = showCancelButton) {
                    OutlinedButtonWithIcon(
                        modifier = Modifier.padding(top = 12.dp),
                        onClick = onCancel,
                        icon = Icons.Outlined.Cancel,
                        text = stringResource(id = R.string.cancel),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
fun ErrorMessage(
    modifier: Modifier = Modifier,
    title: String,
    errorReport: String,
    showAutoCopiedHint: Boolean = false,
    onButtonClicked: () -> Unit = {}
) {
    val view = LocalView.current
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .padding(vertical = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .animateContentSize()
                .padding(horizontal = 12.dp, vertical = 16.dp)
        ) {
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Outlined.Error,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier,
                        text = title,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (showAutoCopiedHint) {
                        Text(
                            text = stringResource(id = R.string.error_auto_copied),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.7f),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            var isExpanded by remember { mutableStateOf(false) }

            Text(
                text = errorReport,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                overflow = TextOverflow.Ellipsis,
                maxLines = if (isExpanded) Int.MAX_VALUE else 8,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable(
                        enabled = !isExpanded, onClickLabel = stringResource(
                            id = R.string.expand
                        ), onClick = {
                            view.slightHapticFeedback()
                            isExpanded = true
                        }
                    )
                    .padding(4.dp),
                onTextLayout = {
                    isExpanded = !it.hasVisualOverflow
                }
            )

            Spacer(modifier = Modifier.height(8.dp))


            Row(modifier = Modifier.align(Alignment.End)) {
                TextButton(
                    onClick = onButtonClicked,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(text = stringResource(id = R.string.copy_error_report))
                }
            }

        }

    }
}

@Preview
@Composable
private fun ErrorPreview() {
    SealTheme {
        Surface {
            LazyColumn {
                item {
                    ErrorMessage(
                        title = stringResource(id = R.string.download_error_msg),
                        errorReport = ERROR_REPORT_SAMPLE,
                    ) {}
                }
            }

        }
    }
}


@Composable
fun FABs(
    modifier: Modifier = Modifier,
    downloadCallback: () -> Unit = {},
    pasteCallback: () -> Unit = {},
) {
    Column(
        modifier = modifier.padding(6.dp), horizontalAlignment = Alignment.End
    ) {
        FloatingActionButton(
            onClick = pasteCallback,
            content = {
                Icon(
                    Icons.Outlined.ContentPaste, contentDescription = stringResource(R.string.paste)
                )
            },
            modifier = Modifier.padding(vertical = 12.dp),
        )
        FloatingActionButton(
            onClick = downloadCallback,
            content = {
                Icon(
                    Icons.Outlined.FileDownload,
                    contentDescription = stringResource(R.string.download)
                )
            },
            modifier = Modifier.padding(vertical = 12.dp),
        )
    }

}

@Composable
@Preview
fun DownloadPagePreview() {
    PreviewThemeLight {
        Column() {
            DownloadPageImpl(
                downloaderState = Downloader.State.DownloadingVideo,
                taskState = Downloader.DownloadTaskItem(),
                viewState = DownloadViewModel.ViewState(),
                errorState = Downloader.ErrorState.DownloadError(
                    url = "",
                    report = ERROR_REPORT_SAMPLE
                ),
                isPreview = true,
                showDownloadProgress = true,
                showVideoCard = false
            ) {}
        }
    }
}

private const val ERROR_REPORT_SAMPLE =
    """[sample] Extracting URL: https://www.example.com
[sample] sample: Downloading webpage
[sample] sample: Downloading android player API JSON
[info] Available automatic captions for sample:
[info] Available automatic captions for sample:
[sample] sample: Downloading android player API JSON
[info] Available automatic captions for sample:
[info] Available automatic captions for sample:"""
