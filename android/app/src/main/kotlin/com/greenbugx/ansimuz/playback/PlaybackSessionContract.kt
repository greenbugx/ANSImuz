package com.greenbugx.ansimuz.playback

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import androidx.media3.session.SessionCommand
import com.greenbugx.ansimuz.music.ResolvedAudioStream

/**
 * Internal Binder contract between [AnsimuzPlaybackController] and
 * [AnsimuzPlaybackService].
 *
 * Security notes:
 * - All custom actions are granted exclusively to same-UID controllers
 *   (`controller.uid == Process.myUid() && !session.isMediaNotificationController(controller)`),
 *   never to external apps or the system media notification controller.
 * - [encodeSnapshotExtras] contains only redacted playback metadata, sanitized
 *   errors, and immutable queue entries (original source URLs only & never
 *   signed stream URLs, cookies, or HTTP headers).
 */
@OptIn(UnstableApi::class)
internal object PlaybackSessionContract {
    const val SESSION_ID = "ansimuz_playback"

    const val ACTION_PLAY_RESOLVED_STREAM = "com.greenbugx.ansimuz.playback.PLAY_RESOLVED_STREAM"
    const val ACTION_STOP_AND_CLEAR = "com.greenbugx.ansimuz.playback.STOP_AND_CLEAR"
    const val ACTION_SEEK_POSITION = "com.greenbugx.ansimuz.playback.SEEK_POSITION"

    const val ACTION_REPLACE_QUEUE = "com.greenbugx.ansimuz.playback.REPLACE_QUEUE"
    const val ACTION_ADD_QUEUE_ENTRY = "com.greenbugx.ansimuz.playback.ADD_QUEUE_ENTRY"
    const val ACTION_ADD_QUEUE_ENTRIES = "com.greenbugx.ansimuz.playback.ADD_QUEUE_ENTRIES"
    const val ACTION_INSERT_QUEUE_ENTRY = "com.greenbugx.ansimuz.playback.INSERT_QUEUE_ENTRY"
    const val ACTION_REMOVE_QUEUE_ENTRY = "com.greenbugx.ansimuz.playback.REMOVE_QUEUE_ENTRY"
    const val ACTION_MOVE_QUEUE_ENTRY = "com.greenbugx.ansimuz.playback.MOVE_QUEUE_ENTRY"
    const val ACTION_CLEAR_QUEUE = "com.greenbugx.ansimuz.playback.CLEAR_QUEUE"
    const val ACTION_SKIP_TO_QUEUE_ENTRY = "com.greenbugx.ansimuz.playback.SKIP_TO_QUEUE_ENTRY"
    const val ACTION_SKIP_TO_QUEUE_INDEX = "com.greenbugx.ansimuz.playback.SKIP_TO_QUEUE_INDEX"
    const val ACTION_PLAY_CURRENT_QUEUE_ENTRY = "com.greenbugx.ansimuz.playback.PLAY_CURRENT_QUEUE_ENTRY"

    // Safe non-privileged media-button custom actions exposed to notification and lock-screen controllers.
    const val ACTION_NOTIFICATION_TOGGLE_SHUFFLE = "com.greenbugx.ansimuz.playback.NOTIFICATION_TOGGLE_SHUFFLE"
    const val ACTION_NOTIFICATION_TOGGLE_LIKE = "com.greenbugx.ansimuz.playback.NOTIFICATION_TOGGLE_LIKE"

