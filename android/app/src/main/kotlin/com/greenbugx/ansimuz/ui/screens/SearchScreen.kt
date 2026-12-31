package com.greenbugx.ansimuz.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.history.SearchHistoryEntry
import com.greenbugx.ansimuz.history.SearchMediaType
import com.greenbugx.ansimuz.library.CustomPlaylist
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchAlbum
import com.greenbugx.ansimuz.music.MusicSearchArtist
import com.greenbugx.ansimuz.music.MusicSearchFeedItem
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.SongAboutDetails
import com.greenbugx.ansimuz.ui.components.AboutSongDialog
import com.greenbugx.ansimuz.ui.components.AddToPlaylistDialog
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.EmptyStateView
import com.greenbugx.ansimuz.ui.components.ErrorStateView
import com.greenbugx.ansimuz.ui.components.LoadingStateView
import com.greenbugx.ansimuz.ui.components.SongOptionsMenu
import com.greenbugx.ansimuz.ui.components.StatusPill
import com.greenbugx.ansimuz.ui.components.rememberRemoveFromCacheEnabled
import com.greenbugx.ansimuz.ui.state.SearchUiState
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.LocalAnsimuzTypography
import com.greenbugx.ansimuz.ui.theme.pressScale
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

private enum class SearchBodyPhase { LOADING, ERROR, HISTORY, EMPTY_INITIAL, EMPTY_RESULTS, RESULTS }

