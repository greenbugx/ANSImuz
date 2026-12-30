package com.greenbugx.ansimuz.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.history.ListeningHistoryDatabase
import com.greenbugx.ansimuz.music.MusicBackendErrorType
import com.greenbugx.ansimuz.music.MusicBackendException
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import kotlinx.coroutines.runBlocking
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * Permanent instrumentation tests for the in-memory playback queue,
 * [PlaybackQueueManager], on-demand stream resolution, stale-request
 * protection, bounded expired-stream recovery, and queue synchronization across
 * [AnsimuzPlaybackService], `MediaSession`, and [AnsimuzPlaybackController].
 *
 * The live multi-track test requires BOTH:
 * `-e youtube_url https://www.youtube.com/watch?v=...`
 * `-e second_youtube_url https://www.youtube.com/watch?v=...`
 * If fewer than two URLs are supplied, it is assumption-skipped and reported
 * explicitly as unverified.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackQueueAndServiceTest {
    private val app: AnsimuzApplication
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication

    @org.junit.Before
    fun setUp() {
        val dir = File(app.cacheDir, "pq_test_${System.nanoTime()}").apply { mkdirs() }
        AnsimuzPlaybackService.testQueueStore = AtomicJsonQueueStore(dir)
    }

    @After
    fun tearDown() {
        AnsimuzPlaybackService.testDataSourceFactoryProvider = null
        AnsimuzPlaybackService.testStreamResolver = null
        app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
        waitForServiceCleanup(5_000L)
        AnsimuzPlaybackService.awaitPendingPersistenceForTest(2_000L)
        AnsimuzPlaybackService.testQueueStore = null
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
        }
    }

    private fun waitForServiceCleanup(timeoutMs: Long = 5_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (PlaybackServiceDiagnostics.activeServiceCount.get() == 0 &&
                PlaybackServiceDiagnostics.activePlayerCount.get() == 0 &&
                PlaybackServiceDiagnostics.activeSessionCount.get() == 0
            ) {
                return
            }
            Thread.sleep(50L)
        }
    }

    private fun awaitCondition(
        timeoutMs: Long = 10_000L,
        pollMs: Long = 40L,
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

    private fun awaitPlayback(
        controller: AnsimuzPlaybackController,
        timeoutMs: Long = 10_000L,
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
            val current = mainSnapshot(controller)
            if (predicate(current)) return current
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw AssertionError(
                    "Timed out after ${timeoutMs}ms waiting for $description; " +
                        "playback=${mainSnapshot(controller)} queue=${controller.queueSnapshot()}",
                )
            }
            return matched.get()!!
        } finally {
            controller.removeListener(listener)
        }
    }

    private fun awaitQueue(
        controller: AnsimuzPlaybackController,
        timeoutMs: Long = 10_000L,
        description: String,
        predicate: (QueueSnapshot) -> Boolean,
    ): QueueSnapshot {
        val matched = AtomicReference<QueueSnapshot?>(null)
        val latch = CountDownLatch(1)
        val listener =
            QueueListener { snap ->
                if (predicate(snap) && matched.compareAndSet(null, snap)) {
                    latch.countDown()
                }
            }
        controller.addQueueListener(listener)
        try {
            val current = controller.queueSnapshot()
            if (predicate(current)) return current
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw AssertionError(
                    "Timed out after ${timeoutMs}ms waiting for $description; queue=${controller.queueSnapshot()}",
                )
            }
            return matched.get()!!
        } finally {
            controller.removeQueueListener(listener)
        }
    }

    private fun mainSnapshot(controller: AnsimuzPlaybackController): PlaybackSnapshot {
        var snap: PlaybackSnapshot? = null
        runOnMain { snap = controller.snapshot() }
        return snap!!
    }

    private fun entry(
        id: String,
        sourceUrl: String = "https://www.youtube.com/watch?v=$id",
        mediaId: String? = id,
        title: String? = "Track $id",
        artist: String? = "Artist $id",
        durationMs: Long? = 1_000L,
    ): QueueEntry =
        QueueEntry(
            queueId = id,
            sourceUrl = sourceUrl,
            mediaId = mediaId,
            title = title,
            artist = artist,
            durationMs = durationMs,
        )

    private fun resolvedFor(
        id: String,
        signedUrl: String = "https://stream.example.com/$id.wav?sig=SECRET_$id",
        expiresAt: Long? = null,
        durationS: Double = 1.0,
        headers: Map<String, String> = mapOf("X-Track" to id),
    ): ResolvedAudioStream =
        ResolvedAudioStream(
            url = signedUrl,
            headers = headers,
            expiresAtEpochSeconds = expiresAt,
            ext = "wav",
            audioCodec = "pcm_s16le",
            audioBitrateKbps = 256.0,
            durationSeconds = durationS,
            videoId = id,
            title = "Resolved $id",
            ytdlpVersion = "2026.11.23",
            jsRuntime = "bundled-quickjs",
            elapsedMs = 5L,
        )

    private fun generateSilentWav(
        durationMs: Int = 1_000,
        sampleRate: Int = 16_000,
    ): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val dataSize = ((byteRate * durationMs) / 1000) and -2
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

    private class ByteArrayDataSource(
        private val data: ByteArray,
    ) : BaseDataSource(false) {
        private var uri: Uri? = null
        private var pos = 0
        private var remaining = 0
        private var opened = false

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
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

    private class FailingDataSource(
        private val statusCode: Int,
    ) : BaseDataSource(true) {
        private var uri: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            throw HttpDataSource.InvalidResponseCodeException(
                statusCode,
                "HTTP $statusCode",
                null,
                emptyMap(),
                dataSpec,
                ByteArray(0),
            )
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int = C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = uri

        override fun close() {
            uri = null
        }
    }

    private class ControllableStreamResolver : StreamResolver {
        val calls = CopyOnWriteArrayList<String>()
        val pendingByUrl = ConcurrentHashMap<String, CopyOnWriteArrayList<CompletableFuture<ResolvedAudioStream>>>()
        var handler: ((String) -> CompletableFuture<ResolvedAudioStream>)? = null

        override fun resolve(sourceUrl: String): CompletableFuture<ResolvedAudioStream> {
            calls.add(sourceUrl)
            handler?.let { return it(sourceUrl) }
            val future = CompletableFuture<ResolvedAudioStream>()
            pendingByUrl.computeIfAbsent(sourceUrl) { CopyOnWriteArrayList() }.add(future)
            return future
        }

        fun complete(
            sourceUrl: String,
            stream: ResolvedAudioStream,
            callIndex: Int = 0,
        ) {
            pendingByUrl[sourceUrl]!![callIndex].complete(stream)
        }

        fun fail(
            sourceUrl: String,
            error: Throwable,
            callIndex: Int = 0,
        ) {
            pendingByUrl[sourceUrl]!![callIndex].completeExceptionally(error)
        }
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

    @Test
    fun queueModelsRedactSourceUrlAndAllowDuplicateMediaWithDistinctIds() {
        val a =
            QueueEntry.create(
                sourceUrl = "https://www.youtube.com/watch?v=sameVid",
                mediaId = "sameVid",
                title = "Same Song",
            )
        val b =
            QueueEntry.create(
                sourceUrl = "https://www.youtube.com/watch?v=sameVid",
                mediaId = "sameVid",
                title = "Same Song",
            )
        assertNotEquals(a.queueId, b.queueId)
        assertEquals(a.mediaId, b.mediaId)
        assertFalse(a.toString().contains("sameVid") && a.toString().contains("watch?v="))
        assertTrue(a.toString().contains("sourceUrl=<redacted>"))
    }

    @Test
    fun queueManagerMutationsPreserveIdentityAndRejectInvalidOps() {
        val mgr = PlaybackQueueManager(Random(1234L))

        // Empty queue invariants.
        val empty = mgr.snapshot()
        assertTrue(empty.entries.isEmpty())
        assertEquals(-1, empty.currentIndex)
        assertNull(empty.currentEntry)
        assertFalse(empty.hasNext)
        assertFalse(empty.hasPrevious)
        assertNull(mgr.next())
        assertEquals(PreviousOutcome.None, mgr.previous(0L))
        assertFalse(mgr.moveEntry(0, 1))
        assertFalse(mgr.removeAt(0).removed)

        // Replace + invalid startIndex + duplicate queueId.
        val a = entry("a")
        val b = entry("b")
        val c = entry("c")
        val dupMedia = QueueEntry(queueId = "a-dup", sourceUrl = a.sourceUrl, mediaId = a.mediaId, title = "A dup")
        assertFalse(mgr.replaceQueue(listOf(a, b), startIndex = 5))
        assertFalse(mgr.replaceQueue(listOf(a, a)))
        assertTrue(mgr.replaceQueue(listOf(a, b, dupMedia), startIndex = 1))
        assertEquals("b", mgr.currentEntry()?.queueId)
        assertEquals(1, mgr.currentIndex())

        // Add one, add batch, insert, reject duplicates/invalid indexes.
        assertFalse(mgr.addEntry(a))
        assertTrue(mgr.addEntry(c))
        assertFalse(mgr.insertEntry(-1, entry("x")))
        assertFalse(mgr.insertEntry(99, entry("x")))
        assertTrue(mgr.insertEntry(0, entry("z")))
        assertEquals("b", mgr.currentEntry()?.queueId)
        assertEquals(2, mgr.currentIndex())

        // Remove entry before current index preserves current identity.
        val removedBefore = mgr.removeEntry("z")
        assertTrue(removedBefore.removed)
        assertFalse(removedBefore.removedWasCurrent)
        assertEquals("b", mgr.currentEntry()?.queueId)
        assertEquals(1, mgr.currentIndex())

        // Move current entry updates currentIndex while preserving identity.
        assertTrue(mgr.moveEntry(1, 3))
        assertEquals("b", mgr.currentEntry()?.queueId)
        assertEquals(3, mgr.currentIndex())
        assertFalse(mgr.moveEntry(-1, 0))
        assertFalse(mgr.moveEntry(0, 99))

        // Remove current entry selects adjacent entry.
        val removedCurr = mgr.removeEntry("b")
        assertTrue(removedCurr.removed)
        assertTrue(removedCurr.removedWasCurrent)
        assertNotNull(removedCurr.nextEntry)

        // Clear resets completely.
        mgr.clear()
        val cleared = mgr.snapshot()
        assertTrue(cleared.entries.isEmpty())
        assertEquals(-1, cleared.currentIndex)
        assertNull(cleared.currentEntry)
    }

    @Test
    fun queueManagerNavigationRepeatModesAndPreviousThreshold() {
        val mgr = PlaybackQueueManager(Random(7L), previousRestartThresholdMs = 3_000L)
        val a = entry("a")
        val b = entry("b")
        val c = entry("c")
        mgr.replaceQueue(listOf(a, b, c), startIndex = 0)

        // Repeat OFF forward & boundaries.
        assertEquals("b", mgr.next()?.queueId)
        assertEquals("c", mgr.next()?.queueId)
        assertFalse(mgr.hasNext())
        assertNull(mgr.next())

        // Previous restarts current when beyond threshold; skips back otherwise.
        assertEquals(PreviousOutcome.RestartCurrent(c), mgr.previous(4_500L))
        assertEquals("c", mgr.currentEntry()?.queueId)
        assertEquals(PreviousOutcome.SkipTo(b), mgr.previous(1_500L))
        assertEquals(PreviousOutcome.SkipTo(a), mgr.previous(0L))
        assertFalse(mgr.hasPrevious())
        assertEquals(PreviousOutcome.RestartCurrent(a), mgr.previous(500L))

        // Repeat ONE: auto-advance replays current, manual next still advances.
        mgr.setRepeatMode(RepeatMode.ONE)
        assertEquals("a", mgr.next(forAutoAdvance = true)?.queueId)
        assertEquals("b", mgr.next(forAutoAdvance = false)?.queueId)
        assertEquals("b", mgr.next(forAutoAdvance = true)?.queueId)

        // Repeat ALL wraps cleanly both directions.
        mgr.setRepeatMode(RepeatMode.ALL)
        assertEquals("c", mgr.next()?.queueId)
        assertEquals("a", mgr.next()?.queueId)
        assertEquals(PreviousOutcome.SkipTo(c), mgr.previous(0L))
    }

    @Test
    fun queueManagerShuffleCycleEditsAndDisableRestoreOriginalOrder() {
        val mgr = PlaybackQueueManager(Random(42L))
        val items = (1..6).map { entry("t$it") }
        mgr.replaceQueue(items, startIndex = 2) // current = t3

        mgr.setShuffleEnabled(true)
        assertEquals("t3", mgr.currentEntry()?.queueId)
        assertTrue(mgr.snapshot().shuffleEnabled)

        // First cycle covers every track exactly once starting at t3.
        val cycle1 = mutableListOf("t3")
        while (true) {
            val nxt = mgr.next() ?: break
            cycle1.add(nxt.queueId)
        }
        assertEquals(6, cycle1.size)
        assertEquals(items.map { it.queueId }.toSet(), cycle1.toSet())

        // Repeat ALL wrap must not immediately replay last entry of cycle1.
        val lastOfCycle1 = mgr.currentEntry()!!.queueId
        mgr.setRepeatMode(RepeatMode.ALL)
        val firstOfCycle2 = mgr.next()!!.queueId
        assertNotEquals("Shuffle wrap replayed same track immediately", lastOfCycle1, firstOfCycle2)

        // Add & remove while shuffled keeps queue valid with zero duplicates.
        val extra = entry("t7")
        assertTrue(mgr.addEntry(extra))
        assertTrue(mgr.removeEntry("t1").removed)
        assertEquals(6, mgr.size())

        // Disabling shuffle preserves current entry and restores original order.
        val currentBeforeDisable = mgr.currentEntry()!!.queueId
        mgr.setShuffleEnabled(false)
        assertEquals(currentBeforeDisable, mgr.currentEntry()?.queueId)
        assertEquals(
            listOf("t2", "t3", "t4", "t5", "t6", "t7"),
            mgr.snapshot().entries.map { it.queueId },
        )
    }

    @Test
    fun serviceOnDemandResolutionStaleCancellationAndErrorsWorkCleanly() {
        PlaybackServiceDiagnostics.resetForTest()
        val wav = generateSilentWav(durationMs = 1_500)
        val resolver = ControllableStreamResolver()
        AnsimuzPlaybackService.testStreamResolver = resolver
        AnsimuzPlaybackService.testDataSourceFactoryProvider =
            object : HttpDataSourceFactoryProvider {
                override fun create(
                    userAgent: String?,
                    requestHeaders: Map<String, String>,
                ): DataSource.Factory = DataSource.Factory { ByteArrayDataSource(wav) }
            }

        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)

            val a = entry("a")
            val b = entry("b")
            val c = entry("c")
            controller.replaceQueue(listOf(a, b, c), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)

            // Only track A should be requested (no pre-resolution of entire queue!).
            awaitCondition(description = "track A resolve started") { resolver.calls.contains(a.sourceUrl) }
            assertEquals(listOf(a.sourceUrl), resolver.calls.toList())
            assertTrue(controller.queueSnapshot().isResolving)
            assertEquals("a", controller.queueSnapshot().resolvingQueueId)

            // Rapidly skip to B while A is still unresolved.
            controller.next().get(10L, TimeUnit.SECONDS)
            awaitCondition(description = "track B resolve started") { resolver.calls.contains(b.sourceUrl) }
            assertEquals("b", controller.queueSnapshot().currentEntry?.queueId)

            // Complete B first -> B plays; late completion of A must be ignored!
            resolver.complete(b.sourceUrl, resolvedFor("b"))
            awaitPlayback(controller, description = "track B PLAYING") {
                it.state == PlaybackState.PLAYING && it.activeStream?.videoId == "b"
            }
            resolver.complete(a.sourceUrl, resolvedFor("a"))
            Thread.sleep(250L)
            assertEquals("b", mainSnapshot(controller).activeStream?.videoId)
            assertEquals("b", controller.queueSnapshot().currentEntry?.queueId)

            // Skip to C, remove C while resolving -> queue selects adjacent entry cleanly.
            controller.next().get(10L, TimeUnit.SECONDS)
            awaitCondition(description = "track C resolve started") { resolver.calls.contains(c.sourceUrl) }
            controller.removeQueueEntry("c").get(10L, TimeUnit.SECONDS)
            assertFalse(controller.queueSnapshot().entries.any { it.queueId == "c" })

            // Failed resolution reports sanitized error with no secret URL leakage.
            val bad = entry("bad", sourceUrl = "https://www.youtube.com/watch?v=BAD_SECRET_ID")
            controller.replaceQueue(listOf(bad), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)
            awaitCondition(description = "bad resolve started") { resolver.calls.contains(bad.sourceUrl) }
            resolver.fail(
                bad.sourceUrl,
                MusicBackendException(
                    MusicBackendErrorType.INVALID_URL,
                    "Rejected https://stream.example.com/SECRET_URL_LEAK",
                ),
            )
            val errSnap =
                awaitPlayback(controller, description = "sanitized resolution error") {
                    it.state == PlaybackState.ERROR && it.lastError?.kind == PlaybackErrorKind.INVALID_STREAM
                }
            assertFalse(errSnap.lastError!!.message.contains("SECRET_URL_LEAK"))
            assertFalse(controller.queueSnapshot().isResolving)
            assertFalse(controller.queueSnapshot().toString().contains("SECRET_URL_LEAK"))

            // Clearing queue leaves player IDLE and empty.
            controller.clearQueue().get(10L, TimeUnit.SECONDS)
            val cleared = awaitQueue(controller, description = "queue cleared") { it.entries.isEmpty() }
            assertEquals(-1, cleared.currentIndex)
            assertEquals(PlaybackState.IDLE, mainSnapshot(controller).state)

            // Service destruction during an in-flight resolve cleans up safely.
            val hang = entry("hang")
            controller.replaceQueue(listOf(hang), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)
            awaitCondition(description = "hang resolve started") { resolver.calls.contains(hang.sourceUrl) }
            controller.release()
            app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
            waitForServiceCleanup(5_000L)
            assertEquals(0, PlaybackServiceDiagnostics.activeServiceCount.get())
            assertEquals(0, PlaybackServiceDiagnostics.activePlayerCount.get())
            assertEquals(0, PlaybackServiceDiagnostics.activeSessionCount.get())
            // Late completion after destroy must not crash.
            resolver.complete(hang.sourceUrl, resolvedFor("hang"))
            Thread.sleep(150L)
        } finally {
            controller.release()
        }
    }

    @Test
    fun serviceExpiredStreamRecoveryRetriesAtMostOnceAndIgnoresNonExpired403() {
        PlaybackServiceDiagnostics.resetForTest()
        val wav = generateSilentWav(durationMs = 1_200)
        val attemptCounter = AtomicInteger(0)
        val resolver = ControllableStreamResolver()
        val nowEpoch = System.currentTimeMillis() / 1000L

        resolver.handler = { url ->
            val n = attemptCounter.incrementAndGet()
            when {
                url.contains("recover") && n == 1 ->
                    CompletableFuture.completedFuture(resolvedFor("recover-old", expiresAt = nowEpoch - 10L))
                url.contains("recover") && n == 2 ->
                    CompletableFuture.completedFuture(resolvedFor("recover-ok", expiresAt = nowEpoch + 3600L))
                url.contains("always-expired") ->
                    CompletableFuture.completedFuture(resolvedFor("always-expired", expiresAt = nowEpoch - 10L))
                else ->
                    CompletableFuture.completedFuture(resolvedFor("not-expired", expiresAt = nowEpoch + 3600L))
            }
        }
        AnsimuzPlaybackService.testStreamResolver = resolver
        AnsimuzPlaybackService.testDataSourceFactoryProvider =
            object : HttpDataSourceFactoryProvider {
                override fun create(
                    userAgent: String?,
                    requestHeaders: Map<String, String>,
                ): DataSource.Factory =
                    DataSource.Factory {
                        if (attemptCounter.get() == 1 || resolver.calls.lastOrNull()?.contains("recover") != true) {
                            FailingDataSource(403)
                        } else {
                            ByteArrayDataSource(wav)
                        }
                    }
            }

        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)

            // 1) Expired stream -> retries once -> recovers cleanly to PLAYING.
            val recover = entry("recover", sourceUrl = "https://www.youtube.com/watch?v=recover")
            controller.replaceQueue(listOf(recover), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)
            awaitPlayback(controller, description = "recovered PLAYING") {
                it.state == PlaybackState.PLAYING && it.activeStream?.videoId == "recover"
            }
            assertEquals(1, PlaybackServiceDiagnostics.expiredRetryCount.get())
            assertEquals(2, attemptCounter.get())

            // 2) Non-expired stream returning HTTP 403 -> NOW refreshes once per spec
            // (regardless of declared expiresAtEpochSeconds), then surfaces HTTP_AUTH_ERROR.
            val beforeNonExp = PlaybackServiceDiagnostics.expiredRetryCount.get()
            val nonExp = entry("not-expired", sourceUrl = "https://www.youtube.com/watch?v=not-expired")
            controller.replaceQueue(listOf(nonExp), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)
            awaitPlayback(controller, description = "non-expired HTTP_AUTH_ERROR after 1 refresh") {
                it.state == PlaybackState.ERROR &&
                    it.lastError?.kind == PlaybackErrorKind.HTTP_AUTH_ERROR &&
                    it.lastError?.httpStatusCode == 403
            }
            Thread.sleep(200L)
            assertEquals(beforeNonExp + 1, PlaybackServiceDiagnostics.expiredRetryCount.get())

            // 3) Always-expired stream -> retries at most once, then surfaces HTTP_AUTH_ERROR.
            val beforeAlways = PlaybackServiceDiagnostics.expiredRetryCount.get()
            val always = entry("always-expired", sourceUrl = "https://www.youtube.com/watch?v=always-expired")
            controller.replaceQueue(listOf(always), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)
            awaitPlayback(controller, description = "always-expired terminal HTTP_AUTH_ERROR") {
                it.state == PlaybackState.ERROR &&
                    it.lastError?.kind == PlaybackErrorKind.HTTP_AUTH_ERROR &&
                    it.lastError?.httpStatusCode == 403
            }
            Thread.sleep(200L)
            assertEquals(beforeAlways + 1, PlaybackServiceDiagnostics.expiredRetryCount.get())
        } finally {
            controller.release()
        }
    }

    @Test
    fun serviceAutoAdvancesAcrossRepeatModesAndSyncsControllerAndSession() {
        val wav = generateSilentWav(durationMs = 800)
        val resolver = ControllableStreamResolver()
        resolver.handler = { url ->
            val id = url.substringAfter("v=")
            CompletableFuture.completedFuture(resolvedFor(id, durationS = 0.8))
        }
        AnsimuzPlaybackService.testStreamResolver = resolver
        AnsimuzPlaybackService.testDataSourceFactoryProvider =
            object : HttpDataSourceFactoryProvider {
                override fun create(
                    userAgent: String?,
                    requestHeaders: Map<String, String>,
                ): DataSource.Factory = DataSource.Factory { ByteArrayDataSource(wav) }
            }

        val controller = AnsimuzPlaybackController(app)
        // Verify disconnected queue commands fail explicitly without hanging.
        try {
            controller.addQueueEntry(entry("x")).get(2L, TimeUnit.SECONDS)
            fail("Expected disconnected queue command to fail")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is IllegalStateException)
        }

        val token = SessionToken(app, ComponentName(app, AnsimuzPlaybackService::class.java))
        val inspectorFuture = MediaController.Builder(app, token).buildAsync()
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)
            val inspector = inspectorFuture.get(10L, TimeUnit.SECONDS)

            val t1 = entry("t1")
            val t2 = entry("t2")
            controller.replaceQueue(listOf(t1, t2), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)
            awaitPlayback(controller, description = "t1 PLAYING") {
                it.state == PlaybackState.PLAYING && it.activeStream?.videoId == "t1"
            }

            // Confirm MediaSession exposes standard queue-backed Next/Previous/Shuffle/Repeat commands.
            runOnMain {
                assertTrue(inspector.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT))
                assertTrue(inspector.availableCommands.contains(Player.COMMAND_SET_SHUFFLE_MODE))
                assertTrue(inspector.availableCommands.contains(Player.COMMAND_SET_REPEAT_MODE))
                assertEquals("Artist t1", inspector.mediaMetadata.artist?.toString())
                assertEquals("Track t1", inspector.mediaMetadata.title?.toString())
            }

            // Verify trust policy rejects external UIDs and the system notification controller.
            assertTrue(
                AnsimuzPlaybackService.isTrustedUid(
                    controllerUid = 10001,
                    isNotificationController = false,
                    myUid = 10001,
                ),
            )
            assertFalse(
                AnsimuzPlaybackService.isTrustedUid(
                    controllerUid = 10002,
                    isNotificationController = false,
                    myUid = 10001,
                ),
            )
            assertFalse(
                AnsimuzPlaybackService.isTrustedUid(
                    controllerUid = 10001,
                    isNotificationController = true,
                    myUid = 10001,
                ),
            )

            // Repeat OFF: auto-advances t1 -> t2, then stops at ENDED on t2.
            awaitPlayback(controller, timeoutMs = 8_000L, description = "auto-advance to t2") {
                it.activeStream?.videoId == "t2" &&
                    (it.state == PlaybackState.PLAYING || it.state == PlaybackState.ENDED)
            }
            awaitPlayback(controller, timeoutMs = 8_000L, description = "t2 ENDED under Repeat OFF") {
                it.activeStream?.videoId == "t2" && it.state == PlaybackState.ENDED
            }
            assertEquals(1, controller.queueSnapshot().currentIndex)

            // Repeat ALL: wrap t2 -> t1 cleanly via next().
            controller.setRepeatMode(RepeatMode.ALL).get(5L, TimeUnit.SECONDS)
            awaitQueue(controller, description = "repeat ALL reflected") { it.repeatMode == RepeatMode.ALL }
            controller.next().get(5L, TimeUnit.SECONDS)
            awaitPlayback(controller, timeoutMs = 8_000L, description = "wrapped to t1") {
                it.activeStream?.videoId == "t1" && it.state == PlaybackState.PLAYING
            }

            // Repeat ONE: current track replays without advancing to t2.
            controller.setRepeatMode(RepeatMode.ONE).get(5L, TimeUnit.SECONDS)
            awaitQueue(controller, description = "repeat ONE reflected") { it.repeatMode == RepeatMode.ONE }
            val callsBeforeRepeatOne = resolver.calls.size
            Thread.sleep(1_400L)
            assertEquals("t1", controller.queueSnapshot().currentEntry?.queueId)
            assertEquals(
                "Repeat ONE should replay active stream without extra resolve",
                callsBeforeRepeatOne,
                resolver.calls.size,
            )

            // Shuffle toggle propagates cleanly.
            controller.setShuffleEnabled(true).get(5L, TimeUnit.SECONDS)
            awaitQueue(controller, description = "shuffle enabled reflected") { it.shuffleEnabled }

            // Measure large synthetic queue (200 entries) latency and RSS impact.
            val largeQueue = (1..200).map { entry("big$it") }
            val tReplace = System.nanoTime()
            controller.replaceQueue(largeQueue, startIndex = 0, autoPlay = false).get(10L, TimeUnit.SECONDS)
            val replaceMs = (System.nanoTime() - tReplace) / 1_000_000L
            awaitQueue(controller, description = "200-entry queue received") { it.entries.size == 200 }
            Log.i(
                BENCH_TAG,
                "largeQueue200 replaceMs=${replaceMs}ms " +
                    "dispatchMs=${PlaybackServiceDiagnostics.lastQueueDispatchMs}ms " +
                    "vmHwmKb=${peakRssKb()}",
            )

            // Reconnect restores latest queue snapshot cleanly.
            controller.release()
            val controller2 = AnsimuzPlaybackController(app)
            try {
                controller2.connect().get(10L, TimeUnit.SECONDS)
                val restored = controller2.queueSnapshot()
                assertEquals(200, restored.entries.size)
                assertEquals(0, restored.currentIndex)
                assertEquals(RepeatMode.ONE, restored.repeatMode)
                assertTrue(restored.shuffleEnabled)
            } finally {
                controller2.release()
            }
        } finally {
            runOnMain { MediaController.releaseFuture(inspectorFuture) }
            controller.release()
        }
    }

    @Test
    fun liveMultiTrackQueueNavigationAndBackgroundReconnect() {
        val url1 = InstrumentationRegistry.getArguments().getString("youtube_url")?.trim()
        val url2 = InstrumentationRegistry.getArguments().getString("second_youtube_url")?.trim()
        assumeTrue(
            "Provide both -e youtube_url and -e second_youtube_url to verify live multi-track queue navigation",
            !url1.isNullOrEmpty() && !url2.isNullOrEmpty(),
        )

        PlaybackServiceDiagnostics.resetForTest()
        val controller1 = AnsimuzPlaybackController(app)
        var controller2: AnsimuzPlaybackController? = null
        try {
            controller1.connect().get(10L, TimeUnit.SECONDS)
            val first = QueueEntry.create(sourceUrl = url1!!, title = "Live Queue #1")
            val second = QueueEntry.create(sourceUrl = url2!!, title = "Live Queue #2")

            val tSelect = System.nanoTime()
            controller1.replaceQueue(listOf(first), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)
            val ready1 =
                awaitPlayback(controller1, timeoutMs = 60_000L, description = "live track 1 PLAYING") {
                    it.state == PlaybackState.PLAYING || it.state == PlaybackState.ERROR
                }
            val selectToPlay1Ms = (System.nanoTime() - tSelect) / 1_000_000L
            assertEquals("Track 1 failed: ${ready1.lastError}", PlaybackState.PLAYING, ready1.state)

            controller1.addQueueEntry(second).get(10L, TimeUnit.SECONDS)
            awaitQueue(controller1, description = "second track queued") { it.entries.size == 2 && it.hasNext }

            val tNext = System.nanoTime()
            controller1.next().get(10L, TimeUnit.SECONDS)
            val track1VideoId = ready1.activeStream?.videoId
            val track1Gen = ready1.streamGeneration
            val playing2 =
                awaitPlayback(controller1, timeoutMs = 60_000L, description = "live track 2 PLAYING") {
                    val q = controller1.queueSnapshot()
                    (
                        it.state == PlaybackState.PLAYING &&
                            q.currentIndex == 1 &&
                            !q.isResolving &&
                            it.streamGeneration > track1Gen &&
                            it.activeStream?.videoId != null &&
                            it.activeStream.videoId != track1VideoId
                    ) ||
                        it.state == PlaybackState.ERROR
                }
            val nextToPlay2Ms = (System.nanoTime() - tNext) / 1_000_000L
            assertEquals("Track 2 failed: ${playing2.lastError}", PlaybackState.PLAYING, playing2.state)
            assertEquals(1, controller1.queueSnapshot().currentIndex)
            assertNotEquals("Track 2 must resolve a distinct videoId", track1VideoId, playing2.activeStream?.videoId)

            Log.i(
                BENCH_TAG,
                "liveQueue track1=$track1VideoId track2=${playing2.activeStream?.videoId} " +
                    "selectToPlay1Ms=${selectToPlay1Ms}ms nextToPlay2Ms=${nextToPlay2Ms}ms " +
                    "lastResolveMs=${PlaybackServiceDiagnostics.lastResolveDurationMs}ms " +
                    "dispatchMs=${PlaybackServiceDiagnostics.lastQueueDispatchMs}ms vmHwmKb=${peakRssKb()}",
            )

            controller1.setRepeatMode(RepeatMode.ALL).get(5L, TimeUnit.SECONDS)
            controller1.setShuffleEnabled(true).get(5L, TimeUnit.SECONDS)
            awaitQueue(controller1, description = "repeat/shuffle updated") {
                it.repeatMode == RepeatMode.ALL && it.shuffleEnabled
            }

            // Disconnect while playing, reconnect, verify queue & playback preserved.
            val posBefore = mainSnapshot(controller1).positionMs
            controller1.release()
            Thread.sleep(1_500L)
            controller2 = AnsimuzPlaybackController(app)
            controller2.connect().get(10L, TimeUnit.SECONDS)
            val reconnectedPlay =
                awaitPlayback(controller2, timeoutMs = 8_000L, description = "reconnected PLAYING") {
                    it.state == PlaybackState.PLAYING
                }
            assertEquals(2, controller2.queueSnapshot().entries.size)
            assertTrue(reconnectedPlay.positionMs >= posBefore)

            // Exercise previous navigation.
            controller2.previous().get(5L, TimeUnit.SECONDS)
            awaitCondition(timeoutMs = 15_000L, description = "previous action processed") {
                val q = controller2.queueSnapshot()
                q.currentIndex == 0 || mainSnapshot(controller2).positionMs <= 3_500L
            }

            // Clear queue and stop service cleanly.
            controller2.clearQueue().get(5L, TimeUnit.SECONDS)
            awaitQueue(controller2, description = "live queue cleared") { it.entries.isEmpty() }
            assertEquals(PlaybackState.IDLE, mainSnapshot(controller2).state)
        } finally {
            controller1.release()
            controller2?.release()
            app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
            waitForServiceCleanup(5_000L)
            assertEquals(0, PlaybackServiceDiagnostics.activeServiceCount.get())
            assertEquals(0, PlaybackServiceDiagnostics.activePlayerCount.get())
            assertEquals(0, PlaybackServiceDiagnostics.activeSessionCount.get())
        }
    }

    @Test
    fun serviceBackgroundPrefetchesUpcomingQueueTracksOnlyAndCancelsOnQueueChange() {
        PlaybackServiceDiagnostics.resetForTest()
        val wav = generateSilentWav(durationMs = 5_000)
        val resolveCalls = CopyOnWriteArrayList<String>()
        val prefetchCalls = CopyOnWriteArrayList<String>()
        val resolver =
            object : StreamResolver {
                override fun resolve(sourceUrl: String): CompletableFuture<ResolvedAudioStream> {
                    resolveCalls.add(sourceUrl)
                    val id = sourceUrl.substringAfter("v=")
                    return CompletableFuture.completedFuture(resolvedFor(id, durationS = 5.0))
                }

                override fun prefetch(sourceUrl: String): CompletableFuture<ResolvedAudioStream> {
                    prefetchCalls.add(sourceUrl)
                    val id = sourceUrl.substringAfter("v=")
                    return CompletableFuture.completedFuture(resolvedFor(id, durationS = 5.0))
                }
            }
        AnsimuzPlaybackService.testStreamResolver = resolver
        AnsimuzPlaybackService.testDataSourceFactoryProvider =
            object : HttpDataSourceFactoryProvider {
                override fun create(
                    userAgent: String?,
                    requestHeaders: Map<String, String>,
                ): DataSource.Factory = DataSource.Factory { ByteArrayDataSource(wav) }
            }

        val controller = AnsimuzPlaybackController(app)
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)

            val s1 = entry("s1")
            val s2 = entry("s2")
            val s3 = entry("s3")
            val s4 = entry("s4")
            val s5 = entry("s5")
            controller
                .replaceQueue(listOf(s1, s2, s3, s4, s5), startIndex = 0, autoPlay = true)
                .get(10L, TimeUnit.SECONDS)

            awaitPlayback(controller, description = "s1 PLAYING") {
                it.state == PlaybackState.PLAYING && it.activeStream?.videoId == "s1"
            }
            // Wait past the 2s settle delay + staggered prefetch for up to 3 upcoming queue tracks.
            awaitCondition(timeoutMs = 8_000L, description = "upcoming 3 queue tracks prefetched") {
                prefetchCalls.containsAll(listOf(s2.sourceUrl, s3.sourceUrl, s4.sourceUrl))
            }
            assertEquals(listOf(s1.sourceUrl), resolveCalls.toList())
            assertEquals(
                listOf(s2.sourceUrl, s3.sourceUrl, s4.sourceUrl),
                prefetchCalls.toList(),
            )
            assertFalse(
                "Track beyond lookahead window must not be prefetched yet",
                prefetchCalls.contains(s5.sourceUrl),
            )

            // Removing s2 brings s5 into the top-3 upcoming window.
            controller.removeQueueEntry("s2").get(10L, TimeUnit.SECONDS)
            awaitCondition(timeoutMs = 5_000L, description = "s5 prefetched after s2 removed") {
                prefetchCalls.contains(s5.sourceUrl)
            }

            // Switching to Repeat ONE stops any further upcoming prefetching.
            controller.setRepeatMode(RepeatMode.ONE).get(5L, TimeUnit.SECONDS)
            awaitQueue(controller, description = "repeat ONE active") { it.repeatMode == RepeatMode.ONE }
            val countAtRepeatOne = prefetchCalls.size
            controller.addQueueEntry(entry("s6")).get(5L, TimeUnit.SECONDS)
            Thread.sleep(900L)
            assertEquals("Repeat ONE should not prefetch newly added tracks", countAtRepeatOne, prefetchCalls.size)
        } finally {
            controller.release()
        }
    }

    @Test
    fun notificationControlsReserveTransportSlotsAndToggleShuffleAndLikeState() {
        val wav = generateSilentWav(durationMs = 5_000)
        AnsimuzPlaybackService.testStreamResolver =
            object : StreamResolver {
                override fun resolve(sourceUrl: String): CompletableFuture<ResolvedAudioStream> {
                    val id = sourceUrl.substringAfter("v=")
                    return CompletableFuture.completedFuture(resolvedFor(id, durationS = 5.0))
                }
            }
        AnsimuzPlaybackService.testDataSourceFactoryProvider =
            object : HttpDataSourceFactoryProvider {
                override fun create(
                    userAgent: String?,
                    requestHeaders: Map<String, String>,
                ): DataSource.Factory = DataSource.Factory { ByteArrayDataSource(wav) }
            }

        val trackId = "notif_test_${System.nanoTime()}"
        val dao = ListeningHistoryDatabase.getInstance(app).listeningHistoryDao()
        val uiPrefs = app.getSharedPreferences("ansimuz_ui_prefs", Context.MODE_PRIVATE)
        val controller = AnsimuzPlaybackController(app)
        val token = SessionToken(app, ComponentName(app, AnsimuzPlaybackService::class.java))
        val inspectorFuture = MediaController.Builder(app, token).buildAsync()
        var inspector: MediaController? = null
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)
            val activeInspector = inspectorFuture.get(10L, TimeUnit.SECONDS)
            inspector = activeInspector

            val single = entry(trackId)
            controller.replaceQueue(listOf(single), startIndex = 0, autoPlay = true).get(10L, TimeUnit.SECONDS)
            awaitPlayback(controller, description = "single track PLAYING") {
                it.state == PlaybackState.PLAYING && it.activeStream?.videoId == trackId
            }

            // Even on a single-track queue where COMMAND_SEEK_TO_NEXT is removed,
            // both slot reservations must stay true so controls never shift left.
            runOnMain {
                assertFalse(activeInspector.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT))
                assertTrue(
                    activeInspector.sessionExtras.getBoolean(
                        MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV,
                        false,
                    ),
                )
                assertTrue(
                    activeInspector.sessionExtras.getBoolean(
                        MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT,
                        false,
                    ),
                )
                val prefs = activeInspector.mediaButtonPreferences
                assertEquals(2, prefs.size)
                assertEquals(
                    PlaybackSessionContract.ACTION_NOTIFICATION_TOGGLE_SHUFFLE,
                    prefs[0].sessionCommand?.customAction,
                )
                assertEquals(CommandButton.ICON_SHUFFLE_OFF, prefs[0].icon)
                assertEquals(
                    PlaybackSessionContract.ACTION_NOTIFICATION_TOGGLE_LIKE,
                    prefs[1].sessionCommand?.customAction,
                )
                assertEquals(CommandButton.ICON_HEART_UNFILLED, prefs[1].icon)
            }

            // Trigger notification Shuffle custom command and confirm queue state + button icon update.
            val shuffleResult =
                runBlockingOnMain(activeInspector) { mc ->
                    mc.sendCustomCommand(
                        PlaybackSessionContract.COMMAND_NOTIFICATION_TOGGLE_SHUFFLE,
                        Bundle.EMPTY,
                    )
                }
            assertEquals(SessionResult.RESULT_SUCCESS, shuffleResult.resultCode)
            awaitQueue(controller, description = "shuffle toggled via notification command") { it.shuffleEnabled }
            awaitCondition(description = "notification shuffle button switched to ON") {
                var isOn = false
                runOnMain {
                    isOn = activeInspector.mediaButtonPreferences.firstOrNull()?.icon == CommandButton.ICON_SHUFFLE_ON
                }
                isOn
            }

            // Trigger notification Like custom command and confirm Room + SharedPrefs + button icon update.
            val likeResult =
                runBlockingOnMain(activeInspector) { mc ->
                    mc.sendCustomCommand(
                        PlaybackSessionContract.COMMAND_NOTIFICATION_TOGGLE_LIKE,
                        Bundle.EMPTY,
                    )
                }
            assertEquals(SessionResult.RESULT_SUCCESS, likeResult.resultCode)
            awaitCondition(description = "Room liked_song updated from notification") {
                runBlocking {
                    dao.likedSongsSnapshot(20).any { it.trackKey == trackId }
                }
            }
            awaitCondition(description = "uiPrefs liked_track_keys updated from notification") {
                uiPrefs.getStringSet("liked_track_keys", null)?.contains(trackId) == true
            }
            awaitCondition(description = "notification heart button switched to FILLED") {
                var isFilled = false
                runOnMain {
                    isFilled =
                        activeInspector.mediaButtonPreferences.getOrNull(1)?.icon == CommandButton.ICON_HEART_FILLED
                }
                isFilled
            }
        } finally {
            runBlocking {
                dao.deleteLikedSong(trackId)
            }
            val currentKeys = uiPrefs.getStringSet("liked_track_keys", null)?.toSet().orEmpty()
            if (trackId in currentKeys) {
                uiPrefs.edit().putStringSet("liked_track_keys", currentKeys - trackId).apply()
            }
            runOnMain {
                inspector?.release()
            }
            controller.release()
        }
    }

    private fun <T> runBlockingOnMain(
        controller: MediaController,
        block: (MediaController) -> com.google.common.util.concurrent.ListenableFuture<T>,
    ): T {
        val ref = AtomicReference<com.google.common.util.concurrent.ListenableFuture<T>>()
        runOnMain {
            ref.set(block(controller))
        }
        return ref.get().get(5L, TimeUnit.SECONDS)
    }

    companion object {
        private const val BENCH_TAG = "AnsimuzQueueBench"
    }
}
