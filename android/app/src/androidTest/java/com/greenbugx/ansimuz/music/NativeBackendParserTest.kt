package com.greenbugx.ansimuz.music

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.history.FeedSnapshotEntity
import com.greenbugx.ansimuz.history.ListeningHistoryDatabase
import com.greenbugx.ansimuz.history.TrackEntity
import com.greenbugx.ansimuz.history.TrackMappingEntity
import com.greenbugx.ansimuz.music.monochrome.MonochromeDiscovery
import com.greenbugx.ansimuz.music.stream.InnerTubeXStreamResolver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Parser and Room tests for the native backend. No live endpoint is used.
 */
@RunWith(AndroidJUnit4::class)
class NativeBackendParserTest {
    private lateinit var db: ListeningHistoryDatabase
    private lateinit var dao: com.greenbugx.ansimuz.history.ListeningHistoryDao

    @Before
    fun setUp() {
        db =
            Room
                .inMemoryDatabaseBuilder(
                    InstrumentationRegistry.getInstrumentation().targetContext,
                    ListeningHistoryDatabase::class.java,
                ).build()
        dao = db.listeningHistoryDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun radioParserReadsRealisticPayload() {
        val raw =
            """
            {"tracks":[
              {"id":"x:xvDIiNyWMxrKbE5hNGo6Vr0ggPSm_1CO-pJPkKXC1h8","trackId":"x:xvDIiNyWMxrKbE5hNGo6Vr0ggPSm_1CO-pJPkKXC1h8",
               "title":"Caroline","artistNames":["Aminé"],"albumTitle":"MY BABY","duration":209640,
               "isrc":"USCGH1697037","artwork":"https://cdn.example/a.jpg","playable":true,"explicit":true},
              {"id":"x:second","title":"Second","artists":[{"name":"Other"}],"duration":1000}
            ]}
            """.trimIndent()
        val tracks = MonochromeDiscovery.parseRadio(raw)
        assertEquals(2, tracks.size)
        assertEquals("Caroline", tracks[0].title)
        assertEquals("USCGH1697037", tracks[0].isrc)
        assertEquals(209_640L, tracks[0].durationMs)
        assertEquals(listOf("Aminé"), tracks[0].artistNames)
        assertEquals("https://cdn.example/a.jpg", tracks[0].artworkUrl)
        assertEquals("Second", tracks[1].title)
        assertEquals(listOf("Other"), tracks[1].artistNames)
    }

    @Test
    fun radioParserRejectsInvalidAndUnplayableItems() {
        val raw =
            """
            {"tracks":[
              {"id":"youtubeVideoId12","title":"Not a seed"},
              {"id":"x:ok","title":"Playable"},
              {"id":"x:bad","title":"Unplayable","playable":false},
              {"id":"x:no-title","title":""}
            ]}
            """.trimIndent()
        val tracks = MonochromeDiscovery.parseRadio(raw)
        assertEquals(1, tracks.size)
        assertEquals("x:ok", tracks[0].monochromeId)
    }

    @Test
    fun radioAndAlbumParsersDeduplicateByMonochromeId() {
        val radio =
            """
            {"tracks":[
              {"id":"x:dup","title":"First"},
              {"id":"x:dup","title":"Duplicate"},
              {"id":"x:unique","title":"Unique"}
            ]}
            """.trimIndent()
        val tracks = MonochromeDiscovery.parseRadio(radio)
        assertEquals(listOf("x:dup", "x:unique"), tracks.map { it.monochromeId })
        assertEquals("First", tracks.first().title)
        val albums =
            """
            {"albums":[
              {"id":"x:album","title":"Album","trackCount":3},
              {"id":"x:album","title":"Album Duplicate","trackCount":3}
            ]}
            """.trimIndent()
        assertEquals(listOf("x:album"), MonochromeDiscovery.parseAlbums(albums).map { it.monochromeId })
    }

    @Test
    fun radioParserSurvivesMalformedPayloads() {
        assertTrue(MonochromeDiscovery.parseRadio("").isEmpty())
        assertTrue(MonochromeDiscovery.parseRadio("not json").isEmpty())
        assertTrue(MonochromeDiscovery.parseRadio("""{"tracks":null}""").isEmpty())
        assertTrue(MonochromeDiscovery.parseRadio("""{"other":[]}""").isEmpty())
    }

    @Test
    fun albumParserKeepsTrackCountWithEmptyTracks() {
        val raw =
            """
            {"albums":[{"id":"x:MP8nwRoaKJXIcbohRksIpmpa-kWNnAVS0r5Kmey5LYQ","title":"Swimming",
              "artistNames":["Mac Miller"],"trackCount":13,"tracks":[],"artwork":"https://cdn.example/a.jpg",
              "releaseType":"Album","releaseDate":"2018-08-03T00:00:00.000Z"}]}
            """.trimIndent()
        val albums = MonochromeDiscovery.parseAlbums(raw)
        assertEquals(1, albums.size)
        assertEquals(13, albums[0].trackCount)
        assertEquals("Swimming", albums[0].title)
        assertTrue(MonochromeDiscovery.parseAlbums("""{"albums":[]}""").isEmpty())
    }

    @Test
    fun catalogSearchParserReadsReleasesOnlyAndIgnoresTracksOrTopResults() {
        val raw =
            """
            {"artists":[],"playlists":[],
             "releases":[
               {"id":"x:release1","releaseId":"x:release1","title":"Sad Songs",
                "artistNames":["Sad Piano Music Collective"],
                "artists":[{"artistId":"x:artist1","name":"Sad Piano Music Collective","displayName":"Sad Piano Music Collective"}],
                "artwork":"https://cdn.example/a.jpg","trackCount":30,"tracks":[],
                "releaseType":"ALBUM","releaseDate":"2012-02-02T00:00:00.000Z"},
               {"id":"x:release2","title":"Bare Artists","artists":[{"displayName":"Display Artist"}],
                "artistIds":["x:artist2"],"trackCount":5,"tracks":[]},
               {"id":"not-a-monochrome-id","title":"Rejected"},
               {"id":"x:release1","title":"Duplicate"}
             ],
             "tracks":[
               {"id":"x:track1","trackId":"x:track1","title":"Preloaded Track","playable":true}
             ],
             "topResults":[{"id":"x:top1","title":"Top Result"}]
            }
            """.trimIndent()
        val albums = MonochromeDiscovery.parseCatalogSearch(raw)
        assertEquals(listOf("x:release1", "x:release2"), albums.map { it.monochromeId })
        assertEquals("Sad Songs", albums[0].title)
        assertEquals(listOf("Sad Piano Music Collective"), albums[0].artistNames)
        assertEquals("https://cdn.example/a.jpg", albums[0].artworkUrl)
        assertEquals(30, albums[0].trackCount)
        assertEquals("ALBUM", albums[0].releaseType)
        assertEquals("2012-02-02T00:00:00.000Z", albums[0].releaseDate)
        assertEquals(listOf("Display Artist"), albums[1].artistNames)
        assertTrue(MonochromeDiscovery.parseCatalogSearch("""{"tracks":[{"id":"x:t","title":"T"}]}""").isEmpty())
        assertTrue(MonochromeDiscovery.parseCatalogSearch("not json").isEmpty())
        assertTrue(MonochromeDiscovery.parseCatalogSearch("").isEmpty())
    }

    @Test
    fun catalogSearchUrlEncodesQueryAndBoundedLimitParameters() {
        assertEquals(
            "https://conductor.monochrome.st/catalog/search?q=sad+songs&limit=25",
            MonochromeDiscovery.catalogSearchUrl("sad songs", 25),
        )
        assertEquals(
            "https://conductor.monochrome.st/catalog/search?q=focus+songs&limit=1",
            MonochromeDiscovery.catalogSearchUrl("focus songs", 0),
        )
    }

    @Test
    fun seedValidationSeparatesMonochromeIdsFromYoutubeIds() {
        assertTrue(MonochromeDiscovery.isValidSeed("x:xvDIiNyWMxrKbE5hNGo6Vr0ggPSm_1CO-pJPkKXC1h8"))
        assertTrue(!MonochromeDiscovery.isValidSeed("dQw4w9WgXcQ"))
        assertTrue(!MonochromeDiscovery.isValidSeed("MPREb_123"))
        assertTrue(!MonochromeDiscovery.isValidSeed(""))
        assertTrue(!MonochromeDiscovery.isValidSeed("x:has space"))
    }

    @Test
    fun videoIdExtractionAcceptsWatchUrlAndRejectsBrowseIds() {
        assertEquals(
            "dQw4w9WgXcQ",
            InnerTubeXStreamResolver.videoIdFromUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
        assertEquals("dQw4w9WgXcQ", InnerTubeXStreamResolver.videoIdFromUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", InnerTubeXStreamResolver.videoIdFromUrl("dQw4w9WgXcQ"))
        assertNull(InnerTubeXStreamResolver.videoIdFromUrl("https://music.youtube.com/browse/MPREb_123"))
        assertNull(InnerTubeXStreamResolver.videoIdFromUrl("file:///etc/passwd"))
    }

    @Test
    fun mappingJoinsHistoryIntoSeedCandidates() =
        runBlocking {
            dao.recordPlay(TrackEntity("vid1", "Caroline", "Aminé", "https://cdn.example/a.jpg"), 1_000L)
            dao.recordPlay(TrackEntity("vid1", "Caroline", "Aminé", "https://cdn.example/a.jpg"), 2_000L)
            dao.recordPlay(TrackEntity("vid2", "Unmapped", "Artist", ""), 3_000L)
            dao.upsertMapping(
                TrackMappingEntity("x:mono1", "vid1", "Caroline", "Aminé", "USCGH1697037", 0.93, 4_000L),
            )

            val seeds = dao.seedCandidates(5)
            assertEquals(1, seeds.size)
            assertEquals("x:mono1", seeds[0].monochromeId)
            assertEquals("vid1", seeds[0].videoId)
            assertEquals(2, seeds[0].playCount)
            assertEquals(2_000L, seeds[0].lastPlayedAtEpochMs)

            val mapping = dao.mappingForVideoId("vid1")
            assertNotNull(mapping)
            assertEquals("USCGH1697037", mapping!!.isrc)
            assertNull(dao.mappingForVideoId("vid2"))
        }

    @Test
    fun snapshotRoundTripsAsSingleRow() =
        runBlocking {
            assertNull(dao.snapshot())
            dao.upsertSnapshot(
                FeedSnapshotEntity(
                    seedFingerprint = "x:one,x:two",
                    fetchedAtEpochMs = 1_000L,
                    expiresAtEpochMs = 2_000L,
                    payloadJson = """{"home":"{}"}""",
                ),
            )
            dao.upsertSnapshot(
                FeedSnapshotEntity(
                    seedFingerprint = "x:three",
                    fetchedAtEpochMs = 3_000L,
                    expiresAtEpochMs = 4_000L,
                    payloadJson = """{"home":"{\"ok\":true}"}""",
                ),
            )
            val snapshot = dao.snapshot()
            assertNotNull(snapshot)
            assertEquals("x:three", snapshot!!.seedFingerprint)
            assertEquals(FeedSnapshotEntity.SINGLETON_ID, snapshot.id)
        }

    @Test
    fun playHistoryIsUnaffectedByMappingAndSnapshotWrites() =
        runBlocking {
            dao.recordPlay(TrackEntity("vid1", "A", "B", ""), 1_000L)
            dao.upsertMapping(TrackMappingEntity("x:a", "vid1", "A", "B", null, 0.8, 10L))
            dao.upsertSnapshot(
                FeedSnapshotEntity(
                    seedFingerprint = "fp",
                    fetchedAtEpochMs = 1L,
                    expiresAtEpochMs = 2L,
                    payloadJson = "{}",
                ),
            )
            assertEquals(1, dao.playCountFor("vid1"))
            assertEquals(1, dao.mappingCount())
        }
}
