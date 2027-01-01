package com.greenbugx.ansimuz.history

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * One row per known song, keyed by the YouTube video ID. Song details are
 * stored once and refreshed on later listens; [artworkUrl] may be empty.
 */
@Entity(tableName = "track")
data class TrackEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String,
)

/**
 * One row per recorded listen. IDs are auto-generated; `videoId` and
 * `playedAtEpochMs` are indexed so Home history queries stay fast as history
 * grows. Keeping songs and plays separate lets the app count how often and how
 * recently each song was heard without duplicating song details.
 */
@Entity(
    tableName = "play",
    indices = [Index("videoId"), Index("playedAtEpochMs")],
)
data class PlayEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val videoId: String,
    val playedAtEpochMs: Long,
)

/**
 * Verified mapping between one Monochrome recommendation and the YouTube Music
 * `videoId` it was matched to. The two identifiers are different namespaces, so
 * they are stored side by side instead of being overwritten.
 */
@Entity(
    tableName = "track_mapping",
    indices = [Index("videoId")],
)
data class TrackMappingEntity(
    @PrimaryKey val monochromeId: String,
    val videoId: String,
    val title: String,
    val artist: String,
    val isrc: String?,
    val score: Double,
    val matchedAtEpochMs: Long,
)

/**
 * One cached Home feed generation. `payloadJson` holds the normalized online
 * sections only; signed stream URLs and session secrets are never stored here.
 */
@Entity(tableName = "feed_snapshot")
data class FeedSnapshotEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val seedFingerprint: String,
    val fetchedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val payloadJson: String,
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}

/**
 * Verified mapping between one Monochrome album recommendation and the
 * YouTube Music browse/album id resolved for it only when the listener opens
 * the album. The two ids are distinct namespaces and are never substituted.
 */
@Entity(
    tableName = "album_mapping",
    indices = [Index("albumId")],
)
data class AlbumMappingEntity(
    @PrimaryKey val monochromeId: String,
    val albumId: String,
    val title: String,
    val artist: String,
    val score: Double,
    val matchedAtEpochMs: Long,
)

/**
 * Cached backend payload fetched lazily: a YouTube Music album page opened by
 * the listener, or a built Home mood-tab feed. Only display metadata is stored
 * here, never stream URLs or headers.
 */
@Entity(tableName = "album_cache")
data class AlbumCacheEntity(
    @PrimaryKey val albumId: String,
    val payloadJson: String,
    val fetchedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
)

/**
 * Display metadata for one Monochrome album recommendation. The recommendations
 * endpoint can return a `trackCount` with an empty `tracks` array, so the album
 * page is only resolved against YouTube Music when the listener opens it.
 */
@Entity(tableName = "monochrome_album")
data class MonochromeAlbumEntity(
    @PrimaryKey val monochromeId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String,
    val trackCount: Int?,
    val releaseDate: String?,
    val releaseType: String?,
    val discoveredAtEpochMs: Long,
)

/** Recent play history joined with a verified Monochrome identity. */
data class SeedRow(
    val monochromeId: String,
    val videoId: String,
    val title: String,
    val lastPlayedAtEpochMs: Long,
    val playCount: Int,
)

/** One artist ranked by how much the listener played their songs. */
data class ArtistPlayRow(
    val artist: String,
    val playCount: Int,
    val lastPlayedAtEpochMs: Long,
)

/**
 * Projection returned by the Home history queries: one row per song with its
 * song details, total play count in the queried window, and latest play time.
 */
data class TrackPlayRow(
    val videoId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String,
    val playCount: Int,
    val lastPlayedAtEpochMs: Long,
)

/**
 * Snapshot of a liked track stored locally for the Library "Liked Songs"
 * playlist so it renders and plays cleanly even offline.
 */
@Entity(
    tableName = "liked_song",
    indices = [Index("likedAtEpochMs")],
)
data class LikedSongEntity(
    @PrimaryKey val trackKey: String,
    val videoId: String?,
    val title: String,
    val artist: String,
    val album: String?,
    val artworkUrl: String?,
    val sourceUrl: String?,
    val durationMs: Long?,
    val likedAtEpochMs: Long,
)

/**
 * User-created local custom playlist metadata.
 */
