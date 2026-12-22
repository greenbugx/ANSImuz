package com.greenbugx.ansimuz.music

import android.content.Context
import android.net.ConnectivityManager
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.greenbugx.ansimuz.app.AnsimuzApplication
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Android-facing Kotlin boundary for the embedded ANSImuz Python music
 * backend (`yt-dlp` + `yt-dlp-ejs` + packaged QuickJS-NG challenge runtime).
 *
 * Design rules:
 * - Never exposes Chaquopy, `PyObject`, QuickJS contexts, or arbitrary script
 *   execution APIs to UI callers.
 * - Executes all Python and subprocess resolver work off the Android main
 *   thread on a small bounded daemon pool (`ansimuz-music-backend-*`) so
 *   independent Home, Explore, Search, Catalog, and stream-resolution requests
 *   do not serialize behind each other.
 * - Relies on `AnsimuzApplication` having started Chaquopy; never calls
 *   `Python.start`.
 * - Cooperative cancellation: cancelling a returned [CompletableFuture]
 *   prevents result delivery and skips work that has not started yet, but
 *   cannot forcibly interrupt an in-flight `yt-dlp` network read or solver
 *   subprocess already running inside Python.
 */
class MusicBackendClient(context: Context) {

    private val appContext: Context = context.applicationContext
    private val threadCounter = AtomicInteger(0)
    private val executor: ExecutorService = Executors.newFixedThreadPool(BACKEND_POOL_SIZE) { runnable ->
        Thread(runnable, "$EXECUTOR_THREAD_NAME-${threadCounter.incrementAndGet()}").apply {
            isDaemon = true
        }
    }

    private val bridgeLock = Any()

