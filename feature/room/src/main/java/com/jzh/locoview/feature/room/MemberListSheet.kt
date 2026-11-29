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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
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
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemberListSheet(
    members: List<Member>,
    maxMembers: Int,
    selfId: UserId?,
    isHost: Boolean,
    onKick: (Member) -> Unit,
    onCloseRoom: (() -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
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
    onCloseRoom: (() -> Unit)?,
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
            .padding(bottom = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.member_list_title, ordered.size, maxMembers),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            if (onCloseRoom != null && isHost) {
                TextButton(onClick = { confirmingClose = true }) {
                    Text(
                        text = stringResource(R.string.member_list_close_room),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.member_list_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 2.dp),
        )
        Spacer(Modifier.height(8.dp))

        LazyColumn(
            // 8 人上限 × 一人一行 ≈ 560dp，再高就滚动，弹层不该顶到状态栏
            modifier = Modifier.heightIn(max = 460.dp),
        ) {
            items(ordered, key = { it.userId.value }) { member ->
                MemberRow(
                    member = member,
                    isSelf = member.userId == selfId,
                    canKick = isHost && member.role != RoomRole.HOST && member.userId != selfId,
                    onKick = { kicking = member },
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(horizontal = 22.dp),
                )
            }
        }

        if (!isHost) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.member_list_host_only_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 22.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_done)) }
        }
    }

    // ---- 踢人确认 ----
    val target = kicking
    if (target != null) {
        AlertDialog(
            onDismissRequest = { kicking = null },
            title = {
                Text(stringResource(R.string.member_list_kick_confirm_title, target.nickname))
            },
            text = { Text(stringResource(R.string.member_list_kick_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        kicking = null
                        onKick(target)
                    }
                ) {
                    Text(
                        text = stringResource(R.string.member_list_kick),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { kicking = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    // ---- 关房确认 ----
    if (confirmingClose && onCloseRoom != null) {
        AlertDialog(
            onDismissRequest = { confirmingClose = false },
            title = { Text(stringResource(R.string.member_list_close_room_confirm_title)) },
            text = { Text(stringResource(R.string.member_list_close_room_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingClose = false
                        onCloseRoom()
                    }
                ) {
                    Text(
                        text = stringResource(R.string.member_list_close_room),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClose = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

/** 一行成员：头像 + 昵称（+ 角色徽章）+ 观看状态 + 踢人按钮。 */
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
            .padding(start = 22.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MemberAvatar(
            avatar = member.avatar,
            size = AvatarSize.MEDIUM,
            badge = member.role.takeIf { it != RoomRole.MEMBER },
            highlighted = isSelf,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = member.nickname,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isSelf) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.common_you),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (member.role != RoomRole.MEMBER) {
                    Spacer(Modifier.width(8.dp))
                    RoleBadge(role = member.role)
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(
                            if (member.watchingMedia) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline
                        ),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(
                        if (member.watchingMedia) R.string.member_list_watching
                        else R.string.member_list_not_watching
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (canKick) {
            IconButton(onClick = onKick) {
                Icon(
                    imageVector = Icons.Rounded.PersonRemove,
                    contentDescription = stringResource(R.string.member_list_kick),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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

@Preview(name = "成员列表 · 房主视角", showBackground = true, widthDp = 380)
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

@Preview(name = "成员列表 · 普通成员视角", showBackground = true, widthDp = 380)
@Composable
private fun MemberListMemberPreview() {
    RoomPreviewSurface {
        MemberListContent(
            members = previewMembers(),
            maxMembers = 4,
            selfId = UserId("u-me"),
            isHost = false,
            onKick = {},
            onCloseRoom = null,
            onDismiss = {},
        )
    }
}
