package com.greenbugx.ansimuz.taste

import com.greenbugx.ansimuz.core.network.BackendHttpException
import com.greenbugx.ansimuz.music.catalog.CatalogUnavailableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Raised when the picker remote reports rate limiting; retry waits for [retryAfterMs]. */
class TastePickerRateLimitedException(
    val retryAfterMs: Long,
    cause: Throwable? = null,
) : RuntimeException("Taste picker is temporarily rate limited.", cause)

/** Quiet, user-safe outcome states for the debounced artist search. */
sealed interface ArtistSearchState {
    data object Idle : ArtistSearchState

    data object Loading : ArtistSearchState

    data class Results(
        val artists: List<TasteArtistOption>,
    ) : ArtistSearchState

    data class CoolingDown(
        val retryAfterMs: Long,
    ) : ArtistSearchState

    data class Unavailable(
        val message: String? = null,
    ) : ArtistSearchState
}

/** Source seam for the debounced search controller. */
fun interface TasteArtistSearchSource {
    suspend fun searchArtists(query: String): ArtistSearchState
}

/**
 * Local-first picker category/artist data source with a Room cache (7 days for
 * categories, 24 hours for artist suggestions), an in-memory session cache,
 * single-flight coalescing, bundled fallbacks, and rate-limit cooldown for
 * artist search. No bundled fallback is written to Room.
 */
