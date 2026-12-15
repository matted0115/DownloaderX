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
import dev.velox.downloader.data.model.BrowserBookmark
import dev.velox.downloader.data.model.UserAgentPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.veloxDataStore: DataStore<Preferences> by preferencesDataStore(name = "velox_prefs")

private val defaultBookmarks = listOf(
    BrowserBookmark("DuckDuckGo", "https://duckduckgo.com"),
    BrowserBookmark("GitHub", "https://github.com"),
    BrowserBookmark("Archive.org", "https://archive.org"),
    BrowserBookmark("APKMirror", "https://www.apkmirror.com")
)

@Immutable
data class VeloxSettings(
    val turboModeEnabled: Boolean = true,
    val defaultSegments: Int = 16,
    val maxConcurrentTasks: Int = 3,
    val globalSpeedLimitKbps: Long = 0L,
    val wifiOnly: Boolean = false,
    val pauseOnLowBattery: Boolean = true,
    val autoRetry: Boolean = true,
    val workStealingEnabled: Boolean = true,
    val exportToPublicDownloads: Boolean = true,
    val bufferSizeKb: Int = 256,
    val desktopModeBrowser: Boolean = false,
    val adBlockEnabled: Boolean = true,
    val ephemeralBrowserMode: Boolean = true,
    val clipboardAutoDetect: Boolean = true,
    val defaultUserAgentPreset: UserAgentPreset = UserAgentPreset.CHROME_ANDROID_15,
    val bookmarks: List<BrowserBookmark> = defaultBookmarks,
    val autoSiteResolver: Boolean = true,
    val mirrorRacingEnabled: Boolean = true,
    val dohEnabled: Boolean = false,
    val modelsSeeded: Boolean = false
)

