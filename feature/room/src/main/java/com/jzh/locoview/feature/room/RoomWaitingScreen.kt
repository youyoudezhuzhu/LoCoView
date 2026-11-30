package com.jzh.locoview.feature.room

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.design.LcMotion
import com.jzh.locoview.core.design.LcPageBackground
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.LcSurface
import com.jzh.locoview.core.design.onSurfaceFaintCompat
import com.jzh.locoview.core.design.onSurfaceGhostCompat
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
 * ## 这一屏要回答三个问题，所以布局按这个顺序自上而下
 *
 * 1. **我在哪个房间、谁是房主、还有谁来** → 顶部信息条 + 成员网格；
 * 2. **现在能不能看** → 共享状态卡（未共享时是引导卡，不是空白播放器）；
 * 3. **大家在说什么、我能做什么** → 聊天区 + 底部操作栏。
 *
 * ## 为什么整屏只用一个 LazyColumn
 *
 * 成员网格 + 共享卡 + 聊天列表如果各自滚动，会变成三层嵌套滚动，
 * 手指下去不知道滚谁；一个列表让"房间内容"是一条连续的幕布。
 * 聊天消息放到列表末尾，新消息出现时自动滚到底。
 *
 * ## 视觉上的"电影院"而非"工具软件"
 *
 * - 没有 AppBar、没有分割线、没有分页 Tab；
 * - 顶部只留房间名（唯一的大字）+ 一行等宽的房间号 + 人数；
 * - 强调色只出现在**一个**地方：底部"开始观看"主按钮（或未共享时的"申请共享"）；
 * - 区块之间靠 24dp 留白 + 面色阶梯分开，不靠线条。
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

    LcPageBackground(modifier = modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            RoomHeader(
                summary = summary,
                memberCount = members.size,
                onCopyRoomId = onCopyRoomId,
                onLeave = { confirmLeave = true },
            )

            AnimatedVisibility(
                visible = reconnecting,
                enter = expandVertically(tween(LcMotion.STANDARD_MS)) + fadeIn(tween(LcMotion.QUICK_MS)),
                exit = shrinkVertically(tween(LcMotion.STANDARD_MS)) + fadeOut(tween(LcMotion.QUICK_MS)),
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
                    modifier = Modifier.padding(horizontal = LcSpace.pageH, vertical = LcSpace.sm),
                )
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = LcSpace.pageH,
                    end = LcSpace.pageH,
                    top = LcSpace.md,
                    bottom = LcSpace.lg,
                ),
                verticalArrangement = Arrangement.spacedBy(LcSpace.sectionGap),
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
                sharingActive = summary.sharing.active,
                onStartWatching = onStartWatching,
            )
        }
    }

    if (confirmLeave) {
        RoomDialog(
            onDismissRequest = { confirmLeave = false },
            title = stringResource(R.string.room_leave_confirm_title),
            message = stringResource(R.string.room_leave_confirm_body),
            confirmText = stringResource(R.string.room_action_leave),
            confirmDanger = true,
            onConfirm = {
                confirmLeave = false
                onLeave()
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { confirmLeave = false },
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
 * 顶部信息条：房间名（唯一大字）+ 等宽房间号（可点击复制）+ 人数 + 离开。
 *
 * 房间号做成可点击的复制入口，而不是只展示：口头念 6 位短码容易错，
 * 但"点一下复制再发微信"是这个场景下最真实的动作。用等宽字体是因为
 * 短码里 0/O、1/l 必须在字形上分得开。
 *
 * 不做 AppBar、不画分割线：房间名下面直接就是内容，顶部到内容的距离
 * 只有 [LcSpace.md]，因为这一屏的主角是成员和共享状态，不是标题。
 */
@Composable
private fun RoomHeader(
    summary: RoomSummary,
    memberCount: Int,
    onCopyRoomId: () -> Unit,
    onLeave: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = LcSpace.pageH, end = LcSpace.sm, top = LcSpace.xl, bottom = LcSpace.xs),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = summary.name,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(LcSpace.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 房间号 pill：整块可点，点击即复制
                Row(
                    modifier = Modifier
                        .clip(LcShape.pill)
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable(onClick = onCopyRoomId)
                        .padding(
                            start = LcSpace.md,
                            end = LcSpace.sm,
                            top = LcSpace.xs,
                            bottom = LcSpace.xs,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoText(
                        text = summary.roomId,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        letterSpacing = 1.5.sp,
                    )
                    Spacer(Modifier.width(LcSpace.xs))
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = stringResource(R.string.room_waiting_copy_room_id),
                        modifier = Modifier.size(RoomSize.iconXs),
                        tint = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                    )
                }
                Spacer(Modifier.width(LcSpace.sm))
                MemberCountPill(count = memberCount, max = summary.maxMembers)
                if (summary.hasPassword) {
                    Spacer(Modifier.width(LcSpace.sm))
                    Text(text = "🔒", fontSize = 11.sp)
                }
            }
        }
        RoomCircleButton(
            icon = Icons.AutoMirrored.Rounded.Logout,
            contentDescription = stringResource(R.string.room_action_leave),
            onClick = onLeave,
            tint = MaterialTheme.colorScheme.onSurfaceFaintCompat,
        )
    }
}

