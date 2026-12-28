package com.greenbugx.ansimuz.library

import android.content.Context
import android.net.Uri
import com.greenbugx.ansimuz.history.CustomPlaylistEntity
import com.greenbugx.ansimuz.history.CustomPlaylistTrackEntity
import com.greenbugx.ansimuz.history.LikedAlbumEntity
import com.greenbugx.ansimuz.history.LikedPlaylistEntity
import com.greenbugx.ansimuz.history.LikedSongEntity
import com.greenbugx.ansimuz.history.ListeningHistoryDao
import com.greenbugx.ansimuz.music.CatalogArtistRef
import com.greenbugx.ansimuz.music.MusicAlbum
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.MusicPlaylist
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.TrackPlayability
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.ui.state.HomeFeedItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.random.Random

data class LibraryTrackItem(
    val trackKey: String,
    val videoId: String?,
    val title: String,
    val artist: String,
    val album: String? = null,
    val artworkUrl: String? = null,
    val sourceUrl: String? = null,
    val durationMs: Long? = null,
) {
    fun toCatalogTrack(position: Int = 0): MusicCatalogTrack {
        val resolvedUrl =
            sourceUrl?.takeIf { it.isNotBlank() }
                ?: videoId?.takeIf { it.isNotBlank() }?.let { "https://www.youtube.com/watch?v=$it" }
        val playable = !resolvedUrl.isNullOrBlank()
        return MusicCatalogTrack(
            provider = MusicProvider.YOUTUBE_MUSIC,
            providerId = videoId,
            title = title,
            artists = artist.takeIf { it.isNotBlank() }?.let { listOf(CatalogArtistRef(it)) } ?: emptyList(),
            album = album,
            durationMs = durationMs,
            artworkUrl = artworkUrl,
            sourceUrl = resolvedUrl,
            position = position,
            playability = if (playable) TrackPlayability.PLAYABLE else TrackPlayability.METADATA_ONLY,
            unavailableReason = if (playable) null else "This track cannot be played.",
        )
    }

    fun toQueueEntry(): QueueEntry? = toCatalogTrack().toQueueEntry()
}

