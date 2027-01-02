package com.greenbugx.ansimuz.ui.screens

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import androidx.core.graphics.ColorUtils
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.greenbugx.ansimuz.app.AnsimuzApplication
import com.greenbugx.ansimuz.lyrics.LyricsRepository
import com.greenbugx.ansimuz.music.SongAboutDetails
import com.greenbugx.ansimuz.music.catalog.SongAboutParser
import com.greenbugx.ansimuz.playback.AudioFormatCodecGroup
import com.greenbugx.ansimuz.playback.AudioFormatMetadata
import com.greenbugx.ansimuz.playback.AudioTrackFormatDisplay
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueSnapshot
import com.greenbugx.ansimuz.playback.RepeatMode
import com.greenbugx.ansimuz.ui.components.AboutSongDialog
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.AnsimuzLyricsPanelContent
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.CatalogOptionsMenu
import com.greenbugx.ansimuz.ui.components.QueueDragHandle
import com.greenbugx.ansimuz.ui.components.QueueReorderAutoScrollEffect
import com.greenbugx.ansimuz.ui.components.QueueReorderState
import com.greenbugx.ansimuz.ui.components.StaticBrandLogo
import com.greenbugx.ansimuz.ui.components.displayEntries
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.components.rememberCollapsedLyricsHeaderStatus
import com.greenbugx.ansimuz.ui.components.rememberMatchedLyricsUiState
import com.greenbugx.ansimuz.ui.components.rememberQueueReorderEntries
import com.greenbugx.ansimuz.ui.components.rememberQueueRowDragTranslation
import com.greenbugx.ansimuz.ui.components.rememberRemoveFromCacheEnabled
import com.greenbugx.ansimuz.ui.components.selectArtworkUrlForTier
import com.greenbugx.ansimuz.ui.components.toCurrentLyricsTrack
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.LocalAnsimuzTypography
import com.greenbugx.ansimuz.ui.theme.performSubtleTick
import com.greenbugx.ansimuz.ui.theme.pressScale
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private val PlayerDefaultAccent = Color(0xFFFF6B2B)

private const val PAGE_QUEUE = 0
private const val PAGE_CONTROLS = 1
private const val HEADER_DRAG_DISMISS = 0
private const val HEADER_DRAG_LYRICS = 1
private const val HEADER_DRAG_QUEUE = 2

/**
 * Full-screen Now Playing view with:
 * - Edge-to-edge hero artwork card that morphs smoothly into a compact
 *   horizontal header (small cover + title/artist) when Lyrics is pulled up.
 * - Inline horizontally-sliding Queue <-> Controls card (`HorizontalPager`):
 *   tapping Queue (left) or swiping right slides Controls out to the right and
 *   pulls Queue in from the left; swiping left returns to Controls.
 * - Symmetric header inside Controls: Queue (left), Title/Artist (center),
 *   Like placeholder button (right).
 * - Interactive pull-up Lyrics card that smoothly expands from bottom while
 *   keeping the Controls/Queue card visible above it.
 */
