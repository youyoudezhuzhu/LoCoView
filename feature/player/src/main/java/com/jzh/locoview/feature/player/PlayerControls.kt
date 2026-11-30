package com.jzh.locoview.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jzh.locoview.core.design.LcColor
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.LcSurface
import com.jzh.locoview.core.design.onSurfaceFaintCompat
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.media.renderer.AspectRatioMode
import com.jzh.locoview.sync.multidevice.SyncMode

/**
 * 观影界面的可复用控件（docs/UI_DESIGN.md §5）。
 *
 * ## 为什么观影浮层用自己的固定色，而不是 `MaterialTheme.colorScheme.surface`
 *
 * 控件浮在**视频画面**上，画面亮度完全不可控：亮场景下浅色底会直接消失，
 * 所以**圆钮**的底色取 [LcColor] 的深色令牌 + 半透明，并且固定不跟随浅色主题——
 * 观影界面本身就是暗场，圆钮直接压在画面上。
 *
 * 反过来，凡是躺在一个**容器里**的控件（[LcSurface.chrome] 胶囊内的输入框、
 * 分段控件、滑杆），文字与轨道一律用 `MaterialTheme.colorScheme` 的对应色阶：
 * 容器本身是主题面，硬编码深色文字会在浅色主题下变成隐形文本。
 *
 * ## 视觉语言（与 feature/home 对齐）
 *
 * - **不用实心大色块**：圆钮 = 半透明面色 + 0.5dp 发丝描边，浮在画面上；
 * - **强调色只给主操作**：唯一填充 `colorScheme.primary` 的是发送键，
 *   其余"已开启"状态用 `primaryContainer`（低饱和暖色容器），面积远小于 5%；
 * - 圆角只从 [LcShape] 取（胶囊给 chrome 容器、`radiusSm` 给菜单项），
 *   间距只从 [LcSpace] 取。
 */
internal object PlayerChrome {
    /**
     * 直接压在**视频画面**上的文字/图标（冷白，不是纯白）。
     *
     * 只有"没有容器托着、直接画在画面上"的东西才用它。凡是躺在
     * [LcSurface.chrome] 或其它主题面里的文字，一律用 `MaterialTheme.colorScheme`
     * 的对应色阶——否则浅色主题下会出现"浅底浅字"的隐形文本。
     */
    val onScrim: Color = LcColor.onSurface

    /** 画面上的装饰性文字/禁用图标。 */
    val ghostOnScrim: Color = LcColor.onSurfaceGhost

    /** 圆钮底：半透明面色，叠在画面上仍有"是有边界的控件"的暗示，但不糊成黑块。 */
    val buttonFill: Color = LcColor.surfaceHigh.copy(alpha = 0.55f)

    /** 圆钮描边（发丝）。 */
    val hairline: Color = LcColor.hairline.copy(alpha = 0.85f)
}

/** 触控目标 48dp（UI_DESIGN §8：所有图标按钮 ≥48dp）。 */
internal val PlayerTouchTarget = 48.dp

/** 圆钮的视觉直径。比热区小一圈，一排按钮才不会连成一条黑边。 */
private val PlayerButtonVisualSize = 40.dp

/**
 * 圆形图标按钮。
 *
 * 三层：48dp 热区 → 40dp 半透明圆 → 19dp 图标。
 * [highlighted] 用 `primaryContainer` 而不是实心 `primary`：观影界面的强调色预算
 * 留给发送键，这里只需要"当前已开启"的可辨差异。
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
    val fill = when {
        !enabled -> Color.Transparent
        highlighted -> MaterialTheme.colorScheme.primaryContainer
        else -> PlayerChrome.buttonFill
    }
    val contentColor = when {
        !enabled -> PlayerChrome.ghostOnScrim
        highlighted -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> tint
    }
    Box(
        modifier = modifier
            .size(PlayerTouchTarget)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(PlayerButtonVisualSize)
                .clip(CircleShape)
                .background(fill)
                .then(
                    // 透明底（禁用态）不描边，否则会出现一个"空的圈"。
                    if (fill == Color.Transparent) {
                        Modifier
                    } else {
                        Modifier.border(0.5.dp, PlayerChrome.hairline, CircleShape)
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(19.dp),
                tint = contentColor,
            )
        }
    }
}

/**
 * 无底色的图标按钮：只给"已经躺在一个 chrome 容器里"的场景用
 * （音量滑杆内部的静音键），避免容器里再叠一层圆钮。
 */
