package com.greenbugx.ansimuz.ui.components

import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricsResult
import com.greenbugx.ansimuz.lyrics.LyricsTrack
import com.greenbugx.ansimuz.lyrics.SyncType
import com.greenbugx.ansimuz.music.catalog.SongAboutParser
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.QueueSnapshot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

internal const val DEFAULT_LINE_SWEEP_DURATION_MS = 3_500L
internal const val DEFAULT_WORD_WAVE_TAIL_MS = 160L
internal const val LYRICS_USER_RESUME_DELAY_MS = 1_500L
internal const val LYRICS_SEEK_JUMP_THRESHOLD_MS = 1_200L
internal const val LYRICS_MAX_INTERPOLATION_LEAD_MS = 1_500L
internal const val LYRICS_PROGRESS_JITTER_TOLERANCE_MS = 250L

internal const val MIN_INTRO_GAP_MS = 1_500L
internal const val MIN_INSTRUMENTAL_GAP_MS = 5_500L

internal const val BACKING_OPEN_LEAD_MS = 250L
internal const val BACKING_OPEN_ANIM_MS = 400
internal const val BACKING_CLOSE_ANIM_MS = 450
internal const val BACKING_CLOSE_HANDOVER_DELAY_MS = 360
internal const val BACKING_ACTIVE_ALPHA = 0.78f
internal const val BACKING_FADE_LEAD = 1.6f
internal const val BACKING_REST_SCALE = 0.94f
internal const val BACKING_RISE_DP = 6f

/**
 * Time-driven segment mapped to exact character bounds `[charStart, charEnd)` in
 * [LyricsRenderLine.text]. Uses syllable timings when available, falling back to word
 * timings or empty for line-level sweep.
 */
internal data class LyricsRenderSegment(
    val charStart: Int,
    val charEnd: Int,
    val startMs: Long,
    val endMs: Long,
    val wordIndex: Int,
)

/**
 * Non-overlapping word interval inside [LyricsRenderLine.text] used to drive
 * per-word vertical wave lift.
 */
internal data class LyricsRenderWordSpan(
    val wordIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val startMs: Long?,
    val endMs: Long?,
)

internal data class LyricsInstrumentalBreak(
    val startMs: Long,
    val endMs: Long,
)

internal enum class LyricsHorizontalAlignment {
    CENTER,
    LEFT,
    RIGHT,
}

internal fun resolveMultiSingerHorizontalAlignment(singerSlot: Int): LyricsHorizontalAlignment =
    when (Math.floorMod(singerSlot, 3)) {
        0 -> LyricsHorizontalAlignment.LEFT
        1 -> LyricsHorizontalAlignment.RIGHT
        else -> LyricsHorizontalAlignment.CENTER
    }

internal data class LyricsRenderLine(
    val index: Int,
    val stableKey: String,
    val text: String,
    val startMs: Long?,
    val endMs: Long?,
    val isBackground: Boolean,
    val singer: Int,
    val horizontalAlignment: LyricsHorizontalAlignment = LyricsHorizontalAlignment.CENTER,
    val isWordSynced: Boolean = false,
    val segments: List<LyricsRenderSegment>,
    val wordSpans: List<LyricsRenderWordSpan>,
    val background: LyricsRenderLine? = null,
    val trailingBreak: LyricsInstrumentalBreak? = null,
)

internal data class LyricsBackgroundVisualStyle(
    val heightFraction: Float,
    val alpha: Float,
    val scale: Float,
    val translationYDp: Float,
)

internal data class LyricsPresentationModel(
    val syncType: SyncType,
    val attribution: String,
    val source: String,
    val offsetMs: Long = 0L,
    val introGapEndMs: Long? = null,
    val lines: List<LyricsRenderLine>,
    val timedIndices: IntArray,
    val maxEndPrefixMs: LongArray,
)

internal data class LyricsActiveSelection(
    val primaryIndex: Int,
    val focusIndex: Int,
    val activeIndices: Set<Int>,
) {
    companion object {
        val NONE =
            LyricsActiveSelection(
                primaryIndex = -1,
                focusIndex = -1,
                activeIndices = emptySet(),
            )
    }
}

internal enum class LyricsScrollActionKind {
    NONE,
    JUMP,
    ANIMATE,
}

internal data class LyricsScrollDecision(
    val kind: LyricsScrollActionKind,
    val targetIndex: Int = -1,
)

internal data class LyricsLineVisualEmphasis(
    val alpha: Float,
    val scale: Float,
    val blurRadiusDp: Float,
)

internal data class LyricsInterpolatedClock(
    val positionMs: Long,
    val anchorPolledMs: Long,
    val anchorFrameNs: Long,
    val isSeekJump: Boolean,
)

/**
 * Maps current player queue and playback state to a [LyricsTrack] without
 * prefetching or reading other queue items.
 */
