package com.greenbugx.ansimuz.taste

import com.greenbugx.ansimuz.music.catalog.YouTubeMusicCatalogDataSource

/**
 * Narrow remote boundary used by [TastePickerRepository]. Every method returns
 * the existing JSON envelope formats and is implemented by [CatalogTastePickerDataSource]
 * over the project-owned YouTube Music catalog contract.
 */
interface TastePickerDataSource {
    suspend fun pickerCatalogJson(): String

    suspend fun artistSuggestionsJson(limit: Int): String

    suspend fun searchArtistsJson(
        query: String,
        limit: Int,
    ): String
}

/** Adapter from the picker boundary to the existing native catalog contract. */
class CatalogTastePickerDataSource(
    private val catalog: YouTubeMusicCatalogDataSource,
) : TastePickerDataSource {
    override suspend fun pickerCatalogJson(): String = catalog.pickerCatalogJson()

    override suspend fun artistSuggestionsJson(limit: Int): String = catalog.artistSuggestionsJson(limit)

    override suspend fun searchArtistsJson(
        query: String,
        limit: Int,
    ): String = catalog.searchArtistsJson(query, limit)
}
