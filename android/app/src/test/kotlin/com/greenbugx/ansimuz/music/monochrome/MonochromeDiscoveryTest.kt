package com.greenbugx.ansimuz.music.monochrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonochromeDiscoveryTest {
    @Test
    fun catalogSearchParserReadsReleasesOnlyAndIgnoresTracksOrTopResults() {
        val raw =
            """
            {"artists":[],"playlists":[],
             "releases":[
               {"id":"x:release1","releaseId":"x:release1","title":"Sad Songs",
                "artistNames":["Sad Piano Music Collective"],
                "artists":[{"artistId":"x:artist1","name":"Sad Piano Music Collective","displayName":"Sad Piano Music Collective"}],
                "artwork":"https://cdn.example/a.jpg","trackCount":30,"tracks":[],
                "releaseType":"ALBUM","releaseDate":"2012-02-02T00:00:00.000Z"},
               {"releaseId":"x:release2","title":"Bare Artists","artistNames":[],
                "artists":[{"displayName":"Display Artist"}],"trackCount":5,"tracks":[]},
               {"id":"not-a-monochrome-id","title":"Rejected"},
               {"id":"x:release1","title":"Duplicate"}
             ],
             "tracks":[
               {"id":"x:track1","trackId":"x:track1","title":"Preloaded Track","playable":true}
             ],
             "topResults":[{"id":"x:top1","title":"Top Result"}]
            }
            """.trimIndent()
        val albums = MonochromeDiscovery.parseCatalogSearch(raw)
        assertEquals(listOf("x:release1", "x:release2"), albums.map { it.monochromeId })
        assertEquals("Sad Songs", albums[0].title)
        assertEquals(listOf("Sad Piano Music Collective"), albums[0].artistNames)
        assertEquals("https://cdn.example/a.jpg", albums[0].artworkUrl)
        assertEquals(30, albums[0].trackCount)
        assertEquals("ALBUM", albums[0].releaseType)
        assertEquals("2012-02-02T00:00:00.000Z", albums[0].releaseDate)
        assertEquals("Bare Artists", albums[1].title)
        assertEquals(listOf("Display Artist"), albums[1].artistNames)
        assertTrue(MonochromeDiscovery.parseCatalogSearch("""{"tracks":[{"id":"x:t","title":"T"}]}""").isEmpty())
        assertTrue(MonochromeDiscovery.parseCatalogSearch("not json").isEmpty())
        assertTrue(MonochromeDiscovery.parseCatalogSearch("").isEmpty())
    }

    @Test
    fun catalogSearchUrlEncodesQueryAndBoundedLimitParameters() {
        val url = MonochromeDiscovery.catalogSearchUrl("sad songs", 25)
        assertEquals("https://conductor.monochrome.st/catalog/search?q=sad+songs&limit=25", url)
        // The limit is always bounded to the verified maximum.
        assertEquals(
            "https://conductor.monochrome.st/catalog/search?q=focus+songs&limit=50",
            MonochromeDiscovery.catalogSearchUrl("focus songs", 500),
        )
    }

    @Test
    fun catalogSearchTrackSeedsKeepOnlyPlayableMonochromeTrackIds() {
        val raw =
            """
            {"tracks":[
              {"id":"x:track1","trackId":"x:track1","title":"One","playable":true},
              {"id":"x:track2","title":"Two","playable":false},
              {"id":"not-a-seed","title":"Three","playable":true},
              {"id":"x:track1","title":"Duplicate","playable":true},
              {"trackId":"x:track3","title":"Four"}
            ]}
            """.trimIndent()
        assertEquals(
            listOf("x:track1", "x:track3"),
            MonochromeDiscovery.parseCatalogTrackSeeds(raw),
        )
        assertTrue(MonochromeDiscovery.parseCatalogTrackSeeds("""{"releases":[]}""").isEmpty())
    }

    @Test
    fun releaseParserReadsReleaseMetadataAndVerifiedTrackList() {
        val raw =
            """
            {"id":"x:release1","releaseId":"x:release1","title":"Sad Songs",
             "artistNames":["Sad Piano Music Collective"],
             "artists":[{"artistId":"x:artist1","name":"Sad Piano Music Collective"}],
             "artwork":"https://cdn.example/a.jpg","trackCount":30,
             "releaseDate":"2012-02-02T00:00:00.000Z","releaseType":"ALBUM",
             "tracks":[
               {"id":"x:track1","trackId":"x:track1","title":"First","artistNames":["Artist A"],
                "artistIds":["x:artist-a"],"albumTitle":"Sad Songs","duration":233314,
                "isrc":"ITO101200142","artwork":"","playable":true,"explicit":false,
                "releaseDate":"2012-02-02T00:00:00.000Z"},
               {"id":"x:track2","title":"Unavailable","artistNames":["Artist B"],"playable":false},
               {"id":"x:track1","title":"Duplicate","playable":true}
             ]}
            """.trimIndent()
        val release = MonochromeDiscovery.parseRelease(raw)
        assertEquals("x:release1", release?.monochromeId)
        assertEquals("Sad Songs", release?.title)
        assertEquals(listOf("Sad Piano Music Collective"), release?.artistNames)
        assertEquals("https://cdn.example/a.jpg", release?.artworkUrl)
        assertEquals(30, release?.trackCount)
        assertEquals("ALBUM", release?.releaseType)
        assertEquals(1, release?.tracks?.size)
        val track = release!!.tracks.first()
        assertEquals("x:track1", track.monochromeId)
        assertEquals("First", track.title)
        assertEquals(listOf("Artist A"), track.artistNames)
        assertEquals("Sad Songs", track.albumTitle)
        assertEquals(233_314L, track.durationMs)
        assertEquals("ITO101200142", track.isrc)
        assertEquals("https://cdn.example/a.jpg", track.artworkUrl)
        assertTrue(track.playable)
        assertEquals(null, MonochromeDiscovery.parseRelease("""{"id":"bad","title":"No"}"""))
        assertEquals(null, MonochromeDiscovery.parseRelease("not json"))
    }

    @Test
    fun catalogTracksParserReadsValidatedPlayableTracksForSeedLookup() {
        val raw =
            """
            {"releases":[],
             "tracks":[
               {"id":"x:track1","trackId":"x:track1","title":"Kabze",
                "artistNames":["Bintu Pabra","Shiva Choudhary"],
                "artists":[{"artistId":"x:artist1","name":"Bintu Pabra"}],
                "albumTitle":"Kabze","duration":180000,"isrc":"USABC1234567",
                "artwork":"https://cdn.example/k.jpg","playable":true},
               {"id":"x:track2","title":"Unavailable","artistNames":["Artist"],"playable":false},
               {"id":"not-a-seed","title":"Rejected","playable":true},
               {"id":"x:track1","title":"Duplicate","playable":true}
             ]}
            """.trimIndent()
        val tracks = MonochromeDiscovery.parseCatalogTracks(raw)
        assertEquals(1, tracks.size)
        val track = tracks.first()
        assertEquals("x:track1", track.monochromeId)
        assertEquals("Kabze", track.title)
        assertEquals(listOf("Bintu Pabra", "Shiva Choudhary"), track.artistNames)
        assertEquals("Kabze", track.albumTitle)
        assertEquals(180_000L, track.durationMs)
        assertEquals("USABC1234567", track.isrc)
        assertEquals("https://cdn.example/k.jpg", track.artworkUrl)
        assertTrue(track.playable)
        assertTrue(MonochromeDiscovery.parseCatalogTracks("not json").isEmpty())
    }

    @Test
    fun releaseUrlUsesVerifiedReleasesPathWithoutQueryParameters() {
        val url = MonochromeDiscovery.releaseUrl("x:release-1")
        assertEquals("https://conductor.monochrome.st/catalog/releases/x:release-1", url)
        assertTrue(!url.contains("?"))
    }
}
