package com.greenbugx.ansimuz.artwork

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.ImageLoader
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Size
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ArtworkBackendTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val createdDirs = mutableListOf<File>()
    private val createdBackends = mutableListOf<ArtworkBackend>()

    @After
    fun tearDown() {
        createdBackends.forEach { it.shutdown() }
        createdBackends.clear()
        createdDirs.forEach { it.deleteRecursively() }
        createdDirs.clear()
    }

    private fun newCacheDir(): File {
        val dir = File(context.cacheDir, "artwork-test-${System.nanoTime()}")
        dir.mkdirs()
        createdDirs.add(dir)
        return dir
    }

    private fun newBackend(
        downloader: ArtworkDownloader,
        nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
        cacheDir: File = newCacheDir(),
    ): ArtworkBackend =
        ArtworkBackend(cacheDir, downloader, nowMs).also {
            createdBackends.add(it)
        }

    @Test
    fun fnv1aCacheKeyMatchesDesktopAndPythonReference() {
        assertEquals("e98ff150", artworkCacheKey("https://example.com/art.jpg"))
        assertEquals("a3d6ae07", artworkCacheKey("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"))
        assertEquals("811c9dc5", artworkCacheKey(""))
        assertEquals(0xe98ff150.toInt(), fnv1a32("https://example.com/art.jpg"))

        val dir = newCacheDir()
        val backend =
            ArtworkBackend(dir, ArtworkDownloader { error("unexpected download") })
                .also { createdBackends.add(it) }
        assertEquals(File(dir, "e98ff150.img"), backend.cacheFileFor("https://example.com/art.jpg"))
    }

    @Test
    fun processorRejectsGrayPlaceholdersSmallImagesAndAllowsMonochromeCover() {
        val gray = solidArtwork(240, 240, 0xFF808080.toInt())
        try {
            ArtworkProcessor.processDownloaded(gray)
            fail("Expected flat gray placeholder to be rejected")
        } catch (error: ArtworkException) {
            assertTrue(error.message.orEmpty().contains("placeholder", ignoreCase = true))
        }

        val tiny = colorfulArtwork(120, 120)
        try {
            ArtworkProcessor.processDownloaded(tiny)
            fail("Expected tiny artwork to be rejected")
        } catch (error: ArtworkException) {
            assertTrue(error.message.orEmpty().contains("too small", ignoreCase = true))
        }

        val monochrome = monochromeBlocks(240, 240)
        val processed = ArtworkProcessor.processDownloaded(monochrome)
        assertEquals(240, processed.width)
        assertEquals(240, processed.height)
    }

    @Test
    fun processorCenterCropsWideArtworkToSquareJpegAndExtractsPalette() {
        val wide = colorfulArtwork(400, 240)
        val processed = ArtworkProcessor.processDownloaded(wide)
        assertEquals(240, processed.width)
        assertEquals(240, processed.height)
        assertTrue(processed.reencoded)
        assertTrue(processed.bytes.size > 2)
        assertEquals(0xFF.toByte(), processed.bytes[0])
        assertEquals(0xD8.toByte(), processed.bytes[1])

        val decoded = BitmapFactory.decodeByteArray(processed.bytes, 0, processed.bytes.size)
        assertNotNull(decoded)
        assertEquals(240, decoded!!.width)
        assertEquals(240, decoded.height)
        decoded.recycle()

        val solid = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        solid.eraseColor(0xFF643219.toInt())
        val average = ArtworkProcessor.dominantColor(solid)
        solid.recycle()
        assertEquals(ArtworkProcessor.brighten(RgbColor(100, 50, 25)), average)
        assertEquals(RgbColor(200, 180, 170), ArtworkProcessor.brighten(RgbColor(200, 180, 170)))
        val brightened = ArtworkProcessor.brighten(RgbColor(20, 10, 10))
        val luminance = 0.299f * brightened.r + 0.587f * brightened.g + 0.114f * brightened.b
        assertTrue("Expected brightened luminance >= 90, got $luminance", luminance >= 89.5f)
    }

    @Test
    fun backendValidatesCachesOnDiskAndServesPalette() {
        val url = "https://example.com/art.jpg"
        val calls = AtomicInteger(0)
        val downloader =
            ArtworkDownloader {
                calls.incrementAndGet()
                colorfulArtwork(400, 240)
            }
        val dir = newCacheDir()
        val backend = newBackend(downloader, cacheDir = dir)
        assertNull(backend.dominantColor(url))
        assertFalse(backend.isCached(url))

        val first = backend.fetch(url)
        assertEquals(1, calls.get())
        assertEquals(240, first.width)
        assertEquals(240, first.height)
        assertEquals(ArtworkSource.NETWORK, first.source)
        assertEquals(first.dominantColor, backend.dominantColor(url))
        assertTrue(backend.isCached(url))
        assertEquals("${artworkCacheKey(url)}.img", backend.cacheFileFor(url).name)

        val memoryHit = backend.fetch(url)
        assertEquals(1, calls.get())
        assertEquals(ArtworkSource.MEMORY, memoryHit.source)
        assertTrue(memoryHit.bytes.contentEquals(first.bytes))

        val diskOnly =
            ArtworkBackend(dir, ArtworkDownloader { error("disk cache should be used") })
                .also { createdBackends.add(it) }
        val diskHit = diskOnly.fetch(url)
        assertEquals(ArtworkSource.DISK, diskHit.source)
        // The disk path re-decodes the normalized JPEG, so palette channels
        // may round-trip by a unit or two compared with the in-memory result.
        val diskColor = diskHit.dominantColor
        assertTrue(
            "Expected palette close to ${first.dominantColor}, got $diskColor",
            kotlin.math.abs(first.dominantColor.r - diskColor.r) <= 2 &&
                kotlin.math.abs(first.dominantColor.g - diskColor.g) <= 2 &&
                kotlin.math.abs(first.dominantColor.b - diskColor.b) <= 2,
        )
        assertTrue(diskHit.bytes.contentEquals(first.bytes))

        // Corrupt cache entries are discarded and refetched.
        backend.cacheFileFor(url).writeText("not an image")
        diskOnly.clearMemoryCache()
        val recovered = ArtworkBackend(dir, downloader).also { createdBackends.add(it) }.fetch(url)
        assertEquals(2, calls.get())
        assertEquals(240, recovered.width)
    }

    @Test
    fun memoryCacheIsBoundedAndClearedWithEpoch() {
        val calls = AtomicInteger(0)
        val bytes = colorfulArtwork(200, 200)
        val backend =
            newBackend(
                ArtworkDownloader {
                    calls.incrementAndGet()
                    bytes
                },
            )
        val total = MAX_ARTWORK_CACHE_ENTRIES + 4
        for (index in 0 until total) {
            backend.fetch("https://example.com/item-$index.jpg")
        }
        assertTrue(backend.memoryCacheSize() <= MAX_ARTWORK_CACHE_ENTRIES)
        assertNull(backend.dominantColor("https://example.com/item-0.jpg"))
        assertNotNull(backend.dominantColor("https://example.com/item-${total - 1}.jpg"))
        assertEquals(total, calls.get())

        backend.clearMemoryCache()
        assertEquals(0, backend.memoryCacheSize())
        val diskHit = backend.fetch("https://example.com/item-0.jpg")
        assertEquals(ArtworkSource.DISK, diskHit.source)
        assertEquals(total, calls.get())
    }

    @Test
    fun concurrentFetchesShareSingleDownload() {
        val url = "https://example.com/single-flight.jpg"
        val calls = AtomicInteger(0)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val backend =
            newBackend(
                ArtworkDownloader {
                    calls.incrementAndGet()
                    started.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                    colorfulArtwork(300, 300)
                },
            )

        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<ArtworkAsset> { backend.fetch(url) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val second = pool.submit<ArtworkAsset> { backend.fetch(url) }
            Thread.sleep(150)
            release.countDown()
            val firstAsset = first.get(10, TimeUnit.SECONDS)
            val secondAsset = second.get(10, TimeUnit.SECONDS)
            assertEquals(1, calls.get())
            assertEquals(300, firstAsset.width)
            assertEquals(300, secondAsset.width)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun failuresUseRetryCooldownThenSucceed() {
        val url = "https://example.com/flaky.jpg"
        val calls = AtomicInteger(0)
        var now = 10_000L
        var shouldFail = true
        val backend =
            newBackend(
                downloader =
                    ArtworkDownloader {
                        calls.incrementAndGet()
                        if (shouldFail) throw ArtworkException("simulated network failure")
                        colorfulArtwork(240, 240)
                    },
                nowMs = { now },
            )

        try {
            backend.fetch(url)
            fail("Expected simulated failure")
        } catch (error: ArtworkException) {
            assertTrue(error.message.orEmpty().contains("simulated network failure"))
        }
        assertEquals(1, calls.get())

        now += ARTWORK_RETRY_COOLDOWN_MS - 1
        try {
            backend.fetch(url)
            fail("Expected cached cooldown failure")
        } catch (error: ArtworkException) {
            assertTrue(error.message.orEmpty().contains("simulated network failure"))
        }
        assertEquals(1, calls.get())

        shouldFail = false
        now += 2
        val asset = backend.fetch(url)
        assertEquals(2, calls.get())
        assertEquals(240, asset.width)
    }

    @Test
    fun prewarmFillsDiskCacheDeduplicatesAndSkipsCached() {
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val backend =
            newBackend(
                ArtworkDownloader { url ->
                    calls.getOrPut(url) { AtomicInteger(0) }.incrementAndGet()
                    colorfulArtwork(200, 200)
                },
            )
        val url1 = "https://example.com/one=w544-h544-l90-rj"
        val url2 = "https://example.com/two=w544-h544-l90-rj"
        backend.prewarm(listOf(url1, url2, url1))

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while ((!backend.isCached(url1) || !backend.isCached(url2)) && System.nanoTime() < deadline) {
            Thread.sleep(25)
        }
        assertTrue(backend.isCached(url1))
        assertTrue(backend.isCached(url2))
        assertEquals(1, calls[url1]?.get())
        assertEquals(1, calls[url2]?.get())
        assertNull("Prewarm should not fill the memory LRU", backend.dominantColor(url1))

        backend.prewarm(listOf(url1))
        Thread.sleep(250)
        assertEquals(1, calls[url1]?.get())
        val diskHit = backend.fetch(url1)
        assertEquals(1, calls[url1]?.get())
        assertEquals(ArtworkSource.DISK, diskHit.source)
    }

    @Test
    fun rejectsPlaceholdersNonHttpsAndComputesYouTubeFallback() {
        val url = "https://example.com/gray.jpg"
        val calls = AtomicInteger(0)
        val backend =
            newBackend(
                ArtworkDownloader {
                    calls.incrementAndGet()
                    solidArtwork(240, 240, 0xFF808080.toInt())
                },
            )

        try {
            backend.fetch(url)
            fail("Expected gray placeholder rejection")
        } catch (error: ArtworkException) {
            assertTrue(error.message.orEmpty().contains("placeholder", ignoreCase = true))
        }
        assertEquals(1, calls.get())

        try {
            backend.fetch(url)
            fail("Expected cached placeholder failure during cooldown")
        } catch (_: ArtworkException) {
            // Expected.
        }
        assertEquals(1, calls.get())

        try {
            backend.fetch("http://example.com/insecure.jpg")
            fail("Expected non-HTTPS URL rejection")
        } catch (error: ArtworkException) {
            assertTrue(error.message.orEmpty().contains("HTTPS"))
        }
        assertEquals(1, calls.get())

        assertEquals(
            "https://i.ytimg.com/vi/x/hqdefault.jpg",
            thumbnailFallbackUrl("https://i.ytimg.com/vi/x/maxresdefault.jpg"),
        )
        assertEquals(
            "https://img.youtube.com/vi/x/hqdefault.jpg",
            thumbnailFallbackUrl("https://img.youtube.com/vi/x/maxresdefault.jpg"),
        )
        assertNull(thumbnailFallbackUrl("https://example.com/maxresdefault.jpg"))
        assertNull(thumbnailFallbackUrl("https://i.ytimg.com/vi/x/hqdefault.jpg"))
    }

    @Test
    fun coilFetcherUsesBackendCacheAndRejectsPlaceholders() =
        runBlocking {
            val calls = AtomicInteger(0)
            val validUrl = "https://example.com/coil-valid.jpg"
            val grayUrl = "https://example.com/coil-gray.jpg"
            val backend =
                newBackend(
                    ArtworkDownloader { url ->
                        calls.incrementAndGet()
                        if (url == grayUrl) solidArtwork(240, 240, 0xFF808080.toInt()) else colorfulArtwork(400, 300)
                    },
                )
            val loader =
                ImageLoader
                    .Builder(context)
                    .allowHardware(false)
                    .components { add(ArtworkFetcher.Factory(backend)) }
                    .build()
            try {
                val success =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data(validUrl)
                            .size(Size(128, 128))
                            .precision(Precision.EXACT)
                            .diskCachePolicy(CachePolicy.DISABLED)
                            .build(),
                    )
                assertTrue(
                    "Expected SuccessResult, got $success (${(success as? ErrorResult)?.throwable})",
                    success is SuccessResult,
                )
                val bitmap = ((success as SuccessResult).drawable as BitmapDrawable).bitmap
                assertEquals(128, bitmap.width)
                assertEquals(128, bitmap.height)
                assertTrue(backend.isCached(validUrl))
                assertEquals(1, calls.get())
                assertNotNull(backend.dominantColor(validUrl))

                val cached =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data(validUrl)
                            .size(Size(128, 128))
                            .precision(Precision.EXACT)
                            .diskCachePolicy(CachePolicy.DISABLED)
                            .build(),
                    ) as SuccessResult
                assertEquals("MEMORY_CACHE", cached.dataSource.name)
                assertEquals(1, calls.get())

                val error =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data(grayUrl)
                            .size(Size(128, 128))
                            .precision(Precision.EXACT)
                            .diskCachePolicy(CachePolicy.DISABLED)
                            .build(),
                    )
                assertTrue("Expected ErrorResult, got $error", error is ErrorResult)
                assertEquals(2, calls.get())
            } finally {
                loader.shutdown()
            }
        }

    private fun colorfulArtwork(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        paint.color = 0xFFB02020.toInt()
        canvas.drawRect(0f, 0f, width / 2f, height / 2f, paint)
        paint.color = 0xFF20A0B0.toInt()
        canvas.drawRect(width / 2f, 0f, width.toFloat(), height / 2f, paint)
        paint.color = 0xFFE0B020.toInt()
        canvas.drawRect(0f, height / 2f, width / 2f, height.toFloat(), paint)
        paint.color = 0xFF3050C0.toInt()
        canvas.drawRect(width / 2f, height / 2f, width.toFloat(), height.toFloat(), paint)
        return encodeBitmap(bitmap)
    }

    private fun solidArtwork(
        width: Int,
        height: Int,
        color: Int,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return encodeBitmap(bitmap, format)
    }

    private fun monochromeBlocks(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        val block = 30
        var row = 0
        var y = 0
        while (y < height) {
            var column = 0
            var x = 0
            while (x < width) {
                paint.color =
                    if ((row + column) % 2 == 0) {
                        0xFF181818.toInt()
                    } else {
                        0xFFE8E8E8.toInt()
                    }
                canvas.drawRect(x.toFloat(), y.toFloat(), (x + block).toFloat(), (y + block).toFloat(), paint)
                x += block
                column += 1
            }
            y += block
            row += 1
        }
        return encodeBitmap(bitmap)
    }

    private fun encodeBitmap(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val ok = bitmap.compress(format, 100, output)
        bitmap.recycle()
        assertTrue("Failed to encode test bitmap", ok)
        return output.toByteArray()
    }
}
