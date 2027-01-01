package com.greenbugx.ansimuz.taste

import com.greenbugx.ansimuz.history.ArtistPlayRow
import com.greenbugx.ansimuz.history.TrackPlayRow
import com.greenbugx.ansimuz.music.identity.TrackMatcher
import kotlin.math.exp

/** One weighted artist seed derived from explicit picks and listening history. */
data class TasteArtistSeed(
    val artistId: String,
    val displayName: String,
    val channelId: String?,
    val artworkUrl: String?,
    val weight: Double,
)

/** One weighted song seed derived from real playback history. */
data class TasteSongSeed(
    val videoId: String,
    val title: String,
    val artist: String,
    val weight: Double,
)

/** One weighted mood/genre seed with its YouTube Music browse request parameters. */
data class TasteCategorySeed(
    val id: String,
    val displayName: String,
    val categoryId: String,
    val browseParams: String?,
    val weight: Double,
)

/**
 * Deterministic taste profile consumed by the non-Monochrome Home feed builder.
 * Explicit onboarding/settings picks fade over roughly four weeks while real
 * plays decay by recency and are reduced by skip/dislike penalties.
 */
data class TasteProfile(
    val topArtists: List<TasteArtistSeed> = emptyList(),
    val seedSongs: List<TasteSongSeed> = emptyList(),
    val moods: List<TasteCategorySeed> = emptyList(),
    val genres: List<TasteCategorySeed> = emptyList(),
    val preferenceKey: String = "",
)

object TasteProfileBuilder {
    const val EXPLICIT_FADE_MS = 28L * 24L * 60L * 60L * 1000L
    const val PLAY_RECENCY_DECAY_MS = 14L * 24L * 60L * 60L * 1000L
    private const val EXPLICIT_ARTIST_WEIGHT = 4.0
    private const val EXPLICIT_CATEGORY_WEIGHT = 3.0
    private const val PLAY_ARTIST_UNIT_WEIGHT = 0.75
    private const val PLAY_SONG_UNIT_WEIGHT = 1.0
    private const val TOP_ARTIST_ROW_WEIGHT = 0.5
    private const val DISLIKE_PENALTY = 2.0
    private const val FAST_SKIP_PENALTY = 1.0
    private const val MAX_ARTIST_SEEDS = 12
    private const val MAX_SEED_SONGS = 2
    private const val MAX_CATEGORY_SEEDS = 8

    fun build(
        genres: List<TasteGenre>,
        moods: List<TasteMood>,
        artists: List<TasteArtist>,
        plays: List<TrackPlayRow>,
        topArtists: List<ArtistPlayRow> = emptyList(),
        dislikedVideoIds: Set<String> = emptySet(),
        dislikedSignatures: Set<String> = emptySet(),
        fastSkippedVideoIds: Set<String> = emptySet(),
        userName: String = "",
        nowEpochMs: Long,
    ): TasteProfile {
        val preferenceKey = preferenceFingerprint(userName, genres, moods, artists)
        val artistBuckets = LinkedHashMap<String, ArtistAccumulator>()
        val categoryGenreBuckets = LinkedHashMap<String, CategoryAccumulator>()
        val categoryMoodBuckets = LinkedHashMap<String, CategoryAccumulator>()

        accumulateExplicitChoices(
            genres = genres,
            moods = moods,
            artists = artists,
            nowEpochMs = nowEpochMs,
            categoryGenreBuckets = categoryGenreBuckets,
            categoryMoodBuckets = categoryMoodBuckets,
            artistBuckets = artistBuckets,
        )

        val normalizedDislikedSignatures =
            dislikedSignatures.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val songCandidates =
            accumulatePlays(
                plays = plays,
                dislikedVideoIds = dislikedVideoIds,
                normalizedDislikedSignatures = normalizedDislikedSignatures,
                fastSkippedVideoIds = fastSkippedVideoIds,
                nowEpochMs = nowEpochMs,
                artistBuckets = artistBuckets,
            )
        accumulateTopArtistRows(topArtists, nowEpochMs, artistBuckets)

        return TasteProfile(
            topArtists = buildTopArtistSeeds(artistBuckets),
            seedSongs = buildSeedSongs(songCandidates, dislikedVideoIds, fastSkippedVideoIds),
            moods = categorySeeds(categoryMoodBuckets),
            genres = categorySeeds(categoryGenreBuckets),
            preferenceKey = preferenceKey,
        )
    }

