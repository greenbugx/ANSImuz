package com.greenbugx.ansimuz.music

import android.content.Context
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android-facing Kotlin boundary for the embedded ANSImuz Python music
 * backend (`yt-dlp` + `yt-dlp-ejs` + packaged QuickJS-NG challenge runtime).
 *
 * Design rules:
 * - Never exposes Chaquopy, `PyObject`, QuickJS contexts, or arbitrary script
 *   execution APIs to UI callers.
 * - Executes all Python and subprocess resolver work off the Android main
 *   thread on a single dedicated daemon executor (`ansimuz-music-backend`).
 * - Relies on `AnsimuzApplication` having started Chaquopy; never calls
 *   `Python.start`.
 * - Cooperative cancellation: cancelling a returned [CompletableFuture]
 *   prevents result delivery and skips work that has not started yet, but
 *   cannot forcibly interrupt an in-flight `yt-dlp` network read or solver
 *   subprocess already running inside Python.
 */
class MusicBackendClient(context: Context) {

    private val appContext: Context = context.applicationContext
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, EXECUTOR_THREAD_NAME).apply {
            isDaemon = true
        }
    }

    // Accessed exclusively on executor thread.
    private var bridgeModule: PyObject? = null

    /**
     * Configures app-private cache/data/tmp/log directories and the packaged
     * QuickJS-NG executable path (`nativeLibraryDir/libqjs.so`) on the backend.
     */
    fun initialize(): CompletableFuture<ResolverStatus> {
        val cacheDir = File(appContext.cacheDir, "ytdlp").absolutePath
        val dataDir = File(appContext.filesDir, "ansimuz").absolutePath
        val tmpDir = File(appContext.cacheDir, "tmp").absolutePath
        val logPath = File(appContext.filesDir, "logs/ytdlp.log").absolutePath
        val qjsPath = File(appContext.applicationInfo.nativeLibraryDir, QJS_LIBRARY_NAME).absolutePath

        return submit {
            val bridge = ensureBridge()
            val raw = bridge.callAttr(
                "initialize_backend",
                cacheDir,
                dataDir,
                tmpDir,
                logPath,
                qjsPath,
            ).toString()
            parseResolverStatus(parseOkEnvelope(raw, "initialize_backend"))
        }
    }

    /**
     * Returns embedded `yt-dlp`, `yt-dlp-ejs`, and JavaScript runtime status.
     */
    fun getStatus(): CompletableFuture<ResolverStatus> {
        return submit {
            val bridge = ensureBridge()
            val raw = bridge.callAttr("get_resolver_status").toString()
            parseResolverStatus(parseOkEnvelope(raw, "get_resolver_status"))
        }
    }

    /**
     * Runs the existing offline deterministic `yt-dlp` + `yt-dlp-ejs` solver
     * fixture against the packaged JavaScript runtime.
     */
    fun runSelfTest(): CompletableFuture<SelfTestReport> {
        return submit {
            val bridge = ensureBridge()
            val raw = bridge.callAttr("run_self_test").toString()
            val json = parseOkEnvelope(raw, "run_self_test")
            SelfTestReport(
                ytdlpVersion = json.requireNonBlankString("ytdlpVersion", "run_self_test"),
                ejsVersion = json.requireNonBlankString("ejsVersion", "run_self_test"),
                jsRuntime = json.requireNonBlankString("jsRuntime", "run_self_test"),
                jsRuntimeEngine = json.optNullableString("jsRuntimeEngine"),
                jsRuntimeVersion = json.optNullableString("jsRuntimeVersion"),
                jsRuntimePath = json.optNullableString("jsRuntimePath"),
                solverOutput = json.requireNonBlankString("solverOutput", "run_self_test"),
                ytdlpBinaryNeeded = json.optBoolean("ytdlpBinaryNeeded", false),
                elapsedMs = json.optLong("elapsedMs", 0L),
            )
        }
    }

    /**
     * Resolves a YouTube or YouTube Music URL into a direct playable audio
     * stream URL and required HTTP headers.
     */
    fun resolveYouTubeStream(
        url: String,
        background: Boolean = false,
    ): CompletableFuture<ResolvedAudioStream> {
        val cancelled = AtomicBoolean(false)
        val future = object : CompletableFuture<ResolvedAudioStream>() {
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                cancelled.set(true)
                return super.cancel(mayInterruptIfRunning)
            }
        }
        executor.execute {
            if (cancelled.get() || future.isCancelled) {
                return@execute
            }
            try {
                val bridge = ensureBridge()
                val raw = bridge.callAttr("resolve_youtube_stream", url, background).toString()
                if (cancelled.get() || future.isCancelled) {
                    return@execute
                }
                val json = parseOkEnvelope(raw, "resolve_youtube_stream")
                val headersObj = json.optJSONObject("headers")
                val headers = LinkedHashMap<String, String>()
                if (headersObj != null) {
                    val keys = headersObj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        headers[key] = headersObj.optString(key, "")
                    }
                }
                val stream = ResolvedAudioStream(
                    url = json.requireNonBlankString("url", "resolve_youtube_stream"),
                    headers = headers,
                    expiresAtEpochSeconds = if (json.isNull("expires_at")) null else json.optLong("expires_at"),
                    ext = json.optNullableString("ext"),
                    audioCodec = json.optNullableString("acodec"),
                    audioBitrateKbps = if (json.isNull("abr")) null else json.optDouble("abr").takeIf { it.isFinite() },
                    durationSeconds = if (json.isNull("duration_s")) null else json.optDouble("duration_s").takeIf { it.isFinite() },
                    videoId = json.optNullableString("video_id"),
                    title = json.optNullableString("title"),
                    ytdlpVersion = json.optNullableString("ytdlp_version"),
                    jsRuntime = json.optNullableString("js_runtime"),
                    elapsedMs = json.optLong("elapsedMs", 0L),
                )
                if (!cancelled.get() && !future.isCancelled) {
                    future.complete(stream)
                }
            } catch (error: PyException) {
                if (!cancelled.get() && !future.isCancelled) {
                    future.completeExceptionally(
                        MusicBackendException(
                            errorType = MusicBackendErrorType.BRIDGE_ERROR,
                            message = error.message ?: "Python music backend raised an exception.",
                            cause = error,
                        ),
                    )
                }
            } catch (error: Throwable) {
                if (!cancelled.get() && !future.isCancelled) {
                    future.completeExceptionally(error)
                }
            }
        }
        return future
    }

    private fun <T> submit(operation: () -> T): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        executor.execute {
            if (future.isCancelled) {
                return@execute
            }
            try {
                val value = operation()
                if (!future.isCancelled) {
                    future.complete(value)
                }
            } catch (error: PyException) {
                if (!future.isCancelled) {
                    future.completeExceptionally(
                        MusicBackendException(
                            errorType = MusicBackendErrorType.BRIDGE_ERROR,
                            message = error.message ?: "Python music backend raised an exception.",
                            cause = error,
                        ),
                    )
                }
            } catch (error: Throwable) {
                if (!future.isCancelled) {
                    future.completeExceptionally(error)
                }
            }
        }
        return future
    }

    private fun ensureBridge(): PyObject {
        bridgeModule?.let { return it }
        if (!Python.isStarted()) {
            throw MusicBackendException(
                errorType = MusicBackendErrorType.BRIDGE_ERROR,
                message = "Chaquopy Python runtime is not started. Ensure AnsimuzApplication initializes Python.",
            )
        }
        val module = Python.getInstance().getModule(BRIDGE_MODULE_NAME)
        bridgeModule = module
        return module
    }

    private fun parseOkEnvelope(raw: String, operation: String): JSONObject {
        val json = try {
            JSONObject(raw)
        } catch (e: Exception) {
            throw MusicBackendException(
                errorType = MusicBackendErrorType.BRIDGE_ERROR,
                message = "Invalid JSON response from music backend for $operation.",
                cause = e,
            )
        }
        if (json.optBoolean("ok", false)) {
            return json
        }
        val pyErrorName = json.optNullableString("errorType")
        val message = json.optNullableString("error") ?: "Music backend operation failed: $operation"
        throw MusicBackendException(
            errorType = mapErrorType(pyErrorName),
            message = message,
            pythonErrorName = pyErrorName,
        )
    }

    private fun parseResolverStatus(json: JSONObject): ResolverStatus = ResolverStatus(
        initialized = json.optBoolean("initialized", false),
        pythonVersion = json.optString("pythonVersion", "unknown"),
        sysPlatform = json.optString("sysPlatform", "unknown"),
        machine = json.optString("machine", "unknown"),
        ytdlpVersion = json.requireNonBlankString("ytdlpVersion", "resolver_status"),
        ytdlpBundleAge = json.optNullableString("ytdlpBundleAge"),
        ejsVersion = json.requireNonBlankString("ejsVersion", "resolver_status"),
        jsRuntime = JsRuntimeStatus(
            mode = json.optString("jsRuntime", "none"),
            engine = json.optNullableString("jsRuntimeEngine"),
            version = json.optNullableString("jsRuntimeVersion"),
            path = json.optNullableString("jsRuntimePath"),
            available = json.optBoolean("jsRuntimeAvailable", false),
            supported = json.optBoolean("jsRuntimeSupported", false),
            selfTestPassed = json.optBoolean("selfTestPassed", false),
        ),
    )

    private fun mapErrorType(pyErrorName: String?): MusicBackendErrorType = when (pyErrorName) {
        "BackendNotInitialized" -> MusicBackendErrorType.BACKEND_NOT_INITIALIZED
        "ValueError" -> MusicBackendErrorType.INVALID_URL
        "JsRuntimeError" -> MusicBackendErrorType.JS_RUNTIME_ERROR
        "ResolverOutdatedError" -> MusicBackendErrorType.RESOLVER_OUTDATED
        "BotCheckError" -> MusicBackendErrorType.BOT_CHECK
        "GeoBlockedError" -> MusicBackendErrorType.GEO_BLOCKED
        "RateLimitError" -> MusicBackendErrorType.RATE_LIMITED
        "AuthenticationError" -> MusicBackendErrorType.AUTHENTICATION_ERROR
        "NetworkError" -> MusicBackendErrorType.NETWORK_ERROR
        "StreamUnavailableError" -> MusicBackendErrorType.STREAM_UNAVAILABLE
        "TrackNotFoundError" -> MusicBackendErrorType.TRACK_NOT_FOUND
        "ProviderError" -> MusicBackendErrorType.PROVIDER_ERROR
        else -> MusicBackendErrorType.BRIDGE_ERROR
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.requireNonBlankString(key: String, operation: String): String {
        val value = optNullableString(key)
        if (value.isNullOrBlank()) {
            throw MusicBackendException(
                errorType = MusicBackendErrorType.BRIDGE_ERROR,
                message = "Music backend response for $operation is missing '$key'.",
            )
        }
        return value
    }

    companion object {
        private const val BRIDGE_MODULE_NAME = "ansimuz.music"
        private const val EXECUTOR_THREAD_NAME = "ansimuz-music-backend"
        private const val QJS_LIBRARY_NAME = "libqjs.so"
    }
}
