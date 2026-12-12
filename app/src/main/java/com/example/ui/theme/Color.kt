package com.example.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * The app's single fixed palette: Crimson Red (matched to the Namao logo,
 * primary seed #FE1617), with light and dark variants. There is no theme
 * preset selection; these schemes are used unconditionally.
 */
fun crimsonLightScheme(): ColorScheme = lightColorScheme(
    primary = Color(0xFFD91114),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDAD6),
    onPrimaryContainer = Color(0xFF410002),
    secondary = Color(0xFF775656),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDAD9),
    onSecondaryContainer = Color(0xFF2C1516),
    tertiary = Color(0xFF745A2F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDEA8),
    onTertiaryContainer = Color(0xFF271900),
    background = Color(0xFFFFF8F7),
    onBackground = Color(0xFF241617),
    surface = Color(0xFFFFF8F7),
    onSurface = Color(0xFF241617),
    surfaceVariant = Color(0xFFF5DDDC),
    onSurfaceVariant = Color(0xFF564142),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFF1EF),
    surfaceContainer = Color(0xFFFCEAE8),
    surfaceContainerHigh = Color(0xFFF6DFDD),
    surfaceContainerHighest = Color(0xFFF0D5D2),
    outline = Color(0xFF887172),
    outlineVariant = Color(0xFFD9C0C0),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

fun crimsonDarkScheme(): ColorScheme = darkColorScheme(
    primary = Color(0xFFFF5449),
    onPrimary = Color(0xFF410002),
    primaryContainer = Color(0xFF93000A),
    onPrimaryContainer = Color(0xFFFFDAD6),
    secondary = Color(0xFFE7BDBA),
    onSecondary = Color(0xFF442929),
    secondaryContainer = Color(0xFF5D3F3F),
    onSecondaryContainer = Color(0xFFFFDAD9),
    tertiary = Color(0xFFE4C18D),
    onTertiary = Color(0xFF412D05),
    tertiaryContainer = Color(0xFF5A4319),
    onTertiaryContainer = Color(0xFFFFDEA8),
    background = Color(0xFF140B0C),
    onBackground = Color(0xFFF5E6E7),
    surface = Color(0xFF140B0C),
    onSurface = Color(0xFFF5E6E7),
    surfaceVariant = Color(0xFF564142),
    onSurfaceVariant = Color(0xFFD7BEC0),
    surfaceContainerLowest = Color(0xFF0E0607),
    surfaceContainerLow = Color(0xFF1D1012),
    surfaceContainer = Color(0xFF221416),
    surfaceContainerHigh = Color(0xFF2D1B1E),
    surfaceContainerHighest = Color(0xFF392327),
    outline = Color(0xFFA0888A),
    outlineVariant = Color(0xFF564142),
)
