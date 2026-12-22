package com.greenbugx.ansimuz.playback

/**
 * High-level playback lifecycle states exposed by [Media3PlaybackEngine] and
 * [AnsimuzPlaybackController].
 */
enum class PlaybackState {
    IDLE,
    BUFFERING,
    READY,
    PLAYING,
    PAUSED,
    ENDED,
    ERROR,
    RELEASED,
}

/**
 * Connection state of a client-side [AnsimuzPlaybackController] to
 * [AnsimuzPlaybackService].
 */
enum class PlaybackConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    FAILED,
}

/**
 * Domain error categories reported when stream validation, playback, or
 * lifecycle operations fail.
 */
enum class PlaybackErrorKind {
    INVALID_STREAM,
    NETWORK_ERROR,
    NETWORK_TIMEOUT,
    DNS_ERROR,
    CONNECTION_RESET,
    HTTP_ERROR,
    HTTP_AUTH_ERROR,
    HTTP_NOT_FOUND,
    RATE_LIMITED,
    SERVER_ERROR,
    UNSUPPORTED_FORMAT,
    DECODER_ERROR,
    PROVIDER_ERROR,
    LIFECYCLE_ERROR,
    UNEXPECTED_ERROR,
}

/**
 * Sanitized playback failure descriptor.
 *
 * Never contains signed stream URLs, query parameters, cookies, authorization
 * values, or raw HTTP header maps.
 */
data class PlaybackError(
    val kind: PlaybackErrorKind,
    val message: String,
    val media3ErrorCode: Int? = null,
    val media3ErrorCodeName: String? = null,
    val httpStatusCode: Int? = null,
    val causeSummary: String? = null,
    val retryAfterSeconds: Long? = null,
    val isTransient: Boolean = false,
)

/**
 * Redacted metadata describing the currently loaded stream.
 *
 * Intentionally omits the playable URL and HTTP header values.
 */
data class ActiveStreamInfo(
    val videoId: String?,
    val title: String?,
    val ext: String?,
    val audioCodec: String?,
    val audioBitrateKbps: Double?,
    val durationSeconds: Double?,
    val expiresAtEpochSeconds: Long?,
    val mimeTypeHint: String?,
    val headerCount: Int,
)

/**
 * Immutable snapshot of playback state emitted to [PlaybackListener]s and
 * returned by [Media3PlaybackEngine.snapshot] or [AnsimuzPlaybackController.snapshot].
 */
data class PlaybackSnapshot(
    val state: PlaybackState = PlaybackState.IDLE,
    val streamGeneration: Long = 0L,
    val activeStream: ActiveStreamInfo? = null,
    val positionMs: Long = 0L,
    val durationMs: Long? = null,
    val bufferedPositionMs: Long = 0L,
    val playWhenReady: Boolean = false,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val detectedMimeType: String? = null,
    val detectedCodecs: String? = null,
    val detectedBitrate: Int? = null,
    val detectedSampleRateHz: Int? = null,
    val detectedChannelCount: Int? = null,
    val lastError: PlaybackError? = null,
)
