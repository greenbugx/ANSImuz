package com.greenbugx.ansimuz.playback

import kotlin.random.Random

/**
 * Outcome of a [PlaybackQueueManager.previous] request.
 */
sealed interface PreviousOutcome {
    data object None : PreviousOutcome

    data class RestartCurrent(
        val entry: QueueEntry,
    ) : PreviousOutcome

    data class SkipTo(
        val entry: QueueEntry,
    ) : PreviousOutcome
}

/**
 * Outcome of removing an entry from [PlaybackQueueManager].
 */
data class RemoveQueueEntryResult(
    val removed: Boolean,
    val removedWasCurrent: Boolean = false,
    val nextEntry: QueueEntry? = null,
)

/**
 * Outcome of inserting recommendation entries into [PlaybackQueueManager].
 */
data class InsertRecommendationsResult(
    val applied: Boolean,
    val addedCount: Int = 0,
    val contextMatched: Boolean = true,
    val skippedReason: String? = null,
)

/**
 * Pure Kotlin, in-memory playback queue manager owned exclusively by
 * [AnsimuzPlaybackService] on its main Looper.
 *
 * Design rules:
 * - Stores original [QueueEntry] objects in their original order inside
 *   [entries]; enabling shuffle never mutates [entries].
 * - Tracks the active item by stable [QueueEntry.queueId] rather than index so
 *   inserts, removals, and moves never silently corrupt the current track.
 * - Shuffle uses Fisher-Yates anchored on the current entry at index 0 so the
 *   current track is preserved and never immediately replayed; when Repeat ALL
 *   wraps to a new shuffle cycle, the previous track is swapped away from
 *   index 0 when `entries.size > 1`.
 * - Entries added while shuffle is active are placed at a random index after
 *   `shuffleIndex` so they play in the remainder of the current cycle without
 *   disturbing already-played items.
 * - Always returns defensive immutable [QueueSnapshot] copies.
 *
 * Known limitations:
 * - In-memory only (not persisted across process death).
 * - Does not retain multi-cycle shuffle history and pressing Previous at the
 *   start of a shuffle cycle with [RepeatMode.ALL] wraps to the end of the
 *   current cycle.
 */
