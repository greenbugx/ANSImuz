package com.greenbugx.ansimuz.home

import com.greenbugx.ansimuz.music.identity.TrackMatcher
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import org.json.JSONArray
import org.json.JSONObject

/** Verified YouTube Music release details parsed from cached `albumJson` payloads. */
internal data class InspectedYouTubeAlbum(
    val albumId: String,
    val explicitType: String?,
    val trackCount: Int,
    val playableTrackCount: Int,
    val totalDurationMs: Long?,
    val title: String?,
    val artistNames: List<String>,
    val artworkUrl: String?,
    val sourceUrl: String?,
)

/** Accumulator that deduplicates EP and Album cards by catalog ID and normalized title+artist. */
internal class ReleaseCardAccumulator(
    val maxEpItems: Int = DEFAULT_MAX_EP_ITEMS,
) {
    val epItems = JSONArray()
    val albumItems = JSONArray()
    private val seenEpIds = HashSet<String>()
    private val seenEpKeys = HashSet<String>()
    private val seenAlbumIds = HashSet<String>()
    private val seenAlbumKeys = HashSet<String>()

    fun add(
        kind: ReleaseKind,
        card: JSONObject,
    ): Boolean {
        val id = card.optString("id").trim()
        val title = card.optString("title").trim()
        if (id.isEmpty() || title.isEmpty()) return false
        val firstArtist =
            card
                .optJSONArray("artists")
                ?.optJSONObject(0)
                ?.optString("name")
                ?.trim()
                .orEmpty()
        val key =
            TrackMatcher.normalized(title) + "|" +
                if (firstArtist.isNotEmpty()) TrackMatcher.normalized(firstArtist) else ""
        return when (kind) {
            ReleaseKind.SINGLE -> false
            ReleaseKind.EP ->
                epItems.length() < maxEpItems &&
                    addUnique(epItems, seenEpIds, seenEpKeys, id, key, card)
            ReleaseKind.ALBUM -> addUnique(albumItems, seenAlbumIds, seenAlbumKeys, id, key, card)
        }
    }

    fun containsId(albumId: String): Boolean = albumId in seenEpIds || albumId in seenAlbumIds

    fun totalCount(): Int = epItems.length() + albumItems.length()

    companion object {
        const val DEFAULT_MAX_EP_ITEMS = 5
    }

    private fun addUnique(
        target: JSONArray,
        seenIds: MutableSet<String>,
        seenKeys: MutableSet<String>,
        id: String,
        titleArtistKey: String,
        card: JSONObject,
    ): Boolean {
        if (!seenIds.add(id)) return false
        if (titleArtistKey != "|" && !seenKeys.add(titleArtistKey)) return false
        target.put(card)
        return true
    }
}

/** Pure parsing and formatting helpers for EP/Album classification and Home/mood card envelopes. */
internal object HomeReleaseSupport {
    private val MOOD_TRAILING_STOPWORDS = Regex("""\s+(?:songs|music|hits)\s*$""", RegexOption.IGNORE_CASE)
    private val SINGLES_CONNECTOR = Regex("""\s*(?:&|/|\+|and)\s*singles\b""", RegexOption.IGNORE_CASE)
    private val LEADING_SINGLES = Regex("""\bsingles\s*(?:&|/|\+|and)\s*""", RegexOption.IGNORE_CASE)

    fun parseInspectedAlbum(
        albumId: String,
        payloadJson: String,
    ): InspectedYouTubeAlbum? {
        val root =
            try {
                JSONObject(payloadJson)
            } catch (_: Exception) {
                return null
            }
        if (!root.optBoolean("ok", false)) return null
        val album = root.optJSONObject("album") ?: return null
        val tracks = album.optJSONArray("tracks") ?: JSONArray()
        var playableCount = 0
        var summedDurationMs = 0L
        for (i in 0 until tracks.length()) {
            val track = tracks.optJSONObject(i) ?: continue
            val videoId = track.optString("providerId").trim()
            val playability = track.optString("playability").trim()
            if (videoId.isNotEmpty() && (playability.isEmpty() || playability.equals("PLAYABLE", true))) {
                playableCount++
            }
            val trackDuration = track.optLong("durationMs", 0L)
            if (trackDuration > 0L) {
                summedDurationMs += trackDuration
            }
        }
        if (playableCount <= 0) return null
        val explicitTrackCount = tracks.length().takeIf { it > 0 } ?: album.optInt("trackCount", 0)
        val topDuration = album.optLong("durationMs", 0L).takeIf { it > 0L }
        val totalDurationMs = summedDurationMs.takeIf { it > 0L } ?: topDuration
        return InspectedYouTubeAlbum(
            albumId = albumId,
            explicitType = album.optString("type").trim().takeIf { it.isNotEmpty() },
            trackCount = explicitTrackCount.coerceAtLeast(playableCount),
            playableTrackCount = playableCount,
            totalDurationMs = totalDurationMs,
            title = album.optString("title").trim().takeIf { it.isNotEmpty() },
            artistNames = extractArtists(album),
            artworkUrl =
                album.optString("artworkUrl").trim().takeIf {
                    it.startsWith("https://", ignoreCase = true)
                },
            sourceUrl =
                album.optString("sourceUrl").trim().takeIf {
                    it.startsWith("https://", ignoreCase = true)
                },
        )
    }