@Composable
internal fun PlayerGlyphButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(19.dp),
            tint = tint,
        )
    }
}

/**
 * 主操作按钮（发送）。
 *
 * 全屏唯一的实心强调色——这是设计系统允许的"5% 强调色"里最重要的那一笔。
 * 不可发送时**不画实心底**，只留在原地变灰：位置不跳动，用户不会误点。
 */
@Composable
internal fun PlayerPrimaryButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(PlayerTouchTarget)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(PlayerButtonVisualSize)
                .clip(CircleShape)
                .background(
                    if (enabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        // 不可发送：用主题的低阶面色，而不是硬编码深色——
                        // 这个钮躺在 chrome 里，硬编码深色在浅色主题下会变成一块黑斑。
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(18.dp),
                tint = if (enabled) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceFaintCompat
                },
            )
        }
    }
}

/**
 * 音量滑杆 + 静音键（横向），整体是一个 chrome 胶囊。
 *
 * 静音态下把滑杆显示为 0，但**不回写** volume——取消静音要能恢复原音量，
 * 那份记忆在上层，UI 只反映当前值。
 */
@Composable
fun PlayerVolumeControl(
    volume: Float,
    muted: Boolean,
    onVolumeChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LcSurface.chrome(modifier = modifier, shape = LcShape.pill) {
        Row(
            modifier = Modifier.padding(horizontal = LcSpace.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 图标反映"当前音量状态"，与侧栏那个静音钮共用同一套图标语义：
            // VolumeOff = 已静音/零音量，VolumeUp = 有声音。
            PlayerGlyphButton(
                icon = if (muted || volume <= 0f) {
                    Icons.AutoMirrored.Rounded.VolumeOff
                } else {
                    Icons.AutoMirrored.Rounded.VolumeUp
                },
                contentDescription = stringResource(
                    if (muted) R.string.player_unmute else R.string.player_mute,
                ),
                onClick = onToggleMute,
            )
            Slider(
                value = if (muted) 0f else volume,
                onValueChange = onVolumeChange,
                modifier = Modifier.width(112.dp),
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    // 滑杆躺在一个 chrome（主题面）里，所以轨道也要跟主题走，
                    // 否则浅色主题下会出现"亮轨道 + 亮底"的隐形轨道。
                    inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant,
                ),
            )
        }
    }
}

/**
 * 留言三档切换（直播 / 弹幕 / 纯净，PRODUCT_REQUIREMENTS §7）——**横排**版本，给竖屏控件条用。
 *
 * 三种模式互斥，分段控件天然表达"当前是哪一个"，不需要额外一行文字解释状态。
 * 顺序固定 LIVE → DANMAKU → OFF（枚举顺序），避免位置跳动导致误点。
 *
 * 纯文字不带图标：竖屏一行要同时放下分段控件和四个圆钮，图标会让它撑出屏幕。
 * 带图标的竖排版本见 [MessageModeRail]。
 */
