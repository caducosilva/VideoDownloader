package com.abobi.video.downloader.webui

import com.abobi.video.downloader.util.UrlLinkDetector

/** Links recebidos por "compartilhar". Sem Android: testável na JVM. */
object QuickLinks {
    private val LINK = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val YOUTUBE_ITEM = Regex("""[?&]v=|youtu\.be/[\w-]+|/shorts/""", RegexOption.IGNORE_CASE)
    private val LIST_ARGS = Regex("""([?&])(?:list|index|start_radio|pp|si)=[^&#]*""", RegexOption.IGNORE_CASE)
    private val SPOTIFY = Regex("""open\.spotify\.com/""", RegexOption.IGNORE_CASE)
    private val SPOTIFY_TRACK = Regex("""open\.spotify\.com/(?:intl-[\w-]+/)?track/""", RegexOption.IGNORE_CASE)
    private val CHANNEL = Regex("""youtube\.com/(?:@|channel/|c/|user/)""", RegexOption.IGNORE_CASE)

    fun extract(text: String?): List<String> =
        LINK.findAll(text.orEmpty()).map { single(it.value.trimEnd('.', ',', ';', ')', ']', '!')) }.distinct().toList()

    /** Item aberto dentro de uma lista: vale só ele. */
    fun single(url: String): String =
        if (!YOUTUBE_ITEM.containsMatchIn(url)) url
        else url.replace(LIST_ARGS, "$1").replace(Regex("&{2,}"), "&").replace(Regex("""\?&+"""), "?")
            .replace(Regex("[?&]+(?=#|$)"), "")

    /** Lista, perfil ou canal: precisa ser lido e escolhido na tela do app. */
    fun needsApp(url: String): Boolean = when {
        YOUTUBE_ITEM.containsMatchIn(url) -> false
        SPOTIFY.containsMatchIn(url) -> !SPOTIFY_TRACK.containsMatchIn(url)
        CHANNEL.containsMatchIn(url) -> true
        else -> UrlLinkDetector.instagramUsername(url) != null || UrlLinkDetector.isCollectionUrl(url)
    }

    fun onlyAudio(url: String): Boolean = SPOTIFY_TRACK.containsMatchIn(url)

    /** O YouTube manda o nome do vídeo no assunto, às vezes entre aspas. */
    fun title(subject: String?): String {
        val s = subject.orEmpty().trim()
        return Regex("""["“](.+)["”]""").find(s)?.groupValues?.get(1) ?: s
    }
}
