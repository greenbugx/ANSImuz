package com.greenbugx.ansimuz.lyrics.parsers

import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricSyllable
import com.greenbugx.ansimuz.lyrics.LyricWord
import com.greenbugx.ansimuz.lyrics.LyricsTimestamps
import com.greenbugx.ansimuz.lyrics.SyncType
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.Reader
import java.io.StringReader
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Parser for TTML (Timed Text Markup Language) lyric payloads used by lrc.red
 * and BetterLyrics. Uses Android's built-in [XmlPullParser] (`KXmlParser`) on
 * device, with a hardened JDK DOM-backed [XmlPullParser] fallback strictly for
 * unmocked local JVM unit tests.
 */
internal object TtmlParser {
    private val MULTI_WHITESPACE = Regex("\\s+")
    private val SKIPPED_ROLES = setOf("x-translation", "x-roman")

    private data class SpanFrame(
        val startMs: Long?,
        val endMs: Long?,
        val isSkipped: Boolean,
        val isBackground: Boolean,
        val isBgRoot: Boolean,
        val hasTimedAttrs: Boolean,
        val singerOverride: Int?,
    )

    private data class LeafSegment(
        val text: String,
        val startMs: Long?,
        val endMs: Long?,
        val hasSpanTiming: Boolean,
        val isBackground: Boolean,
        val singerOverride: Int? = null,
    )

    private class ParagraphState(
        val beginMs: Long?,
        val rawBeginMs: Long?,
        val endMs: Long?,
        val singer: Int,
        val isBackground: Boolean,
        val segments: MutableList<LeafSegment> = ArrayList(),
    )

    fun parse(ttmlText: String?): Pair<SyncType, List<LyricLine>> {
        if (ttmlText.isNullOrBlank()) return SyncType.PLAIN to emptyList()
        return runCatching {
            val parser = createPullParser()
            parser.setInput(StringReader(ttmlText))
            parseFromPullParser(parser)
        }.getOrElse {
            SyncType.PLAIN to emptyList()
        }
    }

