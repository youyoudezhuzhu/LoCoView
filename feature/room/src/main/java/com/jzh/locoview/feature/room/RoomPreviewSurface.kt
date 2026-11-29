package com.jzh.locoview.feature.room

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 仅用于 `@Preview` 的深色主题外壳。
 *
 * 为什么 feature 模块不直接用 app 的 `LoCoViewTheme`：依赖方向是 app → feature，
 * feature 不能反过来依赖 app。真正的运行时主题由 app 提供，这里的颜色只是
 * 从 docs/UI_DESIGN.md §2 抄了一份最小子集，保证 Preview 里看到的观感与真机一致
 * （深色为主、爆米花橙做唯一强调色）。
 *
 * 如果哪天设计稿改了主题色，改 app/Theme.kt 的同时记得同步这里——
 * 这是刻意的重复：预览不该在生产代码路径上引入依赖。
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

@Composable
internal fun RoomPreviewSurface(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = PreviewDarkColors, typography = PreviewTypography) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = 12.dp),
        ) {
            content()
        }
    }
}