    private fun accumulateExplicitChoices(
        genres: List<TasteGenre>,
        moods: List<TasteMood>,
        artists: List<TasteArtist>,
        nowEpochMs: Long,
        categoryGenreBuckets: MutableMap<String, CategoryAccumulator>,
        categoryMoodBuckets: MutableMap<String, CategoryAccumulator>,
        artistBuckets: MutableMap<String, ArtistAccumulator>,
    ) {
        genres.filter { it.id.isNotBlank() && it.displayName.isNotBlank() }.forEach { genre ->
            val weight = explicitWeight(genre.addedAtEpochMs, nowEpochMs, EXPLICIT_CATEGORY_WEIGHT)
            addCategory(categoryGenreBuckets, genre.toOption(), weight)
        }
        moods.filter { it.id.isNotBlank() && it.displayName.isNotBlank() }.forEach { mood ->
            val weight = explicitWeight(mood.addedAtEpochMs, nowEpochMs, EXPLICIT_CATEGORY_WEIGHT)
            addCategory(categoryMoodBuckets, mood.toOption(), weight)
        }
        artists.filter { it.id.isNotBlank() && it.displayName.isNotBlank() }.forEach { artist ->
            val weight = explicitWeight(artist.addedAtEpochMs, nowEpochMs, EXPLICIT_ARTIST_WEIGHT)
            addArtist(
                buckets = artistBuckets,
                key = artist.displayName,
                displayName = artist.displayName,
                channelId = artist.channelId ?: artist.id.takeIf { MonochromeArtistIdGuard.isChannelLike(it) },
                artworkUrl = artist.artworkUrl,
                weight = weight,
            )
        }
    }

    private fun accumulatePlays(
        plays: List<TrackPlayRow>,
        dislikedVideoIds: Set<String>,
        normalizedDislikedSignatures: Set<String>,
        fastSkippedVideoIds: Set<String>,
        nowEpochMs: Long,
        artistBuckets: MutableMap<String, ArtistAccumulator>,
    ): List<Pair<TrackPlayRow, Double>> {
        val songCandidates = ArrayList<Pair<TrackPlayRow, Double>>()
        for (play in plays) {
            if (play.videoId.isBlank() || play.title.isBlank()) continue
            val signature =
                TrackMatcher.normalized(play.title) + "|" +
                    TrackMatcher.normalized(play.artist.substringBefore(','))
            val penalized =
                play.videoId in dislikedVideoIds ||
                    play.videoId in fastSkippedVideoIds ||
                    signature in normalizedDislikedSignatures
            var weight = playWeight(play.playCount, play.lastPlayedAtEpochMs, nowEpochMs, PLAY_SONG_UNIT_WEIGHT)
            if (play.videoId in dislikedVideoIds) weight -= DISLIKE_PENALTY
            if (play.videoId in fastSkippedVideoIds) weight -= FAST_SKIP_PENALTY
            if (signature in normalizedDislikedSignatures) weight -= DISLIKE_PENALTY
            if (!penalized || weight > 0.0) {
                songCandidates.add(play to weight)
            }
            if (!penalized) {
                val artistWeight =
                    playWeight(play.playCount, play.lastPlayedAtEpochMs, nowEpochMs, PLAY_ARTIST_UNIT_WEIGHT)
                splitPlayArtists(play.artist).forEach { name ->
                    addArtist(
                        buckets = artistBuckets,
                        key = name,
                        displayName = name,
                        channelId = null,
                        artworkUrl = null,
                        weight = artistWeight,
                    )
                }
            }
        }
        return songCandidates
    }

