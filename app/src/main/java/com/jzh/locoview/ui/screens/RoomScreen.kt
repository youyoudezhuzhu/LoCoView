package com.jzh.locoview.ui.screens

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WavingHand
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.ui.AppPreferences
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
    prefs: AppPreferences = AppPreferences(),
    selfId: String?,
    metricsProvider: () -> SyncMetrics? = { null },
    onLeave: () -> Unit,
    onInvite: () -> Unit,
    onStartShare: () -> Unit,
    onStopShare: () -> Unit,
    onRequestShare: () -> Unit,
    onRespondShare: (String, Boolean) -> Unit,
    onEnterWatch: () -> Unit,
    onAttachSurface: (android.view.Surface?) -> Unit = {},
    onDetachSurface: (android.view.Surface) -> Unit = { onAttachSurface(null) },
    onSetMuted: (Boolean) -> Unit = {},
    onSetDisplayMode: (MessageDisplayMode) -> Unit = {},
    onRequestQuality: ((com.jzh.locoview.media.encoder.VideoEncoderConfig.Quality) -> Unit)? = null,
    onEnterPip: (() -> Unit)? = null,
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

        // B 站式体验：当其他人在共享时，点进房间即在上方半屏实时播放，下方直接是成员与影厅留言。
        val inlineWatching = active && !isSharer
        if (inlineWatching) {
            InlineVideoPlayer(
                state = state,
                prefs = prefs,
                metricsProvider = metricsProvider,
                onAttachSurface = onAttachSurface,
                onDetachSurface = onDetachSurface,
                onSetDisplayMode = onSetDisplayMode,
                onRequestQuality = onRequestQuality,
                onFullscreen = onEnterWatch,
                onEnterPip = onEnterPip,
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!inlineWatching) {
                item("stage") {
                    StagePanel(
                        state = state,
                        isHost = isHost,
                        isSharer = isSharer,
                        memberCount = members.size,
                        onStartShare = onStartShare,
                        onStopShare = onStopShare,
                        onRequestShare = onRequestShare,
                        onEnterWatch = onEnterWatch,
                        onInvite = onInvite,
                    )
                }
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

/**
 * 房间页顶部固定的 16:9 实时内嵌播放器（B 站式竖屏半屏观看）。
 *
 * 点击画面显隐控制层，点击全屏按钮无缝切换至横屏全屏 [PlayerScreen]，
 * 支持直播浮层 / 弹幕 / 纯净模式与一键进入画中画（PiP）。
 */
@Composable
private fun InlineVideoPlayer(
    state: RoomUiState,
    prefs: AppPreferences,
    metricsProvider: () -> SyncMetrics?,
    onAttachSurface: (android.view.Surface?) -> Unit,
    onDetachSurface: (android.view.Surface) -> Unit,
    onSetDisplayMode: (MessageDisplayMode) -> Unit,
    onRequestQuality: ((com.jzh.locoview.media.encoder.VideoEncoderConfig.Quality) -> Unit)?,
    onFullscreen: () -> Unit,
    onEnterPip: (() -> Unit)?,
) {
    val view = LocalView.current
    val activityWindow = remember(view) {
        generateSequence(view.context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>()
            .firstOrNull()
            ?.window
    }
    DisposableEffect(view, activityWindow) {
        view.keepScreenOn = true
        activityWindow?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            view.keepScreenOn = false
            activityWindow?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val room = state.room
    val sharing = room?.summary?.sharing
    val sharer = sharing?.sharerId?.let { id -> room.members.firstOrNull { it.userId == id } }
    val aspect = remember(sharing?.captureWidth, sharing?.captureHeight) {
        val w = sharing?.captureWidth ?: 0
        val h = sharing?.captureHeight ?: 0
        if (w > 0 && h > 0) w.toFloat() / h.toFloat() else 16f / 9f
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var qualityOpen by remember { mutableStateOf(false) }
    var scaleMode by remember { mutableStateOf(VideoScaleMode.FIT) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var textureRef by remember { mutableStateOf<TextureView?>(null) }
    var detectedCrop by remember { mutableStateOf(ContentCrop()) }
    var framesRendered by remember { mutableLongStateOf(0L) }
    var latencyMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(textureRef, scaleMode) {
        if (scaleMode != VideoScaleMode.AUTO_CROP) {
            detectedCrop = ContentCrop()
            return@LaunchedEffect
        }
        val tv = textureRef ?: return@LaunchedEffect
        if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return@LaunchedEffect
        val bmp = runCatching { tv.getBitmap(96, 54) }.getOrNull() ?: return@LaunchedEffect
        val next = detectBlackBars(bmp)
        bmp.recycle()
        if (next != null) detectedCrop = next
    }

    LaunchedEffect(textureRef, aspect, scaleMode, zoom, detectedCrop) {
        textureRef?.let { applyVideoMatrix(it, aspect, scaleMode, zoom, 0f, 0f, detectedCrop) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val m = metricsProvider()
            framesRendered = m?.framesRendered ?: 0L
            latencyMs = m?.e2eLatencyMs?.toLong()?.coerceAtLeast(0L) ?: 0L
            delay(500)
        }
    }
    LaunchedEffect(controlsVisible, qualityOpen) {
        if (controlsVisible && !qualityOpen) {
            delay(3_800)
            controlsVisible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(18.dp))
            .background(Color.Black),
    ) {
        // 点击视频区域显隐控制层，不包裹底部按钮，确保清晰度菜单能正常弹出。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                ) {
                    if (qualityOpen) qualityOpen = false else controlsVisible = !controlsVisible
                },
        ) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        isOpaque = true
                        var boundSurface: Surface? = null
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                boundSurface?.release()
                                val surf = Surface(st)
                                boundSurface = surf
                                applyVideoMatrix(this@apply, aspect, scaleMode, zoom, 0f, 0f, detectedCrop)
                                onAttachSurface(surf)
                            }
                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                applyVideoMatrix(this@apply, aspect, scaleMode, zoom, 0f, 0f, detectedCrop)
                            }
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                boundSurface?.let { surf ->
                                    onDetachSurface(surf)
                                    runCatching { surf.release() }
                                }
                                boundSurface = null
                                return true
                            }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                        textureRef = this
                    }
                },
                update = { tv ->
                    textureRef = tv
                    applyVideoMatrix(tv, aspect, scaleMode, zoom, 0f, 0f, detectedCrop)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (framesRendered == 0L) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    color = LcPalette.Amber,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "正在接入 ${sharer?.nickname ?: "共享"} 画面…",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.72f),
                )
            }
        }

        if (prefs.displayMode == MessageDisplayMode.DANMAKU) {
            DanmakuOverlay(
                messages = state.chat,
                settings = prefs.danmaku,
                modifier = Modifier.fillMaxSize().padding(top = 8.dp, bottom = 36.dp),
            )
        } else if (prefs.displayMode == MessageDisplayMode.LIVE) {
            LiveCommentOverlay(
                messages = state.chat,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 10.dp, bottom = if (controlsVisible) 76.dp else 10.dp)
                    .fillMaxWidth(0.74f),
            )
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.68f), Color.Transparent)))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiveBadge(text = "${sharer?.nickname ?: "共享中"}")
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (latencyMs > 0) "延迟 ${latencyMs}ms" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 与全屏播放器保持完全一致的控制栏布局：
        // 上排右侧「直播/弹幕/纯净」，底排左侧「清晰度」，底排右侧「画幅 · 缩放 · 小窗 · 全屏」。
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    DisplayModePicker(current = prefs.displayMode, onChange = onSetDisplayMode)
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val qualityLabel = sharing?.qualityLabel?.ifBlank { "画质" } ?: "画质"
                    PlayerQualityButton(
                        qualityLabel = qualityLabel,
                        expanded = qualityOpen,
                        onToggle = { qualityOpen = !qualityOpen },
                        onDismiss = { qualityOpen = false },
                        onRequestQuality = onRequestQuality,
                    )
                    Spacer(Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (scaleMode != VideoScaleMode.FIT) LcPalette.Amber.copy(alpha = 0.24f)
                                else Color.White.copy(alpha = 0.14f)
                            )
                            .clickable { scaleMode = scaleMode.next() }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = scaleMode.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (scaleMode != VideoScaleMode.FIT) LcPalette.Amber else Color.White,
                        )
                    }
                    Spacer(Modifier.width(5.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (zoom > 1.01f) LcPalette.Amber.copy(alpha = 0.24f)
                                else Color.White.copy(alpha = 0.14f)
                            )
                            .clickable {
                                val presets = listOf(1.0f, 1.25f, 1.5f, 2.0f)
                                zoom = presets.firstOrNull { it > zoom + 0.05f } ?: 1.0f
                            }
                            .padding(horizontal = 9.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = "${(zoom * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (zoom > 1.01f) LcPalette.Amber else Color.White,
                        )
                    }
                    if (onEnterPip != null) {
                        Spacer(Modifier.width(5.dp))
                        CircleIconButton(
                            icon = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = "小窗播放",
                            onClick = onEnterPip,
                            tint = Color.White,
                            background = Color.White.copy(alpha = 0.14f),
                            size = 32.dp,
                        )
                    }
                    Spacer(Modifier.width(5.dp))
                    CircleIconButton(
                        icon = Icons.Rounded.Fullscreen,
                        contentDescription = "全屏观看",
                        onClick = onFullscreen,
                        tint = LcPalette.Amber,
                        background = Color.White.copy(alpha = 0.14f),
                        size = 32.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun StagePanel(
    state: RoomUiState,
    isHost: Boolean,
    isSharer: Boolean,
    memberCount: Int,
    onStartShare: () -> Unit,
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
