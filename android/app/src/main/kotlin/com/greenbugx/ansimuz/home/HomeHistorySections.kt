package com.greenbugx.ansimuz.home

import com.greenbugx.ansimuz.history.HomeHistoryRows
import com.greenbugx.ansimuz.history.ListeningHistoryRepository
import com.greenbugx.ansimuz.history.TrackPlayRow
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.ui.state.HomeFeedItem
import com.greenbugx.ansimuz.ui.state.HomeFeedSection
import com.greenbugx.ansimuz.ui.state.HomeItemKind
import com.greenbugx.ansimuz.ui.state.HomeSectionLayout

/**
 * Merges live session plays with persisted Room `recentlyPlayed` rows,
 * keeping the most recent timestamp per `videoId` and non-blank metadata.
 */
internal fun mergeRecentlyPlayedRows(
    sessionRecents: List<TrackPlayRow>,
    roomRecents: List<TrackPlayRow>,
    limit: Int = ListeningHistoryRepository.MAX_RECENT_ITEMS,
): List<TrackPlayRow> {
    if (sessionRecents.isEmpty()) return roomRecents.take(limit)
    if (roomRecents.isEmpty()) return sessionRecents.take(limit)
    val byVideoId = LinkedHashMap<String, TrackPlayRow>()
    for (row in sessionRecents + roomRecents) {
        val existing = byVideoId[row.videoId]
        if (existing == null) {
            byVideoId[row.videoId] = row
        } else {
            val newer = if (row.lastPlayedAtEpochMs >= existing.lastPlayedAtEpochMs) row else existing
            val older = if (newer === row) existing else row
            byVideoId[row.videoId] =
                newer.copy(
                    title = newer.title.ifBlank { older.title },
                    artist = newer.artist.ifBlank { older.artist },
                    artworkUrl = newer.artworkUrl.ifBlank { older.artworkUrl },
                    playCount = maxOf(newer.playCount, older.playCount),
                )
        }
    }
    return byVideoId.values
        .sortedByDescending { it.lastPlayedAtEpochMs }
        .take(limit)
}

/**
 * Builds the local listening history sections in display order, keeping
 * `Recently played` above `Speed dial`.
 */
internal fun buildLocalHistorySections(
    rows: HomeHistoryRows,
    sessionRecents: List<TrackPlayRow> = emptyList(),
): List<HomeFeedSection> =
    buildList {
        fun addRow(
            title: String,
            layout: HomeSectionLayout,
            tracks: List<TrackPlayRow>,
            minItems: Int = ListeningHistoryRepository.MIN_ROW_ITEMS,
        ) {
            if (tracks.size < minItems) return
            add(
                HomeFeedSection(
                    title = title,
                    layout = layout,
                    items = tracks.map { it.toHomeFeedItem() },
                ),
            )
        }

        val mergedRecent = mergeRecentlyPlayedRows(sessionRecents, rows.recentlyPlayed)
        addRow("Recently played", HomeSectionLayout.SONG_LIST, mergedRecent, minItems = 1)
        addRow("Speed dial", HomeSectionLayout.GRID, rows.speedDial)
        addRow("On repeat", HomeSectionLayout.SONG_LIST, rows.onRepeat)
        addRow("Forgotten favourites", HomeSectionLayout.SONG_LIST, rows.forgottenFavourites)
    }

/**
 * Merges history sections with generated/online sections while preserving
 * each history section's full item list (so `Recently played` and `Speed dial`
 * never filter songs out of each other).
 */
internal fun mergeAllHomeSections(
    historySections: List<HomeFeedSection>,
    generatedSections: List<HomeFeedSection>,
): List<HomeFeedSection> {
    val historyTitleKeys =
        historySections
            .mapTo(HashSet()) { it.title.trim().lowercase() }
    val merged =
        buildList {
            val seenTitles = mutableSetOf<String>()
            val seenGeneratedItems = mutableSetOf<String>()
            for (section in historySections + generatedSections) {
                val key = section.title.trim().lowercase()
                if (key.isEmpty() || !seenTitles.add(key)) continue
                val items =
                    if (key in historyTitleKeys) {
                        section.items
                    } else {
                        section.items.filter { item ->
                            seenGeneratedItems.add("${item.kind}:${item.id}")
                        }
                    }
                if (items.isNotEmpty()) add(section.copy(items = items))
            }
        }
    return orderRecommendedAlbumsBeforeLast(merged) { it.title }
}

internal data class HeroAndSectionsPartition(
    val heroTracks: List<MusicSearchResult>,
    val sections: List<HomeFeedSection>,
)

