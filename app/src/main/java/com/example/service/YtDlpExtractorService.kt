package com.example.service

import android.content.Context
import android.util.Log
import com.example.domain.model.ExtractionErrorKind
import com.example.domain.model.FormatOption
import com.example.domain.model.MediaInfoResult
import com.example.domain.model.PlaylistEntry
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.net.URI

/**
 * Lazily initializes the embedded yt-dlp Python runtime on a background
 * thread at app start. Extraction calls check [isReady] and degrade to the
 * built-in Kotlin extractors when the runtime is unavailable (e.g. an ABI
 * the bundled Python does not cover).
 */
object YtDlpRuntime {
    private const val TAG = "YtDlpRuntime"

    @Volatile
    var isReady: Boolean = false
        private set

    @Volatile
    private var started: Boolean = false

    fun start(context: Context) {
        if (started) return
        started = true
        val appContext = context.applicationContext
        Thread {
            // Let the first frame(s) win the startup race: Python extraction
            // is CPU-heavy and extraction awaits readiness anyway.
            try {
                Thread.sleep(600L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            val ok = runCatching {
                YoutubeDL.init(appContext)
                true
            }.onFailure { Log.w(TAG, "yt-dlp init failed", it) }.getOrDefault(false)
            isReady = ok
            Log.i(TAG, "yt-dlp runtime ready=$ok version=${runCatching { YoutubeDL.getInstance().version(appContext) }.getOrNull()}")
            if (ok) {
                maybeAutoUpdate(appContext)
            }
        }.start()
    }

    private fun maybeAutoUpdate(appContext: Context) {
        val prefs = appContext.getSharedPreferences("namao_ytdlp_prefs", Context.MODE_PRIVATE)
        val lastCheck = prefs.getLong("last_update_check_ms", 0L)
        val now = System.currentTimeMillis()
        if (now - lastCheck < 12L * 60L * 60L * 1000L) return
        prefs.edit().putLong("last_update_check_ms", now).apply()
        runCatching {
            val status = YoutubeDL.getInstance().updateYoutubeDL(appContext, YoutubeDL.UpdateChannel.NIGHTLY)
            Log.i(TAG, "yt-dlp auto-update status=$status version=${YoutubeDL.getInstance().version(appContext)}")
        }.onFailure {
            Log.w(TAG, "yt-dlp auto-update failed (will retry later)", it)
        }
    }

    fun forceUpdate(appContext: Context): String {
        if (!isReady) {
            YoutubeDL.init(appContext)
            isReady = true
        }
        val status = YoutubeDL.getInstance().updateYoutubeDL(appContext, YoutubeDL.UpdateChannel.NIGHTLY)
        val ver = runCatching { YoutubeDL.getInstance().version(appContext) }.getOrNull().orEmpty()
        appContext.getSharedPreferences("namao_ytdlp_prefs", Context.MODE_PRIVATE)
            .edit().putLong("last_update_check_ms", System.currentTimeMillis()).apply()
        return "$status${if (ver.isNotBlank()) " ($ver)" else ""}"
    }

    /**
     * Blocks (IO thread) until the runtime reports ready or [timeoutMs]
     * elapses. Extraction calls this instead of racing the async warm-up
     * and silently degrading to weaker fallback extractors.
     */
    fun awaitReady(timeoutMs: Long = 15_000L): Boolean {
        if (isReady) return true
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isReady) return true
            try {
                Thread.sleep(200L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return isReady
            }
        }
        return isReady
    }
}

/**
 * yt-dlp based media extraction (metadata + format enumeration only).
 *
 * Downloading is intentionally NOT done here: callers hand the fresh format
 * URL plus its HTTP headers to the MDM download engine.
 */
class YtDlpExtractorService(private val context: Context) {

    fun isAvailable(): Boolean = YtDlpRuntime.isReady

