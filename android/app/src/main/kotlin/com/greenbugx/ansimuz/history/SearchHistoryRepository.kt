package com.greenbugx.ansimuz.history

import android.content.Context
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchAlbum
import com.greenbugx.ansimuz.music.MusicSearchArtist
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
 * Discriminator for Search History entries storing tracks, artist profiles,
 * albums, and EPs in a unified chronological history table.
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

    /**
     * Converts an artist history item back into a [MusicSearchArtist], or `null`
     * when this entry is not an [SearchMediaType.ARTIST] with valid identity metadata.
     */
    fun toMusicSearchArtist(): MusicSearchArtist? {
        if (mediaType != SearchMediaType.ARTIST) return null
        val cleanId = providerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanName = title.trim().takeIf { it.isNotEmpty() } ?: return null
        return MusicSearchArtist(
            artistId = cleanId,
            name = cleanName,
            description = album?.trim()?.takeIf { it.isNotEmpty() },
            artworkUrl = artworkUrl?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    /**
     * Converts an album or EP history item back into a [MusicSearchAlbum], or `null`
     * when this entry is not an [SearchMediaType.ALBUM] / [SearchMediaType.EP].
     */
    fun toMusicSearchAlbum(): MusicSearchAlbum? {
        if (mediaType != SearchMediaType.ALBUM && mediaType != SearchMediaType.EP) return null
        val cleanId = providerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanTitle = title.trim().takeIf { it.isNotEmpty() } ?: return null
        return MusicSearchAlbum(
            albumId = cleanId,
            title = cleanTitle,
            releaseType = if (mediaType == SearchMediaType.EP) "EP" else "Album",
            artists = artists,
            year = album?.trim()?.takeIf { it.isNotEmpty() },
            artworkUrl = artworkUrl?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

/**
 * Persistence abstraction for Search History so Room backs production while
 * unit tests can exercise repository logic deterministically on the JVM.
 */
interface SearchHistoryStore {
    fun observeEntries(limit: Int): Flow<List<SearchHistoryEntity>>

    suspend fun entriesSnapshot(limit: Int): List<SearchHistoryEntity>

    suspend fun recordEntry(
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
    override fun observeEntries(limit: Int): Flow<List<SearchHistoryEntity>> = dao.observeAllSearchHistory(limit)

    override suspend fun entriesSnapshot(limit: Int): List<SearchHistoryEntity> = dao.allSearchHistorySnapshot(limit)

    override suspend fun recordEntry(
        entry: SearchHistoryEntity,
        maxEntries: Int,
    ) = dao.recordSearchHistoryEntry(entry, maxEntries)

    override suspend fun removeByKey(historyKey: String) = dao.deleteSearchHistory(historyKey)

    override suspend fun clear() = dao.clearSearchHistory()
}

/**
 * Owns persistent Search History business rules: playable selected tracks and
 * selected Artists/Albums/EPs, stable identity deduplication that bubbles recent
 * selections to the top, metadata preservation on duplicates, and chronological
 * trimming to [MAX_HISTORY_ENTRIES] entries.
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

    /** Observes all recent search selections ordered newest-first, capped at [maxEntries]. */
    fun observeRecentEntries(): Flow<List<SearchHistoryEntry>> =
        store
            .observeEntries(effectiveMaxEntries)
            .map { rows ->
                rows
                    .mapNotNull { it.toDomainEntryOrNull() }
                    .take(effectiveMaxEntries)
            }.flowOn(ioDispatcher)

    /** Returns a consistent one-shot snapshot of persisted Search History entries. */
    suspend fun recentEntriesSnapshot(): List<SearchHistoryEntry> =
        withContext(ioDispatcher) {
            store
                .entriesSnapshot(effectiveMaxEntries)
                .mapNotNull { it.toDomainEntryOrNull() }
                .take(effectiveMaxEntries)
        }

    /** Backwards-compatible alias for observing Search History entries. */
    fun observeRecentTracks(): Flow<List<SearchHistoryEntry>> = observeRecentEntries()

    /** Backwards-compatible alias for snapshotting Search History entries. */
    suspend fun recentTracksSnapshot(): List<SearchHistoryEntry> = recentEntriesSnapshot()

    /**
     * Records a playable [MusicSearchResult] intentionally selected for playback.
     * Rejects non-playable items, blank titles, and results lacking a stable
     * identifier without writing to storage.
     */
    suspend fun recordTrackSelection(result: MusicSearchResult): Boolean =
        persistEntity(toSearchHistoryEntityOrNull(result, clock()))

    /**
     * Records an Artist profile intentionally selected from Search results.
     */
    suspend fun recordArtistSelection(
        artist: MusicSearchArtist,
        provider: MusicProvider = MusicProvider.YOUTUBE_MUSIC,
    ): Boolean = persistEntity(toArtistHistoryEntityOrNull(artist, provider, clock()))

    /**
     * Records an Album or EP intentionally selected from Search results.
     */
    suspend fun recordAlbumSelection(
        album: MusicSearchAlbum,
        provider: MusicProvider = MusicProvider.YOUTUBE_MUSIC,
    ): Boolean = persistEntity(toAlbumHistoryEntityOrNull(album, provider, clock()))

    /**
     * Updates recency for an existing Search History item (e.g., reopening an
     * Artist or Album/EP directly from Search History).
     */
    suspend fun bumpEntry(entry: SearchHistoryEntry): Boolean {
        val cleanKey = entry.historyKey.trim()
        val cleanTitle = entry.title.trim()
        if (cleanKey.isEmpty() || cleanTitle.isEmpty()) return false
        val entity =
            SearchHistoryEntity(
                historyKey = cleanKey,
                mediaType = entry.mediaType.id,
                provider = entry.provider.id,
                entityId = entry.providerId?.trim()?.takeIf { it.isNotEmpty() },
                title = cleanTitle,
                artistsJson = encodeArtistsJson(entry.artists),
                album = entry.album?.trim()?.takeIf { it.isNotEmpty() },
                durationMs = entry.durationMs?.takeIf { it > 0L },
                artworkUrl = entry.artworkUrl?.trim()?.takeIf { it.isNotEmpty() },
                sourceUrl = entry.sourceUrl?.trim()?.takeIf { it.isNotEmpty() },
                selectedAtEpochMs = clock(),
                selectionSeq = 0L,
            )
        return persistEntity(entity)
    }

    private suspend fun persistEntity(entity: SearchHistoryEntity?): Boolean {
        val safeEntity = entity ?: return false
        return withContext(ioDispatcher) {
            writeMutex.withLock {
                store.recordEntry(safeEntity, effectiveMaxEntries)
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

    private fun toArtistHistoryEntityOrNull(
        artist: MusicSearchArtist,
        provider: MusicProvider,
        selectedAtEpochMs: Long,
    ): SearchHistoryEntity? {
        val cleanId = artist.artistId.trim()
        val cleanName = artist.name.trim()
        if (cleanId.isEmpty() || cleanName.isEmpty()) return null
        val historyKey =
            buildSearchHistoryKey(
                mediaType = SearchMediaType.ARTIST,
                provider = provider,
                providerId = cleanId,
                sourceUrl = null,
            ) ?: return null
        val artwork = artist.artworkUrl?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }
        return SearchHistoryEntity(
            historyKey = historyKey,
            mediaType = SearchMediaType.ARTIST.id,
            provider = provider.id,
            entityId = cleanId,
            title = cleanName,
            artistsJson = "[]",
            album = artist.description?.trim()?.takeIf { it.isNotEmpty() },
            durationMs = null,
            artworkUrl = artwork,
            sourceUrl = "https://music.youtube.com/channel/$cleanId",
            selectedAtEpochMs = selectedAtEpochMs,
            selectionSeq = 0L,
        )
    }

    private fun toAlbumHistoryEntityOrNull(
        album: MusicSearchAlbum,
        provider: MusicProvider,
        selectedAtEpochMs: Long,
    ): SearchHistoryEntity? {
        val cleanId = album.albumId.trim()
        val cleanTitle = album.title.trim()
        if (cleanId.isEmpty() || cleanTitle.isEmpty()) return null
        val mediaType =
            if (album.releaseType.equals("EP", ignoreCase = true)) {
                SearchMediaType.EP
            } else {
                SearchMediaType.ALBUM
            }
        val historyKey =
            buildSearchHistoryKey(
                mediaType = mediaType,
                provider = provider,
                providerId = cleanId,
                sourceUrl = null,
            ) ?: return null
        val cleanArtists = album.artists.map { it.trim() }.filter { it.isNotEmpty() }
        val artwork = album.artworkUrl?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }
        return SearchHistoryEntity(
            historyKey = historyKey,
            mediaType = mediaType.id,
            provider = provider.id,
            entityId = cleanId,
            title = cleanTitle,
            artistsJson = encodeArtistsJson(cleanArtists),
            album = album.year?.trim()?.takeIf { it.isNotEmpty() },
            durationMs = null,
            artworkUrl = artwork,
            sourceUrl = "https://music.youtube.com/browse/$cleanId",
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
