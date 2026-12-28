package com.greenbugx.ansimuz.ui.theme

import android.app.ActivityManager
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Shared ANSImuz motion constants, curves, springs, reduced-motion checks,
 * subtle haptics, and GPU-friendly fading-edge / shimmer / press helpers.
 */
object AnsimuzMotion {
    val StandardEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val EmphasizedEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val ExitEasing = CubicBezierEasing(0.4f, 0f, 1f, 1f)

    const val QUICK_DURATION_MS = 160
    const val STANDARD_DURATION_MS = 240
    const val SLOW_DURATION_MS = 360

    val PlayerSheetSpring =
        spring<Float>(
            dampingRatio = 0.88f,
            stiffness = Spring.StiffnessMediumLow,
        )

    val PanelExpandSpring =
        spring<Float>(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        )

    val SelectionSpring =
        spring<Float>(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        )

    fun <T> sizeChangeSpring(): FiniteAnimationSpec<T> =
        spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        )

    fun <T> standardTween(durationMs: Int = STANDARD_DURATION_MS): TweenSpec<T> =
        tween(durationMillis = durationMs, easing = StandardEasing)

    fun <T> quickTween(): TweenSpec<T> = tween(durationMillis = QUICK_DURATION_MS, easing = EmphasizedEasing)

    fun <T> colorTween(durationMs: Int = QUICK_DURATION_MS): TweenSpec<T> =
        tween(durationMillis = durationMs, easing = StandardEasing)

    fun <T> exitTween(durationMs: Int = QUICK_DURATION_MS): TweenSpec<T> =
        tween(durationMillis = durationMs, easing = ExitEasing)
}

internal val LocalReducedMotion = staticCompositionLocalOf<Boolean?> { null }

private fun queryReducedMotion(context: Context): Boolean {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val isLowRam = am?.isLowRamDevice == true
    val animScale =
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
    return isLowRam || animScale <= 0f
}

/**
 * Observes system reduced-motion / low-RAM state once per theme root so child
 * composables read [LocalReducedMotion] without repeated Binder/IPC queries.
 */
@Composable
internal fun rememberObservedReducedMotion(): Boolean {
    val context = LocalContext.current
    var reduced by remember(context) { mutableStateOf(queryReducedMotion(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    reduced = queryReducedMotion(context)
                }
            }
        try {
            resolver.registerContentObserver(uri, false, observer)
        } catch (_: Throwable) {
        }
        onDispose {
            try {
                resolver.unregisterContentObserver(observer)
            } catch (_: Throwable) {
            }
        }
    }
    return reduced
}

/**
 * Returns true on Android Go / low-RAM devices or when user animator scale
 * is disabled, so motion-heavy effects degrade gracefully without lag.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    LocalReducedMotion.current?.let { return it }
    val context = LocalContext.current
    return remember(context) { queryReducedMotion(context) }
}

/**
 * Draw/layer-phase press feedback backed by [Modifier.Node] + [Animatable]
 * (`placeWithLayer`) so taps never allocate `composed` subcompositions or
 * trigger recomposition/relayout of child content.
 */
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.94f,
    enabled: Boolean = true,
): Modifier =
    this then
        PressScaleElement(
            interactionSource = interactionSource,
            pressedScale = pressedScale,
            enabled = enabled,
        )

private data class PressScaleElement(
    val interactionSource: InteractionSource,
    val pressedScale: Float,
    val enabled: Boolean,
) : ModifierNodeElement<PressScaleNode>() {
    override fun create(): PressScaleNode =
        PressScaleNode(
            interactionSource = interactionSource,
            pressedScale = pressedScale,
            enabled = enabled,
        )

    override fun update(node: PressScaleNode) {
        node.update(
            interactionSource = interactionSource,
            pressedScale = pressedScale,
            enabled = enabled,
        )
    }
}

