package com.example.service

import com.example.domain.logic.DownloadRouter
import com.example.domain.model.ExtractionErrorKind
import com.example.domain.model.FormatOption
import com.example.domain.model.MediaInfoResult
import com.example.domain.model.PlaylistEntry
import org.json.JSONObject

/**
 * Pure-Kotlin yt-dlp JSON/error parser shared across both `full` and `lite` flavors
 * (no dependency on the embedded Python/youtubedl-android runtime).
 */
object YtDlpParser {

    fun classifyYtDlpError(raw: String): ExtractionErrorKind {
        val lower = raw.lowercase()
        return when {
            "429" in lower || "too many requests" in lower || "rate-limit" in lower || "rate limit" in lower ->
                ExtractionErrorKind.HTTP_429
            "403" in lower || "forbidden" in lower -> ExtractionErrorKind.HTTP_403
            "400" in lower || "bad request" in lower -> ExtractionErrorKind.HTTP_400
            "timed out" in lower || "timeout" in lower || "connection reset" in lower ||
                "name or service not known" in lower || "failed to resolve" in lower ||
                "network is unreachable" in lower -> ExtractionErrorKind.NETWORK
            "sign in" in lower || "log in" in lower || "login" in lower ||
                "cookies are needed" in lower || "age-gate" in lower || "age gate" in lower ||
                "private video" in lower || "account required" in lower ||
                "members-only" in lower || "premium only" in lower -> ExtractionErrorKind.AUTH_REQUIRED
            "unsupported url" in lower || "no extractor" in lower || "not supported" in lower ->
                ExtractionErrorKind.UNSUPPORTED
            "no formats" in lower || "no media" in lower || "could not find" in lower ->
                ExtractionErrorKind.NO_FORMATS
            else -> ExtractionErrorKind.EXTRACTOR_OR_NETWORK
        }
    }

