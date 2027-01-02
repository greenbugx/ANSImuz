package com.greenbugx.ansimuz.ui.navigation

import androidx.compose.ui.geometry.Rect
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import com.greenbugx.ansimuz.playback.QueueSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomDockMathTest {
    @Test
    fun bottomDockPlaybackActiveReflectsPlayingVsPausedStoppedStates() {
        val idleQueue = QueueSnapshot()
        assertFalse(
            isBottomDockPlaybackActive(
                PlaybackSnapshot(state = PlaybackState.IDLE, isPlaying = false),
                idleQueue,
            ),
        )
        assertFalse(
            isBottomDockPlaybackActive(
                PlaybackSnapshot(state = PlaybackState.PAUSED, isPlaying = false),
                idleQueue,
            ),
        )
        assertFalse(
            isBottomDockPlaybackActive(
                PlaybackSnapshot(state = PlaybackState.ENDED, isPlaying = false),
                idleQueue,
            ),
        )
        assertFalse(
            isBottomDockPlaybackActive(
                PlaybackSnapshot(state = PlaybackState.ERROR, isPlaying = false, playWhenReady = true),
                idleQueue,
            ),
        )

        assertTrue(
            isBottomDockPlaybackActive(
                PlaybackSnapshot(state = PlaybackState.PLAYING, isPlaying = true),
                idleQueue,
            ),
        )
        assertTrue(
            isBottomDockPlaybackActive(
                PlaybackSnapshot(state = PlaybackState.BUFFERING, isPlaying = false, playWhenReady = true),
                idleQueue,
            ),
        )
        assertTrue(
            isBottomDockPlaybackActive(
                PlaybackSnapshot(state = PlaybackState.READY, isPlaying = false, playWhenReady = true),
                QueueSnapshot(isResolving = true),
            ),
        )
    }

    @Test
    fun normalizedMiniArtworkRectRemovesDockHideTranslationAcrossPlayerProgress() {
        assertNull(computeNormalizedMiniArtworkRect(Rect(0f, 0f, 0f, 44f), playerProgress = 0f))

        val rectAtRest = Rect(40f, 1400f, 128f, 1488f)
        assertEquals(rectAtRest, computeNormalizedMiniArtworkRect(rectAtRest, playerProgress = 0f))

        val rectWhileFullPlayerOpen = Rect(40f, 1428f, 128f, 1516f)
        assertEquals(rectAtRest, computeNormalizedMiniArtworkRect(rectWhileFullPlayerOpen, playerProgress = 1f))

        val rectMidMorph = Rect(40f, 1414f, 128f, 1502f)
        assertEquals(rectAtRest, computeNormalizedMiniArtworkRect(rectMidMorph, playerProgress = 0.5f))
    }
}