internal fun toCurrentLyricsTrack(
    queue: QueueSnapshot,
    playback: PlaybackSnapshot,
): LyricsTrack? {
    val activeEntry = queue.currentEntry
    val stream = playback.activeStream
    val title = (activeEntry?.title ?: stream?.title)?.trim().orEmpty()
    if (title.isEmpty() || title == "Nothing playing") return null

    val artist = activeEntry?.artist?.trim().orEmpty()
    val durationMs =
        (
            playback.durationMs
                ?: activeEntry?.durationMs
                ?: stream?.durationSeconds?.let { (it * 1000.0).toLong() }
        )?.takeIf { it > 0L }

    val videoId =
        activeEntry?.mediaId?.trim()?.takeIf { it.isNotEmpty() }
            ?: activeEntry?.sourceUrl?.let { SongAboutParser.extractYouTubeVideoId(it) }
            ?: stream?.videoId?.trim()?.takeIf { it.isNotEmpty() }

    return LyricsTrack(
        title = title,
        artist = artist,
        album = activeEntry?.album?.trim()?.takeIf { it.isNotEmpty() },
        durationMs = durationMs,
        videoId = videoId,
    )
}

/**
 * Converts a [LyricsResult] into an immutable UI render model once per track change,
 * precomputing sorted timing index tables and character ranges for words and syllables.
 */
internal fun buildLyricsPresentationModel(
    result: LyricsResult,
    offsetMs: Long = 0L,
    defaultLineSweepMs: Long = DEFAULT_LINE_SWEEP_DURATION_MS,
): LyricsPresentationModel {
    val rawLines = result.lines
    val isSynced = result.syncType != SyncType.PLAIN
    val sungRawIndices =
        if (isSynced) {
            rawLines.indices.filter { isSungLyricLine(rawLines[it]) }
        } else {
            rawLines.indices.toList()
        }

    val firstTimedSungStartMs =
        if (isSynced) {
            sungRawIndices.firstNotNullOfOrNull { idx -> rawLines[idx].startMs }
        } else {
            null
        }
    val introGapEndMs = firstTimedSungStartMs?.takeIf { it >= MIN_INTRO_GAP_MS }

    val renderLines = ArrayList<LyricsRenderLine>(sungRawIndices.size)
    var runningMaxVocalEndMs = Long.MIN_VALUE

    for (pos in sungRawIndices.indices) {
        val rawIdx = sungRawIndices[pos]
        val line = rawLines[rawIdx]
        val nextRawIdx = sungRawIndices.getOrNull(pos + 1)
        val nextTimedStart =
            nextRawIdx?.let { rawLines[it].startMs }
                ?: if (line.endMs == null && line.startMs != null) {
                    findNextStartMsAfter(rawLines, rawIdx)
                } else {
                    null
                }
        val leadEndFallback =
            line.endMs ?: line.startMs?.let { s ->
                nextTimedStart ?: (s + defaultLineSweepMs)
            }

        val currentVocalEnd =
            if (isSynced) {
                resolveKnownVocalEndMs(line, nextTimedStart, result.syncType)
            } else {
                null
            }
        if (currentVocalEnd != null && currentVocalEnd > runningMaxVocalEndMs) {
            runningMaxVocalEndMs = currentVocalEnd
        }

        val renderIndex = renderLines.size
        val bgRender =
            line.background?.let { bg ->
                buildSingleRenderLine(
                    index = renderIndex,
                    keySuffix = "_bg",
                    line = stripBackgroundParenthesesForDisplay(bg),
                    syncType = result.syncType,
                    fallbackStartMs = line.startMs,
                    fallbackEndMs = leadEndFallback,
                    defaultLineSweepMs = defaultLineSweepMs,
                    attachedBg = null,
                ).takeIf { it.text.isNotEmpty() }
            }
        val trailingBreak =
            if (isSynced && nextRawIdx != null) {
                detectTrailingInstrumentalBreak(
                    rawLines = rawLines,
                    rawIdx = rawIdx,
                    nextRawIdx = nextRawIdx,
                    syncType = result.syncType,
                    runningMaxVocalEndMs = runningMaxVocalEndMs,
                )
            } else {
                null
            }
        renderLines +=
            buildSingleRenderLine(
                index = renderIndex,
                keySuffix = "",
                line = line,
                syncType = result.syncType,
                fallbackStartMs = line.startMs,
                fallbackEndMs = leadEndFallback,
                defaultLineSweepMs = defaultLineSweepMs,
                attachedBg = bgRender,
                trailingBreak = trailingBreak,
            )
    }

    val alignedLines = applySingerHorizontalAlignments(renderLines)

    // Build sorted timed-line index array (preserving monotonic order) + prefix-max end times
    // so overlapping line detection does not scan the entire list on every frame.
    val timedList =
        alignedLines
            .filter { it.startMs != null && it.text.isNotBlank() }
            .sortedWith(compareBy<LyricsRenderLine> { it.startMs ?: 0L }.thenBy { it.index })

    val timedIndices = IntArray(timedList.size) { idx -> timedList[idx].index }
    val maxEndPrefix = LongArray(timedList.size)
    var runningMaxEnd = Long.MIN_VALUE
    for (pos in timedList.indices) {
        val candidateEnd = timedList[pos].endMs ?: Long.MAX_VALUE
        if (candidateEnd > runningMaxEnd) {
            runningMaxEnd = candidateEnd
        }
        maxEndPrefix[pos] = runningMaxEnd
    }

    return LyricsPresentationModel(
        syncType = result.syncType,
        attribution = result.attribution,
        source = result.source,
        offsetMs = offsetMs,
        introGapEndMs = introGapEndMs,
        lines = alignedLines,
        timedIndices = timedIndices,
        maxEndPrefixMs = maxEndPrefix,
    )
}

