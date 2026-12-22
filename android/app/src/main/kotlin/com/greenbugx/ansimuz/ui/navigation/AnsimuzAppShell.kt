package com.greenbugx.ansimuz.ui.navigation

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.greenbugx.ansimuz.ui.components.MorphingBottomDock
import com.greenbugx.ansimuz.ui.screens.AlbumScreen
import com.greenbugx.ansimuz.ui.screens.ArtistScreen
import com.greenbugx.ansimuz.ui.screens.FullPlayerScreen
import com.greenbugx.ansimuz.ui.screens.HomeScreen
import com.greenbugx.ansimuz.ui.screens.PlaylistScreen
import com.greenbugx.ansimuz.ui.screens.QueueScreen
import com.greenbugx.ansimuz.ui.screens.SearchScreen
import com.greenbugx.ansimuz.ui.screens.SettingsScreen
import com.greenbugx.ansimuz.ui.state.AnsimuzAppViewModel
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

private const val NAVBAR_IDLE_HIDE_DELAY_MS = 2_600L
private const val SWIPE_REVEAL_MIN_FACTOR = 1.4f
private const val PLAYER_FLING_VELOCITY_THRESHOLD = 650f

@Composable
fun AnsimuzAppShell(
    viewModel: AnsimuzAppViewModel,
    navigator: AnsimuzNavigator = rememberAnsimuzNavigator(),
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()

    var fullPlayerTargetOpen by rememberSaveable { mutableStateOf(false) }
    val playerProgress = remember { Animatable(if (fullPlayerTargetOpen) 1f else 0f) }
    var containerHeightPx by remember { mutableFloatStateOf(1f) }
    val isPlayerRendered by remember {
        derivedStateOf { fullPlayerTargetOpen || playerProgress.value > 0.001f }
    }
    val playerCoversStatusBar by remember {
        derivedStateOf { playerProgress.value > 0.55f }
    }

    fun animatePlayerTo(open: Boolean) {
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
        if (containerHeightPx <= 1f) return
        val deltaProgress = -dragDeltaY / containerHeightPx
        val next = (playerProgress.value + deltaProgress).coerceIn(0f, 1f)
        scope.launch { playerProgress.snapTo(next) }
    }

    fun onPlayerDragEnd(velocityY: Float) {
        val shouldOpen = when {
            velocityY < -PLAYER_FLING_VELOCITY_THRESHOLD -> true
            velocityY > PLAYER_FLING_VELOCITY_THRESHOLD -> false
            else -> playerProgress.value > 0.35f
        }
        animatePlayerTo(shouldOpen)
    }

    // Keep status bar icons matched to whether the dark full player or app theme is visible.
    val view = LocalView.current
    val themeIsDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !themeIsDark && !playerCoversStatusBar
        controller.isAppearanceLightNavigationBars = false
    }

    // Morphing navbar visibility: hidden while idle when a track is active,
    // revealed only on actual scroll/movement, then auto-hidden after delay.
    var navbarRevealedByScroll by remember { mutableStateOf(false) }
    var lastScrollSignal by remember { mutableLongStateOf(0L) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onAppForegroundChanged(true)
                Lifecycle.Event.ON_STOP -> viewModel.onAppForegroundChanged(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val playback = viewModel.playbackSnapshot
    val queue = viewModel.queueSnapshot
    val hasActiveTrack = queue.currentEntry != null || playback.activeStream != null || queue.isResolving

    // Shared-element bounds for the zooming song art between Mini-Player <-> Full Player.
    var miniArtworkBounds by remember { mutableStateOf<Rect?>(null) }
    var heroArtworkBounds by remember { mutableStateOf<Rect?>(null) }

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

    // Show snackbar messages concisely.
    val snackbarMsg = viewModel.snackbarMessage
    LaunchedEffect(snackbarMsg) {
        if (!snackbarMsg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(snackbarMsg)
            viewModel.consumeSnackbar()
        }
    }

    // Auto-hide navbar after idle period once scrolling stops.
    LaunchedEffect(lastScrollSignal, hasActiveTrack) {
        if (hasActiveTrack && navbarRevealedByScroll) {
            delay(NAVBAR_IDLE_HIDE_DELAY_MS)
            navbarRevealedByScroll = false
        }
    }

    // Hide navbar automatically as soon as playback starts/becomes active.
    LaunchedEffect(hasActiveTrack) {
        if (hasActiveTrack) {
            navbarRevealedByScroll = false
        }
    }

    // Reveal the navbar on ANY actual finger swipe/drag anywhere on the active screen
    // (works even on empty Search / short Settings screens with nothing scrollable),
    // while strictly ignoring plain taps.
    val swipeRevealModifier = Modifier.pointerInput(Unit) {
        val minSwipePx = (viewConfiguration.touchSlop * SWIPE_REVEAL_MIN_FACTOR).coerceAtLeast(24f)
        awaitEachGesture {
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            var revealedThisGesture = false
            while (true) {
                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                val distance = hypot(
                    change.position.x - down.position.x,
                    change.position.y - down.position.y,
                )
                if (!revealedThisGesture && distance >= minSwipePx && playerProgress.value < 0.1f) {
                    revealedThisGesture = true
                    navbarRevealedByScroll = true
                    lastScrollSignal += 1L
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onSizeChanged { size ->
                if (size.height > 0) containerHeightPx = size.height.toFloat()
            },
    ) {
        val sharedMorphActive by remember {
            derivedStateOf {
                !reducedMotion &&
                    isPlayerRendered &&
                    miniArtworkBounds != null &&
                    heroArtworkBounds != null &&
                    playerProgress.value > 0.002f &&
                    playerProgress.value < 0.998f
            }
        }
        val artworkAlphaProvider: () -> Float = remember {
            {
                val p = playerProgress.value
                val morphing = !reducedMotion &&
                    isPlayerRendered &&
                    miniArtworkBounds != null &&
                    heroArtworkBounds != null &&
                    p > 0.002f &&
                    p < 0.998f
                if (morphing) 0f else 1f
            }
        }
        val hideHeroProvider: () -> Boolean = remember {
            {
                val p = playerProgress.value
                !reducedMotion &&
                    isPlayerRendered &&
                    miniArtworkBounds != null &&
                    heroArtworkBounds != null &&
                    p > 0.002f &&
                    p < 0.998f
            }
        }
        val positionProvider: () -> Long = remember(viewModel) { { viewModel.livePositionMs } }

        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .then(swipeRevealModifier),
            ) {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = playerProgress.value.coerceIn(0f, 1f)
                            val scale = 1f - 0.055f * p
                            scaleX = scale
                            scaleY = scale
                            alpha = 1f - 0.35f * p
                        },
                ) { _ ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding(),
                    ) {
                        when (destination) {
                            AnsimuzDestination.Home -> HomeScreen(
                                state = viewModel.homeState,
                                onPlayTrack = viewModel::playSearchResult,
                                onQueueTrack = viewModel::addSearchResultToQueue,
                                onSelectMood = viewModel::selectHomeMood,
                                onOpenAlbum = { albumId -> navigator.navigate(AnsimuzDestination.Album(albumId)) },
                                onOpenPlaylist = { playlistId -> navigator.navigate(AnsimuzDestination.Playlist(playlistId)) },
                                onRefresh = { viewModel.loadHomeDiscovery(force = true) },
                                bottomPadding = dockBottomReserve,
                            )

                            AnsimuzDestination.Search -> SearchScreen(
                                state = viewModel.searchState,
                                onQueryChange = viewModel::onSearchQueryChanged,
                                onSubmit = viewModel::submitSearch,
                                onProviderChange = viewModel::onSearchProviderChanged,
                                onPlayResult = viewModel::playSearchResult,
                                onQueueResult = viewModel::addSearchResultToQueue,
                                bottomPadding = dockBottomReserve,
                            )

                            AnsimuzDestination.Settings -> SettingsScreen(
                                state = viewModel.settingsState,
                                connectionState = viewModel.connectionState,
                                playback = playback,
                                onSelectTheme = viewModel::setThemePreference,
                                onReconnect = viewModel::reconnectService,
                                onRefreshStatus = viewModel::refreshResolverStatus,
                                bottomPadding = dockBottomReserve,
                            )

                            AnsimuzDestination.Queue -> QueueScreen(
                                queue = queue,
                                playback = playback,
                                onBack = { navigator.popBackStack() },
                                onSkipTo = viewModel::skipToQueueEntry,
                                onMove = viewModel::moveQueueEntry,
                                onRemove = viewModel::removeQueueEntry,
                                onClear = viewModel::clearQueue,
                                onToggleShuffle = viewModel::toggleShuffle,
                                onCycleRepeat = viewModel::cycleRepeatMode,
                                bottomPadding = dockBottomReserve,
                            )

                            is AnsimuzDestination.Artist -> ArtistScreen(
                                state = viewModel.artistState,
                                onBack = { navigator.popBackStack() },
                                onRetry = { viewModel.loadArtist(destination.artistId, force = true) },
                                onPlayTrack = viewModel::playCatalogTrack,
                                onQueueTrack = viewModel::addCatalogTrackToQueue,
                                onOpenAlbum = { albumId -> navigator.navigate(AnsimuzDestination.Album(albumId)) },
                                onLoadAllReleases = viewModel::loadAllArtistReleases,
                                bottomPadding = dockBottomReserve,
                            )

                            is AnsimuzDestination.Album -> AlbumScreen(
                                state = viewModel.albumState,
                                onBack = { navigator.popBackStack() },
                                onRetry = { viewModel.loadAlbum(destination.albumId, force = true) },
                                onOpenArtist = { artistId -> navigator.navigate(AnsimuzDestination.Artist(artistId)) },
                                onPlayAlbum = viewModel::playAlbum,
                                onAddAlbumToQueue = viewModel::addAlbumToQueue,
                                onQueueTrack = viewModel::addCatalogTrackToQueue,
                                bottomPadding = dockBottomReserve,
                            )

                            is AnsimuzDestination.Playlist -> PlaylistScreen(
                                state = viewModel.playlistState,
                                onBack = { navigator.popBackStack() },
                                onRetry = { viewModel.loadPlaylist(destination.playlistId, force = true) },
                                onLoadMore = viewModel::loadMorePlaylistTracks,
                                onPlayPlaylist = viewModel::playPlaylist,
                                onAddPlaylistToQueue = viewModel::addPlaylistToQueue,
                                onQueueTrack = viewModel::addCatalogTrackToQueue,
                                bottomPadding = dockBottomReserve,
                            )
                        }
                    }
                }
            }

        // Persistent Material 3 bottom dock with live pull-up gesture support.
            MorphingBottomDock(
                modifier = Modifier.graphicsLayer {
                    val p = playerProgress.value.coerceIn(0f, 1f)
                    alpha = (1f - p * 2.2f).coerceIn(0f, 1f)
                    translationY = p * 28f
                },
                currentDestination = destination,
                hasActiveTrack = hasActiveTrack,
                navbarVisible = navbarRevealedByScroll,
                activeEntry = queue.currentEntry,
                playback = playback,
                livePositionMs = 0L,
                isResolving = queue.isResolving,
                onSelectTab = { tab -> navigator.selectTopTab(tab) },
                onOpenFullPlayer = { animatePlayerTo(true) },
                onTogglePlayPause = viewModel::togglePlayPause,
                onNext = viewModel::next,
                onPlayerDragDelta = ::onPlayerDragDelta,
                onPlayerDragEnd = ::onPlayerDragEnd,
                artworkAlpha = 1f,
                artworkAlphaProvider = artworkAlphaProvider,
                positionProvider = positionProvider,
                onArtworkBoundsChanged = { rect ->
                    if (playerProgress.value < 0.02f && rect.width > 0f && rect.height > 0f) {
                        miniArtworkBounds = rect
                    }
                },
            )
        }

        // Smooth GPU-accelerated backdrop scrim + interactive full-screen player sheet.
        if (isPlayerRendered) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val rawP = playerProgress.value.coerceIn(0f, 1f)
                        alpha = (rawP * 0.72f).coerceIn(0f, 0.72f)
                    }
                    .background(Color.Black),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val rawP = playerProgress.value.coerceIn(0f, 1f)
                        val easedP = rawP * rawP * (3f - 2f * rawP)
                        val hasBounds = !reducedMotion && miniArtworkBounds != null && heroArtworkBounds != null
                        if (hasBounds) {
                            // Full player chrome fades & rises softly while the shared song art zooms directly.
                            translationY = (1f - easedP) * (containerHeightPx * 0.14f)
                            alpha = ((rawP - 0.08f) / 0.75f).coerceIn(0f, 1f)
                        } else {
                            translationY = (1f - easedP) * (containerHeightPx * 0.88f)
                            val scale = 0.94f + 0.06f * easedP
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            alpha = (rawP * 2.4f).coerceIn(0f, 1f)
                        }
                    },
            ) {
                FullPlayerScreen(
                    playback = playback,
                    queue = queue,
                    livePositionMs = 0L,
                    positionProvider = positionProvider,
                    onDismiss = { animatePlayerTo(false) },
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onPrevious = viewModel::previous,
                    onNext = viewModel::next,
                    onSeekTo = viewModel::seekTo,
                    onToggleShuffle = viewModel::toggleShuffle,
                    onCycleRepeat = viewModel::cycleRepeatMode,
                    onOpenQueue = {
                        animatePlayerTo(false)
                        navigator.navigate(AnsimuzDestination.Queue)
                    },
                    onPlayQueueEntry = viewModel::skipToQueueEntry,
                    onRemoveQueueEntry = viewModel::removeQueueEntry,
                    onClearQueue = viewModel::clearQueue,
                    onRetryCurrent = { viewModel.playbackController.playCurrentQueueEntry() },
                    onDragDelta = ::onPlayerDragDelta,
                    onDragEnd = ::onPlayerDragEnd,
                    hideHeroArtwork = false,
                    hideHeroArtworkProvider = hideHeroProvider,
                    onHeroArtworkBoundsChanged = { heroArtworkBounds = it },
                )
            }

            // Single shared-element zooming song artwork flying between Mini-Player <-> Full Player.
            // Runs 100% on GPU graphicsLayer transforms (zero recomposition, zero relayout).
            if (sharedMorphActive) {
                val startRect = miniArtworkBounds!!
                val endRect = heroArtworkBounds!!
                val density = LocalDensity.current
                val startW = startRect.width.coerceAtLeast(1f)
                val startH = startRect.height.coerceAtLeast(1f)
                val endW = endRect.width.coerceAtLeast(1f)
                val endH = endRect.height.coerceAtLeast(1f)
                val endWDp = with(density) { endW.toDp() }
                val endHDp = with(density) { endH.toDp() }

                Box(
                    modifier = Modifier
                        .size(endWDp, endHDp)
                        .graphicsLayer {
                            val rawP = playerProgress.value.coerceIn(0f, 1f)
                            val easedP = rawP * rawP * (3f - 2f * rawP)
                            val curX = startRect.left + (endRect.left - startRect.left) * easedP
                            val curY = startRect.top + (endRect.top - startRect.top) * easedP
                            val curScaleX = (startW + (endW - startW) * easedP) / endW
                            val curScaleY = (startH + (endH - startH) * easedP) / endH
                            val avgScale = ((curScaleX + curScaleY) * 0.5f).coerceAtLeast(0.08f)
                            val topCorner = lerp(12.dp, 0.dp, easedP) / avgScale
                            val bottomCorner = lerp(12.dp, 40.dp, easedP) / avgScale
                            transformOrigin = TransformOrigin(0f, 0f)
                            translationX = curX
                            translationY = curY
                            scaleX = curScaleX
                            scaleY = curScaleY
                            shape = RoundedCornerShape(
                                topStart = topCorner,
                                topEnd = topCorner,
                                bottomStart = bottomCorner,
                                bottomEnd = bottomCorner,
                            )
                            clip = true
                        },
                ) {
                    AnsimuzArtwork(
                        url = queue.currentEntry?.artworkUri?.takeIf { it.startsWith("https://", ignoreCase = true) },
                        contentDescription = null,
                        sizeTier = ArtworkSizeTier.HERO,
                        shape = RectangleShape,
                        placeholderIconSize = 64.dp,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
