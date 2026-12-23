package com.scout.notifier.util

import java.net.URI
import java.security.MessageDigest
import java.util.Locale

object HashUtils {

    private val TRACKING_PARAM_PREFIXES = listOf("utm_", " hsa_")
    private val TRACKING_PARAMS = setOf(
        "fbclid", "gclid", "dclid", "msclkid", "mc_cid", "mc_eid", "ref", "ref_src", "si"
    )

    fun sha256Short(input: String, length: Int = 32): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.trim().toByteArray(Charsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            for (b in digest) {
                append(String.format(Locale.US, "%02x", b))
            }
        }
        return hex.take(length.coerceIn(12, 64))
    }

    fun normalizeUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            val uri = URI(trimmed)
            val scheme = (uri.scheme ?: "https").lowercase(Locale.US)
            val host = (uri.host ?: return trimmed).lowercase(Locale.US).removePrefix("www.")
            val portPart = if (uri.port != -1 && uri.port != 80 && uri.port != 443) ":${uri.port}" else ""
            val path = (uri.rawPath ?: "").trimEnd('/').ifEmpty { "" }
            val filteredQuery = uri.rawQuery
                ?.split("&")
                ?.filter { param ->
                    val key = param.substringBefore("=").lowercase(Locale.US)
                    key.isNotEmpty() &&
                        key !in TRACKING_PARAMS &&
                        TRACKING_PARAM_PREFIXES.none { key.startsWith(it.trim()) }
                }
                ?.sorted()
                ?.joinToString("&")
                ?.takeIf { it.isNotEmpty() }

            buildString {
                append(scheme).append("://").append(host).append(portPart).append(path)
                if (filteredQuery != null) {
                    append("?").append(filteredQuery)
                }
            }
        } catch (_: Exception) {
            trimmed
        }
    }

    fun computeItemHash(url: String?, title: String): String {
        val normalizedUrl = normalizeUrl(url)
        val canonical = if (!normalizedUrl.isNullOrBlank()) {
            normalizedUrl
        } else {
            title.trim().lowercase(Locale.US).replace(Regex("\\s+"), " ")
        }
        return sha256Short(canonical)
    }

    fun extractSourceName(rawUrl: String?, fallback: String = "Web"): String {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return fallback
        return try {
            val host = URI(trimmed).host?.lowercase(Locale.US)?.removePrefix("www.")
            host?.takeIf { it.isNotBlank() } ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }
}
