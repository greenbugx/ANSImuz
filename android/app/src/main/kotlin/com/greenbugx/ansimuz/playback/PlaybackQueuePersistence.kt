package com.greenbugx.ansimuz.playback

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable persisted playback queue and session snapshot.
 *
 * Security invariants:
 * - Stores original provider source URLs only (e.g., YouTube watch URLs).
 * - Never stores temporary signed audio stream URLs, HTTP headers, cookies,
 *   authorization tokens, ExoPlayer instances, or active network state.
 * - [positionMs] is always bound strictly to [currentQueueId].
 */
data class PersistedPlaybackSnapshot(
    val schemaVersion: Int = SCHEMA_VERSION,
    val savedAtEpochMs: Long = System.currentTimeMillis(),
    val snapshotSeq: Long = 0L,
    val entries: List<QueueEntry> = emptyList(),
    val currentQueueId: String? = null,
    val positionMs: Long = 0L,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val shuffleEnabled: Boolean = false,
    val shuffleOrder: List<String> = emptyList(),
    val shuffleIndex: Int = -1,
    val lastPlaybackState: PlaybackState = PlaybackState.IDLE,
    val playbackContext: QueuePlaybackContext = QueuePlaybackContext.EMPTY,
) {
    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_PERSISTED_ENTRIES = 500
        const val MAX_SNAPSHOT_BYTES = 2 * 1024 * 1024 // 2 MiB
    }
}

/**
 * Lightweight primitive diagnostics for queue persistence verification and
 * benchmarking without retaining references to services or players.
 */
internal object PersistenceDiagnostics {
    val saveCount = AtomicInteger(0)
    val restoreCount = AtomicInteger(0)
    val corruptRecoverCount = AtomicInteger(0)
    val skippedStaleWrites = AtomicInteger(0)
    val lastSnapshotBytes = AtomicInteger(0)
    val lastSaveMs = AtomicLong(-1L)
    val lastRestoreMs = AtomicLong(-1L)

    fun resetForTest() {
        saveCount.set(0)
        restoreCount.set(0)
        corruptRecoverCount.set(0)
        skippedStaleWrites.set(0)
        lastSnapshotBytes.set(0)
        lastSaveMs.set(-1L)
        lastRestoreMs.set(-1L)
    }
}

/**
 * Persistence seam owned by [AnsimuzPlaybackService] so deterministic offline
 * tests can inspect writes, simulate corruption, or inject failures cleanly.
 */
internal interface QueuePersistenceStore {
    fun load(): PersistedPlaybackSnapshot?

    fun saveSync(snapshot: PersistedPlaybackSnapshot): Boolean

    fun clearSync(): Boolean
}

/**
 * Zero-dependency, API-24-compatible atomic JSON queue store stored inside
 * app-private storage (`filesDir/playback_state/queue_snapshot.json`).
 *
 * Why versioned atomic JSON:
 * - Zero new dependencies (uses Android's built-in `org.json`).
 * - App-private storage (`allowBackup="false"` in `AndroidManifest.xml`).
 * - Atomic writes via sibling `.tmp` file + `fd.sync()` + rename.
 * - Full schema validation and safe partial/full corruption recovery.
 * - Monotonic `snapshotSeq` check prevents older snapshots from overwriting
 *   newer ones.
 */