@Composable
fun FullPlayerScreen(
    playback: PlaybackSnapshot,
    queue: QueueSnapshot,
    livePositionMs: Long,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onOpenQueue: () -> Unit,
    onRetryCurrent: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayQueueEntry: ((String) -> Unit)? = null,
    onRemoveQueueEntry: ((String) -> Unit)? = null,
    onMoveQueueEntry: ((Int, Int) -> Unit)? = null,
    onClearQueue: (() -> Unit)? = null,
    onDragDelta: ((Float) -> Unit)? = null,
    onDragEnd: ((velocityY: Float) -> Unit)? = null,
    hideHeroArtwork: Boolean = false,
    onHeroArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    hideHeroArtworkProvider: (() -> Boolean)? = null,
    positionProvider: (() -> Long)? = null,
    isPlayerVisible: Boolean = true,
    isCurrentLiked: Boolean = false,
    onToggleLike: () -> Unit = {},
    isCurrentCached: () -> Boolean = { false },
    onRemoveCurrentFromCache: () -> Unit = {},
    onArtistClick: (() -> Unit)? = null,
    onLoadSongAbout: suspend (String) -> SongAboutDetails? = { null },
    lyricsRepository: LyricsRepository? = null,
) {
    val haptics = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val activeEntry = queue.currentEntry
    val title = activeEntry?.title ?: playback.activeStream?.title ?: "Nothing playing"
    val artist =
        activeEntry?.artist?.takeIf { it.isNotBlank() }
            ?: playback.activeStream?.let { "YouTube Music" }
            ?: ""
    val durationMs = playback.durationMs ?: activeEntry?.durationMs ?: 0L
    val isBuffering = queue.isResolving || playback.state == PlaybackState.BUFFERING
    val artworkUrl = activeEntry?.artworkUri?.takeIf { it.startsWith("https://", ignoreCase = true) }

    val lyricsDragJob = remember { mutableStateOf<Job?>(null) }
    val queueDragJob = remember { mutableStateOf<Job?>(null) }
    var preloadQueuePage by remember { mutableStateOf(false) }
    var expandedMenuOpen by remember { mutableStateOf(false) }
    var compactMenuOpen by remember { mutableStateOf(false) }
    var showSongAbout by remember { mutableStateOf(false) }
    var accentColor by remember(artworkUrl) { mutableStateOf(PlayerDefaultAccent) }
    var controlsTitleSlotOffsetY by remember { mutableFloatStateOf(Float.NaN) }

    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = PAGE_CONTROLS, pageCount = { 2 })
    // 0f = normal hero player (Lyrics collapsed), 1f = Lyrics expanded (compact header + controls + full lyrics)
    val lyricsProgress = remember { Animatable(0f) }
    // 0f = compact inline Queue (same height as Controls), 1f = extended Queue list
    val queueProgress = remember { Animatable(0f) }

    // Continuous proximity to PAGE_QUEUE (1f on Queue, 0f on Controls) so swiping
    // back to Controls from an extended Queue smoothly reverses everything in real time.
    // Exposed via lambdas so Layout and Draw phases read them without recomposing.
    val lyricsPProvider: () -> Float =
        remember(lyricsProgress) {
            { lyricsProgress.value.coerceIn(0f, 1f) }
        }
    val queuePageWeightProvider: () -> Float =
        remember(pagerState) {
            {
                val pos = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
                (1f - pos).coerceIn(0f, 1f)
            }
        }
    val queuePProvider: () -> Float =
        remember(queueProgress, queuePageWeightProvider) {
            { (queueProgress.value * queuePageWeightProvider()).coerceIn(0f, 1f) }
        }
    val expandPProvider: () -> Float =
        remember(lyricsPProvider, queuePProvider) {
            { (lyricsPProvider() + queuePProvider()).coerceIn(0f, 1f) }
        }

    LaunchedEffect(Unit) {
        if (!preloadQueuePage) {
            kotlinx.coroutines.delay(320L)
            preloadQueuePage = true
        }
    }

    // Whenever the full player closes completely, reset panel/pager state silently for next open.
    LaunchedEffect(isPlayerVisible) {
        if (!isPlayerVisible) {
            if (lyricsProgress.value != 0f) lyricsProgress.snapTo(0f)
            if (queueProgress.value != 0f) queueProgress.snapTo(0f)
            if (pagerState.currentPage != PAGE_CONTROLS) pagerState.scrollToPage(PAGE_CONTROLS)
        }
    }

    // Whenever the user settles back on Controls, collapse queue expansion state cleanly.
    // Opening Queue while Lyrics is extended must NOT minimize Lyrics
    // Queue stays at its normal/idle height beneath the compact header while Lyrics remains open.
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage == PAGE_CONTROLS && queueProgress.value > 0f) {
            if (reducedMotion) {
                queueProgress.snapTo(0f)
            } else {
                queueProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = AnsimuzMotion.PanelExpandSpring,
                )
            }
        }
    }

    val context = LocalContext.current
    val resolvedLyricsRepository =
        remember(context, lyricsRepository) {
            lyricsRepository ?: (context.applicationContext as? AnsimuzApplication)?.lyricsRepository
        }
    val currentLyricsTrack =
        remember(queue.currentEntry, playback.activeStream, durationMs) {
            toCurrentLyricsTrack(queue = queue, playback = playback)
        }
    val (matchedLyricsState, isLyricsLifecycleStarted) =
        rememberMatchedLyricsUiState(
            repository = resolvedLyricsRepository,
            currentTrack = currentLyricsTrack,
            shouldLoad = isPlayerVisible,
        )
    val collapsedLyricsStatus =
        rememberCollapsedLyricsHeaderStatus(
            uiState = matchedLyricsState,
            hasTrack = currentLyricsTrack != null,
        )
    val isLyricsPaneVisible by remember {
        derivedStateOf { isPlayerVisible && lyricsProgress.value > 0.05f }
    }
    LaunchedEffect(artworkUrl) {
        if (artworkUrl == null) {
            accentColor = PlayerDefaultAccent
            return@LaunchedEffect
        }
        accentColor =
            withContext(Dispatchers.IO) {
                extractArtworkAccent(context, artworkUrl) ?: PlayerDefaultAccent
            }
    }

    val effectivePosProvider: () -> Long =
        remember(positionProvider, livePositionMs) {
            positionProvider ?: { livePositionMs }
        }

    val lyricsDragStartQueueRef = remember { floatArrayOf(0f) }
    val queueDragStartLyricsRef = remember { floatArrayOf(0f) }

    fun animateLyricsTo(
        target: Float,
        restoreQueueTo: Float = 0f,
    ) {
        lyricsDragJob.value?.cancel()
        lyricsDragJob.value = null
        queueDragJob.value?.cancel()
        queueDragJob.value = null
        scope.launch {
            val clamped = target.coerceIn(0f, 1f)
            val queueTarget = if (clamped > 0f) 0f else restoreQueueTo.coerceIn(0f, 1f)
            if (reducedMotion) {
                if (queueProgress.value != queueTarget) queueProgress.snapTo(queueTarget)
                lyricsProgress.snapTo(clamped)
            } else {
                if (queueProgress.value != queueTarget) {
                    launch {
                        queueProgress.animateTo(
                            targetValue = queueTarget,
                            animationSpec = AnsimuzMotion.PanelExpandSpring,
                        )
                    }
                }
                launch {
                    lyricsProgress.animateTo(
                        targetValue = clamped,
                        animationSpec = AnsimuzMotion.PanelExpandSpring,
                    )
                }
            }
        }
    }

    fun animateQueueTo(
        target: Float,
        restoreLyricsTo: Float = 0f,
    ) {
        queueDragJob.value?.cancel()
        queueDragJob.value = null
        lyricsDragJob.value?.cancel()
        lyricsDragJob.value = null
        scope.launch {
            val clamped = target.coerceIn(0f, 1f)
            val lyricsTarget = if (clamped > 0f) 0f else restoreLyricsTo.coerceIn(0f, 1f)
            if (reducedMotion) {
                if (lyricsProgress.value != lyricsTarget) lyricsProgress.snapTo(lyricsTarget)
                queueProgress.snapTo(clamped)
            } else {
                if (lyricsProgress.value != lyricsTarget) {
                    launch {
                        lyricsProgress.animateTo(
                            targetValue = lyricsTarget,
                            animationSpec = AnsimuzMotion.PanelExpandSpring,
                        )
                    }
                }
                launch {
                    queueProgress.animateTo(
                        targetValue = clamped,
                        animationSpec = AnsimuzMotion.PanelExpandSpring,
                    )
                }
            }
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val heroCollapsedArtShape =
        remember {
            RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = 40.dp, bottomEnd = 40.dp)
        }
    val heroCompactArtShape = remember { RoundedCornerShape(10.dp) }

    Surface(
        color = colorScheme.background,
        contentColor = colorScheme.onSurface,
        modifier =
            modifier
                .fillMaxSize()
                .testTag("full_player"),
    ) {
        val density = LocalDensity.current
        val containerSize = LocalWindowInfo.current.containerSize
        val totalHeight =
            with(density) {
                if (containerSize.height > 0) containerSize.height.toDp() else 720.dp
            }
        val fullWidthDp =
            with(density) {
                if (containerSize.width > 0) containerSize.width.toDp() else 360.dp
            }
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(colorScheme.background),
        ) {
            val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

            val gapDp = 10.dp
            val controlsCardHeight =
                if (playback.state == PlaybackState.ERROR && playback.lastError != null) {
                    258.dp
                } else {
                    212.dp
                }
            val lyricsCollapsedHeight = 68.dp + navBottom
            val compactHeaderHeight = statusTop + 68.dp
            val heroHeightCollapsed =
                (totalHeight - controlsCardHeight - lyricsCollapsedHeight - gapDp * 2)
                    .coerceAtLeast(180.dp)
            val expandedCenterHeight =
                (totalHeight - compactHeaderHeight - lyricsCollapsedHeight - gapDp * 2)
                    .coerceAtLeast(controlsCardHeight)

            val gapPx = with(density) { gapDp.roundToPx() }
            val controlsCardHeightPx = with(density) { controlsCardHeight.roundToPx() }
            val lyricsCollapsedHeightPx = with(density) { lyricsCollapsedHeight.roundToPx() }
            val compactHeaderHeightPx = with(density) { compactHeaderHeight.roundToPx() }
            val heroHeightCollapsedPx = with(density) { heroHeightCollapsed.roundToPx() }
            val expandedCenterHeightPx = with(density) { expandedCenterHeight.roundToPx() }
            val maxLyricsHeightPx =
                (
                    with(density) { totalHeight.roundToPx() } - compactHeaderHeightPx -
                        controlsCardHeightPx -
                        gapPx * 2
                ).coerceAtLeast(lyricsCollapsedHeightPx)
            val dragRangePx =
                (expandedCenterHeightPx - controlsCardHeightPx)
                    .toFloat()
                    .coerceAtLeast(1f)

            // Single-artwork shared-element geometry. The artwork is laid out in
            // Layout phase (never triggering Composition or non-uniform scaling).
            val fullWidthPx = with(density) { fullWidthDp.toPx().coerceAtLeast(1f) }
            val heroCollapsedPxFloat = with(density) { heroHeightCollapsed.toPx().coerceAtLeast(1f) }
            val targetArtSizePx = with(density) { 48.dp.toPx() }
            val targetArtXPx = with(density) { 16.dp.toPx() }
            val targetArtYPx = with(density) { (statusTop + 10.dp).toPx() }
            var lastReportedHeroBounds by remember { mutableStateOf<Rect?>(null) }

            // Top container holds:
            // (a) Single GPU-morphed artwork (full-bleed hero -> shrinking card -> 48dp thumbnail)
            // (b) Top frosted controls fading out as artwork shrinks
            // (c) Compact title/artist/buttons gliding into the horizontal row beside the artwork
            Box(
                modifier = Modifier.fillMaxSize(),
            ) {
                // Layout-phase sizing & stacking of Header spacer, Pager, and Lyrics card:
                // skips Composition completely on every animation/drag frame.
                Layout(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(colorScheme.background),
                    content = {
                        // Child 0: Header vertical spacer reserving height for the morphed header & vertical drag gesture.
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .pointerInput(onDismiss, onDragDelta, onDragEnd, dragRangePx) {
                                        val velocityTracker = VelocityTracker()
                                        var totalDrag = 0f
                                        var dragMode = HEADER_DRAG_DISMISS
                                        var dragProgress = 0f
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                totalDrag = 0f
                                                velocityTracker.resetTracking()
                                                when {
                                                    lyricsProgress.value > 0.01f -> {
                                                        dragMode = HEADER_DRAG_LYRICS
                                                        dragProgress = lyricsProgress.value
                                                    }
                                                    queueProgress.value > 0.01f -> {
                                                        dragMode = HEADER_DRAG_QUEUE
                                                        dragProgress = queueProgress.value
                                                    }
                                                    else -> {
                                                        dragMode = HEADER_DRAG_DISMISS
                                                        dragProgress = 0f
                                                    }
                                                }
                                            },
                                            onDragEnd = {
                                                val velY = velocityTracker.calculateVelocity().y
                                                when (dragMode) {
                                                    HEADER_DRAG_LYRICS -> {
                                                        val target =
                                                            if (velY > 450f ||
                                                                lyricsProgress.value < 0.72f
                                                            ) {
                                                                0f
                                                            } else {
                                                                1f
                                                            }
                                                        animateLyricsTo(target)
                                                    }
                                                    HEADER_DRAG_QUEUE -> {
                                                        val target =
                                                            if (velY > 450f ||
                                                                queueProgress.value < 0.72f
                                                            ) {
                                                                0f
                                                            } else {
                                                                1f
                                                            }
                                                        animateQueueTo(target)
                                                    }
                                                    else -> {
                                                        if (onDragEnd != null) {
                                                            onDragEnd(velY)
                                                        } else if (totalDrag > 100f || velY > 600f) {
                                                            onDismiss()
                                                        }
                                                    }
                                                }
                                            },
                                            onDragCancel = {
                                                when (dragMode) {
                                                    HEADER_DRAG_LYRICS ->
                                                        animateLyricsTo(if (lyricsProgress.value > 0.5f) 1f else 0f)
                                                    HEADER_DRAG_QUEUE ->
                                                        animateQueueTo(if (queueProgress.value > 0.5f) 1f else 0f)
                                                    else -> onDragEnd?.invoke(0f)
                                                }
                                            },
                                            onVerticalDrag = { change, dragAmount ->
                                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                                totalDrag += dragAmount
                                                when (dragMode) {
                                                    HEADER_DRAG_LYRICS -> {
                                                        change.consume()
                                                        dragProgress =
                                                            (dragProgress - dragAmount / dragRangePx).coerceIn(0f, 1f)
                                                        lyricsDragJob.value?.cancel()
                                                        lyricsDragJob.value =
                                                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                                                lyricsProgress.snapTo(dragProgress)
                                                            }
                                                    }
                                                    HEADER_DRAG_QUEUE -> {
                                                        change.consume()
                                                        dragProgress =
                                                            (dragProgress - dragAmount / dragRangePx).coerceIn(0f, 1f)
                                                        queueDragJob.value?.cancel()
                                                        queueDragJob.value =
                                                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                                                queueProgress.snapTo(dragProgress)
                                                            }
                                                    }
                                                    else -> onDragDelta?.invoke(dragAmount)
                                                }
                                            },
                                        )
                                    },
                        )

                        // Child 1: Horizontally-sliding Queue (page 0, left) <-> Controls (page 1, right).
                        HorizontalPager(
                            state = pagerState,
                            beyondViewportPageCount = if (preloadQueuePage) 1 else 0,
                            modifier = Modifier.fillMaxWidth(),
                        ) { page ->
                            if (page == PAGE_QUEUE) {
                                InlineQueueCard(
                                    queue = queue,
                                    expandProgressProvider = queuePProvider,
                                    dragRangePx = dragRangePx,
                                    onDragStart = {
                                        queueDragStartLyricsRef[0] = lyricsProgress.value
                                    },
                                    onDragDelta = { dragAmount ->
                                        val next = (queueProgress.value - dragAmount / dragRangePx).coerceIn(0f, 1f)
                                        val startLyrics = queueDragStartLyricsRef[0]
                                        queueDragJob.value?.cancel()
                                        if (startLyrics > 0f) {
                                            val nextLyrics = (startLyrics * (1f - next)).coerceIn(0f, 1f)
                                            lyricsDragJob.value?.cancel()
                                            queueDragJob.value =
                                                scope.launch {
                                                    queueProgress.snapTo(next)
                                                    lyricsProgress.snapTo(nextLyrics)
                                                }
                                        } else {
                                            queueDragJob.value = scope.launch { queueProgress.snapTo(next) }
                                        }
                                    },
                                    onDragEnd = { velY ->
                                        val target =
                                            when {
                                                velY < -450f -> 1f
                                                velY > 450f -> 0f
                                                queueProgress.value >= 0.42f -> 1f
                                                else -> 0f
                                            }
                                        animateQueueTo(target, restoreLyricsTo = queueDragStartLyricsRef[0])
                                    },
                                    onToggleExpand = {
                                        animateQueueTo(if (queueProgress.value < 0.5f) 1f else 0f)
                                    },
                                    onBackToControls = {
                                        scope.launch {
                                            if (reducedMotion) {
                                                pagerState.scrollToPage(PAGE_CONTROLS)
                                            } else {
                                                pagerState.animateScrollToPage(PAGE_CONTROLS)
                                            }
                                        }
                                    },
                                    onPlayEntry = { queueId ->
                                        if (onPlayQueueEntry != null) {
                                            onPlayQueueEntry(queueId)
                                        } else {
                                            onOpenQueue()
                                        }
                                    },
                                    onRemoveEntry = { queueId -> onRemoveQueueEntry?.invoke(queueId) },
                                    onMoveEntry = onMoveQueueEntry,
                                    onClearQueue = onClearQueue,
                                )
                            } else {
                                ControlsCard(
                                    headerExpandProgressProvider = expandPProvider,
                                    playback = playback,
                                    queue = queue,
                                    durationMs = durationMs,
                                    accentColor = accentColor,
                                    isBuffering = isBuffering,
                                    positionProvider = effectivePosProvider,
                                    onTitleSlotLocalOffsetChanged = { offsetYInCard ->
                                        controlsTitleSlotOffsetY = offsetYInCard
                                    },
                                    onOpenInlineQueue = {
                                        haptics.performSubtleTick()
                                        scope.launch {
                                            if (reducedMotion) {
                                                pagerState.scrollToPage(PAGE_QUEUE)
                                            } else {
                                                pagerState.animateScrollToPage(PAGE_QUEUE)
                                            }
                                        }
                                    },
                                    isLiked = isCurrentLiked,
                                    onLikeClick = {
                                        haptics.performSubtleTick()
                                        onToggleLike()
                                    },
                                    onSeekTo = onSeekTo,
                                    onToggleShuffle = {
                                        haptics.performSubtleTick()
                                        onToggleShuffle()
                                    },
                                    onPrevious = {
                                        haptics.performSubtleTick()
                                        onPrevious()
                                    },
                                    onTogglePlayPause = {
                                        haptics.performSubtleTick()
                                        onTogglePlayPause()
                                    },
                                    onNext = {
                                        haptics.performSubtleTick()
                                        onNext()
                                    },
                                    onCycleRepeat = {
                                        haptics.performSubtleTick()
                                        onCycleRepeat()
                                    },
                                    onRetryCurrent = onRetryCurrent,
                                )
                            }
                        }

                        // Child 2: Expandable bottom "Lyrics" card.
                        Surface(
                            color = colorScheme.surface,
                            shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp)
                                    .pointerInput(dragRangePx) {
                                        val velocityTracker = VelocityTracker()
                                        var dragLyricsProgress = 0f
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                dragLyricsProgress = lyricsProgress.value
                                                lyricsDragStartQueueRef[0] = queueProgress.value
                                                velocityTracker.resetTracking()
                                            },
                                            onDragEnd = {
                                                val velY = velocityTracker.calculateVelocity().y
                                                val target =
                                                    when {
                                                        velY < -450f -> 1f
                                                        velY > 450f -> 0f
                                                        lyricsProgress.value >= 0.45f -> 1f
                                                        else -> 0f
                                                    }
                                                animateLyricsTo(target, restoreQueueTo = lyricsDragStartQueueRef[0])
                                            },
                                            onDragCancel = {
                                                val target = if (lyricsProgress.value >= 0.5f) 1f else 0f
                                                animateLyricsTo(target, restoreQueueTo = lyricsDragStartQueueRef[0])
                                            },
                                            onVerticalDrag = { change, dragAmount ->
                                                change.consume()
                                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                                dragLyricsProgress =
                                                    (dragLyricsProgress - dragAmount / dragRangePx).coerceIn(
                                                        0f,
                                                        1f,
                                                    )
                                                val next = dragLyricsProgress
                                                val startQueue = lyricsDragStartQueueRef[0]
                                                lyricsDragJob.value?.cancel()
                                                if (startQueue > 0f) {
                                                    val nextQueue = (startQueue * (1f - next)).coerceIn(0f, 1f)
                                                    queueDragJob.value?.cancel()
                                                    lyricsDragJob.value =
                                                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                                            lyricsProgress.snapTo(next)
                                                            queueProgress.snapTo(nextQueue)
                                                        }
                                                } else {
                                                    lyricsDragJob.value =
                                                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                                            lyricsProgress.snapTo(next)
                                                        }
                                                }
                                            },
                                        )
                                    },
                        ) {
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .navigationBarsPadding(),
                            ) {
                                // Subtle pull handle always composed
                                // GPU alpha only avoids mid-drag relayout.
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(top = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .width(36.dp)
                                                .height(4.dp)
                                                .graphicsLayer {
                                                    val lp = lyricsPProvider()
                                                    alpha = (0.22f * lp).coerceIn(0f, 0.25f)
                                                }.clip(RoundedCornerShape(2.dp))
                                                .background(colorScheme.onSurface),
                                    )
                                }

                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                            ) { animateLyricsTo(if (lyricsPProvider() < 0.5f) 1f else 0f) }
                                            .padding(
                                                start = 24.dp,
                                                end = 20.dp,
                                                top = 10.dp,
                                                bottom = 12.dp,
                                            ),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Lyrics",
                                            style = LocalAnsimuzTypography.current.panelHeaderTitle,
                                            color = colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                        AnimatedVisibility(
                                            visible = collapsedLyricsStatus.visible,
                                            enter =
                                                if (reducedMotion) {
                                                    EnterTransition.None
                                                } else {
                                                    fadeIn(animationSpec = AnsimuzMotion.standardTween()) +
                                                        expandVertically(
                                                            animationSpec = AnsimuzMotion.sizeChangeSpring(),
                                                        )
                                                },
                                            exit =
                                                if (reducedMotion) {
                                                    ExitTransition.None
                                                } else {
                                                    fadeOut(animationSpec = AnsimuzMotion.exitTween()) +
                                                        shrinkVertically(
                                                            animationSpec = AnsimuzMotion.sizeChangeSpring(),
                                                        )
                                                },
                                        ) {
                                            Text(
                                                text = collapsedLyricsStatus.text,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                modifier =
                                                    Modifier.graphicsLayer {
                                                        val lp = lyricsPProvider()
                                                        alpha = (1f - lp * 2.6f).coerceIn(0f, 1f)
                                                    },
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(38.dp)
                                                .clip(CircleShape)
                                                .background(colorScheme.surfaceVariant)
                                                .semantics {
                                                    contentDescription =
                                                        if (lyricsPProvider() > 0.5f) {
                                                            "Collapse lyrics"
                                                        } else {
                                                            "Expand lyrics"
                                                        }
                                                },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = AnsimuzIcons.ExpandDiagonal,
                                            contentDescription = null,
                                            tint = colorScheme.onSurface,
                                            modifier =
                                                Modifier
                                                    .size(18.dp)
                                                    .graphicsLayer {
                                                        alpha = if (lyricsPProvider() > 0.5f) 0f else 1f
                                                    },
                                        )
                                        Icon(
                                            imageVector = AnsimuzIcons.ChevronDown,
                                            contentDescription = null,
                                            tint = colorScheme.onSurface,
                                            modifier =
                                                Modifier
                                                    .size(18.dp)
                                                    .graphicsLayer {
                                                        alpha = if (lyricsPProvider() > 0.5f) 1f else 0f
                                                    },
                                        )
                                    }
                                }

                                // Expanded lyrics pane content (always composed & GPU alpha fade only).
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .weight(1f)
                                            .graphicsLayer {
                                                val lp = lyricsPProvider()
                                                alpha = ((lp - 0.15f) / 0.85f).coerceIn(0f, 1f)
                                            },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AnsimuzLyricsPanelContent(
                                        uiState = matchedLyricsState,
                                        isPaneVisible = isLyricsPaneVisible,
                                        isLifecycleStarted = isLyricsLifecycleStarted,
                                        isPlaying = playback.isPlaying && playback.state == PlaybackState.PLAYING,
                                        durationMs = durationMs,
                                        positionProvider = effectivePosProvider,
                                        onSeekTo = onSeekTo,
                                    )
                                }
                            }
                        }
                    },
                ) { measurables, constraints ->
                    val p = expandPProvider()
                    val qp = queuePProvider()
                    val curHeaderPx =
                        (heroHeightCollapsedPx + (compactHeaderHeightPx - heroHeightCollapsedPx) * p)
                            .roundToInt()
                            .coerceAtLeast(0)
                    val curPagerPx =
                        (controlsCardHeightPx + (expandedCenterHeightPx - controlsCardHeightPx) * qp)
                            .roundToInt()
                            .coerceAtLeast(0)
                    val headerPlaceable =
                        measurables[0].measure(
                            Constraints.fixed(constraints.maxWidth, curHeaderPx),
                        )
                    val pagerPlaceable =
                        measurables[1].measure(
                            Constraints.fixed(constraints.maxWidth, curPagerPx),
                        )
                    val lyricsPlaceable =
                        measurables[2].measure(
                            Constraints.fixed(constraints.maxWidth, maxLyricsHeightPx),
                        )
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        headerPlaceable.placeRelative(0, 0)
                        pagerPlaceable.placeRelative(0, curHeaderPx + gapPx)
                        lyricsPlaceable.placeRelative(0, curHeaderPx + gapPx + curPagerPx + gapPx)
                    }
                }

                // Single shared artwork: continuously resizes & glides in Layout phase
                // from full-bleed hero (p=0) -> mid-flight card -> 48dp square thumbnail (p=1).
                Box(
                    modifier =
                        Modifier
                            .layout { measurable, constraints ->
                                val ep = expandPProvider()
                                val curW =
                                    (fullWidthPx + (targetArtSizePx - fullWidthPx) * ep)
                                        .roundToInt()
                                        .coerceAtLeast(1)
                                val curH =
                                    (heroCollapsedPxFloat + (targetArtSizePx - heroCollapsedPxFloat) * ep)
                                        .roundToInt()
                                        .coerceAtLeast(1)
                                val curX = (targetArtXPx * ep).roundToInt()
                                val curY = (targetArtYPx * ep).roundToInt()
                                val placeable = measurable.measure(Constraints.fixed(curW, curH))
                                layout(constraints.maxWidth, constraints.maxHeight) {
                                    placeable.placeRelative(curX, curY)
                                }
                            }.onGloballyPositioned { coords ->
                                if (coords.isAttached && isPlayerVisible && expandPProvider() < 0.02f) {
                                    val bounds = coords.boundsInRoot()
                                    if (bounds.width > 0f &&
                                        bounds.height > 0f &&
                                        bounds.top <= 4f &&
                                        lastReportedHeroBounds != bounds
                                    ) {
                                        lastReportedHeroBounds = bounds
                                        onHeroArtworkBoundsChanged?.invoke(bounds)
                                    }
                                }
                            }.graphicsLayer {
                                val ep = expandPProvider()
                                alpha = if (hideHeroArtworkProvider?.invoke() ?: hideHeroArtwork) 0f else 1f
                                shape =
                                    when {
                                        ep <= 0.001f -> heroCollapsedArtShape
                                        ep >= 0.999f -> heroCompactArtShape
                                        else -> {
                                            val topCorner = lerp(0.dp, 10.dp, ep)
                                            val bottomCorner = lerp(40.dp, 10.dp, ep)
                                            RoundedCornerShape(
                                                topStart = topCorner,
                                                topEnd = topCorner,
                                                bottomStart = bottomCorner,
                                                bottomEnd = bottomCorner,
                                            )
                                        }
                                    }
                                clip = true
                            }.background(colorScheme.surface),
                ) {
                    AnsimuzArtwork(
                        url = artworkUrl,
                        contentDescription = title,
                        sizeTier = ArtworkSizeTier.HERO,
                        shape = RectangleShape,
                        placeholderIcon = AnsimuzIcons.MusicNote,
                        placeholderIconSize = 72.dp,
                        containerColor = colorScheme.surface,
                        iconTint = colorScheme.onSurfaceVariant,
                        crossfade = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Top frosted hero controls (always composed & GPU alpha fade only).
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(124.dp)
                            .graphicsLayer {
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                                alpha = (1f - expandPProvider() * 2.1f).coerceIn(0f, 1f)
                            }.background(
                                Brush.verticalGradient(
                                    colors =
                                        listOf(
                                            Color.Black.copy(alpha = 0.42f),
                                            Color.Transparent,
                                        ),
                                ),
                            ),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassCircleButton(
                            onClick = onDismiss,
                            contentDescription = "Close player",
                            icon = AnsimuzIcons.ChevronDown,
                        )
                        Box {
                            GlassCircleButton(
                                onClick = { expandedMenuOpen = true },
                                contentDescription = "Song options",
                                icon = AnsimuzIcons.MoreHoriz,
                            )
                            val removeFromCacheEnabledExpanded =
                                rememberRemoveFromCacheEnabled(
                                    menuOpen = expandedMenuOpen,
                                    isCached = isCurrentCached,
                                )
                            CatalogOptionsMenu(
                                expanded = expandedMenuOpen,
                                onRemoveFromCache = onRemoveCurrentFromCache,
                                removeFromCacheEnabled = removeFromCacheEnabledExpanded,
                                onAbout = { showSongAbout = true },
                                onDismissRequest = { expandedMenuOpen = false },
                            )
                        }
                    }
                }

                // Compact header action buttons (always composed & GPU alpha fade only).
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(compactHeaderHeight)
                            .statusBarsPadding()
                            .padding(end = 12.dp)
                            .graphicsLayer {
                                alpha = ((expandPProvider() - 0.18f) / 0.62f).coerceIn(0f, 1f)
                            },
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            if (lyricsProgress.value > 0.05f) animateLyricsTo(0f)
                            if (queueProgress.value > 0.05f) animateQueueTo(0f)
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = AnsimuzIcons.ChevronDown,
                            contentDescription = "Collapse expanded panel",
                            tint = colorScheme.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { compactMenuOpen = true },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = AnsimuzIcons.MoreHoriz,
                                contentDescription = "Song options",
                                tint = colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        val removeFromCacheEnabledCompact =
                            rememberRemoveFromCacheEnabled(
                                menuOpen = compactMenuOpen,
                                isCached = isCurrentCached,
                            )
                        CatalogOptionsMenu(
                            expanded = compactMenuOpen,
                            onRemoveFromCache = onRemoveCurrentFromCache,
                            removeFromCacheEnabled = removeFromCacheEnabledCompact,
                            onAbout = { showSongAbout = true },
                            onDismissRequest = { compactMenuOpen = false },
                        )
                    }
                }

                // ONE single GPU-transformed song title + artist node gliding continuously
                // from the Controls card center slot right up beside the 48dp artwork.
                // Reads progress purely inside graphicsLayer so zero relayout/recomposition occurs!
                val compactTitleX = with(density) { 76.dp.toPx() }
                val compactTitleY = with(density) { (statusTop + 11.dp).toPx() }
                val fixedTitleWidthDp = (fullWidthDp - 160.dp).coerceAtLeast(120.dp)
                val titleWidthPx = with(density) { fixedTitleWidthDp.toPx() }
                val controlsCardBaseTopPx = with(density) { (heroHeightCollapsed + gapDp).toPx() }
                val fallbackSlotOffsetYPx = with(density) { 20.dp.toPx() }

                Column(
                    modifier =
                        Modifier
                            .width(fixedTitleWidthDp)
                            .height(54.dp)
                            .graphicsLayer {
                                val ep = expandPProvider()
                                val qw = queuePageWeightProvider()
                                val startTitleX = (fullWidthPx - titleWidthPx) * 0.5f
                                val slotOffsetY =
                                    if (controlsTitleSlotOffsetY.isNaN()) {
                                        fallbackSlotOffsetYPx
                                    } else {
                                        controlsTitleSlotOffsetY
                                    }
                                val startTitleY = controlsCardBaseTopPx + slotOffsetY
                                val pagerSlideX = (qw * fullWidthPx) * (1f - ep)
                                val sc = 1f - 0.14f * ep
                                transformOrigin = TransformOrigin(0f, 0f)
                                translationX = (startTitleX + (compactTitleX - startTitleX) * ep) + pagerSlideX
                                translationY = startTitleY + (compactTitleY - startTitleY) * ep
                                scaleX = sc
                                scaleY = sc
                                alpha = if (ep > 0.01f) 1f else (1f - qw * 1.4f).coerceIn(0f, 1f)
                            },
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.Start,
                ) {
                    Text(
                        text = title,
                        style = LocalAnsimuzTypography.current.playerHeroTitle,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier =
                            Modifier.graphicsLayer {
                                val ep = expandPProvider()
                                val centerOffset = ((titleWidthPx - size.width) * 0.5f).coerceAtLeast(0f)
                                translationX = centerOffset * (1f - ep)
                            },
                    )
                    if (artist.isNotBlank()) {
                        val canOpenArtist =
                            onArtistClick != null &&
                                !(activeEntry == null && artist == "YouTube Music")
                        val artistInteraction = remember { MutableInteractionSource() }
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier =
                                Modifier
                                    .graphicsLayer {
                                        val ep = expandPProvider()
                                        val centerOffset = ((titleWidthPx - size.width) * 0.5f).coerceAtLeast(0f)
                                        translationX = centerOffset * (1f - ep)
                                    }.clip(RoundedCornerShape(6.dp))
                                    .then(
                                        if (canOpenArtist) {
                                            Modifier.clickable(
                                                interactionSource = artistInteraction,
                                                indication = null,
                                            ) {
                                                haptics.performSubtleTick()
                                                onArtistClick()
                                            }
                                        } else {
                                            Modifier
                                        },
                                    ).padding(vertical = 1.dp),
                        )
                    }
                }
            }

            if (showSongAbout && activeEntry != null) {
                val videoId =
                    activeEntry.mediaId?.takeIf { it.isNotBlank() }
                        ?: SongAboutParser.extractYouTubeVideoId(activeEntry.sourceUrl)
                AboutSongDialog(
                    title = title,
                    subtitle = artist.takeIf { it.isNotBlank() },
                    artworkUrl = artworkUrl,
                    videoId = videoId,
                    initialAlbum = activeEntry.album,
                    onLoadSongAbout = onLoadSongAbout,
                    onDismiss = { showSongAbout = false },
                )
            }
        }
    }
}

