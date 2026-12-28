package com.greenbugx.ansimuz.playback

import android.content.Intent
import android.net.Uri
import android.util.Log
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Deterministic offline tests for versioned atomic queue persistence,
 * validation/corruption recovery, monotonic write ordering, and
 * [AnsimuzPlaybackService] restoration across service recreation.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackQueuePersistenceTest {
    private lateinit var app: AnsimuzApplication
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication
        tempDir = File(app.cacheDir, "queue_persistence_test_${System.nanoTime()}").apply { mkdirs() }
        PersistenceDiagnostics.resetForTest()
        PlaybackServiceDiagnostics.resetForTest()
        stopServiceAndWait()
    }

    @After
    fun tearDown() {
        stopServiceAndWait()
        AnsimuzPlaybackService.testQueueStore = null
        AnsimuzPlaybackService.testStreamResolver = null
        AnsimuzPlaybackService.testDataSourceFactoryProvider = null
        tempDir.deleteRecursively()
    }

    private fun stopServiceAndWait(timeoutMs: Long = 5_000L) {
        app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (PlaybackServiceDiagnostics.activeServiceCount.get() == 0 &&
                PlaybackServiceDiagnostics.activePlayerCount.get() == 0 &&
                PlaybackServiceDiagnostics.activeSessionCount.get() == 0
            ) {
                break
            }
            Thread.sleep(25L)
        }
        AnsimuzPlaybackService.awaitPendingPersistenceForTest(2_000L)
    }

    private fun entry(
        id: String,
        mediaId: String = id,
        sourceUrl: String = "https://www.youtube.com/watch?v=$mediaId",
        title: String = "Track $id",
        artist: String = "Artist $id",
        durationMs: Long = 180_000L,
        artworkUri: String = "https://yt3.googleusercontent.com/art_$mediaId=w544-h544",
    ): QueueEntry =
        QueueEntry(
            queueId = id,
            sourceUrl = sourceUrl,
            mediaId = mediaId,
            title = title,
            artist = artist,
            durationMs = durationMs,
            artworkUri = artworkUri,
        )

    private fun resolvedFor(
        videoId: String,
        durationS: Double = 3.0,
    ): ResolvedAudioStream =
        ResolvedAudioStream(
            url =
                "https://rr1.sn-test.googlevideo.com/videoplayback?id=$videoId" +
                    "&expire=${System.currentTimeMillis() / 1000L + 3600L}",
            headers = mapOf("User-Agent" to "ANSImuz-Test/1.0"),
            expiresAtEpochSeconds = System.currentTimeMillis() / 1000L + 3600L,
            ext = "wav",
            audioCodec = "pcm_s16le",
            audioBitrateKbps = 128.0,
            durationSeconds = durationS,
            videoId = videoId,
            title = "Resolved $videoId",
            ytdlpVersion = "test",
            jsRuntime = "none",
            elapsedMs = 5L,
        )

    private fun generateSilentWav(
        durationMs: Int = 2_500,
        sampleRate: Int = 8_000,
    ): ByteArray {
        val numSamples = (sampleRate * durationMs) / 1_000
        val dataBytes = numSamples * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataBytes)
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
        buf.putInt(dataBytes)
        return buf.array()
    }

    private class ByteArrayDataSource(
        private val data: ByteArray,
    ) : BaseDataSource(true) {
        private var uri: Uri? = null
        private var pos = 0
        private var remaining = 0
        private var opened = false

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            pos = dataSpec.position.toInt().coerceIn(0, data.size)
            remaining =
                if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    dataSpec.length.toInt().coerceAtMost(data.size - pos)
                } else {
                    data.size - pos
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
            val n = minOf(length, remaining)
            System.arraycopy(data, pos, buffer, offset, n)
            pos += n
            remaining -= n
            bytesTransferred(n)
            return n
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

    private fun awaitCondition(
        timeoutMs: Long = 6_000L,
        description: String,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(30L)
        }
        assertTrue("Timed out waiting for: $description", predicate())
    }

    @Test
    fun endedOrNearEndResumePositionResetsToZeroOnLoad() {
        val store = AtomicJsonQueueStore(tempDir)
        val track = entry("q_end", durationMs = 180_000L)

        assertTrue(
            store.saveSync(
                PersistedPlaybackSnapshot(
                    snapshotSeq = 10L,
                    entries = listOf(track),
                    currentQueueId = "q_end",
                    positionMs = 178_000L,
                    lastPlaybackState = PlaybackState.PAUSED,
                ),
            ),
        )
        assertEquals(0L, store.load()!!.positionMs)

        assertTrue(
            store.saveSync(
                PersistedPlaybackSnapshot(
                    snapshotSeq = 11L,
                    entries = listOf(track),
                    currentQueueId = "q_end",
                    positionMs = 120_000L,
                    lastPlaybackState = PlaybackState.ENDED,
                ),
            ),
        )
        assertEquals(0L, store.load()!!.positionMs)

        assertTrue(
            store.saveSync(
                PersistedPlaybackSnapshot(
                    snapshotSeq = 12L,
                    entries = listOf(track),
                    currentQueueId = "q_end",
                    positionMs = 60_000L,
                    lastPlaybackState = PlaybackState.PAUSED,
                ),
            ),
        )
        assertEquals(60_000L, store.load()!!.positionMs)
    }

    @Test
    fun oversizedQueueSanitizeKeepsCurrentEntryAndPosition() {
        val store = AtomicJsonQueueStore(tempDir)
        val entries = (1..520).map { entry("q_$it") }
        assertTrue(
            store.saveSync(
                PersistedPlaybackSnapshot(
                    snapshotSeq = 20L,
                    entries = entries,
                    currentQueueId = "q_505",
                    positionMs = 12_345L,
                    repeatMode = RepeatMode.OFF,
                    lastPlaybackState = PlaybackState.PAUSED,
                ),
            ),
        )
        val restored = store.load()!!
        assertEquals(500, restored.entries.size)
        assertEquals("q_505", restored.currentQueueId)
        assertEquals(12_345L, restored.positionMs)
        assertTrue(restored.entries.any { it.queueId == "q_505" })
    }

    @Test
    fun atomicStoreSavesRestoresEmptyAndPopulatedQueuesWithDuplicatesAndShuffle() {
        val store = AtomicJsonQueueStore(tempDir)

        // Empty queue round-trip (including shuffleEnabled=true regression check).
        val emptySnap =
            PersistedPlaybackSnapshot(
                snapshotSeq = 1L,
                entries = emptyList(),
                currentQueueId = null,
                positionMs = 0L,
                repeatMode = RepeatMode.OFF,
                shuffleEnabled = true,
                shuffleOrder = emptyList(),
                shuffleIndex = -1,
                lastPlaybackState = PlaybackState.IDLE,
            )
        assertTrue(store.saveSync(emptySnap))
        val loadedEmpty = store.load()
        assertNotNull(loadedEmpty)
        assertTrue(loadedEmpty!!.entries.isEmpty())
        assertNull(loadedEmpty.currentQueueId)
        assertEquals(0L, loadedEmpty.positionMs)
        assertEquals(-1, loadedEmpty.shuffleIndex)

        // Populated queue with legitimate duplicate track (same mediaId & sourceUrl, distinct queueId).
        val t1 = entry("q1", mediaId = "vid1")
        val t2 = entry("q2", mediaId = "vid2")
        val t2Dup = entry("q2_dup", mediaId = "vid2", title = "Track vid2 (dup)")
        val t3 = entry("q3", mediaId = "vid3")
        val populated =
            PersistedPlaybackSnapshot(
                snapshotSeq = 2L,
                entries = listOf(t1, t2, t2Dup, t3),
                currentQueueId = "q2_dup",
                positionMs = 42_500L,
                repeatMode = RepeatMode.ALL,
                shuffleEnabled = true,
                shuffleOrder = listOf("q2_dup", "q3", "q1", "q2"),
                shuffleIndex = 0,
                lastPlaybackState = PlaybackState.PLAYING,
            )
        assertTrue(store.saveSync(populated))

        // Atomic write leaves no stray .tmp file behind.
        assertFalse(File(tempDir, ".${AtomicJsonQueueStore.DEFAULT_FILE_NAME}.tmp").exists())

        // Stale older snapshot sequence must be rejected and never overwrite newer state.
        assertFalse(store.saveSync(emptySnap.copy(snapshotSeq = 1L)))
        assertEquals(1, PersistenceDiagnostics.skippedStaleWrites.get())

        val restored = store.load()!!
        assertEquals(PersistedPlaybackSnapshot.SCHEMA_VERSION, restored.schemaVersion)
        assertEquals(listOf("q1", "q2", "q2_dup", "q3"), restored.entries.map { it.queueId })
        assertEquals("q2_dup", restored.currentQueueId)
        assertEquals(42_500L, restored.positionMs)
        assertEquals(RepeatMode.ALL, restored.repeatMode)
        assertTrue(restored.shuffleEnabled)
        assertEquals(listOf("q2_dup", "q3", "q1", "q2"), restored.shuffleOrder)
        assertEquals(0, restored.shuffleIndex)
        // Playing state is sanitized to PAUSED so restoration never implies auto-play.
        assertEquals(PlaybackState.PAUSED, restored.lastPlaybackState)

        // Benchmark 100-entry queue snapshot size & latency.
        val largeEntries = (1..100).map { entry("big_$it", mediaId = "vid_$it") }
        val bigSnap =
            PersistedPlaybackSnapshot(
                snapshotSeq = 3L,
                entries = largeEntries,
                currentQueueId = "big_50",
                positionMs = 15_000L,
                repeatMode = RepeatMode.ONE,
                shuffleEnabled = false,
            )
        assertTrue(store.saveSync(bigSnap))
        val bigLoaded = store.load()
        assertEquals(100, bigLoaded!!.entries.size)
        Log.i(
            TAG,
            "bench100 bytes=${PersistenceDiagnostics.lastSnapshotBytes.get()} " +
                "saveMs=${PersistenceDiagnostics.lastSaveMs.get()}ms " +
                "restoreMs=${PersistenceDiagnostics.lastRestoreMs.get()}ms",
        )
    }

    @Test
    fun atomicStoreRejectsSignedUrlsAndRecoversFromCorruptionAndInvalidFields() {
        val store = AtomicJsonQueueStore(tempDir)
        val file = File(tempDir, AtomicJsonQueueStore.DEFAULT_FILE_NAME)

        // 1) Corrupt JSON recovers cleanly and deletes corrupt file.
        file.writeText("{not valid json", Charsets.UTF_8)
        assertNull(store.load())
        assertFalse(file.exists())
        assertEquals(1, PersistenceDiagnostics.corruptRecoverCount.get())

        // 2) Unsupported schema version resets cleanly.
        file.writeText("""{"schemaVersion":99,"entries":[]}""", Charsets.UTF_8)
        assertNull(store.load())
        assertEquals(2, PersistenceDiagnostics.corruptRecoverCount.get())

        // 3) Missing entries array resets cleanly.
        file.writeText("""{"schemaVersion":1}""", Charsets.UTF_8)
        assertNull(store.load())
        assertEquals(3, PersistenceDiagnostics.corruptRecoverCount.get())

        // 4) Partial recovery: drops signed CDN URL, duplicate queueId, invalid scheme,
        //    missing sourceUrl; resets positionMs when currentQueueId was dropped!
        val mixed =
            """
            {
              "schemaVersion": 1,
              "savedAtEpochMs": 123456,
              "snapshotSeq": 5,
              "currentQueueId": "signed_bad",
              "positionMs": 55000,
              "repeatMode": "ONE",
              "shuffleEnabled": false,
              "entries": [
                {"queueId": "ok1", "sourceUrl": "https://www.youtube.com/watch?v=ok1", "title": "Good 1", "durationMs": 120000},
                {"queueId": "ok1", "sourceUrl": "https://www.youtube.com/watch?v=dup", "title": "Dup ID"},
                {"queueId": "signed_bad", "sourceUrl": "https://rr1.sn-test.googlevideo.com/videoplayback?expire=9999&signature=SECRET"},
                {"queueId": "token_bad", "sourceUrl": "https://music.example.com/track?token=SECRET_TOK"},
                {"queueId": "bad_scheme", "sourceUrl": "file:///etc/passwd"},
                {"queueId": "no_url", "sourceUrl": ""},
                {"queueId": "ok2", "sourceUrl": "https://www.youtube.com/watch?v=ok2", "title": "Good 2"}
              ]
            }
            """.trimIndent()
        file.writeText(mixed, Charsets.UTF_8)
        val recovered = store.load()!!
        assertEquals(listOf("ok1", "ok2"), recovered.entries.map { it.queueId })
        assertEquals("ok1", recovered.currentQueueId)
        assertEquals("Position from dropped track must NOT apply to ok1", 0L, recovered.positionMs)
        assertEquals(RepeatMode.ONE, recovered.repeatMode)
    }

    @Test
    fun queueManagerRestoreStatePreservesOrderDuplicatesAndValidShuffleCycle() {
        val mgr = PlaybackQueueManager(Random(42L))
        val a = entry("a", mediaId = "m1")
        val b = entry("b", mediaId = "m1") // legitimate duplicate
        val c = entry("c", mediaId = "m2")

        assertTrue(
            mgr.restoreState(
                restoredEntries = listOf(a, b, c),
                restoredCurrentQueueId = "b",
                restoredRepeatMode = RepeatMode.ALL,
                restoredShuffleEnabled = true,
                restoredShuffleOrder = listOf("b", "c", "a"),
                restoredShuffleIndex = 0,
            ),
        )
        assertEquals(listOf("a", "b", "c"), mgr.snapshot().entries.map { it.queueId })
        assertEquals("b", mgr.currentEntry()?.queueId)
        assertEquals(RepeatMode.ALL, mgr.repeatMode())
        assertTrue(mgr.shuffleEnabled())
        assertEquals(listOf("b", "c", "a"), mgr.shuffleOrderSnapshot())
        assertEquals("c", mgr.next()?.queueId)

        // Reject duplicate queueIds safely without corrupting existing queue.
        assertFalse(mgr.restoreState(listOf(a, a), "a", RepeatMode.OFF, false))
        assertEquals(3, mgr.size())
    }

    @Test
    fun serviceRestoresQueuePositionRepeatShuffleWithoutAutoPlayAndResolvesFreshStreamOnResume() {
        val store = AtomicJsonQueueStore(tempDir)
        val wav = generateSilentWav(durationMs = 2_500)
        val resolveCalls = CopyOnWriteArrayList<String>()
        val resolveCounter = AtomicInteger(0)

        val resolver =
            object : StreamResolver {
                override fun resolve(sourceUrl: String): CompletableFuture<ResolvedAudioStream> {
                    resolveCalls.add(sourceUrl)
                    val n = resolveCounter.incrementAndGet()
                    val id = sourceUrl.substringAfter("v=") + "_r$n"
                    return CompletableFuture.completedFuture(resolvedFor(id, durationS = 2.5))
                }
            }
        AnsimuzPlaybackService.testQueueStore = store
        AnsimuzPlaybackService.testStreamResolver = resolver
        AnsimuzPlaybackService.testDataSourceFactoryProvider =
            object : HttpDataSourceFactoryProvider {
                override fun create(
                    userAgent: String?,
                    requestHeaders: Map<String, String>,
                ): DataSource.Factory = DataSource.Factory { ByteArrayDataSource(wav) }
            }

        // Session 1: populate queue, reorder, enable shuffle/repeat, skip, then stop service.
        val c1 = AnsimuzPlaybackController(app)
        try {
            c1.connect().get(10L, TimeUnit.SECONDS)
            val e1 = entry("e1", mediaId = "v1")
            val e2 = entry("e2", mediaId = "v2")
            val e2Dup = entry("e2_dup", mediaId = "v2")
            val e3 = entry("e3", mediaId = "v3")

            c1.replaceQueue(listOf(e1, e2, e2Dup), startIndex = 0, autoPlay = false).get(5L, TimeUnit.SECONDS)
            c1.addQueueEntry(e3).get(5L, TimeUnit.SECONDS)
            c1.moveQueueEntry(3, 1).get(5L, TimeUnit.SECONDS) // e1, e3, e2, e2_dup
            c1.setShuffleEnabled(true).get(5L, TimeUnit.SECONDS)
            c1.setRepeatMode(RepeatMode.ALL).get(5L, TimeUnit.SECONDS)
            c1.skipToQueueEntry("e2_dup", autoPlay = false).get(5L, TimeUnit.SECONDS)
            AnsimuzPlaybackService.awaitPendingPersistenceForTest(2_000L)
            assertEquals("No stream should have been resolved with autoPlay=false", 0, resolveCalls.size)
        } finally {
            c1.release()
        }

        val playersAfterS1 = PlaybackServiceDiagnostics.totalPlayersCreated.get()
        stopServiceAndWait()

        // Inject a saved playback position of 1_200ms on e2_dup to verify exact position restoration.
        val saved = store.load()!!
        assertEquals(listOf("e1", "e3", "e2", "e2_dup"), saved.entries.map { it.queueId })
        assertEquals("e2_dup", saved.currentQueueId)
        assertTrue(store.saveSync(saved.copy(snapshotSeq = saved.snapshotSeq + 1L, positionMs = 1_200L)))

        // Session 2: recreate service and verify restoration WITHOUT auto-play or auto-resolve.
        resolveCalls.clear()
        val c2 = AnsimuzPlaybackController(app)
        try {
            c2.connect().get(10L, TimeUnit.SECONDS)
            awaitCondition(description = "restored queue published to controller") {
                c2.queueSnapshot().entries.size == 4
            }
            val q = c2.queueSnapshot()
            assertEquals(listOf("e1", "e3", "e2", "e2_dup"), q.entries.map { it.queueId })
            assertEquals("e2_dup", q.currentEntry?.queueId)
            assertTrue(q.shuffleEnabled)
            assertEquals(RepeatMode.ALL, q.repeatMode)
            assertEquals(1_200L, c2.snapshot().positionMs)
            assertEquals(PlaybackState.IDLE, c2.snapshot().state)
            assertFalse(c2.snapshot().isPlaying)
            assertEquals("Restoration must NOT eagerly resolve streams", 0, resolveCalls.size)
            assertEquals(playersAfterS1 + 1, PlaybackServiceDiagnostics.totalPlayersCreated.get())
            assertEquals(1, PlaybackServiceDiagnostics.activePlayerCount.get())

            // Explicitly resume -> MUST resolve a fresh stream for e2_dup.
            c2.playCurrentQueueEntry().get(5L, TimeUnit.SECONDS)
            awaitCondition(timeoutMs = 6_000L, description = "fresh stream playing after explicit resume") {
                c2.snapshot().state == PlaybackState.PLAYING
            }
            assertEquals(listOf("https://www.youtube.com/watch?v=v2"), resolveCalls.toList())
            assertTrue(
                "Expected restored playback to start near 1200ms, got ${c2.snapshot().positionMs}",
                c2.snapshot().positionMs >= 1_000L,
            )

            // Clear queue and confirm empty state persists across service recreation.
            c2.clearQueue().get(5L, TimeUnit.SECONDS)
        } finally {
            c2.release()
        }

        stopServiceAndWait()
        val clearedOnDisk = store.load()!!
        assertTrue(clearedOnDisk.entries.isEmpty())
        assertNull(clearedOnDisk.currentQueueId)
        assertEquals(0L, clearedOnDisk.positionMs)
    }

    @Test
    fun seekingRestoredIdleEntryUpdatesPositionAndStartsFromNewOffset() {
        val store = AtomicJsonQueueStore(tempDir)
        val wav = generateSilentWav(durationMs = 2_500)
        val resolveCalls = CopyOnWriteArrayList<String>()
        val resolver =
            object : StreamResolver {
                override fun resolve(sourceUrl: String): CompletableFuture<ResolvedAudioStream> {
                    resolveCalls.add(sourceUrl)
                    return CompletableFuture.completedFuture(resolvedFor("v1_seek", durationS = 2.5))
                }
            }
        AnsimuzPlaybackService.testQueueStore = store
        AnsimuzPlaybackService.testStreamResolver = resolver
        AnsimuzPlaybackService.testDataSourceFactoryProvider =
            object : HttpDataSourceFactoryProvider {
                override fun create(
                    userAgent: String?,
                    requestHeaders: Map<String, String>,
                ): DataSource.Factory = DataSource.Factory { ByteArrayDataSource(wav) }
            }

        val c1 = AnsimuzPlaybackController(app)
        try {
            c1.connect().get(10L, TimeUnit.SECONDS)
            c1
                .replaceQueue(
                    listOf(entry("e1", mediaId = "v1")),
                    startIndex = 0,
                    autoPlay = false,
                ).get(5L, TimeUnit.SECONDS)
            AnsimuzPlaybackService.awaitPendingPersistenceForTest(2_000L)
        } finally {
            c1.release()
        }
        stopServiceAndWait()

        val saved = store.load()!!
        assertTrue(store.saveSync(saved.copy(snapshotSeq = saved.snapshotSeq + 1L, positionMs = 1_500L)))

        val c2 = AnsimuzPlaybackController(app)
        try {
            c2.connect().get(10L, TimeUnit.SECONDS)
            awaitCondition(description = "restored entry with 1500ms position") {
                c2.queueSnapshot().currentEntry?.queueId == "e1" && c2.snapshot().positionMs == 1_500L
            }

            // Seek back to start while still IDLE (reproduces dragging seek bar after reopening app).
            c2.seekTo(0L)
            assertEquals(0L, c2.snapshot().positionMs)
            awaitCondition(description = "seek to 0 persisted without snapping back to 1500ms") {
                store.load()?.positionMs == 0L && c2.snapshot().positionMs == 0L
            }

            // Seek to another offset, then back to 0 before starting playback.
            c2.seekTo(400L)
            awaitCondition(description = "idle seek to 400ms reflected and persisted") {
                store.load()?.positionMs == 400L && c2.snapshot().positionMs == 400L
            }
            c2.seekTo(0L)
            awaitCondition(description = "idle seek back to 0ms reflected and persisted") {
                store.load()?.positionMs == 0L && c2.snapshot().positionMs == 0L
            }

            c2.playCurrentQueueEntry().get(5L, TimeUnit.SECONDS)
            awaitCondition(timeoutMs = 6_000L, description = "playback starts from seeked 0ms position") {
                c2.snapshot().state == PlaybackState.PLAYING
            }
            assertTrue(
                "Expected playback to start near 0ms after idle seek, got ${c2.snapshot().positionMs}",
                c2.snapshot().positionMs < 1_000L,
            )
            c2.clearQueue().get(5L, TimeUnit.SECONDS)
        } finally {
            c2.release()
        }
    }

    companion object {
        private const val TAG = "AnsimuzPersistBench"
    }
}
