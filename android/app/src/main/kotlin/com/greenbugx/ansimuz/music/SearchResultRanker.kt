package com.greenbugx.ansimuz.music

import java.text.Normalizer
import java.util.Locale

/**
 * Unified query-relevance ranker that mixes verified Artists, Albums/EPs, and
 * Songs into a single score-ordered list without section silos.
 */
internal object SearchResultRanker {
    private const val ARTIST_EXACT_BASE = 1480
    private const val ARTIST_MONTHLY_BONUS = 50
    private const val ARTIST_QUERY_IN_NAME_BASE = 920
    private const val ARTIST_PARTIAL_BASE = 340
    private const val ARTIST_PARTIAL_SCALE = 300
    private const val ARTIST_FALLBACK_BASE = 240

    private const val FULL_MATCH_BASE = 1380
    private const val EXACT_CLEAN_BONUS = 20
    private const val EXACT_ALBUM_TITLE_BASE = 1080
    private const val EXACT_SONG_TITLE_BASE = 1090
    private const val SONG_ALBUM_ARTIST_BASE = 1020
    private const val TITLE_ARTIST_PARTIAL_BASE = 900
    private const val TITLE_ARTIST_PARTIAL_SCALE = 250
    private const val TITLE_TOKEN_MATCH_BASE = 740
    private const val TITLE_TOKEN_MATCH_SCALE = 300
    private const val SONG_ALBUM_ONLY_BASE = 860
    private const val SONG_SINGLE_OR_EXACT_ARTIST_BASE = 890
    private const val SONG_PRIMARY_ARTIST_BASE = 860
    private const val SONG_FEATURED_ARTIST_BASE = 790
    private const val ALBUM_ARTIST_ONLY_BASE = 460
    private const val FALLBACK_SONG_SCALE = 450
    private const val FALLBACK_ALBUM_SCALE = 400

    private const val CORROBORATION_BONUS = 80
    private const val MAX_RANK_BONUS = 120
    private const val RANK_STEP = 10
    private const val DERIVATIVE_VERSION_PENALTY = 180
    private const val ACOUSTIC_VERSION_PENALTY = 140
    private const val EDITION_VERSION_PENALTY = 20

    private val COMBINING_MARKS = Regex("""\p{InCombiningDiacriticalMarks}+""")
    private val PARENS_AND_BRACKETS = Regex("""\([^)]*\)|\[[^]]*]""")
    private val FEAT_SUFFIX = Regex("""\b(feat|ft|featuring|with)\b.*$""", RegexOption.IGNORE_CASE)
    private val NON_ALNUM_UNICODE = Regex("""[^\p{L}\p{N} ]""")
    private val WHITESPACE = Regex("""\s+""")

    private val DERIVATIVE_MARKERS =
        listOf(
            "slowed",
            "sped up",
            "spedup",
            "reverb",
            "remix",
            "rmx",
            "cover",
            "karaoke",
            "instrumental",
            "acapella",
            "a cappella",
            "nightcore",
            "8d",
            "lofi",
            "lo fi",
            "tribute",
            "parody",
            "live",
            "demo",
        )
    private val EDITION_MARKERS = listOf("deluxe", "expanded", "anniversary", "complete", "bonus track")

    private data class QueryContext(
        val baseNorm: String,
        val fullNorm: String,
        val baseTokens: List<String>,
        val fullTokens: List<String>,
        val corroboratedArtists: Set<String>,
    )

    private data class ScoredEntry(
        val score: Int,
        val tieKindOrder: Int,
        val tieIndex: Int,
        val item: MusicSearchFeedItem,
    )

    fun rankMixedItems(
        query: String,
        songs: List<MusicSearchResult>,
        artists: List<MusicSearchArtist>,
        albums: List<MusicSearchAlbum>,
    ): List<MusicSearchFeedItem> {
        val ctx = buildQueryContext(query, songs, artists, albums)
        val scored = ArrayList<ScoredEntry>(artists.size + albums.size + songs.size)
        artists.forEachIndexed { idx, artist ->
            scored.add(
                ScoredEntry(
                    score = scoreArtist(artist, idx, ctx),
                    tieKindOrder = 0,
                    tieIndex = idx,
                    item = MusicSearchFeedItem.Artist(artist),
                ),
            )
        }
        songs.forEachIndexed { idx, song ->
            scored.add(
                ScoredEntry(
                    score = scoreSong(song, idx, ctx),
                    tieKindOrder = 1,
                    tieIndex = idx,
                    item = MusicSearchFeedItem.Song(song),
                ),
            )
        }
        albums.forEachIndexed { idx, album ->
            scored.add(
                ScoredEntry(
                    score = scoreAlbum(album, idx, ctx),
                    tieKindOrder = 2,
                    tieIndex = idx,
                    item = MusicSearchFeedItem.Album(album),
                ),
            )
        }
        val seen = HashSet<String>(scored.size)
        return scored
            .sortedWith(
                compareByDescending<ScoredEntry> { it.score }
                    .thenBy { it.tieKindOrder }
                    .thenBy { it.tieIndex },
            ).map { it.item }
            .filter { seen.add(it.stableKey) }
    }