@Entity(tableName = "custom_playlist")
data class CustomPlaylistEntity(
    @PrimaryKey val playlistId: String,
    val name: String,
    val customCoverPath: String?,
    val gradientIndex: Int,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

/**
 * Track entry belonging to a [CustomPlaylistEntity].
 */
@Entity(
    tableName = "custom_playlist_track",
    indices = [
        Index("playlistId"),
        Index(value = ["playlistId", "trackKey"], unique = true),
    ],
)
data class CustomPlaylistTrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val playlistId: String,
    val trackKey: String,
    val videoId: String?,
    val title: String,
    val artist: String,
    val album: String?,
    val artworkUrl: String?,
    val sourceUrl: String?,
    val durationMs: Long?,
    val position: Int,
    val addedAtEpochMs: Long,
)

/**
 * Snapshot of a liked YouTube Music album saved in Library -> Liked Albums.
 */
@Entity(
    tableName = "liked_album",
    indices = [Index("likedAtEpochMs")],
)
data class LikedAlbumEntity(
    @PrimaryKey val albumId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    val year: String?,
    val trackCount: Int?,
    val likedAtEpochMs: Long,
)

/**
 * Snapshot of a liked YouTube Music playlist saved in Library -> Playlists
 * keeping its own original cover URL.
 */
@Entity(
    tableName = "liked_playlist",
    indices = [Index("likedAtEpochMs")],
)
data class LikedPlaylistEntity(
    @PrimaryKey val playlistId: String,
    val title: String,
    val owner: String?,
    val artworkUrl: String?,
    val trackCount: Int?,
    val likedAtEpochMs: Long,
)

/**
 * Persisted Search History entry. Retains only items intentionally selected
 * from Search for playback (currently [SearchMediaType.SONG]; [mediaType] and
 * [entityId] allow clean expansion to albums, EPs, and artists in the future).
 *
 * Never stores temporary signed stream URLs, cookies, or HTTP headers.
 */
@Entity(
    tableName = "search_history",
    indices = [
        Index(value = ["selectedAtEpochMs", "selectionSeq"]),
        Index(value = ["mediaType"]),
    ],
)
data class SearchHistoryEntity(
    @PrimaryKey val historyKey: String,
    val mediaType: String,
    val provider: String,
    val entityId: String?,
    val title: String,
    val artistsJson: String,
    val album: String?,
    val durationMs: Long?,
    val artworkUrl: String?,
    val sourceUrl: String?,
    val selectedAtEpochMs: Long,
    val selectionSeq: Long,
)

/**
 * Explicit onboarding/settings genre selection. Stored separately from moods
 * and artists so each choice keeps its stable id, category browse parameters,
 * and source provenance.
 */
@Entity(tableName = "taste_genre")
data class TasteGenreEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val addedAtEpochMs: Long,
    val source: String,
    val categoryId: String,
    val browseParams: String?,
)

/** Explicit onboarding/settings mood selection. */
@Entity(tableName = "taste_mood")
data class TasteMoodEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val addedAtEpochMs: Long,
    val source: String,
    val categoryId: String,
    val browseParams: String?,
)

/** Explicit onboarding/settings artist selection with catalog identity + artwork. */
@Entity(tableName = "taste_artist")
data class TasteArtistEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val addedAtEpochMs: Long,
    val source: String,
    val channelId: String?,
    val artworkUrl: String?,
)

/** Cached picker category/suggestion payload (genres, moods, artists). */
@Entity(tableName = "taste_picker_cache")
data class TastePickerCacheEntity(
    @PrimaryKey val key: String,
    val payloadJson: String,
    val fetchedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
)

@Dao
interface ListeningHistoryDao {
    @Upsert
    suspend fun upsertTrack(track: TrackEntity)

    @Insert
    suspend fun insertPlay(play: PlayEntity)

    /**
     * Atomically refreshes the song details and appends exactly one listen.
     */
    @Transaction
    suspend fun recordPlay(
        track: TrackEntity,
        playedAtEpochMs: Long,
    ) {
        upsertTrack(track)
        insertPlay(PlayEntity(videoId = track.videoId, playedAtEpochMs = playedAtEpochMs))
    }

    @Query("SELECT * FROM track WHERE videoId = :videoId")
    suspend fun trackFor(videoId: String): TrackEntity?

    @Query("SELECT * FROM track")
    suspend fun allTracks(): List<TrackEntity>

    @Query("SELECT * FROM play ORDER BY playedAtEpochMs ASC")
    suspend fun allPlays(): List<PlayEntity>

    @Query("SELECT COUNT(*) FROM play WHERE videoId = :videoId")
    suspend fun playCountFor(videoId: String): Int

