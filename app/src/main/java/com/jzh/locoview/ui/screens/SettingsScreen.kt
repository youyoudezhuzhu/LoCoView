package com.jzh.locoview.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.FiberSmartRecord
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.core.model.VideoCodecPreference
import com.jzh.locoview.sync.multidevice.SyncMode
import com.jzh.locoview.ui.AppPreferences
import com.jzh.locoview.web.WebPortalServer
import com.jzh.locoview.ui.components.Avatar
import com.jzh.locoview.ui.components.CircleIconButton
import com.jzh.locoview.ui.components.LcCard
import com.jzh.locoview.ui.components.LcDivider
import com.jzh.locoview.ui.components.SettingRow
import com.jzh.locoview.ui.components.TagChip
import com.jzh.locoview.ui.theme.ThemeMode

@Composable
fun SettingsScreen(
    profile: UserProfile?,
    prefs: AppPreferences,
    addressLabel: String,
    version: String,
    updateLabel: String,
    webPortal: WebPortalServer.State,
    onBack: () -> Unit,
    onEditProfile: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenQuality: () -> Unit,
    onOpenDanmaku: () -> Unit,
    onSetSyncMode: (SyncMode) -> Unit,
    onSetTheme: (ThemeMode) -> Unit,
    onSetCaptureAudio: (Boolean) -> Unit,
    onSetChatOverlay: (Boolean) -> Unit,
    onSetCodec: (VideoCodecPreference) -> Unit,
    onSetDisplayMode: (MessageDisplayMode) -> Unit,
    onSetWebPortal: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                onClick = onBack,
                background = androidx.compose.ui.graphics.Color.Transparent,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "设置",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item("profile") {
                LcCard(Modifier.fillMaxWidth(), onClick = onEditProfile) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(
                            emoji = profile?.avatar ?: "🐼",
                            seed = profile?.id?.value ?: "self",
                            size = 52.dp,
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = profile?.nickname ?: "正在准备身份…",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = "编辑昵称与头像 · 只保存在本机",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            item("playback") {
                SettingsGroup(title = "播放与同步") {
                    SettingRow(
                        title = "缓冲档位",
                        subtitle = syncModeHint(prefs.syncMode),
                        icon = Icons.Rounded.GraphicEq,
                    )
                    SegmentedRow(
                        options = SyncMode.entries.map { it.labelZh },
                        selectedIndex = SyncMode.entries.indexOf(prefs.syncMode),
                        onSelect = { onSetSyncMode(SyncMode.entries[it]) },
                    )
                    LcDivider(Modifier.padding(horizontal = 18.dp))
                    SettingRow(
                        title = "默认共享画质",
                        subtitle = qualityHint(prefs.qualityPreset),
                        icon = Icons.Rounded.HighQuality,
                        onClick = onOpenQuality,
                    )
                    LcDivider(Modifier.padding(horizontal = 18.dp))
                    SettingRow(
                        title = "视频编码",
                        subtitle = codecHint(prefs.codecPreference),
                        icon = Icons.Rounded.FiberSmartRecord,
                    )
                    SegmentedRow(
                        options = listOf("自动", "H.264", "H.265"),
                        selectedIndex = when (prefs.codecPreference) {
                            VideoCodecPreference.AUTO -> 0
                            VideoCodecPreference.H264 -> 1
                            VideoCodecPreference.H265 -> 2
                        },
                        onSelect = {
                            onSetCodec(
                                when (it) {
                                    1 -> VideoCodecPreference.H264
                                    2 -> VideoCodecPreference.H265
                                    else -> VideoCodecPreference.AUTO
                                }
                            )
                        },
                    )
                    LcDivider(Modifier.padding(horizontal = 18.dp))
                    SettingRow(
                        title = "共享系统声音",
                        subtitle = "通过 AudioPlaybackCapture 采集应用内部音频",
                        icon = Icons.Rounded.Mic,
                        trailing = {
                            Switch(
                                checked = prefs.captureAudio,
                                onCheckedChange = onSetCaptureAudio,
                            )
                        },
                    )
                }
            }

            item("messages") {
                SettingsGroup(title = "消息呈现") {
                    SettingRow(
                        title = "观看时显示",
                        subtitle = "直播浮层 / 弹幕 / 纯净画面",
                        icon = Icons.Rounded.Subtitles,
                    )
                    SegmentedRow(
                        options = listOf("直播", "弹幕", "纯净"),
                        selectedIndex = MessageDisplayMode.entries.indexOf(prefs.displayMode),
                        onSelect = { onSetDisplayMode(MessageDisplayMode.entries[it]) },
                    )
                    LcDivider(Modifier.padding(horizontal = 18.dp))
                    SettingRow(
                        title = "弹幕样式",
                        subtitle = "${prefs.danmaku.fontSizeSp} sp · ${prefs.danmaku.opacityPercent}% 不透明度",
                        icon = Icons.Rounded.Subtitles,
                        onClick = onOpenDanmaku,
                    )
                    LcDivider(Modifier.padding(horizontal = 18.dp))
                    SettingRow(
                        title = "共享时显示聊天悬浮窗",
                        subtitle = "需要「显示在其他应用上层」权限；浏览器发来的弹幕会浮在屏幕上",
                        icon = Icons.Rounded.ChatBubbleOutline,
                        trailing = {
                            Switch(
                                checked = prefs.chatOverlay,
                                onCheckedChange = onSetChatOverlay,
                            )
                        },
                    )
                }
            }

            item("appearance") {
                SettingsGroup(title = "外观") {
                    SettingRow(
                        title = "主题",
                        subtitle = "默认跟随系统深浅色",
                        icon = Icons.Rounded.DarkMode,
                    )
                    SegmentedRow(
                        options = listOf("跟随系统", "浅色", "深色"),
                        selectedIndex = ThemeMode.entries.indexOf(prefs.themeMode),
                        onSelect = { onSetTheme(ThemeMode.entries[it]) },
                    )
                }
            }

            item("network") {
                SettingsGroup(title = "局域网") {
                    SettingRow(
                        title = "本机地址",
                        subtitle = addressLabel,
                        icon = Icons.Rounded.Wifi,
                        trailing = { TagChip(text = "仅局域网", selected = true) },
                    )
                    LcDivider(Modifier.padding(horizontal = 18.dp))
                    SettingRow(
                        title = "发现方式",
                        subtitle = "UDP 广播发现 · 同网段自动可见",
                        icon = Icons.Rounded.Wifi,
                    )
                }
            }

            item("browser") {
                SettingsGroup(title = "浏览器访问") {
                    SettingRow(
                        title = "允许浏览器观看",
                        subtitle = when {
                            webPortal.error != null -> webPortal.error
                            webPortal.enabled && webPortal.url.isNotBlank() -> webPortal.url
                            webPortal.enabled -> "已开启，正在获取局域网地址…"
                            else -> "电脑浏览器输入地址即可加入观看"
                        },
                        icon = Icons.Rounded.Language,
                        trailing = {
                            Switch(
                                checked = webPortal.enabled,
                                onCheckedChange = onSetWebPortal,
                            )
                        },
                    )
                    if (webPortal.enabled) {
                        LcDivider(Modifier.padding(horizontal = 18.dp))
                        SettingRow(
                            title = "去中心化节点",
                            subtitle = when {
                                webPortal.isLeader ->
                                    "入口主节点 · 局域网共 ${webPortal.peerCount.coerceAtLeast(1)} 台在线"
                                webPortal.leaderHost.isNotBlank() ->
                                    "协同节点（主节点 ${webPortal.leaderHost} 离线后自动接管）· 共 ${webPortal.peerCount} 台"
                                else -> "正在协同局域网节点…"
                            },
                            icon = Icons.Rounded.Wifi,
                            trailing = {
                                TagChip(
                                    text = if (webPortal.isLeader) "主节点" else "协同",
                                    selected = webPortal.isLeader,
                                )
                            },
                        )
                        if (webPortal.domainUrl.isNotBlank()) {
                            LcDivider(Modifier.padding(horizontal = 18.dp))
                            SettingRow(
                                title = "局域网域名（macOS / iOS / Linux）",
                                subtitle = webPortal.domainUrl,
                                icon = Icons.Rounded.Language,
                            )
                        }
                        if (webPortal.windowsUrl.isNotBlank()) {
                            LcDivider(Modifier.padding(horizontal = 18.dp))
                            SettingRow(
                                title = "Windows 简短地址（LLMNR）",
                                subtitle = webPortal.windowsUrl,
                                icon = Icons.Rounded.Language,
                            )
                        }
                        LcDivider(Modifier.padding(horizontal = 18.dp))
                        SettingRow(
                            title = "本机浏览器观众",
                            subtitle = "${webPortal.sessions} 个会话 · ${webPortal.viewers} 路画面",
                            icon = Icons.Rounded.Wifi,
                        )
                        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 14.dp)) {
                            Text(
                                text = "同局域网的所有安卓端默认协同提供浏览器入口，并自动选出主节点响应统一域名；" +
                                    "浏览器可搜索全部房间并直连目标房主/共享者，只能观看不能发起共享。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            )
                            if (webPortal.domainUrl.isNotBlank() || webPortal.windowsUrl.isNotBlank()) {
                                Text(
                                    text = "macOS / iOS / Linux 用 .local（mDNS），Windows 可用无后缀的 locoview（LLMNR，若企业网禁用则回退 IP）；" +
                                        "Android 浏览器不支持本地多播域名，请用上方 IP 地址。" +
                                        "未 Root 的普通应用无法监听 80/443 特权端口，因此地址需保留 :45763。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                )
                            }
                        }
                    }
                }
            }

            item("about") {
                SettingsGroup(title = "关于与诊断") {
                    SettingRow(
                        title = "诊断与日志",
                        subtitle = "查看真实采集、编码、同步指标",
                        icon = Icons.Rounded.BugReport,
                        onClick = onOpenDiagnostics,
                    )
                    LcDivider(Modifier.padding(horizontal = 18.dp))
                    SettingRow(
                        title = "检查更新",
                        subtitle = updateLabel,
                        icon = Icons.Rounded.SystemUpdate,
                        onClick = onCheckUpdate,
                    )
                    LcDivider(Modifier.padding(horizontal = 18.dp))
                    SettingRow(
                        title = "LoCoView $version",
                        subtitle = "局域网同屏 · 无需账号 · 无云端服务器",
                        icon = Icons.Rounded.Info,
                    )
                }
            }

            item("footer") {
                Text(
                    text = "身份、偏好与聊天都只保存在本机；连接仅发生在同一局域网。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
        )
        LcCard(Modifier.fillMaxWidth()) {
            Column { content() }
        }
    }
}

@Composable
private fun SegmentedRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary
                        else androidx.compose.ui.graphics.Color.Transparent
                    )
                    .clickable { onSelect(index) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun syncModeHint(mode: SyncMode): String = when (mode) {
    SyncMode.REALTIME -> "低延迟（~60ms），网好时用，可能偶发卡顿"
    SyncMode.SYNC -> "均衡（~80ms），默认推荐，全房间统一生效"
    SyncMode.STABLE -> "大缓冲（~200ms），抗 Wi-Fi 波动、更少卡顿"
}

private fun qualityHint(q: com.jzh.locoview.media.encoder.VideoEncoderConfig.Quality): String =
    if (q.width == 0) "跟随屏幕原始分辨率 · ${q.fps} FPS"
    else "${q.width}×${q.height} · ${q.fps} FPS · ${q.bitrate / 1_000_000} Mbps"

private fun codecHint(pref: VideoCodecPreference): String = when (pref) {
    VideoCodecPreference.AUTO -> "优先 H.265，不支持时回退 H.264"
    VideoCodecPreference.H264 -> "兼容性最好"
    VideoCodecPreference.H265 -> "同画质更省带宽，部分设备不支持"
}
