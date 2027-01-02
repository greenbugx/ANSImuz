package com.greenbugx.ansimuz.music.catalog

import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.music.CatalogArtistRef
import com.greenbugx.ansimuz.music.SongAboutDetails
import com.greenbugx.ansimuz.music.identity.CatalogCandidate
import com.greenbugx.ansimuz.music.identity.TrackMatcher
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import com.greenbugx.ansimuz.music.monochrome.MonochromeTrack
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.pages.AlbumItem
import com.metrolist.innertubex.pages.ArtistItem
import com.metrolist.innertubex.pages.ArtistPage
import com.metrolist.innertubex.pages.BrowseLink
import com.metrolist.innertubex.pages.BrowsePage
import com.metrolist.innertubex.pages.PlaylistItem
import com.metrolist.innertubex.pages.SearchFilter
import com.metrolist.innertubex.pages.Section
import com.metrolist.innertubex.pages.SongItem
import com.metrolist.innertubex.pages.YTItem
import com.metrolist.innertubex.pages.albumPage
import com.metrolist.innertubex.pages.artistPage
import com.metrolist.innertubex.pages.browsePage
import com.metrolist.innertubex.pages.charts
import com.metrolist.innertubex.pages.home
import com.metrolist.innertubex.pages.moodsAndGenres
import com.metrolist.innertubex.pages.moreItems
import com.metrolist.innertubex.pages.playlistPage
import com.metrolist.innertubex.pages.searchPage
import com.metrolist.innertubex.pages.watchQueue
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.statement.bodyAsText
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Raised when a catalog page cannot be served (missing page, wrong id type). */
class CatalogUnavailableException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Kotlin-native YouTube Music catalog over InnerTube page APIs.
 *
 * Every method returns the JSON envelope the existing Android clients already
 * parse, so no UI model changes are needed. Stream extraction lives in a
 * separate resolver and is never called here.
 */
