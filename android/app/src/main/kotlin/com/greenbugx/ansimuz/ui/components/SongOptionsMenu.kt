package com.greenbugx.ansimuz.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.greenbugx.ansimuz.music.CatalogArtistRef
import com.greenbugx.ansimuz.music.MusicAlbum
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.MusicPlaylist
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.SongAboutDetails
import com.greenbugx.ansimuz.music.catalog.SongAboutParser
import com.greenbugx.ansimuz.ui.state.HomeFeedItem
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

/**
 * Small vertical card menu for a song row: Like/Unlike, Add to queue, Play next,
 * and About.
 *
 * The card is a focusable popup anchored to the row's three-dot button. It
 * enters with a fade and scale from the bottom-right corner using alpha and
 * transform animations only.
 */
@Composable
fun SongOptionsMenu(
    expanded: Boolean,
    liked: Boolean,
    onToggleLike: () -> Unit,
    onAddToQueue: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToPlaylist: (() -> Unit)? = null,
    onViewArtist: (() -> Unit)? = null,
    viewArtistLabel: String = "View artist",
    onRemoveFromCache: (() -> Unit)? = null,
    removeFromCacheEnabled: Boolean = true,
    onAbout: (() -> Unit)? = null,
    onDismissRequest: () -> Unit,
) {
    AnchoredOptionsMenuPopup(
        expanded = expanded,
        preferBelow = false,
        onDismissRequest = onDismissRequest,
    ) {
        MenuAction(
            icon = if (liked) AnsimuzIcons.HeartBroken else AnsimuzIcons.Heart,
            label = if (liked) "Unlike" else "Like",
            tint =
                if (liked) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            onClick = {
                onToggleLike()
            },
        )
        MenuAction(
            icon = AnsimuzIcons.QueueMusic,
            label = "Add to queue",
            tint = MaterialTheme.colorScheme.onSurface,
            onClick = {
                onAddToQueue()
                onDismissRequest()
            },
        )
        MenuAction(
            icon = AnsimuzIcons.SkipNext,
            label = "Play next",
            tint = MaterialTheme.colorScheme.onSurface,
            onClick = {
                onPlayNext()
                onDismissRequest()
            },
        )
        if (onAddToPlaylist != null) {
            MenuAction(
                icon = AnsimuzIcons.PlaylistAdd,
                label = "Add to playlist",
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = {
                    onDismissRequest()
                    onAddToPlaylist()
                },
            )
        }
        if (onViewArtist != null) {
            MenuAction(
                icon = AnsimuzIcons.Person,
                label = viewArtistLabel,
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = {
                    onDismissRequest()
                    onViewArtist()
                },
            )
        }
        if (onRemoveFromCache != null) {
            MenuAction(
                icon = AnsimuzIcons.Delete,
                label = "Remove from cache",
                tint = MaterialTheme.colorScheme.onSurface,
                enabled = removeFromCacheEnabled,
                onClick = {
                    onDismissRequest()
                    onRemoveFromCache()
                },
            )
        }
        if (onAbout != null) {
            MenuAction(
                icon = AnsimuzIcons.Info,
                label = "About",
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = {
                    onDismissRequest()
                    onAbout()
                },
            )
        }
    }
}

/**
 * Top-right popup menu for catalog detail screens (Album / Playlist /
 * FullPlayerScreen), opening below the horizontal three-dot button.
 */
