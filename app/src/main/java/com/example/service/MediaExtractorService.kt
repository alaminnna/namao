package com.example.service

import com.example.domain.logic.CookieFormatter
import com.example.domain.logic.DownloadRouter
import com.example.domain.logic.UrlExtractor
import com.example.domain.model.ExtractionErrorKind
import com.example.domain.model.ExtractionStage
import com.example.domain.model.FormatOption
import com.example.domain.model.MediaInfoResult
import com.example.domain.model.PlaylistEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

class MediaExtractionException(
    message: String,
    val errorKind: ExtractionErrorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
    val rawError: String = message,
) : IOException(message) {
    val suggestsCookies: Boolean
        get() = errorKind == ExtractionErrorKind.AUTH_REQUIRED
}

class MediaExtractorService(
    private val okHttpClient: OkHttpClient,
    private val cookieRepository: CookieRepository,
    private val ytDlpService: YtDlpExtractorService? = null,
) {

    suspend fun resolve(
        rawUrl: String,
        forceWithCookies: Boolean = false,
        onStage: (ExtractionStage) -> Unit = {},
    ): MediaInfoResult = withContext(Dispatchers.IO) {
        onStage(ExtractionStage.DETECTING_PLATFORM)
        val url = rawUrl.trim()
        if (!UrlExtractor.isValidHttpUrl(url)) {
            throw MediaExtractionException(
                message = "Please enter a valid http:// or https:// link.",
                errorKind = ExtractionErrorKind.UNSUPPORTED,
            )
        }

        // Strict public-first policy: only attach cookies if user enabled "Always use cookies"
        // for that site OR explicitly asked to retry with cookies.
        val cookieMatch = cookieRepository.findMatchingCookiesForUrl(
            url = url,
            requireAlwaysUseFlag = !forceWithCookies,
        )

        val result = try {
            resolveInternal(
                url = url,
                cookieSiteLabel = cookieMatch?.first,
                cookieHeader = cookieMatch?.second,
                onStage = onStage,
            )
        } catch (authErr: MediaExtractionException) {
            if (authErr.errorKind == ExtractionErrorKind.AUTH_REQUIRED && cookieMatch == null) {
                val fallbackCookie = cookieRepository.findMatchingCookiesForUrl(
                    url = url,
                    requireAlwaysUseFlag = false,
                )
                if (fallbackCookie != null) {
                    return@withContext resolveInternal(
                        url = url,
                        cookieSiteLabel = fallbackCookie.first,
                        cookieHeader = fallbackCookie.second,
                        onStage = onStage,
                    ).also { onStage(ExtractionStage.PREPARING_OPTIONS) }
                }
            }
            throw authErr
        }
        onStage(ExtractionStage.PREPARING_OPTIONS)
        result
    }

    private fun resolveInternal(
        url: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
        onStage: (ExtractionStage) -> Unit = {},
    ): MediaInfoResult {
        val domain = UrlExtractor.extractDomain(url)

        // 1. Direct .m3u8 playlist URL
        if (url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
            return resolveHlsMaster(url, domain, cookieSiteLabel, cookieHeader)
        }

        // 2. Probe headers only when the URL looks like a direct file extension
        //    (zip, mp4, pdf, apk, mp3, etc.) so webpage URLs for yt-dlp's 1,000+
        //    supported extractors don't waste 1-2s on extra Range/HEAD round-trips.
        val cleanPath = url.substringBefore('?').lowercase()
        val looksDirectFile = listOf(
            ".mp4", ".mkv", ".webm", ".mov", ".avi",
            ".mp3", ".m4a", ".aac", ".ogg", ".opus", ".wav", ".flac",
            ".zip", ".rar", ".7z", ".tar", ".gz", ".pdf", ".apk", ".iso",
            ".jpg", ".jpeg", ".png", ".webp", ".gif",
        ).any { cleanPath.endsWith(it) }
        onStage(ExtractionStage.RESOLVING_LINK)
        val probe = if (looksDirectFile && !isKnownSocialDomain(domain)) {
            probeUrl(url, cookieHeader)
        } else {
            UrlProbe(url, false, "text/html", -1L, false, null)
        }
        if (probe.isDirectDownload) {
            val fileName = probe.suggestedName ?: deriveFileNameFromUrl(url, probe.mimeType)
            val ext = fileName.substringAfterLast('.', "").lowercase().ifBlank {
                extFromMime(probe.mimeType)
            }
            val directFormat = FormatOption(
                formatId = "direct",
                ext = ext,
                resolution = when {
                    probe.mimeType.startsWith("video/") -> "Direct Video"
                    probe.mimeType.startsWith("audio/") -> "Direct Audio"
                    else -> ext.uppercase()
                },
                height = 0,
                width = 0,
                fps = 0,
                vcodec = if (probe.mimeType.startsWith("video/")) "direct" else "none",
                acodec = if (probe.mimeType.startsWith("video/") || probe.mimeType.startsWith("audio/")) "direct" else "none",
                filesize = probe.contentLength.takeIf { it > 0L },
                filesizeApprox = null,
                tbrKbps = null,
                formatNote = "Direct file (${probe.mimeType})",
                protocol = "https",
                url = probe.finalUrl,
                httpHeaders = mapOf("User-Agent" to CookieFormatter.CHROME_MOBILE_USER_AGENT),
            )
            return MediaInfoResult(
                url = url,
                title = fileName,
                uploader = domain,
                thumbnailUrl = null,
                durationSec = null,
                siteName = domain,
                cookieSiteUsed = cookieSiteLabel,
                formats = listOf(directFormat),
                isDirectFile = true,
                directMimeType = probe.mimeType,
                directFileSize = probe.contentLength.takeIf { it > 0L },
                directFileName = fileName,
                acceptsRanges = probe.acceptsRanges,
            )
        }

        // 3. Site-specific public-first extractors + collection/profile handling.
        // yt-dlp is tried first for single-video URLs (it owns redirect
        // resolution, signed-URL freshness, and per-format headers); the
        // built-in Kotlin extractors remain as fallback and still own
        // collection/profile flows yt-dlp single-video mode cannot express.
        //
        // Share/short links (facebook.com/share/r/..., fb.watch, vm.tiktok.com,
        // instagram.com/share/...) are canonicalized first: yt-dlp's Facebook
        // extractor does not understand /share/ URLs, and handing it the raw
        // share link surfaces as a bare "HTTP 400 - Could not fetch formats".
        val canonicalUrl = if (isShareOrShortLink(url, domain)) {
            resolveRedirectUrl(url, cookieHeader) ?: url
        } else {
            url
        }
        return when {
            domain.contains("tiktok.com") ->
                if (isTikTokProfileUrl(canonicalUrl)) {
                    extractTikTok(canonicalUrl, domain, cookieSiteLabel, cookieHeader)
                } else {
                    withFastPrimaryThenYtDlp(canonicalUrl, cookieHeader, onStage) { extractTikTok(canonicalUrl, domain, cookieSiteLabel, cookieHeader) }
                }
            domain.contains("youtube.com") || domain == "youtu.be" ->
                if (canonicalUrl.contains("list=")) {
                    extractYouTube(canonicalUrl, domain, cookieSiteLabel, cookieHeader)
                } else {
                    val allowMobileFallback = ytDlpService?.isAvailable() != true
                    withFastPrimaryThenYtDlp(canonicalUrl, cookieHeader, onStage) {
                        extractYouTube(canonicalUrl, domain, cookieSiteLabel, cookieHeader, allowMobileClients = allowMobileFallback)
                    }
                }
            domain.contains("instagram.com") ->
                if (isInstagramProfileUrl(canonicalUrl)) {
                    extractInstagram(canonicalUrl, domain, cookieSiteLabel, cookieHeader)
                } else {
                    withYtDlpFirst(canonicalUrl, cookieHeader, onStage) { extractInstagram(canonicalUrl, domain, cookieSiteLabel, cookieHeader) }
                }
            domain.contains("facebook.com") || domain == "fb.watch" ->
                extractFacebook(canonicalUrl, domain, cookieSiteLabel, cookieHeader, onStage)
            domain.contains("reddit.com") || domain == "redd.it" ->
                withFastPrimaryThenYtDlp(canonicalUrl, cookieHeader, onStage) { extractReddit(canonicalUrl, domain, cookieSiteLabel, cookieHeader) }
            else ->
                withYtDlpFirst(canonicalUrl, cookieHeader, onStage) { extractGenericHtml(canonicalUrl, domain, cookieSiteLabel, cookieHeader) }
        }
    }

    /**
     * Fast-path extraction: runs the direct Kotlin API/OkHttp extractor first
     * (~300-600ms) and only spawns the heavier yt-dlp Python runtime if the
     * fast extractor returns no formats or fails.
     */
    private fun withFastPrimaryThenYtDlp(
        url: String,
        cookieHeader: String?,
        onStage: (ExtractionStage) -> Unit = {},
        fastPrimary: () -> MediaInfoResult,
    ): MediaInfoResult {
        onStage(ExtractionStage.FINDING_FORMATS)
        val fastError = try {
            val fastResult = fastPrimary()
            if (fastResult.formats.isNotEmpty() || fastResult.entries.isNotEmpty()) {
                return fastResult
            }
            null
        } catch (ce: java.util.concurrent.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            t
        }

        val service = ytDlpService
        if (service != null) {
            if (!service.isAvailable()) {
                YtDlpRuntime.awaitReady(8_000L)
            }
            if (service.isAvailable()) {
                onStage(ExtractionStage.EXTRACTING_MEDIA)
                return service.extractBlocking(url, cookieHeader)
            }
        }
        if (fastError != null) throw fastError
        throw MediaExtractionException(
            message = "Could not find downloadable formats for this link.",
            errorKind = ExtractionErrorKind.NO_FORMATS,
        )
    }

    /**
     * Tries yt-dlp extraction first; any failure silently falls back to the
     * built-in extractor so a yt-dlp outage never regresses existing support.
     */
    private fun withYtDlpFirst(
        url: String,
        cookieHeader: String?,
        onStage: (ExtractionStage) -> Unit = {},
        fallback: () -> MediaInfoResult,
    ): MediaInfoResult {
        val service = ytDlpService
        var ytDlpFailure: MediaExtractionException? = null
        if (service != null) {
            // The embedded runtime warms up asynchronously at app start; an
            // eager fetch used to race it and silently land on the Kotlin
            // fallback (whose mobile-client YouTube URLs 403 in the engine).
            // Wait briefly for readiness instead of falling back instantly.
            if (!service.isAvailable()) {
                YtDlpRuntime.awaitReady(15_000L)
            }
            if (service.isAvailable()) {
                onStage(ExtractionStage.EXTRACTING_MEDIA)
                try {
                    val viaYtDlp = service.extractBlocking(url, cookieHeader)
                    if (viaYtDlp.formats.isNotEmpty() || viaYtDlp.entries.isNotEmpty()) {
                        return viaYtDlp
                    }
                    ytDlpFailure = MediaExtractionException(
                        message = "yt-dlp found no downloadable formats for this link.",
                        errorKind = ExtractionErrorKind.NO_FORMATS,
                        rawError = "yt-dlp returned 0 formats",
                    )
                } catch (e: MediaExtractionException) {
                    ytDlpFailure = e
                }
            }
        }
        onStage(ExtractionStage.FINDING_FORMATS)
        return try {
            fallback()
        } catch (fb: Throwable) {
            val primary = ytDlpFailure ?: throw fb
            // Preserve the original extractor error instead of replacing it
            // with the fallback's generic failure (e.g. Facebook's bare 400).
            val fbRaw = (fb as? MediaExtractionException)?.rawError ?: fb.message.orEmpty()
            throw MediaExtractionException(
                message = primary.message + " (fallback extractor also failed: " + fb.message + ")",
                errorKind = primary.errorKind,
                rawError = (primary.rawError + "\n--- fallback ---\n" + fbRaw).take(1200),
            )
        }
    }

    private fun extractFacebook(
        url: String,
        domain: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
        onStage: (ExtractionStage) -> Unit = {},
    ): MediaInfoResult {
        // facebook.com/share/... and fb.watch short links only become usable
        // after redirect resolution; yt-dlp performs it internally. The
        // fallback resolves the redirect first, then scrapes the canonical
        // page (previously share links fell through to the generic scraper
        // unresolved, which surfaced as "HTTP 400 - Could not fetch formats").
        return withYtDlpFirst(url, cookieHeader, onStage) {
            val canonicalUrl = resolveRedirectUrl(url, cookieHeader) ?: url
            extractGenericHtml(canonicalUrl, domain, cookieSiteLabel, cookieHeader)
        }
    }

    private fun isTikTokProfileUrl(url: String): Boolean =
        url.contains("/@", ignoreCase = true) && !url.contains("/video/", ignoreCase = true)

    private fun isInstagramProfileUrl(url: String): Boolean {
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        val segments = path.split("/").filter { it.isNotBlank() }
        if (segments.size != 1) return false
        val reserved = setOf("reel", "reels", "p", "tv", "explore", "accounts", "stories", "direct")
        return segments[0].lowercase() !in reserved
    }

    private fun extractTikTok(
        url: String,
        domain: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
    ): MediaInfoResult {
        // Resolve short links (vt.tiktok.com / vm.tiktok.com) to canonical URL first
        val canonicalUrl = if (domain.startsWith("vt.") || domain.startsWith("vm.") || url.contains("/t/")) {
            resolveRedirectUrl(url) ?: url
        } else {
            url
        }

        val profileHandle = Regex("""tiktok\.com/@([A-Za-z0-9_.]+)/?(?:\?.*)?$""")
            .find(canonicalUrl)
            ?.groupValues
            ?.getOrNull(1)

        if (!profileHandle.isNullOrBlank() && !canonicalUrl.contains("/video/") && !canonicalUrl.contains("/photo/")) {
            return extractTikTokProfile(canonicalUrl, profileHandle, cookieSiteLabel, cookieHeader)
        }

        return extractTikTokVideo(canonicalUrl, cookieSiteLabel, cookieHeader)
    }

    private fun extractTikTokProfile(
        url: String,
        handle: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
    ): MediaInfoResult {
        val rawDiagnostics = StringBuilder()

        // Try TikWM public user-posts endpoint (returns public profile videos without login)
        runCatching {
            val apiUrl = "https://www.tikwm.com/api/user/posts?unique_id=${URLEncoder.encode(handle, "UTF-8")}&count=20"
            val jsonText = fetchText(apiUrl, cookieHeader = null, referer = "https://www.tikwm.com/")
            val root = JSONObject(jsonText)
            val code = root.optInt("code", -1)
            val msg = root.optString("msg", "")
            rawDiagnostics.appendLine("tikwm_user_posts: code=$code msg=$msg")

            if (code == 0) {
                val data = root.optJSONObject("data")
                val videos = data?.optJSONArray("videos")
                if (videos != null && videos.length() > 0) {
                    val entries = mutableListOf<PlaylistEntry>()
                    for (i in 0 until videos.length()) {
                        val v = videos.optJSONObject(i) ?: continue
                        val vidId = v.optString("video_id").ifBlank { v.optString("aweme_id") }
                        if (vidId.isBlank()) continue
                        val authorObj = v.optJSONObject("author")
                        val uniqueId = authorObj?.optString("unique_id")?.ifBlank { handle } ?: handle
                        val videoPageUrl = "https://www.tiktok.com/@$uniqueId/video/$vidId"
                        val playUrl = v.optString("play").takeIf { it.startsWith("http") }
                        val hdPlayUrl = v.optString("hdplay").takeIf { it.startsWith("http") }
                        val musicUrl = v.optString("music").takeIf { it.startsWith("http") }
                        val preFormats = buildList {
                            if (hdPlayUrl != null) {
                                add(
                                    FormatOption(
                                        formatId = "tt_hd_$vidId",
                                        ext = "mp4",
                                        resolution = "1080p HD",
                                        height = 1080,
                                        width = 608,
                                        fps = 30,
                                        vcodec = "h264",
                                        acodec = "aac",
                                        filesize = v.optLong("hd_size", 0L).takeIf { it > 0L },
                                        filesizeApprox = null,
                                        tbrKbps = null,
                                        formatNote = "No watermark HD",
                                        protocol = "https",
                                        url = hdPlayUrl,
                                        httpHeaders = tiktokStreamHeaders(hdPlayUrl),
                                    ),
                                )
                            }
                            if (playUrl != null) {
                                add(
                                    FormatOption(
                                        formatId = "tt_sd_$vidId",
                                        ext = "mp4",
                                        resolution = "720p MP4",
                                        height = 720,
                                        width = 540,
                                        fps = 30,
                                        vcodec = "h264",
                                        acodec = "aac",
                                        filesize = v.optLong("size", 0L).takeIf { it > 0L },
                                        filesizeApprox = null,
                                        tbrKbps = null,
                                        formatNote = "No watermark",
                                        protocol = "https",
                                        url = playUrl,
                                        httpHeaders = tiktokStreamHeaders(playUrl),
                                    ),
                                )
                            }
                            if (musicUrl != null) {
                                add(
                                    FormatOption(
                                        formatId = "tt_mp3_$vidId",
                                        ext = "mp3",
                                        resolution = "Audio",
                                        height = 0,
                                        width = 0,
                                        fps = 0,
                                        vcodec = "none",
                                        acodec = "mp3",
                                        filesize = null,
                                        filesizeApprox = null,
                                        tbrKbps = 128.0,
                                        formatNote = "TikTok Audio",
                                        protocol = "https",
                                        url = musicUrl,
                                        httpHeaders = tiktokStreamHeaders(musicUrl),
                                    ),
                                )
                            }
                        }

                        entries += PlaylistEntry(
                            id = vidId,
                            title = v.optString("title").ifBlank { "TikTok Video #$vidId" },
                            url = videoPageUrl,
                            thumbnailUrl = v.optString("cover").takeIf { it.startsWith("http") },
                            durationSec = v.optInt("duration", 0).takeIf { it > 0 },
                            uploader = "@$uniqueId",
                            directFormats = DownloadRouter.prepareDisplayFormats(preFormats),
                        )
                    }
                    if (entries.isNotEmpty()) {
                        return MediaInfoResult(
                            url = url,
                            title = "@$handle on TikTok",
                            uploader = "${entries.size} public videos",
                            thumbnailUrl = entries.firstOrNull()?.thumbnailUrl,
                            durationSec = null,
                            siteName = "TikTok",
                            cookieSiteUsed = cookieSiteLabel,
                            formats = emptyList(),
                            entries = entries,
                        )
                    }
                }
            } else if (msg.contains("private", ignoreCase = true) || msg.contains("secret", ignoreCase = true)) {
                throw MediaExtractionException(
                    message = "@$handle appears to be a private TikTok account. Sign in with cookies to access private content.",
                    errorKind = ExtractionErrorKind.AUTH_REQUIRED,
                    rawError = rawDiagnostics.toString(),
                )
            }
        }.onFailure { err ->
            if (err is MediaExtractionException && err.errorKind == ExtractionErrorKind.AUTH_REQUIRED) throw err
            rawDiagnostics.appendLine("tikwm_user_posts_err: ${err.message}")
        }

        // Fallback: Parse TikTok profile HTML __UNIVERSAL_DATA_FOR_REHYDRATION__
        val htmlResult = runCatching { fetchText(url, cookieHeader, referer = "https://www.tiktok.com/") }
        val html = htmlResult.getOrNull().orEmpty()
        if (html.isNotBlank()) {
            val rehydration = extractScriptTagJson(html, "__UNIVERSAL_DATA_FOR_REHYDRATION__")
            if (rehydration != null) {
                val root = runCatching { JSONObject(rehydration) }.getOrNull()
                val defaultScope = root?.optJSONObject("__DEFAULT_SCOPE__")
                val userDetail = defaultScope?.optJSONObject("webapp.user-detail")
                val userInfo = userDetail?.optJSONObject("userInfo")
                val user = userInfo?.optJSONObject("user")
                val isPrivate = user?.optBoolean("privateAccount", false) == true ||
                    user?.optBoolean("secret", false) == true
                if (isPrivate) {
                    throw MediaExtractionException(
                        message = "@$handle is a private TikTok account. Sign in with cookies to view its videos.",
                        errorKind = ExtractionErrorKind.AUTH_REQUIRED,
                        rawError = "TikTok userInfo.user.privateAccount=true",
                    )
                }
            }
        } else {
            rawDiagnostics.appendLine("html_fetch: ${htmlResult.exceptionOrNull()?.message}")
        }

        throw MediaExtractionException(
            message = "Could not load public videos for @$handle right now. TikTok may be rate-limiting requests or the handle has no public posts.",
            errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
            rawError = rawDiagnostics.toString().ifBlank { "No video entries returned for @$handle" },
        )
    }

    private fun extractTikTokVideo(
        url: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
    ): MediaInfoResult {
        val rawDiagnostics = StringBuilder()

        // 1. Try TikWM public video resolver first (handles watermark-free HD + MP3 cleanly)
        runCatching {
            val apiUrl = "https://www.tikwm.com/api/?url=${URLEncoder.encode(url, "UTF-8")}&hd=1"
            val jsonText = fetchText(apiUrl, cookieHeader = null, referer = "https://www.tikwm.com/")
            val root = JSONObject(jsonText)
            val code = root.optInt("code", -1)
            val msg = root.optString("msg", "")
            rawDiagnostics.appendLine("tikwm_video: code=$code msg=$msg")

            if (code == 0) {
                val data = root.optJSONObject("data")
                if (data != null) {
                    val formats = mutableListOf<FormatOption>()
                    val hdPlay = data.optString("hdplay").takeIf { it.startsWith("http") }
                    val play = data.optString("play").takeIf { it.startsWith("http") }
                    val wmPlay = data.optString("wmplay").takeIf { it.startsWith("http") }
                    val music = data.optString("music").takeIf { it.startsWith("http") }

                    if (hdPlay != null) {
                        formats += FormatOption(
                            formatId = "hd_nowm",
                            ext = "mp4",
                            resolution = "1080p HD",
                            height = 1080,
                            width = 608,
                            fps = 30,
                            vcodec = "h264",
                            acodec = "aac",
                            filesize = data.optLong("hd_size", 0L).takeIf { it > 0L },
                            filesizeApprox = null,
                            tbrKbps = null,
                            formatNote = "No watermark HD",
                            protocol = "https",
                            url = hdPlay,
                            httpHeaders = tiktokStreamHeaders(hdPlay),
                        )
                    }
                    if (play != null) {
                        formats += FormatOption(
                            formatId = "sd_nowm",
                            ext = "mp4",
                            resolution = "720p MP4",
                            height = 720,
                            width = 540,
                            fps = 30,
                            vcodec = "h264",
                            acodec = "aac",
                            filesize = data.optLong("size", 0L).takeIf { it > 0L },
                            filesizeApprox = null,
                            tbrKbps = null,
                            formatNote = "No watermark",
                            protocol = "https",
                            url = play,
                            httpHeaders = tiktokStreamHeaders(play),
                        )
                    }
                    if (wmPlay != null) {
                        formats += FormatOption(
                            formatId = "wm_mp4",
                            ext = "mp4",
                            resolution = "540p MP4",
                            height = 540,
                            width = 540,
                            fps = 30,
                            vcodec = "h264",
                            acodec = "aac",
                            filesize = data.optLong("wm_size", 0L).takeIf { it > 0L },
                            filesizeApprox = null,
                            tbrKbps = null,
                            formatNote = "Standard (watermarked)",
                            protocol = "https",
                            url = wmPlay,
                            httpHeaders = tiktokStreamHeaders(wmPlay),
                        )
                    }
                    if (music != null) {
                        formats += FormatOption(
                            formatId = "audio_mp3",
                            ext = "mp3",
                            resolution = "Audio",
                            height = 0,
                            width = 0,
                            fps = 0,
                            vcodec = "none",
                            acodec = "mp3",
                            filesize = null,
                            filesizeApprox = null,
                            tbrKbps = 128.0,
                            formatNote = "Original sound MP3",
                            protocol = "https",
                            url = music,
                            httpHeaders = tiktokStreamHeaders(music),
                        )
                    }

                    if (formats.isNotEmpty()) {
                        val author = data.optJSONObject("author")
                        val handle = author?.optString("unique_id")?.takeIf { it.isNotBlank() }?.let { "@$it" }
                            ?: author?.optString("nickname")?.ifBlank { "TikTok" }
                            ?: "TikTok"
                        return MediaInfoResult(
                            url = url,
                            title = data.optString("title").ifBlank { "TikTok Video" },
                            uploader = handle,
                            thumbnailUrl = data.optString("cover").takeIf { it.startsWith("http") },
                            durationSec = data.optInt("duration", 0).takeIf { it > 0 },
                            siteName = "TikTok",
                            cookieSiteUsed = cookieSiteLabel,
                            formats = DownloadRouter.prepareDisplayFormats(formats),
                        )
                    }
                }
            } else if (msg.contains("private", ignoreCase = true) || msg.contains("login", ignoreCase = true)) {
                throw MediaExtractionException(
                    message = "This TikTok video is private or restricted. Sign in with cookies to access it.",
                    errorKind = ExtractionErrorKind.AUTH_REQUIRED,
                    rawError = rawDiagnostics.toString(),
                )
            }
        }.onFailure { err ->
            if (err is MediaExtractionException && err.errorKind == ExtractionErrorKind.AUTH_REQUIRED) throw err
            rawDiagnostics.appendLine("tikwm_err: ${err.message}")
        }

        // 2. Fallback: parse TikTok HTML rehydration JSON directly
        val html = runCatching { fetchText(url, cookieHeader, referer = "https://www.tiktok.com/") }.getOrNull().orEmpty()
        if (html.isNotBlank()) {
            val jsonStr = extractScriptTagJson(html, "__UNIVERSAL_DATA_FOR_REHYDRATION__")
            if (jsonStr != null) {
                runCatching {
                    val root = JSONObject(jsonStr)
                    val scope = root.optJSONObject("__DEFAULT_SCOPE__")
                    val detail = scope?.optJSONObject("webapp.video-detail")
                    val statusCode = detail?.optInt("statusCode", 0) ?: 0
                    if (statusCode == 10222 || statusCode == 10221) {
                        throw MediaExtractionException(
                            message = "This TikTok video is private or friends-only.",
                            errorKind = ExtractionErrorKind.AUTH_REQUIRED,
                            rawError = "TikTok webapp.video-detail statusCode=$statusCode",
                        )
                    }
                    val itemStruct = detail?.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
                    val video = itemStruct?.optJSONObject("video")
                    val playAddr = video?.optString("playAddr").orEmpty()
                    val downloadAddr = video?.optString("downloadAddr").orEmpty()
                    val formats = mutableListOf<FormatOption>()
                    val h = video?.optInt("height", 1080) ?: 1080
                    val w = video?.optInt("width", 608) ?: 608
                    if (downloadAddr.startsWith("http")) {
                        formats += FormatOption(
                            formatId = "tt_html_dl",
                            ext = "mp4",
                            resolution = "${w}x$h",
                            height = h,
                            width = w,
                            fps = 30,
                            vcodec = "h264",
                            acodec = "aac",
                            filesize = null,
                            filesizeApprox = null,
                            tbrKbps = null,
                            formatNote = "Direct MP4",
                            protocol = "https",
                            url = downloadAddr,
                            httpHeaders = tiktokStreamHeaders(downloadAddr),
                        )
                    }
                    if (playAddr.startsWith("http") && playAddr != downloadAddr) {
                        formats += FormatOption(
                            formatId = "tt_html_play",
                            ext = "mp4",
                            resolution = "${w}x$h",
                            height = h,
                            width = w,
                            fps = 30,
                            vcodec = "h264",
                            acodec = "aac",
                            filesize = null,
                            filesizeApprox = null,
                            tbrKbps = null,
                            formatNote = "Stream MP4",
                            protocol = "https",
                            url = playAddr,
                            httpHeaders = tiktokStreamHeaders(playAddr),
                        )
                    }
                    if (formats.isNotEmpty()) {
                        return MediaInfoResult(
                            url = url,
                            title = itemStruct?.optString("desc")?.ifBlank { "TikTok Video" } ?: "TikTok Video",
                            uploader = itemStruct?.optJSONObject("author")?.optString("uniqueId")?.let { "@$it" } ?: "TikTok",
                            thumbnailUrl = video?.optString("cover")?.takeIf { it.startsWith("http") },
                            durationSec = video?.optInt("duration", 0)?.takeIf { it > 0 },
                            siteName = "TikTok",
                            cookieSiteUsed = cookieSiteLabel,
                            formats = DownloadRouter.prepareDisplayFormats(formats),
                        )
                    }
                }.onFailure { if (it is MediaExtractionException) throw it }
            }
        }

        throw MediaExtractionException(
            message = "Could not extract formats for this TikTok link right now. Please retry or check the URL.",
            errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
            rawError = rawDiagnostics.toString().ifBlank { "TikTok extraction returned 0 formats for $url" },
        )
    }

    private fun extractYouTube(
        url: String,
        domain: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
        allowMobileClients: Boolean = true,
    ): MediaInfoResult {
        val listId = Regex("""[?&]list=([a-zA-Z0-9_-]+)""").find(url)?.groupValues?.getOrNull(1)
        val videoId = extractYouTubeId(url)
        if (videoId == null && !listId.isNullOrBlank()) {
            return extractYouTubePlaylist(url, listId, cookieSiteLabel, cookieHeader)
        }

        var title = "YouTube Video"
        var uploader = "YouTube"
        var thumbnail: String? = videoId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
        var durationSec: Int? = null
        val formats = mutableListOf<FormatOption>()
        val rawDiagnostics = StringBuilder()

        // 1. Public-first InnerTube clients, ordered by whether their URLs are
        //    plain-HTTP downloadable (verified live against googlevideo):
        //    TVHTML5 embed and WEB return ranged-HTTP URLs mdm-engine can fetch;
        //    ANDROID_VR/IOS/ANDROID mobile-client URLs are SABR/PO-gated and
        //    answer 403 to plain range requests (VR immediately, iOS after the
        //    first ~10 MB chunk), so they are last-resort only.
        if (videoId != null) {
            val desktopClients = listOf(
                YouTubeClientProfile(
                    clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                    clientVersion = "2.0",
                    userAgent = CookieFormatter.CHROME_MOBILE_USER_AGENT,
                    isMobileClient = false,
                    isEmbedded = true,
                ),
                YouTubeClientProfile(
                    clientName = "WEB",
                    clientVersion = "2.20260115.09.00",
                    userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36",
                    isMobileClient = false,
                ),
            )
            val mobileClients = if (allowMobileClients) {
                listOf(
                    YouTubeClientProfile(
                        clientName = "IOS",
                        clientVersion = "20.10.4",
                        userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_2 like Mac OS X)",
                        isMobileClient = true,
                    ),
                    YouTubeClientProfile(
                        clientName = "ANDROID_VR",
                        clientVersion = "1.60.19",
                        userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                        isMobileClient = true,
                        androidSdkVersion = 32,
                    ),
                    YouTubeClientProfile(
                        clientName = "ANDROID",
                        clientVersion = "20.10.38",
                        userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                        isMobileClient = true,
                        androidSdkVersion = 34,
                    ),
                )
            } else {
                emptyList()
            }
            val clients = desktopClients + mobileClients
            // Fire TVHTML5 + WEB InnerTube requests in parallel for sub-second resolution
            val parallelDesktop = desktopClients.map { profile ->
                profile to java.util.concurrent.CompletableFuture.supplyAsync {
                    fetchYouTubeInnerTube(videoId, profile, cookieHeader, rawDiagnostics)
                }
            }
            for ((idx, profile) in clients.withIndex()) {
                val playerRoot = if (idx < parallelDesktop.size) {
                    runCatching { parallelDesktop[idx].second.get() }.getOrNull()
                } else {
                    fetchYouTubeInnerTube(videoId, profile, cookieHeader, rawDiagnostics)
                }
                if (playerRoot != null) {
                    val playability = playerRoot.optJSONObject("playabilityStatus")
                    val status = playability?.optString("status", "OK") ?: "OK"
                    val reason = playability?.optString("reason", "").orEmpty()
                    rawDiagnostics.appendLine("innertube_${profile.clientName}: status=$status reason=$reason")

                    if (status.equals("LOGIN_REQUIRED", ignoreCase = true) ||
                        reason.contains("age", ignoreCase = true) ||
                        reason.contains("Sign in to confirm your age", ignoreCase = true)
                    ) {
                        if (profile == clients.last() && formats.isEmpty()) {
                            throw MediaExtractionException(
                                message = "This YouTube video requires sign-in or age verification.",
                                errorKind = ExtractionErrorKind.AUTH_REQUIRED,
                                rawError = rawDiagnostics.toString(),
                            )
                        }
                        continue
                    }

                    val details = playerRoot.optJSONObject("videoDetails")
                    if (details != null) {
                        title = details.optString("title", title).ifBlank { title }
                        uploader = details.optString("author", uploader).ifBlank { uploader }
                        durationSec = details.optString("lengthSeconds").toIntOrNull()
                        val thumbs = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                        val bestThumb = thumbs?.optJSONObject((thumbs.length() - 1).coerceAtLeast(0))?.optString("url")
                        if (!bestThumb.isNullOrBlank()) thumbnail = bestThumb
                    }
                    val streamingData = playerRoot.optJSONObject("streamingData")
                    if (streamingData != null) {
                        val parsedBefore = formats.size
                        parseYouTubeFormatArray(
                            array = streamingData.optJSONArray("formats"),
                            out = formats,
                            userAgent = profile.userAgent,
                            isMobileClient = profile.isMobileClient,
                        )
                        parseYouTubeFormatArray(
                            array = streamingData.optJSONArray("adaptiveFormats"),
                            out = formats,
                            userAgent = profile.userAgent,
                            isMobileClient = profile.isMobileClient,
                        )
                        val hlsManifest = streamingData.optString("hlsManifestUrl")
                        if (hlsManifest.isNotBlank() && formats.size == parsedBefore) {
                            formats += FormatOption(
                                formatId = "hls_auto",
                                ext = "mp4",
                                resolution = "Adaptive HLS",
                                height = 1080,
                                width = 1920,
                                fps = 30,
                                vcodec = "h264",
                                acodec = "aac",
                                filesize = null,
                                filesizeApprox = null,
                                tbrKbps = 2500.0,
                                formatNote = "HLS adaptive stream",
                                protocol = "m3u8",
                                url = hlsManifest,
                                httpHeaders = mapOf("User-Agent" to profile.userAgent),
                            )
                        }
                        if (formats.size > parsedBefore) break
                    }
                }
            }
        }

        // 2. Fallback: parse HTML ytInitialPlayerResponse
        if (formats.isEmpty()) {
            val html = runCatching { fetchText(url, cookieHeader, referer = "https://www.youtube.com/") }.getOrNull().orEmpty()
            val playerJson = extractJsonObjectAfterMarker(html, "ytInitialPlayerResponse = ")
            if (playerJson != null) {
                runCatching {
                    val root = JSONObject(playerJson)
                    val playability = root.optJSONObject("playabilityStatus")
                    val status = playability?.optString("status", "OK") ?: "OK"
                    val reason = playability?.optString("reason", "").orEmpty()
                    if (status.equals("LOGIN_REQUIRED", ignoreCase = true) ||
                        reason.contains("age", ignoreCase = true)
                    ) {
                        throw MediaExtractionException(
                            message = "This video requires YouTube sign-in or age confirmation.",
                            errorKind = ExtractionErrorKind.AUTH_REQUIRED,
                            rawError = "ytInitialPlayerResponse: status=$status reason=$reason",
                        )
                    }
                    val details = root.optJSONObject("videoDetails")
                    if (details != null) {
                        title = details.optString("title", title).ifBlank { title }
                        uploader = details.optString("author", uploader).ifBlank { uploader }
                        durationSec = details.optString("lengthSeconds").toIntOrNull()
                    }
                    val streamingData = root.optJSONObject("streamingData")
                    if (streamingData != null) {
                        parseYouTubeFormatArray(
                            array = streamingData.optJSONArray("formats"),
                            out = formats,
                            userAgent = CookieFormatter.CHROME_MOBILE_USER_AGENT,
                            isMobileClient = false,
                        )
                        parseYouTubeFormatArray(
                            array = streamingData.optJSONArray("adaptiveFormats"),
                            out = formats,
                            userAgent = CookieFormatter.CHROME_MOBILE_USER_AGENT,
                            isMobileClient = false,
                        )
                    }
                }.onFailure { if (it is MediaExtractionException) throw it }
            }
        }

        if (formats.isEmpty()) {
            throw MediaExtractionException(
                message = "Could not extract direct unencrypted YouTube streams (YouTube returned bot-check or ciphered streams).",
                errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
                rawError = rawDiagnostics.toString().ifBlank { "No playable format URLs in InnerTube/HTML response" },
            )
        }

        // Only hit oembed if InnerTube metadata fell short (saves a blocking network RTT)
        if (title == "YouTube Video" || uploader == "YouTube") {
            runCatching {
                val encoded = URLEncoder.encode(url, "UTF-8")
                val oembedJson = fetchText("https://www.youtube.com/oembed?url=$encoded&format=json", null)
                val obj = JSONObject(oembedJson)
                title = obj.optString("title", title).ifBlank { title }
                uploader = obj.optString("author_name", uploader).ifBlank { uploader }
                thumbnail = obj.optString("thumbnail_url", thumbnail ?: "").takeIf { it.isNotBlank() } ?: thumbnail
            }
        }

        val prepared = DownloadRouter.prepareDisplayFormats(formats)

        return MediaInfoResult(
            url = url,
            title = title,
            uploader = uploader,
            thumbnailUrl = thumbnail,
            durationSec = durationSec,
            siteName = "YouTube",
            cookieSiteUsed = cookieSiteLabel,
            formats = prepared,
        )
    }

    private data class YouTubeClientProfile(
        val clientName: String,
        val clientVersion: String,
        val userAgent: String,
        val isMobileClient: Boolean,
        val androidSdkVersion: Int? = null,
        val isEmbedded: Boolean = false,
    )

    private fun fetchYouTubeInnerTube(
        videoId: String,
        profile: YouTubeClientProfile,
        cookieHeader: String?,
        rawDiagnostics: StringBuilder,
    ): JSONObject? {
        return runCatching {
            val payload = JSONObject().apply {
                put(
                    "context",
                    JSONObject().apply {
                        put(
                            "client",
                            JSONObject().apply {
                                put("clientName", profile.clientName)
                                put("clientVersion", profile.clientVersion)
                                put("hl", "en")
                                put("gl", "US")
                                profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
                                if (profile.clientName == "ANDROID_VR") {
                                    put("deviceMake", "Oculus")
                                    put("deviceModel", "Quest 3")
                                    put("osName", "Android")
                                    put("osVersion", "12L")
                                }
                                profile.isEmbedded.takeIf { it }?.let {
                                    put("clientScreen", "EMBED")
                                }
                            },
                        )
                        if (profile.isEmbedded) {
                            put(
                                "thirdParty",
                                JSONObject().put("embedUrl", "https://www.youtube.com/"),
                            )
                        }
                    },
                )
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .post(body)
                .header("User-Agent", profile.userAgent)
                .apply {
                    if (!profile.isMobileClient) {
                        header("Origin", "https://www.youtube.com")
                        header("Referer", "https://www.youtube.com/watch?v=$videoId")
                    }
                    if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader)
                }
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    rawDiagnostics.appendLine("innertube_${profile.clientName} HTTP ${resp.code}")
                    return@runCatching null
                }
                JSONObject(resp.body?.string().orEmpty())
            }
        }.onFailure {
            rawDiagnostics.appendLine("innertube_${profile.clientName}_err: ${it.message}")
        }.getOrNull()
    }

    private fun extractYouTubePlaylist(
        url: String,
        listId: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
    ): MediaInfoResult {
        val html = fetchText("https://www.youtube.com/playlist?list=$listId", cookieHeader, referer = "https://www.youtube.com/")
        val dataJson = extractJsonObjectAfterMarker(html, "ytInitialData = ")
        val entries = mutableListOf<PlaylistEntry>()
        var playlistTitle = "YouTube Playlist"

        if (dataJson != null) {
            runCatching {
                val root = JSONObject(dataJson)
                playlistTitle = root.optJSONObject("metadata")
                    ?.optJSONObject("playlistMetadataRenderer")
                    ?.optString("title", playlistTitle) ?: playlistTitle
                val matches = Regex(""""playlistVideoRenderer":\{"videoId":"([a-zA-Z0-9_-]{11})".*?"title":\{"runs":\[\{"text":"([^"]+)"""").findAll(dataJson)
                matches.take(30).forEach { m ->
                    val vid = m.groupValues[1]
                    val title = decodeHtmlEntities(m.groupValues[2])
                    entries += PlaylistEntry(
                        id = vid,
                        title = title,
                        url = "https://www.youtube.com/watch?v=$vid",
                        thumbnailUrl = "https://i.ytimg.com/vi/$vid/hqdefault.jpg",
                    )
                }
            }
        }

        if (entries.isEmpty()) {
            throw MediaExtractionException(
                message = "No public videos found in this YouTube playlist.",
                errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
            )
        }

        return MediaInfoResult(
            url = url,
            title = playlistTitle,
            uploader = "${entries.size} videos",
            thumbnailUrl = entries.firstOrNull()?.thumbnailUrl,
            durationSec = null,
            siteName = "YouTube",
            cookieSiteUsed = cookieSiteLabel,
            formats = emptyList(),
            entries = entries.distinctBy { it.id },
        )
    }

    private fun parseYouTubeFormatArray(
        array: JSONArray?,
        out: MutableList<FormatOption>,
        userAgent: String,
        isMobileClient: Boolean,
    ) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val directUrl = item.optString("url")
            if (directUrl.isBlank() || directUrl.contains("storyboard", ignoreCase = true)) continue
            val mime = item.optString("mimeType", "video/mp4")
            if (mime.contains("mhtml", ignoreCase = true) || mime.startsWith("image/", ignoreCase = true)) continue
            val isDrc = item.optBoolean("isDrc", false) || item.optString("xtags").contains("drc=1", ignoreCase = true)
            if (isDrc) continue

            val ext = when {
                mime.contains("webm", ignoreCase = true) -> "webm"
                mime.contains("mp4", ignoreCase = true) -> if (mime.startsWith("audio")) "m4a" else "mp4"
                else -> "mp4"
            }
            val codecs = mime.substringAfter("codecs=\"", "").substringBefore("\"").ifBlank { ext }
            val isAudio = mime.startsWith("audio/")
            val hasAudio = !isAudio && codecs.contains(",")
            val height = item.optInt("height", 0)
            val width = item.optInt("width", 0)
            val fps = item.optInt("fps", 30)
            val bitrateBps = item.optLong("bitrate", 0L)
            val contentLength = item.optString("contentLength").toLongOrNull()

            // Crucial: Mobile InnerTube (ANDROID_VR / IOS / ANDROID) googlevideo.com URLs
            // frequently return HTTP 403 if a web Referer header is sent!
            val streamHeaders = if (isMobileClient) {
                mapOf("User-Agent" to userAgent)
            } else {
                mapOf("User-Agent" to userAgent, "Referer" to "https://www.youtube.com/")
            }

            out += FormatOption(
                formatId = item.optInt("itag", i).toString(),
                ext = ext,
                resolution = if (isAudio) "Audio" else if (height > 0) "${width}x$height" else item.optString("qualityLabel", "Video"),
                height = height,
                width = width,
                fps = if (isAudio) 0 else fps,
                vcodec = if (isAudio) "none" else codecs.substringBefore(",").trim(),
                acodec = if (isAudio) codecs else if (hasAudio) codecs.substringAfter(",").trim() else "none",
                filesize = contentLength,
                filesizeApprox = if (contentLength == null && bitrateBps > 0L) (bitrateBps / 8L) * 60L else null,
                tbrKbps = if (bitrateBps > 0L) bitrateBps / 1000.0 else null,
                formatNote = item.optString("qualityLabel", if (isAudio) "Audio stream" else ""),
                protocol = "https",
                url = directUrl,
                httpHeaders = streamHeaders,
            )
        }
    }

    private fun extractInstagram(
        url: String,
        domain: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
    ): MediaInfoResult {
        val html = fetchText(url, cookieHeader, referer = "https://www.instagram.com/")
        val formats = mutableListOf<FormatOption>()

        // Check embedded video_versions JSON first
        val videoMatches = Regex(""""url":"(https:[^"]+\.mp4[^"]*)"[^}]*"width":(\d+)[^}]*"height":(\d+)""").findAll(html)
        videoMatches.forEachIndexed { idx, m ->
            val rawVideoUrl = m.groupValues[1].replace("\\u0026", "&").replace("\\/", "/")
            val w = m.groupValues[2].toIntOrNull() ?: 720
            val h = m.groupValues[3].toIntOrNull() ?: 1280
            formats += FormatOption(
                formatId = "ig_${h}p_$idx",
                ext = "mp4",
                resolution = "${w}x$h",
                height = h,
                width = w,
                fps = 30,
                vcodec = "h264",
                acodec = "aac",
                filesize = null,
                filesizeApprox = null,
                tbrKbps = null,
                formatNote = "Instagram MP4",
                protocol = "https",
                url = rawVideoUrl,
                httpHeaders = mapOf(
                    "User-Agent" to CookieFormatter.CHROME_MOBILE_USER_AGENT,
                    "Referer" to "https://www.instagram.com/",
                ),
            )
        }

        val ogVideo = extractMeta(html, "og:video:secure_url") ?: extractMeta(html, "og:video")
        if (!ogVideo.isNullOrBlank()) {
            formats += FormatOption(
                formatId = "ig_og",
                ext = "mp4",
                resolution = "Instagram Video",
                height = 1080,
                width = 608,
                fps = 30,
                vcodec = "h264",
                acodec = "aac",
                filesize = null,
                filesizeApprox = null,
                tbrKbps = null,
                formatNote = "MP4",
                protocol = "https",
                url = decodeHtmlEntities(ogVideo),
                httpHeaders = mapOf(
                    "User-Agent" to CookieFormatter.CHROME_MOBILE_USER_AGENT,
                    "Referer" to "https://www.instagram.com/",
                ),
            )
        }

        if (formats.isEmpty()) {
            val verifiedPrivate = html.contains("\"is_private\":true") ||
                html.contains("\"login_required\"")
            throw MediaExtractionException(
                message = if (verifiedPrivate) {
                    "This Instagram post or account is private and requires login cookies."
                } else {
                    "Instagram did not expose a direct public media stream for this link."
                },
                errorKind = if (verifiedPrivate) ExtractionErrorKind.AUTH_REQUIRED else ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
                rawError = "Instagram extraction found 0 video URLs (verifiedPrivate=$verifiedPrivate)",
            )
        }

        val title = extractMeta(html, "og:title")?.let(::decodeHtmlEntities) ?: "Instagram Media"
        val thumb = extractMeta(html, "og:image")?.let(::decodeHtmlEntities)
        return MediaInfoResult(
            url = url,
            title = title,
            uploader = "Instagram",
            thumbnailUrl = thumb,
            durationSec = null,
            siteName = "Instagram",
            cookieSiteUsed = cookieSiteLabel,
            formats = DownloadRouter.prepareDisplayFormats(formats),
        )
    }

    private fun extractReddit(
        url: String,
        domain: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
    ): MediaInfoResult {
        val cleanUrl = url.substringBefore('?').trimEnd('/')
        val jsonUrl = "$cleanUrl.json"
        val jsonText = runCatching { fetchText(jsonUrl, cookieHeader, referer = "https://www.reddit.com/") }.getOrNull()
        if (!jsonText.isNullOrBlank() && jsonText.trimStart().startsWith("[")) {
            val arr = JSONArray(jsonText)
            val post = arr.optJSONObject(0)
                ?.optJSONObject("data")
                ?.optJSONArray("children")
                ?.optJSONObject(0)
                ?.optJSONObject("data")
            if (post != null) {
                val title = post.optString("title", "Reddit Media")
                val author = post.optString("author", "Reddit")
                val thumb = post.optString("thumbnail").takeIf { it.startsWith("http") }
                val redditVideo = post.optJSONObject("secure_media")?.optJSONObject("reddit_video")
                    ?: post.optJSONObject("media")?.optJSONObject("reddit_video")
                if (redditVideo != null) {
                    val formats = mutableListOf<FormatOption>()
                    val hlsUrl = redditVideo.optString("hls_url")
                    val fallbackUrl = redditVideo.optString("fallback_url")
                    val height = redditVideo.optInt("height", 720)
                    val width = redditVideo.optInt("width", 1280)
                    val duration = redditVideo.optInt("duration", 0).takeIf { it > 0 }
                    if (hlsUrl.isNotBlank()) {
                        formats += FormatOption(
                            formatId = "hls",
                            ext = "mp4",
                            resolution = "${width}x$height",
                            height = height,
                            width = width,
                            fps = 30,
                            vcodec = "h264",
                            acodec = "aac",
                            filesize = null,
                            filesizeApprox = null,
                            tbrKbps = null,
                            formatNote = "Video + Audio (HLS)",
                            protocol = "m3u8",
                            url = hlsUrl,
                        )
                    }
                    if (fallbackUrl.isNotBlank()) {
                        formats += FormatOption(
                            formatId = "mp4_direct",
                            ext = "mp4",
                            resolution = "${width}x$height",
                            height = height,
                            width = width,
                            fps = 30,
                            vcodec = "h264",
                            acodec = "aac",
                            filesize = null,
                            filesizeApprox = null,
                            tbrKbps = null,
                            formatNote = "MP4 direct stream",
                            protocol = "https",
                            url = fallbackUrl,
                        )
                    }
                    if (formats.isNotEmpty()) {
                        return MediaInfoResult(
                            url = url,
                            title = title,
                            uploader = "u/$author",
                            thumbnailUrl = thumb,
                            durationSec = duration,
                            siteName = "Reddit",
                            cookieSiteUsed = cookieSiteLabel,
                            formats = DownloadRouter.sortFormatsDescending(formats),
                        )
                    }
                }
            }
        }
        return extractGenericHtml(url, domain, cookieSiteLabel, cookieHeader)
    }

    private fun extractGenericHtml(
        url: String,
        domain: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
    ): MediaInfoResult {
        val html = fetchText(url, cookieHeader, maxBytes = 1_500_000, referer = "https://$domain/")
        val baseUri = URI(url)

        val title = extractMeta(html, "og:title")
            ?: extractMeta(html, "twitter:title")
            ?: Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(html)?.groupValues?.get(1)?.trim()?.let { decodeHtmlEntities(it) }
            ?: domain

        val uploader = extractMeta(html, "og:site_name")
            ?: extractMeta(html, "author")
            ?: domain

        val thumbnail = extractMeta(html, "og:image")
            ?: extractMeta(html, "twitter:image")

        val formats = mutableListOf<FormatOption>()

        val ogVideo = extractMeta(html, "og:video:secure_url")
            ?: extractMeta(html, "og:video:url")
            ?: extractMeta(html, "og:video")
        if (!ogVideo.isNullOrBlank() && (ogVideo.contains(".mp4") || ogVideo.contains(".webm") || ogVideo.contains(".m3u8"))) {
            val resolved = baseUri.resolve(decodeHtmlEntities(ogVideo)).toString()
            val ext = if (resolved.contains(".m3u8")) "mp4" else resolved.substringBefore('?').substringAfterLast('.', "mp4").take(5)
            formats += FormatOption(
                formatId = "og_video",
                ext = ext,
                resolution = "Page Video",
                height = 720,
                width = 1280,
                fps = 30,
                vcodec = "h264",
                acodec = "aac",
                filesize = null,
                filesizeApprox = null,
                tbrKbps = null,
                formatNote = "OpenGraph media",
                protocol = if (resolved.contains(".m3u8")) "m3u8" else "https",
                url = resolved,
                httpHeaders = mapOf("Referer" to url),
            )
        }

        val mediaRegex = Regex(
            """<(?:video|audio|source)[^>]+src=["']([^"']+)["'][^>]*>""",
            RegexOption.IGNORE_CASE,
        )
        mediaRegex.findAll(html).forEachIndexed { idx, match ->
            val src = match.groupValues[1]
            if (src.isBlank() || src.startsWith("blob:")) return@forEachIndexed
            val resolved = runCatching { baseUri.resolve(decodeHtmlEntities(src)).toString() }.getOrNull() ?: return@forEachIndexed
            val tag = match.value.lowercase()
            val isAudio = tag.startsWith("<audio") || resolved.contains(".mp3") || resolved.contains(".m4a") || resolved.contains(".ogg")
            val ext = resolved.substringBefore('?').substringAfterLast('.', if (isAudio) "mp3" else "mp4")
                .lowercase().take(5)
            if (resolved.contains(".m3u8", ignoreCase = true)) {
                val hlsText = runCatching { fetchText(resolved, cookieHeader, referer = url) }.getOrNull()
                if (!hlsText.isNullOrBlank()) {
                    formats += parseM3u8Variants(resolved, hlsText)
                    return@forEachIndexed
                }
            }
            formats += FormatOption(
                formatId = "html_media_$idx",
                ext = ext,
                resolution = if (isAudio) "Audio" else "Embedded Video",
                height = if (isAudio) 0 else 720,
                width = if (isAudio) 0 else 1280,
                fps = if (isAudio) 0 else 30,
                vcodec = if (isAudio) "none" else "h264",
                acodec = "aac",
                filesize = null,
                filesizeApprox = null,
                tbrKbps = null,
                formatNote = "HTML5 ${if (isAudio) "audio" else "video"}",
                protocol = "https",
                url = resolved,
                httpHeaders = mapOf("Referer" to url),
            )
        }

        // Strict public-first rule: NEVER guess "requires login" from generic nav-bar words like "login"/"Sign in".
        if (formats.isEmpty()) {
            throw MediaExtractionException(
                message = "No direct video, audio, or downloadable file was found on this page.",
                errorKind = ExtractionErrorKind.UNSUPPORTED,
                rawError = "Parsed $domain (${html.length} chars): no og:video, m3u8, or HTML5 media tags found.",
            )
        }

        return MediaInfoResult(
            url = url,
            title = decodeHtmlEntities(title),
            uploader = decodeHtmlEntities(uploader),
            thumbnailUrl = thumbnail,
            durationSec = null,
            siteName = domain,
            cookieSiteUsed = cookieSiteLabel,
            formats = DownloadRouter.sortFormatsDescending(formats.distinctBy { it.url }),
        )
    }

    private fun resolveHlsMaster(
        url: String,
        domain: String,
        cookieSiteLabel: String?,
        cookieHeader: String?,
    ): MediaInfoResult {
        val text = fetchText(url, cookieHeader)
        val formats = parseM3u8Variants(url, text)
        val title = deriveFileNameFromUrl(url, "video/mp4").substringBeforeLast('.')
        return MediaInfoResult(
            url = url,
            title = title.ifBlank { "HLS Stream" },
            uploader = domain,
            thumbnailUrl = null,
            durationSec = null,
            siteName = domain,
            cookieSiteUsed = cookieSiteLabel,
            formats = DownloadRouter.sortFormatsDescending(formats),
        )
    }

    private fun parseM3u8Variants(baseUrl: String, playlist: String): List<FormatOption> {
        val baseUri = URI(baseUrl)
        val lines = playlist.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val variants = mutableListOf<FormatOption>()

        for (i in lines.indices) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val nextUrl = lines.getOrNull(i + 1)?.takeIf { !it.startsWith("#") } ?: continue
                val resolved = baseUri.resolve(nextUrl).toString()
                val resMatch = Regex("""RESOLUTION=(\d+)x(\d+)""").find(line)
                val w = resMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val h = resMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0
                val bw = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.get(1)?.toDoubleOrNull()
                val fps = Regex("""FRAME-RATE=([\d.]+)""").find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.toInt() ?: 30
                variants += FormatOption(
                    formatId = "hls_${h}p_$i",
                    ext = "mp4",
                    resolution = if (h > 0) "${w}x$h" else "HLS Stream",
                    height = h,
                    width = w,
                    fps = fps,
                    vcodec = "h264",
                    acodec = "aac",
                    filesize = null,
                    filesizeApprox = null,
                    tbrKbps = bw?.div(1000.0),
                    formatNote = "HLS adaptive stream",
                    protocol = "m3u8",
                    url = resolved,
                )
            }
        }

        if (variants.isEmpty() && lines.any { !it.startsWith("#") }) {
            variants += FormatOption(
                formatId = "hls_default",
                ext = "mp4",
                resolution = "HLS Stream",
                height = 720,
                width = 1280,
                fps = 30,
                vcodec = "h264",
                acodec = "aac",
                filesize = null,
                filesizeApprox = null,
                tbrKbps = null,
                formatNote = "HLS stream",
                protocol = "m3u8",
                url = baseUrl,
            )
        }
        return variants
    }

    private data class UrlProbe(
        val finalUrl: String,
        val isDirectDownload: Boolean,
        val mimeType: String,
        val contentLength: Long,
        val acceptsRanges: Boolean,
        val suggestedName: String?,
    )

    private fun probeUrl(url: String, cookieHeader: String?): UrlProbe {
        // 1-RTT Range probe first (faster than HEAD and immediately validates Accept-Ranges + total size)
        val getReq = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-0")
            .header("User-Agent", CookieFormatter.CHROME_MOBILE_USER_AGENT)
            .apply { if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader) }
            .build()

        runCatching {
            okHttpClient.newCall(getReq).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    return UrlProbe(url, false, "text/html", -1L, false, null)
                }
                if (resp.isSuccessful || resp.code == 206) {
                    val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                    val disp = resp.header("Content-Disposition").orEmpty()
                    val rangeTotal = resp.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                    val len = if (rangeTotal > 0L) rangeTotal else resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val isDirect = isDirectMimeOrDisposition(mime, disp, url)
                    return UrlProbe(
                        finalUrl = resp.request.url.toString(),
                        isDirectDownload = isDirect,
                        mimeType = mime.ifBlank { "application/octet-stream" },
                        contentLength = len,
                        acceptsRanges = resp.code == 206 || resp.header("Accept-Ranges")?.contains("bytes", true) == true,
                        suggestedName = parseContentDispositionName(disp),
                    )
                }
            }
        }

        val headReq = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", CookieFormatter.CHROME_MOBILE_USER_AGENT)
            .apply { if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader) }
            .build()

        return runCatching {
            okHttpClient.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                    val disp = resp.header("Content-Disposition").orEmpty()
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val ranges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                    val isDirect = isDirectMimeOrDisposition(mime, disp, url)
                    UrlProbe(
                        finalUrl = resp.request.url.toString(),
                        isDirectDownload = isDirect,
                        mimeType = mime.ifBlank { "application/octet-stream" },
                        contentLength = len,
                        acceptsRanges = ranges,
                        suggestedName = parseContentDispositionName(disp),
                    )
                } else {
                    UrlProbe(url, false, "text/html", -1L, false, null)
                }
            }
        }.getOrElse {
            UrlProbe(url, false, "text/html", -1L, false, null)
        }
    }

    private fun resolveRedirectUrl(url: String, cookieHeader: String? = null): String? {
        return runCatching {
            val referer = runCatching {
                val uri = URI(url)
                "${uri.scheme}://${uri.host}/"
            }.getOrNull()
            // Desktop Chrome headers: Facebook answers bare/mobile-UA requests
            // to /share/ links with HTTP 400 (verified live), while a full
            // browser header set gets the 302 to the canonical reel/video URL.
            val req = Request.Builder()
                .url(url)
                .get()
                .header("Range", "bytes=0-0")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "none")
                .apply {
                    if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader)
                    if (!referer.isNullOrBlank()) header("Referer", referer)
                }
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                resp.request.url.toString()
            }
        }.getOrNull()
    }

    private fun isDirectMimeOrDisposition(mime: String, disposition: String, url: String): Boolean {
        if (disposition.contains("attachment", ignoreCase = true)) return true
        if (mime.isNotBlank() && !mime.contains("text/html") && !mime.contains("application/xhtml")) {
            return mime.startsWith("video/") ||
                mime.startsWith("audio/") ||
                mime.startsWith("application/") ||
                mime.startsWith("image/")
        }
        val cleanPath = url.substringBefore('?').lowercase()
        val directExts = listOf(".mp4", ".mkv", ".webm", ".mp3", ".m4a", ".zip", ".pdf", ".apk", ".tar", ".gz", ".iso", ".7z")
        return directExts.any { cleanPath.endsWith(it) }
    }

    private fun parseContentDispositionName(header: String): String? {
        if (header.isBlank()) return null
        val utf8 = Regex("""filename\*=UTF-8''([^;]+)""", RegexOption.IGNORE_CASE).find(header)
            ?.groupValues?.get(1)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        if (!utf8.isNullOrBlank()) return utf8.trim('"')
        val plain = Regex("""filename="?([^";]+)"?""", RegexOption.IGNORE_CASE).find(header)
            ?.groupValues?.get(1)
        return plain?.trim()
    }

    private fun deriveFileNameFromUrl(url: String, mimeType: String): String {
        val pathSegment = runCatching { URI(url).path?.substringAfterLast('/') }.getOrNull().orEmpty()
        val decoded = runCatching { URLDecoder.decode(pathSegment, "UTF-8") }.getOrElse { pathSegment }
        if (decoded.isNotBlank() && decoded.contains('.')) {
            return UrlExtractor.sanitizeFileName(decoded)
        }
        val ext = extFromMime(mimeType)
        val base = decoded.ifBlank { "namao_file" }
        return UrlExtractor.sanitizeFileName("$base.$ext", ext)
    }

    private fun extFromMime(mime: String): String = when {
        mime.contains("mp4") -> "mp4"
        mime.contains("webm") -> "webm"
        mime.contains("mpeg") -> "mp3"
        mime.contains("ogg") -> "ogg"
        mime.contains("pdf") -> "pdf"
        mime.contains("zip") -> "zip"
        mime.contains("android.package-archive") -> "apk"
        mime.contains("png") -> "png"
        mime.contains("jpeg") -> "jpg"
        else -> "bin"
    }

    private fun fetchText(
        url: String,
        cookieHeader: String?,
        maxBytes: Int = 1_500_000,
        referer: String? = null,
    ): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", CookieFormatter.CHROME_MOBILE_USER_AGENT)
            .header("Accept", "text/html,application/json,application/xhtml+xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .apply {
                if (!referer.isNullOrBlank()) header("Referer", referer)
                if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader)
            }
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) {
                throw MediaExtractionException(
                    message = "Authentication required (HTTP 401). Sign in via Accounts & Cookies to access this resource.",
                    errorKind = ExtractionErrorKind.AUTH_REQUIRED,
                    rawError = "HTTP 401 Unauthorized on $url",
                )
            }
            if (resp.code == 403) {
                throw MediaExtractionException(
                    message = "Host blocked automated access (HTTP 403). Try retrying or use cookies if this is private.",
                    errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
                    rawError = "HTTP 403 Forbidden on $url",
                )
            }
            if (resp.code == 429) {
                throw MediaExtractionException(
                    message = "Rate limited by host (HTTP 429). Please wait a moment and retry.",
                    errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
                    rawError = "HTTP 429 Too Many Requests on $url",
                )
            }
            if (!resp.isSuccessful) {
                throw MediaExtractionException(
                    message = "Server returned HTTP ${resp.code}",
                    errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
                    rawError = "HTTP ${resp.code} on $url",
                )
            }
            val body = resp.body ?: return ""
            val source = body.source()
            source.request(maxBytes.toLong())
            val buffer = source.buffer
            val bytesToRead = minOf(buffer.size, maxBytes.toLong())
            return buffer.snapshot().substring(0, bytesToRead.toInt()).utf8()
        }
    }

    private fun tiktokStreamHeaders(streamUrl: String): Map<String, String> = buildMap {
        put("User-Agent", CookieFormatter.CHROME_MOBILE_USER_AGENT)
        when {
            streamUrl.contains("tikwm", ignoreCase = true) -> put("Referer", "https://www.tikwm.com/")
            streamUrl.contains("tiktok", ignoreCase = true) -> put("Referer", "https://www.tiktok.com/")
        }
    }

    private fun extractScriptTagJson(html: String, scriptId: String): String? {
        val pattern = Regex(
            """<script[^>]+id=["']$scriptId["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        return pattern.find(html)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun extractYouTubeId(url: String): String? {
        val patterns = listOf(
            Regex("""[?&]v=([a-zA-Z0-9_-]{11})"""),
            Regex("""youtu\.be/([a-zA-Z0-9_-]{11})"""),
            Regex("""youtube\.com/shorts/([a-zA-Z0-9_-]{11})"""),
        )
        return patterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }
    }

    private fun extractMeta(html: String, property: String): String? {
        val p1 = Regex(
            """<meta[^>]+(?:property|name)=["']$property["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
        if (!p1.isNullOrBlank()) return p1
        return Regex(
            """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$property["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
    }

    private fun extractJsonObjectAfterMarker(html: String, marker: String): String? {
        val idx = html.indexOf(marker)
        if (idx < 0) return null
        val start = html.indexOf('{', idx + marker.length)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until html.length) {
            val ch = html[i]
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && inString) {
                escape = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '{') depth++
                else if (ch == '}') {
                    depth--
                    if (depth == 0) return html.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("\\u0026", "&")
            .trim()
    }

    companion object {
        /** Hosts whose URLs are pages, never probe-able files. Pure; unit-tested. */
        fun isKnownSocialDomain(domain: String): Boolean =
            domain.contains("tiktok.com") ||
                domain.contains("youtube.com") || domain == "youtu.be" ||
                domain.contains("instagram.com") ||
                domain.contains("facebook.com") || domain == "fb.watch" ||
                domain.contains("reddit.com") || domain == "redd.it"

        /**
         * Share/short links that only become usable after redirect resolution:
         * `facebook.com/share/r/...`, `fb.watch/...`, `vm.tiktok.com/...`,
         * `vt.tiktok.com/...`, `instagram.com/share/...`. Pure; unit-tested.
         */
        fun isShareOrShortLink(url: String, domain: String): Boolean {
            val lower = url.lowercase()
            return when {
                domain.contains("facebook.com") -> "/share/" in lower
                domain == "fb.watch" -> true
                domain.contains("tiktok.com") ->
                    domain.startsWith("vm.") || domain.startsWith("vt.") || "/t/" in lower
                domain.contains("instagram.com") -> "/share/" in lower
                else -> false
            }
        }
    }
}
