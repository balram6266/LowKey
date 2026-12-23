package com.lowkey.music

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lowkey.music.BuildConfig
import com.lowkey.music.data.local.prefs.LocalProfilePhoto
import com.lowkey.music.data.remote.update.AppUpdateState
import com.lowkey.music.data.remote.update.UpdateCheckWorker
import com.lowkey.music.domain.model.ArtistTarget
import com.lowkey.music.domain.model.PlaylistSummary
import com.lowkey.music.domain.model.Track
import com.lowkey.music.jam.JamRole
import com.lowkey.music.ui.components.AppUpdateDialog
import com.lowkey.music.ui.components.AppUpdateViewModel
import com.lowkey.music.ui.components.UserProfileAvatar
import com.lowkey.music.ui.components.WhatsNewDialog
import com.lowkey.music.ui.screens.artist.ArtistProfileScreen
import com.lowkey.music.ui.screens.home.HomeScreen
import com.lowkey.music.ui.screens.home.HomeViewModel
import com.lowkey.music.ui.screens.jam.JamSheet
import com.lowkey.music.ui.screens.jam.JamViewModel
import com.lowkey.music.ui.screens.library.LibraryScreen
import com.lowkey.music.ui.screens.library.LibraryTab
import com.lowkey.music.ui.screens.library.LibraryViewModel
import com.lowkey.music.ui.screens.player.EqualizerSheet
import com.lowkey.music.ui.screens.player.LiquidGlassMiniPlayer
import com.lowkey.music.ui.screens.player.NowPlayingFullScreen
import com.lowkey.music.ui.screens.player.NowPlayingViewModel
import com.lowkey.music.ui.screens.playlist.AddToPlaylistSheet
import com.lowkey.music.ui.screens.playlist.AiPlaylistSheet
import com.lowkey.music.ui.screens.playlist.PlaylistDetailScreen
import com.lowkey.music.ui.screens.profile.ProfileScreen
import com.lowkey.music.ui.screens.profile.ProfileSubpage
import com.lowkey.music.ui.screens.search.SearchScreen
import com.lowkey.music.ui.screens.stats.StatsScreen
import com.lowkey.music.ui.theme.AmbientMeshBackground
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.LowKeyTheme
import com.lowkey.music.ui.theme.RealTimeLiquidGlassBox
import com.lowkey.music.ui.theme.liquidGlassBackdropSource
import com.lowkey.music.ui.theme.liquidGlassPill
import com.lowkey.music.ui.theme.rememberLiquidGlassBackdropState
import com.lowkey.music.ui.theme.tactileClickable
import com.lowkey.music.ui.theme.viceHorizonWash
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow

private enum class LowKeyRoute(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    SEARCH("Search", Icons.Rounded.Search),
    LIBRARY("Library", Icons.Rounded.LibraryMusic),
    PROFILE("Profile", Icons.Rounded.Person)
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            UpdateCheckWorker.triggerImmediateCheck(this)
        }
    }

    private val openUpdateFromNotificationFlow = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                UpdateCheckWorker.triggerImmediateCheck(this)
            }
        } else {
            UpdateCheckWorker.triggerImmediateCheck(this)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        }

        if (intent?.getBooleanExtra(UpdateCheckWorker.EXTRA_OPEN_UPDATE_DIALOG, false) == true) {
            openUpdateFromNotificationFlow.value = true
        }

        enableHighestRefreshRate()

        setContent {
            val openUpdateSignal by openUpdateFromNotificationFlow.collectAsStateWithLifecycle()
            LowKeyRootApp(
                openUpdateFromNotification = openUpdateSignal,
                onConsumedUpdateNotification = { openUpdateFromNotificationFlow.value = false }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(UpdateCheckWorker.EXTRA_OPEN_UPDATE_DIALOG, false)) {
            openUpdateFromNotificationFlow.value = true
        }
    }

    private fun enableHighestRefreshRate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val activeDisplay = display ?: return
                val currentMode = activeDisplay.mode
                val bestMode = activeDisplay.supportedModes
                    .filter {
                        it.physicalWidth == currentMode.physicalWidth &&
                            it.physicalHeight == currentMode.physicalHeight
                    }
                    .maxByOrNull { it.refreshRate }
                if (bestMode != null && bestMode.modeId != currentMode.modeId) {
                    val params = window.attributes
                    params.preferredDisplayModeId = bestMode.modeId
                    window.attributes = params
                }
            }
        }
    }
}

