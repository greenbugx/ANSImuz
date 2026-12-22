package com.greenbugx.ansimuz.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenbugx.ansimuz.R
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.EmptyStateView
import com.greenbugx.ansimuz.ui.components.ErrorStateView
import com.greenbugx.ansimuz.ui.components.LoadingStateView
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.state.HomeFeedItem
import com.greenbugx.ansimuz.ui.state.HomeFeedSection
import com.greenbugx.ansimuz.ui.state.HomeItemKind
import com.greenbugx.ansimuz.ui.state.HomeMood
import com.greenbugx.ansimuz.ui.state.HomeSectionLayout
import com.greenbugx.ansimuz.ui.state.HomeUiState
import com.greenbugx.ansimuz.ui.theme.fadingHorizontalEdges

/**
 * Material 3 Home screen matching [FullPlayerScreen]: clean ANSImuz brand mark,
 * real mood filter chips, snapping "Top Picks" hero carousel, real session
 * "Recents", and rich dynamic YouTube Music shelves (Quick picks, Albums &
 * singles, Trending, Featured playlists — music videos excluded).
 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    onPlayTrack: (MusicSearchResult) -> Unit,
    onQueueTrack: (MusicSearchResult) -> Unit,
    onSelectMood: (HomeMood) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onRefresh: () -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val logoRes = if (isDark) R.drawable.ansimuz_mark_dark else R.drawable.ansimuz_mark_light
    val carouselState = rememberLazyListState()
    val snapFling = rememberSnapFlingBehavior(lazyListState = carouselState)

    val topPicks = state.tracks.take(8)
    val moodListTracks = if (state.selectedMood != HomeMood.ALL) {
        state.tracks.drop(minOf(4, state.tracks.size))
    } else {
        emptyList()
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(
            top = 12.dp,
            bottom = bottomPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        // Clean brand header (top-right intentionally left open for future controls).
        item(key = "brand_header", contentType = "brand_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Image(
                    painter = painterResource(id = logoRes),
                    contentDescription = "ANSImuz",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.height(34.dp),
                )
                Text(
                    text = "ANSImuz",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.4).sp,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }

        // Horizontal mood selector chips (Sad, Romance, Feel good, Relax, ...).
        item(key = "mood_row", contentType = "mood_row") {
            LazyRow(
                modifier = Modifier.fadingHorizontalEdges(12.dp),
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(
                    items = HomeMood.entries,
                    key = { it.name },
                    contentType = { "mood_chip" },
                ) { mood ->
                    val selected = state.selectedMood == mood
                    Surface(
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = if (selected) {
                            null
                        } else {
                            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelectMood(mood) },
                    ) {
                        Text(
                            text = mood.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.5.sp,
                            ),
                            color = if (selected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }

        when {
            state.isLoading && state.tracks.isEmpty() && state.sections.isEmpty() -> {
                item(key = "skeleton_loading", contentType = "skeleton_loading") {
                    HomeSkeletonPlaceholder()
                }
            }
            state.errorMessage != null && state.tracks.isEmpty() && state.sections.isEmpty() -> {
                item(key = "error_state", contentType = "error_state") {
                    Box(modifier = Modifier.padding(horizontal = 20.dp)) {
                        ErrorStateView(message = state.errorMessage, onRetry = onRefresh)
                    }
                }
            }
            state.tracks.isEmpty() && state.sections.isEmpty() -> {
                item(key = "empty_state", contentType = "empty_state") {
                    Box(modifier = Modifier.padding(horizontal = 20.dp)) {
                        EmptyStateView(
                            title = "No tracks loaded",
                            subtitle = "Retry or switch to Search.",
                        )
                    }
                }
            }
            else -> {
                // Hero horizontal carousel.
                if (topPicks.isNotEmpty()) {
                    item(key = "top_picks_section", contentType = "top_picks_section") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (state.selectedMood == HomeMood.ALL) {
                                        "Top Picks for You"
                                    } else {
                                        "${state.selectedMood.label} Picks"
                                    },
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                                Surface(
                                    color = Color.Transparent,
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .clickable(onClick = onRefresh),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = AnsimuzIcons.Refresh,
                                            contentDescription = "Refresh tracks",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }

                            LazyRow(
                                state = carouselState,
                                flingBehavior = snapFling,
                                modifier = Modifier.fadingHorizontalEdges(14.dp),
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                items(
                                    items = topPicks,
                                    key = { "pick:${it.provider.id}:${it.providerId ?: it.title}" },
                                    contentType = { "top_pick_card" },
                                ) { track ->
                                    TopPickCard(
                                        track = track,
                                        onPlay = { onPlayTrack(track) },
                                        onQueue = { onQueueTrack(track) },
                                    )
                                }
                            }
                        }
                    }
                }

                // Real session Recents (only shown when user has actually played songs).
                if (state.recentTracks.isNotEmpty()) {
                    item(key = "recents_header", contentType = "section_header") {
                        Text(
                            text = "Recents",
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    }
                    items(
                        items = state.recentTracks.take(4),
                        key = { "recent:${it.provider.id}:${it.providerId ?: it.title}" },
                        contentType = { "recent_track" },
                    ) { track ->
                        HomeTrackRow(
                            track = track,
                            onPlay = { onPlayTrack(track) },
                            onQueue = { onQueueTrack(track) },
                        )
                    }
                }

                // Rich YouTube Music feed shelves (Quick picks, Albums & singles, Trending, Playlists).
                if (state.selectedMood == HomeMood.ALL && state.sections.isNotEmpty()) {
                    items(
                        items = state.sections,
                        key = { "section:${it.title}" },
                        contentType = { "home_section_${it.layout.name}" },
                    ) { section ->
                        HomeSectionView(
                            section = section,
                            onPlayTrack = onPlayTrack,
                            onQueueTrack = onQueueTrack,
                            onOpenAlbum = onOpenAlbum,
                            onOpenPlaylist = onOpenPlaylist,
                        )
                    }
                } else if (moodListTracks.isNotEmpty()) {
                    item(key = "mood_more_header", contentType = "section_header") {
                        Text(
                            text = "More ${state.selectedMood.label}",
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    }
                    items(
                        items = moodListTracks,
                        key = { "mood:${it.provider.id}:${it.providerId ?: it.title}" },
                        contentType = { "mood_track" },
                    ) { track ->
                        HomeTrackRow(
                            track = track,
                            onPlay = { onPlayTrack(track) },
                            onQueue = { onQueueTrack(track) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSectionView(
    section: HomeFeedSection,
    onPlayTrack: (MusicSearchResult) -> Unit,
    onQueueTrack: (MusicSearchResult) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = section.title,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp),
        )

        when (section.layout) {
            HomeSectionLayout.SONG_LIST -> {
                val listState = rememberLazyListState()
                val snapFling = rememberSnapFlingBehavior(lazyListState = listState)
                val columns = remember(section.items) { section.items.chunked(4) }
                LazyRow(
                    state = listState,
                    flingBehavior = snapFling,
                    modifier = Modifier.fadingHorizontalEdges(14.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(
                        items = columns,
                        key = { col -> col.firstOrNull()?.id ?: col.hashCode() },
                        contentType = { "song_column" },
                    ) { col ->
                        Column(
                            modifier = Modifier.width(304.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            col.forEach { item ->
                                val asTrack = item.toSearchResult() ?: return@forEach
                                CompactFeedSongRow(
                                    item = item,
                                    onPlay = { onPlayTrack(asTrack) },
                                    onQueue = { onQueueTrack(asTrack) },
                                )
                            }
                        }
                    }
                }
            }

            HomeSectionLayout.ALBUM_ROW,
            HomeSectionLayout.PLAYLIST_ROW,
            HomeSectionLayout.SONG_ROW,
            -> {
                LazyRow(
                    modifier = Modifier.fadingHorizontalEdges(14.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(
                        items = section.items,
                        key = { "${section.title}:${it.kind}:${it.id}" },
                        contentType = { "feed_card_${it.kind.name}" },
                    ) { item ->
                        SquareFeedCard(
                            item = item,
                            onClick = {
                                when (item.kind) {
                                    HomeItemKind.SONG -> item.toSearchResult()?.let(onPlayTrack)
                                    HomeItemKind.ALBUM -> onOpenAlbum(item.id)
                                    HomeItemKind.PLAYLIST -> onOpenPlaylist(item.id)
                                }
                            },
                            onQueue = if (item.kind == HomeItemKind.SONG) {
                                { item.toSearchResult()?.let(onQueueTrack) }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TopPickCard(
    track: MusicSearchResult,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
            .width(214.dp)
            .height(256.dp)
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onPlay),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AnsimuzArtwork(
                url = track.artworkUrl,
                contentDescription = track.title,
                sizeTier = ArtworkSizeTier.MEDIUM,
                shape = RoundedCornerShape(24.dp),
                placeholderIconSize = 42.dp,
                modifier = Modifier.fillMaxSize(),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(126.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.84f),
                            ),
                        ),
                    ),
            )

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.36f))
                    .border(1.dp, Color.White.copy(alpha = 0.32f), CircleShape)
                    .clickable(onClick = onQueue),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AnsimuzIcons.Add,
                    contentDescription = "Add ${track.title} to queue",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                if (track.artistDisplay.isNotBlank()) {
                    Text(
                        text = track.artistDisplay,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        lineHeight = 20.sp,
                    ),
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SquareFeedCard(
    item: HomeFeedItem,
    onClick: () -> Unit,
    onQueue: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .width(150.dp)
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.size(150.dp)) {
            AnsimuzArtwork(
                url = item.artworkUrl,
                contentDescription = item.title,
                sizeTier = ArtworkSizeTier.MEDIUM,
                shape = RoundedCornerShape(16.dp),
                placeholderIconSize = 32.dp,
                modifier = Modifier.fillMaxSize(),
            )
            if (onQueue != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f))
                        .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                        .clickable(onClick = onQueue),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.Add,
                        contentDescription = "Add ${item.title} to queue",
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.subtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompactFeedSongRow(
    item: HomeFeedItem,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onPlay)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnsimuzArtwork(
            url = item.artworkUrl,
            contentDescription = item.title,
            sizeTier = ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(10.dp),
            placeholderIconSize = 20.dp,
            modifier = Modifier.size(52.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                ),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = CircleShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(onClick = onQueue),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = AnsimuzIcons.Add,
                    contentDescription = "Add ${item.title} to queue",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun HomeTrackRow(
    track: MusicSearchResult,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .padding(horizontal = 20.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnsimuzArtwork(
            url = track.artworkUrl,
            contentDescription = track.title,
            sizeTier = ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(12.dp),
            placeholderIconSize = 22.dp,
            modifier = Modifier.size(54.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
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
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = CircleShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onQueue),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = AnsimuzIcons.Add,
                    contentDescription = "Add ${track.title} to queue",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun HomeSkeletonPlaceholder() {
    val blockColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Box(
            modifier = Modifier
                .width(150.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(blockColor),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(2) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .size(164.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(blockColor),
                    )
                    Box(
                        modifier = Modifier
                            .width(120.dp)
                            .height(14.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(blockColor),
                    )
                }
            }
        }
        repeat(4) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(blockColor),
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .width(170.dp)
                            .height(14.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(blockColor),
                    )
                    Box(
                        modifier = Modifier
                            .width(110.dp)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(blockColor),
                    )
                }
            }
        }
    }
}
