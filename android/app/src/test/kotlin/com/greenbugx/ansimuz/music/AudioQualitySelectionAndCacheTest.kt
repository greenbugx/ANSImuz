package com.greenbugx.ansimuz.music

import android.content.SharedPreferences
import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.music.stream.InnerTubeXStreamResolver
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ExtractedStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Instant

class AudioQualitySelectionAndCacheTest {
    @Test
    fun preferenceResolvesEffectiveQualityAccuratelyForNetworkState() {
        assertEquals(EffectiveAudioQuality.LOW, AudioQualityPreference.AUTO.resolveEffectiveQuality(isMetered = true))
        assertEquals(EffectiveAudioQuality.HIGH, AudioQualityPreference.AUTO.resolveEffectiveQuality(isMetered = false))

        assertEquals(EffectiveAudioQuality.HIGH, AudioQualityPreference.HIGH.resolveEffectiveQuality(isMetered = true))
        assertEquals(EffectiveAudioQuality.HIGH, AudioQualityPreference.HIGH.resolveEffectiveQuality(isMetered = false))

        assertEquals(EffectiveAudioQuality.LOW, AudioQualityPreference.LOW.resolveEffectiveQuality(isMetered = true))
        assertEquals(EffectiveAudioQuality.LOW, AudioQualityPreference.LOW.resolveEffectiveQuality(isMetered = false))
    }

    @Test
    fun missingOrInvalidStoredValuesFallBackSafelyToAuto() {
        assertEquals(AudioQualityPreference.AUTO, AudioQualityPreference.fromStorageValue(null))
        assertEquals(AudioQualityPreference.AUTO, AudioQualityPreference.fromStorageValue(""))
        assertEquals(AudioQualityPreference.AUTO, AudioQualityPreference.fromStorageValue("   "))
        assertEquals(AudioQualityPreference.AUTO, AudioQualityPreference.fromStorageValue("ULTRA_HD"))
        assertEquals(AudioQualityPreference.AUTO, AudioQualityPreference.fromStorageValue("auto"))
        assertEquals(AudioQualityPreference.HIGH, AudioQualityPreference.fromStorageValue("high"))
        assertEquals(AudioQualityPreference.LOW, AudioQualityPreference.fromStorageValue("LOW"))
    }

    @Test
    fun sharedPrefsStorePersistsAndRestoresAcrossStoreInstances() {
        val backingPrefs = FakeSharedPreferences()
        val firstStore = SharedPrefsAudioQualityPreferenceStore(backingPrefs)
        assertEquals(AudioQualityPreference.AUTO, firstStore.getPreference())

        firstStore.setPreference(AudioQualityPreference.HIGH)
        assertEquals(AudioQualityPreference.HIGH, firstStore.getPreference())
        assertEquals(
            "HIGH",
            backingPrefs.getString(SharedPrefsAudioQualityPreferenceStore.KEY_AUDIO_QUALITY_PREFERENCE, null),
        )

        val recreatedStore = SharedPrefsAudioQualityPreferenceStore(backingPrefs)
        assertEquals(AudioQualityPreference.HIGH, recreatedStore.getPreference())

        backingPrefs
            .edit()
            .putString(SharedPrefsAudioQualityPreferenceStore.KEY_AUDIO_QUALITY_PREFERENCE, "CORRUPT")
            .apply()
        val fallbackStore = SharedPrefsAudioQualityPreferenceStore(backingPrefs)
        assertEquals(AudioQualityPreference.AUTO, fallbackStore.getPreference())
    }

