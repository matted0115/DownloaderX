package dev.velox.downloader.data.prefs

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.velox.downloader.data.model.UserAgentPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.veloxDataStore: DataStore<Preferences> by preferencesDataStore(name = "velox_prefs")

@Immutable
data class VeloxSettings(
    val turboModeEnabled: Boolean = true,
    val defaultSegments: Int = 12,
    val maxConcurrentTasks: Int = 3,
    val globalSpeedLimitKbps: Long = 0L, // 0 = Unlimited
    val wifiOnly: Boolean = false,
    val autoRetry: Boolean = true,
    val workStealingEnabled: Boolean = true,
    val exportToPublicDownloads: Boolean = true,
    val bufferSizeKb: Int = 128,
    val desktopModeBrowser: Boolean = false,
    val defaultUserAgentPreset: UserAgentPreset = UserAgentPreset.CHROME_ANDROID_15
)

class VeloxPreferences(private val context: Context) {

    private object Keys {
        val TURBO_MODE = booleanPreferencesKey("turbo_mode_enabled")
        val DEFAULT_SEGMENTS = intPreferencesKey("default_segments")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent_tasks")
        val SPEED_LIMIT_KBPS = longPreferencesKey("global_speed_limit_kbps")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val AUTO_RETRY = booleanPreferencesKey("auto_retry")
        val WORK_STEALING = booleanPreferencesKey("work_stealing_enabled")
        val EXPORT_PUBLIC = booleanPreferencesKey("export_public_downloads")
        val BUFFER_SIZE_KB = intPreferencesKey("buffer_size_kb")
        val DESKTOP_BROWSER = booleanPreferencesKey("desktop_mode_browser")
        val USER_AGENT_PRESET = stringPreferencesKey("default_user_agent_preset")
    }

    val settingsFlow: Flow<VeloxSettings> = context.veloxDataStore.data.map { prefs ->
        val uaName = prefs[Keys.USER_AGENT_PRESET]
        val uaPreset = uaName?.let { name ->
            runCatching { UserAgentPreset.valueOf(name) }.getOrNull()
        } ?: UserAgentPreset.CHROME_ANDROID_15

        VeloxSettings(
            turboModeEnabled = prefs[Keys.TURBO_MODE] ?: true,
            defaultSegments = (prefs[Keys.DEFAULT_SEGMENTS] ?: 12).coerceIn(1, 24),
            maxConcurrentTasks = (prefs[Keys.MAX_CONCURRENT] ?: 3).coerceIn(1, 6),
            globalSpeedLimitKbps = (prefs[Keys.SPEED_LIMIT_KBPS] ?: 0L).coerceAtLeast(0L),
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            autoRetry = prefs[Keys.AUTO_RETRY] ?: true,
            workStealingEnabled = prefs[Keys.WORK_STEALING] ?: true,
            exportToPublicDownloads = prefs[Keys.EXPORT_PUBLIC] ?: true,
            bufferSizeKb = (prefs[Keys.BUFFER_SIZE_KB] ?: 128).coerceIn(32, 512),
            desktopModeBrowser = prefs[Keys.DESKTOP_BROWSER] ?: false,
            defaultUserAgentPreset = uaPreset
        )
    }

    suspend fun setTurboModeEnabled(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.TURBO_MODE] = enabled }
    }

    suspend fun setDefaultSegments(segments: Int) {
        context.veloxDataStore.edit { it[Keys.DEFAULT_SEGMENTS] = segments.coerceIn(1, 24) }
    }

    suspend fun setMaxConcurrentTasks(maxTasks: Int) {
        context.veloxDataStore.edit { it[Keys.MAX_CONCURRENT] = maxTasks.coerceIn(1, 6) }
    }

    suspend fun setGlobalSpeedLimitKbps(limitKbps: Long) {
        context.veloxDataStore.edit { it[Keys.SPEED_LIMIT_KBPS] = limitKbps.coerceAtLeast(0L) }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setAutoRetry(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.AUTO_RETRY] = enabled }
    }

    suspend fun setWorkStealingEnabled(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.WORK_STEALING] = enabled }
    }

    suspend fun setExportToPublicDownloads(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.EXPORT_PUBLIC] = enabled }
    }

    suspend fun setBufferSizeKb(sizeKb: Int) {
        context.veloxDataStore.edit { it[Keys.BUFFER_SIZE_KB] = sizeKb.coerceIn(32, 512) }
    }

    suspend fun setDesktopModeBrowser(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.DESKTOP_BROWSER] = enabled }
    }

    suspend fun setDefaultUserAgentPreset(preset: UserAgentPreset) {
        context.veloxDataStore.edit { it[Keys.USER_AGENT_PRESET] = preset.name }
    }
}
