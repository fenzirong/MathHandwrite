package com.mathhandwrite.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// ---------------------------------------------------------------------------
// Palette — refined "ink on warm paper"
// ---------------------------------------------------------------------------

/** Primary ink blue (light theme). */
val InkBlue = Color(0xFF2A4C7D)
val InkBlueDark = Color(0xFF1B3358)
val InkBlueLight = Color(0xFF5C7FA8)
val InkBlueContainer = Color(0xFFD7E2F2)

/** Warm paper tones. */
val WarmPaper = Color(0xFFFBF7EF)
val WarmPaperDim = Color(0xFFF3EDE1)
val PaperOutline = Color(0xFFDCD2C0)

/** Secondary / accent — faded vermilion (assignment red pen). */
val Vermilion = Color(0xFFB4442E)
val VermilionContainer = Color(0xFFF8DAD2)

/** Tertiary — pencil graphite. */
val Graphite = Color(0xFF4A4D52)
val GraphiteContainer = Color(0xFFE3E1DD)

/** Night surface (dark theme). */
val NightSurface = Color(0xFF14181F)
val NightSurfaceVariant = Color(0xFF1E242E)
val NightOutline = Color(0xFF3A4250)

private val LightColors = lightColorScheme(
    primary = InkBlue,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = InkBlueContainer,
    onPrimaryContainer = InkBlueDark,
    secondary = Vermilion,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = VermilionContainer,
    onSecondaryContainer = Color(0xFF4A1409),
    tertiary = Graphite,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = GraphiteContainer,
    onTertiaryContainer = Color(0xFF1F2226),
    background = WarmPaper,
    onBackground = Color(0xFF1A1C1F),
    surface = Color(0xFFFDFBF6),
    onSurface = Color(0xFF1A1C1F),
    surfaceVariant = WarmPaperDim,
    onSurfaceVariant = Color(0xFF4C4A44),
    surfaceContainer = Color(0xFFF7F2E8),
    surfaceContainerHigh = Color(0xFFF1EBDD),
    surfaceContainerHighest = Color(0xFFEAE3D4),
    surfaceContainerLow = Color(0xFFFBF8F1),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    outline = PaperOutline,
    outlineVariant = Color(0xFFEAE3D4),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    inverseSurface = Color(0xFF2F3033),
    inverseOnSurface = Color(0xFFF2F0EC),
    inversePrimary = InkBlueLight,
    scrim = Color(0xFF000000)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA8C4E6),
    onPrimary = Color(0xFF0F2745),
    primaryContainer = Color(0xFF223D5F),
    onPrimaryContainer = Color(0xFFD7E2F2),
    secondary = Color(0xFFE8A493),
    onSecondary = Color(0xFF4A1409),
    secondaryContainer = Color(0xFF6D2A1C),
    onSecondaryContainer = Color(0xFFF8DAD2),
    tertiary = Color(0xFFC6C4BF),
    onTertiary = Color(0xFF2B2D31),
    tertiaryContainer = Color(0xFF3F4247),
    onTertiaryContainer = Color(0xFFE3E1DD),
    background = NightSurface,
    onBackground = Color(0xFFE4E7EC),
    surface = NightSurface,
    onSurface = Color(0xFFE4E7EC),
    surfaceVariant = NightSurfaceVariant,
    onSurfaceVariant = Color(0xFFC1C6D0),
    surfaceContainer = Color(0xFF1A1F27),
    surfaceContainerHigh = Color(0xFF1E242E),
    surfaceContainerHighest = Color(0xFF242B36),
    surfaceContainerLow = Color(0xFF171C23),
    surfaceContainerLowest = Color(0xFF10131A),
    outline = NightOutline,
    outlineVariant = Color(0xFF2A313C),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    inverseSurface = Color(0xFFE4E7EC),
    inverseOnSurface = Color(0xFF2F3033),
    inversePrimary = InkBlue,
    scrim = Color(0xFF000000)
)

// ---------------------------------------------------------------------------
// Typography — serif headings suit the "lecture notes" feel
// ---------------------------------------------------------------------------

private val MathHandwriteTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 52.sp,
        lineHeight = 60.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.15.sp
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.2.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.5.sp
    )
)

// ---------------------------------------------------------------------------
// Theme entry point
// ---------------------------------------------------------------------------

/**
 * App-wide Material 3 theme.
 *
 * @param darkTheme follows the system setting by default.
 */
@Composable
fun MathHandwriteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = MathHandwriteTypography,
        content = content
    )
}
