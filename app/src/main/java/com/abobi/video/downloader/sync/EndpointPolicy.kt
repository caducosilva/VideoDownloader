package com.abobi.video.downloader.sync

import java.net.URI

/**
 * Regra de quais endereços podem receber o token e os arquivos.
 *
 * HTTPS vale para qualquer host. HTTP (texto puro) só vale para a rede local: loopback,
 * faixas privadas RFC 1918, link-local, CGNAT do Tailscale (100.64.0.0/10) e nomes `.local`.
 * Assim, mesmo que um endereço errado seja digitado, o token nunca vai em claro pela internet.
 */
object EndpointPolicy {
    /** Normaliza e valida. Devolve `null` se o endereço não for aceitável. */
    fun normalize(raw: String): Endpoint? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null || (uri.rawPath ?: "").isNotEmpty() && uri.rawPath != "/") return null
        if (scheme == "http" && !isLocalHost(host)) return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return Endpoint("$scheme://$host$port")
    }

    fun isLocalHost(host: String): Boolean {
        val h = host.removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h.endsWith(".local")) return true
        if (h == "::1") return true
        val parts = h.split('.')
        if (parts.size != 4) return false
        val n = parts.map { it.toIntOrNull() ?: return false }
        if (n.any { it !in 0..255 }) return false
        return when {
            n[0] == 127 -> true
            n[0] == 10 -> true
            n[0] == 192 && n[1] == 168 -> true
            n[0] == 172 && n[1] in 16..31 -> true
            n[0] == 169 && n[1] == 254 -> true
            n[0] == 100 && n[1] in 64..127 -> true
            else -> false
        }
    }

    /** `host:porta`, usado para conferir a quais servidores o token pertence. */
    fun originOf(endpoint: Endpoint): String =
        endpoint.baseUrl.substringAfter("://")
}