    val COMMAND_PLAY_RESOLVED_STREAM: SessionCommand = SessionCommand(ACTION_PLAY_RESOLVED_STREAM, Bundle.EMPTY)
    val COMMAND_STOP_AND_CLEAR: SessionCommand = SessionCommand(ACTION_STOP_AND_CLEAR, Bundle.EMPTY)
    val COMMAND_SEEK_POSITION: SessionCommand = SessionCommand(ACTION_SEEK_POSITION, Bundle.EMPTY)
    val COMMAND_REPLACE_QUEUE: SessionCommand = SessionCommand(ACTION_REPLACE_QUEUE, Bundle.EMPTY)
    val COMMAND_ADD_QUEUE_ENTRY: SessionCommand = SessionCommand(ACTION_ADD_QUEUE_ENTRY, Bundle.EMPTY)
    val COMMAND_ADD_QUEUE_ENTRIES: SessionCommand = SessionCommand(ACTION_ADD_QUEUE_ENTRIES, Bundle.EMPTY)
    val COMMAND_INSERT_QUEUE_ENTRY: SessionCommand = SessionCommand(ACTION_INSERT_QUEUE_ENTRY, Bundle.EMPTY)
    val COMMAND_REMOVE_QUEUE_ENTRY: SessionCommand = SessionCommand(ACTION_REMOVE_QUEUE_ENTRY, Bundle.EMPTY)
    val COMMAND_MOVE_QUEUE_ENTRY: SessionCommand = SessionCommand(ACTION_MOVE_QUEUE_ENTRY, Bundle.EMPTY)
    val COMMAND_CLEAR_QUEUE: SessionCommand = SessionCommand(ACTION_CLEAR_QUEUE, Bundle.EMPTY)
    val COMMAND_SKIP_TO_QUEUE_ENTRY: SessionCommand = SessionCommand(ACTION_SKIP_TO_QUEUE_ENTRY, Bundle.EMPTY)
    val COMMAND_SKIP_TO_QUEUE_INDEX: SessionCommand = SessionCommand(ACTION_SKIP_TO_QUEUE_INDEX, Bundle.EMPTY)
    val COMMAND_PLAY_CURRENT_QUEUE_ENTRY: SessionCommand = SessionCommand(ACTION_PLAY_CURRENT_QUEUE_ENTRY, Bundle.EMPTY)

    val COMMAND_NOTIFICATION_TOGGLE_SHUFFLE: SessionCommand =
        SessionCommand(ACTION_NOTIFICATION_TOGGLE_SHUFFLE, Bundle.EMPTY)
    val COMMAND_NOTIFICATION_TOGGLE_LIKE: SessionCommand =
        SessionCommand(ACTION_NOTIFICATION_TOGGLE_LIKE, Bundle.EMPTY)

    val NOTIFICATION_CUSTOM_COMMANDS: List<SessionCommand> =
        listOf(
            COMMAND_NOTIFICATION_TOGGLE_SHUFFLE,
            COMMAND_NOTIFICATION_TOGGLE_LIKE,
        )

    fun isNotificationCustomCommand(action: String): Boolean =
        action == ACTION_NOTIFICATION_TOGGLE_SHUFFLE || action == ACTION_NOTIFICATION_TOGGLE_LIKE

    /**
     * Derives the canonical track like key shared across UI state, Room
     * (`liked_song.trackKey`), `ansimuz_ui_prefs`, and playback notifications.
     */
    fun trackLikeKey(
        providerId: String?,
        sourceUrl: String?,
        title: String?,
    ): String = PlaybackTrackIdentity.trackLikeKey(providerId, sourceUrl, title)

    val TRUSTED_INTERNAL_COMMANDS: List<SessionCommand> =
        listOf(
            COMMAND_PLAY_RESOLVED_STREAM,
            COMMAND_STOP_AND_CLEAR,
            COMMAND_SEEK_POSITION,
            COMMAND_REPLACE_QUEUE,
            COMMAND_ADD_QUEUE_ENTRY,
            COMMAND_ADD_QUEUE_ENTRIES,
            COMMAND_INSERT_QUEUE_ENTRY,
            COMMAND_REMOVE_QUEUE_ENTRY,
            COMMAND_MOVE_QUEUE_ENTRY,
            COMMAND_CLEAR_QUEUE,
            COMMAND_SKIP_TO_QUEUE_ENTRY,
            COMMAND_SKIP_TO_QUEUE_INDEX,
            COMMAND_PLAY_CURRENT_QUEUE_ENTRY,
        )

    // Private stream command payload keys (same-UID only).
    private const val ARG_URL = "stream.url"
    private const val ARG_HEADER_KEYS = "stream.header_keys"
    private const val ARG_HEADER_VALUES = "stream.header_values"
    private const val ARG_EXPIRES_AT = "stream.expires_at"
    private const val ARG_HAS_EXPIRES_AT = "stream.has_expires_at"
    private const val ARG_EXT = "stream.ext"
    private const val ARG_ACODEC = "stream.acodec"
    private const val ARG_ABR = "stream.abr"
    private const val ARG_HAS_ABR = "stream.has_abr"
    private const val ARG_DURATION_S = "stream.duration_s"
    private const val ARG_HAS_DURATION_S = "stream.has_duration_s"
    private const val ARG_VIDEO_ID = "stream.video_id"
    private const val ARG_TITLE = "stream.title"
    private const val ARG_YTDLP_VERSION = "stream.ytdlp_version"
    private const val ARG_JS_RUNTIME = "stream.js_runtime"
    private const val ARG_ELAPSED_MS = "stream.elapsed_ms"
    private const val ARG_CONTENT_LENGTH = "stream.content_length"
    private const val ARG_HAS_CONTENT_LENGTH = "stream.has_content_length"
    private const val ARG_RANGE_CHUNK_BYTES = "stream.range_chunk_bytes"
    private const val ARG_HAS_RANGE_CHUNK_BYTES = "stream.has_range_chunk_bytes"

