package com.greenbugx.ansimuz.ui.screens

import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.greenbugx.ansimuz.music.AudioQualityPreference
import com.greenbugx.ansimuz.playback.AudioFormatMetadata
import com.greenbugx.ansimuz.playback.PlaybackConnectionState
import com.greenbugx.ansimuz.playback.PlaybackSnapshot
import com.greenbugx.ansimuz.ui.components.AnsimuzIcons
import com.greenbugx.ansimuz.ui.components.StatusPill
import com.greenbugx.ansimuz.ui.state.SettingsUiState
import com.greenbugx.ansimuz.ui.state.ThemePreference
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.LocalAnsimuzTypography
import com.greenbugx.ansimuz.ui.theme.pressScale
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenPlaybackService: () -> Unit,
    onOpenResolverBackend: () -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
    audioQualityPreference: AudioQualityPreference = AudioQualityPreference.AUTO,
    onSelectAudioQuality: (AudioQualityPreference) -> Unit = {},
    onOpenTasteProfile: () -> Unit = {},
    onAddAnotherAccount: () -> Unit = {},
    onConnectToPc: () -> Unit = {},
) {
    val context = LocalContext.current
    val appVersion =
        remember(context) {
            runCatching {
                val pm = context.packageManager
                val info =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(context.packageName, 0)
                    }
                info.versionName?.takeIf { it.isNotBlank() }
            }.getOrNull() ?: "1.0.0"
        }

    LazyColumn(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        contentPadding =
            PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = 12.dp,
                bottom = bottomPadding.calculateBottomPadding() + 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(key = "settings_header", contentType = "settings_header") {
            SettingsSubScreenHeader(
                title = "Settings",
                onBack = onBack,
            )
        }

        item(key = "account_section", contentType = "settings_section") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsCategoryTitle("Account")
                AccountSettingsCard(
                    onOpenTasteProfile = onOpenTasteProfile,
                    onAddAnotherAccount = onAddAnotherAccount,
                    onConnectToPc = onConnectToPc,
                )
            }
        }

        item(key = "audio_quality_section", contentType = "settings_section") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsCategoryTitle("Audio Quality")
                AudioQualitySettingsCard(
                    selectedQuality = audioQualityPreference,
                    onSelectQuality = onSelectAudioQuality,
                )
            }
        }

        item(key = "others_section", contentType = "settings_section") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsCategoryTitle("Others")
                SettingsOptionCard(
                    icon = AnsimuzIcons.Brush,
                    title = "Appearance",
                    subtitle = "Customize the look of the app",
                    onClick = onOpenAppearance,
                )
            }
        }

        item(key = "developer_section", contentType = "settings_section") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsCategoryTitle("Developer")
                DeveloperSettingsCard(
                    onOpenPlaybackService = onOpenPlaybackService,
                    onOpenResolverBackend = onOpenResolverBackend,
                )
            }
        }

        item(key = "settings_footer", contentType = "settings_footer") {
            SettingsFooter(appVersion = appVersion)
        }
    }
}

@Composable
private fun SettingsFooter(appVersion: String) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "ANSImuzic Android",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "Composed with \uD83D\uDC97 by 0xNA",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "Version $appVersion",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SettingsOptionGroupCard(content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun SettingsOptionDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun SettingsOptionChevron() {
    Icon(
        imageVector = AnsimuzIcons.ChevronRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(18.dp),
    )
}

@Composable
private fun AccountSettingsCard(
    onOpenTasteProfile: () -> Unit,
    onAddAnotherAccount: () -> Unit,
    onConnectToPc: () -> Unit,
) {
    SettingsOptionGroupCard {
        SettingsOptionRow(
            icon = AnsimuzIcons.Person,
            title = "Your Taste",
            subtitle = "Edit your name, genres, moods, and artists",
            onClick = onOpenTasteProfile,
            trailingContent = { SettingsOptionChevron() },
        )
        SettingsOptionDivider()
        SettingsOptionRow(
            icon = AnsimuzIcons.PersonAdd,
            title = "Add another account",
            subtitle = "Switch or manage multiple profiles",
            onClick = onAddAnotherAccount,
            trailingContent = { StatusPill(text = "Soon") },
        )
        SettingsOptionDivider()
        SettingsOptionRow(
            icon = AnsimuzIcons.DesktopMonitor,
            title = "Connect to PC",
            subtitle = "Link with ANSImuzic on desktop",
            onClick = onConnectToPc,
            trailingContent = { StatusPill(text = "Soon") },
        )
    }
}

@Composable
private fun DeveloperSettingsCard(
    onOpenPlaybackService: () -> Unit,
    onOpenResolverBackend: () -> Unit,
) {
    SettingsOptionGroupCard {
        SettingsOptionRow(
            icon = AnsimuzIcons.Disc,
            title = "Playback Service",
            subtitle = "Services status",
            onClick = onOpenPlaybackService,
            trailingContent = { SettingsOptionChevron() },
        )
        SettingsOptionDivider()
        SettingsOptionRow(
            icon = AnsimuzIcons.Terminal,
            title = "Resolver Backend",
            subtitle = "Realtime Backend Information",
            onClick = onOpenResolverBackend,
            trailingContent = { SettingsOptionChevron() },
        )
    }
}

@Composable
private fun SettingsOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailingContent: @Composable () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailingContent()
    }
}

