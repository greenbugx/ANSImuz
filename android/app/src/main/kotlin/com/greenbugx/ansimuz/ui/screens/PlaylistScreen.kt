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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.MusicPlaylist
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.EmptyStateView
import com.greenbugx.ansimuz.ui.components.ErrorStateView
import com.greenbugx.ansimuz.ui.components.LoadingStateView
import com.greenbugx.ansimuz.ui.state.PlaylistUiState

@Composable
fun PlaylistScreen(
    state: PlaylistUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onPlayPlaylist: (MusicPlaylist, Int, Boolean) -> Unit,
    onAddPlaylistToQueue: (MusicPlaylist) -> Unit,
    onQueueTrack: (MusicCatalogTrack) -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var expandDesc by remember(state.playlistId) { mutableStateOf(false) }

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
                text = "Playlist",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        when {
            state.isLoading && state.playlist == null -> LoadingStateView("Loading playlist…")
            state.errorMessage != null && state.playlist == null -> ErrorStateView(state.errorMessage, onRetry = onRetry)
            state.playlist != null -> {
                val playlist = state.playlist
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
                                url = playlist.artworkUrl,
                                contentDescription = playlist.title,
                                sizeTier = ArtworkSizeTier.LARGE,
                                shape = RoundedCornerShape(26.dp),
                                placeholderIcon = AnsimuzIcons.QueueMusic,
                                placeholderIconSize = 48.dp,
                                modifier = Modifier
                                    .widthIn(max = 220.dp)
                                    .fillMaxWidth()
                                    .aspectRatio(1f),
                            )
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = playlist.title,
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = listOfNotNull(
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
                                    modifier = Modifier.clickable { expandDesc = !expandDesc },
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { onPlayPlaylist(playlist, 0, false) },
                                    shape = RoundedCornerShape(20.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                ) {
                                    Text("Play")
                                }
                                OutlinedButton(
                                    onClick = { onPlayPlaylist(playlist, 0, true) },
                                    shape = RoundedCornerShape(20.dp),
                                ) {
                                    Text("Shuffle")
                                }
                                OutlinedButton(
                                    onClick = { onAddPlaylistToQueue(playlist) },
                                    shape = RoundedCornerShape(20.dp),
                                ) {
                                    Text("Queue")
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }

                    if (playlist.tracks.isEmpty()) {
                        item {
                            EmptyStateView(title = "This playlist is empty")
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
                                onPlay = { onPlayPlaylist(playlist, index, false) },
                                onQueue = { onQueueTrack(track) },
                            )
                        }
                    }

                    if (playlist.hasMore || state.isLoadingMore || state.paginationError != null) {
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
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
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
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
            }
        }
    }
}