@Composable
fun MessageModeSwitcher(
    mode: MessageDisplayMode,
    onModeChange: (MessageDisplayMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    LcSurface.chrome(modifier = modifier, shape = LcShape.pill) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MessageDisplayMode.entries.forEach { value ->
                val selected = value == mode
                Row(
                    modifier = Modifier
                        .heightIn(min = 32.dp)
                        .clip(LcShape.pill)
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                Color.Transparent
                            }
                        )
                        .clickable { onModeChange(value) }
                        .padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = messageModeLabel(value),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            // 分段控件整体在一个 chrome 面上，文字用主题的三级色
                            // （onSurfaceFaintCompat）而不是浮层固定色：浅色主题下也不会隐形。
                            MaterialTheme.colorScheme.onSurfaceFaintCompat
                        },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 留言三档切换——**竖排**版本，给横屏右侧竖排操作栏用。
 *
 * 竖排里放三个横排按钮会挤成一梯子，所以整组收进一个 chrome 胶囊，
 * 每项 = 图标 + 标签，选中项用 `primaryContainer` 圆角底。
 */
@Composable
internal fun MessageModeRail(
    mode: MessageDisplayMode,
    onModeChange: (MessageDisplayMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    LcSurface.chrome(modifier = modifier, shape = LcShape.pill) {
        Column(modifier = Modifier.padding(3.dp)) {
            MessageDisplayMode.entries.forEach { value ->
                val selected = value == mode
                val contentColor = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceFaintCompat
                }
                Row(
                    modifier = Modifier
                        .heightIn(min = 34.dp)
                        .clip(LcShape.pill)
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                Color.Transparent
                            }
                        )
                        .clickable { onModeChange(value) }
                        .padding(horizontal = LcSpace.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = messageModeIcon(value),
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = contentColor,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = messageModeLabel(value),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 三种留言模式的图标（仅供分段控件使用，所以是普通函数不是 @Composable）。 */
private fun messageModeIcon(mode: MessageDisplayMode): ImageVector = when (mode) {
    MessageDisplayMode.LIVE -> Icons.Rounded.Forum
    MessageDisplayMode.DANMAKU -> Icons.Rounded.Subtitles
    MessageDisplayMode.OFF -> Icons.Rounded.VisibilityOff
}

/**
 * 底部输入条（chrome 胶囊 + 发送键）。
 *
 * 为什么不用 `TextField`：M3 的 TextField 自带一层 container/indicator，
 * 和 [LcSurface.chrome] 叠起来会出现"胶囊里套胶囊"的双层底。
 * 这里用 `BasicTextField`，外层只有一个 chrome 面，视觉上与顶部胶囊同一套语言。
 *
 * 草稿留在组件内部（`rememberSaveable`）：草稿不是房间状态，
 * 上报给业务层只会让状态机变复杂；发送时才把最终文本交出去。
 */
@Composable
fun PlayerComposer(
    onSend: (String) -> Unit,
    onInteraction: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by rememberSaveable { mutableStateOf("") }

    // 超长输入本地就截断，避免发出去被服务端丢掉（与 ChatMessage.MAX_TEXT_LENGTH 对齐）。
    val canSend = draft.isNotBlank()

    val send = {
        if (canSend) {
            onSend(draft.trim())
            draft = ""
        }
    }

    LcSurface.chrome(modifier = modifier, shape = LcShape.pill) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(start = LcSpace.lg, end = LcSpace.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (draft.isEmpty()) {
                    Text(
                        text = stringResource(R.string.chat_input_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.take(ChatMessage.MAX_TEXT_LENGTH)
                        onInteraction()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        // 用 onFocusChanged 而不是自己维护聚焦状态：焦点由系统管理
                        //（点击、返回键、键盘收起都会改），自己记一份必然不同步，
                        // 导致"输入中暂停自动隐藏"的逻辑失效。
                        .onFocusChanged { state -> onFocusChange(state.isFocused) },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    singleLine = true,
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
            }
            Spacer(Modifier.width(LcSpace.sm))
            PlayerPrimaryButton(
                icon = Icons.AutoMirrored.Rounded.Send,
                contentDescription = stringResource(R.string.chat_send),
                enabled = canSend,
                onClick = send,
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
 * 弹层吃的是主题色（`surfaceContainerHigh` + 描边），所以不用再手写配色：
 * app 注入的 [com.jzh.locoview.core.design.LoCoViewTheme] 已经是设计系统那套。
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
                    text = {
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (option.selected) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    },
                    onClick = { onSelect(option.key) },
                    leadingIcon = {
                        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                            if (option.selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary,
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
