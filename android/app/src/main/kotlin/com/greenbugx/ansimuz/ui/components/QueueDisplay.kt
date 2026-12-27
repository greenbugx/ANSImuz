package com.greenbugx.ansimuz.ui.components

import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueSnapshot

/**
 * A queue entry paired with its real index inside [QueueSnapshot.entries].
 *
 * The index is needed because the queue views only show upcoming entries
 * after the active track, so the visible position and the real index differ.
 */
data class QueueDisplayEntry(
    val entry: QueueEntry,
    val index: Int,
)

/**
 * Returns only the entries that are next in the queue (strictly after
 * [QueueSnapshot.currentIndex]), omitting the currently playing track and any
 * earlier tracks. The queue itself keeps every entry so Previous still reaches
 * earlier tracks and playback order does not change.
 */
fun QueueSnapshot.displayEntries(): List<QueueDisplayEntry> {
    return entries.mapIndexedNotNull { index, entry ->
        val isUpcoming = currentIndex < 0 || index > currentIndex
        if (isUpcoming) QueueDisplayEntry(entry, index) else null
    }
}
