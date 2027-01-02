package com.greenbugx.ansimuz.music.recommendation

import com.greenbugx.ansimuz.music.identity.TrackMatcher

/**
 * Pure deterministic filter and relevance ranker for queue recommendation pools.
 *
 * Excludes:
 * - Current / already-queued tracks (including preserved search tails)
 * - Duplicate candidates by `videoId` and normalized `title|artist`
 * - Recently played tracks in Room listening history
 * - Disliked or repeatedly fast-skipped tracks
 *
 * Ranks remaining tracks using provider order, preferred artist affinity,
 * liked artists, seed affinity, and artist variety penalties so autoplay
 * stays musically cohesive without flooding a single artist.
 */
internal object RecommendationRanker {
    private const val MAX_ARTIST_PENALTY_THRESHOLD = 2

    fun selectBatch(
        candidates: List<RecommendedTrackCandidate>,
        request: QueueRecommendationRequest,
        signals: QueueRecommendationUserSignals,
        maxBatchSize: Int = QueueRecommendationRequest.MAX_BATCH_SIZE,
    ): List<RecommendedTrackCandidate> {
        if (candidates.isEmpty()) return emptyList()
        val targetCount =
            request.batchSize.coerceIn(
                QueueRecommendationRequest.MIN_BATCH_SIZE,
                maxBatchSize.coerceAtLeast(QueueRecommendationRequest.MIN_BATCH_SIZE),
            )

        val excludedIds =
            HashSet<String>(
                request.excludeVideoIds.size +
                    signals.recentVideoIds.size +
                    signals.dislikedVideoIds.size +
                    signals.fastSkippedVideoIds.size +
                    1,
            ).apply {
                request.seedVideoId
                    .trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let { add(it) }
                addAll(request.excludeVideoIds)
                addAll(signals.recentVideoIds)
                addAll(signals.dislikedVideoIds)
                addAll(signals.fastSkippedVideoIds)
            }

        val excludedSignatures =
            HashSet<String>(
                request.excludeTrackSignatures.size +
                    signals.recentSignatures.size +
                    signals.dislikedSignatures.size +
                    1,
            ).apply {
                signatureKey(request.seedTitle, request.seedArtist)?.let { add(it) }
                addAll(request.excludeTrackSignatures)
                addAll(signals.recentSignatures)
                addAll(signals.dislikedSignatures)
            }

        val seedSig = signatureKey(request.seedTitle, request.seedArtist)
        val seedArtists = normalizeArtistList(request.seedArtist)
        val seenIds = HashSet<String>(candidates.size)
        val seenSignatures = HashSet<String>(candidates.size)

        val uniqueFiltered = ArrayList<RecommendedTrackCandidate>(candidates.size)
        for (candidate in candidates) {
            val cleanId = candidate.videoId.trim()
            if (cleanId.isEmpty() || candidate.title.isBlank()) continue
            if (!isSafeStreamSourceUrl(candidate.sourceUrl)) continue
            if (cleanId in excludedIds) continue

            val sig = signatureKey(candidate.title, candidate.artist)
            if (sig != null && (sig in excludedSignatures || sig == seedSig)) continue
            if (!seenIds.add(cleanId)) continue
            if (sig != null && !seenSignatures.add(sig)) continue

            uniqueFiltered.add(candidate)
        }

        if (uniqueFiltered.isEmpty()) return emptyList()

        val maxRankBase = uniqueFiltered.maxOf { it.baseRankIndex }.coerceAtLeast(1)
        val baseScored =
            uniqueFiltered
                .map { candidate ->
                    val candidateArtists = normalizeArtistList(candidate.artist)
                    val baseRelevance =
                        (
                            (maxRankBase - candidate.baseRankIndex).coerceAtLeast(0).toDouble() /
                                maxRankBase.toDouble()
                        ) * 4.0

                    val topArtistBoost =
                        candidateArtists.maxOfOrNull { artist ->
                            val count = signals.topArtistWeights[artist] ?: 0
                            minOf(count.toDouble() * 0.35, 2.5)
                        } ?: 0.0

                    val likedArtistBoost = if (candidateArtists.any { it in signals.likedArtists }) 1.25 else 0.0
                    val likedTrackBoost = if (candidate.videoId in signals.likedVideoIds) 1.5 else 0.0
                    val seedArtistAffinity =
                        if (seedArtists.isNotEmpty() &&
                            candidateArtists.any { it in seedArtists }
                        ) {
                            0.75
                        } else {
                            0.0
                        }

                    val totalScore =
                        baseRelevance +
                            topArtistBoost +
                            likedArtistBoost +
                            likedTrackBoost +
                            seedArtistAffinity

                    candidate to totalScore
                }.sortedByDescending { it.second }

        // Greedy diversity selection: lightly penalize repeating the same primary
        // artist inside the same batch so one artist does not dominate every slot.
        val remaining = baseScored.toMutableList()
        val chosen = ArrayList<RecommendedTrackCandidate>(minOf(targetCount, remaining.size))
        val artistCounts = HashMap<String, Int>()

        while (chosen.size < targetCount && remaining.isNotEmpty()) {
            var bestIdx = 0
            var bestEffective = Double.NEGATIVE_INFINITY
            for (i in remaining.indices) {
                val (cand, score) = remaining[i]
                val primaryArtist = primaryNormalizedArtist(cand.artist)
                val count = if (primaryArtist.isNotEmpty()) artistCounts[primaryArtist] ?: 0 else 0
                val penalty =
                    when {
                        count == 0 -> 0.0
                        count < MAX_ARTIST_PENALTY_THRESHOLD -> 1.8 * count
                        else -> 4.0 * count
                    }
                val effective = score - penalty
                if (effective > bestEffective) {
                    bestEffective = effective
                    bestIdx = i
                }
            }
            val picked = remaining.removeAt(bestIdx).first
            chosen.add(picked)
            val primaryArtist = primaryNormalizedArtist(picked.artist)
            if (primaryArtist.isNotEmpty()) {
                artistCounts[primaryArtist] = (artistCounts[primaryArtist] ?: 0) + 1
            }
        }

        return chosen
    }

    fun signatureKey(
        title: String?,
        artist: String?,
    ): String? {
        val cleanTitle = TrackMatcher.normalized(title.orEmpty())
        if (cleanTitle.isEmpty()) return null
        val cleanArtist = primaryNormalizedArtist(artist)
        return "$cleanTitle|$cleanArtist"
    }

    fun normalizeArtistList(rawArtist: String?): Set<String> {
        val raw = rawArtist?.trim().orEmpty()
        if (raw.isEmpty()) return emptySet()
        return raw
            .split(",", "&", "•", "feat.", "ft.", "featuring")
            .map { TrackMatcher.normalized(it) }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    fun primaryNormalizedArtist(rawArtist: String?): String {
        val raw = rawArtist?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val first = raw.split(",", "&", "•").firstOrNull().orEmpty()
        return TrackMatcher.normalized(first)
    }

    private fun isSafeStreamSourceUrl(raw: String): Boolean {
        val lower = raw.trim().lowercase()
        return (lower.startsWith("https://") || lower.startsWith("http://")) &&
            !lower.contains("googlevideo.com")
    }
}
