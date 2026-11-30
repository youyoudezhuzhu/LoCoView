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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeMute
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.jzh.locoview.core.design.LcColor
import com.jzh.locoview.core.design.LcMotion
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.LcSurface
import com.jzh.locoview.core.design.LiveDot
import com.jzh.locoview.core.design.onSurfaceFaintCompat
import com.jzh.locoview.core.design.onSurfaceGhostCompat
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
 * ## 视觉：沉浸式暗场
 *
 * 视频区是**真正的纯黑**（唯一允许用 `Color.Black` 的地方——画面两侧的黑边必须
 * 和画面本身无缝，任何"深石板"色都会在中间露出一条色带）。控件浮在画面上，
 * 一律"半透明面 + 发丝描边"，不做实心大色块：观影时大面积亮色会直接把人从
 * 剧情里拽出来。**全屏只有发送键**用实心强调色（设计系统的 5% 强调色预算）。
 *
 * 顶部信息胶囊与底部输入条都取 [LcSurface.chrome]，形状、描边、透明度完全一致，
 * 于是"上面一个条、下面一个条"看起来是同一套语言，而不是两个凑出来的控件。
 *
 * ## 交互
 *
 * - 控制层默认 3 秒后自动淡出，点画面呼出/隐藏（UI_DESIGN §5.1）；
 * - 输入框聚焦时**暂停**自动隐藏，否则用户打一半面板就消失（§6「输入法弹出不破坏布局」）;
 * - 底部输入条用 `imePadding()`，输入法弹出时整块面板上移而不是被盖住；
 * - 右侧竖排操作按使用频率自上而下：留言模式 → 音量 → 静音 → 比例 → 全屏 → 同步。
 *
 * ## 横屏 / 竖屏
 *
 * 横屏视频占满整屏，信息与操作浮在上面（§5.1）。
 * 竖屏视频占上方一条、居中留黑，下方是留言列表 + 输入条（§5.4）——
 * 竖屏把留言压在画面上会同时毁掉画面和可读性，所以改成上下分区。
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
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // 竖屏判定用宽高比而不是 Configuration.orientation：折叠屏/分屏下
            // Configuration 可能滞后一帧，而实际可用区域是当场就知道的。
            val isPortrait = maxWidth < maxHeight

            // 点画面任何地方都呼出/隐藏控制层。无波纹：观影时整块画面都是热区，
            // 波纹会让画面闪一下，很难看。
            val toggleControls: () -> Unit = {
                controlsVisible = !controlsVisible
                interactionTick++
            }

            if (isPortrait) {
                Column(Modifier.fillMaxSize()) {
                    VideoStage(
                        videoWidth = videoWidth,
                        videoHeight = videoHeight,
                        aspectRatioMode = aspectRatioMode,
                        onSurfaceAvailable = onSurfaceAvailable,
                        streamActive = streamActive,
                        onClick = toggleControls,
                        videoAreaDescription = videoAreaDescription,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(PORTRAIT_VIDEO_WEIGHT),
                    ) {
                        // 竖屏只有弹幕压在画面上：直播留言在下方列表里，不抢画面。
                        if (messageMode == MessageDisplayMode.DANMAKU) {
                            DanmakuOverlay(
                                messages = messages,
                                settings = danmakuSettings,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    PortraitChatPanel(
                        messages = messages,
                        selfId = selfId,
                        messageMode = messageMode,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(PORTRAIT_CHAT_WEIGHT),
                    )
                }
            } else {
                VideoStage(
                    videoWidth = videoWidth,
                    videoHeight = videoHeight,
                    aspectRatioMode = aspectRatioMode,
                    onSurfaceAvailable = onSurfaceAvailable,
                    streamActive = streamActive,
                    onClick = toggleControls,
                    videoAreaDescription = videoAreaDescription,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    when (messageMode) {
                        MessageDisplayMode.LIVE -> LiveChatOverlay(
                            messages = messages,
                            selfId = selfId,
                            modifier = Modifier
                                // 左下角：横屏时视线习惯先看画面中心，左下是"余光可及"
                                // 又不挡主体的位置。
                                .align(Alignment.BottomStart)
                                // 底部留出输入条的高度，否则最后一条会被输入框压住。
                                .padding(
                                    start = LcSpace.lg,
                                    bottom = COMPOSER_RESERVED_HEIGHT,
                                ),
                        )
                        MessageDisplayMode.DANMAKU -> DanmakuOverlay(
                            messages = messages,
                            settings = danmakuSettings,
                            modifier = Modifier.fillMaxSize(),
                        )
                        MessageDisplayMode.OFF -> Unit
                    }
                }
            }

            // ---- 控制层（淡入淡出，不重建内容）----
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(tween(LcMotion.STANDARD_MS)),
                exit = fadeOut(tween(LcMotion.STANDARD_MS)),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(Modifier.fillMaxSize()) {
                    // 顶部与底部极淡的纵向压暗：唯一的合法渐变用途——
                    // 保证白字在亮画面上可读（UI_DESIGN §1 禁止廉价装饰渐变）。
                    // 竖屏的底部是留言面板而不是画面，压暗它只会让留言变灰，
                    // 所以竖屏只在顶部压暗。
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(TOP_SCRIM_HEIGHT)
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(LcColor.scrim, Color.Transparent)
                                )
                            ),
                    )
                    if (!isPortrait) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(BOTTOM_SCRIM_HEIGHT)
                                .align(Alignment.BottomCenter)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, LcColor.scrim)
                                    )
                                ),
                        )
                    }

                    PlayerTopBar(
                        roomName = roomName,
                        onlineCount = onlineCount,
                        qualityLabel = qualityLabel,
                        streamActive = streamActive,
                        onExit = onExit,
                        onOpenMembers = onOpenMembers,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .safeDrawingPadding(),
                    )

                    if (isPortrait) {
                        // 竖屏：一排横向操作（可横向滚动，窄屏也不会挤爆），
                        // 上面是输入条。竖排侧栏在竖屏会盖住画面，不用。
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(
                                        start = LcSpace.md,
                                        end = LcSpace.md,
                                        bottom = LcSpace.xs,
                                    ),
                                horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MessageModeSwitcher(
                                    mode = messageMode,
                                    onModeChange = onMessageModeChange,
                                )
                                PlayerPlaybackActions(
                                    vertical = false,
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
                                )
                            }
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
                                    .fillMaxWidth()
                                    .padding(horizontal = LcSpace.md, vertical = LcSpace.sm)
                                    .imePadding()
                                    .safeDrawingPadding(),
                            )
                        }
                    } else {
                        // 横屏：右侧一条竖排操作栏，底部一条输入栏。
                        //
                        // 整列可竖向滚动：横屏矮屏（例如 400dp 高的分屏窗口）里
                        // 所有控件竖着排会超过一屏，不可滚动就等于"下面的按钮消失"。
                        Column(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .safeDrawingPadding()
                                // 底部留出输入条：侧栏与输入条都在控制层里，
                                // 不留会让最下面那个按钮被输入条压住（点不到）。
                                .padding(
                                    end = LcSpace.sm,
                                    top = LcSpace.sm,
                                    bottom = COMPOSER_RESERVED_HEIGHT,
                                ),
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            // 留言三档放竖排侧栏而不是顶栏：横屏顶栏已经被
                            // 房间名/人数/画质/成员占满，再塞三个横向分段按钮会挤掉房间名。
                            MessageModeRail(
                                mode = messageMode,
                                onModeChange = onMessageModeChange,
                            )
                            Spacer(Modifier.height(LcSpace.xs))
                            PlayerPlaybackActions(
                                vertical = true,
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
                            )
                        }
                        ComposerBar(
                            onSend = { text ->
                                onSendMessage(text)
                                interactionTick++
                            },
                            onInteraction = { interactionTick++ },
                            onFocusChange = { focused ->
                                composerFocused = focused
                                if (focused) controlsVisible = true
                            },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = LcSpace.md, vertical = LcSpace.sm)
                                .imePadding()
                                .safeDrawingPadding(),
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 视频区
// ---------------------------------------------------------------------------

/**
 * 视频舞台：画面 + 未开播占位 + 压在画面上的浮层。
 *
 * [overlay] 放在 SurfaceView 的兄弟节点上，而不是包住它：SurfaceView 走独立的
 * 硬件合成层，不在 Compose 的图层树里，任何 alpha/旋转/裁剪动画对它都无效。
 */
@Composable
private fun VideoStage(
    videoWidth: Int,
    videoHeight: Int,
    aspectRatioMode: AspectRatioMode,
    onSurfaceAvailable: (Surface?) -> Unit,
    streamActive: Boolean,
    onClick: () -> Unit,
    videoAreaDescription: String,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    Box(
        modifier = modifier
            // 无波纹的点击：观影时整块画面都是热区（见 PlayerScreen 里的说明）。
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        VideoSurface(
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            aspectRatioMode = aspectRatioMode,
            onSurfaceAvailable = onSurfaceAvailable,
            // SurfaceView 对 TalkBack 是不可见的（它不在 Compose 的语义树里），
            // 所以必须给外层 Box 一个 description，否则读屏用户只知道"有个点击区域"。
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = videoAreaDescription },
        )
        if (!streamActive) {
            WaitingForStream(modifier = Modifier.align(Alignment.Center))
        }
        overlay()
    }
}

