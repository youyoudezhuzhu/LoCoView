package com.jzh.locoview.feature.player

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.media.renderer.AspectRatioCalc
import com.jzh.locoview.media.renderer.AspectRatioMode
import com.jzh.locoview.sync.multidevice.SyncMode
import kotlinx.coroutines.delay

/**
 * 观影界面（docs/UI_DESIGN.md §5 / PRODUCT_REQUIREMENTS §13）。
 *
 * ## 设计要点
 *
 * - **画面是主角**：控制层默认在 3 秒后自动淡出，任何点击都能呼出/隐藏；
 * - **顶部信息只占一行**：房间名 · 在线人数 · 实际画质，全部来自参数，不硬编码；
 * - **右侧竖排操作**：留言模式、音量/静音、画面比例、全屏、成员、同步模式、退出；
 * - **底部输入框**用 `imePadding()`，输入法弹出时视频区被压缩而不是被盖住。
 *
 * ## 为什么"纯函数式"
 *
 * 所有状态都由参数传入、事件都用 lambda 回传：这样这个 Composable 不依赖 ViewModel，
 * 可以直接 @Preview，也便于将来做 UI 测试。真正的状态机在 app 层的 PlayerViewModel。
 *
 * ## 画面比例
 *
 * 一律走 [AspectRatioCalc.compute]（media:renderer 的唯一实现），默认 [AspectRatioMode.FIT]。
 * **绝不**用 `ContentScale` 之类会拉伸的写法：屏幕共享的画面宽高比任选，
 * 拉伸会让人脸变形，这比留黑边难看得多。
 */
