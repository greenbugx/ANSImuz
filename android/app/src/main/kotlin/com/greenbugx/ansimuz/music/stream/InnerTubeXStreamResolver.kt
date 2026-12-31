package com.greenbugx.ansimuz.music.stream

import android.util.Log
import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.music.EffectiveAudioQuality
import com.greenbugx.ansimuz.music.MusicBackendErrorType
import com.greenbugx.ansimuz.music.MusicBackendException
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Instant

/**
 * Android stream backend: turns a verified YouTube `videoId` into one playable
 * audio URL plus the headers the player must send.
 *
 * Rules:
 * - Lazy: the extractor is built on the first playback request, never while
 *   drawing a Home card.
 * - Memory-only: resolved URLs are cached briefly in memory, never in Room or
 *   preferences.
 */
class InnerTubeXStreamResolver internal constructor(
    private val http: BackendHttp,
    private val extractorOverride: (suspend (videoId: String, audioQuality: AudioQuality) -> ExtractedStream)?,
    private val nowMs: () -> Long,
) : AudioStreamResolver {
    constructor(http: BackendHttp) : this(
        http = http,
        extractorOverride = null,
        nowMs = System::currentTimeMillis,
    )

    private data class StreamCacheKey(
        val videoId: String,
        val quality: EffectiveAudioQuality,
    )

    private data class CachedStreamEntry(
        val stream: ResolvedAudioStream,
        val generation: Long,
        val lastAccessGeneration: Long,
    )

    private val initLock = Mutex()
    private val flightLock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var innerTube: InnerTube? = null

    @Volatile
    private var extractor: InnerTubeExtractor? = null

    private val cache = ConcurrentHashMap<StreamCacheKey, CachedStreamEntry>()
    private val _cacheVersion = MutableStateFlow(0L)
    override val cacheVersion: StateFlow<Long> = _cacheVersion.asStateFlow()
    private val flights = HashMap<StreamCacheKey, Deferred<ResolvedAudioStream>>()
    private val flightGeneration = AtomicLong()
    private val minValidGenerationByVideo = ConcurrentHashMap<String, Long>()
    private val cacheHits = AtomicLong()
    private val cacheMisses = AtomicLong()
    private val singleFlightJoined = AtomicLong()
    private val resolveSuccesses = AtomicLong()
    private val resolveFailures = AtomicLong()

    private suspend fun extractor(): InnerTubeExtractor {
        extractor?.let { return it }
        return initLock.withLock {
            extractor ?: buildExtractor().also { extractor = it }
        }
    }

    private suspend fun buildExtractor(): InnerTubeExtractor {
        val client = innerTube ?: InnerTube(http.httpClient).also { innerTube = it }
        val configStore =
            RemotePlayerConfigStore(
                httpClient = http.httpClient,
                repository = PlayerConfigRepository.disabled(),
            )
        val cipher = YouTubeCipherService(http.httpClient, configStore)
        val configParser =
            YtConfigParserImpl(
                httpClient = http.httpClient,
                innerTube = client,
                remotePlayerConfigStore = configStore,
                cipherService = cipher,
            )
        return InnerTubeExtractor(
            configParser = configParser,
            cipherService = cipher,
            innerTube = client,
        )
    }

    /**
     * Resolves [videoId] to a stream for the explicit [quality]. Concurrent
     * requests for the same `(videoId, quality)` pair share one extraction unless
     * [forceRefresh] is true, while different qualities stay strictly isolated.
     */
    override suspend fun resolve(
        videoId: String,
        quality: EffectiveAudioQuality,
        forceRefresh: Boolean,
    ): ResolvedAudioStream =
        withContext(Dispatchers.IO) {
            val cleanId = videoId.trim()
            if (!VIDEO_ID.matches(cleanId)) {
                throw MusicBackendException(
                    MusicBackendErrorType.INVALID_URL,
                    "The requested item has no valid YouTube video id.",
                )
            }
            val key = StreamCacheKey(videoId = cleanId, quality = quality)
            if (forceRefresh) {
                cache.remove(key)
            } else {
                cache[key]?.let { cached ->
                    if (!isExpired(cached.stream)) {
                        cacheHits.incrementAndGet()
                        val accessGen = flightGeneration.incrementAndGet()
                        cache[key] = cached.copy(lastAccessGeneration = accessGen)
                        safeDebugLog(
                            "Stream cache hit: videoId=$cleanId, quality=$quality, " +
                                "codec=${cached.stream.audioCodec}, bitrateKbps=${cached.stream.audioBitrateKbps}, " +
                                "ext=${cached.stream.ext}",
                        )
                        return@withContext cached.stream
                    }
                    cache.remove(key)
                }
            }
            val flight =
                flightLock.withLock {
                    val existing = if (forceRefresh) null else flights[key]
                    if (existing != null && !existing.isCompleted) {
                        singleFlightJoined.incrementAndGet()
                        safeDebugLog("Joining in-flight extraction: videoId=$cleanId, quality=$quality")
                        existing
                    } else {
                        cacheMisses.incrementAndGet()
                        val generation = flightGeneration.incrementAndGet()
                        val created = scope.async { extractAndCache(key, generation) }
                        flights[key] = created
                        created.invokeOnCompletion {
                            scope.launch {
                                flightLock.withLock {
                                    if (flights[key] === created) flights.remove(key)
                                }
                            }
                        }
                        created
                    }
                }
            flight.await()
        }

    private suspend fun extractAndCache(
        key: StreamCacheKey,
        generation: Long,
    ): ResolvedAudioStream {
        val startedAt = nowMs()
        val innerTubeQuality = key.quality.toInnerTubeX()
        safeDebugLog(
            "Starting stream extraction: videoId=${key.videoId}, effectiveQuality=${key.quality}, " +
                "innerTubeQuality=$innerTubeQuality, gen=$generation",
        )
        val stream =
            try {
                withTimeoutOrNull(EXTRACTION_TIMEOUT_MS) {
                    val override = extractorOverride
                    if (override != null) {
                        override(key.videoId, innerTubeQuality)
                    } else {
                        extractor().extract(
                            videoId = key.videoId,
                            hints =
                                ContentHints(wantVideo = false).withStreamCapabilities(
                                    allowHls = false,
                                    allowSabr = false,
                                    allowBoundedRange = true,
                                    allowProgressive = false,
                                    allowWebmVideo = false,
                                ),
                            audioQuality = innerTubeQuality,
                        )
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: StreamResolveException) {
                resolveFailures.incrementAndGet()
                throw mapStreamError(error)
            } catch (error: Exception) {
                resolveFailures.incrementAndGet()
                throw MusicBackendException(
                    MusicBackendErrorType.NETWORK_ERROR,
                    "Stream extraction failed: ${error::class.java.simpleName}.",
                    cause = error,
                )
            } ?: run {
                resolveFailures.incrementAndGet()
                throw MusicBackendException(
                    MusicBackendErrorType.STREAM_UNAVAILABLE,
                    "This track is unavailable or took too long to resolve.",
                )
            }

        val elapsedMs = (nowMs() - startedAt).coerceAtLeast(0L)
        val resolved =
            stream.toResolved(
                videoId = key.videoId,
                elapsedMs = elapsedMs,
                requestedQuality = key.quality,
            )
        resolveSuccesses.incrementAndGet()
        safeDebugLog(
            "Stream extracted: videoId=${key.videoId}, requestedQuality=${key.quality}, " +
                "codec=${resolved.audioCodec}, bitrateKbps=${resolved.audioBitrateKbps}, " +
                "ext=${resolved.ext}, elapsedMs=$elapsedMs",
        )
        val evictedAt = minValidGenerationByVideo[key.videoId] ?: 0L
        if (generation > evictedAt) {
            pruneExpiredAndBoundCache(keepKey = key)
            cache.compute(key) { _, existing ->
                if (existing != null && existing.generation > generation && !isExpired(existing.stream)) {
                    existing
                } else {
                    CachedStreamEntry(
                        stream = resolved,
                        generation = generation,
                        lastAccessGeneration = generation,
                    )
                }
            }
            _cacheVersion.value++
        }
        return resolved
    }

    private fun pruneExpiredAndBoundCache(keepKey: StreamCacheKey) {
        val iter = cache.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (isExpired(entry.value.stream)) {
                iter.remove()
            }
        }
        while (cache.size >= MAX_MEMORY_CACHE_ENTRIES) {
            val victim =
                cache.entries
                    .filter { it.key != keepKey }
                    .minByOrNull { it.value.lastAccessGeneration }
                    ?.key
                    ?: break
            cache.remove(victim)
        }
    }

    suspend fun prewarm() {
        try {
            extractor().prewarm()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Prewarm is optional
            // the next real request reports errors.
        }
    }

    override fun isCached(videoId: String): Boolean {
        val cleanId = videoId.trim()
        if (cleanId.isEmpty()) return false
        var hit = false
        for (quality in EffectiveAudioQuality.entries) {
            val key = StreamCacheKey(videoId = cleanId, quality = quality)
            val entry = cache[key] ?: continue
            if (isExpired(entry.stream)) {
                cache.remove(key, entry)
            } else {
                hit = true
            }
        }
        return hit
    }

    override fun cachedUrls(videoId: String): List<String> {
        val cleanId = videoId.trim()
        if (cleanId.isEmpty()) return emptyList()
        return EffectiveAudioQuality.entries
            .mapNotNull { quality ->
                cache[StreamCacheKey(videoId = cleanId, quality = quality)]
                    ?.stream
                    ?.url
                    ?.takeIf { it.isNotBlank() }
            }.distinct()
    }

    override fun evict(videoId: String) {
        val cleanId = videoId.trim()
        minValidGenerationByVideo[cleanId] = flightGeneration.incrementAndGet()
        var removed = false
        for (quality in EffectiveAudioQuality.entries) {
            if (cache.remove(StreamCacheKey(videoId = cleanId, quality = quality)) != null) {
                removed = true
            }
        }
        if (removed) {
            _cacheVersion.value++
        }
    }

    /** Number of memory-only resolved streams kept for the active lifecycle. */
    override fun cachedStreamCount(): Int = cache.size

    /** Aggregate memory-cache diagnostics; never includes stream URLs. */
    override fun streamCacheHits(): Long = cacheHits.get()

    override fun streamCacheMisses(): Long = cacheMisses.get()

    override fun streamSingleFlightJoined(): Long = singleFlightJoined.get()

    override fun streamResolveSuccesses(): Long = resolveSuccesses.get()

    override fun streamResolveFailures(): Long = resolveFailures.get()

    fun close() {
        cache.clear()
        _cacheVersion.value++
        flights.clear()
        minValidGenerationByVideo.clear()
        extractor = null
        scope.cancel()
        innerTube?.close()
        innerTube = null
    }

    private fun isExpired(stream: ResolvedAudioStream): Boolean {
        val expiresAt = stream.expiresAtEpochSeconds ?: return false
        return expiresAt - EXPIRY_SKEW_SECONDS <= nowMs() / 1000L
    }

    private fun EffectiveAudioQuality.toInnerTubeX(): AudioQuality =
        when (this) {
            EffectiveAudioQuality.HIGH -> AudioQuality.HIGH
            EffectiveAudioQuality.LOW -> AudioQuality.LOW
        }

    private fun ExtractedStream.toResolved(
        videoId: String,
        elapsedMs: Long,
        requestedQuality: EffectiveAudioQuality,
    ): ResolvedAudioStream {
        val effectiveRangeChunkBytes =
            when {
                rangeChunkSizeBytes > 0L -> rangeChunkSizeBytes
                requireBoundedRange -> 512L * 1024L
                useRangeChunks -> 1024L * 1024L
                else -> null
            }
        return ResolvedAudioStream(
            url = audioUrl,
            headers = headers,
            expiresAtEpochSeconds = expiresAt?.epochSeconds(),
            ext = mimeType?.let { mimeToExtension(it) },
            audioCodec = codecs,
            audioBitrateKbps = bitrate?.let { it / 1000.0 },
            durationSeconds = null,
            videoId = videoId,
            title = null,
            ytdlpVersion = "InnerTubeX $LIBRARY_VERSION (client=$clientName)",
            jsRuntime = "quackjs (hosted)",
            elapsedMs = elapsedMs,
            contentLengthBytes = contentLengthBytes?.takeIf { it > 0L },
            rangeChunkSizeBytes = effectiveRangeChunkBytes,
            requestedQuality = requestedQuality,
        )
    }

    private fun safeDebugLog(message: String) {
        try {
            Log.d(TAG, message)
        } catch (_: Throwable) {
            // Ignored on plain JVM unit tests where android.util.Log is stubbed.
        }
    }

    private fun Instant.epochSeconds(): Long = toEpochMilliseconds() / 1000L

    private fun mimeToExtension(mime: String): String =
        when {
            "webm" in mime -> "webm"
            "mp4" in mime || "m4a" in mime -> "m4a"
            else -> mime.substringAfterLast('/', "audio")
        }

    private fun mapStreamError(error: StreamResolveException): MusicBackendException {
        val type =
            when (error.reason) {
                StreamResolveException.Reason.NETWORK -> MusicBackendErrorType.NETWORK_ERROR
                StreamResolveException.Reason.UNAVAILABLE,
                StreamResolveException.Reason.NO_MUSIC_VIDEO,
                StreamResolveException.Reason.AGE_RESTRICTED,
                StreamResolveException.Reason.EXPLICIT_UNSUPPORTED,
                StreamResolveException.Reason.NO_PLAYABLE_STREAM,
                -> MusicBackendErrorType.STREAM_UNAVAILABLE
                StreamResolveException.Reason.UNKNOWN -> MusicBackendErrorType.PROVIDER_ERROR
            }
        return MusicBackendException(
            errorType = type,
            message = "Stream extraction failed (${error.reason.name.lowercase()}).",
            cause = error,
        )
    }

    companion object {
        private const val TAG = "InnerTubeXStreamResolver"
        const val LIBRARY_VERSION = "0.14.0+c49be6d7"
        private const val EXTRACTION_TIMEOUT_MS = 45_000L
        private const val EXPIRY_SKEW_SECONDS = 60L
        internal const val MAX_MEMORY_CACHE_ENTRIES = 64
        private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{6,32}$")

        /** Extracts a video id from a YouTube/YouTube Music watch URL. */
        fun videoIdFromUrl(sourceUrl: String): String? {
            val trimmed = sourceUrl.trim()
            if (trimmed.isEmpty()) return null
            if (VIDEO_ID.matches(trimmed)) return trimmed
            // Only HTTPS media URLs are resolved
            // other schemes and hosts fail with a structured INVALID_URL error.
            if (!trimmed.startsWith("https://", ignoreCase = true)) return null
            Regex("[?&]v=([A-Za-z0-9_-]{6,32})").find(trimmed)?.let { return it.groupValues[1] }
            Regex("youtu\\.be/([A-Za-z0-9_-]{6,32})").find(trimmed)?.let { return it.groupValues[1] }
            Regex("/watch/([A-Za-z0-9_-]{6,32})").find(trimmed)?.let { return it.groupValues[1] }
            return null
        }
    }
}