/**
 * Assigns horizontal alignment per singer only when two or more distinct lead singers exist.
 * Single-singer tracks and tracks without distinct multi-singer metadata stay centered.
 * When multi-singer data is present, singers cycle in first-appearance order:
 * 1st -> Left, 2nd -> Right, 3rd -> Center, 4th -> Left, 5th -> Right, 6th -> Center, etc.
 */
internal fun applySingerHorizontalAlignments(lines: List<LyricsRenderLine>): List<LyricsRenderLine> {
    if (lines.isEmpty()) return lines

    val singerSlotByRawId = LinkedHashMap<Int, Int>()
    for (line in lines) {
        if (!line.isBackground && line.text.isNotBlank() && !singerSlotByRawId.containsKey(line.singer)) {
            singerSlotByRawId[line.singer] = singerSlotByRawId.size
        }
    }
    if (singerSlotByRawId.size < 2) {
        return lines
    }

    return lines.map { line ->
        if (line.text.isBlank()) {
            line
        } else {
            val ownSlot = singerSlotByRawId[line.singer]
            val ownAlignment =
                ownSlot?.let(::resolveMultiSingerHorizontalAlignment)
                    ?: LyricsHorizontalAlignment.CENTER
            val updatedBg =
                line.background?.let { bg ->
                    val bgSlot = singerSlotByRawId[bg.singer] ?: ownSlot
                    val bgAlignment =
                        bgSlot?.let(::resolveMultiSingerHorizontalAlignment)
                            ?: ownAlignment
                    if (bg.horizontalAlignment == bgAlignment) bg else bg.copy(horizontalAlignment = bgAlignment)
                }
            if (line.horizontalAlignment == ownAlignment && updatedBg === line.background) {
                line
            } else {
                line.copy(
                    horizontalAlignment = ownAlignment,
                    background = updatedBg,
                )
            }
        }
    }
}

internal fun isInstrumentalNoteOnlyText(text: String): Boolean {
    var hasNote = false
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        when {
            cp == 0x266A ||
                cp == 0x266B ||
                cp == 0x266C ||
                cp == 0x2669 ||
                cp == 0x1F3B5 ||
                cp == 0x1F3B6 -> hasNote = true
            cp == 0xFE0E || cp == 0xFE0F || Character.isWhitespace(cp) -> Unit
            else -> return false
        }
        i += Character.charCount(cp)
    }
    return hasNote
}

private fun isSungLyricLine(line: LyricLine): Boolean = line.text.isNotBlank() && !isInstrumentalNoteOnlyText(line.text)

private fun resolveKnownVocalEndMs(
    line: LyricLine,
    nextStartMs: Long?,
    syncType: SyncType,
): Long? {
    val lineEndExplicit = line.endMs?.takeIf { nextStartMs == null || it < nextStartMs }
    val leadKnownEnd =
        if (syncType == SyncType.WORD) {
            line.words.mapNotNull { it.endMs }.maxOrNull() ?: lineEndExplicit
        } else {
            lineEndExplicit
        }
    val bgKnownEnd =
        line.background?.let { bg ->
            val bgEndExplicit = bg.endMs?.takeIf { nextStartMs == null || it < nextStartMs }
            bg.words.mapNotNull { it.endMs }.maxOrNull() ?: bgEndExplicit
        }
    return listOfNotNull(leadKnownEnd, bgKnownEnd).maxOrNull()
}

private fun detectTrailingInstrumentalBreak(
    rawLines: List<LyricLine>,
    rawIdx: Int,
    nextRawIdx: Int,
    syncType: SyncType,
    runningMaxVocalEndMs: Long,
): LyricsInstrumentalBreak? {
    val line = rawLines[rawIdx]
    val lineStart = line.startMs ?: return null
    val nextStart = rawLines[nextRawIdx].startMs ?: return null
    if (nextStart <= lineStart) return null

    // 1) Explicit blank or note-only marker row between sung lines, still only shown when
    //    the silent interlude itself exceeds MIN_INSTRUMENTAL_GAP_MS (> 5.5s).
    for (midIdx in (rawIdx + 1) until nextRawIdx) {
        val mid = rawLines[midIdx]
        val midStart = mid.startMs ?: continue
        if (!isSungLyricLine(mid) && midStart >= lineStart && midStart < nextStart) {
            val effectiveStart = if (runningMaxVocalEndMs > midStart) runningMaxVocalEndMs else midStart
            if (effectiveStart < nextStart && (nextStart - effectiveStart) > MIN_INSTRUMENTAL_GAP_MS) {
                return LyricsInstrumentalBreak(startMs = effectiveStart, endMs = nextStart)
            }
        }
    }

    // 2) Computed silence gap when the singing stop time (including attached background and any
    //    earlier overlapping vocal) is known and precedes the next line by > MIN_INSTRUMENTAL_GAP_MS.
    val vocalEndMs = resolveKnownVocalEndMs(line, nextStart, syncType) ?: return null
    val effectiveEndMs = maxOf(vocalEndMs, runningMaxVocalEndMs)
    if (effectiveEndMs > lineStart &&
        effectiveEndMs < nextStart &&
        (nextStart - effectiveEndMs) > MIN_INSTRUMENTAL_GAP_MS
    ) {
        return LyricsInstrumentalBreak(startMs = effectiveEndMs, endMs = nextStart)
    }
    return null
}