    @Test
    fun resolverCacheIsolatesHighAndLowVariantsInBothDirections() =
        runBlocking {
            val requestedQualities = mutableListOf<AudioQuality>()
            var now = 1_000_000L
            val resolver =
                InnerTubeXStreamResolver(
                    http = BackendHttp(),
                    extractorOverride = { id, q ->
                        requestedQualities += q
                        fakeExtractedStream(id = id, quality = q, expiresAtEpochSec = (now / 1000L) + 3_600L)
                    },
                    nowMs = { now },
                )

            val lowFirst = resolver.resolve("dQw4w9WgXcQ", quality = EffectiveAudioQuality.LOW)
            assertEquals(EffectiveAudioQuality.LOW, lowFirst.requestedQuality)
            assertEquals(listOf(AudioQuality.LOW), requestedQualities)
            assertEquals(1, resolver.cachedStreamCount())

            // HIGH request must never reuse cached LOW entry.
            val highSecond = resolver.resolve("dQw4w9WgXcQ", quality = EffectiveAudioQuality.HIGH)
            assertEquals(EffectiveAudioQuality.HIGH, highSecond.requestedQuality)
            assertNotEquals(lowFirst.url, highSecond.url)
            assertEquals(listOf(AudioQuality.LOW, AudioQuality.HIGH), requestedQualities)
            assertEquals(2, resolver.cachedStreamCount())

            // Repeated HIGH hits cache (0 new extractions).
            val highRepeat = resolver.resolve("dQw4w9WgXcQ", quality = EffectiveAudioQuality.HIGH)
            assertEquals(highSecond.url, highRepeat.url)
            assertEquals(2, requestedQualities.size)
            assertEquals(1L, resolver.streamCacheHits())

            // Reverse order on another video: HIGH then LOW must not reuse HIGH cache entry.
            val highFirstB = resolver.resolve("abc123XYZ00", quality = EffectiveAudioQuality.HIGH)
            val lowSecondB = resolver.resolve("abc123XYZ00", quality = EffectiveAudioQuality.LOW)
            assertEquals(EffectiveAudioQuality.HIGH, highFirstB.requestedQuality)
            assertEquals(EffectiveAudioQuality.LOW, lowSecondB.requestedQuality)
            assertNotEquals(highFirstB.url, lowSecondB.url)
            assertEquals(4, requestedQualities.size)
            assertEquals(4, resolver.cachedStreamCount())

            resolver.close()
        }

    @Test
    fun singleFlightSharesSameQualityAndSeparatesDifferentQualities() =
        runBlocking {
            val highGate = CompletableDeferred<Unit>()
            val lowGate = CompletableDeferred<Unit>()
            val highStarted = CompletableDeferred<Unit>()
            val lowStarted = CompletableDeferred<Unit>()
            val highCalls = AtomicInteger(0)
            val lowCalls = AtomicInteger(0)
            val resolver =
                InnerTubeXStreamResolver(
                    http = BackendHttp(),
                    extractorOverride = { id, q ->
                        if (q == AudioQuality.HIGH) {
                            highCalls.incrementAndGet()
                            highStarted.complete(Unit)
                            highGate.await()
                        } else {
                            lowCalls.incrementAndGet()
                            lowStarted.complete(Unit)
                            lowGate.await()
                        }
                        fakeExtractedStream(id = id, quality = q, expiresAtEpochSec = 99_999_999_999L)
                    },
                    nowMs = { 1_000_000L },
                )

            coroutineScope {
                val high1 = async(Dispatchers.IO) { resolver.resolve("vidSingle01", EffectiveAudioQuality.HIGH) }
                highStarted.await()
                val high2 = async(Dispatchers.IO) { resolver.resolve("vidSingle01", EffectiveAudioQuality.HIGH) }
                val low1 = async(Dispatchers.IO) { resolver.resolve("vidSingle01", EffectiveAudioQuality.LOW) }

                lowStarted.await()
                // Wait for high2 to join the open in-flight HIGH extraction before releasing highGate,
                // preventing Dispatchers.IO from finishing high1 as a cache write first on slower runners.
                withTimeout(5_000L) {
                    while (resolver.streamSingleFlightJoined() < 1L) {
                        delay(5L)
                    }
                }

                highGate.complete(Unit)
                lowGate.complete(Unit)

                val rHigh1 = high1.await()
                val rHigh2 = high2.await()
                val rLow = low1.await()

                assertEquals(1, highCalls.get())
                assertEquals(1, lowCalls.get())
                assertEquals(1L, resolver.streamSingleFlightJoined())
                assertEquals(rHigh1.url, rHigh2.url)
                assertEquals(EffectiveAudioQuality.HIGH, rHigh1.requestedQuality)
                assertEquals(EffectiveAudioQuality.LOW, rLow.requestedQuality)
                assertNotEquals(rHigh1.url, rLow.url)
            }
            resolver.close()
        }

