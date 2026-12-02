package com.jzh.locoview.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.ui.components.CircleIconButton
import com.jzh.locoview.ui.components.LcCard
import com.jzh.locoview.ui.components.LcDivider
import com.jzh.locoview.ui.components.PrimaryAction
import com.jzh.locoview.ui.components.SecondaryAction
import com.jzh.locoview.ui.components.SettingRow
import com.jzh.locoview.ui.components.TagChip
import kotlinx.coroutines.delay

@Composable
fun DiagnosticsScreen(
    roleLabel: String,
    sharingLabel: String,
    addressLabel: String,
    metricsProvider: () -> SyncMetrics?,
    reportProvider: () -> String,
    onBack: () -> Unit,
    onExport: (String) -> Unit,
    onCopy: (String) -> Unit,
) {
    var metricRows by remember { mutableStateOf<List<SyncMetrics.Metric>?>(null) }
    var report by remember { mutableStateOf("") }
    var showRaw by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            metricRows = metricsProvider()?.snapshot()
            report = reportProvider()
            delay(1_500)
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                onClick = onBack,
                background = androidx.compose.ui.graphics.Color.Transparent,
            )
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "诊断",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    "所有数值均标注来源类型",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TagChip(text = "本机", selected = true)
        }

        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item("context") {
                LcCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        SettingRow(title = "本机地址", subtitle = addressLabel)
                        LcDivider(Modifier.padding(horizontal = 18.dp))
                        SettingRow(title = "当前角色", subtitle = roleLabel)
                        LcDivider(Modifier.padding(horizontal = 18.dp))
                        SettingRow(title = "共享状态", subtitle = sharingLabel)
                    }
                }
            }

            item("sync") {
                val rows = metricRows
                LcCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Text(
                            "接收端同步指标",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        if (rows == null) {
                            Text(
                                "当前没有观看会话。进入观看后，这里会显示真实解码与同步数据。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                "快照每秒刷新一次；分位数来自最近 120 个采样点。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            rows.forEach { metric ->
                                MetricRow(
                                    name = metric.name,
                                    value = metric.value,
                                    unit = metric.unit,
                                    kind = metric.kind.name,
                                )
                            }
                        }
                    }
                }
            }

            item("actions") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryAction(
                        text = "导出报告",
                        icon = Icons.Rounded.IosShare,
                        onClick = { onExport(report) },
                        enabled = report.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryAction(
                        text = "复制",
                        icon = Icons.Rounded.ContentCopy,
                        onClick = { onCopy(report) },
                        enabled = report.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            item("raw") {
                LcCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "原始报告",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { showRaw = !showRaw }) {
                                Text(if (showRaw) "收起" else "展开")
                            }
                        }
                        if (showRaw) {
                            Spacer(Modifier.height(8.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(12.dp),
                            ) {
                                Text(
                                    text = report.ifBlank { "正在生成…" },
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    lineHeight = 15.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            item("privacy") {
                Text(
                    text = "报告不包含聊天内容、房间密码或媒体数据；导出文件只保存到本机临时目录，由你选择发送给谁。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun MetricRow(name: String, value: Double, unit: String, kind: String) {
    val kindLabel = when (kind) {
        "MEASURED" -> "实测"
        "ESTIMATED" -> "估算"
        "CONFIGURED" -> "目标"
        else -> kind
    }
    val kindColor = when (kind) {
        "MEASURED" -> MaterialTheme.colorScheme.secondary
        "ESTIMATED" -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = formatValue(value),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (unit.isNotBlank()) {
            Spacer(Modifier.width(3.dp))
            Text(
                text = unit,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(9.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(kindColor.copy(alpha = 0.13f))
                .padding(horizontal = 7.dp, vertical = 2.dp),
        ) {
            Text(
                text = kindLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = kindColor,
            )
        }
    }
}

private fun formatValue(v: Double): String = when {
    v == v.toLong().toDouble() -> v.toLong().toString()
    kotlin.math.abs(v) >= 100 -> "%.0f".format(v)
    else -> "%.1f".format(v)
}
