package com.greenbugx.ansimuz.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NotificationControlsTest {
    @Test
    fun trackLikeKeyPrefersTrimmedProviderIdThenSourceUrlThenTitle() {
        assertEquals(
            "vid-123",
            PlaybackTrackIdentity.trackLikeKey(" vid-123 ", "https://youtube.com/watch?v=x", "Title"),
        )
        assertEquals(
            "https://youtube.com/watch?v=x",
            PlaybackTrackIdentity.trackLikeKey("   ", " https://youtube.com/watch?v=x ", "Title"),
        )
        assertEquals(
            "Fallback Title",
            PlaybackTrackIdentity.trackLikeKey(null, "", "  Fallback Title  "),
        )
        assertEquals(
            "",
            PlaybackTrackIdentity.trackLikeKey(null, "  ", "   "),
        )
    }

    @Test
    fun notificationButtonSignatureChangesOnlyOnRelevantVisualState() {
        val base =
            PlaybackTrackIdentity.notificationButtonSignature(
                shuffleEnabled = false,
                hasCurrentTrack = true,
                isCurrentTrackLiked = false,
            )
        assertEquals(
            base,
            PlaybackTrackIdentity.notificationButtonSignature(
                shuffleEnabled = false,
                hasCurrentTrack = true,
                isCurrentTrackLiked = false,
            ),
        )
        assertNotEquals(
            base,
            PlaybackTrackIdentity.notificationButtonSignature(
                shuffleEnabled = true,
                hasCurrentTrack = true,
                isCurrentTrackLiked = false,
            ),
        )
        assertNotEquals(
            base,
            PlaybackTrackIdentity.notificationButtonSignature(
                shuffleEnabled = false,
                hasCurrentTrack = true,
                isCurrentTrackLiked = true,
            ),
        )
        assertNotEquals(
            base,
            PlaybackTrackIdentity.notificationButtonSignature(
                shuffleEnabled = false,
                hasCurrentTrack = false,
                isCurrentTrackLiked = false,
            ),
        )
    }
}
