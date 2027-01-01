package com.greenbugx.ansimuz.ui.state

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.history.HomeHistoryRows
import com.greenbugx.ansimuz.history.ListeningHistoryDatabase
import com.greenbugx.ansimuz.history.ListeningHistoryRepository
import com.greenbugx.ansimuz.history.SearchHistoryEntry
import com.greenbugx.ansimuz.history.TrackPlayRow
import com.greenbugx.ansimuz.history.attachSearchHistoryRecording
import com.greenbugx.ansimuz.home.HomeFeedRepository
import com.greenbugx.ansimuz.home.buildLocalHistorySections
import com.greenbugx.ansimuz.home.mergeAllHomeSections
import com.greenbugx.ansimuz.home.orderHomeDisplaySections
import com.greenbugx.ansimuz.home.partitionHeroAndSections
import com.greenbugx.ansimuz.library.CustomPlaylist
import com.greenbugx.ansimuz.library.LibraryRepository
import com.greenbugx.ansimuz.library.LibraryTrackItem
import com.greenbugx.ansimuz.library.LikedAlbumItem
import com.greenbugx.ansimuz.library.LikedPlaylistItem
import com.greenbugx.ansimuz.music.ArtistNameSupport
import com.greenbugx.ansimuz.music.ArtistReleaseSection
import com.greenbugx.ansimuz.music.AudioQualityPreference
import com.greenbugx.ansimuz.music.CatalogArtistRef
import com.greenbugx.ansimuz.music.MusicAlbum
import com.greenbugx.ansimuz.music.MusicCatalogClient
import com.greenbugx.ansimuz.music.MusicCatalogErrorType
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.MusicPlaylist
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchClient
import com.greenbugx.ansimuz.music.MusicSearchErrorType
import com.greenbugx.ansimuz.music.MusicSearchException
import com.greenbugx.ansimuz.music.MusicSearchFeedItem
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.SongAboutDetails
import com.greenbugx.ansimuz.music.catalog.SongAboutParser
import com.greenbugx.ansimuz.music.recommendation.NegativeSignalReason
import com.greenbugx.ansimuz.music.stream.InnerTubeXStreamResolver
import com.greenbugx.ansimuz.playback.AnsimuzPlaybackController
import com.greenbugx.ansimuz.playback.PlaybackConnectionListener
import com.greenbugx.ansimuz.playback.PlaybackConnectionState
import com.greenbugx.ansimuz.playback.PlaybackContextType
import com.greenbugx.ansimuz.playback.PlaybackError
import com.greenbugx.ansimuz.playback.PlaybackListener
import com.greenbugx.ansimuz.playback.PlaybackSessionContract
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueEntryOrigin
import com.greenbugx.ansimuz.playback.QueueListener
import com.greenbugx.ansimuz.playback.QueuePlaybackContext
import com.greenbugx.ansimuz.playback.QueueSnapshot
import com.greenbugx.ansimuz.playback.RepeatMode
import com.greenbugx.ansimuz.taste.TasteArtistSearchController
import com.greenbugx.ansimuz.taste.TasteSelection
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.selectArtworkUrlForTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Process-scoped presentation state holder retaining the single
 * [AnsimuzPlaybackController], [MusicSearchClient], and [MusicCatalogClient]
 * across Activity recreation and screen navigation.
 *
 * Clearing this ViewModel releases only the [AnsimuzPlaybackController] & it
 * never stops or releases the foreground [com.greenbugx.ansimuz.playback.AnsimuzPlaybackService].
 */
