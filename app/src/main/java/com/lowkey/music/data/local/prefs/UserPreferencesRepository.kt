package com.lowkey.music.data.local.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lowkey.music.domain.model.AppTheme
import com.lowkey.music.domain.model.AudioQualityTier
import com.lowkey.music.domain.model.DolbyAtmosMode
import com.lowkey.music.domain.model.EqState
import com.lowkey.music.domain.model.EqualizerPreset
import com.lowkey.music.domain.model.YtMusicAccount
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.lowKeyDataStore: DataStore<Preferences> by preferencesDataStore(name = "lowkey_prefs")

data class AudioSettings(
    val wifiQuality: AudioQualityTier = AudioQualityTier.MAXIMUM,
    val mobileQuality: AudioQualityTier = AudioQualityTier.HIGH,
    val skipSilence: Boolean = false,
    val audioNormalization: Boolean = true,
    val audioEnhancement: Boolean = true,
    val infiniteRadioEnabled: Boolean = true,
    val glassBlurIntensity: Float = 1.0f,
    val pureAmoledMode: Boolean = false,
    val isDarkModeEnabled: Boolean = false,
    val isLiquidGlassEnabled: Boolean = true,
    val activeTheme: AppTheme = AppTheme.LIQUID_GLASS,
    val downloadQuality: AudioQualityTier = AudioQualityTier.MAXIMUM,
    val downloadWifiOnly: Boolean = false,
    val fastParallelDownloads: Boolean = true,
    val embedMetadataOnDownload: Boolean = true
)

data class LocalProfilePhoto(
    val path: String? = null,
    val updatedAtMs: Long = 0L
)

