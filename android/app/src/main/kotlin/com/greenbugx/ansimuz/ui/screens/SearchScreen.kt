package com.greenbugx.ansimuz.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.EmptyStateView
import com.greenbugx.ansimuz.ui.components.ErrorStateView
import com.greenbugx.ansimuz.ui.components.LoadingStateView
import com.greenbugx.ansimuz.ui.components.StatusPill
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.state.SearchUiState

@Composable
fun SearchScreen(
    state: SearchUiState,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onProviderChange: (MusicProvider) -> Unit,
    onPlayResult: (MusicSearchResult) -> Unit,
    onQueueResult: (MusicSearchResult) -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Text(
                text = "search",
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
                    modifier = Modifier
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
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                        modifier = Modifier
                            .weight(1f)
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

        when {
            state.isLoading -> {
                LoadingStateView(message = "Searching ${if (state.provider == MusicProvider.YOUTUBE_MUSIC) "YouTube Music" else "Spotify"}…")
            }
            state.errorMessage != null -> {
                ErrorStateView(
                    message = state.errorMessage,
                    onRetry = onSubmit,
                )
            }
            !state.hasSearched -> {
                EmptyStateView(
                    title = "Find music",
                    subtitle = if (state.provider == MusicProvider.YOUTUBE_MUSIC) {
                        "Search YouTube Music to play or queue tracks."
                    } else {
                        "Spotify search returns catalog metadata only on Android."
                    },
                )
            }
            state.results.isEmpty() -> {
                EmptyStateView(
                    title = "No results found",
                    subtitle = "Try a different song title or artist name.",
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = bottomPadding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(
                        items = state.results,
                        key = { item -> "${item.provider.id}:${item.providerId ?: item.title}:${item.artistDisplay}" },
                        contentType = { "search_result" },
                    ) { result ->
                        SearchResultRow(
                            result = result,
                            onPlay = { onPlayResult(result) },
                            onQueue = { onQueueResult(result) },
                        )
                    }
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
    Surface(
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun SearchResultRow(
    result: MusicSearchResult,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
) {
    val playable = result.isPlayable
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .alpha(if (playable) 1f else 0.72f)
            .clickable(enabled = playable, onClick = onPlay)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnsimuzArtwork(
            url = result.artworkUrl,
            contentDescription = result.title,
            sizeTier = ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.size(50.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = result.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(
                result.artistDisplay.takeIf { it.isNotBlank() },
                result.album?.takeIf { it.isNotBlank() },
                result.durationMs?.let { formatDurationMs(it) },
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
                StatusPill(text = "Metadata only")
            }
        }
        if (playable) {
            IconButton(
                onClick = onQueue,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = AnsimuzIcons.Add,
                    contentDescription = "Add ${result.title} to queue",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
