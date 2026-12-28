package com.greenbugx.ansimuz.playback

import androidx.compose.runtime.Immutable
import java.util.UUID

/**
 * Repeat modes supported by [PlaybackQueueManager] and [AnsimuzPlaybackService].
 */
enum class RepeatMode {
    OFF,
    ONE,
    ALL,
}

/**
 * Tracks how an item entered the playback queue so recommendation autoplay can
 * prioritize recommendations ahead of trailing search results without disturbing
 * explicitly queued tracks or protected collections.
 */
enum class QueueEntryOrigin {
    DEFAULT,
    SEARCH_RESULT,
    MANUAL,
    COLLECTION,
    RECOMMENDATION,
}

/**
 * Identifies the originating playback context of a queue session.
 *
 * Protected collection contexts must never receive automatic recommendation
 * generation or queue replenishment.
 */
enum class PlaybackContextType {
    UNSPECIFIED,
    SEARCH_PLAYBACK,
    STANDALONE_SONG,
    MANUAL_QUEUE,
    ALBUM,
    PLAYLIST,
    LIKED_SONGS,
    USER_PLAYLIST,
    LIBRARY_COLLECTION,
    LOCAL_MUSIC,
    DOWNLOADS,
    ;

    val supportsRecommendationAutoplay: Boolean
        get() =
            when (this) {
                SEARCH_PLAYBACK,
                STANDALONE_SONG,
                MANUAL_QUEUE,
                -> true
                UNSPECIFIED,
                ALBUM,
                PLAYLIST,
                LIKED_SONGS,
                USER_PLAYLIST,
                LIBRARY_COLLECTION,
                LOCAL_MUSIC,
                DOWNLOADS,
                -> false
            }

    val isProtectedCollection: Boolean
        get() =
            when (this) {
                ALBUM,
                PLAYLIST,
                LIKED_SONGS,
                USER_PLAYLIST,
                LIBRARY_COLLECTION,
                LOCAL_MUSIC,
                DOWNLOADS,
                -> true
                UNSPECIFIED,
                SEARCH_PLAYBACK,
                STANDALONE_SONG,
                MANUAL_QUEUE,
                -> false
            }
}

/**
 * Immutable context metadata bound to the current queue session.
 *
 * Note: contains no cookies, authorization headers, or signed stream URLs.
 */
