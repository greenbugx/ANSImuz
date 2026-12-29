package com.greenbugx.ansimuz.playback

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Provider creating an isolated [DataSource.Factory] per resolved stream so
 * HTTP headers never bleed across track switches or into shared global state.
 */
@OptIn(UnstableApi::class)
internal interface HttpDataSourceFactoryProvider {
    fun create(
        userAgent: String?,
        requestHeaders: Map<String, String>,
    ): DataSource.Factory

    fun createForStream(
        userAgent: String?,
        requestHeaders: Map<String, String>,
        contentLengthBytes: Long?,
        rangeChunkSizeBytes: Long?,
    ): DataSource.Factory = create(userAgent, requestHeaders)
}

@OptIn(UnstableApi::class)
internal object DefaultHttpDataSourceFactoryProvider : HttpDataSourceFactoryProvider {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000

    fun createRawHttpFactory(
        userAgent: String?,
        requestHeaders: Map<String, String>,
    ): DataSource.Factory =
        DefaultHttpDataSource
            .Factory()
            .setAllowCrossProtocolRedirects(false)
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(requestHeaders)

    override fun create(
        userAgent: String?,
        requestHeaders: Map<String, String>,
    ): DataSource.Factory =
        createForStream(
            userAgent = userAgent,
            requestHeaders = requestHeaders,
            contentLengthBytes = null,
            rangeChunkSizeBytes = null,
        )

    override fun createForStream(
        userAgent: String?,
        requestHeaders: Map<String, String>,
        contentLengthBytes: Long?,
        rangeChunkSizeBytes: Long?,
    ): DataSource.Factory {
        val upstream = createRawHttpFactory(userAgent, requestHeaders)
        return BoundedRangeDataSource.Factory(
            upstreamFactory = upstream,
            contentLengthHint = contentLengthBytes,
            chunkBytesHint = rangeChunkSizeBytes,
            headCache = StreamHeadCache.shared,
        )
    }
}

/**
 * Adapter driving an **externally owned** Media3 [ExoPlayer] instance from
 * ANSImuz [ResolvedAudioStream] objects.
 *
 * Ownership and threading contract:
 * - Does **not** create or release [ExoPlayer]. In production,
 *   [AnsimuzPlaybackService] creates and owns the single [ExoPlayer] instance
 *   and passes it here. Calling [release] detaches this adapter's listener and
 *   marks the adapter [PlaybackState.RELEASED] without releasing the owner's
 *   [ExoPlayer].
 * - All player interactions and [PlaybackListener] callbacks execute on
 *   `player.applicationLooper` ([looper]). Commands invoked off [looper] are
 *   posted via [Handler.post] without blocking or spawning extra threads.
 * - [snapshot] is safe to read from any thread: on [looper] it refreshes live
 *   position, duration, and buffered position from [ExoPlayer]; off [looper] it
 *   returns the latest immutable published snapshot.
 * - Isolates HTTP headers per stream using a fresh [DefaultHttpDataSource.Factory]
 *   and [ProgressiveMediaSource.Factory] for each [play] call.
 * - Never logs signed stream URLs, query parameters, cookies, authorization
 *   values, or raw HTTP header maps.
 */
