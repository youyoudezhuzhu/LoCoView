package com.jzh.locoview.feature.room

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jzh.locoview.core.design.LcMotion
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.LcSurface
import com.jzh.locoview.core.design.onSurfaceFaintCompat
import com.jzh.locoview.core.design.onSurfaceGhostCompat
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole

/**
 * 房间模块的共用视觉词汇。
 *
 * ## 这个文件解决什么问题
 *
 * 房间相关界面有 7 个（等待页、创建、成员、邀请、IP 输入、密码、共享卡），
 * 如果各自拼 Material 组件，必然出现"同一个主按钮在两处圆角不同、同一个头像
 * 在两处深浅不同"。所以这里把**形状、层级、操作层级**收成一套固定词汇：
 *
 * | 词汇 | 用途 | 视觉 |
 * |---|---|---|
 * | [RoomPrimaryPill] | 一个界面里**唯一**的主操作 | 实心强调色胶囊 |
 * | [RoomSecondaryPill] | 需要显性但非主操作 | 发丝描边 + 透明底 |
 * | [RoomTextAction] | 弱操作（取消、完成） | 纯文字 |
 * | [RoomCircleButton] | 图标操作（邀请、离开） | 圆形容器 |
 * | [RoomTextField] | 所有文本输入 | 面色阶梯容器 + 聚焦时才亮边 |
 * | [RoomToggle] | 布尔开关 | 自绘胶囊轨道 |
 * | [RoomCard] | 躺在页面上的分组 | `LcSurface.card` + 大圆角 |
 *
 * ## 为什么强调色只给主操作
 *
 * 设计系统规定强调色面积 ≤ 5%。一个房间里同时有"申请共享""开始观看"
 * "同意""发送"四个动作，如果都上实心橙色，屏幕上就会同时亮四块，
 * 观众的眼睛不知道先看哪里——影院要的是"暗场里只有一束光"。
 */

/**
 * 尺寸常量。
 *
 * 间距、圆角一律走 [LcSpace] / [LcShape]；这里只放**圆角与间距之外**的
 * 图解尺寸（图标、头像环、开关轨道、徽章直径）。集中在一处是为了让
 * "某处突然多出 3dp"这种事不可能发生，而不是为了绕开令牌体系。
 */
internal object RoomSize {
    val hairline: Dp = 0.5.dp
    val border: Dp = 1.dp
    val borderStrong: Dp = 1.5.dp

    /** 行内图标。 */
    val iconXs: Dp = 14.dp
    val iconSm: Dp = 17.dp
    val iconMd: Dp = 20.dp
    val iconLg: Dp = 34.dp

    /** 图标按钮的触摸目标（≥ 44dp，低于这个值拇指点不准）。 */
    val touch: Dp = 44.dp

    /** 主操作按钮最小高度。 */
    val actionHeight: Dp = 50.dp

    /** 角标：外环是"挖空"描边，内圆是角色色块。 */
    val badge: Dp = 19.dp
    val badgeRing: Dp = 2.dp
    val badgeIcon: Dp = 10.dp

    /** 步骤数字圈。 */
    val stepCircle: Dp = 20.dp

    /** 成员行里的"观看中"状态点。 */
    val watchDot: Dp = 6.dp

    /** 开关：轨道 44×26，滑块 20，四周留 3dp。 */
    val switchTrackW: Dp = 44.dp
    val switchTrackH: Dp = 26.dp
    val switchKnob: Dp = 20.dp
    val switchInset: Dp = 3.dp

    /** 弹层拖动条。 */
    val grabberW: Dp = 34.dp
    val grabberH: Dp = 4.dp

    /** 引导卡顶部的图标台（"银幕上的一束光"）。 */
    val heroTile: Dp = 66.dp

    /** 成员网格格子宽度：头像 46 + 两侧留白，一行 4 个正好占满常见手机宽度。 */
    val gridCell: Dp = 68.dp

    /**
     * 成员列表的可滚动上限。
     *
     * 8 人上限 × 一人一行 ≈ 560dp，再高弹层会顶到状态栏；460dp 大约能露出
     * 7 行，够用且留出"下面还有"的暗示。
     */
    val memberListMax: Dp = 460.dp

    /**
     * 消息气泡最大宽度。
     *
     * 为什么是绝对值而不是百分比：百分比需要 `BoxWithConstraints`/`fillMaxWidth(fraction)`
     * 才能拿到，而两者都会让气泡内的文本测量多一层；这里用一个在小屏（360dp）
     * 上也只占 78% 的值，效果一样而实现简单。
     */
    val bubbleMax: Dp = 280.dp