/**
 * 视频画面。
 *
 * 用 [SurfaceView] 而不是 TextureView：SurfaceView 走独立的硬件合成层，
 * 解码器可以直接把 Buffer 送进它的 Surface，不需要 GPU 拷贝（PRODUCT_REQUIREMENTS §8.1
 * 明确要求避免不必要的 CPU/GPU 像素搬运）。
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
        modifier = modifier.padding(LcSpace.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            color = MaterialTheme.colorScheme.primary,
            strokeWidth = 2.dp,
            modifier = Modifier.size(26.dp),
        )
        Spacer(Modifier.height(LcSpace.md))
        Text(
            text = stringResource(R.string.player_waiting_stream),
            style = MaterialTheme.typography.bodyMedium,
            color = LcColor.onSurfaceMuted,
        )
    }
}

// ---------------------------------------------------------------------------
// 顶部
// ---------------------------------------------------------------------------

/**
 * 顶部一行：退出 + 信息胶囊 + 成员。
 *
 * 信息胶囊用 [LcSurface.chrome]：与底部输入条同一材质（同样的半透明面 +
 * 发丝描边 + 胶囊圆角），于是顶部和底部看起来是同一套语言。
 * 房间名 + 人数 + 画质都来自参数，不硬编码；画质给的是**真实**推流质量
 * （`SharingState.qualityLabel`），不是配置期望值。
 *
 * **留言模式不在这里**：横屏顶栏要放房间名/人数/画质/成员，已经占满，
 * 再塞三个横向分段按钮会把房间名挤成省略号。横屏放右侧竖排侧栏
 * （[MessageModeRail]），竖屏放底部操作行（[MessageModeSwitcher]）。
 */
