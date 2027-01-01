package com.greenbugx.ansimuz.music

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.core.network.BackendHttpException
import com.greenbugx.ansimuz.history.ListeningHistoryDatabase
import com.greenbugx.ansimuz.history.RoomHomeFeedStore
import com.greenbugx.ansimuz.home.HomeFeedRepository
import com.greenbugx.ansimuz.home.HomeOnlineFeed
import com.greenbugx.ansimuz.music.catalog.CatalogUnavailableException
import com.greenbugx.ansimuz.music.catalog.InnerTubeCatalog
import com.greenbugx.ansimuz.music.monochrome.MonochromeDiscovery
import com.greenbugx.ansimuz.music.recommendation.QueueRecommendationProvider
import com.greenbugx.ansimuz.music.recommendation.QueueRecommendationRepository
import com.greenbugx.ansimuz.music.recommendation.SharedPrefsNegativeSignalStore
import com.greenbugx.ansimuz.music.stream.AudioStreamResolver
import com.greenbugx.ansimuz.music.stream.InnerTubeXStreamResolver
import com.greenbugx.ansimuz.taste.CatalogTastePickerDataSource
import com.greenbugx.ansimuz.taste.TastePickerDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Android-facing Kotlin boundary for the native ANSImuz music backend.
 *
 * Composition:
 * - [InnerTubeCatalog] for YouTube Music search, album, artist, playlist and
 *   Home browse pages.
 * - [InnerTubeXStreamResolver] for audio stream extraction.
 * - [HomeFeedRepository] for the cached, history-seeded Home feed.
 *
 * Rules:
 * - No Python, no Chaquopy, no `yt-dlp`, no TUI bridge call.
 * - All work runs off the main thread on a small daemon pool.
 * - Cancelling a returned future suppresses result delivery and stale work.
 * - JSON envelopes keep the shapes the existing catalog and search clients parse.
 */
