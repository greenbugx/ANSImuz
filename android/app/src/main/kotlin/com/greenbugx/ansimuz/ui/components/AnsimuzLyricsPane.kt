package com.greenbugx.ansimuz.ui.components

import android.app.ActivityManager
import android.content.Context
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.greenbugx.ansimuz.lyrics.LyricLine
import com.greenbugx.ansimuz.lyrics.LyricSyllable
import com.greenbugx.ansimuz.lyrics.LyricWord
import com.greenbugx.ansimuz.lyrics.LyricsProviderId
import com.greenbugx.ansimuz.lyrics.LyricsRepository
import com.greenbugx.ansimuz.lyrics.LyricsResult
import com.greenbugx.ansimuz.lyrics.LyricsTextNormalizer
import com.greenbugx.ansimuz.lyrics.LyricsTrack
import com.greenbugx.ansimuz.lyrics.LyricsUiState
import com.greenbugx.ansimuz.lyrics.SyncType
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.AnsimuzTheme
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion
import com.greenbugx.ansimuz.ui.theme.shimmerSweep
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun rememberMatchedLyricsUiState(
    repository: LyricsRepository?,
    currentTrack: LyricsTrack?,
    shouldLoad: Boolean,
    previewUiStateOverride: LyricsUiState? = null,
): Pair<LyricsUiState, Boolean> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val isLifecycleStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    val currentTrackKey =
        remember(currentTrack) {
            currentTrack?.let(LyricsTextNormalizer::buildCanonicalTrackKey)
        }

    LaunchedEffect(repository, currentTrack, shouldLoad, isLifecycleStarted) {
        if (repository == null || currentTrack == null || !shouldLoad || !isLifecycleStarted) {
            return@LaunchedEffect
        }
        repository.loadLyrics(currentTrack)
    }

    val rawRepoState by collectPanelLyricsState(
        repository = repository,
        isActive = shouldLoad,
        previewUiStateOverride = previewUiStateOverride,
    )

    val matchedUiState =
        remember(currentTrackKey, rawRepoState, shouldLoad) {
            when {
                currentTrackKey == null -> LyricsUiState.Idle
                rawRepoState is LyricsUiState.Loading &&
                    (rawRepoState as LyricsUiState.Loading).trackKey == currentTrackKey ->
                    rawRepoState
                rawRepoState is LyricsUiState.Found &&
                    (rawRepoState as LyricsUiState.Found).trackKey == currentTrackKey ->
                    rawRepoState
                rawRepoState is LyricsUiState.NotFound &&
                    (rawRepoState as LyricsUiState.NotFound).trackKey == currentTrackKey ->
                    rawRepoState
                shouldLoad -> LyricsUiState.Loading(currentTrackKey)
                else -> LyricsUiState.Idle
            }
        }
    return matchedUiState to isLifecycleStarted
}

internal const val LYRICS_LOADING_PHASE_DELAY_MS: Long = 900L
internal const val LYRICS_MATCH_FOUND_DISPLAY_MS: Long = 2_500L

internal data class LyricsHeaderStatusDisplay(
    val visible: Boolean,
    val text: String,
)

internal fun resolveLyricsHeaderStatusDisplay(
    uiState: LyricsUiState,
    hasTrack: Boolean,
    showLoadingPhase: Boolean,
    hideMatchFound: Boolean,
): LyricsHeaderStatusDisplay =
    when {
        !hasTrack -> LyricsHeaderStatusDisplay(visible = true, text = "No track playing")
        uiState is LyricsUiState.Idle -> LyricsHeaderStatusDisplay(visible = true, text = "Tap to view")
        uiState is LyricsUiState.Loading ->
            LyricsHeaderStatusDisplay(
                visible = true,
                text = if (showLoadingPhase) "Loading lyrics…" else "Searching lyrics…",
            )
        uiState is LyricsUiState.Found ->
            LyricsHeaderStatusDisplay(
                visible = !hideMatchFound,
                text = "Match found · ${uiState.lyrics.source}",
            )
        uiState is LyricsUiState.NotFound && uiState.isOffline ->
            LyricsHeaderStatusDisplay(
                visible = true,
                text = "Lyrics unavailable offline",
            )
        uiState is LyricsUiState.NotFound ->
            LyricsHeaderStatusDisplay(
                visible = true,
                text = "No lyrics found for this song",
            )
        else -> LyricsHeaderStatusDisplay(visible = true, text = "Tap to view")
    }

@Composable
internal fun rememberCollapsedLyricsHeaderStatus(
    uiState: LyricsUiState,
    hasTrack: Boolean,
): LyricsHeaderStatusDisplay {
    var showLoadingPhase by remember(uiState) { mutableStateOf(false) }
    var hideMatchFound by remember(uiState) { mutableStateOf(false) }
    LaunchedEffect(uiState) {
        when (uiState) {
            is LyricsUiState.Loading -> {
                showLoadingPhase = false
                hideMatchFound = false
                delay(LYRICS_LOADING_PHASE_DELAY_MS)
                showLoadingPhase = true
            }
            is LyricsUiState.Found -> {
                showLoadingPhase = false
                hideMatchFound = false
                delay(LYRICS_MATCH_FOUND_DISPLAY_MS)
                hideMatchFound = true
            }
            else -> {
                showLoadingPhase = false
                hideMatchFound = false
            }
        }
    }
    return resolveLyricsHeaderStatusDisplay(
        uiState = uiState,
        hasTrack = hasTrack,
        showLoadingPhase = showLoadingPhase,
        hideMatchFound = hideMatchFound,
    )
}

/**
 * Self-contained lyrics pane rendered inside the expandable Lyrics card of
 * `FullPlayerScreen`. Defers playback progress reads to draw and graphics-layer
 * phases so playing songs do not recompose the list every frame.
 */
@Composable
internal fun AnsimuzLyricsPanelContent(
    uiState: LyricsUiState,
    isPaneVisible: Boolean,
    isLifecycleStarted: Boolean,
    isPlaying: Boolean,
    durationMs: Long,
    positionProvider: () -> Long,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colorScheme = MaterialTheme.colorScheme
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current

    val allowDistantBlur =
        remember(context, reducedMotion) {
            canApplyDistantLyricsBlur(context, reducedMotion)
        }

    val transitionSpec =
        if (reducedMotion) {
            tween<Float>(durationMillis = 0)
        } else {
            AnsimuzMotion.standardTween()
        }

    Crossfade(
        targetState = uiState,
        animationSpec = transitionSpec,
        label = "lyrics_ui_state_crossfade",
        modifier = modifier.fillMaxSize(),
    ) { state ->
        when (state) {
            is LyricsUiState.Idle,
            is LyricsUiState.Loading,
            ->
                LyricsLoadingPlaceholder(
                    colorScheme = colorScheme,
                    isAnimated = isPaneVisible && isLifecycleStarted && !reducedMotion,
                )

            is LyricsUiState.NotFound ->
                LyricsStatusMessage(
                    isOffline = state.isOffline,
                    colorScheme = colorScheme,
                )

            is LyricsUiState.Found ->
                LyricsLoadedViewport(
                    trackKey = state.trackKey,
                    lyrics = state.lyrics,
                    isPaneVisible = isPaneVisible,
                    isLifecycleStarted = isLifecycleStarted,
                    isPlaying = isPlaying,
                    durationMs = durationMs,
                    positionProvider = positionProvider,
                    onSeekTo = onSeekTo,
                    allowDistantBlur = allowDistantBlur,
                    reducedMotion = reducedMotion,
                    colorScheme = colorScheme,
                    density = density,
                    haptics = haptics,
                )
        }
    }
}

@Composable
private fun LyricsLoadingPlaceholder(
    colorScheme: ColorScheme,
    isAnimated: Boolean,
) {
    val progressState =
        if (isAnimated) {
            rememberInfiniteTransition(label = "lyrics_shimmer").animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = 1100, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                label = "lyrics_shimmer_progress",
            )
        } else {
            null
        }
    val isDark = colorScheme.surface.luminance() < 0.5f
    val baseColor =
        remember(colorScheme.onSurface, colorScheme.surface, isDark) {
            if (isDark) {
                colorScheme.onSurface.copy(alpha = 0.11f)
            } else {
                Color(0xFFE2E2E6)
            }
        }
    val shineColor =
        remember(isDark) {
            if (isDark) {
                Color.White.copy(alpha = 0.22f)
            } else {
                Color.White.copy(alpha = 0.68f)
            }
        }
    val shimmerModifier =
        if (progressState != null) {
            Modifier.shimmerSweep(
                progressProvider = { progressState.value },
                baseColor = baseColor,
                shineColor = shineColor,
            )
        } else {
            Modifier.background(baseColor)
        }
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = 32.dp)
                .fadingVerticalEdges(topEdge = 56.dp, bottomEdge = 56.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PlaceholderBar(widthFraction = 0.56f, height = 20.dp, shimmerModifier = shimmerModifier, alpha = 0.45f)
        Spacer(Modifier.height(26.dp))
        PlaceholderBar(widthFraction = 0.78f, height = 24.dp, shimmerModifier = shimmerModifier, alpha = 0.90f)
        Spacer(Modifier.height(10.dp))
        PlaceholderBar(widthFraction = 0.52f, height = 24.dp, shimmerModifier = shimmerModifier, alpha = 0.85f)
        Spacer(Modifier.height(26.dp))
        PlaceholderBar(widthFraction = 0.68f, height = 20.dp, shimmerModifier = shimmerModifier, alpha = 0.50f)
        Spacer(Modifier.height(24.dp))
        PlaceholderBar(widthFraction = 0.44f, height = 18.dp, shimmerModifier = shimmerModifier, alpha = 0.30f)
    }
}

