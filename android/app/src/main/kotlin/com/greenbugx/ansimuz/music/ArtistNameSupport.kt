package com.greenbugx.ansimuz.music

/**
 * Pure-Kotlin helpers for expanding unsplit artist credit strings into
 * selectable [CatalogArtistRef] entries without breaking single artist names
 * that naturally contain commas (for example `"Tyler, The Creator"`).
 */
internal object ArtistNameSupport {
    private val PROTECTED_COMMA_SUFFIXES =
        listOf(
            "the creator",
            "jr",
            "sr",
            "ii",
            "iii",
            "iv",
            "ph.d",
            "phd",
            "inc",
            "ltd",
        )
    private val FEATURE_OR_BULLET_REGEX =
        Regex("""\s*(?:•|\||\s+feat\.?\s+|\s+ft\.?\s+|\s+with\s+)\s*""", RegexOption.IGNORE_CASE)
    private val PLACEHOLDER_NAMES = setOf("youtube music", "various artists")

    fun expandArtistRefs(artists: List<CatalogArtistRef>): List<CatalogArtistRef> {
        if (artists.isEmpty()) return emptyList()
        val seen = LinkedHashSet<String>()
        val result = ArrayList<CatalogArtistRef>(artists.size)
        for (artist in artists) {
            val cleanName = artist.name.trim()
            if (cleanName.isEmpty()) continue
            val cleanId = artist.artistId?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanId != null) {
                val key = "id:$cleanId"
                if (seen.add(key)) {
                    result.add(
                        CatalogArtistRef(
                            name = cleanName,
                            artistId = cleanId,
                            artworkUrl = artist.artworkUrl,
                        ),
                    )
                }
            } else {
                for (part in splitArtistNames(cleanName)) {
                    val key = "name:${part.lowercase()}"
                    if (seen.add(key)) {
                        result.add(
                            CatalogArtistRef(
                                name = part,
                                artistId = null,
                                artworkUrl = null,
                            ),
                        )
                    }
                }
            }
        }
        return result
    }

    fun parseFallbackArtists(rawArtistDisplay: String): List<CatalogArtistRef> {
        val clean = rawArtistDisplay.trim()
        if (clean.isEmpty() || clean.lowercase() in PLACEHOLDER_NAMES) return emptyList()
        val seen = LinkedHashSet<String>()
        return buildList {
            for (part in splitArtistNames(clean)) {
                val lower = part.lowercase()
                if (lower !in PLACEHOLDER_NAMES && seen.add(lower)) {
                    add(CatalogArtistRef(name = part, artistId = null))
                }
            }
        }
    }

    internal fun splitArtistNames(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val primaryChunks = FEATURE_OR_BULLET_REGEX.split(trimmed)
        val out = ArrayList<String>(primaryChunks.size)
        for (chunk in primaryChunks) {
            splitOnUnprotectedCommas(chunk).forEach { candidate ->
                val clean = candidate.trim()
                if (clean.isNotEmpty()) out.add(clean)
            }
        }
        return out
    }

    private fun splitOnUnprotectedCommas(chunk: String): List<String> {
        val parts = chunk.split(',')
        if (parts.size <= 1) return parts
        val merged = ArrayList<String>(parts.size)
        for (rawPart in parts) {
            val part = rawPart.trim()
            if (part.isEmpty()) continue
            val lower = part.lowercase().trimEnd('.')
            val shouldJoinWithPrevious =
                merged.isNotEmpty() &&
                    PROTECTED_COMMA_SUFFIXES.any { suffix ->
                        if (suffix.endsWith(" ")) lower.startsWith(suffix) else lower == suffix
                    }
            if (shouldJoinWithPrevious) {
                val lastIdx = merged.lastIndex
                merged[lastIdx] = "${merged[lastIdx]}, $part"
            } else {
                merged.add(part)
            }
        }
        return merged
    }
}
