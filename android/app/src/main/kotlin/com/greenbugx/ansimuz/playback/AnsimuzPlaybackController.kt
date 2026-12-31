package com.greenbugx.ansimuz.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Application-facing client for [AnsimuzPlaybackService] backed by Media3
 * [MediaController].
 *
 * Lifecycle and security contract:
 * - Never constructs or owns an `ExoPlayer` instance and never exposes raw
 *   `ExoPlayer`, raw [MediaController], internal service objects, temporary
 *   signed stream URLs, or HTTP headers.
 * - Connects asynchronously via [SessionToken] + [MediaController.Builder.buildAsync];
 *   never blocks the Android main thread.
 * - All queue and stream commands sent while disconnected fail their returned
 *   [CompletableFuture] immediately with [IllegalStateException] rather than
 *   silently dropping operations.
 * - [disconnect] / [release] releases only this controller connection and never
 *   stops or releases the service-owned `ExoPlayer` or queue.
 */
@OptIn(UnstableApi::class)
class AnsimuzPlaybackController(
    context: Context,
) {
    private val appContext: Context = context.applicationContext
    private val mainLooper: Looper = Looper.getMainLooper()
    private val mainHandler: Handler = Handler(mainLooper)
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)

    private val playbackListeners = CopyOnWriteArrayList<PlaybackListener>()
    private val queueListeners = CopyOnWriteArrayList<QueueListener>()
    private val connectionListeners = CopyOnWriteArrayList<PlaybackConnectionListener>()
    private val connectingOrConnected = AtomicBoolean(false)

    @Volatile
    private var connectionState: PlaybackConnectionState = PlaybackConnectionState.DISCONNECTED

    @Volatile
    private var currentSnapshot: PlaybackSnapshot = PlaybackSnapshot()

    @Volatile
    private var currentQueueSnapshot: QueueSnapshot = QueueSnapshot()

    @Volatile
    var lastConnectDurationMs: Long = -1L
        private set

    // Accessed exclusively on mainLooper.
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var pendingConnectFuture: CompletableFuture<Unit>? = null
    private var detectedMimeType: String? = null
    private var detectedCodecs: String? = null
    private var detectedBitrate: Int? = null
    private var detectedSampleRateHz: Int? = null
    private var detectedChannelCount: Int? = null
    private var lastControllerExtras: Bundle = Bundle.EMPTY
    private var lastObservedStreamGeneration: Long = -1L
    private var pendingLocalSeekMs: Long? = null
    private var pendingLocalSeekSeq: Long = 0L
    private var inFlightLocalSeeks: Int = 0

    private val playerListener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_IDLE -> clearDetectedAudioFormat()
                    Player.STATE_READY -> mediaController?.currentTracks?.let(::updateDetectedAudioFormat)
                }
                publishPlaybackState()
            }

            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                if (mediaItem == null) {
                    clearDetectedAudioFormat()
                } else {
                    mediaController?.currentTracks?.let(::updateDetectedAudioFormat)
                }
                publishPlaybackState()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) = publishPlaybackState()

            override fun onPlayWhenReadyChanged(
                playWhenReady: Boolean,
                reason: Int,
            ) = publishPlaybackState()

            override fun onIsLoadingChanged(isLoading: Boolean) = publishPlaybackState()

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = publishAllState()

            override fun onRepeatModeChanged(repeatMode: Int) = publishAllState()

            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) = publishAllState()

            override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) =
                publishPlaybackState()

            override fun onTracksChanged(tracks: Tracks) {
                updateDetectedAudioFormat(tracks)
                publishPlaybackState()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) = publishPlaybackState()

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                publishPlaybackState(fallbackError = Media3PlaybackEngine.mapPlaybackError(error))
            }
        }

    private val sessionControllerListener =
        object : MediaController.Listener {
            override fun onExtrasChanged(
                controller: MediaController,
                extras: Bundle,
            ) {
                lastControllerExtras = extras
                val newGeneration = PlaybackSessionContract.decodeGeneration(extras)
                if (newGeneration != lastObservedStreamGeneration) {
                    lastObservedStreamGeneration = newGeneration
                    updateDetectedAudioFormat(controller.currentTracks)
                }
                if (inFlightLocalSeeks == 0) {
                    pendingLocalSeekMs = null
                }
                publishAllState()
            }

            override fun onDisconnected(controller: MediaController) {
                detachControllerLocked()
                setConnectionState(PlaybackConnectionState.DISCONNECTED, null)
                val snap = currentSnapshot.copy(isPlaying = false, isLoading = false)
                currentSnapshot = snap
                notifyPlaybackListeners(snap)
            }
        }

    fun connectionState(): PlaybackConnectionState = connectionState

    val audioHeadCacheVersion: StateFlow<Long>
        get() = StreamHeadCache.shared.version

    fun isAudioHeadCached(
        videoId: String?,
        urls: Collection<String> = emptyList(),
    ): Boolean = StreamHeadCache.shared.containsVideoOrUrls(videoId.orEmpty(), urls)

    fun evictAudioHeadCache(
        videoId: String?,
        urls: Collection<String> = emptyList(),
    ): Int = StreamHeadCache.shared.removeVideoAndUrls(videoId.orEmpty(), urls)

    fun addListener(listener: PlaybackListener) {
        playbackListeners.addIfAbsent(listener)
    }

    fun removeListener(listener: PlaybackListener) {
        playbackListeners.remove(listener)
    }

    fun addQueueListener(listener: QueueListener) {
        queueListeners.addIfAbsent(listener)
    }

    fun removeQueueListener(listener: QueueListener) {
        queueListeners.remove(listener)
    }

    fun addConnectionListener(listener: PlaybackConnectionListener) {
        connectionListeners.addIfAbsent(listener)
    }

    fun removeConnectionListener(listener: PlaybackConnectionListener) {
        connectionListeners.remove(listener)
    }

    fun snapshot(): PlaybackSnapshot {
        if (Looper.myLooper() == mainLooper) {
            val controller = mediaController ?: return currentSnapshot
            return buildPlaybackSnapshot(controller).also { currentSnapshot = it }
        }
        return currentSnapshot
    }

    fun queueSnapshot(): QueueSnapshot = currentQueueSnapshot

    /**
     * Asynchronously connects to [AnsimuzPlaybackService] without blocking the
     * calling thread or the Android main thread.
     */
    fun connect(): CompletableFuture<Unit> {
        val result = CompletableFuture<Unit>()
        runOnMain {
            if (mediaController != null && connectionState == PlaybackConnectionState.CONNECTED) {
                result.complete(Unit)
                return@runOnMain
            }
            pendingConnectFuture?.let { existing ->
                if (!existing.isDone) {
                    existing.whenComplete { _, err ->
                        if (err != null) result.completeExceptionally(err) else result.complete(Unit)
                    }
                    return@runOnMain
                }
            }
            if (!connectingOrConnected.compareAndSet(false, true)) {
                result.complete(Unit)
                return@runOnMain
            }

            pendingConnectFuture = result
            setConnectionState(PlaybackConnectionState.CONNECTING, null)
            val startMs = SystemClock.elapsedRealtime()
            val token = SessionToken(appContext, ComponentName(appContext, AnsimuzPlaybackService::class.java))
            val future =
                MediaController
                    .Builder(appContext, token)
                    .setListener(sessionControllerListener)
                    .buildAsync()
            controllerFuture = future

            future.addListener(
                {
                    if (controllerFuture !== future) {
                        MediaController.releaseFuture(future)
                        if (!result.isDone) {
                            result.completeExceptionally(
                                IllegalStateException("Controller disconnected before connection completed."),
                            )
                        }
                        return@addListener
                    }
                    try {
                        val controller = future.get()
                        lastConnectDurationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                        mediaController = controller
                        lastControllerExtras = controller.sessionExtras
                        lastObservedStreamGeneration = PlaybackSessionContract.decodeGeneration(lastControllerExtras)
                        updateDetectedAudioFormat(controller.currentTracks)
                        controller.addListener(playerListener)
                        setConnectionState(PlaybackConnectionState.CONNECTED, null)
                        publishAllState()
                        pendingConnectFuture = null
                        if (!result.isDone) result.complete(Unit)
                    } catch (error: Exception) {
                        controllerFuture = null
                        mediaController = null
                        connectingOrConnected.set(false)
                        pendingConnectFuture = null
                        val playbackError =
                            PlaybackError(
                                kind = PlaybackErrorKind.LIFECYCLE_ERROR,
                                message = "Failed to connect to playback service.",
                                causeSummary = error::class.java.simpleName,
                            )
                        setConnectionState(PlaybackConnectionState.FAILED, playbackError)
                        if (!result.isDone) result.completeExceptionally(error)
                    }
                },
                mainExecutor,
            )
        }
        return result
    }

    /**
     * Submits an already-resolved [ResolvedAudioStream] directly to the service.
     */
    fun play(stream: ResolvedAudioStream): CompletableFuture<Unit> =
        sendInternalCommand(
            PlaybackSessionContract.COMMAND_PLAY_RESOLVED_STREAM,
            PlaybackSessionContract.encodeStreamArgs(stream),
        )

    fun pause() {
        runOnMain { mediaController?.pause() }
    }

    fun resume() {
        runOnMain { mediaController?.play() }
    }

    fun seekTo(positionMs: Long) {
        runOnMain {
            val controller = mediaController ?: return@runOnMain
            val duration =
                controller.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                    ?: currentQueueSnapshot.currentEntry?.durationMs?.takeIf { it > 0L }
            val clamped =
                if (duration != null) {
                    positionMs.coerceIn(0L, duration)
                } else {
                    positionMs.coerceAtLeast(0L)
                }
            if (currentSnapshot.activeStream != null && currentSnapshot.lastError == null) {
                controller.seekTo(clamped)
                return@runOnMain
            }
            if (currentQueueSnapshot.currentEntry == null) return@runOnMain
            val seq = ++pendingLocalSeekSeq
            inFlightLocalSeeks += 1
            pendingLocalSeekMs = clamped
            publishPlaybackState()
            val args =
                Bundle().apply {
                    putLong(PlaybackSessionContract.ARG_POSITION_MS, clamped)
                }
            sendInternalCommand(PlaybackSessionContract.COMMAND_SEEK_POSITION, args)
                .whenComplete { _, err ->
                    runOnMain {
                        inFlightLocalSeeks = (inFlightLocalSeeks - 1).coerceAtLeast(0)
                        if (pendingLocalSeekSeq == seq || inFlightLocalSeeks == 0) {
                            pendingLocalSeekMs = null
                            if (err != null || inFlightLocalSeeks == 0) {
                                publishPlaybackState()
                            }
                        }
                    }
                }
        }
    }

    fun stop() {
        sendInternalCommand(PlaybackSessionContract.COMMAND_STOP_AND_CLEAR, Bundle.EMPTY)
    }

    // Queue operations (async, fail explicitly when disconnected)

    fun replaceQueue(
        entries: List<QueueEntry>,
        startIndex: Int = 0,
        autoPlay: Boolean = false,
        shuffleEnabled: Boolean? = null,
        playbackContext: QueuePlaybackContext? = null,
    ): CompletableFuture<Unit> =
        sendInternalCommand(
            PlaybackSessionContract.COMMAND_REPLACE_QUEUE,
            Bundle().apply {
                putParcelableArrayList(
                    PlaybackSessionContract.ARG_QUEUE_ENTRIES,
                    PlaybackSessionContract.encodeQueueEntries(entries),
                )
                putInt(PlaybackSessionContract.ARG_START_INDEX, startIndex)
                putBoolean(PlaybackSessionContract.ARG_AUTO_PLAY, autoPlay)
                if (shuffleEnabled != null) {
                    putBoolean(PlaybackSessionContract.ARG_HAS_SHUFFLE, true)
                    putBoolean(PlaybackSessionContract.ARG_SHUFFLE_ENABLED, shuffleEnabled)
                }
                PlaybackSessionContract.encodePlaybackContextArgs(this, playbackContext)
            },
        )

    fun addQueueEntry(
        entry: QueueEntry,
        contextHint: QueuePlaybackContext? = null,
    ): CompletableFuture<Unit> =
        sendInternalCommand(
            PlaybackSessionContract.COMMAND_ADD_QUEUE_ENTRY,
            Bundle().apply {
                putBundle(PlaybackSessionContract.ARG_QUEUE_ENTRY, PlaybackSessionContract.encodeQueueEntry(entry))
                PlaybackSessionContract.encodePlaybackContextArgs(this, contextHint)
            },
        )

    fun addQueueEntries(
        entries: List<QueueEntry>,
        contextHint: QueuePlaybackContext? = null,
    ): CompletableFuture<Unit> =
        sendInternalCommand(
            PlaybackSessionContract.COMMAND_ADD_QUEUE_ENTRIES,
            Bundle().apply {
                putParcelableArrayList(
                    PlaybackSessionContract.ARG_QUEUE_ENTRIES,
                    PlaybackSessionContract.encodeQueueEntries(entries),
                )
                PlaybackSessionContract.encodePlaybackContextArgs(this, contextHint)
            },
        )

    fun insertQueueEntry(
        index: Int,
        entry: QueueEntry,
        contextHint: QueuePlaybackContext? = null,
    ): CompletableFuture<Unit> =
        sendInternalCommand(
            PlaybackSessionContract.COMMAND_INSERT_QUEUE_ENTRY,
            Bundle().apply {
                putInt(PlaybackSessionContract.ARG_INDEX, index)
                putBundle(PlaybackSessionContract.ARG_QUEUE_ENTRY, PlaybackSessionContract.encodeQueueEntry(entry))
                PlaybackSessionContract.encodePlaybackContextArgs(this, contextHint)
            },
        )

    fun removeQueueEntry(queueId: String): CompletableFuture<Unit> =
        sendInternalCommand(
            PlaybackSessionContract.COMMAND_REMOVE_QUEUE_ENTRY,
            Bundle().apply { putString(PlaybackSessionContract.ARG_QUEUE_ID, queueId) },
        )

    fun moveQueueEntry(
        fromIndex: Int,
        toIndex: Int,
    ): CompletableFuture<Unit> =
        sendInternalCommand(
            PlaybackSessionContract.COMMAND_MOVE_QUEUE_ENTRY,
            Bundle().apply {
                putInt(PlaybackSessionContract.ARG_FROM_INDEX, fromIndex)
                putInt(PlaybackSessionContract.ARG_TO_INDEX, toIndex)
            },
        )

    fun clearQueue(): CompletableFuture<Unit> =
        sendInternalCommand(PlaybackSessionContract.COMMAND_CLEAR_QUEUE, Bundle.EMPTY)

    fun skipToQueueEntry(
        queueId: String,
        autoPlay: Boolean = true,
    ): CompletableFuture<Unit> =
        sendInternalCommand(
            PlaybackSessionContract.COMMAND_SKIP_TO_QUEUE_ENTRY,
            Bundle().apply {
                putString(PlaybackSessionContract.ARG_QUEUE_ID, queueId)
                putBoolean(PlaybackSessionContract.ARG_AUTO_PLAY, autoPlay)
            },
        )

    fun skipToQueueIndex(
        index: Int,
        autoPlay: Boolean = true,
    ): CompletableFuture<Unit> =
        sendInternalCommand(
            PlaybackSessionContract.COMMAND_SKIP_TO_QUEUE_INDEX,
            Bundle().apply {
                putInt(PlaybackSessionContract.ARG_INDEX, index)
                putBoolean(PlaybackSessionContract.ARG_AUTO_PLAY, autoPlay)
            },
        )

    fun playCurrentQueueEntry(): CompletableFuture<Unit> =
        sendInternalCommand(PlaybackSessionContract.COMMAND_PLAY_CURRENT_QUEUE_ENTRY, Bundle.EMPTY)

    /**
     * Advances to the next queue entry via the standard Media3 `seekToNext()` command.
     */
    fun next(): CompletableFuture<Unit> {
        val result = CompletableFuture<Unit>()
        runOnMain {
            val controller = mediaController
            if (controller == null || connectionState != PlaybackConnectionState.CONNECTED) {
                result.completeExceptionally(IllegalStateException("Playback controller is not connected."))
                return@runOnMain
            }
            controller.seekToNext()
            result.complete(Unit)
        }
        return result
    }

    /**
     * Navigates to the previous queue entry (or restarts current beyond the
     * service threshold) via the standard Media3 `seekToPrevious()` command.
     */
    fun previous(): CompletableFuture<Unit> {
        val result = CompletableFuture<Unit>()
        runOnMain {
            val controller = mediaController
            if (controller == null || connectionState != PlaybackConnectionState.CONNECTED) {
                result.completeExceptionally(IllegalStateException("Playback controller is not connected."))
                return@runOnMain
            }
            controller.seekToPrevious()
            result.complete(Unit)
        }
        return result
    }

    fun setShuffleEnabled(enabled: Boolean): CompletableFuture<Unit> {
        val result = CompletableFuture<Unit>()
        runOnMain {
            val controller = mediaController
            if (controller == null || connectionState != PlaybackConnectionState.CONNECTED) {
                result.completeExceptionally(IllegalStateException("Playback controller is not connected."))
                return@runOnMain
            }
            controller.shuffleModeEnabled = enabled
            result.complete(Unit)
        }
        return result
    }

    fun setRepeatMode(mode: RepeatMode): CompletableFuture<Unit> {
        val result = CompletableFuture<Unit>()
        runOnMain {
            val controller = mediaController
            if (controller == null || connectionState != PlaybackConnectionState.CONNECTED) {
                result.completeExceptionally(IllegalStateException("Playback controller is not connected."))
                return@runOnMain
            }
            controller.repeatMode = PlaybackSessionContract.repeatModeToMedia3(mode)
            result.complete(Unit)
        }
        return result
    }

    /**
     * Disconnects and releases only this controller connection.
     *
     * Idempotent. Does **not** stop or release [AnsimuzPlaybackService], its
     * queue, or its owned `ExoPlayer`.
     */
    fun disconnect() {
        runOnMain {
            detachControllerLocked()
            setConnectionState(PlaybackConnectionState.DISCONNECTED, null)
        }
    }

    fun release() {
        disconnect()
        playbackListeners.clear()
        queueListeners.clear()
        connectionListeners.clear()
    }

    private fun sendInternalCommand(
        command: SessionCommand,
        args: Bundle,
    ): CompletableFuture<Unit> {
        val result = CompletableFuture<Unit>()
        runOnMain {
            val controller = mediaController
            if (controller == null || connectionState != PlaybackConnectionState.CONNECTED) {
                result.completeExceptionally(
                    IllegalStateException("Playback controller is not connected."),
                )
                return@runOnMain
            }
            val future = controller.sendCustomCommand(command, args)
            future.addListener(
                {
                    try {
                        val sessionResult = future.get()
                        if (sessionResult.resultCode == SessionResult.RESULT_SUCCESS) {
                            result.complete(Unit)
                        } else {
                            val message =
                                sessionResult.extras
                                    .getString(PlaybackSessionContract.RESULT_ERROR_MESSAGE)
                                    ?: "Playback service rejected command (code=${sessionResult.resultCode})."
                            publishAllState()
                            result.completeExceptionally(IllegalArgumentException(message))
                        }
                    } catch (error: Exception) {
                        result.completeExceptionally(error)
                    }
                },
                mainExecutor,
            )
        }
        return result
    }

    private fun detachControllerLocked() {
        val pending = pendingConnectFuture
        pendingConnectFuture = null
        if (pending != null && !pending.isDone) {
            pending.cancel(false)
        }
        mediaController?.removeListener(playerListener)
        mediaController = null
        pendingLocalSeekMs = null
        inFlightLocalSeeks = 0
        controllerFuture?.let { future ->
            controllerFuture = null
            MediaController.releaseFuture(future)
        }
        connectingOrConnected.set(false)
        clearDetectedAudioFormat()
        lastObservedStreamGeneration = -1L
    }

    private fun clearDetectedAudioFormat() {
        detectedMimeType = null
        detectedCodecs = null
        detectedBitrate = null
        detectedSampleRateHz = null
        detectedChannelCount = null
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == mainLooper) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    private fun setConnectionState(
        state: PlaybackConnectionState,
        error: PlaybackError?,
    ) {
        connectionState = state
        for (listener in connectionListeners) {
            listener.onConnectionStateChanged(state, error)
        }
    }

    private fun updateDetectedAudioFormat(tracks: Tracks) {
        val selected = AudioFormatMetadata.extractSelectedAudioTrackFormat(tracks)
        detectedMimeType = selected?.sampleMimeType
        detectedCodecs = selected?.codecs
        detectedBitrate = selected?.bitrate?.takeIf { it > 0 }
        detectedSampleRateHz = selected?.sampleRate?.takeIf { it > 0 }
        detectedChannelCount = selected?.channelCount?.takeIf { it > 0 }
    }

    private fun buildPlaybackSnapshot(
        controller: MediaController,
        fallbackError: PlaybackError? = null,
    ): PlaybackSnapshot {
        val extras = lastControllerExtras
        val generation = PlaybackSessionContract.decodeGeneration(extras)
        val activeStream = PlaybackSessionContract.decodeActiveStream(extras)
        val resolvedError = PlaybackSessionContract.decodeError(extras) ?: fallbackError

        val state =
            when {
                resolvedError != null -> PlaybackState.ERROR
                controller.playbackState == Player.STATE_IDLE -> PlaybackState.IDLE
                controller.playbackState == Player.STATE_BUFFERING -> PlaybackState.BUFFERING
                controller.playbackState == Player.STATE_ENDED -> PlaybackState.ENDED
                controller.playbackState == Player.STATE_READY ->
                    when {
                        controller.isPlaying -> PlaybackState.PLAYING
                        !controller.playWhenReady -> PlaybackState.PAUSED
                        else -> PlaybackState.READY
                    }
                else -> PlaybackState.IDLE
            }

        val durationMs =
            controller.duration.takeIf { it != C.TIME_UNSET && it >= 0L }
                ?: controller.mediaMetadata.durationMs?.takeIf { it >= 0L }

        val restoredPosMs =
            if (activeStream == null && controller.playbackState == Player.STATE_IDLE) {
                pendingLocalSeekMs ?: PlaybackSessionContract.decodeRestoredPositionMs(extras)
            } else {
                pendingLocalSeekMs = null
                null
            }

        return PlaybackSnapshot(
            state = state,
            streamGeneration = generation,
            activeStream = activeStream,
            positionMs = restoredPosMs ?: controller.currentPosition.coerceAtLeast(0L),
            durationMs = durationMs,
            bufferedPositionMs = controller.bufferedPosition.coerceAtLeast(0L),
            playWhenReady = controller.playWhenReady,
            isPlaying = controller.isPlaying,
            isLoading = controller.isLoading,
            detectedMimeType = detectedMimeType,
            detectedCodecs = detectedCodecs,
            detectedBitrate = detectedBitrate,
            detectedSampleRateHz = detectedSampleRateHz,
            detectedChannelCount = detectedChannelCount,
            lastError = resolvedError,
        )
    }

    private fun publishPlaybackState(fallbackError: PlaybackError? = null) {
        val controller = mediaController ?: return
        val snapshot = buildPlaybackSnapshot(controller, fallbackError)
        currentSnapshot = snapshot
        notifyPlaybackListeners(snapshot)
    }

    private fun publishAllState() {
        val controller = mediaController ?: return
        val playbackSnap = buildPlaybackSnapshot(controller)
        currentSnapshot = playbackSnap
        val queueSnap =
            PlaybackSessionContract.decodeQueueSnapshot(
                lastControllerExtras,
                fallbackEntries = currentQueueSnapshot.entries,
            )
        currentQueueSnapshot = queueSnap
        notifyPlaybackListeners(playbackSnap)
        for (listener in queueListeners) {
            listener.onQueueChanged(queueSnap)
        }
    }

    private fun notifyPlaybackListeners(snapshot: PlaybackSnapshot) {
        for (listener in playbackListeners) {
            listener.onPlaybackStateChanged(snapshot)
        }
    }
}
