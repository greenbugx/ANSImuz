package com.greenbugx.ansimuz.music

import com.greenbugx.ansimuz.ui.components.albumAboutInfo
import com.greenbugx.ansimuz.ui.components.playlistAboutInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class MusicCatalogArtistSanitizationTest {
    @Test
    fun albumTracksStripPlayCountsAndFallbackToAlbumArtists() {
        val json =
            """
            {
              "ok": true,
              "album": {
                "albumId": "MPREb_test",
                "title": "Sample Album",
                "year": "1998",
                "artists": [{"name": "Alka Yagnik", "id": "UC_alka"}],
                "trackCount": 2,
                "tracks": [
                  {
                    "providerId": "vid11111111",
                    "title": "Track One",
                    "artists": [{"name": "12M plays"}],
                    "playability": "PLAYABLE",
                    "sourceUrl": "https://www.youtube.com/watch?v=vid11111111"
                  },
                  {
                    "providerId": "vid22222222",
                    "title": "Track Two",
                    "artists": [{"name": "Kumar Sanu", "id": "UC_kumar"}, {"name": "4.5K plays"}],
                    "playability": "PLAYABLE",
                    "sourceUrl": "https://www.youtube.com/watch?v=vid22222222"
                  }
                ]
              }
            }
            """.trimIndent()

        val client =
            MusicCatalogClient(
                artistInvoker = { CompletableFuture.completedFuture("{}") },
                artistAlbumsInvoker = { _, _, _, _, _ -> CompletableFuture.completedFuture("{}") },
                albumInvoker = { CompletableFuture.completedFuture(json) },
                playlistInvoker = { _, _, _ -> CompletableFuture.completedFuture("{}") },
            )

        val response = client.getAlbum("MPREb_test").get(5L, TimeUnit.SECONDS)
        val album = response.data
        assertNotNull(album)
        assertEquals("Alka Yagnik", album!!.tracks[0].artistDisplay)
        assertEquals("12M", album.tracks[0].playCount)
        assertEquals("Kumar Sanu", album.tracks[1].artistDisplay)
        assertEquals("4.5K", album.tracks[1].playCount)

        val albumAbout = albumAboutInfo(album)
        assertEquals(
            listOf("Artist", "Year", "Tracks", "Total listening"),
            albumAbout.rows.map { it.label },
        )
        assertEquals("12M", albumAbout.rows.first { it.label == "Total listening" }.value)
        assertFalse(albumAbout.rows.any { it.label.contains("ID", ignoreCase = true) })

        val playlistAbout =
            playlistAboutInfo(
                MusicPlaylist(
                    provider = MusicProvider.YOUTUBE_MUSIC,
                    playlistId = "VLPL_secret_id",
                    title = "Sample Playlist",
                    owner = "Tester",
                    description = "Should not be shown",
                    trackCount = 42,
                ),
            )
        assertEquals(listOf("Owner", "Tracks"), playlistAbout.rows.map { it.label })
        assertEquals("42", playlistAbout.rows.first { it.label == "Tracks" }.value)
        assertFalse(
            playlistAbout.rows.any { it.label.contains("ID", ignoreCase = true) || it.value == "VLPL_secret_id" },
        )
        assertFalse(playlistAbout.rows.any { it.label.equals("Description", ignoreCase = true) })
    }

    @Test
    fun albumTracksStripLocalizedIndianPlayCountLabelsAndFallbackToAlbumArtists() {
        val json =
            """
            {
              "ok": true,
              "album": {
                "albumId": "MPREb_localized",
                "title": "Sample Album",
                "artists": [{"name": "Alka Yagnik", "id": "UC_alka"}],
                "trackCount": 3,
                "tracks": [
                  {
                    "providerId": "vid33333333",
                    "title": "Track Three",
                    "artists": [{"name": "4.9 crore plays"}],
                    "playability": "PLAYABLE",
                    "sourceUrl": "https://www.youtube.com/watch?v=vid33333333"
                  },
                  {
                    "providerId": "vid44444444",
                    "title": "Track Four",
                    "artists": [{"name": "7.2 lakh plays"}],
                    "playability": "PLAYABLE",
                    "sourceUrl": "https://www.youtube.com/watch?v=vid44444444"
                  },
                  {
                    "providerId": "vid55555555",
                    "title": "Track Five",
                    "artists": [{"name": "Kumar Sanu", "id": "UC_kumar"}, {"name": "9.5 lakh plays"}],
                    "playability": "PLAYABLE",
                    "sourceUrl": "https://www.youtube.com/watch?v=vid55555555"
                  }
                ]
              }
            }
            """.trimIndent()

        val client =
            MusicCatalogClient(
                artistInvoker = { CompletableFuture.completedFuture("{}") },
                artistAlbumsInvoker = { _, _, _, _, _ -> CompletableFuture.completedFuture("{}") },
                albumInvoker = { CompletableFuture.completedFuture(json) },
                playlistInvoker = { _, _, _ -> CompletableFuture.completedFuture("{}") },
            )

        val album = client.getAlbum("MPREb_localized").get(5L, TimeUnit.SECONDS).data
        assertNotNull(album)
        assertEquals("Alka Yagnik", album!!.tracks[0].artistDisplay)
        assertEquals("49M", album.tracks[0].playCount)
        assertEquals("Alka Yagnik", album.tracks[1].artistDisplay)
        assertEquals("720K", album.tracks[1].playCount)
        assertEquals("Kumar Sanu", album.tracks[2].artistDisplay)
        assertEquals("950K", album.tracks[2].playCount)
    }
}
