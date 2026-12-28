package com.greenbugx.ansimuz.lyrics

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

/**
 * Connectivity check used to short-circuit lyrics lookups cleanly when offline.
 */
internal fun interface LyricsNetworkMonitor {
    fun isOnline(): Boolean
}

internal class AndroidLyricsNetworkMonitor(
    context: Context,
) : LyricsNetworkMonitor {
    private val appContext = context.applicationContext

    override fun isOnline(): Boolean {
        return runCatching {
            val cm =
                appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }
}

/**
 * Clean single entry point for the Android native lyrics backend.
 */
interface LyricsRepository : Closeable {
    val state: StateFlow<LyricsUiState>
    val settings: LyricsSettingsStore

    /**
     * Requests lyrics for the active track and publishes progress/results to [state].
     * Cancels any previously running UI lookup immediately and guards against stale writes.
     */
    fun loadLyrics(
        track: LyricsTrack,
        forceRefresh: Boolean = false,
    )

    /**
     * Resolves lyrics directly for non-UI callers using the same cache, single-flight,
     * circuit-breaker, and provider-race rules without disturbing [state].
     */
    suspend fun getLyrics(
        track: LyricsTrack,
        forceRefresh: Boolean = false,
    ): LyricsResult?

    fun clearState()

    suspend fun clearCache()
}

internal class DefaultLyricsRepository(
    providers: List<LyricsProvider>,
    private val cache: LyricsCache,
    override val settings: LyricsSettingsStore,
    private val healthTracker: ProviderHealthTracker = ProviderHealthTracker(),
    private val networkMonitor: LyricsNetworkMonitor = LyricsNetworkMonitor { true },
    private val totalDeadlineMs: Long = DEFAULT_TOTAL_DEADLINE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val httpClientToClose: Closeable? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : LyricsRepository {
    private val providerById = providers.associateBy { it.id }

    private val scopeExceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher + scopeExceptionHandler)

    private val _state = MutableStateFlow<LyricsUiState>(LyricsUiState.Idle)
    override val state: StateFlow<LyricsUiState> = _state.asStateFlow()

    private val uiStateLock = Any()
    private val inFlightLock = Any()

    @Volatile
    private var activeTrackKey: String? = null
    private var activeUiJob: Job? = null

    private class InFlightEntry(
        val deferred: Deferred<LookupOutcome>,
        var refCount: Int = 0,
    )

    private val inFlight = HashMap<String, InFlightEntry>()

    internal data class LookupOutcome(
        val result: LyricsResult?,
        val isOffline: Boolean = false,
    )

    override fun loadLyrics(
        track: LyricsTrack,
        forceRefresh: Boolean,
    ) {
        if (track.title.isBlank()) {
            synchronized(uiStateLock) {
                activeTrackKey = null
                activeUiJob?.cancel()
                activeUiJob = null
                _state.value = LyricsUiState.Idle
            }
            return
        }

        val trackKey = LyricsTextNormalizer.buildCanonicalTrackKey(track)
        synchronized(uiStateLock) {
            val currentState = _state.value
            if (!forceRefresh && activeTrackKey == trackKey) {
                when (currentState) {
                    is LyricsUiState.Loading,
                    is LyricsUiState.Found,
                    -> return
                    is LyricsUiState.NotFound -> if (!currentState.isOffline) return
                    LyricsUiState.Idle -> Unit
                }
            }

            activeTrackKey = trackKey
            activeUiJob?.cancel()
            _state.value = LyricsUiState.Loading(trackKey)

            activeUiJob =
                scope.launch {
                    val outcome =
                        runCatching {
                            resolveWithSingleFlight(track, trackKey, forceRefresh)
                        }.getOrElse { err ->
                            if (err is CancellationException) throw err
                            LookupOutcome(result = null, isOffline = false)
                        }

                    synchronized(uiStateLock) {
                        if (activeTrackKey == trackKey && isActive) {
                            _state.value =
                                if (outcome.result != null) {
                                    LyricsUiState.Found(trackKey, outcome.result)
                                } else {
                                    LyricsUiState.NotFound(trackKey, isOffline = outcome.isOffline)
                                }
                        }
                    }
                }
        }
    }

    override suspend fun getLyrics(
        track: LyricsTrack,
        forceRefresh: Boolean,
    ): LyricsResult? {
        if (track.title.isBlank()) return null
        val trackKey = LyricsTextNormalizer.buildCanonicalTrackKey(track)
        return runCatching {
            resolveWithSingleFlight(track, trackKey, forceRefresh).result
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            null
        }
    }

    override fun clearState() {
        synchronized(uiStateLock) {
            activeTrackKey = null
            activeUiJob?.cancel()
            activeUiJob = null
            _state.value = LyricsUiState.Idle
        }
    }

    override suspend fun clearCache() {
        cache.clear()
    }

    override fun close() {
        synchronized(uiStateLock) {
            activeTrackKey = null
            activeUiJob?.cancel()
            activeUiJob = null
        }
        scope.cancel()
        try {
            httpClientToClose?.close()
        } catch (_: Throwable) {
            // Ignore shutdown errors.
        }
    }

    private suspend fun resolveWithSingleFlight(
        track: LyricsTrack,
        trackKey: String,
        forceRefresh: Boolean,
    ): LookupOutcome {
        if (!forceRefresh) {
            when (val cached = cache.get(track)) {
                is LyricsCacheLookup.Hit -> return LookupOutcome(cached.lyrics, isOffline = false)
                LyricsCacheLookup.NegativeHit -> return LookupOutcome(null, isOffline = false)
                LyricsCacheLookup.Miss -> Unit
            }
        }

        if (!networkMonitor.isOnline()) {
            return LookupOutcome(result = null, isOffline = true)
        }

        val flightKey = if (forceRefresh) "$trackKey#force" else trackKey
        val holder = acquireInFlightEntry(flightKey, track)

        return try {
            holder.deferred.await()
        } finally {
            releaseInFlightEntry(flightKey, holder)
        }
    }

    private fun acquireInFlightEntry(
        flightKey: String,
        track: LyricsTrack,
    ): InFlightEntry {
        synchronized(inFlightLock) {
            val existing = inFlight[flightKey]
            if (existing != null && !existing.deferred.isCancelled) {
                existing.refCount += 1
                return existing
            }
            lateinit var candidate: InFlightEntry
            val realDeferred =
                scope.async {
                    try {
                        executeLookupAndCache(track)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        LookupOutcome(result = null, isOffline = false)
                    } finally {
                        synchronized(inFlightLock) {
                            if (inFlight[flightKey] === candidate) {
                                inFlight.remove(flightKey)
                            }
                        }
                    }
                }
            candidate = InFlightEntry(deferred = realDeferred, refCount = 1)
            inFlight[flightKey] = candidate
            return candidate
        }
    }

    private fun releaseInFlightEntry(
        flightKey: String,
        entry: InFlightEntry,
    ) {
        synchronized(inFlightLock) {
            entry.refCount -= 1
            if (entry.refCount <= 0 && !entry.deferred.isCompleted) {
                if (inFlight[flightKey] === entry) {
                    inFlight.remove(flightKey)
                }
                entry.deferred.cancel()
            }
        }
    }

    private suspend fun executeLookupAndCache(track: LyricsTrack): LookupOutcome {
        if (!networkMonitor.isOnline()) {
            return LookupOutcome(result = null, isOffline = true)
        }

        val syncPref = settings.getSyncPreference()
        val orderedActive =
            settings
                .getProviderConfigs()
                .filter { !it.hidden && it.enabled }
                .sortedBy { it.position }
                .mapNotNull { cfg -> providerById[cfg.provider] }

        if (orderedActive.isEmpty()) {
            return LookupOutcome(result = null, isOffline = false)
        }

        val primaryProviders = orderedActive.filter { !it.id.isScrapeFallback }
        val scrapeProviders = orderedActive.filter { it.id.isScrapeFallback }

        val startedAt = clockMs()
        val deadlineAt = startedAt + totalDeadlineMs
        var hadInfraFailureOrSkip = false

        val primaryOutcome =
            if (primaryProviders.isNotEmpty()) {
                val remaining = (deadlineAt - clockMs()).coerceAtLeast(1L)
                racePhase(primaryProviders, track, syncPref, remaining)
            } else {
                RacePhaseOutcome(winner = null, hadInfraFailureOrSkip = false)
            }
        hadInfraFailureOrSkip = hadInfraFailureOrSkip || primaryOutcome.hadInfraFailureOrSkip

        if (primaryOutcome.winner != null) {
            val prepared = LyricsBackgroundSplitter.splitResult(primaryOutcome.winner)
            cache.putHit(track, prepared)
            return LookupOutcome(result = prepared, isOffline = false)
        }

        // Phase 2: Scrape fallbacks (Megalobiz / Genius) run ONLY if every non-scrape provider missed.
        val remainingBeforeScrape = deadlineAt - clockMs()
        val scrapeOutcome =
            if (scrapeProviders.isNotEmpty() && remainingBeforeScrape > 0L) {
                racePhase(scrapeProviders, track, syncPref, remainingBeforeScrape)
            } else {
                RacePhaseOutcome(
                    winner = null,
                    hadInfraFailureOrSkip =
                        remainingBeforeScrape <= 0L && scrapeProviders.isNotEmpty(),
                )
            }
        hadInfraFailureOrSkip = hadInfraFailureOrSkip || scrapeOutcome.hadInfraFailureOrSkip

        if (scrapeOutcome.winner != null) {
            val prepared = LyricsBackgroundSplitter.splitResult(scrapeOutcome.winner)
            cache.putHit(track, prepared)
            return LookupOutcome(result = prepared, isOffline = false)
        }

        // Never negatively cache if offline or if any provider was in backoff / failed transiently.
        if (!hadInfraFailureOrSkip && networkMonitor.isOnline()) {
            cache.putNegativeMiss(track)
        }
        return LookupOutcome(result = null, isOffline = false)
    }

    private data class RacePhaseOutcome(
        val winner: LyricsResult?,
        val hadInfraFailureOrSkip: Boolean,
    )

    private data class CandidateHit(
        val index: Int,
        val providerId: LyricsProviderId,
        val result: LyricsResult,
    )

    private suspend fun racePhase(
        providers: List<LyricsProvider>,
        track: LyricsTrack,
        syncPreference: SyncPreference,
        timeoutMs: Long,
    ): RacePhaseOutcome {
        return coroutineScope {
            val resultChannel = Channel<Pair<Int, ProviderAttempt>>(Channel.UNLIMITED)
            val jobs = arrayOfNulls<Job>(providers.size)
            val pendingIndices = HashSet<Int>(providers.size)
            var hadFailureOrSkip = false

            for (idx in providers.indices) {
                val provider = providers[idx]
                val remainingBackoff = healthTracker.remainingBackoffMs(provider.id)
                if (remainingBackoff > 0L) {
                    hadFailureOrSkip = true
                    continue
                }
                pendingIndices += idx
                jobs[idx] =
                    launch {
                        val attempt =
                            try {
                                provider.fetch(track)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                ProviderAttempt.Failure(
                                    provider = provider.id,
                                    kind = ProviderAttempt.FailureKind.UNEXPECTED,
                                )
                            }
                        resultChannel.send(idx to attempt)
                    }
            }

            if (pendingIndices.isEmpty()) {
                resultChannel.close()
                return@coroutineScope RacePhaseOutcome(winner = null, hadInfraFailureOrSkip = hadFailureOrSkip)
            }

            var bestHit: CandidateHit? = null
            try {
                val deadlineResult =
                    withTimeoutOrNull(timeoutMs) {
                        while (pendingIndices.isNotEmpty()) {
                            val (idx, attempt) = resultChannel.receive()
                            pendingIndices.remove(idx)
                            healthTracker.recordAttempt(attempt)

                            when (attempt) {
                                is ProviderAttempt.Hit -> {
                                    val candidate = CandidateHit(idx, attempt.provider, attempt.result)
                                    if (bestHit == null || isBetterHit(candidate, bestHit!!, syncPreference)) {
                                        bestHit = candidate
                                    }
                                }

                                is ProviderAttempt.Miss -> Unit
                                is ProviderAttempt.Failure -> hadFailureOrSkip = true
                                is ProviderAttempt.SkippedBackoff -> hadFailureOrSkip = true
                            }

                            val currentBest = bestHit
                            if (currentBest != null &&
                                canFinishEarly(currentBest, pendingIndices, providers, syncPreference)
                            ) {
                                cancelRemainingJobs(jobs, pendingIndices)
                                return@withTimeoutOrNull currentBest.result
                            }
                        }
                        bestHit?.result
                    }

                if (deadlineResult != null) {
                    cancelRemainingJobs(jobs, pendingIndices)
                    RacePhaseOutcome(winner = deadlineResult, hadInfraFailureOrSkip = hadFailureOrSkip)
                } else {
                    // Either timed out before finishing all pending providers, or finished with no hit.
                    if (pendingIndices.isNotEmpty()) {
                        hadFailureOrSkip = true
                    }
                    cancelRemainingJobs(jobs, pendingIndices)
                    RacePhaseOutcome(winner = bestHit?.result, hadInfraFailureOrSkip = hadFailureOrSkip)
                }
            } finally {
                jobs.forEach { it?.cancel() }
                resultChannel.close()
            }
        }
    }

    private fun cancelRemainingJobs(
        jobs: Array<Job?>,
        pendingIndices: Set<Int>,
    ) {
        for (idx in pendingIndices) {
            jobs[idx]?.cancel()
        }
    }

    private fun canFinishEarly(
        best: CandidateHit,
        pendingIndices: Set<Int>,
        providers: List<LyricsProvider>,
        syncPreference: SyncPreference,
    ): Boolean {
        if (pendingIndices.isEmpty()) return true
        val bestSyncRank = syncRank(best.result.syncType)
        for (pendingIdx in pendingIndices) {
            val pendingProvider = providers[pendingIdx]
            val canBeat =
                when (syncPreference) {
                    SyncPreference.PREFER_PROVIDER_ORDER -> pendingIdx < best.index
                    SyncPreference.PREFER_BEST_SYNC -> {
                        val potentialMaxRank = maxPotentialSyncRank(pendingProvider.id)
                        potentialMaxRank > bestSyncRank ||
                            (potentialMaxRank == bestSyncRank && pendingIdx < best.index)
                    }
                }
            if (canBeat) return false
        }
        return true
    }

    private fun isBetterHit(
        candidate: CandidateHit,
        currentBest: CandidateHit,
        syncPreference: SyncPreference,
    ): Boolean =
        when (syncPreference) {
            SyncPreference.PREFER_PROVIDER_ORDER -> candidate.index < currentBest.index
            SyncPreference.PREFER_BEST_SYNC -> {
                val candRank = syncRank(candidate.result.syncType)
                val bestRank = syncRank(currentBest.result.syncType)
                candRank > bestRank || (candRank == bestRank && candidate.index < currentBest.index)
            }
        }

    private fun maxPotentialSyncRank(id: LyricsProviderId): Int =
        when (id) {
            LyricsProviderId.LRC_RED,
            LyricsProviderId.LYRICS_PLUS,
            LyricsProviderId.BETTER_LYRICS,
            -> 3

            LyricsProviderId.LRCLIB,
            LyricsProviderId.MEGALOBIZ,
            -> 2

            LyricsProviderId.GENIUS -> 1
        }

    private fun syncRank(syncType: SyncType): Int =
        when (syncType) {
            SyncType.WORD -> 3
            SyncType.LINE -> 2
            SyncType.PLAIN -> 1
        }

    companion object {
        const val DEFAULT_TOTAL_DEADLINE_MS = 18_000L

        fun create(context: Context): LyricsRepository {
            val appContext = context.applicationContext
            val httpClient = LyricsHttpClient()
            val providers =
                listOf(
                    LrcRedLyricsProvider(httpClient),
                    LyricsPlusLyricsProvider(httpClient),
                    LrclibLyricsProvider(httpClient),
                    BetterLyricsProvider(httpClient),
                    MegalobizLyricsProvider(httpClient),
                    GeniusLyricsProvider(httpClient),
                )
            return DefaultLyricsRepository(
                providers = providers,
                cache = LyricsCache(appContext.cacheDir),
                settings = SharedPreferencesLyricsSettingsStore(appContext),
                healthTracker = ProviderHealthTracker(),
                networkMonitor = AndroidLyricsNetworkMonitor(appContext),
                httpClientToClose = httpClient,
            )
        }
    }
}
