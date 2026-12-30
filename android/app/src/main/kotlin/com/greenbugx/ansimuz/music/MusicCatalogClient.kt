package com.greenbugx.ansimuz.music

import com.greenbugx.ansimuz.music.catalog.SongAboutParser
import com.greenbugx.ansimuz.playback.AnsimuzPlaybackController
import com.greenbugx.ansimuz.playback.PlaybackContextType
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueEntryOrigin
import com.greenbugx.ansimuz.playback.QueuePlaybackContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Android catalog client for YouTube Music artist browsing, album browsing,
 * and paged playlist retrieval.
 *
 * Design rules:
 * - Reuses `MusicBackendClient`'s single daemon executor (`ansimuz-music-backend`).
 * - Never blocks the Android main thread, never initializes legacy providers,
 *   and never sends large catalog payloads over MediaSession Binder extras.
 * - Uses per-family monotonic request-generation tracking and cooperative
 *   cancellation so late responses from superseded requests are marked
 *   [MusicCatalogErrorType.CANCELLED] (in-flight work completes and its stale
 *   result is discarded).
 * - Catalog-to-queue helpers preserve original track ordering, generate unique
 *   [QueueEntry.queueId] values, never pre-resolve audio streams, and report
 *   unavailable/skipped tracks explicitly.
 */
