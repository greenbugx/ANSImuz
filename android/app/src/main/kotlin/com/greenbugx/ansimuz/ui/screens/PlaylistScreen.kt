package com.greenbugx.ansimuz.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.library.CustomPlaylist
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.MusicPlaylist
import com.greenbugx.ansimuz.music.SongAboutDetails
import com.greenbugx.ansimuz.ui.components.AboutMediaDialog
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.CatalogHeroActionButton
import com.greenbugx.ansimuz.ui.components.CatalogHeroBackButton
import com.greenbugx.ansimuz.ui.components.CatalogHeroCover
import com.greenbugx.ansimuz.ui.components.CatalogOptionsMenu
import com.greenbugx.ansimuz.ui.components.EmptyStateView
import com.greenbugx.ansimuz.ui.components.ErrorStateView
import com.greenbugx.ansimuz.ui.components.LoadingStateView
import com.greenbugx.ansimuz.ui.components.playlistAboutInfo
import com.greenbugx.ansimuz.ui.state.PlaylistUiState
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

private enum class PlaylistBodyPhase { LOADING, ERROR, CONTENT }

@Composable
fun PlaylistScreen(
    state: PlaylistUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onPlayPlaylist: (MusicPlaylist, Int, Boolean) -> Unit,
    onAddPlaylistToQueue: (MusicPlaylist) -> Unit,
    onQueueTrack: (MusicCatalogTrack) -> Unit,
    onPlayNextTrack: (MusicCatalogTrack) -> Unit = {},
    isTrackLiked: (MusicCatalogTrack) -> Boolean = { false },
    onToggleTrackLike: (MusicCatalogTrack) -> Unit = {},
    isTrackCached: (MusicCatalogTrack) -> Boolean = { false },
    onRemoveTrackFromCache: (MusicCatalogTrack) -> Unit = {},
    isPlaylistLiked: (MusicPlaylist) -> Boolean = { false },
    onTogglePlaylistLike: (MusicPlaylist) -> Unit = {},
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onAddTrackToCustomPlaylist: (CustomPlaylist, MusicCatalogTrack) -> Unit = { _, _ -> },
    onCreateCustomPlaylistWithTrack: (String, Uri?, Int, MusicCatalogTrack) -> Unit = { _, _, _, _ -> },
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var expandDesc by remember(state.playlistId) { mutableStateOf(false) }
    val reducedMotion = rememberReducedMotion()
    val phase =
        when {
            state.isLoading && state.playlist == null -> PlaylistBodyPhase.LOADING
            state.errorMessage != null && state.playlist == null -> PlaylistBodyPhase.ERROR
            else -> PlaylistBodyPhase.CONTENT
        }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        AnimatedContent(
            targetState = phase,
            transitionSpec = {
                if (reducedMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(AnsimuzMotion.standardTween(220)) togetherWith
                        fadeOut(AnsimuzMotion.exitTween(150))
                }
            },
            label = "playlist_phase",
        ) { targetPhase ->
            when (targetPhase) {
                PlaylistBodyPhase.LOADING ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        LoadingStateView("Loading playlist…", modifier = Modifier.fillMaxSize())
                        Row(
                            modifier =
                                Modifier
                                    .align(Alignment.TopStart)
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    AnsimuzIcons.ArrowBack,
                                    contentDescription = "Back",
                                    tint = MaterialTheme.colorScheme.onBackground,
                                )
                            }
                            Text(
                                text = "Playlist",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    }
                PlaylistBodyPhase.ERROR ->
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    AnsimuzIcons.ArrowBack,
                                    contentDescription = "Back",
                                    tint = MaterialTheme.colorScheme.onBackground,
                                )
                            }
                            Text(
                                text = "Playlist",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        ErrorStateView(state.errorMessage ?: "Failed to load playlist.", onRetry = onRetry)
                    }
                PlaylistBodyPhase.CONTENT -> {
                    val playlist = state.playlist ?: return@AnimatedContent
                    var heroMenuOpen by remember(playlist.playlistId) { mutableStateOf(false) }
                    var showPlaylistAbout by remember(playlist.playlistId) { mutableStateOf(false) }
                    if (showPlaylistAbout) {
                        AboutMediaDialog(
                            info = playlistAboutInfo(playlist),
                            onDismiss = { showPlaylistAbout = false },
                        )
                    }
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding =
                                PaddingValues(
                                    bottom = bottomPadding.calculateBottomPadding() + 24.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item(key = "playlist_cover", contentType = "playlist_cover") {
                                CatalogHeroCover(
                                    artworkUrl = playlist.artworkUrl,
                                    contentDescription = playlist.title,
                                    placeholderIcon = AnsimuzIcons.QueueMusic,
                                )
                            }
                            item(key = "playlist_header", contentType = "playlist_header") {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = playlist.title,
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val meta =
                                        listOfNotNull(
                                            playlist.owner,
                                            "${playlist.trackCount} tracks",
                                            playlist.privacy?.lowercase()?.replaceFirstChar { it.uppercase() },
                                        ).joinToString(" · ")
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (!playlist.description.isNullOrBlank()) {
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            text = playlist.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = if (expandDesc) Int.MAX_VALUE else 2,
                                            overflow = TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center,
                                            modifier =
                                                Modifier
                                                    .then(
                                                        if (reducedMotion) {
                                                            Modifier
                                                        } else {
                                                            Modifier.animateContentSize(
                                                                AnsimuzMotion.sizeChangeSpring(),
                                                            )
                                                        },
                                                    ).clickable(
                                                        interactionSource = remember { MutableInteractionSource() },
                                                        indication = null,
                                                    ) { expandDesc = !expandDesc },
                                        )
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(
                                            onClick = { onPlayPlaylist(playlist, 0, false) },
                                            shape = RoundedCornerShape(20.dp),
                                            colors =
                                                ButtonDefaults.buttonColors(
                                                    containerColor = MaterialTheme.colorScheme.primary,
                                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                                ),
                                        ) {
                                            Icon(
                                                imageVector = AnsimuzIcons.Play,
                                                contentDescription = "Play",
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = { onPlayPlaylist(playlist, 0, true) },
                                            shape = RoundedCornerShape(20.dp),
                                        ) {
                                            Icon(
                                                imageVector = AnsimuzIcons.Shuffle,
                                                contentDescription = "Shuffle",
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = { onAddPlaylistToQueue(playlist) },
                                            shape = RoundedCornerShape(20.dp),
                                        ) {
                                            Icon(
                                                imageVector = AnsimuzIcons.QueueMusic,
                                                contentDescription = "Queue",
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                }
                            }

                            if (playlist.tracks.isEmpty()) {
                                item(key = "playlist_empty", contentType = "playlist_empty") {
                                    Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                                        EmptyStateView(title = "This playlist is empty")
                                    }
                                }
                            } else {
                                itemsIndexed(
                                    items = playlist.tracks,
                                    key = { idx, t -> "pl:$idx:${t.setVideoId ?: t.providerId ?: t.title}" },
                                    contentType = { _, _ -> "playlist_track" },
                                ) { index, track ->
                                    CatalogTrackRow(
                                        track = track,
                                        showTrackNumber = false,
                                        liked = isTrackLiked(track),
                                        isCached = { isTrackCached(track) },
                                        onRemoveFromCache = { onRemoveTrackFromCache(track) },
                                        customPlaylists = customPlaylists,
                                        onToggleLike = { onToggleTrackLike(track) },
                                        onPlay = { onPlayPlaylist(playlist, index, false) },
                                        onQueue = { onQueueTrack(track) },
                                        onPlayNext = { onPlayNextTrack(track) },
                                        onAddToCustomPlaylist = { target -> onAddTrackToCustomPlaylist(target, track) },
                                        onCreateCustomPlaylist = { name, coverUri, gradientIndex ->
                                            onCreateCustomPlaylistWithTrack(name, coverUri, gradientIndex, track)
                                        },
                                        onLoadSongAbout = onLoadSongAbout,
                                        modifier = Modifier.padding(horizontal = 18.dp),
                                    )
                                }
                            }

                            if (playlist.hasMore || state.isLoadingMore || state.paginationError != null) {
                                item(key = "playlist_pagination", contentType = "playlist_pagination") {
                                    Column(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 18.dp, vertical = 12.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        if (state.paginationError != null) {
                                            Text(
                                                text = state.paginationError,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                            Spacer(Modifier.height(8.dp))
                                        }
                                        if (state.isLoadingMore) {
                                            OutlinedButton(
                                                onClick = {},
                                                enabled = false,
                                                shape = RoundedCornerShape(20.dp),
                                            ) {
                                                Text("Loading more…")
                                            }
                                        } else if (playlist.hasMore) {
                                            OutlinedButton(
                                                onClick = onLoadMore,
                                                shape = RoundedCornerShape(20.dp),
                                            ) {
                                                Text("Load more tracks")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        CatalogHeroBackButton(
                            onClick = onBack,
                            modifier =
                                Modifier
                                    .align(Alignment.TopStart)
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                        ) {
                            CatalogHeroActionButton(
                                icon = AnsimuzIcons.MoreHoriz,
                                contentDescription = "Options for ${playlist.title}",
                                onClick = { heroMenuOpen = true },
                            )
                            CatalogOptionsMenu(
                                expanded = heroMenuOpen,
                                liked = isPlaylistLiked(playlist),
                                likeLabel = if (isPlaylistLiked(playlist)) "Unlike Playlist" else "Like Playlist",
                                onToggleLike = { onTogglePlaylistLike(playlist) },
                                onAbout = { showPlaylistAbout = true },
                                onDismissRequest = { heroMenuOpen = false },
                            )
                        }
                    }
                }
            }
        }
    }
}