@Composable
private fun LowKeyRootApp(
    openUpdateFromNotification: Boolean = false,
    onConsumedUpdateNotification: () -> Unit = {}
) {
    val homeViewModel: HomeViewModel = hiltViewModel()
    val nowPlayingViewModel: NowPlayingViewModel = hiltViewModel()
    val libraryViewModel: LibraryViewModel = hiltViewModel()
    val jamViewModel: JamViewModel = hiltViewModel()
    val appUpdateViewModel: AppUpdateViewModel = hiltViewModel()

    LaunchedEffect(openUpdateFromNotification) {
        if (openUpdateFromNotification) {
            appUpdateViewModel.openFromNotification()
            onConsumedUpdateNotification()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, appUpdateViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                appUpdateViewModel.checkOnResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val playback by nowPlayingViewModel.playbackState.collectAsStateWithLifecycle()
    val eqState by nowPlayingViewModel.eqState.collectAsStateWithLifecycle()
    val spatializerStatus by nowPlayingViewModel.spatializerStatus.collectAsStateWithLifecycle()
    val audioSettings by libraryViewModel.audioSettings.collectAsStateWithLifecycle()
    val userPlaylists by libraryViewModel.playlists.collectAsStateWithLifecycle()
    val account by libraryViewModel.account.collectAsStateWithLifecycle()
    val localPhoto by libraryViewModel.localProfilePhoto.collectAsStateWithLifecycle()
    val homeUiState by homeViewModel.uiState.collectAsStateWithLifecycle()
    val jamState by jamViewModel.jamState.collectAsStateWithLifecycle()
    val updateState by appUpdateViewModel.updateState.collectAsStateWithLifecycle()
    val whatsNewNotes by appUpdateViewModel.whatsNewNotes.collectAsStateWithLifecycle()

    val navBackStack = remember { mutableStateListOf(LowKeyRoute.HOME) }
    val currentRoute = navBackStack.last()

    var isPlayerExpanded by remember { mutableStateOf(false) }
    var showEqualizerSheet by remember { mutableStateOf(false) }
    var showJamSheet by remember { mutableStateOf(false) }
    var showAiPlaylistSheet by remember { mutableStateOf(false) }
    var activePlaylist by remember { mutableStateOf<PlaylistSummary?>(null) }
    var activeArtist by remember { mutableStateOf<ArtistTarget?>(null) }
    var showStatsScreen by remember { mutableStateOf(false) }
    var profileSubpage by remember { mutableStateOf(ProfileSubpage.MAIN) }
    var addToPlaylistTrack by remember { mutableStateOf<Track?>(null) }

    val openArtistProfile: (ArtistTarget) -> Unit = { target ->
        isPlayerExpanded = false
        activePlaylist = null
        showStatsScreen = false
        activeArtist = target
    }

    val navigateToRoute: (LowKeyRoute) -> Unit = { target ->
        activePlaylist = null
        activeArtist = null
        showStatsScreen = false
        if (target != LowKeyRoute.PROFILE) profileSubpage = ProfileSubpage.MAIN
        if (target == LowKeyRoute.HOME) {
            navBackStack.clear()
            navBackStack.add(LowKeyRoute.HOME)
        } else if (currentRoute != target) {
            navBackStack.remove(target)
            navBackStack.add(target)
        }
    }

    val shouldInterceptBack = showEqualizerSheet ||
        showJamSheet ||
        showAiPlaylistSheet ||
        addToPlaylistTrack != null ||
        isPlayerExpanded ||
        activePlaylist != null ||
        activeArtist != null ||
        showStatsScreen ||
        (currentRoute == LowKeyRoute.PROFILE && profileSubpage != ProfileSubpage.MAIN) ||
        (currentRoute == LowKeyRoute.HOME && (homeUiState.exploreState != null || homeUiState.reelsState != null)) ||
        navBackStack.size > 1

    BackHandler(enabled = shouldInterceptBack) {
        when {
            showEqualizerSheet -> showEqualizerSheet = false
            showJamSheet -> showJamSheet = false
            showAiPlaylistSheet -> showAiPlaylistSheet = false
            addToPlaylistTrack != null -> addToPlaylistTrack = null
            isPlayerExpanded -> isPlayerExpanded = false
            activePlaylist != null -> activePlaylist = null
            activeArtist != null -> activeArtist = null
            showStatsScreen -> showStatsScreen = false
            currentRoute == LowKeyRoute.PROFILE && profileSubpage != ProfileSubpage.MAIN -> {
                profileSubpage = ProfileSubpage.MAIN
            }
            currentRoute == LowKeyRoute.HOME && homeUiState.reelsState != null -> {
                homeViewModel.closeTrendingOnReels()
            }
            currentRoute == LowKeyRoute.HOME && homeUiState.exploreState != null -> {
                homeViewModel.closeExploreCategory()
            }
            navBackStack.size > 1 -> {
                navBackStack.removeAt(navBackStack.lastIndex)
            }
        }
    }

    val backdropState = rememberLiquidGlassBackdropState()

    LowKeyTheme(
        dynamicPalette = playback.dynamicPalette,
        glassBlurIntensity = audioSettings.glassBlurIntensity,
        pureAmoledMode = audioSettings.pureAmoledMode,
        isDarkModeEnabled = audioSettings.isDarkModeEnabled,
        isLiquidGlassEnabled = audioSettings.isLiquidGlassEnabled,
        activeTheme = audioSettings.activeTheme,
        backdropBlurState = backdropState
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val hasMiniPlayer = playback.currentTrack != null
            val bottomPadding = if (hasMiniPlayer) 186.dp else 116.dp

            // Real-time backdrop source: ambient color mesh + active screen content (paused when full player covers screen)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassBackdropSource(backdropState, enabled = !isPlayerExpanded)
            ) {
                AmbientMeshBackground(
                    palette = playback.dynamicPalette,
                    intensity = 0.92f,
                    animateMotion = false
                ) {
                    when {
                        activePlaylist != null -> {
                            PlaylistDetailScreen(
                                playlist = activePlaylist!!,
                                onBack = { activePlaylist = null },
                                onAddToPlaylist = { track -> addToPlaylistTrack = track },
                                onOpenArtist = openArtistProfile,
                                bottomContentPadding = bottomPadding
                            )
                        }

                        activeArtist != null -> {
                            ArtistProfileScreen(
                                target = activeArtist!!,
                                onBack = { activeArtist = null },
                                onOpenAlbum = { album -> activePlaylist = album },
                                onAddToPlaylist = { track -> addToPlaylistTrack = track },
                                onOpenArtist = openArtistProfile,
                                bottomContentPadding = bottomPadding
                            )
                        }

                        showStatsScreen -> {
                            StatsScreen(
                                onBack = { showStatsScreen = false },
                                onOpenArtist = openArtistProfile,
                                bottomContentPadding = bottomPadding
                            )
                        }

                        else -> {
                            when (currentRoute) {
                                LowKeyRoute.HOME -> HomeScreen(
                                    onOpenStats = { showStatsScreen = true },
                                    onOpenPlaylist = { playlist -> activePlaylist = playlist },
                                    onAddToPlaylist = { track -> addToPlaylistTrack = track },
                                    onOpenArtist = openArtistProfile,
                                    onOpenJam = { showJamSheet = true },
                                    onOpenAiPlaylist = { showAiPlaylistSheet = true },
                                    onOpenDownloads = {
                                        libraryViewModel.selectTab(LibraryTab.DOWNLOADS)
                                        navigateToRoute(LowKeyRoute.LIBRARY)
                                    },
                                    onOpenProfile = {
                                        navigateToRoute(LowKeyRoute.PROFILE)
                                    },
                                    isJamActive = jamState.role != JamRole.NONE,
                                    jamParticipantCount = jamState.participants.size,
                                    bottomContentPadding = bottomPadding,
                                    viewModel = homeViewModel
                                )
                                LowKeyRoute.SEARCH -> SearchScreen(
                                    onOpenPlaylist = { playlist -> activePlaylist = playlist },
                                    onAddToPlaylist = { track -> addToPlaylistTrack = track },
                                    onOpenArtist = openArtistProfile,
                                    bottomContentPadding = bottomPadding
                                )
                                LowKeyRoute.LIBRARY -> LibraryScreen(
                                    onOpenPlaylist = { playlist -> activePlaylist = playlist },
                                    onAddToPlaylist = { track -> addToPlaylistTrack = track },
                                    onOpenArtist = openArtistProfile,
                                    onOpenAiPlaylist = { showAiPlaylistSheet = true },
                                    onAccountSynced = { homeViewModel.refresh(forceRefresh = true) },
                                    bottomContentPadding = bottomPadding
                                )
                                LowKeyRoute.PROFILE -> ProfileScreen(
                                    activeSubpage = profileSubpage,
                                    onSelectSubpage = { profileSubpage = it },
                                    onOpenStats = { showStatsScreen = true },
                                    onAccountSynced = { homeViewModel.refresh() },
                                    onCheckForUpdates = appUpdateViewModel::checkManually,
                                    availableUpdateTag = (updateState as? AppUpdateState.Available)?.info?.tagName,
                                    bottomContentPadding = bottomPadding,
                                    nowPlayingViewModel = nowPlayingViewModel
                                )
                            }
                        }
                    }
                }
            }

            // Stacked Floating Liquid Glass Mini-Player Pill + Floating Capsule Bottom Nav Bar
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AnimatedVisibility(
                    visible = playback.currentTrack != null && !isPlayerExpanded,
                    enter = slideInVertically(
                        initialOffsetY = { it },
                        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessLow)
                    ) + fadeIn(),
                    exit = slideOutVertically(
                        targetOffsetY = { it },
                        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium)
                    ) + fadeOut()
                ) {
                    LiquidGlassMiniPlayer(
                        playback = playback,
                        positionMsFlow = nowPlayingViewModel.positionMs,
                        onExpand = { isPlayerExpanded = true },
                        onTogglePlayPause = nowPlayingViewModel::togglePlayPause,
                        onSkipNext = nowPlayingViewModel::skipNext,
                        onSkipPrevious = { nowPlayingViewModel.skipPrevious(forcePrevious = true) }
                    )
                }

                FloatingLiquidNavBar(
                    currentRoute = currentRoute,
                    localPhoto = localPhoto,
                    remoteAvatarUrl = account.avatarUrl,
                    displayName = account.displayName,
                    onSelectRoute = navigateToRoute
                )
            }

            // Full-Screen Now Playing Sheet with Spring Physics
            AnimatedVisibility(
                visible = isPlayerExpanded && playback.currentTrack != null,
                enter = slideInVertically(
                    initialOffsetY = { it },
                    animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessLow)
                ) + fadeIn(),
                exit = slideOutVertically(
                    targetOffsetY = { it },
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessLow)
                ) + fadeOut()
            ) {
                NowPlayingFullScreen(
                    viewModel = nowPlayingViewModel,
                    showEqualizerSheet = showEqualizerSheet,
                    onSetShowEqualizerSheet = { showEqualizerSheet = it },
                    onAddToPlaylist = { track -> addToPlaylistTrack = track },
                    onOpenArtist = openArtistProfile,
                    onOpenJam = { showJamSheet = true },
                    isJamActive = jamState.role != JamRole.NONE,
                    jamParticipantCount = jamState.participants.size,
                    onCollapse = { isPlayerExpanded = false }
                )
            }

            if (showJamSheet) {
                JamSheet(
                    onDismiss = { showJamSheet = false },
                    viewModel = jamViewModel
                )
            }

            if (showAiPlaylistSheet) {
                AiPlaylistSheet(
                    onDismiss = { showAiPlaylistSheet = false },
                    onSavedPlaylist = { saved ->
                        showAiPlaylistSheet = false
                        activeArtist = null
                        activePlaylist = saved
                    }
                )
            }

            if (showEqualizerSheet && !isPlayerExpanded) {
                EqualizerSheet(
                    eqState = eqState,
                    spatializerStatus = spatializerStatus,
                    onDismiss = { showEqualizerSheet = false },
                    onToggleEqEnabled = nowPlayingViewModel::setEqEnabled,
                    onSelectPreset = nowPlayingViewModel::selectEqPreset,
                    onUpdateBand = nowPlayingViewModel::updateEqBand,
                    onToggleBassBoost = nowPlayingViewModel::setBassBoostEnabled,
                    onSetBassBoost = nowPlayingViewModel::setBassBoost,
                    onToggleDolbyAtmos = nowPlayingViewModel::setVirtualizer,
                    onSelectAtmosMode = nowPlayingViewModel::setAtmosMode
                )
            }

            addToPlaylistTrack?.let { targetTrack ->
                AddToPlaylistSheet(
                    track = targetTrack,
                    playlists = userPlaylists,
                    onDismiss = { addToPlaylistTrack = null },
                    onSelectPlaylist = { playlist ->
                        libraryViewModel.addTrackToPlaylist(playlist.id, targetTrack)
                        addToPlaylistTrack = null
                    },
                    onCreateAndAdd = { newTitle ->
                        libraryViewModel.createPlaylistAndAddTrack(newTitle, targetTrack)
                        addToPlaylistTrack = null
                    }
                )
            }

            AppUpdateDialog(
                state = updateState,
                onCancel = appUpdateViewModel::dismiss,
                onLater = appUpdateViewModel::dismissForLater,
                onUpdate = appUpdateViewModel::startDownload,
                onInstallApk = appUpdateViewModel::installApk
            )

            if (whatsNewNotes != null && updateState is AppUpdateState.Idle) {
                WhatsNewDialog(
                    versionName = BuildConfig.VERSION_NAME,
                    releaseNotes = whatsNewNotes.orEmpty(),
                    onDismiss = appUpdateViewModel::acknowledgeWhatsNew
                )
            }
        }
    }
}

