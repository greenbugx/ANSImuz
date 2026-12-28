package com.greenbugx.ansimuz.ui.components

import java.net.URI
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Display-appropriate resolution tiers for ANSImuz artwork.
 *
 * Choosing a tier per UI surface ensures large hero/album art receives sharp
 * source pixels while small list rows avoid decoding oversized bitmaps.
 */
enum class ArtworkSizeTier(
    val targetPx: Int,
) {
    /** Search rows, queue rows, track rows, mini-player (44–56 dp). */
    SMALL(256),

    /** Home square cards, Top Picks carousel, artist release cards (136–214 dp). */
    MEDIUM(544),

    /** Album, artist, and playlist screen headers (96–220 dp high-DPI). */
    LARGE(800),

    /** Full-screen Now Playing hero artwork. */
    HERO(1200),
}

private val VERIFIED_GOOGLE_ARTWORK_HOSTS =
    setOf(
        "yt3.googleusercontent.com",
        "lh3.googleusercontent.com",
    )

private val GOOGLE_SIZE_REGEX = Regex("=w(\\d+)-h(\\d+)(-[A-Za-z0-9_-]*)?$")

/**
 * Validates [rawUrl] as HTTPS and, strictly for empirically verified Google
 * artwork hosts (`yt3/lh3.googleusercontent.com`) carrying a trailing
 * `=wN-hM...` directive without query/fragment, adjusts the dimensions
 * proportionally to match [tier].
 *
 * All other hosts (`i.ytimg.com`, Spotify `i.scdn.co`, etc.) are returned
 * untouched after HTTPS validation.
 */
fun selectArtworkUrlForTier(
    rawUrl: String?,
    tier: ArtworkSizeTier,
): String? {
    val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (trimmed.any { it <= ' ' || it.code == 0x7F }) return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    val host = uri.host?.lowercase() ?: return null

    if (host !in VERIFIED_GOOGLE_ARTWORK_HOSTS) return trimmed
    if (!uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) return trimmed

    val path = uri.rawPath ?: return trimmed
    val match = GOOGLE_SIZE_REGEX.find(path) ?: return trimmed
    val srcW = match.groupValues[1].toIntOrNull() ?: return trimmed
    val srcH = match.groupValues[2].toIntOrNull() ?: return trimmed
    val suffix = match.groupValues[3]
    if (srcW <= 0 || srcH <= 0) return trimmed

    val currentMax = max(srcW, srcH)
    if (currentMax == tier.targetPx) return trimmed

    val scale = tier.targetPx.toFloat() / currentMax.toFloat()
    val newW = max(1, (srcW * scale).roundToInt())
    val newH = max(1, (srcH * scale).roundToInt())
    val prefix = path.substring(0, match.range.first)
    val portPart = if (uri.port != -1) ":${uri.port}" else ""
    return "https://${uri.host}$portPart$prefix=w$newW-h$newH$suffix"
}
