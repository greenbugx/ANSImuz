package com.greenbugx.ansimuz.ui.state

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.music.ArtistReleaseSection
import com.greenbugx.ansimuz.music.MusicAlbum
import com.greenbugx.ansimuz.music.MusicCatalogClient
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.MusicPlaylist
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchClient
import com.greenbugx.ansimuz.music.MusicSearchErrorType
import com.greenbugx.ansimuz.music.MusicSearchException
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.playback.AnsimuzPlaybackController
import com.greenbugx.ansimuz.playback.PlaybackConnectionListener
import com.greenbugx.ansimuz.playback.PlaybackConnectionState
import com.greenbugx.ansimuz.playback.PlaybackError
import com.greenbugx.ansimuz.playback.PlaybackListener
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.QueueListener
import com.greenbugx.ansimuz.playback.QueueSnapshot
import com.greenbugx.ansimuz.playback.RepeatMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Process-scoped presentation state holder retaining the single
 * [AnsimuzPlaybackController], [MusicSearchClient], and [MusicCatalogClient]
 * across Activity recreation and screen navigation.
 *
 * Clearing this ViewModel releases only the [AnsimuzPlaybackController] — it
 * never stops or releases the foreground [com.greenbugx.ansimuz.playback.AnsimuzPlaybackService].
 */
class AnsimuzAppViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as AnsimuzApplication
    private val mainHandler = Handler(Looper.getMainLooper())

    val playbackController = AnsimuzPlaybackController(app)
    val searchClient = MusicSearchClient(app.musicBackend)
    val catalogClient = MusicCatalogClient(app.musicBackend)

    var playbackSnapshot by mutableStateOf(PlaybackSnapshot())
        private set

    var queueSnapshot by mutableStateOf(QueueSnapshot())
        private set

    var connectionState by mutableStateOf(PlaybackConnectionState.DISCONNECTED)
        private set

    var connectionError by mutableStateOf<PlaybackError?>(null)
        private set

    var livePositionMs by mutableLongStateOf(0L)
        private set

    var homeState by mutableStateOf(HomeUiState())
        private set

    var searchState by mutableStateOf(SearchUiState())
        private set

    var artistState by mutableStateOf(ArtistUiState())
        private set

    var albumState by mutableStateOf(AlbumUiState())
        private set

    var playlistState by mutableStateOf(PlaylistUiState())
        private set

    var settingsState by mutableStateOf(SettingsUiState())
        private set

    var snackbarMessage by mutableStateOf<String?>(null)
        private set

    private var searchDebounceJob: Job? = null
    private var positionTickerJob: Job? = null
    private var isAppInForeground = true
    private var homeLoadedOnce = false
    private var homeFeedGeneration = 0L
    private var cachedHomeOnlySections: List<HomeFeedSection> = emptyList()
    private var cachedExploreSections: List<HomeFeedSection> = emptyList()
    private var homePartDone = false
    private var explorePartDone = false
    private var homePartFailed = false
    private var explorePartFailed = false
    private val moodCache = mutableMapOf<HomeMood, List<MusicSearchResult>>()
    private var cachedHomeSections: List<HomeFeedSection> = emptyList()

    private val playbackListener = PlaybackListener { snap ->
        playbackSnapshot = snap
        livePositionMs = snap.positionMs
        syncPositionTicker()
    }

    private val queueListener = QueueListener { snap ->
        queueSnapshot = snap
    }

    private val connectionListener = PlaybackConnectionListener { state, error ->
        connectionState = state
        connectionError = error
    }

    init {
        playbackController.addListener(playbackListener)
        playbackController.addQueueListener(queueListener)
        playbackController.addConnectionListener(connectionListener)
        playbackController.connect()
        loadHomeDiscovery(force = false)
    }

    fun onAppForegroundChanged(inForeground: Boolean) {
        isAppInForeground = inForeground
        if (inForeground && connectionState == PlaybackConnectionState.DISCONNECTED) {
            playbackController.connect()
        }
        if (inForeground) {
            val snap = playbackController.snapshot()
            playbackSnapshot = snap
            livePositionMs = snap.positionMs
            queueSnapshot = playbackController.queueSnapshot()
        }
        syncPositionTicker()
    }

    private fun syncPositionTicker() {
        val shouldTick = isAppInForeground && playbackSnapshot.isPlaying
        if (shouldTick && positionTickerJob?.isActive != true) {
            positionTickerJob = viewModelScope.launch {
                while (isActive) {
                    delay(500L)
                    if (!playbackSnapshot.isPlaying || !isAppInForeground) break
                    livePositionMs = playbackController.snapshot().positionMs
                }
            }
        } else if (!shouldTick) {
            positionTickerJob?.cancel()
            positionTickerJob = null
        }
    }

    fun consumeSnackbar() {
        snackbarMessage = null
    }

    private fun showMessage(text: String) {
        mainHandler.post { snackbarMessage = text }
    }

    fun reconnectService() {
        playbackController.connect().whenComplete { _, err ->
            if (err != null) {
                showMessage("Could not connect to playback service.")
            } else {
                showMessage("Connected to playback service.")
            }
        }
    }

    // --- Theme & settings ---

    fun setThemePreference(preference: ThemePreference) {
        settingsState = settingsState.copy(themePreference = preference)
    }

    fun refreshResolverStatus() {
        if (settingsState.isLoadingStatus) return
        settingsState = settingsState.copy(isLoadingStatus = true, statusError = null)
        app.musicBackend.getStatus().whenComplete { status, err ->
            mainHandler.post {
                if (err != null) {
                    settingsState = settingsState.copy(
                        isLoadingStatus = false,
                        statusError = "Backend status unavailable.",
                    )
                } else {
                    settingsState = settingsState.copy(
                        isLoadingStatus = false,
                        resolverStatus = status,
                        statusError = null,
                    )
                }
            }
        }
        app.musicBackend.getDebugMetrics().whenComplete { metrics, err ->
            if (err != null || metrics == null) return@whenComplete
            mainHandler.post {
                settingsState = settingsState.copy(debugMetrics = metrics)
            }
        }
    }

    // --- Home discovery (real YouTube Music data, zero fabricated items) ---

    fun selectHomeMood(mood: HomeMood) {
        if (homeState.selectedMood == mood && (homeState.tracks.isNotEmpty() || homeState.sections.isNotEmpty())) return
        if (mood == HomeMood.ALL && cachedHomeSections.isNotEmpty()) {
            homeState = homeState.copy(
                selectedMood = mood,
                sections = cachedHomeSections,
                tracks = moodCache[HomeMood.ALL].orEmpty(),
                isLoading = false,
                errorMessage = null,
            )
            return
        }
        val cached = moodCache[mood]
        if (cached != null && mood != HomeMood.ALL) {
            homeState = homeState.copy(
                selectedMood = mood,
                tracks = cached,
                sections = emptyList(),
                isLoading = false,
                errorMessage = null,
            )
            return
        }
        homeState = homeState.copy(selectedMood = mood)
        loadHomeDiscovery(force = true, mood = mood)
    }

    fun loadHomeDiscovery(force: Boolean, mood: HomeMood = homeState.selectedMood) {
        if (homeLoadedOnce && !force && mood == homeState.selectedMood) return
        homeLoadedOnce = true
        homeState = homeState.copy(selectedMood = mood, isLoading = true, errorMessage = null)
        if (mood == HomeMood.ALL) {
            loadRichHomeFeed()
            return
        }
        app.musicBackend.searchTracksJson(mood.query, MusicProvider.YOUTUBE_MUSIC.id, 14)
            .whenComplete { rawJson, err ->
                mainHandler.post {
                    if (homeState.selectedMood != mood) return@post
                    if (err != null) {
                        homeState = homeState.copy(
                            isLoading = false,
                            errorMessage = "Unable to load tracks. Check your connection.",
                        )
                        return@post
                    }
                    // Parse via a dedicated MusicSearchClient call so Home never cancels user Search.
                    val helper = MusicSearchClient(rawSearchInvoker = { _, _, _ ->
                        java.util.concurrent.CompletableFuture.completedFuture(rawJson)
                    })
                    val resp = helper.searchTracks(mood.query, MusicProvider.YOUTUBE_MUSIC, 14).getNow(null)
                    if (resp == null || !resp.isSuccess) {
                        homeState = homeState.copy(
                            isLoading = false,
                            errorMessage = resp?.error?.message ?: "Unable to load tracks.",
                        )
                    } else {
                        val playable = resp.results.filter { it.isPlayable }
                        moodCache[mood] = playable
                        homeState = homeState.copy(
                            isLoading = false,
                            tracks = playable,
                            sections = emptyList(),
                            errorMessage = null,
                        )
                    }
                }
            }
    }

    private fun loadRichHomeFeed(forceRefresh: Boolean = false) {
        val gen = ++homeFeedGeneration
        homePartDone = false
        explorePartDone = false
        homePartFailed = false
        explorePartFailed = false

        app.musicBackend.getHomeJson(limit = 8, forceRefresh = forceRefresh).whenComplete { rawJson, err ->
            val parsed = if (err == null && rawJson != null) parseHomeFeedEnvelope(rawJson) else null
            mainHandler.post {
                if (gen != homeFeedGeneration || homeState.selectedMood != HomeMood.ALL) return@post
                homePartDone = true
                if (err != null || parsed == null) {
                    homePartFailed = true
                    publishMergedHomeFeed()
                    return@post
                }
                homePartFailed = false
                cachedHomeOnlySections = parsed.sections
                publishMergedHomeFeed()
                if (parsed.cacheStatus == "STALE" && !forceRefresh) {
                    refreshHomePartInBackground(gen)
                }
            }
        }

        app.musicBackend.getExploreJson(forceRefresh = forceRefresh).whenComplete { rawJson, err ->
            val parsed = if (err == null && rawJson != null) parseHomeFeedEnvelope(rawJson) else null
            mainHandler.post {
                if (gen != homeFeedGeneration || homeState.selectedMood != HomeMood.ALL) return@post
                explorePartDone = true
                if (err != null || parsed == null) {
                    explorePartFailed = true
                    publishMergedHomeFeed()
                    return@post
                }
                explorePartFailed = false
                cachedExploreSections = parsed.sections
                publishMergedHomeFeed()
                if (parsed.cacheStatus == "STALE" && !forceRefresh) {
                    refreshExplorePartInBackground(gen)
                }
            }
        }
    }

    private fun refreshHomePartInBackground(gen: Long) {
        app.musicBackend.getHomeJson(limit = 8, forceRefresh = true).whenComplete { rawJson, err ->
            if (err != null) return@whenComplete
            val parsed = parseHomeFeedEnvelope(rawJson) ?: return@whenComplete
            if (parsed.sections.isEmpty()) return@whenComplete
            mainHandler.post {
                if (gen != homeFeedGeneration || homeState.selectedMood != HomeMood.ALL) return@post
                cachedHomeOnlySections = parsed.sections
                publishMergedHomeFeed()
            }
        }
    }

    private fun refreshExplorePartInBackground(gen: Long) {
        app.musicBackend.getExploreJson(forceRefresh = true).whenComplete { rawJson, err ->
            if (err != null) return@whenComplete
            val parsed = parseHomeFeedEnvelope(rawJson) ?: return@whenComplete
            if (parsed.sections.isEmpty()) return@whenComplete
            mainHandler.post {
                if (gen != homeFeedGeneration || homeState.selectedMood != HomeMood.ALL) return@post
                cachedExploreSections = parsed.sections
                publishMergedHomeFeed()
            }
        }
    }

    private fun publishMergedHomeFeed() {
        val songSections = cachedHomeOnlySections.filter {
            it.layout == HomeSectionLayout.SONG_LIST || it.layout == HomeSectionLayout.SONG_ROW
        }
        val playlistSections = cachedHomeOnlySections.filter {
            it.layout == HomeSectionLayout.PLAYLIST_ROW
        }
        val merged = buildList {
            val seen = mutableSetOf<String>()
            for (section in songSections + cachedExploreSections + playlistSections) {
                val key = section.title.trim().lowercase()
                if (key.isNotEmpty() && seen.add(key)) {
                    add(section)
                }
            }
        }
        val allDone = homePartDone && explorePartDone
        val allFailed = allDone && homePartFailed && explorePartFailed && merged.isEmpty()

        if (merged.isNotEmpty()) {
            val heroTracks = merged
                .flatMap { it.items }
                .mapNotNull { it.toSearchResult() }
                .distinctBy { it.providerId }
                .take(10)
            cachedHomeSections = merged
            moodCache[HomeMood.ALL] = heroTracks
            homeState = homeState.copy(
                isLoading = false,
                tracks = heroTracks,
                sections = merged,
                errorMessage = null,
            )
        } else if (allDone) {
            homeState = homeState.copy(
                isLoading = false,
                errorMessage = if (allFailed) {
                    "Unable to load home feed. Check your connection."
                } else {
                    "Unable to load YouTube Music home feed."
                },
            )
        }
    }

    private data class ParsedFeedEnvelope(
        val sections: List<HomeFeedSection>,
        val cacheStatus: String,
    )

    private fun parseHomeFeedEnvelope(rawJson: String): ParsedFeedEnvelope? = runCatching {
        val root = org.json.JSONObject(rawJson)
        if (!root.optBoolean("ok", false)) return null
        val cacheStatus = root.optString("cacheStatus", "MISS")
        val sections = parseHomeFeedSections(root)
        ParsedFeedEnvelope(sections = sections, cacheStatus = cacheStatus)
    }.getOrNull()

    private fun parseHomeFeedSections(root: org.json.JSONObject): List<HomeFeedSection> {
        val arr = root.optJSONArray("sections") ?: return emptyList()
        val sections = mutableListOf<HomeFeedSection>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val title = s.optString("title").trim()
            val layout = when (s.optString("layout")) {
                "song_list" -> HomeSectionLayout.SONG_LIST
                "album_row" -> HomeSectionLayout.ALBUM_ROW
                "playlist_row" -> HomeSectionLayout.PLAYLIST_ROW
                else -> HomeSectionLayout.SONG_ROW
            }
            val itemsArr = s.optJSONArray("items") ?: continue
            val items = mutableListOf<HomeFeedItem>()
            for (j in 0 until itemsArr.length()) {
                val obj = itemsArr.optJSONObject(j) ?: continue
                val id = obj.optString("id").trim()
                val itemTitle = obj.optString("title").trim()
                if (id.isEmpty() || itemTitle.isEmpty()) continue
                val kind = when (obj.optString("kind")) {
                    "song" -> HomeItemKind.SONG
                    "album" -> HomeItemKind.ALBUM
                    "playlist" -> HomeItemKind.PLAYLIST
                    else -> continue
                }
                val artistsArr = obj.optJSONArray("artists")
                val artistNames = buildList {
                    if (artistsArr != null) {
                        for (k in 0 until artistsArr.length()) {
                            val name = artistsArr.optJSONObject(k)?.optString("name")?.trim()
                            if (!name.isNullOrEmpty()) add(name)
                        }
                    }
                }.joinToString(", ")
                val artworkUrl = obj.optString("artworkUrl").takeIf { it.startsWith("https://", ignoreCase = true) }
                val sourceUrl = obj.optString("sourceUrl").takeIf { it.startsWith("https://", ignoreCase = true) }
                val durationMs = if (obj.has("durationMs") && !obj.isNull("durationMs")) obj.optLong("durationMs") else null
                items.add(
                    HomeFeedItem(
                        kind = kind,
                        id = id,
                        title = itemTitle,
                        subtitle = obj.optString("subtitle").trim(),
                        artistDisplay = artistNames,
                        artworkUrl = artworkUrl,
                        sourceUrl = sourceUrl,
                        durationMs = durationMs,
                    ),
                )
            }
            if (title.isNotEmpty() && items.isNotEmpty()) {
                sections.add(HomeFeedSection(title = title, layout = layout, items = items))
            }
        }
        return sections
    }

    // --- Search ---

    fun onSearchQueryChanged(newQuery: String) {
        searchState = searchState.copy(query = newQuery)
        searchDebounceJob?.cancel()
        val trimmed = newQuery.trim()
        if (trimmed.isEmpty()) {
            searchClient.cancelActiveSearch()
            searchState = searchState.copy(
                isLoading = false,
                hasSearched = false,
                results = emptyList(),
                errorMessage = null,
            )
            return
        }
        searchDebounceJob = viewModelScope.launch {
            delay(400L)
            executeSearch(trimmed, searchState.provider)
        }
    }

    fun onSearchProviderChanged(provider: MusicProvider) {
        if (searchState.provider == provider) return
        searchState = searchState.copy(provider = provider)
        val trimmed = searchState.query.trim()
        if (trimmed.isNotEmpty()) {
            searchDebounceJob?.cancel()
            executeSearch(trimmed, provider)
        }
    }

    fun submitSearch() {
        searchDebounceJob?.cancel()
        val trimmed = searchState.query.trim()
        if (trimmed.isEmpty()) {
            searchState = searchState.copy(
                isLoading = false,
                hasSearched = false,
                results = emptyList(),
                errorMessage = null,
            )
            return
        }
        executeSearch(trimmed, searchState.provider)
    }

    private fun executeSearch(query: String, provider: MusicProvider) {
        searchState = searchState.copy(isLoading = true, hasSearched = true, errorMessage = null)
        searchClient.searchTracks(query, provider, MusicSearchClient.DEFAULT_SEARCH_LIMIT)
            .whenComplete { resp, err ->
                mainHandler.post {
                    if (err != null) {
                        searchState = searchState.copy(
                            isLoading = false,
                            errorMessage = "Search failed. Please try again.",
                        )
                        return@post
                    }
                    if (resp.error?.errorType == MusicSearchErrorType.CANCELLED) {
                        return@post
                    }
                    if (!resp.isSuccess) {
                        searchState = searchState.copy(
                            isLoading = false,
                            results = emptyList(),
                            errorMessage = resp.error?.message ?: "Search failed.",
                        )
                    } else {
                        val updatedRecent = (listOf(query) + homeState.recentQueries.filterNot {
                            it.equals(query, ignoreCase = true)
                        }).take(6)
                        homeState = homeState.copy(recentQueries = updatedRecent)
                        searchState = searchState.copy(
                            isLoading = false,
                            results = resp.results,
                            errorMessage = null,
                        )
                    }
                }
            }
    }

    fun playSearchResult(result: MusicSearchResult) {
        if (!result.isPlayable) {
            showMessage("Spotify results are metadata-only on Android.")
            return
        }
        val key = "${result.provider.id}:${result.providerId ?: result.title}"
        val updatedRecents = (listOf(result) + homeState.recentTracks.filterNot {
            "${it.provider.id}:${it.providerId ?: it.title}" == key
        }).take(8)
        homeState = homeState.copy(recentTracks = updatedRecents)
        searchClient.playSearchResult(result, playbackController).whenComplete { _, err ->
            if (err != null) {
                val msg = (err.cause as? MusicSearchException)?.error?.message
                    ?: "Could not start playback."
                showMessage(msg)
            }
        }
    }

    fun addSearchResultToQueue(result: MusicSearchResult) {
        if (!result.isPlayable) {
            showMessage("Metadata-only tracks cannot be queued.")
            return
        }
        searchClient.addSearchResultToQueue(result, playbackController).whenComplete { _, err ->
            if (err != null) {
                showMessage("Could not add track to queue.")
            } else {
                showMessage("Added \"${result.title}\" to queue.")
            }
        }
    }

    // --- Catalog ---

    fun loadArtist(artistId: String, force: Boolean = false) {
        if (!force && artistState.artistId == artistId && (artistState.artist != null || artistState.isLoading)) {
            return
        }
        artistState = ArtistUiState(artistId = artistId, isLoading = true)
        catalogClient.getArtist(artistId).whenComplete { resp, err ->
            mainHandler.post {
                if (artistState.artistId != artistId) return@post
                if (err != null || !resp.isSuccess) {
                    artistState = artistState.copy(
                        isLoading = false,
                        errorMessage = resp?.error?.message ?: "Could not load artist.",
                    )
                } else {
                    artistState = artistState.copy(
                        isLoading = false,
                        artist = resp.data,
                        errorMessage = null,
                    )
                }
            }
        }
    }

    fun loadAllArtistReleases(section: ArtistReleaseSection) {
        val artist = artistState.artist ?: return
        if (artistState.isLoadingReleases) return
        val browseId = if (section == ArtistReleaseSection.ALBUMS) artist.albumsBrowseId else artist.singlesBrowseId
        val params = if (section == ArtistReleaseSection.ALBUMS) artist.albumsParams else artist.singlesParams
        artistState = artistState.copy(isLoadingReleases = true)
        catalogClient.getArtistAlbums(
            artistId = artist.artistId,
            limit = 50,
            browseId = browseId,
            params = params,
            section = section,
        ).whenComplete { resp, _ ->
            mainHandler.post {
                if (artistState.artistId != artist.artistId) return@post
                if (resp != null && resp.isSuccess && resp.data != null) {
                    artistState = if (section == ArtistReleaseSection.ALBUMS) {
                        artistState.copy(isLoadingReleases = false, allAlbums = resp.data.items)
                    } else {
                        artistState.copy(isLoadingReleases = false, allSingles = resp.data.items)
                    }
                } else {
                    artistState = artistState.copy(isLoadingReleases = false)
                    showMessage(resp?.error?.message ?: "Could not load more releases.")
                }
            }
        }
    }

    fun loadAlbum(albumId: String, force: Boolean = false) {
        if (!force && albumState.albumId == albumId && (albumState.album != null || albumState.isLoading)) {
            return
        }
        albumState = AlbumUiState(albumId = albumId, isLoading = true)
        catalogClient.getAlbum(albumId).whenComplete { resp, err ->
            mainHandler.post {
                if (albumState.albumId != albumId) return@post
                if (err != null || !resp.isSuccess) {
                    albumState = albumState.copy(
                        isLoading = false,
                        errorMessage = resp?.error?.message ?: "Could not load album.",
                    )
                } else {
                    albumState = albumState.copy(
                        isLoading = false,
                        album = resp.data,
                        errorMessage = null,
                    )
                }
            }
        }
    }

    fun loadPlaylist(playlistId: String, force: Boolean = false) {
        if (!force && playlistState.playlistId == playlistId && (playlistState.playlist != null || playlistState.isLoading)) {
            return
        }
        playlistState = PlaylistUiState(playlistId = playlistId, isLoading = true)
        catalogClient.getPlaylist(playlistId, limit = PLAYLIST_PAGE_SIZE, offset = 0)
            .whenComplete { resp, err ->
                mainHandler.post {
                    if (playlistState.playlistId != playlistId) return@post
                    if (err != null || !resp.isSuccess) {
                        playlistState = playlistState.copy(
                            isLoading = false,
                            errorMessage = resp?.error?.message ?: "Could not load playlist.",
                        )
                    } else {
                        playlistState = playlistState.copy(
                            isLoading = false,
                            playlist = resp.data,
                            errorMessage = null,
                            paginationError = null,
                        )
                    }
                }
            }
    }

    fun loadMorePlaylistTracks() {
        val current = playlistState.playlist ?: return
        val nextOffset = current.nextOffset ?: return
        if (!current.hasMore || playlistState.isLoadingMore) return
        val playlistId = current.playlistId
        playlistState = playlistState.copy(isLoadingMore = true, paginationError = null)
        catalogClient.getPlaylist(playlistId, limit = PLAYLIST_PAGE_SIZE, offset = nextOffset)
            .whenComplete { resp, err ->
                mainHandler.post {
                    if (playlistState.playlistId != playlistId) return@post
                    if (err != null || !resp.isSuccess || resp.data == null) {
                        playlistState = playlistState.copy(
                            isLoadingMore = false,
                            paginationError = resp?.error?.message ?: "Failed to load more tracks.",
                        )
                    } else {
                        val merged = current.copy(
                            tracks = current.tracks + resp.data.tracks,
                            hasMore = resp.data.hasMore,
                            nextOffset = resp.data.nextOffset,
                            offset = resp.data.offset,
                        )
                        playlistState = playlistState.copy(
                            isLoadingMore = false,
                            playlist = merged,
                            paginationError = null,
                        )
                    }
                }
            }
    }

    fun playCatalogTrack(track: MusicCatalogTrack) {
        if (!track.isPlayable) {
            showMessage(track.unavailableReason ?: "Track is unavailable for playback.")
            return
        }
        catalogClient.playCatalogTrack(track, playbackController).whenComplete { _, err ->
            if (err != null) {
                showMessage("Could not play track.")
            }
        }
    }

    fun addCatalogTrackToQueue(track: MusicCatalogTrack) {
        val entry = track.toQueueEntry()
        if (entry == null) {
            showMessage(track.unavailableReason ?: "Track is unavailable.")
            return
        }
        playbackController.addQueueEntry(entry).whenComplete { _, err ->
            if (err != null) {
                showMessage("Could not add track to queue.")
            } else {
                showMessage("Added \"${track.title}\" to queue.")
            }
        }
    }

    fun playAlbum(album: MusicAlbum, startIndex: Int = 0, shuffle: Boolean = false) {
        val effectiveStart = if (startIndex in album.tracks.indices && album.tracks[startIndex].isPlayable) {
            startIndex
        } else {
            album.tracks.indexOfFirst { it.isPlayable }
        }
        if (effectiveStart < 0) {
            showMessage("No playable tracks in this album.")
            return
        }
        if (shuffle) {
            playbackController.setShuffleEnabled(true)
        }
        catalogClient.replaceQueueWithAlbum(album, playbackController, effectiveStart, autoPlay = true)
            .whenComplete { res, err ->
                if (err != null) {
                    showMessage("Could not play album.")
                } else if (res.skippedTracks.isNotEmpty()) {
                    showMessage("Playing album (skipped ${res.skippedTracks.size} unavailable).")
                }
            }
    }

    fun addAlbumToQueue(album: MusicAlbum) {
        catalogClient.addAlbumToQueue(album, playbackController).whenComplete { res, err ->
            if (err != null) {
                showMessage("Could not queue album.")
            } else if (res.addedCount == 0) {
                showMessage("No playable tracks to queue.")
            } else if (res.skippedTracks.isNotEmpty()) {
                showMessage("Queued ${res.addedCount} tracks (skipped ${res.skippedTracks.size}).")
            } else {
                showMessage("Queued ${res.addedCount} tracks from \"${album.title}\".")
            }
        }
    }

    fun playPlaylist(playlist: MusicPlaylist, startIndex: Int = 0, shuffle: Boolean = false) {
        val effectiveStart = if (startIndex in playlist.tracks.indices && playlist.tracks[startIndex].isPlayable) {
            startIndex
        } else {
            playlist.tracks.indexOfFirst { it.isPlayable }
        }
        if (effectiveStart < 0) {
            showMessage("No playable tracks in this playlist.")
            return
        }
        if (shuffle) {
            playbackController.setShuffleEnabled(true)
        }
        catalogClient.replaceQueueWithPlaylist(playlist, playbackController, effectiveStart, autoPlay = true)
            .whenComplete { res, err ->
                if (err != null) {
                    showMessage("Could not play playlist.")
                } else if (res.skippedTracks.isNotEmpty()) {
                    showMessage("Playing playlist (skipped ${res.skippedTracks.size} unavailable).")
                }
            }
    }

    fun addPlaylistToQueue(playlist: MusicPlaylist) {
        catalogClient.addPlaylistToQueue(playlist, playbackController).whenComplete { res, err ->
            if (err != null) {
                showMessage("Could not queue playlist.")
            } else if (res.addedCount == 0) {
                showMessage("No playable tracks to queue.")
            } else if (res.skippedTracks.isNotEmpty()) {
                showMessage("Queued ${res.addedCount} tracks (skipped ${res.skippedTracks.size}).")
            } else {
                showMessage("Queued ${res.addedCount} tracks.")
            }
        }
    }

    // --- Playback & queue controls ---

    fun togglePlayPause() {
        if (playbackSnapshot.isPlaying || (playbackSnapshot.playWhenReady && playbackSnapshot.state.name == "BUFFERING")) {
            playbackController.pause()
        } else if (queueSnapshot.currentEntry != null && playbackSnapshot.activeStream == null) {
            playbackController.playCurrentQueueEntry()
        } else {
            playbackController.resume()
        }
    }

    fun next() {
        playbackController.next()
    }

    fun previous() {
        playbackController.previous()
    }

    fun seekTo(positionMs: Long) {
        livePositionMs = positionMs
        playbackController.seekTo(positionMs)
    }

    fun toggleShuffle() {
        playbackController.setShuffleEnabled(!queueSnapshot.shuffleEnabled)
    }

    fun cycleRepeatMode() {
        val next = when (queueSnapshot.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        playbackController.setRepeatMode(next)
    }

    fun skipToQueueEntry(queueId: String) {
        playbackController.skipToQueueEntry(queueId, autoPlay = true)
    }

    fun removeQueueEntry(queueId: String) {
        playbackController.removeQueueEntry(queueId)
    }

    fun moveQueueEntry(fromIndex: Int, toIndex: Int) {
        playbackController.moveQueueEntry(fromIndex, toIndex)
    }

    fun clearQueue() {
        playbackController.clearQueue()
    }

    override fun onCleared() {
        searchDebounceJob?.cancel()
        positionTickerJob?.cancel()
        searchClient.cancelActiveRequestsIfAny()
        catalogClient.cancelActiveRequests()
        playbackController.removeListener(playbackListener)
        playbackController.removeQueueListener(queueListener)
        playbackController.removeConnectionListener(connectionListener)
        // Releases only the client MediaController; AnsimuzPlaybackService keeps playing.
        playbackController.release()
        super.onCleared()
    }

    private fun MusicSearchClient.cancelActiveRequestsIfAny() {
        cancelActiveSearch()
    }

    companion object {
        private const val PLAYLIST_PAGE_SIZE = 50
    }
}
