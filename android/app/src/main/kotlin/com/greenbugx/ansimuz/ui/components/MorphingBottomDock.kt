package com.greenbugx.ansimuz.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.ui.navigation.AnsimuzDestination
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.performSubtleTick
import com.greenbugx.ansimuz.ui.theme.pressScale
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

/**
 * Material 3 bottom dock matching [com.greenbugx.ansimuz.ui.screens.FullPlayerScreen].
 *
 * Visibility contract:
 * - When no track is active: 3-tab navbar (`Home`, `Search`, `Library`) is shown.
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
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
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
    val currentOnOpenFullPlayer by rememberUpdatedState(onOpenFullPlayer)
    val currentOnDragDelta by rememberUpdatedState(onDragDelta)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val title = activeEntry?.title ?: playback.activeStream?.title ?: "Loading track"
    val subtitle =
        activeEntry?.artist?.takeIf { it.isNotBlank() }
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
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("mini_player")
                .semantics { contentDescription = "Open now playing: $title" }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onOpenFullPlayer,
                ).pointerInput(Unit) {
                    val velocityTracker = VelocityTracker()
                    var totalDrag = 0f
                    detectVerticalDragGestures(
                        onDragStart = {
                            totalDrag = 0f
                            velocityTracker.resetTracking()
                        },
                        onDragEnd = {
                            val velY = velocityTracker.calculateVelocity().y
                            val dragEnd = currentOnDragEnd
                            if (dragEnd != null) {
                                dragEnd(velY)
                            } else if (totalDrag < -60f || velY < -600f) {
                                currentOnOpenFullPlayer()
                            }
                        },
                        onDragCancel = {
                            currentOnDragEnd?.invoke(0f)
                        },
                        onVerticalDrag = { change, dragAmount ->
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            totalDrag += dragAmount
                            currentOnDragDelta?.invoke(dragAmount)
                        },
                    )
                }.padding(vertical = 2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnsimuzArtwork(
                url = activeEntry?.artworkUri,
                contentDescription = title,
                // Keep the mini-player, full-player hero, and shared morph
                // overlay on the exact same resolved URL + decode size so the
                // same cached bitmap glides between them with zero reload or
                // cross-fade at either endpoint.
                sizeTier = ArtworkSizeTier.HERO,
                shape = RoundedCornerShape(12.dp),
                placeholderIconSize = 20.dp,
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                crossfade = false,
                modifier =
                    Modifier
                        .size(44.dp)
                        .onPlaced { coords ->
                            if (coords.isAttached) {
                                onArtworkBoundsChanged?.invoke(coords.boundsInRoot())
                            }
                        }.graphicsLayer { alpha = artworkAlphaProvider?.invoke() ?: artworkAlpha },
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (playback.state == PlaybackState.ERROR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))

            // Explicit fixed-size circular Surface buttons (avoids M3 IconButton 48dp mismatch / clipping).
            val playInteraction = remember { MutableInteractionSource() }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier =
                    Modifier
                        .size(42.dp)
                        .pressScale(playInteraction, pressedScale = 0.9f)
                        .semantics {
                            contentDescription = if (playback.isPlaying) "Pause" else "Play"
                        }.clip(CircleShape)
                        .clickable(
                            interactionSource = playInteraction,
                            indication = null,
                        ) {
                            haptics.performSubtleTick()
                            onTogglePlayPause()
                        },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isResolving || playback.state == PlaybackState.BUFFERING) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (playback.isPlaying) AnsimuzIcons.Pause else AnsimuzIcons.Play,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            val nextInteraction = remember { MutableInteractionSource() }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier =
                    Modifier
                        .size(42.dp)
                        .pressScale(nextInteraction, pressedScale = 0.9f)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = nextInteraction,
                            indication = null,
                        ) {
                            haptics.performSubtleTick()
                            onNext()
                        },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = AnsimuzIcons.SkipNext,
                        contentDescription = "Next track",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        // Clean slim progress bar inside the dock (GPU scaleX transform - zero relayout).
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFF2B2B31)),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .graphicsLayer {
                            val posMs = positionProvider?.invoke() ?: livePositionMs
                            val frac =
                                if (durationMs >
                                    0L
                                ) {
                                    (posMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                            transformOrigin = TransformOrigin(0f, 0.5f)
                            scaleX = frac
                        }.background(MaterialTheme.colorScheme.onSurface),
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
        modifier =
            Modifier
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
            label = "Library",
            icon = AnsimuzIcons.Library,
            selected = currentDestination == AnsimuzDestination.Library,
            onClick = { onSelectTab(AnsimuzDestination.Library) },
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
    val reducedMotion = rememberReducedMotion()
    val interactionSource = remember { MutableInteractionSource() }
    val bgColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "dock_nav_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.outlineVariant else Color.Transparent,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "dock_nav_border",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "dock_nav_fg",
    )
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier =
            Modifier
                .pressScale(interactionSource, pressedScale = 0.94f)
                .clip(RoundedCornerShape(20.dp))
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
            )
        }
    }
}
