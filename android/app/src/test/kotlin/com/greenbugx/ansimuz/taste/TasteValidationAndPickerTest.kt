package com.greenbugx.ansimuz.taste

import com.greenbugx.ansimuz.core.network.BackendHttpException
import com.greenbugx.ansimuz.ui.screens.visibleArtistPickerOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class TasteValidationAndPickerTest {
    private class FakeTasteStore : TasteStore {
        val caches = LinkedHashMap<String, TastePickerCache>()

        override suspend fun replaceSelection(
            genres: List<TasteGenre>,
            moods: List<TasteMood>,
            artists: List<TasteArtist>,
        ) = Unit

        override suspend fun pickerCache(key: String): TastePickerCache? = caches[key]

        override suspend fun upsertPickerCache(cache: TastePickerCache) {
            caches[cache.key] = cache
        }
    }

    private class FakePickerDataSource : TastePickerDataSource {
        val catalogCalls = AtomicInteger(0)
        val suggestionCalls = AtomicInteger(0)
        val searchCalls = AtomicInteger(0)
        var catalogGate: CompletableDeferred<Unit>? = null

        var catalogHandler: suspend () -> String = { """{"ok":false}""" }
        var suggestionsHandler: suspend (Int) -> String = { """{"ok":true,"artists":[]}""" }
        var searchHandler: suspend (String, Int) -> String = { _, _ -> """{"ok":true,"artists":[]}""" }

        override suspend fun pickerCatalogJson(): String {
            catalogCalls.incrementAndGet()
            catalogGate?.await()
            return catalogHandler()
        }

        override suspend fun artistSuggestionsJson(limit: Int): String {
            suggestionCalls.incrementAndGet()
            return suggestionsHandler(limit)
        }

        override suspend fun searchArtistsJson(
            query: String,
            limit: Int,
        ): String {
            searchCalls.incrementAndGet()
            return searchHandler(query, limit)
        }
    }

    @Test
    fun validationEnforcesTrimmedNameLengthAndSelectionBounds() {
        assertNotNull(TasteValidation.validateUserName("   "))
        assertNotNull(TasteValidation.validateUserName("A".repeat(TasteLimits.USERNAME_MAX_LENGTH + 1)))
        assertNull(TasteValidation.validateUserName("  Guest  "))
        assertEquals("Alex  B".replace("  ", " "), TasteValidation.cleanUserName("  Alex   B  "))

        assertEquals(8, TasteLimits.MAX_GENRES)
        assertEquals(8, TasteLimits.MAX_MOODS)
        assertEquals(12, TasteLimits.MAX_ARTISTS)

        assertNotNull(TasteValidation.validateGenreCount(TasteLimits.MIN_GENRES - 1))
        assertNull(TasteValidation.validateGenreCount(TasteLimits.MIN_GENRES))
        assertNull(TasteValidation.validateGenreCount(TasteLimits.MAX_GENRES))
        assertNotNull(TasteValidation.validateGenreCount(TasteLimits.MAX_GENRES + 1))

        assertNotNull(TasteValidation.validateMoodCount(TasteLimits.MIN_MOODS - 1))
        assertNull(TasteValidation.validateMoodCount(TasteLimits.MIN_MOODS))
        assertNull(TasteValidation.validateMoodCount(TasteLimits.MAX_MOODS))
        assertNotNull(TasteValidation.validateMoodCount(TasteLimits.MAX_MOODS + 1))

        assertNotNull(TasteValidation.validateArtistCount(TasteLimits.MIN_ARTISTS - 1))
        assertNull(TasteValidation.validateArtistCount(TasteLimits.MIN_ARTISTS))
        assertNull(TasteValidation.validateArtistCount(TasteLimits.MAX_ARTISTS))
        assertNotNull(TasteValidation.validateArtistCount(TasteLimits.MAX_ARTISTS + 1))
    }

    @Test
    fun pickerCachesCatalogForSevenDaysCoalescesAndFallsBackWhenOffline() =
        runBlocking {
            val store = FakeTasteStore()
            var now = 10_000_000L
            val gate = CompletableDeferred<Unit>()
            val source =
                FakePickerDataSource().apply {
                    catalogGate = gate
                    catalogHandler = {
                        """
                        {
                          "ok": true,
                          "genres": [
                            {"id":"g1","displayName":"Pop","categoryId":"cat","browseParams":"p1"},
                            {"id":"g2","displayName":"Rock","categoryId":"cat","browseParams":"p2"},
                            {"id":"g3","displayName":"Indie","categoryId":"cat","browseParams":"p3"},
                            {"id":"g4","displayName":"Jazz","categoryId":"cat","browseParams":"p4"},
                            {"id":"g5","displayName":"Electronic","categoryId":"cat","browseParams":"p5"},
                            {"id":"g6","displayName":"Hip-Hop","categoryId":"cat","browseParams":"p6"}
                          ],
                          "moods": [
                            {"id":"m1","displayName":"Chill","categoryId":"cat","browseParams":"m1"},
                            {"id":"m2","displayName":"Focus","categoryId":"cat","browseParams":"m2"},
                            {"id":"m3","displayName":"Party","categoryId":"cat","browseParams":"m3"},
                            {"id":"m4","displayName":"Workout","categoryId":"cat","browseParams":"m4"},
                            {"id":"m5","displayName":"Romance","categoryId":"cat","browseParams":"m5"}
                          ]
                        }
                        """.trimIndent()
                    }
                }

            val repo = TastePickerRepository(source, store, clock = { now })
            val first = async { repo.catalog() }
            val second = async { repo.catalog() }
            gate.complete(Unit)
            val cat1 = first.await()
            val cat2 = second.await()
            assertEquals(1, source.catalogCalls.get())
            assertEquals(cat1, cat2)
            assertEquals(1, store.caches.size)
            val persisted = store.caches.values.first()
            assertEquals(now + TastePickerRepository.CATALOG_TTL_MS, persisted.expiresAtEpochMs)

            // Reopening in a fresh repository instance within 7 days hits Room with zero network.
            now += TastePickerRepository.CATALOG_TTL_MS - 1_000L
            val repo2 = TastePickerRepository(source, store, clock = { now })
            val fromRoom = repo2.catalog()
            assertEquals(1, source.catalogCalls.get())
            assertTrue(fromRoom.genres.any { it.id == "g1" })

            // Offline fallback serves bundled genres/moods and never persists fallback to Room.
            val offlineStore = FakeTasteStore()
            val failingSource =
                FakePickerDataSource().apply {
                    catalogHandler = { throw BackendHttpException(BackendHttpException.Kind.NETWORK, "offline") }
                }
            val offlineRepo = TastePickerRepository(failingSource, offlineStore, clock = { now })
            val fallback = offlineRepo.catalog()
            assertTrue(fallback.genres.size >= TasteLimits.MIN_GENRES)
            assertTrue(fallback.moods.size >= TasteLimits.MIN_MOODS)
            assertTrue(offlineStore.caches.isEmpty())
        }

    @Test
    fun artistSearchRequiresTwoCharsCachesPerQueryAndRespectsCooldown() =
        runBlocking {
            val store = FakeTasteStore()
            var now = 5_000_000L
            var failNext = false
            val source =
                FakePickerDataSource().apply {
                    searchHandler = { query, _ ->
                        if (failNext) {
                            throw BackendHttpException(BackendHttpException.Kind.RATE_LIMITED, "429")
                        }
                        """
                        {
                          "ok": true,
                          "artists": [
                            {"id":"UC1234567890","displayName":"$query Artist","channelId":"UC1234567890"}
                          ]
                        }
                        """.trimIndent()
                    }
                }
            val repo = TastePickerRepository(source, store, clock = { now })

            assertEquals(ArtistSearchState.Idle, repo.searchArtists("a"))
            assertEquals(0, source.searchCalls.get())

            val found = repo.searchArtists("SZA") as ArtistSearchState.Results
            assertEquals(1, found.artists.size)
            assertEquals(1, source.searchCalls.get())

            // Same query normalized hits session cache.
            assertTrue(repo.searchArtists("  sza ") is ArtistSearchState.Results)
            assertEquals(1, source.searchCalls.get())

            // Rate limit opens cooldown; subsequent searches do not hit network until elapsed.
            failNext = true
            assertTrue(repo.searchArtists("Drake") is ArtistSearchState.CoolingDown)
            assertEquals(2, source.searchCalls.get())
            failNext = false
            assertTrue(repo.searchArtists("Weeknd") is ArtistSearchState.CoolingDown)
            assertEquals(2, source.searchCalls.get())

            now += TastePickerRepository.DEFAULT_RATE_LIMIT_COOLDOWN_MS + 1L
            assertTrue(repo.searchArtists("Weeknd") is ArtistSearchState.Results)
            assertEquals(3, source.searchCalls.get())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun searchControllerDebouncesCancelsPriorQueriesAndRateLimitsRetry() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        var now = 10_000L
        val calls = mutableListOf<String>()
        val states = mutableListOf<ArtistSearchState>()
        val controller =
            TasteArtistSearchController(
                source =
                    TasteArtistSearchSource { q ->
                        calls.add(q)
                        ArtistSearchState.Unavailable()
                    },
                scope = scope,
                debounceMs = 400L,
                retryCooldownMs = 2_000L,
                clock = { now },
                onState = { states.add(it) },
            )

        controller.onQueryChanged("sz")
        scope.advanceTimeBy(200L)
        controller.onQueryChanged("sza")
        scope.advanceTimeBy(399L)
        assertTrue(calls.isEmpty())
        scope.advanceTimeBy(2L)
        scope.runCurrent()
        assertEquals(listOf("sza"), calls)

        // First retry succeeds after retry cooldown window, immediate second retry is throttled.
        now += 2_500L
        controller.retry()
        scope.advanceTimeBy(401L)
        scope.runCurrent()
        assertEquals(2, calls.size)

        now += 500L
        controller.retry()
        scope.advanceTimeBy(401L)
        scope.runCurrent()
        assertEquals(2, calls.size)
        assertFalse(states.isEmpty())
    }

    @Test
    fun visibleArtistPickerOptionsOmitsUnmatchedSelectedArtistsWhenSearching() {
        val selected = TasteArtistOption(id = "UCselected1", displayName = "Alka Yagnik", artworkUrl = null)
        val suggested = TasteArtistOption(id = "UCsuggested", displayName = "Arijit Singh", artworkUrl = null)
        val searchResult = TasteArtistOption(id = "UCsearched", displayName = "SZA", artworkUrl = null)

        val initialVisible =
            visibleArtistPickerOptions(
                searching = false,
                selectedArtists = listOf(selected),
                displayedArtists = listOf(suggested, selected),
            )
        assertEquals(listOf("UCselected1", "UCsuggested"), initialVisible.map { it.id })

        val searchVisible =
            visibleArtistPickerOptions(
                searching = true,
                selectedArtists = listOf(selected),
                displayedArtists = listOf(searchResult),
            )
        assertEquals(listOf("UCsearched"), searchVisible.map { it.id })
    }

    @Test
    fun dinoRollLottieAssetsExistAndDefineValidEmbeddedSequences() {
        val appDir = locateAppDir()
        val animationsDir = File(appDir, "src/main/assets/animations")
        for (fileName in listOf("dino_roll_light.json", "dino_roll_dark.json")) {
            val file = File(animationsDir, fileName)
            assertTrue("Missing $fileName", file.isFile)
            val root = JSONObject(file.readText())
            assertEquals(25, root.getInt("fr"))
            assertEquals(0, root.getInt("ip"))
            assertEquals(255, root.getInt("op"))
            assertTrue(root.getInt("w") >= 500)
            assertTrue(root.getInt("h") >= 500)
            val assets = root.getJSONArray("assets")
            val layers = root.getJSONArray("layers")
            assertEquals(255, assets.length())
            assertEquals(255, layers.length())
            val firstAsset = assets.getJSONObject(0)
            assertTrue(firstAsset.getString("p").startsWith("data:image/webp;base64,"))
            assertEquals(1, firstAsset.getInt("e"))
        }
    }

    private fun locateAppDir(): File {
        var candidate: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (candidate != null) {
            if (File(candidate, "src/main/assets").isDirectory) return candidate
            val appChild = File(candidate, "app")
            if (File(appChild, "src/main/assets").isDirectory) return appChild
            candidate = candidate.parentFile
        }
        error("Could not locate app directory with src/main/assets")
    }
}
