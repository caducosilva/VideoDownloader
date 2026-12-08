package com.abobi.video.downloader.ui.page.download

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.abobi.video.downloader.R

/**
 * Shown when the pasted URL is a video that also belongs to a playlist
 * (`watch?v=…&list=…`). Lets the user pick single video vs full playlist.
 */
@Composable
fun PlaylistOrVideoChoiceDialog(
    onDownloadVideoOnly: () -> Unit,
    onLoadPlaylist: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(R.string.playlist_or_video_title))
        },
        text = {
            Text(text = stringResource(R.string.playlist_or_video_msg))
        },
        confirmButton = {
            TextButton(onClick = onLoadPlaylist) {
                Text(stringResource(R.string.load_playlist))
            }
        },
        dismissButton = {
            TextButton(onClick = onDownloadVideoOnly) {
                Text(stringResource(R.string.download_this_video_only))
            }
        },
    )
}