    internal fun scoreArtist(
        artist: MusicSearchArtist,
        index: Int,
        query: String,
        corroboratedArtists: Set<String> = emptySet(),
    ): Int {
        val ctx =
            QueryContext(
                baseNorm = normalizeBase(query),
                fullNorm = normalizeFull(query),
                baseTokens = tokenize(normalizeBase(query)),
                fullTokens = tokenize(normalizeFull(query)),
                corroboratedArtists = corroboratedArtists,
            )
        return scoreArtist(artist, index, ctx)
    }

    private fun scoreArtist(
        artist: MusicSearchArtist,
        index: Int,
        ctx: QueryContext,
    ): Int {
        val aNorm = normalizeBase(artist.name)
        val aTokens = tokenize(aNorm)
        val qTokens = ctx.baseTokens
        val allQueryInArtist = qTokens.isNotEmpty() && qTokens.all { it in aTokens }
        val anyArtistInQuery = aTokens.isNotEmpty() && aTokens.all { it in qTokens }
        val hasMonthly = artist.description?.contains("monthly", ignoreCase = true) == true
        val base =
            when {
                aNorm.isNotEmpty() && aNorm == ctx.baseNorm ->
                    ARTIST_EXACT_BASE + if (hasMonthly) ARTIST_MONTHLY_BONUS else 0
                allQueryInArtist -> ARTIST_QUERY_IN_NAME_BASE
                anyArtistInQuery || (aNorm.isNotEmpty() && containsWholePhrase(ctx.baseNorm, aNorm)) -> {
                    val matched = qTokens.count { it in aTokens }.toDouble()
                    val coverage = matched / qTokens.size.coerceAtLeast(1)
                    ARTIST_PARTIAL_BASE + (coverage * ARTIST_PARTIAL_SCALE).toInt()
                }
                else -> ARTIST_FALLBACK_BASE
            }
        return base + rankBonus(index)
    }

    private fun scoreAlbum(
        album: MusicSearchAlbum,
        index: Int,
        ctx: QueryContext,
    ): Int {
        val tBase = normalizeBase(album.title)
        val tFull = normalizeFull(album.title)
        val tTokens = tokenize(tBase)
        val tFullTokens = tokenize(tFull)
        val artistNorms = album.artists.map(::normalizeBase).filter { it.isNotEmpty() }
        val artistTokens = artistNorms.flatMap(::tokenize).toSet()
        val combinedTokens = tFullTokens.toSet() + artistTokens

        val qTokens = ctx.baseTokens
        val titleMatchesWholeQuery =
            tBase.isNotEmpty() && (tFull == ctx.fullNorm || tBase == ctx.baseNorm)
        val titleMatchedCount = tTokens.count { it in qTokens }
        val allTitleInQuery = tTokens.isNotEmpty() && titleMatchedCount == tTokens.size
        val artistMatched = anyArtistMatched(artistNorms, artistTokens, ctx.baseNorm, qTokens)
        val queryCovered = qTokens.isNotEmpty() && qTokens.all { it in combinedTokens }

        val base =
            when {
                queryCovered && allTitleInQuery && artistMatched -> {
                    val cleanBonus = if (tFull == tBase) EXACT_CLEAN_BONUS else 0
                    FULL_MATCH_BASE + cleanBonus
                }
                titleMatchesWholeQuery -> EXACT_ALBUM_TITLE_BASE
                allTitleInQuery || (qTokens.isNotEmpty() && qTokens.all { it in tFullTokens }) -> {
                    val overlap = overlapRatio(tTokens, qTokens)
                    TITLE_TOKEN_MATCH_BASE + (overlap * TITLE_TOKEN_MATCH_SCALE).toInt()
                }
                titleMatchedCount > 0 && artistMatched -> {
                    val titleCov = titleMatchedCount.toDouble() / tTokens.size.coerceAtLeast(1)
                    TITLE_ARTIST_PARTIAL_BASE + (titleCov * TITLE_ARTIST_PARTIAL_SCALE).toInt()
                }
                artistMatched -> ALBUM_ARTIST_ONLY_BASE
                else -> {
                    val cov = qTokens.count { it in combinedTokens }.toDouble() / qTokens.size.coerceAtLeast(1)
                    (cov * FALLBACK_ALBUM_SCALE).toInt()
                }
            }
        val corroboration = if (artistNorms.any { it in ctx.corroboratedArtists }) CORROBORATION_BONUS else 0
        val penalty = versionPenalty(tFull, ctx.fullNorm)
        return base + corroboration + rankBonus(index) - penalty
    }

