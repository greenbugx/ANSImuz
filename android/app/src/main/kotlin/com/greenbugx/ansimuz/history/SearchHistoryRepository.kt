package com.greenbugx.ansimuz.history

import android.content.Context
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.TrackPlayability
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Discriminator for Search History entries so future releases can store artist
 * profiles, albums, and EPs alongside tracks without changing table structure.
 * Only [SONG] selections are recorded and rendered today.
 */
enum class SearchMediaType(
    val id: String,
) {
    SONG("song"),
    ALBUM("album"),
    EP("ep"),
    ARTIST("artist"),
    ;

    companion object {
        fun fromId(raw: String?): SearchMediaType? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.id.equals(trimmed, ignoreCase = true) }
        }
    }
}

/**
 * Normalized Search History domain item representing a track intentionally
 * selected for playback from Search. Kept free of Room annotations and signed
 * stream URLs.
 */
data class SearchHistoryEntry(
    val historyKey: String,
    val mediaType: SearchMediaType = SearchMediaType.SONG,
    val provider: MusicProvider,
    val providerId: String?,
    val title: String,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val durationMs: Long? = null,
    val artworkUrl: String? = null,
    val sourceUrl: String? = null,
    val selectedAtEpochMs: Long,
) {
    val artistDisplay: String
        get() = artists.joinToString(", ")

    val isPlayable: Boolean
        get() = toMusicSearchResult()?.isPlayable == true

    /**
     * Converts this history item back into a [MusicSearchResult] so playback
     * flows reuse the single existing playback/resolution path. Returns `null`
     * when the entry is not a track or lacks minimum required metadata.
     */
    fun toMusicSearchResult(): MusicSearchResult? {
        if (mediaType != SearchMediaType.SONG) return null
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null
        val cleanId = providerId?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedUrl =
            sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (provider == MusicProvider.YOUTUBE_MUSIC && cleanId != null) {
                    "https://www.youtube.com/watch?v=$cleanId"
                } else {
                    null
                }
        val playability =
            if (provider == MusicProvider.YOUTUBE_MUSIC && !resolvedUrl.isNullOrBlank()) {
                TrackPlayability.PLAYABLE
            } else {
                TrackPlayability.METADATA_ONLY
            }
        return MusicSearchResult(
            providerId = cleanId,
            provider = provider,
            title = cleanTitle,
            artists = artists,
            album = album?.trim()?.takeIf { it.isNotEmpty() },
            durationMs = durationMs?.takeIf { it > 0L },
            artworkUrl = artworkUrl?.trim()?.takeIf { it.isNotEmpty() },
            sourceUrl = resolvedUrl,
            playability = playability,
        )
    }
}

/**
 * Persistence abstraction for Search History so Room backs production while
 * unit tests can exercise repository logic deterministically on the JVM.
 */
interface SearchHistoryStore {
    fun observeTracks(limit: Int): Flow<List<SearchHistoryEntity>>

    suspend fun trackSnapshot(limit: Int): List<SearchHistoryEntity>

    suspend fun recordTrack(
        entry: SearchHistoryEntity,
        maxEntries: Int,
    )

    suspend fun removeByKey(historyKey: String)

    suspend fun clear()
}

/** Room-backed [SearchHistoryStore] using [ListeningHistoryDao]. */
class RoomSearchHistoryStore(
    private val dao: ListeningHistoryDao,
) : SearchHistoryStore {
    override fun observeTracks(limit: Int): Flow<List<SearchHistoryEntity>> =
        dao.observeSearchHistory(SearchMediaType.SONG.id, limit)

    override suspend fun trackSnapshot(limit: Int): List<SearchHistoryEntity> =
        dao.searchHistorySnapshot(SearchMediaType.SONG.id, limit)

    override suspend fun recordTrack(
        entry: SearchHistoryEntity,
        maxEntries: Int,
    ) = dao.recordSearchHistoryEntry(entry, maxEntries)

    override suspend fun removeByKey(historyKey: String) = dao.deleteSearchHistory(historyKey)

    override suspend fun clear() = dao.clearSearchHistory()
}

/**
 * Owns persistent Search History business rules: only playable selected tracks,
 * stable identity deduplication that bubbles recent selections to the top,
 * metadata preservation on duplicates, and strict chronological trimming to
 * [MAX_HISTORY_ENTRIES] entries.
 */
