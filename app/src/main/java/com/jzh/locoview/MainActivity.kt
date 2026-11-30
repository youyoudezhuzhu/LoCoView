package com.jzh.locoview

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.MediaSourceType
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.SourceConfig
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.feature.home.HomeScreen
import com.jzh.locoview.feature.player.PlayerScreen
import com.jzh.locoview.feature.profile.ProfileEditorSheet
import com.jzh.locoview.feature.room.CreateRoomSheet
import com.jzh.locoview.feature.room.JoinByIpDialog
import com.jzh.locoview.feature.room.JoinPasswordDialog
import com.jzh.locoview.feature.room.rememberJoinPasswordState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import com.jzh.locoview.feature.room.MemberListSheet
import com.jzh.locoview.feature.room.InviteMemberSheet
import com.jzh.locoview.feature.room.RoomAddress
import com.jzh.locoview.feature.room.RoomWaitingScreen
import com.jzh.locoview.feature.settings.SettingsScreen
import com.jzh.locoview.feature.room.rememberCreateRoomFormState
import com.jzh.locoview.feature.room.rememberJoinByIpState
import com.jzh.locoview.media.renderer.AspectRatioMode
import com.jzh.locoview.service.ScreenShareService
import com.jzh.locoview.sync.multidevice.SyncMode
import com.jzh.locoview.core.design.LoCoViewTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 单一 Activity + 显式状态机（见 README「架构」）。
 *
 * 为什么不用 NavHost：当前只有 首页/房间/观影 三个页面级状态，
 * 且房间对象需要跨页面存活（旋转不重建）；显式状态机更直观、更好控制生命周期。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LoCoViewTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) { LoCoViewRoot() }
            }
        }
    }
}

private sealed interface Screen {
    data object Home : Screen
    data object InRoom : Screen
    data object Watching : Screen
}

