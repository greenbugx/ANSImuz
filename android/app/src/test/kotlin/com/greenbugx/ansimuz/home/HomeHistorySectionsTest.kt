package com.greenbugx.ansimuz.home

import com.greenbugx.ansimuz.history.HomeHistoryRows
import com.greenbugx.ansimuz.history.TrackPlayRow
import com.greenbugx.ansimuz.ui.state.HomeFeedItem
import com.greenbugx.ansimuz.ui.state.HomeFeedSection
import com.greenbugx.ansimuz.ui.state.HomeItemKind
import com.greenbugx.ansimuz.ui.state.HomeSectionLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeHistorySectionsTest {
    private fun row(
        videoId: String,
        playCount: Int = 1,
        playedAt: Long = 100L,
    ) = TrackPlayRow(
        videoId = videoId,
        title = "Title $videoId",
        artist = "Artist $videoId",
        artworkUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
        playCount = playCount,
        lastPlayedAtEpochMs = playedAt,
    )

    @Test
    fun recentlyPlayedAppearsAboveSpeedDialAndNeitherDropsSharedTracks() {
        val shared =
            listOf(
                row("v1", playCount = 5, playedAt = 400L),
                row("v2", playCount = 4, playedAt = 300L),
                row("v3", playCount = 3, playedAt = 200L),
                row("v4", playCount = 2, playedAt = 100L),
            )
        val historySections =
            buildLocalHistorySections(
                rows =
                    HomeHistoryRows(
                        speedDial = shared,
                        recentlyPlayed = shared,
                    ),
            )
        val merged =
            mergeAllHomeSections(
                historySections = historySections,
                generatedSections =
                    listOf(
                        HomeFeedSection(
                            title = "Quick picks",
                            layout = HomeSectionLayout.SONG_LIST,
                            items =
                                listOf(
                                    HomeFeedItem(HomeItemKind.SONG, "v5", "Song 5"),
                                ),
                        ),
                    ),
            )

        assertEquals(listOf("Recently played", "Speed dial", "Quick picks"), merged.map { it.title })
        assertEquals(listOf("v1", "v2", "v3", "v4"), merged[0].items.map { it.id })
        assertEquals(listOf("v1", "v2", "v3", "v4"), merged[1].items.map { it.id })
    }

    @Test
    fun mergeRecentlyPlayedOrdersSessionAndRoomChronologicallyWithoutDuplicates() {
        val merged =
            mergeRecentlyPlayedRows(
                sessionRecents =
                    listOf(
                        row("v2", playCount = 1, playedAt = 500L),
                        row("v1", playCount = 1, playedAt = 200L),
                    ),
                roomRecents =
                    listOf(
                        row("v3", playCount = 4, playedAt = 400L),
                        row("v1", playCount = 3, playedAt = 300L),
                    ),
            )

        assertEquals(listOf("v2", "v3", "v1"), merged.map { it.videoId })
        assertEquals(3, merged.first { it.videoId == "v1" }.playCount)
    }

    @Test
    fun partitionHeroAndSectionsSplitsSingleSongMixesWithoutOverlapOrRecentlyPlayed() {
        val recent =
            HomeFeedSection(
                title = "Recently played",
                layout = HomeSectionLayout.SONG_LIST,
                items = listOf(HomeFeedItem(HomeItemKind.SONG, "song01", "Recent Song")),
            )
        val songMixes =
            HomeFeedSection(
                title = "Song mixes",
                layout = HomeSectionLayout.SONG_LIST,
                items =
                    (1..20).map { i ->
                        val id = "song${i.toString().padStart(2, '0')}"
                        HomeFeedItem(HomeItemKind.SONG, id, "Mix Song $i")
                    },
            )
        val partitioned =
            partitionHeroAndSections(
                orderedSections = listOf(recent, songMixes),
                personalTitleKeys = setOf("recently played"),
            )

        val heroIds = partitioned.heroTracks.mapNotNull { it.providerId }
        val mixesSection = partitioned.sections.first { it.title == "Song mixes" }
        val mixIds = mixesSection.items.map { it.id }

        assertEquals(8, heroIds.size)
        assertEquals(12, mixIds.size)
        assertTrue("song01" !in heroIds)
        assertTrue(heroIds.intersect(mixIds.toSet()).isEmpty())
    }

    @Test
    fun partitionHeroAndSectionsKeepsSmallSongMixesNonEmptyAndUnique() {
        val songMixes =
            HomeFeedSection(
                title = "Song mixes",
                layout = HomeSectionLayout.SONG_LIST,
                items = (1..8).map { i -> HomeFeedItem(HomeItemKind.SONG, "m$i", "Mix $i") },
            )
        val partitioned =
            partitionHeroAndSections(
                orderedSections = listOf(songMixes),
                personalTitleKeys = emptySet(),
            )

        val heroIds = partitioned.heroTracks.mapNotNull { it.providerId }
        val mixIds =
            partitioned.sections
                .first { it.title == "Song mixes" }
                .items
                .map { it.id }

        assertEquals(listOf("m1", "m2", "m3", "m4"), heroIds)
        assertEquals(listOf("m5", "m6", "m7", "m8"), mixIds)
    }

    @Test
    fun partitionHeroAndSectionsPrefersNonSongMixesShelfFirst() {
        val quickPicks =
            HomeFeedSection(
                title = "Quick picks",
                layout = HomeSectionLayout.SONG_LIST,
                items = (1..8).map { i -> HomeFeedItem(HomeItemKind.SONG, "q$i", "Quick $i") },
            )
        val songMixes =
            HomeFeedSection(
                title = "Song mixes",
                layout = HomeSectionLayout.SONG_LIST,
                items = (1..10).map { i -> HomeFeedItem(HomeItemKind.SONG, "m$i", "Mix $i") },
            )
        val partitioned =
            partitionHeroAndSections(
                orderedSections = listOf(quickPicks, songMixes),
                personalTitleKeys = emptySet(),
            )

        val heroIds = partitioned.heroTracks.mapNotNull { it.providerId }
        val remainingMixes =
            partitioned.sections
                .first { it.title == "Song mixes" }
                .items
                .map { it.id }

        assertEquals((1..8).map { "q$it" }, heroIds)
        assertEquals((1..10).map { "m$it" }, remainingMixes)
    }

    @Test
    fun partitionHeroAndSectionsMixesArtistsAndRadioInsteadOfSingleMoreFromShelf() {
        fun song(
            id: String,
            artist: String,
        ) = HomeFeedItem(
            kind = HomeItemKind.SONG,
            id = id,
            title = "Title $id",
            subtitle = artist,
            artistDisplay = artist,
        )

        val moreFromDrake =
            HomeFeedSection(
                title = "More from Drake",
                layout = HomeSectionLayout.SONG_LIST,
                items = (1..8).map { song("drake$it", "Drake") },
            )
        val moreFromKendrick =
            HomeFeedSection(
                title = "More from Kendrick Lamar",
                layout = HomeSectionLayout.SONG_LIST,
                items = (1..8).map { song("kdot$it", "Kendrick Lamar") },
            )
        val songsMixes =
            HomeFeedSection(
                title = "Songs Mixes",
                layout = HomeSectionLayout.SONG_LIST,
                items =
                    listOf(
                        song("mix1", "SZA"),
                        song("mix2", "The Weeknd"),
                        song("mix3", "Frank Ocean"),
                        song("mix4", "J. Cole"),
                        song("mix5", "Travis Scott"),
                        song("mix6", "21 Savage"),
                    ),
            )
        val allTitles = setOf("more from drake", "more from kendrick lamar", "songs mixes")

        val partitioned =
            partitionHeroAndSections(
                orderedSections = listOf(moreFromDrake, moreFromKendrick, songsMixes),
                personalTitleKeys = allTitles,
            )

        val heroArtists = partitioned.heroTracks.map { it.artists.firstOrNull().orEmpty() }
        val heroIds = partitioned.heroTracks.mapNotNull { it.providerId }.toSet()
        assertEquals(8, heroIds.size)
        assertTrue("Top Picks must not be dominated by Drake", heroArtists.count { it == "Drake" } <= 2)
        assertTrue("Top Picks must include Kendrick Lamar", heroArtists.any { it == "Kendrick Lamar" })
        assertTrue("Top Picks must include Songs Mixes artists", heroArtists.any { it == "SZA" })

        val remainingDrake =
            partitioned.sections
                .first { it.title == "More from Drake" }
                .items
                .map { it.id }
        assertTrue(heroIds.intersect(remainingDrake.toSet()).isEmpty())
        assertTrue(remainingDrake.size >= 4)
    }

    @Test
    fun orderHomeDisplaySectionsPlacesOnRepeatAfterSpeedDialRadioAfterNewReleasesAndPopBangersAfterAlbums() {
        val input =
            listOf(
                HomeFeedSection("Pop Bangers", HomeSectionLayout.PLAYLIST_ROW, emptyList()),
                HomeFeedSection("Songs Mixes", HomeSectionLayout.SONG_LIST, emptyList()),
                HomeFeedSection("Albums", HomeSectionLayout.ALBUM_ROW, emptyList()),
                HomeFeedSection("Because you played Passionfruit", HomeSectionLayout.SONG_LIST, emptyList()),
                HomeFeedSection("New releases from Drake", HomeSectionLayout.ALBUM_ROW, emptyList()),
                HomeFeedSection("More from Drake", HomeSectionLayout.SONG_LIST, emptyList()),
                HomeFeedSection("On repeat", HomeSectionLayout.SONG_LIST, emptyList()),
                HomeFeedSection("Speed dial", HomeSectionLayout.GRID, emptyList()),
                HomeFeedSection("Recently played", HomeSectionLayout.SONG_LIST, emptyList()),
            )

        val ordered = orderHomeDisplaySections(input).map { it.title }
        assertEquals(
            listOf(
                "Recently played",
                "Speed dial",
                "On repeat",
                "More from Drake",
                "New releases from Drake",
                "Because you played Passionfruit",
                "Albums",
                "Pop Bangers",
                "Songs Mixes",
            ),
            ordered,
        )
    }
}
