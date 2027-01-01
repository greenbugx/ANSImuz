package com.greenbugx.ansimuz.music.catalog

import com.greenbugx.ansimuz.music.CatalogArtistRef
import com.greenbugx.ansimuz.music.identity.CatalogCandidate
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import com.greenbugx.ansimuz.music.monochrome.MonochromeTrack

/** A recommendation matched to a verified YouTube Music catalog track. */
data class MatchedTrack(
    val monochrome: MonochromeTrack,
    val candidate: CatalogCandidate,
    val score: Double,
)

/** A Monochrome album matched to a verified YouTube Music album browse id. */
data class MatchedAlbum(
    val albumId: String,
    val title: String,
    val artistNames: List<String>,
    val score: Double,
    val artworkUrl: String? = null,
    val releaseType: String? = null,
)

/** Outcome of matching a Monochrome album against YouTube Music, preserving clean-miss vs failure. */
data class AlbumMatchAttempt(
    val matched: MatchedAlbum? = null,
    val searchSucceeded: Boolean = true,
)

/**
 * Project-owned YouTube Music catalog contract consumed by the Home feed and
 * stream/music backend. No InnerTube DTO leaves this boundary; every method
 * returns the existing JSON envelope formats or normalized match models.
 */
interface YouTubeMusicCatalogDataSource {
    suspend fun searchJson(
        query: String,
        limit: Int,
    ): String

    suspend fun radioItemsJson(
        videoId: String,
        limit: Int,
    ): String

    suspend fun homeJson(limit: Int): String

    suspend fun albumJson(albumId: String): String

    suspend fun artistJson(artistId: String): String

    suspend fun artistAlbumsJson(
        artistId: String,
        limit: Int,
        browseId: String?,
        params: String?,
        section: String,
    ): String

    suspend fun playlistJson(
        playlistId: String,
        limit: Int,
        offset: Int,
    ): String

    suspend fun matchTrack(track: MonochromeTrack): MatchedTrack?

    suspend fun matchAlbum(album: MonochromeAlbum): MatchedAlbum?

    /**
     * Attempts to match [album] while distinguishing a clean empty/miss result
     * ([AlbumMatchAttempt.searchSucceeded] = true, `matched` = null) from a network/transport failure.
     */
    suspend fun matchAlbumAttempt(album: MonochromeAlbum): AlbumMatchAttempt {
        val result = runCatching { matchAlbum(album) }
        return if (result.isSuccess) {
            AlbumMatchAttempt(matched = result.getOrNull(), searchSucceeded = true)
        } else {
            AlbumMatchAttempt(matched = null, searchSucceeded = false)
        }
    }

    /** Searches YouTube Music albums directly for a category/mood query. */
    suspend fun searchAlbums(
        query: String,
        limit: Int,
    ): List<MatchedAlbum> = emptyList()

    /** Returns structured artist references (including channel browse IDs) for a track videoId. */
    suspend fun trackArtists(videoId: String): List<CatalogArtistRef> = emptyList()

    /** Resolves the best matching YouTube Music artist channel browse ID by display name. */
    suspend fun resolveArtistIdByName(name: String): String? = null

    /** Enriches artist references with resolved channel IDs and artist profile artwork URLs. */
    suspend fun enrichArtistProfiles(artists: List<CatalogArtistRef>): List<CatalogArtistRef> = artists

    /** Genre/mood picker options sourced from YouTube Music browse chips/sections. */
    suspend fun pickerCatalogJson(): String = """{"ok":false}"""

    /** Initial artist suggestions sourced from one anonymous charts/Home browse page. */
    suspend fun artistSuggestionsJson(limit: Int): String = """{"ok":false}"""

    /** Verified artist search for the taste picker's debounced query field. */
    suspend fun searchArtistsJson(
        query: String,
        limit: Int,
    ): String = """{"ok":false}"""

    /** Anonymous category/mood browse page sections (songs, albums, playlists). */
    suspend fun categoryBrowseJson(
        categoryId: String,
        browseParams: String?,
        limit: Int,
    ): String = """{"ok":false}"""
}
