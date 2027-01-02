package com.greenbugx.ansimuz.home

import com.greenbugx.ansimuz.core.network.BackendHttpException
import com.greenbugx.ansimuz.core.network.BackendHttpMetrics
import com.greenbugx.ansimuz.history.AlbumCacheEntity
import com.greenbugx.ansimuz.history.AlbumMappingEntity
import com.greenbugx.ansimuz.history.FeedSnapshotEntity
import com.greenbugx.ansimuz.history.HomeFeedStore
import com.greenbugx.ansimuz.history.MonochromeAlbumEntity
import com.greenbugx.ansimuz.history.SeedRow
import com.greenbugx.ansimuz.history.TasteArtistEntity
import com.greenbugx.ansimuz.history.TasteGenreEntity
import com.greenbugx.ansimuz.history.TasteMoodEntity
import com.greenbugx.ansimuz.history.TrackMappingEntity
import com.greenbugx.ansimuz.history.TrackPlayRow
import com.greenbugx.ansimuz.music.catalog.MatchedAlbum
import com.greenbugx.ansimuz.music.catalog.MatchedTrack
import com.greenbugx.ansimuz.music.catalog.YouTubeMusicCatalogDataSource
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import com.greenbugx.ansimuz.music.monochrome.MonochromeCatalogSearchResult
import com.greenbugx.ansimuz.music.monochrome.MonochromeDiscoveryDataSource
import com.greenbugx.ansimuz.music.monochrome.MonochromeRelease
import com.greenbugx.ansimuz.music.monochrome.MonochromeTrack
import com.greenbugx.ansimuz.music.recommendation.InMemoryNegativeSignalStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class HomeTasteFeedTest {
    private class FakeStore : HomeFeedStore {
        var snapshotEntity: FeedSnapshotEntity? = null
        val albumCaches = LinkedHashMap<String, AlbumCacheEntity>()
        val recent = mutableListOf<TrackPlayRow>()
        val genres = mutableListOf<TasteGenreEntity>()
        val moods = mutableListOf<TasteMoodEntity>()
        val artists = mutableListOf<TasteArtistEntity>()

        override suspend fun snapshot(): FeedSnapshotEntity? = snapshotEntity

        override suspend fun upsertSnapshot(snapshot: FeedSnapshotEntity) {
            snapshotEntity = snapshot
        }

        override suspend fun clearSnapshot(): Boolean {
            val had = snapshotEntity != null
            snapshotEntity = null
            return had
        }

        override suspend fun seedCandidates(limit: Int): List<SeedRow> = emptyList()

        override suspend fun recentlyPlayed(limit: Int): List<TrackPlayRow> = recent.take(limit)

        override suspend fun mappingForMonochromeId(monochromeId: String): TrackMappingEntity? = null

        override suspend fun upsertMapping(mapping: TrackMappingEntity) = Unit

        override suspend fun monochromeAlbum(monochromeId: String): MonochromeAlbumEntity? = null

        override suspend fun upsertMonochromeAlbum(album: MonochromeAlbumEntity) = Unit

        override suspend fun albumMappingForMonochromeId(monochromeId: String): AlbumMappingEntity? = null

        override suspend fun upsertAlbumMapping(mapping: AlbumMappingEntity) = Unit

        override suspend fun albumCache(albumId: String): AlbumCacheEntity? = albumCaches[albumId]

        override suspend fun upsertAlbumCache(cache: AlbumCacheEntity) {
            albumCaches[cache.albumId] = cache
        }

        override suspend fun tasteGenres(): List<TasteGenreEntity> = genres.toList()

        override suspend fun tasteMoods(): List<TasteMoodEntity> = moods.toList()

        override suspend fun tasteArtists(): List<TasteArtistEntity> = artists.toList()
    }

    private class CountingMonochrome : MonochromeDiscoveryDataSource {
        val totalCalls = AtomicInteger(0)

        override suspend fun radio(
            seedIds: List<String>,
            limit: Int,
        ): List<MonochromeTrack> {
            totalCalls.incrementAndGet()
            return emptyList()
        }

        override suspend fun albums(
            seedIds: List<String>,
            limit: Int,
        ): List<MonochromeAlbum> {
            totalCalls.incrementAndGet()
            return emptyList()
        }

        override suspend fun catalogSearch(
            query: String,
            limit: Int,
        ): List<MonochromeAlbum> {
            totalCalls.incrementAndGet()
            return emptyList()
        }

        override suspend fun catalogSearchResult(
            query: String,
            limit: Int,
        ): MonochromeCatalogSearchResult {
            totalCalls.incrementAndGet()
            return MonochromeCatalogSearchResult(emptyList(), emptyList(), emptyList())
        }

        override suspend fun release(releaseId: String): MonochromeRelease? {
            totalCalls.incrementAndGet()
            return null
        }
    }

    private class FakeCatalog : YouTubeMusicCatalogDataSource {
        val homeCalls = AtomicInteger(0)
        val radioCalls = AtomicInteger(0)
        val artistCalls = AtomicInteger(0)
        val categoryCalls = AtomicInteger(0)
        val searchCalls = AtomicInteger(0)
        var gate: CompletableDeferred<Unit>? = null

        var homeHandler: suspend (Int) -> String = {
            """{"ok":true,"sections":[{"title":"Quick picks","layout":"song_list",""" +
                """"items":[{"id":"ytHome00001","kind":"song","title":"Home Song",""" +
                """"subtitle":"Artist H","artists":[{"name":"Artist H"}]}]}]}"""
        }
        var artistHandler: suspend (String) -> String = { artistId ->
            val tail = artistId.takeLast(4)
            """
            {
              "ok": true,
              "artist": {
                "artistId": "$artistId",
                "name": "Artist $artistId",
                "topTracks": [
                  {"providerId":"vidArt${tail}1","title":"Artist Top 1","artists":[{"name":"Artist $artistId"}]},
                  {"providerId":"vidArt${tail}2","title":"Artist Top 2","artists":[{"name":"Artist $artistId"}]}
                ],
                "albums": [
                  {"albumId":"MPREb_$tail","title":"Artist Album","artists":[{"name":"Artist $artistId"}],"type":"Album"}
                ],
                "eps": []
              }
            }
            """.trimIndent()
        }
        var radioHandler: suspend (String, Int) -> String = { videoId, _ ->
            """[{"id":"vidRad_${videoId.takeLast(4)}1","kind":"song","title":"Radio Song 1",""" +
                """"subtitle":"Radio Artist","artists":[{"name":"Radio Artist"}]}]"""
        }
        var categoryHandler: suspend (String, String?, Int) -> String = { catId, _, _ ->
            """{"ok":true,"sections":[{"title":"Category $catId","layout":"playlist_row",""" +
                """"items":[{"id":"PL_${catId.take(6)}","kind":"playlist","title":"Mix"}]}]}"""
        }
        var searchHandler: suspend (String, Int) -> String = { query, _ ->
            """{"ok":true,"results":[{"providerId":"ytMood00001",""" +
                """"title":"$query Track","artists":[{"name":"Mood Artist"}]}],"albums":[]}"""
        }

        fun totalTasteCalls(): Int = homeCalls.get() + radioCalls.get() + artistCalls.get() + categoryCalls.get()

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
            gate?.await()
            return radioHandler(videoId, limit)
        }

        override suspend fun homeJson(limit: Int): String {
            homeCalls.incrementAndGet()
            gate?.await()
            return homeHandler(limit)
        }

        override suspend fun albumJson(albumId: String): String = """{"ok":true}"""

        override suspend fun artistJson(artistId: String): String {
            artistCalls.incrementAndGet()
            gate?.await()
            return artistHandler(artistId)
        }

        override suspend fun artistAlbumsJson(
            artistId: String,
            limit: Int,
            browseId: String?,
            params: String?,
            section: String,
        ): String = """{"ok":true,"items":[]}"""

        override suspend fun playlistJson(
            playlistId: String,
            limit: Int,
            offset: Int,
        ): String = """{"ok":true}"""

        override suspend fun matchTrack(track: MonochromeTrack): MatchedTrack? = null

        override suspend fun matchAlbum(album: MonochromeAlbum): MatchedAlbum? = null

        override suspend fun categoryBrowseJson(
            categoryId: String,
            browseParams: String?,
            limit: Int,
        ): String {
            categoryCalls.incrementAndGet()
            gate?.await()
            return categoryHandler(categoryId, browseParams, limit)
        }
    }

    @Test
    fun monochromeSwitchIsOffByDefaultAndMakesZeroMonochromeCalls() =
        runBlocking {
            val store = FakeStore()
            store.genres.add(TasteGenreEntity("g1", "Pop", 10_000L, "onboarding", "cat1", "p1"))
            store.moods.add(TasteMoodEntity("m1", "Chill", 10_000L, "onboarding", "cat2", "p2"))
            store.artists.add(
                TasteArtistEntity("UCartist00001", "Artist One", 10_000L, "onboarding", "UCartist00001", null),
            )
            val monochrome = CountingMonochrome()
            val catalog = FakeCatalog()

            // Omit useMonochromeDiscovery to verify default = false.
            val repository =
                HomeFeedRepository(
                    store = store,
                    monochrome = monochrome,
                    catalog = catalog,
                    metrics = BackendHttpMetrics(),
                    clock = { 10_000L },
                    random = Random(1),
                )

            val feed = repository.load().get(5, TimeUnit.SECONDS)
            assertNotNull(feed.homeJson)
            assertEquals(0, monochrome.totalCalls.get())

            val moodJson = repository.searchMoodFeedJson("sad songs", 10)
            assertTrue(JSONObject(moodJson).optBoolean("ok", false))
            assertEquals(0, monochrome.totalCalls.get())
            assertEquals(1, catalog.searchCalls.get())
        }

    @Test
    fun tasteFeedEnforcesRequestBudgetCoalescesConcurrentLoadsAndUsesCachedSnapshot() =
        runBlocking {
            val store = FakeStore()
            val now = 100_000L
            store.genres.addAll(
                listOf(
                    TasteGenreEntity("g1", "Pop", now, "onboarding", "catG1", "pg1"),
                    TasteGenreEntity("g2", "Rock", now, "onboarding", "catG2", "pg2"),
                    TasteGenreEntity("g3", "Indie", now, "onboarding", "catG3", "pg3"),
                ),
            )
            store.moods.addAll(
                listOf(
                    TasteMoodEntity("m1", "Chill", now, "onboarding", "catM1", "pm1"),
                    TasteMoodEntity("m2", "Focus", now, "onboarding", "catM2", "pm2"),
                    TasteMoodEntity("m3", "Energy", now, "onboarding", "catM3", "pm3"),
                ),
            )
            store.artists.addAll(
                listOf(
                    TasteArtistEntity("UCartist00001", "Artist One", now, "onboarding", "UCartist00001", null),
                    TasteArtistEntity("UCartist00002", "Artist Two", now, "onboarding", "UCartist00002", null),
                    TasteArtistEntity("UCartist00003", "Artist Three", now, "onboarding", "UCartist00003", null),
                ),
            )
            store.recent.addAll(
                listOf(
                    TrackPlayRow("vidPlay00001", "Play One", "Artist One", "", 3, now - 1_000L),
                    TrackPlayRow("vidPlay00002", "Play Two", "Artist Two", "", 2, now - 2_000L),
                    TrackPlayRow("vidPlay00003", "Play Three", "Artist Three", "", 1, now - 3_000L),
                ),
            )
            val gate = CompletableDeferred<Unit>()
            val catalog = FakeCatalog().apply { this.gate = gate }
            val monochrome = CountingMonochrome()
            val metrics = BackendHttpMetrics()
            val repository =
                HomeFeedRepository(
                    store = store,
                    monochrome = monochrome,
                    catalog = catalog,
                    metrics = metrics,
                    clock = { now },
                    random = Random(3),
                )

            val call1 = async(Dispatchers.IO) { repository.load().get(5, TimeUnit.SECONDS) }
            val call2 = async(Dispatchers.IO) { repository.load().get(5, TimeUnit.SECONDS) }
            gate.complete(Unit)
            val feed1 = call1.await()
            val feed2 = call2.await()

            assertFalse(feed1.fromCache)
            assertEquals(feed1.homeJson, feed2.homeJson)
            assertEquals(0, monochrome.totalCalls.get())
            assertTrue(catalog.artistCalls.get() <= HomeFeedRepository.MAX_TASTE_ARTIST_CALLS)
            assertTrue(catalog.radioCalls.get() <= HomeFeedRepository.MAX_TASTE_RADIO_SEEDS)
            assertTrue(catalog.categoryCalls.get() <= 2)
            assertTrue(catalog.homeCalls.get() <= 1)
            assertTrue(catalog.totalTasteCalls() <= HomeFeedRepository.MAX_TASTE_REQUESTS)

            // Reopening within TTL serves cached snapshot with zero extra calls.
            val beforeCalls = catalog.totalTasteCalls()
            val cachedFeed = repository.load().get(5, TimeUnit.SECONDS)
            assertTrue(cachedFeed.fromCache)
            assertEquals(beforeCalls, catalog.totalTasteCalls())

            // Changing taste preferences changes seed fingerprint and rebuilds from the new artist.
            store.artists.clear()
            store.artists.addAll(
                listOf(
                    TasteArtistEntity("UCartist00004", "Artist Four", now + 500L, "settings", "UCartist00004", null),
                    TasteArtistEntity("UCartist00005", "Artist Five", now + 500L, "settings", "UCartist00005", null),
                ),
            )
            val rebuiltFeed = repository.load().get(5, TimeUnit.SECONDS)
            assertFalse(rebuiltFeed.fromCache)
            assertTrue(catalog.totalTasteCalls() > beforeCalls)
        }

    @Test
    fun tasteFeedFiltersNegativeSignalsOrdersStrongestFirstAndPreservesStaleOnError() =
        runBlocking {
            val store = FakeStore()
            var now = 200_000L
            store.artists.addAll(
                listOf(
                    TasteArtistEntity(
                        id = "UCweak0000001",
                        displayName = "Weak Artist",
                        addedAtEpochMs = now - 20_000_000L,
                        source = "onboarding",
                        channelId = "UCweak0000001",
                        artworkUrl = null,
                    ),
                    TasteArtistEntity(
                        id = "UCstrong00002",
                        displayName = "Strong Artist",
                        addedAtEpochMs = now,
                        source = "settings",
                        channelId = "UCstrong00002",
                        artworkUrl = null,
                    ),
                ),
            )
            val negativeSignals =
                InMemoryNegativeSignalStore(fastSkipThreshold = 1).apply {
                    recordDislikedOrRemoved("vidBlocked01", "Blocked", "Strong Artist")
                    recordFastSkip("vidSkipped01", "Skipped", "Strong Artist")
                }
            var failAll = false
            val catalog =
                FakeCatalog().apply {
                    artistHandler = { artistId ->
                        if (failAll) throw BackendHttpException(BackendHttpException.Kind.NETWORK, "offline")
                        val name = if (artistId == "UCstrong00002") "Strong Artist" else "Weak Artist"
                        val okId = "vidOk_${artistId.takeLast(5)}"
                        """
                        {
                          "ok": true,
                          "artist": {
                            "artistId": "$artistId",
                            "name": "$name",
                            "topTracks": [
                              {"providerId":"vidBlocked01","title":"Blocked","artists":[{"name":"Strong Artist"}]},
                              {"providerId":"vidSkipped01","title":"Skipped","artists":[{"name":"Strong Artist"}]},
                              {"providerId":"$okId","title":"Good Track","artists":[{"name":"Strong Artist"}]}
                            ],
                            "albums": [],
                            "eps": []
                          }
                        }
                        """.trimIndent()
                    }
                    radioHandler = { _, _ ->
                        if (failAll) throw BackendHttpException(BackendHttpException.Kind.NETWORK, "offline")
                        "[]"
                    }
                    homeHandler = {
                        if (failAll) throw BackendHttpException(BackendHttpException.Kind.NETWORK, "offline")
                        """{"ok":true,"sections":[]}"""
                    }
                }
            val repository =
                HomeFeedRepository(
                    store = store,
                    monochrome = CountingMonochrome(),
                    catalog = catalog,
                    clock = { now },
                    random = Random(5),
                    negativeSignalStore = negativeSignals,
                )

            val initial = repository.load().get(5, TimeUnit.SECONDS)
            val sections = JSONObject(requireNotNull(initial.personalSectionsJson)).getJSONArray("sections")
            assertEquals("More from Strong Artist", sections.getJSONObject(0).getString("title"))
            val items = sections.getJSONObject(0).getJSONArray("items")
            val ids = (0 until items.length()).map { items.getJSONObject(it).getString("id") }
            assertFalse("vidBlocked01" in ids)
            assertFalse("vidSkipped01" in ids)
            assertTrue("vidOk_00002" in ids)

            // Expire feed and component caches, then fail network -> previous feed stays visible.
            now += HomeFeedRepository.FEED_TTL_MS + 1L
            store.albumCaches.clear()
            failAll = true
            val stale = repository.load().get(5, TimeUnit.SECONDS)
            assertTrue(stale.fromCache)
            assertNotNull(stale.homeJson)
        }

    @Test
    fun tasteFeedRenamesSongsToSongsMixesAndExcludesMusicVideos() =
        runBlocking {
            val store = FakeStore()
            val now = 300_000L
            store.genres.add(TasteGenreEntity("g1", "Pop", now, "onboarding", "catG1", "pg1"))
            val catalog =
                FakeCatalog().apply {
                    categoryHandler = { _, _, _ ->
                        """
                        {
                          "ok": true,
                          "sections": [
                            {
                              "title": "Songs",
                              "layout": "song_list",
                              "items": [
                                {"id":"vidAudio01","kind":"song","title":"Audio Song","subtitle":"Artist A","musicVideoType":"MUSIC_VIDEO_TYPE_ATV"},
                                {"id":"vidOmv0001","kind":"song","title":"Official MV","subtitle":"Artist B","musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}
                              ]
                            },
                            {
                              "title": "Recommended music videos",
                              "layout": "song_list",
                              "items": [
                                {"id":"vidOmv0002","kind":"song","title":"Music Video 2","subtitle":"Artist C"}
                              ]
                            }
                          ]
                        }
                        """.trimIndent()
                    }
                    homeHandler = { """{"ok":true,"sections":[]}""" }
                }
            val repository =
                HomeFeedRepository(
                    store = store,
                    monochrome = CountingMonochrome(),
                    catalog = catalog,
                    clock = { now },
                    random = Random(9),
                )

            val feed = repository.load().get(5, TimeUnit.SECONDS)
            val sections = JSONObject(requireNotNull(feed.homeJson)).getJSONArray("sections")
            assertEquals(1, sections.length())
            val songsMixes = sections.getJSONObject(0)
            assertEquals("Songs Mixes", songsMixes.getString("title"))
            val items = songsMixes.getJSONArray("items")
            assertEquals(1, items.length())
            assertEquals("vidAudio01", items.getJSONObject(0).getString("id"))

            val moodJson = repository.searchMoodFeedJson("chill", 10)
            val moodSections = JSONObject(moodJson).getJSONArray("sections")
            assertEquals("Songs Mixes", moodSections.getJSONObject(0).getString("title"))
        }

    @Test
    fun tasteFeedMoreFromArtistPopulatesFullTracksWithoutTenItemCap() =
        runBlocking {
            val store = FakeStore()
            val now = 400_000L
            store.artists.add(
                TasteArtistEntity(
                    id = "UCartFull00001",
                    displayName = "Alka Yagnik",
                    addedAtEpochMs = now,
                    source = "onboarding",
                    channelId = "UCartFull00001",
                    artworkUrl = null,
                ),
            )
            val topTracksJson =
                (1..20).joinToString(",") { i ->
                    val padded = i.toString().padStart(4, '0')
                    """{"providerId":"vidFull_$padded","title":"Song $i",""" +
                        """"artists":[{"name":"Alka Yagnik","id":"UCartFull00001"}],"durationMs":210000}"""
                }
            val catalog =
                FakeCatalog().apply {
                    artistHandler = { artistId ->
                        """
                        {
                          "ok": true,
                          "artist": {
                            "artistId": "$artistId",
                            "name": "Alka Yagnik",
                            "topTracks": [$topTracksJson],
                            "albums": [],
                            "eps": []
                          }
                        }
                        """.trimIndent()
                    }
                    homeHandler = { """{"ok":true,"sections":[]}""" }
                }
            val repository =
                HomeFeedRepository(
                    store = store,
                    monochrome = CountingMonochrome(),
                    catalog = catalog,
                    clock = { now },
                    random = Random(3),
                )

            val feed = repository.load().get(5, TimeUnit.SECONDS)
            val sections = JSONObject(requireNotNull(feed.personalSectionsJson)).getJSONArray("sections")
            val moreFrom =
                (0 until sections.length())
                    .map { sections.getJSONObject(it) }
                    .first { it.getString("title") == "More from Alka Yagnik" }
            assertEquals(18, moreFrom.getJSONArray("items").length())
        }
}