    /** Speed dial: most played songs inside the window (nine for a 3x3 grid). */
    @Query(
        "SELECT t.videoId, t.title, t.artist, t.artworkUrl, " +
            "COUNT(p.id) AS playCount, MAX(p.playedAtEpochMs) AS lastPlayedAtEpochMs " +
            "FROM play p JOIN track t ON t.videoId = p.videoId " +
            "WHERE p.playedAtEpochMs >= :sinceEpochMs " +
            "GROUP BY p.videoId " +
            "ORDER BY playCount DESC, lastPlayedAtEpochMs DESC LIMIT :limit",
    )
    suspend fun speedDial(
        sinceEpochMs: Long,
        limit: Int,
    ): List<TrackPlayRow>

    /** Recently played: latest listens, each song appearing only once. */
    @Query(
        "SELECT t.videoId, t.title, t.artist, t.artworkUrl, " +
            "COUNT(p.id) AS playCount, MAX(p.playedAtEpochMs) AS lastPlayedAtEpochMs " +
            "FROM play p JOIN track t ON t.videoId = p.videoId " +
            "GROUP BY p.videoId " +
            "ORDER BY lastPlayedAtEpochMs DESC LIMIT :limit",
    )
    suspend fun recentlyPlayed(limit: Int): List<TrackPlayRow>

    /** Live stream of recently played songs (latest listen first, each song once). */
    @Query(
        "SELECT t.videoId, t.title, t.artist, t.artworkUrl, " +
            "COUNT(p.id) AS playCount, MAX(p.playedAtEpochMs) AS lastPlayedAtEpochMs " +
            "FROM play p JOIN track t ON t.videoId = p.videoId " +
            "GROUP BY p.videoId " +
            "ORDER BY lastPlayedAtEpochMs DESC LIMIT :limit",
    )
    fun observeRecentlyPlayed(limit: Int): Flow<List<TrackPlayRow>>

    /** On repeat: songs played at least [minPlays] times inside the window. */
    @Query(
        "SELECT t.videoId, t.title, t.artist, t.artworkUrl, " +
            "COUNT(p.id) AS playCount, MAX(p.playedAtEpochMs) AS lastPlayedAtEpochMs " +
            "FROM play p JOIN track t ON t.videoId = p.videoId " +
            "WHERE p.playedAtEpochMs >= :sinceEpochMs " +
            "GROUP BY p.videoId " +
            "HAVING COUNT(p.id) >= :minPlays " +
            "ORDER BY playCount DESC, lastPlayedAtEpochMs DESC LIMIT :limit",
    )
    suspend fun onRepeat(
        sinceEpochMs: Long,
        minPlays: Int,
        limit: Int,
    ): List<TrackPlayRow>

    /**
     * Forgotten favourites: songs with at least [minPlays] plays overall that
     * have not been heard since [beforeEpochMs].
     */
    @Query(
        "SELECT t.videoId, t.title, t.artist, t.artworkUrl, " +
            "COUNT(p.id) AS playCount, MAX(p.playedAtEpochMs) AS lastPlayedAtEpochMs " +
            "FROM play p JOIN track t ON t.videoId = p.videoId " +
            "GROUP BY p.videoId " +
            "HAVING COUNT(p.id) >= :minPlays AND MAX(p.playedAtEpochMs) < :beforeEpochMs " +
            "ORDER BY playCount DESC, lastPlayedAtEpochMs DESC LIMIT :limit",
    )
    suspend fun forgottenFavourites(
        beforeEpochMs: Long,
        minPlays: Int,
        limit: Int,
    ): List<TrackPlayRow>

    @Upsert
    suspend fun upsertMapping(mapping: TrackMappingEntity)

    @Query("SELECT * FROM track_mapping WHERE videoId = :videoId LIMIT 1")
    suspend fun mappingForVideoId(videoId: String): TrackMappingEntity?

    @Query("SELECT * FROM track_mapping WHERE monochromeId = :monochromeId LIMIT 1")
    suspend fun mappingForMonochromeId(monochromeId: String): TrackMappingEntity?

    /**
     * Recommendation seeds: recent actual plays that already have a verified
     * Monochrome identity. Plain YouTube ids are never used as Monochrome ids.
     */
    @Query(
        "SELECT m.monochromeId, m.videoId, t.title, " +
            "MAX(p.playedAtEpochMs) AS lastPlayedAtEpochMs, COUNT(p.id) AS playCount " +
            "FROM play p JOIN track_mapping m ON m.videoId = p.videoId " +
            "JOIN track t ON t.videoId = p.videoId " +
            "GROUP BY m.monochromeId " +
            "ORDER BY lastPlayedAtEpochMs DESC LIMIT :limit",
    )
    suspend fun seedCandidates(limit: Int): List<SeedRow>

