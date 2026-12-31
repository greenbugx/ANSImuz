package com.greenbugx.ansimuz.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.library.CustomPlaylist
import com.greenbugx.ansimuz.library.LibraryTrackItem
import com.greenbugx.ansimuz.music.SongAboutDetails
import com.greenbugx.ansimuz.ui.components.AboutSongDialog
import com.greenbugx.ansimuz.ui.components.AddToPlaylistDialog
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.CatalogHeroActionButton
import com.greenbugx.ansimuz.ui.components.CatalogHeroBackButton
import com.greenbugx.ansimuz.ui.components.CustomPlaylistCoverArt
import com.greenbugx.ansimuz.ui.components.EmptyStateView
import com.greenbugx.ansimuz.ui.components.LikedSongsCoverArt
import com.greenbugx.ansimuz.ui.components.SongOptionsMenu
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.components.rememberRemoveFromCacheEnabled

@Composable
fun LikedSongsScreen(
    tracks: List<LibraryTrackItem>,
    customPlaylists: List<CustomPlaylist>,
    onBack: () -> Unit,
    onPlayAll: (Int, Boolean) -> Unit,
    onAddAllToQueue: () -> Unit,
    onToggleTrackLike: (LibraryTrackItem) -> Unit,
    onQueueTrack: (LibraryTrackItem) -> Unit,
    onPlayNextTrack: (LibraryTrackItem) -> Unit,
    onAddTrackToCustomPlaylist: (CustomPlaylist, LibraryTrackItem) -> Unit,
    onCreateCustomPlaylistWithTrack: (name: String, coverUri: Uri?, gradientIndex: Int, LibraryTrackItem) -> Unit,
    isTrackCached: (LibraryTrackItem) -> Boolean = { false },
    onRemoveTrackFromCache: (LibraryTrackItem) -> Unit = {},
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomPadding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "liked_hero", contentType = "library_hero") {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(350.dp),
                ) {
                    LikedSongsCoverArt(
                        shape = RoundedCornerShape(bottomStart = 40.dp, bottomEnd = 40.dp),
                        iconSize = 80.dp,
                        modifier = Modifier.fillMaxSize(),
                    )
                    HeroTopScrim(modifier = Modifier.align(Alignment.TopCenter))
                }
            }

            item(key = "liked_meta", contentType = "library_meta") {
                LibraryCollectionHeader(
                    title = "Liked Songs",
                    subtitle = if (tracks.size == 1) "1 song" else "${tracks.size} songs",
                    hasTracks = tracks.isNotEmpty(),
                    onPlay = { onPlayAll(0, false) },
                    onShuffle = { onPlayAll(0, true) },
                    onQueueAll = onAddAllToQueue,
                )
            }

            if (tracks.isEmpty()) {
                item(key = "liked_empty", contentType = "library_empty") {
                    Box(modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                        EmptyStateView(
                            title = "No liked songs yet",
                            subtitle = "Like any song and it will appear here.",
                        )
                    }
                }
            } else {
                itemsIndexed(
                    items = tracks,
                    key = { _, item -> "liked:${item.trackKey}" },
                    contentType = { _, _ -> "library_track_row" },
                ) { index, track ->
                    LibraryTrackRow(
                        track = track,
                        liked = true,
                        customPlaylists = customPlaylists,
                        onToggleLike = { onToggleTrackLike(track) },
                        onPlay = { onPlayAll(index, false) },
                        onQueue = { onQueueTrack(track) },
                        onPlayNext = { onPlayNextTrack(track) },
                        onAddToCustomPlaylist = { playlist -> onAddTrackToCustomPlaylist(playlist, track) },
                        onCreateCustomPlaylist = { name, coverUri, gradientIndex ->
                            onCreateCustomPlaylistWithTrack(name, coverUri, gradientIndex, track)
                        },
                        isCached = { isTrackCached(track) },
                        onRemoveFromCache = { onRemoveTrackFromCache(track) },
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
    }
}

@Composable
fun CustomPlaylistScreen(
    playlist: CustomPlaylist?,
    allCustomPlaylists: List<CustomPlaylist>,
    isTrackLiked: (LibraryTrackItem) -> Boolean,
    onBack: () -> Unit,
    onDeletePlaylist: (CustomPlaylist) -> Unit,
    onPlayAll: (Int, Boolean) -> Unit,
    onAddAllToQueue: () -> Unit,
    onToggleTrackLike: (LibraryTrackItem) -> Unit,
    onQueueTrack: (LibraryTrackItem) -> Unit,
    onPlayNextTrack: (LibraryTrackItem) -> Unit,
    onRemoveTrack: (LibraryTrackItem) -> Unit,
    onAddTrackToCustomPlaylist: (CustomPlaylist, LibraryTrackItem) -> Unit,
    onCreateCustomPlaylistWithTrack: (name: String, coverUri: Uri?, gradientIndex: Int, LibraryTrackItem) -> Unit,
    isTrackCached: (LibraryTrackItem) -> Boolean = { false },
    onRemoveTrackFromCache: (LibraryTrackItem) -> Unit = {},
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    if (playlist == null) {
        Box(
            modifier =
                modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            EmptyStateView(title = "Playlist not found")
            CatalogHeroBackButton(
                onClick = onBack,
                modifier =
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
            )
        }
        return
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomPadding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "custom_hero_${playlist.playlistId}", contentType = "library_hero") {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(350.dp),
                ) {
                    CustomPlaylistCoverArt(
                        title = playlist.name,
                        customCoverUri = playlist.customCoverUri,
                        gradientIndex = playlist.gradientIndex,
                        collageCovers = playlist.collageCovers,
                        sizeTier = ArtworkSizeTier.LARGE,
                        shape = RoundedCornerShape(bottomStart = 40.dp, bottomEnd = 40.dp),
                        placeholderIconSize = 72.dp,
                        modifier = Modifier.fillMaxSize(),
                    )
                    HeroTopScrim(modifier = Modifier.align(Alignment.TopCenter))
                }
            }

            item(key = "custom_meta_${playlist.playlistId}", contentType = "library_meta") {
                LibraryCollectionHeader(
                    title = playlist.name,
                    subtitle = if (playlist.tracks.size == 1) "1 song" else "${playlist.tracks.size} songs",
                    hasTracks = playlist.tracks.isNotEmpty(),
                    onPlay = { onPlayAll(0, false) },
                    onShuffle = { onPlayAll(0, true) },
                    onQueueAll = onAddAllToQueue,
                )
            }

            if (playlist.tracks.isEmpty()) {
                item(key = "custom_empty", contentType = "library_empty") {
                    Box(modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                        EmptyStateView(
                            title = "No songs in this playlist",
                            subtitle = "Use \"Add to playlist\" from any song menu to add tracks.",
                        )
                    }
                }
            } else {
                itemsIndexed(
                    items = playlist.tracks,
                    key = { _, item -> "cpl:${playlist.playlistId}:${item.trackKey}" },
                    contentType = { _, _ -> "library_track_row" },
                ) { index, track ->
                    LibraryTrackRow(
                        track = track,
                        liked = isTrackLiked(track),
                        customPlaylists = allCustomPlaylists,
                        onToggleLike = { onToggleTrackLike(track) },
                        onPlay = { onPlayAll(index, false) },
                        onQueue = { onQueueTrack(track) },
                        onPlayNext = { onPlayNextTrack(track) },
                        onAddToCustomPlaylist = { target -> onAddTrackToCustomPlaylist(target, track) },
                        onCreateCustomPlaylist = { name, coverUri, gradientIndex ->
                            onCreateCustomPlaylistWithTrack(name, coverUri, gradientIndex, track)
                        },
                        onRemoveFromPlaylist = { onRemoveTrack(track) },
                        isCached = { isTrackCached(track) },
                        onRemoveFromCache = { onRemoveTrackFromCache(track) },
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
        CatalogHeroActionButton(
            icon = AnsimuzIcons.Delete,
            contentDescription = "Delete ${playlist.name}",
            onClick = {
                onDeletePlaylist(playlist)
                onBack()
            },
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
        )
    }
}

@Composable
fun LibraryPlaceholderSubScreen(
    title: String,
    emptyTitle: String,
    emptySubtitle: String,
    onBack: () -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .padding(bottom = bottomPadding.calculateBottomPadding()),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = AnsimuzIcons.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            EmptyStateView(
                title = emptyTitle,
                subtitle = emptySubtitle,
            )
        }
    }
}

