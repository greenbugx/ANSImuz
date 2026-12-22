package com.greenbugx.ansimuz.ui.screens

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.greenbugx.ansimuz.R
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.playback.PlaybackState
import com.greenbugx.ansimuz.playback.QueueEntry
import com.greenbugx.ansimuz.playback.QueueSnapshot
import com.greenbugx.ansimuz.playback.RepeatMode
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.components.formatDurationMs
import com.greenbugx.ansimuz.ui.components.selectArtworkUrlForTier
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.performSubtleTick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

private val PlayerBackground = Color(0xFF000000)
private val PlayerCardSurface = Color(0xFF141416)
private val PlayerControlPill = Color(0xFF262629)
private val PlayerPlayPill = Color(0xFF2E2E32)
private val PlayerOnSurface = Color(0xFFFFFFFF)
private val PlayerOnSurfaceMuted = Color(0xFF93939A)
private val PlayerDefaultAccent = Color(0xFFFF6B2B)

private const val PAGE_QUEUE = 0
private const val PAGE_CONTROLS = 1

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
    onClearQueue: (() -> Unit)? = null,
    onDragDelta: ((Float) -> Unit)? = null,
    onDragEnd: ((velocityY: Float) -> Unit)? = null,
    hideHeroArtwork: Boolean = false,
    onHeroArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    hideHeroArtworkProvider: (() -> Boolean)? = null,
    positionProvider: (() -> Long)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val activeEntry = queue.currentEntry
    val title = activeEntry?.title ?: playback.activeStream?.title ?: "Nothing playing"
    val artist = activeEntry?.artist?.takeIf { it.isNotBlank() }
        ?: playback.activeStream?.let { "YouTube Music" }
        ?: ""
    val durationMs = playback.durationMs ?: activeEntry?.durationMs ?: 0L
    val isBuffering = queue.isResolving || playback.state == PlaybackState.BUFFERING
    val artworkUrl = activeEntry?.artworkUri?.takeIf { it.startsWith("https://", ignoreCase = true) }

    var isDraggingSeek by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var showTrackInfo by remember { mutableStateOf(false) }
    var accentColor by remember(artworkUrl) { mutableStateOf(PlayerDefaultAccent) }
    var playerRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var controlsTitleBounds by remember { mutableStateOf<Rect?>(null) }

    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = PAGE_CONTROLS, pageCount = { 2 })
    // 0f = normal hero player (Lyrics collapsed), 1f = Lyrics expanded (compact header + controls + full lyrics)
    val lyricsProgress = remember { Animatable(0f) }
    // 0f = compact inline Queue (same height as Controls), 1f = extended Queue list
    val queueProgress = remember { Animatable(0f) }

    // Continuous proximity to PAGE_QUEUE (1f on Queue, 0f on Controls) so swiping
    // back to Controls from an extended Queue smoothly reverses everything in real time.
    val queuePagePosition = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
    val queuePageWeight = (1f - queuePagePosition).coerceIn(0f, 1f)
    val effectiveQueueExpandP = queueProgress.value * queuePageWeight

    // Whenever the user settles back on Controls, collapse queue expansion state cleanly.
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage == PAGE_CONTROLS && queueProgress.value > 0f) {
            queueProgress.animateTo(
                targetValue = 0f,
                animationSpec = AnsimuzMotion.PanelExpandSpring,
            )
        }
        if (pagerState.currentPage == PAGE_QUEUE && lyricsProgress.value > 0f) {
            lyricsProgress.animateTo(
                targetValue = 0f,
                animationSpec = AnsimuzMotion.PanelExpandSpring,
            )
        }
    }

    val context = LocalContext.current
    LaunchedEffect(artworkUrl) {
        if (artworkUrl == null) {
            accentColor = PlayerDefaultAccent
            return@LaunchedEffect
        }
        accentColor = withContext(Dispatchers.IO) {
            extractArtworkAccent(context, artworkUrl) ?: PlayerDefaultAccent
        }
    }

    val effectivePosProvider: () -> Long = remember(positionProvider, livePositionMs) {
        positionProvider ?: { livePositionMs }
    }

    val techLabel = remember(playback.detectedMimeType, playback.detectedSampleRateHz) {
        buildList {
            playback.detectedMimeType?.substringAfter("/")?.uppercase()?.let { add(it) }
            playback.detectedSampleRateHz?.let { add("${it / 1000} kHz") }
        }.joinToString(" · ")
    }

    val animateLyricsTo: (Float) -> Unit = { target ->
        scope.launch {
            if (target > 0f && queueProgress.value > 0f) {
                queueProgress.snapTo(0f)
            }
            lyricsProgress.animateTo(
                targetValue = target.coerceIn(0f, 1f),
                animationSpec = AnsimuzMotion.PanelExpandSpring,
            )
        }
    }

    val animateQueueTo: (Float) -> Unit = { target ->
        scope.launch {
            if (target > 0f && lyricsProgress.value > 0f) {
                lyricsProgress.snapTo(0f)
            }
            queueProgress.animateTo(
                targetValue = target.coerceIn(0f, 1f),
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        }
    }

    Surface(
        color = PlayerBackground,
        contentColor = PlayerOnSurface,
        modifier = modifier
            .fillMaxSize()
            .testTag("full_player"),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(PlayerBackground),
        ) {
            val totalHeight = maxHeight
            val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val lyricsP = lyricsProgress.value.coerceIn(0f, 1f)
            val queueP = effectiveQueueExpandP.coerceIn(0f, 1f)
            val p = max(lyricsP, queueP)

            val gapDp = 10.dp
            val controlsCardHeight = if (playback.state == PlaybackState.ERROR && playback.lastError != null) {
                258.dp
            } else {
                212.dp
            }
            val lyricsCollapsedHeight = 68.dp + navBottom
            val compactHeaderHeight = statusTop + 68.dp
            val heroHeightCollapsed = (totalHeight - controlsCardHeight - lyricsCollapsedHeight - gapDp * 2)
                .coerceAtLeast(180.dp)
            val expandedCenterHeight = (totalHeight - compactHeaderHeight - lyricsCollapsedHeight - gapDp * 2)
                .coerceAtLeast(controlsCardHeight)

            val currentHeaderHeight = lerp(heroHeightCollapsed, compactHeaderHeight, p)
            val currentPagerHeight = lerp(controlsCardHeight, expandedCenterHeight, queueP)
            val currentLyricsHeight = (totalHeight - currentHeaderHeight - currentPagerHeight - gapDp * 2)
                .coerceAtLeast(lyricsCollapsedHeight)
            val density = LocalDensity.current
            val dragRangePx = with(density) {
                (expandedCenterHeight - controlsCardHeight)
                    .toPx()
                    .coerceAtLeast(1f)
            }
            // Single-artwork GPU shared-element geometry (zero cross-fade, zero relayout).
            val fullWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
            val heroHeightPx = with(density) { heroHeightCollapsed.toPx().coerceAtLeast(1f) }
            val targetArtSizePx = with(density) { 48.dp.toPx() }
            val targetArtX = with(density) { 16.dp.toPx() }
            val targetArtY = with(density) { (statusTop + 10.dp).toPx() }
            val easedP = p * p * (3f - 2f * p) // Smoothstep for organic motion

            // Top container holds:
            // (a) Single GPU-morphed artwork (full-bleed hero -> shrinking card -> 48dp thumbnail)
            // (b) Top frosted controls fading out as artwork shrinks
            // (c) Compact title/artist/buttons gliding into the horizontal row beside the artwork
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coords ->
                        playerRootCoords = coords
                    },
            ) {
                // Bottom-to-top stacking: Controls card and Lyrics card sit cleanly below currentHeaderHeight.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(PlayerBackground),
                ) {
                    // Header vertical spacer reserving height for the morphed header & vertical drag gesture.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(currentHeaderHeight)
                            .pointerInput(onDismiss, onDragDelta, onDragEnd, p > 0.25f) {
                                val velocityTracker = VelocityTracker()
                                var totalDrag = 0f
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        totalDrag = 0f
                                        velocityTracker.resetTracking()
                                    },
                                    onDragEnd = {
                                        val velY = velocityTracker.calculateVelocity().y
                                        if (lyricsProgress.value > 0.05f) {
                                            val target = if (velY > 450f || lyricsProgress.value < 0.72f) 0f else 1f
                                            animateLyricsTo(target)
                                        } else if (queueProgress.value > 0.05f) {
                                            val target = if (velY > 450f || queueProgress.value < 0.72f) 0f else 1f
                                            animateQueueTo(target)
                                        } else if (onDragEnd != null) {
                                            onDragEnd(velY)
                                        } else if (totalDrag > 100f || velY > 600f) {
                                            onDismiss()
                                        }
                                    },
                                    onDragCancel = {
                                        if (lyricsProgress.value > 0.05f) {
                                            animateLyricsTo(if (lyricsProgress.value > 0.5f) 1f else 0f)
                                        } else if (queueProgress.value > 0.05f) {
                                            animateQueueTo(if (queueProgress.value > 0.5f) 1f else 0f)
                                        } else {
                                            onDragEnd?.invoke(0f)
                                        }
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                        totalDrag += dragAmount
                                        if (lyricsProgress.value > 0.01f) {
                                            change.consume()
                                            val next = (lyricsProgress.value - dragAmount / dragRangePx).coerceIn(0f, 1f)
                                            scope.launch { lyricsProgress.snapTo(next) }
                                        } else if (queueProgress.value > 0.01f) {
                                            change.consume()
                                            val next = (queueProgress.value - dragAmount / dragRangePx).coerceIn(0f, 1f)
                                            scope.launch { queueProgress.snapTo(next) }
                                        } else {
                                            onDragDelta?.invoke(dragAmount)
                                        }
                                    },
                                )
                            },
                    )

                    Spacer(Modifier.height(gapDp))

                    // 2) Horizontally-sliding Queue (page 0, left) <-> Controls (page 1, right).
                    //    - Controls cannot be extended; stays compact & moves UP when Lyrics opens.
                    //    - Queue starts compact (same height as Controls) and can be pulled UP to
                    //      extend cleanly. Swiping back to Controls smoothly reverses everything.
                    HorizontalPager(
                        state = pagerState,
                        beyondViewportPageCount = 1,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(currentPagerHeight),
                    ) { page ->
                        if (page == PAGE_QUEUE) {
                            InlineQueueCard(
                                queue = queue,
                                expandProgress = queueP,
                                dragRangePx = dragRangePx,
                                onDragDelta = { dragAmount ->
                                    val next = (queueProgress.value - dragAmount / dragRangePx).coerceIn(0f, 1f)
                                    scope.launch { queueProgress.snapTo(next) }
                                },
                                onDragEnd = { velY ->
                                    val target = when {
                                        velY < -450f -> 1f
                                        velY > 450f -> 0f
                                        queueProgress.value >= 0.42f -> 1f
                                        else -> 0f
                                    }
                                    animateQueueTo(target)
                                },
                                onToggleExpand = {
                                    animateQueueTo(if (queueProgress.value < 0.5f) 1f else 0f)
                                },
                                onBackToControls = {
                                    scope.launch { pagerState.animateScrollToPage(PAGE_CONTROLS) }
                                },
                                onPlayEntry = { queueId ->
                                    if (onPlayQueueEntry != null) {
                                        onPlayQueueEntry(queueId)
                                    } else {
                                        onOpenQueue()
                                    }
                                },
                                onRemoveEntry = { queueId -> onRemoveQueueEntry?.invoke(queueId) },
                                onClearQueue = onClearQueue,
                            )
                        } else {
                            ControlsCard(
                                headerExpandProgress = p,
                                playback = playback,
                                queue = queue,
                                durationMs = durationMs,
                                accentColor = accentColor,
                                isBuffering = isBuffering,
                                positionProvider = effectivePosProvider,
                                isDraggingSeek = isDraggingSeek,
                                dragFraction = dragFraction,
                                onTitleSlotBoundsChanged = { slotCoords ->
                                    if (p < 0.02f && queuePageWeight < 0.02f && slotCoords.isAttached) {
                                        val root = playerRootCoords
                                        val rect = if (root != null && root.isAttached) {
                                            root.localBoundingBoxOf(slotCoords, clipBounds = false)
                                        } else {
                                            slotCoords.boundsInRoot()
                                        }
                                        if (rect.width > 0f && rect.height > 0f) {
                                            controlsTitleBounds = rect
                                        }
                                    }
                                },
                                onOpenInlineQueue = {
                                    haptics.performSubtleTick()
                                    scope.launch { pagerState.animateScrollToPage(PAGE_QUEUE) }
                                },
                                onLikeClick = {
                                    // Intentionally no-op until Library feature is implemented.
                                },
                                onSeekPreview = { fraction ->
                                    isDraggingSeek = true
                                    dragFraction = fraction
                                },
                                onSeekCommit = { fraction ->
                                    isDraggingSeek = false
                                    if (durationMs > 0L) {
                                        onSeekTo((fraction * durationMs).toLong())
                                    }
                                },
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

                    Spacer(Modifier.height(gapDp))

                    // 3) Expandable bottom "Lyrics" card (placeholder, no fake lyrics).
                    //    Smoothly drags/animates up to fill the remaining height from top to bottom.
                    Surface(
                        color = PlayerCardSurface,
                        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(currentLyricsHeight)
                            .padding(horizontal = 6.dp)
                            .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
                            .pointerInput(dragRangePx) {
                                val velocityTracker = VelocityTracker()
                                detectVerticalDragGestures(
                                    onDragStart = { velocityTracker.resetTracking() },
                                    onDragEnd = {
                                        val velY = velocityTracker.calculateVelocity().y
                                        val target = when {
                                            velY < -450f -> 1f
                                            velY > 450f -> 0f
                                            lyricsProgress.value >= 0.45f -> 1f
                                            else -> 0f
                                        }
                                        animateLyricsTo(target)
                                    },
                                    onDragCancel = {
                                        animateLyricsTo(if (lyricsProgress.value >= 0.5f) 1f else 0f)
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                        val next = (lyricsProgress.value - dragAmount / dragRangePx).coerceIn(0f, 1f)
                                        scope.launch { lyricsProgress.snapTo(next) }
                                    },
                                )
                            },
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .navigationBarsPadding(),
                        ) {
                            // Subtle pull handle when expanding/expanded.
                            if (p > 0.05f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(36.dp)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(Color.White.copy(alpha = 0.22f * p)),
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { animateLyricsTo(if (p < 0.5f) 1f else 0f) }
                                    .padding(
                                        start = 24.dp,
                                        end = 20.dp,
                                        top = if (p > 0.05f) 10.dp else 16.dp,
                                        bottom = 12.dp,
                                    ),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Lyrics",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 16.sp,
                                        ),
                                        color = PlayerOnSurface,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = "Coming soon",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = PlayerOnSurfaceMuted,
                                        maxLines = 1,
                                        modifier = Modifier.graphicsLayer {
                                            alpha = (1f - p * 2.6f).coerceIn(0f, 1f)
                                        },
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(PlayerControlPill),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (p > 0.5f) AnsimuzIcons.ChevronDown else AnsimuzIcons.ExpandDiagonal,
                                        contentDescription = if (p > 0.5f) "Collapse lyrics" else "Expand lyrics",
                                        tint = PlayerOnSurface,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }

                            // Expanded placeholder lyrics area (always composed; GPU alpha fade only).
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(horizontal = 24.dp, vertical = 16.dp)
                                    .graphicsLayer { alpha = ((p - 0.15f) / 0.85f).coerceIn(0f, 1f) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = AnsimuzIcons.MusicNote,
                                        contentDescription = null,
                                        tint = PlayerOnSurfaceMuted.copy(alpha = 0.6f),
                                        modifier = Modifier.size(36.dp),
                                    )
                                    Text(
                                        text = "Lyrics coming soon",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = PlayerOnSurface,
                                        textAlign = TextAlign.Center,
                                    )
                                    Text(
                                        text = "Synchronized lyrics will appear here once Android lyrics support is added.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = PlayerOnSurfaceMuted,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }

                // Single GPU-transformed artwork: continuously shrinks & glides from full-bleed
                // hero (p=0) -> mid-flight card (p=0.5, matching ezgif-frame-044/114) -> 48dp
                // horizontal thumbnail (p=1, matching ezgif-frame-045/046). ZERO duplicate decode!
                val curScaleX = 1f + (targetArtSizePx / fullWidthPx - 1f) * easedP
                val curScaleY = 1f + (targetArtSizePx / heroHeightPx - 1f) * easedP
                val curTx = targetArtX * easedP
                val curTy = targetArtY * easedP
                val cornerPx = with(density) { lerp(40.dp, 10.dp / ((curScaleX + curScaleY) * 0.5f).coerceAtLeast(0.15f), easedP) }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(heroHeightCollapsed)
                        .onSizeChanged { sz ->
                            if (sz.width > 0 && sz.height > 0) {
                                onHeroArtworkBoundsChanged?.invoke(
                                    Rect(0f, 0f, sz.width.toFloat(), sz.height.toFloat()),
                                )
                            }
                        }
                        .graphicsLayer {
                            alpha = if (hideHeroArtworkProvider?.invoke() ?: hideHeroArtwork) 0f else 1f
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = curScaleX
                            scaleY = curScaleY
                            translationX = curTx
                            translationY = curTy
                            shape = RoundedCornerShape(
                                topStart = if (easedP > 0.02f) cornerPx * easedP else 0.dp,
                                topEnd = if (easedP > 0.02f) cornerPx * easedP else 0.dp,
                                bottomStart = cornerPx,
                                bottomEnd = cornerPx,
                            )
                            clip = true
                        }
                        .background(PlayerCardSurface),
                ) {
                    AnsimuzArtwork(
                        url = artworkUrl,
                        contentDescription = title,
                        sizeTier = ArtworkSizeTier.HERO,
                        shape = RectangleShape,
                        placeholderIcon = AnsimuzIcons.MusicNote,
                        placeholderIconSize = 72.dp,
                        containerColor = PlayerCardSurface,
                        iconTint = PlayerOnSurfaceMuted,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Top frosted hero controls (always composed; GPU alpha fade only).
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(124.dp)
                        .graphicsLayer { alpha = (1f - p * 2.1f).coerceIn(0f, 1f) }
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.42f),
                                    Color.Transparent,
                                ),
                            ),
                        ),
                ) {
                    Row(
                        modifier = Modifier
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
                        GlassCircleButton(
                            onClick = { showTrackInfo = true },
                            contentDescription = "Track details",
                            icon = AnsimuzIcons.MoreHoriz,
                        )
                    }
                }

                // Compact header action buttons (always composed; GPU alpha fade only).
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(compactHeaderHeight)
                        .statusBarsPadding()
                        .padding(end = 12.dp)
                        .graphicsLayer { alpha = ((p - 0.18f) / 0.62f).coerceIn(0f, 1f) },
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
                            tint = PlayerOnSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = { showTrackInfo = true },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = AnsimuzIcons.MoreHoriz,
                            contentDescription = "Track details",
                            tint = PlayerOnSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // ONE single GPU-transformed song title + artist node gliding continuously
                // from the Controls card center slot right up beside the 48dp artwork.
                // Fixed width + constant textAlign = ZERO text relayout per frame!
                val titleSlotRect = controlsTitleBounds
                val compactTitleX = with(density) { 76.dp.toPx() }
                val compactTitleY = with(density) { (statusTop + 13.dp).toPx() }
                val fixedTitleWidthDp = (this@BoxWithConstraints.maxWidth - 160.dp).coerceAtLeast(120.dp)
                val titleWidthPx = with(density) { fixedTitleWidthDp.toPx() }
                val defaultTitleY = with(density) { (heroHeightCollapsed + gapDp + 18.dp).toPx() }
                val startTitleX = if (titleSlotRect != null) {
                    titleSlotRect.left + (titleSlotRect.width - titleWidthPx) * 0.5f
                } else {
                    (fullWidthPx - titleWidthPx) * 0.5f
                }
                val startTitleY = titleSlotRect?.top ?: defaultTitleY

                val pagerSlideX = (queuePageWeight * fullWidthPx) * (1f - easedP)
                val titleAlpha = if (p > 0.01f) 1f else (1f - queuePageWeight * 1.4f).coerceIn(0f, 1f)
                val titleTx = (startTitleX + (compactTitleX - startTitleX) * easedP) + pagerSlideX
                val titleTy = startTitleY + (compactTitleY - startTitleY) * easedP
                val titleScale = 1f - 0.14f * easedP

                Column(
                    modifier = Modifier
                        .width(fixedTitleWidthDp)
                        .height(48.dp)
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0f, 0f)
                            translationX = titleTx
                            translationY = titleTy
                            scaleX = titleScale
                            scaleY = titleScale
                            alpha = titleAlpha
                        },
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp,
                        ),
                        color = PlayerOnSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (artist.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = artist,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            color = PlayerOnSurfaceMuted,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (showTrackInfo) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.6f))
                        .clickable { showTrackInfo = false },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Surface(
                        color = PlayerCardSurface,
                        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                        border = BorderStroke(1.dp, Color(0xFF28282D)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .clickable(enabled = false) {},
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 22.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Stream info",
                                style = MaterialTheme.typography.titleMedium,
                                color = PlayerOnSurface,
                            )
                            StreamInfoRow("Title", title)
                            if (artist.isNotBlank()) StreamInfoRow("Artist", artist)
                            StreamInfoRow("Duration", formatDurationMs(durationMs.takeIf { it > 0L }))
                            StreamInfoRow("Format", techLabel.ifBlank { "Resolving / unavailable" })
                            StreamInfoRow(
                                "Queue position",
                                if (queue.entries.isNotEmpty() && queue.currentIndex >= 0) {
                                    "${queue.currentIndex + 1} / ${queue.entries.size}"
                                } else {
                                    "—"
                                },
                            )
                            Spacer(Modifier.height(4.dp))
                            TextButton(
                                onClick = { showTrackInfo = false },
                                modifier = Modifier.align(Alignment.End),
                            ) {
                                Text("Close", color = PlayerOnSurface)
                            }
                        }
                    }
                }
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
    Surface(
        color = Color.White.copy(alpha = 0.18f),
        shape = CircleShape,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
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
    headerExpandProgress: Float,
    playback: PlaybackSnapshot,
    queue: QueueSnapshot,
    durationMs: Long,
    accentColor: Color,
    isBuffering: Boolean,
    positionProvider: () -> Long,
    isDraggingSeek: Boolean,
    dragFraction: Float,
    onTitleSlotBoundsChanged: (LayoutCoordinates) -> Unit,
    onOpenInlineQueue: () -> Unit,
    onLikeClick: () -> Unit,
    onSeekPreview: (Float) -> Unit,
    onSeekCommit: (Float) -> Unit,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onCycleRepeat: () -> Unit,
    onRetryCurrent: () -> Unit,
) {
    Surface(
        color = PlayerCardSurface,
        shape = RoundedCornerShape(36.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            // Symmetric header: Queue (left) — Title/Artist (center) — Like (right)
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
                        tint = PlayerOnSurfaceMuted,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .onGloballyPositioned { coords ->
                            onTitleSlotBoundsChanged(coords)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val ep = headerExpandProgress.coerceIn(0f, 1f)
                    // Only the ANSImuz logo renders here — always composed for zero mid-drag spike.
                    val logoAlpha = ((ep - 0.25f) / 0.75f).coerceIn(0f, 1f)
                    Image(
                        painter = painterResource(id = R.drawable.ansimuz_mark_dark),
                        contentDescription = if (logoAlpha > 0.5f) "ANSImuz" else null,
                        modifier = Modifier
                            .requiredSize(72.dp)
                            .graphicsLayer {
                                alpha = logoAlpha
                                translationY = 10f
                                val sc = 0.8f + 0.2f * logoAlpha
                                scaleX = sc
                                scaleY = sc
                            },
                    )
                }
                IconButton(
                    onClick = onLikeClick,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.Heart,
                        contentDescription = "Like track (coming soon)",
                        tint = PlayerOnSurfaceMuted,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            ControlsProgressSection(
                durationMs = durationMs,
                accentColor = accentColor,
                isDraggingSeek = isDraggingSeek,
                dragFraction = dragFraction,
                positionProvider = positionProvider,
                onSeekPreview = onSeekPreview,
                onSeekCommit = onSeekCommit,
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
                        tint = if (queue.shuffleEnabled) PlayerOnSurface else PlayerOnSurfaceMuted,
                        modifier = Modifier.size(21.dp),
                    )
                }

                Surface(
                    color = PlayerControlPill,
                    shape = CircleShape,
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onPrevious),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = AnsimuzIcons.SkipPrevious,
                            contentDescription = "Previous track",
                            tint = PlayerOnSurface,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Surface(
                    color = PlayerPlayPill,
                    shape = RoundedCornerShape(25.dp),
                    modifier = Modifier
                        .width(78.dp)
                        .height(50.dp)
                        .clip(RoundedCornerShape(25.dp))
                        .clickable(onClick = onTogglePlayPause),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = PlayerOnSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        } else {
                            Icon(
                                imageVector = if (playback.isPlaying) AnsimuzIcons.Pause else AnsimuzIcons.Play,
                                contentDescription = if (playback.isPlaying) "Pause" else "Play",
                                tint = PlayerOnSurface,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }

                Surface(
                    color = PlayerControlPill,
                    shape = CircleShape,
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onNext),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = AnsimuzIcons.SkipNext,
                            contentDescription = "Next track",
                            tint = if (queue.hasNext) PlayerOnSurface else PlayerOnSurfaceMuted,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onCycleRepeat),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.Repeat,
                        contentDescription = "Repeat mode: ${queue.repeatMode.name}",
                        tint = if (queue.repeatMode == RepeatMode.OFF) PlayerOnSurfaceMuted else PlayerOnSurface,
                        modifier = Modifier.size(21.dp),
                    )
                    if (queue.repeatMode == RepeatMode.ONE) {
                        Text(
                            text = "1",
                            style = MaterialTheme.typography.labelSmall,
                            color = PlayerOnSurface,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 8.dp, end = 8.dp),
                        )
                    }
                }
            }

            if (playback.state == PlaybackState.ERROR && playback.lastError != null) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PlayerControlPill)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = playback.lastError.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRetryCurrent) {
                        Text("Retry", color = PlayerOnSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineQueueCard(
    queue: QueueSnapshot,
    expandProgress: Float,
    dragRangePx: Float,
    onDragDelta: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    onToggleExpand: () -> Unit,
    onBackToControls: () -> Unit,
    onPlayEntry: (String) -> Unit,
    onRemoveEntry: (String) -> Unit,
    onClearQueue: (() -> Unit)?,
) {
    Surface(
        color = PlayerCardSurface,
        shape = RoundedCornerShape(36.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            // Pull handle & header support smooth vertical drag to expand/collapse Queue.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(dragRangePx) {
                        val velocityTracker = VelocityTracker()
                        detectVerticalDragGestures(
                            onDragStart = { velocityTracker.resetTracking() },
                            onDragEnd = { onDragEnd(velocityTracker.calculateVelocity().y) },
                            onDragCancel = { onDragEnd(0f) },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                onDragDelta(dragAmount)
                            },
                        )
                    }
                    .clickable(onClick = onToggleExpand),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(34.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.18f + 0.14f * expandProgress)),
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = "Up next",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                            ),
                            color = PlayerOnSurface,
                        )
                        Text(
                            text = if (queue.entries.isEmpty()) "Queue is empty" else "${queue.entries.size} tracks",
                            style = MaterialTheme.typography.labelSmall,
                            color = PlayerOnSurfaceMuted,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (queue.entries.isNotEmpty() && onClearQueue != null) {
                            TextButton(
                                onClick = onClearQueue,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Text("Clear", style = MaterialTheme.typography.labelMedium, color = PlayerOnSurfaceMuted)
                            }
                        }
                        IconButton(
                            onClick = onToggleExpand,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = if (expandProgress > 0.5f) AnsimuzIcons.ChevronDown else AnsimuzIcons.ExpandDiagonal,
                                contentDescription = if (expandProgress > 0.5f) "Collapse queue" else "Expand queue",
                                tint = PlayerOnSurfaceMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        IconButton(
                            onClick = onBackToControls,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = AnsimuzIcons.Close,
                                contentDescription = "Back to controls",
                                tint = PlayerOnSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            if (queue.entries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Add tracks to build your queue.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PlayerOnSurfaceMuted,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(
                        items = queue.entries,
                        key = { _, entry -> entry.queueId },
                        contentType = { _, _ -> "inline_queue_row" },
                    ) { index, entry ->
                        val isCurrent = index == queue.currentIndex
                        InlineQueueRow(
                            entry = entry,
                            isCurrent = isCurrent,
                            onClick = { onPlayEntry(entry.queueId) },
                            onRemove = { onRemoveEntry(entry.queueId) },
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
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isCurrent) PlayerControlPill else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnsimuzArtwork(
            url = entry.artworkUri,
            contentDescription = entry.title ?: "Track",
            sizeTier = ArtworkSizeTier.SMALL,
            shape = RoundedCornerShape(8.dp),
            placeholderIcon = AnsimuzIcons.MusicNote,
            placeholderIconSize = 18.dp,
            containerColor = PlayerControlPill,
            iconTint = PlayerOnSurfaceMuted,
            modifier = Modifier.size(38.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title ?: "Untitled track",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 13.sp,
                ),
                color = if (isCurrent) PlayerOnSurface else PlayerOnSurface.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!entry.artist.isNullOrBlank()) {
                Text(
                    text = entry.artist,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = PlayerOnSurfaceMuted,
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
                tint = PlayerOnSurfaceMuted,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun ControlsProgressSection(
    durationMs: Long,
    accentColor: Color,
    isDraggingSeek: Boolean,
    dragFraction: Float,
    positionProvider: () -> Long,
    onSeekPreview: (Float) -> Unit,
    onSeekCommit: (Float) -> Unit,
) {
    val livePos = positionProvider()
    val displayedPositionMs = if (isDraggingSeek && durationMs > 0L) {
        (dragFraction * durationMs).toLong()
    } else {
        livePos
    }
    val sliderFraction = when {
        isDraggingSeek -> dragFraction
        durationMs > 0L -> (livePos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = formatDurationMs(displayedPositionMs),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = PlayerOnSurface.copy(alpha = 0.88f),
        )
        Text(
            text = formatDurationMs(durationMs.takeIf { it > 0L }),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = PlayerOnSurface.copy(alpha = 0.88f),
        )
    }

    AccentSeekBar(
        fraction = sliderFraction,
        accentColor = accentColor,
        enabled = durationMs > 0L,
        onSeekPreview = onSeekPreview,
        onSeekCommit = onSeekCommit,
    )
}

@Composable
private fun AccentSeekBar(
    fraction: Float,
    accentColor: Color,
    enabled: Boolean,
    onSeekPreview: (Float) -> Unit,
    onSeekCommit: (Float) -> Unit,
) {
    var trackWidthPx by remember { mutableIntStateOf(0) }
    val clamped = fraction.coerceIn(0f, 1f)
    val thumbSize = 14.dp
    val thumbRadiusPx = with(LocalDensity.current) { (thumbSize / 2).toPx() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .onSizeChanged { trackWidthPx = it.width }
            .semantics {
                contentDescription = "Seek position"
                progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f)
            }
            .then(
                if (enabled) {
                    Modifier
                        .pointerInput(trackWidthPx) {
                            detectTapGestures { offset ->
                                if (trackWidthPx > 0) {
                                    onSeekCommit((offset.x / trackWidthPx).coerceIn(0f, 1f))
                                }
                            }
                        }
                        .pointerInput(trackWidthPx) {
                            var latest = clamped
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
                                onDragCancel = { onSeekCommit(latest) },
                            )
                        }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color(0xFF2B2B30)),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(clamped)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(accentColor.copy(alpha = 0.55f), accentColor),
                    ),
                ),
        )
        if (enabled && trackWidthPx > 0) {
            val offsetX = ((trackWidthPx * clamped) - thumbRadiusPx)
                .coerceIn(0f, (trackWidthPx - thumbRadiusPx * 2f).coerceAtLeast(0f))
            Box(
                modifier = Modifier
                    .offset { IntOffset(offsetX.roundToInt(), 0) }
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(accentColor),
            )
        }
    }
}

@Composable
private fun StreamInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = PlayerOnSurfaceMuted,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = PlayerOnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Computes a bright, saturated accent color from an 8x8 downsampled copy of
 * the shared Coil artwork bitmap cache. Falls back to null if unavailable.
 */
private suspend fun extractArtworkAccent(context: android.content.Context, url: String): Color? {
    return runCatching {
        val sampleUrl = selectArtworkUrlForTier(url, ArtworkSizeTier.SMALL) ?: return null
        val req = ImageRequest.Builder(context)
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