@Composable
private fun AudioQualitySettingsCard(
    selectedQuality: AudioQualityPreference,
    onSelectQuality: (AudioQualityPreference) -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "Stream quality",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Choose how ANSImuz selects audio streams for playback.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            AudioQualitySegmentedToggle(
                selectedQuality = selectedQuality,
                reducedMotion = reducedMotion,
                onSelectQuality = onSelectQuality,
            )
            Spacer(Modifier.height(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AudioQualityOptionExplanation(
                    label = "AUTO",
                    description = "Automatically selects HIGH on unmetered networks and LOW on metered networks.",
                )
                AudioQualityOptionExplanation(
                    label = "HIGH",
                    description = "Always requests HIGH stream quality, regardless of the active network type.",
                )
                AudioQualityOptionExplanation(
                    label = "LOW",
                    description = "Always requests LOW stream quality, regardless of the active network type.",
                )
            }
        }
    }
}

@Composable
private fun AudioQualitySegmentedToggle(
    selectedQuality: AudioQualityPreference,
    reducedMotion: Boolean,
    onSelectQuality: (AudioQualityPreference) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(3.dp)
                    .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AudioQualityPreference.entries.forEach { option ->
                val selected = selectedQuality == option
                val interactionSource = remember { MutableInteractionSource() }
                val bgColor by animateColorAsState(
                    targetValue =
                        if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            Color.Transparent
                        },
                    animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
                    label = "audio_quality_segment_bg",
                )
                val fgColor by animateColorAsState(
                    targetValue =
                        if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
                    label = "audio_quality_segment_fg",
                )
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 46.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(bgColor)
                            .selectable(
                                selected = selected,
                                interactionSource = interactionSource,
                                indication = null,
                                role = Role.RadioButton,
                                onClick = { onSelectQuality(option) },
                            ).padding(horizontal = 8.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = fgColor,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioQualityOptionExplanation(
    label: String,
    description: String,
) {
    val labelColor = MaterialTheme.colorScheme.onSurface
    val bodyColor = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text =
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = labelColor)) {
                    append("$label: ")
                }
                withStyle(SpanStyle(color = bodyColor)) {
                    append(description)
                }
            },
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
fun SettingsAppearanceScreen(
    state: SettingsUiState,
    onBack: () -> Unit,
    onSelectTheme: (ThemePreference) -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        contentPadding =
            PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = 12.dp,
                bottom = bottomPadding.calculateBottomPadding() + 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "appearance_header", contentType = "settings_header") {
            SettingsSubScreenHeader(
                title = "Appearance",
                onBack = onBack,
            )
        }

        item(key = "theme_card", contentType = "settings_card") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = AnsimuzIcons.Palette,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Theme",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    val reducedMotion = rememberReducedMotion()
                    AppearanceThemeSelector(
                        selectedTheme = state.themePreference,
                        reducedMotion = reducedMotion,
                        onSelectTheme = onSelectTheme,
                    )
                }
            }
        }
    }
}

