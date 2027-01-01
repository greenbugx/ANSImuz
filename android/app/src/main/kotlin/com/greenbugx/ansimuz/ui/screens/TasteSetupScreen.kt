package com.greenbugx.ansimuz.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition
import com.greenbugx.ansimuz.taste.TasteArtistOption
import com.greenbugx.ansimuz.taste.TasteGenreOption
import com.greenbugx.ansimuz.taste.TasteLimits
import com.greenbugx.ansimuz.taste.TasteMoodOption
import com.greenbugx.ansimuz.taste.TastePreferences
import com.greenbugx.ansimuz.taste.TasteSelection
import com.greenbugx.ansimuz.taste.TasteValidation
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.StaticBrandLogo
import com.greenbugx.ansimuz.ui.state.TastePickerUiState
import com.greenbugx.ansimuz.ui.state.TasteUiState
import com.greenbugx.ansimuz.ui.theme.AnsimuzBrandRed
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.LocalAnsimuzTypography
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

private const val STEP_COUNT = 4
private const val STEP_NAME = 0
private const val STEP_GENRES = 1
private const val STEP_MOODS = 2
private const val STEP_ARTISTS = 3
private const val STEP_DONE = 4
private const val MAX_ARTIST_QUERY_INPUT = 80
private const val LOGO_ASPECT = 250f / 160f
private val WELCOME_LOGO_HEIGHT_DP = 72.dp
private val WELCOME_ROLL_SIZE_DP = 228.dp
private val HEADER_LOGO_HEIGHT_DP = 34.dp

/**
 * Multi-step taste setup flow with an animated brand hero -> top-left header
 * transition matching [HomeScreen]. Genres and moods can be skipped to advance
 * to the next step (never bypassing onboarding to Home), while name and
 * artists are required before the completion summary screen.
 */
@Composable
fun TasteSetupScreen(
    state: TasteUiState,
    pickerState: TastePickerUiState,
    editing: Boolean,
    onExit: () -> Unit,
    onSkip: () -> Unit,
    onLoadPicker: () -> Unit,
    onArtistQueryChanged: (String) -> Unit,
    onRetryArtistSearch: () -> Unit,
    onClearError: () -> Unit,
    onSave: (TasteSelection) -> Unit,
    bottomPadding: PaddingValues = PaddingValues(0.dp),
    allowExitFromFirstStep: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val alreadyHydrated = state.preferencesLoaded && (!editing || state.selectionLoaded)
    var hydrated by rememberSaveable { mutableStateOf(alreadyHydrated) }
    var step by rememberSaveable { mutableIntStateOf(STEP_NAME) }
    var limitMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable(stateSaver = TasteDraftSaver) {
        mutableStateOf(initialDraft(state, editing))
    }

    val handleBack: () -> Unit = {
        limitMessage = null
        when {
            step > STEP_NAME -> step -= 1
            allowExitFromFirstStep || editing -> onExit()
            else -> Unit
        }
    }

    BackHandler(enabled = step > STEP_NAME || allowExitFromFirstStep || editing, onBack = handleBack)

    LaunchedEffect(Unit) {
        onLoadPicker()
        onClearError()
    }

    LaunchedEffect(alreadyHydrated, editing) {
        if (!hydrated && alreadyHydrated) {
            draft = initialDraft(state, editing)
            hydrated = true
        }
    }

    val reducedMotion = rememberReducedMotion()
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val logoAsset = if (isDark) "images/logo_dark.json" else "images/logo_light.json"
    val welcomeAnimationAsset =
        if (isDark) "animations/dino_roll_dark.json" else "animations/dino_roll_light.json"
    val heroProgress by
        animateFloatAsState(
            targetValue = if (step == STEP_NAME) 0f else 1f,
            animationSpec =
                if (reducedMotion) {
                    snap()
                } else {
                    AnsimuzMotion.standardTween(AnsimuzMotion.SLOW_DURATION_MS)
                },
            label = "taste_hero_progress",
        )
    val logoAlpha by
        animateFloatAsState(
            targetValue = if (step == STEP_NAME || step == STEP_DONE) 0f else 1f,
            animationSpec = if (reducedMotion) snap() else AnsimuzMotion.quickTween(),
            label = "taste_logo_alpha",
        )

    val density = LocalDensity.current
    val welcomeScrollState = rememberScrollState()

    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val welcomeLogoTopDp = ((maxHeight * 0.31f).coerceIn(20.dp, 260.dp))

        TasteSetupAnimatedStepBody(
            step = step,
            draft = draft,
            state = state,
            pickerState = pickerState,
            editing = editing,
            reducedMotion = reducedMotion,
            limitMessage = limitMessage,
            welcomeLogoTopDp = welcomeLogoTopDp,
            welcomeScrollState = welcomeScrollState,
            heroProgressProvider = { heroProgress },
            bottomPadding = bottomPadding,
            onBack = handleBack,
            onExit = onExit,
            onStepChange = { nextStep ->
                limitMessage = null
                onClearError()
                step = nextStep
            },
            onDraftChanged = { nextDraft, nextLimit ->
                draft = nextDraft
                limitMessage = nextLimit
                onClearError()
            },
            onArtistQueryChanged = { raw ->
                limitMessage = null
                onClearError()
                onArtistQueryChanged(raw.take(MAX_ARTIST_QUERY_INPUT))
            },
            onRetryArtistSearch = onRetryArtistSearch,
            onSave = onSave,
        )

        TasteSetupHeroOverlay(
            step = step,
            maxWidthPx = maxWidthPx,
            welcomeLogoTopDp = welcomeLogoTopDp,
            welcomeScrollState = welcomeScrollState,
            heroProgressProvider = { heroProgress },
            logoAlphaProvider = { logoAlpha },
            logoAsset = logoAsset,
            welcomeAnimationAsset = welcomeAnimationAsset,
            reducedMotion = reducedMotion,
        )
    }
}

