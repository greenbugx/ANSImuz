package com.greenbugx.ansimuz.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import com.greenbugx.ansimuz.music.ArtistReleaseSection
import com.greenbugx.ansimuz.music.MusicAlbumSummary
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.ErrorStateView
import com.greenbugx.ansimuz.ui.components.LoadingStateView
import com.greenbugx.ansimuz.ui.components.StatusPill
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.state.ArtistUiState

@Composable
fun ArtistScreen(
    state: ArtistUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onPlayTrack: (MusicCatalogTrack) -> Unit,
    onQueueTrack: (MusicCatalogTrack) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onLoadAllReleases: (ArtistReleaseSection) -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var expandBio by remember(state.artistId) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(AnsimuzIcons.ArrowBack, contentDescription = "Back", tint = MaterialTheme.colorScheme.onBackground)
            }
            Text(
                text = state.artist?.name ?: "Artist",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        when {
            state.isLoading && state.artist == null -> LoadingStateView("Loading artist…")
            state.errorMessage != null && state.artist == null -> ErrorStateView(state.errorMessage, onRetry = onRetry)
            state.artist != null -> {
                val artist = state.artist
                val albums = state.allAlbums ?: artist.albums
                val singles = state.allSingles ?: artist.singles

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 6.dp,
                        bottom = bottomPadding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AnsimuzArtwork(
                                url = artist.artworkUrl,
                                contentDescription = artist.name,
                                sizeTier = ArtworkSizeTier.LARGE,
                                shape = RoundedCornerShape(24.dp),
                                placeholderIcon = AnsimuzIcons.Person,
                                placeholderIconSize = 40.dp,
                                modifier = Modifier.size(96.dp),
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = artist.name,
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val stats = listOfNotNull(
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
                    }

                    if (!artist.description.isNullOrBlank()) {
                        item {
                            Text(
                                text = artist.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = if (expandBio) Int.MAX_VALUE else 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { expandBio = !expandBio },
                            )
                        }
                    }

                    if (artist.topTracks.isNotEmpty()) {
                        item {
                            Text(
                                text = "top tracks",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(top = 6.dp),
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
                                onPlay = { onPlayTrack(track) },
                                onQueue = { onQueueTrack(track) },
                            )
                        }
                    }

                    if (albums.isNotEmpty()) {
                        item {
                            ReleaseSectionHeader(
                                title = "albums",
                                showLoadAll = state.allAlbums == null && !artist.albumsParams.isNullOrBlank(),
                                isLoading = state.isLoadingReleases,
                                onLoadAll = { onLoadAllReleases(ArtistReleaseSection.ALBUMS) },
                            )
                        }
                        item {
                            ReleaseHorizontalRow(items = albums, onOpenAlbum = onOpenAlbum)
                        }
                    }

                    if (singles.isNotEmpty()) {
                        item {
                            ReleaseSectionHeader(
                                title = "singles",
                                showLoadAll = state.allSingles == null && !artist.singlesParams.isNullOrBlank(),
                                isLoading = state.isLoadingReleases,
                                onLoadAll = { onLoadAllReleases(ArtistReleaseSection.SINGLES) },
                            )
                        }
                        item {
                            ReleaseHorizontalRow(items = singles, onOpenAlbum = onOpenAlbum)
                        }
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
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (showLoadAll) {
            if (isLoading) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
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
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(
            items = items,
            key = { it.albumId ?: it.title },
            contentType = { "release_card" },
        ) { album ->
            Column(
                modifier = Modifier
                    .width(136.dp)
                    .clickable(enabled = !album.albumId.isNullOrBlank()) {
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
                    modifier = Modifier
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
    onPlay: () -> Unit,
    onQueue: () -> Unit,
) {
    val playable = track.isPlayable
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .alpha(if (playable) 1f else 0.58f)
            .clickable(enabled = playable, onClick = onPlay)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showTrackNumber) {
            Text(
                text = (track.trackNumber ?: (track.position + 1)).toString(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(26.dp),
            )
        } else {
            AnsimuzArtwork(
                url = track.artworkUrl,
                contentDescription = track.title,
                sizeTier = ArtworkSizeTier.SMALL,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.size(44.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(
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
            IconButton(onClick = onQueue, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = AnsimuzIcons.Add,
                    contentDescription = "Add ${track.title} to queue",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