@Composable
private fun AppearanceThemeSelector(
    selectedTheme: ThemePreference,
    reducedMotion: Boolean,
    onSelectTheme: (ThemePreference) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemePreference.entries.forEach { pref ->
            val selected = selectedTheme == pref
            val interactionSource = remember { MutableInteractionSource() }
            val bgColor by animateColorAsState(
                targetValue =
                    if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
                label = "theme_chip_bg",
            )
            val fgColor by animateColorAsState(
                targetValue =
                    if (selected) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
                label = "theme_chip_fg",
            )
            val icon =
                when (pref) {
                    ThemePreference.SYSTEM -> AnsimuzIcons.ThemeSystem
                    ThemePreference.LIGHT -> AnsimuzIcons.ThemeLight
                    ThemePreference.DARK -> AnsimuzIcons.ThemeDark
                }
            Surface(
                color = bgColor,
                shape = RoundedCornerShape(16.dp),
                modifier =
                    Modifier
                        .weight(1f)
                        .pressScale(interactionSource, pressedScale = 0.95f)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                        ) { onSelectTheme(pref) },
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 11.dp),
                    horizontalArrangement =
                        Arrangement.spacedBy(
                            6.dp,
                            Alignment.CenterHorizontally,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = fgColor,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = pref.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = fgColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun SettingsPlaybackServiceScreen(
    connectionState: PlaybackConnectionState,
    playback: PlaybackSnapshot,
    onBack: () -> Unit,
    onReconnect: () -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        contentPadding =
            PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = 12.dp,
                bottom = bottomPadding.calculateBottomPadding() + 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "playback_header", contentType = "settings_header") {
            SettingsSubScreenHeader(
                title = "Playback Service",
                onBack = onBack,
            )
        }

        item(key = "playback_card", contentType = "settings_card") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = AnsimuzIcons.Disc,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "Service Status",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        StatusPill(text = connectionState.name)
                    }
                    Spacer(Modifier.height(12.dp))
                    SettingsInfoRow(
                        icon = AnsimuzIcons.Globe,
                        label = "Connection",
                        value = connectionState.name,
                    )
                    SettingsInfoRow(
                        icon = AnsimuzIcons.Play,
                        label = "State",
                        value = playback.state.name,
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
                    val primaryFormatLabel =
                        formatDisplay.codec ?: formatDisplay.rawMimeType?.let { "Audio" }
                    primaryFormatLabel?.let { label ->
                        SettingsInfoRow(
                            icon = AnsimuzIcons.MusicNote,
                            label = "Format",
                            value = label,
                        )
                    }
                    formatDisplay.sampleRateLabel?.let { rate ->
                        SettingsInfoRow(
                            icon = AnsimuzIcons.Equalizer,
                            label = "Sample rate",
                            value = rate,
                        )
                    }
                    formatDisplay.bitrateLabel?.let { bitrate ->
                        SettingsInfoRow(
                            label = "Bitrate",
                            value = bitrate,
                        )
                    }
                    formatDisplay.channelLabel?.let { channels ->
                        SettingsInfoRow(
                            label = "Channels",
                            value = channels,
                        )
                    }
                    formatDisplay.rawMimeType?.let { mime ->
                        SettingsInfoRow(
                            label = "MIME type",
                            value = mime,
                        )
                    }
                    if (connectionState != PlaybackConnectionState.CONNECTED) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = onReconnect, shape = RoundedCornerShape(18.dp)) {
                            Text("Reconnect")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsResolverBackendScreen(
    state: SettingsUiState,
    onBack: () -> Unit,
    onRefreshStatus: () -> Unit,
    bottomPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) {
        if (state.resolverStatus == null && !state.isLoadingStatus) {
            onRefreshStatus()
        }
    }

    LazyColumn(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        contentPadding =
            PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = 12.dp,
                bottom = bottomPadding.calculateBottomPadding() + 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "resolver_header", contentType = "settings_header") {
            SettingsSubScreenHeader(
                title = "Resolver Backend",
                onBack = onBack,
            )
        }

        item(key = "resolver_runtime_card", contentType = "settings_card") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = AnsimuzIcons.Terminal,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "Backend",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        if (state.isLoadingStatus) {
                            StatusPill(text = "Refreshing…")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    when {
                        state.resolverStatus != null -> {
                            val s = state.resolverStatus
                            SettingsInfoRow(
                                icon = AnsimuzIcons.Terminal,
                                label = "Backend",
                                value = s.pythonVersion,
                            )
                            SettingsInfoRow(
                                icon = AnsimuzIcons.Play,
                                label = "Stream resolver",
                                value = s.ytdlpVersion,
                            )
                            SettingsInfoRow(
                                icon = AnsimuzIcons.Sparkle,
                                label = "Challenge JS",
                                value = s.ejsVersion,
                            )
                            SettingsInfoRow(
                                icon = AnsimuzIcons.Bolt,
                                label = "JS runtime",
                                value = "${s.jsRuntime.engine ?: s.jsRuntime.mode} ${s.jsRuntime.version ?: ""}".trim(),
                            )
                        }

                        state.statusError != null -> {
                            Text(
                                text = state.statusError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        else -> {
                            Text(
                                text = "Initialized lazily on first playback.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = onRefreshStatus, shape = RoundedCornerShape(18.dp)) {
                        Icon(
                            imageVector = AnsimuzIcons.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Refresh status")
                    }
                }
            }
        }

        state.debugMetrics?.let { m ->
            item(key = "metadata_cache_card", contentType = "settings_card") {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        SettingsCardHeader(
                            icon = AnsimuzIcons.Database,
                            title = "Metadata cache",
                        )
                        Spacer(Modifier.height(10.dp))
                        SettingsInfoRow(label = "Fresh hits", value = m.metadataCacheHitsFresh.toString())
                        SettingsInfoRow(label = "Stale hits", value = m.metadataCacheHitsStale.toString())
                        SettingsInfoRow(label = "Misses", value = m.metadataCacheMisses.toString())
                    }
                }
            }

            item(key = "stream_cache_card", contentType = "settings_card") {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        SettingsCardHeader(
                            icon = AnsimuzIcons.Bolt,
                            title = "Stream cache",
                        )
                        Spacer(Modifier.height(10.dp))
                        SettingsInfoRow(label = "Hits", value = m.streamCacheHits.toString())
                        SettingsInfoRow(label = "Entries", value = m.streamCacheEntries.toString())
                        SettingsInfoRow(label = "Misses", value = m.streamCacheMisses.toString())
                    }
                }
            }

            item(key = "endpoints_card", contentType = "settings_card") {
                val parsedEndpoints =
                    remember(m.endpointSummary) {
                        parseEndpointSummaryRows(m.endpointSummary)
                    }
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        SettingsCardHeader(
                            icon = AnsimuzIcons.Globe,
                            title = "Endpoints",
                        )
                        Spacer(Modifier.height(10.dp))
                        if (parsedEndpoints.isNotEmpty()) {
                            parsedEndpoints.forEach { (label, value) ->
                                SettingsInfoRow(label = label, value = value)
                            }
                        } else {
                            Text(
                                text = m.endpointSummary,
                                style = LocalAnsimuzTypography.current.monoDiagnostic,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSubScreenHeader(
    title: String,
    onBack: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = CircleShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = AnsimuzIcons.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SettingsCategoryTitle(title: String) {
    Text(
        text = title,
        style = LocalAnsimuzTypography.current.sectionHeader,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun SettingsCardHeader(
    icon: ImageVector,
    title: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun SettingsOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    SettingsOptionGroupCard {
        SettingsOptionRow(
            icon = icon,
            title = title,
            subtitle = subtitle,
            onClick = onClick,
            trailingContent = { SettingsOptionChevron() },
        )
    }
}

@Composable
private fun SettingsInfoRow(
    label: String,
    value: String,
    icon: ImageVector? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = LocalAnsimuzTypography.current.monoDiagnostic,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.2f),
        )
    }
}

private fun parseEndpointSummaryRows(summary: String): List<Pair<String, String>> {
    if (summary.isBlank()) return emptyList()
    return summary.split(',').mapNotNull { part ->
        val idx = part.indexOf('=')
        if (idx <= 0) return@mapNotNull null
        val rawKey = part.substring(0, idx).trim()
        val rawValue = part.substring(idx + 1).trim()
        if (rawKey.isEmpty() || rawValue.isEmpty()) return@mapNotNull null
        val label =
            when (rawKey) {
                "requests" -> "Requests"
                "failures" -> "Failures"
                "rateLimited" -> "Rate limited"
                "avgLatencyMs" -> "Avg latency"
                "statusCodes" -> "Status codes"
                else -> rawKey
            }
        val value = if (rawKey == "avgLatencyMs") "$rawValue ms" else rawValue
        label to value
    }
}