    fun normalizeYtDlpUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val lower = trimmed.lowercase()
        if ("youtu.be/" in lower) {
            val videoId = trimmed.substringAfterLast("/").substringBefore("?").substringBefore("&")
            if (videoId.isNotEmpty()) {
                val params = trimmed.substringAfter("?", "")
                    .split("&")
                    .filter { it.isNotBlank() && !it.startsWith("si=") }
                return buildString {
                    append("https://www.youtube.com/watch?v=")
                    append(videoId)
                    params.forEach { param -> append("&"); append(param) }
                }
            }
        }
        if ("youtube.com/" in lower && "si=" in trimmed) {
            return trimmed.replace(Regex("&?si=[^&]*"), "")
                .replace("?&", "?")
                .trimEnd('?', '&')
        }
        return trimmed
    }

    fun parseYtDlpJson(originalUrl: String, jsonStr: String, cookieSiteUsed: String?): MediaInfoResult {
        val root = JSONObject(jsonStr)
        val topHeaders = root.optJSONObject("http_headers")?.let { headersToMap(it) } ?: emptyMap()

        val formats = mutableListOf<FormatOption>()
        val formatsArray = root.optJSONArray("formats")
        if (formatsArray != null) {
            for (i in 0 until formatsArray.length()) {
                val f = formatsArray.optJSONObject(i) ?: continue
                val protocolRaw = f.optCleanString("protocol")
                val extRaw = f.optCleanString("ext").ifBlank { "mp4" }
                val vcodecRaw = f.optCleanString("vcodec").ifBlank { "none" }
                if (protocolRaw.contains("dash", ignoreCase = true)) continue
                if (extRaw.equals("mhtml", ignoreCase = true) ||
                    protocolRaw.equals("mhtml", ignoreCase = true) ||
                    vcodecRaw.equals("images", ignoreCase = true)
                ) {
                    continue
                }

                val manifestUrl = f.optCleanString("manifest_url").takeIf { it.isNotBlank() }
                val directUrl = f.optCleanString("url").takeIf { it.isNotBlank() }
                val isHls = protocolRaw.contains("m3u8", ignoreCase = true) ||
                    (manifestUrl?.contains(".m3u8", ignoreCase = true) == true)
                val formatUrl = when {
                    isHls -> manifestUrl ?: directUrl
                    else -> directUrl ?: manifestUrl
                } ?: continue

                val headers = LinkedHashMap<String, String>(topHeaders)
                f.optJSONObject("http_headers")?.let { headers.putAll(headersToMap(it)) }

                val height = f.optDouble("height", 0.0).toInt()
                val width = f.optDouble("width", 0.0).toInt()
                val fps = f.optDouble("fps", 0.0).toInt()
                val vbr = f.doubleOrNull("vbr")
                val abr = f.doubleOrNull("abr")
                val tbr = f.doubleOrNull("tbr") ?: listOfNotNull(vbr, abr).sum().takeIf { it > 0.0 }

                formats += FormatOption(
                    formatId = f.optCleanString("format_id").ifBlank { "yt-dlp-$i" },
                    ext = extRaw,
                    resolution = f.optCleanString("resolution").ifBlank { if (height > 0) "${height}p" else "" },
                    height = height,
                    width = width,
                    fps = fps,
                    vcodec = vcodecRaw,
                    acodec = f.optCleanString("acodec").ifBlank { "none" },
                    filesize = f.longValueOrNull("filesize"),
                    filesizeApprox = f.longValueOrNull("filesize_approx"),
                    tbrKbps = tbr,
                    formatNote = f.optCleanString("format_note"),
                    protocol = if (isHls) "m3u8" else protocolRaw.ifBlank { "https" },
                    url = formatUrl,
                    httpHeaders = headers,
                )
            }
        }

        if (formats.isEmpty()) {
            val topUrl = root.optCleanString("url").takeIf { it.isNotBlank() }
            if (topUrl != null) {
                val height = root.optDouble("height", 0.0).toInt()
                formats += FormatOption(
                    formatId = root.optCleanString("format_id").ifBlank { "best" },
                    ext = root.optCleanString("ext").ifBlank { "mp4" },
                    resolution = root.optCleanString("resolution").ifBlank { if (height > 0) "${height}p" else "" },
                    height = height,
                    width = root.optDouble("width", 0.0).toInt(),
                    fps = root.optDouble("fps", 0.0).toInt(),
                    vcodec = root.optCleanString("vcodec").ifBlank { "none" },
                    acodec = root.optCleanString("acodec").ifBlank { "none" },
                    filesize = root.longValueOrNull("filesize"),
                    filesizeApprox = root.longValueOrNull("filesize_approx"),
                    tbrKbps = root.doubleOrNull("tbr"),
                    formatNote = root.optCleanString("format_note"),
                    protocol = root.optCleanString("protocol").ifBlank { "https" },
                    url = topUrl,
                    httpHeaders = topHeaders,
                )
            }
        }

        val entries = mutableListOf<PlaylistEntry>()
        val entriesArray = root.optJSONArray("entries")
        if (entriesArray != null) {
            for (i in 0 until entriesArray.length()) {
                val e = entriesArray.optJSONObject(i) ?: continue
                val entryUrl = e.optCleanString("webpage_url").ifBlank { e.optCleanString("url") }
                if (entryUrl.isBlank()) continue
                entries += PlaylistEntry(
                    id = e.optCleanString("id"),
                    title = e.optCleanString("title").ifBlank { "Video ${i + 1}" },
                    url = entryUrl,
                    thumbnailUrl = e.optCleanString("thumbnail").takeIf { it.isNotBlank() },
                    durationSec = e.intValueOrNull("duration"),
                    uploader = e.optCleanString("uploader").takeIf { it.isNotBlank() }
                        ?: e.optCleanString("channel").takeIf { it.isNotBlank() },
                )
            }
        }

        return MediaInfoResult(
            url = root.optCleanString("webpage_url").ifBlank { originalUrl },
            title = root.optCleanString("title").ifBlank { "Media" },
            uploader = root.optCleanString("uploader").ifBlank {
                root.optCleanString("channel").ifBlank { "Unknown" }
            },
            thumbnailUrl = root.optCleanString("thumbnail").takeIf { it.isNotBlank() },
            durationSec = root.intValueOrNull("duration"),
            siteName = root.optCleanString("extractor_key").ifBlank {
                root.optCleanString("extractor").ifBlank { "yt-dlp" }
            },
            cookieSiteUsed = cookieSiteUsed,
            formats = DownloadRouter.prepareDisplayFormats(formats),
            entries = entries,
        )
    }

    private fun headersToMap(obj: JSONObject): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.optString(key)
            if (value.isNotBlank() && !value.equals("null", ignoreCase = true)) map[key] = value
        }
        return map
    }

    private fun JSONObject.optCleanString(key: String): String {
        if (isNull(key) || !has(key)) return ""
        val v = optString(key)
        return if (v.equals("null", ignoreCase = true)) "" else v
    }

    private fun JSONObject.doubleOrNull(key: String): Double? {
        if (isNull(key) || !has(key)) return null
        return optDouble(key).takeIf { it > 0.0 }
    }

    private fun JSONObject.longValueOrNull(key: String): Long? {
        if (isNull(key) || !has(key)) return null
        return optLong(key).takeIf { it > 0L }
    }

    private fun JSONObject.intValueOrNull(key: String): Int? {
        if (isNull(key) || !has(key)) return null
        return optInt(key).takeIf { it > 0 }
    }
}
