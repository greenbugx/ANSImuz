package com.greenbugx.ansimuz.taste

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteRepositoryTest {
    private class InMemoryTasteStore : TasteStore {
        private val genresFlow = MutableStateFlow<List<TasteGenre>>(emptyList())
        private val moodsFlow = MutableStateFlow<List<TasteMood>>(emptyList())
        private val artistsFlow = MutableStateFlow<List<TasteArtist>>(emptyList())
        var replaceCount = 0

        override fun observeGenres(): Flow<List<TasteGenre>> = genresFlow

        override fun observeMoods(): Flow<List<TasteMood>> = moodsFlow

        override fun observeArtists(): Flow<List<TasteArtist>> = artistsFlow

        override suspend fun genres(): List<TasteGenre> = genresFlow.value

        override suspend fun moods(): List<TasteMood> = moodsFlow.value

        override suspend fun artists(): List<TasteArtist> = artistsFlow.value

        override suspend fun replaceSelection(
            genres: List<TasteGenre>,
            moods: List<TasteMood>,
            artists: List<TasteArtist>,
        ) {
            replaceCount++
            genresFlow.value = genres
            moodsFlow.value = moods
            artistsFlow.value = artists
        }
    }

    private class InMemoryPrefsStore : TastePreferencesStore {
        private val state = MutableStateFlow(TastePreferences())
        override val preferences: Flow<TastePreferences> = state

        override fun snapshot(): TastePreferences = state.value

        override fun update(preferences: TastePreferences) {
            state.value = preferences
        }
    }

    private fun validSelection(name: String = "Alex"): TasteSelection =
        TasteSelection(
            userName = name,
            genres =
                listOf(
                    TasteGenreOption("g1", "Pop", "cat", "p1"),
                    TasteGenreOption("g2", "Rock", "cat", "p2"),
                    TasteGenreOption("g3", "Indie", "cat", "p3"),
                ),
            moods =
                listOf(
                    TasteMoodOption("m1", "Chill", "cat", "pm1"),
                    TasteMoodOption("m2", "Focus", "cat", "pm2"),
                    TasteMoodOption("m3", "Energy", "cat", "pm3"),
                ),
            artists =
                listOf(
                    TasteArtistOption("UCartist00001", "Artist 1", "UCartist00001"),
                    TasteArtistOption("UCartist00002", "Artist 2", "UCartist00002"),
                    TasteArtistOption("UCartist00003", "Artist 3", "UCartist00003"),
                ),
        )

    @Test
    fun savePersistsSelectionInvalidatesFeedAndTracksSource() =
        runBlocking {
            val store = InMemoryTasteStore()
            val prefs = InMemoryPrefsStore()
            var invalidations = 0
            val repo =
                DefaultTasteRepository(
                    store = store,
                    preferencesStore = prefs,
                    onProfileChanged = { invalidations++ },
                    clock = { 123_456L },
                )

            // Invalid save does not write store or invalidate feed.
            val failed = repo.saveOnboarding(TasteSelection(userName = "  "))
            assertFalse(failed.saved)
            assertEquals(0, store.replaceCount)
            assertEquals(0, invalidations)

            // Valid onboarding save stores rows with ONBOARDING source and completes setup.
            val saved = repo.saveOnboarding(validSelection("  Alex  "))
            assertTrue(saved.saved)
            assertEquals(1, store.replaceCount)
            assertEquals(1, invalidations)
            val currentPrefs = repo.preferences.first()
            assertEquals("Alex", currentPrefs.userName)
            assertTrue(currentPrefs.setupCompleted)
            assertFalse(currentPrefs.setupSkipped)
            assertTrue(repo.genres.first().all { it.source == TasteSource.ONBOARDING && it.addedAtEpochMs == 123_456L })
            assertTrue(repo.moods.first().all { it.source == TasteSource.ONBOARDING })
            assertTrue(repo.artists.first().all { it.source == TasteSource.ONBOARDING })

            // Settings save marks source as SETTINGS and invalidates Home feed again.
            val updated = repo.saveFromSettings(validSelection("Sam"))
            assertTrue(updated.saved)
            assertEquals(2, invalidations)
            assertEquals("Sam", repo.currentPreferences().userName)
            assertTrue(repo.artists.first().all { it.source == TasteSource.SETTINGS })
        }

    @Test
    fun skipAndDismissUpdateFlagsWithoutTouchingSelection() =
        runBlocking {
            val store = InMemoryTasteStore()
            val prefs = InMemoryPrefsStore()
            val repo = DefaultTasteRepository(store, prefs)

            val skipped = repo.skipSetup()
            assertTrue(skipped.setupSkipped)
            assertFalse(skipped.setupCompleted)

            val dismissed = repo.dismissInvite()
            assertTrue(dismissed.inviteDismissed)
            assertEquals(0, store.replaceCount)
        }

    @Test
    fun saveAllowsSkippedGenresAndMoodsWhenNameAndArtistsAreValid() =
        runBlocking {
            val store = InMemoryTasteStore()
            val prefs = InMemoryPrefsStore()
            val repo = DefaultTasteRepository(store, prefs, clock = { 999L })

            val skippedCategories =
                TasteSelection(
                    userName = "Guest",
                    genres = emptyList(),
                    moods = emptyList(),
                    artists = validSelection().artists,
                )
            val result = repo.saveOnboarding(skippedCategories)
            assertTrue(result.saved)
            assertTrue(repo.currentPreferences().setupCompleted)
            assertTrue(repo.genres.first().isEmpty())
            assertTrue(repo.moods.first().isEmpty())
            assertEquals(3, repo.artists.first().size)

            // Artists remain required.
            val missingArtists = skippedCategories.copy(artists = emptyList())
            val failed = repo.saveOnboarding(missingArtists)
            assertFalse(failed.saved)
        }
}