private val BG_PAREN_MULTI_SPACE = Regex("""\s+""")

internal fun stripBackgroundParenthesesText(raw: String): String =
    BG_PAREN_MULTI_SPACE
        .replace(
            raw.filterNot { it == '(' || it == ')' || it == '（' || it == '）' }.trim(),
            " ",
        ).trim()

private fun stripBackgroundParenthesesForDisplay(line: LyricLine): LyricLine {
    val cleanText = stripBackgroundParenthesesText(line.text)
    val cleanWords =
        line.words.mapNotNull { word ->
            val cleanWord = stripBackgroundParenthesesText(word.text)
            if (cleanWord.isEmpty()) {
                null
            } else {
                val cleanSyllables =
                    word.syllables.mapNotNull { syl ->
                        val cleanSyl = stripBackgroundParenthesesText(syl.text)
                        if (cleanSyl.isEmpty()) null else syl.copy(text = cleanSyl)
                    }
                word.copy(text = cleanWord, syllables = cleanSyllables)
            }
        }
    return line.copy(
        text = cleanText,
        words = cleanWords,
        background = null,
    )
}

private fun buildSingleRenderLine(
    index: Int,
    keySuffix: String,
    line: LyricLine,
    syncType: SyncType,
    fallbackStartMs: Long?,
    fallbackEndMs: Long?,
    defaultLineSweepMs: Long,
    attachedBg: LyricsRenderLine?,
    trailingBreak: LyricsInstrumentalBreak? = null,
): LyricsRenderLine {
    val text = line.text
    val effectiveStart = line.startMs ?: fallbackStartMs
    val resolvedEndMs =
        when {
            line.endMs != null -> line.endMs
            fallbackEndMs != null -> fallbackEndMs
            effectiveStart != null -> effectiveStart + defaultLineSweepMs
            else -> null
        }
    val isWordCapable = syncType == SyncType.WORD
    val segments = ArrayList<LyricsRenderSegment>()
    val wordSpans = ArrayList<LyricsRenderWordSpan>()

    if (isWordCapable && line.words.isNotEmpty() && text.isNotEmpty()) {
        var cursor = 0
        for (wIdx in line.words.indices) {
            val word = line.words[wIdx]
            val wText = word.text
            if (wText.isEmpty()) continue
            val foundWordStart = text.indexOf(wText, startIndex = cursor)
            if (foundWordStart < 0) continue
            val foundWordEnd = (foundWordStart + wText.length).coerceAtMost(text.length)
            cursor = foundWordEnd

            val timedSyls = word.syllables.filter { it.startMs != null && it.text.isNotEmpty() }
            if (timedSyls.isNotEmpty()) {
                var sylCursor = foundWordStart
                for (sIdx in timedSyls.indices) {
                    val syl = timedSyls[sIdx]
                    val sStartMs = syl.startMs ?: continue
                    val sEndMs =
                        syl.endMs ?: timedSyls.getOrNull(sIdx + 1)?.startMs ?: word.endMs ?: resolvedEndMs ?: sStartMs
                    val foundSylStart =
                        text
                            .indexOf(syl.text, startIndex = sylCursor)
                            .takeIf { it in foundWordStart until foundWordEnd }
                            ?: continue
                    val foundSylEnd = (foundSylStart + syl.text.length).coerceAtMost(foundWordEnd)
                    sylCursor = foundSylEnd
                    segments +=
                        LyricsRenderSegment(
                            charStart = foundSylStart,
                            charEnd = foundSylEnd,
                            startMs = sStartMs,
                            endMs = sEndMs,
                            wordIndex = wIdx,
                        )
                }
                val wordMinStart = timedSyls.first().startMs
                val wordMaxEnd = word.endMs ?: timedSyls.last().endMs ?: resolvedEndMs
                wordSpans +=
                    LyricsRenderWordSpan(
                        wordIndex = wIdx,
                        charStart = foundWordStart,
                        charEnd = foundWordEnd,
                        startMs = wordMinStart,
                        endMs = wordMaxEnd,
                    )
            } else {
                val wStartMs = word.startMs
                val wEndMs = word.endMs ?: line.words.getOrNull(wIdx + 1)?.startMs ?: resolvedEndMs ?: wStartMs
                wordSpans +=
                    LyricsRenderWordSpan(
                        wordIndex = wIdx,
                        charStart = foundWordStart,
                        charEnd = foundWordEnd,
                        startMs = wStartMs,
                        endMs = wEndMs,
                    )
                if (wStartMs != null) {
                    segments +=
                        LyricsRenderSegment(
                            charStart = foundWordStart,
                            charEnd = foundWordEnd,
                            startMs = wStartMs,
                            endMs = wEndMs ?: wStartMs,
                            wordIndex = wIdx,
                        )
                }
            }
        }
    }

    return LyricsRenderLine(
        index = index,
        stableKey = "${index}_${effectiveStart ?: -1L}_${text.hashCode()}$keySuffix",
        text = text,
        startMs = effectiveStart,
        endMs = resolvedEndMs,
        isBackground = line.isBackground,
        singer = line.singer,
        isWordSynced = isWordCapable && segments.isNotEmpty(),
        segments = segments,
        wordSpans = wordSpans,
        background = attachedBg,
        trailingBreak = trailingBreak,
    )
}

