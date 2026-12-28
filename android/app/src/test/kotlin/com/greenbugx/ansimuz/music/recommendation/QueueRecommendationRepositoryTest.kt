package com.greenbugx.ansimuz.music.recommendation

import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.core.network.BackendHttpException
import com.greenbugx.ansimuz.history.AlbumCacheEntity
import com.greenbugx.ansimuz.history.AlbumMappingEntity
import com.greenbugx.ansimuz.history.ArtistPlayRow
import com.greenbugx.ansimuz.history.FeedSnapshotEntity
import com.greenbugx.ansimuz.history.HomeFeedStore
import com.greenbugx.ansimuz.history.LikedSongEntity
import com.greenbugx.ansimuz.history.MonochromeAlbumEntity
import com.greenbugx.ansimuz.history.SeedRow
import com.greenbugx.ansimuz.history.TrackMappingEntity
import com.greenbugx.ansimuz.history.TrackPlayRow
import com.greenbugx.ansimuz.music.catalog.MatchedAlbum
import com.greenbugx.ansimuz.music.catalog.MatchedTrack
import com.greenbugx.ansimuz.music.catalog.YouTubeMusicCatalogDataSource
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import com.greenbugx.ansimuz.music.monochrome.MonochromeTrack
import com.greenbugx.ansimuz.playback.PlaybackContextType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class QueueRecommendationRepositoryTest {
    private class FakeHomeFeedStore : HomeFeedStore {
        private val lock = Any()
        var recentRows: List<TrackPlayRow> = emptyList()
        var topArtistRows: List<ArtistPlayRow> = emptyList()
        var likedRows: List<LikedSongEntity> = emptyList()
        val albumCaches = LinkedHashMap<String, AlbumCacheEntity>()

        override suspend fun snapshot(): FeedSnapshotEntity? = null

        override suspend fun upsertSnapshot(snapshot: FeedSnapshotEntity) {}

        override suspend fun seedCandidates(limit: Int): List<SeedRow> = emptyList()

        override suspend fun recentlyPlayed(limit: Int): List<TrackPlayRow> =
            synchronized(lock) { recentRows.take(limit) }

        override suspend fun topArtists(
            sinceEpochMs: Long,
            limit: Int,
        ): List<ArtistPlayRow> = synchronized(lock) { topArtistRows.take(limit) }

        override suspend fun likedSongsSnapshot(limit: Int): List<LikedSongEntity> =
            synchronized(lock) { likedRows.take(limit) }

        override suspend fun mappingForMonochromeId(monochromeId: String): TrackMappingEntity? = null

        override suspend fun upsertMapping(mapping: TrackMappingEntity) {}

        override suspend fun monochromeAlbum(monochromeId: String): MonochromeAlbumEntity? = null

        override suspend fun upsertMonochromeAlbum(album: MonochromeAlbumEntity) {}

        override suspend fun albumMappingForMonochromeId(monochromeId: String): AlbumMappingEntity? = null

        override suspend fun upsertAlbumMapping(mapping: AlbumMappingEntity) {}

        override suspend fun albumCache(albumId: String): AlbumCacheEntity? =
            synchronized(lock) { albumCaches[albumId] }

        override suspend fun upsertAlbumCache(cache: AlbumCacheEntity) =
            synchronized(lock) {
                albumCaches[cache.albumId] = cache
            }
    }

    private class FakeCatalog : YouTubeMusicCatalogDataSource {
        val radioCalls = AtomicInteger(0)
        val searchCalls = AtomicInteger(0)
        var radioGate: CompletableDeferred<Unit>? = null
        var radioHandler: suspend (String, Int) -> String = { seed, limit ->
            val arr = JSONArray()
            for (i in 1..limit) {
                val id = "${seed}_rec_$i"
                arr.put(
                    JSONObject().apply {
                        put("id", id)
                        put("kind", "song")
                        put("title", "Song $i")
                        put("subtitle", "Artist ${(i % 8) + 1}")
                        put("artists", JSONArray().put(JSONObject().put("name", "Artist ${(i % 8) + 1}")))
                        put("album", "Album $i")
                        put("artworkUrl", "https://img.example/$id.jpg")
                        put("sourceUrl", "https://www.youtube.com/watch?v=$id")
                        put("durationMs", 180_000L + i * 1_000L)
                    },
                )
            }
            arr.toString()
        }
        var searchHandler: suspend (String, Int) -> String = { _, _ ->
            JSONObject().put("ok", true).put("results", JSONArray()).toString()
        }

        override suspend fun searchJson(
            query: String,
            limit: Int,
        ): String {
            searchCalls.incrementAndGet()
            return searchHandler(query, limit)
        }

        override suspend fun radioItemsJson(
            videoId: String,
            limit: Int,
        ): String {
            radioCalls.incrementAndGet()
            radioGate?.await()
            return radioHandler(videoId, limit)
        }

        override suspend fun homeJson(limit: Int): String = "{}"

        override suspend fun albumJson(albumId: String): String = "{}"

        override suspend fun artistJson(artistId: String): String = "{}"

        override suspend fun artistAlbumsJson(
            artistId: String,
            limit: Int,
            browseId: String?,
            params: String?,
            section: String,
        ): String = "{}"

        override suspend fun playlistJson(
            playlistId: String,
            limit: Int,
            offset: Int,
        ): String = "{}"

        override suspend fun matchTrack(track: MonochromeTrack): MatchedTrack? = null

        override suspend fun matchAlbum(album: MonochromeAlbum): MatchedAlbum? = null
    }

    @Test
    fun `batch fetch caches 25 candidates in Room and second batch serves from cache with zero HTTP calls`() {
        val store = FakeHomeFeedStore()
        val catalog = FakeCatalog()
        val clockMs = AtomicLong(1_000_000L)
        val http = BackendHttp(clock = { clockMs.get() })
        val repo =
            QueueRecommendationRepository(
                store = store,
                catalog = catalog,
                http = http,
                clock = { clockMs.get() },
            )

        val batch1 =
            repo
                .recommendTracksForQueue(
                    QueueRecommendationRequest(
                        seedVideoId = "seed_505",
                        seedTitle = "505",
                        seedArtist = "Arctic Monkeys",
                        contextType = PlaybackContextType.SEARCH_PLAYBACK,
                        contextId = "ctx_1",
                        batchSize = 7,
                    ),
                ).get(5, TimeUnit.SECONDS)

        assertEquals(7, batch1.tracks.size)
        assertFalse(batch1.fromCache)
        assertTrue(batch1.providerCalled)
        assertEquals(1, catalog.radioCalls.get())
        assertEquals(1, store.albumCaches.size)

        // Simulate replenishment when threshold crossed: exclude batch 1 tracks.
        val excludeIds = batch1.tracks.mapNotNullTo(HashSet()) { it.mediaId }
        val batch2 =
            repo
                .recommendTracksForQueue(
                    QueueRecommendationRequest(
                        seedVideoId = "seed_505",
                        seedTitle = "505",
                        seedArtist = "Arctic Monkeys",
                        contextType = PlaybackContextType.SEARCH_PLAYBACK,
                        contextId = "ctx_1",
                        batchSize = 7,
                        excludeVideoIds = excludeIds,
                    ),
                ).get(5, TimeUnit.SECONDS)

        assertEquals(7, batch2.tracks.size)
        assertTrue(batch2.fromCache)
        assertFalse(batch2.providerCalled)
        assertEquals(1, catalog.radioCalls.get())
        assertTrue(batch2.tracks.none { it.mediaId in excludeIds })

        // Simulate app restart with new repository sharing Room HomeFeedStore -> 0 HTTP calls.
        val restartedRepo =
            QueueRecommendationRepository(
                store = store,
                catalog = catalog,
                http = BackendHttp(clock = { clockMs.get() }),
                clock = { clockMs.get() },
            )
        val excludeAll = excludeIds + batch2.tracks.mapNotNull { it.mediaId }
        val batch3 =
            restartedRepo
                .recommendTracksForQueue(
                    QueueRecommendationRequest(
                        seedVideoId = "seed_505",
                        contextType = PlaybackContextType.STANDALONE_SONG,
                        contextId = "ctx_restart",
                        batchSize = 7,
                        excludeVideoIds = excludeAll,
                    ),
                ).get(5, TimeUnit.SECONDS)

        assertEquals(7, batch3.tracks.size)
        assertTrue(batch3.fromCache)
        assertFalse(batch3.providerCalled)
        assertEquals(1, catalog.radioCalls.get())

        repo.close()
        restartedRepo.close()
        http.close()
    }

    @Test
    fun `cache keys isolate users and force refresh after TTL expires`() {
        val store = FakeHomeFeedStore()
        val catalog = FakeCatalog()
        val clockMs = AtomicLong(1_000_000L)
        val http = BackendHttp(clock = { clockMs.get() })
        val repo =
            QueueRecommendationRepository(
                store = store,
                catalog = catalog,
                http = http,
                clock = { clockMs.get() },
                cacheTtlMs = 60_000L,
            )

        val userA =
            repo
                .recommendTracksForQueue(
                    QueueRecommendationRequest(
                        seedVideoId = "seed_a",
                        contextType = PlaybackContextType.STANDALONE_SONG,
                        contextId = "ctx_a",
                        userScope = "alice",
                    ),
                ).get(5, TimeUnit.SECONDS)
        assertEquals(7, userA.tracks.size)
        assertEquals(1, catalog.radioCalls.get())

        val userB =
            repo
                .recommendTracksForQueue(
                    QueueRecommendationRequest(
                        seedVideoId = "seed_a",
                        contextType = PlaybackContextType.STANDALONE_SONG,
                        contextId = "ctx_b",
                        userScope = "bob",
                    ),
                ).get(5, TimeUnit.SECONDS)
        assertEquals(7, userB.tracks.size)
        assertFalse(userB.fromCache)
        assertEquals(2, catalog.radioCalls.get())

        // Advance clock past TTL -> refreshes Alice.
        clockMs.addAndGet(120_000L)
        val userARefreshed =
            repo
                .recommendTracksForQueue(
                    QueueRecommendationRequest(
                        seedVideoId = "seed_a",
                        contextType = PlaybackContextType.STANDALONE_SONG,
                        contextId = "ctx_a2",
                        userScope = "alice",
                    ),
                ).get(5, TimeUnit.SECONDS)
        assertFalse(userARefreshed.fromCache)
        assertEquals(3, catalog.radioCalls.get())

        repo.close()
        http.close()
    }

    @Test
    fun `concurrent requests for same seed coalesce via singleFlight`() =
        runBlocking {
            val store = FakeHomeFeedStore()
            val catalog = FakeCatalog()
            val gate = CompletableDeferred<Unit>()
            catalog.radioGate = gate
            val http = BackendHttp()
            val repo = QueueRecommendationRepository(store = store, catalog = catalog, http = http)

            val req =
                QueueRecommendationRequest(
                    seedVideoId = "seed_sf",
                    contextType = PlaybackContextType.STANDALONE_SONG,
                    contextId = "ctx_sf",
                )
            val d1 = async(Dispatchers.IO) { repo.recommendTracksForQueue(req).get(5, TimeUnit.SECONDS) }
            val d2 = async(Dispatchers.IO) { repo.recommendTracksForQueue(req).get(5, TimeUnit.SECONDS) }

            while (catalog.radioCalls.get() == 0) {
                kotlinx.coroutines.delay(10)
            }
            gate.complete(Unit)
            val r1 = d1.await()
            val r2 = d2.await()
            assertEquals(7, r1.tracks.size)
            assertEquals(7, r2.tracks.size)
            assertEquals(1, catalog.radioCalls.get())

            repo.close()
            http.close()
        }

    @Test
    fun `excludes recently played disliked repeated fast skips and boosts favorite artists`() {
        val store =
            FakeHomeFeedStore().apply {
                recentRows =
                    listOf(
                        TrackPlayRow("seed_q_rec_1", "Song 1", "Artist 2", "", 2, 1000L),
                    )
                topArtistRows =
                    listOf(
                        ArtistPlayRow("Favorite Singer", 25, 900L),
                    )
                likedRows =
                    listOf(
                        LikedSongEntity(
                            "k1",
                            "seed_q_rec_10",
                            "Liked Style",
                            "Favorite Singer",
                            null,
                            null,
                            null,
                            null,
                            800L,
                        ),
                    )
            }
        val signals = InMemoryNegativeSignalStore(fastSkipThreshold = 2)
        // Track 2 explicitly disliked; Track 3 fast-skipped twice; Track 4 fast-skipped once (allowed).
        signals.recordDislikedOrRemoved("seed_q_rec_2", "Song 2", "Artist 3")
        signals.recordFastSkip("seed_q_rec_3", "Song 3", "Artist 4")
        signals.recordFastSkip("seed_q_rec_3", "Song 3", "Artist 4")
        signals.recordFastSkip("seed_q_rec_4", "Song 4", "Artist 5")

        val catalog =
            FakeCatalog().apply {
                radioHandler = { _, _ ->
                    JSONArray()
                        .apply {
                            for (i in 1..10) {
                                val artist = if (i == 9) "Favorite Singer" else "Artist ${(i % 5) + 1}"
                                put(
                                    JSONObject().apply {
                                        put("id", "seed_q_rec_$i")
                                        put("kind", "song")
                                        put("title", "Song $i")
                                        put("artists", JSONArray().put(JSONObject().put("name", artist)))
                                        put("sourceUrl", "https://www.youtube.com/watch?v=seed_q_rec_$i")
                                    },
                                )
                            }
                        }.toString()
                }
            }
        val http = BackendHttp()
        val repo =
            QueueRecommendationRepository(
                store = store,
                catalog = catalog,
                http = http,
                negativeSignalStore = signals,
            )

        val result =
            repo
                .recommendTracksForQueue(
                    QueueRecommendationRequest(
                        seedVideoId = "seed_q",
                        contextType = PlaybackContextType.STANDALONE_SONG,
                        contextId = "ctx_q",
                        batchSize = 6,
                    ),
                ).get(5, TimeUnit.SECONDS)

        val returnedIds = result.tracks.mapNotNull { it.mediaId }
        assertFalse("Recently played must be excluded", "seed_q_rec_1" in returnedIds)
        assertFalse("Disliked track must be excluded", "seed_q_rec_2" in returnedIds)
        assertFalse("Repeatedly fast-skipped track must be excluded", "seed_q_rec_3" in returnedIds)
        assertTrue("Single fast skip should still be eligible", "seed_q_rec_4" in returnedIds)
        assertTrue("Favorite artist track should be ranked inside batch", "seed_q_rec_9" in returnedIds)

        // Clearing negative signal on explicit like restores eligibility.
        signals.clearNegativeSignal("seed_q_rec_2", "Song 2", "Artist 3")
        assertFalse("seed_q_rec_2" in signals.dislikedVideoIds())

        repo.close()
        http.close()
    }

    @Test
    fun `rate limited error opens cooldown and suppresses subsequent network calls`() {
        val store = FakeHomeFeedStore()
        val catalog =
            FakeCatalog().apply {
                radioHandler = { _, _ ->
                    throw BackendHttpException(BackendHttpException.Kind.RATE_LIMITED, "429", statusCode = 429)
                }
            }
        val clockMs = AtomicLong(10_000_000L)
        val http = BackendHttp(clock = { clockMs.get() })
        val repo =
            QueueRecommendationRepository(store = store, catalog = catalog, http = http, clock = { clockMs.get() })

        val req =
            QueueRecommendationRequest(
                seedVideoId = "seed_rl",
                contextType = PlaybackContextType.SEARCH_PLAYBACK,
                contextId = "ctx_rl",
            )
        val first = repo.recommendTracksForQueue(req).get(5, TimeUnit.SECONDS)
        assertTrue(first.tracks.isEmpty())
        assertTrue(first.cooldownActive)
        assertEquals(1, catalog.radioCalls.get())

        val second = repo.recommendTracksForQueue(req).get(5, TimeUnit.SECONDS)
        assertTrue(second.tracks.isEmpty())
        assertTrue(second.cooldownActive)
        assertFalse(second.providerCalled)
        assertEquals(1, catalog.radioCalls.get())

        repo.close()
        http.close()
    }

    @Test
    fun `protected contexts and empty radio search fallback behave safely`() {
        val store = FakeHomeFeedStore()
        val catalog =
            FakeCatalog().apply {
                radioHandler = { _, _ -> "[]" }
                searchHandler = { _, _ ->
                    val arr = JSONArray()
                    for (i in 1..7) {
                        arr.put(
                            JSONObject().apply {
                                put("providerId", "fb_$i")
                                put("title", "Artist Fallback $i")
                                put("artists", JSONArray().put("Fallback Artist"))
                                put("playability", "PLAYABLE")
                                put("sourceUrl", "https://www.youtube.com/watch?v=fb_$i")
                            },
                        )
                    }
                    JSONObject().put("ok", true).put("results", arr).toString()
                }
            }
        val http = BackendHttp()
        val repo = QueueRecommendationRepository(store = store, catalog = catalog, http = http)

        val protectedRes =
            repo
                .recommendTracksForQueue(
                    QueueRecommendationRequest(
                        seedVideoId = "seed_alb",
                        contextType = PlaybackContextType.ALBUM,
                        contextId = "ctx_alb",
                    ),
                ).get(5, TimeUnit.SECONDS)
        assertTrue(protectedRes.tracks.isEmpty())
        assertFalse(protectedRes.providerCalled)
        assertEquals(0, catalog.radioCalls.get())

        val fallbackRes =
            repo
                .recommendTracksForQueue(
                    QueueRecommendationRequest(
                        seedVideoId = "seed_empty",
                        seedArtist = "Fallback Artist",
                        contextType = PlaybackContextType.STANDALONE_SONG,
                        contextId = "ctx_fb",
                    ),
                ).get(5, TimeUnit.SECONDS)
        assertEquals(7, fallbackRes.tracks.size)
        assertEquals(1, catalog.radioCalls.get())
        assertEquals(1, catalog.searchCalls.get())

        repo.close()
        http.close()
    }
}
