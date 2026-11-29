package com.jzh.locoview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.feature.home.HomeScreen
import com.jzh.locoview.feature.profile.ProfileEditorSheet
import com.jzh.locoview.ui.LoCoViewTheme
import kotlinx.coroutines.launch

/**
 * 单一 Activity + Compose 导航（不上 Navigation-Compose 的复杂图）。
 *
 * 为什么不用 NavHost：
 * - 当前只有 3 个"页面级别"状态：首页 / 房间等待 / 观影；
 * - 房间状态需要跨页面保持（不能因为旋转就丢），用简单的 sealed 状态机 + 
 *   `rememberSaveable` 更直观，也更容易在 ViewModel 之外控制生命周期；
 * - 等页面多了再引入 Navigation，避免现在过度工程化。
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
                ) {
                    LoCoViewRoot()
                }
            }
        }
    }
}

/** 应用级导航状态。 */
private sealed interface Screen {
    data object Home : Screen
    data class InRoom(val roomId: String) : Screen
    data class Watching(val roomId: String) : Screen
}

@Composable
private fun LoCoViewRoot() {
    val context = LocalContext.current
    val app = remember { context.applicationContext as LoCoViewApp }
    val container = remember { AppContainer(app) }
    val scope = rememberCoroutineScope()

    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var profile by remember { mutableStateOf<UserProfile?>(null) }
    var showProfileEditor by remember { mutableStateOf(false) }
    var pendingJoin by remember { mutableStateOf<RoomSummary?>(null) }

    // 首启动：生成/读取本地身份（无注册）
    LaunchedEffect(Unit) {
        profile = container.userStore.ensureProfile()
        container.scanner.start()
    }

    // 首页一直扫描局域网
    val rooms by container.scanner.rooms.collectAsState()
    val scanStatus by container.scanner.status.collectAsState()

    when (val s = screen) {
        Screen.Home -> {
            val p = profile
            if (p == null) {
                // 身份还没读出来：给一个极简的加载态，避免闪一下空首页
                androidx.compose.material3.CircularProgressIndicator()
            } else {
                HomeScreen(
                    profileEmoji = p.avatar,
                    profileNickname = p.nickname,
                    lanName = if (scanStatus.running) "局域网" else null,
                    scanning = scanStatus.running && rooms.isEmpty(),
                    scanFailed = scanStatus.lastError != null,
                    rooms = rooms,
                    onCreateRoom = { /* TODO 1E：打开创建房间弹层 */ },
                    onJoinRoom = { room -> pendingJoin = room },
                    onOpenProfile = { showProfileEditor = true },
                    onScanQr = { /* 二维码后续版本 */ },
                    onJoinByIp = { /* 手动 IP 对话框 */ },
                    onRefresh = {
                        container.scanner.stop()
                        container.scanner.start()
                    },
                    onOpenSettings = { /* TODO 1E：跳设置页 */ },
                )
            }
            if (showProfileEditor && profile != null) {
                ProfileEditorSheet(
                    initialNickname = profile!!.nickname,
                    initialAvatar = profile!!.avatar,
                    onDismiss = { showProfileEditor = false },
                    onSave = { nickname, avatar ->
                        val updated = profile!!.copy(nickname = nickname, avatar = avatar)
                        profile = updated
                        showProfileEditor = false
                        scope.launch { container.userStore.saveProfile(updated) }
                    },
                )
            }
        }
        is Screen.InRoom -> {
            // 房间界面由 feature:room 提供（ui-room 正在实现）
            androidx.compose.material3.Text("房间 ${s.roomId}")
        }
        is Screen.Watching -> {
            androidx.compose.material3.Text("观看 ${s.roomId}")
        }
    }
}
