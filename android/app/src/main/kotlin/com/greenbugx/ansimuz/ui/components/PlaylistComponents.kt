package com.greenbugx.ansimuz.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.greenbugx.ansimuz.library.CustomPlaylist
import com.greenbugx.ansimuz.library.LibraryRepository
import kotlin.random.Random

private val PLAYLIST_GRADIENTS: List<Pair<Color, Color>> =
    listOf(
        Color(0xFF4C1D95) to Color(0xFFEC4899),
        Color(0xFF0F766E) to Color(0xFF38BDF8),
        Color(0xFF9A3412) to Color(0xFFF59E0B),
        Color(0xFF1D4ED8) to Color(0xFF9333EA),
        Color(0xFF881337) to Color(0xFFF43F5E),
        Color(0xFF166534) to Color(0xFF10B981),
        Color(0xFF3730A3) to Color(0xFF6366F1),
        Color(0xFF701A75) to Color(0xFFD946EF),
    )

private val LIKED_SONGS_START = Color(0xFF4F28E8)
private val LIKED_SONGS_END = Color(0xFFB58DFC)

fun playlistGradientPair(index: Int): Pair<Color, Color> = PLAYLIST_GRADIENTS[index.mod(PLAYLIST_GRADIENTS.size)]

/**
 * Square card artwork for "Liked Songs": vibrant diagonal gradient with a
 * centered white filled heart.
 */
@Composable
fun LikedSongsCoverArt(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    iconSize: Dp = 44.dp,
) {
    Box(
        modifier =
            modifier
                .clip(shape)
                .drawWithCache {
                    val brush =
                        Brush.linearGradient(
                            colors = listOf(LIKED_SONGS_START, LIKED_SONGS_END),
                            start = Offset.Zero,
                            end = Offset(size.width, size.height),
                        )
                    onDrawBehind { drawRect(brush) }
                },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = AnsimuzIcons.HeartFilled,
            contentDescription = "Liked Songs",
            tint = Color.White,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * Renders a custom playlist cover according to the priority rules:
 * 1. User-selected custom cover image ([customCoverUri]), if set.
 * 2. 2x2 collage of 4 song covers ([collageCovers]) once 4+ songs with covers exist.
 * 3. Persisted random gradient background ([gradientIndex]) otherwise.
 */
@Composable
fun CustomPlaylistCoverArt(
    title: String,
    customCoverUri: String?,
    gradientIndex: Int,
    collageCovers: List<String>,
    modifier: Modifier = Modifier,
    sizeTier: ArtworkSizeTier = ArtworkSizeTier.MEDIUM,
    shape: Shape = RoundedCornerShape(16.dp),
    placeholderIconSize: Dp = 36.dp,
) {
    when {
        !customCoverUri.isNullOrBlank() -> {
            AnsimuzArtwork(
                url = customCoverUri,
                contentDescription = title,
                sizeTier = sizeTier,
                shape = shape,
                placeholderIcon = AnsimuzIcons.QueueMusic,
                placeholderIconSize = placeholderIconSize,
                modifier = modifier,
            )
        }
        collageCovers.size >= 4 -> {
            val tileTier =
                if (sizeTier == ArtworkSizeTier.SMALL) {
                    ArtworkSizeTier.SMALL
                } else {
                    ArtworkSizeTier.SMALL
                }
            Column(
                modifier =
                    modifier
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                ) {
                    AnsimuzArtwork(
                        url = collageCovers[0],
                        contentDescription = null,
                        sizeTier = tileTier,
                        shape = RectangleShape,
                        placeholderIconSize = 18.dp,
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                    )
                    AnsimuzArtwork(
                        url = collageCovers[1],
                        contentDescription = null,
                        sizeTier = tileTier,
                        shape = RectangleShape,
                        placeholderIconSize = 18.dp,
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                    )
                }
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                ) {
                    AnsimuzArtwork(
                        url = collageCovers[2],
                        contentDescription = null,
                        sizeTier = tileTier,
                        shape = RectangleShape,
                        placeholderIconSize = 18.dp,
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                    )
                    AnsimuzArtwork(
                        url = collageCovers[3],
                        contentDescription = null,
                        sizeTier = tileTier,
                        shape = RectangleShape,
                        placeholderIconSize = 18.dp,
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                    )
                }
            }
        }
        else -> {
            val (startColor, endColor) =
                remember(gradientIndex) {
                    playlistGradientPair(gradientIndex)
                }
            Box(
                modifier =
                    modifier
                        .clip(shape)
                        .drawWithCache {
                            val brush =
                                Brush.linearGradient(
                                    colors = listOf(startColor, endColor),
                                    start = Offset.Zero,
                                    end = Offset(size.width, size.height),
                                )
                            onDrawBehind { drawRect(brush) }
                        },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AnsimuzIcons.QueueMusic,
                    contentDescription = title,
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.size(placeholderIconSize),
                )
            }
        }
    }
}

private fun requiredImagePermissions(sdkInt: Int = Build.VERSION.SDK_INT): Array<String> =
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