class InnerTubeCatalog(
    private val http: BackendHttp,
) : YouTubeMusicCatalogDataSource {
    @Volatile
    private var innerTube: InnerTube? = null

    private val browseReleaseTypesCache =
        object : LinkedHashMap<String, String>(
            BROWSE_TYPE_CACHE_SIZE,
            LRU_LOAD_FACTOR,
            true,
        ) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > BROWSE_TYPE_CACHE_SIZE
        }

    private val songAboutCache =
        object : LinkedHashMap<String, SongAboutDetails>(
            SONG_ABOUT_CACHE_SIZE,
            LRU_LOAD_FACTOR,
            true,
        ) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SongAboutDetails>?): Boolean =
                size > SONG_ABOUT_CACHE_SIZE
        }

    private val trackArtistsCache =
        object : LinkedHashMap<String, List<CatalogArtistRef>>(
            SONG_ABOUT_CACHE_SIZE,
            LRU_LOAD_FACTOR,
            true,
        ) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<CatalogArtistRef>>?): Boolean =
                size > SONG_ABOUT_CACHE_SIZE
        }

    private val artistIdByNameCache =
        object : LinkedHashMap<String, String>(
            SONG_ABOUT_CACHE_SIZE,
            LRU_LOAD_FACTOR,
            true,
        ) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > SONG_ABOUT_CACHE_SIZE
        }

    private val artistArtworkByIdCache =
        object : LinkedHashMap<String, String>(
            SONG_ABOUT_CACHE_SIZE,
            LRU_LOAD_FACTOR,
            true,
        ) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > SONG_ABOUT_CACHE_SIZE
        }

    private fun client(): InnerTube {
        innerTube?.let { return it }
        return synchronized(this) {
            innerTube ?: InnerTube(createObservedClient()).also { innerTube = it }
        }
    }

    private fun createObservedClient(): HttpClient {
        val observedEngine =
            BrowseObservingEngine(
                delegate = http.httpClient.engine,
                browseEndpointSuffix = BROWSE_ENDPOINT_SUFFIX,
                maxBytes = MAX_CATALOG_JSON_BYTES,
                readBufferBytes = READ_BUFFER_BYTES,
                httpOkStart = HTTP_OK_START,
                httpOkEnd = HTTP_OK_END,
                onBrowseBody = { bytes ->
                    try {
                        val root = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
                        val extracted = InnerTubeReleaseTypeParser.extractAlbumReleaseTypes(root)
                        if (extracted.isNotEmpty()) {
                            synchronized(browseReleaseTypesCache) {
                                browseReleaseTypesCache.putAll(extracted)
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                    }
                },
            )
        return HttpClient(observedEngine) {
            expectSuccess = false
        }
    }

    /** Creates the InnerTube session without issuing a page request. */
    fun warmup() {
        client()
    }

    /** Removes cached About metadata for [videoId] when clearing song caches. */
    fun evictSongAbout(videoId: String): Boolean {
        val cleanId = videoId.trim()
        if (cleanId.isEmpty()) return false
        return synchronized(songAboutCache) {
            songAboutCache.remove(cleanId) != null
        }
    }

    /**
     * Fetches song metadata, counts, and credits strictly on-demand when the
     * listener opens the Song "About" dialog. Cached in memory per videoId.
     */
    suspend fun songAboutDetails(videoId: String): SongAboutDetails {
        val cleanId = videoId.trim()
        if (!WATCH_VIDEO_ID.matches(cleanId)) {
            return SongAboutDetails()
        }
        synchronized(songAboutCache) {
            songAboutCache[cleanId]?.let { return it }
        }
        val details =
            http.singleFlight("ytm:song-about:$cleanId") {
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        val watchDeferred =
                            async {
                                attemptOrNull {
                                    val html =
                                        http.getText(
                                            url = "https://www.youtube.com/watch?v=$cleanId&hl=en",
                                            service = "ytmusic-about",
                                            headers =
                                                mapOf(
                                                    "User-Agent" to WATCH_USER_AGENT,
                                                    "Cookie" to "SOCS=CAI",
                                                ),
                                            maxBytes = MAX_WATCH_HTML_BYTES,
                                        )
                                    SongAboutParser.parseWatchHtml(html, cleanId)
                                }
                            }
                        val directCreditsDeferred =
                            async {
                                attemptOrNull {
                                    val response =
                                        tracked {
                                            client().browse(YouTubeClient.WEB_REMIX, browseId = "MPTC$cleanId")
                                        }
                                    if (response.status.value in 200..299) {
                                        SongAboutParser.parseCreditsJson(response.bodyAsText())
                                    } else {
                                        null
                                    }
                                }
                            }
                        val nextDeferred =
                            async {
                                attemptOrNull {
                                    val response =
                                        tracked {
                                            client().next(YouTubeClient.WEB_REMIX, videoId = cleanId)
                                        }
                                    if (response.status.value in 200..299) response.bodyAsText() else null
                                }
                            }
                        val watchMeta = watchDeferred.await()
                        var credits = directCreditsDeferred.await() ?: SongAboutParser.SongCredits()
                        val nextJson = nextDeferred.await()
                        val nextInfo =
                            nextJson?.let { SongAboutParser.extractFromNextJson(it, cleanId) }
                                ?: SongAboutParser.NextTrackInfo()

                        if (credits.isEmpty && nextJson != null) {
                            val endpoint = SongAboutParser.findCreditsBrowseEndpoint(nextJson, cleanId)
                            if (endpoint != null && endpoint.first != "MPTC$cleanId") {
                                val fallbackCredits =
                                    attemptOrNull {
                                        val response =
                                            tracked {
                                                client().browse(
                                                    YouTubeClient.WEB_REMIX,
                                                    browseId = endpoint.first,
                                                    params = endpoint.second,
                                                )
                                            }
                                        if (response.status.value in 200..299) {
                                            SongAboutParser.parseCreditsJson(response.bodyAsText())
                                        } else {
                                            null
                                        }
                                    }
                                if (fallbackCredits != null && !fallbackCredits.isEmpty) {
                                    credits = fallbackCredits
                                }
                            }
                        }

                        SongAboutDetails(
                            album = watchMeta?.album ?: nextInfo.albumTitle,
                            releaseDate = watchMeta?.releaseDate ?: nextInfo.releaseYear,
                            plays = watchMeta?.plays ?: nextInfo.plays,
                            likes = watchMeta?.likes ?: nextInfo.likes,
                            performedBy = credits.performedBy ?: watchMeta?.performedBy,
                            writtenBy = credits.writtenBy ?: watchMeta?.writtenBy,
                            producedBy = credits.producedBy ?: watchMeta?.producedBy,
                        )
                    }
                }
            }
        val hasAnyData =
            !details.album.isNullOrBlank() ||
                !details.releaseDate.isNullOrBlank() ||
                !details.plays.isNullOrBlank() ||
                !details.likes.isNullOrBlank() ||
                !details.performedBy.isNullOrBlank() ||
                !details.writtenBy.isNullOrBlank() ||
                !details.producedBy.isNullOrBlank()
        if (hasAnyData) {
            synchronized(songAboutCache) {
                songAboutCache[cleanId] = details
            }
        }
        return details
    }

    fun close() {
        innerTube?.close()
        innerTube = null
    }

    /** Logical request timing/counters for the sanitized debug panel. */
    private suspend fun <T> tracked(block: suspend () -> T): T {
        val startedAt = System.currentTimeMillis()
        http.metrics.requestCount.incrementAndGet()
        try {
            val result = block()
            http.metrics.successCount.incrementAndGet()
            http.metrics.recordLatency((System.currentTimeMillis() - startedAt).coerceAtLeast(0L))
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            http.metrics.failureCount.incrementAndGet()
            http.metrics.recordLatency((System.currentTimeMillis() - startedAt).coerceAtLeast(0L))
            throw error
        }
    }

    // Search

    override suspend fun searchJson(
        query: String,
        limit: Int,
    ): String =
        tracked {
            withContext(Dispatchers.IO) {
                val startedAt = System.currentTimeMillis()
                val clean = query.trim()
                val normalized = TrackMatcher.normalized(clean)
                coroutineScope {
                    val songsDeferred =
                        async {
                            http.singleFlight("ytm:search-songs:$normalized") {
                                client().searchPage(clean, SearchFilter.SONGS)
                            }
                        }
                    val artistsDeferred =
                        async {
                            attemptOrNull { searchArtistsRaw(clean) }
                        }
                    val albumsDeferred =
                        async {
                            attemptOrNull { searchAlbumsRaw(clean) }
                        }
                    val songs = songsDeferred.await().items.filterIsInstance<SongItem>()
                    val rawSongResults = songs.map { song -> song.toSearchJson() }
                    val artistCandidates = artistsDeferred.await().orEmpty()
                    val artistResults =
                        InnerTubeSearchSupport.buildVerifiedArtistResultsJson(
                            artists = artistCandidates,
                            query = clean,
                            onCacheArtist = ::cacheArtistProfile,
                        )
                    val albumsPage = albumsDeferred.await()
                    val albumResults =
                        InnerTubeSearchSupport.buildAlbumResultsJson(
                            items = albumsPage?.items.orEmpty(),
                            releaseTypes = albumsPage?.releaseTypes.orEmpty(),
                            query = clean,
                        )
                    val (sortedResults, mixedItems) =
                        InnerTubeSearchSupport.buildUnifiedSearchPayload(
                            query = clean,
                            songResults = rawSongResults,
                            artistResults = artistResults,
                            albumResults = albumResults,
                            limit = limit,
                        )
                    envelope {
                        put("ok", true)
                        put("query", clean)
                        put("provider", PROVIDER)
                        put("results", JSONArray(sortedResults))
                        put("artists", JSONArray(artistResults))
                        put("albums", JSONArray(albumResults))
                        put("items", JSONArray(mixedItems))
                        put("elapsedMs", System.currentTimeMillis() - startedAt)
                        put("normalizationMs", 0)
                    }
                }
            }
        }

    /**
     * "Because you played X": the YouTube Music watch queue for one played
     * video. Returns the item array only, the caller supplies the section
     * title. No stream is resolved and no media is downloaded.
     */
    override suspend fun radioItemsJson(
        videoId: String,
        limit: Int,
    ): String =
        tracked {
            withContext(Dispatchers.IO) {
                val cleanId = videoId.trim()
                if (!VIDEO_ID.matches(cleanId)) {
                    throw CatalogUnavailableException("A valid YouTube video id is required.")
                }
                // Radio uses the YouTube Music auto-mix playlist id for the video.
                val queue =
                    attemptOrNull {
                        client().watchQueue(videoId = cleanId, playlistId = RADIO_PREFIX + cleanId)
                    }
                val usableQueue = queue?.takeIf { it.items.items.isNotEmpty() }
                val fallback =
                    if (usableQueue == null) {
                        attemptOrNull { client().watchQueue(videoId = cleanId) }
                    } else {
                        null
                    }
                val items =
                    (
                        usableQueue
                            ?: fallback?.takeIf { it.items.items.isNotEmpty() }
                    )?.items
                        ?.items
                        .orEmpty()
                        .filter { it.id.isNotBlank() && it.id != cleanId }
                        .distinctBy { it.id }
                        .take(limit.coerceIn(1, MAX_RADIO_ITEMS))
                        .map { it.toHomeItemJson() }
                JSONArray(items).toString()
            }
        }

    // Home and explore

    override suspend fun homeJson(limit: Int): String =
        tracked {
            withContext(Dispatchers.IO) {
                val (page, releaseTypes) = browseHomeRaw()
                homeEnvelope(page, limit, releaseTypes)
            }
        }

    /**
     * Explore reuses the same Home browse response: the existing ViewModel
     * merges and de-duplicates section titles, so this adds no extra request.
     */
    suspend fun exploreJson(limit: Int): String =
        tracked {
            withContext(Dispatchers.IO) {
                val (page, releaseTypes) = browseHomeRaw()
                val sections =
                    page
                        .toSections(limit, releaseTypes)
                        .filter { it.layout == LAYOUT_ALBUM_ROW || it.layout == LAYOUT_PLAYLIST_ROW }
                envelopeSections(sections)
            }
        }

    private suspend fun browseHomeRaw(): Pair<BrowsePage, Map<String, String>> {
        val page = client().home()
        val releaseTypes = synchronized(browseReleaseTypesCache) { browseReleaseTypesCache.toMap() }
        return page to releaseTypes
    }

    private fun homeEnvelope(
        page: BrowsePage,
        limit: Int,
        releaseTypes: Map<String, String>,
    ): String = envelopeSections(page.toSections(limit, releaseTypes))

    private fun BrowsePage.toSections(
        limit: Int,
        releaseTypes: Map<String, String>,
    ): List<SectionJson> =
        buildList {
            for (section in sections) {
                val title = section.title?.trim().orEmpty()
                if (title.isEmpty() || (!INCLUDE_MUSIC_VIDEOS && isMusicVideoSectionTitle(title))) {
                    continue
                }
                val songs =
                    section.items
                        .filterIsInstance<SongItem>()
                        .filter { it.id.isNotBlank() && (INCLUDE_MUSIC_VIDEOS || !it.isMusicVideo()) }
                        .take(limit)
                val albums =
                    section.items
                        .filterIsInstance<AlbumItem>()
                        .filter {
                            it.id.isNotBlank() &&
                                releaseTypes[it.id] != InnerTubeReleaseTypeParser.TYPE_SINGLE
                        }
                val playlists =
                    section.items
                        .filterIsInstance<PlaylistItem>()
                        .filter { it.id.isNotBlank() }
                when {
                    songs.size >= 2 ->
                        add(
                            SectionJson(
                                title = title,
                                layout = LAYOUT_SONG_LIST,
                                items = songs.map { it.toHomeItemJson() },
                            ),
                        )
                    albums.isNotEmpty() ->
                        add(
                            SectionJson(
                                title = title,
                                layout = LAYOUT_ALBUM_ROW,
                                items = albums.take(limit).map { it.toHomeItemJson(releaseTypes[it.id]) },
                            ),
                        )
                    playlists.isNotEmpty() ->
                        add(
                            SectionJson(
                                title = title,
                                layout = LAYOUT_PLAYLIST_ROW,
                                items = playlists.take(limit).map { it.toHomeItemJson() },
                            ),
                        )
                    songs.size == 1 ->
                        add(
                            SectionJson(
                                title = title,
                                layout = LAYOUT_SONG_ROW,
                                items = songs.map { it.toHomeItemJson() },
                            ),
                        )
                }
            }
        }

    // Album

    override suspend fun albumJson(albumId: String): String =
        tracked {
            withContext(Dispatchers.IO) {
                val startedAt = System.currentTimeMillis()
                val page =
                    try {
                        client().albumPage(albumId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        throw CatalogUnavailableException("Album $albumId could not be opened.", error)
                    } ?: throw CatalogUnavailableException("Album $albumId is unavailable.")
                val album = page.album
                // Album songs must resolve to a real YouTube video id so every
                // rendered row is playable through the stream resolver.
                val playableSongs = page.songs.filter { VIDEO_ID.matches(it.id.trim()) }
                val albumArtwork = album.thumbnail.toHttps()
                val tracks =
                    playableSongs.mapIndexed { index, song ->
                        song.toTrackJson(
                            index = index,
                            albumTitle = album.title,
                            albumId = album.id,
                            // InnerTube album pages usually omit per-song thumbnails, so
                            // every track row inherits the album cover instead of
                            // rendering an empty artwork placeholder.
                            fallbackArtworkUrl = albumArtwork,
                            fallbackArtists = album.artists,
                        )
                    }
                val totalDurationMs =
                    playableSongs
                        .sumOf { (it.durationSeconds?.takeIf { sec -> sec > 0 } ?: 0) * 1000L }
                        .takeIf { it > 0L }
                envelope {
                    put("ok", true)
                    put("provider", PROVIDER)
                    put("elapsedMs", System.currentTimeMillis() - startedAt)
                    put("normalizationMs", 0)
                    put(
                        "album",
                        JSONObject().apply {
                            put("albumId", album.id)
                            put("title", album.title)
                            album.year?.let { put("year", it.toString()) }
                            page.type?.let { put("type", it) }
                            page.description?.takeIf { it.isNotBlank() }?.let { put("description", it) }
                            put("artists", album.artists.toArtistRefs())
                            album.thumbnail.toHttps()?.let { put("artworkUrl", it) }
                            album.playlistId?.let { put("audioPlaylistId", it) }
                            totalDurationMs?.let { put("durationMs", it) }
                            put("trackCount", tracks.size)
                            album.sourceUrl().let { put("sourceUrl", it) }
                            put("tracks", JSONArray(tracks))
                        },
                    )
                }
            }
        }

    // Artist

    override suspend fun artistJson(artistId: String): String =
        tracked {
            withContext(Dispatchers.IO) {
                val startedAt = System.currentTimeMillis()
                val page =
                    try {
                        client().artistPage(artistId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        throw CatalogUnavailableException("Artist $artistId could not be opened.", error)
                    } ?: throw CatalogUnavailableException("Artist $artistId is unavailable.")
                val artistArtwork = page.artist.thumbnail.toHttps()
                cacheArtistProfile(page.artist.title, page.artist.id, artistArtwork)
                val topTracks =
                    expandArtistTopTracks(
                        artistId = artistId,
                        page = page,
                        includeMusicVideos = INCLUDE_MUSIC_VIDEOS,
                        browseMore = { more -> attemptOrNull { client().browsePage(more.id, more.params) } },
                        searchSongs = { query ->
                            attemptOrNull { client().searchPage(query, SearchFilter.SONGS) }
                                ?.items
                                .orEmpty()
                                .filterIsInstance<SongItem>()
                        },
                    ).mapIndexed { index, song ->
                        song.toTrackJson(index = index, albumTitle = null, albumId = null)
                    }
                val releaseTypes = synchronized(browseReleaseTypesCache) { browseReleaseTypesCache.toMap() }
                val albumSections = page.sections.filter { it.isAlbumSection(ALBUMS) }
                val dedicatedEpSections = page.sections.filter { it.isAlbumSection(EPS) }
                val singleSections = page.sections.filter { it.isAlbumSection(SINGLES) }
                val partitioned =
                    InnerTubeArtistSectionSupport.partitionArtistReleases(
                        albumSectionItems = albumSections.albumItems(),
                        dedicatedEpSectionItems = dedicatedEpSections.albumItems(),
                        singleSectionItems = singleSections.albumItems(),
                        releaseTypes = releaseTypes,
                    )
                val albumsMore = albumSections.firstOrNull()?.more
                val epsMore = dedicatedEpSections.firstOrNull()?.more
                val singlesMore = singleSections.firstOrNull()?.more
                envelope {
                    put("ok", true)
                    put("provider", PROVIDER)
                    put("elapsedMs", System.currentTimeMillis() - startedAt)
                    put("normalizationMs", 0)
                    put(
                        "artist",
                        JSONObject().apply {
                            put("artistId", page.artist.id)
                            put("name", page.artist.title)
                            page.description?.takeIf { it.isNotBlank() }?.let { put("description", it) }
                            page.subscriberCountText?.takeIf { it.isNotBlank() }?.let { put("subscribers", it) }
                            page.artist.thumbnail
                                .toHttps()
                                ?.let { put("artworkUrl", it) }
                            put("sourceUrl", "https://music.youtube.com/channel/${page.artist.id}")
                            put("topTracks", JSONArray(topTracks))
                            put("eps", JSONArray(partitioned.eps.map { (a, t) -> a.toSummaryJson(t) }))
                            epsMore?.id?.takeIf { it.isNotBlank() }?.let { put("epsBrowseId", it) }
                            epsMore?.params?.takeIf { it.isNotBlank() }?.let { put("epsParams", it) }
                            put("albums", JSONArray(partitioned.albums.map { (a, t) -> a.toSummaryJson(t) }))
                            albumsMore?.id?.takeIf { it.isNotBlank() }?.let { put("albumsBrowseId", it) }
                            albumsMore?.params?.takeIf { it.isNotBlank() }?.let { put("albumsParams", it) }
                            put("singles", JSONArray(partitioned.singles.map { (a, t) -> a.toSummaryJson(t) }))
                            singlesMore?.id?.takeIf { it.isNotBlank() }?.let { put("singlesBrowseId", it) }
                            singlesMore?.params?.takeIf { it.isNotBlank() }?.let { put("singlesParams", it) }
                        },
                    )
                }
            }
        }

    override suspend fun artistAlbumsJson(
        artistId: String,
        limit: Int,
        browseId: String?,
        params: String?,
        section: String,
    ): String =
        tracked {
            withContext(Dispatchers.IO) {
                val wanted =
                    when (section) {
                        EPS -> EPS
                        SINGLES -> SINGLES
                        else -> ALBUMS
                    }
                val items: List<AlbumItem> =
                    if (!browseId.isNullOrBlank()) {
                        val page = attemptOrNull { client().browsePage(browseId, params) }
                        page
                            ?.sections
                            .orEmpty()
                            .flatMap { it.items }
                            .filterIsInstance<AlbumItem>()
                    } else {
                        val page =
                            try {
                                client().artistPage(artistId)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                throw CatalogUnavailableException("Artist releases could not be loaded.", error)
                            } ?: throw CatalogUnavailableException("Artist releases are unavailable.")
                        val sections =
                            page.sections
                                .filter { it.isAlbumSection(wanted) }
                                .ifEmpty {
                                    if (wanted == EPS) {
                                        page.sections.filter { it.isAlbumSection(SINGLES) }
                                    } else {
                                        emptyList()
                                    }
                                }.ifEmpty { page.sections.filter { it.hasAlbums() } }
                        sections.flatMap { it.items }.filterIsInstance<AlbumItem>()
                    }
                val releaseTypes = synchronized(browseReleaseTypesCache) { browseReleaseTypesCache.toMap() }
                val filtered = InnerTubeArtistSectionSupport.filterArtistSectionItems(items, wanted, releaseTypes)
                val summaries =
                    filtered.take(limit.coerceAtLeast(1)).map { (album, displayType) ->
                        album.toSummaryJson(displayType)
                    }
                envelope {
                    put("ok", true)
                    put("artistId", artistId)
                    put("section", wanted)
                    put("items", JSONArray(summaries))
                    put("itemCount", summaries.size)
                }
            }
        }

    // Playlist

    override suspend fun playlistJson(
        playlistId: String,
        limit: Int,
        offset: Int,
    ): String =
        tracked {
            withContext(Dispatchers.IO) {
                val startedAt = System.currentTimeMillis()
                val page =
                    try {
                        client().playlistPage(playlistId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        throw CatalogUnavailableException("Playlist $playlistId could not be opened.", error)
                    } ?: throw CatalogUnavailableException("Playlist $playlistId is unavailable.")
                val collected = ArrayList<YTItem>(page.items.items)
                var continuation = page.items.continuation
                var pages = 0
                // Bounded continuation walk: at most three extra pages per request.
                while (continuation != null && collected.size < offset + limit && pages < MAX_CONTINUATION_PAGES) {
                    val token = continuation
                    val next = attemptOrNull { client().moreItems(token) } ?: break
                    collected.addAll(next.items)
                    continuation = next.continuation
                    pages++
                }
                val windowStart = offset.coerceAtLeast(0)
                val window = collected.drop(windowStart).take(limit)
                val tracks =
                    window.mapIndexedNotNull { index, item ->
                        val song = item as? SongItem ?: return@mapIndexedNotNull null
                        song.toTrackJson(
                            index = windowStart + index,
                            albumTitle = null,
                            albumId = null,
                        )
                    }
                val hasMore = continuation != null
                envelope {
                    put("ok", true)
                    put("provider", PROVIDER)
                    put("elapsedMs", System.currentTimeMillis() - startedAt)
                    put("normalizationMs", 0)
                    put(
                        "playlist",
                        JSONObject().apply {
                            put("playlistId", page.playlist.id)
                            put("title", page.playlist.title)
                            page.playlist.author
                                ?.name
                                ?.takeIf { it.isNotBlank() }
                                ?.let { put("owner", it) }
                            page.description?.takeIf { it.isNotBlank() }?.let { put("description", it) }
                            page.playlist.thumbnail
                                .toHttps()
                                ?.let { put("artworkUrl", it) }
                            val resolvedTrackCount =
                                page.countText?.let(::extractTrackCount)
                                    ?: page.playlist.subtitle?.let(::extractTrackCount)
                                    ?: collected.size
                            put("trackCount", resolvedTrackCount)
                            page.playlist.sourceUrl()?.let { put("sourceUrl", it) }
                            put("offset", windowStart)
                            put("pageLimit", limit)
                            put("hasMore", hasMore)
                            put("nextOffset", windowStart + window.size)
                            put("tracks", JSONArray(tracks))
                        },
                    )
                }
            }
        }

    // Recommendation matching

    /**
     * Matches Monochrome radio tracks to YouTube Music catalog songs. Only
     * confident matches are returned, unmatched recommendations stay out of the
     * Home feed so the UI never receives an unusable identity.
     */
    data class MatchedRecommendation(
        val monochrome: MonochromeTrack,
        val candidate: CatalogCandidate,
        val score: Double,
    )

    suspend fun matchTracks(
        tracks: List<MonochromeTrack>,
        maxMatches: Int,
    ): List<MatchedRecommendation> =
        coroutineScope {
            val semaphore = Semaphore(MATCH_CONCURRENCY)
            tracks
                .take(maxMatches)
                .map { track ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            matchSingle(track)
                        }
                    }
                }.awaitAll()
                .filterNotNull()
        }

    override suspend fun matchTrack(track: MonochromeTrack): MatchedTrack? =
        matchSingle(track)?.let { MatchedTrack(it.monochrome, it.candidate, it.score) }

    private suspend fun matchSingle(track: MonochromeTrack): MatchedRecommendation? {
        val query =
            buildString {
                append(track.title)
                if (track.artistNames.isNotEmpty()) {
                    append(' ')
                    append(track.artistNames.first())
                }
            }
        val page =
            attemptOrNull {
                http.singleFlight("ytm:match:${TrackMatcher.normalized(query)}") {
                    tracked { client().searchPage(query, SearchFilter.SONGS) }
                }
            } ?: return null
        val candidates =
            page.items
                .filterIsInstance<SongItem>()
                .filter { it.id.isNotBlank() }
                .map { song ->
                    CatalogCandidate(
                        videoId = song.id,
                        title = song.title,
                        artistNames = song.artists.map { it.name },
                        albumTitle = song.album?.name,
                        durationMs = song.durationSeconds?.let { it * 1000L },
                    )
                }
        val match =
            TrackMatcher.bestMatch(
                title = track.title,
                artistNames = track.artistNames,
                durationMs = track.durationMs,
                candidates = candidates,
                isrc = track.isrc,
                albumTitle = track.albumTitle,
            ) ?: return null
        return MatchedRecommendation(track, match.candidate, match.score)
    }

    override suspend fun matchAlbum(album: MonochromeAlbum): MatchedAlbum? = matchAlbumAttempt(album).matched

    override suspend fun matchAlbumAttempt(album: MonochromeAlbum): AlbumMatchAttempt {
        val query =
            buildString {
                append(album.title)
                if (album.artistNames.isNotEmpty()) {
                    append(' ')
                    append(album.artistNames.first())
                }
            }.trim()
        if (query.isEmpty() || TrackMatcher.normalized(album.title).isEmpty()) {
            return AlbumMatchAttempt(matched = null, searchSucceeded = true)
        }
        val page =
            try {
                searchAlbumsRaw(query)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return AlbumMatchAttempt(matched = null, searchSucceeded = false)
            }
        val best = InnerTubeReleaseTypeParser.selectBestMatch(album, page.items, page.releaseTypes)
        val matched =
            best?.let { item ->
                MatchedAlbum(
                    albumId = item.id,
                    title = item.title,
                    artistNames = item.artists.map { it.name },
                    score = 1.0,
                    artworkUrl = item.thumbnail.toHttps(),
                    releaseType = page.releaseTypes[item.id],
                )
            }
        return AlbumMatchAttempt(matched = matched, searchSucceeded = true)
    }

    override suspend fun searchAlbums(
        query: String,
        limit: Int,
    ): List<MatchedAlbum> {
        val clean = query.trim()
        if (clean.isEmpty() || limit <= 0) return emptyList()
        val page =
            attemptOrNull {
                searchAlbumsRaw(clean)
            } ?: return emptyList()
        return page.items
            .take(limit)
            .map { item ->
                MatchedAlbum(
                    albumId = item.id,
                    title = item.title,
                    artistNames = item.artists.map { it.name },
                    score = 1.0,
                    artworkUrl = item.thumbnail.toHttps(),
                    releaseType = page.releaseTypes[item.id],
                )
            }
    }

    suspend fun matchAlbums(
        albums: List<MonochromeAlbum>,
        maxMatches: Int,
    ): List<Pair<MonochromeAlbum, AlbumItem>> =
        coroutineScope {
            val semaphore = Semaphore(MATCH_CONCURRENCY)
            albums
                .take(maxMatches)
                .map { album ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            matchAlbumInternal(album)
                        }
                    }
                }.awaitAll()
                .filterNotNull()
        }

    // Taste picker catalog, charts suggestions, artist search, category browse

    override suspend fun pickerCatalogJson(): String =
        http.singleFlight("ytm:picker-catalog:v1") {
            tracked {
                withContext(Dispatchers.IO) {
                    val links = ArrayList<Pair<String, BrowseLink>>()
                    val moodsPage = attemptOrNull { client().moodsAndGenres() }
                    moodsPage?.let { InnerTubeTasteSupport.collectBrowseLinks(it, links) }
                    if (links.isEmpty()) {
                        val chartsPage = attemptOrNull { client().charts() }
                        chartsPage?.let { InnerTubeTasteSupport.collectBrowseLinks(it, links) }
                    }
                    if (links.isEmpty()) {
                        throw CatalogUnavailableException("Picker categories are unavailable.")
                    }
                    InnerTubeTasteSupport.buildPickerCatalogEnvelope(links)
                }
            }
        }

    override suspend fun artistSuggestionsJson(limit: Int): String =
        http.singleFlight("ytm:taste-artists:v1") {
            tracked {
                withContext(Dispatchers.IO) {
                    val bounded = limit.coerceIn(1, MAX_PICKER_ARTISTS)
                    val fromCharts =
                        attemptOrNull { client().charts() }
                            ?.let { InnerTubeTasteSupport.extractArtistOptions(it) { url -> url.toHttps() } }
                    val artists =
                        if (fromCharts.isNullOrEmpty()) {
                            attemptOrNull { client().home() }
                                ?.let { InnerTubeTasteSupport.extractArtistOptions(it) { url -> url.toHttps() } }
                                .orEmpty()
                        } else {
                            fromCharts
                        }
                    envelope {
                        put("ok", true)
                        put("artists", InnerTubeTasteSupport.artistsJson(artists.take(bounded)))
                    }
                }
            }
        }

    override suspend fun searchArtistsJson(
        query: String,
        limit: Int,
    ): String =
        withContext(Dispatchers.IO) {
            val clean = query.trim().replace(WHITESPACE, " ").take(MAX_ARTIST_QUERY_LENGTH)
            if (clean.length < MIN_ARTIST_QUERY_LENGTH) {
                return@withContext envelope {
                    put("ok", true)
                    put("query", clean)
                    put("artists", JSONArray())
                }
            }
            val bounded = limit.coerceIn(1, MAX_PICKER_ARTISTS)
            val candidates = searchArtistsRaw(clean)
            val verified =
                InnerTubeSearchSupport.buildVerifiedArtistResultsJson(
                    artists = candidates,
                    query = clean,
                    limit = bounded,
                    onCacheArtist = ::cacheArtistProfile,
                )
            val artists =
                InnerTubeTasteSupport.buildVerifiedTasteArtists(
                    verifiedJson = verified,
                    limit = bounded,
                    toHttps = { it?.toHttps() },
                )
            envelope {
                put("ok", true)
                put("query", clean)
                put("artists", InnerTubeTasteSupport.artistsJson(artists))
            }
        }

    override suspend fun categoryBrowseJson(
        categoryId: String,
        browseParams: String?,
        limit: Int,
    ): String =
        withContext(Dispatchers.IO) {
            val cleanId = categoryId.trim()
            if (!InnerTubeTasteSupport.isSafeBrowseToken(cleanId)) {
                throw CatalogUnavailableException("Invalid category browse id.")
            }
            val cleanParams = browseParams?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanParams != null && !InnerTubeTasteSupport.isSafeBrowseToken(cleanParams)) {
                throw CatalogUnavailableException("Invalid category browse parameters.")
            }
            http.singleFlight("ytm:category:$cleanId:${cleanParams.orEmpty()}") {
                tracked {
                    val page = client().browsePage(cleanId, cleanParams)
                    val releaseTypes = synchronized(browseReleaseTypesCache) { browseReleaseTypesCache.toMap() }
                    envelopeSections(page.toSections(limit.coerceIn(1, CATEGORY_BROWSE_LIMIT), releaseTypes))
                }
            }
        }

    private suspend fun matchAlbumInternal(album: MonochromeAlbum): Pair<MonochromeAlbum, AlbumItem>? {
        val query =
            buildString {
                append(album.title)
                if (album.artistNames.isNotEmpty()) {
                    append(' ')
                    append(album.artistNames.first())
                }
            }.trim()
        if (query.isEmpty() || TrackMatcher.normalized(album.title).isEmpty()) return null
        val page = attemptOrNull { searchAlbumsRaw(query) } ?: return null
        val match = InnerTubeReleaseTypeParser.selectBestMatch(album, page.items, page.releaseTypes)
        return match?.let { album to it }
    }

    private suspend fun searchArtistsRaw(cleanQuery: String): List<VerifiedArtistCandidate> =
        coroutineScope {
            val norm = TrackMatcher.normalized(cleanQuery)
            val primaryDeferred =
                async {
                    InnerTubeSearchSupport.parseArtistSearchPage(
                        fetchEndpointJson("ytm:artist-search:$norm", "Artist search") {
                            client().search(YouTubeClient.WEB_REMIX, cleanQuery, SearchFilter.ARTISTS.params)
                        },
                    )
                }
            val suggestionDeferred =
                async {
                    attemptOrNull {
                        val root =
                            fetchEndpointJson("ytm:artist-sugg:$norm", "Artist suggestions") {
                                client().getSearchSuggestions(YouTubeClient.WEB_REMIX, cleanQuery)
                            }
                        InnerTubeSearchSupport.parseArtistSearchPage(root, fromSuggestionEntity = true)
                    }.orEmpty()
                }
            InnerTubeSearchSupport.mergeArtistCandidates(primaryDeferred.await(), suggestionDeferred.await())
        }

    private suspend fun searchAlbumsRaw(cleanQuery: String): RawAlbumSearchResult {
        val parsed =
            InnerTubeReleaseTypeParser.parseAlbumSearchPage(
                fetchEndpointJson("ytm:album-search:${TrackMatcher.normalized(cleanQuery)}", "Album search") {
                    client().search(YouTubeClient.WEB_REMIX, cleanQuery, SearchFilter.ALBUMS.params)
                },
            )
        return RawAlbumSearchResult(items = parsed.items, releaseTypes = parsed.releaseTypes)
    }

    private suspend fun fetchEndpointJson(
        cacheKey: String,
        label: String,
        call: suspend () -> io.ktor.client.statement.HttpResponse,
    ) = http.singleFlight(cacheKey) {
        tracked {
            val response = call()
            if (response.status.value !in HTTP_OK_START..HTTP_OK_END) {
                throw CatalogUnavailableException("$label returned HTTP ${response.status.value}.")
            }
            val body = response.bodyAsText()
            if (body.length > MAX_CATALOG_JSON_BYTES) {
                throw CatalogUnavailableException("$label response exceeded byte limit.")
            }
            Json.parseToJsonElement(body).jsonObject
        }
    }

    override suspend fun trackArtists(videoId: String): List<CatalogArtistRef> {
        val cleanId = videoId.trim()
        if (!VIDEO_ID.matches(cleanId)) return emptyList()
        synchronized(trackArtistsCache) {
            trackArtistsCache[cleanId]?.let { return it }
        }
        val artists =
            http.singleFlight("ytm:track-artists:$cleanId") {
                withContext(Dispatchers.IO) {
                    val queue =
                        attemptOrNull {
                            tracked { client().watchQueue(videoId = cleanId) }
                        }
                    val items = queue?.items?.items.orEmpty()
                    val matched = items.firstOrNull { it.id.trim() == cleanId } ?: items.firstOrNull()
                    matched
                        ?.artists
                        ?.cleanTrackArtists(emptyList())
                        .orEmpty()
                        .mapNotNull { ref ->
                            val cleanName = ref.name.trim()
                            if (cleanName.isEmpty()) {
                                null
                            } else {
                                val cleanArtistId = ref.id?.trim()?.takeIf { it.isNotEmpty() }
                                val cachedArt = cleanArtistId?.let { cachedArtistArtwork(it) }
                                if (cleanArtistId != null) cacheArtistProfile(cleanName, cleanArtistId, cachedArt)
                                CatalogArtistRef(
                                    name = cleanName,
                                    artistId = cleanArtistId,
                                    artworkUrl = cachedArt,
                                )
                            }
                        }
                }
            }
        if (artists.isNotEmpty()) {
            synchronized(trackArtistsCache) {
                trackArtistsCache[cleanId] = artists
            }
        }
        return artists
    }

    override suspend fun resolveArtistIdByName(name: String): String? {
        val cleanName = name.trim()
        val normalized = TrackMatcher.normalized(cleanName)
        if (cleanName.isEmpty() || normalized.isEmpty()) return null
        synchronized(artistIdByNameCache) {
            artistIdByNameCache[normalized]?.let { return it }
        }
        return lookupArtistMatchByName(cleanName, normalized)?.first
    }

    override suspend fun enrichArtistProfiles(artists: List<CatalogArtistRef>): List<CatalogArtistRef> {
        if (artists.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            val semaphore = Semaphore(MATCH_CONCURRENCY)
            coroutineScope {
                artists
                    .map { artist ->
                        async {
                            semaphore.withPermit {
                                resolveSingleArtistProfile(artist)
                            }
                        }
                    }.awaitAll()
            }
        }
    }

    private suspend fun resolveSingleArtistProfile(artist: CatalogArtistRef): CatalogArtistRef {
        val cleanName = artist.name.trim()
        val cleanId = artist.artistId?.trim()?.takeIf { it.isNotEmpty() }
        val existingArt = artist.artworkUrl?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }
        if (cleanId != null && existingArt != null) {
            cacheArtistProfile(cleanName, cleanId, existingArt)
            return artist.copy(name = cleanName, artistId = cleanId, artworkUrl = existingArt)
        }
        if (cleanId != null) {
            val cached = cachedArtistArtwork(cleanId)
            if (cached != null) {
                return artist.copy(name = cleanName, artistId = cleanId, artworkUrl = cached)
            }
            val fetchedArt = fetchArtistArtworkById(cleanId, cleanName)
            if (fetchedArt != null) {
                cacheArtistProfile(cleanName, cleanId, fetchedArt)
                return artist.copy(name = cleanName, artistId = cleanId, artworkUrl = fetchedArt)
            }
            return artist.copy(name = cleanName, artistId = cleanId)
        }
        val normalized = TrackMatcher.normalized(cleanName)
        val lookedUp = if (normalized.isNotEmpty()) lookupArtistMatchByName(cleanName, normalized) else null
        return artist.copy(
            name = cleanName,
            artistId = lookedUp?.first ?: artist.artistId,
            artworkUrl = lookedUp?.second ?: artist.artworkUrl,
        )
    }

    private suspend fun fetchArtistArtworkById(
        artistId: String,
        artistName: String,
    ): String? {
        val pageArt =
            http.singleFlight("ytm:artist-art:$artistId") {
                val page = attemptOrNull { tracked { client().artistPage(artistId) } }
                page?.artist?.thumbnail?.toHttps()
            }
        if (pageArt != null) return pageArt
        val normalized = TrackMatcher.normalized(artistName)
        return if (normalized.isNotEmpty()) {
            lookupArtistMatchByName(artistName, normalized)?.second
        } else {
            null
        }
    }

    private suspend fun lookupArtistMatchByName(
        cleanName: String,
        normalized: String,
    ): Pair<String, String?>? {
        val result =
            http.singleFlight("ytm:artist-lookup:$normalized") {
                withContext(Dispatchers.IO) {
                    val page =
                        attemptOrNull {
                            tracked { client().searchPage(cleanName, SearchFilter.ARTISTS) }
                        }
                    val candidates =
                        page
                            ?.items
                            ?.filterIsInstance<ArtistItem>()
                            ?.filter { it.id.isNotBlank() }
                            .orEmpty()
                    val match =
                        candidates.firstOrNull { TrackMatcher.normalized(it.title) == normalized }
                            ?: candidates.firstOrNull { candidate ->
                                val titleNorm = TrackMatcher.normalized(candidate.title)
                                titleNorm.isNotEmpty() && (normalized in titleNorm || titleNorm in normalized)
                            }
                            ?: candidates.firstOrNull()
                    val id = match?.id?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
                    val thumb = match.thumbnail.toHttps()
                    id to thumb
                }
            }
        if (result != null) {
            cacheArtistProfile(cleanName, result.first, result.second)
        }
        return result
    }

    private fun cachedArtistArtwork(artistId: String): String? =
        synchronized(artistArtworkByIdCache) {
            artistArtworkByIdCache[artistId]
        }

    private fun cacheArtistProfile(
        name: String,
        artistId: String,
        artworkUrl: String?,
    ) {
        val normalized = TrackMatcher.normalized(name)
        val cleanId = artistId.trim()
        if (normalized.isNotEmpty() && cleanId.isNotEmpty()) {
            synchronized(artistIdByNameCache) {
                artistIdByNameCache[normalized] = cleanId
            }
        }
        val cleanArt = artworkUrl?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }
        if (cleanId.isNotEmpty() && cleanArt != null) {
            synchronized(artistArtworkByIdCache) {
                artistArtworkByIdCache[cleanId] = cleanArt
            }
        }
    }

    // JSON helpers

    private suspend fun <T> attemptOrNull(block: suspend () -> T): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }

    private fun SongItem.toSearchJson(): JSONObject =
        JSONObject().apply {
            val resolvedArtists = artists.cleanTrackArtists(emptyList())
            put("providerId", id)
            put("provider", PROVIDER)
            put("title", title)
            put("artists", JSONArray(resolvedArtists.map { it.name }))
            album?.name?.takeIf { it.isNotBlank() }?.let { put("album", it) }
            durationSeconds?.let { put("durationMs", it * 1000L) }
            thumbnail.toHttps()?.let { put("artworkUrl", it) }
            put("sourceUrl", "https://www.youtube.com/watch?v=$id")
            put("playability", PLAYABLE)
        }

    private fun SongItem.toTrackJson(
        index: Int,
        albumTitle: String?,
        albumId: String?,
        fallbackArtworkUrl: String? = null,
        fallbackArtists: List<com.metrolist.innertubex.pages.ArtistRef> = emptyList(),
    ): JSONObject =
        JSONObject().apply {
            val videoId = id.trim()
            val playable = VIDEO_ID.matches(videoId)
            val resolvedArtists = artists.cleanTrackArtists(fallbackArtists)
            val extractedPlayCount = artists.extractPlayCount()
            put("providerId", videoId)
            playlistSetVideoId?.let { put("setVideoId", it) }
            put("title", title)
            put("artists", resolvedArtists.toArtistRefs())
            extractedPlayCount?.let { put("playCount", it) }
            (album?.name ?: albumTitle)?.takeIf { it.isNotBlank() }?.let { put("album", it) }
            (album?.id ?: albumId)?.takeIf { it.isNotBlank() }?.let { put("albumId", it) }
            durationSeconds?.let { put("durationMs", it * 1000L) }
            (thumbnail.toHttps() ?: fallbackArtworkUrl)?.let { put("artworkUrl", it) }
            if (playable) {
                put("sourceUrl", "https://www.youtube.com/watch?v=$videoId")
            }
            put("position", index)
            put("playability", if (playable) PLAYABLE else METADATA_ONLY)
            if (!playable) put("unavailableReason", "This track has no playable YouTube Music video id.")
        }

    private fun SongItem.toHomeItemJson(): JSONObject =
        JSONObject().apply {
            val resolvedArtists = artists.cleanTrackArtists(emptyList())
            put("id", id)
            put("kind", "song")
            put("title", title)
            val subtitle = resolvedArtists.joinToString(", ") { it.name }
            put("subtitle", subtitle)
            put("artists", resolvedArtists.toArtistRefs())
            album?.name?.takeIf { it.isNotBlank() }?.let { put("album", it) }
            put("artworkUrl", thumbnail.toHttps() ?: "")
            put("sourceUrl", "https://www.youtube.com/watch?v=$id")
            durationSeconds?.let { put("durationMs", it * 1000L) }
            musicVideoType?.takeIf { it.isNotBlank() }?.let { put("musicVideoType", it) }
        }

    private fun envelopeSections(sections: List<SectionJson>): String =
        envelope {
            put("ok", true)
            put("cacheStatus", "MISS")
            put(
                "sections",
                JSONArray().apply {
                    sections.forEach { section ->
                        if (section.items.isEmpty()) return@forEach
                        put(
                            JSONObject().apply {
                                put("title", section.title)
                                put("layout", section.layout)
                                put("items", JSONArray(section.items))
                            },
                        )
                    }
                },
            )
        }

    private fun envelope(block: JSONObject.() -> Unit): String = JSONObject().apply(block).toString()

    companion object {
        private const val SERVICE = "ytmusic"
        private const val BROWSE_ENDPOINT_SUFFIX = "/youtubei/v1/browse"
        private const val PROVIDER = "ytmusic"
        private const val INCLUDE_MUSIC_VIDEOS = false
        private const val PLAYABLE = "PLAYABLE"
        private const val METADATA_ONLY = "METADATA_ONLY"
        private const val EPS = "eps"
        private const val ALBUMS = "albums"
        private const val SINGLES = "singles"
        private const val LAYOUT_SONG_LIST = "song_list"
        private const val LAYOUT_SONG_ROW = "song_row"
        private const val LAYOUT_ALBUM_ROW = "album_row"
        private const val LAYOUT_PLAYLIST_ROW = "playlist_row"
        private const val RADIO_PREFIX = "RDAMVM"
        private const val MAX_PICKER_ARTISTS = 24
        private const val MAX_ARTIST_QUERY_LENGTH = 80
        private const val MIN_ARTIST_QUERY_LENGTH = 2
        private const val CATEGORY_BROWSE_LIMIT = 20
        private const val MATCH_CONCURRENCY = 2
        private const val MAX_CONTINUATION_PAGES = 3
        private const val MAX_RADIO_ITEMS = 50
        private const val SONG_ABOUT_CACHE_SIZE = 64
        private const val BROWSE_TYPE_CACHE_SIZE = 256
        private const val LRU_LOAD_FACTOR = 0.75f
        private const val MAX_WATCH_HTML_BYTES = 6_000_000
        private const val MAX_CATALOG_JSON_BYTES = 8_000_000
        private const val READ_BUFFER_BYTES = 8_192
        private const val HTTP_OK_START = 200
        private const val HTTP_OK_END = 299
        private const val WATCH_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{6,32}$")
        private val WATCH_VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
        private val WHITESPACE = Regex("\\s+")
        private val TRACK_COUNT_TEXT_REGEX =
            Regex(
                "(\\d[\\d,]*)\\s+(?:songs?|tracks?|videos?)",
                RegexOption.IGNORE_CASE,
            )
    }
}