    /**
     * Artists the listener plays most inside the window. Used to build extra
     * personal Home rows such as "More from <artist>".
     */
    @Query(
        "SELECT t.artist AS artist, COUNT(p.id) AS playCount, " +
            "MAX(p.playedAtEpochMs) AS lastPlayedAtEpochMs " +
            "FROM play p JOIN track t ON t.videoId = p.videoId " +
            "WHERE p.playedAtEpochMs >= :sinceEpochMs AND TRIM(t.artist) != '' " +
            "GROUP BY t.artist " +
            "ORDER BY playCount DESC, lastPlayedAtEpochMs DESC LIMIT :limit",
    )
    suspend fun topArtists(
        sinceEpochMs: Long,
        limit: Int,
    ): List<ArtistPlayRow>

    @Query("SELECT COUNT(*) FROM track_mapping")
    suspend fun mappingCount(): Int

    @Query("SELECT COUNT(*) FROM album_mapping")
    suspend fun albumMappingCount(): Int

    @Upsert
    suspend fun upsertAlbumMapping(mapping: AlbumMappingEntity)

    @Query("SELECT * FROM album_mapping WHERE monochromeId = :monochromeId LIMIT 1")
    suspend fun albumMappingForMonochromeId(monochromeId: String): AlbumMappingEntity?

    @Upsert
    suspend fun upsertAlbumCache(cache: AlbumCacheEntity)

    @Query("SELECT * FROM album_cache WHERE albumId = :albumId LIMIT 1")
    suspend fun albumCache(albumId: String): AlbumCacheEntity?

    @Query("DELETE FROM album_cache WHERE albumId = :albumId")
    suspend fun deleteAlbumCache(albumId: String)

    @Upsert
    suspend fun upsertMonochromeAlbum(album: MonochromeAlbumEntity)

    @Query("SELECT * FROM monochrome_album WHERE monochromeId = :monochromeId LIMIT 1")
    suspend fun monochromeAlbum(monochromeId: String): MonochromeAlbumEntity?

    @Upsert
    suspend fun upsertSnapshot(snapshot: FeedSnapshotEntity)

    @Query("SELECT * FROM feed_snapshot WHERE id = ${FeedSnapshotEntity.SINGLETON_ID}")
    suspend fun snapshot(): FeedSnapshotEntity?

    @Query("DELETE FROM play")
    suspend fun clearPlays()

    @Query("DELETE FROM track")
    suspend fun clearTracks()

    @Query("DELETE FROM track_mapping")
    suspend fun clearMappings()

    @Query("DELETE FROM album_mapping")
    suspend fun clearAlbumMappings()

    @Query("DELETE FROM album_cache")
    suspend fun clearAlbumCache()

    @Query("DELETE FROM monochrome_album")
    suspend fun clearMonochromeAlbums()

    @Query("DELETE FROM feed_snapshot")
    suspend fun clearSnapshots()

    // Library: Liked Songs, Custom Playlists, Liked Albums & Playlists

    @Query("SELECT * FROM liked_song ORDER BY likedAtEpochMs DESC")
    fun observeLikedSongs(): Flow<List<LikedSongEntity>>

    @Query("SELECT * FROM liked_song ORDER BY likedAtEpochMs DESC LIMIT :limit")
    suspend fun likedSongsSnapshot(limit: Int): List<LikedSongEntity>

    @Upsert
    suspend fun upsertLikedSong(song: LikedSongEntity)

    @Query("DELETE FROM liked_song WHERE trackKey = :trackKey")
    suspend fun deleteLikedSong(trackKey: String)

    @Query("SELECT * FROM custom_playlist ORDER BY updatedAtEpochMs DESC, createdAtEpochMs DESC")
    fun observeCustomPlaylists(): Flow<List<CustomPlaylistEntity>>

    @Query("SELECT * FROM custom_playlist_track ORDER BY playlistId ASC, position ASC, addedAtEpochMs ASC")
    fun observeAllCustomPlaylistTracks(): Flow<List<CustomPlaylistTrackEntity>>

    @Upsert
    suspend fun upsertCustomPlaylist(playlist: CustomPlaylistEntity)

    @Query("DELETE FROM custom_playlist WHERE playlistId = :playlistId")
    suspend fun deleteCustomPlaylist(playlistId: String)

    @Query("DELETE FROM custom_playlist_track WHERE playlistId = :playlistId")
    suspend fun deleteTracksForCustomPlaylist(playlistId: String)