@Composable
private fun PlaceholderBar(
    widthFraction: Float,
    height: Dp,
    shimmerModifier: Modifier,
    alpha: Float,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth(widthFraction)
                .height(height)
                .graphicsLayer { this.alpha = alpha }
                .clip(RoundedCornerShape(10.dp))
                .then(shimmerModifier),
    )
}

@Composable
private fun LyricsStatusMessage(
    isOffline: Boolean,
    colorScheme: ColorScheme,
) {
    val titleColor =
        remember(colorScheme.onSurface, colorScheme.surface) {
            ensureAccessibleTextColor(colorScheme.onSurface, colorScheme.surface, minRatio = 4.5)
        }
    val subtitleColor =
        remember(colorScheme.onSurfaceVariant, colorScheme.surface) {
            ensureAccessibleTextColor(colorScheme.onSurfaceVariant, colorScheme.surface, minRatio = 4.5)
        }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = 32.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = com.greenbugx.ansimuz.ui.components.AnsimuzIcons.MusicNote,
                contentDescription = null,
                tint = subtitleColor.copy(alpha = 0.65f),
                modifier = Modifier.size(34.dp),
            )
            Text(
                text = if (isOffline) "Lyrics unavailable offline" else "No lyrics found",
                style = MaterialTheme.typography.titleMedium,
                color = titleColor,
                textAlign = TextAlign.Center,
            )
            Text(
                text =
                    if (isOffline) {
                        "Connect to the internet to load lyrics for this track."
                    } else {
                        "No lyrics found for this song."
                    },
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun LyricsLoadedViewport(
    trackKey: String,
    lyrics: LyricsResult,
    isPaneVisible: Boolean,
    isLifecycleStarted: Boolean,
    isPlaying: Boolean,
    durationMs: Long,
    positionProvider: () -> Long,
    onSeekTo: (Long) -> Unit,
    allowDistantBlur: Boolean,
    reducedMotion: Boolean,
    colorScheme: ColorScheme,
    density: Density,
    haptics: HapticFeedback,
) {
    val model =
        remember(trackKey, lyrics) {
            buildLyricsPresentationModel(lyrics)
        }

    // Separate LazyListState per track so track change resets scroll to (0, 0) immediately.
    val listState = remember(trackKey) { LazyListState() }

    // Interpolated position held in a snapshot MutableLongState read ONLY in Draw/GraphicsLayer
    // and inside derivedStateOf (whose result changes only when the active line index changes).
    val interpolatedPosState: MutableLongState =
        remember(trackKey) {
            mutableLongStateOf(positionProvider().coerceAtLeast(0L))
        }

    var seekJumpSeq by remember(trackKey) { mutableIntStateOf(0) }

    // Frame clock runs ONLY when song is playing, lifecycle is STARTED, pane is visible, and synced.
    val runFrameInterpolator = isPlaying && isPaneVisible && isLifecycleStarted && model.syncType != SyncType.PLAIN
    LaunchedEffect(runFrameInterpolator, trackKey, durationMs, positionProvider) {
        val initialPos = positionProvider().coerceAtLeast(0L)
        if (interpolatedPosState.longValue > initialPos + LYRICS_PROGRESS_JITTER_TOLERANCE_MS ||
            kotlin.math.abs(initialPos - interpolatedPosState.longValue) >= LYRICS_SEEK_JUMP_THRESHOLD_MS
        ) {
            seekJumpSeq++
        }
        interpolatedPosState.longValue = initialPos

        if (!runFrameInterpolator) return@LaunchedEffect

        var clock =
            LyricsInterpolatedClock(
                positionMs = initialPos,
                anchorPolledMs = initialPos,
                anchorFrameNs = withFrameNanos { it },
                isSeekJump = false,
            )
        while (isActive) {
            withFrameNanos { frameNs ->
                val polled = positionProvider()
                clock =
                    stepInterpolatedPlaybackClock(
                        polledPosMs = polled,
                        previousAnchorPolledMs = clock.anchorPolledMs,
                        anchorFrameNs = clock.anchorFrameNs,
                        currentFrameNs = frameNs,
                        lastOutputPosMs = clock.positionMs,
                        durationMs = durationMs,
                    )
                interpolatedPosState.longValue = clock.positionMs
                if (clock.isSeekJump) {
                    seekJumpSeq++
                }
            }
        }
    }

    // When paused/stopped/idle (no frame loop), keep position synced on discrete seeks cleanly.
    LaunchedEffect(runFrameInterpolator, isPaneVisible, isLifecycleStarted, trackKey, positionProvider) {
        if (runFrameInterpolator || !isPaneVisible || !isLifecycleStarted) return@LaunchedEffect
        snapshotFlow { positionProvider().coerceAtLeast(0L) }.collect { pos ->
            val delta = kotlin.math.abs(pos - interpolatedPosState.longValue)
            if (delta >= LYRICS_SEEK_JUMP_THRESHOLD_MS || pos < interpolatedPosState.longValue) {
                seekJumpSeq++
            }
            interpolatedPosState.longValue = pos
        }
    }

    val activeSelection by remember(model) {
        derivedStateOf {
            findActiveLyricsSelection(model, interpolatedPosState.longValue)
        }
    }

    var isUserInteracting by remember(trackKey) { mutableStateOf(false) }
    var isUserBrowsing by remember(trackKey) { mutableStateOf(false) }
    var resumeTriggerSeq by remember(trackKey) { mutableIntStateOf(0) }
    var lastScrolledTarget by remember(trackKey) { mutableIntStateOf(-1) }
    var isFirstAnchor by remember(trackKey) { mutableStateOf(true) }
    var handledSeekSeq by remember(trackKey) { mutableIntStateOf(seekJumpSeq) }

    // Observe only genuine pointer drag interactions so programmatic scroll animations are never mistaken for user input.
    LaunchedEffect(listState, model.syncType, isPaneVisible, trackKey) {
        if (model.syncType == SyncType.PLAIN || !isPaneVisible) return@LaunchedEffect
        var resumeTimerJob: Job? = null
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    isUserInteracting = true
                    isUserBrowsing = true
                    resumeTimerJob?.cancel()
                    resumeTimerJob = null
                }

                is DragInteraction.Stop,
                is DragInteraction.Cancel,
                -> {
                    isUserInteracting = false
                    resumeTimerJob?.cancel()
                    resumeTimerJob =
                        launch {
                            delay(LYRICS_USER_RESUME_DELAY_MS)
                            isUserBrowsing = false
                            resumeTriggerSeq++
                        }
                }
            }
        }
    }

    // Drive auto-scrolling only on line changes, seek jumps, or 1.5s resume after user drag ends.
    LaunchedEffect(
        model.syncType,
        activeSelection,
        isUserInteracting,
        isUserBrowsing,
        isPaneVisible,
        isLifecycleStarted,
        resumeTriggerSeq,
        seekJumpSeq,
        reducedMotion,
        trackKey,
    ) {
        if (!isPaneVisible || !isLifecycleStarted) return@LaunchedEffect
        val didSeek = seekJumpSeq != handledSeekSeq
        if (didSeek) handledSeekSeq = seekJumpSeq

        val decision =
            decideAutoScrollTarget(
                syncType = model.syncType,
                selection = activeSelection,
                lastScrolledIndex = lastScrolledTarget,
                isUserInteracting = isUserInteracting,
                isUserBrowsing = isUserBrowsing,
                isFirstAnchorForTrack = isFirstAnchor,
                isSeekJump = didSeek,
                reducedMotion = reducedMotion,
            )

        when (decision.kind) {
            LyricsScrollActionKind.NONE -> Unit
            LyricsScrollActionKind.JUMP -> {
                if (decision.targetIndex in model.lines.indices) {
                    listState.scrollToItem(decision.targetIndex, 0)
                    withFrameNanos { }
                    val layoutInfo = listState.layoutInfo
                    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == decision.targetIndex }
                    if (item != null) {
                        val delta =
                            computeFocusScrollDeltaPx(
                                viewportHeightPx = layoutInfo.viewportSize.height,
                                beforeContentPaddingPx = layoutInfo.beforeContentPadding,
                                itemOffsetPx = item.offset,
                                itemSizePx = item.size,
                            )
                        if (kotlin.math.abs(delta) >= 1f) {
                            listState.scroll { scrollBy(delta) }
                        }
                    }
                    lastScrolledTarget = decision.targetIndex
                    isFirstAnchor = false
                }
            }

            LyricsScrollActionKind.ANIMATE -> {
                if (decision.targetIndex in model.lines.indices) {
                    smoothScrollToFocusIndex(
                        listState = listState,
                        targetIndex = decision.targetIndex,
                    )
                    lastScrolledTarget = decision.targetIndex
                    isFirstAnchor = false
                }
            }
        }
    }

    val typography = MaterialTheme.typography
    val primaryStyles =
        remember(typography) {
            AlignedLyricTextStyles.fromBase(
                typography.headlineSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 23.sp,
                    lineHeight = 32.sp,
                    letterSpacing = (-0.2).sp,
                    textAlign = TextAlign.Center,
                    textDirection = TextDirection.Content,
                ),
            )
        }
    val backgroundStyles =
        remember(typography) {
            AlignedLyricTextStyles.fromBase(
                typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                    lineHeight = 23.sp,
                    letterSpacing = (-0.1).sp,
                    textAlign = TextAlign.Center,
                    textDirection = TextDirection.Content,
                ),
            )
        }
    val plainStyles =
        remember(typography) {
            AlignedLyricTextStyles.fromBase(
                typography.titleMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 18.sp,
                    lineHeight = 28.sp,
                    letterSpacing = 0.sp,
                    textAlign = TextAlign.Center,
                    textDirection = TextDirection.Content,
                ),
            )
        }

    val brightAccentColor =
        remember(colorScheme.primary, colorScheme.surface) {
            ensureAccessibleTextColor(
                foreground = colorScheme.primary,
                background = colorScheme.surface,
                minRatio = 4.5,
            )
        }
    val activeDimColor =
        remember(colorScheme.onSurface, colorScheme.surface) {
            val base = colorScheme.onSurface.copy(alpha = 0.56f)
            val blended =
                Color(
                    ColorUtils.blendARGB(
                        colorScheme.surface.toArgb(),
                        base.copy(alpha = 1f).toArgb(),
                        0.58f,
                    ),
                )
            ensureAccessibleTextColor(
                foreground = blended,
                background = colorScheme.surface,
                minRatio = 4.5,
            )
        }
    val inactiveBaseColor =
        remember(colorScheme.onSurface, colorScheme.surface) {
            ensureAccessibleTextColor(
                foreground = colorScheme.onSurface,
                background = colorScheme.surface,
                minRatio = 4.5,
            )
        }
    val plainTextColor =
        remember(colorScheme.onSurface, colorScheme.surface) {
            val blended =
                Color(
                    ColorUtils.blendARGB(
                        colorScheme.surface.toArgb(),
                        colorScheme.onSurface.toArgb(),
                        0.88f,
                    ),
                )
            ensureAccessibleTextColor(
                foreground = blended,
                background = colorScheme.surface,
                minRatio = 4.5,
            )
        }
    val attributionColor =
        remember(colorScheme.onSurfaceVariant, colorScheme.surface) {
            ensureAccessibleTextColor(
                foreground = colorScheme.onSurfaceVariant,
                background = colorScheme.surface,
                minRatio = 4.5,
            )
        }

    val textMeasurer = rememberTextMeasurer(cacheSize = 24)
    val posProviderForDraw: () -> Long =
        remember(interpolatedPosState) {
            { interpolatedPosState.longValue }
        }

    val containerSize = LocalWindowInfo.current.containerSize
    val paneApproxHeightDp =
        with(density) {
            val windowH = if (containerSize.height > 0) containerSize.height.toDp() else 720.dp
            (windowH - 300.dp).coerceAtLeast(220.dp)
        }
    val topFocusPad =
        if (model.syncType == SyncType.PLAIN) {
            24.dp
        } else {
            (paneApproxHeightDp * 0.32f).coerceAtLeast(72.dp)
        }
    val bottomFocusPad =
        if (model.syncType == SyncType.PLAIN) {
            28.dp
        } else {
            (paneApproxHeightDp * 0.62f).coerceAtLeast(160.dp)
        }

    Column(
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            state = listState,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .fadingVerticalEdges(topEdge = 52.dp, bottomEdge = 64.dp),
            contentPadding =
                PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = topFocusPad,
                    bottom = bottomFocusPad,
                ),
            verticalArrangement =
                Arrangement.spacedBy(
                    if (model.syncType == SyncType.PLAIN) 12.dp else 18.dp,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            itemsIndexed(
                items = model.lines,
                key = { _, item -> item.stableKey },
                contentType = { _, item ->
                    when {
                        model.syncType == SyncType.PLAIN -> CONTENT_TYPE_PLAIN
                        item.text.isBlank() -> CONTENT_TYPE_SPACER
                        item.background != null -> CONTENT_TYPE_SYNCED_MAIN_WITH_BG
                        item.isBackground -> CONTENT_TYPE_SYNCED_BG
                        else -> CONTENT_TYPE_SYNCED_MAIN
                    }
                },
            ) { index, line ->
                if (line.text.isBlank()) {
                    Spacer(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(10.dp),
                    )
                } else if (model.syncType == SyncType.PLAIN) {
                    PlainLyricLineItem(
                        line = line,
                        textStyle = plainStyles.forAlignment(line.horizontalAlignment),
                        bgTextStyle =
                            backgroundStyles.forAlignment(
                                line.background?.horizontalAlignment ?: line.horizontalAlignment,
                            ),
                        textColor = plainTextColor,
                    )
                } else {
                    val isActive = index in activeSelection.activeIndices
                    val focusIndex = if (activeSelection.focusIndex >= 0) activeSelection.focusIndex else 0
                    val distance = kotlin.math.abs(index - focusIndex)
                    val lineStartMs = line.startMs
                    val leadStyle =
                        if (line.isBackground) {
                            backgroundStyles.forAlignment(line.horizontalAlignment)
                        } else {
                            primaryStyles.forAlignment(line.horizontalAlignment)
                        }
                    val attachedBgStyle =
                        backgroundStyles.forAlignment(
                            line.background?.horizontalAlignment ?: line.horizontalAlignment,
                        )
                    SyncedLyricLineItem(
                        line = line,
                        syncType = model.syncType,
                        offsetMs = model.offsetMs,
                        introGapEndMs = if (index == 0) model.introGapEndMs else null,
                        isActive = isActive,
                        distanceFromFocus = distance,
                        closeDelayMs =
                            computeBackgroundCloseDelayMs(
                                lineIndex = index,
                                focusIndex = focusIndex,
                                reducedMotion = reducedMotion,
                            ),
                        allowDistantBlur = allowDistantBlur,
                        reducedMotion = reducedMotion,
                        textStyle = leadStyle,
                        attachedBgTextStyle = attachedBgStyle,
                        brightColor = brightAccentColor,
                        activeDimColor = activeDimColor,
                        inactiveColor = inactiveBaseColor,
                        textMeasurer = textMeasurer,
                        density = density,
                        positionProvider = posProviderForDraw,
                        onClick =
                            if (lineStartMs != null) {
                                {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val seekMs = lineStartMs - model.offsetMs
                                    onSeekTo(seekMs.coerceAtLeast(0L))
                                }
                            } else {
                                null
                            },
                    )
                }
            }
        }

        if (model.attribution.isNotBlank()) {
            Text(
                text = model.attribution,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        textDirection = TextDirection.Content,
                    ),
                color = attributionColor.copy(alpha = 0.72f),
                textAlign = TextAlign.Center,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun PlainLyricLineItem(
    line: LyricsRenderLine,
    textStyle: TextStyle,
    bgTextStyle: TextStyle,
    textColor: Color,
) {
    val bg = line.background
    if (bg == null) {
        BasicText(
            text = line.text,
            style = textStyle,
            color = ColorProducer { textColor },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .duetLanePadding(line.horizontalAlignment)
                    .padding(vertical = 2.dp),
        )
    } else {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "${line.text}. Background: ${bg.text}"
                    },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(
                text = line.text,
                style = textStyle,
                color = ColorProducer { textColor },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .duetLanePadding(line.horizontalAlignment),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                text = bg.text,
                style = bgTextStyle,
                color = ColorProducer { textColor.copy(alpha = 0.72f) },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .duetLanePadding(bg.horizontalAlignment),
            )
        }
    }
}