@Composable
private fun PlayerTopBar(
    roomName: String,
    onlineCount: Int,
    qualityLabel: String,
    streamActive: Boolean,
    onExit: () -> Unit,
    onOpenMembers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = LcSpace.md, vertical = LcSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerIconButton(
            icon = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.player_exit),
            onClick = onExit,
        )
        Spacer(Modifier.width(LcSpace.sm))

        LcSurface.chrome(
            modifier = Modifier.weight(1f, fill = false),
            shape = LcShape.pill,
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .padding(horizontal = LcSpace.md, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 共享中的红点是装饰性的（旁边永远有文字说明），
                // 所以用无限呼吸动画不会承载唯一信息，符合设计系统的约束。
                if (streamActive) {
                    LiveDot(size = 6.dp, color = LcColor.live)
                    Spacer(Modifier.width(6.dp))
                }
                Column {
                    Text(
                        text = roomName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.player_online, onlineCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = " $PLAYER_META_SEPARATOR",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceGhostCompat,
                        )
                        // 画质标签只在真的在推流时用强调色显示：未共享时显示"等共享者开始"
                        // 比显示一个"准备中"的假画质诚实。
                        Text(
                            text = if (streamActive) {
                                stringResource(R.string.player_quality_actual, qualityLabel)
                            } else {
                                stringResource(R.string.player_waiting_stream)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (streamActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceFaintCompat
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.width(LcSpace.xs))
        PlayerIconButton(
            icon = Icons.Rounded.People,
            contentDescription = stringResource(R.string.player_members),
            onClick = onOpenMembers,
        )
    }
}

// ---------------------------------------------------------------------------
// 右侧 / 底部操作
// ---------------------------------------------------------------------------

/**
 * 播放类操作：音量（展开为滑杆）、静音、画面比例、全屏、同步模式。
 *
 * 同一个实现出两种排布（[vertical]）：横屏竖排贴右边缘，竖屏横排嵌在底部操作行。
 * 顺序按使用频率：音量最常改，同步模式最少。
 *
 * **音量与静音用不同的图标**：音量 = VolumeUp（点开滑杆），静音 = VolumeMute（一键切）。
 * 上一版两者都画 VolumeUp，用户根本分不清点哪个会展开滑杆、哪个会直接静音。
 */
@Composable
private fun PlayerPlaybackActions(
    vertical: Boolean,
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
    var showVolume by remember { mutableStateOf(false) }

    val volumeButton: @Composable () -> Unit = {
        PlayerIconButton(
            icon = if (muted || volume <= 0f) {
                Icons.AutoMirrored.Rounded.VolumeOff
            } else {
                Icons.AutoMirrored.Rounded.VolumeUp
            },
            contentDescription = stringResource(R.string.player_volume),
            onClick = { showVolume = !showVolume },
            highlighted = showVolume,
        )
    }

    val muteButton: @Composable () -> Unit = {
        PlayerIconButton(
            icon = Icons.AutoMirrored.Rounded.VolumeMute,
            contentDescription = stringResource(
                if (muted) R.string.player_unmute else R.string.player_mute,
            ),
            onClick = onToggleMute,
            highlighted = muted,
        )
    }

    val volumePanel: @Composable () -> Unit = {
        AnimatedVisibility(
            visible = showVolume,
            enter = fadeIn(tween(LcMotion.STANDARD_MS)),
            exit = fadeOut(tween(LcMotion.STANDARD_MS)),
        ) {
            PlayerVolumeControl(
                volume = volume,
                muted = muted,
                onVolumeChange = onVolumeChange,
                onToggleMute = onToggleMute,
            )
        }
    }

    if (vertical) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(LcSpace.xs),
        ) {
            volumeButton()
            muteButton()
            volumePanel()
            PlayerAspectFullscreenSync(
                vertical = true,
                aspectRatioMode = aspectRatioMode,
                onAspectRatioModeChange = onAspectRatioModeChange,
                isFullscreen = isFullscreen,
                onToggleFullscreen = onToggleFullscreen,
                syncMode = syncMode,
                onSyncModeChange = onSyncModeChange,
            )
        }
    } else {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(LcSpace.xs),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LcSpace.xs),
            ) {
                volumeButton()
                muteButton()
                PlayerAspectFullscreenSync(
                    vertical = false,
                    aspectRatioMode = aspectRatioMode,
                    onAspectRatioModeChange = onAspectRatioModeChange,
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = onToggleFullscreen,
                    syncMode = syncMode,
                    onSyncModeChange = onSyncModeChange,
                )
            }
            // 横排时滑杆单独一行：硬塞进同一行会让操作行比窄屏还宽。
            volumePanel()
        }
    }
}

