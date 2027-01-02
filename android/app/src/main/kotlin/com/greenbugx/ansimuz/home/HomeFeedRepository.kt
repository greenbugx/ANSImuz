package com.greenbugx.ansimuz.home

import android.content.Context
import com.greenbugx.ansimuz.core.network.BackendHttp
import com.greenbugx.ansimuz.core.network.BackendHttpMetrics
import com.greenbugx.ansimuz.history.AlbumCacheEntity
import com.greenbugx.ansimuz.history.AlbumMappingEntity
import com.greenbugx.ansimuz.history.FeedSnapshotEntity
import com.greenbugx.ansimuz.history.HomeFeedStore
import com.greenbugx.ansimuz.history.ListeningHistoryDatabase
import com.greenbugx.ansimuz.history.MonochromeAlbumEntity
import com.greenbugx.ansimuz.history.RoomHomeFeedStore
import com.greenbugx.ansimuz.history.SeedRow
import com.greenbugx.ansimuz.history.TasteArtistEntity
import com.greenbugx.ansimuz.history.TasteGenreEntity
import com.greenbugx.ansimuz.history.TasteMoodEntity
import com.greenbugx.ansimuz.history.TrackMappingEntity
import com.greenbugx.ansimuz.history.TrackPlayRow
import com.greenbugx.ansimuz.music.catalog.CatalogUnavailableException
import com.greenbugx.ansimuz.music.catalog.InnerTubeCatalog
import com.greenbugx.ansimuz.music.catalog.MatchedAlbum
import com.greenbugx.ansimuz.music.catalog.YouTubeMusicCatalogDataSource
import com.greenbugx.ansimuz.music.identity.CatalogCandidate
import com.greenbugx.ansimuz.music.identity.TrackMatcher
import com.greenbugx.ansimuz.music.monochrome.MonochromeAlbum
import com.greenbugx.ansimuz.music.monochrome.MonochromeDiscovery
import com.greenbugx.ansimuz.music.monochrome.MonochromeDiscoveryDataSource
import com.greenbugx.ansimuz.music.monochrome.MonochromeRelease
import com.greenbugx.ansimuz.music.monochrome.MonochromeTrack
import com.greenbugx.ansimuz.music.recommendation.InMemoryNegativeSignalStore
import com.greenbugx.ansimuz.music.recommendation.NegativeRecommendationSignalStore
import com.greenbugx.ansimuz.music.recommendation.QueueRecommendationRequest
import com.greenbugx.ansimuz.music.recommendation.QueueRecommendationUserSignals
import com.greenbugx.ansimuz.music.recommendation.RecommendationRanker
import com.greenbugx.ansimuz.music.recommendation.RecommendedTrackCandidate
import com.greenbugx.ansimuz.playback.PlaybackContextType
import com.greenbugx.ansimuz.taste.TasteArtist
import com.greenbugx.ansimuz.taste.TasteArtistSeed
import com.greenbugx.ansimuz.taste.TasteCategorySeed
import com.greenbugx.ansimuz.taste.TasteGenre
import com.greenbugx.ansimuz.taste.TasteMood
import com.greenbugx.ansimuz.taste.TasteProfile
import com.greenbugx.ansimuz.taste.TasteProfileBuilder
import com.greenbugx.ansimuz.taste.TasteSongSeed
import com.greenbugx.ansimuz.taste.TasteSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * One Home feed generation. The payload strings use the exact JSON envelopes the
 * existing Home screen already parses, so no layout or card changes are needed.
 *
 * [personalSectionsJson] carries the play-history sections (radio, artist and
 * album rows) in the same `{"ok":true,"sections":[...]}` shape as [homeJson].
 */
data class HomeOnlineFeed(
    val homeJson: String?,
    val exploreJson: String?,
    val personalSectionsJson: String?,
    val fromCache: Boolean,
)

/**
 * Room-backed Home feed coordinator.
 *
 * Cache rules:
 * - A non-expired persisted snapshot is returned immediately, regardless of
 *   later plays, with zero network requests.
 * - Expiry is persisted (`expiresAtEpochMs`); concurrent loads for the same
 *   seed fingerprint share one in-flight generation.
 * - Failed generations apply a per-fingerprint exponential cooldown and keep
 *   returning the previous snapshot as stale data instead of blanking Home.
 *
 * Discovery rules:
 * - Monochrome radio is requested once and albums once per generation for the
 *   single most recent verified Monochrome seed (the multi-id delimiter is not
 *   verified, so no request fans out per seed).
 * - Radio tracks are matched to YouTube Music using existing Room mappings
 *   first, with a small fixed per-generation catalog search budget for new
 *   tracks. Albums are stored as Monochrome metadata only; their catalog album
 *   page is resolved lazily when the listener opens one.
 * - With no mapped seed, at most one watch-queue request uses the newest real
 *   play. With no history at all the feed is empty and no request is made.
 */
