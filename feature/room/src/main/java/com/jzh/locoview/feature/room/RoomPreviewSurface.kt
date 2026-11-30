package com.jzh.locoview.feature.room

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.jzh.locoview.core.design.LcPageBackground
import com.jzh.locoview.core.design.LoCoViewTheme

/**
 * 仅用于 `@Preview` 的深色主题外壳。
 *
 * 早期这里抄了一份最小色板（"预览不该在生产代码路径上引入依赖"），
 * 但现在设计系统已经是独立的 `core:design` 模块，feature 依赖它没有方向问题，
 * 而且**只有**用它才能保证预览和真机是同一套色板——抄一份色板的代价是
 * 设计令牌一改，预览就悄悄变成"另一个 App"，这比多一行 import 贵得多。
 *
 * [darkTheme] 默认 true：房间界面在剧场暗场里的样子才是我们要评估的样子。
 */
@Composable
internal fun RoomPreviewSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    LoCoViewTheme(darkTheme = true) {
        LcPageBackground(modifier = modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) { content() }
        }
    }
}
