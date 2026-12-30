package com.greenbugx.ansimuz.music

import androidx.compose.runtime.Immutable
import com.greenbugx.ansimuz.playback.QueueEntry

/**
 * Release section supported by [MusicCatalogClient.getArtistAlbums].
 */
enum class ArtistReleaseSection(
    val id: String,
) {
    EPS("eps"),
    ALBUMS("albums"),
    SINGLES("singles"),
}

/**
 * Structured error categories reported by [MusicCatalogClient].
 */
enum class MusicCatalogErrorType {
    INVALID_ID,
    INVALID_ARGUMENT,
    NETWORK_ERROR,
    RATE_LIMITED,
    UNAVAILABLE,
    MALFORMED_RESPONSE,
    TIMEOUT,
    UNSUPPORTED_OPERATION,
    PROVIDER_INIT_FAILED,
    TRACK_UNAVAILABLE,
    CANCELLED,
    UNEXPECTED_ERROR,
}

/**
 * Sanitized catalog error free of tracebacks, cookies, authorization headers,
 * or signed URLs.
 */
@Immutable
data class MusicCatalogError(
    val errorType: MusicCatalogErrorType,
    val message: String,
    val providerErrorName: String? = null,
)

class MusicCatalogException(
    val error: MusicCatalogError,
    cause: Throwable? = null,
) : RuntimeException("[${error.errorType}] ${error.message}", cause)

/**
 * Immutable generic response envelope returned by [MusicCatalogClient].
 */
@Immutable
data class MusicCatalogResponse<T>(
    val provider: MusicProvider,
    val data: T? = null,
    val elapsedMs: Long = 0L,
    val normalizationMs: Long = 0L,
    val error: MusicCatalogError? = null,
) {
    val isSuccess: Boolean
        get() = error == null && data != null
}

/**
 * Artist reference attached to catalog albums and tracks.
 */
@Immutable
data class CatalogArtistRef(
    val name: String,
    val artistId: String? = null,
    val artworkUrl: String? = null,
)

/**
 * Immutable catalog track belonging to an artist's top tracks, an album, or a
 * playlist. Distinct from [QueueEntry]: [providerId] is the YouTube videoId,
 * while [QueueEntry.queueId] uniquely identifies a queued instance.
 */
@Immutable
data class MusicCatalogTrack(
    val provider: MusicProvider,
    val providerId: String?,
    val setVideoId: String? = null,
    val title: String,
    val artists: List<CatalogArtistRef> = emptyList(),
    val album: String? = null,
    val albumId: String? = null,
    val durationMs: Long? = null,
    val artworkUrl: String? = null,
    val sourceUrl: String? = null,
    val position: Int = 0,
    val trackNumber: Int? = null,
    val playCount: String? = null,
    val playability: TrackPlayability,
    val unavailableReason: String? = null,
) {
    val isPlayable: Boolean
        get() = playability == TrackPlayability.PLAYABLE && !sourceUrl.isNullOrBlank()

    val artistDisplay: String
        get() = artists.joinToString(", ") { it.name }

    /**
     * Converts this catalog track into a [QueueEntry] only when [isPlayable]
     * is true. Returns `null` for unavailable or metadata-only tracks.
     */
    fun toQueueEntry(): QueueEntry? {
        if (!isPlayable) return null
        val url = sourceUrl ?: return null
        return QueueEntry.create(
            sourceUrl = url,
            mediaId = providerId,
            title = title,
            artist = artistDisplay.takeIf { it.isNotBlank() },
            album = album,
            durationMs = durationMs,
            artworkUri = artworkUrl,
        )
    }

    override fun toString(): String =
        "MusicCatalogTrack(provider=${provider.id}, providerId=$providerId, title=$title, " +
            "pos=$position, trackNumber=$trackNumber, playability=$playability, " +
            "hasArtwork=${artworkUrl != null}, sourceUrl=<redacted>)"
}

/**
 * Lightweight release summary displayed inside artist views.
 */