    private fun scoreSong(
        song: MusicSearchResult,
        index: Int,
        ctx: QueryContext,
    ): Int {
        val tBase = normalizeBase(song.title)
        val tFull = normalizeFull(song.title)
        val tTokens = tokenize(tBase)
        val tFullTokens = tokenize(tFull)
        val artistNorms = song.artists.map(::normalizeBase).filter { it.isNotEmpty() }
        val primaryArtist = artistNorms.firstOrNull()
        val artistTokens = artistNorms.flatMap(::tokenize).toSet()
        val albumNorm = song.album?.let(::normalizeBase).orEmpty()
        val albumTokens = tokenize(albumNorm)
        val titleArtistTokens = tFullTokens.toSet() + artistTokens
        val allCombined = titleArtistTokens + albumTokens

        val qTokens = ctx.baseTokens
        val titleMatchesWholeQuery =
            tBase.isNotEmpty() && (tFull == ctx.fullNorm || tBase == ctx.baseNorm)
        val allTitleInQuery = tTokens.isNotEmpty() && tTokens.all { it in qTokens }
        val artistMatched = anyArtistMatched(artistNorms, artistTokens, ctx.baseNorm, qTokens)
        val albumMatched =
            albumNorm.isNotEmpty() &&
                (albumNorm == ctx.baseNorm || (albumTokens.isNotEmpty() && albumTokens.all { it in qTokens }))
        val titleArtistCovered = qTokens.isNotEmpty() && qTokens.all { it in titleArtistTokens }
        val allCombinedCovered = qTokens.isNotEmpty() && qTokens.all { it in allCombined }

        val base =
            when {
                titleArtistCovered && allTitleInQuery && artistMatched -> {
                    val cleanBonus = if (tFull == tBase) EXACT_CLEAN_BONUS else 0
                    FULL_MATCH_BASE + cleanBonus
                }
                titleMatchesWholeQuery -> EXACT_SONG_TITLE_BASE
                allCombinedCovered && albumMatched && artistMatched -> SONG_ALBUM_ARTIST_BASE
                allTitleInQuery || (qTokens.isNotEmpty() && qTokens.all { it in tFullTokens }) -> {
                    val overlap = overlapRatio(tTokens, qTokens)
                    TITLE_TOKEN_MATCH_BASE + (overlap * TITLE_TOKEN_MATCH_SCALE).toInt()
                }
                albumMatched -> SONG_ALBUM_ONLY_BASE
                artistMatched -> songArtistOnlyScore(artistNorms, primaryArtist, ctx.baseNorm, qTokens)
                else -> {
                    val cov = qTokens.count { it in allCombined }.toDouble() / qTokens.size.coerceAtLeast(1)
                    (cov * FALLBACK_SONG_SCALE).toInt()
                }
            }
        val corroboration = if (artistNorms.any { it in ctx.corroboratedArtists }) CORROBORATION_BONUS else 0
        val penalty = versionPenalty(tFull, ctx.fullNorm)
        return base + corroboration + rankBonus(index) - penalty
    }

    private fun songArtistOnlyScore(
        artistNorms: List<String>,
        primaryArtist: String?,
        qNorm: String,
        qTokens: List<String>,
    ): Int {
        val exactLead = primaryArtist == qNorm || (artistNorms.size == 1 && artistNorms.first() == qNorm)
        val primaryMatches =
            primaryArtist != null &&
                (containsWholePhrase(qNorm, primaryArtist) || tokenize(primaryArtist).all { it in qTokens })
        return when {
            exactLead -> SONG_SINGLE_OR_EXACT_ARTIST_BASE
            primaryMatches -> SONG_PRIMARY_ARTIST_BASE
            else -> SONG_FEATURED_ARTIST_BASE
        }
    }

