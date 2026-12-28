package com.greenbugx.ansimuz.music.monochrome

import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.core.network.BackendHttpException
import io.ktor.http.URLBuilder
import io.ktor.http.takeFrom
import org.json.JSONArray
import org.json.JSONObject

/**
 * One Monochrome radio recommendation. [monochromeId] is Monochrome's own
 * identity (`x:...`) and is never treated as a YouTube `videoId`.
 */
data class MonochromeTrack(
    val monochromeId: String,
    val title: String,
    val artistNames: List<String>,
    val albumTitle: String?,
    val durationMs: Long?,
    val isrc: String?,
    val artworkUrl: String?,
    val releaseDate: String?,
    val explicit: Boolean,
    val playable: Boolean,
) {
    override fun toString(): String =
        "MonochromeTrack(id=$monochromeId, title=$title, artists=${artistNames.joinToString(", ")})"
}

/**
 * One Monochrome album recommendation. The tested response can carry a
 * [trackCount] with an empty `tracks` array, so the track list is never assumed.
 */
data class MonochromeAlbum(
    val monochromeId: String,
    val title: String,
    val artistNames: List<String>,
    val artworkUrl: String?,
    val trackCount: Int?,
    val releaseDate: String?,
    val releaseType: String?,
)

/**
 * Full release contents fetched lazily from `/catalog/releases/{id}` only when
 * a listener opens a Monochrome album card. Tracks keep Monochrome identities
 * until the Android catalog backend resolves playable YouTube Music songs.
 */
data class MonochromeRelease(
    val monochromeId: String,
    val title: String,
    val artistNames: List<String>,
    val artworkUrl: String?,
    val trackCount: Int?,
    val releaseDate: String?,
    val releaseType: String?,
    val tracks: List<MonochromeTrack>,
)

/**
 * One `/catalog/search` response. [albums] is release metadata for Home mood
 * tabs; [trackSeeds] are verified Monochrome `x:` track ids used only as
 * bounded discovery seed candidates, never exposed as songs to the UI.
 */
data class MonochromeCatalogSearchResult(
    val albums: List<MonochromeAlbum>,
    val trackSeeds: List<String>,
    val tracks: List<MonochromeTrack> = emptyList(),
)

/**
 * Project-owned read-only interface for Monochrome discovery. Screens,
 * repositories, and the catalog backend depend on this contract rather than on
 * Monochrome DTOs or transport details.
 */
interface MonochromeDiscoveryDataSource {
    suspend fun radio(
        seedIds: List<String>,
        limit: Int,
    ): List<MonochromeTrack>

    suspend fun albums(
        seedIds: List<String>,
        limit: Int,
    ): List<MonochromeAlbum>

    /**
     * Catalog search for Home mood tabs. Returns release metadata only;
     * tracks are intentionally ignored so album songs are never preloaded.
     */
    suspend fun catalogSearch(
        query: String,
        limit: Int,
    ): List<MonochromeAlbum>

    /**
     * Same catalog search endpoint, also returning verified track ids that the
     * Home feed may use as bounded album-discovery fallback seeds.
     */
    suspend fun catalogSearchResult(
        query: String,
        limit: Int,
    ): MonochromeCatalogSearchResult

    /** Fetches a release with its track list only when an album is opened. */
    suspend fun release(releaseId: String): MonochromeRelease?
}

/**
 * Read-only adapter for Monochrome's discovery service.
 *
 * Request rules:
 * - The verified working call uses a single `ids` value. The multi-id
 *   separator is not documented, so this client sends exactly one seed per
 *   request and the caller bounds the number of calls per feed generation.
 * - Query parameters are built with a URL builder, never string concatenation.
 * - Radio and album requests are independent and bounded.
 */
