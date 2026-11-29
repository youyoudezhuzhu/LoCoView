package com.jzh.locoview.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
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
 * 为什么这套控件用自己的颜色而不是 MaterialTheme 的 surface：
 * 1. 控件浮在**视频画面**上，画面亮度不可控；只有固定深色蒙层 + 浅色图标才能保证
 *    在任何一帧画面上都有足够对比度（UI_DESIGN §8 要求 ≥4.5:1）。
 * 2. 运行时主题 `ui/Theme.kt` 在 app 模块里，依赖方向是 app → feature，feature 反向
 *    依赖会成环；所以观影浮层的固定色收敛成 [PlayerChrome]，只抄设计稿里必要的几个值。
 *
 * 所有控件只接受"值 + 回调"，不持有 Room / 解码器等业务对象，
 * 这样既能 @Preview，也能在没有 ViewModel 时单独验证交互。
 */

/** 观影浮层的固定配色（深色沉浸场景，刻意不随浅色主题变化）。 */
internal object PlayerChrome {
    /** 面板底：黑色 60%（UI_DESIGN §5.2 对直播浮层的明确要求）。 */
    val scrim: Color = Color(0x99000000)

    /** 单个图标按钮的底：更淡，避免一排按钮连成一块死黑色。 */
    val buttonScrim: Color = Color(0x66000000)

    /** 蒙层上的主文字。 */
    val onScrim: Color = Color(0xFFE6E8EB)

    /** 蒙层上的次要文字（昵称、提示）。62% 白，压在 60% 黑上仍 ≥4.5:1。 */
    val secondaryOnScrim: Color = Color(0x9EE6E8EB)
}

/** 触控目标 48dp（UI_DESIGN §8：所有图标按钮 ≥48dp）。 */
internal val PlayerTouchTarget = 48.dp

/**
 * 圆形图标按钮。
 *
 * 为什么"视觉 40dp、热区 48dp"：横屏里一排 5 个控件如果都用实心大圆，
 * 会在画面上糊成一条黑边；收敛视觉、保留热区，兼顾观感与可点性。
 * [highlighted] 用于"当前已开启"的状态（静音中、全屏中），用主题强调色表达，
 * 而不是靠换图标——换图标会让用户以为点了别的功能。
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
                MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
            } else {
                PlayerChrome.buttonScrim
            },
            contentColor = if (highlighted) MaterialTheme.colorScheme.onPrimary else tint,
            disabledContentColor = PlayerChrome.secondaryOnScrim,
        ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * 音量滑杆 + 静音按钮（横向）。
 *
 * 为什么用横向而不是竖向：横屏里竖向滑杆会和右侧竖排的动作栏抢同一块垂直空间，
 * 而且长条热区容易和"点击画面呼出控制层"的手势打架。
 * 静音态下把滑杆值显示为 0，但**不回写** volume——取消静音要能恢复原音量，
 * 那个记忆在上层，UI 只反映当前值。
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
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onToggleMute, modifier = Modifier.size(PlayerTouchTarget)) {
            Icon(
                imageVector = if (muted || volume <= 0f) {
                    Icons.AutoMirrored.Rounded.VolumeOff
                } else {
                    Icons.AutoMirrored.Rounded.VolumeUp
                },
                contentDescription = stringResource(
                    if (muted) R.string.player_unmute else R.string.player_mute,
                ),
                tint = PlayerChrome.onScrim,
                modifier = Modifier.size(20.dp),
            )
        }
        Slider(
            value = if (muted) 0f else volume,
            onValueChange = onVolumeChange,
            modifier = Modifier.width(120.dp),
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = PlayerChrome.secondaryOnScrim.copy(alpha = 0.35f),
            ),
        )
    }
}

/**
 * 留言三档切换（直播 / 弹幕 / 纯净，PRODUCT_REQUIREMENTS §7）。
 *
 * 用 SegmentedButton 而不是三个独立开关：三种模式**互斥**，
 * 分段控件天然表达"当前是哪一个"，不需要额外加一行文字解释状态。
 * 顺序固定为 LIVE → DANMAKU → OFF（与枚举一致），避免每次刷新后位置变化导致误点。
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

/**
 * 菜单项。
 *
 * [label] 由调用方用 `stringResource` 解析好再传进来 —— 这样 [PlayerOptionMenu]
 * 本身不依赖 Composable 上下文即可组合，也避免了在数据类里塞 @StringRes 再到处解析。
 */
data class PlayerMenuOption(
    /** 稳定标识（用枚举 name），回调只传 key，避免把枚举类型硬编码进控件。 */
    val key: String,
    val label: String,
    val selected: Boolean,
)

/**
 * 通用下拉菜单（画面比例、同步模式共用）。
 *
 * 为什么不用 ExposedDropdownMenuBox：这里没有输入框，锚点只是一个图标按钮；
 * 普通 DropdownMenu 更轻，也不会给按钮引入 TextField 的语义。
 * 左侧留一个 18dp 的勾选位：不选中时也占位，菜单项标题才不会左右跳动。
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
    },
)

/** 画面比例的可本地化名称。 */
@Composable
fun aspectRatioLabel(mode: AspectRatioMode): String = stringResource(
    when (mode) {
        AspectRatioMode.ORIGINAL -> R.string.player_aspect_original
        AspectRatioMode.FIT -> R.string.player_aspect_fit
        AspectRatioMode.FILL -> R.string.player_aspect_fill
    },
)

/** 同步模式的可本地化名称。 */
@Composable
fun syncModeLabel(mode: SyncMode): String = stringResource(
    when (mode) {
        SyncMode.REALTIME -> R.string.player_sync_realtime
        SyncMode.SYNC -> R.string.player_sync_sync
        SyncMode.STABLE -> R.string.player_sync_stable
    },
)

/**
 * 顶部信息行里的分隔点「·」。
 *
 * 不做成 string 资源：它是排版符号而非可翻译文案，
 * 放进 strings.xml 只会让译文多出一堆没人改的条目。
 */
internal const val PLAYER_META_SEPARATOR = "·"