@Composable
fun PlayerScreen(
    roomName: String,
    onlineCount: Int,
    /** 实际画质标签，来自 SharingState.qualityLabel（真实值，不是配置值）。 */
    qualityLabel: String,
    /** 是否正在接收媒体流。false 时显示"等共享者开始"而不是黑屏。 */
    streamActive: Boolean,
    messages: List<ChatMessage>,
    selfId: UserId?,
    messageMode: MessageDisplayMode,
    onMessageModeChange: (MessageDisplayMode) -> Unit,
    danmakuSettings: DanmakuSettings,
    volume: Float,
    muted: Boolean,
    onVolumeChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    aspectRatioMode: AspectRatioMode,
    onAspectRatioModeChange: (AspectRatioMode) -> Unit,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    syncMode: SyncMode,
    onSyncModeChange: (SyncMode) -> Unit,
    onOpenMembers: () -> Unit,
    onExit: () -> Unit,
    onSendMessage: (String) -> Unit,
    /** 视频 Surface 就绪/销毁回调，接到 VideoDecoder.SurfaceProvider。 */
    onSurfaceAvailable: (Surface?) -> Unit,
    modifier: Modifier = Modifier,
    /** 视频原始宽高（来自编码器上报的真实值）。0 表示还没收到首帧。 */
    videoWidth: Int = 0,
    videoHeight: Int = 0,
) {
    // 视频区的无障碍描述：读屏用户需要知道"这是一块画面"而不是一个普通按钮。
    val videoAreaDescription = stringResource(R.string.player_video_area)

    // 控制层可见性与自动隐藏。
    var controlsVisible by rememberSaveable { mutableStateOf(true) }
    // 输入框是否获得焦点。打字时必须暂停自动隐藏，否则用户打一半面板就消失了。
    var composerFocused by remember { mutableStateOf(false) }
    // 每次交互都重置计时：用一个自增的"交互序号"作为 LaunchedEffect 的 key，
    // 比手写 Handler 更符合 Compose 的声明式模型，也不会泄漏回调。
    var interactionTick by remember { mutableStateOf(0) }

    LaunchedEffect(controlsVisible, interactionTick, composerFocused) {
        // 不可见时不需要计时；输入中也不隐藏（见 UI_DESIGN §6「输入法弹出不破坏布局」）。
        if (!controlsVisible || composerFocused) return@LaunchedEffect
        // 3 秒后自动隐藏（UI_DESIGN §5.1「3s 后淡出」）。
        delay(CONTROLS_AUTO_HIDE_MS)
        controlsVisible = false
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // ---- 视频区 + 点击手势 ----
        Box(
            modifier = Modifier
                .fillMaxSize()
                // 无波纹的点击：观影时整块画面都是热区，波纹会让画面闪一下很难看。
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    controlsVisible = !controlsVisible
                    interactionTick++
                },
        ) {
            VideoSurface(
                videoWidth = videoWidth,
                videoHeight = videoHeight,
                aspectRatioMode = aspectRatioMode,
                onSurfaceAvailable = onSurfaceAvailable,
                // SurfaceView 对 TalkBack 是不可见的（它不在 Compose 的语义树里），
                // 所以必须给外层 Box 一个 description，否则读屏用户只知道"点击区域"。
                modifier = Modifier
                    .fillMaxSize()
                    .semantics {
                        contentDescription = videoAreaDescription
                    },
            )
            if (!streamActive) {
                WaitingForStream(modifier = Modifier.align(Alignment.Center))
            }
        }

        // ---- 留言覆盖层（不受控制层显隐影响）----
        when (messageMode) {
            MessageDisplayMode.LIVE -> LiveChatOverlay(
                messages = messages,
                selfId = selfId,
                modifier = Modifier
                    // 横竖屏都放左下角：设计稿只画了横屏，但竖屏若改到顶部会盖住
                    // 画面主体（竖屏时视频居中占据大部分高度），底部反而更空。
                    .align(Alignment.BottomStart)
                    // 底部留出输入条的高度，否则最后一条会被输入框压住。
                    .padding(start = 16.dp, bottom = COMPOSER_RESERVED_HEIGHT),
            )
            MessageDisplayMode.DANMAKU -> DanmakuOverlay(
                messages = messages,
                settings = danmakuSettings,
                modifier = Modifier.fillMaxSize(),
            )
            MessageDisplayMode.OFF -> Unit
        }

        // ---- 控制层 ----
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(tween(CONTROLS_ANIM_MS)),
            exit = fadeOut(tween(CONTROLS_ANIM_MS)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize()) {
                // 顶部与底部用极淡的纵向压暗，让白字在亮画面上可读。
                // 这是**渐变唯一的合法用途**（保证可读性），不是装饰（UI_DESIGN §1 禁止廉价渐变）。
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp)
                        .background(PlayerChrome.scrim.copy(alpha = 0.55f)),
                )

                PlayerTopBar(
                    roomName = roomName,
                    onlineCount = onlineCount,
                    qualityLabel = qualityLabel,
                    streamActive = streamActive,
                    messageMode = messageMode,
                    onMessageModeChange = onMessageModeChange,
                    onExit = onExit,
                    onOpenMembers = onOpenMembers,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .safeDrawingPadding(),
                )

                PlayerSideActions(
                    volume = volume,
                    muted = muted,
                    onVolumeChange = onVolumeChange,
                    onToggleMute = onToggleMute,
                    aspectRatioMode = aspectRatioMode,
                    onAspectRatioModeChange = onAspectRatioModeChange,
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = onToggleFullscreen,
                    syncMode = syncMode,
                    onSyncModeChange = onSyncModeChange,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .safeDrawingPadding()
                        .padding(end = 8.dp),
                )
                // 底部输入框：imePadding 让输入法弹出时整块面板上移，不遮挡视频。
                ComposerBar(
                    onSend = { text ->
                        onSendMessage(text)
                        interactionTick++
                    },
                    onInteraction = { interactionTick++ },
                    onFocusChange = { focused ->
                        composerFocused = focused
                        // 聚焦时确保控制层可见（用户可能是在隐藏态直接点输入区）。
                        if (focused) controlsVisible = true
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .imePadding()
                        .safeDrawingPadding(),
                )
            }
        }
    }
}

