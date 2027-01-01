package com.greenbugx.ansimuz.history

/**
 * Narrow persistence boundary for the Home feed coordinator. It exposes only
 * the Room reads/writes the feed needs, so repository behavior can be tested
 * without a device database while production still uses the single Room DB.
 */
interface HomeFeedStore {
    suspend fun snapshot(): FeedSnapshotEntity?

    suspend fun upsertSnapshot(snapshot: FeedSnapshotEntity)

    suspend fun seedCandidates(limit: Int): List<SeedRow>

    suspend fun recentlyPlayed(limit: Int): List<TrackPlayRow>

    suspend fun topArtists(
        sinceEpochMs: Long,
        limit: Int,
    ): List<ArtistPlayRow> = emptyList()

    suspend fun likedSongsSnapshot(limit: Int): List<LikedSongEntity> = emptyList()

    suspend fun mappingForVideoId(videoId: String): TrackMappingEntity? = null

    suspend fun mappingForMonochromeId(monochromeId: String): TrackMappingEntity?

    suspend fun upsertMapping(mapping: TrackMappingEntity)

    suspend fun monochromeAlbum(monochromeId: String): MonochromeAlbumEntity?

    suspend fun upsertMonochromeAlbum(album: MonochromeAlbumEntity)

    suspend fun albumMappingForMonochromeId(monochromeId: String): AlbumMappingEntity?

    suspend fun upsertAlbumMapping(mapping: AlbumMappingEntity)

    suspend fun albumCache(albumId: String): AlbumCacheEntity?

    suspend fun upsertAlbumCache(cache: AlbumCacheEntity)

    /** Clears the persisted Home feed snapshot and returns true when a row was removed. */
    suspend fun clearSnapshot(): Boolean = false

    suspend fun tasteGenres(): List<TasteGenreEntity> = emptyList()

    suspend fun tasteMoods(): List<TasteMoodEntity> = emptyList()

    suspend fun tasteArtists(): List<TasteArtistEntity> = emptyList()
}

/** Room-backed implementation of [HomeFeedStore]. */
class RoomHomeFeedStore(
    private val dao: ListeningHistoryDao,
) : HomeFeedStore {
    override suspend fun snapshot(): FeedSnapshotEntity? = dao.snapshot()

    override suspend fun upsertSnapshot(snapshot: FeedSnapshotEntity) = dao.upsertSnapshot(snapshot)

    override suspend fun seedCandidates(limit: Int): List<SeedRow> = dao.seedCandidates(limit)

    override suspend fun recentlyPlayed(limit: Int): List<TrackPlayRow> = dao.recentlyPlayed(limit)

    override suspend fun topArtists(
        sinceEpochMs: Long,
        limit: Int,
    ): List<ArtistPlayRow> = dao.topArtists(sinceEpochMs, limit)

    override suspend fun likedSongsSnapshot(limit: Int): List<LikedSongEntity> = dao.likedSongsSnapshot(limit)

    override suspend fun mappingForVideoId(videoId: String): TrackMappingEntity? = dao.mappingForVideoId(videoId)

    override suspend fun mappingForMonochromeId(monochromeId: String): TrackMappingEntity? =
        dao.mappingForMonochromeId(monochromeId)

    override suspend fun upsertMapping(mapping: TrackMappingEntity) = dao.upsertMapping(mapping)

    override suspend fun monochromeAlbum(monochromeId: String): MonochromeAlbumEntity? =
        dao.monochromeAlbum(monochromeId)

    override suspend fun upsertMonochromeAlbum(album: MonochromeAlbumEntity) = dao.upsertMonochromeAlbum(album)

    override suspend fun albumMappingForMonochromeId(monochromeId: String): AlbumMappingEntity? =
        dao.albumMappingForMonochromeId(monochromeId)

    override suspend fun upsertAlbumMapping(mapping: AlbumMappingEntity) = dao.upsertAlbumMapping(mapping)

    override suspend fun albumCache(albumId: String): AlbumCacheEntity? = dao.albumCache(albumId)

    override suspend fun upsertAlbumCache(cache: AlbumCacheEntity) = dao.upsertAlbumCache(cache)

    override suspend fun clearSnapshot(): Boolean {
        if (dao.snapshot() == null) return false
        dao.clearSnapshots()
        return true
    }

    override suspend fun tasteGenres(): List<TasteGenreEntity> = dao.tasteGenresSnapshot()

    override suspend fun tasteMoods(): List<TasteMoodEntity> = dao.tasteMoodsSnapshot()

    override suspend fun tasteArtists(): List<TasteArtistEntity> = dao.tasteArtistsSnapshot()
}