@Immutable
data class QueuePlaybackContext(
    val type: PlaybackContextType = PlaybackContextType.UNSPECIFIED,
    val contextId: String = "unspecified",
    val initialSeedVideoId: String? = null,
    val usedSeedVideoIds: List<String> = emptyList(),
    val batchesRequested: Int = 0,
    val recommendationsAdded: Int = 0,
    val provider: String = DEFAULT_PROVIDER,
    val region: String = DEFAULT_REGION,
    val sourceId: String? = null,
) {
    val isRecommendationEligible: Boolean
        get() = type.supportsRecommendationAutoplay

    val isProtectedCollection: Boolean
        get() = type.isProtectedCollection

    fun withAddedRecommendations(
        seedVideoId: String?,
        addedCount: Int,
    ): QueuePlaybackContext {
        val cleanSeed = seedVideoId?.trim()?.takeIf { it.isNotEmpty() }
        val updatedSeeds =
            if (cleanSeed == null || cleanSeed in usedSeedVideoIds) {
                usedSeedVideoIds
            } else {
                usedSeedVideoIds + cleanSeed
            }
        return copy(
            usedSeedVideoIds = updatedSeeds,
            batchesRequested = batchesRequested + 1,
            recommendationsAdded = recommendationsAdded + addedCount.coerceAtLeast(0),
        )
    }

    override fun toString(): String =
        "QueuePlaybackContext(type=$type, contextId=$contextId, batchesRequested=$batchesRequested, " +
            "recommendationsAdded=$recommendationsAdded, provider=$provider, region=$region)"

    companion object {
        const val DEFAULT_PROVIDER = "youtube_music"
        const val DEFAULT_REGION = "US"

        val EMPTY =
            QueuePlaybackContext(
                type = PlaybackContextType.UNSPECIFIED,
                contextId = "unspecified",
            )

        fun create(
            type: PlaybackContextType,
            initialSeedVideoId: String? = null,
            provider: String = DEFAULT_PROVIDER,
            region: String = DEFAULT_REGION,
            sourceId: String? = null,
        ): QueuePlaybackContext {
            if (type == PlaybackContextType.UNSPECIFIED &&
                initialSeedVideoId.isNullOrBlank() &&
                sourceId.isNullOrBlank()
            ) {
                return EMPTY
            }
            return QueuePlaybackContext(
                type = type,
                contextId = UUID.randomUUID().toString(),
                initialSeedVideoId = initialSeedVideoId?.trim()?.takeIf { it.isNotEmpty() },
                provider = provider.trim().ifEmpty { DEFAULT_PROVIDER },
                region = region.trim().ifEmpty { DEFAULT_REGION },
                sourceId = sourceId?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
    }
}

/**
 * Immutable queue entry representing a single playable source.
 *
 * Security and identity invariants:
 * - [queueId] uniquely identifies this entry inside a queue. Duplicate entries
 *   referencing the same [mediaId] or [sourceUrl] must have distinct [queueId]s.
 * - [sourceUrl] holds the original source URL (e.g., YouTube watch URL) used to
 *   resolve playback on demand - never a temporary signed stream URL.
 * - Never stores cookies, authorization values, or HTTP headers.
 */
@Immutable
data class QueueEntry(
    val queueId: String,
    val sourceUrl: String,
    val mediaId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val artworkUri: String? = null,
    val origin: QueueEntryOrigin = QueueEntryOrigin.DEFAULT,
) {
    init {
        require(queueId.isNotBlank()) { "queueId must not be blank." }
        require(sourceUrl.isNotBlank()) { "sourceUrl must not be blank." }
    }

    override fun toString(): String =
        "QueueEntry(queueId=$queueId, mediaId=$mediaId, title=$title, artist=$artist, " +
            "album=$album, durationMs=$durationMs, origin=$origin, hasArtwork=${artworkUri != null}, " +
            "sourceUrl=<redacted>)"

    companion object {
        /**
         * Creates a [QueueEntry] with a freshly generated unique [queueId].
         */
        fun create(
            sourceUrl: String,
            mediaId: String? = null,
            title: String? = null,
            artist: String? = null,
            album: String? = null,
            durationMs: Long? = null,
            artworkUri: String? = null,
            origin: QueueEntryOrigin = QueueEntryOrigin.DEFAULT,
        ): QueueEntry =
            QueueEntry(
                queueId = UUID.randomUUID().toString(),
                sourceUrl = sourceUrl,
                mediaId = mediaId,
                title = title,
                artist = artist,
                album = album,
                durationMs = durationMs,
                artworkUri = artworkUri,
                origin = origin,
            )
    }
}

/**
 * Immutable snapshot of the service-owned playback queue.
 *
 * Never contains signed stream URLs, cookies, or HTTP headers.
 */
@Immutable
data class QueueSnapshot(
    val entries: List<QueueEntry> = emptyList(),
    val currentIndex: Int = -1,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val isResolving: Boolean = false,
    val resolvingQueueId: String? = null,
    val queueVersion: Long = 0L,
    val playbackContext: QueuePlaybackContext = QueuePlaybackContext.EMPTY,
) {
    val currentEntry: QueueEntry?
        get() = entries.getOrNull(currentIndex)
}

/**
 * Optional display metadata supplied by a [QueueEntry] so session metadata
 * reflects both queue info and resolved stream info without inventing fields.
 */
@Immutable
data class QueueTrackMetadata(
    val mediaId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val artworkUri: String? = null,
)