@Composable
private fun SyncedLyricLineItem(
    line: LyricsRenderLine,
    syncType: SyncType,
    offsetMs: Long,
    introGapEndMs: Long?,
    isActive: Boolean,
    distanceFromFocus: Int,
    closeDelayMs: Int,
    allowDistantBlur: Boolean,
    reducedMotion: Boolean,
    textStyle: TextStyle,
    attachedBgTextStyle: TextStyle,
    brightColor: Color,
    activeDimColor: Color,
    inactiveColor: Color,
    textMeasurer: TextMeasurer,
    density: Density,
    positionProvider: () -> Long,
    onClick: (() -> Unit)?,
) {
    val emphasis =
        computeLineVisualEmphasis(
            distanceFromFocus = distanceFromFocus,
            isActive = isActive,
            isBackground = line.isBackground,
            allowBlur = allowDistantBlur,
        )

    val animSpec =
        if (reducedMotion) {
            snap<Float>()
        } else {
            AnsimuzMotion.standardTween()
        }
    val animatedAlphaState =
        animateFloatAsState(
            targetValue = emphasis.alpha,
            animationSpec = animSpec,
            label = "lyric_line_alpha",
        )
    val animatedScaleState =
        animateFloatAsState(
            targetValue = emphasis.scale,
            animationSpec = animSpec,
            label = "lyric_line_scale",
        )

    val introDue =
        if (introGapEndMs != null) {
            remember(introGapEndMs, offsetMs, positionProvider) {
                derivedStateOf {
                    isIntroDotsDue(
                        rawPositionMs = positionProvider(),
                        offsetMs = offsetMs,
                        introGapEndMs = introGapEndMs,
                    )
                }
            }.value
        } else {
            false
        }

    val introOpenState =
        if (introGapEndMs != null) {
            val introSpec =
                remember(reducedMotion, introDue) {
                    when {
                        reducedMotion -> snap<Float>()
                        introDue ->
                            tween<Float>(
                                durationMillis = BACKING_OPEN_ANIM_MS,
                                easing = AnsimuzMotion.EmphasizedEasing,
                            )
                        else ->
                            tween<Float>(
                                durationMillis = BACKING_CLOSE_ANIM_MS,
                                easing = FastOutSlowInEasing,
                            )
                    }
                }
            animateFloatAsState(
                targetValue = if (introDue) 1f else 0f,
                animationSpec = introSpec,
                label = "lyric_intro_dots_open",
            )
        } else {
            null
        }

    val attachedBg = line.background
    val bgDue =
        if (attachedBg != null) {
            remember(attachedBg, isActive, offsetMs, positionProvider) {
                derivedStateOf {
                    isBackgroundVocalDue(
                        rawPositionMs = positionProvider(),
                        offsetMs = offsetMs,
                        background = attachedBg,
                        isLeadActive = isActive,
                    )
                }
            }.value
        } else {
            false
        }

    val bgOpenState =
        if (attachedBg != null) {
            val bgOpenSpec =
                remember(reducedMotion, bgDue, closeDelayMs) {
                    when {
                        reducedMotion -> snap<Float>()
                        bgDue ->
                            tween<Float>(
                                durationMillis = BACKING_OPEN_ANIM_MS,
                                easing = AnsimuzMotion.EmphasizedEasing,
                            )
                        else ->
                            tween<Float>(
                                durationMillis = BACKING_CLOSE_ANIM_MS,
                                delayMillis = closeDelayMs,
                                easing = FastOutSlowInEasing,
                            )
                    }
                }
            animateFloatAsState(
                targetValue = if (bgDue) 1f else 0f,
                animationSpec = bgOpenSpec,
                label = "lyric_bg_open",
            )
        } else {
            null
        }

    val bgSweepActive =
        if (attachedBg != null && bgOpenState != null) {
            remember(attachedBg, bgDue, bgOpenState) {
                derivedStateOf { bgDue || bgOpenState.value > 0.005f }
            }.value
        } else {
            false
        }

    val trailingBreak = line.trailingBreak
    val breakDue =
        if (trailingBreak != null) {
            remember(trailingBreak, offsetMs, positionProvider) {
                derivedStateOf {
                    isInstrumentalBreakDue(
                        rawPositionMs = positionProvider(),
                        offsetMs = offsetMs,
                        trailingBreak = trailingBreak,
                    )
                }
            }.value
        } else {
            false
        }

    val breakOpenState =
        if (trailingBreak != null) {
            val breakSpec =
                remember(reducedMotion, breakDue, closeDelayMs) {
                    when {
                        reducedMotion -> snap<Float>()
                        breakDue ->
                            tween<Float>(
                                durationMillis = BACKING_OPEN_ANIM_MS,
                                easing = AnsimuzMotion.EmphasizedEasing,
                            )
                        else ->
                            tween<Float>(
                                durationMillis = BACKING_CLOSE_ANIM_MS,
                                delayMillis = closeDelayMs,
                                easing = FastOutSlowInEasing,
                            )
                    }
                }
            animateFloatAsState(
                targetValue = if (breakDue) 1f else 0f,
                animationSpec = breakSpec,
                label = "lyric_mid_instrumental_open",
            )
        } else {
            null
        }

    val interactionSource = remember { MutableInteractionSource() }
    val lineColorProducer =
        remember(isActive, activeDimColor, inactiveColor) {
            ColorProducer {
                if (isActive) activeDimColor else inactiveColor
            }
        }
    val bgColorProducer =
        remember(bgSweepActive, activeDimColor, inactiveColor) {
            ColorProducer {
                if (bgSweepActive) activeDimColor else inactiveColor
            }
        }

    val seekLabel =
        remember(line.startMs) {
            line.startMs?.let { ms -> "Jump to ${formatDurationMs(ms)}" }
        }
    val semanticDescription =
        remember(line.text, line.isBackground, attachedBg?.text) {
            when {
                line.isBackground -> "${line.text}, background vocal"
                attachedBg != null -> "${line.text}. Background: ${attachedBg.text}"
                else -> line.text
            }
        }

    val baseModifier =
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .let { mod ->
                if (onClick != null) {
                    mod.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClickLabel = seekLabel,
                        onClick = onClick,
                    )
                } else {
                    mod
                }
            }.semantics(mergeDescendants = true) {
                contentDescription = semanticDescription
                selected = isActive
                if (isActive) {
                    stateDescription = "Current lyric"
                }
                if (seekLabel != null && onClick != null) {
                    onClick(label = seekLabel) {
                        onClick()
                        true
                    }
                }
            }.padding(horizontal = 4.dp, vertical = 6.dp)
            .let { mod ->
                val blurDp = emphasis.blurRadiusDp
                if (allowDistantBlur && !isActive && !bgSweepActive && !breakDue && blurDp > 0.2f) {
                    mod.blur(blurDp.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                } else {
                    mod
                }
            }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (introGapEndMs != null && introOpenState != null) {
            IntroInstrumentalDotsRow(
                introGapEndMs = introGapEndMs,
                offsetMs = offsetMs,
                openState = introOpenState,
                dotColor = inactiveColor,
                reducedMotion = reducedMotion,
                density = density,
                positionProvider = positionProvider,
            )
        }

        Column(
            modifier = baseModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(
                text = line.text,
                style = textStyle,
                color = lineColorProducer,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .duetLanePadding(line.horizontalAlignment)
                        .graphicsLayer {
                            transformOrigin = line.horizontalAlignment.toScaleTransformOrigin()
                            alpha = animatedAlphaState.value
                            scaleX = animatedScaleState.value
                            scaleY = animatedScaleState.value
                        }.lyricWaveDrawCache(
                            line = line,
                            syncType = syncType,
                            isActive = isActive,
                            reducedMotion = reducedMotion,
                            textStyle = textStyle,
                            brightColor = brightColor,
                            dimColor = activeDimColor,
                            textMeasurer = textMeasurer,
                            density = density,
                            positionProvider = positionProvider,
                        ),
            )
            if (attachedBg != null && bgOpenState != null) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .duetLanePadding(attachedBg.horizontalAlignment)
                            .revealCenteredBackgroundVocal(
                                openState = bgOpenState,
                                reducedMotion = reducedMotion,
                                density = density,
                                transformOrigin = attachedBg.horizontalAlignment.toPopupTransformOrigin(),
                            ),
                    contentAlignment = attachedBg.horizontalAlignment.toBoxAlignment(),
                ) {
                    BasicText(
                        text = attachedBg.text,
                        style = attachedBgTextStyle,
                        color = bgColorProducer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .lyricWaveDrawCache(
                                    line = attachedBg,
                                    syncType = if (attachedBg.isWordSynced) SyncType.WORD else SyncType.LINE,
                                    isActive = bgSweepActive,
                                    reducedMotion = reducedMotion,
                                    textStyle = attachedBgTextStyle,
                                    brightColor = brightColor,
                                    dimColor = activeDimColor,
                                    textMeasurer = textMeasurer,
                                    density = density,
                                    positionProvider = positionProvider,
                                ),
                    )
                }
            }
            if (trailingBreak != null && breakOpenState != null) {
                MidSongInstrumentalNoteRow(
                    openState = breakOpenState,
                    noteStyle =
                        textStyle.copy(
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            textAlign = TextAlign.Center,
                        ),
                    noteColor = brightColor,
                    reducedMotion = reducedMotion,
                    density = density,
                )
            }
        }
    }
}

