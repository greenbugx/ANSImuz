package com.greenbugx.ansimuz.music

import com.greenbugx.ansimuz.playback.AnsimuzPlaybackController
import com.greenbugx.ansimuz.playback.PlaybackContextType
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueEntryOrigin
import com.greenbugx.ansimuz.playback.QueuePlaybackContext
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Android discovery API layered over the native [MusicBackendClient].
 *
 * Design rules:
 * - Reuses `MusicBackendClient`'s single daemon executor (`ansimuz-music-backend`).
 * - Never blocks the Android main thread and never initializes unrelated
 *   providers during a search.
 * - Uses monotonic request-generation tracking (`latestRequestId`) so late
 *   responses or errors from superseded searches never overwrite newer results.
 * - Cooperative cancellation: cancelling a previous Kotlin future discards its
 *   result and skips queued work and an in-flight coroutine request is cancelled
 *   cooperatively.
 * - Queue helpers delegate strictly to [AnsimuzPlaybackController] without
 *   creating a second player/queue or pre-resolving audio streams.
 */
class MusicSearchClient internal constructor(
    private val rawSearchInvoker: (query: String, providerId: String, limit: Int) -> CompletableFuture<String>,
    private val timeoutMs: Long = DEFAULT_SEARCH_TIMEOUT_MS,
) {
    constructor(backend: MusicBackendClient) : this(
        rawSearchInvoker = { query, providerId, limit ->
            backend.searchTracksJson(query, providerId, limit)
        },
        timeoutMs = DEFAULT_SEARCH_TIMEOUT_MS,
    )

    private val latestRequestId = AtomicLong(0L)
    private val activeFuture = AtomicReference<CompletableFuture<String>?>(null)
    private val latestResponseRef = AtomicReference<MusicSearchResponse?>(null)
    private val listeners = CopyOnWriteArrayList<MusicSearchListener>()

    fun addListener(listener: MusicSearchListener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: MusicSearchListener) {
        listeners.remove(listener)
    }

    fun latestResponse(): MusicSearchResponse? = latestResponseRef.get()

    /**
     * Cancels delivery of the currently active search request.
     *
     * Note: If the provider call is already executing, its stale result is
     * discarded when it completes.
     */
    fun cancelActiveSearch() {
        latestRequestId.incrementAndGet()
        activeFuture.getAndSet(null)?.cancel(true)
    }

    /**
     * Searches tracks asynchronously through [provider] with a bounded [limit]
     * (`1..50`). Never throws synchronously; validation and provider errors are
     * returned inside [MusicSearchResponse.error].
     */
    fun searchTracks(
        query: String,
        provider: MusicProvider = MusicProvider.YOUTUBE_MUSIC,
        limit: Int = DEFAULT_SEARCH_LIMIT,
    ): CompletableFuture<MusicSearchResponse> {
        val requestId = latestRequestId.incrementAndGet()
        activeFuture.getAndSet(null)?.cancel(true)

        val trimmed = query.trim()
        val validationError = validateRequest(trimmed, limit)
        if (validationError != null) {
            val response =
                MusicSearchResponse(
                    query = trimmed,
                    provider = provider,
                    error = validationError,
                )
            publishIfLatest(requestId, response)
            return CompletableFuture.completedFuture(response)
        }

        val resultFuture = CompletableFuture<MusicSearchResponse>()
        val settled = AtomicBoolean(false)
        val backendFuture = rawSearchInvoker(trimmed, provider.id, limit)
        activeFuture.set(backendFuture)

        val timeoutTask =
            timeoutScheduler.schedule(
                {
                    if (settled.compareAndSet(false, true)) {
                        backendFuture.cancel(true)
                        activeFuture.compareAndSet(backendFuture, null)
                        val response =
                            MusicSearchResponse(
                                query = trimmed,
                                provider = provider,
                                error =
                                    MusicSearchError(
                                        errorType = MusicSearchErrorType.TIMEOUT,
                                        message = "Search timed out after ${timeoutMs}ms.",
                                    ),
                            )
                        publishIfLatest(requestId, response)
                        resultFuture.complete(response)
                    }
                },
                timeoutMs,
                TimeUnit.MILLISECONDS,
            )

        backendFuture.whenComplete { rawJson, throwable ->
            timeoutTask.cancel(false)
            activeFuture.compareAndSet(backendFuture, null)
            if (!settled.compareAndSet(false, true)) {
                return@whenComplete
            }

            if (requestId != latestRequestId.get() || backendFuture.isCancelled) {
                val cancelledResponse =
                    MusicSearchResponse(
                        query = trimmed,
                        provider = provider,
                        error =
                            MusicSearchError(
                                errorType = MusicSearchErrorType.CANCELLED,
                                message = "Search was cancelled or superseded by a newer request.",
                            ),
                    )
                resultFuture.complete(cancelledResponse)
                return@whenComplete
            }

            val response =
                if (throwable != null) {
                    MusicSearchResponse(
                        query = trimmed,
                        provider = provider,
                        error = mapThrowable(throwable),
                    )
                } else {
                    parseSearchResponse(rawJson, trimmed, provider)
                }

            publishIfLatest(requestId, response)
            resultFuture.complete(response)
        }

        return resultFuture
    }

    /**
     * Replaces the service queue with [result] and begins on-demand resolution
     * and playback via [controller]. Rejects metadata-only results cleanly.
     */
    fun playSearchResult(
        result: MusicSearchResult,
        controller: AnsimuzPlaybackController,
        contextType: PlaybackContextType = PlaybackContextType.STANDALONE_SONG,
    ): CompletableFuture<Unit> {
        val raw = result.toQueueEntry() ?: return rejectedNotPlayable(result)
        val entry =
            if (contextType == PlaybackContextType.SEARCH_PLAYBACK) {
                raw.copy(origin = QueueEntryOrigin.SEARCH_RESULT)
            } else {
                raw
            }
        val playbackContext =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = result.providerId ?: entry.mediaId,
            )
        return controller.replaceQueue(
            entries = listOf(entry),
            startIndex = 0,
            autoPlay = true,
            playbackContext = playbackContext,
        )
    }

    /**
     * Replaces the queue with all playable items in [results] and starts playback
     * at the mapped position of [startIndex] (skipping unplayable rows cleanly).
     */
    fun playSearchResults(
        results: List<MusicSearchResult>,
        startIndex: Int,
        controller: AnsimuzPlaybackController,
        contextType: PlaybackContextType = PlaybackContextType.SEARCH_PLAYBACK,
    ): CompletableFuture<Unit> {
        val target =
            results.getOrNull(startIndex)
                ?: return CompletableFuture<Unit>().apply {
                    completeExceptionally(
                        MusicSearchException(
                            MusicSearchError(MusicSearchErrorType.INVALID_QUERY, "startIndex is out of range."),
                        ),
                    )
                }
        if (!target.isPlayable) return rejectedNotPlayable(target)
        val origin =
            when {
                contextType == PlaybackContextType.SEARCH_PLAYBACK -> QueueEntryOrigin.SEARCH_RESULT
                contextType.isProtectedCollection -> QueueEntryOrigin.COLLECTION
                else -> QueueEntryOrigin.DEFAULT
            }
        val entries = ArrayList<QueueEntry>(results.size)
        var mappedStart = -1
        for ((index, item) in results.withIndex()) {
            val raw = item.toQueueEntry() ?: continue
            val entry = if (raw.origin == origin) raw else raw.copy(origin = origin)
            if (index == startIndex) mappedStart = entries.size
            entries.add(entry)
        }
        if (mappedStart < 0 || entries.isEmpty()) return rejectedNotPlayable(target)
        val effectiveType =
            if (entries.size == 1 && contextType == PlaybackContextType.SEARCH_PLAYBACK) {
                PlaybackContextType.STANDALONE_SONG
            } else {
                contextType
            }
        val playbackContext =
            QueuePlaybackContext.create(
                type = effectiveType,
                initialSeedVideoId = target.providerId ?: entries[mappedStart].mediaId,
            )
        return controller.replaceQueue(
            entries = entries,
            startIndex = mappedStart,
            autoPlay = true,
            playbackContext = playbackContext,
        )
    }

    /**
     * Appends a single playable [result] to [controller]'s queue without
     * pre-resolving its audio stream. Rejects metadata-only results cleanly.
     */
    fun addSearchResultToQueue(
        result: MusicSearchResult,
        controller: AnsimuzPlaybackController,
        contextType: PlaybackContextType = PlaybackContextType.MANUAL_QUEUE,
    ): CompletableFuture<Unit> {
        val raw = result.toQueueEntry() ?: return rejectedNotPlayable(result)
        val origin =
            if (contextType.isProtectedCollection) {
                QueueEntryOrigin.COLLECTION
            } else {
                QueueEntryOrigin.MANUAL
            }
        val entry = raw.copy(origin = origin)
        val hint =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = result.providerId ?: entry.mediaId,
            )
        return controller.addQueueEntry(entry, contextHint = hint)
    }

    /**
     * Appends all playable entries from [results] to [controller]'s queue.
     * Fails with [MusicSearchErrorType.NOT_PLAYABLE] when [results] is
     * non-empty but contains zero playable entries.
     */
    fun addPlayableResultsToQueue(
        results: List<MusicSearchResult>,
        controller: AnsimuzPlaybackController,
        contextType: PlaybackContextType = PlaybackContextType.MANUAL_QUEUE,
    ): CompletableFuture<Int> {
        if (results.isEmpty()) {
            return CompletableFuture.completedFuture(0)
        }
        val origin =
            if (contextType.isProtectedCollection) {
                QueueEntryOrigin.COLLECTION
            } else {
                QueueEntryOrigin.MANUAL
            }
        val entries = ArrayList<QueueEntry>(results.size)
        for (item in results) {
            item.toQueueEntry()?.let { raw ->
                entries.add(raw.copy(origin = origin))
            }
        }
        if (entries.isEmpty()) {
            return CompletableFuture<Int>().apply {
                completeExceptionally(
                    MusicSearchException(
                        MusicSearchError(
                            errorType = MusicSearchErrorType.NOT_PLAYABLE,
                            message = "No selected search results are playable on Android.",
                        ),
                    ),
                )
            }
        }
        val hint =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = entries.firstOrNull()?.mediaId,
            )
        return controller.addQueueEntries(entries, contextHint = hint).thenApply { entries.size }
    }

    private fun <T> rejectedNotPlayable(result: MusicSearchResult): CompletableFuture<T> =
        CompletableFuture<T>().apply {
            completeExceptionally(
                MusicSearchException(
                    MusicSearchError(
                        errorType = MusicSearchErrorType.NOT_PLAYABLE,
                        message = "Results from ${result.provider.id} are metadata-only and cannot be played directly.",
                    ),
                ),
            )
        }

    private fun publishIfLatest(
        requestId: Long,
        response: MusicSearchResponse,
    ) {
        if (requestId != latestRequestId.get()) return
        latestResponseRef.set(response)
        for (listener in listeners) {
            listener.onSearchCompleted(response)
        }
    }

    private fun validateRequest(
        trimmedQuery: String,
        limit: Int,
    ): MusicSearchError? {
        if (trimmedQuery.isEmpty()) {
            return MusicSearchError(
                errorType = MusicSearchErrorType.EMPTY_QUERY,
                message = "Search query must not be empty.",
            )
        }
        if (trimmedQuery.length > MAX_QUERY_LENGTH) {
            return MusicSearchError(
                errorType = MusicSearchErrorType.INVALID_QUERY,
                message = "Search query exceeds maximum length of $MAX_QUERY_LENGTH characters.",
            )
        }
        if (trimmedQuery.any { it.code < 0x20 || it.code == 0x7F }) {
            return MusicSearchError(
                errorType = MusicSearchErrorType.INVALID_QUERY,
                message = "Search query contains invalid control characters.",
            )
        }
        if (limit !in 1..MAX_SEARCH_LIMIT) {
            return MusicSearchError(
                errorType = MusicSearchErrorType.INVALID_QUERY,
                message = "Search limit must be between 1 and $MAX_SEARCH_LIMIT.",
            )
        }
        return null
    }

    private fun parseSearchResponse(
        rawJson: String,
        requestedQuery: String,
        requestedProvider: MusicProvider,
    ): MusicSearchResponse {
        val json =
            try {
                JSONObject(rawJson)
            } catch (_: Exception) {
                return MusicSearchResponse(
                    query = requestedQuery,
                    provider = requestedProvider,
                    error =
                        MusicSearchError(
                            errorType = MusicSearchErrorType.MALFORMED_RESPONSE,
                            message = "Music backend returned invalid JSON.",
                        ),
                )
            }

        if (!json.optBoolean("ok", false)) {
            val providerErrorType = json.optString("errorType").takeIf { it.isNotBlank() }
            val message = sanitizeMessage(json.optString("error"))
            return MusicSearchResponse(
                query = requestedQuery,
                provider = requestedProvider,
                error =
                    MusicSearchError(
                        errorType = mapProviderErrorType(providerErrorType),
                        message = message,
                        providerErrorName = providerErrorType,
                    ),
            )
        }

        val resultsArray =
            json.optJSONArray("results")
                ?: return MusicSearchResponse(
                    query = requestedQuery,
                    provider = requestedProvider,
                    error =
                        MusicSearchError(
                            errorType = MusicSearchErrorType.MALFORMED_RESPONSE,
                            message = "Search response is missing 'results' array.",
                        ),
                )

        val parsed = ArrayList<MusicSearchResult>(resultsArray.length())
        for (i in 0 until resultsArray.length()) {
            val item = resultsArray.optJSONObject(i) ?: continue
            parseSearchSongObject(item, requestedProvider)?.let(parsed::add)
        }

        val immutable = parsed.toList()
        val parsedQuery = json.optString("query", requestedQuery)
        val parsedProvider = MusicProvider.fromId(json.optString("provider")) ?: requestedProvider
        val parsedArtists = parseSearchArtists(json.optJSONArray("artists"))
        val parsedAlbums = parseSearchAlbums(json.optJSONArray("albums"))
        val rawMixed = parseMixedItems(json.optJSONArray("items"), requestedProvider)
        val mixedResults =
            when {
                rawMixed.isNotEmpty() -> rawMixed
                parsedArtists.isNotEmpty() || parsedAlbums.isNotEmpty() ->
                    SearchResultRanker.rankMixedItems(parsedQuery, immutable, parsedArtists, parsedAlbums)
                else -> immutable.map(MusicSearchFeedItem::Song)
            }
        return MusicSearchResponse(
            query = parsedQuery,
            provider = parsedProvider,
            results = immutable,
            artistResults = parsedArtists,
            albumResults = parsedAlbums,
            mixedResults = mixedResults,
            resultCount = immutable.size,
            elapsedMs = json.optLong("elapsedMs", 0L).coerceAtLeast(0L),
            normalizationMs = json.optLong("normalizationMs", 0L).coerceAtLeast(0L),
            error = null,
        )
    }

    private fun parseMixedItems(
        array: org.json.JSONArray?,
        requestedProvider: MusicProvider,
    ): List<MusicSearchFeedItem> {
        if (array == null) return emptyList()
        val seen = HashSet<String>(array.length())
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val kind = item.optString("kind").trim()
                val parsedItem: MusicSearchFeedItem? =
                    when {
                        kind.equals("artist", ignoreCase = true) ->
                            parseSearchArtistObject(item)?.let(MusicSearchFeedItem::Artist)
                        kind.equals("album", ignoreCase = true) ->
                            parseSearchAlbumObject(item)?.let(MusicSearchFeedItem::Album)
                        kind.equals("song", ignoreCase = true) ->
                            parseSearchSongObject(item, requestedProvider)?.let(MusicSearchFeedItem::Song)
                        else -> null
                    }
                if (parsedItem != null && seen.add(parsedItem.stableKey)) {
                    add(parsedItem)
                }
            }
        }
    }

    private fun parseSearchSongObject(
        item: JSONObject,
        requestedProvider: MusicProvider,
    ): MusicSearchResult? {
        val title = item.optString("title").trim()
        if (title.isEmpty()) return null

        val provider = MusicProvider.fromId(item.optString("provider")) ?: requestedProvider
        val artistsArray = item.optJSONArray("artists")
        val artists =
            if (artistsArray != null) {
                buildList(artistsArray.length()) {
                    for (j in 0 until artistsArray.length()) {
                        val name = artistsArray.optString(j).trim()
                        if (name.isNotEmpty()) add(name)
                    }
                }
            } else {
                emptyList()
            }

        val rawPlayability = item.optString("playability")
        val sourceUrl =
            item
                .optNullableString("sourceUrl")
                ?.takeIf { it.startsWith("https://") }
        val playability =
            if (
                provider == MusicProvider.YOUTUBE_MUSIC &&
                rawPlayability == "PLAYABLE" &&
                !sourceUrl.isNullOrBlank()
            ) {
                TrackPlayability.PLAYABLE
            } else {
                TrackPlayability.METADATA_ONLY
            }

        return MusicSearchResult(
            providerId = item.optNullableString("providerId"),
            provider = provider,
            title = title,
            artists = artists,
            album = item.optNullableString("album"),
            durationMs =
                if (item.has("durationMs") && !item.isNull("durationMs")) {
                    item.optLong("durationMs").takeIf { it > 0L }
                } else {
                    null
                },
            artworkUrl = item.optNullableString("artworkUrl")?.takeIf { it.startsWith("https://") },
            sourceUrl = sourceUrl,
            playability = playability,
        )
    }

    private fun parseSearchArtists(array: org.json.JSONArray?): List<MusicSearchArtist> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                parseSearchArtistObject(item)?.let(::add)
            }
        }
    }

    private fun parseSearchArtistObject(item: JSONObject): MusicSearchArtist? {
        val artistId = item.optNullableString("artistId") ?: return null
        val name = item.optNullableString("name") ?: return null
        return MusicSearchArtist(
            artistId = artistId,
            name = name,
            description = item.optNullableString("description"),
            artworkUrl = item.optNullableString("artworkUrl")?.takeIf { it.startsWith("https://") },
        )
    }

    private fun parseSearchAlbums(array: org.json.JSONArray?): List<MusicSearchAlbum> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                parseSearchAlbumObject(item)?.let(::add)
            }
        }
    }

    private fun parseSearchAlbumObject(item: JSONObject): MusicSearchAlbum? {
        val albumId = item.optNullableString("albumId") ?: return null
        val title = item.optNullableString("title") ?: return null
        val rawType = item.optNullableString("releaseType") ?: "Album"
        if (rawType.equals("Single", ignoreCase = true)) return null
        val releaseType = if (rawType.equals("EP", ignoreCase = true)) "EP" else "Album"
        val artistsArray = item.optJSONArray("artists")
        val artists =
            if (artistsArray != null) {
                buildList(artistsArray.length()) {
                    for (j in 0 until artistsArray.length()) {
                        val name = artistsArray.optString(j).trim()
                        if (name.isNotEmpty()) add(name)
                    }
                }
            } else {
                emptyList()
            }
        return MusicSearchAlbum(
            albumId = albumId,
            title = title,
            releaseType = releaseType,
            artists = artists,
            year = item.optNullableString("year"),
            artworkUrl = item.optNullableString("artworkUrl")?.takeIf { it.startsWith("https://") },
        )
    }

    private fun mapThrowable(error: Throwable): MusicSearchError {
        val cause = (error as? java.util.concurrent.CompletionException)?.cause ?: error
        if (cause is MusicBackendException) {
            return MusicSearchError(
                errorType =
                    when (cause.errorType) {
                        MusicBackendErrorType.NETWORK_ERROR -> MusicSearchErrorType.NETWORK_ERROR
                        MusicBackendErrorType.RATE_LIMITED -> MusicSearchErrorType.RATE_LIMITED
                        MusicBackendErrorType.INVALID_URL -> MusicSearchErrorType.INVALID_QUERY
                        else -> MusicSearchErrorType.PROVIDER_INIT_FAILED
                    },
                message = sanitizeMessage(cause.message ?: "Music search failed."),
                providerErrorName = cause.providerErrorName,
            )
        }
        return MusicSearchError(
            errorType = MusicSearchErrorType.UNEXPECTED_ERROR,
            message = "Music search failed unexpectedly.",
            providerErrorName = cause::class.java.simpleName,
        )
    }

    private fun mapProviderErrorType(providerErrorName: String?): MusicSearchErrorType =
        when (providerErrorName) {
            "EmptyQueryError" -> MusicSearchErrorType.EMPTY_QUERY
            "ValueError" -> MusicSearchErrorType.INVALID_QUERY
            "UnsupportedProviderError" -> MusicSearchErrorType.UNSUPPORTED_PROVIDER
            "ModuleNotFoundError", "ImportError" -> MusicSearchErrorType.PROVIDER_UNAVAILABLE
            "NetworkError" -> MusicSearchErrorType.NETWORK_ERROR
            "RateLimitError" -> MusicSearchErrorType.RATE_LIMITED
            "BackendNotInitialized" -> MusicSearchErrorType.PROVIDER_INIT_FAILED
            "ProviderError" -> MusicSearchErrorType.MALFORMED_RESPONSE
            else -> MusicSearchErrorType.UNEXPECTED_ERROR
        }

    private fun sanitizeMessage(raw: String): String {
        val cleaned = raw.replace(URL_REGEX, "<url>").replace(Regex("\\s+"), " ").trim()
        return if (cleaned.isEmpty()) "Music search failed." else cleaned.take(240)
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotEmpty() }
    }

    companion object {
        const val DEFAULT_SEARCH_LIMIT = 20
        const val MAX_SEARCH_LIMIT = 50
        const val MAX_QUERY_LENGTH = 512
        const val DEFAULT_SEARCH_TIMEOUT_MS = 20_000L

        private val URL_REGEX = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

        private val timeoutScheduler: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "ansimuz-search-timeout").apply { isDaemon = true }
            }
    }
}
