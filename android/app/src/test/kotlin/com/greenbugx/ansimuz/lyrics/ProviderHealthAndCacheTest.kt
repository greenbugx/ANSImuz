package com.greenbugx.ansimuz.lyrics

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProviderHealthAndCacheTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rateLimit429TriggersExponentialBackoffFrom60sTo180sAndRespectsRetryAfter() {
        var now = 1_000_000L
        val tracker = ProviderHealthTracker(clockMs = { now })
        val p = LyricsProviderId.LRCLIB

        // 1st 429 without Retry-After -> 60s
        tracker.recordFailure(p, ProviderAttempt.FailureKind.RATE_LIMITED, retryAfterMs = null)
        assertTrue(tracker.isInBackoff(p))
        assertEquals(60_000L, tracker.remainingBackoffMs(p))

        // 2nd 429 -> 120s
        now += 61_000L
        assertFalse(tracker.isInBackoff(p))
        tracker.recordFailure(p, ProviderAttempt.FailureKind.RATE_LIMITED, retryAfterMs = null)
        assertEquals(120_000L, tracker.remainingBackoffMs(p))

        // 3rd 429 -> capped at 180s
        now += 121_000L
        tracker.recordFailure(p, ProviderAttempt.FailureKind.RATE_LIMITED, retryAfterMs = null)
        assertEquals(180_000L, tracker.remainingBackoffMs(p))

        // Fresh provider with Retry-After > base (95s > 60s)
        val p2 = LyricsProviderId.GENIUS
        tracker.recordFailure(p2, ProviderAttempt.FailureKind.RATE_LIMITED, retryAfterMs = 95_000L)
        assertEquals(95_000L, tracker.remainingBackoffMs(p2))

        // HTTP-date Retry-After header parsing
        val parsedSeconds = LyricsHttpClient.parseRetryAfterMs("45", nowMs = 10_000L)
        assertEquals(45_000L, parsedSeconds)
        val parsedHttpDate =
            LyricsHttpClient.parseRetryAfterMs(
                "Thu, 01 Jan 1970 00:01:30 GMT",
                nowMs = 10_000L,
            )
        assertEquals(80_000L, parsedHttpDate)
    }

    @Test
    fun transientFailuresRequireTwoConsecutiveErrorsAndDouble30sTo180sWhileMissResetsStreak() {
        var now = 500_000L
        val tracker = ProviderHealthTracker(clockMs = { now })
        val p = LyricsProviderId.LYRICS_PLUS

        // Single failure -> no backoff yet
        tracker.recordFailure(p, ProviderAttempt.FailureKind.TIMEOUT)
        assertFalse(tracker.isInBackoff(p))
        assertEquals(1, tracker.consecutiveFailures(p))

        // Clean 404 miss resets failure streak -> next single failure still doesn't trip backoff!
        tracker.recordNotFound(p)
        assertEquals(0, tracker.consecutiveFailures(p))
        tracker.recordFailure(p, ProviderAttempt.FailureKind.CONNECTION)
        assertFalse(tracker.isInBackoff(p))

        // Second consecutive failure -> 30s backoff
        tracker.recordFailure(p, ProviderAttempt.FailureKind.SERVER_ERROR)
        assertEquals(30_000L, tracker.remainingBackoffMs(p))

        // Third consecutive -> 60s
        now += 31_000L
        tracker.recordFailure(p, ProviderAttempt.FailureKind.TIMEOUT)
        assertEquals(60_000L, tracker.remainingBackoffMs(p))

        // Fourth -> 120s
        now += 61_000L
        tracker.recordFailure(p, ProviderAttempt.FailureKind.SERVER_ERROR)
        assertEquals(120_000L, tracker.remainingBackoffMs(p))

        // Fifth -> 180s cap
        now += 121_000L
        tracker.recordFailure(p, ProviderAttempt.FailureKind.TIMEOUT)
        assertEquals(180_000L, tracker.remainingBackoffMs(p))

        // Success clears backoff and streak
        tracker.recordSuccess(p)
        assertFalse(tracker.isInBackoff(p))
        assertEquals(0, tracker.consecutiveFailures(p))
    }

    @Test
    fun layeredCacheRespectsTtlsAliasesMemoryLruAndCorruptFileCleanup() =
        runBlocking {
            var now = 1_000_000L
            val root = tempFolder.newFolder("cache_ttl")
            val cache = LyricsCache(cacheRootDir = root, maxMemoryEntries = 2, clockMs = { now })

            val syncedTrack =
                LyricsTrack(title = "Word Song", artist = "Alpha", durationMs = 200_000L, videoId = "vid-1")
            val syncedResult =
                LyricsResult(
                    source = "lrc.red",
                    providerId = LyricsProviderId.LRC_RED,
                    attribution = LyricsProviderId.LRC_RED.attribution,
                    syncType = SyncType.WORD,
                    lines = listOf(LyricLine(text = "Hello", startMs = 1000L, endMs = 2000L)),
                    title = "Word Song",
                    artist = "Alpha",
                )

            cache.putHit(syncedTrack, syncedResult)

            // L1 hit works even when backing disk file is temporarily deleted.
            val key = LyricsTextNormalizer.buildCanonicalTrackKey(syncedTrack)
            val diskFile = File(root, "ansimuz/lyrics/$key.json")
            assertTrue(diskFile.exists())
            assertTrue(diskFile.delete())
            val memHit = cache.get(syncedTrack)
            assertTrue(memHit is LyricsCacheLookup.Hit)

            // Re-write synced entry and test 30d TTL
            cache.putHit(syncedTrack, syncedResult)
            now += LyricsCache.SYNCED_TTL_MS - 1_000L
            assertTrue(cache.get(syncedTrack) is LyricsCacheLookup.Hit)
            now += 2_000L
            assertTrue(cache.get(syncedTrack) is LyricsCacheLookup.Miss)

            // Plain lyrics expire after 3 days
            val plainTrack = LyricsTrack(title = "Plain Song", artist = "Beta", durationMs = 150_000L)
            val plainResult =
                syncedResult.copy(
                    source = "Genius",
                    providerId = LyricsProviderId.GENIUS,
                    attribution = LyricsProviderId.GENIUS.attribution,
                    syncType = SyncType.PLAIN,
                    title = "Plain Song",
                    artist = "Beta",
                )
            cache.putHit(plainTrack, plainResult)
            now += LyricsCache.PLAIN_TTL_MS - 1_000L
            assertTrue(cache.get(plainTrack) is LyricsCacheLookup.Hit)
            now += 2_000L
            assertTrue(cache.get(plainTrack) is LyricsCacheLookup.Miss)

            // Negative miss expires after 12 hours
            val missTrack = LyricsTrack(title = "No Lyrics", artist = "Gamma", durationMs = 100_000L)
            cache.putNegativeMiss(missTrack)
            now += LyricsCache.NEGATIVE_MISS_TTL_MS - 1_000L
            assertEquals(LyricsCacheLookup.NegativeHit, cache.get(missTrack))
            now += 2_000L
            assertEquals(LyricsCacheLookup.Miss, cache.get(missTrack))

            // Video ID alias hit across slightly different metadata after memory LRU eviction
            cache.putHit(syncedTrack, syncedResult)
            // Evict syncedTrack from 2-slot L1 LRU using 2 other tracks
            cache.putHit(plainTrack, plainResult)
            cache.putNegativeMiss(missTrack)
            val aliasLookupTrack =
                LyricsTrack(
                    title = "Word Song (Live Edit)",
                    artist = "Alpha Feat. X",
                    durationMs = 205_000L,
                    videoId = "vid-1",
                )
            val aliasHit = cache.get(aliasLookupTrack)
            assertTrue(aliasHit is LyricsCacheLookup.Hit)
            assertEquals("Word Song", (aliasHit as LyricsCacheLookup.Hit).lyrics.title)

            // Corrupt disk file is treated as Miss and automatically deleted
            val corruptTrack = LyricsTrack(title = "Corrupt", artist = "Delta", durationMs = 90_000L)
            val corruptKey = LyricsTextNormalizer.buildCanonicalTrackKey(corruptTrack)
            val corruptFile = File(root, "ansimuz/lyrics/$corruptKey.json")
            corruptFile.writeText("{invalid-json!!!")
            assertEquals(LyricsCacheLookup.Miss, cache.get(corruptTrack))
            assertFalse(corruptFile.exists())
        }

    @Test
    fun diskCacheEvictsOldestEntriesWhenFileCapExceeded() =
        runBlocking {
            var now = 10_000L
            val root = tempFolder.newFolder("cache_evict")
            val cache =
                LyricsCache(
                    cacheRootDir = root,
                    maxMemoryEntries = 10,
                    maxDiskBytes = 1024L * 1024L,
                    maxDiskFiles = 3,
                    clockMs = { now },
                )

            val baseResult =
                LyricsResult(
                    source = "LRCLIB",
                    providerId = LyricsProviderId.LRCLIB,
                    attribution = LyricsProviderId.LRCLIB.attribution,
                    syncType = SyncType.LINE,
                    lines = listOf(LyricLine(text = "Line", startMs = 500L)),
                    title = "T",
                    artist = "A",
                )

            for (i in 1..5) {
                val t = LyricsTrack(title = "Song $i", artist = "Artist", durationMs = 100_000L)
                cache.putHit(t, baseResult.copy(title = "Song $i"))
                val f = File(root, "ansimuz/lyrics/${LyricsTextNormalizer.buildCanonicalTrackKey(t)}.json")
                f.setLastModified(now)
                now += 1_000L
            }

            val remainingJson =
                File(root, "ansimuz/lyrics")
                    .listFiles()
                    ?.count { it.isFile && it.name.endsWith(".json") }
                    ?: 0
            assertTrue("Expected <= 3 cache files after eviction, found $remainingJson", remainingJson <= 3)
        }

    @Test
    fun cacheRoundTripsBackgroundVocalsRejectsOldSchemaAndLoadsLinesWithoutBackgroundField() =
        runBlocking {
            var now = 50_000L
            val root = tempFolder.newFolder("cache_bg_schema")
            val cache = LyricsCache(cacheRootDir = root, maxMemoryEntries = 4, clockMs = { now })

            val track = LyricsTrack(title = "Bg Song", artist = "Duo", durationMs = 200_000L, videoId = "vid-bg")
            val bgChild =
                LyricLine(
                    text = "(ooh yeah)",
                    startMs = 2_200L,
                    endMs = 3_800L,
                    words =
                        listOf(
                            LyricWord("(ooh", 2_200L, 2_900L),
                            LyricWord("yeah)", 2_900L, 3_800L),
                        ),
                    isBackground = true,
                    singer = 0,
                    background = null,
                )
            val result =
                LyricsResult(
                    source = "BetterLyrics",
                    providerId = LyricsProviderId.BETTER_LYRICS,
                    attribution = LyricsProviderId.BETTER_LYRICS.attribution,
                    syncType = SyncType.WORD,
                    lines =
                        listOf(
                            LyricLine(
                                text = "Main line",
                                startMs = 1_000L,
                                endMs = 3_800L,
                                words =
                                    listOf(
                                        LyricWord("Main", 1_000L, 1_500L),
                                        LyricWord("line", 1_500L, 2_100L),
                                    ),
                                background = bgChild,
                            ),
                        ),
                    title = "Bg Song",
                    artist = "Duo",
                )

            cache.putHit(track, result)

            // Fresh cache instance guarantees read from disk JSON rather than L1 memory.
            val diskReader = LyricsCache(cacheRootDir = root, maxMemoryEntries = 4, clockMs = { now })
            val hit = diskReader.get(track) as LyricsCacheLookup.Hit
            val loadedLine = hit.lyrics.lines.single()
            assertEquals("Main line", loadedLine.text)
            assertEquals(bgChild, loadedLine.background)

            // Old schemaVersion = 1 file on disk is rejected and deleted automatically.
            val legacyTrack = LyricsTrack(title = "Legacy Schema", artist = "Old", durationMs = 120_000L)
            val legacyKey = LyricsTextNormalizer.buildCanonicalTrackKey(legacyTrack)
            val legacyFile = File(root, "ansimuz/lyrics/$legacyKey.json")
            legacyFile.parentFile?.mkdirs()
            legacyFile.writeText(
                """
                {
                  "schemaVersion": 1,
                  "type": "positive",
                  "canonicalKey": "$legacyKey",
                  "createdAtMs": $now,
                  "expiresAtMs": ${now + 100_000L},
                  "lyrics": {
                    "source": "LRCLIB",
                    "providerId": "lrclib",
                    "attribution": "Lyrics provided by LRCLIB",
                    "syncType": "LINE",
                    "title": "Legacy Schema",
                    "artist": "Old",
                    "lines": [{"text": "Old line", "startMs": 1000, "endMs": 2000}]
                  }
                }
                """.trimIndent(),
            )
            assertEquals(LyricsCacheLookup.Miss, diskReader.get(legacyTrack))
            assertFalse("Expected old-schema file to be deleted", legacyFile.exists())

            // Serialized line JSON lacking any `"background"` key still loads cleanly with background == null.
            val noBgFieldTrack = LyricsTrack(title = "No Bg Field", artist = "Compat", durationMs = 140_000L)
            val noBgKey = LyricsTextNormalizer.buildCanonicalTrackKey(noBgFieldTrack)
            val noBgFile = File(root, "ansimuz/lyrics/$noBgKey.json")
            noBgFile.writeText(
                """
                {
                  "schemaVersion": ${LyricsCache.SCHEMA_VERSION},
                  "type": "positive",
                  "canonicalKey": "$noBgKey",
                  "createdAtMs": $now,
                  "expiresAtMs": ${now + 100_000L},
                  "lyrics": {
                    "source": "LRCLIB",
                    "providerId": "lrclib",
                    "attribution": "Lyrics provided by LRCLIB",
                    "syncType": "LINE",
                    "title": "No Bg Field",
                    "artist": "Compat",
                    "lines": [{"text": "Plain line", "startMs": 1000, "endMs": 2000}]
                  }
                }
                """.trimIndent(),
            )
            val compatHit = diskReader.get(noBgFieldTrack) as LyricsCacheLookup.Hit
            assertEquals(
                null,
                compatHit.lyrics.lines
                    .single()
                    .background,
            )
        }
}
