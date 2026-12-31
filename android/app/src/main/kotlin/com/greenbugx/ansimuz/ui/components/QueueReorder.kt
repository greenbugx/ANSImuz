package com.greenbugx.ansimuz.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.performConfirmTick
import com.greenbugx.ansimuz.ui.theme.performSubtleTick
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val PENDING_REORDER_TIMEOUT_MS = 800L

/**
 * Shared drag-to-reorder state for the queue lists.
 *
 * The queue views only render upcoming entries (see [displayEntries])
 * [QueueDisplayEntry.index] carries the real index inside the playback snapshot.
 * During a drag the list keeps its original order and translates rows visually.
 * On drop the move is committed once using the real snapshot indexes, and the reordered
 * order is kept as a short-lived preview until the playback snapshot
 * catches up so the list does not flicker back to its old order.
 */
@Stable
class QueueReorderState {
    var draggingQueueId: String? by mutableStateOf(null)
        private set
    var fromVisibleIndex: Int by mutableIntStateOf(-1)
        private set
    var toVisibleIndex: Int by mutableIntStateOf(-1)
        private set
    var dragOffsetY: Float by mutableFloatStateOf(0f)
        private set
    var pendingIds: List<String>? by mutableStateOf(null)
        private set
    var itemStepPx: Float = 0f
        private set

    val hasPendingMove: Boolean
        get() = pendingIds != null

    fun startDrag(
        queueId: String,
        visibleIndex: Int,
        stepPx: Float,
    ) {
        if (draggingQueueId != null) return
        pendingIds = null
        draggingQueueId = queueId
        fromVisibleIndex = visibleIndex
        toVisibleIndex = visibleIndex
        dragOffsetY = 0f
        itemStepPx = stepPx.coerceAtLeast(1f)
    }

    fun updateDrag(
        deltaY: Float,
        entryCount: Int,
    ) {
        if (draggingQueueId == null) return
        dragOffsetY += deltaY
        updateTarget(entryCount)
    }

    fun onAutoScroll(
        consumedPx: Float,
        entryCount: Int,
    ) {
        if (draggingQueueId == null || consumedPx == 0f) return
        // The row layout moves with the scroll
        // add the same delta to the translation so the
        // dragged row stays under the pointer while its content position advances.
        dragOffsetY += consumedPx
        updateTarget(entryCount)
    }

    fun finishDrag(
        entries: List<QueueDisplayEntry>,
        onMove: (Int, Int) -> Unit,
    ): Boolean {
        val draggingId = draggingQueueId ?: return false
        val fromPosition = entries.indexOfFirst { it.entry.queueId == draggingId }
        val targetPosition = toVisibleIndex
        val canMove =
            entries.size > 1 &&
                fromPosition in entries.indices &&
                targetPosition in entries.indices &&
                targetPosition != fromPosition
        resetDrag()
        if (!canMove) return false
        val reorderedIds =
            entries.map { it.entry.queueId }.toMutableList().apply {
                val movedId = removeAt(fromPosition)
                add(targetPosition, movedId)
            }
        pendingIds = reorderedIds
        onMove(entries[fromPosition].index, entries[targetPosition].index)
        return true
    }

    fun cancelDrag() {
        resetDrag()
    }

    fun moveVisible(
        entries: List<QueueDisplayEntry>,
        fromPosition: Int,
        toPosition: Int,
        onMove: (Int, Int) -> Unit,
    ): Boolean {
        if (draggingQueueId != null) return false
        if (fromPosition !in entries.indices || toPosition !in entries.indices) return false
        if (fromPosition == toPosition) return false
        val reorderedIds =
            entries.map { it.entry.queueId }.toMutableList().apply {
                val movedId = removeAt(fromPosition)
                add(toPosition, movedId)
            }
        pendingIds = reorderedIds
        onMove(entries[fromPosition].index, entries[toPosition].index)
        return true
    }

    fun reconcileEntries(currentIds: List<String>) {
        val pending = pendingIds ?: return
        val pendingSet = pending.toSet()
        val currentSet = currentIds.toSet()
        if (currentIds == pending || currentSet != pendingSet) {
            pendingIds = null
        }
    }

    fun clearPendingIfCurrent(ids: List<String>) {
        if (pendingIds == ids) {
            pendingIds = null
        }
    }

    fun displayedEntries(entries: List<QueueDisplayEntry>): List<QueueDisplayEntry> {
        val pending = pendingIds ?: return entries
        if (entries.isEmpty()) return entries
        val byId = entries.associateBy { it.entry.queueId }
        val reordered = pending.mapNotNull { byId[it] }
        return if (reordered.size == entries.size) reordered else entries
    }

