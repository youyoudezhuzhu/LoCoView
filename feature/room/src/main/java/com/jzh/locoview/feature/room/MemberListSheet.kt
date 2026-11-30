package com.jzh.locoview.feature.room

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.onSurfaceFaintCompat
import com.jzh.locoview.core.design.onSurfaceGhostCompat
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.core.model.UserId

/**
 * 成员列表底部弹层（docs/UI_DESIGN.md §3「房间等待 · 成员 Emoji 网格」的展开视图）。
 *
 * 为什么网格之外还要一个弹层：网格为了"看得爽"牺牲了信息（没有观看状态、没有操作），
 * 而房主踢人、看谁没在看，这些都需要一行一人、横向排满的信息密度。
 *
 * 权限只影响**操作按钮**，不影响列表内容：普通成员也能看到谁是房主、谁在共享，
 * 这是"一起看电影"的氛围，不该做成权限黑箱。
 *
 * 视觉上与网格保持一致：**不画分割线**，靠 44dp 行高 + 12dp 间距把行分开；
 * 行本身可点（点击不做事，只提供按压反馈的语义）——真正可点的是右侧的移除按钮。
 */
@Composable
fun MemberListSheet(
    members: List<Member>,
    maxMembers: Int,
    selfId: UserId?,
    isHost: Boolean,
    onKick: (Member) -> Unit,
    onCloseRoom: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RoomBottomSheet(onDismiss = onDismiss, modifier = modifier) {
        MemberListContent(
            members = members,
            maxMembers = maxMembers,
            selfId = selfId,
            isHost = isHost,
            onKick = onKick,
            onCloseRoom = onCloseRoom,
            onDismiss = onDismiss,
        )
    }
}

