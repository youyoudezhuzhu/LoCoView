package com.jzh.locoview.tv.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
    var focusedRoomId by remember { mutableStateOf<String?>(null) }
    val firstFocus = remember { FocusRequester() }

    val heroRoom = remember(rooms, focusedRoomId) {
        rooms.firstOrNull { it.roomId == focusedRoomId } ?: rooms.firstOrNull()
    }

    LaunchedEffect(rooms.isEmpty()) {
        kotlinx.coroutines.delay(60)
        runCatching { firstFocus.requestFocus() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .tvCinemaBackdrop()
            .padding(horizontal = 44.dp, vertical = 20.dp),
    ) {
        // 顶部影院导航条
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Brush.linearGradient(listOf(TvPalette.Amber, Color(0xFFE08C32)))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tv,
                    contentDescription = null,
                    tint = TvPalette.OnAmber,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "LoCoView",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.4.sp,
                    ),
                    color = TvPalette.OnInk,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(TvPalette.AmberContainer)
                        .border(1.dp, TvPalette.Amber.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "TV",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = TvPalette.Amber,
                    )
                }
            }
            Spacer(Modifier.width(18.dp))
            // 局域网状态胶囊
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(TvPalette.InkRaised.copy(alpha = 0.9f))
                    .border(1.dp, TvPalette.Hairline, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Wifi,
                    contentDescription = null,
                    tint = TvPalette.Mint,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = addressLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = TvPalette.OnInkMuted,
                )
            }

            Spacer(Modifier.weight(1f))

            if (profile != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .padding(end = 14.dp)
                        .clip(CircleShape)
                        .background(TvPalette.InkRaised.copy(alpha = 0.85f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(text = profile.avatar, fontSize = 15.sp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = profile.nickname,
                        style = MaterialTheme.typography.labelLarge,
                        color = TvPalette.OnInk,
                    )
                }
            }
            TvActionChip(
                label = "刷新",
                icon = Icons.Rounded.Refresh,
                onClick = onRefresh,
            )
            Spacer(Modifier.width(10.dp))
            TvActionChip(
                label = "输入地址",
                icon = Icons.Rounded.Link,
                onClick = { manualOpen = true },
            )
            Spacer(Modifier.width(10.dp))
            TvActionChip(
                label = "设置",
                icon = Icons.Rounded.Settings,
                onClick = onOpenSettings,
            )
        }

        Spacer(Modifier.height(14.dp))

        if (rooms.isEmpty()) {
            TvEmptyRadarStage(
                busy = busy,
                firstFocus = firstFocus,
                onManualJoin = { manualOpen = true },
                onRefresh = onRefresh,
                modifier = Modifier.weight(1f),
            )
        } else {
            // 上半区：当前落焦房间的沉浸式 Hero 焦点舞台（严格适配 960x540dp 1080p 电视高度，不裁切）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                AnimatedContent(
                    targetState = heroRoom,
                    transitionSpec = {
                        (fadeIn(tween(240)) + slideInVertically(tween(240)) { it / 12 }) togetherWith
                            fadeOut(tween(150))
                    },
                    label = "heroRoom",
                ) { room ->
                    if (room != null) {
                        TvHeroRoomBanner(room = room, busy = busy)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 下半区：横向 16:9 影厅海报轨道
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "局域网放映室",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = TvPalette.OnInk,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "${rooms.size} 场正在线 · 方向键切换，确认键直接入座观影",
                    style = MaterialTheme.typography.bodySmall,
                    color = TvPalette.OnInkMuted,
                )
            }
            Spacer(Modifier.height(6.dp))

            // 预留 16dp 左右内边距，防止首张卡片 1.06x 聚焦放大时左侧边框被 LazyRow 裁切。
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                itemsIndexed(rooms, key = { _, it -> "${it.roomId}@${it.hostAddress}:${it.controlPort}" }) { idx, room ->
                    TvCinemaRoomCard(
                        room = room,
                        onClick = { onJoinRoom(room) },
                        onFocused = { focusedRoomId = room.roomId },
                        modifier = if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier,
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
private fun TvHeroRoomBanner(room: RoomSummary, busy: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = TvPalette.InkRaised.copy(alpha = 0.78f),
        border = BorderStroke(1.dp, TvPalette.Hairline.copy(alpha = 0.7f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            TvPalette.Amber.copy(alpha = if (room.sharing.active) 0.11f else 0.05f),
                            Color.Transparent,
                            TvPalette.Mint.copy(alpha = if (room.sharing.active) 0.09f else 0.03f),
                        ),
                    ),
                )
                .padding(horizontal = 28.dp, vertical = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (room.sharing.active) TvPalette.MintContainer
                                    else TvPalette.InkHigh
                                )
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            TvLiveDot(active = room.sharing.active, pulse = room.sharing.active)
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = if (room.sharing.active) {
                                    buildString {
                                        append("正在放映 · ${room.sharing.qualityLabel}")
                                        if (room.sharing.hasAudio) append(" · 有声")
                                    }
                                } else {
                                    "等待共享画面"
                                },
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (room.sharing.active) TvPalette.Mint else TvPalette.OnInkMuted,
                            )
                        }
                        if (room.hasPassword) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(TvPalette.AmberContainer)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Rounded.Lock, null, tint = TvPalette.Amber, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("需密码", style = MaterialTheme.typography.labelSmall, color = TvPalette.Amber)
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Text(
                        text = room.name,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 28.sp,
                        ),
                        color = TvPalette.OnInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(Modifier.height(6.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            text = "${room.hostAvatar} 房主 ${room.hostNickname}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TvPalette.OnInkMuted,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Groups, null, tint = TvPalette.OnInkMuted, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "${room.memberCount} / ${room.maxMembers} 人在座",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TvPalette.OnInkMuted,
                            )
                        }
                        Text(
                            text = room.hostAddress,
                            style = MaterialTheme.typography.bodySmall,
                            color = TvPalette.OnInkMuted.copy(alpha = 0.65f),
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (busy) {
                            CircularProgressIndicator(
                                color = TvPalette.Amber,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("正在连接放映室…", style = MaterialTheme.typography.labelLarge, color = TvPalette.Amber)
                        } else {
                            Icon(Icons.Rounded.PlayArrow, null, tint = TvPalette.Amber, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "按确认键立即进入观影",
                                style = MaterialTheme.typography.labelLarge,
                                color = TvPalette.Amber,
                            )
                        }
                    }
                }

                // 右侧柔光头像徽章
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(
                                    TvPalette.Amber.copy(alpha = 0.22f),
                                    TvPalette.InkCard.copy(alpha = 0.6f),
                                ),
                            ),
                        )
                        .border(1.5.dp, TvPalette.Amber.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = room.hostAvatar, fontSize = 40.sp)
                }
            }
        }
    }
}

