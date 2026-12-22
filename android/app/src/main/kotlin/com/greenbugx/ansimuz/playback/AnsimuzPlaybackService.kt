package com.greenbugx.ansimuz.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.app.MainActivity
import com.greenbugx.ansimuz.music.MusicBackendClient
import com.greenbugx.ansimuz.music.MusicBackendErrorType
import com.greenbugx.ansimuz.music.MusicBackendException
import com.greenbugx.ansimuz.music.ResolvedAudioStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Asynchronous stream-resolution seam used by [AnsimuzPlaybackService] so
 * offline instrumentation tests can supply deterministic fake resolvers without
 * mocking frameworks or network access.
 */
internal interface StreamResolver {
    fun resolve(sourceUrl: String): CompletableFuture<ResolvedAudioStream>

    fun refresh(sourceUrl: String): CompletableFuture<ResolvedAudioStream> = resolve(sourceUrl)

    fun prefetch(sourceUrl: String): CompletableFuture<ResolvedAudioStream> = resolve(sourceUrl)
}

internal class BackendStreamResolver(
    private val backend: MusicBackendClient,
) : StreamResolver {
    private val initialized = AtomicBoolean(false)

    override fun resolve(sourceUrl: String): CompletableFuture<ResolvedAudioStream> =
        dispatch(sourceUrl, background = false, forceRefresh = false)

    override fun refresh(sourceUrl: String): CompletableFuture<ResolvedAudioStream> =
        dispatch(sourceUrl, background = false, forceRefresh = true)

    override fun prefetch(sourceUrl: String): CompletableFuture<ResolvedAudioStream> =
        dispatch(sourceUrl, background = true, forceRefresh = false)

    private fun dispatch(
        sourceUrl: String,
        background: Boolean,
        forceRefresh: Boolean,
    ): CompletableFuture<ResolvedAudioStream> {
        if (initialized.get()) {
            return backend.resolveYouTubeStream(
                url = sourceUrl,
                background = background,
                forceRefresh = forceRefresh,
            )
        }
        val result = CompletableFuture<ResolvedAudioStream>()
        val initFuture = backend.initialize()
        initFuture.whenComplete { _, initErr ->
            if (result.isCancelled) return@whenComplete
            if (initErr != null) {
                result.completeExceptionally(initErr)
                return@whenComplete
            }
            initialized.set(true)
            val resolveFuture = backend.resolveYouTubeStream(
                url = sourceUrl,
                background = background,
                forceRefresh = forceRefresh,
            )
            result.whenComplete { _, _ ->
                if (result.isCancelled) {
                    resolveFuture.cancel(true)
                }
            }
            resolveFuture.whenComplete { stream, err ->
                if (result.isCancelled) return@whenComplete
                if (err != null) result.completeExceptionally(err) else result.complete(stream)
            }
        }
        result.whenComplete { _, _ ->
            if (result.isCancelled) {
                initFuture.cancel(true)
            }
        }
        return result
    }
}

/**
 * Primitive-only lifecycle counters for instrumentation testing without
 * retaining static references to the service, session, or [ExoPlayer].
 */
internal object PlaybackServiceDiagnostics {
    val activeServiceCount = AtomicInteger(0)
    val activePlayerCount = AtomicInteger(0)
    val activeSessionCount = AtomicInteger(0)
    val totalPlayersCreated = AtomicInteger(0)
    val onDestroyCount = AtomicInteger(0)
    val expiredRetryCount = AtomicInteger(0)
    val transientRetryCount = AtomicInteger(0)

    @Volatile
    var lastPlayerIdentityHash: Int = 0

    @Volatile
    var lastServiceCreateMs: Long = -1L

    @Volatile
    var lastPlayerInitMs: Long = -1L

    @Volatile
    var lastResolveDurationMs: Long = -1L

    @Volatile
    var lastQueueDispatchMs: Long = -1L

    fun resetForTest() {
        totalPlayersCreated.set(0)
        onDestroyCount.set(0)
        expiredRetryCount.set(0)
        transientRetryCount.set(0)
        lastPlayerIdentityHash = 0
        lastServiceCreateMs = -1L
        lastPlayerInitMs = -1L
        lastResolveDurationMs = -1L
        lastQueueDispatchMs = -1L
    }
}

/**
 * Foreground AndroidX Media3 [MediaSessionService] owning the single
 * production [ExoPlayer], [MediaSession], [Media3PlaybackEngine],
 * [PlaybackQueueManager], and on-demand stream resolution lifecycle.
 *
 * Ownership and security rules:
 * - Sole authoritative owner of the production [ExoPlayer] and queue state.
 * - Exposes queue-backed Next, Previous, Shuffle, and Repeat commands through
 *   a lightweight [ForwardingPlayer] wrapping the single [ExoPlayer] so system
 *   notifications, lock-screen controls, and Bluetooth media buttons work via
 *   standard Media3 commands without pre-resolving the whole queue.
 * - Restricts custom queue-mutation and stream-submission commands strictly
 *   to same-UID controllers (`controller.uid == Process.myUid()`).
 * - Uses monotonic `resolveGeneration` + cooperative cancellation so late
 *   asynchronous resolution results never overwrite a newer selection.
 * - Never stores signed stream URLs, cookies, or HTTP headers in queue entries
 *   or `sessionExtras`.
 * - Bounded expired-stream recovery: retries at most once per queue-entry
 *   selection when ExoPlayer reports HTTP 403/410 and the resolved stream's
 *   `expiresAtEpochSeconds` indicates expiration (within 30s or past).
 */
