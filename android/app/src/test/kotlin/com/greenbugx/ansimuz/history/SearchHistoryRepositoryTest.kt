package com.greenbugx.ansimuz.history

import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchAlbum
import com.greenbugx.ansimuz.music.MusicSearchArtist
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.TrackPlayability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class SearchHistoryRepositoryTest {
    /**
     * Thread-safe fake [SearchHistoryStore] mirroring [RoomSearchHistoryStore]
     * transactional row merge, `(selectedAtEpochMs DESC, selectionSeq DESC)`
     * ordering, and bounded trimming.
     */
    private class FakeSearchHistoryStore : SearchHistoryStore {
        private val lock = Any()
        private val rows = LinkedHashMap<String, SearchHistoryEntity>()
        private var seq = 0L
        private val snapshotFlow = MutableStateFlow<List<SearchHistoryEntity>>(emptyList())

        fun seedRawEntity(entity: SearchHistoryEntity) =
            synchronized(lock) {
                rows[entity.historyKey] = entity.copy(selectionSeq = ++seq)
                snapshotFlow.value = sortedAllLocked()
            }

        fun rawCount(): Int = synchronized(lock) { rows.size }

        override fun observeEntries(limit: Int): Flow<List<SearchHistoryEntity>> =
            snapshotFlow.map { all ->
                all.take(limit)
            }

        override suspend fun entriesSnapshot(limit: Int): List<SearchHistoryEntity> =
            synchronized(lock) {
                sortedAllLocked().take(limit)
            }

        override suspend fun recordEntry(
            entry: SearchHistoryEntity,
            maxEntries: Int,
        ) = synchronized(lock) {
            val safeLimit = maxEntries.coerceAtLeast(1)
            val existing = rows[entry.historyKey]
            val merged = if (existing != null) mergeSearchHistoryEntity(existing, entry) else entry
            rows[entry.historyKey] = merged.copy(selectionSeq = ++seq)

            val trimmed = sortedAllLocked().take(safeLimit)
            val keepKeys = trimmed.mapTo(HashSet(trimmed.size)) { it.historyKey }
            rows.keys.retainAll(keepKeys)
            snapshotFlow.value = sortedAllLocked()
        }

        override suspend fun removeByKey(historyKey: String) =
            synchronized(lock) {
                rows.remove(historyKey)
                snapshotFlow.value = sortedAllLocked()
            }

        override suspend fun clear() =
            synchronized(lock) {
                rows.clear()
                snapshotFlow.value = emptyList()
            }

        private fun sortedAllLocked(): List<SearchHistoryEntity> =
            rows.values.sortedWith(
                compareByDescending<SearchHistoryEntity> { it.selectedAtEpochMs }
                    .thenByDescending { it.selectionSeq },
            )
    }

    private fun song(
        id: String,
        title: String = "Track $id",
        artists: List<String> = listOf("Artist $id"),
        album: String? = "Album $id",
        durationMs: Long? = 180_000L,
        artworkUrl: String? = "https://cdn.example/$id.jpg",
        provider: MusicProvider = MusicProvider.YOUTUBE_MUSIC,
        sourceUrl: String? =
            if (provider == MusicProvider.YOUTUBE_MUSIC) {
                "https://www.youtube.com/watch?v=$id"
            } else {
                null
            },
        playability: TrackPlayability =
            if (provider == MusicProvider.YOUTUBE_MUSIC && sourceUrl != null) {
                TrackPlayability.PLAYABLE
            } else {
                TrackPlayability.METADATA_ONLY
            },
    ): MusicSearchResult =
        MusicSearchResult(
            providerId = id,
            provider = provider,
            title = title,
            artists = artists,
            album = album,
            durationMs = durationMs,
            artworkUrl = artworkUrl,
            sourceUrl = sourceUrl,
            playability = playability,
        )

    @Test
    fun recordsNewTrackAtFrontAndMaintainsChronologicalOrder() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            val clock = AtomicLong(1_000L)
            val repo =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { clock.getAndAdd(1_000L) },
                )

            assertTrue(repo.recentTracksSnapshot().isEmpty())

            assertTrue(repo.recordTrackSelection(song("v1", title = "First")))
            assertTrue(repo.recordTrackSelection(song("v2", title = "Second")))
            assertTrue(repo.recordTrackSelection(song("v3", title = "Third")))

            val snapshot = repo.recentTracksSnapshot()
            assertEquals(listOf("v3", "v2", "v1"), snapshot.map { it.providerId })
            assertEquals(listOf(3_000L, 2_000L, 1_000L), snapshot.map { it.selectedAtEpochMs })
            assertEquals(listOf("v3", "v2", "v1"), repo.observeRecentTracks().first().map { it.providerId })
        }

    @Test
    fun duplicateSelectionMovesExistingEntryToTopWithoutDuplicatingAndPreservesMetadata() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            var now = 1_000L
            val repo =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { now },
                )

            assertTrue(
                repo.recordTrackSelection(
                    song(
                        id = "v1",
                        title = "Track One",
                        artists = listOf("Tyler, The Creator", "Featured"),
                        album = "IGOR",
                        durationMs = 195_000L,
                        artworkUrl = "https://cdn.example/igor.jpg",
                    ),
                ),
            )
            now = 2_000L
            assertTrue(repo.recordTrackSelection(song("v2", title = "Track Two")))

            // Re-select v1 without optional fields; original metadata must be preserved while timestamp advances.
            now = 3_000L
            assertTrue(
                repo.recordTrackSelection(
                    song(
                        id = "v1",
                        title = "Track One",
                        artists = emptyList(),
                        album = null,
                        durationMs = null,
                        artworkUrl = null,
                    ),
                ),
            )

            val entries = repo.recentTracksSnapshot()
            assertEquals(2, entries.size)
            assertEquals(listOf("v1", "v2"), entries.map { it.providerId })
            val top = entries.first()
            assertEquals(3_000L, top.selectedAtEpochMs)
            assertEquals(listOf("Tyler, The Creator", "Featured"), top.artists)
            assertEquals("IGOR", top.album)
            assertEquals(195_000L, top.durationMs)
            assertEquals("https://cdn.example/igor.jpg", top.artworkUrl)
        }

    @Test
    fun enforcesMaxCapacity25EvictingOldestAndKeepingDuplicatesAtCapacity() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            val clock = AtomicLong(1_000L)
            val repo =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { clock.getAndIncrement() },
                )

            assertEquals(25, SearchHistoryRepository.MAX_HISTORY_ENTRIES)

            for (i in 1..25) {
                assertTrue(repo.recordTrackSelection(song("v$i", title = "Song $i")))
            }
            var current = repo.recentTracksSnapshot()
            assertEquals(25, current.size)
            assertEquals("v25", current.first().providerId)
            assertEquals("v1", current.last().providerId)

            // Adding 26th unique track must evict the oldest ("v1").
            assertTrue(repo.recordTrackSelection(song("v26", title = "Song 26")))
            current = repo.recentTracksSnapshot()
            assertEquals(25, current.size)
            assertEquals("v26", current.first().providerId)
            assertEquals("v2", current.last().providerId)
            assertFalse(current.any { it.providerId == "v1" })

            // Re-selecting an existing item ("v10") at full 25 capacity moves it to top without evicting anyone.
            assertTrue(repo.recordTrackSelection(song("v10", title = "Song 10")))
            current = repo.recentTracksSnapshot()
            assertEquals(25, current.size)
            assertEquals("v10", current.first().providerId)
            assertEquals("v26", current[1].providerId)
            assertTrue(current.any { it.providerId == "v2" })
        }

    @Test
    fun distinguishesDifferentTracksSharingSameTitleAndArtist() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            val clock = AtomicLong(1_000L)
            val repo =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { clock.getAndAdd(100L) },
                )

            assertTrue(repo.recordTrackSelection(song("studio123", title = "Circles", artists = listOf("Post Malone"))))
            assertTrue(repo.recordTrackSelection(song("live999", title = "Circles", artists = listOf("Post Malone"))))

            val entries = repo.recentTracksSnapshot()
            assertEquals(2, entries.size)
            assertEquals(listOf("live999", "studio123"), entries.map { it.providerId })
        }

    @Test
    fun singleDeletionRemovesOnlyTargetAndPersistsAcrossRepositoryRecreation() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            val clock = AtomicLong(1_000L)
            val repo1 =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { clock.getAndAdd(100L) },
                )

            repo1.recordTrackSelection(song("a"))
            repo1.recordTrackSelection(song("b"))
            repo1.recordTrackSelection(song("c"))

            val targetKey = repo1.recentTracksSnapshot().first { it.providerId == "b" }.historyKey
            repo1.removeEntry(targetKey)
            repo1.removeEntry("song:ytmusic:does_not_exist")

            // Simulate app restart / ViewModel recreation with a brand new repository
            // reading the same persistent store.
            val repo2 = SearchHistoryRepository(store = store, ioDispatcher = Dispatchers.Unconfined)
            assertEquals(listOf("c", "a"), repo2.recentTracksSnapshot().map { it.providerId })
        }

    @Test
    fun rejectsUnplayableMetadataOnlyOrIncompleteResultsAndHandlesMissingArtwork() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            val repo =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { 5_000L },
                )

            assertFalse(repo.recordTrackSelection(song("sp1", provider = MusicProvider.SPOTIFY)))
            assertFalse(
                repo.recordTrackSelection(
                    MusicSearchResult(
                        providerId = null,
                        provider = MusicProvider.YOUTUBE_MUSIC,
                        title = "Missing Url",
                        artists = emptyList(),
                        sourceUrl = null,
                        playability = TrackPlayability.PLAYABLE,
                    ),
                ),
            )
            assertFalse(repo.recordTrackSelection(song("vBlank", title = "   ")))
            assertTrue(repo.recentTracksSnapshot().isEmpty())

            // Missing artwork & empty artist list must still persist and convert back cleanly for replay.
            val noArt =
                MusicSearchResult(
                    providerId = "rawVid1",
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    title = "Instrumental",
                    artists = emptyList(),
                    artworkUrl = null,
                    sourceUrl = "https://www.youtube.com/watch?v=rawVid1",
                    playability = TrackPlayability.PLAYABLE,
                )
            assertTrue(repo.recordTrackSelection(noArt))
            val restored = repo.recentTracksSnapshot().single()
            assertNull(restored.artworkUrl)
            assertEquals("", restored.artistDisplay)
            assertTrue(restored.isPlayable)
            val backToSearchResult = restored.toMusicSearchResult()
            assertNotNull(backToSearchResult)
            assertTrue(backToSearchResult!!.isPlayable)
            assertEquals("https://www.youtube.com/watch?v=rawVid1", backToSearchResult.sourceUrl)
        }

    @Test
    fun mediaTypeDiscriminatorSupportsFutureTypesWithoutExposingThemAsSongHistory() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            val repo =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { 2_000L },
                )

            val albumKey =
                buildSearchHistoryKey(
                    mediaType = SearchMediaType.ALBUM,
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    providerId = "sharedId1",
                    sourceUrl = null,
                )
            val artistKey =
                buildSearchHistoryKey(
                    mediaType = SearchMediaType.ARTIST,
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    providerId = "sharedId1",
                    sourceUrl = null,
                )
            val epKey =
                buildSearchHistoryKey(
                    mediaType = SearchMediaType.EP,
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    providerId = "sharedId1",
                    sourceUrl = null,
                )
            assertEquals("album:ytmusic:sharedId1", albumKey)
            assertEquals("artist:ytmusic:sharedId1", artistKey)
            assertEquals("ep:ytmusic:sharedId1", epKey)

            store.seedRawEntity(
                SearchHistoryEntity(
                    historyKey = albumKey!!,
                    mediaType = SearchMediaType.ALBUM.id,
                    provider = MusicProvider.YOUTUBE_MUSIC.id,
                    entityId = "sharedId1",
                    title = "Album Title",
                    artistsJson = "[\"Artist\"]",
                    album = null,
                    durationMs = null,
                    artworkUrl = null,
                    sourceUrl = null,
                    selectedAtEpochMs = 9_000L,
                    selectionSeq = 1L,
                ),
            )
            assertTrue(repo.recordTrackSelection(song("sharedId1", title = "Song Title")))

            val history = repo.recentEntriesSnapshot()
            assertEquals(2, history.size)
            assertEquals(
                listOf("album:ytmusic:sharedId1", "song:ytmusic:sharedId1"),
                history.map { it.historyKey },
            )
            assertEquals(SearchMediaType.ALBUM, history[0].mediaType)
            assertEquals(SearchMediaType.SONG, history[1].mediaType)

            // Non-song entry converts cleanly to null in song-only replay helper and converts to album model.
            val futureAlbumEntry =
                SearchHistoryEntry(
                    historyKey = albumKey,
                    mediaType = SearchMediaType.ALBUM,
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    providerId = "sharedId1",
                    title = "Album Title",
                    artists = listOf("Artist"),
                    album = "2024",
                    selectedAtEpochMs = 9_000L,
                )
            assertNull(futureAlbumEntry.toMusicSearchResult())
            assertFalse(futureAlbumEntry.isPlayable)
            assertEquals("Album • Artist • 2024", futureAlbumEntry.toMusicSearchAlbum()?.descriptionDisplay)
        }

    @Test
    fun recordArtistAndAlbumAndEpSelectionsPersistConvertAndBumpOnRevisit() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            var now = 1_000L
            val repo =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { now },
                )

            assertFalse(repo.recordArtistSelection(MusicSearchArtist("", "No Id")))
            assertFalse(repo.recordAlbumSelection(MusicSearchAlbum("", "No Id")))

            assertTrue(
                repo.recordArtistSelection(
                    MusicSearchArtist(
                        artistId = "UC_sza",
                        name = "SZA",
                        description = "9.85 crore monthly listeners",
                        artworkUrl = "https://img.example/sza.jpg",
                    ),
                ),
            )
            now = 2_000L
            assertTrue(
                repo.recordAlbumSelection(
                    MusicSearchAlbum(
                        albumId = "MPREb_sos",
                        title = "SOS",
                        releaseType = "Album",
                        artists = listOf("SZA"),
                        year = "2022",
                        artworkUrl = "https://img.example/sos.jpg",
                    ),
                ),
            )
            now = 3_000L
            assertTrue(
                repo.recordAlbumSelection(
                    MusicSearchAlbum(
                        albumId = "MPREb_mdm",
                        title = "My Dear Melancholy,",
                        releaseType = "EP",
                        artists = listOf("The Weeknd"),
                        year = "2018",
                        artworkUrl = "https://img.example/mdm.jpg",
                    ),
                ),
            )
            now = 4_000L
            assertTrue(repo.recordTrackSelection(song("vid_snooze", title = "Snooze")))

            val entries = repo.recentEntriesSnapshot()
            assertEquals(
                listOf(
                    "song:ytmusic:vid_snooze",
                    "ep:ytmusic:MPREb_mdm",
                    "album:ytmusic:MPREb_sos",
                    "artist:ytmusic:UC_sza",
                ),
                entries.map { it.historyKey },
            )

            val artistEntry = entries[3].toMusicSearchArtist()!!
            assertEquals("SZA", artistEntry.name)
            assertEquals("9.85 crore monthly listeners", artistEntry.description)
            val albumEntry = entries[2].toMusicSearchAlbum()!!
            assertEquals("Album • SZA • 2022", albumEntry.descriptionDisplay)
            val epEntry = entries[1].toMusicSearchAlbum()!!
            assertEquals("EP • The Weeknd • 2018", epEntry.descriptionDisplay)

            // Reopening Artist from Search History bumps it to the top without duplicating entries.
            now = 5_000L
            assertTrue(repo.bumpEntry(entries[3]))
            val bumped = repo.recentEntriesSnapshot()
            assertEquals(4, bumped.size)
            assertEquals("artist:ytmusic:UC_sza", bumped.first().historyKey)
        }

    @Test
    fun playbackGateRecordsOnlyAcceptedSearchSelectionsAndNeverOnHomeOrFailure() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            var now = 1_000L
            val repo =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { now },
                )

            // Home playback (recordSearchHistory = false) must not enter Search History.
            val homeErrors = AtomicInteger(0)
            attachSearchHistoryRecording(
                result = song("home1"),
                playbackFuture = CompletableFuture.completedFuture(Unit),
                recordSearchHistory = false,
                scope = this,
                repository = repo,
                onFailure = { homeErrors.incrementAndGet() },
            )
            yield()
            assertEquals(0, homeErrors.get())
            assertTrue(repo.recentTracksSnapshot().isEmpty())

            // Failed playback request must report error and NOT record history.
            val failedFuture =
                CompletableFuture<Unit>().apply {
                    completeExceptionally(IllegalStateException("Disconnected"))
                }
            val recordedFailures = AtomicInteger(0)
            attachSearchHistoryRecording(
                result = song("fail1"),
                playbackFuture = failedFuture,
                recordSearchHistory = true,
                scope = this,
                repository = repo,
                onFailure = { recordedFailures.incrementAndGet() },
            )
            yield()
            assertEquals(1, recordedFailures.get())
            assertTrue(repo.recentTracksSnapshot().isEmpty())

            // Accepted Search playback records once and replays from history bumping timestamp cleanly.
            val s1 = song("search1", title = "Search Hit 1")
            val s2 = song("search2", title = "Search Hit 2")
            attachSearchHistoryRecording(
                result = s1,
                playbackFuture = CompletableFuture.completedFuture(Unit),
                recordSearchHistory = true,
                scope = this,
                repository = repo,
                onFailure = {},
            )
            yield()
            now = 2_000L
            attachSearchHistoryRecording(
                result = s2,
                playbackFuture = CompletableFuture.completedFuture(Unit),
                recordSearchHistory = true,
                scope = this,
                repository = repo,
                onFailure = {},
            )
            yield()
            assertEquals(listOf("search2", "search1"), repo.recentTracksSnapshot().map { it.providerId })

            now = 3_000L
            val replayResult = repo.recentTracksSnapshot().last().toMusicSearchResult()!!
            attachSearchHistoryRecording(
                result = replayResult,
                playbackFuture = CompletableFuture.completedFuture(Unit),
                recordSearchHistory = true,
                scope = this,
                repository = repo,
                onFailure = {},
            )
            yield()
            assertEquals(listOf("search1", "search2"), repo.recentTracksSnapshot().map { it.providerId })
        }

    @Test
    fun concurrentWritesAndDeletionPreserveCapAndNeverResurrectDeletedItem() =
        runBlocking {
            val store = FakeSearchHistoryStore()
            val clock = AtomicLong(1_000L)
            val repo =
                SearchHistoryRepository(
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    clock = { clock.getAndIncrement() },
                )

            val jobs =
                (1..40).map { i ->
                    async(Dispatchers.Default) {
                        repo.recordTrackSelection(song("c$i", title = "Concurrent $i"))
                    }
                }
            jobs.awaitAll()

            val afterWrites = repo.recentTracksSnapshot()
            assertEquals(25, afterWrites.size)
            assertEquals(afterWrites.size, afterWrites.distinctBy { it.historyKey }.size)

            // Delete top entry while writing more entries; deleted entry must stay absent.
            val victim = afterWrites.first()
            repo.removeEntry(victim.historyKey)
            repo.recordTrackSelection(song("final1"))
            repo.recordTrackSelection(song("final2"))

            val finalSnapshot = repo.recentTracksSnapshot()
            assertEquals(25, finalSnapshot.size)
            assertFalse(finalSnapshot.any { it.historyKey == victim.historyKey })
            assertEquals(listOf("final2", "final1"), finalSnapshot.take(2).map { it.providerId })
        }
}
