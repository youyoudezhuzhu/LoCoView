package com.jzh.locoview

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.core.network.LanAddress
import com.jzh.locoview.core.update.UpdateUiState
import com.jzh.locoview.media.capture.ScreenCaptureController
import com.jzh.locoview.service.ScreenShareService
import com.jzh.locoview.ui.AppUpdateDialog
import com.jzh.locoview.ui.ChatOverlay
import com.jzh.locoview.ui.QrPayload
import com.jzh.locoview.ui.SessionViewModel
import com.jzh.locoview.ui.UiEvent
import com.jzh.locoview.ui.screens.CreateRoomSheet
import com.jzh.locoview.ui.screens.DanmakuSettingsSheet
import com.jzh.locoview.ui.screens.DiagnosticsScreen
import com.jzh.locoview.ui.screens.HomeScreen
import com.jzh.locoview.ui.screens.InviteSheet
import com.jzh.locoview.ui.screens.JoinPasswordDialog
import com.jzh.locoview.ui.screens.JoinSheet
import com.jzh.locoview.ui.screens.PlayerScreen
import com.jzh.locoview.ui.screens.ProfileEditorSheet
import com.jzh.locoview.ui.screens.QrScannerScreen
import com.jzh.locoview.ui.screens.QualityPickerSheet
import com.jzh.locoview.ui.screens.RoomScreen
import com.jzh.locoview.ui.screens.SettingsScreen
import com.jzh.locoview.ui.theme.LoCoViewTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    internal val inPipModeState = mutableStateOf(false)
    @Volatile private var pipEnabled = false
    @Volatile private var pipAspect = Rational(16, 9)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LoCoViewRoot(inPipMode = inPipModeState.value)
        }
    }

    /** 同步当前是否允许切后台自动画中画及目标画幅（Google 官方 PictureInPictureParams API）。 */
    fun updatePipState(enabled: Boolean, width: Int, height: Int) {
        pipEnabled = enabled
        pipAspect = safePipAspect(width, height)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { setPictureInPictureParams(buildPipParams(enabled)) }
        }
    }

    fun tryEnterPip() {
        if (!pipEnabled) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        runCatching { enterPictureInPictureMode(buildPipParams(true)) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 10–11 由 onUserLeaveHint 主动进入小窗；Android 12+ 由 setAutoEnterEnabled(true) 无缝接管。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && pipEnabled && !isInPictureInPictureMode) {
            tryEnterPip()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipModeState.value = isInPictureInPictureMode
    }

    private fun buildPipParams(autoEnter: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(pipAspect)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    /** Android PiP 要求宽高比严格位于 [1/2.39, 2.39] 之间，超长竖屏需钳制避免抛异常。 */
    private fun safePipAspect(w: Int, h: Int): Rational {
        if (w <= 0 || h <= 0) return Rational(16, 9)
        val ratio = w.toFloat() / h.toFloat()
        return when {
            ratio > 2.3f -> Rational(23, 10)
            ratio < 0.45f -> Rational(9, 20)
            else -> Rational(w, h)
        }
    }
}

private enum class Route { HOME, ROOM, PLAYER, SETTINGS, DIAGNOSTICS, SCANNER }

@Composable
private fun LoCoViewRoot(
    inPipMode: Boolean = false,
    viewModel: SessionViewModel = viewModel(),
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val mainActivity = activity as? MainActivity
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val profile by viewModel.profile.collectAsState()
    val prefs by viewModel.prefs.collectAsState()
    val ui by viewModel.room.collectAsState()
    val pendingJoin by viewModel.pendingJoin.collectAsState()
    val rooms by viewModel.nearbyRooms.collectAsState()
    val scanStatus by viewModel.scanStatus.collectAsState()
    val webPortal by viewModel.webPortal.collectAsState()
    val updateState by viewModel.updateState.collectAsState()

    // 简单返回栈：进入房间/观看/设置/诊断/扫码都压栈，返回只弹一层。
    // 以前用单个 route 变量，房间页返回会直接落到桌面；压栈后层级可预期。
    var routeStack by rememberSaveable { mutableStateOf(ArrayList(listOf(Route.HOME.name))) }
    val route = runCatching { Route.valueOf(routeStack.lastOrNull() ?: Route.HOME.name) }
        .getOrDefault(Route.HOME)
    fun go(target: Route) {
        if (routeStack.lastOrNull() != target.name) {
            routeStack = ArrayList(routeStack + target.name)
        }
    }
    fun goBack() {
        if (routeStack.size > 1) routeStack = ArrayList(routeStack.dropLast(1))
    }
    fun goHome() { routeStack = ArrayList(listOf(Route.HOME.name)) }

    var showCreate by rememberSaveable { mutableStateOf(false) }
    var showJoin by rememberSaveable { mutableStateOf(false) }
    var showProfile by rememberSaveable { mutableStateOf(false) }
    var showInvite by rememberSaveable { mutableStateOf(false) }
    var showQuality by rememberSaveable { mutableStateOf(false) }
    var showDanmakuSettings by rememberSaveable { mutableStateOf(false) }

    // ---------- 投屏授权链路 ----------
    val shareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            scope.launch {
                ScreenShareService.start(context, prefs.qualityPreset.label)
                // Android 14+ 要求前台服务真正 startForeground 之后才能取 MediaProjection。
                withTimeoutOrNull(3_000) { ScreenShareService.foreground.first { it } }
                viewModel.startSharing(result.resultCode, data)
            }
        } else {
            scope.launch { snackbar.showSnackbar("已取消投屏授权") }
        }
    }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        shareLauncher.launch(ScreenCaptureController(context).createCaptureIntent())
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val granted = Settings.canDrawOverlays(context)
        viewModel.setChatOverlay(granted)
        if (!granted) {
            scope.launch { snackbar.showSnackbar("未授予悬浮窗权限，聊天悬浮窗保持关闭") }
        }
    }

    fun requestChatOverlay(enabled: Boolean) {
        if (!enabled) {
            viewModel.setChatOverlay(false)
            return
        }
        if (Settings.canDrawOverlays(context)) {
            viewModel.setChatOverlay(true)
            return
        }
        runCatching {
            overlayPermissionLauncher.launch(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                )
            )
        }.onFailure {
            scope.launch { snackbar.showSnackbar("无法打开悬浮窗权限设置") }
        }
    }

    // 共享时把浏览器发来的聊天/弹幕浮在屏幕上；停止共享或关闭开关即移除。
    val chatOverlay = remember { ChatOverlay(context) }
    val sharingSelf = ui.room?.summary?.sharing?.active == true &&
        ui.room?.sharerId?.value == viewModel.selfId
    LaunchedEffect(prefs.chatOverlay, sharingSelf, ui.chat.lastOrNull()?.id) {
        chatOverlay.update(prefs.chatOverlay && sharingSelf, ui.chat)
    }
    DisposableEffect(Unit) {
        onDispose { chatOverlay.hide() }
    }

    fun beginShare() {
        if (ui.room == null) return
        val hasAudio = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (prefs.captureAudio && !hasAudio) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            shareLauncher.launch(ScreenCaptureController(context).createCaptureIntent())
        }
    }

    // 启动时静默检查一次更新；有新版时才弹窗，失败不打扰用户。
    LaunchedEffect(Unit) {
        viewModel.checkForUpdatesOnLaunch()
    }

    // ---------- 事件 ----------
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is UiEvent.Message -> snackbar.showSnackbar(event.text)
                UiEvent.EnteredRoom -> {
                    showCreate = false
                    showJoin = false
                    go(Route.ROOM)
                }
                UiEvent.LeftRoom -> {
                    showInvite = false
                    goHome()
                }
                UiEvent.RoomClosed -> {
                    showInvite = false
                    goHome()
                    snackbar.showSnackbar("房间已关闭")
                }
                is UiEvent.NeedsPassword -> {
                    showJoin = false
                }
            }
        }
    }

    // 房间丢失时回到首页，避免停在空白页。
    LaunchedEffect(ui.room, route) {
        if (ui.room == null && (route == Route.ROOM || route == Route.PLAYER)) {
            goHome()
        }
    }

    // 点进房间即开始观看：房间内有人共享（且不是本机共享）时自动拉起媒体接收；停止共享则回收。
    val sharingState = ui.room?.summary?.sharing
    val canWatchNow = (route == Route.ROOM || route == Route.PLAYER) &&
        sharingState?.active == true &&
        !sharingSelf
    LaunchedEffect(canWatchNow, sharingState?.mediaPort, sharingState?.sharerAddress) {
        if (canWatchNow) {
            viewModel.startWatching()
        } else if (ui.watching) {
            viewModel.stopWatching()
        }
    }

    // 同步后台自动画中画（PiP）状态：正在观看时允许上滑切后台自动进小窗。
    LaunchedEffect(canWatchNow, sharingState?.captureWidth, sharingState?.captureHeight, mainActivity) {
        mainActivity?.updatePipState(
            enabled = canWatchNow,
            width = sharingState?.captureWidth ?: 16,
            height = sharingState?.captureHeight ?: 9,
        )
    }

    // 进入房间时请求通知权限（共享前台服务需要可见通知）。
    LaunchedEffect(route) {
        if (route == Route.ROOM && Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // 观看时横屏 + 沉浸 + 挖孔屏边到边；离开后恢复。
    DisposableEffect(route, activity) {
        val act = activity
        if (act != null) {
            val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
            if (route == Route.PLAYER) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    act.window.attributes = act.window.attributes.apply {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    act.window.attributes = act.window.attributes.apply {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                    }
                }
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose { }
    }

    BackHandler(enabled = route == Route.SETTINGS || route == Route.DIAGNOSTICS || route == Route.SCANNER) {
        goBack()
    }

    fun exportDiagnostics(report: String) {
        runCatching {
            val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "locoview-diagnostics-$stamp.txt")
            file.writeText(report)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "LoCoView 诊断报告")
                // 接收方（含系统分享面板）需要经 ClipData 拿到临时读取授权。
                clipData = ClipData.newUri(context.contentResolver, "LoCoView 诊断报告", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(send, "导出诊断报告")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }.onFailure {
            scope.launch { snackbar.showSnackbar("导出失败：${it.message ?: "未知错误"}") }
        }
    }

    fun copyDiagnostics(report: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("LoCoView 诊断报告", report))
        scope.launch { snackbar.showSnackbar("诊断报告已复制") }
    }

    val updateLabel = when (val u = updateState) {
        UpdateUiState.Idle -> "当前 v${viewModel.appVersion()} · 从 GitHub 检查最新版本"
        UpdateUiState.Checking -> "正在检查更新…"
        is UpdateUiState.Available -> "发现新版本 v${u.info.versionName}"
        is UpdateUiState.Downloading -> "正在下载 v${u.info.versionName} · ${u.progress}%"
        is UpdateUiState.Failed -> "更新失败：${u.message}"
    }

    LoCoViewTheme(themeMode = prefs.themeMode) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            if (inPipMode && canWatchNow) {
                // 画中画小窗模式：只保留纯净视频画面，隐藏顶栏、留言与所有控制条。
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    AndroidView(
                        factory = { ctx ->
                            SurfaceView(ctx).apply {
                                holder.addCallback(object : android.view.SurfaceHolder.Callback {
                                    override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                                        viewModel.attachSurface(holder.surface)
                                    }
                                    override fun surfaceChanged(
                                        holder: android.view.SurfaceHolder,
                                        format: Int,
                                        width: Int,
                                        height: Int,
                                    ) = Unit
                                    override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                                        viewModel.detachSurfaceIfSame(holder.surface)
                                    }
                                })
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                return@Surface
            }
            Box(Modifier.fillMaxSize()) {
                Crossfade(targetState = route, label = "route") { current ->
                    when (current) {
                        Route.HOME -> {
                            val p = profile
                            if (p == null) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            } else {
                                HomeScreen(
                                    profile = p,
                                    nearbyRooms = rooms,
                                    scan = scanStatus,
                                    onOpenProfile = { showProfile = true },
                                    onOpenSettings = { go(Route.SETTINGS) },
                                    onCreateRoom = { showCreate = true },
                                    onJoinRoom = { viewModel.join(it) },
                                    onScanQr = { go(Route.SCANNER) },
                                    onManualJoin = { showJoin = true },
                                    onRefresh = { viewModel.rescan() },
                                    busy = ui.busy,
                                )
                            }
                        }

                        Route.ROOM -> RoomScreen(
                            state = ui,
                            prefs = prefs,
                            selfId = viewModel.selfId,
                            metricsProvider = { viewModel.mediaMetrics() },
                            onLeave = viewModel::leaveRoom,
                            onInvite = { showInvite = true },
                            onStartShare = ::beginShare,
                            onStopShare = viewModel::stopSharing,
                            onRequestShare = viewModel::requestShare,
                            onRespondShare = { id, accept -> viewModel.respondShare(id, accept) },
                            onEnterWatch = {
                                viewModel.startWatching()
                                go(Route.PLAYER)
                            },
                            onAttachSurface = viewModel::attachSurface,
                            onDetachSurface = viewModel::detachSurfaceIfSame,
                            onSetMuted = viewModel::setMuted,
                            onSetDisplayMode = viewModel::setDisplayMode,
                            onRequestQuality = viewModel::requestQuality,
                            onEnterPip = { mainActivity?.tryEnterPip() },
                            onSendChat = viewModel::sendChat,
                            onKick = viewModel::kick,
                            onOpenDiagnostics = { go(Route.DIAGNOSTICS) },
                            onCloseRoom = viewModel::closeRoom,
                        )

                        Route.PLAYER -> PlayerScreen(
                            state = ui,
                            prefs = prefs,
                            selfId = viewModel.selfId,
                            metricsProvider = { viewModel.mediaMetrics() },
                            onStop = {
                                // 返回房间页继续半屏播放，不中断媒体订阅。
                                goBack()
                            },
                            onAttachSurface = viewModel::attachSurface,
                            onDetachSurface = viewModel::detachSurfaceIfSame,
                            onSetVolume = viewModel::setVolume,
                            onSetMuted = viewModel::setMuted,
                            onSetDisplayMode = viewModel::setDisplayMode,
                            onSendChat = viewModel::sendChat,
                            // 不停止观看会话，让诊断页能看到实时的接收端同步与解码指标。
                            onOpenDiagnostics = { go(Route.DIAGNOSTICS) },
                            onEnterPip = { mainActivity?.tryEnterPip() },
                            onRequestQuality = viewModel::requestQuality,
                            onSetSyncMode = viewModel::setSyncMode,
                        )

                        Route.SETTINGS -> SettingsScreen(
                            profile = profile,
                            prefs = prefs,
                            addressLabel = viewModel.localAddressLabel(),
                            version = viewModel.appVersion(),
                            updateLabel = updateLabel,
                            webPortal = webPortal,
                            onBack = { goBack() },
                            onEditProfile = { showProfile = true },
                            onOpenDiagnostics = { go(Route.DIAGNOSTICS) },
                            onCheckUpdate = { viewModel.checkForUpdates(manual = true) },
                            onOpenQuality = { showQuality = true },
                            onOpenDanmaku = { showDanmakuSettings = true },
                            onSetSyncMode = viewModel::setSyncMode,
                            onSetTheme = viewModel::setThemeMode,
                            onSetCaptureAudio = viewModel::setCaptureAudio,
                            onSetChatOverlay = ::requestChatOverlay,
                            onSetCodec = viewModel::setVideoCodec,
                            onSetDisplayMode = viewModel::setDisplayMode,
                            onSetWebPortal = viewModel::setWebPortalEnabled,
                        )

                        Route.DIAGNOSTICS -> {
                            val room = ui.room
                            val self = room?.members?.firstOrNull { it.userId.value == viewModel.selfId }
                            val roleLabel = when (self?.role) {
                                com.jzh.locoview.core.model.RoomRole.HOST -> "房主"
                                com.jzh.locoview.core.model.RoomRole.SHARER -> "共享者"
                                com.jzh.locoview.core.model.RoomRole.MEMBER -> "观众"
                                null -> "未加入房间"
                            }
                            DiagnosticsScreen(
                                roleLabel = roleLabel,
                                sharingLabel = room?.summary?.sharing?.qualityLabel ?: "未共享",
                                addressLabel = viewModel.localAddressLabel(),
                                metricsProvider = { viewModel.mediaMetrics() },
                                reportProvider = { viewModel.diagnosticsReport() },
                                onBack = {
                                    if (routeStack.size > 1) goBack() else goHome()
                                },
                                onExport = ::exportDiagnostics,
                                onCopy = ::copyDiagnostics,
                            )
                        }

                        Route.SCANNER -> QrScannerScreen(
                            onClose = { goBack() },
                            onDecoded = { raw ->
                                viewModel.joinFromQr(raw)
                                goBack()
                            },
                        )
                    }
                }

                SnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(16.dp),
                )

                // ---------- 弹层 ----------

    if (showProfile) {
        ProfileEditorSheet(
            nickname = profile?.nickname.orEmpty(),
            avatar = profile?.avatar.orEmpty(),
            onDismiss = { showProfile = false },
            onSave = { name, avatar ->
                viewModel.updateProfile(name, avatar)
                showProfile = false
            },
        )
    }

    if (showCreate) {
        CreateRoomSheet(
            defaultName = "今晚放映室",
            busy = ui.busy,
            error = null,
            onDismiss = { showCreate = false },
            onCreate = { name, password, maxMembers ->
                viewModel.createRoom(name, password, maxMembers)
            },
        )
    }

    if (showJoin) {
        JoinSheet(
            busy = ui.busy,
            onDismiss = { showJoin = false },
            onJoin = { host, port -> viewModel.join(host, port) },
            onScanQr = {
                showJoin = false
                go(Route.SCANNER)
            },
        )
    }

    pendingJoin?.let { pending ->
        var password by remember(pending.host, pending.port, pending.error) { mutableStateOf("") }
        JoinPasswordDialog(
            roomName = pending.name,
            password = password,
            busy = ui.busy,
            error = pending.error,
            onPasswordChange = { password = it },
            onConfirm = { viewModel.submitJoinPassword(password) },
            onDismiss = { viewModel.dismissJoinPassword() },
        )
    }

    if (showInvite) {
        val summary = ui.room?.summary
        val host = summary?.hostAddress?.trim().orEmpty()
        val address = if (summary != null && host.isNotBlank()) {
            LanAddress.formatHostPort(host, summary.controlPort)
        } else {
            "地址暂不可用"
        }
        InviteSheet(
            roomName = summary?.name ?: "放映室",
            address = address,
            qrPayload = if (summary != null && host.isNotBlank()) {
                runCatching { QrPayload.encode(summary) }.getOrNull()
            } else null,
            hasPassword = summary?.hasPassword == true,
            onDismiss = { showInvite = false },
        )
    }

    if (showQuality) {
        QualityPickerSheet(
            selected = prefs.qualityPreset,
            onDismiss = { showQuality = false },
            onSelect = {
                viewModel.setQuality(it)
                showQuality = false
            },
        )
    }

    if (showDanmakuSettings) {
        DanmakuSettingsSheet(
            initial = prefs.danmaku,
            onDismiss = { showDanmakuSettings = false },
            onSave = {
                viewModel.setDanmaku(it)
                showDanmakuSettings = false
            },
        )
    }

    AppUpdateDialog(
        state = updateState,
        currentVersion = viewModel.appVersion(),
        onDownload = viewModel::downloadUpdate,
        onCancelDownload = viewModel::cancelUpdateDownload,
        onDismiss = viewModel::dismissUpdate,
        onRetry = viewModel::downloadUpdate,
    )
            }
        }
    }
}