    @Test
    fun forceRefreshBypassesCacheAndStaleInFlightAndEvictClearsAllQualities() =
        runBlocking {
            val counter = AtomicInteger(0)
            val staleGate = CompletableDeferred<Unit>()
            val staleStarted = CompletableDeferred<Unit>()
            val resolver =
                InnerTubeXStreamResolver(
                    http = BackendHttp(),
                    extractorOverride = { id, q ->
                        val n = counter.incrementAndGet()
                        if (n == 1) {
                            staleStarted.complete(Unit)
                            staleGate.await()
                        }
                        fakeExtractedStream(
                            id = id,
                            quality = q,
                            suffix = "gen$n",
                            expiresAtEpochSec = 99_999_999_999L,
                        )
                    },
                    nowMs = { 1_000_000L },
                )

            coroutineScope {
                val staleFlight = async { resolver.resolve("vidRefresh1", EffectiveAudioQuality.HIGH) }
                staleStarted.await()

                // forceRefresh must neither hit cache nor join staleFlight.
                val fresh =
                    resolver.resolve(
                        videoId = "vidRefresh1",
                        quality = EffectiveAudioQuality.HIGH,
                        forceRefresh = true,
                    )
                assertEquals("https://stream.test/vidRefresh1/HIGH/gen2", fresh.url)

                // Letting staleFlight finish after fresh must NOT overwrite the newer forced-refresh entry.
                staleGate.complete(Unit)
                staleFlight.await()

                val cached = resolver.resolve("vidRefresh1", EffectiveAudioQuality.HIGH)
                assertEquals(fresh.url, cached.url)
                assertEquals(2, counter.get())
            }

            // Add LOW variant as well, then verify evict(videoId) removes BOTH HIGH and LOW.
            resolver.resolve("vidRefresh1", EffectiveAudioQuality.LOW)
            resolver.resolve("otherVideo2", EffectiveAudioQuality.HIGH)
            assertEquals(3, resolver.cachedStreamCount())

            resolver.evict("vidRefresh1")
            assertEquals(1, resolver.cachedStreamCount())
            resolver.close()
        }

    @Test
    fun expiredEntriesRefreshAndCompositeCacheRespectsCapacityBound() =
        runBlocking {
            var nowMs = 1_000_000L
            val extractions = AtomicInteger(0)
            val resolver =
                InnerTubeXStreamResolver(
                    http = BackendHttp(),
                    extractorOverride = { id, q ->
                        val n = extractions.incrementAndGet()
                        fakeExtractedStream(
                            id = id,
                            quality = q,
                            suffix = "call$n",
                            expiresAtEpochSec = (nowMs / 1000L) + 120L,
                        )
                    },
                    nowMs = { nowMs },
                )

            val first = resolver.resolve("vidExpire01", EffectiveAudioQuality.HIGH)
            nowMs += 30_000L
            assertEquals(first.url, resolver.resolve("vidExpire01", EffectiveAudioQuality.HIGH).url)
            assertEquals(1, extractions.get())

            // Advance past expiration skew window (120s TTL - 60s skew = 60s).
            nowMs += 60_000L
            val refreshed = resolver.resolve("vidExpire01", EffectiveAudioQuality.HIGH)
            assertNotEquals(first.url, refreshed.url)
            assertEquals(2, extractions.get())

            // Fill beyond MAX_MEMORY_CACHE_ENTRIES with composite (video, quality) entries.
            for (i in 0 until InnerTubeXStreamResolver.MAX_MEMORY_CACHE_ENTRIES) {
                val vid = "capVid_${i.toString().padStart(3, '0')}"
                resolver.resolve(vid, EffectiveAudioQuality.HIGH)
                resolver.resolve(vid, EffectiveAudioQuality.LOW)
            }
            assertTrue(resolver.cachedStreamCount() <= InnerTubeXStreamResolver.MAX_MEMORY_CACHE_ENTRIES)
            resolver.close()
        }