private const val CATALOG_PROVIDER = "ytmusic"
private const val SECTION_EPS = "eps"
private const val SECTION_SINGLES = "singles"
private const val ARTIST_TOP_TRACKS_LIMIT = 20
private const val ARTIST_TOP_TRACKS_EXPAND_THRESHOLD = 16
private const val ARTIST_TOP_TRACKS_SEARCH_FALLBACK_THRESHOLD = 12
private val MUSIC_VIDEO_TYPES = setOf("MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC")

private fun SongItem.isMusicVideo(): Boolean = musicVideoType?.trim() in MUSIC_VIDEO_TYPES

private suspend fun expandArtistTopTracks(
    artistId: String,
    page: ArtistPage,
    includeMusicVideos: Boolean,
    browseMore: suspend (BrowseLink) -> BrowsePage?,
    searchSongs: suspend (String) -> List<SongItem>,
): List<SongItem> {
    val candidateSections =
        page.sections.filter { includeMusicVideos || !isMusicVideoSectionTitle(it.title.orEmpty()) }
    val collected = ArrayList<SongItem>(ARTIST_TOP_TRACKS_LIMIT)
    val seenIds = HashSet<String>(ARTIST_TOP_TRACKS_LIMIT)
    appendPlayableArtistSongs(
        items = candidateSections.flatMap { it.items },
        collected = collected,
        seenIds = seenIds,
        includeMusicVideos = includeMusicVideos,
    )
    val songsMore =
        candidateSections
            .firstOrNull { section ->
                section.more != null &&
                    section.items.any { it is SongItem } &&
                    "song" in section.title.orEmpty().lowercase()
            }?.more
            ?: candidateSections
                .firstOrNull { section ->
                    section.more != null && section.items.any { it is SongItem }
                }?.more
    if (collected.size < ARTIST_TOP_TRACKS_EXPAND_THRESHOLD && songsMore != null) {
        val expanded = browseMore(songsMore)
        if (expanded != null) {
            appendPlayableArtistSongs(
                items = expanded.sections.flatMap { it.items },
                collected = collected,
                seenIds = seenIds,
                includeMusicVideos = includeMusicVideos,
            )
        }
    }
    val artistName = page.artist.title.trim()
    val normalizedArtistName = TrackMatcher.normalized(artistName)
    if (collected.size < ARTIST_TOP_TRACKS_SEARCH_FALLBACK_THRESHOLD && artistName.isNotEmpty()) {
        val matched =
            searchSongs(artistName).filter { song ->
                songMatchesArtist(song, artistId, normalizedArtistName)
            }
        appendPlayableArtistSongs(
            items = matched,
            collected = collected,
            seenIds = seenIds,
            includeMusicVideos = includeMusicVideos,
        )
    }
    return collected
}

