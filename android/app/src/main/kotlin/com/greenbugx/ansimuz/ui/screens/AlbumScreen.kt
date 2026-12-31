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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.library.CustomPlaylist
import com.greenbugx.ansimuz.music.ArtistNameSupport
import com.greenbugx.ansimuz.music.CatalogArtistRef
import com.greenbugx.ansimuz.music.MusicAlbum
import com.greenbugx.ansimuz.music.MusicCatalogTrack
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
import com.greenbugx.ansimuz.ui.components.albumAboutInfo
import com.greenbugx.ansimuz.ui.state.AlbumUiState
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

private enum class AlbumBodyPhase { LOADING, ERROR, CONTENT }

@Composable
fun AlbumScreen(
    state: AlbumUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onPlayAlbum: (MusicAlbum, Int, Boolean) -> Unit,
    onAddAlbumToQueue: (MusicAlbum) -> Unit,
    onQueueTrack: (MusicCatalogTrack) -> Unit,
    onPlayNextTrack: (MusicCatalogTrack) -> Unit = {},
    isTrackLiked: (MusicCatalogTrack) -> Boolean = { false },
    onToggleTrackLike: (MusicCatalogTrack) -> Unit = {},
    isTrackCached: (MusicCatalogTrack) -> Boolean = { false },
    onRemoveTrackFromCache: (MusicCatalogTrack) -> Unit = {},
    isAlbumLiked: (MusicAlbum) -> Boolean = { false },
    onToggleAlbumLike: (MusicAlbum) -> Unit = {},
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onAddTrackToCustomPlaylist: (CustomPlaylist, MusicCatalogTrack) -> Unit = { _, _ -> },
    onCreateCustomPlaylistWithTrack: (String, Uri?, Int, MusicCatalogTrack) -> Unit = { _, _, _, _ -> },
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onOpenArtistRef: (CatalogArtistRef) -> Unit = { artist ->
        artist.artistId?.takeIf { it.isNotBlank() }?.let(onOpenArtist)
    },
    onViewTrackArtists: ((MusicCatalogTrack) -> Unit)? = null,
) {
    var expandDesc by remember(state.albumId) { mutableStateOf(false) }
    val reducedMotion = rememberReducedMotion()
    val phase =
        when {
            state.isLoading && state.album == null -> AlbumBodyPhase.LOADING
            state.errorMessage != null && state.album == null -> AlbumBodyPhase.ERROR
            else -> AlbumBodyPhase.CONTENT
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
            label = "album_phase",
        ) { targetPhase ->
            when (targetPhase) {
                AlbumBodyPhase.LOADING ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        LoadingStateView("Loading album…", modifier = Modifier.fillMaxSize())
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
                                text = state.album?.type ?: "Album",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    }
                AlbumBodyPhase.ERROR ->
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
                                text = state.album?.type ?: "Album",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        ErrorStateView(state.errorMessage ?: "Failed to load album.", onRetry = onRetry)
                    }
                AlbumBodyPhase.CONTENT -> {
                    val album = state.album ?: return@AnimatedContent
                    var heroMenuOpen by remember(album.albumId) { mutableStateOf(false) }
                    var showAlbumAbout by remember(album.albumId) { mutableStateOf(false) }
                    if (showAlbumAbout) {
                        AboutMediaDialog(
                            info = albumAboutInfo(album),
                            onDismiss = { showAlbumAbout = false },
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
                            item(key = "album_cover", contentType = "album_cover") {
                                CatalogHeroCover(
                                    artworkUrl = album.artworkUrl,
                                    contentDescription = album.title,
                                    placeholderIcon = AnsimuzIcons.Disc,
                                )
                            }
                            item(key = "album_header", contentType = "album_header") {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = album.title,
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val headerArtists =
                                        remember(album.artists) {
                                            ArtistNameSupport.expandArtistRefs(album.artists)
                                        }
                                    if (headerArtists.isNotEmpty()) {
                                        Spacer(Modifier.height(4.dp))
                                        AlbumArtistsRow(
                                            artists = headerArtists,
                                            onOpenArtistRef = onOpenArtistRef,
                                        )
                                    }
                                    val meta =
                                        listOfNotNull(
                                            album.type?.takeIf { it.isNotBlank() },
                                            album.year?.takeIf { it.isNotBlank() },
                                            "${album.trackCount} tracks",
                                        ).joinToString(" · ")
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (!album.description.isNullOrBlank()) {
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            text = album.description,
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
                                            onClick = { onPlayAlbum(album, 0, false) },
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
                                            onClick = { onPlayAlbum(album, 0, true) },
                                            shape = RoundedCornerShape(20.dp),
                                        ) {
                                            Icon(
                                                imageVector = AnsimuzIcons.Shuffle,
                                                contentDescription = "Shuffle",
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = { onAddAlbumToQueue(album) },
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

                            if (album.tracks.isEmpty()) {
                                item(key = "album_empty", contentType = "album_empty") {
                                    Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                                        EmptyStateView(title = "No tracks in this album")
                                    }
                                }
                            } else {
                                itemsIndexed(
                                    items = album.tracks,
                                    key = { idx, t -> "alb:$idx:${t.providerId ?: t.title}" },
                                    contentType = { _, _ -> "album_track" },
                                ) { index, track ->
                                    CatalogTrackRow(
                                        track = track,
                                        showTrackNumber = true,
                                        liked = isTrackLiked(track),
                                        isCached = { isTrackCached(track) },
                                        onRemoveFromCache = { onRemoveTrackFromCache(track) },
                                        customPlaylists = customPlaylists,
                                        onToggleLike = { onToggleTrackLike(track) },
                                        onPlay = { onPlayAlbum(album, index, false) },
                                        onQueue = { onQueueTrack(track) },
                                        onPlayNext = { onPlayNextTrack(track) },
                                        onAddToCustomPlaylist = { playlist ->
                                            onAddTrackToCustomPlaylist(playlist, track)
                                        },
                                        onCreateCustomPlaylist = { name, coverUri, gradientIndex ->
                                            onCreateCustomPlaylistWithTrack(name, coverUri, gradientIndex, track)
                                        },
                                        onViewArtist = resolveViewArtistCallback(track, onViewTrackArtists),
                                        viewArtistLabel = trackViewArtistLabel(track),
                                        onLoadSongAbout = onLoadSongAbout,
                                        modifier = Modifier.padding(horizontal = 18.dp),
                                    )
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
                                contentDescription = "Options for ${album.title}",
                                onClick = { heroMenuOpen = true },
                            )
                            CatalogOptionsMenu(
                                expanded = heroMenuOpen,
                                liked = isAlbumLiked(album),
                                likeLabel = if (isAlbumLiked(album)) "Unlike Album" else "Like Album",
                                onToggleLike = { onToggleAlbumLike(album) },
                                onAbout = { showAlbumAbout = true },
                                onDismissRequest = { heroMenuOpen = false },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumArtistsRow(
    artists: List<CatalogArtistRef>,
    onOpenArtistRef: (CatalogArtistRef) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.Center,
    ) {
        artists.forEachIndexed { idx, artist ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = artist.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                enabled = artist.name.isNotBlank(),
                            ) {
                                onOpenArtistRef(artist)
                            }.padding(horizontal = 3.dp, vertical = 4.dp),
                )
                if (idx < artists.lastIndex) {
                    Text(
                        text = ",",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 3.dp),
                    )
                }
            }
        }
    }
}

private fun resolveViewArtistCallback(
    track: MusicCatalogTrack,
    onViewTrackArtists: ((MusicCatalogTrack) -> Unit)?,
): (() -> Unit)? =
    onViewTrackArtists
        ?.takeIf { track.artists.isNotEmpty() }
        ?.let { handler -> { handler(track) } }

private fun trackViewArtistLabel(track: MusicCatalogTrack): String =
    if (track.artists.size > 1) "View artists" else "View artist"
