package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.NamaoApp
import com.example.data.db.AccountCookieEntity
import com.example.data.db.DownloadEntity
import com.example.data.db.RecentLinkEntity
import com.example.data.prefs.NamaoSettings
import com.example.data.prefs.TelegramConfig
import com.example.domain.logic.DownloadRouter
import com.example.domain.logic.UrlExtractor
import com.example.domain.model.DownloadEngineMode
import com.example.domain.model.DownloadState
import com.example.domain.model.ExtractionErrorKind
import com.example.domain.model.FormatOption
import com.example.domain.model.MediaInfoResult
import com.example.domain.model.PlaylistEntry
import com.example.service.ExtractionCacheStats
import com.example.service.MediaExtractionException
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed class ExtractionUiState {
    data object Idle : ExtractionUiState()
    data class Loading(
        val url: String,
        val stage: com.example.domain.model.ExtractionStage =
            com.example.domain.model.ExtractionStage.DETECTING_PLATFORM,
    ) : ExtractionUiState()
    data class Success(
        val result: MediaInfoResult,
        val isFromCache: Boolean = false,
        val cachedAtMs: Long? = null,
        val isRefreshingInBackground: Boolean = false,
    ) : ExtractionUiState()
    data class Error(
        val url: String,
        val message: String,
        val errorKind: ExtractionErrorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
        val rawError: String = message,
    ) : ExtractionUiState() {
        val suggestsCookies: Boolean
            get() = errorKind == ExtractionErrorKind.AUTH_REQUIRED
    }
}

data class ClipboardCandidate(
    val url: String,
    val domain: String,
    val urlHash: String,
)

class NamaoViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as NamaoApp).container
    private val settingsStore = container.settingsStore
    private val secureStore = container.secureStore
    private val database = container.database
    private val coordinator = container.downloadCoordinator
    private val extractor = container.mediaExtractorService
    private val extractionCache = container.extractionCacheManager
    private val cookieRepo = container.cookieRepository
    private val mediaStoreWriter = container.mediaStoreWriter
    private val telegramService = container.telegramUploadService

    val settings: StateFlow<NamaoSettings> = settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, NamaoSettings())

    val downloads: StateFlow<List<DownloadEntity>> = coordinator.downloadsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeDownloadCount: StateFlow<Int> = downloads
        .map { list -> list.count { DownloadState.fromKey(it.state).isActive } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val recentLinks: StateFlow<List<RecentLinkEntity>> = database.recentLinkDao().observeRecent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val accounts: StateFlow<List<AccountCookieEntity>> = cookieRepo.accounts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val telegramConfig: StateFlow<TelegramConfig> = secureStore.telegramConfig

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _clipboardCandidate = MutableStateFlow<ClipboardCandidate?>(null)
    val clipboardCandidate: StateFlow<ClipboardCandidate?> = _clipboardCandidate.asStateFlow()

    private val _extractionState = MutableStateFlow<ExtractionUiState>(ExtractionUiState.Idle)
    val extractionState: StateFlow<ExtractionUiState> = _extractionState.asStateFlow()

    private val _sendToTelegramToggle = MutableStateFlow(false)
    val sendToTelegramToggle: StateFlow<Boolean> = _sendToTelegramToggle.asStateFlow()

    private val _availableStorageBytes = MutableStateFlow(0L)
    val availableStorageBytes: StateFlow<Long> = _availableStorageBytes.asStateFlow()

    private val _tempCacheBytes = MutableStateFlow(0L)
    val tempCacheBytes: StateFlow<Long> = _tempCacheBytes.asStateFlow()

    private val _extractionCacheStats = MutableStateFlow(ExtractionCacheStats(0, 0L))
    val extractionCacheStats: StateFlow<ExtractionCacheStats> = _extractionCacheStats.asStateFlow()

    private val _telegramTestStatus = MutableStateFlow<String?>(null)
    val telegramTestStatus: StateFlow<String?> = _telegramTestStatus.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private val _requestNotificationPermission = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val requestNotificationPermission: SharedFlow<Unit> = _requestNotificationPermission.asSharedFlow()

    private var lastHandledClipboardHash: String? = null
    private val handledClipboardHashes = mutableSetOf<String>()
    private var fetchJob: Job? = null
    private var autoFetchTimerJob: Job? = null
    private var hasAskedNotificationsThisSession = false

    private val _activeSessionDownloads =
        MutableStateFlow<List<com.example.data.db.DownloadEntity>>(emptyList())

    /** Downloads recovered at cold start; non-empty shows the session sheet once. */
    val activeSessionDownloads: StateFlow<List<com.example.data.db.DownloadEntity>> =
        _activeSessionDownloads.asStateFlow()

    private var activeSessionSheetHandled = false

    init {
        viewModelScope.launch {
            cookieRepo.ensurePresetsSeeded()
            // Deterministic startup order (no race with the UI): restore
            // interrupted downloads first, then surface the session sheet
            // if any are active/recoverable.
            val recovered = coordinator.restoreInterrupted(fromBoot = false)
            if (recovered.isNotEmpty() && !activeSessionSheetHandled) {
                _activeSessionDownloads.value = recovered
            }
            refreshStorageStats()
            _sendToTelegramToggle.value = settingsStore.settings.first().telegramAutoSend
        }
    }

    /** Dismisses the startup session sheet for this process (never re-shows). */
    fun dismissActiveSessionSheet() {
        activeSessionSheetHandled = true
        _activeSessionDownloads.value = emptyList()
    }

    fun updateUrlInput(newUrl: String) {
        _urlInput.value = newUrl
    }

    fun clearUrlInput() {
        _urlInput.value = ""
    }

    fun onClipboardTextDetected(rawClipboard: String?) {
        viewModelScope.launch {
            val currentSettings = settingsStore.settings.first()
            if (!currentSettings.clipboardAutoDetect) return@launch
            if (_extractionState.value !is ExtractionUiState.Idle) return@launch
            val extracted = UrlExtractor.extractFirstUrl(rawClipboard) ?: return@launch
            val hash = UrlExtractor.sha256(extracted)
            if (hash == lastHandledClipboardHash ||
                hash == currentSettings.lastHandledClipboardHash ||
                hash in handledClipboardHashes
            ) {
                return@launch
            }

            // Mark immediately so a focus bounce (e.g. sheet/dialog) never re-opens for this link
            markHashHandled(hash)

            val candidate = ClipboardCandidate(
                url = extracted,
                domain = UrlExtractor.extractDomain(extracted),
                urlHash = hash,
            )
            _clipboardCandidate.value = candidate
            _urlInput.value = extracted

            if (currentSettings.autoFetchOnDetect && currentSettings.onboardingCompleted) {
                autoFetchTimerJob?.cancel()
                autoFetchTimerJob = viewModelScope.launch {
                    delay(700)
                    if (_clipboardCandidate.value?.urlHash == hash) {
                        acceptClipboardCandidateAndFetch()
                    }
                }
            }
        }
    }

    private fun markHashHandled(hash: String) {
        lastHandledClipboardHash = hash
        handledClipboardHashes.add(hash)
        viewModelScope.launch {
            settingsStore.setLastHandledClipboardHash(hash)
        }
    }

    fun dismissClipboardCandidate() {
        autoFetchTimerJob?.cancel()
        _clipboardCandidate.value?.urlHash?.let { markHashHandled(it) }
        _clipboardCandidate.value = null
    }

    fun acceptClipboardCandidateAndFetch() {
        val candidate = _clipboardCandidate.value ?: return
        markHashHandled(candidate.urlHash)
        _clipboardCandidate.value = null
        _urlInput.value = candidate.url
        fetchFormats(candidate.url)
    }

    fun handleIncomingExternalUrl(rawText: String?) {
        val url = UrlExtractor.extractFirstUrl(rawText) ?: return
        markHashHandled(UrlExtractor.sha256(url))
        _clipboardCandidate.value = null
        _urlInput.value = url
        fetchFormats(url)
    }

    fun fetchFormats(
        rawUrl: String = _urlInput.value,
        forceWithCookies: Boolean = false,
        forceRefresh: Boolean = false,
    ) {
        val extracted = UrlExtractor.extractFirstUrl(rawUrl) ?: rawUrl.trim()
        if (!UrlExtractor.isValidHttpUrl(extracted)) {
            _snackbarEvents.tryEmit("Enter a valid http:// or https:// link")
            return
        }
        markHashHandled(UrlExtractor.sha256(extracted))
        _urlInput.value = extracted
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            if (!forceRefresh && !forceWithCookies) {
                val cached = extractionCache.get(extracted)
                if (cached != null) {
                    val expiringSoon = cached.isExpiringSoon()
                    _extractionState.value = ExtractionUiState.Success(
                        result = cached.result,
                        isFromCache = true,
                        cachedAtMs = cached.cachedAtMs,
                        isRefreshingInBackground = expiringSoon,
                    )
                    if (!expiringSoon) {
                        return@launch
                    }
                    // Signed CDN URLs expire in <5 min: silently refresh in background
                    runCatching {
                        val fresh = extractor.resolve(extracted, forceWithCookies = false)
                        extractionCache.put(extracted, fresh)
                        _extractionState.value = ExtractionUiState.Success(
                            result = fresh,
                            isFromCache = false,
                            cachedAtMs = System.currentTimeMillis(),
                            isRefreshingInBackground = false,
                        )
                    }.onFailure {
                        val cur = _extractionState.value
                        if (cur is ExtractionUiState.Success) {
                            _extractionState.value = cur.copy(isRefreshingInBackground = false)
                        }
                    }
                    return@launch
                }
            }

            _extractionState.value = ExtractionUiState.Loading(extracted)
            try {
                val result = kotlinx.coroutines.withTimeoutOrNull(EXTRACTION_TIMEOUT_MS) {
                    extractor.resolve(extracted, forceWithCookies = forceWithCookies) { stage ->
                        val current = _extractionState.value
                        if (current is ExtractionUiState.Loading && current.url == extracted) {
                            _extractionState.value = current.copy(stage = stage)
                        }
                    }
                } ?: throw MediaExtractionException(
                    message = "Extraction timed out. Check your connection and retry.",
                    errorKind = ExtractionErrorKind.NETWORK,
                    rawError = "extraction exceeded ${EXTRACTION_TIMEOUT_MS}ms",
                )
                extractionCache.put(extracted, result)
                database.recentLinkDao().upsert(
                    RecentLinkEntity(
                        url = result.url,
                        domain = result.siteName,
                        title = result.title,
                        thumbnailUrl = result.thumbnailUrl,
                    ),
                )
                _extractionState.value = ExtractionUiState.Success(
                    result = result,
                    isFromCache = false,
                    cachedAtMs = System.currentTimeMillis(),
                )
                refreshStorageStats()
            } catch (e: MediaExtractionException) {
                _extractionState.value = ExtractionUiState.Error(
                    url = extracted,
                    message = e.message ?: "Could not inspect link.",
                    errorKind = e.errorKind,
                    rawError = e.rawError,
                )
            } catch (t: Throwable) {
                _extractionState.value = ExtractionUiState.Error(
                    url = extracted,
                    message = t.message ?: "Network error while inspecting link.",
                    errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
                    rawError = t.stackTraceToString().take(800),
                )
            }
        }
    }

    fun openPlaylistEntry(entry: PlaylistEntry, parentResult: MediaInfoResult) {
        if (entry.directFormats.isNotEmpty()) {
            _extractionState.value = ExtractionUiState.Success(
                MediaInfoResult(
                    url = entry.url,
                    title = entry.title,
                    uploader = entry.uploader ?: parentResult.title,
                    thumbnailUrl = entry.thumbnailUrl,
                    durationSec = entry.durationSec,
                    siteName = parentResult.siteName,
                    cookieSiteUsed = parentResult.cookieSiteUsed,
                    formats = DownloadRouter.sortFormatsDescending(entry.directFormats),
                ),
            )
        } else {
            fetchFormats(entry.url)
        }
    }

    fun downloadAllPlaylistEntries(entries: List<PlaylistEntry>, parentResult: MediaInfoResult) {
        viewModelScope.launch {
            if (!hasAskedNotificationsThisSession) {
                hasAskedNotificationsThisSession = true
                _requestNotificationPermission.tryEmit(Unit)
            }
            var queued = 0
            entries.take(10).forEach { entry ->
                val fmt = DownloadRouter.pickBestVideo(entry.directFormats) ?: return@forEach
                val info = MediaInfoResult(
                    url = entry.url,
                    title = entry.title,
                    uploader = entry.uploader ?: parentResult.title,
                    thumbnailUrl = entry.thumbnailUrl,
                    durationSec = entry.durationSec,
                    siteName = parentResult.siteName,
                    cookieSiteUsed = parentResult.cookieSiteUsed,
                    formats = entry.directFormats,
                )
                runCatching {
                    coordinator.enqueueDownload(info, fmt, _sendToTelegramToggle.value)
                    queued++
                }
            }
            if (queued > 0) {
                _extractionState.value = ExtractionUiState.Idle
                _snackbarEvents.tryEmit("Queued $queued videos for download")
                refreshStorageStats()
            } else {
                _snackbarEvents.tryEmit("Tap individual videos to inspect & download")
            }
        }
    }

    fun cancelExtraction() {
        fetchJob?.cancel()
        _extractionState.value = ExtractionUiState.Idle
    }

    fun dismissFormatsSheet() {
        _extractionState.value = ExtractionUiState.Idle
    }

    fun setSendToTelegramToggle(enabled: Boolean) {
        _sendToTelegramToggle.value = enabled
    }

    fun startDownload(
        mediaInfo: MediaInfoResult,
        format: FormatOption,
        customFileName: String? = null,
        connectionsOverride: Int? = null,
        keepSheetOpen: Boolean = false,
    ) {
        viewModelScope.launch {
            if (!hasAskedNotificationsThisSession) {
                hasAskedNotificationsThisSession = true
                _requestNotificationPermission.tryEmit(Unit)
            }
            try {
                coordinator.enqueueDownload(
                    mediaInfo = mediaInfo,
                    format = format,
                    sendToTelegram = _sendToTelegramToggle.value,
                    customFileName = customFileName,
                    connectionsOverride = connectionsOverride,
                )
                if (!keepSheetOpen) {
                    _extractionState.value = ExtractionUiState.Idle
                }
                val actionLabel = if (keepSheetOpen) "Queued" else "Download started"
                _snackbarEvents.tryEmit("$actionLabel • ${format.qualityBadge}")
                refreshStorageStats()
            } catch (t: Throwable) {
                _snackbarEvents.tryEmit(t.message ?: "Failed to queue download")
            }
        }
    }

    fun pauseDownload(id: String) = coordinator.pauseDownload(id)
    fun resumeDownload(id: String) = coordinator.resumeDownload(id)
    fun retryDownload(id: String) = coordinator.retryDownload(id)
    fun cancelDownload(id: String) = coordinator.cancelDownload(id)
    fun deleteDownload(id: String, deleteFile: Boolean = false) = coordinator.deleteDownload(id, deleteFile)
    fun pauseAll() = coordinator.pauseAll()
    fun resumeAll() = coordinator.resumeAll()
    fun clearFinished() = coordinator.clearFinished()
    fun swapDownloadOrder(a: DownloadEntity, b: DownloadEntity) = coordinator.swapOrder(a, b)
    fun uploadToTelegram(id: String) {
        viewModelScope.launch {
            if (!telegramConfig.value.isConfigured) {
                _snackbarEvents.tryEmit("Configure Telegram in Settings -> Telegram first")
                return@launch
            }
            _snackbarEvents.tryEmit("Uploading to Telegram...")
            coordinator.uploadItemToTelegram(id)
        }
    }

    fun openDownloadedFile(item: DownloadEntity) {
        val uri = item.finalUri ?: return
        if (!mediaStoreWriter.openFile(uri, item.mimeType)) {
            _snackbarEvents.tryEmit("No app found to open ${item.fileName}")
        }
    }

    fun shareDownloadedFile(item: DownloadEntity) {
        val uri = item.finalUri ?: return
        mediaStoreWriter.shareFile(uri, item.mimeType, item.title)
    }

    fun openDownloadsFolder() {
        if (!mediaStoreWriter.openDownloadsFolder()) {
            _snackbarEvents.tryEmit("Saved in Downloads/${settings.value.downloadFolderName}")
        }
    }

    fun clearRecentLinks() {
        viewModelScope.launch { database.recentLinkDao().clearAll() }
    }

    fun setAlwaysUseCookies(siteKey: String, enabled: Boolean) {
        viewModelScope.launch { cookieRepo.setAlwaysUseCookies(siteKey, enabled) }
    }

    fun saveCookiesFromWebView(siteKey: String, currentUrl: String) {
        viewModelScope.launch {
            val count = cookieRepo.saveFromWebView(siteKey, currentUrl)
            if (count > 0) {
                _snackbarEvents.tryEmit("Saved $count encrypted cookies")
            } else {
                _snackbarEvents.tryEmit("No session cookies found yet. Finish logging in first.")
            }
        }
    }

    fun importCookiesTxt(siteKey: String, content: String) {
        viewModelScope.launch {
            val count = cookieRepo.importNetscapeCookies(siteKey, content)
            if (count > 0) {
                _snackbarEvents.tryEmit("Imported $count cookies securely")
            } else {
                _snackbarEvents.tryEmit("Invalid or empty cookies.txt file")
            }
        }
    }

    fun addCustomSite(name: String, url: String) {
        viewModelScope.launch {
            if (!UrlExtractor.isValidHttpUrl(url)) {
                _snackbarEvents.tryEmit("Enter a valid https:// login URL")
                return@launch
            }
            cookieRepo.addCustomSite(name, url)
            _snackbarEvents.tryEmit("Added custom site")
        }
    }

    fun signOutCookieSite(siteKey: String) {
        viewModelScope.launch {
            cookieRepo.signOut(siteKey)
            _snackbarEvents.tryEmit("Signed out")
        }
    }

    fun clearAllCookies() {
        viewModelScope.launch {
            cookieRepo.clearAll()
            _snackbarEvents.tryEmit("Cleared all stored cookies")
        }
    }

    fun saveAndVerifyTelegram(botToken: String, chatId: String, customServerUrl: String) {
        viewModelScope.launch {
            val draft = TelegramConfig(
                botToken = botToken.trim(),
                chatId = chatId.trim(),
                customApiBaseUrl = customServerUrl.trim(),
            )
            _telegramTestStatus.value = "Verifying bot token..."
            val verify = telegramService.verifyBot(draft)
            verify.onSuccess { username ->
                secureStore.saveTelegramConfig(draft.copy(botUsername = username))
                _telegramTestStatus.value = "Connected as $username"
                _snackbarEvents.tryEmit("Telegram connected ($username)")
            }.onFailure { err ->
                _telegramTestStatus.value = "Verification failed: ${err.message}"
            }
        }
    }

    fun disconnectTelegram() {
        secureStore.clearTelegramConfig()
        _telegramTestStatus.value = null
        _snackbarEvents.tryEmit("Telegram disconnected")
    }

    fun refreshStorageStats() {
        viewModelScope.launch {
            val (avail, temp, cache) = withContext(Dispatchers.IO) {
                Triple(
                    mediaStoreWriter.availableSpaceBytes(),
                    mediaStoreWriter.tempCacheSizeBytes(),
                    extractionCache.stats(),
                )
            }
            _availableStorageBytes.value = avail
            _tempCacheBytes.value = temp
            _extractionCacheStats.value = cache
        }
    }

    fun clearTempCache() {
        viewModelScope.launch {
            val cleared = withContext(Dispatchers.IO) {
                mediaStoreWriter.clearTempFiles()
            }
            refreshStorageStats()
            _snackbarEvents.tryEmit("Freed ${UrlExtractor.formatBytes(cleared)} of temporary cache")
        }
    }

    fun clearExtractionCache() {
        viewModelScope.launch {
            extractionCache.clearAll()
            refreshStorageStats()
            _snackbarEvents.tryEmit("Cleared link extraction cache")
        }
    }

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { settingsStore.setThemeMode(mode) }
    fun setAmoledBlack(enabled: Boolean) = viewModelScope.launch { settingsStore.setAmoledBlack(enabled) }
    fun setReduceAnimations(enabled: Boolean) = viewModelScope.launch { settingsStore.setReduceAnimations(enabled) }
    fun setDownloadFolder(name: String) = viewModelScope.launch { settingsStore.setDownloadFolder(name) }
    fun setConnections(count: Int) = viewModelScope.launch { settingsStore.setConnections(count) }
    fun setMaxConcurrent(count: Int) = viewModelScope.launch { settingsStore.setMaxConcurrent(count) }
    fun setSpeedLimitKbps(kbps: Int) = viewModelScope.launch { settingsStore.setSpeedLimitKbps(kbps) }
    fun setWifiOnly(enabled: Boolean) = viewModelScope.launch { settingsStore.setWifiOnly(enabled) }
    fun setAutoRetry(enabled: Boolean) = viewModelScope.launch { settingsStore.setAutoRetry(enabled) }
    fun setResumeOnBoot(enabled: Boolean) = viewModelScope.launch { settingsStore.setResumeOnBoot(enabled) }
    fun setClipboardAutoDetect(enabled: Boolean) = viewModelScope.launch { settingsStore.setClipboardAutoDetect(enabled) }
    fun setAutoFetchOnDetect(enabled: Boolean) = viewModelScope.launch { settingsStore.setAutoFetchOnDetect(enabled) }
    fun setDownloadEngine(mode: DownloadEngineMode) = viewModelScope.launch { settingsStore.setDownloadEngine(mode) }

    fun updateYtDlpNow() {
        viewModelScope.launch {
            _snackbarEvents.tryEmit("Checking for yt-dlp update...")
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    com.example.service.YtDlpRuntime.forceUpdate(getApplication())
                }.getOrElse { e ->
                    "Update failed: ${e.message ?: "network error"}"
                }
            }
            _snackbarEvents.tryEmit("yt-dlp: $msg")
        }
    }
    fun setTelegramAutoSend(enabled: Boolean) = viewModelScope.launch {
        settingsStore.setTelegramAutoSend(enabled)
        _sendToTelegramToggle.value = enabled
    }
    fun setTelegramDeleteAfterUpload(enabled: Boolean) = viewModelScope.launch { settingsStore.setTelegramDeleteAfterUpload(enabled) }
    fun setTelegramWifiOnly(enabled: Boolean) = viewModelScope.launch { settingsStore.setTelegramWifiOnly(enabled) }
    fun setTelegramIncludeCaption(enabled: Boolean) = viewModelScope.launch { settingsStore.setTelegramIncludeCaption(enabled) }
    fun completeOnboarding() = viewModelScope.launch { settingsStore.setOnboardingCompleted(true) }
    fun resetOnboarding() = viewModelScope.launch { settingsStore.setOnboardingCompleted(false) }

    fun emitSnackbar(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    companion object {
        private const val EXTRACTION_TIMEOUT_MS = 75_000L
    }
}
