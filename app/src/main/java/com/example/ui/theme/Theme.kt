package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val BahiKhataColorScheme = lightColorScheme(
    primary = BahiCrimsonCover,
    onPrimary = Color.White,
    primaryContainer = BahiPaperWarm,
    onPrimaryContainer = BahiCrimsonDark,
    secondary = BahiGoldCord,
    onSecondary = BahiInkCharcoal,
    secondaryContainer = BahiPaperAgedEdge,
    onSecondaryContainer = BahiInkCharcoal,
    tertiary = JamaEmeraldInk,
    onTertiary = Color.White,
    background = BahiPaperCream,
    onBackground = BahiInkCharcoal,
    surface = BahiPaperCream,
    onSurface = BahiInkCharcoal,
    surfaceVariant = BahiPaperWarm,
    onSurfaceVariant = BahiInkMuted,
    error = UdhaarCrimsonInk,
    onError = Color.White
)

@Composable
fun SimpbookTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = BahiKhataColorScheme,
        typography = SimpbookTypography,
        content = content
    )
}
