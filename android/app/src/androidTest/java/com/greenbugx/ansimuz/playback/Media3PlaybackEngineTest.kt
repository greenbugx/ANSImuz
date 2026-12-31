package com.greenbugx.ansimuz.playback

import android.net.Uri
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Permanent instrumentation tests for [Media3PlaybackEngine] attached to an
 * externally owned [ExoPlayer] instance.
 *
 * Offline tests validate URL/header hygiene, secret redaction, per-stream HTTP
 * header isolation, playback state transitions, error preservation, seeking,
 * lifecycle safety, and non-destructive adapter detach/release.
 *
 * The live end-to-end test runs only when supplied with:
 * `-e youtube_url https://www.youtube.com/watch?v=...`
 * Without `youtube_url`, it is assumption-skipped and must be reported as
 * unverified rather than passed.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class Media3PlaybackEngineTest {
    private val app: AnsimuzApplication
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
        }
    }

    private fun createTestPlayer(): ExoPlayer {
        var player: ExoPlayer? = null
        runOnMain {
            val attrs =
                AudioAttributes
                    .Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build()
            player =
                ExoPlayer
                    .Builder(app)
                    .setLooper(Looper.getMainLooper())
                    .setAudioAttributes(attrs, true)
                    .build()
        }
        return player!!
    }

    private fun withEngine(
        factoryProvider: HttpDataSourceFactoryProvider = DefaultHttpDataSourceFactoryProvider,
        block: (ExoPlayer, Media3PlaybackEngine) -> Unit,
    ) {
        val player = createTestPlayer()
        val engine = Media3PlaybackEngine(player, factoryProvider)
        try {
            block(player, engine)
        } finally {
            runOnMain {
                engine.release()
                player.release()
            }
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
        engine: Media3PlaybackEngine,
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
        engine.addListener(listener)
        try {
            val current = engine.snapshot()
            if (predicate(current)) {
                return current
            }
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw AssertionError(
                    "Timed out after ${timeoutMs}ms waiting for $description; last=${engine.snapshot()}",
                )
            }
            return matched.get()!!
        } finally {
            engine.removeListener(listener)
        }
    }

    private fun mainSnapshot(engine: Media3PlaybackEngine): PlaybackSnapshot {
        var snap: PlaybackSnapshot? = null
        runOnMain { snap = engine.snapshot() }
        return snap!!
    }

    private fun fakeStream(
        url: String = "https://stream.example.com/audio.wav?sig=secret-signature-token",
        headers: Map<String, String> = emptyMap(),
        ext: String? = "wav",
        videoId: String? = "test-id",
        title: String? = "Test Tone",
        audioCodec: String? = "pcm_s16le",
    ): ResolvedAudioStream =
        ResolvedAudioStream(
            url = url,
            headers = headers,
            expiresAtEpochSeconds = null,
            ext = ext,
            audioCodec = audioCodec,
            audioBitrateKbps = 256.0,
            durationSeconds = 4.0,
            videoId = videoId,
            title = title,
            ytdlpVersion = "2026.11.23",
            jsRuntime = "bundled-quickjs",
            elapsedMs = 1L,
        )

    private fun generateSilentWav(
        durationSeconds: Int = 4,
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

    @Test
    fun initialStateIsIdleAndListenersReceiveUpdatesOnLooper() {
        withEngine { _, engine ->
            val callbackOnMain = AtomicBoolean(false)
            val listener =
                PlaybackListener {
                    if (Looper.myLooper() == engine.looper) {
                        callbackOnMain.set(true)
                    }
                }
            try {
                val initial = engine.snapshot()
                assertEquals(PlaybackState.IDLE, initial.state)
                assertEquals(0L, initial.streamGeneration)
                assertNull(initial.activeStream)
                assertNull(initial.lastError)
                assertFalse(initial.isPlaying)

                engine.addListener(listener)
                runOnMain { engine.play(fakeStream(url = "http://insecure.example.com/audio.mp3")) }
                val errSnap =
                    awaitSnapshot(engine, description = "INVALID_STREAM error") {
                        it.state == PlaybackState.ERROR
                    }
                assertTrue("Listener must fire on player Looper", callbackOnMain.get())
                assertEquals(PlaybackErrorKind.INVALID_STREAM, errSnap.lastError?.kind)
            } finally {
                engine.removeListener(listener)
            }
        }
    }

    @Test
    fun rejectsInvalidUrlsAndRedactsSecretsInErrors() {
        withEngine { _, engine ->
            val secretToken = "TOP_SECRET_SIG_987654"
            val badUrls =
                listOf(
                    "",
                    "   ",
                    "http://example.com/audio.m4a?sig=$secretToken",
                    "file:///data/local/tmp/$secretToken.mp3",
                    "https://user:$secretToken@example.com/audio.m4a",
                    "https://example.com/audio $secretToken.m4a",
                    "https://example.com/audio\n$secretToken",
                    "not a url $secretToken",
                )
            for (bad in badUrls) {
                val expectedGen = engine.snapshot().streamGeneration + 1L
                runOnMain { engine.play(fakeStream(url = bad)) }
                val snap =
                    awaitSnapshot(engine, description = "invalid URL rejection") {
                        it.streamGeneration >= expectedGen && it.state == PlaybackState.ERROR
                    }
                assertEquals("Expected INVALID_STREAM", PlaybackErrorKind.INVALID_STREAM, snap.lastError?.kind)
                assertFalse("Error message leaked secret", snap.lastError!!.message.contains(secretToken))
                assertFalse("Cause summary leaked secret", (snap.lastError.causeSummary ?: "").contains(secretToken))
                assertNull(snap.activeStream)
            }
        }
    }

    @Test
    fun rejectsInvalidAndDuplicateHeadersAndRedactsSecrets() {
        withEngine { _, engine ->
            val secret = "COOKIE_SECRET_XYZ_123"
            val badHeaderMaps =
                listOf(
                    mapOf("" to secret),
                    mapOf("Bad Header" to secret),
                    mapOf("X-Bad\r\nInject" to secret),
                    mapOf("X-Test" to "ok\r\nInjected: $secret"),
                    mapOf("X-Test" to "ok\u0000$secret"),
                    linkedMapOf("User-Agent" to "UA1-$secret", "user-agent" to "UA2-$secret"),
                    linkedMapOf("X-Custom" to "v1-$secret", "x-custom" to "v2-$secret"),
                )
            for (headers in badHeaderMaps) {
                val expectedGen = engine.snapshot().streamGeneration + 1L
                runOnMain { engine.play(fakeStream(headers = headers)) }
                val snap =
                    awaitSnapshot(engine, description = "invalid headers rejection") {
                        it.streamGeneration >= expectedGen && it.state == PlaybackState.ERROR
                    }
                assertEquals(PlaybackErrorKind.INVALID_STREAM, snap.lastError?.kind)
                assertFalse("Error message leaked header secret", snap.lastError!!.message.contains(secret))
                assertFalse("Cause leaked header secret", (snap.lastError.causeSummary ?: "").contains(secret))
            }
        }
    }

    @Test
    fun perStreamHeadersAreIsolatedAndUserAgentSeparated() {
        val wav = generateSilentWav(durationSeconds = 2)
        val provider = RecordingFactoryProvider { ByteArrayDataSource(wav) }
        withEngine(provider) { _, engine ->
            val headersA =
                hashMapOf(
                    "User-Agent" to "ANSImuz-Test-Agent-A",
                    "X-Stream-Token" to "token-A",
                    "Referer" to "https://a.example/",
                )
            runOnMain { engine.play(fakeStream(headers = headersA, videoId = "track-a")) }
            headersA["X-Stream-Token"] = "MUTATED"
            headersA["X-Leaked"] = "should-not-appear"

            awaitSnapshot(engine, description = "track-a ready/playing") {
                it.activeStream?.videoId == "track-a" &&
                    (it.state == PlaybackState.PLAYING || it.state == PlaybackState.READY)
            }

            val headersB = hashMapOf("X-Stream-Token" to "token-B")
            runOnMain { engine.play(fakeStream(headers = headersB, videoId = "track-b")) }
            awaitSnapshot(engine, description = "track-b ready/playing") {
                it.activeStream?.videoId == "track-b" &&
                    (it.state == PlaybackState.PLAYING || it.state == PlaybackState.READY)
            }

            assertEquals(2, provider.captured.size)
            val capA = provider.captured[0]
            val capB = provider.captured[1]

            assertEquals("ANSImuz-Test-Agent-A", capA.userAgent)
            assertFalse(capA.requestHeaders.containsKey("User-Agent"))
            assertEquals("token-A", capA.requestHeaders["X-Stream-Token"])
            assertEquals("https://a.example/", capA.requestHeaders["Referer"])
            assertFalse(capA.requestHeaders.containsKey("X-Leaked"))

            assertNull(capB.userAgent)
            assertEquals("token-B", capB.requestHeaders["X-Stream-Token"])
            assertFalse(capB.requestHeaders.containsKey("Referer"))

            runOnMain { engine.play(fakeStream(url = "http://invalid.example.com/bad")) }
            val errSnap =
                awaitSnapshot(engine, description = "invalid third play") {
                    it.state == PlaybackState.ERROR
                }
            assertNull(errSnap.activeStream)
            assertEquals(PlaybackErrorKind.INVALID_STREAM, errSnap.lastError?.kind)
            assertEquals(3L, errSnap.streamGeneration)
            assertEquals(2, provider.captured.size)
        }
    }

    @Test
    fun generatedWavPlaysAdvancesPausesResumesSeeksAndEnds() {
        val wav = generateSilentWav(durationSeconds = 4, sampleRate = 16_000)
        val provider = RecordingFactoryProvider { ByteArrayDataSource(wav) }
        withEngine(provider) { _, engine ->
            runOnMain { engine.play(fakeStream(videoId = "wav-1", ext = "wav")) }
            val playingSnap =
                awaitSnapshot(engine, description = "WAV playing") {
                    it.state == PlaybackState.PLAYING
                }
            assertEquals(MimeTypes.AUDIO_WAV, playingSnap.activeStream?.mimeTypeHint)
            assertNotNull(playingSnap.durationMs)
            assertTrue("Expected duration around 4000ms", playingSnap.durationMs!! in 3500L..4500L)
            assertEquals(16_000, playingSnap.detectedSampleRateHz)
            assertEquals(1, playingSnap.detectedChannelCount)

            val posStart = mainSnapshot(engine).positionMs
            Thread.sleep(500L)
            val posLater = mainSnapshot(engine).positionMs
            assertTrue("Expected position to advance: start=$posStart later=$posLater", posLater > posStart)

            runOnMain { engine.pause() }
            awaitSnapshot(engine, description = "WAV paused") { it.state == PlaybackState.PAUSED }
            val pausedPos1 = mainSnapshot(engine).positionMs
            Thread.sleep(350L)
            val pausedPos2 = mainSnapshot(engine).positionMs
            assertTrue(
                "Expected paused position to remain stable: p1=$pausedPos1 p2=$pausedPos2",
                abs(pausedPos2 - pausedPos1) <= 100L,
            )

            runOnMain { engine.resume() }
            awaitSnapshot(engine, description = "WAV resumed") { it.state == PlaybackState.PLAYING }
            val resumedPos1 = mainSnapshot(engine).positionMs
            Thread.sleep(450L)
            val resumedPos2 = mainSnapshot(engine).positionMs
            assertTrue(
                "Expected resumed position to advance: r1=$resumedPos1 r2=$resumedPos2",
                resumedPos2 > resumedPos1,
            )

            runOnMain { engine.seekTo(-500L) }
            assertEquals(0L, mainSnapshot(engine).positionMs)

            runOnMain { engine.seekTo(2_000L) }
            awaitCondition(timeoutMs = 3_000L, description = "seek near 2000ms") {
                mainSnapshot(engine).positionMs >= 1_700L
            }

            runOnMain { engine.seekTo(3_850L) }
            val ended =
                awaitSnapshot(engine, timeoutMs = 4_000L, description = "WAV ended") {
                    it.state == PlaybackState.ENDED
                }
            assertEquals(PlaybackState.ENDED, ended.state)
            assertFalse(ended.isPlaying)

            runOnMain { engine.stop() }
            val stopped = awaitSnapshot(engine, description = "WAV stopped") { it.state == PlaybackState.IDLE }
            assertNull(stopped.activeStream)
            assertNull(stopped.lastError)
        }
    }

    @Test
    fun httpFormatAndNetworkErrorsAreClassifiedSanitizedAndPreservedAcrossIdle() {
        val secretUrl = "https://stream.example.com/private?sig=SUPER_SECRET_403"

        withEngine(
            RecordingFactoryProvider {
                FailingDataSource { spec ->
                    HttpDataSource.InvalidResponseCodeException(
                        403,
                        "Forbidden $secretUrl",
                        null,
                        mapOf("Set-Cookie" to listOf("SESSION=$secretUrl")),
                        spec,
                        ByteArray(0),
                    )
                }
            },
        ) { _, engine ->
            runOnMain { engine.play(fakeStream(url = secretUrl)) }
            val errSnap = awaitSnapshot(engine, description = "HTTP 403 error") { it.state == PlaybackState.ERROR }
            assertEquals(PlaybackErrorKind.HTTP_AUTH_ERROR, errSnap.lastError?.kind)
            assertEquals(403, errSnap.lastError?.httpStatusCode)
            assertNotNull(errSnap.lastError?.media3ErrorCode)
            assertFalse(errSnap.lastError!!.message.contains("SUPER_SECRET_403"))

            Thread.sleep(250L)
            val persisted = mainSnapshot(engine)
            assertEquals(PlaybackState.ERROR, persisted.state)
            assertEquals(PlaybackErrorKind.HTTP_AUTH_ERROR, persisted.lastError?.kind)

            runOnMain { engine.stop() }
            assertEquals(PlaybackState.IDLE, mainSnapshot(engine).state)
            assertNull(mainSnapshot(engine).lastError)
        }

        withEngine(
            RecordingFactoryProvider {
                FailingDataSource { spec ->
                    HttpDataSource.InvalidContentTypeException("text/html", spec)
                }
            },
        ) { _, engine ->
            runOnMain { engine.play(fakeStream(url = secretUrl)) }
            val errSnap = awaitSnapshot(engine, description = "content type error") { it.state == PlaybackState.ERROR }
            assertEquals(PlaybackErrorKind.UNSUPPORTED_FORMAT, errSnap.lastError?.kind)
            assertFalse(errSnap.lastError!!.message.contains("SUPER_SECRET_403"))
        }

        withEngine(
            RecordingFactoryProvider {
                FailingDataSource { spec ->
                    HttpDataSource.HttpDataSourceException(
                        "Connection reset for $secretUrl",
                        IOException("reset $secretUrl"),
                        spec,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                    )
                }
            },
        ) { _, engine ->
            runOnMain { engine.play(fakeStream(url = secretUrl)) }
            val errSnap = awaitSnapshot(engine, description = "network error") { it.state == PlaybackState.ERROR }
            assertEquals(PlaybackErrorKind.CONNECTION_RESET, errSnap.lastError?.kind)
            assertFalse(errSnap.lastError!!.message.contains("SUPER_SECRET_403"))
            assertFalse((errSnap.lastError.causeSummary ?: "").contains("SUPER_SECRET_403"))
        }
    }

    @Test
    fun offLooperCommandsAndReleaseIdempotencyDoNotReleaseOwnerPlayer() {
        val wav = generateSilentWav(durationSeconds = 2)
        val provider = RecordingFactoryProvider { ByteArrayDataSource(wav) }
        val player = createTestPlayer()
        val engine = Media3PlaybackEngine(player, provider)
        val eventsAfterRelease = AtomicInteger(0)
        val releasedSeen = AtomicBoolean(false)
        val listener =
            PlaybackListener {
                if (releasedSeen.get()) {
                    eventsAfterRelease.incrementAndGet()
                }
            }
        try {
            engine.addListener(listener)
            assertTrue(Looper.myLooper() != Looper.getMainLooper())
            engine.play(fakeStream(videoId = "bg-play"))
            awaitSnapshot(engine, description = "off-looper play started") {
                it.activeStream?.videoId == "bg-play" &&
                    (it.state == PlaybackState.PLAYING || it.state == PlaybackState.READY)
            }
            engine.pause()
            awaitSnapshot(engine, description = "off-looper pause") { it.state == PlaybackState.PAUSED }
            engine.resume()
            awaitSnapshot(engine, description = "off-looper resume") { it.state == PlaybackState.PLAYING }
            engine.seekTo(500L)
            engine.stop()
            awaitSnapshot(engine, description = "off-looper stop") { it.state == PlaybackState.IDLE }

            // Releasing the adapter must be idempotent and must NOT release the owner ExoPlayer.
            releasedSeen.set(true)
            engine.release()
            engine.release()
            assertEquals(PlaybackState.RELEASED, engine.snapshot().state)

            engine.addListener(listener)
            engine.play(fakeStream())
            engine.pause()
            engine.resume()
            engine.seekTo(100L)
            engine.stop()
            val after = engine.snapshot()
            assertEquals(PlaybackState.RELEASED, after.state)
            assertEquals(PlaybackErrorKind.LIFECYCLE_ERROR, after.lastError?.kind)

            // Owner player must still be usable after adapter detach.
            var playerAlive = false
            runOnMain {
                playerAlive = player.playbackState >= 0
            }
            assertTrue("Owner ExoPlayer must remain alive after engine.release()", playerAlive)
            assertEquals(0, eventsAfterRelease.get())
        } finally {
            runOnMain {
                engine.release()
                player.release()
            }
        }
    }

    @Test
    fun mimeTypeHintMappingIsConservative() {
        assertEquals(MimeTypes.AUDIO_MP4, Media3PlaybackEngine.inferMimeTypeHint("m4a"))
        assertEquals(MimeTypes.AUDIO_MP4, Media3PlaybackEngine.inferMimeTypeHint("MP4"))
        assertEquals(MimeTypes.AUDIO_WEBM, Media3PlaybackEngine.inferMimeTypeHint("webm"))
        assertEquals(MimeTypes.AUDIO_MPEG, Media3PlaybackEngine.inferMimeTypeHint("mp3"))
        assertEquals(MimeTypes.AUDIO_OGG, Media3PlaybackEngine.inferMimeTypeHint("ogg"))
        assertEquals(MimeTypes.AUDIO_OGG, Media3PlaybackEngine.inferMimeTypeHint("oga"))
        assertEquals(MimeTypes.AUDIO_FLAC, Media3PlaybackEngine.inferMimeTypeHint("flac"))
        assertEquals(MimeTypes.AUDIO_WAV, Media3PlaybackEngine.inferMimeTypeHint("wav"))
        assertNull(Media3PlaybackEngine.inferMimeTypeHint("opus"))
        assertNull(Media3PlaybackEngine.inferMimeTypeHint(null))
        assertNull(Media3PlaybackEngine.inferMimeTypeHint("unknown"))
    }

    @Test
    fun liveYouTubeStreamPlaysControlsAndReleases() {
        val youtubeUrl = InstrumentationRegistry.getArguments().getString("youtube_url")?.trim()
        assumeTrue(
            "Provide -e youtube_url https://www.youtube.com/watch?v=... to verify live Media3 playback",
            !youtubeUrl.isNullOrEmpty(),
        )

        val backend = app.musicBackend
        backend.initialize().get(20L, TimeUnit.SECONDS)

        val tResolveStart = System.nanoTime()
        val stream = backend.resolveYouTubeStream(youtubeUrl!!).get(60L, TimeUnit.SECONDS)
        val resolveMs = (System.nanoTime() - tResolveStart) / 1_000_000L
        Log.i(BENCH_TAG, "livePlayback resolved resolveMs=${resolveMs}ms $stream vmHwmKb=${peakRssKb()}")

        withEngine { _, engine ->
            val tPlayStart = System.nanoTime()
            runOnMain { engine.play(stream) }

            val readySnap =
                awaitSnapshot(
                    engine,
                    timeoutMs = 25_000L,
                    description = "live READY/PLAYING",
                ) {
                    it.state == PlaybackState.READY ||
                        it.state == PlaybackState.PLAYING ||
                        it.state == PlaybackState.ERROR
                }
            val timeToReadyMs = (System.nanoTime() - tPlayStart) / 1_000_000L
            assertTrue(
                "Live playback failed before ready: ${readySnap.lastError}",
                readySnap.state != PlaybackState.ERROR,
            )

            val playingSnap =
                awaitSnapshot(
                    engine,
                    timeoutMs = 15_000L,
                    description = "live PLAYING",
                ) {
                    it.state == PlaybackState.PLAYING || it.state == PlaybackState.ERROR
                }
            val timeToPlayingMs = (System.nanoTime() - tPlayStart) / 1_000_000L
            assertTrue(
                "Live playback failed before playing: ${playingSnap.lastError}",
                playingSnap.state == PlaybackState.PLAYING,
            )

            Log.i(
                BENCH_TAG,
                "livePlayback started timeToReadyMs=${timeToReadyMs}ms timeToPlayingMs=${timeToPlayingMs}ms " +
                    "mime=${playingSnap.detectedMimeType} codecs=${playingSnap.detectedCodecs} " +
                    "sampleRate=${playingSnap.detectedSampleRateHz} channels=${playingSnap.detectedChannelCount} " +
                    "durationMs=${playingSnap.durationMs} vmHwmKb=${peakRssKb()}",
            )

            val pos1 = mainSnapshot(engine).positionMs
            Thread.sleep(1_500L)
            val pos2 = mainSnapshot(engine).positionMs
            assertTrue("Expected live position to advance: pos1=$pos1 pos2=$pos2", pos2 > pos1)

            runOnMain { engine.pause() }
            awaitSnapshot(engine, timeoutMs = 5_000L, description = "live PAUSED") {
                it.state == PlaybackState.PAUSED
            }
            val paused1 = mainSnapshot(engine).positionMs
            Thread.sleep(600L)
            val paused2 = mainSnapshot(engine).positionMs
            assertTrue(
                "Expected live paused position to stay stable: p1=$paused1 p2=$paused2",
                abs(paused2 - paused1) <= 150L,
            )

            runOnMain { engine.resume() }
            awaitSnapshot(engine, timeoutMs = 8_000L, description = "live resumed PLAYING") {
                it.state == PlaybackState.PLAYING
            }
            val resumed1 = mainSnapshot(engine).positionMs
            Thread.sleep(1_000L)
            val resumed2 = mainSnapshot(engine).positionMs
            assertTrue("Expected live resumed position to advance: r1=$resumed1 r2=$resumed2", resumed2 > resumed1)

            val durationMs = mainSnapshot(engine).durationMs
            if (durationMs != null && durationMs > 8_000L) {
                val targetMs = (durationMs / 2L).coerceIn(4_000L, durationMs - 3_000L)
                runOnMain { engine.seekTo(targetMs) }
                awaitCondition(timeoutMs = 15_000L, description = "live seek near ${targetMs}ms") {
                    val snap = mainSnapshot(engine)
                    snap.state != PlaybackState.ERROR && abs(snap.positionMs - targetMs) <= 2_500L
                }
            }

            runOnMain { engine.stop() }
            val stopped =
                awaitSnapshot(engine, timeoutMs = 5_000L, description = "live IDLE after stop") {
                    it.state == PlaybackState.IDLE
                }
            assertNull(stopped.activeStream)
        }
    }

    @Test
    fun boundedRangeDataSourceChunksByRangeAndServesStreamHeadCache() {
        val totalSize = 210_000
        val payload = ByteArray(totalSize) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val chunkSize = 64 * 1024L
        val openedRanges = CopyOnWriteArrayList<Pair<Long, Long>>()

        val recordingUpstream =
            DataSource.Factory {
                object : BaseDataSource(false) {
                    private var uri: Uri? = null
                    private var pos = 0
                    private var rem = 0
                    private var opened = false

                    override fun open(dataSpec: DataSpec): Long {
                        uri = dataSpec.uri
                        transferInitializing(dataSpec)
                        openedRanges.add(dataSpec.position to dataSpec.length)
                        pos = dataSpec.position.toInt().coerceIn(0, payload.size)
                        rem =
                            if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                                dataSpec.length.toInt().coerceAtMost(payload.size - pos)
                            } else {
                                payload.size - pos
                            }
                        opened = true
                        transferStarted(dataSpec)
                        return rem.toLong()
                    }

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        if (length == 0) return 0
                        if (rem <= 0) return C.RESULT_END_OF_INPUT
                        val n = minOf(length, rem)
                        System.arraycopy(payload, pos, buffer, offset, n)
                        pos += n
                        rem -= n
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
            }

        // 1) Without head cache: open() + read() splits into <= chunkSize range windows.
        val headCache = StreamHeadCache(maxEntries = 2)
        val rangedFactory =
            BoundedRangeDataSource.Factory(
                upstreamFactory = recordingUpstream,
                contentLengthHint = totalSize.toLong(),
                chunkBytesHint = chunkSize,
                headCache = headCache,
            )
        val streamUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?c=ANDROID_VR&clen=$totalSize"
        val ds1 = rangedFactory.createDataSource()
        val out1 = ByteArray(totalSize)
        try {
            val reportedLen = ds1.open(DataSpec(Uri.parse(streamUrl)))
            assertEquals(totalSize.toLong(), reportedLen)
            var readTotal = 0
            while (true) {
                val n = ds1.read(out1, readTotal, minOf(16_384, totalSize - readTotal))
                if (n == C.RESULT_END_OF_INPUT || readTotal >= totalSize) break
                readTotal += n
            }
            assertEquals(totalSize, readTotal)
            assertTrue("Ranged reads must match full payload byte-for-byte", payload.contentEquals(out1))
        } finally {
            ds1.close()
        }
        assertEquals(4, openedRanges.size)
        assertTrue(
            "Every upstream request must be bounded to <= chunkSize",
            openedRanges.all {
                it.second in
                    1L..chunkSize
            },
        )
        assertEquals(0L to chunkSize, openedRanges[0])
        assertEquals(chunkSize to chunkSize, openedRanges[1])
        assertEquals((chunkSize * 2) to chunkSize, openedRanges[2])
        assertEquals((chunkSize * 3) to (totalSize - chunkSize * 3), openedRanges[3])

        // 2) With head cache populated: first chunk comes from RAM without hitting upstream.
        openedRanges.clear()
        headCache.put(
            url = streamUrl,
            bytes = payload.copyOfRange(0, chunkSize.toInt()),
            totalLength = totalSize.toLong(),
            expiresAtEpochSeconds = (System.currentTimeMillis() / 1000L) + 3600L,
        )
        val ds2 = rangedFactory.createDataSource()
        val out2 = ByteArray(totalSize)
        try {
            ds2.open(DataSpec(Uri.parse(streamUrl)))
            assertTrue("Upstream must not open while reading from cached head", openedRanges.isEmpty())
            var readTotal = 0
            while (true) {
                val n = ds2.read(out2, readTotal, minOf(16_384, totalSize - readTotal))
                if (n == C.RESULT_END_OF_INPUT || readTotal >= totalSize) break
                readTotal += n
            }
            assertEquals(totalSize, readTotal)
            assertTrue("Cached head + ranged tail must match payload byte-for-byte", payload.contentEquals(out2))
        } finally {
            ds2.close()
        }
        assertEquals(3, openedRanges.size)
        assertEquals(chunkSize to chunkSize, openedRanges[0])

        // 3) StreamHeadCache bounds capacity (LRU maxEntries=2) and evicts expired entries.
        val nowSec = System.currentTimeMillis() / 1000L
        headCache.put("https://example.com/expired", ByteArray(8), 8L, nowSec - 10L)
        assertNull(headCache.get("https://example.com/expired"))
        headCache.put("https://example.com/a", ByteArray(8), 8L, nowSec + 3600L, videoId = "vidHeadA")
        headCache.put("https://example.com/b", ByteArray(8), 8L, nowSec + 3600L, videoId = "vidHeadB")
        assertEquals(2, headCache.size())
        assertNull(headCache.get(streamUrl))
        assertTrue(headCache.containsVideoOrUrls("vidHeadA", emptyList()))
        assertEquals(1, headCache.removeVideoAndUrls("vidHeadA", emptyList()))
        assertTrue(!headCache.containsVideoOrUrls("vidHeadA", emptyList()))
        assertTrue(headCache.containsVideoOrUrls("vidHeadB", emptyList()))

        // 4) ANDROID_VR defaults to 512 KiB chunks while other clients use 1 MiB.
        assertEquals(
            BoundedRangeDataSource.NARROW_CHUNK_BYTES,
            BoundedRangeDataSource.resolveChunkBytes(Uri.parse(streamUrl), hint = null),
        )
        assertEquals(
            BoundedRangeDataSource.DEFAULT_CHUNK_BYTES,
            BoundedRangeDataSource.resolveChunkBytes(
                Uri.parse("https://rr1---sn-test.googlevideo.com/videoplayback?c=IOS"),
                hint = null,
            ),
        )
    }

    companion object {
        private const val BENCH_TAG = "AnsimuzPlaybackBench"
    }
}