    /**
     * Blocking extraction (call from IO context). Throws
     * [MediaExtractionException] on failure so callers can fall back to the
     * built-in site extractors.
     */
    fun extractBlocking(url: String, cookieHeader: String?): MediaInfoResult {
        if (!YtDlpRuntime.isReady) {
            throw MediaExtractionException(
                message = "yt-dlp runtime is not ready yet. Please retry in a moment.",
                errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
            )
        }
        val cookieFile = if (!cookieHeader.isNullOrBlank()) {
            writeCookiesFile(cookieHeader, url)
        } else {
            null
        }
        // Retry ladder: default (web) first; on 403/network fall to the
        // tv_embedded client, whose URLs are plain-HTTP range downloadable
        // (verified live). iOS/Android/Android-VR mobile-client URLs are
        // SABR/PO-gated and 403 under plain range requests, so they are
        // deliberately NOT in the ladder. Retries only fire on 403/network
        // kinds — genuine failures fail fast instead of tripling latency.
        val isYouTube = url.contains("youtube.com", ignoreCase = true) || url.contains("youtu.be", ignoreCase = true)
        val extractorArgAttempts = if (isYouTube) {
            listOf(
                null,
                "youtube:player_client=tv_embedded,web",
                "youtube:player_client=web",
            )
        } else {
            listOf(null)
        }
        var lastFailure: MediaExtractionException? = null
        var json: String? = null
        for ((attempt, extractorArgs) in extractorArgAttempts.withIndex()) {
            val request = YoutubeDLRequest(normalizeYtDlpUrl(url)).apply {
                addOption("--no-update")
                addOption("--no-warnings")
                addOption("--force-ipv4")
                addOption("--geo-bypass")
                addOption("--no-check-formats")
                addOption("--dump-single-json")
                addOption("--no-playlist")
                addOption("-R", "1")
                addOption("--socket-timeout", "12")
                if (extractorArgs != null) {
                    addOption("--extractor-args", extractorArgs)
                }
                cookieFile?.let { addOption("--cookies", it.absolutePath) }
            }
            try {
                json = YoutubeDL.getInstance().execute(request).out
                break
            } catch (e: Exception) {
                val failure = toMediaExtractionException(e)
                lastFailure = failure
                val retryable = failure.errorKind == ExtractionErrorKind.HTTP_403 ||
                    failure.errorKind == ExtractionErrorKind.NETWORK
                if (!retryable || attempt == extractorArgAttempts.lastIndex) {
                    throw failure
                }
            }
        }
        val jsonText = json ?: throw (lastFailure
            ?: MediaExtractionException("yt-dlp extraction failed.", ExtractionErrorKind.EXTRACTOR_OR_NETWORK))
        val result = parseYtDlpJson(
            originalUrl = url,
            jsonStr = jsonText,
            cookieSiteUsed = if (!cookieHeader.isNullOrBlank()) "cookies" else null,
        )
        if (result.formats.isEmpty() && result.entries.isEmpty()) {
            throw MediaExtractionException(
                message = "yt-dlp found no downloadable formats for this link.",
                errorKind = ExtractionErrorKind.NO_FORMATS,
                rawError = "yt-dlp returned 0 formats",
            )
        }
        return result
    }

    private fun toMediaExtractionException(e: Exception): MediaExtractionException {
        val raw = e.message?.take(600).orEmpty()
        val kind = classifyYtDlpError(raw)
        return MediaExtractionException(
            message = when (kind) {
                ExtractionErrorKind.AUTH_REQUIRED ->
                    "This content requires sign-in. Add valid cookies for this site and retry."
                ExtractionErrorKind.HTTP_403 ->
                    "The site refused the request (HTTP 403). The download URLs may be blocked or expired — retry."
                ExtractionErrorKind.HTTP_429 ->
                    "The site is rate-limiting requests (HTTP 429). Wait a moment and retry."
                ExtractionErrorKind.HTTP_400 ->
                    "The site rejected the request (HTTP 400). The link may be malformed or expired."
                ExtractionErrorKind.NETWORK ->
                    "Network error while extracting. Check your connection and retry."
                else -> "yt-dlp extraction failed. ${raw.ifBlank { e.javaClass.simpleName }}"
            },
            errorKind = kind,
            rawError = raw,
        )
    }

