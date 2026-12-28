package com.greenbugx.ansimuz.lyrics.parsers

import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricWord
import com.greenbugx.ansimuz.lyrics.SyncType

/**
 * Hand-written forgiving parser for LRCLIB's `.lyricsfile.yaml` subset.
 *
 * Ports `backend/providers/lyrics/parsers/lyricsfile.py` without introducing any
 * external YAML dependency, adding CRLF normalization, indentation awareness for
 * official indented `lines:` / `words:` blocks, quote-safe colon/hash parsing,
 * and strict payload/line/word bounds.
 */
internal object LyricsfileParser {
    internal const val MAX_INPUT_CHARS = 3 * 1024 * 1024
    internal const val MAX_LINES = 5_000
    internal const val MAX_WORDS_PER_LINE = 1_000
    internal const val MAX_TOTAL_WORDS = 50_000

    private val MULTI_WHITESPACE = Regex("""\s+""")

    private data class MutableWord(
        val text: String,
        var startMs: Long? = null,
        var endMs: Long? = null,
    )

    private class MutableLine(
        val text: String,
        var startMs: Long? = null,
        var endMs: Long? = null,
        val words: ArrayList<MutableWord> = ArrayList(),
    )

    /**
     * Parses [yamlText] into `(SyncType, List<LyricLine>)`, or returns `null` if the
     * input is blank, malformed, untimed, or contains no usable `lines:` entries.
     */
    fun parse(yamlText: String?): Pair<SyncType, List<LyricLine>>? {
        if (yamlText.isNullOrBlank() || yamlText.length > MAX_INPUT_CHARS) return null

        val normalized = yamlText.replace("\r\n", "\n").replace('\r', '\n')
        val rawLines = normalized.split('\n')

        val linesHeaderIdx = findLinesHeaderIndex(rawLines)
        if (linesHeaderIdx < 0) return null

        val parsedLines = ArrayList<LyricLine>()
        var currLine: MutableLine? = null
        var currWords = ArrayList<MutableWord>()
        var currWord: MutableWord? = null
        var inWords = false
        var lineItemIndent: Int? = null
        var totalWords = 0

        fun finishWord() {
            val w = currWord
            currWord = null
            if (w != null &&
                w.text.isNotEmpty() &&
                currWords.size < MAX_WORDS_PER_LINE &&
                totalWords < MAX_TOTAL_WORDS
            ) {
                currWords += w
                totalWords++
            }
        }

        fun finishLine() {
            finishWord()
            val line = currLine
            currLine = null
            val collectedWords = currWords
            currWords = ArrayList()
            inWords = false

            if (line == null || parsedLines.size >= MAX_LINES) return

            val builtWords: List<LyricWord> =
                if (collectedWords.isNotEmpty()) {
                    for (i in 0 until collectedWords.size - 1) {
                        val nextStart = collectedWords[i + 1].startMs
                        if (collectedWords[i].endMs == null && nextStart != null) {
                            collectedWords[i].endMs = nextStart
                        }
                    }
                    if (collectedWords.last().endMs == null) {
                        collectedWords.last().endMs = line.endMs
                    }
                    collectedWords.map { w ->
                        LyricWord(
                            text = w.text,
                            startMs = w.startMs,
                            endMs = w.endMs,
                            syllables = emptyList(),
                        )
                    }
                } else {
                    line.text
                        .split(MULTI_WHITESPACE)
                        .filter { it.isNotEmpty() }
                        .take(MAX_WORDS_PER_LINE)
                        .map { tok -> LyricWord(text = tok) }
                }

            parsedLines +=
                LyricLine(
                    text = line.text,
                    startMs = line.startMs,
                    endMs = line.endMs,
                    words = builtWords,
                    isBackground = isParenthesizedBackground(line.text),
                    singer = 0,
                )
        }

        for (idx in (linesHeaderIdx + 1) until rawLines.size) {
            if (parsedLines.size >= MAX_LINES) break

            val raw = rawLines[idx]
            val indent = leadingWhitespaceCount(raw)
            val trimmed = raw.substring(indent)
            if (trimmed.isEmpty() || trimmed.startsWith('#')) continue

            // Leaving the top-level `lines:` block when another non-indented non-list key starts (e.g. `plain: |`).
            if (indent == 0 && !trimmed.startsWith('-')) {
                break
            }

            val isDashItem = trimmed.startsWith('-') && (trimmed.length == 1 || trimmed[1].isWhitespace())
            if (isDashItem) {
                val afterDash = trimmed.drop(1).trimStart()
                val kv = splitLeadingKeyValue(afterDash)
                if (kv != null && kv.first == "text") {
                    val activeLineIndent = lineItemIndent
                    val isWordEntry =
                        currLine != null && inWords && (activeLineIndent != null && indent > activeLineIndent)
                    if (isWordEntry) {
                        finishWord()
                        val wordText = extractTextValue(kv.second).trim()
                        currWord = MutableWord(text = wordText)
                    } else {
                        finishLine()
                        if (parsedLines.size >= MAX_LINES) break
                        if (lineItemIndent == null || indent < lineItemIndent) {
                            lineItemIndent = indent
                        }
                        val lineText = extractTextValue(kv.second)
                        currLine = MutableLine(text = lineText)
                        inWords = false
                    }
                    continue
                }
            }

            val activeLine = currLine ?: continue
            val kv = splitLeadingKeyValue(trimmed) ?: continue
            when (kv.first) {
                "words" -> {
                    val valTrimmed = stripUnquotedComment(kv.second).trim()
                    if (!valTrimmed.startsWith("[]")) {
                        inWords = true
                    }
                }

                "start_ms" -> {
                    val ms = parseTimestampInt(kv.second) ?: continue
                    if (inWords && currWord != null) {
                        currWord?.startMs = ms
                    } else if (!inWords) {
                        activeLine.startMs = ms
                    }
                }

                "end_ms" -> {
                    val ms = parseTimestampInt(kv.second) ?: continue
                    if (inWords && currWord != null) {
                        currWord?.endMs = ms
                    } else if (!inWords) {
                        activeLine.endMs = ms
                    }
                }
            }
        }

        finishLine()
        if (parsedLines.isEmpty()) return null

        parsedLines.sortBy { it.startMs ?: 0L }
        val finalized =
            parsedLines.mapIndexed { i, line ->
                val nextStart = parsedLines.getOrNull(i + 1)?.startMs
                val filledEnd = if (line.endMs == null && nextStart != null) nextStart else line.endMs
                if (filledEnd != line.endMs) line.copy(endMs = filledEnd) else line
            }

        val syncType =
            when {
                finalized.any { line -> line.words.any { it.startMs != null } } -> SyncType.WORD
                finalized.any { it.startMs != null } -> SyncType.LINE
                else -> return null
            }
        return syncType to finalized
    }

