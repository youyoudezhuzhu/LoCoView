package com.jzh.locoview.feature.room

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId

/**
 * 房间等待界面（docs/UI_DESIGN.md §3「房间等待」、PRD §13）。
 *
 * 这一屏要同时回答三个问题，所以布局按这个顺序自上而下：
 * 1. **我在哪个房间、谁是房主、还有谁来** → 顶部标题 + 成员网格；
 * 2. **现在能不能看** → 共享状态卡（未共享时是引导卡，不是空白播放器）；
 * 3. **大家在说什么、我能做什么** → 聊天区 + 底部操作。
 *
 * 为什么整屏只用一个 LazyColumn：成员网格 + 共享卡 + 聊天列表如果各自滚动，
 * 会变成三层嵌套滚动，手指下去不知道滚谁；一个列表让"房间内容"是连续的。
 * 聊天消息放到列表末尾，新消息出现时自动滚到底。
 *
 * 纯函数式：房间状态与聊天记录都由参数传入，事件用 lambda 回调，
 * 所以这一屏可以在没有任何服务端/ViewModel 的情况下做 Preview。
 */
@Composable
fun RoomWaitingScreen(
    room: RoomState,
    chatMessages: List<ChatMessage>,
    selfId: UserId?,
    reconnecting: Boolean,
    onCopyRoomId: () -> Unit,
    onRequestShare: () -> Unit,
    onRespondShareRequest: (accept: Boolean) -> Unit,
    onStartSharing: () -> Unit,
    onStopSharing: () -> Unit,
    onStartWatching: () -> Unit,
    onSendChat: (String) -> Unit,
    onOpenInvite: () -> Unit,
    onOpenManage: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = room.summary
    val members = orderedMembers(room.members)
    val self = members.firstOrNull { it.userId == selfId }
    val isHost = self?.role == RoomRole.HOST

    val listState = rememberLazyListState()
    // 只在消息数量真的变了时滚：否则每次 recomposition 都会把用户手动上滑的阅读位置抢回去。
    // 用 totalItemsCount-1 而不是 totalItemsCount：后者越界（合法下标是 0..total-1）。
    LaunchedEffect(chatMessages.size) {
        if (chatMessages.isNotEmpty()) {
            val lastIndex = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
            listState.animateScrollToItem(lastIndex)
        }
    }

    var confirmLeave by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize().imePadding()) {
        RoomHeader(
            summary = summary,
            memberCount = members.size,
            onCopyRoomId = onCopyRoomId,
        )

        AnimatedVisibility(
            visible = reconnecting,
            enter = expandVertically(),
            exit = shrinkVertically(),
        ) {
            ReconnectingBar()
        }

        // 房主视角的共享申请横幅：置顶且不参与滚动，避免被聊天顶走
        val pendingId = room.pendingShareRequest
        val pendingMember = pendingId?.let { id -> members.firstOrNull { it.userId == id } }
        if (isHost && pendingMember != null) {
            ShareRequestBanner(
                applicantNickname = pendingMember.nickname,
                onAccept = { onRespondShareRequest(true) },
                onDecline = { onRespondShareRequest(false) },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(RoomSectionGap),
        ) {
            item(key = "sharing") {
                SharingStatusCard(
                    sharing = summary.sharing,
                    sharerNickname = summary.sharing.sharerId
                        ?.let { id -> members.firstOrNull { it.userId == id }?.nickname },
                    requestState = shareRequestState(room = room, selfId = selfId),
                    isHost = isHost,
                    onRequestShare = onRequestShare,
                    onRespondShareRequest = onRespondShareRequest,
                    onStartSharing = onStartSharing,
                    onStopSharing = onStopSharing,
                    onWatch = onStartWatching,
                )
            }

            item(key = "members") {
                MemberGridSection(
                    members = members,
                    maxMembers = summary.maxMembers,
                    selfId = selfId,
                    isHost = isHost,
                    onOpenManage = onOpenManage,
                )
            }

            item(key = "chat-header") {
                SectionHeader(
                    titleRes = R.string.room_chat_section,
                    trailingRes = R.string.room_chat_hint,
                )
            }

            if (chatMessages.isEmpty()) {
                item(key = "chat-empty") {
                    ChatEmptyHint()
                }
            } else {
                items(chatMessages, key = { it.id }) { message ->
                    ChatMessageRow(message = message, isSelf = message.senderId == selfId)
                }
            }
        }

        ChatInputBar(onSend = onSendChat)
        RoomActionBar(
            onOpenInvite = onOpenInvite,
            onOpenManage = onOpenManage,
            onLeave = { confirmLeave = true },
            isHost = isHost,
        )
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.room_leave_confirm_title)) },
            text = { Text(stringResource(R.string.room_leave_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmLeave = false
                        onLeave()
                    }
                ) {
                    Text(
                        text = stringResource(R.string.room_action_leave),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmLeave = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

/**
 * 根据房间状态推断"我能不能申请共享"。
 *
 * 规则来自协议（docs/ROOM_PROTOCOL.md §2.1）：同一时刻只允许一个待审批申请，
 * 且已在共享时不能再申请。把这套判断放在 UI 层是刻意的——
 * 它只影响按钮形态，真正的权限校验在房主端，UI 不是安全边界。
 */
fun shareRequestState(room: RoomState, selfId: UserId?): ShareRequestUiState {
    val summary = room.summary
    val sharerId = summary.sharing.sharerId ?: room.sharerId
    val pending = room.pendingShareRequest

    return when {
        // 房主已把我设成共享者。注意这里**不看** sharing.active：
        // "已经被指定为共享者"是身份，"是否已开始推流"是运行状态，
        // 两者混在分支条件里会导致"共享中途重进房间"时按钮形态错乱。
        selfId != null && sharerId == selfId -> ShareRequestUiState.ApprovedNotStarted
        // 我在等审批
        pending != null && pending == selfId -> ShareRequestUiState.Requested
        // 别人在等审批
        pending != null -> ShareRequestUiState.WaitingOthers
        else -> ShareRequestUiState.CanRequest
    }
}

// ---------------------------------------------------------------------------
// 顶部
// ---------------------------------------------------------------------------

/**
 * 顶部标题区：房间名 + 房主 + 人数 + 房间号。
 *
 * 房间号做成可点击的复制按钮，而不是只展示：口头念 6 位短码容易错，
 * 但"点一下复制再发微信"是这个场景下最真实的动作。
 */
@Composable
private fun RoomHeader(
    summary: RoomSummary,
    memberCount: Int,
    onCopyRoomId: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = summary.name,
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MemberAvatar(avatar = summary.hostAvatar, size = AvatarSize.SMALL)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.room_waiting_host_line, summary.hostNickname),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (summary.hasPassword) {
                        Spacer(Modifier.width(8.dp))
                        Text("🔒", fontSize = 11.sp)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.room_waiting_password_room),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = stringResource(
                        R.string.room_waiting_members_count,
                        memberCount,
                        summary.maxMembers,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(4.dp))
                // 房间号 + 复制：整块可点，扩大触摸目标到 48dp 高度要求附近
                Surface(
                    onClick = onCopyRoomId,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Row(
                        modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.room_waiting_room_id, summary.roomId),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.room_waiting_copy_room_id),
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReconnectingBar() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.WifiOff,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.room_waiting_reconnecting),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(10.dp))
        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
    }
}

