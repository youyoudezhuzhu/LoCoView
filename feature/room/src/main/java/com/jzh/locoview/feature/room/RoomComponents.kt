package com.jzh.locoview.feature.room

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole

/**
 * 房间模块共用的小组件。
 *
 * 风格来源：docs/UI_DESIGN.md §1/§2 与 HomeScreen.kt ——
 * 大圆角（16–28dp）、低饱和 surfaceVariant 做容器、唯一强调色（爆米花橙）只用在
 * "当前状态/主操作"上，不铺大面积渐变。
 *
 * 这些组件刻意都很薄：房间等待页、成员弹层、邀请弹层都要用同一套头像与徽章，
 * 各写一遍必然出现"同一个房主在两处长得不一样"。
 */

/** 头像尺寸档位。用固定枚举而不是随调用方传 dp，避免每个页面各挑一个数值。 */
enum class AvatarSize(val dp: Dp) {
    /** 聊天列表里的一行。 */
    SMALL(26.dp),

    /** 成员网格 / 成员弹层。 */
    MEDIUM(46.dp),

    /** 顶部房主（主角位置）。 */
    LARGE(56.dp),
}

/**
 * Emoji 圆形头像。[avatar] 存的就是 Emoji 字符本身（见 UserProfile 的注释），
 * 所以这里不需要任何图片加载库。
 *
 * [badge] 非空时在右下角叠一个小徽章：房间里的"房主/共享者"身份比昵称更重要，
 * 用徽章而不是文字前缀，避免昵称被截断。
 */
@Composable
fun MemberAvatar(
    avatar: String,
    size: AvatarSize,
    modifier: Modifier = Modifier,
    badge: RoomRole? = null,
    highlighted: Boolean = false,
) {
    val ring = if (highlighted) MaterialTheme.colorScheme.primary else Color.Transparent
    Box(modifier = modifier.size(size.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(size.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface)
                .border(
                    width = if (highlighted) 2.dp else 1.dp,
                    color = if (highlighted) ring else MaterialTheme.colorScheme.outlineVariant,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            // Emoji 的视觉重心偏下，fontSize 取容器的一半左右看起来最接近"头像"
            Text(avatar, fontSize = (size.dp.value * 0.46f).sp)
        }
        if (badge != null) {
            RoleBadgeMark(role = badge, modifier = Modifier.align(Alignment.BottomEnd))
        }
    }
}

/** 角色徽章（圆形小图标）。普通成员不显示——不显示才是"默认身份"。 */
@Composable
private fun RoleBadgeMark(role: RoomRole, modifier: Modifier = Modifier) {
    val (icon, tint, container) = when (role) {
        RoomRole.HOST -> Triple(
            Icons.Rounded.Shield,
            MaterialTheme.colorScheme.onPrimary,
            MaterialTheme.colorScheme.primary,
        )
        RoomRole.SHARER -> Triple(
            Icons.AutoMirrored.Rounded.ScreenShare,
            MaterialTheme.colorScheme.onPrimaryContainer,
            MaterialTheme.colorScheme.primaryContainer,
        )
        RoomRole.MEMBER -> Triple(Icons.Rounded.Shield, Color.Transparent, Color.Transparent)
    }
    if (role == RoomRole.MEMBER) return
    Surface(
        modifier = modifier.size(18.dp),
        shape = CircleShape,
        color = container,
        contentColor = tint,
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.surface),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(10.dp))
        }
    }
}

/** 文字版角色徽章（成员弹层里用，因为那里横向空间够，文字比图标更明确）。 */
@Composable
fun RoleBadge(role: RoomRole, modifier: Modifier = Modifier) {
    val res = roleBadgeRes(role)
    if (res == null) return
    val isHost = role == RoomRole.HOST
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = if (isHost) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.primaryContainer,
        contentColor = if (isHost) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Text(
            text = stringResource(res),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** 成员网格里的一个格子：头像 + 昵称（单行省略）+ 身份徽章。 */
@Composable
fun MemberGridItem(
    member: Member,
    isSelf: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = Color.Transparent,
        ) {
            MemberAvatar(
                avatar = member.avatar,
                size = AvatarSize.MEDIUM,
                badge = member.role.takeIf { it != RoomRole.MEMBER },
                highlighted = isSelf,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = member.nickname,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            if (isSelf) {
                Spacer(Modifier.width(3.dp))
                Text(
                    text = stringResource(R.string.common_you),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** 小节标题：左标题 + 右侧可选说明。房间页只用这一种标题样式，不做装饰性下划线。 */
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
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        val trailing = trailingText ?: trailingRes?.let { stringResource(it) }
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 卡片容器：整个房间模块统一用 24dp 圆角 + surfaceVariant，避免每处自定圆角。 */
@Composable
fun RoomCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(18.dp)) { content() }
    }
}

/**
 * 一次性的"小圆点 + 文案"标签，用于展示共享参数（画质/FPS/码率/音频）。
 *
 * 为什么不用 AssistChip：chip 有最小触摸目标与点击语义，而这里是纯信息，
 * 可点击的假 chip 会误导用户去点它。
 */
@Composable
fun InfoPill(
    text: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    val container = if (emphasized) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.surface
    val content = if (emphasized) MaterialTheme.colorScheme.onPrimary
    else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = container,
        contentColor = content,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (emphasized) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/**
 * 未共享空状态的步骤提示：① 申请共享 → ② 房主同意 → ③ 一起开看。
 *
 * 用数字圈而不是图标：这个流程的**顺序**是信息本身，图标表达不出先后。
 */
@Composable
fun StepPill(index: Int, @StringRes labelRes: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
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

/**
 * 复制文本到系统剪贴板。
 *
 * 为什么不用 Compose 的 `LocalClipboardManager`：它在新版本里已标记为待废弃
 * （异步 Clipboard 接口才是后续方向），而我们要的东西只是一次同步 setText，
 * 直接用平台 API 更稳，也不必跟着 Compose 的 API 迁移。
 *
 * 剪贴板属于"纯平台副作用"，没有业务语义，所以放在 UI 组件里自己处理，
 * 不像"加入房间"那样参数化出去。
 */
@Composable
fun rememberClipboardWriter(): (String) -> Unit {
    val context = LocalContext.current
    return { text ->
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText("LoCoView", text))
    }
}

/** 竖线之外的唯一"留白常量"，让几个页面的节奏一致。 */
val RoomSectionGap: Dp = 18.dp