    private fun findLinesHeaderIndex(rawLines: List<String>): Int {
        for (i in rawLines.indices) {
            val raw = rawLines[i]
            if (raw.isEmpty() || raw[0].isWhitespace() || raw[0] == '#') continue
            val kv = splitLeadingKeyValue(raw) ?: continue
            if (kv.first == "lines") {
                val remainder = stripUnquotedComment(kv.second).trim()
                if (remainder.isEmpty()) return i
                // Inline empty sequence (`lines: []`) or non-sequence value has no lines to parse.
                return -1
            }
        }
        return -1
    }

    private fun leadingWhitespaceCount(line: String): Int {
        var i = 0
        while (i < line.length && line[i].isWhitespace()) i++
        return i
    }

    /**
     * Splits on the first key-colon separator (`key:` at start of statement) so colons
     * inside scalar values are never misidentified as keys.
     */
    private fun splitLeadingKeyValue(statement: String): Pair<String, String>? {
        val colonIdx = statement.indexOf(':')
        if (colonIdx <= 0) return null
        if (colonIdx + 1 < statement.length && !statement[colonIdx + 1].isWhitespace()) {
            return null
        }
        val key = statement.substring(0, colonIdx).trim()
        if (key.isEmpty() || key.any { it == '\'' || it == '"' || it == '#' }) return null
        val rest = statement.substring(colonIdx + 1)
        return key to rest
    }

    internal fun extractTextValue(rawAfterColon: String): String {
        val s = rawAfterColon.trimStart()
        if (s.isEmpty() || s.startsWith('#')) return ""

        if (s.startsWith('\'')) {
            val out = StringBuilder()
            var i = 1
            while (i < s.length) {
                val ch = s[i]
                if (ch == '\'') {
                    if (i + 1 < s.length && s[i + 1] == '\'') {
                        out.append('\'')
                        i += 2
                        continue
                    }
                    // Matched closing single quote; ignore trailing unquoted whitespace/comment.
                    return out.toString()
                }
                out.append(ch)
                i++
            }
            // Malformed unclosed quote fallback: strip outer matching pair if any, unescape ''.
            val trimmed = s.trim()
            val stripped =
                if (trimmed.length >= 2 && trimmed.startsWith('\'') && trimmed.endsWith('\'')) {
                    trimmed.substring(1, trimmed.length - 1)
                } else {
                    trimmed
                }
            return stripped.replace("''", "'")
        }

        if (s.startsWith('"')) {
            val out = StringBuilder()
            var i = 1
            while (i < s.length) {
                val ch = s[i]
                if (ch == '\\' && i + 1 < s.length) {
                    val next = s[i + 1]
                    if (next == '"' || next == '\\') {
                        out.append(next)
                        i += 2
                        continue
                    }
                }
                if (ch == '"') {
                    return out.toString().replace("''", "'")
                }
                out.append(ch)
                i++
            }
            val trimmed = s.trim()
            val stripped =
                if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
                    trimmed.substring(1, trimmed.length - 1)
                } else {
                    trimmed
                }
            return stripped.replace("''", "'")
        }

        return stripUnquotedComment(s).trim()
    }

    private fun stripUnquotedComment(raw: String): String {
        for (i in raw.indices) {
            if (raw[i] == '#' && (i == 0 || raw[i - 1].isWhitespace())) {
                return raw.substring(0, i)
            }
        }
        return raw
    }

    private fun parseTimestampInt(rawAfterColon: String): Long? {
        val cleaned = stripUnquotedComment(rawAfterColon).trim()
        if (cleaned.isEmpty()) return null
        return cleaned.toLongOrNull()?.takeIf { it >= 0L }
    }

    private fun isParenthesizedBackground(text: String): Boolean {
        val t = text.trim()
        return (t.startsWith('(') && t.endsWith(')')) ||
            (t.startsWith('（') && t.endsWith('）'))
    }
}
