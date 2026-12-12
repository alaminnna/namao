package com.example.ui.screens

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.prefs.NamaoSettings
import com.example.data.prefs.TelegramConfig
import com.example.domain.logic.UrlExtractor
import com.example.domain.model.DownloadEngineMode
import com.example.service.ExtractionCacheStats
import com.example.ui.components.ExpressiveStepSlider
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.distinctUntilChanged

private enum class SettingsSection(val label: String) {
    GENERAL("General"),
    ENGINE("Engine"),
    CLOUD("Cloud"),
    STORAGE("Storage"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: NamaoSettings,
    signedInAccountsCount: Int,
    telegramConfig: TelegramConfig,
    availableStorageBytes: Long,
    tempCacheBytes: Long,
    extractionCacheStats: ExtractionCacheStats,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetAmoledBlack: (Boolean) -> Unit,
    onSetReduceAnimations: (Boolean) -> Unit,
    onSetDownloadFolder: (String) -> Unit,
    onSetConnections: (Int) -> Unit,
    onSetMaxConcurrent: (Int) -> Unit,
    onSetSpeedLimitKbps: (Int) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetAutoRetry: (Boolean) -> Unit,
    onSetResumeOnBoot: (Boolean) -> Unit,
    onSetClipboardAutoDetect: (Boolean) -> Unit,
    onSetAutoFetchOnDetect: (Boolean) -> Unit,
    onSetDownloadEngine: (DownloadEngineMode) -> Unit,
    onUpdateYtDlp: () -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenTelegram: () -> Unit,
    onClearTempCache: () -> Unit,
    onClearExtractionCache: () -> Unit,
    onReplayOnboarding: () -> Unit,
    onScrollDirectionChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    var showFolderDialog by remember { mutableStateOf(false) }
    var activeSection by remember { mutableStateOf<SettingsSection?>(null) }
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    BackHandler(enabled = activeSection != null) {
        activeSection = null
    }

    LaunchedEffect(listState) {
        var prevIdx = 0
        var prevOff = 0
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (idx, off) ->
                if (idx > prevIdx || (idx == prevIdx && off > prevOff + 14)) onScrollDirectionChanged(true)
                else if (idx < prevIdx || (idx == prevIdx && off < prevOff - 14)) onScrollDirectionChanged(false)
                prevIdx = idx
                prevOff = off
            }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 12.dp,
                bottom = navBarBottom + 108.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            item(key = "header") {
                if (activeSection == null) {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.displaySmall,
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(onClick = { activeSection = null }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to Settings")
                        }
                        Text(
                            text = activeSection!!.label,
                            style = MaterialTheme.typography.headlineMedium,
                        )
                    }
                }
            }