    // Queue command arg keys (same-UID only).
    const val ARG_QUEUE_ENTRY = "queue.entry"
    const val ARG_QUEUE_ENTRIES = "queue.entries"
    const val ARG_QUEUE_ID = "queue.id"
    const val ARG_INDEX = "queue.index"
    const val ARG_FROM_INDEX = "queue.from_index"
    const val ARG_TO_INDEX = "queue.to_index"
    const val ARG_START_INDEX = "queue.start_index"
    const val ARG_AUTO_PLAY = "queue.auto_play"
    const val ARG_POSITION_MS = "playback.position_ms"
    const val ARG_HAS_SHUFFLE = "queue.has_shuffle_enabled"
    const val ARG_SHUFFLE_ENABLED = "queue.shuffle_enabled"
    const val ARG_CONTEXT_TYPE = "queue.context_type"
    const val ARG_CONTEXT_PROVIDER = "queue.context_provider"
    const val ARG_CONTEXT_REGION = "queue.context_region"
    const val ARG_CONTEXT_SOURCE_ID = "queue.context_source_id"
    const val ARG_CONTEXT_SEED_ID = "queue.context_seed_id"

    // Queue entry bundle keys.
    private const val ENTRY_QUEUE_ID = "e.qid"
    private const val ENTRY_SOURCE_URL = "e.src"
    private const val ENTRY_MEDIA_ID = "e.mid"
    private const val ENTRY_TITLE = "e.title"
    private const val ENTRY_ARTIST = "e.artist"
    private const val ENTRY_ALBUM = "e.album"
    private const val ENTRY_DURATION_MS = "e.dur"
    private const val ENTRY_HAS_DURATION = "e.hdur"
    private const val ENTRY_ARTWORK_URI = "e.art"
    private const val ENTRY_ORIGIN = "e.origin"

    // Sanitized sessionExtras playback keys (no signed URLs or HTTP headers).
    private const val EXTRA_GENERATION = "ansimuz.stream_generation"
    private const val EXTRA_ACTIVE_PRESENT = "ansimuz.active.present"
    private const val EXTRA_ACTIVE_VIDEO_ID = "ansimuz.active.video_id"
    private const val EXTRA_ACTIVE_TITLE = "ansimuz.active.title"
    private const val EXTRA_ACTIVE_EXT = "ansimuz.active.ext"
    private const val EXTRA_ACTIVE_ACODEC = "ansimuz.active.acodec"
    private const val EXTRA_ACTIVE_ABR = "ansimuz.active.abr"
    private const val EXTRA_ACTIVE_HAS_ABR = "ansimuz.active.has_abr"
    private const val EXTRA_ACTIVE_DURATION_S = "ansimuz.active.duration_s"
    private const val EXTRA_ACTIVE_HAS_DURATION_S = "ansimuz.active.has_duration_s"
    private const val EXTRA_ACTIVE_EXPIRES_AT = "ansimuz.active.expires_at"
    private const val EXTRA_ACTIVE_HAS_EXPIRES_AT = "ansimuz.active.has_expires_at"
    private const val EXTRA_ACTIVE_MIME_HINT = "ansimuz.active.mime_hint"
    private const val EXTRA_ACTIVE_HEADER_COUNT = "ansimuz.active.header_count"

    private const val EXTRA_ERROR_PRESENT = "ansimuz.error.present"
    private const val EXTRA_ERROR_KIND = "ansimuz.error.kind"
    private const val EXTRA_ERROR_MESSAGE = "ansimuz.error.message"
    private const val EXTRA_ERROR_MEDIA3_CODE = "ansimuz.error.media3_code"
    private const val EXTRA_ERROR_HAS_MEDIA3_CODE = "ansimuz.error.has_media3_code"
    private const val EXTRA_ERROR_MEDIA3_CODE_NAME = "ansimuz.error.media3_code_name"
    private const val EXTRA_ERROR_HTTP_STATUS = "ansimuz.error.http_status"
    private const val EXTRA_ERROR_HAS_HTTP_STATUS = "ansimuz.error.has_http_status"
    private const val EXTRA_ERROR_CAUSE_SUMMARY = "ansimuz.error.cause_summary"