/**
 * 比例 / 全屏 / 同步三个操作。
 *
 * 拆出来是因为横屏（竖排）和竖屏（横排）都要用，而两个下拉菜单的展开状态
 * 必须落在**同一个节点**里，否则切横竖屏时菜单会突然消失。
 */
@Composable
private fun PlayerAspectFullscreenSync(
    vertical: Boolean,
    aspectRatioMode: AspectRatioMode,
    onAspectRatioModeChange: (AspectRatioMode) -> Unit,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    syncMode: SyncMode,
    onSyncModeChange: (SyncMode) -> Unit,
) {
    var showAspectMenu by remember { mutableStateOf(false) }
    var showSyncMenu by remember { mutableStateOf(false) }

    val aspectItem: @Composable () -> Unit = {
        Box {
            PlayerIconButton(
                icon = Icons.Rounded.AspectRatio,
                contentDescription = stringResource(R.string.player_aspect),
                onClick = { showAspectMenu = true },
            )
            PlayerOptionMenu(
                expanded = showAspectMenu,
                options = aspectOptions(aspectRatioMode),
                onDismissRequest = { showAspectMenu = false },
                onSelect = { key ->
                    showAspectMenu = false
                    // fromName 会把非法值回落到默认 FIT，这里不需要额外的空判断。
                    onAspectRatioModeChange(AspectRatioMode.fromName(key))
                },
            )
        }
    }

    val fullscreenItem: @Composable () -> Unit = {
        PlayerIconButton(
            icon = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
            contentDescription = stringResource(
                if (isFullscreen) R.string.player_exit_fullscreen else R.string.player_fullscreen,
            ),
            onClick = onToggleFullscreen,
            highlighted = isFullscreen,
        )
    }

    val syncItem: @Composable () -> Unit = {
        Box {
            PlayerIconButton(
                icon = Icons.Rounded.SyncAlt,
                contentDescription = stringResource(R.string.player_sync_mode),
                onClick = { showSyncMenu = true },
            )
            PlayerOptionMenu(
                expanded = showSyncMenu,
                options = syncOptions(syncMode),
                onDismissRequest = { showSyncMenu = false },
                onSelect = { key ->
                    showSyncMenu = false
                    onSyncModeChange(SyncMode.fromName(key))
                },
            )
        }
    }

    if (vertical) {
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(LcSpace.xs),
        ) {
            aspectItem()
            fullscreenItem()
            syncItem()
        }
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LcSpace.xs),
        ) {
            aspectItem()
            fullscreenItem()
            syncItem()
        }
    }
}

