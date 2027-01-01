package com.greenbugx.ansimuz.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.taste.ArtistSearchState
import com.greenbugx.ansimuz.taste.TasteArtistOption
import com.greenbugx.ansimuz.taste.TasteGenreOption
import com.greenbugx.ansimuz.taste.TasteLimits
import com.greenbugx.ansimuz.taste.TasteMoodOption
import com.greenbugx.ansimuz.taste.TastePreferences
import com.greenbugx.ansimuz.taste.TasteValidation
import com.greenbugx.ansimuz.ui.components.AnsimuzArtwork
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.ArtworkSizeTier
import com.greenbugx.ansimuz.ui.state.TastePickerUiState
import com.greenbugx.ansimuz.ui.theme.AnsimuzBrandRed
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion
import com.greenbugx.ansimuz.ui.theme.shimmerSweep

@Composable
internal fun TasteWelcomeNameContent(
    username: String,
    error: String?,
    heroSpacerHeight: Dp,
    scrollState: ScrollState,
    bottomPadding: PaddingValues,
    onNameChanged: (String) -> Unit,
    onContinue: () -> Unit,
) {
    val density = LocalDensity.current
    val bottomInset = bottomPadding.calculateBottomPadding() + 32.dp
    val minGapPx = with(density) { 28.dp.roundToPx() }
    val bottomInsetPx = with(density) { bottomInset.roundToPx() }

    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxSize()
                .imePadding(),
    ) {
        val availableHeightPx = (with(density) { maxHeight.roundToPx() } - bottomInsetPx).coerceAtLeast(0)

        Layout(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        bottom = bottomInset,
                    ),
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(heroSpacerHeight))
                    Text(
                        text =
                            buildAnnotatedString {
                                append("Your favourite music\n")
                                withStyle(SpanStyle(color = AnsimuzBrandRed)) {
                                    append("Everywhere")
                                }
                            },
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                    )
                }
                TasteWelcomeControls(
                    username = username,
                    error = error,
                    onNameChanged = onNameChanged,
                    onContinue = onContinue,
                )
            },
        ) { measurables, constraints ->
            val childConstraints = constraints.copy(minWidth = constraints.maxWidth, minHeight = 0)
            val heroPlaceable = measurables[0].measure(childConstraints)
            val controlsPlaceable = measurables[1].measure(childConstraints)
            val minTotalHeight = heroPlaceable.height + minGapPx + controlsPlaceable.height
            val layoutHeight = maxOf(availableHeightPx, minTotalHeight)
            val controlsY = layoutHeight - controlsPlaceable.height
            layout(constraints.maxWidth, layoutHeight) {
                heroPlaceable.placeRelative(0, 0)
                controlsPlaceable.placeRelative(0, controlsY)
            }
        }
    }
}

