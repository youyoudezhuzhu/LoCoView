package com.jzh.locoview.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.room.discovery.RoomScanner
import com.jzh.locoview.ui.components.Avatar
import com.jzh.locoview.ui.components.BrandWordmark
import com.jzh.locoview.ui.components.CircleIconButton
import com.jzh.locoview.ui.components.CountBadge
import com.jzh.locoview.ui.components.EmptyState
import com.jzh.locoview.ui.components.Eyebrow
import com.jzh.locoview.ui.components.LcCard
import com.jzh.locoview.ui.components.LiveBadge
import com.jzh.locoview.ui.components.PrimaryAction
import com.jzh.locoview.ui.components.SecondaryAction
import com.jzh.locoview.ui.components.SectionHeader
import com.jzh.locoview.ui.components.StatusDot
import com.jzh.locoview.ui.components.TagChip
import com.jzh.locoview.ui.theme.LcPalette

@Composable
fun HomeScreen(
    profile: UserProfile,
    nearbyRooms: List<RoomSummary>,
    scan: RoomScanner.ScanStatus,
    onOpenProfile: () -> Unit,
    onOpenSettings: () -> Unit,
    onCreateRoom: () -> Unit,
    onJoinRoom: (RoomSummary) -> Unit,
    onScanQr: () -> Unit,
    onManualJoin: () -> Unit,
    onRefresh: () -> Unit,
    busy: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // 顶部琥珀暖光 + 左侧极淡薄荷冷光，与网页端影厅氛围统一
        Canvas(Modifier.fillMaxWidth().height(340.dp)) {
            drawRect(
                Brush.radialGradient(
                    colors = listOf(
                        LcPalette.Amber.copy(alpha = 0.11f),
                        LcPalette.Amber.copy(alpha = 0.03f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.9f, size.height * 0.02f),
                    radius = size.width * 0.68f,
                )
            )
            drawRect(
                Brush.radialGradient(
                    colors = listOf(
                        LcPalette.Mint.copy(alpha = 0.055f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.08f, size.height * 0.35f),
                    radius = size.width * 0.55f,
                )
            )
        }
    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = 20.dp,
            bottom = 36.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item("header") {
            HomeHeader(
                profile = profile,
                onOpenProfile = onOpenProfile,
                onOpenSettings = onOpenSettings,
            )
        }
        item("network") {
            NetworkLine(scan = scan)
        }
        item("hero") {
            HeroPanel(
                onCreateRoom = onCreateRoom,
                onJoin = {
                    if (nearbyRooms.isEmpty()) onManualJoin() else onManualJoin()
                },
            )
        }
        item("quick") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SecondaryAction(
                    text = "扫码加入",
                    icon = Icons.Rounded.QrCodeScanner,
                    onClick = onScanQr,
                    modifier = Modifier.weight(1f),
                )
                SecondaryAction(
                    text = "输入地址",
                    icon = Icons.Rounded.Link,
                    onClick = onManualJoin,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        item("rooms-title") {
            SectionHeader(
                title = "附近的放映室",
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (nearbyRooms.isNotEmpty()) {
                            CountBadge("${nearbyRooms.size} 场")
                            Spacer(Modifier.width(8.dp))
                        }
                        CircleIconButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = "重新扫描",
                            onClick = onRefresh,
                            size = 34.dp,
                            background = MaterialTheme.colorScheme.surfaceContainer,
                        )
                    }
                },
            )
        }
        if (busy) {
            item("joining-banner") {
                LcCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "正在连接放映室…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
        if (nearbyRooms.isEmpty()) {
            item("rooms-empty") {
                when {
                    scan.running -> ScanningCard()
                    scan.lastError != null -> EmptyState(
                        icon = Icons.Rounded.WifiOff,
                        title = "自动发现不可用",
                        body = "部分路由器会屏蔽广播。可以用二维码或输入地址加入房间。",
                        action = { SecondaryAction("输入地址", onManualJoin) },
                    )
                    else -> EmptyState(
                        icon = Icons.Rounded.Wifi,
                        title = "附近还没有放映室",
                        body = "让朋友创建一个，或者你自己开一场。",
                        action = { PrimaryAction("创建放映室", onCreateRoom, icon = Icons.Rounded.Add) },
                    )
                }
            }
        } else {
            items(nearbyRooms, key = { it.roomId }) { room ->
                RoomCard(room = room, onClick = { if (!busy) onJoinRoom(room) })
            }
        }
        item("footer") {
            Text(
                text = "局域网直连 · 无需账号 · 不经过云端",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
    }
}

@Composable
private fun HomeHeader(
    profile: UserProfile,
    onOpenProfile: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    // 品牌、身份和设置收在同一行：身份不再单独占一行；长昵称在胶囊内省略，
    // 不会把品牌或设置按钮挤出屏幕。
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 给品牌字标（约 128dp）和设置按钮留足宽度；昵称再长也只压缩自己的省略号。
        val identityMaxWidth = (maxWidth - 184.dp).coerceAtLeast(120.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandWordmark(modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            Row(
                modifier = Modifier
                    .widthIn(max = identityMaxWidth)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        CircleShape,
                    )
                    .clickable(onClick = onOpenProfile)
                    .padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(
                    emoji = profile.avatar,
                    seed = profile.id.value,
                    size = 32.dp,
                    ring = false,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = profile.nickname,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(2.dp))
            CircleIconButton(
                icon = Icons.Rounded.Settings,
                contentDescription = "设置",
                onClick = onOpenSettings,
                background = Color.Transparent,
            )
        }
    }
}

@Composable
private fun NetworkLine(scan: RoomScanner.ScanStatus) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.65f))
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(
            color = when {
                scan.lastError != null -> MaterialTheme.colorScheme.error
                scan.running -> MaterialTheme.colorScheme.secondary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            pulse = scan.running,
        )
        Spacer(Modifier.width(9.dp))
        Text(
            text = when {
                scan.lastError != null -> "自动发现不可用，请用二维码或地址加入"
                scan.running -> "正在发现同一 Wi-Fi 下的放映室"
                else -> "局域网发现未启动"
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (scan.running) {
            Text(
                text = buildString {
                    append("UDP")
                    if (scan.mdnsRunning) append(" · mDNS")
                    if (scan.ipv6Running) append(" · IPv6")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
            Spacer(Modifier.width(8.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                strokeWidth = 1.5.dp,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}

@Composable
private fun HeroPanel(onCreateRoom: () -> Unit, onJoin: () -> Unit) {
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(234.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        MaterialTheme.colorScheme.surfaceContainer,
                    )
                )
            ),
    ) {
        ProjectorArtwork(Modifier.fillMaxSize())
        // 底部压暗，保证按钮和文字在插画上也清晰
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.5f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.16f),
                    )
                )
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.fillMaxWidth(0.74f)) {
                Eyebrow("局域网同屏放映")
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "今晚，一起\n看点什么？",
                    fontFamily = FontFamily.Serif,
                    fontSize = 31.sp,
                    lineHeight = 39.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = (-0.4).sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    text = "同一个 Wi-Fi，就能同屏。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryAction(
                    text = "开一场",
                    onClick = onCreateRoom,
                    icon = Icons.Rounded.Add,
                )
                SecondaryAction(
                    text = "加入房间",
                    onClick = onJoin,
                    icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                )
            }
        }
    }
}

