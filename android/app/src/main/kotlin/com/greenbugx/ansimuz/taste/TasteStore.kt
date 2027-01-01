package com.greenbugx.ansimuz.taste

import com.greenbugx.ansimuz.history.ListeningHistoryDao
import com.greenbugx.ansimuz.history.TasteArtistEntity
import com.greenbugx.ansimuz.history.TasteGenreEntity
import com.greenbugx.ansimuz.history.TasteMoodEntity
import com.greenbugx.ansimuz.history.TastePickerCacheEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Narrow Room boundary for explicit taste preferences and picker caches so
 * repository logic stays testable with simple in-memory fakes.
 */
interface TasteStore {
    fun observeGenres(): Flow<List<TasteGenre>> = flowOf(emptyList())

    fun observeMoods(): Flow<List<TasteMood>> = flowOf(emptyList())

    fun observeArtists(): Flow<List<TasteArtist>> = flowOf(emptyList())

    suspend fun genres(): List<TasteGenre> = emptyList()

    suspend fun moods(): List<TasteMood> = emptyList()

    suspend fun artists(): List<TasteArtist> = emptyList()

    suspend fun replaceSelection(
        genres: List<TasteGenre>,
        moods: List<TasteMood>,
        artists: List<TasteArtist>,
    )

    suspend fun pickerCache(key: String): TastePickerCache? = null

    suspend fun upsertPickerCache(cache: TastePickerCache) {}
}

/** Room-backed implementation replacing genres, moods, and artists atomically. */
class RoomTasteStore(
    private val dao: ListeningHistoryDao,
) : TasteStore {
    override fun observeGenres(): Flow<List<TasteGenre>> = dao.observeTasteGenres().map { rows -> rows.map(::toDomain) }

    override fun observeMoods(): Flow<List<TasteMood>> = dao.observeTasteMoods().map { rows -> rows.map(::toDomain) }

    override fun observeArtists(): Flow<List<TasteArtist>> =
        dao.observeTasteArtists().map { rows -> rows.map(::toDomain) }

    override suspend fun genres(): List<TasteGenre> = dao.tasteGenresSnapshot().map(::toDomain)

    override suspend fun moods(): List<TasteMood> = dao.tasteMoodsSnapshot().map(::toDomain)

    override suspend fun artists(): List<TasteArtist> = dao.tasteArtistsSnapshot().map(::toDomain)

    override suspend fun replaceSelection(
        genres: List<TasteGenre>,
        moods: List<TasteMood>,
        artists: List<TasteArtist>,
    ) {
        dao.replaceTasteSelection(
            genres = genres.map(::toEntity),
            moods = moods.map(::toEntity),
            artists = artists.map(::toEntity),
        )
    }

    override suspend fun pickerCache(key: String): TastePickerCache? =
        dao.tastePickerCache(key)?.let {
            TastePickerCache(
                key = it.key,
                payloadJson = it.payloadJson,
                fetchedAtEpochMs = it.fetchedAtEpochMs,
                expiresAtEpochMs = it.expiresAtEpochMs,
            )
        }

    override suspend fun upsertPickerCache(cache: TastePickerCache) {
        dao.upsertTastePickerCache(
            TastePickerCacheEntity(
                key = cache.key,
                payloadJson = cache.payloadJson,
                fetchedAtEpochMs = cache.fetchedAtEpochMs,
                expiresAtEpochMs = cache.expiresAtEpochMs,
            ),
        )
    }

    private fun toDomain(entity: TasteGenreEntity): TasteGenre =
        TasteGenre(
            id = entity.id,
            displayName = entity.displayName,
            categoryId = entity.categoryId,
            browseParams = entity.browseParams,
            addedAtEpochMs = entity.addedAtEpochMs,
            source = TasteSource.fromStorage(entity.source),
        )

    private fun toDomain(entity: TasteMoodEntity): TasteMood =
        TasteMood(
            id = entity.id,
            displayName = entity.displayName,
            categoryId = entity.categoryId,
            browseParams = entity.browseParams,
            addedAtEpochMs = entity.addedAtEpochMs,
            source = TasteSource.fromStorage(entity.source),
        )

    private fun toDomain(entity: TasteArtistEntity): TasteArtist =
        TasteArtist(
            id = entity.id,
            displayName = entity.displayName,
            channelId = entity.channelId,
            artworkUrl = entity.artworkUrl,
            addedAtEpochMs = entity.addedAtEpochMs,
            source = TasteSource.fromStorage(entity.source),
        )

    private fun toEntity(genre: TasteGenre): TasteGenreEntity =
        TasteGenreEntity(
            id = genre.id,
            displayName = genre.displayName,
            addedAtEpochMs = genre.addedAtEpochMs,
            source = genre.source.storageValue,
            categoryId = genre.categoryId,
            browseParams = genre.browseParams,
        )

    private fun toEntity(mood: TasteMood): TasteMoodEntity =
        TasteMoodEntity(
            id = mood.id,
            displayName = mood.displayName,
            addedAtEpochMs = mood.addedAtEpochMs,
            source = mood.source.storageValue,
            categoryId = mood.categoryId,
            browseParams = mood.browseParams,
        )

    private fun toEntity(artist: TasteArtist): TasteArtistEntity =
        TasteArtistEntity(
            id = artist.id,
            displayName = artist.displayName,
            addedAtEpochMs = artist.addedAtEpochMs,
            source = artist.source.storageValue,
            channelId = artist.channelId,
            artworkUrl = artist.artworkUrl,
        )
}