    @Test
    fun isCachedCachedUrlsAndCacheVersionTrackEvictionAndExpiry() =
        runBlocking {
            var nowMs = 2_000_000L
            val extractions = AtomicInteger(0)
            val resolver =
                InnerTubeXStreamResolver(
                    http = BackendHttp(),
                    extractorOverride = { id, q ->
                        val n = extractions.incrementAndGet()
                        fakeExtractedStream(
                            id = id,
                            quality = q,
                            suffix = "gen$n",
                            expiresAtEpochSec = (nowMs / 1000L) + 300L,
                        )
                    },
                    nowMs = { nowMs },
                )

            assertFalse(resolver.isCached("vidTrack1"))
            assertTrue(resolver.cachedUrls("vidTrack1").isEmpty())
            val initialVer = resolver.cacheVersion.value

            resolver.resolve("vidTrack1", EffectiveAudioQuality.HIGH)
            resolver.resolve("vidTrack1", EffectiveAudioQuality.LOW)
            assertTrue(resolver.isCached("vidTrack1"))
            assertEquals(2, resolver.cachedUrls("vidTrack1").size)
            assertTrue(resolver.cacheVersion.value >= initialVer + 2L)

            val versionBeforeEvict = resolver.cacheVersion.value
            resolver.evict("vidTrack1")
            assertFalse(resolver.isCached("vidTrack1"))
            assertTrue(resolver.cachedUrls("vidTrack1").isEmpty())
            assertEquals(versionBeforeEvict + 1L, resolver.cacheVersion.value)

            // Re-resolving populates fresh entry, which becomes uncached once past expiry.
            resolver.resolve("vidTrack1", EffectiveAudioQuality.HIGH)
            assertTrue(resolver.isCached("vidTrack1"))
            nowMs += 300_000L
            assertFalse(resolver.isCached("vidTrack1"))
            resolver.close()
        }

    private fun fakeExtractedStream(
        id: String,
        quality: AudioQuality,
        suffix: String = "v1",
        expiresAtEpochSec: Long,
    ): ExtractedStream =
        ExtractedStream(
            videoId = id,
            audioUrl = "https://stream.test/$id/${quality.name}/$suffix",
            headers = mapOf("User-Agent" to "ANSImuzTest"),
            loudnessDb = null,
            expiresAt = Instant.fromEpochSeconds(expiresAtEpochSec),
            contentLengthBytes = null,
            itag = if (quality == AudioQuality.LOW) 139 else 140,
            mimeType = "audio/mp4",
            codecs = if (quality == AudioQuality.LOW) "mp4a.40.5" else "mp4a.40.2",
            bitrate = if (quality == AudioQuality.LOW) 64_000 else 192_000,
            sampleRate = 44_100,
            clientName = "ANDROID_MUSIC",
            profileId = "default",
            requireBoundedRange = true,
            rangeChunkSizeBytes = 512L * 1024L,
        )

    private class FakeSharedPreferences : SharedPreferences {
        private val data = ConcurrentHashMap<String, Any?>()
        private val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(
            key: String?,
            defValue: String?,
        ): String? = (data[key] as? String) ?: defValue

        override fun getStringSet(
            key: String?,
            defValues: MutableSet<String>?,
        ): MutableSet<String>? = defValues

        override fun getInt(
            key: String?,
            defValue: Int,
        ): Int = (data[key] as? Int) ?: defValue

        override fun getLong(
            key: String?,
            defValue: Long,
        ): Long = (data[key] as? Long) ?: defValue

        override fun getFloat(
            key: String?,
            defValue: Float,
        ): Float = (data[key] as? Float) ?: defValue

        override fun getBoolean(
            key: String?,
            defValue: Boolean,
        ): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = Editor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {
            if (listener != null) listeners += listener
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {
            if (listener != null) listeners -= listener
        }

        private inner class Editor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(
                key: String?,
                value: String?,
            ): SharedPreferences.Editor =
                apply {
                    if (key != null) pending[key] = value
                }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?,
            ): SharedPreferences.Editor = this

            override fun putInt(
                key: String?,
                value: Int,
            ): SharedPreferences.Editor =
                apply {
                    if (key != null) pending[key] = value
                }

            override fun putLong(
                key: String?,
                value: Long,
            ): SharedPreferences.Editor =
                apply {
                    if (key != null) pending[key] = value
                }

            override fun putFloat(
                key: String?,
                value: Float,
            ): SharedPreferences.Editor =
                apply {
                    if (key != null) pending[key] = value
                }

            override fun putBoolean(
                key: String?,
                value: Boolean,
            ): SharedPreferences.Editor =
                apply {
                    if (key != null) pending[key] = value
                }

            override fun remove(key: String?): SharedPreferences.Editor =
                apply {
                    if (key != null) pending[key] = null
                }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                    listeners.forEach { it.onSharedPreferenceChanged(this@FakeSharedPreferences, k) }
                }
            }
        }
    }
}
