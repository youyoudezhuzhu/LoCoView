package com.jzh.locoview.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jzh.locoview.core.update.UpdateUiState
import java.util.Locale

@Composable
fun TvUpdateDialog(
    state: UpdateUiState,
    currentVersion: String,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    when (state) {
        is UpdateUiState.Available -> AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = TvPalette.InkHigh,
            titleContentColor = TvPalette.OnInk,
            textContentColor = TvPalette.OnInkMuted,
            title = { Text("发现新版本 v${state.info.versionName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "当前版本 v$currentVersion · 安装包 ${formatSize(state.info.asset.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TvPalette.OnInkMuted,
                    )
                    Text(
                        text = previewNotes(state.info.notes),
                        style = MaterialTheme.typography.bodySmall,
                        color = TvPalette.OnInk,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onDownload) {
                    Text("下载并安装", color = TvPalette.Amber)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("稍后", color = TvPalette.OnInkMuted)
                }
            },
        )

        is UpdateUiState.Downloading -> AlertDialog(
            onDismissRequest = onCancelDownload,
            containerColor = TvPalette.InkHigh,
            titleContentColor = TvPalette.OnInk,
            textContentColor = TvPalette.OnInkMuted,
            title = { Text("正在下载 v${state.info.versionName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(
                        progress = { state.progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = TvPalette.Amber,
                        trackColor = TvPalette.Hairline,
                    )
                    Text(
                        text = "${state.progress}% · 下载完成后会打开系统安装器",
                        style = MaterialTheme.typography.bodySmall,
                        color = TvPalette.OnInkMuted,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onCancelDownload) {
                    Text("取消", color = TvPalette.OnInkMuted)
                }
            },
        )

        is UpdateUiState.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = TvPalette.InkHigh,
            titleContentColor = TvPalette.OnInk,
            textContentColor = TvPalette.OnInkMuted,
            title = { Text("更新失败") },
            text = { Text(state.message, color = TvPalette.OnInk) },
            confirmButton = {
                TextButton(onClick = onRetry) {
                    Text("重试", color = TvPalette.Amber)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("关闭", color = TvPalette.OnInkMuted)
                }
            },
        )

        UpdateUiState.Idle, UpdateUiState.Checking -> Unit
    }
}

private fun previewNotes(notes: String): String {
    val text = notes.trim()
    if (text.isBlank()) return "本次更新的详细内容请查看 GitHub 发布页。"
    return text.lineSequence()
        .map { line ->
            line.trim()
                .removePrefix("###").removePrefix("##").removePrefix("#")
                .trim()
                .replace("**", "")
        }
        .filter { it.isNotBlank() }
        .take(7)
        .joinToString("\n")
        .take(420)
}

private fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return "未知大小"
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