class TastePickerRepository(
    private val dataSource: TastePickerDataSource,
    private val store: TasteStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : TasteArtistSearchSource {
    @Volatile
    private var sessionCatalog: TastePickerCatalog? = null

    @Volatile
    private var sessionArtists: List<TasteArtistOption>? = null

    private val searchCacheLock = Any()
    private val searchCache = LinkedHashMap<String, List<TasteArtistOption>>()

    private val cooldownLock = Any()
    private var cooldownUntilMs = 0L

    private val jobsLock = Mutex()
    private val jobs = HashMap<String, Deferred<Any?>>()

    suspend fun catalog(forceRefresh: Boolean = false): TastePickerCatalog {
        if (!forceRefresh) {
            sessionCatalog?.let { return it }
            readCachedCatalog()?.let {
                sessionCatalog = it
                return it
            }
        }
        val fetched =
            try {
                coalesce("taste-picker:catalog") { fetchCatalog() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }
        if (fetched != null) {
            sessionCatalog = fetched
            return fetched
        }
        return readCachedCatalog() ?: TastePickerFallback.catalog()
    }

    suspend fun artistSuggestions(forceRefresh: Boolean = false): List<TasteArtistOption> {
        if (!forceRefresh) {
            sessionArtists?.let { return it }
            readCachedArtists()?.let {
                sessionArtists = it
                return it
            }
        }
        val fetched =
            try {
                coalesce("taste-picker:artists") { fetchArtistSuggestions() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }
        if (!fetched.isNullOrEmpty()) {
            sessionArtists = fetched
            return fetched
        }
        return readCachedArtists() ?: TastePickerFallback.artists()
    }

    override suspend fun searchArtists(query: String): ArtistSearchState {
        val clean = query.trim().replace(WHITESPACE, " ")
        if (clean.length < MIN_ARTIST_QUERY_LENGTH) return ArtistSearchState.Idle
        val key = clean.lowercase()
        val remainingCooldown = cooldownRemainingMs()
        if (remainingCooldown > 0L) return ArtistSearchState.CoolingDown(remainingCooldown)
        synchronized(searchCacheLock) {
            searchCache[key]?.let { return ArtistSearchState.Results(it) }
        }
        return try {
            val raw = dataSource.searchArtistsJson(clean.take(MAX_SEARCH_QUERY_LENGTH), SEARCH_LIMIT)
            val artists = parseArtists(raw)
            synchronized(searchCacheLock) {
                if (searchCache.size >= MAX_SEARCH_CACHE_ENTRIES) {
                    searchCache.keys.firstOrNull()?.let(searchCache::remove)
                }
                searchCache[key] = artists
            }
            ArtistSearchState.Results(artists)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: BackendHttpException) {
            handleSearchFailure(error)
        } catch (error: CatalogUnavailableException) {
            handleSearchFailure(error)
        } catch (error: IOException) {
            handleSearchFailure(error)
        } catch (error: IllegalStateException) {
            handleSearchFailure(error)
        }
    }

    private fun handleSearchFailure(error: Throwable): ArtistSearchState {
        val rateLimit = findRateLimit(error)
        return if (rateLimit != null) {
            val waitMs = rateLimit.retryAfterMs.coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)
            synchronized(cooldownLock) {
                cooldownUntilMs = maxOf(cooldownUntilMs, clock() + waitMs)
            }
            ArtistSearchState.CoolingDown(waitMs)
        } else {
            synchronized(cooldownLock) {
                cooldownUntilMs = maxOf(cooldownUntilMs, clock() + DEFAULT_ERROR_COOLDOWN_MS)
            }
            ArtistSearchState.Unavailable()
        }
    }

    private suspend fun fetchCatalog(): TastePickerCatalog {
        val raw = dataSource.pickerCatalogJson()
        val remote = parseCatalog(raw)
        if (remote.genres.isEmpty() && remote.moods.isEmpty()) {
            // Remote failed or returned nothing usable: serve the bundled
            // fallback in memory without writing it into the Room cache.
            return TastePickerFallback.catalog()
        }
        val now = clock()
        runCatching {
            store.upsertPickerCache(
                TastePickerCache(
                    key = CATALOG_CACHE_KEY,
                    payloadJson = encodeCatalog(remote),
                    fetchedAtEpochMs = now,
                    expiresAtEpochMs = now + CATALOG_TTL_MS,
                ),
            )
        }.let { }
        return TastePickerFallback.mergeCatalog(remote)
    }

    private suspend fun fetchArtistSuggestions(): List<TasteArtistOption> {
        val raw = dataSource.artistSuggestionsJson(SUGGESTIONS_LIMIT)
        val artists = parseArtists(raw)
        if (artists.isEmpty()) return artists
        val now = clock()
        runCatching {
            store.upsertPickerCache(
                TastePickerCache(
                    key = ARTISTS_CACHE_KEY,
                    payloadJson = encodeArtists(artists),
                    fetchedAtEpochMs = now,
                    expiresAtEpochMs = now + SUGGESTIONS_TTL_MS,
                ),
            )
        }.let { }
        return artists
    }

    private suspend fun readCachedCatalog(): TastePickerCatalog? {
        val cached = runCatching { store.pickerCache(CATALOG_CACHE_KEY) }.getOrNull() ?: return null
        if (cached.expiresAtEpochMs <= clock()) return null
        val parsed = parseCatalog(cached.payloadJson)
        if (parsed.genres.isEmpty() && parsed.moods.isEmpty()) return null
        return TastePickerFallback.mergeCatalog(parsed)
    }

    private suspend fun readCachedArtists(): List<TasteArtistOption>? {
        val cached = runCatching { store.pickerCache(ARTISTS_CACHE_KEY) }.getOrNull() ?: return null
        if (cached.expiresAtEpochMs <= clock()) return null
        return parseArtists(cached.payloadJson).takeIf { it.isNotEmpty() }
    }

    private fun cooldownRemainingMs(): Long =
        synchronized(cooldownLock) {
            (cooldownUntilMs - clock()).coerceAtLeast(0L)
        }

    private fun findRateLimit(error: Throwable): TastePickerRateLimitedException? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_ERROR_CHAIN_DEPTH) {
            if (current is TastePickerRateLimitedException) return current
            if (current is BackendHttpException) {
                return when (current.kind) {
                    BackendHttpException.Kind.RATE_LIMITED ->
                        TastePickerRateLimitedException(DEFAULT_RATE_LIMIT_COOLDOWN_MS, current)
                    BackendHttpException.Kind.TIMEOUT ->
                        TastePickerRateLimitedException(DEFAULT_TIMEOUT_COOLDOWN_MS, current)
                    else -> null
                }
            }
            current = current.cause
            depth++
        }
        return null
    }

    private fun parseCatalog(raw: String): TastePickerCatalog {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return TastePickerCatalog()
        if (!root.optBoolean("ok", false)) return TastePickerCatalog()
        return TastePickerCatalog(
            genres = parseGenres(root.optJSONArray("genres")),
            moods = parseMoods(root.optJSONArray("moods")),
            artists = parseArtists(root.optJSONArray("artists")),
        )
    }

    private fun parseGenres(array: JSONArray?): List<TasteGenreOption> {
        if (array == null) return emptyList()
        return (0 until array.length())
            .mapNotNull { index ->
                val obj = array.optJSONObject(index)
                obj?.let(::parseCategoryFields)?.let { (id, name, categoryId, params) ->
                    TasteGenreOption(
                        id = id,
                        displayName = name,
                        categoryId = categoryId,
                        browseParams = params,
                    )
                }
            }.distinctBy { it.id }
    }

    private fun parseMoods(array: JSONArray?): List<TasteMoodOption> {
        if (array == null) return emptyList()
        return (0 until array.length())
            .mapNotNull { index ->
                val obj = array.optJSONObject(index)
                obj?.let(::parseCategoryFields)?.let { (id, name, categoryId, params) ->
                    TasteMoodOption(
                        id = id,
                        displayName = name,
                        categoryId = categoryId,
                        browseParams = params,
                    )
                }
            }.distinctBy { it.id }
    }

    private fun parseCategoryFields(obj: JSONObject): CategoryFields? {
        val id = obj.optString("id").trim()
        val name = obj.optString("displayName").ifBlank { obj.optString("name") }.trim()
        val categoryId = obj.optString("categoryId").trim()
        if (id.isEmpty() || name.isEmpty() || categoryId.isEmpty()) return null
        return CategoryFields(
            id = id,
            name = name,
            categoryId = categoryId,
            browseParams = obj.optString("browseParams").trim().takeIf { it.isNotEmpty() },
        )
    }

    private fun parseArtists(raw: String): List<TasteArtistOption> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (!root.optBoolean("ok", false)) return emptyList()
        return parseArtists(root.optJSONArray("artists"))
    }

    private fun parseArtists(array: JSONArray?): List<TasteArtistOption> {
        if (array == null) return emptyList()
        return (0 until array.length())
            .mapNotNull { index -> parseArtistOption(array.optJSONObject(index)) }
            .distinctBy { it.id }
            .take(MAX_ARTIST_OPTIONS)
    }

    private fun parseArtistOption(obj: JSONObject?): TasteArtistOption? {
        if (obj == null) return null
        val rawId = obj.optString("id").trim()
        val name = obj.optString("displayName").ifBlank { obj.optString("name") }.trim()
        val channelId = obj.optString("channelId").trim().takeIf { it.isNotEmpty() }
        val id = rawId.ifEmpty { channelId.orEmpty() }
        if (id.isEmpty() || name.isEmpty()) return null
        return TasteArtistOption(
            id = id,
            displayName = name,
            channelId = channelId ?: id.takeIf { it.startsWith("UC") },
            artworkUrl =
                obj
                    .optString("artworkUrl")
                    .trim()
                    .takeIf { it.startsWith("https://", ignoreCase = true) },
        )
    }

    private data class CategoryFields(
        val id: String,
        val name: String,
        val categoryId: String,
        val browseParams: String?,
    )

    private fun encodeCatalog(catalog: TastePickerCatalog): String =
        JSONObject()
            .apply {
                put("ok", true)
                put(
                    "genres",
                    JSONArray().apply {
                        catalog.genres.forEach { genre ->
                            put(
                                JSONObject().apply {
                                    put("id", genre.id)
                                    put("displayName", genre.displayName)
                                    put("categoryId", genre.categoryId)
                                    genre.browseParams?.let { put("browseParams", it) }
                                },
                            )
                        }
                    },
                )
                put(
                    "moods",
                    JSONArray().apply {
                        catalog.moods.forEach { mood ->
                            put(
                                JSONObject().apply {
                                    put("id", mood.id)
                                    put("displayName", mood.displayName)
                                    put("categoryId", mood.categoryId)
                                    mood.browseParams?.let { put("browseParams", it) }
                                },
                            )
                        }
                    },
                )
                put("artists", encodeArtistsArray(catalog.artists))
            }.toString()

    private fun encodeArtists(artists: List<TasteArtistOption>): String =
        JSONObject()
            .apply {
                put("ok", true)
                put("artists", encodeArtistsArray(artists))
            }.toString()

    private fun encodeArtistsArray(artists: List<TasteArtistOption>): JSONArray =
        JSONArray().apply {
            artists.forEach { artist ->
                put(
                    JSONObject().apply {
                        put("id", artist.id)
                        put("displayName", artist.displayName)
                        artist.channelId?.let { put("channelId", it) }
                        artist.artworkUrl?.let { put("artworkUrl", it) }
                    },
                )
            }
        }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> coalesce(
        key: String,
        block: suspend () -> T,
    ): T {
        val deferred: Deferred<T> =
            jobsLock.withLock {
                val existing = jobs[key] as? Deferred<T>
                if (existing != null && !existing.isCompleted) {
                    existing
                } else {
                    val created: Deferred<T> = scope.async { block() }
                    jobs[key] = created
                    created
                }
            }
        return deferred.await()
    }

    companion object {
        const val CATALOG_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        const val SUGGESTIONS_TTL_MS = 24L * 60L * 60L * 1000L
        const val MIN_ARTIST_QUERY_LENGTH = 2
        const val DEBOUNCE_MS = 400L
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MS = 30_000L
        const val DEFAULT_TIMEOUT_COOLDOWN_MS = 10_000L
        const val DEFAULT_ERROR_COOLDOWN_MS = 3_000L
        const val RETRY_COOLDOWN_MS = 2_000L
        const val MAX_ARTIST_OPTIONS = 24
        private const val MAX_ERROR_CHAIN_DEPTH = 8
        private const val MIN_COOLDOWN_MS = 2_000L
        private const val MAX_COOLDOWN_MS = 5L * 60L * 1000L
        private const val SUGGESTIONS_LIMIT = 12
        private const val SEARCH_LIMIT = 8
        private const val MAX_SEARCH_QUERY_LENGTH = 80
        private const val MAX_SEARCH_CACHE_ENTRIES = 32
        private const val CATALOG_CACHE_KEY = "taste-picker:catalog:v1"
        private const val ARTISTS_CACHE_KEY = "taste-picker:artists:v1"
        private val WHITESPACE = Regex("\\s+")
    }
}