class AnsimuzAppViewModel(
    application: Application,
) : AndroidViewModel(application) {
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

    var artistPickerState by mutableStateOf<ArtistPickerUiState?>(null)
        private set

    var albumState by mutableStateOf(AlbumUiState())
        private set

    var playlistState by mutableStateOf(PlaylistUiState())
        private set

    var libraryState by mutableStateOf(LibraryUiState())
        private set

    var tasteState by mutableStateOf(TasteUiState())
        private set

    var tastePickerState by mutableStateOf(TastePickerUiState())
        private set

    private val libraryRepository =
        LibraryRepository(
            dao = ListeningHistoryDatabase.getInstance(app).listeningHistoryDao(),
            appContext = app,
        )

    private val uiPrefs = app.getSharedPreferences("ansimuz_ui_prefs", Context.MODE_PRIVATE)
    private val audioQualityPreferences = app.audioQualityPreferences
    private val tasteRepository = app.tasteRepository
    private val tastePickerRepository = app.tastePickerRepository
    private var tastePickerCatalogRequested = false
    private var tastePickerArtistsRequested = false
    private val tasteArtistSearchController =
        TasteArtistSearchController(
            source = tastePickerRepository,
            scope = viewModelScope,
            onState = { searchState ->
                tastePickerState = tastePickerState.copy(artistSearchState = searchState)
            },
        )

    var likedTrackKeys by mutableStateOf(loadLikedTrackKeys())
        private set

    var settingsState by mutableStateOf(
        SettingsUiState(
            themePreference = loadThemePreference(),
            audioQualityPreference = audioQualityPreferences.getPreference(),
        ),
    )
        private set

    var snackbarMessage by mutableStateOf<String?>(null)
        private set

    var songCacheVersion by mutableLongStateOf(0L)
        private set

    private var searchDebounceJob: Job? = null
    private var positionTickerJob: Job? = null
    private var isAppInForeground = true
    private var homeLoadedOnce = false
    private var playlistDetailRequestId = 0L
    private var playlistPageRequestId = 0L
    private var artistResolveRequestId = 0L
    private var homeFeedGeneration = 0L
    private var cachedHomeOnlySections: List<HomeFeedSection> = emptyList()
    private var cachedExploreSections: List<HomeFeedSection> = emptyList()
    private var homePartDone = false
    private var explorePartDone = false
    private var homePartFailed = false
    private var explorePartFailed = false
    private val moodCache = mutableMapOf<HomeMood, List<MusicSearchResult>>()
    private var cachedHomeSections: List<HomeFeedSection> = emptyList()
    private var historyJob: Job? = null
    private var searchHistoryJob: Job? = null
    private var latestRoomRows = HomeHistoryRows()
    private var sessionRecentPlays: List<TrackPlayRow> = emptyList()
    private var lastLiveSessionStreamGeneration = 0L
    private var cachedHistorySections: List<HomeFeedSection> = emptyList()
    private var cachedPersonalSections: List<HomeFeedSection> = emptyList()

    /** Presentation state for one already-built Home mood tab (zero network on revisit). */
    private data class MoodFeedUiState(
        val heroTracks: List<MusicSearchResult>,
        val sections: List<HomeFeedSection>,
        val expiresAtEpochMs: Long,
    ) {
        val hasContent: Boolean
            get() = heroTracks.isNotEmpty() || sections.isNotEmpty()

        fun isFresh(nowEpochMs: Long): Boolean = nowEpochMs < expiresAtEpochMs
    }

    private val moodFeedCache = mutableMapOf<HomeMood, MoodFeedUiState>()

    private val playbackListener =
        PlaybackListener { snap ->
            playbackSnapshot = snap
            livePositionMs = snap.positionMs
            syncPositionTicker()
            maybeRecordLiveSessionPlay(snap, queueSnapshot)
        }

    private val queueListener =
        QueueListener { snap ->
            queueSnapshot = snap
            maybeRecordLiveSessionPlay(playbackSnapshot, snap)
        }

    private val connectionListener =
        PlaybackConnectionListener { state, error ->
            connectionState = state
            connectionError = error
        }

    init {
        playbackController.addListener(playbackListener)
        playbackController.addQueueListener(queueListener)
        playbackController.addConnectionListener(connectionListener)
        playbackController.connect()
        observeAudioQualityPreference()
        observeSongCacheVersion()
        observeTasteProfile()
        observeHistorySections()
        observeSearchHistory()
        observeLibrary()
        val initialTastePrefs = tasteRepository.currentPreferences()
        if (initialTastePrefs.setupCompleted || initialTastePrefs.setupSkipped) {
            loadHomeDiscovery(force = false)
        }
    }

    private fun observeTasteProfile() {
        viewModelScope.launch {
            tasteRepository.preferences.collect { prefs ->
                tasteState =
                    tasteState.copy(
                        preferencesLoaded = true,
                        preferences = prefs,
                        selection = tasteState.selection.copy(userName = prefs.userName),
                    )
            }
        }
        viewModelScope.launch {
            combine(
                tasteRepository.genres,
                tasteRepository.moods,
                tasteRepository.artists,
            ) { genres, moods, artists ->
                Triple(
                    genres.map { it.toOption() },
                    moods.map { it.toOption() },
                    artists.map { it.toOption() },
                )
            }.collect { (genres, moods, artists) ->
                tasteState =
                    tasteState.copy(
                        selectionLoaded = true,
                        selection =
                            tasteState.selection.copy(
                                genres = genres,
                                moods = moods,
                                artists = artists,
                            ),
                    )
            }
        }
    }

    // First-run taste setup and profile editing

    fun ensureTastePickerLoaded() {
        if (!tastePickerCatalogRequested) {
            tastePickerCatalogRequested = true
            tastePickerState = tastePickerState.copy(isLoadingCatalog = true)
            viewModelScope.launch {
                val catalog = tastePickerRepository.catalog()
                tastePickerState =
                    tastePickerState.copy(
                        isLoadingCatalog = false,
                        catalogLoaded = true,
                        catalog = catalog,
                    )
            }
        }
        if (!tastePickerArtistsRequested) {
            tastePickerArtistsRequested = true
            tastePickerState = tastePickerState.copy(isLoadingArtists = true)
            viewModelScope.launch {
                val artists = tastePickerRepository.artistSuggestions()
                tastePickerState =
                    tastePickerState.copy(
                        isLoadingArtists = false,
                        artistSuggestions = artists,
                    )
            }
        }
    }

    fun onTasteArtistQueryChanged(query: String) {
        tastePickerState = tastePickerState.copy(searchQuery = query)
        tasteArtistSearchController.onQueryChanged(query)
    }

    fun retryTasteArtistSearch() {
        tasteArtistSearchController.retry()
    }

    fun clearTasteSaveError() {
        if (tasteState.saveError != null) {
            tasteState = tasteState.copy(saveError = null)
        }
    }

    fun saveTasteSelection(
        selection: TasteSelection,
        fromSettings: Boolean,
        onSaved: () -> Unit = {},
    ) {
        if (tasteState.isSaving) return
        tasteState = tasteState.copy(isSaving = true, saveError = null)
        viewModelScope.launch {
            val result =
                if (fromSettings) {
                    tasteRepository.saveFromSettings(selection)
                } else {
                    tasteRepository.saveOnboarding(selection)
                }
            if (result.saved) {
                tasteState = tasteState.copy(isSaving = false, saveError = null)
                moodCache.clear()
                moodFeedCache.clear()
                if (!fromSettings) {
                    cachedHomeSections = emptyList()
                    cachedHomeOnlySections = emptyList()
                    cachedExploreSections = emptyList()
                    cachedPersonalSections = emptyList()
                    homeState =
                        homeState.copy(
                            selectedMood = HomeMood.ALL,
                            isLoading = true,
                            tracks = emptyList(),
                            sections = emptyList(),
                            errorMessage = null,
                        )
                }
                loadHomeDiscovery(force = true, mood = HomeMood.ALL, moodChanged = !fromSettings)
                onSaved()
            } else {
                tasteState =
                    tasteState.copy(
                        isSaving = false,
                        saveError =
                            result.errors.username
                                ?: result.errors.genres
                                ?: result.errors.moods
                                ?: result.errors.artists
                                ?: "Could not save your taste profile.",
                    )
            }
        }
    }

    fun skipTasteSetup(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val prefs = tasteRepository.skipSetup()
            tasteState = tasteState.copy(preferencesLoaded = true, preferences = prefs)
            if (!homeLoadedOnce) {
                loadHomeDiscovery(force = true)
            }
            onDone()
        }
    }

    fun dismissTasteInvite() {
        viewModelScope.launch {
            val prefs = tasteRepository.dismissInvite()
            tasteState = tasteState.copy(preferencesLoaded = true, preferences = prefs)
        }
    }

    private fun observeLibrary() {
        viewModelScope.launch {
            var previousRoomKeys: Set<String>? = null
            combine(
                libraryRepository.likedSongs,
                libraryRepository.customPlaylists,
                libraryRepository.likedPlaylists,
                libraryRepository.likedAlbums,
            ) { songs, custom, likedPl, likedAlb ->
                LibraryUiState(
                    likedSongs = songs,
                    customPlaylists = custom,
                    likedPlaylists = likedPl,
                    likedAlbums = likedAlb,
                )
            }.collect { next ->
                libraryState = next
                val roomKeys =
                    buildSet {
                        next.likedSongs.forEach { add(it.trackKey) }
                        next.likedAlbums.forEach { add("album:${it.albumId}") }
                        next.likedPlaylists.forEach { add("playlist:${it.playlistId}") }
                    }
                val removedFromRoom = previousRoomKeys?.minus(roomKeys).orEmpty()
                previousRoomKeys = roomKeys
                val updatedKeys = (likedTrackKeys - removedFromRoom) + roomKeys
                if (updatedKeys != likedTrackKeys) {
                    likedTrackKeys = updatedKeys
                    uiPrefs.edit().putStringSet(LIKED_TRACK_KEYS_PREF, likedTrackKeys).apply()
                }
            }
        }
    }

    private fun observeSearchHistory() {
        searchHistoryJob?.cancel()
        searchHistoryJob =
            viewModelScope.launch {
                app.searchHistoryRepository.observeRecentEntries().collect { entries ->
                    searchState = searchState.copy(history = entries)
                    prewarmArtwork(entries.map { it.artworkUrl }, ArtworkSizeTier.SMALL)
                }
            }
    }

    private fun observeSongCacheVersion() {
        viewModelScope.launch {
            combine(
                app.musicBackend.streamCacheVersion,
                playbackController.audioHeadCacheVersion,
            ) { streamVer, headVer ->
                streamVer + headVer
            }.collect { version ->
                songCacheVersion = version
            }
        }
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
            positionTickerJob =
                viewModelScope.launch {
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

    fun showMessage(text: String) {
        mainHandler.post { snackbarMessage = text }
    }

    /**
     * Queues display-tier artwork URLs (matching [selectArtworkUrlForTier] used
     * by `AnsimuzArtwork`) on the native artwork backend's background prewarm
     * worker. Duplicate/queued URLs are deduplicated by the backend.
     */
    private fun prewarmArtwork(
        urls: Iterable<String?>,
        vararg tiers: ArtworkSizeTier,
    ) {
        val resolved = LinkedHashSet<String>()
        for (url in urls) {
            if (url.isNullOrBlank()) continue
            for (tier in tiers) {
                val tierUrl = selectArtworkUrlForTier(url, tier) ?: continue
                resolved.add(tierUrl)
            }
        }
        if (resolved.isNotEmpty()) {
            app.artworkBackend.prewarm(resolved)
        }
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

    // Theme & settings

    private fun observeAudioQualityPreference() {
        viewModelScope.launch {
            audioQualityPreferences.currentPreference.collect { pref ->
                if (settingsState.audioQualityPreference != pref) {
                    settingsState = settingsState.copy(audioQualityPreference = pref)
                }
            }
        }
    }

    fun setAudioQualityPreference(preference: AudioQualityPreference) {
        audioQualityPreferences.setPreference(preference)
        settingsState = settingsState.copy(audioQualityPreference = preference)
    }

    private fun loadThemePreference(): ThemePreference {
        val raw = uiPrefs.getString("theme_preference", ThemePreference.SYSTEM.name)
        return ThemePreference.entries.firstOrNull { it.name == raw } ?: ThemePreference.SYSTEM
    }

    fun setThemePreference(preference: ThemePreference) {
        uiPrefs.edit().putString("theme_preference", preference.name).apply()
        settingsState = settingsState.copy(themePreference = preference)
    }

    fun refreshResolverStatus() {
        if (settingsState.isLoadingStatus) return
        settingsState = settingsState.copy(isLoadingStatus = true, statusError = null)
        app.musicBackend.initialize().whenComplete { status, err ->
            mainHandler.post {
                if (err != null) {
                    settingsState =
                        settingsState.copy(
                            isLoadingStatus = false,
                            statusError = "Backend status unavailable.",
                        )
                } else {
                    settingsState =
                        settingsState.copy(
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

    // Home discovery (real YouTube Music data, zero fabricated items)

    fun selectHomeMood(mood: HomeMood) {
        if (homeState.selectedMood == mood && (homeState.tracks.isNotEmpty() || homeState.sections.isNotEmpty())) return
        if (mood == HomeMood.ALL && cachedHomeSections.isNotEmpty()) {
            homeState =
                homeState.copy(
                    selectedMood = mood,
                    sections = cachedHomeSections,
                    tracks = moodCache[HomeMood.ALL].orEmpty(),
                    isLoading = false,
                    errorMessage = null,
                )
            return
        }
        val cachedMood = moodFeedCache[mood]
        if (cachedMood != null &&
            mood != HomeMood.ALL &&
            cachedMood.hasContent &&
            cachedMood.isFresh(System.currentTimeMillis())
        ) {
            homeState =
                homeState.copy(
                    selectedMood = mood,
                    tracks = cachedMood.heroTracks,
                    sections = cachedMood.sections,
                    isLoading = false,
                    errorMessage = null,
                )
            return
        }
        // Tab switches read the persisted mood feed first
        // only the explicit refresh control forces a new Monochrome/InnerTube request.
        homeState = homeState.copy(selectedMood = mood)
        loadHomeDiscovery(force = false, mood = mood, moodChanged = true)
    }

    fun loadHomeDiscovery(
        force: Boolean,
        mood: HomeMood = homeState.selectedMood,
        moodChanged: Boolean = false,
    ) {
        if (!moodChanged && homeLoadedOnce && !force && mood == homeState.selectedMood) return
        // A manual refresh also re-reads local history so newly played songs show up.
        if (force && mood == HomeMood.ALL) refreshHistorySections()
        homeLoadedOnce = true
        if (mood == HomeMood.ALL) {
            homeState = homeState.copy(selectedMood = mood, isLoading = true, errorMessage = null)
            loadRichHomeFeed(force)
            return
        }
        homeState =
            if (moodChanged) {
                homeState.copy(
                    selectedMood = mood,
                    isLoading = true,
                    errorMessage = null,
                    tracks = emptyList(),
                    sections = emptyList(),
                )
            } else {
                homeState.copy(
                    selectedMood = mood,
                    isLoading = true,
                    errorMessage = null,
                )
            }
        loadMoodFeed(mood, force)
    }

    /**
     * Mood tabs are populated from one bounded Monochrome catalog search:
     * matched songs drive the existing `<Mood> Picks` hero carousel plus a
     * `More <Mood> Songs` row, and release metadata drives a `<Mood> Albums`
     * row. Album songs are still fetched lazily only after the listener opens
     * an album, and the repository persists each tab so revisits cost no
     * network.
     */
    private fun loadMoodFeed(
        mood: HomeMood,
        force: Boolean,
    ) {
        app.musicBackend
            .searchMoodFeedJson(mood.query, MOOD_FEED_LIMIT, force)
            .whenComplete { rawJson, err ->
                mainHandler.post {
                    if (homeState.selectedMood != mood) return@post
                    if (err != null) {
                        val stale = moodFeedCache[mood]
                        if (stale != null && stale.hasContent) {
                            homeState =
                                homeState.copy(
                                    isLoading = false,
                                    tracks = stale.heroTracks,
                                    sections = stale.sections,
                                    errorMessage = null,
                                )
                            showMessage("Unable to refresh ${mood.label.lowercase()}. Showing cached feed.")
                        } else {
                            homeState =
                                homeState.copy(
                                    isLoading = false,
                                    errorMessage =
                                        "Unable to load ${mood.label.lowercase()} songs. " +
                                            "Check your connection.",
                                )
                        }
                        return@post
                    }
                    val parsed = rawJson?.let(::parseHomeFeedEnvelope)
                    if (parsed == null) {
                        val stale = moodFeedCache[mood]
                        if (stale != null && stale.hasContent) {
                            homeState =
                                homeState.copy(
                                    isLoading = false,
                                    tracks = stale.heroTracks,
                                    sections = stale.sections,
                                    errorMessage = null,
                                )
                        } else {
                            homeState =
                                homeState.copy(
                                    isLoading = false,
                                    errorMessage = "Unable to load ${mood.label.lowercase()} songs.",
                                )
                        }
                        return@post
                    }
                    val expiresAt =
                        parsed.expiresAtEpochMs
                            ?: (System.currentTimeMillis() + HomeFeedRepository.MOOD_FEED_TTL_MS)
                    val moodState =
                        buildMoodFeedState(mood, parsed.sections).copy(expiresAtEpochMs = expiresAt)
                    // An empty or song-less result is not pinned as fresh so a
                    // transient match failure can recover on the next visit.
                    val hasSongs = moodState.heroTracks.isNotEmpty()
                    if (moodState.hasContent && hasSongs) {
                        moodFeedCache[mood] = moodState
                    } else if (!moodState.hasContent) {
                        val stale = moodFeedCache[mood]
                        if (stale != null && stale.hasContent) {
                            homeState =
                                homeState.copy(
                                    isLoading = false,
                                    tracks = stale.heroTracks,
                                    sections = stale.sections,
                                    errorMessage = null,
                                )
                            return@post
                        }
                    }
                    homeState =
                        homeState.copy(
                            isLoading = false,
                            tracks = moodState.heroTracks,
                            sections = moodState.sections,
                            errorMessage = null,
                        )
                    prewarmArtwork(
                        moodState.heroTracks.mapNotNull { it.artworkUrl },
                        ArtworkSizeTier.MEDIUM,
                    )
                    prewarmArtwork(
                        moodState.sections.flatMap { it.items }.mapNotNull { it.artworkUrl },
                        ArtworkSizeTier.SMALL,
                        ArtworkSizeTier.MEDIUM,
                    )
                }
            }
    }

    /**
     * Splits the repository's mood sections into the existing presentation
     * contract: the first [MOOD_HERO_TRACKS] matched songs drive the hero
     * carousel, the remainder becomes the `More <Mood> Songs` row (hidden
     * while sparse), and album metadata becomes the `<Mood> Albums` row.
     */
    private fun buildMoodFeedState(
        mood: HomeMood,
        sections: List<HomeFeedSection>,
    ): MoodFeedUiState {
        val songs =
            sections
                .filter { it.layout == HomeSectionLayout.SONG_LIST }
                .flatMap { it.items }
                .distinctBy { it.id }
        val hero = songs.take(MOOD_HERO_TRACKS).mapNotNull { it.toSearchResult() }
        val moreSongs = songs.drop(MOOD_HERO_TRACKS)
        val epIds = HashSet<String>()
        val eps =
            sections
                .filter {
                    it.layout == HomeSectionLayout.ALBUM_ROW &&
                        isMoodEpSectionTitle(it.title)
                }.flatMap { it.items }
                .distinctBy { it.id }
                .onEach { epIds.add(it.id) }
        val albums =
            sections
                .filter {
                    it.layout == HomeSectionLayout.ALBUM_ROW &&
                        !isMoodEpSectionTitle(it.title)
                }.flatMap { it.items }
                .distinctBy { it.id }
                .filterNot { it.id in epIds }
        val label = mood.label
        val outSections =
            buildList {
                if (moreSongs.size >= MOOD_MORE_SONGS_MIN_ITEMS) {
                    add(
                        HomeFeedSection(
                            title = "More $label Songs",
                            layout = HomeSectionLayout.SONG_LIST,
                            items = moreSongs,
                        ),
                    )
                }
                if (eps.isNotEmpty()) {
                    add(
                        HomeFeedSection(
                            title = "$label EP's",
                            layout = HomeSectionLayout.ALBUM_ROW,
                            items = eps,
                        ),
                    )
                }
                if (albums.isNotEmpty()) {
                    add(
                        HomeFeedSection(
                            title = "$label Albums",
                            layout = HomeSectionLayout.ALBUM_ROW,
                            items = albums,
                        ),
                    )
                }
            }
        return MoodFeedUiState(heroTracks = hero, sections = outSections, expiresAtEpochMs = 0L)
    }

    private fun isMoodEpSectionTitle(title: String): Boolean {
        val clean = title.trim()
        return clean.equals(HomeFeedRepository.MOOD_EPS_SECTION_TITLE, ignoreCase = true) ||
            clean.equals("EPs", ignoreCase = true)
    }

    /**
     * Loads the online part of Home through the Room-backed feed repository.
     * A fresh cached generation renders with no network request and an expired one
     * is regenerated once, seeded by the listener's recent history.
     */
    private fun loadRichHomeFeed(forceRefresh: Boolean = false) {
        val gen = ++homeFeedGeneration
        homePartDone = false
        explorePartDone = false
        homePartFailed = false
        explorePartFailed = false

        app.homeFeedRepository.load(forceRefresh).whenComplete { feed, err ->
            mainHandler.post {
                if (gen != homeFeedGeneration || homeState.selectedMood != HomeMood.ALL) return@post
                homePartDone = true
                explorePartDone = true
                if (err != null || feed == null) {
                    homePartFailed = true
                    explorePartFailed = true
                    publishMergedHomeFeed()
                    return@post
                }
                val homeParsed = feed.homeJson?.let(::parseHomeFeedEnvelope)
                val exploreParsed = feed.exploreJson?.let(::parseHomeFeedEnvelope)
                cachedHomeOnlySections = homeParsed?.sections.orEmpty()
                cachedExploreSections = exploreParsed?.sections.orEmpty()
                cachedPersonalSections =
                    feed.personalSectionsJson
                        ?.let(::parseHomeFeedEnvelope)
                        ?.sections
                        .orEmpty()
                homePartFailed = homeParsed == null
                explorePartFailed = exploreParsed == null
                publishMergedHomeFeed()
            }
        }
    }

    private fun publishMergedHomeFeed() {
        val songSections =
            cachedHomeOnlySections.filter {
                it.layout == HomeSectionLayout.SONG_LIST || it.layout == HomeSectionLayout.SONG_ROW
            }
        val playlistSections =
            cachedHomeOnlySections.filter {
                it.layout == HomeSectionLayout.PLAYLIST_ROW
            }
        val personalSections = cachedHistorySections + cachedPersonalSections
        val orderedSections =
            mergeAllHomeSections(
                historySections = cachedHistorySections,
                generatedSections = cachedPersonalSections + songSections + cachedExploreSections + playlistSections,
            )
        val allDone = homePartDone && explorePartDone
        val allFailed = allDone && homePartFailed && explorePartFailed && orderedSections.isEmpty()
        val hasPersonal = personalSections.isNotEmpty()

        if (orderedSections.isNotEmpty()) {
            // Keep the online "Top Picks for You" hero distinct from lower
            // shelves such as "Song mixes" even when personal history exists.
            val personalTitleKeys =
                personalSections
                    .map { it.title.trim().lowercase() }
                    .toSet()
            val partitioned =
                partitionHeroAndSections(
                    orderedSections = orderedSections,
                    personalTitleKeys = personalTitleKeys,
                )
            val heroTracks = partitioned.heroTracks
            val finalSections = orderHomeDisplaySections(partitioned.sections)
            cachedHomeSections = finalSections
            moodCache[HomeMood.ALL] = heroTracks
            if (homeState.selectedMood == HomeMood.ALL) {
                homeState =
                    homeState.copy(
                        isLoading = false,
                        tracks = heroTracks,
                        sections = finalSections,
                        errorMessage = null,
                        hasPersonalRows = hasPersonal,
                    )
            } else {
                homeState = homeState.copy(hasPersonalRows = hasPersonal)
            }
            prewarmArtwork(
                finalSections.flatMap { it.items }.mapNotNull { it.artworkUrl },
                ArtworkSizeTier.SMALL,
                ArtworkSizeTier.MEDIUM,
            )
        } else if (allDone && homeState.selectedMood == HomeMood.ALL) {
            homeState =
                homeState.copy(
                    isLoading = false,
                    errorMessage =
                        if (allFailed) {
                            "Unable to load home feed. Check your connection."
                        } else {
                            "Unable to load YouTube Music home feed."
                        },
                )
        }
    }

    private fun observeHistorySections() {
        historyJob?.cancel()
        historyJob =
            viewModelScope.launch {
                app.listeningHistoryReader.observeHomeRows().collect { rows ->
                    latestRoomRows = rows
                    tasteState =
                        tasteState.copy(
                            historyLoaded = true,
                            hasListeningHistory = !rows.isEmpty,
                        )
                    if (!homeLoadedOnce && tasteState.preferencesLoaded && !tasteState.shouldForceSetup) {
                        loadHomeDiscovery(force = false)
                    }
                    // Cached history rows must show their artwork at once on cold start.
                    prewarmArtwork(
                        (rows.speedDial + rows.recentlyPlayed + rows.onRepeat).map { it.artworkUrl },
                        ArtworkSizeTier.SMALL,
                        ArtworkSizeTier.MEDIUM,
                    )
                    rebuildHistorySectionsAndPublish()
                }
            }
    }

    private fun refreshHistorySections() {
        viewModelScope.launch {
            val rows =
                runCatching { app.listeningHistoryReader.loadHomeRows() }.getOrNull()
                    ?: return@launch
            latestRoomRows = rows
            tasteState =
                tasteState.copy(
                    historyLoaded = true,
                    hasListeningHistory = !rows.isEmpty,
                )
            // Cached history rows must show their artwork at once on cold start.
            prewarmArtwork(
                (rows.speedDial + rows.recentlyPlayed + rows.onRepeat).map { it.artworkUrl },
                ArtworkSizeTier.SMALL,
                ArtworkSizeTier.MEDIUM,
            )
            rebuildHistorySectionsAndPublish()
        }
    }

    private fun maybeRecordLiveSessionPlay(
        playbackSnap: PlaybackSnapshot,
        queueSnap: QueueSnapshot,
    ) {
        val stream = playbackSnap.activeStream ?: return
        if (!playbackSnap.isPlaying || playbackSnap.streamGeneration <= 0L) return
        if (playbackSnap.streamGeneration == lastLiveSessionStreamGeneration) return

        val entry = queueSnap.currentEntry
        val streamVid = stream.videoId?.trim()?.takeIf { it.isNotEmpty() }
        val entryVid = entry?.let(::extractVideoId)
        if (streamVid != null && entryVid != null && streamVid != entryVid) {
            return
        }
        val videoId = entryVid ?: streamVid ?: return
        val title =
            entry?.title?.trim()?.takeIf { it.isNotEmpty() }
                ?: stream.title?.trim()?.takeIf { it.isNotEmpty() }
                ?: return
        val artist = entry?.artist?.trim().orEmpty()
        val artworkUrl = entry?.artworkUri?.trim().orEmpty()

        lastLiveSessionStreamGeneration = playbackSnap.streamGeneration
        val row =
            TrackPlayRow(
                videoId = videoId,
                title = title,
                artist = artist,
                artworkUrl = artworkUrl,
                playCount = 1,
                lastPlayedAtEpochMs = System.currentTimeMillis(),
            )
        sessionRecentPlays =
            (listOf(row) + sessionRecentPlays.filterNot { it.videoId == videoId })
                .take(ListeningHistoryRepository.MAX_RECENT_ITEMS)
        prewarmArtwork(
            listOf(artworkUrl),
            ArtworkSizeTier.SMALL,
            ArtworkSizeTier.MEDIUM,
        )
        rebuildHistorySectionsAndPublish()
    }

    private fun extractVideoId(entry: QueueEntry): String? {
        val direct = entry.mediaId?.trim()?.takeIf { it.isNotEmpty() }
        if (direct != null) return direct
        val raw = entry.sourceUrl
        if (!raw.contains("v=")) return null
        return raw
            .substringAfter("v=", "")
            .substringBefore('&')
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun rebuildHistorySectionsAndPublish() {
        cachedHistorySections = buildLocalHistorySections(latestRoomRows, sessionRecentPlays)
        publishMergedHomeFeed()
    }

    private data class ParsedFeedEnvelope(
        val sections: List<HomeFeedSection>,
        val cacheStatus: String,
        val expiresAtEpochMs: Long? = null,
    )

    private fun parseHomeFeedEnvelope(rawJson: String): ParsedFeedEnvelope? =
        runCatching {
            val root = org.json.JSONObject(rawJson)
            if (!root.optBoolean("ok", false)) return null
            val cacheStatus = root.optString("cacheStatus", "MISS")
            val expiresAt = root.optLong("expiresAtEpochMs", 0L).takeIf { it > 0L }
            val sections = parseHomeFeedSections(root)
            ParsedFeedEnvelope(sections = sections, cacheStatus = cacheStatus, expiresAtEpochMs = expiresAt)
        }.getOrNull()

    private fun parseHomeFeedSections(root: org.json.JSONObject): List<HomeFeedSection> {
        val arr = root.optJSONArray("sections") ?: return emptyList()
        val sections = mutableListOf<HomeFeedSection>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val title = s.optString("title").trim()
            val layout =
                when (s.optString("layout")) {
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
                val kind =
                    when (obj.optString("kind")) {
                        "song" -> HomeItemKind.SONG
                        "album" -> HomeItemKind.ALBUM
                        "playlist" -> HomeItemKind.PLAYLIST
                        else -> continue
                    }
                val artistsArr = obj.optJSONArray("artists")
                val artistNames =
                    buildList {
                        if (artistsArr != null) {
                            for (k in 0 until artistsArr.length()) {
                                val name = artistsArr.optJSONObject(k)?.optString("name")?.trim()
                                if (!name.isNullOrEmpty()) add(name)
                            }
                        }
                    }.joinToString(", ")
                val artworkUrl = obj.optString("artworkUrl").takeIf { it.startsWith("https://", ignoreCase = true) }
                val sourceUrl = obj.optString("sourceUrl").takeIf { it.startsWith("https://", ignoreCase = true) }
                val durationMs =
                    if (obj.has("durationMs") &&
                        !obj.isNull("durationMs")
                    ) {
                        obj.optLong("durationMs")
                    } else {
                        null
                    }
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

    // Search

    fun onSearchQueryChanged(newQuery: String) {
        searchState = searchState.copy(query = newQuery)
        searchDebounceJob?.cancel()
        val trimmed = newQuery.trim()
        if (trimmed.isEmpty()) {
            searchClient.cancelActiveSearch()
            searchState =
                searchState.copy(
                    isLoading = false,
                    hasSearched = false,
                    results = emptyList(),
                    artistResults = emptyList(),
                    albumResults = emptyList(),
                    mixedResults = emptyList(),
                    errorMessage = null,
                )
            return
        }
        searchDebounceJob =
            viewModelScope.launch {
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
            searchState =
                searchState.copy(
                    isLoading = false,
                    hasSearched = false,
                    results = emptyList(),
                    artistResults = emptyList(),
                    albumResults = emptyList(),
                    mixedResults = emptyList(),
                    errorMessage = null,
                )
            return
        }
        executeSearch(trimmed, searchState.provider)
    }

    private fun executeSearch(
        query: String,
        provider: MusicProvider,
    ) {
        searchState = searchState.copy(isLoading = true, hasSearched = true, errorMessage = null)
        searchClient
            .searchTracks(query, provider, MusicSearchClient.DEFAULT_SEARCH_LIMIT)
            .whenComplete { resp, err ->
                mainHandler.post {
                    if (err != null) {
                        searchState =
                            searchState.copy(
                                isLoading = false,
                                errorMessage = "Search failed. Please try again.",
                            )
                        return@post
                    }
                    if (resp.error?.errorType == MusicSearchErrorType.CANCELLED) {
                        return@post
                    }
                    if (!resp.isSuccess) {
                        searchState =
                            searchState.copy(
                                isLoading = false,
                                results = emptyList(),
                                artistResults = emptyList(),
                                albumResults = emptyList(),
                                mixedResults = emptyList(),
                                errorMessage = resp.error?.message ?: "Search failed.",
                            )
                    } else {
                        val updatedRecent =
                            (
                                listOf(query) +
                                    homeState.recentQueries.filterNot {
                                        it.equals(query, ignoreCase = true)
                                    }
                            ).take(6)
                        homeState = homeState.copy(recentQueries = updatedRecent)
                        searchState =
                            searchState.copy(
                                isLoading = false,
                                results = resp.results,
                                artistResults = resp.artistResults,
                                albumResults = resp.albumResults,
                                mixedResults = resp.mixedResults,
                                errorMessage = null,
                            )
                        prewarmArtwork(
                            resp.results.map { it.artworkUrl } + resp.albumResults.map { it.artworkUrl },
                            ArtworkSizeTier.SMALL,
                        )
                        prewarmArtwork(
                            resp.artistResults.map { it.artworkUrl },
                            ArtworkSizeTier.LARGE,
                        )
                    }
                }
            }
    }

    fun playSearchResult(
        result: MusicSearchResult,
        contextResults: List<MusicSearchResult> = listOf(result),
        contextType: PlaybackContextType = PlaybackContextType.SEARCH_PLAYBACK,
    ) {
        playSearchResultInternal(
            result = result,
            contextResults = contextResults,
            contextType = contextType,
            recordSearchHistory = false,
        )
    }

    /**
     * Plays a track intentionally selected from Search results and records it
     * in Search History only if playback initiation succeeds.
     */
    fun playSearchResultFromSearch(
        result: MusicSearchResult,
        contextResults: List<MusicSearchResult> = listOf(result),
    ) {
        playSearchResultInternal(
            result = result,
            contextResults = contextResults,
            contextType = PlaybackContextType.SEARCH_PLAYBACK,
            recordSearchHistory = true,
        )
    }

    /**
     * Replays a persisted track from Search History through the existing
     * playback path and updates its recency when playback is initiated.
     */
    fun playSearchHistoryEntry(entry: SearchHistoryEntry) {
        val result = entry.toMusicSearchResult()
        if (result == null || !result.isPlayable) {
            showMessage("Track is unavailable.")
            return
        }
        playSearchResultInternal(
            result = result,
            contextResults = listOf(result),
            contextType = PlaybackContextType.STANDALONE_SONG,
            recordSearchHistory = true,
        )
    }

    /** Deletes a single entry from persistent Search History. */
    fun removeSearchHistoryEntry(entry: SearchHistoryEntry) {
        viewModelScope.launch {
            app.searchHistoryRepository.removeEntry(entry.historyKey)
        }
    }

    /** Records a verified Artist tapped from active Search results into Search History. */
    fun recordSearchArtistSelection(artistId: String) {
        val cleanId = artistId.trim()
        if (cleanId.isEmpty()) return
        val artist =
            searchState.artistResults.firstOrNull { it.artistId == cleanId }
                ?: searchState.mixedResults
                    .asSequence()
                    .filterIsInstance<MusicSearchFeedItem.Artist>()
                    .map { it.artist }
                    .firstOrNull { it.artistId == cleanId }
                ?: return
        viewModelScope.launch {
            app.searchHistoryRepository.recordArtistSelection(artist)
        }
    }

    /** Records an Album or EP tapped from active Search results into Search History. */
    fun recordSearchAlbumSelection(albumId: String) {
        val cleanId = albumId.trim()
        if (cleanId.isEmpty()) return
        val album =
            searchState.albumResults.firstOrNull { it.albumId == cleanId }
                ?: searchState.mixedResults
                    .asSequence()
                    .filterIsInstance<MusicSearchFeedItem.Album>()
                    .map { it.album }
                    .firstOrNull { it.albumId == cleanId }
                ?: return
        viewModelScope.launch {
            app.searchHistoryRepository.recordAlbumSelection(album)
        }
    }

    /** Updates recency for an existing Search History item when reopened from History. */
    fun bumpSearchHistoryEntry(entry: SearchHistoryEntry) {
        viewModelScope.launch {
            app.searchHistoryRepository.bumpEntry(entry)
        }
    }

    private fun playSearchResultInternal(
        result: MusicSearchResult,
        contextResults: List<MusicSearchResult>,
        contextType: PlaybackContextType,
        recordSearchHistory: Boolean,
    ) {
        if (!result.isPlayable) {
            showMessage("Spotify results are metadata-only on Android.")
            return
        }
        val key = "${result.provider.id}:${result.providerId ?: result.title}"
        val updatedRecents =
            (
                listOf(result) +
                    homeState.recentTracks.filterNot {
                        "${it.provider.id}:${it.providerId ?: it.title}" == key
                    }
            ).take(8)
        homeState = homeState.copy(recentTracks = updatedRecents)
        prewarmArtwork(
            listOf(result.artworkUrl),
            ArtworkSizeTier.SMALL,
            ArtworkSizeTier.HERO,
        )
        val startIndex = contextResults.indexOfFirst { it == result }
        val playFuture: java.util.concurrent.CompletableFuture<*> =
            if (contextResults.size > 1 && startIndex >= 0) {
                searchClient.playSearchResults(
                    contextResults,
                    startIndex,
                    playbackController,
                    contextType = contextType,
                )
            } else {
                val singleType =
                    if (contextType.isProtectedCollection) contextType else PlaybackContextType.STANDALONE_SONG
                searchClient.playSearchResult(result, playbackController, contextType = singleType)
            }
        attachSearchHistoryRecording(
            result = result,
            playbackFuture = playFuture,
            recordSearchHistory = recordSearchHistory,
            scope = viewModelScope,
            repository = app.searchHistoryRepository,
        ) { err ->
            val cause = (err as? java.util.concurrent.CompletionException)?.cause ?: err
            val msg =
                (cause as? MusicSearchException)?.error?.message
                    ?: "Could not start playback."
            showMessage(msg)
        }
    }

    fun addSearchResultToQueue(result: MusicSearchResult) {
        if (!result.isPlayable) {
            showMessage("Metadata-only tracks cannot be queued.")
            return
        }
        searchClient
            .addSearchResultToQueue(
                result,
                playbackController,
                contextType = PlaybackContextType.MANUAL_QUEUE,
            ).whenComplete { _, err ->
                if (err != null) {
                    showMessage("Could not add track to queue.")
                } else {
                    showMessage("Added \"${result.title}\" to queue.")
                }
            }
    }

    // Catalog

    fun dismissArtistPicker() {
        artistResolveRequestId++
        artistPickerState = null
    }

    fun openArtistRef(
        artist: CatalogArtistRef,
        onNavigateToArtist: (String) -> Unit,
    ) {
        artistPickerState = null
        val requestId = ++artistResolveRequestId
        val directId = artist.artistId?.trim()?.takeIf { it.isNotEmpty() }
        if (directId != null) {
            onNavigateToArtist(directId)
            return
        }
        val cleanName = artist.name.trim()
        if (cleanName.isEmpty()) return
        catalogClient.resolveArtistIdByName(cleanName).whenComplete { resolvedId, _ ->
            mainHandler.post {
                if (requestId != artistResolveRequestId) return@post
                val cleanResolved = resolvedId?.trim()?.takeIf { it.isNotEmpty() }
                if (cleanResolved != null) {
                    onNavigateToArtist(cleanResolved)
                } else {
                    showMessage("Could not open artist \"$cleanName\".")
                }
            }
        }
    }

    fun openTrackArtists(
        artists: List<CatalogArtistRef>,
        onNavigateToArtist: (String) -> Unit,
    ) {
        val candidates = ArtistNameSupport.expandArtistRefs(artists)
        handleResolvedArtistCandidates(
            candidates = candidates,
            onNavigateToArtist = onNavigateToArtist,
        )
    }

    fun openPlayerArtist(
        entry: QueueEntry?,
        fallbackArtistText: String,
        onNavigateToArtist: (String) -> Unit,
    ) {
        val videoId =
            entry?.mediaId?.trim()?.takeIf { it.isNotEmpty() }
                ?: SongAboutParser.extractYouTubeVideoId(entry?.sourceUrl)
        val rawArtist = fallbackArtistText.takeIf { it.isNotBlank() } ?: entry?.artist.orEmpty()
        val requestId = ++artistResolveRequestId
        if (videoId != null) {
            catalogClient.getTrackArtists(videoId).whenComplete { resolved, _ ->
                mainHandler.post {
                    if (requestId != artistResolveRequestId) return@post
                    val candidates =
                        ArtistNameSupport
                            .expandArtistRefs(resolved.orEmpty())
                            .ifEmpty { ArtistNameSupport.parseFallbackArtists(rawArtist) }
                    handleResolvedArtistCandidates(
                        candidates = candidates,
                        onNavigateToArtist = onNavigateToArtist,
                    )
                }
            }
        } else {
            val candidates = ArtistNameSupport.parseFallbackArtists(rawArtist)
            handleResolvedArtistCandidates(
                candidates = candidates,
                onNavigateToArtist = onNavigateToArtist,
            )
        }
    }

    private fun handleResolvedArtistCandidates(
        candidates: List<CatalogArtistRef>,
        onNavigateToArtist: (String) -> Unit,
    ) {
        when (candidates.size) {
            0 -> showMessage("Artist details are unavailable.")
            1 -> openArtistRef(candidates.first(), onNavigateToArtist)
            else -> {
                val requestId = artistResolveRequestId
                artistPickerState = ArtistPickerUiState(artists = candidates)
                catalogClient.enrichArtistProfiles(candidates).whenComplete { enriched, _ ->
                    mainHandler.post {
                        if (requestId != artistResolveRequestId || artistPickerState == null) return@post
                        if (!enriched.isNullOrEmpty()) {
                            artistPickerState = ArtistPickerUiState(artists = enriched)
                        }
                    }
                }
            }
        }
    }

    fun loadArtist(
        artistId: String,
        force: Boolean = false,
    ) {
        if (!force && artistState.artistId == artistId && (artistState.artist != null || artistState.isLoading)) {
            return
        }
        artistState = ArtistUiState(artistId = artistId, isLoading = true)
        catalogClient.getArtist(artistId).whenComplete { resp, err ->
            mainHandler.post {
                if (artistState.artistId != artistId) return@post
                if (resp?.error?.errorType == MusicCatalogErrorType.CANCELLED) return@post
                if (err != null || !resp.isSuccess) {
                    artistState =
                        artistState.copy(
                            isLoading = false,
                            errorMessage = resp?.error?.message ?: "Could not load artist.",
                        )
                } else {
                    artistState =
                        artistState.copy(
                            isLoading = false,
                            artist = resp.data,
                            errorMessage = null,
                        )
                    resp.data?.let { artist ->
                        prewarmArtwork(
                            listOf(artist.artworkUrl),
                            ArtworkSizeTier.LARGE,
                        )
                        prewarmArtwork(
                            artist.topTracks.map { it.artworkUrl },
                            ArtworkSizeTier.SMALL,
                        )
                        prewarmArtwork(
                            (artist.eps + artist.albums + artist.singles).map { it.artworkUrl },
                            ArtworkSizeTier.MEDIUM,
                        )
                    }
                }
            }
        }
    }

    fun loadAllArtistReleases(section: ArtistReleaseSection) {
        val artist = artistState.artist ?: return
        if (artistState.isLoadingReleases) return
        val (browseId, params) =
            when (section) {
                ArtistReleaseSection.EPS -> artist.epsBrowseId to artist.epsParams
                ArtistReleaseSection.ALBUMS -> artist.albumsBrowseId to artist.albumsParams
                ArtistReleaseSection.SINGLES -> artist.singlesBrowseId to artist.singlesParams
            }
        artistState = artistState.copy(isLoadingReleases = true)
        catalogClient
            .getArtistAlbums(
                artistId = artist.artistId,
                limit = 50,
                browseId = browseId,
                params = params,
                section = section,
            ).whenComplete { resp, _ ->
                mainHandler.post {
                    if (artistState.artistId != artist.artistId) return@post
                    if (resp?.error?.errorType == MusicCatalogErrorType.CANCELLED) {
                        artistState = artistState.copy(isLoadingReleases = false)
                        return@post
                    }
                    if (resp != null && resp.isSuccess && resp.data != null) {
                        artistState =
                            when (section) {
                                ArtistReleaseSection.EPS ->
                                    artistState.copy(isLoadingReleases = false, allEps = resp.data.items)
                                ArtistReleaseSection.ALBUMS ->
                                    artistState.copy(isLoadingReleases = false, allAlbums = resp.data.items)
                                ArtistReleaseSection.SINGLES ->
                                    artistState.copy(isLoadingReleases = false, allSingles = resp.data.items)
                            }
                        prewarmArtwork(
                            resp.data.items.map { it.artworkUrl },
                            ArtworkSizeTier.MEDIUM,
                        )
                    } else {
                        artistState = artistState.copy(isLoadingReleases = false)
                        showMessage(resp?.error?.message ?: "Could not load more releases.")
                    }
                }
            }
    }

    fun loadAlbum(
        albumId: String,
        force: Boolean = false,
    ) {
        if (!force && albumState.albumId == albumId && (albumState.album != null || albumState.isLoading)) {
            return
        }
        albumState = AlbumUiState(albumId = albumId, isLoading = true)
        catalogClient.getAlbum(albumId).whenComplete { resp, err ->
            mainHandler.post {
                if (albumState.albumId != albumId) return@post
                if (resp?.error?.errorType == MusicCatalogErrorType.CANCELLED) return@post
                if (err != null || !resp.isSuccess) {
                    albumState =
                        albumState.copy(
                            isLoading = false,
                            errorMessage = resp?.error?.message ?: "Could not load album.",
                        )
                } else {
                    albumState =
                        albumState.copy(
                            isLoading = false,
                            album = resp.data,
                            errorMessage = null,
                        )
                    resp.data?.let { album ->
                        prewarmArtwork(
                            listOf(album.artworkUrl),
                            ArtworkSizeTier.LARGE,
                        )
                        prewarmArtwork(
                            album.tracks.map { it.artworkUrl },
                            ArtworkSizeTier.SMALL,
                        )
                    }
                }
            }
        }
    }

    fun loadPlaylist(
        playlistId: String,
        force: Boolean = false,
    ) {
        if (!force &&
            playlistState.playlistId == playlistId &&
            (playlistState.playlist != null || playlistState.isLoading)
        ) {
            return
        }
        playlistState = PlaylistUiState(playlistId = playlistId, isLoading = true)
        val requestId = ++playlistDetailRequestId
        playlistPageRequestId += 1L
        catalogClient
            .getPlaylist(playlistId, limit = PLAYLIST_PAGE_SIZE, offset = 0)
            .whenComplete { resp, err ->
                mainHandler.post {
                    if (requestId != playlistDetailRequestId || playlistState.playlistId != playlistId) return@post
                    if (resp?.error?.errorType == MusicCatalogErrorType.CANCELLED) return@post
                    if (err != null || !resp.isSuccess) {
                        playlistState =
                            playlistState.copy(
                                isLoading = false,
                                errorMessage = resp?.error?.message ?: "Could not load playlist.",
                            )
                    } else {
                        playlistState =
                            playlistState.copy(
                                isLoading = false,
                                playlist = resp.data,
                                errorMessage = null,
                                paginationError = null,
                            )
                        resp.data?.let { playlist ->
                            prewarmArtwork(
                                listOf(playlist.artworkUrl),
                                ArtworkSizeTier.LARGE,
                            )
                            prewarmArtwork(
                                playlist.tracks.map { it.artworkUrl },
                                ArtworkSizeTier.SMALL,
                            )
                        }
                    }
                }
            }
    }

    fun loadMorePlaylistTracks() {
        val current = playlistState.playlist ?: return
        val nextOffset = current.nextOffset ?: return
        if (!current.hasMore || playlistState.isLoadingMore) return
        val playlistId = current.playlistId
        val pageRequestId = ++playlistPageRequestId
        playlistState = playlistState.copy(isLoadingMore = true, paginationError = null)
        catalogClient
            .getPlaylistPage(playlistId, limit = PLAYLIST_PAGE_SIZE, offset = nextOffset)
            .whenComplete { resp, err ->
                mainHandler.post {
                    if (pageRequestId != playlistPageRequestId || playlistState.playlistId != playlistId) return@post
                    if (resp?.error?.errorType == MusicCatalogErrorType.CANCELLED) {
                        playlistState = playlistState.copy(isLoadingMore = false)
                        return@post
                    }
                    if (err != null || resp == null || !resp.isSuccess || resp.data == null) {
                        playlistState =
                            playlistState.copy(
                                isLoadingMore = false,
                                paginationError = resp?.error?.message ?: "Failed to load more tracks.",
                            )
                    } else {
                        val latest = playlistState.playlist ?: return@post
                        if (latest.tracks.size != nextOffset || resp.data.offset != nextOffset) {
                            playlistState = playlistState.copy(isLoadingMore = false)
                            return@post
                        }
                        val merged =
                            latest.copy(
                                tracks = latest.tracks + resp.data.tracks,
                                hasMore = resp.data.hasMore,
                                nextOffset = resp.data.nextOffset,
                                offset = resp.data.offset,
                            )
                        playlistState =
                            playlistState.copy(
                                isLoadingMore = false,
                                playlist = merged,
                                paginationError = null,
                            )
                        prewarmArtwork(
                            resp.data.tracks.map { it.artworkUrl },
                            ArtworkSizeTier.SMALL,
                        )
                    }
                }
            }
    }

    fun playCatalogTrack(
        track: MusicCatalogTrack,
        contextTracks: List<MusicCatalogTrack> = listOf(track),
        contextType: PlaybackContextType = PlaybackContextType.MANUAL_QUEUE,
        sourceId: String? = null,
    ) {
        if (!track.isPlayable) {
            showMessage(track.unavailableReason ?: "Track is unavailable for playback.")
            return
        }
        val startIndex =
            contextTracks.indexOfFirst { it == track }.let { found ->
                if (found >=
                    0
                ) {
                    found
                } else {
                    contextTracks.indexOfFirst { it.providerId != null && it.providerId == track.providerId }
                }
            }
        prewarmArtwork(
            listOf(track.artworkUrl),
            ArtworkSizeTier.SMALL,
            ArtworkSizeTier.HERO,
        )
        val playFuture: java.util.concurrent.CompletableFuture<*> =
            if (contextTracks.size > 1 && startIndex >= 0) {
                catalogClient.playCatalogTracks(
                    contextTracks,
                    startIndex,
                    playbackController,
                    contextType = contextType,
                    sourceId = sourceId,
                )
            } else {
                val singleType =
                    if (contextType.isProtectedCollection) contextType else PlaybackContextType.STANDALONE_SONG
                catalogClient.playCatalogTrack(
                    track,
                    playbackController,
                    contextType = singleType,
                    sourceId = sourceId,
                )
            }
        playFuture.whenComplete { _, err ->
            if (err != null) {
                showMessage("Could not play track.")
            }
        }
    }

    fun addCatalogTrackToQueue(
        track: MusicCatalogTrack,
        contextType: PlaybackContextType = PlaybackContextType.MANUAL_QUEUE,
        sourceId: String? = null,
    ) {
        val raw = track.toQueueEntry()
        if (raw == null) {
            showMessage(track.unavailableReason ?: "Track is unavailable.")
            return
        }
        val origin = if (contextType.isProtectedCollection) QueueEntryOrigin.COLLECTION else QueueEntryOrigin.MANUAL
        val entry = raw.copy(origin = origin)
        val hint =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = track.providerId ?: entry.mediaId,
                sourceId = sourceId,
            )
        playbackController.addQueueEntry(entry, contextHint = hint).whenComplete { _, err ->
            if (err != null) {
                showMessage("Could not add track to queue.")
            } else {
                showMessage("Added \"${track.title}\" to queue.")
            }
        }
    }

    fun isSearchResultLiked(result: MusicSearchResult): Boolean =
        isLiked(likeKey(result.providerId, result.sourceUrl, result.title))

    fun isCatalogTrackLiked(track: MusicCatalogTrack): Boolean =
        isLiked(likeKey(track.providerId, track.sourceUrl, track.title))

    fun isSongCached(
        videoId: String?,
        sourceUrl: String? = null,
    ): Boolean {
        @Suppress("UNUSED_VARIABLE")
        val version = songCacheVersion
        val cleanId =
            videoId?.trim()?.takeIf { it.isNotEmpty() }
                ?: sourceUrl?.let(InnerTubeXStreamResolver::videoIdFromUrl)
                ?: return false
        if (app.musicBackend.isSongCached(cleanId, sourceUrl)) return true
        val urls = app.musicBackend.cachedStreamUrls(cleanId, sourceUrl)
        return playbackController.isAudioHeadCached(cleanId, urls)
    }

    fun isSearchResultCached(result: MusicSearchResult): Boolean =
        result.isPlayable && isSongCached(result.providerId, result.sourceUrl)

    fun isCatalogTrackCached(track: MusicCatalogTrack): Boolean =
        track.isPlayable && isSongCached(track.providerId, track.sourceUrl)

    fun isQueueEntryCached(entry: QueueEntry?): Boolean = entry != null && isSongCached(entry.mediaId, entry.sourceUrl)

    fun isLibraryTrackCached(track: LibraryTrackItem): Boolean = isSongCached(track.videoId, track.sourceUrl)

    fun removeSongFromCache(
        videoId: String?,
        sourceUrl: String? = null,
    ) {
        val cleanId =
            videoId?.trim()?.takeIf { it.isNotEmpty() }
                ?: sourceUrl?.let(InnerTubeXStreamResolver::videoIdFromUrl)
                ?: return
        viewModelScope.launch {
            val removed =
                withContext(Dispatchers.IO) {
                    val wasStreamCached = app.musicBackend.isSongCached(cleanId, sourceUrl)
                    val evictedUrls = app.musicBackend.removeSongFromCache(cleanId, sourceUrl)
                    val removedHead = playbackController.evictAudioHeadCache(cleanId, evictedUrls)
                    wasStreamCached || removedHead > 0
                }
            if (removed) {
                showMessage("Removed from cache.")
                if (settingsState.debugMetrics != null) {
                    app.musicBackend.getDebugMetrics().whenComplete { metrics, err ->
                        if (err == null && metrics != null) {
                            mainHandler.post {
                                settingsState = settingsState.copy(debugMetrics = metrics)
                            }
                        }
                    }
                }
            }
        }
    }

    fun toggleSearchResultLike(result: MusicSearchResult) {
        val key = likeKey(result.providerId, result.sourceUrl, result.title)
        val likedNow = toggleLike(key, result.title) ?: return
        updateRecommendationLikeSignal(result.providerId, result.title, result.artists.joinToString(", "), likedNow)
        viewModelScope.launch {
            libraryRepository.setSongLiked(
                LibraryRepository.fromSearchResult(key, result),
                likedNow,
            )
        }
    }

    fun toggleCatalogTrackLike(track: MusicCatalogTrack) {
        val key = likeKey(track.providerId, track.sourceUrl, track.title)
        val likedNow = toggleLike(key, track.title) ?: return
        updateRecommendationLikeSignal(track.providerId, track.title, track.artistDisplay, likedNow)
        viewModelScope.launch {
            libraryRepository.setSongLiked(
                LibraryRepository.fromCatalogTrack(key, track),
                likedNow,
            )
        }
    }

    fun isQueueEntryLiked(entry: QueueEntry?): Boolean {
        entry ?: return false
        return isLiked(likeKey(entry.mediaId, entry.sourceUrl, entry.title.orEmpty()))
    }

    fun toggleQueueEntryLike(entry: QueueEntry?) {
        entry ?: return
        val title = entry.title?.takeIf { it.isNotBlank() } ?: "Track"
        val key = likeKey(entry.mediaId, entry.sourceUrl, title)
        val likedNow = toggleLike(key, title) ?: return
        updateRecommendationLikeSignal(entry.mediaId, title, entry.artist, likedNow)
        viewModelScope.launch {
            libraryRepository.setSongLiked(
                LibraryTrackItem(
                    trackKey = key,
                    videoId = entry.mediaId,
                    title = title,
                    artist = entry.artist.orEmpty(),
                    album = entry.album,
                    artworkUrl = entry.artworkUri,
                    sourceUrl = entry.sourceUrl,
                    durationMs = entry.durationMs,
                ),
                likedNow,
            )
        }
    }

    fun toggleLibraryTrackLike(track: LibraryTrackItem) {
        val likedNow = toggleLike(track.trackKey, track.title) ?: return
        updateRecommendationLikeSignal(track.videoId, track.title, track.artist, likedNow)
        viewModelScope.launch {
            libraryRepository.setSongLiked(track, likedNow)
        }
    }

    fun isAlbumLiked(album: MusicAlbum): Boolean = isLiked("album:${album.albumId.trim()}")

    fun toggleAlbumLike(album: MusicAlbum) {
        val id = album.albumId.trim()
        if (id.isEmpty()) return
        val likedNow = toggleLike("album:$id", album.title) ?: return
        viewModelScope.launch {
            libraryRepository.setAlbumLiked(LibraryRepository.fromAlbum(album), likedNow)
        }
    }

    fun isHomeAlbumLiked(albumId: String): Boolean = isLiked("album:${albumId.trim()}")

    fun toggleHomeAlbumLike(item: HomeFeedItem) {
        val id = item.id.trim()
        if (id.isEmpty()) return
        val likedNow = toggleLike("album:$id", item.title) ?: return
        viewModelScope.launch {
            libraryRepository.setAlbumLiked(LibraryRepository.fromHomeAlbum(item), likedNow)
        }
    }

    fun isPlaylistLiked(playlist: MusicPlaylist): Boolean = isLiked("playlist:${playlist.playlistId.trim()}")

    fun togglePlaylistLike(playlist: MusicPlaylist) {
        val id = playlist.playlistId.trim()
        if (id.isEmpty()) return
        val likedNow = toggleLike("playlist:$id", playlist.title) ?: return
        viewModelScope.launch {
            libraryRepository.setPlaylistLiked(LibraryRepository.fromPlaylist(playlist), likedNow)
        }
    }

    fun isHomePlaylistLiked(playlistId: String): Boolean = isLiked("playlist:${playlistId.trim()}")

    fun toggleHomePlaylistLike(item: HomeFeedItem) {
        val id = item.id.trim()
        if (id.isEmpty()) return
        val likedNow = toggleLike("playlist:$id", item.title) ?: return
        viewModelScope.launch {
            libraryRepository.setPlaylistLiked(LibraryRepository.fromHomePlaylist(item), likedNow)
        }
    }

    fun unlikeLikedAlbum(album: LikedAlbumItem) {
        val id = album.albumId.trim()
        if (id.isEmpty()) return
        val key = "album:$id"
        if (key in likedTrackKeys) {
            likedTrackKeys = likedTrackKeys - key
            uiPrefs.edit().putStringSet(LIKED_TRACK_KEYS_PREF, likedTrackKeys).apply()
        }
        viewModelScope.launch {
            libraryRepository.setAlbumLiked(album, false)
        }
        showMessage("Removed \"${album.title}\" from Liked Albums")
    }

    fun unlikeLikedPlaylist(playlist: LikedPlaylistItem) {
        val id = playlist.playlistId.trim()
        if (id.isEmpty()) return
        val key = "playlist:$id"
        if (key in likedTrackKeys) {
            likedTrackKeys = likedTrackKeys - key
            uiPrefs.edit().putStringSet(LIKED_TRACK_KEYS_PREF, likedTrackKeys).apply()
        }
        viewModelScope.launch {
            libraryRepository.setPlaylistLiked(playlist, false)
        }
        showMessage("Removed \"${playlist.title}\" from Playlists")
    }

    fun toLibraryTrack(result: MusicSearchResult): LibraryTrackItem =
        LibraryRepository.fromSearchResult(
            likeKey(result.providerId, result.sourceUrl, result.title),
            result,
        )

    fun toLibraryTrack(track: MusicCatalogTrack): LibraryTrackItem =
        LibraryRepository.fromCatalogTrack(
            likeKey(track.providerId, track.sourceUrl, track.title),
            track,
        )

    fun createCustomPlaylist(
        name: String,
        pickedCoverUri: Uri?,
        gradientIndex: Int,
        initialTrack: LibraryTrackItem? = null,
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            showMessage("Enter a playlist name.")
            return
        }
        viewModelScope.launch {
            val created =
                libraryRepository.createCustomPlaylist(
                    name = cleanName,
                    pickedCoverUri = pickedCoverUri,
                    gradientIndex = gradientIndex,
                )
            if (initialTrack != null) {
                libraryRepository.addTrackToCustomPlaylist(created.playlistId, initialTrack)
                showMessage("Added \"${initialTrack.title}\" to \"$cleanName\".")
            } else {
                showMessage("Created playlist \"$cleanName\".")
            }
        }
    }

    fun addTrackToCustomPlaylist(
        playlist: CustomPlaylist,
        track: LibraryTrackItem,
    ) {
        viewModelScope.launch {
            val added = libraryRepository.addTrackToCustomPlaylist(playlist.playlistId, track)
            if (added) {
                showMessage("Added \"${track.title}\" to \"${playlist.name}\".")
            } else {
                showMessage("\"${track.title}\" is already in \"${playlist.name}\".")
            }
        }
    }

    fun removeTrackFromCustomPlaylist(
        playlistId: String,
        track: LibraryTrackItem,
    ) {
        viewModelScope.launch {
            libraryRepository.removeTrackFromCustomPlaylist(playlistId, track.trackKey)
            showMessage("Removed \"${track.title}\" from playlist.")
        }
    }

    fun deleteCustomPlaylist(playlist: CustomPlaylist) {
        viewModelScope.launch {
            libraryRepository.deleteCustomPlaylist(playlist.playlistId, playlist.customCoverUri)
            showMessage("Deleted \"${playlist.name}\".")
        }
    }

    fun playLibraryTracks(
        tracks: List<LibraryTrackItem>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        contextType: PlaybackContextType = PlaybackContextType.LIBRARY_COLLECTION,
        sourceId: String? = null,
    ) {
        val entries = tracks.mapNotNull { it.toQueueEntry()?.copy(origin = QueueEntryOrigin.COLLECTION) }
        if (entries.isEmpty()) {
            showMessage("No playable tracks.")
            return
        }
        val targetEntry = tracks.getOrNull(startIndex)?.toQueueEntry()
        val effectiveStart =
            if (targetEntry != null) {
                entries
                    .indexOfFirst { it.sourceUrl == targetEntry.sourceUrl && it.title == targetEntry.title }
                    .coerceAtLeast(0)
            } else {
                0
            }
        prewarmArtwork(tracks.map { it.artworkUrl }, ArtworkSizeTier.SMALL)
        val ctx =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = entries[effectiveStart].mediaId,
                sourceId = sourceId,
            )
        playbackController
            .replaceQueue(
                entries = entries,
                startIndex = effectiveStart,
                autoPlay = true,
                playbackContext = ctx,
            ).whenComplete { _, err ->
                if (err != null) {
                    showMessage("Could not play playlist.")
                } else if (shuffle) {
                    playbackController.setShuffleEnabled(true)
                }
            }
    }

    fun addLibraryTracksToQueue(
        tracks: List<LibraryTrackItem>,
        contextType: PlaybackContextType = PlaybackContextType.LIBRARY_COLLECTION,
        sourceId: String? = null,
    ) {
        val entries = tracks.mapNotNull { it.toQueueEntry()?.copy(origin = QueueEntryOrigin.COLLECTION) }
        if (entries.isEmpty()) {
            showMessage("No playable tracks to queue.")
            return
        }
        val hint =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = entries.firstOrNull()?.mediaId,
                sourceId = sourceId,
            )
        playbackController.addQueueEntries(entries, contextHint = hint).whenComplete { _, err ->
            if (err != null) {
                showMessage("Could not queue playlist.")
            } else {
                showMessage("Queued ${entries.size} tracks.")
            }
        }
    }

    fun queueLibraryTrack(
        track: LibraryTrackItem,
        contextType: PlaybackContextType = PlaybackContextType.LIBRARY_COLLECTION,
        sourceId: String? = null,
    ) {
        val raw = track.toQueueEntry()
        if (raw == null) {
            showMessage("Track is unavailable.")
            return
        }
        val entry = raw.copy(origin = QueueEntryOrigin.COLLECTION)
        val hint =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = entry.mediaId,
                sourceId = sourceId,
            )
        playbackController.addQueueEntry(entry, contextHint = hint).whenComplete { _, err ->
            if (err != null) {
                showMessage("Could not add track to queue.")
            } else {
                showMessage("Added \"${track.title}\" to queue.")
            }
        }
    }

    fun playLibraryTrackNext(
        track: LibraryTrackItem,
        contextType: PlaybackContextType = PlaybackContextType.LIBRARY_COLLECTION,
        sourceId: String? = null,
    ) {
        val raw = track.toQueueEntry()
        if (raw == null) {
            showMessage("Track is unavailable.")
            return
        }
        insertQueueEntryNext(
            entry = raw.copy(origin = QueueEntryOrigin.COLLECTION),
            title = track.title,
            contextType = contextType,
            sourceId = sourceId,
        )
    }

    suspend fun loadSongAbout(videoId: String): SongAboutDetails? {
        val cleanId = videoId.trim()
        if (cleanId.isEmpty()) return null
        val future = catalogClient.getSongAbout(cleanId)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { future.cancel(true) }
            future.whenComplete { details, error ->
                if (!cont.isActive) return@whenComplete
                cont.resume(if (error == null) details else null)
            }
        }
    }

    fun playSearchResultNext(result: MusicSearchResult) {
        val raw = result.toQueueEntry()
        if (raw == null) {
            showMessage("Track is unavailable.")
            return
        }
        insertQueueEntryNext(
            entry = raw.copy(origin = QueueEntryOrigin.MANUAL),
            title = result.title,
            contextType = PlaybackContextType.MANUAL_QUEUE,
        )
    }

    fun playCatalogTrackNext(
        track: MusicCatalogTrack,
        contextType: PlaybackContextType = PlaybackContextType.MANUAL_QUEUE,
        sourceId: String? = null,
    ) {
        val raw = track.toQueueEntry()
        if (raw == null) {
            showMessage(track.unavailableReason ?: "Track is unavailable.")
            return
        }
        val origin = if (contextType.isProtectedCollection) QueueEntryOrigin.COLLECTION else QueueEntryOrigin.MANUAL
        insertQueueEntryNext(
            entry = raw.copy(origin = origin),
            title = track.title,
            contextType = contextType,
            sourceId = sourceId,
        )
    }

    private fun insertQueueEntryNext(
        entry: QueueEntry,
        title: String,
        contextType: PlaybackContextType = PlaybackContextType.MANUAL_QUEUE,
        sourceId: String? = null,
    ) {
        val current = queueSnapshot.currentIndex
        val index = if (current >= 0) (current + 1).coerceAtMost(queueSnapshot.entries.size) else 0
        val hint =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = entry.mediaId,
                sourceId = sourceId,
            )
        playbackController.insertQueueEntry(index, entry, contextHint = hint).whenComplete { _, err ->
            if (err != null) {
                showMessage("Could not add track to queue.")
            } else {
                showMessage("Added \"$title\" to play next.")
            }
        }
    }

    private fun updateRecommendationLikeSignal(
        videoId: String?,
        title: String?,
        artist: String?,
        likedNow: Boolean,
    ) {
        if (likedNow) {
            app.musicBackend.queueRecommendations.clearNegativeSignal(videoId, title, artist)
        } else {
            app.musicBackend.queueRecommendations.recordNegativeSignal(
                videoId = videoId,
                title = title,
                artist = artist,
                reason = NegativeSignalReason.DISLIKED_OR_REMOVED,
            )
        }
    }

    private fun likeKey(
        providerId: String?,
        sourceUrl: String?,
        title: String,
    ): String = PlaybackSessionContract.trackLikeKey(providerId, sourceUrl, title)

    private fun isLiked(key: String): Boolean = key.isNotEmpty() && key in likedTrackKeys

    private fun toggleLike(
        key: String,
        title: String,
    ): Boolean? {
        if (key.isEmpty()) return null
        val likedNow = key !in likedTrackKeys
        likedTrackKeys = if (likedNow) likedTrackKeys + key else likedTrackKeys - key
        uiPrefs.edit().putStringSet(LIKED_TRACK_KEYS_PREF, likedTrackKeys).apply()
        showMessage(if (likedNow) "Liked \"$title\"" else "Removed like from \"$title\"")
        return likedNow
    }

    private fun loadLikedTrackKeys(): Set<String> = uiPrefs.getStringSet(LIKED_TRACK_KEYS_PREF, null)?.toSet().orEmpty()

    fun playAlbum(
        album: MusicAlbum,
        startIndex: Int = 0,
        shuffle: Boolean = false,
    ) {
        val effectiveStart =
            if (startIndex in album.tracks.indices && album.tracks[startIndex].isPlayable) {
                startIndex
            } else {
                album.tracks.indexOfFirst { it.isPlayable }
            }
        if (effectiveStart < 0) {
            showMessage("No playable tracks in this album.")
            return
        }
        prewarmArtwork(
            listOf(album.artworkUrl),
            ArtworkSizeTier.LARGE,
            ArtworkSizeTier.HERO,
        )
        prewarmArtwork(
            album.tracks.map { it.artworkUrl },
            ArtworkSizeTier.SMALL,
        )
        catalogClient
            .replaceQueueWithAlbum(
                album,
                playbackController,
                effectiveStart,
                autoPlay = true,
                shuffleEnabled = shuffle,
            ).whenComplete { res, err ->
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

    /**
     * Loads all remaining playlist pages so Play/Queue cover the full playlist
     * rather than only the currently rendered page. Uses the catalog cache's
     * in-memory full-list slice, so extra pages normally cost no extra network.
     */
    private fun fetchAllPlaylistPages(initial: MusicPlaylist): java.util.concurrent.CompletableFuture<MusicPlaylist> {
        val result = java.util.concurrent.CompletableFuture<MusicPlaylist>()
        if (!initial.hasMore || initial.nextOffset == null) {
            result.complete(initial)
            return result
        }
        val allTracks = ArrayList(initial.tracks)

        fun step(
            nextOffset: Int,
            pagesLoaded: Int,
        ) {
            if (pagesLoaded >= 100) {
                result.completeExceptionally(IllegalStateException("Playlist exceeded safe page limit."))
                return
            }
            catalogClient
                .getPlaylistPage(initial.playlistId, limit = PLAYLIST_PAGE_SIZE, offset = nextOffset)
                .whenComplete { resp, err ->
                    if (err != null || resp == null || !resp.isSuccess || resp.data == null) {
                        result.completeExceptionally(
                            err ?: IllegalStateException(resp?.error?.message ?: "Failed to load playlist tracks."),
                        )
                        return@whenComplete
                    }
                    val page = resp.data
                    allTracks.addAll(page.tracks)
                    val next = page.nextOffset
                    if (!page.hasMore || next == null || page.tracks.isEmpty() || next <= nextOffset) {
                        result.complete(
                            initial.copy(tracks = allTracks.toList(), hasMore = false, nextOffset = null),
                        )
                    } else {
                        step(next, pagesLoaded + 1)
                    }
                }
        }
        step(initial.nextOffset, 1)
        return result
    }

    fun playPlaylist(
        playlist: MusicPlaylist,
        startIndex: Int = 0,
        shuffle: Boolean = false,
    ) {
        fetchAllPlaylistPages(playlist).whenComplete { fullPlaylist, fetchErr ->
            if (fetchErr != null || fullPlaylist == null) {
                showMessage("Could not load full playlist. Please try again.")
                return@whenComplete
            }
            val effectiveStart =
                if (startIndex in fullPlaylist.tracks.indices &&
                    fullPlaylist.tracks[startIndex].isPlayable
                ) {
                    startIndex
                } else {
                    fullPlaylist.tracks.indexOfFirst { it.isPlayable }
                }
            if (effectiveStart < 0) {
                showMessage("No playable tracks in this playlist.")
                return@whenComplete
            }
            prewarmArtwork(
                listOf(fullPlaylist.artworkUrl),
                ArtworkSizeTier.LARGE,
                ArtworkSizeTier.HERO,
            )
            prewarmArtwork(
                fullPlaylist.tracks.map { it.artworkUrl },
                ArtworkSizeTier.SMALL,
            )
            catalogClient
                .replaceQueueWithPlaylist(
                    fullPlaylist,
                    playbackController,
                    effectiveStart,
                    autoPlay = true,
                    shuffleEnabled = shuffle,
                ).whenComplete { res, err ->
                    if (err != null) {
                        showMessage("Could not play playlist.")
                    } else if (res.skippedTracks.isNotEmpty()) {
                        showMessage("Playing playlist (skipped ${res.skippedTracks.size} unavailable).")
                    }
                }
        }
    }

    fun addPlaylistToQueue(playlist: MusicPlaylist) {
        fetchAllPlaylistPages(playlist).whenComplete { fullPlaylist, fetchErr ->
            if (fetchErr != null || fullPlaylist == null) {
                showMessage("Could not load full playlist. Please try again.")
                return@whenComplete
            }
            catalogClient.addPlaylistToQueue(fullPlaylist, playbackController).whenComplete { res, err ->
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
    }

    // Playback & queue controls

    fun togglePlayPause() {
        if (playbackSnapshot.isPlaying ||
            queueSnapshot.isResolving ||
            (playbackSnapshot.playWhenReady && playbackSnapshot.state.name == "BUFFERING")
        ) {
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
        if (playbackSnapshot.activeStream == null && queueSnapshot.currentEntry == null) return
        val duration =
            playbackSnapshot.durationMs?.takeIf { it > 0L }
                ?: queueSnapshot.currentEntry?.durationMs?.takeIf { it > 0L }
        val clamped =
            if (duration != null) {
                positionMs.coerceIn(0L, duration)
            } else {
                positionMs.coerceAtLeast(0L)
            }
        livePositionMs = clamped
        playbackController.seekTo(clamped)
    }

    fun toggleShuffle() {
        playbackController.setShuffleEnabled(!queueSnapshot.shuffleEnabled)
    }

    fun cycleRepeatMode() {
        val next =
            when (queueSnapshot.repeatMode) {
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

    fun moveQueueEntry(
        fromIndex: Int,
        toIndex: Int,
    ) {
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
        // Releases only the client MediaController
        // AnsimuzPlaybackService keeps playing.
        playbackController.release()
        super.onCleared()
    }

    private fun MusicSearchClient.cancelActiveRequestsIfAny() {
        cancelActiveSearch()
    }

    companion object {
        private const val LIKED_TRACK_KEYS_PREF = "liked_track_keys"
        private const val PLAYLIST_PAGE_SIZE = 50

        /** One bounded Monochrome search fills a whole mood tab (server caps songs at 25). */
        private const val MOOD_FEED_LIMIT = 25
        private const val MOOD_HERO_TRACKS = 6
        private const val MOOD_MORE_SONGS_MIN_ITEMS = 1
    }
}
