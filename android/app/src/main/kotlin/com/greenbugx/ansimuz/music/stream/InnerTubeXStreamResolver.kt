package com.greenbugx.ansimuz.music.stream

import com.greenbugx.ansimuz.core.network.BackendHttp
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
class InnerTubeXStreamResolver(
    private val http: BackendHttp,
) : AudioStreamResolver {
    private val initLock = Mutex()
    private val flightLock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var innerTube: InnerTube? = null

    @Volatile
    private var extractor: InnerTubeExtractor? = null

    private val cache = ConcurrentHashMap<String, ResolvedAudioStream>()
    private val flights = HashMap<String, Deferred<ResolvedAudioStream>>()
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
     * Resolves [videoId] to a stream. [dataSaver] lowers the requested audio
     * quality on metered connections. Concurrent requests for the same active
     * video id share one extraction.
     */
    override suspend fun resolve(
        videoId: String,
        dataSaver: Boolean,
    ): ResolvedAudioStream =
        withContext(Dispatchers.IO) {
            val cleanId = videoId.trim()
            if (!VIDEO_ID.matches(cleanId)) {
                throw MusicBackendException(
                    MusicBackendErrorType.INVALID_URL,
                    "The requested item has no valid YouTube video id.",
                )
            }
            cache[cleanId]?.let { cached ->
                if (!isExpired(cached)) {
                    cacheHits.incrementAndGet()
                    return@withContext cached
                }
                cache.remove(cleanId)
            }
            val flight =
                flightLock.withLock {
                    val existing = flights[cleanId]
                    if (existing != null && !existing.isCompleted) {
                        singleFlightJoined.incrementAndGet()
                        existing
                    } else {
                        cacheMisses.incrementAndGet()
                        val created = scope.async { extractAndCache(cleanId, dataSaver) }
                        flights[cleanId] = created
                        created.invokeOnCompletion {
                            scope.launch {
                                flightLock.withLock {
                                    if (flights[cleanId] === created) flights.remove(cleanId)
                                }
                            }
                        }
                        created
                    }
                }
            flight.await()
        }

    private suspend fun extractAndCache(
        cleanId: String,
        dataSaver: Boolean,
    ): ResolvedAudioStream {
        val startedAt = System.currentTimeMillis()
        val stream =
            try {
                withTimeoutOrNull(EXTRACTION_TIMEOUT_MS) {
                    extractor().extract(
                        videoId = cleanId,
                        hints =
                            ContentHints(wantVideo = false).withStreamCapabilities(
                                allowHls = false,
                                allowSabr = false,
                                allowBoundedRange = true,
                                allowProgressive = false,
                                allowWebmVideo = false,
                            ),
                        audioQuality = if (dataSaver) AudioQuality.LOW else AudioQuality.HIGH,
                    )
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

        val resolved =
            stream.toResolved(
                videoId = cleanId,
                elapsedMs = System.currentTimeMillis() - startedAt,
            )
        resolveSuccesses.incrementAndGet()
        pruneExpiredAndBoundCache(keepKey = cleanId)
        cache[cleanId] = resolved
        return resolved
    }

    private fun pruneExpiredAndBoundCache(keepKey: String) {
        val iter = cache.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (isExpired(entry.value)) {
                iter.remove()
            }
        }
        if (cache.size >= MAX_MEMORY_CACHE_ENTRIES) {
            val victim = cache.entries.firstOrNull { it.key != keepKey }?.key
            if (victim != null) cache.remove(victim)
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

    override fun evict(videoId: String) {
        cache.remove(videoId)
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
        flights.clear()
        extractor = null
        scope.cancel()
        innerTube?.close()
        innerTube = null
    }

    private fun isExpired(stream: ResolvedAudioStream): Boolean {
        val expiresAt = stream.expiresAtEpochSeconds ?: return false
        return expiresAt - EXPIRY_SKEW_SECONDS <= System.currentTimeMillis() / 1000L
    }

    private fun ExtractedStream.toResolved(
        videoId: String,
        elapsedMs: Long,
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
        )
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
        const val LIBRARY_VERSION = "0.14.0+c49be6d7"
        private const val EXTRACTION_TIMEOUT_MS = 45_000L
        private const val EXPIRY_SKEW_SECONDS = 60L
        private const val MAX_MEMORY_CACHE_ENTRIES = 64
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
