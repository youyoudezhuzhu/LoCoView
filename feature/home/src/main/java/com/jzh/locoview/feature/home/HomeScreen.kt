package com.jzh.locoview.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.RoomSummary
import androidx.compose.foundation.layout.widthIn

/**
 * 首页（docs/UI_DESIGN.md §4）。
 *
 * 布局原则：
 * - 顶部一行解决"我是谁 + 发现状态"，不做 AppBar（省垂直空间给房间列表）；
 * - 房间卡片信息密度高但只用一行副标题，避免变成表格；
 * - 空状态必须是**可行动的**（三个引导），不是一句"暂无数据"。
 *
 * 这个 Composable 是纯函数式：所有状态由参数传入，事件用 lambda 回调。
 * 这样可以在没有 ViewModel 的情况下做 @Preview，也便于测 UI 快照。
 */
@Composable
fun HomeScreen(
    profileEmoji: String,
    profileNickname: String,
    lanName: String?,
    scanning: Boolean,
    scanFailed: Boolean,
    rooms: List<RoomSummary>,
    onCreateRoom: () -> Unit,
    onJoinRoom: (RoomSummary) -> Unit,
    onOpenProfile: () -> Unit,
    onScanQr: () -> Unit,
    onJoinByIp: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            HomeHeader(
                profileEmoji = profileEmoji,
                profileNickname = profileNickname,
                onOpenProfile = onOpenProfile,
                onOpenSettings = onOpenSettings,
            )
            LanStatusBar(lanName = lanName, scanning = scanning, onRefresh = onRefresh)
            Spacer(Modifier.height(8.dp))
            if (rooms.isEmpty()) {
                EmptyRooms(
                    scanning = scanning,
                    scanFailed = scanFailed,
                    onCreateRoom = onCreateRoom,
                    onScanQr = onScanQr,
                    onJoinByIp = onJoinByIp,
                )
            } else {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 20.dp, end = 20.dp, bottom = 120.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        Text(
                            text = androidx.compose.ui.res.stringResource(
                                com.jzh.locoview.feature.home.R.string.home_nearby_rooms
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    items(rooms, key = { it.roomId }) { room ->
                        RoomCard(room = room, onClick = { onJoinRoom(room) })
                    }
                }
            }
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ExtendedFloatingActionButton(
                onClick = onCreateRoom,
                icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                text = { Text(androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_create_room)) },
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onScanQr) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_join_by_qr))
                }
                TextButton(onClick = onJoinByIp) {
                    Text(androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_join_by_ip))
                }
            }
        }
    }
}

@Composable
private fun HomeHeader(
    profileEmoji: String,
    profileNickname: String,
    onOpenProfile: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🎬", fontSize = 22.sp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "LoCoView",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.slogan),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 30.dp),
            )
        }
        // 自己的头像 + 昵称：点击打开资料编辑
        Surface(
            onClick = onOpenProfile,
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(profileEmoji, fontSize = 16.sp)
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    profileNickname,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 110.dp),
                )
            }
        }
        IconButton(onClick = onOpenSettings) {
            Icon(
                Icons.Rounded.Refresh,
                contentDescription = "设置",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LanStatusBar(lanName: String?, scanning: Boolean, onRefresh: () -> Unit) {
    val alpha by animateFloatAsState(
        targetValue = if (scanning) 0.35f else 1f,
        animationSpec = tween(600),
        label = "scanAlpha",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (lanName != null) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
            contentDescription = null,
            modifier = Modifier.size(16.dp).alpha(alpha),
            tint = if (lanName != null) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (scanning) {
                androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_scanning)
            } else if (lanName != null) {
                androidx.compose.ui.res.stringResource(
                    com.jzh.locoview.feature.home.R.string.home_lan_connected, lanName
                )
            } else {
                androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_lan_unknown)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRefresh, modifier = Modifier.size(32.dp)) {
            Icon(
                Icons.Rounded.Refresh,
                contentDescription = "刷新",
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun RoomCard(room: RoomSummary, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                Text(room.hostAvatar, fontSize = 24.sp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        room.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (room.hasPassword) {
                        Spacer(Modifier.width(6.dp))
                        Text("🔒", fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = buildString {
                        append(room.hostNickname)
                        append("  ·  ")
                        append(room.memberCount)
                        append('/')
                        append(room.maxMembers)
                        append(" 人")
                        if (room.sharing.active) {
                            append("  ·  ")
                            append(room.sharing.qualityLabel)
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            val sharing = room.sharing.active
            AssistChip(
                onClick = onClick,
                label = {
                    Text(
                        if (sharing) {
                            androidx.compose.ui.res.stringResource(
                                com.jzh.locoview.feature.home.R.string.home_sharing_now
                            )
                        } else {
                            androidx.compose.ui.res.stringResource(
                                com.jzh.locoview.feature.home.R.string.home_idle
                            )
                        }
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    labelColor = if (sharing) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    containerColor = if (sharing) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surface,
                ),
                border = null,
            )
        }
    }
}

@Composable
private fun EmptyRooms(
    scanning: Boolean,
    scanFailed: Boolean,
    onCreateRoom: () -> Unit,
    onScanQr: () -> Unit,
    onJoinByIp: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("🍿", fontSize = 48.sp)
        Spacer(Modifier.height(16.dp))
        Text(
            androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_no_rooms_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (scanFailed) {
                androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_scan_failed)
            } else {
                androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_no_rooms_hint)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        AnimatedVisibility(visible = true, enter = fadeIn(), exit = fadeOut()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AssistChip(onClick = onScanQr, label = {
                        Text(androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_join_by_qr))
                    })
                    AssistChip(onClick = onJoinByIp, label = {
                        Text(androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_join_by_ip))
                    })
                }
                Spacer(Modifier.height(12.dp))
                AssistChip(onClick = onCreateRoom, label = {
                    Text(androidx.compose.ui.res.stringResource(com.jzh.locoview.feature.home.R.string.home_create_room))
                }, leadingIcon = {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                })
            }
        }
    }
}
