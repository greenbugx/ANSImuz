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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.music.MusicAlbum
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.EmptyStateView
import com.greenbugx.ansimuz.ui.components.ErrorStateView
import com.greenbugx.ansimuz.ui.components.LoadingStateView
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.state.AlbumUiState

@Composable
fun AlbumScreen(
    state: AlbumUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onPlayAlbum: (MusicAlbum, Int, Boolean) -> Unit,
    onAddAlbumToQueue: (MusicAlbum) -> Unit,
    onQueueTrack: (MusicCatalogTrack) -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var expandDesc by remember(state.albumId) { mutableStateOf(false) }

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
                text = state.album?.type ?: "Album",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        when {
            state.isLoading && state.album == null -> LoadingStateView("Loading album…")
            state.errorMessage != null && state.album == null -> ErrorStateView(state.errorMessage, onRetry = onRetry)
            state.album != null -> {
                val album = state.album
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 6.dp,
                        bottom = bottomPadding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            AnsimuzArtwork(
                                url = album.artworkUrl,
                                contentDescription = album.title,
                                sizeTier = ArtworkSizeTier.LARGE,
                                shape = RoundedCornerShape(26.dp),
                                placeholderIcon = AnsimuzIcons.Disc,
                                placeholderIconSize = 48.dp,
                                modifier = Modifier
                                    .widthIn(max = 220.dp)
                                    .fillMaxWidth()
                                    .aspectRatio(1f),
                            )
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = album.title,
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (album.artists.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(album.artists) { artist ->
                                        Text(
                                            text = artist.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.clickable(enabled = !artist.artistId.isNullOrBlank()) {
                                                artist.artistId?.let(onOpenArtist)
                                            },
                                        )
                                    }
                                }
                            }
                            val meta = listOfNotNull(
                                album.type,
                                album.year,
                                "${album.trackCount} tracks",
                                album.durationMs?.let { formatDurationMs(it) },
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
                                    modifier = Modifier.clickable { expandDesc = !expandDesc },
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { onPlayAlbum(album, 0, false) },
                                    shape = RoundedCornerShape(20.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                ) {
                                    Text("Play")
                                }
                                OutlinedButton(
                                    onClick = { onPlayAlbum(album, 0, true) },
                                    shape = RoundedCornerShape(20.dp),
                                ) {
                                    Text("Shuffle")
                                }
                                OutlinedButton(
                                    onClick = { onAddAlbumToQueue(album) },
                                    shape = RoundedCornerShape(20.dp),
                                ) {
                                    Text("Queue")
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }

                    if (album.tracks.isEmpty()) {
                        item {
                            EmptyStateView(title = "No tracks in this album")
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
                                onPlay = { onPlayAlbum(album, index, false) },
                                onQueue = { onQueueTrack(track) },
                            )
                        }
                    }
                }
            }
        }
    }
}
