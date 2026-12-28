package com.greenbugx.ansimuz.music.recommendation

import android.content.Context
import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.core.network.BackendHttpException
import com.greenbugx.ansimuz.core.network.BackendHttpMetrics
import com.greenbugx.ansimuz.history.AlbumCacheEntity
import com.greenbugx.ansimuz.history.HomeFeedStore
import com.greenbugx.ansimuz.music.catalog.CatalogUnavailableException
import com.greenbugx.ansimuz.music.catalog.YouTubeMusicCatalogDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory negative signal store for deterministic unit tests.
 */
class InMemoryNegativeSignalStore(
    private val fastSkipThreshold: Int = DEFAULT_FAST_SKIP_THRESHOLD,
) : NegativeRecommendationSignalStore {
    private val lock = Any()
    private val fastSkips = HashMap<String, Int>()
    private val dislikedIds = HashSet<String>()
    private val dislikedSigs = HashSet<String>()

    override fun recordFastSkip(
        videoId: String?,
        title: String?,
        artist: String?,
    ) {
        val cleanId = videoId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            fastSkips[cleanId] = (fastSkips[cleanId] ?: 0) + 1
        }
    }

    override fun recordDislikedOrRemoved(
        videoId: String?,
        title: String?,
        artist: String?,
    ) {
        synchronized(lock) {
            videoId?.trim()?.takeIf { it.isNotEmpty() }?.let { dislikedIds.add(it) }
            RecommendationRanker.signatureKey(title, artist)?.let { dislikedSigs.add(it) }
        }
    }

    override fun clearNegativeSignal(
        videoId: String?,
        title: String?,
        artist: String?,
    ) {
        synchronized(lock) {
            videoId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                fastSkips.remove(it)
                dislikedIds.remove(it)
            }
            RecommendationRanker.signatureKey(title, artist)?.let { dislikedSigs.remove(it) }
        }
    }

    override fun dislikedVideoIds(): Set<String> = synchronized(lock) { dislikedIds.toSet() }

    override fun dislikedSignatures(): Set<String> = synchronized(lock) { dislikedSigs.toSet() }

    override fun fastSkippedVideoIds(): Set<String> =
        synchronized(lock) {
            fastSkips.entries.mapNotNullTo(HashSet()) { (id, count) ->
                if (count >= fastSkipThreshold) id else null
            }
        }

    companion object {
        const val DEFAULT_FAST_SKIP_THRESHOLD = 2
    }
}

/**
 * SharedPreferences-backed negative feedback store bounded to recent entries so
 * dislikes and repeated fast skips survive app restarts without touching Room schema.
 */
