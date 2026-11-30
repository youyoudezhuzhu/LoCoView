package com.jzh.locoview.feature.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.design.LcMotion
import com.jzh.locoview.core.design.LcPageBackground
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.LcSurface
import com.jzh.locoview.core.design.onSurfaceFaintCompat
import com.jzh.locoview.core.design.LiveDot
import com.jzh.locoview.core.model.RoomSummary

/**
 * 首页。
 *
 * ## 布局思路
 *
 * 不做 AppBar、不做底部 Tab——这个应用只有"看片"一个主线。
 * 顶部一行解决「我是谁 + 网络状态 + 设置」，下面全是房间。
 *
 * ## 视觉层级（只靠三种手段区分，不用分割线）
 *
 * 1. **字号 + 字重**：房间名 16sp Medium，副标题 12.5sp Normal；
 * 2. **面色阶梯**：卡片比页面亮一档，选中态用强调容器色；
 * 3. **留白**：组之间 24dp，卡片内 16dp。
 *
 * ## 空状态
 *
 * 必须有"可行动的下一步"，不是一句"暂无数据"。
 * 三种情况给三种引导：正在扫描 / 扫描失败 / 真的没有房间。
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
    /** 浏览器模式地址（共享中才非空）。 */
    browserModeUrl: String? = null,
    onOpenBrowserMode: (() -> Unit)? = null,
) {
    LcPageBackground(modifier = modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            HomeHeader(
                profileEmoji = profileEmoji,
                profileNickname = profileNickname,
                onOpenProfile = onOpenProfile,
                onOpenSettings = onOpenSettings,
            )
            LanStatusRow(
                lanName = lanName,
                scanning = scanning,
                failReason = if (scanFailed) "自动发现失败" else null,
                onRefresh = onRefresh,
            )

            // 浏览器模式提示条（共享中才显示）
            if (browserModeUrl != null && onOpenBrowserMode != null) {
                BrowserModeBanner(url = browserModeUrl, onClick = onOpenBrowserMode)
            }

            Spacer(Modifier.height(LcSpace.sm))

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
                        start = LcSpace.pageH,
                        end = LcSpace.pageH,
                        bottom = 120.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(LcSpace.md),
                ) {
                    item {
                        SectionLabel(
                            text = "附近的房间",
                            count = rooms.size,
                            modifier = Modifier.padding(top = LcSpace.xs, bottom = LcSpace.xxs),
                        )
                    }
                    items(rooms, key = { it.roomId }) { room ->
                        RoomCard(room = room, onClick = { onJoinRoom(room) })
                    }
                }
            }
        }

        // 底部操作（浮起，不占列表空间）
        BottomActions(
            onCreateRoom = onCreateRoom,
            onScanQr = onScanQr,
            onJoinByIp = onJoinByIp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = LcSpace.xxl),
        )
    }
}