private fun appendPlayableArtistSongs(
    items: List<YTItem>,
    collected: MutableList<SongItem>,
    seenIds: MutableSet<String>,
    includeMusicVideos: Boolean,
) {
    val remaining = ARTIST_TOP_TRACKS_LIMIT - collected.size
    if (remaining <= 0) return
    items
        .asSequence()
        .filterIsInstance<SongItem>()
        .filter { song ->
            val cleanId = song.id.trim()
            cleanId.isNotEmpty() &&
                (includeMusicVideos || !song.isMusicVideo()) &&
                seenIds.add(cleanId)
        }.take(remaining)
        .forEach(collected::add)
}

private fun songMatchesArtist(
    song: SongItem,
    artistId: String,
    normalizedArtistName: String,
): Boolean {
    if (song.artists.isEmpty()) return false
    return song.artists.any { ref ->
        ref.id == artistId ||
            (normalizedArtistName.isNotEmpty() && TrackMatcher.normalized(ref.name) == normalizedArtistName)
    }
}

private fun isMusicVideoSectionTitle(title: String): Boolean {
    val lower = title.trim().lowercase()
    return "music video" in lower ||
        lower == "videos" ||
        lower == "top videos" ||
        lower == "recommended videos" ||
        lower == "trending videos"
}

private val TRACK_COUNT_REGEX =
    Regex(
        """(\d[\d,]*)\s+(?:songs?|tracks?|videos?)""",
        RegexOption.IGNORE_CASE,
    )

