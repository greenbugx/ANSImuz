package com.greenbugx.ansimuz.lyrics.parsers

import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricSyllable
import com.greenbugx.ansimuz.lyrics.LyricWord
import com.greenbugx.ansimuz.lyrics.LyricsTimestamps
import com.greenbugx.ansimuz.lyrics.SyncType

/**
 * Parser for standard LRC, enhanced LRC (`<mm:ss.xx>` word/syllable tags),
 * multi-timestamp lines, `[offset: ...]`, and plain unsynchronized lyrics.
 */
internal object LrcParser {
    private val TIME_TAG = Regex("""\[((?:\d{1,2}:)?\d{1,3}:\d{2}(?:[.:]\d{1,3})?)]""")
    private val WORD_TAG = Regex("""<((?:\d{1,2}:)?\d{1,3}:\d{2}(?:[.:]\d{1,3})?)>([^<]*)""")
    private val BACKGROUND_ROW_TAG = Regex("""^\s*\[bg\s*:(.*)]\s*$""", RegexOption.IGNORE_CASE)
    private val METADATA_TAG = Regex("""^\[\s*[a-zA-Z_]+\s*:[^\]]*]""")
    private val OFFSET_TAG = Regex("""^\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_STRIP = Regex("""<[^>]+>""")
    private val MULTI_SPACE = Regex("""\s+""")

    private data class ParsedBody(
        val cleanText: String,
        val words: List<LyricWord>,
        val hasWordSync: Boolean,
        val lineEndMs: Long?,
    )

    fun parse(lrcText: String?): Pair<SyncType, List<LyricLine>> {
        if (lrcText.isNullOrBlank()) return SyncType.PLAIN to emptyList()

        val rawLines = lrcText.lineSequence().toList()
        var offsetMs = 0L
        for (raw in rawLines) {
            val offsetMatch = OFFSET_TAG.matchEntire(raw.trim())
            if (offsetMatch != null) {
                offsetMatch.groupValues[1].toLongOrNull()?.let { offsetMs = it }
            }
        }

        val timedLines = ArrayList<LyricLine>()
        val plainLines = ArrayList<String>()
        var hasWordSync = false
        var lastLeadIndices: List<Int> = emptyList()

        for (rawLine in rawLines) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                plainLines += ""
                continue
            }

            val bgMatch = BACKGROUND_ROW_TAG.matchEntire(line)
            if (bgMatch != null) {
                if (lastLeadIndices.isNotEmpty()) {
                    attachBackgroundRow(
                        rawBody = bgMatch.groupValues[1],
                        offsetMs = offsetMs,
                        timedLines = timedLines,
                        targetLeadIndices = lastLeadIndices,
                    )?.let { bgHasWord ->
                        if (bgHasWord) hasWordSync = true
                    }
                }
                // Any [bg:...] row with no lead above it is dropped cleanly.
                continue
            }

            if (METADATA_TAG.containsMatchIn(line)) continue

            val tagMatches = TIME_TAG.findAll(line).toList()
            if (tagMatches.isEmpty()) {
                plainLines += line
                continue
            }

            val remainder = TIME_TAG.replace(line, "").trim()
            val body = parseBody(remainder, offsetMs)
            if (body.hasWordSync) hasWordSync = true

            val isBg = isParenthesizedBackground(body.cleanText)
            val addedIndices = ArrayList<Int>(tagMatches.size)
            for (tag in tagMatches) {
                val tagMs =
                    LyricsTimestamps
                        .parseTimestampMs(normalizeFractionDot(tag.groupValues[1]))
                        ?.let { (it + offsetMs).coerceAtLeast(0L) }
                addedIndices += timedLines.size
                timedLines +=
                    LyricLine(
                        text = body.cleanText,
                        startMs = tagMs,
                        endMs = body.lineEndMs,
                        words = body.words,
                        isBackground = isBg,
                        singer = 0,
                    )
            }
            if (!isBg && body.cleanText.isNotEmpty()) {
                lastLeadIndices = addedIndices
            }
        }

        if (timedLines.isNotEmpty()) {
            timedLines.sortBy { it.startMs ?: 0L }
            val finalized =
                timedLines.mapIndexed { idx, line ->
                    val inferredEnd = if (line.endMs == null) timedLines.getOrNull(idx + 1)?.startMs else line.endMs
                    val updatedBg =
                        line.background?.let { bg ->
                            if (bg.endMs == null && inferredEnd != null && bg.words.none { it.endMs != null }) {
                                bg.copy(endMs = inferredEnd)
                            } else {
                                bg
                            }
                        }
                    if (inferredEnd != line.endMs || updatedBg !== line.background) {
                        line.copy(endMs = inferredEnd, background = updatedBg)
                    } else {
                        line
                    }
                }
            val sync = if (hasWordSync) SyncType.WORD else SyncType.LINE
            return sync to finalized
        }

        val parsedPlain = ArrayList<LyricLine>()
        var lastWasBlank = true
        for (plain in plainLines) {
            if (plain.isEmpty()) {
                if (!lastWasBlank && parsedPlain.isNotEmpty()) {
                    parsedPlain += LyricLine(text = "")
                    lastWasBlank = true
                }
                continue
            }
            lastWasBlank = false
            val words = plain.split(MULTI_SPACE).filter { it.isNotEmpty() }.map { LyricWord(text = it) }
            parsedPlain +=
                LyricLine(
                    text = plain,
                    words = words,
                    isBackground = isParenthesizedBackground(plain),
                    singer = 0,
                )
        }
        while (parsedPlain.isNotEmpty() && parsedPlain.last().text.isEmpty()) {
            parsedPlain.removeAt(parsedPlain.lastIndex)
        }

        return SyncType.PLAIN to parsedPlain
    }

    private fun normalizeFractionDot(stamp: String): String {
        val lastColon = stamp.lastIndexOf(':')
        val lastDot = stamp.lastIndexOf('.')
        if (lastDot < 0 && stamp.count { it == ':' } == 2) {
            // Standardize [mm:ss:xx] third segment as fractional part if length <= 3
            val tail = stamp.substring(lastColon + 1)
            if (tail.length in 2..3) {
                return stamp.substring(0, lastColon) + "." + tail
            }
        }
        return stamp
    }

    private fun parseBody(
        rawBody: String,
        offsetMs: Long,
    ): ParsedBody {
        val wordMatches = WORD_TAG.findAll(rawBody).toList()
        val words = ArrayList<LyricWord>()
        val cleanText: String
        var lineEndMs: Long? = null
        var hasWordSync = false

        if (wordMatches.isNotEmpty()) {
            hasWordSync = true

            data class RawTok(
                val startMs: Long?,
                val endMs: Long?,
                val raw: String,
            )

            val tokens =
                wordMatches.mapIndexed { idx, match ->
                    val ts =
                        LyricsTimestamps
                            .parseTimestampMs(normalizeFractionDot(match.groupValues[1]))
                            ?.let { (it + offsetMs).coerceAtLeast(0L) }
                    val nextTs =
                        wordMatches.getOrNull(idx + 1)?.let { next ->
                            LyricsTimestamps
                                .parseTimestampMs(normalizeFractionDot(next.groupValues[1]))
                                ?.let { (it + offsetMs).coerceAtLeast(0L) }
                        }
                    RawTok(ts, nextTs, match.groupValues[2])
                }

            val currentSyllables = ArrayList<RawTok>()
            for (idx in tokens.indices) {
                val tok = tokens[idx]
                val raw = tok.raw
                if (raw.isBlank() && idx == tokens.lastIndex) {
                    lineEndMs = tok.startMs
                    continue
                }

                currentSyllables += tok
                val isLastContent =
                    (idx == tokens.lastIndex) ||
                        (idx == tokens.lastIndex - 1 && tokens.last().raw.isBlank())

                if (raw.endsWith(' ') || raw.endsWith('\t') || isLastContent) {
                    val combined = currentSyllables.joinToString("") { it.raw }.trim()
                    if (combined.isNotEmpty()) {
                        val wStart = currentSyllables.first().startMs
                        val wEnd = currentSyllables.last().endMs
                        val syls =
                            if (currentSyllables.size > 1) {
                                currentSyllables.mapNotNull { s ->
                                    val t = s.raw.trim()
                                    if (t.isEmpty()) null else LyricSyllable(t, s.startMs, s.endMs)
                                }
                            } else {
                                emptyList()
                            }
                        words +=
                            LyricWord(
                                text = combined,
                                startMs = wStart,
                                endMs = wEnd,
                                syllables = syls,
                            )
                    }
                    currentSyllables.clear()
                }
            }

            cleanText = MULTI_SPACE.replace(HTML_TAG_STRIP.replace(rawBody, "").trim(), " ")
            if (lineEndMs == null && words.isNotEmpty()) {
                lineEndMs = words.last().endMs
            }
        } else {
            cleanText = MULTI_SPACE.replace(rawBody.trim(), " ")
            if (cleanText.isNotEmpty()) {
                for (token in cleanText.split(MULTI_SPACE)) {
                    if (token.isNotEmpty()) {
                        words += LyricWord(text = token)
                    }
                }
            }
        }

        return ParsedBody(
            cleanText = cleanText,
            words = words,
            hasWordSync = hasWordSync,
            lineEndMs = lineEndMs,
        )
    }

    private fun attachBackgroundRow(
        rawBody: String,
        offsetMs: Long,
        timedLines: MutableList<LyricLine>,
        targetLeadIndices: List<Int>,
    ): Boolean? {
        val trimmedBody = rawBody.trim()
        if (trimmedBody.isEmpty()) return null

        val leadingTag = TIME_TAG.find(trimmedBody)
        val explicitStampMs =
            leadingTag?.let {
                LyricsTimestamps
                    .parseTimestampMs(normalizeFractionDot(it.groupValues[1]))
                    ?.let { ts -> (ts + offsetMs).coerceAtLeast(0L) }
            }
        val bodyWithoutTimeTag = TIME_TAG.replace(trimmedBody, "").trim()
        val parsed = parseBody(bodyWithoutTimeTag, offsetMs)
        if (parsed.cleanText.isEmpty()) return null

        val bgWordStart = parsed.words.firstNotNullOfOrNull { it.startMs } ?: explicitStampMs
        val bgWordEnd = parsed.lineEndMs ?: parsed.words.mapNotNull { it.endMs }.maxOrNull()

        val chosenIndices =
            if (targetLeadIndices.size > 1 && bgWordStart != null) {
                val owner =
                    targetLeadIndices.lastOrNull { idx ->
                        val leadStart = timedLines[idx].startMs ?: 0L
                        leadStart <= bgWordStart
                    } ?: targetLeadIndices.first()
                listOf(owner)
            } else {
                targetLeadIndices
            }

        for (leadIdx in chosenIndices) {
            val lead = timedLines[leadIdx]
            val addition =
                LyricLine(
                    text = parsed.cleanText,
                    startMs = bgWordStart ?: lead.startMs,
                    endMs = bgWordEnd ?: lead.endMs,
                    words = parsed.words,
                    isBackground = true,
                    singer = lead.singer,
                    background = null,
                )
            timedLines[leadIdx] = lead.copy(background = mergeBackgroundLines(lead.background, addition))
        }
        return parsed.hasWordSync
    }

    private fun mergeBackgroundLines(
        existing: LyricLine?,
        addition: LyricLine,
    ): LyricLine {
        if (existing == null) return addition
        val mergedText = "${existing.text} ${addition.text}".trim()
        val mergedStart = listOfNotNull(existing.startMs, addition.startMs).minOrNull()
        val mergedEnd = listOfNotNull(existing.endMs, addition.endMs).maxOrNull()

        val existingTimed = existing.words.any { it.startMs != null }
        val additionTimed = addition.words.any { it.startMs != null }
        val mergedWords =
            when {
                existingTimed && additionTimed -> existing.words + addition.words
                !existingTimed && !additionTimed -> {
                    if (existing.words.isEmpty() && addition.words.isEmpty()) {
                        emptyList()
                    } else {
                        mergedText
                            .split(MULTI_SPACE)
                            .filter { it.isNotEmpty() }
                            .map { LyricWord(text = it) }
                    }
                }
                // Mixed timed + untimed [bg:...] rows: keep text accurate without mismatched word sweep offsets.
                else ->
                    mergedText
                        .split(MULTI_SPACE)
                        .filter { it.isNotEmpty() }
                        .map { LyricWord(text = it) }
            }

        return LyricLine(
            text = mergedText,
            startMs = mergedStart,
            endMs = mergedEnd,
            words = mergedWords,
            isBackground = true,
            singer = existing.singer,
            background = null,
        )
    }

    private fun isParenthesizedBackground(text: String): Boolean {
        val t = text.trim()
        return (t.startsWith('(') && t.endsWith(')')) || (t.startsWith('（') && t.endsWith('）'))
    }
}
