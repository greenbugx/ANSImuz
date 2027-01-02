package com.greenbugx.ansimuz.ui.navigation

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.greenbugx.ansimuz.playback.PlaybackContextType
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import com.greenbugx.ansimuz.playback.QueueSnapshot
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.ArtistPickerDialog
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.MorphingBottomDock
import com.greenbugx.ansimuz.ui.screens.AlbumScreen
import com.greenbugx.ansimuz.ui.screens.ArtistScreen
import com.greenbugx.ansimuz.ui.screens.CustomPlaylistScreen
import com.greenbugx.ansimuz.ui.screens.FullPlayerScreen
import com.greenbugx.ansimuz.ui.screens.HomeScreen
import com.greenbugx.ansimuz.ui.screens.LibraryPlaceholderSubScreen
import com.greenbugx.ansimuz.ui.screens.LibraryScreen
import com.greenbugx.ansimuz.ui.screens.LikedSongsScreen
import com.greenbugx.ansimuz.ui.screens.PlaylistScreen
import com.greenbugx.ansimuz.ui.screens.QueueScreen
import com.greenbugx.ansimuz.ui.screens.SearchScreen
import com.greenbugx.ansimuz.ui.screens.SettingsAppearanceScreen
import com.greenbugx.ansimuz.ui.screens.SettingsPlaybackServiceScreen
import com.greenbugx.ansimuz.ui.screens.SettingsResolverBackendScreen
import com.greenbugx.ansimuz.ui.screens.SettingsScreen
import com.greenbugx.ansimuz.ui.screens.TasteSetupScreen
import com.greenbugx.ansimuz.ui.state.AnsimuzAppViewModel
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val NAVBAR_IDLE_HIDE_DELAY_MS = 2_600L
private const val SWIPE_REVEAL_MIN_FACTOR = 1.4f
private const val PLAYER_FLING_VELOCITY_THRESHOLD = 650f
private const val MINI_DOCK_HIDE_TRANSLATION_Y_PX = 28f
private const val PLAYER_OPEN_THRESHOLD = 0.02f
private const val PLAYER_CLOSED_THRESHOLD = 0.002f

private class BoundsRef(
    var rect: Rect? = null,
)