private data class SectionJson(
    val title: String,
    val layout: String,
    val items: List<JSONObject>,
)

private data class RawAlbumSearchResult(
    val items: List<AlbumItem>,
    val releaseTypes: Map<String, String>,
)

private fun Section.isAlbumSection(section: String): Boolean {
    val lower = title?.lowercase().orEmpty()
    return when (section) {
        SECTION_EPS -> ("ep" in lower || "mini" in lower) && "single" !in lower
        SECTION_SINGLES -> "single" in lower || "ep" in lower
        else -> "album" in lower
    }
}

private fun Section.hasAlbums(): Boolean = items.any { it is AlbumItem }

private fun List<Section>.albumItems(): List<AlbumItem> =
    flatMap { it.items }
        .filterIsInstance<AlbumItem>()
        .filter { it.id.isNotBlank() }
        .distinctBy { it.id }

private fun AlbumItem.toHomeItemJson(releaseType: String? = null): JSONObject =
    JSONObject().apply {
        put("id", id)
        put("kind", "album")
        put("title", title)
        put("subtitle", artists.joinToString(", ") { it.name })
        put("artists", artists.toArtistRefs())
        put("artworkUrl", thumbnail.toHttps() ?: "")
        put("sourceUrl", sourceUrl())
        releaseType?.let { put("releaseType", it) }
    }

