package com.greenbugx.ansimuz.lyrics

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Title cleaning, text normalization, token-plus-sequence similarity scoring,
 * and canonical cache-key derivation ported from the Python lyrics package.
 */
object LyricsTextNormalizer {
    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val NOISE_MARKERS =
        Regex(
            """\b(?:official(?:\s+music)?\s+video|official\s+audio|lyrics?\s+video|lyrics|""" +
                """visualizer|topic|hd|uhd|4k)\b""",
        )
    private val NON_ALNUM_OR_LETTER = Regex("[^\\p{L}\\p{N}]+")

    private val BRACKETED_TITLE_NOISE =
        Regex(
            """\s*[\(\[]\s*(?:from\b[^)\]]*|(?:feat\.?|ft\.?|featuring|with|prod\.?|produced\s+by)\b[^)\]]*|(?:official\s*)?(?:music\s*video|lyric\s*video|lyrics?\s*video|video|audio|visualizer|mv)|lyrics?|hd|uhd|4k|hq|remastered(?:\s+\d{4})?|explicit(?:\s+version)?|original\s+motion\s+picture\s+soundtrack|soundtrack|ost|full\s*(?:song|audio|video))\s*[\)\]]""",
            RegexOption.IGNORE_CASE,
        )
    private val TRAILING_DASH_NOISE =
        Regex(
            """\s*[-–—]\s*(?:from\s+["'“].*|from\s+\S+.*|(?:feat\.?|ft\.?|featuring)\s+.*|(?:official\s*)?(?:music\s*video|lyric\s*video|video|audio|visualizer)|lyrics?|hd|uhd|4k|remastered)\s*$""",
            RegexOption.IGNORE_CASE,
        )
    private val MULTI_SPACE = Regex("\\s+")

    /**
     * Normalizes text for fuzzy comparison by stripping accents/combining marks,
     * lowercasing, dropping common YouTube video noise markers, and collapsing
     * punctuation into single spaces.
     */
    fun normalizeText(text: String): String {
        if (text.isBlank()) return ""
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD)
        val noMarks = COMBINING_MARKS.replace(decomposed, "")
        val lowered = noMarks.lowercase(Locale.ROOT)
        val withoutMarkers = NOISE_MARKERS.replace(lowered, " ")
        return NON_ALNUM_OR_LETTER.replace(withoutMarkers, " ").trim()
    }

    /**
     * Strips soundtrack suffixes (`(From "Movie")`), video/audio markers,
     * featuring tags, and trailing dash annotations before querying providers.
     */
    fun cleanTitleForSearch(title: String): String {
        if (title.isBlank()) return ""
        var cleaned = title
        // Loop gently because titles sometimes stack e.g. "(From \"Film\") (feat. Artist)".
        var previous: String
        do {
            previous = cleaned
            cleaned = BRACKETED_TITLE_NOISE.replace(cleaned, "")
        } while (cleaned != previous)
        cleaned = TRAILING_DASH_NOISE.replace(cleaned, "")
        cleaned = MULTI_SPACE.replace(cleaned, " ").trim()
        return cleaned.ifEmpty { title.trim() }
    }

    /**
     * Computes weighted similarity combining token coverage (65%) and
     * longest-common-substring sequence ratio (35%), matching Python's `matching.py`.
     */
    fun computeSimilarity(
        expected: String,
        actual: String,
    ): Double {
        val normExpected = normalizeText(expected)
        val normActual = normalizeText(actual)
        if (normExpected.isEmpty() || normActual.isEmpty()) return 0.0

        val expectedTokens = normExpected.split(' ').filter { it.isNotEmpty() }.toSet()
        val actualTokens = normActual.split(' ').filter { it.isNotEmpty() }.toSet()
        if (expectedTokens.isEmpty()) return 0.0

        val overlap = expectedTokens.count { it in actualTokens }
        val coverage = overlap.toDouble() / expectedTokens.size.toDouble()
        val sequence = sequenceMatcherRatio(normExpected, normActual)
        return 0.65 * coverage + 0.35 * sequence
    }

    /**
     * Ratcliff/Obershelp sequence ratio matching Python `difflib.SequenceMatcher.ratio()`.
     */
    internal fun sequenceMatcherRatio(
        a: String,
        b: String,
    ): Double {
        val total = a.length + b.length
        if (total == 0) return 1.0
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val matched = countMatchingChars(a, 0, a.length, b, 0, b.length)
        return (2.0 * matched) / total.toDouble()
    }

    private fun countMatchingChars(
        a: String,
        aLo: Int,
        aHi: Int,
        b: String,
        bLo: Int,
        bHi: Int,
    ): Int {
        if (aLo >= aHi || bLo >= bHi) return 0
        var bestI = aLo
        var bestJ = bLo
        var bestSize = 0
        val bLen = bHi - bLo
        var prev = IntArray(bLen + 1)
        var curr = IntArray(bLen + 1)

        for (i in aLo until aHi) {
            val ch = a[i]
            for (j in 0 until bLen) {
                if (ch == b[bLo + j]) {
                    val run = prev[j] + 1
                    curr[j + 1] = run
                    if (run > bestSize) {
                        bestSize = run
                        bestI = i - run + 1
                        bestJ = bLo + j - run + 1
                    }
                } else {
                    curr[j + 1] = 0
                }
            }
            val tmp = prev
            prev = curr
            curr = tmp
            curr.fill(0)
        }

        if (bestSize == 0) return 0
        val left = countMatchingChars(a, aLo, bestI, b, bLo, bestJ)
        val right = countMatchingChars(a, bestI + bestSize, aHi, b, bestJ + bestSize, bHi)
        return left + bestSize + right
    }

    /**
     * Derives a stable canonical cache key from cleaned/normalized title,
     * normalized primary artist, and duration rounded to the nearest 2 seconds.
     */
    fun buildCanonicalTrackKey(track: LyricsTrack): String {
        val cleaned = cleanTitleForSearch(track.title)
        val normTitle =
            normalizeText(cleaned).ifEmpty {
                track.title.trim().lowercase(Locale.ROOT)
            }
        val normArtist =
            normalizeText(track.primaryArtist()).ifEmpty {
                track.primaryArtist().trim().lowercase(Locale.ROOT)
            }
        val roundedSec =
            track
                .durationSeconds()
                ?.let { ((it / 2.0).roundToInt() * 2).coerceAtLeast(0) }
                ?: 0
        val raw = "$normTitle|$normArtist|$roundedSec"
        return sha256Hex(raw)
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val v = byte.toInt() and 0xFF
            if (v < 0x10) hex.append('0')
            hex.append(v.toString(16))
        }
        return hex.toString()
    }
}