@Composable
private fun TvCinemaRoomCard(
    room: RoomSummary,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.size(width = 280.dp, height = 132.dp),
        shape = RoundedCornerShape(20.dp),
        focusedScale = 1.06f,
        onFocusStateChanged = { if (it) onFocused() },
    ) { focused ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        listOf(
                            if (focused) TvPalette.Amber.copy(alpha = 0.16f) else Color.Transparent,
                            Color.Transparent,
                            if (room.sharing.active) TvPalette.Mint.copy(alpha = 0.10f) else Color.Transparent,
                        ),
                    ),
                )
                .padding(18.dp),
        ) {
            // 右上角柔化大头像水印
            Text(
                text = room.hostAvatar,
                fontSize = 44.sp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 2.dp),
            )

            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (room.sharing.active) TvPalette.MintContainer
                                else TvPalette.InkRaised
                            )
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        TvLiveDot(active = room.sharing.active)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (room.sharing.active) room.sharing.qualityLabel else "等待共享",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (room.sharing.active) TvPalette.Mint else TvPalette.OnInkMuted,
                            maxLines = 1,
                        )
                    }
                    if (room.hasPassword) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "有密码",
                            tint = TvPalette.Amber,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }

                Column {
                    Text(
                        text = room.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TvPalette.OnInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = room.hostNickname,
                            style = MaterialTheme.typography.bodySmall,
                            color = TvPalette.OnInkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${room.memberCount}/${room.maxMembers} 人",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (focused) TvPalette.Amber else TvPalette.OnInkMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvEmptyRadarStage(
    busy: Boolean,
    firstFocus: FocusRequester,
    onManualJoin: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "radar")
    val pulseScale by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "radarScale",
    )

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = TvPalette.InkRaised.copy(alpha = 0.82f),
            border = BorderStroke(1.dp, TvPalette.Hairline),
            modifier = Modifier.fillMaxWidth(0.76f),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 42.dp, vertical = 38.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(86.dp)
                            .scale(pulseScale)
                            .clip(CircleShape)
                            .background(TvPalette.Amber.copy(alpha = 0.14f)),
                    )
                    Box(
                        modifier = Modifier
                            .size(58.dp)
                            .clip(CircleShape)
                            .background(TvPalette.AmberContainer)
                            .border(1.5.dp, TvPalette.Amber.copy(alpha = 0.5f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (busy) {
                            CircularProgressIndicator(color = TvPalette.Amber, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
                        } else {
                            Icon(Icons.Rounded.Wifi, null, tint = TvPalette.Amber, modifier = Modifier.size(28.dp))
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    text = "正在搜寻同一局域网内的放映室…",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = TvPalette.OnInk,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "在手机或平板打开 LoCoView 创建房间，连接同一 Wi-Fi 后这里会自动出现",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TvPalette.OnInkMuted,
                )
                Spacer(Modifier.height(26.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvActionChip(
                        label = "手动输入 IP 和端口",
                        icon = Icons.Rounded.Link,
                        onClick = onManualJoin,
                        selected = true,
                        modifier = Modifier.focusRequester(firstFocus),
                    )
                    TvActionChip(
                        label = "重新扫描",
                        icon = Icons.Rounded.Refresh,
                        onClick = onRefresh,
                    )
                }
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
            // 兼容中文电视输入法的全角冒号「：」及首尾空格。
            val normalized = addr.trim().replace('：', ':')
            val parts = normalized.split(":")
            val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
            val host = parts.getOrNull(0)?.trim().orEmpty()
            TextButton(
                onClick = { onJoin(host, port) },
                enabled = parts.size == 2 && host.isNotBlank() && port in 1..65535,
            ) {
                Text("连接", color = TvPalette.Amber)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
