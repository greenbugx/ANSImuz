package com.greenbugx.ansimuz.lyrics.parsers

import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricSyllable
import com.greenbugx.ansimuz.lyrics.LyricWord
import com.greenbugx.ansimuz.lyrics.SyncType

/**
 * Parser for QQ Music QRC karaoke lyrics and XML-wrapped `LyricContent` strings,
 * ported from Python `parsers/qrc.py`.
 */
internal object QrcParser {
    private val XML_ATTR_DOUBLE = Regex("""LyricContent="([^"]*)"""")
    private val XML_ATTR_SINGLE = Regex("""LyricContent='([^']*)'""")
    private val LINE_PATTERN = Regex("""^\s*\[(\d+),(\d+)](.*)$""")
    private val WORD_PATTERN = Regex("""([^()]+)\((\d+),(\d+)\)""")
    private val CLEAN_STAMP = Regex("""\(\d+,\d+\)""")
    private val MULTI_SPACE = Regex("""\s+""")

    fun parse(qrcText: String?): Pair<SyncType, List<LyricLine>> {
        if (qrcText.isNullOrBlank()) return SyncType.PLAIN to emptyList()

        val extracted =
            XML_ATTR_DOUBLE.find(qrcText)?.groupValues?.get(1)
                ?: XML_ATTR_SINGLE.find(qrcText)?.groupValues?.get(1)
                ?: qrcText
        val rawLyrics = decodeEntities(extracted)

        val lines = ArrayList<LyricLine>()
        var hasWordSync = false

        for (rawLine in rawLyrics.lineSequence()) {
            val lineMatch = LINE_PATTERN.matchEntire(rawLine) ?: continue
            val startMs = lineMatch.groupValues[1].toLongOrNull() ?: continue
            val durMs = lineMatch.groupValues[2].toLongOrNull() ?: 0L
            val lineEndMs = if (durMs > 0L) startMs + durMs else null
            val body = lineMatch.groupValues[3]

            data class QrcTok(
                val raw: String,
                val startMs: Long,
                val endMs: Long,
            )

            val tokens =
                WORD_PATTERN
                    .findAll(body)
                    .mapNotNull { match ->
                        val txt = match.groupValues[1]
                        val s = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                        val d = match.groupValues[3].toLongOrNull() ?: 0L
                        QrcTok(txt, s, s + d)
                    }.toList()

            val words = ArrayList<LyricWord>()
            val currSyls = ArrayList<QrcTok>()

            fun flushCurrWord() {
                if (currSyls.isEmpty()) return
                val combined = currSyls.joinToString("") { it.raw }.trim()
                if (combined.isNotEmpty()) {
                    val wStart = currSyls.first().startMs
                    val wEnd = currSyls.last().endMs
                    val syls =
                        if (currSyls.size > 1) {
                            currSyls.mapNotNull { s ->
                                val t = s.raw.trim()
                                if (t.isEmpty()) null else LyricSyllable(t, s.startMs, s.endMs)
                            }
                        } else {
                            emptyList()
                        }
                    words += LyricWord(combined, wStart, wEnd, syls)
                }
                currSyls.clear()
            }

            for (idx in tokens.indices) {
                val tok = tokens[idx]
                if (tok.raw.isBlank()) {
                    flushCurrWord()
                    continue
                }
                currSyls += tok
                if (tok.raw.endsWith(' ') || tok.raw.endsWith('\t') || idx == tokens.lastIndex) {
                    flushCurrWord()
                }
            }
            flushCurrWord()

            var fullText =
                if (words.isNotEmpty()) {
                    hasWordSync = true
                    words.joinToString(" ") { it.text }
                } else {
                    MULTI_SPACE.replace(CLEAN_STAMP.replace(body, "").trim(), " ")
                }

            val bTrim = body.trim()
            val tTrim = fullText.trim()
            val isBg =
                (tTrim.startsWith('(') && tTrim.endsWith(')')) ||
                    (tTrim.startsWith('（') && tTrim.endsWith('）')) ||
                    (bTrim.startsWith('(') && bTrim.endsWith(')')) ||
                    (bTrim.startsWith('（') && bTrim.endsWith('）'))
            if (isBg &&
                !(tTrim.startsWith('(') && tTrim.endsWith(')')) &&
                !(tTrim.startsWith('（') && tTrim.endsWith('）'))
            ) {
                fullText = "($fullText)"
            }

            lines +=
                LyricLine(
                    text = fullText,
                    startMs = startMs,
                    endMs = lineEndMs,
                    words = words,
                    isBackground = isBg,
                    singer = 0,
                )
        }

        if (lines.isEmpty()) return SyncType.PLAIN to emptyList()

        lines.sortBy { it.startMs ?: 0L }
        val finalized =
            lines.mapIndexed { idx, line ->
                val inferredEnd = if (line.endMs == null) lines.getOrNull(idx + 1)?.startMs else line.endMs
                if (inferredEnd != line.endMs) line.copy(endMs = inferredEnd) else line
            }
        val syncType = if (hasWordSync) SyncType.WORD else SyncType.LINE
        return syncType to finalized
    }

    internal fun decodeEntities(text: String): String {
        if ('&' !in text) return text
        return text
            .replace(Regex("""&#x([0-9a-fA-F]+);""")) { m -> decodeCodePoint(m.groupValues[1], 16) ?: m.value }
            .replace(Regex("""&#(\d+);""")) { m -> decodeCodePoint(m.groupValues[1], 10) ?: m.value }
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }

    private fun decodeCodePoint(
        raw: String,
        radix: Int,
    ): String? {
        val cp = raw.toIntOrNull(radix) ?: return null
        return if (Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else null
    }
}