// ---------------------------------------------------------------------------
// 成员网格
// ---------------------------------------------------------------------------

/**
 * 成员 Emoji 网格。
 *
 * 用 FlowRow 而不是 LazyVerticalGrid：成员上限 8 人，一行 4–5 个，
 * FlowRow 能自然折行且不会引入第二个滚动容器（嵌套滚动是这一屏最大的陷阱）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemberGridSection(
    members: List<Member>,
    maxMembers: Int,
    selfId: UserId?,
    isHost: Boolean,
    onOpenManage: () -> Unit,
) {
    Column {
        SectionHeader(
            titleRes = R.string.room_waiting_members_section,
            trailingText = stringResource(R.string.room_waiting_members_count, members.size, maxMembers),
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            maxItemsInEachRow = 4,
        ) {
            for (member in members) {
                MemberGridItem(
                    member = member,
                    isSelf = member.userId == selfId,
                    onClick = onOpenManage,
                    modifier = Modifier.width(68.dp),
                )
            }
            // 空位提示：满员/未满都能一眼看出还能坐几个人（"一起看电影"的座位感）
            if (isHost && members.size < maxMembers) {
                Column(
                    modifier = Modifier.width(68.dp).padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        onClick = onOpenManage,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Box(
                            modifier = Modifier.size(AvatarSize.MEDIUM.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.PersonAdd,
                                contentDescription = stringResource(R.string.room_action_invite),
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.room_waiting_seat_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 聊天
// ---------------------------------------------------------------------------

@Composable
private fun ChatEmptyHint() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("🍿", fontSize = 18.sp)
        Spacer(Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.room_chat_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 一条聊天消息。
 *
 * 纯 Emoji 的消息放大显示（`ChatMessage.isReaction`）：观影时最常见的互动就是
 * 一个"笑死"，把它渲染成和文字一样的 14sp 是一种浪费。
 */