class SearchHistoryRepository internal constructor(
    private val store: SearchHistoryStore,
    val maxEntries: Int = MAX_HISTORY_ENTRIES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(context: Context) : this(
        store =
            RoomSearchHistoryStore(
                ListeningHistoryDatabase.getInstance(context).listeningHistoryDao(),
            ),
    )

    private val writeMutex = Mutex()
    private val effectiveMaxEntries: Int = maxEntries.coerceAtLeast(1)

    /** Observes recent selected tracks ordered newest-first, capped at [maxEntries]. */
    fun observeRecentTracks(): Flow<List<SearchHistoryEntry>> =
        store
            .observeTracks(effectiveMaxEntries)
            .map { rows ->
                rows
                    .mapNotNull { it.toDomainEntryOrNull() }
                    .take(effectiveMaxEntries)
            }.flowOn(ioDispatcher)

    /** Returns a consistent one-shot snapshot of persisted Search History tracks. */
    suspend fun recentTracksSnapshot(): List<SearchHistoryEntry> =
        withContext(ioDispatcher) {
            store
                .trackSnapshot(effectiveMaxEntries)
                .mapNotNull { it.toDomainEntryOrNull() }
                .take(effectiveMaxEntries)
        }

    /**
     * Records a playable [MusicSearchResult] intentionally selected for playback.
     * Rejects non-playable items, blank titles, and results lacking a stable
     * identifier without writing to storage.
     */
    suspend fun recordTrackSelection(result: MusicSearchResult): Boolean {
        val entity = toSearchHistoryEntityOrNull(result, clock()) ?: return false
        return withContext(ioDispatcher) {
            writeMutex.withLock {
                store.recordTrack(entity, effectiveMaxEntries)
                true
            }
        }
    }

    /** Removes a single entry identified by [historyKey] from persistent storage. */
    suspend fun removeEntry(historyKey: String) {
        val cleanKey = historyKey.trim()
        if (cleanKey.isEmpty()) return
        withContext(ioDispatcher) {
            writeMutex.withLock {
                store.removeByKey(cleanKey)
            }
        }
    }

    /** Clears all Search History entries. */
    suspend fun clear() {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                store.clear()
            }
        }
    }

    private fun toSearchHistoryEntityOrNull(
        result: MusicSearchResult,
        selectedAtEpochMs: Long,
    ): SearchHistoryEntity? {
        if (!result.isPlayable) return null
        val cleanTitle = result.title.trim()
        if (cleanTitle.isEmpty()) return null
        val cleanProviderId = normalizeProviderTrackId(result.provider, result.providerId, result.sourceUrl)
        val cleanSourceUrl = result.sourceUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val historyKey =
            buildSearchHistoryKey(
                mediaType = SearchMediaType.SONG,
                provider = result.provider,
                providerId = cleanProviderId,
                sourceUrl = cleanSourceUrl,
            ) ?: return null
        val cleanArtists = result.artists.map { it.trim() }.filter { it.isNotEmpty() }
        return SearchHistoryEntity(
            historyKey = historyKey,
            mediaType = SearchMediaType.SONG.id,
            provider = result.provider.id,
            entityId = cleanProviderId,
            title = cleanTitle,
            artistsJson = encodeArtistsJson(cleanArtists),
            album = result.album?.trim()?.takeIf { it.isNotEmpty() },
            durationMs = result.durationMs?.takeIf { it > 0L },
            artworkUrl = result.artworkUrl?.trim()?.takeIf { it.isNotEmpty() },
            sourceUrl = cleanSourceUrl,
            selectedAtEpochMs = selectedAtEpochMs,
            selectionSeq = 0L,
        )
    }

    companion object {
        /** Centralized maximum number of persisted Search History entries. */
        const val MAX_HISTORY_ENTRIES = 25
    }
}

/**
 * Records [result] into [repository] at most once and only when [playbackFuture]
 * succeeds (`err == null`) for a Search-initiated selection ([recordSearchHistory]
 * `== true`). Failures report through [onFailure] without modifying history.
 */
