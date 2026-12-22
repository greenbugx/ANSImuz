package com.greenbugx.ansimuz.playback

import kotlin.random.Random

/**
 * Outcome of a [PlaybackQueueManager.previous] request.
 */
sealed interface PreviousOutcome {
    data object None : PreviousOutcome
    data class RestartCurrent(val entry: QueueEntry) : PreviousOutcome
    data class SkipTo(val entry: QueueEntry) : PreviousOutcome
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
 * - Does not retain multi-cycle shuffle history; pressing Previous at the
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
        )
    }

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
    ): Boolean {
        if (hasDuplicateQueueIds(restoredEntries)) return false

        entries.clear()
        entries.addAll(restoredEntries)
        repeatMode = restoredRepeatMode
        shuffleEnabled = restoredShuffleEnabled
        isResolving = false
        resolvingQueueId = null

        val validIds = entries.mapTo(HashSet(entries.size)) { it.queueId }
        currentQueueId = when {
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
                shuffleIndex = if (idxOfCurrent >= 0) {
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
    fun replaceQueue(newEntries: List<QueueEntry>, startIndex: Int = 0): Boolean {
        if (hasDuplicateQueueIds(newEntries)) return false
        if (newEntries.isNotEmpty() && startIndex !in newEntries.indices) return false

        entries.clear()
        entries.addAll(newEntries)
        currentQueueId = if (entries.isNotEmpty()) entries[startIndex].queueId else null
        isResolving = false
        resolvingQueueId = null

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
    fun addEntry(entry: QueueEntry): Boolean = addEntries(listOf(entry))

    /**
     * Appends multiple entries to the end of the queue. Atomic: rejects all if
     * any `queueId` duplicates an existing entry or another item in [newEntries].
     */
    fun addEntries(newEntries: List<QueueEntry>): Boolean {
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
    fun insertEntry(index: Int, entry: QueueEntry): Boolean {
        if (index !in 0..entries.size) return false
        if (entries.any { it.queueId == entry.queueId }) return false

        val wasEmpty = entries.isEmpty()
        entries.add(index, entry)
        if (wasEmpty) {
            currentQueueId = entry.queueId
        }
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
    fun moveEntry(fromIndex: Int, toIndex: Int): Boolean {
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
    fun peekNext(): QueueEntry? {
        if (entries.isEmpty()) return null
        if (repeatMode == RepeatMode.ONE) {
            return currentEntry()
        }
        if (shuffleEnabled) {
            if (shuffleOrder.isEmpty()) return null
            val nextIdx = shuffleIndex + 1
            return when {
                nextIdx < shuffleOrder.size -> entries.firstOrNull { it.queueId == shuffleOrder[nextIdx] }
                repeatMode == RepeatMode.ALL -> entries.firstOrNull { it.queueId == shuffleOrder.firstOrNull() }
                else -> null
            }
        }
        val currentIdx = currentIndex()
        if (currentIdx < 0) return null
        val nextIdx = currentIdx + 1
        return when {
            nextIdx < entries.size -> entries[nextIdx]
            repeatMode == RepeatMode.ALL -> entries.firstOrNull()
            else -> null
        }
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
                else -> PreviousOutcome.None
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
            else -> PreviousOutcome.None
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

    private fun hasDuplicateQueueIds(list: List<QueueEntry>): Boolean {
        val seen = HashSet<String>(list.size)
        for (entry in list) {
            if (!seen.add(entry.queueId)) return true
        }
        return false
    }

    private fun rebuildShuffleOrder(anchorQueueId: String?, avoidFirst: String?) {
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

    private fun insertIntoShuffleOrder(queueId: String, anchorIfEmpty: Boolean) {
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