@Composable
private fun IntroInstrumentalDotsRow(
    introGapEndMs: Long,
    offsetMs: Long,
    openState: androidx.compose.runtime.State<Float>,
    dotColor: Color,
    reducedMotion: Boolean,
    density: Density,
    positionProvider: () -> Long,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .revealCenteredBackgroundVocal(
                    openState = openState,
                    reducedMotion = reducedMotion,
                    density = density,
                    activeAlpha = 1f,
                ).semantics {
                    contentDescription = "Instrumental intro"
                },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .padding(bottom = 18.dp)
                    .size(width = 58.dp, height = 16.dp)
                    .drawBehind {
                        val progress =
                            computeIntroDotsProgress(
                                rawPositionMs = positionProvider(),
                                offsetMs = offsetMs,
                                introGapEndMs = introGapEndMs,
                            )
                        val dotRadius = 7.dp.toPx()
                        val dotSpacing = 8.dp.toPx()
                        val stride = dotRadius * 2f + dotSpacing
                        val centerY = size.height * 0.5f
                        val startX = (size.width - (dotRadius * 6f + dotSpacing * 2f)) * 0.5f + dotRadius
                        for (dot in 0 until 3) {
                            val lit = computeIntroDotLitFraction(progress, dotIndex = dot, totalDots = 3)
                            val dotAlpha = 0.26f + (1f - 0.26f) * lit
                            val scaleFactor = if (reducedMotion) 1f else 0.90f + 0.10f * lit
                            drawCircle(
                                color = dotColor.copy(alpha = dotAlpha),
                                radius = dotRadius * scaleFactor,
                                center = Offset(startX + dot * stride, centerY),
                            )
                        }
                    },
        )
    }
}