private fun hasImageStoragePermission(
    context: Context,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean {
    if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val visualUserSelected =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            ) == PackageManager.PERMISSION_GRANTED
        if (visualUserSelected) return true
    }
    val primary =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    return ContextCompat.checkSelfPermission(context, primary) == PackageManager.PERMISSION_GRANTED
}

/**
 * Shared dialog for creating a custom playlist (name + optional custom cover
 * from device storage with runtime storage permission check, or generated
 * random gradient background). Used both from Library's "+" card and from
 * "Add to playlist".
 */
@Composable
fun CreatePlaylistDialog(
    onCreate: (name: String, pickedCoverUri: Uri?, gradientIndex: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var pickedCoverUri by remember { mutableStateOf<Uri?>(null) }
    var permissionDeniedMessage by remember { mutableStateOf<String?>(null) }
    val gradientIndex = remember { mutableIntStateOf(Random.nextInt(LibraryRepository.GRADIENT_COUNT)) }

    val imagePickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.GetContent(),
        ) { uri ->
            if (uri != null) {
                pickedCoverUri = uri
                permissionDeniedMessage = null
            }
        }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestMultiplePermissions(),
        ) { results ->
            val granted = results.values.any { it } || hasImageStoragePermission(context)
            if (granted) {
                permissionDeniedMessage = null
                imagePickerLauncher.launch("image/*")
            } else {
                permissionDeniedMessage = "Storage permission is needed to pick a custom cover."
            }
        }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Create playlist",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    CustomPlaylistCoverArt(
                        title = name.ifBlank { "New playlist" },
                        customCoverUri = pickedCoverUri?.toString(),
                        gradientIndex = gradientIndex.intValue,
                        collageCovers = emptyList(),
                        sizeTier = ArtworkSizeTier.SMALL,
                        shape = RoundedCornerShape(16.dp),
                        placeholderIconSize = 30.dp,
                        modifier = Modifier.size(84.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (hasImageStoragePermission(context)) {
                                    imagePickerLauncher.launch("image/*")
                                } else {
                                    permissionLauncher.launch(requiredImagePermissions())
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = AnsimuzIcons.ImagePicker,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(if (pickedCoverUri != null) "Change cover" else "Choose cover")
                        }
                        if (pickedCoverUri != null) {
                            TextButton(
                                onClick = { pickedCoverUri = null },
                                modifier = Modifier.align(Alignment.Start),
                            ) {
                                Text("Use gradient instead")
                            }
                        } else {
                            Text(
                                text = "Uses a gradient until 4+ songs are added.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (permissionDeniedMessage != null) {
                    Text(
                        text = permissionDeniedMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Playlist name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onCreate(name.trim(), pickedCoverUri, gradientIndex.intValue)
                            onDismiss()
                        },
                        enabled = name.trim().isNotEmpty(),
                        shape = RoundedCornerShape(14.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                    ) {
                        Text("Create")
                    }
                }
            }
        }
    }
}

/**
 * Dialog shown when tapping "Add to playlist" on a single song. Lists only
 * user-created custom playlists (never "Liked Songs"), and offers an inline
 * "Create playlist" option using the shared [CreatePlaylistDialog].
 */
@Composable
fun AddToPlaylistDialog(
    songTitle: String,
    customPlaylists: List<CustomPlaylist>,
    onSelectPlaylist: (CustomPlaylist) -> Unit,
    onCreatePlaylist: (name: String, pickedCoverUri: Uri?, gradientIndex: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var showCreateDialog by remember { mutableStateOf(false) }

    if (showCreateDialog) {
        CreatePlaylistDialog(
            onCreate = { name, coverUri, gradientIndex ->
                onCreatePlaylist(name, coverUri, gradientIndex)
                onDismiss()
            },
            onDismiss = { showCreateDialog = false },
        )
        return
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Add to playlist",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = songTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (customPlaylists.isEmpty()) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "No custom playlists yet",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Create your first playlist to add this song.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { showCreateDialog = true },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(
                                imageVector = AnsimuzIcons.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Create playlist")
                        }
                    }
                } else {
                    LazyColumn(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(
                            items = customPlaylists,
                            key = { it.playlistId },
                            contentType = { "custom_playlist_picker_row" },
                        ) { playlist ->
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .border(
                                            width = 1.dp,
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                            shape = RoundedCornerShape(14.dp),
                                        ).clickable {
                                            onSelectPlaylist(playlist)
                                            onDismiss()
                                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CustomPlaylistCoverArt(
                                    title = playlist.name,
                                    customCoverUri = playlist.customCoverUri,
                                    gradientIndex = playlist.gradientIndex,
                                    collageCovers = playlist.collageCovers,
                                    sizeTier = ArtworkSizeTier.SMALL,
                                    shape = RoundedCornerShape(10.dp),
                                    placeholderIconSize = 20.dp,
                                    modifier = Modifier.size(46.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val count = playlist.tracks.size
                                    Text(
                                        text = if (count == 1) "1 song" else "$count songs",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { showCreateDialog = true },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = AnsimuzIcons.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Create playlist")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Close")
                    }
                }
            }
        }
    }
}