@Composable
private fun HeroTopScrim(modifier: Modifier = Modifier) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(108.dp)
                .background(
                    Brush.verticalGradient(
                        colors =
                            listOf(
                                Color.Black.copy(alpha = 0.44f),
                                Color.Transparent,
                            ),
                    ),
                ),
    )
}

@Composable
private fun LibraryCollectionHeader(
    title: String,
    subtitle: String,
    hasTracks: Boolean,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onQueueAll: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hasTracks) {
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onPlay,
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
                    onClick = onShuffle,
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.Shuffle,
                        contentDescription = "Shuffle",
                        modifier = Modifier.size(20.dp),
                    )
                }
                OutlinedButton(
                    onClick = onQueueAll,
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.QueueMusic,
                        contentDescription = "Queue",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun LibraryTrackRow(
    track: LibraryTrackItem,
    liked: Boolean,
    customPlaylists: List<CustomPlaylist>,
    onToggleLike: () -> Unit,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToCustomPlaylist: (CustomPlaylist) -> Unit,
    onCreateCustomPlaylist: (name: String, coverUri: Uri?, gradientIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    isCached: () -> Boolean = { false },
    onRemoveFromCache: () -> Unit = {},
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
) {
    val playable = !track.sourceUrl.isNullOrBlank() || !track.videoId.isNullOrBlank()
    var menuOpen by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showAddToPlaylist by remember { mutableStateOf(false) }

    if (showAbout) {
        AboutSongDialog(
            title = track.title,
            subtitle = track.artist.takeIf { it.isNotBlank() },
            artworkUrl = track.artworkUrl,
            videoId = track.videoId,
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
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .alpha(if (playable) 1f else 0.58f)
                .clickable(enabled = playable, onClick = onPlay)
                .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
                    track.artist.takeIf { it.isNotBlank() },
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
        if (onRemoveFromPlaylist != null) {
            IconButton(
                onClick = onRemoveFromPlaylist,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = AnsimuzIcons.Delete,
                    contentDescription = "Remove ${track.title} from playlist",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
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
                    onRemoveFromCache = onRemoveFromCache,
                    removeFromCacheEnabled = removeFromCacheEnabled,
                    onAbout = { showAbout = true },
                    onDismissRequest = { menuOpen = false },
                )
            }
        }
    }
}