@Composable
fun CatalogOptionsMenu(
    expanded: Boolean,
    liked: Boolean = false,
    likeLabel: String? = null,
    onToggleLike: (() -> Unit)? = null,
    onRemoveFromCache: (() -> Unit)? = null,
    removeFromCacheEnabled: Boolean = true,
    onAbout: (() -> Unit)? = null,
    onDismissRequest: () -> Unit,
) {
    AnchoredOptionsMenuPopup(
        expanded = expanded,
        preferBelow = true,
        onDismissRequest = onDismissRequest,
    ) {
        if (onToggleLike != null) {
            MenuAction(
                icon = if (liked) AnsimuzIcons.HeartBroken else AnsimuzIcons.Heart,
                label = likeLabel ?: if (liked) "Unlike" else "Like",
                tint =
                    if (liked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                onClick = {
                    onToggleLike()
                },
            )
        }
        if (onRemoveFromCache != null) {
            MenuAction(
                icon = AnsimuzIcons.Delete,
                label = "Remove from cache",
                tint = MaterialTheme.colorScheme.onSurface,
                enabled = removeFromCacheEnabled,
                onClick = {
                    onDismissRequest()
                    onRemoveFromCache()
                },
            )
        }
        if (onAbout != null) {
            MenuAction(
                icon = AnsimuzIcons.Info,
                label = "About",
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = {
                    onDismissRequest()
                    onAbout()
                },
            )
        }
    }
}

@Composable
fun rememberRemoveFromCacheEnabled(
    menuOpen: Boolean,
    isCached: () -> Boolean,
): Boolean {
    var cached by remember { mutableStateOf(false) }
    if (menuOpen) {
        cached = isCached()
    }
    return cached
}

@Composable
private fun AnchoredOptionsMenuPopup(
    expanded: Boolean,
    preferBelow: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var hasOpened by remember { mutableStateOf(expanded) }
    if (expanded) hasOpened = true
    if (!hasOpened && !expanded) return

    val transitionState = remember { MutableTransitionState(false) }
    LaunchedEffect(expanded) {
        transitionState.targetState = expanded
    }
    val density = LocalDensity.current
    val gapPx = with(density) { MENU_GAP.roundToPx() }
    val marginPx = with(density) { MENU_MARGIN.roundToPx() }
    val positionProvider =
        remember(gapPx, marginPx, preferBelow) {
            AnchoredMenuPositionProvider(gapPx = gapPx, marginPx = marginPx, preferBelow = preferBelow)
        }
    val origin = if (preferBelow) TransformOrigin(1f, 0f) else TransformOrigin(1f, 1f)

    if (transitionState.currentState || transitionState.targetState) {
        Popup(
            popupPositionProvider = positionProvider,
            onDismissRequest = onDismissRequest,
            properties = PopupProperties(focusable = true),
        ) {
            val reducedMotion = rememberReducedMotion()
            AnimatedVisibility(
                visibleState = transitionState,
                enter =
                    if (reducedMotion) {
                        EnterTransition.None
                    } else {
                        fadeIn(
                            animationSpec = tween(durationMillis = ENTER_MS, easing = AnsimuzMotion.StandardEasing),
                        ) +
                            scaleIn(
                                animationSpec = tween(durationMillis = ENTER_MS, easing = AnsimuzMotion.StandardEasing),
                                initialScale = 0.92f,
                                transformOrigin = origin,
                            )
                    },
                exit =
                    if (reducedMotion) {
                        ExitTransition.None
                    } else {
                        fadeOut(
                            animationSpec = tween(durationMillis = EXIT_MS, easing = AnsimuzMotion.ExitEasing),
                        ) +
                            scaleOut(
                                animationSpec = tween(durationMillis = EXIT_MS, easing = AnsimuzMotion.ExitEasing),
                                targetScale = 0.95f,
                                transformOrigin = origin,
                            )
                    },
            ) {
                Column(
                    modifier =
                        Modifier
                            .width(214.dp)
                            .background(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = MENU_SHAPE,
                            ).border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                shape = MENU_SHAPE,
                            ).padding(vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun MenuAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val effectiveTint =
        if (enabled) {
            tint
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ACTION_ALPHA)
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp)
                .clickable(
                    enabled = enabled,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                ).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = effectiveTint,
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = effectiveTint,
        )
    }
}

@Immutable
data class AboutInfoEntry(
    val label: String,
    val value: String?,
    val isLoading: Boolean = false,
)

@Immutable
data class AboutMediaInfo(
    val headerTitle: String,
    val title: String,
    val subtitle: String? = null,
    val artworkUrl: String? = null,
    val rows: List<AboutInfoEntry>,
)

fun songAboutInfo(result: MusicSearchResult): AboutMediaInfo =
    AboutMediaInfo(
        headerTitle = "About song",
        title = result.title,
        subtitle = result.artistDisplay.takeIf { it.isNotBlank() },
        artworkUrl = result.artworkUrl,
        rows =
            buildList {
                result.album?.takeIf { it.isNotBlank() }?.let { add(AboutInfoEntry("Album", it)) }
            },
    )

fun songAboutInfo(item: HomeFeedItem): AboutMediaInfo =
    AboutMediaInfo(
        headerTitle = "About song",
        title = item.title,
        subtitle = item.artistDisplay.ifBlank { item.subtitle }.takeIf { it.isNotBlank() },
        artworkUrl = item.artworkUrl,
        rows = emptyList(),
    )

fun songAboutInfo(track: MusicCatalogTrack): AboutMediaInfo =
    AboutMediaInfo(
        headerTitle = "About song",
        title = track.title,
        subtitle = track.artistDisplay.takeIf { it.isNotBlank() },
        artworkUrl = track.artworkUrl,
        rows =
            buildList {
                track.album?.takeIf { it.isNotBlank() }?.let { add(AboutInfoEntry("Album", it)) }
                track.playCount?.takeIf { it.isNotBlank() }?.let { add(AboutInfoEntry("Plays", it)) }
            },
    )

fun albumAboutInfo(album: MusicAlbum): AboutMediaInfo {
    val artistNames = album.artists.joinToString(", ") { it.name }.trim()
    val kind = album.type?.takeIf { it.isNotBlank() } ?: "Album"
    val totalListening = SongAboutParser.sumAlbumListening(album.tracks)
    return AboutMediaInfo(
        headerTitle = "About $kind",
        title = album.title,
        subtitle = artistNames.takeIf { it.isNotEmpty() },
        artworkUrl = album.artworkUrl,
        rows =
            buildList {
                if (artistNames.isNotEmpty()) add(AboutInfoEntry("Artist", artistNames))
                album.year?.takeIf { it.isNotBlank() }?.let { add(AboutInfoEntry("Year", it)) }
                add(AboutInfoEntry("Tracks", album.trackCount.toString()))
                if (!totalListening.isNullOrBlank()) {
                    add(AboutInfoEntry("Total listening", totalListening))
                }
            },
    )
}

fun playlistAboutInfo(playlist: MusicPlaylist): AboutMediaInfo =
    AboutMediaInfo(
        headerTitle = "About playlist",
        title = playlist.title,
        subtitle = playlist.owner?.takeIf { it.isNotBlank() },
        artworkUrl = playlist.artworkUrl,
        rows =
            buildList {
                playlist.owner?.takeIf { it.isNotBlank() }?.let { add(AboutInfoEntry("Owner", it)) }
                add(AboutInfoEntry("Tracks", playlist.trackCount.toString()))
                playlist.privacy?.takeIf { it.isNotBlank() }?.let { raw ->
                    add(AboutInfoEntry("Visibility", raw.lowercase().replaceFirstChar { it.uppercase() }))
                }
                playlist.durationMs?.let { add(AboutInfoEntry("Duration", formatDurationMs(it))) }
            },
    )

/**
 * Song "About" dialog displaying Album, Release Date, Plays, Likes, and
 * conditional credits (Performed by, Written by, Produced by) loaded strictly
 * on-demand without exposing any internal IDs.
 */
@Composable
fun AboutSongDialog(
    title: String,
    subtitle: String?,
    artworkUrl: String?,
    videoId: String?,
    initialAlbum: String? = null,
    initialPlays: String? = null,
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    onDismiss: () -> Unit,
) {
    var isLoading by remember(videoId) { mutableStateOf(!videoId.isNullOrBlank()) }
    var details by remember(videoId) { mutableStateOf<SongAboutDetails?>(null) }

    LaunchedEffect(videoId) {
        val cleanId = videoId?.trim().orEmpty()
        if (cleanId.isEmpty()) {
            isLoading = false
            details = null
            return@LaunchedEffect
        }
        isLoading = true
        details = onLoadSongAbout(cleanId)
        isLoading = false
    }

    val albumValue = details?.album?.takeIf { it.isNotBlank() } ?: initialAlbum?.takeIf { it.isNotBlank() }
    val releaseDateValue = details?.releaseDate?.takeIf { it.isNotBlank() }
    val playsValue = details?.plays?.takeIf { it.isNotBlank() } ?: initialPlays?.takeIf { it.isNotBlank() }
    val likesValue = details?.likes?.takeIf { it.isNotBlank() }

    val rows =
        buildList {
            if (albumValue != null || isLoading) {
                add(AboutInfoEntry("Album", albumValue, isLoading = albumValue == null && isLoading))
            }
            if (releaseDateValue != null || isLoading) {
                add(AboutInfoEntry("Release Date", releaseDateValue, isLoading = releaseDateValue == null && isLoading))
            }
            if (playsValue != null || isLoading) {
                add(AboutInfoEntry("Plays", playsValue, isLoading = playsValue == null && isLoading))
            }
            if (likesValue != null || isLoading) {
                add(AboutInfoEntry("Likes", likesValue, isLoading = likesValue == null && isLoading))
            }
            details?.performedBy?.takeIf { it.isNotBlank() }?.let { add(AboutInfoEntry("Performed by", it)) }
            details?.writtenBy?.takeIf { it.isNotBlank() }?.let { add(AboutInfoEntry("Written by", it)) }
            details?.producedBy?.takeIf { it.isNotBlank() }?.let { add(AboutInfoEntry("Produced by", it)) }
        }

    AboutMediaDialog(
        info =
            AboutMediaInfo(
                headerTitle = "About song",
                title = title,
                subtitle = subtitle,
                artworkUrl = artworkUrl,
                rows = rows,
            ),
        onDismiss = onDismiss,
    )
}

/**
 * Metadata dialog displayed when tapping "About" on a song, album, or playlist.
 */
@Composable
fun AboutMediaDialog(
    info: AboutMediaInfo,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = info.headerTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AnsimuzArtwork(
                        url = info.artworkUrl,
                        contentDescription = info.title,
                        sizeTier = ArtworkSizeTier.SMALL,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.size(52.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = info.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!info.subtitle.isNullOrBlank()) {
                            Text(
                                text = info.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    info.rows.forEach { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = entry.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 16.dp),
                            )
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                if (entry.isLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        strokeWidth = 1.75.dp,
                                    )
                                } else {
                                    Text(
                                        text = entry.value.orEmpty(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        textAlign = TextAlign.End,
                                    )
                                }
                            }
                        }
                    }
                    if (info.rows.isEmpty()) {
                        Text(
                            text = "No details available",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Close")
                    }
                }
            }
        }
    }
}

