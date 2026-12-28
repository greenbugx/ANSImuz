package com.greenbugx.ansimuz.lyrics.parsers

import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricSyllable
import com.greenbugx.ansimuz.lyrics.LyricWord
import com.greenbugx.ansimuz.lyrics.SyncType
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parser for LyricsPlus v2 JSON payloads (`/v2/lyrics/get`),
 * ported from Python `parsers/lyrics_plus.py`.
 */
internal object LyricsPlusParser {
    fun parse(response: JSONObject?): Pair<SyncType, List<LyricLine>> {
        if (response == null) return SyncType.PLAIN to emptyList()
        val lyricsArr = response.optJSONArray("lyrics") ?: return SyncType.PLAIN to emptyList()
        if (lyricsArr.length() == 0) return SyncType.PLAIN to emptyList()

        val bgSingers = HashSet<String>()
        val agentsObj = response.optJSONObject("metadata")?.optJSONObject("agents")
        if (agentsObj != null) {
            val keys = agentsObj.keys()
            while (keys.hasNext()) {
                val agentId = keys.next()
                val agentInfo = agentsObj.optJSONObject(agentId) ?: continue
                val type = agentInfo.optString("type", "").lowercase()
                if (type == "background" || type == "bg") {
                    bgSingers += agentId
                    val alias = agentInfo.optString("alias", "").trim()
                    if (alias.isNotEmpty()) bgSingers += alias
                }
            }
        }

        data class TempLine(
            val startMs: Long,
            val endMs: Long?,
            val text: String,
            val words: List<LyricWord>,
            val isBackground: Boolean,
            val singerName: String?,
            val saysOpposite: Boolean,
            val background: LyricLine?,
        )

        data class RawSyl(
            val text: String,
            val startMs: Long,
            val endMs: Long,
        )

        fun groupSyllablesIntoWords(syls: List<RawSyl>): List<LyricWord> {
            val out = ArrayList<LyricWord>()
            val currSyls = ArrayList<RawSyl>()
            for (j in syls.indices) {
                val syl = syls[j]
                currSyls += syl
                val isLast = j == syls.lastIndex
                if (syl.text.endsWith(' ') || syl.text.endsWith('\t') || isLast) {
                    val combined = currSyls.joinToString("") { it.text }.trim()
                    if (combined.isNotEmpty()) {
                        val wStart = currSyls.first().startMs
                        val wEnd = currSyls.last().endMs
                        val sylList =
                            if (currSyls.size > 1) {
                                currSyls.mapNotNull { s ->
                                    val t = s.text.trim()
                                    if (t.isEmpty()) null else LyricSyllable(t, s.startMs, s.endMs)
                                }
                            } else {
                                emptyList()
                            }
                        out += LyricWord(combined, wStart, wEnd, sylList)
                    }
                    currSyls.clear()
                }
            }
            return out
        }

        val tempLines = ArrayList<TempLine>(lyricsArr.length())
        var hasWordSync = false

        for (i in 0 until lyricsArr.length()) {
            val rawLine = lyricsArr.optJSONObject(i) ?: continue
            if (!rawLine.has("time") || rawLine.isNull("time")) continue
            val timeMs = rawLine.optLong("time", -1L)
            if (timeMs < 0L) continue
            val durMs =
                if (rawLine.has("duration") && !rawLine.isNull("duration")) {
                    rawLine.optLong("duration", 0L)
                } else {
                    0L
                }

            val syllabus = rawLine.optJSONArray("syllabus")
            val leadSyls = ArrayList<RawSyl>()
            val bgSyls = ArrayList<RawSyl>()

            if (syllabus != null && syllabus.length() > 0) {
                for (j in 0 until syllabus.length()) {
                    val sylObj = syllabus.optJSONObject(j) ?: continue
                    if (!sylObj.has("time") || sylObj.isNull("time")) continue
                    val rawText = sylObj.optString("text", "")
                    val sTime = sylObj.optLong("time", -1L)
                    if (sTime < 0L) continue
                    val sDur =
                        if (sylObj.has("duration") && !sylObj.isNull("duration")) {
                            sylObj.optLong("duration", 0L).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                    val item = RawSyl(rawText, sTime, sTime + sDur)
                    if (isSyllableBackground(sylObj, bgSingers)) {
                        bgSyls += item
                    } else {
                        leadSyls += item
                    }
                }
            }

            val leadWords = if (leadSyls.isNotEmpty()) groupSyllablesIntoWords(leadSyls) else emptyList()
            val bgWords = if (bgSyls.isNotEmpty()) groupSyllablesIntoWords(bgSyls) else emptyList()

            val words = ArrayList<LyricWord>()
            var attachedBg: LyricLine? = null
            var fullText: String
            val lineStart: Long
            val lineEnd: Long?

            if (leadWords.isNotEmpty()) {
                hasWordSync = true
                words += leadWords
                fullText = leadWords.joinToString(" ") { it.text }
                val firstWordStart = leadWords.first().startMs
                lineStart = if (firstWordStart != null) minOf(timeMs, firstWordStart) else timeMs
                lineEnd = leadWords.last().endMs

                if (bgWords.isNotEmpty()) {
                    val bgText = bgWords.joinToString(" ") { it.text }
                    val bgStart = bgWords.first().startMs ?: lineStart
                    val bgEnd = bgWords.last().endMs ?: lineEnd
                    attachedBg =
                        LyricLine(
                            text = bgText,
                            startMs = bgStart,
                            endMs = bgEnd,
                            words = bgWords,
                            isBackground = true,
                            singer = 0,
                            background = null,
                        )
                }
            } else if (bgWords.isNotEmpty()) {
                hasWordSync = true
                words += bgWords
                fullText = bgWords.joinToString(" ") { it.text }
                val firstWordStart = bgWords.first().startMs
                lineStart = if (firstWordStart != null) minOf(timeMs, firstWordStart) else timeMs
                lineEnd = bgWords.last().endMs
            } else {
                fullText = rawLine.optString("text", "").trim()
                lineStart = timeMs
                lineEnd = if (durMs > 0L) timeMs + durMs else null
                for (tok in fullText.split(Regex("\\s+"))) {
                    if (tok.isNotEmpty()) words += LyricWord(text = tok)
                }
            }

            var singerName: String? = null
            var saysOpposite = false
            var isBg =
                rawLine.optBoolean("isBackground", false) ||
                    rawLine.optBoolean("background", false) ||
                    (leadWords.isEmpty() && bgWords.isNotEmpty())

            when (val elem = rawLine.opt("element")) {
                is JSONObject -> {
                    val sVal = elem.optString("singer", "").trim()
                    if (sVal.isNotEmpty()) singerName = sVal
                    val vType =
                        (
                            elem
                                .optString("vocal_type", "")
                                .ifEmpty { elem.optString("type", "") }
                                .ifEmpty { elem.optString("role", "") }
                        ).lowercase()
                    if (vType == "background" || vType == "bg" || vType == "x-bg") isBg = true
                }
                is JSONArray -> {
                    for (k in 0 until elem.length()) {
                        val tag = elem.optString(k, "").lowercase()
                        if (tag == "opposite" || tag == "right") {
                            saysOpposite = true
                        } else if (tag == "background" || tag == "bg" || tag == "x-bg") {
                            isBg = true
                        }
                    }
                }
            }

            if (singerName != null && singerName in bgSingers) {
                isBg = true
            }

            val trimmed = fullText.trim()
            if (attachedBg == null) {
                if ((trimmed.startsWith('(') && trimmed.endsWith(')')) ||
                    (trimmed.startsWith('（') && trimmed.endsWith('）'))
                ) {
                    isBg = true
                } else if (isBg && fullText.isNotEmpty()) {
                    fullText = "($fullText)"
                }
            } else {
                // Lead line owns its inline background vocal
                // lead line itself is not a background row.
                isBg = false
            }

            tempLines +=
                TempLine(
                    startMs = lineStart,
                    endMs = lineEnd,
                    text = fullText,
                    words = words,
                    isBackground = isBg,
                    singerName = singerName,
                    saysOpposite = saysOpposite,
                    background = attachedBg,
                )
        }

        if (tempLines.isEmpty()) return SyncType.PLAIN to emptyList()

        val distinctSingers = ArrayList<String>()
        for (l in tempLines) {
            val s = l.singerName
            if (s != null && s !in distinctSingers) {
                distinctSingers += s
            }
        }
        val hasMulti = distinctSingers.size > 1

        val sorted =
            tempLines
                .map { l ->
                    val singer =
                        when {
                            l.saysOpposite -> 1
                            hasMulti && l.singerName != null -> distinctSingers.indexOf(l.singerName).coerceAtLeast(0)
                            else -> 0
                        }
                    LyricLine(
                        text = l.text,
                        startMs = l.startMs,
                        endMs = l.endMs,
                        words = l.words,
                        isBackground = l.isBackground,
                        singer = singer,
                        background = l.background?.copy(singer = singer),
                    )
                }.sortedBy { it.startMs ?: 0L }

        val merged = ArrayList<LyricLine>(sorted.size)
        for (line in sorted) {
            val lastIdx = merged.lastIndex
            val prevLead = if (lastIdx >= 0 && !merged[lastIdx].isBackground) merged[lastIdx] else null
            val overlapsPrevLead =
                prevLead?.endMs != null &&
                    line.startMs != null &&
                    line.startMs < prevLead.endMs
            if (line.isBackground && line.background == null && prevLead != null && overlapsPrevLead) {
                merged[lastIdx] =
                    prevLead.copy(
                        background = mergeBackgroundLines(prevLead.background, line.copy(background = null)),
                    )
            } else {
                merged += line
            }
        }

        val finalized =
            merged.mapIndexed { idx, line ->
                val inferredEnd = if (line.endMs == null) merged.getOrNull(idx + 1)?.startMs else line.endMs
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

        val syncType = if (hasWordSync) SyncType.WORD else SyncType.LINE
        return syncType to finalized
    }

    private fun isSyllableBackground(
        sylObj: JSONObject,
        bgSingers: Set<String>,
    ): Boolean {
        if (sylObj.optBoolean("isBackground", false) || sylObj.optBoolean("background", false)) {
            return true
        }
        val vType =
            (
                sylObj
                    .optString("vocal_type", "")
                    .ifEmpty { sylObj.optString("type", "") }
                    .ifEmpty { sylObj.optString("role", "") }
            ).lowercase()
        if (vType == "background" || vType == "bg" || vType == "x-bg") return true

        when (val elem = sylObj.opt("element")) {
            is JSONObject -> {
                val singer = elem.optString("singer", "").trim()
                if (singer.isNotEmpty() && singer in bgSingers) return true
                val eType =
                    (
                        elem
                            .optString("vocal_type", "")
                            .ifEmpty { elem.optString("type", "") }
                            .ifEmpty { elem.optString("role", "") }
                    ).lowercase()
                if (eType == "background" || eType == "bg" || eType == "x-bg") return true
            }
            is JSONArray -> {
                for (k in 0 until elem.length()) {
                    val tag = elem.optString(k, "").lowercase()
                    if (tag == "background" || tag == "bg" || tag == "x-bg") return true
                }
            }
        }
        return false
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
            if (existingTimed == additionTimed) {
                existing.words + addition.words
            } else {
                emptyList()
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
}