@Composable
private fun ChatMessageRow(message: ChatMessage, isSelf: Boolean) {
    Row(verticalAlignment = Alignment.Top) {
        MemberAvatar(avatar = message.senderAvatar, size = AvatarSize.SMALL)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = message.senderNickname,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isSelf) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isSelf) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.common_you),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                fontSize = if (message.isReaction) 20.sp else 14.sp,
            )
        }
    }
}

/**
 * 聊天输入条。
 *
 * 草稿放在 Composable 内部（`rememberSaveable`）：草稿不属于房间状态，
 * 上报给业务层只会让状态机变复杂。发送时才把最终文本交出去。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatInputBar(onSend: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    var showReactions by rememberSaveable { mutableStateOf(false) }

    val canSend = draft.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        AnimatedVisibility(visible = showReactions, enter = expandVertically(), exit = shrinkVertically()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 6.dp),
            ) {
                for (emoji in ChatMessage.QUICK_REACTIONS) {
                    Surface(
                        onClick = {
                            onSend(emoji)
                            showReactions = false
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = emoji,
                            fontSize = 18.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { showReactions = !showReactions }) {
                Icon(
                    Icons.Rounded.EmojiEmotions,
                    contentDescription = stringResource(R.string.room_chat_quick_reaction),
                    tint = if (showReactions) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = draft,
                // 与 ChatMessage.MAX_TEXT_LENGTH 对齐：本地就先挡住，避免发出去被服务端丢掉
                onValueChange = { draft = it.take(ChatMessage.MAX_TEXT_LENGTH) },
                placeholder = { Text(stringResource(R.string.room_chat_input_hint)) },
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (canSend) {
                            onSend(draft.trim())
                            draft = ""
                        }
                    }
                ),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(4.dp))
            IconButton(
                onClick = {
                    if (canSend) {
                        onSend(draft.trim())
                        draft = ""
                    }
                },
                enabled = canSend,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Send,
                    contentDescription = stringResource(R.string.room_chat_send),
                    tint = if (canSend) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 底部操作
// ---------------------------------------------------------------------------

/**
 * 底部操作条：邀请 / 管理 / 离开。
 *
 * "房间管理"整条对普通成员隐藏而不是置灰：置灰的按钮会让人以为是自己没权限做某事
 * （像被降级了），而这个房间本来就没有"管理"这个概念对成员开放。
 */
