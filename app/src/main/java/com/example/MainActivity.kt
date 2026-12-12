package com.example

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.components.FloatingPillTabBar
import com.example.ui.components.NamaoNavigationRail
import com.example.ui.components.NamaoTab
import com.example.ui.screens.AccountsScreen
import com.example.ui.screens.DownloadsScreen
import com.example.ui.screens.FormatsBottomSheet
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.InfoScreen
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TelegramScreen
import com.example.ui.theme.NamaoTheme
import com.example.ui.viewmodel.NamaoViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object NamaoRoutes {
    const val HOME = "home"
    const val DOWNLOADS = "downloads"
    const val SETTINGS = "settings"
    const val INFO = "info"
    const val ACCOUNTS = "accounts"
    const val TELEGRAM = "telegram"
}

class MainActivity : ComponentActivity() {

    private val viewModel: NamaoViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()

            NamaoTheme(
                themeMode = settings.themeMode,
                amoledBlack = settings.amoledBlack,
            ) {
                if (!settings.onboardingCompleted) {
                    OnboardingScreen(
                        onFinish = { viewModel.completeOnboarding() },
                    )
                } else {
                    NamaoMainShell(viewModel = viewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            lifecycleScope.launch {
                delay(160)
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clipText = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(this@MainActivity)
                    ?.toString()
                viewModel.onClipboardTextDetected(clipText)
            }
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                if (intent.type == "text/plain") {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                    viewModel.handleIncomingExternalUrl(sharedText)
                }
            }
            Intent.ACTION_VIEW -> {
                val dataUrl = intent.dataString
                if (!dataUrl.isNullOrBlank()) {
                    viewModel.handleIncomingExternalUrl(dataUrl)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NamaoMainShell(viewModel: NamaoViewModel) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: NamaoRoutes.HOME

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val activeCount by viewModel.activeDownloadCount.collectAsStateWithLifecycle()
    val recentLinks by viewModel.recentLinks.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val telegramConfig by viewModel.telegramConfig.collectAsStateWithLifecycle()
    val urlInput by viewModel.urlInput.collectAsStateWithLifecycle()
    val clipboardCandidate by viewModel.clipboardCandidate.collectAsStateWithLifecycle()
    val extractionState by viewModel.extractionState.collectAsStateWithLifecycle()
    val activeSession by viewModel.activeSessionDownloads.collectAsStateWithLifecycle()
    val sendToTelegram by viewModel.sendToTelegramToggle.collectAsStateWithLifecycle()
    val availableBytes by viewModel.availableStorageBytes.collectAsStateWithLifecycle()
    val tempCacheBytes by viewModel.tempCacheBytes.collectAsStateWithLifecycle()
    val extractionCacheStats by viewModel.extractionCacheStats.collectAsStateWithLifecycle()
    val telegramStatus by viewModel.telegramTestStatus.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var tabBarVisible by remember { mutableStateOf(true) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val shellNestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -12f) {
                    tabBarVisible = false
                } else if (available.y > 12f) {
                    tabBarVisible = true
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(currentRoute) {
        tabBarVisible = true
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            viewModel.emitSnackbar("Notifications disabled — downloads will still run in background")
        }
    }

    val legacyStorageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.requestNotificationPermission.collect {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                val writeGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) == PackageManager.PERMISSION_GRANTED
                if (!writeGranted) {
                    legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        }
    }

    val topLevelTabs = NamaoTab.entries.map { it.route }
    val isTopLevel = currentRoute in topLevelTabs
    val currentTab = NamaoTab.entries.find { it.route == currentRoute } ?: NamaoTab.HOME
    val signedInCount = remember(accounts) { accounts.count { it.status == "signed_in" } }

    fun navigateTopLevel(tab: NamaoTab) {
        tabBarVisible = true
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 0.dp)
                    .nestedScroll(shellNestedScroll),
            ) {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (useRail && isTopLevel) {
                        NamaoNavigationRail(
                            currentTab = currentTab,
                            activeDownloadCount = activeCount,
                            onSelectTab = ::navigateTopLevel,
                        )
                    }

                    NavHost(
                        navController = navController,
                        startDestination = NamaoRoutes.HOME,
                        enterTransition = {
                            if (settings.reduceAnimations) fadeIn(tween(0))
                            else fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                                scaleIn(initialScale = 0.985f, animationSpec = tween(240, easing = FastOutSlowInEasing))
                        },
                        exitTransition = {
                            if (settings.reduceAnimations) fadeOut(tween(0))
                            else fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                                scaleOut(targetScale = 0.99f, animationSpec = tween(180, easing = FastOutSlowInEasing))
                        },
                        popEnterTransition = {
                            if (settings.reduceAnimations) fadeIn(tween(0))
                            else slideIntoContainer(
                                AnimatedContentTransitionScope.SlideDirection.End,
                                tween(260, easing = FastOutSlowInEasing),
                            ) + fadeIn(tween(200))
                        },
                        popExitTransition = {
                            if (settings.reduceAnimations) fadeOut(tween(0))
                            else slideOutOfContainer(
                                AnimatedContentTransitionScope.SlideDirection.End,
                                tween(260, easing = FastOutSlowInEasing),
                            ) + fadeOut(tween(200))
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                    ) {
                        composable(NamaoRoutes.HOME) {
                            HomeScreen(
                                urlInput = urlInput,
                                clipboardCandidate = clipboardCandidate,
                                recentLinks = recentLinks,
                                connectionsPerDownload = settings.connectionsPerDownload,
                                downloadEngine = settings.downloadEngine,
                                signedInAccountsCount = signedInCount,
                                reduceAnimations = settings.reduceAnimations,
                                onUrlChange = viewModel::updateUrlInput,
                                onClearUrl = viewModel::clearUrlInput,
                                onFetchFormats = { url -> viewModel.fetchFormats(url) },
                                onAcceptClipboard = viewModel::acceptClipboardCandidateAndFetch,
                                onDismissClipboard = viewModel::dismissClipboardCandidate,
                                onClearRecent = viewModel::clearRecentLinks,
                                onOpenAccounts = { navController.navigate(NamaoRoutes.ACCOUNTS) },
                                onScrollDirectionChanged = { down -> tabBarVisible = !down },
                            )
                        }

                        composable(NamaoRoutes.DOWNLOADS) {
                            DownloadsScreen(
                                downloads = downloads,
                                reduceAnimations = settings.reduceAnimations,
                                onPause = viewModel::pauseDownload,
                                onResume = viewModel::resumeDownload,
                                onRetry = viewModel::retryDownload,
                                onCancel = viewModel::cancelDownload,
                                onDelete = viewModel::deleteDownload,
                                onOpen = viewModel::openDownloadedFile,
                                onShare = viewModel::shareDownloadedFile,
                                onSendTelegram = viewModel::uploadToTelegram,
                                onRedownload = { url ->
                                    navigateTopLevel(NamaoTab.HOME)
                                    viewModel.fetchFormats(url)
                                },
                                onPauseAll = viewModel::pauseAll,
                                onResumeAll = viewModel::resumeAll,
                                onClearFinished = viewModel::clearFinished,
                                onOpenFolder = viewModel::openDownloadsFolder,
                                onSwapOrder = viewModel::swapDownloadOrder,
                                onScrollDirectionChanged = { down -> tabBarVisible = !down },
                            )
                        }

                        composable(NamaoRoutes.SETTINGS) {
                            SettingsScreen(
                                settings = settings,
                                signedInAccountsCount = signedInCount,
                                telegramConfig = telegramConfig,
                                availableStorageBytes = availableBytes,
                                tempCacheBytes = tempCacheBytes,
                                extractionCacheStats = extractionCacheStats,
                                onSetThemeMode = viewModel::setThemeMode,
                                onSetAmoledBlack = viewModel::setAmoledBlack,
                                onSetReduceAnimations = viewModel::setReduceAnimations,
                                onSetDownloadFolder = viewModel::setDownloadFolder,
                                onSetConnections = viewModel::setConnections,
                                onSetMaxConcurrent = viewModel::setMaxConcurrent,
                                onSetSpeedLimitKbps = viewModel::setSpeedLimitKbps,
                                onSetWifiOnly = viewModel::setWifiOnly,
                                onSetAutoRetry = viewModel::setAutoRetry,
                                onSetResumeOnBoot = viewModel::setResumeOnBoot,
                                onSetClipboardAutoDetect = viewModel::setClipboardAutoDetect,
                                onSetAutoFetchOnDetect = viewModel::setAutoFetchOnDetect,
                                onSetDownloadEngine = viewModel::setDownloadEngine,
                                onUpdateYtDlp = viewModel::updateYtDlpNow,
                                onOpenAccounts = { navController.navigate(NamaoRoutes.ACCOUNTS) },
                                onOpenTelegram = { navController.navigate(NamaoRoutes.TELEGRAM) },
                                onClearTempCache = viewModel::clearTempCache,
                                onClearExtractionCache = viewModel::clearExtractionCache,
                                onReplayOnboarding = viewModel::resetOnboarding,
                                onScrollDirectionChanged = { down -> tabBarVisible = !down },
                            )
                        }

                        composable(NamaoRoutes.INFO) {
                            InfoScreen(
                                reduceAnimations = settings.reduceAnimations,
                                onNotify = viewModel::emitSnackbar,
                                onScrollDirectionChanged = { down -> tabBarVisible = !down },
                            )
                        }

                        composable(NamaoRoutes.ACCOUNTS) {
                            AccountsScreen(
                                accounts = accounts,
                                reduceAnimations = settings.reduceAnimations,
                                onBack = { navController.popBackStack() },
                                onSaveWebViewCookies = viewModel::saveCookiesFromWebView,
                                onImportCookiesTxt = viewModel::importCookiesTxt,
                                onAddCustomSite = viewModel::addCustomSite,
                                onSetAlwaysUseCookies = viewModel::setAlwaysUseCookies,
                                onSignOut = viewModel::signOutCookieSite,
                                onClearAll = viewModel::clearAllCookies,
                            )
                        }

                        composable(NamaoRoutes.TELEGRAM) {
                            TelegramScreen(
                                config = telegramConfig,
                                settings = settings,
                                testStatus = telegramStatus,
                                onBack = { navController.popBackStack() },
                                onSaveAndVerify = viewModel::saveAndVerifyTelegram,
                                onDisconnect = viewModel::disconnectTelegram,
                                onSetAutoSend = viewModel::setTelegramAutoSend,
                                onSetDeleteAfterUpload = viewModel::setTelegramDeleteAfterUpload,
                                onSetWifiOnly = viewModel::setTelegramWifiOnly,
                                onSetIncludeCaption = viewModel::setTelegramIncludeCaption,
                            )
                        }
                    }
                }

                if (!useRail && isTopLevel) {
                    AnimatedVisibility(
                        visible = tabBarVisible,
                        enter = fadeIn(tween(160)),
                        exit = fadeOut(tween(160)),
                        modifier = Modifier.align(Alignment.BottomCenter),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(navBarBottom + 96.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            MaterialTheme.colorScheme.background.copy(alpha = 0.88f),
                                        ),
                                    ),
                                ),
                        )
                    }

                    FloatingPillTabBar(
                        currentTab = currentTab,
                        activeDownloadCount = activeCount,
                        visible = tabBarVisible,
                        reduceAnimations = settings.reduceAnimations,
                        onSelectTab = ::navigateTopLevel,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }

                // Top floating snackbar (never collides with bottom pill bar or modal)
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 48.dp, start = 16.dp, end = 16.dp),
                )

                // Expandable Formats Sheet
                FormatsBottomSheet(
                    state = extractionState,
                    connectionsCount = settings.connectionsPerDownload,
                    telegramConfigured = telegramConfig.isConfigured,
                    sendToTelegram = sendToTelegram,
                    reduceAnimations = settings.reduceAnimations,
                    onToggleSendToTelegram = viewModel::setSendToTelegramToggle,
                    onSelectFormat = { info, format, customName, connOverride, keepOpen ->
                        viewModel.startDownload(
                            mediaInfo = info,
                            format = format,
                            customFileName = customName,
                            connectionsOverride = connOverride,
                            keepSheetOpen = keepOpen,
                        )
                    },
                    onOpenPlaylistEntry = viewModel::openPlaylistEntry,
                    onDownloadAllEntries = viewModel::downloadAllPlaylistEntries,
                    onForceRefresh = { url -> viewModel.fetchFormats(url, forceWithCookies = false, forceRefresh = true) },
                    onRetry = { url -> viewModel.fetchFormats(url, forceWithCookies = false, forceRefresh = true) },
                    onRetryWithCookies = { url -> viewModel.fetchFormats(url, forceWithCookies = true, forceRefresh = true) },
                    onOpenCookies = { navController.navigate(NamaoRoutes.ACCOUNTS) },
                    onDismiss = viewModel::dismissFormatsSheet,
                )

                // Startup session sheet: shown once per process when downloads
                // were recovered at launch (active/recoverable session).
                // Dismissal is remembered for the process; no session -> no sheet.
                if (activeSession.isNotEmpty()) {
                    val sessionSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    ModalBottomSheet(
                        onDismissRequest = viewModel::dismissActiveSessionSheet,
                        sheetState = sessionSheetState,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 8.dp)
                                .navigationBarsPadding(),
                        ) {
                            Text(
                                text = "Active downloads restored",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                text = "${activeSession.size} download(s) recovered and resumed automatically.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.size(14.dp))
                            activeSession.forEach { recovered ->
                                val live = downloads.firstOrNull { it.id == recovered.id } ?: recovered
                                val stateLabel = com.example.domain.model.DownloadState.fromKey(live.state).label
                                val isRunning = com.example.domain.model.DownloadState.fromKey(live.state).isRunning
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = live.title,
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "$stateLabel • ${(live.progress * 100).toInt()}% • ${live.formatLabel}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            if (isRunning) viewModel.pauseDownload(live.id)
                                            else viewModel.resumeDownload(live.id)
                                        },
                                    ) {
                                        Icon(
                                            imageVector = if (isRunning) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                            contentDescription = if (isRunning) "Pause" else "Resume",
                                        )
                                    }
                                }
                                Spacer(Modifier.size(8.dp))
                            }
                            Spacer(Modifier.size(8.dp))
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = {
                                        viewModel.dismissActiveSessionSheet()
                                        navigateTopLevel(NamaoTab.DOWNLOADS)
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("View downloads")
                                }
                                TextButton(onClick = viewModel::dismissActiveSessionSheet) {
                                    Text("Dismiss")
                                }
                            }
                            Spacer(Modifier.size(12.dp))
                        }
                    }
                }
            }
        }
    }
}