    private fun parseFromPullParser(parser: XmlPullParser): Pair<SyncType, List<LyricLine>> {
        var frameRate = LyricsTimestamps.DEFAULT_FRAME_RATE
        var bodyOffsetMs = 0L
        val agentOrder = LinkedHashMap<String, Int>()
        val rawLines = ArrayList<LyricLine>()

        var paragraph: ParagraphState? = null
        val spanStack = ArrayList<SpanFrame>()
        var skipDepth = 0

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag =
                        parser.name
                            ?.substringAfter(':')
                            ?.lowercase(Locale.ROOT)
                            .orEmpty()
                    if (skipDepth > 0) {
                        skipDepth++
                    } else {
                        when (tag) {
                            "tt" -> {
                                parser
                                    .attr("ttp:frameRate", "frameRate")
                                    ?.toDoubleOrNull()
                                    ?.takeIf { it > 0.0 }
                                    ?.let { frameRate = it }
                            }

                            "agent" -> {
                                val id = parser.attr("xml:id", "id")?.trim()
                                if (!id.isNullOrEmpty() && !agentOrder.containsKey(id)) {
                                    agentOrder[id] = agentOrder.size
                                }
                            }

                            "body" -> {
                                val beginAttr = parser.attr("begin")
                                bodyOffsetMs = LyricsTimestamps.parseTimestampMs(beginAttr, frameRate) ?: 0L
                            }

                            "p" -> {
                                val role = parser.attr("ttm:role", "role")?.trim()?.lowercase(Locale.ROOT)
                                if (role in SKIPPED_ROLES) {
                                    skipDepth = 1
                                } else {
                                    val beginAttr = parser.attr("begin")
                                    val rawBegin = LyricsTimestamps.parseTimestampMs(beginAttr, frameRate)
                                    val beginMs = rawBegin?.plus(bodyOffsetMs)
                                    val endAttr = parser.attr("end")
                                    val durAttr = parser.attr("dur")
                                    val endMs =
                                        LyricsTimestamps
                                            .parseTimestampMs(endAttr, frameRate)
                                            ?.plus(bodyOffsetMs)
                                            ?: LyricsTimestamps
                                                .parseTimestampMs(durAttr, frameRate)
                                                ?.let { dur -> beginMs?.plus(dur) }

                                    val agent = parser.attr("ttm:agent", "agent")?.trim()
                                    val singer =
                                        if (!agent.isNullOrEmpty()) {
                                            agentOrder.getOrPut(agent) { agentOrder.size }
                                        } else {
                                            0
                                        }
                                    paragraph =
                                        ParagraphState(
                                            beginMs = beginMs,
                                            rawBeginMs = rawBegin,
                                            endMs = endMs,
                                            singer = singer,
                                            isBackground = role == "x-bg",
                                        )
                                    spanStack.clear()
                                }
                            }

                            "span" -> {
                                val activeP = paragraph
                                if (activeP != null) {
                                    val role = parser.attr("ttm:role", "role")?.trim()?.lowercase(Locale.ROOT)
                                    if (role in SKIPPED_ROLES) {
                                        skipDepth = 1
                                    } else {
                                        val parent = spanStack.lastOrNull()
                                        val spanBegin =
                                            resolveSpanTimestampMs(
                                                raw = parser.attr("begin"),
                                                paragraphBeginMs = activeP.beginMs,
                                                rawParagraphBeginMs = activeP.rawBeginMs,
                                                bodyOffsetMs = bodyOffsetMs,
                                                frameRate = frameRate,
                                            )
                                        val spanEnd =
                                            resolveSpanTimestampMs(
                                                raw = parser.attr("end"),
                                                paragraphBeginMs = activeP.beginMs,
                                                rawParagraphBeginMs = activeP.rawBeginMs,
                                                bodyOffsetMs = bodyOffsetMs,
                                                frameRate = frameRate,
                                            ) ?: LyricsTimestamps
                                                .parseTimestampMs(parser.attr("dur"), frameRate)
                                                ?.let { dur -> (spanBegin ?: parent?.startMs)?.plus(dur) }

                                        val effectiveStart = spanBegin ?: parent?.startMs
                                        val effectiveEnd = spanEnd ?: parent?.endMs
                                        val hasTimedAttrs = effectiveStart != null || effectiveEnd != null
                                        val isBgRoot = (role == "x-bg") && (parent?.isBackground != true)
                                        val spanAgent = parser.attr("ttm:agent", "agent")?.trim()
                                        val spanSingerOverride =
                                            if (!spanAgent.isNullOrEmpty()) {
                                                agentOrder.getOrPut(spanAgent) { agentOrder.size }
                                            } else {
                                                parent?.singerOverride
                                            }
                                        spanStack +=
                                            SpanFrame(
                                                startMs = effectiveStart,
                                                endMs = effectiveEnd,
                                                isSkipped = false,
                                                isBackground = (role == "x-bg") || (parent?.isBackground == true),
                                                isBgRoot = isBgRoot,
                                                hasTimedAttrs = hasTimedAttrs,
                                                singerOverride = spanSingerOverride,
                                            )
                                    }
                                }
                            }

                            "br" -> {
                                val activeP = paragraph
                                if (activeP != null) {
                                    val currentSpan = spanStack.lastOrNull()
                                    activeP.segments +=
                                        LeafSegment(
                                            text = " ",
                                            startMs = null,
                                            endMs = null,
                                            hasSpanTiming = false,
                                            isBackground = currentSpan?.isBackground ?: activeP.isBackground,
                                            singerOverride = currentSpan?.singerOverride,
                                        )
                                }
                            }
                        }
                    }
                }

                XmlPullParser.TEXT -> {
                    val activeP = paragraph
                    if (activeP != null && skipDepth == 0) {
                        val rawText = parser.text.orEmpty()
                        if (rawText.isNotEmpty()) {
                            val collapsed = MULTI_WHITESPACE.replace(rawText, " ")
                            if (collapsed.isNotEmpty()) {
                                val currentSpan = spanStack.lastOrNull()
                                activeP.segments +=
                                    LeafSegment(
                                        text = collapsed,
                                        startMs = currentSpan?.startMs,
                                        endMs = currentSpan?.endMs,
                                        hasSpanTiming = currentSpan?.hasTimedAttrs == true,
                                        isBackground = currentSpan?.isBackground ?: activeP.isBackground,
                                        singerOverride = currentSpan?.singerOverride,
                                    )
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val tag =
                        parser.name
                            ?.substringAfter(':')
                            ?.lowercase(Locale.ROOT)
                            .orEmpty()
                    if (skipDepth > 0) {
                        skipDepth--
                    } else if (tag == "span" && spanStack.isNotEmpty()) {
                        val popped = spanStack.removeAt(spanStack.lastIndex)
                        if (popped.isBgRoot) {
                            paragraph?.segments?.add(
                                LeafSegment(
                                    text = " ",
                                    startMs = null,
                                    endMs = null,
                                    hasSpanTiming = false,
                                    isBackground = true,
                                ),
                            )
                        }
                    } else if (tag == "p" && paragraph != null) {
                        buildLine(paragraph)?.let { rawLines += it }
                        paragraph = null
                        spanStack.clear()
                    }
                }
            }
            event = parser.next()
        }

        if (rawLines.isEmpty()) return SyncType.PLAIN to emptyList()

        // Fill missing line endMs from the next line's startMs when monotonic.
        val finalized = ArrayList<LyricLine>(rawLines.size)
        for (i in rawLines.indices) {
            val line = rawLines[i]
            val filledEnd =
                if (line.endMs == null && line.startMs != null && i + 1 < rawLines.size) {
                    val nextStart = rawLines[i + 1].startMs
                    if (nextStart != null && nextStart >= line.startMs) nextStart else null
                } else {
                    line.endMs
                }
            val updatedBg =
                line.background?.let { bg ->
                    if (bg.endMs == null && filledEnd != null && bg.words.none { it.endMs != null }) {
                        bg.copy(endMs = filledEnd)
                    } else {
                        bg
                    }
                }
            finalized +=
                if (filledEnd != line.endMs || updatedBg !== line.background) {
                    line.copy(endMs = filledEnd, background = updatedBg)
                } else {
                    line
                }
        }

        val syncType =
            when {
                finalized.any { line -> line.words.any { it.startMs != null } } -> SyncType.WORD
                finalized.any { it.startMs != null } -> SyncType.LINE
                else -> SyncType.PLAIN
            }
        return syncType to finalized
    }

