package com.example.domain.logic

import java.net.URI
import java.security.MessageDigest
import java.util.Locale

object UrlExtractor {
    private val URL_REGEX = Regex(
        """https?://(?:www\.)?[-a-zA-Z0-9@:%._+~#=]{1,256}\.[a-zA-Z0-9()]{1,63}\b(?:[-a-zA-Z0-9()@:%_+.~#?&/=!]*)""",
        RegexOption.IGNORE_CASE,
    )

    private val TRAILING_PUNCTUATION = charArrayOf('.', ',', ')', ']', '}', ';', '"', '\'', '>', '!')

    fun extractFirstUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = URL_REGEX.find(text.trim()) ?: return null
        var candidate = match.value
        while (candidate.isNotEmpty() && candidate.last() in TRAILING_PUNCTUATION) {
            if (candidate.last() == ')' && candidate.count { it == '(' } >= candidate.count { it == ')' }) {
                break
            }
            candidate = candidate.dropLast(1)
        }
        return candidate.takeIf { isValidHttpUrl(it) }
    }

    fun isValidHttpUrl(url: String): Boolean {
        return try {
            val uri = URI(url.trim())
            val scheme = uri.scheme?.lowercase(Locale.US)
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun extractDomain(url: String): String {
        return try {
            URI(url.trim()).host?.lowercase(Locale.US)?.removePrefix("www.") ?: "web"
        } catch (_: Exception) {
            "web"
        }
    }

    fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun sanitizeFileName(rawName: String, fallbackExt: String = "bin"): String {
        val cleaned = rawName
            .replace(Regex("""[\\/:*?"<>|\x00-\x1F]"""), "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trim('.')
        if (cleaned.isBlank()) {
            return "namao_download.$fallbackExt"
        }
        val maxLen = 110
        return if (cleaned.length > maxLen) {
            val dotIdx = cleaned.lastIndexOf('.')
            if (dotIdx in 1 until cleaned.length - 1) {
                val ext = cleaned.substring(dotIdx)
                val base = cleaned.substring(0, (maxLen - ext.length).coerceAtLeast(16))
                base + ext
            } else {
                cleaned.take(maxLen)
            }
        } else {
            cleaned
        }
    }

    fun formatBytes(bytes: Long?): String {
        if (bytes == null || bytes < 0L) return "Unknown size"
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unitIdx = -1
        while (value >= 1024.0 && unitIdx < units.lastIndex) {
            value /= 1024.0
            unitIdx++
        }
        return if (unitIdx <= 0) {
            String.format(Locale.US, "%.0f %s", value, units[unitIdx])
        } else {
            String.format(Locale.US, "%.1f %s", value, units[unitIdx])
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatDuration(seconds: Int?): String {
        if (seconds == null || seconds <= 0) return ""
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
    }

    fun formatEta(seconds: Long?): String {
        if (seconds == null || seconds < 0L) return "--"
        if (seconds < 60L) return "${seconds}s"
        val m = seconds / 60L
        val s = seconds % 60L
        if (m < 60L) return "${m}m ${s}s"
        val h = m / 60L
        val remM = m % 60L
        return "${h}h ${remM}m"
    }

    private val trackingParams = setOf(
        "si", "igshid", "fbclid", "_r", "utm_source", "utm_medium",
        "utm_campaign", "utm_content", "utm_term", "feature", "pp",
        "is_from_webapp", "sender_device", "share_id", "mibextid", "ref",
    )

    /**
     * Canonicalizes a URL for Flash Cache keying:
     * - Strips tracking query params (`si=`, `igshid=`, `fbclid=`, `_r=`, `utm_*`, etc.)
     * - Normalizes `youtu.be/<id>` and `m.youtube.com` -> `www.youtube.com/watch?v=<id>`
     */
    fun canonicalizeUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val parsed = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return trimmed
        val host = parsed.host?.lowercase()?.removePrefix("m.") ?: return trimmed
        val path = parsed.path?.trimEnd('/') ?: ""

        if (host == "youtu.be" && path.length > 1) {
            val videoId = path.removePrefix("/").substringBefore('/')
            return "https://www.youtube.com/watch?v=$videoId"
        }

        val normalizedHost = when (host) {
            "youtube.com", "music.youtube.com" -> "www.youtube.com"
            else -> host
        }

        val filteredQuery = parsed.rawQuery
            ?.split('&')
            ?.filter { param ->
                val key = param.substringBefore('=').lowercase()
                key.isNotBlank() && key !in trackingParams
            }
            ?.sorted()
            ?.joinToString("&")
            ?.takeIf { it.isNotBlank() }

        val scheme = parsed.scheme?.lowercase() ?: "https"
        val cleanPath = parsed.path?.takeIf { it.isNotBlank() } ?: ""
        return buildString {
            append(scheme).append("://").append(normalizedHost).append(cleanPath)
            if (filteredQuery != null) append("?").append(filteredQuery)
        }
    }

    fun formatRelativeCacheAge(cachedAtMs: Long): String {
        val ageSec = ((System.currentTimeMillis() - cachedAtMs) / 1000L).coerceAtLeast(0L)
        return when {
            ageSec < 15L -> "Cached just now"
            ageSec < 60L -> "Cached ${ageSec}s ago"
            ageSec < 3600L -> "Cached ${ageSec / 60L}m ago"
            else -> "Cached ${ageSec / 3600L}h ago"
        }
    }
}
