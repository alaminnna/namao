package com.example.service

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * Lite-flavor stub for yt-dlp downloader.
 */
class YtDlpDownloadEngine(@Suppress("UNUSED_PARAMETER") private val context: Context) {
    suspend fun download(
        downloadId: String,
        sourceUrl: String,
        formatId: String,
        ext: String,
        destTempFile: File,
        knownTotalBytes: Long,
        cookieHeader: String?,
        speedLimitKbpsProvider: () -> Int,
        onProgress: suspend (EngineProgress) -> Unit,
    ) {
        throw IOException("yt-dlp engine is not bundled in the Lite APK.")
    }
}