/**
 * 视频画面。
 *
 * 用 [SurfaceView] 而不是 TextureView：SurfaceView 走独立的硬件合成层，
 * 解码器可以直接把 Buffer 送进它的 Surface，不需要 GPU 拷贝（PRODUCT_REQUIREMENTS §8.1
 * 明确要求避免不必要的 CPU/GPU 像素搬运）。代价是它不在 Compose 的图层树里，
 * 所以**不能**对它做 alpha/旋转/裁剪动画——控制层的淡入淡出也因此必须放在
 * AndroidView 的兄弟节点上，而不是包住它。
 *
 * 画面比例严格走 [AspectRatioCalc.compute]，把算出的像素尺寸换算成 dp 后
 * 用 `Modifier.size` 施加——这是 Compose 里唯一可靠的尺寸控制方式。
 * （改 `view.layoutParams` 不行：AndroidView 的测量由 Compose 负责，
 * 手动改 layoutParams 会被下一次测量覆盖，表现为"比例设置点了没反应"。）
 * 位置靠 Box 的 Center 对齐，不做矩阵缩放、不做 setScaleX —— 拉伸会让人脸变形。
 */
@Composable
private fun VideoSurface(
    videoWidth: Int,
    videoHeight: Int,
    aspectRatioMode: AspectRatioMode,
    onSurfaceAvailable: (Surface?) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val containerW = constraints.maxWidth
        val containerH = constraints.maxHeight

        // 视频尺寸未知（还没收到首帧）时按容器原样占满，不做任何推导。
        val target = if (videoWidth > 0 && videoHeight > 0) {
            AspectRatioCalc.compute(
                containerWidth = containerW,
                containerHeight = containerH,
                videoWidth = videoWidth,
                videoHeight = videoHeight,
                mode = aspectRatioMode,
            )
        } else {
            AspectRatioCalc.Size(containerW, containerH)
        }

        // px → dp：Modifier.size 只接受 Dp，而 AspectRatioCalc 的输入输出都是 px。
        val density = LocalDensity.current
        val targetWidthDp = with(density) { target.width.toDp() }
        val targetHeightDp = with(density) { target.height.toDp() }

        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            onSurfaceAvailable(holder.surface)
                        }

                        override fun surfaceChanged(
                            holder: SurfaceHolder,
                            format: Int,
                            width: Int,
                            height: Int,
                        ) = Unit

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            // 必须先置空再让 Surface 被系统回收：
                            // 解码器如果还持有已失效的 Surface，下一帧会抛 IllegalStateException。
                            onSurfaceAvailable(null)
                        }
                    })
                }
            },
            // 尺寸完全由 Compose 的测量决定，update 里不再碰 layoutParams。
            modifier = Modifier.size(targetWidthDp, targetHeightDp),
        )
    }
}

/** 还没开始接收媒体流时的占位：明确的文案 + 转圈，而不是一块纯黑让人以为卡死。 */
@Composable
private fun WaitingForStream(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            color = MaterialTheme.colorScheme.primary,
            strokeWidth = 2.dp,
            modifier = Modifier.size(28.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.player_waiting_stream),
            style = MaterialTheme.typography.bodyMedium,
            color = PlayerChrome.onScrim,
        )
    }
}

/**
 * 顶部一行：退出 + 房间名 + 人数 + 实际画质 + 留言模式 + 成员。
 *
 * 留言模式三档放在顶栏右侧而不是塞进竖排动作栏：
 * 它是一个**分段状态**而非开关，SegmentedButton 需要横向空间；
 * 竖排里放三个横排按钮会显得很挤，而且与"点一下切换"的图标按钮语义冲突。
 */
