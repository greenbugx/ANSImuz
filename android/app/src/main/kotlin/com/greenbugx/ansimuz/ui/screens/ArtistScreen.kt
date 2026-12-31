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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.library.CustomPlaylist
import com.greenbugx.ansimuz.music.ArtistReleaseSection
import com.greenbugx.ansimuz.music.MusicAlbumSummary
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.SongAboutDetails
import com.greenbugx.ansimuz.ui.components.AboutSongDialog
import com.greenbugx.ansimuz.ui.components.AddToPlaylistDialog
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.CatalogHeroBackButton
import com.greenbugx.ansimuz.ui.components.CatalogHeroCover
import com.greenbugx.ansimuz.ui.components.ErrorStateView
import com.greenbugx.ansimuz.ui.components.LoadingStateView
import com.greenbugx.ansimuz.ui.components.SongOptionsMenu
import com.greenbugx.ansimuz.ui.components.StatusPill
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.components.rememberRemoveFromCacheEnabled
import com.greenbugx.ansimuz.ui.state.ArtistUiState
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.LocalAnsimuzTypography
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

private enum class ArtistBodyPhase { LOADING, ERROR, CONTENT }

@Composable
fun ArtistScreen(
    state: ArtistUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onPlayTrack: (MusicCatalogTrack) -> Unit,
    onQueueTrack: (MusicCatalogTrack) -> Unit,
    onPlayNextTrack: (MusicCatalogTrack) -> Unit = {},
    isTrackLiked: (MusicCatalogTrack) -> Boolean = { false },
    onToggleTrackLike: (MusicCatalogTrack) -> Unit = {},
    isTrackCached: (MusicCatalogTrack) -> Boolean = { false },
    onRemoveTrackFromCache: (MusicCatalogTrack) -> Unit = {},
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onAddTrackToCustomPlaylist: (CustomPlaylist, MusicCatalogTrack) -> Unit = { _, _ -> },
    onCreateCustomPlaylistWithTrack: (String, Uri?, Int, MusicCatalogTrack) -> Unit = { _, _, _, _ -> },
    onOpenAlbum: (String) -> Unit,
    onLoadAllReleases: (ArtistReleaseSection) -> Unit,
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var expandBio by remember(state.artistId) { mutableStateOf(false) }
    val reducedMotion = rememberReducedMotion()
    val phase =
        when {
            state.isLoading && state.artist == null -> ArtistBodyPhase.LOADING
            state.errorMessage != null && state.artist == null -> ArtistBodyPhase.ERROR
            else -> ArtistBodyPhase.CONTENT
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
            label = "artist_phase",
        ) { targetPhase ->
            when (targetPhase) {
                ArtistBodyPhase.LOADING ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        LoadingStateView("Loading artist…", modifier = Modifier.fillMaxSize())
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
                                text = state.artist?.name ?: "Artist",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                ArtistBodyPhase.ERROR ->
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
                                text = state.artist?.name ?: "Artist",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ErrorStateView(state.errorMessage ?: "Failed to load artist.", onRetry = onRetry)
                    }
                ArtistBodyPhase.CONTENT -> {
                    val artist = state.artist ?: return@AnimatedContent
                    val eps = state.allEps ?: artist.eps
                    val albums = state.allAlbums ?: artist.albums
                    val singles = state.allSingles ?: artist.singles

                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding =
                                PaddingValues(
                                    bottom = bottomPadding.calculateBottomPadding() + 24.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            item(key = "artist_cover", contentType = "artist_cover") {
                                CatalogHeroCover(
                                    artworkUrl = artist.artworkUrl,
                                    contentDescription = artist.name,
                                    placeholderIcon = AnsimuzIcons.Person,
                                )
                            }
                            item(key = "artist_header", contentType = "artist_header") {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 18.dp),
                                ) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = artist.name,
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val stats =
                                        listOfNotNull(
                                            artist.monthlyListeners?.let { "$it monthly" },
                                            artist.subscribers?.let { "$it subscribers" },
                                            artist.views,
                                        ).joinToString(" · ")
                                    if (stats.isNotBlank()) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = stats,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }

                            if (!artist.description.isNullOrBlank()) {
                                item(key = "artist_bio", contentType = "artist_bio") {
                                    Text(
                                        text = artist.description,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = if (expandBio) Int.MAX_VALUE else 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier =
                                            Modifier
                                                .padding(horizontal = 18.dp)
                                                .then(
                                                    if (reducedMotion) {
                                                        Modifier
                                                    } else {
                                                        Modifier.animateContentSize(AnsimuzMotion.sizeChangeSpring())
                                                    },
                                                ).clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null,
                                                ) { expandBio = !expandBio },
                                    )
                                }
                            }

                            if (artist.topTracks.isNotEmpty()) {
                                item(key = "artist_top_tracks_header", contentType = "artist_section_header") {
                                    Text(
                                        text = "Top tracks",
                                        style = LocalAnsimuzTypography.current.sectionHeader,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp),
                                    )
                                }
                                items(
                                    items = artist.topTracks,
                                    key = { "top:${it.position}:${it.providerId ?: it.title}" },
                                    contentType = { "artist_track" },
                                ) { track ->
                                    CatalogTrackRow(
                                        track = track,
                                        showTrackNumber = false,
                                        liked = isTrackLiked(track),
                                        isCached = { isTrackCached(track) },
                                        onRemoveFromCache = { onRemoveTrackFromCache(track) },
                                        customPlaylists = customPlaylists,
                                        onToggleLike = { onToggleTrackLike(track) },
                                        onPlay = { onPlayTrack(track) },
                                        onQueue = { onQueueTrack(track) },
                                        onPlayNext = { onPlayNextTrack(track) },
                                        onAddToCustomPlaylist = { playlist ->
                                            onAddTrackToCustomPlaylist(playlist, track)
                                        },
                                        onCreateCustomPlaylist = { name, coverUri, gradientIndex ->
                                            onCreateCustomPlaylistWithTrack(name, coverUri, gradientIndex, track)
                                        },
                                        onLoadSongAbout = onLoadSongAbout,
                                        modifier = Modifier.padding(horizontal = 18.dp),
                                    )
                                }
                            }

                            if (eps.isNotEmpty()) {
                                item(key = "artist_eps_header", contentType = "artist_section_header") {
                                    Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                                        ReleaseSectionHeader(
                                            title = "EP's",
                                            showLoadAll =
                                                state.allEps == null && !artist.epsParams.isNullOrBlank(),
                                            isLoading = state.isLoadingReleases,
                                            onLoadAll = { onLoadAllReleases(ArtistReleaseSection.EPS) },
                                        )
                                    }
                                }
                                item(key = "artist_eps_row", contentType = "artist_releases_row") {
                                    ReleaseHorizontalRow(items = eps, onOpenAlbum = onOpenAlbum)
                                }
                            }

                            if (albums.isNotEmpty()) {
                                item(key = "artist_albums_header", contentType = "artist_section_header") {
                                    Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                                        ReleaseSectionHeader(
                                            title = "Albums",
                                            showLoadAll =
                                                state.allAlbums == null && !artist.albumsParams.isNullOrBlank(),
                                            isLoading = state.isLoadingReleases,
                                            onLoadAll = { onLoadAllReleases(ArtistReleaseSection.ALBUMS) },
                                        )
                                    }
                                }
                                item(key = "artist_albums_row", contentType = "artist_releases_row") {
                                    ReleaseHorizontalRow(items = albums, onOpenAlbum = onOpenAlbum)
                                }
                            }

                            if (singles.isNotEmpty()) {
                                item(key = "artist_singles_header", contentType = "artist_section_header") {
                                    Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                                        ReleaseSectionHeader(
                                            title = "Singles",
                                            showLoadAll =
                                                state.allSingles == null && !artist.singlesParams.isNullOrBlank(),
                                            isLoading = state.isLoadingReleases,
                                            onLoadAll = { onLoadAllReleases(ArtistReleaseSection.SINGLES) },
                                        )
                                    }
                                }
                                item(key = "artist_singles_row", contentType = "artist_releases_row") {
                                    ReleaseHorizontalRow(items = singles, onOpenAlbum = onOpenAlbum)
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
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseSectionHeader(
    title: String,
    showLoadAll: Boolean,
    isLoading: Boolean,
    onLoadAll: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = LocalAnsimuzTypography.current.sectionHeader,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (showLoadAll) {
            if (isLoading) {
                TextButton(onClick = {}, enabled = false) {
                    Text("Loading…")
                }
            } else {
                TextButton(onClick = onLoadAll) {
                    Text("Show all")
                }
            }
        }
    }
}