    @Transaction
    suspend fun deleteCustomPlaylistWithTracks(playlistId: String) {
        deleteTracksForCustomPlaylist(playlistId)
        deleteCustomPlaylist(playlistId)
    }

    @Query("SELECT COALESCE(MAX(position), -1) FROM custom_playlist_track WHERE playlistId = :playlistId")
    suspend fun maxPositionForCustomPlaylist(playlistId: String): Int

    @Query("SELECT COUNT(*) FROM custom_playlist_track WHERE playlistId = :playlistId AND trackKey = :trackKey")
    suspend fun countCustomPlaylistTrack(
        playlistId: String,
        trackKey: String,
    ): Int

    @Insert
    suspend fun insertCustomPlaylistTrack(track: CustomPlaylistTrackEntity)

    @Query("UPDATE custom_playlist SET updatedAtEpochMs = :updatedAtEpochMs WHERE playlistId = :playlistId")
    suspend fun touchCustomPlaylist(
        playlistId: String,
        updatedAtEpochMs: Long,
    )

    @Transaction
    suspend fun addTrackToCustomPlaylist(
        track: CustomPlaylistTrackEntity,
        nowMs: Long,
    ): Boolean {
        if (countCustomPlaylistTrack(track.playlistId, track.trackKey) > 0) return false
        val nextPos = maxPositionForCustomPlaylist(track.playlistId) + 1
        insertCustomPlaylistTrack(track.copy(position = nextPos, addedAtEpochMs = nowMs))
        touchCustomPlaylist(track.playlistId, nowMs)
        return true
    }

    @Query("DELETE FROM custom_playlist_track WHERE playlistId = :playlistId AND trackKey = :trackKey")
    suspend fun removeTrackFromCustomPlaylist(
        playlistId: String,
        trackKey: String,
    )

    @Query("SELECT * FROM liked_album ORDER BY likedAtEpochMs DESC")
    fun observeLikedAlbums(): Flow<List<LikedAlbumEntity>>

    @Upsert
    suspend fun upsertLikedAlbum(album: LikedAlbumEntity)

    @Query("DELETE FROM liked_album WHERE albumId = :albumId")
    suspend fun deleteLikedAlbum(albumId: String)

    @Query("SELECT * FROM liked_playlist ORDER BY likedAtEpochMs DESC")
    fun observeLikedPlaylists(): Flow<List<LikedPlaylistEntity>>

    @Upsert
    suspend fun upsertLikedPlaylist(playlist: LikedPlaylistEntity)

    @Query("DELETE FROM liked_playlist WHERE playlistId = :playlistId")
    suspend fun deleteLikedPlaylist(playlistId: String)

    // Search History

    @Query(
        "SELECT * FROM search_history " +
            "ORDER BY selectedAtEpochMs DESC, selectionSeq DESC " +
            "LIMIT :limit",
    )
    fun observeAllSearchHistory(limit: Int): Flow<List<SearchHistoryEntity>>

    @Query(
        "SELECT * FROM search_history " +
            "ORDER BY selectedAtEpochMs DESC, selectionSeq DESC " +
            "LIMIT :limit",
    )
    suspend fun allSearchHistorySnapshot(limit: Int): List<SearchHistoryEntity>

    @Query(
        "SELECT * FROM search_history " +
            "WHERE mediaType = :mediaType " +
            "ORDER BY selectedAtEpochMs DESC, selectionSeq DESC " +
            "LIMIT :limit",
    )
    fun observeSearchHistory(
        mediaType: String,
        limit: Int,
    ): Flow<List<SearchHistoryEntity>>

    @Query(
        "SELECT * FROM search_history " +
            "WHERE mediaType = :mediaType " +
            "ORDER BY selectedAtEpochMs DESC, selectionSeq DESC " +
            "LIMIT :limit",
    )
    suspend fun searchHistorySnapshot(
        mediaType: String,
        limit: Int,
    ): List<SearchHistoryEntity>

    @Query("SELECT * FROM search_history WHERE historyKey = :historyKey LIMIT 1")
    suspend fun searchHistoryForKey(historyKey: String): SearchHistoryEntity?

    @Query("SELECT COALESCE(MAX(selectionSeq), 0) FROM search_history")
    suspend fun maxSearchHistorySeq(): Long

    @Upsert
    suspend fun upsertSearchHistory(entry: SearchHistoryEntity)