class PlaybackQueueManager(
    private val random: Random = Random.Default,
    val previousRestartThresholdMs: Long = DEFAULT_PREVIOUS_RESTART_THRESHOLD_MS,
) {
    private val entries = mutableListOf<QueueEntry>()
    private val shuffleOrder = mutableListOf<String>()

    private var currentQueueId: String? = null
    private var shuffleIndex: Int = -1
    private var shuffleEnabled: Boolean = false
    private var repeatMode: RepeatMode = RepeatMode.OFF
    private var isResolving: Boolean = false
    private var resolvingQueueId: String? = null
    private var queueVersion: Long = 0L
    private var playbackContext: QueuePlaybackContext = QueuePlaybackContext.EMPTY

    /**
     * Returns an immutable snapshot of the current queue state.
     */
    fun snapshot(): QueueSnapshot {
        val currentIdx = currentIndex()
        return QueueSnapshot(
            entries = entries.toList(),
            currentIndex = currentIdx,
            shuffleEnabled = shuffleEnabled,
            repeatMode = repeatMode,
            hasNext = hasNext(),
            hasPrevious = hasPrevious(),
            isResolving = isResolving,
            resolvingQueueId = resolvingQueueId,
            queueVersion = queueVersion,
            playbackContext = playbackContext,
        )
    }

    fun playbackContext(): QueuePlaybackContext = playbackContext

    fun size(): Int = entries.size

    fun currentIndex(): Int {
        val id = currentQueueId ?: return -1
        return entries.indexOfFirst { it.queueId == id }
    }

    fun currentEntry(): QueueEntry? {
        val idx = currentIndex()
        return if (idx >= 0) entries[idx] else null
    }

    fun repeatMode(): RepeatMode = repeatMode

    fun shuffleEnabled(): Boolean = shuffleEnabled

    /**
     * Returns a defensive copy of the active shuffle cycle (`queueId`s).
     */
    fun shuffleOrderSnapshot(): List<String> = shuffleOrder.toList()

    /**
     * Returns the current cursor index within [shuffleOrderSnapshot], or `-1`.
     */
    fun shuffleIndexSnapshot(): Int = shuffleIndex

    /**
     * Atomically restores persisted queue state while preserving exact entry
     * ordering, legitimate duplicates, unique `queueId` invariants, repeat mode,
     * and shuffle configuration/cycle. Rejects malformed/duplicate IDs safely.
     */
    fun restoreState(
        restoredEntries: List<QueueEntry>,
        restoredCurrentQueueId: String?,
        restoredRepeatMode: RepeatMode,
        restoredShuffleEnabled: Boolean,
        restoredShuffleOrder: List<String> = emptyList(),
        restoredShuffleIndex: Int = -1,
        restoredPlaybackContext: QueuePlaybackContext = QueuePlaybackContext.EMPTY,
    ): Boolean {
        if (hasDuplicateQueueIds(restoredEntries)) return false

        entries.clear()
        entries.addAll(restoredEntries)
        repeatMode = restoredRepeatMode
        shuffleEnabled = restoredShuffleEnabled
        isResolving = false
        resolvingQueueId = null
        playbackContext =
            if (restoredEntries.any { isLocalUri(it.sourceUrl) } &&
                restoredPlaybackContext.isRecommendationEligible
            ) {
                restoredPlaybackContext.copy(type = PlaybackContextType.LOCAL_MUSIC)
            } else {
                restoredPlaybackContext
            }

        val validIds = entries.mapTo(HashSet(entries.size)) { it.queueId }
        currentQueueId =
            when {
                entries.isEmpty() -> null
                restoredCurrentQueueId != null && restoredCurrentQueueId in validIds -> restoredCurrentQueueId
                else -> entries.first().queueId
            }

        if (shuffleEnabled && entries.isNotEmpty()) {
            val cleanShuffle = restoredShuffleOrder.filter { it in validIds }
            val hasFullValidCycle = cleanShuffle.size == entries.size && cleanShuffle.toSet().size == entries.size
            if (hasFullValidCycle) {
                shuffleOrder.clear()
                shuffleOrder.addAll(cleanShuffle)
                val idxOfCurrent = currentQueueId?.let { shuffleOrder.indexOf(it) } ?: -1
                shuffleIndex =
                    if (idxOfCurrent >= 0) {
                        idxOfCurrent
                    } else {
                        restoredShuffleIndex.coerceIn(0, shuffleOrder.lastIndex)
                    }
            } else {
                rebuildShuffleOrder(anchorQueueId = currentQueueId, avoidFirst = null)
            }
        } else {
            shuffleOrder.clear()
            shuffleIndex = -1
        }
        queueVersion += 1L
        return true
    }

    fun hasNext(): Boolean {
        val activeSize = activeSize()
        if (activeSize == 0) return false
        val activeIdx = activeIndex()
        if (activeIdx < 0) return false
        return activeIdx < activeSize - 1 || repeatMode == RepeatMode.ALL
    }

    fun hasPrevious(): Boolean {
        val activeSize = activeSize()
        if (activeSize == 0) return false
        val activeIdx = activeIndex()
        if (activeIdx < 0) return false
        return activeIdx > 0 || repeatMode == RepeatMode.ALL
    }

    /**
     * Replaces the entire queue. Returns `false` safely if [startIndex] is
     * invalid for a non-empty list or if [newEntries] contains duplicate
     * [QueueEntry.queueId] values.
     */
    fun replaceQueue(
        newEntries: List<QueueEntry>,
        startIndex: Int = 0,
        newContext: QueuePlaybackContext = QueuePlaybackContext.EMPTY,
    ): Boolean {
        if (hasDuplicateQueueIds(newEntries)) return false
        if (newEntries.isNotEmpty() && startIndex !in newEntries.indices) return false

        entries.clear()
        entries.addAll(newEntries)
        currentQueueId = if (entries.isNotEmpty()) entries[startIndex].queueId else null
        isResolving = false
        resolvingQueueId = null
        playbackContext =
            if (newEntries.any { isLocalUri(it.sourceUrl) } && newContext.isRecommendationEligible) {
                newContext.copy(type = PlaybackContextType.LOCAL_MUSIC)
            } else {
                newContext
            }

        if (shuffleEnabled) {
            rebuildShuffleOrder(anchorQueueId = currentQueueId, avoidFirst = null)
        } else {
            shuffleOrder.clear()
            shuffleIndex = -1
        }
        queueVersion += 1L
        return true
    }

    /**
     * Appends one entry to the end of the queue. Rejects duplicate `queueId`.
     */
    fun addEntry(
        entry: QueueEntry,
        contextHint: QueuePlaybackContext? = null,
    ): Boolean = addEntries(listOf(entry), contextHint)

    /**
     * Appends multiple entries to the end of the queue. Atomic: rejects all if
     * any `queueId` duplicates an existing entry or another item in [newEntries].
     */
    fun addEntries(
        newEntries: List<QueueEntry>,
        contextHint: QueuePlaybackContext? = null,
    ): Boolean {
        if (newEntries.isEmpty()) return true
        val existingIds = entries.mapTo(HashSet()) { it.queueId }
        for (entry in newEntries) {
            if (!existingIds.add(entry.queueId)) return false
        }
        val wasEmpty = entries.isEmpty()
        entries.addAll(newEntries)
        if (wasEmpty) {
            currentQueueId = entries.first().queueId
        }
        updateContextOnMutation(wasEmpty = wasEmpty, addedEntries = newEntries, contextHint = contextHint)
        if (shuffleEnabled) {
            for (entry in newEntries) {
                insertIntoShuffleOrder(entry.queueId, anchorIfEmpty = wasEmpty && entry.queueId == currentQueueId)
            }
        }
        queueVersion += 1L
        return true
    }

    /**
     * Inserts an entry at [index] (`0..size`). Rejects invalid index or duplicate `queueId`.
     */
    fun insertEntry(
        index: Int,
        entry: QueueEntry,
        contextHint: QueuePlaybackContext? = null,
    ): Boolean {
        if (index !in 0..entries.size) return false
        if (entries.any { it.queueId == entry.queueId }) return false

        val wasEmpty = entries.isEmpty()
        entries.add(index, entry)
        if (wasEmpty) {
            currentQueueId = entry.queueId
        }
        updateContextOnMutation(wasEmpty = wasEmpty, addedEntries = listOf(entry), contextHint = contextHint)
        if (shuffleEnabled) {
            insertIntoShuffleOrder(entry.queueId, anchorIfEmpty = wasEmpty)
        }
        queueVersion += 1L
        return true
    }

    /**
     * Removes the entry identified by [queueId]. Preserves current-entry
     * identity when a non-current entry is removed; selects the adjacent entry
     * (or `null` when empty) when the current entry is removed.
     */
    fun removeEntry(queueId: String): RemoveQueueEntryResult {
        val linearIndex = entries.indexOfFirst { it.queueId == queueId }
        if (linearIndex < 0) return RemoveQueueEntryResult(removed = false)

        val wasCurrent = queueId == currentQueueId
        val oldShuffleIdx = if (shuffleEnabled) shuffleOrder.indexOf(queueId) else -1

        entries.removeAt(linearIndex)

        if (shuffleEnabled) {
            if (oldShuffleIdx >= 0) {
                shuffleOrder.removeAt(oldShuffleIdx)
            }
            when {
                shuffleOrder.isEmpty() -> {
                    shuffleIndex = -1
                    currentQueueId = null
                }
                wasCurrent -> {
                    val nextShuffleIdx = oldShuffleIdx.coerceIn(0, shuffleOrder.lastIndex)
                    shuffleIndex = nextShuffleIdx
                    currentQueueId = shuffleOrder[nextShuffleIdx]
                }
                oldShuffleIdx in 0 until shuffleIndex -> {
                    shuffleIndex -= 1
                }
            }
        } else {
            when {
                entries.isEmpty() -> {
                    currentQueueId = null
                }
                wasCurrent -> {
                    val nextLinearIdx = linearIndex.coerceIn(0, entries.lastIndex)
                    currentQueueId = entries[nextLinearIdx].queueId
                }
            }
        }

        if (wasCurrent && resolvingQueueId == queueId) {
            isResolving = false
            resolvingQueueId = null
        }

        queueVersion += 1L
        return RemoveQueueEntryResult(
            removed = true,
            removedWasCurrent = wasCurrent,
            nextEntry = if (wasCurrent) currentEntry() else null,
        )
    }

    /**
     * Removes the entry at [index]. Rejects invalid indexes safely.
     */
    fun removeAt(index: Int): RemoveQueueEntryResult {
        val entry = entries.getOrNull(index) ?: return RemoveQueueEntryResult(removed = false)
        return removeEntry(entry.queueId)
    }

    /**
     * Moves the entry at [fromIndex] to [toIndex] in original queue order while
     * preserving [currentEntry] identity and the active shuffle cycle.
     */
    fun moveEntry(
        fromIndex: Int,
        toIndex: Int,
    ): Boolean {
        if (fromIndex !in entries.indices || toIndex !in entries.indices) return false
        if (fromIndex == toIndex) return true
        val item = entries.removeAt(fromIndex)
        entries.add(toIndex, item)
        queueVersion += 1L
        return true
    }

    /**
     * Clears the queue completely and resets active selection/resolution state.
     */
    fun clear() {
        entries.clear()
        shuffleOrder.clear()
        currentQueueId = null
        shuffleIndex = -1
        isResolving = false
        resolvingQueueId = null
        playbackContext = QueuePlaybackContext.EMPTY
        queueVersion += 1L
    }

    /**
     * Selects the entry with [queueId]. Returns `null` if not found.
     */
    fun skipTo(queueId: String): QueueEntry? {
        val entry = entries.firstOrNull { it.queueId == queueId } ?: return null
        currentQueueId = queueId
        if (shuffleEnabled) {
            val idx = shuffleOrder.indexOf(queueId)
            if (idx >= 0) {
                shuffleIndex = idx
            } else {
                rebuildShuffleOrder(anchorQueueId = queueId, avoidFirst = null)
            }
        }
        queueVersion += 1L
        return entry
    }

    /**
     * Selects the entry at [index] in original queue order. Returns `null` if invalid.
     */
    fun skipToIndex(index: Int): QueueEntry? {
        val entry = entries.getOrNull(index) ?: return null
        return skipTo(entry.queueId)
    }

    /**
     * Advances to the next entry according to shuffle and repeat mode.
     *
     * For manual Next presses, call with `forAutoAdvance = false` so the user
     * can still step past the current track even when [RepeatMode.ONE] is set.
     * For end-of-track automatic advancement, call with `forAutoAdvance = true`.
     */
    fun next(forAutoAdvance: Boolean = false): QueueEntry? {
        if (entries.isEmpty()) return null
        if (forAutoAdvance && repeatMode == RepeatMode.ONE) {
            return currentEntry()
        }

        if (shuffleEnabled) {
            if (shuffleOrder.size != entries.size) {
                rebuildShuffleOrder(anchorQueueId = currentQueueId, avoidFirst = null)
            }
            val nextShuffleIdx = shuffleIndex + 1
            return when {
                nextShuffleIdx < shuffleOrder.size -> {
                    shuffleIndex = nextShuffleIdx
                    currentQueueId = shuffleOrder[shuffleIndex]
                    queueVersion += 1L
                    currentEntry()
                }
                repeatMode == RepeatMode.ALL -> {
                    val previousId = currentQueueId
                    rebuildShuffleOrder(anchorQueueId = null, avoidFirst = previousId)
                    shuffleIndex = 0
                    currentQueueId = shuffleOrder[0]
                    queueVersion += 1L
                    currentEntry()
                }
                else -> null
            }
        }

        val currentIdx = currentIndex()
        if (currentIdx < 0) return null
        val nextIdx = currentIdx + 1
        return when {
            nextIdx < entries.size -> {
                currentQueueId = entries[nextIdx].queueId
                queueVersion += 1L
                entries[nextIdx]
            }
            repeatMode == RepeatMode.ALL -> {
                currentQueueId = entries[0].queueId
                queueVersion += 1L
                entries[0]
            }
            else -> null
        }
    }

    /**
     * Pure read-only lookahead returning the next track without mutating queue state.
     */
    fun peekNext(): QueueEntry? = if (repeatMode == RepeatMode.ONE) currentEntry() else peekUpcoming(1).firstOrNull()

    /**
     * Pure read-only lookahead returning up to [maxCount] distinct upcoming
     * entries in active playback order (respecting shuffle and repeat mode).
     * Returns empty under [RepeatMode.ONE] since the active entry replays.
     */
    fun peekUpcoming(maxCount: Int): List<QueueEntry> {
        if (maxCount <= 0 || entries.size <= 1) return emptyList()
        if (repeatMode == RepeatMode.ONE) return emptyList()
        val currentId = currentQueueId ?: return emptyList()
        val cap = minOf(maxCount, entries.size - 1)
        val result = ArrayList<QueueEntry>(cap)
        val seenIds = HashSet<String>(cap + 1).apply { add(currentId) }

        if (shuffleEnabled) {
            if (shuffleOrder.isEmpty() || shuffleIndex < 0) return emptyList()
            var idx = shuffleIndex + 1
            var steps = 0
            while (result.size < cap && steps < shuffleOrder.size) {
                if (idx >= shuffleOrder.size) {
                    if (repeatMode == RepeatMode.ALL) {
                        idx = 0
                    } else {
                        break
                    }
                }
                val id = shuffleOrder[idx]
                if (seenIds.add(id)) {
                    entries.firstOrNull { it.queueId == id }?.let { result.add(it) }
                }
                idx += 1
                steps += 1
            }
            return result
        }

        val currentIdx = currentIndex()
        if (currentIdx < 0) return emptyList()
        var idx = currentIdx + 1
        var steps = 0
        while (result.size < cap && steps < entries.size) {
            if (idx >= entries.size) {
                if (repeatMode == RepeatMode.ALL) {
                    idx = 0
                } else {
                    break
                }
            }
            val entry = entries[idx]
            if (seenIds.add(entry.queueId)) {
                result.add(entry)
            }
            idx += 1
            steps += 1
        }
        return result
    }

    /**
     * Counts playable upcoming entries relevant to recommendation replenishment:
     * - Under [PlaybackContextType.SEARCH_PLAYBACK], counts upcoming priority
     *   entries (`RECOMMENDATION`, `MANUAL`, `DEFAULT`) excluding trailing unplayed
     *   `SEARCH_RESULT` items so recommendation autoplay stays ahead of leftover
     *   search results.
     * - Under [PlaybackContextType.STANDALONE_SONG] and
     *   [PlaybackContextType.MANUAL_QUEUE], counts all playable upcoming entries.
     * - Returns `0` when ineligible or repeating (`ONE` / `ALL`) so callers can
     *   check [playbackContext] and [repeatMode] explicitly.
     */
    fun playableUpcomingForAutoplay(): Int {
        if (!playbackContext.isRecommendationEligible || repeatMode != RepeatMode.OFF) return 0
        val currentId = currentQueueId ?: return 0
        val upcoming: List<QueueEntry> =
            if (shuffleEnabled) {
                if (shuffleOrder.isEmpty() || shuffleIndex < 0) return 0
                val map = entries.associateBy { it.queueId }
                val result = ArrayList<QueueEntry>()
                for (i in (shuffleIndex + 1) until shuffleOrder.size) {
                    val id = shuffleOrder[i]
                    if (id != currentId) {
                        map[id]?.let { result.add(it) }
                    }
                }
                result
            } else {
                val currentIdx = currentIndex()
                if (currentIdx < 0 || currentIdx >= entries.lastIndex) return 0
                entries.subList(currentIdx + 1, entries.size)
            }
        return if (playbackContext.type == PlaybackContextType.SEARCH_PLAYBACK) {
            upcoming.count { it.sourceUrl.isNotBlank() && it.origin != QueueEntryOrigin.SEARCH_RESULT }
        } else {
            upcoming.count { it.sourceUrl.isNotBlank() }
        }
    }

    /**
     * Atomically inserts [recommendations] into an eligible queue session if and
     * only if [expectedContextId] matches the active [playbackContext], preserving
     * currently playing state, manual entries, and trailing search results.
     */
    fun insertRecommendations(
        expectedContextId: String,
        recommendations: List<QueueEntry>,
        usedSeedVideoId: String? = null,
    ): InsertRecommendationsResult {
        if (playbackContext.contextId != expectedContextId) {
            return InsertRecommendationsResult(
                applied = false,
                contextMatched = false,
                skippedReason = "context_id_mismatch",
            )
        }
        if (!playbackContext.isRecommendationEligible) {
            return InsertRecommendationsResult(
                applied = false,
                contextMatched = true,
                skippedReason = "context_ineligible",
            )
        }
        if (repeatMode != RepeatMode.OFF) {
            return InsertRecommendationsResult(
                applied = false,
                contextMatched = true,
                skippedReason = "repeat_mode_active",
            )
        }
        val currentIdx = currentIndex()
        if (entries.isEmpty() || currentIdx < 0) {
            return InsertRecommendationsResult(
                applied = false,
                contextMatched = true,
                skippedReason = "empty_queue",
            )
        }

        val existingQueueIds = entries.mapTo(HashSet(entries.size)) { it.queueId }
        val existingMediaIds =
            entries.mapNotNullTo(HashSet(entries.size)) {
                it.mediaId?.trim()?.takeIf(String::isNotEmpty)
            }
        val existingSignatures = entries.mapNotNullTo(HashSet(entries.size)) { signatureKey(it) }

        val accepted = ArrayList<QueueEntry>(recommendations.size)
        for (raw in recommendations) {
            if (isLocalUri(raw.sourceUrl)) continue
            val normalizedEntry =
                if (raw.origin == QueueEntryOrigin.RECOMMENDATION) {
                    raw
                } else {
                    raw.copy(origin = QueueEntryOrigin.RECOMMENDATION)
                }
            if (!existingQueueIds.add(normalizedEntry.queueId)) continue
            val cleanMediaId = normalizedEntry.mediaId?.trim()?.takeIf(String::isNotEmpty)
            if (cleanMediaId != null && !existingMediaIds.add(cleanMediaId)) continue
            val sig = signatureKey(normalizedEntry)
            if (sig != null && !existingSignatures.add(sig)) continue
            accepted.add(normalizedEntry)
        }

        playbackContext =
            playbackContext.withAddedRecommendations(
                seedVideoId = usedSeedVideoId,
                addedCount = accepted.size,
            )

        if (accepted.isEmpty()) {
            return InsertRecommendationsResult(
                applied = false,
                addedCount = 0,
                contextMatched = true,
                skippedReason = "all_filtered_as_duplicates",
            )
        }

        val insertionIndex =
            if (playbackContext.type == PlaybackContextType.SEARCH_PLAYBACK) {
                var firstSearchAfterCurrent = -1
                for (i in (currentIdx + 1) until entries.size) {
                    if (entries[i].origin == QueueEntryOrigin.SEARCH_RESULT) {
                        firstSearchAfterCurrent = i
                        break
                    }
                }
                if (firstSearchAfterCurrent >= 0) firstSearchAfterCurrent else entries.size
            } else {
                entries.size
            }

        entries.addAll(insertionIndex, accepted)

        if (shuffleEnabled) {
            if (playbackContext.type == PlaybackContextType.SEARCH_PLAYBACK) {
                val entryById = entries.associateBy { it.queueId }
                var shuffleInsertIdx = shuffleOrder.size
                for (i in (shuffleIndex + 1).coerceAtLeast(0) until shuffleOrder.size) {
                    if (entryById[shuffleOrder[i]]?.origin == QueueEntryOrigin.SEARCH_RESULT) {
                        shuffleInsertIdx = i
                        break
                    }
                }
                for (offset in accepted.indices) {
                    shuffleOrder.add(shuffleInsertIdx + offset, accepted[offset].queueId)
                }
            } else {
                for (item in accepted) {
                    insertIntoShuffleOrder(item.queueId, anchorIfEmpty = false)
                }
            }
        }

        queueVersion += 1L
        return InsertRecommendationsResult(
            applied = true,
            addedCount = accepted.size,
            contextMatched = true,
        )
    }

    /**
     * Evaluates previous navigation using [previousRestartThresholdMs].
     *
     * If [currentPositionMs] exceeds [previousRestartThresholdMs], returns
     * [PreviousOutcome.RestartCurrent]. Otherwise steps to the previous entry
     * (wrapping under [RepeatMode.ALL]), or returns [PreviousOutcome.None].
     */
    fun previous(currentPositionMs: Long): PreviousOutcome {
        val current = currentEntry() ?: return PreviousOutcome.None
        if (currentPositionMs > previousRestartThresholdMs) {
            return PreviousOutcome.RestartCurrent(current)
        }

        if (shuffleEnabled) {
            if (shuffleOrder.size != entries.size) {
                rebuildShuffleOrder(anchorQueueId = currentQueueId, avoidFirst = null)
            }
            val prevShuffleIdx = shuffleIndex - 1
            return when {
                prevShuffleIdx >= 0 -> {
                    shuffleIndex = prevShuffleIdx
                    currentQueueId = shuffleOrder[shuffleIndex]
                    queueVersion += 1L
                    PreviousOutcome.SkipTo(currentEntry()!!)
                }
                repeatMode == RepeatMode.ALL -> {
                    shuffleIndex = shuffleOrder.lastIndex
                    currentQueueId = shuffleOrder[shuffleIndex]
                    queueVersion += 1L
                    PreviousOutcome.SkipTo(currentEntry()!!)
                }
                else -> PreviousOutcome.RestartCurrent(current)
            }
        }

        val currentIdx = currentIndex()
        val prevIdx = currentIdx - 1
        return when {
            prevIdx >= 0 -> {
                currentQueueId = entries[prevIdx].queueId
                queueVersion += 1L
                PreviousOutcome.SkipTo(entries[prevIdx])
            }
            repeatMode == RepeatMode.ALL -> {
                currentQueueId = entries.last().queueId
                queueVersion += 1L
                PreviousOutcome.SkipTo(entries.last())
            }
            else -> PreviousOutcome.RestartCurrent(current)
        }
    }

    /**
     * Toggles shuffle while preserving [currentEntry] and original [entries] order.
     */
    fun setShuffleEnabled(enabled: Boolean) {
        if (shuffleEnabled == enabled) return
        shuffleEnabled = enabled
        if (enabled) {
            rebuildShuffleOrder(anchorQueueId = currentQueueId, avoidFirst = null)
        } else {
            shuffleOrder.clear()
            shuffleIndex = -1
        }
        queueVersion += 1L
    }

    /**
     * Updates the active [RepeatMode].
     */
    fun setRepeatMode(mode: RepeatMode) {
        if (repeatMode == mode) return
        repeatMode = mode
        queueVersion += 1L
    }

    /**
     * Updates on-demand stream resolution status for the queue snapshot.
     */
    fun setResolving(queueId: String?) {
        val nextResolving = queueId != null
        if (isResolving == nextResolving && resolvingQueueId == queueId) return
        isResolving = nextResolving
        resolvingQueueId = queueId
        queueVersion += 1L
    }

    private fun activeSize(): Int = if (shuffleEnabled) shuffleOrder.size else entries.size

    private fun activeIndex(): Int = if (shuffleEnabled) shuffleIndex else currentIndex()

    private fun updateContextOnMutation(
        wasEmpty: Boolean,
        addedEntries: List<QueueEntry>,
        contextHint: QueuePlaybackContext?,
    ) {
        if (addedEntries.isEmpty()) return
        val hasLocalMedia = addedEntries.any { isLocalUri(it.sourceUrl) }
        val effectiveHint =
            when {
                hasLocalMedia ->
                    contextHint?.copy(type = PlaybackContextType.LOCAL_MUSIC)
                        ?: QueuePlaybackContext.create(PlaybackContextType.LOCAL_MUSIC)
                else -> contextHint
            }
        if (wasEmpty) {
            playbackContext =
                when {
                    effectiveHint != null -> effectiveHint
                    addedEntries.any { it.origin == QueueEntryOrigin.COLLECTION } ->
                        QueuePlaybackContext.create(PlaybackContextType.LIBRARY_COLLECTION)
                    else -> QueuePlaybackContext.EMPTY
                }
            return
        }
        if (playbackContext.isProtectedCollection) return
        if (effectiveHint != null && effectiveHint.isProtectedCollection) {
            playbackContext = effectiveHint
        } else if (addedEntries.any { it.origin == QueueEntryOrigin.COLLECTION }) {
            playbackContext = QueuePlaybackContext.create(PlaybackContextType.LIBRARY_COLLECTION)
        }
    }

    private fun isLocalUri(sourceUrl: String): Boolean {
        val trimmed = sourceUrl.trim().lowercase()
        return trimmed.startsWith("file:") ||
            trimmed.startsWith("content:") ||
            trimmed.startsWith("/")
    }

    private fun signatureKey(entry: QueueEntry): String? {
        val title = normalizeSignaturePart(entry.title)
        if (title.isEmpty()) return null
        val artist = normalizeSignaturePart(entry.artist)
        return "$title|$artist"
    }

    private fun normalizeSignaturePart(value: String?): String =
        value
            ?.lowercase()
            ?.replace(
                Regex("\\s*\\((feat\\.?|ft\\.?|with|official|audio|video|remaster).*?\\)", RegexOption.IGNORE_CASE),
                "",
            )?.replace(Regex("\\s*\\[.*?\\]"), "")
            ?.replace(Regex("[^a-z0-9 ]+"), " ")
            ?.trim()
            ?.replace(Regex("\\s+"), " ")
            .orEmpty()

    private fun hasDuplicateQueueIds(list: List<QueueEntry>): Boolean {
        val seen = HashSet<String>(list.size)
        for (entry in list) {
            if (!seen.add(entry.queueId)) return true
        }
        return false
    }

    private fun rebuildShuffleOrder(
        anchorQueueId: String?,
        avoidFirst: String?,
    ) {
        shuffleOrder.clear()
        if (entries.isEmpty()) {
            shuffleIndex = -1
            return
        }
        val pool = entries.mapTo(mutableListOf()) { it.queueId }
        if (anchorQueueId != null && pool.remove(anchorQueueId)) {
            fisherYatesShuffle(pool)
            shuffleOrder.add(anchorQueueId)
            shuffleOrder.addAll(pool)
            shuffleIndex = 0
        } else {
            fisherYatesShuffle(pool)
            if (avoidFirst != null && pool.size > 1 && pool[0] == avoidFirst) {
                val swapIdx = 1 + random.nextInt(pool.size - 1)
                val tmp = pool[0]
                pool[0] = pool[swapIdx]
                pool[swapIdx] = tmp
            }
            shuffleOrder.addAll(pool)
            val currentIdx = currentQueueId?.let { shuffleOrder.indexOf(it) } ?: -1
            shuffleIndex = if (currentIdx >= 0) currentIdx else 0
        }
    }

    private fun insertIntoShuffleOrder(
        queueId: String,
        anchorIfEmpty: Boolean,
    ) {
        if (anchorIfEmpty || shuffleOrder.isEmpty()) {
            shuffleOrder.add(queueId)
            shuffleIndex = shuffleOrder.indexOf(currentQueueId).coerceAtLeast(0)
            return
        }
        val start = (shuffleIndex + 1).coerceIn(0, shuffleOrder.size)
        val range = shuffleOrder.size - start + 1
        val targetPos = start + if (range > 1) random.nextInt(range) else 0
        shuffleOrder.add(targetPos, queueId)
    }

    private fun fisherYatesShuffle(list: MutableList<String>) {
        for (i in list.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            if (i != j) {
                val tmp = list[i]
                list[i] = list[j]
                list[j] = tmp
            }
        }
    }

    companion object {
        const val DEFAULT_PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
    }
}
