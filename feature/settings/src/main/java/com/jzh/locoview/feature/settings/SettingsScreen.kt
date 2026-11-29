package com.jzh.locoview.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 设置页（需求 15.6）。
 *
 * 结构原则：**普通设置在前，高级参数在后并可折叠**——
 * 高级媒体参数对多数用户是噪音，不该出现在第一屏。
 *
 * 分组：
 * 1. 个人资料
 * 2. 观影偏好（留言方式/弹幕/默认同步模式）
 * 3. 共享（默认画质）
 * 4. 诊断与关于
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    nickname: String,
    avatar: String,
    displayModeLabel: String,
    defaultQualityLabel: String,
    syncModeLabel: String,
    versionName: String,
    dynamicColor: Boolean,
    onBack: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenDisplayMode: () -> Unit,
    onOpenDanmaku: () -> Unit,
    onOpenDefaultQuality: () -> Unit,
    onOpenSyncMode: () -> Unit,
    onOpenAdvancedMedia: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenGitHub: () -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = "返回",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp),
        ) {
            item { SectionHeader("个人资料") }
            item {
                SettingsRow(
                    title = nickname,
                    subtitle = "点击修改昵称与头像",
                    leadingEmoji = avatar,
                    onClick = onOpenProfile,
                )
            }
            item { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }

            item { SectionHeader("观影") }
            item {
                SettingsRow(
                    title = "留言显示方式",
                    subtitle = displayModeLabel,
                    onClick = onOpenDisplayMode,
                )
            }
            item {
                SettingsRow(
                    title = "弹幕设置",
                    subtitle = "字号、透明度、速度、密度、区域",
                    onClick = onOpenDanmaku,
                )
            }
            item {
                SettingsRow(
                    title = "默认同步模式",
                    subtitle = syncModeLabel,
                    onClick = onOpenSyncMode,
                )
            }
            item { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }

            item { SectionHeader("共享") }
            item {
                SettingsRow(
                    title = "默认共享画质",
                    subtitle = defaultQualityLabel,
                    onClick = onOpenDefaultQuality,
                )
            }
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("高级媒体设置", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "分辨率、帧率、码率、编码格式",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { onOpenAdvancedMedia() },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("跟随系统壁纸取色", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "默认关闭，以保持影院式深色氛围",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = dynamicColor, onCheckedChange = onToggleDynamicColor)
                }
            }
            item { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }

            item { SectionHeader("诊断与关于") }
            item {
                SettingsRow(
                    title = "网络诊断与性能统计",
                    subtitle = "查看实时指标并导出诊断日志",
                    onClick = onOpenDiagnostics,
                )
            }
            item {
                SettingsRow(
                    title = "开源许可证",
                    subtitle = "Apache-2.0 与第三方声明",
                    onClick = onOpenLicenses,
                )
            }
            item {
                SettingsRow(
                    title = "GitHub 项目",
                    subtitle = "youyoudezhuzhu/LoCoView",
                    onClick = onOpenGitHub,
                )
            }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("🎬", fontSize = 26.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("LoCoView $versionName", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "不同屏幕，同一幕。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "by jzh",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String,
    leadingEmoji: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingEmoji != null) {
            Text(leadingEmoji, fontSize = 22.sp)
            Spacer(Modifier.size(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