private fun AlbumItem.toSummaryJson(releaseType: String? = null): JSONObject =
    JSONObject().apply {
        put("provider", CATALOG_PROVIDER)
        put("albumId", id)
        put("title", title)
        releaseType?.let { put("type", it) }
        year?.let { put("year", it.toString()) }
        put("artists", artists.toArtistRefs())
        thumbnail.toHttps()?.let { put("artworkUrl", it) }
        playlistId?.let { put("audioPlaylistId", it) }
        put("sourceUrl", sourceUrl())
    }

private fun PlaylistItem.toHomeItemJson(): JSONObject =
    JSONObject().apply {
        put("id", id)
        put("kind", "playlist")
        put("title", title)
        put("subtitle", author?.name ?: subtitle ?: "")
        put("artists", JSONArray().put(JSONObject().put("name", author?.name ?: title)))
        put("artworkUrl", thumbnail.toHttps() ?: "")
        put("sourceUrl", sourceUrl() ?: "")
    }

private fun AlbumItem.sourceUrl(): String =
    playlistId?.let { "https://music.youtube.com/playlist?list=$it" }
        ?: "https://music.youtube.com/browse/$id"

private fun PlaylistItem.sourceUrl(): String? =
    id.takeIf { it.isNotBlank() }?.let { "https://music.youtube.com/playlist?list=${it.removePrefix("VL")}" }

