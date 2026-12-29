package com.greenbugx.ansimuz.music.stream

import com.greenbugx.ansimuz.music.EffectiveAudioQuality
import com.greenbugx.ansimuz.music.ResolvedAudioStream

/**
 * Project-owned audio stream contract. Catalog/Home code depends on this
 * boundary, and stream URLs/headers stay memory-only behind it.
 */
interface AudioStreamResolver {
    suspend fun resolve(
        videoId: String,
        quality: EffectiveAudioQuality = EffectiveAudioQuality.HIGH,
        forceRefresh: Boolean = false,
    ): ResolvedAudioStream

    fun evict(videoId: String)

    fun cachedStreamCount(): Int

    fun streamCacheHits(): Long

    fun streamCacheMisses(): Long

    fun streamSingleFlightJoined(): Long = 0L

    fun streamResolveSuccesses(): Long = 0L

    fun streamResolveFailures(): Long = 0L
}
