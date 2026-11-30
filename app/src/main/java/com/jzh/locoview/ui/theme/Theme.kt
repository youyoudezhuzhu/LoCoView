package com.jzh.locoview.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val DarkScheme = darkColorScheme(
    primary = LcPalette.Amber,
    onPrimary = LcPalette.OnAmber,
    primaryContainer = LcPalette.AmberContainer,
    onPrimaryContainer = LcPalette.OnAmberContainer,
    inversePrimary = LcPalette.AmberPressed,

    secondary = LcPalette.Mint,
    onSecondary = LcPalette.OnMint,
    secondaryContainer = LcPalette.MintContainer,
    onSecondaryContainer = LcPalette.OnMintContainer,

    tertiary = LcPalette.Coral,
    onTertiary = LcPalette.OnCoral,
    tertiaryContainer = LcPalette.CoralContainer,
    onTertiaryContainer = LcPalette.OnCoralContainer,

    background = LcPalette.Ink,
    onBackground = LcPalette.OnInk,
    surface = LcPalette.Ink,
    onSurface = LcPalette.OnInk,
    surfaceVariant = LcPalette.InkHigh,
    onSurfaceVariant = LcPalette.OnInkMuted,
    surfaceTint = LcPalette.Amber,
    inverseSurface = LcPalette.OnInk,
    inverseOnSurface = LcPalette.Ink,
    outline = LcPalette.OutlineDark,
    outlineVariant = LcPalette.HairlineDark,
    scrim = Color.Black,

    surfaceContainerLowest = LcPalette.Ink,
    surfaceContainerLow = LcPalette.InkRaised,
    surfaceContainer = LcPalette.InkCard,
    surfaceContainerHigh = LcPalette.InkHigh,
    surfaceContainerHighest = LcPalette.InkHighest,

    error = LcPalette.Coral,
    onError = LcPalette.OnCoral,
    errorContainer = LcPalette.CoralContainer,
    onErrorContainer = LcPalette.OnCoralContainer,
)

private val LightScheme = lightColorScheme(
    primary = LcPalette.AmberDeep,
    onPrimary = Color.White,
    primaryContainer = LcPalette.AmberDeepContainer,
    onPrimaryContainer = LcPalette.OnAmberDeepContainer,
    inversePrimary = LcPalette.Amber,

    secondary = LcPalette.MintDeep,
    onSecondary = Color.White,
    secondaryContainer = LcPalette.MintDeepContainer,
    onSecondaryContainer = LcPalette.OnMintDeepContainer,

    tertiary = LcPalette.CoralDeep,
    onTertiary = Color.White,
    tertiaryContainer = LcPalette.CoralDeepContainer,
    onTertiaryContainer = LcPalette.OnCoralDeepContainer,

    background = LcPalette.Paper,
    onBackground = LcPalette.OnPaper,
    surface = LcPalette.Paper,
    onSurface = LcPalette.OnPaper,
    surfaceVariant = LcPalette.PaperHigh,
    onSurfaceVariant = LcPalette.OnPaperMuted,
    surfaceTint = LcPalette.AmberDeep,
    outline = LcPalette.OutlineLight,
    outlineVariant = LcPalette.HairlineLight,
    scrim = Color.Black,

    surfaceContainerLowest = LcPalette.PaperSurface,
    surfaceContainerLow = LcPalette.Paper,
    surfaceContainer = LcPalette.PaperCard,
    surfaceContainerHigh = LcPalette.PaperHigh,
    surfaceContainerHighest = LcPalette.PaperHigh,

    error = LcPalette.CoralDeep,
    onError = Color.White,
    errorContainer = LcPalette.CoralDeepContainer,
    onErrorContainer = LcPalette.OnCoralDeepContainer,
)

val LcShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Composable
fun LoCoViewTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = if (dark) DarkScheme else LightScheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = LcTypography,
        shapes = LcShapes,
        content = content,
    )
}