/**
 * Testable debounced, single-flight artist search controller. Each query change
 * cancels the older pending/search coroutine, waits at least [debounceMs], and
 * then asks the repository for a quiet [ArtistSearchState].
 */
class TasteArtistSearchController(
    private val source: TasteArtistSearchSource,
    private val scope: CoroutineScope,
    private val debounceMs: Long = TastePickerRepository.DEBOUNCE_MS,
    private val retryCooldownMs: Long = TastePickerRepository.RETRY_COOLDOWN_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onState: (ArtistSearchState) -> Unit,
) {
    private var searchJob: kotlinx.coroutines.Job? = null
    private var lastQuery: String = ""
    private var lastRetryAtMs: Long = 0L

    fun onQueryChanged(query: String) {
        lastQuery = query
        searchJob?.cancel()
        val clean = query.trim()
        if (clean.length < TastePickerRepository.MIN_ARTIST_QUERY_LENGTH) {
            onState(ArtistSearchState.Idle)
            return
        }
        onState(ArtistSearchState.Loading)
        searchJob =
            scope.launch {
                kotlinx.coroutines.delay(debounceMs)
                if (!isActive) return@launch
                val state = source.searchArtists(clean)
                if (isActive) onState(state)
            }
    }

    fun retry() {
        val now = clock()
        if (lastQuery.isBlank() || (now - lastRetryAtMs) < retryCooldownMs) return
        lastRetryAtMs = now
        onQueryChanged(lastQuery)
    }

    fun cancel() {
        searchJob?.cancel()
        searchJob = null
    }
}

