package com.abobi.video.downloader.util

import java.io.File

/** Publish only a completed file from the current job. Keep old MP3s intact on failure. */
internal object MediaOutput {
    fun publish(
        source: File,
        dir: File,
        base: String,
        replace: File? = null,
        single: Boolean = false,
        extension: String = source.extension,
    ): File {
        require(source.isFile && source.length() > 0)
        dir.mkdirs()
        val ext = extension.lowercase()
        val overwrite = single && ext == "mp3"
        var target = replace?.takeIf {
            overwrite && it.parentFile?.canonicalFile == dir.canonicalFile && it.extension == ext
        } ?: File(dir, "$base.$ext")
        var index = 1
        while (!overwrite && target.exists()) target = File(dir, "$base (${index++}).$ext")
        val temp = File.createTempFile(".pending-", ".$ext", dir)
        try {
            source.inputStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
            check(temp.length() == source.length() && temp.renameTo(target)) {
                "Falha ao salvar ${target.name}. O arquivo anterior foi preservado."
            }
            return target
        } finally {
            temp.delete()
        }
    }
}
