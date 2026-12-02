package com.jzh.locoview.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.automirrored.rounded.StopScreenShare
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WavingHand
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.ui.RoomUiState
import com.jzh.locoview.ui.components.Avatar
import com.jzh.locoview.ui.components.CircleIconButton
import com.jzh.locoview.ui.components.CountBadge
import com.jzh.locoview.ui.components.LcCard
import com.jzh.locoview.ui.components.LcDivider
import com.jzh.locoview.ui.components.LiveBadge
import com.jzh.locoview.ui.components.MutedText
import com.jzh.locoview.ui.components.PrimaryAction
import com.jzh.locoview.ui.components.SecondaryAction
import com.jzh.locoview.ui.components.StatusDot
import com.jzh.locoview.ui.components.TagChip
import com.jzh.locoview.ui.theme.LcPalette
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomScreen(
    state: RoomUiState,
    selfId: String?,
    onLeave: () -> Unit,
    onInvite: () -> Unit,
    onStartShare: () -> Unit,
    onStartTestShare: () -> Unit,
    onStopShare: () -> Unit,
    onRequestShare: () -> Unit,
    onRespondShare: (String, Boolean) -> Unit,
    onEnterWatch: () -> Unit,
    onSendChat: (String) -> Unit,
    onKick: (String) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onCloseRoom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val room = state.room ?: run {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            MutedText("房间已关闭")
        }
        return
    }
    val members = room.members
    val selfMember = members.firstOrNull { it.userId.value == selfId }
    val isHost = selfMember?.role == RoomRole.HOST
    val isSharer = room.sharerId?.value == selfId
    val sharing = room.summary.sharing
    val active = sharing.active
    val pending = room.pendingShareRequest
    val applicant = pending?.let { id -> members.firstOrNull { it.userId == id } }

    var showLeaveDialog by remember { mutableStateOf(false) }
    var memberSheet by remember { mutableStateOf<Member?>(null) }

    BackHandler { showLeaveDialog = true }

    val listState = rememberLazyListState()
    LaunchedEffect(state.chat.size) {
        if (state.chat.isNotEmpty()) {
            listState.animateScrollToItem(listState.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1)
        }
    }

    Column(modifier.fillMaxSize().statusBarsPadding().imePadding().navigationBarsPadding()) {
        RoomTopBar(
            roomName = room.summary.name,
            memberCount = members.size,
            maxMembers = room.summary.maxMembers,
            onBack = { showLeaveDialog = true },
            onInvite = onInvite,
            onDiagnostics = onOpenDiagnostics,
        )

        if (state.reconnecting) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.tertiaryContainer)
                    .padding(horizontal = 20.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(color = MaterialTheme.colorScheme.tertiary, pulse = true)
                Spacer(Modifier.width(8.dp))
                Text(
                    "连接中断，正在重连…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }

        if (!state.shareWarning.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(top = 1.dp).size(17.dp),
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    state.shareWarning,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item("stage") {
                StagePanel(
                    state = state,
                    isHost = isHost,
                    isSharer = isSharer,
                    memberCount = members.size,
                    onStartShare = onStartShare,
                    onStartTestShare = onStartTestShare,
                    onStopShare = onStopShare,
                    onRequestShare = onRequestShare,
                    onEnterWatch = onEnterWatch,
                    onInvite = onInvite,
                )
            }

            if (isHost && applicant != null && !isSharer) {
                item("request") {
                    ShareRequestCard(
                        applicant = applicant,
                        onAccept = { onRespondShare(applicant.userId.value, true) },
                        onReject = { onRespondShare(applicant.userId.value, false) },
                    )
                }
            } else if (pending?.value == selfId && !isSharer) {
                item("request-self") {
                    LcCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.WavingHand,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("已申请共享屏幕", style = MaterialTheme.typography.titleSmall)
                                MutedText("等房主同意后，系统会弹出投屏确认。")
                            }
                        }
                    }
                }
            }

            item("members") {
                MembersSection(
                    members = members,
                    selfId = selfId,
                    sharerId = room.sharerId?.value,
                    onMemberClick = { memberSheet = it },
                )
            }

            item("chat-title") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "影厅留言",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.chat.isNotEmpty()) {
                        TagChip(text = "${state.chat.size} 条")
                    }
                }
            }

            if (state.chat.isEmpty()) {
                item("chat-empty") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "还没有人发言",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "说点什么，让等待开场没那么无聊。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        )
                    }
                }
                item("tips") {
                    RoomTips(active = active, isSharer = isSharer)
                }
            } else {
                items(state.chat.takeLast(60), key = { it.id }) { message ->
                    ChatMessageRow(message = message, isSelf = message.senderId.value == selfId)
                }
            }
        }

        ChatComposer(onSend = onSendChat)
    }

    if (showLeaveDialog) {
        LeaveRoomDialog(
            isHost = isHost,
            onDismiss = { showLeaveDialog = false },
            onLeave = {
                showLeaveDialog = false
                onLeave()
            },
            onCloseRoom = {
                showLeaveDialog = false
                onCloseRoom()
            },
        )
    }

    memberSheet?.let { member ->
        MemberSheet(
            member = member,
            isSelf = member.userId.value == selfId,
            canKick = isHost && member.userId.value != selfId,
            onDismiss = { memberSheet = null },
            onKick = {
                memberSheet = null
                onKick(member.userId.value)
            },
        )
    }

}

