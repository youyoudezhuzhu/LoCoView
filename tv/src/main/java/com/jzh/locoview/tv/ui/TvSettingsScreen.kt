package com.jzh.locoview.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.sync.multidevice.SyncMode
import com.jzh.locoview.tv.TvPrefs
import kotlinx.coroutines.delay

@Composable
fun TvSettingsScreen(
    profile: UserProfile?,
    prefs: TvPrefs,
    addressLabel: String,
    version: String,
    updateLabel: String,
    onUpdateProfile: (String, String) -> Unit,
    onCheckUpdate: () -> Unit,
    onSetDisplayMode: (MessageDisplayMode) -> Unit,
    onSetSyncMode: (SyncMode) -> Unit,
    onUpdateDanmaku: (DanmakuSettings) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var editProfileOpen by remember { mutableStateOf(false) }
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

        // 1. 观影身份（头像 + 昵称）
        TvSettingRow(title = "电视观影身份", subtitle = "头像与昵称会显示在房间聊天和弹幕中") {
            TvActionChip(
                label = "${profile?.avatar ?: "📺"} ${profile?.nickname ?: "客厅电视"} · 修改",
                onClick = { editProfileOpen = true },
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

        TvSettingRow(title = "在线更新", subtitle = updateLabel) {
            TvActionChip(label = "检查更新", onClick = onCheckUpdate)
        }
    }

    if (editProfileOpen && profile != null) {
        var nick by remember(profile.nickname) { mutableStateOf(profile.nickname) }
        var avatar by remember(profile.avatar) { mutableStateOf(profile.avatar) }
        // 打开时直接把焦点放到当前头像：既能看到当前选择，也避免先聚焦昵称框弹出软键盘。
        val initialAvatar = UserProfile.AVATAR_CHOICES.firstOrNull { it == profile.avatar }
            ?: UserProfile.AVATAR_CHOICES.first()
        val initialAvatarIndex = UserProfile.AVATAR_CHOICES.indexOf(initialAvatar).coerceAtLeast(0)
        val avatarListState = rememberLazyListState(
            initialFirstVisibleItemIndex = (initialAvatarIndex - 1).coerceAtLeast(0),
        )
        val initialAvatarFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            delay(100)
            runCatching { initialAvatarFocus.requestFocus() }
        }

        AlertDialog(
            onDismissRequest = { editProfileOpen = false },
            containerColor = TvPalette.InkHigh,
            title = { Text("修改观影身份") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(avatar, fontSize = 36.sp)
                        Spacer(Modifier.width(14.dp))
                        OutlinedTextField(
                            value = nick,
                            onValueChange = { if (it.length <= UserProfile.MAX_NICKNAME_LENGTH) nick = it },
                            singleLine = true,
                            label = { Text("昵称") },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = "选择头像（方向键左右浏览）",
                        style = MaterialTheme.typography.labelMedium,
                        color = TvPalette.OnInkMuted,
                    )
                    LazyRow(
                        state = avatarListState,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(UserProfile.AVATAR_CHOICES, key = { it }) { emoji ->
                            TvAvatarChoice(
                                emoji = emoji,
                                selected = avatar == emoji,
                                onClick = { avatar = emoji },
                                modifier = if (emoji == initialAvatar) {
                                    Modifier.focusRequester(initialAvatarFocus)
                                } else {
                                    Modifier
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateProfile(nick, avatar)
                        editProfileOpen = false
                    },
                    enabled = nick.isNotBlank(),
                ) { Text("保存", color = TvPalette.Amber) }
            },
            dismissButton = {
                TextButton(onClick = { editProfileOpen = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun TvAvatarChoice(
    emoji: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.size(52.dp),
        shape = RoundedCornerShape(14.dp),
        containerColor = if (selected) TvPalette.AmberContainer.copy(alpha = 0.8f) else TvPalette.InkCard,
        selected = selected,
    ) { focused ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = emoji,
                fontSize = 26.sp,
                color = if (focused) TvPalette.OnAmber else TvPalette.OnInk,
            )
        }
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