    // Queue snapshot keys inside sessionExtras (lightweight, immutable copy on decode).
    private const val EXTRA_QUEUE_ENTRIES = "ansimuz.queue.entries"
    private const val EXTRA_QUEUE_CURRENT_INDEX = "ansimuz.queue.current_index"
    private const val EXTRA_QUEUE_SHUFFLE = "ansimuz.queue.shuffle"
    private const val EXTRA_QUEUE_REPEAT = "ansimuz.queue.repeat"
    private const val EXTRA_QUEUE_HAS_NEXT = "ansimuz.queue.has_next"
    private const val EXTRA_QUEUE_HAS_PREV = "ansimuz.queue.has_prev"
    private const val EXTRA_QUEUE_IS_RESOLVING = "ansimuz.queue.is_resolving"
    private const val EXTRA_QUEUE_RESOLVING_ID = "ansimuz.queue.resolving_id"
    private const val EXTRA_QUEUE_VERSION = "ansimuz.queue.version"
    private const val EXTRA_QUEUE_CONTEXT_TYPE = "ansimuz.queue.ctx.type"
    private const val EXTRA_QUEUE_CONTEXT_ID = "ansimuz.queue.ctx.id"
    private const val EXTRA_QUEUE_CONTEXT_SEED = "ansimuz.queue.ctx.seed"
    private const val EXTRA_QUEUE_CONTEXT_USED_SEEDS = "ansimuz.queue.ctx.used_seeds"
    private const val EXTRA_QUEUE_CONTEXT_BATCHES = "ansimuz.queue.ctx.batches"
    private const val EXTRA_QUEUE_CONTEXT_ADDED = "ansimuz.queue.ctx.added"
    private const val EXTRA_QUEUE_CONTEXT_PROVIDER = "ansimuz.queue.ctx.provider"
    private const val EXTRA_QUEUE_CONTEXT_REGION = "ansimuz.queue.ctx.region"
    private const val EXTRA_QUEUE_CONTEXT_SOURCE_ID = "ansimuz.queue.ctx.source_id"
    private const val EXTRA_RESTORED_POSITION_MS = "ansimuz.queue.restored_position_ms"
    private const val EXTRA_HAS_RESTORED_POSITION = "ansimuz.queue.has_restored_position"

    const val RESULT_ERROR_MESSAGE = "ansimuz.result.error_message"

    fun encodeQueueEntry(entry: QueueEntry): Bundle =
        Bundle().apply {
            putString(ENTRY_QUEUE_ID, entry.queueId)
            putString(ENTRY_SOURCE_URL, entry.sourceUrl)
            putString(ENTRY_MEDIA_ID, entry.mediaId)
            putString(ENTRY_TITLE, entry.title)
            putString(ENTRY_ARTIST, entry.artist)
            putString(ENTRY_ALBUM, entry.album)
            if (entry.durationMs != null) {
                putBoolean(ENTRY_HAS_DURATION, true)
                putLong(ENTRY_DURATION_MS, entry.durationMs)
            }
            putString(ENTRY_ARTWORK_URI, entry.artworkUri)
            if (entry.origin != QueueEntryOrigin.DEFAULT) {
                putString(ENTRY_ORIGIN, entry.origin.name)
            }
        }

    fun decodeQueueEntry(bundle: Bundle?): QueueEntry? {
        bundle ?: return null
        val queueId = bundle.getString(ENTRY_QUEUE_ID)?.takeIf { it.isNotBlank() } ?: return null
        val sourceUrl = bundle.getString(ENTRY_SOURCE_URL)?.takeIf { it.isNotBlank() } ?: return null
        val origin =
            bundle
                .getString(ENTRY_ORIGIN)
                ?.let { raw -> runCatching { QueueEntryOrigin.valueOf(raw) }.getOrNull() }
                ?: QueueEntryOrigin.DEFAULT
        return QueueEntry(
            queueId = queueId,
            sourceUrl = sourceUrl,
            mediaId = bundle.getString(ENTRY_MEDIA_ID),
            title = bundle.getString(ENTRY_TITLE),
            artist = bundle.getString(ENTRY_ARTIST),
            album = bundle.getString(ENTRY_ALBUM),
            durationMs = if (bundle.getBoolean(ENTRY_HAS_DURATION, false)) bundle.getLong(ENTRY_DURATION_MS) else null,
            artworkUri = bundle.getString(ENTRY_ARTWORK_URI),
            origin = origin,
        )
    }