@Composable
fun SearchScreen(
    state: SearchUiState,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onProviderChange: (MusicProvider) -> Unit,
    onPlayResult: (MusicSearchResult) -> Unit,
    onOpenArtist: (String) -> Unit = {},
    onOpenAlbum: (String) -> Unit = {},
    onQueueResult: (MusicSearchResult) -> Unit,
    onPlayNextResult: (MusicSearchResult) -> Unit = {},
    onPlayHistoryItem: (SearchHistoryEntry) -> Unit = {},
    onOpenHistoryArtist: (SearchHistoryEntry) -> Unit = { entry ->
        entry.providerId?.takeIf { it.isNotBlank() }?.let(onOpenArtist)
    },
    onOpenHistoryAlbum: (SearchHistoryEntry) -> Unit = { entry ->
        entry.providerId?.takeIf { it.isNotBlank() }?.let(onOpenAlbum)
    },
    onRemoveHistoryItem: (SearchHistoryEntry) -> Unit = {},
    isResultLiked: (MusicSearchResult) -> Boolean = { false },
    onToggleResultLike: (MusicSearchResult) -> Unit = {},
    isResultCached: (MusicSearchResult) -> Boolean = { false },
    onRemoveResultFromCache: (MusicSearchResult) -> Unit = {},
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onAddResultToCustomPlaylist: (CustomPlaylist, MusicSearchResult) -> Unit = { _, _ -> },
    onCreateCustomPlaylistWithResult: (String, Uri?, Int, MusicSearchResult) -> Unit = { _, _, _, _ -> },
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    focusRequestSignal: Int = 0,
    onFocusRequestConsumed: () -> Unit = {},
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(focusRequestSignal) {
        if (focusRequestSignal > 0) {
            withFrameNanos { }
            try {
                focusRequester.requestFocus()
            } catch (_: IllegalStateException) {
            }
            keyboardController?.show()
            onFocusRequestConsumed()
        }
    }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Text(
                text = "Search",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(12.dp))

            // Clean rounded search bar.
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    BasicTextField(
                        value = state.query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle =
                            MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                        modifier =
                            Modifier
                                .weight(1f)
                                .focusRequester(focusRequester)
                                .testTag("search_input"),
                        decorationBox = { innerTextField ->
                            if (state.query.isEmpty()) {
                                Text(
                                    text = "Songs, artists, or albums",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            innerTextField()
                        },
                    )
                    if (state.query.isNotEmpty()) {
                        IconButton(
                            onClick = { onQueryChange("") },
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                imageVector = AnsimuzIcons.Close,
                                contentDescription = "Clear search",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProviderChip(
                    label = "YouTube Music",
                    selected = state.provider == MusicProvider.YOUTUBE_MUSIC,
                    onClick = { onProviderChange(MusicProvider.YOUTUBE_MUSIC) },
                )
                ProviderChip(
                    label = "Spotify · metadata only",
                    selected = state.provider == MusicProvider.SPOTIFY,
                    onClick = { onProviderChange(MusicProvider.SPOTIFY) },
                )
            }
        }

        val reducedMotion = rememberReducedMotion()
        val bodyPhase =
            when {
                state.isLoading -> SearchBodyPhase.LOADING
                state.errorMessage != null -> SearchBodyPhase.ERROR
                !state.hasSearched && state.history.isNotEmpty() -> SearchBodyPhase.HISTORY
                !state.hasSearched -> SearchBodyPhase.EMPTY_INITIAL
                state.results.isEmpty() &&
                    state.artistResults.isEmpty() &&
                    state.albumResults.isEmpty() &&
                    state.mixedResults.isEmpty() -> SearchBodyPhase.EMPTY_RESULTS
                else -> SearchBodyPhase.RESULTS
            }

        AnimatedContent(
            targetState = bodyPhase,
            transitionSpec = {
                if (reducedMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(AnsimuzMotion.standardTween(200)) togetherWith
                        fadeOut(AnsimuzMotion.exitTween(140))
                }
            },
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            label = "search_body_phase",
        ) { phase ->
            when (phase) {
                SearchBodyPhase.LOADING -> {
                    val providerName =
                        if (state.provider == MusicProvider.YOUTUBE_MUSIC) "YouTube Music" else "Spotify"
                    LoadingStateView(
                        message = "Searching $providerName…",
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                SearchBodyPhase.ERROR -> {
                    ErrorStateView(
                        message = state.errorMessage ?: "Search failed.",
                        onRetry = onSubmit,
                    )
                }
                SearchBodyPhase.HISTORY -> {
                    val sectionHeaderStyle = LocalAnsimuzTypography.current.sectionHeader
                    val headerColor = MaterialTheme.colorScheme.onBackground
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding =
                            PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 4.dp,
                                bottom = bottomPadding.calculateBottomPadding() + 24.dp,
                            ),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        item(key = "search_history_header", contentType = "search_history_header") {
                            Text(
                                text = "Search history",
                                style = sectionHeaderStyle,
                                color = headerColor,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                        }
                        items(
                            items = state.history,
                            key = { item -> item.historyKey },
                            contentType = { "search_history_item" },
                        ) { entry ->
                            SearchHistoryRow(
                                entry = entry,
                                onPlay = { onPlayHistoryItem(entry) },
                                onOpenArtist = { onOpenHistoryArtist(entry) },
                                onOpenAlbum = { onOpenHistoryAlbum(entry) },
                                onRemove = { onRemoveHistoryItem(entry) },
                            )
                        }
                    }
                }
                SearchBodyPhase.EMPTY_INITIAL -> {
                    EmptyStateView(
                        title = "Find music",
                        subtitle =
                            if (state.provider == MusicProvider.YOUTUBE_MUSIC) {
                                "Search YouTube Music to play or queue tracks."
                            } else {
                                "Spotify search returns catalog metadata only on Android."
                            },
                    )
                }
                SearchBodyPhase.EMPTY_RESULTS -> {
                    EmptyStateView(
                        title = "No results found",
                        subtitle = "Try a different song title or artist name.",
                    )
                }
                SearchBodyPhase.RESULTS -> {
                    SearchResultsBody(
                        state = state,
                        isResultLiked = isResultLiked,
                        isResultCached = isResultCached,
                        customPlaylists = customPlaylists,
                        onToggleResultLike = onToggleResultLike,
                        onPlayResult = onPlayResult,
                        onOpenArtist = onOpenArtist,
                        onOpenAlbum = onOpenAlbum,
                        onQueueResult = onQueueResult,
                        onPlayNextResult = onPlayNextResult,
                        onRemoveResultFromCache = onRemoveResultFromCache,
                        onAddResultToCustomPlaylist = onAddResultToCustomPlaylist,
                        onCreateCustomPlaylistWithResult = onCreateCustomPlaylistWithResult,
                        onLoadSongAbout = onLoadSongAbout,
                        bottomPadding = bottomPadding,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val interactionSource = remember { MutableInteractionSource() }
    val bgColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "provider_chip_bg",
    )
    val fgColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "provider_chip_fg",
    )
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(16.dp),
        modifier =
            Modifier
                .pressScale(interactionSource, pressedScale = 0.95f)
                .clip(RoundedCornerShape(16.dp))
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = fgColor,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun SearchResultRow(
    result: MusicSearchResult,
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
    val playable = result.isPlayable
    var menuOpen by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showAddToPlaylist by remember { mutableStateOf(false) }
    if (showAbout) {
        AboutSongDialog(
            title = result.title,
            subtitle = result.artistDisplay.takeIf { it.isNotBlank() },
            artworkUrl = result.artworkUrl,
            videoId = result.providerId,
            initialAlbum = result.album,
            onLoadSongAbout = onLoadSongAbout,
            onDismiss = { showAbout = false },
        )
    }
    if (showAddToPlaylist) {
        AddToPlaylistDialog(
            songTitle = result.title,
            customPlaylists = customPlaylists,
            onSelectPlaylist = onAddToCustomPlaylist,
            onCreatePlaylist = onCreateCustomPlaylist,
            onDismiss = { showAddToPlaylist = false },
        )
    }
    TrackListRow(
        title = result.title,
        artistDisplay = result.artistDisplay,
        artworkUrl = result.artworkUrl,
        playable = playable,
        unavailableLabel = if (!playable) "Metadata only" else null,
        onClick = onPlay,
    ) {
        if (playable) {
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.MoreVert,
                        contentDescription = "Options for ${result.title}",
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
}

@Composable
private fun SearchHistoryRow(
    entry: SearchHistoryEntry,
    onPlay: () -> Unit,
    onOpenArtist: () -> Unit,
    onOpenAlbum: () -> Unit,
    onRemove: () -> Unit,
) {
    when (entry.mediaType) {
        SearchMediaType.ARTIST -> {
            val artist =
                entry.toMusicSearchArtist()
                    ?: MusicSearchArtist(
                        artistId = entry.providerId.orEmpty(),
                        name = entry.title,
                        description = entry.album,
                        artworkUrl = entry.artworkUrl,
                    )
            SearchArtistRow(
                artist = artist,
                fallbackDescription = "Artist",
                onClick = onOpenArtist,
                trailingContent = { RemoveHistoryIconButton(entry.title, onRemove) },
            )
        }
        SearchMediaType.ALBUM, SearchMediaType.EP -> {
            val album =
                entry.toMusicSearchAlbum()
                    ?: MusicSearchAlbum(
                        albumId = entry.providerId.orEmpty(),
                        title = entry.title,
                        releaseType = if (entry.mediaType == SearchMediaType.EP) "EP" else "Album",
                        artists = entry.artists,
                        year = entry.album,
                        artworkUrl = entry.artworkUrl,
                    )
            SearchAlbumRow(
                album = album,
                onClick = onOpenAlbum,
                trailingContent = { RemoveHistoryIconButton(entry.title, onRemove) },
            )
        }
        SearchMediaType.SONG -> {
            val playable = entry.isPlayable
            TrackListRow(
                title = entry.title,
                artistDisplay = entry.artistDisplay,
                artworkUrl = entry.artworkUrl,
                playable = playable,
                unavailableLabel = if (!playable) "Unavailable" else null,
                onClick = onPlay,
            ) {
                RemoveHistoryIconButton(entry.title, onRemove)
            }
        }
    }
}

@Composable
private fun RemoveHistoryIconButton(
    title: String,
    onRemove: () -> Unit,
) {
    IconButton(
        onClick = onRemove,
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            imageVector = AnsimuzIcons.Close,
            contentDescription = "Remove $title from search history",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun TrackListRow(
    title: String,
    artistDisplay: String,
    artworkUrl: String?,
    playable: Boolean,
    unavailableLabel: String?,
    onClick: () -> Unit,
    trailingContent: @Composable () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .alpha(if (playable) 1f else 0.72f)
                .clickable(enabled = playable, onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnsimuzArtwork(
            url = artworkUrl,
            contentDescription = title,
            sizeTier = ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.size(50.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (artistDisplay.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = artistDisplay,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (unavailableLabel != null) {
                Spacer(Modifier.height(4.dp))
                StatusPill(text = unavailableLabel)
            }
        }
        trailingContent()
    }
}

@Composable
private fun SearchResultsBody(
    state: SearchUiState,
    isResultLiked: (MusicSearchResult) -> Boolean,
    isResultCached: (MusicSearchResult) -> Boolean,
    customPlaylists: List<CustomPlaylist>,
    onToggleResultLike: (MusicSearchResult) -> Unit,
    onPlayResult: (MusicSearchResult) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onQueueResult: (MusicSearchResult) -> Unit,
    onPlayNextResult: (MusicSearchResult) -> Unit,
    onRemoveResultFromCache: (MusicSearchResult) -> Unit,
    onAddResultToCustomPlaylist: (CustomPlaylist, MusicSearchResult) -> Unit,
    onCreateCustomPlaylistWithResult: (String, Uri?, Int, MusicSearchResult) -> Unit,
    onLoadSongAbout: suspend (String) -> SongAboutDetails?,
    bottomPadding: PaddingValues,
) {
    val mixedItems = remember(state) { state.effectiveMixedResults() }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = bottomPadding.calculateBottomPadding() + 24.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(
            items = mixedItems,
            key = { idx, item -> "${item.stableKey}:$idx" },
            contentType = { _, item ->
                when (item) {
                    is MusicSearchFeedItem.Artist -> "search_artist_result"
                    is MusicSearchFeedItem.Album -> "search_album_result"
                    is MusicSearchFeedItem.Song -> "search_result"
                }
            },
        ) { _, item ->
            when (item) {
                is MusicSearchFeedItem.Artist ->
                    SearchArtistRow(
                        artist = item.artist,
                        onClick = { onOpenArtist(item.artist.artistId) },
                    )
                is MusicSearchFeedItem.Album ->
                    SearchAlbumRow(
                        album = item.album,
                        onClick = { onOpenAlbum(item.album.albumId) },
                    )
                is MusicSearchFeedItem.Song -> {
                    val result = item.song
                    SearchResultRow(
                        result = result,
                        liked = isResultLiked(result),
                        isCached = { isResultCached(result) },
                        customPlaylists = customPlaylists,
                        onToggleLike = { onToggleResultLike(result) },
                        onPlay = { onPlayResult(result) },
                        onQueue = { onQueueResult(result) },
                        onPlayNext = { onPlayNextResult(result) },
                        onRemoveFromCache = { onRemoveResultFromCache(result) },
                        onAddToCustomPlaylist = { playlist -> onAddResultToCustomPlaylist(playlist, result) },
                        onCreateCustomPlaylist = { name, coverUri, gradientIndex ->
                            onCreateCustomPlaylistWithResult(name, coverUri, gradientIndex, result)
                        },
                        onLoadSongAbout = onLoadSongAbout,
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchArtistRow(
    artist: MusicSearchArtist,
    onClick: () -> Unit,
    fallbackDescription: String? = null,
    trailingContent: @Composable () -> Unit = {},
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnsimuzArtwork(
            url = artist.artworkUrl,
            contentDescription = artist.name,
            sizeTier = ArtworkSizeTier.LARGE,
            shape = CircleShape,
            placeholderIcon = AnsimuzIcons.Person,
            placeholderIconSize = 24.dp,
            modifier = Modifier.size(52.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val desc =
                artist.description?.takeIf { it.isNotBlank() }
                    ?: fallbackDescription?.takeIf { it.isNotBlank() }
            if (desc != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailingContent()
    }
}

@Composable
private fun SearchAlbumRow(
    album: MusicSearchAlbum,
    onClick: () -> Unit,
    trailingContent: @Composable () -> Unit = {},
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnsimuzArtwork(
            url = album.artworkUrl,
            contentDescription = album.title,
            sizeTier = ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(4.dp),
            placeholderIcon = AnsimuzIcons.Disc,
            placeholderIconSize = 24.dp,
            modifier = Modifier.size(50.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val desc = album.descriptionDisplay
            if (desc.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailingContent()
    }
}
