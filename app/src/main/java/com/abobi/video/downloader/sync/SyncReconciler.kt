package com.abobi.video.downloader.sync

import java.io.File

/**
 * Varredura das pastas de download. É a rede de segurança dos caminhos que não passam pelo
 * gancho em `DownloadUtil.downloadVideo` (comando personalizado, processo morto entre o fim do
 * download e o registro na fila, arquivos copiados para a pasta).
 *
 * Só entram arquivos de mídia completos: sem `.part`, sem intermediários do yt-dlp
 * (`nome.f137.mp4`, `.temp.`), sem ocultos, e modificados depois de [since].
 */
object SyncReconciler {
    val MEDIA_EXTENSIONS: Set<String> =
        SyncCategory.MUSIC.extensions + SyncCategory.VIDEO.extensions + setOf("3gp")

    private val INTERMEDIATE = Regex("""\.f\d+\.[A-Za-z0-9]+$""")

    fun isCandidate(file: File): Boolean {
        val name = file.name
        if (!file.isFile || name.startsWith(".")) return false
        if (RemoteNames.extensionOf(name) !in MEDIA_EXTENSIONS) return false
        val lower = name.lowercase()
        if (lower.endsWith(".part") || lower.contains(".part-") || lower.contains(".temp.") ||
            lower.endsWith(".ytdl") || INTERMEDIATE.containsMatchIn(name)
        ) return false
        return true
    }

    /** Varre a pasta de áudio e a de vídeo. Devolve quantos arquivos novos entraram na fila. */
    suspend fun scan(queue: SyncQueue, audioDir: String, videoDir: String, since: Long, now: Long): Int =
        scanDirectory(queue, File(audioDir), SyncCategory.MUSIC, since, now) +
            scanDirectory(queue, File(videoDir), SyncCategory.VIDEO, since, now)

    /**
     * @param forced categoria da pasta; `null` decide pela extensão
     */
    suspend fun scanDirectory(queue: SyncQueue, dir: File, forced: SyncCategory?, since: Long, now: Long): Int {
        val children = dir.listFiles() ?: return 0
        var added = 0
        for (file in children.sortedBy { it.lastModified() }) {
            if (!isCandidate(file)) continue
            val mtime = file.lastModified()
            if (mtime < since) continue
            val category = forced ?: SyncCategory.guessByExtension(RemoteNames.extensionOf(file.name)) ?: continue
            val notBefore = maxOf(0L, mtime + SyncPolicy.STABLE_AFTER_MS)
            if (queue.enqueue(file.absolutePath, category, notBefore = if (notBefore > now) notBefore else 0L)
                    is SyncQueue.Enqueued.Added
            ) added++
        }
        return added
    }
}
