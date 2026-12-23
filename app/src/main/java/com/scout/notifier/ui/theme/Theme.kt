package com.scout.notifier.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private val ScoutDarkColorScheme = darkColorScheme(
    primary = ScoutCyan,
    onPrimary = ScoutOnCyan,
    primaryContainer = ScoutCyanContainer,
    onPrimaryContainer = ScoutCyanBright,
    secondary = ScoutGreen,
    onSecondary = ScoutOnCyan,
    secondaryContainer = ScoutGreenContainer,
    onSecondaryContainer = ScoutGreen,
    tertiary = ScoutAmber,
    tertiaryContainer = ScoutAmberContainer,
    onTertiaryContainer = ScoutAmber,
    background = ScoutBackground,
    onBackground = ScoutTextPrimary,
    surface = ScoutSurface,
    onSurface = ScoutTextPrimary,
    surfaceVariant = ScoutSurfaceElevated,
    onSurfaceVariant = ScoutTextSecondary,
    surfaceContainer = ScoutSurface,
    surfaceContainerHigh = ScoutSurfaceElevated,
    surfaceContainerLowest = ScoutBackground,
    outline = ScoutBorder,
    outlineVariant = ScoutBorderActive,
    error = ScoutCoral,
    errorContainer = ScoutCoralContainer,
    onErrorContainer = ScoutCoral
)

private val ScoutTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.4.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.8.sp
    )
)

@Composable
fun ScoutTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            @Suppress("DEPRECATION")
            window.statusBarColor = ScoutBackground.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = ScoutBackground.toArgb()
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = false
            insetsController.isAppearanceLightNavigationBars = false
        }
    }

    MaterialTheme(
        colorScheme = ScoutDarkColorScheme,
        typography = ScoutTypography,
        content = content
    )
}
