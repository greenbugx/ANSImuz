package com.greenbugx.ansimuz.music.catalog

import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchAlbum
import com.greenbugx.ansimuz.music.MusicSearchArtist
import com.greenbugx.ansimuz.music.MusicSearchFeedItem
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.SearchResultRanker
import com.greenbugx.ansimuz.music.TrackPlayability
import com.metrolist.innertubex.pages.AlbumItem
import com.metrolist.innertubex.pages.ArtistItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal data class VerifiedArtistCandidate(
    val id: String,
    val name: String,
    val pageType: String,
    val subtitle: String? = null,
    val thumbnailUrl: String? = null,
)

/**
 * Normalizes InnerTube search Artist and Album/EP candidates for unified Search
 * responses without leaking raw InnerTube DTOs outside the catalog boundary.
 */
internal object InnerTubeSearchSupport {
    private const val PAGE_TYPE_ARTIST = "MUSIC_PAGE_TYPE_ARTIST"
    private const val PAGE_TYPE_LIBRARY_ARTIST = "MUSIC_PAGE_TYPE_LIBRARY_ARTIST"
    private const val ARTIST_ID_PREFIX = "UC"
    private const val VARIOUS_ARTISTS = "Various Artists"

    private const val MAX_ARTIST_RESULTS = 5
    private const val MAX_ALBUM_RESULTS = 12
    private const val MIN_PARTIAL_NAME_LENGTH = 2
    private const val MIN_LEGACY_VERIFIED_SUBSCRIBERS = 100_000L

    private const val SCORE_FULL_TITLE_ARTIST = 6
    private const val SCORE_EXACT_MATCH = 4
    private const val SCORE_TOKEN_MATCH = 2
    private const val SCORE_ARTIST_ONLY = 1
    private const val SCORE_EP_OR_ARTIST_BONUS = 1

    private const val MULTIPLIER_K = 1_000.0
    private const val MULTIPLIER_LAKH = 100_000.0
    private const val MULTIPLIER_M = 1_000_000.0
    private const val MULTIPLIER_CRORE = 10_000_000.0
    private const val MULTIPLIER_B = 1_000_000_000.0

