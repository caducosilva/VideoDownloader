package com.abobi.video.downloader.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.text.format.DateFormat
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.CheckResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.abobi.video.downloader.App
import com.abobi.video.downloader.App.Companion.context
import com.abobi.video.downloader.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.internal.closeQuietly
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

const val AUDIO_REGEX = "(mp3|aac|opus|m4a)$"
const val THUMBNAIL_REGEX = "\\.(jpg|png)$"
const val SUBTITLE_REGEX = "\\.(lrc|vtt|srt|ass|json3|srv.|ttml)$"
private const val PRIVATE_DIRECTORY_SUFFIX = ".Abobi"

/** `anomesdia + hora minuto segundo`, appended to every download filename. */
private const val DOWNLOAD_TIMESTAMP_PATTERN = "yyyyMMddHHmmss"

private val MEDIA_FILE_EXTENSIONS = setOf(
    "mp4", "m4a", "mp3", "webm", "mkv", "opus", "aac", "flac", "wav", "mov", "3gp",
)

object FileUtil {
    /**
     * Keeps only letters, digits, hyphen and underscore. Everything else becomes `_`.
     */
    fun sanitizeFilenamePart(
        input: String,
        maxUtf8Bytes: Int = StoragePermissionHelper.MAX_TITLE_FILENAME_BYTES,
    ): String {
        val builder = StringBuilder(input.length)
        for (ch in input) {
            when {
                ch.isLetterOrDigit() -> builder.append(ch)
                ch == '-' || ch == '_' -> builder.append(ch)
                else -> builder.append('_')
            }
        }
        val collapsed = builder.toString()
            .replace(Regex("""_+"""), "_")
            .trim('_', '-')
            .ifBlank { "video" }
        return collapsed.truncateToUtf8ByteLength(maxUtf8Bytes)
    }

    /** Backwards-compatible alias used across the app. */
    fun sanitizeDownloadTitle(
        title: String,
        maxUtf8Bytes: Int = StoragePermissionHelper.MAX_TITLE_FILENAME_BYTES,
    ): String = sanitizeFilenamePart(title, maxUtf8Bytes)

    /**
     * Opaque basename used for every platform except YouTube: `<random uuid>_<yyyyMMddHHmmss>`.
     *
     * Creator, title and video id are deliberately ignored, so filenames stay opaque
     * and two downloads can never collide even from the same profile in the same second.
     */
    fun buildUniqueDownloadBaseName(
        uuid: String = UUID.randomUUID().toString().replace("-", ""),
        timestamp: Long = System.currentTimeMillis(),
    ): String {
        val randomPart = sanitizeFilenamePart(uuid, maxUtf8Bytes = 32)
        val stampPart = SimpleDateFormat(DOWNLOAD_TIMESTAMP_PATTERN, Locale.US).format(Date(timestamp))
        return "${randomPart}_$stampPart"
    }

    /**
     * Keeps the real track/video name for YouTube and YouTube Music, so a music library
     * stays readable. Falls back to [buildUniqueDownloadBaseName] when there is no usable title.
     */
    fun buildTitleDownloadBaseName(
        uploader: String?,
        title: String?,
        maxUtf8Bytes: Int = StoragePermissionHelper.MAX_TITLE_FILENAME_BYTES,
    ): String {
        val titlePart = title
            ?.takeIf { it.isNotBlank() }
            ?.let { sanitizeFilenamePart(it, maxUtf8Bytes = 150) }
            ?.takeIf { it.isNotBlank() && !it.equals("video", ignoreCase = true) }
            ?: return buildUniqueDownloadBaseName()
        val creatorPart = uploader
            ?.takeIf { it.isNotBlank() }
            ?.let { sanitizeFilenamePart(it, maxUtf8Bytes = 64) }
            ?.takeIf { it.isNotBlank() && !it.equals("video", ignoreCase = true) }
        return listOfNotNull(creatorPart, titlePart)
            .joinToString("_")
            .truncateToUtf8ByteLength(maxUtf8Bytes)
    }

    /**
     * Picks the naming scheme for a finished download: original title for YouTube /
     * YouTube Music, opaque `<uuid>_<timestamp>` everywhere else.
     */
    fun buildDownloadBaseName(
        webpageUrl: String?,
        extractorKey: String?,
        uploader: String?,
        title: String?,
    ): String = if (isYoutubeSource(webpageUrl, extractorKey)) {
        buildTitleDownloadBaseName(uploader = uploader, title = title)
    } else {
        buildUniqueDownloadBaseName()
    }

    /** True for youtube.com, youtu.be and music.youtube.com downloads. */
    fun isYoutubeSource(webpageUrl: String?, extractorKey: String?): Boolean {
        if (extractorKey?.startsWith("youtube", ignoreCase = true) == true) return true
        val url = webpageUrl?.takeIf { it.isNotBlank() } ?: return false
        val host = runCatching { Uri.parse(url).host }.getOrNull()
        return YoutubeUrlHelper.isYoutubeHost(host)
    }