@OptIn(UnstableApi::class)
class Media3PlaybackEngine internal constructor(
    private val player: ExoPlayer,
    private val dataSourceFactoryProvider: HttpDataSourceFactoryProvider = DefaultHttpDataSourceFactoryProvider,
) {
    val looper: Looper = player.applicationLooper

    private val handler: Handler = Handler(looper)
    private val listeners = CopyOnWriteArrayList<PlaybackListener>()
    private val released = AtomicBoolean(false)

    @Volatile
    private var currentSnapshot: PlaybackSnapshot = PlaybackSnapshot()

    // Fields below are accessed exclusively on [looper].
    private var streamGeneration: Long = 0L
    private var activeStreamTag: Long? = null
    private var activeStream: ActiveStreamInfo? = null
    private var lastError: PlaybackError? = null
    private var detectedMimeType: String? = null
    private var detectedCodecs: String? = null
    private var detectedBitrate: Int? = null
    private var detectedSampleRateHz: Int? = null
    private var detectedChannelCount: Int? = null

    private val playerListener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (isEventStale()) return
                when (playbackState) {
                    Player.STATE_IDLE -> clearDetectedAudioFormat()
                    Player.STATE_READY -> updateDetectedAudioFormat(player.currentTracks)
                }
                publishCurrentState()
            }

            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                if (isEventStale()) return
                if (mediaItem == null) {
                    clearDetectedAudioFormat()
                } else {
                    updateDetectedAudioFormat(player.currentTracks)
                }
                publishCurrentState()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isEventStale()) return
                publishCurrentState()
            }

            override fun onPlayWhenReadyChanged(
                playWhenReady: Boolean,
                reason: Int,
            ) {
                if (isEventStale()) return
                publishCurrentState()
            }

            override fun onIsLoadingChanged(isLoading: Boolean) {
                if (isEventStale()) return
                publishCurrentState()
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (isEventStale()) return
                updateDetectedAudioFormat(tracks)
                publishCurrentState()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (isEventStale()) return
                publishCurrentState()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (released.get() || activeStreamTag == null) return
                val currentTag = player.currentMediaItem?.localConfiguration?.tag
                if (currentTag is Long && currentTag != activeStreamTag) return
                lastError = mapPlaybackError(error)
                publishCurrentState()
            }
        }

    init {
        if (Looper.myLooper() == looper) {
            player.addListener(playerListener)
        } else {
            handler.post {
                if (!released.get()) {
                    player.addListener(playerListener)
                }
            }
        }
    }

    /**
     * Adds a listener notified on [looper]. Ignored after [release].
     */
    fun addListener(listener: PlaybackListener) {
        if (released.get()) return
        listeners.addIfAbsent(listener)
    }

    /**
     * Removes a previously registered listener.
     */
    fun removeListener(listener: PlaybackListener) {
        listeners.remove(listener)
    }

    /**
     * Returns an immutable playback snapshot. Safe to call from any thread.
     */
    fun snapshot(): PlaybackSnapshot {
        if (released.get()) return currentSnapshot
        if (Looper.myLooper() == looper) {
            return buildSnapshot().also { currentSnapshot = it }
        }
        return currentSnapshot
    }

    /**
     * Validates [stream], builds an isolated per-stream progressive HTTPS
     * media source with session metadata derived strictly from available
     * [ResolvedAudioStream] and optional [metadataOverride] fields, and begins
     * playback immediately.
     */
    fun play(
        stream: ResolvedAudioStream,
        metadataOverride: QueueTrackMetadata? = null,
        initialPositionMs: Long = 0L,
        autoPlay: Boolean = true,
    ) {
        if (released.get()) {
            recordReleasedCommandError("play")
            return
        }
        val validated =
            try {
                validateStream(stream)
            } catch (error: StreamValidationException) {
                runOnLooper {
                    if (released.get()) return@runOnLooper
                    streamGeneration += 1L
                    activeStreamTag = null
                    activeStream = null
                    clearDetectedAudioFormat()
                    lastError =
                        PlaybackError(
                            kind = PlaybackErrorKind.INVALID_STREAM,
                            message = error.sanitizedMessage,
                            causeSummary = error.causeSummary,
                        )
                    player.stop()
                    player.clearMediaItems()
                    publishCurrentState()
                }
                return
            }

        runOnLooper {
            if (released.get()) return@runOnLooper
            val generation = streamGeneration + 1L
            streamGeneration = generation
            activeStreamTag = generation

            val mimeTypeHint = inferMimeTypeHint(stream.ext)
            val resolvedTitle = metadataOverride?.title?.takeIf { it.isNotBlank() } ?: stream.title
            val resolvedVideoId = metadataOverride?.mediaId?.takeIf { it.isNotBlank() } ?: stream.videoId
            val resolvedDurationSeconds =
                stream.durationSeconds
                    ?: metadataOverride?.durationMs?.takeIf { it > 0L }?.let { it / 1000.0 }
            activeStream =
                ActiveStreamInfo(
                    videoId = resolvedVideoId,
                    title = resolvedTitle,
                    ext = stream.ext,
                    audioCodec = stream.audioCodec,
                    audioBitrateKbps = stream.audioBitrateKbps,
                    durationSeconds = resolvedDurationSeconds,
                    expiresAtEpochSeconds = stream.expiresAtEpochSeconds,
                    mimeTypeHint = mimeTypeHint,
                    headerCount = validated.headerCount,
                )
            lastError = null
            clearDetectedAudioFormat()

            val dataSourceFactory =
                dataSourceFactoryProvider.createForStream(
                    userAgent = validated.userAgent,
                    requestHeaders = validated.otherHeaders,
                    contentLengthBytes = stream.contentLengthBytes,
                    rangeChunkSizeBytes = stream.rangeChunkSizeBytes,
                )
            val metadata = buildMediaMetadata(stream, metadataOverride)
            val mediaId = resolvedVideoId?.takeIf { it.isNotBlank() } ?: "stream-$generation"
            val mediaItem =
                MediaItem
                    .Builder()
                    .setMediaId(mediaId)
                    .setUri(validated.uri)
                    .setTag(generation)
                    .setMediaMetadata(metadata)
                    .apply {
                        if (mimeTypeHint != null) {
                            setMimeType(mimeTypeHint)
                        }
                    }.build()
            val mediaSource =
                ProgressiveMediaSource
                    .Factory(dataSourceFactory)
                    .setContinueLoadingCheckIntervalBytes(256 * 1024)
                    .createMediaSource(mediaItem)

            val clampedStartMs =
                if (initialPositionMs > 0L) {
                    val maxDurMs =
                        resolvedDurationSeconds?.takeIf { it.isFinite() && it > 0.0 }?.let {
                            (it * 1000.0)
                                .toLong()
                        }
                    if (maxDurMs != null) initialPositionMs.coerceIn(0L, maxDurMs) else initialPositionMs
                } else {
                    0L
                }
            if (clampedStartMs > 0L) {
                player.setMediaSource(mediaSource, clampedStartMs)
            } else {
                player.setMediaSource(
                    mediaSource,
                    // resetPosition = true
                    true,
                )
            }
            player.playWhenReady = autoPlay
            player.prepare()
            publishCurrentState()
        }
    }

    /**
     * Pauses playback if a stream is active.
     */
    fun pause() {
        if (released.get()) {
            recordReleasedCommandError("pause")
            return
        }
        runOnLooper {
            if (released.get()) return@runOnLooper
            if (lastError != null || activeStream == null) return@runOnLooper
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                return@runOnLooper
            }
            player.pause()
            publishCurrentState()
        }
    }

    /**
     * Resumes playback of a loaded, non-ended, non-errored stream.
     */
    fun resume() {
        if (released.get()) {
            recordReleasedCommandError("resume")
            return
        }
        runOnLooper {
            if (released.get()) return@runOnLooper
            if (lastError != null || activeStream == null) return@runOnLooper
            if (player.playbackState == Player.STATE_IDLE) return@runOnLooper
            if (player.playbackState == Player.STATE_ENDED) {
                player.seekTo(0L)
                player.play()
                publishCurrentState()
                return@runOnLooper
            }
            player.play()
            publishCurrentState()
        }
    }

    /**
     * Seeks within the active stream. Negative positions clamp to `0`; when
     * duration is known, positions beyond duration clamp to `duration`.
     */
    fun seekTo(positionMs: Long) {
        if (released.get()) {
            recordReleasedCommandError("seekTo")
            return
        }
        runOnLooper {
            if (released.get()) return@runOnLooper
            if (lastError != null || activeStream == null) return@runOnLooper
            val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
            val clamped =
                if (duration != null) {
                    positionMs.coerceIn(0L, duration)
                } else {
                    positionMs.coerceAtLeast(0L)
                }
            player.seekTo(clamped)
            publishCurrentState()
        }
    }

    /**
     * Stops playback, clears the active media source and error state, and
     * returns the adapter to [PlaybackState.IDLE].
     */
    fun stop() {
        if (released.get()) {
            recordReleasedCommandError("stop")
            return
        }
        runOnLooper {
            if (released.get()) return@runOnLooper
            streamGeneration += 1L
            activeStreamTag = null
            activeStream = null
            lastError = null
            clearDetectedAudioFormat()
            player.stop()
            player.clearMediaItems()
            publishCurrentState()
        }
    }

    /**
     * Detaches this adapter from the externally owned [ExoPlayer] and clears
     * all registered listeners.
     *
     * Idempotent. Does **not** release [ExoPlayer]; ownership remains with the
     * caller (e.g., [AnsimuzPlaybackService]).
     */
    fun release() {
        if (!released.compareAndSet(false, true)) {
            return
        }
        listeners.clear()
        val generation = currentSnapshot.streamGeneration + 1L
        currentSnapshot =
            PlaybackSnapshot(
                state = PlaybackState.RELEASED,
                streamGeneration = generation,
            )
        val detach =
            Runnable {
                streamGeneration = maxOf(streamGeneration, generation)
                activeStreamTag = null
                activeStream = null
                lastError = null
                clearDetectedAudioFormat()
                player.removeListener(playerListener)
            }
        if (Looper.myLooper() == looper) {
            detach.run()
        } else {
            handler.post(detach)
        }
    }

    private fun recordReleasedCommandError(operation: String) {
        val snap = currentSnapshot
        currentSnapshot =
            snap.copy(
                state = PlaybackState.RELEASED,
                lastError =
                    PlaybackError(
                        kind = PlaybackErrorKind.LIFECYCLE_ERROR,
                        message = "Cannot invoke '$operation' after playback engine has been released.",
                    ),
            )
    }

    private fun runOnLooper(action: () -> Unit) {
        if (Looper.myLooper() == looper) {
            action()
        } else {
            handler.post(action)
        }
    }

    private fun isEventStale(): Boolean {
        if (released.get()) return true
        val expectedTag = activeStreamTag ?: return false
        val currentTag = player.currentMediaItem?.localConfiguration?.tag ?: return false
        return currentTag != expectedTag
    }

    private fun updateDetectedAudioFormat(tracks: Tracks) {
        val selected = AudioFormatMetadata.extractSelectedAudioTrackFormat(tracks)
        detectedMimeType = selected?.sampleMimeType
        detectedCodecs = selected?.codecs
        detectedBitrate = selected?.bitrate?.takeIf { it > 0 }
        detectedSampleRateHz = selected?.sampleRate?.takeIf { it > 0 }
        detectedChannelCount = selected?.channelCount?.takeIf { it > 0 }
    }

    private fun clearDetectedAudioFormat() {
        detectedMimeType = null
        detectedCodecs = null
        detectedBitrate = null
        detectedSampleRateHz = null
        detectedChannelCount = null
    }

    private fun buildSnapshot(): PlaybackSnapshot {
        if (released.get()) {
            return currentSnapshot
        }
        val state =
            when {
                lastError != null -> PlaybackState.ERROR
                player.playbackState == Player.STATE_IDLE -> PlaybackState.IDLE
                player.playbackState == Player.STATE_BUFFERING -> PlaybackState.BUFFERING
                player.playbackState == Player.STATE_ENDED -> PlaybackState.ENDED
                player.playbackState == Player.STATE_READY ->
                    when {
                        player.isPlaying -> PlaybackState.PLAYING
                        !player.playWhenReady -> PlaybackState.PAUSED
                        else -> PlaybackState.READY
                    }
                else -> PlaybackState.IDLE
            }
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it >= 0L }
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L)
        return PlaybackSnapshot(
            state = state,
            streamGeneration = streamGeneration,
            activeStream = activeStream,
            positionMs = positionMs,
            durationMs = durationMs,
            bufferedPositionMs = bufferedPositionMs,
            playWhenReady = player.playWhenReady,
            isPlaying = player.isPlaying,
            isLoading = player.isLoading,
            detectedMimeType = detectedMimeType,
            detectedCodecs = detectedCodecs,
            detectedBitrate = detectedBitrate,
            detectedSampleRateHz = detectedSampleRateHz,
            detectedChannelCount = detectedChannelCount,
            lastError = lastError,
        )
    }

    private fun publishCurrentState() {
        val snapshot = buildSnapshot()
        currentSnapshot = snapshot
        for (listener in listeners) {
            listener.onPlaybackStateChanged(snapshot)
        }
    }

    private class StreamValidationException(
        val sanitizedMessage: String,
        val causeSummary: String? = null,
    ) : Exception(sanitizedMessage)

    private data class ValidatedStream(
        val uri: Uri,
        val userAgent: String?,
        val otherHeaders: Map<String, String>,
        val headerCount: Int,
    )

    companion object {
        private const val MAX_CAUSE_DEPTH = 8
        private const val USER_AGENT_HEADER = "user-agent"

        private fun extractRetryAfterSeconds(headers: Map<String, List<String>>?): Long? {
            if (headers.isNullOrEmpty()) return null
            val raw =
                headers.entries
                    .firstOrNull { it.key.equals("retry-after", ignoreCase = true) }
                    ?.value
                    ?.firstOrNull()
                    ?.trim() ?: return null
            return raw.toLongOrNull()?.takeIf { it > 0L }?.coerceAtMost(300L)
        }

        private val TOKEN_CHAR_TABLE =
            BooleanArray(128).apply {
                for (c in '0'..'9') this[c.code] = true
                for (c in 'a'..'z') this[c.code] = true
                for (c in 'A'..'Z') this[c.code] = true
                for (c in "!#$%&'*+-.^_`|~") this[c.code] = true
            }

        private fun buildMediaMetadata(
            stream: ResolvedAudioStream,
            override: QueueTrackMetadata?,
        ): MediaMetadata {
            val builder = MediaMetadata.Builder()
            val title = override?.title?.takeIf { it.isNotBlank() } ?: stream.title?.takeIf { it.isNotBlank() }
            title?.let { builder.setTitle(it) }
            override?.artist?.takeIf { it.isNotBlank() }?.let { builder.setArtist(it) }
            override?.album?.takeIf { it.isNotBlank() }?.let { builder.setAlbumTitle(it) }
            val durationMs =
                override?.durationMs?.takeIf { it > 0L }
                    ?: stream.durationSeconds?.takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000.0).toLong() }
            durationMs?.let { builder.setDurationMs(it) }
            override?.artworkUri?.takeIf { it.isNotBlank() }?.let { builder.setArtworkUri(Uri.parse(it)) }
            return builder.build()
        }

        internal fun mapPlaybackError(error: PlaybackException): PlaybackError {
            val code = error.errorCode
            val codeName = error.errorCodeName
            var cause: Throwable? = error.cause
            var depth = 0
            while (cause != null && depth < MAX_CAUSE_DEPTH) {
                when (cause) {
                    is HttpDataSource.InvalidResponseCodeException -> {
                        val status = cause.responseCode
                        val retryAfter = extractRetryAfterSeconds(cause.headerFields)
                        val (kind, msg, transient) =
                            when (status) {
                                401 ->
                                    Triple(
                                        PlaybackErrorKind.HTTP_AUTH_ERROR,
                                        "HTTP 401: stream authorization rejected.",
                                        false,
                                    )
                                403 ->
                                    Triple(
                                        PlaybackErrorKind.HTTP_AUTH_ERROR,
                                        "HTTP 403: stream URL expired or rejected.",
                                        true,
                                    )
                                404 ->
                                    Triple(
                                        PlaybackErrorKind.HTTP_NOT_FOUND,
                                        "HTTP 404: audio stream not found.",
                                        false,
                                    )
                                410 -> Triple(PlaybackErrorKind.HTTP_AUTH_ERROR, "HTTP 410: stream URL expired.", true)
                                429 ->
                                    Triple(
                                        PlaybackErrorKind.RATE_LIMITED,
                                        "HTTP 429: audio CDN rate limit reached.",
                                        true,
                                    )
                                in 500..599 ->
                                    Triple(
                                        PlaybackErrorKind.SERVER_ERROR,
                                        "HTTP $status: audio server error.",
                                        true,
                                    )
                                else ->
                                    Triple(
                                        PlaybackErrorKind.HTTP_ERROR,
                                        "HTTP $status while streaming audio.",
                                        false,
                                    )
                            }
                        return PlaybackError(
                            kind = kind,
                            message = msg,
                            media3ErrorCode = code,
                            media3ErrorCodeName = codeName,
                            httpStatusCode = status,
                            causeSummary = cause::class.java.simpleName,
                            retryAfterSeconds = retryAfter,
                            isTransient = transient,
                        )
                    }
                    is HttpDataSource.InvalidContentTypeException -> {
                        return PlaybackError(
                            kind = PlaybackErrorKind.UNSUPPORTED_FORMAT,
                            message = "Unsupported audio content type.",
                            media3ErrorCode = code,
                            media3ErrorCodeName = codeName,
                            causeSummary = cause::class.java.simpleName,
                            isTransient = false,
                        )
                    }
                    is HttpDataSource.CleartextNotPermittedException -> {
                        return PlaybackError(
                            kind = PlaybackErrorKind.INVALID_STREAM,
                            message = "Cleartext HTTP playback is not permitted.",
                            media3ErrorCode = code,
                            media3ErrorCodeName = codeName,
                            causeSummary = cause::class.java.simpleName,
                            isTransient = false,
                        )
                    }
                    is java.net.SocketTimeoutException -> {
                        return PlaybackError(
                            kind = PlaybackErrorKind.NETWORK_TIMEOUT,
                            message = "Connection timed out while streaming audio.",
                            media3ErrorCode = code,
                            media3ErrorCodeName = codeName,
                            causeSummary = cause::class.java.simpleName,
                            isTransient = true,
                        )
                    }
                    is java.net.UnknownHostException -> {
                        return PlaybackError(
                            kind = PlaybackErrorKind.DNS_ERROR,
                            message = "Unable to resolve audio server address.",
                            media3ErrorCode = code,
                            media3ErrorCodeName = codeName,
                            causeSummary = cause::class.java.simpleName,
                            isTransient = true,
                        )
                    }
                    is java.net.SocketException,
                    is java.io.EOFException,
                    -> {
                        return PlaybackError(
                            kind = PlaybackErrorKind.CONNECTION_RESET,
                            message = "Connection interrupted while streaming audio.",
                            media3ErrorCode = code,
                            media3ErrorCodeName = codeName,
                            causeSummary = cause::class.java.simpleName,
                            isTransient = true,
                        )
                    }
                    is HttpDataSource.HttpDataSourceException -> {
                        val lowerMsg = cause.message?.lowercase().orEmpty()
                        val (kind, msg) =
                            when {
                                "timed out" in lowerMsg || "timeout" in lowerMsg ->
                                    PlaybackErrorKind.NETWORK_TIMEOUT to "Connection timed out while streaming audio."
                                "reset" in lowerMsg || "closed" in lowerMsg ->
                                    PlaybackErrorKind.CONNECTION_RESET to
                                        "Connection interrupted while streaming audio."
                                "unknownhost" in lowerMsg || "unable to resolve" in lowerMsg ->
                                    PlaybackErrorKind.DNS_ERROR to "Unable to resolve audio server address."
                                else ->
                                    PlaybackErrorKind.NETWORK_ERROR to "Network error while streaming audio."
                            }
                        return PlaybackError(
                            kind = kind,
                            message = msg,
                            media3ErrorCode = code,
                            media3ErrorCodeName = codeName,
                            causeSummary = cause::class.java.simpleName,
                            isTransient = true,
                        )
                    }
                    is ParserException -> {
                        return PlaybackError(
                            kind = PlaybackErrorKind.UNSUPPORTED_FORMAT,
                            message = "Unable to parse audio stream format.",
                            media3ErrorCode = code,
                            media3ErrorCodeName = codeName,
                            causeSummary = cause::class.java.simpleName,
                            isTransient = false,
                        )
                    }
                    is MediaCodecRenderer.DecoderInitializationException,
                    is MediaCodecDecoderException,
                    -> {
                        return PlaybackError(
                            kind = PlaybackErrorKind.DECODER_ERROR,
                            message = "Audio decoder error during playback.",
                            media3ErrorCode = code,
                            media3ErrorCodeName = codeName,
                            causeSummary = cause::class.java.simpleName,
                            isTransient = false,
                        )
                    }
                }
                cause = cause.cause
                depth += 1
            }

            val (kind, message, transient) =
                when (code) {
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                        Triple(PlaybackErrorKind.HTTP_ERROR, "HTTP error while streaming audio.", false)
                    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
                        Triple(PlaybackErrorKind.INVALID_STREAM, "Cleartext HTTP playback is not permitted.", false)
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                        Triple(PlaybackErrorKind.NETWORK_TIMEOUT, "Connection timed out while streaming audio.", true)
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                        Triple(PlaybackErrorKind.NETWORK_ERROR, "Network error while streaming audio.", true)
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
                        Triple(PlaybackErrorKind.NETWORK_ERROR, "Network error while streaming audio.", true)
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                        Triple(
                            PlaybackErrorKind.NETWORK_ERROR,
                            "Network resource was not found while streaming audio.",
                            false,
                        )
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
                        Triple(PlaybackErrorKind.NETWORK_ERROR, "Seek position is outside the stream range.", false)
                    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                    ->
                        Triple(PlaybackErrorKind.UNSUPPORTED_FORMAT, "Unsupported or malformed audio stream.", false)
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                    ->
                        Triple(PlaybackErrorKind.DECODER_ERROR, "Audio decoder or output error during playback.", false)
                    else ->
                        Triple(PlaybackErrorKind.UNEXPECTED_ERROR, "Unexpected playback error.", false)
                }
            return PlaybackError(
                kind = kind,
                message = message,
                isTransient = transient,
                media3ErrorCode = code,
                media3ErrorCodeName = codeName,
                causeSummary = error.cause?.javaClass?.simpleName,
            )
        }

        internal fun validateStreamUrl(rawUrl: String): Uri {
            if (rawUrl.isBlank()) {
                throw StreamValidationException("Stream URL is blank.")
            }
            for (ch in rawUrl) {
                if (ch.code <= 0x20 || ch.code >= 0x7F) {
                    throw StreamValidationException("Stream URL contains invalid whitespace or control characters.")
                }
            }
            val parsedJavaUri =
                try {
                    URI(rawUrl)
                } catch (e: Exception) {
                    throw StreamValidationException("Stream URL is malformed.", e::class.java.simpleName)
                }
            if (!"https".equals(parsedJavaUri.scheme, ignoreCase = true)) {
                throw StreamValidationException("Stream URL must use HTTPS.")
            }
            if (parsedJavaUri.rawUserInfo != null) {
                throw StreamValidationException("Stream URL must not contain userinfo.")
            }
            if (parsedJavaUri.host.isNullOrBlank()) {
                throw StreamValidationException("Stream URL must specify a host.")
            }
            val androidUri = Uri.parse(rawUrl)
            if (!"https".equals(androidUri.scheme, ignoreCase = true)) {
                throw StreamValidationException("Stream URL must use HTTPS.")
            }
            if (androidUri.host.isNullOrBlank()) {
                throw StreamValidationException("Stream URL must specify a host.")
            }
            return androidUri
        }

        internal fun validateAndPartitionHeaders(headers: Map<String, String>): Pair<String?, Map<String, String>> {
            var userAgent: String? = null
            val seenNames = HashSet<String>()
            val otherHeaders = LinkedHashMap<String, String>()

            for ((name, value) in headers) {
                if (!isValidHeaderName(name)) {
                    throw StreamValidationException("Stream contains an invalid HTTP header name.")
                }
                if (!isValidHeaderValue(value)) {
                    throw StreamValidationException("Stream contains an invalid HTTP header value.")
                }
                val lower = name.lowercase(Locale.ROOT)
                if (!seenNames.add(lower)) {
                    throw StreamValidationException("Stream contains duplicate HTTP header names.")
                }
                if (lower == USER_AGENT_HEADER) {
                    userAgent = value
                } else {
                    otherHeaders[name] = value
                }
            }
            return userAgent to otherHeaders.toMap()
        }

        private fun validateStream(stream: ResolvedAudioStream): ValidatedStream {
            val uri = validateStreamUrl(stream.url)
            val (userAgent, otherHeaders) = validateAndPartitionHeaders(stream.headers)
            val headerCount = otherHeaders.size + if (userAgent != null) 1 else 0
            return ValidatedStream(
                uri = uri,
                userAgent = userAgent,
                otherHeaders = otherHeaders,
                headerCount = headerCount,
            )
        }

        private fun isValidHeaderName(name: String): Boolean {
            if (name.isEmpty()) return false
            for (ch in name) {
                if (ch.code >= 128 || !TOKEN_CHAR_TABLE[ch.code]) return false
            }
            return true
        }

        private fun isValidHeaderValue(value: String): Boolean {
            for (ch in value) {
                if (ch == '\r' || ch == '\n' || ch == '\u0000') return false
            }
            return true
        }

        internal fun inferMimeTypeHint(ext: String?): String? =
            when (ext?.lowercase(Locale.ROOT)) {
                "m4a", "mp4" -> MimeTypes.AUDIO_MP4
                "webm" -> MimeTypes.AUDIO_WEBM
                "mp3" -> MimeTypes.AUDIO_MPEG
                "ogg", "oga" -> MimeTypes.AUDIO_OGG
                "flac" -> MimeTypes.AUDIO_FLAC
                "wav" -> MimeTypes.AUDIO_WAV
                else -> null
            }
    }
}