@Composable
private fun TasteWelcomeControls(
    username: String,
    error: String?,
    onNameChanged: (String) -> Unit,
    onContinue: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OutlinedTextField(
            value = username,
            onValueChange = { raw ->
                onNameChanged(
                    raw
                        .replace('\n', ' ')
                        .replace('\r', ' ')
                        .take(TasteLimits.USERNAME_MAX_LENGTH),
                )
            },
            label = { Text("Your name") },
            placeholder = { Text(TastePreferences.DEFAULT_USER_NAME) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            Text(
                text = "${TasteValidation.cleanUserName(username).length}/${TasteLimits.USERNAME_MAX_LENGTH}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onContinue,
            enabled = error == null,
            shape = CircleShape,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 54.dp),
        ) {
            Text(
                text = "Continue",
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

@Composable
internal fun TasteDoneContent(
    selectedArtists: List<TasteArtistOption>,
    isSaving: Boolean,
    saveError: String?,
    bottomPadding: PaddingValues,
    onStartListening: () -> Unit,
) {
    val showcased = selectedArtists.take(4)
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 24.dp,
                    end = 24.dp,
                    top = 32.dp,
                    bottom = bottomPadding.calculateBottomPadding() + 32.dp,
                ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (showcased.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy((-14).dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                showcased.forEach { artist ->
                    Box(
                        modifier =
                            Modifier
                                .size(78.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.background)
                                .border(2.5.dp, MaterialTheme.colorScheme.background, CircleShape)
                                .padding(2.5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnsimuzArtwork(
                            url = artist.artworkUrl,
                            contentDescription = artist.displayName,
                            modifier = Modifier.fillMaxSize(),
                            sizeTier = ArtworkSizeTier.SMALL,
                            shape = CircleShape,
                            placeholderIcon = AnsimuzIcons.Person,
                            placeholderIconSize = 26.dp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
        Text(
            text =
                buildAnnotatedString {
                    append("Nice, All done!\nNow you are ready for some ")
                    withStyle(SpanStyle(color = AnsimuzBrandRed)) {
                        append("Muzic")
                    }
                },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        if (saveError != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = saveError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(32.dp))
        Button(
            onClick = onStartListening,
            enabled = !isSaving,
            shape = CircleShape,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            modifier =
                Modifier
                    .fillMaxWidth(0.76f)
                    .defaultMinSize(minHeight = 54.dp),
        ) {
            Text(
                text = if (isSaving) "Saving…" else "Start Listening",
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

@Composable
internal fun TasteGenreStep(
    selectedGenres: List<TasteGenreOption>,
    pickerState: TastePickerUiState,
    limitMessage: String?,
    validationError: String?,
    onToggle: (TasteGenreOption, Boolean) -> Unit,
) {
    PickerCounter(
        selected = selectedGenres.size,
        min = TasteLimits.MIN_GENRES,
        max = TasteLimits.MAX_GENRES,
        label = "genres",
    )
    if (pickerState.isLoadingCatalog && !pickerState.catalogLoaded) {
        TasteSkeletonRows()
    } else {
        val options = (pickerState.catalog.genres + selectedGenres).distinctBy { it.id }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            options.forEach { option ->
                val selected = selectedGenres.any { it.id == option.id }
                TasteChoiceChip(
                    label = option.displayName,
                    selected = selected,
                    onToggle = { onToggle(option, selected) },
                )
            }
        }
    }
    PickerFeedback(limitMessage, validationError)
}

@Composable
internal fun TasteMoodStep(
    selectedMoods: List<TasteMoodOption>,
    pickerState: TastePickerUiState,
    limitMessage: String?,
    validationError: String?,
    onToggle: (TasteMoodOption, Boolean) -> Unit,
) {
    PickerCounter(
        selected = selectedMoods.size,
        min = TasteLimits.MIN_MOODS,
        max = TasteLimits.MAX_MOODS,
        label = "moods",
    )
    if (pickerState.isLoadingCatalog && !pickerState.catalogLoaded) {
        TasteSkeletonRows()
    } else {
        val options = (pickerState.catalog.moods + selectedMoods).distinctBy { it.id }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            options.forEach { option ->
                val selected = selectedMoods.any { it.id == option.id }
                TasteChoiceChip(
                    label = option.displayName,
                    selected = selected,
                    onToggle = { onToggle(option, selected) },
                )
            }
        }
    }
    PickerFeedback(limitMessage, validationError)
}

@Composable
internal fun TasteArtistStep(
    selectedArtists: List<TasteArtistOption>,
    pickerState: TastePickerUiState,
    limitMessage: String?,
    validationError: String?,
    onArtistQueryChanged: (String) -> Unit,
    onRetryArtistSearch: () -> Unit,
    onToggle: (TasteArtistOption, Boolean) -> Unit,
) {
    PickerCounter(
        selected = selectedArtists.size,
        min = TasteLimits.MIN_ARTISTS,
        max = TasteLimits.MAX_ARTISTS,
        label = "artists",
    )
    OutlinedTextField(
        value = pickerState.searchQuery,
        onValueChange = onArtistQueryChanged,
        label = { Text("Search artists") },
        placeholder = { Text("Type at least 2 characters") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    val searchState = pickerState.artistSearchState
    val searching = pickerState.searchQuery.trim().length >= 2
    val displayedArtists =
        if (searching) {
            (searchState as? ArtistSearchState.Results)?.artists.orEmpty()
        } else {
            pickerState.artistSuggestions
        }
    ArtistSearchStatusNotice(
        searching = searching,
        searchState = searchState,
        query = pickerState.searchQuery,
        isLoadingSuggestions = pickerState.isLoadingArtists,
        hasDisplayedArtists = displayedArtists.isNotEmpty(),
        onRetryArtistSearch = onRetryArtistSearch,
    )
    val options =
        visibleArtistPickerOptions(
            searching = searching,
            selectedArtists = selectedArtists,
            displayedArtists = displayedArtists,
        )
    if (options.isNotEmpty() && !(searching && searchState is ArtistSearchState.Loading)) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            options.chunked(3).forEach { rowOptions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    rowOptions.forEach { option ->
                        val selected = selectedArtists.any { it.id == option.id }
                        ArtistOptionCell(
                            option = option,
                            selected = selected,
                            modifier = Modifier.weight(1f),
                            onToggle = { onToggle(option, selected) },
                        )
                    }
                    repeat(3 - rowOptions.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
    PickerFeedback(limitMessage, validationError)
}

internal fun visibleArtistPickerOptions(
    searching: Boolean,
    selectedArtists: List<TasteArtistOption>,
    displayedArtists: List<TasteArtistOption>,
): List<TasteArtistOption> =
    if (searching) {
        displayedArtists.distinctBy { it.id }
    } else {
        (selectedArtists + displayedArtists).distinctBy { it.id }
    }

@Composable
private fun ArtistSearchStatusNotice(
    searching: Boolean,
    searchState: ArtistSearchState,
    query: String,
    isLoadingSuggestions: Boolean,
    hasDisplayedArtists: Boolean,
    onRetryArtistSearch: () -> Unit,
) {
    when {
        searching && searchState is ArtistSearchState.Loading -> TasteSkeletonRows(rows = 3)
        searching && searchState is ArtistSearchState.CoolingDown ->
            ArtistSearchNotice(
                message =
                    "Search is cooling down. Try again in " +
                        "${(searchState.retryAfterMs / 1000L).coerceAtLeast(1L)}s.",
                onRetry = onRetryArtistSearch,
            )
        searching && searchState is ArtistSearchState.Unavailable ->
            ArtistSearchNotice(
                message = "Artist search is unavailable right now.",
                onRetry = onRetryArtistSearch,
            )
        searching &&
            searchState is ArtistSearchState.Results &&
            searchState.artists.isEmpty() ->
            Text(
                text = "No artists found for \"${query.trim()}\".",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        !searching && isLoadingSuggestions && !hasDisplayedArtists -> TasteSkeletonRows(rows = 3)
        !searching && !hasDisplayedArtists ->
            Text(
                text = "Artist suggestions are unavailable right now.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
    }
}

@Composable
private fun PickerCounter(
    selected: Int,
    min: Int,
    max: Int,
    label: String,
) {
    val summary =
        if (selected < min) {
            "$selected of $min needed (up to $max)"
        } else {
            "$selected of $max $label selected"
        }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = summary,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "$selected/$max",
            style = MaterialTheme.typography.labelLarge,
            color =
                if (selected >= min) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
        )
    }
}

@Composable
private fun PickerFeedback(
    limitMessage: String?,
    validationMessage: String?,
) {
    val message = limitMessage
    when {
        message != null ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        validationMessage != null ->
            Text(
                text = validationMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
    }
}

@Composable
private fun TasteChoiceChip(
    label: String,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        color =
            if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surface
            },
        contentColor =
            if (selected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        shape = RoundedCornerShape(14.dp),
        border =
            if (selected) {
                null
            } else {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            },
        modifier =
            Modifier
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .semantics {
                    stateDescription = if (selected) "Selected" else "Not selected"
                }.toggleable(
                    value = selected,
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Checkbox,
                    onValueChange = { onToggle() },
                ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
            )
        }
    }
}

@Composable
private fun ArtistOptionCell(
    option: TasteArtistOption,
    selected: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .clip(RoundedCornerShape(16.dp))
                .semantics {
                    stateDescription = if (selected) "Selected" else "Not selected"
                }.toggleable(
                    value = selected,
                    role = Role.Checkbox,
                    onValueChange = { onToggle() },
                ).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(84.dp)
                    .border(
                        width = if (selected) 2.dp else 1.dp,
                        color =
                            if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        shape = CircleShape,
                    ).padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnsimuzArtwork(
                url = option.artworkUrl,
                contentDescription = option.displayName,
                modifier = Modifier.fillMaxSize(),
                sizeTier = ArtworkSizeTier.SMALL,
                shape = CircleShape,
                placeholderIcon = AnsimuzIcons.Person,
                placeholderIconSize = 28.dp,
            )
            if (selected) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AnsimuzIcons.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        Text(
            text = option.displayName,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ArtistSearchNotice(
    message: String,
    onRetry: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = onRetry,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
        ) {
            Text("Retry")
        }
    }
}

@Composable
private fun TasteSkeletonRows(rows: Int = 5) {
    val reducedMotion = rememberReducedMotion()
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val baseColor =
        if (isDark) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
        } else {
            Color(0xFFE2E2E6)
        }
    val shimmer =
        if (reducedMotion) {
            Modifier.background(baseColor)
        } else {
            val transition = rememberInfiniteTransition(label = "taste_skeleton")
            val progress by
                transition.animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec =
                        infiniteRepeatable(
                            animation = tween(durationMillis = 1100, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                    label = "taste_skeleton_progress",
                )
            val shineColor =
                if (isDark) {
                    Color.White.copy(alpha = 0.16f)
                } else {
                    Color.White.copy(alpha = 0.68f)
                }
            Modifier.shimmerSweep(
                progressProvider = { progress },
                baseColor = baseColor,
                shineColor = shineColor,
            )
        }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(rows) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .then(shimmer),
            )
        }
    }
}
