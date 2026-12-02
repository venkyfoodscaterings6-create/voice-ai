package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val VoiceAiDarkColorScheme = darkColorScheme(
    primary = CrispIcePrimary,
    onPrimary = DeepCyanOnPrimary,
    primaryContainer = PrimaryContainerDark,
    onPrimaryContainer = OnPrimaryContainerDark,
    secondary = SlateSecondary,
    onSecondary = OnSecondaryDark,
    secondaryContainer = SecondaryContainerDark,
    onSecondaryContainer = OnSecondaryContainerDark,
    tertiary = EmeraldActive,
    onTertiary = DeepCyanOnPrimary,
    tertiaryContainer = EmeraldContainer,
    onTertiaryContainer = EmeraldActive,
    background = ObsidianBackground,
    onBackground = TextPrimaryDark,
    surface = ObsidianSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = TextSecondaryDark,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceHigh,
    surfaceContainerHigh = ObsidianSurfaceHighest,
    outline = ObsidianBorder,
    outlineVariant = ObsidianBorder,
    error = CrimsonError,
    onError = DeepCyanOnPrimary,
    errorContainer = CrimsonContainer,
    onErrorContainer = CrimsonError
)

@Composable
fun VoiceAiTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = VoiceAiDarkColorScheme,
        typography = Typography,
        content = content
    )
}
