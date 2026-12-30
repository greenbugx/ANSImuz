package com.greenbugx.ansimuz.music

import androidx.media3.common.MimeTypes
import com.greenbugx.ansimuz.playback.AudioFormatMetadata
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture

class ArtistNavigationSupportTest {
    @Test
    fun expandArtistRefsSplitsUnsplitCreditsWhilePreservingIdsAndCommaNames() {
        val mixed =
            ArtistNameSupport.expandArtistRefs(
                listOf(
                    CatalogArtistRef("Karan Kanchan, Rashmeet Kaur", artistId = null),
                    CatalogArtistRef("Yashraj", artistId = "UC_YASH", artworkUrl = "https://img.example/yash.jpg"),
                    CatalogArtistRef("Tyler, The Creator", artistId = null),
                    CatalogArtistRef("  karan kanchan ", artistId = null),
                ),
            )
        assertEquals(
            listOf(
                CatalogArtistRef("Karan Kanchan", null),
                CatalogArtistRef("Rashmeet Kaur", null),
                CatalogArtistRef("Yashraj", "UC_YASH", "https://img.example/yash.jpg"),
                CatalogArtistRef("Tyler, The Creator", null),
            ),
            mixed,
        )
    }

    @Test
    fun parseFallbackArtistsHandlesMultipleArtistsAndFiltersPlaceholders() {
        assertTrue(ArtistNameSupport.parseFallbackArtists("YouTube Music").isEmpty())
        assertTrue(ArtistNameSupport.parseFallbackArtists("   ").isEmpty())

        assertEquals(
            listOf(
                CatalogArtistRef("F3miii", null),
                CatalogArtistRef("The Kid LAROI", null),
            ),
            ArtistNameSupport.parseFallbackArtists("F3miii, The Kid LAROI"),
        )

        val featured =
            ArtistNameSupport.parseFallbackArtists("Post Malone feat. Swae Lee • Travis Scott, Jr.")
        assertEquals(
            listOf(
                CatalogArtistRef("Post Malone", null),
                CatalogArtistRef("Swae Lee", null),
                CatalogArtistRef("Travis Scott, Jr.", null),
            ),
            featured,
        )
    }

    @Test
    fun musicCatalogClientRoutesTrackArtistsAndArtistNameLookupSafely() {
        var requestedTrackId: String? = null
        var requestedArtistName: String? = null
        val client =
            MusicCatalogClient(
                artistInvoker = { CompletableFuture.completedFuture("{}") },
                artistAlbumsInvoker = { _, _, _, _, _ -> CompletableFuture.completedFuture("{}") },
                albumInvoker = { CompletableFuture.completedFuture("{}") },
                playlistInvoker = { _, _, _ -> CompletableFuture.completedFuture("{}") },
                trackArtistsInvoker = { videoId ->
                    requestedTrackId = videoId
                    CompletableFuture.completedFuture(
                        listOf(
                            CatalogArtistRef("Karan Kanchan", "UC1"),
                            CatalogArtistRef("Yashraj", "UC2"),
                        ),
                    )
                },
                artistByNameInvoker = { name ->
                    requestedArtistName = name
                    CompletableFuture.completedFuture("UC_RESOLVED")
                },
            )

        assertTrue(client.getTrackArtists("bad/id").get().isEmpty())
        assertNull(client.resolveArtistIdByName("   ").get())

        val resolvedTrackArtists = client.getTrackArtists(" abcDEF_1234 ").get()
        assertEquals("abcDEF_1234", requestedTrackId)
        assertEquals(2, resolvedTrackArtists.size)

        val resolvedId = client.resolveArtistIdByName("  Rashmeet Kaur  ").get()
        assertEquals("Rashmeet Kaur", requestedArtistName)
        assertEquals("UC_RESOLVED", resolvedId)
    }

    @Test
    fun musicCatalogClientEnrichesArtistProfilesAndBadgeUsesNoSpaceKhz() {
        val enrichedClient =
            MusicCatalogClient(
                artistInvoker = { CompletableFuture.completedFuture("{}") },
                artistAlbumsInvoker = { _, _, _, _, _ -> CompletableFuture.completedFuture("{}") },
                albumInvoker = { CompletableFuture.completedFuture("{}") },
                playlistInvoker = { _, _, _ -> CompletableFuture.completedFuture("{}") },
                artistProfilesEnricher = { list ->
                    CompletableFuture.completedFuture(
                        list.map { ref ->
                            ref.copy(artworkUrl = "https://img.example/${ref.artistId ?: ref.name}.jpg")
                        },
                    )
                },
            )
        val enriched =
            enrichedClient
                .enrichArtistProfiles(
                    listOf(
                        CatalogArtistRef("Artist A", "UC_A"),
                        CatalogArtistRef("Artist B", "UC_B"),
                    ),
                ).get()
        assertEquals("https://img.example/UC_A.jpg", enriched[0].artworkUrl)
        assertEquals("https://img.example/UC_B.jpg", enriched[1].artworkUrl)

        val opusDisplay =
            AudioFormatMetadata.resolve(
                PlaybackSnapshot(
                    state = PlaybackState.PLAYING,
                    detectedMimeType = MimeTypes.AUDIO_OPUS,
                    detectedSampleRateHz = 48_000,
                ),
            )
        assertEquals("Opus/48kHz", opusDisplay.badgeLabel)
        assertEquals("48 kHz", opusDisplay.sampleRateLabel)

        val aacDisplay =
            AudioFormatMetadata.resolve(
                PlaybackSnapshot(
                    state = PlaybackState.PLAYING,
                    detectedMimeType = MimeTypes.AUDIO_AAC,
                    detectedSampleRateHz = 44_100,
                ),
            )
        assertEquals("AAC/44.1kHz", aacDisplay.badgeLabel)
        assertEquals("44.1 kHz", aacDisplay.sampleRateLabel)
    }
}