    private fun resolveSpanTimestampMs(
        raw: String?,
        paragraphBeginMs: Long?,
        rawParagraphBeginMs: Long?,
        bodyOffsetMs: Long,
        frameRate: Double,
    ): Long? {
        val cleaned = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (cleaned.startsWith('+')) {
            val offset = LyricsTimestamps.parseTimestampMs(cleaned.drop(1), frameRate) ?: return null
            return (paragraphBeginMs ?: bodyOffsetMs) + offset
        }
        val parsed = LyricsTimestamps.parseTimestampMs(cleaned, frameRate) ?: return null
        if (paragraphBeginMs != null &&
            rawParagraphBeginMs != null &&
            parsed < rawParagraphBeginMs &&
            parsed < paragraphBeginMs
        ) {
            return paragraphBeginMs + parsed
        }
        return parsed + bodyOffsetMs
    }

    private fun buildLine(state: ParagraphState): LyricLine? {
        if (state.segments.isEmpty()) return null

        val leadSegments = state.segments.filter { !it.isBackground }
        val bgSegments = state.segments.filter { it.isBackground }
        val hasLeadText = !state.isBackground && leadSegments.any { it.text.isNotBlank() }
        val hasBgText = bgSegments.any { it.text.isNotBlank() }

        if (hasLeadText && hasBgText) {
            val leadText =
                MULTI_WHITESPACE
                    .replace(
                        leadSegments.joinToString("") { it.text },
                        " ",
                    ).trim()
            val bgText =
                MULTI_WHITESPACE
                    .replace(
                        bgSegments.joinToString("") { it.text },
                        " ",
                    ).trim()
            if (leadText.isEmpty() || bgText.isEmpty()) return null

            val leadHasWordSync = leadSegments.any { it.hasSpanTiming && it.text.isNotBlank() && it.startMs != null }
            val bgHasWordSync = bgSegments.any { it.hasSpanTiming && it.text.isNotBlank() && it.startMs != null }

            val leadWords = if (leadHasWordSync) buildWords(leadSegments) else emptyList()
            val bgWords = if (bgHasWordSync) buildWords(bgSegments) else emptyList()

            val leadStart = state.beginMs ?: leadWords.firstNotNullOfOrNull { it.startMs }
            val leadEnd = leadWords.mapNotNull { it.endMs }.maxOrNull() ?: state.endMs
            val bgStart =
                bgWords.firstNotNullOfOrNull { it.startMs }
                    ?: bgSegments.mapNotNull { it.startMs }.minOrNull()
                    ?: leadStart
            val bgEnd =
                bgWords.mapNotNull { it.endMs }.maxOrNull()
                    ?: bgSegments.mapNotNull { it.endMs }.maxOrNull()
                    ?: state.endMs

            val leadSinger =
                leadSegments
                    .firstNotNullOfOrNull { if (it.text.isNotBlank()) it.singerOverride else null }
                    ?: state.singer
            val bgSinger =
                bgSegments
                    .firstNotNullOfOrNull { if (it.text.isNotBlank()) it.singerOverride else null }
                    ?: leadSinger

            return LyricLine(
                text = leadText,
                startMs = leadStart,
                endMs = leadEnd,
                words = leadWords,
                isBackground = false,
                singer = leadSinger,
                background =
                    LyricLine(
                        text = bgText,
                        startMs = bgStart,
                        endMs = bgEnd,
                        words = bgWords,
                        isBackground = true,
                        singer = bgSinger,
                        background = null,
                    ),
            )
        }

        val joinedText =
            MULTI_WHITESPACE
                .replace(
                    state.segments.joinToString("") { it.text },
                    " ",
                ).trim()
        if (joinedText.isEmpty()) return null

        val hasAnyWordSync = state.segments.any { it.hasSpanTiming && it.text.isNotBlank() && it.startMs != null }
        val nonBlankSegments = state.segments.filter { it.text.isNotBlank() }
        val allBg = state.isBackground || (nonBlankSegments.isNotEmpty() && nonBlankSegments.all { it.isBackground })
        val resolvedSinger = nonBlankSegments.firstNotNullOfOrNull { it.singerOverride } ?: state.singer

        val words =
            if (hasAnyWordSync) {
                buildWords(state.segments)
            } else {
                emptyList()
            }

        val effectiveStart = state.beginMs ?: words.firstNotNullOfOrNull { it.startMs }
        val effectiveEnd = state.endMs ?: words.mapNotNull { it.endMs }.maxOrNull()

        return LyricLine(
            text = joinedText,
            startMs = effectiveStart,
            endMs = effectiveEnd,
            words = words,
            isBackground = allBg,
            singer = resolvedSinger,
            background = null,
        )
    }