@Composable
private fun PlayerTopBar(
    roomName: String,
    onlineCount: Int,
    qualityLabel: String,
    streamActive: Boolean,
    messageMode: MessageDisplayMode,
    onMessageModeChange: (MessageDisplayMode) -> Unit,
    onExit: () -> Unit,
    onOpenMembers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerIconButton(
            icon = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.player_exit),
            onClick = onExit,
        )
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = roomName,
                style = MaterialTheme.typography.titleMedium,
                color = PlayerChrome.onScrim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.player_online, onlineCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = PlayerChrome.secondaryOnScrim,
                )
                Text(
                    text = " $PLAYER_META_SEPARATOR ",
                    style = MaterialTheme.typography.labelMedium,
                    color = PlayerChrome.secondaryOnScrim,
                )
                // 画质标签只在真的在推流时显示：未共享时显示"准备中"会误导。
                Text(
                    text = if (streamActive) {
                        stringResource(R.string.player_quality_actual, qualityLabel)
                    } else {
                        stringResource(R.string.player_waiting_stream)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        MessageModeSwitcher(mode = messageMode, onModeChange = onMessageModeChange)
        Spacer(Modifier.width(4.dp))
        PlayerIconButton(
            icon = Icons.Rounded.People,
            contentDescription = stringResource(R.string.player_members),
            onClick = onOpenMembers,
        )
    }
}

/**
 * 右侧竖排操作。
 *
 * 顺序按使用频率自上而下：留言模式（最常改）→ 音量 → 画面比例 → 全屏 → 同步模式 → 退出。
 * 每个按钮之间留 4dp：48dp 触控目标本身已足够，再加间距会让竖排长得像梯子。
 */
@Composable
private fun PlayerSideActions(
    volume: Float,
    muted: Boolean,
    onVolumeChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    aspectRatioMode: AspectRatioMode,
    onAspectRatioModeChange: (AspectRatioMode) -> Unit,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    syncMode: SyncMode,
    onSyncModeChange: (SyncMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showAspectMenu by remember { mutableStateOf(false) }
    var showSyncMenu by remember { mutableStateOf(false) }
    var showVolume by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 音量：展开成横向滑杆，收起时只是一个图标。
        PlayerIconButton(
            icon = if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
            contentDescription = stringResource(R.string.player_volume),
            onClick = { showVolume = !showVolume },
            highlighted = showVolume,
        )
        AnimatedVisibility(
            visible = showVolume,
            enter = fadeIn(tween(CONTROLS_ANIM_MS)),
            exit = fadeOut(tween(CONTROLS_ANIM_MS)),
        ) {
            PlayerVolumeControl(
                volume = volume,
                muted = muted,
                onVolumeChange = onVolumeChange,
                onToggleMute = onToggleMute,
            )
        }

        // 画面比例：三档固定，用下拉菜单展示当前选中项。
        Box {
            PlayerIconButton(
                icon = Icons.Rounded.AspectRatio,
                contentDescription = stringResource(R.string.player_aspect),
                onClick = { showAspectMenu = true },
            )
            PlayerOptionMenu(
                expanded = showAspectMenu,
                options = AspectRatioMode.entries.map { mode ->
                    PlayerMenuOption(
                        key = mode.name,
                        label = aspectRatioLabel(mode),
                        selected = mode == aspectRatioMode,
                    )
                },
                onDismissRequest = { showAspectMenu = false },
                onSelect = { key ->
                    showAspectMenu = false
                    // fromName 会把非法值回落到默认 FIT，这里不需要额外的空判断。
                    onAspectRatioModeChange(AspectRatioMode.fromName(key))
                },
            )
        }

        PlayerIconButton(
            icon = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
            contentDescription = stringResource(
                if (isFullscreen) R.string.player_exit_fullscreen else R.string.player_fullscreen,
            ),
            onClick = onToggleFullscreen,
            highlighted = isFullscreen,
        )

        Box {
            PlayerIconButton(
                icon = Icons.Rounded.SyncAlt,
                contentDescription = stringResource(R.string.player_sync_mode),
                onClick = { showSyncMenu = true },
            )
            PlayerOptionMenu(
                expanded = showSyncMenu,
                options = SyncMode.entries.map { mode ->
                    PlayerMenuOption(
                        key = mode.name,
                        label = syncModeLabel(mode),
                        selected = mode == syncMode,
                    )
                },
                onDismissRequest = { showSyncMenu = false },
                onSelect = { key ->
                    showSyncMenu = false
                    onSyncModeChange(SyncMode.fromName(key))
                },
            )
        }
    }
}