            if (activeSection == null) {
                item(key = "settings_categories") {
                    SettingsGroupCard(title = "Preferences") {
                        SettingsNavRow(
                            icon = Icons.Outlined.Palette,
                            title = "General",
                            subtitle = "Theme (${settings.themeMode.label}), animations & clipboard",
                            onClick = { activeSection = SettingsSection.GENERAL },
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        SettingsNavRow(
                            icon = Icons.Rounded.Bolt,
                            title = "Download Engine",
                            subtitle = "${settings.downloadEngine.label} • ${settings.connectionsPerDownload} connections",
                            onClick = { activeSection = SettingsSection.ENGINE },
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        SettingsNavRow(
                            icon = Icons.AutoMirrored.Rounded.Send,
                            title = "Accounts & Cloud",
                            subtitle = if (telegramConfig.isConfigured) {
                                "Telegram connected • $signedInAccountsCount cookie site(s)"
                            } else {
                                "$signedInAccountsCount cookie site(s) • Telegram backup"
                            },
                            onClick = { activeSection = SettingsSection.CLOUD },
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        SettingsNavRow(
                            icon = Icons.Outlined.Storage,
                            title = "Storage & Help",
                            subtitle = "${UrlExtractor.formatBytes(availableStorageBytes)} free • Cache ${UrlExtractor.formatBytes(tempCacheBytes)}",
                            onClick = { activeSection = SettingsSection.STORAGE },
                        )
                    }
                }
            }

            if (activeSection == SettingsSection.CLOUD) {
                item(key = "integrations") {
                    SettingsGroupCard(title = "Accounts & Cloud") {
                        SettingsNavRow(
                            icon = Icons.Outlined.Cookie,
                            title = "Accounts & Cookies",
                            subtitle = if (signedInAccountsCount > 0) {
                                "$signedInAccountsCount site(s) signed in with encrypted cookies"
                            } else {
                                "Sign in via secure WebView or import cookies.txt"
                            },
                            testTag = "settings_accounts_row",
                            onClick = onOpenAccounts,
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        SettingsNavRow(
                            icon = Icons.AutoMirrored.Rounded.Send,
                            title = "Telegram Cloud Backup",
                            subtitle = if (telegramConfig.isConfigured) {
                                "Connected ${telegramConfig.botUsername} • Auto-send ${if (settings.telegramAutoSend) "ON" else "OFF"}"
                            } else {
                                "Send finished downloads to Telegram automatically"
                            },
                            testTag = "settings_telegram_row",
                            onClick = onOpenTelegram,
                        )
                    }
                }
            }

            if (activeSection == SettingsSection.GENERAL) {
                item(key = "theme_mode") {
                    SettingsGroupCard(title = "Theme Mode") {
                        ThemeMode.entries.forEachIndexed { idx, mode ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                            SettingsRadioRow(
                                title = mode.label,
                                subtitle = when (mode) {
                                    ThemeMode.SYSTEM -> "Follow device dark/light setting"
                                    ThemeMode.LIGHT -> "Always use light theme"
                                    ThemeMode.DARK -> "Always use dark theme"
                                },
                                selected = settings.themeMode == mode,
                                onClick = { onSetThemeMode(mode) },
                            )
                        }
                    }
                }

                item(key = "appearance") {
                    SettingsGroupCard(title = "Display & Motion") {
                        SettingsSwitchRow(
                            title = "Pure black (AMOLED) dark",
                            subtitle = "True #000000 backgrounds in dark theme",
                            checked = settings.amoledBlack,
                            onCheckedChange = onSetAmoledBlack,
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        SettingsSwitchRow(
                            title = "Reduce animations",
                            subtitle = "Minimal transitions and static progress bars",
                            checked = settings.reduceAnimations,
                            onCheckedChange = onSetReduceAnimations,
                        )
                    }
                }

                item(key = "clipboard") {
                    SettingsGroupCard(title = "Clipboard") {
                        SettingsSwitchRow(
                            icon = Icons.Outlined.ContentPaste,
                            title = "Detect copied links on open",
                            subtitle = "Checks clipboard locally on focus — never uploaded",
                            checked = settings.clipboardAutoDetect,
                            onCheckedChange = onSetClipboardAutoDetect,
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        SettingsSwitchRow(
                            title = "Auto-fetch on detect",
                            subtitle = "Automatically inspect detected clipboard URLs",
                            checked = settings.autoFetchOnDetect,
                            onCheckedChange = onSetAutoFetchOnDetect,
                        )
                    }
                }
            }

            if (activeSection == SettingsSection.ENGINE) {
                item(key = "engine_choice") {
                    SettingsGroupCard(title = "Preferred Engine") {
                        DownloadEngineMode.entries.forEachIndexed { idx, mode ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                            SettingsRadioRow(
                                title = mode.label,
                                subtitle = mode.description,
                                selected = settings.downloadEngine == mode,
                                onClick = { onSetDownloadEngine(mode) },
                            )
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        SettingsNavRow(
                            icon = Icons.Rounded.Bolt,
                            title = "Update yt-dlp extractor",
                            subtitle = "Fetch the latest site extractors now",
                            onClick = onUpdateYtDlp,
                        )
                    }
                }

                item(key = "downloads_engine") {
                    SettingsGroupCard(title = "Transfer & Queue") {
                        SettingsNavRow(
                            icon = Icons.Outlined.Folder,
                            title = "Download folder",
                            subtitle = "Downloads/${settings.downloadFolderName}/",
                            onClick = { showFolderDialog = true },
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )

                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Connections per download", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${settings.connectionsPerDownload}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            ExpressiveStepSlider(
                                value = settings.connectionsPerDownload,
                                range = 1..16,
                                onValueChange = onSetConnections,
                                modifier = Modifier.testTag("connections_slider"),
                            )
                        }

                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Max concurrent downloads", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${settings.maxConcurrentDownloads}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            ExpressiveStepSlider(
                                value = settings.maxConcurrentDownloads,
                                range = 1..5,
                                onValueChange = onSetMaxConcurrent,
                                modifier = Modifier.testTag("concurrent_slider"),
                            )
                        }

                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        SettingsSwitchRow(
                            icon = Icons.Outlined.Wifi,
                            title = "Wi-Fi only",
                            subtitle = "Pause active downloads on cellular data",
                            checked = settings.wifiOnly,
                            onCheckedChange = onSetWifiOnly,
                        )
                        SettingsSwitchRow(
                            title = "Auto-retry on network drops",
                            subtitle = "Exponential backoff for transient failures",
                            checked = settings.autoRetry,
                            onCheckedChange = onSetAutoRetry,
                        )
                        SettingsSwitchRow(
                            title = "Resume queue after reboot",
                            subtitle = "Restore unfinished tasks on device startup",
                            checked = settings.resumeOnBoot,
                            onCheckedChange = onSetResumeOnBoot,
                        )
                    }
                }

                item(key = "speed_limit") {
                    SettingsGroupCard(title = "Speed Limit") {
                        val limits = listOf(
                            0 to "Unlimited",
                            512 to "512 KB/s",
                            2048 to "2 MB/s",
                            5120 to "5 MB/s",
                            10240 to "10 MB/s",
                        )
                        limits.forEachIndexed { idx, (kbps, label) ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                            SettingsRadioRow(
                                title = label,
                                subtitle = if (kbps == 0) "Download at full available bandwidth" else "Cap transfer speed at $label",
                                selected = settings.speedLimitKbps == kbps,
                                onClick = { onSetSpeedLimitKbps(kbps) },
                            )
                        }
                    }
                }
            }

            if (activeSection == SettingsSection.STORAGE) {
                item(key = "storage") {
                    SettingsGroupCard(title = "Storage & Help") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Outlined.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text("Device storage", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "${UrlExtractor.formatBytes(availableStorageBytes)} free • Temp cache: ${UrlExtractor.formatBytes(tempCacheBytes)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            OutlinedButton(onClick = onClearTempCache) {
                                Icon(Icons.Outlined.CleaningServices, contentDescription = null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Clean")
                            }
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Extraction link cache", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${extractionCacheStats.entryCount} cached link(s) • ${UrlExtractor.formatBytes(extractionCacheStats.approxBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                onClick = onClearExtractionCache,
                                modifier = Modifier.testTag("clear_link_cache_button"),
                            ) {
                                Text("Clear")
                            }
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        SettingsNavRow(
                            icon = Icons.Outlined.Explore,
                            title = "Replay welcome guide",
                            subtitle = "Review clipboard privacy & notification setup",
                            testTag = "replay_onboarding_row",
                            onClick = onReplayOnboarding,
                        )
                    }
                }
            }
        }
    }

    if (showFolderDialog) {
        var folderDraft by remember { mutableStateOf(settings.downloadFolderName) }
        AlertDialog(
            onDismissRequest = { showFolderDialog = false },
            title = { Text("Downloads subfolder") },
            text = {
                OutlinedTextField(
                    value = folderDraft,
                    onValueChange = { folderDraft = it },
                    label = { Text("Folder inside Downloads/") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSetDownloadFolder(folderDraft)
                        showFolderDialog = false
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showFolderDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 6.dp),
        )
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    testTag: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SettingsRadioRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