    fun encodePlaybackContextArgs(
        bundle: Bundle,
        playbackContext: QueuePlaybackContext?,
    ) {
        if (playbackContext == null || playbackContext == QueuePlaybackContext.EMPTY) return
        bundle.putString(ARG_CONTEXT_TYPE, playbackContext.type.name)
        bundle.putString(ARG_CONTEXT_PROVIDER, playbackContext.provider)
        bundle.putString(ARG_CONTEXT_REGION, playbackContext.region)
        playbackContext.sourceId?.let { bundle.putString(ARG_CONTEXT_SOURCE_ID, it) }
        playbackContext.initialSeedVideoId?.let { bundle.putString(ARG_CONTEXT_SEED_ID, it) }
    }

    fun decodePlaybackContextArg(args: Bundle): QueuePlaybackContext? {
        val rawType = args.getString(ARG_CONTEXT_TYPE) ?: return null
        val type = runCatching { PlaybackContextType.valueOf(rawType) }.getOrNull() ?: return null
        return QueuePlaybackContext.create(
            type = type,
            initialSeedVideoId = args.getString(ARG_CONTEXT_SEED_ID),
            provider = args.getString(ARG_CONTEXT_PROVIDER) ?: QueuePlaybackContext.DEFAULT_PROVIDER,
            region = args.getString(ARG_CONTEXT_REGION) ?: QueuePlaybackContext.DEFAULT_REGION,
            sourceId = args.getString(ARG_CONTEXT_SOURCE_ID),
        )
    }

    fun encodeQueueEntries(entries: List<QueueEntry>): ArrayList<Bundle> {
        val list = ArrayList<Bundle>(entries.size)
        for (entry in entries) {
            list.add(encodeQueueEntry(entry))
        }
        return list
    }

    @Suppress("DEPRECATION")
    fun decodeQueueEntries(
        args: Bundle,
        key: String,
    ): List<QueueEntry>? {
        val raw = args.getParcelableArrayList<Bundle>(key) ?: return null
        val result = ArrayList<QueueEntry>(raw.size)
        for (bundle in raw) {
            result.add(decodeQueueEntry(bundle) ?: return null)
        }
        return result
    }

    fun encodeStreamArgs(stream: ResolvedAudioStream): Bundle =
        Bundle().apply {
            putString(ARG_URL, stream.url)
            val keys = ArrayList<String>(stream.headers.size)
            val values = ArrayList<String>(stream.headers.size)
            for ((k, v) in stream.headers) {
                keys.add(k)
                values.add(v)
            }
            putStringArrayList(ARG_HEADER_KEYS, keys)
            putStringArrayList(ARG_HEADER_VALUES, values)
            if (stream.expiresAtEpochSeconds != null) {
                putBoolean(ARG_HAS_EXPIRES_AT, true)
                putLong(ARG_EXPIRES_AT, stream.expiresAtEpochSeconds)
            }
            putString(ARG_EXT, stream.ext)
            putString(ARG_ACODEC, stream.audioCodec)
            if (stream.audioBitrateKbps != null) {
                putBoolean(ARG_HAS_ABR, true)
                putDouble(ARG_ABR, stream.audioBitrateKbps)
            }
            if (stream.durationSeconds != null) {
                putBoolean(ARG_HAS_DURATION_S, true)
                putDouble(ARG_DURATION_S, stream.durationSeconds)
            }
            putString(ARG_VIDEO_ID, stream.videoId)
            putString(ARG_TITLE, stream.title)
            putString(ARG_YTDLP_VERSION, stream.ytdlpVersion)
            putString(ARG_JS_RUNTIME, stream.jsRuntime)
            putLong(ARG_ELAPSED_MS, stream.elapsedMs)
            if (stream.contentLengthBytes != null) {
                putBoolean(ARG_HAS_CONTENT_LENGTH, true)
                putLong(ARG_CONTENT_LENGTH, stream.contentLengthBytes)
            }
            if (stream.rangeChunkSizeBytes != null) {
                putBoolean(ARG_HAS_RANGE_CHUNK_BYTES, true)
                putLong(ARG_RANGE_CHUNK_BYTES, stream.rangeChunkSizeBytes)
            }
        }

