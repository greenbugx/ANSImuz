package com.greenbugx.ansimuz.playback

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
import com.greenbugx.ansimuz.music.recommendation.NegativeSignalReason
import com.greenbugx.ansimuz.music.recommendation.QueueRecommendationBatchResult
import com.greenbugx.ansimuz.music.recommendation.QueueRecommendationProvider
import com.greenbugx.ansimuz.music.recommendation.QueueRecommendationRequest
import com.greenbugx.ansimuz.music.recommendation.SharedPrefsNegativeSignalStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackRecommendationServiceTest {
    private val app: AnsimuzApplication
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication

    private lateinit var storeDir: File

    @Before
    fun setUp() {
        stopServiceAndWaitForDestroy()
        storeDir = File(app.cacheDir, "rec_srv_test_${System.nanoTime()}").apply { mkdirs() }
        AnsimuzPlaybackService.testQueueStore = AtomicJsonQueueStore(storeDir)
        AnsimuzPlaybackService.testStreamResolver = null
        AnsimuzPlaybackService.testRecommendationProvider = null
        AnsimuzPlaybackService.testDataSourceFactoryProvider = null
    }

    @After
    fun tearDown() {
        AnsimuzPlaybackService.testStreamResolver = null
        AnsimuzPlaybackService.testRecommendationProvider = null
        AnsimuzPlaybackService.testDataSourceFactoryProvider = null
        stopServiceAndWaitForDestroy()
        AnsimuzPlaybackService.testQueueStore = null
        storeDir.deleteRecursively()
    }

    private fun stopServiceAndWaitForDestroy() {
        app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
        AnsimuzPlaybackService.awaitPendingPersistenceForTest(2_000L)
        val deadline = System.currentTimeMillis() + 5_000L
        while (PlaybackServiceDiagnostics.activeServiceCount.get() > 0 && System.currentTimeMillis() < deadline) {
            app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
            Thread.sleep(50L)
        }
    }

    private class CountingStreamResolver : StreamResolver {
        val resolveCalls = CopyOnWriteArrayList<String>()

        override fun resolve(sourceUrl: String): CompletableFuture<ResolvedAudioStream> {
            resolveCalls.add(sourceUrl)
            return CompletableFuture.completedFuture(
                ResolvedAudioStream(
                    url = "https://stream.example.com/rec-test.wav",
                    headers = emptyMap(),
                    expiresAtEpochSeconds = null,
                    ext = "wav",
                    audioCodec = "pcm_s16le",
                    audioBitrateKbps = 256.0,
                    durationSeconds = 1.0,
                    videoId = null,
                    title = null,
                    ytdlpVersion = "test",
                    jsRuntime = "test",
                    elapsedMs = 1L,
                ),
            )
        }
    }

    private class ByteArrayDataSource(
        private val data: ByteArray,
    ) : BaseDataSource(false) {
        private var uri: Uri? = null
        private var readPos = 0
        private var remaining = 0
        private var opened = false

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            val start = dataSpec.position.toInt().coerceIn(0, data.size)
            readPos = start
            remaining =
                if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    dataSpec.length.toInt().coerceAtMost(data.size - start)
                } else {
                    data.size - start
                }
            opened = true
            transferStarted(dataSpec)
            return remaining.toLong()
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (length == 0) return 0
            if (remaining == 0) return C.RESULT_END_OF_INPUT
            val count = minOf(length, remaining)
            System.arraycopy(data, readPos, buffer, offset, count)
            readPos += count
            remaining -= count
            bytesTransferred(count)
            return count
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

    private fun wavProvider(seconds: Int = 1): HttpDataSourceFactoryProvider {
        val sampleRate = 16_000
        val dataSize = sampleRate * 2 * seconds
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(1)
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        val wav = buf.array()
        return object : HttpDataSourceFactoryProvider {
            override fun create(
                userAgent: String?,
                requestHeaders: Map<String, String>,
            ): DataSource.Factory = DataSource.Factory { ByteArrayDataSource(wav) }
        }
    }

    private fun awaitCondition(
        timeoutMs: Long = 15_000L,
        description: String,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(100L)
        }
        throw AssertionError("Timed out waiting for: $description")
    }

    @Test
    fun searchPlaybackPrioritizesRecommendationsAheadOfSearchResultsAndReplenishesAtThreshold() {
        val resolver = CountingStreamResolver()
        AnsimuzPlaybackService.testStreamResolver = resolver
        AnsimuzPlaybackService.testDataSourceFactoryProvider = wavProvider(seconds = 1)

        val requests = CopyOnWriteArrayList<QueueRecommendationRequest>()
        val batchCounter = AtomicInteger(0)
        AnsimuzPlaybackService.testRecommendationProvider =
            object : QueueRecommendationProvider {
                override fun recommendTracksForQueue(
                    request: QueueRecommendationRequest,
                ): CompletableFuture<QueueRecommendationBatchResult> {
                    requests.add(request)
                    val batchNum = batchCounter.incrementAndGet()
                    val start = (batchNum - 1) * 6 + 1
                    val recs =
                        (start until start + 6).map { idx ->
                            QueueEntry(
                                queueId = "rec_$idx",
                                sourceUrl = "https://www.youtube.com/watch?v=vid_rec_$idx",
                                mediaId = "vid_rec_$idx",
                                title = "Rec $idx",
                                artist = "Rec Artist $idx",
                                origin = QueueEntryOrigin.RECOMMENDATION,
                            )
                        }
                    return CompletableFuture.completedFuture(
                        QueueRecommendationBatchResult(
                            tracks = recs,
                            usedSeedVideoId = request.seedVideoId,
                            providerCalled = true,
                        ),
                    )
                }
            }

        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10, TimeUnit.SECONDS)
            val searchEntries =
                (0..3).map { i ->
                    QueueEntry(
                        queueId = "search_$i",
                        sourceUrl = "https://www.youtube.com/watch?v=vid_s$i",
                        mediaId = "vid_s$i",
                        title = "505 $i",
                        artist = "Arctic Monkeys",
                        origin = QueueEntryOrigin.SEARCH_RESULT,
                    )
                }
            val ctx =
                QueuePlaybackContext.create(
                    type = PlaybackContextType.SEARCH_PLAYBACK,
                    initialSeedVideoId = "vid_s0",
                )
            controller
                .replaceQueue(searchEntries, startIndex = 0, autoPlay = true, playbackContext = ctx)
                .get(10, TimeUnit.SECONDS)

            // Wait for Batch 1 insertion ahead of search_1..search_3.
            awaitCondition(description = "Batch 1 recommendations inserted") {
                controller.queueSnapshot().entries.size == 10
            }
            val afterBatch1 = controller.queueSnapshot().entries.map { it.queueId }
            assertEquals(
                listOf(
                    "search_0",
                    "rec_1",
                    "rec_2",
                    "rec_3",
                    "rec_4",
                    "rec_5",
                    "rec_6",
                    "search_1",
                    "search_2",
                    "search_3",
                ),
                afterBatch1,
            )

            // Wait for playback auto-advance to cross threshold (<= 3 remaining) and fetch Batch 2.
            awaitCondition(timeoutMs = 20_000L, description = "Batch 2 replenishment triggered") {
                controller.queueSnapshot().entries.size == 16
            }
            val afterBatch2 = controller.queueSnapshot().entries.map { it.queueId }
            assertEquals(
                listOf(
                    "search_0",
                    "rec_1",
                    "rec_2",
                    "rec_3",
                    "rec_4",
                    "rec_5",
                    "rec_6",
                    "rec_7",
                    "rec_8",
                    "rec_9",
                    "rec_10",
                    "rec_11",
                    "rec_12",
                    "search_1",
                    "search_2",
                    "search_3",
                ),
                afterBatch2,
            )
            assertEquals(2, requests.size)
            assertEquals(PlaybackContextType.SEARCH_PLAYBACK, controller.queueSnapshot().playbackContext.type)
        } finally {
            controller.release()
        }
    }

    @Test
    fun protectedContextsNeverTriggerRecommendationsOnPlayOrAutoAdvance() {
        AnsimuzPlaybackService.testStreamResolver = CountingStreamResolver()
        AnsimuzPlaybackService.testDataSourceFactoryProvider = wavProvider(seconds = 1)
        val recCalls = AtomicInteger(0)
        AnsimuzPlaybackService.testRecommendationProvider =
            object : QueueRecommendationProvider {
                override fun recommendTracksForQueue(
                    request: QueueRecommendationRequest,
                ): CompletableFuture<QueueRecommendationBatchResult> {
                    recCalls.incrementAndGet()
                    return CompletableFuture.completedFuture(QueueRecommendationBatchResult())
                }
            }

        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10, TimeUnit.SECONDS)
            val protectedTypes =
                listOf(
                    PlaybackContextType.ALBUM,
                    PlaybackContextType.PLAYLIST,
                    PlaybackContextType.LIKED_SONGS,
                    PlaybackContextType.USER_PLAYLIST,
                    PlaybackContextType.LIBRARY_COLLECTION,
                    PlaybackContextType.LOCAL_MUSIC,
                )
            for (type in protectedTypes) {
                val track =
                    QueueEntry(
                        queueId = "${type.name}_1",
                        sourceUrl = "https://www.youtube.com/watch?v=vid_${type.name}",
                        mediaId = "vid_${type.name}",
                        title = "Track ${type.name}",
                        artist = "Album Artist",
                        origin = QueueEntryOrigin.COLLECTION,
                    )
                val ctx = QueuePlaybackContext.create(type = type, initialSeedVideoId = track.mediaId)
                controller
                    .replaceQueue(listOf(track), startIndex = 0, autoPlay = true, playbackContext = ctx)
                    .get(10, TimeUnit.SECONDS)
                awaitCondition(description = "$type track reaches ENDED") {
                    controller.snapshot().state == PlaybackState.ENDED &&
                        controller.queueSnapshot().currentEntry?.queueId == track.queueId
                }
                Thread.sleep(250L)
                assertEquals("$type must stay at size 1", 1, controller.queueSnapshot().entries.size)
            }
            assertEquals("Zero recommendation calls across protected contexts", 0, recCalls.get())
        } finally {
            controller.release()
        }
    }

    @Test
    fun lateResponseAfterContextSwitchToAlbumIsIgnoredSafely() {
        AnsimuzPlaybackService.testStreamResolver = CountingStreamResolver()
        AnsimuzPlaybackService.testDataSourceFactoryProvider = wavProvider(seconds = 5)

        val delayedFuture = CompletableFuture<QueueRecommendationBatchResult>()
        val startedLatch = CountDownLatch(1)
        AnsimuzPlaybackService.testRecommendationProvider =
            object : QueueRecommendationProvider {
                override fun recommendTracksForQueue(
                    request: QueueRecommendationRequest,
                ): CompletableFuture<QueueRecommendationBatchResult> {
                    startedLatch.countDown()
                    return delayedFuture
                }
            }

        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10, TimeUnit.SECONDS)
            val standalone =
                QueueEntry(
                    queueId = "stand_1",
                    sourceUrl = "https://www.youtube.com/watch?v=vid_stand_1",
                    mediaId = "vid_stand_1",
                    title = "Single Track",
                    artist = "Solo Artist",
                )
            val standaloneCtx =
                QueuePlaybackContext.create(
                    type = PlaybackContextType.STANDALONE_SONG,
                    initialSeedVideoId = "vid_stand_1",
                )
            controller
                .replaceQueue(listOf(standalone), 0, autoPlay = true, playbackContext = standaloneCtx)
                .get(10, TimeUnit.SECONDS)

            assertTrue("Recommendation request should start", startedLatch.await(10, TimeUnit.SECONDS))

            // Switch immediately to protected ALBUM before delayed response returns.
            val albumTrack =
                QueueEntry(
                    queueId = "alb_1",
                    sourceUrl = "https://www.youtube.com/watch?v=vid_alb_1",
                    mediaId = "vid_alb_1",
                    title = "Album Opener",
                    artist = "Album Artist",
                    origin = QueueEntryOrigin.COLLECTION,
                )
            val albumCtx = QueuePlaybackContext.create(type = PlaybackContextType.ALBUM, sourceId = "alb_99")
            controller
                .replaceQueue(listOf(albumTrack), 0, autoPlay = true, playbackContext = albumCtx)
                .get(10, TimeUnit.SECONDS)

            // Even if late response attempts to complete, service cancelled + rejects stale contextId.
            assertTrue(delayedFuture.isCancelled)
            assertEquals(listOf("alb_1"), controller.queueSnapshot().entries.map { it.queueId })
            assertEquals(PlaybackContextType.ALBUM, controller.queueSnapshot().playbackContext.type)
        } finally {
            controller.release()
        }
    }

    @Test
    fun removeRecommendationAndQueuePersistencePreserveOriginsAndSignals() {
        val signals = SharedPrefsNegativeSignalStore(app, prefsName = "test_rec_signals_${System.nanoTime()}")
        val recordedSignals = CopyOnWriteArrayList<Triple<String?, String?, NegativeSignalReason>>()
        AnsimuzPlaybackService.testStreamResolver = CountingStreamResolver()
        AnsimuzPlaybackService.testDataSourceFactoryProvider = wavProvider(seconds = 5)
        AnsimuzPlaybackService.testRecommendationProvider =
            object : QueueRecommendationProvider {
                override fun recommendTracksForQueue(
                    request: QueueRecommendationRequest,
                ): CompletableFuture<QueueRecommendationBatchResult> {
                    val candidate =
                        QueueEntry(
                            queueId = "rec_rem",
                            sourceUrl = "https://www.youtube.com/watch?v=vid_rem",
                            mediaId = "vid_rem",
                            title = "Removable Rec",
                            artist = "Skip Artist",
                            origin = QueueEntryOrigin.RECOMMENDATION,
                        )
                    val filtered =
                        if ("vid_rem" in request.excludeVideoIds || "vid_rem" in signals.dislikedVideoIds()) {
                            emptyList()
                        } else {
                            listOf(candidate)
                        }
                    return CompletableFuture.completedFuture(
                        QueueRecommendationBatchResult(
                            tracks = filtered,
                            usedSeedVideoId = request.seedVideoId,
                            providerCalled = true,
                        ),
                    )
                }

                override fun recordNegativeSignal(
                    videoId: String?,
                    title: String?,
                    artist: String?,
                    reason: NegativeSignalReason,
                ) {
                    recordedSignals.add(Triple(videoId, title, reason))
                    signals.recordDislikedOrRemoved(videoId, title, artist)
                }
            }

        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10, TimeUnit.SECONDS)
            val s0 =
                QueueEntry(
                    queueId = "s0",
                    sourceUrl = "https://www.youtube.com/watch?v=vid_s0",
                    mediaId = "vid_s0",
                    title = "505",
                    artist = "Arctic Monkeys",
                    origin = QueueEntryOrigin.SEARCH_RESULT,
                )
            val ctx = QueuePlaybackContext.create(PlaybackContextType.SEARCH_PLAYBACK, initialSeedVideoId = "vid_s0")
            controller.replaceQueue(listOf(s0), 0, autoPlay = true, playbackContext = ctx).get(10, TimeUnit.SECONDS)

            awaitCondition(description = "rec_rem inserted") {
                controller.queueSnapshot().entries.any { it.queueId == "rec_rem" }
            }

            controller.removeQueueEntry("rec_rem").get(10, TimeUnit.SECONDS)
            assertTrue(
                recordedSignals.any { it.first == "vid_rem" && it.third == NegativeSignalReason.DISLIKED_OR_REMOVED },
            )
            assertTrue("vid_rem" in signals.dislikedVideoIds())
        } finally {
            controller.release()
        }

        // Wait for controller unbind + service onDestroy so final persistence flushes to disk.
        stopServiceAndWaitForDestroy()

        val controller2 = AnsimuzPlaybackController(app)
        try {
            controller2.connect().get(10, TimeUnit.SECONDS)
            awaitCondition(description = "restored queue snapshot") {
                controller2.queueSnapshot().entries.isNotEmpty()
            }
            val restored = controller2.queueSnapshot()
            assertEquals(listOf("s0"), restored.entries.map { it.queueId })
            assertEquals(QueueEntryOrigin.SEARCH_RESULT, restored.entries.first().origin)
            assertEquals(PlaybackContextType.SEARCH_PLAYBACK, restored.playbackContext.type)
            assertFalse(restored.playbackContext.contextId == "unspecified")
        } finally {
            controller2.release()
        }
    }
}