    /**
     * Vertical translation for a row at [position] while a drag is active. Rows between the
     * dragged row and the current drop target shift by one slot to preview the new order.
     */
    fun rowTranslationY(
        queueId: String,
        position: Int,
    ): Float {
        val draggingId = draggingQueueId ?: return 0f
        if (queueId == draggingId) return dragOffsetY
        val from = fromVisibleIndex
        val to = toVisibleIndex
        return when {
            to > from && position > from && position <= to -> -itemStepPx
            to < from && position >= to && position < from -> itemStepPx
            else -> 0f
        }
    }

    private fun updateTarget(entryCount: Int) {
        if (entryCount <= 1 || itemStepPx <= 0f) {
            toVisibleIndex = fromVisibleIndex
            return
        }
        toVisibleIndex =
            (fromVisibleIndex + (dragOffsetY / itemStepPx).roundToInt())
                .coerceIn(0, entryCount - 1)
    }

    private fun resetDrag() {
        draggingQueueId = null
        fromVisibleIndex = -1
        toVisibleIndex = -1
        dragOffsetY = 0f
    }
}

/**
 * Returns the entries to render for a queue list, applying the short-lived reordered preview
 * after a committed drag until the playback snapshot reflects the move.
 */
@Composable
fun rememberQueueReorderEntries(
    entries: List<QueueDisplayEntry>,
    state: QueueReorderState,
): List<QueueDisplayEntry> {
    val pendingIds = state.pendingIds
    LaunchedEffect(entries) {
        state.reconcileEntries(entries.map { it.entry.queueId })
    }
    LaunchedEffect(pendingIds) {
        if (pendingIds != null) {
            delay(PENDING_REORDER_TIMEOUT_MS)
            state.clearPendingIfCurrent(pendingIds)
        }
    }
    return state.displayedEntries(entries)
}

/**
 * Keeps the active drag inside the list viewport by auto-scrolling when the dragged row nears
 * the top or bottom edge. Must be called once per queue list.
 */
@Composable
fun QueueReorderAutoScrollEffect(
    state: QueueReorderState,
    listState: LazyListState,
    entryCount: Int,
) {
    val density = LocalDensity.current
    val maxStepPx = with(density) { 10.dp.toPx() }
    val currentEntryCount by rememberUpdatedState(entryCount)
    LaunchedEffect(state.draggingQueueId, listState) {
        if (state.draggingQueueId == null) return@LaunchedEffect
        while (state.draggingQueueId != null) {
            withFrameNanos { }
            val draggingId = state.draggingQueueId
            if (draggingId != null) {
                val layoutInfo = listState.layoutInfo
                val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == draggingId }
                if (itemInfo != null) {
                    val visualCenter = itemInfo.offset + itemInfo.size / 2f + state.dragOffsetY
                    val viewportHeight = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
                    val edge =
                        (state.itemStepPx * 0.9f)
                            .coerceAtMost(viewportHeight * 0.25f)
                            .coerceAtLeast(1f)
                    val topEdge = layoutInfo.viewportStartOffset + edge
                    val bottomEdge = layoutInfo.viewportEndOffset - edge
                    val delta =
                        when {
                            visualCenter < topEdge -> {
                                val intensity = ((topEdge - visualCenter) / edge).coerceIn(0f, 1f)
                                -maxStepPx * intensity
                            }

                            visualCenter > bottomEdge -> {
                                val intensity = ((visualCenter - bottomEdge) / edge).coerceIn(0f, 1f)
                                maxStepPx * intensity
                            }

                            else -> 0f
                        }
                    if (delta != 0f) {
                        val consumed = listState.scrollBy(delta)
                        state.onAutoScroll(consumed, currentEntryCount)
                    }
                }
            }
        }
    }
}

/**
 * Returns the vertical translation for a queue row, smoothly animating neighbouring rows to
 * their preview slots while keeping the actively dragged row directly under the pointer.
 */
@Composable
fun rememberQueueRowDragTranslation(
    queueId: String,
    position: Int,
    state: QueueReorderState,
    reducedMotion: Boolean,
): Float {
    val isDraggingRow = state.draggingQueueId == queueId
    val isPendingMove = state.hasPendingMove
    val targetShift =
        if (isDraggingRow || isPendingMove) {
            0f
        } else {
            state.rowTranslationY(queueId, position)
        }
    val shift = remember { Animatable(0f) }
    LaunchedEffect(targetShift, isDraggingRow, isPendingMove) {
        if (isDraggingRow || isPendingMove) {
            shift.snapTo(0f)
        } else if (reducedMotion) {
            shift.snapTo(targetShift)
        } else {
            shift.animateTo(targetShift, animationSpec = AnsimuzMotion.PanelExpandSpring)
        }
    }
    return if (isDraggingRow) state.dragOffsetY else shift.value
}