/** 画面比例下拉项。标签在组合期解析（[aspectRatioLabel] 需要 Composable 上下文）。 */
@Composable
private fun aspectOptions(current: AspectRatioMode): List<PlayerMenuOption> =
    AspectRatioMode.entries.map { mode ->
        PlayerMenuOption(
            key = mode.name,
            label = aspectRatioLabel(mode),
            selected = mode == current,
        )
    }

/** 同步模式下拉项。 */
@Composable
private fun syncOptions(current: SyncMode): List<PlayerMenuOption> =
    SyncMode.entries.map { mode ->
        PlayerMenuOption(
            key = mode.name,
            label = syncModeLabel(mode),
            selected = mode == current,
        )
    }

// ---------------------------------------------------------------------------
// 底部输入条
// ---------------------------------------------------------------------------

/**
 * 底部输入条的外壳：把 [PlayerComposer] 与"发送后继续显示控制层"的交互接起来。
 *
 * 视觉（chrome 胶囊 + 实心强调色发送键）在 [PlayerComposer] 里，
 * 与顶部信息胶囊共用同一套材质。
 */
@Composable
private fun ComposerBar(
    onSend: (String) -> Unit,
    onInteraction: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 居中且限宽：横屏平板/大屏上一条横跨 1200dp 的输入条很难看，
    // 也很难判断"字打到哪儿了"。
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        PlayerComposer(
            onSend = onSend,
            onInteraction = onInteraction,
            onFocusChange = onFocusChange,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
        )
    }
}

