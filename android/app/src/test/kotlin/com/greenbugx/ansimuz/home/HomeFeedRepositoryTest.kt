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
        var artistJsonCalls = 0

        @Volatile
        var artistAlbumsCalls = 0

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
        var artistJsonHandler: suspend (String) -> String = {
            """{"ok":true,"artist":{"artistId":"UC1","name":"Artist",""" +
                """"topTracks":[],"eps":[],"albums":[],"singles":[]}}"""
        }
        var artistAlbumsHandler: suspend (String, Int, String?, String?, String) -> String = { _, _, _, _, s ->
            """{"ok":true,"artistId":"UC1","section":"$s","items":[],"itemCount":0}"""
        }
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

        override suspend fun artistJson(artistId: String): String {
            artistJsonCalls++
            return artistJsonHandler(artistId)
        }

        override suspend fun artistAlbumsJson(
            artistId: String,
            limit: Int,
            browseId: String?,
            params: String?,
            section: String,
        ): String {
            artistAlbumsCalls++
            return artistAlbumsHandler(artistId, limit, browseId, params, section)
        }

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
        useMonochromeDiscovery: Boolean = true,
    ): HomeFeedRepository =
        HomeFeedRepository(
            store = store,
            monochrome = monochrome,
            catalog = catalog,
            metrics = metrics,
            clock = clock,
            random = Random(7),
            useMonochromeDiscovery = useMonochromeDiscovery,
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

    private fun matchedAlbumFor(album: MonochromeAlbum): MatchedAlbum =
        MatchedAlbum(
            albumId = "MPREb_${album.monochromeId.removePrefix("x:")}",
            title = album.title,
            artistNames = album.artistNames,
            score = 1.0,
            artworkUrl = album.artworkUrl,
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

    private fun playableAlbumJson(
        albumId: String,
        title: String,
        explicitType: String? = null,
        trackDurationsMs: List<Long>,
    ): String {
        val tracks =
            org.json.JSONArray().apply {
                trackDurationsMs.forEachIndexed { idx, dur ->
                    put(
                        JSONObject().apply {
                            put("providerId", "vid_${albumId}_$idx")
                            put("title", "Song $idx")
                            put("durationMs", dur)
                            put("playability", "PLAYABLE")
                        },
                    )
                }
            }
        return JSONObject()
            .apply {
                put("ok", true)
                put(
                    "album",
                    JSONObject().apply {
                        put("albumId", albumId)
                        put("title", title)
                        explicitType?.let { put("type", it) }
                        put("trackCount", trackDurationsMs.size)
                        put("durationMs", trackDurationsMs.sum())
                        put("artworkUrl", "https://cdn.example/$albumId.jpg")
                        put("tracks", tracks)
                    },
                )
            }.toString()
    }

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

    private fun stalePayload(version: Int = 9): String =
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
            catalog.albumHandler = ::matchedAlbumFor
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
            assertEquals(4, catalog.matchAlbumCalls)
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
            assertEquals("MPREb_album-0", albumSection.getJSONArray("items").getJSONObject(0).getString("id"))
            assertEquals(listOf("Recommended albums"), sectionTitles(feed.exploreJson!!))
            assertEquals(homeTitles, sectionTitles(feed.personalSectionsJson!!))

            // Pre-existing verified mapping + only the accepted catalog matches.
            assertEquals(1 + HomeFeedRepository.MAX_RADIO_SEARCHES, store.mappings.size)
            assertNull(store.mappings["x:track-7"])
            assertEquals(4, store.monoAlbums.size)
            assertEquals(4, store.albumMappings.size)
            // Clear 10+ track albums did not fetch full album pages during Home build.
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
            val catalog =
                FakeCatalog().apply {
                    albumHandler = ::matchedAlbumFor
                }
            val repository = repo(store, monochrome, catalog)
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
            val catalog =
                FakeCatalog().apply {
                    albumHandler = ::matchedAlbumFor
                }
            val repository = repo(store, monochrome, catalog)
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
            assertTrue(store.snapshotEntity!!.payloadJson.contains("\"version\":9"))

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
                    albumHandler = ::matchedAlbumFor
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
        assertEquals(
            listOf("A", "B", "Recommended EP's", "Recommended albums", "C"),
            orderRecommendedAlbumsBeforeLast(
                listOf("A", "Recommended albums", "B", "C", "Recommended EP's"),
            ) { it },
        )
        assertEquals(
            listOf("A", "B", "Recommended EPs", "Recommended albums", "C"),
            orderRecommendedAlbumsBeforeLast(
                listOf("A", "Recommended albums", "B", "C", "Recommended EPs"),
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
            assertEquals(2, catalog.searchAlbumsCalls)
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
            assertEquals(2, catalog.searchAlbumsCalls)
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
                    albumHandler = ::matchedAlbumFor
                }
            val repository = repo(store, monochrome, catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)

            assertFalse(feed.fromCache)
            assertEquals(1, monochrome.catalogCalls)
            assertEquals(2, monochrome.albumsCalls)
            assertEquals(2, catalog.matchAlbumCalls)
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
            assertTrue(store.snapshotEntity!!.payloadJson.contains("\"version\":9"))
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
                    albumHandler = ::matchedAlbumFor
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
            assertEquals(2, catalog.matchAlbumCalls)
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
            assertTrue(saved.payloadJson.contains("\"version\":9"))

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
                    albumHandler = ::matchedAlbumFor
                }
            val repository = repo(store, monochrome, catalog)
            val feed = repository.load().get(5, TimeUnit.SECONDS)

            assertFalse(feed.fromCache)
            assertEquals(1, monochrome.catalogCalls)
            assertEquals(1, monochrome.albumsCalls)
            assertEquals(0, monochrome.radioCalls)
            assertEquals(1, catalog.matchAlbumCalls)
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

    @Test
    fun homeFeedSeparatesEpsAboveAlbumsDropsSinglesAndSkipsUnmatchedReleases() =
        runBlocking {
            val store = FakeStore()
            store.setSeeds(listOf(seed()))
            val now = 100_000L
            val monochrome =
                FakeMonochrome().apply {
                    radioHandler = { _, _ -> emptyList() }
                    albumsHandler = { _, _ ->
                        listOf(
                            MonochromeAlbum(
                                "x:single1",
                                "One Track Single",
                                listOf("A"),
                                null,
                                1,
                                null,
                                "SINGLE",
                            ),
                            MonochromeAlbum(
                                "x:single3",
                                "Silver Lining",
                                listOf("A"),
                                null,
                                3,
                                null,
                                "SINGLE",
                            ),
                            MonochromeAlbum("x:ep5", "Midway EP", listOf("B"), null, 5, null, "Album"),
                            MonochromeAlbum("x:ep7", "Seven Short", listOf("C"), null, 7, null, "Album"),
                            MonochromeAlbum("x:alb7long", "Seven Long", listOf("D"), null, 7, null, "Album"),
                            MonochromeAlbum("x:alb11", "Full LP", listOf("E"), null, 11, null, "Album"),
                            MonochromeAlbum(
                                "x:unmatched",
                                "Missing On YT",
                                listOf("F"),
                                null,
                                12,
                                null,
                                "Album",
                            ),
                        )
                    }
                }
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = { youtubeHomeEnvelope() }
                    albumHandler = { album ->
                        when (album.monochromeId) {
                            "x:unmatched" -> null
                            else -> matchedAlbumFor(album)
                        }
                    }
                    albumJsonHandler = { id ->
                        when (id) {
                            "MPREb_ep5" -> playableAlbumJson(id, "Midway EP", "Album", List(5) { 3L * 60_000L })
                            "MPREb_ep7" -> playableAlbumJson(id, "Seven Short", "Album", List(7) { 4L * 60_000L })
                            "MPREb_alb7long" -> playableAlbumJson(id, "Seven Long", "Album", List(7) { 5L * 60_000L })
                            else -> playableAlbumJson(id, "Full LP", "Album", List(11) { 3L * 60_000L })
                        }
                    }
                }
            val repository = repo(store, monochrome, catalog, clock = { now })
            val feed = repository.load().get(5, TimeUnit.SECONDS)

            val titles = sectionTitles(feed.homeJson!!)
            val epIdx = titles.indexOf(RECOMMENDED_EPS_TITLE)
            val albIdx = titles.indexOf(RECOMMENDED_ALBUMS_TITLE)
            assertTrue("Recommended EP's must appear above Recommended albums: $titles", epIdx in 0 until albIdx)
            assertEquals(
                listOf(
                    "Quick picks",
                    "New albums",
                    RECOMMENDED_EPS_TITLE,
                    RECOMMENDED_ALBUMS_TITLE,
                    "Featured playlists",
                ),
                titles,
            )

            val epIds =
                section(feed.homeJson, RECOMMENDED_EPS_TITLE)
                    .getJSONArray("items")
                    .let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getString("id") } }
            val albumIds =
                section(feed.homeJson, RECOMMENDED_ALBUMS_TITLE)
                    .getJSONArray("items")
                    .let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getString("id") } }
            assertEquals(listOf("MPREb_ep5", "MPREb_ep7"), epIds)
            assertEquals(listOf("MPREb_alb7long", "MPREb_alb11"), albumIds)
            // Singles dropped before matching (5 non-singles matched); LP skipped albumJson.
            assertEquals(5, catalog.matchAlbumCalls)
            assertEquals(3, catalog.albumJsonCalls)

            // Refreshing after TTL expires reuses Room album_cache and negative miss cache with 0 extra fetches.
            val refreshClock = now + HomeFeedRepository.FEED_TTL_MS + 1L
            val refreshRepo = repo(store, monochrome, catalog, clock = { refreshClock })
            refreshRepo.load().get(5, TimeUnit.SECONDS)
            assertEquals(5, catalog.matchAlbumCalls)
            assertEquals(3, catalog.albumJsonCalls)
        }

    @Test
    fun moodFeedSeparatesEpsAboveAlbumsAndDropsSinglesWhenYtReturnsMixedReleases() =
        runBlocking {
            val store = FakeStore()
            val monochrome =
                FakeMonochrome().apply {
                    catalogHandler = { _, _ ->
                        listOf(
                            MonochromeAlbum("x:mono_single", "Solo Cut", listOf("A"), null, 1, null, "SINGLE"),
                            MonochromeAlbum("x:mono_single2", "Solo Two", listOf("A"), null, 2, null, "Album"),
                            MonochromeAlbum("x:mono_ep", "Late Night EP", listOf("B"), null, 4, null, "EP"),
                            MonochromeAlbum("x:mono_album", "Twelve Tracks", listOf("C"), null, 12, null, "Album"),
                        )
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
                    albumHandler = ::matchedAlbumFor
                    searchAlbumsHandler = { _, _ ->
                        listOf(
                            MatchedAlbum("MPREb_yt_single", "YT Single", listOf("D"), 1.0, releaseType = "SINGLE"),
                            MatchedAlbum("MPREb_yt_ep", "YT Sad EP", listOf("E"), 1.0, releaseType = "EP"),
                            MatchedAlbum("MPREb_yt_alb", "YT Sad Album", listOf("F"), 1.0, releaseType = "ALBUM"),
                        )
                    }
                    albumJsonHandler = { id ->
                        when (id) {
                            "MPREb_mono_ep" -> playableAlbumJson(id, "Late Night EP", "EP", List(4) { 3L * 60_000L })
                            "MPREb_yt_ep" -> playableAlbumJson(id, "YT Sad EP", "EP", List(6) { 4L * 60_000L })
                            else -> playableAlbumJson(id, "Twelve Tracks", "Album", List(12) { 3L * 60_000L })
                        }
                    }
                }
            val repository = repo(store, monochrome, catalog)
            val json = repository.searchMoodFeedJson("sad songs", 25)
            val titles = sectionTitles(json)
            assertEquals(
                listOf(
                    HomeFeedRepository.MOOD_SONGS_SECTION_TITLE,
                    HomeFeedRepository.MOOD_EPS_SECTION_TITLE,
                    HomeFeedRepository.MOOD_ALBUMS_SECTION_TITLE,
                ),
                titles,
            )
            val epIds =
                section(json, HomeFeedRepository.MOOD_EPS_SECTION_TITLE)
                    .getJSONArray("items")
                    .let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getString("id") } }
            val albIds =
                section(json, HomeFeedRepository.MOOD_ALBUMS_SECTION_TITLE)
                    .getJSONArray("items")
                    .let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getString("id") } }
            assertEquals(listOf("MPREb_mono_ep", "MPREb_yt_ep"), epIds.sorted())
            assertEquals(listOf("MPREb_mono_album", "MPREb_yt_alb"), albIds.sorted())
            assertEquals(2, catalog.searchAlbumsCalls)
        }

    @Test
    fun homeAndMoodEpSectionsFillUpToFiveMaxWorkingEpsAndNeverExceedCap() =
        runBlocking {
            val store = FakeStore()
            store.setSeeds(listOf(seed()))
            val now = 100_000L
            val monochrome =
                FakeMonochrome().apply {
                    radioHandler = { _, _ -> emptyList() }
                    albumsHandler = { _, _ ->
                        listOf(
                            MonochromeAlbum("x:mono_ep_1", "Mono EP One", listOf("A"), null, 4, null, "EP"),
                            MonochromeAlbum("x:mono_ep_2", "Mono EP Two", listOf("B"), null, 5, null, "EP"),
                            MonochromeAlbum("x:mono_alb_1", "Mono Album", listOf("C"), null, 11, null, "ALBUM"),
                        )
                    }
                    catalogHandler = { _, _ ->
                        listOf(
                            MonochromeAlbum("x:mono_ep_1", "Mono EP One", listOf("A"), null, 4, null, "EP"),
                            MonochromeAlbum("x:mono_alb_1", "Mono Album", listOf("C"), null, 11, null, "ALBUM"),
                        )
                    }
                    catalogTrackHandler = { _, _ -> listOf(track(0), track(1)) }
                }
            val ytEpCandidates =
                (1..6).map { index ->
                    MatchedAlbum(
                        albumId = "MPREb_yt_ep_$index",
                        title = "YT EP $index",
                        artistNames = listOf("Artist $index"),
                        score = 1.0,
                        releaseType = "EP",
                    )
                }
            val catalog =
                FakeCatalog().apply {
                    homeJsonHandler = { youtubeHomeEnvelope() }
                    trackHandler = { t ->
                        MatchedTrack(
                            t,
                            CatalogCandidate("ytvid00001", t.title, t.artistNames, null, t.durationMs),
                            0.9,
                        )
                    }
                    albumHandler = ::matchedAlbumFor
                    searchAlbumsHandler = { _, _ ->
                        listOf(MatchedAlbum("MPREb_yt_single", "YT Single", listOf("S"), 1.0, releaseType = "SINGLE")) +
                            ytEpCandidates +
                            listOf(MatchedAlbum("MPREb_yt_alb", "YT Album", listOf("Z"), 1.0, releaseType = "ALBUM"))
                    }
                    albumJsonHandler = { id ->
                        when {
                            id.contains("ep") -> playableAlbumJson(id, "EP $id", "EP", List(4) { 3L * 60_000L })
                            else -> playableAlbumJson(id, "Album $id", "Album", List(11) { 3L * 60_000L })
                        }
                    }
                }
            val repository = repo(store, monochrome, catalog, clock = { now })

            val feed = repository.load().get(5, TimeUnit.SECONDS)
            val homeEpItems = section(feed.homeJson!!, RECOMMENDED_EPS_TITLE).getJSONArray("items")
            assertEquals(5, homeEpItems.length())
            val homeEpIds = (0 until homeEpItems.length()).map { homeEpItems.getJSONObject(it).getString("id") }
            assertEquals(
                listOf("MPREb_mono_ep_1", "MPREb_mono_ep_2", "MPREb_yt_ep_1", "MPREb_yt_ep_2", "MPREb_yt_ep_3"),
                homeEpIds,
            )
            homeEpIds.forEach { id ->
                assertTrue(JSONObject(repository.getAlbumJson(id)).optBoolean("ok", false))
            }

            val moodJson = repository.searchMoodFeedJson("romance music", 25)
            val moodEpItems = section(moodJson, HomeFeedRepository.MOOD_EPS_SECTION_TITLE).getJSONArray("items")
            assertEquals(5, moodEpItems.length())
            val moodEpIds = (0 until moodEpItems.length()).map { moodEpItems.getJSONObject(it).getString("id") }
            assertEquals(5, moodEpIds.size)
            assertEquals(5, moodEpIds.toSet().size)
            assertEquals("MPREb_mono_ep_1", moodEpIds.first())
            assertTrue(moodEpIds.drop(1).all { it.startsWith("MPREb_yt_ep_") })
            assertFalse("MPREb_yt_single" in moodEpIds)
            assertFalse("MPREb_yt_alb" in moodEpIds)
            moodEpIds.forEach { id ->
                assertTrue(JSONObject(repository.getAlbumJson(id)).optBoolean("ok", false))
            }
        }

    @Test
    fun artistFeedSeparatesEpsAboveAlbumsExcludesSinglesCachesAndReusesRoom() =
        runBlocking {
            val store = FakeStore()
            var now = 100_000L
            val catalog =
                FakeCatalog().apply {
                    artistJsonHandler = { artistId ->
                        """
                        {
                          "ok":true,"provider":"ytmusic","elapsedMs":5,"normalizationMs":0,
                          "artist":{
                            "artistId":"$artistId","name":"Artist Test","topTracks":[],
                            "eps":[
                              {"provider":"ytmusic","albumId":"MPREb_real_ep","title":"Real EP","type":"EP","year":"2024"},
                              {"provider":"ytmusic","albumId":"MPREb_bundle_single","title":"Two Track Bundle","type":"EP","year":"2024"},
                              {"provider":"ytmusic","albumId":"MPREb_long_ep","title":"Long LP","type":"EP","year":"2023"},
                              {"provider":"ytmusic","albumId":"MPREb_empty_ep","title":"Unplayable EP","type":"EP","year":"2022"}
                            ],
                            "albums":[
                              {"provider":"ytmusic","albumId":"MPREb_std_album","title":"Studio LP","type":"Album","year":"2021"}
                            ],
                            "albumsBrowseId":"MPAD_alb","albumsParams":"pAlb",
                            "singles":[
                              {"provider":"ytmusic","albumId":"MPREb_raw_single","title":"Solo Track","type":"Single","year":"2025"}
                            ],
                            "singlesBrowseId":"MPAD_sing","singlesParams":"pSing"
                          }
                        }
                        """.trimIndent()
                    }
                    artistAlbumsHandler = { _, _, _, _, section ->
                        """{"ok":true,"artistId":"UC1","section":"$section","items":[],"itemCount":0}"""
                    }
                    albumJsonHandler = { id ->
                        when (id) {
                            "MPREb_real_ep" -> playableAlbumJson(id, "Real EP", "EP", List(5) { 3L * 60_000L })
                            "MPREb_bundle_single" ->
                                playableAlbumJson(id, "Two Track Bundle", "EP", List(2) { 3L * 60_000L })
                            "MPREb_long_ep" -> playableAlbumJson(id, "Long LP", "EP", List(10) { 4L * 60_000L })
                            "MPREb_empty_ep" -> """{"ok":true,"album":{"albumId":"$id","title":"Empty","tracks":[]}}"""
                            else -> error("Single/Album should not be eagerly inspected: $id")
                        }
                    }
                }
            val repository = repo(store, catalog = catalog, clock = { now })

            val first = JSONObject(repository.getArtistJson("UC_artist_1")).getJSONObject("artist")
            val epIds = albumIdsOf(first.getJSONArray("eps"))
            val albumIds = albumIdsOf(first.getJSONArray("albums"))
            val singleIds = albumIdsOf(first.getJSONArray("singles"))

            assertEquals(listOf("MPREb_real_ep"), epIds)
            assertEquals(listOf("MPREb_long_ep", "MPREb_std_album"), albumIds)
            assertEquals(listOf("MPREb_bundle_single", "MPREb_raw_single"), singleIds)
            assertFalse("MPREb_bundle_single" in epIds || "MPREb_bundle_single" in albumIds)
            assertFalse("MPREb_raw_single" in epIds || "MPREb_raw_single" in albumIds)
            assertFalse("MPREb_empty_ep" in epIds)
            assertEquals(1, catalog.artistJsonCalls)
            // Only the 4 EP candidates hit albumPage; raw single and curated studio album made 0 extra calls.
            assertEquals(4, catalog.albumJsonCalls)

            // Revisit within TTL uses Room cache with zero network calls; opening inspected EP also costs 0.
            now += 60_000L
            val second = repository.getArtistJson("UC_artist_1")
            assertEquals(first.toString(), JSONObject(second).getJSONObject("artist").toString())
            assertTrue(JSONObject(repository.getAlbumJson("MPREb_real_ep")).optBoolean("ok", false))
            assertEquals(1, catalog.artistJsonCalls)
            assertEquals(4, catalog.albumJsonCalls)
        }

    @Test
    fun artistFeedExpandsSinglesMoreToFindDeepCatalogEpsAndFallsBackToStaleCacheOnFailure() =
        runBlocking {
            val store = FakeStore()
            var now = 100_000L
            var shouldFailArtist = false
            val catalog =
                FakeCatalog().apply {
                    artistJsonHandler = { artistId ->
                        if (shouldFailArtist) throw IllegalStateException("offline")
                        """
                        {
                          "ok":true,"provider":"ytmusic","elapsedMs":5,"normalizationMs":0,
                          "artist":{
                            "artistId":"$artistId","name":"Halsey-Like","topTracks":[],
                            "eps":[],
                            "albums":[{"provider":"ytmusic","albumId":"MPREb_main_alb","title":"Main LP","type":"Album","year":"2024"}],
                            "singles":[{"provider":"ytmusic","albumId":"MPREb_top_single","title":"Top Single","type":"Single","year":"2025"}],
                            "singlesBrowseId":"MPAD_more","singlesParams":"pMore"
                          }
                        }
                        """.trimIndent()
                    }
                    artistAlbumsHandler = { _, _, browseId, _, section ->
                        assertEquals("MPAD_more", browseId)
                        assertEquals("eps", section)
                        """
                        {
                          "ok":true,"artistId":"UC_deep","section":"eps","itemCount":2,
                          "items":[
                            {"provider":"ytmusic","albumId":"MPREb_deep_ep_1","title":"Deep EP 1","type":"EP","year":"2020"},
                            {"provider":"ytmusic","albumId":"MPREb_deep_ep_2","title":"Deep EP 2","type":"EP","year":"2019"}
                          ]
                        }
                        """.trimIndent()
                    }
                    albumJsonHandler = { id ->
                        playableAlbumJson(id, "Deep EP", "EP", List(4) { 3L * 60_000L })
                    }
                }
            val repository = repo(store, catalog = catalog, clock = { now })

            val loaded = JSONObject(repository.getArtistJson("UC_deep")).getJSONObject("artist")
            assertEquals(listOf("MPREb_deep_ep_1", "MPREb_deep_ep_2"), albumIdsOf(loaded.getJSONArray("eps")))
            assertEquals(1, catalog.artistAlbumsCalls)
            assertEquals(2, catalog.albumJsonCalls)

            // Expire TTL and fail network: stale Room artist cache is returned cleanly.
            now += HomeFeedRepository.ALBUM_CACHE_TTL_MS + 1L
            shouldFailArtist = true
            val stale = JSONObject(repository.getArtistJson("UC_deep")).getJSONObject("artist")
            assertEquals(listOf("MPREb_deep_ep_1", "MPREb_deep_ep_2"), albumIdsOf(stale.getJSONArray("eps")))
        }

    @Test
    fun searchJsonCachesInRoomRefinesAlbumTypesAndFallsBackWhenOffline() =
        runBlocking {
            val store = FakeStore()
            var now = 100_000L
            var shouldFail = false
            store.upsertAlbumCache(
                AlbumCacheEntity(
                    albumId = "MPREb_bundle",
                    payloadJson = playableAlbumJson("MPREb_bundle", "Two Track", "EP", List(2) { 3L * 60_000L }),
                    fetchedAtEpochMs = now,
                    expiresAtEpochMs = now + HomeFeedRepository.ALBUM_CACHE_TTL_MS,
                ),
            )
            store.upsertAlbumCache(
                AlbumCacheEntity(
                    albumId = "MPREb_cached_ep",
                    payloadJson = playableAlbumJson("MPREb_cached_ep", "Cached EP", "Album", List(5) { 3L * 60_000L }),
                    fetchedAtEpochMs = now,
                    expiresAtEpochMs = now + HomeFeedRepository.ALBUM_CACHE_TTL_MS,
                ),
            )
            val catalog =
                FakeCatalog().apply {
                    searchHandler = { _, _ ->
                        if (shouldFail) throw IllegalStateException("offline")
                        """
                        {
                          "ok":true,"query":"sza","provider":"ytmusic",
                          "results":[{"providerId":"v1","provider":"ytmusic","title":"Snooze","artists":["SZA"],"sourceUrl":"https://www.youtube.com/watch?v=v1","playability":"PLAYABLE"}],
                          "artists":[{"artistId":"UC_sza","name":"SZA","description":"9.85 crore monthly listeners","artworkUrl":"https://cdn.example/sza.jpg"}],
                          "albums":[
                            {"albumId":"MPREb_bundle","title":"Two Track","releaseType":"EP","artists":["SZA"],"year":"2025"},
                            {"albumId":"MPREb_cached_ep","title":"Cached EP","releaseType":"Album","artists":["SZA"],"year":"2024"},
                            {"albumId":"MPREb_uncached_alb","title":"SOS","releaseType":"Album","artists":["SZA"],"year":"2022"}
                          ],
                          "items":[
                            {"kind":"artist","artistId":"UC_sza","name":"SZA","description":"9.85 crore monthly listeners"},
                            {"kind":"song","providerId":"v1","provider":"ytmusic","title":"Snooze","artists":["SZA"],"sourceUrl":"https://www.youtube.com/watch?v=v1","playability":"PLAYABLE"},
                            {"kind":"album","albumId":"MPREb_bundle","title":"Two Track","releaseType":"EP","artists":["SZA"],"year":"2025"},
                            {"kind":"album","albumId":"MPREb_cached_ep","title":"Cached EP","releaseType":"Album","artists":["SZA"],"year":"2024"},
                            {"kind":"album","albumId":"MPREb_uncached_alb","title":"SOS","releaseType":"Album","artists":["SZA"],"year":"2022"}
                          ]
                        }
                        """.trimIndent()
                    }
                }
            val repository = repo(store, catalog = catalog, clock = { now })

            val first = JSONObject(repository.searchJson("  SZA  ", 20))
            assertEquals(1, catalog.searchCalls)
            assertEquals(0, catalog.albumJsonCalls)
            val albums = first.getJSONArray("albums")
            // 2-track bundle dropped locally as Single; Cached EP refined to EP; uncached album kept.
            assertEquals(listOf("MPREb_cached_ep", "MPREb_uncached_alb"), albumIdsOf(albums))
            assertEquals("EP", albums.getJSONObject(0).getString("releaseType"))
            assertEquals("Album", albums.getJSONObject(1).getString("releaseType"))
            val items = first.getJSONArray("items")
            assertEquals(
                listOf("artist", "song", "album", "album"),
                (0 until items.length()).map { items.getJSONObject(it).getString("kind") },
            )
            assertEquals("EP", items.getJSONObject(2).getString("releaseType"))
            assertEquals("MPREb_uncached_alb", items.getJSONObject(3).getString("albumId"))

            // Repeated search hits Room cache with 0 network requests.
            now += 10_000L
            val cachedHit = JSONObject(repository.searchJson("sza", 20))
            assertEquals(first.toString(), cachedHit.toString())
            assertEquals(1, catalog.searchCalls)

            // Offline after TTL expiry returns stale Room cache cleanly.
            now += SearchFeedSupport.SEARCH_CACHE_TTL_MS + 1L
            shouldFail = true
            val staleHit = JSONObject(repository.searchJson("sza", 20))
            assertEquals(listOf("MPREb_cached_ep", "MPREb_uncached_alb"), albumIdsOf(staleHit.getJSONArray("albums")))
            assertEquals(4, staleHit.getJSONArray("items").length())
        }

    private fun albumIdsOf(array: org.json.JSONArray): List<String> =
        (0 until array.length()).map { array.getJSONObject(it).getString("albumId") }
}
