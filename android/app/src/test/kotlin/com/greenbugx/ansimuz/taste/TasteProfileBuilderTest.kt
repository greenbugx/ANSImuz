package com.greenbugx.ansimuz.taste

import com.greenbugx.ansimuz.history.ArtistPlayRow
import com.greenbugx.ansimuz.history.TrackPlayRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteProfileBuilderTest {
    private val dayMs = 24L * 60L * 60L * 1000L

    @Test
    fun explicitWeightsFadeOverFourWeeksAndSustainedRealPlaysOvertake() {
        val onboardingTime = 1_000_000L
        val pickedArtist =
            TasteArtist(
                id = "UCpicked00001",
                displayName = "Picked Artist",
                channelId = "UCpicked00001",
                addedAtEpochMs = onboardingTime,
                source = TasteSource.ONBOARDING,
            )
        val genre =
            TasteGenre(
                id = "g1",
                displayName = "Indie",
                categoryId = "FEmusic_moods_and_genres_category",
                browseParams = "p1",
                addedAtEpochMs = onboardingTime,
            )
        val mood =
            TasteMood(
                id = "m1",
                displayName = "Chill",
                categoryId = "FEmusic_moods_and_genres_category",
                browseParams = "p2",
                addedAtEpochMs = onboardingTime,
            )

        // Day 0: explicit artist dominates a single play of another artist.
        val day0Profile =
            TasteProfileBuilder.build(
                genres = listOf(genre),
                moods = listOf(mood),
                artists = listOf(pickedArtist),
                plays =
                    listOf(
                        TrackPlayRow("vidReal0001", "Real Song", "Real Artist", "", 1, onboardingTime),
                    ),
                nowEpochMs = onboardingTime,
            )
        assertEquals("Picked Artist", day0Profile.topArtists.first().displayName)
        assertTrue(day0Profile.topArtists.first().weight > day0Profile.topArtists[1].weight)

        // Day 28 (4 weeks later): explicit pick faded (~1/e = 1.47); frequent recent plays overtake.
        val fourWeeksLater = onboardingTime + (28L * dayMs)
        val day28Profile =
            TasteProfileBuilder.build(
                genres = listOf(genre),
                moods = listOf(mood),
                artists = listOf(pickedArtist),
                plays =
                    listOf(
                        TrackPlayRow(
                            "vidReal0001",
                            "Real Song",
                            "Real Artist",
                            "",
                            8,
                            fourWeeksLater - dayMs,
                        ),
                    ),
                topArtists = listOf(ArtistPlayRow("Real Artist", 8, fourWeeksLater - dayMs)),
                nowEpochMs = fourWeeksLater,
            )
        assertEquals("Real Artist", day28Profile.topArtists.first().displayName)
        assertEquals("Picked Artist", day28Profile.topArtists[1].displayName)
        assertTrue(
            day28Profile.topArtists[1].weight < day0Profile.topArtists.first().weight * 0.4,
        )
    }

    @Test
    fun dislikedAndFastSkippedTracksAreExcludedFromSongSeedsAndPenalized() {
        val now = 10_000_000L
        val profile =
            TasteProfileBuilder.build(
                genres = emptyList(),
                moods = emptyList(),
                artists = emptyList(),
                plays =
                    listOf(
                        TrackPlayRow("vidDisliked", "Bad Song", "Bad Artist", "", 10, now),
                        TrackPlayRow("vidSkipped", "Skip Song", "Skip Artist", "", 10, now),
                        TrackPlayRow("vidGood0001", "Good Song", "Good Artist", "", 2, now - dayMs),
                    ),
                dislikedVideoIds = setOf("vidDisliked"),
                fastSkippedVideoIds = setOf("vidSkipped"),
                nowEpochMs = now,
            )

        assertEquals(listOf("vidGood0001"), profile.seedSongs.map { it.videoId })
        assertFalse(profile.topArtists.any { it.displayName == "Bad Artist" })
        assertFalse(profile.topArtists.any { it.displayName == "Skip Artist" })
    }

    @Test
    fun buildIsDeterministicAndPreferenceKeyChangesWithAnyChoiceChange() {
        val now = 5_000_000L
        val baseGenre = TasteGenre("g1", "Pop", "cat1", "p1", now)
        val baseMood = TasteMood("m1", "Chill", "cat2", "p2", now)
        val baseArtist = TasteArtist("UCartist00001", "Artist One", "UCartist00001", null, now)

        val p1 =
            TasteProfileBuilder.build(
                genres = listOf(baseGenre),
                moods = listOf(baseMood),
                artists = listOf(baseArtist),
                plays = emptyList(),
                userName = "Alex",
                nowEpochMs = now,
            )
        val p2 =
            TasteProfileBuilder.build(
                genres = listOf(baseGenre),
                moods = listOf(baseMood),
                artists = listOf(baseArtist),
                plays = emptyList(),
                userName = "Alex",
                nowEpochMs = now,
            )
        assertEquals(p1, p2)

        val renamed =
            TasteProfileBuilder.build(
                genres = listOf(baseGenre),
                moods = listOf(baseMood),
                artists = listOf(baseArtist),
                plays = emptyList(),
                userName = "Sam",
                nowEpochMs = now,
            )
        val changedGenre =
            TasteProfileBuilder.build(
                genres = listOf(baseGenre, TasteGenre("g2", "Rock", "cat3", "p3", now)),
                moods = listOf(baseMood),
                artists = listOf(baseArtist),
                plays = emptyList(),
                userName = "Alex",
                nowEpochMs = now,
            )
        val changedArtist =
            TasteProfileBuilder.build(
                genres = listOf(baseGenre),
                moods = listOf(baseMood),
                artists = listOf(TasteArtist("UCartist00002", "Artist Two", "UCartist00002", null, now)),
                plays = emptyList(),
                userName = "Alex",
                nowEpochMs = now,
            )
        assertNotEquals(p1.preferenceKey, renamed.preferenceKey)
        assertNotEquals(p1.preferenceKey, changedGenre.preferenceKey)
        assertNotEquals(p1.preferenceKey, changedArtist.preferenceKey)
    }
}