class HomeFeedRepository internal constructor(
    private val store: HomeFeedStore,
    private val monochrome: MonochromeDiscoveryDataSource,
    private val catalog: YouTubeMusicCatalogDataSource,
    private val metrics: BackendHttpMetrics = BackendHttpMetrics(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: Random = Random.Default,
    private val useMonochromeDiscovery: Boolean = false,
    private val negativeSignalStore: NegativeRecommendationSignalStore = InMemoryNegativeSignalStore(),
) {
    private data class Dependencies(
        val store: HomeFeedStore,
        val monochrome: MonochromeDiscoveryDataSource,
        val catalog: YouTubeMusicCatalogDataSource,
        val metrics: BackendHttpMetrics,
    )

    private constructor(deps: Dependencies) : this(
        store = deps.store,
        monochrome = deps.monochrome,
        catalog = deps.catalog,
        metrics = deps.metrics,
    )

    constructor(context: Context) : this(defaultDependencies(context))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobLock = Mutex()
    private val jobs = HashMap<String, Deferred<Any?>>()

    private val artistSupport =
        ArtistFeedSupport(
            store = store,
            catalog = catalog,
            metrics = metrics,
            clock = clock,
            isValidCatalogId = ::isCatalogId,
            loadCachedAlbum = ::loadCachedAlbum,
            coalesce = { key, block -> coalesce(key, block) },
        )

    private val searchSupport =
        SearchFeedSupport(
            store = store,
            catalog = catalog,
            metrics = metrics,
            clock = clock,
            coalesce = { key, block -> coalesce(key, block) },
        )

    private val failureLock = Any()
    private val failures = HashMap<String, FailureState>()

    @Volatile
    private var current: HomeOnlineFeed? = null

    /** Metrics for the debug panel; never contains URLs or secrets. */
    fun metrics(): BackendHttpMetrics = metrics

    /**
     * Loads the Home feed. Fresh snapshots complete without network calls
     * expired or forced loads coalesce by seed fingerprint.
     */
    fun load(forceRefresh: Boolean = false): CompletableFuture<HomeOnlineFeed> {
        val future = CompletableFuture<HomeOnlineFeed>()
        val job =
            scope.launch {
                try {
                    val feed = loadInternal(forceRefresh)
                    current = feed
                    if (!future.isCancelled) future.complete(feed)
                } catch (cancelled: CancellationException) {
                    future.cancel(true)
                    throw cancelled
                } catch (error: Throwable) {
                    if (!future.isCancelled) future.completeExceptionally(error)
                }
            }
        future.whenComplete { _, _ ->
            if (future.isCancelled) job.cancel()
        }
        return future
    }

    /** The last rendered generation, if any. Used for instant re-renders. */
    fun lastFeed(): HomeOnlineFeed? = current

    /**
     * Clears the persisted feed snapshot and last generation so the next load
     * rebuilds from updated taste preferences. Listening history is untouched.
     */
    suspend fun invalidateSnapshot(): Boolean =
        withContext(Dispatchers.IO) {
            current = null
            attempt { store.clearSnapshot() }.getOrDefault(false)
        }

    private suspend fun loadInternal(forceRefresh: Boolean): HomeOnlineFeed =
        if (useMonochromeDiscovery) {
            loadMonochromeFeed(forceRefresh)
        } else {
            loadTasteFeed(forceRefresh)
        }

    private suspend fun loadMonochromeFeed(forceRefresh: Boolean): HomeOnlineFeed =
        withContext(Dispatchers.IO) {
            val now = clock()
            val snapshot = attempt { store.snapshot() }.getOrNull()

            val seeds =
                attempt { store.seedCandidates(MAX_SEEDS) }
                    .getOrDefault(emptyList())
                    .filter { MonochromeDiscovery.isValidSeed(it.monochromeId) }
                    .distinctBy { it.monochromeId }
                    .take(MAX_SEEDS)
            val recentRows =
                attempt { store.recentlyPlayed(HISTORY_LIMIT) }
                    .getOrDefault(emptyList())
            val recentSong = recentRows.firstOrNull { isVideoId(it.videoId) && it.title.isNotBlank() }
            val recentArtist =
                recentRows
                    .asSequence()
                    .map { it.artist.trim() }
                    .firstOrNull { it.isNotEmpty() }
            val recentArtists =
                recentRows
                    .asSequence()
                    .flatMap { HomeReleaseSupport.splitCsvArtists(it.artist).asSequence() }
                    .distinct()
                    .take(MAX_HOME_EP_FALLBACK_QUERIES)
                    .toList()
            val fingerprint = seedFingerprint(seeds, recentSong, recentArtist)

            // A persisted, unexpired snapshot is authoritative only for the same
            // history fingerprint. A new recent song/artist invalidates the
            // personal rows so the next load rebuilds them; unchanged history keeps
            // rendering the persisted snapshot with zero network requests.
            if (!forceRefresh &&
                snapshot != null &&
                snapshot.expiresAtEpochMs > now &&
                snapshot.seedFingerprint == fingerprint
            ) {
                decode(snapshot.payloadJson, fromCache = true)?.let { cached ->
                    metrics.cacheHits.incrementAndGet()
                    return@withContext relabel(cached, CACHE_FRESH, fromCache = true)
                }
            }
            metrics.cacheMisses.incrementAndGet()

            // An explicit refresh (existing Retry/refresh controls pass
            // forceRefresh = true) always gets one bounded attempt, even while an
            // earlier failure is still inside its automatic cooldown window.
            if (!forceRefresh && isCoolingDown(fingerprint, now)) {
                val cachedStale =
                    snapshot?.let { stale ->
                        decode(stale.payloadJson, fromCache = true, allowLegacy = true)?.let {
                            staleCache(it, CACHE_COOLDOWN_STALE)
                        }
                    }
                if (cachedStale != null) return@withContext cachedStale
                return@withContext failureFeed()
            }

            coalesce("feed:$fingerprint") {
                // Another job may have persisted a fresh generation before we
                // entered the shared block; non-forced callers can reuse it.
                if (!forceRefresh) {
                    val latestNow = clock()
                    val latest = attempt { store.snapshot() }.getOrNull()
                    if (latest != null &&
                        latest.expiresAtEpochMs > latestNow &&
                        latest.seedFingerprint == fingerprint
                    ) {
                        decode(latest.payloadJson, fromCache = true)?.let {
                            metrics.cacheHits.incrementAndGet()
                            return@coalesce relabel(it, CACHE_FRESH, fromCache = true)
                        }
                    }
                }
                val nowForResolve = clock()
                val resolvedAlbumSeed =
                    if (seeds.isEmpty() && recentSong != null) {
                        resolveMonochromeSeed(recentSong, nowForResolve)
                    } else {
                        null
                    }
                val effectiveSeeds = if (resolvedAlbumSeed != null) listOf(resolvedAlbumSeed) else seeds
                val effectiveFingerprint =
                    if (resolvedAlbumSeed != null) {
                        seedFingerprint(effectiveSeeds, recentSong, recentArtist)
                    } else {
                        fingerprint
                    }
                buildAndPersist(
                    now = clock(),
                    fingerprint = effectiveFingerprint,
                    seeds = effectiveSeeds,
                    recentSong = recentSong,
                    recentArtist = recentArtist,
                    recentArtists = recentArtists,
                    fallbackSnapshot = snapshot,
                )
            }
        }

    private suspend fun buildAndPersist(
        now: Long,
        fingerprint: String,
        seeds: List<SeedRow>,
        recentSong: TrackPlayRow?,
        recentArtist: String?,
        recentArtists: List<String>,
        fallbackSnapshot: FeedSnapshotEntity?,
    ): HomeOnlineFeed {
        val sections = mutableListOf<BuiltSection>()
        // Only history-driven rows (Because you played <song>, Because you
        // played <artist>) and Monochrome album rows are "personal" rows;
        // generic YouTube Music Home shelves stay in the regular home/explore
        // envelopes so the existing Top Picks hero and section order work.
        val personalSections = mutableListOf<BuiltSection>()
        var attempted = 0
        var failed = 0
        var monochromeAllFailed = false

        val songSeed =
            seeds.firstOrNull { seed ->
                recentSong != null && seed.videoId == recentSong.videoId
            } ?: seeds.firstOrNull().takeIf { recentSong == null }
        val albumSeed = seeds.firstOrNull()

        coroutineScope {
            val homeJob =
                async {
                    attempt { catalog.homeJson(YOUTUBE_HOME_LIMIT) }
                }
            val radioJob =
                songSeed?.let { seed ->
                    async {
                        attempt {
                            monochrome.radio(
                                listOf(seed.monochromeId),
                                MonochromeDiscovery.DEFAULT_RADIO_LIMIT,
                            )
                        }
                    }
                }
            val albumsJob =
                albumSeed?.let { seed ->
                    async {
                        attempt {
                            monochrome.albums(
                                listOf(seed.monochromeId),
                                HOME_DISCOVER_ALBUMS_LIMIT,
                            )
                        }
                    }
                }
            val watchJob =
                if (songSeed == null && recentSong != null) {
                    async {
                        attempt { catalog.radioItemsJson(recentSong.videoId, WATCH_QUEUE_LIMIT) }
                    }
                } else {
                    null
                }
            val artistJob =
                recentArtist?.let { artist ->
                    async {
                        attempt { catalog.searchJson(artist, ARTIST_SONGS_LIMIT) }
                    }
                }

            val homeResult = homeJob.await()
            val radioResult = radioJob?.await()
            val albumsResult = albumsJob?.await()
            val initialWatchResult = watchJob?.await()
            val artistResult = artistJob?.await()

            // A mapped Monochrome seed occasionally returns no radio tracks.
            // Keep the newest play's history row usable by falling back once to
            // the bounded YouTube watch queue.
            val recentVideoId = recentSong?.videoId
            val mappedRadioMissing =
                songSeed != null &&
                    recentVideoId != null &&
                    watchJob == null &&
                    (radioResult?.isFailure == true || radioResult?.getOrNull().isNullOrEmpty())
            val watchResult =
                if (mappedRadioMissing) {
                    attempt { catalog.radioItemsJson(checkNotNull(recentVideoId), WATCH_QUEUE_LIMIT) }
                } else {
                    initialWatchResult
                }

            val countedResults = mutableListOf<Result<*>>(homeResult)
            radioResult?.let { countedResults.add(it) }
            albumsResult?.let { countedResults.add(it) }
            initialWatchResult?.let { countedResults.add(it) }
            if (mappedRadioMissing) watchResult?.let { countedResults.add(it) }
            artistResult?.let { countedResults.add(it) }
            for (result in countedResults) {
                attempted++
                if (result.isFailure) failed++
            }

            // Some valid Monochrome history seeds return HTTP 200 with an empty
            // albums list, and history that predates Monochrome mappings has no
            // seed yet. Keep the verified single-seed request first, then make
            // one bounded catalog-derived fallback so the owner-facing
            // "Recommended albums" section is not silently dropped.
            val primaryAlbums = albumsResult?.getOrNull()
            val needsAlbumFallback =
                albumSeed == null ||
                    (albumsResult?.isSuccess == true && primaryAlbums.isNullOrEmpty())
            val resolvedAlbums =
                if (needsAlbumFallback) {
                    discoverFallbackAlbums(HOME_DISCOVER_ALBUMS_LIMIT)
                } else {
                    primaryAlbums
                }
            monochromeAllFailed = radioJob != null &&
                albumsJob != null &&
                radioResult?.isFailure == true &&
                albumsResult?.isFailure == true

            val radioTracks =
                if (songSeed != null && radioResult?.isSuccess == true) {
                    radioResult.getOrNull()
                } else {
                    null
                }
            if (songSeed != null && !radioTracks.isNullOrEmpty()) {
                buildRadioSection(
                    seed = songSeed,
                    tracks = radioTracks,
                    now = now,
                    songTitle = recentSong?.title ?: songSeed.title,
                )?.let {
                    sections.add(it)
                    personalSections.add(it)
                }
            } else if (recentSong != null && watchResult != null) {
                watchResult.getOrNull()?.let { raw ->
                    watchQueueSection(recentSong, raw)?.let {
                        sections.add(it)
                        personalSections.add(it)
                    }
                }
            }
            if (recentArtist != null && artistResult != null) {
                artistResult.getOrNull()?.let { raw ->
                    artistSection(recentArtist, raw)?.let {
                        sections.add(it)
                        personalSections.add(it)
                    }
                }
            }
            val releaseBundles =
                buildHomeReleaseSections(
                    monochromeAlbums = resolvedAlbums,
                    homeRaw = homeResult.getOrNull(),
                    recentArtists = recentArtists,
                    now = now,
                )
            for (releaseSection in releaseBundles.personalSections) {
                sections.add(releaseSection)
                personalSections.add(releaseSection)
            }
            sections.addAll(releaseBundles.filteredHomeSections)
        }

        if (attempted > 0 && failed == attempted) {
            recordFailure(fingerprint, now)
            fallbackSnapshot?.let { stale ->
                decode(stale.payloadJson, fromCache = true, allowLegacy = true)?.let {
                    return staleCache(it, CACHE_STALE)
                }
            }
            return failureFeed()
        }

        // When both Monochrome calls fail, keep a usable previous generation.
        // With no stale snapshot, still serve the bounded YouTube Music Home
        // shelves below rather than blanking a first-run Home screen.
        if (monochromeAllFailed) {
            fallbackSnapshot?.let { stale ->
                val previous = decode(stale.payloadJson, fromCache = true, allowLegacy = true)
                if (previous != null) {
                    recordFailure(fingerprint, now)
                    return staleCache(previous, CACHE_STALE)
                }
            }
        }

        val deduped = orderRecommendedAlbumsBeforeLast(dedupeSections(sections)) { it.title }
        if (deduped.isEmpty()) {
            // Every attempted source answered/attempted but produced no usable
            // section. Never blank an existing usable Home feed, and never
            // cache an empty generation that would hide newly recorded history.
            recordFailure(fingerprint, now)
            fallbackSnapshot?.let { stale ->
                decode(stale.payloadJson, fromCache = true, allowLegacy = true)?.let {
                    return staleCache(it, CACHE_STALE)
                }
            }
            return failureFeed()
        }
        if (attempted > 0) clearFailure(fingerprint)

        val personalJson = envelopeSections(dedupeSections(personalSections))
        val exploreSections =
            deduped.filter {
                it.layout == LAYOUT_ALBUM_ROW || it.layout == LAYOUT_PLAYLIST_ROW
            }
        val exploreJson = envelopeSections(exploreSections)
        val homeJson = envelopeSections(deduped)

        val payload =
            JSONObject()
                .apply {
                    put("version", PAYLOAD_VERSION)
                    put("home", homeJson)
                    put("explore", exploreJson)
                    put("personal", personalJson)
                }.toString()
        attempt {
            store.upsertSnapshot(
                FeedSnapshotEntity(
                    seedFingerprint = fingerprint,
                    fetchedAtEpochMs = now,
                    expiresAtEpochMs = now + FEED_TTL_MS,
                    payloadJson = payload,
                ),
            )
        }
        return HomeOnlineFeed(
            homeJson = homeJson,
            exploreJson = exploreJson,
            personalSectionsJson = personalJson,
            fromCache = false,
        )
    }

    private data class BuiltSection(
        val title: String,
        val layout: String,
        val items: JSONArray,
    ) {
        fun toJson(): JSONObject =
            JSONObject().apply {
                put("title", title)
                put("layout", layout)
                put("items", items)
            }
    }

    // Personalized taste-driven feed (Monochrome discovery disabled)

    private suspend fun loadTasteFeed(forceRefresh: Boolean): HomeOnlineFeed =
        withContext(Dispatchers.IO) {
            val now = clock()
            val snapshot = attempt { store.snapshot() }.getOrNull()
            val recentRows =
                attempt { store.recentlyPlayed(HISTORY_LIMIT) }.getOrDefault(emptyList())
            val topArtistRows =
                attempt {
                    store.topArtists(now - TASTE_HISTORY_WINDOW_MS, TASTE_TOP_ARTISTS_LIMIT)
                }.getOrDefault(emptyList())
            val genres =
                attempt { store.tasteGenres() }.getOrDefault(emptyList()).map { it.toDomain() }
            val moods =
                attempt { store.tasteMoods() }.getOrDefault(emptyList()).map { it.toDomain() }
            val artists =
                attempt { store.tasteArtists() }.getOrDefault(emptyList()).map { it.toDomain() }
            val dislikedIds = negativeSignalStore.dislikedVideoIds()
            val dislikedSignatures = negativeSignalStore.dislikedSignatures()
            val fastSkippedIds = negativeSignalStore.fastSkippedVideoIds()
            val profile =
                TasteProfileBuilder.build(
                    genres = genres,
                    moods = moods,
                    artists = artists,
                    plays = recentRows,
                    topArtists = topArtistRows,
                    dislikedVideoIds = dislikedIds,
                    dislikedSignatures = dislikedSignatures,
                    fastSkippedVideoIds = fastSkippedIds,
                    nowEpochMs = now,
                )
            val fingerprint = tasteFingerprint(profile)

            if (!forceRefresh &&
                snapshot != null &&
                snapshot.expiresAtEpochMs > now &&
                snapshot.seedFingerprint == fingerprint
            ) {
                decode(snapshot.payloadJson, fromCache = true)?.let { cached ->
                    metrics.cacheHits.incrementAndGet()
                    return@withContext relabel(cached, CACHE_FRESH, fromCache = true)
                }
            }
            metrics.cacheMisses.incrementAndGet()

            if (!forceRefresh && isCoolingDown(fingerprint, now)) {
                val cachedStale =
                    snapshot?.let { stale ->
                        decode(stale.payloadJson, fromCache = true, allowLegacy = true)?.let {
                            staleCache(it, CACHE_COOLDOWN_STALE)
                        }
                    }
                if (cachedStale != null) return@withContext cachedStale
                return@withContext failureFeed()
            }

            coalesce("feed:$fingerprint") {
                if (!forceRefresh) {
                    val latestNow = clock()
                    val latest = attempt { store.snapshot() }.getOrNull()
                    if (latest != null &&
                        latest.expiresAtEpochMs > latestNow &&
                        latest.seedFingerprint == fingerprint
                    ) {
                        decode(latest.payloadJson, fromCache = true)?.let {
                            metrics.cacheHits.incrementAndGet()
                            return@coalesce relabel(it, CACHE_FRESH, fromCache = true)
                        }
                    }
                }
                buildAndPersistTaste(
                    now = clock(),
                    fingerprint = fingerprint,
                    profile = profile,
                    recentRows = recentRows,
                    dislikedVideoIds = dislikedIds,
                    dislikedSignatures = dislikedSignatures,
                    fastSkippedVideoIds = fastSkippedIds,
                    fallbackSnapshot = snapshot,
                    forceRefresh = forceRefresh,
                )
            }
        }

    private data class WeightedSection(
        val weight: Double,
        val tiePriority: Int,
        val section: BuiltSection,
    )

    private data class ArtistFetchOutcome(
        val seed: TasteArtistSeed,
        val sections: List<BuiltSection>,
        val fallbackRadioSong: TasteSongSeed?,
    )

    private suspend fun buildAndPersistTaste(
        now: Long,
        fingerprint: String,
        profile: TasteProfile,
        recentRows: List<TrackPlayRow>,
        dislikedVideoIds: Set<String>,
        dislikedSignatures: Set<String>,
        fastSkippedVideoIds: Set<String>,
        fallbackSnapshot: FeedSnapshotEntity?,
        forceRefresh: Boolean,
    ): HomeOnlineFeed {
        val signals =
            buildTasteSignals(
                profile = profile,
                recentRows = recentRows,
                dislikedVideoIds = dislikedVideoIds,
                dislikedSignatures = dislikedSignatures,
                fastSkippedVideoIds = fastSkippedVideoIds,
            )
        val budget = AtomicInteger(0)
        val attempted = AtomicInteger(0)
        val failed = AtomicInteger(0)

        val artistSeeds =
            profile.topArtists
                .filter { artistChannelId(it) != null }
                .take(MAX_TASTE_ARTIST_CALLS)
        val historyRadioSeeds =
            profile.seedSongs.filter { isVideoId(it.videoId) }.take(MAX_TASTE_RADIO_SEEDS)
        val categorySeeds = selectTasteCategorySeeds(profile)

        val artistOutcomes: List<ArtistFetchOutcome>
        val historyRadioResults: List<WeightedSection?>
        val categoryResults: List<WeightedSection>
        coroutineScope {
            val gate = Semaphore(TASTE_REQUEST_CONCURRENCY)
            val artistDeferred =
                artistSeeds.map { seed ->
                    async {
                        gate.withPermit {
                            fetchTasteArtistOutcome(
                                seed = seed,
                                signals = signals,
                                budget = budget,
                                attempted = attempted,
                                failed = failed,
                                forceRefresh = forceRefresh,
                            )
                        }
                    }
                }
            val radioDeferred =
                historyRadioSeeds.map { seed ->
                    async {
                        gate.withPermit {
                            fetchTasteRadioSection(
                                seed = seed,
                                title = "Because you played ${seed.title}",
                                signals = signals,
                                budget = budget,
                                attempted = attempted,
                                failed = failed,
                                forceRefresh = forceRefresh,
                            )?.let { WeightedSection(seed.weight, TIE_RADIO, it) }
                        }
                    }
                }
            val categoryDeferred =
                categorySeeds.map { category ->
                    async {
                        gate.withPermit {
                            fetchCategoryWeightedSections(
                                category = category,
                                signals = signals,
                                budget = budget,
                                attempted = attempted,
                                failed = failed,
                                forceRefresh = forceRefresh,
                            )
                        }
                    }
                }
            artistOutcomes = artistDeferred.awaitAll()
            historyRadioResults = radioDeferred.awaitAll()
            categoryResults = categoryDeferred.awaitAll().flatten()
        }

        val artistRadioResults =
            fetchArtistFallbackRadios(
                artistOutcomes = artistOutcomes,
                existingRadioSeeds = historyRadioSeeds,
                signals = signals,
                budget = budget,
                attempted = attempted,
                failed = failed,
                forceRefresh = forceRefresh,
            )

        val weightedPersonal =
            buildList {
                artistOutcomes.forEach { outcome ->
                    outcome.sections.forEach { add(WeightedSection(outcome.seed.weight, TIE_ARTIST, it)) }
                }
                historyRadioResults.filterNotNull().forEach(::add)
                addAll(artistRadioResults)
                addAll(categoryResults)
            }.sortedWith(
                compareBy<WeightedSection> { it.tiePriority }
                    .thenByDescending { it.weight },
            ).map { it.section }
        val personalDeduped = dedupeSections(weightedPersonal)

        val songSectionCount =
            personalDeduped.count {
                it.layout == LAYOUT_SONG_LIST || it.layout == LAYOUT_SONG_ROW
            }
        val backfillSections =
            if (songSectionCount < MIN_TASTE_SECTIONS_BEFORE_BACKFILL &&
                budget.get() < MAX_TASTE_REQUESTS
            ) {
                fetchTasteBackfillSections(signals, budget, attempted, failed)
            } else {
                emptyList()
            }

        return finalizeTasteFeed(
            fingerprint = fingerprint,
            now = now,
            attemptedCount = attempted.get(),
            failedCount = failed.get(),
            personalDeduped = personalDeduped,
            backfillSections = backfillSections,
            fallbackSnapshot = fallbackSnapshot,
        )
    }

    private suspend fun fetchCategoryWeightedSections(
        category: TasteCategorySeed,
        signals: QueueRecommendationUserSignals,
        budget: AtomicInteger,
        attempted: AtomicInteger,
        failed: AtomicInteger,
        forceRefresh: Boolean,
    ): List<WeightedSection> =
        fetchTasteCategorySections(
            category = category,
            signals = signals,
            budget = budget,
            attempted = attempted,
            failed = failed,
            forceRefresh = forceRefresh,
        ).map { section ->
            val tier = if (section.layout == LAYOUT_ALBUM_ROW) TIE_ALBUM else TIE_CATEGORY
            WeightedSection(category.weight, tier, section)
        }

    private fun selectTasteCategorySeeds(profile: TasteProfile): List<TasteCategorySeed> {
        val out = ArrayList<TasteCategorySeed>()
        profile.moods.firstOrNull()?.let(out::add)
        profile.genres.firstOrNull()?.let { genre ->
            if (out.none { sameTasteCategory(it, genre) }) out.add(genre)
        }
        return out
    }

    private suspend fun fetchArtistFallbackRadios(
        artistOutcomes: List<ArtistFetchOutcome>,
        existingRadioSeeds: List<TasteSongSeed>,
        signals: QueueRecommendationUserSignals,
        budget: AtomicInteger,
        attempted: AtomicInteger,
        failed: AtomicInteger,
        forceRefresh: Boolean,
    ): List<WeightedSection> {
        val remainingRadioSlots = (MAX_TASTE_RADIO_SEEDS - existingRadioSeeds.size).coerceAtLeast(0)
        if (remainingRadioSlots <= 0 || budget.get() >= MAX_TASTE_REQUESTS) return emptyList()
        val seenVideoIds = existingRadioSeeds.mapTo(HashSet()) { it.videoId }
        val candidates =
            artistOutcomes
                .mapNotNull { outcome ->
                    val song = outcome.fallbackRadioSong ?: return@mapNotNull null
                    if (!seenVideoIds.add(song.videoId)) null else outcome.seed to song
                }.take(remainingRadioSlots)
        if (candidates.isEmpty()) return emptyList()
        return coroutineScope {
            val gate = Semaphore(TASTE_REQUEST_CONCURRENCY)
            candidates
                .map { (artistSeed, songSeed) ->
                    async {
                        gate.withPermit {
                            fetchTasteRadioSection(
                                seed = songSeed,
                                title = "${artistSeed.displayName} radio",
                                signals = signals,
                                budget = budget,
                                attempted = attempted,
                                failed = failed,
                                forceRefresh = forceRefresh,
                            )?.let { WeightedSection(songSeed.weight, TIE_RADIO, it) }
                        }
                    }
                }.awaitAll()
                .filterNotNull()
        }
    }

    private suspend fun fetchTasteBackfillSections(
        signals: QueueRecommendationUserSignals,
        budget: AtomicInteger,
        attempted: AtomicInteger,
        failed: AtomicInteger,
    ): List<BuiltSection> {
        budget.incrementAndGet()
        attempted.incrementAndGet()
        val raw =
            try {
                catalog.homeJson(YOUTUBE_HOME_LIMIT)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                failed.incrementAndGet()
                null
            } ?: return emptyList()
        return rankTasteSections(
            sections = parseHomeSections(raw),
            signals = signals,
            contextId = "home:backfill",
            contextType = PlaybackContextType.MANUAL_QUEUE,
        )
    }

    private suspend fun finalizeTasteFeed(
        fingerprint: String,
        now: Long,
        attemptedCount: Int,
        failedCount: Int,
        personalDeduped: List<BuiltSection>,
        backfillSections: List<BuiltSection>,
        fallbackSnapshot: FeedSnapshotEntity?,
    ): HomeOnlineFeed {
        if (attemptedCount > 0 && failedCount >= attemptedCount) {
            fallbackSnapshot?.let { stale ->
                decode(stale.payloadJson, fromCache = true, allowLegacy = true)?.let {
                    recordFailure(fingerprint, now)
                    return staleCache(it, CACHE_STALE)
                }
            }
        }

        val deduped = dedupeSections(personalDeduped + backfillSections)
        if (deduped.isEmpty()) {
            recordFailure(fingerprint, now)
            fallbackSnapshot?.let { stale ->
                decode(stale.payloadJson, fromCache = true, allowLegacy = true)?.let {
                    return staleCache(it, CACHE_STALE)
                }
            }
            return failureFeed()
        }
        if (attemptedCount > 0 && failedCount < attemptedCount) {
            clearFailure(fingerprint)
        }

        val personalJson = envelopeSections(personalDeduped)
        val exploreSections =
            deduped.filter {
                it.layout == LAYOUT_ALBUM_ROW || it.layout == LAYOUT_PLAYLIST_ROW
            }
        val exploreJson = envelopeSections(exploreSections)
        val homeJson = envelopeSections(deduped)
        val payload =
            JSONObject()
                .apply {
                    put("version", PAYLOAD_VERSION)
                    put("home", homeJson)
                    put("explore", exploreJson)
                    put("personal", personalJson)
                }.toString()
        val persistNow = clock()
        attempt {
            store.upsertSnapshot(
                FeedSnapshotEntity(
                    seedFingerprint = fingerprint,
                    fetchedAtEpochMs = persistNow,
                    expiresAtEpochMs = persistNow + FEED_TTL_MS,
                    payloadJson = payload,
                ),
            )
        }
        return HomeOnlineFeed(
            homeJson = homeJson,
            exploreJson = exploreJson,
            personalSectionsJson = personalJson,
            fromCache = false,
        )
    }

    private suspend fun fetchTasteArtistOutcome(
        seed: TasteArtistSeed,
        signals: QueueRecommendationUserSignals,
        budget: AtomicInteger,
        attempted: AtomicInteger,
        failed: AtomicInteger,
        forceRefresh: Boolean,
    ): ArtistFetchOutcome {
        val channelId = artistChannelId(seed) ?: return ArtistFetchOutcome(seed, emptyList(), null)
        val raw =
            tasteRemoteJson(
                cacheKey = "taste:artist:v2:$channelId",
                ttlMs = TASTE_ARTIST_CACHE_TTL_MS,
                forceRefresh = forceRefresh,
                budget = budget,
                attempted = attempted,
                failed = failed,
            ) {
                catalog.artistJson(channelId)
            } ?: return ArtistFetchOutcome(seed, emptyList(), null)
        val sections = parseTasteArtistSections(seed, raw, signals)
        val fallbackSong = extractTopSongSeed(seed, raw)
        return ArtistFetchOutcome(seed, sections, fallbackSong)
    }

    private fun extractTopSongSeed(
        seed: TasteArtistSeed,
        raw: String,
    ): TasteSongSeed? {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val artist = root.optJSONObject("artist") ?: return null
        val topTracks = artist.optJSONArray("topTracks") ?: return null
        for (i in 0 until topTracks.length()) {
            val item = topTracks.optJSONObject(i) ?: continue
            val videoId = item.optString("providerId").trim().ifEmpty { item.optString("id").trim() }
            val title = item.optString("title").trim()
            if (isVideoId(videoId) && title.isNotEmpty()) {
                return TasteSongSeed(
                    videoId = videoId,
                    title = title,
                    artist = seed.displayName,
                    weight = seed.weight * ARTIST_FALLBACK_RADIO_WEIGHT_FACTOR,
                )
            }
        }
        return null
    }

    private suspend fun fetchTasteRadioSection(
        seed: TasteSongSeed,
        title: String,
        signals: QueueRecommendationUserSignals,
        budget: AtomicInteger,
        attempted: AtomicInteger,
        failed: AtomicInteger,
        forceRefresh: Boolean,
    ): BuiltSection? {
        val raw =
            tasteRemoteJson(
                cacheKey = "taste:radio:${seed.videoId}",
                ttlMs = TASTE_RADIO_CACHE_TTL_MS,
                forceRefresh = forceRefresh,
                budget = budget,
                attempted = attempted,
                failed = failed,
            ) {
                catalog.radioItemsJson(seed.videoId, TASTE_SECTION_MAX_ITEMS)
            } ?: return null
        return parseTasteRadioSection(seed, title, raw, signals)
    }

    private suspend fun fetchTasteCategorySections(
        category: TasteCategorySeed,
        signals: QueueRecommendationUserSignals,
        budget: AtomicInteger,
        attempted: AtomicInteger,
        failed: AtomicInteger,
        forceRefresh: Boolean,
    ): List<BuiltSection> {
        val raw =
            tasteRemoteJson(
                cacheKey = "taste:cat:${category.id}:${category.categoryId}",
                ttlMs = TASTE_CATEGORY_CACHE_TTL_MS,
                forceRefresh = forceRefresh,
                budget = budget,
                attempted = attempted,
                failed = failed,
            ) {
                catalog.categoryBrowseJson(
                    categoryId = category.categoryId,
                    browseParams = category.browseParams,
                    limit = CATEGORY_BROWSE_LIMIT,
                )
            } ?: return emptyList()
        return rankTasteSections(
            sections = parseHomeSections(raw),
            signals = signals,
            contextId = "home:category:${category.id}",
            contextType = PlaybackContextType.MANUAL_QUEUE,
        )
    }

    /**
     * Reads a cached component payload from Room or fetches it once through the
     * shared single-flight map. The global taste request budget is checked
     * before any remote call and stale cached data is returned on failure.
     */
    private suspend fun tasteRemoteJson(
        cacheKey: String,
        ttlMs: Long,
        forceRefresh: Boolean,
        budget: AtomicInteger,
        attempted: AtomicInteger,
        failed: AtomicInteger,
        fetch: suspend () -> String,
    ): String? {
        val cached = attempt { store.albumCache(cacheKey) }.getOrNull()
        if (!forceRefresh && cached != null && cached.expiresAtEpochMs > clock()) {
            metrics.cacheHits.incrementAndGet()
            return cached.payloadJson
        }
        return coalesce("taste-cache:$cacheKey") {
            val latest = attempt { store.albumCache(cacheKey) }.getOrNull()
            if (!forceRefresh && latest != null && latest.expiresAtEpochMs > clock()) {
                metrics.cacheHits.incrementAndGet()
                return@coalesce latest.payloadJson
            }
            if (budget.get() >= MAX_TASTE_REQUESTS) {
                return@coalesce latest?.payloadJson
            }
            budget.incrementAndGet()
            attempted.incrementAndGet()
            try {
                val fetched = fetch()
                if (fetched.isBlank()) {
                    failed.incrementAndGet()
                    latest?.payloadJson
                } else {
                    val now = clock()
                    attempt {
                        store.upsertAlbumCache(
                            AlbumCacheEntity(
                                albumId = cacheKey,
                                payloadJson = fetched,
                                fetchedAtEpochMs = now,
                                expiresAtEpochMs = now + ttlMs,
                            ),
                        )
                    }
                    fetched
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                failed.incrementAndGet()
                latest?.payloadJson
            }
        }
    }

    private fun parseTasteArtistSections(
        seed: TasteArtistSeed,
        raw: String,
        signals: QueueRecommendationUserSignals,
    ): List<BuiltSection> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (!root.optBoolean("ok", false)) return emptyList()
        val artist = root.optJSONObject("artist") ?: return emptyList()
        val out = ArrayList<BuiltSection>()

        val topTracks = artist.optJSONArray("topTracks")
        if (topTracks != null) {
            val songs = ArrayList<JSONObject>()
            for (i in 0 until topTracks.length()) {
                val item = topTracks.optJSONObject(i) ?: continue
                artistTrackToSongCard(item)?.let(songs::add)
            }
            val ranked =
                rankTasteSongCards(
                    items = songs,
                    signals = signals,
                    contextId = "home:artist:${seed.artistId}",
                    contextType = PlaybackContextType.STANDALONE_SONG,
                    seedVideoId = "",
                    seedTitle = null,
                    seedArtist = seed.displayName,
                    maxItems = MORE_FROM_ARTIST_MAX_ITEMS,
                )
            if (ranked.isNotEmpty()) {
                out.add(
                    BuiltSection(
                        title = "More from ${seed.displayName}",
                        layout = LAYOUT_SONG_LIST,
                        items = JSONArray(ranked),
                    ),
                )
            }
        }

        val releases = ArrayList<JSONObject>()
        val seenReleaseIds = HashSet<String>()
        for (key in ARTIST_RELEASE_KEYS) {
            val array = artist.optJSONArray(key) ?: continue
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val card = artistAlbumToCard(item) ?: continue
                val id = card.optString("id")
                if (seenReleaseIds.add(id)) releases.add(card)
            }
        }
        if (releases.isNotEmpty()) {
            out.add(
                BuiltSection(
                    title = "New releases from ${seed.displayName}",
                    layout = LAYOUT_ALBUM_ROW,
                    items = JSONArray(releases.take(TASTE_SECTION_MAX_ITEMS)),
                ),
            )
        }
        return out
    }

    private fun parseTasteRadioSection(
        seed: TasteSongSeed,
        title: String,
        raw: String,
        signals: QueueRecommendationUserSignals,
    ): BuiltSection? {
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return null
        val cards = ArrayList<JSONObject>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            if (isVideoId(item.optString("id").trim()) && item.optString("title").isNotBlank()) {
                cards.add(item)
            }
        }
        val ranked =
            rankTasteSongCards(
                items = cards,
                signals = signals,
                contextId = "home:radio:${seed.videoId}",
                contextType = PlaybackContextType.STANDALONE_SONG,
                seedVideoId = seed.videoId,
                seedTitle = seed.title,
                seedArtist = seed.artist,
            )
        if (ranked.isEmpty()) return null
        return BuiltSection(
            title = title,
            layout = LAYOUT_SONG_LIST,
            items = JSONArray(ranked),
        )
    }

    private fun rankTasteSections(
        sections: List<BuiltSection>,
        signals: QueueRecommendationUserSignals,
        contextId: String,
        contextType: PlaybackContextType,
    ): List<BuiltSection> =
        sections.mapNotNull { section ->
            when (section.layout) {
                LAYOUT_SONG_LIST,
                LAYOUT_SONG_ROW,
                -> {
                    val items = section.items.toJsonObjectList()
                    val ranked =
                        rankTasteSongCards(
                            items = items,
                            signals = signals,
                            contextId = "$contextId:${section.title.lowercase()}",
                            contextType = contextType,
                            seedVideoId = "",
                            seedTitle = null,
                            seedArtist = null,
                        )
                    if (ranked.isEmpty()) null else section.copy(items = JSONArray(ranked))
                }

                else -> if (section.items.length() > 0) section else null
            }
        }

    private fun rankTasteSongCards(
        items: List<JSONObject>,
        signals: QueueRecommendationUserSignals,
        contextId: String,
        contextType: PlaybackContextType,
        seedVideoId: String,
        seedTitle: String?,
        seedArtist: String?,
        maxItems: Int = TASTE_SECTION_MAX_ITEMS,
    ): List<JSONObject> {
        if (items.isEmpty()) return emptyList()
        val byId = LinkedHashMap<String, JSONObject>()
        val candidates = ArrayList<RecommendedTrackCandidate>(items.size)
        items.forEachIndexed { index, obj ->
            val id = obj.optString("id").trim()
            val title = obj.optString("title").trim()
            if (!isVideoId(id) || title.isEmpty() || id in byId) return@forEachIndexed
            byId[id] = obj
            val artistNames = parseArtistNames(obj)
            val artist =
                artistNames.joinToString(", ").ifBlank {
                    obj.optString("subtitle").trim()
                }
            val sourceUrl =
                obj
                    .optString("sourceUrl")
                    .trim()
                    .takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: "https://www.youtube.com/watch?v=$id"
            val durationMs = obj.optLong("durationMs", 0L).takeIf { it > 0L }
            val artworkUrl =
                obj
                    .optString("artworkUrl")
                    .trim()
                    .takeIf { it.startsWith("https://", ignoreCase = true) }
            val album = obj.optString("album").trim().takeIf { it.isNotEmpty() }
            candidates.add(
                RecommendedTrackCandidate(
                    videoId = id,
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    artworkUrl = artworkUrl,
                    sourceUrl = sourceUrl,
                    baseRankIndex = index.coerceAtMost(MAX_BASE_RANK_INDEX),
                    sourceKind = "home_taste",
                ),
            )
        }
        if (candidates.isEmpty()) return emptyList()
        val request =
            QueueRecommendationRequest(
                seedVideoId = seedVideoId,
                seedTitle = seedTitle,
                seedArtist = seedArtist,
                contextType = contextType,
                contextId = contextId,
                batchSize = maxItems,
            )
        return RecommendationRanker
            .selectBatch(
                candidates = candidates,
                request = request,
                signals = signals,
                maxBatchSize = maxItems,
            ).mapNotNull { byId[it.videoId] }
    }

    private fun artistTrackToSongCard(obj: JSONObject): JSONObject? {
        val videoId = obj.optString("providerId").trim().ifEmpty { obj.optString("id").trim() }
        if (!isVideoId(videoId)) return null
        val title = obj.optString("title").trim()
        if (title.isEmpty()) return null
        val artistNames = parseArtistNames(obj)
        val subtitle =
            artistNames
                .joinToString(", ")
                .ifEmpty { obj.optString("subtitle").trim() }
        val artworkUrl =
            obj
                .optString("artworkUrl")
                .trim()
                .takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: ""
        val sourceUrl =
            obj
                .optString("sourceUrl")
                .trim()
                .takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: "https://www.youtube.com/watch?v=$videoId"
        return JSONObject().apply {
            put("id", videoId)
            put("kind", "song")
            put("title", title)
            if (subtitle.isNotEmpty()) put("subtitle", subtitle)
            put(
                "artists",
                JSONArray().apply {
                    artistNames.forEach { name -> put(JSONObject().put("name", name)) }
                },
            )
            obj
                .optString("album")
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let { put("album", it) }
            val durationMs = obj.optLong("durationMs", 0L)
            if (durationMs > 0L) put("durationMs", durationMs)
            put("artworkUrl", artworkUrl)
            put("sourceUrl", sourceUrl)
        }
    }

    private fun artistAlbumToCard(obj: JSONObject): JSONObject? {
        val albumId = obj.optString("albumId").trim().ifEmpty { obj.optString("id").trim() }
        val title = obj.optString("title").trim()
        if (!isCatalogId(albumId) || title.isEmpty()) return null
        val releaseType =
            obj
                .optString("releaseType")
                .trim()
                .ifEmpty { obj.optString("type").trim() }
                .takeIf { it.isNotEmpty() }
        if (ReleaseClassifier.isDefiniteSingle(releaseType, null)) return null
        val artistNames = parseArtistNames(obj)
        val subtitle =
            artistNames
                .joinToString(", ")
                .ifEmpty { obj.optString("subtitle").trim() }
        val artworkUrl =
            obj
                .optString("artworkUrl")
                .trim()
                .takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: ""
        val sourceUrl =
            obj
                .optString("sourceUrl")
                .trim()
                .takeIf { it.startsWith("https://", ignoreCase = true) }
        return JSONObject().apply {
            put("id", albumId)
            put("kind", "album")
            put("title", title)
            if (subtitle.isNotEmpty()) put("subtitle", subtitle)
            put(
                "artists",
                JSONArray().apply {
                    artistNames.forEach { name -> put(JSONObject().put("name", name)) }
                },
            )
            put("artworkUrl", artworkUrl)
            sourceUrl?.let { put("sourceUrl", it) }
            releaseType?.let { put("releaseType", it) }
        }
    }

    private fun buildTasteSignals(
        profile: TasteProfile,
        recentRows: List<TrackPlayRow>,
        dislikedVideoIds: Set<String>,
        dislikedSignatures: Set<String>,
        fastSkippedVideoIds: Set<String>,
    ): QueueRecommendationUserSignals {
        val recentIds = HashSet<String>()
        val recentSignatures = HashSet<String>()
        val topArtistWeights = HashMap<String, Int>()
        for (row in recentRows) {
            val cleanId = row.videoId.trim()
            if (isVideoId(cleanId)) recentIds.add(cleanId)
            RecommendationRanker.signatureKey(row.title, row.artist)?.let(recentSignatures::add)
            val playWeight = row.playCount.coerceAtLeast(1)
            for (artist in RecommendationRanker.normalizeArtistList(row.artist)) {
                topArtistWeights[artist] = (topArtistWeights[artist] ?: 0) + playWeight
            }
        }
        profile.topArtists.forEachIndexed { index, seed ->
            val weight =
                ((seed.weight * 2.0).toInt().coerceAtLeast(1)) + (profile.topArtists.size - index)
            for (artist in RecommendationRanker.normalizeArtistList(seed.displayName)) {
                topArtistWeights[artist] = maxOf(topArtistWeights[artist] ?: 0, weight)
            }
        }
        return QueueRecommendationUserSignals(
            recentVideoIds = recentIds,
            recentSignatures = recentSignatures,
            topArtistWeights = topArtistWeights,
            dislikedVideoIds = dislikedVideoIds,
            dislikedSignatures = dislikedSignatures,
            fastSkippedVideoIds = fastSkippedVideoIds,
        )
    }

    private fun tasteFingerprint(profile: TasteProfile): String {
        val artists =
            profile.topArtists
                .map { artistChannelId(it) ?: it.artistId }
                .sorted()
                .joinToString(",")
        val songs =
            profile.seedSongs
                .map { it.videoId }
                .sorted()
                .joinToString(",")
        return "taste:${profile.preferenceKey}|s:$songs|a:$artists"
    }

    private fun sameTasteCategory(
        first: TasteCategorySeed,
        second: TasteCategorySeed,
    ): Boolean =
        first.categoryId == second.categoryId &&
            first.browseParams.orEmpty() == second.browseParams.orEmpty()

    private fun artistChannelId(seed: TasteArtistSeed): String? =
        seed.channelId?.trim()?.takeIf { isChannelId(it) }
            ?: seed.artistId.trim().takeIf { isChannelId(it) }

    private fun isChannelId(value: String): Boolean = CHANNEL_ID.matches(value)

    private fun JSONArray.toJsonObjectList(): List<JSONObject> =
        buildList {
            for (i in 0 until length()) {
                optJSONObject(i)?.let(::add)
            }
        }

    private fun TasteGenreEntity.toDomain(): TasteGenre =
        TasteGenre(
            id = id,
            displayName = displayName,
            categoryId = categoryId,
            browseParams = browseParams,
            addedAtEpochMs = addedAtEpochMs,
            source = TasteSource.fromStorage(source),
        )

    private fun TasteMoodEntity.toDomain(): TasteMood =
        TasteMood(
            id = id,
            displayName = displayName,
            categoryId = categoryId,
            browseParams = browseParams,
            addedAtEpochMs = addedAtEpochMs,
            source = TasteSource.fromStorage(source),
        )

    private fun TasteArtistEntity.toDomain(): TasteArtist =
        TasteArtist(
            id = id,
            displayName = displayName,
            channelId = channelId,
            artworkUrl = artworkUrl,
            addedAtEpochMs = addedAtEpochMs,
            source = TasteSource.fromStorage(source),
        )

    /**
     * Maps a recently played YouTube video to a validated Monochrome track
     * seed through one bounded `/catalog/search` lookup. The mapping is stored
     * only after the title/artist matcher accepts it, never by sending a
     * YouTube video id to Monochrome's `ids` parameter.
     */
    private suspend fun resolveMonochromeSeed(
        recentSong: TrackPlayRow,
        now: Long,
    ): SeedRow? {
        if (!isVideoId(recentSong.videoId)) return null
        val title = recentSong.title.trim()
        if (title.isEmpty()) return null
        val existing =
            attempt { store.seedCandidates(MAX_SEEDS) }
                .getOrNull()
                .orEmpty()
                .firstOrNull {
                    it.videoId == recentSong.videoId &&
                        MonochromeDiscovery.isValidSeed(it.monochromeId)
                }
        if (existing != null) return existing
        val artists =
            recentSong.artist
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        val query =
            buildString {
                append(title)
                artists.firstOrNull()?.let {
                    append(' ')
                    append(it)
                }
            }.trim().take(MonochromeDiscovery.MAX_QUERY_LENGTH)
        if (query.isEmpty()) return null
        val result =
            attempt {
                monochrome.catalogSearchResult(query, CATALOG_SEED_LOOKUP_LIMIT)
            }.getOrNull() ?: return null
        val candidates =
            result.tracks.mapNotNull { track ->
                if (!MonochromeDiscovery.isValidSeed(track.monochromeId)) return@mapNotNull null
                CatalogCandidate(
                    videoId = track.monochromeId,
                    title = track.title,
                    artistNames = track.artistNames,
                    albumTitle = track.albumTitle,
                    durationMs = track.durationMs,
                )
            }
        val match =
            TrackMatcher.bestMatch(
                title = title,
                artistNames = artists,
                durationMs = null,
                candidates = candidates,
            ) ?: return null
        val monochromeId = match.candidate.videoId.trim()
        if (!MonochromeDiscovery.isValidSeed(monochromeId)) return null
        val matchedTrack =
            result.tracks.firstOrNull { it.monochromeId == monochromeId }
                ?: return null
        persistMapping(
            track = matchedTrack,
            videoId = recentSong.videoId,
            title = recentSong.title,
            artist = recentSong.artist,
            score = match.score,
            now = now,
        )
        return SeedRow(
            monochromeId = monochromeId,
            videoId = recentSong.videoId,
            title = recentSong.title,
            lastPlayedAtEpochMs = recentSong.lastPlayedAtEpochMs,
            playCount = recentSong.playCount,
        )
    }

    /**
     * Bounded fallback when the newest history seed yields an empty albums
     * response or history has no mapped seed yet: one `/catalog/search`
     * supplies at most two verified Monochrome `x:` track ids used as
     * `/v2/discover/albums` seeds. If that still cannot resolve albums, only
     * the metadata-only release list from the same search is used; no song or
     * stream is ever preloaded.
     */
    private suspend fun discoverFallbackAlbums(limit: Int): List<MonochromeAlbum> {
        val boundedLimit = limit.coerceIn(1, MonochromeDiscovery.MAX_LIMIT)
        val result =
            attempt {
                monochrome.catalogSearchResult(FALLBACK_ALBUM_SEED_QUERY, boundedLimit)
            }.getOrNull() ?: return emptyList()
        val seeds =
            result.trackSeeds
                .filter { MonochromeDiscovery.isValidSeed(it) }
                .distinct()
                .take(MAX_FALLBACK_ALBUM_SEEDS)
        for (seed in seeds) {
            val albums =
                attempt {
                    monochrome.albums(listOf(seed), boundedLimit)
                }.getOrNull()
            if (!albums.isNullOrEmpty()) return albums
        }
        return result.albums
    }

    /**
     * One Monochrome radio response for the seed. Already-verified mappings cost
     * no network; at most [MAX_RADIO_SEARCHES] new tracks are looked up in the
     * catalog and persisted as verified mappings.
     */
    private suspend fun buildRadioSection(
        seed: SeedRow,
        tracks: List<MonochromeTrack>,
        now: Long,
        songTitle: String,
    ): BuiltSection? {
        if (tracks.isEmpty()) return null
        val items = JSONArray()
        val seenVideoIds = HashSet<String>()
        val unresolved = ArrayList<MonochromeTrack>()

        for (track in tracks.take(MAX_RADIO_TRACKS)) {
            val mapping = attempt { store.mappingForMonochromeId(track.monochromeId) }.getOrNull()
            val videoId = mapping?.videoId?.trim().orEmpty()
            if (isVideoId(videoId)) {
                if (seenVideoIds.add(videoId)) {
                    items.put(
                        radioItemJson(
                            track = track,
                            videoId = videoId,
                            title = mapping?.title?.takeIf { it.isNotBlank() } ?: track.title,
                            artistNames = track.artistNames,
                        ),
                    )
                }
            } else {
                unresolved.add(track)
            }
        }

        var searchesLeft = MAX_RADIO_SEARCHES
        for (track in unresolved) {
            if (searchesLeft <= 0 || items.length() >= MAX_RADIO_TRACKS) break
            searchesLeft--
            val match = attempt { catalog.matchTrack(track) }.getOrNull() ?: continue
            val videoId = match.candidate.videoId.trim()
            if (!isVideoId(videoId)) continue
            persistMapping(
                track,
                match.candidate.videoId,
                match.candidate.title,
                match.candidate.artistNames.joinToString(", "),
                match.score,
                now,
            )
            if (!seenVideoIds.add(videoId)) continue
            items.put(
                radioItemJson(
                    track = track,
                    videoId = videoId,
                    title = match.candidate.title,
                    artistNames = match.candidate.artistNames.ifEmpty { track.artistNames },
                    albumTitle = match.candidate.albumTitle ?: track.albumTitle,
                    durationMs = match.candidate.durationMs ?: track.durationMs,
                ),
            )
        }
        if (items.length() == 0) return null
        return BuiltSection(
            title = "Because you played $songTitle",
            layout = LAYOUT_SONG_LIST,
            items = items,
        )
    }

    /**
     * "Because you played <artist>": one bounded catalog song search for the
     * most recently played artist from Room history. Results whose artist
     * matches the history artist are preferred; the row is omitted when the
     * search fails or returns no playable song.
     */
    private fun artistSection(
        artist: String,
        raw: String,
    ): BuiltSection? {
        val root =
            try {
                JSONObject(raw)
            } catch (_: Exception) {
                return null
            }
        if (!root.optBoolean("ok", false)) return null
        val results = root.optJSONArray("results") ?: return null
        val target = TrackMatcher.normalized(artist)
        val all = ArrayList<JSONObject>()
        val matching = ArrayList<JSONObject>()
        val seen = HashSet<String>()
        for (i in 0 until results.length()) {
            val obj = results.optJSONObject(i) ?: continue
            val videoId = obj.optString("providerId").trim().ifEmpty { obj.optString("id").trim() }
            val title = obj.optString("title").trim()
            if (!isVideoId(videoId) || title.isEmpty() || !seen.add(videoId)) continue
            val artistNames = parseArtistNames(obj)
            if (all.size >= ARTIST_SONGS_LIMIT && matching.size >= ARTIST_SONGS_LIMIT) break
            if (all.size >= ARTIST_SONGS_LIMIT * 2) break
            val item =
                JSONObject().apply {
                    put("id", videoId)
                    put("kind", "song")
                    put("title", title)
                    val subtitle =
                        artistNames.joinToString(", ").ifEmpty {
                            obj.optString("subtitle").trim()
                        }
                    if (subtitle.isNotEmpty()) put("subtitle", subtitle)
                    put(
                        "artists",
                        JSONArray().apply {
                            artistNames.forEach { name -> put(JSONObject().put("name", name)) }
                        },
                    )
                    obj
                        .optString("album")
                        .trim()
                        .takeIf { it.isNotEmpty() }
                        ?.let { put("album", it) }
                    if (obj.has("durationMs") && !obj.isNull("durationMs")) {
                        val duration = obj.optLong("durationMs")
                        if (duration > 0L) put("durationMs", duration)
                    }
                    put(
                        "artworkUrl",
                        obj
                            .optString("artworkUrl")
                            .trim()
                            .takeIf { it.startsWith("https://", ignoreCase = true) } ?: "",
                    )
                    val sourceUrl =
                        obj
                            .optString("sourceUrl")
                            .trim()
                            .takeIf { it.startsWith("https://", ignoreCase = true) }
                            ?: "https://www.youtube.com/watch?v=$videoId"
                    put("sourceUrl", sourceUrl)
                }
            all.add(item)
            val matches =
                target.isNotEmpty() &&
                    artistNames.any { name ->
                        val normalized = TrackMatcher.normalized(name)
                        normalized.isNotEmpty() &&
                            (
                                normalized == target ||
                                    normalized.contains(target) ||
                                    target.contains(normalized)
                            )
                    }
            if (matches) matching.add(item)
        }
        val chosen = if (matching.isNotEmpty()) matching else all
        if (chosen.isEmpty()) return null
        val items =
            JSONArray().apply {
                chosen.take(ARTIST_SONGS_LIMIT).forEach { put(it) }
            }
        return BuiltSection(
            title = "Because you played $artist",
            layout = LAYOUT_SONG_LIST,
            items = items,
        )
    }

    private fun parseArtistNames(obj: JSONObject): List<String> {
        val names = ArrayList<String>()
        val array = obj.optJSONArray("artists")
        if (array != null) {
            for (i in 0 until array.length()) {
                val value = array.opt(i)
                val name =
                    when (value) {
                        is String -> value.trim()
                        is JSONObject -> value.optString("name").trim()
                        else -> ""
                    }
                if (name.isNotEmpty()) names.add(name)
            }
        }
        return names
    }

    private fun radioItemJson(
        track: MonochromeTrack,
        videoId: String,
        title: String,
        artistNames: List<String>,
        albumTitle: String? = track.albumTitle,
        durationMs: Long? = track.durationMs,
    ): JSONObject =
        JSONObject().apply {
            put("id", videoId)
            put("kind", "song")
            put("title", title)
            put("subtitle", artistNames.joinToString(", "))
            put(
                "artists",
                JSONArray().apply {
                    artistNames.forEach { name -> put(JSONObject().put("name", name)) }
                },
            )
            albumTitle?.takeIf { it.isNotBlank() }?.let { put("album", it) }
            durationMs?.takeIf { it > 0L }?.let { put("durationMs", it) }
            put("artworkUrl", track.artworkUrl ?: "")
            put("sourceUrl", "https://www.youtube.com/watch?v=$videoId")
        }

    private suspend fun persistMapping(
        track: MonochromeTrack,
        videoId: String,
        title: String,
        artist: String,
        score: Double,
        now: Long,
    ) {
        attempt {
            store.upsertMapping(
                TrackMappingEntity(
                    monochromeId = track.monochromeId,
                    videoId = videoId,
                    title = title,
                    artist = artist,
                    isrc = track.isrc,
                    score = score,
                    matchedAtEpochMs = now,
                ),
            )
        }
    }

    /**
     * Cold-start fallback for Played history that predates any verified
     * Monochrome mapping: one bounded watch-queue request for the newest play.
     */
    private fun watchQueueSection(
        track: TrackPlayRow,
        raw: String,
    ): BuiltSection? {
        val array =
            try {
                JSONArray(raw)
            } catch (_: Exception) {
                return null
            }
        val items = JSONArray()
        val seen = HashSet<String>()
        for (i in 0 until array.length()) {
            if (items.length() >= WATCH_QUEUE_LIMIT) break
            val item = array.optJSONObject(i) ?: continue
            val videoId = item.optString("id").trim()
            val title = item.optString("title").trim()
            if (!isVideoId(videoId) || title.isEmpty() || !seen.add(videoId)) continue
            val subtitle = item.optString("subtitle").trim()
            val artistsArray = item.optJSONArray("artists")
            val artists = ArrayList<String>()
            if (artistsArray != null) {
                for (j in 0 until artistsArray.length()) {
                    val name =
                        artistsArray
                            .optJSONObject(j)
                            ?.optString("name")
                            ?.trim()
                            .orEmpty()
                    if (name.isNotEmpty()) artists.add(name)
                }
            }
            val artworkUrl =
                item
                    .optString("artworkUrl")
                    .trim()
                    .takeIf { it.startsWith("https://", ignoreCase = true) } ?: ""
            val sourceUrl =
                item
                    .optString("sourceUrl")
                    .trim()
                    .takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: "https://www.youtube.com/watch?v=$videoId"
            items.put(
                JSONObject().apply {
                    put("id", videoId)
                    put("kind", "song")
                    put("title", title)
                    if (subtitle.isNotEmpty()) put("subtitle", subtitle)
                    put(
                        "artists",
                        JSONArray().apply {
                            artists.forEach { name -> put(JSONObject().put("name", name)) }
                        },
                    )
                    put("artworkUrl", artworkUrl)
                    put("sourceUrl", sourceUrl)
                    if (item.has("durationMs") && !item.isNull("durationMs")) {
                        val duration = item.optLong("durationMs")
                        if (duration > 0L) put("durationMs", duration)
                    }
                },
            )
        }
        if (items.length() == 0) return null
        return BuiltSection(
            title = "Because you played ${track.title}",
            layout = LAYOUT_SONG_LIST,
            items = items,
        )
    }

    /**
     * Album cards carry Monochrome metadata only. Their YouTube Music browse id
     * and track page are resolved later, when the listener opens the album.
     */
    private data class ResolvedMonochromeRelease(
        val album: MonochromeAlbum,
        val match: MatchedAlbum,
        val fromMapping: Boolean,
    )

    private data class HomeReleaseBundles(
        val personalSections: List<BuiltSection>,
        val filteredHomeSections: List<BuiltSection>,
    )

    private suspend fun buildHomeReleaseSections(
        monochromeAlbums: List<MonochromeAlbum>?,
        homeRaw: String?,
        recentArtists: List<String>,
        now: Long,
    ): HomeReleaseBundles {
        val collector = ReleaseCardAccumulator(MAX_EP_SECTION_ITEMS)
        val nonSingleMono =
            monochromeAlbums
                .orEmpty()
                .filter {
                    MonochromeDiscovery.isValidSeed(it.monochromeId) &&
                        it.title.isNotBlank() &&
                        !ReleaseClassifier.isDefiniteSingle(it.releaseType, it.trackCount)
                }.distinctBy { it.monochromeId }
        val monoCandidates =
            HomeReleaseSupport.selectPrioritizedCandidates(
                albums = nonSingleMono,
                maxItems = MAX_HOME_ALBUM_MATCHES,
            )

        val resolvedMono = matchMonochromeReleases(monoCandidates, now)
        classifyMatchedReleases(
            candidates = resolvedMono,
            collector = collector,
            now = now,
            maxInspections = MAX_HOME_ALBUM_INSPECTIONS,
        )

        val homeSections = homeRaw?.let(::parseHomeSections).orEmpty()
        var homeInspections = 0
        val homeArtists = ArrayList<String>()
        val filteredHomeSections =
            buildList {
                for (section in homeSections) {
                    for (j in 0 until section.items.length()) {
                        section.items.optJSONObject(j)?.let { card ->
                            homeArtists.addAll(HomeReleaseSupport.cardArtistNames(card))
                        }
                    }
                    if (section.layout != LAYOUT_ALBUM_ROW) {
                        add(section)
                    } else {
                        val remaining =
                            HomeReleaseSupport.partitionHomeAlbumItems(
                                items = section.items,
                                isEpOrSingleShelf = HomeReleaseSupport.isSingleOrEpSectionTitle(section.title),
                                isCatalogId = ::isCatalogId,
                                passiveLookup = { id -> passiveCachedAlbum(id, now) },
                                inspectAlbum = ::inspectYouTubeAlbum,
                                canInspectMore = { homeInspections < MAX_HOME_ALBUM_INSPECTIONS },
                                onInspectStarted = { homeInspections++ },
                                collector = collector,
                            )
                        if (remaining.length() > 0) {
                            add(
                                section.copy(
                                    title = HomeReleaseSupport.cleanHomeAlbumSectionTitle(section.title),
                                    items = remaining,
                                ),
                            )
                        }
                    }
                }
            }

        if (collector.epItems.length() < TARGET_MIN_EPS && (homeRaw != null || !monochromeAlbums.isNullOrEmpty())) {
            val fallbackQueries =
                HomeReleaseSupport.buildHomeEpFallbackQueries(
                    recentArtists = recentArtists,
                    candidates = monoCandidates,
                    homeCardsArtists = homeArtists,
                    defaultQuery = FALLBACK_EP_SEARCH_QUERY,
                    maxQueries = MAX_HOME_EP_FALLBACK_QUERIES,
                )
            for (query in fallbackQueries) {
                if (collector.epItems.length() >= MAX_EP_SECTION_ITEMS) break
                fillFallbackEpsFromYouTube(
                    query = query,
                    limit = EP_SEARCH_FETCH_LIMIT,
                    collector = collector,
                    now = now,
                    maxInspections = MAX_HOME_EP_FALLBACK_INSPECTIONS,
                    onlyEps = true,
                    allowUntaggedFallback = false,
                )
            }
        }

        val personal =
            buildList {
                if (collector.epItems.length() > 0) {
                    add(
                        BuiltSection(
                            title = RECOMMENDED_EPS_TITLE,
                            layout = LAYOUT_ALBUM_ROW,
                            items = collector.epItems,
                        ),
                    )
                }
                if (collector.albumItems.length() > 0) {
                    add(
                        BuiltSection(
                            title = RECOMMENDED_ALBUMS_TITLE,
                            layout = LAYOUT_ALBUM_ROW,
                            items = collector.albumItems,
                        ),
                    )
                }
            }
        return HomeReleaseBundles(personalSections = personal, filteredHomeSections = filteredHomeSections)
    }

    private suspend fun persistMonochromeAlbum(
        album: MonochromeAlbum,
        title: String,
        now: Long,
    ) {
        attempt {
            store.upsertMonochromeAlbum(
                MonochromeAlbumEntity(
                    monochromeId = album.monochromeId,
                    title = title,
                    artist = album.artistNames.joinToString(", "),
                    artworkUrl =
                        album.artworkUrl?.takeIf {
                            it.startsWith("https://", ignoreCase = true)
                        } ?: "",
                    trackCount = album.trackCount,
                    releaseDate = album.releaseDate,
                    releaseType = album.releaseType,
                    discoveredAtEpochMs = now,
                ),
            )
        }
    }

    private suspend fun matchMonochromeReleases(
        candidates: List<MonochromeAlbum>,
        now: Long,
    ): List<ResolvedMonochromeRelease> {
        if (candidates.isEmpty()) return emptyList()
        val resolvedByMonoId = HashMap<String, ResolvedMonochromeRelease>()
        val unresolved = ArrayList<MonochromeAlbum>()
        for (album in candidates) {
            val existing = attempt { store.albumMappingForMonochromeId(album.monochromeId) }.getOrNull()
            val mappedId = existing?.albumId?.trim().orEmpty()
            if (isCatalogId(mappedId)) {
                resolvedByMonoId[album.monochromeId] =
                    ResolvedMonochromeRelease(
                        album = album,
                        match =
                            MatchedAlbum(
                                albumId = mappedId,
                                title = existing?.title?.takeIf { it.isNotBlank() } ?: album.title,
                                artistNames = album.artistNames,
                                score = existing?.score ?: 1.0,
                                artworkUrl = album.artworkUrl,
                            ),
                        fromMapping = true,
                    )
                continue
            }
            val missKey = HomeReleaseSupport.buildNegativeMatchKey(album.monochromeId)
            val negativeHit = attempt { store.albumCache(missKey) }.getOrNull()
            if (negativeHit != null && negativeHit.expiresAtEpochMs > now) {
                metrics.cacheHits.incrementAndGet()
                continue
            }
            unresolved.add(album)
        }

        if (unresolved.isNotEmpty()) {
            val attempts =
                coroutineScope {
                    val semaphore = Semaphore(RELEASE_MATCH_CONCURRENCY)
                    unresolved
                        .map { album ->
                            async {
                                semaphore.withPermit {
                                    album to attempt { catalog.matchAlbumAttempt(album) }.getOrNull()
                                }
                            }
                        }.awaitAll()
                }
            for ((album, outcome) in attempts) {
                if (outcome == null) continue
                val match = outcome.matched
                val matchedId = match?.albumId?.trim().orEmpty()
                if (match == null) {
                    if (outcome.searchSucceeded) {
                        attempt {
                            store.upsertAlbumCache(
                                AlbumCacheEntity(
                                    albumId = HomeReleaseSupport.buildNegativeMatchKey(album.monochromeId),
                                    payloadJson = HomeReleaseSupport.buildNegativeMatchPayload(now),
                                    fetchedAtEpochMs = now,
                                    expiresAtEpochMs = now + NEGATIVE_MATCH_TTL_MS,
                                ),
                            )
                        }
                    }
                    continue
                }
                if (!isCatalogId(matchedId) ||
                    ReleaseClassifier.isDefiniteSingle(match.releaseType, null)
                ) {
                    continue
                }
                resolvedByMonoId[album.monochromeId] =
                    ResolvedMonochromeRelease(album = album, match = match, fromMapping = false)
            }
        }
        return candidates.mapNotNull { resolvedByMonoId[it.monochromeId] }
    }

    private suspend fun classifyMatchedReleases(
        candidates: List<ResolvedMonochromeRelease>,
        collector: ReleaseCardAccumulator,
        now: Long,
        maxInspections: Int,
    ) {
        var inspections = 0
        for (resolved in candidates) {
            val album = resolved.album
            val match = resolved.match
            val passive = passiveCachedAlbum(match.albumId, now)
            val explicitHint = match.releaseType ?: album.releaseType
            val needsInspection =
                ReleaseClassifier.needsTrackDurationInspection(
                    explicitType = explicitHint,
                    trackCount = album.trackCount,
                    totalDurationMs = passive?.totalDurationMs,
                )
            val inspected =
                if (passive != null) {
                    passive
                } else if (needsInspection) {
                    if (inspections >= maxInspections) continue
                    inspections++
                    inspectYouTubeAlbum(match.albumId) ?: continue
                } else {
                    null
                }
            val kind =
                ReleaseClassifier.classify(
                    explicitType = inspected?.explicitType ?: explicitHint,
                    trackCount = inspected?.trackCount ?: album.trackCount,
                    totalDurationMs = inspected?.totalDurationMs,
                ) ?: continue
            if (kind == ReleaseKind.SINGLE) continue

            if (!resolved.fromMapping) {
                val cleanTitle = album.title.trim()
                persistMonochromeAlbum(album, cleanTitle, now)
                attempt {
                    store.upsertAlbumMapping(
                        AlbumMappingEntity(
                            monochromeId = album.monochromeId,
                            albumId = match.albumId,
                            title = match.title,
                            artist = match.artistNames.joinToString(", "),
                            score = match.score,
                            matchedAtEpochMs = now,
                        ),
                    )
                }
            }
            val card =
                HomeReleaseSupport.releaseCardJson(
                    albumId = match.albumId,
                    title = album.title,
                    artistNames = album.artistNames.ifEmpty { match.artistNames },
                    artworkUrl = album.artworkUrl ?: match.artworkUrl ?: inspected?.artworkUrl,
                    sourceUrl = inspected?.sourceUrl,
                    trackCount = inspected?.trackCount ?: album.trackCount,
                    releaseKind = kind,
                )
            collector.add(kind, card)
        }
    }

    private suspend fun passiveCachedAlbum(
        albumId: String,
        now: Long,
    ): InspectedYouTubeAlbum? {
        val cached = attempt { store.albumCache(albumId) }.getOrNull() ?: return null
        if (cached.expiresAtEpochMs <= now) return null
        return HomeReleaseSupport.parseInspectedAlbum(albumId, cached.payloadJson)
    }

    private suspend fun inspectYouTubeAlbum(albumId: String): InspectedYouTubeAlbum? =
        attempt { loadCachedAlbum(albumId) }
            .getOrNull()
            ?.let { HomeReleaseSupport.parseInspectedAlbum(albumId, it) }

    private suspend fun fillFallbackEpsFromYouTube(
        query: String,
        limit: Int,
        collector: ReleaseCardAccumulator,
        now: Long,
        maxInspections: Int,
        onlyEps: Boolean,
        allowUntaggedFallback: Boolean,
    ): Int {
        val candidates =
            attempt {
                catalog.searchAlbums(query, limit)
            }.getOrNull().orEmpty()
        if (candidates.isEmpty()) return 0
        val valid =
            candidates.filter {
                isCatalogId(it.albumId.trim()) &&
                    !ReleaseClassifier.isDefiniteSingle(it.releaseType, null) &&
                    !collector.containsId(it.albumId.trim())
            }
        val explicitEps = valid.filter { it.releaseType.equals("EP", ignoreCase = true) }
        val pool =
            if (explicitEps.isNotEmpty() || !allowUntaggedFallback) {
                explicitEps
            } else {
                valid.take(MAX_UNTAGGED_EP_PROBES)
            }
        var inspections = 0
        for (candidate in pool) {
            if (collector.epItems.length() >= collector.maxEpItems || inspections >= maxInspections) break
            val albumId = candidate.albumId.trim()
            val inspected =
                passiveCachedAlbum(albumId, now) ?: run {
                    inspections++
                    inspectYouTubeAlbum(albumId)
                } ?: continue
            val kind =
                ReleaseClassifier.classify(
                    explicitType = inspected.explicitType ?: candidate.releaseType,
                    trackCount = inspected.trackCount,
                    totalDurationMs = inspected.totalDurationMs,
                ) ?: continue
            if (kind == ReleaseKind.EP || (!onlyEps && kind == ReleaseKind.ALBUM)) {
                collector.add(
                    kind,
                    HomeReleaseSupport.releaseCardJson(
                        albumId = albumId,
                        title = candidate.title,
                        artistNames = candidate.artistNames.ifEmpty { inspected.artistNames },
                        artworkUrl = candidate.artworkUrl ?: inspected.artworkUrl,
                        sourceUrl = inspected.sourceUrl,
                        trackCount = inspected.trackCount,
                        releaseKind = kind,
                    ),
                )
            }
        }
        return candidates.size
    }

    /**
     * Home mood tabs (Sad, Romance, Focus, ...) are populated from one bounded
     * Monochrome `/catalog/search?q=<query>&limit=<n>` request:
     * - `tracks` become the tab's songs after each Monochrome track is matched
     *   to a verified YouTube Music video id. Already-verified Room mappings
     *   cost no network; at most [MAX_MOOD_MATCHES] new catalog match searches
     *   run per load, and unmatched songs are dropped instead of shown
     *   unplayable.
     * - `releases` stay metadata-only album cards; no album track page, catalog
     *   album match, or stream is resolved while rendering the tab. Tracks and
     *   topResults inside the releases are never preloaded.
     * The built envelope is persisted per query in Room, so revisiting a mood
     * within [MOOD_FEED_TTL_MS] renders with zero network requests.
     */
    suspend fun searchMoodFeedJson(
        query: String,
        limit: Int = MonochromeDiscovery.DEFAULT_CATALOG_SEARCH_LIMIT,
        forceRefresh: Boolean = false,
    ): String =
        if (useMonochromeDiscovery) {
            searchMonochromeMoodFeedJson(query, limit, forceRefresh)
        } else {
            searchYouTubeMoodFeedJson(query, limit, forceRefresh)
        }

    private suspend fun searchYouTubeMoodFeedJson(
        query: String,
        limit: Int,
        forceRefresh: Boolean,
    ): String =
        withContext(Dispatchers.IO) {
            val clean = query.trim()
            if (clean.isEmpty() || clean.length > MonochromeDiscovery.MAX_QUERY_LENGTH) {
                return@withContext envelopeSections(emptyList())
            }
            val boundedLimit = limit.coerceIn(1, MonochromeDiscovery.MAX_LIMIT)
            val cacheKey = youtubeMoodCacheKey(clean)
            if (!forceRefresh) {
                val cached = attempt { store.albumCache(cacheKey) }.getOrNull()
                if (cached != null && cached.expiresAtEpochMs > clock()) {
                    metrics.cacheHits.incrementAndGet()
                    return@withContext cached.payloadJson
                }
            }
            coalesce("ytmmood:$clean:$boundedLimit") {
                if (!forceRefresh) {
                    val latest = attempt { store.albumCache(cacheKey) }.getOrNull()
                    if (latest != null && latest.expiresAtEpochMs > clock()) {
                        metrics.cacheHits.incrementAndGet()
                        return@coalesce latest.payloadJson
                    }
                }
                val raw = attempt { catalog.searchJson(clean, boundedLimit) }.getOrNull()
                val sections = raw?.let(::parseYouTubeMoodSections).orEmpty()
                if (sections.isEmpty()) {
                    val previous = attempt { store.albumCache(cacheKey) }.getOrNull()
                    return@coalesce previous?.payloadJson ?: envelopeSections(emptyList())
                }
                val now = clock()
                val expiresAtEpochMs = now + MOOD_FEED_TTL_MS
                val envelope = envelopeSections(sections = sections, expiresAtEpochMs = expiresAtEpochMs)
                attempt {
                    store.upsertAlbumCache(
                        AlbumCacheEntity(
                            albumId = cacheKey,
                            payloadJson = envelope,
                            fetchedAtEpochMs = now,
                            expiresAtEpochMs = expiresAtEpochMs,
                        ),
                    )
                }
                envelope
            }
        }

    private fun parseYouTubeMoodSections(raw: String): List<BuiltSection> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (!root.optBoolean("ok", false)) return emptyList()
        val songs = collectMoodSongs(root.optJSONArray("results"))
        val (eps, albums) = collectMoodReleases(root.optJSONArray("albums"))
        return buildList {
            if (songs.length() > 0) {
                add(BuiltSection(MOOD_SONGS_SECTION_TITLE, LAYOUT_SONG_LIST, songs))
            }
            if (eps.length() > 0) {
                add(BuiltSection(MOOD_EPS_SECTION_TITLE, LAYOUT_ALBUM_ROW, eps))
            }
            if (albums.length() > 0) {
                add(BuiltSection(MOOD_ALBUMS_SECTION_TITLE, LAYOUT_ALBUM_ROW, albums))
            }
        }
    }

    private fun collectMoodSongs(results: JSONArray?): JSONArray {
        val songs = JSONArray()
        if (results == null) return songs
        val seenSongs = HashSet<String>()
        for (i in 0 until results.length()) {
            if (songs.length() >= MAX_MOOD_SONG_ITEMS) break
            val card = results.optJSONObject(i)?.let(::artistTrackToSongCard) ?: continue
            val id = card.optString("id")
            if (seenSongs.add(id)) songs.put(card)
        }
        return songs
    }

    private fun collectMoodReleases(rawAlbums: JSONArray?): Pair<JSONArray, JSONArray> {
        val eps = JSONArray()
        val albums = JSONArray()
        if (rawAlbums == null) return eps to albums
        val seenAlbums = HashSet<String>()
        for (i in 0 until rawAlbums.length()) {
            val obj = rawAlbums.optJSONObject(i) ?: continue
            val card = artistAlbumToCard(obj) ?: continue
            val id = card.optString("id")
            if (!seenAlbums.add(id)) continue
            val isEp = card.optString("releaseType").equals("EP", ignoreCase = true)
            if (isEp && eps.length() < MAX_EP_SECTION_ITEMS) {
                eps.put(card)
            } else if (albums.length() < MAX_MOOD_ALBUM_ITEMS) {
                albums.put(card)
            }
        }
        return eps to albums
    }

    private fun youtubeMoodCacheKey(query: String): String = "mood:ytm:v2:" + query.trim().lowercase()

    private suspend fun searchMonochromeMoodFeedJson(
        query: String,
        limit: Int = MonochromeDiscovery.DEFAULT_CATALOG_SEARCH_LIMIT,
        forceRefresh: Boolean = false,
    ): String =
        withContext(Dispatchers.IO) {
            val clean = query.trim()
            if (clean.isEmpty() || clean.length > MonochromeDiscovery.MAX_QUERY_LENGTH) {
                return@withContext envelopeSections(emptyList())
            }
            val boundedLimit = limit.coerceIn(1, MonochromeDiscovery.MAX_LIMIT)
            val cacheKey = moodCacheKey(clean)
            if (!forceRefresh) {
                val cached = attempt { store.albumCache(cacheKey) }.getOrNull()
                if (cached != null && cached.expiresAtEpochMs > clock()) {
                    metrics.cacheHits.incrementAndGet()
                    return@withContext cached.payloadJson
                }
            }
            coalesce("moodfeed:$clean:$boundedLimit") {
                // Another concurrent load may have persisted a fresh envelope
                // before this job entered the shared block.
                if (!forceRefresh) {
                    val latest = attempt { store.albumCache(cacheKey) }.getOrNull()
                    if (latest != null && latest.expiresAtEpochMs > clock()) {
                        metrics.cacheHits.incrementAndGet()
                        return@coalesce latest.payloadJson
                    }
                }
                val result =
                    attempt {
                        monochrome.catalogSearchResult(clean, boundedLimit)
                    }.getOrNull()
                if (result == null || (result.tracks.isEmpty() && result.albums.isEmpty())) {
                    // Failed or empty search: keep the previous payload (even as
                    // stale data) instead of blanking the tab, and never cache an
                    // empty generation.
                    val previous = attempt { store.albumCache(cacheKey) }.getOrNull()
                    return@coalesce previous?.payloadJson ?: envelopeSections(emptyList())
                }
                val now = clock()
                val songSection = buildMoodSongSection(result.tracks, now)
                val releaseSections =
                    buildMoodReleaseSections(
                        query = clean,
                        albums = result.albums,
                        now = now,
                        limit = boundedLimit,
                    )
                val expiresAtEpochMs = now + MOOD_FEED_TTL_MS
                val envelope =
                    envelopeSections(
                        sections = listOfNotNull(songSection) + releaseSections,
                        expiresAtEpochMs = expiresAtEpochMs,
                    )
                // If tracks were returned but none could be matched (e.g., transient
                // InnerTube failure), do not lock a song-less tab into the 24h cache.
                if (result.tracks.isNotEmpty() && songSection == null) {
                    val previous = attempt { store.albumCache(cacheKey) }.getOrNull()
                    return@coalesce previous?.payloadJson ?: envelope
                }
                attempt {
                    store.upsertAlbumCache(
                        AlbumCacheEntity(
                            albumId = cacheKey,
                            payloadJson = envelope,
                            fetchedAtEpochMs = now,
                            expiresAtEpochMs = expiresAtEpochMs,
                        ),
                    )
                }
                envelope
            }
        }

    /** Mood feed payloads are cached in Room under this key for [MOOD_FEED_TTL_MS]. */
    internal fun moodCacheKey(query: String): String = "mood:v6:" + query.trim().lowercase()

    /**
     * Separates mood tab releases into verified YouTube Music [MOOD_EPS_SECTION_TITLE]
     * (above, up to [MAX_EP_SECTION_ITEMS]) and [MOOD_ALBUMS_SECTION_TITLE] (below),
     * dropping Singles and unmatchable Monochrome releases while caching inspected album
     * pages in Room.
     */
    private suspend fun buildMoodReleaseSections(
        query: String,
        albums: List<MonochromeAlbum>,
        now: Long,
        limit: Int,
    ): List<BuiltSection> {
        val maxItems = limit.coerceIn(1, MAX_MOOD_ALBUM_ITEMS)
        val validMonochrome =
            albums
                .filter {
                    MonochromeDiscovery.isValidSeed(it.monochromeId) && it.title.isNotBlank()
                }.distinctBy { it.monochromeId }
        val nonSingles =
            HomeReleaseSupport.selectPrioritizedCandidates(
                albums =
                    validMonochrome.filterNot {
                        ReleaseClassifier.isDefiniteSingle(it.releaseType, it.trackCount)
                    },
                maxItems = maxItems,
            )

        val collector = ReleaseCardAccumulator(MAX_EP_SECTION_ITEMS)
        val resolvedMono = matchMonochromeReleases(nonSingles, now)
        classifyMatchedReleases(
            candidates = resolvedMono,
            collector = collector,
            now = now,
            maxInspections = MAX_MOOD_EP_INSPECTIONS,
        )

        val targetAlbumCount =
            if (validMonochrome.isNotEmpty()) {
                validMonochrome.size.coerceAtMost(maxItems)
            } else {
                maxItems
            }
        var categorySearchAttempted = false
        var ytReachable = resolvedMono.isNotEmpty()
        if (collector.albumItems.length() < targetAlbumCount || collector.epItems.length() < TARGET_MIN_EPS) {
            categorySearchAttempted = true
            val categoryAlbums =
                attempt {
                    catalog.searchAlbums(query, EP_SEARCH_FETCH_LIMIT)
                }.getOrNull().orEmpty()
            if (categoryAlbums.isNotEmpty()) ytReachable = true
            HomeReleaseSupport.collectMoodCategoryFallback(
                candidates = categoryAlbums.shuffled(random),
                targetAlbumCount = targetAlbumCount,
                maxEpInspections = MAX_MOOD_EP_INSPECTIONS,
                isCatalogId = ::isCatalogId,
                passiveLookup = { id -> passiveCachedAlbum(id, now) },
                inspectAlbum = ::inspectYouTubeAlbum,
                collector = collector,
            )
        }

        if (collector.epItems.length() < TARGET_MIN_EPS && (ytReachable || !categorySearchAttempted)) {
            val epQuery = HomeReleaseSupport.moodEpQuery(query)
            if (!epQuery.equals(query, ignoreCase = true)) {
                fillFallbackEpsFromYouTube(
                    query = epQuery,
                    limit = EP_SEARCH_FETCH_LIMIT,
                    collector = collector,
                    now = now,
                    maxInspections = MAX_MOOD_EP_INSPECTIONS,
                    onlyEps = true,
                    allowUntaggedFallback = true,
                )
            }
        }

        return buildList {
            if (collector.epItems.length() > 0) {
                add(
                    BuiltSection(
                        title = MOOD_EPS_SECTION_TITLE,
                        layout = LAYOUT_ALBUM_ROW,
                        items = collector.epItems,
                    ),
                )
            }
            if (collector.albumItems.length() > 0) {
                add(
                    BuiltSection(
                        title = MOOD_ALBUMS_SECTION_TITLE,
                        layout = LAYOUT_ALBUM_ROW,
                        items = collector.albumItems,
                    ),
                )
            }
        }
    }

    /**
     * Matches the mood search's songs to verified YouTube Music video ids, in
     * search-relevance order. Room mappings answer first for free, new tracks
     * run through the bounded confidence matcher with a small per-load budget.
     */
    private suspend fun buildMoodSongSection(
        tracks: List<MonochromeTrack>,
        now: Long,
    ): BuiltSection? {
        if (tracks.isEmpty()) return null
        val resolved = LinkedHashMap<String, CatalogCandidate>()
        val monochromeById = HashMap<String, MonochromeTrack>()
        val unresolved = ArrayList<MonochromeTrack>()
        for (track in tracks) {
            if (!MonochromeDiscovery.isValidSeed(track.monochromeId)) continue
            monochromeById[track.monochromeId] = track
            val mapping = attempt { store.mappingForMonochromeId(track.monochromeId) }.getOrNull()
            val videoId = mapping?.videoId?.trim().orEmpty()
            if (isVideoId(videoId)) {
                resolved[track.monochromeId] =
                    CatalogCandidate(
                        videoId = videoId,
                        title = mapping?.title?.takeIf { it.isNotBlank() } ?: track.title,
                        artistNames = track.artistNames,
                        albumTitle = track.albumTitle,
                        durationMs = track.durationMs,
                    )
            } else {
                unresolved.add(track)
            }
        }
        if (unresolved.isNotEmpty()) {
            val matches =
                coroutineScope {
                    val semaphore = Semaphore(MOOD_MATCH_CONCURRENCY)
                    unresolved
                        .take(MAX_MOOD_MATCHES)
                        .map { track ->
                            async {
                                semaphore.withPermit {
                                    attempt { catalog.matchTrack(track) }.getOrNull()
                                }
                            }
                        }.awaitAll()
                        .filterNotNull()
                }
            for (match in matches) {
                val videoId = match.candidate.videoId.trim()
                if (!isVideoId(videoId)) continue
                persistMapping(
                    track = match.monochrome,
                    videoId = videoId,
                    title = match.candidate.title,
                    artist = match.candidate.artistNames.joinToString(", "),
                    score = match.score,
                    now = now,
                )
                resolved[match.monochrome.monochromeId] = match.candidate
            }
        }
        val items = JSONArray()
        val seenVideoIds = HashSet<String>()
        for (track in tracks) {
            if (items.length() >= MAX_MOOD_SONG_ITEMS) break
            val candidate = resolved[track.monochromeId] ?: continue
            if (!seenVideoIds.add(candidate.videoId)) continue
            items.put(
                radioItemJson(
                    track = monochromeById[track.monochromeId] ?: track,
                    videoId = candidate.videoId,
                    title = candidate.title,
                    artistNames = candidate.artistNames.ifEmpty { track.artistNames },
                    albumTitle = candidate.albumTitle ?: track.albumTitle,
                    durationMs = candidate.durationMs ?: track.durationMs,
                ),
            )
        }
        if (items.length() == 0) return null
        return BuiltSection(
            title = MOOD_SONGS_SECTION_TITLE,
            layout = LAYOUT_SONG_LIST,
            items = items,
        )
    }

    // Lazy album resolution and cache

    suspend fun getArtistJson(artistId: String): String = artistSupport.getArtistJson(artistId)

    suspend fun searchJson(
        query: String,
        limit: Int,
    ): String = searchSupport.searchJson(query, limit)

    suspend fun getArtistAlbumsJson(
        artistId: String,
        limit: Int,
        browseId: String?,
        params: String?,
        section: String,
    ): String = artistSupport.getArtistAlbumsJson(artistId, limit, browseId, params, section)

    /**
     * Serves a YouTube Music album page from Room or InnerTube. A Monochrome
     * `x:` album id is mapped to its YouTube Music browse id on first open,
     * using one album search, then cached. Concurrent opens coalesce.
     */
    suspend fun getAlbumJson(albumId: String): String =
        withContext(Dispatchers.IO) {
            val clean = albumId.trim()
            if (clean.isEmpty() ||
                clean.length > MAX_ALBUM_ID_LENGTH ||
                clean.any { it.code <= 0x20 || it.code == 0x7F || it in "/\\?#" }
            ) {
                throw CatalogUnavailableException("Invalid album id.")
            }
            if (MonochromeDiscovery.isValidSeed(clean)) {
                coalesce("album:mono:$clean") { resolveMonochromeAlbum(clean) }
            } else {
                loadCachedAlbum(clean)
            }
        }

    private data class ReleaseTrackMatch(
        val track: MonochromeTrack,
        val videoId: String,
        val title: String,
        val artistNames: List<String>,
        val durationMs: Long?,
        val artworkUrl: String?,
    )

    private suspend fun resolveMonochromeAlbum(monochromeId: String): String {
        val existing = attempt { store.albumMappingForMonochromeId(monochromeId) }.getOrNull()
        val mappedAlbumId = existing?.albumId?.trim().orEmpty()
        if (mappedAlbumId.isNotEmpty() && !MonochromeDiscovery.isValidSeed(mappedAlbumId)) {
            return loadCachedAlbum(mappedAlbumId)
        }
        val stored =
            attempt { store.monochromeAlbum(monochromeId) }.getOrNull()
                ?: throw CatalogUnavailableException("Unknown Monochrome album.")
        val fallbackKey = fallbackAlbumCacheKey(monochromeId)
        val cachedFallback = attempt { store.albumCache(fallbackKey) }.getOrNull()
        if (cachedFallback != null && cachedFallback.expiresAtEpochMs > clock()) {
            metrics.cacheHits.incrementAndGet()
            return cachedFallback.payloadJson
        }

        val match =
            attempt {
                catalog.matchAlbum(
                    MonochromeAlbum(
                        monochromeId = monochromeId,
                        title = stored.title,
                        artistNames =
                            stored.artist
                                .split(',')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() },
                        artworkUrl = stored.artworkUrl.takeIf { it.isNotBlank() },
                        trackCount = stored.trackCount,
                        releaseDate = stored.releaseDate,
                        releaseType = stored.releaseType,
                    ),
                )
            }.getOrNull()
        if (match != null) {
            val albumId = match.albumId.trim()
            if (albumId.isNotEmpty() && !MonochromeDiscovery.isValidSeed(albumId)) {
                val now = clock()
                attempt {
                    store.upsertAlbumMapping(
                        AlbumMappingEntity(
                            monochromeId = monochromeId,
                            albumId = albumId,
                            title = match.title,
                            artist = match.artistNames.joinToString(", "),
                            score = match.score,
                            matchedAtEpochMs = now,
                        ),
                    )
                }
                return loadCachedAlbum(albumId)
            }
        }

        // No confident YouTube Music album match (common for Monochrome
        // compilations or alternate editions). On explicit open only, fetch the
        // release contents from Monochrome and resolve each song to a playable
        // YouTube Music video id with the existing confidence matcher.
        val release = attempt { monochrome.release(monochromeId) }.getOrNull()
        val fallbackPayload = release?.let { buildReleaseAlbumJson(stored, it) }
        if (fallbackPayload != null) {
            val cacheNow = clock()
            attempt {
                store.upsertAlbumCache(
                    AlbumCacheEntity(
                        albumId = fallbackKey,
                        payloadJson = fallbackPayload,
                        fetchedAtEpochMs = cacheNow,
                        expiresAtEpochMs = cacheNow + ALBUM_CACHE_TTL_MS,
                    ),
                )
            }
            return fallbackPayload
        }
        cachedFallback?.payloadJson?.let { return it }
        throw CatalogUnavailableException("No playable YouTube Music songs found for this album.")
    }

    private fun fallbackAlbumCacheKey(monochromeId: String): String = "monoalbum:" + monochromeId.removePrefix("x:")

    private suspend fun buildReleaseAlbumJson(
        stored: MonochromeAlbumEntity,
        release: MonochromeRelease,
    ): String? {
        val albumTitle = release.title.trim().ifBlank { stored.title.trim() }
        if (albumTitle.isEmpty()) return null
        val albumArtists =
            release.artistNames.ifEmpty {
                stored.artist
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }
        val releaseTracks = release.tracks.take(MAX_MONOCHROME_ALBUM_TRACKS)
        if (releaseTracks.isEmpty()) return null
        val resolved = resolveReleaseTracks(releaseTracks)
        if (resolved.isEmpty()) return null
        val artwork =
            release.artworkUrl?.takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: stored.artworkUrl.takeIf { it.startsWith("https://", ignoreCase = true) }
        val tracks = JSONArray()
        for (matched in resolved) {
            if (!isVideoId(matched.videoId)) continue
            val title = matched.title.trim().ifBlank { matched.track.title.trim() }
            if (title.isEmpty()) continue
            // The Monochrome release carries the album's own artist credit;
            // prefer it over a YouTube search result whose artist field can be
            // a view-count subtitle for video-only matches.
            val artists =
                matched.track.artistNames
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .ifEmpty { matched.artistNames.map { it.trim() }.filter { it.isNotEmpty() } }
            val trackArtwork =
                matched.artworkUrl?.takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: artwork
            tracks.put(
                JSONObject().apply {
                    put("providerId", matched.videoId)
                    put("title", title)
                    put(
                        "artists",
                        JSONArray().apply {
                            artists.forEach { name -> put(JSONObject().put("name", name)) }
                        },
                    )
                    put("album", albumTitle)
                    matched.durationMs?.takeIf { it > 0L }?.let { put("durationMs", it) }
                    trackArtwork?.let { put("artworkUrl", it) }
                    put("sourceUrl", "https://www.youtube.com/watch?v=${matched.videoId}")
                    put("position", tracks.length())
                    put("playability", "PLAYABLE")
                },
            )
        }
        if (tracks.length() == 0) return null
        val year =
            (release.releaseDate ?: stored.releaseDate)
                ?.take(4)
                ?.takeIf { it.length == 4 && it.all(Char::isDigit) }
        val type =
            release.releaseType?.takeIf { it.isNotBlank() }
                ?: stored.releaseType?.takeIf { it.isNotBlank() }
        return JSONObject()
            .apply {
                put("ok", true)
                put("provider", "ytmusic")
                put("elapsedMs", 0)
                put("normalizationMs", 0)
                put(
                    "album",
                    JSONObject().apply {
                        put("albumId", release.monochromeId)
                        put("title", albumTitle)
                        type?.let { put("type", it) }
                        year?.let { put("year", it) }
                        put(
                            "artists",
                            JSONArray().apply {
                                albumArtists.forEach { name -> put(JSONObject().put("name", name)) }
                            },
                        )
                        artwork?.let { put("artworkUrl", it) }
                        put("trackCount", tracks.length())
                        put("tracks", tracks)
                    },
                )
            }.toString()
    }

    private suspend fun resolveReleaseTracks(tracks: List<MonochromeTrack>): List<ReleaseTrackMatch> =
        coroutineScope {
            val semaphore = Semaphore(RELEASE_MATCH_CONCURRENCY)
            tracks
                .map { track ->
                    async(Dispatchers.IO) {
                        val mapping = attempt { store.mappingForMonochromeId(track.monochromeId) }.getOrNull()
                        val mappedVideoId = mapping?.videoId?.trim().orEmpty()
                        if (isVideoId(mappedVideoId)) {
                            return@async ReleaseTrackMatch(
                                track = track,
                                videoId = mappedVideoId,
                                title = mapping?.title?.takeIf { it.isNotBlank() } ?: track.title,
                                artistNames = track.artistNames,
                                durationMs = track.durationMs,
                                artworkUrl = track.artworkUrl,
                            )
                        }
                        semaphore.withPermit {
                            val match = attempt { catalog.matchTrack(track) }.getOrNull()
                            val candidate = match?.candidate
                            val videoId = candidate?.videoId?.trim().orEmpty()
                            if (match != null && candidate != null && isVideoId(videoId)) {
                                persistMapping(
                                    track = track,
                                    videoId = videoId,
                                    title = candidate.title,
                                    artist = candidate.artistNames.joinToString(", "),
                                    score = match.score,
                                    now = clock(),
                                )
                                ReleaseTrackMatch(
                                    track = track,
                                    videoId = videoId,
                                    title = candidate.title,
                                    artistNames = candidate.artistNames.ifEmpty { track.artistNames },
                                    durationMs = candidate.durationMs ?: track.durationMs,
                                    artworkUrl = track.artworkUrl,
                                )
                            } else {
                                null
                            }
                        }
                    }
                }.awaitAll()
                .filterNotNull()
        }

    private suspend fun loadCachedAlbum(albumId: String): String =
        coalesce("album:ytm:$albumId") { loadCachedAlbumInternal(albumId) }

    private suspend fun loadCachedAlbumInternal(albumId: String): String {
        val now = clock()
        val cached = attempt { store.albumCache(albumId) }.getOrNull()
        if (cached != null && cached.expiresAtEpochMs > now) {
            metrics.cacheHits.incrementAndGet()
            return cached.payloadJson
        }
        val fetched =
            try {
                catalog.albumJson(albumId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                // Keep showing stale album metadata when a refresh fails.
                cached?.payloadJson?.let { return it }
                throw error
            }
        attempt {
            store.upsertAlbumCache(
                AlbumCacheEntity(
                    albumId = albumId,
                    payloadJson = fetched,
                    fetchedAtEpochMs = now,
                    expiresAtEpochMs = now + ALBUM_CACHE_TTL_MS,
                ),
            )
        }
        return fetched
    }

    // Deduplication and envelopes

    /**
     * Parses the YouTube Music Home browse envelope into normalized sections.
     * Only valid playable songs and catalog album/playlist cards are kept; the
     * caller still bounds the request and de-duplicates against personal rows.
     */
    private fun parseHomeSections(raw: String): List<BuiltSection> {
        val root =
            try {
                JSONObject(raw)
            } catch (_: Exception) {
                return emptyList()
            }
        if (!root.optBoolean("ok", false)) return emptyList()
        val array = root.optJSONArray("sections") ?: return emptyList()
        val parsed = ArrayList<BuiltSection>()
        for (i in 0 until array.length()) {
            val section = array.optJSONObject(i) ?: continue
            val rawTitle = section.optString("title").trim()
            val layout =
                when (section.optString("layout")) {
                    LAYOUT_SONG_LIST -> LAYOUT_SONG_LIST
                    LAYOUT_SONG_ROW -> LAYOUT_SONG_ROW
                    LAYOUT_ALBUM_ROW -> LAYOUT_ALBUM_ROW
                    LAYOUT_PLAYLIST_ROW -> LAYOUT_PLAYLIST_ROW
                    else -> continue
                }
            if (rawTitle.isEmpty()) continue
            if (!INCLUDE_MUSIC_VIDEOS && isMusicVideoSectionTitle(rawTitle)) continue
            val title = normalizeHomeSectionTitle(rawTitle)
            val source = section.optJSONArray("items") ?: continue
            val items = JSONArray()
            for (j in 0 until source.length()) {
                val item = source.optJSONObject(j) ?: continue
                val id = item.optString("id").trim()
                val itemTitle = item.optString("title").trim()
                if (id.isEmpty() || itemTitle.isEmpty()) continue
                if (!INCLUDE_MUSIC_VIDEOS && isMusicVideoItem(item)) continue
                val kind = item.optString("kind")
                val valid =
                    when (kind) {
                        "song" -> isVideoId(id)
                        "album" ->
                            isCatalogId(id) &&
                                !ReleaseClassifier.isDefiniteSingle(
                                    item.optString("releaseType").trim().takeIf { it.isNotEmpty() },
                                    item.optInt("trackCount").takeIf { it > 0 },
                                )

                        "playlist" -> isCatalogId(id)
                        else -> false
                    }
                if (!valid) continue
                val clean = JSONObject(item.toString())
                val artwork = clean.optString("artworkUrl").trim()
                if (artwork.isNotEmpty() && !artwork.startsWith("https://", ignoreCase = true)) {
                    clean.put("artworkUrl", "")
                }
                val sourceUrl = clean.optString("sourceUrl").trim()
                if (sourceUrl.isNotEmpty() && !sourceUrl.startsWith("https://", ignoreCase = true)) {
                    clean.remove("sourceUrl")
                }
                items.put(clean)
            }
            if (items.length() > 0) {
                parsed.add(BuiltSection(title = title, layout = layout, items = items))
            }
        }
        return parsed
    }

    private fun normalizeHomeSectionTitle(title: String): String =
        if (title.equals("Songs", ignoreCase = true)) MOOD_SONGS_SECTION_TITLE else title

    private fun isMusicVideoSectionTitle(title: String): Boolean {
        val lower = title.trim().lowercase()
        return "music video" in lower ||
            lower == "videos" ||
            lower == "top videos" ||
            lower == "recommended videos" ||
            lower == "trending videos"
    }

    private fun isMusicVideoItem(item: JSONObject): Boolean =
        item.optString("musicVideoType").trim() in MUSIC_VIDEO_TYPES

    private fun dedupeSections(sections: List<BuiltSection>): List<BuiltSection> {
        val seenTitles = HashSet<String>()
        val seenItems = HashSet<String>()
        val result = mutableListOf<BuiltSection>()
        for (section in sections) {
            val titleKey = section.title.trim().lowercase()
            if (titleKey.isEmpty() || !seenTitles.add(titleKey)) continue
            val items = JSONArray()
            for (i in 0 until section.items.length()) {
                val obj = section.items.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val kind = obj.optString("kind")
                if (id.isEmpty() || !seenItems.add("$kind:$id")) continue
                items.put(obj)
            }
            if (items.length() > 0) {
                result.add(section.copy(items = items))
            }
        }
        return result
    }

    private fun envelopeSections(
        sections: List<BuiltSection>,
        expiresAtEpochMs: Long? = null,
    ): String =
        JSONObject()
            .apply {
                put("ok", true)
                put("cacheStatus", CACHE_MISS)
                expiresAtEpochMs?.let { put("expiresAtEpochMs", it) }
                put("sections", JSONArray(sections.map { it.toJson() }))
            }.toString()

    private fun decode(
        payload: String,
        fromCache: Boolean,
        allowLegacy: Boolean = false,
    ): HomeOnlineFeed? =
        try {
            val root = JSONObject(payload)
            val version = root.optInt("version", LEGACY_PAYLOAD_VERSION)
            if (!allowLegacy && version < PAYLOAD_VERSION) {
                null
            } else {
                val rawHome = root.optString("home").takeIf { it.isNotBlank() }
                val rawExplore = root.optString("explore").takeIf { it.isNotBlank() }
                val rawPersonal = root.optString("personal").takeIf { it.isNotBlank() }
                HomeOnlineFeed(
                    homeJson = normalizeCachedEnvelope(rawHome),
                    exploreJson = normalizeCachedEnvelope(rawExplore),
                    personalSectionsJson = normalizeCachedEnvelope(rawPersonal),
                    fromCache = fromCache,
                )
            }
        } catch (_: Exception) {
            null
        }

    private fun normalizeCachedEnvelope(raw: String?): String? {
        if (raw.isNullOrBlank() || useMonochromeDiscovery) return raw
        return try {
            val root = JSONObject(raw)
            val sections = root.optJSONArray("sections") ?: return raw
            val filtered = JSONArray()
            for (i in 0 until sections.length()) {
                val section = sections.optJSONObject(i) ?: continue
                val title = section.optString("title").trim()
                if (title.isEmpty()) continue
                if (!INCLUDE_MUSIC_VIDEOS && isMusicVideoSectionTitle(title)) continue
                val updated = JSONObject(section.toString())
                updated.put("title", normalizeHomeSectionTitle(title))
                filtered.put(updated)
            }
            root.put("sections", filtered)
            root.toString()
        } catch (_: Exception) {
            raw
        }
    }

    private fun relabel(
        feed: HomeOnlineFeed,
        status: String,
        fromCache: Boolean,
    ): HomeOnlineFeed =
        feed.copy(
            homeJson = relabelEnvelope(feed.homeJson, status),
            exploreJson = relabelEnvelope(feed.exploreJson, status),
            personalSectionsJson = relabelEnvelope(feed.personalSectionsJson, status),
            fromCache = fromCache,
        )

    private fun relabelEnvelope(
        envelope: String?,
        status: String,
    ): String? {
        if (envelope.isNullOrBlank()) return envelope
        return try {
            JSONObject(envelope).apply { put("cacheStatus", status) }.toString()
        } catch (_: Exception) {
            envelope
        }
    }

    private fun staleCache(
        feed: HomeOnlineFeed,
        status: String,
    ): HomeOnlineFeed {
        metrics.staleCacheHits.incrementAndGet()
        return relabel(feed, status, fromCache = true)
    }

    private fun failureFeed(): HomeOnlineFeed =
        HomeOnlineFeed(homeJson = null, exploreJson = null, personalSectionsJson = null, fromCache = false)

    // Coalescing, failures, and helpers

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> coalesce(
        key: String,
        block: suspend () -> T,
    ): T {
        val deferred: Deferred<T> =
            jobLock.withLock {
                val existing = jobs[key] as? Deferred<T>
                if (existing != null && !existing.isCompleted) {
                    metrics.singleFlightJoined.incrementAndGet()
                    existing
                } else {
                    if (jobs.size > MAX_TRACKED_JOBS) {
                        jobs.entries.removeAll { it.value.isCompleted }
                    }
                    val created: Deferred<T> = scope.async { block() }
                    jobs[key] = created
                    created
                }
            }
        return deferred.await()
    }

    private data class FailureState(
        val failures: Int,
        val nextAllowedAtMs: Long,
    )

    private fun isCoolingDown(
        fingerprint: String,
        now: Long,
    ): Boolean =
        synchronized(failureLock) {
            val state = failures[fingerprint] ?: return false
            state.nextAllowedAtMs > now
        }

    private fun recordFailure(
        fingerprint: String,
        now: Long,
    ) {
        synchronized(failureLock) {
            val count = (failures[fingerprint]?.failures ?: 0) + 1
            val shift = (count - 1).coerceIn(0, 4)
            val base = (FAILURE_BASE_COOLDOWN_MS shl shift).coerceAtMost(FAILURE_MAX_COOLDOWN_MS)
            val jitter = random.nextLong(0L, base / 4L + 1L)
            val wait = (base + jitter).coerceAtMost(FAILURE_MAX_COOLDOWN_MS)
            failures[fingerprint] = FailureState(count, now + wait)
            metrics.cooldownCount.incrementAndGet()
        }
    }

    private fun clearFailure(fingerprint: String) {
        synchronized(failureLock) {
            failures.remove(fingerprint)
        }
    }

    private fun seedFingerprint(
        seeds: List<SeedRow>,
        recentSong: TrackPlayRow?,
        recentArtist: String?,
    ): String {
        if (seeds.isNotEmpty()) {
            return "m:" + seeds.joinToString(",") { it.monochromeId } +
                "|s:" + recentSong?.videoId.orEmpty()
        }
        if (recentSong == null) return "cold:"
        val artistKey = recentArtist?.lowercase().orEmpty()
        return "cold:${recentSong.videoId}|$artistKey"
    }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }

    private fun isVideoId(value: String): Boolean =
        value.isNotEmpty() && !MonochromeDiscovery.isValidSeed(value) && VIDEO_ID.matches(value)

    private fun isCatalogId(value: String): Boolean =
        value.length in 1..MAX_ALBUM_ID_LENGTH &&
            !MonochromeDiscovery.isValidSeed(value) &&
            value.none { it.code <= 0x20 || it.code == 0x7F || it in "/\\?#" }

    companion object {
        /** How long one generated Home feed is served from Room. */
        const val FEED_TTL_MS = 6L * 60L * 60L * 1000L

        /** How long a lazily resolved YouTube Music album page stays fresh. */
        const val ALBUM_CACHE_TTL_MS = 24L * 60L * 60L * 1000L

        /** Per-fingerprint failure cooldown policy. */
        internal const val FAILURE_BASE_COOLDOWN_MS = 30_000L
        internal const val FAILURE_MAX_COOLDOWN_MS = 15L * 60L * 1000L

        internal const val MAX_RADIO_TRACKS = 12
        internal const val MAX_RADIO_SEARCHES = 6
        private const val YOUTUBE_HOME_LIMIT = 20
        private const val MAX_SEEDS = 5
        private const val HISTORY_LIMIT = 12
        private const val WATCH_QUEUE_LIMIT = 12
        private const val ARTIST_SONGS_LIMIT = 12
        private const val MAX_TRACKED_JOBS = 64
        private const val MAX_ALBUM_ID_LENGTH = 200
        private const val PAYLOAD_VERSION = 9
        private const val LEGACY_PAYLOAD_VERSION = 1
        private const val HOME_DISCOVER_ALBUMS_LIMIT = 20
        private const val MAX_HOME_ALBUM_MATCHES = 12
        private const val MAX_HOME_ALBUM_INSPECTIONS = 8
        private const val MAX_EP_SECTION_ITEMS = 5
        private const val TARGET_MIN_EPS = 4
        private const val MAX_HOME_EP_FALLBACK_INSPECTIONS = 8
        private const val MAX_HOME_EP_FALLBACK_QUERIES = 5
        private const val MAX_MOOD_EP_INSPECTIONS = 8
        private const val MAX_UNTAGGED_EP_PROBES = 3
        private const val FALLBACK_EP_SEARCH_QUERY = "new music releases"
        private const val EP_SEARCH_FETCH_LIMIT = 20
        private const val NEGATIVE_MATCH_TTL_MS = 24L * 60L * 60L * 1000L
        private const val MAX_FALLBACK_ALBUM_SEEDS = 2
        private const val FALLBACK_ALBUM_SEED_QUERY = "top albums"
        private const val CATALOG_SEED_LOOKUP_LIMIT = 12
        private const val MAX_MONOCHROME_ALBUM_TRACKS = 12
        private const val RELEASE_MATCH_CONCURRENCY = 2
        private const val CACHE_MISS = "MISS"
        private const val CACHE_FRESH = "FRESH"
        private const val CACHE_STALE = "STALE"
        private const val CACHE_COOLDOWN_STALE = "COOLDOWN_STALE"
        private const val LAYOUT_SONG_LIST = "song_list"
        private const val LAYOUT_SONG_ROW = "song_row"
        private const val LAYOUT_ALBUM_ROW = "album_row"
        private const val LAYOUT_PLAYLIST_ROW = "playlist_row"
        internal const val MOOD_SONGS_SECTION_TITLE = "Songs Mixes"
        internal const val MOOD_EPS_SECTION_TITLE = "EP's"
        internal const val MOOD_ALBUMS_SECTION_TITLE = "Albums"
        private const val INCLUDE_MUSIC_VIDEOS = false
        private val MUSIC_VIDEO_TYPES = setOf("MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC")

        /** How long one built Home mood tab feed is served from Room. */
        const val MOOD_FEED_TTL_MS = 24L * 60L * 60L * 1000L

        /** Budget of new InnerTube match searches per mood feed build. */
        internal const val MAX_MOOD_MATCHES = 25
        internal const val MAX_MOOD_ALBUM_ITEMS = 12
        private const val MOOD_MATCH_CONCURRENCY = 4
        internal const val MAX_MOOD_SONG_ITEMS = 30
        private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{6,32}$")

        // Personalized taste-driven feed budget and caches.
        internal const val MAX_TASTE_REQUESTS = 6
        internal const val MAX_TASTE_RADIO_SEEDS = 2
        internal const val MAX_TASTE_ARTIST_CALLS = 2
        private const val TASTE_REQUEST_CONCURRENCY = 3
        private const val TASTE_SECTION_MAX_ITEMS = 10
        private const val MORE_FROM_ARTIST_MAX_ITEMS = 18
        private const val CATEGORY_BROWSE_LIMIT = 20
        private const val MIN_TASTE_SECTIONS_BEFORE_BACKFILL = 2
        private const val TASTE_TOP_ARTISTS_LIMIT = 8
        private const val MAX_BASE_RANK_INDEX = 9
        private const val TIE_ARTIST = 0
        private const val TIE_RADIO = 1
        private const val TIE_ALBUM = 2
        private const val TIE_CATEGORY = 3
        private const val ARTIST_FALLBACK_RADIO_WEIGHT_FACTOR = 0.85
        private const val TASTE_HISTORY_WINDOW_MS = 30L * 24L * 60L * 60L * 1000L
        internal const val TASTE_RADIO_CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        internal const val TASTE_ARTIST_CACHE_TTL_MS = 3L * 60L * 60L * 1000L
        internal const val TASTE_CATEGORY_CACHE_TTL_MS = 6L * 60L * 60L * 1000L
        private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{10,}$")
        private val ARTIST_RELEASE_KEYS = listOf("albums", "eps")

        private fun defaultDependencies(context: Context): Dependencies {
            val http = BackendHttp()
            val catalog = InnerTubeCatalog(http)
            return Dependencies(
                store =
                    RoomHomeFeedStore(
                        ListeningHistoryDatabase.getInstance(context).listeningHistoryDao(),
                    ),
                monochrome = MonochromeDiscovery(http),
                catalog = catalog,
                metrics = http.metrics,
            )
        }
    }
}
