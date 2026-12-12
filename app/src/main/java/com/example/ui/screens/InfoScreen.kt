package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.ui.components.DeveloperAvatarArt
import com.example.ui.components.NamaoBrandBadge
import com.example.ui.theme.StaggeredEntrance
import kotlinx.coroutines.flow.distinctUntilChanged

private data class DeveloperLink(
    val title: String,
    val subtitle: String,
    val url: String,
    val icon: ImageVector,
    val isEmail: Boolean = false,
)

private data class SkillGroup(
    val category: String,
    val items: List<String>,
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun InfoScreen(
    reduceAnimations: Boolean,
    onNotify: (String) -> Unit,
    onScrollDirectionChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    var showLicensesDialog by remember { mutableStateOf(false) }
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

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

    fun openLink(url: String, isEmail: Boolean = false) {
        runCatching {
            if (isEmail) {
                context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(url)))
            } else {
                CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .build()
                    .launchUrl(context, Uri.parse(url))
            }
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }.onFailure {
                clipboard.setText(AnnotatedString(url))
                onNotify("Copied link to clipboard")
            }
        }
    }

    val links = remember {
        listOf(
            DeveloperLink("Website", "alaminnna.ami.bd", "https://alaminnna.ami.bd", Icons.Outlined.Language),
            DeveloperLink("Selected Works", "alaminnna.ami.bd/works", "https://alaminnna.ami.bd/works", Icons.Outlined.WorkOutline),
            DeveloperLink("Developer Info", "alaminnna.ami.bd/info", "https://alaminnna.ami.bd/info", Icons.Outlined.Person),
            DeveloperLink("Contact", "alaminnna.ami.bd/contact", "https://alaminnna.ami.bd/contact", Icons.Outlined.Language),
            DeveloperLink("GitHub", "github.com/alaminnna", "https://github.com/alaminnna", Icons.Outlined.Code),
            DeveloperLink("LinkedIn", "linkedin.com/in/alaminnna", "https://linkedin.com/in/alaminnna", Icons.Outlined.Person),
            DeveloperLink("Instagram", "instagram.com/alaminnna", "https://instagram.com/alaminnna", Icons.Outlined.Person),
            DeveloperLink("YouTube", "youtube.com/@alaminnna", "https://youtube.com/@alaminnna", Icons.Outlined.PlayCircle),
            DeveloperLink("Email", "ikalamin0@gmail.com", "mailto:ikalamin0@gmail.com", Icons.Outlined.Email, isEmail = true),
        )
    }

    val skillGroups = remember {
        listOf(
            SkillGroup(
                category = "Frontend & UI",
                items = listOf("HTML", "CSS", "JavaScript", "TypeScript", "React", "Next.js", "Tailwind CSS", "Figma"),
            ),
            SkillGroup(
                category = "Backend & AI",
                items = listOf("Node.js", "Express.js", "Python", "OpenAI API", "AI Integration", "Automation"),
            ),
            SkillGroup(
                category = "Cloud & Tooling",
                items = listOf("MongoDB", "Firebase", "Supabase", "Git & GitHub", "Vercel"),
            ),
        )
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
            item(key = "hero") {
                StaggeredEntrance(index = 0, reduceAnimations = reduceAnimations) {
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            DeveloperAvatarArt()
                            Text(
                                text = "AL AMIN (Al A Min)",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                textAlign = TextAlign.Center,
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.primary,
                            ) {
                                Text(
                                    text = "Alaminnna",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                                )
                            }
                            Text(
                                text = "AI-powered Full Stack Developer, building modern web experiences from Dhaka, Bangladesh.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.9f),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            item(key = "bio") {
                StaggeredEntrance(index = 1, reduceAnimations = reduceAnimations) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("About", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Builds scalable AI-powered web apps, premium user experiences, automation systems, and developer tools. Open-source contributor, available for freelance projects and collaborations.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "skills") {
                StaggeredEntrance(index = 2, reduceAnimations = reduceAnimations) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = "Skills & Stack",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            skillGroups.forEach { group ->
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = group.category,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        group.items.forEach { skill ->
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            ) {
                                                Text(
                                                    text = skill,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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

            item(key = "links") {
                StaggeredEntrance(index = 3, reduceAnimations = reduceAnimations) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Links (long-press to copy)",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            tonalElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column {
                                links.forEachIndexed { idx, item ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .combinedClickable(
                                                onClick = { openLink(item.url, item.isEmail) },
                                                onLongClick = {
                                                    clipboard.setText(AnnotatedString(item.url.removePrefix("mailto:")))
                                                    onNotify("Copied ${item.title}")
                                                },
                                            )
                                            .padding(16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(item.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.title, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                text = item.subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Icon(
                                            Icons.AutoMirrored.Filled.OpenInNew,
                                            contentDescription = "Open ${item.title}",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    if (idx < links.lastIndex) {
                                        HorizontalDivider(
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "app_credits") {
                StaggeredEntrance(index = 4, reduceAnimations = reduceAnimations) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                NamaoBrandBadge(modifier = Modifier.size(40.dp))
                                Text(
                                    text = "Namao v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                            Text(
                                text = "Released under GPL-3.0. Inspired by Kite, Seal, and Mister Download Manager architecture. Built with Jetpack Compose, Material 3 Dynamic Color, Room, DataStore, OkHttp, and Coil.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                            TextButton(onClick = { showLicensesDialog = true }) {
                                Icon(Icons.Outlined.Gavel, contentDescription = null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Open-source licenses & credits")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            title = { Text("Credits & GPL-3.0 Notice") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Namao is free software licensed under the GNU General Public License v3.0 (GPL-3.0).",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "• Jetpack Compose, Material 3, Room, DataStore, Navigation, Browser (Apache 2.0)\n• OkHttp & Okio (Apache 2.0)\n• Coil Image Loading (Apache 2.0)\n• Plus Jakarta Sans & JetBrains Mono (SIL OFL 1.1)\n• Design inspiration: Kite (GPL-3.0), Seal (GPL-3.0), Mister Download Manager (GPL-3.0)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicensesDialog = false }) { Text("Close") }
            },
        )
    }
}
