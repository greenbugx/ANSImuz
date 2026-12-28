package com.greenbugx.ansimuz.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class LyricsRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeProvider(
        override val id: LyricsProviderId,
        private val handler: suspend (LyricsTrack) -> ProviderAttempt,
    ) : LyricsProvider {
        val calls = AtomicInteger(0)
        val cancellations = AtomicInteger(0)

        override suspend fun fetch(track: LyricsTrack): ProviderAttempt {
            calls.incrementAndGet()
            try {
                return handler(track)
            } catch (ce: CancellationException) {
                cancellations.incrementAndGet()
                throw ce
            }
        }
    }

    private fun fakeHit(
        id: LyricsProviderId,
        syncType: SyncType,
        text: String,
    ): ProviderAttempt.Hit =
        ProviderAttempt.Hit(
            provider = id,
            result =
                LyricsResult(
                    source = id.displayName,
                    providerId = id,
                    attribution = id.attribution,
                    syncType = syncType,
                    lines = listOf(LyricLine(text = text, startMs = if (syncType == SyncType.PLAIN) null else 1_000L)),
                    title = "Track",
                    artist = "Artist",
                ),
        )

    @Test
    fun preferProviderOrderNeverLetsFastLowerPriorityBeatSlowerHigherPriorityAndCancelsLosers() =
        runBlocking {
            val settings = InMemoryLyricsSettingsStore(initialSyncPreference = SyncPreference.PREFER_PROVIDER_ORDER)
            val cache = LyricsCache(tempFolder.newFolder("order_race"))

            val p0 =
                FakeProvider(LyricsProviderId.LRC_RED) {
                    delay(80)
                    fakeHit(LyricsProviderId.LRC_RED, SyncType.LINE, "Winner P0")
                }
            val p1Fast =
                FakeProvider(LyricsProviderId.LYRICS_PLUS) {
                    fakeHit(LyricsProviderId.LYRICS_PLUS, SyncType.WORD, "Fast P1")
                }
            val p2Slow =
                FakeProvider(LyricsProviderId.LRCLIB) {
                    delay(5_000)
                    fakeHit(LyricsProviderId.LRCLIB, SyncType.LINE, "Slow P2")
                }
            val scrapeGenius =
                FakeProvider(LyricsProviderId.GENIUS) {
                    fakeHit(LyricsProviderId.GENIUS, SyncType.PLAIN, "Scrape")
                }

            val repo =
                DefaultLyricsRepository(
                    providers = listOf(p0, p1Fast, p2Slow, scrapeGenius),
                    cache = cache,
                    settings = settings,
                    ioDispatcher = Dispatchers.IO,
                )

            try {
                val result = repo.getLyrics(LyricsTrack(title = "Song Order", artist = "Artist"))!!
                assertEquals(LyricsProviderId.LRC_RED, result.providerId)
                assertEquals("Winner P0", result.lines.single().text)
                delay(50)
                assertEquals(1, p2Slow.cancellations.get())
                assertEquals(0, scrapeGenius.calls.get())
            } finally {
                repo.close()
            }
        }

    @Test
    fun preferBestSyncWaitsForWordSyncOverFastLineSyncAndCancelsScrapeWhenPrimaryHits() =
        runBlocking {
            val settings = InMemoryLyricsSettingsStore(initialSyncPreference = SyncPreference.PREFER_BEST_SYNC)
            val cache = LyricsCache(tempFolder.newFolder("best_sync_race"))

            val p0Miss =
                FakeProvider(LyricsProviderId.LRC_RED) {
                    delay(20)
                    ProviderAttempt.Miss(LyricsProviderId.LRC_RED)
                }
            val p1Word =
                FakeProvider(LyricsProviderId.BETTER_LYRICS) {
                    delay(90)
                    fakeHit(LyricsProviderId.BETTER_LYRICS, SyncType.WORD, "Best word sync")
                }
            val p2FastLine =
                FakeProvider(LyricsProviderId.LRCLIB) {
                    fakeHit(LyricsProviderId.LRCLIB, SyncType.LINE, "Fast line sync")
                }
            val p3Megalobiz =
                FakeProvider(LyricsProviderId.MEGALOBIZ) {
                    fakeHit(LyricsProviderId.MEGALOBIZ, SyncType.LINE, "Scrape line")
                }

            val repo =
                DefaultLyricsRepository(
                    providers = listOf(p0Miss, p1Word, p2FastLine, p3Megalobiz),
                    cache = cache,
                    settings = settings,
                )

            try {
                val result = repo.getLyrics(LyricsTrack(title = "Sync Song", artist = "Artist"))!!
                assertEquals(LyricsProviderId.BETTER_LYRICS, result.providerId)
                assertEquals(SyncType.WORD, result.syncType)
                assertEquals(0, p3Megalobiz.calls.get())
            } finally {
                repo.close()
            }
        }

    @Test
    fun scrapeProvidersOnlyFireAfterAllNonScrapeProvidersMiss() =
        runBlocking {
            val settings = InMemoryLyricsSettingsStore()
            val cache = LyricsCache(tempFolder.newFolder("scrape_fallback"))

            val p0 = FakeProvider(LyricsProviderId.LRC_RED) { ProviderAttempt.Miss(LyricsProviderId.LRC_RED) }
            val p1 = FakeProvider(LyricsProviderId.LRCLIB) { ProviderAttempt.Miss(LyricsProviderId.LRCLIB) }
            val genius =
                FakeProvider(LyricsProviderId.GENIUS) {
                    fakeHit(LyricsProviderId.GENIUS, SyncType.PLAIN, "Genius fallback")
                }

            val repo =
                DefaultLyricsRepository(
                    providers = listOf(p0, p1, genius),
                    cache = cache,
                    settings = settings,
                )

            try {
                val result = repo.getLyrics(LyricsTrack(title = "Rare Track", artist = "Indie"))!!
                assertEquals(LyricsProviderId.GENIUS, result.providerId)
                assertEquals(1, genius.calls.get())
            } finally {
                repo.close()
            }
        }

    @Test
    fun singleFlightGuardRunsOnlyOneNetworkLookupForFiveConcurrentCallers() =
        runBlocking {
            val settings = InMemoryLyricsSettingsStore()
            val cache = LyricsCache(tempFolder.newFolder("single_flight"))
            val gate = CompletableDeferred<Unit>()
            val started = AtomicInteger(0)

            val p0 =
                FakeProvider(LyricsProviderId.LRCLIB) {
                    started.incrementAndGet()
                    gate.await()
                    fakeHit(LyricsProviderId.LRCLIB, SyncType.LINE, "Shared result")
                }

            val repo =
                DefaultLyricsRepository(
                    providers = listOf(p0),
                    cache = cache,
                    settings = settings,
                )

            try {
                val track = LyricsTrack(title = "Concurrent Song", artist = "Same", durationMs = 200_000L)
                val jobs =
                    (1..5).map {
                        async { repo.getLyrics(track) }
                    }
                // Wait until the single flight reaches the provider before releasing the gate
                withTimeout(2_000L) {
                    while (started.get() == 0) delay(5)
                }
                delay(30)
                assertEquals(1, started.get())
                gate.complete(Unit)

                val results = jobs.awaitAll()
                assertEquals(5, results.size)
                assertTrue(results.all { it?.lines?.singleOrNull()?.text == "Shared result" })
                assertEquals(1, p0.calls.get())
            } finally {
                repo.close()
            }
        }

    @Test
    fun trackChangeCancelsOldJobImmediatelyAndPreventsStaleStateOverwrite() =
        runBlocking {
            val settings = InMemoryLyricsSettingsStore()
            val cache = LyricsCache(tempFolder.newFolder("track_switch"))

            val trackA = LyricsTrack(title = "Track A", artist = "Artist A", durationMs = 180_000L)
            val trackB = LyricsTrack(title = "Track B", artist = "Artist B", durationMs = 190_000L)
            val trackBKey = LyricsTextNormalizer.buildCanonicalTrackKey(trackB)

            val trackAStarted = CompletableDeferred<Unit>()
            val p0 =
                FakeProvider(LyricsProviderId.LRCLIB) { t ->
                    if (t.title == "Track A") {
                        trackAStarted.complete(Unit)
                        delay(5_000)
                        fakeHit(LyricsProviderId.LRCLIB, SyncType.LINE, "Late Track A")
                    } else {
                        delay(20)
                        fakeHit(LyricsProviderId.LRCLIB, SyncType.LINE, "Fresh Track B")
                    }
                }

            val repo =
                DefaultLyricsRepository(
                    providers = listOf(p0),
                    cache = cache,
                    settings = settings,
                )

            try {
                repo.loadLyrics(trackA)
                withTimeout(2_000L) { trackAStarted.await() }

                // Switch immediately to Track B
                repo.loadLyrics(trackB)
                val state =
                    withTimeout(2_000L) {
                        repo.state.first { it is LyricsUiState.Found && it.trackKey == trackBKey }
                    } as LyricsUiState.Found

                assertEquals(
                    "Fresh Track B",
                    state.lyrics.lines
                        .single()
                        .text,
                )
                delay(50)
                assertEquals(1, p0.cancellations.get())
            } finally {
                repo.close()
            }
        }

    @Test
    fun offlineSkipsAllNetworkAndDoesNotNegativeCacheWhileCleanMissDoes() =
        runBlocking {
            var isOnline = false
            val settings = InMemoryLyricsSettingsStore()
            val cache = LyricsCache(tempFolder.newFolder("offline_and_neg_cache"))

            val p0 = FakeProvider(LyricsProviderId.LRCLIB) { ProviderAttempt.Miss(LyricsProviderId.LRCLIB) }

            val repo =
                DefaultLyricsRepository(
                    providers = listOf(p0),
                    cache = cache,
                    settings = settings,
                    networkMonitor = { isOnline },
                )

            try {
                val offlineTrack = LyricsTrack(title = "Offline Track", artist = "A", durationMs = 120_000L)
                val key = LyricsTextNormalizer.buildCanonicalTrackKey(offlineTrack)

                repo.loadLyrics(offlineTrack)
                val offlineState =
                    withTimeout(2_000L) {
                        repo.state.first { it is LyricsUiState.NotFound }
                    } as LyricsUiState.NotFound
                assertEquals(key, offlineState.trackKey)
                assertTrue(offlineState.isOffline)
                assertEquals(0, p0.calls.get())

                // Back online -> offline miss wasn't cached so providers run once, then clean miss gets cached.
                isOnline = true
                assertNull(repo.getLyrics(offlineTrack))
                assertEquals(1, p0.calls.get())

                // Subsequent lookup hits negative cache -> 0 provider calls!
                assertNull(repo.getLyrics(offlineTrack))
                assertEquals(1, p0.calls.get())
            } finally {
                repo.close()
            }
        }

    @Test
    fun infraFailureNeverWritesNegativeCacheAnd429SkipsProviderOnNextSong() =
        runBlocking {
            var failWith429 = true
            val now = 1_000_000L
            val settings = InMemoryLyricsSettingsStore()
            val cache = LyricsCache(tempFolder.newFolder("error_no_neg_cache"), clockMs = { now })
            val health = ProviderHealthTracker(clockMs = { now })

            val rateLimited =
                FakeProvider(LyricsProviderId.LRC_RED) {
                    if (failWith429) {
                        ProviderAttempt.Failure(
                            provider = LyricsProviderId.LRC_RED,
                            kind = ProviderAttempt.FailureKind.RATE_LIMITED,
                            statusCode = 429,
                        )
                    } else {
                        fakeHit(LyricsProviderId.LRC_RED, SyncType.WORD, "Recovered after fix")
                    }
                }
            val cleanMissOther =
                FakeProvider(LyricsProviderId.LRCLIB) {
                    ProviderAttempt.Miss(LyricsProviderId.LRCLIB)
                }

            val repo =
                DefaultLyricsRepository(
                    providers = listOf(rateLimited, cleanMissOther),
                    cache = cache,
                    settings = settings,
                    healthTracker = health,
                    clockMs = { now },
                )

            try {
                val track1 = LyricsTrack(title = "Song One", artist = "Band", durationMs = 150_000L)
                assertNull(repo.getLyrics(track1))
                assertEquals(1, rateLimited.calls.get())
                assertTrue(health.isInBackoff(LyricsProviderId.LRC_RED))

                // Second song skips rate-limited provider completely (0 extra calls)
                val track2 = LyricsTrack(title = "Song Two", artist = "Band", durationMs = 160_000L)
                assertNull(repo.getLyrics(track2))
                assertEquals(1, rateLimited.calls.get())
                assertEquals(2, cleanMissOther.calls.get())

                // After backoff clears and 429 resolves, Song One wasn't negatively cached so it fetches!
                failWith429 = false
                health.recordSuccess(LyricsProviderId.LRC_RED)
                val recovered = repo.getLyrics(track1)!!
                assertEquals("Recovered after fix", recovered.lines.single().text)
            } finally {
                repo.close()
            }
        }

    @Test
    fun providerCrashAndHiddenSettingAreContainedSafely() =
        runBlocking {
            val settings = InMemoryLyricsSettingsStore()
            settings.setProviderHidden(LyricsProviderId.LRC_RED, hidden = true)
            val cache = LyricsCache(tempFolder.newFolder("safety"))

            val hiddenP0 =
                FakeProvider(LyricsProviderId.LRC_RED) {
                    fakeHit(LyricsProviderId.LRC_RED, SyncType.WORD, "Hidden")
                }
            val crashingP1 =
                FakeProvider(LyricsProviderId.LYRICS_PLUS) {
                    throw IllegalStateException("Boom inside provider")
                }
            val workingP2 =
                FakeProvider(LyricsProviderId.LRCLIB) {
                    fakeHit(LyricsProviderId.LRCLIB, SyncType.LINE, "Safe fallback")
                }

            val repo =
                DefaultLyricsRepository(
                    providers = listOf(hiddenP0, crashingP1, workingP2),
                    cache = cache,
                    settings = settings,
                )

            try {
                val res = repo.getLyrics(LyricsTrack(title = "Crash Proof", artist = "Artist"))!!
                assertEquals(0, hiddenP0.calls.get())
                assertEquals("Safe fallback", res.lines.single().text)
            } finally {
                repo.close()
            }
        }

    @Test
    fun repositorySplitsTrailingBackgroundOnceBeforeCaching() =
        runBlocking {
            val root = tempFolder.newFolder("split_before_cache")
            val cache = LyricsCache(root)
            val settings = InMemoryLyricsSettingsStore()

            val p0 =
                FakeProvider(LyricsProviderId.LRCLIB) {
                    ProviderAttempt.Hit(
                        provider = LyricsProviderId.LRCLIB,
                        result =
                            LyricsResult(
                                source = "LRCLIB",
                                providerId = LyricsProviderId.LRCLIB,
                                attribution = LyricsProviderId.LRCLIB.attribution,
                                syncType = SyncType.LINE,
                                lines =
                                    listOf(
                                        LyricLine(
                                            text = "Lead line (ooh yeah)",
                                            startMs = 2_000L,
                                            endMs = 5_000L,
                                        ),
                                    ),
                                title = "Split Track",
                                artist = "Artist",
                            ),
                    )
                }

            val repo =
                DefaultLyricsRepository(
                    providers = listOf(p0),
                    cache = cache,
                    settings = settings,
                )

            try {
                val track = LyricsTrack(title = "Split Track", artist = "Artist", durationMs = 180_000L)
                val result = repo.getLyrics(track)!!
                val line = result.lines.single()
                assertEquals("Lead line", line.text)
                assertEquals("(ooh yeah)", line.background?.text)
                assertEquals(2_000L, line.background?.startMs)
                assertEquals(5_000L, line.background?.endMs)

                // Verify disk cache already stores the split form.
                val diskOnlyCache = LyricsCache(root)
                val cached = (diskOnlyCache.get(track) as LyricsCacheLookup.Hit).lyrics
                assertEquals("Lead line", cached.lines.single().text)
                assertEquals(
                    "(ooh yeah)",
                    cached.lines
                        .single()
                        .background
                        ?.text,
                )
            } finally {
                repo.close()
            }
        }
}