@Composable
fun AnsimuzAppShell(
    viewModel: AnsimuzAppViewModel,
    navigator: AnsimuzNavigator = rememberAnsimuzNavigator(),
) {
    if (viewModel.tasteState.shouldForceSetup) {
        TasteSetupGate(viewModel)
        return
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()

    var fullPlayerTargetOpen by rememberSaveable { mutableStateOf(false) }
    var searchFocusRequestId by remember { mutableIntStateOf(0) }
    val playerProgress = remember { Animatable(if (fullPlayerTargetOpen) 1f else 0f) }
    val playerDragJob = remember { mutableStateOf<Job?>(null) }
    val containerWidthPxState = remember { mutableFloatStateOf(1f) }
    val containerHeightPxState = remember { mutableFloatStateOf(1f) }

    fun animatePlayerTo(open: Boolean) {
        playerDragJob.value?.cancel()
        playerDragJob.value = null
        if (fullPlayerTargetOpen != open) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        fullPlayerTargetOpen = open
        scope.launch {
            if (reducedMotion) {
                playerProgress.snapTo(if (open) 1f else 0f)
            } else {
                playerProgress.animateTo(
                    targetValue = if (open) 1f else 0f,
                    animationSpec = AnsimuzMotion.PlayerSheetSpring,
                )
            }
        }
    }

    fun onPlayerDragDelta(dragDeltaY: Float) {
        val heightPx = containerHeightPxState.floatValue
        if (heightPx <= 1f) return
        val deltaProgress = -dragDeltaY / heightPx
        val next = (playerProgress.value + deltaProgress).coerceIn(0f, 1f)
        playerDragJob.value?.cancel()
        playerDragJob.value =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                playerProgress.snapTo(next)
            }
    }

    fun onPlayerDragEnd(velocityY: Float) {
        val shouldOpen =
            when {
                velocityY < -PLAYER_FLING_VELOCITY_THRESHOLD -> true
                velocityY > PLAYER_FLING_VELOCITY_THRESHOLD -> false
                else -> playerProgress.value > 0.35f
            }
        animatePlayerTo(shouldOpen)
    }

    val themeIsDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    StatusBarAppearanceEffect(
        themeIsDark = themeIsDark,
        playerProgress = playerProgress,
    )

    val scrollRevealSignal = remember { mutableLongStateOf(0L) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> viewModel.onAppForegroundChanged(true)
                    Lifecycle.Event.ON_STOP -> viewModel.onAppForegroundChanged(false)
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val miniBoundsRef = remember { BoundsRef() }
    val heroBoundsRef = remember { BoundsRef() }

    // Trigger catalog fetches when destination changes (ViewModel deduplicates).
    val destination = navigator.currentDestination
    LaunchedEffect(destination) {
        when (destination) {
            is AnsimuzDestination.Artist -> viewModel.loadArtist(destination.artistId)
            is AnsimuzDestination.Album -> viewModel.loadAlbum(destination.albumId)
            is AnsimuzDestination.Playlist -> viewModel.loadPlaylist(destination.playlistId)
            else -> Unit
        }
    }

    SnackbarObserverEffect(viewModel = viewModel, snackbarHostState = snackbarHostState)

    // Reveal the navbar on ANY actual finger swipe/drag anywhere on the active screen
    // (works even on empty Search / short Settings screens with nothing scrollable),
    // while strictly ignoring plain taps.
    val swipeRevealModifier =
        Modifier.pointerInput(Unit) {
            val minSwipePx = (viewConfiguration.touchSlop * SWIPE_REVEAL_MIN_FACTOR).coerceAtLeast(24f)
            awaitEachGesture {
                val down =
                    awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                var revealedThisGesture = false
                while (true) {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val distance =
                        hypot(
                            change.position.x - down.position.x,
                            change.position.y - down.position.y,
                        )
                    if (!revealedThisGesture && distance >= minSwipePx && playerProgress.value < 0.1f) {
                        revealedThisGesture = true
                        scrollRevealSignal.longValue += 1L
                    }
                }
            }
        }

    BackHandler(enabled = fullPlayerTargetOpen || navigator.canNavigateBack) {
        if (fullPlayerTargetOpen) {
            animatePlayerTo(false)
        } else {
            navigator.popBackStack()
        }
    }

    val dockBottomReserve = PaddingValues(bottom = 12.dp)
    val hideBottomDock =
        destination == AnsimuzDestination.TasteSetup ||
            destination == AnsimuzDestination.SettingsTaste

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .onSizeChanged { size ->
                    if (size.width > 0) containerWidthPxState.floatValue = size.width.toFloat()
                    if (size.height > 0) containerHeightPxState.floatValue = size.height.toFloat()
                },
    ) {
        val positionProvider: () -> Long = remember(viewModel) { { viewModel.livePositionMs } }

        Column(modifier = Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .then(swipeRevealModifier)
                            .graphicsLayer {
                                val p = playerProgress.value.coerceIn(0f, 1f)
                                if (p >= 0.999f) {
                                    alpha = 0f
                                } else {
                                    val scale = 1f - 0.055f * p
                                    scaleX = scale
                                    scaleY = scale
                                    alpha = 1f - 0.35f * p
                                }
                            }.background(MaterialTheme.colorScheme.background)
                            .statusBarsPadding(),
                ) {
                    AnimatedContent(
                        targetState = destination,
                        contentKey = { it.route },
                        transitionSpec = {
                            if (reducedMotion) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                val isDetailTarget =
                                    targetState !is AnsimuzDestination.Home &&
                                        targetState !is AnsimuzDestination.Search &&
                                        targetState !is AnsimuzDestination.Library
                                val isDetailSource =
                                    initialState !is AnsimuzDestination.Home &&
                                        initialState !is AnsimuzDestination.Search &&
                                        initialState !is AnsimuzDestination.Library
                                when {
                                    navigator.lastTransitionWasPop -> {
                                        (
                                            fadeIn(AnsimuzMotion.standardTween(220)) +
                                                slideInHorizontally(AnsimuzMotion.standardTween(220)) { -it / 16 }
                                        ) togetherWith
                                            (
                                                fadeOut(AnsimuzMotion.exitTween(160)) +
                                                    slideOutHorizontally(AnsimuzMotion.exitTween(160)) { it / 12 }
                                            )
                                    }
                                    isDetailTarget || isDetailSource -> {
                                        (
                                            fadeIn(AnsimuzMotion.standardTween(240)) +
                                                slideInHorizontally(AnsimuzMotion.standardTween(240)) { it / 12 }
                                        ) togetherWith
                                            (
                                                fadeOut(AnsimuzMotion.exitTween(160)) +
                                                    slideOutHorizontally(AnsimuzMotion.exitTween(160)) { -it / 18 }
                                            )
                                    }
                                    else -> {
                                        (
                                            fadeIn(AnsimuzMotion.standardTween(200)) +
                                                scaleIn(
                                                    initialScale = 0.985f,
                                                    animationSpec = AnsimuzMotion.standardTween(200),
                                                )
                                        ) togetherWith fadeOut(AnsimuzMotion.exitTween(140))
                                    }
                                }
                            }
                        },
                        label = "destination_transition",
                    ) { activeDestination ->
                        when (activeDestination) {
                            AnsimuzDestination.Home ->
                                HomeScreen(
                                    state = viewModel.homeState,
                                    onPlayTrack = { result ->
                                        viewModel.playSearchResult(result, viewModel.homeState.tracks)
                                    },
                                    onQueueTrack = viewModel::addSearchResultToQueue,
                                    onPlayNextTrack = viewModel::playSearchResultNext,
                                    isTrackLiked = viewModel::isSearchResultLiked,
                                    onToggleTrackLike = viewModel::toggleSearchResultLike,
                                    isTrackCached = viewModel::isSearchResultCached,
                                    onRemoveTrackFromCache = { result ->
                                        viewModel.removeSongFromCache(result.providerId, result.sourceUrl)
                                    },
                                    onSelectMood = viewModel::selectHomeMood,
                                    onOpenAlbum = { albumId -> navigator.navigate(AnsimuzDestination.Album(albumId)) },
                                    onOpenPlaylist = { playlistId ->
                                        navigator.navigate(AnsimuzDestination.Playlist(playlistId))
                                    },
                                    onRefresh = { viewModel.loadHomeDiscovery(force = true) },
                                    bottomPadding = dockBottomReserve,
                                    onOpenSettings = { navigator.navigate(AnsimuzDestination.Settings) },
                                    customPlaylists = viewModel.libraryState.customPlaylists,
                                    onAddTrackToCustomPlaylist = { playlist, result ->
                                        viewModel.addTrackToCustomPlaylist(playlist, viewModel.toLibraryTrack(result))
                                    },
                                    onCreateCustomPlaylistWithTrack = { name, coverUri, gradientIndex, result ->
                                        viewModel.createCustomPlaylist(
                                            name = name,
                                            pickedCoverUri = coverUri,
                                            gradientIndex = gradientIndex,
                                            initialTrack = viewModel.toLibraryTrack(result),
                                        )
                                    },
                                    onLoadSongAbout = viewModel::loadSongAbout,
                                    showTasteInvite = viewModel.tasteState.showHomeInvite,
                                    onOpenTasteSetup = {
                                        navigator.navigate(AnsimuzDestination.TasteSetup)
                                    },
                                    onDismissTasteInvite = viewModel::dismissTasteInvite,
                                    userName = viewModel.tasteState.preferences.userName,
                                )

                            AnsimuzDestination.Library ->
                                LibraryScreen(
                                    state = viewModel.libraryState,
                                    onOpenDownloads = { navigator.navigate(AnsimuzDestination.Downloads) },
                                    onOpenLocalMusic = { navigator.navigate(AnsimuzDestination.LocalMusic) },
                                    onOpenLikedSongs = { navigator.navigate(AnsimuzDestination.LikedSongs) },
                                    onOpenCustomPlaylist = { playlistId ->
                                        navigator.navigate(AnsimuzDestination.CustomPlaylist(playlistId))
                                    },
                                    onOpenPlaylist = { playlistId ->
                                        navigator.navigate(AnsimuzDestination.Playlist(playlistId))
                                    },
                                    onOpenAlbum = { albumId -> navigator.navigate(AnsimuzDestination.Album(albumId)) },
                                    onCreatePlaylist = { name, coverUri, gradientIndex ->
                                        viewModel.createCustomPlaylist(
                                            name = name,
                                            pickedCoverUri = coverUri,
                                            gradientIndex = gradientIndex,
                                        )
                                    },
                                    onImportPlaylistClick = { viewModel.showMessage("Playlist import coming soon.") },
                                    bottomPadding = dockBottomReserve,
                                )

                            AnsimuzDestination.LikedSongs ->
                                LikedSongsScreen(
                                    tracks = viewModel.libraryState.likedSongs,
                                    customPlaylists = viewModel.libraryState.customPlaylists,
                                    onBack = { navigator.popBackStack() },
                                    onPlayAll = { startIndex, shuffle ->
                                        viewModel.playLibraryTracks(
                                            viewModel.libraryState.likedSongs,
                                            startIndex = startIndex,
                                            shuffle = shuffle,
                                            contextType = PlaybackContextType.LIKED_SONGS,
                                        )
                                    },
                                    onAddAllToQueue = {
                                        viewModel.addLibraryTracksToQueue(
                                            viewModel.libraryState.likedSongs,
                                            contextType = PlaybackContextType.LIKED_SONGS,
                                        )
                                    },
                                    onToggleTrackLike = viewModel::toggleLibraryTrackLike,
                                    onQueueTrack = { track ->
                                        viewModel.queueLibraryTrack(
                                            track,
                                            contextType = PlaybackContextType.LIKED_SONGS,
                                        )
                                    },
                                    onPlayNextTrack = { track ->
                                        viewModel.playLibraryTrackNext(
                                            track,
                                            contextType = PlaybackContextType.LIKED_SONGS,
                                        )
                                    },
                                    onAddTrackToCustomPlaylist = viewModel::addTrackToCustomPlaylist,
                                    onCreateCustomPlaylistWithTrack = { name, coverUri, gradientIndex, track ->
                                        viewModel.createCustomPlaylist(
                                            name = name,
                                            pickedCoverUri = coverUri,
                                            gradientIndex = gradientIndex,
                                            initialTrack = track,
                                        )
                                    },
                                    isTrackCached = viewModel::isLibraryTrackCached,
                                    onRemoveTrackFromCache = { track ->
                                        viewModel.removeSongFromCache(track.videoId, track.sourceUrl)
                                    },
                                    onLoadSongAbout = viewModel::loadSongAbout,
                                    bottomPadding = dockBottomReserve,
                                )

                            is AnsimuzDestination.CustomPlaylist -> {
                                val playlist =
                                    viewModel.libraryState.customPlaylists.firstOrNull {
                                        it.playlistId == activeDestination.playlistId
                                    }
                                CustomPlaylistScreen(
                                    playlist = playlist,
                                    allCustomPlaylists = viewModel.libraryState.customPlaylists,
                                    isTrackLiked = { track ->
                                        viewModel.isSearchResultLiked(
                                            track.toCatalogTrack().let {
                                                com.greenbugx.ansimuz.music.MusicSearchResult(
                                                    providerId = it.providerId,
                                                    provider = it.provider,
                                                    title = it.title,
                                                    artists = it.artists.map { a -> a.name },
                                                    album = it.album,
                                                    durationMs = it.durationMs,
                                                    artworkUrl = it.artworkUrl,
                                                    sourceUrl = it.sourceUrl,
                                                    playability = it.playability,
                                                )
                                            },
                                        )
                                    },
                                    onBack = { navigator.popBackStack() },
                                    onDeletePlaylist = viewModel::deleteCustomPlaylist,
                                    onPlayAll = { startIndex, shuffle ->
                                        viewModel.playLibraryTracks(
                                            playlist?.tracks.orEmpty(),
                                            startIndex = startIndex,
                                            shuffle = shuffle,
                                            contextType = PlaybackContextType.USER_PLAYLIST,
                                            sourceId = activeDestination.playlistId,
                                        )
                                    },
                                    onAddAllToQueue = {
                                        viewModel.addLibraryTracksToQueue(
                                            playlist?.tracks.orEmpty(),
                                            contextType = PlaybackContextType.USER_PLAYLIST,
                                            sourceId = activeDestination.playlistId,
                                        )
                                    },
                                    onToggleTrackLike = viewModel::toggleLibraryTrackLike,
                                    onQueueTrack = { track ->
                                        viewModel.queueLibraryTrack(
                                            track,
                                            contextType = PlaybackContextType.USER_PLAYLIST,
                                            sourceId = activeDestination.playlistId,
                                        )
                                    },
                                    onPlayNextTrack = { track ->
                                        viewModel.playLibraryTrackNext(
                                            track,
                                            contextType = PlaybackContextType.USER_PLAYLIST,
                                            sourceId = activeDestination.playlistId,
                                        )
                                    },
                                    onRemoveTrack = { track ->
                                        viewModel.removeTrackFromCustomPlaylist(activeDestination.playlistId, track)
                                    },
                                    onAddTrackToCustomPlaylist = viewModel::addTrackToCustomPlaylist,
                                    onCreateCustomPlaylistWithTrack = { name, coverUri, gradientIndex, track ->
                                        viewModel.createCustomPlaylist(
                                            name = name,
                                            pickedCoverUri = coverUri,
                                            gradientIndex = gradientIndex,
                                            initialTrack = track,
                                        )
                                    },
                                    isTrackCached = viewModel::isLibraryTrackCached,
                                    onRemoveTrackFromCache = { track ->
                                        viewModel.removeSongFromCache(track.videoId, track.sourceUrl)
                                    },
                                    onLoadSongAbout = viewModel::loadSongAbout,
                                    bottomPadding = dockBottomReserve,
                                )
                            }

                            AnsimuzDestination.Downloads ->
                                LibraryPlaceholderSubScreen(
                                    title = "Downloads",
                                    emptyTitle = "No downloads yet",
                                    emptySubtitle = "Downloaded songs and albums will appear here.",
                                    onBack = { navigator.popBackStack() },
                                    bottomPadding = dockBottomReserve,
                                )

                            AnsimuzDestination.LocalMusic ->
                                LibraryPlaceholderSubScreen(
                                    title = "Local Music",
                                    emptyTitle = "No local audio files",
                                    emptySubtitle = "Local music from your device storage will appear here.",
                                    onBack = { navigator.popBackStack() },
                                    bottomPadding = dockBottomReserve,
                                )

                            AnsimuzDestination.Search ->
                                SearchScreen(
                                    state = viewModel.searchState,
                                    onQueryChange = viewModel::onSearchQueryChanged,
                                    onSubmit = viewModel::submitSearch,
                                    onProviderChange = viewModel::onSearchProviderChanged,
                                    onPlayResult = { result ->
                                        viewModel.playSearchResultFromSearch(result, viewModel.searchState.results)
                                    },
                                    onOpenArtist = { artistId ->
                                        viewModel.recordSearchArtistSelection(artistId)
                                        navigator.navigate(AnsimuzDestination.Artist(artistId))
                                    },
                                    onOpenAlbum = { albumId ->
                                        viewModel.recordSearchAlbumSelection(albumId)
                                        navigator.navigate(AnsimuzDestination.Album(albumId))
                                    },
                                    onQueueResult = viewModel::addSearchResultToQueue,
                                    onPlayNextResult = viewModel::playSearchResultNext,
                                    onPlayHistoryItem = viewModel::playSearchHistoryEntry,
                                    onOpenHistoryArtist = { entry ->
                                        entry.providerId?.takeIf { it.isNotBlank() }?.let { artistId ->
                                            viewModel.bumpSearchHistoryEntry(entry)
                                            navigator.navigate(AnsimuzDestination.Artist(artistId))
                                        }
                                    },
                                    onOpenHistoryAlbum = { entry ->
                                        entry.providerId?.takeIf { it.isNotBlank() }?.let { albumId ->
                                            viewModel.bumpSearchHistoryEntry(entry)
                                            navigator.navigate(AnsimuzDestination.Album(albumId))
                                        }
                                    },
                                    onRemoveHistoryItem = viewModel::removeSearchHistoryEntry,
                                    isResultLiked = viewModel::isSearchResultLiked,
                                    onToggleResultLike = viewModel::toggleSearchResultLike,
                                    isResultCached = viewModel::isSearchResultCached,
                                    onRemoveResultFromCache = { result ->
                                        viewModel.removeSongFromCache(result.providerId, result.sourceUrl)
                                    },
                                    customPlaylists = viewModel.libraryState.customPlaylists,
                                    onAddResultToCustomPlaylist = { playlist, result ->
                                        viewModel.addTrackToCustomPlaylist(playlist, viewModel.toLibraryTrack(result))
                                    },
                                    onCreateCustomPlaylistWithResult = { name, coverUri, gradientIndex, result ->
                                        viewModel.createCustomPlaylist(
                                            name = name,
                                            pickedCoverUri = coverUri,
                                            gradientIndex = gradientIndex,
                                            initialTrack = viewModel.toLibraryTrack(result),
                                        )
                                    },
                                    onLoadSongAbout = viewModel::loadSongAbout,
                                    focusRequestSignal = searchFocusRequestId,
                                    onFocusRequestConsumed = { searchFocusRequestId = 0 },
                                    bottomPadding = dockBottomReserve,
                                )

                            AnsimuzDestination.Settings ->
                                SettingsScreen(
                                    onBack = { navigator.popBackStack() },
                                    audioQualityPreference = viewModel.settingsState.audioQualityPreference,
                                    onSelectAudioQuality = viewModel::setAudioQualityPreference,
                                    onOpenAppearance = { navigator.navigate(AnsimuzDestination.SettingsAppearance) },
                                    onOpenPlaybackService = {
                                        navigator.navigate(
                                            AnsimuzDestination.SettingsPlaybackService,
                                        )
                                    },
                                    onOpenResolverBackend = {
                                        navigator.navigate(
                                            AnsimuzDestination.SettingsResolverBackend,
                                        )
                                    },
                                    onOpenTasteProfile = {
                                        navigator.navigate(AnsimuzDestination.SettingsTaste)
                                    },
                                    bottomPadding = dockBottomReserve,
                                )

                            AnsimuzDestination.SettingsAppearance ->
                                SettingsAppearanceScreen(
                                    state = viewModel.settingsState,
                                    onBack = { navigator.popBackStack() },
                                    onSelectTheme = viewModel::setThemePreference,
                                    bottomPadding = dockBottomReserve,
                                )

                            AnsimuzDestination.SettingsPlaybackService ->
                                SettingsPlaybackServiceScreen(
                                    connectionState = viewModel.connectionState,
                                    playback = viewModel.playbackSnapshot,
                                    onBack = { navigator.popBackStack() },
                                    onReconnect = viewModel::reconnectService,
                                    bottomPadding = dockBottomReserve,
                                )

                            AnsimuzDestination.SettingsResolverBackend ->
                                SettingsResolverBackendScreen(
                                    state = viewModel.settingsState,
                                    onBack = { navigator.popBackStack() },
                                    onRefreshStatus = viewModel::refreshResolverStatus,
                                    bottomPadding = dockBottomReserve,
                                )

                            AnsimuzDestination.TasteSetup ->
                                TasteSetupScreen(
                                    state = viewModel.tasteState,
                                    pickerState = viewModel.tastePickerState,
                                    editing = false,
                                    onExit = { navigator.popBackStack() },
                                    onSkip = {
                                        viewModel.skipTasteSetup {
                                            if (navigator.currentDestination == AnsimuzDestination.TasteSetup) {
                                                navigator.popBackStack()
                                            }
                                        }
                                    },
                                    onLoadPicker = viewModel::ensureTastePickerLoaded,
                                    onArtistQueryChanged = viewModel::onTasteArtistQueryChanged,
                                    onRetryArtistSearch = viewModel::retryTasteArtistSearch,
                                    onClearError = viewModel::clearTasteSaveError,
                                    onSave = { selection ->
                                        viewModel.saveTasteSelection(selection, fromSettings = false) {
                                            if (navigator.currentDestination == AnsimuzDestination.TasteSetup) {
                                                navigator.popBackStack()
                                            }
                                        }
                                    },
                                    modifier = Modifier.navigationBarsPadding(),
                                )

                            AnsimuzDestination.SettingsTaste ->
                                TasteSetupScreen(
                                    state = viewModel.tasteState,
                                    pickerState = viewModel.tastePickerState,
                                    editing = true,
                                    onExit = { navigator.popBackStack() },
                                    onSkip = { navigator.popBackStack() },
                                    onLoadPicker = viewModel::ensureTastePickerLoaded,
                                    onArtistQueryChanged = viewModel::onTasteArtistQueryChanged,
                                    onRetryArtistSearch = viewModel::retryTasteArtistSearch,
                                    onClearError = viewModel::clearTasteSaveError,
                                    onSave = { selection ->
                                        viewModel.saveTasteSelection(selection, fromSettings = true) {
                                            if (navigator.currentDestination == AnsimuzDestination.SettingsTaste) {
                                                navigator.popBackStack()
                                            }
                                        }
                                    },
                                    modifier = Modifier.navigationBarsPadding(),
                                )

                            AnsimuzDestination.Queue ->
                                QueueScreen(
                                    queue = viewModel.queueSnapshot,
                                    playback = viewModel.playbackSnapshot,
                                    onBack = { navigator.popBackStack() },
                                    onSkipTo = viewModel::skipToQueueEntry,
                                    onMove = viewModel::moveQueueEntry,
                                    onRemove = viewModel::removeQueueEntry,
                                    onClear = viewModel::clearQueue,
                                    onToggleShuffle = viewModel::toggleShuffle,
                                    onCycleRepeat = viewModel::cycleRepeatMode,
                                    bottomPadding = dockBottomReserve,
                                )

                            is AnsimuzDestination.Artist ->
                                ArtistScreen(
                                    state = viewModel.artistState,
                                    onBack = { navigator.popBackStack() },
                                    onRetry = { viewModel.loadArtist(activeDestination.artistId, force = true) },
                                    onPlayTrack = { track ->
                                        viewModel.playCatalogTrack(
                                            track,
                                            viewModel.artistState.artist
                                                ?.topTracks
                                                .orEmpty(),
                                        )
                                    },
                                    onQueueTrack = viewModel::addCatalogTrackToQueue,
                                    onPlayNextTrack = viewModel::playCatalogTrackNext,
                                    isTrackLiked = viewModel::isCatalogTrackLiked,
                                    onToggleTrackLike = viewModel::toggleCatalogTrackLike,
                                    isTrackCached = viewModel::isCatalogTrackCached,
                                    onRemoveTrackFromCache = { track ->
                                        viewModel.removeSongFromCache(track.providerId, track.sourceUrl)
                                    },
                                    customPlaylists = viewModel.libraryState.customPlaylists,
                                    onAddTrackToCustomPlaylist = { playlist, track ->
                                        viewModel.addTrackToCustomPlaylist(playlist, viewModel.toLibraryTrack(track))
                                    },
                                    onCreateCustomPlaylistWithTrack = { name, coverUri, gradientIndex, track ->
                                        viewModel.createCustomPlaylist(
                                            name = name,
                                            pickedCoverUri = coverUri,
                                            gradientIndex = gradientIndex,
                                            initialTrack = viewModel.toLibraryTrack(track),
                                        )
                                    },
                                    onOpenAlbum = { albumId -> navigator.navigate(AnsimuzDestination.Album(albumId)) },
                                    onLoadAllReleases = viewModel::loadAllArtistReleases,
                                    onLoadSongAbout = viewModel::loadSongAbout,
                                    bottomPadding = dockBottomReserve,
                                )

                            is AnsimuzDestination.Album ->
                                AlbumScreen(
                                    state = viewModel.albumState,
                                    onBack = { navigator.popBackStack() },
                                    onRetry = { viewModel.loadAlbum(activeDestination.albumId, force = true) },
                                    onOpenArtist = { artistId ->
                                        navigator.navigate(AnsimuzDestination.Artist(artistId))
                                    },
                                    onOpenArtistRef = { artist ->
                                        viewModel.openArtistRef(artist) { artistId ->
                                            navigator.navigate(AnsimuzDestination.Artist(artistId))
                                        }
                                    },
                                    onViewTrackArtists = { track ->
                                        viewModel.openTrackArtists(track.artists) { artistId ->
                                            navigator.navigate(AnsimuzDestination.Artist(artistId))
                                        }
                                    },
                                    onPlayAlbum = viewModel::playAlbum,
                                    onAddAlbumToQueue = viewModel::addAlbumToQueue,
                                    onQueueTrack = { track ->
                                        viewModel.addCatalogTrackToQueue(
                                            track,
                                            contextType = PlaybackContextType.ALBUM,
                                            sourceId = activeDestination.albumId,
                                        )
                                    },
                                    onPlayNextTrack = { track ->
                                        viewModel.playCatalogTrackNext(
                                            track,
                                            contextType = PlaybackContextType.ALBUM,
                                            sourceId = activeDestination.albumId,
                                        )
                                    },
                                    isTrackLiked = viewModel::isCatalogTrackLiked,
                                    onToggleTrackLike = viewModel::toggleCatalogTrackLike,
                                    isTrackCached = viewModel::isCatalogTrackCached,
                                    onRemoveTrackFromCache = { track ->
                                        viewModel.removeSongFromCache(track.providerId, track.sourceUrl)
                                    },
                                    isAlbumLiked = viewModel::isAlbumLiked,
                                    onToggleAlbumLike = viewModel::toggleAlbumLike,
                                    customPlaylists = viewModel.libraryState.customPlaylists,
                                    onAddTrackToCustomPlaylist = { playlist, track ->
                                        viewModel.addTrackToCustomPlaylist(playlist, viewModel.toLibraryTrack(track))
                                    },
                                    onCreateCustomPlaylistWithTrack = { name, coverUri, gradientIndex, track ->
                                        viewModel.createCustomPlaylist(
                                            name = name,
                                            pickedCoverUri = coverUri,
                                            gradientIndex = gradientIndex,
                                            initialTrack = viewModel.toLibraryTrack(track),
                                        )
                                    },
                                    onLoadSongAbout = viewModel::loadSongAbout,
                                    bottomPadding = dockBottomReserve,
                                )

                            is AnsimuzDestination.Playlist ->
                                PlaylistScreen(
                                    state = viewModel.playlistState,
                                    onBack = { navigator.popBackStack() },
                                    onRetry = { viewModel.loadPlaylist(activeDestination.playlistId, force = true) },
                                    onLoadMore = viewModel::loadMorePlaylistTracks,
                                    onPlayPlaylist = viewModel::playPlaylist,
                                    onAddPlaylistToQueue = viewModel::addPlaylistToQueue,
                                    onQueueTrack = { track ->
                                        viewModel.addCatalogTrackToQueue(
                                            track,
                                            contextType = PlaybackContextType.PLAYLIST,
                                            sourceId = activeDestination.playlistId,
                                        )
                                    },
                                    onPlayNextTrack = { track ->
                                        viewModel.playCatalogTrackNext(
                                            track,
                                            contextType = PlaybackContextType.PLAYLIST,
                                            sourceId = activeDestination.playlistId,
                                        )
                                    },
                                    isTrackLiked = viewModel::isCatalogTrackLiked,
                                    onToggleTrackLike = viewModel::toggleCatalogTrackLike,
                                    isTrackCached = viewModel::isCatalogTrackCached,
                                    onRemoveTrackFromCache = { track ->
                                        viewModel.removeSongFromCache(track.providerId, track.sourceUrl)
                                    },
                                    isPlaylistLiked = viewModel::isPlaylistLiked,
                                    onTogglePlaylistLike = viewModel::togglePlaylistLike,
                                    customPlaylists = viewModel.libraryState.customPlaylists,
                                    onAddTrackToCustomPlaylist = { playlist, track ->
                                        viewModel.addTrackToCustomPlaylist(playlist, viewModel.toLibraryTrack(track))
                                    },
                                    onCreateCustomPlaylistWithTrack = { name, coverUri, gradientIndex, track ->
                                        viewModel.createCustomPlaylist(
                                            name = name,
                                            pickedCoverUri = coverUri,
                                            gradientIndex = gradientIndex,
                                            initialTrack = viewModel.toLibraryTrack(track),
                                        )
                                    },
                                    onLoadSongAbout = viewModel::loadSongAbout,
                                    bottomPadding = dockBottomReserve,
                                )
                        }
                    }
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier =
                            Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp),
                    )
                }
            }

            // Isolated bottom dock host so playback/queue/scroll-reveal snapshots only recompose the dock.
            if (!hideBottomDock) {
                BottomDockHost(
                    viewModel = viewModel,
                    destination = destination,
                    scrollRevealSignal = { scrollRevealSignal.longValue },
                    fullPlayerTargetOpen = fullPlayerTargetOpen,
                    playerProgress = playerProgress,
                    reducedMotion = reducedMotion,
                    miniBoundsRef = miniBoundsRef,
                    positionProvider = positionProvider,
                    onSelectTab = { tab ->
                        if (
                            tab == AnsimuzDestination.Search &&
                            navigator.currentDestination == AnsimuzDestination.Search
                        ) {
                            searchFocusRequestId++
                        } else {
                            searchFocusRequestId = 0
                            navigator.selectTopTab(tab)
                        }
                    },
                    onOpenFullPlayer = { animatePlayerTo(true) },
                    onPlayerDragDelta = ::onPlayerDragDelta,
                    onPlayerDragEnd = ::onPlayerDragEnd,
                )
            }
        }

        // Isolated player overlay & shared-artwork morph host so playback ticks and sheet
        // transitions never recompose navigation screens beneath.
        FullPlayerOverlay(
            viewModel = viewModel,
            fullPlayerTargetOpen = fullPlayerTargetOpen,
            playerProgress = playerProgress,
            reducedMotion = reducedMotion,
            containerWidthPxProvider = { containerWidthPxState.floatValue },
            containerHeightPxProvider = { containerHeightPxState.floatValue },
            miniBoundsRef = miniBoundsRef,
            heroBoundsRef = heroBoundsRef,
            positionProvider = positionProvider,
            onDismiss = { animatePlayerTo(false) },
            onOpenQueue = {
                animatePlayerTo(false)
                navigator.navigate(AnsimuzDestination.Queue)
            },
            onOpenArtistPage = { artistId ->
                if (fullPlayerTargetOpen) {
                    animatePlayerTo(false)
                }
                navigator.navigate(AnsimuzDestination.Artist(artistId))
            },
            onDragDelta = ::onPlayerDragDelta,
            onDragEnd = ::onPlayerDragEnd,
        )

        val currentTrackId = viewModel.queueSnapshot.currentEntry?.queueId
        LaunchedEffect(currentTrackId) {
            viewModel.dismissArtistPicker()
        }

        viewModel.artistPickerState?.let { picker ->
            ArtistPickerDialog(
                artists = picker.artists,
                onSelectArtist = { artist ->
                    viewModel.openArtistRef(artist) { artistId ->
                        if (fullPlayerTargetOpen) {
                            animatePlayerTo(false)
                        }
                        navigator.navigate(AnsimuzDestination.Artist(artistId))
                    }
                },
                onDismiss = viewModel::dismissArtistPicker,
            )
        }
    }
}