@Composable
private fun MidSongInstrumentalNoteRow(
    openState: androidx.compose.runtime.State<Float>,
    noteStyle: TextStyle,
    noteColor: Color,
    reducedMotion: Boolean,
    density: Density,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .revealCenteredBackgroundVocal(
                    openState = openState,
                    reducedMotion = reducedMotion,
                    density = density,
                    activeAlpha = 0.92f,
                ).semantics {
                    contentDescription = "Instrumental interlude"
                },
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = "♪",
            style = noteStyle,
            color = ColorProducer { noteColor },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 2.dp),
        )
    }
}

private val DUET_LANE_SIDE_PADDING = 44.dp

private class AlignedLyricTextStyles(
    val center: TextStyle,
    val left: TextStyle,
    val right: TextStyle,
) {
    fun forAlignment(alignment: LyricsHorizontalAlignment): TextStyle =
        when (alignment) {
            LyricsHorizontalAlignment.CENTER -> center
            LyricsHorizontalAlignment.LEFT -> left
            LyricsHorizontalAlignment.RIGHT -> right
        }

    companion object {
        fun fromBase(centerStyle: TextStyle): AlignedLyricTextStyles =
            AlignedLyricTextStyles(
                center = centerStyle,
                left = centerStyle.copy(textAlign = TextAlign.Left),
                right = centerStyle.copy(textAlign = TextAlign.Right),
            )
    }
}

private fun Modifier.duetLanePadding(alignment: LyricsHorizontalAlignment): Modifier =
    when (alignment) {
        LyricsHorizontalAlignment.CENTER -> this
        LyricsHorizontalAlignment.LEFT -> padding(end = DUET_LANE_SIDE_PADDING)
        LyricsHorizontalAlignment.RIGHT -> padding(start = DUET_LANE_SIDE_PADDING)
    }

private fun LyricsHorizontalAlignment.toScaleTransformOrigin(): TransformOrigin =
    when (this) {
        LyricsHorizontalAlignment.CENTER -> TransformOrigin.Center
        LyricsHorizontalAlignment.LEFT -> TransformOrigin(0f, 0.5f)
        LyricsHorizontalAlignment.RIGHT -> TransformOrigin(1f, 0.5f)
    }

private fun LyricsHorizontalAlignment.toPopupTransformOrigin(): TransformOrigin =
    when (this) {
        LyricsHorizontalAlignment.CENTER -> TransformOrigin(0.5f, 0f)
        LyricsHorizontalAlignment.LEFT -> TransformOrigin(0f, 0f)
        LyricsHorizontalAlignment.RIGHT -> TransformOrigin(1f, 0f)
    }

private fun LyricsHorizontalAlignment.toBoxAlignment(): Alignment =
    when (this) {
        LyricsHorizontalAlignment.CENTER -> Alignment.Center
        LyricsHorizontalAlignment.LEFT -> Alignment.CenterStart
        LyricsHorizontalAlignment.RIGHT -> Alignment.CenterEnd
    }

private fun Modifier.revealCenteredBackgroundVocal(
    openState: androidx.compose.runtime.State<Float>,
    reducedMotion: Boolean,
    density: Density,
    activeAlpha: Float = BACKING_ACTIVE_ALPHA,
    transformOrigin: TransformOrigin = TransformOrigin(0.5f, 0f),
): Modifier =
    this.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val baseStyle =
            computeBackgroundVocalVisualStyle(
                openAmount = openState.value,
                reducedMotion = reducedMotion,
            )
        val alphaScale = (activeAlpha / BACKING_ACTIVE_ALPHA).coerceAtLeast(0f)
        val effectiveAlpha = (baseStyle.alpha * alphaScale).coerceIn(0f, 1f)
        val height = (placeable.height * baseStyle.heightFraction).roundToInt()
        layout(placeable.width, height) {
            if (height > 0 && effectiveAlpha > 0.001f) {
                val risePx = with(density) { baseStyle.translationYDp.dp.toPx() }
                placeable.placeWithLayer(0, 0) {
                    alpha = effectiveAlpha
                    translationY = risePx
                    scaleX = baseStyle.scale
                    scaleY = baseStyle.scale
                    this.transformOrigin = transformOrigin
                }
            }
        }
    }

private class CachedWordDrawBox(
    val row: Int,
    val wordIndex: Int,
    val startMs: Long?,
    val endMs: Long?,
    val rowTop: Float,
    val rowBottom: Float,
    val clipLeft: Float,
    val clipRight: Float,
)

private class CachedSegmentSweepBox(
    val wordIndex: Int,
    val rowTop: Float,
    val rowBottom: Float,
    val isRtl: Boolean,
    val startMs: Long,
    val endMs: Long,
    val highlightLeft: Float,
    val highlightRight: Float,
    val clipLeft: Float,
    val clipRight: Float,
)

private class CachedRowSweepBox(
    val rowLeft: Float,
    val rowTop: Float,
    val rowRight: Float,
    val rowBottom: Float,
    val isRtl: Boolean,
    val startMs: Long,
    val endMs: Long,
)

private class LineDrawGeometryCache(
    val layoutResult: TextLayoutResult,
    val wordBoxes: List<CachedWordDrawBox>,
    val segmentBoxes: List<CachedSegmentSweepBox>,
    val rowBoxes: List<CachedRowSweepBox>,
    val unmappedRows: List<CachedRowSweepBox>,
    val featherPx: Float,
    val maxLiftPx: Float,
    val layerPaint: Paint,
    val ltrMaskMatrix: Matrix,
    val rtlMaskMatrix: Matrix,
    val ltrShader: LinearGradient,
    val rtlShader: LinearGradient,
    val ltrMaskBrush: ShaderBrush,
    val rtlMaskBrush: ShaderBrush,
    val liftByWordIndex: FloatArray,
)

