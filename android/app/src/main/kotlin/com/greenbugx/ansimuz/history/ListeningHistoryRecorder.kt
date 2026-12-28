package com.greenbugx.ansimuz.history

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Fire-and-forget write path for listening history, used by
 * `AnsimuzPlaybackService` (never by screens) so background and auto-advanced
 * playback are counted too.
 *
 * All database work runs on [Dispatchers.IO]. Never the Android main thread.
 * Failures are logged and swallowed: history recording must never break
 * playback.
 */
class ListeningHistoryRecorder(
    context: Context,
) {
    private val database = ListeningHistoryDatabase.getInstance(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Upserts the song details and appends one listen row asynchronously.
     */
    fun recordPlay(
        videoId: String,
        title: String,
        artist: String,
        artworkUrl: String,
        playedAtEpochMs: Long,
    ) {
        val cleanVideoId = videoId.trim()
        if (cleanVideoId.isEmpty()) return
        scope.launch {
            runCatching {
                database.listeningHistoryDao().recordPlay(
                    track =
                        TrackEntity(
                            videoId = cleanVideoId,
                            title = title.trim(),
                            artist = artist.trim(),
                            artworkUrl = artworkUrl.trim(),
                        ),
                    playedAtEpochMs = playedAtEpochMs,
                )
            }.onFailure { error ->
                Log.w(TAG, "Failed to record play (${error::class.java.simpleName}).")
            }
        }
    }

    companion object {
        private const val TAG = "AnsimuzHistory"
    }
}
