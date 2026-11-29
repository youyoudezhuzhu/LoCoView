package com.jzh.locoview.feature.room

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 邀请成员弹层：房间号 + 地址 + 二维码占位。
 *
 * **偏差说明（诚实标注）**：二维码生成不在第一阶段的实现范围内
 * （docs/ACCEPTANCE_REPORT.md 明确记为「未实现」），所以这里刻意做一个
 * **明显是占位**的方块，而不是画一个假二维码——假二维码会真的被用户拿去扫，
 * 扫不出来比"告诉我们还没做"糟糕得多。
 *
 * 真正可用的邀请路径在这一屏上完整给出：房间号（口头/复制）+ `host:port`
 * （对方手动输入）。二维码只是预告。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InviteMemberSheet(
    roomId: String,
    addressText: String?,
    onCopyRoomId: () -> Unit,
    onCopyAddress: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        InviteMemberContent(
            roomId = roomId,
            addressText = addressText,
            onCopyRoomId = onCopyRoomId,
            onCopyAddress = onCopyAddress,
            onDismiss = onDismiss,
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
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 22.dp, end = 22.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.room_invite_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.room_invite_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))

        QrPlaceholder()

        Spacer(Modifier.height(16.dp))

        // 房间号：大字居中 + 复制。人眼读短码时居中最省事
        Text(
            text = roomId,
            style = MaterialTheme.typography.headlineMedium,
            letterSpacing = 4.sp,
        )
        Text(
            text = stringResource(R.string.room_invite_room_id, roomId),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = onCopyRoomId) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.room_waiting_copy_room_id))
        }

        Spacer(Modifier.height(6.dp))

        if (addressText != null) {
            Text(
                text = stringResource(R.string.room_invite_address, addressText),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onCopyAddress(addressText) },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.room_invite_copy))
            }
        } else {
            Text(
                text = stringResource(R.string.room_invite_address_unknown),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_done)) }
        }
    }
}

/** 二维码占位方块：虚线感由低透明度容器 + 图标 + 说明文字共同表达"这里还没做"。 */
@Composable
private fun QrPlaceholder() {
    Box(
        modifier = Modifier
            .fillMaxWidth(0.56f)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Rounded.QrCode2,
                contentDescription = stringResource(R.string.room_invite_qr_placeholder),
                modifier = Modifier.size(44.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.room_invite_qr_placeholder),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.room_invite_qr_note),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Preview(name = "邀请成员", showBackground = true, widthDp = 380, heightDp = 700)
@Composable
private fun InviteMemberContentPreview() {
    RoomPreviewSurface {
        InviteMemberContent(
            roomId = "7K3M9Q",
            addressText = "192.168.1.20:8888",
            onCopyRoomId = {},
            onCopyAddress = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "邀请成员 · 地址未就绪", showBackground = true, widthDp = 380, heightDp = 700)
@Composable
private fun InviteMemberNoAddressPreview() {
    RoomPreviewSurface {
        InviteMemberContent(
            roomId = "7K3M9Q",
            addressText = null,
            onCopyRoomId = {},
            onCopyAddress = {},
            onDismiss = {},
        )
    }
}