private fun Modifier.lyricWaveDrawCache(
    line: LyricsRenderLine,
    syncType: SyncType,
    isActive: Boolean,
    reducedMotion: Boolean,
    textStyle: TextStyle,
    brightColor: Color,
    dimColor: Color,
    textMeasurer: TextMeasurer,
    density: Density,
    positionProvider: () -> Long,
): Modifier =
    this.drawWithCache {
        val widthPx = size.width.toInt().coerceAtLeast(1)
        val cache =
            if (isActive) {
                buildLineDrawGeometryCache(
                    line = line,
                    syncType = syncType,
                    textStyle = textStyle,
                    maxWidthPx = widthPx,
                    textMeasurer = textMeasurer,
                    density = density,
                )
            } else {
                null
            }

        onDrawWithContent {
            if (!isActive || cache == null) {
                drawContent()
                return@onDrawWithContent
            }

            val posMs = positionProvider()
            val layout = cache.layoutResult
            val maxLift = if (reducedMotion) 0f else cache.maxLiftPx
            val feather = cache.featherPx

            if (cache.segmentBoxes.isNotEmpty() && cache.wordBoxes.isNotEmpty()) {
                // Precompute current wave lift for each word with zero heap allocations.
                for (w in cache.wordBoxes.indices) {
                    val wb = cache.wordBoxes[w]
                    val wIdx = wb.wordIndex
                    val liftFrac =
                        if (!reducedMotion && wb.startMs != null && wb.endMs != null) {
                            computeWordWaveLiftFraction(
                                positionMs = posMs,
                                startMs = wb.startMs,
                                endMs = wb.endMs,
                                reducedMotion = false,
                            )
                        } else {
                            0f
                        }
                    if (wIdx in cache.liftByWordIndex.indices) {
                        cache.liftByWordIndex[wIdx] = maxLift * liftFrac
                    }
                }

                // Pass 1 (Dim copy): draw every row and word in dimColor with per-word vertical lift.
                for (r in cache.unmappedRows.indices) {
                    val ur = cache.unmappedRows[r]
                    clipRect(
                        left = ur.rowLeft - 4f,
                        top = ur.rowTop,
                        right = ur.rowRight + 4f,
                        bottom = ur.rowBottom,
                    ) {
                        drawText(textLayoutResult = layout, color = dimColor)
                    }
                }

                for (i in cache.wordBoxes.indices) {
                    val wb = cache.wordBoxes[i]
                    val liftPx =
                        if (wb.wordIndex in cache.liftByWordIndex.indices) {
                            cache.liftByWordIndex[wb.wordIndex]
                        } else {
                            0f
                        }
                    clipRect(
                        left = wb.clipLeft,
                        top = wb.rowTop - liftPx,
                        right = wb.clipRight,
                        bottom = wb.rowBottom - liftPx,
                    ) {
                        translate(top = -liftPx) {
                            drawText(textLayoutResult = layout, color = dimColor)
                        }
                    }
                }

                // Pass 2 (Bright accent copy): soft-edged gradient reveal per word/syllable.
                for (i in cache.segmentBoxes.indices) {
                    val seg = cache.segmentBoxes[i]
                    val rawProgress = computeSegmentProgress(posMs, seg.startMs, seg.endMs)
                    val progress =
                        if (reducedMotion) {
                            if (posMs >= seg.startMs) 1f else 0f
                        } else {
                            rawProgress
                        }
                    if (progress <= 0f) continue

                    val liftPx =
                        if (seg.wordIndex in cache.liftByWordIndex.indices) {
                            cache.liftByWordIndex[seg.wordIndex]
                        } else {
                            0f
                        }
                    val clipTop = seg.rowTop - liftPx
                    val clipBottom = seg.rowBottom - liftPx

                    if (progress >= 1f) {
                        clipRect(
                            left = seg.clipLeft,
                            top = clipTop,
                            right = seg.clipRight,
                            bottom = clipBottom,
                        ) {
                            translate(top = -liftPx) {
                                drawText(textLayoutResult = layout, color = brightColor)
                            }
                        }
                    } else {
                        drawMaskedSweepSegment(
                            cache = cache,
                            layout = layout,
                            brightColor = brightColor,
                            liftPx = liftPx,
                            clipLeft = seg.clipLeft,
                            rowTop = seg.rowTop,
                            clipRight = seg.clipRight,
                            rowBottom = seg.rowBottom,
                            sweepLeft = seg.highlightLeft,
                            sweepRight = seg.highlightRight,
                            isRtl = seg.isRtl,
                            progress = progress,
                        )
                    }
                }
            } else {
                // Line-only timing: draw dim whole line, then proportionally sweep each wrapped row.
                drawText(textLayoutResult = layout, color = dimColor)
                for (i in cache.rowBoxes.indices) {
                    val rb = cache.rowBoxes[i]
                    val progress =
                        if (reducedMotion) {
                            if (posMs >= rb.startMs) 1f else 0f
                        } else {
                            computeSegmentProgress(posMs, rb.startMs, rb.endMs)
                        }
                    if (progress <= 0f) continue

                    val clipLeft = rb.rowLeft - 4f
                    val clipRight = rb.rowRight + 4f

                    if (progress >= 1f) {
                        clipRect(
                            left = clipLeft,
                            top = rb.rowTop,
                            right = clipRight,
                            bottom = rb.rowBottom,
                        ) {
                            drawText(textLayoutResult = layout, color = brightColor)
                        }
                    } else {
                        drawMaskedSweepSegment(
                            cache = cache,
                            layout = layout,
                            brightColor = brightColor,
                            liftPx = 0f,
                            clipLeft = clipLeft,
                            rowTop = rb.rowTop,
                            clipRight = clipRight,
                            rowBottom = rb.rowBottom,
                            sweepLeft = rb.rowLeft,
                            sweepRight = rb.rowRight,
                            isRtl = rb.isRtl,
                            progress = progress,
                        )
                    }
                }
            }
        }
    }

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMaskedSweepSegment(
    cache: LineDrawGeometryCache,
    layout: TextLayoutResult,
    brightColor: Color,
    liftPx: Float,
    clipLeft: Float,
    rowTop: Float,
    clipRight: Float,
    rowBottom: Float,
    sweepLeft: Float,
    sweepRight: Float,
    isRtl: Boolean,
    progress: Float,
) {
    val span = (sweepRight - sweepLeft).coerceAtLeast(1f)
    val effectiveFeather = minOf(cache.featherPx, (span * 0.65f).coerceAtLeast(4f))
    val featherScale = (effectiveFeather / cache.featherPx).coerceIn(0.05f, 1f)
    val layerTop = rowTop - liftPx
    val layerBottom = rowBottom - liftPx
    val layerRect = Rect(clipLeft, layerTop, clipRight, layerBottom)
    val canvas = drawContext.canvas
    canvas.saveLayer(layerRect, cache.layerPaint)
    try {
        clipRect(left = clipLeft, top = layerTop, right = clipRight, bottom = layerBottom) {
            translate(top = -liftPx) {
                drawText(textLayoutResult = layout, color = brightColor)
            }
            val travel = span + effectiveFeather
            if (!isRtl) {
                val maskX = (sweepLeft - effectiveFeather) + travel * progress
                cache.ltrMaskMatrix.setScale(featherScale, 1f)
                cache.ltrMaskMatrix.postTranslate(maskX, 0f)
                cache.ltrShader.setLocalMatrix(cache.ltrMaskMatrix)
                drawRect(
                    brush = cache.ltrMaskBrush,
                    topLeft = Offset(clipLeft, layerTop),
                    size = Size(clipRight - clipLeft, layerBottom - layerTop),
                    blendMode = BlendMode.DstIn,
                )
            } else {
                val maskX = sweepRight - travel * progress
                cache.rtlMaskMatrix.setScale(featherScale, 1f)
                cache.rtlMaskMatrix.postTranslate(maskX, 0f)
                cache.rtlShader.setLocalMatrix(cache.rtlMaskMatrix)
                drawRect(
                    brush = cache.rtlMaskBrush,
                    topLeft = Offset(clipLeft, layerTop),
                    size = Size(clipRight - clipLeft, layerBottom - layerTop),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
    } finally {
        canvas.restore()
    }
}

private fun buildLineDrawGeometryCache(
    line: LyricsRenderLine,
    syncType: SyncType,
    textStyle: TextStyle,
    maxWidthPx: Int,
    textMeasurer: TextMeasurer,
    density: Density,
): LineDrawGeometryCache {
    val layout =
        textMeasurer.measure(
            text = line.text,
            style = textStyle,
            constraints = Constraints(minWidth = maxWidthPx, maxWidth = maxWidthPx),
        )

    val featherPx = with(density) { 18.dp.toPx().coerceAtLeast(4f) }
    val maxLiftPx = with(density) { 2.dp.toPx() }
    val rowCount = layout.lineCount

    val ltrShader =
        LinearGradient(
            0f,
            0f,
            featherPx,
            0f,
            intArrayOf(android.graphics.Color.BLACK, android.graphics.Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
    val rtlShader =
        LinearGradient(
            0f,
            0f,
            featherPx,
            0f,
            intArrayOf(android.graphics.Color.TRANSPARENT, android.graphics.Color.BLACK),
            null,
            Shader.TileMode.CLAMP,
        )
    val ltrBrush =
        object : ShaderBrush() {
            override fun createShader(size: Size): Shader = ltrShader
        }
    val rtlBrush =
        object : ShaderBrush() {
            override fun createShader(size: Size): Shader = rtlShader
        }

    val wordBoxes = ArrayList<CachedWordDrawBox>()
    val segmentBoxes = ArrayList<CachedSegmentSweepBox>()
    val coveredRows = HashSet<Int>()

    if (syncType == SyncType.WORD && line.wordSpans.isNotEmpty() && line.segments.isNotEmpty()) {
        data class RawBox(
            val row: Int,
            val wordIndex: Int,
            val startMs: Long?,
            val endMs: Long?,
            val left: Float,
            val right: Float,
        )

        val wordRawByRow = HashMap<Int, MutableList<RawBox>>()
        for (ws in line.wordSpans) {
            for (r in 0 until rowCount) {
                val rStart = layout.getLineStart(r)
                val rEnd = layout.getLineEnd(r, visibleEnd = true)
                val cStart = maxOf(ws.charStart, rStart)
                val cEnd = minOf(ws.charEnd, rEnd)
                if (cStart >= cEnd) continue

                val bounds = measureCharSpanHorizontalBounds(layout, line.text, cStart, cEnd) ?: continue
                coveredRows += r
                wordRawByRow.getOrPut(r) { ArrayList() } +=
                    RawBox(
                        row = r,
                        wordIndex = ws.wordIndex,
                        startMs = ws.startMs,
                        endMs = ws.endMs,
                        left = bounds.first,
                        right = bounds.second,
                    )
            }
        }

        val wordClipBounds = HashMap<Long, Pair<Float, Float>>()
        for ((r, list) in wordRawByRow) {
            val rowLeft = layout.getLineLeft(r)
            val rowRight = layout.getLineRight(r)
            val rowTop = layout.getLineTop(r)
            val rowBottom = layout.getLineBottom(r)
            val sorted = list.sortedBy { it.left }

            for (i in sorted.indices) {
                val cur = sorted[i]
                val clipLeft = if (i == 0) rowLeft - 4f else (sorted[i - 1].right + cur.left) * 0.5f
                val clipRight = if (i == sorted.lastIndex) rowRight + 4f else (cur.right + sorted[i + 1].left) * 0.5f
                wordBoxes +=
                    CachedWordDrawBox(
                        row = r,
                        wordIndex = cur.wordIndex,
                        startMs = cur.startMs,
                        endMs = cur.endMs,
                        rowTop = rowTop,
                        rowBottom = rowBottom,
                        clipLeft = clipLeft,
                        clipRight = clipRight,
                    )
                wordClipBounds[(r.toLong() shl 32) or (cur.wordIndex.toLong() and 0xffffffffL)] = clipLeft to clipRight
            }
        }

        // Build per-row syllable/word sweep slices.
        val segsByRow = HashMap<Int, MutableList<Pair<LyricsRenderSegment, Pair<Float, Float>>>>()
        for (seg in line.segments) {
            for (r in 0 until rowCount) {
                val rStart = layout.getLineStart(r)
                val rEnd = layout.getLineEnd(r, visibleEnd = true)
                val cStart = maxOf(seg.charStart, rStart)
                val cEnd = minOf(seg.charEnd, rEnd)
                if (cStart >= cEnd) continue
                val bounds = measureCharSpanHorizontalBounds(layout, line.text, cStart, cEnd) ?: continue
                segsByRow.getOrPut(r) { ArrayList() } += seg to bounds
            }
        }

        for ((r, pairs) in segsByRow) {
            val rowTop = layout.getLineTop(r)
            val rowBottom = layout.getLineBottom(r)
            val sorted = pairs.sortedBy { it.second.first }
            for (i in sorted.indices) {
                val (seg, bounds) = sorted[i]
                val wordClip = wordClipBounds[(r.toLong() shl 32) or (seg.wordIndex.toLong() and 0xffffffffL)]
                val prevSameWord = i > 0 && sorted[i - 1].first.wordIndex == seg.wordIndex
                val nextSameWord = i < sorted.lastIndex && sorted[i + 1].first.wordIndex == seg.wordIndex
                val clipLeft =
                    if (prevSameWord) {
                        (sorted[i - 1].second.second + bounds.first) * 0.5f
                    } else {
                        wordClip?.first ?: (bounds.first - 2f)
                    }
                val clipRight =
                    if (nextSameWord) {
                        (bounds.second + sorted[i + 1].second.first) * 0.5f
                    } else {
                        wordClip?.second ?: (bounds.second + 2f)
                    }
                val isRtl =
                    layout.getBidiRunDirection(seg.charStart.coerceIn(0, (line.text.length - 1).coerceAtLeast(0))) ==
                        ResolvedTextDirection.Rtl
                segmentBoxes +=
                    CachedSegmentSweepBox(
                        wordIndex = seg.wordIndex,
                        rowTop = rowTop,
                        rowBottom = rowBottom,
                        isRtl = isRtl,
                        startMs = seg.startMs,
                        endMs = seg.endMs,
                        highlightLeft = bounds.first,
                        highlightRight = bounds.second,
                        clipLeft = clipLeft,
                        clipRight = clipRight,
                    )
            }
        }
    }

    val unmappedRows = ArrayList<CachedRowSweepBox>()
    val rowBoxes = ArrayList<CachedRowSweepBox>(rowCount)
    val lineStartMs = line.startMs ?: 0L
    val lineEndMs = line.endMs ?: (lineStartMs + DEFAULT_LINE_SWEEP_DURATION_MS)
    val totalLineDur = (lineEndMs - lineStartMs).coerceAtLeast(1L)

    var totalWidth = 0f
    for (r in 0 until rowCount) {
        totalWidth += (layout.getLineRight(r) - layout.getLineLeft(r)).coerceAtLeast(1f)
    }
    var accStartMs = lineStartMs
    for (r in 0 until rowCount) {
        val rowLeft = layout.getLineLeft(r)
        val rowRight = layout.getLineRight(r)
        val rowTop = layout.getLineTop(r)
        val rowBottom = layout.getLineBottom(r)
        val rowW = (rowRight - rowLeft).coerceAtLeast(1f)
        val shareMs =
            if (r == rowCount - 1) {
                (lineEndMs - accStartMs).coerceAtLeast(0L)
            } else {
                ((rowW / totalWidth.coerceAtLeast(1f)) * totalLineDur).toLong()
            }
        val rowEndMs = (accStartMs + shareMs).coerceAtMost(lineEndMs)
        val firstChar = layout.getLineStart(r).coerceIn(0, (line.text.length - 1).coerceAtLeast(0))
        val isRtl =
            layout.getParagraphDirection(firstChar) == ResolvedTextDirection.Rtl ||
                layout.getBidiRunDirection(firstChar) == ResolvedTextDirection.Rtl

        val rowBox =
            CachedRowSweepBox(
                rowLeft = rowLeft,
                rowTop = rowTop,
                rowRight = rowRight,
                rowBottom = rowBottom,
                isRtl = isRtl,
                startMs = accStartMs,
                endMs = rowEndMs,
            )
        rowBoxes += rowBox
        if (wordBoxes.isNotEmpty() && r !in coveredRows) {
            unmappedRows += rowBox
        }
        accStartMs = rowEndMs
    }

    val maxWordIdx = (line.wordSpans.maxOfOrNull { it.wordIndex } ?: -1) + 1
    return LineDrawGeometryCache(
        layoutResult = layout,
        wordBoxes = wordBoxes,
        segmentBoxes = segmentBoxes,
        rowBoxes = rowBoxes,
        unmappedRows = unmappedRows,
        featherPx = featherPx,
        maxLiftPx = maxLiftPx,
        layerPaint = Paint(),
        ltrMaskMatrix = Matrix(),
        rtlMaskMatrix = Matrix(),
        ltrShader = ltrShader,
        rtlShader = rtlShader,
        ltrMaskBrush = ltrBrush,
        rtlMaskBrush = rtlBrush,
        liftByWordIndex = FloatArray(maxWordIdx.coerceAtLeast(1)),
    )
}

private fun measureCharSpanHorizontalBounds(
    layout: TextLayoutResult,
    text: String,
    startOffset: Int,
    endOffset: Int,
): Pair<Float, Float>? {
    var minLeft = Float.POSITIVE_INFINITY
    var maxRight = Float.NEGATIVE_INFINITY
    for (off in startOffset until endOffset) {
        if (off >= text.length) break
        val box = layout.getBoundingBox(off)
        if (text[off].isWhitespace() && (box.right - box.left) <= 0.1f) continue
        if (box.left < minLeft) minLeft = box.left
        if (box.right > maxRight) maxRight = box.right
    }
    if (!minLeft.isFinite() || !maxRight.isFinite()) {
        val a = layout.getHorizontalPosition(startOffset, usePrimaryDirection = true)
        val b = layout.getHorizontalPosition(endOffset, usePrimaryDirection = true)
        minLeft = minOf(a, b)
        maxRight = maxOf(a, b)
    }
    return if (minLeft.isFinite() && maxRight.isFinite()) minLeft to maxRight else null
}

private suspend fun smoothScrollToFocusIndex(
    listState: LazyListState,
    targetIndex: Int,
) {
    var visibleItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }
    if (visibleItem == null) {
        listState.animateScrollToItem(index = targetIndex, scrollOffset = 0)
        visibleItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }
    }
    if (visibleItem != null) {
        val layoutInfo = listState.layoutInfo
        val delta =
            computeFocusScrollDeltaPx(
                viewportHeightPx = layoutInfo.viewportSize.height,
                beforeContentPaddingPx = layoutInfo.beforeContentPadding,
                itemOffsetPx = visibleItem.offset,
                itemSizePx = visibleItem.size,
            )
        if (kotlin.math.abs(delta) < 1f) return
        var prev = 0f
        listState.scroll {
            animate(
                initialValue = 0f,
                targetValue = delta,
                animationSpec = AnsimuzMotion.PanelExpandSpring,
            ) { value, _ ->
                val step = value - prev
                prev = value
                scrollBy(step)
            }
        }
    }
}

private fun Modifier.fadingVerticalEdges(
    topEdge: Dp,
    bottomEdge: Dp,
): Modifier =
    this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            val maxEdge = size.height * 0.25f
            val topPx = topEdge.toPx().coerceAtMost(maxEdge)
            val bottomPx = bottomEdge.toPx().coerceAtMost(maxEdge)
            val topBrush =
                if (topPx > 1f) {
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black),
                        startY = 0f,
                        endY = topPx,
                    )
                } else {
                    null
                }
            val bottomStartY = size.height - bottomPx
            val bottomBrush =
                if (bottomPx > 1f) {
                    Brush.verticalGradient(
                        colors = listOf(Color.Black, Color.Transparent),
                        startY = bottomStartY,
                        endY = size.height,
                    )
                } else {
                    null
                }
            onDrawWithContent {
                drawContent()
                if (topBrush != null) {
                    drawRect(
                        brush = topBrush,
                        topLeft = Offset.Zero,
                        size = Size(size.width, topPx),
                        blendMode = BlendMode.DstIn,
                    )
                }
                if (bottomBrush != null) {
                    drawRect(
                        brush = bottomBrush,
                        topLeft = Offset(0f, bottomStartY),
                        size = Size(size.width, bottomPx),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
        }

internal fun ensureAccessibleTextColor(
    foreground: Color,
    background: Color,
    minRatio: Double = 4.5,
): Color {
    val bgArgb = background.toArgb()
    val fgOpaqueArgb = ColorUtils.compositeColors(foreground.toArgb(), bgArgb)
    if (ColorUtils.calculateContrast(fgOpaqueArgb, bgArgb) >= minRatio) {
        return foreground
    }
    val targetArgb =
        if (background.luminance() < 0.5f) {
            android.graphics.Color.WHITE
        } else {
            android.graphics.Color.rgb(0x11, 0x11, 0x14)
        }
    var lo = 0f
    var hi = 1f
    var bestArgb = targetArgb
    repeat(10) {
        val mid = (lo + hi) * 0.5f
        val candidate = ColorUtils.blendARGB(fgOpaqueArgb, targetArgb, mid)
        if (ColorUtils.calculateContrast(candidate, bgArgb) >= minRatio) {
            bestArgb = candidate
            hi = mid
        } else {
            lo = mid
        }
    }
    return Color(bestArgb).copy(alpha = foreground.alpha)
}

private fun canApplyDistantLyricsBlur(
    context: Context,
    reducedMotion: Boolean,
): Boolean {
    if (reducedMotion || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
    if (am.isLowRamDevice) return false
    val memInfo = ActivityManager.MemoryInfo()
    am.getMemoryInfo(memInfo)
    return !memInfo.lowMemory
}

private const val CONTENT_TYPE_PLAIN = "plain_line"
private const val CONTENT_TYPE_SPACER = "spacer_line"
private const val CONTENT_TYPE_SYNCED_MAIN = "synced_main"
private const val CONTENT_TYPE_SYNCED_MAIN_WITH_BG = "synced_main_with_bg"
private const val CONTENT_TYPE_SYNCED_BG = "synced_bg"

@Composable
private fun collectPanelLyricsState(
    repository: LyricsRepository?,
    isActive: Boolean,
    previewUiStateOverride: LyricsUiState?,
): androidx.compose.runtime.State<LyricsUiState> =
    when {
        previewUiStateOverride != null ->
            remember(previewUiStateOverride) {
                mutableStateOf(previewUiStateOverride)
            }
        repository != null && isActive -> repository.state.collectAsStateWithLifecycle()
        else -> remember { mutableStateOf(LyricsUiState.Idle) }
    }

@Composable
internal fun LyricsPaneSyncedDarkSample() {
    val sampleResult =
        LyricsResult(
            source = "LRCLIB",
            providerId = LyricsProviderId.LRCLIB,
            attribution = "Lyrics provided by LRCLIB",
            syncType = SyncType.WORD,
            lines =
                listOf(
                    LyricLine(
                        text = "Handle bars like a fade, watch me work it",
                        startMs = 8_000L,
                        endMs = 11_500L,
                    ),
                    LyricLine(
                        text = "I'm at large, runnin' plays like a circuit, J T",
                        startMs = 12_000L,
                        endMs = 16_000L,
                        words =
                            listOf(
                                LyricWord("I'm", 12_000L, 12_500L),
                                LyricWord("at", 12_500L, 12_900L),
                                LyricWord("large,", 12_900L, 13_400L),
                                LyricWord(
                                    "runnin'",
                                    13_400L,
                                    14_200L,
                                    syllables =
                                        listOf(
                                            LyricSyllable("run", 13_400L, 13_800L),
                                            LyricSyllable("nin'", 13_800L, 14_200L),
                                        ),
                                ),
                                LyricWord("plays", 14_200L, 14_800L),
                                LyricWord("like", 14_800L, 15_100L),
                                LyricWord("a", 15_100L, 15_300L),
                                LyricWord("circuit,", 15_300L, 15_700L),
                                LyricWord("J", 15_700L, 15_850L),
                                LyricWord("T", 15_850L, 16_000L),
                            ),
                        background =
                            LyricLine(
                                text = "(watch me work it)",
                                startMs = 15_000L,
                                endMs = 16_200L,
                                words =
                                    listOf(
                                        LyricWord("(watch", 15_000L, 15_300L),
                                        LyricWord("me", 15_300L, 15_600L),
                                        LyricWord("work", 15_600L, 15_900L),
                                        LyricWord("it)", 15_900L, 16_200L),
                                    ),
                                isBackground = true,
                            ),
                    ),
                    LyricLine(
                        text = "I'm sellin' verses, watch me work it, J T",
                        startMs = 16_400L,
                        endMs = 20_000L,
                    ),
                ),
            title = "Preview Track",
            artist = "Preview Artist",
        )
    val track = LyricsTrack(title = "Preview Track", artist = "Preview Artist")
    val key = LyricsTextNormalizer.buildCanonicalTrackKey(track)
    AnsimuzTheme(darkTheme = true) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(420.dp),
        ) {
            AnsimuzLyricsPanelContent(
                uiState = LyricsUiState.Found(key, sampleResult),
                isPaneVisible = true,
                isLifecycleStarted = true,
                isPlaying = false,
                durationMs = 180_000L,
                positionProvider = { 13_900L },
                onSeekTo = {},
            )
        }
    }
}

@Composable
internal fun LyricsPaneStatesLightSample() {
    val track = LyricsTrack(title = "Offline Song", artist = "Preview")
    val key = LyricsTextNormalizer.buildCanonicalTrackKey(track)
    AnsimuzTheme(darkTheme = false) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(300.dp),
        ) {
            AnsimuzLyricsPanelContent(
                uiState = LyricsUiState.NotFound(key, isOffline = true),
                isPaneVisible = true,
                isLifecycleStarted = true,
                isPlaying = false,
                durationMs = 120_000L,
                positionProvider = { 0L },
                onSeekTo = {},
            )
        }
    }
}
