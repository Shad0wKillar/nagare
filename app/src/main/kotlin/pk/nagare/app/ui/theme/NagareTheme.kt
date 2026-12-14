package pk.nagare.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItemColors
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM,
}

@Immutable
data class NagareSemanticColors(
    val inflow: Color,
    val inflowContainer: Color,
    val outflow: Color,
    val outflowContainer: Color,
    val transfer: Color,
    val transferContainer: Color,
    val attention: Color,
    val attentionContainer: Color,
    val iouReceivable: Color,
    val iouReceivableContainer: Color,
    val iouPayable: Color,
    val iouPayableContainer: Color,
    val textMuted: Color,
    val hairlineBorder: Color,
)

// M3 secondaryContainer is mapped to brand sky-cyan (NOT inflow emerald) so NavigationBar,
// SegmentedButtons, and FilterChips stay visually coherent with Nagare's liquid-cyan brand.
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF06202E),
    primaryContainer = Color(0xFF0E2F42),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF06202E),
    secondaryContainer = Color(0xFF0E2F42),
    onSecondaryContainer = Color(0xFFBAE6FD),
    tertiary = Color(0xFF818CF8),
    onTertiary = Color(0xFF131538),
    tertiaryContainer = Color(0xFF1C1F38),
    onTertiaryContainer = Color(0xFFC7D2FE),
    background = Color(0xFF0B0F14),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF121821),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF19222E),
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLowest = Color(0xFF0B0F14),
    surfaceContainerLow = Color(0xFF121821),
    surfaceContainer = Color(0xFF19222E),
    surfaceContainerHigh = Color(0xFF1E2938),
    surfaceContainerHighest = Color(0xFF222E3D),
    outline = Color(0xFF38485E),
    outlineVariant = Color(0xFF243040),
    error = Color(0xFFFB7185),
    onError = Color(0xFF310A12),
    errorContainer = Color(0xFF31141C),
    onErrorContainer = Color(0xFFFECDD3),
    inverseSurface = Color(0xFF1E293B),
    inverseOnSurface = Color(0xFFF1F5F9),
    inversePrimary = Color(0xFF38BDF8),
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF075985),
    secondary = Color(0xFF0284C7),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF075985),
    tertiary = Color(0xFF4F46E5),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFEEF2FF),
    onTertiaryContainer = Color(0xFF3730A3),
    background = Color(0xFFF6F8FA),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFEEF2F6),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEEF2F6),
    surfaceContainerHigh = Color(0xFFE6ECF2),
    surfaceContainerHighest = Color(0xFFE2E8F0),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFE11D48),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFF1F2),
    onErrorContainer = Color(0xFF9F1239),
    inverseSurface = Color(0xFF0F172A),
    inverseOnSurface = Color(0xFFF8FAFC),
    inversePrimary = Color(0xFF38BDF8),
)

private val DarkSemanticColors = NagareSemanticColors(
    inflow = Color(0xFF34D399),
    inflowContainer = Color(0xFF0D2B23),
    outflow = Color(0xFFFB7185),
    outflowContainer = Color(0xFF31141C),
    transfer = Color(0xFF818CF8),
    transferContainer = Color(0xFF1C1F38),
    attention = Color(0xFFFBBF24),
    attentionContainer = Color(0xFF2E230E),
    iouReceivable = Color(0xFF2DD4BF),
    iouReceivableContainer = Color(0xFF0E2A2B),
    iouPayable = Color(0xFFC084FC),
    iouPayableContainer = Color(0xFF281A36),
    textMuted = Color(0xFF64748B),
    hairlineBorder = Color(0xFF243040),
)

private val LightSemanticColors = NagareSemanticColors(
    inflow = Color(0xFF059669),
    inflowContainer = Color(0xFFECFDF5),
    outflow = Color(0xFFE11D48),
    outflowContainer = Color(0xFFFFF1F2),
    transfer = Color(0xFF4F46E5),
    transferContainer = Color(0xFFEEF2FF),
    attention = Color(0xFFD97706),
    attentionContainer = Color(0xFFFFFBEB),
    iouReceivable = Color(0xFF0D9488),
    iouReceivableContainer = Color(0xFFF0FDFA),
    iouPayable = Color(0xFF9333EA),
    iouPayableContainer = Color(0xFFFAF5FF),
    textMuted = Color(0xFF94A3B8),
    hairlineBorder = Color(0xFFE2E8F0),
)

val LocalNagareSemanticColors = staticCompositionLocalOf { DarkSemanticColors }
val LocalNagareIsDarkTheme = staticCompositionLocalOf { true }

@Immutable
data class NagareNumericTypography(
    val moneyHero: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 34.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum",
    ),
    val moneyHeroPaisa: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    val moneyCard: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
        fontFeatureSettings = "tnum",
    ),
    val moneyRow: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    val moneyMicro: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    val smsMono: TextStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontFeatureSettings = "tnum",
    ),
)

private val DefaultNumericTypography = NagareNumericTypography()

val LocalNagareNumericTypography = staticCompositionLocalOf { DefaultNumericTypography }

private val NagareTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
    ),
)

object NagareThemeTokens {
    val semantic: NagareSemanticColors
        @Composable get() = LocalNagareSemanticColors.current

    val numeric: NagareNumericTypography
        @Composable get() = LocalNagareNumericTypography.current

    val isDark: Boolean
        @Composable get() = LocalNagareIsDarkTheme.current

    @Composable
    fun segmentedButtonColors(
        activeContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
        activeContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    ): SegmentedButtonColors = SegmentedButtonDefaults.colors(
        activeContainerColor = activeContainerColor,
        activeContentColor = activeContentColor,
        activeBorderColor = MaterialTheme.colorScheme.outline,
        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        inactiveBorderColor = LocalNagareSemanticColors.current.hairlineBorder,
    )

    @Composable
    fun navigationBarItemColors(): NavigationBarItemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.primary,
        selectedTextColor = MaterialTheme.colorScheme.primary,
        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    @Composable
    fun filterChipColors(): SelectableChipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun NagareTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit,
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = if (useDark) DarkColorScheme else LightColorScheme
    val semanticColors = if (useDark) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(
        LocalNagareSemanticColors provides semanticColors,
        LocalNagareNumericTypography provides DefaultNumericTypography,
        LocalNagareIsDarkTheme provides useDark,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = NagareTypography,
            content = content,
        )
    }
}