    private val BULLET_SEPARATORS = charArrayOf('•', '·', '|')
    private val EP_TITLE_REGEX = Regex("""(?:\bEP\b|\(EP\)|-\s*EP$)""", RegexOption.IGNORE_CASE)
    private val MONTHLY_REGEX = Regex("""\bmonthly\s+(?:audience|listeners)\b""", RegexOption.IGNORE_CASE)
    private val SUBSCRIBER_COUNT_REGEX =
        Regex("""(\d+(?:[.,]\d+)?)\s*(k|m|b|lakh|lakhs|crore|crores)?\s+subscribers?\b""", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val GIMMICK_MARKERS =
        listOf(
            "fan",
            "fanpage",
            "fanclub",
            "fan club",
            "fan page",
            "fan account",
            "cover band",
            "covers",
            "karaoke",
            "tribute",
            "type beat",
            "unofficial",
            "reupload",
            "parody",
            "reaction",
            "lyric video",
            "slowed",
            "reverb",
            "sped up",
            "nightcore",
        )

    fun parseArtistSearchPage(root: JsonObject): List<VerifiedArtistCandidate> {
        val out = mutableListOf<VerifiedArtistCandidate>()
        val seenIds = HashSet<String>()
        visitArtistSearch(root, out, seenIds)
        return out
    }

    fun buildArtistResultsJson(
        artists: List<ArtistItem>,
        query: String,
        onCacheArtist: (name: String, id: String, artworkUrl: String?) -> Unit,
    ): List<JSONObject> {
        val candidates =
            artists.map { item ->
                VerifiedArtistCandidate(
                    id = item.id,
                    name = item.title,
                    pageType = PAGE_TYPE_ARTIST,
                    subtitle = item.subtitle,
                    thumbnailUrl = item.thumbnail,
                )
            }
        return buildVerifiedArtistResultsJson(candidates, query, onCacheArtist)
    }

    fun buildVerifiedArtistResultsJson(
        artists: List<VerifiedArtistCandidate>,
        query: String,
        onCacheArtist: (name: String, id: String, artworkUrl: String?) -> Unit,
    ): List<JSONObject> {
        val verified =
            artists
                .distinctBy { it.id.trim() }
                .filter { isVerifiedArtistCandidate(it, query) }
                .filter { matchesArtistQuery(it.name, query) }
        if (verified.isEmpty()) return emptyList()

        val qNorm = SearchResultRanker.normalizeBase(query)
        val exact = verified.filter { SearchResultRanker.normalizeBase(it.name) == qNorm }
        val pool = if (exact.isNotEmpty()) exact else verified
        val prioritized =
            pool.sortedWith(
                compareByDescending<VerifiedArtistCandidate> {
                    it.subtitle?.let { sub -> MONTHLY_REGEX.containsMatchIn(sub) } == true
                },
            )

        return prioritized.take(MAX_ARTIST_RESULTS).map { artist ->
            val artwork = artist.thumbnailUrl?.takeIf { it.startsWith("https://", ignoreCase = true) }
            onCacheArtist(artist.name.trim(), artist.id.trim(), artwork)
            JSONObject().apply {
                put("artistId", artist.id.trim())
                put("name", artist.name.trim())
                formatArtistDescription(artist.subtitle)?.let { put("description", it) }
                artwork?.let { put("artworkUrl", it) }
            }
        }
    }

    fun buildAlbumResultsJson(
        items: List<AlbumItem>,
        releaseTypes: Map<String, String>,
        query: String,
    ): List<JSONObject> {
        val normalizedQuery = SearchResultRanker.normalizeBase(query)
        val queryTokens = SearchResultRanker.tokenize(normalizedQuery)
        val filtered =
            items
                .filter { it.id.isNotBlank() && it.title.isNotBlank() }
                .distinctBy { it.id }
                .filterNot { releaseTypes[it.id] == InnerTubeReleaseTypeParser.TYPE_SINGLE }
        if (filtered.isEmpty()) return emptyList()

        val scored =
            filtered.withIndex().sortedByDescending { (index, item) ->
                val titleNorm = SearchResultRanker.normalizeBase(item.title)
                val titleTokens = SearchResultRanker.tokenize(titleNorm)
                val artistNorms = item.artists.map { SearchResultRanker.normalizeBase(it.name) }
                val artistTokens = artistNorms.flatMap(SearchResultRanker::tokenize).toSet()
                val exactArtistMatch = artistNorms.any { it == normalizedQuery }
                val titleMatchesArtist =
                    artistNorms.any { aNorm ->
                        aNorm.isNotEmpty() &&
                            (
                                aNorm == normalizedQuery ||
                                    SearchResultRanker.containsWholePhrase(normalizedQuery, aNorm) ||
                                    SearchResultRanker.tokenize(aNorm).all { it in queryTokens }
                            )
                    } ||
                        queryTokens.all { it in artistTokens }
                val allTitleInQuery = titleTokens.isNotEmpty() && titleTokens.all { it in queryTokens }
                val allTokensMatch =
                    queryTokens.isNotEmpty() &&
                        queryTokens.all { tok -> tok in titleTokens || tok in artistTokens }
                val exactScore =
                    when {
                        allTokensMatch && allTitleInQuery && titleMatchesArtist -> SCORE_FULL_TITLE_ARTIST
                        titleNorm == normalizedQuery -> SCORE_EXACT_MATCH
                        allTokensMatch -> SCORE_TOKEN_MATCH
                        exactArtistMatch -> SCORE_ARTIST_ONLY
                        else -> 0
                    }
                val bonus = if (item.artists.isNotEmpty()) SCORE_EP_OR_ARTIST_BONUS else 0
                ((exactScore + bonus) * MAX_ALBUM_RESULTS * 2) - index
            }

        return scored.take(MAX_ALBUM_RESULTS).map { (_, album) ->
            val rawType = releaseTypes[album.id]
            val displayType =
                when (rawType) {
                    InnerTubeReleaseTypeParser.TYPE_EP -> "EP"
                    InnerTubeReleaseTypeParser.TYPE_ALBUM -> "Album"
                    else -> if (EP_TITLE_REGEX.containsMatchIn(album.title)) "EP" else "Album"
                }
            val artwork = album.thumbnail?.takeIf { it.startsWith("https://", ignoreCase = true) }
            val sourceUrl =
                album.playlistId?.let { "https://music.youtube.com/playlist?list=$it" }
                    ?: "https://music.youtube.com/browse/${album.id}"
            JSONObject().apply {
                put("albumId", album.id)
                put("title", album.title.trim())
                put("releaseType", displayType)
                put("artists", JSONArray(album.artists.map { it.name.trim() }.filter { it.isNotEmpty() }))
                album.year?.let { put("year", it.toString()) }
                artwork?.let { put("artworkUrl", it) }
                put("sourceUrl", sourceUrl)
            }
        }
    }

    /**
     * Ranks Songs, verified Artists, and Albums/EPs into a single unified stream
     * ordered by query match quality, returning `(sortedSongs, mixedItemsJson)`.
     */
    fun buildUnifiedSearchPayload(
        query: String,
        songResults: List<JSONObject>,
        artistResults: List<JSONObject>,
        albumResults: List<JSONObject>,
        limit: Int,
    ): Pair<List<JSONObject>, List<JSONObject>> {
        val songMap = LinkedHashMap<String, JSONObject>(songResults.size)
        val parsedSongs =
            songResults.mapNotNull { obj ->
                val title = obj.optString("title").trim()
                if (title.isEmpty()) return@mapNotNull null
                val artists = jsonStringList(obj.optJSONArray("artists"))
                val result =
                    MusicSearchResult(
                        providerId = obj.optString("providerId").takeIf { it.isNotBlank() },
                        provider = MusicProvider.YOUTUBE_MUSIC,
                        title = title,
                        artists = artists,
                        album = obj.optString("album").takeIf { it.isNotBlank() },
                        durationMs = if (obj.has("durationMs")) obj.optLong("durationMs") else null,
                        artworkUrl = obj.optString("artworkUrl").takeIf { it.isNotBlank() },
                        sourceUrl = obj.optString("sourceUrl").takeIf { it.isNotBlank() },
                        playability = TrackPlayability.PLAYABLE,
                    )
                val key = MusicSearchFeedItem.Song(result).stableKey
                if (songMap.containsKey(key)) return@mapNotNull null
                songMap[key] = obj
                result
            }
        val artistMap = LinkedHashMap<String, JSONObject>(artistResults.size)
        val parsedArtists =
            artistResults.mapNotNull { obj ->
                val id = obj.optString("artistId").trim()
                val name = obj.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                val artist =
                    MusicSearchArtist(
                        artistId = id,
                        name = name,
                        description = obj.optString("description").takeIf { it.isNotBlank() },
                        artworkUrl = obj.optString("artworkUrl").takeIf { it.isNotBlank() },
                    )
                artistMap[MusicSearchFeedItem.Artist(artist).stableKey] = obj
                artist
            }
        val albumMap = LinkedHashMap<String, JSONObject>(albumResults.size)
        val parsedAlbums =
            albumResults.mapNotNull { obj ->
                val id = obj.optString("albumId").trim()
                val title = obj.optString("title").trim()
                if (id.isEmpty() || title.isEmpty()) return@mapNotNull null
                val album =
                    MusicSearchAlbum(
                        albumId = id,
                        title = title,
                        releaseType = obj.optString("releaseType").ifBlank { "Album" },
                        artists = jsonStringList(obj.optJSONArray("artists")),
                        year = obj.optString("year").takeIf { it.isNotBlank() },
                        artworkUrl = obj.optString("artworkUrl").takeIf { it.isNotBlank() },
                    )
                albumMap[MusicSearchFeedItem.Album(album).stableKey] = obj
                album
            }

        val ranked = SearchResultRanker.rankMixedItems(query, parsedSongs, parsedArtists, parsedAlbums)
        val sortedSongs =
            ranked
                .asSequence()
                .filterIsInstance<MusicSearchFeedItem.Song>()
                .mapNotNull { songMap[it.stableKey] }
                .take(limit.coerceAtLeast(0))
                .toList()
        val keptSongKeys =
            ranked
                .asSequence()
                .filterIsInstance<MusicSearchFeedItem.Song>()
                .take(limit.coerceAtLeast(0))
                .map { it.stableKey }
                .toSet()

        val mixedItemsJson =
            ranked.mapNotNull { item ->
                when (item) {
                    is MusicSearchFeedItem.Artist ->
                        artistMap[item.stableKey]?.let { JSONObject(it.toString()).put("kind", "artist") }
                    is MusicSearchFeedItem.Album ->
                        albumMap[item.stableKey]?.let { JSONObject(it.toString()).put("kind", "album") }
                    is MusicSearchFeedItem.Song ->
                        if (item.stableKey in keptSongKeys) {
                            songMap[item.stableKey]?.let { JSONObject(it.toString()).put("kind", "song") }
                        } else {
                            null
                        }
                }
            }
        return sortedSongs to mixedItemsJson
    }

    internal fun isVerifiedArtistCandidate(
        candidate: VerifiedArtistCandidate,
        query: String,
    ): Boolean {
        val browseId = candidate.id.trim()
        val name = candidate.name.trim()
        if (browseId.isEmpty() || !browseId.startsWith(ARTIST_ID_PREFIX) || name.isEmpty()) return false
        if (name.equals(VARIOUS_ARTISTS, ignoreCase = true)) return false
        val validPageType = candidate.pageType == PAGE_TYPE_ARTIST || candidate.pageType == PAGE_TYPE_LIBRARY_ARTIST
        if (!validPageType || hasUnrequestedGimmickMarker(name, query)) return false
        return hasVerifiedAudienceOrSubscribers(candidate, query)
    }

    internal fun formatArtistDescription(rawSubtitle: String?): String? {
        val raw = rawSubtitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts =
            raw
                .split(*BULLET_SEPARATORS)
                .map { it.replace('\u00A0', ' ').replace(WHITESPACE_REGEX, " ").trim() }
                .filter { it.isNotEmpty() && !it.equals("Artist", ignoreCase = true) }
        val chosen = parts.firstOrNull() ?: return null
        return chosen.replace(Regex("\\bmonthly audience\\b", RegexOption.IGNORE_CASE), "monthly listeners")
    }

    private fun hasUnrequestedGimmickMarker(
        candidateName: String,
        query: String,
    ): Boolean {
        val nameFull = SearchResultRanker.normalizeFull(candidateName)
        val queryFull = SearchResultRanker.normalizeFull(query)
        val lowerName = candidateName.lowercase(Locale.ROOT)
        val lowerQuery = query.lowercase(Locale.ROOT)
        return GIMMICK_MARKERS.any { marker ->
            val inName =
                SearchResultRanker.containsWholePhrase(nameFull, marker) ||
                    (marker.length >= "fanpage".length && marker in lowerName)
            val inQuery =
                SearchResultRanker.containsWholePhrase(queryFull, marker) ||
                    (marker.length >= "fanpage".length && marker in lowerQuery)
            inName && !inQuery
        }
    }

    private fun hasVerifiedAudienceOrSubscribers(
        candidate: VerifiedArtistCandidate,
        query: String,
    ): Boolean {
        val subtitle = candidate.subtitle?.trim().orEmpty()
        if (MONTHLY_REGEX.containsMatchIn(subtitle)) return true
        val subscriberCount = parseSubscriberCount(subtitle) ?: return false
        val exactNameMatch = SearchResultRanker.normalizeBase(candidate.name) == SearchResultRanker.normalizeBase(query)
        return subscriberCount >= MIN_LEGACY_VERIFIED_SUBSCRIBERS && exactNameMatch
    }

    internal fun parseSubscriberCount(subtitle: String): Long? {
        val match = SUBSCRIBER_COUNT_REGEX.find(subtitle.replace('\u00A0', ' ')) ?: return null
        val rawNumber = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        val multiplier =
            when (unit) {
                "k" -> MULTIPLIER_K
                "lakh", "lakhs" -> MULTIPLIER_LAKH
                "m" -> MULTIPLIER_M
                "crore", "crores" -> MULTIPLIER_CRORE
                "b" -> MULTIPLIER_B
                else -> 1.0
            }
        return (rawNumber * multiplier).toLong()
    }

    private fun matchesArtistQuery(
        candidateTitle: String,
        query: String,
    ): Boolean {
        val normCandidate = SearchResultRanker.normalizeBase(candidateTitle)
        val normQuery = SearchResultRanker.normalizeBase(query)
        if (normCandidate.isEmpty() || normQuery.isEmpty()) return false
        if (normCandidate == normQuery || normQuery in normCandidate) return true
        if (normCandidate.length >= MIN_PARTIAL_NAME_LENGTH &&
            SearchResultRanker.containsWholePhrase(normQuery, normCandidate)
        ) {
            return true
        }
        val qTokens = SearchResultRanker.tokenize(normQuery)
        val cTokens = SearchResultRanker.tokenize(normCandidate)
        return qTokens.isNotEmpty() &&
            (qTokens.all { it in cTokens } || (cTokens.isNotEmpty() && cTokens.all { it in qTokens }))
    }

    private fun visitArtistSearch(
        element: JsonElement,
        out: MutableList<VerifiedArtistCandidate>,
        seenIds: MutableSet<String>,
    ) {
        when (element) {
            is JsonObject -> {
                (element["musicCardShelfRenderer"] as? JsonObject)?.let { renderer ->
                    buildArtistCandidate(
                        endpointObj = renderer["onTap"] as? JsonObject,
                        titleRuns = (renderer["title"] as? JsonObject)?.get("runs") as? JsonArray,
                        subtitleRuns = (renderer["subtitle"] as? JsonObject)?.get("runs") as? JsonArray,
                        thumbnailContainer = renderer["thumbnail"] as? JsonObject,
                    )?.let { if (seenIds.add(it.id)) out.add(it) }
                }
                (element["musicResponsiveListItemRenderer"] as? JsonObject)?.let { renderer ->
                    val flex = renderer["flexColumns"] as? JsonArray
                    buildArtistCandidate(
                        endpointObj = renderer["navigationEndpoint"] as? JsonObject,
                        titleRuns = flexColumnRuns(flex?.getOrNull(0)),
                        subtitleRuns = flexColumnRuns(flex?.getOrNull(1)),
                        thumbnailContainer = renderer["thumbnail"] as? JsonObject,
                    )?.let { if (seenIds.add(it.id)) out.add(it) }
                }
                for (value in element.values) {
                    visitArtistSearch(value, out, seenIds)
                }
            }
            is JsonArray -> element.forEach { visitArtistSearch(it, out, seenIds) }
            else -> Unit
        }
    }

    private fun buildArtistCandidate(
        endpointObj: JsonObject?,
        titleRuns: JsonArray?,
        subtitleRuns: JsonArray?,
        thumbnailContainer: JsonObject?,
    ): VerifiedArtistCandidate? {
        val browse = endpointObj?.get("browseEndpoint") as? JsonObject ?: return null
        val browseId = (browse["browseId"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
        val configs = browse["browseEndpointContextSupportedConfigs"] as? JsonObject
        val musicConfig = configs?.get("browseEndpointContextMusicConfig") as? JsonObject
        val pageType = (musicConfig?.get("pageType") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val title = joinRunsText(titleRuns)?.takeIf { it.isNotEmpty() } ?: return null
        val subtitle = joinRunsText(subtitleRuns)?.takeIf { it.isNotEmpty() }
        val musicThumb = (thumbnailContainer?.get("musicThumbnailRenderer") as? JsonObject) ?: thumbnailContainer
        val thumbnails = (musicThumb?.get("thumbnail") as? JsonObject)?.get("thumbnails") as? JsonArray
        val thumbUrl =
            thumbnails
                ?.asSequence()
                ?.mapNotNull { it as? JsonObject }
                ?.maxByOrNull { (it["width"] as? JsonPrimitive)?.intOrNull ?: 0 }
                ?.let { (it["url"] as? JsonPrimitive)?.contentOrNull?.trim() }
                ?.takeIf { it.isNotEmpty() }
        return VerifiedArtistCandidate(
            id = browseId,
            name = title,
            pageType = pageType,
            subtitle = subtitle,
            thumbnailUrl = thumbUrl,
        )
    }

    private fun flexColumnRuns(element: JsonElement?): JsonArray? {
        val renderer = (element as? JsonObject)?.get("musicResponsiveListItemFlexColumnRenderer") as? JsonObject
        return (renderer?.get("text") as? JsonObject)?.get("runs") as? JsonArray
    }

    private fun joinRunsText(runs: JsonArray?): String? =
        runs
            ?.asSequence()
            ?.mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull }
            ?.joinToString("")
            ?.trim()

    private fun jsonStringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val entry = array.opt(i)
                val name =
                    when (entry) {
                        is JSONObject -> entry.optString("name").trim()
                        else -> array.optString(i).trim()
                    }
                if (name.isNotEmpty()) add(name)
            }
        }
    }
}
