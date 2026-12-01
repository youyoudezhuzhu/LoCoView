package com.jzh.locoview.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.jzh.locoview.ui.components.Eyebrow
import com.jzh.locoview.ui.components.PrimaryAction
import com.jzh.locoview.ui.components.SecondaryAction

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JoinSheet(
    busy: Boolean,
    initialAddress: String = "",
    onDismiss: () -> Unit,
    onJoin: (host: String, port: Int) -> Unit,
    onScanQr: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var address by remember { mutableStateOf(initialAddress) }
    var localError by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val parsed = parseAddress(address)
        if (parsed == null) {
            localError = "请输入「IP:端口」，例如 192.168.1.23:8899"
            return
        }
        localError = null
        onJoin(parsed.first, parsed.second)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 30.dp),
        ) {
            Eyebrow("手动入场")
            Spacer(Modifier.height(8.dp))
            Text(
                text = "加入放映室",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "如果自动发现找不到房间，可以用邀请二维码或手动地址加入。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(22.dp))

            OutlinedTextField(
                value = address,
                onValueChange = {
                    address = it
                    localError = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("房间地址") },
                placeholder = { Text("192.168.1.23:8899") },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { submit() }),
                supportingText = { Text("房主可以在「邀请成员」里看到这个地址") },
                isError = localError != null,
            )
            if (localError != null) {
                Text(
                    text = localError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(20.dp))
            PrimaryAction(
                text = if (busy) "正在连接…" else "连接",
                onClick = { submit() },
                enabled = address.isNotBlank() && !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            SecondaryAction(
                text = "扫描邀请二维码",
                icon = Icons.Rounded.QrCodeScanner,
                onClick = onScanQr,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surfaceContainer,
                        CircleShape,
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.QrCodeScanner,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.size(10.dp))
                Text(
                    text = "两边都需要在同一个 Wi-Fi 或热点下",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 接受 `1.2.3.4:8899`、`[fe80::1]:8899` 或裸 IP（默认控制端口 8899）。 */
fun parseAddress(raw: String): Pair<String, Int>? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    if (text.startsWith("locoview://")) {
        val info = com.jzh.locoview.ui.QrPayload.decode(text) ?: return null
        return info.host to info.port
    }
    return if (text.startsWith("[")) {
        val end = text.indexOf(']')
        if (end <= 0) return null
        val host = text.substring(1, end)
        val port = text.substring(end + 1).removePrefix(":").toIntOrNull() ?: 8899
        if (port !in 1..65535) null else host to port
    } else {
        val idx = text.lastIndexOf(':')
        if (idx > 0 && text.count { it == ':' } == 1) {
            val host = text.substring(0, idx)
            val port = text.substring(idx + 1).toIntOrNull() ?: return null
            if (port !in 1..65535) null else host to port
        } else {
            text to 8899
        }
    }
}
