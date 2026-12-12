package com.example.service

import android.content.Context
import android.net.Uri
import com.example.data.prefs.TelegramConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException

sealed class TelegramResult {
    data class Success(val messageId: String) : TelegramResult()
    data class Error(val message: String) : TelegramResult()
}

class TelegramUploadService(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
) {

    suspend fun verifyBot(config: TelegramConfig): Result<String> = withContext(Dispatchers.IO) {
        if (config.botToken.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Bot token is required"))
        }
        if (config.chatId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("User ID or Channel ID is required"))
        }
        runCatching {
            val meUrl = "${config.effectiveBaseUrl}/bot${config.botToken}/getMe"
            val meReq = Request.Builder().url(meUrl).get().build()
            val username = okHttpClient.newCall(meReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Invalid Bot Token (HTTP ${resp.code})")
                }
                val json = JSONObject(body)
                if (!json.optBoolean("ok", false)) {
                    throw IOException(json.optString("description", "Invalid bot token"))
                }
                json.optJSONObject("result")?.optString("username").orEmpty()
            }

            // Also verify the User ID / Channel ID is reachable by this bot
            val encodedChatId = java.net.URLEncoder.encode(config.chatId.trim(), "UTF-8")
            val chatUrl = "${config.effectiveBaseUrl}/bot${config.botToken}/getChat?chat_id=$encodedChatId"
            val chatReq = Request.Builder().url(chatUrl).get().build()
            okHttpClient.newCall(chatReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(body) }.getOrNull()
                if (!resp.isSuccessful || json?.optBoolean("ok", false) != true) {
                    val desc = json?.optString("description")?.takeIf { it.isNotBlank() }
                        ?: "HTTP ${resp.code}"
                    throw IOException("Bot token OK (@$username), but User/Channel ID failed: $desc")
                }
            }
            "@$username"
        }
    }

    suspend fun uploadUri(
        config: TelegramConfig,
        uriString: String,
        fileName: String,
        mimeType: String,
        title: String,
        sourceUrl: String,
        includeCaption: Boolean,
        onProgress: suspend (bytesSent: Long, totalBytes: Long) -> Unit,
    ): TelegramResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext TelegramResult.Error("Telegram bot token or chat ID is not configured.")
        }

        val uri = Uri.parse(uriString)
        val totalBytes = querySize(uri)
        if (totalBytes > config.maxUploadBytes) {
            val maxMb = config.maxUploadBytes / (1024 * 1024)
            return@withContext TelegramResult.Error(
                "File exceeds the $maxMb MB Telegram Bot API limit. Configure a self-hosted Bot API server in Settings -> Telegram for up to 2 GB.",
            )
        }

        val endpoint = when {
            mimeType.startsWith("video/") -> "sendVideo"
            mimeType.startsWith("audio/") -> "sendAudio"
            else -> "sendDocument"
        }
        val partField = when (endpoint) {
            "sendVideo" -> "video"
            "sendAudio" -> "audio"
            else -> "document"
        }

        val progressBody = object : RequestBody() {
            override fun contentType(): MediaType? = mimeType.toMediaTypeOrNull()

            override fun contentLength(): Long = totalBytes

            override fun writeTo(sink: BufferedSink) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(32 * 1024)
                    var sent = 0L
                    var lastEmit = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        sink.write(buf, 0, read)
                        sent += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 150L) {
                            lastEmit = now
                            kotlinx.coroutines.runBlocking {
                                onProgress(sent, totalBytes)
                            }
                        }
                    }
                    kotlinx.coroutines.runBlocking {
                        onProgress(sent, totalBytes.coerceAtLeast(sent))
                    }
                } ?: throw IOException("Could not read saved file for Telegram upload")
            }
        }

        val multipartBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("chat_id", config.chatId)
            .addFormDataPart(partField, fileName, progressBody)

        if (endpoint == "sendVideo") {
            multipartBuilder.addFormDataPart("supports_streaming", "true")
        }
        if (includeCaption) {
            val caption = buildString {
                append(title)
                if (sourceUrl.isNotBlank()) {
                    append("\n")
                    append(sourceUrl)
                }
            }.take(1024)
            multipartBuilder.addFormDataPart("caption", caption)
        }

        val request = Request.Builder()
            .url("${config.effectiveBaseUrl}/bot${config.botToken}/$endpoint")
            .post(multipartBuilder.build())
            .build()

        return@withContext try {
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(body) }.getOrNull()
                if (!resp.isSuccessful || json?.optBoolean("ok") != true) {
                    val desc = json?.optString("description")?.ifBlank { null }
                        ?: "Telegram upload failed (HTTP ${resp.code})"
                    TelegramResult.Error(desc)
                } else {
                    val msgId = json.optJSONObject("result")?.optLong("message_id")?.toString().orEmpty()
                    TelegramResult.Success(msgId)
                }
            }
        } catch (t: Throwable) {
            TelegramResult.Error(t.message ?: "Telegram upload failed")
        }
    }

    private fun querySize(uri: Uri): Long {
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
    }
}
