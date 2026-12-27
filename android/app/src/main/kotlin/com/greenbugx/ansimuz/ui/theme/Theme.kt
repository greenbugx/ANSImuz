package com.greenbugx.ansimuz.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

@Composable
fun AnsimuzTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val reducedMotion = rememberObservedReducedMotion()
    CompositionLocalProvider(
        LocalAnsimuzTypography provides AnsimuzTextStyles,
        LocalReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) AnsimuzDarkColorScheme else AnsimuzLightColorScheme,
            typography = AnsimuzTypography,
            content = content,
        )
    }
}
