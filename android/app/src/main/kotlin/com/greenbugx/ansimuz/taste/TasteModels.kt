package com.greenbugx.ansimuz.taste

/** Provenance for an explicit taste selection row. */
enum class TasteSource(
    val storageValue: String,
) {
    ONBOARDING("onboarding"),
    SETTINGS("settings"),
    ;

    companion object {
        fun fromStorage(value: String): TasteSource =
            entries.firstOrNull { it.storageValue == value.trim().lowercase() } ?: ONBOARDING
    }
}

data class TasteGenreOption(
    val id: String,
    val displayName: String,
    val categoryId: String,
    val browseParams: String? = null,
) {
    fun toSelection(
        nowEpochMs: Long,
        source: TasteSource,
    ): TasteGenre =
        TasteGenre(
            id = id,
            displayName = displayName,
            categoryId = categoryId,
            browseParams = browseParams,
            addedAtEpochMs = nowEpochMs,
            source = source,
        )
}

data class TasteMoodOption(
    val id: String,
    val displayName: String,
    val categoryId: String,
    val browseParams: String? = null,
) {
    fun toSelection(
        nowEpochMs: Long,
        source: TasteSource,
    ): TasteMood =
        TasteMood(
            id = id,
            displayName = displayName,
            categoryId = categoryId,
            browseParams = browseParams,
            addedAtEpochMs = nowEpochMs,
            source = source,
        )
}

data class TasteArtistOption(
    val id: String,
    val displayName: String,
    val channelId: String? = null,
    val artworkUrl: String? = null,
) {
    fun toSelection(
        nowEpochMs: Long,
        source: TasteSource,
    ): TasteArtist =
        TasteArtist(
            id = id,
            displayName = displayName,
            channelId = channelId,
            artworkUrl = artworkUrl,
            addedAtEpochMs = nowEpochMs,
            source = source,
        )
}

data class TasteGenre(
    val id: String,
    val displayName: String,
    val categoryId: String,
    val browseParams: String? = null,
    val addedAtEpochMs: Long = 0L,
    val source: TasteSource = TasteSource.ONBOARDING,
) {
    fun toOption(): TasteGenreOption = TasteGenreOption(id, displayName, categoryId, browseParams)
}

data class TasteMood(
    val id: String,
    val displayName: String,
    val categoryId: String,
    val browseParams: String? = null,
    val addedAtEpochMs: Long = 0L,
    val source: TasteSource = TasteSource.ONBOARDING,
) {
    fun toOption(): TasteMoodOption = TasteMoodOption(id, displayName, categoryId, browseParams)
}

data class TasteArtist(
    val id: String,
    val displayName: String,
    val channelId: String? = null,
    val artworkUrl: String? = null,
    val addedAtEpochMs: Long = 0L,
    val source: TasteSource = TasteSource.ONBOARDING,
) {
    fun toOption(): TasteArtistOption = TasteArtistOption(id, displayName, channelId, artworkUrl)
}

data class TasteSelection(
    val userName: String = "",
    val genres: List<TasteGenreOption> = emptyList(),
    val moods: List<TasteMoodOption> = emptyList(),
    val artists: List<TasteArtistOption> = emptyList(),
)

data class TastePreferences(
    val userName: String = DEFAULT_USER_NAME,
    val setupCompleted: Boolean = false,
    val setupSkipped: Boolean = false,
    val inviteDismissed: Boolean = false,
) {
    companion object {
        const val DEFAULT_USER_NAME = "Guest"
    }
}

data class TastePickerCatalog(
    val genres: List<TasteGenreOption> = emptyList(),
    val moods: List<TasteMoodOption> = emptyList(),
    val artists: List<TasteArtistOption> = emptyList(),
)

data class TastePickerCache(
    val key: String,
    val payloadJson: String,
    val fetchedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
)

