package com.greenbugx.ansimuz.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition
import com.greenbugx.ansimuz.library.CustomPlaylist
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.SongAboutDetails
import com.greenbugx.ansimuz.ui.components.AboutSongDialog
import com.greenbugx.ansimuz.ui.components.AddToPlaylistDialog
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.EmptyStateView
import com.greenbugx.ansimuz.ui.components.ErrorStateView
import com.greenbugx.ansimuz.ui.components.SongOptionsMenu
import com.greenbugx.ansimuz.ui.components.StaticBrandLogo
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.components.rememberRemoveFromCacheEnabled
import com.greenbugx.ansimuz.ui.state.HomeFeedItem
import com.greenbugx.ansimuz.ui.state.HomeFeedSection
import com.greenbugx.ansimuz.ui.state.HomeItemKind
import com.greenbugx.ansimuz.ui.state.HomeMood
import com.greenbugx.ansimuz.ui.state.HomeSectionLayout
import com.greenbugx.ansimuz.ui.state.HomeUiState
import com.greenbugx.ansimuz.ui.theme.AnsimuzBrandRed
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.LocalAnsimuzTypography
import com.greenbugx.ansimuz.ui.theme.fadingHorizontalEdges
import com.greenbugx.ansimuz.ui.theme.pressScale
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion
import com.greenbugx.ansimuz.ui.theme.shimmerSweep

