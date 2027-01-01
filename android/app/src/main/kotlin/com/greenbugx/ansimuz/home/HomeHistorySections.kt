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
        return partitionDiversePersonalizedHero(
            orderedSections = orderedSections,
            recentSongIds = recentSongIds,
            maxHeroTracks = maxHeroTracks,
        )
    }

    // Prefer non-"Song mixes" online song shelves (e.g. "Quick picks") first.
    val prioritizedSections =
        onlineSongSections.sortedBy { section ->
            val clean = section.title.trim()
            if (clean.equals("song mixes", ignoreCase = true) ||
                clean.equals("songs mixes", ignoreCase = true)
            ) {
                1
            } else {
                0
            }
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

private const val MAX_HERO_TRACKS_PER_ARTIST = 2
private const val MIN_REMAINING_SHELF_ITEMS = 4
private const val PRIORITY_MIX_OR_RADIO = 0
private const val PRIORITY_TASTE_ARTIST = 1
private const val PRIORITY_LOCAL_HISTORY = 2
private const val ORDER_RECENTLY_PLAYED = 0
private const val ORDER_SPEED_DIAL = 1
private const val ORDER_ON_REPEAT = 2
private const val ORDER_FORGOTTEN_FAVOURITES = 3
private const val ORDER_ARTIST_MORE = 4
private const val ORDER_ARTIST_RELEASES = 5
private const val ORDER_BECAUSE_YOU_PLAYED_AND_RADIO = 6
private const val ORDER_ALBUMS = 7
private const val ORDER_CATEGORY_AND_PLAYLISTS = 8
private val LOCAL_HISTORY_TITLES =
    setOf("recently played", "speed dial", "on repeat", "forgotten favourites")

/**
 * Orders Home shelves deterministically while preserving relative order inside
 * each group:
 * 1. Local history (`Recently played` -> `Speed dial` -> `On repeat` -> `Forgotten favourites`)
 * 2. Artist rows (`More from <X>` -> `New releases from <X>`)
 * 3. `Because you played <X>` and `<X> radio` rows
 * 4. Album rows (`Recommended EP's`, `Recommended albums`, category albums)
 * 5. Category mixes and playlists (`Pop bangers`, `Featured playlists`, `Songs Mixes`, ...)
 */
internal fun orderHomeDisplaySections(sections: List<HomeFeedSection>): List<HomeFeedSection> =
    sections
        .withIndex()
        .sortedWith(
            compareBy<IndexedValue<HomeFeedSection>> { homeDisplayOrderBucket(it.value) }
                .thenBy { it.index },
        ).map { it.value }

private fun homeDisplayOrderBucket(section: HomeFeedSection): Int {
    val clean = section.title.trim().lowercase()
    return when {
        clean == "recently played" -> ORDER_RECENTLY_PLAYED
        clean == "speed dial" -> ORDER_SPEED_DIAL
        clean == "on repeat" -> ORDER_ON_REPEAT
        clean == "forgotten favourites" -> ORDER_FORGOTTEN_FAVOURITES
        clean.startsWith("more from ") -> ORDER_ARTIST_MORE
        clean.startsWith("new releases from ") -> ORDER_ARTIST_RELEASES
        clean.startsWith("because you played ") || clean.endsWith(" radio") -> ORDER_BECAUSE_YOU_PLAYED_AND_RADIO
        section.layout == HomeSectionLayout.ALBUM_ROW -> ORDER_ALBUMS
        else -> ORDER_CATEGORY_AND_PLAYLISTS
    }
}

private fun partitionDiversePersonalizedHero(
    orderedSections: List<HomeFeedSection>,
    recentSongIds: Set<String>,
    maxHeroTracks: Int,
): HeroAndSectionsPartition {
    val nonRecentSections =
        orderedSections.filter { section ->
            !section.title.trim().equals("recently played", ignoreCase = true) &&
                section.items.any { it.kind == HomeItemKind.SONG }
        }
    val sourceSections =
        nonRecentSections
            .ifEmpty {
                orderedSections.filter { section -> section.items.any { it.kind == HomeItemKind.SONG } }
            }.sortedBy { sectionHeroPriority(it.title) }

    val queues =
        sourceSections.map { section ->
            section.items
                .filter { it.kind == HomeItemKind.SONG }
                .mapNotNull { item -> item.toSearchResult()?.let { item to it } }
        }
    val selected = ArrayList<Pair<HomeFeedItem, MusicSearchResult>>(maxHeroTracks)
    val seenIds = HashSet<String>()
    val artistCounts = HashMap<String, Int>()

    // Pass 1: round-robin across sections, skipping recent songs and capping per artist.
    collectRoundRobin(
        queues = queues,
        maxTotal = maxHeroTracks,
        maxPerArtist = MAX_HERO_TRACKS_PER_ARTIST,
        excludedIds = recentSongIds,
        selected = selected,
        seenIds = seenIds,
        artistCounts = artistCounts,
    )
    // Pass 2: if still under maxHeroTracks, relax per-artist cap while still skipping recents.
    if (selected.size < maxHeroTracks) {
        collectRoundRobin(
            queues = queues,
            maxTotal = maxHeroTracks,
            maxPerArtist = Int.MAX_VALUE,
            excludedIds = recentSongIds,
            selected = selected,
            seenIds = seenIds,
            artistCounts = artistCounts,
        )
    }
    // Pass 3: last-resort fallback if only Recently played had songs.
    if (selected.isEmpty()) {
        collectRoundRobin(
            queues = queues,
            maxTotal = maxHeroTracks,
            maxPerArtist = Int.MAX_VALUE,
            excludedIds = emptySet(),
            selected = selected,
            seenIds = seenIds,
            artistCounts = artistCounts,
        )
    }

    val heroTracks = selected.map { it.second }
    val heroIds = heroTracks.mapNotNull { it.providerId }.toSet()
    val updatedSections =
        orderedSections.map { section ->
            val titleKey = section.title.trim().lowercase()
            if (titleKey in LOCAL_HISTORY_TITLES || section.items.none { it.kind == HomeItemKind.SONG }) {
                section
            } else {
                val remaining = section.items.filter { it.kind != HomeItemKind.SONG || it.id !in heroIds }
                if (remaining.size >= MIN_REMAINING_SHELF_ITEMS) {
                    section.copy(items = remaining)
                } else {
                    section
                }
            }
        }
    return HeroAndSectionsPartition(heroTracks = heroTracks, sections = updatedSections)
}

private fun sectionHeroPriority(title: String): Int {
    val clean = title.trim().lowercase()
    return when {
        clean in LOCAL_HISTORY_TITLES -> PRIORITY_LOCAL_HISTORY
        clean.startsWith("more from ") -> PRIORITY_TASTE_ARTIST
        else -> PRIORITY_MIX_OR_RADIO
    }
}

private fun collectRoundRobin(
    queues: List<List<Pair<HomeFeedItem, MusicSearchResult>>>,
    maxTotal: Int,
    maxPerArtist: Int,
    excludedIds: Set<String>,
    selected: MutableList<Pair<HomeFeedItem, MusicSearchResult>>,
    seenIds: MutableSet<String>,
    artistCounts: MutableMap<String, Int>,
) {
    val indices = IntArray(queues.size)
    var addedInPass = true
    while (selected.size < maxTotal && addedInPass) {
        addedInPass = false
        for (q in queues.indices) {
            if (selected.size < maxTotal) {
                val picked =
                    nextEligibleEntry(
                        list = queues[q],
                        startIndex = indices[q],
                        maxPerArtist = maxPerArtist,
                        excludedIds = excludedIds,
                        seenIds = seenIds,
                        artistCounts = artistCounts,
                    )
                indices[q] = picked.nextIndex
                val entry = picked.entry
                if (entry != null) {
                    val artistKey = primaryArtistKey(entry.first)
                    seenIds.add(entry.first.id)
                    if (artistKey.isNotEmpty()) {
                        artistCounts[artistKey] = (artistCounts[artistKey] ?: 0) + 1
                    }
                    selected.add(entry)
                    addedInPass = true
                }
            }
        }
    }
}

private data class NextEligibleResult(
    val entry: Pair<HomeFeedItem, MusicSearchResult>?,
    val nextIndex: Int,
)

private fun nextEligibleEntry(
    list: List<Pair<HomeFeedItem, MusicSearchResult>>,
    startIndex: Int,
    maxPerArtist: Int,
    excludedIds: Set<String>,
    seenIds: Set<String>,
    artistCounts: Map<String, Int>,
): NextEligibleResult {
    var index = startIndex
    while (index < list.size) {
        val candidate = list[index++]
        val id = candidate.first.id
        val artistKey = primaryArtistKey(candidate.first)
        val count = if (artistKey.isEmpty()) 0 else artistCounts[artistKey] ?: 0
        if (id !in excludedIds && id !in seenIds && count < maxPerArtist) {
            return NextEligibleResult(candidate, index)
        }
    }
    return NextEligibleResult(null, index)
}

private fun primaryArtistKey(item: HomeFeedItem): String =
    item.artistDisplay
        .ifBlank { item.subtitle }
        .substringBefore(',')
        .trim()
        .lowercase()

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