    /** 对话框最大高度占屏幕比例：再高就滚动，否则底部按钮会被顶出屏幕。 */
    const val dialogMaxScreenFraction: Float = 0.88f
}

// ══════════════════════ 头像与身份 ══════════════════════

/** 头像尺寸档位。用固定枚举而不是随调用方传 dp，避免每个页面各挑一个数值。 */
enum class AvatarSize(val dp: Dp) {
    /** 聊天气泡旁边的头像。 */
    SMALL(26.dp),

    /** 成员网格 / 成员列表。 */
    MEDIUM(46.dp),

    /** 顶部房主（主角位置）。 */
    LARGE(56.dp),
}

/**
 * Emoji 圆头像。[avatar] 存的就是 Emoji 字符本身（见 [com.jzh.locoview.core.model.EmojiAvatar]），
 * 所以这里不需要任何图片加载库。
 *
 * [badge] 非空时在右下角叠一个**小角标**（图标，不是文字）：
 * 网格格子只有 68dp 宽，"房主"两个汉字会挤掉昵称，而一个盾牌图标不会。
 *
 * [highlighted] 用于"这是我"：只加一圈强调色描边，不填充——填充会让自己的头像
 * 看起来像"选中态"，而这里要表达的是"哪一格是我"。
 */
@Composable
fun MemberAvatar(
    avatar: String,
    size: AvatarSize,
    modifier: Modifier = Modifier,
    badge: RoomRole? = null,
    highlighted: Boolean = false,
) {
    Box(modifier = modifier.size(size.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(size.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .border(
                    width = if (highlighted) RoomSize.borderStrong else RoomSize.hairline,
                    color = if (highlighted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            // Emoji 的视觉重心偏下，字号取容器的一半左右看起来最接近"头像"
            Text(avatar, fontSize = (size.dp.value * 0.46f).sp)
        }
        if (badge != null && badge != RoomRole.MEMBER) {
            RoleCorner(badge = badge, modifier = Modifier.align(Alignment.BottomEnd))
        }
    }
}

/**
 * 角色角标：一个带底色的迷你圆，压着头像右下角。
 *
 * 外圈套一圈和卡片同色的描边（"挖空"效果），否则角标会和头像糊在一起。
 */
@Composable
private fun RoleCorner(badge: RoomRole, modifier: Modifier = Modifier) {
    val container = when (badge) {
        RoomRole.HOST -> MaterialTheme.colorScheme.primary
        RoomRole.SHARER -> MaterialTheme.colorScheme.primaryContainer
        RoomRole.MEMBER -> Color.Transparent
    }
    val tint = when (badge) {
        RoomRole.HOST -> MaterialTheme.colorScheme.onPrimary
        RoomRole.SHARER -> MaterialTheme.colorScheme.onPrimaryContainer
        RoomRole.MEMBER -> Color.Transparent
    }
    val icon = when (badge) {
        RoomRole.HOST -> Icons.Rounded.Shield
        RoomRole.SHARER -> Icons.AutoMirrored.Rounded.ScreenShare
        RoomRole.MEMBER -> Icons.Rounded.Shield
    }
    Box(
        modifier = modifier
            .size(RoomSize.badge)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(RoomSize.badgeRing),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(RoomSize.badge - RoomSize.badgeRing * 2)
                .clip(CircleShape)
                .background(container),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(RoomSize.badgeIcon),
                tint = tint,
            )
        }
    }
}

/**
 * 文字版角色徽章（成员弹层里用：那里横向空间够，文字比图标更明确）。
 *
 * 刻意**不用**实心强调色：弹层里可能同时有 8 行，每行一个实心橙块会很吵。
 */
@Composable
fun RoleBadge(role: RoomRole, modifier: Modifier = Modifier) {
    val res = roleBadgeRes(role)
    if (res == null) return
    Box(
        modifier = modifier
            .clip(LcShape.pill)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(horizontal = LcSpace.sm, vertical = LcSpace.xxs),
    ) {
        Text(
            text = stringResource(res),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

/**
 * 成员网格里的一个格子：头像 + 昵称（单行省略）+ 身份角标。
 */
@Composable
fun MemberGridItem(
    member: Member,
    isSelf: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(LcShape.radiusLg)
            .clickable(onClick = onClick)
            .padding(vertical = LcSpace.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MemberAvatar(
            avatar = member.avatar,
            size = AvatarSize.MEDIUM,
            badge = member.role,
            highlighted = isSelf,
        )
        Spacer(Modifier.height(LcSpace.sm))
        Text(
            text = member.nickname,
            style = MaterialTheme.typography.labelMedium,
            color = if (isSelf) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** 网格里的"空位"：虚线感的圆 + 加号，让人一眼看出还能坐几个人。 */
@Composable
fun EmptySeatItem(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(LcShape.radiusLg)
            .clickable(onClick = onClick)
            .padding(vertical = LcSpace.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(AvatarSize.MEDIUM.dp)
                .clip(CircleShape)
                .border(RoomSize.hairline, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = stringResource(R.string.room_waiting_seat_empty),
                modifier = Modifier.size(RoomSize.iconSm),
                tint = MaterialTheme.colorScheme.onSurfaceGhostCompat,
            )
        }
        Spacer(Modifier.height(LcSpace.sm))
        Text(
            text = stringResource(R.string.room_waiting_seat_empty),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceGhostCompat,
            maxLines = 1,
        )
    }
}

// ══════════════════════ 小节标题 ══════════════════════

/**
 * 小节标题：左标题 + 右侧可选说明。
 *
 * 房间页只用这一种标题样式：**不画下划线、不画分割线**——区块靠
 * 字号（titleSmall）与留白（[LcSpace.sectionGap]）分开。
 */
@Composable
fun SectionHeader(
    @StringRes titleRes: Int,
    modifier: Modifier = Modifier,
    @StringRes trailingRes: Int? = null,
    trailingText: String? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        val trailing = trailingText ?: trailingRes?.let { stringResource(it) }
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ══════════════════════ 卡片与 pill ══════════════════════

/**
 * 卡片容器：整个房间模块统一用 [LcShape.lg] 圆角 + `LcSurface.card` 的面色阶梯 +
 * 发丝描边，无阴影（阴影只会让静态背景上的界面显得"糊"）。
 */
@Composable
fun RoomCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    LcSurface.card(modifier = modifier.fillMaxWidth(), shape = LcShape.radiusLg, selected = selected) {
        Column(modifier = Modifier.padding(LcSpace.cardPad), content = content)
    }
}

/**
 * 纯信息 pill（画质 / FPS / 码率 / 音频）。
 *
 * 为什么不用 AssistChip：chip 带最小触摸目标与点击语义，而这里是**纯信息**，
 * 一个"看起来能点但其实点不动"的控件会让人反复去点。
 */
@Composable
fun InfoPill(
    text: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    Box(
        modifier = modifier
            .clip(LcShape.pill)
            .background(
                if (emphasized) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                }
            )
            .padding(horizontal = LcSpace.md, vertical = LcSpace.xs),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (emphasized) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

/**
 * 未共享引导卡里的步骤提示：① 申请共享 → ② 房主同意 → ③ 一起开看。
 *
 * 用数字圈而不是图标：这个流程的**顺序**本身就是信息，图标表达不出先后。
 */
@Composable
fun StepPill(index: Int, @StringRes labelRes: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
    ) {
        Box(
            modifier = Modifier
                .size(RoomSize.stepCircle)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = index.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ══════════════════════ 操作层级 ══════════════════════

/**
 * 主操作按钮：实心强调色胶囊。**一个界面里只该出现一个**。
 *
 * [enabled] 为 false 时降到面色阶梯 + 弱文字，而不是"半透明橙色"——
 * 半透明的强调色仍然在抢注意力，而一个禁用按钮本来就不该被看见。
 */
@Composable
fun RoomPrimaryPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    val container = if (enabled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val content = if (enabled) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceGhostCompat
    }
    Row(
        modifier = modifier
            .clip(LcShape.pill)
            .background(container)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = LcSpace.xl, vertical = LcSpace.md),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(RoomSize.iconSm), tint = content)
            Spacer(Modifier.width(LcSpace.sm))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 破坏性主操作：危险色实心。只用于"确认离开/移出/关房"这类对话框的确认键。 */
@Composable
fun RoomDangerPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val container = if (enabled) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val content = if (enabled) {
        MaterialTheme.colorScheme.onError
    } else {
        MaterialTheme.colorScheme.onSurfaceGhostCompat
    }
    Box(
        modifier = modifier
            .clip(LcShape.pill)
            .background(container)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = LcSpace.xl, vertical = LcSpace.md),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 次要操作：发丝描边 + 透明底。用于"停止共享""拒绝"这类不该被强调的动作。 */
@Composable
fun RoomSecondaryPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    danger: Boolean = false,
) {
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceGhostCompat
        danger -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val border = when {
        !enabled -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        danger -> MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.outline
    }
    Row(
        modifier = modifier
            .clip(LcShape.pill)
            .border(RoomSize.hairline, border, LcShape.pill)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = LcSpace.xl, vertical = LcSpace.md),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(RoomSize.iconSm), tint = tint)
            Spacer(Modifier.width(LcSpace.sm))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 纯文字操作（取消 / 完成 / 跳过）：没有容器，只有强调色文字。 */
@Composable
fun RoomTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = when {
            !enabled -> MaterialTheme.colorScheme.onSurfaceGhostCompat
            danger -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.primary
        },
        maxLines = 1,
        modifier = modifier
            .clip(LcShape.pill)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = LcSpace.md, vertical = LcSpace.sm),
    )
}

/**
 * 图标操作（圆形容器）。
 *
 * 触摸目标固定在 [RoomSize.touch]，图标本身只有 17–20dp——
 * 图标放大到 44dp 会显得"胖"，而点击区不放大就会点不准。
 */
@Composable
fun RoomCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color? = null,
    filled: Boolean = false,
) {
    val iconTint = tint ?: if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurfaceGhostCompat
    }
    Box(
        modifier = modifier
            .size(RoomSize.touch)
            .clip(CircleShape)
            .background(
                if (filled) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent
            )
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .alpha(if (enabled) 1f else 0.5f),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(RoomSize.iconMd),
            tint = iconTint,
        )
    }
}

// ══════════════════════ 输入 ══════════════════════

/**
 * 房间模块统一的文本输入。
 *
 * 与 `OutlinedTextField` 的差别（都是刻意的）：
 * - 默认不画边框，只在**聚焦时**亮一圈强调色——表单在默认态应该是安静的；
 * - label 放在输入框**外面**上方，而不是浮在边框里（浮动 label 会让输入框
 *   默认就有两条线，正是要避免的"工具软件感"）；
 * - 底色用 `surfaceContainerLow`（比页面低一档），让"可输入区域"像一块凹陷。
 */
@Composable
fun RoomTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    enabled: Boolean = true,
    isError: Boolean = false,
    leadingIcon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    supportingText: String? = null,
    supportingIsError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    textStyle: TextStyle? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    val borderColor = when {
        isError -> MaterialTheme.colorScheme.error
        focused -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = LcSpace.sm),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(LcShape.radiusMd)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .border(
                    width = if (focused || isError) RoomSize.border else RoomSize.hairline,
                    color = borderColor,
                    shape = LcShape.radiusMd,
                )
                .padding(horizontal = LcSpace.cardPad, vertical = LcSpace.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(RoomSize.iconSm),
                    tint = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                )
                Spacer(Modifier.width(LcSpace.sm))
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty() && placeholder != null) {
                    Text(
                        text = placeholder,
                        style = textStyle ?: MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceGhostCompat,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    textStyle = (textStyle ?: MaterialTheme.typography.bodyLarge).copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    singleLine = true,
                    visualTransformation = visualTransformation,
                    keyboardOptions = keyboardOptions,
                    keyboardActions = keyboardActions,
                    interactionSource = interactionSource,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(LcSpace.sm))
                trailing()
            }
        }
        if (supportingText != null) {
            Text(
                text = supportingText,
                style = MaterialTheme.typography.labelSmall,
                color = if (supportingIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceFaintCompat
                },
                modifier = Modifier.padding(top = LcSpace.sm, start = LcSpace.xxs),
            )
        }
    }
}

