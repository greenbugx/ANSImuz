package com.greenbugx.ansimuz.music.stream

import com.greenbugx.ansimuz.music.EffectiveAudioQuality
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private val DEFAULT_CACHE_VERSION: StateFlow<Long> = MutableStateFlow(0L).asStateFlow()

/**
 * Project-owned audio stream contract. Catalog/Home code depends on this
 * boundary, and stream URLs/headers stay memory-only behind it.
 */
interface AudioStreamResolver {
    val cacheVersion: StateFlow<Long>
        get() = DEFAULT_CACHE_VERSION

    suspend fun resolve(
        videoId: String,
        quality: EffectiveAudioQuality = EffectiveAudioQuality.HIGH,
        forceRefresh: Boolean = false,
    ): ResolvedAudioStream

    fun isCached(videoId: String): Boolean = false

    fun cachedUrls(videoId: String): List<String> = emptyList()

    fun evict(videoId: String)

    fun cachedStreamCount(): Int

    fun streamCacheHits(): Long

    fun streamCacheMisses(): Long

    fun streamSingleFlightJoined(): Long = 0L

    fun streamResolveSuccesses(): Long = 0L

    fun streamResolveFailures(): Long = 0L
}