data class CustomPlaylist(
    val playlistId: String,
    val name: String,
    val customCoverUri: String?,
    val gradientIndex: Int,
    val tracks: List<LibraryTrackItem>,
    val collageCovers: List<String>,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

data class LikedAlbumItem(
    val albumId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    val year: String?,
    val trackCount: Int?,
)

data class LikedPlaylistItem(
    val playlistId: String,
    val title: String,
    val owner: String?,
    val artworkUrl: String?,
    val trackCount: Int?,
)

/**
 * Room-backed repository for Library state: Liked Songs, user-created custom
 * playlists, Liked Albums, and Liked Playlists.
 */
class LibraryRepository(
    private val dao: ListeningHistoryDao,
    private val appContext: Context,
) {
    val likedSongs: Flow<List<LibraryTrackItem>> =
        dao.observeLikedSongs().map { rows ->
            rows.map { row ->
                LibraryTrackItem(
                    trackKey = row.trackKey,
                    videoId = row.videoId,
                    title = row.title,
                    artist = row.artist,
                    album = row.album,
                    artworkUrl = row.artworkUrl,
                    sourceUrl = row.sourceUrl,
                    durationMs = row.durationMs,
                )
            }
        }

    val customPlaylists: Flow<List<CustomPlaylist>> =
        combine(
            dao.observeCustomPlaylists(),
            dao.observeAllCustomPlaylistTracks(),
        ) { playlists, allTracks ->
            val tracksByPlaylist = allTracks.groupBy { it.playlistId }
            playlists.map { pl ->
                val items =
                    tracksByPlaylist[pl.playlistId].orEmpty().map { row ->
                        LibraryTrackItem(
                            trackKey = row.trackKey,
                            videoId = row.videoId,
                            title = row.title,
                            artist = row.artist,
                            album = row.album,
                            artworkUrl = row.artworkUrl,
                            sourceUrl = row.sourceUrl,
                            durationMs = row.durationMs,
                        )
                    }
                CustomPlaylist(
                    playlistId = pl.playlistId,
                    name = pl.name,
                    customCoverUri = pl.customCoverPath,
                    gradientIndex = pl.gradientIndex,
                    tracks = items,
                    collageCovers =
                        if (pl.customCoverPath == null) {
                            computeCollageCovers(items)
                        } else {
                            emptyList()
                        },
                    createdAtEpochMs = pl.createdAtEpochMs,
                    updatedAtEpochMs = pl.updatedAtEpochMs,
                )
            }
        }

    val likedAlbums: Flow<List<LikedAlbumItem>> =
        dao.observeLikedAlbums().map { rows ->
            rows.map { row ->
                LikedAlbumItem(
                    albumId = row.albumId,
                    title = row.title,
                    artist = row.artist,
                    artworkUrl = row.artworkUrl,
                    year = row.year,
                    trackCount = row.trackCount,
                )
            }
        }

    val likedPlaylists: Flow<List<LikedPlaylistItem>> =
        dao.observeLikedPlaylists().map { rows ->
            rows.map { row ->
                LikedPlaylistItem(
                    playlistId = row.playlistId,
                    title = row.title,
                    owner = row.owner,
                    artworkUrl = row.artworkUrl,
                    trackCount = row.trackCount,
                )
            }
        }

    suspend fun setSongLiked(
        track: LibraryTrackItem,
        liked: Boolean,
    ) {
        if (liked) {
            dao.upsertLikedSong(
                LikedSongEntity(
                    trackKey = track.trackKey,
                    videoId = track.videoId,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    artworkUrl = track.artworkUrl,
                    sourceUrl = track.sourceUrl,
                    durationMs = track.durationMs,
                    likedAtEpochMs = System.currentTimeMillis(),
                ),
            )
        } else {
            dao.deleteLikedSong(track.trackKey)
        }
    }

    suspend fun createCustomPlaylist(
        name: String,
        pickedCoverUri: Uri?,
        gradientIndex: Int = Random.nextInt(GRADIENT_COUNT),
    ): CustomPlaylist {
        val cleanName = name.trim()
        val playlistId = "custom:${UUID.randomUUID()}"
        val now = System.currentTimeMillis()
        val storedCover =
            pickedCoverUri?.let { uri ->
                copyPickedCoverToStorage(playlistId, uri)
            }
        val entity =
            CustomPlaylistEntity(
                playlistId = playlistId,
                name = cleanName,
                customCoverPath = storedCover,
                gradientIndex = gradientIndex.mod(GRADIENT_COUNT),
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            )
        dao.upsertCustomPlaylist(entity)
        return CustomPlaylist(
            playlistId = playlistId,
            name = cleanName,
            customCoverUri = storedCover,
            gradientIndex = entity.gradientIndex,
            tracks = emptyList(),
            collageCovers = emptyList(),
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
    }

    suspend fun addTrackToCustomPlaylist(
        playlistId: String,
        track: LibraryTrackItem,
    ): Boolean {
        val now = System.currentTimeMillis()
        return dao.addTrackToCustomPlaylist(
            track =
                CustomPlaylistTrackEntity(
                    playlistId = playlistId,
                    trackKey = track.trackKey,
                    videoId = track.videoId,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    artworkUrl = track.artworkUrl,
                    sourceUrl = track.sourceUrl,
                    durationMs = track.durationMs,
                    position = 0,
                    addedAtEpochMs = now,
                ),
            nowMs = now,
        )
    }

    suspend fun removeTrackFromCustomPlaylist(
        playlistId: String,
        trackKey: String,
    ) {
        dao.removeTrackFromCustomPlaylist(playlistId, trackKey)
    }

    suspend fun deleteCustomPlaylist(
        playlistId: String,
        coverUri: String?,
    ) {
        dao.deleteCustomPlaylistWithTracks(playlistId)
        if (!coverUri.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val path = Uri.parse(coverUri).path
                    if (!path.isNullOrBlank()) File(path).delete()
                }
            }
        }
    }

    suspend fun setAlbumLiked(
        album: LikedAlbumItem,
        liked: Boolean,
    ) {
        if (liked) {
            dao.upsertLikedAlbum(
                LikedAlbumEntity(
                    albumId = album.albumId,
                    title = album.title,
                    artist = album.artist,
                    artworkUrl = album.artworkUrl,
                    year = album.year,
                    trackCount = album.trackCount,
                    likedAtEpochMs = System.currentTimeMillis(),
                ),
            )
        } else {
            dao.deleteLikedAlbum(album.albumId)
        }
    }

    suspend fun setPlaylistLiked(
        playlist: LikedPlaylistItem,
        liked: Boolean,
    ) {
        if (liked) {
            dao.upsertLikedPlaylist(
                LikedPlaylistEntity(
                    playlistId = playlist.playlistId,
                    title = playlist.title,
                    owner = playlist.owner,
                    artworkUrl = playlist.artworkUrl,
                    trackCount = playlist.trackCount,
                    likedAtEpochMs = System.currentTimeMillis(),
                ),
            )
        } else {
            dao.deleteLikedPlaylist(playlist.playlistId)
        }
    }

    private suspend fun copyPickedCoverToStorage(
        playlistId: String,
        sourceUri: Uri,
    ): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(appContext.filesDir, COVER_DIR_NAME).apply { mkdirs() }
                val safeId = playlistId.replace(Regex("[^A-Za-z0-9_-]"), "_")
                val outFile = File(dir, "${safeId}_${System.currentTimeMillis()}.jpg")
                val input = appContext.contentResolver.openInputStream(sourceUri) ?: return@runCatching null
                input.use { stream ->
                    outFile.outputStream().use { out ->
                        val buffer = ByteArray(8_192)
                        var copied = 0L
                        while (true) {
                            val read = stream.read(buffer)
                            if (read <= 0) break
                            copied += read
                            if (copied > MAX_COVER_BYTES) {
                                outFile.delete()
                                return@runCatching null
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                }
                Uri.fromFile(outFile).toString()
            }.getOrNull()
        }

    companion object {
        const val GRADIENT_COUNT = 8
        private const val COVER_DIR_NAME = "playlist_covers"
        private const val MAX_COVER_BYTES = 12L * 1024L * 1024L

        /**
         * Returns 4 cover URLs for a custom playlist's 2x2 collage once it
         * contains at least 4 songs with artwork, or empty otherwise so the
         * playlist keeps its gradient background.
         */
        fun computeCollageCovers(tracks: List<LibraryTrackItem>): List<String> {
            if (tracks.size < 4) return emptyList()
            val withArtwork = tracks.mapNotNull { it.artworkUrl?.trim()?.takeIf { url -> url.isNotEmpty() } }
            if (withArtwork.isEmpty()) return emptyList()
            val distinct = withArtwork.distinct()
            if (distinct.size >= 4) return distinct.take(4)
            if (withArtwork.size >= 4) return withArtwork.take(4)
            return emptyList()
        }

        fun fromSearchResult(
            trackKey: String,
            result: MusicSearchResult,
        ): LibraryTrackItem =
            LibraryTrackItem(
                trackKey = trackKey,
                videoId = result.providerId,
                title = result.title,
                artist = result.artistDisplay,
                album = result.album,
                artworkUrl = result.artworkUrl,
                sourceUrl = result.sourceUrl,
                durationMs = result.durationMs,
            )

        fun fromCatalogTrack(
            trackKey: String,
            track: MusicCatalogTrack,
        ): LibraryTrackItem =
            LibraryTrackItem(
                trackKey = trackKey,
                videoId = track.providerId,
                title = track.title,
                artist = track.artistDisplay,
                album = track.album,
                artworkUrl = track.artworkUrl,
                sourceUrl = track.sourceUrl,
                durationMs = track.durationMs,
            )

        fun fromAlbum(album: MusicAlbum): LikedAlbumItem =
            LikedAlbumItem(
                albumId = album.albumId,
                title = album.title,
                artist = album.artists.joinToString(", ") { it.name }.trim(),
                artworkUrl = album.artworkUrl,
                year = album.year,
                trackCount = album.trackCount,
            )

        fun fromHomeAlbum(item: HomeFeedItem): LikedAlbumItem =
            LikedAlbumItem(
                albumId = item.id,
                title = item.title,
                artist = item.artistDisplay.ifBlank { item.subtitle }.trim(),
                artworkUrl = item.artworkUrl,
                year = null,
                trackCount = null,
            )

        fun fromPlaylist(playlist: MusicPlaylist): LikedPlaylistItem =
            LikedPlaylistItem(
                playlistId = playlist.playlistId,
                title = playlist.title,
                owner = playlist.owner,
                artworkUrl = playlist.artworkUrl,
                trackCount = playlist.trackCount,
            )

        fun fromHomePlaylist(item: HomeFeedItem): LikedPlaylistItem =
            LikedPlaylistItem(
                playlistId = item.id,
                title = item.title,
                owner = item.artistDisplay.ifBlank { item.subtitle }.takeIf { it.isNotBlank() },
                artworkUrl = item.artworkUrl,
                trackCount = null,
            )
    }
}
