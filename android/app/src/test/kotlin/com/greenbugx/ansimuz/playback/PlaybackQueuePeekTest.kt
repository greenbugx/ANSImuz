package com.greenbugx.ansimuz.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaybackQueuePeekTest {
    private fun entry(id: String): QueueEntry =
        QueueEntry(
            queueId = id,
            sourceUrl = "https://www.youtube.com/watch?v=$id",
            mediaId = id,
            title = "Track $id",
        )

    @Test
    fun peekUpcomingRespectsLinearShuffleAndRepeatModes() {
        val mgr = PlaybackQueueManager(Random(42L))
        val items = (1..5).map { entry("t$it") }
        mgr.replaceQueue(items, startIndex = 1) // current = t2

        // Linear Repeat OFF: t3, t4, t5.
        assertEquals(listOf("t3", "t4", "t5"), mgr.peekUpcoming(3).map { it.queueId })
        assertEquals(listOf("t3", "t4"), mgr.peekUpcoming(2).map { it.queueId })

        // Near end with Repeat OFF: stops at t5.
        mgr.skipTo("t4")
        assertEquals(listOf("t5"), mgr.peekUpcoming(3).map { it.queueId })
        mgr.skipTo("t5")
        assertTrue(mgr.peekUpcoming(3).isEmpty())

        // Repeat ALL wraps without duplicating current or already visited entries.
        mgr.setRepeatMode(RepeatMode.ALL)
        assertEquals(listOf("t1", "t2", "t3"), mgr.peekUpcoming(3).map { it.queueId })
        assertEquals(listOf("t1", "t2", "t3", "t4"), mgr.peekUpcoming(10).map { it.queueId })

        // Repeat ONE returns empty (active track replays).
        mgr.setRepeatMode(RepeatMode.ONE)
        assertTrue(mgr.peekUpcoming(3).isEmpty())

        // Shuffle + Repeat OFF follows shuffleOrder excluding current.
        mgr.setRepeatMode(RepeatMode.OFF)
        mgr.setShuffleEnabled(true)
        val shuffleUpcoming = mgr.peekUpcoming(4).map { it.queueId }
        assertEquals(4, shuffleUpcoming.size)
        assertTrue("t5" !in shuffleUpcoming)
        assertEquals(4, shuffleUpcoming.toSet().size)
    }
}
