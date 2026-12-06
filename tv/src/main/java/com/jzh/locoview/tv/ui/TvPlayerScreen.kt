package com.jzh.locoview.tv.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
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
import androidx.compose.runtime.mutableIntStateOf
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
import com.jzh.locoview.tv.TvMediaSession
import com.jzh.locoview.tv.TvPrefs
import com.jzh.locoview.tv.TvQualityPreset
import com.jzh.locoview.tv.TvRoomUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private enum class TvSubPanel { NONE, QUICK_CHAT, QUALITY, SCALE }

private val TV_QUICK_PHRASES = listOf("666", "太精彩了", "有点卡", "声音小了", "清楚了", "等一下")

@Composable
fun TvPlayerScreen(
    state: TvRoomUiState,
    prefs: TvPrefs,
    metricsProvider: () -> SyncMetrics?,
    diagnosticsProvider: () -> TvMediaSession.Diagnostics?,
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
    var zoomPercent by remember { mutableIntStateOf(100) }
    var autoCrop by remember { mutableStateOf(TvContentCrop()) }
    var autoCropTrigger by remember { mutableIntStateOf(0) }
    var surfaceViewRef by remember { mutableStateOf<SurfaceView?>(null) }
    var muted by remember { mutableStateOf(false) }
    var customChatOpen by remember { mutableStateOf(false) }
    var osdPing by remember { mutableLongStateOf(0L) }

    val osdFocus = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }
    val subPanelFocus = remember { FocusRequester() }

    // 返回键一次收起整个播放菜单（含二级面板 / 输入框），再按一次才离开房间。
    val closeOverlays: () -> Unit = {
        customChatOpen = false
        subPanel = TvSubPanel.NONE
        osdVisible = false
        runCatching { rootFocus.requestFocus() }
    }

    BackHandler {
        if (osdVisible || customChatOpen || subPanel != TvSubPanel.NONE) {
            closeOverlays()
        } else {
            onLeave()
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

    // 仅在等待首帧或 OSD 菜单可见时轮询指标；正常全屏观影时完全零轮询、零根节点重组，
    // 彻底消除 TV 盒子每 600ms 一次的周期性卡顿。
    var hasFirstFrame by remember { mutableStateOf(false) }
    var latencyMs by remember { mutableLongStateOf(0L) }
    var diagnostics by remember { mutableStateOf<TvMediaSession.Diagnostics?>(null) }
    LaunchedEffect(isSharing, osdVisible) {
        if (!isSharing) {
            hasFirstFrame = false
            diagnostics = null
            return@LaunchedEffect
        }
        while (true) {
            val m = metricsProvider()
            val rendered = m?.framesRendered ?: 0L
            if (rendered > 0L && !hasFirstFrame) hasFirstFrame = true
            if (osdVisible) {
                latencyMs = m?.e2eLatencyMs?.toLong()?.coerceAtLeast(0L) ?: 0L
                diagnostics = diagnosticsProvider()
                delay(1_000)
            } else if (!hasFirstFrame) {
                delay(250)
            } else {
                break
            }
        }
    }

    val diagLine = if (osdVisible) {
        diagnostics?.let { d ->
            buildString {
                append("渲染 ${d.framesRendered} · 丢帧 ${d.framesDropped} · 解码错误 ${d.decoderErrors}")
                append(" · 丢包 ${(d.lossRate * 1000).roundToInt() / 10.0}%")
                append(" · 音频缓冲 ${d.audioBufferMs.roundToInt()}ms")
                if (d.audioUnderruns > 0) append(" · 欠载 ${d.audioUnderruns}")
                append(" · Java堆 ${d.javaHeapMb}MB")
            }
        }
    } else null

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                when {
                    ev.type != KeyEventType.KeyDown -> false
                    ev.key == Key.Back -> {
                        // 在根节点就消费返回键：二级面板 / 菜单一次收起，避免用户按多次。
                        if (osdVisible || customChatOpen || subPanel != TvSubPanel.NONE) {
                            closeOverlays()
                            true
                        } else {
                            false
                        }
                    }
                    !osdVisible && !customChatOpen -> when (ev.key) {
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter,
                        Key.DirectionUp, Key.DirectionDown, Key.Menu -> {
                            osdVisible = true
                            osdPing++
                            true
                        }
                        else -> false
                    }
                    else -> {
                        if (osdVisible) osdPing++
                        false
                    }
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
            // 智能去黑边：与手机端一致，仅在切入「去黑边」或重新触发时单次 PixelCopy 采样（96x54），
            // 识别成功即锁定不再轮询，零常驻 CPU/GPU 负担；若遇纯黑转场最多重试 3 次。
            LaunchedEffect(scaleMode, autoCropTrigger, isSharing, hasFirstFrame) {
                if (scaleMode != TvScaleMode.AUTO_CROP || !isSharing || !hasFirstFrame) return@LaunchedEffect
                val mainHandler = Handler(Looper.getMainLooper())
                repeat(4) { attempt ->
                    if (attempt > 0) delay(600)
                    val sv = surfaceViewRef ?: return@repeat
                    if (!sv.holder.surface.isValid) return@repeat
                    val sample = Bitmap.createBitmap(96, 54, Bitmap.Config.ARGB_8888)
                    val copyCode = suspendCancellableCoroutine<Int> { cont ->
                        runCatching {
                            PixelCopy.request(sv, sample, { code ->
                                if (cont.isActive) cont.resume(code)
                            }, mainHandler)
                        }.onFailure {
                            if (cont.isActive) cont.resume(PixelCopy.ERROR_UNKNOWN)
                        }
                    }
                    val detected = if (copyCode == PixelCopy.SUCCESS) detectTvBlackBars(sample) else null
                    sample.recycle()
                    if (detected != null) {
                        autoCrop = detected
                        return@LaunchedEffect
                    }
                }
            }

            val surfaceSize = computeTvSurfaceSize(
                videoAspect = aspect,
                viewWidthDp = maxWidth.value,
                viewHeightDp = maxHeight.value,
                mode = scaleMode,
                zoomPercent = zoomPercent,
                crop = autoCrop,
            )
            // requiredSize 允许 SurfaceView 超出屏幕，超出部分由外层 clipToBounds 裁掉；
            // 若用 Modifier.size 会被父约束夹住，裁剪/去黑边/放大就永远不起作用。
            val surfaceMod = Modifier
                .requiredSize(
                    width = surfaceSize.widthDp.dp,
                    height = surfaceSize.heightDp.dp,
                )
                .offset(x = surfaceSize.offsetXDp.dp, y = surfaceSize.offsetYDp.dp)

            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        keepScreenOn = true
                        surfaceViewRef = this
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
        if (!isSharing || !hasFirstFrame) {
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

        // TV 顶部状态条（平滑滑入/滑出）
        AnimatedVisibility(
            visible = osdVisible,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { -it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { -it / 2 },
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
                        if (!sharing?.qualityLabel.isNullOrBlank()) append(" · ${sharing.qualityLabel}")
                        if (latencyMs > 0) append(" · 延迟 ${latencyMs}ms")
                        if (state.reconnecting) append(" · 重连中")
                    }
                    Text(text = meta, style = MaterialTheme.typography.bodyMedium, color = TvPalette.OnInkMuted)
                    if (diagLine != null) {
                        Text(
                            text = diagLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = TvPalette.OnInkMuted.copy(alpha = 0.62f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = "按确认键调出菜单 · 返回键关闭",
                    style = MaterialTheme.typography.labelMedium,
                    color = TvPalette.OnInkMuted.copy(alpha = 0.7f),
                )
            }
        }

        // 底部 TV 悬浮磨砂影院控制坞 + 快捷聊天 / 画质 / 画幅子面板
        AnimatedVisibility(
            visible = osdVisible,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))))
                    .padding(horizontal = 32.dp, vertical = 20.dp),
            ) {
                androidx.compose.material3.Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = TvPalette.InkGlass,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    ) {
                        AnimatedContent(
                            targetState = subPanel,
                            transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                            label = "tvSubPanel",
                        ) { panel ->
                            when (panel) {
                                TvSubPanel.NONE -> Spacer(Modifier.height(0.dp))
                                TvSubPanel.QUICK_CHAT -> {
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 14.dp),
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
                                }
                                TvSubPanel.QUALITY -> {
                                    val curLabel = sharing?.qualityLabel.orEmpty()
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 14.dp),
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
                                TvSubPanel.SCALE -> {
                                    Column(
                                        modifier = Modifier.padding(bottom = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                        ) {
                                            items(TvScaleMode.entries) { mode ->
                                                TvActionChip(
                                                    label = mode.label,
                                                    selected = scaleMode == mode,
                                                    onClick = {
                                                        scaleMode = mode
                                                        if (mode == TvScaleMode.AUTO_CROP) autoCropTrigger++
                                                        osdPing++
                                                    },
                                                    modifier = if (mode == TvScaleMode.entries.first()) Modifier.focusRequester(subPanelFocus) else Modifier,
                                                )
                                            }
                                        }
                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                        ) {
                                            items(TV_ZOOM_PRESETS) { pct ->
                                                TvActionChip(
                                                    label = "$pct%",
                                                    selected = zoomPercent == pct,
                                                    onClick = {
                                                        zoomPercent = pct
                                                        osdPing++
                                                    },
                                                )
                                            }
                                        }
                                        Text(
                                            text = scaleMode.hint,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TvPalette.OnInkMuted.copy(alpha = 0.72f),
                                        )
                                    }
                                }
                            }
                        }

                val dockChipPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 操作区可横向滚动并预留四周焦点放大安全区，避免 1.06× 落焦态边缘被容器裁切；
                    // 文案保持紧凑，标准 960dp TV 上 6 个按钮一屏完整展示。
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvActionChip(
                            label = "聊天",
                            icon = Icons.Rounded.ChatBubbleOutline,
                            selected = subPanel == TvSubPanel.QUICK_CHAT,
                            padding = dockChipPadding,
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
                            padding = dockChipPadding,
                            onClick = {
                                subPanel = if (subPanel == TvSubPanel.QUALITY) TvSubPanel.NONE else TvSubPanel.QUALITY
                                osdPing++
                            },
                        )
                        TvActionChip(
                            label = buildString {
                                append(scaleMode.label)
                                if (zoomPercent != 100) append(" $zoomPercent%")
                            },
                            icon = Icons.Rounded.AspectRatio,
                            selected = subPanel == TvSubPanel.SCALE,
                            padding = dockChipPadding,
                            onClick = {
                                subPanel = if (subPanel == TvSubPanel.SCALE) TvSubPanel.NONE else TvSubPanel.SCALE
                                osdPing++
                            },
                        )
                        val modeLabel = when (prefs.displayMode) {
                            MessageDisplayMode.LIVE -> "直播"
                            MessageDisplayMode.DANMAKU -> "弹幕"
                            MessageDisplayMode.OFF -> "纯净"
                        }
                        TvActionChip(
                            label = modeLabel,
                            icon = Icons.Rounded.Subtitles,
                            padding = dockChipPadding,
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
                            padding = dockChipPadding,
                            onClick = {
                                muted = !muted
                                onSetMuted(muted)
                                osdPing++
                            },
                        )
                    }
                    TvActionChip(
                        label = "退出",
                        icon = Icons.AutoMirrored.Rounded.ExitToApp,
                        padding = dockChipPadding,
                        onClick = onLeave,
                    )
                }
            }
                }
            }
        }
    }

    if (customChatOpen) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = closeOverlays,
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
                        closeOverlays()
                    },
                    enabled = text.isNotBlank(),
                ) { Text("发送", color = TvPalette.Amber) }
            },
            dismissButton = {
                TextButton(onClick = closeOverlays) { Text("取消") }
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
        // 聊天窗口只保留最近 200 条；离开列表的 id 不再参与淡出计算，避免长时间播放后无限增长。
        val alive = messages.mapTo(HashSet(messages.size)) { it.id }
        seenAt.keys.retainAll(alive)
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
        // 只记住仍在聊天窗口里的 id；否则长时间播放后集合会无限累积。
        val alive = messages.mapTo(HashSet(messages.size)) { it.id }
        seen.retainAll(alive)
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

    val hasItems = items.isNotEmpty()
    LaunchedEffect(hasItems) {
        if (!hasItems) return@LaunchedEffect
        while (true) { withFrameNanos { frame = it } }
    }

    LaunchedEffect(speed, size.width, hasItems) {
        if (!hasItems) return@LaunchedEffect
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
