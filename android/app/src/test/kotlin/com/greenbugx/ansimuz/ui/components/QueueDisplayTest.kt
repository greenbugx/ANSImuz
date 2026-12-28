package com.greenbugx.ansimuz.ui.components

import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueDisplayTest {
    private fun queue(
        vararg titles: String,
        currentIndex: Int,
    ): QueueSnapshot {
        val entries =
            titles.mapIndexed { index, title ->
                QueueEntry(
                    queueId = "q$index",
                    sourceUrl = "https://music.youtube.com/watch?v=$index",
                    title = title,
                )
            }
        return QueueSnapshot(entries = entries, currentIndex = currentIndex)
    }

    @Test
    fun looseQueueShowsOnlyUpcomingTracksAfterCurrent() {
        val snapshot = queue("A", "B", "C", currentIndex = 1)
        val shown = snapshot.displayEntries()
        assertEquals(listOf("C"), shown.map { it.entry.title })
        assertEquals(listOf(2), shown.map { it.index })
    }

    @Test
    fun currentTrackIsOmittedFromQueueEvenWhenFirst() {
        val snapshot = queue("A", "B", "C", currentIndex = 0)
        val shown = snapshot.displayEntries()
        assertEquals(listOf("B", "C"), shown.map { it.entry.title })
        assertEquals(listOf(1, 2), shown.map { it.index })
    }

    @Test
    fun returningToPreviousTrackRestoresOriginalUpcomingQueue() {
        val forward = queue("Seed", "Rec1", "Rec2", "Rec3", currentIndex = 1)
        assertEquals(listOf("Rec2", "Rec3"), forward.displayEntries().map { it.entry.title })

        val backToSeed = forward.copy(currentIndex = 0)
        val shown = backToSeed.displayEntries()
        assertEquals(listOf("Rec1", "Rec2", "Rec3"), shown.map { it.entry.title })
        assertEquals(listOf(1, 2, 3), shown.map { it.index })
    }

    @Test
    fun lastTrackLeavesNothingNextInQueue() {
        val snapshot = queue("A", "B", "C", currentIndex = 2)
        assertEquals(emptyList<QueueDisplayEntry>(), snapshot.displayEntries())
    }

    @Test
    fun emptyAndUnselectedCurrentIndexAreHandled() {
        assertEquals(
            emptyList<QueueDisplayEntry>(),
            queue(currentIndex = -1).displayEntries(),
        )
        val unselected = queue("A", "B", currentIndex = -1).displayEntries()
        assertEquals(listOf("A", "B"), unselected.map { it.entry.title })
        assertEquals(listOf(0, 1), unselected.map { it.index })
    }
}