@OptIn(UnstableApi::class)
class AnsimuzPlaybackService : MediaSessionService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val queueManager = PlaybackQueueManager()
    private val persistenceExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, PERSISTENCE_THREAD_NAME).apply { isDaemon = true }
        }
    private lateinit var queueStore: QueuePersistenceStore

    private var exoPlayer: ExoPlayer? = null
    private var sessionPlayer: QueueForwardingPlayer? = null
    private var playbackEngine: Media3PlaybackEngine? = null
    private var mediaSession: MediaSession? = null
    private var streamResolver: StreamResolver? = null

    private var isDestroyed = false
    private var resolveGeneration: Long = 0L
    private var inFlightResolveFuture: CompletableFuture<ResolvedAudioStream>? = null
    private var prefetchedQueueId: String? = null
    private var inFlightPrefetchFuture: CompletableFuture<ResolvedAudioStream>? = null
    private var resolutionError: PlaybackError? = null
    private var lastHandledEndedGeneration: Long = -1L
    private var lastHandledErrorGeneration: Long = -1L
    private var activeExpiredRetryQueueId: String? = null
    private var activeExpiredRetryAttempts: Int = 0
    private var activeTransientRetryQueueId: String? = null
    private var activeTransientRetryAttempts: Int = 0
    private var pendingRetryRunnable: Runnable? = null
    private var lastKnownExpiresAtEpochSeconds: Long? = null

    // Persistence & restoration state (accessed strictly on mainHandler).
    private val restoreInFlight = AtomicBoolean(false)
    private var restoreCompleted = false
    private var pendingResumeQueueId: String? = null
    private var pendingResumePositionMs: Long = 0L
    private var nextSnapshotSeq: Long = 0L
    private var pendingPersistFuture: ScheduledFuture<*>? = null
    private var lastSavedPositionQueueId: String? = null
    private var lastSavedPositionMs: Long = -1L
    private var lastObservedPlaybackState: PlaybackState = PlaybackState.IDLE
    private var positionCheckpointScheduled = false

    private val positionCheckpointRunnable = object : Runnable {
        override fun run() {
            positionCheckpointScheduled = false
            if (isDestroyed) return
            val snap = playbackEngine?.snapshot() ?: return
            val current = queueManager.currentEntry()
            if (snap.isPlaying && current != null && snap.activeStream != null) {
                val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: snap.positionMs
                val movedEnough = current.queueId != lastSavedPositionQueueId ||
                    abs(pos - lastSavedPositionMs) >= POSITION_SAVE_MIN_DELTA_MS
                if (movedEnough) {
                    schedulePersist(immediate = false)
                }
                maybeScheduleNextTrackPrefetch(current, snap, pos)
                scheduleNextPositionCheckpoint()
            }
        }
    }

    private val snapshotListener = PlaybackListener { snapshot ->
        if (isDestroyed) return@PlaybackListener
        handlePlaybackSnapshot(snapshot)
    }

    override fun onCreate() {
        val serviceStartMs = SystemClock.elapsedRealtime()
        super.onCreate()
        isDestroyed = false
        PlaybackServiceDiagnostics.activeServiceCount.incrementAndGet()

        val playerStartMs = SystemClock.elapsedRealtime()
        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()
        val player = ExoPlayer.Builder(applicationContext)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        val playerInitMs = (SystemClock.elapsedRealtime() - playerStartMs).coerceAtLeast(0L)

        exoPlayer = player
        PlaybackServiceDiagnostics.activePlayerCount.incrementAndGet()
        PlaybackServiceDiagnostics.totalPlayersCreated.incrementAndGet()
        PlaybackServiceDiagnostics.lastPlayerIdentityHash = System.identityHashCode(player)
        PlaybackServiceDiagnostics.lastPlayerInitMs = playerInitMs

        val factoryProvider = testDataSourceFactoryProvider ?: DefaultHttpDataSourceFactoryProvider
        val engine = Media3PlaybackEngine(
            player = player,
            dataSourceFactoryProvider = factoryProvider,
        )
        engine.addListener(snapshotListener)
        playbackEngine = engine

        val app = applicationContext as? AnsimuzApplication
        streamResolver = testStreamResolver ?: app?.let { BackendStreamResolver(it.musicBackend) }
        queueStore = testQueueStore ?: AtomicJsonQueueStore(
            File(applicationContext.filesDir, AtomicJsonQueueStore.STORAGE_DIR_NAME),
        )

        val forwarding = QueueForwardingPlayer(player)
        sessionPlayer = forwarding

        val sessionActivityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            sessionActivityIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val session = MediaSession.Builder(this, forwarding)
            .setId(PlaybackSessionContract.SESSION_ID)
            .setSessionActivity(sessionActivityPendingIntent)
            .setCallback(AnsimuzSessionCallback())
            .setSessionExtras(
                PlaybackSessionContract.encodeSnapshotExtras(engine.snapshot(), queueManager.snapshot()),
            )
            .build()
        mediaSession = session
        PlaybackServiceDiagnostics.activeSessionCount.incrementAndGet()
        PlaybackServiceDiagnostics.lastServiceCreateMs =
            (SystemClock.elapsedRealtime() - serviceStartMs).coerceAtLeast(0L)

        // Asynchronously restore persisted queue without blocking cold start or auto-playing.
        restorePersistedQueueAsync()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistNowIfAllowed()
        val session = mediaSession
        if (session == null ||
            (!session.player.playWhenReady && !queueManager.snapshot().isResolving) ||
            session.player.mediaItemCount == 0 ||
            session.player.playbackState == Player.STATE_ENDED
        ) {
            pauseAllPlayersAndStopSelf()
        }
    }

    override fun onDestroy() {
        // Capture final queue/position snapshot before releasing ExoPlayer.
        val finalSnapshot = if (restoreCompleted || queueManager.snapshot().queueVersion > 0L) {
            buildPersistedSnapshot()
        } else {
            null
        }
        isDestroyed = true
        mainHandler.removeCallbacks(positionCheckpointRunnable)
        positionCheckpointScheduled = false
        pendingPersistFuture?.cancel(false)
        pendingPersistFuture = null
        cancelInFlightResolution()

        if (finalSnapshot != null) {
            val store = queueStore
            lastPersistenceExecutorRef = persistenceExecutor
            runCatching { persistenceExecutor.execute { store.saveSync(finalSnapshot) } }
        }
        persistenceExecutor.shutdown()

        playbackEngine?.let { engine ->
            engine.removeListener(snapshotListener)
            engine.release()
        }
        playbackEngine = null

        mediaSession?.let { session ->
            session.release()
            PlaybackServiceDiagnostics.activeSessionCount.decrementAndGet()
        }
        mediaSession = null
        sessionPlayer = null

        exoPlayer?.let { player ->
            player.release()
            PlaybackServiceDiagnostics.activePlayerCount.decrementAndGet()
        }
        exoPlayer = null

        streamResolver = null
        PlaybackServiceDiagnostics.activeServiceCount.decrementAndGet()
        PlaybackServiceDiagnostics.onDestroyCount.incrementAndGet()
        super.onDestroy()
    }

    private fun handlePlaybackSnapshot(snapshot: PlaybackSnapshot) {
        if (snapshot.activeStream != null) {
            lastKnownExpiresAtEpochSeconds = snapshot.activeStream.expiresAtEpochSeconds
            // Clear pending restore cursor once a live stream is active for the track.
            if (pendingResumeQueueId == queueManager.currentEntry()?.queueId && snapshot.isPlaying) {
                pendingResumeQueueId = null
                pendingResumePositionMs = 0L
            }
        }

        val prevState = lastObservedPlaybackState
        lastObservedPlaybackState = snapshot.state
        if (snapshot.isPlaying) {
            scheduleNextPositionCheckpoint()
        } else {
            mainHandler.removeCallbacks(positionCheckpointRunnable)
            positionCheckpointScheduled = false
        }

        // Bounded automatic stream recovery:
        // 1) HTTP 403/410 refreshes the stream URL once per selection even if
        //    declared expiration is missing or in the future.
        // 2) Transient 5xx / timeout / connection reset / bounded 429 (with
        //    Retry-After <= 15s) retries once with a non-blocking delay.
        // 3) 404 / 401 / decoder / format / invalid URL never auto-retry.
        if (snapshot.state == PlaybackState.ERROR &&
            snapshot.streamGeneration != lastHandledErrorGeneration
        ) {
            val err = snapshot.lastError
            val current = queueManager.currentEntry()
            if (current != null && shouldRefreshOnAuthRejection(current.queueId, err)) {
                lastHandledErrorGeneration = snapshot.streamGeneration
                activeExpiredRetryQueueId = current.queueId
                activeExpiredRetryAttempts += 1
                PlaybackServiceDiagnostics.expiredRetryCount.incrementAndGet()
                selectAndResolveEntry(current, resetRetry = false, forceRefresh = true)
                return
            }
            if (current != null && shouldRetryTransientError(current.queueId, err)) {
                lastHandledErrorGeneration = snapshot.streamGeneration
                activeTransientRetryQueueId = current.queueId
                activeTransientRetryAttempts += 1
                PlaybackServiceDiagnostics.transientRetryCount.incrementAndGet()
                val delayMs = when {
                    err?.kind == PlaybackErrorKind.RATE_LIMITED && err.retryAfterSeconds != null ->
                        (err.retryAfterSeconds * 1000L).coerceIn(500L, MAX_AUTO_RETRY_DELAY_MS)
                    else -> TRANSIENT_RETRY_DELAY_MS
                }
                scheduleDelayedRetry(current, delayMs)
                return
            }
        }

        // Automatic end-of-track advancement (guarded against duplicate callbacks).
        if (snapshot.state == PlaybackState.ENDED &&
            snapshot.streamGeneration != lastHandledEndedGeneration &&
            !queueManager.snapshot().isResolving &&
            queueManager.currentEntry() != null
        ) {
            lastHandledEndedGeneration = snapshot.streamGeneration
            if (queueManager.repeatMode() == RepeatMode.ONE) {
                playbackEngine?.seekTo(0L)
                playbackEngine?.resume()
            } else {
                val nextEntry = queueManager.next(forAutoAdvance = true)
                if (nextEntry != null) {
                    selectAndResolveEntry(nextEntry, resetRetry = true)
                    return
                }
            }
        }

        // Persist on meaningful state transitions (pause, stop, error, ended).
        if (prevState != snapshot.state &&
            snapshot.state in setOf(PlaybackState.PAUSED, PlaybackState.IDLE, PlaybackState.ERROR, PlaybackState.ENDED) &&
            restoreCompleted &&
            queueManager.currentEntry() != null
        ) {
            schedulePersist(immediate = false)
        }

        publishSessionState()
    }

    private fun shouldRefreshOnAuthRejection(queueId: String, error: PlaybackError?): Boolean {
        if (error == null) return false
        val isRefreshableStatus = error.httpStatusCode == 403 || error.httpStatusCode == 410
        if (!isRefreshableStatus) return false
        val attempts = if (activeExpiredRetryQueueId == queueId) activeExpiredRetryAttempts else 0
        return attempts < MAX_EXPIRED_STREAM_RETRIES
    }

    private fun shouldRetryTransientError(queueId: String, error: PlaybackError?): Boolean {
        if (error == null || !error.isTransient) return false
        val retryable = when (error.kind) {
            PlaybackErrorKind.SERVER_ERROR,
            PlaybackErrorKind.NETWORK_TIMEOUT,
            PlaybackErrorKind.CONNECTION_RESET,
            PlaybackErrorKind.NETWORK_ERROR -> true
            PlaybackErrorKind.RATE_LIMITED ->
                error.retryAfterSeconds != null && error.retryAfterSeconds in 1L..MAX_AUTO_RETRY_AFTER_SECONDS
            else -> false
        }
        if (!retryable) return false
        val attempts = if (activeTransientRetryQueueId == queueId) activeTransientRetryAttempts else 0
        return attempts < MAX_TRANSIENT_RETRIES
    }

    private fun scheduleDelayedRetry(entry: QueueEntry, delayMs: Long) {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        val expectedGen = resolveGeneration
        val runnable = Runnable {
            pendingRetryRunnable = null
            if (isDestroyed || resolveGeneration != expectedGen) return@Runnable
            if (queueManager.currentEntry()?.queueId != entry.queueId) return@Runnable
            selectAndResolveEntry(entry, resetRetry = false)
        }
        pendingRetryRunnable = runnable
        queueManager.setResolving(entry.queueId)
        publishSessionState()
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun selectAndResolveEntry(
        entry: QueueEntry,
        resetRetry: Boolean,
        resumePositionMs: Long = 0L,
        forceRefresh: Boolean = false,
    ) {
        val dispatchStartMs = SystemClock.elapsedRealtime()
        val resolver = streamResolver
        if (resolver == null) {
            resolutionError = PlaybackError(
                kind = PlaybackErrorKind.LIFECYCLE_ERROR,
                message = "Music stream resolver is unavailable.",
            )
            queueManager.setResolving(null)
            publishSessionState()
            return
        }

        cancelInFlightResolution()
        val generation = ++resolveGeneration
        resolutionError = null
        lastKnownExpiresAtEpochSeconds = null
        if (resumePositionMs > 0L) {
            pendingResumeQueueId = entry.queueId
            pendingResumePositionMs = resumePositionMs
        } else {
            pendingResumeQueueId = null
            pendingResumePositionMs = 0L
        }
        if (resetRetry) {
            activeExpiredRetryQueueId = entry.queueId
            activeExpiredRetryAttempts = 0
            activeTransientRetryQueueId = entry.queueId
            activeTransientRetryAttempts = 0
        }

        playbackEngine?.stop()
        queueManager.setResolving(entry.queueId)
        publishSessionState()
        schedulePersist(immediate = false)
        PlaybackServiceDiagnostics.lastQueueDispatchMs =
            (SystemClock.elapsedRealtime() - dispatchStartMs).coerceAtLeast(0L)

        val resolveStartMs = SystemClock.elapsedRealtime()
        val future = if (forceRefresh) {
            resolver.refresh(entry.sourceUrl)
        } else {
            resolver.resolve(entry.sourceUrl)
        }
        inFlightResolveFuture = future

        future.whenComplete { stream, throwable ->
            mainHandler.post {
                if (isDestroyed || generation != resolveGeneration) {
                    return@post
                }
                if (queueManager.currentEntry()?.queueId != entry.queueId) {
                    return@post
                }
                inFlightResolveFuture = null
                queueManager.setResolving(null)
                PlaybackServiceDiagnostics.lastResolveDurationMs =
                    (SystemClock.elapsedRealtime() - resolveStartMs).coerceAtLeast(0L)

                if (throwable != null) {
                    resolutionError = mapResolverError(throwable)
                    publishSessionState()
                    return@post
                }
                if (stream == null) {
                    resolutionError = PlaybackError(
                        kind = PlaybackErrorKind.UNEXPECTED_ERROR,
                        message = "Resolver returned no stream data.",
                    )
                    publishSessionState()
                    return@post
                }

                lastKnownExpiresAtEpochSeconds = stream.expiresAtEpochSeconds
                resolutionError = null
                val startPosMs = if (pendingResumeQueueId == entry.queueId) pendingResumePositionMs else 0L
                val metadata = QueueTrackMetadata(
                    mediaId = entry.mediaId ?: stream.videoId,
                    title = entry.title ?: stream.title,
                    artist = entry.artist,
                    album = entry.album,
                    durationMs = entry.durationMs,
                    artworkUri = entry.artworkUri,
                )
                playbackEngine?.play(stream, metadata, initialPositionMs = startPosMs)
                publishSessionState()
            }
        }
    }

    private fun cancelNextTrackPrefetch() {
        inFlightPrefetchFuture?.cancel(true)
        inFlightPrefetchFuture = null
        prefetchedQueueId = null
    }

    private fun maybeScheduleNextTrackPrefetch(
        current: QueueEntry,
        snap: PlaybackSnapshot,
        positionMs: Long,
    ) {
        if (isDestroyed || queueManager.snapshot().isResolving) return
        val resolver = streamResolver ?: return
        val durationMs = (exoPlayer?.duration?.takeIf { it > 0L }) ?: snap.durationMs ?: current.durationMs ?: 0L
        val pastThreshold = positionMs >= PREFETCH_MIN_POSITION_MS ||
            (durationMs > 0L && positionMs >= (durationMs * PREFETCH_MIN_RATIO).toLong())
        if (!pastThreshold) return

        val next = queueManager.peekNext() ?: return
        if (next.queueId == current.queueId || prefetchedQueueId == next.queueId) return

        cancelNextTrackPrefetch()
        val targetId = next.queueId
        prefetchedQueueId = targetId
        val future = resolver.prefetch(next.sourceUrl)
        inFlightPrefetchFuture = future
        future.whenComplete { _, _ ->
            mainHandler.post {
                if (inFlightPrefetchFuture === future) {
                    inFlightPrefetchFuture = null
                }
            }
        }
    }

    private fun cancelInFlightResolution() {
        resolveGeneration += 1L
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
        inFlightResolveFuture?.cancel(true)
        inFlightResolveFuture = null
        cancelNextTrackPrefetch()
        queueManager.setResolving(null)
    }

    private fun mapResolverError(error: Throwable): PlaybackError {
        val cause = (error as? java.util.concurrent.CompletionException)?.cause ?: error
        if (cause is MusicBackendException) {
            val kind = when (cause.errorType) {
                MusicBackendErrorType.INVALID_URL -> PlaybackErrorKind.INVALID_STREAM
                MusicBackendErrorType.RATE_LIMITED -> PlaybackErrorKind.RATE_LIMITED
                MusicBackendErrorType.NETWORK_ERROR -> PlaybackErrorKind.NETWORK_ERROR
                MusicBackendErrorType.GEO_BLOCKED,
                MusicBackendErrorType.BOT_CHECK,
                MusicBackendErrorType.AUTHENTICATION_ERROR -> PlaybackErrorKind.HTTP_AUTH_ERROR
                MusicBackendErrorType.STREAM_UNAVAILABLE,
                MusicBackendErrorType.TRACK_NOT_FOUND -> PlaybackErrorKind.UNSUPPORTED_FORMAT
                MusicBackendErrorType.PROVIDER_ERROR,
                MusicBackendErrorType.RESOLVER_OUTDATED,
                MusicBackendErrorType.JS_RUNTIME_ERROR -> PlaybackErrorKind.PROVIDER_ERROR
                else -> PlaybackErrorKind.UNEXPECTED_ERROR
            }
            return PlaybackError(
                kind = kind,
                message = "Failed to resolve stream (${cause.errorType}).",
                causeSummary = cause.pythonErrorName ?: cause::class.java.simpleName,
                isTransient = kind == PlaybackErrorKind.NETWORK_ERROR || kind == PlaybackErrorKind.RATE_LIMITED,
            )
        }
        return PlaybackError(
            kind = PlaybackErrorKind.UNEXPECTED_ERROR,
            message = "Failed to resolve audio stream.",
            causeSummary = cause::class.java.simpleName,
        )
    }

    private fun handleNextCommand() {
        val next = queueManager.next(forAutoAdvance = false)
        if (next != null) {
            selectAndResolveEntry(next, resetRetry = true)
        } else {
            publishSessionState()
        }
    }

    private fun handlePreviousCommand() {
        val current = queueManager.currentEntry()
        val positionMs = if (current != null) effectivePositionForEntry(current.queueId) else 0L
        when (val outcome = queueManager.previous(positionMs)) {
            is PreviousOutcome.RestartCurrent -> {
                if (queueManager.snapshot().isResolving) return
                val engine = playbackEngine ?: return
                val snap = engine.snapshot()
                if (snap.activeStream != null && snap.lastError == null) {
                    engine.seekTo(0L)
                    schedulePersist(immediate = false)
                    publishSessionState()
                } else {
                    pendingResumeQueueId = outcome.entry.queueId
                    pendingResumePositionMs = 0L
                    selectAndResolveEntry(outcome.entry, resetRetry = true, resumePositionMs = 0L)
                }
            }
            is PreviousOutcome.SkipTo -> selectAndResolveEntry(outcome.entry, resetRetry = true)
            PreviousOutcome.None -> publishSessionState()
        }
    }

    private fun handleSetShuffleEnabled(enabled: Boolean) {
        queueManager.setShuffleEnabled(enabled)
        schedulePersist(immediate = false)
        publishSessionState()
    }

    private fun handleSetRepeatMode(mode: RepeatMode) {
        queueManager.setRepeatMode(mode)
        schedulePersist(immediate = false)
        publishSessionState()
    }

    private fun handlePlayCommand() {
        val current = queueManager.currentEntry()
        val snap = playbackEngine?.snapshot()
        if (current != null && snap?.activeStream == null && !queueManager.snapshot().isResolving) {
            val resumePos = pendingPositionFor(current.queueId)
            selectAndResolveEntry(current, resetRetry = true, resumePositionMs = resumePos)
        } else {
            exoPlayer?.play()
        }
    }

    private fun pendingPositionFor(queueId: String): Long =
        if (pendingResumeQueueId == queueId) pendingResumePositionMs.coerceAtLeast(0L) else 0L

    private fun effectivePositionForEntry(queueId: String): Long {
        val snap = playbackEngine?.snapshot()
        return when {
            snap?.activeStream != null -> exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: snap.positionMs
            pendingResumeQueueId == queueId -> pendingResumePositionMs.coerceAtLeast(0L)
            else -> 0L
        }
    }

    private fun scheduleNextPositionCheckpoint() {
        if (isDestroyed || positionCheckpointScheduled) return
        positionCheckpointScheduled = true
        mainHandler.postDelayed(positionCheckpointRunnable, POSITION_CHECKPOINT_INTERVAL_MS)
    }

    private fun restorePersistedQueueAsync() {
        if (!restoreInFlight.compareAndSet(false, true)) return
        val initialVersion = queueManager.snapshot().queueVersion
        val store = queueStore
        runCatching {
            persistenceExecutor.execute {
                val restored = store.load()
                mainHandler.post {
                    restoreInFlight.set(false)
                    restoreCompleted = true
                    if (isDestroyed) return@post
                    // Never let a stale disk restore overwrite a queue mutated after service start.
                    if (queueManager.snapshot().queueVersion != initialVersion) {
                        return@post
                    }
                    if (restored == null) {
                        return@post
                    }
                    if (restored.snapshotSeq > nextSnapshotSeq) {
                        nextSnapshotSeq = restored.snapshotSeq
                    }
                    val ok = queueManager.restoreState(
                        restoredEntries = restored.entries,
                        restoredCurrentQueueId = restored.currentQueueId,
                        restoredRepeatMode = restored.repeatMode,
                        restoredShuffleEnabled = restored.shuffleEnabled,
                        restoredShuffleOrder = restored.shuffleOrder,
                        restoredShuffleIndex = restored.shuffleIndex,
                    )
                    if (!ok) return@post
                    val currentId = queueManager.currentEntry()?.queueId
                    if (currentId != null && currentId == restored.currentQueueId && restored.positionMs > 0L) {
                        pendingResumeQueueId = currentId
                        pendingResumePositionMs = restored.positionMs
                        lastSavedPositionQueueId = currentId
                        lastSavedPositionMs = restored.positionMs
                    } else {
                        pendingResumeQueueId = null
                        pendingResumePositionMs = 0L
                    }
                    publishSessionState()
                }
            }
        }.onFailure {
            restoreInFlight.set(false)
            restoreCompleted = true
        }
    }

    private fun buildPersistedSnapshot(): PersistedPlaybackSnapshot {
        val current = queueManager.currentEntry()
        val currentId = current?.queueId
        val pos = if (currentId != null) effectivePositionForEntry(currentId) else 0L
        val seq = ++nextSnapshotSeq
        lastSavedPositionQueueId = currentId
        lastSavedPositionMs = pos
        return PersistedPlaybackSnapshot(
            schemaVersion = PersistedPlaybackSnapshot.SCHEMA_VERSION,
            savedAtEpochMs = System.currentTimeMillis(),
            snapshotSeq = seq,
            entries = queueManager.snapshot().entries,
            currentQueueId = currentId,
            positionMs = pos,
            repeatMode = queueManager.repeatMode(),
            shuffleEnabled = queueManager.shuffleEnabled(),
            shuffleOrder = queueManager.shuffleOrderSnapshot(),
            shuffleIndex = queueManager.shuffleIndexSnapshot(),
            lastPlaybackState = currentEffectivePlaybackSnapshot().state,
        )
    }

    private fun schedulePersist(immediate: Boolean) {
        if (isDestroyed || persistenceExecutor.isShutdown) return
        // Avoid overwriting a valid on-disk snapshot before initial restore has finished.
        if (!restoreCompleted && queueManager.snapshot().queueVersion == 0L) return
        pendingPersistFuture?.cancel(false)
        pendingPersistFuture = null
        val snapshot = buildPersistedSnapshot()
        val store = queueStore
        if (immediate) {
            lastPersistenceExecutorRef = persistenceExecutor
            runCatching { persistenceExecutor.execute { store.saveSync(snapshot) } }
        } else {
            lastPersistenceExecutorRef = persistenceExecutor
            pendingPersistFuture = runCatching {
                persistenceExecutor.schedule(
                    { store.saveSync(snapshot) },
                    PERSIST_DEBOUNCE_MS,
                    TimeUnit.MILLISECONDS,
                )
            }.getOrNull()
        }
    }

    private fun persistNowIfAllowed() {
        if (restoreCompleted || queueManager.snapshot().queueVersion > 0L) {
            schedulePersist(immediate = true)
        }
    }

    private fun currentEffectivePlaybackSnapshot(): PlaybackSnapshot {
        val base = playbackEngine?.snapshot() ?: PlaybackSnapshot()
        val resErr = resolutionError
        return if (resErr != null) {
            base.copy(
                state = PlaybackState.ERROR,
                lastError = resErr,
            )
        } else {
            base
        }
    }

    private fun publishSessionState() {
        if (isDestroyed) return
        val nextQueuedId = queueManager.peekNext()?.queueId
        if (prefetchedQueueId != null && nextQueuedId != prefetchedQueueId) {
            cancelNextTrackPrefetch()
        }
        val session = mediaSession ?: return
        val playbackSnap = currentEffectivePlaybackSnapshot()
        val queueSnap = queueManager.snapshot()
        val restoredPos = if (playbackSnap.activeStream == null &&
            queueSnap.currentEntry != null &&
            queueSnap.currentEntry?.queueId == pendingResumeQueueId &&
            pendingResumePositionMs > 0L
        ) {
            pendingResumePositionMs
        } else {
            null
        }
        session.setSessionExtras(
            PlaybackSessionContract.encodeSnapshotExtras(playbackSnap, queueSnap, restoredPos),
        )
        sessionPlayer?.notifyQueueStateChanged()
    }

    private fun isTrustedInternalController(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): Boolean = isTrustedUid(
        controllerUid = controller.uid,
        isNotificationController = session.isMediaNotificationController(controller),
        myUid = Process.myUid(),
    )

    private fun errorResult(code: Int, message: String): ListenableFuture<SessionResult> =
        Futures.immediateFuture(
            SessionResult(
                code,
                Bundle().apply { putString(PlaybackSessionContract.RESULT_ERROR_MESSAGE, message) },
            ),
        )

    private fun okResult(): ListenableFuture<SessionResult> =
        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))

    /**
     * Lightweight [ForwardingPlayer] wrapping the single service-owned
     * [ExoPlayer] so Media3 notifications, lock-screen controls, and
     * `MediaController` observe queue-backed Next/Previous/Shuffle/Repeat.
     */
    private inner class QueueForwardingPlayer(wrapped: Player) : ForwardingPlayer(wrapped) {
        private val listeners = CopyOnWriteArrayList<Player.Listener>()

        override fun addListener(listener: Player.Listener) {
            listeners.addIfAbsent(listener)
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            listeners.remove(listener)
            super.removeListener(listener)
        }

        override fun getAvailableCommands(): Player.Commands {
            val builder = super.getAvailableCommands().buildUpon()
            if (queueManager.hasNext()) {
                builder.add(Player.COMMAND_SEEK_TO_NEXT)
                builder.add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            } else {
                builder.remove(Player.COMMAND_SEEK_TO_NEXT)
                builder.remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            }
            if (queueManager.hasPrevious() || queueManager.currentEntry() != null) {
                builder.add(Player.COMMAND_SEEK_TO_PREVIOUS)
                builder.add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            } else {
                builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            }
            builder.add(Player.COMMAND_SET_SHUFFLE_MODE)
            builder.add(Player.COMMAND_SET_REPEAT_MODE)
            return builder.build()
        }

        override fun isCommandAvailable(command: Int): Boolean =
            availableCommands.contains(command)

        override fun hasNextMediaItem(): Boolean = queueManager.hasNext()

        override fun hasPreviousMediaItem(): Boolean = queueManager.hasPrevious()

        override fun play() = handlePlayCommand()

        override fun seekToNext() = handleNextCommand()

        override fun seekToNextMediaItem() = handleNextCommand()

        override fun seekToPrevious() = handlePreviousCommand()

        override fun seekToPreviousMediaItem() = handlePreviousCommand()

        override fun getShuffleModeEnabled(): Boolean = queueManager.shuffleEnabled()

        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) =
            handleSetShuffleEnabled(shuffleModeEnabled)

        override fun getRepeatMode(): Int =
            PlaybackSessionContract.repeatModeToMedia3(queueManager.repeatMode())

        override fun setRepeatMode(repeatMode: Int) =
            handleSetRepeatMode(PlaybackSessionContract.media3ToRepeatMode(repeatMode))

        fun notifyQueueStateChanged() {
            val commands = availableCommands
            val shuffle = queueManager.shuffleEnabled()
            val repeat = PlaybackSessionContract.repeatModeToMedia3(queueManager.repeatMode())
            for (listener in listeners) {
                listener.onAvailableCommandsChanged(commands)
                listener.onShuffleModeEnabledChanged(shuffle)
                listener.onRepeatModeChanged(repeat)
            }
        }
    }

    private inner class AnsimuzSessionCallback : MediaSession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommandsBuilder = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            if (isTrustedInternalController(session, controller)) {
                for (cmd in PlaybackSessionContract.TRUSTED_INTERNAL_COMMANDS) {
                    sessionCommandsBuilder.add(cmd)
                }
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(sessionCommandsBuilder.build())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (!isTrustedInternalController(session, controller)) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            val engine = playbackEngine
                ?: return errorResult(SessionError.ERROR_INVALID_STATE, "Playback engine unavailable.")

            return when (customCommand.customAction) {
                PlaybackSessionContract.ACTION_PLAY_RESOLVED_STREAM -> {
                    val stream = PlaybackSessionContract.decodeStreamArgs(args)
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Malformed stream payload.")
                    cancelInFlightResolution()
                    resolutionError = null
                    lastKnownExpiresAtEpochSeconds = stream.expiresAtEpochSeconds
                    engine.play(stream)
                    publishSessionState()
                    val err = engine.snapshot().lastError
                    if (err != null) errorResult(SessionError.ERROR_BAD_VALUE, err.message) else okResult()
                }
                PlaybackSessionContract.ACTION_STOP_AND_CLEAR -> {
                    cancelInFlightResolution()
                    resolutionError = null
                    engine.stop()
                    schedulePersist(immediate = false)
                    publishSessionState()
                    okResult()
                }
                PlaybackSessionContract.ACTION_REPLACE_QUEUE -> {
                    val entries = PlaybackSessionContract.decodeQueueEntries(args, PlaybackSessionContract.ARG_QUEUE_ENTRIES)
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Malformed queue entries.")
                    val startIndex = args.getInt(PlaybackSessionContract.ARG_START_INDEX, 0)
                    val autoPlay = args.getBoolean(PlaybackSessionContract.ARG_AUTO_PLAY, false)
                    cancelInFlightResolution()
                    resolutionError = null
                    pendingResumeQueueId = null
                    pendingResumePositionMs = 0L
                    if (!queueManager.replaceQueue(entries, startIndex)) {
                        return errorResult(SessionError.ERROR_BAD_VALUE, "Invalid queue entries or start index.")
                    }
                    val current = queueManager.currentEntry()
                    if (current == null) {
                        engine.stop()
                        schedulePersist(immediate = true)
                        publishSessionState()
                    } else if (autoPlay) {
                        selectAndResolveEntry(current, resetRetry = true)
                        schedulePersist(immediate = true)
                    } else {
                        engine.stop()
                        schedulePersist(immediate = true)
                        publishSessionState()
                    }
                    okResult()
                }
                PlaybackSessionContract.ACTION_ADD_QUEUE_ENTRY -> {
                    val entry = PlaybackSessionContract.decodeQueueEntry(args.getBundle(PlaybackSessionContract.ARG_QUEUE_ENTRY))
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Malformed queue entry.")
                    if (!queueManager.addEntry(entry)) {
                        return errorResult(SessionError.ERROR_BAD_VALUE, "Duplicate queue entry ID.")
                    }
                    schedulePersist(immediate = false)
                    publishSessionState()
                    okResult()
                }
                PlaybackSessionContract.ACTION_ADD_QUEUE_ENTRIES -> {
                    val entries = PlaybackSessionContract.decodeQueueEntries(args, PlaybackSessionContract.ARG_QUEUE_ENTRIES)
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Malformed queue entries.")
                    if (!queueManager.addEntries(entries)) {
                        return errorResult(SessionError.ERROR_BAD_VALUE, "Duplicate queue entry ID in batch.")
                    }
                    schedulePersist(immediate = false)
                    publishSessionState()
                    okResult()
                }
                PlaybackSessionContract.ACTION_INSERT_QUEUE_ENTRY -> {
                    val index = args.getInt(PlaybackSessionContract.ARG_INDEX, -1)
                    val entry = PlaybackSessionContract.decodeQueueEntry(args.getBundle(PlaybackSessionContract.ARG_QUEUE_ENTRY))
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Malformed queue entry.")
                    if (!queueManager.insertEntry(index, entry)) {
                        return errorResult(SessionError.ERROR_BAD_VALUE, "Invalid insert index or duplicate queue entry ID.")
                    }
                    schedulePersist(immediate = false)
                    publishSessionState()
                    okResult()
                }
                PlaybackSessionContract.ACTION_REMOVE_QUEUE_ENTRY -> {
                    val queueId = args.getString(PlaybackSessionContract.ARG_QUEUE_ID)
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Missing queueId.")
                    val wasPlayingOrResolving =
                        engine.snapshot().playWhenReady || queueManager.snapshot().isResolving || inFlightResolveFuture != null
                    val result = queueManager.removeEntry(queueId)
                    if (!result.removed) {
                        return errorResult(SessionError.ERROR_BAD_VALUE, "Queue entry not found.")
                    }
                    if (result.removedWasCurrent) {
                        cancelInFlightResolution()
                        resolutionError = null
                        pendingResumeQueueId = null
                        pendingResumePositionMs = 0L
                        val nextEntry = result.nextEntry
                        if (nextEntry == null) {
                            engine.stop()
                            schedulePersist(immediate = false)
                            publishSessionState()
                        } else if (wasPlayingOrResolving) {
                            selectAndResolveEntry(nextEntry, resetRetry = true)
                        } else {
                            engine.stop()
                            schedulePersist(immediate = false)
                            publishSessionState()
                        }
                    } else {
                        schedulePersist(immediate = false)
                        publishSessionState()
                    }
                    okResult()
                }
                PlaybackSessionContract.ACTION_MOVE_QUEUE_ENTRY -> {
                    val from = args.getInt(PlaybackSessionContract.ARG_FROM_INDEX, -1)
                    val to = args.getInt(PlaybackSessionContract.ARG_TO_INDEX, -1)
                    if (!queueManager.moveEntry(from, to)) {
                        return errorResult(SessionError.ERROR_BAD_VALUE, "Invalid move indexes.")
                    }
                    schedulePersist(immediate = false)
                    publishSessionState()
                    okResult()
                }
                PlaybackSessionContract.ACTION_CLEAR_QUEUE -> {
                    cancelInFlightResolution()
                    resolutionError = null
                    lastKnownExpiresAtEpochSeconds = null
                    pendingResumeQueueId = null
                    pendingResumePositionMs = 0L
                    queueManager.clear()
                    engine.stop()
                    schedulePersist(immediate = true)
                    publishSessionState()
                    okResult()
                }
                PlaybackSessionContract.ACTION_SKIP_TO_QUEUE_ENTRY -> {
                    val queueId = args.getString(PlaybackSessionContract.ARG_QUEUE_ID)
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Missing queueId.")
                    val autoPlay = args.getBoolean(PlaybackSessionContract.ARG_AUTO_PLAY, true)
                    val target = queueManager.skipTo(queueId)
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Queue entry not found.")
                    if (autoPlay) {
                        selectAndResolveEntry(target, resetRetry = true)
                    } else {
                        cancelInFlightResolution()
                        resolutionError = null
                        pendingResumeQueueId = null
                        pendingResumePositionMs = 0L
                        schedulePersist(immediate = false)
                        publishSessionState()
                    }
                    okResult()
                }
                PlaybackSessionContract.ACTION_SKIP_TO_QUEUE_INDEX -> {
                    val index = args.getInt(PlaybackSessionContract.ARG_INDEX, -1)
                    val autoPlay = args.getBoolean(PlaybackSessionContract.ARG_AUTO_PLAY, true)
                    val target = queueManager.skipToIndex(index)
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Invalid queue index.")
                    if (autoPlay) {
                        selectAndResolveEntry(target, resetRetry = true)
                    } else {
                        cancelInFlightResolution()
                        resolutionError = null
                        pendingResumeQueueId = null
                        pendingResumePositionMs = 0L
                        schedulePersist(immediate = false)
                        publishSessionState()
                    }
                    okResult()
                }
                PlaybackSessionContract.ACTION_PLAY_CURRENT_QUEUE_ENTRY -> {
                    val current = queueManager.currentEntry()
                        ?: return errorResult(SessionError.ERROR_BAD_VALUE, "Queue is empty.")
                    // Coalesce duplicate rapid user retries for the same entry already in flight.
                    if (queueManager.snapshot().isResolving &&
                        queueManager.snapshot().resolvingQueueId == current.queueId &&
                        inFlightResolveFuture != null
                    ) {
                        return okResult()
                    }
                    val resumePos = if (playbackEngine?.snapshot()?.activeStream == null) {
                        pendingPositionFor(current.queueId)
                    } else {
                        0L
                    }
                    selectAndResolveEntry(current, resetRetry = true, resumePositionMs = resumePos)
                    okResult()
                }
                else -> Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
        }
    }

    companion object {
        private const val PERSISTENCE_THREAD_NAME = "ansimuz-queue-store"
        private const val PERSIST_DEBOUNCE_MS = 400L
        private const val POSITION_CHECKPOINT_INTERVAL_MS = 10_000L
        private const val POSITION_SAVE_MIN_DELTA_MS = 1_000L
        private const val PREFETCH_MIN_POSITION_MS = 60_000L
        private const val PREFETCH_MIN_RATIO = 0.40
        private const val MAX_EXPIRED_STREAM_RETRIES = 1
        private const val MAX_TRANSIENT_RETRIES = 1
        private const val TRANSIENT_RETRY_DELAY_MS = 800L
        private const val MAX_AUTO_RETRY_AFTER_SECONDS = 15L
        private const val MAX_AUTO_RETRY_DELAY_MS = 15_000L

        internal fun isTrustedUid(
            controllerUid: Int,
            isNotificationController: Boolean,
            myUid: Int = Process.myUid(),
        ): Boolean = controllerUid == myUid && !isNotificationController

        @VisibleForTesting
        internal var testDataSourceFactoryProvider: HttpDataSourceFactoryProvider? = null

        @VisibleForTesting
        internal var testStreamResolver: StreamResolver? = null

        @VisibleForTesting
        internal var testQueueStore: QueuePersistenceStore? = null

        @Volatile
        private var lastPersistenceExecutorRef: ScheduledExecutorService? = null

        @VisibleForTesting
        internal fun awaitPendingPersistenceForTest(timeoutMs: Long = 2_000L) {
            val exec = lastPersistenceExecutorRef ?: return
            runCatching {
                if (exec.isShutdown) {
                    exec.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)
                } else {
                    exec.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
                }
            }
        }
    }
}