@Composable
private fun StatusBarAppearanceEffect(
    themeIsDark: Boolean,
    playerProgress: Animatable<Float, *>,
) {
    val view = LocalView.current
    val playerCoversStatusBar by remember {
        derivedStateOf { playerProgress.value > 0.55f }
    }
    val lightStatusBars = !themeIsDark && !playerCoversStatusBar
    val lastApplied = remember { arrayOfNulls<Boolean>(1) }
    SideEffect {
        if (lastApplied[0] != lightStatusBars) {
            lastApplied[0] = lightStatusBars
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = lightStatusBars
            controller.isAppearanceLightNavigationBars = false
        }
    }
}

@Composable
private fun TasteSetupGate(viewModel: AnsimuzAppViewModel) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding(),
    ) {
        TasteSetupScreen(
            state = viewModel.tasteState,
            pickerState = viewModel.tastePickerState,
            editing = false,
            allowExitFromFirstStep = false,
            onExit = {},
            onSkip = {},
            onLoadPicker = viewModel::ensureTastePickerLoaded,
            onArtistQueryChanged = viewModel::onTasteArtistQueryChanged,
            onRetryArtistSearch = viewModel::retryTasteArtistSearch,
            onClearError = viewModel::clearTasteSaveError,
            onSave = { selection ->
                viewModel.saveTasteSelection(selection, fromSettings = false)
            },
        )
    }
}

