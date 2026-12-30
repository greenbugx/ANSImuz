package com.greenbugx.ansimuz.home

import com.greenbugx.ansimuz.core.network.BackendHttpMetrics
import com.greenbugx.ansimuz.history.AlbumCacheEntity
import com.greenbugx.ansimuz.history.HomeFeedStore
import com.greenbugx.ansimuz.music.ArtistReleaseSection
import com.greenbugx.ansimuz.music.catalog.CatalogUnavailableException
import com.greenbugx.ansimuz.music.catalog.YouTubeMusicCatalogDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Room-backed caching and EP/Album/Single classification coordinator for Artist
 * discography pages and "Show all" release shelves.
 */
internal class ArtistFeedSupport(
    private val store: HomeFeedStore,
    private val catalog: YouTubeMusicCatalogDataSource,
    private val metrics: BackendHttpMetrics,
    private val clock: () -> Long,
    private val isValidCatalogId: (String) -> Boolean,
    private val loadCachedAlbum: suspend (String) -> String,
    private val coalesce: suspend (String, suspend () -> String) -> String,
) {
    private enum class OriginBucket {
        EP,
        ALBUM,
        SINGLE,
    }

    private data class CandidateRelease(
        val json: JSONObject,
        val albumId: String,
        val origin: OriginBucket,
        val explicitType: String?,
    )

    private data class CachedAlbumMetrics(
        val explicitType: String?,
        val trackCount: Int,
        val totalDurationMs: Long?,
    )

    suspend fun getArtistJson(artistId: String): String =
        withContext(Dispatchers.IO) {
            val cleanId = artistId.trim()
            if (!isValidCatalogId(cleanId)) {
                throw CatalogUnavailableException("Invalid artist id.")
            }
            val cacheKey = ARTIST_CACHE_PREFIX + cleanId
            val cached = attemptOrNull { store.albumCache(cacheKey) }
            if (cached != null && cached.expiresAtEpochMs > clock()) {
                metrics.cacheHits.incrementAndGet()
                return@withContext cached.payloadJson
            }
            coalesce("artist:$cleanId") {
                val latest = attemptOrNull { store.albumCache(cacheKey) }
                if (latest != null && latest.expiresAtEpochMs > clock()) {
                    metrics.cacheHits.incrementAndGet()
                    return@coalesce latest.payloadJson
                }
                val raw =
                    runCatching { catalog.artistJson(cleanId) }.getOrElse { error ->
                        if (error is CancellationException) throw error
                        if (latest != null) {
                            metrics.staleCacheHits.incrementAndGet()
                            return@coalesce latest.payloadJson
                        }
                        throw error
                    }
                val enriched = enrichAndClassifyArtistJson(cleanId, raw)
                val now = clock()
                attemptOrNull {
                    store.upsertAlbumCache(
                        AlbumCacheEntity(
                            albumId = cacheKey,
                            payloadJson = enriched,
                            fetchedAtEpochMs = now,
                            expiresAtEpochMs = now + HomeFeedRepository.ALBUM_CACHE_TTL_MS,
                        ),
                    )
                }
                enriched
            }
        }

    suspend fun getArtistAlbumsJson(
        artistId: String,
        limit: Int,
        browseId: String?,
        params: String?,
        section: String,
    ): String =
        withContext(Dispatchers.IO) {
            val cleanArtistId = artistId.trim()
            if (!isValidCatalogId(cleanArtistId)) {
                throw CatalogUnavailableException("Invalid artist id.")
            }
            val cleanBrowseId = browseId?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanBrowseId != null && !isValidCatalogId(cleanBrowseId)) {
                throw CatalogUnavailableException("Invalid browse id.")
            }
            val cleanParams = params?.trim()?.takeIf { it.isNotEmpty() }
            val wanted = normalizeSectionId(section)
            val safeLimit = limit.coerceIn(1, MAX_ARTIST_RELEASES_LIMIT)
            val cacheKey =
                buildString {
                    append(ARTIST_RELEASES_CACHE_PREFIX)
                    append(cleanArtistId)
                    append(':')
                    append(wanted)
                    append(':')
                    append(cleanBrowseId.orEmpty())
                    append(':')
                    append(cleanParams.orEmpty())
                    append(':')
                    append(safeLimit)
                }
            val cached = attemptOrNull { store.albumCache(cacheKey) }
            if (cached != null && cached.expiresAtEpochMs > clock()) {
                metrics.cacheHits.incrementAndGet()
                return@withContext cached.payloadJson
            }
            coalesce("artist_rel:$cacheKey") {
                val latest = attemptOrNull { store.albumCache(cacheKey) }
                if (latest != null && latest.expiresAtEpochMs > clock()) {
                    metrics.cacheHits.incrementAndGet()
                    return@coalesce latest.payloadJson
                }
                val raw =
                    runCatching {
                        catalog.artistAlbumsJson(cleanArtistId, safeLimit, cleanBrowseId, cleanParams, wanted)
                    }.getOrElse { error ->
                        if (error is CancellationException) throw error
                        if (latest != null) {
                            metrics.staleCacheHits.incrementAndGet()
                            return@coalesce latest.payloadJson
                        }
                        throw error
                    }
                val filtered = filterAndClassifySectionJson(raw, wanted)
                val now = clock()
                attemptOrNull {
                    store.upsertAlbumCache(
                        AlbumCacheEntity(
                            albumId = cacheKey,
                            payloadJson = filtered,
                            fetchedAtEpochMs = now,
                            expiresAtEpochMs = now + HomeFeedRepository.ALBUM_CACHE_TTL_MS,
                        ),
                    )
                }
                filtered
            }
        }

    private suspend fun enrichAndClassifyArtistJson(
        artistId: String,
        rawJson: String,
    ): String {
        val root = JSONObject(rawJson)
        val artist = root.optJSONObject("artist") ?: return rawJson
        val rawEps = artist.optJSONArray("eps").toObjectList()
        val rawAlbums = artist.optJSONArray("albums").toObjectList()
        val rawSingles = artist.optJSONArray("singles").toObjectList()
        val albumsBrowseId = artist.optNullableString("albumsBrowseId")
        val albumsParams = artist.optNullableString("albumsParams")
        val singlesBrowseId = artist.optNullableString("singlesBrowseId")
        val singlesParams = artist.optNullableString("singlesParams")
        var epsBrowseId = artist.optNullableString("epsBrowseId")
        var epsParams = artist.optNullableString("epsParams")

        var expandedMoreEps = emptyList<JSONObject>()
        if (rawEps.size < TARGET_MIN_ARTIST_EPS && !singlesBrowseId.isNullOrBlank()) {
            expandedMoreEps = fetchExpandedEps(artistId, singlesBrowseId, singlesParams)
        } else if (epsBrowseId == null && !singlesBrowseId.isNullOrBlank() && rawEps.size >= TARGET_MIN_ARTIST_EPS) {
            epsBrowseId = singlesBrowseId
            epsParams = singlesParams
        }
        val candidates = collectUniqueCandidates(rawEps + expandedMoreEps, rawAlbums, rawSingles)
        val metricsById = loadCachedAndInspectMetrics(candidates)
        val (eps, albums, singles) = partitionClassifiedCandidates(candidates, metricsById)

        artist.put("eps", JSONArray(eps))
        artist.put("albums", JSONArray(albums))
        artist.put("singles", JSONArray(singles))
        updateBrowsePointer(artist, "epsBrowseId", "epsParams", epsBrowseId, epsParams)
        updateBrowsePointer(artist, "albumsBrowseId", "albumsParams", albumsBrowseId, albumsParams)
        updateBrowsePointer(artist, "singlesBrowseId", "singlesParams", singlesBrowseId, singlesParams)
        return root.toString()
    }

    private suspend fun fetchExpandedEps(
        artistId: String,
        singlesBrowseId: String,
        singlesParams: String?,
    ): List<JSONObject> {
        val moreJson =
            attemptOrNull {
                catalog.artistAlbumsJson(
                    artistId = artistId,
                    limit = EXPANDED_SINGLES_FETCH_LIMIT,
                    browseId = singlesBrowseId,
                    params = singlesParams,
                    section = ArtistReleaseSection.EPS.id,
                )
            } ?: return emptyList()
        return runCatching {
            JSONObject(moreJson).optJSONArray("items").toObjectList()
        }.getOrDefault(emptyList())
    }

    private fun collectUniqueCandidates(
        epObjects: List<JSONObject>,
        albumObjects: List<JSONObject>,
        singleObjects: List<JSONObject>,
    ): List<CandidateRelease> {
        val candidates = ArrayList<CandidateRelease>()
        val seenIds = HashSet<String>()
        val batches =
            listOf(
                OriginBucket.EP to epObjects,
                OriginBucket.ALBUM to albumObjects,
                OriginBucket.SINGLE to singleObjects,
            )
        for ((origin, objects) in batches) {
            objects
                .mapNotNull { obj -> obj.optNullableString("albumId")?.takeIf(seenIds::add)?.let { it to obj } }
                .forEach { (id, obj) ->
                    val explicit = obj.optNullableString("type")?.uppercase()
                    val effectiveOrigin =
                        when (explicit) {
                            "EP" -> OriginBucket.EP
                            "SINGLE" -> OriginBucket.SINGLE
                            "ALBUM", "COMPILATION" -> OriginBucket.ALBUM
                            else -> origin
                        }
                    candidates.add(CandidateRelease(obj, id, effectiveOrigin, explicit))
                }
        }
        return candidates
    }

    private suspend fun loadCachedAndInspectMetrics(
        candidates: List<CandidateRelease>,
    ): MutableMap<String, CachedAlbumMetrics> {
        val metricsById = HashMap<String, CachedAlbumMetrics>()
        val uncachedEpCandidates = ArrayList<CandidateRelease>()
        val uncachedAlbumCandidates = ArrayList<CandidateRelease>()

        for (candidate in candidates) {
            val cachedPayload = attemptOrNull { store.albumCache(candidate.albumId) }?.payloadJson
            val parsed = cachedPayload?.let(::parseAlbumMetrics)
            if (parsed != null) {
                metricsById[candidate.albumId] = parsed
            } else if (candidate.origin == OriginBucket.EP) {
                uncachedEpCandidates.add(candidate)
            } else if (candidate.origin == OriginBucket.ALBUM) {
                uncachedAlbumCandidates.add(candidate)
            }
        }

        inspectUncachedAlbums(uncachedEpCandidates.take(MAX_ARTIST_EP_INSPECTIONS), metricsById)

        val hasVerifiedOrTaggedEp =
            candidates.any { c ->
                val m = metricsById[c.albumId]
                if (m != null) {
                    val kind = ReleaseClassifier.classify(m.explicitType, m.trackCount, m.totalDurationMs)
                    m.trackCount > 0 && kind == ReleaseKind.EP
                } else {
                    c.origin == OriginBucket.EP
                }
            }
        if (!hasVerifiedOrTaggedEp && uncachedAlbumCandidates.isNotEmpty()) {
            inspectUncachedAlbums(uncachedAlbumCandidates.take(MAX_ARTIST_ALBUM_FALLBACK_PROBES), metricsById)
        }
        return metricsById
    }

    private suspend fun inspectUncachedAlbums(
        targets: List<CandidateRelease>,
        metricsById: MutableMap<String, CachedAlbumMetrics>,
    ) {
        if (targets.isEmpty()) return
        val semaphore = Semaphore(INSPECT_CONCURRENCY)
        val fetched =
            coroutineScope {
                val jobs =
                    targets.map { target ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                val payload = attemptOrNull { loadCachedAlbum(target.albumId) }
                                val metrics = payload?.let(::parseAlbumMetrics)
                                metrics?.let { target.albumId to it }
                            }
                        }
                    }
                jobs.awaitAll()
            }
        for (pair in fetched) {
            if (pair != null) {
                metricsById[pair.first] = pair.second
            }
        }
    }

    private fun partitionClassifiedCandidates(
        candidates: List<CandidateRelease>,
        metricsById: Map<String, CachedAlbumMetrics>,
    ): Triple<List<JSONObject>, List<JSONObject>, List<JSONObject>> {
        val eps = ArrayList<JSONObject>()
        val albums = ArrayList<JSONObject>()
        val singles = ArrayList<JSONObject>()

        for (candidate in candidates) {
            val m = metricsById[candidate.albumId]
            if (m != null && m.trackCount <= 0) continue
            val kind =
                if (m != null) {
                    ReleaseClassifier.classify(
                        explicitType = m.explicitType ?: candidate.explicitType,
                        trackCount = m.trackCount,
                        totalDurationMs = m.totalDurationMs,
                    )
                } else {
                    when (candidate.origin) {
                        OriginBucket.EP -> ReleaseKind.EP
                        OriginBucket.SINGLE -> ReleaseKind.SINGLE
                        OriginBucket.ALBUM -> ReleaseKind.ALBUM
                    }
                }
            val itemCopy = JSONObject(candidate.json.toString())
            when (kind) {
                ReleaseKind.EP -> {
                    itemCopy.put("type", "EP")
                    eps.add(itemCopy)
                }
                ReleaseKind.SINGLE -> {
                    itemCopy.put("type", "Single")
                    singles.add(itemCopy)
                }
                ReleaseKind.ALBUM, null -> {
                    itemCopy.put("type", "Album")
                    albums.add(itemCopy)
                }
            }
        }
        return Triple(eps, albums, singles)
    }

    private suspend fun filterAndClassifySectionJson(
        rawJson: String,
        wantedSection: String,
    ): String {
        val root = JSONObject(rawJson)
        val items = root.optJSONArray("items").toObjectList()
        val origin =
            when (wantedSection) {
                ArtistReleaseSection.EPS.id -> OriginBucket.EP
                ArtistReleaseSection.SINGLES.id -> OriginBucket.SINGLE
                else -> OriginBucket.ALBUM
            }
        val candidates =
            items.mapNotNull { obj ->
                val id = obj.optNullableString("albumId") ?: return@mapNotNull null
                CandidateRelease(obj, id, origin, obj.optNullableString("type")?.uppercase())
            }
        val metricsById = HashMap<String, CachedAlbumMetrics>()
        val uncachedEps = ArrayList<CandidateRelease>()
        for (candidate in candidates) {
            val m = attemptOrNull { store.albumCache(candidate.albumId) }?.payloadJson?.let(::parseAlbumMetrics)
            if (m != null) {
                metricsById[candidate.albumId] = m
            } else if (wantedSection == ArtistReleaseSection.EPS.id && candidate.explicitType == "EP") {
                uncachedEps.add(candidate)
            }
        }
        if (wantedSection == ArtistReleaseSection.EPS.id) {
            inspectUncachedAlbums(uncachedEps.take(MAX_ARTIST_EP_INSPECTIONS), metricsById)
        }
        val filtered = ArrayList<JSONObject>()
        for (candidate in candidates) {
            val m = metricsById[candidate.albumId]
            if (m != null && m.trackCount <= 0) continue
            val kind =
                if (m != null) {
                    ReleaseClassifier.classify(
                        explicitType = m.explicitType ?: candidate.explicitType,
                        trackCount = m.trackCount,
                        totalDurationMs = m.totalDurationMs,
                    )
                } else {
                    when (candidate.explicitType) {
                        "EP" -> ReleaseKind.EP
                        "SINGLE" -> ReleaseKind.SINGLE
                        "ALBUM", "COMPILATION" -> ReleaseKind.ALBUM
                        else ->
                            when (wantedSection) {
                                ArtistReleaseSection.SINGLES.id -> ReleaseKind.SINGLE
                                ArtistReleaseSection.EPS.id -> ReleaseKind.EP
                                else -> ReleaseKind.ALBUM
                            }
                    }
                }
            val matches =
                when (wantedSection) {
                    ArtistReleaseSection.EPS.id -> kind == ReleaseKind.EP
                    ArtistReleaseSection.SINGLES.id -> kind == ReleaseKind.SINGLE
                    else -> kind == ReleaseKind.ALBUM
                }
            if (matches) {
                filtered.add(JSONObject(candidate.json.toString()).put("type", labelForKind(kind)))
            }
        }
        root.put("items", JSONArray(filtered))
        root.put("itemCount", filtered.size)
        return root.toString()
    }

    private fun parseAlbumMetrics(payloadJson: String): CachedAlbumMetrics? =
        runCatching {
            val album = JSONObject(payloadJson).optJSONObject("album") ?: return@runCatching null
            val tracks = album.optJSONArray("tracks")
            val trackCount =
                album
                    .optInt("trackCount", tracks?.length() ?: 0)
                    .coerceAtLeast(tracks?.length() ?: 0)
            var durationMs = album.optLong("durationMs", -1L).takeIf { it > 0L }
            if (durationMs == null && tracks != null && tracks.length() > 0) {
                var sum = 0L
                for (i in 0 until tracks.length()) {
                    val d = tracks.optJSONObject(i)?.optLong("durationMs", 0L) ?: 0L
                    if (d > 0L) sum += d
                }
                if (sum > 0L) durationMs = sum
            }
            CachedAlbumMetrics(
                explicitType = album.optNullableString("type")?.uppercase(),
                trackCount = trackCount,
                totalDurationMs = durationMs,
            )
        }.getOrNull()

    private fun updateBrowsePointer(
        artist: JSONObject,
        idKey: String,
        paramsKey: String,
        browseId: String?,
        params: String?,
    ) {
        if (browseId.isNullOrBlank()) {
            artist.remove(idKey)
            artist.remove(paramsKey)
        } else {
            artist.put(idKey, browseId)
            if (params.isNullOrBlank()) artist.remove(paramsKey) else artist.put(paramsKey, params)
        }
    }

    private fun labelForKind(kind: ReleaseKind?): String =
        when (kind) {
            ReleaseKind.EP -> "EP"
            ReleaseKind.SINGLE -> "Single"
            ReleaseKind.ALBUM, null -> "Album"
        }

    private fun normalizeSectionId(section: String): String =
        when (section.trim().lowercase()) {
            ArtistReleaseSection.EPS.id -> ArtistReleaseSection.EPS.id
            ArtistReleaseSection.SINGLES.id -> ArtistReleaseSection.SINGLES.id
            else -> ArtistReleaseSection.ALBUMS.id
        }

    private suspend fun <T> attemptOrNull(block: suspend () -> T): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }

    private fun JSONArray?.toObjectList(): List<JSONObject> {
        if (this == null) return emptyList()
        return buildList(length()) {
            for (i in 0 until length()) {
                optJSONObject(i)?.let(::add)
            }
        }
    }

    private fun JSONObject.optNullableString(key: String): String? =
        optString(key, "").trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

    companion object {
        internal const val ARTIST_CACHE_PREFIX = "artist:v1:"
        internal const val ARTIST_RELEASES_CACHE_PREFIX = "artist_rel:v1:"
        private const val TARGET_MIN_ARTIST_EPS = 4
        private const val MAX_ARTIST_EP_INSPECTIONS = 8
        private const val MAX_ARTIST_ALBUM_FALLBACK_PROBES = 4
        private const val INSPECT_CONCURRENCY = 2
        private const val EXPANDED_SINGLES_FETCH_LIMIT = 50
        private const val MAX_ARTIST_RELEASES_LIMIT = 100
    }
}
