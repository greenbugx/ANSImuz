package com.greenbugx.ansimuz.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import coil.size.Size

/**
 * Shared HTTPS-only artwork composable backed by the application-scoped Coil
 * `2.7.0` [coil.ImageLoader] configured in `AnsimuzApplication`.
 *
 * - Picks a display-appropriate URL via [selectArtworkUrlForTier] for verified
 *   Google artwork hosts so hero/album art stays sharp without over-decoding
 *   small list rows.
 * - Uses explicit memory and disk cache keys bound to the resolved URL so
 *   different resolutions never collide in cache.
 * - Gracefully falls back to [placeholderIcon] on missing, non-HTTPS, invalid,
 *   network-failed, or corrupt image responses without crashing playback.
 */
@Composable
fun AnsimuzArtwork(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    sizeTier: ArtworkSizeTier = ArtworkSizeTier.MEDIUM,
    contentScale: ContentScale = ContentScale.Crop,
    shape: Shape = RoundedCornerShape(16.dp),
    placeholderIcon: ImageVector = AnsimuzIcons.MusicNote,
    placeholderIconSize: Dp = 24.dp,
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onLoadedDimensions: ((widthPx: Int, heightPx: Int) -> Unit)? = null,
    crossfade: Boolean = true,
) {
    val resolvedUrl =
        remember(url, sizeTier) {
            resolveArtworkData(url, sizeTier)
        }
    var loadFailed by remember(resolvedUrl) { mutableStateOf(false) }

    Box(
        modifier =
            modifier
                .clip(shape)
                .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = placeholderIcon,
            contentDescription = if (resolvedUrl == null || loadFailed) contentDescription else null,
            tint = iconTint,
            modifier = Modifier.size(placeholderIconSize),
        )
        if (resolvedUrl != null && !loadFailed) {
            val context = LocalContext.current
            val request =
                remember(resolvedUrl, sizeTier, contentScale, crossfade) {
                    ImageRequest
                        .Builder(context)
                        .data(resolvedUrl)
                        .memoryCacheKey(resolvedUrl)
                        .diskCacheKey(resolvedUrl)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .size(Size(sizeTier.targetPx, sizeTier.targetPx))
                        .precision(Precision.INEXACT)
                        .scale(if (contentScale == ContentScale.Fit) Scale.FIT else Scale.FILL)
                        .crossfade(crossfade)
                        .build()
                }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = contentScale,
                onSuccess = { state ->
                    if (onLoadedDimensions != null) {
                        val drawable = state.result.drawable
                        onLoadedDimensions(drawable.intrinsicWidth, drawable.intrinsicHeight)
                    }
                },
                onError = { loadFailed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun resolveArtworkData(
    rawUrl: String?,
    sizeTier: ArtworkSizeTier,
): String? {
    val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (trimmed.startsWith("file://", ignoreCase = true) ||
        trimmed.startsWith("content://", ignoreCase = true)
    ) {
        return trimmed
    }
    return selectArtworkUrlForTier(trimmed, sizeTier)
}