@Composable
private fun TasteSetupHeroOverlay(
    step: Int,
    maxWidthPx: Float,
    welcomeLogoTopDp: androidx.compose.ui.unit.Dp,
    welcomeScrollState: ScrollState,
    heroProgressProvider: () -> Float,
    logoAlphaProvider: () -> Float,
    logoAsset: String,
    welcomeAnimationAsset: String,
    reducedMotion: Boolean,
) {
    val density = LocalDensity.current
    val welcomeLogoW = with(density) { (WELCOME_LOGO_HEIGHT_DP * LOGO_ASPECT).toPx() }
    val welcomeRollSizePx = with(density) { WELCOME_ROLL_SIZE_DP.toPx() }
    val rollOffsetY = with(density) { ((WELCOME_ROLL_SIZE_DP - WELCOME_LOGO_HEIGHT_DP) * 0.5f).toPx() }
    val startX = (maxWidthPx - welcomeLogoW) * 0.5f
    val rollStartX = (maxWidthPx - welcomeRollSizePx) * 0.5f
    val startY = with(density) { welcomeLogoTopDp.toPx() }
    val rollStartY = startY - rollOffsetY
    val endX = with(density) { 20.dp.toPx() }
    val endY = with(density) { 12.dp.toPx() }
    val endScale = HEADER_LOGO_HEIGHT_DP / WELCOME_LOGO_HEIGHT_DP
    val showWelcomeLottie = step == STEP_NAME || heroProgressProvider() < 0.99f

    if (showWelcomeLottie) {
        TasteWelcomeDinoLottie(
            assetName = welcomeAnimationAsset,
            isPlaying = step == STEP_NAME && !reducedMotion,
            modifier =
                Modifier
                    .graphicsLayer {
                        val t = heroProgressProvider()
                        val scrollY = if (step == STEP_NAME) welcomeScrollState.value.toFloat() else 0f
                        translationX = rollStartX
                        translationY = rollStartY - scrollY
                        alpha = if (step == STEP_DONE) 0f else (1f - t).coerceIn(0f, 1f)
                    }.size(WELCOME_ROLL_SIZE_DP),
        )
    }

    // Shared brand logo that glides smoothly into the top-left Home position on later steps.
    StaticBrandLogo(
        assetName = logoAsset,
        contentDescription = null,
        modifier =
            Modifier
                .graphicsLayer {
                    val t = heroProgressProvider()
                    val scale = lerp(1f, endScale, t)
                    val scrollY = if (step == STEP_NAME) welcomeScrollState.value.toFloat() else 0f
                    translationX = lerp(startX, endX, t)
                    translationY = lerp(startY - scrollY, endY, t)
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(0f, 0f)
                    alpha = logoAlphaProvider()
                }.height(WELCOME_LOGO_HEIGHT_DP)
                .aspectRatio(LOGO_ASPECT),
    )
}

