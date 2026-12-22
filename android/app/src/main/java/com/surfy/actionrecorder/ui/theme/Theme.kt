package com.surfy.actionrecorder.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF2C5F8A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E4F5),
    onPrimaryContainer = Color(0xFF0B2A44),
    secondary = Color(0xFF3F6B5A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3EBDD),
    onSecondaryContainer = Color(0xFF0E2E22),
    tertiary = Color(0xFF8A5A1F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE2BC),
    onTertiaryContainer = Color(0xFF3D2200),
    background = Color(0xFFF6F8FA),
    onBackground = Color(0xFF161C22),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF161C22),
    surfaceVariant = Color(0xFFE6ECF1),
    onSurfaceVariant = Color(0xFF46535F),
    outline = Color(0xFF7A8794),
    outlineVariant = Color(0xFFC6D0D9),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9CC7EE),
    onPrimary = Color(0xFF0B3552),
    primaryContainer = Color(0xFF1D4A6E),
    onPrimaryContainer = Color(0xFFD3E4F5),
    secondary = Color(0xFFA8D5BD),
    onSecondary = Color(0xFF123527),
    secondaryContainer = Color(0xFF2A4D3E),
    onSecondaryContainer = Color(0xFFD3EBDD),
    tertiary = Color(0xFFF2BE7B),
    onTertiary = Color(0xFF4A2D00),
    tertiaryContainer = Color(0xFF6A4612),
    onTertiaryContainer = Color(0xFFFFE2BC),
    background = Color(0xFF101418),
    onBackground = Color(0xFFE1E6EB),
    surface = Color(0xFF171C22),
    onSurface = Color(0xFFE1E6EB),
    surfaceVariant = Color(0xFF26303A),
    onSurfaceVariant = Color(0xFFBCC8D3),
    outline = Color(0xFF8A97A3),
    outlineVariant = Color(0xFF3B4651),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6)
)

@Composable
fun ActionRecorderTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
