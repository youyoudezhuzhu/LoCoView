package com.jzh.locoview.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * LoCoView 主题（Material 3）。
 *
 * 设计取向（docs/UI_DESIGN.md）：
 * - 深色优先：观影场景的视觉焦点是画面，UI 要退后；
 * - 唯一强调色是"爆米花橙"，用于品牌与关键操作，不用于大面积填充；
 * - **默认不跟随系统动态取色**：壁纸取色会破坏影院氛围，设置里可开。
 */
private val PopcornOrange = Color(0xFFE8A33D)
private val PopcornOrangeDim = Color(0xFFA96F00)

private val DarkColors = darkColorScheme(
    primary = PopcornOrange,
    onPrimary = Color(0xFF2A1A00),
    primaryContainer = Color(0xFF5C3D00),
    onPrimaryContainer = Color(0xFFFFDDB0),
    secondary = Color(0xFFD6C4A8),
    onSecondary = Color(0xFF3A2F1E),
    background = Color(0xFF0D0F12),
    onBackground = Color(0xFFE6E8EB),
    surface = Color(0xFF121417),
    onSurface = Color(0xFFE6E8EB),
    surfaceVariant = Color(0xFF1E2126),
    onSurfaceVariant = Color(0xFFB8BDC4),
    outline = Color(0xFF3A3F47),
    outlineVariant = Color(0xFF252A31),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val LightColors = lightColorScheme(
    primary = PopcornOrangeDim,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDB0),
    onPrimaryContainer = Color(0xFF2A1A00),
    secondary = Color(0xFF6B5C43),
    onSecondary = Color.White,
    background = Color(0xFFFDFBF7),
    onBackground = Color(0xFF1B1C1E),
    surface = Color(0xFFFDFBF7),
    onSurface = Color(0xFF1B1C1E),
    surfaceVariant = Color(0xFFEFE7DA),
    onSurfaceVariant = Color(0xFF4C463C),
    outline = Color(0xFF7D766B),
    outlineVariant = Color(0xFFD5CEC3),
)

/** 观影模式下的额外色彩（不需要进 Material 体系）。 */
data class CinematicColors(
    val overlayScrim: Color = Color(0x99000000),
    val chatBubble: Color = Color(0xCC121417),
    val danmakuText: Color = Color.White,
    val danmakuStroke: Color = Color(0xCC000000),
    val liveAccent: Color = Color(0xFFE5484D),
)

val LocalCinematicColors = staticCompositionLocalOf { CinematicColors() }

private val AppTypography = Typography(
    displaySmall = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun LoCoViewTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    useDynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scheme = when {
        useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    CompositionLocalProvider(LocalCinematicColors provides CinematicColors()) {
        MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
    }
}