@Composable
private fun SnackbarObserverEffect(
    viewModel: AnsimuzAppViewModel,
    snackbarHostState: SnackbarHostState,
) {
    val snackbarMsg = viewModel.snackbarMessage
    LaunchedEffect(snackbarMsg) {
        if (!snackbarMsg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(snackbarMsg)
            viewModel.consumeSnackbar()
        }
    }
}

@Composable
private fun BottomDockHost(
    viewModel: AnsimuzAppViewModel,
    destination: AnsimuzDestination,
    scrollRevealSignal: () -> Long,
    fullPlayerTargetOpen: Boolean,
    playerProgress: Animatable<Float, *>,
    reducedMotion: Boolean,
    miniBoundsRef: BoundsRef,
    positionProvider: () -> Long,
    onSelectTab: (AnsimuzDestination) -> Unit,
    onOpenFullPlayer: () -> Unit,
    onPlayerDragDelta: (Float) -> Unit,
    onPlayerDragEnd: (Float) -> Unit,
) {
    val playback = viewModel.playbackSnapshot
    val queue = viewModel.queueSnapshot
    val hasActiveTrack = queue.currentEntry != null || playback.activeStream != null || queue.isResolving
    val isPlaybackActive = isBottomDockPlaybackActive(playback = playback, queue = queue)
    val isPlayerActive by remember {
        derivedStateOf { fullPlayerTargetOpen || playerProgress.value > PLAYER_OPEN_THRESHOLD }
    }
    val isPlayerSettledClosed by remember {
        derivedStateOf { !fullPlayerTargetOpen && playerProgress.value <= PLAYER_CLOSED_THRESHOLD }
    }

    var navbarRevealedByScroll by remember { mutableStateOf(!isPlaybackActive) }
    val signal = scrollRevealSignal()
    var lastHandledSignal by remember { mutableLongStateOf(0L) }
    LaunchedEffect(signal) {
        if (signal != lastHandledSignal) {
            lastHandledSignal = signal
            navbarRevealedByScroll = true
        }
    }

    LaunchedEffect(signal, navbarRevealedByScroll, isPlaybackActive, isPlayerSettledClosed) {
        if (isPlaybackActive && isPlayerSettledClosed && navbarRevealedByScroll) {
            delay(NAVBAR_IDLE_HIDE_DELAY_MS)
            navbarRevealedByScroll = false
        }
    }

    LaunchedEffect(isPlaybackActive, isPlayerActive) {
        navbarRevealedByScroll = !isPlaybackActive
    }

    val artworkAlphaProvider: () -> Float =
        remember(reducedMotion, miniBoundsRef) {
            {
                val p = playerProgress.value
                val morphing =
                    !reducedMotion &&
                        miniBoundsRef.rect != null &&
                        p > PLAYER_CLOSED_THRESHOLD &&
                        p < 0.998f
                if (morphing) 0f else 1f
            }
        }

    MorphingBottomDock(
        modifier =
            Modifier.graphicsLayer {
                val p = playerProgress.value.coerceIn(0f, 1f)
                alpha = (1f - p * 2.2f).coerceIn(0f, 1f)
                translationY = p * MINI_DOCK_HIDE_TRANSLATION_Y_PX
            },
        currentDestination = destination,
        hasActiveTrack = hasActiveTrack,
        navbarVisible = navbarRevealedByScroll,
        activeEntry = queue.currentEntry,
        playback = playback,
        livePositionMs = 0L,
        isResolving = queue.isResolving,
        onSelectTab = onSelectTab,
        onOpenFullPlayer = onOpenFullPlayer,
        onTogglePlayPause = viewModel::togglePlayPause,
        onNext = viewModel::next,
        onPlayerDragDelta = onPlayerDragDelta,
        onPlayerDragEnd = onPlayerDragEnd,
        artworkAlpha = 1f,
        artworkAlphaProvider = artworkAlphaProvider,
        positionProvider = positionProvider,
        onArtworkBoundsChanged = { rect ->
            computeNormalizedMiniArtworkRect(
                reportedBounds = rect,
                playerProgress = playerProgress.value,
            )?.let { miniBoundsRef.rect = it }
        },
    )
}