    private fun buildQueryContext(
        query: String,
        songs: List<MusicSearchResult>,
        artists: List<MusicSearchArtist>,
        albums: List<MusicSearchAlbum>,
    ): QueryContext {
        val baseNorm = normalizeBase(query)
        val fullNorm = normalizeFull(query)
        val counts = HashMap<String, Int>()
        songs.forEach { song ->
            song.artists.map(::normalizeBase).filter { it.isNotEmpty() }.distinct().forEach { name ->
                counts[name] = (counts[name] ?: 0) + 1
            }
        }
        albums.forEach { album ->
            album.artists.map(::normalizeBase).filter { it.isNotEmpty() }.distinct().forEach { name ->
                counts[name] = (counts[name] ?: 0) + 1
            }
        }
        val corroborated = HashSet<String>()
        artists.forEach { artist ->
            val norm = normalizeBase(artist.name)
            if (norm.isNotEmpty()) corroborated.add(norm)
        }
        counts.forEach { (name, count) ->
            if (count >= 2) corroborated.add(name)
        }
        return QueryContext(
            baseNorm = baseNorm,
            fullNorm = fullNorm,
            baseTokens = tokenize(baseNorm),
            fullTokens = tokenize(fullNorm),
            corroboratedArtists = corroborated,
        )
    }

    private fun anyArtistMatched(
        artistNorms: List<String>,
        artistTokens: Set<String>,
        qNorm: String,
        qTokens: List<String>,
    ): Boolean {
        if (qTokens.isEmpty() || artistNorms.isEmpty()) return false
        return artistNorms.any { name ->
            name == qNorm ||
                containsWholePhrase(qNorm, name) ||
                (tokenize(name).let { tokens -> tokens.isNotEmpty() && tokens.all { it in qTokens } })
        } ||
            (qTokens.all { it in artistTokens })
    }

    private fun versionPenalty(
        candidateFullNorm: String,
        queryFullNorm: String,
    ): Int {
        var penalty = 0
        val hasUnrequestedDerivative =
            DERIVATIVE_MARKERS.any { marker ->
                containsWholePhrase(candidateFullNorm, marker) && !containsWholePhrase(queryFullNorm, marker)
            }
        if (hasUnrequestedDerivative) penalty += DERIVATIVE_VERSION_PENALTY
        if (containsWholePhrase(candidateFullNorm, "acoustic") && !containsWholePhrase(queryFullNorm, "acoustic")) {
            penalty += ACOUSTIC_VERSION_PENALTY
        }
        val hasUnrequestedEdition =
            EDITION_MARKERS.any { marker ->
                containsWholePhrase(candidateFullNorm, marker) && !containsWholePhrase(queryFullNorm, marker)
            }
        if (hasUnrequestedEdition) penalty += EDITION_VERSION_PENALTY
        return penalty
    }

    private fun rankBonus(index: Int): Int = (MAX_RANK_BONUS - index * RANK_STEP).coerceAtLeast(0)

    private fun overlapRatio(
        a: List<String>,
        b: List<String>,
    ): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val matched = a.toSet().intersect(b.toSet()).size
        return matched.toDouble() / maxOf(a.size, b.size)
    }

    internal fun containsWholePhrase(
        haystackNorm: String,
        needleNorm: String,
    ): Boolean {
        if (haystackNorm.isEmpty() || needleNorm.isEmpty()) return false
        return " $haystackNorm ".contains(" $needleNorm ")
    }

    internal fun normalizeBase(raw: String): String {
        val stripped =
            raw
                .replace(PARENS_AND_BRACKETS, " ")
                .replace(FEAT_SUFFIX, " ")
        return normalizeFull(stripped)
    }

    internal fun normalizeFull(raw: String): String {
        val folded =
            Normalizer
                .normalize(raw, Normalizer.Form.NFD)
                .replace(COMBINING_MARKS, "")
                .lowercase(Locale.ROOT)
                .replace(NON_ALNUM_UNICODE, " ")
        return WHITESPACE.split(folded.trim()).filter { it.isNotEmpty() }.joinToString(" ")
    }

    internal fun tokenize(normalized: String): List<String> = normalized.split(' ').filter { it.isNotEmpty() }
}
