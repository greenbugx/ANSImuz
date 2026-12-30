package com.greenbugx.ansimuz.music.catalog

import com.greenbugx.ansimuz.music.ArtistNameSupport
import com.greenbugx.ansimuz.music.identity.TrackMatcher
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import com.metrolist.innertubex.pages.AlbumItem
import com.metrolist.innertubex.pages.ArtistRef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Parsed album search results together with raw YouTube Music release types keyed by album id. */
internal data class ParsedAlbumSearchPage(
    val items: List<AlbumItem>,
    val releaseTypes: Map<String, String>,
)

/**
 * Extracts normalized YouTube Music release types (`"SINGLE"`, `"EP"`, `"ALBUM"`)
 * and structured [AlbumItem] search candidates from raw InnerTube WebRemix JSON
 * without issuing additional network requests.
 */
internal object InnerTubeReleaseTypeParser {
    const val TYPE_SINGLE = "SINGLE"
    const val TYPE_EP = "EP"
    const val TYPE_ALBUM = "ALBUM"

    private val TYPE_SEPARATORS = setOf("•", "·", "|")
    private val COLLAB_SPLITTER_REGEX = Regex("""\s+(?:&|and|x)\s+""", RegexOption.IGNORE_CASE)
    private val YEAR_REGEX = Regex("""^(19|20)\d{2}$""")
    private const val EXPLICIT_BADGE_TYPE = "MUSIC_EXPLICIT_BADGE"
    private const val ARTIST_PAGE_TYPE = "MUSIC_PAGE_TYPE_ARTIST"

    fun extractAlbumReleaseTypes(root: JsonObject): Map<String, String> {
        val types = LinkedHashMap<String, String>()
        visitReleaseTypes(root, types)
        return types
    }

    fun parseAlbumSearchPage(root: JsonObject): ParsedAlbumSearchPage {
        val items = ArrayList<AlbumItem>()
        val types = LinkedHashMap<String, String>()
        val seenIds = HashSet<String>()
        visitSearchAlbums(root, items, types, seenIds)
        return ParsedAlbumSearchPage(items = items, releaseTypes = types)
    }

    fun selectBestMatch(
        album: MonochromeAlbum,
        candidates: List<AlbumItem>,
        releaseTypes: Map<String, String>,
    ): AlbumItem? {
        val normalizedTitle = TrackMatcher.normalized(album.title)
        if (normalizedTitle.isEmpty()) return null
        val normalizedAlbumArtists = normalizeArtistSet(album.artistNames)
        val desiredType =
            album.releaseType
                ?.trim()
                ?.uppercase()
                ?.takeIf { it.isNotEmpty() }

        val compatible =
            candidates.filter { candidate ->
                val candidateType = releaseTypes[candidate.id]
                candidateType != TYPE_SINGLE &&
                    TrackMatcher.normalized(candidate.title) == normalizedTitle &&
                    artistsCompatible(normalizedAlbumArtists, candidate.artists.map { it.name })
            }
        if (compatible.isEmpty()) return null
        if (desiredType != null) {
            compatible.firstOrNull { releaseTypes[it.id] == desiredType }?.let { return it }
        }
        return compatible.first()
    }

    private fun artistsCompatible(
        expectedArtists: Set<String>,
        candidateRawArtists: List<String>,
    ): Boolean {
        if (expectedArtists.isEmpty() || candidateRawArtists.isEmpty()) return true
        val candidateArtists = normalizeArtistSet(candidateRawArtists)
        if (candidateArtists.isEmpty()) return true
        return expectedArtists.any { it in candidateArtists }
    }

    private fun normalizeArtistSet(names: List<String>): Set<String> =
        buildSet {
            for (raw in names) {
                val full = TrackMatcher.normalized(raw)
                if (full.isNotEmpty()) add(full)
                for (part in ArtistNameSupport.splitArtistNames(raw)) {
                    for (subPart in COLLAB_SPLITTER_REGEX.split(part)) {
                        val normPart = TrackMatcher.normalized(subPart)
                        if (normPart.isNotEmpty()) add(normPart)
                    }
                }
            }
        }

    private fun visitReleaseTypes(
        element: JsonElement,
        out: MutableMap<String, String>,
    ) {
        when (element) {
            is JsonObject -> {
                (element["musicTwoRowItemRenderer"] as? JsonObject)
                    ?.let { parseSubtitleType(it, "navigationEndpoint", out) }
                (element["musicResponsiveListItemRenderer"] as? JsonObject)
                    ?.let { parseResponsiveRowType(it, out) }
                (element["musicCardShelfRenderer"] as? JsonObject)
                    ?.let { parseSubtitleType(it, "onTap", out) }
                for (value in element.values) {
                    visitReleaseTypes(value, out)
                }
            }
            is JsonArray -> element.forEach { visitReleaseTypes(it, out) }
            else -> Unit
        }
    }

