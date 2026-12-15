package com.lowkey.music.ui.screens.profile

import android.net.Uri
import android.webkit.CookieManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lowkey.music.data.local.prefs.AudioSettings
import com.lowkey.music.data.local.prefs.LocalProfilePhoto
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import com.lowkey.music.data.repository.ProfileAvatarManager
import com.lowkey.music.data.repository.TrackDownloadManager
import com.lowkey.music.data.repository.YouTubeMusicRepository
import com.lowkey.music.domain.model.AppTheme
import com.lowkey.music.domain.model.AudioQualityTier
import com.lowkey.music.domain.model.Track
import com.lowkey.music.domain.model.YtMusicAccount
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ProfileSubpage {
    MAIN,
    STREAMING_QUALITY,
    DOWNLOAD_SETTINGS,
    EQUALIZER_AUDIO_EFFECTS,
    APPEARANCE_VISUALS,
    ABOUT
}

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val repository: YouTubeMusicRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val downloadManager: TrackDownloadManager,
    private val profileAvatarManager: ProfileAvatarManager
) : ViewModel() {

    val account: StateFlow<YtMusicAccount> = preferencesRepository.ytMusicAccount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), YtMusicAccount())

    val audioSettings: StateFlow<AudioSettings> = preferencesRepository.audioSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AudioSettings())

    val localProfilePhoto: StateFlow<LocalProfilePhoto> = preferencesRepository.localProfilePhoto
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LocalProfilePhoto())

    val downloadedTracks: StateFlow<List<Track>> = repository.downloadedTracks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    fun onCookieCaptured(cookieHeader: String, onSynced: () -> Unit = {}) {
        viewModelScope.launch {
            _isSyncing.value = true
            runCatching {
                repository.syncAccountAndLibrary(cookieHeader)
            }
            _isSyncing.value = false
            onSynced()
        }
    }

    fun syncNow(onSynced: () -> Unit = {}) {
        val cookie = account.value.cookieHeader ?: return
        onCookieCaptured(cookie, onSynced)
    }

    fun signOut(clearWebViewCookies: Boolean = true) {
        viewModelScope.launch {
            if (clearWebViewCookies) {
                runCatching {
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                }
            }
            preferencesRepository.clearYtMusicAccount()
        }
    }

    fun setGlassBlurIntensity(intensity: Float) {
        viewModelScope.launch { preferencesRepository.setGlassBlurIntensity(intensity) }
    }

    fun setPureAmoledMode(enabled: Boolean) {
        setDarkModeEnabled(enabled)
    }

    fun setDarkModeEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setDarkModeEnabled(enabled) }
    }

    fun setLiquidGlassEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setLiquidGlassEnabled(enabled) }
    }

    fun setActiveTheme(theme: AppTheme) {
        viewModelScope.launch { preferencesRepository.setActiveTheme(theme) }
    }

    fun saveProfilePhoto(uri: Uri) {
        viewModelScope.launch {
            profileAvatarManager.saveProfilePhoto(uri)
        }
    }

    fun removeProfilePhoto() {
        viewModelScope.launch {
            profileAvatarManager.removeProfilePhoto()
        }
    }

    fun setWifiQuality(tier: AudioQualityTier) {
        viewModelScope.launch { preferencesRepository.setWifiQuality(tier) }
    }

    fun setMobileQuality(tier: AudioQualityTier) {
        viewModelScope.launch { preferencesRepository.setMobileQuality(tier) }
    }

    fun setSkipSilence(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setSkipSilence(enabled) }
    }

    fun setAudioNormalization(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAudioNormalization(enabled) }
    }

    fun setAudioEnhancement(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAudioEnhancement(enabled) }
    }

    fun setInfiniteRadio(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setInfiniteRadio(enabled) }
    }

    fun setDownloadQuality(tier: AudioQualityTier) {
        viewModelScope.launch { preferencesRepository.setDownloadQuality(tier) }
    }

    fun setDownloadWifiOnly(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setDownloadWifiOnly(enabled) }
    }

    fun setFastParallelDownloads(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setFastParallelDownloads(enabled) }
    }

    fun setEmbedMetadataOnDownload(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setEmbedMetadataOnDownload(enabled) }
    }

    fun clearAllDownloads() {
        viewModelScope.launch { downloadManager.deleteAllDownloads() }
    }

    private val _offlineStorageMb = MutableStateFlow(0f)
    val offlineStorageMb: StateFlow<Float> = _offlineStorageMb.asStateFlow()

    private val _deviceStorageLeftText = MutableStateFlow("0.0 GB")
    val deviceStorageLeftText: StateFlow<String> = _deviceStorageLeftText.asStateFlow()

    init {
        viewModelScope.launch {
            downloadedTracks.collect {
                _offlineStorageMb.value = downloadManager.getDownloadedStorageBytesAsync() / (1024f * 1024f)
                _deviceStorageLeftText.value = TrackDownloadManager.formatBytes(
                    downloadManager.getAvailableDeviceStorageBytesAsync()
                )
            }
        }
    }
}
