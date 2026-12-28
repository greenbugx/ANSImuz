package com.greenbugx.ansimuz.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Shared Material 3 dark obsidian surfaces matching FullPlayerScreen.kt.
internal val DockBackground = Color(0xFF000000)
internal val DockSurface = Color(0xFF141416)
internal val DockSurfaceElevated = Color(0xFF262629)
internal val DockOnSurface = Color(0xFFFFFFFF)
internal val DockOnSurfaceMuted = Color(0xFF93939A)
internal val DockOutline = Color(0xFF2B2B30)

internal val AnsimuzBrandRed = Color(0xFFE5484D)
internal val AnsimuzError = Color(0xFFE5484D)
internal val AnsimuzWarning = Color(0xFFF0A500)

internal val AnsimuzLightColorScheme =
    lightColorScheme(
        primary = Color(0xFF111114),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFF0F0F4),
        onPrimaryContainer = Color(0xFF111114),
        secondary = Color(0xFF565460),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFF4F4F7),
        onSecondaryContainer = Color(0xFF1C1B22),
        background = Color(0xFFFFFFFF),
        onBackground = Color(0xFF111114),
        surface = Color(0xFFF4F4F7),
        onSurface = Color(0xFF111114),
        surfaceVariant = Color(0xFFEBEBF0),
        onSurfaceVariant = Color(0xFF706E7A),
        outline = Color(0xFFE2E2E8),
        outlineVariant = Color(0xFFEEEEF3),
        error = AnsimuzError,
        onError = Color(0xFFFFFFFF),
    )

internal val AnsimuzDarkColorScheme =
    darkColorScheme(
        primary = Color(0xFFFFFFFF),
        onPrimary = Color(0xFF000000),
        primaryContainer = Color(0xFF262629),
        onPrimaryContainer = Color(0xFFFFFFFF),
        secondary = Color(0xFFA0A0A8),
        onSecondary = Color(0xFF141416),
        secondaryContainer = Color(0xFF1E1E22),
        onSecondaryContainer = Color(0xFFECECEF),
        background = Color(0xFF000000),
        onBackground = Color(0xFFFFFFFF),
        surface = Color(0xFF141416),
        onSurface = Color(0xFFFFFFFF),
        surfaceVariant = Color(0xFF262629),
        onSurfaceVariant = Color(0xFF93939A),
        outline = Color(0xFF2E2E33),
        outlineVariant = Color(0xFF232327),
        error = AnsimuzError,
        onError = Color(0xFF1A0708),
    )
