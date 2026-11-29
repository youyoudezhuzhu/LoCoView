package com.jzh.locoview.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.media.renderer.AspectRatioMode
import com.jzh.locoview.sync.multidevice.SyncMode

/**
 * 观影界面的可复用控件（docs/UI_DESIGN.md §5）。
 *
 * 为什么观影界面自己带一套控件色，而不是用 MaterialTheme 的 surface：
 * 1. 控件浮在**视频画面**上，画面亮度不可控，必须用固定深色蒙层 + 白色图标才有稳定对比度；
 * 2. 主题（`ui/Theme.kt`）在 app 模块里，feature 模块拿不到 `LocalCinematicColors`，
 *    所以在模块内收敛成 [PlayerChrome]，避免两个模块各写一份魔数。
 *
 * 所有控件只接受"值 + 回调"，不持有 Room / 解码器等业务对象，
 * 这样既能 @Preview，也能在没有 ViewModel 的情况下测点击行为。
 */

/** 观影浮层的固定配色（深色沉浸场景，不随主题变化）。 */
internal object PlayerChrome {
    /** 面板底：黑色 60%（UI_DESIGN §5.2 明确要求 60% 半透明黑）。 */
    val scrim: Color = Color(0x99000000)

    /** 单个图标按钮的底：更淡一点，避免连成一片色块。 */
    val buttonScrim: Color = Color(0x66000000)

    /** 蒙层上的主文字。 */
    val onScrim: Color = Color(0xFFE6E8EB)

    /** 蒙层上的次要文字（昵称、提示）。 */
    val secondaryOnScrim: Color = Color(0xB3E6E8EB)
}

/** 图标按钮的触控目标（UI_DESIGN §8：≥48dp）。 */
internal val PlayerTouchTarget = 48.dp

/**
 * 圆形图标按钮：48dp 触控目标 + 40dp 视觉圆形底。
 *
 * 为什么视觉比触控小：满屏 8 个控件如果都用 48dp 的实心圆，会在画面上糊成一条黑边；
 * 视觉收紧、热区保持 48dp，兼顾美观与可点性。
 */
@Composable
fun PlayerIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    enabled: Boolean = true,
    tint: Color = PlayerChrome.onScrim,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(PlayerTouchTarget),
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (highlighted) {
                // 高亮态用主题强调色（爆米花橙），但压低饱和度叠在蒙层上，不刺眼。
                MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
            } else {
                PlayerChrome.buttonScrim
            },
            contentColor = if (highlighted) MaterialTheme.colorScheme.onPrimary else tint,
            disabledContentColor = PlayerChrome.secondaryOnScrim,
        ),
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription, modifier = Modifier.size(20.dp))
    }
}

/**
 * 音量滑杆 + 静音。
 *
 * 用横向滑杆而不是竖向：竖向滑杆在横屏里会和右侧动作栏抢同一块空间，
 * 而且长条热区容易和"点击画面呼出控制层"手势打架。
 */
@Composable
fun PlayerVolumeControl(
    volume: Float,
    muted: Boolean,
    onVolumeChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(PlayerChrome.scrim, RoundedCornerShape(24.dp))
            .width(200.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onToggleMute, modifier = Modifier.size(PlayerTouchTarget)) {
            Icon(
                imageVector = if (muted || volume <= 0f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                contentDescription = stringResource(
                    if (muted) R.string.player_unmute else R.string.player_mute
                ),
                tint = PlayerChrome.onScrim,
                modifier = Modifier.size(20.dp),
            )
        }
        Slider(
            // 静音时滑杆停在 0，松开静音后恢复原音量由上层负责，UI 只反映当前值。
            value = if (muted) 0f else volume,
            onValueChange = onVolumeChange,
            modifier = Modifier.width(140.dp),
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = PlayerChrome.secondaryOnScrim.copy(alpha = 0.35f),
            ),
        )
    }
}

/**
 * 留言模式三档切换（直播 / 弹幕 / 纯净）。
 *
 * 用 SegmentedButton 而不是三个独立按钮：三种模式是**互斥状态**，
 * 分段控件天然表达"当前处于哪一个"，不需要额外的选中态说明文字。
 */
@Composable
fun MessageModeSwitcher(
    mode: MessageDisplayMode,
    onModeChange: (MessageDisplayMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries = MessageDisplayMode.entries
    SingleChoiceSegmentedButtonRow(modifier = modifier) {
        entries.forEachIndexed { index, value ->
            SegmentedButton(
                selected = mode == value,
                onClick = { onModeChange(value) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = entries.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primary,
                    activeContentColor = MaterialTheme.colorScheme.onPrimary,
                    inactiveContainerColor = PlayerChrome.scrim,
                    inactiveContentColor = PlayerChrome.onScrim,
                ),
                label = {
                    Text(
                        text = messageModeLabel(value),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                },
            )
        }
    }
}

/** 菜单项。[label] 由调用方用 stringResource 解析好，这里不依赖 @Composable 上下文。 */
data class PlayerMenuOption(
    val key: String,
    val label: String,
    val selected: Boolean,
)

/**
 * 通用下拉菜单（画面比例、同步模式共用）。
 *
 * 为什么不用 ExposedDropdownMenuBox：这里没有输入框，只有一个图标按钮当锚点；
 * 普通 DropdownMenu 更轻，也不会引入多余的 TextField 语义。
 */
@Composable
fun PlayerOptionMenu(
    expanded: Boolean,
    options: List<PlayerMenuOption>,
    onDismissRequest: () -> Unit,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label, style = MaterialTheme.typography.bodyMedium) },
                    onClick = { onSelect(option.key) },
                    leadingIcon = {
                        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                            if (option.selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                )
            }
        }
    }
}

/** 留言模式的可本地化名称（UI_DESIGN §7：禁止硬编码文案）。 */
@Composable
fun messageModeLabel(mode: MessageDisplayMode): String = stringResource(
    when (mode) {
        MessageDisplayMode.LIVE -> R.string.chat_mode_live
        MessageDisplayMode.DANMAKU -> R.string.chat_mode_danmaku
        MessageDisplayMode.OFF -> R.string.chat_mode_off
    }
)

/** 画面比例的可本地化名称。 */
@Composable
fun aspectRatioLabel(mode: AspectRatioMode): String = stringResource(
    when (mode) {
        AspectRatioMode.ORIGINAL -> R.string.player_aspect_original
        AspectRatioMode.FIT -> R.string.player_aspect_fit
        AspectRatioMode.FILL -> R.string.player_aspect_fill
    }
)

/** 同步模式的可本地化名称。 */
@Composable
fun syncModeLabel(mode: SyncMode): String = stringResource(
    when (mode) {
        SyncMode.REALTIME -> R.string.player_sync_realtime
        SyncMode.SYNC -> R.string.player_sync_sync
        SyncMode.STABLE -> R.string.player_sync_stable
    }
)

/** 分隔点：设计稿用「·」连接"在线人数 / 实际画质"，不是可翻译文案。 */
internal const val SEPARATOR_DOT = "·"

/** 供上层与预览共用的空占位，避免各调用点重复写 `{}`。 */
@Composable
internal fun EmptySpacer(width: Int = 0) = Spacer(Modifier.width(width.dp))

/** 三分段控件的间距常量，供横屏紧凑排列时复用。 */
internal val SegmentedRowSpacing = Arrangement.spacedBy(6.dp)
