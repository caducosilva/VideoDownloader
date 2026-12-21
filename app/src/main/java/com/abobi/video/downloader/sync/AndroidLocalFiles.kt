package com.abobi.video.downloader.sync

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.InputStream

/** Resolve caminhos comuns e URIs `content://` (pasta escolhida pelo seletor de documentos). */
class AndroidLocalFiles(private val context: Context) : LocalFiles {
    override fun resolve(path: String): LocalFile =
        if (path.startsWith("content://")) DocLocal(context, path) else FileLocal(File(path))
}

private class FileLocal(private val file: File) : LocalFile {
    override val path: String get() = file.absolutePath
    override val displayName: String get() = file.name

    override fun snapshot(): LocalSnapshot? =
        if (file.isFile) LocalSnapshot(file.length(), file.lastModified()) else null

    override fun open(): InputStream = file.inputStream()

    override fun delete(): Boolean = file.delete() || !file.exists()
}

private class DocLocal(private val context: Context, override val path: String) : LocalFile {
    private val uri: Uri = Uri.parse(path)
    private fun doc(): DocumentFile? = DocumentFile.fromSingleUri(context, uri)

    override val displayName: String get() = doc()?.name ?: path.substringAfterLast('/')

    override fun snapshot(): LocalSnapshot? {
        val d = doc() ?: return null
        return if (d.exists() && d.isFile) LocalSnapshot(d.length(), d.lastModified()) else null
    }

    override fun open(): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("não consegui abrir $path")

    override fun delete(): Boolean {
        val d = doc() ?: return true
        return !d.exists() || d.delete()
    }
}

/** Depois de apagar o arquivo, avisa o índice de mídia para o item sumir da galeria. */
class AndroidMediaIndex(private val context: Context) : MediaIndex {
    override fun forget(path: String) {
        if (path.startsWith("content://")) return
        runCatching { MediaScannerConnection.scanFile(context, arrayOf(path), null, null) }
    }
}
