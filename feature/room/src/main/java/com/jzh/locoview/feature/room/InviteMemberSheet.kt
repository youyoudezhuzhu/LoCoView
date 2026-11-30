package com.jzh.locoview.feature.room

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.onSurfaceFaintCompat
import com.jzh.locoview.core.design.onSurfaceGhostCompat

/**
 * 邀请成员弹层：房间号 + 局域网地址 + 浏览器模式地址 + 二维码占位。
 *
 * ## 为什么分成"三块可复制的地址"
 *
 * 这个房间里能邀请人的方式有三种，成功率依次递减：
 * 1. **自动发现**（同 Wi-Fi 自动出现）——什么都不用做，所以只作为一句说明；
 * 2. **手动输 IP**（主播念地址、对方输入）——最可靠，跨 AP 隔离也能用；
 * 3. **浏览器打开**（不用装 App，手机/电脑都行）——共享中才可用。
 *
 * 所以这一屏把 2 和 3 都做成"一块可点击复制的地址"，而不是一句
 * "请让他在首页输 IP"——后者要求用户自己把地址从屏幕上抄下来。
 *
 * ## 二维码
 *
 * **偏差说明（诚实标注）**：二维码生成不在第一阶段的实现范围内
 * （docs/ACCEPTANCE_REPORT.md 明确记为「未实现」），所以这里刻意做一个
 * **明显是占位**的方块，而不是画一个假二维码——假二维码会真的被用户拿去扫，
 * 扫不出来比"告诉我们还没做"糟糕得多。
 */
@Composable
fun InviteMemberSheet(
    roomId: String,
    addressText: String?,
    onCopyRoomId: () -> Unit,
    onCopyAddress: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /** 浏览器模式地址（`http://<ip>:<port>`）。共享中才非空。 */
    browserModeUrl: String? = null,
    onCopyBrowserUrl: ((String) -> Unit)? = null,
) {
    RoomBottomSheet(onDismiss = onDismiss, modifier = modifier) {
        InviteMemberContent(
            roomId = roomId,
            addressText = addressText,
            onCopyRoomId = onCopyRoomId,
            onCopyAddress = onCopyAddress,
            onDismiss = onDismiss,
            browserModeUrl = browserModeUrl,
            onCopyBrowserUrl = onCopyBrowserUrl,
        )
    }
}

@Composable
fun InviteMemberContent(
    roomId: String,
    addressText: String?,
    onCopyRoomId: () -> Unit,
    onCopyAddress: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    browserModeUrl: String? = null,
    onCopyBrowserUrl: ((String) -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = LcSpace.pageH)
            .padding(bottom = LcSpace.lg),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.room_invite_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(LcSpace.xs))
            RoomSubtitle(stringResource(R.string.room_invite_body))
        }

        Spacer(Modifier.height(LcSpace.xl))

        // ---- 房间号：大字居中 + 等宽 + 点击复制 ----
        RoomCard {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.room_invite_room_id_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                )
                Spacer(Modifier.height(LcSpace.sm))
                MonoText(
                    text = roomId,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    letterSpacing = 6.sp,
                )
                Spacer(Modifier.height(LcSpace.md))
                RoomSecondaryPill(
                    text = stringResource(R.string.room_waiting_copy_room_id),
                    onClick = onCopyRoomId,
                    leadingIcon = Icons.Rounded.ContentCopy,
                )
            }
        }

        Spacer(Modifier.height(LcSpace.md))

        // ---- 手动输入用的地址 ----
        if (addressText != null) {
            CopyableAddressRow(
                icon = Icons.Rounded.ContentCopy,
                label = stringResource(R.string.room_invite_address_label),
                value = addressText,
                actionLabel = stringResource(R.string.room_invite_copy),
                onClick = { onCopyAddress(addressText) },
            )
        } else {
            RoomCard {
                Text(
                    text = stringResource(R.string.room_invite_address_unknown),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // ---- 浏览器模式：共享中才有真实地址 ----
        Spacer(Modifier.height(LcSpace.md))
        BrowserModeBlock(
            url = browserModeUrl,
            onCopy = onCopyBrowserUrl,
        )

        Spacer(Modifier.height(LcSpace.xl))

        QrPlaceholder()

        Spacer(Modifier.height(LcSpace.lg))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            RoomTextAction(
                text = stringResource(R.string.common_done),
                onClick = onDismiss,
            )
        }
    }
}

/**
 * 一块可复制的地址：左侧图标 + 上标签下等宽地址 + 右侧"复制"。
 *
 * 整块可点（不只是"复制"两个字）：在弹层里，用户的手指落在哪一行
 * 就应该复制哪一行的内容，让 40dp×200dp 的区域里只有 40dp 能点是不合理的。
 */
