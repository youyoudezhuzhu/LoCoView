package com.jzh.locoview.core.design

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
 * LoCoView 主题（Material 3 + 自定义令牌）。
 *
 * 色板来自 [LcColor]，**不用** `ColorScheme.fromSeed`：
 * M3 的 tonal palette 会把种子推成高彩度色阶，抹掉我们要的低饱和影院调性。
 * 每个槽位手工指定，并且逐条验证过对比度（见 docs/UI_DESIGN.md）。
 */
private val DarkScheme = darkColorScheme(
    primary = LcColor.accent,
    onPrimary = LcColor.onAccent,
    primaryContainer = LcColor.accentContainer,
    onPrimaryContainer = LcColor.onAccentContainer,
    inversePrimary = LcColor.accentPressed,

    secondary = LcColor.onSurfaceMuted,
    onSecondary = LcColor.surfaceLow,
    secondaryContainer = LcColor.surfaceHigh,
    onSecondaryContainer = LcColor.onSurface,

    tertiary = LcColor.onSurfaceFaint,
    onTertiary = LcColor.surfaceLow,

    background = LcColor.theaterBase,
    onBackground = LcColor.onSurface,

    surface = LcColor.surfaceLow,
    onSurface = LcColor.onSurface,
    surfaceVariant = LcColor.surfaceContainer,
    onSurfaceVariant = LcColor.onSurfaceMuted,
    surfaceTint = LcColor.accent,

    surfaceContainerLowest = LcColor.surfaceLowest,
    surfaceContainerLow = LcColor.surfaceLow,
    surfaceContainer = LcColor.surfaceContainer,
    surfaceContainerHigh = LcColor.surfaceHigh,
    surfaceContainerHighest = LcColor.surfaceHighest,

    error = LcColor.danger,
    onError = LcColor.onDanger,
    errorContainer = LcColor.dangerContainer,
    onErrorContainer = LcColor.onDangerContainer,

    outline = LcColor.outline,
    outlineVariant = LcColor.hairline,
    scrim = LcColor.scrim,
)

private val LightScheme = lightColorScheme(
    primary = LcColor.lightAccent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE0B0),
    onPrimaryContainer = Color(0xFF2A1800),

    secondary = LcColor.lightOnSurfaceMuted,
    onSecondary = Color.White,
    secondaryContainer = LcColor.lightSurfaceContainer,
    onSecondaryContainer = LcColor.lightOnSurface,

    background = LcColor.lightBase,
    onBackground = LcColor.lightOnSurface,

    surface = LcColor.lightSurface,
    onSurface = LcColor.lightOnSurface,
    surfaceVariant = LcColor.lightSurfaceContainer,
    onSurfaceVariant = LcColor.lightOnSurfaceMuted,

    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),

    outline = Color(0xFF767C87),
    outlineVariant = LcColor.lightHairline,
)

/**
 * 观影模式专用的扩展色（不进 Material 体系，因为它们是"画面覆盖层"语义，
 * 与 UI 组件色无关）。
 */
data class CinematicColors(
    /** 画面上的全屏遮罩。 */
    val scrim: Color = LcColor.scrim,
    /** 直播留言气泡底。 */
    val chatBubble: Color = LcColor.chatBubble,
    /** 弹幕文字填充。 */
    val danmakuText: Color = Color.White,
    /** 弹幕描边。 */
    val danmakuStroke: Color = LcColor.danmakuStroke,
    /** 直播指示（红点）。 */
    val live: Color = LcColor.live,
)

val LocalCinematicColors = staticCompositionLocalOf { CinematicColors() }

/**
 * 三级/装饰文字的便捷取色。
 *
 * Material 的 ColorScheme 只有 onSurface / onSurfaceVariant 两档，
 * 但界面需要"四级文字"（主 / 次 / 弱 / 装饰）。用 onSurfaceVariant 加透明度
 * 既保持色相一致，又不需要往 ColorScheme 里塞非标准字段。
 *
 * 为什么不做成 extension property：那样每个模块都要 import 一次且容易
 * 用错 alpha 值；集中在这里保证全应用同一个降级曲线。
 */
val androidx.compose.material3.ColorScheme.onSurfaceFaintCompat: androidx.compose.ui.graphics.Color
    get() = onSurfaceVariant.copy(alpha = 0.72f)

val androidx.compose.material3.ColorScheme.onSurfaceGhostCompat: androidx.compose.ui.graphics.Color
    get() = onSurfaceVariant.copy(alpha = 0.45f)

/**
 * 字体阶梯。中文优先用系统字体（思源黑/苹方），
 * 不内嵌字体文件——中文字体动辄 5–10MB，对"即开即用"是负担。
 *
 * 字重刻意偏轻：观影场景长时间注视，粗体太多会显得"吵"。
 */
private val AppTypography = Typography(
    displaySmall = TextStyle(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.3).sp),
    headlineMedium = TextStyle(fontSize = 25.sp, lineHeight = 32.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium),
    titleLarge = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
)

@Composable
fun LoCoViewTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    /** 跟随系统壁纸取色。默认关闭——见 docs/UI_DESIGN.md §2 的理由。 */
    useDynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scheme = when {
        useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        darkTheme -> DarkScheme
        else -> LightScheme
    }
    CompositionLocalProvider(LocalCinematicColors provides CinematicColors()) {
        MaterialTheme(
            colorScheme = scheme,
            typography = AppTypography,
            content = content,
        )
    }
}
