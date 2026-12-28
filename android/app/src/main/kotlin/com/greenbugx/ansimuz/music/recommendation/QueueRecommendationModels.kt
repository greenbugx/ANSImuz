package com.greenbugx.ansimuz.music.recommendation

import com.greenbugx.ansimuz.playback.PlaybackContextType
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueEntryOrigin
import com.greenbugx.ansimuz.playback.QueuePlaybackContext

/**
 * Request issued by the playback service to fetch a bounded batch of
 * recommendations for an eligible active queue session.
 */
data class QueueRecommendationRequest(
    val seedVideoId: String,
    val seedTitle: String? = null,
    val seedArtist: String? = null,
    val seedAlbum: String? = null,
    val contextType: PlaybackContextType,
    val contextId: String,
    val provider: String = QueuePlaybackContext.DEFAULT_PROVIDER,
    val region: String = QueuePlaybackContext.DEFAULT_REGION,
    val userScope: String = DEFAULT_USER_SCOPE,
    val batchSize: Int = DEFAULT_BATCH_SIZE,
    val excludeVideoIds: Set<String> = emptySet(),
    val excludeTrackSignatures: Set<String> = emptySet(),
    val usedSeedVideoIds: List<String> = emptyList(),
    val alternateSeedVideoIds: List<String> = emptyList(),
) {
    companion object {
        const val MIN_BATCH_SIZE = 5
        const val DEFAULT_BATCH_SIZE = 7
        const val MAX_BATCH_SIZE = 10
        const val DEFAULT_USER_SCOPE = "local"
    }
}

/**
 * Normalized candidate returned by a catalog recommendation source or decoded
 * from persistent cache. Contains metadata only and NO temporary stream URLs.
 */
data class RecommendedTrackCandidate(
    val videoId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long? = null,
    val artworkUrl: String? = null,
    val sourceUrl: String,
    val baseRankIndex: Int = 0,
    val sourceKind: String = "ytmusic_radio",
) {
    fun toQueueEntry(): QueueEntry =
        QueueEntry.create(
            sourceUrl = sourceUrl,
            mediaId = videoId,
            title = title,
            artist = artist.takeIf { it.isNotBlank() },
            album = album?.takeIf { it.isNotBlank() },
            durationMs = durationMs?.takeIf { it > 0L },
            artworkUri = artworkUrl?.takeIf { it.isNotBlank() },
            origin = QueueEntryOrigin.RECOMMENDATION,
        )
}

/**
 * Outcome returned by [QueueRecommendationProvider.recommendTracksForQueue].
 */
data class QueueRecommendationBatchResult(
    val tracks: List<QueueEntry> = emptyList(),
    val usedSeedVideoId: String = "",
    val fromCache: Boolean = false,
    val providerCalled: Boolean = false,
    val cooldownActive: Boolean = false,
    val retryAfterMs: Long = 0L,
    val errorMessage: String? = null,
)

/**
 * Listener affinity and negative signals gathered locally from Room and fast-skip
 * tracking to score and filter recommendation candidates.
 */
data class QueueRecommendationUserSignals(
    val recentVideoIds: Set<String> = emptySet(),
    val recentSignatures: Set<String> = emptySet(),
    val topArtistWeights: Map<String, Int> = emptyMap(),
    val likedVideoIds: Set<String> = emptySet(),
    val likedArtists: Set<String> = emptySet(),
    val dislikedVideoIds: Set<String> = emptySet(),
    val dislikedSignatures: Set<String> = emptySet(),
    val fastSkippedVideoIds: Set<String> = emptySet(),
) {
    companion object {
        val EMPTY = QueueRecommendationUserSignals()
    }
}

/**
 * Negative feedback signals recorded from active playback interactions.
 */
enum class NegativeSignalReason {
    FAST_SKIP,
    DISLIKED_OR_REMOVED,
}

/**
 * Persistence seam for negative listening feedback (repeated fast skips,
 * unlikes, or explicit recommendation removals) so unit tests run purely in
 * memory while Android production persists across restarts.
 */
interface NegativeRecommendationSignalStore {
    fun recordFastSkip(
        videoId: String?,
        title: String?,
        artist: String?,
    )

    fun recordDislikedOrRemoved(
        videoId: String?,
        title: String?,
        artist: String?,
    )

    fun clearNegativeSignal(
        videoId: String?,
        title: String?,
        artist: String?,
    )

    fun dislikedVideoIds(): Set<String>

    fun dislikedSignatures(): Set<String>

    fun fastSkippedVideoIds(): Set<String>
}