/** 人数 pill："3/8"。做成 pill 而不是一行文字，是为了和房间号视觉同权重。 */
@Composable
private fun MemberCountPill(count: Int, max: Int) {
    Row(
        modifier = Modifier
            .clip(LcShape.pill)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = LcSpace.md, vertical = LcSpace.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.room_waiting_members_count, count, max),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
        )
    }
}

/** 重连提示：一条安静的横幅，**不用红色**——网络抖一下不是错误。 */
@Composable
private fun ReconnectingBar() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LcSpace.pageH, vertical = LcSpace.xs)
            .clip(LcShape.radiusMd)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = LcSpace.md, vertical = LcSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Wifi,
            contentDescription = null,
            modifier = Modifier.size(RoomSize.iconXs),
            tint = MaterialTheme.colorScheme.onSurfaceFaintCompat,
        )
        Spacer(Modifier.width(LcSpace.sm))
        Text(
            text = stringResource(R.string.room_waiting_reconnecting),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// 成员网格
// ---------------------------------------------------------------------------

/**
 * 成员 Emoji 网格。
 *
 * 用 FlowRow 而不是 LazyVerticalGrid：成员上限 8 人，一行 4 个，
 * FlowRow 能自然折行且不会引入第二个滚动容器（嵌套滚动是这一屏最大的陷阱）。
 *
 * 满员时**不显示空位**，未满时显示一个空位占坑（不是显示 8 个空圈）：
 * 8 个空圈会把"已经来了 3 个人"的信息淹掉。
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
            trailingText = stringResource(
                R.string.room_waiting_members_count,
                members.size,
                maxMembers,
            ),
        )
        Spacer(Modifier.height(LcSpace.md))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(LcSpace.md),
            verticalArrangement = Arrangement.spacedBy(LcSpace.sm),
            maxItemsInEachRow = 4,
        ) {
            for (member in members) {
                MemberGridItem(
                    member = member,
                    isSelf = member.userId == selfId,
                    onClick = onOpenManage,
                    modifier = Modifier.width(RoomSize.gridCell),
                )
            }
            // 空位提示：一眼看出还能坐几个人（"一起看电影"的座位感）
            if (members.size < maxMembers) {
                EmptySeatItem(
                    onClick = onOpenManage,
                    modifier = Modifier.width(RoomSize.gridCell),
                )
            }
        }
        if (isHost) {
            Spacer(Modifier.height(LcSpace.sm))
            Text(
                text = stringResource(R.string.room_waiting_members_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceGhostCompat,
            )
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
            .clip(LcShape.radiusMd)
            .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f))
            .padding(horizontal = LcSpace.md, vertical = LcSpace.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("🍿", fontSize = 18.sp)
        Spacer(Modifier.width(LcSpace.md))
        Text(
            text = stringResource(R.string.room_chat_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 一条聊天消息：气泡。
 *
 * 三条规则：
 * 1. **别人的**消息左对齐、头像在外侧、底色用 `surfaceContainerHigh`（比页面亮一档）；
 * 2. **自己的**消息右对齐、不显示头像、底色用 `primaryContainer`（强调容器色）——
 *    这是"哪个是我说的"最快的一眼判断，而且只占聊天区的少数面积，
 *    不会破坏"强调色 ≤ 5%"的约束；
 * 3. 气泡圆角统一走 [LcShape.bubble]，最大宽度 78%，否则长消息会顶满整屏。
 *
 * 纯 Emoji 的消息放大显示（`ChatMessage.isReaction`）：观影时最常见的互动就是
 * 一个"笑死"，把它渲染成和文字一样的字号是一种浪费。
 */
@Composable
private fun ChatMessageRow(message: ChatMessage, isSelf: Boolean) {
    val rowArrangement = if (isSelf) Alignment.End else Alignment.Start
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = rowArrangement,
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = if (isSelf) Arrangement.End else Arrangement.Start,
        ) {
            if (!isSelf) {
                MemberAvatar(avatar = message.senderAvatar, size = AvatarSize.SMALL)
                Spacer(Modifier.width(LcSpace.sm))
            }
            Column(
                horizontalAlignment = rowArrangement,
                modifier = Modifier.widthIn(max = RoomSize.bubbleMax),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = message.senderNickname,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isSelf) {
                        Spacer(Modifier.width(LcSpace.xs))
                        Text(
                            text = stringResource(R.string.common_you),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceGhostCompat,
                        )
                    }
                }
                Spacer(Modifier.height(LcSpace.xs))
                Box(
                    modifier = Modifier
                        .clip(LcShape.bubble)
                        .background(
                            if (isSelf) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                        )
                        .padding(horizontal = LcSpace.md, vertical = LcSpace.sm),
                ) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = if (message.isReaction) 22.sp else 14.sp,
                        lineHeight = if (message.isReaction) 28.sp else 21.sp,
                        color = if (isSelf) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        }
    }
}

