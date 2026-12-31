package com.greenbugx.ansimuz.home

import com.greenbugx.ansimuz.core.network.BackendHttpMetrics
import com.greenbugx.ansimuz.history.AlbumCacheEntity
import com.greenbugx.ansimuz.history.HomeFeedStore
import com.greenbugx.ansimuz.music.catalog.YouTubeMusicCatalogDataSource
import com.greenbugx.ansimuz.music.identity.TrackMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Room-backed search cache and local `ReleaseClassifier` refinement for YouTube
 * Music queries, ensuring zero repeated requests for cached searches and zero
 * extra per-album network fetches during search rendering.
 */
internal class SearchFeedSupport(
    private val store: HomeFeedStore,
    private val catalog: YouTubeMusicCatalogDataSource,
    private val metrics: BackendHttpMetrics,
    private val clock: () -> Long,
    private val coalesce: suspend (String, suspend () -> String) -> String,
) {
    suspend fun searchJson(
        query: String,
        limit: Int,
    ): String =
        withContext(Dispatchers.IO) {
            val cleanQuery = query.trim()
            val safeLimit = limit.coerceIn(1, MAX_SEARCH_LIMIT)
            val normalized = TrackMatcher.normalized(cleanQuery)
            val cacheKey = buildCacheKey(normalized, cleanQuery, safeLimit)
            val cached = attemptOrNull { store.albumCache(cacheKey) }
            if (cached != null && cached.expiresAtEpochMs > clock()) {
                metrics.cacheHits.incrementAndGet()
                return@withContext cached.payloadJson
            }
            coalesce("search:$cacheKey") {
                val latest = attemptOrNull { store.albumCache(cacheKey) }
                if (latest != null && latest.expiresAtEpochMs > clock()) {
                    metrics.cacheHits.incrementAndGet()
                    return@coalesce latest.payloadJson
                }
                val raw =
                    runCatching { catalog.searchJson(cleanQuery, safeLimit) }.getOrElse { error ->
                        if (error is CancellationException) throw error
                        if (latest != null) {
                            metrics.staleCacheHits.incrementAndGet()
                            return@coalesce latest.payloadJson
                        }
                        throw error
                    }
                val refined = refineCachedAlbumTypes(raw)
                val now = clock()
                if (hasAnySearchItems(refined)) {
                    attemptOrNull {
                        store.upsertAlbumCache(
                            AlbumCacheEntity(
                                albumId = cacheKey,
                                payloadJson = refined,
                                fetchedAtEpochMs = now,
                                expiresAtEpochMs = now + SEARCH_CACHE_TTL_MS,
                            ),
                        )
                    }
                }
                refined
            }
        }

    private suspend fun refineCachedAlbumTypes(rawJson: String): String {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return rawJson
        val albums = root.optJSONArray("albums")
        if (albums != null && albums.length() > 0) {
            val updated = JSONArray()
            for (i in 0 until albums.length()) {
                val obj = albums.optJSONObject(i)
                val refined = obj?.let { refineAlbumEntry(it) }
                if (refined != null) {
                    updated.put(refined)
                }
            }
            root.put("albums", updated)
        }
        val items = root.optJSONArray("items")
        if (items != null && items.length() > 0) {
            val updatedItems = JSONArray()
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                if (obj.optString("kind").equals("album", ignoreCase = true)) {
                    refineAlbumEntry(obj)?.let { updatedItems.put(it) }
                } else {
                    updatedItems.put(obj)
                }
            }
            root.put("items", updatedItems)
        }
        return root.toString()
    }

    private suspend fun refineAlbumEntry(obj: JSONObject): JSONObject? {
        val albumId = obj.optString("albumId").trim()
        if (albumId.isEmpty()) return null
        val cachedAlbum = attemptOrNull { store.albumCache(albumId) }?.payloadJson
        val kind = cachedAlbum?.let { classifyCachedAlbumPayload(it, obj.optString("releaseType")) }
        if ((cachedAlbum != null && kind == null) || kind == ReleaseKind.SINGLE) {
            return null
        }
        val copy = JSONObject(obj.toString())
        when (kind) {
            ReleaseKind.EP -> copy.put("releaseType", "EP")
            ReleaseKind.ALBUM -> copy.put("releaseType", "Album")
            null -> Unit
        }
        return copy
    }

    private fun classifyCachedAlbumPayload(
        payloadJson: String,
        fallbackType: String,
    ): ReleaseKind? =
        runCatching {
            val album = JSONObject(payloadJson).optJSONObject("album") ?: return@runCatching null
            val tracks = album.optJSONArray("tracks")
            val trackCount =
                album
                    .optInt("trackCount", tracks?.length() ?: 0)
                    .coerceAtLeast(tracks?.length() ?: 0)
            if (trackCount <= 0) return@runCatching null
            var durationMs = album.optLong("durationMs", -1L).takeIf { it > 0L }
            if (durationMs == null && tracks != null && tracks.length() > 0) {
                var sum = 0L
                for (j in 0 until tracks.length()) {
                    val d = tracks.optJSONObject(j)?.optLong("durationMs", 0L) ?: 0L
                    if (d > 0L) sum += d
                }
                if (sum > 0L) durationMs = sum
            }
            val type = album.optString("type").trim().ifEmpty { fallbackType }
            ReleaseClassifier.classify(type, trackCount, durationMs)
        }.getOrNull()

    private fun hasAnySearchItems(rawJson: String): Boolean =
        runCatching {
            val root = JSONObject(rawJson)
            val hasResults = (root.optJSONArray("results")?.length() ?: 0) > 0
            val hasArtists = (root.optJSONArray("artists")?.length() ?: 0) > 0
            val hasAlbums = (root.optJSONArray("albums")?.length() ?: 0) > 0
            val hasItems = (root.optJSONArray("items")?.length() ?: 0) > 0
            root.optBoolean("ok", false) && (hasResults || hasArtists || hasAlbums || hasItems)
        }.getOrDefault(false)

    private fun buildCacheKey(
        normalized: String,
        cleanQuery: String,
        limit: Int,
    ): String {
        val base = normalized.ifEmpty { cleanQuery.lowercase() }
        return "$SEARCH_CACHE_PREFIX$base:$limit"
    }

    private suspend fun <T> attemptOrNull(block: suspend () -> T): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }

    companion object {
        internal const val SEARCH_CACHE_PREFIX = "search:v2:"
        const val SEARCH_CACHE_TTL_MS = 60L * 60L * 1000L
        private const val MAX_SEARCH_LIMIT = 50
    }
}
