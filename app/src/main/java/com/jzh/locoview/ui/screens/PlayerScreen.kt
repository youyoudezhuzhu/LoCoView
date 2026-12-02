package com.jzh.locoview.ui.screens

import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.DanmakuArea
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.ui.AppPreferences
import com.jzh.locoview.ui.RoomUiState
import com.jzh.locoview.ui.components.Avatar
import com.jzh.locoview.ui.components.CircleIconButton
import com.jzh.locoview.ui.components.LiveBadge
import com.jzh.locoview.ui.components.TagChip
import com.jzh.locoview.ui.theme.LcPalette
import kotlinx.coroutines.delay

/**
 * 全屏观看页。
 *
 * 视频由 SurfaceView 直接承接 MediaCodec 输出；弹幕/留言由 Compose 叠在上层。
 * 控制层 4 秒无操作自动隐藏，点击画面重新唤出。
 */
@Composable
fun PlayerScreen(
    state: RoomUiState,
    prefs: AppPreferences,
    selfId: String?,
    metricsProvider: () -> SyncMetrics?,
    onStop: () -> Unit,
    onAttachSurface: (android.view.Surface?) -> Unit,
    onSetVolume: (Float) -> Unit,
    onSetMuted: (Boolean) -> Unit,
    onSetDisplayMode: (MessageDisplayMode) -> Unit,
    onSendChat: (String) -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    BackHandler(onBack = onStop)

    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            onAttachSurface(null)
        }
    }

    val room = state.room
    val members = room?.members.orEmpty()
    val sharing = room?.summary?.sharing
    val aspect = remember(sharing?.captureWidth, sharing?.captureHeight) {
        val w = sharing?.captureWidth ?: 0
        val h = sharing?.captureHeight ?: 0
        if (w > 0 && h > 0) w.toFloat() / h.toFloat() else 16f / 9f
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var fillMode by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var volume by remember { mutableFloatStateOf(1f) }
    var chatOpen by remember { mutableStateOf(false) }
    var membersOpen by remember { mutableStateOf(false) }

    var metricsSnap by remember { mutableStateOf<PlayerMetricsSnapshot?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            val m = metricsProvider()
            metricsSnap = m?.let {
                PlayerMetricsSnapshot(
                    framesRendered = it.framesRendered,
                    framesDropped = it.framesDropped,
                    e2eLatencyMs = it.e2eLatencyMs,
                    clockTrusted = it.clockTrusted,
                )
            }
            delay(500)
        }
    }

    LaunchedEffect(controlsVisible, chatOpen) {
        if (controlsVisible && !chatOpen) {
            delay(4_200)
            controlsVisible = false
        }
    }

    val rendered = metricsSnap?.framesRendered ?: 0L
    var waitedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(rendered == 0L) {
        if (rendered == 0L) {
            waitedMs = 0
            while (waitedMs < 20_000) {
                delay(500)
                waitedMs += 500
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }) {
                controlsVisible = !controlsVisible
            },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val cw = maxWidth.value
            val ch = maxHeight.value
            val scaled = if (fillMode) {
                if (cw / ch > aspect) cw to (cw / aspect) else (ch * aspect) to ch
            } else {
                if (cw / ch > aspect) (ch * aspect) to ch else cw to (cw / aspect)
            }
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : android.view.SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                                onAttachSurface(holder.surface)
                            }

                            override fun surfaceChanged(
                                holder: android.view.SurfaceHolder,
                                format: Int,
                                width: Int,
                                height: Int,
                            ) = Unit

                            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                                onAttachSurface(null)
                            }
                        })
                    }
                },
                modifier = Modifier
                    .size(scaled.first.dp, scaled.second.dp)
                    .clipToBounds(),
            )
        }

        if (rendered == 0L) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    color = LcPalette.Amber,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = if (waitedMs >= 12_000) "还没收到画面，正在重试…" else "正在接入画面…",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.65f),
                )
            }
        }

        // 留言/弹幕层
        if (prefs.displayMode == MessageDisplayMode.DANMAKU) {
            DanmakuOverlay(
                messages = state.chat,
                settings = prefs.danmaku,
                modifier = Modifier.fillMaxSize().padding(top = 30.dp, bottom = 70.dp),
            )
        } else if (prefs.displayMode == MessageDisplayMode.LIVE) {
            LiveCommentOverlay(
                messages = state.chat,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 22.dp, bottom = if (controlsVisible) 96.dp else 28.dp)
                    .fillMaxWidth(0.62f),
            )
        }

        // 顶部控制
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                        )
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircleIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回房间",
                    onClick = onStop,
                    tint = Color.White,
                    background = Color.White.copy(alpha = 0.12f),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = room?.summary?.name ?: "放映中",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = metricsLine(metricsSnap, members.size),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        color = Color.White.copy(alpha = 0.62f),
                        maxLines = 1,
                    )
                }
                LiveBadge()
                Spacer(Modifier.width(8.dp))
                CircleIconButton(
                    icon = Icons.Rounded.Groups,
                    contentDescription = "在座成员",
                    onClick = { membersOpen = true },
                    tint = Color.White,
                    background = Color.White.copy(alpha = 0.12f),
                )
            }
        }

        // 底部控制
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))
                        )
                    )
                    .padding(horizontal = 16.dp)
                    .padding(top = 26.dp, bottom = 14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = sharing?.qualityLabel ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.6f),
                    )
                    Spacer(Modifier.weight(1f))
                    DisplayModePicker(current = prefs.displayMode, onChange = onSetDisplayMode)
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircleIconButton(
                        icon = if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = if (muted) "取消静音" else "静音",
                        onClick = {
                            muted = !muted
                            onSetMuted(muted)
                        },
                        tint = Color.White,
                        background = Color.White.copy(alpha = 0.12f),
                        size = 38.dp,
                    )
                    Slider(
                        value = if (muted) 0f else volume,
                        onValueChange = {
                            volume = it
                            if (muted && it > 0f) {
                                muted = false
                                onSetMuted(false)
                            }
                            onSetVolume(it)
                        },
                        modifier = Modifier.width(132.dp).padding(horizontal = 6.dp),
                        colors = androidx.compose.material3.SliderDefaults.colors(
                            thumbColor = LcPalette.Amber,
                            activeTrackColor = LcPalette.Amber,
                            inactiveTrackColor = Color.White.copy(alpha = 0.24f),
                        ),
                    )
                    Spacer(Modifier.weight(1f))
                    CircleIconButton(
                        icon = Icons.Rounded.AspectRatio,
                        contentDescription = if (fillMode) "适应屏幕" else "铺满屏幕",
                        onClick = { fillMode = !fillMode },
                        tint = if (fillMode) LcPalette.Amber else Color.White,
                        background = Color.White.copy(alpha = 0.12f),
                        size = 38.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    CircleIconButton(
                        icon = Icons.Rounded.ChatBubbleOutline,
                        contentDescription = "发言",
                        onClick = { chatOpen = true },
                        tint = Color.White,
                        background = Color.White.copy(alpha = 0.12f),
                        size = 38.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    CircleIconButton(
                        icon = Icons.Rounded.BugReport,
                        contentDescription = "诊断",
                        onClick = onOpenDiagnostics,
                        tint = Color.White,
                        background = Color.White.copy(alpha = 0.12f),
                        size = 38.dp,
                    )
                }
            }
        }
    }

    if (chatOpen) {
        PlayerChatDialog(
            onDismiss = { chatOpen = false },
            onSend = {
                onSendChat(it)
                chatOpen = false
            },
        )
    }

    if (membersOpen) {
        PlayerMembersSheet(
            members = members,
            selfId = selfId,
            sharerId = room?.sharerId?.value,
            onDismiss = { membersOpen = false },
        )
    }
}