@Composable
private fun FloatingLiquidNavBar(
    currentRoute: LowKeyRoute,
    localPhoto: LocalProfilePhoto,
    remoteAvatarUrl: String?,
    displayName: String?,
    onSelectRoute: (LowKeyRoute) -> Unit
) {
    val palette = LocalDynamicPalette.current
    RealTimeLiquidGlassBox(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(50),
        tintColor = Color(0xFF10121A),
        tintAlpha = 0.44f,
        blurRadiusDp = 22.dp,
        specularTopAlpha = 0.70f,
        shadowElevation = 24.dp,
        ambientGlowColor = palette.primaryGlow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LowKeyRoute.entries.forEach { route ->
                val selected = route == currentRoute
                Row(
                    modifier = Modifier
                        .then(
                            if (selected) {
                                Modifier
                                    .liquidGlassPill(
                                        isSelected = true,
                                        accentColor = palette.tertiaryAccent
                                    )
                                    .viceHorizonWash(alpha = 0.42f)
                            } else Modifier
                        )
                        .tactileClickable(pressedScale = 0.93f) { onSelectRoute(route) }
                        .padding(horizontal = 15.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val hasProfileAvatar = route == LowKeyRoute.PROFILE &&
                        (!localPhoto.path.isNullOrBlank() || !remoteAvatarUrl.isNullOrBlank())
                    if (hasProfileAvatar) {
                        UserProfileAvatar(
                            localPhoto = localPhoto,
                            remoteAvatarUrl = remoteAvatarUrl,
                            displayName = displayName,
                            accentColor = if (selected) palette.tertiaryAccent else LowKeyColors.InkSecondary,
                            size = 22.dp
                        )
                    } else {
                        Icon(
                            imageVector = route.icon,
                            contentDescription = route.label,
                            tint = if (selected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    if (selected) {
                        Text(
                            text = route.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = LowKeyColors.InkPrimary
                        )
                    }
                }
            }
        }
    }
}