@Immutable
data class MusicAlbumSummary(
    val provider: MusicProvider,
    val albumId: String?,
    val title: String,
    val type: String? = null,
    val year: String? = null,
    val artists: List<CatalogArtistRef> = emptyList(),
    val artworkUrl: String? = null,
    val audioPlaylistId: String? = null,
    val sourceUrl: String? = null,
)

/**
 * Full artist details plus top releases and browse pointers for loading full
 * albums/singles lists via [MusicCatalogClient.getArtistAlbums].
 */
@Immutable
data class MusicArtist(
    val provider: MusicProvider,
    val artistId: String,
    val name: String,
    val description: String? = null,
    val subscribers: String? = null,
    val monthlyListeners: String? = null,
    val views: String? = null,
    val artworkUrl: String? = null,
    val sourceUrl: String? = null,
    val topTracks: List<MusicCatalogTrack> = emptyList(),
    val songsPlaylistId: String? = null,
    val eps: List<MusicAlbumSummary> = emptyList(),
    val epsBrowseId: String? = null,
    val epsParams: String? = null,
    val albums: List<MusicAlbumSummary> = emptyList(),
    val albumsBrowseId: String? = null,
    val albumsParams: String? = null,
    val singles: List<MusicAlbumSummary> = emptyList(),
    val singlesBrowseId: String? = null,
    val singlesParams: String? = null,
)

/**
 * Result of [MusicCatalogClient.getArtistAlbums].
 */
@Immutable
data class MusicArtistReleases(
    val artistId: String,
    val section: ArtistReleaseSection,
    val items: List<MusicAlbumSummary>,
    val itemCount: Int = items.size,
)

/**
 * Full album metadata and ordered track listing.
 */
@Immutable
data class MusicAlbum(
    val provider: MusicProvider,
    val albumId: String,
    val title: String,
    val type: String? = null,
    val description: String? = null,
    val year: String? = null,
    val artists: List<CatalogArtistRef> = emptyList(),
    val artworkUrl: String? = null,
    val audioPlaylistId: String? = null,
    val trackCount: Int,
    val durationMs: Long? = null,
    val sourceUrl: String? = null,
    val tracks: List<MusicCatalogTrack> = emptyList(),
)

/**
 * Bounded page of playlist metadata and ordered tracks.
 *
 * Pagination note: because `ytmusicapi==1.12.4` does not expose opaque
 * continuation tokens, [offset] and [nextOffset] represent bounded slice
 * pagination over YouTube Music's internal continuation loop.
 */
@Immutable
data class MusicPlaylist(
    val provider: MusicProvider,
    val playlistId: String,
    val title: String,
    val owner: String? = null,
    val description: String? = null,
    val privacy: String? = null,
    val artworkUrl: String? = null,
    val trackCount: Int,
    val durationMs: Long? = null,
    val sourceUrl: String? = null,
    val offset: Int = 0,
    val pageLimit: Int = 100,
    val hasMore: Boolean = false,
    val nextOffset: Int? = null,
    val tracks: List<MusicCatalogTrack> = emptyList(),
)

/**
 * Describes a catalog track skipped during queue conversion because it is
 * unavailable or lacks a playable source URL.
 */
@Immutable
data class SkippedCatalogTrack(
    val position: Int,
    val title: String,
    val providerId: String?,
    val reason: String,
)

/**
 * Result of adding or replacing the playback queue from an album or playlist.
 */
@Immutable
data class CatalogQueueResult(
    val addedCount: Int,
    val skippedTracks: List<SkippedCatalogTrack> = emptyList(),
)

/**
 * On-demand metadata displayed in the Song "About" card.
 */
@Immutable
data class SongAboutDetails(
    val album: String? = null,
    val releaseDate: String? = null,
    val plays: String? = null,
    val likes: String? = null,
    val performedBy: String? = null,
    val writtenBy: String? = null,
    val producedBy: String? = null,
)