private fun List<com.metrolist.innertubex.pages.ArtistRef>.cleanTrackArtists(
    fallback: List<com.metrolist.innertubex.pages.ArtistRef>,
): List<com.metrolist.innertubex.pages.ArtistRef> =
    filterNot { it.id.isNullOrBlank() && SongAboutParser.isPlayOrViewCountText(it.name) }
        .ifEmpty { fallback }

private fun List<com.metrolist.innertubex.pages.ArtistRef>.extractPlayCount(): String? =
    firstOrNull { it.id.isNullOrBlank() && SongAboutParser.isPlayOrViewCountText(it.name) }
        ?.name
        ?.let { SongAboutParser.normalizePlayCount(it) }

private fun List<com.metrolist.innertubex.pages.ArtistRef>.toArtistRefs(): JSONArray =
    JSONArray().also { array ->
        forEach { artist ->
            array.put(
                JSONObject().apply {
                    put("name", artist.name)
                    artist.id?.takeIf { it.isNotBlank() }?.let { put("id", it) }
                },
            )
        }
    }

private fun String?.toHttps(): String? = this?.takeIf { it.startsWith("https://", ignoreCase = true) }

private fun extractTrackCount(text: String): Int? =
    TRACK_COUNT_REGEX
        .find(text)
        ?.groupValues
        ?.get(1)
        ?.replace(",", "")
        ?.toIntOrNull()

