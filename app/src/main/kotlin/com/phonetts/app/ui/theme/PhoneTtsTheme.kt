package com.phonetts.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.phonetts.core.prefs.AppTheme

private val LightColors = lightColorScheme(
    primary = Color(0xFF245CB7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E5FF),
    onPrimaryContainer = Color(0xFF112F5E),
    secondary = Color(0xFF465878),
    secondaryContainer = Color(0xFFDEE7F8),
    onSecondaryContainer = Color(0xFF243B5F),
    background = Color(0xFFF8F9FE),
    surface = Color(0xFFF8F9FE),
    surfaceContainerLow = Color(0xFFF1F3FA),
    surfaceContainer = Color(0xFFEBEEF7),
    surfaceContainerHigh = Color(0xFFE4E8F3),
    onSurface = Color(0xFF181D29),
    onBackground = Color(0xFF181D29),
    onSurfaceVariant = Color(0xFF495365),
    outline = Color(0xFF6F788A),
    outlineVariant = Color(0xFFC5CCDA),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9CBCFF),
    onPrimary = Color(0xFF10284D),
    primaryContainer = Color(0xFF354A72),
    onPrimaryContainer = Color(0xFFEDF2FF),
    secondary = Color(0xFFC1CDE5),
    secondaryContainer = Color(0xFF354566),
    onSecondaryContainer = Color(0xFFF0F4FF),
    background = Color(0xFF141416),
    surface = Color(0xFF141416),
    surfaceContainerLow = Color(0xFF1A1B20),
    surfaceContainer = Color(0xFF202024),
    surfaceContainerHigh = Color(0xFF292B32),
    onSurface = Color(0xFFF1F1F5),
    onBackground = Color(0xFFF1F1F5),
    onSurfaceVariant = Color(0xFFB9BBC6),
    outline = Color(0xFF858A9A),
    outlineVariant = Color(0xFF414552),
    error = Color(0xFFFFB4AD),
    onError = Color(0xFF660009),
)

private val SepiaColors = LightColors.copy(
    primary = Color(0xFF745322),
    primaryContainer = Color(0xFFEFDBB6),
    onPrimaryContainer = Color(0xFF422D0A),
    secondary = Color(0xFF6B5A44),
    secondaryContainer = Color(0xFFEDDBBC),
    onSecondaryContainer = Color(0xFF392C1C),
    background = Color(0xFFF4ECD8),
    surface = Color(0xFFF4ECD8),
    surfaceContainerLow = Color(0xFFF2E8D2),
    surfaceContainer = Color(0xFFEFE4CA),
    surfaceContainerHigh = Color(0xFFE8DABC),
    onBackground = Color(0xFF3E3524),
    onSurface = Color(0xFF3E3524),
    onSurfaceVariant = Color(0xFF584A36),
    outline = Color(0xFF79694D),
    outlineVariant = Color(0xFFC8B99C),
)

private val TrueBlackColors = DarkColors.copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLow = Color(0xFF0C0D10),
    surfaceContainer = Color(0xFF131419),
    surfaceContainerHigh = Color(0xFF1D2028),
)

private val HighContrastColors = LightColors.copy(
    primary = Color(0xFF0033CC),
    onPrimary = Color.White,
    background = Color.White,
    surface = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF7F8FC),
    surfaceContainerHigh = Color(0xFFEDF0F8),
    onBackground = Color.Black,
    onSurface = Color.Black,
    onSurfaceVariant = Color.Black,
    outline = Color.Black,
    outlineVariant = Color(0xFF707070),
)

private val DefaultType = Typography()
private val PhoneTypography = Typography(
    titleLarge = DefaultType.titleLarge.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = DefaultType.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = DefaultType.titleSmall.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    bodySmall = DefaultType.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
)

/**
 * App-wide Material3 theme. Its color scheme is derived from the user's [AppTheme] choice ([theme]):
 * [AppTheme.SYSTEM] follows the OS light/dark setting and, on Android 12+, the wallpaper-derived
 * dynamic color; the other values are fixed reading/OLED schemes. Centralized here so no screen
 * picks its own colors (same SSOT spirit as the model layer: one place owns the visual facts) and
 * so adding a value to [AppTheme] is the only edit needed to grow the picker.
 */
@Composable
fun PhoneTtsTheme(
    theme: AppTheme = AppTheme.SYSTEM,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = colorSchemeFor(theme),
        typography = PhoneTypography,
        shapes = Shapes(
            small = RoundedCornerShape(PhoneTtsLayout.controlCorner),
            medium = RoundedCornerShape(PhoneTtsLayout.corner),
        ),
        content = content,
    )
}

@Composable
private fun colorSchemeFor(theme: AppTheme): ColorScheme =
    when (theme) {
        AppTheme.SYSTEM -> systemColorScheme()
        AppTheme.LIGHT -> LightColors
        AppTheme.DARK -> DarkColors
        AppTheme.SEPIA -> SepiaColors
        AppTheme.TRUE_BLACK -> TrueBlackColors
        AppTheme.HIGH_CONTRAST -> HighContrastColors
    }

// "Follow system" keeps the original behavior: OS light/dark plus Android 12+ dynamic color.
@Composable
private fun systemColorScheme(): ColorScheme {
    val darkTheme = isSystemInDarkTheme()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return if (darkTheme) DarkColors else LightColors
    val context = LocalContext.current
    return if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
}