    fun releaseCardJson(
        albumId: String,
        title: String,
        artistNames: List<String>,
        artworkUrl: String?,
        sourceUrl: String? = null,
        trackCount: Int? = null,
        releaseKind: ReleaseKind? = null,
    ): JSONObject =
        JSONObject().apply {
            val cleanId = albumId.trim()
            put("id", cleanId)
            put("kind", "album")
            put("title", title.trim())
            put("subtitle", artistNames.joinToString(", "))
            put(
                "artists",
                JSONArray().apply {
                    artistNames.forEach { name ->
                        val trimmed = name.trim()
                        if (trimmed.isNotEmpty()) put(JSONObject().put("name", trimmed))
                    }
                },
            )
            put(
                "artworkUrl",
                artworkUrl?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: "",
            )
            val cleanSource =
                sourceUrl?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: "https://music.youtube.com/browse/$cleanId"
            put("sourceUrl", cleanSource)
            trackCount?.takeIf { it > 0 }?.let { put("trackCount", it) }
            releaseKind?.let { put("releaseType", it.name) }
        }

    fun splitCsvArtists(raw: String): List<String> =
        raw
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun cardArtistNames(card: JSONObject): List<String> {
        val out = ArrayList<String>()
        val arr = card.optJSONArray("artists")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                val name = (obj?.optString("name") ?: arr.optString(i)).trim()
                if (name.isNotEmpty()) out.add(name)
            }
        }
        if (out.isEmpty()) {
            val sub = card.optString("subtitle").trim()
            if (sub.isNotEmpty()) out.addAll(splitCsvArtists(sub))
        }
        return out
    }

    fun withCardReleaseMetadata(
        card: JSONObject,
        inspected: InspectedYouTubeAlbum?,
        releaseKind: ReleaseKind,
    ): JSONObject =
        JSONObject(card.toString()).apply {
            inspected?.trackCount?.takeIf { it > 0 }?.let { put("trackCount", it) }
            put("releaseType", releaseKind.name)
            if (optString("artworkUrl").isBlank() && inspected?.artworkUrl != null) {
                put("artworkUrl", inspected.artworkUrl)
            }
        }

    fun isSingleOrEpSectionTitle(title: String): Boolean {
        val lower = title.lowercase()
        return "single" in lower || Regex("\\beps?\\b").containsMatchIn(lower)
    }

    fun cleanHomeAlbumSectionTitle(title: String): String {
        val cleaned =
            title
                .replace(SINGLES_CONNECTOR, "")
                .replace(LEADING_SINGLES, "")
                .trim()
        return cleaned.ifEmpty { "Albums" }
    }

    fun moodEpQuery(query: String): String {
        val stripped = query.trim().replace(MOOD_TRAILING_STOPWORDS, "").trim()
        val base = stripped.ifEmpty { query.trim() }
        return if (base.endsWith("ep", ignoreCase = true)) base else "$base EP"
    }

    fun buildHomeEpFallbackQueries(
        recentArtists: List<String>,
        candidates: List<MonochromeAlbum>,
        homeCardsArtists: List<String>,
        defaultQuery: String,
        maxQueries: Int,
    ): List<String> {
        val queries = ArrayList<String>(maxQueries)
        val seen = HashSet<String>()

        fun addCandidate(raw: String?) {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return
            if (seen.add(clean.lowercase()) && queries.size < maxQueries) {
                queries.add(clean)
            }
        }

        recentArtists.forEach(::addCandidate)
        candidates.forEach { album ->
            album.artistNames.firstOrNull()?.let(::addCandidate)
        }
        homeCardsArtists.forEach(::addCandidate)
        addCandidate(defaultQuery)
        return queries
    }

    fun buildNegativeMatchKey(monochromeId: String): String = "nomatch:alb:$monochromeId"

    fun buildNegativeMatchPayload(now: Long): String =
        JSONObject()
            .apply {
                put("ok", false)
                put("miss", true)
                put("recordedAtEpochMs", now)
            }.toString()

    fun buildMonochromeAlbumStub(
        album: MonochromeAlbum,
        matchedId: String,
    ): String = "$matchedId|${album.monochromeId}"

    fun selectPrioritizedCandidates(
        albums: List<MonochromeAlbum>,
        maxItems: Int,
        maxPriorityEps: Int = maxItems / 2,
    ): List<MonochromeAlbum> {
        if (albums.isEmpty() || maxItems <= 0) return emptyList()
        val (epCandidates, otherCandidates) =
            albums.partition {
                it.releaseType.equals("EP", ignoreCase = true) ||
                    it.trackCount in ReleaseClassifier.EP_MIN_TRACKS..ReleaseClassifier.EP_EXTENDED_MAX_TRACKS
            }
        val selectedEps = epCandidates.take(maxPriorityEps)
        val remainingBudget = (maxItems - selectedEps.size).coerceAtLeast(0)
        val selectedOthers = otherCandidates.take(remainingBudget)
        val extraEpBudget = (maxItems - selectedEps.size - selectedOthers.size).coerceAtLeast(0)
        val extraEps = epCandidates.drop(selectedEps.size).take(extraEpBudget)
        return selectedEps + extraEps + selectedOthers
    }

    suspend fun partitionHomeAlbumItems(
        items: JSONArray,
        isEpOrSingleShelf: Boolean,
        isCatalogId: (String) -> Boolean,
        passiveLookup: suspend (String) -> InspectedYouTubeAlbum?,
        inspectAlbum: suspend (String) -> InspectedYouTubeAlbum?,
        canInspectMore: () -> Boolean,
        onInspectStarted: () -> Unit,
        collector: ReleaseCardAccumulator,
    ): JSONArray {
        val remaining = JSONArray()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            partitionSingleHomeItem(
                item = item,
                isEpOrSingleShelf = isEpOrSingleShelf,
                isCatalogId = isCatalogId,
                passiveLookup = passiveLookup,
                inspectAlbum = inspectAlbum,
                canInspectMore = canInspectMore,
                onInspectStarted = onInspectStarted,
                collector = collector,
                remaining = remaining,
            )
        }
        return remaining
    }

    private suspend fun partitionSingleHomeItem(
        item: JSONObject,
        isEpOrSingleShelf: Boolean,
        isCatalogId: (String) -> Boolean,
        passiveLookup: suspend (String) -> InspectedYouTubeAlbum?,
        inspectAlbum: suspend (String) -> InspectedYouTubeAlbum?,
        canInspectMore: () -> Boolean,
        onInspectStarted: () -> Unit,
        collector: ReleaseCardAccumulator,
        remaining: JSONArray,
    ) {
        val itemId = item.optString("id").trim()
        if (!isCatalogId(itemId)) return
        val explicitType = item.optString("releaseType").trim().takeIf { it.isNotEmpty() }
        val itemTrackCount = item.optInt("trackCount").takeIf { it > 0 }
        if (ReleaseClassifier.isDefiniteSingle(explicitType, itemTrackCount)) return

        val passive = passiveLookup(itemId)
        val shouldInspect =
            explicitType.equals("EP", ignoreCase = true) ||
                (isEpOrSingleShelf && !explicitType.equals("ALBUM", ignoreCase = true))
        val inspected =
            when {
                passive != null -> passive
                shouldInspect && canInspectMore() -> {
                    onInspectStarted()
                    inspectAlbum(itemId) ?: return
                }
                else -> null
            }

        if (inspected == null) {
            if (!explicitType.equals("EP", ignoreCase = true)) {
                remaining.put(item)
            }
            return
        }
        val kind =
            ReleaseClassifier.classify(
                explicitType = inspected.explicitType ?: explicitType,
                trackCount = inspected.trackCount,
                totalDurationMs = inspected.totalDurationMs,
            ) ?: return
        val enriched = withCardReleaseMetadata(item, inspected, kind)
        when (kind) {
            ReleaseKind.SINGLE -> Unit
            ReleaseKind.EP -> collector.add(ReleaseKind.EP, enriched)
            ReleaseKind.ALBUM -> remaining.put(enriched)
        }
    }

    suspend fun collectMoodCategoryFallback(
        candidates: List<com.greenbugx.ansimuz.music.catalog.MatchedAlbum>,
        targetAlbumCount: Int,
        maxEpInspections: Int,
        isCatalogId: (String) -> Boolean,
        passiveLookup: suspend (String) -> InspectedYouTubeAlbum?,
        inspectAlbum: suspend (String) -> InspectedYouTubeAlbum?,
        collector: ReleaseCardAccumulator,
    ) {
        // Inspect EP-tagged results first so album rows never crowd out EPs.
        val prioritized =
            candidates.sortedByDescending { it.releaseType.equals("EP", ignoreCase = true) }
        var inspections = 0
        for (fallback in prioritized) {
            val needMoreEps = collector.epItems.length() < collector.maxEpItems
            val needMoreAlbums = collector.albumItems.length() < targetAlbumCount
            if (!needMoreEps && !needMoreAlbums) break
            collectSingleMoodCandidate(
                fallback = fallback,
                needMoreEps = needMoreEps,
                needMoreAlbums = needMoreAlbums,
                canInspectEp = inspections < maxEpInspections,
                isCatalogId = isCatalogId,
                passiveLookup = passiveLookup,
                inspectAlbum = inspectAlbum,
                onInspectStarted = { inspections++ },
                collector = collector,
            )
        }
    }

    private suspend fun collectSingleMoodCandidate(
        fallback: com.greenbugx.ansimuz.music.catalog.MatchedAlbum,
        needMoreEps: Boolean,
        needMoreAlbums: Boolean,
        canInspectEp: Boolean,
        isCatalogId: (String) -> Boolean,
        passiveLookup: suspend (String) -> InspectedYouTubeAlbum?,
        inspectAlbum: suspend (String) -> InspectedYouTubeAlbum?,
        onInspectStarted: () -> Unit,
        collector: ReleaseCardAccumulator,
    ) {
        val albumId = fallback.albumId.trim()
        if (!isCatalogId(albumId) || ReleaseClassifier.isDefiniteSingle(fallback.releaseType, null)) return
        val isExplicitEp = fallback.releaseType.equals("EP", ignoreCase = true)
        if (isExplicitEp && !needMoreEps) return
        val inspected =
            passiveLookup(albumId)
                ?: if (isExplicitEp && canInspectEp) {
                    onInspectStarted()
                    inspectAlbum(albumId) ?: return
                } else {
                    null
                }
        if (inspected != null) {
            val kind =
                ReleaseClassifier.classify(
                    explicitType = inspected.explicitType ?: fallback.releaseType,
                    trackCount = inspected.trackCount,
                    totalDurationMs = inspected.totalDurationMs,
                ) ?: return
            if (kind == ReleaseKind.EP || (kind == ReleaseKind.ALBUM && needMoreAlbums)) {
                collector.add(
                    kind,
                    releaseCardJson(
                        albumId = albumId,
                        title = fallback.title,
                        artistNames = fallback.artistNames.ifEmpty { inspected.artistNames },
                        artworkUrl = fallback.artworkUrl ?: inspected.artworkUrl,
                        sourceUrl = inspected.sourceUrl,
                        trackCount = inspected.trackCount,
                        releaseKind = kind,
                    ),
                )
            }
        } else if (!isExplicitEp && needMoreAlbums) {
            collector.add(
                ReleaseKind.ALBUM,
                releaseCardJson(
                    albumId = albumId,
                    title = fallback.title,
                    artistNames = fallback.artistNames,
                    artworkUrl = fallback.artworkUrl,
                    releaseKind = ReleaseKind.ALBUM,
                ),
            )
        }
    }

    private fun extractArtists(album: JSONObject): List<String> {
        val out = ArrayList<String>()
        val arr = album.optJSONArray("artists")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                val name = (obj?.optString("name") ?: arr.optString(i)).trim()
                if (name.isNotEmpty()) out.add(name)
            }
        }
        return out
    }
}