/**
 * 布尔开关（自绘胶囊）。
 *
 * 不用 Material `Switch`：它的尺寸与描边是为"设置列表里一行"设计的，
 * 在弹层里和我们的圆角体系对不上；自绘还能让轨道在关闭态**几乎消失**，
 * 视觉噪音更低。
 */
@Composable
fun RoomToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = tween(LcMotion.QUICK_MS),
        label = "toggleTrack",
    )
    val knobOffset by animateDpAsState(
        targetValue = if (checked) {
            RoomSize.switchTrackW - RoomSize.switchKnob - RoomSize.switchInset
        } else {
            RoomSize.switchInset
        },
        animationSpec = tween(LcMotion.QUICK_MS),
        label = "toggleKnob",
    )
    Box(
        modifier = modifier
            .size(width = RoomSize.switchTrackW, height = RoomSize.switchTrackH)
            .clip(LcShape.pill)
            .background(trackColor)
            .then(if (enabled) Modifier.clickable { onCheckedChange(!checked) } else Modifier),
    ) {
        Box(
            modifier = Modifier
                .padding(start = knobOffset, top = RoomSize.switchInset)
                .size(RoomSize.switchKnob)
                .clip(CircleShape)
                .background(
                    if (checked) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                ),
        )
    }
}

/**
 * 分段选择（人数上限这种有限离散值）。
 *
 * 用 chip 而不是滑杆：1–8 只有 8 个值，chip 一步到位；滑杆在这个区间里
 * 又难精确又慢。选中态用实心强调色是**允许**的——这是一次性表单里
 * 唯一的"当前选择"，不是常驻的操作按钮。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoomSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
        verticalArrangement = Arrangement.spacedBy(LcSpace.sm),
    ) {
        for ((index, label) in options.withIndex()) {
            val selected = index == selectedIndex
            val container by animateColorAsState(
                targetValue = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                animationSpec = tween(LcMotion.QUICK_MS),
                label = "segmentContainer",
            )
            Box(
                modifier = Modifier
                    .size(width = RoomSize.touch, height = RoomSize.touch - LcSpace.sm)
                    .clip(LcShape.radiusSm)
                    .background(container)
                    .clickable { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

// ══════════════════════ 对话框与弹层 ══════════════════════

/**
 * 房间模块统一的对话框外壳。
 *
 * 不用 `AlertDialog`：它的标题/正文/按钮排版是固定模板，圆角（28dp）与
 * 按钮位置（右下 TextButton）都跟我们的体系不搭。这里自己拼一个
 * `LcSurface.sheet` 容器 —— 弹层该有的阴影层级、发丝描边都由设计系统给。
 */
