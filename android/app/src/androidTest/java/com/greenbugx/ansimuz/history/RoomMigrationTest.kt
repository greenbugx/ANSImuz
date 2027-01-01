package com.greenbugx.ansimuz.history

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchAlbum
import com.greenbugx.ansimuz.music.MusicSearchArtist
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.TrackPlayability
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies that the explicit Room migrations preserve previously recorded
 * listening history and metadata while adding the newer provider-mapping,
 * album-cache, and feed-snapshot tables.
 */
@RunWith(AndroidJUnit4::class)
class RoomMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper =
        MigrationTestHelper(
            instrumentation,
            "com.greenbugx.ansimuz.history.ListeningHistoryDatabase",
        )

    private val context: Context get() = instrumentation.targetContext

    private fun qualified(dbName: String): String = context.getDatabasePath(dbName).absolutePath

    @Test
    fun migration1To3PreservesTrackAndPlayHistory() {
        val dbName = "room-migration-1-3-${System.nanoTime()}.db"
        helper.createDatabase(dbName, 1).apply {
            execSQL(
                "INSERT INTO track (videoId, title, artist, artworkUrl) " +
                    "VALUES ('vid1', 'Song One', 'Artist One', 'https://cdn.example/a.jpg')",
            )
            execSQL("INSERT INTO play (videoId, playedAtEpochMs) VALUES ('vid1', 1000)")
            execSQL("INSERT INTO play (videoId, playedAtEpochMs) VALUES ('vid1', 2000)")
            close()
        }

        val migrated =
            helper.runMigrationsAndValidate(
                dbName,
                3,
                true,
                ListeningHistoryDatabase.MIGRATION_1_2,
                ListeningHistoryDatabase.MIGRATION_2_3,
            )
        migrated.query("SELECT title, artist FROM track WHERE videoId = 'vid1'").use { cursor ->
            assertTrue("Track row must survive migrations", cursor.moveToFirst())
            assertEquals("Song One", cursor.getString(0))
            assertEquals("Artist One", cursor.getString(1))
        }
        migrated.query("SELECT COUNT(*) FROM play WHERE videoId = 'vid1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(2, cursor.getInt(0))
        }
        migrated.query("SELECT COUNT(*) FROM track_mapping").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        migrated.close()

        val room =
            Room
                .databaseBuilder(context, ListeningHistoryDatabase::class.java, dbName)
                .addMigrations(
                    ListeningHistoryDatabase.MIGRATION_1_2,
                    ListeningHistoryDatabase.MIGRATION_2_3,
                    ListeningHistoryDatabase.MIGRATION_3_4,
                    ListeningHistoryDatabase.MIGRATION_4_5,
                    ListeningHistoryDatabase.MIGRATION_5_6,
                ).build()
        try {
            val dao = room.listeningHistoryDao()
            runBlocking {
                val plays = dao.allPlays()
                assertEquals(2, plays.size)
                assertTrue(plays.all { it.videoId == "vid1" })
                val track = dao.trackFor("vid1")
                assertNotNull(track)
                assertEquals("Song One", track!!.title)
                assertTrue(dao.seedCandidates(5).isEmpty())
            }
        } finally {
            room.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration2To3PreservesMappingsAndSnapshotAndAddsAlbumTables() {
        val dbName = "room-migration-2-3-${System.nanoTime()}.db"
        helper.createDatabase(dbName, 2).apply {
            execSQL(
                "INSERT INTO track (videoId, title, artist, artworkUrl) " +
                    "VALUES ('vid1', 'Song One', 'Artist One', '')",
            )
            execSQL("INSERT INTO play (videoId, playedAtEpochMs) VALUES ('vid1', 5000)")
            execSQL(
                "INSERT INTO track_mapping " +
                    "(monochromeId, videoId, title, artist, isrc, score, matchedAtEpochMs) " +
                    "VALUES ('x:mono1', 'vid1', 'Song One', 'Artist One', 'USABC1234567', 0.94, 4000)",
            )
            execSQL(
                "INSERT INTO feed_snapshot " +
                    "(id, seedFingerprint, fetchedAtEpochMs, expiresAtEpochMs, payloadJson) " +
                    "VALUES (1, 'm:x:mono1', 4000, 5000, '{}')",
            )
            close()
        }

        val migrated =
            helper.runMigrationsAndValidate(
                dbName,
                3,
                true,
                ListeningHistoryDatabase.MIGRATION_2_3,
            )
        migrated
            .query(
                "SELECT videoId, isrc FROM track_mapping WHERE monochromeId = 'x:mono1'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("vid1", cursor.getString(0))
                assertEquals("USABC1234567", cursor.getString(1))
            }
        migrated
            .query(
                "SELECT seedFingerprint FROM feed_snapshot WHERE id = 1",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("m:x:mono1", cursor.getString(0))
            }
        migrated.query("SELECT COUNT(*) FROM play WHERE videoId = 'vid1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        migrated.query("SELECT COUNT(*) FROM album_mapping").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        migrated.query("SELECT COUNT(*) FROM album_cache").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        migrated.query("SELECT COUNT(*) FROM monochrome_album").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        migrated.close()

        val room =
            Room
                .databaseBuilder(context, ListeningHistoryDatabase::class.java, dbName)
                .addMigrations(
                    ListeningHistoryDatabase.MIGRATION_1_2,
                    ListeningHistoryDatabase.MIGRATION_2_3,
                    ListeningHistoryDatabase.MIGRATION_3_4,
                    ListeningHistoryDatabase.MIGRATION_4_5,
                    ListeningHistoryDatabase.MIGRATION_5_6,
                ).build()
        try {
            val dao = room.listeningHistoryDao()
            runBlocking {
                val seeds = dao.seedCandidates(5)
                assertEquals(1, seeds.size)
                assertEquals("x:mono1", seeds.single().monochromeId)
                assertEquals("vid1", seeds.single().videoId)
                assertEquals("m:x:mono1", dao.snapshot()?.seedFingerprint)
                assertEquals(1, dao.playCountFor("vid1"))
            }
        } finally {
            room.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun roomHomeFeedStoreRoundTripsSnapshotsMappingsAndAlbumCache() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, ListeningHistoryDatabase::class.java).build()
            try {
                val dao = db.listeningHistoryDao()
                val store = RoomHomeFeedStore(dao)

                assertNull(store.snapshot())
                store.upsertSnapshot(
                    FeedSnapshotEntity(
                        seedFingerprint = "m:x:seed",
                        fetchedAtEpochMs = 10_000L,
                        expiresAtEpochMs = 20_000L,
                        payloadJson = """{"home":"{}"}""",
                    ),
                )
                assertEquals("m:x:seed", store.snapshot()?.seedFingerprint)
                assertEquals(20_000L, store.snapshot()?.expiresAtEpochMs)

                store.upsertMapping(
                    TrackMappingEntity(
                        monochromeId = "x:track",
                        videoId = "ytVid000001",
                        title = "Track",
                        artist = "Artist",
                        isrc = "USABC1234567",
                        score = 0.93,
                        matchedAtEpochMs = 11_000L,
                    ),
                )
                assertEquals("ytVid000001", store.mappingForMonochromeId("x:track")?.videoId)
                store.upsertMonochromeAlbum(
                    MonochromeAlbumEntity(
                        monochromeId = "x:album",
                        title = "Album",
                        artist = "Artist",
                        artworkUrl = "https://cdn.example/a.jpg",
                        trackCount = 12,
                        releaseDate = "2024-01-01",
                        releaseType = "Album",
                        discoveredAtEpochMs = 12_000L,
                    ),
                )
                assertEquals(12, store.monochromeAlbum("x:album")?.trackCount)

                store.upsertAlbumMapping(
                    AlbumMappingEntity(
                        monochromeId = "x:album",
                        albumId = "MPREb_album",
                        title = "Album",
                        artist = "Artist",
                        score = 0.95,
                        matchedAtEpochMs = 13_000L,
                    ),
                )
                assertEquals("MPREb_album", store.albumMappingForMonochromeId("x:album")?.albumId)

                assertNull(store.albumCache("MPREb_album"))
                store.upsertAlbumCache(
                    AlbumCacheEntity(
                        albumId = "MPREb_album",
                        payloadJson = """{"ok":true,"album":{"albumId":"MPREb_album"}}""",
                        fetchedAtEpochMs = 14_000L,
                        expiresAtEpochMs = 15_000L,
                    ),
                )
                assertEquals(15_000L, store.albumCache("MPREb_album")?.expiresAtEpochMs)

                dao.recordPlay(TrackEntity("ytVid000001", "Track", "Artist", ""), 16_000L)
                val seeds = store.seedCandidates(5)
                assertEquals(1, seeds.size)
                assertEquals("x:track", seeds.single().monochromeId)
                assertEquals(listOf("ytVid000001"), store.recentlyPlayed(5).map { it.videoId })
            } finally {
                db.close()
            }
        }

    @Test
    fun migration3To4PreservesDataAndAddsLibraryTables() {
        val dbName = "room-migration-3-4-${System.nanoTime()}.db"
        helper.createDatabase(dbName, 3).apply {
            execSQL(
                "INSERT INTO track (videoId, title, artist, artworkUrl) " +
                    "VALUES ('vid1', 'Song One', 'Artist One', 'https://cdn.example/a.jpg')",
            )
            execSQL("INSERT INTO play (videoId, playedAtEpochMs) VALUES ('vid1', 7000)")
            close()
        }

        val migrated =
            helper.runMigrationsAndValidate(
                dbName,
                4,
                true,
                ListeningHistoryDatabase.MIGRATION_3_4,
            )
        migrated.query("SELECT title FROM track WHERE videoId = 'vid1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Song One", cursor.getString(0))
        }
        for (table in listOf(
            "liked_song",
            "custom_playlist",
            "custom_playlist_track",
            "liked_album",
            "liked_playlist",
        )) {
            migrated.query("SELECT COUNT(*) FROM $table").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
        migrated.close()

        val room =
            Room
                .databaseBuilder(context, ListeningHistoryDatabase::class.java, dbName)
                .addMigrations(
                    ListeningHistoryDatabase.MIGRATION_1_2,
                    ListeningHistoryDatabase.MIGRATION_2_3,
                    ListeningHistoryDatabase.MIGRATION_3_4,
                    ListeningHistoryDatabase.MIGRATION_4_5,
                    ListeningHistoryDatabase.MIGRATION_5_6,
                ).build()
        try {
            val dao = room.listeningHistoryDao()
            runBlocking {
                assertEquals(1, dao.playCountFor("vid1"))
                dao.upsertCustomPlaylist(
                    CustomPlaylistEntity(
                        playlistId = "custom:1",
                        name = "Favorites",
                        customCoverPath = null,
                        gradientIndex = 2,
                        createdAtEpochMs = 8000L,
                        updatedAtEpochMs = 8000L,
                    ),
                )
                assertTrue(
                    dao.addTrackToCustomPlaylist(
                        CustomPlaylistTrackEntity(
                            playlistId = "custom:1",
                            trackKey = "vid1",
                            videoId = "vid1",
                            title = "Song One",
                            artist = "Artist One",
                            album = null,
                            artworkUrl = "https://cdn.example/a.jpg",
                            sourceUrl = "https://www.youtube.com/watch?v=vid1",
                            durationMs = 180_000L,
                            position = 0,
                            addedAtEpochMs = 8000L,
                        ),
                        nowMs = 8000L,
                    ),
                )
            }
        } finally {
            room.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration4To5PreservesLibraryAndAddsSearchHistoryTable() {
        val dbName = "room-migration-4-5-${System.nanoTime()}.db"
        helper.createDatabase(dbName, 4).apply {
            execSQL(
                "INSERT INTO track (videoId, title, artist, artworkUrl) " +
                    "VALUES ('vid4', 'Song Four', 'Artist Four', 'https://cdn.example/4.jpg')",
            )
            execSQL("INSERT INTO play (videoId, playedAtEpochMs) VALUES ('vid4', 9000)")
            execSQL(
                "INSERT INTO liked_song " +
                    "(trackKey, videoId, title, artist, album, artworkUrl, sourceUrl, durationMs, likedAtEpochMs) " +
                    "VALUES ('vid4', 'vid4', 'Song Four', 'Artist Four', 'Album Four', 'https://cdn.example/4.jpg', " +
                    "'https://www.youtube.com/watch?v=vid4', 180000, 9000)",
            )
            close()
        }

        val migrated =
            helper.runMigrationsAndValidate(
                dbName,
                5,
                true,
                ListeningHistoryDatabase.MIGRATION_4_5,
            )
        migrated.query("SELECT title FROM liked_song WHERE trackKey = 'vid4'").use { cursor ->
            assertTrue("Existing v4 liked_song row must survive migration", cursor.moveToFirst())
            assertEquals("Song Four", cursor.getString(0))
        }
        migrated.query("SELECT COUNT(*) FROM search_history").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        migrated.close()

        val room =
            Room
                .databaseBuilder(context, ListeningHistoryDatabase::class.java, dbName)
                .addMigrations(
                    ListeningHistoryDatabase.MIGRATION_1_2,
                    ListeningHistoryDatabase.MIGRATION_2_3,
                    ListeningHistoryDatabase.MIGRATION_3_4,
                    ListeningHistoryDatabase.MIGRATION_4_5,
                    ListeningHistoryDatabase.MIGRATION_5_6,
                ).build()
        try {
            val dao = room.listeningHistoryDao()
            runBlocking {
                assertEquals(1, dao.playCountFor("vid4"))
                val store = RoomSearchHistoryStore(dao)
                var ts = 1_000L
                val repo = SearchHistoryRepository(store = store, clock = { ts++ })
                assertTrue(
                    repo.recordTrackSelection(
                        MusicSearchResult(
                            providerId = "vid4",
                            provider = MusicProvider.YOUTUBE_MUSIC,
                            title = "Song Four",
                            artists = listOf("Artist Four"),
                            artworkUrl = "https://cdn.example/4.jpg",
                            sourceUrl = "https://www.youtube.com/watch?v=vid4",
                            playability = TrackPlayability.PLAYABLE,
                        ),
                    ),
                )
                assertEquals(listOf("vid4"), repo.recentTracksSnapshot().map { it.providerId })
            }
        } finally {
            room.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration5To6PreservesListeningHistoryAndAddsTasteTables() {
        val dbName = "room-migration-5-6-${System.nanoTime()}.db"
        helper.createDatabase(dbName, 5).apply {
            execSQL(
                "INSERT INTO track (videoId, title, artist, artworkUrl) " +
                    "VALUES ('vid5', 'Song Five', 'Artist Five', 'https://cdn.example/5.jpg')",
            )
            execSQL("INSERT INTO play (videoId, playedAtEpochMs) VALUES ('vid5', 5000)")
            execSQL(
                "INSERT INTO search_history " +
                    "(historyKey, mediaType, provider, entityId, title, artistsJson, album, " +
                    "durationMs, artworkUrl, sourceUrl, selectedAtEpochMs, selectionSeq) " +
                    "VALUES ('song:ytmusic:vid5', 'SONG', 'ytmusic', 'vid5', 'Song Five', " +
                    "'[\"Artist Five\"]', NULL, NULL, NULL, NULL, 5000, 1)",
            )
            close()
        }

        val migrated =
            helper.runMigrationsAndValidate(
                dbName,
                6,
                true,
                ListeningHistoryDatabase.MIGRATION_5_6,
            )
        migrated.query("SELECT title FROM track WHERE videoId = 'vid5'").use { cursor ->
            assertTrue("Existing v5 track must survive migration", cursor.moveToFirst())
            assertEquals("Song Five", cursor.getString(0))
        }
        migrated.query("SELECT COUNT(*) FROM play WHERE videoId = 'vid5'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        migrated.query("SELECT COUNT(*) FROM search_history").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        for (table in listOf(
            "taste_genre",
            "taste_mood",
            "taste_artist",
            "taste_picker_cache",
        )) {
            migrated.query("SELECT COUNT(*) FROM $table").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
        migrated.close()

        val room =
            Room
                .databaseBuilder(context, ListeningHistoryDatabase::class.java, dbName)
                .addMigrations(
                    ListeningHistoryDatabase.MIGRATION_1_2,
                    ListeningHistoryDatabase.MIGRATION_2_3,
                    ListeningHistoryDatabase.MIGRATION_3_4,
                    ListeningHistoryDatabase.MIGRATION_4_5,
                    ListeningHistoryDatabase.MIGRATION_5_6,
                ).build()
        try {
            val dao = room.listeningHistoryDao()
            runBlocking {
                assertEquals(1, dao.playCountFor("vid5"))
                assertTrue(dao.tasteGenresSnapshot().isEmpty())
                assertTrue(dao.tasteMoodsSnapshot().isEmpty())
                assertTrue(dao.tasteArtistsSnapshot().isEmpty())
                assertNull(dao.tastePickerCache("categories"))
                dao.replaceTasteSelection(
                    genres =
                        listOf(
                            TasteGenreEntity(
                                id = "genre:pop",
                                displayName = "Pop",
                                addedAtEpochMs = 6_000L,
                                source = "onboarding",
                                categoryId = "FEmusic_moods_and_genres_category",
                                browseParams = "ggMPOg1u_pop",
                            ),
                        ),
                    moods =
                        listOf(
                            TasteMoodEntity(
                                id = "mood:chill",
                                displayName = "Chill",
                                addedAtEpochMs = 6_001L,
                                source = "onboarding",
                                categoryId = "FEmusic_moods_and_genres_category",
                                browseParams = "ggMPOg1u_chill",
                            ),
                        ),
                    artists =
                        listOf(
                            TasteArtistEntity(
                                id = "artist:UC123",
                                displayName = "Artist Five",
                                addedAtEpochMs = 6_002L,
                                source = "onboarding",
                                channelId = "UC123",
                                artworkUrl = "https://cdn.example/5.jpg",
                            ),
                        ),
                )
                assertEquals("Pop", dao.tasteGenresSnapshot().single().displayName)
                assertEquals("Chill", dao.tasteMoodsSnapshot().single().displayName)
                assertEquals("UC123", dao.tasteArtistsSnapshot().single().channelId)
            }
        } finally {
            room.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun roomSearchHistoryStoreDeduplicatesCapsAt25DeletesAndSurvivesReopen() {
        val dbName = "room-search-history-${System.nanoTime()}.db"
        var ts = 10_000L

        fun openDb(): ListeningHistoryDatabase =
            Room
                .databaseBuilder(context, ListeningHistoryDatabase::class.java, dbName)
                .addMigrations(
                    ListeningHistoryDatabase.MIGRATION_1_2,
                    ListeningHistoryDatabase.MIGRATION_2_3,
                    ListeningHistoryDatabase.MIGRATION_3_4,
                    ListeningHistoryDatabase.MIGRATION_4_5,
                    ListeningHistoryDatabase.MIGRATION_5_6,
                ).build()

        val firstDb = openDb()
        try {
            val repo1 =
                SearchHistoryRepository(
                    store = RoomSearchHistoryStore(firstDb.listeningHistoryDao()),
                    clock = { ts++ },
                )
            runBlocking {
                for (i in 1..26) {
                    assertTrue(
                        repo1.recordTrackSelection(
                            MusicSearchResult(
                                providerId = "yt$i",
                                provider = MusicProvider.YOUTUBE_MUSIC,
                                title = "Track $i",
                                artists = listOf("Artist $i"),
                                sourceUrl = "https://www.youtube.com/watch?v=yt$i",
                                playability = TrackPlayability.PLAYABLE,
                            ),
                        ),
                    )
                }
                val itemsAfterInsert = repo1.recentTracksSnapshot()
                assertEquals(25, itemsAfterInsert.size)
                assertEquals("yt26", itemsAfterInsert.first().providerId)
                assertEquals("yt2", itemsAfterInsert.last().providerId)

                // Re-selecting yt10 moves it to top without changing size, then deleting yt25 removes only yt25.
                assertTrue(
                    repo1.recordTrackSelection(
                        MusicSearchResult(
                            providerId = "yt10",
                            provider = MusicProvider.YOUTUBE_MUSIC,
                            title = "Track 10",
                            artists = listOf("Artist 10"),
                            sourceUrl = "https://www.youtube.com/watch?v=yt10",
                            playability = TrackPlayability.PLAYABLE,
                        ),
                    ),
                )
                repo1.removeEntry("song:ytmusic:yt25")
                assertTrue(
                    repo1.recordArtistSelection(
                        MusicSearchArtist(
                            artistId = "UC_room_artist",
                            name = "Room Artist",
                            description = "1M monthly listeners",
                        ),
                    ),
                )
                assertTrue(
                    repo1.recordAlbumSelection(
                        MusicSearchAlbum(
                            albumId = "MPREb_room_ep",
                            title = "Room EP",
                            releaseType = "EP",
                            artists = listOf("Room Artist"),
                            year = "2024",
                        ),
                    ),
                )
            }
        } finally {
            firstDb.close()
        }

        val reopenedDb = openDb()
        try {
            val repo2 =
                SearchHistoryRepository(
                    store = RoomSearchHistoryStore(reopenedDb.listeningHistoryDao()),
                )
            runBlocking {
                val restored = repo2.recentEntriesSnapshot()
                assertEquals(25, restored.size)
                assertEquals("ep:ytmusic:MPREb_room_ep", restored[0].historyKey)
                assertEquals("artist:ytmusic:UC_room_artist", restored[1].historyKey)
                assertEquals("EP • Room Artist • 2024", restored[0].toMusicSearchAlbum()?.descriptionDisplay)
                assertEquals("1M monthly listeners", restored[1].toMusicSearchArtist()?.description)
                assertEquals("yt10", restored[2].providerId)
                assertTrue(restored.none { it.providerId == "yt25" })
                assertTrue(restored.none { it.providerId == "yt1" })
            }
        } finally {
            reopenedDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