data class TasteFieldErrors(
    val username: String? = null,
    val genres: String? = null,
    val moods: String? = null,
    val artists: String? = null,
) {
    val hasErrors: Boolean
        get() = username != null || genres != null || moods != null || artists != null
}

data class TasteSaveResult(
    val saved: Boolean,
    val errors: TasteFieldErrors = TasteFieldErrors(),
)

object TasteLimits {
    const val USERNAME_MAX_LENGTH = 32
    const val MIN_GENRES = 3
    const val MAX_GENRES = 8
    const val MIN_MOODS = 3
    const val MAX_MOODS = 8
    const val MIN_ARTISTS = 3
    const val MAX_ARTISTS = 12
}

/** Pure validation and normalization shared by the picker UI and repository. */
object TasteValidation {
    fun normalizeUserName(raw: String): String =
        raw
            .trim()
            .replace(WHITESPACE, " ")
            .take(TasteLimits.USERNAME_MAX_LENGTH + 1)
            .trim()

    fun cleanUserName(raw: String): String = normalizeUserName(raw).take(TasteLimits.USERNAME_MAX_LENGTH).trim()

    fun validateUserName(raw: String): String? {
        val clean = normalizeUserName(raw)
        return when {
            clean.isEmpty() -> "Enter your name to continue."
            clean.length > TasteLimits.USERNAME_MAX_LENGTH ->
                "Name must be ${TasteLimits.USERNAME_MAX_LENGTH} characters or fewer."
            else -> null
        }
    }

    fun validateGenreCount(count: Int): String? =
        when {
            count < TasteLimits.MIN_GENRES -> "Pick at least ${TasteLimits.MIN_GENRES} genres."
            count > TasteLimits.MAX_GENRES -> "Pick up to ${TasteLimits.MAX_GENRES} genres."
            else -> null
        }

    fun validateMoodCount(count: Int): String? =
        when {
            count < TasteLimits.MIN_MOODS -> "Pick at least ${TasteLimits.MIN_MOODS} moods."
            count > TasteLimits.MAX_MOODS -> "Pick up to ${TasteLimits.MAX_MOODS} moods."
            else -> null
        }

    fun validateArtistCount(count: Int): String? =
        when {
            count < TasteLimits.MIN_ARTISTS -> "Pick at least ${TasteLimits.MIN_ARTISTS} artists."
            count > TasteLimits.MAX_ARTISTS -> "Pick up to ${TasteLimits.MAX_ARTISTS} artists."
            else -> null
        }

    fun validate(selection: TasteSelection): TasteFieldErrors =
        TasteFieldErrors(
            username = validateUserName(selection.userName),
            genres = validateGenreCount(selection.genres.distinctBy { it.id }.size),
            moods = validateMoodCount(selection.moods.distinctBy { it.id }.size),
            artists = validateArtistCount(selection.artists.distinctBy { it.id }.size),
        )

    fun validateForSave(selection: TasteSelection): TasteFieldErrors {
        val genreCount = selection.genres.distinctBy { it.id }.size
        val moodCount = selection.moods.distinctBy { it.id }.size
        return TasteFieldErrors(
            username = validateUserName(selection.userName),
            genres = if (genreCount == 0) null else validateGenreCount(genreCount),
            moods = if (moodCount == 0) null else validateMoodCount(moodCount),
            artists = validateArtistCount(selection.artists.distinctBy { it.id }.size),
        )
    }

    fun dedupe(selection: TasteSelection): TasteSelection =
        selection.copy(
            userName = cleanUserName(selection.userName),
            genres = selection.genres.filter { it.id.isNotBlank() && it.displayName.isNotBlank() }.distinctBy { it.id },
            moods = selection.moods.filter { it.id.isNotBlank() && it.displayName.isNotBlank() }.distinctBy { it.id },
            artists =
                selection.artists
                    .filter { it.id.isNotBlank() && it.displayName.isNotBlank() }
                    .distinctBy { it.id },
        )

    private val WHITESPACE = Regex("\\s+")
}