    private fun writeCookiesFile(cookieHeader: String, url: String): File? {
        return runCatching {
            val host = runCatching { URI(url).host }.getOrNull().orEmpty()
            val domain = "." + host.removePrefix("www.").ifBlank { "example.com" }
            val content = StringBuilder("# Netscape HTTP Cookie File\n# Generated by Namao for yt-dlp\n\n")
            cookieHeader.split(";").forEach { pair ->
                val trimmed = pair.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    val name = trimmed.substring(0, eq).trim()
                    val value = trimmed.substring(eq + 1).trim()
                    if (name.isNotEmpty()) {
                        content.append("$domain\tTRUE\t/\tTRUE\t0\t$name\t$value\n")
                    }
                }
            }
            if (content.length <= "# Netscape HTTP Cookie File\n# Generated by Namao for yt-dlp\n\n".length) {
                null
            } else {
                File(context.cacheDir, "namao_ytdlp_cookies.txt").apply { writeText(content.toString()) }
            }
        }.getOrNull()
    }

    companion object {
        /**
         * Maps raw yt-dlp/extractor stderr onto NAMAO's structured kinds.
         * Pure function, unit-tested. Order matters: an HTTP status wins
         * over the auth vocabulary that often accompanies it.
         */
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

        /** Mirrors Kite's normalization: youtu.be short links and `si` tracking params. */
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

        /**
         * Maps a yt-dlp `--dump-single-json` payload to Namao's models.
         * Pure function (no Android runtime), covered by unit tests.
         *
         * Format rules:
         * - DASH segment formats (http_dash_segments) are skipped: they are not
         *   plain downloadable files.
         * - HLS formats keep their manifest URL and `m3u8` protocol so routing
         *   sends them to the HLS playlist downloader, never the file engine.
         * - Per-format `http_headers` win over top-level ones.
         */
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
                val topUrl = root.optString("url").takeIf { it.isNotBlank() }
                if (topUrl != null) {
                    val height = root.optDouble("height", 0.0).toInt()
                    formats += FormatOption(
                        formatId = root.optString("format_id").ifBlank { "best" },
                        ext = root.optString("ext").ifBlank { "mp4" },
                        resolution = root.optString("resolution").ifBlank { if (height > 0) "${height}p" else "" },
                        height = height,
                        width = root.optDouble("width", 0.0).toInt(),
                        fps = root.optDouble("fps", 0.0).toInt(),
                        vcodec = root.optString("vcodec").ifBlank { "none" },
                        acodec = root.optString("acodec").ifBlank { "none" },
                        filesize = root.longValueOrNull("filesize"),
                        filesizeApprox = root.longValueOrNull("filesize_approx"),
                        tbrKbps = root.doubleOrNull("tbr"),
                        formatNote = root.optString("format_note"),
                        protocol = root.optString("protocol").ifBlank { "https" },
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
                    val entryUrl = e.optString("webpage_url").ifBlank { e.optString("url") }
                    if (entryUrl.isBlank()) continue
                    entries += PlaylistEntry(
                        id = e.optString("id"),
                        title = e.optString("title").ifBlank { "Video ${i + 1}" },
                        url = entryUrl,
                        thumbnailUrl = e.optString("thumbnail").takeIf { it.isNotBlank() },
                        durationSec = e.intValueOrNull("duration"),
                        uploader = e.optString("uploader").takeIf { it.isNotBlank() }
                            ?: e.optString("channel").takeIf { it.isNotBlank() },
                    )
                }
            }

            return MediaInfoResult(
                url = root.optString("webpage_url").ifBlank { originalUrl },
                title = root.optString("title").ifBlank { "Media" },
                uploader = root.optString("uploader").ifBlank {
                    root.optString("channel").ifBlank { "Unknown" }
                },
                thumbnailUrl = root.optString("thumbnail").takeIf { it.isNotBlank() },
                durationSec = root.intValueOrNull("duration"),
                siteName = root.optString("extractor_key").ifBlank {
                    root.optString("extractor").ifBlank { "yt-dlp" }
                },
                cookieSiteUsed = cookieSiteUsed,
                formats = com.example.domain.logic.DownloadRouter.prepareDisplayFormats(formats),
                entries = entries,
            )
        }

        private fun headersToMap(obj: JSONObject): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optString(key)
                if (value.isNotBlank()) map[key] = value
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
}