/**
 * Material 3 Home screen matching [FullPlayerScreen]: clean ANSImuz brand mark,
 * real mood filter chips, snapping "Top Picks" hero carousel, real session
 * "Recents", and rich dynamic YouTube Music shelves (Quick picks, Albums &
 * singles, Trending, Featured playlists excluding music videos).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    onPlayTrack: (MusicSearchResult) -> Unit,
    onQueueTrack: (MusicSearchResult) -> Unit,
    onPlayNextTrack: (MusicSearchResult) -> Unit = {},
    isTrackLiked: (MusicSearchResult) -> Boolean = { false },
    onToggleTrackLike: (MusicSearchResult) -> Unit = {},
    isTrackCached: (MusicSearchResult) -> Boolean = { false },
    onRemoveTrackFromCache: (MusicSearchResult) -> Unit = {},
    onSelectMood: (HomeMood) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onRefresh: () -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onOpenSettings: () -> Unit = {},
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onAddTrackToCustomPlaylist: (CustomPlaylist, MusicSearchResult) -> Unit = { _, _ -> },
    onCreateCustomPlaylistWithTrack: (String, Uri?, Int, MusicSearchResult) -> Unit = { _, _, _, _ -> },
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    showTasteInvite: Boolean = false,
    onOpenTasteSetup: () -> Unit = {},
    onDismissTasteInvite: () -> Unit = {},
    userName: String = "Guest",
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val logoAsset = if (isDark) "images/logo_dark.json" else "images/logo_light.json"
    val pullToRefreshState = rememberPullToRefreshState()
    var isPullRefreshing by remember { mutableStateOf(false) }
    var sawLoadingAfterPull by remember { mutableStateOf(false) }
    var pullStartedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isPullRefreshing, state.isLoading) {
        if (!isPullRefreshing) {
            sawLoadingAfterPull = false
            return@LaunchedEffect
        }
        if (state.isLoading) {
            sawLoadingAfterPull = true
        } else {
            val remaining = (450L - (System.currentTimeMillis() - pullStartedAtMs)).coerceAtLeast(0L)
            if (remaining > 0L) kotlinx.coroutines.delay(remaining)
            if (!state.isLoading) {
                isPullRefreshing = false
                sawLoadingAfterPull = false
            }
        }
    }

    val carouselState = rememberLazyListState()
    val snapFling = rememberSnapFlingBehavior(lazyListState = carouselState)
    val pullGapRestPx = with(LocalDensity.current) { HOME_PULL_GAP_DP.toPx() }

    val topPicks = state.tracks.take(8)
    val moodListTracks =
        if (state.selectedMood != HomeMood.ALL) {
            state.tracks.drop(minOf(4, state.tracks.size))
        } else {
            emptyList()
        }

    var showProfileCard by remember { mutableStateOf(false) }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        // Fixed brand header at the top
        // pull-down refresh loader reveals right below it.
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StaticBrandLogo(
                    assetName = logoAsset,
                    contentDescription = "ANSImuzic",
                    modifier =
                        Modifier
                            .height(34.dp)
                            .aspectRatio(250f / 160f),
                )
                Text(
                    text =
                        buildAnnotatedString {
                            append("ANSI")
                            withStyle(SpanStyle(color = AnsimuzBrandRed)) {
                                append("muzic")
                            }
                        },
                    style = LocalAnsimuzTypography.current.brandWordmark,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            Box {
                ProfileAvatarButton(onClick = { showProfileCard = true })
                ProfileMenuPopup(
                    expanded = showProfileCard,
                    userName = userName,
                    onDismiss = { showProfileCard = false },
                    onOpenSettings = {
                        showProfileCard = false
                        onOpenSettings()
                    },
                )
            }
        }

        PullToRefreshBox(
            isRefreshing = isPullRefreshing,
            onRefresh = {
                pullStartedAtMs = System.currentTimeMillis()
                isPullRefreshing = true
                sawLoadingAfterPull = state.isLoading
                onRefresh()
            },
            state = pullToRefreshState,
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds(),
            indicator = {
                HomePullDownLoaderIndicator(
                    state = pullToRefreshState,
                    isRefreshing = isPullRefreshing,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
        ) {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val pull = pullToRefreshState.distanceFraction.coerceIn(0f, HOME_PULL_MAX_FRACTION)
                            translationY = pullGapRestPx * pull
                        },
                contentPadding =
                    PaddingValues(
                        top = 8.dp,
                        bottom = bottomPadding.calculateBottomPadding() + 24.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                // Horizontal mood selector chips (Sad, Romance, Feel good, Relax, ...).
                item(key = "mood_row", contentType = "mood_row") {
                    Row(
                        modifier =
                            Modifier
                                .fadingHorizontalEdges(12.dp)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HomeMood.entries.forEach { mood ->
                            key(mood.name) {
                                val selected = state.selectedMood == mood
                                val chipInteraction = remember { MutableInteractionSource() }
                                val chipContainerColor by animateColorAsState(
                                    targetValue =
                                        if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        },
                                    animationSpec = AnsimuzMotion.colorTween(),
                                    label = "mood_chip_bg",
                                )
                                val chipTextColor by animateColorAsState(
                                    targetValue =
                                        if (selected) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    animationSpec = AnsimuzMotion.colorTween(),
                                    label = "mood_chip_fg",
                                )
                                Surface(
                                    color = chipContainerColor,
                                    shape = RoundedCornerShape(14.dp),
                                    border =
                                        if (selected) {
                                            null
                                        } else {
                                            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                        },
                                    modifier =
                                        Modifier
                                            .pressScale(chipInteraction, pressedScale = 0.95f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable(
                                                interactionSource = chipInteraction,
                                                indication = null,
                                            ) { onSelectMood(mood) },
                                ) {
                                    Text(
                                        text = mood.label,
                                        style =
                                            if (selected) {
                                                LocalAnsimuzTypography.current.chipSelected
                                            } else {
                                                LocalAnsimuzTypography.current.chipUnselected
                                            },
                                        color = chipTextColor,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (showTasteInvite) {
                    item(key = "taste_invite_card", contentType = "taste_invite_card") {
                        HomeTasteInviteCard(
                            onGetStarted = onOpenTasteSetup,
                            onDismiss = onDismissTasteInvite,
                        )
                    }
                }

                when {
                    isPullRefreshing -> {
                        item(key = "shimmer_refresh", contentType = "shimmer_loading") {
                            HomeShimmerPlaceholder()
                        }
                    }

                    state.isLoading && state.tracks.isEmpty() && state.sections.isEmpty() -> {
                        item(key = "shimmer_loading", contentType = "shimmer_loading") {
                            HomeShimmerPlaceholder()
                        }
                    }

                    state.errorMessage != null && state.tracks.isEmpty() && state.sections.isEmpty() -> {
                        item(key = "error_state", contentType = "error_state") {
                            Box(modifier = Modifier.padding(horizontal = 20.dp)) {
                                ErrorStateView(message = state.errorMessage, onRetry = onRefresh)
                            }
                        }
                    }

                    state.tracks.isEmpty() && state.sections.isEmpty() -> {
                        item(key = "empty_state", contentType = "empty_state") {
                            Box(modifier = Modifier.padding(horizontal = 20.dp)) {
                                EmptyStateView(
                                    title = "No tracks loaded",
                                    subtitle = "Retry or switch to Search.",
                                )
                            }
                        }
                    }

                    else -> {
                        // Hero horizontal carousel.
                        if (topPicks.isNotEmpty()) {
                            item(key = "top_picks_section", contentType = "top_picks_section") {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(
                                        text =
                                            if (state.selectedMood == HomeMood.ALL) {
                                                "Top Picks for You"
                                            } else {
                                                "${state.selectedMood.label} Picks"
                                            },
                                        style = LocalAnsimuzTypography.current.sectionHeader,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.padding(horizontal = 20.dp),
                                    )

                                    LazyRow(
                                        state = carouselState,
                                        flingBehavior = snapFling,
                                        modifier = Modifier.fadingHorizontalEdges(14.dp),
                                        contentPadding = PaddingValues(horizontal = 20.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        items(
                                            items = topPicks,
                                            key = { "pick:${it.provider.id}:${it.providerId ?: it.title}" },
                                            contentType = { "top_pick_card" },
                                        ) { track ->
                                            TopPickCard(
                                                track = track,
                                                onPlay = { onPlayTrack(track) },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Session Recents stay for the generic feed
                        // the local "Recently played" row replaces them once history exists.
                        if (state.recentTracks.isNotEmpty() && !state.hasPersonalRows) {
                            item(key = "recents_header", contentType = "section_header") {
                                Text(
                                    text = "Recents",
                                    style = LocalAnsimuzTypography.current.sectionHeader,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                )
                            }
                            items(
                                items = state.recentTracks.take(4),
                                key = { "recent:${it.provider.id}:${it.providerId ?: it.title}" },
                                contentType = { "recent_track" },
                            ) { track ->
                                HomeTrackRow(
                                    track = track,
                                    liked = isTrackLiked(track),
                                    isCached = { isTrackCached(track) },
                                    onRemoveFromCache = { onRemoveTrackFromCache(track) },
                                    customPlaylists = customPlaylists,
                                    onToggleLike = { onToggleTrackLike(track) },
                                    onPlay = { onPlayTrack(track) },
                                    onQueue = { onQueueTrack(track) },
                                    onPlayNext = { onPlayNextTrack(track) },
                                    onAddToCustomPlaylist = { pl -> onAddTrackToCustomPlaylist(pl, track) },
                                    onCreateCustomPlaylist = { name, coverUri, gradientIndex ->
                                        onCreateCustomPlaylistWithTrack(name, coverUri, gradientIndex, track)
                                    },
                                    onLoadSongAbout = onLoadSongAbout,
                                )
                            }
                        }

                        // Home shelves for All plus mood album rows (Sad, Romance, ...).
                        if (state.sections.isNotEmpty()) {
                            items(
                                items = state.sections,
                                key = { "section:${it.title}" },
                                contentType = { "home_section_${it.layout.name}" },
                            ) { section ->
                                HomeSectionView(
                                    section = section,
                                    onPlayTrack = onPlayTrack,
                                    onQueueTrack = onQueueTrack,
                                    onPlayNextTrack = onPlayNextTrack,
                                    isTrackLiked = isTrackLiked,
                                    onToggleTrackLike = onToggleTrackLike,
                                    isTrackCached = isTrackCached,
                                    onRemoveTrackFromCache = onRemoveTrackFromCache,
                                    customPlaylists = customPlaylists,
                                    onAddTrackToCustomPlaylist = onAddTrackToCustomPlaylist,
                                    onCreateCustomPlaylistWithTrack = onCreateCustomPlaylistWithTrack,
                                    onOpenAlbum = onOpenAlbum,
                                    onOpenPlaylist = onOpenPlaylist,
                                    largeAlbumCards = true,
                                    onLoadSongAbout = onLoadSongAbout,
                                )
                            }
                        } else if (moodListTracks.isNotEmpty()) {
                            item(key = "mood_more_header", contentType = "section_header") {
                                Text(
                                    text = "More ${state.selectedMood.label}",
                                    style = LocalAnsimuzTypography.current.sectionHeader,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                )
                            }
                            items(
                                items = moodListTracks,
                                key = { "mood:${it.provider.id}:${it.providerId ?: it.title}" },
                                contentType = { "mood_track" },
                            ) { track ->
                                HomeTrackRow(
                                    track = track,
                                    liked = isTrackLiked(track),
                                    isCached = { isTrackCached(track) },
                                    onRemoveFromCache = { onRemoveTrackFromCache(track) },
                                    customPlaylists = customPlaylists,
                                    onToggleLike = { onToggleTrackLike(track) },
                                    onPlay = { onPlayTrack(track) },
                                    onQueue = { onQueueTrack(track) },
                                    onPlayNext = { onPlayNextTrack(track) },
                                    onAddToCustomPlaylist = { pl -> onAddTrackToCustomPlaylist(pl, track) },
                                    onCreateCustomPlaylist = { name, coverUri, gradientIndex ->
                                        onCreateCustomPlaylistWithTrack(name, coverUri, gradientIndex, track)
                                    },
                                    onLoadSongAbout = onLoadSongAbout,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private val HOME_PULL_GAP_DP = 96.dp
private const val HOME_PULL_MAX_FRACTION = 1.33f

@Composable
private fun HomePullDownLoaderIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotion()
    val pullFraction = state.distanceFraction.coerceIn(0f, HOME_PULL_MAX_FRACTION)
    if (!isRefreshing && pullFraction <= 0.005f) return

    val loaderComposition by rememberLottieComposition(
        LottieCompositionSpec.Asset("animations/loader.json"),
    )
    val loopProgress by animateLottieCompositionAsState(
        composition = loaderComposition,
        isPlaying = isRefreshing && !reducedMotion,
        iterations = LottieConstants.IterateForever,
        speed = 1f,
        restartOnPlay = true,
    )

    val density = LocalDensity.current
    val gapPx = with(density) { HOME_PULL_GAP_DP.toPx() * pullFraction }
    val containerSizeDp = 66.dp
    val containerSizePx = with(density) { containerSizeDp.toPx() }
    val extraPx = (gapPx - containerSizePx).coerceAtLeast(0f)
    val yOffsetPx = gapPx - containerSizePx - extraPx * 0.5f
    val alphaFraction = (gapPx / (containerSizePx * 0.7f)).coerceIn(0f, 1f)

    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier =
            modifier
                .size(containerSizeDp)
                .graphicsLayer {
                    translationY = yOffsetPx
                    alpha = if (isRefreshing) 1f else alphaFraction
                },
    ) {
        Box(contentAlignment = Alignment.Center) {
            LottieAnimation(
                composition = loaderComposition,
                progress = {
                    if (isRefreshing) loopProgress else (pullFraction * 0.45f) % 1f
                },
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(54.dp),
            )
        }
    }
}

private const val ON_REPEAT_TITLE = "On repeat"

@Composable
private fun HomeSectionView(
    section: HomeFeedSection,
    onPlayTrack: (MusicSearchResult) -> Unit,
    onQueueTrack: (MusicSearchResult) -> Unit,
    onPlayNextTrack: (MusicSearchResult) -> Unit = {},
    isTrackLiked: (MusicSearchResult) -> Boolean = { false },
    onToggleTrackLike: (MusicSearchResult) -> Unit = {},
    isTrackCached: (MusicSearchResult) -> Boolean = { false },
    onRemoveTrackFromCache: (MusicSearchResult) -> Unit = {},
    onOpenAlbum: (String) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    largeAlbumCards: Boolean = false,
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onAddTrackToCustomPlaylist: (CustomPlaylist, MusicSearchResult) -> Unit = { _, _ -> },
    onCreateCustomPlaylistWithTrack: (String, Uri?, Int, MusicSearchResult) -> Unit = { _, _, _, _ -> },
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = section.title,
            style = LocalAnsimuzTypography.current.sectionHeader,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp),
        )

        when (section.layout) {
            HomeSectionLayout.SONG_LIST -> {
                SongListCarouselSection(
                    section = section,
                    isOnRepeat = section.title.trim().equals(ON_REPEAT_TITLE, ignoreCase = true),
                    onPlayTrack = onPlayTrack,
                    onQueueTrack = onQueueTrack,
                    onPlayNextTrack = onPlayNextTrack,
                    isTrackLiked = isTrackLiked,
                    onToggleTrackLike = onToggleTrackLike,
                    isTrackCached = isTrackCached,
                    onRemoveTrackFromCache = onRemoveTrackFromCache,
                    customPlaylists = customPlaylists,
                    onAddTrackToCustomPlaylist = onAddTrackToCustomPlaylist,
                    onCreateCustomPlaylistWithTrack = onCreateCustomPlaylistWithTrack,
                    onLoadSongAbout = onLoadSongAbout,
                )
            }

            HomeSectionLayout.GRID -> {
                SpeedDialGrid(
                    section = section,
                    onPlayTrack = onPlayTrack,
                )
            }

            HomeSectionLayout.ALBUM_ROW,
            HomeSectionLayout.PLAYLIST_ROW,
            HomeSectionLayout.SONG_ROW,
            -> {
                val largeAlbums = largeAlbumCards && section.layout == HomeSectionLayout.ALBUM_ROW
                LazyRow(
                    modifier = Modifier.fadingHorizontalEdges(14.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(
                        items = section.items,
                        key = { "${section.title}:${it.kind}:${it.id}" },
                        contentType = { "feed_card_${it.kind.name}" },
                    ) { item ->
                        val onClick: () -> Unit = {
                            when (item.kind) {
                                HomeItemKind.SONG -> item.toSearchResult()?.let(onPlayTrack)
                                HomeItemKind.ALBUM -> onOpenAlbum(item.id)
                                HomeItemKind.PLAYLIST -> onOpenPlaylist(item.id)
                            }
                        }
                        if (largeAlbums && item.kind == HomeItemKind.ALBUM) {
                            LargeAlbumCard(
                                item = item,
                                onClick = onClick,
                            )
                        } else {
                            val asTrack = if (item.kind == HomeItemKind.SONG) item.toSearchResult() else null
                            val cardSize =
                                if (section.layout == HomeSectionLayout.PLAYLIST_ROW) {
                                    180.dp
                                } else {
                                    150.dp
                                }
                            SquareFeedCard(
                                item = item,
                                cardSize = cardSize,
                                onClick = onClick,
                                isTrackLiked = asTrack != null && isTrackLiked(asTrack),
                                onToggleTrackLike = asTrack?.let { t -> ({ onToggleTrackLike(t) }) },
                                onQueue = asTrack?.let { t -> ({ onQueueTrack(t) }) },
                                onPlayNext = asTrack?.let { t -> ({ onPlayNextTrack(t) }) },
                                isCached = asTrack?.let { t -> ({ isTrackCached(t) }) },
                                onRemoveFromCache = asTrack?.let { t -> ({ onRemoveTrackFromCache(t) }) },
                                customPlaylists = customPlaylists,
                                onAddToCustomPlaylist =
                                    asTrack?.let { t ->
                                        ({ pl: CustomPlaylist -> onAddTrackToCustomPlaylist(pl, t) })
                                    },
                                onCreateCustomPlaylist =
                                    asTrack?.let { t ->
                                        (
                                            { name: String, coverUri: Uri?, gradientIndex: Int ->
                                                onCreateCustomPlaylistWithTrack(name, coverUri, gradientIndex, t)
                                            }
                                        )
                                    },
                                onLoadSongAbout = onLoadSongAbout,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SongListCarouselSection(
    section: HomeFeedSection,
    isOnRepeat: Boolean,
    onPlayTrack: (MusicSearchResult) -> Unit,
    onQueueTrack: (MusicSearchResult) -> Unit,
    onPlayNextTrack: (MusicSearchResult) -> Unit,
    isTrackLiked: (MusicSearchResult) -> Boolean,
    onToggleTrackLike: (MusicSearchResult) -> Unit,
    isTrackCached: (MusicSearchResult) -> Boolean,
    onRemoveTrackFromCache: (MusicSearchResult) -> Unit,
    customPlaylists: List<CustomPlaylist>,
    onAddTrackToCustomPlaylist: (CustomPlaylist, MusicSearchResult) -> Unit,
    onCreateCustomPlaylistWithTrack: (String, Uri?, Int, MusicSearchResult) -> Unit,
    onLoadSongAbout: suspend (String) -> SongAboutDetails?,
) {
    val itemsPerSlide = if (isOnRepeat) 2 else 4
    val listState = rememberLazyListState()
    val snapFling = rememberSnapFlingBehavior(lazyListState = listState)
    val columns = remember(section.items, itemsPerSlide) { section.items.chunked(itemsPerSlide) }
    LazyRow(
        state = listState,
        flingBehavior = snapFling,
        modifier = Modifier.fadingHorizontalEdges(14.dp),
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(
            items = columns,
            key = { idx, col -> col.firstOrNull()?.id ?: "empty:$idx" },
            contentType = { _, _ -> if (isOnRepeat) "on_repeat_column" else "song_column" },
        ) { _, col ->
            Column(
                modifier = Modifier.width(304.dp),
                verticalArrangement = Arrangement.spacedBy(if (isOnRepeat) 12.dp else 10.dp),
            ) {
                col.forEach { item ->
                    val asTrack = item.toSearchResult() ?: return@forEach
                    key(item.id) {
                        CompactFeedSongRow(
                            item = item,
                            liked = isTrackLiked(asTrack),
                            isCached = { isTrackCached(asTrack) },
                            onRemoveFromCache = { onRemoveTrackFromCache(asTrack) },
                            customPlaylists = customPlaylists,
                            onToggleLike = { onToggleTrackLike(asTrack) },
                            onPlay = { onPlayTrack(asTrack) },
                            onQueue = { onQueueTrack(asTrack) },
                            onPlayNext = { onPlayNextTrack(asTrack) },
                            onAddToCustomPlaylist = { pl -> onAddTrackToCustomPlaylist(pl, asTrack) },
                            onCreateCustomPlaylist = { name, coverUri, gradientIndex ->
                                onCreateCustomPlaylistWithTrack(name, coverUri, gradientIndex, asTrack)
                            },
                            onLoadSongAbout = onLoadSongAbout,
                            largeCard = isOnRepeat,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedDialGrid(
    section: HomeFeedSection,
    onPlayTrack: (MusicSearchResult) -> Unit,
) {
    val rows = section.items.take(9).chunked(3)
    Column(
        modifier = Modifier.padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                rowItems.forEach { item ->
                    SpeedDialTile(
                        item = item,
                        modifier = Modifier.weight(1f),
                        onPlay = { item.toSearchResult()?.let(onPlayTrack) },
                    )
                }
                repeat(3 - rowItems.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SpeedDialTile(
    item: HomeFeedItem,
    modifier: Modifier = Modifier,
    onPlay: () -> Unit,
) {
    Column(
        modifier =
            modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onPlay,
                ),
    ) {
        AnsimuzArtwork(
            url = item.artworkUrl,
            contentDescription = item.title,
            sizeTier = ArtworkSizeTier.MEDIUM,
            shape = RoundedCornerShape(16.dp),
            placeholderIconSize = 32.dp,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.subtitle.isNotBlank()) {
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TopPickCard(
    track: MusicSearchResult,
    onPlay: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier =
            Modifier
                .width(214.dp)
                .height(256.dp)
                .clip(RoundedCornerShape(24.dp))
                .clickable(onClick = onPlay),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AnsimuzArtwork(
                url = track.artworkUrl,
                contentDescription = track.title,
                sizeTier = ArtworkSizeTier.MEDIUM,
                shape = RoundedCornerShape(24.dp),
                placeholderIconSize = 42.dp,
                modifier = Modifier.fillMaxSize(),
            )

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(126.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors =
                                    listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.84f),
                                    ),
                            ),
                        ),
            )

            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                if (track.artistDisplay.isNotBlank()) {
                    Text(
                        text = track.artistDisplay,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    text = track.title,
                    style = LocalAnsimuzTypography.current.cardOverlayTitle,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun LargeAlbumCard(
    item: HomeFeedItem,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier =
            Modifier
                .width(214.dp)
                .height(256.dp)
                .clip(RoundedCornerShape(24.dp))
                .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AnsimuzArtwork(
                url = item.artworkUrl,
                contentDescription = item.title,
                sizeTier = ArtworkSizeTier.MEDIUM,
                shape = RoundedCornerShape(24.dp),
                placeholderIconSize = 42.dp,
                modifier = Modifier.fillMaxSize(),
            )

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(126.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors =
                                    listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.84f),
                                    ),
                            ),
                        ),
            )

            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                val subtitle = item.subtitle.ifBlank { item.artistDisplay }
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    text = item.title,
                    style = LocalAnsimuzTypography.current.cardOverlayTitle,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SquareFeedCard(
    item: HomeFeedItem,
    onClick: () -> Unit,
    cardSize: Dp = 150.dp,
    isTrackLiked: Boolean = false,
    onToggleTrackLike: (() -> Unit)? = null,
    onQueue: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    isCached: (() -> Boolean)? = null,
    onRemoveFromCache: (() -> Unit)? = null,
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onAddToCustomPlaylist: ((CustomPlaylist) -> Unit)? = null,
    onCreateCustomPlaylist: ((String, Uri?, Int) -> Unit)? = null,
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
) {
    var menuOpen by remember { mutableStateOf(false) }
    var showSongAbout by remember { mutableStateOf(false) }
    var showAddToPlaylist by remember { mutableStateOf(false) }

    if (showSongAbout && item.kind == HomeItemKind.SONG) {
        AboutSongDialog(
            title = item.title,
            subtitle = item.artistDisplay.ifBlank { item.subtitle }.takeIf { it.isNotBlank() },
            artworkUrl = item.artworkUrl,
            videoId = item.id,
            onLoadSongAbout = onLoadSongAbout,
            onDismiss = { showSongAbout = false },
        )
    }
    if (showAddToPlaylist &&
        item.kind == HomeItemKind.SONG &&
        onAddToCustomPlaylist != null &&
        onCreateCustomPlaylist != null
    ) {
        AddToPlaylistDialog(
            songTitle = item.title,
            customPlaylists = customPlaylists,
            onSelectPlaylist = onAddToCustomPlaylist,
            onCreatePlaylist = onCreateCustomPlaylist,
            onDismiss = { showAddToPlaylist = false },
        )
    }

    val showMenuButton = item.kind == HomeItemKind.SONG && onQueue != null

    Column(
        modifier =
            Modifier
                .width(cardSize)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Box(modifier = Modifier.size(cardSize)) {
            AnsimuzArtwork(
                url = item.artworkUrl,
                contentDescription = item.title,
                sizeTier = ArtworkSizeTier.MEDIUM,
                shape = RoundedCornerShape(16.dp),
                placeholderIconSize = 32.dp,
                modifier = Modifier.fillMaxSize(),
            )
            if (showMenuButton) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.42f))
                                .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                                .clickable { menuOpen = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = AnsimuzIcons.MoreHoriz,
                            contentDescription = "Options for ${item.title}",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    val removeFromCacheEnabled =
                        rememberRemoveFromCacheEnabled(
                            menuOpen = menuOpen,
                            isCached = isCached ?: { false },
                        )
                    SongOptionsMenu(
                        expanded = menuOpen,
                        liked = isTrackLiked,
                        onToggleLike = { onToggleTrackLike?.invoke() },
                        onAddToQueue = onQueue,
                        onPlayNext = { onPlayNext?.invoke() },
                        onAddToPlaylist =
                            if (onAddToCustomPlaylist != null) {
                                { showAddToPlaylist = true }
                            } else {
                                null
                            },
                        onRemoveFromCache = onRemoveFromCache,
                        removeFromCacheEnabled = removeFromCacheEnabled,
                        onAbout = { showSongAbout = true },
                        onDismissRequest = { menuOpen = false },
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.subtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompactFeedSongRow(
    item: HomeFeedItem,
    liked: Boolean,
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onToggleLike: () -> Unit,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onPlayNext: () -> Unit,
    isCached: () -> Boolean = { false },
    onRemoveFromCache: () -> Unit = {},
    onAddToCustomPlaylist: (CustomPlaylist) -> Unit = {},
    onCreateCustomPlaylist: (String, Uri?, Int) -> Unit = { _, _, _ -> },
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    largeCard: Boolean = false,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showAddToPlaylist by remember { mutableStateOf(false) }
    if (showAbout) {
        AboutSongDialog(
            title = item.title,
            subtitle = item.artistDisplay.ifBlank { item.subtitle }.takeIf { it.isNotBlank() },
            artworkUrl = item.artworkUrl,
            videoId = item.id,
            onLoadSongAbout = onLoadSongAbout,
            onDismiss = { showAbout = false },
        )
    }
    if (showAddToPlaylist) {
        AddToPlaylistDialog(
            songTitle = item.title,
            customPlaylists = customPlaylists,
            onSelectPlaylist = onAddToCustomPlaylist,
            onCreatePlaylist = onCreateCustomPlaylist,
            onDismiss = { showAddToPlaylist = false },
        )
    }
    val artworkSize = if (largeCard) 128.dp else 52.dp
    val artworkCorner = if (largeCard) 16.dp else 10.dp
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(if (largeCard) 16.dp else 12.dp))
                .clickable(onClick = onPlay)
                .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnsimuzArtwork(
            url = item.artworkUrl,
            contentDescription = item.title,
            sizeTier = if (largeCard) ArtworkSizeTier.MEDIUM else ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(artworkCorner),
            placeholderIconSize = if (largeCard) 30.dp else 20.dp,
            modifier = Modifier.size(artworkSize),
        )
        Spacer(Modifier.width(if (largeCard) 14.dp else 12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = if (largeCard) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = if (largeCard) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                Spacer(Modifier.height(if (largeCard) 4.dp else 2.dp))
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (largeCard) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Box {
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = AnsimuzIcons.MoreVert,
                    contentDescription = "Options for ${item.title}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            val removeFromCacheEnabled =
                rememberRemoveFromCacheEnabled(
                    menuOpen = menuOpen,
                    isCached = isCached,
                )
            SongOptionsMenu(
                expanded = menuOpen,
                liked = liked,
                onToggleLike = onToggleLike,
                onAddToQueue = onQueue,
                onPlayNext = onPlayNext,
                onAddToPlaylist = { showAddToPlaylist = true },
                onRemoveFromCache = onRemoveFromCache,
                removeFromCacheEnabled = removeFromCacheEnabled,
                onAbout = { showAbout = true },
                onDismissRequest = { menuOpen = false },
            )
        }
    }
}

@Composable
private fun HomeTrackRow(
    track: MusicSearchResult,
    liked: Boolean,
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onToggleLike: () -> Unit,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onPlayNext: () -> Unit,
    isCached: () -> Boolean = { false },
    onRemoveFromCache: () -> Unit = {},
    onAddToCustomPlaylist: (CustomPlaylist) -> Unit = {},
    onCreateCustomPlaylist: (String, Uri?, Int) -> Unit = { _, _, _ -> },
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
) {
    var menuOpen by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showAddToPlaylist by remember { mutableStateOf(false) }
    if (showAbout) {
        AboutSongDialog(
            title = track.title,
            subtitle = track.artistDisplay.takeIf { it.isNotBlank() },
            artworkUrl = track.artworkUrl,
            videoId = track.providerId,
            initialAlbum = track.album,
            onLoadSongAbout = onLoadSongAbout,
            onDismiss = { showAbout = false },
        )
    }
    if (showAddToPlaylist) {
        AddToPlaylistDialog(
            songTitle = track.title,
            customPlaylists = customPlaylists,
            onSelectPlaylist = onAddToCustomPlaylist,
            onCreatePlaylist = onCreateCustomPlaylist,
            onDismiss = { showAddToPlaylist = false },
        )
    }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onPlay,
                ).padding(horizontal = 20.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnsimuzArtwork(
            url = track.artworkUrl,
            contentDescription = track.title,
            sizeTier = ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(12.dp),
            placeholderIconSize = 22.dp,
            modifier = Modifier.size(54.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta =
                listOfNotNull(
                    track.artistDisplay.takeIf { it.isNotBlank() },
                    track.durationMs?.let { formatDurationMs(it) },
                ).joinToString(" · ")
            if (meta.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Box {
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = AnsimuzIcons.MoreVert,
                    contentDescription = "Options for ${track.title}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            val removeFromCacheEnabled =
                rememberRemoveFromCacheEnabled(
                    menuOpen = menuOpen,
                    isCached = isCached,
                )
            SongOptionsMenu(
                expanded = menuOpen,
                liked = liked,
                onToggleLike = onToggleLike,
                onAddToQueue = onQueue,
                onPlayNext = onPlayNext,
                onAddToPlaylist = { showAddToPlaylist = true },
                onRemoveFromCache = onRemoveFromCache,
                removeFromCacheEnabled = removeFromCacheEnabled,
                onAbout = { showAbout = true },
                onDismissRequest = { menuOpen = false },
            )
        }
    }
}

@Composable
private fun HomeTasteInviteCard(
    onGetStarted: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Make Home yours",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Pick a few genres, moods, and artists to personalize your feed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = AnsimuzIcons.Close,
                        contentDescription = "Dismiss",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onGetStarted) {
                    Text("Get started")
                }
            }
        }
    }
}

@Composable
private fun HomeShimmerPlaceholder() {
    val reducedMotion = rememberReducedMotion()
    val progressState =
        if (reducedMotion) {
            null
        } else {
            rememberInfiniteTransition(label = "home_shimmer").animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = 1100, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                label = "home_shimmer_progress",
            )
        }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val baseColor =
        if (isDark) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
        } else {
            Color(0xFFE2E2E6)
        }
    val shineColor =
        if (isDark) {
            Color.White.copy(alpha = 0.16f)
        } else {
            Color.White.copy(alpha = 0.68f)
        }
    val shimmerModifier =
        if (progressState != null) {
            Modifier.shimmerSweep(
                progressProvider = { progressState.value },
                baseColor = baseColor,
                shineColor = shineColor,
            )
        } else {
            Modifier.background(baseColor)
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .width(156.dp)
                    .height(22.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .then(shimmerModifier),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(2) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier =
                            Modifier
                                .width(214.dp)
                                .height(256.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .then(shimmerModifier),
                    )
                    Box(
                        modifier =
                            Modifier
                                .width(154.dp)
                                .height(14.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .then(shimmerModifier),
                    )
                    Box(
                        modifier =
                            Modifier
                                .width(108.dp)
                                .height(12.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .then(shimmerModifier),
                    )
                }
            }
        }
        Box(
            modifier =
                Modifier
                    .width(136.dp)
                    .height(20.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .then(shimmerModifier),
        )
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(4) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .then(shimmerModifier),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            modifier =
                                Modifier
                                    .width(190.dp)
                                    .height(14.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .then(shimmerModifier),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .width(124.dp)
                                    .height(12.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .then(shimmerModifier),
                        )
                    }
                }
            }
        }
        Box(
            modifier =
                Modifier
                    .width(142.dp)
                    .height(20.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .then(shimmerModifier),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(2) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier =
                            Modifier
                                .size(150.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .then(shimmerModifier),
                    )
                    Box(
                        modifier =
                            Modifier
                                .width(114.dp)
                                .height(13.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .then(shimmerModifier),
                    )
                    Box(
                        modifier =
                            Modifier
                                .width(82.dp)
                                .height(11.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .then(shimmerModifier),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileAvatarButton(onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .size(36.dp)
                .pressScale(interactionSource, pressedScale = 0.92f)
                .clip(CircleShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = AnsimuzIcons.Person,
                contentDescription = "Profile",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun ProfileMenuPopup(
    expanded: Boolean,
    userName: String,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var hasOpened by remember { mutableStateOf(expanded) }
    if (expanded) hasOpened = true
    if (!hasOpened && !expanded) return

    val transitionState = remember { MutableTransitionState(false) }
    LaunchedEffect(expanded) {
        transitionState.targetState = expanded
    }
    val density = LocalDensity.current
    val gapPx = with(density) { 8.dp.roundToPx() }
    val marginPx = with(density) { 16.dp.roundToPx() }
    val positionProvider =
        remember(gapPx, marginPx) {
            ProfileMenuPositionProvider(gapPx = gapPx, marginPx = marginPx)
        }

    if (transitionState.currentState || transitionState.targetState) {
        Popup(
            popupPositionProvider = positionProvider,
            onDismissRequest = onDismiss,
            properties = PopupProperties(focusable = true),
        ) {
            val reducedMotion = rememberReducedMotion()
            AnimatedVisibility(
                visibleState = transitionState,
                enter =
                    if (reducedMotion) {
                        EnterTransition.None
                    } else {
                        fadeIn(
                            animationSpec = AnsimuzMotion.standardTween(AnsimuzMotion.STANDARD_DURATION_MS),
                        ) +
                            scaleIn(
                                animationSpec = AnsimuzMotion.standardTween(AnsimuzMotion.STANDARD_DURATION_MS),
                                initialScale = 0.85f,
                                transformOrigin = TransformOrigin(0.95f, 0f),
                            )
                    },
                exit =
                    if (reducedMotion) {
                        ExitTransition.None
                    } else {
                        fadeOut(
                            animationSpec = AnsimuzMotion.exitTween(AnsimuzMotion.QUICK_DURATION_MS),
                        ) +
                            scaleOut(
                                animationSpec = AnsimuzMotion.exitTween(AnsimuzMotion.QUICK_DURATION_MS),
                                targetScale = 0.90f,
                                transformOrigin = TransformOrigin(0.95f, 0f),
                            )
                    },
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shadowElevation = 12.dp,
                    tonalElevation = 0.dp,
                    modifier =
                        Modifier
                            .fillMaxWidth(0.92f)
                            .widthIn(max = 380.dp),
                ) {
                    val displayName = userName.trim().ifBlank { "Guest" }
                    val handleText = "@$displayName"
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Profile",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = handleText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.size(42.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = AnsimuzIcons.Person,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = handleText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = AnsimuzIcons.Check,
                                contentDescription = "Active profile",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        val settingsInteraction = remember { MutableInteractionSource() }
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .pressScale(settingsInteraction, pressedScale = 0.98f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(
                                        interactionSource = settingsInteraction,
                                        indication = null,
                                        onClick = onOpenSettings,
                                    ).padding(horizontal = 4.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Icon(
                                imageVector = AnsimuzIcons.Settings,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = "Settings",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

private class ProfileMenuPositionProvider(
    private val gapPx: Int,
    private val marginPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        val x = (anchorBounds.right - popupContentSize.width).coerceIn(marginPx, maxX)
        val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
        val y = (anchorBounds.bottom + gapPx).coerceIn(marginPx, maxY)
        return IntOffset(x = x, y = y)
    }
}

// End of HomeScreen helpers
