package com.greenbugx.ansimuz.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueSnapshot
import com.greenbugx.ansimuz.playback.RepeatMode
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.EmptyStateView
import com.greenbugx.ansimuz.ui.components.QueueDragHandle
import com.greenbugx.ansimuz.ui.components.QueueReorderAutoScrollEffect
import com.greenbugx.ansimuz.ui.components.QueueReorderState
import com.greenbugx.ansimuz.ui.components.StatusPill
import com.greenbugx.ansimuz.ui.components.displayEntries
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.components.rememberQueueReorderEntries
import com.greenbugx.ansimuz.ui.components.rememberQueueRowDragTranslation
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

@Composable
fun QueueScreen(
    queue: QueueSnapshot,
    playback: PlaybackSnapshot,
    onBack: () -> Unit,
    onSkipTo: (String) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotion()
    val baseDisplayEntries =
        remember(queue.entries, queue.currentIndex) {
            queue.displayEntries()
        }
    val reorderState = remember { QueueReorderState() }
    val displayEntries = rememberQueueReorderEntries(baseDisplayEntries, reorderState)
    val activeQueueId = queue.currentEntry?.queueId
    val listState = rememberLazyListState()
    val previousActiveQueueId = remember { mutableStateOf(activeQueueId) }
    LaunchedEffect(activeQueueId) {
        if (previousActiveQueueId.value != activeQueueId) {
            previousActiveQueueId.value = activeQueueId
            if (baseDisplayEntries.isNotEmpty()) {
                listState.scrollToItem(0)
            }
        }
    }
    QueueReorderAutoScrollEffect(
        state = reorderState,
        listState = listState,
        entryCount = baseDisplayEntries.size,
    )
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = AnsimuzIcons.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "queue",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "${displayEntries.size} tracks",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (displayEntries.isNotEmpty()) {
                TextButton(onClick = onClear) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            }
        }

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ToggleModeChip(
                label = if (queue.shuffleEnabled) "Shuffle on" else "Shuffle off",
                active = queue.shuffleEnabled,
                onClick = onToggleShuffle,
            )
            ToggleModeChip(
                label =
                    when (queue.repeatMode) {
                        RepeatMode.OFF -> "Repeat off"
                        RepeatMode.ALL -> "Repeat all"
                        RepeatMode.ONE -> "Repeat one"
                    },
                active = queue.repeatMode != RepeatMode.OFF,
                onClick = onCycleRepeat,
            )
        }

        Spacer(Modifier.height(8.dp))

        if (displayEntries.isEmpty()) {
            EmptyStateView(
                title = "Your queue is empty",
                subtitle = "Search or browse an album or playlist to add tracks.",
                modifier = Modifier.weight(1f),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding =
                    PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = bottomPadding.calculateBottomPadding() + 24.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(
                    items = displayEntries,
                    key = { _, item -> item.entry.queueId },
                    contentType = { _, _ -> "queue_entry" },
                ) { position, item ->
                    val entry = item.entry
                    val index = item.index
                    val isCurrent = index == queue.currentIndex
                    val isDraggingRow = reorderState.draggingQueueId == entry.queueId
                    val dragTranslationY =
                        rememberQueueRowDragTranslation(
                            queueId = entry.queueId,
                            position = position,
                            state = reorderState,
                            reducedMotion = reducedMotion,
                        )
                    QueueEntryRow(
                        entry = entry,
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && playback.isPlaying,
                        isDragging = isDraggingRow,
                        dragTranslationY = dragTranslationY,
                        canMoveUp = position > 0,
                        canMoveDown = position < displayEntries.lastIndex,
                        onPlay = { onSkipTo(entry.queueId) },
                        onMoveUp = { onMove(index, displayEntries.getOrNull(position - 1)?.index ?: (index - 1)) },
                        onMoveDown = { onMove(index, displayEntries.getOrNull(position + 1)?.index ?: (index + 1)) },
                        onRemove = { onRemove(entry.queueId) },
                        dragHandle = {
                            QueueDragHandle(
                                queueId = entry.queueId,
                                visibleIndex = position,
                                entriesCount = baseDisplayEntries.size,
                                entries = baseDisplayEntries,
                                listState = listState,
                                state = reorderState,
                                onMove = onMove,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                enabled = true,
                                itemSpacing = 6.dp,
                                fallbackHeight = 66.dp,
                            )
                        },
                        modifier =
                            Modifier
                                .zIndex(if (isDraggingRow) 1f else 0f)
                                .graphicsLayer {
                                    translationY = dragTranslationY
                                    if (isDraggingRow) {
                                        scaleX = 1.015f
                                        scaleY = 1.015f
                                    }
                                }.then(
                                    if (reducedMotion || reorderState.hasPendingMove) {
                                        Modifier
                                    } else {
                                        Modifier.animateItem(
                                            fadeInSpec = AnsimuzMotion.standardTween(200),
                                            placementSpec = AnsimuzMotion.sizeChangeSpring(),
                                            fadeOutSpec = AnsimuzMotion.exitTween(160),
                                        )
                                    },
                                ),
                    )
                }
            }
        }
    }
}

@Composable
private fun ToggleModeChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val containerColor by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "queue_chip_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "queue_chip_fg",
    )
    StatusPill(
        text = label,
        containerColor = containerColor,
        contentColor = contentColor,
        modifier =
            Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

@Composable
private fun QueueEntryRow(
    entry: QueueEntry,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isDragging: Boolean,
    dragTranslationY: Float,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onPlay: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    dragHandle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotion()
    val bg by animateColorAsState(
        targetValue =
            when {
                isCurrent -> MaterialTheme.colorScheme.primaryContainer
                isDragging -> MaterialTheme.colorScheme.surfaceVariant
                else -> MaterialTheme.colorScheme.surface
            },
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "queue_entry_bg",
    )
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(bg)
                .clickable(onClick = onPlay)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        dragHandle()
        Spacer(Modifier.width(6.dp))
        Box(modifier = Modifier.size(46.dp)) {
            AnsimuzArtwork(
                url = entry.artworkUri,
                contentDescription = entry.title,
                sizeTier = ArtworkSizeTier.SMALL,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxSize(),
            )
            if (isCurrent) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPlaying) AnsimuzIcons.Equalizer else AnsimuzIcons.Pause,
                        contentDescription = "Current track",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title ?: "Untitled track",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            val meta =
                listOfNotNull(
                    entry.artist?.takeIf { it.isNotBlank() },
                    entry.durationMs?.let { formatDurationMs(it) },
                ).joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onMoveUp, enabled = canMoveUp, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = AnsimuzIcons.ArrowUp,
                contentDescription = "Move up",
                tint = if (canMoveUp) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(16.dp),
            )
        }
        IconButton(onClick = onMoveDown, enabled = canMoveDown, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = AnsimuzIcons.ArrowDown,
                contentDescription = "Move down",
                tint =
                    if (canMoveDown) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                modifier = Modifier.size(16.dp),
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = AnsimuzIcons.Delete,
                contentDescription = "Remove from queue",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}
