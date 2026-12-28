package com.greenbugx.ansimuz.ui.screens

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.R
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.CreatePlaylistDialog
import com.greenbugx.ansimuz.ui.components.CustomPlaylistCoverArt
import com.greenbugx.ansimuz.ui.components.LikedSongsCoverArt
import com.greenbugx.ansimuz.ui.state.LibraryUiState
import com.greenbugx.ansimuz.ui.theme.LocalAnsimuzTypography
import com.greenbugx.ansimuz.ui.theme.fadingHorizontalEdges

@Composable
fun LibraryScreen(
    state: LibraryUiState,
    onOpenDownloads: () -> Unit,
    onOpenLocalMusic: () -> Unit,
    onOpenLikedSongs: () -> Unit,
    onOpenCustomPlaylist: (String) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onCreatePlaylist: (name: String, pickedCoverUri: Uri?, gradientIndex: Int) -> Unit,
    onImportPlaylistClick: () -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var showCreatePlaylist by remember { mutableStateOf(false) }

    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            onCreate = onCreatePlaylist,
            onDismiss = { showCreatePlaylist = false },
        )
    }

    LazyColumn(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        contentPadding =
            PaddingValues(
                top = 12.dp,
                bottom = bottomPadding.calculateBottomPadding() + 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item(key = "library_header", contentType = "library_header") {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "Library",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LibraryShortcutCard(
                        icon = AnsimuzIcons.Download,
                        label = "Downloads",
                        onClick = onOpenDownloads,
                        modifier = Modifier.weight(1f),
                    )
                    LibraryShortcutCard(
                        icon = AnsimuzIcons.FolderMusic,
                        label = "Local Music",
                        onClick = onOpenLocalMusic,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item(key = "playlists_section", contentType = "playlists_section") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Playlists",
                    style = LocalAnsimuzTypography.current.sectionHeader,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )

                LazyRow(
                    modifier = Modifier.fadingHorizontalEdges(14.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    item(key = "liked_songs", contentType = "liked_songs_card") {
                        LibrarySquareShelfCard(
                            title = "Liked Songs",
                            subtitle = songCountLabel(state.likedSongs.size),
                            onClick = onOpenLikedSongs,
                        ) {
                            LikedSongsCoverArt(
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    items(
                        items = state.customPlaylists,
                        key = { it.playlistId },
                        contentType = { "custom_playlist_card" },
                    ) { playlist ->
                        LibrarySquareShelfCard(
                            title = playlist.name,
                            subtitle = songCountLabel(playlist.tracks.size),
                            onClick = { onOpenCustomPlaylist(playlist.playlistId) },
                        ) {
                            CustomPlaylistCoverArt(
                                title = playlist.name,
                                customCoverUri = playlist.customCoverUri,
                                gradientIndex = playlist.gradientIndex,
                                collageCovers = playlist.collageCovers,
                                sizeTier = ArtworkSizeTier.MEDIUM,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    items(
                        items = state.likedPlaylists,
                        key = { "liked_pl:${it.playlistId}" },
                        contentType = { "liked_playlist_card" },
                    ) { playlist ->
                        val subtitle =
                            playlist.owner?.takeIf { it.isNotBlank() }
                                ?: playlist.trackCount?.let { "$it tracks" }
                                ?: "Playlist"
                        LibrarySquareShelfCard(
                            title = playlist.title,
                            subtitle = subtitle,
                            onClick = { onOpenPlaylist(playlist.playlistId) },
                        ) {
                            AnsimuzArtwork(
                                url = playlist.artworkUrl,
                                contentDescription = playlist.title,
                                sizeTier = ArtworkSizeTier.MEDIUM,
                                shape = RoundedCornerShape(16.dp),
                                placeholderIcon = AnsimuzIcons.QueueMusic,
                                placeholderIconSize = 32.dp,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    item(key = "create_playlist", contentType = "create_playlist_card") {
                        LibrarySquareShelfCard(
                            title = "Create playlist",
                            subtitle = "Custom mix",
                            onClick = { showCreatePlaylist = true },
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = AnsimuzIcons.Add,
                                        contentDescription = "Create playlist",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(40.dp),
                                    )
                                }
                            }
                        }
                    }

                    item(key = "import_playlist", contentType = "import_playlist_card") {
                        LibrarySquareShelfCard(
                            title = "Import playlist",
                            subtitle = "Spotify & YouTube",
                            onClick = onImportPlaylistClick,
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_spotify),
                                        contentDescription = "Spotify",
                                        modifier = Modifier.size(38.dp),
                                    )
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_youtube),
                                        contentDescription = "YouTube",
                                        modifier = Modifier.size(38.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "liked_albums_section", contentType = "liked_albums_section") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Liked Albums",
                    style = LocalAnsimuzTypography.current.sectionHeader,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )

                if (state.likedAlbums.isEmpty()) {
                    Text(
                        text = "No liked albums yet",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                } else {
                    LazyRow(
                        modifier = Modifier.fadingHorizontalEdges(14.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(
                            items = state.likedAlbums,
                            key = { "liked_alb:${it.albumId}" },
                            contentType = { "liked_album_card" },
                        ) { album ->
                            val subtitle =
                                listOfNotNull(
                                    album.artist.takeIf { it.isNotBlank() },
                                    album.year?.takeIf { it.isNotBlank() },
                                ).joinToString(" · ").ifBlank { "Album" }
                            LibrarySquareShelfCard(
                                title = album.title,
                                subtitle = subtitle,
                                onClick = { onOpenAlbum(album.albumId) },
                            ) {
                                AnsimuzArtwork(
                                    url = album.artworkUrl,
                                    contentDescription = album.title,
                                    sizeTier = ArtworkSizeTier.MEDIUM,
                                    shape = RoundedCornerShape(16.dp),
                                    placeholderIcon = AnsimuzIcons.Disc,
                                    placeholderIconSize = 32.dp,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryShortcutCard(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            modifier
                .height(58.dp)
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onClick),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(21.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LibrarySquareShelfCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    coverContent: @Composable () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .width(150.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Box(modifier = Modifier.size(150.dp)) {
            coverContent()
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun songCountLabel(count: Int): String = if (count == 1) "1 song" else "$count songs"
