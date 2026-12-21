package com.greenbugx.ansimuz.music

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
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
 * Permanent instrumentation tests verifying the real ANSImuz Python music
 * backend (`providers.ytdlp`), `yt-dlp`, `yt-dlp-ejs`, and the packaged
 * QuickJS-NG `v0.18.0` ARM64 executable (`nativeLibraryDir/libqjs.so`) on an
 * Android device.
 *
 * Live YouTube stream resolution runs only when supplied with:
 * `-e youtube_url https://www.youtube.com/watch?v=...`
 * Without `youtube_url`, the live-network tests are assumption-skipped and
 * must be reported as unverified rather than passed.
 */
@RunWith(AndroidJUnit4::class)
class MusicBackendIntegrationTest {

    private val app: AnsimuzApplication
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication

    private val backend: MusicBackendClient
        get() = app.musicBackend

    private fun <T> await(future: CompletableFuture<T>, timeoutSec: Long = TIMEOUT_SEC): T =
        future.get(timeoutSec, TimeUnit.SECONDS)

    private fun expectFailure(future: CompletableFuture<*>): Throwable {
        return try {
            future.get(TIMEOUT_SEC, TimeUnit.SECONDS)
            fail("Expected CompletableFuture to fail, but it succeeded.")
            error("unreachable")
        } catch (e: ExecutionException) {
            e.cause ?: e
        }
    }

