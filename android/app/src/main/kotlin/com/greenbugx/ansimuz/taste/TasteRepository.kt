package com.greenbugx.ansimuz.taste

import kotlinx.coroutines.flow.Flow

/**
 * Coordinates explicit taste selection writes, first-run setup flags, and Home
 * feed invalidation. All taste data stays local in Room and the existing UI
 * preferences file.
 */
interface TasteRepository {
    val preferences: Flow<TastePreferences>
    val genres: Flow<List<TasteGenre>>
    val moods: Flow<List<TasteMood>>
    val artists: Flow<List<TasteArtist>>

    fun currentPreferences(): TastePreferences

    suspend fun currentSelection(): TasteSelection

    suspend fun saveOnboarding(selection: TasteSelection): TasteSaveResult

    suspend fun saveFromSettings(selection: TasteSelection): TasteSaveResult

    suspend fun skipSetup(): TastePreferences

    suspend fun dismissInvite(): TastePreferences
}

/** Room + SharedPreferences-backed [TasteRepository]. */
class DefaultTasteRepository(
    private val store: TasteStore,
    private val preferencesStore: TastePreferencesStore,
    private val onProfileChanged: suspend () -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
) : TasteRepository {
    override val preferences: Flow<TastePreferences> = preferencesStore.preferences
    override val genres: Flow<List<TasteGenre>> = store.observeGenres()
    override val moods: Flow<List<TasteMood>> = store.observeMoods()
    override val artists: Flow<List<TasteArtist>> = store.observeArtists()

    override fun currentPreferences(): TastePreferences = preferencesStore.snapshot()

    override suspend fun currentSelection(): TasteSelection =
        TasteSelection(
            userName = preferencesStore.snapshot().userName,
            genres = store.genres().map { it.toOption() },
            moods = store.moods().map { it.toOption() },
            artists = store.artists().map { it.toOption() },
        )

    override suspend fun saveOnboarding(selection: TasteSelection): TasteSaveResult =
        save(selection = selection, source = TasteSource.ONBOARDING)

    override suspend fun saveFromSettings(selection: TasteSelection): TasteSaveResult =
        save(selection = selection, source = TasteSource.SETTINGS)

    private suspend fun save(
        selection: TasteSelection,
        source: TasteSource,
    ): TasteSaveResult {
        val cleaned = TasteValidation.dedupe(selection)
        val errors = TasteValidation.validateForSave(cleaned)
        if (errors.hasErrors) return TasteSaveResult(saved = false, errors = errors)
        val now = clock()
        store.replaceSelection(
            genres = cleaned.genres.map { it.toSelection(now, source) },
            moods = cleaned.moods.map { it.toSelection(now, source) },
            artists = cleaned.artists.map { it.toSelection(now, source) },
        )
        val current = preferencesStore.snapshot()
        preferencesStore.update(
            current.copy(
                userName = cleaned.userName,
                setupCompleted = true,
                setupSkipped = false,
            ),
        )
        onProfileChanged()
        return TasteSaveResult(saved = true)
    }

    override suspend fun skipSetup(): TastePreferences {
        val current = preferencesStore.snapshot()
        val next = current.copy(setupSkipped = true)
        preferencesStore.update(next)
        return next
    }

    override suspend fun dismissInvite(): TastePreferences {
        val current = preferencesStore.snapshot()
        val next = current.copy(inviteDismissed = true)
        preferencesStore.update(next)
        return next
    }
}
