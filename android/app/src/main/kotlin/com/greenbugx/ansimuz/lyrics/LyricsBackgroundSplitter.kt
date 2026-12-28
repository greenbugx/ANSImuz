package com.greenbugx.ansimuz.lyrics

/**
 * Splits trailing parenthesized backing vocals from lead lines after a winning
 * provider result is chosen and right before it is cached.
 *
 * Sources that already mark backing vocals structurally (TTML `x-bg`, LRC `[bg:...]`,
 * or LyricsPlus background syllables) populate [LyricLine.background] during parsing and
 * are left untouched here.
 */
internal object LyricsBackgroundSplitter {
    private val MULTI_SPACE = Regex("""\s+""")

    fun splitResult(result: LyricsResult): LyricsResult {
        if (result.lines.isEmpty()) return result
        var changed = false
        val updatedLines =
            result.lines.map { line ->
                val split = splitLine(line)
                if (split !== line) changed = true
                split
            }
        return if (changed) result.copy(lines = updatedLines) else result
    }

    fun splitLine(line: LyricLine): LyricLine {
        // Respect sources that already populated a background vocal or marked the whole line as one.
        if (line.background != null || line.isBackground) return line

        val trimmed = line.text.trimEnd()
        if (trimmed.isEmpty()) return line

        val openIndex = findTrailingBracketStart(trimmed) ?: return line
        val leadText = trimmed.substring(0, openIndex).trimEnd()
        val backingText = trimmed.substring(openIndex).trim()

        if (leadText.isEmpty() || !leadText.any { it.isLetterOrDigit() }) return line
        if (!backingText.any { it.isLetterOrDigit() }) return line

        val hasTimedWords = line.words.any { it.startMs != null }
        if (!hasTimedWords) {
            // Line-synced or plain line: no word timings to divide, so lead and background
            // share the lead timestamps and UI presents them together.
            val leadWords = if (line.words.isEmpty()) emptyList() else splitWhitespaceWords(leadText)
            val bgWords = if (line.words.isEmpty()) emptyList() else splitWhitespaceWords(backingText)
            return line.copy(
                text = leadText,
                words = leadWords,
                background =
                    LyricLine(
                        text = backingText,
                        startMs = line.startMs,
                        endMs = line.endMs,
                        words = bgWords,
                        isBackground = true,
                        singer = line.singer,
                        background = null,
                    ),
            )
        }

        // Word-synced line: only split when the opening bracket lands cleanly on a word boundary.
        val splitWordIndex = findWordIndexStartingAt(line.text, line.words, openIndex) ?: return line
        if (splitWordIndex <= 0 || splitWordIndex >= line.words.size) return line

        val leadWords = line.words.subList(0, splitWordIndex).toList()
        val backingWords = line.words.subList(splitWordIndex, line.words.size).toList()
        if (backingWords.none { it.startMs != null }) return line

        val bgStart = backingWords.firstNotNullOfOrNull { it.startMs } ?: line.startMs
        val bgEnd = backingWords.mapNotNull { it.endMs }.maxOrNull() ?: line.endMs
        val leadEnd = leadWords.mapNotNull { it.endMs }.maxOrNull() ?: line.endMs

        return line.copy(
            text = leadText,
            endMs = leadEnd,
            words = leadWords,
            background =
                LyricLine(
                    text = backingText,
                    startMs = bgStart,
                    endMs = bgEnd,
                    words = backingWords,
                    isBackground = true,
                    singer = line.singer,
                    background = null,
                ),
        )
    }

    /**
     * Walks backwards from the end of [trimmed] to locate the matching opening bracket
     * for a trailing `(...)` or `（...）` segment. Returns `null` when brackets are
     * unbalanced/confusingly nested, span the entire line, or open mid-word.
     */
    internal fun findTrailingBracketStart(trimmed: String): Int? {
        if (trimmed.isEmpty()) return null
        val last = trimmed.last()
        if (last != ')' && last != '）') return null

        val closeStack = ArrayList<Char>()
        var openIndex: Int? = null
        for (i in trimmed.indices.reversed()) {
            val ch = trimmed[i]
            when (ch) {
                ')' -> closeStack.add('(')
                '）' -> closeStack.add('（')
                ']' -> closeStack.add('[')
                '(', '（', '[' -> {
                    val expected = closeStack.removeLastOrNull() ?: return null
                    if (expected != ch) return null
                    if (closeStack.isEmpty()) {
                        // A trailing `[...]` is not a parenthesized vocal echo.
                        if (ch == '[') return null
                        openIndex = i
                        break
                    }
                }
            }
        }

        val open = openIndex ?: return null
        // Whole line inside brackets is already its own background line, not lead + answer.
        if (open <= 0) return null
        // Must open on a separator/whitespace boundary rather than inside a word like `wait(ing)`.
        if (!trimmed[open - 1].isWhitespace()) return null

        // Reject confusing or unbalanced brackets in the lead prefix (e.g. `Hello (a (b)`).
        val leadPrefix = trimmed.substring(0, open)
        if (!hasBalancedBrackets(leadPrefix)) return null

        return open
    }

    private fun hasBalancedBrackets(segment: String): Boolean {
        val stack = ArrayList<Char>()
        for (ch in segment) {
            when (ch) {
                '(' -> stack.add(')')
                '（' -> stack.add('）')
                '[' -> stack.add(']')
                ')', '）', ']' -> {
                    val expected = stack.removeLastOrNull() ?: return false
                    if (expected != ch) return false
                }
            }
        }
        return stack.isEmpty()
    }

    private fun findWordIndexStartingAt(
        text: String,
        words: List<LyricWord>,
        targetOffset: Int,
    ): Int? {
        var cursor = 0
        for (i in words.indices) {
            val wordText = words[i].text
            if (wordText.isEmpty()) continue
            val pos = text.indexOf(wordText, cursor)
            if (pos < 0) return null
            if (pos == targetOffset) return i
            if (pos > targetOffset) return null
            cursor = pos + wordText.length
        }
        return null
    }

    private fun splitWhitespaceWords(text: String): List<LyricWord> =
        text
            .split(MULTI_SPACE)
            .filter { it.isNotEmpty() }
            .map { LyricWord(text = it) }
}
