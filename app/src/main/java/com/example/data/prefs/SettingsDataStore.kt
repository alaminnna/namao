package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.DownloadEngineMode
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.namaoPrefs: DataStore<Preferences> by preferencesDataStore(name = "namao_settings")

data class NamaoSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val amoledBlack: Boolean = false,
    val reduceAnimations: Boolean = false,
    val downloadFolderName: String = "Namao",
    val connectionsPerDownload: Int = 8,
    val maxConcurrentDownloads: Int = 3,
    val speedLimitKbps: Int = 0,
    val wifiOnly: Boolean = false,
    val autoRetry: Boolean = true,
    val resumeOnBoot: Boolean = true,
    val clipboardAutoDetect: Boolean = true,
    val autoFetchOnDetect: Boolean = true,
    val lastHandledClipboardHash: String = "",
    val downloadEngine: DownloadEngineMode = DownloadEngineMode.MDM_AUTO,
    val telegramAutoSend: Boolean = false,
    val telegramDeleteAfterUpload: Boolean = false,
    val telegramWifiOnly: Boolean = true,
    val telegramIncludeCaption: Boolean = true,
    val onboardingCompleted: Boolean = false,
)

class SettingsDataStore(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val AMOLED_BLACK = booleanPreferencesKey("amoled_black")
        val REDUCE_ANIMATIONS = booleanPreferencesKey("reduce_animations")
        val DOWNLOAD_FOLDER = stringPreferencesKey("download_folder")
        val CONNECTIONS = intPreferencesKey("connections")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent")
        val SPEED_LIMIT_KBPS = intPreferencesKey("speed_limit_kbps")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val AUTO_RETRY = booleanPreferencesKey("auto_retry")
        val RESUME_ON_BOOT = booleanPreferencesKey("resume_on_boot")
        val CLIPBOARD_AUTO = booleanPreferencesKey("clipboard_auto")
        val AUTO_FETCH = booleanPreferencesKey("auto_fetch")
        val LAST_CLIPBOARD_HASH = stringPreferencesKey("last_clipboard_hash")
        val DOWNLOAD_ENGINE = stringPreferencesKey("download_engine")
        val TG_AUTO_SEND = booleanPreferencesKey("tg_auto_send")
        val TG_DELETE_AFTER = booleanPreferencesKey("tg_delete_after")
        val TG_WIFI_ONLY = booleanPreferencesKey("tg_wifi_only")
        val TG_CAPTION = booleanPreferencesKey("tg_caption")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
    }

    val settings: Flow<NamaoSettings> = context.namaoPrefs.data.map { prefs ->
        NamaoSettings(
            themeMode = ThemeMode.fromKey(prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.key),
            amoledBlack = prefs[Keys.AMOLED_BLACK] ?: false,
            reduceAnimations = prefs[Keys.REDUCE_ANIMATIONS] ?: false,
            downloadFolderName = (prefs[Keys.DOWNLOAD_FOLDER] ?: "Namao").ifBlank { "Namao" },
            connectionsPerDownload = (prefs[Keys.CONNECTIONS] ?: 8).coerceIn(1, 16),
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT] ?: 3).coerceIn(1, 5),
            speedLimitKbps = (prefs[Keys.SPEED_LIMIT_KBPS] ?: 0).coerceAtLeast(0),
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            autoRetry = prefs[Keys.AUTO_RETRY] ?: true,
            resumeOnBoot = prefs[Keys.RESUME_ON_BOOT] ?: true,
            clipboardAutoDetect = prefs[Keys.CLIPBOARD_AUTO] ?: true,
            autoFetchOnDetect = prefs[Keys.AUTO_FETCH] ?: true,
            lastHandledClipboardHash = prefs[Keys.LAST_CLIPBOARD_HASH] ?: "",
            downloadEngine = DownloadEngineMode.fromKey(prefs[Keys.DOWNLOAD_ENGINE] ?: DownloadEngineMode.MDM_AUTO.key),
            telegramAutoSend = prefs[Keys.TG_AUTO_SEND] ?: false,
            telegramDeleteAfterUpload = prefs[Keys.TG_DELETE_AFTER] ?: false,
            telegramWifiOnly = prefs[Keys.TG_WIFI_ONLY] ?: true,
            telegramIncludeCaption = prefs[Keys.TG_CAPTION] ?: true,
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
        )
    }

    suspend fun update(transform: suspend (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.namaoPrefs.edit(transform)
    }

    suspend fun setThemeMode(mode: ThemeMode) = update { it[Keys.THEME_MODE] = mode.key }
    suspend fun setAmoledBlack(enabled: Boolean) = update { it[Keys.AMOLED_BLACK] = enabled }
    suspend fun setReduceAnimations(enabled: Boolean) = update { it[Keys.REDUCE_ANIMATIONS] = enabled }
    suspend fun setDownloadFolder(name: String) = update { it[Keys.DOWNLOAD_FOLDER] = name.trim().ifBlank { "Namao" } }
    suspend fun setConnections(count: Int) = update { it[Keys.CONNECTIONS] = count.coerceIn(1, 16) }
    suspend fun setMaxConcurrent(count: Int) = update { it[Keys.MAX_CONCURRENT] = count.coerceIn(1, 5) }
    suspend fun setSpeedLimitKbps(kbps: Int) = update { it[Keys.SPEED_LIMIT_KBPS] = kbps.coerceAtLeast(0) }
    suspend fun setWifiOnly(enabled: Boolean) = update { it[Keys.WIFI_ONLY] = enabled }
    suspend fun setAutoRetry(enabled: Boolean) = update { it[Keys.AUTO_RETRY] = enabled }
    suspend fun setResumeOnBoot(enabled: Boolean) = update { it[Keys.RESUME_ON_BOOT] = enabled }
    suspend fun setClipboardAutoDetect(enabled: Boolean) = update { it[Keys.CLIPBOARD_AUTO] = enabled }
    suspend fun setAutoFetchOnDetect(enabled: Boolean) = update { it[Keys.AUTO_FETCH] = enabled }
    suspend fun setLastHandledClipboardHash(hash: String) = update { it[Keys.LAST_CLIPBOARD_HASH] = hash }
    suspend fun setDownloadEngine(mode: DownloadEngineMode) = update { it[Keys.DOWNLOAD_ENGINE] = mode.key }
    suspend fun setTelegramAutoSend(enabled: Boolean) = update { it[Keys.TG_AUTO_SEND] = enabled }
    suspend fun setTelegramDeleteAfterUpload(enabled: Boolean) = update { it[Keys.TG_DELETE_AFTER] = enabled }
    suspend fun setTelegramWifiOnly(enabled: Boolean) = update { it[Keys.TG_WIFI_ONLY] = enabled }
    suspend fun setTelegramIncludeCaption(enabled: Boolean) = update { it[Keys.TG_CAPTION] = enabled }
    suspend fun setOnboardingCompleted(done: Boolean) = update { it[Keys.ONBOARDING_DONE] = done }
}
