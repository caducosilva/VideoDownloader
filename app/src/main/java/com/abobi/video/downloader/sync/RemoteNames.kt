package com.abobi.video.downloader.sync

/**
 * Nome do arquivo no servidor.
 *
 * Reproduz o `_safe_filename` do familia_server.py (último segmento, caracteres proibidos
 * trocados por `_`, espaços das pontas removidos) e acrescenta o que o Windows exige
 * (sem ponto ou espaço no fim, sem nome reservado), para que o nome que enviamos seja
 * exatamente o nome que o servidor vai gravar.
 */
object RemoteNames {
    private val FORBIDDEN = Regex("""[<>:"/\\|?*\u0000-\u001f]""")
    private val RESERVED = Regex("""^(con|prn|aux|nul|com[1-9]|lpt[1-9])$""", RegexOption.IGNORE_CASE)
    private const val MAX_NAME_CHARS = 200

    fun sanitize(original: String): String {
        val lastSegment = original.substringAfterLast('/').substringAfterLast('\\')
        var name = FORBIDDEN.replace(lastSegment, "_").trim()
        name = name.trimEnd('.', ' ')
        if (name.isEmpty()) return "arquivo.bin"

        val dot = name.lastIndexOf('.')
        var stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        if (RESERVED.matches(stem)) stem = "_$stem"
        if (stem.length + ext.length > MAX_NAME_CHARS) {
            stem = stem.take((MAX_NAME_CHARS - ext.length).coerceAtLeast(1)).trimEnd('.', ' ')
        }
        return stem + ext
    }

    fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    /**
     * Primeiro nome livre no formato `Nome (2).ext`, comparando sem diferenciar maiúsculas
     * (o servidor é Windows). Usado quando o servidor devolve 409 (mesmo nome, conteúdo diferente).
     */
    fun nextFreeName(desired: String, existing: Collection<String>): String {
        val taken = existing.map { it.lowercase() }.toHashSet()
        if (desired.lowercase() !in taken) return desired
        val dot = desired.lastIndexOf('.')
        val stem = if (dot > 0) desired.substring(0, dot) else desired
        val ext = if (dot > 0) desired.substring(dot) else ""
        var n = 2
        while (true) {
            val candidate = sanitize("$stem ($n)$ext")
            if (candidate.lowercase() !in taken) return candidate
            n++
        }
    }

    /**
     * Codifica o nome em porcentagem (UTF-8). O servidor decodifica o parâmetro `name`
     * duas vezes (parse_qs e depois unquote), então enviamos o nome já codificado uma vez
     * e deixamos o cliente HTTP codificar a segunda. Espaço vira %20, nunca `+`,
     * porque o unquote do servidor não converte `+` em espaço.
     */
    fun percentEncode(name: String): String {
        val sb = StringBuilder()
        for (b in name.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val unreserved = (c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) ||
                (c in '0'.code..'9'.code) || c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (unreserved) sb.append(c.toChar()) else sb.append('%').append("%02X".format(c))
        }
        return sb.toString()
    }
}
