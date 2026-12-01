package dev.velox.downloader.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.velox.downloader.R

/**
 * Pure AMOLED Pitch-Black dark-only design system engineered for Android 15+,
 * Samsung One UI 7, and 480 DPI OLED panels.
 */
object VeloxColors {
    val PitchBlack = Color(0xFF000000)
    val ObsidianSurface = Color(0xFF07090D)
    val ObsidianCard = Color(0xFF0D1117)
    val ObsidianElevated = Color(0xFF151B24)
    val HairlineBorder = Color(0xFF1E2634)
    val SubtleDivider = Color(0xFF151B24)

    val CyanPrimary = Color(0xFF00D8FF)
    val CyanMuted = Color(0xFF00A8CC)
    val CyanContainer = Color(0xFF042530)
    val SkyGlow = Color(0xFF38BDF8)

    val EmeraldSuccess = Color(0xFF10D98A)
    val EmeraldContainer = Color(0xFF05271B)

    val AmberPaused = Color(0xFFFFAB2E)
    val AmberContainer = Color(0xFF2B1C05)

    val CoralError = Color(0xFFFF4D5E)
    val CoralContainer = Color(0xFF2E0B10)

    val VioletAccent = Color(0xFFA78BFA)

    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFF94A0B2)
    val TextTertiary = Color(0xFF606C80)
}

private val VeloxAmoledColorScheme = darkColorScheme(
    primary = VeloxColors.CyanPrimary,
    onPrimary = VeloxColors.PitchBlack,
    primaryContainer = VeloxColors.CyanContainer,
    onPrimaryContainer = VeloxColors.CyanPrimary,
    secondary = VeloxColors.SkyGlow,
    onSecondary = VeloxColors.PitchBlack,
    secondaryContainer = VeloxColors.ObsidianElevated,
    onSecondaryContainer = VeloxColors.TextPrimary,
    tertiary = VeloxColors.EmeraldSuccess,
    onTertiary = VeloxColors.PitchBlack,
    tertiaryContainer = VeloxColors.EmeraldContainer,
    onTertiaryContainer = VeloxColors.EmeraldSuccess,
    background = VeloxColors.PitchBlack,
    onBackground = VeloxColors.TextPrimary,
    surface = VeloxColors.PitchBlack,
    onSurface = VeloxColors.TextPrimary,
    surfaceVariant = VeloxColors.ObsidianCard,
    onSurfaceVariant = VeloxColors.TextSecondary,
    surfaceContainerLowest = VeloxColors.PitchBlack,
    surfaceContainerLow = VeloxColors.ObsidianSurface,
    surfaceContainer = VeloxColors.ObsidianCard,
    surfaceContainerHigh = VeloxColors.ObsidianElevated,
    surfaceContainerHighest = Color(0xFF1E2634),
    outline = VeloxColors.HairlineBorder,
    outlineVariant = VeloxColors.SubtleDivider,
    error = VeloxColors.CoralError,
    onError = VeloxColors.PitchBlack,
    errorContainer = VeloxColors.CoralContainer,
    onErrorContainer = VeloxColors.CoralError
)

val SpaceGroteskFont = FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal),
    Font(R.font.space_grotesk, FontWeight.Medium),
    Font(R.font.space_grotesk, FontWeight.SemiBold),
    Font(R.font.space_grotesk, FontWeight.Bold)
)

val InterFont = FontFamily(
    Font(R.font.inter, FontWeight.Normal),
    Font(R.font.inter, FontWeight.Medium),
    Font(R.font.inter, FontWeight.SemiBold),
    Font(R.font.inter, FontWeight.Bold)
)

val JetBrainsMonoFont = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium),
    Font(R.font.jetbrains_mono, FontWeight.SemiBold)
)

val VeloxTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = SpaceGroteskFont,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.7).sp,
        fontFeatureSettings = "tnum"
    ),
    headlineLarge = TextStyle(
        fontFamily = SpaceGroteskFont,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = SpaceGroteskFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp
    ),
    titleLarge = TextStyle(
        fontFamily = SpaceGroteskFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = InterFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp
    ),
    titleSmall = TextStyle(
        fontFamily = InterFont,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = InterFont,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = InterFont,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = InterFont,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = InterFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = JetBrainsMonoFont,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontFamily = JetBrainsMonoFont,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = "tnum"
    )
)

val VeloxShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun VeloxAmoledTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VeloxAmoledColorScheme,
        typography = VeloxTypography,
        shapes = VeloxShapes,
        content = content
    )
}