    private fun visitSearchAlbums(
        element: JsonElement,
        outItems: MutableList<AlbumItem>,
        outTypes: MutableMap<String, String>,
        seenIds: MutableSet<String>,
    ) {
        when (element) {
            is JsonObject -> {
                (element["musicCardShelfRenderer"] as? JsonObject)?.let { renderer ->
                    parseCardShelfAlbum(renderer, outTypes)?.let { item ->
                        if (seenIds.add(item.id)) outItems.add(item)
                    }
                }
                (element["musicResponsiveListItemRenderer"] as? JsonObject)?.let { renderer ->
                    parseResponsiveAlbum(renderer, outTypes)?.let { item ->
                        if (seenIds.add(item.id)) outItems.add(item)
                    }
                }
                for (value in element.values) {
                    visitSearchAlbums(value, outItems, outTypes, seenIds)
                }
            }
            is JsonArray -> element.forEach { visitSearchAlbums(it, outItems, outTypes, seenIds) }
            else -> Unit
        }
    }

    private fun parseCardShelfAlbum(
        renderer: JsonObject,
        outTypes: MutableMap<String, String>,
    ): AlbumItem? {
        val browseId =
            browseIdOf(renderer["onTap"] as? JsonObject)
                ?: titleBrowseId(renderer)
                ?: return null
        val titleRuns = (renderer["title"] as? JsonObject)?.get("runs") as? JsonArray
        val title = joinRunsText(titleRuns)?.takeIf { it.isNotEmpty() } ?: return null
        val subtitleRuns = (renderer["subtitle"] as? JsonObject)?.get("runs") as? JsonArray
        if (subtitleRuns != null) {
            parseLeadingType(subtitleRuns)?.let { outTypes.putIfAbsent(browseId, it) }
        }
        val (artists, year) = extractArtistsAndYear(subtitleRuns)
        val thumb = extractThumbnailUrl(renderer["thumbnail"] as? JsonObject) ?: ""
        return AlbumItem(
            id = browseId,
            title = title,
            thumbnail = thumb,
            artists = artists,
            year = year,
            playlistId = extractPlaylistId(renderer),
            explicit = hasExplicitBadge(renderer),
        )
    }

    private fun parseResponsiveAlbum(
        renderer: JsonObject,
        outTypes: MutableMap<String, String>,
    ): AlbumItem? {
        val browseId =
            browseIdOf(renderer["navigationEndpoint"] as? JsonObject)
                ?: titleBrowseId(renderer)
                ?: return null
        val flexColumns = renderer["flexColumns"] as? JsonArray ?: return null
        val titleRuns = flexColumnRuns(flexColumns.getOrNull(0))
        val title = joinRunsText(titleRuns)?.takeIf { it.isNotEmpty() } ?: return null
        val subtitleRuns = flexColumnRuns(flexColumns.getOrNull(1))
        if (subtitleRuns != null) {
            parseLeadingType(subtitleRuns)?.let { outTypes.putIfAbsent(browseId, it) }
        }
        val (artists, year) = extractArtistsAndYear(subtitleRuns)
        val thumb = extractThumbnailUrl(renderer["thumbnail"] as? JsonObject) ?: ""
        return AlbumItem(
            id = browseId,
            title = title,
            thumbnail = thumb,
            artists = artists,
            year = year,
            playlistId = extractPlaylistId(renderer),
            explicit = hasExplicitBadge(renderer),
        )
    }

    private fun parseSubtitleType(
        renderer: JsonObject,
        endpointKey: String,
        out: MutableMap<String, String>,
    ) {
        val browseId =
            browseIdOf(renderer[endpointKey] as? JsonObject)
                ?: titleBrowseId(renderer)
                ?: return
        val runs = (renderer["subtitle"] as? JsonObject)?.get("runs") as? JsonArray ?: return
        parseLeadingType(runs)?.let { type -> out.putIfAbsent(browseId, type) }
    }

    private fun parseResponsiveRowType(
        renderer: JsonObject,
        out: MutableMap<String, String>,
    ) {
        val browseId =
            browseIdOf(renderer["navigationEndpoint"] as? JsonObject)
                ?: titleBrowseId(renderer)
                ?: return
        val flexColumns = renderer["flexColumns"] as? JsonArray ?: return
        val type =
            flexColumns
                .drop(1)
                .asSequence()
                .mapNotNull { column ->
                    val colRenderer =
                        (column as? JsonObject)?.get("musicResponsiveListItemFlexColumnRenderer") as? JsonObject
                    val runs = (colRenderer?.get("text") as? JsonObject)?.get("runs") as? JsonArray
                    runs?.let(::parseLeadingType)
                }.firstOrNull()
        type?.let { out.putIfAbsent(browseId, it) }
    }