class MusicBackendClient internal constructor(
    context: Context,
    private val http: BackendHttp,
    private val streamResolver: AudioStreamResolver,
    private val audioQualityPreferences: AudioQualityPreferenceStore,
    private val meteredNetworkProvider: () -> Boolean,
) {
    private constructor(
        context: Context,
        http: BackendHttp,
        audioQualityPreferences: AudioQualityPreferenceStore,
    ) : this(
        context = context,
        http = http,
        streamResolver = InnerTubeXStreamResolver(http),
        audioQualityPreferences = audioQualityPreferences,
        meteredNetworkProvider = { isActiveNetworkMetered(context.applicationContext) },
    )

    constructor(context: Context) : this(
        context = context,
        http = BackendHttp(),
        audioQualityPreferences = SharedPrefsAudioQualityPreferenceStore(context.applicationContext),
    )

    constructor(
        context: Context,
        audioQualityPreferences: AudioQualityPreferenceStore,
    ) : this(
        context = context,
        http = BackendHttp(),
        audioQualityPreferences = audioQualityPreferences,
    )

    private val appContext: Context = context.applicationContext
    private val threadCounter = AtomicInteger(0)
    private val executor: ExecutorService =
        Executors.newFixedThreadPool(BACKEND_POOL_SIZE) { runnable ->
            Thread(runnable, "$EXECUTOR_THREAD_NAME-${threadCounter.incrementAndGet()}").apply {
                isDaemon = true
            }
        }

    private val streamResolveExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ansimuz-music-stream-resolve").apply { isDaemon = true }
        }
    private val prefetchExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ansimuz-music-prefetch").apply { isDaemon = true }
        }

    private val catalog = InnerTubeCatalog(http)

    /** Picker catalog/artist-search boundary backed by the project-owned InnerTube catalog. */
    internal val tastePickerDataSource: TastePickerDataSource
        get() = CatalogTastePickerDataSource(catalog)

    /** Room-backed Home feed cache and recommendation coordinator. */
    val homeFeed: HomeFeedRepository =
        HomeFeedRepository(
            store =
                RoomHomeFeedStore(
                    ListeningHistoryDatabase.getInstance(appContext).listeningHistoryDao(),
                ),
            monochrome = MonochromeDiscovery(http),
            catalog = catalog,
            metrics = http.metrics,
            useMonochromeDiscovery = USE_MONOCHROME_DISCOVERY,
            negativeSignalStore = SharedPrefsNegativeSignalStore(appContext),
        )

    private val queueRecommendationsRepo =
        QueueRecommendationRepository(
            store =
                RoomHomeFeedStore(
                    ListeningHistoryDatabase.getInstance(appContext).listeningHistoryDao(),
                ),
            catalog = catalog,
            http = http,
            metrics = http.metrics,
            negativeSignalStore = SharedPrefsNegativeSignalStore(appContext),
        )

    /** Cached, single-flight recommendation provider for playback queue autoplay. */
    val queueRecommendations: QueueRecommendationProvider
        get() = queueRecommendationsRepo

    val streamCacheVersion: StateFlow<Long>
        get() = streamResolver.cacheVersion

    fun initialize(): CompletableFuture<ResolverStatus> = submit { resolverStatus() }

    fun getStatus(): CompletableFuture<ResolverStatus> = submit { resolverStatus() }

    /**
     * Redacted aggregate counters for the debug panel. Stream URLs, headers and
     * identity values are never included.
     */
    fun getDebugMetrics(): CompletableFuture<BackendDebugMetrics> =
        submit {
            val feedMetrics = homeFeed.metrics()
            BackendDebugMetrics(
                metadataCacheHitsFresh = feedMetrics.cacheHits.get().toInt(),
                metadataCacheHitsStale = feedMetrics.staleCacheHits.get().toInt(),
                metadataCacheMisses = feedMetrics.cacheMisses.get().toInt(),
                metadataSingleFlightJoined = feedMetrics.singleFlightJoined.get().toInt(),
                metadataTransportRetries = feedMetrics.retryCount.get().toInt(),
                metadataCooldownActive = http.isCoolingDown("monochrome") || http.isCoolingDown("ytmusic"),
                streamCacheEntries = streamResolver.cachedStreamCount(),
                streamCacheHits = streamResolver.streamCacheHits().toInt(),
                streamCacheMisses = streamResolver.streamCacheMisses().toInt(),
                streamSingleFlightJoined = streamResolver.streamSingleFlightJoined().toInt(),
                probeSuccess = streamResolver.streamResolveSuccesses().toInt(),
                probeFail = streamResolver.streamResolveFailures().toInt(),
                cooldownStarts = feedMetrics.cooldownCount.get().toInt(),
                streamCooldownActive = false,
                endpointSummary =
                    buildString {
                        append("requests=${feedMetrics.requestCount.get()}")
                        append(", failures=${feedMetrics.failureCount.get()}")
                        append(", rateLimited=${feedMetrics.rateLimitCount.get()}")
                        append(", avgLatencyMs=${feedMetrics.averageLatencyMs}")
                        append(", statusCodes=${feedMetrics.statusSummary().ifEmpty { "none" }}")
                    },
            )
        }

    /**
     * Offline check of the native backend: identifier matching, envelope shapes
     * and the streaming library version. Live extraction is intentionally not
     * performed here.
     * Playback exercises it on the real device.
     */
    fun runSelfTest(): CompletableFuture<SelfTestReport> =
        submit {
            val startedAt = System.currentTimeMillis()
            val checks = mutableListOf<String>()
            val sample =
                com.greenbugx.ansimuz.music.identity.CatalogCandidate(
                    videoId = "dQw4w9WgXcQ",
                    title = "Sample Song",
                    artistNames = listOf("Sample Artist"),
                    albumTitle = null,
                    durationMs = 200_000L,
                )
            val match =
                com.greenbugx.ansimuz.music.identity.TrackMatcher.bestMatch(
                    title = "Sample Song",
                    artistNames = listOf("Sample Artist"),
                    durationMs = 200_000L,
                    candidates = listOf(sample),
                )
            checks.add(if (match != null) "match:ok" else "match:failed")
            val parsed =
                com.greenbugx.ansimuz.music.monochrome.MonochromeDiscovery.parseRadio(
                    """{"tracks":[{"trackId":"x:test","title":"T","artistNames":["A"],"duration":1000}]}""",
                )
            checks.add(if (parsed.size == 1) "monochrome-parser:ok" else "monochrome-parser:failed")
            checks.add(
                if (InnerTubeXStreamResolver.videoIdFromUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ") ==
                    "dQw4w9WgXcQ"
                ) {
                    "video-id:ok"
                } else {
                    "video-id:failed"
                },
            )
            val passed = checks.none { it.endsWith("failed") }
            SelfTestReport(
                ytdlpVersion = "InnerTubeX ${InnerTubeXStreamResolver.LIBRARY_VERSION}",
                ejsVersion = "n/a (native)",
                jsRuntime = "quackjs (hosted)",
                jsRuntimeEngine = "quackjs",
                jsRuntimeVersion = "0.1.4",
                jsRuntimePath = null,
                solverOutput = "${if (passed) "PASS" else "FAIL"} ${checks.joinToString(" ")}",
                ytdlpBinaryNeeded = false,
                elapsedMs = System.currentTimeMillis() - startedAt,
            )
        }

    /**
     * Resolves a YouTube or YouTube Music URL into a playable audio stream plus
     * the headers the player must send.
     */
    fun resolveYouTubeStream(
        url: String,
        background: Boolean = false,
        forceRefresh: Boolean = false,
    ): CompletableFuture<ResolvedAudioStream> {
        val cancelled = AtomicBoolean(false)
        val jobRef = AtomicReference<kotlinx.coroutines.Job?>(null)
        val future =
            object : CompletableFuture<ResolvedAudioStream>() {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                    cancelled.set(true)
                    jobRef.get()?.cancel()
                    return super.cancel(mayInterruptIfRunning)
                }
            }
        val targetExecutor = if (background) prefetchExecutor else streamResolveExecutor
        targetExecutor.execute {
            if (cancelled.get() || future.isCancelled) return@execute
            try {
                val videoId =
                    InnerTubeXStreamResolver.videoIdFromUrl(url)
                        ?: throw MusicBackendException(
                            MusicBackendErrorType.INVALID_URL,
                            "The requested item has no valid YouTube video id.",
                        )
                val savedPreference = audioQualityPreferences.getPreference()
                val meteredAtStart =
                    if (savedPreference == AudioQualityPreference.AUTO) {
                        meteredNetworkProvider()
                    } else {
                        null
                    }
                val effectiveQuality = savedPreference.resolveEffectiveQuality(isMetered = meteredAtStart == true)
                safeDebugLog(
                    "Resolving stream: videoId=$videoId, background=$background, " +
                        "forceRefresh=$forceRefresh, savedPreference=$savedPreference, " +
                        "meteredNetwork=$meteredAtStart, effectiveQuality=$effectiveQuality",
                )
                val stream =
                    try {
                        runBlocking {
                            val deferred =
                                async {
                                    streamResolver.resolve(
                                        videoId = videoId,
                                        quality = effectiveQuality,
                                        forceRefresh = forceRefresh,
                                    )
                                }
                            jobRef.set(deferred)
                            if (cancelled.get() || future.isCancelled) deferred.cancel()
                            deferred.await()
                        }
                    } catch (cancelledError: CancellationException) {
                        future.cancel(true)
                        return@execute
                    }
                safeDebugLog(
                    "Stream resolved: videoId=$videoId, snapshotPref=$savedPreference, " +
                        "effectiveQuality=$effectiveQuality, returnedQuality=${stream.requestedQuality}, " +
                        "codec=${stream.audioCodec}, bitrateKbps=${stream.audioBitrateKbps}, " +
                        "ext=${stream.ext}, elapsedMs=${stream.elapsedMs}",
                )
                if (!cancelled.get() && !future.isCancelled) {
                    future.complete(stream)
                }
            } catch (error: MusicBackendException) {
                if (!cancelled.get() && !future.isCancelled) {
                    future.completeExceptionally(error)
                }
            } catch (error: Throwable) {
                if (!cancelled.get() && !future.isCancelled) {
                    future.completeExceptionally(
                        MusicBackendException(
                            errorType = MusicBackendErrorType.PROVIDER_ERROR,
                            message = "Stream resolution failed: ${error::class.java.simpleName}.",
                            cause = error,
                        ),
                    )
                }
            }
        }
        return future
    }

    fun refreshYouTubeStream(
        url: String,
        background: Boolean = false,
    ): CompletableFuture<ResolvedAudioStream> =
        resolveYouTubeStream(url = url, background = background, forceRefresh = true)

    fun isSongCached(
        videoId: String?,
        sourceUrl: String? = null,
    ): Boolean {
        val cleanId = resolveVideoId(videoId, sourceUrl) ?: return false
        return streamResolver.isCached(cleanId)
    }

    fun cachedStreamUrls(
        videoId: String?,
        sourceUrl: String? = null,
    ): List<String> {
        val cleanId = resolveVideoId(videoId, sourceUrl) ?: return emptyList()
        return streamResolver.cachedUrls(cleanId)
    }

    fun removeSongFromCache(
        videoId: String?,
        sourceUrl: String? = null,
    ): List<String> {
        val cleanId = resolveVideoId(videoId, sourceUrl) ?: return emptyList()
        val urls = streamResolver.cachedUrls(cleanId)
        streamResolver.evict(cleanId)
        catalog.evictSongAbout(cleanId)
        return urls
    }

    fun evictCachedStream(videoId: String) {
        removeSongFromCache(videoId)
    }

    private fun resolveVideoId(
        videoId: String?,
        sourceUrl: String?,
    ): String? =
        videoId?.trim()?.takeIf { it.isNotEmpty() }
            ?: sourceUrl?.let(InnerTubeXStreamResolver::videoIdFromUrl)

    private fun safeDebugLog(message: String) {
        try {
            Log.d(TAG, message)
        } catch (_: Throwable) {
            // Ignored on plain JVM unit tests where android.util.Log is stubbed.
        }
    }

    private fun resolverStatus(): ResolverStatus =
        ResolverStatus(
            initialized = true,
            pythonVersion = "kotlin-native",
            sysPlatform = "android/${Build.VERSION.RELEASE}",
            machine = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
            ytdlpVersion = "InnerTubeX ${InnerTubeXStreamResolver.LIBRARY_VERSION}",
            ytdlpBundleAge = null,
            ejsVersion = "n/a (native)",
            jsRuntime =
                JsRuntimeStatus(
                    mode = "hosted",
                    engine = "quackjs",
                    version = "0.1.4",
                    path = null,
                    available = true,
                    supported = true,
                    selfTestPassed = false,
                ),
        )

    // JSON methods consumed by MusicSearchClient and MusicCatalogClient

    internal fun searchTracksJson(
        query: String,
        providerId: String,
        limit: Int,
    ): CompletableFuture<String> =
        submitJson {
            if (providerId.trim().lowercase() != "ytmusic") {
                errorEnvelope("UnsupportedProviderError", "Only YouTube Music search is supported.")
            } else {
                homeFeed.searchJson(query, limit)
            }
        }

    internal fun getArtistJson(artistId: String): CompletableFuture<String> =
        submitJson {
            homeFeed.getArtistJson(artistId)
        }

    internal fun getArtistAlbumsJson(
        artistId: String,
        limit: Int,
        browseId: String?,
        params: String?,
        section: String,
    ): CompletableFuture<String> =
        submitJson {
            homeFeed.getArtistAlbumsJson(artistId, limit, browseId, params, section)
        }

    internal fun getAlbumJson(albumId: String): CompletableFuture<String> =
        submitJson {
            homeFeed.getAlbumJson(albumId)
        }

    internal fun getSongAbout(videoId: String): CompletableFuture<SongAboutDetails> =
        submit {
            runBlocking { catalog.songAboutDetails(videoId) }
        }

    internal fun getTrackArtists(videoId: String): CompletableFuture<List<CatalogArtistRef>> =
        submit {
            runBlocking { catalog.trackArtists(videoId) }
        }

    internal fun resolveArtistIdByName(name: String): CompletableFuture<String?> =
        submit {
            runBlocking { catalog.resolveArtistIdByName(name) }
        }

    internal fun enrichArtistProfiles(artists: List<CatalogArtistRef>): CompletableFuture<List<CatalogArtistRef>> =
        submit {
            runBlocking { catalog.enrichArtistProfiles(artists) }
        }

    /**
     * Monochrome catalog search for Home mood tabs: one bounded request builds
     * the tab's matched songs and metadata-only album rows. Album tracks are
     * loaded lazily through [getAlbumJson] after the listener opens an album.
     */
    internal fun searchMoodFeedJson(
        query: String,
        limit: Int,
        forceRefresh: Boolean = false,
    ): CompletableFuture<String> =
        submitJson {
            homeFeed.searchMoodFeedJson(query, limit, forceRefresh)
        }

    internal fun getPlaylistJson(
        playlistId: String,
        limit: Int,
        offset: Int,
        forceRefresh: Boolean = false,
    ): CompletableFuture<String> =
        submitJson {
            catalog.playlistJson(playlistId, limit, offset)
        }

    internal fun getHomeJson(
        limit: Int = 8,
        forceRefresh: Boolean = false,
    ): CompletableFuture<String> = feedJson(forceRefresh, limit) { it.homeJson }

    internal fun getTastePickerCatalogJson(): CompletableFuture<String> = submitJson { catalog.pickerCatalogJson() }

    internal fun getTasteArtistSuggestionsJson(limit: Int = 12): CompletableFuture<String> =
        submitJson { catalog.artistSuggestionsJson(limit) }

    internal fun searchTasteArtistsJson(
        query: String,
        limit: Int = 8,
    ): CompletableFuture<String> = submitJson { catalog.searchArtistsJson(query, limit) }

    internal fun getTasteCategoryBrowseJson(
        categoryId: String,
        browseParams: String?,
        limit: Int = 20,
    ): CompletableFuture<String> = submitJson { catalog.categoryBrowseJson(categoryId, browseParams, limit) }

    internal fun getExploreJson(forceRefresh: Boolean = false): CompletableFuture<String> =
        feedJson(forceRefresh, null) { it.exploreJson }

    internal fun getHomeFeedJson(
        limit: Int = 8,
        forceRefresh: Boolean = false,
    ): CompletableFuture<String> = feedJson(forceRefresh, limit) { it.homeJson }

    internal fun getRadioJson(
        seedVideoId: String,
        forceRefresh: Boolean = false,
    ): CompletableFuture<String> {
        val clean = seedVideoId.trim()
        if (MonochromeDiscovery.isValidSeed(clean)) {
            return feedJson(forceRefresh, null) { it.personalSectionsJson }
        }
        if (!VIDEO_ID.matches(clean)) {
            return CompletableFuture<String>().apply {
                completeExceptionally(
                    MusicBackendException(
                        MusicBackendErrorType.INVALID_URL,
                        "A valid Monochrome seed or YouTube video id is required.",
                    ),
                )
            }
        }
        return submitJson {
            catalog.radioItemsJson(clean, RADIO_ITEM_LIMIT)
        }
    }

    internal fun getMetadataCacheStatsJson(): CompletableFuture<String> =
        getDebugMetrics()
            .thenApply { metrics ->
                JSONObject()
                    .apply {
                        put("ok", true)
                        put("hitsFresh", metrics.metadataCacheHitsFresh)
                        put("hitsStale", metrics.metadataCacheHitsStale)
                        put("misses", metrics.metadataCacheMisses)
                        put("singleFlightJoined", metrics.metadataSingleFlightJoined)
                        put("cooldownActive", metrics.metadataCooldownActive)
                    }.toString()
            }

    private fun feedJson(
        forceRefresh: Boolean,
        limit: Int?,
        selector: (HomeOnlineFeed) -> String?,
    ): CompletableFuture<String> =
        homeFeed.load(forceRefresh).thenApply { feed ->
            val envelope = selector(feed) ?: emptyFeedEnvelope()
            if (limit == null) envelope else trimSections(envelope, limit)
        }

    private fun trimSections(
        envelope: String,
        limit: Int,
    ): String {
        val bounded = limit.coerceIn(1, MAX_FEED_SECTION_ITEMS)
        return try {
            val root = JSONObject(envelope)
            val sections = root.optJSONArray("sections") ?: return envelope
            val trimmed = org.json.JSONArray()
            for (i in 0 until sections.length()) {
                val section = sections.optJSONObject(i) ?: continue
                val items = section.optJSONArray("items") ?: org.json.JSONArray()
                val limitedItems = org.json.JSONArray()
                for (j in 0 until items.length().coerceAtMost(bounded)) {
                    items.opt(j)?.let { limitedItems.put(it) }
                }
                section.put("items", limitedItems)
                trimmed.put(section)
            }
            root.put("sections", trimmed)
            root.toString()
        } catch (_: Exception) {
            envelope
        }
    }

    /** Warms the InnerTube session after the first frame. Downloads no media. */
    fun warmupAsync() {
        executor.execute {
            try {
                catalog.warmup()
            } catch (_: Throwable) {
                // Warmup is best-effort; the first real request reports errors.
            }
        }
    }

    private fun <T> submit(operation: () -> T): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        executor.execute {
            if (future.isCancelled) return@execute
            try {
                val value = operation()
                if (!future.isCancelled) future.complete(value)
            } catch (error: Throwable) {
                if (!future.isCancelled) {
                    future.completeExceptionally(
                        error as? MusicBackendException ?: MusicBackendException(
                            errorType = MusicBackendErrorType.PROVIDER_ERROR,
                            message = "Music backend operation failed: ${error::class.java.simpleName}.",
                            cause = error,
                        ),
                    )
                }
            }
        }
        return future
    }

    private fun submitJson(operation: suspend () -> String): CompletableFuture<String> =
        submit {
            try {
                runBlocking { operation() }
            } catch (error: BackendHttpException) {
                throw MusicBackendException(
                    errorType = mapHttpError(error),
                    message = error.message ?: "Music backend request failed.",
                    cause = error,
                )
            } catch (error: CatalogUnavailableException) {
                throw MusicBackendException(
                    errorType = MusicBackendErrorType.TRACK_NOT_FOUND,
                    message = error.message ?: "Catalog item is unavailable.",
                    cause = error,
                )
            }
        }

    private fun mapHttpError(error: BackendHttpException): MusicBackendErrorType =
        when (error.kind) {
            BackendHttpException.Kind.RATE_LIMITED -> MusicBackendErrorType.RATE_LIMITED
            BackendHttpException.Kind.NETWORK, BackendHttpException.Kind.TIMEOUT ->
                MusicBackendErrorType.NETWORK_ERROR
            BackendHttpException.Kind.NOT_FOUND -> MusicBackendErrorType.TRACK_NOT_FOUND
            BackendHttpException.Kind.UNAUTHORIZED -> MusicBackendErrorType.AUTHENTICATION_ERROR
            BackendHttpException.Kind.RESPONSE_TOO_LARGE,
            BackendHttpException.Kind.MALFORMED,
            -> MusicBackendErrorType.PROVIDER_ERROR
            BackendHttpException.Kind.CANCELLED -> MusicBackendErrorType.BRIDGE_ERROR
            BackendHttpException.Kind.SERVER_ERROR -> MusicBackendErrorType.NETWORK_ERROR
        }

    private fun emptyFeedEnvelope(): String =
        JSONObject()
            .apply {
                put("ok", true)
                put("cacheStatus", "MISS")
                put("sections", org.json.JSONArray())
            }.toString()

    private fun errorEnvelope(
        errorType: String,
        message: String,
    ): String =
        JSONObject()
            .apply {
                put("ok", false)
                put("errorType", errorType)
                put("error", message)
            }.toString()

    companion object {
        /** Android Home feed is personalized locally; Monochrome discovery stays off for now */
        private const val USE_MONOCHROME_DISCOVERY = false
        private const val TAG = "MusicBackendClient"
        private const val EXECUTOR_THREAD_NAME = "ansimuz-music-backend"
        private const val BACKEND_POOL_SIZE = 3
        private const val MAX_FEED_SECTION_ITEMS = 15
        private const val RADIO_ITEM_LIMIT = 12
        private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{6,32}$")
        internal const val FEED_TIMEOUT_SECONDS = 90L

        private fun isActiveNetworkMetered(appContext: Context): Boolean =
            runCatching {
                val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.isActiveNetworkMetered == true
            }.getOrDefault(false)

        /** Timeout helper kept for callers that block on backend futures. */
        fun awaitJson(future: CompletableFuture<String>): String? =
            runCatching {
                future.get(FEED_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }.getOrNull()
    }
}
