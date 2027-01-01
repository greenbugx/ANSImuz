package com.greenbugx.ansimuz.music

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.music.ArtistReleaseSection
import com.greenbugx.ansimuz.playback.AnsimuzPlaybackController
import com.greenbugx.ansimuz.playback.AnsimuzPlaybackService
import com.greenbugx.ansimuz.playback.PlaybackListener
import com.greenbugx.ansimuz.playback.PlaybackServiceDiagnostics
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Permanent instrumentation tests for [MusicCatalogClient] and native YouTube
 * Music artist, album, and playlist catalog operations.
 *
 * The live end-to-end test accepts explicit IDs:
 * - `-e artist_id ... -e album_id ...` and optionally `-e playlist_id ...`
 * Without the required arguments, the live test is assumption-skipped and
 * reported clearly.
 */
@RunWith(AndroidJUnit4::class)
class MusicCatalogIntegrationTest {
    private val app: AnsimuzApplication
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication

    @After
    fun tearDown() {
        app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
    }

    private fun peakRssKb(): Long =
        try {
            File("/proc/self/status")
                .readLines()
                .firstOrNull { it.startsWith("VmHWM:") }
                ?.replace(Regex("[^0-9]"), "")
                ?.toLongOrNull()
                ?: -1L
        } catch (_: Exception) {
            -1L
        }

