package com.greenbugx.ansimuz.artwork

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI

/**
 * Injectable artwork byte source. Production uses [HttpArtworkDownloader];
 * instrumentation tests can supply deterministic local image bytes.
 */
fun interface ArtworkDownloader {
    fun download(url: String): ByteArray
}

/**
 * HTTPS-only artwork downloader mirroring desktop `src/artwork/cache.rs`:
 * 8-second timeouts, 8 MiB streaming cap, `ANSIMUZ/0.1` user agent, and
 * YouTube `maxresdefault` -> `hqdefault` fallback on non-200 responses.
 */
class HttpArtworkDownloader : ArtworkDownloader {
    override fun download(url: String): ByteArray {
        if (!isValidArtworkUrl(url)) {
            throw ArtworkException("Artwork URL must be HTTPS")
        }

        var connection: HttpURLConnection? = null
        try {
            var target = url
            connection = openConnection(target)
            var code = connection.responseCode

            if (code != HttpURLConnection.HTTP_OK) {
                val fallback = thumbnailFallbackUrl(target)
                if (fallback != null) {
                    connection.disconnect()
                    connection = openConnection(fallback)
                    target = fallback
                    code = connection.responseCode
                }
            }

            if (!connection.url.protocol.equals("https", ignoreCase = true)) {
                throw ArtworkException("Artwork URL must be HTTPS")
            }
            if (code !in 200..299) {
                throw ArtworkException("Artwork HTTP error: $code")
            }

            val contentLength = connection.contentLengthLong
            if (contentLength > MAX_ARTWORK_IMAGE_BYTES.toLong()) {
                throw ArtworkException("Artwork image is too large")
            }

            val initialCapacity =
                contentLength
                    .takeIf { it in 1L..MAX_ARTWORK_IMAGE_BYTES.toLong() }
                    ?.toInt()
                    ?: 0
            val output = ByteArrayOutputStream(initialCapacity)
            val buffer = ByteArray(8 * 1024)
            var total = 0
            connection.inputStream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (total + read > MAX_ARTWORK_IMAGE_BYTES) {
                        throw ArtworkException("Artwork image is too large")
                    }
                    output.write(buffer, 0, read)
                    total += read
                }
            }
            if (total == 0) {
                throw ArtworkException("Artwork response was empty")
            }
            return output.toByteArray()
        } catch (error: ArtworkException) {
            throw error
        } catch (error: Exception) {
            throw ArtworkException(
                "Artwork download failed: ${error.message ?: error.javaClass.simpleName}",
                error,
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun openConnection(url: String): HttpURLConnection {
        val uri =
            runCatching { URI(url) }.getOrNull()
                ?: throw ArtworkException("Artwork URL is invalid")
        val connection =
            (uri.toURL().openConnection() as? HttpURLConnection)
                ?: throw ArtworkException("Artwork URL is not HTTP")
        connection.connectTimeout = ARTWORK_DOWNLOAD_TIMEOUT_MS
        connection.readTimeout = ARTWORK_DOWNLOAD_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", ARTWORK_USER_AGENT)
        connection.setRequestProperty("Accept", "image/*")
        return connection
    }
}
