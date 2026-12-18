package com.abobi.video.downloader.util

internal object PreferredAudioFormat {
    // YouTube's yt-dlp extractor assigns 10 to the original track, even on manifests
    // without a display name. The default track can be an automatic dub.
    private const val original = "[language_preference=10]"
    private const val originalNote = "[format_note~='(?i)\\boriginal\\b']"
    private const val brazilian = "[language~='(?i)^(pt|por)([-_]latn)?[-_](br|bra)$']"
    private const val portuguese = "[language~='(?i)^(pt|por)([-_]latn)?$']"
    private const val otherPortuguese = "[language~='(?i)^(pt|por)[-_]']"
    private const val noDub = "[format_note!~=?'(?i)dubbed|dublad[oa]']"

    private val filters = listOf(
        original + brazilian, original + portuguese, original,
        originalNote + brazilian, originalNote + portuguese, originalNote,
        brazilian + noDub, portuguese + noDub, otherPortuguese + noDub,
        brazilian, portuguese, otherPortuguese,
    )

    // Prefer separate streams to keep high resolutions and avoid a bundled dub.
    val video = filters.joinToString("/", postfix = "/bv+ba$noDub/bv+ba/b") { filter ->
        "bv+ba$filter/b$filter"
    }

    val audio = filters.joinToString("/", postfix = "/ba$noDub/ba/b") { filter ->
        "ba$filter/b$filter"
    }
}
