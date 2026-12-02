package com.jzh.locoview

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.core.network.LanAddress
import com.jzh.locoview.media.capture.ScreenCaptureController
import com.jzh.locoview.service.ScreenShareService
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LoCoViewRoot()
        }
    }
}

private enum class Route { HOME, ROOM, PLAYER, SETTINGS, DIAGNOSTICS, SCANNER }

@Composable
private fun LoCoViewRoot(viewModel: SessionViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val profile by viewModel.profile.collectAsState()
    val prefs by viewModel.prefs.collectAsState()
    val ui by viewModel.room.collectAsState()
    val pendingJoin by viewModel.pendingJoin.collectAsState()
    val rooms by viewModel.nearbyRooms.collectAsState()
    val scanStatus by viewModel.scanStatus.collectAsState()
    val webPortal by viewModel.webPortal.collectAsState()

    var routeName by rememberSaveable { mutableStateOf(Route.HOME.name) }
    val route = runCatching { Route.valueOf(routeName) }.getOrDefault(Route.HOME)
    fun go(target: Route) { routeName = target.name }

    var showCreate by rememberSaveable { mutableStateOf(false) }
    var showJoin by rememberSaveable { mutableStateOf(false) }
    var showProfile by rememberSaveable { mutableStateOf(false) }
    var showInvite by rememberSaveable { mutableStateOf(false) }
    var showQuality by rememberSaveable { mutableStateOf(false) }
    var showDanmakuSettings by rememberSaveable { mutableStateOf(false) }
    var diagnosticsReturn by rememberSaveable { mutableStateOf(Route.ROOM.name) }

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
                    go(Route.HOME)
                }
                UiEvent.RoomClosed -> {
                    showInvite = false
                    go(Route.HOME)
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
            go(Route.HOME)
        }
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

    // 观看时横屏 + 沉浸；离开后恢复。
    DisposableEffect(route, activity) {
        val act = activity
        if (act != null) {
            val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
            if (route == Route.PLAYER) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose { }
    }

    BackHandler(enabled = route == Route.SETTINGS || route == Route.DIAGNOSTICS || route == Route.SCANNER) {
        when (route) {
            Route.SETTINGS -> go(Route.HOME)
            Route.DIAGNOSTICS -> {
                val back = runCatching { Route.valueOf(diagnosticsReturn) }.getOrDefault(Route.HOME)
                go(if (ui.room != null) back else Route.HOME)
            }
            Route.SCANNER -> go(Route.HOME)
            else -> Unit
        }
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

    /** 分享最近一次接收端录音（设置里的调试开关生成）。 */
    fun shareLatestRecording() {
        runCatching {
            val dir = viewModel.recordingsDir()
            val latest = dir.listFiles { f -> f.isFile && f.extension.equals("wav", ignoreCase = true) }
                ?.maxByOrNull { it.lastModified() }
            if (latest == null || latest.length() <= 44L) {
                scope.launch {
                    snackbar.showSnackbar("还没有录音：开启「录制接收音频（调试）」后观看一次即可生成")
                }
                return
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", latest)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "LoCoView 接收音频录音")
                clipData = ClipData.newUri(context.contentResolver, "LoCoView 接收音频录音", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(send, "分享接收音频录音")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }.onFailure {
            scope.launch { snackbar.showSnackbar("分享失败：${it.message ?: "未知错误"}") }
        }
    }

    LoCoViewTheme(themeMode = prefs.themeMode) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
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
                                )
                            }
                        }

                        Route.ROOM -> RoomScreen(
                            state = ui,
                            selfId = viewModel.selfId,
                            onLeave = viewModel::leaveRoom,
                            onInvite = { showInvite = true },
                            onStartShare = ::beginShare,
                            onStartTestShare = viewModel::startTestSharing,
                            onStopShare = viewModel::stopSharing,
                            onRequestShare = viewModel::requestShare,
                            onRespondShare = { id, accept -> viewModel.respondShare(id, accept) },
                            onEnterWatch = {
                                viewModel.startWatching()
                                go(Route.PLAYER)
                            },
                            onSendChat = viewModel::sendChat,
                            onKick = viewModel::kick,
                            onOpenDiagnostics = {
                                diagnosticsReturn = Route.ROOM.name
                                go(Route.DIAGNOSTICS)
                            },
                            onCloseRoom = viewModel::closeRoom,
                        )

                        Route.PLAYER -> PlayerScreen(
                            state = ui,
                            prefs = prefs,
                            selfId = viewModel.selfId,
                            metricsProvider = { viewModel.mediaMetrics() },
                            onStop = {
                                viewModel.stopWatching()
                                go(Route.ROOM)
                            },
                            onAttachSurface = viewModel::attachSurface,
                            onSetVolume = viewModel::setVolume,
                            onSetMuted = viewModel::setMuted,
                            onSetDisplayMode = viewModel::setDisplayMode,
                            onSendChat = viewModel::sendChat,
                            onOpenDiagnostics = {
                                // 不停止观看会话，让诊断页能看到实时的接收端同步与解码指标。
                                diagnosticsReturn = Route.PLAYER.name
                                go(Route.DIAGNOSTICS)
                            },
                        )

                        Route.SETTINGS -> SettingsScreen(
                            profile = profile,
                            prefs = prefs,
                            addressLabel = viewModel.localAddressLabel(),
                            version = viewModel.appVersion(),
                            webPortal = webPortal,
                            onBack = { go(Route.HOME) },
                            onEditProfile = { showProfile = true },
                            onOpenDiagnostics = {
                                diagnosticsReturn = Route.HOME.name
                                go(Route.DIAGNOSTICS)
                            },
                            onOpenQuality = { showQuality = true },
                            onOpenDanmaku = { showDanmakuSettings = true },
                            onSetSyncMode = viewModel::setSyncMode,
                            onSetTheme = viewModel::setThemeMode,
                            onSetCaptureAudio = viewModel::setCaptureAudio,
                            onSetRecordReceivedAudio = viewModel::setRecordReceivedAudio,
                            onShareRecording = ::shareLatestRecording,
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
                                    val back = runCatching { Route.valueOf(diagnosticsReturn) }
                                        .getOrDefault(Route.HOME)
                                    go(if (ui.room != null) back else Route.HOME)
                                },
                                onExport = ::exportDiagnostics,
                                onCopy = ::copyDiagnostics,
                            )
                        }

                        Route.SCANNER -> QrScannerScreen(
                            onClose = { go(Route.HOME) },
                            onDecoded = { raw ->
                                viewModel.joinFromQr(raw)
                                go(Route.HOME)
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
            }
        }
    }
}
