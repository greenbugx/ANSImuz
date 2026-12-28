package com.greenbugx.ansimuz.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

internal data class ProcessedArtwork(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val dominantColor: RgbColor,
    val reencoded: Boolean,
)

/**
 * Native Kotlin port of the desktop/Python artwork decode, validation,
 * gray-placeholder detection, center crop, JPEG encoding, and palette logic.
 */
object ArtworkProcessor {
    /**
     * Mirrors `decode.rs::is_gray_placeholder` / Python `_is_gray_placeholder`:
     * samples an 8x8 grid; rejects low-chroma images whose luma range is <= 16
     * (YouTube's generic gray placeholder), while allowing monochrome covers
     * with real contrast.
     */
    fun isGrayPlaceholder(bitmap: Bitmap): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return true

        val steps = 8
        val dx = max(width / steps, 1)
        val dy = max(height / steps, 1)
        var minLuma = 255
        var maxLuma = 0

        for (sy in 0 until steps) {
            val y = min(sy * dy, height - 1)
            for (sx in 0 until steps) {
                val x = min(sx * dx, width - 1)
                val pixel = bitmap.getPixel(x, y)
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val hi = max(r, max(g, b))
                val lo = min(r, min(g, b))
                if (hi - lo > 2) return false
                if (lo < minLuma) minLuma = lo
                if (hi > maxLuma) maxLuma = hi
            }
        }

        return (maxLuma - minLuma) <= 16
    }

    /**
     * Mirrors `palette.rs::dominant_color`: averages every second pixel of the
     * validated square artwork and brightens the result to luminance >= 90.
     */
    fun dominantColor(bitmap: Bitmap): RgbColor {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return RgbColor(0, 0, 0)

        val row = IntArray(width)
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var count = 0L

        var y = 0
        while (y < height) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            var x = 0
            while (x < width) {
                val pixel = row[x]
                sumR += (pixel shr 16) and 0xFF
                sumG += (pixel shr 8) and 0xFF
                sumB += pixel and 0xFF
                count += 1
                x += 2
            }
            y += 2
        }

        if (count == 0L) return RgbColor(0, 0, 0)
        return brighten(
            RgbColor(
                r = (sumR / count).toInt(),
                g = (sumG / count).toInt(),
                b = (sumB / count).toInt(),
            ),
        )
    }

    /** Mirrors `palette.rs::brighten` using single-precision math. */
    fun brighten(color: RgbColor): RgbColor {
        val luminance =
            0.299f * color.r.toFloat() +
                0.587f * color.g.toFloat() +
                0.114f * color.b.toFloat()
        if (luminance >= 90f) return color
        val scale = 90f / max(luminance, 1f)

        fun channel(value: Int): Int = min(255, (value.toFloat() * scale).toInt())
        return RgbColor(channel(color.r), channel(color.g), channel(color.b))
    }

    /**
     * Decodes downloaded bytes, validates dimensions and placeholder rules,
     * center-crops wider artwork to a square, encodes JPEG at quality 95, and
     * extracts the dominant color.
     */
    internal fun processDownloaded(bytes: ByteArray): ProcessedArtwork = process(bytes, forceEncode = true)

    /**
     * Validates an already cached `.img` payload. Valid cached files are reused
     * without re-encoding unless a wide image still needs center cropping.
     */
    internal fun processCached(bytes: ByteArray): ProcessedArtwork = process(bytes, forceEncode = false)

    private fun process(
        bytes: ByteArray,
        forceEncode: Boolean,
    ): ProcessedArtwork {
        if (bytes.isEmpty()) throw ArtworkException("Artwork is empty")
        if (bytes.size > MAX_ARTWORK_IMAGE_BYTES) {
            throw ArtworkException("Artwork byte size exceeds limit")
        }

        val decoded = decodeValidatedBitmap(bytes)
        var cropped: Bitmap? = null
        try {
            val work: Bitmap =
                if (decoded.width > decoded.height) {
                    val left = (decoded.width - decoded.height) / 2
                    Bitmap.createBitmap(decoded, left, 0, decoded.height, decoded.height).also {
                        cropped = it
                    }
                } else {
                    decoded
                }

            val color = dominantColor(work)
            val needsEncode = forceEncode || work !== decoded
            val output = if (needsEncode) encodeJpeg(work) else bytes
            return ProcessedArtwork(
                bytes = output,
                width = work.width,
                height = work.height,
                dominantColor = color,
                reencoded = needsEncode,
            )
        } finally {
            cropped?.recycle()
            decoded.recycle()
        }
    }

    private fun decodeValidatedBitmap(bytes: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) {
            throw ArtworkException("Cannot decode artwork")
        }
        if (width > MAX_ARTWORK_IMAGE_WIDTH || height > MAX_ARTWORK_IMAGE_HEIGHT) {
            throw ArtworkException(
                "Artwork dimensions (${width}x$height) exceed maximum allowed " +
                    "(${MAX_ARTWORK_IMAGE_WIDTH}x${MAX_ARTWORK_IMAGE_HEIGHT})",
            )
        }
        if (width < MIN_ARTWORK_SIDE || height < MIN_ARTWORK_SIDE) {
            throw ArtworkException("Artwork too small (${width}x$height), likely a placeholder")
        }
        if (width.toLong() * height.toLong() * 4L > MAX_ARTWORK_ALLOC_BYTES) {
            throw ArtworkException("Artwork exceeds maximum decode allocation")
        }

        val options =
            BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        val bitmap =
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?: throw ArtworkException("Cannot decode artwork")
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            bitmap.recycle()
            throw ArtworkException("Cannot decode artwork")
        }
        if (isGrayPlaceholder(bitmap)) {
            bitmap.recycle()
            throw ArtworkException("Detected YouTube placeholder thumbnail")
        }
        return bitmap
    }

    private fun encodeJpeg(bitmap: Bitmap): ByteArray {
        val output = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, ARTWORK_JPEG_QUALITY, output)) {
            throw ArtworkException("Cannot encode artwork")
        }
        return output.toByteArray()
    }
}
