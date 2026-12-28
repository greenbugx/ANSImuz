package com.greenbugx.ansimuz.library

import com.greenbugx.ansimuz.ui.navigation.AnsimuzDestination
import com.greenbugx.ansimuz.ui.state.HomeFeedItem
import com.greenbugx.ansimuz.ui.state.HomeItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCollageTest {
    private fun track(
        index: Int,
        art: String?,
    ): LibraryTrackItem =
        LibraryTrackItem(
            trackKey = "k$index",
            videoId = "vid0000000$index",
            title = "Track $index",
            artist = "Artist $index",
            artworkUrl = art,
            sourceUrl = "https://www.youtube.com/watch?v=vid0000000$index",
        )

    @Test
    fun collageTriggersOnlyWhenAtLeastFourSongsWithArtworkExist() {
        val three =
            listOf(
                track(1, "https://img/1.jpg"),
                track(2, "https://img/2.jpg"),
                track(3, "https://img/3.jpg"),
            )
        assertTrue(LibraryRepository.computeCollageCovers(emptyList()).isEmpty())
        assertTrue(LibraryRepository.computeCollageCovers(three).isEmpty())

        val fourDistinct = three + track(4, "https://img/4.jpg")
        assertEquals(
            listOf("https://img/1.jpg", "https://img/2.jpg", "https://img/3.jpg", "https://img/4.jpg"),
            LibraryRepository.computeCollageCovers(fourDistinct),
        )

        val fiveWithDupes =
            listOf(
                track(1, "https://img/1.jpg"),
                track(2, "https://img/1.jpg"),
                track(3, "https://img/2.jpg"),
                track(4, "https://img/3.jpg"),
                track(5, "https://img/4.jpg"),
            )
        assertEquals(
            listOf("https://img/1.jpg", "https://img/2.jpg", "https://img/3.jpg", "https://img/4.jpg"),
            LibraryRepository.computeCollageCovers(fiveWithDupes),
        )
    }

    @Test
    fun homeAlbumAndPlaylistConversionsAndRoutesWork() {
        val homeAlbum =
            HomeFeedItem(
                kind = HomeItemKind.ALBUM,
                id = "MPREb_123",
                title = "Album Name",
                subtitle = "Artist Name",
                artworkUrl = "https://img/alb.jpg",
            )
        val likedAlbum = LibraryRepository.fromHomeAlbum(homeAlbum)
        assertEquals("MPREb_123", likedAlbum.albumId)
        assertEquals("Artist Name", likedAlbum.artist)
        assertEquals("https://img/alb.jpg", likedAlbum.artworkUrl)

        val homePlaylist =
            HomeFeedItem(
                kind = HomeItemKind.PLAYLIST,
                id = "VLPL_123",
                title = "Hitlist",
                subtitle = "YouTube Music",
                artworkUrl = "https://img/pl.jpg",
            )
        val likedPlaylist = LibraryRepository.fromHomePlaylist(homePlaylist)
        assertEquals("VLPL_123", likedPlaylist.playlistId)
        assertEquals("YouTube Music", likedPlaylist.owner)
        assertEquals("https://img/pl.jpg", likedPlaylist.artworkUrl)

        assertEquals(AnsimuzDestination.LikedSongs, AnsimuzDestination.fromRoute("library:liked_songs"))
        assertEquals(AnsimuzDestination.Downloads, AnsimuzDestination.fromRoute("library:downloads"))
        assertEquals(AnsimuzDestination.LocalMusic, AnsimuzDestination.fromRoute("library:local_music"))
        assertEquals(
            AnsimuzDestination.CustomPlaylist("custom:abc"),
            AnsimuzDestination.fromRoute("library:custom_playlist:custom:abc"),
        )
    }
}