    @Query(
        "DELETE FROM search_history " +
            "WHERE historyKey NOT IN (" +
            "SELECT historyKey FROM search_history " +
            "ORDER BY selectedAtEpochMs DESC, selectionSeq DESC " +
            "LIMIT :maxEntries)",
    )
    suspend fun trimSearchHistoryTo(maxEntries: Int)

    @Transaction
    suspend fun recordSearchHistoryEntry(
        entry: SearchHistoryEntity,
        maxEntries: Int,
    ) {
        val safeLimit = maxEntries.coerceAtLeast(1)
        val existing = searchHistoryForKey(entry.historyKey)
        val merged = if (existing != null) mergeSearchHistoryEntity(existing, entry) else entry
        val nextSeq = maxSearchHistorySeq() + 1L
        upsertSearchHistory(merged.copy(selectionSeq = nextSeq))
        trimSearchHistoryTo(safeLimit)
    }

    @Query("DELETE FROM search_history WHERE historyKey = :historyKey")
    suspend fun deleteSearchHistory(historyKey: String)

    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()

    // Taste setup: explicit genres, moods, artists and picker cache

    @Insert
    suspend fun insertTasteGenres(genres: List<TasteGenreEntity>)

    @Insert
    suspend fun insertTasteMoods(moods: List<TasteMoodEntity>)

    @Insert
    suspend fun insertTasteArtists(artists: List<TasteArtistEntity>)

    @Query("DELETE FROM taste_genre")
    suspend fun clearTasteGenres()

    @Query("DELETE FROM taste_mood")
    suspend fun clearTasteMoods()

    @Query("DELETE FROM taste_artist")
    suspend fun clearTasteArtists()

    @Transaction
    suspend fun replaceTasteSelection(
        genres: List<TasteGenreEntity>,
        moods: List<TasteMoodEntity>,
        artists: List<TasteArtistEntity>,
    ) {
        clearTasteGenres()
        clearTasteMoods()
        clearTasteArtists()
        if (genres.isNotEmpty()) insertTasteGenres(genres)
        if (moods.isNotEmpty()) insertTasteMoods(moods)
        if (artists.isNotEmpty()) insertTasteArtists(artists)
    }

    @Query("SELECT * FROM taste_genre ORDER BY addedAtEpochMs ASC, id ASC")
    fun observeTasteGenres(): Flow<List<TasteGenreEntity>>

    @Query("SELECT * FROM taste_mood ORDER BY addedAtEpochMs ASC, id ASC")
    fun observeTasteMoods(): Flow<List<TasteMoodEntity>>

    @Query("SELECT * FROM taste_artist ORDER BY addedAtEpochMs ASC, id ASC")
    fun observeTasteArtists(): Flow<List<TasteArtistEntity>>

    @Query("SELECT * FROM taste_genre ORDER BY addedAtEpochMs ASC, id ASC")
    suspend fun tasteGenresSnapshot(): List<TasteGenreEntity>

    @Query("SELECT * FROM taste_mood ORDER BY addedAtEpochMs ASC, id ASC")
    suspend fun tasteMoodsSnapshot(): List<TasteMoodEntity>

    @Query("SELECT * FROM taste_artist ORDER BY addedAtEpochMs ASC, id ASC")
    suspend fun tasteArtistsSnapshot(): List<TasteArtistEntity>

    @Query("SELECT * FROM taste_picker_cache WHERE key = :key LIMIT 1")
    suspend fun tastePickerCache(key: String): TastePickerCacheEntity?

    @Upsert
    suspend fun upsertTastePickerCache(cache: TastePickerCacheEntity)

    @Query("DELETE FROM taste_picker_cache WHERE key = :key")
    suspend fun deleteTastePickerCache(key: String)
}

/**
 * Room database storing local listening history for the personalized Home
 * feed. Never stores signed stream URLs, cookies, or HTTP headers and only
 * display metadata (title, artist, HTTPS artwork URL) and listen timestamps.
 */
@Database(
    entities = [
        TrackEntity::class,
        PlayEntity::class,
        TrackMappingEntity::class,
        FeedSnapshotEntity::class,
        AlbumMappingEntity::class,
        AlbumCacheEntity::class,
        MonochromeAlbumEntity::class,
        LikedSongEntity::class,
        CustomPlaylistEntity::class,
        CustomPlaylistTrackEntity::class,
        LikedAlbumEntity::class,
        LikedPlaylistEntity::class,
        SearchHistoryEntity::class,
        TasteGenreEntity::class,
        TasteMoodEntity::class,
        TasteArtistEntity::class,
        TastePickerCacheEntity::class,
    ],
    version = 6,
    exportSchema = true,
)
abstract class ListeningHistoryDatabase : RoomDatabase() {
    abstract fun listeningHistoryDao(): ListeningHistoryDao

