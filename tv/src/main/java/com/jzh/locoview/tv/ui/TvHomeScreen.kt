package com.jzh.locoview.tv.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.tv.TvPendingJoin

@Composable
fun TvHomeScreen(
    profile: UserProfile?,
    rooms: List<RoomSummary>,
    addressLabel: String,
    busy: Boolean,
    pendingJoin: TvPendingJoin?,
    onJoinRoom: (RoomSummary) -> Unit,
    onManualJoin: (host: String, port: Int) -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onSubmitPassword: (String) -> Unit,
    onDismissPassword: () -> Unit,
) {
    var manualOpen by remember { mutableStateOf(false) }
    val firstFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { firstFocus.requestFocus() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvPalette.Ink)
            .padding(horizontal = 42.dp, vertical = 28.dp),
    ) {
        // 顶部 TV 导航栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Tv,
                contentDescription = null,
                tint = TvPalette.Amber,
                modifier = Modifier.size(34.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "LoCoView TV",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = TvPalette.OnInk,
                )
                Text(
                    text = "局域网同屏放映 · 本机 $addressLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = TvPalette.OnInkMuted,
                )
            }
            if (profile != null) {
                Text(
                    text = "${profile.avatar} ${profile.nickname}",
                    style = MaterialTheme.typography.titleSmall,
                    color = TvPalette.OnInkMuted,
                    modifier = Modifier.padding(end = 18.dp),
                )
            }
            TvActionChip(
                label = "刷新",
                icon = Icons.Rounded.Refresh,
                onClick = onRefresh,
                modifier = if (rooms.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier,
            )
            Spacer(Modifier.width(12.dp))
            TvActionChip(
                label = "输入地址",
                icon = Icons.Rounded.Link,
                onClick = { manualOpen = true },
            )
            Spacer(Modifier.width(12.dp))
            TvActionChip(
                label = "设置",
                icon = Icons.Rounded.Settings,
                onClick = onOpenSettings,
            )
        }

        Spacer(Modifier.height(26.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "附近的放映室",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = TvPalette.OnInk,
            )
            Spacer(Modifier.width(12.dp))
            if (busy) {
                CircularProgressIndicator(
                    color = TvPalette.Amber,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Text(
                    text = "${rooms.size} 个房间 · 方向键选择，按确认键直接观看",
                    style = MaterialTheme.typography.bodySmall,
                    color = TvPalette.OnInkMuted,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        if (rooms.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "正在搜寻同一 Wi-Fi / 局域网内的放映室…",
                        style = MaterialTheme.typography.titleMedium,
                        color = TvPalette.OnInkMuted,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "请确保手机或电脑端的 LoCoView 已开启房间并连在同一个路由器下",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TvPalette.OnInkMuted.copy(alpha = 0.7f),
                    )
                    Spacer(Modifier.height(22.dp))
                    TvActionChip(
                        label = "手动输入 IP 和端口加入",
                        icon = Icons.Rounded.Link,
                        onClick = { manualOpen = true },
                        selected = true,
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(6.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(rooms, key = { "${it.roomId}@${it.hostAddress}:${it.controlPort}" }) { room ->
                    val isFirst = rooms.firstOrNull()?.roomId == room.roomId
                    TvRoomCard(
                        room = room,
                        onClick = { onJoinRoom(room) },
                        modifier = if (isFirst) Modifier.focusRequester(firstFocus) else Modifier,
                    )
                }
            }
        }
    }

    if (manualOpen) {
        TvManualJoinDialog(
            onDismiss = { manualOpen = false },
            onJoin = { h, p ->
                manualOpen = false
                onManualJoin(h, p)
            },
        )
    }

    pendingJoin?.let { pending ->
        var pw by remember(pending.host, pending.port, pending.error) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = onDismissPassword,
            containerColor = TvPalette.InkHigh,
            title = { Text("输入房间密码 · ${pending.name.ifBlank { pending.host }}") },
            text = {
                Column {
                    OutlinedTextField(
                        value = pw,
                        onValueChange = { pw = it },
                        label = { Text("房间密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    if (!pending.error.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(pending.error, color = TvPalette.Coral, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onSubmitPassword(pw) }, enabled = pw.isNotBlank()) {
                    Text("加入并观看", color = TvPalette.Amber)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissPassword) { Text("取消") }
            },
        )
    }
}

@Composable
private fun TvRoomCard(
    room: RoomSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = room.hostAvatar, fontSize = 26.sp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = room.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TvPalette.OnInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${room.hostNickname} · ${room.hostAddress}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TvPalette.OnInkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (room.hasPassword) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "有密码",
                        tint = TvPalette.Amber,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvLiveDot(active = room.sharing.active)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (room.sharing.active) "正在共享 · ${room.sharing.qualityLabel}" else "等待共享",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (room.sharing.active) TvPalette.Mint else TvPalette.OnInkMuted,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${room.memberCount}/${room.maxMembers} 人",
                    style = MaterialTheme.typography.labelMedium,
                    color = TvPalette.OnInkMuted,
                )
            }
        }
    }
}

@Composable
private fun TvManualJoinDialog(
    onDismiss: () -> Unit,
    onJoin: (host: String, port: Int) -> Unit,
) {
    var addr by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = TvPalette.InkHigh,
        title = { Text("手动加入房间") },
        text = {
            Column {
                OutlinedTextField(
                    value = addr,
                    onValueChange = { addr = it },
                    label = { Text("IP:端口（如 192.168.31.160:38123）") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            val parts = addr.trim().split(":")
            val port = parts.getOrNull(1)?.toIntOrNull() ?: 0
            TextButton(
                onClick = { onJoin(parts[0], port) },
                enabled = parts.size == 2 && parts[0].isNotBlank() && port in 1..65535,
            ) {
                Text("连接", color = TvPalette.Amber)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
