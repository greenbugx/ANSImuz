package com.greenbugx.ansimuz.playback

import androidx.compose.runtime.Immutable
import java.util.UUID

/**
 * Repeat modes supported by [PlaybackQueueManager] and [AnsimuzPlaybackService].
 */
enum class RepeatMode {
    OFF,
    ONE,
    ALL,
}

/**
 * Immutable queue entry representing a single playable source.
 *
 * Security and identity invariants:
 * - [queueId] uniquely identifies this entry inside a queue. Duplicate entries
 *   referencing the same [mediaId] or [sourceUrl] must have distinct [queueId]s.
 * - [sourceUrl] holds the original source URL (e.g., YouTube watch URL) used to
 *   resolve playback on demand — never a temporary signed stream URL.
 * - Never stores cookies, authorization values, or HTTP headers.
 */
@Immutable
data class QueueEntry(
    val queueId: String,
    val sourceUrl: String,
    val mediaId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val artworkUri: String? = null,
) {
    init {
        require(queueId.isNotBlank()) { "queueId must not be blank." }
        require(sourceUrl.isNotBlank()) { "sourceUrl must not be blank." }
    }

    override fun toString(): String =
        "QueueEntry(queueId=$queueId, mediaId=$mediaId, title=$title, artist=$artist, " +
            "album=$album, durationMs=$durationMs, hasArtwork=${artworkUri != null}, " +
            "sourceUrl=<redacted>)"

    companion object {
        /**
         * Creates a [QueueEntry] with a freshly generated unique [queueId].
         */
        fun create(
            sourceUrl: String,
            mediaId: String? = null,
            title: String? = null,
            artist: String? = null,
            album: String? = null,
            durationMs: Long? = null,
            artworkUri: String? = null,
        ): QueueEntry = QueueEntry(
            queueId = UUID.randomUUID().toString(),
            sourceUrl = sourceUrl,
            mediaId = mediaId,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            artworkUri = artworkUri,
        )
    }
}

/**
 * Immutable snapshot of the service-owned playback queue.
 *
 * Never contains signed stream URLs, cookies, or HTTP headers.
 */
@Immutable
data class QueueSnapshot(
    val entries: List<QueueEntry> = emptyList(),
    val currentIndex: Int = -1,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val isResolving: Boolean = false,
    val resolvingQueueId: String? = null,
    val queueVersion: Long = 0L,
) {
    val currentEntry: QueueEntry?
        get() = entries.getOrNull(currentIndex)
}

/**
 * Optional display metadata supplied by a [QueueEntry] so session metadata
 * reflects both queue info and resolved stream info without inventing fields.
 */
@Immutable
data class QueueTrackMetadata(
    val mediaId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val artworkUri: String? = null,
)
