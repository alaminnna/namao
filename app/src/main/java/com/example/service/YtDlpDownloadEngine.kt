package com.example.service

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URI

/**
 * yt-dlp built-in downloader engine (opt-in alternative to the default MDM
 * engine). Uses yt-dlp's native Python HTTP/fragment/HLS downloaders,
 * supporting SABR/DASH/HLS/cookies out of the box.
 *
 * When a synthesized `mux_<id>` (Video+Audio) format is requested, it
 * downloads the video-only and audio-only streams separately via yt-dlp
 * and merges them with Android [MediaMuxerHelper] (no ffmpeg binary needed).
 */
class YtDlpDownloadEngine(private val context: Context) {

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
    ) = withContext(Dispatchers.IO) {
        if (!YtDlpRuntime.awaitReady(15_000L)) {
            throw IOException("yt-dlp runtime is not ready yet. Please retry in a moment.")
        }

        val cookieFile = if (!cookieHeader.isNullOrBlank()) {
            writeCookiesFile(cookieHeader, sourceUrl)
        } else {
            null
        }

        try {
            if (formatId.startsWith("mux_")) {
                val videoFmtId = formatId.removePrefix("mux_")
                val tempDir = destTempFile.parentFile ?: context.filesDir
                val videoTemp = File(tempDir, "ytdlp_vid_${downloadId}.$ext")
                val audioExt = if (ext.equals("webm", true)) "webm" else "m4a"
                val audioTemp = File(tempDir, "ytdlp_aud_${downloadId}.$audioExt")

                try {
                    executeSingle(
                        processId = "${downloadId}_vid",
                        sourceUrl = sourceUrl,
                        formatSelector = videoFmtId,
                        outputFile = videoTemp,
                        knownTotalBytes = knownTotalBytes,
                        cookieFile = cookieFile,
                        speedLimitKbpsProvider = speedLimitKbpsProvider,
                        onProgress = { p ->
                            onProgress(
                                p.copy(
                                    bytesDone = (p.bytesDone * 0.90).toLong(),
                                ),
                            )
                        },
                    )

                    val audioSelector = if (ext.equals("webm", true)) {
                        "bestaudio[ext=webm]/bestaudio"
                    } else {
                        "bestaudio[ext=m4a]/bestaudio"
                    }
                    executeSingle(
                        processId = "${downloadId}_aud",
                        sourceUrl = sourceUrl,
                        formatSelector = audioSelector,
                        outputFile = audioTemp,
                        knownTotalBytes = -1L,
                        cookieFile = cookieFile,
                        speedLimitKbpsProvider = speedLimitKbpsProvider,
                        onProgress = {},
                    )

                    val mergedOk = MediaMuxerHelper.muxVideoAndAudio(
                        context = context,
                        videoFile = videoTemp,
                        audioFile = audioTemp,
                        outputFile = destTempFile,
                        preferWebm = ext.equals("webm", true),
                    )
                    if (!mergedOk) {
                        // Fallback: let yt-dlp fetch best native progressive MP4 instead of failing a large download
                        runCatching { videoTemp.delete() }
                        runCatching { audioTemp.delete() }
                        executeSingle(
                            processId = "${downloadId}_prog",
                            sourceUrl = sourceUrl,
                            formatSelector = "best[ext=mp4]/best",
                            outputFile = destTempFile,
                            knownTotalBytes = knownTotalBytes,
                            cookieFile = cookieFile,
                            speedLimitKbpsProvider = speedLimitKbpsProvider,
                            onProgress = onProgress,
                        )
                    }
                } finally {
                    runCatching { videoTemp.delete() }
                    runCatching { audioTemp.delete() }
                }
            } else {
                val selector = when {
                    formatId == "direct" || formatId.isBlank() -> null
                    else -> formatId.replace(Regex("_mp3_\\d+$"), "")
                }
                executeSingle(
                    processId = downloadId,
                    sourceUrl = sourceUrl,
                    formatSelector = selector,
                    outputFile = destTempFile,
                    knownTotalBytes = knownTotalBytes,
                    cookieFile = cookieFile,
                    speedLimitKbpsProvider = speedLimitKbpsProvider,
                    onProgress = onProgress,
                )
            }
        } finally {
            cookieFile?.let { runCatching { it.delete() } }
        }
    }

    private suspend fun executeSingle(
        processId: String,
        sourceUrl: String,
        formatSelector: String?,
        outputFile: File,
        knownTotalBytes: Long,
        cookieFile: File?,
        speedLimitKbpsProvider: () -> Int,
        onProgress: suspend (EngineProgress) -> Unit,
    ) {
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) {
            runCatching { outputFile.delete() }
        }

        val request = YoutubeDLRequest(sourceUrl).apply {
            addOption("--no-update")
            addOption("--no-warnings")
            addOption("--force-ipv4")
            addOption("--geo-bypass")
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--no-part")
            addOption("--newline")
            addOption("--socket-timeout", "20")
            addOption("-R", "3")
            addOption("--fragment-retries", "3")
            if (!formatSelector.isNullOrBlank()) {
                addOption("-f", formatSelector)
            }
            val limitKbps = speedLimitKbpsProvider().coerceAtLeast(0)
            if (limitKbps > 0) {
                addOption("--limit-rate", "${limitKbps}K")
            }
            cookieFile?.let { addOption("--cookies", it.absolutePath) }
            addOption("-o", outputFile.absolutePath)
        }

        val job = currentCoroutineContext()[Job]
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            }
        }

        var lastBytes = 0L
        var lastSampleMs = System.currentTimeMillis()
        try {
            YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
                val pct = (progress / 100f).coerceIn(0f, 1f)
                val total = if (knownTotalBytes > 0L) knownTotalBytes else 100L
                val done = if (knownTotalBytes > 0L) {
                    (pct * knownTotalBytes).toLong()
                } else {
                    progress.toLong().coerceIn(0L, 100L)
                }
                val parsedSpeed = parseSpeedFromLine(line)
                val now = System.currentTimeMillis()
                val dt = (now - lastSampleMs).coerceAtLeast(1L)
                val fallbackSpeed = if (knownTotalBytes > 0L && done > lastBytes && dt >= 200L) {
                    ((done - lastBytes) * 1000L) / dt
                } else {
                    0L
                }
                if (dt >= 200L) {
                    lastBytes = done
                    lastSampleMs = now
                }
                val speedBps = if (parsedSpeed > 0L) parsedSpeed else fallbackSpeed
                val eta = etaInSeconds.takeIf { it > 0L }
                runBlocking {
                    onProgress(
                        EngineProgress(
                            bytesDone = done,
                            bytesTotal = total,
                            speedBps = speedBps,
                            etaSec = eta,
                            activeConnections = 1,
                        ),
                    )
                }
            }
        } catch (e: Exception) {
            if (job?.isCancelled == true) {
                throw CancellationException("yt-dlp download cancelled")
            }
            Log.w(TAG, "yt-dlp download failed: ${e.message}", e)
            val cleaned = e.message
                ?.lineSequence()
                ?.filterNot { it.trimStart().startsWith("WARNING:", ignoreCase = true) }
                ?.joinToString(" ")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            throw IOException(cleaned ?: "yt-dlp download failed", e)
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun parseSpeedFromLine(line: String?): Long {
        if (line.isNullOrBlank()) return 0L
        val match = SPEED_REGEX.find(line) ?: return 0L
        val value = match.groupValues[1].toDoubleOrNull() ?: return 0L
        val unit = match.groupValues[2].uppercase()
        val multiplier = when (unit) {
            "K", "KI" -> 1024.0
            "M", "MI" -> 1024.0 * 1024.0
            "G", "GI" -> 1024.0 * 1024.0 * 1024.0
            else -> 1.0
        }
        return (value * multiplier).toLong().coerceAtLeast(0L)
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
                return null
            }
            File.createTempFile("namao_ytdlp_dl_cookies_", ".txt", context.cacheDir).apply {
                writeText(content.toString())
            }
        }.getOrNull()
    }

    private companion object {
        const val TAG = "YtDlpDownloadEngine"
        val SPEED_REGEX = Regex("""([\d.]+)\s*([KMG]i?)?B/s""", RegexOption.IGNORE_CASE)
    }
}
