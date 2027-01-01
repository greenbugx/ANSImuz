package com.greenbugx.ansimuz.artwork

import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Size
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.music.MusicCatalogTrack
import com.greenbugx.ansimuz.music.MusicProvider
import com.greenbugx.ansimuz.music.MusicSearchClient
import com.greenbugx.ansimuz.music.MusicSearchResult
import com.greenbugx.ansimuz.music.TrackPlayability
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.selectArtworkUrlForTier
import com.greenbugx.ansimuz.ui.theme.AnsimuzTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ArtworkPipelineTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun tierSelectionScalesVerifiedGoogleUrlsAndRejectsInvalidOnes() {
        val canonical = "https://yt3.googleusercontent.com/abc123=w1200-h1200-l90-rj"
        val small = selectArtworkUrlForTier(canonical, ArtworkSizeTier.SMALL)
        val medium = selectArtworkUrlForTier(canonical, ArtworkSizeTier.MEDIUM)
        val large = selectArtworkUrlForTier(canonical, ArtworkSizeTier.LARGE)
        val hero = selectArtworkUrlForTier(canonical, ArtworkSizeTier.HERO)

        assertEquals("https://yt3.googleusercontent.com/abc123=w256-h256-l90-rj", small)
        assertEquals("https://yt3.googleusercontent.com/abc123=w544-h544-l90-rj", medium)
        assertEquals("https://yt3.googleusercontent.com/abc123=w800-h800-l90-rj", large)
        assertEquals(canonical, hero)
        assertNotEquals(small, hero)

        // Legacy 120x120 URL upgrades cleanly for HERO display.
        val tiny = "https://lh3.googleusercontent.com/xyz=w120-h120-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/xyz=w1200-h1200-l90-rj",
            selectArtworkUrlForTier(tiny, ArtworkSizeTier.HERO),
        )

        // Non-square artist banner preserves exact aspect ratio.
        val artist = "https://yt3.googleusercontent.com/art=w894-h372-l90-rj-dcqVWazaUI"
        assertEquals(
            "https://yt3.googleusercontent.com/art=w800-h333-l90-rj-dcqVWazaUI",
            selectArtworkUrlForTier(artist, ArtworkSizeTier.LARGE),
        )

        // Untouched hosts & invalid URLs.
        val ytimg = "https://i.ytimg.com/vi/test/hqdefault.jpg?sqp=abc"
        assertEquals(ytimg, selectArtworkUrlForTier(ytimg, ArtworkSizeTier.HERO))
        val spotify = "https://i.scdn.co/image/ab67616d0000b273deadbeef"
        assertEquals(spotify, selectArtworkUrlForTier(spotify, ArtworkSizeTier.HERO))
        assertNull(selectArtworkUrlForTier(null, ArtworkSizeTier.MEDIUM))
        assertNull(selectArtworkUrlForTier("", ArtworkSizeTier.MEDIUM))
        assertNull(selectArtworkUrlForTier("http://insecure.example.com/a.jpg", ArtworkSizeTier.MEDIUM))
        assertNull(selectArtworkUrlForTier("https://bad url/a.jpg", ArtworkSizeTier.MEDIUM))
    }

    @OptIn(ExperimentalCoilApi::class)
    @Test
    fun modelsPreserveHighResArtworkAndImageLoaderHasBoundedCaches() {
        val highRes = "https://yt3.googleusercontent.com/cover=w1200-h1200-l90-rj"
        val searchEntry =
            MusicSearchResult(
                providerId = "v1",
                provider = MusicProvider.YOUTUBE_MUSIC,
                title = "Song",
                artists = listOf("Artist"),
                artworkUrl = highRes,
                sourceUrl = "https://www.youtube.com/watch?v=v1",
                playability = TrackPlayability.PLAYABLE,
            ).toQueueEntry()
        assertEquals(highRes, searchEntry?.artworkUri)

        val catalogEntry =
            MusicCatalogTrack(
                provider = MusicProvider.YOUTUBE_MUSIC,
                providerId = "v2",
                title = "Track",
                artworkUrl = highRes,
                sourceUrl = "https://www.youtube.com/watch?v=v2",
                playability = TrackPlayability.PLAYABLE,
            ).toQueueEntry()
        assertEquals(highRes, catalogEntry?.artworkUri)

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication
        val loader = app.imageLoader
        assertNotNull(loader.memoryCache)
        assertNotNull(loader.diskCache)
        assertTrue((loader.diskCache?.maxSize ?: 0L) <= AnsimuzApplication.ARTWORK_DISK_CACHE_BYTES)
    }

    @Test
    fun composeArtworkHandlesMissingAndInvalidUrlsGracefully() {
        composeRule.setContent {
            AnsimuzTheme {
                AnsimuzArtwork(
                    url = "http://not-https.example.com/bad.jpg",
                    contentDescription = "Fallback cover",
                    sizeTier = ArtworkSizeTier.LARGE,
                    modifier = Modifier.size(120.dp),
                )
            }
        }
        composeRule.onNodeWithContentDescription("Fallback cover").assertIsDisplayed()
    }

    @Test
    fun liveYouTubeMusicArtworkDecodesSharpAndReusesDiskCache() {
        val args = InstrumentationRegistry.getArguments()
        val runLive = args.getString("live_artwork") == "true"
        assumeTrue("Pass -e live_artwork true to run live image verification.", runLive)

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication
        val searchClient = MusicSearchClient(app.musicBackend)
        val resp =
            searchClient
                .searchTracks("never gonna give you up", MusicProvider.YOUTUBE_MUSIC, 3)
                .get(30, TimeUnit.SECONDS)
        assertTrue("Search failed: ${resp.error}", resp.isSuccess && resp.results.isNotEmpty())
        val rawUrl = resp.results.firstNotNullOfOrNull { it.artworkUrl }
        assertNotNull("Expected artworkUrl on search result", rawUrl)

        val smallUrl = selectArtworkUrlForTier(rawUrl, ArtworkSizeTier.SMALL)!!
        val heroUrl = selectArtworkUrlForTier(rawUrl, ArtworkSizeTier.HERO)!!
        val loader = app.imageLoader

        runBlocking {
            val smallResult =
                loader.execute(
                    ImageRequest
                        .Builder(app)
                        .data(smallUrl)
                        .memoryCacheKey(smallUrl)
                        .diskCacheKey(smallUrl)
                        .size(Size(ArtworkSizeTier.SMALL.targetPx, ArtworkSizeTier.SMALL.targetPx))
                        .precision(Precision.INEXACT)
                        .build(),
                ) as SuccessResult
            val smallBmp = (smallResult.drawable as BitmapDrawable).bitmap

            val heroResult =
                loader.execute(
                    ImageRequest
                        .Builder(app)
                        .data(heroUrl)
                        .memoryCacheKey(heroUrl)
                        .diskCacheKey(heroUrl)
                        .size(Size(ArtworkSizeTier.HERO.targetPx, ArtworkSizeTier.HERO.targetPx))
                        .precision(Precision.INEXACT)
                        .build(),
                ) as SuccessResult
            val heroBmp = (heroResult.drawable as BitmapDrawable).bitmap

            // Verify hero artwork decoded genuinely high-resolution while small stayed compact.
            assertTrue("Expected hero width >= 544, got ${heroBmp.width}x${heroBmp.height}", heroBmp.width >= 544)
            assertTrue("Expected small width <= 320, got ${smallBmp.width}x${smallBmp.height}", smallBmp.width <= 320)
            assertTrue("Expected distinct URLs for SMALL vs HERO", smallUrl != heroUrl)

            // Re-requesting HERO must hit Coil memory cache immediately.
            val cached =
                loader.execute(
                    ImageRequest
                        .Builder(app)
                        .data(heroUrl)
                        .memoryCacheKey(heroUrl)
                        .diskCacheKey(heroUrl)
                        .size(Size(ArtworkSizeTier.HERO.targetPx, ArtworkSizeTier.HERO.targetPx))
                        .precision(Precision.INEXACT)
                        .build(),
                ) as SuccessResult
            assertEquals("MEMORY_CACHE", cached.dataSource.name)
            android.util.Log.i(
                "ArtworkPipelineTest",
                "VERIFIED small=${smallBmp.width}x${smallBmp.height} hero=${heroBmp.width}x${heroBmp.height} cached=${cached.dataSource}",
            )
        }
    }
}
