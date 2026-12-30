package com.greenbugx.ansimuz.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseClassifierTest {
    @Test
    fun singlesRemainSingleRegardlessOfTrackCountOrDuration() {
        assertEquals(ReleaseKind.SINGLE, ReleaseClassifier.classify("SINGLE", 1, 4L * 60_000L))
        assertEquals(ReleaseKind.SINGLE, ReleaseClassifier.classify("Single", 1, 63L * 60_000L))
        assertEquals(ReleaseKind.SINGLE, ReleaseClassifier.classify("SINGLE", 3, 11L * 60_000L))
        assertEquals(ReleaseKind.SINGLE, ReleaseClassifier.classify("Single", 10, 40L * 60_000L))
        assertEquals(ReleaseKind.SINGLE, ReleaseClassifier.classify(null, 1, null))
        assertEquals(ReleaseKind.SINGLE, ReleaseClassifier.classify("Album", 2, 18L * 60_000L))
        assertEquals(ReleaseKind.SINGLE, ReleaseClassifier.classify("EP", 2, 8L * 60_000L))
    }

    @Test
    fun threeToSixTracksUnderOrEqualThirtyMinutesAreEp() {
        assertEquals(
            ReleaseKind.EP,
            ReleaseClassifier.classify("Album", 3, 12L * 60_000L),
        )
        assertEquals(
            ReleaseKind.EP,
            ReleaseClassifier.classify("EP", 5, 19L * 60_000L),
        )
        assertEquals(
            ReleaseKind.EP,
            ReleaseClassifier.classify("Album", 6, 30L * 60_000L),
        )
    }

    @Test
    fun threeToSixTracksThirtyOneToThirtyThreeMinutesDependOnScene() {
        val thirtyTwoMin = 32L * 60_000L
        val thirtyThreeMin = 33L * 60_000L
        assertEquals(ReleaseKind.EP, ReleaseClassifier.classify("EP", 5, thirtyTwoMin))
        assertEquals(ReleaseKind.EP, ReleaseClassifier.classify(null, 5, thirtyThreeMin))
        assertEquals(ReleaseKind.ALBUM, ReleaseClassifier.classify("Album", 5, thirtyTwoMin))
        assertEquals(ReleaseKind.ALBUM, ReleaseClassifier.classify("Album", 6, 33L * 60_000L + 1_000L))
        assertEquals(ReleaseKind.ALBUM, ReleaseClassifier.classify("EP", 4, 34L * 60_000L))
    }

    @Test
    fun sevenToEightTracksAreEpUnderThirtyMinutesOrSceneTaggedThirtyThree() {
        assertEquals(
            ReleaseKind.EP,
            ReleaseClassifier.classify("Album", 7, 24L * 60_000L),
        )
        assertEquals(
            ReleaseKind.EP,
            ReleaseClassifier.classify(null, 8, 30L * 60_000L),
        )
        assertEquals(
            ReleaseKind.EP,
            ReleaseClassifier.classify("EP", 7, 32L * 60_000L),
        )
        assertEquals(
            ReleaseKind.ALBUM,
            ReleaseClassifier.classify("Album", 7, 31L * 60_000L),
        )
        assertEquals(
            ReleaseKind.ALBUM,
            ReleaseClassifier.classify(null, 8, 31L * 60_000L),
        )
        assertEquals(
            ReleaseKind.ALBUM,
            ReleaseClassifier.classify("EP", 8, 35L * 60_000L),
        )
    }

    @Test
    fun ninePlusTracksAlwaysClassifyAsAlbumExcludingSingles() {
        assertEquals(ReleaseKind.ALBUM, ReleaseClassifier.classify("EP", 9, 20L * 60_000L))
        assertEquals(ReleaseKind.ALBUM, ReleaseClassifier.classify("Album", 12, 42L * 60_000L))
        assertEquals(ReleaseKind.ALBUM, ReleaseClassifier.classify(null, 9, null))
        assertNull(ReleaseClassifier.classify(null, null, null))
    }

    @Test
    fun inspectionRequirementSkipsDefiniteSinglesAndNinePlusAlbums() {
        assertFalse(ReleaseClassifier.needsTrackDurationInspection("SINGLE", 1, null))
        assertFalse(ReleaseClassifier.needsTrackDurationInspection("Album", 2, null))
        assertFalse(ReleaseClassifier.needsTrackDurationInspection("Album", 9, null))
        assertFalse(ReleaseClassifier.needsTrackDurationInspection("Album", 5, 25L * 60_000L))
        assertTrue(ReleaseClassifier.needsTrackDurationInspection("Album", 5, null))
        assertTrue(ReleaseClassifier.needsTrackDurationInspection("EP", 7, null))
        assertTrue(ReleaseClassifier.needsTrackDurationInspection(null, null, null))
    }
}
