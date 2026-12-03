package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val ZyntraDarkColorScheme = darkColorScheme(
    primary = ZyntraCyan,
    onPrimary = ZyntraJet,
    primaryContainer = ZyntraCyanContainer,
    onPrimaryContainer = ZyntraCyanSoft,
    secondary = ZyntraEmerald,
    onSecondary = ZyntraJet,
    secondaryContainer = Color(0xFF0E2D24),
    onSecondaryContainer = Color(0xFF6EE7B7),
    tertiary = ZyntraAmber,
    onTertiary = ZyntraJet,
    error = ZyntraCrimson,
    onError = Color.White,
    errorContainer = ZyntraCrimsonContainer,
    onErrorContainer = Color(0xFFFFB4AB),
    background = ZyntraAbyss,
    onBackground = ZyntraTextPrimaryDark,
    surface = ZyntraCard,
    onSurface = ZyntraTextPrimaryDark,
    surfaceVariant = ZyntraCardElevated,
    onSurfaceVariant = ZyntraTextSecondaryDark,
    outline = ZyntraBorder,
    outlineVariant = Color(0xFF1A2538)
)

private val ZyntraLightColorScheme = lightColorScheme(
    primary = ZyntraCyanLight,
    onPrimary = Color.White,
    primaryContainer = ZyntraCyanContainerLight,
    onPrimaryContainer = Color(0xFF00354D),
    secondary = Color(0xFF059669),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD1FAE5),
    onSecondaryContainer = Color(0xFF064E3B),
    tertiary = Color(0xFFD97706),
    onTertiary = Color.White,
    error = ZyntraCrimsonLight,
    onError = Color.White,
    errorContainer = ZyntraCrimsonContainerLight,
    onErrorContainer = Color(0xFF7F1D1D),
    background = ZyntraLightBg,
    onBackground = ZyntraTextPrimaryLight,
    surface = ZyntraLightSurface,
    onSurface = ZyntraTextPrimaryLight,
    surfaceVariant = ZyntraLightSurfaceAlt,
    onSurfaceVariant = ZyntraTextSecondaryLight,
    outline = ZyntraLightBorder,
    outlineVariant = Color(0xFFDCE4EE)
)

@Composable
fun ZyntraTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) ZyntraDarkColorScheme else ZyntraLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = ZyntraTypography,
        content = content
    )
}
