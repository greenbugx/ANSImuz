package com.greenbugx.ansimuz.music

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Instrumentation tests for the native Kotlin music backend.
 *
 * Live stream extraction runs only with:
 * `-e youtube_url https://www.youtube.com/watch?v=...`
 * Without that argument the live tests are assumption-skipped and must be
 * reported as unverified, not as passed.
 *
 * These tests also assert that no Python runtime is involved: the Android
 * backend reports `kotlin-native` and never calls the TUI bridge or `yt-dlp`.
 */
@RunWith(AndroidJUnit4::class)
class MusicBackendIntegrationTest {
    private val app: AnsimuzApplication
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication

    private val backend: MusicBackendClient
        get() = app.musicBackend

    private fun <T> await(
        future: CompletableFuture<T>,
        timeoutSec: Long = TIMEOUT_SEC,
    ): T = future.get(timeoutSec, TimeUnit.SECONDS)

    private fun expectFailure(future: CompletableFuture<*>): Throwable =
        try {
            future.get(TIMEOUT_SEC, TimeUnit.SECONDS)
            fail("Expected the future to fail, but it succeeded.")
            error("unreachable")
        } catch (error: ExecutionException) {
            error.cause ?: error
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
    fun backendInitializesNativelyWithoutBlockingTheMainThread() {
        val mainElapsedMs = AtomicLong(-1L)
        val completedImmediately = AtomicBoolean(true)
        val initFutureRef = arrayOfNulls<CompletableFuture<ResolverStatus>>(1)
        val posted = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            val startedAt = System.nanoTime()
            val future = backend.initialize()
            mainElapsedMs.set((System.nanoTime() - startedAt) / 1_000_000L)
            completedImmediately.set(future.isDone)
            initFutureRef[0] = future
            posted.countDown()
        }
        assertTrue("Main-thread post timed out", posted.await(TIMEOUT_SEC, TimeUnit.SECONDS))
        assertTrue("initialize() blocked the main thread: ${mainElapsedMs.get()}ms", mainElapsedMs.get() < 500L)
        assertFalse("initialize() must run off the main thread", completedImmediately.get())

        val status = await(initFutureRef[0]!!)
        Log.i(
            BENCH_TAG,
            "init nativePlatform=${status.sysPlatform} machine=${status.machine} " +
                "resolver=${status.ytdlpVersion} runtime=${status.jsRuntime.mode}/${status.jsRuntime.engine} " +
                "vmHwmKb=${peakRssKb()}",
        )

        assertTrue(status.initialized)
        assertEquals("kotlin-native", status.pythonVersion)
        assertEquals(
            "InnerTubeX ${com.greenbugx.ansimuz.music.stream.InnerTubeXStreamResolver.LIBRARY_VERSION}",
            status.ytdlpVersion,
        )
        assertEquals("n/a (native)", status.ejsVersion)
        assertEquals("hosted", status.jsRuntime.mode)
        assertTrue("Native backend must not require a bundled JS runtime", status.jsRuntime.path == null)

        val warmStatus = await(backend.getStatus())
        assertTrue(warmStatus.initialized)
    }

    @Test
    fun offlineSelfTestPassesWithNativeComponents() {
        await(backend.initialize())
        val report = await(backend.runSelfTest(), timeoutSec = 30L)
        Log.i(
            BENCH_TAG,
            "selfTest elapsed=${report.elapsedMs}ms resolver=${report.ytdlpVersion} " +
                "runtime=${report.jsRuntime}/${report.jsRuntimeEngine}/${report.jsRuntimeVersion} " +
                "output=${report.solverOutput}",
        )
        assertTrue("Self-test should pass: ${report.solverOutput}", report.solverOutput.startsWith("PASS"))
        assertFalse(report.ytdlpBinaryNeeded)
        assertEquals(
            "InnerTubeX ${com.greenbugx.ansimuz.music.stream.InnerTubeXStreamResolver.LIBRARY_VERSION}",
            report.ytdlpVersion,
        )
        assertEquals("n/a (native)", report.ejsVersion)
    }

    @Test
    fun invalidUrlsAndCancellationReportStructuredErrors() {
        await(backend.initialize())

        for (bad in listOf(
            "",
            "   ",
            "http://youtube.com/watch?v=dQw4w9WgXcQ",
            "file:///etc/passwd",
            "https://evil.example.com/watch?v=1",
            "https://music.youtube.com/browse/MPREb_123",
        )) {
            val error = expectFailure(backend.resolveYouTubeStream(bad)) as MusicBackendException
            assertEquals("Expected INVALID_URL for '$bad'", MusicBackendErrorType.INVALID_URL, error.errorType)
            if (bad.isNotBlank()) {
                assertFalse("Failure messages must not contain the input URL", error.message?.contains(bad) == true)
            }
        }

        val cancelled = backend.resolveYouTubeStream("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        cancelled.cancel(true)
        assertTrue(cancelled.isCancelled || cancelled.isCompletedExceptionally)

        val afterCancel = await(backend.getStatus())
        assertTrue(afterCancel.initialized)
    }

    @Test
    fun debugMetricsAreSanitizedAggregates() {
        await(backend.initialize())
        val metrics = await(backend.getDebugMetrics())
        assertNotNull(metrics.endpointSummary)
        assertFalse("Metrics must never expose URLs", metrics.endpointSummary.contains("http"))
        assertTrue(metrics.metadataCacheHitsFresh >= 0)
        assertTrue(metrics.metadataCacheMisses >= 0)
    }

    @Test
    fun liveStreamResolutionUsesInnerTubeXAndRedactsSecrets() {
        val youtubeUrl = InstrumentationRegistry.getArguments().getString("youtube_url")?.trim()
        assumeTrue(
            "Provide -e youtube_url https://www.youtube.com/watch?v=... to verify live resolution",
            !youtubeUrl.isNullOrEmpty(),
        )

        await(backend.initialize())
        val first = await(backend.resolveYouTubeStream(youtubeUrl!!), timeoutSec = 90L)
        Log.i(BENCH_TAG, "liveResolve $first vmHwmKb=${peakRssKb()}")

        assertTrue("Stream URL must be HTTPS", first.url.startsWith("https://"))
        assertTrue("Expected audio codec or extension", !first.audioCodec.isNullOrBlank() || !first.ext.isNullOrBlank())
        assertTrue("Expected required HTTP headers", first.headers.isNotEmpty())
        assertTrue("Resolver version must name InnerTubeX", first.ytdlpVersion?.contains("InnerTubeX") == true)
        assertFalse("toString() must redact the signed URL", first.toString().contains(first.url))
        assertFalse(
            "toString() must not print header values",
            first.headers.values.any {
                it.isNotEmpty() &&
                    first.toString().contains(it)
            },
        )

        val second = await(backend.resolveYouTubeStream(youtubeUrl), timeoutSec = 90L)
        assertTrue(second.url.startsWith("https://"))
        assertEquals(first.videoId, second.videoId)
    }

    companion object {
        private const val TIMEOUT_SEC = 15L
        private const val BENCH_TAG = "AnsimuzMusicBench"
    }
}