@Composable
fun MemberListContent(
    members: List<Member>,
    maxMembers: Int,
    selfId: UserId?,
    isHost: Boolean,
    onKick: (Member) -> Unit,
    onCloseRoom: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ordered = orderedMembers(members)
    // 待确认的踢人目标：踢人是破坏性操作，必须先确认
    var kicking by remember { mutableStateOf<Member?>(null) }
    var confirmingClose by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = LcSpace.sm),
    ) {
        // 标题区：主标题是数字，副标题才是"成员"——因为人数是会变的东西，
        // 用户每次打开这个弹层想知道的是"现在几个人"。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LcSpace.pageH),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.member_list_title, ordered.size, maxMembers),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(LcSpace.xs))
                RoomSubtitle(stringResource(R.string.member_list_subtitle))
            }
            if (isHost) {
                RoomTextAction(
                    text = stringResource(R.string.member_list_close_room),
                    onClick = { confirmingClose = true },
                    danger = true,
                )
            }
        }

        Spacer(Modifier.height(LcSpace.lg))

        LazyColumn(
            modifier = Modifier.heightIn(max = RoomSize.memberListMax),
            contentPadding = PaddingValues(
                start = LcSpace.pageH,
                end = LcSpace.pageH,
            ),
            verticalArrangement = Arrangement.spacedBy(LcSpace.xs),
        ) {
            items(ordered, key = { it.userId.value }) { member ->
                MemberRow(
                    member = member,
                    isSelf = member.userId == selfId,
                    canKick = isHost && member.role != RoomRole.HOST && member.userId != selfId,
                    onKick = { kicking = member },
                )
            }
        }

        if (!isHost) {
            Spacer(Modifier.height(LcSpace.sm))
            Text(
                text = stringResource(R.string.member_list_host_only_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceGhostCompat,
                modifier = Modifier.padding(horizontal = LcSpace.pageH),
            )
        }

        Spacer(Modifier.height(LcSpace.md))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LcSpace.pageH),
            horizontalArrangement = Arrangement.End,
        ) {
            RoomSecondaryPill(
                text = stringResource(R.string.common_done),
                onClick = onDismiss,
            )
        }
    }

    // ---- 踢人确认 ----
    val target = kicking
    if (target != null) {
        RoomDialog(
            onDismissRequest = { kicking = null },
            title = stringResource(R.string.member_list_kick_confirm_title, target.nickname),
            message = stringResource(R.string.member_list_kick_confirm_body),
            confirmText = stringResource(R.string.member_list_kick),
            confirmDanger = true,
            onConfirm = {
                kicking = null
                onKick(target)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { kicking = null },
        )
    }

    // ---- 关房确认 ----
    if (confirmingClose) {
        RoomDialog(
            onDismissRequest = { confirmingClose = false },
            title = stringResource(R.string.member_list_close_room_confirm_title),
            message = stringResource(R.string.member_list_close_room_confirm_body),
            confirmText = stringResource(R.string.member_list_close_room),
            confirmDanger = true,
            onConfirm = {
                confirmingClose = false
                onCloseRoom()
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { confirmingClose = false },
        )
    }
}

/**
 * 一行成员：头像 + 昵称（+ 身份徽章）+ 观看状态 + 踢人按钮。
 *
 * 观看状态用**小圆点 + 文字**而不是只有圆点：圆点在色弱用户眼里可能分不出
 * 绿/灰，文字是信息的第一载体，圆点只是加速扫视。
 */
@Composable
private fun MemberRow(
    member: Member,
    isSelf: Boolean,
    canKick: Boolean,
    onKick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(LcShape.radiusMd)
            .background(
                if (isSelf) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                } else {
                    Color.Transparent
                }
            )
            .padding(start = LcSpace.md, end = LcSpace.xs, top = LcSpace.sm, bottom = LcSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MemberAvatar(
            avatar = member.avatar,
            size = AvatarSize.MEDIUM,
            badge = member.role,
            highlighted = isSelf,
        )
        Spacer(Modifier.width(LcSpace.md))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = member.nickname,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isSelf) {
                    Spacer(Modifier.width(LcSpace.sm))
                    Text(
                        text = stringResource(R.string.common_you),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                    )
                }
                if (member.role != RoomRole.MEMBER) {
                    Spacer(Modifier.width(LcSpace.sm))
                    RoleBadge(role = member.role)
                }
            }
            Spacer(Modifier.height(LcSpace.xxs))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(RoomSize.watchDot)
                        .clip(CircleShape)
                        .background(
                            if (member.watchingMedia) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            }
                        ),
                )
                Spacer(Modifier.width(LcSpace.sm))
                Text(
                    text = stringResource(
                        if (member.watchingMedia) R.string.member_list_watching
                        else R.string.member_list_not_watching
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (member.watchingMedia) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurfaceGhostCompat
                    },
                )
            }
        }
        if (canKick) {
            RoomCircleButton(
                icon = Icons.Rounded.PersonRemove,
                contentDescription = stringResource(R.string.member_list_kick),
                onClick = onKick,
                tint = MaterialTheme.colorScheme.onSurfaceFaintCompat,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Preview
// ---------------------------------------------------------------------------

internal fun previewMembers(): List<Member> = listOf(
    Member(
        userId = UserId("u-host"),
        nickname = "安静的放映员",
        avatar = "🐼",
        role = RoomRole.HOST,
        joinedAtMs = 0L,
        lastSeenMs = 0L,
        watchingMedia = true,
    ),
    Member(
        userId = UserId("u-sharer"),
        nickname = "阿狸",
        avatar = "🦊",
        role = RoomRole.SHARER,
        joinedAtMs = 10L,
        lastSeenMs = 0L,
        watchingMedia = true,
    ),
    Member(
        userId = UserId("u-me"),
        nickname = "小猫",
        avatar = "🐱",
        role = RoomRole.MEMBER,
        joinedAtMs = 20L,
        lastSeenMs = 0L,
        watchingMedia = false,
    ),
)

@Preview(name = "成员列表 · 房主视角", showBackground = true, widthDp = 380, heightDp = 560)
@Composable
private fun MemberListHostPreview() {
    RoomPreviewSurface {
        MemberListContent(
            members = previewMembers(),
            maxMembers = 8,
            selfId = UserId("u-host"),
            isHost = true,
            onKick = {},
            onCloseRoom = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "成员列表 · 普通成员视角", showBackground = true, widthDp = 380, heightDp = 560)
@Composable
private fun MemberListMemberPreview() {
    RoomPreviewSurface {
        MemberListContent(
            members = previewMembers(),
            maxMembers = 4,
            selfId = UserId("u-me"),
            isHost = false,
            onKick = {},
            onCloseRoom = {},
            onDismiss = {},
        )
    }
}