    companion object {
        private const val DB_NAME = "ansimuz_listening_history.db"

        /**
         * Adds provider mappings and the Home feed snapshot. Existing `track`
         * and `play` rows are kept exactly as they are; nothing destructive.
         */
        val MIGRATION_1_2 =
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `track_mapping` (" +
                            "`monochromeId` TEXT NOT NULL, " +
                            "`videoId` TEXT NOT NULL, " +
                            "`title` TEXT NOT NULL, " +
                            "`artist` TEXT NOT NULL, " +
                            "`isrc` TEXT, " +
                            "`score` REAL NOT NULL, " +
                            "`matchedAtEpochMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`monochromeId`))",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_track_mapping_videoId` ON `track_mapping` (`videoId`)",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `feed_snapshot` (" +
                            "`id` INTEGER NOT NULL, " +
                            "`seedFingerprint` TEXT NOT NULL, " +
                            "`fetchedAtEpochMs` INTEGER NOT NULL, " +
                            "`expiresAtEpochMs` INTEGER NOT NULL, " +
                            "`payloadJson` TEXT NOT NULL, " +
                            "PRIMARY KEY(`id`))",
                    )
                }
            }

        /**
         * Adds persisted Monochrome-to-YouTube album mappings and the lazily
         * populated album metadata cache. Listening history and the feed
         * snapshot from version 2 are preserved unchanged.
         */
        val MIGRATION_2_3 =
            object : Migration(2, 3) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `album_mapping` (" +
                            "`monochromeId` TEXT NOT NULL, " +
                            "`albumId` TEXT NOT NULL, " +
                            "`title` TEXT NOT NULL, " +
                            "`artist` TEXT NOT NULL, " +
                            "`score` REAL NOT NULL, " +
                            "`matchedAtEpochMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`monochromeId`))",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_album_mapping_albumId` ON `album_mapping` (`albumId`)",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `album_cache` (" +
                            "`albumId` TEXT NOT NULL, " +
                            "`payloadJson` TEXT NOT NULL, " +
                            "`fetchedAtEpochMs` INTEGER NOT NULL, " +
                            "`expiresAtEpochMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`albumId`))",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `monochrome_album` (" +
                            "`monochromeId` TEXT NOT NULL, " +
                            "`title` TEXT NOT NULL, " +
                            "`artist` TEXT NOT NULL, " +
                            "`artworkUrl` TEXT NOT NULL, " +
                            "`trackCount` INTEGER, " +
                            "`releaseDate` TEXT, " +
                            "`releaseType` TEXT, " +
                            "`discoveredAtEpochMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`monochromeId`))",
                    )
                }
            }

        /**
         * Adds Library tables for liked songs, custom playlists + tracks,
         * liked albums, and liked playlists. All version 3 data is preserved.
         */
        val MIGRATION_3_4 =
            object : Migration(3, 4) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `liked_song` (" +
                            "`trackKey` TEXT NOT NULL, " +
                            "`videoId` TEXT, " +
                            "`title` TEXT NOT NULL, " +
                            "`artist` TEXT NOT NULL, " +
                            "`album` TEXT, " +
                            "`artworkUrl` TEXT, " +
                            "`sourceUrl` TEXT, " +
                            "`durationMs` INTEGER, " +
                            "`likedAtEpochMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`trackKey`))",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_liked_song_likedAtEpochMs` " +
                            "ON `liked_song` (`likedAtEpochMs`)",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `custom_playlist` (" +
                            "`playlistId` TEXT NOT NULL, " +
                            "`name` TEXT NOT NULL, " +
                            "`customCoverPath` TEXT, " +
                            "`gradientIndex` INTEGER NOT NULL, " +
                            "`createdAtEpochMs` INTEGER NOT NULL, " +
                            "`updatedAtEpochMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`playlistId`))",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `custom_playlist_track` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`playlistId` TEXT NOT NULL, " +
                            "`trackKey` TEXT NOT NULL, " +
                            "`videoId` TEXT, " +
                            "`title` TEXT NOT NULL, " +
                            "`artist` TEXT NOT NULL, " +
                            "`album` TEXT, " +
                            "`artworkUrl` TEXT, " +
                            "`sourceUrl` TEXT, " +
                            "`durationMs` INTEGER, " +
                            "`position` INTEGER NOT NULL, " +
                            "`addedAtEpochMs` INTEGER NOT NULL)",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_custom_playlist_track_playlistId` " +
                            "ON `custom_playlist_track` (`playlistId`)",
                    )
                    db.execSQL(
                        "CREATE UNIQUE INDEX IF NOT EXISTS `index_custom_playlist_track_playlistId_trackKey` " +
                            "ON `custom_playlist_track` (`playlistId`, `trackKey`)",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `liked_album` (" +
                            "`albumId` TEXT NOT NULL, " +
                            "`title` TEXT NOT NULL, " +
                            "`artist` TEXT NOT NULL, " +
                            "`artworkUrl` TEXT, " +
                            "`year` TEXT, " +
                            "`trackCount` INTEGER, " +
                            "`likedAtEpochMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`albumId`))",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_liked_album_likedAtEpochMs` " +
                            "ON `liked_album` (`likedAtEpochMs`)",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `liked_playlist` (" +
                            "`playlistId` TEXT NOT NULL, " +
                            "`title` TEXT NOT NULL, " +
                            "`owner` TEXT, " +
                            "`artworkUrl` TEXT, " +
                            "`trackCount` INTEGER, " +
                            "`likedAtEpochMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`playlistId`))",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_liked_playlist_likedAtEpochMs` " +
                            "ON `liked_playlist` (`likedAtEpochMs`)",
                    )
                }
            }

        /**
         * Adds persistent Search History storage (`search_history`) indexed for
         * chronological recency queries while keeping all version 4 tables intact.
         */
        val MIGRATION_4_5 =
            object : Migration(4, 5) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `search_history` (" +
                            "`historyKey` TEXT NOT NULL, " +
                            "`mediaType` TEXT NOT NULL, " +
                            "`provider` TEXT NOT NULL, " +
                            "`entityId` TEXT, " +
                            "`title` TEXT NOT NULL, " +
                            "`artistsJson` TEXT NOT NULL, " +
                            "`album` TEXT, " +
                            "`durationMs` INTEGER, " +
                            "`artworkUrl` TEXT, " +
                            "`sourceUrl` TEXT, " +
                            "`selectedAtEpochMs` INTEGER NOT NULL, " +
                            "`selectionSeq` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`historyKey`))",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_search_history_selectedAtEpochMs_selectionSeq` " +
                            "ON `search_history` (`selectedAtEpochMs`, `selectionSeq`)",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_search_history_mediaType` " +
                            "ON `search_history` (`mediaType`)",
                    )
                }
            }

        /**
         * Adds explicit taste onboarding/settings tables and picker cache.
         * All version 5 data (including listening history) is preserved.
         */
        val MIGRATION_5_6 =
            object : Migration(5, 6) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `taste_genre` (" +
                            "`id` TEXT NOT NULL, " +
                            "`displayName` TEXT NOT NULL, " +
                            "`addedAtEpochMs` INTEGER NOT NULL, " +
                            "`source` TEXT NOT NULL, " +
                            "`categoryId` TEXT NOT NULL, " +
                            "`browseParams` TEXT, " +
                            "PRIMARY KEY(`id`))",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `taste_mood` (" +
                            "`id` TEXT NOT NULL, " +
                            "`displayName` TEXT NOT NULL, " +
                            "`addedAtEpochMs` INTEGER NOT NULL, " +
                            "`source` TEXT NOT NULL, " +
                            "`categoryId` TEXT NOT NULL, " +
                            "`browseParams` TEXT, " +
                            "PRIMARY KEY(`id`))",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `taste_artist` (" +
                            "`id` TEXT NOT NULL, " +
                            "`displayName` TEXT NOT NULL, " +
                            "`addedAtEpochMs` INTEGER NOT NULL, " +
                            "`source` TEXT NOT NULL, " +
                            "`channelId` TEXT, " +
                            "`artworkUrl` TEXT, " +
                            "PRIMARY KEY(`id`))",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `taste_picker_cache` (" +
                            "`key` TEXT NOT NULL, " +
                            "`payloadJson` TEXT NOT NULL, " +
                            "`fetchedAtEpochMs` INTEGER NOT NULL, " +
                            "`expiresAtEpochMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`key`))",
                    )
                }
            }

        @Volatile
        private var instance: ListeningHistoryDatabase? = null

        fun getInstance(context: Context): ListeningHistoryDatabase =
            instance ?: synchronized(this) {
                instance ?: Room
                    .databaseBuilder(
                        context.applicationContext,
                        ListeningHistoryDatabase::class.java,
                        DB_NAME,
                    ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    .build()
                    .also { instance = it }
            }
    }
}
