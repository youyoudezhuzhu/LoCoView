package com.jzh.locoview.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.design.LcColor

/**
 * 仅用于 `@Preview` 的深色主题外壳。
 *
 * ## 为什么不是直接用 app 的 `LoCoViewTheme`
 *
 * 依赖方向是 app → feature，feature 反向依赖会成环。
 *
 * ## 但配色**不再抄一份**
 *
 * 上一版把强调色/底色手抄成字面值，结果设计系统换色后预览还停在旧橙色上，
 * 看到的效果与真机不是一回事。现在直接从 [LcColor]（core:design 的公开令牌）
 * 组装 ColorScheme——这是 feature 模块本来就 `api` 依赖的模块，
 * 没有引入新依赖，也不会再有一份会和设计系统脱节的色值。
 *
 * 槽位顺序与 `core/design/Theme.kt` 的 `DarkScheme` 保持一致，
 * 这样预览看到的层级关系与真机一致（尤其 surfaceContainer 四级阶梯，
 * 本模块的 chrome / 气泡 / 面板都直接吃它们）。
 */
private val PreviewDarkColors = darkColorScheme(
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

/** 与 `core/design/Theme.kt` 的 `AppTypography` 同比例的最小副本（预览只需要用到的几档）。 */
private val PreviewTypography = Typography(
    headlineSmall = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Medium),
    titleLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.5.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
)

/**
 * 预览外壳：深色主题 + 全屏铺满。
 *
 * 观影界面本身就是全屏的，所以这里不额外加 padding——加了会让 Preview
 * 看起来像"页面里嵌了一块"，与真机不符。
 */
@Composable
internal fun PlayerPreviewSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    MaterialTheme(colorScheme = PreviewDarkColors, typography = PreviewTypography) {
        Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            content()
        }
    }
}
