package com.greenbugx.ansimuz.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenbugx.ansimuz.history.SearchHistoryEntry
import com.greenbugx.ansimuz.history.SearchMediaType
import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricsProviderId
import com.greenbugx.ansimuz.lyrics.LyricsRepository
import com.greenbugx.ansimuz.lyrics.LyricsResult
import com.greenbugx.ansimuz.lyrics.LyricsSettingsStore
import com.greenbugx.ansimuz.lyrics.LyricsTextNormalizer
import com.greenbugx.ansimuz.lyrics.LyricsTrack
import com.greenbugx.ansimuz.lyrics.LyricsUiState
import com.greenbugx.ansimuz.lyrics.SyncType
import com.greenbugx.ansimuz.music.AudioQualityPreference
import com.greenbugx.ansimuz.music.CatalogArtistRef
import com.greenbugx.ansimuz.music.MusicAlbum
import com.greenbugx.ansimuz.music.MusicAlbumSummary
import com.greenbugx.ansimuz.music.MusicArtist
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.MusicPlaylist
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchAlbum
import com.greenbugx.ansimuz.music.MusicSearchArtist
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.TrackPlayability
import com.greenbugx.ansimuz.playback.PlaybackConnectionState
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueSnapshot
import com.greenbugx.ansimuz.ui.components.ArtistPickerDialog
import com.greenbugx.ansimuz.ui.components.MorphingBottomDock
import com.greenbugx.ansimuz.ui.navigation.AnsimuzDestination
import com.greenbugx.ansimuz.ui.navigation.AnsimuzNavigator
import com.greenbugx.ansimuz.ui.screens.AlbumScreen
import com.greenbugx.ansimuz.ui.screens.ArtistScreen
import com.greenbugx.ansimuz.ui.screens.FullPlayerScreen
import com.greenbugx.ansimuz.ui.screens.HomeScreen
import com.greenbugx.ansimuz.ui.screens.PlaylistScreen
import com.greenbugx.ansimuz.ui.screens.QueueScreen
import com.greenbugx.ansimuz.ui.screens.SearchScreen
import com.greenbugx.ansimuz.ui.screens.SettingsPlaybackServiceScreen
import com.greenbugx.ansimuz.ui.screens.SettingsScreen
import com.greenbugx.ansimuz.ui.state.AlbumUiState
import com.greenbugx.ansimuz.ui.state.ArtistUiState
import com.greenbugx.ansimuz.ui.state.HomeMood
import com.greenbugx.ansimuz.ui.state.HomeUiState
import com.greenbugx.ansimuz.ui.state.PlaylistUiState
import com.greenbugx.ansimuz.ui.state.SearchUiState
import com.greenbugx.ansimuz.ui.theme.AnsimuzTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Deterministic Compose UI tests verifying all ANSImuz screens, playback
 * controls, metadata-only restrictions, morphing bottom dock behavior,
 * pagination callbacks, and navigation stack handling.
 */
