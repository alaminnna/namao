package com.example.service

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.ContextCompat
import com.example.data.db.DownloadDao
import com.example.data.db.DownloadEntity
import com.example.data.db.SegmentDao
import com.example.data.prefs.NamaoSettings
import com.example.data.prefs.SecureTokenStore
import com.example.data.prefs.SettingsDataStore
import com.example.domain.logic.DownloadRouter
import com.example.domain.logic.UrlExtractor
import com.example.domain.model.DownloadEngineMode
import com.example.domain.model.DownloadState
import com.example.domain.model.EngineType
import com.example.domain.model.FormatOption
import com.example.domain.model.MediaInfoResult
import com.example.domain.model.TelegramUploadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class DownloadCoordinator(
    private val context: Context,
    private val downloadDao: DownloadDao,
    private val segmentDao: SegmentDao,
    private val settingsStore: SettingsDataStore,
    private val secureStore: SecureTokenStore,
    private val cookieRepository: CookieRepository,
    private val engine: SegmentedDownloadEngine,
    private val mdmEngine: MdmNativeEngine? = null,
    private val ytDlpDownloadEngine: YtDlpDownloadEngine? = null,
    private val mediaStoreWriter: MediaStoreWriter,
    private val telegramService: TelegramUploadService,
    private val mediaExtractorService: MediaExtractorService? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val queueMutex = Mutex()
    private val latestSettings = MutableStateFlow(NamaoSettings())

    val downloadsFlow: Flow<List<DownloadEntity>> = downloadDao.observeAll()

    init {
        scope.launch {
            settingsStore.settings.collect { latestSettings.value = it }
        }
    }

    suspend fun enqueueDownload(
        mediaInfo: MediaInfoResult,
        format: FormatOption,
        sendToTelegram: Boolean,
        customFileName: String? = null,
        connectionsOverride: Int? = null,
    ): String {
        val settings = settingsStore.settings.first()
        val id = UUID.randomUUID().toString()
        val effectivePreferredConn = connectionsOverride?.coerceIn(1, 16) ?: settings.connectionsPerDownload
        val route = DownloadRouter.route(mediaInfo, format, effectivePreferredConn)
        val ext = format.ext.ifBlank { "mp4" }
        val requiredBytes = format.effectiveSizeBytes ?: mediaInfo.directFileSize ?: -1L
        val largeVideoThreshold = 50L * 1024L * 1024L
        val isAudioOrMp3 = format.isAudioOnly || ext.equals("mp3", true) || ext.equals("m4a", true)
        val isLargeVideo = !isAudioOrMp3 && (
            requiredBytes > largeVideoThreshold ||
                (mediaInfo.siteName.equals("YouTube", true) && format.height >= 1080)
            )
        val hasYtDlp = ytDlpDownloadEngine != null && YtDlpRuntime.isReady
        val selectedEngineKey = when {
            isAudioOrMp3 -> route.engine.key // MP3 / Audio always uses fast MDM/Segmented engine
            settings.downloadEngine == DownloadEngineMode.YTDLP && hasYtDlp ->
                EngineType.YTDLP.key
            isLargeVideo && hasYtDlp ->
                EngineType.YTDLP.key // Large videos use yt-dlp to avoid YouTube/CDN multi-conn 403 blocks
            else -> route.engine.key
        }
        val baseTitle = customFileName?.trim()?.takeIf { it.isNotBlank() }
            ?: mediaInfo.directFileName?.substringBeforeLast('.')
            ?: mediaInfo.title
        val fileName = UrlExtractor.sanitizeFileName("$baseTitle.$ext", ext)

        if (requiredBytes > 0L && !mediaStoreWriter.hasEnoughFreeSpace(requiredBytes)) {
            throw IllegalStateException("Not enough free storage space for ${UrlExtractor.formatBytes(requiredBytes)}.")
        }

        val cookieHeader = if (mediaInfo.cookieSiteUsed != null) {
            cookieRepository.findMatchingCookiesForUrl(mediaInfo.url, requireAlwaysUseFlag = false)?.second
                ?: cookieRepository.findMatchingCookiesForUrl(route.primaryUrl, requireAlwaysUseFlag = false)?.second
        } else {
            cookieRepository.findMatchingCookiesForUrl(mediaInfo.url, requireAlwaysUseFlag = true)?.second
        }

        val headersJson = if (format.httpHeaders.isNotEmpty()) {
            JSONObject(format.httpHeaders).toString()
        } else {
            null
        }

        val entity = DownloadEntity(
            id = id,
            url = mediaInfo.url,
            resolvedUrl = route.primaryUrl,
            pairedAudioUrl = route.pairedAudioUrl,
            title = mediaInfo.title,
            uploader = mediaInfo.uploader,
            thumbnailUrl = mediaInfo.thumbnailUrl,
            durationSec = mediaInfo.durationSec,
            formatId = format.formatId,
            formatLabel = format.qualityBadge,
            ext = ext,
            engine = selectedEngineKey,
            state = DownloadState.QUEUED.key,
            bytesTotal = requiredBytes,
            tempPath = mediaStoreWriter.createTempFile(id, ext).absolutePath,
            fileName = fileName,
            mimeType = route.mimeType,
            connections = route.connections,
            sendToTelegram = sendToTelegram,
            telegramState = if (sendToTelegram) TelegramUploadState.QUEUED.key else TelegramUploadState.NONE.key,
            httpHeadersJson = headersJson,
            cookieHeader = cookieHeader,
            sortOrder = System.currentTimeMillis(),
        )
        downloadDao.upsert(entity)
        scheduleQueue()
        return id
    }

    fun scheduleQueue() {
        scope.launch {
            queueMutex.withLock {
                val settings = settingsStore.settings.first()
                val runnable = downloadDao.getRunnable()
                val runningCount = activeJobs.count { it.value.isActive }
                val slotsAvailable = (settings.maxConcurrentDownloads - runningCount).coerceAtLeast(0)

                val queuedItems = runnable.filter {
                    it.state == DownloadState.QUEUED.key && !activeJobs.containsKey(it.id)
                }

                var startedAny = runningCount > 0
                queuedItems.take(slotsAvailable).forEach { item ->
                    startItemJob(item)
                    startedAny = true
                }

                if (startedAny || runnable.any { DownloadState.fromKey(it.state).isRunning }) {
                    startForegroundService()
                }
            }
        }
    }

    private fun startItemJob(item: DownloadEntity) {
        val job = scope.launch {
            try {
                runDownloadPipeline(item.id)
            } finally {
                activeJobs.remove(item.id)
                scheduleQueue()
            }
        }
        activeJobs[item.id] = job
    }

    private suspend fun runDownloadPipeline(downloadId: String) {
        var item = downloadDao.getById(downloadId) ?: return
        val settings = latestSettings.value

        if (settings.wifiOnly && !isOnWifi()) {
            downloadDao.updateStateAndError(
                id = downloadId,
                state = DownloadState.PAUSED.key,
                errorCode = "WIFI_ONLY",
                errorMessage = "Paused: waiting for Wi-Fi connection",
            )
            return
        }

        val tempFile = item.tempPath?.let { File(it) } ?: mediaStoreWriter.createTempFile(item.id, item.ext)
        downloadDao.updateStateAndError(downloadId, DownloadState.DOWNLOADING.key, null, null)

        try {
            try {
                executeEngineTransfer(item, tempFile, settings)
            } catch (httpErr: HttpStatusException) {
                val extractor = mediaExtractorService
                if (httpErr.code == 403 && extractor != null) {
                    // Smart 403 Recovery: re-resolve fresh unthrottled stream URL (e.g. YouTube ANDROID_VR / IOS) and retry once
                    val refreshed = runCatching {
                        extractor.resolve(item.url, forceWithCookies = !item.cookieHeader.isNullOrBlank())
                    }.getOrNull()
                    val rawFormatId = item.formatId.removePrefix("mux_")
                    val matchedFmt = refreshed?.formats?.firstOrNull {
                        it.formatId == item.formatId || it.formatId == rawFormatId || it.qualityBadge == item.formatLabel
                    } ?: refreshed?.formats?.let { DownloadRouter.pickBestVideo(it) }

                    if (matchedFmt != null) {
                        val updatedHeadersJson = if (matchedFmt.httpHeaders.isNotEmpty()) {
                            JSONObject(matchedFmt.httpHeaders).toString()
                        } else {
                            null
                        }
                        item = item.copy(
                            resolvedUrl = matchedFmt.url,
                            pairedAudioUrl = matchedFmt.pairedAudioUrl,
                            httpHeadersJson = updatedHeadersJson,
                            connections = 1,
                        )
                        downloadDao.upsert(item)
                        segmentDao.deleteForDownload(item.id)
                        // mdm-engine would otherwise resume the expired URL
                        // stored in its resume state: fresh URL means fresh state.
                        mdmEngine?.discardState(tempFile)
                        mdmEngine?.discardState(File(mediaStoreWriter.tempDirectory(), "vid_${item.id}.${item.ext}"))
                        val audExt = if (item.ext.equals("webm", true)) "webm" else "m4a"
                        mdmEngine?.discardState(File(mediaStoreWriter.tempDirectory(), "aud_${item.id}.$audExt"))
                        runCatching { tempFile.delete() }
                        try {
                            executeEngineTransfer(item, tempFile, settings)
                        } catch (retry403: HttpStatusException) {
                            val ytdlp = ytDlpDownloadEngine
                            if (retry403.code == 403 && ytdlp != null && YtDlpRuntime.isReady && item.engine != EngineType.YTDLP.key) {
                                val ytdlpItem = item.copy(engine = EngineType.YTDLP.key)
                                downloadDao.upsert(ytdlpItem)
                                runCatching { tempFile.delete() }
                                executeEngineTransfer(ytdlpItem, tempFile, settings)
                            } else {
                                throw retry403
                            }
                        }
                    } else {
                        val ytdlp = ytDlpDownloadEngine
                        if (ytdlp != null && YtDlpRuntime.isReady && item.engine != EngineType.YTDLP.key) {
                            val ytdlpItem = item.copy(engine = EngineType.YTDLP.key)
                            downloadDao.upsert(ytdlpItem)
                            mdmEngine?.discardState(tempFile)
                            runCatching { tempFile.delete() }
                            executeEngineTransfer(ytdlpItem, tempFile, settings)
                        } else {
                            throw httpErr
                        }
                    }
                } else {
                    val ytdlp = ytDlpDownloadEngine
                    if (ytdlp != null && YtDlpRuntime.isReady && item.engine != EngineType.YTDLP.key) {
                        val ytdlpItem = item.copy(engine = EngineType.YTDLP.key)
                        downloadDao.upsert(ytdlpItem)
                        mdmEngine?.discardState(tempFile)
                        runCatching { tempFile.delete() }
                        executeEngineTransfer(ytdlpItem, tempFile, settings)
                    } else {
                        throw httpErr
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (engineErr: Throwable) {
                val ytdlp = ytDlpDownloadEngine
                if (ytdlp != null && YtDlpRuntime.isReady && item.engine != EngineType.YTDLP.key) {
                    val ytdlpItem = item.copy(engine = EngineType.YTDLP.key)
                    downloadDao.upsert(ytdlpItem)
                    mdmEngine?.discardState(tempFile)
                    runCatching { tempFile.delete() }
                    executeEngineTransfer(ytdlpItem, tempFile, settings)
                } else {
                    throw engineErr
                }
            }

            // Completion guard: a download is only DONE with real bytes on
            // disk (engines validate Content-Length internally; this catches
            // empty-file completions from any path).
            if (!tempFile.exists() || tempFile.length() == 0L) {
                throw java.io.IOException("Download produced no data (empty file). The server may have refused the transfer.")
            }
            // 50% floor only: format sizes may be estimates (filesize_approx
            // can drift >2% on VBR content); this catches catastrophic
            // truncation without false-failing valid downloads.
            if (item.bytesTotal > 0L && tempFile.length() < item.bytesTotal / 2) {
                throw java.io.IOException(
                    "Downloaded file is incomplete (${tempFile.length()} of ${item.bytesTotal} bytes).",
                )
            }

            downloadDao.updateStateAndError(item.id, DownloadState.MERGING.key, null, null)
            val saved = mediaStoreWriter.saveToPublicDownloads(
                tempFile = tempFile,
                desiredFileName = item.fileName,
                mimeType = item.mimeType,
                folderName = latestSettings.value.downloadFolderName,
            )
            segmentDao.deleteForDownload(item.id)
            downloadDao.markCompleted(item.id, saved.uriString, saved.finalFileName)
            DownloadForegroundService.notifyCompleted(context, item.title, saved.uriString, item.mimeType)

            if (item.sendToTelegram || latestSettings.value.telegramAutoSend) {
                uploadItemToTelegram(item.id)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val friendly = toFriendlyErrorMessage(t)
            downloadDao.updateStateAndError(
                id = item.id,
                state = DownloadState.FAILED.key,
                errorCode = (t as? HttpStatusException)?.code?.toString() ?: "ERR",
                errorMessage = friendly,
            )
        }
    }

    /**
     * Primary path: the vendored Rust mdm-engine via [MdmNativeEngine].
     * Falls back to the Kotlin [SegmentedDownloadEngine] port only when the
     * native library is unavailable (ABI without a build), so downloads
     * never hard-fail on unsupported devices.
     */
    private suspend fun downloadViaEngine(
        downloadId: String,
        url: String,
        destTempFile: File,
        connections: Int,
        knownTotalBytes: Long = -1L,
        headers: Map<String, String>,
        cookieHeader: String?,
        speedLimitKbpsProvider: () -> Int,
        autoRetry: Boolean,
        onProgress: suspend (EngineProgress) -> Unit,
    ) {
        val mdm = mdmEngine
        if (mdm != null) {
            mdm.ensureInit()
            if (mdm.available) {
                try {
                    mdm.downloadFile(
                        downloadId = downloadId,
                        url = url,
                        destTempFile = destTempFile,
                        connections = connections,
                        knownTotalBytes = knownTotalBytes,
                        headers = headers,
                        cookieHeader = cookieHeader,
                        speedLimitKbpsProvider = speedLimitKbpsProvider,
                        autoRetry = autoRetry,
                        onProgress = onProgress,
                    )
                    return
                } catch (ce: CancellationException) {
                    throw ce
                } catch (http403: HttpStatusException) {
                    if (http403.code == 403) throw http403
                    // Non-403 HTTP errors (e.g. 416/400/503) or range quirks: fall back to Kotlin engine
                    mdm.discardState(destTempFile)
                    runCatching { destTempFile.delete() }
                } catch (_: Throwable) {
                    // Fallback to Kotlin SegmentedDownloadEngine if native MDM fails
                    mdm.discardState(destTempFile)
                    runCatching { destTempFile.delete() }
                }
            }
        }
        try {
            engine.downloadFile(
                downloadId = downloadId,
                url = url,
                destTempFile = destTempFile,
                connections = connections,
                knownTotalBytes = knownTotalBytes,
                headers = headers,
                cookieHeader = cookieHeader,
                speedLimitKbpsProvider = speedLimitKbpsProvider,
                autoRetry = autoRetry,
                onProgress = onProgress,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (http403: HttpStatusException) {
            throw http403
        } catch (segErr: Throwable) {
            // If SegmentedDownloadEngine also stalls/fails and we aren't on a paired sub-stream,
            // let caller handle or rethrow clearly
            throw segErr
        }
    }

    private suspend fun executeEngineTransfer(
        item: DownloadEntity,
        tempFile: File,
        settings: NamaoSettings,
    ) {
        val headers = parseHeaders(item.httpHeadersJson)
        val engineType = EngineType.fromKey(item.engine)
        var lastDbUpdateMs = 0L

        suspend fun emitDbProgress(progress: EngineProgress, maxFraction: Float = 1f) {
            val now = System.currentTimeMillis()
            val isTerminal = progress.bytesTotal > 0L && progress.bytesDone >= progress.bytesTotal
            if (!isTerminal && now - lastDbUpdateMs < 350L) return
            lastDbUpdateMs = now

            val pct = if (progress.bytesTotal > 0L) {
                (progress.bytesDone.toFloat() / progress.bytesTotal.toFloat()).coerceIn(0f, maxFraction)
            } else {
                0f
            }
            downloadDao.updateProgress(
                id = item.id,
                state = DownloadState.DOWNLOADING.key,
                progress = pct,
                bytesDone = progress.bytesDone,
                bytesTotal = progress.bytesTotal,
                speedBps = progress.speedBps,
                etaSec = progress.etaSec,
            )
        }

        when (engineType) {
            EngineType.YTDLP -> {
                val ytdlp = ytDlpDownloadEngine
                if (ytdlp != null) {
                    ytdlp.download(
                        downloadId = item.id,
                        sourceUrl = item.url,
                        formatId = item.formatId,
                        ext = item.ext,
                        destTempFile = tempFile,
                        knownTotalBytes = item.bytesTotal,
                        cookieHeader = item.cookieHeader,
                        speedLimitKbpsProvider = { latestSettings.value.speedLimitKbps },
                        onProgress = { progress -> emitDbProgress(progress) },
                    )
                } else {
                    downloadViaEngine(
                        downloadId = item.id,
                        url = item.resolvedUrl,
                        destTempFile = tempFile,
                        connections = item.connections,
                        knownTotalBytes = item.bytesTotal,
                        headers = headers,
                        cookieHeader = item.cookieHeader,
                        speedLimitKbpsProvider = { latestSettings.value.speedLimitKbps },
                        autoRetry = settings.autoRetry,
                        onProgress = { progress -> emitDbProgress(progress) },
                    )
                }
            }

            EngineType.HLS_PLAYLIST -> {
                engine.downloadHlsPlaylist(
                    downloadId = item.id,
                    playlistUrl = item.resolvedUrl,
                    destTempFile = tempFile,
                    headers = headers,
                    cookieHeader = item.cookieHeader,
                    speedLimitKbpsProvider = { latestSettings.value.speedLimitKbps },
                    onProgress = { progress -> emitDbProgress(progress) },
                )
            }

            EngineType.MULTI_SEGMENT, EngineType.SINGLE_STREAM -> {
                val connCount = if (engineType == EngineType.SINGLE_STREAM) 1 else item.connections
                val audioUrl = item.pairedAudioUrl
                if (!audioUrl.isNullOrBlank()) {
                    val videoTemp = File(mediaStoreWriter.tempDirectory(), "vid_${item.id}.${item.ext}")
                    val audioExt = if (item.ext.equals("webm", true)) "webm" else "m4a"
                    val audioTemp = File(mediaStoreWriter.tempDirectory(), "aud_${item.id}.$audioExt")

                    downloadViaEngine(
                        downloadId = item.id,
                        url = item.resolvedUrl,
                        destTempFile = videoTemp,
                        connections = connCount,
                        knownTotalBytes = item.bytesTotal,
                        headers = headers,
                        cookieHeader = item.cookieHeader,
                        speedLimitKbpsProvider = { latestSettings.value.speedLimitKbps },
                        autoRetry = settings.autoRetry,
                        onProgress = { progress -> emitDbProgress(progress, maxFraction = 0.9f) },
                    )

                    downloadDao.updateStateAndError(item.id, DownloadState.MERGING.key, null, null)
                    downloadViaEngine(
                        downloadId = "${item.id}_aud",
                        url = audioUrl,
                        destTempFile = audioTemp,
                        connections = 2,
                        knownTotalBytes = -1L,
                        headers = headers,
                        cookieHeader = item.cookieHeader,
                        speedLimitKbpsProvider = { latestSettings.value.speedLimitKbps },
                        autoRetry = settings.autoRetry,
                        onProgress = {},
                    )

                    val mergedOk = MediaMuxerHelper.muxVideoAndAudio(
                        context = context,
                        videoFile = videoTemp,
                        audioFile = audioTemp,
                        outputFile = tempFile,
                        preferWebm = item.ext.equals("webm", true),
                    )
                    if (mergedOk) {
                        videoTemp.delete()
                        audioTemp.delete()
                    } else {
                        // Never silently ship a video-only file for a
                        // Video+Audio format: fail loudly so the user sees
                        // the real reason (previously copied the silent
                        // video and marked the download completed).
                        videoTemp.delete()
                        audioTemp.delete()
                        throw java.io.IOException(
                            "Could not merge the separate audio/video streams into one file. " +
                                "Try a progressive (combined) format instead.",
                        )
                    }
                } else {
                    downloadViaEngine(
                        downloadId = item.id,
                        url = item.resolvedUrl,
                        destTempFile = tempFile,
                        connections = connCount,
                        knownTotalBytes = item.bytesTotal,
                        headers = headers,
                        cookieHeader = item.cookieHeader,
                        speedLimitKbpsProvider = { latestSettings.value.speedLimitKbps },
                        autoRetry = settings.autoRetry,
                        onProgress = { progress -> emitDbProgress(progress) },
                    )
                }
            }
        }
    }

    suspend fun uploadItemToTelegram(downloadId: String) {
        val item = downloadDao.getById(downloadId) ?: return
        val uriString = item.finalUri ?: return
        val tgConfig = secureStore.telegramConfig.value
        val settings = latestSettings.value
        if (!tgConfig.isConfigured) {
            downloadDao.updateTelegramState(downloadId, TelegramUploadState.FAILED.key)
            return
        }
        if (settings.telegramWifiOnly && !isOnWifi()) {
            downloadDao.updateTelegramState(downloadId, TelegramUploadState.FAILED.key)
            return
        }

        downloadDao.updateTelegramState(downloadId, TelegramUploadState.UPLOADING.key)
        downloadDao.updateStateAndError(downloadId, DownloadState.UPLOADING.key, null, null)

        val result = telegramService.uploadUri(
            config = tgConfig,
            uriString = uriString,
            fileName = item.fileName,
            mimeType = item.mimeType,
            title = item.title,
            sourceUrl = item.url,
            includeCaption = settings.telegramIncludeCaption,
            onProgress = { sent, total ->
                val pct = if (total > 0L) (sent.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                downloadDao.updateProgress(
                    id = item.id,
                    state = DownloadState.UPLOADING.key,
                    progress = pct,
                    bytesDone = sent,
                    bytesTotal = total,
                    speedBps = 0L,
                    etaSec = null,
                )
            },
        )

        when (result) {
            is TelegramResult.Success -> {
                downloadDao.updateTelegramState(downloadId, TelegramUploadState.UPLOADED.key, result.messageId)
                downloadDao.updateStateAndError(downloadId, DownloadState.COMPLETED.key, null, null)
                if (settings.telegramDeleteAfterUpload) {
                    mediaStoreWriter.deleteSavedFile(uriString)
                }
            }
            is TelegramResult.Error -> {
                downloadDao.updateTelegramState(downloadId, TelegramUploadState.FAILED.key)
                downloadDao.updateStateAndError(
                    id = downloadId,
                    state = DownloadState.COMPLETED.key,
                    errorCode = "TG_ERR",
                    errorMessage = result.message,
                )
            }
        }
    }

    fun pauseDownload(downloadId: String) {
        scope.launch {
            activeJobs[downloadId]?.cancel()
            activeJobs.remove(downloadId)
            downloadDao.updateStateAndError(downloadId, DownloadState.PAUSED.key, null, null)
        }
    }

    fun resumeDownload(downloadId: String) {
        scope.launch {
            downloadDao.updateStateAndError(downloadId, DownloadState.QUEUED.key, null, null)
            scheduleQueue()
        }
    }

    fun retryDownload(downloadId: String) {
        scope.launch {
            downloadDao.updateStateAndError(downloadId, DownloadState.QUEUED.key, null, null)
            scheduleQueue()
        }
    }

    fun cancelDownload(downloadId: String) {
        scope.launch {
            activeJobs[downloadId]?.cancel()
            activeJobs.remove(downloadId)
            val item = downloadDao.getById(downloadId)
            item?.tempPath?.let {
                runCatching { File(it).delete() }
                mdmEngine?.discardState(File(it))
            }
            segmentDao.deleteForDownload(downloadId)
            downloadDao.updateStateAndError(downloadId, DownloadState.CANCELLED.key, null, null)
        }
    }

    fun deleteDownload(downloadId: String, deleteSavedFile: Boolean = false) {
        scope.launch {
            activeJobs[downloadId]?.cancel()
            activeJobs.remove(downloadId)
            val item = downloadDao.getById(downloadId)
            item?.tempPath?.let {
                runCatching { File(it).delete() }
                mdmEngine?.discardState(File(it))
            }
            if (deleteSavedFile) {
                mediaStoreWriter.deleteSavedFile(item?.finalUri)
            }
            downloadDao.deleteById(downloadId)
        }
    }

    fun pauseAll() {
        scope.launch {
            activeJobs.values.forEach { it.cancel() }
            activeJobs.clear()
            downloadDao.getUnfinished().forEach { item ->
                if (item.state != DownloadState.PAUSED.key) {
                    downloadDao.updateStateAndError(item.id, DownloadState.PAUSED.key, null, null)
                }
            }
        }
    }

    fun resumeAll() {
        scope.launch {
            downloadDao.getUnfinished().forEach { item ->
                if (item.state == DownloadState.PAUSED.key) {
                    downloadDao.updateStateAndError(item.id, DownloadState.QUEUED.key, null, null)
                }
            }
            scheduleQueue()
        }
    }

    fun restoreInterruptedOnStartup(fromBoot: Boolean = false) {
        scope.launch { restoreInterrupted(fromBoot) }
    }

    /**
     * Re-queues interrupted downloads (DOWNLOADING/FETCHING/MERGING → QUEUED)
     * and schedules the queue. Returns the unfinished items that are active
     * or recoverable, so the UI can restore the active-session sheet.
     * Suspends so startup ordering is deterministic (no async race with UI).
     */
    suspend fun restoreInterrupted(fromBoot: Boolean = false): List<DownloadEntity> {
        val settings = settingsStore.settings.first()
        if (fromBoot && !settings.resumeOnBoot) return emptyList()
        val unfinished = downloadDao.getUnfinished()
        var anyQueued = false
        val recoverable = unfinished.filter { item ->
            when (item.state) {
                DownloadState.DOWNLOADING.key,
                DownloadState.FETCHING.key,
                DownloadState.MERGING.key,
                -> {
                    downloadDao.updateStateAndError(item.id, DownloadState.QUEUED.key, null, null)
                    anyQueued = true
                    true
                }
                DownloadState.QUEUED.key -> {
                    anyQueued = true
                    true
                }
                else -> false
            }
        }
        if (anyQueued) {
            scheduleQueue()
        }
        return recoverable
    }

    fun swapOrder(first: DownloadEntity, second: DownloadEntity) {
        scope.launch {
            downloadDao.updateSortOrder(first.id, second.sortOrder)
            downloadDao.updateSortOrder(second.id, first.sortOrder)
        }
    }

    fun clearFinished() {
        scope.launch { downloadDao.clearFinished() }
    }

    private fun startForegroundService() {
        val intent = Intent(context, DownloadForegroundService::class.java)
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun parseHeaders(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            buildMap {
                obj.keys().forEach { key -> put(key, obj.optString(key)) }
            }
        }.getOrDefault(emptyMap())
    }

    private fun toFriendlyErrorMessage(t: Throwable): String {
        val code = (t as? HttpStatusException)?.code
        return when (code) {
            401, 403 -> "Access denied (HTTP $code). Link may have expired or require sign-in cookies."
            404, 410 -> "Source link expired or unavailable (HTTP $code). Re-fetch formats and retry."
            429 -> "Too many requests (HTTP 429). Wait a moment and tap Retry."
            in 500..599 -> "Server error (HTTP $code). Try again shortly."
            else -> t.message?.takeIf { it.isNotBlank() } ?: "Download interrupted. Tap Retry to resume."
        }
    }
}
