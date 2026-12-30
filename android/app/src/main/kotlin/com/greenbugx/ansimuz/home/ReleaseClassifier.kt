package com.greenbugx.ansimuz.home

/** Normalized classification for an audio release shown on Home and mood feeds. */
internal enum class ReleaseKind {
    SINGLE,
    EP,
    ALBUM,
}

/**
 * Classifies releases into [ReleaseKind.SINGLE], [ReleaseKind.EP], or [ReleaseKind.ALBUM]
 * according to the track-count and total-duration rules:
 * - Explicit `SINGLE` or 1-2 tracks -> [ReleaseKind.SINGLE] (never placed in EP or Album rows).
 * - 3-6 tracks and `<= 30 min` -> [ReleaseKind.EP] (`31-33 min` falls back to [ReleaseKind.EP] unless
 *   explicitly tagged `ALBUM`/`COMPILATION`).
 * - Max 8 tracks (`7-8` tracks) and `<= 30 min` -> [ReleaseKind.EP] (`31-33 min` only stays
 *   [ReleaseKind.EP] when explicitly tagged `EP`).
 * - `9+` tracks, or `7+` tracks above `30 min` (outside the `31-33 min` EP scene), or `> 33 min` ->
 *   [ReleaseKind.ALBUM].
 */
internal object ReleaseClassifier {
    const val EP_MIN_TRACKS = 3
    const val EP_STANDARD_MAX_TRACKS = 6
    const val EP_EXTENDED_MAX_TRACKS = 8
    const val EP_STRICT_MAX_DURATION_MS = 30L * 60_000L
    const val EP_EXTENDED_MAX_DURATION_MS = 33L * 60_000L

    private const val TYPE_SINGLE = "SINGLE"
    private const val TYPE_EP = "EP"
    private const val TYPE_ALBUM = "ALBUM"
    private const val TYPE_COMPILATION = "COMPILATION"

    fun classify(
        explicitType: String?,
        trackCount: Int?,
        totalDurationMs: Long?,
    ): ReleaseKind? {
        val type = explicitType?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        if (type == TYPE_SINGLE) return ReleaseKind.SINGLE
        if (trackCount == null || trackCount <= 0) {
            return classifyWithoutTrackCount(type)
        }
        if (trackCount < EP_MIN_TRACKS) return ReleaseKind.SINGLE
        if (trackCount > EP_EXTENDED_MAX_TRACKS) return ReleaseKind.ALBUM

        val durationMs = totalDurationMs?.takeIf { it > 0L }
        return if (durationMs != null) {
            classifyBoundedTrackCountWithDuration(type, trackCount, durationMs)
        } else {
            classifyBoundedTrackCountWithoutDuration(type, trackCount)
        }
    }

    fun isDefiniteSingle(
        explicitType: String?,
        trackCount: Int?,
    ): Boolean {
        val type = explicitType?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        if (type == TYPE_SINGLE) return true
        return trackCount != null && trackCount in 1 until EP_MIN_TRACKS
    }

    fun needsTrackDurationInspection(
        explicitType: String?,
        trackCount: Int?,
        totalDurationMs: Long?,
    ): Boolean {
        if (isDefiniteSingle(explicitType, trackCount)) return false
        if (trackCount != null && trackCount > EP_EXTENDED_MAX_TRACKS) return false
        val hasDuration = totalDurationMs != null && totalDurationMs > 0L
        return !hasDuration
    }

    private fun classifyWithoutTrackCount(type: String?): ReleaseKind? =
        when (type) {
            TYPE_SINGLE -> ReleaseKind.SINGLE
            TYPE_EP -> ReleaseKind.EP
            TYPE_ALBUM, TYPE_COMPILATION -> ReleaseKind.ALBUM
            else -> null
        }

    private fun classifyBoundedTrackCountWithDuration(
        type: String?,
        trackCount: Int,
        durationMs: Long,
    ): ReleaseKind =
        when {
            durationMs > EP_EXTENDED_MAX_DURATION_MS -> ReleaseKind.ALBUM
            trackCount <= EP_STANDARD_MAX_TRACKS ->
                if (durationMs <= EP_STRICT_MAX_DURATION_MS) {
                    ReleaseKind.EP
                } else if (type == TYPE_ALBUM || type == TYPE_COMPILATION) {
                    ReleaseKind.ALBUM
                } else {
                    ReleaseKind.EP
                }
            durationMs <= EP_STRICT_MAX_DURATION_MS -> ReleaseKind.EP
            type == TYPE_EP -> ReleaseKind.EP
            else -> ReleaseKind.ALBUM
        }

    private fun classifyBoundedTrackCountWithoutDuration(
        type: String?,
        trackCount: Int,
    ): ReleaseKind =
        when {
            trackCount <= EP_STANDARD_MAX_TRACKS ->
                if (type == TYPE_ALBUM || type == TYPE_COMPILATION) {
                    ReleaseKind.ALBUM
                } else {
                    ReleaseKind.EP
                }
            type == TYPE_EP -> ReleaseKind.EP
            else -> ReleaseKind.ALBUM
        }
}