@Composable
private fun LoCoViewRoot() {
    val context = LocalContext.current
    val app = remember { context.applicationContext as LoCoViewApp }
    val container = remember { AppContainer(app) }
    val scope = rememberCoroutineScope()

    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var profile by remember { mutableStateOf<UserProfile?>(null) }
    var controller by remember { mutableStateOf<RoomController?>(null) }

    var showProfileEditor by remember { mutableStateOf(false) }
    var recentAvatars by remember { mutableStateOf<List<String>>(emptyList()) }
    var showCreateRoom by remember { mutableStateOf(false) }
    var showJoinByIp by remember { mutableStateOf(false) }
    var showMemberList by remember { mutableStateOf(false) }
    var showInvite by remember { mutableStateOf(false) }
    var messageMode by remember { mutableStateOf(MessageDisplayMode.LIVE) }
    var danmakuSettings by remember { mutableStateOf(DanmakuSettings()) }
    var aspectMode by remember { mutableStateOf(AspectRatioMode.DEFAULT) }
    var syncMode by remember { mutableStateOf(SyncMode.DEFAULT) }
    var volume by remember { mutableStateOf(1f) }
    var muted by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var mediaSession by remember { mutableStateOf<MediaSession?>(null) }
    var joinError by remember { mutableStateOf<String?>(null) }
    // 需要密码才能加入的房间（密码对话框）
    var pendingPasswordRoom by remember { mutableStateOf<RoomSummary?>(null) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    // 首启动：生成/读取本地身份（无注册），并开始局域网发现
    LaunchedEffect(Unit) {
        profile = app.userStore.ensureProfile()
        container.scanner.start()
        runCatching { app.userStore.displayMode.first() }.getOrNull()?.let { messageMode = it }
        runCatching { app.userStore.danmaku.first() }.getOrNull()?.let { danmakuSettings = it }
        runCatching { app.userStore.recentAvatars.first() }.getOrNull()?.let { recentAvatars = it }
    }

    val rooms by container.scanner.rooms.collectAsState()
    val scanStatus by container.scanner.status.collectAsState()

    val roomState by (controller?.room ?: kotlinx.coroutines.flow.MutableStateFlow(null))
        .collectAsState()
    val chatMessages by (controller?.chat ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList()))
        .collectAsState()
    val reconnecting by (controller?.reconnecting ?: kotlinx.coroutines.flow.MutableStateFlow(false))
        .collectAsState()
    val createdRoom by (controller?.createdRoom ?: kotlinx.coroutines.flow.MutableStateFlow(null))
        .collectAsState()
    val shareInfo by (controller?.shareInfo ?: kotlinx.coroutines.flow.MutableStateFlow(null))
        .collectAsState()
    val browserMode by (controller?.browserMode ?: kotlinx.coroutines.flow.MutableStateFlow(null))
        .collectAsState()

    // 屏幕录制授权 → 启动前台服务 → 开始采集
    val captureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            // 顺序不能反：先起前台服务（mediaProjection 类型），再 getMediaProjection
            ScreenShareService.start(context, "1080P60")
            controller?.startSharing(
                resultCode = result.resultCode,
                data = data,
                config = SourceConfig(
                    targetWidth = 1920,
                    targetHeight = 1080,
                    // 浏览器模式强制 H.264（MSE 基本不支持 H.265），
                    // 所以共享时统一用 H.264，避免"开了浏览器模式却黑屏"。
                    codec = com.jzh.locoview.core.model.VideoCodecPreference.H264,
                    videoBitrateBps = 16_000_000,
                    captureAudio = true,
                ),
                // 默认同时开启浏览器模式：局域网里没装 App 的人也能直接看
                enableBrowserMode = true,
            )
        }
    }

    // 录音权限：内部音频采集需要。拒绝也不阻断（只是没有声音）。
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* granted 与否都继续：视频共享优先，音频缺失会在共享状态里显示 */ }

    fun createController(p: UserProfile): RoomController =
        RoomController(container, p).also { controller = it }

    when (val s = screen) {
        Screen.Home -> {
            val p = profile
            if (p == null) {
                androidx.compose.material3.CircularProgressIndicator()
            } else {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                HomeScreen(
                    profileEmoji = p.avatar,
                    profileNickname = p.nickname,
                    lanName = if (scanStatus.running) "局域网" else null,
                    scanning = scanStatus.running && rooms.isEmpty(),
                    scanFailed = scanStatus.lastError != null,
                    rooms = rooms,
                    onCreateRoom = {
                        joinError = null
                        showCreateRoom = true
                    },
                    onJoinRoom = { room: RoomSummary ->
                        if (room.hasPassword) {
                            // 密码房间：先弹密码框，不猜密码
                            pendingPasswordRoom = room
                        } else {
                            val c = createController(p)
                            scope.launch {
                                val outcome = c.joinRoom(
                                    host = room.hostAddress,
                                    port = room.controlPort,
                                    password = null,
                                )
                                when (outcome) {
                                    is JoinOutcome.Success -> {
                                        container.scanner.stop()
                                        screen = Screen.InRoom
                                    }
                                    JoinOutcome.WrongPassword -> joinError = "房间密码错误"
                                    JoinOutcome.RoomFull -> joinError = "房间人数已满"
                                    JoinOutcome.RoomClosed -> joinError = "房间已关闭"
                                    JoinOutcome.Rejected -> joinError = "房主拒绝了你的加入"
                                    is JoinOutcome.Failed -> joinError = outcome.reason
                                }
                            }
                        }
                    },
                    onOpenProfile = { showProfileEditor = true },
                    onScanQr = { joinError = "二维码加入还在开发中，请用「输入 IP 加入」或从列表选择" },
                    onJoinByIp = { showJoinByIp = true },
                    onRefresh = {
                        container.scanner.stop()
                        container.scanner.start()
                    },
                    onOpenSettings = { showSettings = true },
                    browserModeUrl = browserMode?.takeIf { it.enabled }?.url,
                    onOpenBrowserMode = {
                        val url = browserMode?.url ?: return@HomeScreen
                        joinError = "浏览器打开：$url（用同一局域网内的设备访问）"
                    },
                )
                // 错误提示：底部浮动横幅，可关闭。
                // 为什么不占满屏：首页的主内容是房间列表，一条错误不该把它挤掉；
                // 也不用 Toast（无法复制/无法停留，且与 Compose 状态不同步）。
                joinError?.let { err ->
                    androidx.compose.material3.Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .align(androidx.compose.ui.Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 96.dp)
                            .fillMaxWidth(),
                    ) {
                        androidx.compose.foundation.layout.Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Text(
                                text = err,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            androidx.compose.material3.TextButton(
                                onClick = { joinError = null },
                            ) {
                                androidx.compose.material3.Text(
                                    "知道了",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }
                }
                }
            }

            if (showProfileEditor && profile != null) {
                val cur = profile!!
                ProfileEditorSheet(
                    initialNickname = cur.nickname,
                    initialAvatar = cur.avatar,
                    recentAvatars = recentAvatars,
                    onDismiss = { showProfileEditor = false },
                    onSave = { nickname, avatar ->
                        val updated = cur.copy(nickname = nickname, avatar = avatar)
                        profile = updated
                        showProfileEditor = false
                        scope.launch { app.userStore.saveProfile(updated) }
                    },
                )
            }

            // 密码房间加入
            val pwRoom = pendingPasswordRoom
            if (pwRoom != null && profile != null) {
                val p = profile!!
                val pwState = rememberJoinPasswordState(pwRoom.name)
                JoinPasswordDialog(
                    state = pwState,
                    onJoin = { pw ->
                        pwState.connecting = true
                        pwState.errorMessage = null
                        val c = createController(p)
                        scope.launch {
                            val outcome = c.joinRoom(pwRoom.hostAddress, pwRoom.controlPort, pw)
                            pwState.connecting = false
                            when (outcome) {
                                is JoinOutcome.Success -> {
                                    pendingPasswordRoom = null
                                    container.scanner.stop()
                                    screen = Screen.InRoom
                                }
                                JoinOutcome.WrongPassword -> pwState.errorMessage = "密码错误，请重试"
                                JoinOutcome.RoomFull -> pwState.errorMessage = "房间人数已满"
                                JoinOutcome.RoomClosed -> pwState.errorMessage = "房间已关闭"
                                JoinOutcome.Rejected -> pwState.errorMessage = "房主拒绝了你的加入"
                                is JoinOutcome.Failed -> pwState.errorMessage = outcome.reason
                            }
                        }
                    },
                    onDismiss = { pendingPasswordRoom = null },
                )
            }

            // 设置页
            if (showSettings && profile != null) {
                val p = profile!!
                SettingsScreen(
                    nickname = p.nickname,
                    avatar = p.avatar,
                    displayModeLabel = when (messageMode) {
                        MessageDisplayMode.LIVE -> "直播（左下角浮层）"
                        MessageDisplayMode.DANMAKU -> "弹幕（右向左滚动）"
                        MessageDisplayMode.OFF -> "纯净（不显示）"
                    },
                    defaultQualityLabel = "超清 1080P60",
                    syncModeLabel = "${syncMode.labelZh}模式",
                    versionName = "0.1.0-alpha.1",
                    dynamicColor = false,
                    onBack = { showSettings = false },
                    onOpenProfile = {
                        showSettings = false
                        showProfileEditor = true
                    },
                    onOpenDisplayMode = {
                        messageMode = when (messageMode) {
                            MessageDisplayMode.LIVE -> MessageDisplayMode.DANMAKU
                            MessageDisplayMode.DANMAKU -> MessageDisplayMode.OFF
                            MessageDisplayMode.OFF -> MessageDisplayMode.LIVE
                        }
                        scope.launch { app.userStore.setDisplayMode(messageMode) }
                    },
                    onOpenDanmaku = { /* 弹幕详细设置待接 */ },
                    onOpenDefaultQuality = { /* 画质选择待接 */ },
                    onOpenSyncMode = {
                        syncMode = when (syncMode) {
                            SyncMode.REALTIME -> SyncMode.SYNC
                            SyncMode.SYNC -> SyncMode.STABLE
                            SyncMode.STABLE -> SyncMode.REALTIME
                        }
                        scope.launch { app.userStore.setSyncMode(syncMode.name) }
                    },
                    onOpenAdvancedMedia = { /* 高级媒体设置待接 */ },
                    onOpenDiagnostics = {
                        showSettings = false
                        showDiagnostics = true
                    },
                    onOpenLicenses = { joinError = "许可证全文见仓库 THIRD_PARTY_NOTICES.md" },
                    onOpenGitHub = { joinError = "GitHub: github.com/youyoudezhuzhu/LoCoView" },
                    onToggleDynamicColor = { /* 动态取色待接 */ },
                )
            }

            // 诊断面板
            if (showDiagnostics) {
                val metrics = mediaSession?.selfMetrics
                val rows = buildList {
                    if (metrics != null) {
                        metrics.snapshot().forEach { m ->
                            add(
                                com.jzh.locoview.feature.settings.DiagnosticRow(
                                    name = m.name,
                                    value = when {
                                        m.unit.isEmpty() -> String.format("%.0f", m.value)
                                        else -> String.format("%.2f %s", m.value, m.unit)
                                    },
                                    // SyncMetrics.Kind 与 DiagnosticsCollector.MetricKind 是两个
                                    // 独立枚举（一个有 SIMULATED 一个有 CONFIGURED 等差异），
                                    // 这里按名字映射而不是直接比较。
                                    kind = when (m.kind.name) {
                                        "MEASURED" -> com.jzh.locoview.feature.settings.DiagnosticRow.Kind.MEASURED
                                        "ESTIMATED" -> com.jzh.locoview.feature.settings.DiagnosticRow.Kind.ESTIMATED
                                        "CONFIGURED" -> com.jzh.locoview.feature.settings.DiagnosticRow.Kind.CONFIGURED
                                        else -> com.jzh.locoview.feature.settings.DiagnosticRow.Kind.SIMULATED
                                    },
                                )
                            )
                        }
                    }
                }
                val counters = listOf(
                    "视频帧" to (metrics?.framesRendered ?: 0L).toString(),
                    "丢帧" to (metrics?.framesDropped ?: 0L).toString(),
                    "重锚" to (metrics?.resyncCount ?: 0L).toString(),
                    "音频缓冲" to String.format("%.0f ms", metrics?.audioBufferMs ?: 0.0),
                )
                com.jzh.locoview.feature.settings.DiagnosticsScreen(
                    rows = rows,
                    counters = counters,
                    verdict = if (metrics == null) {
                        "尚未接收媒体：进入房间并开始观看后会出现指标。"
                    } else if (metrics.clockTrusted) {
                        "时钟已同步（RTT ${String.format("%.1f", metrics.clockRttNanos / 1e6)}ms），多端同步按房间时间轴调度。"
                    } else {
                        "时钟尚未可信（采样不足或 RTT 过大），当前退化为本地播放，多端可能不同步。"
                    },
                    onBack = { showDiagnostics = false },
                    onExport = {
                        val report = app.diagnostics.exportReport(
                            mapOf(
                                "version" to "0.1.0-alpha.1",
                                "mode" to syncMode.name,
                            )
                        )
                        joinError = "诊断报告已生成（${report.length} 字符），导出到文件待实现"
                    },
                )
            }

            if (showCreateRoom && profile != null) {
                val p = profile!!
                val formState = rememberCreateRoomFormState(defaultName = "${p.nickname} 的放映厅")
                CreateRoomSheet(
                    state = formState,
                    onDismiss = { showCreateRoom = false },
                    onCreate = { name, password, maxMembers ->
                        formState.creating = true
                        formState.errorMessage = null
                        val c = createController(p)
                        scope.launch {
                            val r = c.createRoom(name, password, maxMembers)
                            formState.creating = false
                            if (r.isSuccess) {
                                showCreateRoom = false
                                container.scanner.stop()
                                screen = Screen.InRoom
                            } else {
                                formState.errorMessage = r.exceptionOrNull()?.message ?: "创建失败"
                            }
                        }
                    },
                )
            }

            if (showJoinByIp) {
                val ipState = rememberJoinByIpState()
                JoinByIpDialog(
                    state = ipState,
                    recentAddresses = emptyList(),
                    onConnect = { addr: RoomAddress ->
                        val p = profile ?: return@JoinByIpDialog
                        ipState.connecting = true
                        ipState.errorMessage = null
                        val c = createController(p)
                        scope.launch {
                            val outcome = c.joinRoom(addr.host, addr.port, null)
                            ipState.connecting = false
                            when (outcome) {
                                is JoinOutcome.Success -> {
                                    showJoinByIp = false
                                    container.scanner.stop()
                                    screen = Screen.InRoom
                                }
                                JoinOutcome.WrongPassword -> ipState.errorMessage = "房间密码错误"
                                JoinOutcome.RoomFull -> ipState.errorMessage = "房间人数已满"
                                JoinOutcome.RoomClosed -> ipState.errorMessage = "房间已关闭"
                                JoinOutcome.Rejected -> ipState.errorMessage = "房主拒绝了你的加入"
                                is JoinOutcome.Failed -> ipState.errorMessage = outcome.reason
                            }
                        }
                    },
                    onDismiss = { showJoinByIp = false },
                )
            }
        }

        Screen.InRoom -> {
            val room = roomState
            val c = controller
            if (room == null || c == null) {
                // 房间对象丢失（例如被关房）：回首页，避免卡在空白页
                LaunchedEffect(Unit) { screen = Screen.Home }
            } else {
                RoomWaitingScreen(
                    room = room,
                    chatMessages = chatMessages,
                    selfId = c.selfId,
                    reconnecting = reconnecting,
                    onCopyRoomId = { /* 复制由 InviteMemberSheet 内部处理 */ },
                    onRequestShare = { c.requestShare() },
                    onRespondShareRequest = { accept ->
                        room.pendingShareRequest?.let { c.respondShare(it, accept) }
                    },
                    onStartSharing = {
                        // 先确保录音权限（内部音频需要），再请求屏幕录制
                        val hasAudio = ContextCompat.checkSelfPermission(
                            context, Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!hasAudio) {
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                        captureLauncher.launch(
                            com.jzh.locoview.media.capture.ScreenCaptureController(context)
                                .createCaptureIntent()
                        )
                    },
                    onStopSharing = { c.stopSharing() },
                    onStartWatching = {
                        val sharing = room.summary.sharing
                        if (sharing.active) {
                            val session = MediaSession(
                                scope = kotlinx.coroutines.CoroutineScope(
                                    kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
                                ),
                                clock = container.clock,
                                diagnostics = container.diagnostics,
                                profile = com.jzh.locoview.sync.multidevice.SyncProfile.of(syncMode),
                                onNeedKeyFrame = { c.requestKeyFrame() },
                            )
                            // 用共享者上报的 mediaPort（不是房主的），并用票据订阅
                            val shareHost = room.summary.hostAddress
                            session.onError = { msg -> joinError = msg }
                            session.start(
                                port = sharing.mediaPort,
                                sharing = sharing,
                                clockSync = c.clockSyncForViewer(),
                                host = shareHost,
                                ticket = c.currentTicket(),
                                userId = c.selfId.value,
                            )
                            mediaSession = session
                        }
                        screen = Screen.Watching
                    },
                    onSendChat = { text -> c.sendChat(text) },
                    onOpenInvite = { showInvite = true },
                    onOpenManage = { showMemberList = true },
                    onLeave = {
                        c.leave()
                        screen = Screen.Home
                        container.scanner.start()
                    },
                )

                if (showMemberList) {
                    MemberListSheet(
                        members = room.members,
                        maxMembers = room.summary.maxMembers,
                        selfId = c.selfId,
                        isHost = c.isSelfHost(),
                        onKick = { member -> c.kick(member.userId) },
                        onCloseRoom = {
                            c.closeRoom()
                            showMemberList = false
                            screen = Screen.Home
                            container.scanner.start()
                        },
                        onDismiss = { showMemberList = false },
                    )
                }
                if (showInvite) {
                    val addr = createdRoom?.let {
                        com.jzh.locoview.core.network.LanAddress.formatHostPort(
                            it.hostAddress, it.controlPort
                        )
                    }
                    InviteMemberSheet(
                        roomId = room.summary.roomId,
                        addressText = addr,
                        onCopyRoomId = { /* 内部处理 */ },
                        onCopyAddress = { /* 内部处理 */ },
                        onDismiss = { showInvite = false },
                        browserModeUrl = browserMode?.takeIf { it.enabled }?.url,
                        onCopyBrowserUrl = { /* 内部处理 */ },
                    )
                }
            }
        }

        Screen.Watching -> {
            val room = roomState
            val sharing = room?.summary?.sharing
            val session = mediaSession
            PlayerScreen(
                roomName = room?.summary?.name ?: "观影",
                onlineCount = room?.members?.size ?: 0,
                qualityLabel = sharing?.qualityLabel ?: "准备中",
                streamActive = sharing?.active == true,
                messages = chatMessages,
                selfId = controller?.selfId,
                messageMode = messageMode,
                onMessageModeChange = { mode ->
                    messageMode = mode
                    scope.launch { app.userStore.setDisplayMode(mode) }
                },
                danmakuSettings = danmakuSettings,
                volume = volume,
                muted = muted,
                onVolumeChange = {
                    volume = it
                    session?.setVolume(it)
                },
                onToggleMute = {
                    muted = !muted
                    session?.setMuted(muted)
                },
                aspectRatioMode = aspectMode,
                onAspectRatioModeChange = { aspectMode = it },
                isFullscreen = isFullscreen,
                onToggleFullscreen = { isFullscreen = !isFullscreen },
                syncMode = syncMode,
                onSyncModeChange = { syncMode = it },
                onOpenMembers = { showMemberList = true },
                onExit = {
                    session?.stop()
                    mediaSession = null
                    screen = Screen.InRoom
                },
                onSendMessage = { text -> controller?.sendChat(text) },
                onSurfaceAvailable = { surface ->
                    if (surface != null) session?.attachSurface(surface)
                },
                videoWidth = (shareInfo?.width ?: sharing?.captureWidth ?: 0),
                videoHeight = (shareInfo?.height ?: sharing?.captureHeight ?: 0),
            )
        }
    }
}