private data class PlayerMetricsSnapshot(
    val framesRendered: Long,
    val framesDropped: Long,
    val e2eLatencyMs: Double,
    val clockTrusted: Boolean,
)

private fun metricsLine(metrics: PlayerMetricsSnapshot?, memberCount: Int): String {
    if (metrics == null) return "$memberCount 人在座 · 正在连接"
    val latency = metrics.e2eLatencyMs
    val parts = mutableListOf<String>()
    parts += "$memberCount 人在座"
    if (latency > 0) parts += "延迟 ${latency.toInt()} ms"
    if (metrics.framesDropped > 0) parts += "丢帧 ${metrics.framesDropped}"
    parts += if (metrics.clockTrusted) "同步已校准" else "同步校准中"
    return parts.joinToString(" · ")
}

@Composable
private fun DisplayModePicker(
    current: MessageDisplayMode,
    onChange: (MessageDisplayMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.12f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        MessageDisplayMode.entries.forEach { mode ->
            val selected = mode == current
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (selected) LcPalette.Amber.copy(alpha = 0.22f) else Color.Transparent)
                    .clickable { onChange(mode) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    text = when (mode) {
                        MessageDisplayMode.LIVE -> "直播"
                        MessageDisplayMode.DANMAKU -> "弹幕"
                        MessageDisplayMode.OFF -> "纯净"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) LcPalette.Amber else Color.White.copy(alpha = 0.6f),
                )
            }
        }
    }
}