/**
 * Three-line hamburger handle that starts a drag reorder from its pointer input.
 *
 * The handle consumes the drag itself so row taps and the surrounding lazy list scroll do not
 * interfere. Accessibility services get explicit Move up / Move down actions.
 */
@Composable
fun QueueDragHandle(
    queueId: String,
    visibleIndex: Int,
    entriesCount: Int,
    entries: List<QueueDisplayEntry>,
    listState: LazyListState,
    state: QueueReorderState,
    onMove: (Int, Int) -> Unit,
    tint: Color,
    modifier: Modifier = Modifier,
    itemSpacing: Dp = 6.dp,
    fallbackHeight: Dp = 64.dp,
    enabled: Boolean = true,
) {
    val reducedMotion = rememberReducedMotion()
    val density = LocalDensity.current
    val spacingPx = with(density) { itemSpacing.toPx() }
    val fallbackHeightPx = with(density) { fallbackHeight.toPx() }
    val haptics = LocalHapticFeedback.current
    val isDragging = state.draggingQueueId == queueId
    val canReorder = enabled && entriesCount > 1 && !state.hasPendingMove
    val currentEntries by rememberUpdatedState(entries)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentVisibleIndex by rememberUpdatedState(visibleIndex)
    val currentEntriesCount by rememberUpdatedState(entriesCount)
    val colorScheme = MaterialTheme.colorScheme
    val tintColor by animateColorAsState(
        targetValue = if (isDragging) colorScheme.primary else tint,
        animationSpec = if (reducedMotion) tween(0) else tween(140),
        label = "queue_drag_handle_tint",
    )
    Box(
        modifier =
            modifier
                .size(36.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ).semantics {
                    contentDescription = "Drag to reorder"
                    val actions = mutableListOf<CustomAccessibilityAction>()
                    if (canReorder) {
                        if (currentVisibleIndex > 0) {
                            actions +=
                                CustomAccessibilityAction("Move up") {
                                    val moved =
                                        state.moveVisible(
                                            entries = currentEntries,
                                            fromPosition = currentVisibleIndex,
                                            toPosition = currentVisibleIndex - 1,
                                            onMove = currentOnMove,
                                        )
                                    if (moved) haptics.performSubtleTick()
                                    moved
                                }
                        }
                        if (currentVisibleIndex < currentEntriesCount - 1) {
                            actions +=
                                CustomAccessibilityAction("Move down") {
                                    val moved =
                                        state.moveVisible(
                                            entries = currentEntries,
                                            fromPosition = currentVisibleIndex,
                                            toPosition = currentVisibleIndex + 1,
                                            onMove = currentOnMove,
                                        )
                                    if (moved) haptics.performSubtleTick()
                                    moved
                                }
                        }
                    }
                    if (actions.isNotEmpty()) {
                        customActions = actions
                    }
                }.testTag("queue_drag_handle_$queueId")
                .pointerInput(queueId, canReorder, spacingPx, fallbackHeightPx) {
                    if (!canReorder) return@pointerInput
                    detectDragGestures(
                        onDragStart = {
                            val itemInfo =
                                listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == queueId }
                            val stepPx =
                                ((itemInfo?.size?.toFloat() ?: fallbackHeightPx) + spacingPx)
                                    .coerceAtLeast(1f)
                            state.startDrag(
                                queueId = queueId,
                                visibleIndex = currentVisibleIndex,
                                stepPx = stepPx,
                            )
                            haptics.performConfirmTick()
                        },
                        onDragCancel = {
                            state.cancelDrag()
                        },
                        onDragEnd = {
                            val moved = state.finishDrag(currentEntries, currentOnMove)
                            if (moved) {
                                haptics.performConfirmTick()
                            } else {
                                haptics.performSubtleTick()
                            }
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val previousTarget = state.toVisibleIndex
                            state.updateDrag(dragAmount.y, currentEntriesCount)
                            if (state.draggingQueueId == queueId && state.toVisibleIndex != previousTarget) {
                                haptics.performSubtleTick()
                            }
                        },
                    )
                },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = AnsimuzIcons.DragHandle,
            contentDescription = null,
            tint = if (canReorder) tintColor else tintColor.copy(alpha = 0.4f),
            modifier = Modifier.size(18.dp),
        )
    }
}
