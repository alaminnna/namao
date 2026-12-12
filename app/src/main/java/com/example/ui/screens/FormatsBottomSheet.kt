package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.domain.logic.DownloadRouter
import com.example.domain.logic.UrlExtractor
import com.example.domain.model.ExtractionErrorKind
import com.example.domain.model.FormatCategory
import com.example.domain.model.FormatOption
import com.example.domain.model.MediaInfoResult
import com.example.domain.model.PlaylistEntry
import com.example.ui.components.ExpressiveSegmentedControl
import com.example.ui.theme.bounceClick
import com.example.ui.viewmodel.ExtractionUiState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun FormatsBottomSheet(
    state: ExtractionUiState,
    connectionsCount: Int,
    telegramConfigured: Boolean,
    sendToTelegram: Boolean,
    reduceAnimations: Boolean,
    onToggleSendToTelegram: (Boolean) -> Unit,
    onSelectFormat: (
        info: MediaInfoResult,
        format: FormatOption,
        customFileName: String?,
        connectionsOverride: Int?,
        keepSheetOpen: Boolean,
    ) -> Unit,
    onOpenPlaylistEntry: (PlaylistEntry, MediaInfoResult) -> Unit,
    onDownloadAllEntries: (List<PlaylistEntry>, MediaInfoResult) -> Unit,
    onForceRefresh: (String) -> Unit,
    onRetry: (String) -> Unit,
    onRetryWithCookies: (String) -> Unit,
    onOpenCookies: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state is ExtractionUiState.Idle) return

    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var targetFraction by remember { mutableFloatStateOf(if (reduceAnimations) 0.62f else 0.08f) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!reduceAnimations) {
            targetFraction = 0.62f
        }
    }

    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = if (isDragging || reduceAnimations) {
            tween(durationMillis = 0)
        } else {
            spring(dampingRatio = 0.70f, stiffness = 340f)
        },
        label = "sheet_fraction",
    )

    val cornerRadiusDp = when {
        animatedFraction >= 0.95f -> 0.dp
        animatedFraction > 0.85f -> {
            val t = ((animatedFraction - 0.85f) / 0.10f).coerceIn(0f, 1f)
            (32f - (t * 16f)).dp
        }
        else -> 32.dp
    }

    fun snapSheet(current: Float) {
        isDragging = false
        if (current < 0.38f) {
            onDismiss()
            return
        }
        val nextSnap = if (current >= 0.76f) 0.96f else 0.60f
        if (nextSnap != targetFraction) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        targetFraction = nextSnap
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            val maxHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            val formatsListState = rememberLazyListState()

            val listNestedScroll = remember(maxHeightPx, formatsListState) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (source == NestedScrollSource.UserInput && available.y < 0f && targetFraction < 0.95f) {
                            isDragging = true
                            val deltaFraction = -available.y / maxHeightPx
                            targetFraction = (targetFraction + deltaFraction).coerceIn(0.38f, 0.96f)
                            return Offset(0f, available.y)
                        }
                        return Offset.Zero
                    }

                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        val atTop = formatsListState.firstVisibleItemIndex == 0 &&
                            formatsListState.firstVisibleItemScrollOffset == 0
                        if (source == NestedScrollSource.UserInput && available.y > 0f && atTop && targetFraction > 0.38f) {
                            isDragging = true
                            val deltaFraction = -available.y / maxHeightPx
                            targetFraction = (targetFraction + deltaFraction).coerceIn(0.32f, 0.96f)
                            return Offset(0f, available.y)
                        }
                        return Offset.Zero
                    }

                    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                        if (isDragging) {
                            snapSheet(targetFraction)
                        }
                        return super.onPostFling(consumed, available)
                    }
                }
            }

            // Scrim
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = (0.50f * animatedFraction).coerceIn(0f, 0.55f)))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )

            val sheetContainerColor = MaterialTheme.colorScheme.surface

            Surface(
                shape = RoundedCornerShape(topStart = cornerRadiusDp, topEnd = cornerRadiusDp),
                color = sheetContainerColor,
                tonalElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(maxHeight * animatedFraction)
                    .testTag("formats_expandable_sheet"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                ) {
                    // Draggable handle + pinned header area
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(maxHeightPx) {
                                detectVerticalDragGestures(
                                    onDragStart = { isDragging = true },
                                    onDragEnd = { snapSheet(targetFraction) },
                                    onDragCancel = { snapSheet(targetFraction) },
                                    onVerticalDrag = { _, dragAmount ->
                                        val delta = -dragAmount / maxHeightPx
                                        targetFraction = (targetFraction + delta).coerceIn(0.30f, 0.96f)
                                    },
                                )
                            }
                            .padding(horizontal = 20.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp, bottom = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(42.dp)
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.outlineVariant),
                            )
                        }

                        if (state is ExtractionUiState.Success) {
                            val info = state.result
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (!info.thumbnailUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = info.thumbnailUrl,
                                        contentDescription = info.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(64.dp)
                                            .clip(RoundedCornerShape(18.dp)),
                                    )
                                } else {
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.size(64.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = when {
                                                    info.isCollection -> Icons.Rounded.PlaylistPlay
                                                    info.isDirectFile -> Icons.Outlined.InsertDriveFile
                                                    else -> Icons.Rounded.Movie
                                                },
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(28.dp),
                                            )
                                        }
                                    }
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = info.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val dur = UrlExtractor.formatDuration(info.durationSec)
                                    val metaLine = buildString {
                                        append(info.uploader)
                                        if (info.isCollection) {
                                            append(" • ${info.entries.size} videos")
                                        } else if (dur.isNotEmpty()) {
                                            append(" • $dur")
                                        }
                                    }
                                    Text(
                                        text = metaLine,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )

                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (state.isFromCache && state.cachedAtMs != null) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    Icon(
                                                        Icons.Rounded.Bolt,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(12.dp),
                                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    )
                                                    Text(
                                                        text = "Instant Cache • ${UrlExtractor.formatRelativeCacheAge(state.cachedAtMs).removePrefix("Cached ")}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    )
                                                }
                                            }
                                        }
                                        if (!info.cookieSiteUsed.isNullOrBlank()) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Icon(
                                                        Icons.Outlined.Cookie,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(12.dp),
                                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                                    )
                                                    Spacer(Modifier.width(3.dp))
                                                    Text(
                                                        text = info.cookieSiteUsed,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (state.isRefreshingInBackground) {
                                        CircularProgressIndicator(
                                            modifier = Modifier
                                                .padding(8.dp)
                                                .size(18.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        IconButton(
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onForceRefresh(info.url)
                                            },
                                            modifier = Modifier.testTag("formats_refresh_button"),
                                        ) {
                                            Icon(
                                                Icons.Rounded.Refresh,
                                                contentDescription = "Refresh formats",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = onDismiss,
                                        modifier = Modifier.testTag("formats_close_button"),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = "Close",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        }
                    }

                    // Scrollable body
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        when (state) {
                            is ExtractionUiState.Loading -> {
                                LoadingSkeletonContent(url = state.url, stage = state.stage, onCancel = onDismiss)
                            }

                            is ExtractionUiState.Error -> {
                                ErrorContent(
                                    error = state,
                                    onRetry = { onRetry(state.url) },
                                    onRetryWithCookies = { onRetryWithCookies(state.url) },
                                    onOpenCookies = {
                                        onDismiss()
                                        onOpenCookies()
                                    },
                                    onClose = onDismiss,
                                )
                            }

                            is ExtractionUiState.Success -> {
                                val info = state.result
                                var customFileName by remember(info.url) {
                                    mutableStateOf(info.directFileName?.substringBeforeLast('.') ?: info.title)
                                }
                                var connectionsOverride by remember(info.url) { mutableStateOf<Int?>(null) }
                                var audioConvertChoice by remember(info.url) { mutableStateOf("Original") }
                                var embedMetadata by remember(info.url) { mutableStateOf(true) }
                                var downloadSubtitles by remember(info.url) { mutableStateOf(false) }
                                var advancedExpanded by remember(info.url) { mutableStateOf(false) }

                                if (info.isCollection) {
                                    CollectionEntriesPicker(
                                        info = info,
                                        reduceAnimations = reduceAnimations,
                                        onOpenEntry = { entry -> onOpenPlaylistEntry(entry, info) },
                                        onDownloadAll = { onDownloadAllEntries(info.entries, info) },
                                    )
                                } else if (info.isDirectFile && info.formats.size == 1) {
                                    val directFmt = info.formats.first()
                                    Surface(
                                        shape = RoundedCornerShape(24.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(18.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Text(
                                                text = "Direct file ready",
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            Text(
                                                text = info.directFileName ?: info.title,
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                AssistChip(
                                                    onClick = {},
                                                    label = { Text(info.directMimeType ?: directFmt.ext.uppercase()) },
                                                )
                                                AssistChip(
                                                    onClick = {},
                                                    label = { Text(UrlExtractor.formatBytes(info.directFileSize)) },
                                                )
                                                AssistChip(
                                                    onClick = {},
                                                    label = {
                                                        val c = connectionsOverride ?: connectionsCount
                                                        Text(if (info.acceptsRanges) "$c connections" else "Single stream")
                                                    },
                                                )
                                            }
                                            Button(
                                                onClick = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    onSelectFormat(info, directFmt, customFileName, connectionsOverride, false)
                                                },
                                                shape = RoundedCornerShape(20.dp),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(50.dp)
                                                    .testTag("direct_download_button"),
                                            ) {
                                                Icon(Icons.Rounded.Download, contentDescription = null)
                                                Spacer(Modifier.width(8.dp))
                                                Text("Download immediately")
                                            }
                                        }
                                    }
                                } else {
                                    var selectedCategory by remember(info.url) {
                                        val hasCombined = info.formats.any { it.category == FormatCategory.COMBINED }
                                        val hasVideoOnly = info.formats.any { it.category == FormatCategory.VIDEO_ONLY }
                                        mutableStateOf(
                                            when {
                                                hasCombined -> FormatCategory.COMBINED
                                                hasVideoOnly -> FormatCategory.VIDEO_ONLY
                                                else -> FormatCategory.AUDIO_ONLY
                                            },
                                        )
                                    }

                                    // Quick picks
                                    val bestVideo = remember(info) { DownloadRouter.pickBestVideo(info.formats) }
                                    val bestAudio = remember(info) { DownloadRouter.pickBestAudio(info.formats, "m4a") }
                                    val anyAudio = remember(info) { DownloadRouter.pickBestAudio(info.formats, null) }

                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (bestVideo != null) {
                                            FilterChip(
                                                selected = false,
                                                onClick = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    onSelectFormat(info, bestVideo, customFileName, connectionsOverride, false)
                                                },
                                                label = { Text("Best video (${bestVideo.qualityBadge})") },
                                                leadingIcon = {
                                                    Icon(Icons.Rounded.HighQuality, contentDescription = null, Modifier.size(16.dp))
                                                },
                                            )
                                        }
                                        val mp3Target = bestAudio ?: anyAudio
                                        if (mp3Target != null) {
                                            FilterChip(
                                                selected = false,
                                                onClick = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    val mp3Format = mp3Target.copy(
                                                        ext = "mp3",
                                                        formatNote = "Best MP3",
                                                    )
                                                    onSelectFormat(info, mp3Format, customFileName, connectionsOverride, false)
                                                },
                                                label = { Text("Best MP3") },
                                                leadingIcon = {
                                                    Icon(Icons.Rounded.AudioFile, contentDescription = null, Modifier.size(16.dp))
                                                },
                                            )
                                        }
                                    }

                                    Spacer(Modifier.height(8.dp))

                                    // Expandable "Advanced Options" Accordion Pill
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        advancedExpanded = !advancedExpanded
                                                    }
                                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Icon(
                                                        Icons.Rounded.Tune,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                    Text(
                                                        text = "Advanced Options",
                                                        style = MaterialTheme.typography.labelLarge,
                                                    )
                                                    val activeSummary = buildList {
                                                        if (connectionsOverride != null) add("${connectionsOverride}x")
                                                        if (audioConvertChoice != "Original") add(audioConvertChoice)
                                                        if (sendToTelegram) add("TG")
                                                    }.joinToString(" • ")
                                                    if (activeSummary.isNotEmpty()) {
                                                        Text(
                                                            text = activeSummary,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.primary,
                                                        )
                                                    }
                                                }
                                                Icon(
                                                    imageVector = if (advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                                    contentDescription = "Toggle Advanced Options",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }

                                            AnimatedVisibility(
                                                visible = advancedExpanded,
                                                enter = expandVertically() + fadeIn(),
                                                exit = shrinkVertically() + fadeOut(),
                                            ) {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                                ) {
                                                    OutlinedTextField(
                                                        value = customFileName,
                                                        onValueChange = { customFileName = it },
                                                        label = { Text("Custom Filename") },
                                                        singleLine = true,
                                                        shape = RoundedCornerShape(14.dp),
                                                        modifier = Modifier.fillMaxWidth(),
                                                    )

                                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        Text(
                                                            text = "Audio Format Preference",
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            listOf("Original", "MP3 320k", "M4A", "OPUS").forEach { option ->
                                                                FilterChip(
                                                                    selected = audioConvertChoice == option,
                                                                    onClick = { audioConvertChoice = option },
                                                                    label = { Text(option) },
                                                                )
                                                            }
                                                        }
                                                    }

                                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        Text(
                                                            text = "Connections Override",
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            listOf(null to "Auto ($connectionsCount)", 4 to "4", 8 to "8", 16 to "16").forEach { (valInt, label) ->
                                                                FilterChip(
                                                                    selected = connectionsOverride == valInt,
                                                                    onClick = { connectionsOverride = valInt },
                                                                    label = { Text(label) },
                                                                )
                                                            }
                                                        }
                                                    }

                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                    ) {
                                                        Text("Embed Thumbnail & Metadata", style = MaterialTheme.typography.bodyMedium)
                                                        Switch(checked = embedMetadata, onCheckedChange = { embedMetadata = it })
                                                    }

                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                    ) {
                                                        Text("Download Subtitles (if available)", style = MaterialTheme.typography.bodyMedium)
                                                        Switch(checked = downloadSubtitles, onCheckedChange = { downloadSubtitles = it })
                                                    }

                                                    if (telegramConfigured) {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.SpaceBetween,
                                                        ) {
                                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                                Icon(
                                                                    Icons.AutoMirrored.Rounded.Send,
                                                                    contentDescription = null,
                                                                    tint = MaterialTheme.colorScheme.primary,
                                                                    modifier = Modifier.size(16.dp),
                                                                )
                                                                Spacer(Modifier.width(8.dp))
                                                                Text("Auto-Send to Telegram", style = MaterialTheme.typography.bodyMedium)
                                                            }
                                                            Switch(checked = sendToTelegram, onCheckedChange = onToggleSendToTelegram)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    Spacer(Modifier.height(10.dp))

                                    val categories = remember(info.formats) {
                                        listOf(
                                            FormatCategory.COMBINED to "Video+Audio (${info.formats.count { it.category == FormatCategory.COMBINED }})",
                                            FormatCategory.VIDEO_ONLY to "Video (${info.formats.count { it.category == FormatCategory.VIDEO_ONLY }})",
                                            FormatCategory.AUDIO_ONLY to "Audio (${info.formats.count { it.category == FormatCategory.AUDIO_ONLY }})",
                                        )
                                    }

                                    ExpressiveSegmentedControl(
                                        options = categories,
                                        selected = selectedCategory,
                                        reduceAnimations = reduceAnimations,
                                        onSelect = { selectedCategory = it },
                                    )

                                    Spacer(Modifier.height(10.dp))

                                    val filtered = remember(info.formats, selectedCategory) {
                                        val base = info.formats.filter { it.category == selectedCategory }
                                        if (selectedCategory == FormatCategory.AUDIO_ONLY && base.isNotEmpty()) {
                                            val anchor = base.first()
                                            val mp3Presets = listOf(320, 256, 128).map { kbps ->
                                                anchor.copy(
                                                    formatId = "${anchor.formatId}_mp3_$kbps",
                                                    ext = "mp3",
                                                    tbrKbps = kbps.toDouble(),
                                                    formatNote = "MP3 • $kbps kbps",
                                                )
                                            }
                                            mp3Presets + base
                                        } else {
                                            base
                                        }
                                    }

                                    if (filtered.isEmpty()) {
                                        Surface(
                                            shape = RoundedCornerShape(20.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                text = "No streams in this category. Try Video+Audio or Audio.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(18.dp),
                                            )
                                        }
                                    } else {
                                        LazyColumn(
                                            state = formatsListState,
                                            contentPadding = PaddingValues(bottom = 16.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxWidth()
                                                .nestedScroll(listNestedScroll),
                                        ) {
                                            itemsIndexed(filtered, key = { idx, it -> "${it.formatId}_${idx}" }) { _, format ->
                                                val chosenFormat = if (format.isAudioOnly && audioConvertChoice == "MP3 320k") {
                                                    format.copy(ext = "mp3", formatNote = "MP3 Audio")
                                                } else {
                                                    format
                                                }
                                                FormatRowCard(
                                                    format = chosenFormat,
                                                    reduceAnimations = reduceAnimations,
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        onSelectFormat(info, chosenFormat, customFileName, connectionsOverride, false)
                                                    },
                                                    onLongClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        onSelectFormat(info, chosenFormat, customFileName, connectionsOverride, true)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            ExtractionUiState.Idle -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollectionEntriesPicker(
    info: MediaInfoResult,
    reduceAnimations: Boolean,
    onOpenEntry: (PlaylistEntry) -> Unit,
    onDownloadAll: () -> Unit,
) {
    val hasDirectFormats = remember(info.entries) { info.entries.any { it.directFormats.isNotEmpty() } }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Tap any video to inspect formats",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hasDirectFormats) {
                FilledTonalButton(
                    onClick = onDownloadAll,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.testTag("playlist_queue_all_button"),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Queue top ${info.entries.take(10).size}")
                }
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(340.dp),
        ) {
            itemsIndexed(info.entries, key = { idx, item -> "${item.id}_$idx" }) { _, entry ->
                Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .bounceClick(reduceAnimations = reduceAnimations) {
                                onOpenEntry(entry)
                            }
                            .testTag("playlist_entry_${entry.id}"),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (!entry.thumbnailUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = entry.thumbnailUrl,
                                    contentDescription = entry.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(width = 72.dp, height = 52.dp)
                                        .clip(RoundedCornerShape(12.dp)),
                                )
                            } else {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.size(width = 72.dp, height = 52.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Rounded.Movie,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = entry.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sub = buildString {
                                    entry.uploader?.takeIf { it.isNotBlank() }?.let { append(it) }
                                    val dur = UrlExtractor.formatDuration(entry.durationSec)
                                    if (dur.isNotEmpty()) {
                                        if (isNotEmpty()) append(" • ")
                                        append(dur)
                                    }
                                    if (entry.directFormats.isNotEmpty()) {
                                        if (isNotEmpty()) append(" • ")
                                        append("${entry.directFormats.size} streams ready")
                                    }
                                }
                                if (sub.isNotBlank()) {
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = "Open video formats",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FormatRowCard(
    format: FormatOption,
    reduceAnimations: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .testTag("format_row_${format.formatId}"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Text(
                    text = format.qualityBadge,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = format.ext.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                    if (format.pairedAudioUrl != null && !format.formatNote.contains("Auto Merge", ignoreCase = true)) {
                        Text(
                            text = "+ Auto Merge",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else if (format.formatNote.contains("Auto Merge", ignoreCase = true)) {
                        Text(
                            text = "Auto Merge",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (format.isHls) {
                        Text(
                            text = "HLS",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }

                val codecDetails = buildString {
                    if (format.vcodec != "none") append(format.vcodec)
                    if (format.acodec != "none") {
                        if (isNotEmpty()) append(" • ")
                        append(format.acodec)
                    }
                    format.tbrKbps?.let {
                        if (isNotEmpty()) append(" • ")
                        append("${it.toInt()} kbps")
                    }
                }
                if (codecDetails.isNotBlank()) {
                    Text(
                        text = codecDetails,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                val sizeStr = format.effectiveSizeBytes?.let { bytes ->
                    (if (format.isEstimatedSize) "~" else "") + UrlExtractor.formatBytes(bytes)
                } ?: "Stream"
                Text(
                    text = sizeStr,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = "Download ${format.qualityBadge}",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LoadingSkeletonContent(
    url: String,
    stage: com.example.domain.model.ExtractionStage =
        com.example.domain.model.ExtractionStage.DETECTING_PLATFORM,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ContainedLoadingIndicator()

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stage.label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }

        TextButton(onClick = onCancel) {
            Text("Cancel")
        }
    }
}

@Composable
private fun ErrorContent(
    error: ExtractionUiState.Error,
    onRetry: () -> Unit,
    onRetryWithCookies: () -> Unit,
    onOpenCookies: () -> Unit,
    onClose: () -> Unit,
) {
    var showRawError by remember(error) { mutableStateOf(false) }
    val isAuthError = error.errorKind == ExtractionErrorKind.AUTH_REQUIRED

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (isAuthError) {
                    MaterialTheme.colorScheme.tertiaryContainer
                } else {
                    MaterialTheme.colorScheme.errorContainer
                },
            ) {
                Icon(
                    imageVector = if (isAuthError) Icons.Outlined.Cookie else Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = if (isAuthError) {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    },
                    modifier = Modifier.padding(12.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isAuthError) "Private or age-restricted link" else "Could not fetch formats",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = error.url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (isAuthError) {
                        "This looks private or age-restricted. Sign in with cookies to access it?"
                    } else {
                        error.message
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                TextButton(
                    onClick = { showRawError = !showRawError },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    modifier = Modifier.testTag("toggle_raw_error_button"),
                ) {
                    Text(
                        text = if (showRawError) "Hide raw error" else "View raw error",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (showRawError) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
                AnimatedVisibility(visible = showRawError) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = error.rawError,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.weight(1f),
            ) {
                Text("Close")
            }
            if (isAuthError) {
                Button(
                    onClick = onOpenCookies,
                    modifier = Modifier
                        .weight(1.4f)
                        .testTag("error_sign_in_button"),
                ) {
                    Icon(Icons.Outlined.Cookie, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Sign In")
                }
            } else {
                Button(
                    onClick = onRetry,
                    modifier = Modifier
                        .weight(1.4f)
                        .testTag("error_retry_button"),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Retry")
                }
            }
        }

        if (!isAuthError) {
            TextButton(
                onClick = onRetryWithCookies,
                modifier = Modifier
                    .align(Alignment.End)
                    .testTag("error_try_cookies_anyway_button"),
            ) {
                Icon(Icons.Outlined.Cookie, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Try with saved cookies anyway")
            }
        }
    }
}
