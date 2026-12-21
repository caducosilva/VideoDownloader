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
            check(temp.length() == source.length()) {
                "Falha ao salvar ${target.name}. O arquivo anterior foi preservado."
            }
            if (!temp.renameTo(target)) {
                check(overwrite && target.isFile) {
                    "Falha ao salvar ${target.name}. O arquivo anterior foi preservado."
                }
                // No Windows, renameTo não substitui um arquivo existente. Deixa o anterior
                // recuperável até o novo estar no destino; no Android o rename direto é atômico.
                val backup = File.createTempFile(".backup-", ".$ext", dir)
                backup.delete()
                check(target.renameTo(backup)) { "Falha ao preservar ${target.name}." }
                if (temp.renameTo(target)) {
                    backup.delete()
                } else {
                    check(backup.renameTo(target)) { "Falha ao restaurar ${target.name}; cópia anterior em ${backup.name}." }
                    error("Falha ao salvar ${target.name}. O arquivo anterior foi preservado.")
                }
            }
            return target
        } finally {
            temp.delete()
        }
    }
}
