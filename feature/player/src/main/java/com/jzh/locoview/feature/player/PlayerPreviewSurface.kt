package com.jzh.locoview.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 仅用于 `@Preview` 的深色主题外壳。
 *
 * 为什么 feature 模块不直接用 app 的 `LoCoViewTheme`：依赖方向是 app → feature，
 * feature 反向依赖会成环。真正的运行时主题由 app 注入，这里只抄
 * docs/UI_DESIGN.md §2 的最小配色子集，让 Preview 的观感与真机一致
 * （深色为主、爆米花橙做唯一强调色）。
 *
 * 这是**刻意的重复**：预览不该在生产代码路径上引入依赖。
 * 若哪天设计稿改了主题色，改 app/Theme.kt 时记得同步这里。
 */
private val PreviewDarkColors = darkColorScheme(
    primary = Color(0xFFE8A33D),
    onPrimary = Color(0xFF2A1A00),
    primaryContainer = Color(0xFF5C3D00),
    onPrimaryContainer = Color(0xFFFFDDB0),
    background = Color(0xFF0D0F12),
    onBackground = Color(0xFFE6E8EB),
    surface = Color(0xFF121417),
    onSurface = Color(0xFFE6E8EB),
    surfaceVariant = Color(0xFF1E2126),
    onSurfaceVariant = Color(0xFFB8BDC4),
    outline = Color(0xFF3A3F47),
    outlineVariant = Color(0xFF252A31),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val PreviewTypography = Typography(
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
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