/**
 * 聊天输入条。
 *
 * 草稿放在 Composable 内部（`rememberSaveable`）：草稿不属于房间状态，
 * 上报给业务层只会让状态机变复杂。发送时才把最终文本交出去。
 *
 * 输入条是**浮起**的（`LcSurface.chrome` 胶囊），不是一个贴底的横条：
 * 它下面还有操作栏，两块如果都贴底会糊成一个"工具箱"。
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
            .padding(horizontal = LcSpace.pageH),
    ) {
        AnimatedVisibility(
            visible = showReactions,
            enter = expandVertically(tween(LcMotion.STANDARD_MS)) + fadeIn(tween(LcMotion.QUICK_MS)),
            exit = shrinkVertically(tween(LcMotion.STANDARD_MS)) + fadeOut(tween(LcMotion.QUICK_MS)),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
                verticalArrangement = Arrangement.spacedBy(LcSpace.sm),
                modifier = Modifier.padding(bottom = LcSpace.sm),
            ) {
                for (emoji in ChatMessage.QUICK_REACTIONS) {
                    Box(
                        modifier = Modifier
                            .clip(LcShape.pill)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable {
                                onSend(emoji)
                                showReactions = false
                            }
                            .padding(horizontal = LcSpace.md, vertical = LcSpace.sm),
                    ) {
                        Text(text = emoji, fontSize = 18.sp)
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RoomCircleButton(
                icon = Icons.Rounded.EmojiEmotions,
                contentDescription = stringResource(R.string.room_chat_quick_reaction),
                onClick = { showReactions = !showReactions },
                tint = if (showReactions) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceFaintCompat
                },
            )
            Spacer(Modifier.width(LcSpace.sm))
            LcSurface.chrome(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.padding(
                        start = LcSpace.cardPad,
                        end = LcSpace.sm,
                        top = LcSpace.sm,
                        bottom = LcSpace.sm,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        if (draft.isEmpty()) {
                            Text(
                                text = stringResource(R.string.room_chat_input_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceGhostCompat,
                            )
                        }
                        BasicTextField(
                            value = draft,
                            // 与 ChatMessage.MAX_TEXT_LENGTH 对齐：本地就先挡住，避免发出去被服务端丢掉
                            onValueChange = { draft = it.take(ChatMessage.MAX_TEXT_LENGTH) },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(
                                MaterialTheme.colorScheme.primary
                            ),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (canSend) {
                                        onSend(draft.trim())
                                        draft = ""
                                    }
                                }
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (canSend) {
                        Spacer(Modifier.width(LcSpace.sm))
                        Box(
                            modifier = Modifier
                                .size(RoomSize.touch - LcSpace.md)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .clickable {
                                    onSend(draft.trim())
                                    draft = ""
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = stringResource(R.string.room_chat_send),
                                modifier = Modifier.size(RoomSize.iconSm),
                                tint = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 底部操作
// ---------------------------------------------------------------------------

/**
 * 底部操作栏：主操作（开始观看）+ 图标操作（邀请 / 管理 / 离开）。
 *
 * ## 为什么把"开始观看"搬到底栏
 *
 * 共享中时，"开始观看"是整个房间里唯一真正想做的事，它应该永远在拇指下，
 * 而不是藏在需要滚动才能看到的共享卡里。共享卡里也保留一份（那里是
 * "我刚看到共享开始了"的上下文），但底栏这份才是主入口。
 *
 * ## 未共享时底栏没有主操作
 *
 * 这时主操作是引导卡里的"申请共享"，底栏只放图标——两个实心按钮同时
 * 出现在屏幕上会让人不知道按哪个。
 *
 * "房间管理"整条对普通成员隐藏而不是置灰：置灰的按钮会让人以为
 * 是自己没权限做某事（像被降级了），而这个房间本来就没有"管理"这个概念对成员开放。
 */