@Composable
private fun TasteWelcomeDinoLottie(
    assetName: String,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val composition by rememberLottieComposition(LottieCompositionSpec.Asset(assetName))
    val loopProgress by
        animateLottieCompositionAsState(
            composition = composition,
            isPlaying = isPlaying,
            iterations = LottieConstants.IterateForever,
            speed = 1f,
        )
    Box(
        modifier =
            modifier.semantics {
                contentDescription = "ANSImuzic"
            },
        contentAlignment = Alignment.Center,
    ) {
        LottieAnimation(
            composition = composition,
            progress = { loopProgress },
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun TasteSetupAnimatedStepBody(
    step: Int,
    draft: TasteSetupDraft,
    state: TasteUiState,
    pickerState: TastePickerUiState,
    editing: Boolean,
    reducedMotion: Boolean,
    limitMessage: String?,
    welcomeLogoTopDp: androidx.compose.ui.unit.Dp,
    welcomeScrollState: ScrollState,
    heroProgressProvider: () -> Float,
    bottomPadding: PaddingValues,
    onBack: () -> Unit,
    onExit: () -> Unit,
    onStepChange: (Int) -> Unit,
    onDraftChanged: (TasteSetupDraft, String?) -> Unit,
    onArtistQueryChanged: (String) -> Unit,
    onRetryArtistSearch: () -> Unit,
    onSave: (TasteSelection) -> Unit,
) {
    AnimatedContent(
        targetState = step,
        transitionSpec = {
            if (reducedMotion) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                fadeIn(AnsimuzMotion.standardTween()) togetherWith fadeOut(AnsimuzMotion.exitTween())
            }
        },
        label = "taste_step_content",
        modifier = Modifier.fillMaxSize(),
    ) { targetStep ->
        when (targetStep) {
            STEP_NAME ->
                TasteWelcomeNameContent(
                    username = draft.username,
                    error = currentStepError(STEP_NAME, draft),
                    heroSpacerHeight = welcomeLogoTopDp + WELCOME_LOGO_HEIGHT_DP + 68.dp,
                    scrollState = welcomeScrollState,
                    bottomPadding = bottomPadding,
                    onNameChanged = { next -> onDraftChanged(draft.copy(username = next), null) },
                    onContinue = { onStepChange(STEP_GENRES) },
                )

            STEP_DONE ->
                TasteDoneContent(
                    selectedArtists = draft.artists,
                    isSaving = state.isSaving,
                    saveError = state.saveError,
                    bottomPadding = bottomPadding,
                    onStartListening = {
                        onSave(
                            TasteSelection(
                                userName = TasteValidation.cleanUserName(draft.username),
                                genres = draft.genres,
                                moods = draft.moods,
                                artists = draft.artists,
                            ),
                        )
                    },
                )

            else ->
                TasteSelectionStepScaffold(
                    step = targetStep,
                    draft = draft,
                    pickerState = pickerState,
                    editing = editing,
                    limitMessage = limitMessage,
                    stepError = currentStepError(targetStep, draft),
                    saveError = state.saveError,
                    wordmarkAlphaProvider = {
                        ((heroProgressProvider() - 0.35f).coerceIn(0f, 0.65f)) / 0.65f
                    },
                    bottomPadding = bottomPadding,
                    onBack = onBack,
                    onSkipStep = {
                        when (targetStep) {
                            STEP_GENRES -> {
                                val nextDraft =
                                    if (draft.genres.size < TasteLimits.MIN_GENRES) {
                                        draft.copy(genres = emptyList())
                                    } else {
                                        draft
                                    }
                                onDraftChanged(nextDraft, null)
                                onStepChange(STEP_MOODS)
                            }
                            STEP_MOODS -> {
                                val nextDraft =
                                    if (draft.moods.size < TasteLimits.MIN_MOODS) {
                                        draft.copy(moods = emptyList())
                                    } else {
                                        draft
                                    }
                                onDraftChanged(nextDraft, null)
                                onStepChange(STEP_ARTISTS)
                            }
                        }
                    },
                    onCancelEdit = onExit,
                    onDraftChanged = onDraftChanged,
                    onArtistQueryChanged = onArtistQueryChanged,
                    onRetryArtistSearch = onRetryArtistSearch,
                    onContinue = {
                        onStepChange(if (targetStep == STEP_ARTISTS) STEP_DONE else targetStep + 1)
                    },
                )
        }
    }
}

@Composable
private fun TasteSelectionStepScaffold(
    step: Int,
    draft: TasteSetupDraft,
    pickerState: TastePickerUiState,
    editing: Boolean,
    limitMessage: String?,
    stepError: String?,
    saveError: String?,
    wordmarkAlphaProvider: () -> Float,
    bottomPadding: PaddingValues,
    onBack: () -> Unit,
    onSkipStep: () -> Unit,
    onCancelEdit: () -> Unit,
    onDraftChanged: (TasteSetupDraft, String?) -> Unit,
    onArtistQueryChanged: (String) -> Unit,
    onRetryArtistSearch: () -> Unit,
    onContinue: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        TasteBrandTopBar(
            step = step,
            editing = editing,
            wordmarkAlphaProvider = wordmarkAlphaProvider,
            onBack = onBack,
            onSkipStep = onSkipStep,
            onCancelEdit = onCancelEdit,
        )

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TasteStepIntro(step = step, editing = editing)
            when (step) {
                STEP_GENRES ->
                    TasteGenreStep(
                        selectedGenres = draft.genres,
                        pickerState = pickerState,
                        limitMessage = limitMessage,
                        validationError = stepError,
                        onToggle = { option, selected ->
                            val (next, msg) = toggleGenre(draft.genres, option, selected)
                            onDraftChanged(draft.copy(genres = next), msg)
                        },
                    )
                STEP_MOODS ->
                    TasteMoodStep(
                        selectedMoods = draft.moods,
                        pickerState = pickerState,
                        limitMessage = limitMessage,
                        validationError = stepError,
                        onToggle = { option, selected ->
                            val (next, msg) = toggleMood(draft.moods, option, selected)
                            onDraftChanged(draft.copy(moods = next), msg)
                        },
                    )
                STEP_ARTISTS ->
                    TasteArtistStep(
                        selectedArtists = draft.artists,
                        pickerState = pickerState,
                        limitMessage = limitMessage,
                        validationError = stepError,
                        onArtistQueryChanged = onArtistQueryChanged,
                        onRetryArtistSearch = onRetryArtistSearch,
                        onToggle = { option, selected ->
                            val (next, msg) = toggleArtist(draft.artists, option, selected)
                            onDraftChanged(draft.copy(artists = next), msg)
                        },
                    )
            }
            if (saveError != null) {
                Text(
                    text = saveError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(4.dp))
        }

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        top = 12.dp,
                        bottom = bottomPadding.calculateBottomPadding() + 16.dp,
                    ),
        ) {
            Button(
                onClick = onContinue,
                enabled = stepError == null,
                shape = RoundedCornerShape(16.dp),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp),
            ) {
                Text(
                    text = "Continue",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

@Composable
private fun TasteBrandTopBar(
    step: Int,
    editing: Boolean,
    wordmarkAlphaProvider: () -> Float,
    onBack: () -> Unit,
    onSkipStep: () -> Unit,
    onCancelEdit: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Spacer(Modifier.width(HEADER_LOGO_HEIGHT_DP * LOGO_ASPECT))
        Text(
            text =
                buildAnnotatedString {
                    append("ANSI")
                    withStyle(SpanStyle(color = AnsimuzBrandRed)) {
                        append("muzic")
                    }
                },
            style = LocalAnsimuzTypography.current.brandWordmark,
            color = MaterialTheme.colorScheme.onBackground,
            modifier =
                Modifier
                    .weight(1f)
                    .graphicsLayer { alpha = wordmarkAlphaProvider() },
        )
        if (step == STEP_GENRES || step == STEP_MOODS) {
            TextButton(
                onClick = onSkipStep,
                modifier = Modifier.defaultMinSize(minHeight = 40.dp),
            ) {
                Text("Skip")
            }
        } else if (editing) {
            TextButton(
                onClick = onCancelEdit,
                modifier = Modifier.defaultMinSize(minHeight = 40.dp),
            ) {
                Text("Cancel")
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = CircleShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onBack),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = AnsimuzIcons.ArrowBack,
                    contentDescription = "Previous step",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun TasteStepIntro(
    step: Int,
    editing: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Step ${step + 1} of $STEP_COUNT",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stepTitle(step),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = stepSubtitle(step, editing),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun initialDraft(
    state: TasteUiState,
    editing: Boolean,
): TasteSetupDraft =
    TasteSetupDraft(
        username = state.preferences.userName.ifBlank { TastePreferences.DEFAULT_USER_NAME },
        genres = if (editing) state.selection.genres else emptyList(),
        moods = if (editing) state.selection.moods else emptyList(),
        artists = if (editing) state.selection.artists else emptyList(),
    )

private fun currentStepError(
    step: Int,
    draft: TasteSetupDraft,
): String? =
    when (step) {
        STEP_NAME -> TasteValidation.validateUserName(draft.username)
        STEP_GENRES -> TasteValidation.validateGenreCount(draft.genres.size)
        STEP_MOODS -> TasteValidation.validateMoodCount(draft.moods.size)
        STEP_ARTISTS -> TasteValidation.validateArtistCount(draft.artists.size)
        else -> null
    }

private fun toggleGenre(
    current: List<TasteGenreOption>,
    option: TasteGenreOption,
    selected: Boolean,
): Pair<List<TasteGenreOption>, String?> =
    when {
        selected -> current.filterNot { it.id == option.id } to null
        current.size >= TasteLimits.MAX_GENRES ->
            current to "You can pick up to ${TasteLimits.MAX_GENRES} genres."
        else -> (current + option) to null
    }

private fun toggleMood(
    current: List<TasteMoodOption>,
    option: TasteMoodOption,
    selected: Boolean,
): Pair<List<TasteMoodOption>, String?> =
    when {
        selected -> current.filterNot { it.id == option.id } to null
        current.size >= TasteLimits.MAX_MOODS ->
            current to "You can pick up to ${TasteLimits.MAX_MOODS} moods."
        else -> (current + option) to null
    }

private fun toggleArtist(
    current: List<TasteArtistOption>,
    option: TasteArtistOption,
    selected: Boolean,
): Pair<List<TasteArtistOption>, String?> =
    when {
        selected -> current.filterNot { it.id == option.id } to null
        current.size >= TasteLimits.MAX_ARTISTS ->
            current to "You can pick up to ${TasteLimits.MAX_ARTISTS} artists."
        else -> (current + option) to null
    }

private fun stepTitle(step: Int): String =
    when (step) {
        STEP_GENRES -> "Pick your favorite genres"
        STEP_MOODS -> "What's your vibe?"
        else -> "Pick artists you love"
    }

private fun stepSubtitle(
    step: Int,
    editing: Boolean,
): String =
    when (step) {
        STEP_GENRES ->
            if (editing) {
                "Choose ${TasteLimits.MIN_GENRES} to ${TasteLimits.MAX_GENRES} genres for your feed."
            } else {
                "Choose ${TasteLimits.MIN_GENRES} to ${TasteLimits.MAX_GENRES} genres to shape your Home feed."
            }
        STEP_MOODS ->
            "Choose ${TasteLimits.MIN_MOODS} to ${TasteLimits.MAX_MOODS} moods for your feed."
        else ->
            "Choose ${TasteLimits.MIN_ARTISTS} to ${TasteLimits.MAX_ARTISTS} artists to seed recommendations."
    }