/**
 * Dialog displayed when tapping a song's artist line or "View artists" action on a
 * track that credits multiple artists, letting the listener choose which artist
 * profile to open.
 */
@Composable
fun ArtistPickerDialog(
    artists: List<CatalogArtistRef>,
    onSelectArtist: (CatalogArtistRef) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Choose artist",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    artists.forEach { artist ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onSelectArtist(artist) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            AnsimuzArtwork(
                                url = artist.artworkUrl,
                                contentDescription = artist.name,
                                sizeTier = ArtworkSizeTier.LARGE,
                                shape = CircleShape,
                                placeholderIcon = AnsimuzIcons.Person,
                                placeholderIconSize = 26.dp,
                                modifier = Modifier.size(56.dp),
                            )
                            Text(
                                text = artist.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = AnsimuzIcons.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                }
            }
        }
    }
}

/**
 * Places the popup card above (or below when [preferBelow] is true) the
 * three-dot anchor button, right edges aligned, clamped inside the window.
 */
private class AnchoredMenuPositionProvider(
    private val gapPx: Int,
    private val marginPx: Int,
    private val preferBelow: Boolean,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        val x = (anchorBounds.right - popupContentSize.width).coerceIn(marginPx, maxX)
        val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
        val y =
            if (preferBelow) {
                (anchorBounds.bottom + gapPx).coerceIn(marginPx, maxY)
            } else {
                val spaceAbove = anchorBounds.top
                if (spaceAbove >= popupContentSize.height + gapPx + marginPx) {
                    anchorBounds.top - popupContentSize.height - gapPx
                } else {
                    (anchorBounds.bottom + gapPx).coerceIn(marginPx, maxY)
                }
            }
        return IntOffset(x, y)
    }
}

private const val DISABLED_ACTION_ALPHA = 0.38f
private const val ENTER_MS = 220
private const val EXIT_MS = 160
private val MENU_GAP = 6.dp
private val MENU_MARGIN = 8.dp
private val MENU_SHAPE = RoundedCornerShape(20.dp)