class VeloxPreferences(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val TURBO_MODE = booleanPreferencesKey("turbo_mode_enabled")
        val DEFAULT_SEGMENTS = intPreferencesKey("default_segments")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent_tasks")
        val SPEED_LIMIT_KBPS = longPreferencesKey("global_speed_limit_kbps")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val PAUSE_LOW_BATTERY = booleanPreferencesKey("pause_on_low_battery")
        val AUTO_RETRY = booleanPreferencesKey("auto_retry")
        val WORK_STEALING = booleanPreferencesKey("work_stealing_enabled")
        val EXPORT_PUBLIC = booleanPreferencesKey("export_public_downloads")
        val BUFFER_SIZE_KB = intPreferencesKey("buffer_size_kb")
        val DESKTOP_BROWSER = booleanPreferencesKey("desktop_mode_browser")
        val AD_BLOCK = booleanPreferencesKey("ad_block_enabled")
        val EPHEMERAL_BROWSER = booleanPreferencesKey("ephemeral_browser_mode")
        val CLIPBOARD_DETECT = booleanPreferencesKey("clipboard_auto_detect")
        val USER_AGENT_PRESET = stringPreferencesKey("default_user_agent_preset")
        val BOOKMARKS_JSON = stringPreferencesKey("browser_bookmarks_json")
        val AUTO_SITE_RESOLVER = booleanPreferencesKey("auto_site_resolver")
        val MIRROR_RACING = booleanPreferencesKey("mirror_racing_enabled")
        val DOH_ENABLED = booleanPreferencesKey("doh_dns_enabled")
        val MODELS_SEEDED = booleanPreferencesKey("models_seeded_v7")
    }

    val settingsFlow: Flow<VeloxSettings> = context.veloxDataStore.data.map { prefs ->
        val uaPreset = prefs[Keys.USER_AGENT_PRESET]
            ?.let { name -> runCatching { UserAgentPreset.valueOf(name) }.getOrNull() }
            ?: UserAgentPreset.CHROME_ANDROID_15

        val bookmarks = prefs[Keys.BOOKMARKS_JSON]
            ?.let { raw -> runCatching { json.decodeFromString<List<BrowserBookmark>>(raw) }.getOrNull() }
            ?: defaultBookmarks

        VeloxSettings(
            turboModeEnabled = prefs[Keys.TURBO_MODE] ?: true,
            defaultSegments = (prefs[Keys.DEFAULT_SEGMENTS] ?: 16).coerceIn(1, 32),
            maxConcurrentTasks = (prefs[Keys.MAX_CONCURRENT] ?: 3).coerceIn(1, 8),
            globalSpeedLimitKbps = (prefs[Keys.SPEED_LIMIT_KBPS] ?: 0L).coerceAtLeast(0L),
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            pauseOnLowBattery = prefs[Keys.PAUSE_LOW_BATTERY] ?: true,
            autoRetry = prefs[Keys.AUTO_RETRY] ?: true,
            workStealingEnabled = prefs[Keys.WORK_STEALING] ?: true,
            exportToPublicDownloads = prefs[Keys.EXPORT_PUBLIC] ?: true,
            bufferSizeKb = (prefs[Keys.BUFFER_SIZE_KB] ?: 256).coerceIn(64, 1024),
            desktopModeBrowser = prefs[Keys.DESKTOP_BROWSER] ?: false,
            adBlockEnabled = prefs[Keys.AD_BLOCK] ?: true,
            ephemeralBrowserMode = prefs[Keys.EPHEMERAL_BROWSER] ?: true,
            clipboardAutoDetect = prefs[Keys.CLIPBOARD_DETECT] ?: true,
            defaultUserAgentPreset = uaPreset,
            bookmarks = bookmarks,
            autoSiteResolver = prefs[Keys.AUTO_SITE_RESOLVER] ?: true,
            mirrorRacingEnabled = prefs[Keys.MIRROR_RACING] ?: true,
            dohEnabled = prefs[Keys.DOH_ENABLED] ?: false,
            modelsSeeded = prefs[Keys.MODELS_SEEDED] ?: false
        )
    }

    suspend fun setTurboModeEnabled(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.TURBO_MODE] = enabled }
    }

    suspend fun setDefaultSegments(segments: Int) {
        context.veloxDataStore.edit { it[Keys.DEFAULT_SEGMENTS] = segments.coerceIn(1, 32) }
    }

    suspend fun setMaxConcurrentTasks(maxTasks: Int) {
        context.veloxDataStore.edit { it[Keys.MAX_CONCURRENT] = maxTasks.coerceIn(1, 8) }
    }

    suspend fun setGlobalSpeedLimitKbps(limitKbps: Long) {
        context.veloxDataStore.edit { it[Keys.SPEED_LIMIT_KBPS] = limitKbps.coerceAtLeast(0L) }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setPauseOnLowBattery(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.PAUSE_LOW_BATTERY] = enabled }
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
        context.veloxDataStore.edit { it[Keys.BUFFER_SIZE_KB] = sizeKb.coerceIn(64, 1024) }
    }

    suspend fun setDesktopModeBrowser(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.DESKTOP_BROWSER] = enabled }
    }

    suspend fun setAdBlockEnabled(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.AD_BLOCK] = enabled }
    }

    suspend fun setEphemeralBrowserMode(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.EPHEMERAL_BROWSER] = enabled }
    }

    suspend fun setClipboardAutoDetect(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.CLIPBOARD_DETECT] = enabled }
    }

    suspend fun setDefaultUserAgentPreset(preset: UserAgentPreset) {
        context.veloxDataStore.edit { it[Keys.USER_AGENT_PRESET] = preset.name }
    }

    suspend fun setAutoSiteResolver(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.AUTO_SITE_RESOLVER] = enabled }
    }

    suspend fun setMirrorRacingEnabled(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.MIRROR_RACING] = enabled }
    }

    suspend fun setDohEnabled(enabled: Boolean) {
        context.veloxDataStore.edit { it[Keys.DOH_ENABLED] = enabled }
    }

    suspend fun markModelsSeeded() {
        context.veloxDataStore.edit { it[Keys.MODELS_SEEDED] = true }
    }

    suspend fun toggleBookmark(title: String, url: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return
        context.veloxDataStore.edit { prefs ->
            val current = prefs[Keys.BOOKMARKS_JSON]
                ?.let { runCatching { json.decodeFromString<List<BrowserBookmark>>(it) }.getOrNull() }
                ?: defaultBookmarks
            val exists = current.any { it.url.equals(cleanUrl, ignoreCase = true) }
            val updated = if (exists) {
                current.filterNot { it.url.equals(cleanUrl, ignoreCase = true) }
            } else {
                val safeTitle = title.trim().ifBlank {
                    cleanUrl.substringAfter("://").substringBefore('/')
                }.take(32)
                (listOf(BrowserBookmark(safeTitle, cleanUrl)) + current).take(16)
            }
            prefs[Keys.BOOKMARKS_JSON] = json.encodeToString(updated)
        }
    }
}