class MonochromeDiscovery(
    private val http: BackendHttp,
) : MonochromeDiscoveryDataSource {
    override suspend fun radio(
        seedIds: List<String>,
        limit: Int,
    ): List<MonochromeTrack> {
        val seed = seedIds.firstOrNull { isValidSeed(it) } ?: return emptyList()
        val url = buildUrl(RADIO_PATH, seed, limit)
        val body =
            http.singleFlight("monochrome:radio:$seed:$limit") {
                http.getText(url, SERVICE, DEFAULT_HEADERS)
            }
        return parseRadio(body)
    }

    override suspend fun albums(
        seedIds: List<String>,
        limit: Int,
    ): List<MonochromeAlbum> {
        val seed = seedIds.firstOrNull { isValidSeed(it) } ?: return emptyList()
        val url = buildUrl(ALBUMS_PATH, seed, limit)
        val body =
            http.singleFlight("monochrome:albums:$seed:$limit") {
                http.getText(url, SERVICE, DEFAULT_HEADERS)
            }
        return parseAlbums(body)
    }

    override suspend fun catalogSearch(
        query: String,
        limit: Int,
    ): List<MonochromeAlbum> = catalogSearchResult(query, limit).albums

    override suspend fun catalogSearchResult(
        query: String,
        limit: Int,
    ): MonochromeCatalogSearchResult {
        val clean = query.trim()
        if (clean.isEmpty() || clean.length > MAX_QUERY_LENGTH) {
            return MonochromeCatalogSearchResult(emptyList(), emptyList())
        }
        val boundedLimit = limit.coerceIn(1, MAX_LIMIT)
        val url = catalogSearchUrl(clean, boundedLimit)
        val body =
            http.singleFlight("monochrome:catalog:$clean:$boundedLimit") {
                http.getText(url, SERVICE, DEFAULT_HEADERS)
            }
        return MonochromeCatalogSearchResult(
            albums = parseCatalogSearch(body).take(boundedLimit),
            trackSeeds = parseCatalogTrackSeeds(body).take(MAX_CATALOG_SEED_CANDIDATES),
            tracks = parseCatalogTracks(body).take(MAX_CATALOG_SEARCH_TRACKS),
        )
    }

    override suspend fun release(releaseId: String): MonochromeRelease? {
        val clean = releaseId.trim()
        if (!isValidSeed(clean)) return null
        val url = releaseUrl(clean)
        val body =
            http.singleFlight("monochrome:release:$clean") {
                http.getText(url, SERVICE, DEFAULT_HEADERS)
            }
        return parseRelease(body)
    }

    private fun buildUrl(
        path: String,
        seedId: String,
        limit: Int,
    ): String {
        val boundedLimit = limit.coerceIn(1, MAX_LIMIT)
        return URLBuilder()
            .apply {
                takeFrom(BASE_URL + path)
                parameters.append("ids", seedId)
                parameters.append("limit", boundedLimit.toString())
            }.buildString()
    }

    companion object {
        const val BASE_URL = "https://conductor.monochrome.st"
        const val RADIO_PATH = "/v2/discover/radio"
        const val ALBUMS_PATH = "/v2/discover/albums"
        const val CATALOG_SEARCH_PATH = "/catalog/search"
        const val CATALOG_RELEASES_PATH = "/catalog/releases"
        const val DEFAULT_RADIO_LIMIT = 20
        const val DEFAULT_ALBUMS_LIMIT = 10
        const val MAX_LIMIT = 50
        const val MAX_QUERY_LENGTH = 100
        const val MAX_CATALOG_SEED_CANDIDATES = 4

        /** Verified live cap: `/catalog/search` returns at most 25 songs per request. */
        const val MAX_CATALOG_SEARCH_TRACKS = 25
        const val DEFAULT_CATALOG_SEARCH_LIMIT = 25
        const val MAX_RELEASE_TRACKS = 100

        private const val SERVICE = "monochrome"
        private val DEFAULT_HEADERS =
            mapOf(
                "Accept" to "application/json",
                "User-Agent" to "ANSImuz/1.0",
            )

        /** Monochrome content ids are opaque `x:` handles; anything else is not a seed. */
        fun isValidSeed(value: String?): Boolean {
            val clean = value?.trim() ?: return false
            return clean.length in 4..200 &&
                clean.startsWith("x:") &&
                clean.none { it.code <= 0x20 || it.code == 0x7F || it == '/' || it == '?' || it == '#' }
        }

        fun parseRadio(raw: String): List<MonochromeTrack> {
            val root = parseObject(raw) ?: return emptyList()
            val tracks = root.optJSONArray("tracks") ?: return emptyList()
            return parseTrackArray(tracks, fallbackArtworkUrl = null)
        }

        fun parseAlbums(raw: String): List<MonochromeAlbum> {
            val root = parseObject(raw) ?: return emptyList()
            val albums = root.optJSONArray("albums") ?: return emptyList()
            return parseAlbumArray(albums)
        }

        /**
         * Parses `releases` from `/catalog/search`. `tracks` and `topResults`
         * are deliberately ignored here so album songs are fetched lazily only
         * after the listener opens an album.
         */
        fun parseCatalogSearch(raw: String): List<MonochromeAlbum> {
            val root = parseObject(raw) ?: return emptyList()
            val releases = root.optJSONArray("releases") ?: return emptyList()
            return parseAlbumArray(releases)
        }

        /**
         * Parses only opaque `x:` track ids from `/catalog/search` for bounded
         * album discovery fallback seeding. No track metadata is exposed.
         */
        fun parseCatalogTrackSeeds(raw: String): List<String> {
            val root = parseObject(raw) ?: return emptyList()
            val tracks = root.optJSONArray("tracks") ?: return emptyList()
            val seeds = ArrayList<String>(tracks.length())
            for (i in 0 until tracks.length()) {
                val item = tracks.optJSONObject(i) ?: continue
                val id =
                    item.optString("trackId").trim().ifEmpty {
                        item.optString("id").trim()
                    }
                if (!isValidSeed(id)) continue
                val playable = if (item.has("playable")) item.optBoolean("playable") else true
                if (!playable) continue
                if (id !in seeds) seeds.add(id)
            }
            return seeds
        }

        /**
         * Parses playable `/catalog/search` tracks with metadata so a recent
         * YouTube video can be mapped through a validated lookup to a
         * Monochrome seed without guessing. Never exposed as Home feed songs.
         */
        fun parseCatalogTracks(raw: String): List<MonochromeTrack> {
            val root = parseObject(raw) ?: return emptyList()
            val tracks = root.optJSONArray("tracks") ?: return emptyList()
            return parseTrackArray(tracks, fallbackArtworkUrl = null)
        }

        /**
         * Parses the verified `/catalog/releases/{id}` detail response, which
         * includes the release's ordered track list. Only called lazily when a
         * listener opens a Monochrome album.
         */
        fun parseRelease(raw: String): MonochromeRelease? {
            val root = parseObject(raw) ?: return null
            val id =
                root.optString("id").trim().ifEmpty {
                    root.optString("releaseId").trim()
                }
            val title = root.optString("title").trim()
            if (!isValidSeed(id) || title.isEmpty()) return null
            val artwork = readHttpsUrl(root, "artwork")
            val tracks =
                root
                    .optJSONArray("tracks")
                    ?.let { parseTrackArray(it, fallbackArtworkUrl = artwork) }
                    .orEmpty()
            return MonochromeRelease(
                monochromeId = id,
                title = title,
                artistNames = readArtistNames(root),
                artworkUrl = artwork,
                trackCount = readPositiveLong(root, "trackCount")?.toInt(),
                releaseDate = root.optString("releaseDate").trim().takeIf { it.isNotEmpty() },
                releaseType = root.optString("releaseType").trim().takeIf { it.isNotEmpty() },
                tracks = tracks,
            )
        }

        /**
         * Builds the verified `/catalog/search?q=<query>&limit=<n>` URL. The
         * live endpoint honors `limit` (default 8; the server caps songs at 25
         * per response) and ignores paging parameters, so one bounded request
         * fills a whole Home mood tab.
         */
        fun catalogSearchUrl(
            query: String,
            limit: Int,
        ): String =
            URLBuilder()
                .apply {
                    takeFrom(BASE_URL + CATALOG_SEARCH_PATH)
                    parameters.append("q", query)
                    parameters.append("limit", limit.coerceIn(1, MAX_LIMIT).toString())
                }.buildString()

        /** Builds the verified `/catalog/releases/<url-encoded id>` URL. */
        fun releaseUrl(releaseId: String): String =
            BASE_URL + CATALOG_RELEASES_PATH + "/" + encodePathSegment(releaseId.trim())

        private fun encodePathSegment(value: String): String =
            buildString {
                for (ch in value) {
                    if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.' || ch == '~' || ch == ':') {
                        append(ch)
                    } else {
                        for (byte in ch.toString().toByteArray(Charsets.UTF_8)) {
                            append('%')
                            append(String.format("%02X", byte.toInt() and 0xFF))
                        }
                    }
                }
            }

        private fun parseTrackArray(
            tracks: JSONArray,
            fallbackArtworkUrl: String?,
        ): List<MonochromeTrack> {
            val result = ArrayList<MonochromeTrack>(tracks.length())
            for (i in 0 until tracks.length()) {
                val item = tracks.optJSONObject(i) ?: continue
                val id =
                    item.optString("trackId").trim().ifEmpty {
                        item.optString("id").trim()
                    }
                val title = item.optString("title").trim()
                if (!isValidSeed(id) || title.isEmpty()) continue
                val playable = if (item.has("playable")) item.optBoolean("playable") else true
                if (!playable) continue
                result.add(
                    MonochromeTrack(
                        monochromeId = id,
                        title = title,
                        artistNames = readArtistNames(item),
                        albumTitle = item.optString("albumTitle").trim().takeIf { it.isNotEmpty() },
                        durationMs = readPositiveLong(item, "duration"),
                        isrc = item.optString("isrc").trim().takeIf { it.isNotEmpty() },
                        artworkUrl = readHttpsUrl(item, "artwork") ?: fallbackArtworkUrl,
                        releaseDate = item.optString("releaseDate").trim().takeIf { it.isNotEmpty() },
                        explicit = item.optBoolean("explicit", false),
                        playable = true,
                    ),
                )
            }
            return result.distinctBy { it.monochromeId }.take(MAX_RELEASE_TRACKS)
        }

        private fun parseAlbumArray(array: JSONArray): List<MonochromeAlbum> {
            val result = ArrayList<MonochromeAlbum>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id =
                    item.optString("id").trim().ifEmpty {
                        item.optString("releaseId").trim()
                    }
                val title = item.optString("title").trim()
                if (!isValidSeed(id) || title.isEmpty()) continue
                result.add(
                    MonochromeAlbum(
                        monochromeId = id,
                        title = title,
                        artistNames = readArtistNames(item),
                        artworkUrl = readHttpsUrl(item, "artwork"),
                        trackCount = readPositiveLong(item, "trackCount")?.toInt(),
                        releaseDate = item.optString("releaseDate").trim().takeIf { it.isNotEmpty() },
                        releaseType = item.optString("releaseType").trim().takeIf { it.isNotEmpty() },
                    ),
                )
            }
            return result.distinctBy { it.monochromeId }
        }

        private fun parseObject(raw: String): JSONObject? =
            try {
                if (raw.isBlank()) null else JSONObject(raw)
            } catch (_: Exception) {
                null
            }

        private fun readArtistNames(item: JSONObject): List<String> {
            val fromNames = readArtistNamesFrom(item.optJSONArray("artistNames"))
            if (fromNames.isNotEmpty()) return fromNames
            return readArtistNamesFrom(item.optJSONArray("artists"))
        }

        private fun readArtistNamesFrom(array: JSONArray?): List<String> {
            if (array == null) return emptyList()
            val names = ArrayList<String>(array.length())
            for (i in 0 until array.length()) {
                val name =
                    when (val value = array.opt(i)) {
                        is String -> value.trim()
                        is JSONObject ->
                            value
                                .optString("name")
                                .ifEmpty {
                                    value.optString("displayName")
                                }.trim()
                        else -> ""
                    }
                if (name.isNotEmpty()) names.add(name)
            }
            return names.distinct()
        }

        private fun readPositiveLong(
            item: JSONObject,
            key: String,
        ): Long? {
            if (!item.has(key) || item.isNull(key)) return null
            return item.optLong(key).takeIf { it > 0L }
        }

        private fun readHttpsUrl(
            item: JSONObject,
            key: String,
        ): String? = item.optString(key).trim().takeIf { it.startsWith("https://", ignoreCase = true) }
    }
}

/** Maps a scheduler failure into the caller-facing Monochrome error kind. */
fun BackendHttpException.isRateLimited(): Boolean = kind == BackendHttpException.Kind.RATE_LIMITED
