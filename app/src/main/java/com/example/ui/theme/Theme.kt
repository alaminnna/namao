package com.example.ui.theme

import android.app.Activity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark");

    companion object {
        fun fromKey(key: String): ThemeMode = entries.find { it.key == key } ?: SYSTEM
    }
}

val LocalIsDarkTheme = staticCompositionLocalOf { false }

@Composable
fun NamaoTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    amoledBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    // Crimson Red is the app's only theme; light/dark follow [themeMode].
    val baseScheme = if (darkTheme) crimsonDarkScheme() else crimsonLightScheme()

    val amoledAdjusted = if (darkTheme && amoledBlack) {
        baseScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF100708),
            surfaceContainer = Color(0xFF1A0D0F),
            surfaceContainerHigh = Color(0xFF241315),
            surfaceContainerHighest = Color(0xFF2F191C),
        )
    } else {
        baseScheme
    }

    // Smooth 350ms theme transition on core surface & accent tokens
    val animSpec = tween<Color>(durationMillis = 350)
    val animatedPrimary by animateColorAsState(amoledAdjusted.primary, animSpec, label = "primary")
    val animatedPrimaryContainer by animateColorAsState(amoledAdjusted.primaryContainer, animSpec, label = "primaryContainer")
    val animatedBackground by animateColorAsState(amoledAdjusted.background, animSpec, label = "background")
    val animatedSurface by animateColorAsState(amoledAdjusted.surface, animSpec, label = "surface")
    val animatedSurfaceLow by animateColorAsState(amoledAdjusted.surfaceContainerLow, animSpec, label = "surfaceLow")
    val animatedSurfaceContainer by animateColorAsState(amoledAdjusted.surfaceContainer, animSpec, label = "surfaceContainer")

    val finalScheme = amoledAdjusted.copy(
        primary = animatedPrimary,
        primaryContainer = animatedPrimaryContainer,
        background = animatedBackground,
        surface = animatedSurface,
        surfaceContainerLow = animatedSurfaceLow,
        surfaceContainer = animatedSurfaceContainer,
    )

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(
        LocalIsDarkTheme provides darkTheme,
    ) {
        MaterialTheme(
            colorScheme = finalScheme,
            typography = NamaoTypography,
            shapes = NamaoShapes,
            content = content,
        )
    }
}
