package com.greenbugx.ansimuz.ui.components

import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricSyllable
import com.greenbugx.ansimuz.lyrics.LyricWord
import com.greenbugx.ansimuz.lyrics.LyricsProviderId
import com.greenbugx.ansimuz.lyrics.LyricsResult
import com.greenbugx.ansimuz.lyrics.LyricsUiState
import com.greenbugx.ansimuz.lyrics.SyncType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsSyncMathTest {
    private fun resultOf(
        syncType: SyncType,
        lines: List<LyricLine>,
    ): LyricsResult =
        LyricsResult(
            source = "LRCLIB",
            providerId = LyricsProviderId.LRCLIB,
            attribution = LyricsProviderId.LRCLIB.attribution,
            syncType = syncType,
            lines = lines,
            title = "Track",
            artist = "Artist",
        )

    @Test
    fun emptyLyricsReturnsNoneAndNoAutoScroll() {
        val model = buildLyricsPresentationModel(resultOf(SyncType.LINE, emptyList()))
        assertEquals(0, model.lines.size)
        assertEquals(0, model.timedIndices.size)

        val selection = findActiveLyricsSelection(model, rawPositionMs = 5_000L)
        assertEquals(-1, selection.primaryIndex)
        assertEquals(-1, selection.focusIndex)
        assertTrue(selection.activeIndices.isEmpty())

        val scroll =
            decideAutoScrollTarget(
                syncType = SyncType.LINE,
                selection = selection,
                lastScrolledIndex = -1,
                isUserInteracting = false,
                isUserBrowsing = false,
                isFirstAnchorForTrack = false,
                isSeekJump = false,
                reducedMotion = false,
            )
        assertEquals(LyricsScrollActionKind.ANIMATE, scroll.kind)
        assertEquals(0, scroll.targetIndex)
    }

    @Test
    fun singleLineHandlesBeforeDuringAndAfterPosition() {
        val model =
            buildLyricsPresentationModel(
                resultOf(
                    SyncType.LINE,
                    listOf(LyricLine(text = "Only line", startMs = 4_000L, endMs = 8_000L)),
                ),
            )

        val before = findActiveLyricsSelection(model, rawPositionMs = 2_500L)
        assertEquals(-1, before.primaryIndex)
        assertTrue(before.activeIndices.isEmpty())

        val during = findActiveLyricsSelection(model, rawPositionMs = 5_000L)
        assertEquals(0, during.primaryIndex)
        assertEquals(setOf(0), during.activeIndices)

        val after = findActiveLyricsSelection(model, rawPositionMs = 25_000L)
        assertEquals(0, after.primaryIndex)
        assertEquals(setOf(0), after.activeIndices)
    }

    @Test
    fun overlappingMainAndBackgroundVocalsAreBothActiveAndFocusPrefersMain() {
        val model =
            buildLyricsPresentationModel(
                resultOf(
                    SyncType.WORD,
                    listOf(
                        LyricLine(text = "I will follow the river", startMs = 10_000L, endMs = 15_000L),
                        LyricLine(
                            text = "(follow home)",
                            startMs = 12_000L,
                            endMs = 14_500L,
                            isBackground = true,
                        ),
                        LyricLine(text = "Until the dawn", startMs = 16_000L, endMs = 19_000L),
                    ),
                ),
            )

        // At 13_000ms both line 0 (main) and line 1 (background) are active; focus prefers non-bg line 0.
        val duringOverlap = findActiveLyricsSelection(model, rawPositionMs = 13_000L)
        assertEquals(1, duringOverlap.primaryIndex)
        assertEquals(0, duringOverlap.focusIndex)
        assertEquals(setOf(0, 1), duringOverlap.activeIndices)

        // Seeking backwards from 17_000ms -> 11_000ms drops directly back to line 0.
        val forward = findActiveLyricsSelection(model, rawPositionMs = 17_000L)
        assertEquals(2, forward.primaryIndex)
        assertEquals(setOf(2), forward.activeIndices)

        val seekBack = findActiveLyricsSelection(model, rawPositionMs = 11_000L)
        assertEquals(0, seekBack.primaryIndex)
        assertEquals(setOf(0), seekBack.activeIndices)
    }

    @Test
    fun offsetShiftsEffectivePositionForActiveLookup() {
        val model =
            buildLyricsPresentationModel(
                resultOf(
                    SyncType.LINE,
                    listOf(
                        LyricLine(text = "Line 1", startMs = 1_000L, endMs = 5_000L),
                        LyricLine(text = "Line 2", startMs = 5_000L, endMs = 9_000L),
                    ),
                ),
                offsetMs = 500L,
            )

        val withoutOffset = findActiveLyricsSelection(model, rawPositionMs = 4_600L, offsetMs = 0L)
        assertEquals(0, withoutOffset.primaryIndex)

        val withOffset = findActiveLyricsSelection(model, rawPositionMs = 4_600L)
        assertEquals(1, withOffset.primaryIndex)
    }

    @Test
    fun segmentProgressAndWaveLiftHandleZeroDurationWordsSyllablesAndReducedMotion() {
        // Zero-length word: start == end (must never divide by zero or return NaN)
        assertEquals(0f, computeSegmentProgress(positionMs = 999L, startMs = 1_000L, endMs = 1_000L), 0.0001f)
        assertEquals(1f, computeSegmentProgress(positionMs = 1_000L, startMs = 1_000L, endMs = 1_000L), 0.0001f)
        assertEquals(1f, computeSegmentProgress(positionMs = 1_500L, startMs = 1_000L, endMs = 1_000L), 0.0001f)
        assertEquals(0f, computeWordWaveLiftFraction(positionMs = 1_000L, startMs = 1_000L, endMs = 1_000L), 0.0001f)

        // Normal word progression & post-end wave ease-down
        assertEquals(0.5f, computeSegmentProgress(positionMs = 1_500L, startMs = 1_000L, endMs = 2_000L), 0.0001f)
        val midLift =
            computeWordWaveLiftFraction(positionMs = 1_500L, startMs = 1_000L, endMs = 2_000L, tailEaseMs = 160L)
        val tailMidLift =
            computeWordWaveLiftFraction(positionMs = 2_080L, startMs = 1_000L, endMs = 2_000L, tailEaseMs = 160L)
        val tailDoneLift =
            computeWordWaveLiftFraction(positionMs = 2_200L, startMs = 1_000L, endMs = 2_000L, tailEaseMs = 160L)
        assertTrue(midLift > 0.7f)
        assertTrue(tailMidLift > 0f && tailMidLift < midLift)
        assertEquals(0f, tailDoneLift, 0.0001f)

        // Reduced motion skips wave lift immediately
        assertEquals(
            0f,
            computeWordWaveLiftFraction(positionMs = 1_500L, startMs = 1_000L, endMs = 2_000L, reducedMotion = true),
            0.0001f,
        )

        // Syllable times preferred over parent word span when syllables present
        val sylModel =
            buildLyricsPresentationModel(
                resultOf(
                    SyncType.WORD,
                    listOf(
                        LyricLine(
                            text = "runnin'",
                            startMs = 10_000L,
                            endMs = 11_000L,
                            words =
                                listOf(
                                    LyricWord(
                                        text = "runnin'",
                                        startMs = 10_000L,
                                        endMs = 11_000L,
                                        syllables =
                                            listOf(
                                                LyricSyllable("run", 10_000L, 10_400L),
                                                LyricSyllable("nin'", 10_400L, 11_000L),
                                            ),
                                    ),
                                ),
                        ),
                    ),
                ),
            )
        val line = sylModel.lines.single()
        assertEquals(2, line.segments.size)
        assertEquals(0, line.segments[0].charStart)
        assertEquals(3, line.segments[0].charEnd)
        assertEquals(10_400L, line.segments[0].endMs)
        assertEquals(3, line.segments[1].charStart)
        assertEquals(7, line.segments[1].charEnd)
    }

    @Test
    fun scrollDecisionRespectsPlainLyricsUserBrowsingAndSeekJumps() {
        val sel = LyricsActiveSelection(primaryIndex = 4, focusIndex = 4, activeIndices = setOf(4))

        // Plain lyrics never auto-scroll
        assertEquals(
            LyricsScrollActionKind.NONE,
            decideAutoScrollTarget(
                syncType = SyncType.PLAIN,
                selection = sel,
                lastScrolledIndex = -1,
                isUserInteracting = false,
                isUserBrowsing = false,
                isFirstAnchorForTrack = true,
                isSeekJump = false,
                reducedMotion = false,
            ).kind,
        )

        // Active line unchanged -> no scroll churn
        assertEquals(
            LyricsScrollActionKind.NONE,
            decideAutoScrollTarget(
                syncType = SyncType.WORD,
                selection = sel,
                lastScrolledIndex = 4,
                isUserInteracting = false,
                isUserBrowsing = false,
                isFirstAnchorForTrack = false,
                isSeekJump = false,
                reducedMotion = false,
            ).kind,
        )

        // User browsing suppresses auto-scroll even when active line changed
        assertEquals(
            LyricsScrollActionKind.NONE,
            decideAutoScrollTarget(
                syncType = SyncType.WORD,
                selection = sel,
                lastScrolledIndex = 2,
                isUserInteracting = false,
                isUserBrowsing = true,
                isFirstAnchorForTrack = false,
                isSeekJump = false,
                reducedMotion = false,
            ).kind,
        )

        // Seek jump jumps directly without animating through intermediate lines
        val seekDecision =
            decideAutoScrollTarget(
                syncType = SyncType.LINE,
                selection = sel,
                lastScrolledIndex = 1,
                isUserInteracting = false,
                isUserBrowsing = false,
                isFirstAnchorForTrack = false,
                isSeekJump = true,
                reducedMotion = false,
            )
        assertEquals(LyricsScrollActionKind.JUMP, seekDecision.kind)
        assertEquals(4, seekDecision.targetIndex)

        // Normal progression animates smoothly
        val animDecision =
            decideAutoScrollTarget(
                syncType = SyncType.WORD,
                selection = sel,
                lastScrolledIndex = 3,
                isUserInteracting = false,
                isUserBrowsing = false,
                isFirstAnchorForTrack = false,
                isSeekJump = false,
                reducedMotion = false,
            )
        assertEquals(LyricsScrollActionKind.ANIMATE, animDecision.kind)
        assertEquals(4, animDecision.targetIndex)
    }

    @Test
    fun clockInterpolationSmoothsCoarseTicksDetectsSeeksAndGatingWorksForBlur() {
        val anchorFrame = 1_000_000_000L
        // +250ms forward frame tick with unchanged polled value (10_000ms) -> smoothly interpolates to 10_250ms
        val interpolated =
            stepInterpolatedPlaybackClock(
                polledPosMs = 10_000L,
                previousAnchorPolledMs = 10_000L,
                anchorFrameNs = anchorFrame,
                currentFrameNs = anchorFrame + 250_000_000L,
                lastOutputPosMs = 10_000L,
                durationMs = 180_000L,
            )
        assertEquals(10_250L, interpolated.positionMs)
        assertFalse(interpolated.isSeekJump)

        // Backward seek jump -> jumps immediately and flags seek
        val seekedBack =
            stepInterpolatedPlaybackClock(
                polledPosMs = 4_000L,
                previousAnchorPolledMs = 10_000L,
                anchorFrameNs = anchorFrame,
                currentFrameNs = anchorFrame + 500_000_000L,
                lastOutputPosMs = 10_250L,
                durationMs = 180_000L,
            )
        assertEquals(4_000L, seekedBack.positionMs)
        assertTrue(seekedBack.isSeekJump)

        // Emphasis: active background line is dimmer/smaller, distant blur only applied when allowBlur=true & dist>=2
        val activeMain =
            computeLineVisualEmphasis(distanceFromFocus = 0, isActive = true, isBackground = false, allowBlur = true)
        val activeBg =
            computeLineVisualEmphasis(distanceFromFocus = 0, isActive = true, isBackground = true, allowBlur = true)
        val distantAllowed =
            computeLineVisualEmphasis(distanceFromFocus = 3, isActive = false, isBackground = false, allowBlur = true)
        val distantDisallowed =
            computeLineVisualEmphasis(distanceFromFocus = 3, isActive = false, isBackground = false, allowBlur = false)
        assertEquals(1.0f, activeMain.alpha, 0.001f)
        assertEquals(0f, activeMain.blurRadiusDp, 0.001f)
        assertTrue(activeBg.alpha < activeMain.alpha && activeBg.scale < activeMain.scale)
        assertTrue(distantAllowed.blurRadiusDp > 0f)
        assertEquals(0f, distantDisallowed.blurRadiusDp, 0.001f)
    }

    @Test
    fun headerStatusHidesMatchFoundAfterDelayWhileKeepingLoadingAndNotFound() {
        val searchState =
            resolveLyricsHeaderStatusDisplay(
                uiState = LyricsUiState.Loading("k1"),
                hasTrack = true,
                showLoadingPhase = false,
                hideMatchFound = false,
            )
        assertTrue(searchState.visible)
        assertEquals("Searching lyrics…", searchState.text)

        val loadingState =
            resolveLyricsHeaderStatusDisplay(
                uiState = LyricsUiState.Loading("k1"),
                hasTrack = true,
                showLoadingPhase = true,
                hideMatchFound = false,
            )
        assertTrue(loadingState.visible)
        assertEquals("Loading lyrics…", loadingState.text)

        val foundInitial =
            resolveLyricsHeaderStatusDisplay(
                uiState =
                    LyricsUiState.Found(
                        trackKey = "k1",
                        lyrics = resultOf(SyncType.WORD, emptyList()).copy(source = "LyricsPlus"),
                    ),
                hasTrack = true,
                showLoadingPhase = false,
                hideMatchFound = false,
            )
        assertTrue(foundInitial.visible)
        assertEquals("Match found · LyricsPlus", foundInitial.text)

        val foundAfterDelay =
            resolveLyricsHeaderStatusDisplay(
                uiState =
                    LyricsUiState.Found(
                        trackKey = "k1",
                        lyrics = resultOf(SyncType.WORD, emptyList()).copy(source = "LyricsPlus"),
                    ),
                hasTrack = true,
                showLoadingPhase = false,
                hideMatchFound = true,
            )
        assertFalse(foundAfterDelay.visible)
        assertEquals("Match found · LyricsPlus", foundAfterDelay.text)

        val notFoundState =
            resolveLyricsHeaderStatusDisplay(
                uiState = LyricsUiState.NotFound("k1", isOffline = false),
                hasTrack = true,
                showLoadingPhase = false,
                hideMatchFound = true,
            )
        assertTrue(notFoundState.visible)
        assertEquals("No lyrics found for this song", notFoundState.text)

        val offlineState =
            resolveLyricsHeaderStatusDisplay(
                uiState = LyricsUiState.NotFound("k1", isOffline = true),
                hasTrack = true,
                showLoadingPhase = false,
                hideMatchFound = true,
            )
        assertTrue(offlineState.visible)
        assertEquals("Lyrics unavailable offline", offlineState.text)
    }

    @Test
    fun attachedBackgroundBuildsStrippedRenderModelAndHandlesOutlastingNextLead() {
        val result =
            resultOf(
                SyncType.WORD,
                listOf(
                    LyricLine(
                        text = "I wait for you",
                        startMs = 10_000L,
                        endMs = 13_000L,
                        words =
                            listOf(
                                LyricWord("I", 10_000L, 10_500L),
                                LyricWord("wait", 10_500L, 11_500L),
                                LyricWord("for", 11_500L, 12_200L),
                                LyricWord("you", 12_200L, 13_000L),
                            ),
                        background =
                            LyricLine(
                                text = "(waiting here)",
                                startMs = 12_000L,
                                endMs = 16_000L,
                                words =
                                    listOf(
                                        LyricWord("(waiting", 12_000L, 14_000L),
                                        LyricWord("here)", 14_000L, 16_000L),
                                    ),
                                isBackground = true,
                            ),
                    ),
                    LyricLine(
                        text = "Next lead line",
                        startMs = 14_500L,
                        endMs = 18_000L,
                        words =
                            listOf(
                                LyricWord("Next", 14_500L, 15_500L),
                                LyricWord("lead", 15_500L, 16_500L),
                                LyricWord("line", 16_500L, 18_000L),
                            ),
                    ),
                ),
            )

        val model = buildLyricsPresentationModel(result)
        // Attached background never becomes its own list row.
        assertEquals(2, model.lines.size)
        val firstBg = model.lines[0].background
        assertTrue(firstBg != null)
        val bg = firstBg!!
        assertEquals("waiting here", bg.text)
        assertTrue(bg.isWordSynced)
        assertEquals(2, bg.segments.size)
        assertEquals(0, bg.segments[0].charStart)
        assertEquals(7, bg.segments[0].charEnd) // "waiting"
        assertEquals(8, bg.segments[1].charStart)
        assertEquals(12, bg.segments[1].charEnd) // "here"

        // Before lead-in (250ms before 12_000 = 11_750): closed
        assertFalse(isBackgroundVocalDue(11_700L, 0L, bg, isLeadActive = true))
        assertEquals(0f, computeBackgroundVocalOpenAmount(11_700L, 0L, bg, isLeadActive = true), 0.001f)

        // At 11_950 (200ms into 400ms open ramp): opening half-way
        assertTrue(isBackgroundVocalDue(11_950L, 0L, bg, isLeadActive = true))
        assertEquals(0.5f, computeBackgroundVocalOpenAmount(11_950L, 0L, bg, isLeadActive = true), 0.001f)

        // Background outlasts its own lead AND overlaps Next lead line at 15_500ms:
        // Next line takes focus (focusIndex = 1), while row 0 background remains open & sweeping!
        val selAt15500 = findActiveLyricsSelection(model, rawPositionMs = 15_500L)
        assertEquals(1, selAt15500.focusIndex)
        assertEquals(setOf(1), selAt15500.activeIndices)
        assertTrue(isBackgroundVocalDue(15_500L, 0L, bg, isLeadActive = false))
        assertEquals(1f, computeBackgroundVocalOpenAmount(15_500L, 0L, bg, isLeadActive = false), 0.001f)

        // After background ends (16_000ms), eases back over 450ms -> half at 16_225, zero by 16_500
        assertFalse(isBackgroundVocalDue(16_225L, 0L, bg, isLeadActive = false))
        assertEquals(0.5f, computeBackgroundVocalOpenAmount(16_225L, 0L, bg, isLeadActive = false), 0.001f)
        assertEquals(0f, computeBackgroundVocalOpenAmount(16_500L, 0L, bg, isLeadActive = false), 0.001f)

        // Reduced motion skips ramps and opens instantaneously with 0 rise and 1f scale
        assertEquals(
            1f,
            computeBackgroundVocalOpenAmount(11_800L, 0L, bg, isLeadActive = false, reducedMotion = true),
            0.001f,
        )
        val reducedActive = computeBackgroundVocalVisualStyle(openAmount = 1f, reducedMotion = true)
        assertEquals(1f, reducedActive.heightFraction, 0.001f)
        assertEquals(BACKING_ACTIVE_ALPHA, reducedActive.alpha, 0.001f)
        assertEquals(1f, reducedActive.scale, 0.001f)
        assertEquals(0f, reducedActive.translationYDp, 0.001f)
        val reducedClosed = computeBackgroundVocalVisualStyle(openAmount = 0f, reducedMotion = true)
        assertEquals(0f, reducedClosed.heightFraction, 0.001f)
        assertEquals(0f, reducedClosed.alpha, 0.001f)

        // Pop-up visual style: collapsed at 0 height & 0 alpha before due; full active style when open
        val closedStyle = computeBackgroundVocalVisualStyle(openAmount = 0f, reducedMotion = false)
        assertEquals(0f, closedStyle.heightFraction, 0.001f)
        assertEquals(0f, closedStyle.alpha, 0.001f)
        assertEquals(0.94f, closedStyle.scale, 0.001f)
        assertEquals(6f, closedStyle.translationYDp, 0.001f)

        val midOpenStyle = computeBackgroundVocalVisualStyle(openAmount = 0.5f, reducedMotion = false)
        assertEquals(0.5f, midOpenStyle.heightFraction, 0.001f)
        assertTrue(midOpenStyle.alpha > BACKING_ACTIVE_ALPHA * 0.5f)
        assertEquals(0.97f, midOpenStyle.scale, 0.001f)
        assertEquals(3f, midOpenStyle.translationYDp, 0.001f)

        // Rows behind focus wait for scroll handover settle before collapsing; focus/far jumps close immediately
        assertEquals(BACKING_CLOSE_HANDOVER_DELAY_MS, computeBackgroundCloseDelayMs(lineIndex = 0, focusIndex = 1))
        assertEquals(0, computeBackgroundCloseDelayMs(lineIndex = 1, focusIndex = 1))
        assertEquals(0, computeBackgroundCloseDelayMs(lineIndex = 0, focusIndex = 5))
        assertEquals(0, computeBackgroundCloseDelayMs(lineIndex = 0, focusIndex = 1, reducedMotion = true))

        // Line-synced background opens and closes together with its lead
        val lineSyncResult =
            resultOf(
                SyncType.LINE,
                listOf(
                    LyricLine(
                        text = "Lead phrase",
                        startMs = 5_000L,
                        endMs = 8_000L,
                        background = LyricLine(text = "（おー）", startMs = 5_000L, endMs = 8_000L, isBackground = true),
                    ),
                ),
            )
        val lineBg = buildLyricsPresentationModel(lineSyncResult).lines.single().background!!
        assertEquals("おー", lineBg.text)
        assertFalse(lineBg.isWordSynced)
        assertEquals(0f, computeBackgroundVocalOpenAmount(4_900L, 0L, lineBg, isLeadActive = false), 0.001f)
        assertEquals(1f, computeBackgroundVocalOpenAmount(5_500L, 0L, lineBg, isLeadActive = true), 0.001f)
    }

    @Test
    fun scrollDeltaCentersCombinedLeadAndBackgroundPairAtOneThirdViewportWithoutTopClipping() {
        // Viewport 900px (1/3 = 300px), top padding 288px, item at offset 120 with combined height 140px:
        // top = 408px, center = 478px -> delta = +178px puts center right at 300px (top = 230px >= minTop 72px)
        val delta =
            computeFocusScrollDeltaPx(
                viewportHeightPx = 900,
                beforeContentPaddingPx = 288,
                itemOffsetPx = 120,
                itemSizePx = 140,
            )
        assertEquals(178f, delta, 0.01f)

        // Very tall multi-row item (height = 700px) shouldn't push top above top guard (25% of padding = 72px)
        val clampedDelta =
            computeFocusScrollDeltaPx(
                viewportHeightPx = 900,
                beforeContentPaddingPx = 288,
                itemOffsetPx = 120,
                itemSizePx = 700,
            )
        // currentTop = 408, minTop = 72 -> max delta = 408 - 72 = 336 instead of 408 + 350 - 300 = 458
        assertEquals(336f, clampedDelta, 0.01f)
    }

    @Test
    fun introDotsProgressUntilFirstLyricAndMidSongInstrumentalNotePopsAndCollapses() {
        // Song with 15s intro + 6s break + 2s short break (must NOT show ♪) + 6.5s explicit `♪` break
        val model =
            buildLyricsPresentationModel(
                resultOf(
                    SyncType.WORD,
                    listOf(
                        LyricLine(
                            text = "First verse",
                            startMs = 15_000L,
                            endMs = 18_000L,
                            words =
                                listOf(
                                    LyricWord("First", 15_000L, 16_500L),
                                    LyricWord("verse", 16_500L, 18_000L),
                                ),
                        ),
                        LyricLine(
                            text = "Second verse",
                            startMs = 24_000L,
                            endMs = 27_000L,
                            words =
                                listOf(
                                    LyricWord("Second", 24_000L, 25_500L),
                                    LyricWord("verse", 25_500L, 27_000L),
                                ),
                        ),
                        // Short 2s explicit break between Second verse (27_000) and Quick bridge (29_500) -> no `♪`
                        LyricLine(text = "♪", startMs = 27_500L, endMs = 29_500L),
                        LyricLine(
                            text = "Quick bridge",
                            startMs = 29_500L,
                            endMs = 31_000L,
                            words =
                                listOf(
                                    LyricWord("Quick", 29_500L, 30_200L),
                                    LyricWord("bridge", 30_200L, 31_000L),
                                ),
                        ),
                        // Long >5.5s explicit break (6.5s) -> shows `♪`
                        LyricLine(text = "♪", startMs = 31_500L, endMs = 38_000L),
                        LyricLine(
                            text = "Final verse",
                            startMs = 38_000L,
                            endMs = 41_000L,
                            words =
                                listOf(
                                    LyricWord("Final", 38_000L, 39_500L),
                                    LyricWord("verse", 39_500L, 41_000L),
                                ),
                        ),
                    ),
                ),
            )

        // Note-only `♪` placeholder rows never remain as permanent static list rows
        assertEquals(4, model.lines.size)
        assertEquals(15_000L, model.introGapEndMs)

        // Intro dots active and progressing gradually across [0, 15_000ms] until First verse arrives
        assertTrue(isIntroDotsDue(0L, 0L, model.introGapEndMs))
        assertTrue(isIntroDotsDue(7_500L, 0L, model.introGapEndMs))
        assertFalse(isIntroDotsDue(15_000L, 0L, model.introGapEndMs))

        val pStart = computeIntroDotsProgress(0L, 0L, 15_000L)
        assertEquals(0f, computeIntroDotLitFraction(pStart, dotIndex = 0), 0.001f)

        val pHalf = computeIntroDotsProgress(7_500L, 0L, 15_000L)
        assertEquals(0.5f, pHalf, 0.001f)
        assertEquals(1f, computeIntroDotLitFraction(pHalf, dotIndex = 0), 0.001f)
        assertEquals(0.5f, computeIntroDotLitFraction(pHalf, dotIndex = 1), 0.001f)
        assertEquals(0f, computeIntroDotLitFraction(pHalf, dotIndex = 2), 0.001f)

        val pLate = computeIntroDotsProgress(12_500L, 0L, 15_000L)
        assertEquals(1f, computeIntroDotLitFraction(pLate, dotIndex = 0), 0.001f)
        assertEquals(1f, computeIntroDotLitFraction(pLate, dotIndex = 1), 0.001f)
        assertEquals(0.5f, computeIntroDotLitFraction(pLate, dotIndex = 2), 0.001f)

        // Mid-song instrumental break after First verse (18_000..24_000, 6s) pops in and collapses after end
        val break1 = model.lines[0].trailingBreak!!
        assertEquals(18_000L, break1.startMs)
        assertEquals(24_000L, break1.endMs)
        assertFalse(isInstrumentalBreakDue(17_900L, 0L, break1))
        assertEquals(0f, computeInstrumentalBreakOpenAmount(17_900L, 0L, break1), 0.001f)
        assertTrue(isInstrumentalBreakDue(20_000L, 0L, break1))
        assertEquals(1f, computeInstrumentalBreakOpenAmount(20_000L, 0L, break1), 0.001f)
        assertFalse(isInstrumentalBreakDue(24_100L, 0L, break1))
        val collapsing = computeInstrumentalBreakOpenAmount(24_225L, 0L, break1)
        assertTrue(collapsing in 0.45f..0.55f)
        assertEquals(0f, computeInstrumentalBreakOpenAmount(24_500L, 0L, break1), 0.001f)

        // Short 2s pause after Second verse must NOT trigger `♪`
        assertEquals(null, model.lines[1].trailingBreak)

        // Long 6.5s explicit `♪` marker between Quick bridge and Final verse
        val break2 = model.lines[2].trailingBreak!!
        assertEquals(31_500L, break2.startMs)
        assertEquals(38_000L, break2.endMs)
        assertTrue(isInstrumentalBreakDue(33_000L, 0L, break2))

        // Background outlasting lead prevents premature `♪` (shortens apparent 10.5s lead gap to 4s <= 5.5s -> no `♪`)
        val withBgShortAfter =
            buildLyricsPresentationModel(
                resultOf(
                    SyncType.WORD,
                    listOf(
                        LyricLine(
                            text = "Lead ends",
                            startMs = 1_000L,
                            endMs = 3_000L,
                            words = listOf(LyricWord("Lead", 1_000L, 2_000L), LyricWord("ends", 2_000L, 3_000L)),
                            background =
                                LyricLine(
                                    text = "(echo holds)",
                                    startMs = 2_500L,
                                    endMs = 8_000L,
                                    words =
                                        listOf(
                                            LyricWord("(echo", 2_500L, 4_500L),
                                            LyricWord("holds)", 4_500L, 8_000L),
                                        ),
                                    isBackground = true,
                                ),
                        ),
                        LyricLine(
                            text = "Next line",
                            startMs = 12_000L,
                            endMs = 14_000L,
                            words = listOf(LyricWord("Next", 12_000L, 13_000L), LyricWord("line", 13_000L, 14_000L)),
                        ),
                    ),
                ),
            )
        // Remaining gap after background finishes is 4_000ms (< 5_500ms) -> no `♪`
        assertEquals(null, withBgShortAfter.lines[0].trailingBreak)

        // When gap AFTER background is > 5.5s (14_000 - 7_000 = 7s), break starts at 7_000L (after background ends)
        val withBgLongAfter =
            buildLyricsPresentationModel(
                resultOf(
                    SyncType.WORD,
                    listOf(
                        LyricLine(
                            text = "Lead ends",
                            startMs = 1_000L,
                            endMs = 3_000L,
                            words = listOf(LyricWord("Lead", 1_000L, 2_000L), LyricWord("ends", 2_000L, 3_000L)),
                            background =
                                LyricLine(
                                    text = "(echo holds)",
                                    startMs = 2_500L,
                                    endMs = 7_000L,
                                    words =
                                        listOf(
                                            LyricWord("(echo", 2_500L, 4_500L),
                                            LyricWord("holds)", 4_500L, 7_000L),
                                        ),
                                    isBackground = true,
                                ),
                        ),
                        LyricLine(
                            text = "Next line",
                            startMs = 14_000L,
                            endMs = 16_000L,
                            words = listOf(LyricWord("Next", 14_000L, 15_000L), LyricWord("line", 15_000L, 16_000L)),
                        ),
                    ),
                ),
            )
        assertEquals(7_000L, withBgLongAfter.lines[0].trailingBreak?.startMs)
        assertEquals(14_000L, withBgLongAfter.lines[0].trailingBreak?.endMs)
    }

    @Test
    fun singleSingerAndSoloWithBackingChoirRemainCentered() {
        val soloModel =
            buildLyricsPresentationModel(
                resultOf(
                    SyncType.LINE,
                    listOf(
                        LyricLine(text = "Line one", startMs = 1_000L, endMs = 3_000L, singer = 0),
                        LyricLine(
                            text = "Line two",
                            startMs = 3_000L,
                            endMs = 5_000L,
                            singer = 0,
                            background =
                                LyricLine(
                                    text = "(ooh)",
                                    startMs = 3_500L,
                                    endMs = 5_000L,
                                    isBackground = true,
                                    singer = 1,
                                ),
                        ),
                        LyricLine(
                            text = "(standalone choir)",
                            startMs = 5_000L,
                            endMs = 7_000L,
                            isBackground = true,
                            singer = 1,
                        ),
                    ),
                ),
            )

        assertTrue(soloModel.lines.all { it.horizontalAlignment == LyricsHorizontalAlignment.CENTER })
        assertEquals(
            LyricsHorizontalAlignment.CENTER,
            soloModel.lines[1].background?.horizontalAlignment,
        )
    }

    @Test
    fun multiSingerAlignmentCyclesLeftRightCenterAndPreservesBackgroundSingers() {
        val duetAndBeyond =
            buildLyricsPresentationModel(
                resultOf(
                    SyncType.LINE,
                    listOf(
                        LyricLine(
                            text = "Singer A opens",
                            startMs = 1_000L,
                            endMs = 3_000L,
                            singer = 10, // 1st distinct lead -> slot 0 -> LEFT
                            background =
                                LyricLine(
                                    text = "(A echo)",
                                    startMs = 2_000L,
                                    endMs = 3_000L,
                                    isBackground = true,
                                    singer = 10,
                                ),
                        ),
                        LyricLine(
                            text = "Singer B replies",
                            startMs = 3_000L,
                            endMs = 5_000L,
                            singer = 20, // 2nd distinct lead -> slot 1 -> RIGHT
                            background =
                                LyricLine(
                                    text = "(A answers B)",
                                    startMs = 4_000L,
                                    endMs = 5_000L,
                                    isBackground = true,
                                    singer = 10, // Cross-singer bg owned by Singer A -> LEFT
                                ),
                        ),
                        LyricLine(
                            text = "Singer C enters",
                            startMs = 5_000L,
                            endMs = 7_000L,
                            singer = 30, // 3rd distinct lead -> slot 2 -> CENTER
                        ),
                        LyricLine(
                            text = "Singer D wraps to left",
                            startMs = 7_000L,
                            endMs = 9_000L,
                            singer = 40, // 4th distinct lead -> slot 3 -> LEFT
                            background =
                                LyricLine(
                                    text = "(unknown choir)",
                                    startMs = 8_000L,
                                    endMs = 9_000L,
                                    isBackground = true,
                                    singer = 999, // Unknown bg agent falls back to parent lead -> LEFT
                                ),
                        ),
                        LyricLine(
                            text = "Singer E wraps to right",
                            startMs = 9_000L,
                            endMs = 11_000L,
                            singer = 50, // 5th distinct lead -> slot 4 -> RIGHT
                        ),
                        LyricLine(
                            text = "Singer F wraps to center",
                            startMs = 11_000L,
                            endMs = 13_000L,
                            singer = 60, // 6th distinct lead -> slot 5 -> CENTER
                        ),
                    ),
                ),
            )

        assertEquals(LyricsHorizontalAlignment.LEFT, duetAndBeyond.lines[0].horizontalAlignment)
        assertEquals(LyricsHorizontalAlignment.LEFT, duetAndBeyond.lines[0].background?.horizontalAlignment)

        assertEquals(LyricsHorizontalAlignment.RIGHT, duetAndBeyond.lines[1].horizontalAlignment)
        assertEquals(LyricsHorizontalAlignment.LEFT, duetAndBeyond.lines[1].background?.horizontalAlignment)

        assertEquals(LyricsHorizontalAlignment.CENTER, duetAndBeyond.lines[2].horizontalAlignment)

        assertEquals(LyricsHorizontalAlignment.LEFT, duetAndBeyond.lines[3].horizontalAlignment)
        assertEquals(LyricsHorizontalAlignment.LEFT, duetAndBeyond.lines[3].background?.horizontalAlignment)

        assertEquals(LyricsHorizontalAlignment.RIGHT, duetAndBeyond.lines[4].horizontalAlignment)
        assertEquals(LyricsHorizontalAlignment.CENTER, duetAndBeyond.lines[5].horizontalAlignment)
    }
}