    @Volatile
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
     * Returns redacted backend cache, probe, request, and cooldown counters.
     */
    fun getDebugMetrics(): CompletableFuture<BackendDebugMetrics> {
        return submit {
            val bridge = ensureBridge()
            val raw = bridge.callAttr("get_debug_metrics").toString()
            val json = parseOkEnvelope(raw, "get_debug_metrics")
            val meta = json.optJSONObject("metadata") ?: JSONObject()
            val metaCd = meta.optJSONObject("cooldown") ?: JSONObject()
            val endpoints = meta.optJSONObject("requestsByEndpoint") ?: JSONObject()
            val epSummary = buildList {
                val keys = endpoints.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    add("${k.substringAfterLast('.')}=${endpoints.optInt(k, 0)}")
                }
            }.sorted().joinToString(", ").ifEmpty { "none" }
            val stream = json.optJSONObject("stream") ?: JSONObject()
            BackendDebugMetrics(
                metadataCacheHitsFresh = meta.optInt("hitsFresh", 0),
                metadataCacheHitsStale = meta.optInt("hitsStale", 0),
                metadataCacheMisses = meta.optInt("misses", 0),
                metadataSingleFlightJoined = meta.optInt("singleFlightJoined", 0),
                metadataTransportRetries = meta.optInt("transportRetries", 0),
                metadataCooldownActive = metaCd.optBoolean("active", false),
                streamCacheEntries = stream.optInt("streamCacheEntries", 0),
                streamCacheHits = stream.optInt("streamCacheHits", 0),
                streamCacheMisses = stream.optInt("streamCacheMisses", 0),
                streamSingleFlightJoined = stream.optInt("streamSingleFlightJoined", 0),
                probeSuccess = stream.optInt("probeSuccess", 0),
                probeFail = stream.optInt("probeFail", 0),
                cooldownStarts = stream.optInt("cooldownStarts", 0),
                streamCooldownActive = stream.optBoolean("streamCooldownActive", false),
                endpointSummary = epSummary,
            )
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
        forceRefresh: Boolean = false,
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
                val qualityTier = if (isMeteredNetwork()) QUALITY_DATA_SAVER else QUALITY_STANDARD
                val raw = bridge.callAttr(
                    "resolve_youtube_stream",
                    url,
                    background,
                    qualityTier,
                    forceRefresh,
                ).toString()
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

    /**
     * Evicts cached stream state for [url] and resolves a fresh stream for
     * mid-track HTTP 403/410 recovery.
     */
    fun refreshYouTubeStream(
        url: String,
        background: Boolean = false,
    ): CompletableFuture<ResolvedAudioStream> =
        resolveYouTubeStream(url = url, background = background, forceRefresh = true)

    private fun isMeteredNetwork(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        cm?.isActiveNetworkMetered == true
    }.getOrDefault(false)

    /**
     * Executes a music search through the `ansimuz.music.search_tracks` JSON
     * boundary on the existing `ansimuz-music-backend` daemon executor.
     *
     * Cooperative cancellation skips work that has not started yet and
     * discards late results, but cannot forcibly interrupt an in-flight
     * Python HTTP read.
     */
    internal fun searchTracksJson(
        query: String,
        providerId: String,
        limit: Int,
    ): CompletableFuture<String> =
        submitBridgeJson("search_tracks", query, providerId, limit)

    internal fun getArtistJson(artistId: String): CompletableFuture<String> =
        submitBridgeJson("get_artist", artistId)

    internal fun getArtistAlbumsJson(
        artistId: String,
        limit: Int,
        browseId: String?,
        params: String?,
        section: String,
    ): CompletableFuture<String> =
        submitBridgeJson("get_artist_albums", artistId, limit, browseId, params, section)

    internal fun getAlbumJson(albumId: String): CompletableFuture<String> =
        submitBridgeJson("get_album", albumId)

    internal fun getPlaylistJson(
        playlistId: String,
        limit: Int,
        offset: Int,
        forceRefresh: Boolean = false,
    ): CompletableFuture<String> =
        submitBridgeJson("get_playlist", playlistId, limit, offset, forceRefresh)

    internal fun getHomeJson(
        limit: Int = 8,
        forceRefresh: Boolean = false,
    ): CompletableFuture<String> =
        submitBridgeJson("get_home", limit, forceRefresh)

    internal fun getExploreJson(
        forceRefresh: Boolean = false,
    ): CompletableFuture<String> =
        submitBridgeJson("get_explore", forceRefresh)

    internal fun getHomeFeedJson(
        limit: Int = 8,
        forceRefresh: Boolean = false,
    ): CompletableFuture<String> =
        submitBridgeJson("get_home_feed", limit, forceRefresh)

    internal fun getMetadataCacheStatsJson(): CompletableFuture<String> =
        submitBridgeJson("get_metadata_cache_stats")

    private fun submitBridgeJson(
        methodName: String,
        vararg args: Any?,
    ): CompletableFuture<String> {
        val cancelled = AtomicBoolean(false)
        val future = object : CompletableFuture<String>() {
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
                val raw = bridge.callAttr(methodName, *args).toString()
                if (!cancelled.get() && !future.isCancelled) {
                    future.complete(raw)
                }
            } catch (error: PyException) {
                if (!cancelled.get() && !future.isCancelled) {
                    future.completeExceptionally(
                        MusicBackendException(
                            errorType = MusicBackendErrorType.BRIDGE_ERROR,
                            message = error.message ?: "Python music backend call '$methodName' failed.",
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

    /**
     * Warms up Chaquopy and bridge module registration asynchronously off the main thread.
     */
    fun warmupAsync() {
        executor.execute {
            runCatching { ensureBridge() }
        }
    }

    private fun ensureBridge(): PyObject {
        bridgeModule?.let { return it }
        synchronized(bridgeLock) {
            bridgeModule?.let { return it }
            if (!Python.isStarted()) {
                val app = appContext as? AnsimuzApplication
                if (app != null) {
                    app.ensurePythonStarted()
                } else {
                    Python.start(AndroidPlatform(appContext))
                }
            }
            val module = Python.getInstance().getModule(BRIDGE_MODULE_NAME)
            // Configure persistent metadata cache early so Home/Explore/Catalog
            // benefit from disk caching even before yt-dlp initialize() runs.
            val cacheDir = File(appContext.filesDir, "ansimuz/metadata_cache").absolutePath
            runCatching { module.callAttr("configure_metadata_cache", cacheDir) }
            bridgeModule = module
            return module
        }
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
        private const val BACKEND_POOL_SIZE = 3
        private const val QJS_LIBRARY_NAME = "libqjs.so"
        private const val QUALITY_STANDARD = "standard"
        private const val QUALITY_DATA_SAVER = "data_saver"
    }
}
