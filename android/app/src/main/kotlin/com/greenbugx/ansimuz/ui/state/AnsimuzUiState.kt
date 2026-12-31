package com.greenbugx.ansimuz.ui.state

import androidx.compose.runtime.Immutable
import com.greenbugx.ansimuz.history.SearchHistoryEntry
import com.greenbugx.ansimuz.library.CustomPlaylist
import com.greenbugx.ansimuz.library.LibraryTrackItem
import com.greenbugx.ansimuz.library.LikedAlbumItem
import com.greenbugx.ansimuz.library.LikedPlaylistItem
import com.greenbugx.ansimuz.music.AudioQualityPreference
import com.greenbugx.ansimuz.music.BackendDebugMetrics
import com.greenbugx.ansimuz.music.CatalogArtistRef
import com.greenbugx.ansimuz.music.MusicAlbum
import com.greenbugx.ansimuz.music.MusicAlbumSummary
import com.greenbugx.ansimuz.music.MusicArtist
import com.greenbugx.ansimuz.music.MusicPlaylist
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchAlbum
import com.greenbugx.ansimuz.music.MusicSearchArtist
import com.greenbugx.ansimuz.music.MusicSearchFeedItem
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.ResolverStatus
import com.greenbugx.ansimuz.music.SearchResultRanker

enum class ThemePreference(
    val label: String,
) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

enum class HomeMood(
    val label: String,
    val query: String,
) {
    ALL("All", "top music"),
    SAD("Sad", "sad songs"),
    ROMANCE("Romance", "romantic songs"),
    FEEL_GOOD("Feel good", "feel good songs"),
    RELAX("Relax", "relaxing chill music"),
    FOCUS("Focus", "focus instrumental music"),
    ENERGY("Energy", "workout energetic music"),
    PARTY("Party", "party dance hits"),
}

enum class HomeSectionLayout {
    SONG_LIST,
    SONG_ROW,
    ALBUM_ROW,
    PLAYLIST_ROW,
    GRID,
}

enum class HomeItemKind {
    SONG,
    ALBUM,
    PLAYLIST,
}

@Immutable
data class HomeFeedItem(
    val kind: HomeItemKind,
    val id: String,
    val title: String,
    val subtitle: String = "",
    val artistDisplay: String = "",
    val artworkUrl: String? = null,
    val sourceUrl: String? = null,
    val durationMs: Long? = null,
) {
    fun toSearchResult(): MusicSearchResult? {
        if (kind != HomeItemKind.SONG) return null
        val url = sourceUrl ?: "https://www.youtube.com/watch?v=$id"
        return MusicSearchResult(
            providerId = id,
            provider = MusicProvider.YOUTUBE_MUSIC,
            title = title,
            artists = artistDisplay.takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList(),
            durationMs = durationMs,
            artworkUrl = artworkUrl,
            sourceUrl = url,
            playability = com.greenbugx.ansimuz.music.TrackPlayability.PLAYABLE,
        )
    }
}

@Immutable
data class HomeFeedSection(
    val title: String,
    val layout: HomeSectionLayout,
    val items: List<HomeFeedItem>,
)

@Immutable
data class HomeUiState(
    val selectedMood: HomeMood = HomeMood.ALL,
    val isLoading: Boolean = false,
    val tracks: List<MusicSearchResult> = emptyList(),
    val sections: List<HomeFeedSection> = emptyList(),
    val recentTracks: List<MusicSearchResult> = emptyList(),
    val errorMessage: String? = null,
    /** True when local history produced at least one personal Home row. */
    val hasPersonalRows: Boolean = false,
    val recentQueries: List<String> = emptyList(),
)

data class SearchUiState(
    val query: String = "",
    val provider: MusicProvider = MusicProvider.YOUTUBE_MUSIC,
    val isLoading: Boolean = false,
    val hasSearched: Boolean = false,
    val results: List<MusicSearchResult> = emptyList(),
    val artistResults: List<MusicSearchArtist> = emptyList(),
    val albumResults: List<MusicSearchAlbum> = emptyList(),
    val mixedResults: List<MusicSearchFeedItem> = emptyList(),
    val errorMessage: String? = null,
    val history: List<SearchHistoryEntry> = emptyList(),
) {
    fun effectiveMixedResults(): List<MusicSearchFeedItem> {
        if (mixedResults.isNotEmpty()) return mixedResults
        if (artistResults.isEmpty() && albumResults.isEmpty()) {
            return results.map { MusicSearchFeedItem.Song(it) }
        }
        return SearchResultRanker.rankMixedItems(
            query = query,
            songs = results,
            artists = artistResults,
            albums = albumResults,
        )
    }
}

@Immutable
data class ArtistUiState(
    val artistId: String = "",
    val isLoading: Boolean = false,
    val artist: MusicArtist? = null,
    val allEps: List<MusicAlbumSummary>? = null,
    val allAlbums: List<MusicAlbumSummary>? = null,
    val allSingles: List<MusicAlbumSummary>? = null,
    val isLoadingReleases: Boolean = false,
    val errorMessage: String? = null,
)

@Immutable
data class ArtistPickerUiState(
    val artists: List<CatalogArtistRef>,
)

@Immutable
data class AlbumUiState(
    val albumId: String = "",
    val isLoading: Boolean = false,
    val album: MusicAlbum? = null,
    val errorMessage: String? = null,
)

@Immutable
data class PlaylistUiState(
    val playlistId: String = "",
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val playlist: MusicPlaylist? = null,
    val errorMessage: String? = null,
    val paginationError: String? = null,
)

data class LibraryUiState(
    val likedSongs: List<LibraryTrackItem> = emptyList(),
    val customPlaylists: List<CustomPlaylist> = emptyList(),
    val likedPlaylists: List<LikedPlaylistItem> = emptyList(),
    val likedAlbums: List<LikedAlbumItem> = emptyList(),
)

@Immutable
data class SettingsUiState(
    val themePreference: ThemePreference = ThemePreference.DARK,
    val audioQualityPreference: AudioQualityPreference = AudioQualityPreference.AUTO,
    val isLoadingStatus: Boolean = false,
    val resolverStatus: ResolverStatus? = null,
    val debugMetrics: BackendDebugMetrics? = null,
    val statusError: String? = null,
)