@Composable
private fun GlassCircleButton(
    onClick: () -> Unit,
    contentDescription: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        color = Color.White.copy(alpha = 0.18f),
        shape = CircleShape,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
        modifier =
            Modifier
                .size(40.dp)
                .pressScale(interactionSource, pressedScale = 0.9f)
                .clip(CircleShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ControlsCard(
    headerExpandProgressProvider: () -> Float,
    playback: PlaybackSnapshot,
    queue: QueueSnapshot,
    durationMs: Long,
    accentColor: Color,
    isBuffering: Boolean,
    positionProvider: () -> Long,
    onTitleSlotLocalOffsetChanged: (Float) -> Unit,
    onOpenInlineQueue: () -> Unit,
    isLiked: Boolean,
    onLikeClick: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onCycleRepeat: () -> Unit,
    onRetryCurrent: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isDark = colorScheme.background.luminance() < 0.5f
    val reducedMotion = rememberReducedMotion()
    var cardCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var slotCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var lastReportedLocalTop by remember { mutableFloatStateOf(Float.NaN) }

    fun reportSlotOffsetIfReady() {
        val card = cardCoords ?: return
        val slot = slotCoords ?: return
        if (!card.isAttached || !slot.isAttached) return
        val localTop = card.localBoundingBoxOf(slot, clipBounds = false).top
        val changed = lastReportedLocalTop.isNaN() || abs(localTop - lastReportedLocalTop) > 0.5f
        if (localTop >= 0f && changed) {
            lastReportedLocalTop = localTop
            onTitleSlotLocalOffsetChanged(localTop)
        }
    }

    val shuffleTint by animateColorAsState(
        targetValue = if (queue.shuffleEnabled) colorScheme.onSurface else colorScheme.onSurfaceVariant,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "shuffle_tint",
    )
    val repeatTint by animateColorAsState(
        targetValue = if (queue.repeatMode == RepeatMode.OFF) colorScheme.onSurfaceVariant else colorScheme.onSurface,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "repeat_tint",
    )
    val likeTint by animateColorAsState(
        targetValue = if (isLiked) colorScheme.primary else colorScheme.onSurfaceVariant,
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "like_tint",
    )
    val formatDisplay =
        remember(
            playback.detectedMimeType,
            playback.detectedCodecs,
            playback.detectedSampleRateHz,
            playback.detectedBitrate,
            playback.detectedChannelCount,
        ) {
            AudioFormatMetadata.resolve(playback)
        }
    Surface(
        color = colorScheme.surface,
        shape = RoundedCornerShape(36.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp)
                .onPlaced { coords ->
                    cardCoords = coords
                    reportSlotOffsetIfReady()
                },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Spacer(Modifier.height(6.dp))

            // Symmetric header: Queue (left) - Title/Artist (center) - Like (right)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onOpenInlineQueue,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.QueueMusic,
                        contentDescription = "Open queue",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(54.dp)
                            .onPlaced { coords ->
                                slotCoords = coords
                                reportSlotOffsetIfReady()
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    // Only the ANSImuz logo renders here
                    // Draw-phase transform reads expand progress without recomposing.
                    StaticBrandLogo(
                        assetName = if (isDark) "images/logo_dark.json" else "images/logo_light.json",
                        contentDescription = null,
                        modifier =
                            Modifier
                                .requiredSize(72.dp)
                                .graphicsLayer {
                                    val ep = headerExpandProgressProvider().coerceIn(0f, 1f)
                                    val logoAlpha = ((ep - 0.25f) / 0.75f).coerceIn(0f, 1f)
                                    alpha = logoAlpha
                                    translationY = 10f
                                    val sc = 0.8f + 0.2f * logoAlpha
                                    scaleX = sc
                                    scaleY = sc
                                }.semantics {
                                    if (headerExpandProgressProvider() > 0.5f) {
                                        contentDescription = "ANSImuz"
                                    }
                                },
                    )
                }
                IconButton(
                    onClick = onLikeClick,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = if (isLiked) AnsimuzIcons.HeartBroken else AnsimuzIcons.Heart,
                        contentDescription = if (isLiked) "Unlike track" else "Like track",
                        tint = likeTint,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            ControlsProgressSection(
                durationMs = durationMs,
                accentColor = accentColor,
                positionProvider = positionProvider,
                formatDisplay = formatDisplay,
                streamGeneration = playback.streamGeneration,
                onSeekTo = onSeekTo,
            )

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onToggleShuffle) {
                    Icon(
                        imageVector = AnsimuzIcons.Shuffle,
                        contentDescription = if (queue.shuffleEnabled) "Shuffle on" else "Shuffle off",
                        tint = shuffleTint,
                        modifier = Modifier.size(21.dp),
                    )
                }

                val prevInteraction = remember { MutableInteractionSource() }
                Surface(
                    color = colorScheme.surfaceVariant,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .size(50.dp)
                            .pressScale(prevInteraction, pressedScale = 0.9f)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = prevInteraction,
                                indication = null,
                                onClick = onPrevious,
                            ),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = AnsimuzIcons.SkipPrevious,
                            contentDescription = "Previous track",
                            tint = colorScheme.onSurface,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                val playInteraction = remember { MutableInteractionSource() }
                Surface(
                    color = colorScheme.outline,
                    shape = RoundedCornerShape(25.dp),
                    modifier =
                        Modifier
                            .width(78.dp)
                            .height(50.dp)
                            .pressScale(playInteraction, pressedScale = 0.92f)
                            .clip(RoundedCornerShape(25.dp))
                            .clickable(
                                interactionSource = playInteraction,
                                indication = null,
                                onClick = onTogglePlayPause,
                            ),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = colorScheme.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        } else {
                            Icon(
                                imageVector = if (playback.isPlaying) AnsimuzIcons.Pause else AnsimuzIcons.Play,
                                contentDescription = if (playback.isPlaying) "Pause" else "Play",
                                tint = colorScheme.onSurface,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }

                val nextInteraction = remember { MutableInteractionSource() }
                Surface(
                    color = colorScheme.surfaceVariant,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .size(50.dp)
                            .pressScale(nextInteraction, pressedScale = 0.9f)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = nextInteraction,
                                indication = null,
                                onClick = onNext,
                            ),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = AnsimuzIcons.SkipNext,
                            contentDescription = "Next track",
                            tint = if (queue.hasNext) colorScheme.onSurface else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Box(
                    modifier =
                        Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onCycleRepeat),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.Repeat,
                        contentDescription = "Repeat mode: ${queue.repeatMode.name}",
                        tint = repeatTint,
                        modifier = Modifier.size(21.dp),
                    )
                    if (queue.repeatMode == RepeatMode.ONE) {
                        Text(
                            text = "1",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurface,
                            modifier =
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 8.dp, end = 8.dp),
                        )
                    }
                }
            }

            if (playback.state == PlaybackState.ERROR && playback.lastError != null) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(colorScheme.surfaceVariant)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = playback.lastError.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRetryCurrent) {
                        Text("Retry", color = colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineQueueCard(
    queue: QueueSnapshot,
    expandProgressProvider: () -> Float,
    dragRangePx: Float,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    onToggleExpand: () -> Unit,
    onBackToControls: () -> Unit,
    onPlayEntry: (String) -> Unit,
    onRemoveEntry: (String) -> Unit,
    onMoveEntry: ((Int, Int) -> Unit)?,
    onClearQueue: (() -> Unit)?,
) {
    val baseDisplayQueue =
        remember(queue.entries, queue.currentIndex) {
            queue.displayEntries()
        }
    val reorderState = remember { QueueReorderState() }
    val displayQueue = rememberQueueReorderEntries(baseDisplayQueue, reorderState)
    val activeQueueId = queue.currentEntry?.queueId
    val listState = rememberLazyListState()
    var previousActiveQueueId by remember { mutableStateOf(activeQueueId) }
    LaunchedEffect(activeQueueId) {
        if (previousActiveQueueId != activeQueueId) {
            previousActiveQueueId = activeQueueId
            if (baseDisplayQueue.isNotEmpty()) {
                listState.scrollToItem(0)
            }
        }
    }
    QueueReorderAutoScrollEffect(
        state = reorderState,
        listState = listState,
        entryCount = baseDisplayQueue.size,
    )
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surface,
        shape = RoundedCornerShape(36.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            // Pull handle & header support smooth vertical drag to expand/collapse Queue.
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .pointerInput(dragRangePx) {
                            val velocityTracker = VelocityTracker()
                            detectVerticalDragGestures(
                                onDragStart = {
                                    velocityTracker.resetTracking()
                                    onDragStart()
                                },
                                onDragEnd = { onDragEnd(velocityTracker.calculateVelocity().y) },
                                onDragCancel = { onDragEnd(0f) },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    onDragDelta(dragAmount)
                                },
                            )
                        }.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onToggleExpand,
                        ),
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .width(34.dp)
                                .height(4.dp)
                                .graphicsLayer {
                                    alpha = (0.18f + 0.14f * expandProgressProvider()).coerceIn(0f, 0.35f)
                                }.clip(RoundedCornerShape(2.dp))
                                .background(colorScheme.onSurface),
                    )
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = "Up next",
                            style = LocalAnsimuzTypography.current.panelHeaderTitle,
                            color = colorScheme.onSurface,
                        )
                        Text(
                            text = if (displayQueue.isEmpty()) "Queue is empty" else "${displayQueue.size} tracks",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (queue.entries.isNotEmpty() && onClearQueue != null) {
                            TextButton(
                                onClick = onClearQueue,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Text(
                                    "Clear",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = onToggleExpand,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(16.dp)
                                        .semantics {
                                            contentDescription =
                                                if (expandProgressProvider() > 0.5f) {
                                                    "Collapse queue"
                                                } else {
                                                    "Expand queue"
                                                }
                                        },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = AnsimuzIcons.ExpandDiagonal,
                                    contentDescription = null,
                                    tint = colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier
                                            .size(16.dp)
                                            .graphicsLayer {
                                                alpha = if (expandProgressProvider() > 0.5f) 0f else 1f
                                            },
                                )
                                Icon(
                                    imageVector = AnsimuzIcons.ChevronDown,
                                    contentDescription = null,
                                    tint = colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier
                                            .size(16.dp)
                                            .graphicsLayer {
                                                alpha = if (expandProgressProvider() > 0.5f) 1f else 0f
                                            },
                                )
                            }
                        }
                        IconButton(
                            onClick = onBackToControls,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = AnsimuzIcons.Close,
                                contentDescription = "Back to controls",
                                tint = colorScheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            if (displayQueue.isEmpty()) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Add tracks to build your queue.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val rowReducedMotion = rememberReducedMotion()
                val pillColor = colorScheme.surfaceVariant
                val onSurfaceColor = colorScheme.onSurface
                val onSurfaceMutedColor = colorScheme.onSurfaceVariant
                LazyColumn(
                    state = listState,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(
                        items = displayQueue,
                        key = { _, item -> item.entry.queueId },
                        contentType = { _, _ -> "inline_queue_row" },
                    ) { position, item ->
                        val entry = item.entry
                        val isCurrent = item.index == queue.currentIndex
                        val isDraggingRow = reorderState.draggingQueueId == entry.queueId
                        val dragTranslationY =
                            rememberQueueRowDragTranslation(
                                queueId = entry.queueId,
                                position = position,
                                state = reorderState,
                                reducedMotion = rowReducedMotion,
                            )
                        InlineQueueRow(
                            entry = entry,
                            isCurrent = isCurrent,
                            isDragging = isDraggingRow,
                            reducedMotion = rowReducedMotion,
                            pillColor = pillColor,
                            onSurfaceColor = onSurfaceColor,
                            onSurfaceMutedColor = onSurfaceMutedColor,
                            onClick = { onPlayEntry(entry.queueId) },
                            onRemove = { onRemoveEntry(entry.queueId) },
                            dragHandle = {
                                QueueDragHandle(
                                    queueId = entry.queueId,
                                    visibleIndex = position,
                                    entriesCount = baseDisplayQueue.size,
                                    entries = baseDisplayQueue,
                                    listState = listState,
                                    state = reorderState,
                                    onMove = { from, to -> onMoveEntry?.invoke(from, to) },
                                    tint = onSurfaceMutedColor,
                                    enabled = onMoveEntry != null,
                                    itemSpacing = 4.dp,
                                    fallbackHeight = 50.dp,
                                )
                            },
                            modifier =
                                Modifier
                                    .zIndex(if (isDraggingRow) 1f else 0f)
                                    .graphicsLayer {
                                        translationY = dragTranslationY
                                        if (isDraggingRow) {
                                            scaleX = 1.015f
                                            scaleY = 1.015f
                                        }
                                    }.then(
                                        if (rowReducedMotion || reorderState.hasPendingMove) {
                                            Modifier
                                        } else {
                                            Modifier.animateItem(
                                                fadeInSpec = AnsimuzMotion.standardTween(200),
                                                placementSpec = AnsimuzMotion.sizeChangeSpring(),
                                                fadeOutSpec = AnsimuzMotion.exitTween(160),
                                            )
                                        },
                                    ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineQueueRow(
    entry: QueueEntry,
    isCurrent: Boolean,
    isDragging: Boolean,
    reducedMotion: Boolean,
    pillColor: Color,
    onSurfaceColor: Color,
    onSurfaceMutedColor: Color,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    dragHandle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowBg by animateColorAsState(
        targetValue =
            when {
                isCurrent -> pillColor
                isDragging -> pillColor.copy(alpha = 0.6f)
                else -> Color.Transparent
            },
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "inline_queue_bg",
    )
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(rowBg)
                .clickable(onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        dragHandle()
        Spacer(Modifier.width(4.dp))
        AnsimuzArtwork(
            url = entry.artworkUri,
            contentDescription = entry.title ?: "Track",
            sizeTier = ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(8.dp),
            placeholderIcon = AnsimuzIcons.MusicNote,
            placeholderIconSize = 18.dp,
            containerColor = pillColor,
            iconTint = onSurfaceMutedColor,
            modifier = Modifier.size(38.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title ?: "Untitled track",
                style =
                    if (isCurrent) {
                        LocalAnsimuzTypography.current.queueRowActive
                    } else {
                        LocalAnsimuzTypography.current.queueRowInactive
                    },
                color = if (isCurrent) onSurfaceColor else onSurfaceColor.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!entry.artist.isNullOrBlank()) {
                Text(
                    text = entry.artist,
                    style = MaterialTheme.typography.labelMedium,
                    color = onSurfaceMutedColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                imageVector = AnsimuzIcons.Close,
                contentDescription = "Remove from queue",
                tint = onSurfaceMutedColor,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

private val AudioFormatColorSilver = Color(0xFFAEB8C4)
private val AudioFormatColorRubyRed = Color(0xFFD94B5B)
private val AudioFormatColorPurple = Color(0xFF9B83CF)
private val AudioFormatColorGold = Color(0xFFEFBF04)
private const val AUDIO_BADGE_POPUP_AUTO_DISMISS_MS = 2_500L
private const val AUDIO_BADGE_POPUP_ENTER_MS = 180
private const val AUDIO_BADGE_POPUP_EXIT_MS = 150
private const val AUDIO_BADGE_POPUP_INITIAL_SCALE = 0.86f
private const val AUDIO_BADGE_POPUP_EXIT_SCALE = 0.88f
private const val AUDIO_BADGE_POPUP_SPRING_DAMPING = 0.72f

@Composable
private fun StreamQualityIndicator(
    formatDisplay: AudioTrackFormatDisplay,
    streamGeneration: Long,
) {
    val badgeLabel = formatDisplay.badgeLabel ?: return
    val colorScheme = MaterialTheme.colorScheme
    val isDark = colorScheme.background.luminance() < 0.5f
    val reducedMotion = rememberReducedMotion()
    var showPopup by remember(streamGeneration) { mutableStateOf(false) }
    val popupVisibleState = remember(streamGeneration) { MutableTransitionState(false) }
    popupVisibleState.targetState = showPopup

    LaunchedEffect(showPopup, streamGeneration) {
        if (showPopup) {
            kotlinx.coroutines.delay(AUDIO_BADGE_POPUP_AUTO_DISMISS_MS)
            showPopup = false
        }
    }

    val baseColor =
        when (formatDisplay.codecGroup) {
            AudioFormatCodecGroup.STANDARD_LOSSY -> AudioFormatColorSilver
            AudioFormatCodecGroup.MODERN_LOSSY -> AudioFormatColorRubyRed
            AudioFormatCodecGroup.SURROUND_MULTICHANNEL -> AudioFormatColorPurple
            AudioFormatCodecGroup.LOSSLESS_UNCOMPRESSED -> AudioFormatColorGold
            null -> AudioFormatColorSilver
        }
    val containerColor =
        if (isDark) {
            baseColor.copy(alpha = 0.16f)
        } else {
            baseColor.copy(alpha = 0.14f)
        }
    val borderColor =
        if (isDark) {
            baseColor.copy(alpha = 0.36f)
        } else {
            baseColor.copy(alpha = 0.44f)
        }
    val labelColor =
        if (isDark) {
            baseColor
        } else {
            Color(ColorUtils.blendARGB(baseColor.toArgb(), Color.Black.toArgb(), 0.36f))
        }
    val accessibilitySummary =
        remember(badgeLabel, formatDisplay.supportingDetailsLabel) {
            buildString {
                append("Selected audio track format: ")
                append(badgeLabel)
                formatDisplay.supportingDetailsLabel?.let {
                    append(", ")
                    append(it)
                }
            }
        }
    val gapPx = with(LocalDensity.current) { 8.dp.roundToPx() }
    val marginPx = with(LocalDensity.current) { 8.dp.roundToPx() }
    val popupPositionProvider =
        remember(gapPx, marginPx) {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset {
                    val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
                    val rightX = anchorBounds.right + gapPx
                    val x =
                        if (rightX <= maxX) {
                            rightX
                        } else {
                            (anchorBounds.left - gapPx - popupContentSize.width).coerceIn(marginPx, maxX)
                        }
                    val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
                    val y =
                        (anchorBounds.top + (anchorBounds.height - popupContentSize.height) / 2)
                            .coerceIn(marginPx, maxY)
                    return IntOffset(x = x, y = y)
                }
            }
        }

    Box(contentAlignment = Alignment.Center) {
        Surface(
            color = containerColor,
            shape = RoundedCornerShape(5.dp),
            border = BorderStroke(0.5.dp, borderColor),
            modifier =
                Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .semantics {
                        contentDescription = accessibilitySummary
                    }.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { showPopup = !showPopup },
        ) {
            Text(
                text = badgeLabel,
                color = labelColor,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.3.sp,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }

        if (popupVisibleState.currentState || popupVisibleState.targetState) {
            AudioFormatBadgePopup(
                popupVisibleState = popupVisibleState,
                popupPositionProvider = popupPositionProvider,
                popupTitle = formatDisplay.qualityLabel ?: badgeLabel,
                supportingDetailsLabel = formatDisplay.supportingDetailsLabel,
                reducedMotion = reducedMotion,
                onDismissRequest = { showPopup = false },
            )
        }
    }
}

@Composable
private fun AudioFormatBadgePopup(
    popupVisibleState: MutableTransitionState<Boolean>,
    popupPositionProvider: PopupPositionProvider,
    popupTitle: String,
    supportingDetailsLabel: String?,
    reducedMotion: Boolean,
    onDismissRequest: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Popup(
        popupPositionProvider = popupPositionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visibleState = popupVisibleState,
            enter =
                if (reducedMotion) {
                    EnterTransition.None
                } else {
                    fadeIn(tween(AUDIO_BADGE_POPUP_ENTER_MS)) +
                        scaleIn(
                            initialScale = AUDIO_BADGE_POPUP_INITIAL_SCALE,
                            transformOrigin = TransformOrigin(0f, 0.5f),
                            animationSpec =
                                spring(
                                    dampingRatio = AUDIO_BADGE_POPUP_SPRING_DAMPING,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                        )
                },
            exit =
                if (reducedMotion) {
                    ExitTransition.None
                } else {
                    fadeOut(tween(AUDIO_BADGE_POPUP_EXIT_MS)) +
                        scaleOut(
                            targetScale = AUDIO_BADGE_POPUP_EXIT_SCALE,
                            transformOrigin = TransformOrigin(0f, 0.5f),
                            animationSpec = tween(AUDIO_BADGE_POPUP_EXIT_MS),
                        )
                },
        ) {
            Surface(
                color = colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colorScheme.outline),
                shadowElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = popupTitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = colorScheme.onSurface,
                    )
                    supportingDetailsLabel?.let { details ->
                        Text(
                            text = details,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlsProgressSection(
    durationMs: Long,
    accentColor: Color,
    positionProvider: () -> Long,
    formatDisplay: AudioTrackFormatDisplay,
    streamGeneration: Long,
    onSeekTo: (Long) -> Unit,
) {
    var isDraggingSeek by remember { mutableStateOf(false) }
    val dragFractionState = remember { mutableFloatStateOf(0f) }
    val fractionProvider: () -> Float =
        remember(durationMs, positionProvider) {
            {
                when {
                    isDraggingSeek -> dragFractionState.floatValue.coerceIn(0f, 1f)
                    durationMs > 0L -> (positionProvider().toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    else -> 0f
                }
            }
        }

    ProgressTimestamps(
        durationMs = durationMs,
        isDraggingProvider = { isDraggingSeek },
        dragFractionProvider = { dragFractionState.floatValue },
        positionProvider = positionProvider,
        formatDisplay = formatDisplay,
        streamGeneration = streamGeneration,
    )

    Spacer(Modifier.height(2.dp))

    AccentSeekBar(
        fractionProvider = fractionProvider,
        accentColor = accentColor,
        enabled = durationMs > 0L,
        isDragging = isDraggingSeek,
        onSeekPreview = { fraction ->
            isDraggingSeek = true
            dragFractionState.floatValue = fraction
        },
        onSeekCommit = { fraction ->
            isDraggingSeek = false
            if (durationMs > 0L) {
                onSeekTo((fraction * durationMs).toLong())
            }
        },
        onSeekCancel = { isDraggingSeek = false },
    )
}

@Composable
private fun ProgressTimestamps(
    durationMs: Long,
    isDraggingProvider: () -> Boolean,
    dragFractionProvider: () -> Float,
    positionProvider: () -> Long,
    formatDisplay: AudioTrackFormatDisplay,
    streamGeneration: Long,
) {
    val timeColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f)
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(20.dp),
    ) {
        ElapsedTimestampText(
            durationMs = durationMs,
            isDraggingProvider = isDraggingProvider,
            dragFractionProvider = dragFractionProvider,
            positionProvider = positionProvider,
            color = timeColor,
            modifier = Modifier.align(Alignment.CenterStart),
        )
        if (formatDisplay.badgeLabel != null) {
            Box(modifier = Modifier.align(Alignment.Center)) {
                StreamQualityIndicator(
                    formatDisplay = formatDisplay,
                    streamGeneration = streamGeneration,
                )
            }
        }
        Text(
            text = formatDurationMs(durationMs.takeIf { it > 0L }),
            style = LocalAnsimuzTypography.current.monoTimestamp,
            color = timeColor,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun ElapsedTimestampText(
    durationMs: Long,
    isDraggingProvider: () -> Boolean,
    dragFractionProvider: () -> Float,
    positionProvider: () -> Long,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val displayedSeconds by remember(durationMs, positionProvider) {
        derivedStateOf {
            val ms =
                if (isDraggingProvider() && durationMs > 0L) {
                    (dragFractionProvider() * durationMs).toLong()
                } else {
                    positionProvider()
                }
            (ms / 1000L).coerceAtLeast(0L)
        }
    }
    Text(
        text = formatDurationMs(displayedSeconds * 1000L),
        style = LocalAnsimuzTypography.current.monoTimestamp,
        color = color,
        modifier = modifier,
    )
}

@Composable
private fun AccentSeekBar(
    fractionProvider: () -> Float,
    accentColor: Color,
    enabled: Boolean,
    isDragging: Boolean,
    onSeekPreview: (Float) -> Unit,
    onSeekCommit: (Float) -> Unit,
    onSeekCancel: () -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    var trackWidthPx by remember { mutableIntStateOf(0) }
    val thumbSize = 14.dp
    val thumbRadiusPx = with(LocalDensity.current) { (thumbSize / 2).toPx() }
    val trackColor = MaterialTheme.colorScheme.outline
    val thumbScale by animateFloatAsState(
        targetValue = if (isDragging && !reducedMotion) 1.28f else 1f,
        animationSpec = AnsimuzMotion.SelectionSpring,
        label = "seek_thumb_scale",
    )

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(28.dp)
                .onSizeChanged { trackWidthPx = it.width }
                .semantics {
                    contentDescription = "Seek position"
                    progressBarRangeInfo = ProgressBarRangeInfo(fractionProvider(), 0f..1f)
                }.then(
                    if (enabled) {
                        Modifier
                            .pointerInput(trackWidthPx) {
                                detectTapGestures { offset ->
                                    if (trackWidthPx > 0) {
                                        onSeekCommit((offset.x / trackWidthPx).coerceIn(0f, 1f))
                                    }
                                }
                            }.pointerInput(trackWidthPx) {
                                var latest = fractionProvider()
                                detectHorizontalDragGestures(
                                    onDragStart = { offset ->
                                        if (trackWidthPx > 0) {
                                            latest = (offset.x / trackWidthPx).coerceIn(0f, 1f)
                                            onSeekPreview(latest)
                                        }
                                    },
                                    onHorizontalDrag = { change, _ ->
                                        if (trackWidthPx > 0) {
                                            change.consume()
                                            latest = (change.position.x / trackWidthPx).coerceIn(0f, 1f)
                                            onSeekPreview(latest)
                                        }
                                    },
                                    onDragEnd = { onSeekCommit(latest) },
                                    onDragCancel = { onSeekCancel() },
                                )
                            }
                    } else {
                        Modifier
                    },
                ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .drawWithCache {
                        val cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        val brush =
                            Brush.horizontalGradient(
                                colors = listOf(accentColor.copy(alpha = 0.55f), accentColor),
                            )
                        onDrawBehind {
                            drawRoundRect(color = trackColor, cornerRadius = cornerRadius)
                            val w = size.width * fractionProvider().coerceIn(0f, 1f)
                            if (w > 0.5f) {
                                drawRoundRect(
                                    brush = brush,
                                    size = Size(w, size.height),
                                    cornerRadius = cornerRadius,
                                )
                            }
                        }
                    },
        )
        if (enabled && trackWidthPx > 0) {
            Box(
                modifier =
                    Modifier
                        .offset {
                            val clamped = fractionProvider()
                            val offsetX =
                                ((trackWidthPx * clamped) - thumbRadiusPx)
                                    .coerceIn(0f, (trackWidthPx - thumbRadiusPx * 2f).coerceAtLeast(0f))
                            IntOffset(offsetX.roundToInt(), 0)
                        }.size(thumbSize)
                        .graphicsLayer {
                            scaleX = thumbScale
                            scaleY = thumbScale
                        }.clip(CircleShape)
                        .background(accentColor),
            )
        }
    }
}

/**
 * Computes a bright, saturated accent color from an 8x8 downsampled copy of
 * the shared Coil artwork bitmap cache. Falls back to null if unavailable.
 */
private suspend fun extractArtworkAccent(
    context: android.content.Context,
    url: String,
): Color? {
    return runCatching {
        val sampleUrl = selectArtworkUrlForTier(url, ArtworkSizeTier.SMALL) ?: return null
        val backend = (context.applicationContext as? AnsimuzApplication)?.artworkBackend
        // Prefer the native artwork backend's desktop-parity palette color
        // when that SMALL artwork is already resident in memory
        // otherwise sample the decoded Coil bitmap as before.
        backend?.dominantColor(sampleUrl)?.let { return Color(it.toArgb()) }
        val req =
            ImageRequest
                .Builder(context)
                .data(sampleUrl)
                .diskCacheKey(sampleUrl)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .allowHardware(false)
                .size(32)
                .build()
        val result = context.imageLoader.execute(req) as? SuccessResult ?: return null
        val raw = (result.drawable as? BitmapDrawable)?.bitmap ?: return null
        val scaled = Bitmap.createScaledBitmap(raw, 8, 8, true)
        val hsl = FloatArray(3)
        var bestScore = -1f
        var bestColor = PlayerDefaultAccent.toArgb()
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val pixel = scaled.getPixel(x, y)
                ColorUtils.colorToHSL(pixel, hsl)
                val sat = hsl[1]
                val lum = hsl[2]
                if (lum in 0.18f..0.78f && sat > 0.22f) {
                    val score = sat * (1f - kotlin.math.abs(lum - 0.52f))
                    if (score > bestScore) {
                        bestScore = score
                        hsl[1] = sat.coerceAtLeast(0.68f)
                        hsl[2] = lum.coerceIn(0.48f, 0.62f)
                        bestColor = ColorUtils.HSLToColor(hsl)
                    }
                }
            }
        }
        if (scaled !== raw) scaled.recycle()
        if (bestScore > 0f) Color(bestColor) else null
    }.getOrNull()
}