    private fun buildWords(segments: List<LeafSegment>): List<LyricWord> {
        val words = ArrayList<LyricWord>()
        val pendingSyllables = ArrayList<LyricSyllable>()

        fun flushPending() {
            if (pendingSyllables.isEmpty()) return
            val wordText = pendingSyllables.joinToString("") { it.text }
            val start = pendingSyllables.mapNotNull { it.startMs }.minOrNull()
            val end = pendingSyllables.mapNotNull { it.endMs }.maxOrNull()
            val sylList = if (pendingSyllables.size > 1) pendingSyllables.toList() else emptyList()
            words +=
                LyricWord(
                    text = wordText,
                    startMs = start,
                    endMs = end,
                    syllables = sylList,
                )
            pendingSyllables.clear()
        }

        for (seg in segments) {
            val raw = seg.text
            if (raw.isEmpty()) continue
            if (raw.isBlank()) {
                flushPending()
                continue
            }

            if (raw.first().isWhitespace()) {
                flushPending()
            }
            val endsWithSpace = raw.last().isWhitespace()
            val trimmed = raw.trim()
            val tokens = trimmed.split(' ').filter { it.isNotEmpty() }

            if (tokens.size > 1) {
                flushPending()
                for (tok in tokens) {
                    words +=
                        LyricWord(
                            text = tok,
                            startMs = seg.startMs,
                            endMs = seg.endMs,
                        )
                }
            } else if (tokens.size == 1) {
                pendingSyllables +=
                    LyricSyllable(
                        text = tokens[0],
                        startMs = seg.startMs,
                        endMs = seg.endMs,
                    )
                if (endsWithSpace) {
                    flushPending()
                }
            }
        }
        flushPending()
        return words
    }

    private fun XmlPullParser.attr(vararg names: String): String? {
        for (i in 0 until attributeCount) {
            val full = getAttributeName(i) ?: continue
            val prefix = runCatching { getAttributePrefix(i) }.getOrNull()?.takeIf { it.isNotEmpty() }
            val local = full.substringAfter(':')
            for (target in names) {
                val targetLocal = target.substringAfter(':')
                if (full.equals(target, ignoreCase = true)) return getAttributeValue(i)
                if (prefix != null && "$prefix:$local".equals(target, ignoreCase = true)) {
                    return getAttributeValue(i)
                }
                if (!target.contains(':') && local.equals(targetLocal, ignoreCase = true)) {
                    return getAttributeValue(i)
                }
            }
        }
        return null
    }

    private fun createPullParser(): XmlPullParser {
        runCatching { android.util.Xml.newPullParser() }.getOrNull()?.let { return it }
        runCatching {
            XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        }.getOrNull()?.let { return it }
        return DomXmlPullParser()
    }

    /**
     * Minimal hardened [XmlPullParser] backed by JDK's DOM parser so local JVM tests
     * run without an external kxml2 test dependency while Android uses built-in `KXmlParser`.
     */
    private class DomXmlPullParser : XmlPullParser {
        private data class Ev(
            val type: Int,
            val name: String? = null,
            val text: String? = null,
            val attrs: List<Pair<String, String>> = emptyList(),
        )