class SharedPrefsNegativeSignalStore(
    context: Context,
    private val prefsName: String = PREFS_NAME,
    private val fastSkipThreshold: Int = InMemoryNegativeSignalStore.DEFAULT_FAST_SKIP_THRESHOLD,
) : NegativeRecommendationSignalStore {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private val lock = Any()

    override fun recordFastSkip(
        videoId: String?,
        title: String?,
        artist: String?,
    ) {
        val cleanId = videoId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            val map = readFastSkipsLocked().toMutableMap()
            map[cleanId] = (map[cleanId] ?: 0) + 1
            writeFastSkipsLocked(map)
        }
    }

    override fun recordDislikedOrRemoved(
        videoId: String?,
        title: String?,
        artist: String?,
    ) {
        synchronized(lock) {
            videoId?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
                val set = readSetLocked(KEY_DISLIKED_IDS).toMutableSet()
                set.add(id)
                writeSetLocked(KEY_DISLIKED_IDS, set)
            }
            RecommendationRanker.signatureKey(title, artist)?.let { sig ->
                val set = readSetLocked(KEY_DISLIKED_SIGS).toMutableSet()
                set.add(sig)
                writeSetLocked(KEY_DISLIKED_SIGS, set)
            }
        }
    }

    override fun clearNegativeSignal(
        videoId: String?,
        title: String?,
        artist: String?,
    ) {
        synchronized(lock) {
            videoId?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
                val skips = readFastSkipsLocked().toMutableMap()
                if (skips.remove(id) != null) writeFastSkipsLocked(skips)
                val ids = readSetLocked(KEY_DISLIKED_IDS).toMutableSet()
                if (ids.remove(id)) writeSetLocked(KEY_DISLIKED_IDS, ids)
            }
            RecommendationRanker.signatureKey(title, artist)?.let { sig ->
                val sigs = readSetLocked(KEY_DISLIKED_SIGS).toMutableSet()
                if (sigs.remove(sig)) writeSetLocked(KEY_DISLIKED_SIGS, sigs)
            }
        }
    }

    override fun dislikedVideoIds(): Set<String> = synchronized(lock) { readSetLocked(KEY_DISLIKED_IDS) }

    override fun dislikedSignatures(): Set<String> = synchronized(lock) { readSetLocked(KEY_DISLIKED_SIGS) }

    override fun fastSkippedVideoIds(): Set<String> =
        synchronized(lock) {
            readFastSkipsLocked().entries.mapNotNullTo(HashSet()) { (id, count) ->
                if (count >= fastSkipThreshold) id else null
            }
        }

    private fun readSetLocked(key: String): Set<String> {
        val raw = prefs.getString(key, null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            LinkedHashSet<String>(arr.length()).apply {
                for (i in 0 until arr.length()) {
                    arr
                        .optString(i)
                        .trim()
                        .takeIf { it.isNotEmpty() }
                        ?.let(::add)
                }
            }
        }.getOrElse { emptySet() }
    }

    private fun writeSetLocked(
        key: String,
        values: Set<String>,
    ) {
        val trimmed = values.toList().takeLast(MAX_STORED_ENTRIES)
        prefs.edit().putString(key, JSONArray(trimmed).toString()).apply()
    }

    private fun readFastSkipsLocked(): Map<String, Int> {
        val raw = prefs.getString(KEY_FAST_SKIPS, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            LinkedHashMap<String, Int>().apply {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optInt(k, 0)
                    if (k.isNotBlank() && v > 0) put(k, v)
                }
            }
        }.getOrElse { emptyMap() }
    }

    private fun writeFastSkipsLocked(values: Map<String, Int>) {
        val entries = values.entries.toList().takeLast(MAX_STORED_ENTRIES)
        val obj = JSONObject()
        for ((k, v) in entries) {
            obj.put(k, v)
        }
        prefs.edit().putString(KEY_FAST_SKIPS, obj.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "ansimuz_rec_signals"
        private const val KEY_FAST_SKIPS = "fast_skips"
        private const val KEY_DISLIKED_IDS = "disliked_ids"
        private const val KEY_DISLIKED_SIGS = "disliked_sigs"
        private const val MAX_STORED_ENTRIES = 200
    }
}

/**
 * Coordinates cached, single-flight, rate-limited batch recommendations for
 * playback queue autoplay using the existing Room `album_cache` table,
 * listening history/liked songs signals, and YT Music batch radio endpoints.
 */