internal fun isBottomDockPlaybackActive(
    playback: PlaybackSnapshot,
    queue: QueueSnapshot,
): Boolean {
    val bufferingActive =
        playback.playWhenReady && (queue.isResolving || playback.state == PlaybackState.BUFFERING)
    return playback.isPlaying || bufferingActive
}

internal fun computeNormalizedMiniArtworkRect(
    reportedBounds: Rect,
    playerProgress: Float,
    dockHideTranslationYPx: Float = MINI_DOCK_HIDE_TRANSLATION_Y_PX,
): Rect? {
    if (reportedBounds.width <= 0f || reportedBounds.height <= 0f) return null
    val offsetY = playerProgress.coerceIn(0f, 1f) * dockHideTranslationYPx
    return if (offsetY == 0f) reportedBounds else reportedBounds.translate(0f, -offsetY)
}

@Composable
private fun FullPlayerOverlay(
    viewModel: AnsimuzAppViewModel,
    fullPlayerTargetOpen: Boolean,
    playerProgress: Animatable<Float, *>,
    reducedMotion: Boolean,
    containerWidthPxProvider: () -> Float,
    containerHeightPxProvider: () -> Float,
    miniBoundsRef: BoundsRef,
    heroBoundsRef: BoundsRef,
    positionProvider: () -> Long,
    onDismiss: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenArtistPage: (String) -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
) {
    val isPlayerRendered by remember {
        derivedStateOf { fullPlayerTargetOpen || playerProgress.value > 0.001f }
    }
    val playback = viewModel.playbackSnapshot
    val queue = viewModel.queueSnapshot
    val hasActiveTrack = queue.currentEntry != null || playback.activeStream != null || queue.isResolving
    var retainWarmPlayer by remember { mutableStateOf(false) }
    LaunchedEffect(isPlayerRendered, hasActiveTrack) {
        if (isPlayerRendered && hasActiveTrack) {
            retainWarmPlayer = true
        } else if (!hasActiveTrack) {
            retainWarmPlayer = false
        }
    }
    if (!isPlayerRendered && !retainWarmPlayer) return

    val density = LocalDensity.current
    val navBottomPx =
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding().let {
            with(density) { it.toPx() }
        }
    val controlsHeightDp = if (playback.state == PlaybackState.ERROR && playback.lastError != null) 258.dp else 212.dp
    val nonHeroPx = with(density) { (controlsHeightDp + 68.dp + 20.dp).toPx() } + navBottomPx
    val minHeroPx = with(density) { 180.dp.toPx() }

    val hideHeroProvider: () -> Boolean =
        remember(reducedMotion, miniBoundsRef) {
            {
                val p = playerProgress.value
                !reducedMotion &&
                    isPlayerRendered &&
                    miniBoundsRef.rect != null &&
                    p > 0.002f &&
                    p < 0.998f
            }
        }
    val morphStartShape = remember { RoundedCornerShape(12.dp) }
    val morphEndShape =
        remember {
            RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = 40.dp, bottomEnd = 40.dp)
        }

    // Backdrop scrim + player container stay placed only while open/morphing (`isPlayerRendered`).
    // When dismissed back to mini-player with an active track, `FullPlayerScreen` stays warm in
    // the slot table inside an unplaced `Layout` with cleared semantics so reopens skip re-inflation.
    if (isPlayerRendered) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val rawP = playerProgress.value.coerceIn(0f, 1f)
                        alpha = (rawP * 0.72f).coerceIn(0f, 0.72f)
                    }.background(Color.Black),
        )
    }

    Layout(
        modifier =
            if (isPlayerRendered) {
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val rawP = playerProgress.value.coerceIn(0f, 1f)
                        val easedP = rawP * rawP * (3f - 2f * rawP)
                        val hasBounds = !reducedMotion && miniBoundsRef.rect != null
                        val heightPx = containerHeightPxProvider()
                        if (hasBounds) {
                            translationY = (1f - easedP) * (heightPx * 0.14f)
                            alpha = ((rawP - 0.08f) / 0.75f).coerceIn(0f, 1f)
                        } else {
                            translationY = (1f - easedP) * (heightPx * 0.88f)
                            val scale = 0.94f + 0.06f * easedP
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            alpha = (rawP * 2.4f).coerceIn(0f, 1f)
                        }
                    }
            } else {
                Modifier.clearAndSetSemantics {}
            },
        content = {
            FullPlayerScreen(
                playback = playback,
                queue = queue,
                livePositionMs = 0L,
                positionProvider = positionProvider,
                isPlayerVisible = isPlayerRendered,
                onDismiss = onDismiss,
                onTogglePlayPause = viewModel::togglePlayPause,
                onPrevious = viewModel::previous,
                onNext = viewModel::next,
                onSeekTo = viewModel::seekTo,
                onToggleShuffle = viewModel::toggleShuffle,
                onCycleRepeat = viewModel::cycleRepeatMode,
                onOpenQueue = onOpenQueue,
                onPlayQueueEntry = viewModel::skipToQueueEntry,
                onRemoveQueueEntry = viewModel::removeQueueEntry,
                onMoveQueueEntry = viewModel::moveQueueEntry,
                onClearQueue = viewModel::clearQueue,
                onRetryCurrent = { viewModel.playbackController.playCurrentQueueEntry() },
                onDragDelta = onDragDelta,
                onDragEnd = onDragEnd,
                hideHeroArtwork = false,
                hideHeroArtworkProvider = hideHeroProvider,
                onHeroArtworkBoundsChanged = { heroBoundsRef.rect = it },
                isCurrentLiked = viewModel.isQueueEntryLiked(queue.currentEntry),
                onToggleLike = { viewModel.toggleQueueEntryLike(queue.currentEntry) },
                isCurrentCached = { viewModel.isQueueEntryCached(queue.currentEntry) },
                onRemoveCurrentFromCache = {
                    val current = queue.currentEntry
                    viewModel.removeSongFromCache(current?.mediaId, current?.sourceUrl)
                },
                onArtistClick = {
                    viewModel.openPlayerArtist(
                        entry = queue.currentEntry,
                        fallbackArtistText = queue.currentEntry?.artist.orEmpty(),
                        onNavigateToArtist = onOpenArtistPage,
                    )
                },
                onLoadSongAbout = viewModel::loadSongAbout,
            )
        },
    ) { measurables, constraints ->
        if (!isPlayerRendered) {
            layout(0, 0) {}
        } else {
            val placeable = measurables[0].measure(constraints)
            layout(placeable.width, placeable.height) {
                placeable.placeRelative(0, 0)
            }
        }
    }

    // Single shared-element zooming song artwork flying between Mini-Player <-> Full Player.
    // Always composed inside `FullPlayerOverlay` with `layout(0, 0)` outside active morph frames
    // so zero backwards writes or shell recompositions occur on frame 1 or settled frames.
    if (isPlayerRendered) {
        Box(
            modifier =
                Modifier
                    .layout { measurable, constraints ->
                        val rawP = playerProgress.value.coerceIn(0f, 1f)
                        val startRect = miniBoundsRef.rect
                        if (reducedMotion || startRect == null || rawP <= 0.002f || rawP >= 0.998f) {
                            return@layout layout(0, 0) {}
                        }
                        val endRect =
                            heroBoundsRef.rect ?: Rect(
                                left = 0f,
                                top = 0f,
                                right = containerWidthPxProvider().coerceAtLeast(1f),
                                bottom = (containerHeightPxProvider() - nonHeroPx).coerceAtLeast(minHeroPx),
                            )
                        val startW = startRect.width.coerceAtLeast(1f)
                        val startH = startRect.height.coerceAtLeast(1f)
                        val endW = endRect.width.coerceAtLeast(1f)
                        val endH = endRect.height.coerceAtLeast(1f)
                        val easedP = rawP * rawP * (3f - 2f * rawP)
                        val curW = (startW + (endW - startW) * easedP).roundToInt().coerceAtLeast(1)
                        val curH = (startH + (endH - startH) * easedP).roundToInt().coerceAtLeast(1)
                        val curX = (startRect.left + (endRect.left - startRect.left) * easedP).roundToInt()
                        val curY = (startRect.top + (endRect.top - startRect.top) * easedP).roundToInt()
                        val placeable = measurable.measure(Constraints.fixed(curW, curH))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            placeable.place(curX, curY)
                        }
                    }.graphicsLayer {
                        val rawP = playerProgress.value.coerceIn(0f, 1f)
                        shape =
                            when {
                                rawP <= 0.002f -> morphStartShape
                                rawP >= 0.998f -> morphEndShape
                                else -> {
                                    val easedP = rawP * rawP * (3f - 2f * rawP)
                                    val topCorner = lerp(12.dp, 0.dp, easedP)
                                    val bottomCorner = lerp(12.dp, 40.dp, easedP)
                                    RoundedCornerShape(
                                        topStart = topCorner,
                                        topEnd = topCorner,
                                        bottomStart = bottomCorner,
                                        bottomEnd = bottomCorner,
                                    )
                                }
                            }
                        clip = true
                    },
        ) {
            AnsimuzArtwork(
                url = queue.currentEntry?.artworkUri?.takeIf { it.startsWith("https://", ignoreCase = true) },
                contentDescription = null,
                sizeTier = ArtworkSizeTier.HERO,
                shape = RectangleShape,
                placeholderIconSize = 64.dp,
                crossfade = false,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
