package com.greenbugx.ansimuz.artwork

import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import okio.Buffer

/**
 * Coil `2.7.0` fetcher bridging HTTPS artwork URLs through [ArtworkBackend].
 *
 * Returns the backend's validated, square-cropped JPEG bytes as a
 * [SourceResult] so Coil still owns per-request downsampling, memory caching,
 * and bitmap decoding while the backend owns download validation, disk cache,
 * prewarming, and palette extraction.
 */
class ArtworkFetcher(
    private val url: String,
    private val options: Options,
    private val backend: ArtworkBackend,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val asset = backend.fetch(url)
        return SourceResult(
            source = ImageSource(Buffer().write(asset.bytes), options.context),
            mimeType = "image/jpeg",
            dataSource =
                when (asset.source) {
                    ArtworkSource.MEMORY -> DataSource.MEMORY
                    ArtworkSource.DISK -> DataSource.DISK
                    ArtworkSource.NETWORK -> DataSource.NETWORK
                },
        )
    }

    class Factory(
        private val backend: ArtworkBackend,
    ) : Fetcher.Factory<Uri> {
        override fun create(
            data: Uri,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher? {
            // Coil maps String request data through StringMapper to a Uri
            // before selecting a fetcher factory, so this factory is
            // registered for Uri and intercepts HTTPS artwork URLs ahead of
            // Coil's default HttpUriFetcher.
            val url = data.toString()
            if (!isValidArtworkUrl(url)) return null
            return ArtworkFetcher(url, options, backend)
        }
    }
}