class QueueRecommendationRepository(
    private val store: HomeFeedStore,
    private val catalog: YouTubeMusicCatalogDataSource,
    private val http: BackendHttp,
    private val metrics: BackendHttpMetrics = http.metrics,
    private val negativeSignalStore: NegativeRecommendationSignalStore = InMemoryNegativeSignalStore(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
) : QueueRecommendationProvider {
    private data class MemoryPoolEntry(
        val candidates: List<RecommendedTrackCandidate>,
        val fetchedAtEpochMs: Long,
        val expiresAtEpochMs: Long,
    )

    private data class CooldownState(
        val untilEpochMs: Long,
        val consecutiveFailures: Int,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val memoryCache =
        object : LinkedHashMap<String, MemoryPoolEntry>(
            MAX_MEMORY_CACHE_ENTRIES,
            0.75f,
            true,
        ) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MemoryPoolEntry>?): Boolean =
                size > MAX_MEMORY_CACHE_ENTRIES
        }
    private val seedCooldowns = ConcurrentHashMap<String, CooldownState>()

    override fun recommendTracksForQueue(
        request: QueueRecommendationRequest,
    ): CompletableFuture<QueueRecommendationBatchResult> {
        val future = CompletableFuture<QueueRecommendationBatchResult>()
        if (!request.contextType.supportsRecommendationAutoplay) {
            future.complete(
                QueueRecommendationBatchResult(
                    usedSeedVideoId = request.seedVideoId,
                    errorMessage = "Playback context does not allow recommendations.",
                ),
            )
            return future
        }
        val primarySeed = request.seedVideoId.trim()
        if (primarySeed.isEmpty()) {
            future.complete(
                QueueRecommendationBatchResult(
                    errorMessage = "A playable seed track id is required.",
                ),
            )
            return future
        }

        val job =
            scope.launch {
                val result = executeRecommendationRequest(request)
                if (!future.isCancelled) {
                    future.complete(result)
                }
            }
        job.invokeOnCompletion { error ->
            if (error == null || future.isCancelled) return@invokeOnCompletion
            if (error is CancellationException) {
                future.cancel(false)
            } else {
                future.complete(
                    QueueRecommendationBatchResult(
                        usedSeedVideoId = primarySeed,
                        errorMessage = error.message ?: "Recommendation fetch failed.",
                    ),
                )
            }
        }
        future.whenComplete { _, err ->
            if (err is CancellationException || future.isCancelled) {
                job.cancel()
            }
        }
        return future
    }

    override fun recordNegativeSignal(
        videoId: String?,
        title: String?,
        artist: String?,
        reason: NegativeSignalReason,
    ) {
        when (reason) {
            NegativeSignalReason.FAST_SKIP ->
                negativeSignalStore.recordFastSkip(videoId, title, artist)
            NegativeSignalReason.DISLIKED_OR_REMOVED ->
                negativeSignalStore.recordDislikedOrRemoved(videoId, title, artist)
        }
    }

    override fun clearNegativeSignal(
        videoId: String?,
        title: String?,
        artist: String?,
    ) {
        negativeSignalStore.clearNegativeSignal(videoId, title, artist)
    }

    fun close() {
        scope.cancel()
    }

    private suspend fun executeRecommendationRequest(
        request: QueueRecommendationRequest,
    ): QueueRecommendationBatchResult =
        withContext(Dispatchers.IO) {
            val now = clock()
            val signals = loadUserSignals(now)
            val orderedSeeds = buildSeedOrder(request)

            // Pass 1: inspect fresh Room/memory cache across available seeds before touching network.
            var bestStaleFallback: Pair<String, List<RecommendedTrackCandidate>>? = null
            for (seedId in orderedSeeds) {
                val cacheKey = cacheKeyFor(request, seedId)
                val cached = readCachedPool(cacheKey)
                if (cached != null) {
                    val filtered =
                        RecommendationRanker.selectBatch(
                            candidates = cached.candidates,
                            request = request,
                            signals = signals,
                        )
                    val isFresh = now < cached.expiresAtEpochMs
                    if (isFresh && filtered.size >= QueueRecommendationRequest.MIN_BATCH_SIZE) {
                        metrics.cacheHits.incrementAndGet()
                        return@withContext QueueRecommendationBatchResult(
                            tracks = filtered.map { it.toQueueEntry() },
                            usedSeedVideoId = seedId,
                            fromCache = true,
                            providerCalled = false,
                        )
                    }
                    if (isFresh && filtered.isNotEmpty() && now - cached.fetchedAtEpochMs < MIN_REFILL_AGE_MS) {
                        metrics.cacheHits.incrementAndGet()
                        return@withContext QueueRecommendationBatchResult(
                            tracks = filtered.map { it.toQueueEntry() },
                            usedSeedVideoId = seedId,
                            fromCache = true,
                            providerCalled = false,
                        )
                    }
                    if (filtered.isNotEmpty() && bestStaleFallback == null) {
                        bestStaleFallback = seedId to filtered
                    }
                }
            }

            // Pass 2: select a fetch seed not yet exhausted/cooling down and make at most one
            // single-flight batch provider call.
            val fetchSeed =
                orderedSeeds.firstOrNull { it !in request.usedSeedVideoIds }
                    ?: orderedSeeds.first()
            val fetchCacheKey = cacheKeyFor(request, fetchSeed)

            val seedCooldown = seedCooldowns[fetchCacheKey]
            if (http.isCoolingDown("ytmusic", now) || (seedCooldown != null && seedCooldown.untilEpochMs > now)) {
                val remainingMs =
                    ((seedCooldown?.untilEpochMs ?: (now + RATE_LIMIT_COOLDOWN_MS)) - now)
                        .coerceAtLeast(1_000L)
                bestStaleFallback?.let { (staleSeed, staleFiltered) ->
                    metrics.staleCacheHits.incrementAndGet()
                    return@withContext QueueRecommendationBatchResult(
                        tracks = staleFiltered.map { it.toQueueEntry() },
                        usedSeedVideoId = staleSeed,
                        fromCache = true,
                        providerCalled = false,
                        cooldownActive = true,
                        retryAfterMs = remainingMs,
                    )
                }
                return@withContext QueueRecommendationBatchResult(
                    tracks = emptyList(),
                    usedSeedVideoId = fetchSeed,
                    fromCache = false,
                    providerCalled = false,
                    cooldownActive = true,
                    retryAfterMs = remainingMs,
                    errorMessage = "Recommendation provider cooldown active.",
                )
            }

            metrics.cacheMisses.incrementAndGet()

            return@withContext try {
                val fetchedPool =
                    http.singleFlight("ytm:queue-rec:$fetchCacheKey") {
                        val radioRaw = catalog.radioItemsJson(fetchSeed, CANDIDATE_POOL_LIMIT)
                        var parsed = parseRadioArray(radioRaw)
                        if (parsed.size < QueueRecommendationRequest.MIN_BATCH_SIZE &&
                            !request.seedArtist.isNullOrBlank() &&
                            fetchSeed == request.seedVideoId.trim()
                        ) {
                            val searchFallback =
                                runCatching {
                                    catalog.searchJson(request.seedArtist.trim(), CANDIDATE_POOL_LIMIT)
                                }.getOrNull()
                            if (!searchFallback.isNullOrBlank()) {
                                val searchCandidates = parseSearchEnvelope(searchFallback)
                                val seen = parsed.mapTo(HashSet()) { it.videoId }
                                val combined = parsed.toMutableList()
                                for (c in searchCandidates) {
                                    if (seen.add(c.videoId)) combined.add(c)
                                }
                                parsed = combined
                            }
                        }
                        if (parsed.isNotEmpty()) {
                            writeCachedPool(fetchCacheKey, parsed, clock())
                        }
                        parsed
                    }

                seedCooldowns.remove(fetchCacheKey)
                val ranked =
                    RecommendationRanker.selectBatch(
                        candidates = fetchedPool,
                        request = request,
                        signals = signals,
                    )
                QueueRecommendationBatchResult(
                    tracks = ranked.map { it.toQueueEntry() },
                    usedSeedVideoId = fetchSeed,
                    fromCache = false,
                    providerCalled = true,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (httpErr: BackendHttpException) {
                val isRateLimited = httpErr.kind == BackendHttpException.Kind.RATE_LIMITED
                val prevFailures = seedCooldowns[fetchCacheKey]?.consecutiveFailures ?: 0
                val nextFailures = prevFailures + 1
                val cooldownDuration =
                    if (isRateLimited) {
                        RATE_LIMIT_COOLDOWN_MS
                    } else {
                        minOf(
                            MAX_FAILURE_COOLDOWN_MS,
                            BASE_FAILURE_COOLDOWN_MS * (1L shl (nextFailures - 1).coerceIn(0, 3)),
                        )
                    }
                seedCooldowns[fetchCacheKey] =
                    CooldownState(
                        untilEpochMs = clock() + cooldownDuration,
                        consecutiveFailures = nextFailures,
                    )
                bestStaleFallback?.let { (staleSeed, staleFiltered) ->
                    metrics.staleCacheHits.incrementAndGet()
                    return@withContext QueueRecommendationBatchResult(
                        tracks = staleFiltered.map { it.toQueueEntry() },
                        usedSeedVideoId = staleSeed,
                        fromCache = true,
                        providerCalled = true,
                        cooldownActive = true,
                        retryAfterMs = cooldownDuration,
                        errorMessage = httpErr.message,
                    )
                }
                QueueRecommendationBatchResult(
                    tracks = emptyList(),
                    usedSeedVideoId = fetchSeed,
                    fromCache = false,
                    providerCalled = true,
                    cooldownActive = true,
                    retryAfterMs = cooldownDuration,
                    errorMessage = httpErr.message ?: "Recommendation provider request failed.",
                )
            } catch (error: CatalogUnavailableException) {
                val prevFailures = seedCooldowns[fetchCacheKey]?.consecutiveFailures ?: 0
                val nextFailures = prevFailures + 1
                val cooldownDuration =
                    minOf(
                        MAX_FAILURE_COOLDOWN_MS,
                        BASE_FAILURE_COOLDOWN_MS * (1L shl (nextFailures - 1).coerceIn(0, 3)),
                    )
                seedCooldowns[fetchCacheKey] =
                    CooldownState(
                        untilEpochMs = clock() + cooldownDuration,
                        consecutiveFailures = nextFailures,
                    )
                bestStaleFallback?.let { (staleSeed, staleFiltered) ->
                    metrics.staleCacheHits.incrementAndGet()
                    return@withContext QueueRecommendationBatchResult(
                        tracks = staleFiltered.map { it.toQueueEntry() },
                        usedSeedVideoId = staleSeed,
                        fromCache = true,
                        providerCalled = true,
                        cooldownActive = true,
                        retryAfterMs = cooldownDuration,
                        errorMessage = error.message,
                    )
                }
                QueueRecommendationBatchResult(
                    tracks = emptyList(),
                    usedSeedVideoId = fetchSeed,
                    fromCache = false,
                    providerCalled = true,
                    cooldownActive = true,
                    retryAfterMs = cooldownDuration,
                    errorMessage = error.message ?: "Catalog recommendations unavailable.",
                )
            }
        }

    private fun buildSeedOrder(request: QueueRecommendationRequest): List<String> {
        val result = ArrayList<String>(1 + request.alternateSeedVideoIds.size)
        val primary = request.seedVideoId.trim()
        if (primary.isNotEmpty()) result.add(primary)
        for (alt in request.alternateSeedVideoIds) {
            val clean = alt.trim()
            if (clean.isNotEmpty() && clean !in result) {
                result.add(clean)
            }
        }
        return result
    }

    private suspend fun loadUserSignals(now: Long): QueueRecommendationUserSignals {
        val recent = runCatching { store.recentlyPlayed(RECENT_HISTORY_LIMIT) }.getOrElse { emptyList() }
        val topArtists =
            runCatching {
                store.topArtists(sinceEpochMs = (now - THIRTY_DAYS_MS).coerceAtLeast(0L), limit = TOP_ARTISTS_LIMIT)
            }.getOrElse { emptyList() }
        val liked = runCatching { store.likedSongsSnapshot(LIKED_SNAPSHOT_LIMIT) }.getOrElse { emptyList() }

        val recentIds = HashSet<String>(recent.size)
        val recentSigs = HashSet<String>(recent.size)
        for (row in recent) {
            row.videoId
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let { recentIds.add(it) }
            RecommendationRanker.signatureKey(row.title, row.artist)?.let { recentSigs.add(it) }
        }

        val topArtistMap = HashMap<String, Int>(topArtists.size)
        for (row in topArtists) {
            for (normArtist in RecommendationRanker.normalizeArtistList(row.artist)) {
                topArtistMap[normArtist] = maxOf(topArtistMap[normArtist] ?: 0, row.playCount)
            }
        }

        val likedIds = HashSet<String>(liked.size)
        val likedArtists = HashSet<String>(liked.size)
        for (entity in liked) {
            entity.videoId
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { likedIds.add(it) }
            likedArtists.addAll(RecommendationRanker.normalizeArtistList(entity.artist))
        }

        return QueueRecommendationUserSignals(
            recentVideoIds = recentIds,
            recentSignatures = recentSigs,
            topArtistWeights = topArtistMap,
            likedVideoIds = likedIds,
            likedArtists = likedArtists,
            dislikedVideoIds = negativeSignalStore.dislikedVideoIds(),
            dislikedSignatures = negativeSignalStore.dislikedSignatures(),
            fastSkippedVideoIds = negativeSignalStore.fastSkippedVideoIds(),
        )
    }

    private suspend fun readCachedPool(cacheKey: String): MemoryPoolEntry? {
        synchronized(memoryCache) {
            memoryCache[cacheKey]?.let { return it }
        }
        val entity = runCatching { store.albumCache(cacheKey) }.getOrNull() ?: return null
        val decoded = decodePoolJson(entity.payloadJson) ?: return null
        val entry =
            MemoryPoolEntry(
                candidates = decoded,
                fetchedAtEpochMs = entity.fetchedAtEpochMs,
                expiresAtEpochMs = entity.expiresAtEpochMs,
            )
        synchronized(memoryCache) {
            memoryCache[cacheKey] = entry
        }
        return entry
    }

    private suspend fun writeCachedPool(
        cacheKey: String,
        candidates: List<RecommendedTrackCandidate>,
        now: Long,
    ) {
        val expiresAt = now + cacheTtlMs
        val entry =
            MemoryPoolEntry(
                candidates = candidates,
                fetchedAtEpochMs = now,
                expiresAtEpochMs = expiresAt,
            )
        synchronized(memoryCache) {
            memoryCache[cacheKey] = entry
        }
        val encoded = encodePoolJson(candidates)
        try {
            store.upsertAlbumCache(
                AlbumCacheEntity(
                    albumId = cacheKey,
                    payloadJson = encoded,
                    fetchedAtEpochMs = now,
                    expiresAtEpochMs = expiresAt,
                ),
            )
        } catch (_: Throwable) {
            // Room cache persistence is best-effort
            // memory cache still holds the pool.
        }
    }

    private fun parseRadioArray(rawJson: String): List<RecommendedTrackCandidate> {
        val arr = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
        val list = ArrayList<RecommendedTrackCandidate>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val kind = obj.optString("kind").trim()
            if (kind.isNotEmpty() && !kind.equals("song", ignoreCase = true)) continue
            val videoId =
                obj
                    .optString("id")
                    .ifBlank { obj.optString("providerId") }
                    .trim()
            val title = obj.optString("title").trim()
            if (videoId.isEmpty() || title.isEmpty()) continue
            val artist = extractArtistString(obj)
            val sourceUrl =
                obj
                    .optString("sourceUrl")
                    .trim()
                    .ifBlank { "https://www.youtube.com/watch?v=$videoId" }
            val durationMs = obj.optLong("durationMs", -1L).takeIf { it > 0L }
            val artworkUrl = obj.optString("artworkUrl").trim().takeIf { it.isNotEmpty() }
            val album = obj.optString("album").trim().takeIf { it.isNotEmpty() }
            list.add(
                RecommendedTrackCandidate(
                    videoId = videoId,
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    artworkUrl = artworkUrl,
                    sourceUrl = sourceUrl,
                    baseRankIndex = i,
                    sourceKind = "ytmusic_radio",
                ),
            )
        }
        return list
    }

    private fun parseSearchEnvelope(rawJson: String): List<RecommendedTrackCandidate> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        if (!root.optBoolean("ok", true)) return emptyList()
        val results = root.optJSONArray("results") ?: return emptyList()
        val list = ArrayList<RecommendedTrackCandidate>(results.length())
        for (i in 0 until results.length()) {
            val obj = results.optJSONObject(i) ?: continue
            val playability = obj.optString("playability").trim()
            if (playability.isNotEmpty() && playability != "PLAYABLE") continue
            val videoId = obj.optString("providerId").trim()
            val title = obj.optString("title").trim()
            if (videoId.isEmpty() || title.isEmpty()) continue
            val artist = extractArtistString(obj)
            val sourceUrl =
                obj
                    .optString("sourceUrl")
                    .trim()
                    .ifBlank { "https://www.youtube.com/watch?v=$videoId" }
            val durationMs = obj.optLong("durationMs", -1L).takeIf { it > 0L }
            val artworkUrl = obj.optString("artworkUrl").trim().takeIf { it.isNotEmpty() }
            val album = obj.optString("album").trim().takeIf { it.isNotEmpty() }
            list.add(
                RecommendedTrackCandidate(
                    videoId = videoId,
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    artworkUrl = artworkUrl,
                    sourceUrl = sourceUrl,
                    baseRankIndex = i,
                    sourceKind = "artist_search",
                ),
            )
        }
        return list
    }

    private fun extractArtistString(obj: JSONObject): String {
        val arr = obj.optJSONArray("artists")
        if (arr != null && arr.length() > 0) {
            val names = ArrayList<String>(arr.length())
            for (j in 0 until arr.length()) {
                val item = arr.opt(j)
                val name =
                    when (item) {
                        is JSONObject -> item.optString("name").trim()
                        is String -> item.trim()
                        else -> ""
                    }
                if (name.isNotEmpty()) names.add(name)
            }
            if (names.isNotEmpty()) return names.joinToString(", ")
        }
        return obj.optString("subtitle").trim()
    }

    private fun encodePoolJson(candidates: List<RecommendedTrackCandidate>): String {
        val arr = JSONArray()
        for (item in candidates) {
            val obj =
                JSONObject()
                    .put("videoId", item.videoId)
                    .put("title", item.title)
                    .put("artist", item.artist)
                    .put("sourceUrl", item.sourceUrl)
                    .put("baseRankIndex", item.baseRankIndex)
                    .put("sourceKind", item.sourceKind)
            item.album?.let { obj.put("album", it) }
            item.durationMs?.let { obj.put("durationMs", it) }
            item.artworkUrl?.let { obj.put("artworkUrl", it) }
            arr.put(obj)
        }
        return JSONObject()
            .put("algoVersion", ALGO_VERSION)
            .put("candidates", arr)
            .toString()
    }

    private fun decodePoolJson(raw: String): List<RecommendedTrackCandidate>? =
        runCatching {
            val root = JSONObject(raw)
            if (root.optString("algoVersion") != ALGO_VERSION) return null
            val arr = root.optJSONArray("candidates") ?: return null
            val list = ArrayList<RecommendedTrackCandidate>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val videoId = obj.optString("videoId").trim()
                val title = obj.optString("title").trim()
                val sourceUrl = obj.optString("sourceUrl").trim()
                if (videoId.isEmpty() || title.isEmpty() || sourceUrl.isEmpty()) continue
                list.add(
                    RecommendedTrackCandidate(
                        videoId = videoId,
                        title = title,
                        artist = obj.optString("artist").trim(),
                        album = obj.optString("album").trim().takeIf { it.isNotEmpty() },
                        durationMs = obj.optLong("durationMs", -1L).takeIf { it > 0L },
                        artworkUrl = obj.optString("artworkUrl").trim().takeIf { it.isNotEmpty() },
                        sourceUrl = sourceUrl,
                        baseRankIndex = obj.optInt("baseRankIndex", i),
                        sourceKind = obj.optString("sourceKind", "ytmusic_radio"),
                    ),
                )
            }
            list
        }.getOrNull()

    private fun cacheKeyFor(
        request: QueueRecommendationRequest,
        seedId: String,
    ): String =
        "rec:$ALGO_VERSION:${sanitizeKey(request.userScope)}:" +
            "${sanitizeKey(request.provider)}:${sanitizeKey(request.region)}:${sanitizeKey(seedId)}"

    private fun sanitizeKey(value: String): String =
        value.trim().ifEmpty { "default" }.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    companion object {
        const val ALGO_VERSION = "v1"
        const val DEFAULT_CACHE_TTL_MS = 6L * 60L * 60L * 1000L // 6 hours
        private const val MIN_REFILL_AGE_MS = 5L * 60L * 1000L // 5 min
        private const val CANDIDATE_POOL_LIMIT = 25
        private const val MAX_MEMORY_CACHE_ENTRIES = 32
        private const val RECENT_HISTORY_LIMIT = 60
        private const val TOP_ARTISTS_LIMIT = 15
        private const val LIKED_SNAPSHOT_LIMIT = 100
        private const val THIRTY_DAYS_MS = 30L * 24L * 60L * 60L * 1000L
        private const val BASE_FAILURE_COOLDOWN_MS = 30_000L
        private const val MAX_FAILURE_COOLDOWN_MS = 5L * 60L * 1000L
        private const val RATE_LIMIT_COOLDOWN_MS = 60_000L
    }
}