    private fun awaitPlayback(
        controller: AnsimuzPlaybackController,
        timeoutMs: Long = 45_000L,
        description: String,
        predicate: (PlaybackSnapshot) -> Boolean,
    ): PlaybackSnapshot {
        val matched = AtomicReference<PlaybackSnapshot?>(null)
        val latch = CountDownLatch(1)
        val listener =
            PlaybackListener { snap ->
                if (predicate(snap) && matched.compareAndSet(null, snap)) {
                    latch.countDown()
                }
            }
        controller.addListener(listener)
        try {
            var current: PlaybackSnapshot? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync { current = controller.snapshot() }
            if (predicate(current!!)) return current
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw AssertionError("Timed out waiting for $description; last=${controller.snapshot()}")
            }
            return matched.get()!!
        } finally {
            controller.removeListener(listener)
        }
    }

    @Test
    fun offlineDecodingValidationPaginationErrorsAndCancellationWork() {
        val artistJson = """{
            "ok":true,"provider":"ytmusic","elapsedMs":10,"normalizationMs":1,
            "artist":{
                "provider":"ytmusic","artistId":"UC1","name":"Artist One",
                "description":"Bio","subscribers":"2M","artworkUrl":"https://img.example.com/a.jpg",
                "sourceUrl":"https://music.youtube.com/channel/UC1",
                "topTracks":[{"provider":"ytmusic","providerId":"v1","title":"Top 1","artists":[{"name":"Artist One","id":"UC1"}],"position":0,"playability":"PLAYABLE","sourceUrl":"https://www.youtube.com/watch?v=v1"}],
                "eps":[{"provider":"ytmusic","albumId":"MPREb_ep1","title":"EP 1","type":"EP","year":"2024"}],
                "epsBrowseId":"MPAD_ep1","epsParams":"pEp1",
                "albums":[{"provider":"ytmusic","albumId":"MPREb_1","title":"Album 1","year":"2024"}],
                "albumsBrowseId":"MPAD_1","albumsParams":"p123","singles":[]
            }
        }"""
        val albumsJson = """{
            "ok":true,"provider":"ytmusic","artistId":"UC1","section":"albums","itemCount":1,
            "items":[{"provider":"ytmusic","albumId":"MPREb_1","title":"Album 1","year":"2024"}]
        }"""
        val epsJson = """{
            "ok":true,"provider":"ytmusic","artistId":"UC1","section":"eps","itemCount":1,
            "items":[{"provider":"ytmusic","albumId":"MPREb_ep1","title":"EP 1","type":"EP","year":"2024"}]
        }"""
        val albumJson = """{
            "ok":true,"provider":"ytmusic","elapsedMs":8,"normalizationMs":1,
            "album":{
                "provider":"ytmusic","albumId":"MPREb_1","title":"Album 1","type":"Album","year":"2024",
                "artists":[{"name":"Artist One","id":"UC1"}],"trackCount":2,"durationMs":300000,
                "tracks":[
                    {"provider":"ytmusic","providerId":"v1","title":"T1","position":0,"trackNumber":1,"playability":"PLAYABLE","sourceUrl":"https://www.youtube.com/watch?v=v1"},
                    {"provider":"ytmusic","title":"Unavailable T2","position":1,"trackNumber":2,"playability":"METADATA_ONLY","unavailableReason":"Unavailable"}
                ]
            }
        }"""
        val playlistPageJson = """{
            "ok":true,"provider":"ytmusic","elapsedMs":12,"normalizationMs":2,
            "playlist":{
                "provider":"ytmusic","playlistId":"PL1","title":"Big Mix","owner":"Curator",
                "trackCount":3,"offset":0,"pageLimit":2,"hasMore":true,"nextOffset":2,
                "tracks":[
                    {"provider":"ytmusic","providerId":"p1","setVideoId":"s1","title":"P1","position":0,"playability":"PLAYABLE","sourceUrl":"https://www.youtube.com/watch?v=p1"},
                    {"provider":"ytmusic","providerId":"p1","setVideoId":"s2","title":"P1","position":1,"playability":"PLAYABLE","sourceUrl":"https://www.youtube.com/watch?v=p1"}
                ]
            }
        }"""

        val client =
            MusicCatalogClient(
                artistInvoker = { CompletableFuture.completedFuture(artistJson) },
                artistAlbumsInvoker = { _, _, _, _, sec ->
                    CompletableFuture.completedFuture(if (sec == "eps") epsJson else albumsJson)
                },
                albumInvoker = { id ->
                    if (id == "BAD_JSON") {
                        CompletableFuture.completedFuture("{invalid")
                    } else if (id ==
                        "NET_ERR"
                    ) {
                        CompletableFuture.completedFuture(
                            """{"ok":false,"errorType":"NetworkError","error":"down https://secret.example.com/tok"}""",
                        )
                    } else {
                        CompletableFuture.completedFuture(albumJson)
                    }
                },
                playlistInvoker = { _, _, _ -> CompletableFuture.completedFuture(playlistPageJson) },
            )

        // Invalid IDs fail locally without invoking backend.
        val badId = client.getArtist("bad/id").get(5L, TimeUnit.SECONDS)
        assertFalse(badId.isSuccess)
        assertEquals(MusicCatalogErrorType.INVALID_ID, badId.error?.errorType)

        // Artist + albums decoding.
        val artist = client.getArtist("UC1").get(5L, TimeUnit.SECONDS)
        assertTrue(artist.isSuccess)
        assertEquals("Artist One", artist.data?.name)
        assertEquals("p123", artist.data?.albumsParams)
        assertEquals("pEp1", artist.data?.epsParams)
        assertEquals(1, artist.data?.eps?.size)
        assertEquals(1, artist.data?.topTracks?.size)

        val releases = client.getArtistAlbums("UC1", 20, "MPAD_1", "p123").get(5L, TimeUnit.SECONDS)
        assertTrue(releases.isSuccess)
        assertEquals(1, releases.data?.itemCount)

        val epReleases =
            client.getArtistAlbums("UC1", 20, "MPAD_ep1", "pEp1", ArtistReleaseSection.EPS).get(5L, TimeUnit.SECONDS)
        assertTrue(epReleases.isSuccess)
        assertEquals(ArtistReleaseSection.EPS, epReleases.data?.section)
        assertEquals(1, epReleases.data?.itemCount)

        // Album decoding + unavailable track preserved.
        val album = client.getAlbum("MPREb_1").get(5L, TimeUnit.SECONDS)
        assertTrue(album.isSuccess)
        val albumData = requireNotNull(album.data)
        assertEquals(2, albumData.tracks.size)
        assertTrue(albumData.tracks[0].isPlayable)
        assertFalse(albumData.tracks[1].isPlayable)

        // Playlist paging + duplicate media entries with distinct queueIds.
        val pl = client.getPlaylist("PL1", limit = 2, offset = 0).get(5L, TimeUnit.SECONDS)
        assertTrue(pl.isSuccess)
        val plData = requireNotNull(pl.data)
        assertTrue(plData.hasMore)
        assertEquals(2, plData.nextOffset)
        val q0 = requireNotNull(plData.tracks[0].toQueueEntry())
        val q1 = requireNotNull(plData.tracks[1].toQueueEntry())
        assertNotEquals(q0.queueId, q1.queueId)
        assertEquals(q0.mediaId, q1.mediaId)

        // Error mapping + redaction.
        val malformed = client.getAlbum("BAD_JSON").get(5L, TimeUnit.SECONDS)
        assertEquals(MusicCatalogErrorType.MALFORMED_RESPONSE, malformed.error?.errorType)
        val netErr = client.getAlbum("NET_ERR").get(5L, TimeUnit.SECONDS)
        assertEquals(MusicCatalogErrorType.NETWORK_ERROR, netErr.error?.errorType)
        assertFalse(netErr.error!!.message.contains("secret.example.com"))

        // Stale cancellation protection.
        val pending = ConcurrentHashMap<String, CompletableFuture<String>>()
        val staleClient =
            MusicCatalogClient(
                artistInvoker = { id -> CompletableFuture<String>().also { pending[id] = it } },
                artistAlbumsInvoker = { _, _, _, _, _ -> CompletableFuture.completedFuture(albumsJson) },
                albumInvoker = { CompletableFuture.completedFuture(albumJson) },
                playlistInvoker = { _, _, _ -> CompletableFuture.completedFuture(playlistPageJson) },
                timeoutMs = 300L,
            )
        val f1 = staleClient.getArtist("UC_OLD")
        val f2 = staleClient.getArtist("UC_NEW")
        pending["UC_NEW"]!!.complete(artistJson)
        assertTrue(f2.get(5L, TimeUnit.SECONDS).isSuccess)
        pending["UC_OLD"]!!.complete(artistJson)
        assertEquals(MusicCatalogErrorType.CANCELLED, f1.get(5L, TimeUnit.SECONDS).error?.errorType)
    }

    @Test
    fun offlineCatalogToQueueReportsSkippedTracksPreservesOrderAndHandlesDisconnect() {
        val client =
            MusicCatalogClient(
                artistInvoker = { CompletableFuture.completedFuture("{}") },
                artistAlbumsInvoker = { _, _, _, _, _ -> CompletableFuture.completedFuture("{}") },
                albumInvoker = { CompletableFuture.completedFuture("{}") },
                playlistInvoker = { _, _, _ -> CompletableFuture.completedFuture("{}") },
            )
        val t0 =
            MusicCatalogTrack(
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = null,
                title = "Unavailable Intro",
                position = 0,
                playability = TrackPlayability.METADATA_ONLY,
                unavailableReason = "Removed",
            )
        val t1 =
            MusicCatalogTrack(
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = "vid1",
                title = "First Playable",
                position = 1,
                playability = TrackPlayability.PLAYABLE,
                sourceUrl = "https://www.youtube.com/watch?v=vid1",
            )
        val t2 =
            MusicCatalogTrack(
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = "vid2",
                title = "Second Playable",
                position = 2,
                playability = TrackPlayability.PLAYABLE,
                sourceUrl = "https://www.youtube.com/watch?v=vid2",
            )
        val album =
            MusicAlbum(
                provider = MusicProvider.YOUTUBE_MUSIC,
                albumId = "MPREb_test",
                title = "Test Album",
                trackCount = 3,
                tracks = listOf(t0, t1, t2),
            )

        val controller = AnsimuzPlaybackController(app)
        try {
            // Unavailable direct play rejected cleanly.
            try {
                client.playCatalogTrack(t0, controller).get(5L, TimeUnit.SECONDS)
                fail("Expected TRACK_UNAVAILABLE")
            } catch (e: ExecutionException) {
                assertEquals(
                    MusicCatalogErrorType.TRACK_UNAVAILABLE,
                    (e.cause as MusicCatalogException).error.errorType,
                )
            }

            // Disconnected add fails cleanly.
            try {
                client.addAlbumToQueue(album, controller).get(5L, TimeUnit.SECONDS)
                fail("Expected IllegalStateException when disconnected")
            } catch (e: ExecutionException) {
                assertTrue(e.cause is IllegalStateException)
            }

            // Connected replace maps startTrackIndex across skipped unavailable track.
            controller.connect().get(10L, TimeUnit.SECONDS)
            val playersBefore = PlaybackServiceDiagnostics.totalPlayersCreated.get()
            val res =
                client
                    .replaceQueueWithAlbum(album, controller, startTrackIndex = 2, autoPlay = false)
                    .get(5L, TimeUnit.SECONDS)
            assertEquals(2, res.addedCount)
            assertEquals(1, res.skippedTracks.size)
            assertEquals("Unavailable Intro", res.skippedTracks.single().title)
            assertEquals(playersBefore, PlaybackServiceDiagnostics.totalPlayersCreated.get())

            val q = controller.queueSnapshot()
            assertEquals(listOf("vid1", "vid2"), q.entries.map { it.mediaId })
            assertEquals(1, q.currentIndex) // original index 2 shifted to 1 after skipping index 0

            // Selecting an unavailable startTrackIndex fails explicitly.
            try {
                client
                    .replaceQueueWithAlbum(album, controller, startTrackIndex = 0, autoPlay = false)
                    .get(5L, TimeUnit.SECONDS)
                fail("Expected TRACK_UNAVAILABLE for unavailable startTrackIndex")
            } catch (e: ExecutionException) {
                assertEquals(
                    MusicCatalogErrorType.TRACK_UNAVAILABLE,
                    (e.cause as MusicCatalogException).error.errorType,
                )
            }

            controller.clearQueue().get(5L, TimeUnit.SECONDS)
        } finally {
            controller.release()
        }
    }

    @Test
    fun liveArtistAlbumPlaylistAndQueuePlaybackDoNotInterruptEachOther() {
        val args = InstrumentationRegistry.getArguments()
        val artistId = args.getString("artist_id")?.trim()
        val albumId = args.getString("album_id")?.trim()
        val playlistId = args.getString("playlist_id")?.trim()

        // IDs must be supplied explicitly: the native catalog backend does not
        // translate a free-text query into provider IDs.
        assumeTrue(
            "Provide -e artist_id and -e album_id (optionally -e playlist_id) for the live catalog test",
            !artistId.isNullOrEmpty() && !albumId.isNullOrEmpty(),
        )

        val catalogClient = MusicCatalogClient(app.musicBackend)

        // Verify non-blocking main-thread call for getArtist.
        val mainElapsed = AtomicLong(-1L)
        val doneNow = AtomicBoolean(true)
        val artistFutRef = arrayOfNulls<CompletableFuture<MusicCatalogResponse<MusicArtist>>>(1)
        val posted = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            val t0 = System.nanoTime()
            val f = catalogClient.getArtist(artistId!!)
            mainElapsed.set((System.nanoTime() - t0) / 1_000_000L)
            doneNow.set(f.isDone)
            artistFutRef[0] = f
            posted.countDown()
        }
        assertTrue(posted.await(5L, TimeUnit.SECONDS))
        assertTrue("getArtist() blocked main thread: ${mainElapsed.get()}ms", mainElapsed.get() < 500L)
        assertFalse(doneNow.get())

        val artistResp = artistFutRef[0]!!.get(30L, TimeUnit.SECONDS)
        assertTrue("getArtist failed: ${artistResp.error}", artistResp.isSuccess)
        val artist = artistResp.data!!
        Log.i(
            BENCH_TAG,
            "artist backendMs=${artistResp.elapsedMs} normMs=${artistResp.normalizationMs} " +
                "name=${artist.name} topTracks=${artist.topTracks.size} albums=${artist.albums.size} " +
                "vmHwmKb=${peakRssKb()}",
        )

        val albumsResp =
            catalogClient
                .getArtistAlbums(
                    artistId = artistId!!,
                    limit = 10,
                    browseId = artist.albumsBrowseId,
                    params = artist.albumsParams,
                ).get(30L, TimeUnit.SECONDS)
        assertTrue("getArtistAlbums failed: ${albumsResp.error}", albumsResp.isSuccess)
        Log.i(
            BENCH_TAG,
            "artistAlbums backendMs=${albumsResp.elapsedMs} normMs=${albumsResp.normalizationMs} " +
                "count=${albumsResp.data!!.itemCount} vmHwmKb=${peakRssKb()}",
        )

        val albumResp = catalogClient.getAlbum(albumId!!).get(30L, TimeUnit.SECONDS)
        assertTrue("getAlbum failed: ${albumResp.error}", albumResp.isSuccess)
        val album = albumResp.data!!
        assertTrue("Expected album tracks", album.tracks.isNotEmpty())
        Log.i(
            BENCH_TAG,
            "album backendMs=${albumResp.elapsedMs} normMs=${albumResp.normalizationMs} " +
                "title=${album.title} trackCount=${album.tracks.size} vmHwmKb=${peakRssKb()}",
        )

        val effectivePlaylistId = playlistId?.takeIf { it.isNotEmpty() } ?: album.audioPlaylistId
        assertNotNull("Expected playlist ID from arg or album.audioPlaylistId", effectivePlaylistId)

        val page1Resp =
            catalogClient
                .getPlaylist(effectivePlaylistId!!, limit = 5, offset = 0)
                .get(30L, TimeUnit.SECONDS)
        assertTrue("getPlaylist page1 failed: ${page1Resp.error}", page1Resp.isSuccess)
        val page1 = page1Resp.data!!
        assertTrue("Expected playlist page 1 tracks", page1.tracks.isNotEmpty())
        Log.i(
            BENCH_TAG,
            "playlistPage1 backendMs=${page1Resp.elapsedMs} normMs=${page1Resp.normalizationMs} " +
                "title=${page1.title} pageLen=${page1.tracks.size} total=${page1.trackCount} " +
                "hasMore=${page1.hasMore} nextOffset=${page1.nextOffset} vmHwmKb=${peakRssKb()}",
        )

        val nextOffset = page1.nextOffset
        if (page1.hasMore && nextOffset != null) {
            val page2Resp =
                catalogClient
                    .getPlaylist(effectivePlaylistId, limit = 5, offset = nextOffset)
                    .get(30L, TimeUnit.SECONDS)
            assertTrue("getPlaylist page2 failed: ${page2Resp.error}", page2Resp.isSuccess)
            val page2 = requireNotNull(page2Resp.data)
            Log.i(
                BENCH_TAG,
                "playlistPage2 backendMs=${page2Resp.elapsedMs} normMs=${page2Resp.normalizationMs} " +
                    "pageLen=${page2.tracks.size} hasMore=${page2.hasMore} " +
                    "vmHwmKb=${peakRssKb()}",
            )
        }

        // Convert playable playlist tracks into the service queue and play the first track.
        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)
            val queueRes =
                catalogClient
                    .replaceQueueWithPlaylist(
                        playlist = page1,
                        controller = controller,
                        startTrackIndex = page1.tracks.indexOfFirst { it.isPlayable },
                        autoPlay = true,
                    ).get(10L, TimeUnit.SECONDS)
            assertTrue("Expected at least one playable playlist track queued", queueRes.addedCount > 0)

            val playing =
                awaitPlayback(controller, timeoutMs = 45_000L, description = "playlist track PLAYING") {
                    it.state == PlaybackState.PLAYING || it.state == PlaybackState.ERROR
                }
            assertEquals("Playlist playback failed: ${playing.lastError}", PlaybackState.PLAYING, playing.state)

            // Confirm catalog retrieval during active playback does not interrupt playback.
            val bgAlbum = catalogClient.getAlbum(albumId).get(30L, TimeUnit.SECONDS)
            assertTrue(bgAlbum.isSuccess)
            var stillPlaying: PlaybackSnapshot? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync { stillPlaying = controller.snapshot() }
            assertEquals(PlaybackState.PLAYING, stillPlaying!!.state)

            controller.clearQueue().get(5L, TimeUnit.SECONDS)
        } finally {
            controller.release()
        }
    }

    companion object {
        private const val BENCH_TAG = "AnsimuzCatalogBench"
    }
}
