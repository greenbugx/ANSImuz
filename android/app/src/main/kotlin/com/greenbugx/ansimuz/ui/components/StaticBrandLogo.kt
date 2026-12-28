package com.greenbugx.ansimuz.ui.components

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.graphics.createBitmap
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import android.graphics.Canvas as AndroidCanvas

/**
 * Offscreen bitmap cache for static single-frame Lottie brand marks
 * (`images/logo_dark.json`, `images/logo_light.json`) so screens draw one
 * pre-rasterized texture rather than ~1,600 vector rectangles per frame.
 */
internal object StaticBrandLogoCache {
    private const val MAX_WIDTH_PX = 500
    private const val MAX_HEIGHT_PX = 320

    private val bitmaps = ConcurrentHashMap<String, ImageBitmap>()
    private val inFlight = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun getCached(assetName: String): ImageBitmap? = bitmaps[assetName]

    fun prewarm(
        context: Context,
        assetName: String,
    ) {
        if (bitmaps.containsKey(assetName)) return
        val appContext = context.applicationContext
        inFlight.computeIfAbsent(assetName) {
            scope
                .async {
                    rasterizeAsset(appContext, assetName)?.also { bmp ->
                        bitmaps[assetName] = bmp
                    }
                }.also { deferred ->
                    deferred.invokeOnCompletion { inFlight.remove(assetName, deferred) }
                }
        }
    }

    suspend fun load(
        context: Context,
        assetName: String,
    ): ImageBitmap? {
        bitmaps[assetName]?.let { return it }
        val appContext = context.applicationContext
        val deferred =
            inFlight.computeIfAbsent(assetName) {
                scope
                    .async {
                        rasterizeAsset(appContext, assetName)?.also { bmp ->
                            bitmaps[assetName] = bmp
                        }
                    }.also { job ->
                        job.invokeOnCompletion { inFlight.remove(assetName, job) }
                    }
            }
        return deferred.await()
    }

    private fun rasterizeAsset(
        appContext: Context,
        assetName: String,
    ): ImageBitmap? {
        val composition =
            LottieCompositionFactory.fromAssetSync(appContext, assetName).value
                ?: return null
        val compBounds = composition.bounds
        val cw = compBounds.width().coerceAtLeast(1)
        val ch = compBounds.height().coerceAtLeast(1)
        val scale =
            minOf(
                MAX_WIDTH_PX.toFloat() / cw.toFloat(),
                MAX_HEIGHT_PX.toFloat() / ch.toFloat(),
                1f,
            )
        val targetW = (cw * scale).roundToInt().coerceAtLeast(1)
        val targetH = (ch * scale).roundToInt().coerceAtLeast(1)
        val bitmap = createBitmap(targetW, targetH)
        val canvas = AndroidCanvas(bitmap)
        val drawable =
            LottieDrawable().apply {
                setComposition(composition)
                progress = 0f
                setBounds(0, 0, cw, ch)
            }
        canvas.save()
        canvas.scale(targetW.toFloat() / cw.toFloat(), targetH.toFloat() / ch.toFloat())
        drawable.draw(canvas)
        canvas.restore()
        bitmap.prepareToDraw()
        return bitmap.asImageBitmap()
    }
}

@Composable
internal fun StaticBrandLogo(
    assetName: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
) {
    val cached = StaticBrandLogoCache.getCached(assetName)
    val imageBitmap by if (cached != null) {
        remember(assetName, cached) { mutableStateOf<ImageBitmap?>(cached) }
    } else {
        val context = LocalContext.current
        produceState<ImageBitmap?>(initialValue = null, assetName) {
            value = StaticBrandLogoCache.load(context, assetName)
        }
    }
    val bmp = imageBitmap
    if (bmp != null) {
        val painter = remember(bmp) { BitmapPainter(bmp) }
        Image(
            painter = painter,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier,
        )
    } else {
        Spacer(
            modifier =
                if (contentDescription != null) {
                    modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    modifier
                },
        )
    }
}