    /**
     * Renames freshly downloaded media files in [directory] to a sanitized unique [baseName].
     */
    fun finalizeDownloadFilenames(directory: String, baseName: String): List<String> {
        val dir = File(directory)
        if (!dir.isDirectory) return emptyList()

        val sanitizedBase = sanitizeFilenamePart(baseName)
        val cutoff = System.currentTimeMillis() - 10 * 60 * 1000
        val mediaFiles = dir.walkTopDown()
            .filter { file ->
                file.isFile &&
                    file.extension.lowercase() in MEDIA_FILE_EXTENSIONS &&
                    file.lastModified() >= cutoff &&
                    !file.name.endsWith(".part", ignoreCase = true) &&
                    !file.name.contains(Regex(THUMBNAIL_REGEX)) &&
                    !file.name.contains(Regex(SUBTITLE_REGEX))
            }
            .sortedByDescending { it.lastModified() }
            .take(1)
            .toList()

        if (mediaFiles.isEmpty()) return emptyList()

        return mediaFiles.map { file ->
            // Always land in the video/ or audio/ root folder
            renameToSanitizedBase(file, dir, sanitizedBase, 0)
        }
    }

    private fun renameToSanitizedBase(
        file: File,
        destinationDir: File,
        sanitizedBase: String,
        duplicateIndex: Int,
    ): String {
        destinationDir.mkdirs()
        val ext = file.extension.ifBlank { "mp4" }
        val targetName = if (duplicateIndex == 0) {
            "$sanitizedBase.$ext"
        } else {
            "$sanitizedBase ($duplicateIndex).$ext"
        }
        val target = File(destinationDir, targetName)
        // Duplicado: mesmo nome e mesmo tamanho exato significa que ja temos o arquivo. Descarta o novo.
        if (file.absolutePath != target.absolutePath &&
            target.exists() && target.length() == file.length() && file.length() > 0L
        ) {
            file.delete()
            return target.absolutePath
        }
        if (file.absolutePath != target.absolutePath) {
            var candidate = target
            var counter = duplicateIndex
            while (candidate.exists() && candidate.absolutePath != file.absolutePath) {
                counter++
                candidate = File(destinationDir, "$sanitizedBase ($counter).$ext")
            }
            if (file.parentFile?.absolutePath != destinationDir.absolutePath) {
                runCatching {
                    file.copyTo(candidate, overwrite = true)
                    file.delete()
                }.onFailure {
                    file.renameTo(candidate)
                }
            } else {
                file.renameTo(candidate)
            }
            return candidate.absolutePath
        }
        return file.absolutePath
    }

    private fun String.truncateToUtf8ByteLength(maxBytes: Int, charset: Charset = StandardCharsets.UTF_8): String {
        if (toByteArray(charset).size <= maxBytes) return this
        var end = length
        while (end > 0 && substring(0, end).toByteArray(charset).size > maxBytes) {
            end--
        }
        return substring(0, end).trimEnd().ifBlank { "video" }
    }

    fun openFileFromResult(downloadResult: Result<List<String>>) {
        val filePaths = downloadResult.getOrNull()
        if (filePaths.isNullOrEmpty()) return
        openFile(filePaths.first()) {
            ToastUtil.makeToastSuspend(context.getString(R.string.file_unavailable))
        }
    }

    inline fun openFile(path: String, onFailureCallback: (Throwable) -> Unit) =
        path.runCatching {
            createIntentForOpeningFile(this)?.run { context.startActivity(this) }
                ?: throw Exception()
        }.onFailure {
            onFailureCallback(it)
        }

    private fun createIntentForFile(path: String?): Intent? {
        if (path == null) return null

        val uri = path.runCatching {
            DocumentFile.fromSingleUri(context, Uri.parse(path)).run {
                if (this?.exists() == true) {
                    this.uri
                } else if (File(this@runCatching).exists()) {
                    FileProvider.getUriForFile(
                        context,
                        context.getFileProvider(),
                        File(this@runCatching)
                    )
                } else null
            }
        }.getOrNull() ?: return null

        return Intent().apply {
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            data = uri
        }
    }