    private fun splitPlayArtists(raw: String): List<String> =
        raw
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(raw.trim()) }

    private fun accumulateTopArtistRows(
        topArtists: List<ArtistPlayRow>,
        nowEpochMs: Long,
        artistBuckets: MutableMap<String, ArtistAccumulator>,
    ) {
        topArtists.forEach { row ->
            val name = row.artist.trim()
            if (name.isNotEmpty()) {
                addArtist(
                    buckets = artistBuckets,
                    key = name,
                    displayName = name,
                    channelId = null,
                    artworkUrl = null,
                    weight =
                        playWeight(
                            row.playCount,
                            row.lastPlayedAtEpochMs,
                            nowEpochMs,
                            TOP_ARTIST_ROW_WEIGHT,
                        ),
                )
            }
        }
    }

    private fun buildTopArtistSeeds(artistBuckets: Map<String, ArtistAccumulator>): List<TasteArtistSeed> =
        artistBuckets.values
            .filter { it.weight > 0.0 }
            .sortedWith(
                compareByDescending<ArtistAccumulator> { it.weight }
                    .thenBy { it.displayName.lowercase() }
                    .thenBy { it.channelId.orEmpty() },
            ).take(MAX_ARTIST_SEEDS)
            .map { bucket ->
                TasteArtistSeed(
                    artistId = bucket.channelId ?: bucket.displayName,
                    displayName = bucket.displayName,
                    channelId = bucket.channelId,
                    artworkUrl = bucket.artworkUrl,
                    weight = bucket.weight,
                )
            }

    private fun buildSeedSongs(
        songCandidates: List<Pair<TrackPlayRow, Double>>,
        dislikedVideoIds: Set<String>,
        fastSkippedVideoIds: Set<String>,
    ): List<TasteSongSeed> =
        songCandidates
            .filter { (row, weight) ->
                weight > 0.0 &&
                    row.videoId !in dislikedVideoIds &&
                    row.videoId !in fastSkippedVideoIds &&
                    row.title.isNotBlank()
            }.sortedWith(
                compareByDescending<Pair<TrackPlayRow, Double>> { it.second }
                    .thenByDescending { it.first.lastPlayedAtEpochMs }
                    .thenBy { it.first.videoId },
            ).distinctBy { it.first.videoId }
            .take(MAX_SEED_SONGS)
            .map { (row, weight) ->
                TasteSongSeed(
                    videoId = row.videoId,
                    title = row.title,
                    artist = row.artist,
                    weight = weight,
                )
            }

    fun explicitWeight(
        addedAtEpochMs: Long,
        nowEpochMs: Long,
        baseWeight: Double,
    ): Double {
        if (addedAtEpochMs <= 0L) return baseWeight
        val age = (nowEpochMs - addedAtEpochMs).coerceAtLeast(0L)
        val fade = exp(-age.toDouble() / EXPLICIT_FADE_MS.toDouble())
        return baseWeight * fade
    }

    fun playWeight(
        playCount: Int,
        lastPlayedAtEpochMs: Long,
        nowEpochMs: Long,
        unitWeight: Double,
    ): Double {
        val age = (nowEpochMs - lastPlayedAtEpochMs).coerceAtLeast(0L)
        val decay = exp(-age.toDouble() / PLAY_RECENCY_DECAY_MS.toDouble())
        return playCount.coerceAtLeast(1).toDouble() * decay * unitWeight
    }

    private fun categorySeeds(buckets: Map<String, CategoryAccumulator>): List<TasteCategorySeed> =
        buckets.values
            .filter { it.weight > 0.0 }
            .sortedWith(
                compareByDescending<CategoryAccumulator> { it.weight }
                    .thenBy { it.option.displayName.lowercase() }
                    .thenBy { it.option.id },
            ).take(MAX_CATEGORY_SEEDS)
            .map {
                TasteCategorySeed(
                    id = it.option.id,
                    displayName = it.option.displayName,
                    categoryId = it.option.categoryId,
                    browseParams = it.option.browseParams,
                    weight = it.weight,
                )
            }

    private fun addCategory(
        buckets: MutableMap<String, CategoryAccumulator>,
        option: TasteGenreOption,
        weight: Double,
    ) {
        val existing = buckets[option.id]
        if (existing == null) {
            buckets[option.id] = CategoryAccumulator(option, weight)
        } else {
            existing.weight += weight
        }
    }

    private fun addCategory(
        buckets: MutableMap<String, CategoryAccumulator>,
        option: TasteMoodOption,
        weight: Double,
    ) {
        val existing = buckets[option.id]
        if (existing == null) {
            buckets[option.id] =
                CategoryAccumulator(
                    TasteGenreOption(
                        id = option.id,
                        displayName = option.displayName,
                        categoryId = option.categoryId,
                        browseParams = option.browseParams,
                    ),
                    weight,
                )
        } else {
            existing.weight += weight
        }
    }

    private fun addArtist(
        buckets: MutableMap<String, ArtistAccumulator>,
        key: String,
        displayName: String,
        channelId: String?,
        artworkUrl: String?,
        weight: Double,
    ) {
        val cleanKey = TrackMatcher.normalized(key).ifEmpty { displayName.trim().lowercase() }
        if (cleanKey.isEmpty()) return
        val existing = buckets[cleanKey]
        if (existing == null) {
            buckets[cleanKey] =
                ArtistAccumulator(
                    displayName = displayName.trim(),
                    channelId = channelId?.trim()?.takeIf { it.isNotEmpty() },
                    artworkUrl = artworkUrl?.trim()?.takeIf { it.isNotEmpty() },
                    weight = weight,
                )
        } else {
            existing.weight += weight
            if (existing.channelId == null && !channelId.isNullOrBlank()) {
                existing.channelId = channelId.trim()
            }
            if (existing.artworkUrl == null && !artworkUrl.isNullOrBlank()) {
                existing.artworkUrl = artworkUrl.trim()
            }
        }
    }

    private fun preferenceFingerprint(
        userName: String,
        genres: List<TasteGenre>,
        moods: List<TasteMood>,
        artists: List<TasteArtist>,
    ): String {
        val genreKey = genres.map { it.id }.sorted().joinToString(",")
        val moodKey = moods.map { it.id }.sorted().joinToString(",")
        val artistKey = artists.map { it.id }.sorted().joinToString(",")
        return "u:" + TasteValidation.cleanUserName(userName).lowercase() +
            "|g:$genreKey|m:$moodKey|a:$artistKey"
    }

    private class ArtistAccumulator(
        val displayName: String,
        var channelId: String?,
        var artworkUrl: String?,
        var weight: Double,
    )

    private class CategoryAccumulator(
        val option: TasteGenreOption,
        var weight: Double,
    )
}

private object MonochromeArtistIdGuard {
    private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{10,}$")

    fun isChannelLike(value: String): Boolean = CHANNEL_ID.matches(value)
}