internal fun attachSearchHistoryRecording(
    result: MusicSearchResult,
    playbackFuture: CompletableFuture<*>,
    recordSearchHistory: Boolean,
    scope: CoroutineScope,
    repository: SearchHistoryRepository,
    onFailure: (Throwable) -> Unit,
) {
    val recordedOnce = AtomicBoolean(false)
    playbackFuture.whenComplete { _, err ->
        if (err != null) {
            onFailure(err)
        } else if (recordSearchHistory && recordedOnce.compareAndSet(false, true)) {
            scope.launch {
                try {
                    repository.recordTrackSelection(result)
                } catch (_: Throwable) {
                }
            }
        }
    }
}

internal fun buildSearchHistoryKey(
    mediaType: SearchMediaType,
    provider: MusicProvider,
    providerId: String?,
    sourceUrl: String?,
): String? {
    val cleanId = providerId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanId != null) {
        return "${mediaType.id}:${provider.id}:$cleanId"
    }
    val cleanUrl = sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanUrl != null) {
        return "${mediaType.id}:${provider.id}:url:$cleanUrl"
    }
    return null
}

internal fun mergeSearchHistoryEntity(
    existing: SearchHistoryEntity,
    incoming: SearchHistoryEntity,
): SearchHistoryEntity {
    val resolvedArtistsJson =
        if (decodeArtistsJson(incoming.artistsJson).isNotEmpty()) {
            incoming.artistsJson
        } else {
            existing.artistsJson
        }
    return existing.copy(
        mediaType = incoming.mediaType,
        provider = incoming.provider,
        entityId = incoming.entityId?.trim()?.takeIf { it.isNotEmpty() } ?: existing.entityId,
        title = incoming.title.trim().takeIf { it.isNotEmpty() } ?: existing.title,
        artistsJson = resolvedArtistsJson,
        album = incoming.album?.trim()?.takeIf { it.isNotEmpty() } ?: existing.album,
        durationMs = incoming.durationMs?.takeIf { it > 0L } ?: existing.durationMs,
        artworkUrl = incoming.artworkUrl?.trim()?.takeIf { it.isNotEmpty() } ?: existing.artworkUrl,
        sourceUrl = incoming.sourceUrl?.trim()?.takeIf { it.isNotEmpty() } ?: existing.sourceUrl,
        selectedAtEpochMs = maxOf(incoming.selectedAtEpochMs, existing.selectedAtEpochMs),
    )
}

internal fun SearchHistoryEntity.toDomainEntryOrNull(): SearchHistoryEntry? {
    val cleanKey = historyKey.trim()
    val cleanTitle = title.trim()
    if (cleanKey.isEmpty() || cleanTitle.isEmpty()) return null
    val resolvedMediaType = SearchMediaType.fromId(mediaType) ?: return null
    val resolvedProvider = MusicProvider.fromId(provider) ?: return null
    return SearchHistoryEntry(
        historyKey = cleanKey,
        mediaType = resolvedMediaType,
        provider = resolvedProvider,
        providerId = entityId?.trim()?.takeIf { it.isNotEmpty() },
        title = cleanTitle,
        artists = decodeArtistsJson(artistsJson),
        album = album?.trim()?.takeIf { it.isNotEmpty() },
        durationMs = durationMs?.takeIf { it > 0L },
        artworkUrl = artworkUrl?.trim()?.takeIf { it.isNotEmpty() },
        sourceUrl = sourceUrl?.trim()?.takeIf { it.isNotEmpty() },
        selectedAtEpochMs = selectedAtEpochMs,
    )
}

private fun normalizeProviderTrackId(
    provider: MusicProvider,
    providerId: String?,
    sourceUrl: String?,
): String? {
    val explicit = providerId?.trim()?.takeIf { it.isNotEmpty() }
    if (explicit != null) return explicit
    if (provider != MusicProvider.YOUTUBE_MUSIC) return null
    val raw = sourceUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val watchParam =
        Regex("[?&]v=([^&#]+)")
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
    return watchParam?.takeIf { it.isNotEmpty() }
}

internal fun encodeArtistsJson(artists: List<String>): String {
    val array = JSONArray()
    for (artist in artists) {
        val clean = artist.trim()
        if (clean.isNotEmpty()) array.put(clean)
    }
    return array.toString()
}

internal fun decodeArtistsJson(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
    return runCatching {
        val array = JSONArray(trimmed)
        buildList(array.length()) {
            for (i in 0 until array.length()) {
                array
                    .optString(i)
                    .trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let(::add)
            }
        }
    }.getOrElse {
        listOf(trimmed)
    }
}