    private fun peakRssKb(): Long {
        return try {
            File("/proc/self/status").readLines()
                .firstOrNull { it.startsWith("VmHWM:") }
                ?.replace(Regex("[^0-9]"), "")
                ?.toLongOrNull()
                ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    @Test
    fun backendInitializesImportsPinnedVersionsAndDetectsPackagedQuickJsNg() {
        assertTrue("Chaquopy must be started by AnsimuzApplication", Python.isStarted())

        // Verify initialize() does not block the Android main thread.
        val mainElapsedMs = AtomicLong(-1L)
        val completedImmediately = AtomicBoolean(true)
        val initFutureRef = arrayOfNulls<CompletableFuture<ResolverStatus>>(1)
        val posted = CountDownLatch(1)
        val tColdStart = System.nanoTime()
        Handler(Looper.getMainLooper()).post {
            val t0 = System.nanoTime()
            val f = backend.initialize()
            mainElapsedMs.set((System.nanoTime() - t0) / 1_000_000L)
            completedImmediately.set(f.isDone)
            initFutureRef[0] = f
            posted.countDown()
        }
        assertTrue("Main-thread post timed out", posted.await(TIMEOUT_SEC, TimeUnit.SECONDS))
        assertTrue("initialize() blocked main thread: ${mainElapsedMs.get()}ms", mainElapsedMs.get() < 500L)
        assertFalse("initialize() should execute asynchronously", completedImmediately.get())

        val status = await(initFutureRef[0]!!)
        val coldInitMs = (System.nanoTime() - tColdStart) / 1_000_000L

        val tWarmStart = System.nanoTime()
        val warmStatus = await(backend.initialize())
        val warmInitMs = (System.nanoTime() - tWarmStart) / 1_000_000L

        val expectedQjsPath = File(app.applicationInfo.nativeLibraryDir, "libqjs.so").absolutePath
        Log.i(
            BENCH_TAG,
            "init cold=${coldInitMs}ms warm=${warmInitMs}ms python=${status.pythonVersion} " +
                    "platform=${status.sysPlatform} machine=${status.machine} " +
                    "ytdlp=${status.ytdlpVersion} ejs=${status.ejsVersion} " +
                    "jsRuntime=${status.jsRuntime.mode}/${status.jsRuntime.engine}/${status.jsRuntime.version} " +
                    "qjsPath=${status.jsRuntime.path} vmHwmKb=${peakRssKb()}",
        )

        assertTrue(status.initialized)
        assertTrue(warmStatus.initialized)
        assertEquals("2026.11.23", status.ytdlpVersion)
        assertEquals("0.8.0", status.ejsVersion)
        assertEquals("bundled-quickjs", status.jsRuntime.mode)
        assertEquals("quickjs-ng", status.jsRuntime.engine)
        assertEquals("0.18.0", status.jsRuntime.version)
        assertEquals(expectedQjsPath, status.jsRuntime.path)
        assertTrue("Packaged libqjs.so must be available and executable", status.jsRuntime.available)
        assertTrue("Packaged QuickJS-NG v0.18.0 must satisfy yt-dlp version check", status.jsRuntime.supported)

        // Confirm Android app-private dirs were configured in Python.
        val py = Python.getInstance()
        val osMod = py.getModule("os")
        val tmpMod = py.getModule("tempfile")
        val expectedTmp = File(app.cacheDir, "tmp").absolutePath
        val expectedCache = File(app.cacheDir, "ytdlp").absolutePath
        val expectedData = File(app.filesDir, "ansimuz").absolutePath
        assertEquals(expectedTmp, osMod.get("environ")!!.callAttr("get", "TMPDIR").toString())
        assertEquals(expectedTmp, tmpMod.get("tempdir").toString())
        assertEquals(expectedCache, osMod.get("environ")!!.callAttr("get", "XDG_CACHE_HOME").toString())
        assertEquals(expectedData, osMod.get("environ")!!.callAttr("get", "ANSIMUZ_DATA_DIR").toString())

        // Direct native execution check of libqjs.so running a JS file from app-private tmp dir.
        val scriptFile = File(app.cacheDir, "tmp/qjs_exec_probe.js").apply {
            parentFile?.mkdirs()
            writeText("console.log('qjs_ok:' + (20 + 22));\n")
        }
        try {
            val proc = ProcessBuilder(expectedQjsPath, "--script", scriptFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val finished = proc.waitFor(10L, TimeUnit.SECONDS)
            assertTrue("libqjs.so timed out", finished)
            assertEquals("libqjs.so exited non-zero: $out", 0, proc.exitValue())
            assertEquals("qjs_ok:42", out)
        } finally {
            scriptFile.delete()
        }

        // Verify direct backend module imports succeed inside Chaquopy.
        val exceptionsMod = py.getModule("exceptions")
        val ytdlpProviderMod = py.getModule("providers.ytdlp")
        assertNotNull(exceptionsMod.get("ProviderError"))
        assertNotNull(ytdlpProviderMod.get("resolve_stream"))
    }

    @Test
    fun offlineEjsSolverFixturePassesWithPackagedQuickJsNg() {
        await(backend.initialize())
        val report = await(backend.runSelfTest(), timeoutSec = 30L)
        Log.i(
            BENCH_TAG,
            "selfTest elapsed=${report.elapsedMs}ms ytdlp=${report.ytdlpVersion} " +
                    "ejs=${report.ejsVersion} runtime=${report.jsRuntime}/${report.jsRuntimeEngine}/${report.jsRuntimeVersion} " +
                    "solver=${report.solverOutput} vmHwmKb=${peakRssKb()}",
        )
        assertEquals("2026.11.23", report.ytdlpVersion)
        assertEquals("0.8.0", report.ejsVersion)
        assertEquals("bundled-quickjs", report.jsRuntime)
        assertEquals("quickjs-ng", report.jsRuntimeEngine)
        assertEquals("0.18.0", report.jsRuntimeVersion)
        assertEquals("abc123_ok", report.solverOutput)
        assertFalse(report.ytdlpBinaryNeeded)

        val statusAfter = await(backend.getStatus())
        assertTrue("Expected selfTestPassed=true after offline fixture succeeded", statusAfter.jsRuntime.selfTestPassed)
    }

    @Test
    fun missingOrInvalidRuntimeAndInvalidUrlsReportStructuredErrors() {
        await(backend.initialize())

        // Invalid YouTube URLs fail cleanly with INVALID_URL.
        for (bad in listOf(
            "",
            "   ",
            "http://youtube.com/watch?v=dQw4w9WgXcQ",
            "file:///etc/passwd",
            "https://evil.example.com/watch?v=1"
        )) {
            val err = expectFailure(backend.resolveYouTubeStream(bad)) as MusicBackendException
            assertEquals("Expected INVALID_URL for '$bad'", MusicBackendErrorType.INVALID_URL, err.errorType)
        }

        // Verify Android runtime detection rejects a missing/non-existent executable
        // and does not fall back to PATH, always restore valid configuration afterward.
        val py = Python.getInstance()
        val musicBridge = py.getModule("ansimuz.music")
        val cacheDir = File(app.cacheDir, "ytdlp").absolutePath
        val dataDir = File(app.filesDir, "ansimuz").absolutePath
        val tmpDir = File(app.cacheDir, "tmp").absolutePath
        val logPath = File(app.filesDir, "logs/ytdlp.log").absolutePath
        try {
            val badInitRaw = musicBridge.callAttr(
                "initialize_backend",
                cacheDir,
                dataDir,
                tmpDir,
                logPath,
                File(app.filesDir, "nonexistent_qjs").absolutePath,
            ).toString()
            assertTrue(
                "Expected none runtime for missing qjs: $badInitRaw",
                badInitRaw.contains("\"jsRuntime\": \"none\"")
            )
            assertTrue(
                "Expected jsRuntimeAvailable false: $badInitRaw",
                badInitRaw.contains("\"jsRuntimeAvailable\": false")
            )

            val failRaw = musicBridge.callAttr("run_self_test").toString()
            assertTrue("Expected ok=false when JS runtime is missing: $failRaw", failRaw.contains("\"ok\": false"))
            assertTrue("Expected helpful missing-runtime message: $failRaw", failRaw.contains("No JS runtime detected"))
        } finally {
            await(backend.initialize())
        }

        // Cancellation of a future returned by resolveYouTubeStream leaves backend healthy.
        val cancelledFut = backend.resolveYouTubeStream("https://evil.example.com/cancelled")
        cancelledFut.cancel(true)
        assertTrue(cancelledFut.isCancelled || cancelledFut.isCompletedExceptionally)
        val afterCancel = await(backend.getStatus())
        assertTrue(afterCancel.jsRuntime.available)
    }

    @Test
    fun liveYouTubeStreamResolutionPreservesHeadersAndRepeatsCleanly() {
        val youtubeUrl = InstrumentationRegistry.getArguments().getString("youtube_url")?.trim()
        assumeTrue(
            "Provide -e youtube_url https://www.youtube.com/watch?v=... to verify live YouTube resolution",
            !youtubeUrl.isNullOrEmpty(),
        )

        await(backend.initialize())
        val first = await(backend.resolveYouTubeStream(youtubeUrl!!), timeoutSec = 60L)
        Log.i(BENCH_TAG, "liveResolve#1 $first vmHwmKb=${peakRssKb()}")

        assertTrue("Stream URL must be HTTPS", first.url.startsWith("https://"))
        assertNotNull("Expected non-null videoId", first.videoId)
        assertNotNull("Expected non-null title", first.title)
        assertEquals("2026.11.23", first.ytdlpVersion)
        assertEquals("bundled-quickjs", first.jsRuntime)
        assertTrue("Expected audio codec or extension", !first.audioCodec.isNullOrBlank() || !first.ext.isNullOrBlank())
        assertTrue("Expected HTTP headers map", first.headers.isNotEmpty())
        assertFalse("toString() must redact signed URL", first.toString().contains(first.url))

        // Repeat call verifies cached YoutubeDL instance reuse without crashing or leaking state.
        val second = await(backend.resolveYouTubeStream(youtubeUrl), timeoutSec = 60L)
        Log.i(BENCH_TAG, "liveResolve#2 $second vmHwmKb=${peakRssKb()}")
        assertTrue(second.url.startsWith("https://"))
        assertEquals(first.videoId, second.videoId)
        assertTrue(second.headers.isNotEmpty())
    }

    companion object {
        private const val TIMEOUT_SEC = 15L
        private const val BENCH_TAG = "AnsimuzMusicBench"
    }
}
