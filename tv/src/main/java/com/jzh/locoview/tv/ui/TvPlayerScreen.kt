package com.jzh.locoview.tv.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.DanmakuArea
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.tv.TvPrefs
import com.jzh.locoview.tv.TvQualityPreset
import com.jzh.locoview.tv.TvRoomUiState
import kotlinx.coroutines.delay

private enum class TvScaleMode(val label: String) {
    FIT("适应"),
    CROP("裁剪"),
    STRETCH("拉伸");

    fun next(): TvScaleMode = entries[(ordinal + 1) % entries.size]
}

private enum class TvSubPanel { NONE, QUICK_CHAT, QUALITY }

private val TV_QUICK_PHRASES = listOf("666", "太精彩了", "有点卡", "声音小了", "清楚了", "等一下")

@Composable
fun TvPlayerScreen(
    state: TvRoomUiState,
    prefs: TvPrefs,
    metricsProvider: () -> SyncMetrics?,
    onAttachSurface: (Surface?) -> Unit,
    onDetachSurface: (Surface) -> Unit,
    onSetMuted: (Boolean) -> Unit,
    onSetDisplayMode: (MessageDisplayMode) -> Unit,
    onRequestQuality: (TvQualityPreset) -> Unit,
    onSendChat: (String) -> Unit,
    onLeave: () -> Unit,
) {
    val room = state.room
    val sharing = room?.summary?.sharing
    val isSharing = sharing?.active == true
    val aspect = remember(sharing?.captureWidth, sharing?.captureHeight) {
        val w = sharing?.captureWidth ?: 0
        val h = sharing?.captureHeight ?: 0
        if (w > 0 && h > 0) w.toFloat() / h.toFloat() else 16f / 9f
    }

    var osdVisible by remember { mutableStateOf(true) }
    var subPanel by remember { mutableStateOf(TvSubPanel.NONE) }
    var scaleMode by remember { mutableStateOf(TvScaleMode.FIT) }
    var muted by remember { mutableStateOf(false) }
    var customChatOpen by remember { mutableStateOf(false) }
    var osdPing by remember { mutableLongStateOf(0L) }

    val osdFocus = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }
    val subPanelFocus = remember { FocusRequester() }

    BackHandler {
        when {
            customChatOpen -> customChatOpen = false
            subPanel != TvSubPanel.NONE -> {
                subPanel = TvSubPanel.NONE
                runCatching { osdFocus.requestFocus() }
            }
            osdVisible -> {
                osdVisible = false
                runCatching { rootFocus.requestFocus() }
            }
            else -> onLeave()
        }
    }

    LaunchedEffect(osdVisible, subPanel, customChatOpen, osdPing) {
        if (osdVisible && subPanel == TvSubPanel.NONE && !customChatOpen) {
            delay(5_500)
            osdVisible = false
            runCatching { rootFocus.requestFocus() }
        }
    }

    LaunchedEffect(osdVisible) {
        if (osdVisible) {
            delay(60)
            runCatching { osdFocus.requestFocus() }
        }
    }

    LaunchedEffect(subPanel) {
        if (subPanel != TvSubPanel.NONE) {
            delay(60)
            runCatching { subPanelFocus.requestFocus() }
        }
    }

    var renderedFrames by remember { mutableLongStateOf(0L) }
    var latencyMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isSharing) {
        while (isSharing) {
            val m = metricsProvider()
            renderedFrames = m?.framesRendered ?: 0L
            latencyMs = m?.e2eLatencyMs?.toLong()?.coerceAtLeast(0L) ?: 0L
            delay(600)
        }
        renderedFrames = 0L
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && !osdVisible && !customChatOpen) {
                    when (ev.key) {
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter,
                        Key.DirectionUp, Key.DirectionDown, Key.Menu -> {
                            osdVisible = true
                            osdPing++
                            true
                        }
                        else -> false
                    }
                } else {
                    if (ev.type == KeyEventType.KeyDown && osdVisible) osdPing++
                    false
                }
            }
            .clickable(
                indication = null,
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            ) {
                osdVisible = !osdVisible
                if (!osdVisible) subPanel = TvSubPanel.NONE else osdPing++
            },
        contentAlignment = Alignment.Center,
    ) {
        if (isSharing) {
            val vw = maxWidth
            val vh = maxHeight
            val viewAspect = vw.value / vh.value.coerceAtLeast(1f)
            val surfaceMod = when (scaleMode) {
                TvScaleMode.STRETCH -> Modifier.fillMaxSize()
                TvScaleMode.FIT -> if (viewAspect > aspect) {
                    Modifier.size(width = vh * aspect, height = vh)
                } else {
                    Modifier.size(width = vw, height = vw / aspect)
                }
                TvScaleMode.CROP -> if (viewAspect > aspect) {
                    Modifier.size(width = vw, height = vw / aspect)
                } else {
                    Modifier.size(width = vh * aspect, height = vh)
                }
            }

            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        keepScreenOn = true
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                onAttachSurface(holder.surface)
                            }
                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                onDetachSurface(holder.surface)
                            }
                        })
                    }
                },
                modifier = surfaceMod,
            )
        }

        // 等待共享或缓冲提示
        if (!isSharing || renderedFrames == 0L) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(
                    color = TvPalette.Amber,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(36.dp),
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = when {
                        state.reconnecting -> "网络重连中，正在自动恢复…"
                        !isSharing -> "${room?.summary?.name ?: "放映室"} · 等待共享者开始共享…"
                        else -> "正在连接画面…"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.85f),
                )
            }
        }

        // 消息叠加层（直播 / 弹幕）
        if (isSharing) {
            when (prefs.displayMode) {
                MessageDisplayMode.LIVE -> TvLiveCommentOverlay(
                    messages = state.chat,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 32.dp, bottom = if (osdVisible) 136.dp else 32.dp)
                        .fillMaxWidth(0.45f),
                )
                MessageDisplayMode.DANMAKU -> TvDanmakuOverlay(
                    messages = state.chat,
                    settings = prefs.danmaku,
                    modifier = Modifier.fillMaxSize(),
                )
                MessageDisplayMode.OFF -> Unit
            }
        }

        // TV 顶部状态条
        AnimatedVisibility(
            visible = osdVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.82f), Color.Transparent)))
                    .padding(horizontal = 36.dp, vertical = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = room?.summary?.name ?: "放映室",
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                    )
                    val memberCount = room?.members?.size ?: 0
                    val meta = buildString {
                        append("$memberCount 人在座")
                        if (!sharing?.qualityLabel.isNullOrBlank()) append(" · ${sharing?.qualityLabel}")
                        if (latencyMs > 0) append(" · 延迟 ${latencyMs}ms")
                        if (state.reconnecting) append(" · 重连中")
                    }
                    Text(text = meta, style = MaterialTheme.typography.bodyMedium, color = TvPalette.OnInkMuted)
                }
                Text(
                    text = "按确认键调出菜单 · 返回键关闭",
                    style = MaterialTheme.typography.labelMedium,
                    color = TvPalette.OnInkMuted.copy(alpha = 0.7f),
                )
            }
        }

        // 底部 TV 控制栏 + 快捷聊天 / 画质子面板
        AnimatedVisibility(
            visible = osdVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f))))
                    .padding(horizontal = 36.dp, vertical = 22.dp),
            ) {
                if (subPanel == TvSubPanel.QUICK_CHAT) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 14.dp),
                    ) {
                        items(ChatMessage.QUICK_REACTIONS) { emoji ->
                            TvActionChip(
                                label = emoji,
                                onClick = { onSendChat(emoji); osdPing++ },
                                modifier = if (emoji == ChatMessage.QUICK_REACTIONS.first()) Modifier.focusRequester(subPanelFocus) else Modifier,
                            )
                        }
                        items(TV_QUICK_PHRASES) { phrase ->
                            TvActionChip(
                                label = phrase,
                                onClick = { onSendChat(phrase); osdPing++ },
                            )
                        }
                        item {
                            TvActionChip(
                                label = "手动输入…",
                                onClick = { customChatOpen = true },
                                selected = true,
                            )
                        }
                    }
                } else if (subPanel == TvSubPanel.QUALITY) {
                    val curLabel = sharing?.qualityLabel.orEmpty()
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 14.dp),
                    ) {
                        items(TvQualityPreset.entries) { q ->
                            val selected = curLabel.contains(q.label, ignoreCase = true)
                            TvActionChip(
                                label = q.label,
                                selected = selected,
                                onClick = {
                                    onRequestQuality(q)
                                    subPanel = TvSubPanel.NONE
                                    osdPing++
                                },
                                modifier = if (q == TvQualityPreset.entries.first()) Modifier.focusRequester(subPanelFocus) else Modifier,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TvActionChip(
                        label = "快捷聊天",
                        icon = Icons.Rounded.ChatBubbleOutline,
                        selected = subPanel == TvSubPanel.QUICK_CHAT,
                        onClick = {
                            subPanel = if (subPanel == TvSubPanel.QUICK_CHAT) TvSubPanel.NONE else TvSubPanel.QUICK_CHAT
                            osdPing++
                        },
                        modifier = Modifier.focusRequester(osdFocus),
                    )
                    TvActionChip(
                        label = sharing?.qualityLabel?.ifBlank { "清晰度" } ?: "清晰度",
                        icon = Icons.Rounded.HighQuality,
                        selected = subPanel == TvSubPanel.QUALITY,
                        onClick = {
                            subPanel = if (subPanel == TvSubPanel.QUALITY) TvSubPanel.NONE else TvSubPanel.QUALITY
                            osdPing++
                        },
                    )
                    TvActionChip(
                        label = "画幅：${scaleMode.label}",
                        icon = Icons.Rounded.AspectRatio,
                        onClick = { scaleMode = scaleMode.next(); osdPing++ },
                    )
                    val modeLabel = when (prefs.displayMode) {
                        MessageDisplayMode.LIVE -> "直播"
                        MessageDisplayMode.DANMAKU -> "弹幕"
                        MessageDisplayMode.OFF -> "纯净"
                    }
                    TvActionChip(
                        label = "消息：$modeLabel",
                        icon = Icons.Rounded.Subtitles,
                        onClick = {
                            val entries = MessageDisplayMode.entries
                            val next = entries[(prefs.displayMode.ordinal + 1) % entries.size]
                            onSetDisplayMode(next)
                            osdPing++
                        },
                    )
                    TvActionChip(
                        label = if (muted) "已静音" else "有声",
                        icon = if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        selected = muted,
                        onClick = {
                            muted = !muted
                            onSetMuted(muted)
                            osdPing++
                        },
                    )
                    Spacer(Modifier.weight(1f))
                    TvActionChip(
                        label = "退出房间",
                        icon = Icons.AutoMirrored.Rounded.ExitToApp,
                        onClick = onLeave,
                    )
                }
            }
        }
    }

    if (customChatOpen) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { customChatOpen = false },
            containerColor = TvPalette.InkHigh,
            title = { Text("发送留言") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= ChatMessage.MAX_TEXT_LENGTH) text = it },
                    placeholder = { Text("输入聊天内容") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSendChat(text)
                        customChatOpen = false
                    },
                    enabled = text.isNotBlank(),
                ) { Text("发送", color = TvPalette.Amber) }
            },
            dismissButton = {
                TextButton(onClick = { customChatOpen = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun TvLiveCommentOverlay(messages: List<ChatMessage>, modifier: Modifier = Modifier) {
    val seenAt = remember { mutableMapOf<String, Long>() }
    var seeded by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }

    LaunchedEffect(messages) {
        val now = SystemClock.uptimeMillis()
        if (!seeded) {
            messages.forEach { seenAt[it.id] = now - 13_000L }
            seeded = true
        } else {
            messages.forEach { if (!seenAt.containsKey(it.id)) seenAt[it.id] = now }
        }
        nowMs = now
    }

    val active = messages.mapNotNull { msg ->
        val born = seenAt[msg.id] ?: return@mapNotNull null
        val age = nowMs - born
        if (age in 0L until 12_000L) msg to age else null
    }.takeLast(4)

    LaunchedEffect(active.isNotEmpty()) {
        while (active.isNotEmpty()) {
            delay(400)
            nowMs = SystemClock.uptimeMillis()
        }
    }

    if (active.isEmpty()) return
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        active.forEach { (msg, age) ->
            val alpha = if (age > 10_000L) ((12_000L - age) / 2_000f).coerceIn(0f, 1f) else 1f
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.45f * alpha))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(msg.senderNickname, color = TvPalette.Amber.copy(alpha = alpha), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(8.dp))
                Text(
                    msg.text,
                    color = Color.White.copy(alpha = alpha),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private data class TvDanmakuItem(
    val sender: String,
    val body: String,
    val lane: Int,
    val bornMs: Long,
    val senderWidthPx: Float,
    val totalWidthPx: Float,
)

@Composable
private fun TvDanmakuOverlay(
    messages: List<ChatMessage>,
    settings: DanmakuSettings,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val items = remember { mutableStateListOf<TvDanmakuItem>() }
    val seen = remember { mutableSetOf<String>() }
    var seeded by remember { mutableStateOf(false) }
    val bodyPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = android.graphics.Color.WHITE
            setShadowLayer(4f, 1.5f, 1.5f, 0xCC000000.toInt())
        }
    }
    val senderPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = 0xFFF5B759.toInt()
            setShadowLayer(4f, 1.5f, 1.5f, 0xCC000000.toInt())
        }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var frame by remember { mutableLongStateOf(0L) }
    val fontPx = with(density) { settings.fontSizeSp.sp.toPx() }
    val lineHeight = fontPx * 1.55f

    LaunchedEffect(fontPx, settings.opacityPercent) {
        val a = (settings.opacityPercent * 255 / 100)
        bodyPaint.textSize = fontPx
        bodyPaint.alpha = a
        senderPaint.textSize = fontPx
        senderPaint.alpha = a
    }

    val areaFraction = when (settings.area) {
        DanmakuArea.TOP_QUARTER -> 0.25f
        DanmakuArea.MIDDLE_HALF -> 0.5f
        DanmakuArea.FULL -> 1f
    }
    val laneCount = ((size.height * areaFraction) / lineHeight).toInt().coerceIn(1, 24)
    val speed = settings.speedPxPerSec * (size.width.coerceAtLeast(1) / 1080f).coerceIn(0.6f, 1.8f)

    LaunchedEffect(messages, size, laneCount) {
        if (size.width == 0) return@LaunchedEffect
        if (!seeded) {
            messages.forEach { seen.add(it.id) }
            seeded = true
            return@LaunchedEffect
        }
        val fresh = messages.filter { seen.add(it.id) }.takeLast(6)
        fresh.forEachIndexed { idx, msg ->
            val sender = if (settings.showNickname && msg.senderNickname.isNotBlank()) "${msg.senderNickname}：" else ""
            val body = msg.text.replace("\n", " ")
            val sw = if (sender.isNotEmpty()) senderPaint.measureText(sender) else 0f
            val bw = bodyPaint.measureText(body)
            items += TvDanmakuItem(sender, body, (items.size + idx) % laneCount, SystemClock.uptimeMillis() + idx * 220L, sw, sw + bw)
        }
        if (items.size > 24) items.subList(0, items.size - 24).clear()
    }

    LaunchedEffect(Unit) {
        while (true) { withFrameNanos { frame = it } }
    }

    LaunchedEffect(speed, size.width) {
        while (true) {
            delay(800)
            val now = SystemClock.uptimeMillis()
            val safeSpeed = speed.coerceAtLeast(40f)
            items.removeAll { ((now - it.bornMs) > ((size.width + it.totalWidthPx + 64f) / safeSpeed * 1000f).toLong()) }
        }
    }

    Canvas(modifier.onSizeChanged { size = it }) {
        val now = SystemClock.uptimeMillis()
        val w = this.size.width
        val h = this.size.height
        if (w <= 0 || h <= 0) return@Canvas
        val lanes = ((h * areaFraction) / lineHeight).toInt().coerceIn(1, 24)
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            items.forEach { item ->
                val elapsed = (now - item.bornMs) / 1000f
                if (elapsed < 0f) return@forEach
                val x = w - elapsed * speed
                if (x + item.totalWidthPx < 0f) return@forEach
                val y = 16f + (item.lane % lanes) * lineHeight + fontPx
                if (item.sender.isNotEmpty()) {
                    native.drawText(item.sender, x, y, senderPaint)
                    native.drawText(item.body, x + item.senderWidthPx, y, bodyPaint)
                } else {
                    native.drawText(item.body, x, y, bodyPaint)
                }
            }
        }
        if (frame < 0) drawCircle(Color.Transparent, 1f, Offset.Zero)
    }
}
