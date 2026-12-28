package com.greenbugx.ansimuz.music.identity

/**
 * A YouTube Music candidate produced by the InnerTube search layer. It carries
 * only catalog identity; no stream URL.
 */
data class CatalogCandidate(
    val videoId: String,
    val title: String,
    val artistNames: List<String>,
    val albumTitle: String?,
    val durationMs: Long?,
)

/**
 * Score for one matched recommendation. [isrcMatched] is true only when a real
 * recording identifier comparison happened (InnerTube page models do not expose
 * ISRC, so this stays false unless a provider supplies it).
 */
data class MatchResult(
    val candidate: CatalogCandidate,
    val score: Double,
    val isrcMatched: Boolean,
)

/**
 * Deterministic recommendation-to-catalog matcher.
 *
 * Rules from the project plan:
 * - Prefer an exact ISRC match when both sides expose one.
 * - Otherwise compare normalized titles, all artist names, duration and
 *   version markers (remix, live, instrumental, sped up, clean/explicit).
 * - Reject ambiguous candidates instead of guessing a different recording.
 */
object TrackMatcher {
    const val ACCEPT_THRESHOLD = 0.72
    const val AMBIGUITY_MARGIN = 0.08
    private const val DURATION_TOLERANCE_MS = 10_000L
    private const val DURATION_HARD_REJECT_MS = 45_000L

    private val VERSION_MARKERS =
        listOf(
            "remix",
            "rmx",
            "live",
            "acoustic",
            "instrumental",
            "karaoke",
            "sped up",
            "spedup",
            "slowed",
            "nightcore",
            "cover",
            "demo",
            "edit",
            "extended",
            "radio edit",
            "remaster",
            "remastered",
            "version",
            "clean",
            "explicit",
        )

    /**
     * Picks the best candidate, or `null` when nothing is confident enough or
     * two candidates are too close to call.
     */
    fun bestMatch(
        title: String,
        artistNames: List<String>,
        durationMs: Long?,
        candidates: List<CatalogCandidate>,
        isrc: String? = null,
        candidateIsrcs: Map<String, String> = emptyMap(),
        albumTitle: String? = null,
    ): MatchResult? {
        if (candidates.isEmpty()) return null
        // An exact recording-identifier match outranks heuristic scoring.
        val exact =
            if (!isrc.isNullOrBlank()) {
                candidates.firstOrNull { candidate ->
                    candidate.videoId.isNotBlank() &&
                        candidateIsrcs[candidate.videoId]?.equals(isrc, ignoreCase = true) == true
                }
            } else {
                null
            }
        if (exact != null) {
            return MatchResult(
                exact,
                score(title, artistNames, durationMs, exact, albumTitle = albumTitle),
                isrcMatched = true,
            )
        }

        val scored =
            candidates
                .map { candidate ->
                    MatchResult(
                        candidate = candidate,
                        score = score(title, artistNames, durationMs, candidate, albumTitle = albumTitle),
                        isrcMatched = false,
                    )
                }.sortedByDescending { it.score }

        val top = scored.first()
        if (top.score < ACCEPT_THRESHOLD) return null
        val second = scored.getOrNull(1)
        if (second != null && top.score - second.score < AMBIGUITY_MARGIN) {
            // Two near-identical recordings: without an exact ISRC match we
            // cannot prove which recording is meant, so reject instead of guessing.
            return null
        }
        return top
    }

    fun score(
        title: String,
        artistNames: List<String>,
        durationMs: Long?,
        candidate: CatalogCandidate,
        albumTitle: String? = null,
    ): Double {
        if (candidate.videoId.isBlank()) return 0.0
        if (title.isBlank() || candidate.title.isBlank()) return 0.0
        if (durationMs != null &&
            candidate.durationMs != null &&
            kotlin.math.abs(durationMs - candidate.durationMs) > DURATION_HARD_REJECT_MS
        ) {
            return 0.0
        }

        val titleScore = titleSimilarity(title, candidate.title)
        val artistScore = artistSimilarity(artistNames, candidate.artistNames)
        val durationScore = durationScore(durationMs, candidate.durationMs)
        val versionPenalty = versionPenalty(title, candidate.title)
        val albumPenalty = albumPenalty(albumTitle, candidate.albumTitle)

        var score = titleScore * 0.55 + artistScore * 0.30 + durationScore * 0.15
        score -= versionPenalty + albumPenalty
        return score.coerceIn(0.0, 1.0)
    }

    /**
     * A conflicting album/version hint is a weak negative signal only when
     * both sides name an album; missing album metadata never penalizes a match.
     */
    private fun albumPenalty(
        expectedAlbum: String?,
        candidateAlbum: String?,
    ): Double {
        val a = normalized(expectedAlbum.orEmpty())
        val b = normalized(candidateAlbum.orEmpty())
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b || a.contains(b) || b.contains(a)) return 0.0
        return 0.10
    }

    private fun durationScore(
        expected: Long?,
        actual: Long?,
    ): Double {
        if (expected == null || actual == null || expected <= 0L || actual <= 0L) return 0.5
        val delta = kotlin.math.abs(expected - actual)
        if (delta > DURATION_HARD_REJECT_MS) return 0.0
        if (delta <= DURATION_TOLERANCE_MS) return 1.0
        return 1.0 - (delta - DURATION_TOLERANCE_MS).toDouble() /
            (DURATION_HARD_REJECT_MS - DURATION_TOLERANCE_MS)
    }

    private fun versionPenalty(
        expectedTitle: String,
        candidateTitle: String,
    ): Double {
        // Version markers live inside brackets, which normalization removes, so
        // compare the raw lowercase titles here.
        val expected = expectedTitle.lowercase()
        val candidate = candidateTitle.lowercase()
        var penalty = 0.0
        for (marker in VERSION_MARKERS) {
            val inExpected = expected.contains(marker)
            val inCandidate = candidate.contains(marker)
            if (inExpected != inCandidate) penalty += 0.35
        }
        return penalty.coerceAtMost(0.70)
    }

    private fun artistSimilarity(
        expected: List<String>,
        actual: List<String>,
    ): Double {
        val expectedSet = expected.map { normalized(it) }.filter { it.isNotEmpty() }.toSet()
        val actualSet = actual.map { normalized(it) }.filter { it.isNotEmpty() }.toSet()
        if (expectedSet.isEmpty() || actualSet.isEmpty()) return 0.5
        val overlap =
            expectedSet.count { name ->
                actualSet.any { it == name || it.contains(name) || name.contains(it) }
            }
        return overlap.toDouble() / expectedSet.size
    }

    private fun titleSimilarity(
        expected: String,
        actual: String,
    ): Double {
        val a = normalized(expected)
        val b = normalized(actual)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val aTokens = a.split(' ').toSet()
        val bTokens = b.split(' ').toSet()
        val union = aTokens + bTokens
        if (union.isEmpty()) return 0.0
        val jaccard = aTokens.intersect(bTokens).size.toDouble() / union.size
        val contains =
            when {
                b.contains(a) || a.contains(b) -> 0.95
                else -> 0.0
            }
        return kotlin.math.max(jaccard, contains)
    }

    /** Lowercase, drop bracket groups and punctuation, keep word boundaries. */
    fun normalized(value: String): String {
        var text = value.lowercase()
        text = text.replace(Regex("\\([^)]*\\)|\\[[^]]*]"), " ")
        text = text.replace(Regex("\\b(feat|ft|featuring|with)\\b.*$"), " ")
        text = text.replace(Regex("[^a-z0-9 ]"), " ")
        return text.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }
}