@Composable
private fun LiveCommentOverlay(messages: List<ChatMessage>, modifier: Modifier = Modifier) {
    val recent = messages.takeLast(4)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        recent.forEachIndexed { index, message ->
            val alpha = 0.35f + 0.65f * ((index + 1).toFloat() / recent.size)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = message.senderNickname,
                    style = MaterialTheme.typography.labelSmall,
                    color = LcPalette.Amber.copy(alpha = alpha),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = alpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ---------------- 弹幕渲染 ----------------

private data class FlyingDanmaku(
    val text: String,
    val lane: Int,
    val bornMs: Long,
    val widthPx: Float,
)

@Composable
private fun DanmakuOverlay(
    messages: List<ChatMessage>,
    settings: com.jzh.locoview.core.model.DanmakuSettings,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val items = remember { mutableStateListOf<FlyingDanmaku>() }
    val seen = remember { mutableSetOf<String>() }
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = android.graphics.Color.WHITE
        }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var frame by remember { mutableLongStateOf(0L) }

    val fontPx = with(density) { settings.fontSizeSp.sp.toPx() }
    val lineHeight = fontPx * 1.55f

    LaunchedEffect(fontPx, settings.opacityPercent) {
        paint.textSize = fontPx
        paint.alpha = (settings.opacityPercent * 255 / 100)
    }

    val areaFraction = when (settings.area) {
        DanmakuArea.TOP_QUARTER -> 0.25f
        DanmakuArea.MIDDLE_HALF -> 0.5f
        DanmakuArea.FULL -> 1f
    }
    val laneCount = ((size.height * areaFraction) / lineHeight).toInt().coerceIn(1, 40)
    val topOffset = when (settings.area) {
        DanmakuArea.TOP_QUARTER -> 6f
        DanmakuArea.MIDDLE_HALF -> size.height * 0.2f
        DanmakuArea.FULL -> 6f
    }
    val speed = settings.speedPxPerSec * (size.width.coerceAtLeast(1) / 1080f).coerceIn(0.6f, 1.8f)

    LaunchedEffect(messages, size, laneCount) {
        if (size.width == 0) return@LaunchedEffect
        val fresh = messages.filter { seen.add(it.id) }.takeLast(8)
        fresh.forEachIndexed { index, message ->
            val prefix = if (settings.showNickname) "${message.senderNickname}: " else ""
            val text = prefix + message.text.replace("\n", " ")
            val width = paint.measureText(text)
            val lane = if (laneCount <= 0) 0 else (items.size + index) % laneCount
            items += FlyingDanmaku(text, lane, SystemClock.uptimeMillis() + index * 220L, width)
        }
        if (items.size > 80) items.subList(0, items.size - 80).clear()
    }

    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { frame = it }
        }
    }

    LaunchedEffect(speed, size.width) {
        while (true) {
            delay(700)
            val now = SystemClock.uptimeMillis()
            val safeSpeed = speed.coerceAtLeast(40f)
            items.removeAll { item ->
                val maxLife = ((size.width + item.widthPx + 64f) / safeSpeed * 1000f).toLong()
                now - item.bornMs > maxLife
            }
        }
    }

    Canvas(modifier.onSizeChanged { size = it }) {
        val now = SystemClock.uptimeMillis()
        val w = this.size.width
        val h = this.size.height
        if (w <= 0 || h <= 0) return@Canvas
        val lanes = ((h * areaFraction) / lineHeight).toInt().coerceIn(1, 40)
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            items.forEach { item ->
                val elapsed = (now - item.bornMs) / 1000f
                if (elapsed < 0f) return@forEach
                val x = w - elapsed * settings.speedPxPerSec * (w / 1080f).coerceIn(0.6f, 1.8f)
                if (x + item.widthPx < 0f) return@forEach
                val lane = (item.lane % lanes)
                val y = topOffset + lane * lineHeight + fontPx
                native.drawText(item.text, x, y, paint)
            }
        }
        // 让 frame 参与重组（Canvas 每帧重绘）
        if (frame < 0) drawCircle(Color.Transparent, 1f, Offset.Zero)
    }
}

// ---------------- 弹窗 ----------------

@Composable
private fun PlayerChatDialog(onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("说点什么") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= ChatMessage.MAX_TEXT_LENGTH) text = it },
                    placeholder = { Text("发送到影厅留言") },
                    maxLines = 3,
                    shape = RoundedCornerShape(18.dp),
                )
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ChatMessage.QUICK_REACTIONS) { emoji ->
                        Text(
                            text = emoji,
                            fontSize = 22.sp,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .clickable { onSend(emoji) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSend(text) },
                enabled = text.isNotBlank(),
            ) { Text("发送") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerMembersSheet(
    members: List<Member>,
    selfId: String?,
    sharerId: String?,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 28.dp),
        ) {
            Text("今天的观众", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(14.dp))
            members.forEach { member ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(
                        emoji = member.avatar,
                        seed = member.userId.value,
                        size = 42.dp,
                        ring = member.userId.value == sharerId,
                        showHostBadge = member.role == RoomRole.HOST,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = member.nickname + if (member.userId.value == selfId) "（你）" else "",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = when (member.role) {
                                RoomRole.HOST -> "房主"
                                RoomRole.SHARER -> "正在共享"
                                RoomRole.MEMBER -> "观众"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (member.userId.value == sharerId) {
                        TagChip(text = "画面来源", selected = true, icon = Icons.Rounded.Subtitles)
                    }
                }
            }
        }
    }
}