/** 极简的"投影仪光束"插画：不用图片资源，也不做廉价渐变大图。 */
@Composable
private fun ProjectorArtwork(modifier: Modifier = Modifier) {
    val amber = LcPalette.Amber
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val screenLeft = w * 0.60f
        val screenTop = h * 0.16f
        val screenW = w * 0.34f
        val screenH = h * 0.46f
        val lens = Offset(w * 0.44f, h * 0.56f)

        // 光束
        val beam = Path().apply {
            moveTo(lens.x, lens.y)
            lineTo(screenLeft, screenTop)
            lineTo(screenLeft, screenTop + screenH)
            close()
        }
        drawPath(
            path = beam,
            brush = Brush.linearGradient(
                colors = listOf(amber.copy(alpha = 0.20f), amber.copy(alpha = 0.02f)),
                start = lens,
                end = Offset(screenLeft + screenW, screenTop + screenH / 2),
            ),
        )
        // 幕布外的一圈柔光
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(amber.copy(alpha = 0.14f), Color.Transparent),
                center = Offset(screenLeft + screenW / 2, screenTop + screenH / 2),
                radius = screenW * 1.1f,
            ),
            radius = screenW * 1.1f,
            center = Offset(screenLeft + screenW / 2, screenTop + screenH / 2),
        )
        // 幕布
        drawRoundRect(
            color = amber.copy(alpha = 0.08f),
            topLeft = Offset(screenLeft, screenTop),
            size = Size(screenW, screenH),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()),
        )
        drawRoundRect(
            color = amber.copy(alpha = 0.55f),
            topLeft = Offset(screenLeft, screenTop),
            size = Size(screenW, screenH),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()),
            style = Stroke(width = 1.2.dp.toPx()),
        )
        // 投影仪镜头
        drawCircle(color = amber.copy(alpha = 0.9f), radius = 5.dp.toPx(), center = lens)
        drawCircle(
            color = amber.copy(alpha = 0.25f),
            radius = 13.dp.toPx(),
            center = lens,
            style = Stroke(width = 1.dp.toPx()),
        )
        // 幕布上的两行"字幕"
        drawRoundRect(
            color = amber.copy(alpha = 0.38f),
            topLeft = Offset(screenLeft + screenW * 0.18f, screenTop + screenH * 0.66f),
            size = Size(screenW * 0.5f, 2.dp.toPx()),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
        )
        drawRoundRect(
            color = amber.copy(alpha = 0.2f),
            topLeft = Offset(screenLeft + screenW * 0.26f, screenTop + screenH * 0.74f),
            size = Size(screenW * 0.36f, 2.dp.toPx()),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
        )
    }
}

@Composable
private fun ScanningCard() {
    LcCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    text = "正在寻找放映室…",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "确保大家连着同一个 Wi-Fi",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RoomCard(room: RoomSummary, onClick: () -> Unit) {
    val sharing = room.sharing.active
    LcCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(
                emoji = room.hostAvatar,
                seed = room.hostId.value,
                size = 46.dp,
                ring = sharing,
                ringColor = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(13.dp))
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
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = "需要密码",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp),
                        )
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
            Spacer(Modifier.width(10.dp))
            if (sharing) {
                LiveBadge()
            } else {
                TagChip(text = "空闲")
            }
        }
    }
}
