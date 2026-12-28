package com.greenbugx.ansimuz.home

import com.greenbugx.ansimuz.core.network.BackendHttpException
import com.greenbugx.ansimuz.core.network.BackendHttpMetrics
import com.greenbugx.ansimuz.history.AlbumCacheEntity
import com.greenbugx.ansimuz.history.AlbumMappingEntity
import com.greenbugx.ansimuz.history.FeedSnapshotEntity
import com.greenbugx.ansimuz.history.HomeFeedStore
import com.greenbugx.ansimuz.history.MonochromeAlbumEntity
import com.greenbugx.ansimuz.history.SeedRow
import com.greenbugx.ansimuz.history.TrackMappingEntity
import com.greenbugx.ansimuz.history.TrackPlayRow
import com.greenbugx.ansimuz.music.catalog.CatalogUnavailableException
import com.greenbugx.ansimuz.music.catalog.MatchedAlbum
import com.greenbugx.ansimuz.music.catalog.MatchedTrack
import com.greenbugx.ansimuz.music.catalog.YouTubeMusicCatalogDataSource
import com.greenbugx.ansimuz.music.identity.CatalogCandidate
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import com.greenbugx.ansimuz.music.monochrome.MonochromeCatalogSearchResult
import com.greenbugx.ansimuz.music.monochrome.MonochromeDiscovery
import com.greenbugx.ansimuz.music.monochrome.MonochromeDiscoveryDataSource
import com.greenbugx.ansimuz.music.monochrome.MonochromeRelease
import com.greenbugx.ansimuz.music.monochrome.MonochromeTrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class HomeFeedRepositoryTest {
    private class FakeStore : HomeFeedStore {
        @Volatile
        var snapshotEntity: FeedSnapshotEntity? = null

        @Volatile
        var snapshotWrites = 0

        private val lock = Any()
        private val seeds = mutableListOf<SeedRow>()
        private val recent = mutableListOf<TrackPlayRow>()
        val mappings = LinkedHashMap<String, TrackMappingEntity>()
        val monoAlbums = LinkedHashMap<String, MonochromeAlbumEntity>()
        val albumMappings = LinkedHashMap<String, AlbumMappingEntity>()
        val albumCaches = LinkedHashMap<String, AlbumCacheEntity>()

        fun setSeeds(rows: List<SeedRow>) =
            synchronized(lock) {
                seeds.clear()
                seeds.addAll(rows)
            }

        fun setRecent(rows: List<TrackPlayRow>) =
            synchronized(lock) {
                recent.clear()
                recent.addAll(rows)
            }

        override suspend fun snapshot(): FeedSnapshotEntity? = snapshotEntity

        override suspend fun upsertSnapshot(snapshot: FeedSnapshotEntity) {
            snapshotEntity = snapshot
            snapshotWrites++
        }

        override suspend fun seedCandidates(limit: Int): List<SeedRow> =
            synchronized(lock) {
                if (seeds.isNotEmpty()) return@synchronized seeds.take(limit)
                val byVideoId = mappings.values.associateBy { it.videoId }
                recent
                    .mapNotNull { row ->
                        val mapping = byVideoId[row.videoId] ?: return@mapNotNull null
                        SeedRow(
                            monochromeId = mapping.monochromeId,
                            videoId = row.videoId,
                            title = row.title,
                            lastPlayedAtEpochMs = row.lastPlayedAtEpochMs,
                            playCount = row.playCount,
                        )
                    }.distinctBy { it.monochromeId }
                    .take(limit)
            }

        override suspend fun recentlyPlayed(limit: Int): List<TrackPlayRow> =
            synchronized(lock) {
                recent.take(limit)
            }

        override suspend fun mappingForMonochromeId(monochromeId: String): TrackMappingEntity? =
            synchronized(lock) { mappings[monochromeId] }

        override suspend fun upsertMapping(mapping: TrackMappingEntity) =
            synchronized(lock) {
                mappings[mapping.monochromeId] = mapping
            }

        override suspend fun monochromeAlbum(monochromeId: String): MonochromeAlbumEntity? =
            synchronized(lock) { monoAlbums[monochromeId] }

        override suspend fun upsertMonochromeAlbum(album: MonochromeAlbumEntity) =
            synchronized(lock) {
                monoAlbums[album.monochromeId] = album
            }

        override suspend fun albumMappingForMonochromeId(monochromeId: String): AlbumMappingEntity? =
            synchronized(lock) { albumMappings[monochromeId] }

        override suspend fun upsertAlbumMapping(mapping: AlbumMappingEntity) =
            synchronized(lock) {
                albumMappings[mapping.monochromeId] = mapping
            }

        override suspend fun albumCache(albumId: String): AlbumCacheEntity? =
            synchronized(lock) { albumCaches[albumId] }

        override suspend fun upsertAlbumCache(cache: AlbumCacheEntity) =
            synchronized(lock) {
                albumCaches[cache.albumId] = cache
            }

        fun upsertMappingDirect(mapping: TrackMappingEntity) =
            synchronized(lock) {
                mappings[mapping.monochromeId] = mapping
            }

        fun upsertMonochromeAlbumDirect(album: MonochromeAlbumEntity) =
            synchronized(lock) {
                monoAlbums[album.monochromeId] = album
            }

        fun putAlbumCacheDirect(cache: AlbumCacheEntity) =
            synchronized(lock) {
                albumCaches[cache.albumId] = cache
            }
    }

    private class FakeMonochrome : MonochromeDiscoveryDataSource {
        @Volatile
        var radioCalls = 0

        @Volatile
        var albumsCalls = 0

        @Volatile
        var catalogCalls = 0

        @Volatile
        var releaseCalls = 0
        var gate: CompletableDeferred<Unit>? = null
        val entered = AtomicInteger(0)

        var radioHandler: suspend (List<String>, Int) -> List<MonochromeTrack> = { _, _ -> emptyList() }
        var albumsHandler: suspend (List<String>, Int) -> List<MonochromeAlbum> = { _, _ -> emptyList() }
        var catalogHandler: suspend (String, Int) -> List<MonochromeAlbum> = { _, _ -> emptyList() }
        var catalogSeedHandler: suspend (String, Int) -> List<String> = { _, _ -> emptyList() }
        var catalogTrackHandler: suspend (String, Int) -> List<MonochromeTrack> = { _, _ -> emptyList() }
        var releaseHandler: suspend (String) -> MonochromeRelease? = { null }

        override suspend fun radio(
            seedIds: List<String>,
            limit: Int,
        ): List<MonochromeTrack> {
            radioCalls++
            entered.incrementAndGet()
            gate?.await()
            return radioHandler(seedIds, limit)
        }

        override suspend fun albums(
            seedIds: List<String>,
            limit: Int,
        ): List<MonochromeAlbum> {
            albumsCalls++
            entered.incrementAndGet()
            gate?.await()
            return albumsHandler(seedIds, limit)
        }

        override suspend fun catalogSearch(
            query: String,
            limit: Int,
        ): List<MonochromeAlbum> {
            catalogCalls++
            entered.incrementAndGet()
            gate?.await()
            return catalogHandler(query, limit)
        }

        override suspend fun catalogSearchResult(
            query: String,
            limit: Int,
        ): MonochromeCatalogSearchResult {
            catalogCalls++
            entered.incrementAndGet()
            gate?.await()
            return MonochromeCatalogSearchResult(
                albums = catalogHandler(query, limit),
                trackSeeds = catalogSeedHandler(query, limit),
                tracks = catalogTrackHandler(query, limit),
            )
        }

        override suspend fun release(releaseId: String): MonochromeRelease? {
            releaseCalls++
            entered.incrementAndGet()
            gate?.await()
            return releaseHandler(releaseId)
        }
    }

    private class FakeCatalog : YouTubeMusicCatalogDataSource {
        @Volatile
        var matchTrackCalls = 0

        @Volatile
        var matchAlbumCalls = 0

        @Volatile
        var searchAlbumsCalls = 0

        @Volatile
        var albumJsonCalls = 0

        @Volatile
        var radioItemsCalls = 0

        @Volatile
        var homeJsonCalls = 0

        @Volatile
        var searchCalls = 0

        @Volatile
        var lastSearchQuery: String? = null

        @Volatile
        var lastRadioVideoId: String? = null

        @Volatile
        var albumStarted = 0

        var trackHandler: suspend (MonochromeTrack) -> MatchedTrack? = { null }
        var albumHandler: suspend (MonochromeAlbum) -> MatchedAlbum? = { null }
        var searchAlbumsHandler: suspend (String, Int) -> List<MatchedAlbum> = { _, _ -> emptyList() }
        var albumJsonHandler: suspend (String) -> String = { """{"ok":true}""" }
        var radioItemsHandler: suspend (String, Int) -> String = { _, _ -> "[]" }
        var homeJsonHandler: suspend (Int) -> String = {
            """{"ok":true,"cacheStatus":"MISS","sections":[]}"""
        }
        var searchHandler: suspend (String, Int) -> String = { _, _ ->
            """{"ok":true,"results":[]}"""
        }
        var albumGate: CompletableDeferred<Unit>? = null

        override suspend fun searchJson(
            query: String,
            limit: Int,
        ): String {
            searchCalls++
            lastSearchQuery = query
            return searchHandler(query, limit)
        }

        override suspend fun radioItemsJson(
            videoId: String,
            limit: Int,
        ): String {
            radioItemsCalls++
            lastRadioVideoId = videoId
            return radioItemsHandler(videoId, limit)
        }

        override suspend fun homeJson(limit: Int): String {
            homeJsonCalls++
            return homeJsonHandler(limit)
        }

        override suspend fun albumJson(albumId: String): String {
            albumJsonCalls++
            albumStarted++
            albumGate?.await()
            return albumJsonHandler(albumId)
        }

        override suspend fun artistJson(artistId: String): String = error("unused")

        override suspend fun artistAlbumsJson(
            artistId: String,
            limit: Int,
            browseId: String?,
            params: String?,
            section: String,
        ): String = error("unused")

        override suspend fun playlistJson(
            playlistId: String,
            limit: Int,
            offset: Int,
        ): String = error("unused")

        override suspend fun matchTrack(track: MonochromeTrack): MatchedTrack? {
            synchronized(this) { matchTrackCalls++ }
            return trackHandler(track)
        }

        override suspend fun matchAlbum(album: MonochromeAlbum): MatchedAlbum? {
            synchronized(this) { matchAlbumCalls++ }
            return albumHandler(album)
        }

        override suspend fun searchAlbums(
            query: String,
            limit: Int,
        ): List<MatchedAlbum> {
            synchronized(this) { searchAlbumsCalls++ }
            return searchAlbumsHandler(query, limit)
        }
    }

    private fun repo(
        store: FakeStore,
        monochrome: FakeMonochrome = FakeMonochrome(),
        catalog: FakeCatalog = FakeCatalog(),
        metrics: BackendHttpMetrics = BackendHttpMetrics(),
        clock: () -> Long = { 100_000L },
    ): HomeFeedRepository =
        HomeFeedRepository(
            store = store,
            monochrome = monochrome,
            catalog = catalog,
            metrics = metrics,
            clock = clock,
            random = Random(7),
        )

    private fun seed(
        monochromeId: String = "x:seed1",
        videoId: String = "seedVid0001",
        title: String = "Seed Song",
    ) = SeedRow(
        monochromeId = monochromeId,
        videoId = videoId,
        title = title,
        lastPlayedAtEpochMs = 90_000L,
        playCount = 3,
    )

    private fun track(
        index: Int,
        monochromeId: String = "x:track-$index",
    ) = MonochromeTrack(
        monochromeId = monochromeId,
        title = "Track $index",
        artistNames = listOf("Artist $index"),
        albumTitle = "Album $index",
        durationMs = 180_000L,
        isrc = "USABC000000$index",
        artworkUrl = "https://cdn.example/t$index.jpg",
        releaseDate = "2024-01-01",
        explicit = false,
        playable = true,
    )

    private fun album(index: Int) =
        MonochromeAlbum(
            monochromeId = "x:album-$index",
            title = "Album $index",
            artistNames = listOf("Artist $index"),
            artworkUrl = "https://cdn.example/a$index.jpg",
            trackCount = 10 + index,
            releaseDate = "2024-01-01",
            releaseType = "Album",
        )

    private fun queueRadioItemsJson(): String =
        org.json
            .JSONArray()
            .apply {
                for (i in 0 until 4) {
                    put(
                        JSONObject().apply {
                            put("id", "queueVid00$i")
                            put("title", "Queue $i")
                            put("subtitle", "Queue Artist $i")
                            put(
                                "artists",
                                org.json.JSONArray().put(JSONObject().put("name", "Queue Artist $i")),
                            )
                            put("artworkUrl", "https://cdn.example/q$i.jpg")
                            put("durationMs", 120_000L)
                        },
                    )
                }
            }.toString()

    private fun stalePayload(version: Int = 5): String =
        JSONObject()
            .apply {
                put("version", version)
                put(
                    "home",
                    """{"ok":true,"cacheStatus":"MISS","sections":[""" +
                        """{"title":"Stale","layout":"song_list","items":[]}]}""",
                )
                put("explore", """{"ok":true,"cacheStatus":"MISS","sections":[]}""")
                put(
                    "personal",
                    """{"ok":true,"cacheStatus":"MISS","sections":[""" +
                        """{"title":"Stale","layout":"song_list","items":[]}]}""",
                )
            }.toString()

    private fun artistSearchEnvelope(): String =
        JSONObject()
            .apply {
                put("ok", true)
                put("provider", "ytmusic")
                put(
                    "results",
                    org.json.JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("providerId", "artistVid01")
                                put("provider", "ytmusic")
                                put("title", "Artist Song One")
                                put("artists", org.json.JSONArray().put("Fallback Artist"))
                                put("album", "Artist Album")
                                put("durationMs", 200_000L)
                                put("artworkUrl", "https://cdn.example/a1.jpg")
                                put("sourceUrl", "https://www.youtube.com/watch?v=artistVid01")
                                put("playability", "PLAYABLE")
                            },
                        )
                        put(
                            JSONObject().apply {
                                put("providerId", "artistVid02")
                                put("provider", "ytmusic")
                                put("title", "Artist Song Two")
                                put("artists", org.json.JSONArray().put("Fallback Artist"))
                                put("durationMs", 210_000L)
                                put("artworkUrl", "https://cdn.example/a2.jpg")
                                put("sourceUrl", "https://www.youtube.com/watch?v=artistVid02")
                                put("playability", "PLAYABLE")
                            },
                        )
                        put(
                            JSONObject().apply {
                                put("providerId", "otherVid001")
                                put("provider", "ytmusic")
                                put("title", "Other Artist Song")
                                put("artists", org.json.JSONArray().put("Someone Else"))
                                put("durationMs", 190_000L)
                                put("playability", "PLAYABLE")
                            },
                        )
                    },
                )
            }.toString()

    private fun youtubeHomeEnvelope(): String =
        JSONObject()
            .apply {
                put("ok", true)
                put("cacheStatus", "MISS")
                put(
                    "sections",
                    org.json.JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("title", "Quick picks")
                                put("layout", "song_list")
                                put(
                                    "items",
                                    org.json.JSONArray().apply {
                                        put(
                                            JSONObject().apply {
                                                put("id", "ytSong00001")
                                                put("kind", "song")
                                                put("title", "Quick Song")
                                                put("subtitle", "YT Artist")
                                                put(
                                                    "artists",
                                                    org.json.JSONArray().put(JSONObject().put("name", "YT Artist")),
                                                )
                                                put("artworkUrl", "https://cdn.example/quick.jpg")
                                                put("sourceUrl", "https://www.youtube.com/watch?v=ytSong00001")
                                                put("durationMs", 180_000L)
                                            },
                                        )
                                        put(
                                            JSONObject().apply {
                                                put("id", "x:not-a-video")
                                                put("kind", "song")
                                                put("title", "Invalid Id")
                                            },
                                        )
                                    },
                                )
                            },
                        )
                        put(
                            JSONObject().apply {
                                put("title", "New albums")
                                put("layout", "album_row")
                                put(
                                    "items",
                                    org.json.JSONArray().put(
                                        JSONObject().apply {
                                            put("id", "MPREb_album1")
                                            put("kind", "album")
                                            put("title", "YT Album")
                                            put("subtitle", "YT Artist")
                                            put(
                                                "artists",
                                                org.json.JSONArray().put(JSONObject().put("name", "YT Artist")),
                                            )
                                            put("artworkUrl", "https://cdn.example/album.jpg")
                                            put("sourceUrl", "https://music.youtube.com/browse/MPREb_album1")
                                        },
                                    ),
                                )
                            },
                        )
                        put(
                            JSONObject().apply {
                                put("title", "Featured playlists")
                                put("layout", "playlist_row")
                                put(
                                    "items",
                                    org.json.JSONArray().put(
                                        JSONObject().apply {
                                            put("id", "VLPLtest")
                                            put("kind", "playlist")
                                            put("title", "YT Playlist")
                                            put("subtitle", "Curator")
                                            put(
                                                "artists",
                                                org.json.JSONArray().put(JSONObject().put("name", "Curator")),
                                            )
                                            put("artworkUrl", "https://cdn.example/pl.jpg")
                                            put("sourceUrl", "https://music.youtube.com/playlist?list=PLtest")
                                        },
                                    ),
                                )
                            },
                        )
                    },
                )
            }.toString()

    private fun expiredSnapshot(payload: String = stalePayload()) =
        FeedSnapshotEntity(
            seedFingerprint = "old",
            fetchedAtEpochMs = 1_000L,
            expiresAtEpochMs = 2_000L,
            payloadJson = payload,
        )

    private fun sectionTitles(envelope: String): List<String> {
        val root = JSONObject(envelope)
        assertTrue(root.getBoolean("ok"))
        val sections = root.getJSONArray("sections")
        return (0 until sections.length()).map { sections.getJSONObject(it).getString("title") }
    }

    private fun cacheStatus(envelope: String): String = JSONObject(envelope).optString("cacheStatus")

    private fun section(
        envelope: String,
        title: String,
    ): JSONObject {
        val root = JSONObject(envelope)
        val sections = root.getJSONArray("sections")
        for (i in 0 until sections.length()) {
            val section = sections.getJSONObject(i)
            if (section.getString("title") == title) return section
        }
        fail("Missing section $title in $envelope")
        error("unreachable")
    }

    @Test
    fun freshCachedSnapshotReturnsImmediatelyWithZeroNetworkCalls() =
        runBlocking {
            val store = FakeStore()
            val monochrome = FakeMonochrome()
            val catalog = FakeCatalog()
            val payload = stalePayload()
            store.snapshotEntity =
                FeedSnapshotEntity(
                    seedFingerprint = "cold:",
                    fetchedAtEpochMs = 50_000L,
                    expiresAtEpochMs = 500_000L,
                    payloadJson = payload,
                )
            val repository = repo(store, monochrome, catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertTrue(feed.fromCache)
            assertNotNull(feed.homeJson)
            assertEquals("FRESH", cacheStatus(feed.homeJson!!))
            assertEquals("FRESH", cacheStatus(feed.exploreJson!!))
            assertEquals("FRESH", cacheStatus(feed.personalSectionsJson!!))
            assertEquals(0, monochrome.radioCalls)
            assertEquals(0, monochrome.albumsCalls)
            assertEquals(0, monochrome.catalogCalls)
            assertEquals(0, catalog.matchTrackCalls)
            assertEquals(0, catalog.albumJsonCalls)
            assertEquals(0, catalog.radioItemsCalls)
            assertEquals(0, catalog.homeJsonCalls)
            assertEquals(0, catalog.searchCalls)
            assertEquals(1L, repository.metrics().cacheHits.get())
        }

    @Test
    fun expiredFeedFetchesBoundedRadioAndAlbumsAndPersistsOnlyVerifiedMappings() =
        runBlocking {
            val store = FakeStore()
            store.setSeeds(listOf(seed()))
            store.snapshotEntity = expiredSnapshot()
            store.upsertMappingDirect(
                TrackMappingEntity("x:track-0", "existingVid1", "Track 0", "Artist 0", null, 0.95, 10L),
            )
            val monochrome = FakeMonochrome()
            monochrome.radioHandler = { seeds, _ ->
                assertEquals(listOf("x:seed1"), seeds)
                (0..7).map { track(it) }
            }
            monochrome.albumsHandler = { seeds, _ ->
                assertEquals(listOf("x:seed1"), seeds)
                (0..3).map { album(it) }
            }
            val catalog = FakeCatalog()
            catalog.trackHandler = { track ->
                val suffix = track.monochromeId.removePrefix("x:track-")
                MatchedTrack(
                    monochrome = track,
                    candidate =
                        CatalogCandidate(
                            videoId = "matchVid00$suffix",
                            title = track.title,
                            artistNames = track.artistNames,
                            albumTitle = track.albumTitle,
                            durationMs = track.durationMs,
                        ),
                    score = 0.95,
                )
            }
            val now = 100_000L
            val repository = repo(store, monochrome, catalog, clock = { now })
            val feed = repository.load().get(5, TimeUnit.SECONDS)

            assertFalse(feed.fromCache)
            assertEquals(1, monochrome.radioCalls)
            assertEquals(1, monochrome.albumsCalls)
            assertEquals(
                "Catalog match/search budget must be bounded per generation",
                HomeFeedRepository.MAX_RADIO_SEARCHES,
                catalog.matchTrackCalls,
            )
            assertEquals(0, catalog.matchAlbumCalls)
            assertEquals(0, catalog.albumJsonCalls)
            assertEquals(0, catalog.radioItemsCalls)
            assertEquals(1, catalog.homeJsonCalls)

            assertEquals("MISS", cacheStatus(feed.homeJson!!))
            val homeTitles = sectionTitles(feed.homeJson)
            assertEquals(listOf("Because you played Seed Song", "Recommended albums"), homeTitles)
            val radioSection = section(feed.homeJson, "Because you played Seed Song")
            assertEquals("song_list", radioSection.getString("layout"))
            assertEquals(1 + HomeFeedRepository.MAX_RADIO_SEARCHES, radioSection.getJSONArray("items").length())
            val albumSection = section(feed.homeJson, "Recommended albums")
            assertEquals("album_row", albumSection.getString("layout"))
            assertEquals(4, albumSection.getJSONArray("items").length())
            assertEquals(listOf("Recommended albums"), sectionTitles(feed.exploreJson!!))
            assertEquals(homeTitles, sectionTitles(feed.personalSectionsJson!!))

            // Pre-existing verified mapping + only the accepted catalog matches.
            assertEquals(1 + HomeFeedRepository.MAX_RADIO_SEARCHES, store.mappings.size)
            assertNull(store.mappings["x:track-7"])
            assertEquals(4, store.monoAlbums.size)
            // Albums were persisted as display metadata only; no album pages fetched.
            assertTrue(store.albumCaches.isEmpty())

            val saved = store.snapshotEntity!!
            assertEquals("m:x:seed1|s:", saved.seedFingerprint)
            assertEquals(now, saved.fetchedAtEpochMs)
            assertEquals(now + HomeFeedRepository.FEED_TTL_MS, saved.expiresAtEpochMs)
            assertEquals(1, store.snapshotWrites)

            // Immediately re-reading the persisted generation is a zero-network hit.
            val again = repository.load().get(5, TimeUnit.SECONDS)
            assertTrue(again.fromCache)
            assertEquals(homeTitles, sectionTitles(again.homeJson!!))
            assertEquals("FRESH", cacheStatus(again.homeJson))
            assertEquals(1, monochrome.radioCalls)
            assertEquals(1, monochrome.albumsCalls)
            assertEquals(HomeFeedRepository.MAX_RADIO_SEARCHES, catalog.matchTrackCalls)
        }

    @Test
    fun concurrentLoadsForSameSeedShareOneBoundedGeneration() =
        runBlocking {
            val store = FakeStore()
            store.setSeeds(listOf(seed()))
            val gate = CompletableDeferred<Unit>()
            val monochrome =
                FakeMonochrome().apply {
                    this.gate = gate
                    radioHandler = { _, _ -> (0..3).map { track(it) } }
                    albumsHandler = { _, _ -> (0..3).map { album(it) } }
                }
            val catalog =
                FakeCatalog().apply {
                    trackHandler = { track ->
                        MatchedTrack(
                            track,
                            CatalogCandidate(
                                videoId = "matchVid${track.monochromeId.takeLast(1).padStart(8, '0')}",
                                title = track.title,
                                artistNames = track.artistNames,
                                albumTitle = track.albumTitle,
                                durationMs = track.durationMs,
                            ),
                            0.9,
                        )
                    }
                }
            val metrics = BackendHttpMetrics()
            val repository = repo(store, monochrome, catalog, metrics)
            val first = repository.load()
            withTimeout(5_000L) {
                while (monochrome.entered.get() < 2) delay(10L)
            }
            val second = repository.load()
            withTimeout(5_000L) {
                while (metrics.singleFlightJoined.get() < 1L) delay(10L)
            }
            gate.complete(Unit)
            val feedA = first.get(5, TimeUnit.SECONDS)
            val feedB = second.get(5, TimeUnit.SECONDS)
            assertEquals(feedA.homeJson, feedB.homeJson)
            assertEquals(1, monochrome.radioCalls)
            assertEquals(1, monochrome.albumsCalls)
            assertEquals(1, store.snapshotWrites)
            assertTrue(metrics.singleFlightJoined.get() >= 1L)
        }

    @Test
    fun rateLimitTimeoutAndOfflineRetainStaleSnapshotAndRespectCooldown() =
        runBlocking {
            val errorKinds =
                listOf(
                    BackendHttpException.Kind.RATE_LIMITED,
                    BackendHttpException.Kind.TIMEOUT,
                    BackendHttpException.Kind.NETWORK,
                    BackendHttpException.Kind.SERVER_ERROR,
                )
            for (kind in errorKinds) {
                val store = FakeStore()
                store.setSeeds(listOf(seed()))
                store.snapshotEntity = expiredSnapshot()
                val monochrome =
                    FakeMonochrome().apply {
                        radioHandler = { _, _ -> throw BackendHttpException(kind, "simulated") }
                        albumsHandler = { _, _ -> throw BackendHttpException(kind, "simulated") }
                    }
                val repository = repo(store, monochrome)
                val staleTitles = sectionTitles(JSONObject(store.snapshotEntity!!.payloadJson).getString("home"))

                val feed = repository.load().get(5, TimeUnit.SECONDS)
                assertTrue("$kind should serve stale cache", feed.fromCache)
                assertEquals(staleTitles, sectionTitles(feed.homeJson!!))
                assertEquals("STALE", cacheStatus(feed.homeJson))
                assertEquals("$kind should keep the previous snapshot", 0, store.snapshotWrites)
                assertEquals(1, monochrome.radioCalls)
                assertEquals(1, monochrome.albumsCalls)
                assertEquals(1L, repository.metrics().cooldownCount.get())
                assertEquals(1L, repository.metrics().staleCacheHits.get())

                // Immediately reopening Home while in cooldown makes no new request.
                val again = repository.load().get(5, TimeUnit.SECONDS)
                assertTrue(again.fromCache)
                assertEquals(staleTitles, sectionTitles(again.homeJson!!))
                assertEquals("COOLDOWN_STALE", cacheStatus(again.homeJson))
                assertEquals(2L, repository.metrics().staleCacheHits.get())
                assertEquals("$kind cooldown must suppress discovery", 1, monochrome.radioCalls)
                assertEquals(1, monochrome.albumsCalls)
            }
        }

    @Test
    fun explicitForcedRetryBypassesFailureCooldownAndPublishesFeed() =
        runBlocking {
            val store = FakeStore()
            var now = 10_000L
            var online = false
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = {
                        if (!online) {
                            throw BackendHttpException(BackendHttpException.Kind.NETWORK, "offline")
                        }
                        youtubeHomeEnvelope()
                    }
                }
            val repository = repo(store, FakeMonochrome(), catalog, clock = { now })
            val failed = repository.load().get(5, TimeUnit.SECONDS)
            assertNull(failed.homeJson)
            assertEquals(1, catalog.homeJsonCalls)
            assertEquals(1L, repository.metrics().cooldownCount.get())

            // Ordinary reload during cooldown stays throttled.
            val throttled = repository.load().get(5, TimeUnit.SECONDS)
            assertNull(throttled.homeJson)
            assertEquals(1, catalog.homeJsonCalls)

            // The Retry control forces one attempt within the cooldown window.
            online = true
            val retried = repository.load(forceRefresh = true).get(5, TimeUnit.SECONDS)
            assertNotNull(retried.homeJson)
            assertEquals(2, catalog.homeJsonCalls)
            assertEquals(
                listOf("Quick picks", "New albums", "Featured playlists"),
                sectionTitles(retried.homeJson!!),
            )
            assertEquals(1, store.snapshotWrites)
        }

    @Test
    fun partialDiscoveryFailureStillPublishesTheSuccessfulSection() =
        runBlocking {
            val store = FakeStore()
            store.setSeeds(listOf(seed()))
            store.snapshotEntity = expiredSnapshot()
            val monochrome =
                FakeMonochrome().apply {
                    radioHandler =
                        { _, _ -> throw BackendHttpException(BackendHttpException.Kind.SERVER_ERROR, "down") }
                    albumsHandler = { _, _ -> (0..3).map { album(it) } }
                }
            val repository = repo(store, monochrome)
            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertFalse(feed.fromCache)
            assertEquals(listOf("Recommended albums"), sectionTitles(feed.homeJson!!))
            assertEquals(1, store.snapshotWrites)
            assertEquals(4, store.monoAlbums.size)
        }

    @Test
    fun emptySuccessfulRefreshKeepsStaleSnapshotAndOpensCooldown() =
        runBlocking {
            val store = FakeStore()
            store.setSeeds(listOf(seed()))
            store.snapshotEntity = expiredSnapshot()
            val monochrome = FakeMonochrome() // both endpoints return empty lists
            val repository = repo(store, monochrome)
            val staleTitles = sectionTitles(JSONObject(store.snapshotEntity!!.payloadJson).getString("home"))

            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertTrue(feed.fromCache)
            assertEquals(staleTitles, sectionTitles(feed.homeJson!!))
            assertEquals("STALE", cacheStatus(feed.homeJson))
            assertEquals("Empty refresh must not overwrite a usable snapshot", 0, store.snapshotWrites)
            assertEquals(1, monochrome.radioCalls)
            assertEquals(1, monochrome.albumsCalls)
            assertEquals(1L, repository.metrics().cooldownCount.get())

            val again = repository.load().get(5, TimeUnit.SECONDS)
            assertTrue(again.fromCache)
            assertEquals(staleTitles, sectionTitles(again.homeJson!!))
            assertEquals("COOLDOWN_STALE", cacheStatus(again.homeJson))
            assertEquals(1, monochrome.radioCalls)
            assertEquals(1, monochrome.albumsCalls)
        }

    @Test
    fun smallDiscoverySectionsArePublishedInsteadOfDropped() =
        runBlocking {
            val store = FakeStore()
            store.setSeeds(listOf(seed()))
            store.upsertMappingDirect(
                TrackMappingEntity("x:track-0", "existingVid1", "Track 0", "Artist 0", null, 0.95, 10L),
            )
            val monochrome =
                FakeMonochrome().apply {
                    radioHandler = { _, _ -> listOf(track(0)) }
                    albumsHandler = { _, _ -> listOf(album(0)) }
                }
            val repository = repo(store, monochrome)
            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertEquals(
                listOf("Because you played Seed Song", "Recommended albums"),
                sectionTitles(feed.homeJson!!),
            )
            assertEquals(1, section(feed.homeJson, "Because you played Seed Song").getJSONArray("items").length())
            assertEquals(1, section(feed.homeJson, "Recommended albums").getJSONArray("items").length())
            assertEquals(1, store.snapshotWrites)
        }

    @Test
    fun coldStartUsesNewestValidVideoIdForWatchQueueAndYouTubeHomeShelves() =
        runBlocking {
            val store = FakeStore()
            store.setRecent(
                listOf(
                    TrackPlayRow("not a video id!", "Invalid", "Artist", "", 1, 300L),
                    TrackPlayRow("dQw4w9WgXcQ", "Fallback Song", "Artist", "https://cdn.example/f.jpg", 1, 200L),
                    TrackPlayRow("olderVid001", "Older Song", "Artist", "", 1, 100L),
                ),
            )
            val catalog = FakeCatalog()
            catalog.homeJsonHandler = { youtubeHomeEnvelope() }
            catalog.radioItemsHandler = { _, _ ->
                org.json
                    .JSONArray()
                    .apply {
                        for (i in 0 until 4) {
                            put(
                                JSONObject().apply {
                                    put("id", "queueVid00$i")
                                    put("title", "Queue $i")
                                    put("subtitle", "Artist $i")
                                    put("artists", org.json.JSONArray().put(JSONObject().put("name", "Artist $i")))
                                    put("artworkUrl", "https://cdn.example/q$i.jpg")
                                    put("durationMs", 120_000L)
                                },
                            )
                        }
                    }.toString()
            }
            val repository = repo(store, FakeMonochrome(), catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertEquals(1, catalog.radioItemsCalls)
            assertEquals("dQw4w9WgXcQ", catalog.lastRadioVideoId)
            assertEquals(1, catalog.homeJsonCalls)
            assertEquals(
                listOf("Because you played Fallback Song", "Quick picks", "New albums", "Featured playlists"),
                sectionTitles(feed.homeJson!!),
            )
            assertEquals(listOf("Because you played Fallback Song"), sectionTitles(feed.personalSectionsJson!!))
            assertEquals(listOf("New albums", "Featured playlists"), sectionTitles(feed.exploreJson!!))
            val radio = section(feed.homeJson, "Because you played Fallback Song")
            assertEquals(4, radio.getJSONArray("items").length())
            assertEquals(1, section(feed.homeJson, "Quick picks").getJSONArray("items").length())
            assertEquals(1, store.snapshotWrites)
        }

    @Test
    fun recentHistoryBuildsOnlySongAndArtistBecauseRowsAndReusesFreshCacheUntilHistoryChanges() =
        runBlocking {
            val store = FakeStore()
            store.setRecent(
                listOf(
                    TrackPlayRow(
                        "dQw4w9WgXcQ",
                        "Fallback Song",
                        "Fallback Artist",
                        "https://cdn.example/f.jpg",
                        2,
                        200L,
                    ),
                ),
            )
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = { youtubeHomeEnvelope() }
                    radioItemsHandler = { videoId, _ ->
                        assertEquals("dQw4w9WgXcQ", videoId)
                        queueRadioItemsJson()
                    }
                    searchHandler = { query, limit ->
                        assertEquals("Fallback Artist", query)
                        assertEquals(12, limit)
                        artistSearchEnvelope()
                    }
                }
            val repository = repo(store, FakeMonochrome(), catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertEquals(1, catalog.homeJsonCalls)
            assertEquals(1, catalog.radioItemsCalls)
            assertEquals(1, catalog.searchCalls)
            assertEquals(
                listOf(
                    "Because you played Fallback Song",
                    "Because you played Fallback Artist",
                    "Quick picks",
                    "New albums",
                    "Featured playlists",
                ),
                sectionTitles(feed.homeJson!!),
            )
            assertEquals(
                listOf("Because you played Fallback Song", "Because you played Fallback Artist"),
                sectionTitles(feed.personalSectionsJson!!),
            )
            // Artist row prefers matching artist results and drops the unrelated one.
            val artistSection = section(feed.homeJson, "Because you played Fallback Artist")
            assertEquals(2, artistSection.getJSONArray("items").length())
            assertEquals(1, store.snapshotWrites)
            val saved = store.snapshotEntity!!
            assertEquals("cold:dQw4w9WgXcQ|fallback artist", saved.seedFingerprint)

            // Restarting with the same history reuses the persisted generation with zero network.
            val restarted =
                repo(store, FakeMonochrome(), catalog, clock = { 300_000L })
                    .load()
                    .get(5, TimeUnit.SECONDS)
            assertTrue(restarted.fromCache)
            assertEquals("FRESH", cacheStatus(restarted.homeJson!!))
            assertEquals(1, catalog.homeJsonCalls)
            assertEquals(1, catalog.radioItemsCalls)
            assertEquals(1, catalog.searchCalls)
            assertEquals(1, store.snapshotWrites)
            assertEquals(
                listOf("Because you played Fallback Song", "Because you played Fallback Artist"),
                sectionTitles(restarted.personalSectionsJson!!),
            )

            // A newer play changes the history fingerprint and rebuilds the two rows once.
            store.setRecent(
                listOf(
                    TrackPlayRow("newSongVid1", "New Song", "New Artist", "", 1, 300L),
                    TrackPlayRow("dQw4w9WgXcQ", "Fallback Song", "Fallback Artist", "", 2, 200L),
                ),
            )
            catalog.radioItemsHandler = { videoId, _ ->
                assertEquals("newSongVid1", videoId)
                org.json
                    .JSONArray()
                    .put(
                        JSONObject().apply {
                            put("id", "newRelVid01")
                            put("title", "Related New")
                            put("subtitle", "New Artist")
                            put("artists", org.json.JSONArray().put(JSONObject().put("name", "New Artist")))
                        },
                    ).toString()
            }
            catalog.searchHandler = { query, _ ->
                assertEquals("New Artist", query)
                org.json
                    .JSONObject()
                    .apply {
                        put("ok", true)
                        put(
                            "results",
                            org.json.JSONArray().put(
                                JSONObject().apply {
                                    put("providerId", "newArtistV1")
                                    put("title", "New Artist Song")
                                    put("artists", org.json.JSONArray().put("New Artist"))
                                },
                            ),
                        )
                    }.toString()
            }
            val refreshed =
                repo(store, FakeMonochrome(), catalog, clock = { 310_000L })
                    .load()
                    .get(5, TimeUnit.SECONDS)
            assertFalse(refreshed.fromCache)
            assertEquals(2, catalog.homeJsonCalls)
            assertEquals(2, catalog.radioItemsCalls)
            assertEquals(2, catalog.searchCalls)
            assertEquals(
                listOf("Because you played New Song", "Because you played New Artist"),
                sectionTitles(refreshed.personalSectionsJson!!),
            )
            assertEquals(2, store.snapshotWrites)
        }

    @Test
    fun noHistoryLoadsYouTubeMusicHomeWithOneBoundedRequestAndPersistsIt() =
        runBlocking {
            val store = FakeStore()
            val monochrome = FakeMonochrome()
            val catalog = FakeCatalog()
            catalog.homeJsonHandler = { limit ->
                assertEquals(20, limit)
                youtubeHomeEnvelope()
            }
            val repository = repo(store, monochrome, catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertFalse(feed.fromCache)
            assertNotNull(feed.homeJson)
            assertNotNull(feed.exploreJson)
            assertNotNull(feed.personalSectionsJson)
            assertEquals(0, monochrome.radioCalls)
            assertEquals(0, monochrome.albumsCalls)
            assertEquals(1, catalog.homeJsonCalls)
            assertEquals(0, catalog.radioItemsCalls)
            assertEquals(0, catalog.matchTrackCalls)
            assertEquals(
                listOf("Quick picks", "New albums", "Featured playlists"),
                sectionTitles(feed.homeJson!!),
            )
            assertEquals(listOf("New albums", "Featured playlists"), sectionTitles(feed.exploreJson!!))
            assertTrue(sectionTitles(feed.personalSectionsJson!!).isEmpty())
            assertEquals(1, store.snapshotWrites)
            assertTrue(store.snapshotEntity!!.payloadJson.contains("\"version\":5"))

            // A fresh persisted generation renders with zero network requests.
            val cached = repository.load().get(5, TimeUnit.SECONDS)
            assertTrue(cached.fromCache)
            assertEquals("FRESH", cacheStatus(cached.homeJson!!))
            assertEquals(1, catalog.homeJsonCalls)
            assertEquals(1, store.snapshotWrites)

            // Once Monochrome-mapped history exists, the next eligible load seeds discovery.
            store.snapshotEntity = expiredSnapshot()
            store.setSeeds(listOf(seed()))
            monochrome.radioHandler = { _, _ -> listOf(track(1)) }
            store.upsertMappingDirect(
                TrackMappingEntity(
                    monochromeId = "x:track-1",
                    videoId = "vid00000001",
                    title = "Track 1",
                    artist = "Artist 1",
                    isrc = "USABC0000001",
                    score = 1.0,
                    matchedAtEpochMs = 1L,
                ),
            )
            val seeded = repository.load().get(5, TimeUnit.SECONDS)
            assertEquals(1, monochrome.radioCalls)
            assertEquals(1, monochrome.albumsCalls)
            assertEquals(2, catalog.homeJsonCalls)
            assertEquals(2, store.snapshotWrites)
            assertEquals(
                listOf("Because you played Seed Song", "Quick picks", "New albums", "Featured playlists"),
                sectionTitles(seeded.homeJson!!),
            )
        }

    @Test
    fun seededFeedCombinesMonochromePersonalRowsWithYouTubeHomeShelves() =
        runBlocking {
            val store = FakeStore()
            store.setSeeds(listOf(seed()))
            store.snapshotEntity = expiredSnapshot()
            store.upsertMappingDirect(
                TrackMappingEntity("x:track-0", "existingVid1", "Track 0", "Artist 0", null, 0.95, 10L),
            )
            val monochrome =
                FakeMonochrome().apply {
                    radioHandler = { _, _ -> listOf(track(0)) }
                    albumsHandler = { _, _ -> listOf(album(0)) }
                }
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = { youtubeHomeEnvelope() }
                }
            val repository = repo(store, monochrome, catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertEquals(1, catalog.homeJsonCalls)
            assertEquals(
                listOf(
                    "Because you played Seed Song",
                    "Quick picks",
                    "New albums",
                    "Recommended albums",
                    "Featured playlists",
                ),
                sectionTitles(feed.homeJson!!),
            )
            assertEquals(
                listOf("Because you played Seed Song", "Recommended albums"),
                sectionTitles(feed.personalSectionsJson!!),
            )
            assertEquals(
                listOf("New albums", "Recommended albums", "Featured playlists"),
                sectionTitles(feed.exploreJson!!),
            )
        }

    @Test
    fun recommendedAlbumsOrderingMovesOnlyThatSectionBeforeTheLastSection() {
        assertEquals(
            listOf("A", "B", "Recommended albums", "C"),
            orderRecommendedAlbumsBeforeLast(
                listOf("A", "Recommended albums", "B", "C"),
            ) { it },
        )
        val alreadyOrdered = listOf("A", "B", "Recommended albums", "C")
        assertEquals(
            alreadyOrdered,
            orderRecommendedAlbumsBeforeLast(alreadyOrdered) { it },
        )
        assertEquals(
            listOf("Recommended albums"),
            orderRecommendedAlbumsBeforeLast(listOf("Recommended albums")) { it },
        )
        assertEquals(
            listOf("A", "B"),
            orderRecommendedAlbumsBeforeLast(listOf("A", "B")) { it },
        )
    }

    @Test
    fun moodFeedSearchBuildsSongsAndAlbumsCachesAndOpensAlbumsLazily() =
        runBlocking {
            val store = FakeStore()
            val now = 100_000L
            val monochrome =
                FakeMonochrome().apply {
                    catalogHandler = { query, limit ->
                        assertEquals("sad songs", query)
                        assertEquals(25, limit)
                        listOf(album(1), album(2))
                    }
                    catalogTrackHandler = { _, _ -> listOf(track(0), track(1), track(2)) }
                }
            val catalog =
                FakeCatalog().apply {
                    trackHandler = { t ->
                        val videoId = "ytvid" + t.monochromeId.removePrefix("x:track-").padStart(4, '0')
                        MatchedTrack(
                            t,
                            CatalogCandidate(
                                videoId = videoId,
                                title = t.title,
                                artistNames = t.artistNames,
                                albumTitle = t.albumTitle,
                                durationMs = t.durationMs,
                            ),
                            0.95,
                        )
                    }
                    albumHandler = { album ->
                        MatchedAlbum(
                            "MPREb_${album.monochromeId.removePrefix("x:")}",
                            album.title,
                            album.artistNames,
                            1.0,
                        )
                    }
                    albumJsonHandler = { id ->
                        """{"ok":true,"album":{"albumId":"$id","title":"Album 1","tracks":[]}}"""
                    }
                }
            val repository = repo(store, monochrome, catalog, clock = { now })

            // Invalid/blank mood queries never hit the network.
            val empty = repository.searchMoodFeedJson("   ", 25)
            assertEquals(0, monochrome.catalogCalls)
            assertTrue(sectionTitles(empty).isEmpty())

            val json = repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(1, monochrome.catalogCalls)
            assertEquals(3, catalog.matchTrackCalls)
            assertEquals(2, catalog.matchAlbumCalls)
            assertEquals(0, catalog.searchAlbumsCalls)
            // Rendering the tab never resolves album pages, generic Home shelves,
            // watch queues, generic searches, or streams.
            assertEquals(0, catalog.albumJsonCalls)
            assertEquals(0, catalog.homeJsonCalls)
            assertEquals(0, catalog.radioItemsCalls)
            assertEquals(0, catalog.searchCalls)

            val songSection = section(json, HomeFeedRepository.MOOD_SONGS_SECTION_TITLE)
            assertEquals("song_list", songSection.getString("layout"))
            val songs = songSection.getJSONArray("items")
            assertEquals(3, songs.length())
            val firstSong = songs.getJSONObject(0)
            assertEquals("song", firstSong.getString("kind"))
            assertEquals("ytvid0000", firstSong.getString("id"))
            assertEquals("Track 0", firstSong.getString("title"))
            assertEquals("Artist 0", firstSong.getString("subtitle"))
            assertTrue(firstSong.getString("sourceUrl").startsWith("https://www.youtube.com/watch?v=ytvid"))
            assertEquals("https://cdn.example/t0.jpg", firstSong.getString("artworkUrl"))

            val albumSection = section(json, HomeFeedRepository.MOOD_ALBUMS_SECTION_TITLE)
            assertEquals("album_row", albumSection.getString("layout"))
            val albums = albumSection.getJSONArray("items")
            assertEquals(2, albums.length())
            assertEquals("MPREb_album-1", albums.getJSONObject(0).getString("id"))
            assertEquals("album", albums.getJSONObject(0).getString("kind"))
            assertFalse(albums.getJSONObject(0).has("tracks"))
            assertEquals(2, store.monoAlbums.size)
            assertEquals(2, store.albumMappings.size)
            assertEquals(3, store.mappings.size)
            assertEquals(1, store.albumCaches.size)
            assertTrue(
                store.albumCaches.keys
                    .first()
                    .startsWith("mood:"),
            )
            assertTrue(
                store.albumCaches.values
                    .first()
                    .expiresAtEpochMs > now,
            )

            // Revisiting the tab inside the TTL renders with zero network requests.
            assertEquals(json, repository.searchMoodFeedJson("sad songs", 25))
            assertEquals(1, monochrome.catalogCalls)
            assertEquals(3, catalog.matchTrackCalls)
            assertEquals(2, catalog.matchAlbumCalls)

            // A forced refresh bypasses the persisted snapshot with one bounded search,
            // and reuses the Room album mappings without repeating matchAlbum calls.
            repository.searchMoodFeedJson("sad songs", 25, forceRefresh = true)
            assertEquals(2, monochrome.catalogCalls)
            assertEquals(2, catalog.matchAlbumCalls)

            // Opening a mood album opens its YouTube Music catalog page directly.
            val opened = repository.getAlbumJson("MPREb_album-1")
            assertTrue(opened.contains("MPREb_album-1"))
            assertEquals(2, catalog.matchAlbumCalls)
            assertEquals(1, catalog.albumJsonCalls)
            assertEquals("MPREb_album-1", store.albumMappings["x:album-1"]?.albumId)
            assertEquals("MPREb_album-1", store.albumCaches["MPREb_album-1"]?.albumId)
        }

    @Test
    fun moodFeedReusesRoomMappingsAndCapsNewMatchSearches() =
        runBlocking {
            val store = FakeStore()
            store.upsertMappingDirect(
                TrackMappingEntity("x:track-0", "mappedVid001", "Mapped Song", "Artist 0", null, 0.9, 1L),
            )
            val monochrome =
                FakeMonochrome().apply {
                    catalogTrackHandler = { _, _ -> (0 until 30).map { track(it) } }
                }
            val catalog =
                FakeCatalog().apply {
                    trackHandler = { t ->
                        val index = t.monochromeId.removePrefix("x:track-").toIntOrNull() ?: 0
                        MatchedTrack(
                            t,
                            CatalogCandidate(
                                videoId = "ytvid" + index.toString().padStart(4, '0'),
                                title = t.title,
                                artistNames = t.artistNames,
                                albumTitle = t.albumTitle,
                                durationMs = t.durationMs,
                            ),
                            0.9,
                        )
                    }
                }
            val repository = repo(store, monochrome, catalog)

            val json = repository.searchMoodFeedJson("sad songs", 25)
            // The pre-mapped song costs no search; new matches stop exactly at the budget.
            assertEquals(HomeFeedRepository.MAX_MOOD_MATCHES, catalog.matchTrackCalls)
            val songs =
                section(json, HomeFeedRepository.MOOD_SONGS_SECTION_TITLE)
                    .getJSONArray("items")
            // One mapped song + the twelve budgeted matches.
            assertEquals(HomeFeedRepository.MAX_MOOD_MATCHES + 1, songs.length())
            assertEquals("mappedVid001", songs.getJSONObject(0).getString("id"))
            assertEquals("Mapped Song", songs.getJSONObject(0).getString("title"))
        }

    @Test
    fun moodFeedSearchFailureKeepsPreviousPayloadAndNeverCachesEmpty() =
        runBlocking {
            val store = FakeStore()
            val now = 100_000L
            var failCatalog = false
            val monochrome =
                FakeMonochrome().apply {
                    catalogHandler = { _, _ ->
                        if (failCatalog) {
                            throw BackendHttpException(BackendHttpException.Kind.NETWORK, "offline")
                        }
                        emptyList()
                    }
                    catalogTrackHandler = { _, _ -> listOf(track(0), track(1)) }
                }
            val catalog =
                FakeCatalog().apply {
                    trackHandler = { t ->
                        MatchedTrack(
                            t,
                            CatalogCandidate("ytvid00001", t.title, t.artistNames, null, t.durationMs),
                            0.9,
                        )
                    }
                }
            val repository = repo(store, monochrome, catalog, clock = { now })

            val first = repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(1, store.albumCaches.size)

            // A later failed search keeps serving the previous payload instead of
            // blanking the tab, and never overwrites the cache with an empty feed.
            failCatalog = true
            val stale = repository.searchMoodFeedJson("sad songs", 25, forceRefresh = true)
            assertEquals(first, stale)
            assertEquals(1, store.albumCaches.size)
            assertEquals(2, monochrome.catalogCalls)
        }

    @Test
    fun moodFeedDegradedZeroSongMatchIsNeverCachedForADay() =
        runBlocking {
            val store = FakeStore()
            var matchFails = true
            val monochrome =
                FakeMonochrome().apply {
                    catalogHandler = { _, _ -> listOf(album(1)) }
                    catalogTrackHandler = { _, _ -> listOf(track(0), track(1)) }
                }
            val catalog =
                FakeCatalog().apply {
                    albumHandler = { album ->
                        MatchedAlbum(
                            "MPREb_${album.monochromeId.removePrefix("x:")}",
                            album.title,
                            album.artistNames,
                            1.0,
                        )
                    }
                    trackHandler = { t ->
                        if (matchFails) {
                            null
                        } else {
                            MatchedTrack(
                                t,
                                CatalogCandidate("ytvid00001", t.title, t.artistNames, null, t.durationMs),
                                0.9,
                            )
                        }
                    }
                }
            val repository = repo(store, monochrome, catalog)

            val degraded = repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(listOf(HomeFeedRepository.MOOD_ALBUMS_SECTION_TITLE), sectionTitles(degraded))
            assertTrue("Degraded albums-only mood result must not lock Room cache", store.albumCaches.isEmpty())

            matchFails = false
            val recovered = repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(
                listOf(HomeFeedRepository.MOOD_SONGS_SECTION_TITLE, HomeFeedRepository.MOOD_ALBUMS_SECTION_TITLE),
                sectionTitles(recovered),
            )
            assertEquals(1, store.albumCaches.size)
        }

    @Test
    fun moodFeedDropsUnmatchedMonochromeAlbumsAndFillsCategoryAlbumsFromYouTube() =
        runBlocking {
            val store = FakeStore()
            val monochrome =
                FakeMonochrome().apply {
                    catalogHandler = { _, _ -> listOf(album(1), album(2)) }
                    catalogTrackHandler = { _, _ -> listOf(track(0)) }
                }
            val catalog =
                FakeCatalog().apply {
                    trackHandler = { t ->
                        MatchedTrack(
                            t,
                            CatalogCandidate("ytvid00001", t.title, t.artistNames, null, t.durationMs),
                            0.9,
                        )
                    }
                    albumHandler = { album ->
                        if (album.monochromeId == "x:album-1") {
                            MatchedAlbum(
                                "MPREb_album1",
                                album.title,
                                album.artistNames,
                                1.0,
                                "https://yt.example/a1.jpg",
                            )
                        } else {
                            null
                        }
                    }
                    searchAlbumsHandler = { _, _ ->
                        listOf(
                            MatchedAlbum(
                                "MPREb_album1",
                                "Album 1",
                                listOf("Artist 1"),
                                1.0,
                                "https://yt.example/a1.jpg",
                            ),
                            MatchedAlbum(
                                "MPREb_cat_yt1",
                                "Sad Category Album",
                                listOf("YT Artist"),
                                1.0,
                                "https://yt.example/c1.jpg",
                            ),
                        )
                    }
                    albumJsonHandler = { id ->
                        """{"ok":true,"album":{"albumId":"$id","title":"Category Album","tracks":[]}}"""
                    }
                }
            val repository = repo(store, monochrome, catalog)

            val json = repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(1, catalog.searchAlbumsCalls)
            assertEquals(0, catalog.albumJsonCalls)

            val albums = section(json, HomeFeedRepository.MOOD_ALBUMS_SECTION_TITLE).getJSONArray("items")
            assertEquals(2, albums.length())
            val returnedIds = (0 until albums.length()).map { albums.getJSONObject(it).getString("id") }
            assertTrue(returnedIds.none { MonochromeDiscovery.isValidSeed(it) })
            assertEquals(listOf("MPREb_album1", "MPREb_cat_yt1"), returnedIds)

            val opened = repository.getAlbumJson("MPREb_cat_yt1")
            assertTrue(opened.contains("MPREb_cat_yt1"))
            assertEquals(1, catalog.albumJsonCalls)
        }

    @Test
    fun moodFeedDropsUnmatchedMonochromeAlbumsWhenYouTubeFallbackIsEmpty() =
        runBlocking {
            val store = FakeStore()
            val monochrome =
                FakeMonochrome().apply {
                    catalogHandler = { _, _ -> listOf(album(1), album(2)) }
                    catalogTrackHandler = { _, _ -> listOf(track(0)) }
                }
            val catalog =
                FakeCatalog().apply {
                    trackHandler = { t ->
                        MatchedTrack(
                            t,
                            CatalogCandidate("ytvid00001", t.title, t.artistNames, null, t.durationMs),
                            0.9,
                        )
                    }
                    albumHandler = { null }
                    searchAlbumsHandler = { _, _ -> emptyList() }
                }
            val repository = repo(store, monochrome, catalog)

            val json = repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(listOf(HomeFeedRepository.MOOD_SONGS_SECTION_TITLE), sectionTitles(json))
            assertEquals(1, catalog.searchAlbumsCalls)
        }

    @Test
    fun moodFeedRefreshesAutomaticallyOncePerDayAfterTtlExpires() =
        runBlocking {
            val store = FakeStore()
            var currentTime = 1_000_000L
            val monochrome =
                FakeMonochrome().apply {
                    catalogHandler = { _, _ -> listOf(album(1)) }
                    catalogTrackHandler = { _, _ -> listOf(track(0), track(1)) }
                }
            val catalog =
                FakeCatalog().apply {
                    trackHandler = { t ->
                        MatchedTrack(
                            t,
                            CatalogCandidate("ytvid00001", t.title, t.artistNames, null, t.durationMs),
                            0.95,
                        )
                    }
                }
            val repository = repo(store, monochrome, catalog, clock = { currentTime })

            assertEquals(24L * 60L * 60L * 1000L, HomeFeedRepository.MOOD_FEED_TTL_MS)

            repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(1, monochrome.catalogCalls)

            // Within 1 day, revisits make zero network calls.
            currentTime += HomeFeedRepository.MOOD_FEED_TTL_MS - 1_000L
            repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(1, monochrome.catalogCalls)

            // Once 1 day has elapsed, the next visit refreshes once.
            currentTime += 1_000L
            repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(2, monochrome.catalogCalls)
        }

    @Test
    fun moodFeedEmptySearchIsNeverCached() =
        runBlocking {
            val store = FakeStore()
            val monochrome =
                FakeMonochrome().apply {
                    catalogHandler = { _, _ -> emptyList() }
                    catalogTrackHandler = { _, _ -> emptyList() }
                }
            val repository = repo(store, monochrome, FakeCatalog())

            val json = repository.searchMoodFeedJson("sad songs", 25)
            assertTrue(sectionTitles(json).isEmpty())
            assertEquals(1, monochrome.catalogCalls)
            assertTrue(store.albumCaches.isEmpty())

            // No empty generation is persisted, so a retry actually searches again.
            repository.searchMoodFeedJson("sad songs", 25)
            assertEquals(2, monochrome.catalogCalls)
            assertTrue(store.albumCaches.isEmpty())
        }

    @Test
    fun emptyHistorySeedAlbumResponseFallsBackToBoundedCatalogSeedAndKeepsSectionBeforeLast() =
        runBlocking {
            val store = FakeStore()
            store.setSeeds(listOf(seed()))
            val monochrome =
                FakeMonochrome().apply {
                    radioHandler = { _, _ -> emptyList() }
                    albumsHandler = { seeds, _ ->
                        if (seeds == listOf("x:seed1")) {
                            emptyList()
                        } else if (seeds == listOf("x:fallbackseed1")) {
                            listOf(album(1), album(2))
                        } else {
                            emptyList()
                        }
                    }
                    catalogHandler = { query, _ ->
                        assertEquals("top albums", query)
                        emptyList()
                    }
                    catalogSeedHandler = { _, _ -> listOf("x:fallbackseed1") }
                }
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = { youtubeHomeEnvelope() }
                }
            val repository = repo(store, monochrome, catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)

            assertFalse(feed.fromCache)
            assertEquals(1, monochrome.catalogCalls)
            assertEquals(2, monochrome.albumsCalls)
            assertEquals(0, catalog.matchAlbumCalls)
            assertEquals(0, catalog.albumJsonCalls)
            assertEquals(0, catalog.matchTrackCalls)
            assertEquals(
                listOf("Quick picks", "New albums", "Recommended albums", "Featured playlists"),
                sectionTitles(feed.homeJson!!),
            )
            assertEquals(
                2,
                section(feed.homeJson, "Recommended albums").getJSONArray("items").length(),
            )
            assertEquals(2, store.monoAlbums.size)
            assertEquals(1, store.snapshotWrites)
            assertTrue(store.snapshotEntity!!.payloadJson.contains("\"version\":5"))
        }

    @Test
    fun unmappedRecentHistoryMapsValidatedMonochromeSeedAndStillShowsRecommendedAlbums() =
        runBlocking {
            val store = FakeStore()
            store.setRecent(
                listOf(
                    TrackPlayRow(
                        "dQw4w9WgXcQ",
                        "Kabze",
                        "Bintu Pabra, Shiva Choudhary",
                        "https://cdn.example/k.jpg",
                        2,
                        200L,
                    ),
                ),
            )
            val monochrome =
                FakeMonochrome().apply {
                    catalogTrackHandler = { query, _ ->
                        assertEquals("Kabze Bintu Pabra", query)
                        listOf(
                            MonochromeTrack(
                                monochromeId = "x:resolvedseed",
                                title = "Kabze",
                                artistNames = listOf("Bintu Pabra", "Shiva Choudhary"),
                                albumTitle = "Album 1",
                                durationMs = 180_000L,
                                isrc = null,
                                artworkUrl = null,
                                releaseDate = null,
                                explicit = false,
                                playable = true,
                            ),
                        )
                    }
                    radioHandler = { seeds, _ ->
                        assertEquals(listOf("x:resolvedseed"), seeds)
                        emptyList()
                    }
                    albumsHandler = { seeds, _ ->
                        assertEquals(listOf("x:resolvedseed"), seeds)
                        listOf(album(1), album(2))
                    }
                }
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = { youtubeHomeEnvelope() }
                    radioItemsHandler = { videoId, _ ->
                        assertEquals("dQw4w9WgXcQ", videoId)
                        org.json
                            .JSONArray()
                            .apply {
                                for (i in 0 until 3) {
                                    put(
                                        JSONObject().apply {
                                            put("id", "queueVid00$i")
                                            put("title", "Queue $i")
                                            put(
                                                "artists",
                                                org.json.JSONArray().put(JSONObject().put("name", "Artist $i")),
                                            )
                                            put("artworkUrl", "https://cdn.example/q$i.jpg")
                                            put("durationMs", 120_000L)
                                        },
                                    )
                                }
                            }.toString()
                    }
                }
            val repository = repo(store, monochrome, catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)

            assertFalse(feed.fromCache)
            assertEquals(1, monochrome.catalogCalls)
            assertEquals(1, monochrome.radioCalls)
            assertEquals(1, monochrome.albumsCalls)
            assertEquals(1, catalog.radioItemsCalls)
            assertEquals(0, catalog.matchTrackCalls)
            assertEquals(0, catalog.matchAlbumCalls)
            assertEquals(0, catalog.albumJsonCalls)
            assertEquals("dQw4w9WgXcQ", store.mappings["x:resolvedseed"]?.videoId)
            assertEquals(
                listOf(
                    "Because you played Kabze",
                    "Quick picks",
                    "New albums",
                    "Recommended albums",
                    "Featured playlists",
                ),
                sectionTitles(feed.homeJson!!),
            )
            assertEquals(3, section(feed.homeJson, "Because you played Kabze").getJSONArray("items").length())
            assertEquals(
                2,
                section(feed.homeJson, "Recommended albums").getJSONArray("items").length(),
            )
            assertEquals(2, store.monoAlbums.size)
            assertTrue(store.albumCaches.isEmpty())
            val saved = store.snapshotEntity!!
            assertEquals("m:x:resolvedseed|s:dQw4w9WgXcQ", saved.seedFingerprint)
            assertTrue(saved.payloadJson.contains("\"version\":5"))

            // The stored mapping seeds the same fingerprint, so the next load hits
            // the persisted snapshot with zero network requests.
            val again = repository.load().get(5, TimeUnit.SECONDS)
            assertTrue(again.fromCache)
            assertEquals(1, monochrome.catalogCalls)
            assertEquals(1, monochrome.radioCalls)
            assertEquals(1, monochrome.albumsCalls)
            assertEquals(1, catalog.radioItemsCalls)
        }

    @Test
    fun noMappedHistoryUsesBoundedTopAlbumsCatalogSeedForRecommendedAlbums() =
        runBlocking {
            val store = FakeStore()
            val monochrome =
                FakeMonochrome().apply {
                    catalogSeedHandler = { query, _ ->
                        assertEquals("top albums", query)
                        listOf("x:topseed")
                    }
                    albumsHandler = { seeds, _ ->
                        assertEquals(listOf("x:topseed"), seeds)
                        listOf(album(1))
                    }
                }
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = { youtubeHomeEnvelope() }
                }
            val repository = repo(store, monochrome, catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)

            assertFalse(feed.fromCache)
            assertEquals(1, monochrome.catalogCalls)
            assertEquals(1, monochrome.albumsCalls)
            assertEquals(0, monochrome.radioCalls)
            assertEquals(0, catalog.matchAlbumCalls)
            assertEquals(0, catalog.albumJsonCalls)
            assertEquals(0, catalog.matchTrackCalls)
            assertEquals(
                listOf("Quick picks", "New albums", "Recommended albums", "Featured playlists"),
                sectionTitles(feed.homeJson!!),
            )
            assertEquals(1, store.monoAlbums.size)
            assertTrue(store.albumCaches.isEmpty())
            assertEquals("cold:", store.snapshotEntity!!.seedFingerprint)
        }

    @Test
    fun monochromeAlbumFallsBackToLazilyMatchedReleaseTracksWhenCatalogAlbumMissing() =
        runBlocking {
            val store = FakeStore()
            val now = 100_000L
            val monochromeId = "x:album-fallback"
            store.upsertMonochromeAlbumDirect(
                MonochromeAlbumEntity(
                    monochromeId = monochromeId,
                    title = "Album 1",
                    artist = "Artist 1",
                    artworkUrl = "https://cdn.example/a1.jpg",
                    trackCount = 3,
                    releaseDate = "2024-01-01T00:00:00.000Z",
                    releaseType = "ALBUM",
                    discoveredAtEpochMs = 90_000L,
                ),
            )
            store.upsertMappingDirect(
                TrackMappingEntity("x:rel-track-c", "mappedVid01", "Mapped C", "Artist C", null, 0.95, 10L),
            )
            val monochrome =
                FakeMonochrome().apply {
                    releaseHandler = { id ->
                        assertEquals(monochromeId, id)
                        MonochromeRelease(
                            monochromeId = monochromeId,
                            title = "Album 1",
                            artistNames = listOf("Artist 1"),
                            artworkUrl = "https://cdn.example/a1.jpg",
                            trackCount = 3,
                            releaseDate = "2024-01-01T00:00:00.000Z",
                            releaseType = "ALBUM",
                            tracks =
                                listOf(
                                    track(0, "x:rel-track-a"),
                                    track(1, "x:rel-track-b"),
                                    track(2, "x:rel-track-c"),
                                ),
                        )
                    }
                }
            val catalog =
                FakeCatalog().apply {
                    albumHandler = { null }
                    trackHandler = { candidate ->
                        if (candidate.monochromeId == "x:rel-track-a") {
                            MatchedTrack(
                                monochrome = candidate,
                                candidate =
                                    CatalogCandidate(
                                        videoId = "relVideo001",
                                        title = "Matched A",
                                        artistNames = listOf("Artist A"),
                                        albumTitle = "Album 1",
                                        durationMs = 180_000L,
                                    ),
                                score = 0.95,
                            )
                        } else {
                            null
                        }
                    }
                }
            val repository = repo(store, monochrome, catalog, clock = { now })

            val opened = repository.getAlbumJson(monochromeId)
            assertEquals(1, catalog.matchAlbumCalls)
            assertEquals(0, catalog.albumJsonCalls)
            assertEquals(1, monochrome.releaseCalls)
            assertEquals(2, catalog.matchTrackCalls)
            assertNull(store.albumMappings[monochromeId])

            val root = JSONObject(opened)
            assertTrue(root.getBoolean("ok"))
            val album = root.getJSONObject("album")
            assertEquals(monochromeId, album.getString("albumId"))
            assertEquals("Album 1", album.getString("title"))
            assertEquals(2, album.getInt("trackCount"))
            val tracks = album.getJSONArray("tracks")
            assertEquals(2, tracks.length())
            val first = tracks.getJSONObject(0)
            assertEquals("relVideo001", first.getString("providerId"))
            assertEquals("Matched A", first.getString("title"))
            assertEquals("PLAYABLE", first.getString("playability"))
            assertEquals("https://www.youtube.com/watch?v=relVideo001", first.getString("sourceUrl"))
            assertEquals("Album 1", first.getString("album"))
            assertEquals("Artist 0", first.getJSONArray("artists").getJSONObject(0).getString("name"))
            val second = tracks.getJSONObject(1)
            assertEquals("mappedVid01", second.getString("providerId"))
            assertEquals("PLAYABLE", second.getString("playability"))
            assertEquals("https://www.youtube.com/watch?v=mappedVid01", second.getString("sourceUrl"))
            assertEquals("relVideo001", store.mappings["x:rel-track-a"]?.videoId)

            val fallbackCache = store.albumCaches["monoalbum:album-fallback"]
            assertNotNull(fallbackCache)
            assertEquals(now, fallbackCache!!.fetchedAtEpochMs)
            assertEquals(now + HomeFeedRepository.ALBUM_CACHE_TTL_MS, fallbackCache.expiresAtEpochMs)

            // The fallback page is cached and coalesced; reopening does no work.
            val again = repository.getAlbumJson(monochromeId)
            assertEquals(opened, again)
            assertEquals(1, catalog.matchAlbumCalls)
            assertEquals(1, monochrome.releaseCalls)
            assertEquals(2, catalog.matchTrackCalls)
        }

    @Test
    fun noHistoryWithFailingYouTubeHomeDoesNotPersistErrorFeed() =
        runBlocking {
            val store = FakeStore()
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = { throw BackendHttpException(BackendHttpException.Kind.NETWORK, "offline") }
                }
            val repository = repo(store, FakeMonochrome(), catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertEquals(1, catalog.homeJsonCalls)
            assertNull(feed.homeJson)
            assertEquals(0, store.snapshotWrites)
        }

    @Test
    fun legacyCachedSnapshotIsRegeneratedButStillUsableAsStaleFallback() =
        runBlocking {
            val store = FakeStore()
            store.snapshotEntity =
                FeedSnapshotEntity(
                    seedFingerprint = "cold:",
                    fetchedAtEpochMs = 50_000L,
                    expiresAtEpochMs = 500_000L,
                    payloadJson = stalePayload(version = 1),
                )
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = { youtubeHomeEnvelope() }
                }
            val repository = repo(store, FakeMonochrome(), catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertEquals(1, catalog.homeJsonCalls)
            assertFalse(feed.fromCache)
            assertEquals(
                listOf("Quick picks", "New albums", "Featured playlists"),
                sectionTitles(feed.homeJson!!),
            )
            assertEquals(1, store.snapshotWrites)

            // If the regeneration fails, an older legacy snapshot can still be shown.
            val offlineStore = FakeStore()
            offlineStore.snapshotEntity =
                FeedSnapshotEntity(
                    seedFingerprint = "cold:",
                    fetchedAtEpochMs = 50_000L,
                    expiresAtEpochMs = 500_000L,
                    payloadJson = stalePayload(version = 1),
                )
            val offlineCatalog =
                FakeCatalog().apply {
                    homeJsonHandler = { throw BackendHttpException(BackendHttpException.Kind.NETWORK, "offline") }
                }
            val offline = repo(offlineStore, FakeMonochrome(), offlineCatalog).load().get(5, TimeUnit.SECONDS)
            assertTrue(offline.fromCache)
            assertEquals(listOf("Stale"), sectionTitles(offline.homeJson!!))
            assertEquals("STALE", cacheStatus(offline.homeJson))
        }

    @Test
    fun monochromeAlbumResolvesLazilyOnceAndCachesTrackPage() =
        runBlocking {
            val store = FakeStore()
            val now = 100_000L
            store.upsertMonochromeAlbumDirect(
                MonochromeAlbumEntity(
                    monochromeId = "x:album-1",
                    title = "Swimming",
                    artist = "Mac Miller",
                    artworkUrl = "https://cdn.example/a.jpg",
                    trackCount = 13,
                    releaseDate = "2018-08-03",
                    releaseType = "Album",
                    discoveredAtEpochMs = 90_000L,
                ),
            )
            val catalog = FakeCatalog()
            catalog.albumHandler = { album ->
                assertEquals("Swimming", album.title)
                MatchedAlbum("MPREb_swimming", "Swimming", listOf("Mac Miller"), 0.94)
            }
            catalog.albumJsonHandler = { id ->
                assertEquals("MPREb_swimming", id)
                """{"ok":true,"album":{"albumId":"MPREb_swimming","title":"Swimming","tracks":[]}}"""
            }
            val repository = repo(store, catalog = catalog, clock = { now })
            val first = repository.getAlbumJson("x:album-1")
            val second = repository.getAlbumJson("x:album-1")

            assertEquals(first, second)
            assertEquals(1, catalog.matchAlbumCalls)
            assertEquals(1, catalog.albumJsonCalls)
            assertEquals("MPREb_swimming", store.albumMappings["x:album-1"]?.albumId)
            assertEquals("MPREb_swimming", store.albumCaches["MPREb_swimming"]?.albumId)
            assertEquals(now, store.albumCaches["MPREb_swimming"]?.fetchedAtEpochMs)
            assertEquals(
                now + HomeFeedRepository.ALBUM_CACHE_TTL_MS,
                store.albumCaches["MPREb_swimming"]?.expiresAtEpochMs,
            )

            // Expired album cache returns the stale page if the refresh fails.
            val clockNow = now + HomeFeedRepository.ALBUM_CACHE_TTL_MS + 1L
            val failingCatalog =
                FakeCatalog().apply {
                    albumJsonHandler = { throw BackendHttpException(BackendHttpException.Kind.NETWORK, "offline") }
                }
            val failingRepository = repo(store, catalog = failingCatalog, clock = { clockNow })
            val stale = failingRepository.getAlbumJson("MPREb_swimming")
            assertEquals(first, stale)
            assertEquals(1, failingCatalog.albumJsonCalls)
        }

    @Test
    fun concurrentAlbumOpensCoalesceAndInvalidIdsNeverHitNetwork() =
        runBlocking {
            val store = FakeStore()
            val gate = CompletableDeferred<Unit>()
            val catalog =
                FakeCatalog().apply {
                    albumGate = gate
                    albumJsonHandler = { id -> """{"ok":true,"album":{"albumId":"$id"}}""" }
                }
            val repository = repo(store, catalog = catalog)
            val first = async(Dispatchers.Default) { repository.getAlbumJson("MPREb_concurrent") }
            withTimeout(5_000L) {
                while (catalog.albumStarted < 1) delay(10L)
            }
            val second = async(Dispatchers.Default) { repository.getAlbumJson("MPREb_concurrent") }
            withTimeout(5_000L) {
                while (repository.metrics().singleFlightJoined.get() < 1L) delay(10L)
            }
            gate.complete(Unit)
            assertEquals(first.await(), second.await())
            assertEquals(1, catalog.albumJsonCalls)

            for (bad in listOf("", "bad/id", "bad?id", "bad#id", "bad id")) {
                try {
                    repository.getAlbumJson(bad)
                    fail("Expected invalid album id rejection for '$bad'")
                } catch (_: CatalogUnavailableException) {
                }
            }
            assertEquals(1, catalog.albumJsonCalls)
            try {
                repository.getAlbumJson("x:album-unknown")
                fail("Expected unknown Monochrome album rejection")
            } catch (_: CatalogUnavailableException) {
            }
        }
}