@Composable
private fun RoomActionBar(
    onOpenInvite: () -> Unit,
    onOpenManage: () -> Unit,
    onLeave: () -> Unit,
    isHost: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row {
            TextButton(onClick = onOpenInvite) {
                Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.room_action_invite))
            }
            if (isHost) {
                TextButton(onClick = onOpenManage) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.room_action_manage))
                }
            }
        }
        TextButton(onClick = onLeave) {
            Icon(
                Icons.AutoMirrored.Rounded.Logout,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.room_action_leave),
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Preview
// ---------------------------------------------------------------------------

internal fun previewRoomState(
    sharing: SharingState = SharingState(),
    pendingShareRequest: UserId? = null,
    members: List<Member> = previewMembers(),
): RoomState {
    val host = members.firstOrNull() ?: previewMembers().first()
    return RoomState(
        summary = RoomSummary(
            roomId = "7K3M9Q",
            name = "周末观影",
            hostId = host.userId,
            hostNickname = host.nickname,
            hostAvatar = host.avatar,
            memberCount = members.size,
            maxMembers = 8,
            hasPassword = true,
            sharing = sharing,
            hostAddress = "192.168.1.20",
            controlPort = 8888,
            mediaPort = 8889,
        ),
        members = members,
        sharerId = sharing.sharerId,
        pendingShareRequest = pendingShareRequest,
    )
}

private fun previewChat(): List<ChatMessage> = listOf(
    ChatMessage(
        id = "m1",
        senderId = UserId("u-host"),
        senderNickname = "安静的放映员",
        senderAvatar = "🐼",
        text = "人都到齐了就开始",
        sentAtMs = 1L,
    ),
    ChatMessage(
        id = "m2",
        senderId = UserId("u-sharer"),
        senderNickname = "阿狸",
        senderAvatar = "🦊",
        text = "我申请一下共享",
        sentAtMs = 2L,
    ),
    ChatMessage(
        id = "m3",
        senderId = UserId("u-me"),
        senderNickname = "小猫",
        senderAvatar = "🐱",
        text = "🍿",
        sentAtMs = 3L,
        isReaction = true,
    ),
)

@Preview(name = "房间等待 · 未共享", showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun RoomWaitingEmptyPreview() {
    RoomPreviewSurface {
        RoomWaitingScreen(
            room = previewRoomState(),
            chatMessages = previewChat(),
            selfId = UserId("u-me"),
            reconnecting = false,
            onCopyRoomId = {},
            onRequestShare = {},
            onRespondShareRequest = {},
            onStartSharing = {},
            onStopSharing = {},
            onStartWatching = {},
            onSendChat = {},
            onOpenInvite = {},
            onOpenManage = {},
            onLeave = {},
        )
    }
}

@Preview(name = "房间等待 · 共享中（房主视角）", showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun RoomWaitingSharingPreview() {
    RoomPreviewSurface {
        RoomWaitingScreen(
            room = previewRoomState(
                sharing = SharingState(
                    active = true,
                    sharerId = UserId("u-sharer"),
                    captureWidth = 1280,
                    captureHeight = 720,
                    captureFps = 30,
                    codecMime = "video/avc",
                    bitrateBps = 3_500_000,
                    hasAudio = true,
                    audioSampleRate = 44_100,
                    audioChannels = 2,
                ),
                pendingShareRequest = null,
            ),
            chatMessages = previewChat(),
            selfId = UserId("u-host"),
            reconnecting = false,
            onCopyRoomId = {},
            onRequestShare = {},
            onRespondShareRequest = {},
            onStartSharing = {},
            onStopSharing = {},
            onStartWatching = {},
            onSendChat = {},
            onOpenInvite = {},
            onOpenManage = {},
            onLeave = {},
        )
    }
}

@Preview(name = "房间等待 · 房主收到共享申请", showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun RoomWaitingPendingPreview() {
    RoomPreviewSurface {
        RoomWaitingScreen(
            room = previewRoomState(pendingShareRequest = UserId("u-sharer")),
            chatMessages = emptyList(),
            selfId = UserId("u-host"),
            reconnecting = true,
            onCopyRoomId = {},
            onRequestShare = {},
            onRespondShareRequest = {},
            onStartSharing = {},
            onStopSharing = {},
            onStartWatching = {},
            onSendChat = {},
            onOpenInvite = {},
            onOpenManage = {},
            onLeave = {},
        )
    }
}
