package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.NamaoMotion
import com.example.ui.theme.bounceClick
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

enum class NamaoTab(
    val route: String,
    val label: String,
    val filledIcon: ImageVector,
    val outlinedIcon: ImageVector,
    val testTag: String,
) {
    HOME("home", "Home", Icons.Rounded.Home, Icons.Outlined.Home, "tab_home"),
    DOWNLOADS("downloads", "Downloads", Icons.Rounded.Download, Icons.Outlined.Download, "tab_downloads"),
    SETTINGS("settings", "Settings", Icons.Rounded.Settings, Icons.Outlined.Settings, "tab_settings"),
    INFO("info", "Info", Icons.Rounded.Info, Icons.Outlined.Info, "tab_info"),
}

@Composable
fun FloatingPillTabBar(
    currentTab: NamaoTab,
    activeDownloadCount: Int,
    visible: Boolean,
    reduceAnimations: Boolean,
    onSelectTab: (NamaoTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    var badgeScaleTarget by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(activeDownloadCount) {
        if (activeDownloadCount > 0 && !reduceAnimations) {
            badgeScaleTarget = 1.24f
            kotlinx.coroutines.delay(140)
            badgeScaleTarget = 1f
        }
    }
    val badgeScale by animateFloatAsState(
        targetValue = badgeScaleTarget,
        animationSpec = NamaoMotion.MicroSpring,
        label = "badge_bounce",
    )

    AnimatedVisibility(
        visible = visible,
        enter = if (reduceAnimations) fadeIn() else slideInVertically(
            initialOffsetY = { (it * 1.4f).toInt() },
            animationSpec = spring(stiffness = 380f, dampingRatio = 0.75f),
        ) + fadeIn(tween(180)),
        exit = if (reduceAnimations) fadeOut() else slideOutVertically(
            targetOffsetY = { (it * 1.4f).toInt() },
            animationSpec = tween(220),
        ) + fadeOut(tween(160)),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val barColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f)

            Surface(
                shape = RoundedCornerShape(34.dp),
                color = barColor,
                tonalElevation = 8.dp,
                shadowElevation = 12.dp,
                modifier = Modifier.height(64.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    NamaoTab.entries.forEach { tab ->
                        val selected = tab == currentTab
                        val pillAlpha by animateFloatAsState(
                            targetValue = if (selected) 1f else 0f,
                            animationSpec = NamaoMotion.SpatialSpring,
                            label = "tab_pill_alpha",
                        )
                        val iconScale by animateFloatAsState(
                            targetValue = if (selected && !reduceAnimations) 1.08f else 1f,
                            animationSpec = NamaoMotion.MicroSpring,
                            label = "tab_icon_scale",
                        )

                        Surface(
                            shape = RoundedCornerShape(26.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = pillAlpha),
                            modifier = Modifier
                                .testTag(tab.testTag)
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(26.dp))
                                .bounceClick(
                                    reduceAnimations = reduceAnimations,
                                    hapticOnClick = false,
                                ) {
                                    if (!selected) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    onSelectTab(tab)
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    horizontal = if (selected) 16.dp else 13.dp,
                                    vertical = 10.dp,
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                BadgedBox(
                                    badge = {
                                        if (tab == NamaoTab.DOWNLOADS && activeDownloadCount > 0) {
                                            Badge(
                                                containerColor = MaterialTheme.colorScheme.primary,
                                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.graphicsLayer {
                                                    scaleX = badgeScale
                                                    scaleY = badgeScale
                                                },
                                            ) {
                                                Text(
                                                    text = if (activeDownloadCount > 99) "99+" else activeDownloadCount.toString(),
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (selected) tab.filledIcon else tab.outlinedIcon,
                                        contentDescription = tab.label,
                                        tint = if (selected) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier
                                            .size(22.dp)
                                            .graphicsLayer {
                                                scaleX = iconScale
                                                scaleY = iconScale
                                            },
                                    )
                                }

                                AnimatedVisibility(visible = selected) {
                                    Row {
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = tab.label,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NamaoNavigationRail(
    currentTab: NamaoTab,
    activeDownloadCount: Int,
    onSelectTab: (NamaoTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier,
    ) {
        Spacer(Modifier.height(16.dp))
        NamaoTab.entries.forEach { tab ->
            val selected = tab == currentTab
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                modifier = Modifier.testTag("${tab.testTag}_rail"),
                icon = {
                    BadgedBox(
                        badge = {
                            if (tab == NamaoTab.DOWNLOADS && activeDownloadCount > 0) {
                                Badge { Text(activeDownloadCount.toString()) }
                            }
                        },
                    ) {
                        Icon(
                            imageVector = if (selected) tab.filledIcon else tab.outlinedIcon,
                            contentDescription = tab.label,
                        )
                    }
                },
                label = { Text(tab.label) },
            )
        }
    }
}

/**
 * Material 3 Expressive Pill Segmented Switcher with sliding spring indicator and zero harsh borders.
 */
@Composable
fun <T> ExpressiveSegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    reduceAnimations: Boolean,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val haptic = LocalHapticFeedback.current

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp),
        ) {
            val itemWidth = maxWidth / options.size.coerceAtLeast(1)
            val indicatorOffset by animateDpAsState(
                targetValue = itemWidth * selectedIndex,
                animationSpec = if (reduceAnimations) tween(0) else spring(
                    dampingRatio = 0.75f,
                    stiffness = 420f,
                ),
                label = "segment_slide",
            )

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(itemWidth)
                    .fillMaxHeight(),
            ) {}

            Row(modifier = Modifier.fillMaxSize()) {
                options.forEach { (value, label) ->
                    val isSelected = value == selected
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(20.dp))
                            .clickable {
                                if (!isSelected) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(value)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Material 3 Expressive discrete pill slider with 16dp capsule track, step dots on inactive side only,
 * 4dp x 28dp rounded vertical pill thumb with gap cutout, and haptic tick on step changes.
 */
@Composable
fun ExpressiveStepSlider(
    value: Int,
    range: IntRange,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val primary = MaterialTheme.colorScheme.primary
    val inactiveTrack = MaterialTheme.colorScheme.surfaceContainerHighest
    val dotColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
    val surfaceBg = MaterialTheme.colorScheme.surfaceContainerLow

    val totalSteps = (range.last - range.first).coerceAtLeast(1)
    val normalized = ((value - range.first).toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = normalized,
        animationSpec = NamaoMotion.MicroSpring,
        label = "slider_fraction",
    )

    var widthPx by remember { mutableIntStateOf(1) }

    fun updateFromX(x: Float) {
        val ratio = (x / widthPx.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
        val stepped = (range.first + (ratio * totalSteps).roundToInt()).coerceIn(range.first, range.last)
        if (stepped != value) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onValueChange(stepped)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
            .pointerInput(range, value) {
                detectTapGestures { offset -> updateFromX(offset.x) }
            }
            .pointerInput(range, value) {
                detectDragGestures { change, _ ->
                    change.consume()
                    updateFromX(change.position.x)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val trackHeight = 16.dp.toPx()
            val trackTop = (size.height - trackHeight) / 2f
            val thumbWidth = 4.dp.toPx()
            val thumbHeight = 28.dp.toPx()
            val gap = 5.dp.toPx()
            val thumbX = (animatedFraction * (size.width - thumbWidth * 2)).coerceIn(0f, size.width - thumbWidth) + thumbWidth / 2f

            // Active capsule on left of thumb gap
            val activeEnd = (thumbX - gap - thumbWidth / 2f).coerceAtLeast(0f)
            if (activeEnd > 2f) {
                drawRoundRect(
                    color = primary,
                    topLeft = Offset(0f, trackTop),
                    size = Size(activeEnd, trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
                )
            }

            // Inactive capsule on right of thumb gap
            val inactiveStart = (thumbX + gap + thumbWidth / 2f).coerceAtMost(size.width)
            if (size.width - inactiveStart > 2f) {
                drawRoundRect(
                    color = inactiveTrack,
                    topLeft = Offset(inactiveStart, trackTop),
                    size = Size(size.width - inactiveStart, trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
                )
            }

            // Stop indicator dots ONLY on the inactive side
            val dotRadius = 2.dp.toPx()
            for (step in range) {
                val frac = (step - range.first).toFloat() / totalSteps.toFloat()
                val dotX = frac * (size.width - trackHeight) + trackHeight / 2f
                if (dotX > inactiveStart + 6.dp.toPx()) {
                    drawCircle(
                        color = dotColor,
                        radius = dotRadius,
                        center = Offset(dotX, size.height / 2f),
                    )
                }
            }

            // Clean gap buffer & vertical pill thumb
            drawRoundRect(
                color = surfaceBg,
                topLeft = Offset(thumbX - thumbWidth / 2f - 2.dp.toPx(), (size.height - thumbHeight) / 2f),
                size = Size(thumbWidth + 4.dp.toPx(), thumbHeight),
                cornerRadius = CornerRadius(thumbWidth, thumbWidth),
            )
            drawRoundRect(
                color = primary,
                topLeft = Offset(thumbX - thumbWidth / 2f, (size.height - thumbHeight) / 2f),
                size = Size(thumbWidth, thumbHeight),
                cornerRadius = CornerRadius(thumbWidth / 2f, thumbWidth / 2f),
            )
        }
    }
}

@Composable
fun WavyProgressBar(
    progress: Float,
    isActive: Boolean,
    indeterminate: Boolean,
    reduceAnimations: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest

    val phase = if (isActive && !reduceAnimations) {
        val infiniteTransition = rememberInfiniteTransition(label = "wavy_progress")
        val rawPhase by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wave_phase",
        )
        val quantized by remember {
            derivedStateOf {
                val cycle = (2f * PI).toFloat()
                (rawPhase * 36f / cycle).roundToInt() * cycle / 36f
            }
        }
        quantized
    } else {
        0f
    }

    val wavePath = remember { Path() }

    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = if (reduceAnimations) tween(0) else tween(durationMillis = 180, easing = LinearEasing),
        label = "progress_smooth",
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(12.dp)
            .graphicsLayer(),
    ) {
        val midY = size.height / 2f
        val strokeWidth = 4.5.dp.toPx()

        if (indeterminate && isActive) {
            val segWidth = size.width * 0.35f
            val sweep = ((phase / (2f * PI).toFloat()) * (size.width + segWidth)) - segWidth
            drawLine(
                color = trackColor,
                start = Offset(0f, midY),
                end = Offset(size.width, midY),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = activeColor,
                start = Offset(sweep.coerceAtLeast(0f), midY),
                end = Offset((sweep + segWidth).coerceAtMost(size.width), midY),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
            return@Canvas
        }

        val activeWidth = (size.width * animatedProgress).coerceIn(0f, size.width)
        if (activeWidth < size.width) {
            drawLine(
                color = trackColor,
                start = Offset(activeWidth, midY),
                end = Offset(size.width, midY),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
        }

        if (activeWidth > 2f) {
            if (isActive && !reduceAnimations && activeWidth > 16f) {
                wavePath.reset()
                val amplitude = 2.4.dp.toPx()
                val wavelength = 18.dp.toPx()
                var x = 0f
                wavePath.moveTo(0f, midY + sin(phase) * amplitude)
                while (x <= activeWidth) {
                    val y = midY + sin((x / wavelength) * 2f * PI.toFloat() - phase) * amplitude
                    wavePath.lineTo(x, y)
                    x += 6f
                }
                drawPath(
                    path = wavePath,
                    color = activeColor,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                )
            } else {
                drawLine(
                    color = activeColor,
                    start = Offset(0f, midY),
                    end = Offset(activeWidth, midY),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
fun NamaoHeroArtwork(
    modifier: Modifier = Modifier,
    reduceAnimations: Boolean = false,
) {
    val primary = MaterialTheme.colorScheme.primary
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val surfaceContainerHigh = MaterialTheme.colorScheme.surfaceContainerHigh

    val infiniteTransition = rememberInfiniteTransition(label = "namao_hero_float")
    val floatOffsetDp by infiniteTransition.animateFloat(
        initialValue = -5f,
        targetValue = 5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "float_y",
    )
    val scalePulse by infiniteTransition.animateFloat(
        initialValue = 0.985f,
        targetValue = 1.025f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "scale_pulse",
    )
    // Quantize both hero animations to coarse steps (~30 fps): visually
    // identical drift, far fewer graphics-layer invalidations.
    val floatOffsetStep by remember {
        derivedStateOf { (floatOffsetDp * 2f).roundToInt() / 2f }
    }
    val scalePulseStep by remember {
        derivedStateOf { (scalePulse * 250f).roundToInt() / 250f }
    }

    Box(
        modifier = modifier
            .size(124.dp)
            .graphicsLayer {
                if (!reduceAnimations) {
                    translationY = floatOffsetStep.dp.toPx()
                    scaleX = scalePulseStep
                    scaleY = scalePulseStep
                }
            }
            .clip(RoundedCornerShape(34.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        primaryContainer.copy(alpha = 0.45f),
                        surfaceContainerHigh.copy(alpha = 0.85f),
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(92.dp)
                .clip(CircleShape)
                .background(primary.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(id = R.drawable.namao_logo),
                contentDescription = "Namao Logo",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
            )
        }
    }
}

@Composable
fun NamaoBrandBadge(
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = modifier.size(34.dp),
    ) {
        Image(
            painter = painterResource(id = R.drawable.namao_logo),
            contentDescription = "Namao Logo",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .padding(5.dp),
        )
    }
}

@Composable
fun DeveloperAvatarArt(
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        border = BorderStroke(3.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        tonalElevation = 4.dp,
        modifier = modifier.size(104.dp),
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_dev_alamin),
            contentDescription = "Portrait of developer AL AMIN",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape),
        )
    }
}
