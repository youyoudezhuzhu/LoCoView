package com.jzh.locoview.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jzh.locoview.RoomController
import com.jzh.locoview.ui.QrCodeView
import com.jzh.locoview.ui.components.Eyebrow
import com.jzh.locoview.ui.components.PrimaryAction
import com.jzh.locoview.ui.components.SecondaryAction
import com.jzh.locoview.ui.components.TagChip

/**
 * 邀请面板：二维码只包含地址和房间名，**不包含密码**。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InviteSheet(
    roomName: String,
    address: String,
    qrPayload: String?,
    hasPassword: Boolean,
    onDismiss: () -> Unit,
    /** 本机正在共享时才有意义：浏览器观看开关与地址。 */
    browser: RoomController.BrowserModeState = RoomController.BrowserModeState(),
    canEnableBrowser: Boolean = false,
    onSetBrowser: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var copied by remember { mutableStateOf(false) }
    var browserCopied by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Eyebrow("入场券")
            Spacer(Modifier.height(8.dp))
            Text(
                text = "邀请朋友入座",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = roomName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))

            if (qrPayload != null) {
                QrCodeView(
                    content = qrPayload,
                    modifier = Modifier
                        .size(220.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White)
                        .padding(14.dp),
                )
                Spacer(Modifier.height(16.dp))
            }

            Text(
                text = address,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (qrPayload != null) "让对方用 LoCoView 扫码，或手动输入上面的地址"
                else "让朋友在 LoCoView 里输入上面的地址",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            if (hasPassword) {
                Spacer(Modifier.height(12.dp))
                TagChip(text = "房间有密码 · 请当面告知", selected = true)
            }

            if (canEnableBrowser) {
                Spacer(Modifier.height(20.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "浏览器观看（实验性）",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "让同一 Wi-Fi 下的电脑用浏览器直接看",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = browser.enabled,
                        onCheckedChange = {
                            browserCopied = false
                            onSetBrowser(it)
                        },
                    )
                }
                if (browser.enabled && browser.url.isEmpty() && browser.error == null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "开始共享后这里会出现浏览器地址。浏览器观看需要 H.264，" +
                            "开始共享时会自动改用 H.264 编码。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (browser.enabled && browser.url.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                RoundedCornerShape(14.dp),
                            )
                            .padding(horizontal = 13.dp, vertical = 11.dp),
                    ) {
                        Text(
                            text = browser.url,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    SecondaryAction(
                        text = if (browserCopied) "已复制浏览器地址" else "复制浏览器地址",
                        icon = Icons.Rounded.ContentCopy,
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("LoCoView 浏览器地址", browser.url))
                            browserCopied = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (browser.viewers > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "${browser.viewers} 个浏览器正在观看",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "浏览器端只有视频、没有音频；受版权保护（DRM）的内容无法显示。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    )
                }
                browser.error?.let { err ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }

            Spacer(Modifier.height(22.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PrimaryAction(
                    text = if (copied) "已复制" else "复制地址",
                    icon = Icons.Rounded.ContentCopy,
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("LoCoView 房间地址", address))
                        copied = true
                    },
                    modifier = Modifier.weight(1f),
                )
                SecondaryAction(
                    text = "系统分享",
                    icon = Icons.Rounded.Share,
                    onClick = {
                        val text = buildString {
                            append("来和我一起看点什么：\n")
                            append(roomName)
                            append("\nLoCoView 房间地址：")
                            append(address)
                            if (hasPassword) append("\n（房间有密码，来问我）")
                        }
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(send, "邀请朋友"))
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "需连接同一个 Wi-Fi 或热点；无需账号，也不经过互联网服务器。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
            )
        }
    }
}