// ══════════════════════ 顶部 ══════════════════════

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
            .padding(start = LcSpace.pageH, end = LcSpace.md, top = LcSpace.xxl, bottom = LcSpace.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "LoCoView",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "不同屏幕，同一幕。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 1.dp),
            )
        }

        // 头像 + 昵称：可点击进入编辑
        Box(
            modifier = Modifier
                .clip(LcShape.pill)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(onClick = onOpenProfile)
                .padding(horizontal = 6.dp, vertical = 5.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    EmojiText(profileEmoji, size = 17)
                }
                Spacer(Modifier.width(7.dp))
                Text(
                    text = profileNickname,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 92.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
        }
        Spacer(Modifier.width(2.dp))
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .clickable(onClick = onOpenSettings),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Settings,
                contentDescription = "设置",
                modifier = Modifier.size(19.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LanStatusRow(
    lanName: String?,
    scanning: Boolean,
    failReason: String?,
    onRefresh: () -> Unit,
) {
    // 扫描时图标轻微呼吸，暗示"在进行中"而不是"卡住了"
    val alpha by animateFloatAsState(
        targetValue = if (scanning) 0.45f else 1f,
        animationSpec = tween(LcMotion.BREATH_MS / 2),
        label = "scanPulse",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LcSpace.pageH, vertical = LcSpace.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (lanName != null) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
            contentDescription = null,
            modifier = Modifier.size(14.dp).alpha(alpha),
            tint = when {
                lanName == null -> MaterialTheme.colorScheme.error
                scanning -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.primary
            },
        )
        Spacer(Modifier.width(LcSpace.sm))
        Text(
            text = when {
                scanning -> "正在发现附近房间…"
                lanName != null -> lanName
                else -> "未连接局域网"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (failReason != null) {
            Text(
                text = failReason,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.width(LcSpace.sm))
        }
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .clickable(onClick = onRefresh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Refresh,
                contentDescription = "重新扫描",
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.onSurfaceFaintCompat,
            )
        }
    }
}

/** 浏览器模式提示条：共享中显示，点开可复制地址或展示二维码。 */
@Composable
private fun BrowserModeBanner(url: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LcSpace.pageH, vertical = LcSpace.xs)
    ) {
        LcSurface.card(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
            selected = true,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = LcSpace.md, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.DevicesOther,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(LcSpace.sm))
                Column(Modifier.weight(1f)) {
                    Text(
                        "浏览器也能看",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        url,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "打开",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

// ══════════════════════ 房间卡片 ══════════════════════

@Composable
private fun RoomCard(room: RoomSummary, onClick: () -> Unit) {
    val sharing = room.sharing.active
    LcSurface.card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(LcSpace.cardPad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 头像块
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(LcShape.radiusMd)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.surfaceContainerHighest,
                                MaterialTheme.colorScheme.surfaceContainer,
                            )
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                EmojiText(room.hostAvatar, size = 24)
            }
            Spacer(Modifier.width(LcSpace.md))

            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = room.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (room.hasPassword) {
                        Spacer(Modifier.width(5.dp))
                        Text("🔒", fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = buildString {
                        append(room.hostNickname)
                        append(" · ")
                        append(room.memberCount)
                        append('/')
                        append(room.maxMembers)
                        append(" 人")
                        if (sharing) {
                            append(" · ")
                            append(room.sharing.qualityLabel)
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(LcSpace.sm))

            // 状态 pill：共享中带呼吸点
            if (sharing) {
                Row(
                    modifier = Modifier
                        .clip(LcShape.pill)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiveDot(size = 6.dp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "共享中",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            } else {
                Text(
                    text = "空闲",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                    modifier = Modifier
                        .clip(LcShape.pill)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String, count: Int, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
        )
    }
}

// ══════════════════════ 空态与底部 ══════════════════════

@Composable
private fun EmptyRooms(
    scanning: Boolean,
    scanFailed: Boolean,
    onCreateRoom: () -> Unit,
    onScanQr: () -> Unit,
    onJoinByIp: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = LcSpace.xxxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("🎬", fontSize = 44.sp)
        Spacer(Modifier.height(LcSpace.lg))
        Text(
            text = when {
                scanFailed -> "自动发现失败"
                scanning -> "正在寻找放映厅"
                else -> "附近还没有房间"
            },
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(LcSpace.sm))
        Text(
            text = when {
                scanFailed -> "部分路由器会屏蔽广播。可以用二维码或手动输入 IP 加入。"
                scanning -> "确保大家连着同一个 Wi-Fi"
                else -> "让一个人创建房间，其他人就能在这里看到"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            lineHeight = 21.sp,
        )
        Spacer(Modifier.height(LcSpace.xxl))
        Row(horizontalArrangement = Arrangement.spacedBy(LcSpace.sm)) {
            SecondaryAction("扫码加入", onScanQr)
            SecondaryAction("输入 IP", onJoinByIp)
        }
        Spacer(Modifier.height(LcSpace.sm))
        SecondaryAction("创建房间", onCreateRoom)
    }
}

@Composable
private fun BottomActions(
    onCreateRoom: () -> Unit,
    onScanQr: () -> Unit,
    onJoinByIp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(horizontal = LcSpace.pageH),
        horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 主操作：创建房间（唯一的实心强调色按钮）
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(LcShape.pill)
                .background(MaterialTheme.colorScheme.primary)
                .clickable(onClick = onCreateRoom)
                .padding(vertical = 15.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Add,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "创建房间",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
        // 次要操作：扫码
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(onClick = onScanQr),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.QrCodeScanner,
                contentDescription = "扫码加入",
                modifier = Modifier.size(21.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun SecondaryAction(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(LcShape.pill)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
    )
}

/** Emoji 统一渲染：给它一个明确的字号，避免不同字体下大小不一。 */
@Composable
private fun EmojiText(emoji: String, size: Int) {
    Text(text = emoji, fontSize = size.sp, lineHeight = (size + 4).sp)
}
