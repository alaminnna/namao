package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.prefs.NamaoSettings
import com.example.data.prefs.TelegramConfig

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TelegramScreen(
    config: TelegramConfig,
    settings: NamaoSettings,
    testStatus: String?,
    onBack: () -> Unit,
    onSaveAndVerify: (botToken: String, chatId: String, customServerUrl: String) -> Unit,
    onDisconnect: () -> Unit,
    onSetAutoSend: (Boolean) -> Unit,
    onSetDeleteAfterUpload: (Boolean) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetIncludeCaption: (Boolean) -> Unit,
) {
    var botToken by remember(config.botToken) { mutableStateOf(config.botToken) }
    var chatId by remember(config.chatId) { mutableStateOf(config.chatId) }
    var customServerUrl by remember(config.customApiBaseUrl) { mutableStateOf(config.customApiBaseUrl) }
    var revealToken by remember { mutableStateOf(false) }
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Telegram Cloud") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("telegram_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = 12.dp,
                    bottom = navBarBottom + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxSize(),
            ) {
                item(key = "intro") {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                Icons.Outlined.CloudUpload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "Back up downloads to Telegram",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Text(
                                    text = "Create a bot with @BotFather, send /start to it (or add it as admin to your channel), then enter your Bot Token and User ID / Channel ID.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.9f),
                                )
                            }
                        }
                    }
                }

                item(key = "credentials") {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Bot API Credentials", style = MaterialTheme.typography.titleMedium)
                                if (config.isConfigured) {
                                    Text(
                                        text = config.botUsername.ifBlank { "Connected" },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = botToken,
                                onValueChange = { botToken = it },
                                label = { Text("Bot Token") },
                                placeholder = { Text("123456:ABC-DEF...") },
                                singleLine = true,
                                visualTransformation = if (revealToken) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                trailingIcon = {
                                    IconButton(onClick = { revealToken = !revealToken }) {
                                        Icon(Icons.Outlined.Info, contentDescription = "Toggle token visibility")
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("telegram_token_input"),
                            )

                            OutlinedTextField(
                                value = chatId,
                                onValueChange = { chatId = it },
                                label = { Text("User ID or Channel ID") },
                                placeholder = { Text("e.g. 123456789, @channel, or -1001234567890") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("telegram_chat_id_input"),
                            )

                            if (!testStatus.isNullOrBlank()) {
                                Text(
                                    text = testStatus,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (testStatus.startsWith("Connected")) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = { onSaveAndVerify(botToken, chatId, customServerUrl) },
                                    enabled = botToken.isNotBlank() && chatId.isNotBlank(),
                                    shape = RoundedCornerShape(18.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("telegram_verify_button"),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Verify & Save")
                                }
                                if (config.isConfigured) {
                                    OutlinedButton(
                                        onClick = onDisconnect,
                                        shape = RoundedCornerShape(18.dp),
                                    ) {
                                        Text("Disconnect")
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "options") {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            TelegramToggleRow(
                                title = "Auto-send after download",
                                subtitle = "Automatically upload finished items to Telegram",
                                checked = settings.telegramAutoSend,
                                onCheckedChange = onSetAutoSend,
                            )
                            TelegramToggleRow(
                                title = "Upload over Wi-Fi only",
                                subtitle = "Avoid large cellular data uploads",
                                checked = settings.telegramWifiOnly,
                                onCheckedChange = onSetWifiOnly,
                            )
                            TelegramToggleRow(
                                title = "Include title & source URL caption",
                                subtitle = "Attach original metadata to uploaded messages",
                                checked = settings.telegramIncludeCaption,
                                onCheckedChange = onSetIncludeCaption,
                            )
                            TelegramToggleRow(
                                title = "Delete local copy after upload",
                                subtitle = "Keep your phone storage free once Telegram confirms receipt",
                                checked = settings.telegramDeleteAfterUpload,
                                onCheckedChange = onSetDeleteAfterUpload,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelegramToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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
