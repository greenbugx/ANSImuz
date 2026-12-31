package com.greenbugx.ansimuz.ui.components

import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueReorderTest {
    private fun displayEntries(
        vararg titles: String,
        currentIndex: Int,
    ): List<QueueDisplayEntry> {
        val entries =
            titles.mapIndexed { index, title ->
                QueueEntry(
                    queueId = "q$index",
                    sourceUrl = "https://music.youtube.com/watch?v=$index",
                    title = title,
                )
            }
        return QueueSnapshot(entries = entries, currentIndex = currentIndex).displayEntries()
    }

    @Test
    fun dragUpUsesRealSnapshotIndicesAndPreviewsOrder() {
        // Current track is q0, upcoming visible entries are q1 (1), q2 (2), q3 (3).
        val base = displayEntries("A", "B", "C", "D", currentIndex = 0)
        val state = QueueReorderState()
        var committed: Pair<Int, Int>? = null

        state.startDrag(queueId = "q3", visibleIndex = 2, stepPx = 100f)
        state.updateDrag(deltaY = -100f, entryCount = base.size)

        assertEquals(2, state.fromVisibleIndex)
        assertEquals(1, state.toVisibleIndex)
        assertEquals(-100f, state.rowTranslationY("q3", 2))
        assertEquals(100f, state.rowTranslationY("q2", 1))
        assertEquals(0f, state.rowTranslationY("q1", 0))

        val moved =
            state.finishDrag(base) { from, to ->
                committed = from to to
            }
        assertTrue(moved)
        assertEquals(3 to 2, committed)
        assertNull(state.draggingQueueId)
        assertEquals(
            listOf("q1", "q3", "q2"),
            state.displayedEntries(base).map { it.entry.queueId },
        )
    }

    @Test
    fun dragDownUsesRealSnapshotIndicesAndPreviewsOrder() {
        // Current track is q1, upcoming visible entries are q2 (2), q3 (3), q4 (4).
        val base = displayEntries("A", "B", "C", "D", "E", currentIndex = 1)
        val state = QueueReorderState()
        var committed: Pair<Int, Int>? = null

        state.startDrag(queueId = "q2", visibleIndex = 0, stepPx = 100f)
        state.updateDrag(deltaY = 200f, entryCount = base.size)

        assertEquals(2, state.toVisibleIndex)
        assertEquals(200f, state.rowTranslationY("q2", 0))
        assertEquals(-100f, state.rowTranslationY("q3", 1))
        assertEquals(-100f, state.rowTranslationY("q4", 2))

        val moved =
            state.finishDrag(base) { from, to ->
                committed = from to to
            }
        assertTrue(moved)
        assertEquals(2 to 4, committed)
        assertEquals(
            listOf("q3", "q4", "q2"),
            state.displayedEntries(base).map { it.entry.queueId },
        )
    }

    @Test
    fun dragRoundTripWhenQueueHasNoCurrentTrackUsesVisibleIndices() {
        val base = displayEntries("A", "B", "C", currentIndex = -1)
        val state = QueueReorderState()
        var committed: Pair<Int, Int>? = null

        state.startDrag(queueId = "q1", visibleIndex = 1, stepPx = 100f)
        state.updateDrag(deltaY = -150f, entryCount = base.size)
        assertEquals(0, state.toVisibleIndex)

        assertTrue(state.finishDrag(base) { from, to -> committed = from to to })
        assertEquals(1 to 0, committed)
    }

    @Test
    fun dropWithoutTargetChangeDoesNotCommitOrSetPreview() {
        val base = displayEntries("A", "B", "C", currentIndex = 0)
        val state = QueueReorderState()
        var commitCount = 0

        state.startDrag(queueId = "q1", visibleIndex = 0, stepPx = 100f)
        state.updateDrag(deltaY = 20f, entryCount = base.size)
        assertFalse(state.finishDrag(base) { _, _ -> commitCount += 1 })
        assertEquals(0, commitCount)
        assertNull(state.draggingQueueId)
        assertNull(state.pendingIds)
        assertEquals(base, state.displayedEntries(base))
    }

    @Test
    fun cancelDragClearsActiveDragWithoutCommitting() {
        val base = displayEntries("A", "B", "C", currentIndex = 0)
        val state = QueueReorderState()

        state.startDrag(queueId = "q2", visibleIndex = 1, stepPx = 100f)
        state.updateDrag(deltaY = -120f, entryCount = base.size)
        assertEquals(0, state.toVisibleIndex)
        state.cancelDrag()

        assertNull(state.draggingQueueId)
        assertNull(state.pendingIds)
        assertEquals(0f, state.rowTranslationY("q2", 1))
        assertEquals(base, state.displayedEntries(base))
    }

    @Test
    fun autoScrollAdvancesTargetWhileKeepingRowUnderPointer() {
        val base = displayEntries("A", "B", "C", "D", currentIndex = 0)
        val state = QueueReorderState()

        state.startDrag(queueId = "q1", visibleIndex = 0, stepPx = 100f)
        state.onAutoScroll(consumedPx = 100f, entryCount = base.size)
        assertEquals(1, state.toVisibleIndex)
        assertEquals(100f, state.dragOffsetY)

        state.onAutoScroll(consumedPx = -100f, entryCount = base.size)
        assertEquals(0, state.toVisibleIndex)
        assertEquals(0f, state.dragOffsetY)
    }

    @Test
    fun accessibilityMoveUsesRealIndicesAndPreviewsOrder() {
        val base = displayEntries("A", "B", "C", "D", currentIndex = 0)
        val state = QueueReorderState()
        var committed: Pair<Int, Int>? = null

        val moved = state.moveVisible(base, fromPosition = 0, toPosition = 1) { from, to -> committed = from to to }
        assertTrue(moved)
        assertEquals(1 to 2, committed)
        assertEquals(
            listOf("q2", "q1", "q3"),
            state.displayedEntries(base).map { it.entry.queueId },
        )
        assertTrue(state.hasPendingMove)
    }

    @Test
    fun pendingPreviewClearsWhenSnapshotCatchesUpOrEntriesChange() {
        val base = displayEntries("A", "B", "C", "D", currentIndex = 0)
        val state = QueueReorderState()
        state.moveVisible(base, fromPosition = 0, toPosition = 2) { _, _ -> }
        assertEquals(
            listOf("q2", "q3", "q1"),
            state.displayedEntries(base).map { it.entry.queueId },
        )

        // Snapshot still has the old order (same entry set): keep the preview.
        state.reconcileEntries(base.map { it.entry.queueId })
        assertTrue(state.hasPendingMove)

        // Snapshot catches up to the committed order: clear pending.
        state.reconcileEntries(listOf("q2", "q3", "q1"))
        assertFalse(state.hasPendingMove)
        assertEquals(base, state.displayedEntries(base))

        // A different entry set clears an in-flight preview immediately.
        state.moveVisible(base, fromPosition = 0, toPosition = 1) { _, _ -> }
        state.reconcileEntries(listOf("q1", "q2"))
        assertFalse(state.hasPendingMove)
        assertEquals(base, state.displayedEntries(base))
    }
}