@Composable
private fun RoomTopBar(
    roomName: String,
    memberCount: Int,
    maxMembers: Int,
    onBack: () -> Unit,
    onInvite: () -> Unit,
    onDiagnostics: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircleIconButton(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "离开房间",
            onClick = onBack,
            background = Color.Transparent,
        )
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = roomName,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$memberCount/$maxMembers 人在座 · 局域网直连",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        CircleIconButton(
            icon = Icons.Rounded.BugReport,
            contentDescription = "诊断",
            onClick = onDiagnostics,
            background = Color.Transparent,
        )
        CircleIconButton(
            icon = Icons.Rounded.PersonAdd,
            contentDescription = "邀请成员",
            onClick = onInvite,
        )
    }
}

@Composable
private fun StagePanel(
    state: RoomUiState,
    isHost: Boolean,
    isSharer: Boolean,
    memberCount: Int,
    onStartShare: () -> Unit,
    onStartTestShare: () -> Unit,
    onStopShare: () -> Unit,
    onRequestShare: () -> Unit,
    onEnterWatch: () -> Unit,
    onInvite: () -> Unit,
) {
    val sharing = state.room?.summary?.sharing
    val active = sharing?.active == true
    val sharer = sharing?.sharerId?.let { id ->
        state.room.members.firstOrNull { it.userId == id }
    }
    val designated = state.room?.sharerId?.let { id ->
        state.room.members.firstOrNull { it.userId == id }
    }

    var elapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(active, state.shareStartedAtMs) {
        while (active) {
            elapsedMs = if (state.shareStartedAtMs > 0) {
                android.os.SystemClock.elapsedRealtime() - state.shareStartedAtMs
            } else 0L
            delay(1_000)
        }
    }

    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(LcPalette.InkRaised, LcPalette.Ink),
                )
            ),
    ) {
        if (!active) {
            StageArtwork(
                active = false,
                modifier = Modifier.matchParentSize(),
            )
        }
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (active) LiveBadge() else TagChip(text = "等待开场", selected = false)
                Spacer(Modifier.width(8.dp))
                if (active) {
                    Text(
                        text = sharing.qualityLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = LcPalette.OnInkMuted,
                    )
                    if (elapsedMs > 0) {
                        Text(
                            text = " · ${formatElapsed(elapsedMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = LcPalette.OnInkMuted,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (active) {
                    Text(
                        text = "$memberCount 人在座",
                        style = MaterialTheme.typography.labelSmall,
                        color = LcPalette.OnInkMuted,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            if (active) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(
                        emoji = sharer?.avatar ?: "🎬",
                        seed = sharing.sharerId?.value ?: "sharer",
                        size = 46.dp,
                        ring = true,
                        ringColor = LcPalette.Amber,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (isSharer) "你正在共享屏幕" else "${sharer?.nickname ?: "有人"} 正在共享",
                            fontFamily = FontFamily.Serif,
                            fontSize = 22.sp,
                            lineHeight = 27.sp,
                            fontWeight = FontWeight.Medium,
                            color = LcPalette.OnInk,
                        )
                        Text(
                            text = if (isSharer) "切到其他应用播放视频，共享会继续。"
                            else "点击进入，和全场同步观看。",
                            style = MaterialTheme.typography.bodySmall,
                            color = LcPalette.OnInkMuted,
                        )
                    }
                }

                val info = state.shareInfo
                Spacer(Modifier.height(14.dp))
                if (isSharer && info != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StageStat("${info.width}×${info.height}", Modifier.weight(1f))
                        StageStat("${info.fps} FPS", Modifier.weight(1f))
                        StageStat(codecLabel(info.videoMime), Modifier.weight(1f))
                        StageStat(
                            if (info.audioEnabled) "有声音" else "静音",
                            Modifier.weight(1f),
                        )
                    }
                } else if (!isSharer) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StageStat("${sharing.captureWidth}×${sharing.captureHeight}", Modifier.weight(1f))
                        StageStat("${sharing.captureFps} FPS", Modifier.weight(1f))
                        StageStat(codecLabel(sharing.codecMime), Modifier.weight(1f))
                        StageStat(if (sharing.hasAudio) "有声音" else "静音", Modifier.weight(1f))
                    }
                }

                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (isSharer) {
                        PrimaryAction(
                            text = "停止共享",
                            icon = Icons.AutoMirrored.Rounded.StopScreenShare,
                            onClick = onStopShare,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        PrimaryAction(
                            text = "进入观看",
                            icon = Icons.Rounded.Visibility,
                            onClick = onEnterWatch,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                Text(
                    text = "今晚的幕布\n还没亮起来",
                    fontFamily = FontFamily.Serif,
                    fontSize = 26.sp,
                    lineHeight = 33.sp,
                    fontWeight = FontWeight.Medium,
                    color = LcPalette.OnInk,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = when {
                        isSharer -> "房主已经把幕布交给你，准备好后开始投屏。"
                        designated != null -> "${designated.nickname} 已获准共享，正在等对方开始投屏。"
                        isHost -> "你可以直接开始共享屏幕；其他人也可以申请，由你批准。"
                        else -> "等房主开始共享，或者申请由你来放点什么。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = LcPalette.OnInkMuted,
                    modifier = Modifier.fillMaxWidth(0.86f),
                )
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (isSharer || isHost) {
                        PrimaryAction(
                            text = "开始共享屏幕",
                            icon = Icons.AutoMirrored.Rounded.ScreenShare,
                            onClick = onStartShare,
                            modifier = Modifier.weight(1f),
                        )
                    } else if (designated == null) {
                        PrimaryAction(
                            text = "申请共享",
                            icon = Icons.AutoMirrored.Rounded.ScreenShare,
                            onClick = onRequestShare,
                            modifier = Modifier.weight(1f),
                        )
                        SecondaryAction(
                            text = "邀请朋友",
                            icon = Icons.Rounded.Link,
                            onClick = onInvite,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        SecondaryAction(
                            text = "邀请朋友",
                            icon = Icons.Rounded.Link,
                            onClick = onInvite,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (isSharer || isHost) {
                    Spacer(Modifier.height(10.dp))
                    // 诊断入口：不采集屏幕，画面/声音由本机合成，用来区分
                    // 「采集问题」与「编码/传输/解码问题」。
                    SecondaryAction(
                        text = "用测试图样共享（诊断）",
                        icon = Icons.Rounded.BugReport,
                        onClick = onStartTestShare,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun StageStat(label: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .padding(horizontal = 6.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = LcPalette.OnInkMuted,
            maxLines = 1,
        )
    }
}

/** 幕布里的微光：共享时呼吸，空闲时静止。 */
@Composable
private fun StageArtwork(active: Boolean, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val screenW = size.width * 0.42f
        val screenH = size.height * 0.56f
        val left = size.width - screenW - size.width * 0.06f
        val top = size.height * 0.16f
        val alpha = if (active) 0.16f else 0.07f
        drawRoundRect(
            color = LcPalette.Amber.copy(alpha = alpha),
            topLeft = androidx.compose.ui.geometry.Offset(left, top),
            size = androidx.compose.ui.geometry.Size(screenW, screenH),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
        )
        drawRoundRect(
            color = LcPalette.Amber.copy(alpha = if (active) 0.55f else 0.22f),
            topLeft = androidx.compose.ui.geometry.Offset(left, top),
            size = androidx.compose.ui.geometry.Size(screenW, screenH),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()),
        )
        drawLine(
            color = LcPalette.Amber.copy(alpha = if (active) 0.14f else 0.06f),
            start = androidx.compose.ui.geometry.Offset(0f, size.height * 0.92f),
            end = androidx.compose.ui.geometry.Offset(left + screenW * 0.4f, top + screenH * 0.55f),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

@Composable
private fun ShareRequestCard(
    applicant: Member,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    LcCard(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(emoji = applicant.avatar, seed = applicant.userId.value, size = 38.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "${applicant.nickname} 想共享屏幕",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        "同意后会通知对方发起系统投屏。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryAction(
                    text = "同意",
                    icon = Icons.Rounded.Check,
                    onClick = onAccept,
                    modifier = Modifier.weight(1f),
                )
                SecondaryAction(
                    text = "拒绝",
                    onClick = onReject,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun MembersSection(
    members: List<Member>,
    selfId: String?,
    sharerId: String?,
    onMemberClick: (Member) -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "在座",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            CountBadge("${members.size} 人")
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(members, key = { it.userId.value }) { member ->
                MemberSeat(
                    member = member,
                    isSelf = member.userId.value == selfId,
                    isSharer = member.userId.value == sharerId,
                    onClick = { onMemberClick(member) },
                )
            }
        }
    }
}

@Composable
private fun MemberSeat(
    member: Member,
    isSelf: Boolean,
    isSharer: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Avatar(
            emoji = member.avatar,
            seed = member.userId.value,
            size = 48.dp,
            ring = isSelf || isSharer,
            ringColor = if (isSharer) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
            showHostBadge = member.role == RoomRole.HOST,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = if (isSelf) "你" else member.nickname,
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelf) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = when {
                member.role == RoomRole.HOST && isSharer -> "房主 · 共享"
                member.role == RoomRole.HOST -> "房主"
                isSharer -> "共享者"
                else -> "观众"
            },
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            maxLines = 1,
        )
    }
}

@Composable
private fun RoomTips(active: Boolean, isSharer: Boolean) {
    LcCard(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.7f)) {
        Column(Modifier.padding(18.dp)) {
            Text(
                text = if (active) "放映小贴士" else "等开场的时候",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            TipLine(if (active && isSharer) "切到视频应用播放，共享不会中断。" else "共享开始后，画面会出现在这块幕布上。")
            TipLine("观看者可以在「直播 / 弹幕 / 纯净」之间切换。")
            TipLine("房间只走局域网，不经过任何云端服务器。")
        }
    }
}

@Composable
private fun TipLine(text: String) {
    Row(
        modifier = Modifier.padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(5.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
        )
        Spacer(Modifier.width(9.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ChatMessageRow(message: ChatMessage, isSelf: Boolean) {
    if (isSelf) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 13.dp, vertical = 9.dp),
            ) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    } else {
        Row(verticalAlignment = Alignment.Top) {
            Avatar(emoji = message.senderAvatar, seed = message.senderId.value, size = 30.dp)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = message.senderNickname,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(3.dp))
                Box(
                    modifier = Modifier
                        .widthIn(max = 300.dp)
                        .clip(RoundedCornerShape(4.dp, 16.dp, 16.dp, 16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 13.dp, vertical = 9.dp),
                ) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatComposer(onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    var showReactions by remember { mutableStateOf(false) }
    val hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .drawBehind {
                drawLine(
                    color = hairline,
                    start = Offset(0f, 0.5.dp.toPx()),
                    end = Offset(size.width, 0.5.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                )
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (showReactions) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ChatMessage.QUICK_REACTIONS) { emoji ->
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable {
                                onSend(emoji)
                                showReactions = false
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emoji, fontSize = 19.sp)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(verticalAlignment = Alignment.Bottom) {
            CircleIconButton(
                icon = Icons.Rounded.WavingHand,
                contentDescription = "快捷表情",
                onClick = { showReactions = !showReactions },
                tint = if (showReactions) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                background = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= ChatMessage.MAX_TEXT_LENGTH) text = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("说点什么…") },
                maxLines = 4,
                shape = RoundedCornerShape(22.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    if (text.isNotBlank()) {
                        onSend(text)
                        text = ""
                    }
                }),
            )
            Spacer(Modifier.width(8.dp))
            val canSend = text.isNotBlank()
            val sendBg by animateColorAsState(
                if (canSend) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceContainerHigh,
                label = "sendBg",
            )
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(sendBg)
                    .clickable(enabled = canSend) {
                        onSend(text)
                        text = ""
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "发送",
                    tint = if (canSend) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
private fun LeaveRoomDialog(
    isHost: Boolean,
    onDismiss: () -> Unit,
    onLeave: () -> Unit,
    onCloseRoom: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(if (isHost) "要结束这场放映吗？" else "离开房间？") },
        text = {
            Text(
                if (isHost) "你是房主，离开后房间会关闭，所有人都会回到首页。"
                else "离开后可以随时重新加入，聊天记录不会保留。",
            )
        },
        confirmButton = {
            TextButton(onClick = if (isHost) onCloseRoom else onLeave) {
                Text(if (isHost) "关闭房间" else "离开")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("再坐一会儿") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemberSheet(
    member: Member,
    isSelf: Boolean,
    canKick: Boolean,
    onDismiss: () -> Unit,
    onKick: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Avatar(
                emoji = member.avatar,
                seed = member.userId.value,
                size = 74.dp,
                ring = true,
                showHostBadge = member.role == RoomRole.HOST,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = member.nickname + if (isSelf) "（你）" else "",
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(4.dp))
            TagChip(
                text = when (member.role) {
                    RoomRole.HOST -> "房主"
                    RoomRole.SHARER -> "正在共享"
                    RoomRole.MEMBER -> "观众"
                },
                selected = true,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "身份只在本机生成，换一台设备就是另一个人。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (canKick) {
                Spacer(Modifier.height(22.dp))
                LcDivider()
                Spacer(Modifier.height(16.dp))
                TextButton(onClick = onKick) {
                    Text("移出房间", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

private fun formatElapsed(ms: Long): String {
    val total = ms / 1000
    val m = total / 60
    val s = total % 60
    return "%02d:%02d".format(m, s)
}

private fun codecLabel(mime: String): String = when {
    mime.contains("hevc", ignoreCase = true) -> "H.265"
    mime.contains("avc", ignoreCase = true) -> "H.264"
    mime.isBlank() -> "编码中"
    else -> mime.substringAfterLast('/').uppercase()
}
