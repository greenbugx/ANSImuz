package com.greenbugx.ansimuz.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueRecommendationManagerTest {
    private fun entry(
        id: String,
        mediaId: String = id,
        title: String = "Track $id",
        artist: String = "Artist $id",
        origin: QueueEntryOrigin = QueueEntryOrigin.DEFAULT,
        sourceUrl: String = "https://www.youtube.com/watch?v=$mediaId",
    ) = QueueEntry(
        queueId = id,
        sourceUrl = sourceUrl,
        mediaId = mediaId,
        title = title,
        artist = artist,
        origin = origin,
    )

    @Test
    fun `search playback inserts recommendations ahead of remaining search results and preserves search tail`() {
        val manager = PlaybackQueueManager(Random(1))
        val searchEntries =
            (0 until 5).map { i ->
                entry(
                    id = "s$i",
                    mediaId = "vid_s$i",
                    title = "505 Version $i",
                    artist = "Arctic Monkeys",
                    origin = QueueEntryOrigin.SEARCH_RESULT,
                )
            }
        val ctx =
            QueuePlaybackContext.create(
                type = PlaybackContextType.SEARCH_PLAYBACK,
                initialSeedVideoId = "vid_s0",
            )
        assertTrue(manager.replaceQueue(searchEntries, startIndex = 0, newContext = ctx))
        assertEquals(0, manager.playableUpcomingForAutoplay())

        val batch1 =
            (1..7).map { i ->
                entry(
                    id = "r$i",
                    mediaId = "vid_r$i",
                    title = "Rec Track $i",
                    artist = "Indie Band $i",
                    origin = QueueEntryOrigin.RECOMMENDATION,
                )
            }
        val insert1 = manager.insertRecommendations(ctx.contextId, batch1, usedSeedVideoId = "vid_s0")
        assertTrue(insert1.applied)
        assertEquals(7, insert1.addedCount)

        // Expected order: s0 (current), r1..r7, s1..s4 preserved behind.
        val order1 = manager.snapshot().entries.map { it.queueId }
        assertEquals(
            listOf("s0", "r1", "r2", "r3", "r4", "r5", "r6", "r7", "s1", "s2", "s3", "s4"),
            order1,
        )
        assertEquals(7, manager.playableUpcomingForAutoplay())

        // Advancing plays recommendations first, not the second search result.
        assertEquals("r1", manager.next(forAutoAdvance = true)?.queueId)
        assertEquals(6, manager.playableUpcomingForAutoplay())
        assertEquals("r2", manager.next(forAutoAdvance = true)?.queueId)
        assertEquals("r3", manager.next(forAutoAdvance = true)?.queueId)
        assertEquals("r4", manager.next(forAutoAdvance = true)?.queueId)
        assertEquals(3, manager.playableUpcomingForAutoplay())

        // Replenish batch 2 when upcoming priority supply hits 3.
        val batch2 =
            (8..14).map { i ->
                entry(
                    id = "r$i",
                    mediaId = "vid_r$i",
                    title = "Rec Track $i",
                    artist = "Alt Band $i",
                    origin = QueueEntryOrigin.RECOMMENDATION,
                )
            }
        val insert2 = manager.insertRecommendations(ctx.contextId, batch2, usedSeedVideoId = "vid_r4")
        assertTrue(insert2.applied)
        assertEquals(7, insert2.addedCount)

        // Batch 2 inserted after r7 and still ahead of preserved s1..s4.
        val order2 = manager.snapshot().entries.map { it.queueId }
        assertEquals(
            listOf(
                "s0",
                "r1",
                "r2",
                "r3",
                "r4",
                "r5",
                "r6",
                "r7",
                "r8",
                "r9",
                "r10",
                "r11",
                "r12",
                "r13",
                "r14",
                "s1",
                "s2",
                "s3",
                "s4",
            ),
            order2,
        )
        assertEquals(10, manager.playableUpcomingForAutoplay())
        assertEquals(2, manager.snapshot().playbackContext.batchesRequested)
        assertEquals(14, manager.snapshot().playbackContext.recommendationsAdded)
    }

    @Test
    fun `manual play next entries stay ahead of inserted recommendations and ahead of search results`() {
        val manager = PlaybackQueueManager(Random(1))
        val searchEntries =
            (0..3).map { i ->
                entry("s$i", origin = QueueEntryOrigin.SEARCH_RESULT)
            }
        val ctx = QueuePlaybackContext.create(PlaybackContextType.SEARCH_PLAYBACK, initialSeedVideoId = "s0")
        assertTrue(manager.replaceQueue(searchEntries, startIndex = 0, newContext = ctx))

        val manualNext = entry("m1", origin = QueueEntryOrigin.MANUAL)
        assertTrue(
            manager.insertEntry(
                index = 1,
                entry = manualNext,
                contextHint = QueuePlaybackContext.create(PlaybackContextType.MANUAL_QUEUE),
            ),
        )
        // Context stays SEARCH_PLAYBACK when manual item added.
        assertEquals(PlaybackContextType.SEARCH_PLAYBACK, manager.playbackContext().type)
        assertEquals(1, manager.playableUpcomingForAutoplay())

        val recs = (1..5).map { i -> entry("r$i", origin = QueueEntryOrigin.RECOMMENDATION) }
        assertTrue(manager.insertRecommendations(ctx.contextId, recs).applied)

        // Manual "Play Next" goes right after current, then recommendations, then search results.
        assertEquals(
            listOf("s0", "m1", "r1", "r2", "r3", "r4", "r5", "s1", "s2", "s3"),
            manager.snapshot().entries.map { it.queueId },
        )
    }

    @Test
    fun `protected collection contexts reject recommendation insertion`() {
        val excludedTypes =
            listOf(
                PlaybackContextType.UNSPECIFIED,
                PlaybackContextType.ALBUM,
                PlaybackContextType.PLAYLIST,
                PlaybackContextType.LIKED_SONGS,
                PlaybackContextType.USER_PLAYLIST,
                PlaybackContextType.LIBRARY_COLLECTION,
                PlaybackContextType.LOCAL_MUSIC,
                PlaybackContextType.DOWNLOADS,
            )

        for (type in excludedTypes) {
            val manager = PlaybackQueueManager(Random(1))
            val ctx = QueuePlaybackContext.create(type = type, initialSeedVideoId = "vid_1")
            val tracks =
                listOf(
                    entry("c1", origin = QueueEntryOrigin.COLLECTION),
                    entry("c2", origin = QueueEntryOrigin.COLLECTION),
                )
            assertTrue(manager.replaceQueue(tracks, startIndex = 0, newContext = ctx))
            assertFalse("$type should not be eligible", manager.playbackContext().isRecommendationEligible)
            assertEquals(0, manager.playableUpcomingForAutoplay())

            val result =
                manager.insertRecommendations(
                    expectedContextId = ctx.contextId,
                    recommendations = listOf(entry("r1", origin = QueueEntryOrigin.RECOMMENDATION)),
                )
            assertFalse("$type must reject insertRecommendations", result.applied)
            assertEquals(2, manager.size())
        }
    }

    @Test
    fun `stale contextId after switching from search to album is safely rejected`() {
        val manager = PlaybackQueueManager(Random(1))
        val searchCtx = QueuePlaybackContext.create(PlaybackContextType.SEARCH_PLAYBACK, initialSeedVideoId = "vid_s0")
        assertTrue(manager.replaceQueue(listOf(entry("s0", origin = QueueEntryOrigin.SEARCH_RESULT)), 0, searchCtx))

        val albumCtx = QueuePlaybackContext.create(PlaybackContextType.ALBUM, sourceId = "alb_1")
        assertTrue(manager.replaceQueue(listOf(entry("a1", origin = QueueEntryOrigin.COLLECTION)), 0, albumCtx))

        val staleInsert =
            manager.insertRecommendations(
                expectedContextId = searchCtx.contextId,
                recommendations = listOf(entry("r1", origin = QueueEntryOrigin.RECOMMENDATION)),
            )
        assertFalse(staleInsert.applied)
        assertFalse(staleInsert.contextMatched)
        assertEquals(listOf("a1"), manager.snapshot().entries.map { it.queueId })
    }

    @Test
    fun `local uri overrides eligible context to LOCAL_MUSIC`() {
        val manager = PlaybackQueueManager(Random(1))
        val eligible = QueuePlaybackContext.create(PlaybackContextType.STANDALONE_SONG, initialSeedVideoId = "local")
        val localTrack =
            entry(
                id = "loc1",
                sourceUrl = "file:///storage/emulated/0/Music/song.mp3",
                origin = QueueEntryOrigin.DEFAULT,
            )
        assertTrue(manager.replaceQueue(listOf(localTrack), startIndex = 0, newContext = eligible))
        assertEquals(PlaybackContextType.LOCAL_MUSIC, manager.playbackContext().type)
        assertFalse(manager.playbackContext().isRecommendationEligible)
    }

    @Test
    fun `adding protected collection track to active eligible queue locks context to protected`() {
        val manager = PlaybackQueueManager(Random(1))
        val ctx = QueuePlaybackContext.create(PlaybackContextType.STANDALONE_SONG, initialSeedVideoId = "t1")
        assertTrue(manager.replaceQueue(listOf(entry("t1")), startIndex = 0, newContext = ctx))
        assertTrue(manager.playbackContext().isRecommendationEligible)

        assertTrue(
            manager.addEntry(
                entry("alb1", origin = QueueEntryOrigin.COLLECTION),
                contextHint = QueuePlaybackContext.create(PlaybackContextType.ALBUM, sourceId = "alb_x"),
            ),
        )
        assertEquals(PlaybackContextType.ALBUM, manager.playbackContext().type)
        assertFalse(manager.playbackContext().isRecommendationEligible)
    }

    @Test
    fun `standalone and manual queue count all playable upcoming tracks and deduplicate additions`() {
        val manager = PlaybackQueueManager(Random(1))
        val ctx = QueuePlaybackContext.create(PlaybackContextType.MANUAL_QUEUE, initialSeedVideoId = "m1")
        val initial = (1..5).map { i -> entry("m$i", mediaId = "vid_m$i", origin = QueueEntryOrigin.MANUAL) }
        assertTrue(manager.replaceQueue(initial, startIndex = 0, newContext = ctx))
        assertEquals(4, manager.playableUpcomingForAutoplay())

        assertEquals("m2", manager.next()?.queueId)
        assertEquals(3, manager.playableUpcomingForAutoplay())

        val incoming =
            listOf(
                entry("dup_id", mediaId = "vid_m2", title = "Other"), // duplicate mediaId of current
                entry("dup_sig", mediaId = "vid_new", title = "Track m3", artist = "Artist m3"), // duplicate signature
                entry("rec_ok_1", mediaId = "vid_rec1", title = "Fresh 1", artist = "Fresh Artist 1"),
                entry("rec_ok_2", mediaId = "vid_rec2", title = "Fresh 2", artist = "Fresh Artist 2"),
            )
        val result = manager.insertRecommendations(ctx.contextId, incoming, usedSeedVideoId = "vid_m2")
        assertTrue(result.applied)
        assertEquals(2, result.addedCount)
        assertEquals(
            listOf("m1", "m2", "m3", "m4", "m5", "rec_ok_1", "rec_ok_2"),
            manager.snapshot().entries.map { it.queueId },
        )
    }

    @Test
    fun `repeat mode disables replenishment and restore preserves playbackContext`() {
        val manager = PlaybackQueueManager(Random(7))
        val ctx = QueuePlaybackContext.create(PlaybackContextType.STANDALONE_SONG, initialSeedVideoId = "s1")
        assertTrue(manager.replaceQueue(listOf(entry("s1")), startIndex = 0, newContext = ctx))

        manager.setRepeatMode(RepeatMode.ONE)
        assertFalse(
            manager.insertRecommendations(ctx.contextId, listOf(entry("r1"))).applied,
        )
        manager.setRepeatMode(RepeatMode.ALL)
        assertFalse(
            manager.insertRecommendations(ctx.contextId, listOf(entry("r1"))).applied,
        )
        manager.setRepeatMode(RepeatMode.OFF)
        assertTrue(
            manager.insertRecommendations(ctx.contextId, listOf(entry("r1"))).applied,
        )

        val restoredManager = PlaybackQueueManager(Random(7))
        val snap = manager.snapshot()
        assertTrue(
            restoredManager.restoreState(
                restoredEntries = snap.entries,
                restoredCurrentQueueId = snap.currentEntry?.queueId,
                restoredRepeatMode = snap.repeatMode,
                restoredShuffleEnabled = snap.shuffleEnabled,
                restoredPlaybackContext = snap.playbackContext,
            ),
        )
        assertEquals(snap.playbackContext, restoredManager.playbackContext())
        assertEquals(
            listOf(QueueEntryOrigin.DEFAULT, QueueEntryOrigin.RECOMMENDATION),
            restoredManager.snapshot().entries.map { it.origin },
        )
    }

    @Test
    fun `shuffle mode keeps newly inserted search recommendations before remaining search results`() {
        val manager = PlaybackQueueManager(Random(42))
        manager.setShuffleEnabled(true)
        val ctx = QueuePlaybackContext.create(PlaybackContextType.SEARCH_PLAYBACK, initialSeedVideoId = "s0")
        val entries = (0..3).map { i -> entry("s$i", origin = QueueEntryOrigin.SEARCH_RESULT) }
        assertTrue(manager.replaceQueue(entries, startIndex = 0, newContext = ctx))

        val recs = (1..5).map { i -> entry("r$i", origin = QueueEntryOrigin.RECOMMENDATION) }
        assertTrue(manager.insertRecommendations(ctx.contextId, recs).applied)

        val firstNext = manager.next(forAutoAdvance = true)
        assertEquals(QueueEntryOrigin.RECOMMENDATION, firstNext?.origin)
        assertEquals(manager.size(), manager.shuffleOrderSnapshot().size)
    }
}