/**
 * 底部输入条。
 *
 * 草稿留在组件内部（`rememberSaveable`）：草稿不是房间状态，上报给业务层只会让
 * 状态机变复杂；发送时才把最终文本交出去（与房间等待页的处理一致）。
 */
@Composable
private fun ComposerBar(
    onSend: (String) -> Unit,
    onInteraction: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by rememberSaveable { mutableStateOf("") }

    // 超长输入本地就截断，避免发出去被服务端丢掉（与 ChatMessage.MAX_TEXT_LENGTH 对齐）。
    val canSend = draft.isNotBlank()

    Row(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextField(
            value = draft,
            onValueChange = {
                draft = it.take(ChatMessage.MAX_TEXT_LENGTH)
                onInteraction()
            },
            modifier = Modifier
                .weight(1f)
                // 用 onFocusChanged 而不是自己维护一个 focused 状态：
                // TextField 的焦点由系统管理（点击、返回键、键盘收起都会改），
                // 自己记一份必然与真实焦点不同步，导致自动隐藏的暂停逻辑失效。
                .onFocusChanged { state -> onFocusChange(state.isFocused) },
            placeholder = {
                Text(
                    text = stringResource(R.string.chat_input_hint),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            textStyle = MaterialTheme.typography.bodyMedium,
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = PlayerChrome.scrim,
                unfocusedContainerColor = PlayerChrome.scrim,
                focusedTextColor = PlayerChrome.onScrim,
                unfocusedTextColor = PlayerChrome.onScrim,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                cursorColor = MaterialTheme.colorScheme.primary,
                focusedPlaceholderColor = PlayerChrome.secondaryOnScrim,
                unfocusedPlaceholderColor = PlayerChrome.secondaryOnScrim,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(
                onSend = {
                    if (canSend) {
                        onSend(draft.trim())
                        draft = ""
                    }
                },
            ),
        )
        Spacer(Modifier.width(8.dp))
        PlayerIconButton(
            icon = Icons.AutoMirrored.Rounded.Send,
            contentDescription = stringResource(R.string.chat_send),
            onClick = {
                if (canSend) {
                    onSend(draft.trim())
                    draft = ""
                }
            },
            enabled = canSend,
            tint = if (canSend) MaterialTheme.colorScheme.primary else PlayerChrome.secondaryOnScrim,
        )
    }

}

/** 3 秒自动隐藏（UI_DESIGN §5.1）。 */
private const val CONTROLS_AUTO_HIDE_MS = 3_000L

/** 底部输入条（含内边距）的预留高度，直播留言浮层据此避让。 */
private val COMPOSER_RESERVED_HEIGHT = 72.dp

/** 控制层动画时长，取 UI_DESIGN §1 的 180–240ms 区间中值。 */
private const val CONTROLS_ANIM_MS = 200

// ---------------------------------------------------------------------------
// 预览
// ---------------------------------------------------------------------------

private fun previewPlayerMessages(): List<ChatMessage> = listOf(
    ChatMessage(
        id = "p1",
        senderId = UserId("u-panda"),
        senderNickname = "安静的放映员",
        senderAvatar = "🐼",
        text = "这段好好笑",
        sentAtMs = 1_000L,
    ),
    ChatMessage(
        id = "p2",
        senderId = UserId("u-fox"),
        senderNickname = "阿狸",
        senderAvatar = "🦊",
        text = "哈哈",
        sentAtMs = 1_100L,
    ),
    ChatMessage(
        id = "p3",
        senderId = UserId("u-cat"),
        senderNickname = "小猫",
        senderAvatar = "🐱",
        text = "😂",
        sentAtMs = 1_200L,
        isReaction = true,
    ),
)

/**
 * 横屏预览（默认形态）。
 *
 * 控制层在预览里必须可见，否则 Preview 里只看得到一块黑底——
 * 所以预览直接传 `messageMode = LIVE` 并且不触发自动隐藏；
 * 想看控制层隐藏态请参考 [PlayerScreenLandscape] 之外的竖屏预览。
 */
@Preview(
    name = "观影 · 横屏（直播留言）",
    widthDp = 800,
    heightDp = 400,
    showBackground = true,
)
@Composable
private fun PlayerScreenLandscapePreview() {
    PlayerPreviewSurface {
        PlayerScreen(
            roomName = "周末观影",
            onlineCount = 4,
            qualityLabel = "超清 1080P60",
            streamActive = true,
            messages = previewPlayerMessages(),
            selfId = UserId("u-fox"),
            messageMode = MessageDisplayMode.LIVE,
            onMessageModeChange = {},
            danmakuSettings = previewDanmakuSettings(),
            volume = 0.7f,
            muted = false,
            onVolumeChange = {},
            onToggleMute = {},
            aspectRatioMode = AspectRatioMode.FIT,
            onAspectRatioModeChange = {},
            isFullscreen = true,
            onToggleFullscreen = {},
            syncMode = SyncMode.SYNC,
            onSyncModeChange = {},
            onOpenMembers = {},
            onExit = {},
            onSendMessage = {},
            // 预览里没有真实解码器：传空回调即可，AndroidView 仍会分配 SurfaceView。
            onSurfaceAvailable = {},
            videoWidth = 1920,
            videoHeight = 1080,
        )
    }
}

/** 竖屏预览：视频居中，下方聊天 + 输入框（UI_DESIGN §5.4）。 */
@Preview(
    name = "观影 · 竖屏（弹幕）",
    widthDp = 400,
    heightDp = 820,
    showBackground = true,
)
@Composable
private fun PlayerScreenPortraitPreview() {
    PlayerPreviewSurface {
        PlayerScreen(
            roomName = "周末观影",
            onlineCount = 2,
            qualityLabel = "高清 1080P",
            streamActive = true,
            messages = previewPlayerMessages(),
            selfId = null,
            messageMode = MessageDisplayMode.DANMAKU,
            onMessageModeChange = {},
            danmakuSettings = previewDanmakuSettings().copy(showNickname = true),
            volume = 0.35f,
            muted = true,
            onVolumeChange = {},
            onToggleMute = {},
            aspectRatioMode = AspectRatioMode.FIT,
            onAspectRatioModeChange = {},
            isFullscreen = false,
            onToggleFullscreen = {},
            syncMode = SyncMode.REALTIME,
            onSyncModeChange = {},
            onOpenMembers = {},
            onExit = {},
            onSendMessage = {},
            onSurfaceAvailable = {},
            videoWidth = 1080,
            videoHeight = 2400,
        )
    }
}

/** 未开始共享的空状态：确认"没有流"不会被画成一块黑屏。 */
@Preview(
    name = "观影 · 等待共享者",
    widthDp = 800,
    heightDp = 400,
    showBackground = true,
)
@Composable
private fun PlayerScreenWaitingPreview() {
    PlayerPreviewSurface {
        PlayerScreen(
            roomName = "周末观影",
            onlineCount = 1,
            qualityLabel = "",
            streamActive = false,
            messages = emptyList(),
            selfId = null,
            messageMode = MessageDisplayMode.OFF,
            onMessageModeChange = {},
            danmakuSettings = previewDanmakuSettings(),
            volume = 1f,
            muted = false,
            onVolumeChange = {},
            onToggleMute = {},
            aspectRatioMode = AspectRatioMode.FIT,
            onAspectRatioModeChange = {},
            isFullscreen = false,
            onToggleFullscreen = {},
            syncMode = SyncMode.STABLE,
            onSyncModeChange = {},
            onOpenMembers = {},
            onExit = {},
            onSendMessage = {},
            onSurfaceAvailable = {},
        )
    }
}