private class PressScaleNode(
    private var interactionSource: InteractionSource,
    private var pressedScale: Float,
    private var enabled: Boolean,
) : Modifier.Node(),
    LayoutModifierNode,
    CompositionLocalConsumerModifierNode {
    private val scale = Animatable(1f)
    private var isPressed = false
    private var collectorJob: Job? = null
    private var animJob: Job? = null

    override val shouldAutoInvalidate: Boolean = false

    override fun onAttach() {
        startCollecting()
    }

    override fun onDetach() {
        collectorJob?.cancel()
        collectorJob = null
        animJob?.cancel()
        animJob = null
        isPressed = false
    }

    fun update(
        interactionSource: InteractionSource,
        pressedScale: Float,
        enabled: Boolean,
    ) {
        val sourceChanged = this.interactionSource != interactionSource
        val targetChanged = this.pressedScale != pressedScale || this.enabled != enabled
        this.interactionSource = interactionSource
        this.pressedScale = pressedScale
        this.enabled = enabled
        if (sourceChanged && isAttached) {
            isPressed = false
            startCollecting()
            syncAnimation()
        } else if (targetChanged && isAttached) {
            syncAnimation()
        }
    }

    private fun startCollecting() {
        collectorJob?.cancel()
        val source = interactionSource
        collectorJob =
            coroutineScope.launch {
                val activePresses = ArrayList<PressInteraction.Press>(2)
                source.interactions.collect { interaction ->
                    when (interaction) {
                        is PressInteraction.Press -> activePresses.add(interaction)
                        is PressInteraction.Release -> activePresses.remove(interaction.press)
                        is PressInteraction.Cancel -> activePresses.remove(interaction.press)
                    }
                    val nowPressed = activePresses.isNotEmpty()
                    if (nowPressed != isPressed) {
                        isPressed = nowPressed
                        syncAnimation()
                    }
                }
            }
    }

    private fun syncAnimation() {
        val reducedMotion =
            currentValueOf(LocalReducedMotion)
                ?: queryReducedMotion(currentValueOf(LocalContext))
        val target = if (enabled && isPressed && !reducedMotion) pressedScale else 1f
        if (scale.targetValue == target) return
        animJob?.cancel()
        animJob =
            coroutineScope.launch {
                if (reducedMotion) {
                    scale.snapTo(target)
                } else {
                    scale.animateTo(
                        targetValue = target,
                        animationSpec = AnsimuzMotion.SelectionSpring,
                    )
                }
            }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val s = scale.value
                scaleX = s
                scaleY = s
            }
        }
    }
}

/**
 * Draw-phase shimmer highlight that caches the gradient [Brush] and reads
 * [progressProvider] only inside [onDrawBehind], avoiding per-frame
 * allocations, recompositions, and relayouts.
 */
fun Modifier.shimmerSweep(
    progressProvider: () -> Float,
    baseColor: Color,
    shineColor: Color,
    bandWidth: Dp = 150.dp,
    sweepSpan: Dp = 420.dp,
): Modifier =
    this.drawWithCache {
        val bandPx = bandWidth.toPx().coerceAtLeast(1f)
        val spanPx = sweepSpan.toPx().coerceAtLeast(bandPx)
        val brush =
            Brush.horizontalGradient(
                colors = listOf(Color.Transparent, shineColor, Color.Transparent),
                startX = 0f,
                endX = bandPx,
            )
        onDrawBehind {
            drawRect(color = baseColor)
            val p = progressProvider().coerceIn(0f, 1f)
            val startX = -bandPx + (spanPx + bandPx * 2f) * p
            translate(left = startX) {
                drawRect(
                    brush = brush,
                    topLeft = androidx.compose.ui.geometry.Offset.Zero,
                    size =
                        androidx.compose.ui.geometry
                            .Size(bandPx, size.height),
                )
            }
        }
    }

fun HapticFeedback.performSubtleTick() {
    performHapticFeedback(HapticFeedbackType.TextHandleMove)
}

fun HapticFeedback.performConfirmTick() {
    performHapticFeedback(HapticFeedbackType.LongPress)
}

/**
 * Applies smooth horizontal fading edges without allocating per-frame gradients
 * or bitmaps, restricting the DstIn gradient blend exclusively to the edge strips.
 */
fun Modifier.fadingHorizontalEdges(edgeWidth: Dp = 14.dp): Modifier =
    this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            val edgePx = edgeWidth.toPx().coerceAtMost(size.width * 0.2f)
            val canDrawEdges = edgePx > 0f && size.width > edgePx * 2f
            val leftBrush =
                if (canDrawEdges) {
                    Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, Color.Black),
                        startX = 0f,
                        endX = edgePx,
                    )
                } else {
                    null
                }
            val rightStartX = size.width - edgePx
            val rightBrush =
                if (canDrawEdges) {
                    Brush.horizontalGradient(
                        colors = listOf(Color.Black, Color.Transparent),
                        startX = rightStartX,
                        endX = size.width,
                    )
                } else {
                    null
                }
            onDrawWithContent {
                drawContent()
                if (leftBrush != null && rightBrush != null) {
                    val edgeSize = Size(edgePx, size.height)
                    drawRect(
                        brush = leftBrush,
                        topLeft = Offset.Zero,
                        size = edgeSize,
                        blendMode = BlendMode.DstIn,
                    )
                    drawRect(
                        brush = rightBrush,
                        topLeft = Offset(rightStartX, 0f),
                        size = edgeSize,
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
        }