class MusicCatalogClient internal constructor(
    private val artistInvoker: (String) -> CompletableFuture<String>,
    private val artistAlbumsInvoker: (String, Int, String?, String?, String) -> CompletableFuture<String>,
    private val albumInvoker: (String) -> CompletableFuture<String>,
    private val playlistInvoker: (String, Int, Int) -> CompletableFuture<String>,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val songAboutInvoker: (String) -> CompletableFuture<SongAboutDetails> = {
        CompletableFuture.completedFuture(SongAboutDetails())
    },
    private val trackArtistsInvoker: (String) -> CompletableFuture<List<CatalogArtistRef>> = {
        CompletableFuture.completedFuture(emptyList())
    },
    private val artistByNameInvoker: (String) -> CompletableFuture<String?> = {
        CompletableFuture.completedFuture(null)
    },
    private val artistProfilesEnricher: (List<CatalogArtistRef>) -> CompletableFuture<List<CatalogArtistRef>> = {
        CompletableFuture.completedFuture(it)
    },
) {
    constructor(backend: MusicBackendClient) : this(
        artistInvoker = { id -> backend.getArtistJson(id) },
        artistAlbumsInvoker = { id, limit, browseId, params, section ->
            backend.getArtistAlbumsJson(id, limit, browseId, params, section)
        },
        albumInvoker = { id -> backend.getAlbumJson(id) },
        playlistInvoker = { id, limit, offset -> backend.getPlaylistJson(id, limit, offset) },
        timeoutMs = DEFAULT_TIMEOUT_MS,
        songAboutInvoker = { videoId -> backend.getSongAbout(videoId) },
        trackArtistsInvoker = { videoId -> backend.getTrackArtists(videoId) },
        artistByNameInvoker = { name -> backend.resolveArtistIdByName(name) },
        artistProfilesEnricher = { artists -> backend.enrichArtistProfiles(artists) },
    )

    private val artistGen = AtomicLong(0L)
    private val artistAlbumsGen = AtomicLong(0L)
    private val albumGen = AtomicLong(0L)
    private val playlistGen = AtomicLong(0L)
    private val playlistPageGen = AtomicLong(0L)

    private val activeArtistFuture = AtomicReference<CompletableFuture<String>?>(null)
    private val activeArtistAlbumsFuture = AtomicReference<CompletableFuture<String>?>(null)
    private val activeAlbumFuture = AtomicReference<CompletableFuture<String>?>(null)
    private val activePlaylistFuture = AtomicReference<CompletableFuture<String>?>(null)
    private val activePlaylistPageFuture = AtomicReference<CompletableFuture<String>?>(null)

    fun cancelActiveRequests() {
        artistGen.incrementAndGet()
        artistAlbumsGen.incrementAndGet()
        albumGen.incrementAndGet()
        playlistGen.incrementAndGet()
        playlistPageGen.incrementAndGet()
        activeArtistFuture.getAndSet(null)?.cancel(true)
        activeArtistAlbumsFuture.getAndSet(null)?.cancel(true)
        activeAlbumFuture.getAndSet(null)?.cancel(true)
        activePlaylistFuture.getAndSet(null)?.cancel(true)
        activePlaylistPageFuture.getAndSet(null)?.cancel(true)
    }

    private fun cancelActivePlaylistPages() {
        playlistPageGen.incrementAndGet()
        activePlaylistPageFuture.getAndSet(null)?.cancel(true)
    }

    fun getSongAbout(videoId: String): CompletableFuture<SongAboutDetails> {
        val cleanId = videoId.trim()
        if (cleanId.isEmpty() || validateId(cleanId, "videoId") != null) {
            return CompletableFuture.completedFuture(SongAboutDetails())
        }
        return songAboutInvoker(cleanId)
    }

    fun getTrackArtists(videoId: String): CompletableFuture<List<CatalogArtistRef>> {
        val cleanId = videoId.trim()
        if (cleanId.isEmpty() || validateId(cleanId, "videoId") != null) {
            return CompletableFuture.completedFuture(emptyList())
        }
        return trackArtistsInvoker(cleanId)
    }

    fun resolveArtistIdByName(name: String): CompletableFuture<String?> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return CompletableFuture.completedFuture(null)
        }
        return artistByNameInvoker(cleanName)
    }

    fun enrichArtistProfiles(artists: List<CatalogArtistRef>): CompletableFuture<List<CatalogArtistRef>> =
        if (artists.isEmpty()) {
            CompletableFuture.completedFuture(emptyList())
        } else {
            artistProfilesEnricher(artists)
        }

    fun getArtist(artistId: String): CompletableFuture<MusicCatalogResponse<MusicArtist>> {
        val cleanId = artistId.trim()
        validateId(cleanId, "artistId")?.let { err ->
            return CompletableFuture.completedFuture(MusicCatalogResponse(MusicProvider.YOUTUBE_MUSIC, error = err))
        }
        return executeRequest(
            genCounter = artistGen,
            activeRef = activeArtistFuture,
            invoke = { artistInvoker(cleanId) },
            parse = ::parseArtist,
        )
    }

    fun getArtistAlbums(
        artistId: String,
        limit: Int = DEFAULT_ALBUMS_LIMIT,
        browseId: String? = null,
        params: String? = null,
        section: ArtistReleaseSection = ArtistReleaseSection.ALBUMS,
    ): CompletableFuture<MusicCatalogResponse<MusicArtistReleases>> {
        val cleanArtistId = artistId.trim()
        validateId(cleanArtistId, "artistId")?.let { err ->
            return CompletableFuture.completedFuture(MusicCatalogResponse(MusicProvider.YOUTUBE_MUSIC, error = err))
        }
        if (limit !in 1..MAX_ALBUMS_LIMIT) {
            return CompletableFuture.completedFuture(
                MusicCatalogResponse(
                    MusicProvider.YOUTUBE_MUSIC,
                    error =
                        MusicCatalogError(
                            MusicCatalogErrorType.INVALID_ARGUMENT,
                            "limit must be between 1 and $MAX_ALBUMS_LIMIT.",
                        ),
                ),
            )
        }
        val cleanBrowseId = browseId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanBrowseId != null) {
            validateId(cleanBrowseId, "browseId")?.let { err ->
                return CompletableFuture.completedFuture(MusicCatalogResponse(MusicProvider.YOUTUBE_MUSIC, error = err))
            }
        }
        val cleanParams = params?.trim()?.takeIf { it.isNotEmpty() }
        return executeRequest(
            genCounter = artistAlbumsGen,
            activeRef = activeArtistAlbumsFuture,
            invoke = { artistAlbumsInvoker(cleanArtistId, limit, cleanBrowseId, cleanParams, section.id) },
            parse = ::parseArtistReleases,
        )
    }

    fun getAlbum(albumId: String): CompletableFuture<MusicCatalogResponse<MusicAlbum>> {
        val cleanId = albumId.trim()
        validateId(cleanId, "albumId")?.let { err ->
            return CompletableFuture.completedFuture(MusicCatalogResponse(MusicProvider.YOUTUBE_MUSIC, error = err))
        }
        return executeRequest(
            genCounter = albumGen,
            activeRef = activeAlbumFuture,
            invoke = { albumInvoker(cleanId) },
            parse = ::parseAlbum,
        )
    }

    fun getPlaylist(
        playlistId: String,
        limit: Int = DEFAULT_PLAYLIST_PAGE_LIMIT,
        offset: Int = 0,
    ): CompletableFuture<MusicCatalogResponse<MusicPlaylist>> =
        getPlaylistInternal(playlistId, limit, offset, isPage = false)

    /**
     * Requests a playlist page using an independent cancellation slot so loading
     * page 2+ never cancels (or is cancelled by) initial playlist details.
     */
    fun getPlaylistPage(
        playlistId: String,
        limit: Int = DEFAULT_PLAYLIST_PAGE_LIMIT,
        offset: Int = 0,
    ): CompletableFuture<MusicCatalogResponse<MusicPlaylist>> =
        getPlaylistInternal(playlistId, limit, offset, isPage = true)

    private fun getPlaylistInternal(
        playlistId: String,
        limit: Int,
        offset: Int,
        isPage: Boolean,
    ): CompletableFuture<MusicCatalogResponse<MusicPlaylist>> {
        val cleanId = playlistId.trim()
        validateId(cleanId, "playlistId")?.let { err ->
            return CompletableFuture.completedFuture(MusicCatalogResponse(MusicProvider.YOUTUBE_MUSIC, error = err))
        }
        if (limit !in 1..MAX_PLAYLIST_PAGE_LIMIT) {
            return CompletableFuture.completedFuture(
                MusicCatalogResponse(
                    MusicProvider.YOUTUBE_MUSIC,
                    error =
                        MusicCatalogError(
                            MusicCatalogErrorType.INVALID_ARGUMENT,
                            "limit must be between 1 and $MAX_PLAYLIST_PAGE_LIMIT.",
                        ),
                ),
            )
        }
        if (offset !in 0..50_000) {
            return CompletableFuture.completedFuture(
                MusicCatalogResponse(
                    MusicProvider.YOUTUBE_MUSIC,
                    error =
                        MusicCatalogError(
                            MusicCatalogErrorType.INVALID_ARGUMENT,
                            "offset must be between 0 and 50000.",
                        ),
                ),
            )
        }
        if (!isPage) {
            cancelActivePlaylistPages()
        }
        return executeRequest(
            genCounter = if (isPage) playlistPageGen else playlistGen,
            activeRef = if (isPage) activePlaylistPageFuture else activePlaylistFuture,
            invoke = { playlistInvoker(cleanId, limit, offset) },
            parse = ::parsePlaylist,
        )
    }

    // Catalog-to-Queue integration

    fun playCatalogTracks(
        tracks: List<MusicCatalogTrack>,
        startTrackIndex: Int,
        controller: AnsimuzPlaybackController,
        contextType: PlaybackContextType = PlaybackContextType.MANUAL_QUEUE,
        sourceId: String? = null,
    ): CompletableFuture<CatalogQueueResult> =
        replaceQueueWithTracks(
            tracks = tracks,
            controller = controller,
            startTrackIndex = startTrackIndex,
            autoPlay = true,
            contextType = contextType,
            sourceId = sourceId,
        )

    fun playCatalogTrack(
        track: MusicCatalogTrack,
        controller: AnsimuzPlaybackController,
        contextType: PlaybackContextType = PlaybackContextType.STANDALONE_SONG,
        sourceId: String? = null,
    ): CompletableFuture<Unit> {
        val raw =
            track.toQueueEntry() ?: return failedCatalogFuture(
                MusicCatalogErrorType.TRACK_UNAVAILABLE,
                track.unavailableReason ?: "Selected catalog track is unavailable for playback.",
            )
        val entry =
            if (contextType.isProtectedCollection) {
                raw.copy(origin = QueueEntryOrigin.COLLECTION)
            } else {
                raw
            }
        val playbackContext =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = track.providerId ?: entry.mediaId,
                sourceId = sourceId,
            )
        return controller.replaceQueue(
            entries = listOf(entry),
            startIndex = 0,
            autoPlay = true,
            playbackContext = playbackContext,
        )
    }

    fun addAlbumToQueue(
        album: MusicAlbum,
        controller: AnsimuzPlaybackController,
    ): CompletableFuture<CatalogQueueResult> =
        addTracksToQueue(
            tracks = album.tracks,
            controller = controller,
            contextType = PlaybackContextType.ALBUM,
            sourceId = album.albumId,
        )

    fun replaceQueueWithAlbum(
        album: MusicAlbum,
        controller: AnsimuzPlaybackController,
        startTrackIndex: Int = 0,
        autoPlay: Boolean = true,
        shuffleEnabled: Boolean? = null,
    ): CompletableFuture<CatalogQueueResult> =
        replaceQueueWithTracks(
            tracks = album.tracks,
            controller = controller,
            startTrackIndex = startTrackIndex,
            autoPlay = autoPlay,
            shuffleEnabled = shuffleEnabled,
            contextType = PlaybackContextType.ALBUM,
            sourceId = album.albumId,
        )

    fun addPlaylistToQueue(
        playlist: MusicPlaylist,
        controller: AnsimuzPlaybackController,
    ): CompletableFuture<CatalogQueueResult> =
        addTracksToQueue(
            tracks = playlist.tracks,
            controller = controller,
            contextType = PlaybackContextType.PLAYLIST,
            sourceId = playlist.playlistId,
        )

    fun replaceQueueWithPlaylist(
        playlist: MusicPlaylist,
        controller: AnsimuzPlaybackController,
        startTrackIndex: Int = 0,
        autoPlay: Boolean = true,
        shuffleEnabled: Boolean? = null,
    ): CompletableFuture<CatalogQueueResult> =
        replaceQueueWithTracks(
            tracks = playlist.tracks,
            controller = controller,
            startTrackIndex = startTrackIndex,
            autoPlay = autoPlay,
            shuffleEnabled = shuffleEnabled,
            contextType = PlaybackContextType.PLAYLIST,
            sourceId = playlist.playlistId,
        )

    private fun convertTracks(
        tracks: List<MusicCatalogTrack>,
        origin: QueueEntryOrigin,
    ): Pair<List<QueueEntry>, List<SkippedCatalogTrack>> {
        val entries = ArrayList<QueueEntry>(tracks.size)
        val skipped = ArrayList<SkippedCatalogTrack>()
        for ((index, track) in tracks.withIndex()) {
            val raw = track.toQueueEntry()
            if (raw != null) {
                entries.add(if (raw.origin == origin) raw else raw.copy(origin = origin))
            } else {
                skipped.add(
                    SkippedCatalogTrack(
                        position = index,
                        title = track.title,
                        providerId = track.providerId,
                        reason = track.unavailableReason ?: "Track is unavailable for playback.",
                    ),
                )
            }
        }
        return entries to skipped
    }

    private fun addTracksToQueue(
        tracks: List<MusicCatalogTrack>,
        controller: AnsimuzPlaybackController,
        contextType: PlaybackContextType = PlaybackContextType.MANUAL_QUEUE,
        sourceId: String? = null,
    ): CompletableFuture<CatalogQueueResult> {
        val origin =
            if (contextType.isProtectedCollection) {
                QueueEntryOrigin.COLLECTION
            } else {
                QueueEntryOrigin.MANUAL
            }
        val (entries, skipped) = convertTracks(tracks, origin)
        if (entries.isEmpty()) {
            return CompletableFuture.completedFuture(CatalogQueueResult(addedCount = 0, skippedTracks = skipped))
        }
        val hint =
            QueuePlaybackContext.create(
                type = contextType,
                initialSeedVideoId = entries.firstOrNull()?.mediaId,
                sourceId = sourceId,
            )
        return controller.addQueueEntries(entries, contextHint = hint).thenApply {
            CatalogQueueResult(addedCount = entries.size, skippedTracks = skipped)
        }
    }

    private fun replaceQueueWithTracks(
        tracks: List<MusicCatalogTrack>,
        controller: AnsimuzPlaybackController,
        startTrackIndex: Int,
        autoPlay: Boolean,
        shuffleEnabled: Boolean? = null,
        contextType: PlaybackContextType = PlaybackContextType.MANUAL_QUEUE,
        sourceId: String? = null,
    ): CompletableFuture<CatalogQueueResult> {
        if (tracks.isEmpty()) {
            return controller.clearQueue().thenApply { CatalogQueueResult(addedCount = 0) }
        }
        if (startTrackIndex !in tracks.indices) {
            return failedCatalogFuture(
                MusicCatalogErrorType.INVALID_ARGUMENT,
                "startTrackIndex ($startTrackIndex) is out of range.",
            )
        }

        val origin =
            if (contextType.isProtectedCollection) {
                QueueEntryOrigin.COLLECTION
            } else {
                QueueEntryOrigin.DEFAULT
            }
        val entries = ArrayList<QueueEntry>(tracks.size)
        val skipped = ArrayList<SkippedCatalogTrack>()
        var mappedStartIndex = -1

        for ((index, track) in tracks.withIndex()) {
            val raw = track.toQueueEntry()
            if (raw != null) {
                val entry = if (raw.origin == origin) raw else raw.copy(origin = origin)
                if (index == startTrackIndex) {
                    mappedStartIndex = entries.size
                }
                entries.add(entry)
            } else {
                skipped.add(
                    SkippedCatalogTrack(
                        position = index,
                        title = track.title,
                        providerId = track.providerId,
                        reason = track.unavailableReason ?: "Track is unavailable for playback.",
                    ),
                )
            }
        }

        if (entries.isEmpty()) {
            return failedCatalogFuture(
                MusicCatalogErrorType.TRACK_UNAVAILABLE,
                "No playable tracks are available in this catalog item.",
            )
        }
        if (mappedStartIndex < 0) {
            return failedCatalogFuture(
                MusicCatalogErrorType.TRACK_UNAVAILABLE,
                "Selected starting track is unavailable for playback.",
            )
        }
        val effectiveType =
            if (entries.size == 1 && !contextType.isProtectedCollection) {
                PlaybackContextType.STANDALONE_SONG
            } else {
                contextType
            }
        val playbackContext =
            QueuePlaybackContext.create(
                type = effectiveType,
                initialSeedVideoId = entries[mappedStartIndex].mediaId,
                sourceId = sourceId,
            )
        return controller
            .replaceQueue(
                entries,
                startIndex = mappedStartIndex,
                autoPlay = autoPlay,
                shuffleEnabled = shuffleEnabled,
                playbackContext = playbackContext,
            ).thenApply {
                CatalogQueueResult(addedCount = entries.size, skippedTracks = skipped)
            }
    }

    private fun <T> failedCatalogFuture(
        type: MusicCatalogErrorType,
        message: String,
    ): CompletableFuture<T> =
        CompletableFuture<T>().apply {
            completeExceptionally(MusicCatalogException(MusicCatalogError(type, message)))
        }

    private fun <T> executeRequest(
        genCounter: AtomicLong,
        activeRef: AtomicReference<CompletableFuture<String>?>,
        invoke: () -> CompletableFuture<String>,
        parse: (JSONObject) -> MusicCatalogResponse<T>,
    ): CompletableFuture<MusicCatalogResponse<T>> {
        val requestId = genCounter.incrementAndGet()
        activeRef.getAndSet(null)?.cancel(true)

        val resultFuture = CompletableFuture<MusicCatalogResponse<T>>()
        val settled = AtomicBoolean(false)
        val backendFuture = invoke()
        activeRef.set(backendFuture)

        val timeoutTask =
            timeoutScheduler.schedule(
                {
                    if (settled.compareAndSet(false, true)) {
                        backendFuture.cancel(true)
                        activeRef.compareAndSet(backendFuture, null)
                        resultFuture.complete(
                            MusicCatalogResponse(
                                provider = MusicProvider.YOUTUBE_MUSIC,
                                error =
                                    MusicCatalogError(
                                        MusicCatalogErrorType.TIMEOUT,
                                        "Catalog request timed out after ${timeoutMs}ms.",
                                    ),
                            ),
                        )
                    }
                },
                timeoutMs,
                TimeUnit.MILLISECONDS,
            )

        backendFuture.whenComplete { rawJson, throwable ->
            timeoutTask.cancel(false)
            activeRef.compareAndSet(backendFuture, null)
            if (!settled.compareAndSet(false, true)) return@whenComplete

            if (requestId != genCounter.get() || backendFuture.isCancelled) {
                resultFuture.complete(
                    MusicCatalogResponse(
                        provider = MusicProvider.YOUTUBE_MUSIC,
                        error =
                            MusicCatalogError(
                                MusicCatalogErrorType.CANCELLED,
                                "Catalog request was cancelled or superseded.",
                            ),
                    ),
                )
                return@whenComplete
            }

            val response =
                if (throwable != null) {
                    MusicCatalogResponse(
                        provider = MusicProvider.YOUTUBE_MUSIC,
                        error = mapThrowable(throwable),
                    )
                } else {
                    parseEnvelope(rawJson, parse)
                }
            resultFuture.complete(response)
        }
        return resultFuture
    }

    private fun <T> parseEnvelope(
        rawJson: String,
        parse: (JSONObject) -> MusicCatalogResponse<T>,
    ): MusicCatalogResponse<T> {
        val json =
            try {
                JSONObject(rawJson)
            } catch (_: Exception) {
                return MusicCatalogResponse(
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    error =
                        MusicCatalogError(
                            MusicCatalogErrorType.MALFORMED_RESPONSE,
                            "Music backend returned invalid JSON.",
                        ),
                )
            }
        if (!json.optBoolean("ok", false)) {
            val providerErrorType = json.optString("errorType").takeIf { it.isNotBlank() }
            val message = sanitizeMessage(json.optString("error"))
            return MusicCatalogResponse(
                provider = MusicProvider.YOUTUBE_MUSIC,
                error =
                    MusicCatalogError(
                        errorType = mapProviderErrorType(providerErrorType),
                        message = message,
                        providerErrorName = providerErrorType,
                    ),
            )
        }
        return try {
            parse(json)
        } catch (_: Exception) {
            MusicCatalogResponse(
                provider = MusicProvider.YOUTUBE_MUSIC,
                error =
                    MusicCatalogError(
                        MusicCatalogErrorType.MALFORMED_RESPONSE,
                        "Catalog response was missing expected fields.",
                    ),
            )
        }
    }

    private fun parseArtist(json: JSONObject): MusicCatalogResponse<MusicArtist> {
        val obj = json.getJSONObject("artist")
        val artist =
            MusicArtist(
                provider = MusicProvider.YOUTUBE_MUSIC,
                artistId = obj.requireNonBlank("artistId"),
                name = obj.requireNonBlank("name"),
                description = obj.optNullable("description"),
                subscribers = obj.optNullable("subscribers"),
                monthlyListeners = obj.optNullable("monthlyListeners"),
                views = obj.optNullable("views"),
                artworkUrl = obj.optHttpsUrl("artworkUrl"),
                sourceUrl = obj.optHttpsUrl("sourceUrl"),
                topTracks = parseTracks(obj.optJSONArray("topTracks")),
                songsPlaylistId = obj.optNullable("songsPlaylistId"),
                eps = parseAlbumSummaries(obj.optJSONArray("eps")),
                epsBrowseId = obj.optNullable("epsBrowseId"),
                epsParams = obj.optNullable("epsParams"),
                albums = parseAlbumSummaries(obj.optJSONArray("albums")),
                albumsBrowseId = obj.optNullable("albumsBrowseId"),
                albumsParams = obj.optNullable("albumsParams"),
                singles = parseAlbumSummaries(obj.optJSONArray("singles")),
                singlesBrowseId = obj.optNullable("singlesBrowseId"),
                singlesParams = obj.optNullable("singlesParams"),
            )
        return MusicCatalogResponse(
            provider = MusicProvider.YOUTUBE_MUSIC,
            data = artist,
            elapsedMs = json.optLong("elapsedMs", 0L).coerceAtLeast(0L),
            normalizationMs = json.optLong("normalizationMs", 0L).coerceAtLeast(0L),
        )
    }

    private fun parseArtistReleases(json: JSONObject): MusicCatalogResponse<MusicArtistReleases> {
        val section =
            when (json.optString("section")) {
                ArtistReleaseSection.EPS.id -> ArtistReleaseSection.EPS
                ArtistReleaseSection.SINGLES.id -> ArtistReleaseSection.SINGLES
                else -> ArtistReleaseSection.ALBUMS
            }
        val items = parseAlbumSummaries(json.optJSONArray("items"))
        return MusicCatalogResponse(
            provider = MusicProvider.YOUTUBE_MUSIC,
            data =
                MusicArtistReleases(
                    artistId = json.requireNonBlank("artistId"),
                    section = section,
                    items = items,
                    itemCount = items.size,
                ),
            elapsedMs = json.optLong("elapsedMs", 0L).coerceAtLeast(0L),
            normalizationMs = json.optLong("normalizationMs", 0L).coerceAtLeast(0L),
        )
    }

    private fun parseAlbum(json: JSONObject): MusicCatalogResponse<MusicAlbum> {
        val obj = json.getJSONObject("album")
        val albumArtists = parseArtistRefs(obj.optJSONArray("artists"))
        val tracks = parseTracks(obj.optJSONArray("tracks"), fallbackArtists = albumArtists)
        val album =
            MusicAlbum(
                provider = MusicProvider.YOUTUBE_MUSIC,
                albumId = obj.requireNonBlank("albumId"),
                title = obj.requireNonBlank("title"),
                type = obj.optNullable("type"),
                description = obj.optNullable("description"),
                year = obj.optNullable("year"),
                artists = albumArtists,
                artworkUrl = obj.optHttpsUrl("artworkUrl"),
                audioPlaylistId = obj.optNullable("audioPlaylistId"),
                trackCount = obj.optInt("trackCount", tracks.size).coerceAtLeast(0),
                durationMs = obj.optPositiveLong("durationMs"),
                sourceUrl = obj.optHttpsUrl("sourceUrl"),
                tracks = tracks,
            )
        return MusicCatalogResponse(
            provider = MusicProvider.YOUTUBE_MUSIC,
            data = album,
            elapsedMs = json.optLong("elapsedMs", 0L).coerceAtLeast(0L),
            normalizationMs = json.optLong("normalizationMs", 0L).coerceAtLeast(0L),
        )
    }

    private fun parsePlaylist(json: JSONObject): MusicCatalogResponse<MusicPlaylist> {
        val obj = json.getJSONObject("playlist")
        val tracks = parseTracks(obj.optJSONArray("tracks"))
        val playlist =
            MusicPlaylist(
                provider = MusicProvider.YOUTUBE_MUSIC,
                playlistId = obj.requireNonBlank("playlistId"),
                title = obj.requireNonBlank("title"),
                owner = obj.optNullable("owner"),
                description = obj.optNullable("description"),
                privacy = obj.optNullable("privacy"),
                artworkUrl = obj.optHttpsUrl("artworkUrl"),
                trackCount = obj.optInt("trackCount", tracks.size).coerceAtLeast(0),
                durationMs = obj.optPositiveLong("durationMs"),
                sourceUrl = obj.optHttpsUrl("sourceUrl"),
                offset = obj.optInt("offset", 0).coerceAtLeast(0),
                pageLimit = obj.optInt("pageLimit", DEFAULT_PLAYLIST_PAGE_LIMIT).coerceAtLeast(1),
                hasMore = obj.optBoolean("hasMore", false),
                nextOffset =
                    if (obj.has("nextOffset") && !obj.isNull("nextOffset")) {
                        obj.optInt("nextOffset").takeIf { it >= 0 }
                    } else {
                        null
                    },
                tracks = tracks,
            )
        return MusicCatalogResponse(
            provider = MusicProvider.YOUTUBE_MUSIC,
            data = playlist,
            elapsedMs = json.optLong("elapsedMs", 0L).coerceAtLeast(0L),
            normalizationMs = json.optLong("normalizationMs", 0L).coerceAtLeast(0L),
        )
    }

    private fun parseArtistRefs(arr: JSONArray?): List<CatalogArtistRef> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val name = item.optNullable("name") ?: continue
                add(CatalogArtistRef(name = name, artistId = item.optNullable("id")))
            }
        }
    }

    private fun parseAlbumSummaries(arr: JSONArray?): List<MusicAlbumSummary> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val title = item.optNullable("title") ?: continue
                add(
                    MusicAlbumSummary(
                        provider = MusicProvider.YOUTUBE_MUSIC,
                        albumId = item.optNullable("albumId"),
                        title = title,
                        type = item.optNullable("type"),
                        year = item.optNullable("year"),
                        artists = parseArtistRefs(item.optJSONArray("artists")),
                        artworkUrl = item.optHttpsUrl("artworkUrl"),
                        audioPlaylistId = item.optNullable("audioPlaylistId"),
                        sourceUrl = item.optHttpsUrl("sourceUrl"),
                    ),
                )
            }
        }
    }

    private fun parseTracks(
        arr: JSONArray?,
        fallbackArtists: List<CatalogArtistRef> = emptyList(),
    ): List<MusicCatalogTrack> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val title = item.optNullable("title") ?: continue
                val sourceUrl = item.optHttpsUrl("sourceUrl")
                val rawPlayable = item.optString("playability") == "PLAYABLE"
                val playability =
                    if (rawPlayable && sourceUrl != null) {
                        TrackPlayability.PLAYABLE
                    } else {
                        TrackPlayability.METADATA_ONLY
                    }
                val rawArtists = parseArtistRefs(item.optJSONArray("artists"))
                val extractedPlayCount =
                    item
                        .optNullable("playCount")
                        ?.let { SongAboutParser.normalizePlayCount(it) }
                        ?: rawArtists
                            .firstOrNull {
                                it.artistId.isNullOrBlank() && SongAboutParser.isPlayOrViewCountText(it.name)
                            }?.name
                            ?.let { SongAboutParser.normalizePlayCount(it) }
                val parsedArtists =
                    rawArtists
                        .filterNot { it.artistId.isNullOrBlank() && SongAboutParser.isPlayOrViewCountText(it.name) }
                add(
                    MusicCatalogTrack(
                        provider = MusicProvider.YOUTUBE_MUSIC,
                        providerId = item.optNullable("providerId"),
                        setVideoId = item.optNullable("setVideoId"),
                        title = title,
                        artists = parsedArtists.ifEmpty { fallbackArtists },
                        album = item.optNullable("album"),
                        albumId = item.optNullable("albumId"),
                        durationMs = item.optPositiveLong("durationMs"),
                        artworkUrl = item.optHttpsUrl("artworkUrl"),
                        sourceUrl = sourceUrl,
                        position = item.optInt("position", i).coerceAtLeast(0),
                        trackNumber = item.optPositiveInt("trackNumber"),
                        playCount = extractedPlayCount,
                        playability = playability,
                        unavailableReason = item.optNullable("unavailableReason"),
                    ),
                )
            }
        }
    }

    private fun validateId(
        id: String,
        fieldName: String,
    ): MusicCatalogError? {
        if (id.isEmpty() ||
            id.length > MAX_ID_LENGTH ||
            id.any { it.code <= 0x20 || it.code == 0x7F || it in "/\\?#" }
        ) {
            return MusicCatalogError(
                MusicCatalogErrorType.INVALID_ID,
                "Invalid $fieldName.",
            )
        }
        return null
    }

    private fun mapThrowable(error: Throwable): MusicCatalogError {
        val cause = (error as? java.util.concurrent.CompletionException)?.cause ?: error
        if (cause is MusicBackendException) {
            val type =
                when (cause.errorType) {
                    MusicBackendErrorType.NETWORK_ERROR -> MusicCatalogErrorType.NETWORK_ERROR
                    MusicBackendErrorType.RATE_LIMITED -> MusicCatalogErrorType.RATE_LIMITED
                    MusicBackendErrorType.INVALID_URL -> MusicCatalogErrorType.INVALID_ID
                    else -> MusicCatalogErrorType.PROVIDER_INIT_FAILED
                }
            return MusicCatalogError(type, sanitizeMessage(cause.message ?: "Catalog error."), cause.providerErrorName)
        }
        return MusicCatalogError(
            MusicCatalogErrorType.UNEXPECTED_ERROR,
            "Catalog request failed unexpectedly.",
            cause::class.java.simpleName,
        )
    }

    private fun mapProviderErrorType(providerErrorType: String?): MusicCatalogErrorType =
        when (providerErrorType) {
            "InvalidCatalogIdError" -> MusicCatalogErrorType.INVALID_ID
            "ValueError" -> MusicCatalogErrorType.INVALID_ARGUMENT
            "CatalogUnavailableError", "TrackNotFoundError" -> MusicCatalogErrorType.UNAVAILABLE
            "NetworkError" -> MusicCatalogErrorType.NETWORK_ERROR
            "RateLimitError" -> MusicCatalogErrorType.RATE_LIMITED
            "ProviderError" -> MusicCatalogErrorType.MALFORMED_RESPONSE
            "ModuleNotFoundError", "ImportError" -> MusicCatalogErrorType.UNSUPPORTED_OPERATION
            else -> MusicCatalogErrorType.UNEXPECTED_ERROR
        }

    private fun sanitizeMessage(raw: String): String {
        val cleaned = raw.replace(URL_REGEX, "<url>").replace(Regex("\\s+"), " ").trim()
        return if (cleaned.isEmpty()) "Catalog request failed." else cleaned.take(240)
    }

    private fun JSONObject.optNullable(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.optHttpsUrl(key: String): String? = optNullable(key)?.takeIf { it.startsWith("https://") }

    private fun JSONObject.requireNonBlank(key: String): String =
        optNullable(key) ?: error("Missing required field '$key'.")

    private fun JSONObject.optPositiveLong(key: String): Long? =
        if (has(key) && !isNull(key)) optLong(key).takeIf { it > 0L } else null

    private fun JSONObject.optPositiveInt(key: String): Int? =
        if (has(key) && !isNull(key)) optInt(key).takeIf { it > 0 } else null

    companion object {
        const val MAX_ID_LENGTH = 200
        const val DEFAULT_ALBUMS_LIMIT = 20
        const val MAX_ALBUMS_LIMIT = 100
        const val DEFAULT_PLAYLIST_PAGE_LIMIT = 100
        const val MAX_PLAYLIST_PAGE_LIMIT = 200
        const val DEFAULT_TIMEOUT_MS = 25_000L

        private val URL_REGEX = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

        private val timeoutScheduler: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "ansimuz-catalog-timeout").apply { isDaemon = true }
            }
    }
}
