package com.greenbugx.ansimuz.ui.theme

import android.app.ActivityManager
import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared ANSImuz motion constants, curves, springs, reduced-motion checks,
 * subtle haptics, and GPU-friendly fading-edge helpers.
 */
object AnsimuzMotion {
    val StandardEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val EmphasizedEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    const val QuickDurationMs = 160
    const val StandardDurationMs = 240
    const val SlowDurationMs = 360

    val PlayerSheetSpring = spring<Float>(
        dampingRatio = 0.88f,
        stiffness = Spring.StiffnessMediumLow,
    )

    val PanelExpandSpring = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    fun <T> standardTween(durationMs: Int = StandardDurationMs): TweenSpec<T> =
        tween(durationMillis = durationMs, easing = StandardEasing)

    fun <T> quickTween(): TweenSpec<T> =
        tween(durationMillis = QuickDurationMs, easing = EmphasizedEasing)
}

/**
 * Returns true on Android Go / low-RAM devices or when user animator scale
 * is disabled, so motion-heavy effects degrade gracefully without lag.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        val animScale = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
        isLowRam || animScale <= 0f
    }
}

fun HapticFeedback.performSubtleTick() {
    performHapticFeedback(HapticFeedbackType.TextHandleMove)
}

fun HapticFeedback.performConfirmTick() {
    performHapticFeedback(HapticFeedbackType.LongPress)
}

/**
 * Applies smooth horizontal fading edges without allocating per-frame bitmaps.
 */
fun Modifier.fadingHorizontalEdges(edgeWidth: Dp = 14.dp): Modifier =
    this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            val edgePx = edgeWidth.toPx().coerceAtMost(size.width * 0.2f)
            if (edgePx <= 0f || size.width <= edgePx * 2f) return@drawWithContent
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, Color.Black),
                    startX = 0f,
                    endX = edgePx,
                ),
                blendMode = BlendMode.DstIn,
            )
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Black, Color.Transparent),
                    startX = size.width - edgePx,
                    endX = size.width,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
