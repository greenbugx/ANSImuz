package com.greenbugx.ansimuz.music.identity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMatcherTest {
    private fun candidate(
        id: String,
        title: String,
        artists: List<String>,
        durationMs: Long? = 200_000L,
    ) = CatalogCandidate(id, title, artists, null, durationMs)

    @Test
    fun exactTitleAndArtistMatchIsAccepted() {
        val result =
            TrackMatcher.bestMatch(
                title = "Caroline",
                artistNames = listOf("Aminé"),
                durationMs = 209_640L,
                candidates = listOf(candidate("vid1", "Caroline", listOf("Aminé"), 209_640L)),
            )
        assertNotNull(result)
        assertEquals("vid1", result!!.candidate.videoId)
        assertTrue(result.score >= TrackMatcher.ACCEPT_THRESHOLD)
    }

    @Test
    fun durationMismatchIsRejected() {
        val result =
            TrackMatcher.bestMatch(
                title = "Caroline",
                artistNames = listOf("Aminé"),
                durationMs = 209_640L,
                candidates = listOf(candidate("vid1", "Caroline", listOf("Aminé"), 400_000L)),
            )
        assertNull(result)
    }

    @Test
    fun remixVersionDoesNotMatchTheStudioRecording() {
        val result =
            TrackMatcher.bestMatch(
                title = "Caroline",
                artistNames = listOf("Aminé"),
                durationMs = 209_640L,
                candidates = listOf(candidate("remix", "Caroline (Remix)", listOf("Aminé"), 209_640L)),
            )
        assertNull(result)
    }

    @Test
    fun liveVersionMatchesOnlyItsOwnRecording() {
        val result =
            TrackMatcher.bestMatch(
                title = "Caroline (Live)",
                artistNames = listOf("Aminé"),
                durationMs = 209_640L,
                candidates = listOf(candidate("live", "Caroline (Live)", listOf("Aminé"), 209_640L)),
            )
        assertNotNull(result)
        assertEquals("live", result!!.candidate.videoId)
    }

    @Test
    fun featuredArtistFormattingStillMatches() {
        val result =
            TrackMatcher.bestMatch(
                title = "Spicy (feat. Post Malone)",
                artistNames = listOf("Ty Dolla \$ign"),
                durationMs = 143_000L,
                candidates = listOf(candidate("spicy", "Spicy feat. Post Malone", listOf("Ty Dolla \$ign"), 143_000L)),
            )
        assertNotNull(result)
    }

    @Test
    fun ambiguousCandidatesAreRejectedWithoutIsrc() {
        val result =
            TrackMatcher.bestMatch(
                title = "Intro",
                artistNames = listOf("Some Artist"),
                durationMs = 60_000L,
                candidates =
                    listOf(
                        candidate("a", "Intro", listOf("Some Artist"), 60_000L),
                        candidate("b", "Intro", listOf("Some Artist"), 61_000L),
                    ),
            )
        assertNull(result)
    }

    @Test
    fun isrcResolvesAnOtherwiseAmbiguousPair() {
        val result =
            TrackMatcher.bestMatch(
                title = "Intro",
                artistNames = listOf("Some Artist"),
                durationMs = 60_000L,
                candidates =
                    listOf(
                        candidate("a", "Intro", listOf("Some Artist"), 60_000L),
                        candidate("b", "Intro", listOf("Some Artist"), 61_000L),
                    ),
                isrc = "USABC1234567",
                candidateIsrcs = mapOf("b" to "USABC1234567"),
            )
        assertNotNull(result)
        assertEquals("b", result!!.candidate.videoId)
        assertTrue(result.isrcMatched)
    }

    @Test
    fun exactIsrcWinsEvenWhenHeuristicScoreIsLow() {
        val result =
            TrackMatcher.bestMatch(
                title = "Completely Different Edition",
                artistNames = listOf("Some Artist"),
                durationMs = 60_000L,
                candidates = listOf(candidate("isrc", "Unknown Catalog Title", listOf("Various"), 400_000L)),
                isrc = "USABC1234567",
                candidateIsrcs = mapOf("isrc" to "usabc1234567"),
            )
        assertNotNull(result)
        assertEquals("isrc", result!!.candidate.videoId)
        assertTrue(result.isrcMatched)
    }

    @Test
    fun isrcWithoutComparableCandidateIdStillRejectsAmbiguousPair() {
        val result =
            TrackMatcher.bestMatch(
                title = "Intro",
                artistNames = listOf("Some Artist"),
                durationMs = 60_000L,
                candidates =
                    listOf(
                        candidate("a", "Intro", listOf("Some Artist"), 60_000L),
                        candidate("b", "Intro", listOf("Some Artist"), 61_000L),
                    ),
                isrc = "USABC1234567",
                candidateIsrcs = mapOf("b" to "USDIFFERENT99"),
            )
        assertNull(result)
    }

    @Test
    fun unrelatedCandidateIsRejected() {
        val result =
            TrackMatcher.bestMatch(
                title = "Caroline",
                artistNames = listOf("Aminé"),
                durationMs = 209_640L,
                candidates = listOf(candidate("other", "Bohemian Rhapsody", listOf("Queen"), 354_000L)),
            )
        assertNull(result)
    }

    @Test
    fun normalizationDropsBracketGroupsAndPunctuation() {
        assertEquals("caroline", TrackMatcher.normalized("Caroline [Remix]!"))
        assertEquals("song", TrackMatcher.normalized("Song (feat. Someone)"))
    }

    @Test
    fun cleanAndExplicitVersionsDoNotCollapseIntoEachOther() {
        val result =
            TrackMatcher.bestMatch(
                title = "Song (Clean)",
                artistNames = listOf("Artist"),
                durationMs = 200_000L,
                candidates = listOf(candidate("explicit", "Song (Explicit)", listOf("Artist"), 200_000L)),
            )
        assertNull(result)
    }

    @Test
    fun conflictingAlbumHintLowersScoreWhileMatchingAlbumDoesNot() {
        val base = CatalogCandidate("vid", "Caroline", listOf("Aminé"), "Caroline", 209_640L)
        val matching =
            TrackMatcher.score(
                title = "Caroline",
                artistNames = listOf("Aminé"),
                durationMs = 209_640L,
                candidate = base,
                albumTitle = "Caroline",
            )
        val noAlbum =
            TrackMatcher.score(
                title = "Caroline",
                artistNames = listOf("Aminé"),
                durationMs = 209_640L,
                candidate = base,
                albumTitle = null,
            )
        val conflicting =
            TrackMatcher.score(
                title = "Caroline",
                artistNames = listOf("Aminé"),
                durationMs = 209_640L,
                candidate = base,
                albumTitle = "A Completely Different Record",
            )
        assertEquals(noAlbum, matching, 0.0001)
        assertTrue(conflicting < noAlbum)
    }
}
