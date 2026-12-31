package com.greenbugx.ansimuz.music

import androidx.compose.runtime.Immutable
import com.greenbugx.ansimuz.playback.QueueEntry

/**
 * Music discovery providers exposed by the ANSImuz Android backend.
 */
enum class MusicProvider(
    val id: String,
) {
    YOUTUBE_MUSIC("ytmusic"),
    SPOTIFY("spotify"),
    ;

    companion object {
        fun fromId(id: String?): MusicProvider? = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/**
 * Indicates whether a normalized search result can be resolved into playable
 * audio by the existing Android playback backend.
 */
enum class TrackPlayability {
    /** Source URL is supported by Android's on-demand native stream resolver. */
    PLAYABLE,

    /** Catalog metadata only; Android cannot currently resolve this source for playback. */
    METADATA_ONLY,
}

/**
 * Structured error categories reported by [MusicSearchClient].
 */
enum class MusicSearchErrorType {
    EMPTY_QUERY,
    INVALID_QUERY,
    UNSUPPORTED_PROVIDER,
    PROVIDER_INIT_FAILED,
    NETWORK_ERROR,
    RATE_LIMITED,
    MALFORMED_RESPONSE,
    TIMEOUT,
    PROVIDER_UNAVAILABLE,
    NOT_PLAYABLE,
    CANCELLED,
    UNEXPECTED_ERROR,
}

/**
 * Sanitized search failure descriptor free of Python tracebacks, cookies,
 * authorization headers, or signed URLs.
 */
@Immutable
data class MusicSearchError(
    val errorType: MusicSearchErrorType,
    val message: String,
    val providerErrorName: String? = null,
)

/**
 * Exception raised when a caller tries to queue or play an unsupported
 * (metadata-only) search result.
 */
class MusicSearchException(
    val error: MusicSearchError,
    cause: Throwable? = null,
) : RuntimeException("[${error.errorType}] ${error.message}", cause)

/**
 * Immutable normalized track returned by [MusicSearchClient].
 *
 * Distinct from [QueueEntry]: [providerId] identifies the track on its origin
 * service, while [QueueEntry.queueId] uniquely identifies a queued instance.
 * Never contains signed audio URLs, cookies, or HTTP headers.
 */
@Immutable
data class MusicSearchResult(
    val providerId: String?,
    val provider: MusicProvider,
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val durationMs: Long? = null,
    val artworkUrl: String? = null,
    val sourceUrl: String? = null,
    val playability: TrackPlayability,
) {
    val isPlayable: Boolean
        get() = playability == TrackPlayability.PLAYABLE && !sourceUrl.isNullOrBlank()

    val artistDisplay: String
        get() = artists.joinToString(", ")

    /**
     * Converts this result into a [QueueEntry] only when [isPlayable] is true.
     * Returns `null` for [TrackPlayability.METADATA_ONLY] results.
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
        "MusicSearchResult(provider=${provider.id}, providerId=$providerId, title=$title, " +
            "artists=$artistDisplay, album=$album, durationMs=$durationMs, " +
            "hasArtwork=${artworkUrl != null}, playability=$playability, sourceUrl=<redacted>)"
}

/**
 * Normalized artist match returned alongside track search results.
 */
@Immutable
data class MusicSearchArtist(
    val artistId: String,
    val name: String,
    val description: String? = null,
    val artworkUrl: String? = null,
)

/**
 * Normalized Album or EP match returned alongside track search results.
 */
@Immutable
data class MusicSearchAlbum(
    val albumId: String,
    val title: String,
    val releaseType: String = "Album",
    val artists: List<String> = emptyList(),
    val year: String? = null,
    val artworkUrl: String? = null,
) {
    val artistDisplay: String
        get() = artists.joinToString(", ")

    val descriptionDisplay: String
        get() =
            listOfNotNull(
                releaseType.takeIf { it.isNotBlank() },
                artistDisplay.takeIf { it.isNotBlank() },
                year?.takeIf { it.isNotBlank() },
            ).joinToString(" • ")
}

/**
 * Unified mixed search item displayed in score order without section silos.
 */
sealed interface MusicSearchFeedItem {
    val stableKey: String

    @Immutable
    data class Artist(
        val artist: MusicSearchArtist,
    ) : MusicSearchFeedItem {
        override val stableKey: String
            get() = "artist:${artist.artistId}"
    }

    @Immutable
    data class Album(
        val album: MusicSearchAlbum,
    ) : MusicSearchFeedItem {
        override val stableKey: String
            get() = "album:${album.albumId}"
    }

    @Immutable
    data class Song(
        val song: MusicSearchResult,
    ) : MusicSearchFeedItem {
        override val stableKey: String
            get() = "song:${song.provider.id}:${song.providerId ?: song.title}:${song.artistDisplay}"
    }
}

/**
 * Immutable structured response returned by [MusicSearchClient.searchTracks].
 *
 * An ordinary empty result set is represented as [isSuccess] `== true` with
 * [results] `== emptyList()` and [error] `== null`.
 */
@Immutable
data class MusicSearchResponse(
    val query: String,
    val provider: MusicProvider,
    val results: List<MusicSearchResult> = emptyList(),
    val artistResults: List<MusicSearchArtist> = emptyList(),
    val albumResults: List<MusicSearchAlbum> = emptyList(),
    val mixedResults: List<MusicSearchFeedItem> = emptyList(),
    val resultCount: Int = results.size,
    val elapsedMs: Long = 0L,
    val normalizationMs: Long = 0L,
    val error: MusicSearchError? = null,
) {
    val isSuccess: Boolean
        get() = error == null
}

/**
 * Observer notified when the active search finishes with a non-stale response.
 */
fun interface MusicSearchListener {
    fun onSearchCompleted(response: MusicSearchResponse)
}