@Singleton
class UserPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val WIFI_QUALITY = stringPreferencesKey("wifi_quality")
        val MOBILE_QUALITY = stringPreferencesKey("mobile_quality")
        val SKIP_SILENCE = booleanPreferencesKey("skip_silence")
        val AUDIO_NORMALIZATION = booleanPreferencesKey("audio_normalization")
        val AUDIO_ENHANCEMENT = booleanPreferencesKey("audio_enhancement")
        val INFINITE_RADIO = booleanPreferencesKey("infinite_radio")
        val GLASS_BLUR = floatPreferencesKey("glass_blur")
        val PURE_AMOLED = booleanPreferencesKey("pure_amoled_mode")
        val IS_DARK_MODE_ENABLED = booleanPreferencesKey("is_dark_mode_enabled")
        val IS_LIQUID_GLASS_ENABLED = booleanPreferencesKey("is_liquid_glass_enabled")
        val ACTIVE_THEME = stringPreferencesKey("active_theme")

        val LOCAL_AVATAR_PATH = stringPreferencesKey("local_avatar_path")
        val LOCAL_AVATAR_UPDATED_AT = longPreferencesKey("local_avatar_updated_at")

        val DISMISSED_UPDATE_VERSION = stringPreferencesKey("dismissed_update_version")
        val NOTIFIED_UPDATE_TAG = stringPreferencesKey("notified_update_tag")
        val NOTIFIED_UPDATE_AT = longPreferencesKey("notified_update_at")
        val LAST_SEEN_VERSION_CODE = intPreferencesKey("last_seen_version_code")

        val DOWNLOAD_QUALITY = stringPreferencesKey("download_quality")
        val DOWNLOAD_WIFI_ONLY = booleanPreferencesKey("download_wifi_only")
        val FAST_PARALLEL_DOWNLOADS = booleanPreferencesKey("fast_parallel_downloads")
        val EMBED_METADATA_ON_DOWNLOAD = booleanPreferencesKey("embed_metadata_on_download")

        val EQ_ENABLED = booleanPreferencesKey("eq_enabled")
        val EQ_PRESET = stringPreferencesKey("eq_preset")
        val EQ_BANDS_CSV = stringPreferencesKey("eq_bands_csv")
        val BASS_BOOST_ENABLED = booleanPreferencesKey("bass_boost_enabled")
        val BASS_BOOST = floatPreferencesKey("bass_boost")
        val VIRTUALIZER = booleanPreferencesKey("virtualizer")
        val ATMOS_MODE = stringPreferencesKey("atmos_mode")

        val YT_COOKIE = stringPreferencesKey("yt_cookie")
        val YT_NAME = stringPreferencesKey("yt_name")
        val YT_EMAIL = stringPreferencesKey("yt_email")
        val YT_HANDLE = stringPreferencesKey("yt_handle")
        val YT_AVATAR = stringPreferencesKey("yt_avatar")

        val JAM_DISPLAY_NAME = stringPreferencesKey("jam_display_name")
        val AI_GEMINI_KEY = stringPreferencesKey("ai_gemini_key")
    }

    val audioSettings: Flow<AudioSettings> = context.lowKeyDataStore.data.map { prefs ->
        val rawDark = prefs[Keys.IS_DARK_MODE_ENABLED] ?: (prefs[Keys.PURE_AMOLED] ?: false)
        val rawGlass = if (rawDark) false else (prefs[Keys.IS_LIQUID_GLASS_ENABLED] ?: true)
        val resolvedTheme = prefs[Keys.ACTIVE_THEME]?.let { runCatching { AppTheme.valueOf(it) }.getOrNull() }
            ?: if (rawDark) AppTheme.DEFAULT else AppTheme.LIQUID_GLASS

        AudioSettings(
            wifiQuality = prefs[Keys.WIFI_QUALITY]?.let { runCatching { AudioQualityTier.valueOf(it) }.getOrNull() }
                ?: AudioQualityTier.MAXIMUM,
            mobileQuality = prefs[Keys.MOBILE_QUALITY]?.let { runCatching { AudioQualityTier.valueOf(it) }.getOrNull() }
                ?: AudioQualityTier.HIGH,
            skipSilence = prefs[Keys.SKIP_SILENCE] ?: false,
            audioNormalization = prefs[Keys.AUDIO_NORMALIZATION] ?: true,
            audioEnhancement = prefs[Keys.AUDIO_ENHANCEMENT] ?: true,
            infiniteRadioEnabled = prefs[Keys.INFINITE_RADIO] ?: true,
            glassBlurIntensity = prefs[Keys.GLASS_BLUR] ?: 1.0f,
            pureAmoledMode = rawDark,
            isDarkModeEnabled = rawDark,
            isLiquidGlassEnabled = rawGlass,
            activeTheme = resolvedTheme,
            downloadQuality = prefs[Keys.DOWNLOAD_QUALITY]?.let { runCatching { AudioQualityTier.valueOf(it) }.getOrNull() }
                ?: AudioQualityTier.MAXIMUM,
            downloadWifiOnly = prefs[Keys.DOWNLOAD_WIFI_ONLY] ?: false,
            fastParallelDownloads = prefs[Keys.FAST_PARALLEL_DOWNLOADS] ?: true,
            embedMetadataOnDownload = prefs[Keys.EMBED_METADATA_ON_DOWNLOAD] ?: true
        )
    }

    val localProfilePhoto: Flow<LocalProfilePhoto> = context.lowKeyDataStore.data.map { prefs ->
        LocalProfilePhoto(
            path = prefs[Keys.LOCAL_AVATAR_PATH]?.takeIf { it.isNotBlank() },
            updatedAtMs = prefs[Keys.LOCAL_AVATAR_UPDATED_AT] ?: 0L
        )
    }

    val dismissedUpdateVersion: Flow<String?> = context.lowKeyDataStore.data.map { prefs ->
        prefs[Keys.DISMISSED_UPDATE_VERSION]?.takeIf { it.isNotBlank() }
    }

    val notifiedUpdateTag: Flow<String?> = context.lowKeyDataStore.data.map { prefs ->
        prefs[Keys.NOTIFIED_UPDATE_TAG]?.takeIf { it.isNotBlank() }
    }

    val notifiedUpdateAtMs: Flow<Long> = context.lowKeyDataStore.data.map { prefs ->
        prefs[Keys.NOTIFIED_UPDATE_AT] ?: 0L
    }

    val lastSeenVersionCode: Flow<Int> = context.lowKeyDataStore.data.map { prefs ->
        prefs[Keys.LAST_SEEN_VERSION_CODE] ?: 0
    }

    val eqState: Flow<EqState> = context.lowKeyDataStore.data.map { prefs ->
        val preset = prefs[Keys.EQ_PRESET]?.let { runCatching { EqualizerPreset.valueOf(it) }.getOrNull() }
            ?: EqualizerPreset.FLAT
        val bands = prefs[Keys.EQ_BANDS_CSV]
            ?.split(",")
            ?.mapNotNull { it.toFloatOrNull() }
            ?.takeIf { it.size == 10 }
            ?: preset.bandsDb
        val atmosMode = prefs[Keys.ATMOS_MODE]?.let { runCatching { DolbyAtmosMode.valueOf(it) }.getOrNull() }
            ?: DolbyAtmosMode.MUSIC

        EqState(
            equalizerEnabled = prefs[Keys.EQ_ENABLED] ?: false,
            preset = preset,
            bandsDb = bands,
            bassBoostEnabled = prefs[Keys.BASS_BOOST_ENABLED] ?: false,
            bassBoostStrength = prefs[Keys.BASS_BOOST] ?: 0.35f,
            dolbyAtmosEnabled = prefs[Keys.VIRTUALIZER] ?: false,
            atmosMode = atmosMode
        )
    }

    val ytMusicAccount: Flow<YtMusicAccount> = context.lowKeyDataStore.data.map { prefs ->
        val cookie = prefs[Keys.YT_COOKIE]
        val hasAuthCookie = !cookie.isNullOrBlank() && (
            cookie.contains("SAPISID=") ||
                cookie.contains("__Secure-3PAPISID=") ||
                cookie.contains("SID=")
            )
        YtMusicAccount(
            isConnected = hasAuthCookie,
            displayName = prefs[Keys.YT_NAME],
            email = prefs[Keys.YT_EMAIL],
            handle = prefs[Keys.YT_HANDLE],
            avatarUrl = prefs[Keys.YT_AVATAR],
            cookieHeader = cookie
        )
    }

    suspend fun setWifiQuality(tier: AudioQualityTier) {
        context.lowKeyDataStore.edit { it[Keys.WIFI_QUALITY] = tier.name }
    }

    suspend fun setMobileQuality(tier: AudioQualityTier) {
        context.lowKeyDataStore.edit { it[Keys.MOBILE_QUALITY] = tier.name }
    }

    suspend fun setSkipSilence(enabled: Boolean) {
        context.lowKeyDataStore.edit { it[Keys.SKIP_SILENCE] = enabled }
    }

    suspend fun setAudioNormalization(enabled: Boolean) {
        context.lowKeyDataStore.edit { it[Keys.AUDIO_NORMALIZATION] = enabled }
    }

    suspend fun setAudioEnhancement(enabled: Boolean) {
        context.lowKeyDataStore.edit { it[Keys.AUDIO_ENHANCEMENT] = enabled }
    }

    suspend fun setInfiniteRadio(enabled: Boolean) {
        context.lowKeyDataStore.edit { it[Keys.INFINITE_RADIO] = enabled }
    }

    suspend fun setGlassBlurIntensity(intensity: Float) {
        context.lowKeyDataStore.edit { it[Keys.GLASS_BLUR] = intensity.coerceIn(0f, 1.5f) }
    }

    suspend fun setPureAmoledMode(enabled: Boolean) {
        setDarkModeEnabled(enabled)
    }

    suspend fun setDarkModeEnabled(enabled: Boolean) {
        context.lowKeyDataStore.edit { prefs ->
            prefs[Keys.IS_DARK_MODE_ENABLED] = enabled
            prefs[Keys.IS_LIQUID_GLASS_ENABLED] = !enabled
            prefs[Keys.PURE_AMOLED] = enabled
            val currentTheme = prefs[Keys.ACTIVE_THEME]?.let { runCatching { AppTheme.valueOf(it) }.getOrNull() }
            if (enabled && (currentTheme == null || currentTheme == AppTheme.LIQUID_GLASS)) {
                prefs[Keys.ACTIVE_THEME] = AppTheme.DEFAULT.name
            } else if (!enabled && (currentTheme == null || currentTheme == AppTheme.DEFAULT)) {
                prefs[Keys.ACTIVE_THEME] = AppTheme.LIQUID_GLASS.name
            }
        }
    }

    suspend fun setLiquidGlassEnabled(enabled: Boolean) {
        context.lowKeyDataStore.edit { prefs ->
            prefs[Keys.IS_LIQUID_GLASS_ENABLED] = enabled
            prefs[Keys.IS_DARK_MODE_ENABLED] = !enabled
            prefs[Keys.PURE_AMOLED] = !enabled
            val currentTheme = prefs[Keys.ACTIVE_THEME]?.let { runCatching { AppTheme.valueOf(it) }.getOrNull() }
            if (enabled && (currentTheme == null || currentTheme == AppTheme.DEFAULT)) {
                prefs[Keys.ACTIVE_THEME] = AppTheme.LIQUID_GLASS.name
            } else if (!enabled && (currentTheme == null || currentTheme == AppTheme.LIQUID_GLASS)) {
                prefs[Keys.ACTIVE_THEME] = AppTheme.DEFAULT.name
            }
        }
    }

    suspend fun setActiveTheme(theme: AppTheme) {
        context.lowKeyDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_THEME] = theme.name
            when (theme) {
                AppTheme.DEFAULT -> {
                    prefs[Keys.IS_DARK_MODE_ENABLED] = true
                    prefs[Keys.IS_LIQUID_GLASS_ENABLED] = false
                    prefs[Keys.PURE_AMOLED] = true
                }
                AppTheme.LIQUID_GLASS -> {
                    prefs[Keys.IS_LIQUID_GLASS_ENABLED] = true
                    prefs[Keys.IS_DARK_MODE_ENABLED] = false
                    prefs[Keys.PURE_AMOLED] = false
                }
                AppTheme.GTA_VI -> {
                    val dark = prefs[Keys.IS_DARK_MODE_ENABLED] ?: false
                    prefs[Keys.IS_DARK_MODE_ENABLED] = dark
                    prefs[Keys.IS_LIQUID_GLASS_ENABLED] = !dark
                    prefs[Keys.PURE_AMOLED] = false
                }
            }
        }
    }

    suspend fun setLocalProfilePhoto(path: String, updatedAtMs: Long) {
        context.lowKeyDataStore.edit { prefs ->
            prefs[Keys.LOCAL_AVATAR_PATH] = path
            prefs[Keys.LOCAL_AVATAR_UPDATED_AT] = updatedAtMs
        }
    }

    suspend fun clearLocalProfilePhoto() {
        context.lowKeyDataStore.edit { prefs ->
            prefs.remove(Keys.LOCAL_AVATAR_PATH)
            prefs.remove(Keys.LOCAL_AVATAR_UPDATED_AT)
        }
    }

    suspend fun setDismissedUpdateVersion(version: String?) {
        context.lowKeyDataStore.edit { prefs ->
            if (version.isNullOrBlank()) prefs.remove(Keys.DISMISSED_UPDATE_VERSION)
            else prefs[Keys.DISMISSED_UPDATE_VERSION] = version
        }
    }

    suspend fun setNotifiedUpdateTag(tag: String?, timestampMs: Long = System.currentTimeMillis()) {
        context.lowKeyDataStore.edit { prefs ->
            if (tag.isNullOrBlank()) {
                prefs.remove(Keys.NOTIFIED_UPDATE_TAG)
                prefs.remove(Keys.NOTIFIED_UPDATE_AT)
            } else {
                prefs[Keys.NOTIFIED_UPDATE_TAG] = tag
                prefs[Keys.NOTIFIED_UPDATE_AT] = timestampMs
            }
        }
    }

    suspend fun setLastSeenVersionCode(versionCode: Int) {
        context.lowKeyDataStore.edit { prefs ->
            prefs[Keys.LAST_SEEN_VERSION_CODE] = versionCode
        }
    }

    suspend fun setDownloadQuality(tier: AudioQualityTier) {
        context.lowKeyDataStore.edit { it[Keys.DOWNLOAD_QUALITY] = tier.name }
    }

    suspend fun setDownloadWifiOnly(enabled: Boolean) {
        context.lowKeyDataStore.edit { it[Keys.DOWNLOAD_WIFI_ONLY] = enabled }
    }

    suspend fun setFastParallelDownloads(enabled: Boolean) {
        context.lowKeyDataStore.edit { it[Keys.FAST_PARALLEL_DOWNLOADS] = enabled }
    }

    suspend fun setEmbedMetadataOnDownload(enabled: Boolean) {
        context.lowKeyDataStore.edit { it[Keys.EMBED_METADATA_ON_DOWNLOAD] = enabled }
    }

    suspend fun saveEqState(state: EqState) {
        context.lowKeyDataStore.edit { prefs ->
            prefs[Keys.EQ_ENABLED] = state.equalizerEnabled
            prefs[Keys.EQ_PRESET] = state.preset.name
            prefs[Keys.EQ_BANDS_CSV] = state.bandsDb.joinToString(",")
            prefs[Keys.BASS_BOOST_ENABLED] = state.bassBoostEnabled
            prefs[Keys.BASS_BOOST] = state.bassBoostStrength.coerceIn(0f, 1f)
            prefs[Keys.VIRTUALIZER] = state.dolbyAtmosEnabled
            prefs[Keys.ATMOS_MODE] = state.atmosMode.name
        }
    }

    suspend fun saveYtMusicAccount(
        cookieHeader: String,
        displayName: String? = null,
        email: String? = null,
        handle: String? = null,
        avatarUrl: String? = null
    ) {
        context.lowKeyDataStore.edit { prefs ->
            prefs[Keys.YT_COOKIE] = cookieHeader
            if (displayName != null) prefs[Keys.YT_NAME] = displayName
            if (email != null) prefs[Keys.YT_EMAIL] = email
            if (handle != null) prefs[Keys.YT_HANDLE] = handle
            if (avatarUrl != null) prefs[Keys.YT_AVATAR] = avatarUrl
        }
    }

    val jamDisplayName: Flow<String> = context.lowKeyDataStore.data.map { prefs ->
        prefs[Keys.JAM_DISPLAY_NAME]?.takeIf { it.isNotBlank() }
            ?: prefs[Keys.YT_NAME]?.takeIf { it.isNotBlank() }
            ?: android.os.Build.MODEL.orEmpty().ifBlank { "Listener" }
    }

    val geminiApiKey: Flow<String?> = context.lowKeyDataStore.data.map { prefs ->
        prefs[Keys.AI_GEMINI_KEY]?.takeIf { it.isNotBlank() }
    }

    suspend fun setJamDisplayName(name: String) {
        context.lowKeyDataStore.edit { it[Keys.JAM_DISPLAY_NAME] = name.trim() }
    }

    suspend fun setGeminiApiKey(key: String) {
        context.lowKeyDataStore.edit { prefs ->
            val trimmed = key.trim()
            if (trimmed.isEmpty()) prefs.remove(Keys.AI_GEMINI_KEY)
            else prefs[Keys.AI_GEMINI_KEY] = trimmed
        }
    }

    suspend fun clearYtMusicAccount() {
        context.lowKeyDataStore.edit { prefs ->
            prefs.remove(Keys.YT_COOKIE)
            prefs.remove(Keys.YT_NAME)
            prefs.remove(Keys.YT_EMAIL)
            prefs.remove(Keys.YT_HANDLE)
            prefs.remove(Keys.YT_AVATAR)
        }
    }
}
