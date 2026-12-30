package com.greenbugx.ansimuz.playback

/**
 * Pure-Kotlin helpers for track like-identity and notification button state
 * comparison so JVM unit tests and Android runtime share identical rules.
 */
internal object PlaybackTrackIdentity {
    fun trackLikeKey(
        providerId: String?,
        sourceUrl: String?,
        title: String?,
    ): String =
        providerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: title?.trim().orEmpty()

    fun notificationButtonSignature(
        shuffleEnabled: Boolean,
        hasCurrentTrack: Boolean,
        isCurrentTrackLiked: Boolean,
    ): String = "$shuffleEnabled|$hasCurrentTrack|$isCurrentTrackLiked"
}
