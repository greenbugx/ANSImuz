package com.greenbugx.ansimuz.music

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.playback.AnsimuzPlaybackController
import com.greenbugx.ansimuz.playback.AnsimuzPlaybackService
import com.greenbugx.ansimuz.playback.PlaybackServiceDiagnostics
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 * Permanent Android instrumentation tests for [MusicSearchClient], the native
 * [MusicBackendClient] search envelope, provider playability rules,
 * stale-response protection, and integration with [AnsimuzPlaybackController].
 *
 * Live YouTube Music search and Spotify unsupported-provider checks run only
 * when supplied with:
 * `-e search_query "never gonna give you up"`
 * Without `search_query`, they are assumption-skipped and must be reported as
 * unverified rather than passed.
 */
@RunWith(AndroidJUnit4::class)
class MusicSearchIntegrationTest {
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
        timeoutMs: Long = 35_000L,
        description: String,
        predicate: (PlaybackSnapshot) -> Boolean,
    ): PlaybackSnapshot {
        val matched = AtomicReference<PlaybackSnapshot?>(null)
        val latch = CountDownLatch(1)
        val listener =
            com.greenbugx.ansimuz.playback.PlaybackListener { snap ->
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
    fun validationEmptyResultsMalformedJsonAndErrorMappingWorkOffline() {
        val nextJson = AtomicReference("")
        val client =
            MusicSearchClient(rawSearchInvoker = { _, _, _ ->
                CompletableFuture.completedFuture(nextJson.get())
            })

        // Empty query returns structured EMPTY_QUERY without calling backend.
        val emptyResp = client.searchTracks("   ").get(5L, TimeUnit.SECONDS)
        assertFalse(emptyResp.isSuccess)
        assertEquals(MusicSearchErrorType.EMPTY_QUERY, emptyResp.error?.errorType)

        // Invalid limit returns INVALID_QUERY.
        val badLimit = client.searchTracks("song", limit = 100).get(5L, TimeUnit.SECONDS)
        assertFalse(badLimit.isSuccess)
        assertEquals(MusicSearchErrorType.INVALID_QUERY, badLimit.error?.errorType)

        // Empty result list is a valid success, not an error.
        nextJson.set(
            """{"ok":true,"query":"nope","provider":"ytmusic","results":[],"resultCount":0,"elapsedMs":""" +
                """12,"normalizationMs":1}""",
        )
        val zeroResp = client.searchTracks("nope").get(5L, TimeUnit.SECONDS)
        assertTrue(zeroResp.isSuccess)
        assertEquals(0, zeroResp.resultCount)
        assertTrue(zeroResp.results.isEmpty())

        // Malformed JSON -> MALFORMED_RESPONSE.
        nextJson.set("{not json")
        val badJson = client.searchTracks("song").get(5L, TimeUnit.SECONDS)
        assertFalse(badJson.isSuccess)
        assertEquals(MusicSearchErrorType.MALFORMED_RESPONSE, badJson.error?.errorType)

        // Backend error mapping & URL redaction.
        nextJson.set("""{"ok":false,"errorType":"NetworkError","error":"Failed https://secret.example.com/tok"}""")
        val netErr = client.searchTracks("song").get(5L, TimeUnit.SECONDS)
        assertFalse(netErr.isSuccess)
        assertEquals(MusicSearchErrorType.NETWORK_ERROR, netErr.error?.errorType)
        assertFalse(netErr.error!!.message.contains("secret.example.com"))

        // Defense in depth: Spotify results are forced METADATA_ONLY even if JSON claims PLAYABLE.
        nextJson.set(
            """{"ok":true,"query":"song","provider":"spotify","resultCount":1,"results":[""" +
                """{"providerId":"sp1","provider":"spotify","title":"Sp Track","artists":["A"],""" +
                """"sourceUrl":"https://open.spotify.com/track/sp1","playability":"PLAYABLE"}]}""",
        )
        val spResp = client.searchTracks("song", MusicProvider.SPOTIFY).get(5L, TimeUnit.SECONDS)
        assertTrue(spResp.isSuccess)
        assertEquals(TrackPlayability.METADATA_ONLY, spResp.results.single().playability)
        assertFalse(spResp.results.single().isPlayable)
        assertNull(spResp.results.single().toQueueEntry())

        // Unified search parses Artists and Albums/EP's while dropping Singles.
        nextJson.set(
            """{"ok":true,"query":"sza","provider":"ytmusic",""" +
                """"results":[{"providerId":"v1","provider":"ytmusic","title":"Snooze","artists":["SZA"],""" +
                """"sourceUrl":"https://www.youtube.com/watch?v=v1","playability":"PLAYABLE"}],""" +
                """"artists":[{"artistId":"UC_sza","name":"SZA","description":"9.85 crore monthly listeners",""" +
                """"artworkUrl":"https://img.example/sza.jpg"}],""" +
                """"albums":[{"albumId":"MPREb_saturn","title":"Saturn","releaseType":"EP",""" +
                """"artists":["SZA"],"year":"2024","artworkUrl":"https://img.example/saturn.jpg"},""" +
                """{"albumId":"MPREb_sos","title":"SOS","releaseType":"Album",""" +
                """"artists":["SZA"],"year":"2022"},""" +
                """{"albumId":"MPREb_drop","title":"Solo Cut","releaseType":"Single","artists":["SZA"]}]}""",
        )
        val unified = client.searchTracks("sza", MusicProvider.YOUTUBE_MUSIC).get(5L, TimeUnit.SECONDS)
        assertTrue(unified.isSuccess)
        assertEquals(1, unified.artistResults.size)
        assertEquals("9.85 crore monthly listeners", unified.artistResults.single().description)
        assertEquals(2, unified.albumResults.size)
        assertEquals("EP • SZA • 2024", unified.albumResults[0].descriptionDisplay)
        assertEquals("Album • SZA • 2022", unified.albumResults[1].descriptionDisplay)
        assertEquals(
            listOf("artist:UC_sza", "song:ytmusic:v1:SZA", "album:MPREb_saturn", "album:MPREb_sos"),
            unified.mixedResults.map { it.stableKey },
        )

        // Explicit server-ranked "items" array preserves exact order and rejects Spotify playback.
        nextJson.set(
            """{"ok":true,"query":"sos sza","provider":"spotify",""" +
                """"results":[{"providerId":"sp2","provider":"spotify","title":"Kill Bill","artists":["SZA"],""" +
                """"sourceUrl":"https://open.spotify.com/track/sp2","playability":"PLAYABLE"}],""" +
                """"items":[""" +
                """{"kind":"album","albumId":"MPREb_sos","title":"SOS",""" +
                """"releaseType":"Album","artists":["SZA"],"year":"2022"},""" +
                """{"kind":"song","providerId":"sp2","provider":"spotify","title":"Kill Bill","artists":["SZA"],""" +
                """"sourceUrl":"https://open.spotify.com/track/sp2","playability":"PLAYABLE"}]}""",
        )
        val rankedSpotify = client.searchTracks("sos sza", MusicProvider.SPOTIFY).get(5L, TimeUnit.SECONDS)
        assertTrue(rankedSpotify.isSuccess)
        assertEquals(2, rankedSpotify.mixedResults.size)
        assertTrue(rankedSpotify.mixedResults[0] is MusicSearchFeedItem.Album)
        val mixedSong = rankedSpotify.mixedResults[1] as MusicSearchFeedItem.Song
        assertEquals(TrackPlayability.METADATA_ONLY, mixedSong.song.playability)
    }

    @Test
    fun staleResponseCancellationAndTimeoutProtectNewerSearch() {
        val pending = ConcurrentHashMap<String, CompletableFuture<String>>()
        val client =
            MusicSearchClient(
                rawSearchInvoker = { query, _, _ ->
                    CompletableFuture<String>().also { pending[query] = it }
                },
                timeoutMs = 300L,
            )
        val observed = AtomicReference<MusicSearchResponse?>(null)
        client.addListener { observed.set(it) }

        val futureA = client.searchTracks("queryA")
        val futureB = client.searchTracks("queryB")

        // Complete B first -> listener & latestResponse reflect B.
        pending["queryB"]!!.complete(
            """{"ok":true,"query":"queryB","provider":"ytmusic","results":[],"resultCount":0}""",
        )
        val respB = futureB.get(5L, TimeUnit.SECONDS)
        assertTrue(respB.isSuccess)
        assertEquals("queryB", client.latestResponse()?.query)

        // Late failure from A must NOT erase B.
        pending["queryA"]!!.complete("""{"ok":false,"errorType":"NetworkError","error":"late failure"}""")
        val respA = futureA.get(5L, TimeUnit.SECONDS)
        assertEquals(MusicSearchErrorType.CANCELLED, respA.error?.errorType)
        assertEquals("queryB", client.latestResponse()?.query)
        assertEquals("queryB", observed.get()?.query)

        // Timeout check.
        val futureSlow = client.searchTracks("slowQuery")
        val slowResp = futureSlow.get(5L, TimeUnit.SECONDS)
        assertFalse(slowResp.isSuccess)
        assertEquals(MusicSearchErrorType.TIMEOUT, slowResp.error?.errorType)

        // Manual cancel.
        val futureCancel = client.searchTracks("cancelMe")
        client.cancelActiveSearch()
        val cancelResp = futureCancel.get(5L, TimeUnit.SECONDS)
        assertEquals(MusicSearchErrorType.CANCELLED, cancelResp.error?.errorType)
    }

    @Test
    fun queueIntegrationAcceptsPlayableAndRejectsMetadataOnlyAndDisconnected() {
        val client = MusicSearchClient(rawSearchInvoker = { _, _, _ -> CompletableFuture.completedFuture("{}") })
        val playable =
            MusicSearchResult(
                providerId = "vid1",
                provider = MusicProvider.YOUTUBE_MUSIC,
                title = "Playable Song",
                artists = listOf("Artist A"),
                album = "Album A",
                durationMs = 180_000L,
                artworkUrl = "https://img.example.com/art.jpg",
                sourceUrl = "https://www.youtube.com/watch?v=vid1",
                playability = TrackPlayability.PLAYABLE,
            )
        val metadataOnly =
            MusicSearchResult(
                providerId = "sp1",
                provider = MusicProvider.SPOTIFY,
                title = "Spotify Only",
                artists = listOf("Artist B"),
                sourceUrl = "https://open.spotify.com/track/sp1",
                playability = TrackPlayability.METADATA_ONLY,
            )

        val q1 = playable.toQueueEntry()!!
        val q2 = playable.toQueueEntry()!!
        assertNotEquals("Distinct queueIds required", q1.queueId, q2.queueId)
        assertEquals("vid1", q1.mediaId)
        assertEquals("https://www.youtube.com/watch?v=vid1", q1.sourceUrl)
        assertNull(metadataOnly.toQueueEntry())

        val controller = AnsimuzPlaybackController(app)
        try {
            // Metadata-only rejection before even needing a connection.
            try {
                client.playSearchResult(metadataOnly, controller).get(5L, TimeUnit.SECONDS)
                fail("Expected NOT_PLAYABLE error for metadata-only result")
            } catch (e: ExecutionException) {
                val err = e.cause as MusicSearchException
                assertEquals(MusicSearchErrorType.NOT_PLAYABLE, err.error.errorType)
            }
            try {
                client.addPlayableResultsToQueue(listOf(metadataOnly), controller).get(5L, TimeUnit.SECONDS)
                fail("Expected NOT_PLAYABLE error for all-metadata-only batch")
            } catch (e: ExecutionException) {
                val err = e.cause as MusicSearchException
                assertEquals(MusicSearchErrorType.NOT_PLAYABLE, err.error.errorType)
            }

            // Disconnected queue submission fails cleanly.
            try {
                client.addSearchResultToQueue(playable, controller).get(5L, TimeUnit.SECONDS)
                fail("Expected IllegalStateException when controller is disconnected")
            } catch (e: ExecutionException) {
                assertTrue(e.cause is IllegalStateException)
            }

            // Connected queue submission adds only playable results without creating another ExoPlayer.
            controller.connect().get(10L, TimeUnit.SECONDS)
            val playerCountBefore = PlaybackServiceDiagnostics.totalPlayersCreated.get()
            val added =
                client
                    .addPlayableResultsToQueue(listOf(playable, metadataOnly), controller)
                    .get(5L, TimeUnit.SECONDS)
            assertEquals(1, added)
            assertEquals(playerCountBefore, PlaybackServiceDiagnostics.totalPlayersCreated.get())
            assertEquals(1, controller.queueSnapshot().entries.size)
            assertEquals(
                "vid1",
                controller
                    .queueSnapshot()
                    .entries
                    .single()
                    .mediaId,
            )
            controller.clearQueue().get(5L, TimeUnit.SECONDS)
        } finally {
            controller.release()
        }
    }

    @Test
    fun liveYouTubeMusicSearchFindsTrackAndPlaysThroughExistingServiceQueue() {
        val query = InstrumentationRegistry.getArguments().getString("search_query")?.trim()
        assumeTrue(
            "Provide -e search_query \"...\" to verify live YouTube Music search and playback",
            !query.isNullOrEmpty(),
        )

        val searchClient = MusicSearchClient(app.musicBackend)

        // Verify search never blocks the main thread.
        val mainElapsedMs = AtomicLong(-1L)
        val doneImmediately = AtomicBoolean(true)
        val futureRef = arrayOfNulls<CompletableFuture<MusicSearchResponse>>(1)
        val posted = CountDownLatch(1)
        val tFirst = System.nanoTime()
        Handler(Looper.getMainLooper()).post {
            val t0 = System.nanoTime()
            val f = searchClient.searchTracks(query!!, MusicProvider.YOUTUBE_MUSIC, limit = 5)
            mainElapsedMs.set((System.nanoTime() - t0) / 1_000_000L)
            doneImmediately.set(f.isDone)
            futureRef[0] = f
            posted.countDown()
        }
        assertTrue(posted.await(5L, TimeUnit.SECONDS))
        assertTrue("searchTracks() blocked main thread: ${mainElapsedMs.get()}ms", mainElapsedMs.get() < 500L)
        assertFalse(doneImmediately.get())

        val first = futureRef[0]!!.get(25L, TimeUnit.SECONDS)
        val firstWallMs = (System.nanoTime() - tFirst) / 1_000_000L
        assertTrue("YT Music search failed: ${first.error}", first.isSuccess)
        assertTrue("Expected non-empty YT Music results for '$query'", first.results.isNotEmpty())
        val playable = first.results.firstOrNull { it.isPlayable }
        assertNotNull("Expected at least one PLAYABLE YT Music result", playable)
        Log.i(
            BENCH_TAG,
            "ytmusic#1 wallMs=${firstWallMs}ms backendMs=${first.elapsedMs} normMs=${first.normalizationMs} " +
                "count=${first.resultCount} first=$playable vmHwmKb=${peakRssKb()}",
        )

        // Second search measures warm latency.
        val tSecond = System.nanoTime()
        val second =
            searchClient
                .searchTracks(query!!, MusicProvider.YOUTUBE_MUSIC, limit = 5)
                .get(25L, TimeUnit.SECONDS)
        val secondWallMs = (System.nanoTime() - tSecond) / 1_000_000L
        assertTrue("Second YT Music search failed: ${second.error}", second.isSuccess)
        Log.i(
            BENCH_TAG,
            "ytmusic#2 wallMs=${secondWallMs}ms backendMs=${second.elapsedMs} normMs=${second.normalizationMs} " +
                "count=${second.resultCount} vmHwmKb=${peakRssKb()}",
        )

        // Pass the real search result into the existing service-owned queue and verify playback.
        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)
            searchClient.playSearchResult(playable!!, controller).get(10L, TimeUnit.SECONDS)
            val playing =
                awaitPlayback(controller, timeoutMs = 45_000L, description = "search result PLAYING") {
                    it.state == PlaybackState.PLAYING || it.state == PlaybackState.ERROR
                }
            assertEquals(
                "Playback of searched track failed: ${playing.lastError}",
                PlaybackState.PLAYING,
                playing.state,
            )
            assertEquals(playable.providerId, playing.activeStream?.videoId)

            // Confirm running another search while audio plays does not interrupt playback.
            val bgSearch =
                searchClient
                    .searchTracks("acoustic guitar", MusicProvider.YOUTUBE_MUSIC, limit = 3)
                    .get(25L, TimeUnit.SECONDS)
            assertTrue("Background search during playback failed: ${bgSearch.error}", bgSearch.isSuccess)
            var stillPlaying: PlaybackSnapshot? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync { stillPlaying = controller.snapshot() }
            assertEquals(PlaybackState.PLAYING, stillPlaying!!.state)
            assertEquals(playable.providerId, stillPlaying.activeStream?.videoId)

            controller.clearQueue().get(5L, TimeUnit.SECONDS)
        } finally {
            controller.release()
        }
    }

    @Test
    fun liveSpotifySearchReportsUnsupportedProviderOnNativeBackend() {
        val query = InstrumentationRegistry.getArguments().getString("search_query")?.trim()
        assumeTrue(
            "Provide -e search_query \"...\" to verify the native backend's Spotify response",
            !query.isNullOrEmpty(),
        )

        val searchClient = MusicSearchClient(app.musicBackend)
        val tStart = System.nanoTime()
        val resp =
            searchClient
                .searchTracks(query!!, MusicProvider.SPOTIFY, limit = 5)
                .get(25L, TimeUnit.SECONDS)
        val wallMs = (System.nanoTime() - tStart) / 1_000_000L
        assertFalse("Spotify search must fail on the native backend", resp.isSuccess)
        assertEquals(MusicSearchErrorType.UNSUPPORTED_PROVIDER, resp.error?.errorType)
        assertEquals("UnsupportedProviderError", resp.error?.providerErrorName)
        assertTrue("Unsupported provider must not return results", resp.results.isEmpty())
        assertEquals("Unsupported provider must report zero results", 0, resp.resultCount)
        Log.i(
            BENCH_TAG,
            "spotify wallMs=${wallMs}ms backendMs=${resp.elapsedMs} " +
                "errorType=${resp.error?.errorType} vmHwmKb=${peakRssKb()}",
        )
    }

    companion object {
        private const val BENCH_TAG = "AnsimuzSearchBench"
    }
}
