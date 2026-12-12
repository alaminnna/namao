package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.data.db.DownloadEntity
import com.example.domain.logic.UrlExtractor
import com.example.domain.model.DownloadState
import com.example.domain.model.EngineType
import com.example.domain.model.TelegramUploadState
import com.example.ui.components.ExpressiveSegmentedControl
import com.example.ui.components.WavyProgressBar
import com.example.ui.theme.StaggeredEntrance
import kotlinx.coroutines.flow.distinctUntilChanged

private enum class DownloadsSection(val label: String) {
    ACTIVE("Active"),
    COMPLETED("Done"),
    FAILED("Failed"),
    ALL("All"),
}

private enum class MediaTypeFilter(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    AUDIO("Audio"),
    OTHER("Files"),
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadsScreen(
    downloads: List<DownloadEntity>,
    reduceAnimations: Boolean,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (String, Boolean) -> Unit,
    onOpen: (DownloadEntity) -> Unit,
    onShare: (DownloadEntity) -> Unit,
    onSendTelegram: (String) -> Unit,
    onRedownload: (String) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onClearFinished: () -> Unit,
    onOpenFolder: () -> Unit,
    onSwapOrder: (DownloadEntity, DownloadEntity) -> Unit,
    onScrollDirectionChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var section by remember { mutableStateOf(DownloadsSection.ACTIVE) }
    var typeFilter by remember { mutableStateOf(MediaTypeFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    val inMultiSelect = selectedIds.isNotEmpty()
    val haptic = LocalHapticFeedback.current
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val listState = rememberLazyListState()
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

    val filtered = remember(downloads, section, typeFilter, searchQuery) {
        downloads.filter { item ->
            val st = DownloadState.fromKey(item.state)
            val matchesSection = when (section) {
                DownloadsSection.ACTIVE -> st.isActive
                DownloadsSection.COMPLETED -> st == DownloadState.COMPLETED
                DownloadsSection.FAILED -> st == DownloadState.FAILED || st == DownloadState.CANCELLED
                DownloadsSection.ALL -> true
            }
            val matchesType = when (typeFilter) {
                MediaTypeFilter.ALL -> true
                MediaTypeFilter.VIDEO -> item.mimeType.startsWith("video/")
                MediaTypeFilter.AUDIO -> item.mimeType.startsWith("audio/")
                MediaTypeFilter.OTHER -> !item.mimeType.startsWith("video/") && !item.mimeType.startsWith("audio/")
            }
            val q = searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                item.title.contains(q, ignoreCase = true) ||
                item.fileName.contains(q, ignoreCase = true) ||
                item.url.contains(q, ignoreCase = true)
            matchesSection && matchesType && matchesQuery
        }
    }

    val activeCount = remember(downloads) { downloads.count { DownloadState.fromKey(it.state).isActive } }
    val doneCount = remember(downloads) { downloads.count { DownloadState.fromKey(it.state) == DownloadState.COMPLETED } }
    val failedCount = remember(downloads) {
        downloads.count {
            val s = DownloadState.fromKey(it.state)
            s == DownloadState.FAILED || s == DownloadState.CANCELLED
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Downloads",
                            style = MaterialTheme.typography.displaySmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (activeCount > 0) {
                                FilledTonalIconButton(onClick = onPauseAll) {
                                    Icon(Icons.Rounded.Pause, contentDescription = "Pause all")
                                }
                                FilledTonalIconButton(onClick = onResumeAll) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume all")
                                }
                            }
                            FilledTonalIconButton(onClick = onOpenFolder) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = "Open Downloads folder")
                            }
                        }
                    }

                    AnimatedVisibility(visible = inMultiSelect) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { selectedIds = emptySet() }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Exit selection")
                                    }
                                    Text(
                                        text = "${selectedIds.size} selected",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                }
                                Row {
                                    IconButton(onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedIds = filtered.map { it.id }.toSet()
                                    }) {
                                        Icon(Icons.Rounded.SelectAll, contentDescription = "Select all")
                                    }
                                    IconButton(onClick = { selectedIds.forEach(onPause) }) {
                                        Icon(Icons.Rounded.Pause, contentDescription = "Pause selected")
                                    }
                                    IconButton(onClick = { selectedIds.forEach(onResume) }) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume selected")
                                    }
                                    IconButton(
                                        onClick = {
                                            selectedIds.forEach { onDelete(it, false) }
                                            selectedIds = emptySet()
                                        },
                                    ) {
                                        Icon(Icons.Rounded.Delete, contentDescription = "Delete selected")
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search downloads or URLs") },
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = "Search") },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                                }
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("downloads_search_field"),
                    )

                    val tabs = remember(activeCount, doneCount, failedCount) {
                        listOf(
                            DownloadsSection.ACTIVE to "Active ($activeCount)",
                            DownloadsSection.COMPLETED to "Done ($doneCount)",
                            DownloadsSection.FAILED to "Failed ($failedCount)",
                            DownloadsSection.ALL to "All",
                        )
                    }
                    ExpressiveSegmentedControl(
                        options = tabs,
                        selected = section,
                        reduceAnimations = reduceAnimations,
                        onSelect = { section = it },
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MediaTypeFilter.entries.forEach { filter ->
                                FilterChip(
                                    selected = typeFilter == filter,
                                    onClick = { typeFilter = filter },
                                    label = { Text(filter.label) },
                                )
                            }
                        }
                        if (doneCount + failedCount > 0 && section != DownloadsSection.ACTIVE) {
                            TextButton(onClick = onClearFinished) {
                                Text("Clear finished")
                            }
                        }
                    }
                }
            }

            if (filtered.isEmpty()) {
                item(key = "empty_downloads") {
                    val (emptyIcon, emptyTitle, emptySubtitle) = when (section) {
                        DownloadsSection.ACTIVE -> Triple(
                            Icons.Outlined.DownloadForOffline,
                            "Nothing downloading right now",
                            "Copy or paste any link on Home and tap a format to start downloading immediately.",
                        )
                        DownloadsSection.COMPLETED -> Triple(
                            Icons.Rounded.CheckCircle,
                            "No completed downloads yet",
                            "Finished videos, audio tracks, and files will appear here with quick Open and Share actions.",
                        )
                        DownloadsSection.FAILED -> Triple(
                            Icons.Rounded.CheckCircle,
                            "No failed downloads",
                            "All caught up! Any interrupted or expired downloads can be retried or re-fetched here.",
                        )
                        DownloadsSection.ALL -> Triple(
                            Icons.Outlined.DownloadForOffline,
                            "No downloads yet",
                            "Copy or paste any link on Home to start your first download.",
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = emptyIcon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(44.dp),
                            )
                            Text(
                                text = emptyTitle,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = emptySubtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                val runningItems = filtered.filter { DownloadState.fromKey(it.state).isRunning }
                if (runningItems.isNotEmpty() && section == DownloadsSection.ACTIVE) {
                    item(key = "live_speed_banner") {
                        val totalSpeed = runningItems.sumOf { it.speedBps }
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Bolt,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "${runningItems.size} downloading",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                                Text(
                                    text = if (totalSpeed > 0L) UrlExtractor.formatSpeed(totalSpeed) else "Connecting…",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                }
                itemsIndexed(filtered, key = { _, item -> "${section.name}_${item.id}" }) { index, item ->
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            if (value == SwipeToDismissBoxValue.EndToStart) {
                                val st = DownloadState.fromKey(item.state)
                                if (st.isActive) onCancel(item.id) else onDelete(item.id, false)
                                true
                            } else {
                                false
                            }
                        },
                    )

                    StaggeredEntrance(index = index, reduceAnimations = reduceAnimations) {
                        SwipeToDismissBox(
                            state = dismissState,
                            enableDismissFromStartToEnd = false,
                            backgroundContent = {
                                if (dismissState.dismissDirection != SwipeToDismissBoxValue.Settled) {
                                    Surface(
                                        shape = RoundedCornerShape(24.dp),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(end = 22.dp),
                                            contentAlignment = Alignment.CenterEnd,
                                        ) {
                                            Icon(
                                                Icons.Rounded.Delete,
                                                contentDescription = "Remove",
                                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                            )
                                        }
                                    }
                                }
                            },
                        ) {
                            val isSelected = item.id in selectedIds
                            DownloadItemCard(
                                item = item,
                                isSelected = isSelected,
                                reduceAnimations = reduceAnimations,
                                canMoveUp = section == DownloadsSection.ACTIVE && index > 0,
                                canMoveDown = section == DownloadsSection.ACTIVE && index < filtered.lastIndex,
                                onMoveUp = { onSwapOrder(item, filtered[index - 1]) },
                                onMoveDown = { onSwapOrder(item, filtered[index + 1]) },
                                onClick = {
                                    if (inMultiSelect) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                                    } else if (DownloadState.fromKey(item.state) == DownloadState.COMPLETED) {
                                        onOpen(item)
                                    }
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                                },
                                onPause = { onPause(item.id) },
                                onResume = { onResume(item.id) },
                                onRetry = { onRetry(item.id) },
                                onCancel = { onCancel(item.id) },
                                onOpen = { onOpen(item) },
                                onShare = { onShare(item) },
                                onSendTelegram = { onSendTelegram(item.id) },
                                onRedownload = { onRedownload(item.url) },
                                onDelete = { deleteFile -> onDelete(item.id, deleteFile) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadItemCard(
    item: DownloadEntity,
    isSelected: Boolean,
    reduceAnimations: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onSendTelegram: () -> Unit,
    onRedownload: () -> Unit,
    onDelete: (Boolean) -> Unit,
) {
    val state = DownloadState.fromKey(item.state)
    val engineType = EngineType.fromKey(item.engine)
    val tgState = TelegramUploadState.fromKey(item.telegramState)
    var menuExpanded by remember { mutableStateOf(false) }

    val isFailedOrCancelled = state == DownloadState.FAILED || state == DownloadState.CANCELLED
    val failedCardColor = MaterialTheme.colorScheme.errorContainer
        .copy(alpha = 0.22f)
        .compositeOver(MaterialTheme.colorScheme.surface)

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = when {
            isSelected -> MaterialTheme.colorScheme.secondaryContainer
            isFailedOrCancelled -> failedCardColor
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        },
        tonalElevation = if (isSelected) 3.dp else 1.dp,
        border = when {
            isSelected -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            isFailedOrCancelled -> BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.22f))
            else -> null
        },
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("download_card_${item.id}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!item.thumbnailUrl.isNullOrBlank()) {
                    // Decode at display size (54dp @ ~3x ≈ 162px) instead of
                    // full-resolution: less memory, cheaper first paint while
                    // scrolling long histories.
                    val context = LocalContext.current
                    val thumbRequest = remember(item.thumbnailUrl) {
                        ImageRequest.Builder(context)
                            .data(item.thumbnailUrl)
                            .size(192)
                            .build()
                    }
                    AsyncImage(
                        model = thumbRequest,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(60.dp)
                            .clip(RoundedCornerShape(16.dp)),
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(60.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = item.ext.uppercase().take(4),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = if (state == DownloadState.COMPLETED) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    val statusDetail = when (state) {
                        DownloadState.DOWNLOADING -> buildString {
                            val pct = (item.progress * 100f).toInt().coerceIn(0, 100)
                            if (item.bytesTotal > 0L) append("$pct% • ")
                            append(UrlExtractor.formatBytes(item.bytesDone))
                            if (item.bytesTotal > 0L) append(" / ${UrlExtractor.formatBytes(item.bytesTotal)}")
                            item.etaSec?.let { if (it > 0) append(" • ${UrlExtractor.formatEta(it)} left") }
                        }
                        DownloadState.COMPLETED -> buildString {
                            append(item.formatLabel.ifBlank { item.ext.uppercase() })
                            val sz = item.bytesTotal.takeIf { it > 0L } ?: item.bytesDone
                            if (sz > 0L) append(" • ${UrlExtractor.formatBytes(sz)}")
                            append(" • ${item.ext.uppercase()}")
                        }
                        DownloadState.FAILED -> item.errorMessage ?: "Download failed"
                        DownloadState.CANCELLED -> "Download cancelled"
                        else -> "${state.label} • ${item.formatLabel}"
                    }

                    Text(
                        text = statusDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state == DownloadState.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (state == DownloadState.DOWNLOADING) {
                        Spacer(Modifier.height(2.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    text = if (item.speedBps > 0L) {
                                        "⚡ ${UrlExtractor.formatSpeed(item.speedBps)}"
                                    } else {
                                        "Connecting…"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                            if (engineType != EngineType.YTDLP) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Text(
                                        text = "${item.connections} conn",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // Primary action button
                when (state) {
                    DownloadState.DOWNLOADING, DownloadState.QUEUED, DownloadState.FETCHING -> {
                        FilledTonalIconButton(onClick = onPause) {
                            Icon(Icons.Rounded.Pause, contentDescription = "Pause")
                        }
                    }
                    DownloadState.PAUSED -> {
                        FilledTonalIconButton(onClick = onResume) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume")
                        }
                    }
                    DownloadState.FAILED, DownloadState.CANCELLED -> {
                        FilledTonalIconButton(onClick = onRetry) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Retry")
                        }
                    }
                    DownloadState.COMPLETED -> {
                        FilledTonalIconButton(onClick = onOpen) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open file")
                        }
                    }
                    else -> Unit
                }

                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "More actions")
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        if (state == DownloadState.COMPLETED) {
                            DropdownMenuItem(
                                text = { Text("Open file") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                                onClick = {
                                    menuExpanded = false
                                    onOpen()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Share") },
                                leadingIcon = { Icon(Icons.Rounded.Share, null) },
                                onClick = {
                                    menuExpanded = false
                                    onShare()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Send to Telegram") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Send, null) },
                                onClick = {
                                    menuExpanded = false
                                    onSendTelegram()
                                },
                            )
                        }
                        if (canMoveUp) {
                            DropdownMenuItem(
                                text = { Text("Move up in queue") },
                                leadingIcon = { Icon(Icons.Rounded.ArrowUpward, null) },
                                onClick = {
                                    menuExpanded = false
                                    onMoveUp()
                                },
                            )
                        }
                        if (canMoveDown) {
                            DropdownMenuItem(
                                text = { Text("Move down in queue") },
                                leadingIcon = { Icon(Icons.Rounded.ArrowDownward, null) },
                                onClick = {
                                    menuExpanded = false
                                    onMoveDown()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Re-download link") },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                            onClick = {
                                menuExpanded = false
                                onRedownload()
                            },
                        )
                        if (state.isActive) {
                            DropdownMenuItem(
                                text = { Text("Cancel") },
                                leadingIcon = { Icon(Icons.Rounded.Close, null) },
                                onClick = {
                                    menuExpanded = false
                                    onCancel()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Remove from list") },
                            leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                            onClick = {
                                menuExpanded = false
                                onDelete(false)
                            },
                        )
                        if (state == DownloadState.COMPLETED) {
                            DropdownMenuItem(
                                text = { Text("Delete file & entry") },
                                leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                                onClick = {
                                    menuExpanded = false
                                    onDelete(true)
                                },
                            )
                        }
                    }
                }
            }

            if (state.isActive) {
                Box(modifier = Modifier.graphicsLayer()) {
                    WavyProgressBar(
                        progress = item.progress,
                        isActive = state.isRunning,
                        indeterminate = item.bytesTotal <= 0L && state != DownloadState.PAUSED,
                        reduceAnimations = reduceAnimations,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val engineBadgeIcon = when {
                    state == DownloadState.MERGING -> Icons.Outlined.Movie
                    engineType == EngineType.HLS_PLAYLIST -> Icons.Rounded.Waves
                    else -> Icons.Rounded.Bolt
                }
                val engineBadgeLabel = when {
                    state == DownloadState.MERGING -> "Mux + Save"
                    engineType == EngineType.YTDLP -> "yt-dlp"
                    engineType == EngineType.HLS_PLAYLIST -> "HLS Stream"
                    engineType == EngineType.SINGLE_STREAM -> "Stream"
                    else -> "MDM · ${item.connections}x"
                }

                if (state == DownloadState.FAILED || state == DownloadState.CANCELLED) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = if (state == DownloadState.FAILED) "Failed" else "Cancelled",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .combinedClickable(onClick = onRedownload),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = "Re-fetch",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "Re-fetch",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .combinedClickable(onClick = { onDelete(false) }),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Delete,
                                contentDescription = "Remove",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "Remove",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else if (state == DownloadState.COMPLETED) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Saved",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = engineBadgeIcon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = engineBadgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }

                if (tgState == TelegramUploadState.UPLOADED) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Outlined.CloudDone,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Telegram",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }
                    }
                }

                if (state == DownloadState.COMPLETED) {
                    Spacer(Modifier.weight(1f))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .combinedClickable(onClick = onShare),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Share,
                                contentDescription = "Share",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "Share",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
