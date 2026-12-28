package com.greenbugx.ansimuz.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/**
 * Full-bleed, bottom-curved hero cover matching [FullPlayerScreen]'s artwork
 * presentation for catalog detail screens (Album, Playlist, Artist).
 */
@Composable
fun CatalogHeroCover(
    artworkUrl: String?,
    contentDescription: String,
    placeholderIcon: ImageVector,
    modifier: Modifier = Modifier,
) {
    val heroShape =
        RoundedCornerShape(
            topStart = 0.dp,
            topEnd = 0.dp,
            bottomStart = 40.dp,
            bottomEnd = 40.dp,
        )
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(350.dp)
                .clip(heroShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        AnsimuzArtwork(
            url = artworkUrl,
            contentDescription = contentDescription,
            sizeTier = ArtworkSizeTier.HERO,
            shape = RectangleShape,
            placeholderIcon = placeholderIcon,
            placeholderIconSize = 72.dp,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(108.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors =
                                listOf(
                                    Color.Black.copy(alpha = 0.44f),
                                    Color.Transparent,
                                ),
                        ),
                    ),
        )
    }
}

@Composable
fun CatalogHeroBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CatalogHeroActionButton(
        icon = AnsimuzIcons.ArrowBack,
        contentDescription = "Back",
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
fun CatalogHeroActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.34f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
        modifier =
            modifier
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