@Composable
fun RoomDialog(
    onDismissRequest: () -> Unit,
    title: String,
    message: String? = null,
    confirmText: String? = null,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    confirmDanger: Boolean = false,
    dismissText: String? = null,
    onDismiss: (() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // 用 BoxWithConstraints 量一次屏幕高度，把对话框上限锁在 88%：
        // 内容可能比屏幕高（IP 输入 + 最近地址 + 错误提示），不限高的话
        // 底部按钮会被顶出屏幕——那等于没有"取消"。
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                // 对话框是整个 window 的宽度，左右各留 24dp 才像"浮起来的一张卡"
                .padding(horizontal = LcSpace.xxl, vertical = LcSpace.xxl),
        ) {
            val maxDialogHeight = maxHeight * RoomSize.dialogMaxScreenFraction
            LcSurface.sheet(shape = LcShape.radiusXl) {
                Column(
                    modifier = Modifier
                        .heightIn(max = maxDialogHeight)
                        .padding(LcSpace.xxl)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (message != null) {
                        Spacer(Modifier.height(LcSpace.sm))
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (content != null) {
                        Spacer(Modifier.height(LcSpace.lg))
                        content()
                    }
                    if (confirmText != null || dismissText != null) {
                        Spacer(Modifier.height(LcSpace.xxl))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (dismissText != null) {
                                RoomSecondaryPill(
                                    text = dismissText,
                                    onClick = { onDismiss?.invoke() },
                                )
                                Spacer(Modifier.width(LcSpace.sm))
                            }
                            if (confirmText != null && onConfirm != null) {
                                if (confirmDanger) {
                                    // 破坏性操作（离开 / 移出 / 关房）用危险色实心：
                                    // 它仍然是"这一屏唯一的主操作"，只是颜色在说"想清楚"。
                                    RoomDangerPill(
                                        text = confirmText,
                                        onClick = onConfirm,
                                        enabled = confirmEnabled,
                                    )
                                } else {
                                    RoomPrimaryPill(
                                        text = confirmText,
                                        onClick = onConfirm,
                                        enabled = confirmEnabled,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 房间模块统一的底部弹层外壳。
 *
 * 保留 `ModalBottomSheet`（它的手势、拖拽关闭、IME 处理是平台行为，重写不值得），
 * 但把外观全部改成设计系统的：顶部 [LcShape.xl] 圆角、面色阶梯、自绘拖动条。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomBottomSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.72f),
        shape = RoundedCornerShape(topStart = LcShape.xl, topEnd = LcShape.xl),
        dragHandle = { SheetGrabber() },
    ) {
        content()
    }
}

/** 自绘拖动条：默认的 `DragHandle` 是全宽居中一条灰线，太"系统"。 */
@Composable
private fun SheetGrabber() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = LcSpace.md),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = RoomSize.grabberW, height = RoomSize.grabberH)
                .clip(LcShape.pill)
                .background(MaterialTheme.colorScheme.onSurfaceGhostCompat),
        )
    }
}

/** 弹层/对话框顶部的一句话说明（标题下方的副文案）。 */
@Composable
fun RoomSubtitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** 等宽字体文本（房间号、地址这类"要逐字符读"的内容）。 */
@Composable
fun MonoText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    letterSpacing: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
) {
    Text(
        text = text,
        style = style.copy(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            letterSpacing = letterSpacing,
        ),
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}