    private fun extractArtistsAndYear(runs: JsonArray?): Pair<List<ArtistRef>, Int?> {
        if (runs == null) return emptyList<ArtistRef>() to null
        val artists = ArrayList<ArtistRef>()
        var year: Int? = null
        var skippedLeadingType = parseLeadingType(runs) == null
        val tokens =
            runs.asSequence().mapNotNull { item ->
                val runObj = item as? JsonObject ?: return@mapNotNull null
                val text = (runObj["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (text.isEmpty() || text in TYPE_SEPARATORS) return@mapNotNull null
                runObj to text
            }
        for ((runObj, text) in tokens) {
            when {
                !skippedLeadingType && normalizeTokenType(text) != null -> skippedLeadingType = true
                YEAR_REGEX.matches(text) -> year = text.toIntOrNull()
                else -> appendArtistRun(runObj, text, artists)
            }
        }
        return artists to year
    }

    private fun appendArtistRun(
        runObj: JsonObject,
        text: String,
        artists: MutableList<ArtistRef>,
    ) {
        val artistId = browseIdIfArtist(runObj["navigationEndpoint"] as? JsonObject)
        if (artistId != null) {
            artists.add(ArtistRef(name = text, id = artistId))
        } else if (!text.startsWith("views", ignoreCase = true) && artists.isEmpty()) {
            ArtistNameSupport.splitArtistNames(text).forEach { split ->
                if (split.isNotEmpty()) artists.add(ArtistRef(name = split, id = null))
            }
        }
    }

    private fun browseIdIfArtist(endpoint: JsonObject?): String? {
        val browse = endpoint?.get("browseEndpoint") as? JsonObject ?: return null
        val browseId = (browse["browseId"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
        val configs = browse["browseEndpointContextSupportedConfigs"] as? JsonObject
        val musicConfig = configs?.get("browseEndpointContextMusicConfig") as? JsonObject
        val pageType = (musicConfig?.get("pageType") as? JsonPrimitive)?.contentOrNull
        return if (pageType == ARTIST_PAGE_TYPE || browseId.startsWith("UC")) browseId else null
    }

    private fun extractThumbnailUrl(container: JsonObject?): String? {
        val musicThumb = (container?.get("musicThumbnailRenderer") as? JsonObject) ?: container
        val thumbnails = (musicThumb?.get("thumbnail") as? JsonObject)?.get("thumbnails") as? JsonArray ?: return null
        return thumbnails
            .asSequence()
            .mapNotNull { it as? JsonObject }
            .maxByOrNull { (it["width"] as? JsonPrimitive)?.intOrNull ?: 0 }
            ?.let { (it["url"] as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.takeIf { it.isNotEmpty() }
    }

    private fun extractPlaylistId(renderer: JsonObject): String? {
        val overlay = renderer["overlay"] as? JsonObject
        val overlayRenderer = overlay?.get("musicItemThumbnailOverlayRenderer") as? JsonObject
        val content = overlayRenderer?.get("content") as? JsonObject
        val playButton = content?.get("musicPlayButtonRenderer") as? JsonObject
        val playEndpoint = playButton?.get("playNavigationEndpoint") as? JsonObject
        val watchPlaylist = playEndpoint?.get("watchPlaylistEndpoint") as? JsonObject
        return (watchPlaylist?.get("playlistId") as? JsonPrimitive)?.contentOrNull?.trim()
    }

    private fun hasExplicitBadge(renderer: JsonObject): Boolean {
        val badges = renderer["badges"] as? JsonArray ?: return false
        return badges.any { entry ->
            val badge = (entry as? JsonObject)?.get("musicInlineBadgeRenderer") as? JsonObject
            val icon = (badge?.get("icon") as? JsonObject)?.get("iconType") as? JsonPrimitive
            icon?.contentOrNull == EXPLICIT_BADGE_TYPE
        }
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

    private fun titleBrowseId(renderer: JsonObject): String? {
        val runs = (renderer["title"] as? JsonObject)?.get("runs") as? JsonArray ?: return null
        return runs
            .asSequence()
            .mapNotNull { item -> browseIdOf((item as? JsonObject)?.get("navigationEndpoint") as? JsonObject) }
            .firstOrNull()
    }

    private fun browseIdOf(endpoint: JsonObject?): String? {
        val browse = endpoint?.get("browseEndpoint") as? JsonObject ?: return null
        return (browse["browseId"] as? JsonPrimitive)
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun parseLeadingType(runs: JsonArray): String? {
        val firstText =
            runs
                .asSequence()
                .mapNotNull { item ->
                    ((item as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull?.trim()
                }.firstOrNull { text ->
                    text.isNotEmpty() && !TYPE_SEPARATORS.contains(text)
                } ?: return null
        return normalizeTokenType(firstText.split('•', '·', '|', limit = 2).first().trim())
    }

    private fun normalizeTokenType(token: String): String? =
        when {
            token.equals("Single", ignoreCase = true) -> TYPE_SINGLE
            token.equals("EP", ignoreCase = true) -> TYPE_EP
            token.equals("Album", ignoreCase = true) -> TYPE_ALBUM
            token.equals("Compilation", ignoreCase = true) -> TYPE_ALBUM
            else -> null
        }
}