/**
 * Selects distinct "Top Picks for You" hero tracks from the online home song
 * shelves and removes those chosen tracks from the online shelves (such as
 * `Song mixes`) so the hero carousel and lower shelves never show the same
 * songs. Prefers tracks not already in `Recently played` and non-"Song mixes"
 * shelves first.
 */
internal fun partitionHeroAndSections(
    orderedSections: List<HomeFeedSection>,
    personalTitleKeys: Set<String>,
    maxHeroTracks: Int = 8,
): HeroAndSectionsPartition {
    if (orderedSections.isEmpty() || maxHeroTracks <= 0) {
        return HeroAndSectionsPartition(emptyList(), orderedSections)
    }

    val recentSongIds =
        orderedSections
            .firstOrNull { it.title.trim().equals("recently played", ignoreCase = true) }
            ?.items
            ?.asSequence()
            ?.filter { it.kind == HomeItemKind.SONG }
            ?.map { it.id }
            ?.toSet()
            .orEmpty()

    val onlineSongSections =
        orderedSections.filter { section ->
            section.title.trim().lowercase() !in personalTitleKeys &&
                section.items.any { it.kind == HomeItemKind.SONG }
        }

    if (onlineSongSections.isEmpty()) {
        // Offline / personal-only fallback: keep personal sections intact.
        val nonRecentSongs =
            orderedSections
                .filter { !it.title.trim().equals("recently played", ignoreCase = true) }
                .flatMap { it.items }
                .filter { it.kind == HomeItemKind.SONG }
        val fallbackSource =
            nonRecentSongs.ifEmpty {
                orderedSections.flatMap { it.items }.filter { it.kind == HomeItemKind.SONG }
            }
        val heroTracks =
            fallbackSource
                .distinctBy { it.id }
                .mapNotNull { it.toSearchResult() }
                .take(maxHeroTracks)
        return HeroAndSectionsPartition(heroTracks = heroTracks, sections = orderedSections)
    }

    // Prefer non-"Song mixes" online song shelves (e.g. "Quick picks") first.
    val prioritizedSections =
        onlineSongSections.sortedBy { section ->
            if (section.title.trim().equals("song mixes", ignoreCase = true)) 1 else 0
        }
    val allOnlineSongs =
        prioritizedSections
            .flatMap { it.items }
            .filter { it.kind == HomeItemKind.SONG }
            .distinctBy { it.id }

    if (allOnlineSongs.size <= 1) {
        val heroTracks = allOnlineSongs.mapNotNull { it.toSearchResult() }.take(maxHeroTracks)
        return HeroAndSectionsPartition(heroTracks = heroTracks, sections = orderedSections)
    }

    val targetHeroCount =
        if (onlineSongSections.size == 1) {
            minOf(maxHeroTracks, allOnlineSongs.size / 2).coerceAtLeast(1)
        } else {
            val lastShelfCount = onlineSongSections.last().items.count { it.kind == HomeItemKind.SONG }
            val reserveForShelves = minOf(4, lastShelfCount)
            minOf(maxHeroTracks, (allOnlineSongs.size - reserveForShelves).coerceAtLeast(1))
        }

    val nonRecentOnline = allOnlineSongs.filter { it.id !in recentSongIds }
    val heroCandidates =
        if (nonRecentOnline.size >= targetHeroCount) {
            nonRecentOnline
        } else {
            (nonRecentOnline + allOnlineSongs).distinctBy { it.id }
        }
    val heroTracks =
        heroCandidates
            .mapNotNull { it.toSearchResult() }
            .take(targetHeroCount)
    val heroIds = heroTracks.mapNotNull { it.providerId }.toSet()

    val updatedSections =
        orderedSections.mapNotNull { section ->
            val isOnlineSongSection =
                section.title.trim().lowercase() !in personalTitleKeys &&
                    section.items.any { it.kind == HomeItemKind.SONG }
            if (!isOnlineSongSection) {
                section
            } else {
                val remaining = section.items.filter { it.kind != HomeItemKind.SONG || it.id !in heroIds }
                if (remaining.isEmpty()) null else section.copy(items = remaining)
            }
        }

    return HeroAndSectionsPartition(heroTracks = heroTracks, sections = updatedSections)
}

private fun TrackPlayRow.toHomeFeedItem(): HomeFeedItem =
    HomeFeedItem(
        kind = HomeItemKind.SONG,
        id = videoId,
        title = title,
        subtitle = artist,
        artistDisplay = artist,
        artworkUrl = artworkUrl.takeIf { it.isNotBlank() },
        sourceUrl = "https://www.youtube.com/watch?v=$videoId",
        durationMs = null,
    )