/** Bundled local fallback used only when the remote picker request fails or is empty. */
object TastePickerFallback {
    fun catalog(): TastePickerCatalog =
        TastePickerCatalog(
            genres = GENRES,
            moods = MOODS,
            artists = ARTISTS,
        )

    fun artists(): List<TasteArtistOption> = ARTISTS

    fun mergeCatalog(remote: TastePickerCatalog): TastePickerCatalog {
        val fallback = catalog()
        val genres =
            if (remote.genres.size >= MIN_REMOTE_GENRES) remote.genres else mergeUnique(remote.genres, fallback.genres)
        val moods =
            if (remote.moods.size >= MIN_REMOTE_MOODS) remote.moods else mergeUnique(remote.moods, fallback.moods)
        val artists =
            if (remote.artists.size >= MIN_REMOTE_ARTISTS) {
                remote.artists
            } else {
                mergeUnique(remote.artists, fallback.artists)
            }
        return TastePickerCatalog(genres = genres, moods = moods, artists = artists)
    }

    private fun <T> mergeUnique(
        primary: List<T>,
        fallback: List<T>,
        key: (T) -> String = { it.toString() },
    ): List<T> = (primary + fallback).distinctBy(key)

    private const val MIN_REMOTE_GENRES = 6
    private const val MIN_REMOTE_MOODS = 5
    private const val MIN_REMOTE_ARTISTS = 6
    private const val CATEGORY_BROWSE_ID = "FEmusic_moods_and_genres"