private fun findNextStartMsAfter(
    lines: List<LyricLine>,
    currentIndex: Int,
): Long? {
    for (j in (currentIndex + 1) until lines.size) {
        val s = lines[j].startMs
        if (s != null && lines[j].text.isNotBlank()) return s
    }
    return null
}

/**
 * Binary search over sorted start times returning the position inside
 * [LyricsPresentationModel.timedIndices] of the latest line whose `startMs <= effectivePositionMs`,
 * or `-1` when empty or before the first timed line.
 */
internal fun findLatestTimedPositionIndex(
    model: LyricsPresentationModel,
    effectivePositionMs: Long,
): Int {
    val timed = model.timedIndices
    if (timed.isEmpty()) return -1

    var lo = 0
    var hi = timed.lastIndex
    var bestPos = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val startMs = model.lines[timed[mid]].startMs ?: 0L
        if (startMs <= effectivePositionMs) {
            bestPos = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return bestPos
}

/**
 * Computes active primary, scroll-focus, and concurrently overlapping lines for [rawPositionMs].
 */
internal fun findActiveLyricsSelection(
    model: LyricsPresentationModel,
    rawPositionMs: Long,
    offsetMs: Long = model.offsetMs,
): LyricsActiveSelection {
    if (model.syncType == SyncType.PLAIN || model.timedIndices.isEmpty()) {
        return LyricsActiveSelection.NONE
    }

    val effPos = (rawPositionMs + offsetMs).coerceAtLeast(0L)
    val latestTimedPos = findLatestTimedPositionIndex(model, effPos)
    if (latestTimedPos < 0) {
        return LyricsActiveSelection.NONE
    }

    val timed = model.timedIndices
    val primaryLineIdx = timed[latestTimedPos]
    val active = LinkedHashSet<Int>(4)
    active += primaryLineIdx

    // Check earlier lines whose intervals overlap effPos, stopping early once prefix maxEnd <= effPos.
    var scanPos = latestTimedPos - 1
    while (scanPos >= 0 && model.maxEndPrefixMs[scanPos] > effPos) {
        val candidateIdx = timed[scanPos]
        val candidate = model.lines[candidateIdx]
        val candStart = candidate.startMs ?: Long.MAX_VALUE
        val candEnd = candidate.endMs
        val isOverlapping = candStart <= effPos && (candEnd == null || effPos < candEnd)
        if (isOverlapping) {
            active += candidateIdx
        }
        scanPos--
    }

    // Prefer keeping focus on a non-background vocal line if multiple overlapping lines are active.
    val focusIndex =
        if (model.lines[primaryLineIdx].isBackground) {
            active.firstOrNull { idx -> !model.lines[idx].isBackground } ?: primaryLineIdx
        } else {
            primaryLineIdx
        }

    return LyricsActiveSelection(
        primaryIndex = primaryLineIdx,
        focusIndex = focusIndex,
        activeIndices = active,
    )
}

/**
 * Returns normalized `[0f, 1f]` progress within `[startMs, endMs]`, safely
 * handling zero-duration or inverted timestamps without division by zero.
 */
internal fun computeSegmentProgress(
    positionMs: Long,
    startMs: Long,
    endMs: Long,
): Float {
    if (positionMs < startMs) return 0f
    if (endMs <= startMs) return 1f
    return ((positionMs - startMs).toFloat() / (endMs - startMs).toFloat()).coerceIn(0f, 1f)
}

/**
 * Computes `[0f, 1f]` normalized upward wave lift factor for an active word,
 * driven by progress within `[startMs, endMs]` and easing smoothly down after [endMs].
 * Returns `0f` immediately when [reducedMotion] is enabled.
 */
internal fun computeWordWaveLiftFraction(
    positionMs: Long,
    startMs: Long,
    endMs: Long,
    tailEaseMs: Long = DEFAULT_WORD_WAVE_TAIL_MS,
    reducedMotion: Boolean = false,
): Float {
    if (reducedMotion || positionMs < startMs) return 0f
    val duration = endMs - startMs
    if (duration <= 0L) return 0f

    if (positionMs <= endMs) {
        val p = ((positionMs - startMs).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        // Smooth wave peaking around 0.55 and holding gentle lift (~0.75) into release edge.
        val phase = sin(p * PI * 0.72).toFloat().coerceIn(0f, 1f)
        return phase
    }

    if (tailEaseMs <= 0L) return 0f
    val elapsedAfter = positionMs - endMs
    if (elapsedAfter >= tailEaseMs) return 0f
    val tailProgress = (elapsedAfter.toFloat() / tailEaseMs.toFloat()).coerceIn(0f, 1f)
    val edgeHeight = sin((PI * 0.72)).toFloat().coerceIn(0f, 1f)
    val easeOut = (1f - tailProgress) * (1f - tailProgress)
    return (edgeHeight * easeOut).coerceIn(0f, 1f)
}

/**
 * Computes smooth alpha, scale, and optional distant blur based on line distance from focus.
 */
internal fun computeLineVisualEmphasis(
    distanceFromFocus: Int,
    isActive: Boolean,
    isBackground: Boolean,
    allowBlur: Boolean,
): LyricsLineVisualEmphasis {
    if (isActive) {
        return if (isBackground) {
            LyricsLineVisualEmphasis(alpha = 0.72f, scale = 0.88f, blurRadiusDp = 0f)
        } else {
            LyricsLineVisualEmphasis(alpha = 1.0f, scale = 1.0f, blurRadiusDp = 0f)
        }
    }

    val absDist = abs(distanceFromFocus).coerceAtLeast(1)
    val baseAlpha =
        when (absDist) {
            1 -> 0.42f
            2 -> 0.26f
            3 -> 0.16f
            else -> 0.10f
        }
    val baseScale =
        when (absDist) {
            1 -> 0.89f
            2 -> 0.86f
            3 -> 0.84f
            else -> 0.82f
        }
    val blurDp =
        if (!allowBlur) {
            0f
        } else {
            when (absDist) {
                0, 1 -> 0f
                2 -> 1.0f
                3 -> 1.7f
                else -> 2.4f
            }
        }

    val finalAlpha = if (isBackground) (baseAlpha * 0.76f) else baseAlpha
    val finalScale = if (isBackground) (baseScale * 0.94f) else baseScale
    return LyricsLineVisualEmphasis(
        alpha = finalAlpha,
        scale = finalScale,
        blurRadiusDp = blurDp,
    )
}

/**
 * Pure scroll state-machine decision preventing fighting with user drags, ignoring
 * no-op line repeats, jumping cleanly on seek, and resuming smoothly after interaction ends.
 */
internal fun decideAutoScrollTarget(
    syncType: SyncType,
    selection: LyricsActiveSelection,
    lastScrolledIndex: Int,
    isUserInteracting: Boolean,
    isUserBrowsing: Boolean,
    isFirstAnchorForTrack: Boolean,
    isSeekJump: Boolean,
    reducedMotion: Boolean,
): LyricsScrollDecision {
    if (syncType == SyncType.PLAIN) return LyricsScrollDecision(LyricsScrollActionKind.NONE)
    if (isUserInteracting || isUserBrowsing) return LyricsScrollDecision(LyricsScrollActionKind.NONE)

    val targetIndex = if (selection.focusIndex >= 0) selection.focusIndex else 0
    if (targetIndex == lastScrolledIndex && !isFirstAnchorForTrack) {
        return LyricsScrollDecision(LyricsScrollActionKind.NONE)
    }

    val kind =
        if (isFirstAnchorForTrack || isSeekJump || reducedMotion) {
            LyricsScrollActionKind.JUMP
        } else {
            LyricsScrollActionKind.ANIMATE
        }
    return LyricsScrollDecision(kind = kind, targetIndex = targetIndex)
}

/**
 * Advances frame-interpolated playback time monotonically between coarse Media3 ticks,
 * detecting seeks and jitter without stuttering backwards.
 */
internal fun stepInterpolatedPlaybackClock(
    polledPosMs: Long,
    previousAnchorPolledMs: Long,
    anchorFrameNs: Long,
    currentFrameNs: Long,
    lastOutputPosMs: Long,
    durationMs: Long,
): LyricsInterpolatedClock {
    val cleanPolled = polledPosMs.coerceAtLeast(0L)
    if (cleanPolled != previousAnchorPolledMs) {
        val elapsedSinceAnchorMs =
            ((currentFrameNs - anchorFrameNs) / 1_000_000L)
                .coerceIn(0L, LYRICS_MAX_INTERPOLATION_LEAD_MS)
        val estimatedAtTick = previousAnchorPolledMs + elapsedSinceAnchorMs
        val delta = cleanPolled - estimatedAtTick
        val jumpedBackwardHard = cleanPolled + LYRICS_PROGRESS_JITTER_TOLERANCE_MS < lastOutputPosMs
        val isSeekJump = jumpedBackwardHard || abs(delta) >= LYRICS_SEEK_JUMP_THRESHOLD_MS
        val effectiveAnchor = if (isSeekJump) cleanPolled else maxOf(cleanPolled, lastOutputPosMs)
        val clamped = if (durationMs > 0L) effectiveAnchor.coerceAtMost(durationMs) else effectiveAnchor
        return LyricsInterpolatedClock(
            positionMs = clamped,
            anchorPolledMs = cleanPolled,
            anchorFrameNs = currentFrameNs,
            isSeekJump = isSeekJump,
        )
    }

    val elapsedMs =
        ((currentFrameNs - anchorFrameNs) / 1_000_000L)
            .coerceIn(0L, LYRICS_MAX_INTERPOLATION_LEAD_MS)
    val advanced = (previousAnchorPolledMs + elapsedMs).coerceAtLeast(lastOutputPosMs)
    val clamped = if (durationMs > 0L) advanced.coerceAtMost(durationMs) else advanced
    return LyricsInterpolatedClock(
        positionMs = clamped,
        anchorPolledMs = previousAnchorPolledMs,
        anchorFrameNs = anchorFrameNs,
        isSeekJump = false,
    )
}

/**
 * Returns whether an attached [background] vocal should currently be opened under its lead line:
 * 250ms before its first word until its end time when word-synced, or synchronized with
 * [isLeadActive] when line-synced.
 */
internal fun isBackgroundVocalDue(
    rawPositionMs: Long,
    offsetMs: Long,
    background: LyricsRenderLine,
    isLeadActive: Boolean,
): Boolean {
    if (!background.isWordSynced) return isLeadActive
    val start = background.startMs ?: return isLeadActive
    val end = maxOf(background.endMs ?: start, start + 1L)
    val effPos = (rawPositionMs + offsetMs).coerceAtLeast(0L)
    val openAt = (start - BACKING_OPEN_LEAD_MS).coerceAtLeast(0L)
    return effPos in openAt until end
}

/**
 * Deterministic `[0f, 1f]` open amount for an attached [background] vocal across pre-roll
 * (~250ms lead-in), ~400ms rise, sustained phrase, and ~450ms ease back down.
 * When [reducedMotion] is enabled, switches instantaneously without intermediate ramps.
 */
internal fun computeBackgroundVocalOpenAmount(
    rawPositionMs: Long,
    offsetMs: Long,
    background: LyricsRenderLine,
    isLeadActive: Boolean,
    reducedMotion: Boolean = false,
): Float {
    if (!background.isWordSynced) {
        return if (isLeadActive) 1f else 0f
    }
    val start = background.startMs ?: return if (isLeadActive) 1f else 0f
    val end = maxOf(background.endMs ?: (start + DEFAULT_LINE_SWEEP_DURATION_MS), start + 1L)
    val effPos = (rawPositionMs + offsetMs).coerceAtLeast(0L)
    val openAt = (start - BACKING_OPEN_LEAD_MS).coerceAtLeast(0L)

    if (reducedMotion) {
        return if (effPos in openAt until end) 1f else 0f
    }
    if (effPos < openAt) return 0f

    val openDuration = BACKING_OPEN_ANIM_MS.toFloat()
    val activePeak = ((effPos - openAt).toFloat() / openDuration).coerceIn(0f, 1f)
    if (effPos < end) {
        return activePeak
    }

    val endPeak = ((end - openAt).toFloat() / openDuration).coerceIn(0f, 1f)
    val closeElapsed = effPos - end
    if (closeElapsed >= BACKING_CLOSE_ANIM_MS.toLong()) return 0f
    val closeFraction = (closeElapsed.toFloat() / BACKING_CLOSE_ANIM_MS.toFloat()).coerceIn(0f, 1f)
    return (endPeak * (1f - closeFraction)).coerceIn(0f, 1f)
}

/**
 * Returns the close delay before collapsing an attached background vocal. Adjacent lines
 * already scrolled behind [focusIndex] wait for the handover scroll to settle so shrinking
 * a row above focus does not pull the active target up mid-scroll.
 */
internal fun computeBackgroundCloseDelayMs(
    lineIndex: Int,
    focusIndex: Int,
    reducedMotion: Boolean = false,
): Int {
    if (reducedMotion || focusIndex < 0) return 0
    return if (lineIndex < focusIndex && (focusIndex - lineIndex) <= 2) {
        BACKING_CLOSE_HANDOVER_DELAY_MS
    } else {
        0
    }
}

/**
 * Maps an attached background line's open progress (`0f..1f`) into centered layout-phase
 * height fraction and GPU-only transform values (`alpha`, `scale`, `translationYDp`).
 */
internal fun computeBackgroundVocalVisualStyle(
    openAmount: Float,
    reducedMotion: Boolean = false,
): LyricsBackgroundVisualStyle {
    val clampedOpen = openAmount.coerceIn(0f, 1f)
    if (reducedMotion) {
        val visible = clampedOpen > 0f
        return LyricsBackgroundVisualStyle(
            heightFraction = if (visible) 1f else 0f,
            alpha = if (visible) BACKING_ACTIVE_ALPHA else 0f,
            scale = 1f,
            translationYDp = 0f,
        )
    }
    return LyricsBackgroundVisualStyle(
        heightFraction = clampedOpen,
        alpha = (clampedOpen * BACKING_FADE_LEAD).coerceIn(0f, 1f) * BACKING_ACTIVE_ALPHA,
        scale = BACKING_REST_SCALE + (1f - BACKING_REST_SCALE) * clampedOpen,
        translationYDp = BACKING_RISE_DP * (1f - clampedOpen),
    )
}

/**
 * Computes the vertical scroll delta needed to center a combined `(lead + background)` item
 * of height [itemSizePx] around ~1/3 from the top of the lyrics viewport without pushing the
 * top edge above the top fade guard.
 */
internal fun computeFocusScrollDeltaPx(
    viewportHeightPx: Int,
    beforeContentPaddingPx: Int,
    itemOffsetPx: Int,
    itemSizePx: Int,
): Float {
    if (viewportHeightPx <= 0 || itemSizePx <= 0) return 0f
    val focusCenterY = viewportHeightPx / 3f
    val currentTopY = beforeContentPaddingPx + itemOffsetPx
    val currentCenterY = currentTopY + itemSizePx * 0.5f
    val rawDelta = currentCenterY - focusCenterY
    val targetTopY = currentTopY - rawDelta
    val minTopY = maxOf(0f, beforeContentPaddingPx * 0.25f)
    return if (targetTopY < minTopY) {
        currentTopY - minTopY
    } else {
        rawDelta
    }
}

/**
 * Returns whether the opening instrumental 3-dot indicator should currently be displayed
 * (position precedes the first timed sung lyric line of a track with an intro gap).
 */
internal fun isIntroDotsDue(
    rawPositionMs: Long,
    offsetMs: Long,
    introGapEndMs: Long?,
): Boolean {
    val endMs = introGapEndMs ?: return false
    if (endMs < MIN_INTRO_GAP_MS) return false
    val effPos = (rawPositionMs + offsetMs).coerceAtLeast(0L)
    return effPos < endMs
}

/**
 * Normalized `[0f, 1f]` fill progress across `[0L, introGapEndMs]`.
 */
internal fun computeIntroDotsProgress(
    rawPositionMs: Long,
    offsetMs: Long,
    introGapEndMs: Long,
): Float {
    if (introGapEndMs <= 0L) return 1f
    val effPos = (rawPositionMs + offsetMs).coerceAtLeast(0L)
    return (effPos.toFloat() / introGapEndMs.toFloat()).coerceIn(0f, 1f)
}

/**
 * Returns how lit (`0f..1f`) an individual intro dot (`dotIndex` in `0..2`) is at [overallProgress].
 */
internal fun computeIntroDotLitFraction(
    overallProgress: Float,
    dotIndex: Int,
    totalDots: Int = 3,
): Float {
    if (totalDots <= 0) return 0f
    return (overallProgress.coerceIn(0f, 1f) * totalDots.toFloat() - dotIndex.toFloat()).coerceIn(0f, 1f)
}

/**
 * Returns whether a mid-song instrumental break (`♪`) should currently pop open.
 */
internal fun isInstrumentalBreakDue(
    rawPositionMs: Long,
    offsetMs: Long,
    trailingBreak: LyricsInstrumentalBreak,
): Boolean {
    val effPos = (rawPositionMs + offsetMs).coerceAtLeast(0L)
    return effPos in trailingBreak.startMs until trailingBreak.endMs
}

/**
 * Deterministic `[0f, 1f]` open amount for a mid-song instrumental break (`♪`), matching the
 * background-vocal pop-in (`400ms`) and collapse (`450ms`) cadence.
 */
internal fun computeInstrumentalBreakOpenAmount(
    rawPositionMs: Long,
    offsetMs: Long,
    trailingBreak: LyricsInstrumentalBreak,
    reducedMotion: Boolean = false,
): Float {
    val effPos = (rawPositionMs + offsetMs).coerceAtLeast(0L)
    if (reducedMotion) {
        return if (effPos in trailingBreak.startMs until trailingBreak.endMs) 1f else 0f
    }
    if (effPos < trailingBreak.startMs) return 0f

    val openDuration = BACKING_OPEN_ANIM_MS.toFloat()
    val activePeak = ((effPos - trailingBreak.startMs).toFloat() / openDuration).coerceIn(0f, 1f)
    if (effPos < trailingBreak.endMs) return activePeak

    val endPeak = ((trailingBreak.endMs - trailingBreak.startMs).toFloat() / openDuration).coerceIn(0f, 1f)
    val closeElapsed = effPos - trailingBreak.endMs
    if (closeElapsed >= BACKING_CLOSE_ANIM_MS.toLong()) return 0f
    val closeFraction = (closeElapsed.toFloat() / BACKING_CLOSE_ANIM_MS.toFloat()).coerceIn(0f, 1f)
    return (endPeak * (1f - closeFraction)).coerceIn(0f, 1f)
}
