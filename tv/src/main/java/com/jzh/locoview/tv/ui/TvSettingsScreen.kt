package com.jzh.locoview.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.sync.multidevice.SyncMode
import com.jzh.locoview.tv.TvPrefs

@Composable
fun TvSettingsScreen(
    profile: UserProfile?,
    prefs: TvPrefs,
    addressLabel: String,
    version: String,
    onUpdateProfile: (String, String) -> Unit,
    onSetDisplayMode: (MessageDisplayMode) -> Unit,
    onSetSyncMode: (SyncMode) -> Unit,
    onUpdateDanmaku: (DanmakuSettings) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var editNickOpen by remember { mutableStateOf(false) }
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { backFocus.requestFocus() } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvPalette.Ink)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 42.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvActionChip(
                label = "返回",
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                onClick = onBack,
                modifier = Modifier.focusRequester(backFocus),
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = "TV 设置（精简观影版）",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = TvPalette.OnInk,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "$addressLabel · v$version",
                style = MaterialTheme.typography.bodySmall,
                color = TvPalette.OnInkMuted,
            )
        }

        // 1. 观影身份
        TvSettingRow(title = "电视观影昵称", subtitle = "在房间聊天与弹幕中显示的名字") {
            TvActionChip(
                label = "${profile?.avatar ?: "📺"} ${profile?.nickname ?: "客厅电视"} · 修改",
                onClick = { editNickOpen = true },
            )
        }

        // 2. 消息模式
        TvSettingRow(title = "默认消息模式", subtitle = "观影时屏幕叠加的消息样式") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MessageDisplayMode.entries.forEach { mode ->
                    TvActionChip(
                        label = when (mode) {
                            MessageDisplayMode.LIVE -> "直播留言"
                            MessageDisplayMode.DANMAKU -> "滚动弹幕"
                            MessageDisplayMode.OFF -> "纯净无字"
                        },
                        selected = prefs.displayMode == mode,
                        onClick = { onSetDisplayMode(mode) },
                    )
                }
            }
        }

        // 3. 同步策略
        TvSettingRow(title = "播放同步策略", subtitle = "局域网稳定选「实时」，Wi-Fi 偶发波动选「稳定」") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SyncMode.entries.forEach { mode ->
                    TvActionChip(
                        label = mode.labelZh,
                        selected = prefs.syncMode == mode,
                        onClick = { onSetSyncMode(mode) },
                    )
                }
            }
        }

        // 4. 弹幕字号 & 发送者昵称
        TvSettingRow(title = "弹幕字号", subtitle = "适配电视观看距离") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(14, 18, 22, 26).forEach { sp ->
                    TvActionChip(
                        label = "${sp}sp",
                        selected = prefs.danmaku.fontSizeSp == sp,
                        onClick = { onUpdateDanmaku(prefs.danmaku.copy(fontSizeSp = sp)) },
                    )
                }
            }
        }

        TvSettingRow(title = "弹幕显示发送者", subtitle = "在弹幕前显示发言人昵称") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionChip(
                    label = "显示名字",
                    selected = prefs.danmaku.showNickname,
                    onClick = { onUpdateDanmaku(prefs.danmaku.copy(showNickname = true)) },
                )
                TvActionChip(
                    label = "仅正文",
                    selected = !prefs.danmaku.showNickname,
                    onClick = { onUpdateDanmaku(prefs.danmaku.copy(showNickname = false)) },
                )
            }
        }
    }

    if (editNickOpen && profile != null) {
        var nick by remember(profile.nickname) { mutableStateOf(profile.nickname) }
        AlertDialog(
            onDismissRequest = { editNickOpen = false },
            containerColor = TvPalette.InkHigh,
            title = { Text("修改观影昵称") },
            text = {
                OutlinedTextField(
                    value = nick,
                    onValueChange = { if (it.length <= 16) nick = it },
                    singleLine = true,
                    label = { Text("昵称") },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateProfile(nick, profile.avatar)
                        editNickOpen = false
                    },
                    enabled = nick.isNotBlank(),
                ) { Text("保存", color = TvPalette.Amber) }
            },
            dismissButton = {
                TextButton(onClick = { editNickOpen = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun TvSettingRow(
    title: String,
    subtitle: String,
    control: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(TvPalette.InkCard, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .padding(horizontal = 24.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = TvPalette.OnInk)
            Spacer(Modifier.height(4.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TvPalette.OnInkMuted)
        }
        Spacer(Modifier.width(16.dp))
        control()
    }
}