    private val GENRES =
        listOf(
            genre("genre:pop", "Pop"),
            genre("genre:rock", "Rock"),
            genre("genre:hiphop", "Hip-Hop"),
            genre("genre:rnb", "R&B"),
            genre("genre:electronic", "Electronic"),
            genre("genre:indie", "Indie"),
            genre("genre:jazz", "Jazz"),
            genre("genre:classical", "Classical"),
            genre("genre:latin", "Latin"),
            genre("genre:country", "Country"),
            genre("genre:metal", "Metal"),
            genre("genre:kpop", "K-Pop"),
        )

    private val MOODS =
        listOf(
            mood("mood:chill", "Chill"),
            mood("mood:focus", "Focus"),
            mood("mood:energy", "Energy"),
            mood("mood:feel_good", "Feel good"),
            mood("mood:romance", "Romance"),
            mood("mood:sad", "Sad"),
            mood("mood:party", "Party"),
            mood("mood:sleep", "Sleep"),
            mood("mood:workout", "Workout"),
            mood("mood:commute", "Commute"),
        )

    private val ARTISTS =
        listOf(
            artist("artist:adele", "Adele"),
            artist("artist:arctic_monkeys", "Arctic Monkeys"),
            artist("artist:billie_eilish", "Billie Eilish"),
            artist("artist:daft_punk", "Daft Punk"),
            artist("artist:drake", "Drake"),
            artist("artist:dua_lipa", "Dua Lipa"),
            artist("artist:foo_fighters", "Foo Fighters"),
            artist("artist:kendrick_lamar", "Kendrick Lamar"),
            artist("artist:queen", "Queen"),
            artist("artist:taylor_swift", "Taylor Swift"),
            artist("artist:the_weeknd", "The Weeknd"),
            artist("artist:tyler_the_creator", "Tyler, The Creator"),
        )

    private fun genre(
        id: String,
        name: String,
    ) = TasteGenreOption(id = id, displayName = name, categoryId = CATEGORY_BROWSE_ID, browseParams = null)

    private fun mood(
        id: String,
        name: String,
    ) = TasteMoodOption(id = id, displayName = name, categoryId = CATEGORY_BROWSE_ID, browseParams = null)

    private fun artist(
        id: String,
        name: String,
    ) = TasteArtistOption(id = id, displayName = name, channelId = null, artworkUrl = null)
}