// ---------------------------------------------------------------------------
// 竖屏留言面板
// ---------------------------------------------------------------------------

/**
 * 竖屏下半屏的留言面板（UI_DESIGN §5.4「下方是聊天列表 + 输入框」）。
 *
 * 与横屏浮层的区别：这里是一块**有边界的面板**（比视频区暗一档 + 顶部发丝线），
 * 因为竖屏时它占的是实打实的版面空间，而不是浮在画面上的一层。
 * 纯净模式给一句说明而不是留白——用户需要知道"是我关了，不是我发了别人看不到"。
 */
@Composable
private fun PortraitChatPanel(
    messages: List<ChatMessage>,
    selfId: UserId?,
    messageMode: MessageDisplayMode,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    // 新消息到达时贴到底部：竖屏列表是正序（旧的在上），不自动滚就等于"新消息看不见"。
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(MaterialTheme.colorScheme.outlineVariant)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LcSpace.lg, vertical = LcSpace.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.player_chat_panel_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            if (messages.isNotEmpty()) {
                Text(
                    text = messages.size.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                )
            }
        }

        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                messageMode == MessageDisplayMode.OFF -> ChatPanelHint(
                    text = stringResource(R.string.player_chat_off_hint),
                    modifier = Modifier.align(Alignment.Center),
                )
                // 弹幕模式在竖屏里同样只压在画面上，面板就空着——
                // 给一句说明，否则用户会以为留言丢了。
                messageMode == MessageDisplayMode.DANMAKU -> ChatPanelHint(
                    text = stringResource(R.string.player_chat_danmaku_hint),
                    modifier = Modifier.align(Alignment.Center),
                )
                messages.isEmpty() -> ChatPanelHint(
                    text = stringResource(R.string.chat_empty_hint),
                    modifier = Modifier.align(Alignment.Center),
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = LcSpace.md,
                        end = LcSpace.md,
                        // 底部留出输入条的高度：输入条是浮层，不占 Column 的空间。
                        bottom = COMPOSER_RESERVED_HEIGHT,
                    ),
                    verticalArrangement = Arrangement.spacedBy(LcSpace.sm),
                ) {
                    items(items = messages, key = { it.id }) { message ->
                        LiveChatRow(
                            message = message,
                            isSelf = message.senderId == selfId,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatPanelHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
        modifier = modifier.padding(horizontal = LcSpace.xxxl),
    )
}

// ---------------------------------------------------------------------------
// 常量
// ---------------------------------------------------------------------------

/** 3 秒自动隐藏（UI_DESIGN §5.1）。 */
private const val CONTROLS_AUTO_HIDE_MS = 3_000L

/** 底部输入条（含内边距）的预留高度，留言浮层据此避让。 */
private val COMPOSER_RESERVED_HEIGHT = 76.dp

/** 顶部压暗层高度：盖住状态栏 + 信息胶囊即可，再高就开始压画面。 */
private val TOP_SCRIM_HEIGHT = 104.dp

/** 底部压暗层高度：盖住输入条。 */
private val BOTTOM_SCRIM_HEIGHT = 112.dp

/** 竖屏：视频区与留言面板的高度配比（视频略小于一半，保证留言能看清两行）。 */
private const val PORTRAIT_VIDEO_WEIGHT = 0.44f
private const val PORTRAIT_CHAT_WEIGHT = 0.56f

// ---------------------------------------------------------------------------
// 预览
// ---------------------------------------------------------------------------

/**
 * 横屏预览（默认形态）。
 *
 * 控制层在预览里必须可见，否则 Preview 里只看得到一块黑底——
 * 所以预览直接传 `streamActive = true` 并且不触发自动隐藏。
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
            qualityLabel = "1080P60",
            streamActive = true,
            messages = previewChatMessages(),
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

/** 竖屏预览：视频居中在上，下方留言面板 + 输入条（UI_DESIGN §5.4）。 */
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
            qualityLabel = "1080P",
            streamActive = true,
            messages = previewChatMessages(),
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