    fun decodeStreamArgs(args: Bundle): ResolvedAudioStream? {
        val url = args.getString(ARG_URL) ?: return null
        val keys = args.getStringArrayList(ARG_HEADER_KEYS) ?: arrayListOf()
        val values = args.getStringArrayList(ARG_HEADER_VALUES) ?: arrayListOf()
        if (keys.size != values.size) return null
        val headers = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) {
            val k = keys[i] ?: return null
            val v = values[i] ?: return null
            headers[k] = v
        }
        return ResolvedAudioStream(
            url = url,
            headers = headers,
            expiresAtEpochSeconds =
                if (args.getBoolean(
                        ARG_HAS_EXPIRES_AT,
                        false,
                    )
                ) {
                    args.getLong(ARG_EXPIRES_AT)
                } else {
                    null
                },
            ext = args.getString(ARG_EXT),
            audioCodec = args.getString(ARG_ACODEC),
            audioBitrateKbps = if (args.getBoolean(ARG_HAS_ABR, false)) args.getDouble(ARG_ABR) else null,
            durationSeconds = if (args.getBoolean(ARG_HAS_DURATION_S, false)) args.getDouble(ARG_DURATION_S) else null,
            videoId = args.getString(ARG_VIDEO_ID),
            title = args.getString(ARG_TITLE),
            ytdlpVersion = args.getString(ARG_YTDLP_VERSION),
            jsRuntime = args.getString(ARG_JS_RUNTIME),
            elapsedMs = args.getLong(ARG_ELAPSED_MS, 0L),
            contentLengthBytes =
                if (args.getBoolean(
                        ARG_HAS_CONTENT_LENGTH,
                        false,
                    )
                ) {
                    args.getLong(ARG_CONTENT_LENGTH)
                } else {
                    null
                },
            rangeChunkSizeBytes =
                if (args.getBoolean(
                        ARG_HAS_RANGE_CHUNK_BYTES,
                        false,
                    )
                ) {
                    args.getLong(ARG_RANGE_CHUNK_BYTES)
                } else {
                    null
                },
        )
    }

    fun encodeSnapshotExtras(
        snapshot: PlaybackSnapshot,
        queueSnapshot: QueueSnapshot,
        restoredPositionMs: Long? = null,
        includeQueueEntries: Boolean = true,
    ): Bundle =
        Bundle().apply {
            putLong(EXTRA_GENERATION, snapshot.streamGeneration)
            val active = snapshot.activeStream
            if (active != null) {
                putBoolean(EXTRA_ACTIVE_PRESENT, true)
                putString(EXTRA_ACTIVE_VIDEO_ID, active.videoId)
                putString(EXTRA_ACTIVE_TITLE, active.title)
                putString(EXTRA_ACTIVE_EXT, active.ext)
                putString(EXTRA_ACTIVE_ACODEC, active.audioCodec)
                if (active.audioBitrateKbps != null) {
                    putBoolean(EXTRA_ACTIVE_HAS_ABR, true)
                    putDouble(EXTRA_ACTIVE_ABR, active.audioBitrateKbps)
                }
                if (active.durationSeconds != null) {
                    putBoolean(EXTRA_ACTIVE_HAS_DURATION_S, true)
                    putDouble(EXTRA_ACTIVE_DURATION_S, active.durationSeconds)
                }
                if (active.expiresAtEpochSeconds != null) {
                    putBoolean(EXTRA_ACTIVE_HAS_EXPIRES_AT, true)
                    putLong(EXTRA_ACTIVE_EXPIRES_AT, active.expiresAtEpochSeconds)
                }
                putString(EXTRA_ACTIVE_MIME_HINT, active.mimeTypeHint)
                putInt(EXTRA_ACTIVE_HEADER_COUNT, active.headerCount)
            } else {
                putBoolean(EXTRA_ACTIVE_PRESENT, false)
            }

            val err = snapshot.lastError
            if (err != null) {
                putBoolean(EXTRA_ERROR_PRESENT, true)
                putString(EXTRA_ERROR_KIND, err.kind.name)
                putString(EXTRA_ERROR_MESSAGE, err.message)
                if (err.media3ErrorCode != null) {
                    putBoolean(EXTRA_ERROR_HAS_MEDIA3_CODE, true)
                    putInt(EXTRA_ERROR_MEDIA3_CODE, err.media3ErrorCode)
                }
                putString(EXTRA_ERROR_MEDIA3_CODE_NAME, err.media3ErrorCodeName)
                if (err.httpStatusCode != null) {
                    putBoolean(EXTRA_ERROR_HAS_HTTP_STATUS, true)
                    putInt(EXTRA_ERROR_HTTP_STATUS, err.httpStatusCode)
                }
                putString(EXTRA_ERROR_CAUSE_SUMMARY, err.causeSummary)
            } else {
                putBoolean(EXTRA_ERROR_PRESENT, false)
            }

            if (includeQueueEntries) {
                putParcelableArrayList(EXTRA_QUEUE_ENTRIES, encodeQueueEntries(queueSnapshot.entries))
            }
            putInt(EXTRA_QUEUE_CURRENT_INDEX, queueSnapshot.currentIndex)
            putBoolean(EXTRA_QUEUE_SHUFFLE, queueSnapshot.shuffleEnabled)
            putString(EXTRA_QUEUE_REPEAT, queueSnapshot.repeatMode.name)
            putBoolean(EXTRA_QUEUE_HAS_NEXT, queueSnapshot.hasNext)
            putBoolean(EXTRA_QUEUE_HAS_PREV, queueSnapshot.hasPrevious)
            putBoolean(EXTRA_QUEUE_IS_RESOLVING, queueSnapshot.isResolving)
            putString(EXTRA_QUEUE_RESOLVING_ID, queueSnapshot.resolvingQueueId)
            putLong(EXTRA_QUEUE_VERSION, queueSnapshot.queueVersion)
            val ctx = queueSnapshot.playbackContext
            if (ctx != QueuePlaybackContext.EMPTY) {
                putString(EXTRA_QUEUE_CONTEXT_TYPE, ctx.type.name)
                putString(EXTRA_QUEUE_CONTEXT_ID, ctx.contextId)
                ctx.initialSeedVideoId?.let { putString(EXTRA_QUEUE_CONTEXT_SEED, it) }
                if (ctx.usedSeedVideoIds.isNotEmpty()) {
                    putStringArrayList(EXTRA_QUEUE_CONTEXT_USED_SEEDS, ArrayList(ctx.usedSeedVideoIds))
                }
                putInt(EXTRA_QUEUE_CONTEXT_BATCHES, ctx.batchesRequested)
                putInt(EXTRA_QUEUE_CONTEXT_ADDED, ctx.recommendationsAdded)
                putString(EXTRA_QUEUE_CONTEXT_PROVIDER, ctx.provider)
                putString(EXTRA_QUEUE_CONTEXT_REGION, ctx.region)
                ctx.sourceId?.let { putString(EXTRA_QUEUE_CONTEXT_SOURCE_ID, it) }
            }
            if (restoredPositionMs != null && restoredPositionMs > 0L) {
                putBoolean(EXTRA_HAS_RESTORED_POSITION, true)
                putLong(EXTRA_RESTORED_POSITION_MS, restoredPositionMs)
            } else {
                putBoolean(EXTRA_HAS_RESTORED_POSITION, false)
            }
            // Reserve both Prev and Next transport slots in SystemUI so playback
            // controls remain centered even when the queue has no next/previous item.
            putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
            putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
        }

    fun decodeRestoredPositionMs(extras: Bundle): Long? =
        if (extras.getBoolean(EXTRA_HAS_RESTORED_POSITION, false)) {
            extras.getLong(EXTRA_RESTORED_POSITION_MS, 0L).takeIf { it > 0L }
        } else {
            null
        }

    fun decodeGeneration(extras: Bundle): Long = extras.getLong(EXTRA_GENERATION, 0L)

    fun decodeActiveStream(extras: Bundle): ActiveStreamInfo? {
        if (!extras.getBoolean(EXTRA_ACTIVE_PRESENT, false)) return null
        return ActiveStreamInfo(
            videoId = extras.getString(EXTRA_ACTIVE_VIDEO_ID),
            title = extras.getString(EXTRA_ACTIVE_TITLE),
            ext = extras.getString(EXTRA_ACTIVE_EXT),
            audioCodec = extras.getString(EXTRA_ACTIVE_ACODEC),
            audioBitrateKbps =
                if (extras.getBoolean(
                        EXTRA_ACTIVE_HAS_ABR,
                        false,
                    )
                ) {
                    extras.getDouble(EXTRA_ACTIVE_ABR)
                } else {
                    null
                },
            durationSeconds =
                if (extras.getBoolean(
                        EXTRA_ACTIVE_HAS_DURATION_S,
                        false,
                    )
                ) {
                    extras.getDouble(EXTRA_ACTIVE_DURATION_S)
                } else {
                    null
                },
            expiresAtEpochSeconds =
                if (extras.getBoolean(
                        EXTRA_ACTIVE_HAS_EXPIRES_AT,
                        false,
                    )
                ) {
                    extras.getLong(EXTRA_ACTIVE_EXPIRES_AT)
                } else {
                    null
                },
            mimeTypeHint = extras.getString(EXTRA_ACTIVE_MIME_HINT),
            headerCount = extras.getInt(EXTRA_ACTIVE_HEADER_COUNT, 0),
        )
    }

    fun decodeError(extras: Bundle): PlaybackError? {
        if (!extras.getBoolean(EXTRA_ERROR_PRESENT, false)) return null
        val kind =
            extras
                .getString(EXTRA_ERROR_KIND)
                ?.let { raw -> runCatching { PlaybackErrorKind.valueOf(raw) }.getOrNull() }
                ?: PlaybackErrorKind.UNEXPECTED_ERROR
        return PlaybackError(
            kind = kind,
            message = extras.getString(EXTRA_ERROR_MESSAGE) ?: "Playback error.",
            media3ErrorCode =
                if (extras.getBoolean(
                        EXTRA_ERROR_HAS_MEDIA3_CODE,
                        false,
                    )
                ) {
                    extras.getInt(EXTRA_ERROR_MEDIA3_CODE)
                } else {
                    null
                },
            media3ErrorCodeName = extras.getString(EXTRA_ERROR_MEDIA3_CODE_NAME),
            httpStatusCode =
                if (extras.getBoolean(
                        EXTRA_ERROR_HAS_HTTP_STATUS,
                        false,
                    )
                ) {
                    extras.getInt(EXTRA_ERROR_HTTP_STATUS)
                } else {
                    null
                },
            causeSummary = extras.getString(EXTRA_ERROR_CAUSE_SUMMARY),
        )
    }

    fun decodeQueueSnapshot(
        extras: Bundle,
        fallbackEntries: List<QueueEntry> = emptyList(),
    ): QueueSnapshot {
        val entries = decodeQueueEntries(extras, EXTRA_QUEUE_ENTRIES) ?: fallbackEntries
        val repeatMode =
            extras
                .getString(EXTRA_QUEUE_REPEAT)
                ?.let { raw -> runCatching { RepeatMode.valueOf(raw) }.getOrNull() }
                ?: RepeatMode.OFF
        val ctxType =
            extras
                .getString(EXTRA_QUEUE_CONTEXT_TYPE)
                ?.let { raw -> runCatching { PlaybackContextType.valueOf(raw) }.getOrNull() }
        val playbackContext =
            if (ctxType == null) {
                QueuePlaybackContext.EMPTY
            } else {
                val ctxId = extras.getString(EXTRA_QUEUE_CONTEXT_ID)?.takeIf { it.isNotBlank() } ?: "unspecified"
                QueuePlaybackContext(
                    type = ctxType,
                    contextId = ctxId,
                    initialSeedVideoId = extras.getString(EXTRA_QUEUE_CONTEXT_SEED),
                    usedSeedVideoIds = extras.getStringArrayList(EXTRA_QUEUE_CONTEXT_USED_SEEDS)?.toList().orEmpty(),
                    batchesRequested = extras.getInt(EXTRA_QUEUE_CONTEXT_BATCHES, 0),
                    recommendationsAdded = extras.getInt(EXTRA_QUEUE_CONTEXT_ADDED, 0),
                    provider = extras.getString(EXTRA_QUEUE_CONTEXT_PROVIDER) ?: QueuePlaybackContext.DEFAULT_PROVIDER,
                    region = extras.getString(EXTRA_QUEUE_CONTEXT_REGION) ?: QueuePlaybackContext.DEFAULT_REGION,
                    sourceId = extras.getString(EXTRA_QUEUE_CONTEXT_SOURCE_ID),
                )
            }
        return QueueSnapshot(
            entries = entries,
            currentIndex = extras.getInt(EXTRA_QUEUE_CURRENT_INDEX, -1),
            shuffleEnabled = extras.getBoolean(EXTRA_QUEUE_SHUFFLE, false),
            repeatMode = repeatMode,
            hasNext = extras.getBoolean(EXTRA_QUEUE_HAS_NEXT, false),
            hasPrevious = extras.getBoolean(EXTRA_QUEUE_HAS_PREV, false),
            isResolving = extras.getBoolean(EXTRA_QUEUE_IS_RESOLVING, false),
            resolvingQueueId = extras.getString(EXTRA_QUEUE_RESOLVING_ID),
            queueVersion = extras.getLong(EXTRA_QUEUE_VERSION, 0L),
            playbackContext = playbackContext,
        )
    }

    fun repeatModeToMedia3(mode: RepeatMode): Int =
        when (mode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        }

    fun media3ToRepeatMode(mode: Int): RepeatMode =
        when (mode) {
            Player.REPEAT_MODE_ONE -> RepeatMode.ONE
            Player.REPEAT_MODE_ALL -> RepeatMode.ALL
            else -> RepeatMode.OFF
        }
}
