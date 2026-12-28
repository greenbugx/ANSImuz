package com.greenbugx.ansimuz.lyrics

/**
 * Granularity of timing data returned by a lyrics provider.
 */
enum class SyncType {
    WORD,
    LINE,
    PLAIN,
}

/**
 * Supported lyrics providers in default priority order.
 *
 * Scraper / HTML providers ([MEGALOBIZ], [GENIUS]) sit at the end of the default
 * order and only fire when every non-scrape provider misses.
 */
enum class LyricsProviderId(
    val id: String,
    val displayName: String,
    val attribution: String,
    val supportsWordSync: Boolean,
    val defaultHidden: Boolean = false,
    val isScrapeFallback: Boolean = false,
) {
    LRC_RED(
        id = "lrc.red",
        displayName = "lrc.red",
        attribution = "Lyrics provided by lrc.red",
        supportsWordSync = true,
    ),
    LYRICS_PLUS(
        id = "LyricsPlus",
        displayName = "LyricsPlus",
        attribution = "Lyrics provided by LyricsPlus",
        supportsWordSync = true,
    ),
    LRCLIB(
        id = "LRCLIB",
        displayName = "LRCLIB",
        attribution = "Lyrics provided by LRCLIB",
        supportsWordSync = false,
    ),
    BETTER_LYRICS(
        id = "BetterLyrics",
        displayName = "BetterLyrics",
        attribution = "Lyrics provided by BetterLyrics",
        supportsWordSync = true,
    ),
    MEGALOBIZ(
        id = "Megalobiz",
        displayName = "Megalobiz",
        attribution = "Lyrics provided by Megalobiz",
        supportsWordSync = false,
        defaultHidden = false,
        isScrapeFallback = true,
    ),
    GENIUS(
        id = "Genius",
        displayName = "Genius",
        attribution = "Lyrics provided by Genius",
        supportsWordSync = false,
        defaultHidden = false,
        isScrapeFallback = true,
    ),
    ;

    companion object {
        fun fromId(rawId: String): LyricsProviderId? =
            entries.firstOrNull { it.id.equals(rawId, ignoreCase = true) || it.name == rawId }
    }
}

/**
 * Policy for choosing among concurrent provider answers.
 */
enum class SyncPreference {
    /** Prefer word-synced over line-synced, and line-synced over plain text. */
    PREFER_BEST_SYNC,

    /** Take the first answer in the configured provider order regardless of sync level. */
    PREFER_PROVIDER_ORDER,
}

/**
 * Persisted configuration for one provider so future Settings UI can reorder
 * or hide sources without touching repository internals.
 */
data class LyricsProviderConfig(
    val provider: LyricsProviderId,
    val hidden: Boolean = provider.defaultHidden,
    val enabled: Boolean = true,
    val position: Int = provider.ordinal,
)

/**
 * Track metadata used for lyrics lookup and cache keying.
 */
data class LyricsTrack(
    val title: String,
    val artist: String = "",
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val videoId: String? = null,
) {
    /** Returns all distinct non-blank artist names in priority order. */
    fun artistList(): List<String> {
        val explicit = artists.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        if (explicit.isNotEmpty()) return explicit
        return artist
            .split(",")
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
    }

    /** Primary artist name used for search queries and cache keying. */
    fun primaryArtist(): String = artistList().firstOrNull().orEmpty()

    /** Track duration in fractional seconds when known and positive. */
    fun durationSeconds(): Double? = durationMs?.takeIf { it > 0L }?.let { it / 1000.0 }
}

/**
 * Optional sub-word syllable timing segment inside a [LyricWord].
 */
data class LyricSyllable(
    val text: String,
    val startMs: Long?,
    val endMs: Long?,
)

/**
 * Single timed or untimed word within a [LyricLine].
 */
data class LyricWord(
    val text: String,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val syllables: List<LyricSyllable> = emptyList(),
)

/**
 * Canonical lyric line returned by every provider parser.
 */
data class LyricLine(
    val text: String,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val words: List<LyricWord> = emptyList(),
    val isBackground: Boolean = false,
    val singer: Int = 0,
    val background: LyricLine? = null,
)

/**
 * Unified lyrics payload exposed to UI and non-UI callers.
 */
data class LyricsResult(
    val source: String,
    val providerId: LyricsProviderId,
    val attribution: String,
    val syncType: SyncType,
    val lines: List<LyricLine>,
    val title: String,
    val artist: String,
    val album: String? = null,
    val isrc: String? = null,
    val durationSeconds: Double? = null,
    val language: String? = null,
    val plainLyrics: String = lines.joinToString("\n") { it.text }.trim(),
)

/**
 * Observable UI state exposed by [LyricsRepository].
 */
sealed interface LyricsUiState {
    data object Idle : LyricsUiState

    data class Loading(
        val trackKey: String,
    ) : LyricsUiState

    data class Found(
        val trackKey: String,
        val lyrics: LyricsResult,
    ) : LyricsUiState

    data class NotFound(
        val trackKey: String,
        val isOffline: Boolean = false,
    ) : LyricsUiState
}

/**
 * Outcome returned internally by a provider invocation for health tracking
 * and clean-miss vs. transient-failure cache decisions.
 */
internal sealed interface ProviderAttempt {
    val provider: LyricsProviderId

    data class Hit(
        override val provider: LyricsProviderId,
        val result: LyricsResult,
    ) : ProviderAttempt

    data class Miss(
        override val provider: LyricsProviderId,
    ) : ProviderAttempt

    data class Failure(
        override val provider: LyricsProviderId,
        val kind: FailureKind,
        val statusCode: Int? = null,
        val retryAfterMs: Long? = null,
    ) : ProviderAttempt

    data class SkippedBackoff(
        override val provider: LyricsProviderId,
        val remainingMs: Long,
    ) : ProviderAttempt

    enum class FailureKind {
        TIMEOUT,
        CONNECTION,
        RATE_LIMITED,
        SERVER_ERROR,
        UNEXPECTED,
    }
}