@OptIn(InternalAPI::class)
private class BrowseObservingEngine(
    private val delegate: HttpClientEngine,
    private val browseEndpointSuffix: String,
    private val maxBytes: Int,
    private val readBufferBytes: Int,
    private val httpOkStart: Int,
    private val httpOkEnd: Int,
    private val onBrowseBody: (ByteArray) -> Unit,
) : HttpClientEngine by delegate {
    override fun install(client: HttpClient) {
        super<HttpClientEngine>.install(client)
    }

    override fun close() = Unit

    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val response = delegate.execute(data)
        if (!data.url.encodedPath.endsWith(browseEndpointSuffix) ||
            response.statusCode.value !in httpOkStart..httpOkEnd
        ) {
            return response
        }
        val channel = response.body as? ByteReadChannel ?: return response
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(readBufferBytes)
        var total = 0
        var read = channel.readAvailable(buffer, 0, buffer.size)
        while (read != -1) {
            if (read > 0) {
                total += read
                if (total > maxBytes) {
                    throw CatalogUnavailableException("Browse response exceeded byte limit.")
                }
                output.write(buffer, 0, read)
            }
            read = channel.readAvailable(buffer, 0, buffer.size)
        }
        val bytes = output.toByteArray()
        val decodedBytes =
            InnerTubeArtistSectionSupport.gunzipIfNeeded(
                bytes = bytes,
                contentEncoding = response.headers["Content-Encoding"],
                maxBytes = maxBytes,
            )
        onBrowseBody(decodedBytes)
        return HttpResponseData(
            statusCode = response.statusCode,
            requestTime = response.requestTime,
            headers = response.headers,
            version = response.version,
            body = ByteReadChannel(bytes),
            callContext = response.callContext,
        )
    }
}