    fun createIntentForOpeningFile(path: String?): Intent? = createIntentForFile(path)?.let { intent ->
        intent.apply {
            action = (Intent.ACTION_VIEW)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val mimeType = data?.let { context.contentResolver.getType(it) }
                ?: path?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(File(it).extension.lowercase()) }
                ?: "video/mp4"
            setDataAndType(data, mimeType)
        }
    }

    fun createIntentForSharingFile(path: String?): Intent? = createIntentForFile(path)?.apply {
        action = Intent.ACTION_SEND
        putExtra(Intent.EXTRA_STREAM, data)
        val mimeType = data?.let { context.contentResolver.getType(it) } ?: "media/*"
        setDataAndType(this.data, mimeType)
        clipData = ClipData(
            null,
            arrayOf(mimeType),
            ClipData.Item(data)
        )
    }

    fun Context.getFileProvider() = "$packageName.provider"

    fun String.getFileSize(): Long = this.run {
        val length = File(this).length()
        if (length == 0L)
            DocumentFile.fromSingleUri(context, Uri.parse(this))?.length() ?: 0L
        else length
    }

    fun String.getFileName(): String = this.run {
        File(this).nameWithoutExtension.ifEmpty {
            DocumentFile.fromSingleUri(
                context,
                Uri.parse(this)
            )?.name ?: "video"
        }
    }

    fun deleteFile(path: String) =
        path.runCatching {
            if (!File(path).delete())
                DocumentFile.fromSingleUri(context, Uri.parse(this))?.delete()
        }

    @CheckResult
    fun scanFileToMediaLibraryPostDownload(title: String, downloadDir: String): List<String> =
        File(downloadDir)
            .walkTopDown()
            .filter { it.isFile && it.absolutePath.contains(title) }
            .map { it.absolutePath }
            .toMutableList()
            .apply {
                MediaScannerConnection.scanFile(
                    context, this.toList().toTypedArray(),
                    null, null
                )
                removeAll { it.contains(Regex(THUMBNAIL_REGEX)) || it.contains(Regex(SUBTITLE_REGEX)) }
            }


    fun scanDownloadDirectoryToMediaLibrary(downloadDir: String) =
        File(downloadDir).walkTopDown().filter { it.isFile }.map { it.absolutePath }.run {
            MediaScannerConnection.scanFile(
                context, this.toList().toTypedArray(),
                null, null
            )
        }


    @CheckResult
    fun moveFilesToSdcard(
        tempPath: File,
        sdcardUri: String
    ): Result<List<String>> {
        val uriList = mutableListOf<String>()
        val destDir = Uri.parse(sdcardUri).run {
            DocumentsContract.buildDocumentUriUsingTree(
                this,
                DocumentsContract.getTreeDocumentId(this)
            )
        }
        val res = tempPath.runCatching {
            walkTopDown().forEach {
                if (it.isDirectory) return@forEach
                val mimeType =
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.extension) ?: "*/*"

                val destUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    destDir,
                    mimeType,
                    it.name
                ) ?: return@forEach

                val inputStream = it.inputStream()
                val outputStream =
                    context.contentResolver.openOutputStream(destUri) ?: return@forEach
                inputStream.copyTo(outputStream)
                inputStream.closeQuietly()
                outputStream.closeQuietly()
                uriList.add(destUri.toString())
            }
            uriList
        }
        tempPath.deleteRecursively()
        return res
    }

    fun clearTempFiles(downloadDir: File): Int {
        var count = 0
        downloadDir.walkTopDown().forEach {
            if (it.isFile && !it.isHidden) {
                if (it.delete())
                    count++
            }
        }
        return count
    }

    fun Context.getConfigDirectory(): File = cacheDir

    fun Context.getConfigFile(suffix: String = "") =
        File(getConfigDirectory(), "config$suffix.txt")

    fun Context.getCookiesFile() =
        File(getConfigDirectory(), "cookies.txt")

    fun getExternalTempDir() = File(getExternalDownloadDirectory(), "tmp").apply {
        mkdirs()
        createEmptyFile(".nomedia")
    }

    fun Context.getSdcardTempDir(child: String?): File = getExternalTempDir().run {
        child?.let { resolve(it) } ?: this
    }

    fun Context.getArchiveFile(): File =
        filesDir.createEmptyFile("archive.txt").getOrThrow()

    fun Context.getInternalTempDir() = File(filesDir, "tmp")

    internal fun getExternalDownloadDirectory() =
        StoragePermissionHelper.ensureDefaultDownloadDir(context)

    internal fun getExternalPrivateDownloadDirectory() = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        PRIVATE_DIRECTORY_SUFFIX
    )


    fun File.createEmptyFile(fileName: String): Result<File> = this.runCatching {
        mkdirs()
        resolve(fileName).apply {
            this@apply.createNewFile()
        }
    }.onFailure { it.printStackTrace() }


    fun writeContentToFile(content: String, file: File): File = file.apply { writeText(content) }

    fun getRealPath(treeUri: Uri): String {
        val path: String = treeUri.path.toString()
        Log.d(TAG, path)
        if (!path.contains("primary:")) {
            ToastUtil.makeToast("This directory is not supported")
            return getExternalDownloadDirectory().absolutePath
        }
        val last: String = path.split("primary:").last()
        return Environment.getExternalStorageDirectory().absolutePath + "/$last"
    }



    private const val TAG = "FileUtil"
}