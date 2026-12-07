package com.shivapeddi.simpbook.composeapp.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val LocalSimpbookColors = staticCompositionLocalOf { SimpbookColors() }
val LocalSimpbookSpacing = staticCompositionLocalOf { SimpbookSpacing() }
val LocalSimpbookRadius = staticCompositionLocalOf { SimpbookRadius() }
val LocalSimpbookFonts = staticCompositionLocalOf { SimpbookFontFamilies() }

object SimpbookDesign {
    val colors: SimpbookColors
        @Composable
        @ReadOnlyComposable
        get() = LocalSimpbookColors.current

    val spacing: SimpbookSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalSimpbookSpacing.current

    val radius: SimpbookRadius
        @Composable
        @ReadOnlyComposable
        get() = LocalSimpbookRadius.current

    val fonts: SimpbookFontFamilies
        @Composable
        @ReadOnlyComposable
        get() = LocalSimpbookFonts.current
}

private fun buildTypography(fonts: SimpbookFontFamilies): Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = fonts.display,
        fontWeight = FontWeight.SemiBold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.6).sp
    ),
    headlineLarge = TextStyle(
        fontFamily = fonts.display,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = fonts.display,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp
    ),
    titleLarge = TextStyle(
        fontFamily = fonts.display,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = fonts.body,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.1).sp
    ),
    bodyLarge = TextStyle(
        fontFamily = fonts.body,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = fonts.body,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.sp
    ),
    labelLarge = TextStyle(
        fontFamily = fonts.body,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = fonts.body,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = fonts.body,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.5.sp
    )
)

private val SimpbookShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun SimpbookDesignTheme(
    fonts: SimpbookFontFamilies = SimpbookFontFamilies(),
    darkTheme: Boolean = isSystemInDarkTheme(),
    colors: SimpbookColors = if (darkTheme) DarkSimpbookColors else SimpbookColors(),
    content: @Composable () -> Unit
) {
    val materialColors = if (darkTheme) {
        darkColorScheme(
            primary = colors.accentPrimary,
            onPrimary = colors.inkOnDark,
            primaryContainer = colors.accentBlueSoft,
            onPrimaryContainer = colors.accentBlue,
            secondary = colors.accentBlue,
            onSecondary = colors.inkOnDark,
            secondaryContainer = colors.searchFieldSurface,
            onSecondaryContainer = colors.inkPrimary,
            tertiary = colors.paymentInk,
            onTertiary = colors.inkOnDark,
            background = colors.canvasBackground,
            onBackground = colors.inkPrimary,
            surface = colors.ledgerSurface,
            onSurface = colors.inkPrimary,
            surfaceVariant = colors.ledgerSubtleSurface,
            onSurfaceVariant = colors.inkSecondary,
            outline = colors.recordDivider,
            outlineVariant = colors.ruleHairline,
            error = colors.creditInk,
            onError = colors.inkOnDark
        )
    } else {
        lightColorScheme(
            primary = colors.accentPrimary,
            onPrimary = colors.inkOnDark,
            primaryContainer = colors.accentBlueSoft,
            onPrimaryContainer = colors.accentBlue,
            secondary = colors.accentBlue,
            onSecondary = colors.inkOnDark,
            secondaryContainer = colors.searchFieldSurface,
            onSecondaryContainer = colors.inkPrimary,
            tertiary = colors.paymentInk,
            onTertiary = colors.inkOnDark,
            background = colors.canvasBackground,
            onBackground = colors.inkPrimary,
            surface = colors.ledgerSurface,
            onSurface = colors.inkPrimary,
            surfaceVariant = colors.ledgerSubtleSurface,
            onSurfaceVariant = colors.inkSecondary,
            outline = colors.recordDivider,
            outlineVariant = colors.ruleHairline,
            error = colors.creditInk,
            onError = colors.inkOnDark
        )
    }

    CompositionLocalProvider(
        LocalSimpbookColors provides colors,
        LocalSimpbookSpacing provides SimpbookSpacing(),
        LocalSimpbookRadius provides SimpbookRadius(),
        LocalSimpbookFonts provides fonts
    ) {
        MaterialTheme(
            colorScheme = materialColors,
            typography = buildTypography(fonts),
            shapes = SimpbookShapes,
            content = content
        )
    }
}
