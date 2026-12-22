package com.greenbugx.ansimuz.playback

/**
 * Observer notified on the player or controller [android.os.Looper] whenever
 * playback state, active stream metadata, selected audio format, or error
 * state changes.
 */
fun interface PlaybackListener {
    fun onPlaybackStateChanged(snapshot: PlaybackSnapshot)
}

/**
 * Observer notified on the controller [android.os.Looper] whenever the
 * service-owned playback queue changes.
 */
fun interface QueueListener {
    fun onQueueChanged(snapshot: QueueSnapshot)
}

/**
 * Observer notified when an [AnsimuzPlaybackController] transitions between
 * connection states with [AnsimuzPlaybackService].
 */
fun interface PlaybackConnectionListener {
    fun onConnectionStateChanged(
        state: PlaybackConnectionState,
        error: PlaybackError?,
    )
}