        private var events: List<Ev> = listOf(Ev(XmlPullParser.START_DOCUMENT))
        private var index = 0

        override fun setInput(reader: Reader) {
            val raw = reader.readText()
            val dbf =
                DocumentBuilderFactory.newInstance().apply {
                    isNamespaceAware = false
                    isExpandEntityReferences = false
                    setSecureFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                    setSecureFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                    setSecureFeature("http://xml.org/sax/features/external-general-entities", false)
                    setSecureFeature("http://xml.org/sax/features/external-parameter-entities", false)
                    setSecureFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                }
            val doc = dbf.newDocumentBuilder().parse(InputSource(StringReader(raw)))
            val out = ArrayList<Ev>()
            out += Ev(XmlPullParser.START_DOCUMENT)

            fun walk(node: Node) {
                when (node.nodeType) {
                    Node.ELEMENT_NODE -> {
                        val el = node as Element
                        val attrs = ArrayList<Pair<String, String>>(el.attributes.length)
                        for (i in 0 until el.attributes.length) {
                            val a = el.attributes.item(i)
                            attrs += a.nodeName to (a.nodeValue ?: "")
                        }
                        out += Ev(XmlPullParser.START_TAG, name = el.tagName, attrs = attrs)
                        var child = el.firstChild
                        while (child != null) {
                            walk(child)
                            child = child.nextSibling
                        }
                        out += Ev(XmlPullParser.END_TAG, name = el.tagName)
                    }

                    Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                        val txt = node.nodeValue
                        if (!txt.isNullOrEmpty()) {
                            out += Ev(XmlPullParser.TEXT, text = txt)
                        }
                    }
                }
            }
            doc.documentElement?.let { walk(it) }
            out += Ev(XmlPullParser.END_DOCUMENT)
            events = out
            index = 0
        }

        private fun DocumentBuilderFactory.setSecureFeature(
            name: String,
            enabled: Boolean,
        ) {
            try {
                setFeature(name, enabled)
            } catch (_: Throwable) {
                // Ignore unsupported optional parser hardening feature.
            }
        }

        override fun setInput(
            inputStream: java.io.InputStream,
            inputEncoding: String?,
        ) {
            setInput(inputStream.reader(inputEncoding?.let { charset(it) } ?: Charsets.UTF_8))
        }

        override fun getEventType(): Int = events[index].type

        override fun next(): Int {
            if (index + 1 < events.size) index++
            return events[index].type
        }

        override fun getName(): String? = events[index].name

        override fun getText(): String? = events[index].text

        override fun getAttributeCount(): Int = events[index].attrs.size

        override fun getAttributeName(index: Int): String? = events[this.index].attrs[index].first

        override fun getAttributeValue(index: Int): String? = events[this.index].attrs[index].second

        override fun getAttributeValue(
            namespace: String?,
            name: String?,
        ): String? = events[index].attrs.firstOrNull { it.first == name }?.second

        override fun getAttributePrefix(index: Int): String? =
            events[this.index]
                .attrs[index]
                .first
                .substringBefore(':', "")
                .takeIf { it.isNotEmpty() }

        override fun setFeature(
            name: String?,
            state: Boolean,
        ) {}

        override fun getFeature(name: String?): Boolean = false

        override fun setProperty(
            name: String?,
            value: Any?,
        ) {}

        override fun getProperty(name: String?): Any? = null

        override fun getInputEncoding(): String? = null

        override fun defineEntityReplacementText(
            entityName: String?,
            replacementText: String?,
        ) {}

        override fun getNamespaceCount(depth: Int): Int = 0

        override fun getNamespacePrefix(pos: Int): String? = null

        override fun getNamespaceUri(pos: Int): String? = null

        override fun getNamespace(prefix: String?): String? = null

        override fun getDepth(): Int = 0

        override fun getPositionDescription(): String = ""

        override fun getLineNumber(): Int = -1

        override fun getColumnNumber(): Int = -1

        override fun isWhitespace(): Boolean = events[index].text?.isBlank() == true

        override fun getTextCharacters(holderForStartAndLength: IntArray?): CharArray = CharArray(0)

        override fun getNamespace(): String = ""

        override fun getPrefix(): String? = null

        override fun isEmptyElementTag(): Boolean = false

        override fun getAttributeNamespace(index: Int): String = ""

        override fun getAttributeType(index: Int): String = "CDATA"

        override fun isAttributeDefault(index: Int): Boolean = false

        override fun nextToken(): Int = next()

        override fun require(
            type: Int,
            namespace: String?,
            name: String?,
        ) {}

        override fun nextText(): String = ""

        override fun nextTag(): Int = next()
    }
}