@Composable
private fun RoomActionBar(
    onOpenInvite: () -> Unit,
    onOpenManage: () -> Unit,
    onLeave: () -> Unit,
    isHost: Boolean,
    sharingActive: Boolean,
    onStartWatching: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = LcSpace.pageH, vertical = LcSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
    ) {
        RoomCircleButton(
            icon = Icons.Rounded.PersonAdd,
            contentDescription = stringResource(R.string.room_action_invite),
            onClick = onOpenInvite,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (isHost) {
            RoomCircleButton(
                icon = Icons.Rounded.Settings,
                contentDescription = stringResource(R.string.room_action_manage),
                onClick = onOpenManage,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.weight(1f))
        if (sharingActive) {
            RoomPrimaryPill(
                text = stringResource(R.string.sharing_active_watch),
                onClick = onStartWatching,
            )
        }
        RoomCircleButton(
            icon = Icons.AutoMirrored.Rounded.Logout,
            contentDescription = stringResource(R.string.room_action_leave),
            onClick = onLeave,
            tint = MaterialTheme.colorScheme.onSurfaceGhostCompat,
        )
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

@Preview(name = "房间等待 · 未共享", showBackground = true, widthDp = 400, heightDp = 900)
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

@Preview(name = "房间等待 · 共享中（房主视角）", showBackground = true, widthDp = 400, heightDp = 900)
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

@Preview(name = "房间等待 · 房主收到共享申请", showBackground = true, widthDp = 400, heightDp = 900)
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

@Preview(name = "房间等待 · 已批准待推流", showBackground = true, widthDp = 400, heightDp = 900)
@Composable
private fun RoomWaitingApprovedPreview() {
    RoomPreviewSurface {
        RoomWaitingScreen(
            room = previewRoomState().let { it.copy(sharerId = UserId("u-me")) },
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