@RunWith(AndroidJUnit4::class)
class AnsimuzUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun playableResult(
        id: String = "v1",
        title: String = "Sample Song",
    ) = MusicSearchResult(
        providerId = id,
        provider = MusicProvider.YOUTUBE_MUSIC,
        title = title,
        artists = listOf("Sample Artist"),
        durationMs = 180_000L,
        sourceUrl = "https://www.youtube.com/watch?v=$id",
        playability = TrackPlayability.PLAYABLE,
    )

    private fun spotifyResult() =
        MusicSearchResult(
            providerId = "sp1",
            provider = MusicProvider.SPOTIFY,
            title = "Spotify Track",
            artists = listOf("Sp Artist"),
            sourceUrl = "https://open.spotify.com/track/sp1",
            playability = TrackPlayability.METADATA_ONLY,
        )

    @Test
    fun homeScreenRendersTracksAndDispatchesPlay() {
        var playedId: String? = null
        var queuedId: String? = null
        var selectedMood: HomeMood? = null
        val track = playableResult("h1", "Home Track")
        composeRule.setContent {
            AnsimuzTheme(darkTheme = true) {
                HomeScreen(
                    state = HomeUiState(tracks = listOf(track)),
                    onPlayTrack = { playedId = it.providerId },
                    onQueueTrack = { queuedId = it.providerId },
                    onSelectMood = { selectedMood = it },
                    onOpenAlbum = {},
                    onOpenPlaylist = {},
                    onRefresh = {},
                    bottomPadding = PaddingValues(0.dp),
                )
            }
        }
        composeRule.onNodeWithText("Home Track").assertIsDisplayed().performClick()
        assertEquals("h1", playedId)
        // Top picks deliberately carry no action button.
        assertTrue(
            composeRule
                .onAllNodesWithContentDescription("More options for Home Track")
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        assertEquals(null, queuedId)
        composeRule.onNodeWithText("Romance").assertIsDisplayed().performClick()
        assertEquals(HomeMood.ROMANCE, selectedMood)
        composeRule.onNodeWithText("Sad").assertIsDisplayed().performClick()
        assertEquals(HomeMood.SAD, selectedMood)
    }

    @Test
    fun searchScreenBlocksMetadataOnlySpotifyPlaybackAndShowsEmptyErrorStates() {
        var playedTitle: String? = null
        var queuedTitle: String? = null
        var retried = false
        val yt = playableResult("yt1", "Playable Hit")
        val sp = spotifyResult()

        composeRule.setContent {
            AnsimuzTheme {
                SearchScreen(
                    state =
                        SearchUiState(
                            query = "hit",
                            hasSearched = true,
                            results = listOf(yt, sp),
                        ),
                    onQueryChange = {},
                    onSubmit = { retried = true },
                    onProviderChange = {},
                    onPlayResult = { playedTitle = it.title },
                    onQueueResult = { queuedTitle = it.title },
                    bottomPadding = PaddingValues(0.dp),
                )
            }
        }
        composeRule.onNodeWithText("Playable Hit").assertIsDisplayed().performClick()
        assertEquals("Playable Hit", playedTitle)
        // The row action is an inert "More options" button; it must not queue.
        composeRule
            .onNodeWithContentDescription("Options for Playable Hit")
            .assertIsDisplayed()
            .performClick()
        assertEquals(null, queuedTitle)

        // Spotify metadata-only row must display badge, have no queue button, and not trigger play.
        composeRule.onNodeWithText("Metadata only").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithContentDescription("Options for Spotify Track").fetchSemanticsNodes().isEmpty(),
        )
        playedTitle = null
        composeRule.onNodeWithText("Spotify Track").performClick()
        assertEquals(null, playedTitle)
        assertFalse(retried)
    }

    @Test
    fun searchScreenShowsHistoryWhenEmptyQueryIsolatesDeleteClicksAndHidesDuringSearch() {
        var screenState by
            mutableStateOf(
                SearchUiState(
                    query = "",
                    history = searchHistoryTestFixture(),
                ),
            )
        var playedHistoryKey: String? = null
        var openedArtistId: String? = null
        var openedAlbumId: String? = null
        var removedHistoryKey: String? = null

        composeRule.setContent {
            AnsimuzTheme {
                SearchScreen(
                    state = screenState,
                    onQueryChange = { screenState = screenState.copy(query = it) },
                    onSubmit = {},
                    onProviderChange = {},
                    onPlayResult = {},
                    onOpenArtist = { openedArtistId = it },
                    onOpenAlbum = { openedAlbumId = it },
                    onQueueResult = {},
                    onPlayHistoryItem = { playedHistoryKey = it.historyKey },
                    onRemoveHistoryItem = {
                        removedHistoryKey = it.historyKey
                        screenState =
                            screenState.copy(
                                history = screenState.history.filterNot { item -> item.historyKey == it.historyKey },
                            )
                    },
                    bottomPadding = PaddingValues(0.dp),
                )
            }
        }

        // Empty query with history shows "Search history" + Artist, EP, Album, and Song entries.
        composeRule.onNodeWithText("Search history").assertIsDisplayed()
        composeRule.onNodeWithText("9.85 crore monthly listeners").assertIsDisplayed()
        composeRule.onNodeWithText("EP • The Weeknd • 2018").assertIsDisplayed()
        composeRule.onNodeWithText("Album • SZA • 2022").assertIsDisplayed()
        composeRule.onNodeWithText("Circles").assertIsDisplayed()
        composeRule.onNodeWithText("Post Malone").assertIsDisplayed()
        composeRule.onNodeWithText("No Art Song").assertIsDisplayed()
        composeRule.onAllNodesWithText("Unavailable").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }

        // Clicking Artist / EP / Album in Search history opens their screens without triggering playback.
        composeRule.onNodeWithText("9.85 crore monthly listeners").performClick()
        assertEquals("UC_sza", openedArtistId)
        composeRule.onNodeWithText("EP • The Weeknd • 2018").performClick()
        assertEquals("MPREb_mdm", openedAlbumId)
        composeRule.onNodeWithText("Album • SZA • 2022").performClick()
        assertEquals("MPREb_sos", openedAlbumId)
        assertEquals(null, playedHistoryKey)

        // Tapping delete ("×") removes only that entry and must NEVER trigger playback or navigation.
        openedArtistId = null
        openedAlbumId = null
        composeRule
            .onNodeWithContentDescription("Remove Circles from search history")
            .assertIsDisplayed()
            .performClick()
        assertEquals("song:ytmusic:v1", removedHistoryKey)
        assertEquals(null, playedHistoryKey)
        assertEquals(null, openedArtistId)
        assertEquals(null, openedAlbumId)
        composeRule.onNodeWithText("Circles").assertDoesNotExist()
        composeRule.onNodeWithText("No Art Song").assertIsDisplayed()

        // Tapping the remaining history row initiates playback via onPlayHistoryItem without removing it.
        removedHistoryKey = null
        composeRule.onNodeWithText("No Art Song").performClick()
        assertEquals("song:ytmusic:v2", playedHistoryKey)
        assertEquals(null, removedHistoryKey)

        // When active search results appear, Search history hides cleanly.
        composeRule.runOnIdle {
            screenState =
                screenState.copy(
                    query = "sun",
                    hasSearched = true,
                    results = listOf(playableResult("s1", "Sunflower")),
                )
        }
        composeRule.onNodeWithText("Sunflower").assertIsDisplayed()
        composeRule.onAllNodesWithText("Search history").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }

        // Clearing search while history is empty renders default empty state with zero delete buttons.
        composeRule.runOnIdle {
            screenState = SearchUiState(query = "", hasSearched = false, history = emptyList())
        }
        composeRule.onNodeWithText("Find music").assertIsDisplayed()
        composeRule.onAllNodesWithText("Search history").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    private fun searchHistoryTestFixture(): List<SearchHistoryEntry> =
        listOf(
            SearchHistoryEntry(
                historyKey = "artist:ytmusic:UC_sza",
                mediaType = SearchMediaType.ARTIST,
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = "UC_sza",
                title = "SZA",
                album = "9.85 crore monthly listeners",
                selectedAtEpochMs = 4_000L,
            ),
            SearchHistoryEntry(
                historyKey = "ep:ytmusic:MPREb_mdm",
                mediaType = SearchMediaType.EP,
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = "MPREb_mdm",
                title = "My Dear Melancholy,",
                artists = listOf("The Weeknd"),
                album = "2018",
                selectedAtEpochMs = 3_000L,
            ),
            SearchHistoryEntry(
                historyKey = "album:ytmusic:MPREb_sos",
                mediaType = SearchMediaType.ALBUM,
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = "MPREb_sos",
                title = "SOS",
                artists = listOf("SZA"),
                album = "2022",
                selectedAtEpochMs = 2_500L,
            ),
            SearchHistoryEntry(
                historyKey = "song:ytmusic:v1",
                mediaType = SearchMediaType.SONG,
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = "v1",
                title = "Circles",
                artists = listOf("Post Malone"),
                sourceUrl = "https://www.youtube.com/watch?v=v1",
                selectedAtEpochMs = 2_000L,
            ),
            SearchHistoryEntry(
                historyKey = "song:ytmusic:v2",
                mediaType = SearchMediaType.SONG,
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = "v2",
                title = "No Art Song",
                artists = emptyList(),
                artworkUrl = null,
                sourceUrl = "https://www.youtube.com/watch?v=v2",
                selectedAtEpochMs = 1_000L,
            ),
        )

    @Test
    fun searchScreenShowsArtistsAlbumsEpsAndOpensTargets() {
        var openedArtistId: String? = null
        var openedAlbumId: String? = null
        var playedTrackId: String? = null
        val szaArtist =
            MusicSearchArtist(
                artistId = "UC_sza",
                name = "SZA",
                description = "9.85 crore monthly listeners",
            )
        val saturnEp =
            MusicSearchAlbum(
                albumId = "MPREb_saturn",
                title = "Saturn",
                releaseType = "EP",
                artists = listOf("SZA"),
                year = "2024",
            )
        val sosAlbum =
            MusicSearchAlbum(
                albumId = "MPREb_sos",
                title = "SOS",
                releaseType = "Album",
                artists = listOf("SZA"),
                year = "2022",
            )
        val snoozeSong =
            MusicSearchResult(
                providerId = "vid_snooze",
                provider = MusicProvider.YOUTUBE_MUSIC,
                title = "Snooze",
                artists = listOf("SZA"),
                album = "SOS",
                sourceUrl = "https://www.youtube.com/watch?v=vid_snooze",
                playability = TrackPlayability.PLAYABLE,
            )
        var screenState by
            mutableStateOf(
                SearchUiState(
                    query = "SZA",
                    hasSearched = true,
                    artistResults = listOf(szaArtist),
                    albumResults = listOf(saturnEp, sosAlbum),
                    results = listOf(snoozeSong),
                ),
            )

        composeRule.setContent {
            AnsimuzTheme {
                SearchScreen(
                    state = screenState,
                    onQueryChange = {},
                    onSubmit = {},
                    onProviderChange = {},
                    onPlayResult = { playedTrackId = it.providerId },
                    onOpenArtist = { openedArtistId = it },
                    onOpenAlbum = { openedAlbumId = it },
                    onQueueResult = {},
                    bottomPadding = PaddingValues(0.dp),
                )
            }
        }

        // Section headers must not exist in the unified mixed search feed.
        composeRule.onNodeWithText("Artists").assertDoesNotExist()
        composeRule.onNodeWithText("Albums & EP's").assertDoesNotExist()
        composeRule.onNodeWithText("Songs").assertDoesNotExist()

        // For an artist query ("SZA"), verified Artist comes first, followed by Songs, then Albums/EPs.
        val artistTop = composeRule.onNodeWithText("9.85 crore monthly listeners").getUnclippedBoundsInRoot().top
        val songTop = composeRule.onNodeWithText("Snooze").getUnclippedBoundsInRoot().top
        val epTop = composeRule.onNodeWithText("EP • SZA • 2024").getUnclippedBoundsInRoot().top
        val albumTop = composeRule.onNodeWithText("Album • SZA • 2022").getUnclippedBoundsInRoot().top
        assertTrue(artistTop < songTop)
        assertTrue(songTop < epTop)
        assertTrue(epTop < albumTop)

        composeRule.onNodeWithText("9.85 crore monthly listeners").performClick()
        assertEquals("UC_sza", openedArtistId)
        composeRule.onNodeWithText("EP • SZA • 2024").performClick()
        assertEquals("MPREb_saturn", openedAlbumId)
        composeRule.onNodeWithText("Snooze").performClick()
        assertEquals("vid_snooze", playedTrackId)

        // When searching exact Album + Artist ("SOS SZA"), the matching Album ranks at the very top.
        composeRule.runOnIdle {
            screenState =
                screenState.copy(
                    query = "SOS SZA",
                )
        }
        val sosTopAfterQuery = composeRule.onNodeWithText("Album • SZA • 2022").getUnclippedBoundsInRoot().top
        val songTopAfterQuery = composeRule.onNodeWithText("Snooze").getUnclippedBoundsInRoot().top
        val artistTopAfterQuery =
            composeRule
                .onNodeWithText("9.85 crore monthly listeners")
                .getUnclippedBoundsInRoot()
                .top
        assertTrue(sosTopAfterQuery < songTopAfterQuery)
        assertTrue(songTopAfterQuery < artistTopAfterQuery)
    }

    private fun artistAlbumPlaylistFixture(): Triple<MusicArtist, MusicAlbum, MusicPlaylist> {
        val tPlayable =
            MusicCatalogTrack(
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = "v1",
                title = "Track One",
                artists = listOf(CatalogArtistRef("Artist One", "UC1")),
                durationMs = 120_000L,
                sourceUrl = "https://www.youtube.com/watch?v=v1",
                position = 0,
                trackNumber = 1,
                playability = TrackPlayability.PLAYABLE,
            )
        val tUnavailable =
            MusicCatalogTrack(
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = null,
                title = "Blocked Track",
                position = 1,
                trackNumber = 2,
                playability = TrackPlayability.METADATA_ONLY,
                unavailableReason = "Unavailable",
            )
        val artist =
            MusicArtist(
                provider = MusicProvider.YOUTUBE_MUSIC,
                artistId = "UC1",
                name = "Artist One",
                monthlyListeners = "1M",
                topTracks = listOf(tPlayable),
                eps =
                    listOf(
                        MusicAlbumSummary(
                            MusicProvider.YOUTUBE_MUSIC,
                            "EP1",
                            "First EP",
                            type = "EP",
                            year = "2024",
                        ),
                    ),
                albums = listOf(MusicAlbumSummary(MusicProvider.YOUTUBE_MUSIC, "ALB1", "First Album", year = "2024")),
                singles =
                    listOf(
                        MusicAlbumSummary(
                            MusicProvider.YOUTUBE_MUSIC,
                            "SIG1",
                            "First Single",
                            type = "Single",
                            year = "2025",
                        ),
                    ),
            )
        val album =
            MusicAlbum(
                provider = MusicProvider.YOUTUBE_MUSIC,
                albumId = "ALB1",
                title = "First Album",
                type = "Album",
                year = "2024",
                artists = listOf(CatalogArtistRef("Artist One", "UC1")),
                durationMs = 711_000L,
                trackCount = 2,
                tracks = listOf(tPlayable, tUnavailable),
            )
        val playlist =
            MusicPlaylist(
                provider = MusicProvider.YOUTUBE_MUSIC,
                playlistId = "PL1",
                title = "My Mix",
                owner = "Curator",
                trackCount = 20,
                hasMore = true,
                nextOffset = 2,
                tracks = listOf(tPlayable, tUnavailable),
            )
        return Triple(artist, album, playlist)
    }

    @Test
    fun artistAlbumAndPlaylistScreensRenderDataUnavailableTracksAndLoadMore() {
        var openedAlbumId: String? = null
        var loadMoreCalled = false
        val (artist, album, playlist) = artistAlbumPlaylistFixture()

        var screenIndex by mutableIntStateOf(0)
        composeRule.setContent {
            AnsimuzTheme {
                when (screenIndex) {
                    0 ->
                        ArtistScreen(
                            state = ArtistUiState(artistId = "UC1", artist = artist),
                            onBack = {},
                            onRetry = {},
                            onPlayTrack = {},
                            onQueueTrack = {},
                            onOpenAlbum = { openedAlbumId = it },
                            onLoadAllReleases = {},
                            bottomPadding = PaddingValues(0.dp),
                        )
                    1 ->
                        AlbumScreen(
                            state = AlbumUiState(albumId = "ALB1", album = album),
                            onBack = {},
                            onRetry = {},
                            onOpenArtist = {},
                            onPlayAlbum = { _, _, _ -> },
                            onAddAlbumToQueue = {},
                            onQueueTrack = {},
                            bottomPadding = PaddingValues(0.dp),
                        )
                    else ->
                        PlaylistScreen(
                            state = PlaylistUiState(playlistId = "PL1", playlist = playlist),
                            onBack = {},
                            onRetry = {},
                            onLoadMore = { loadMoreCalled = true },
                            onPlayPlaylist = { _, _, _ -> },
                            onAddPlaylistToQueue = {},
                            onQueueTrack = {},
                            bottomPadding = PaddingValues(0.dp),
                        )
                }
            }
        }
        composeRule.onNodeWithText("Top tracks").assertIsDisplayed()
        composeRule.onNodeWithText("EP's").assertIsDisplayed()
        composeRule.onNodeWithText("First EP").assertIsDisplayed()
        composeRule.onNodeWithText("Albums").assertIsDisplayed()
        composeRule.onNodeWithText("First Album").assertIsDisplayed().performClick()
        assertEquals("ALB1", openedAlbumId)

        // Album
        composeRule.runOnIdle { screenIndex = 1 }
        composeRule.onNodeWithText("First Album").assertIsDisplayed()
        composeRule.onNodeWithText("Album · 2024 · 2 tracks").assertIsDisplayed()
        composeRule.onNodeWithText("11:51", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Unavailable").assertIsDisplayed()

        // Playlist pagination & unavailable badge
        composeRule.runOnIdle { screenIndex = 2 }
        composeRule.onNodeWithText("My Mix").assertIsDisplayed()
        composeRule.onNodeWithText("Unavailable").assertIsDisplayed()
        composeRule.onNodeWithText("Load more tracks").performClick()
        assertTrue(loadMoreCalled)
    }

    @Test
    fun morphingBottomDockHidesNavbarWhenIdleWithActiveTrackAndShowsOnScroll() {
        val activeEntry =
            QueueEntry(
                queueId = "q1",
                sourceUrl = "https://www.youtube.com/watch?v=v1",
                mediaId = "v1",
                title = "Active Song",
                artist = "Active Artist",
                durationMs = 200_000L,
            )
        var openedPlayer = false
        var toggled = false

        var navbarVisible by mutableStateOf(false)
        composeRule.setContent {
            AnsimuzTheme {
                MorphingBottomDock(
                    currentDestination = AnsimuzDestination.Home,
                    hasActiveTrack = true,
                    navbarVisible = navbarVisible,
                    activeEntry = activeEntry,
                    playback = PlaybackSnapshot(state = PlaybackState.PLAYING, isPlaying = true, durationMs = 200_000L),
                    livePositionMs = 45_000L,
                    isResolving = false,
                    onSelectTab = {},
                    onOpenFullPlayer = { openedPlayer = true },
                    onTogglePlayPause = { toggled = true },
                    onNext = {},
                )
            }
        }
        composeRule.onNodeWithTag("mini_player").assertIsDisplayed()
        composeRule.onNodeWithText("Active Song").assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasTestTag("bottom_navbar"),
                ).fetchSemanticsNodes()
                .isEmpty(),
        )
        composeRule.onNodeWithContentDescription("Pause").performClick()
        assertTrue(toggled)
        composeRule.onNodeWithTag("mini_player").performClick()
        assertTrue(openedPlayer)

        // Revealed on scroll -> both mini-player and 3-tab navbar are visible.
        composeRule.runOnIdle { navbarVisible = true }
        composeRule.onNodeWithTag("bottom_navbar").assertIsDisplayed()
        composeRule.onNodeWithText("Home").assertIsDisplayed()
        composeRule.onNodeWithText("Search").assertIsDisplayed()
        composeRule.onNodeWithText("Library").assertIsDisplayed()
    }

    @Test
    fun fullPlayerAndQueueScreenDispatchControls() {
        val e1 =
            QueueEntry(
                "q1",
                "https://www.youtube.com/watch?v=v1",
                "v1",
                "Song One",
                "Artist One",
                durationMs = 120_000L,
            )
        val e2 =
            QueueEntry(
                "q2",
                "https://www.youtube.com/watch?v=v2",
                "v2",
                "Song Two",
                "Artist Two",
                durationMs = 150_000L,
            )
        val queue = QueueSnapshot(entries = listOf(e1, e2), currentIndex = 0, hasNext = true)
        var shuffleToggled = false
        var repeatCycled = false
        var removedId: String? = null
        var cleared = false

        var showQueue by mutableStateOf(false)
        val fakeLyricsRepo =
            object : LyricsRepository {
                private val _state = MutableStateFlow<LyricsUiState>(LyricsUiState.Idle)
                override val state: StateFlow<LyricsUiState> = _state
                override val settings: LyricsSettingsStore
                    get() = error("Unused in UI test")

                override fun loadLyrics(
                    track: LyricsTrack,
                    forceRefresh: Boolean,
                ) {
                    val key = LyricsTextNormalizer.buildCanonicalTrackKey(track)
                    _state.value =
                        LyricsUiState.Found(
                            trackKey = key,
                            lyrics =
                                LyricsResult(
                                    source = "LRCLIB",
                                    providerId = LyricsProviderId.LRCLIB,
                                    attribution = "Lyrics provided by LRCLIB",
                                    syncType = SyncType.LINE,
                                    lines =
                                        listOf(
                                            LyricLine(
                                                text = "Sample synced lyric line",
                                                startMs = 20_000L,
                                                endMs = 45_000L,
                                            ),
                                        ),
                                    title = track.title,
                                    artist = track.primaryArtist(),
                                ),
                        )
                }

                override suspend fun getLyrics(
                    track: LyricsTrack,
                    forceRefresh: Boolean,
                ): LyricsResult? = null

                override fun clearState() {
                    _state.value = LyricsUiState.Idle
                }

                override suspend fun clearCache() {}

                override fun close() {}
            }

        composeRule.setContent {
            AnsimuzTheme {
                if (!showQueue) {
                    FullPlayerScreen(
                        playback =
                            PlaybackSnapshot(
                                state = PlaybackState.PLAYING,
                                isPlaying = true,
                                durationMs = 120_000L,
                            ),
                        queue = queue,
                        livePositionMs = 30_000L,
                        onDismiss = {},
                        onTogglePlayPause = {},
                        onPrevious = {},
                        onNext = {},
                        onSeekTo = {},
                        onToggleShuffle = { shuffleToggled = true },
                        onCycleRepeat = { repeatCycled = true },
                        onOpenQueue = {},
                        onRetryCurrent = {},
                        lyricsRepository = fakeLyricsRepo,
                    )
                } else {
                    QueueScreen(
                        queue = queue,
                        playback = PlaybackSnapshot(state = PlaybackState.PLAYING, isPlaying = true),
                        onBack = {},
                        onSkipTo = {},
                        onMove = { _, _ -> },
                        onRemove = { removedId = it },
                        onClear = { cleared = true },
                        onToggleShuffle = {},
                        onCycleRepeat = {},
                        bottomPadding = PaddingValues(0.dp),
                    )
                }
            }
        }
        val songOneNodes = composeRule.onAllNodesWithText("Song One")
        assertEquals(
            "Expected exactly one visible 'Song One'",
            1,
            (0 until songOneNodes.fetchSemanticsNodes().size).count { songOneNodes[it].isDisplayed() },
        )
        composeRule.onNodeWithContentDescription("Like track").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Shuffle off").performClick()
        assertTrue(shuffleToggled)
        composeRule.onNodeWithContentDescription("Repeat mode: OFF").performClick()
        assertTrue(repeatCycled)

        // Open inline sliding Queue card, expand it, then return to Controls (auto-reverses).
        composeRule.onNodeWithContentDescription("Open queue").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Up next").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Expand queue").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Back to controls").performClick()
        composeRule.waitForIdle()

        // Expand inline pull-up Lyrics panel while keeping Controls visible with ANSImuz logo.
        composeRule.onNodeWithText("Lyrics").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sample synced lyric line").assertIsDisplayed()
        composeRule.onNodeWithText("Lyrics provided by LRCLIB").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("ANSImuz").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Shuffle off").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Collapse expanded panel").performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle { showQueue = true }
        composeRule.onNodeWithText("Song Two").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("Song One").fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onAllNodesWithContentDescription("Remove from queue")[0].performClick()
        assertEquals("q2", removedId)
        composeRule.onNodeWithText("Clear").performClick()
        assertTrue(cleared)
    }

    @Test
    fun queueDragHandleReordersUpcomingTracksUsingRealIndices() {
        val e0 =
            QueueEntry(
                "q1",
                "https://www.youtube.com/watch?v=v1",
                "v1",
                "Song One",
                "Artist One",
                durationMs = 120_000L,
            )
        val e1 =
            QueueEntry(
                "q2",
                "https://www.youtube.com/watch?v=v2",
                "v2",
                "Song Two",
                "Artist Two",
                durationMs = 150_000L,
            )
        val e2 =
            QueueEntry(
                "q3",
                "https://www.youtube.com/watch?v=v3",
                "v3",
                "Song Three",
                "Artist Three",
                durationMs = 180_000L,
            )
        var queue by
            mutableStateOf(
                QueueSnapshot(entries = listOf(e0, e1, e2), currentIndex = 0, hasNext = true),
            )
        val moves = mutableListOf<Pair<Int, Int>>()

        composeRule.setContent {
            AnsimuzTheme {
                QueueScreen(
                    queue = queue,
                    playback = PlaybackSnapshot(state = PlaybackState.PLAYING, isPlaying = true),
                    onBack = {},
                    onSkipTo = {},
                    onMove = { from, to ->
                        moves += from to to
                        queue =
                            queue.copy(
                                entries =
                                    queue.entries.toMutableList().apply {
                                        add(to, removeAt(from))
                                    },
                            )
                    },
                    onRemove = {},
                    onClear = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    bottomPadding = PaddingValues(0.dp),
                )
            }
        }

        val handleTwoBounds =
            composeRule.onNodeWithTag("queue_drag_handle_q2").fetchSemanticsNode().boundsInRoot
        val handleThreeBounds =
            composeRule.onNodeWithTag("queue_drag_handle_q3").fetchSemanticsNode().boundsInRoot
        val rowStep = handleTwoBounds.center.y - handleThreeBounds.center.y
        composeRule.onNodeWithTag("queue_drag_handle_q3").performTouchInput {
            down(center)
            moveBy(Offset(0f, -rowStep * 0.6f))
            moveBy(Offset(0f, -rowStep * 0.4f))
            moveBy(Offset(0f, -rowStep * 0.4f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(listOf(2 to 1), moves)
        val songTwoTop =
            composeRule
                .onNodeWithText("Song Two")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val songThreeTop =
            composeRule
                .onNodeWithText("Song Three")
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue("Dragged track should render above its drop target", songThreeTop < songTwoTop)
    }

    @Test
    fun navigationBackStackHandlesTopTabsAndDetailRoutes() {
        val nav = AnsimuzNavigator(listOf(AnsimuzDestination.Home))
        nav.navigate(AnsimuzDestination.Artist("UC1"))
        nav.navigate(AnsimuzDestination.Album("ALB1"))
        assertEquals(AnsimuzDestination.Album("ALB1"), nav.currentDestination)
        assertTrue(nav.popBackStack())
        assertEquals(AnsimuzDestination.Artist("UC1"), nav.currentDestination)
        nav.selectTopTab(AnsimuzDestination.Search)
        assertEquals(AnsimuzDestination.Search, nav.currentDestination)
        assertTrue(nav.popBackStack())
        assertEquals(AnsimuzDestination.Home, nav.currentDestination)
        assertFalse(nav.popBackStack())
    }

    @Test
    fun settingsScreenRendersAudioQualitySectionFirstWithToggleOrderDescriptionsAndRestoredSelection() {
        var selectedQuality by mutableStateOf(AudioQualityPreference.AUTO)
        var recreationToken by mutableIntStateOf(0)

        composeRule.setContent {
            AnsimuzTheme {
                androidx.compose.runtime.key(recreationToken) {
                    SettingsScreen(
                        onBack = {},
                        audioQualityPreference = selectedQuality,
                        onSelectAudioQuality = { selectedQuality = it },
                        onOpenAppearance = {},
                        onOpenPlaybackService = {},
                        onOpenResolverBackend = {},
                        bottomPadding = PaddingValues(0.dp),
                    )
                }
            }
        }

        // Section ordering: Audio Quality first after Settings header, above Others and Developer.
        val audioHeaderTop = composeRule.onNodeWithText("Audio Quality").getUnclippedBoundsInRoot().top
        val othersHeaderTop = composeRule.onNodeWithText("Others").getUnclippedBoundsInRoot().top
        val devHeaderTop = composeRule.onNodeWithText("Developer").getUnclippedBoundsInRoot().top
        assertTrue(audioHeaderTop < othersHeaderTop)
        assertTrue(othersHeaderTop < devHeaderTop)

        composeRule.onNodeWithText("Stream quality").assertIsDisplayed()
        composeRule
            .onNodeWithText("Choose how ANSImuz selects audio streams for playback.")
            .assertIsDisplayed()

        // Segmented toggle options in exact order: AUTO, HIGH, LOW.
        val autoLeft = composeRule.onNodeWithText("AUTO").getUnclippedBoundsInRoot().left
        val highLeft = composeRule.onNodeWithText("HIGH").getUnclippedBoundsInRoot().left
        val lowLeft = composeRule.onNodeWithText("LOW").getUnclippedBoundsInRoot().left
        assertTrue(autoLeft < highLeft)
        assertTrue(highLeft < lowLeft)

        // Single selection + always-visible option explanations.
        composeRule.onNodeWithText("AUTO").assertIsSelected()
        composeRule.onNodeWithText("HIGH").assertIsNotSelected()
        composeRule.onNodeWithText("LOW").assertIsNotSelected()

        composeRule
            .onNodeWithText("AUTO: Automatically selects HIGH on unmetered networks and LOW on metered networks.")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("HIGH: Always requests HIGH stream quality, regardless of the active network type.")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("LOW: Always requests LOW stream quality, regardless of the active network type.")
            .assertIsDisplayed()

        // Selecting HIGH selects only HIGH while keeping all explanations visible.
        composeRule.onNodeWithText("HIGH").performClick()
        composeRule.waitForIdle()
        assertEquals(AudioQualityPreference.HIGH, selectedQuality)
        composeRule.onNodeWithText("AUTO").assertIsNotSelected()
        composeRule.onNodeWithText("HIGH").assertIsSelected()
        composeRule.onNodeWithText("LOW").assertIsNotSelected()
        composeRule
            .onNodeWithText("LOW: Always requests LOW stream quality, regardless of the active network type.")
            .assertIsDisplayed()

        // Simulate recreation preserving LOW selection.
        composeRule.onNodeWithText("LOW").performClick()
        composeRule.runOnIdle { recreationToken++ }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("LOW").assertIsSelected()
        composeRule.onNodeWithText("AUTO").assertIsNotSelected()
        composeRule.onNodeWithText("HIGH").assertIsNotSelected()

        // Existing Others & Developer cards remain present.
        composeRule.onNodeWithText("Appearance").assertIsDisplayed()
        composeRule.onNodeWithText("Playback Service").assertIsDisplayed()
        composeRule.onNodeWithText("Resolver Backend").assertIsDisplayed()
    }

    @Test
    fun fullPlayerAndPlaybackServiceDisplayAccurateNormalizedAudioFormatAndClearOnTrackSwitch() {
        var playback by mutableStateOf(
            PlaybackSnapshot(
                state = PlaybackState.PLAYING,
                isPlaying = true,
                streamGeneration = 1L,
                durationMs = 180_000L,
                detectedMimeType = "audio/mp4a-latm",
                detectedCodecs = "mp4a.40.2",
                detectedBitrate = 128_000,
                detectedSampleRateHz = 44_100,
                detectedChannelCount = 2,
            ),
        )
        var showServiceScreen by mutableStateOf(false)
        val queue =
            QueueSnapshot(
                entries =
                    listOf(
                        QueueEntry(
                            queueId = "q1",
                            sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                            title = "Track One",
                            artist = "Artist",
                            mediaId = "dQw4w9WgXcQ",
                        ),
                    ),
                currentIndex = 0,
            )

        composeRule.setContent {
            AnsimuzTheme {
                if (!showServiceScreen) {
                    FullPlayerScreen(
                        playback = playback,
                        queue = queue,
                        livePositionMs = 10_000L,
                        onDismiss = {},
                        onTogglePlayPause = {},
                        onPrevious = {},
                        onNext = {},
                        onSeekTo = {},
                        onToggleShuffle = {},
                        onCycleRepeat = {},
                        onOpenQueue = {},
                        onRetryCurrent = {},
                    )
                } else {
                    SettingsPlaybackServiceScreen(
                        connectionState = PlaybackConnectionState.CONNECTED,
                        playback = playback,
                        onBack = {},
                        onReconnect = {},
                        bottomPadding = PaddingValues(0.dp),
                    )
                }
            }
        }

        // AAC 44.1 kHz badge shown accurately with "Lossy" popup classification + channel details.
        composeRule.onNodeWithText("AAC · 44.1 kHz").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Lossy").assertIsDisplayed()
        composeRule.onNodeWithText("128 kbps · Stereo").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("FLAC 16/44.1k").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Lossless").fetchSemanticsNodes().isEmpty())

        // Switch to Opus 48 kHz: badge updates, stale AAC clears, no Hi-Res Lossless claim.
        composeRule.runOnIdle {
            playback =
                PlaybackSnapshot(
                    state = PlaybackState.PLAYING,
                    isPlaying = true,
                    streamGeneration = 2L,
                    durationMs = 200_000L,
                    detectedMimeType = "audio/opus",
                    detectedCodecs = "opus",
                    detectedBitrate = 160_000,
                    detectedSampleRateHz = 48_000,
                    detectedChannelCount = 2,
                )
        }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("AAC · 44.1 kHz").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("Opus · 48 kHz").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Lossy").assertIsDisplayed()
        composeRule.onNodeWithText("160 kbps · Stereo").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Hi-Res Lossless").fetchSemanticsNodes().isEmpty())

        // Popup auto-dismisses after 2.5 seconds (plus exit animation).
        composeRule.mainClock.advanceTimeBy(2_750L)
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("160 kbps · Stereo").fetchSemanticsNodes().isEmpty())

        // Playback Service screen displays the same normalized codec identity alongside diagnostic MIME.
        composeRule.runOnIdle { showServiceScreen = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Opus").assertIsDisplayed()
        composeRule.onNodeWithText("48 kHz").assertIsDisplayed()
        composeRule.onNodeWithText("160 kbps").assertIsDisplayed()
        composeRule.onNodeWithText("Stereo").assertIsDisplayed()
        composeRule.onNodeWithText("audio/opus").assertIsDisplayed()

        // Empty/missing metadata safely omits badge without crashing.
        composeRule.runOnIdle {
            showServiceScreen = false
            playback = PlaybackSnapshot(streamGeneration = 3L)
        }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("Opus · 48 kHz").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun fullPlayerBadgeSitsBetweenTimestampsAndArtistNavigates() {
        var clickedFullPlayerArtist = false
        composeRule.setContent {
            AnsimuzTheme {
                FullPlayerScreen(
                    playback =
                        PlaybackSnapshot(
                            state = PlaybackState.PLAYING,
                            isPlaying = true,
                            streamGeneration = 1L,
                            durationMs = 200_000L,
                            detectedMimeType = "audio/opus",
                            detectedCodecs = "opus",
                            detectedBitrate = 160_000,
                            detectedSampleRateHz = 48_000,
                            detectedChannelCount = 2,
                        ),
                    queue =
                        QueueSnapshot(
                            entries =
                                listOf(
                                    QueueEntry(
                                        queueId = "q1",
                                        sourceUrl = "https://www.youtube.com/watch?v=t1",
                                        mediaId = "t1",
                                        title = "Collab Track",
                                        artist = "Artist One, Artist Two",
                                        durationMs = 200_000L,
                                    ),
                                ),
                            currentIndex = 0,
                        ),
                    livePositionMs = 10_000L,
                    onDismiss = {},
                    onTogglePlayPause = {},
                    onPrevious = {},
                    onNext = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onOpenQueue = {},
                    onRetryCurrent = {},
                    onArtistClick = { clickedFullPlayerArtist = true },
                )
            }
        }

        val leftTsBounds = composeRule.onNodeWithText("0:10").assertIsDisplayed().getUnclippedBoundsInRoot()
        val rightTsBounds = composeRule.onNodeWithText("3:20").assertIsDisplayed().getUnclippedBoundsInRoot()
        val badgeNode = composeRule.onNodeWithText("Opus/48kHz").assertIsDisplayed()
        val badgeBounds = badgeNode.getUnclippedBoundsInRoot()
        assertTrue(badgeBounds.left > leftTsBounds.right)
        assertTrue(badgeBounds.right < rightTsBounds.left)
        val badgeCenterY = (badgeBounds.top + badgeBounds.bottom).value / 2f
        val leftCenterY = (leftTsBounds.top + leftTsBounds.bottom).value / 2f
        assertTrue(kotlin.math.abs(badgeCenterY - leftCenterY) < 4f)

        // Clicking badge opens its popup to the right side rather than below overlapping seekbar.
        badgeNode.performClick()
        composeRule.waitForIdle()
        val popupBounds = composeRule.onNodeWithText("Lossy").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(popupBounds.left >= badgeBounds.right)

        composeRule.onNodeWithText("Artist One, Artist Two").assertIsDisplayed().performClick()
        assertTrue(clickedFullPlayerArtist)
    }

    @Test
    fun albumMultiArtistCreditsAndPickerNavigateIndividually() {
        val openedAlbumRefs = mutableListOf<CatalogArtistRef>()
        var pickedArtist: CatalogArtistRef? = null
        var showPicker by mutableStateOf(false)
        val multiAlbum =
            MusicAlbum(
                provider = MusicProvider.YOUTUBE_MUSIC,
                albumId = "ALB_MULTI",
                title = "Collab Tape",
                type = "Album",
                year = "2026",
                artists =
                    listOf(
                        CatalogArtistRef("Artist One", "UC_ONE"),
                        CatalogArtistRef("Artist Two", null),
                    ),
                trackCount = 0,
            )

        composeRule.setContent {
            AnsimuzTheme {
                AlbumScreen(
                    state = AlbumUiState(albumId = "ALB_MULTI", album = multiAlbum),
                    onBack = {},
                    onRetry = {},
                    onOpenArtist = {},
                    onOpenArtistRef = { openedAlbumRefs.add(it) },
                    onPlayAlbum = { _, _, _ -> },
                    onAddAlbumToQueue = {},
                    onQueueTrack = {},
                    bottomPadding = PaddingValues(0.dp),
                )
                if (showPicker) {
                    ArtistPickerDialog(
                        artists =
                            listOf(
                                CatalogArtistRef("Artist One", "UC_ONE", "https://img.example/one.jpg"),
                                CatalogArtistRef("Artist Two", "UC_TWO", "https://img.example/two.jpg"),
                            ),
                        onSelectArtist = { pickedArtist = it },
                        onDismiss = { showPicker = false },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Artist One").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Artist Two").assertIsDisplayed().performClick()
        assertEquals(
            listOf(
                CatalogArtistRef("Artist One", "UC_ONE"),
                CatalogArtistRef("Artist Two", null),
            ),
            openedAlbumRefs,
        )

        composeRule.runOnIdle { showPicker = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Choose artist").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Collab Tape").fetchSemanticsNodes().size <= 1)
        composeRule.onAllNodesWithText("Artist Two").onLast().performClick()
        assertEquals(CatalogArtistRef("Artist Two", "UC_TWO", "https://img.example/two.jpg"), pickedArtist)
    }

    @Test
    fun songOptionsMenuDisplaysRemoveFromCacheAndGreysOutAfterClearingCache() {
        var cachedIds by mutableStateOf(setOf("vid_cached"))
        var removedId: String? = null
        val cachedSong = playableResult("vid_cached", "Snooze")
        val state =
            SearchUiState(
                query = "SZA",
                hasSearched = true,
                results = listOf(cachedSong),
            )

        composeRule.setContent {
            AnsimuzTheme {
                SearchScreen(
                    state = state,
                    onQueryChange = {},
                    onSubmit = {},
                    onProviderChange = {},
                    onPlayResult = {},
                    isResultCached = { it.providerId in cachedIds },
                    onRemoveResultFromCache = { result ->
                        val id = result.providerId ?: return@SearchScreen
                        removedId = id
                        cachedIds = cachedIds - id
                    },
                    onQueueResult = {},
                    bottomPadding = PaddingValues(0.dp),
                )
            }
        }

        // Open options for cached song -> "Remove from cache" is enabled and clears cache on click.
        composeRule.onNodeWithContentDescription("Options for Snooze").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Remove from cache")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals("vid_cached", removedId)

        // Re-opening options after removal keeps "Remove from cache" visible but disabled/non-clickable.
        removedId = null
        composeRule.onNodeWithContentDescription("Options for Snooze").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Add to queue").assertIsDisplayed()
        composeRule
            .onNodeWithText("Remove from cache")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        assertNull(removedId)
    }
}
