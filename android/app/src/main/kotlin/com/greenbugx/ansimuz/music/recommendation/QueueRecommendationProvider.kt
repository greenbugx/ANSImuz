package com.greenbugx.ansimuz.music.recommendation

import java.util.concurrent.CompletableFuture

/**
 * Provider abstraction separating queue replenishment inside the playback
 * service from concrete catalog, caching, and scoring implementations.
 */
interface QueueRecommendationProvider {
    fun recommendTracksForQueue(
        request: QueueRecommendationRequest,
    ): CompletableFuture<QueueRecommendationBatchResult>

    fun recordNegativeSignal(
        videoId: String?,
        title: String?,
        artist: String?,
        reason: NegativeSignalReason,
    ) {
        // Optional hook for implementations backed by preference/skip stores.
    }

    fun clearNegativeSignal(
        videoId: String?,
        title: String?,
        artist: String?,
    ) {
        // Optional hook when the user explicitly likes a track.
    }
}
