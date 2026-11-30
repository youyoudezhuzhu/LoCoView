package com.jzh.locoview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.ui.AppPreferences
import com.jzh.locoview.ui.RoomUiState
import com.jzh.locoview.ui.screens.PlayerScreen
import com.jzh.locoview.ui.theme.LoCoViewTheme
import com.jzh.locoview.ui.theme.ThemeMode

/** 仅 debug 构建：用于无第二台设备时检查观看页布局。 */
class PlayerPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val host = UserId("preview-host")
        val members = listOf(
            Member(host, "早到的沙发客", "🐰", RoomRole.HOST, 0, 0),
            Member(UserId("m2"), "抱爆米花的", "🍿", RoomRole.MEMBER, 0, 0),
            Member(UserId("me"), "路过的影迷", "🦊", RoomRole.MEMBER, 0, 0),
            Member(UserId("m4"), "找座的夜猫子", "🐱", RoomRole.MEMBER, 0, 0),
        )
        val sharing = SharingState(
            active = true,
            sharerId = host,
            captureWidth = 1920,
            captureHeight = 1080,
            captureFps = 60,
            codecMime = "video/avc",
            bitrateBps = 12_000_000,
            hasAudio = true,
            audioSampleRate = 48_000,
            audioChannels = 2,
            sharerAddress = "10.0.2.16",
            mediaPort = 42552,
        )
        val summary = RoomSummary(
            roomId = "preview",
            name = "今晚放映室",
            hostId = host,
            hostNickname = "早到的沙发客",
            hostAvatar = "🐰",
            memberCount = members.size,
            maxMembers = 8,
            hasPassword = false,
            sharing = sharing,
            hostAddress = "10.0.2.16",
            controlPort = 8899,
            mediaPort = 42552,
        )
        val room = RoomState(summary = summary, members = members, sharerId = host, revision = 3)
        val chat = listOf(
            ChatMessage("1", host, "早到的沙发客", "🐰", "开始了，准备好了吗？", 1),
            ChatMessage("2", UserId("m2"), "抱爆米花的", "🍿", "来了来了 🍿", 2),
            ChatMessage("3", UserId("me"), "路过的影迷", "🦊", "声音刚好", 3),
            ChatMessage("4", UserId("m4"), "找座的夜猫子", "🐱", "👍", 4),
            ChatMessage("5", host, "早到的沙发客", "🐰", "这段配乐真不错", 5),
        )
        val metrics = SyncMetrics().apply {
            framesRendered = 1820
            framesDropped = 3
            e2eLatencyMs = 42.0
            clockTrusted = true
            measuredBitrateBps = 11_800_000
        }
        setContent {
            LoCoViewTheme(themeMode = ThemeMode.DARK) {
                PlayerScreen(
                    state = RoomUiState(
                        room = room,
                        chat = chat,
                        watching = true,
                        shareStartedAtMs = 0L,
                    ),
                    prefs = AppPreferences(),
                    selfId = "me",
                    metricsProvider = { metrics },
                    onStop = {},
                    onAttachSurface = {},
                    onSetVolume = {},
                    onSetMuted = {},
                    onSetDisplayMode = {},
                    onSendChat = {},
                    onOpenDiagnostics = {},
                )
            }
        }
    }
}
