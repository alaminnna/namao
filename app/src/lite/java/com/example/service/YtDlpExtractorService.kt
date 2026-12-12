package com.example.service

import android.content.Context
import com.example.domain.model.ExtractionErrorKind
import com.example.domain.model.MediaInfoResult

/**
 * Lite-flavor no-op stub for yt-dlp runtime (excludes the 16.8 MB Python/yt-dlp payload
 * so the Lite APK stays well under 20 MB).
 */
object YtDlpRuntime {
    val isReady: Boolean = false
    fun start(@Suppress("UNUSED_PARAMETER") context: Context) = Unit
    fun awaitReady(@Suppress("UNUSED_PARAMETER") timeoutMs: Long = 15_000L): Boolean = false
    fun forceUpdate(@Suppress("UNUSED_PARAMETER") appContext: Context): String =
        "Not bundled in Lite APK (install Full APK for 1,000+ yt-dlp sites)"
}

class YtDlpExtractorService(@Suppress("UNUSED_PARAMETER") private val context: Context) {
    fun isAvailable(): Boolean = false

    fun extractBlocking(
        @Suppress("UNUSED_PARAMETER") url: String,
        @Suppress("UNUSED_PARAMETER") cookieHeader: String?,
    ): MediaInfoResult {
        throw MediaExtractionException(
            message = "yt-dlp is not bundled in the Lite APK.",
            errorKind = ExtractionErrorKind.UNSUPPORTED,
        )
    }

    companion object {
        fun classifyYtDlpError(raw: String): ExtractionErrorKind = YtDlpParser.classifyYtDlpError(raw)
        fun normalizeYtDlpUrl(rawUrl: String): String = YtDlpParser.normalizeYtDlpUrl(rawUrl)
        fun parseYtDlpJson(originalUrl: String, jsonStr: String, cookieSiteUsed: String?): MediaInfoResult =
            YtDlpParser.parseYtDlpJson(originalUrl, jsonStr, cookieSiteUsed)
    }
}
