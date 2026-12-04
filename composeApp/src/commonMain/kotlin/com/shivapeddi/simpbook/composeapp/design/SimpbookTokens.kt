package com.shivapeddi.simpbook.composeapp.design

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Simpbook Digital Ruled Ledger — Design Tokens.
 *
 * Aesthetic direction:
 * - Warm porcelain viewport (#F5F5F3) framing luminous white ledger sheets (#FFFFFF).
 * - Crisp hairline horizontal rules (#E6E6E1) and refined record dividers (#DCDCD5).
 * - High-contrast slate charcoal typography (#111315) with calibrated neutral hierarchy.
 * - Restrained semantic financial inks: Terracotta Crimson (Credit / Udhaar) & Pine Emerald (Payment / Jama).
 */
@Immutable
data class SimpbookColors(
    val canvasBackground: Color = Color(0xFFF4F4F1),
    val ledgerSurface: Color = Color(0xFFFFFFFF),
    val ledgerSubtleSurface: Color = Color(0xFFFAFAF8),
    val searchFieldSurface: Color = Color(0xFFF3F3F0),
    val elevatedOverlaySurface: Color = Color(0xFFFFFFFF),
    val inkPrimary: Color = Color(0xFF111315),
    val inkSecondary: Color = Color(0xFF555B62),
    val inkTertiary: Color = Color(0xFF888E96),
    val inkOnDark: Color = Color(0xFFFFFFFF),
    val ruleHairline: Color = Color(0xFFEBEBE6),
    val recordDivider: Color = Color(0xFFDDDCD6),
    val pageBorder: Color = Color(0xFFE4E4DE),
    val accentPrimary: Color = Color(0xFF14171C),
    val accentBlue: Color = Color(0xFF0A66C2),
    val accentBlueSoft: Color = Color(0xFFEAF3FC),
    val creditInk: Color = Color(0xFFC22B2B),
    val creditSoftBg: Color = Color(0xFFFEF2F2),
    val creditBorder: Color = Color(0xFFF9D4D4),
    val paymentInk: Color = Color(0xFF137333),
    val paymentSoftBg: Color = Color(0xFFEDF8F0),
    val paymentBorder: Color = Color(0xFFC7EBD1),
    val warningInk: Color = Color(0xFFB45309),
    val warningSoftBg: Color = Color(0xFFFFF8E6),
    val warningBorder: Color = Color(0xFFF6DFA6),
    val highlightBg: Color = Color(0xFFFEF08A),
    val highlightInk: Color = Color(0xFF111315),
    val dockSurface: Color = Color(0xFFFCFCFA),
    val scrim: Color = Color(0x52111315)
)

@Immutable
data class SimpbookSpacing(
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 20.dp,
    val xxl: Dp = 24.dp,
    val pageHorizontal: Dp = 20.dp
)

@Immutable
data class SimpbookRadius(
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 18.dp,
    val xl: Dp = 24.dp,
    val pill: Dp = 999.dp
)

@Immutable
data class SimpbookFontFamilies(
    val display: FontFamily = FontFamily.SansSerif,
    val body: FontFamily = FontFamily.SansSerif,
    val numeric: FontFamily = FontFamily.Monospace
)