internal class AtomicJsonQueueStore(
    private val directory: File,
    private val fileName: String = DEFAULT_FILE_NAME,
) : QueuePersistenceStore {
    private val lock = Any()
    private var lastWrittenSeq: Long = -1L

    private val targetFile: File
        get() = File(directory, fileName)

    private val tempFile: File
        get() = File(directory, ".$fileName.tmp")

    private fun safeDelete(file: File) {
        try {
            if (file.exists()) {
                file.delete()
            }
        } catch (_: Exception) {
            // Best-effort cleanup only.
        }
    }

    override fun load(): PersistedPlaybackSnapshot? =
        synchronized(lock) {
            val startMs = SystemClock.elapsedRealtime()
            val file = targetFile
            if (!file.exists()) {
                PersistenceDiagnostics.lastRestoreMs.set((SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L))
                return null
            }

            val result =
                try {
                    val size = file.length()
                    if (size <= 0L || size > PersistedPlaybackSnapshot.MAX_SNAPSHOT_BYTES) {
                        throw IllegalArgumentException("Snapshot file size out of bounds ($size bytes).")
                    }
                    val raw = file.readText(Charsets.UTF_8)
                    decodeAndValidate(raw)
                } catch (e: Exception) {
                    Log.w(
                        TAG,
                        "Corrupt persisted queue snapshot recovered via reset " +
                            "(${e::class.java.simpleName}: ${e.message}).",
                    )
                    PersistenceDiagnostics.corruptRecoverCount.incrementAndGet()
                    safeDelete(file)
                    safeDelete(tempFile)
                    null
                }

            if (result != null && result.snapshotSeq > lastWrittenSeq) {
                lastWrittenSeq = result.snapshotSeq
            }
            PersistenceDiagnostics.restoreCount.incrementAndGet()
            PersistenceDiagnostics.lastRestoreMs.set((SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L))
            return result
        }

    override fun saveSync(snapshot: PersistedPlaybackSnapshot): Boolean =
        synchronized(lock) {
            if (snapshot.snapshotSeq < lastWrittenSeq) {
                PersistenceDiagnostics.skippedStaleWrites.incrementAndGet()
                return false
            }
            val startMs = SystemClock.elapsedRealtime()
            return try {
                val bounded = sanitizeForWrite(snapshot)
                val json = encode(bounded)
                val bytes = json.toByteArray(Charsets.UTF_8)
                if (bytes.size > PersistedPlaybackSnapshot.MAX_SNAPSHOT_BYTES) {
                    Log.w(TAG, "Refusing to persist oversized queue snapshot (${bytes.size} bytes).")
                    return false
                }

                if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
                    Log.w(TAG, "Could not create playback state directory.")
                    return false
                }

                val tmp = tempFile
                val target = targetFile
                FileOutputStream(tmp).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                    fos.fd.sync()
                }

                if (!tmp.renameTo(target)) {
                    // Fallback for older filesystems where renameTo does not replace an existing file.
                    val backup = File(directory, ".$fileName.bak")
                    safeDelete(backup)
                    val hadTarget = target.exists()
                    val backedUp = hadTarget && target.renameTo(backup)
                    if (tmp.renameTo(target)) {
                        if (backedUp) safeDelete(backup)
                    } else {
                        if (backedUp) backup.renameTo(target)
                        safeDelete(tmp)
                        Log.w(TAG, "Atomic rename failed for queue snapshot.")
                        return false
                    }
                }

                lastWrittenSeq = bounded.snapshotSeq
                PersistenceDiagnostics.saveCount.incrementAndGet()
                PersistenceDiagnostics.lastSnapshotBytes.set(bytes.size)
                PersistenceDiagnostics.lastSaveMs.set((SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L))
                true
            } catch (e: Exception) {
                safeDelete(tempFile)
                Log.w(TAG, "Failed to persist queue snapshot (${e::class.java.simpleName}).")
                false
            }
        }

    override fun clearSync(): Boolean =
        synchronized(lock) {
            val empty =
                PersistedPlaybackSnapshot(
                    schemaVersion = PersistedPlaybackSnapshot.SCHEMA_VERSION,
                    savedAtEpochMs = System.currentTimeMillis(),
                    snapshotSeq = (lastWrittenSeq + 1L).coerceAtLeast(1L),
                    entries = emptyList(),
                    currentQueueId = null,
                    positionMs = 0L,
                    repeatMode = RepeatMode.OFF,
                    shuffleEnabled = false,
                    shuffleOrder = emptyList(),
                    shuffleIndex = -1,
                    lastPlaybackState = PlaybackState.IDLE,
                )
            return saveSync(empty)
        }

    internal fun encode(snapshot: PersistedPlaybackSnapshot): String {
        val entriesArr = JSONArray()
        for (entry in snapshot.entries) {
            val obj =
                JSONObject()
                    .put("queueId", entry.queueId)
                    .put("sourceUrl", entry.sourceUrl)
            entry.mediaId?.takeIf { it.isNotBlank() }?.let { obj.put("mediaId", it) }
            entry.title?.takeIf { it.isNotBlank() }?.let { obj.put("title", it) }
            entry.artist?.takeIf { it.isNotBlank() }?.let { obj.put("artist", it) }
            entry.album?.takeIf { it.isNotBlank() }?.let { obj.put("album", it) }
            entry.durationMs?.takeIf { it > 0L }?.let { obj.put("durationMs", it) }
            entry.artworkUri?.takeIf { isValidArtworkUrl(it) }?.let { obj.put("artworkUri", it) }
            if (entry.origin != QueueEntryOrigin.DEFAULT) {
                obj.put("origin", entry.origin.name)
            }
            entriesArr.put(obj)
        }

        val shuffleArr = JSONArray()
        for (id in snapshot.shuffleOrder) {
            if (id.isNotBlank()) shuffleArr.put(id)
        }

        val root =
            JSONObject()
                .put("schemaVersion", PersistedPlaybackSnapshot.SCHEMA_VERSION)
                .put("savedAtEpochMs", snapshot.savedAtEpochMs)
                .put("snapshotSeq", snapshot.snapshotSeq)
                .put("repeatMode", snapshot.repeatMode.name)
                .put("shuffleEnabled", snapshot.shuffleEnabled)
                .put("shuffleIndex", snapshot.shuffleIndex)
                .put("shuffleOrder", shuffleArr)
                .put("positionMs", snapshot.positionMs.coerceAtLeast(0L))
                .put("lastPlaybackState", sanitizePlaybackStateForPersistence(snapshot.lastPlaybackState).name)
                .put("entries", entriesArr)
        if (!snapshot.currentQueueId.isNullOrBlank()) {
            root.put("currentQueueId", snapshot.currentQueueId)
        }
        val ctx = snapshot.playbackContext
        if (ctx != QueuePlaybackContext.EMPTY) {
            val ctxObj =
                JSONObject()
                    .put("type", ctx.type.name)
                    .put("contextId", ctx.contextId)
                    .put("batchesRequested", ctx.batchesRequested)
                    .put("recommendationsAdded", ctx.recommendationsAdded)
                    .put("provider", ctx.provider)
                    .put("region", ctx.region)
            ctx.initialSeedVideoId?.takeIf { it.isNotBlank() }?.let { ctxObj.put("initialSeedVideoId", it) }
            ctx.sourceId?.takeIf { it.isNotBlank() }?.let { ctxObj.put("sourceId", it) }
            if (ctx.usedSeedVideoIds.isNotEmpty()) {
                val seedsArr = JSONArray()
                for (seed in ctx.usedSeedVideoIds) {
                    if (seed.isNotBlank()) seedsArr.put(seed)
                }
                ctxObj.put("usedSeedVideoIds", seedsArr)
            }
            root.put("playbackContext", ctxObj)
        }
        return root.toString()
    }

    internal fun decodeAndValidate(rawJson: String): PersistedPlaybackSnapshot {
        val root = JSONObject(rawJson)
        val version = root.optInt("schemaVersion", -1)
        if (version != PersistedPlaybackSnapshot.SCHEMA_VERSION) {
            throw IllegalArgumentException("Unsupported queue schema version: $version")
        }
        val rawEntries =
            root.optJSONArray("entries")
                ?: throw IllegalArgumentException("Missing 'entries' array.")

        val entries = ArrayList<QueueEntry>(minOf(rawEntries.length(), PersistedPlaybackSnapshot.MAX_PERSISTED_ENTRIES))
        val seenIds = HashSet<String>(rawEntries.length())
        for (i in 0 until rawEntries.length()) {
            if (entries.size >= PersistedPlaybackSnapshot.MAX_PERSISTED_ENTRIES) break
            val obj = rawEntries.optJSONObject(i) ?: continue
            val queueId = obj.optString("queueId").trim()
            val sourceUrl = obj.optString("sourceUrl").trim()
            if (queueId.isEmpty() || queueId.length > MAX_ID_LENGTH) continue
            if (!seenIds.add(queueId)) continue
            if (!isSafeOriginalSourceUrl(sourceUrl)) continue

            val durationMs =
                if (obj.has("durationMs") && !obj.isNull("durationMs")) {
                    obj.optLong("durationMs", -1L).takeIf { it > 0L }
                } else {
                    null
                }
            val artworkUri = obj.optNullableString("artworkUri")?.takeIf { isValidArtworkUrl(it) }
            val origin =
                obj
                    .optNullableString("origin")
                    ?.let { raw -> runCatching { QueueEntryOrigin.valueOf(raw) }.getOrNull() }
                    ?: QueueEntryOrigin.DEFAULT

            entries.add(
                QueueEntry(
                    queueId = queueId,
                    sourceUrl = sourceUrl,
                    mediaId = obj.optNullableString("mediaId"),
                    title = obj.optNullableString("title"),
                    artist = obj.optNullableString("artist"),
                    album = obj.optNullableString("album"),
                    durationMs = durationMs,
                    artworkUri = artworkUri,
                    origin = origin,
                ),
            )
        }

        val validIdSet = entries.mapTo(HashSet(entries.size)) { it.queueId }
        val requestedCurrentId = root.optNullableString("currentQueueId")
        val resolvedCurrentId: String?
        val rawPosition = root.optLong("positionMs", 0L).coerceAtLeast(0L)
        val resolvedPosition: Long

        if (entries.isEmpty()) {
            resolvedCurrentId = null
            resolvedPosition = 0L
        } else if (requestedCurrentId != null && requestedCurrentId in validIdSet) {
            resolvedCurrentId = requestedCurrentId
            val maxDur = entries.firstOrNull { it.queueId == resolvedCurrentId }?.durationMs
            val isEndedOrNearEnd =
                root.optString("lastPlaybackState") == PlaybackState.ENDED.name ||
                    (maxDur != null && maxDur > 0L && rawPosition >= maxDur - 5_000L)
            resolvedPosition =
                when {
                    isEndedOrNearEnd -> 0L
                    maxDur != null && maxDur > 0L -> rawPosition.coerceAtMost(maxDur)
                    else -> rawPosition
                }
        } else {
            // Selected track was missing/invalid
            // do NOT reuse its position for a different track.
            resolvedCurrentId = entries.first().queueId
            resolvedPosition = 0L
        }

        val repeatMode =
            root
                .optString("repeatMode")
                .let { raw -> runCatching { RepeatMode.valueOf(raw) }.getOrNull() }
                ?: RepeatMode.OFF

        val shuffleEnabled = root.optBoolean("shuffleEnabled", false)
        val rawShuffle = root.optJSONArray("shuffleOrder")
        val shuffleOrder = mutableListOf<String>()
        if (shuffleEnabled && rawShuffle != null) {
            val seenShuffle = HashSet<String>(rawShuffle.length())
            for (i in 0 until rawShuffle.length()) {
                val id = rawShuffle.optString(i).trim()
                if (id in validIdSet && seenShuffle.add(id)) {
                    shuffleOrder.add(id)
                }
            }
        }
        val rawShuffleIdx = root.optInt("shuffleIndex", -1)
        val resolvedShuffleIdx =
            if (shuffleEnabled && entries.isNotEmpty() && shuffleOrder.size == entries.size) {
                val idxByCurrent = resolvedCurrentId?.let { shuffleOrder.indexOf(it) } ?: -1
                if (idxByCurrent >= 0) idxByCurrent else rawShuffleIdx.coerceIn(0, shuffleOrder.lastIndex)
            } else {
                -1
            }

        val lastState =
            root
                .optString("lastPlaybackState")
                .let { raw -> runCatching { PlaybackState.valueOf(raw) }.getOrNull() }
                ?.let(::sanitizePlaybackStateForPersistence)
                ?: PlaybackState.IDLE

        val ctxObj = root.optJSONObject("playbackContext")
        val playbackContext =
            if (ctxObj == null) {
                QueuePlaybackContext.EMPTY
            } else {
                val ctxType =
                    ctxObj
                        .optString("type")
                        .let { raw -> runCatching { PlaybackContextType.valueOf(raw) }.getOrNull() }
                        ?: PlaybackContextType.UNSPECIFIED
                val ctxId = ctxObj.optNullableString("contextId") ?: "unspecified"
                val usedSeeds = mutableListOf<String>()
                val rawSeeds = ctxObj.optJSONArray("usedSeedVideoIds")
                if (rawSeeds != null) {
                    for (i in 0 until rawSeeds.length()) {
                        val s = rawSeeds.optString(i).trim()
                        if (s.isNotEmpty() && usedSeeds.size < 50 && s !in usedSeeds) {
                            usedSeeds.add(s)
                        }
                    }
                }
                QueuePlaybackContext(
                    type = ctxType,
                    contextId = ctxId,
                    initialSeedVideoId = ctxObj.optNullableString("initialSeedVideoId"),
                    usedSeedVideoIds = usedSeeds,
                    batchesRequested = ctxObj.optInt("batchesRequested", 0).coerceAtLeast(0),
                    recommendationsAdded = ctxObj.optInt("recommendationsAdded", 0).coerceAtLeast(0),
                    provider = ctxObj.optNullableString("provider") ?: QueuePlaybackContext.DEFAULT_PROVIDER,
                    region = ctxObj.optNullableString("region") ?: QueuePlaybackContext.DEFAULT_REGION,
                    sourceId = ctxObj.optNullableString("sourceId"),
                )
            }

        return PersistedPlaybackSnapshot(
            schemaVersion = version,
            savedAtEpochMs = root.optLong("savedAtEpochMs", 0L).coerceAtLeast(0L),
            snapshotSeq = root.optLong("snapshotSeq", 0L).coerceAtLeast(0L),
            entries = entries,
            currentQueueId = resolvedCurrentId,
            positionMs = resolvedPosition,
            repeatMode = repeatMode,
            shuffleEnabled = shuffleEnabled,
            shuffleOrder = if (shuffleOrder.size == entries.size) shuffleOrder else emptyList(),
            shuffleIndex = resolvedShuffleIdx,
            lastPlaybackState = lastState,
            playbackContext = playbackContext,
        )
    }

    private fun sanitizeForWrite(snapshot: PersistedPlaybackSnapshot): PersistedPlaybackSnapshot {
        val seenIds = HashSet<String>()
        val safePool =
            ArrayList<QueueEntry>(minOf(snapshot.entries.size, PersistedPlaybackSnapshot.MAX_PERSISTED_ENTRIES))
        for (entry in snapshot.entries) {
            if (!seenIds.add(entry.queueId)) continue
            if (!isSafeOriginalSourceUrl(entry.sourceUrl)) continue
            safePool.add(entry)
        }
        // When capping oversized queues, keep a window around the current track so the
        // active entry and its resume position are never silently discarded.
        val safeEntries: List<QueueEntry> =
            if (safePool.size <= PersistedPlaybackSnapshot.MAX_PERSISTED_ENTRIES) {
                safePool
            } else {
                val currentIdx = safePool.indexOfFirst { it.queueId == snapshot.currentQueueId }.takeIf { it >= 0 } ?: 0
                val startIdx =
                    (currentIdx - PersistedPlaybackSnapshot.MAX_PERSISTED_ENTRIES / 2)
                        .coerceIn(0, safePool.size - PersistedPlaybackSnapshot.MAX_PERSISTED_ENTRIES)
                safePool.subList(startIdx, startIdx + PersistedPlaybackSnapshot.MAX_PERSISTED_ENTRIES).toList()
            }
        val validIds = safeEntries.mapTo(HashSet(safeEntries.size)) { it.queueId }
        val currentId = snapshot.currentQueueId?.takeIf { it in validIds }
        val pos = if (currentId == null) 0L else snapshot.positionMs.coerceAtLeast(0L)
        val shuffleOrder =
            if (snapshot.shuffleEnabled) {
                val seen = HashSet<String>()
                snapshot.shuffleOrder.filter { it in validIds && seen.add(it) }
            } else {
                emptyList()
            }
        return snapshot.copy(
            schemaVersion = PersistedPlaybackSnapshot.SCHEMA_VERSION,
            entries = safeEntries,
            currentQueueId = currentId,
            positionMs = pos,
            shuffleOrder = if (shuffleOrder.size == safeEntries.size) shuffleOrder else emptyList(),
            shuffleIndex =
                if (shuffleOrder.size == safeEntries.size && currentId != null) {
                    shuffleOrder.indexOf(currentId)
                } else {
                    -1
                },
            lastPlaybackState = sanitizePlaybackStateForPersistence(snapshot.lastPlaybackState),
        )
    }

    private fun sanitizePlaybackStateForPersistence(state: PlaybackState): PlaybackState =
        when (state) {
            PlaybackState.PLAYING,
            PlaybackState.BUFFERING,
            PlaybackState.READY,
            PlaybackState.PAUSED,
            -> PlaybackState.PAUSED
            PlaybackState.ENDED -> PlaybackState.ENDED
            PlaybackState.ERROR -> PlaybackState.ERROR
            PlaybackState.IDLE,
            PlaybackState.RELEASED,
            -> PlaybackState.IDLE
        }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotEmpty() }
    }

    companion object {
        const val STORAGE_DIR_NAME = "playback_state"
        const val DEFAULT_FILE_NAME = "queue_snapshot.json"
        private const val TAG = "AnsimuzQueueStore"
        private const val MAX_ID_LENGTH = 200

        private val SIGNED_URL_PARAMS =
            setOf(
                "expire",
                "expires",
                "signature",
                "sig",
                "lsig",
                "sparams",
                "mn",
                "ms",
                "token",
                "policy",
            )

        /**
         * Accepts only valid HTTP(S) provider source URLs and explicitly
         * rejects temporary signed CDN stream URLs so they can never be
         * persisted to disk.
         */
        internal fun isSafeOriginalSourceUrl(raw: String): Boolean {
            if (raw.isBlank() || raw.length > 2048) return false
            if (raw.any { it.code < 0x20 || it.code == 0x7F }) return false
            val parsed = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
            val scheme = parsed.scheme?.lowercase() ?: return false
            if (scheme != "https" && scheme != "http") return false
            val host = parsed.host?.lowercase() ?: return false
            if (host.contains("googlevideo.com") || host.contains("gvt1.com")) return false
            val paramNames = runCatching { parsed.queryParameterNames }.getOrNull().orEmpty()
            for (name in paramNames) {
                if (name.lowercase() in SIGNED_URL_PARAMS) return false
            }
            return true
        }

        private fun isValidArtworkUrl(raw: String): Boolean {
            if (raw.isBlank() || raw.length > 2048) return false
            val parsed = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
            return parsed.scheme?.equals("https", ignoreCase = true) == true && !parsed.host.isNullOrBlank()
        }
    }
}
