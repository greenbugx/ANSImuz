package com.greenbugx.ansimuz.artwork

import java.net.URI

/** Maximum accepted encoded artwork payload (8 MiB), matching the desktop/Python limits. */
const val MAX_ARTWORK_IMAGE_BYTES: Int = 8 * 1024 * 1024

/** Maximum accepted artwork width before decoding, matching `src/artwork/decode.rs`. */
const val MAX_ARTWORK_IMAGE_WIDTH: Int = 4096

/** Maximum accepted artwork height before decoding, matching `src/artwork/decode.rs`. */
const val MAX_ARTWORK_IMAGE_HEIGHT: Int = 4096

/** Maximum estimated decoded allocation (4096 x 4096 ARGB_8888). */
const val MAX_ARTWORK_ALLOC_BYTES: Long = 64L * 1024L * 1024L

/** Minimum accepted artwork side, matching `MIN_ARTWORK_SIDE` in desktop/Python. */
const val MIN_ARTWORK_SIDE: Int = 200

/** JPEG re-encoding quality, matching `backend/artwork/thumbnails.py`. */
const val ARTWORK_JPEG_QUALITY: Int = 95

/** Network connect/read timeout for artwork downloads in milliseconds. */
const val ARTWORK_DOWNLOAD_TIMEOUT_MS: Int = 8_000

/** Bounded in-memory artwork entry count, matching desktop `MAX_ARTWORK_CACHE_ENTRIES`. */
const val MAX_ARTWORK_CACHE_ENTRIES: Int = 48

/** Additional Android memory guard for cached validated JPEG bytes. */
const val MAX_ARTWORK_MEMORY_BYTES: Long = 16L * 1024L * 1024L

/** Cooldown before retrying a failed artwork URL, matching desktop `RETRY_COOLDOWN`. */
const val ARTWORK_RETRY_COOLDOWN_MS: Long = 5_000L

/** User agent sent with artwork HTTP requests, matching desktop `load_image`. */
const val ARTWORK_USER_AGENT: String = "ANSIMUZ/0.1"

/**
 * Sanitized error raised for invalid URLs, HTTP failures, rejected placeholder
 * images, or decode/encode errors in the native artwork backend.
 */
class ArtworkException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/** Monotonic origin of artwork bytes returned by [ArtworkBackend]. */
enum class ArtworkSource {
    MEMORY,
    DISK,
    NETWORK,
}

/** Brightened RGB triple extracted from an artwork image. */
data class RgbColor(
    val r: Int,
    val g: Int,
    val b: Int,
) {
    fun toArgb(): Int =
        (0xFF shl 24) or
            ((r and 0xFF) shl 16) or
            ((g and 0xFF) shl 8) or
            (b and 0xFF)
}

/**
 * Validated, square-cropped, JPEG-encoded artwork together with its dimensions
 * and palette color.
 */
data class ArtworkAsset(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val dominantColor: RgbColor,
    val source: ArtworkSource,
)

/**
 * Mirrors the desktop/Python FNV-1a 32-bit URI hash used for artwork cache
 * filenames (`{hash:08x}.img`).
 */
fun fnv1a32(value: String): Int {
    var hash = 0x811C9DC5.toInt() // 2166136261
    for (byte in value.toByteArray(Charsets.UTF_8)) {
        hash = hash xor (byte.toInt() and 0xFF)
        hash *= 16_777_619
    }
    return hash
}

/** Returns the stable FNV-1a cache key for [url] (unsigned 8-digit lowercase hex). */
fun artworkCacheKey(url: String): String =
    fnv1a32(url).toUInt().toString(16).padStart(8, '0')

/** Strict HTTPS artwork URL validation shared by the downloader and Coil fetcher. */
fun isValidArtworkUrl(url: String?): Boolean {
    val trimmed = url?.trim()
    if (trimmed.isNullOrEmpty()) return false
    if (trimmed != url) return false
    if (trimmed.any { it <= ' ' || it.code == 0x7F }) return false
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    return !uri.host.isNullOrBlank()
}

/**
 * Mirrors `src/artwork/cache.rs::thumbnail_fallback` and
 * `backend/artwork/thumbnails.py::fetch_square_artwork`: YouTube max-res
 * artwork falls back to `hqdefault` on non-200 responses.
 */
fun thumbnailFallbackUrl(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (host != "img.youtube.com" && host != "i.ytimg.com") return null
    if (!url.contains("maxresdefault")) return null
    return url.replace("maxresdefault", "hqdefault")
}
