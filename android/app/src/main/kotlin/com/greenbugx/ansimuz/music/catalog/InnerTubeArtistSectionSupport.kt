package com.greenbugx.ansimuz.music.catalog

import com.metrolist.innertubex.pages.AlbumItem
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

/** Partitioned artist release items along with their normalized display label. */
internal data class ArtistReleasePartition(
    val eps: List<Pair<AlbumItem, String>>,
    val albums: List<Pair<AlbumItem, String>>,
    val singles: List<Pair<AlbumItem, String>>,
)

/**
 * Helpers for gunzipping observed `/youtubei/v1/browse` responses and
 * partitioning InnerTube Artist page releases into EP, Album, and Single groups.
 */
internal object InnerTubeArtistSectionSupport {
    private const val GZIP_MAGIC_0 = 0x1F
    private const val GZIP_MAGIC_1 = 0x8B
    private const val BYTE_MASK = 0xFF
    private const val GZIP_BUFFER_BYTES = 8_192

    fun gunzipIfNeeded(
        bytes: ByteArray,
        contentEncoding: String?,
        maxBytes: Int,
    ): ByteArray {
        val hasGzipMagic =
            bytes.size >= 2 &&
                (bytes[0].toInt() and BYTE_MASK) == GZIP_MAGIC_0 &&
                (bytes[1].toInt() and BYTE_MASK) == GZIP_MAGIC_1
        val isGzip = hasGzipMagic || contentEncoding?.contains("gzip", ignoreCase = true) == true
        if (!isGzip) return bytes
        return GZIPInputStream(ByteArrayInputStream(bytes)).use { gzip ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(GZIP_BUFFER_BYTES)
            var total = 0
            var read = gzip.read(buffer)
            while (read != -1) {
                if (read > 0) {
                    total += read
                    if (total > maxBytes) {
                        throw CatalogUnavailableException("Decompressed browse response exceeded byte limit.")
                    }
                    out.write(buffer, 0, read)
                }
                read = gzip.read(buffer)
            }
            out.toByteArray()
        }
    }

    fun partitionArtistReleases(
        albumSectionItems: List<AlbumItem>,
        dedicatedEpSectionItems: List<AlbumItem>,
        singleSectionItems: List<AlbumItem>,
        releaseTypes: Map<String, String>,
    ): ArtistReleasePartition {
        val eps = ArrayList<Pair<AlbumItem, String>>()
        val albums = ArrayList<Pair<AlbumItem, String>>()
        val singles = ArrayList<Pair<AlbumItem, String>>()
        val seen = HashSet<String>()

        fun addItem(
            item: AlbumItem,
            defaultType: String,
        ) {
            if (item.id.isBlank() || !seen.add(item.id)) return
            when (releaseTypes[item.id]) {
                InnerTubeReleaseTypeParser.TYPE_EP -> eps.add(item to "EP")
                InnerTubeReleaseTypeParser.TYPE_SINGLE -> singles.add(item to "Single")
                InnerTubeReleaseTypeParser.TYPE_ALBUM -> albums.add(item to "Album")
                else ->
                    when (defaultType) {
                        InnerTubeReleaseTypeParser.TYPE_EP -> eps.add(item to "EP")
                        InnerTubeReleaseTypeParser.TYPE_SINGLE -> singles.add(item to "Single")
                        else -> albums.add(item to "Album")
                    }
            }
        }
        dedicatedEpSectionItems.forEach { addItem(it, InnerTubeReleaseTypeParser.TYPE_EP) }
        albumSectionItems.forEach { addItem(it, InnerTubeReleaseTypeParser.TYPE_ALBUM) }
        singleSectionItems.forEach { addItem(it, InnerTubeReleaseTypeParser.TYPE_SINGLE) }
        return ArtistReleasePartition(eps = eps, albums = albums, singles = singles)
    }

    fun filterArtistSectionItems(
        items: List<AlbumItem>,
        wantedSection: String,
        releaseTypes: Map<String, String>,
    ): List<Pair<AlbumItem, String?>> =
        items
            .distinctBy { it.id }
            .mapNotNull { album ->
                val rawType = releaseTypes[album.id]
                val isEpMatch =
                    rawType == InnerTubeReleaseTypeParser.TYPE_EP ||
                        (releaseTypes.isEmpty() && rawType != InnerTubeReleaseTypeParser.TYPE_SINGLE)
                val keep =
                    when (wantedSection) {
                        "eps" ->
                            rawType != InnerTubeReleaseTypeParser.TYPE_SINGLE &&
                                rawType != InnerTubeReleaseTypeParser.TYPE_ALBUM &&
                                isEpMatch
                        "albums" ->
                            rawType != InnerTubeReleaseTypeParser.TYPE_SINGLE &&
                                rawType != InnerTubeReleaseTypeParser.TYPE_EP
                        "singles" ->
                            rawType != InnerTubeReleaseTypeParser.TYPE_EP &&
                                rawType != InnerTubeReleaseTypeParser.TYPE_ALBUM
                        else -> true
                    }
                if (!keep) null else album to displayLabel(rawType, wantedSection)
            }

    private fun displayLabel(
        rawType: String?,
        wantedSection: String,
    ): String? =
        when (rawType) {
            InnerTubeReleaseTypeParser.TYPE_EP -> "EP"
            InnerTubeReleaseTypeParser.TYPE_SINGLE -> "Single"
            InnerTubeReleaseTypeParser.TYPE_ALBUM -> "Album"
            else ->
                when (wantedSection) {
                    "eps" -> "EP"
                    "albums" -> "Album"
                    "singles" -> "Single"
                    else -> null
                }
        }
}
