package com.greenbugx.ansimuz.history

import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import com.greenbugx.ansimuz.playback.AnsimuzPlaybackController
import com.greenbugx.ansimuz.playback.AnsimuzPlaybackService
import com.greenbugx.ansimuz.playback.AtomicJsonQueueStore
import com.greenbugx.ansimuz.playback.HttpDataSourceFactoryProvider
import com.greenbugx.ansimuz.playback.PlaybackListener
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.StreamResolver
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Permanent instrumentation tests for the Room listening history store
 * (`track` + `play` tables) and for service-side play recording: exactly one
 * play row after ~30 s of accumulated real listening, skipped songs never
 * recorded, and pause/resume/seek never duplicating a record.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class ListeningHistoryTest {
    private val app: AnsimuzApplication
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication

    private val dao get() = ListeningHistoryDatabase.getInstance(app).listeningHistoryDao()

    @Before
    fun setUp() {
        // Keep service queue persistence away from the user's real queue file.
        val dir = File(app.cacheDir, "history_test_${System.nanoTime()}").apply { mkdirs() }
        AnsimuzPlaybackService.testQueueStore = AtomicJsonQueueStore(dir)
        runBlocking {
            dao.clearPlays()
            dao.clearTracks()
        }
    }

    @After
    fun tearDown() {
        AnsimuzPlaybackService.testStreamResolver = null
        AnsimuzPlaybackService.testDataSourceFactoryProvider = null
        app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
        AnsimuzPlaybackService.awaitPendingPersistenceForTest(2_000L)
        AnsimuzPlaybackService.testQueueStore = null
        runBlocking {
            dao.clearPlays()
            dao.clearTracks()
        }
    }

    private class StubStreamResolver(
        private val durationSeconds: Double,
    ) : StreamResolver {
        override fun resolve(sourceUrl: String): CompletableFuture<ResolvedAudioStream> =
            CompletableFuture.completedFuture(
                ResolvedAudioStream(
                    url = "https://stream.example.com/history-test.wav",
                    headers = emptyMap(),
                    expiresAtEpochSeconds = null,
                    ext = "wav",
                    audioCodec = "pcm_s16le",
                    audioBitrateKbps = 256.0,
                    durationSeconds = durationSeconds,
                    videoId = null,
                    title = null,
                    ytdlpVersion = "2026.11.23",
                    jsRuntime = "bundled-quickjs",
                    elapsedMs = 1L,
                ),
            )
    }

    private class ByteArrayDataSource(
        private val data: ByteArray,
    ) : BaseDataSource(false) {
        private var uri: Uri? = null
        private var readPosition = 0
        private var bytesRemaining = 0
        private var opened = false

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            val start = dataSpec.position.toInt().coerceIn(0, data.size)
            readPosition = start
            bytesRemaining =
                if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    dataSpec.length.toInt().coerceAtMost(data.size - start)
                } else {
                    data.size - start
                }
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining.toLong()
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (length == 0) return 0
            if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length, bytesRemaining)
            System.arraycopy(data, readPosition, buffer, offset, toRead)
            readPosition += toRead
            bytesRemaining -= toRead
            bytesTransferred(toRead)
            return toRead
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            uri = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private fun singleWavProvider(wav: ByteArray): HttpDataSourceFactoryProvider =
        object : HttpDataSourceFactoryProvider {
            override fun create(
                userAgent: String?,
                requestHeaders: Map<String, String>,
            ): DataSource.Factory = DataSource.Factory { ByteArrayDataSource(wav) }
        }

    private fun generateSilentWav(
        durationSeconds: Int,
        sampleRate: Int = 16_000,
    ): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val dataSize = byteRate * durationSeconds
        val totalSize = 44 + dataSize
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort((channels * (bitsPerSample / 8)).toShort())
        buf.putShort(bitsPerSample.toShort())
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        return buf.array()
    }

    private fun awaitCondition(
        timeoutMs: Long,
        pollMs: Long = 500L,
        description: String,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(pollMs)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for: $description")
    }

    private fun awaitState(
        controller: AnsimuzPlaybackController,
        timeoutMs: Long = 15_000L,
        description: String,
        predicate: (PlaybackSnapshot) -> Boolean,
    ) {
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
            if (current != null && predicate(current!!)) return
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw AssertionError("Timed out after ${timeoutMs}ms waiting for: $description")
            }
        } finally {
            controller.removeListener(listener)
        }
    }

    @Test
    fun recordPlayUpsertsTrackAndAppendsOnePlayPerListen() =
        runBlocking {
            dao.recordPlay(TrackEntity(videoId = "v1", title = "Song A", artist = "Artist A", artworkUrl = ""), 1_000L)
            dao.recordPlay(
                TrackEntity(
                    videoId = "v1",
                    title = "Song A (Remaster)",
                    artist = "Artist A",
                    artworkUrl = "https://i.ytimg.com/a.jpg",
                ),
                2_000L,
            )
            dao.recordPlay(TrackEntity(videoId = "v2", title = "Song B", artist = "Artist B", artworkUrl = ""), 1_500L)

            assertEquals(listOf("v1", "v2"), dao.allTracks().map { it.videoId }.sorted())
            val v1 = dao.trackFor("v1")!!
            assertEquals("Song A (Remaster)", v1.title)
            assertEquals("https://i.ytimg.com/a.jpg", v1.artworkUrl)

            assertEquals(2, dao.playCountFor("v1"))
            assertEquals(1, dao.playCountFor("v2"))
            val plays = dao.allPlays()
            assertEquals(listOf(1_000L, 1_500L, 2_000L), plays.map { it.playedAtEpochMs })
            assertTrue("Auto-generated play IDs must be assigned", plays.all { it.id > 0L })
        }

    @Test
    fun historyQueriesApplyPlayCountsAndTimeWindows() =
        runBlocking {
            val now = 1_000_000_000_000L
            val day = 24L * 60L * 60L * 1000L
            val week = 7L * day

            // Played three times in the last week.
            repeat(3) { index ->
                dao.recordPlay(
                    TrackEntity("repeat", "Repeat Song", "Artist R", ""),
                    now - (index + 1) * day,
                )
            }
            // Five old plays, all older than three weeks.
            repeat(5) { index ->
                dao.recordPlay(
                    TrackEntity("old", "Old Favourite", "Artist O", ""),
                    now - 30L * day + index * day,
                )
            }
            // One fresh single play.
            dao.recordPlay(TrackEntity("fresh", "Fresh Song", "Artist F", ""), now)

            val recent = dao.recentlyPlayed(limit = 10)
            assertEquals(listOf("fresh", "repeat", "old"), recent.map { it.videoId })
            assertEquals(3, recent.first { it.videoId == "repeat" }.playCount)

            val speedDial = dao.speedDial(sinceEpochMs = now - 30L * day, limit = 9)
            assertEquals(listOf("old", "repeat", "fresh"), speedDial.map { it.videoId })
            assertEquals(5, speedDial.first().playCount)

            val onRepeat = dao.onRepeat(sinceEpochMs = now - week, minPlays = 3, limit = 12)
            assertEquals(listOf("repeat"), onRepeat.map { it.videoId })
            assertEquals(3, onRepeat.single().playCount)

            val forgotten = dao.forgottenFavourites(beforeEpochMs = now - 21L * day, minPlays = 5, limit = 12)
            assertEquals(listOf("old"), forgotten.map { it.videoId })
        }

    @Test
    fun observeHomeRowsEmitsLiveUpdatesWhenPlaysAreRecorded() =
        runBlocking {
            val repo = ListeningHistoryRepository(app)
            val initial = repo.observeHomeRows().first()
            assertTrue(initial.isEmpty)

            val nextEmission = kotlinx.coroutines.CompletableDeferred<HomeHistoryRows>()
            val collector =
                launch {
                    val updated =
                        repo.observeHomeRows().drop(1).first { rows ->
                            rows.recentlyPlayed.any { it.videoId == "live1" }
                        }
                    nextEmission.complete(updated)
                }
            try {
                dao.recordPlay(
                    TrackEntity(
                        videoId = "live1",
                        title = "Live Track",
                        artist = "Live Artist",
                        artworkUrl = "https://i.ytimg.com/vi/live1/hqdefault.jpg",
                    ),
                    System.currentTimeMillis(),
                )
                val rows = withTimeout(5_000L) { nextEmission.await() }
                assertEquals(listOf("live1"), rows.recentlyPlayed.map { it.videoId })
            } finally {
                collector.cancel()
            }
        }

    @Test
    fun serviceSkippedShortTracksNeverRecordPlays() {
        val wav = generateSilentWav(durationSeconds = 5)
        AnsimuzPlaybackService.testStreamResolver = StubStreamResolver(durationSeconds = 5.0)
        AnsimuzPlaybackService.testDataSourceFactoryProvider = singleWavProvider(wav)

        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)
            val entry =
                QueueEntry.create(
                    sourceUrl = "https://www.youtube.com/watch?v=shortvid01",
                    mediaId = "shortvid01",
                    title = "Short Song",
                    artist = "Short Artist",
                    durationMs = 5_000L,
                )
            controller.replaceQueue(listOf(entry), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)
            awaitState(controller, description = "short track ENDED") { it.state == PlaybackState.ENDED }
            Thread.sleep(3_000L)
            assertEquals(
                "Skipped/short listens must not record plays",
                0,
                runBlocking { dao.playCountFor("shortvid01") },
            )
        } finally {
            controller.release()
        }
    }

    @Test
    fun serviceRecordsExactlyOnePlayAfterThirtySecondsOfRealListening() {
        val wav = generateSilentWav(durationSeconds = 40)
        AnsimuzPlaybackService.testStreamResolver = StubStreamResolver(durationSeconds = 40.0)
        AnsimuzPlaybackService.testDataSourceFactoryProvider = singleWavProvider(wav)

        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)
            val entry =
                QueueEntry.create(
                    sourceUrl = "https://www.youtube.com/watch?v=histvid001",
                    mediaId = "histvid001",
                    title = "History Integration Song",
                    artist = "History Artist",
                    durationMs = 40_000L,
                    artworkUri = "https://i.ytimg.com/vi/histvid001/hqdefault.jpg",
                )
            controller.replaceQueue(listOf(entry), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)

            awaitCondition(timeoutMs = 75_000L, description = "play row recorded after ~30s of listening") {
                runBlocking { dao.playCountFor("histvid001") } >= 1
            }

            val track = runBlocking { dao.trackFor("histvid001") }
            assertEquals("History Integration Song", track?.title)
            assertEquals("History Artist", track?.artist)
            assertEquals("https://i.ytimg.com/vi/histvid001/hqdefault.jpg", track?.artworkUrl)

            // Paused time must be ignored and the single listen must never duplicate.
            controller.pause()
            awaitState(controller, description = "paused") { it.state == PlaybackState.PAUSED }
            Thread.sleep(12_000L)
            assertEquals(
                "A listen must be recorded exactly once",
                1,
                runBlocking { dao.playCountFor("histvid001") },
            )
        } finally {
            controller.release()
        }
    }
}
