package com.greenbugx.ansimuz.playback

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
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
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.app.MainActivity
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Permanent instrumentation tests for [AnsimuzPlaybackService] and
 * [AnsimuzPlaybackController].
 *
 * Offline lifecycle tests use deterministic in-process WAV PCM media via
 * [AnsimuzPlaybackService.testDataSourceFactoryProvider] without weakening
 * production HTTPS validation or requiring network access.
 *
 * The live background playback test runs only when supplied with:
 * `-e youtube_url https://www.youtube.com/watch?v=...`
 * Without `youtube_url`, it is assumption-skipped and must be reported as
 * unverified rather than passed.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class AnsimuzPlaybackServiceTest {
    private val app: AnsimuzApplication
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication

    @After
    fun tearDown() {
        AnsimuzPlaybackService.testDataSourceFactoryProvider = null
        app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
        waitForServiceCleanup(timeoutMs = 5_000L)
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
        pollMs: Long = 50L,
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

    private fun awaitSnapshot(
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
                    "Timed out after ${timeoutMs}ms waiting for $description; last=${mainSnapshot(controller)}",
                )
            }
            return matched.get()!!
        } finally {
            controller.removeListener(listener)
        }
    }

    private fun mainSnapshot(controller: AnsimuzPlaybackController): PlaybackSnapshot {
        var snap: PlaybackSnapshot? = null
        runOnMain { snap = controller.snapshot() }
        return snap!!
    }

    private fun fakeStream(
        url: String = "https://stream.example.com/audio.wav?sig=service-secret-token",
        headers: Map<String, String> = emptyMap(),
        ext: String? = "wav",
        videoId: String? = "svc-track-1",
        title: String? = "Service Test Track",
        durationSeconds: Double? = 6.0,
    ): ResolvedAudioStream =
        ResolvedAudioStream(
            url = url,
            headers = headers,
            expiresAtEpochSeconds = null,
            ext = ext,
            audioCodec = "pcm_s16le",
            audioBitrateKbps = 256.0,
            durationSeconds = durationSeconds,
            videoId = videoId,
            title = title,
            ytdlpVersion = "2026.11.23",
            jsRuntime = "bundled-quickjs",
            elapsedMs = 1L,
        )

    private fun generateSilentWav(
        durationSeconds: Int = 6,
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

    private class FailingDataSource(
        private val failureFactory: (DataSpec) -> IOException,
    ) : BaseDataSource(true) {
        private var uri: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            throw failureFactory(dataSpec)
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

    private data class CapturedHeaders(
        val userAgent: String?,
        val requestHeaders: Map<String, String>,
    )

    private class RecordingFactoryProvider(
        private val dataSourceFactory: () -> DataSource,
    ) : HttpDataSourceFactoryProvider {
        val captured = CopyOnWriteArrayList<CapturedHeaders>()

        override fun create(
            userAgent: String?,
            requestHeaders: Map<String, String>,
        ): DataSource.Factory {
            captured.add(CapturedHeaders(userAgent, LinkedHashMap(requestHeaders)))
            return DataSource.Factory { dataSourceFactory() }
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

    private fun logNotificationStatus(label: String) {
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val active = nm.activeNotifications
        val mediaNotif =
            active.firstOrNull { n ->
                n.notification.category == Notification.CATEGORY_TRANSPORT ||
                    n.notification.extras
                        .getString(Notification.EXTRA_TEMPLATE)
                        ?.contains("MediaStyle") == true ||
                    n.id == 1001
            }
        Log.i(
            BENCH_TAG,
            "$label notificationsEnabled=${nm.areNotificationsEnabled()} activeCount=${active.size} " +
                "hasMediaNotification=${mediaNotif != null} id=${mediaNotif?.id} " +
                "channel=${mediaNotif?.notification?.channelId} " +
                "title=${mediaNotif?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)} " +
                "actions=${mediaNotif?.notification?.actions?.size ?: 0}",
        )
    }

    @Test
    fun serviceCreatesSinglePlayerAndControllerConnectsWithoutBlockingMainThread() {
        PlaybackServiceDiagnostics.resetForTest()
        val controller = AnsimuzPlaybackController(app)
        try {
            val mainElapsedMs = AtomicLong(-1L)
            val completedImmediately = AtomicBoolean(true)
            val futureRef = arrayOfNulls<CompletableFuture<Unit>>(1)
            val posted = CountDownLatch(1)

            Handler(Looper.getMainLooper()).post {
                val t0 = System.nanoTime()
                val f = controller.connect()
                mainElapsedMs.set((System.nanoTime() - t0) / 1_000_000L)
                completedImmediately.set(f.isDone)
                futureRef[0] = f
                posted.countDown()
            }
            assertTrue("Main-thread post timed out", posted.await(5L, TimeUnit.SECONDS))
            assertTrue("connect() blocked main thread: ${mainElapsedMs.get()}ms", mainElapsedMs.get() < 500L)
            assertFalse("connect() should complete asynchronously", completedImmediately.get())

            futureRef[0]!!.get(10L, TimeUnit.SECONDS)

            assertEquals(PlaybackConnectionState.CONNECTED, controller.connectionState())
            assertEquals(1, PlaybackServiceDiagnostics.activeServiceCount.get())
            assertEquals(1, PlaybackServiceDiagnostics.activePlayerCount.get())
            assertEquals(1, PlaybackServiceDiagnostics.activeSessionCount.get())
            assertEquals(1, PlaybackServiceDiagnostics.totalPlayersCreated.get())
            assertEquals(PlaybackState.IDLE, mainSnapshot(controller).state)

            Log.i(
                BENCH_TAG,
                "serviceConnect serviceCreateMs=${PlaybackServiceDiagnostics.lastServiceCreateMs} " +
                    "playerInitMs=${PlaybackServiceDiagnostics.lastPlayerInitMs} " +
                    "connectMs=${controller.lastConnectDurationMs} vmHwmKb=${peakRssKb()}",
            )
        } finally {
            controller.release()
        }

        // Releasing controller must NOT release the service-owned player.
        assertEquals(1, PlaybackServiceDiagnostics.activePlayerCount.get())
        assertEquals(1, PlaybackServiceDiagnostics.activeSessionCount.get())

        // Stopping the service must clean up player, session, and service counters.
        app.stopService(Intent(app, AnsimuzPlaybackService::class.java))
        waitForServiceCleanup(5_000L)
        assertEquals(0, PlaybackServiceDiagnostics.activeServiceCount.get())
        assertEquals(0, PlaybackServiceDiagnostics.activePlayerCount.get())
        assertEquals(0, PlaybackServiceDiagnostics.activeSessionCount.get())
        assertTrue(PlaybackServiceDiagnostics.onDestroyCount.get() >= 1)
    }

    @Test
    fun commandsMetadataHeadersAndSessionCapabilitiesPropagateViaController() {
        PlaybackServiceDiagnostics.resetForTest()
        val wav = generateSilentWav(durationSeconds = 6, sampleRate = 16_000)
        val provider = RecordingFactoryProvider { ByteArrayDataSource(wav) }
        AnsimuzPlaybackService.testDataSourceFactoryProvider = provider

        val controller = AnsimuzPlaybackController(app)
        val token = SessionToken(app, ComponentName(app, AnsimuzPlaybackService::class.java))
        val inspectorFuture = MediaController.Builder(app, token).buildAsync()
        var inspector: MediaController? = null
        try {
            controller.connect().get(10L, TimeUnit.SECONDS)
            inspector = inspectorFuture.get(10L, TimeUnit.SECONDS)

            // Play stream A with explicit headers and metadata.
            val streamA =
                fakeStream(
                    headers =
                        mapOf(
                            "User-Agent" to "ANSImuz-Service-UA-A",
                            "Referer" to "https://a.example/",
                            "X-Token" to "alpha",
                        ),
                    videoId = "svc-a",
                    title = "Track Alpha",
                    durationSeconds = 6.0,
                )
            controller.play(streamA).get(10L, TimeUnit.SECONDS)
            val playingSnap =
                awaitSnapshot(controller, description = "service PLAYING track A") {
                    it.activeStream?.videoId == "svc-a" && it.state == PlaybackState.PLAYING
                }
            assertEquals("Track Alpha", playingSnap.activeStream?.title)
            assertEquals(3, playingSnap.activeStream?.headerCount)

            // Verify MediaSession metadata & commands directly via MediaController inspector.
            runOnMain {
                assertEquals("svc-a", inspector!!.currentMediaItem?.mediaId)
                assertEquals("Track Alpha", inspector!!.mediaMetadata.title?.toString())
                assertNull("Artist must not be invented when absent", inspector!!.mediaMetadata.artist)
                assertNull("Album must not be invented when absent", inspector!!.mediaMetadata.albumTitle)
                assertNull("Artwork URI must not be invented when absent", inspector!!.mediaMetadata.artworkUri)
                assertTrue(inspector!!.availableCommands.contains(Player.COMMAND_PLAY_PAUSE))
                assertTrue(inspector!!.availableCommands.contains(Player.COMMAND_STOP))
                assertTrue(inspector!!.availableCommands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
                assertTrue(inspector!!.availableCommands.contains(Player.COMMAND_GET_METADATA))
            }

            logNotificationStatus("servicePlaying")

            val pos1 = mainSnapshot(controller).positionMs
            Thread.sleep(500L)
            val pos2 = mainSnapshot(controller).positionMs
            assertTrue("Expected advancing position: p1=$pos1 p2=$pos2", pos2 > pos1)

            // Pause / resume / seek controls.
            controller.pause()
            awaitSnapshot(controller, description = "service PAUSED") { it.state == PlaybackState.PAUSED }
            // Allow MediaController's Binder position sync to settle after pause.
            Thread.sleep(150L)
            val paused1 = mainSnapshot(controller).positionMs
            Thread.sleep(400L)
            val paused2 = mainSnapshot(controller).positionMs
            assertTrue("Paused position drifted: p1=$paused1 p2=$paused2", abs(paused2 - paused1) <= 120L)

            controller.resume()
            awaitSnapshot(controller, description = "service resumed PLAYING") { it.state == PlaybackState.PLAYING }

            controller.seekTo(3_000L)
            awaitCondition(timeoutMs = 3_000L, description = "service seek near 3000ms") {
                mainSnapshot(controller).positionMs >= 2_600L
            }

            // Switch to stream B and verify per-track HTTP header isolation & single ExoPlayer reuse.
            val streamB =
                fakeStream(
                    headers = mapOf("X-Token" to "beta"),
                    videoId = "svc-b",
                    title = "Track Beta",
                    durationSeconds = 6.0,
                )
            controller.play(streamB).get(10L, TimeUnit.SECONDS)
            awaitSnapshot(controller, description = "service PLAYING track B") {
                it.activeStream?.videoId == "svc-b" && it.state == PlaybackState.PLAYING
            }
            runOnMain {
                assertEquals("svc-b", inspector!!.currentMediaItem?.mediaId)
                assertEquals("Track Beta", inspector!!.mediaMetadata.title?.toString())
            }
            assertEquals(1, PlaybackServiceDiagnostics.totalPlayersCreated.get())
            assertEquals(2, provider.captured.size)
            assertEquals("ANSImuz-Service-UA-A", provider.captured[0].userAgent)
            assertEquals("https://a.example/", provider.captured[0].requestHeaders["Referer"])
            assertEquals("alpha", provider.captured[0].requestHeaders["X-Token"])
            assertNull(provider.captured[1].userAgent)
            assertFalse(provider.captured[1].requestHeaders.containsKey("Referer"))
            assertEquals("beta", provider.captured[1].requestHeaders["X-Token"])

            // Stop clears activeStream and returns IDLE.
            controller.stop()
            val stopped =
                awaitSnapshot(controller, description = "service stopped IDLE") {
                    it.state == PlaybackState.IDLE && it.activeStream == null
                }
            assertNull(stopped.lastError)
        } finally {
            inspector = null
            runOnMain { MediaController.releaseFuture(inspectorFuture) }
            controller.release()
        }
    }

    @Test
    fun disconnectReconnectAndActivityRecreationPreserveServicePlayback() {
        PlaybackServiceDiagnostics.resetForTest()
        val wav = generateSilentWav(durationSeconds = 8, sampleRate = 16_000)
        AnsimuzPlaybackService.testDataSourceFactoryProvider = RecordingFactoryProvider { ByteArrayDataSource(wav) }

        val controller1 = AnsimuzPlaybackController(app)
        var controller2: AnsimuzPlaybackController? = null
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            controller1.connect().get(10L, TimeUnit.SECONDS)
            controller1
                .play(fakeStream(videoId = "persist-1", title = "Persistent Track", durationSeconds = 8.0))
                .get(10L, TimeUnit.SECONDS)
            awaitSnapshot(controller1, description = "initial PLAYING") { it.state == PlaybackState.PLAYING }
            Thread.sleep(500L)

            val playerHashBefore = PlaybackServiceDiagnostics.lastPlayerIdentityHash
            val posBeforeDisconnect = mainSnapshot(controller1).positionMs

            // Simulate Activity closing its controller and being recreated.
            controller1.release()
            scenario.recreate()
            Thread.sleep(700L)

            // Same single service-owned player must remain alive.
            assertEquals(1, PlaybackServiceDiagnostics.activePlayerCount.get())
            assertEquals(1, PlaybackServiceDiagnostics.totalPlayersCreated.get())
            assertEquals(playerHashBefore, PlaybackServiceDiagnostics.lastPlayerIdentityHash)

            // Reconnect a brand new controller and verify state, metadata, and advancing position.
            controller2 = AnsimuzPlaybackController(app)
            controller2.connect().get(10L, TimeUnit.SECONDS)
            val reconnected =
                awaitSnapshot(controller2, description = "reconnected PLAYING") {
                    it.state == PlaybackState.PLAYING && it.activeStream?.videoId == "persist-1"
                }
            assertEquals("Persistent Track", reconnected.activeStream?.title)
            assertTrue(
                "Expected playback to continue during disconnect/recreate: before=$posBeforeDisconnect after=${reconnected.positionMs}",
                reconnected.positionMs > posBeforeDisconnect,
            )

            controller2.stop()
            awaitSnapshot(controller2, description = "stopped after reconnect") { it.state == PlaybackState.IDLE }
        } finally {
            controller1.release()
            controller2?.release()
            scenario?.close()
        }
    }

    @Test
    fun sanitizedErrorsPropagateThroughServiceAndSurviveReconnect() {
        val secretUrl = "https://stream.example.com/private?sig=SERVICE_SUPER_SECRET_403"
        AnsimuzPlaybackService.testDataSourceFactoryProvider =
            RecordingFactoryProvider {
                FailingDataSource { spec ->
                    HttpDataSource.InvalidResponseCodeException(
                        403,
                        "Forbidden $secretUrl",
                        null,
                        mapOf("Set-Cookie" to listOf("SID=$secretUrl")),
                        spec,
                        ByteArray(0),
                    )
                }
            }

        val controller1 = AnsimuzPlaybackController(app)
        var controller2: AnsimuzPlaybackController? = null
        try {
            controller1.connect().get(10L, TimeUnit.SECONDS)

            // 1) Pre-ExoPlayer validation error rejects command and sets sanitized ERROR state.
            try {
                controller1
                    .play(fakeStream(url = "http://insecure.example.com/bad?sig=$secretUrl"))
                    .get(10L, TimeUnit.SECONDS)
                fail("Expected invalid URL command to fail")
            } catch (e: ExecutionException) {
                assertFalse((e.cause?.message ?: "").contains("SERVICE_SUPER_SECRET_403"))
            }
            val invalidSnap =
                awaitSnapshot(controller1, description = "invalid URL ERROR") {
                    it.state == PlaybackState.ERROR && it.lastError?.kind == PlaybackErrorKind.INVALID_STREAM
                }
            assertFalse(invalidSnap.lastError!!.message.contains("SERVICE_SUPER_SECRET_403"))

            // 2) HTTP 403 error from DataSource propagates via sessionExtras and survives reconnect.
            controller1.play(fakeStream(url = secretUrl, videoId = "err-403")).get(10L, TimeUnit.SECONDS)
            val errSnap =
                awaitSnapshot(controller1, description = "HTTP 403 ERROR") {
                    it.state == PlaybackState.ERROR && it.lastError?.kind == PlaybackErrorKind.HTTP_AUTH_ERROR
                }
            assertEquals(403, errSnap.lastError?.httpStatusCode)
            assertFalse(errSnap.lastError!!.message.contains("SERVICE_SUPER_SECRET_403"))

            controller1.release()
            controller2 = AnsimuzPlaybackController(app)
            controller2.connect().get(10L, TimeUnit.SECONDS)
            val reconnectedErr =
                awaitSnapshot(controller2, description = "reconnected ERROR") {
                    it.state == PlaybackState.ERROR && it.lastError?.kind == PlaybackErrorKind.HTTP_AUTH_ERROR
                }
            assertEquals(403, reconnectedErr.lastError?.httpStatusCode)
            assertFalse(reconnectedErr.lastError!!.message.contains("SERVICE_SUPER_SECRET_403"))

            controller2.stop()
            val cleared =
                awaitSnapshot(controller2, description = "cleared after stop") {
                    it.state == PlaybackState.IDLE && it.lastError == null
                }
            assertNull(cleared.activeStream)
        } finally {
            controller1.release()
            controller2?.release()
        }
    }

    @Test
    fun liveBackgroundYouTubePlaybackSurvivesControllerDisconnect() {
        val youtubeUrl = InstrumentationRegistry.getArguments().getString("youtube_url")?.trim()
        assumeTrue(
            "Provide -e youtube_url https://www.youtube.com/watch?v=... to verify live background playback",
            !youtubeUrl.isNullOrEmpty(),
        )

        PlaybackServiceDiagnostics.resetForTest()
        val backend = app.musicBackend
        backend.initialize().get(20L, TimeUnit.SECONDS)

        val tResolveStart = System.nanoTime()
        val stream = backend.resolveYouTubeStream(youtubeUrl!!).get(60L, TimeUnit.SECONDS)
        val resolveMs = (System.nanoTime() - tResolveStart) / 1_000_000L
        Log.i(BENCH_TAG, "liveBg resolved resolveMs=${resolveMs}ms $stream vmHwmKb=${peakRssKb()}")

        val controller1 = AnsimuzPlaybackController(app)
        var controller2: AnsimuzPlaybackController? = null
        try {
            controller1.connect().get(10L, TimeUnit.SECONDS)
            val tSubmitStart = System.nanoTime()
            controller1.play(stream).get(10L, TimeUnit.SECONDS)

            val readySnap =
                awaitSnapshot(controller1, timeoutMs = 25_000L, description = "liveBg READY/PLAYING") {
                    it.state == PlaybackState.READY ||
                        it.state == PlaybackState.PLAYING ||
                        it.state == PlaybackState.ERROR
                }
            val timeToReadyMs = (System.nanoTime() - tSubmitStart) / 1_000_000L
            assertTrue(
                "Live background playback failed before ready: ${readySnap.lastError}",
                readySnap.state != PlaybackState.ERROR,
            )

            val playingSnap =
                awaitSnapshot(controller1, timeoutMs = 15_000L, description = "liveBg PLAYING") {
                    it.state == PlaybackState.PLAYING || it.state == PlaybackState.ERROR
                }
            val timeToPlayingMs = (System.nanoTime() - tSubmitStart) / 1_000_000L
            assertTrue(
                "Live background playback failed before playing: ${playingSnap.lastError}",
                playingSnap.state == PlaybackState.PLAYING,
            )

            Log.i(
                BENCH_TAG,
                "liveBg started serviceCreateMs=${PlaybackServiceDiagnostics.lastServiceCreateMs} " +
                    "playerInitMs=${PlaybackServiceDiagnostics.lastPlayerInitMs} " +
                    "connectMs=${controller1.lastConnectDurationMs} " +
                    "timeToReadyMs=${timeToReadyMs}ms timeToPlayingMs=${timeToPlayingMs}ms " +
                    "mime=${playingSnap.detectedMimeType} sampleRate=${playingSnap.detectedSampleRateHz} " +
                    "channels=${playingSnap.detectedChannelCount} durationMs=${playingSnap.durationMs} " +
                    "vmHwmKb=${peakRssKb()}",
            )
            logNotificationStatus("liveBgPlaying")

            Thread.sleep(1_200L)
            val posBeforeDisconnect = mainSnapshot(controller1).positionMs
            val playerHashBefore = PlaybackServiceDiagnostics.lastPlayerIdentityHash
            assertTrue("Expected live position > 0 before disconnect: $posBeforeDisconnect", posBeforeDisconnect > 0L)

            // Disconnect/release Activity-side controller; service playback must continue uninterrupted.
            controller1.release()
            Thread.sleep(1_800L)

            assertEquals(1, PlaybackServiceDiagnostics.activePlayerCount.get())
            assertEquals(1, PlaybackServiceDiagnostics.totalPlayersCreated.get())
            assertEquals(playerHashBefore, PlaybackServiceDiagnostics.lastPlayerIdentityHash)

            // Reconnect a new controller and verify state, metadata, and advancing position.
            controller2 = AnsimuzPlaybackController(app)
            controller2.connect().get(10L, TimeUnit.SECONDS)
            val reconnected =
                awaitSnapshot(controller2, timeoutMs = 8_000L, description = "liveBg reconnected PLAYING") {
                    it.state == PlaybackState.PLAYING && it.activeStream?.videoId == stream.videoId
                }
            assertEquals(stream.title, reconnected.activeStream?.title)
            assertTrue(
                "Expected live playback to continue after controller disconnect: before=$posBeforeDisconnect after=${reconnected.positionMs}",
                reconnected.positionMs > posBeforeDisconnect,
            )
            Log.i(
                BENCH_TAG,
                "liveBg reconnected connectMs=${controller2.lastConnectDurationMs} " +
                    "posBefore=${posBeforeDisconnect}ms posAfter=${reconnected.positionMs}ms vmHwmKb=${peakRssKb()}",
            )

            // Pause, verify stable position.
            controller2.pause()
            awaitSnapshot(controller2, timeoutMs = 5_000L, description = "liveBg PAUSED") {
                it.state == PlaybackState.PAUSED
            }
            val p1 = mainSnapshot(controller2).positionMs
            Thread.sleep(600L)
            val p2 = mainSnapshot(controller2).positionMs
            assertTrue("Live pause position drifted: p1=$p1 p2=$p2", abs(p2 - p1) <= 150L)

            // Resume, verify advancing position.
            controller2.resume()
            awaitSnapshot(controller2, timeoutMs = 8_000L, description = "liveBg resumed PLAYING") {
                it.state == PlaybackState.PLAYING
            }
            val r1 = mainSnapshot(controller2).positionMs
            Thread.sleep(1_000L)
            val r2 = mainSnapshot(controller2).positionMs
            assertTrue("Expected live resumed position to advance: r1=$r1 r2=$r2", r2 > r1)

            // Stop and verify clean IDLE state.
            controller2.stop()
            val stopped =
                awaitSnapshot(controller2, timeoutMs = 5_000L, description = "liveBg IDLE") {
                    it.state == PlaybackState.IDLE && it.activeStream == null
                }
            assertNull(stopped.lastError)
            Log.i(BENCH_TAG, "liveBg stopped cleanly vmHwmKb=${peakRssKb()}")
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

    companion object {
        private const val BENCH_TAG = "AnsimuzServiceBench"
    }
}
