package com.greenbugx.ansimuz.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.ui.navigation.AnsimuzDestination
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.DockOnSurface
import com.greenbugx.ansimuz.ui.theme.DockOnSurfaceMuted
import com.greenbugx.ansimuz.ui.theme.DockOutline
import com.greenbugx.ansimuz.ui.theme.DockSurface
import com.greenbugx.ansimuz.ui.theme.DockSurfaceElevated
import com.greenbugx.ansimuz.ui.theme.performSubtleTick

/**
 * Material 3 bottom dock matching [com.greenbugx.ansimuz.ui.screens.FullPlayerScreen].
 *
 * Visibility contract:
 * - When no track is active: 3-tab navbar (`Home`, `Search`, `Settings`) is shown.
 * - When a track is active: mini-player is always shown; navbar stays hidden
 *   when idle and smoothly reveals only on actual scroll/movement.
 * - Tapping or dragging upward on the mini-player pulls open the full player.
 */
@Composable
fun MorphingBottomDock(
    currentDestination: AnsimuzDestination,
    hasActiveTrack: Boolean,
    navbarVisible: Boolean,
    activeEntry: QueueEntry?,
    playback: PlaybackSnapshot,
    livePositionMs: Long,
    isResolving: Boolean,
    onSelectTab: (AnsimuzDestination) -> Unit,
    onOpenFullPlayer: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayerDragDelta: ((Float) -> Unit)? = null,
    onPlayerDragEnd: ((velocityY: Float) -> Unit)? = null,
    artworkAlpha: Float = 1f,
    onArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    artworkAlphaProvider: (() -> Float)? = null,
    positionProvider: (() -> Long)? = null,
) {
    val showNavbar = !hasActiveTrack || navbarVisible

    Surface(
        color = DockSurface,
        contentColor = DockOnSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        border = BorderStroke(1.dp, DockOutline.copy(alpha = 0.7f)),
        tonalElevation = 0.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            AnimatedVisibility(
                visible = hasActiveTrack,
                enter = expandVertically(AnsimuzMotion.standardTween()) + fadeIn(AnsimuzMotion.quickTween()),
                exit = shrinkVertically(AnsimuzMotion.standardTween(200)) + fadeOut(AnsimuzMotion.quickTween()),
            ) {
                MiniPlayerBar(
                    activeEntry = activeEntry,
                    playback = playback,
                    livePositionMs = livePositionMs,
                    positionProvider = positionProvider,
                    isResolving = isResolving,
                    onOpenFullPlayer = onOpenFullPlayer,
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext,
                    onDragDelta = onPlayerDragDelta,
                    onDragEnd = onPlayerDragEnd,
                    artworkAlpha = artworkAlpha,
                    artworkAlphaProvider = artworkAlphaProvider,
                    onArtworkBoundsChanged = onArtworkBoundsChanged,
                )
            }

            AnimatedVisibility(
                visible = showNavbar,
                enter = expandVertically(AnsimuzMotion.standardTween(220)) + fadeIn(AnsimuzMotion.quickTween()),
                exit = shrinkVertically(AnsimuzMotion.standardTween(200)) + fadeOut(AnsimuzMotion.quickTween()),
            ) {
                Column {
                    if (hasActiveTrack) {
                        Spacer(Modifier.height(10.dp))
                    }
                    DockNavBar(
                        currentDestination = currentDestination,
                        onSelectTab = onSelectTab,
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerBar(
    activeEntry: QueueEntry?,
    playback: PlaybackSnapshot,
    livePositionMs: Long,
    positionProvider: (() -> Long)?,
    isResolving: Boolean,
    onOpenFullPlayer: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onDragDelta: ((Float) -> Unit)?,
    onDragEnd: ((velocityY: Float) -> Unit)?,
    artworkAlpha: Float,
    artworkAlphaProvider: (() -> Float)?,
    onArtworkBoundsChanged: ((Rect) -> Unit)?,
) {
    val haptics = LocalHapticFeedback.current
    val title = activeEntry?.title ?: playback.activeStream?.title ?: "Loading track"
    val subtitle = activeEntry?.artist?.takeIf { it.isNotBlank() }
        ?: when {
            isResolving -> "Resolving stream…"
            playback.state == PlaybackState.BUFFERING -> "Buffering…"
            playback.state == PlaybackState.ERROR -> playback.lastError?.message ?: "Playback error"
            playback.state == PlaybackState.PAUSED -> "Paused"
            else -> "Playing"
        }
    val durationMs = playback.durationMs ?: activeEntry?.durationMs ?: 0L

    // No outer RoundedCornerShape clip here so the circular control buttons never get clipped.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mini_player")
            .semantics { contentDescription = "Open now playing: $title" }
            .clickable(onClick = onOpenFullPlayer)
            .pointerInput(onOpenFullPlayer, onDragDelta, onDragEnd) {
                val velocityTracker = VelocityTracker()
                var totalDrag = 0f
                detectVerticalDragGestures(
                    onDragStart = {
                        totalDrag = 0f
                        velocityTracker.resetTracking()
                    },
                    onDragEnd = {
                        val velY = velocityTracker.calculateVelocity().y
                        if (onDragEnd != null) {
                            onDragEnd(velY)
                        } else if (totalDrag < -60f || velY < -600f) {
                            onOpenFullPlayer()
                        }
                    },
                    onDragCancel = {
                        onDragEnd?.invoke(0f)
                    },
                    onVerticalDrag = { change, dragAmount ->
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        totalDrag += dragAmount
                        onDragDelta?.invoke(dragAmount)
                    },
                )
            }
            .padding(vertical = 2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnsimuzArtwork(
                url = activeEntry?.artworkUri,
                contentDescription = title,
                sizeTier = ArtworkSizeTier.SMALL,
                shape = RoundedCornerShape(12.dp),
                placeholderIconSize = 20.dp,
                containerColor = DockSurfaceElevated,
                iconTint = DockOnSurfaceMuted,
                modifier = Modifier
                    .size(44.dp)
                    .onGloballyPositioned { coords ->
                        onArtworkBoundsChanged?.invoke(coords.boundsInRoot())
                    }
                    .graphicsLayer { alpha = artworkAlphaProvider?.invoke() ?: artworkAlpha },
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = DockOnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (playback.state == PlaybackState.ERROR) {
                        MaterialTheme.colorScheme.error
                    } else {
                        DockOnSurfaceMuted
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))

            // Explicit fixed-size circular Surface buttons (avoids M3 IconButton 48dp mismatch / clipping).
            Surface(
                color = DockSurfaceElevated,
                shape = CircleShape,
                border = BorderStroke(1.dp, DockOutline),
                modifier = Modifier
                    .size(42.dp)
                    .semantics {
                        contentDescription = if (playback.isPlaying) "Pause" else "Play"
                    }
                    .clip(CircleShape)
                    .clickable {
                        haptics.performSubtleTick()
                        onTogglePlayPause()
                    },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isResolving || playback.state == PlaybackState.BUFFERING) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = DockOnSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (playback.isPlaying) AnsimuzIcons.Pause else AnsimuzIcons.Play,
                            contentDescription = null,
                            tint = DockOnSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                color = DockSurfaceElevated,
                shape = CircleShape,
                border = BorderStroke(1.dp, DockOutline),
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .clickable {
                        haptics.performSubtleTick()
                        onNext()
                    },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = AnsimuzIcons.SkipNext,
                        contentDescription = "Next track",
                        tint = DockOnSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        // Clean slim progress bar inside the dock (GPU scaleX transform — zero relayout).
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color(0xFF2B2B31)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .graphicsLayer {
                        val posMs = positionProvider?.invoke() ?: livePositionMs
                        val frac = if (durationMs > 0L) (posMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        scaleX = frac
                    }
                    .background(DockOnSurface),
            )
        }
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun DockNavBar(
    currentDestination: AnsimuzDestination,
    onSelectTab: (AnsimuzDestination) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bottom_navbar")
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DockNavItem(
            label = "Home",
            icon = AnsimuzIcons.Home,
            selected = currentDestination == AnsimuzDestination.Home,
            onClick = { onSelectTab(AnsimuzDestination.Home) },
        )
        DockNavItem(
            label = "Search",
            icon = AnsimuzIcons.Search,
            selected = currentDestination == AnsimuzDestination.Search,
            onClick = { onSelectTab(AnsimuzDestination.Search) },
        )
        DockNavItem(
            label = "Settings",
            icon = AnsimuzIcons.Settings,
            selected = currentDestination == AnsimuzDestination.Settings,
            onClick = { onSelectTab(AnsimuzDestination.Settings) },
        )
    }
}

@Composable
private fun DockNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) DockSurfaceElevated else Color.Transparent,
        shape = RoundedCornerShape(20.dp),
        border = if (selected) BorderStroke(1.dp, DockOutline) else null,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) DockOnSurface else DockOnSurfaceMuted,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) DockOnSurface else DockOnSurfaceMuted,
            )
        }
    }
}