@Composable
private fun ReleaseHorizontalRow(
    items: List<MusicAlbumSummary>,
    onOpenAlbum: (String) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(
            items = items,
            key = { idx, it -> "${it.albumId ?: it.title}:$idx" },
            contentType = { _, _ -> "release_card" },
        ) { _, album ->
            Column(
                modifier =
                    Modifier
                        .width(136.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = !album.albumId.isNullOrBlank(),
                        ) {
                            album.albumId?.let(onOpenAlbum)
                        },
            ) {
                AnsimuzArtwork(
                    url = album.artworkUrl,
                    contentDescription = album.title,
                    sizeTier = ArtworkSizeTier.MEDIUM,
                    shape = RoundedCornerShape(18.dp),
                    placeholderIcon = AnsimuzIcons.Disc,
                    placeholderIconSize = 30.dp,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = album.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(album.type, album.year).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CatalogTrackRow(
    track: MusicCatalogTrack,
    showTrackNumber: Boolean,
    liked: Boolean,
    onToggleLike: () -> Unit,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onPlayNext: () -> Unit,
    modifier: Modifier = Modifier,
    customPlaylists: List<CustomPlaylist> = emptyList(),
    onAddToCustomPlaylist: (CustomPlaylist) -> Unit = {},
    onCreateCustomPlaylist: (String, Uri?, Int) -> Unit = { _, _, _ -> },
    onViewArtist: (() -> Unit)? = null,
    viewArtistLabel: String = "View artist",
    isCached: () -> Boolean = { false },
    onRemoveFromCache: () -> Unit = {},
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
) {
    val playable = track.isPlayable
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
            initialPlays = track.playCount,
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
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .alpha(if (playable) 1f else 0.58f)
                .clickable(enabled = playable, onClick = onPlay)
                .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showTrackNumber) {
            Text(
                text = (track.trackNumber ?: (track.position + 1)).toString(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(22.dp),
            )
        }
        // Album rows keep their track number and still show artwork.
        AnsimuzArtwork(
            url = track.artworkUrl,
            contentDescription = track.title,
            sizeTier = ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleSmall,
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
            if (!playable) {
                Spacer(Modifier.height(4.dp))
                StatusPill(text = track.unavailableReason ?: "Unavailable")
            }
        }
        if (playable) {
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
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
                    onViewArtist = onViewArtist,
                    viewArtistLabel = viewArtistLabel,
                    onRemoveFromCache = onRemoveFromCache,
                    removeFromCacheEnabled = removeFromCacheEnabled,
                    onAbout = { showAbout = true },
                    onDismissRequest = { menuOpen = false },
                )
            }
        }
    }
}