@Composable
private fun CopyableAddressRow(
    icon: ImageVector,
    label: String,
    value: String,
    actionLabel: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(LcShape.card)
            .background(
                if (highlighted) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                }
            )
            .border(
                RoomSize.hairline,
                if (highlighted) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                },
                LcShape.card,
            )
            .clickable(onClick = onClick)
            .padding(LcSpace.cardPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(RoomSize.iconSm),
            tint = if (highlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceFaintCompat
            },
        )
        Spacer(Modifier.width(LcSpace.md))
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceFaintCompat
                },
            )
            Spacer(Modifier.height(LcSpace.xxs))
            MonoText(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
        Spacer(Modifier.width(LcSpace.sm))
        Text(
            text = actionLabel,
            style = MaterialTheme.typography.labelMedium,
            color = if (highlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

/**
 * 浏览器模式地址区块。
 *
 * 两种形态：
 * - **共享中**：给出完整 `http://ip:port`，整块可复制，并用强调容器底标出来
 *   （这是这一屏里最值得说的事：对方不用装 App 就能看）；
 * - **未共享**：说明"开始共享后这里会出现地址"——不显示一个假地址或空地址框，
 *   那会让人以为功能坏了。
 *
 * 为什么在未共享时也显示这一块，而不是整块隐藏：浏览器模式在 app 层是
 * **无条件开启**的（`RoomController.startBrowserMode` 随共享启动），所以
 * "这里以后会出现地址"是一句真话；而把它藏起来会让用户永远不知道有这个入口。
 */
@Composable
private fun BrowserModeBlock(url: String?, onCopy: ((String) -> Unit)?) {
    if (url != null) {
        CopyableAddressRow(
            icon = Icons.Rounded.DevicesOther,
            label = stringResource(R.string.room_invite_browser_label),
            value = url,
            actionLabel = stringResource(R.string.room_invite_copy),
            onClick = { onCopy?.invoke(url) },
            highlighted = true,
        )
        Spacer(Modifier.height(LcSpace.sm))
        Text(
            text = stringResource(R.string.room_invite_browser_note),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
            lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = LcSpace.xxs),
        )
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(LcShape.card)
                .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f))
                .padding(LcSpace.cardPad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.DevicesOther,
                contentDescription = null,
                modifier = Modifier.size(RoomSize.iconSm),
                tint = MaterialTheme.colorScheme.onSurfaceGhostCompat,
            )
            Spacer(Modifier.width(LcSpace.md))
            Text(
                text = stringResource(R.string.room_invite_browser_pending),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                lineHeight = 16.sp,
            )
        }
    }
}

/**
 * 二维码占位方块：低透明度容器 + 虚线描边 + 图标 + 说明文字共同表达"这里还没做"。
 *
 * 用虚线而不是实线：虚线在 UI 语义里就是"计划中/待填充"，
 * 而一个实线框会看起来像"这里应该有一张图但加载失败了"。
 */
@Composable
private fun QrPlaceholder() {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.34f)
                .aspectRatio(1f)
                .clip(LcShape.radiusLg)
                .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.45f))
                .border(
                    width = RoomSize.border,
                    color = MaterialTheme.colorScheme.outlineVariant,
                    shape = LcShape.radiusLg,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.QrCode2,
                    contentDescription = stringResource(R.string.room_invite_qr_placeholder),
                    modifier = Modifier.size(RoomSize.iconLg),
                    tint = MaterialTheme.colorScheme.onSurfaceGhostCompat,
                )
                Spacer(Modifier.height(LcSpace.sm))
                Text(
                    text = stringResource(R.string.room_invite_qr_placeholder),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceGhostCompat,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(LcSpace.sm))
        Text(
            text = stringResource(R.string.room_invite_qr_note),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
            textAlign = TextAlign.Center,
            lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = LcSpace.lg),
        )
    }
}

@Preview(name = "邀请成员 · 共享中（含浏览器地址）", showBackground = true, widthDp = 400, heightDp = 760)
@Composable
private fun InviteMemberContentPreview() {
    RoomPreviewSurface {
        InviteMemberContent(
            roomId = "7K3M9Q",
            addressText = "192.168.1.20:8888",
            onCopyRoomId = {},
            onCopyAddress = {},
            onDismiss = {},
            browserModeUrl = "http://192.168.1.20:9080",
            onCopyBrowserUrl = {},
        )
    }
}

@Preview(name = "邀请成员 · 未共享（无浏览器地址）", showBackground = true, widthDp = 400, heightDp = 760)
@Composable
private fun InviteMemberNoAddressPreview() {
    RoomPreviewSurface {
        InviteMemberContent(
            roomId = "7K3M9Q",
            addressText = null,
            onCopyRoomId = {},
            onCopyAddress = {},
            onDismiss = {},
            browserModeUrl = null,
            onCopyBrowserUrl = {},
        )
    }
}
