package com.jzh.locoview.tv.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.sync.multidevice.SyncMode
import com.jzh.locoview.tv.TvLogExportServer
import com.jzh.locoview.tv.TvPrefs
import com.jzh.locoview.tv.TvRenderMode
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
    onSetRenderMode: (TvRenderMode) -> Unit,
    onSetScaleMode: (String) -> Unit,
    onUpdateDanmaku: (DanmakuSettings) -> Unit,
    onBuildDiagnosticsReport: () -> String,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var editProfileOpen by remember { mutableStateOf(false) }
    var logExportOpen by remember { mutableStateOf(false) }
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { backFocus.requestFocus() } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .tvCinemaBackdrop()
            .padding(horizontal = 48.dp, vertical = 28.dp),
    ) {
        // 顶部返回栏
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TvActionChip(
                label = "返回首页",
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                onClick = onBack,
                modifier = Modifier.focusRequester(backFocus),
            )
            Spacer(Modifier.width(18.dp))
            Text(
                text = "TV 设置",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = TvPalette.OnInk,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "局域网 $addressLabel · v$version",
                style = MaterialTheme.typography.bodySmall,
                color = TvPalette.OnInkMuted,
            )
        }

        Spacer(Modifier.height(22.dp))

        // 双栏客厅大屏布局：左侧身份与更新卡，右侧分组设置项
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // 左栏：观影身份与设备信息卡
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = TvPalette.InkRaised.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, TvPalette.Hairline),
                modifier = Modifier
                    .width(280.dp)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .size(92.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        listOf(TvPalette.Amber.copy(alpha = 0.24f), TvPalette.InkCard),
                                    ),
                                )
                                .border(2.dp, TvPalette.Amber.copy(alpha = 0.5f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(profile?.avatar ?: "📺", fontSize = 44.sp)
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = profile?.nickname ?: "客厅电视",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = TvPalette.OnInk,
                            maxLines = 1,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "房间聊天与弹幕将显示此身份",
                            style = MaterialTheme.typography.bodySmall,
                            color = TvPalette.OnInkMuted,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(18.dp))
                        TvActionChip(
                            label = "修改头像与昵称",
                            icon = Icons.Rounded.Edit,
                            onClick = { editProfileOpen = true },
                            selected = true,
                        )
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = updateLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = TvPalette.OnInkMuted,
                            textAlign = TextAlign.Center,
                        )
                        TvActionChip(
                            label = "检查版本更新",
                            icon = Icons.Rounded.SystemUpdate,
                            onClick = onCheckUpdate,
                        )
                        TvActionChip(
                            label = "扫码导出日志",
                            icon = Icons.Rounded.QrCode2,
                            onClick = { logExportOpen = true },
                        )
                    }
                }
            }

            // 右栏：精简观影与弹幕设置
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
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

                TvSettingRow(
                    title = "默认画幅模式",
                    subtitle = "推荐「去黑边」：播放前 10 秒内自动识别并过滤弹幕干扰，无需反复点击",
                ) {
                    val curScale = TvScaleMode.fromName(prefs.scaleModeName)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvScaleMode.entries.forEach { mode ->
                            TvActionChip(
                                label = mode.label,
                                selected = curScale == mode,
                                onClick = { onSetScaleMode(mode.name) },
                            )
                        }
                    }
                }

                TvSettingRow(
                    title = "渲染步调（电视补帧适配）",
                    subtitle = "默认「VSync 对齐」消除补帧抽搐；若老电视仍卡可切「即时直出」对比",
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvRenderMode.entries.forEach { mode ->
                            TvActionChip(
                                label = mode.label,
                                selected = prefs.renderMode == mode,
                                onClick = { onSetRenderMode(mode) },
                            )
                        }
                    }
                }

                TvSettingRow(title = "弹幕字号", subtitle = "适配电视客厅观看距离") {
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

                TvSettingRow(title = "弹幕显示发送者", subtitle = "在滚动弹幕前高亮显示发言人名字") {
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
        }
    }

    if (editProfileOpen && profile != null) {
        var nick by remember(profile.nickname) { mutableStateOf(profile.nickname) }
        var avatar by remember(profile.avatar) { mutableStateOf(profile.avatar) }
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

    if (logExportOpen) {
        TvLogExportDialog(
            hostIp = addressLabel,
            reportProvider = onBuildDiagnosticsReport,
            onDismiss = { logExportOpen = false },
        )
    }
}

@Composable
private fun TvLogExportDialog(
    hostIp: String,
    reportProvider: () -> String,
    onDismiss: () -> Unit,
) {
    var downloadUrl by remember { mutableStateOf<String?>(null) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    androidx.compose.runtime.DisposableEffect(hostIp) {
        val validIp = hostIp.trim().takeIf { it.isNotEmpty() && !it.contains("未连接") }
        if (validIp == null) {
            errorMsg = "当前未连接局域网，无法启动日志导出服务"
            onDispose { }
        } else {
            val server = TvLogExportServer(validIp, reportProvider)
            runCatching {
                val url = server.start()
                downloadUrl = url
                qrBitmap = TvLogExportServer.generateQrBitmap(url)
            }.onFailure {
                errorMsg = "启动日志服务失败：${it.message ?: "未知错误"}"
            }
            onDispose { server.stop() }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = TvPalette.InkHigh,
        title = { Text("扫码下载 TV 诊断日志") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                when {
                    errorMsg != null -> {
                        Text(errorMsg.orEmpty(), color = TvPalette.Coral)
                    }
                    qrBitmap != null -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White,
                            modifier = Modifier.size(210.dp),
                        ) {
                            Image(
                                bitmap = qrBitmap!!.asImageBitmap(),
                                contentDescription = "TV 诊断日志下载二维码",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(10.dp),
                            )
                        }
                        Text(
                            text = "请用同一局域网下的手机微信/浏览器扫码下载",
                            style = MaterialTheme.typography.bodySmall,
                            color = TvPalette.OnInkMuted,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = downloadUrl.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = TvPalette.Amber,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭", color = TvPalette.Amber) }
        },
    )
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
        containerColor = TvPalette.InkCard,
        focusedColor = TvPalette.Amber,
        selected = selected,
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(text = emoji, fontSize = 24.sp)
        }
    }
}

@Composable
private fun TvSettingRow(
    title: String,
    subtitle: String,
    control: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = TvPalette.InkRaised.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, TvPalette.Hairline.copy(alpha = 0.8f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = TvPalette.OnInk,
                )
                Spacer(Modifier.height(4.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TvPalette.OnInkMuted)
            }
            Spacer(Modifier.width(16.dp))
            control()
        }
    }
}
