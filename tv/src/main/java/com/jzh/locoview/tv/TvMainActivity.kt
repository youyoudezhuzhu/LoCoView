package com.jzh.locoview.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jzh.locoview.core.update.UpdateUiState
import com.jzh.locoview.tv.ui.TvCinemaTheme
import com.jzh.locoview.tv.ui.TvHomeScreen
import com.jzh.locoview.tv.ui.TvPalette
import com.jzh.locoview.tv.ui.TvPlayerScreen
import com.jzh.locoview.tv.ui.TvSettingsScreen
import com.jzh.locoview.tv.ui.TvUpdateDialog
import kotlinx.coroutines.delay

private enum class TvRoute { HOME, PLAYER, SETTINGS }

class TvMainActivity : ComponentActivity() {
    private val viewModel: TvViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent {
            TvCinemaTheme {
                TvApp(viewModel)
            }
        }
    }
}

@Composable
private fun TvApp(viewModel: TvViewModel) {
    var route by remember { mutableStateOf(TvRoute.HOME) }
    var toast by remember { mutableStateOf<String?>(null) }

    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val roomUi by viewModel.room.collectAsStateWithLifecycle()
    val rooms by viewModel.nearbyRooms.collectAsStateWithLifecycle()
    val pendingJoin by viewModel.pendingJoin.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.checkForUpdatesOnLaunch()
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { ev ->
            when (ev) {
                is TvUiEvent.Message -> toast = ev.text
                TvUiEvent.EnteredRoom -> route = TvRoute.PLAYER
                TvUiEvent.LeftRoom -> route = TvRoute.HOME
                TvUiEvent.RoomClosed -> {
                    route = TvRoute.HOME
                    toast = "房间已关闭"
                }
                is TvUiEvent.NeedsPassword -> Unit
            }
        }
    }

    LaunchedEffect(toast) {
        if (toast != null) {
            delay(2_600)
            toast = null
        }
    }

    // 进房即看：房间处于共享中且在播放页时自动启动媒体接收。
    val sharingActive = roomUi.room?.summary?.sharing?.active == true
    LaunchedEffect(route, sharingActive, roomUi.watching) {
        if (route == TvRoute.PLAYER && sharingActive && !roomUi.watching) {
            viewModel.startWatching()
        }
    }

    val updateLabel = when (val u = updateState) {
        UpdateUiState.Idle -> "当前 v${viewModel.appVersion()} · 从 GitHub 检查最新版本"
        UpdateUiState.Checking -> "正在检查更新…"
        is UpdateUiState.Available -> "发现新版本 v${u.info.versionName}"
        is UpdateUiState.Downloading -> "正在下载 v${u.info.versionName} · ${u.progress}%"
        is UpdateUiState.Failed -> "更新失败：${u.message}"
    }

    Box(Modifier.fillMaxSize().background(TvPalette.Ink)) {
        AnimatedContent(
            targetState = route,
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) },
            label = "tvRoute",
        ) { currentRoute ->
            when (currentRoute) {
                TvRoute.HOME -> TvHomeScreen(
                    profile = profile,
                    rooms = rooms,
                    addressLabel = viewModel.localAddressLabel(),
                    busy = roomUi.busy,
                    pendingJoin = pendingJoin,
                    onJoinRoom = { r -> viewModel.join(r.hostAddress, r.controlPort, name = r.name, hasPassword = r.hasPassword) },
                    onManualJoin = { h, p -> viewModel.join(h, p) },
                    onRefresh = viewModel::refreshDiscovery,
                    onOpenSettings = { route = TvRoute.SETTINGS },
                    onSubmitPassword = viewModel::submitJoinPassword,
                    onDismissPassword = viewModel::dismissJoinPassword,
                )

                TvRoute.PLAYER -> TvPlayerScreen(
                    state = roomUi,
                    prefs = prefs,
                    metricsProvider = viewModel::mediaMetrics,
                    diagnosticsProvider = viewModel::mediaDiagnostics,
                    onAttachSurface = viewModel::attachSurface,
                    onDetachSurface = viewModel::detachSurfaceIfSame,
                    onSetMuted = viewModel::setMuted,
                    onSetDisplayMode = viewModel::setDisplayMode,
                    onSetScaleMode = viewModel::setScaleMode,
                    onRequestQuality = viewModel::requestQuality,
                    onSetSyncMode = viewModel::setSyncMode,
                    onSendChat = viewModel::sendChat,
                    onLeave = viewModel::leaveRoom,
                )

                TvRoute.SETTINGS -> TvSettingsScreen(
                    profile = profile,
                    prefs = prefs,
                    addressLabel = viewModel.localAddressLabel(),
                    version = viewModel.appVersion(),
                    updateLabel = updateLabel,
                    onUpdateProfile = viewModel::updateProfile,
                    onCheckUpdate = { viewModel.checkForUpdates(manual = true) },
                    onSetDisplayMode = viewModel::setDisplayMode,
                    onSetSyncMode = viewModel::setSyncMode,
                    onSetRenderMode = viewModel::setRenderMode,
                    onSetScaleMode = viewModel::setScaleMode,
                    onUpdateDanmaku = viewModel::updateDanmaku,
                    onBuildDiagnosticsReport = viewModel::buildDiagnosticsReport,
                    onBack = { route = TvRoute.HOME },
                )
            }
        }

        AnimatedVisibility(
            visible = toast != null,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { -it },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 28.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xEB181C24))
                    .padding(horizontal = 24.dp, vertical = 11.dp),
            ) {
                Text(toast.orEmpty(), color = TvPalette.Amber, style = MaterialTheme.typography.bodyMedium)
            }
        }

        TvUpdateDialog(
            state = updateState,
            currentVersion = viewModel.appVersion(),
            onDownload = viewModel::downloadUpdate,
            onCancelDownload = viewModel::cancelUpdateDownload,
            onDismiss = viewModel::dismissUpdate,
            onRetry = viewModel::downloadUpdate,
        )
    }
}
