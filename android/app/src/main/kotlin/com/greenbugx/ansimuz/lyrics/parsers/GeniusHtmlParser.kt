package com.greenbugx.ansimuz.lyrics.parsers

import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricWord

/**
 * Pure Kotlin HTML extractor for Genius song pages (`data-lyrics-container="true"`
 * and `div.lyrics`), artifact cleaner, and stanza-preserving line builder ported
 * faithfully from Python `genius.py`.
 */
internal object GeniusHtmlParser {
    private val UNICODE_SPACES = Regex("""[\u00a0\u2000-\u200b\u202f\u205f\u3000\ufeff]""")
    private val YOU_MIGHT_ALSO_LIKE = Regex("""\d*You might also like""", RegexOption.IGNORE_CASE)
    private val TRAILING_EMBED = Regex("""\d*Embed\s*$""", RegexOption.IGNORE_CASE)
    private val ATTR_REGEX = Regex("""([a-zA-Z0-9_:-]+)\s*(?:=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+)))?""")
    private val EXCLUDED_TAGS = setOf("script", "style", "button")
    private val BLOCK_NEWLINE_TAGS = setOf("p", "div")

    fun parseHtml(htmlText: String?): List<LyricLine>? {
        if (htmlText.isNullOrBlank()) return null
        val extracted = extractContainerText(htmlText)
        if (extracted.isBlank()) return null
        val cleaned = stripArtifacts(QrcParser.decodeEntities(extracted))
        val lines = textToLyricLines(cleaned)
        return lines.takeIf { it.isNotEmpty() }
    }

    internal fun stripArtifacts(raw: String): String {
        var cleaned = UNICODE_SPACES.replace(raw, " ")
        cleaned = YOU_MIGHT_ALSO_LIKE.replace(cleaned, "").trim()
        cleaned = TRAILING_EMBED.replace(cleaned, "").trim()
        return cleaned
    }

    internal fun isSectionHeader(text: String): Boolean {
        val s = text.trim()
        return s.startsWith('[') && s.endsWith(']') && s.length > 2 && s.substring(1, s.length - 1).isNotBlank()
    }

    internal fun textToLyricLines(text: String): List<LyricLine> {
        val result = ArrayList<LyricLine>()
        var lastWasGap = false

        for (rawLine in text.lineSequence()) {
            val line = TRAILING_EMBED.replace(rawLine.trim(), "").trim()
            if (line.isEmpty()) {
                if (!lastWasGap && result.isNotEmpty()) {
                    result += LyricLine(text = "")
                    lastWasGap = true
                }
            } else {
                val secHeader = isSectionHeader(line)
                val isBg =
                    !secHeader &&
                        (
                            (line.startsWith('(') && line.endsWith(')')) ||
                                (line.startsWith('（') && line.endsWith('）'))
                        )
                val words =
                    line
                        .split(Regex("\\s+"))
                        .filter { it.isNotEmpty() }
                        .map { LyricWord(text = it) }
                result +=
                    LyricLine(
                        text = line,
                        words = words,
                        isBackground = isBg,
                        singer = 0,
                    )
                lastWasGap = false
            }
        }

        while (result.isNotEmpty() && result.first().text.isEmpty()) {
            result.removeAt(0)
        }
        while (result.isNotEmpty() && result.last().text.isEmpty()) {
            result.removeAt(result.lastIndex)
        }
        return result
    }

    private fun extractContainerText(html: String): String {
        val out = StringBuilder()
        var depth = 0
        val containerDepths = ArrayList<Int>()
        var excludeDepth: Int? = null
        var i = 0
        val n = html.length

        while (i < n) {
            val lt = html.indexOf('<', i)
            if (lt < 0) {
                if (containerDepths.isNotEmpty() && excludeDepth == null) {
                    out.append(html.substring(i))
                }
                break
            }
            if (lt > i && containerDepths.isNotEmpty() && excludeDepth == null) {
                out.append(html.substring(i, lt))
            }

            if (html.startsWith("<!--", lt)) {
                val commentEnd = html.indexOf("-->", lt + 4)
                i = if (commentEnd < 0) n else commentEnd + 3
                continue
            }

            val gt = findTagEnd(html, lt + 1)
            if (gt < 0) break

            val rawTag = html.substring(lt + 1, gt).trim()
            i = gt + 1
            if (rawTag.isEmpty() || rawTag.startsWith('!')) continue

            val isClosing = rawTag.startsWith('/')
            val selfClosing = !isClosing && rawTag.endsWith('/')

            if (isClosing) {
                val tagName =
                    rawTag
                        .drop(1)
                        .trim()
                        .takeWhile { !it.isWhitespace() }
                        .lowercase()
                if (tagName.isEmpty()) continue
                if (containerDepths.isNotEmpty() && excludeDepth == null && tagName in BLOCK_NEWLINE_TAGS) {
                    out.append('\n')
                }
                if (excludeDepth != null && depth <= excludeDepth) {
                    excludeDepth = null
                }
                if (containerDepths.isNotEmpty() && depth == containerDepths.last()) {
                    containerDepths.removeAt(containerDepths.lastIndex)
                    out.append('\n')
                }
                if (depth > 0) depth--
            } else {
                val body = if (selfClosing) rawTag.dropLast(1).trim() else rawTag
                val tagName = body.takeWhile { !it.isWhitespace() }.lowercase()
                if (tagName.isEmpty()) continue

                depth++
                val attrsRaw = body.drop(tagName.length)
                val attrs = parseAttributes(attrsRaw)
                val cls = attrs["class"].orEmpty()
                val clsTokens = cls.split(Regex("\\s+"))

                val isContainer =
                    tagName == "div" &&
                        (
                            attrs["data-lyrics-container"] == "true" ||
                                "lyrics" in clsTokens
                        )
                if (isContainer) {
                    containerDepths += depth
                }

                if (containerDepths.isNotEmpty()) {
                    val isExcluded =
                        tagName in EXCLUDED_TAGS ||
                            attrs["data-exclude-from-selection"] == "true" ||
                            clsTokens.any { "LyricsHeader" in it || "SongBio" in it || "InreadAd" in it }
                    if (isExcluded && excludeDepth == null && !selfClosing) {
                        excludeDepth = depth
                    } else if (excludeDepth == null && (tagName == "br" || tagName == "p")) {
                        out.append('\n')
                    }
                }

                if (selfClosing || tagName == "br") {
                    if (excludeDepth != null && depth <= excludeDepth) excludeDepth = null
                    if (containerDepths.isNotEmpty() && depth == containerDepths.last()) {
                        containerDepths.removeAt(containerDepths.lastIndex)
                        out.append('\n')
                    }
                    depth--
                }
            }
        }
        return out.toString()
    }

    private fun findTagEnd(
        html: String,
        start: Int,
    ): Int {
        var quote: Char? = null
        for (idx in start until html.length) {
            val ch = html[idx]
            if (quote != null) {
                if (ch == quote) quote = null
            } else {
                when (ch) {
                    '"', '\'' -> quote = ch
                    '>' -> return idx
                }
            }
        }
        return -1
    }

    private fun parseAttributes(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val map = HashMap<String, String>()
        for (match in ATTR_REGEX.findAll(raw)) {
            val key = match.groupValues[1].lowercase()
            val value =
                match.groupValues[2].ifEmpty {
                    match.groupValues[3].ifEmpty { match.groupValues[4] }
                }
            map[key] = value
        }
        return map
    }
}
