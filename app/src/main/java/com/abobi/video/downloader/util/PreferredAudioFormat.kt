package com.abobi.video.downloader.util

internal object PreferredAudioFormat {
    private val filters = listOf(
        "[language~='(?i)^(pt|por)([-_]latn)?[-_](br|bra)$']",
        "[language~='(?i)^(pt|por)([-_]latn)?$']",
        "[language~='(?i)^(pt|por)([-_]latn)?[-_]([a-z]{2}|[0-9]{3})$']",
        "[format_note~='(?i)\\boriginal\\b']",
    )

    // Use video-only streams in the merge so a bundled dub cannot replace the selected audio.
    val video = filters.joinToString("/", postfix = "/bv*+ba/b") { filter ->
        "bv+ba$filter/b$filter"
    }

    val audio = filters.joinToString("/", postfix = "/ba/b") { filter ->
        "ba$filter/b$filter"
    }
}
